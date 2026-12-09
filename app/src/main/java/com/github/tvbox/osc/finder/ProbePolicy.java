package com.github.tvbox.osc.finder;

import android.content.Context;
import android.content.SharedPreferences;

/** WP3 探测配置：独立 SharedPreferences，不污染 HawkConfig（设计文档 08 §7）。 */
public final class ProbePolicy {

    private static final String SP_NAME = "probe_policy";
    private static final String KEY_ENABLED = "probe_enabled";
    private static final String KEY_TTL_MIN = "probe_ttl_min";
    private static final String KEY_TIP_ACCEPTED = "probe_tip_accepted";
    private static final String KEY_TIP_ALWAYS = "probe_tip_always";
    private static final String KEY_SAMPLE_MB = "probe_sample_mb";
    private static final String KEY_OBSERVE_SEC = "quality_observe_sec";
    private static final String KEY_SUPPRESS_THRESHOLD = "quality_suppress_threshold";

    public static final int DEFAULT_TTL_MIN = 10;      // 审阅意见 3 指定
    public static final int DEFAULT_SAMPLE_MB = 4;     // P0 小样本，验收后再调 50
    /** S2：起播后的实测窗口；30 秒足以区分「偶有缓冲」与「反复卡顿」。 */
    public static final int DEFAULT_OBSERVE_SEC = 30;
    /** S3：某源连续多少次「预测差但实际流畅」后抑制劝退提示。 */
    public static final int DEFAULT_SUPPRESS_THRESHOLD = 3;

    private ProbePolicy() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
    }

    public static boolean enabled(Context c) {
        return sp(c).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_ENABLED, v).apply();
    }

    public static long ttlMs(Context c) {
        int min = sp(c).getInt(KEY_TTL_MIN, DEFAULT_TTL_MIN);
        if (min < 1) min = 1;
        if (min > 120) min = 120;
        return (long) min * 60L * 1000L;
    }

    public static boolean tipAccepted(Context c) {
        return sp(c).getBoolean(KEY_TIP_ACCEPTED, false);
    }

    public static void setTipAccepted(Context c) {
        sp(c).edit().putBoolean(KEY_TIP_ACCEPTED, true).apply();
    }

    public static boolean tipAlways(Context c) {
        return sp(c).getBoolean(KEY_TIP_ALWAYS, false);
    }

    public static long sampleBytes(Context c) {
        int mb = sp(c).getInt(KEY_SAMPLE_MB, DEFAULT_SAMPLE_MB);
        if (mb < 1) mb = 1;
        if (mb > 50) mb = 50;
        return (long) mb * 1024L * 1024L;
    }

    /** S2 播放期观测窗口（毫秒），限定 10~120 秒。 */
    public static long observeMs(Context c) {
        int sec = sp(c).getInt(KEY_OBSERVE_SEC, DEFAULT_OBSERVE_SEC);
        if (sec < 10) sec = 10;
        if (sec > 120) sec = 120;
        return (long) sec * 1000L;
    }

    /** S3 抑制阈值，限定 2~10 次，避免一次误报就永久关掉提示。 */
    public static int suppressThreshold(Context c) {
        int n = sp(c).getInt(KEY_SUPPRESS_THRESHOLD, DEFAULT_SUPPRESS_THRESHOLD);
        if (n < 2) n = 2;
        if (n > 10) n = 10;
        return n;
    }
}
