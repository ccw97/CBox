package xyz.doikki.videoplayer.exo;

import android.os.Handler;
import android.os.Looper;

import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.offline.Downloader;
import com.google.android.exoplayer2.source.hls.offline.HlsDownloader;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * m3u8 预缓冲（设计文档 08 · WP1）。
 *
 * <p>★ API 以本机 Exo 2.19.1 的 {@code javap} 实测为准：
 * <b>该版本没有 {@code HlsDownloader.Factory}</b>，真实构造是
 * {@code new HlsDownloader(MediaItem, CacheDataSource.Factory, Executor)}。
 * 规格 §1.2 里的 {@code new HlsDownloader.Factory(...).create(...)} 是旧版写法，直接照抄会编译失败。
 *
 * <p>★ 真机修正（11-19）：预缓冲用的是 {@code ExoMediaSourceHelper.prebufferDataSourceFactory()}，
 * 与播放 factory 是<b>不同实例</b>，但共享同一个 {@code SimpleCache} 与 {@code CacheKeyFactory}
 * —— 缓存命中靠 Cache 实例与 key，不靠 factory 实例。这样 PTM 只约束预缓冲，
 * 不会出现「下载占住 -1000 优先级，播放 proceedOrThrow(0) 被挡」而永远转菊花。
 */
public final class HlsPrebuffer {

    public interface Callback {
        void onProgress(int percent, long bytes);

        /** @param reason TARGET / CANCELLED / ERROR / NO_NET / DONE */
        void onDone(boolean reachedTarget, String reason);
    }

    public static final class Session {
        private final HlsDownloader downloader;
        private final ExecutorService pool;
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean finished = new AtomicBoolean(false);

        Session(HlsDownloader downloader, ExecutorService pool) {
            this.downloader = downloader;
            this.pool = pool;
        }

        /** 永久取消；调用后 {@code download()} 不可重入。 */
        public void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                try {
                    downloader.cancel();
                } catch (Throwable ignored) {
                }
            }
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        public boolean isRunning() {
            return !finished.get() && !cancelled.get();
        }

        void release() {
            finished.set(true);
            pool.shutdownNow();
        }
    }

    private HlsPrebuffer() {
    }

    /**
     * @param factory 预缓冲专用 factory（挂 PTM），须与播放 factory 共享同一个 SimpleCache
     * @param targetPercent 到达该百分比即取消；用 {@code percentDownloaded} 判定，不用字节累计
     */
    public static Session start(final MediaItem item, final CacheDataSource.Factory factory,
                                final int targetPercent, final int threads, final Callback callback) {
        final int n = threads < 1 ? 1 : (threads > 16 ? 16 : threads);
        final ExecutorService pool = Executors.newFixedThreadPool(n);
        // javap 实测构造：HlsDownloader(MediaItem, CacheDataSource.Factory, Executor)
        final HlsDownloader downloader = new HlsDownloader(item, factory, pool);
        final Session session = new Session(downloader, pool);
        final Handler main = new Handler(Looper.getMainLooper());

        pool.execute(new Runnable() {
            @Override
            public void run() {
                String reason = "DONE";
                // 匿名内部类不能改写外部局部变量，用原子布尔承载达标标记
                final java.util.concurrent.atomic.AtomicBoolean reached =
                        new java.util.concurrent.atomic.AtomicBoolean(false);
                try {
                    downloader.download(new Downloader.ProgressListener() {
                        @Override
                        public void onProgress(long contentLength, long bytesDownloaded,
                                               float percentDownloaded) {
                            // contentLength 可能为 C.LENGTH_UNSET；percent 可能为 C.PERCENTAGE_UNSET(-1)
                            final int percent = percentDownloaded < 0f ? -1 : (int) percentDownloaded;
                            if (callback != null) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        callback.onProgress(percent, bytesDownloaded);
                                    }
                                });
                            }
                            if (percent >= targetPercent && !session.isCancelled()) {
                                reached.set(true);
                                session.cancel();
                                // 官方要求：cancel 后立即中断下载线程
                                Thread.currentThread().interrupt();
                            }
                        }
                    });
                } catch (InterruptedException e) {
                    reason = session.isCancelled() ? "CANCELLED" : "ERROR";
                } catch (IOException e) {
                    reason = "ERROR";
                } catch (Throwable e) {
                    reason = "ERROR";
                } finally {
                    if (reached.get()) {
                        reason = "TARGET";
                    } else if (session.isCancelled()) {
                        reason = "CANCELLED";
                    }
                    session.release();
                }
                final boolean finalReached = reached.get();
                final String finalReason = reason;
                if (callback != null) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onDone(finalReached, finalReason);
                        }
                    });
                }
            }
        });
        return session;
    }
}
