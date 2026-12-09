package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.List;

/**
 * 预测 ↔ 实测的反馈校准（设计文档 08 §10.7 · S3）。
 *
 * <p>用户 11-17 实测：「40 分说会卡顿，但仍使用后缓冲一下播放还是流畅」。
 * 这类「预测差但实际可接受」的样本，正是校准数据。本类把它们配对记账，
 * 当某个源<b>连续</b>多次误报时，抑制该源后续的劝退提示。
 *
 * <p>★ 有意<b>不修改分数</b>：把 40 分强行抬到 80 分只是给错误数据化妆，
 *   会让假阳性更难被发现。校准只作用于「要不要用这个结论去打断用户」，
 *   分数与实测结果都原样留痕在 JSON 里。
 *
 * <p>纯 JDK，可单测；文件读写在 {@code QualityStore}。
 */
public final class QualityFeedback {

    public static final int DEFAULT_WINDOW = 8;
    public static final int DEFAULT_THRESHOLD = 3;
    /** 预测分数低于此值视为「预测差」。 */
    public static final int MISPREDICT_SCORE_MAX = 50;

    public static final class Entry {
        public String sourceId = "";
        public String urlKey = "";
        public int predictedScore = -1;
        public String predictedLevel = "";
        public String actualGrade = "";
        public long at = 0;
    }

    private QualityFeedback() {
    }

    /** 一条记录是否属于「预测差、实际却可接受」的误报。 */
    public static boolean isFalseAlarm(Entry e) {
        return e != null
                && e.predictedScore >= 0
                && e.predictedScore <= MISPREDICT_SCORE_MAX
                && ("GOOD".equals(e.actualGrade) || "MINOR".equals(e.actualGrade));
    }

    /**
     * 该源最近 {@code window} 条记录里，<b>末尾连续</b> {@code threshold} 条
     * 都是误报 → 抑制提示。任何一条非误报都会打断连续计数，避免偶然一次
     * 预测准了就被永久关掉提示。
     */
    public static boolean shouldSuppress(List<Entry> entries, String sourceId,
                                         int window, int threshold) {
        List<Entry> recent = recent(entries, sourceId, window);
        if (recent.size() < threshold || threshold <= 0) return false;
        int streak = 0;
        for (int i = recent.size() - 1; i >= 0; i--) {
            if (!isFalseAlarm(recent.get(i))) break;
            streak++;
            if (streak >= threshold) return true;
        }
        return false;
    }

    /** 按时间顺序取某源最近 window 条（入参不要求有序，这里按 at 稳定排序）。 */
    public static List<Entry> recent(List<Entry> entries, String sourceId, int window) {
        List<Entry> picked = new ArrayList<Entry>();
        if (entries == null || window <= 0) return picked;
        for (Entry e : entries) {
            if (e != null && sourceId != null && sourceId.equals(e.sourceId)) {
                picked.add(e);
            }
        }
        // 记录本身按 append 顺序写入，这里只做轻量稳定排序，避免依赖调用方顺序
        for (int i = 1; i < picked.size(); i++) {
            for (int j = i; j > 0 && picked.get(j).at < picked.get(j - 1).at; j--) {
                Entry t = picked.get(j);
                picked.set(j, picked.get(j - 1));
                picked.set(j - 1, t);
            }
        }
        while (picked.size() > window) picked.remove(0);
        return picked;
    }

    /** 供日志 / 报告回看的一句话摘要，不编造结论。 */
    public static String brief(List<Entry> entries, String sourceId, int window) {
        List<Entry> recent = recent(entries, sourceId, window);
        int alarms = 0;
        for (Entry e : recent) if (isFalseAlarm(e)) alarms++;
        return sourceId + "：最近 " + recent.size() + " 条，误报 " + alarms + " 条";
    }
}
