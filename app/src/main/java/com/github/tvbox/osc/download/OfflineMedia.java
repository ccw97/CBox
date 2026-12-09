package com.github.tvbox.osc.download;

import android.content.Context;
import android.net.Uri;
import com.github.tvbox.osc.bean.CacheTask;
import com.github.tvbox.osc.player.ExoPlayer;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.source.hls.offline.HlsDownloader;
import com.google.android.exoplayer2.source.hls.playlist.HlsMediaPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsMultivariantPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsPlaylistParser;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.ParsingLoadable;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;
import com.google.android.exoplayer2.upstream.cache.CacheWriter;
import com.google.android.exoplayer2.upstream.cache.ContentMetadata;
import com.google.android.exoplayer2.util.UriUtil;
import com.google.android.exoplayer2.upstream.cache.NoOpCacheEvictor;
import com.google.android.exoplayer2.upstream.cache.SimpleCache;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.Request;
import okhttp3.Response;
import xyz.doikki.videoplayer.exo.OkHttpDataSource;
import xyz.doikki.videoplayer.player.PlayerFactory;

/** A durable cache per user download. Download and playback hold independent leases. */
public final class OfflineMedia {
    private static final Map<String, OfflineMedia> active = new HashMap<>();
    static final long CHUNK = 512 * 1024;
    private final CacheTask task;
    private final SimpleCache cache;
    private final CacheDataSource.Factory factory;
    private int owners;

    private static File folder(CacheTask task) {
        return new File(new File(task.filePath).getParentFile(), "offline-" + task.id);
    }

    public static synchronized OfflineMedia acquire(CacheTask task) throws IOException {
        if (task.deleted || !task.id.matches("[0-9]+_[0-9]+")) throw new IOException("缓存任务不可用");
        OfflineMedia media = active.get(task.id);
        if (media == null) {
            media = new OfflineMedia(task);
            active.put(task.id, media);
        }
        media.owners++;
        return media;
    }

    public void release() {
        synchronized (OfflineMedia.class) {
            if (--owners != 0) return;
            cache.release();
            active.remove(task.id);
            if (task.deleted) SimpleCache.delete(folder(task), null);
        }
    }

    static synchronized void remove(CacheTask task) {
        task.deleted = true;
        if (!active.containsKey(task.id) && task.id.matches("[0-9]+_[0-9]+") && folder(task).exists())
            SimpleCache.delete(folder(task), null);
    }

    private OfflineMedia(CacheTask task) {
        this.task = task;
        cache = new SimpleCache(folder(task), new NoOpCacheEvictor());
        okhttp3.OkHttpClient http = DownloadManager.client().newBuilder().addInterceptor(chain -> {
            if (folder(task).getUsableSpace() < 64L * 1024 * 1024)
                throw new IOException("可用空间不足，已保留下载进度");
            Request.Builder request = chain.request().newBuilder();
            if (task.entityTag != null) request.header("If-Match", task.entityTag);
            Response response = chain.proceed(request.build());
            try {
                String range = chain.request().header("Range");
                if (task.entityTag != null && range != null && (response.code() != 206
                        || !task.entityTag.equals(response.header("ETag"))
                        || !matchesRange(range, response.header("Content-Range"), task.total)))
                    throw new IOException("源文件或分段范围已变化，请重新缓存");
                if (response.isSuccessful() && response.body() != null) {
                    byte[] head = response.peekBody(512).bytes();
                    if (head.length == 0 || DownloadManager.isHtmlResponse(head, head.length))
                        throw new IOException("源站返回了无效的媒体内容");
                }
                return response;
            } catch (IOException e) {
                response.close();
                throw e;
            }
        }).build();
        OkHttpDataSource.Factory upstream = new OkHttpDataSource.Factory(http).setUserAgent("Mozilla/5.0");
        if (task.headers != null) upstream.setDefaultRequestProperties(task.headers);
        factory = new CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE);
    }

    static boolean matchesRange(String request, String response, long total) {
        return request != null && request.startsWith("bytes=")
                && ("bytes " + request.substring(6) + "/" + total).equals(response);
    }

    interface Progress { void update(long bytes, int percent) throws IOException; }

    void downloadHls(Progress progress) throws IOException, InterruptedException {
        Uri uri = Uri.parse(task.mediaUrl != null ? task.mediaUrl : task.url);
        HlsPlaylist playlist = loadPlaylist(uri);
        if (playlist instanceof HlsMultivariantPlaylist) {
            HlsMultivariantPlaylist master = (HlsMultivariantPlaylist) playlist;
            if (!master.audios.isEmpty() || !master.videos.isEmpty() || !master.subtitles.isEmpty())
                throw new IOException("此清单含独立音视频或字幕轨，请使用在线播放");
            HlsMultivariantPlaylist.Variant selected = null;
            for (HlsMultivariantPlaylist.Variant variant : master.variants) {
                if (selected == null || prefer(variant.format.bitrate, selected.format.bitrate, task.bandwidthPref))
                    selected = variant;
            }
            if (selected == null) throw new IOException("没有可缓存的画质");
            uri = selected.url;
            playlist = loadPlaylist(uri);
        }
        if (!(playlist instanceof HlsMediaPlaylist)) throw new IOException("缺少媒体清单");
        HlsMediaPlaylist vod = (HlsMediaPlaylist) playlist;
        if (!vod.hasEndTag || vod.segments.isEmpty() || vod.protectionSchemes != null)
            throw new IOException("此清单尚未结束、为空或需要受保护播放");
        for (HlsMediaPlaylist.Segment seg : vod.segments) {
            if (seg.hasGapTag || seg.drmInitData != null) throw new IOException("清单存在缺片或受保护的分片");
        }
        task.mediaUrl = uri.toString();
        recordContinuousPrefix(vod, 0);
        progress.update(cache.getCacheSpace(), -1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        HlsDownloader downloader = new HlsDownloader(MediaItem.fromUri(uri), factory, workers);
        try {
            downloader.download(new com.google.android.exoplayer2.offline.Downloader.ProgressListener() {
                private int prefix;
                private long lastCheck;

                @Override public synchronized void onProgress(long length, long bytes, float percent) {
                    try {
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (now - lastCheck >= 1000) {
                            prefix = recordContinuousPrefix(vod, prefix);
                            lastCheck = now;
                        }
                        progress.update(bytes, (int) percent);
                    } catch (IOException cancelled) {
                        downloader.cancel();
                    }
                }
            });
            recordContinuousPrefix(vod, 0);
        } finally {
            downloader.cancel();
            workers.shutdownNow();
        }
    }

    private int recordContinuousPrefix(HlsMediaPlaylist playlist, int firstUnchecked) {
        int index = firstUnchecked;
        while (index < playlist.segments.size()) {
            HlsMediaPlaylist.Segment segment = playlist.segments.get(index);
            if (!isSegmentReady(playlist.baseUri, segment)) break;
            index++;
        }
        if (index > 0) {
            HlsMediaPlaylist.Segment last = playlist.segments.get(index - 1);
            task.contiguousMediaMs = (last.relativeStartTimeUs + last.durationUs) / 1000;
        } else {
            task.contiguousMediaMs = 0;
        }
        return index;
    }

    private boolean isSegmentReady(String base, HlsMediaPlaylist.Segment segment) {
        if (segment.hasGapTag) return false;
        if (segment.initializationSegment != null && !isSegmentReady(base, segment.initializationSegment)) return false;
        if (segment.fullSegmentEncryptionKeyUri != null) {
            String key = UriUtil.resolve(base, segment.fullSegmentEncryptionKeyUri);
            if (!cache.isCached(key, 0, 16)) return false;
        }
        String key = UriUtil.resolve(base, segment.url);
        long length = segment.byteRangeLength;
        if (length == C.LENGTH_UNSET) {
            length = ContentMetadata.getContentLength(cache.getContentMetadata(key));
            if (length > 0) length -= segment.byteRangeOffset;
        }
        return length > 0 && cache.isCached(key, segment.byteRangeOffset, length);
    }

    static boolean prefer(int next, int current, long wanted) {
        if (next <= 0) return false;
        if (current <= 0) return true;
        if (current < wanted) return next > current;
        return next >= wanted && next < current;
    }

    private HlsPlaylist loadPlaylist(Uri uri) throws IOException {
        return ParsingLoadable.load(factory.createDataSource(), new HlsPlaylistParser(), uri, C.DATA_TYPE_MANIFEST);
    }

    void downloadMp4(Progress progress) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        for (long pos = 0; pos < task.total; pos += CHUNK) {
            long length = Math.min(CHUNK, task.total - pos);
            progress.update(cache.getCacheSpace(), (int) (pos * 100d / task.total));
            DataSpec spec = new DataSpec.Builder().setUri(task.mediaUrl).setPosition(pos).setLength(length).build();
            new CacheWriter(factory.createDataSource(), spec, buffer, null).cache();
            if (!cache.isCached(task.mediaUrl, pos, length)) throw new IOException("文件分段不完整");
        }
    }

    long bytes() { return cache.getCacheSpace(); }

    public PlayerFactory<ExoPlayer> playerFactory() {
        return new PlayerFactory<ExoPlayer>() {
            @Override public ExoPlayer createPlayer(Context context) {
                return new ExoPlayer(context) {
                    @Override public void setDataSource(String path, Map<String, String> headers) {
                        // A parse failure must never retry through the global online cache.
                        currentPlayPath = null;
                        MediaItem item = MediaItem.fromUri(task.mediaUrl);
                        CacheDataSource.Factory read = task.state == CacheTask.STATE_DONE
                                ? new CacheDataSource.Factory().setCache(cache) : factory;
                        mMediaSource = task.entityTag == null
                                ? new HlsMediaSource.Factory(read).createMediaSource(item)
                                : new ProgressiveMediaSource.Factory(() -> new ChunkReader(read, task.total))
                                        .createMediaSource(item);
                    }
                };
            }
        };
    }

    /** Short cache holes let a seek and the sequential downloader make progress independently. */
    private static final class ChunkReader implements DataSource {
        final CacheDataSource source;
        final long size;
        DataSpec spec;
        long position, end, chunkEnd;
        boolean open;
        ChunkReader(CacheDataSource.Factory factory, long size) {
            this.source = factory.createDataSource();
            this.size = size;
        }
        @Override public long open(DataSpec spec) throws IOException {
            this.spec = spec;
            position = spec.position;
            if (position > size) throw new IOException("位置超出影片长度");
            end = spec.length == C.LENGTH_UNSET ? size : position + Math.min(size - position, spec.length);
            return end - position;
        }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (position >= end) return C.RESULT_END_OF_INPUT;
            if (!open || position == chunkEnd) {
                close();
                chunkEnd = Math.min(end, position + CHUNK - position % CHUNK);
                open = true;
                source.open(spec.subrange(position - spec.position, chunkEnd - position));
            }
            int n = source.read(buffer, offset, (int) Math.min(length, chunkEnd - position));
            if (n < 0) throw new IOException("源文件提前结束");
            position += n;
            return n;
        }
        @Override public Uri getUri() { return spec == null ? null : spec.uri; }
        @Override public void addTransferListener(TransferListener l) { source.addTransferListener(l); }
        @Override public void close() throws IOException {
            if (open) { open = false; source.close(); }
        }
    }
}
