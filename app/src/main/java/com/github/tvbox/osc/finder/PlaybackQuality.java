package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 播放期实测质量（设计文档 08 §10.7 · S2）。
 *
 * <p>★ 与 {@link ProbeResult} 的根本区别：ProbeResult 是播放前对 m3u8
 * <b>列表文件</b>做的 3 秒小样本「预测」；本类是起播后对<b>真实视频分片</b>的
 * 「观测」，只描述已经发生的事实，不作预测。
 *
 * <p>用户实测反馈：「40 分说会卡顿，但缓冲一下播放还是流畅」——原因正是
 * 起播缓冲不等于卡顿、且视频有缓冲机制。所以判级依据是
 * <b>首次可播之后发生了多少次 buffering</b>，而不是瞬时带宽或 TTFB；
 * 起播缓冲单独记为 {@code startupBufferMs}，不计入卡顿。
 *
 * <p>纯 JDK，不依赖 Android：采样点里的 buffering 用 boolean 传入，
 * 避免把 VideoView.STATE_* 常量带进可单测层。
 */
public final class PlaybackQuality {

    public static final int MIN_SAMPLES = 5;
    public static final int MINOR_MAX_REBUFFER_COUNT = 2;
    public static final long MINOR_MAX_REBUFFER_MS = 5000L;

    /** GOOD / MINOR / POOR / UNKNOWN —— 描述已发生的播放表现。 */
    public String grade = "UNKNOWN";
    public String sourceId = "";
    public String url = "";
    public int sampleCount = 0;
    public long bandwidthMedianBps = -1;
    public long bandwidthMinBps = -1;
    /** 首次可播之后的 buffering 次数（起播缓冲不算）。 */
    public int rebufferCount = 0;
    public long rebufferTotalMs = 0;
    /** 起播缓冲时长：用户看到的「缓冲一下」，单独记账。 */
    public long startupBufferMs = -1;
    public long windowMs = 0;
    public long finishedAt = 0;

    public static final class Sample {
        public final long atElapsed;
        public final long bandwidthBps;
        public final int bufferedPercent;
        public final boolean buffering;

        public Sample(long atElapsed, long bandwidthBps, int bufferedPercent, boolean buffering) {
            this.atElapsed = atElapsed;
            this.bandwidthBps = bandwidthBps;
            this.bufferedPercent = bufferedPercent;
            this.buffering = buffering;
        }
    }

    /**
     * 聚合一个观测窗口。{@code intervalMs} 是采样间隔，用于把 buffering 采样点
     * 折算成累计时长；不精确但足以区分「偶有缓冲」与「反复卡顿」。
     */
    public static PlaybackQuality aggregate(List<Sample> samples, long intervalMs,
                                            long startupBufferMs, long windowMs) {
        PlaybackQuality q = new PlaybackQuality();
        q.startupBufferMs = startupBufferMs;
        q.windowMs = windowMs;
        q.sampleCount = samples == null ? 0 : samples.size();
        if (samples == null || samples.isEmpty()) {
            q.grade = "UNKNOWN";
            return q;
        }

        List<Long> bws = new ArrayList<Long>();
        boolean prevBuffering = false;
        for (Sample s : samples) {
            if (s == null) continue;
            if (s.bandwidthBps > 0) bws.add(s.bandwidthBps);
            if (s.buffering) {
                if (!prevBuffering) q.rebufferCount++;
                q.rebufferTotalMs += Math.max(1L, intervalMs);
            }
            prevBuffering = s.buffering;
        }
        if (!bws.isEmpty()) {
            Collections.sort(bws);
            q.bandwidthMedianBps = median(bws);
            q.bandwidthMinBps = bws.get(0);
        }

        if (q.sampleCount < MIN_SAMPLES) {
            q.grade = "UNKNOWN";
        } else if (q.rebufferCount == 0) {
            q.grade = "GOOD";
        } else if (q.rebufferCount <= MINOR_MAX_REBUFFER_COUNT
                && q.rebufferTotalMs <= MINOR_MAX_REBUFFER_MS) {
            q.grade = "MINOR";
        } else {
            q.grade = "POOR";
        }
        return q;
    }

    private static long median(List<Long> sorted) {
        int n = sorted.size();
        if (n % 2 == 1) return sorted.get(n / 2);
        return (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2L;
    }

    /** 用户实际观感是否可接受，用于 S3 判断「预测差但实际流畅」。 */
    public boolean isAcceptable() {
        return "GOOD".equals(grade) || "MINOR".equals(grade);
    }

    /** 面向普通用户的「已发生」描述，绝不使用「预计 / 会」等预测措辞。 */
    public String userFacing() {
        StringBuilder sb = new StringBuilder("实测播放：");
        if ("UNKNOWN".equals(grade)) {
            sb.append("样本不足，暂不给结论");
            return sb.toString();
        }
        if ("GOOD".equals(grade)) {
            sb.append("全程无卡顿");
        } else if ("MINOR".equals(grade)) {
            sb.append("偶有 ").append(rebufferCount).append(" 次缓冲");
        } else {
            sb.append("缓冲 ").append(rebufferCount).append(" 次，播放不连贯");
        }
        if (bandwidthMedianBps > 0) {
            sb.append(" · 平均带宽 ").append(speedText(bandwidthMedianBps));
        }
        if (startupBufferMs > 0) {
            sb.append("\n起播缓冲 ").append(startupBufferMs / 1000L).append(" 秒后正常播放");
        }
        return sb.toString();
    }

    private static String speedText(long bytesPerSecond) {
        if (bytesPerSecond < 1024L) return bytesPerSecond + " B/s";
        if (bytesPerSecond < 1024L * 1024L) {
            return String.format(Locale.US, "%.0f KB/s", bytesPerSecond / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0));
    }
}
