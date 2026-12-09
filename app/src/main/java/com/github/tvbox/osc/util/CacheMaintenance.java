package com.github.tvbox.osc.util;

import android.content.Context;

import java.io.File;

/**
 * 启动期缓存自检（设计文档 08 · WP2）。
 *
 * <p>★ 取代原先 {@code App.onCreate} 里的 {@code FileUtils.cleanPlayerCache()}：
 * 那个调用每次冷启动都把 {@code ijkcaches/} 整个删掉，与
 * {@code IjkMediaPlayer} 里 {@code parse_cache_map=1} 的跨会话恢复语义直接冲突
 * ——索引刚写就被清，等于从未生效。
 *
 * <p>现在冷启动只做**配额淘汰**（不删有效索引），全部在后台 daemon 线程执行，
 * 主线程零 IO、零网络。显式的「清空缓存」仍由设置页触发，且需二次确认。
 */
public final class CacheMaintenance {

    private CacheMaintenance() {
    }

    public static void schedule(final Context context) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Context app = context.getApplicationContext();
                    File media = new File(FileUtils.getMediaCachePath());
                    if (!media.exists()) {
                        media.mkdirs();
                    }
                    IjkCacheManager.ensureIndex(media);
                    IjkCacheManager.evictTo(media, CachePolicy.ijkQuotaBytes(app));

                    // 旧版 <cacheDir>/ijkcaches 不迁移（键规则已变，旧 .map 与新键不匹配），
                    // 后台删除一次即可；thunder 是临时缓存，维持原有清理习惯。
                    File legacy = new File(FileUtils.getCachePath() + "/ijkcaches/");
                    if (legacy.exists()) {
                        FileUtils.cleanDirectory(legacy);
                    }
                    File thunder = new File(FileUtils.getCachePath() + "/thunder/");
                    if (thunder.exists()) {
                        FileUtils.cleanDirectory(thunder);
                    }
                    LOG.i("缓存自检完成: 配对 " + IjkCacheManager.pairCount(media)
                            + " 组, 占用 " + (IjkCacheManager.usedBytes(media) / 1024 / 1024) + "MB");
                } catch (Throwable th) {
                    LOG.i("缓存自检跳过: " + th.getClass().getSimpleName());
                }
            }
        }, "cache-maintenance");
        t.setDaemon(true);
        t.start();
    }
}
