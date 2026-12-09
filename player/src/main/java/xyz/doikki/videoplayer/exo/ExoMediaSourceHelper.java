package xyz.doikki.videoplayer.exo;

import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.database.ExoDatabaseProvider;
import com.google.android.exoplayer2.ext.rtmp.RtmpDataSourceFactory;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.source.dash.DashMediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.source.rtsp.RtspMediaSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.cache.Cache;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;
import com.google.android.exoplayer2.upstream.cache.CacheKeyFactory;
import com.google.android.exoplayer2.upstream.cache.LeastRecentlyUsedCacheEvictor;
import com.google.android.exoplayer2.upstream.cache.SimpleCache;
import com.google.android.exoplayer2.util.PriorityTaskManager;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

import okhttp3.OkHttpClient;

public final class ExoMediaSourceHelper {
    public static final String HEADER_FORMAT = "TVBox-Format";

    private static ExoMediaSourceHelper sInstance;

    private final Context mAppContext;
    private OkHttpDataSource.Factory mHttpDataSourceFactory;
    private Cache mCache;
    private OkHttpClient mClient;

    /** ★ WP1 注入点：player 模块不能反向依赖 app，配置一律由 app 层 configureCache() 注入。 */
    private volatile boolean mCacheEnabled = false;
    private long mMaxCacheBytes = 512L * 1024L * 1024L;
    private CacheKeyFactory mCacheKeyFactory;
    private PriorityTaskManager mPriorityTaskManager;
    /** 播放专用 factory（不挂 PTM）。与预缓冲 factory 共享同一个 SimpleCache 与 CacheKeyFactory。 */
    private CacheDataSource.Factory mCacheDataSourceFactory;
    /** 预缓冲专用 factory（挂 PTM）。独立实例，避免下载的优先级挡住播放。 */
    private CacheDataSource.Factory mPrebufferDataSourceFactory;

    private ExoMediaSourceHelper(Context context) {
        mAppContext = context.getApplicationContext();
    }

    public static ExoMediaSourceHelper getInstance(Context context) {
        if (sInstance == null) {
            synchronized (ExoMediaSourceHelper.class) {
                if (sInstance == null) {
                    sInstance = new ExoMediaSourceHelper(context);
                }
            }
        }
        return sInstance;
    }

    public void setOkClient(OkHttpClient client) {
        mClient = client;
        mHttpDataSourceFactory = null;
    }

    /**
     * app 层注入缓存配置（WP1）。
     *
     * @param enabled 打开 isCache 闸门；false 时下面所有缓存代码都不可达
     * @param maxBytes SimpleCache 的 LRU 上限，<=0 保持默认 512MB
     * @param keyFactory 规范化缓存键；不得使用 DataSpec.position/length
     */
    public void configureCache(boolean enabled, long maxBytes, CacheKeyFactory keyFactory) {
        mCacheEnabled = enabled;
        if (maxBytes > 0) {
            mMaxCacheBytes = maxBytes;
        }
        mCacheKeyFactory = keyFactory;
        if (mPriorityTaskManager == null) {
            mPriorityTaskManager = new PriorityTaskManager();
        }
        // 容量/键变化后旧的 Cache 不能继续用；释放后下次惰性重建
        Cache old = mCache;
        mCache = null;
        mCacheDataSourceFactory = null;
        mPrebufferDataSourceFactory = null;
        if (old != null) {
            try {
                old.release();
            } catch (Throwable ignored) {
            }
        }
    }

    public boolean isCacheEnabled() {
        return mCacheEnabled;
    }

    public void setPriorityTaskManager(PriorityTaskManager manager) {
        mPriorityTaskManager = manager;
    }

    /** 供 HlsPrebuffer 复用同一个 factory —— 必须是同一实例，命中才有意义。 */
    public CacheDataSource.Factory cacheDataSourceFactory() {
        if (mCacheDataSourceFactory == null) {
            mCacheDataSourceFactory = buildCacheDataSourceFactory();
        }
        return mCacheDataSourceFactory;
    }

    public MediaSource getMediaSource(String uri) {
        return getMediaSource(uri, null, false);
    }

    public MediaSource getMediaSource(String uri, Map<String, String> headers) {
        return getMediaSource(uri, headers, false);
    }

    public MediaSource getMediaSource(String uri, boolean isCache) {
        return getMediaSource(uri, null, isCache);
    }

    public MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache) {
        return getMediaSource(uri, headers, isCache, inferContentType(uri, headers));
    }

    public MediaSource getHlsMediaSource(String uri, Map<String, String> headers) {
        return getMediaSource(uri, headers, false, C.TYPE_HLS);
    }

    private MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache, int contentType) {
        Uri contentUri = Uri.parse(uri);
        if ("rtmp".equals(contentUri.getScheme())) {
            return new ProgressiveMediaSource.Factory(new RtmpDataSourceFactory(null))
                    .createMediaSource(MediaItem.fromUri(contentUri));
        } else if ("rtsp".equals(contentUri.getScheme())) {
            return new RtspMediaSource.Factory().createMediaSource(MediaItem.fromUri(contentUri));
        }
        DataSource.Factory factory;
        if (isCache) {
            factory = getCacheDataSourceFactory();
        } else {
            factory = getDataSourceFactory();
        }
        applyHeaders(headers);
        switch (contentType) {
            case C.TYPE_DASH:
                return new DashMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(contentUri));
            case C.TYPE_HLS:
                return new HlsMediaSource.Factory(factory)
                        .setLoadErrorHandlingPolicy(new HlsErrorHandlingPolicy())  // 设置自定义错误处理策略，跳过坏的切片
                        .createMediaSource(MediaItem.fromUri(contentUri));
            default:
            case C.TYPE_OTHER:
                return new ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(contentUri));
        }
    }

    private int inferContentType(String fileName, Map<String, String> headers) {
        int formatType = inferFormatContentType(headers);
        if (formatType != C.TYPE_OTHER) {
            return formatType;
        }
        fileName = fileName.toLowerCase();
        if (fileName.contains(".mpd") || fileName.contains("type=mpd") || fileName.contains("type=dash") || fileName.contains("format=mpd") || fileName.contains("format=dash")) {
            return C.TYPE_DASH;
        } else if (isHlsUri(fileName)) {
            return C.TYPE_HLS;
        } else {
            return C.TYPE_OTHER;
        }
    }

    private int inferFormatContentType(Map<String, String> headers) {
        if (headers == null || !headers.containsKey(HEADER_FORMAT)) {
            return C.TYPE_OTHER;
        }
        String format = headers.get(HEADER_FORMAT);
        if (format == null) {
            return C.TYPE_OTHER;
        }
        format = format.trim().toLowerCase();
        if (format.equals("hls") || format.contains("mpegurl") || format.contains("m3u8")) {
            return C.TYPE_HLS;
        }
        if (format.equals("dash") || format.equals("mpd") || format.contains("dash+xml")) {
            return C.TYPE_DASH;
        }
        return C.TYPE_OTHER;
    }

    private boolean isHlsUri(String uri) {
        if (isAudioUri(uri)) {
            return false;
        }
        if (uri.contains("m3u8") || uri.contains("type=hls") || uri.contains("format=hls")) {
            return true;
        }
        Uri parsedUri = Uri.parse(uri);
        String path = parsedUri.getPath();
        if (path == null) {
            return false;
        }
        path = path.toLowerCase();
        return path.endsWith("/live.php") || path.contains("/live/");
    }

    private boolean isAudioUri(String uri) {
        Uri parsedUri = Uri.parse(uri);
        String path = parsedUri.getPath();
        if (path == null) {
            path = uri;
        }
        path = path.toLowerCase();
        return path.endsWith(".mp3")
                || path.endsWith(".m4a")
                || path.endsWith(".aac")
                || path.endsWith(".flac")
                || path.endsWith(".wav")
                || path.endsWith(".ogg")
                || path.endsWith(".opus")
                || path.endsWith(".amr");
    }

    private CacheDataSource.Factory getCacheDataSourceFactory() {
        return cacheDataSourceFactory();
    }

    private CacheDataSource.Factory buildCacheDataSourceFactory() {
        if (mCache == null) {
            mCache = newCache();
        }
        CacheDataSource.Factory factory = new CacheDataSource.Factory()
                .setCache(mCache)
                .setUpstreamDataSourceFactory(getDataSourceFactory())
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
        // ★ 规范化键：剥 token/expires 等易变参数；键里绝不含 position/length
        if (mCacheKeyFactory != null) {
            factory.setCacheKeyFactory(mCacheKeyFactory);
        }
        // ★ 真机修复（11-19）：播放 factory 绝不挂 PTM。
        // Exo 的 PTM 语义是「数值越小优先级越高」：HlsDownloader 走
        // createDataSourceForDownloading() 会注册 C.PRIORITY_DOWNLOAD(-1000)，
        // 播放走 createDataSource() 是 C.PRIORITY_PLAYBACK(0)。
        // 本工程是「边预缓冲边播放」，若共用挂了 PTM 的 factory，下载会长期占住
        // 最高优先级，播放侧 PriorityDataSource.proceedOrThrow(0) 抛
        // PriorityTooLowException → ExoPlaybackException: Source error → 永远转菊花。
        // PTM 改由 prebufferDataSourceFactory() 单独承载，播放不受其约束。
        return factory;
    }

    /**
     * 供 HlsPrebuffer 使用：与播放 factory 共享同一个 {@link Cache} 实例和
     * {@link CacheKeyFactory}，因此预缓冲落盘的分片仍能被播放命中。
     * ★ 只有这个 factory 挂 PTM，带宽仲裁仅作用于预缓冲内部，不波及播放。
     */
    public CacheDataSource.Factory prebufferDataSourceFactory() {
        if (mPrebufferDataSourceFactory == null) {
            if (mCache == null) {
                mCache = newCache();
            }
            CacheDataSource.Factory factory = new CacheDataSource.Factory()
                    .setCache(mCache)
                    .setUpstreamDataSourceFactory(getDataSourceFactory())
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
            if (mCacheKeyFactory != null) {
                factory.setCacheKeyFactory(mCacheKeyFactory);
            }
            if (mPriorityTaskManager == null) {
                mPriorityTaskManager = new PriorityTaskManager();
            }
            factory.setUpstreamPriorityTaskManager(mPriorityTaskManager);
            mPrebufferDataSourceFactory = factory;
        }
        return mPrebufferDataSourceFactory;
    }

    private Cache newCache() {
        return new SimpleCache(
                new File(externalCacheDir(), "exo-video-cache"),//缓存目录
                new LeastRecentlyUsedCacheEvictor(mMaxCacheBytes),//容量由 app 层注入
                new ExoDatabaseProvider(mAppContext));
    }

    private File externalCacheDir()
    {
        File externalCacheDir = mAppContext.getExternalCacheDir();
        if (externalCacheDir == null){
            externalCacheDir = mAppContext.getCacheDir();
        }
        return externalCacheDir;
    }
    /**
     * Returns a new DataSource factory.
     *
     * @return A new DataSource factory.
     */
    private DataSource.Factory getDataSourceFactory() {
        return new com.google.android.exoplayer2.upstream.DefaultDataSourceFactory(mAppContext, getHttpDataSourceFactory());
    }

    /**
     * Returns a new HttpDataSource factory.
     *
     * @return A new HttpDataSource factory.
     */
    private OkHttpDataSource.Factory getHttpDataSourceFactory() {
        if (mHttpDataSourceFactory == null) {
            OkHttpClient client = mClient != null ? mClient : new OkHttpClient.Builder().build();
            mHttpDataSourceFactory = new OkHttpDataSource.Factory(client);
        }
        return mHttpDataSourceFactory;
    }

    /** ★ WP1：预缓冲在播放 MediaSource 构建之前启动，需要先把播放 headers 应用到 upstream。 */
    public void applyRequestHeaders(Map<String, String> headers) {
        getHttpDataSourceFactory();
        applyHeaders(headers);
    }

    private void applyHeaders(Map<String, String> headers) {
        Map<String, String> requestHeaders = new HashMap<>();
        String userAgent = null;
        if (headers != null && headers.size() > 0) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String key = entry.getKey();
                String value = entry.getValue();
                if (TextUtils.isEmpty(key) || TextUtils.isEmpty(value)) {
                    continue;
                }
                if (HEADER_FORMAT.equalsIgnoreCase(key)) {
                    continue;
                }
                if ("User-Agent".equalsIgnoreCase(key)) {
                    userAgent = value.trim();
                } else {
                    requestHeaders.put(key, value.trim());
                }
            }
        }
        mHttpDataSourceFactory.setUserAgent(userAgent);
        mHttpDataSourceFactory.setDefaultRequestProperties(requestHeaders);
    }

    public void setCache(Cache cache) {
        this.mCache = cache;
    }
}
