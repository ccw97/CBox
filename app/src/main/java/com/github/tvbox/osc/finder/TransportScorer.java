package com.github.tvbox.osc.finder;

/**
 * 传输性能评分（规格 §3.4 / 设计文档 08 · WP3）。
 *
 * <p>与 {@link QualityScorer} **并存分列、不合并**：那个评的是「源里有没有可播内容」，
 * 这个评的是「这条线路此刻能不能流畅播」。合并后分数劣化时分不清是内容缺失还是链路慢。
 *
 * <p>罚分表逐条对齐规格；唯一未给定的 {@code penalty(httpCode != 206)} 在 P0 取 10，
 * 已在注释标明，待真机数据回来再定。
 */
public final class TransportScorer {

    public enum Level { FLUID, MARGINAL, RISKY, DEAD }

    /** 规格未给出具体罚分值，P0 取 10（不影响等级分界的可测性）。 */
    public static final int PENALTY_NOT_206 = 10;

    private TransportScorer() {
    }

    public static int penaltyMargin(double margin) {
        if (margin >= 2.0) return 0;
        if (margin >= 1.5) return 10;
        if (margin >= 1.0) return 25;
        if (margin >= 0.7) return 45;
        return 60;
    }

    public static int penaltyTtfb(long ttfbMs) {
        if (ttfbMs < 0) return 0;
        if (ttfbMs < 300) return 0;
        if (ttfbMs < 800) return 5;
        if (ttfbMs < 2000) return 15;
        return 25;
    }

    public static int penaltyJitter(double cv) {
        if (cv < 0) return 0;
        if (cv < 0.15) return 0;
        if (cv < 0.35) return 5;
        return 12;
    }

    public static int score(double throughputMargin, long ttfbMs, double jitterCv,
                            int httpCode) {
        int s = 100
                - penaltyMargin(throughputMargin)
                - penaltyTtfb(ttfbMs)
                - penaltyJitter(jitterCv)
                - (httpCode == 206 ? 0 : PENALTY_NOT_206);
        return s < 0 ? 0 : (s > 100 ? 100 : s);
    }

    public static Level level(int score) {
        if (score >= 80) return Level.FLUID;
        if (score >= 60) return Level.MARGINAL;
        if (score >= 40) return Level.RISKY;
        return Level.DEAD;
    }

    /** 观测边界（规格 §3.7）：只允许这些措辞，禁止断言源站限速或服务器性能。 */
    public static boolean isForbiddenWording(String text) {
        if (text == null) return false;
        return text.contains("源站限速") || text.contains("服务器性能差")
                || text.contains("已限速");
    }
}
