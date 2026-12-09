package com.github.tvbox.osc.util;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * 播放缓存统一策略（设计文档 08 · S0）。
 *
 * <p>★ 真值来源唯一：所有开关/配额都存在独立 SharedPreferences {@code media_cache_policy}，
 * **不往 {@link HawkConfig} 加键**，避免出现「Hawk 一份、SP 一份」两个真值源。
 * 设置页与播放层都只通过本类的 getter/setter 读写。
 *
 * <p>实施说明（相对设计稿的一处简化）：`EXO_CACHE_ENABLED` 统一默认 **true**，
 * 取消「新装 true / 升级 false」的迁移判定——那个判定要读 Hawk 内部状态，跨版本不可靠；
 * 而且默认 false 等于把刚打开的 isCache 闸门又关上，功能不会生效。
 * 缓存只影响命中率、不改变播放结果，老用户升级无功能风险；用户可在设置页关闭。
 */
public final class CachePolicy {

    private static final String SP_NAME = "media_cache_policy";

    public static final String KEY_EXO_CACHE_ENABLED = "exo_cache_enabled";
    public static final String KEY_PREBUFFER_PERCENT = "prebuffer_target_percent";
    public static final String KEY_PREBUFFER_THREADS = "prebuffer_threads";
    public static final String KEY_IJK_CACHE_MODE = "ijk_cache_mode";       // 0=BYTES 1=PERCENT 2=DURATION
    public static final String KEY_IJK_CACHE_VALUE = "ijk_cache_value";
    public static final String KEY_IJK_QUOTA_MB = "ijk_cache_quota_mb";

    public static final boolean DEFAULT_EXO_CACHE_ENABLED = true;
    public static final int DEFAULT_PREBUFFER_PERCENT = 30;
    public static final int DEFAULT_PREBUFFER_THREADS = 8;
    public static final long MAX_EXO_CACHE_BYTES = 2L * 1024L * 1024L * 1024L;
    public static final long LOW_STORAGE_THRESHOLD = 4L * 1024L * 1024L * 1024L;
    public static final int DEFAULT_IJK_QUOTA_MB = 512;

    private CachePolicy() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
    }

    public static boolean exoCacheEnabled(Context context) {
        return sp(context).getBoolean(KEY_EXO_CACHE_ENABLED, DEFAULT_EXO_CACHE_ENABLED);
    }

    public static void setExoCacheEnabled(Context context, boolean value) {
        sp(context).edit().putBoolean(KEY_EXO_CACHE_ENABLED, value).apply();
    }

    public static int prebufferTargetPercent(Context context) {
        int v = sp(context).getInt(KEY_PREBUFFER_PERCENT, DEFAULT_PREBUFFER_PERCENT);
        return v < 5 ? 5 : (v > 100 ? 100 : v);
    }

    public static void setPrebufferTargetPercent(Context context, int value) {
        sp(context).edit().putInt(KEY_PREBUFFER_PERCENT, value).apply();
    }

    public static int prebufferThreads(Context context) {
        int v = sp(context).getInt(KEY_PREBUFFER_THREADS, DEFAULT_PREBUFFER_THREADS);
        return v < 1 ? 1 : (v > 16 ? 16 : v);
    }

    /**
     * SimpleCache 上限：min(2GB, 可用存储 × 0.5)；可用空间 <4GB 时再减半。
     * 用 {@code File.getUsableSpace()}（不引入 StatFs 版本差异），必须在后台调用。
     */
    public static long maxExoCacheBytes(Context context) {
        long usable;
        try {
            usable = new File(context.getFilesDir().getAbsolutePath()).getUsableSpace();
        } catch (Throwable ignored) {
            usable = LOW_STORAGE_THRESHOLD;
        }
        long cap = Math.min(MAX_EXO_CACHE_BYTES, Math.max(0L, usable / 2L));
        if (usable > 0 && usable < LOW_STORAGE_THRESHOLD) {
            cap /= 2L;
        }
        return Math.max(64L * 1024L * 1024L, cap);
    }

    public static int ijkCacheMode(Context context) {
        int v = sp(context).getInt(KEY_IJK_CACHE_MODE, 0);
        return v < 0 || v > 2 ? 0 : v;
    }

    public static int ijkCacheValue(Context context) {
        return sp(context).getInt(KEY_IJK_CACHE_VALUE, 30);
    }

    public static long ijkQuotaBytes(Context context) {
        int mb = sp(context).getInt(KEY_IJK_QUOTA_MB, DEFAULT_IJK_QUOTA_MB);
        if (mb < 64) {
            mb = 64;
        }
        if (mb > 4096) {
            mb = 4096;
        }
        return (long) mb * 1024L * 1024L;
    }

    /** 单文件缓存容量：按内容长度 × 比例，下限 256MB，上限取剩余存储一半与配额较小者。 */
    public static long ijkFileCapacity(Context context, long contentLength) {
        long ratio = ijkCacheMode(context) == 0 ? 30L : (long) ijkCacheValue(context);
        long byLength = contentLength > 0 ? contentLength * ratio / 100L : 0L;
        long cap = Math.max(256L * 1024L * 1024L, byLength);
        long usable;
        try {
            usable = new File(context.getFilesDir().getAbsolutePath()).getUsableSpace();
        } catch (Throwable ignored) {
            usable = LOW_STORAGE_THRESHOLD;
        }
        long ceiling = Math.min(ijkQuotaBytes(context), Math.max(0L, usable / 2L));
        if (ceiling > 0) {
            cap = Math.min(cap, ceiling);
        }
        return cap;
    }
}
