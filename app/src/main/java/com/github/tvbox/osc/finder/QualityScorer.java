package com.github.tvbox.osc.finder;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 资源可用度评分（方案 FR-10，第一版）。
 *
 * <p>公式与判据逐条对齐桌面 {@code source_probe.py:1602-1631}，不得擅自"优化"：
 * <pre>
 *   r_rate  = resolved / sampled
 *   effective = playable + blocked * 0.6
 *   p_rate  = min(1.0, effective / sampled)
 *   score   = r_rate * 55 + p_rate * 30
 *           + min(lines, 3) / 3 * 5
 *           + (episodes >= 20 ? 10 : (episodes > 0 ? 5 : 0))
 *   if sampled &lt; 3: score *= 0.92
 *   grade   = &gt;=80 优 / &gt;=60 良 / &gt;=40 一般 / else 差
 *   ok      = resolved &gt; 0 and (playable &gt; 0 or blocked &gt; 0)
 * </pre>
 *
 * <p>⚠️ Python 的 {@code round()} 是银行家舍入（half-even），Java 的 {@code Math.round()}
 * 是 half-up，恰好落在 .5 时会差 1 分。这里用 {@link RoundingMode#HALF_EVEN} 严格对齐。
 *
 * <p>纯 JDK 实现，不依赖 android.* / 网络；取数（搜索、详情、直链解析、Range 探测）
 * 由 M2 接线到 {@code SourceViewModel} / {@code Spider} 后调用本类。
 */
public final class QualityScorer {

    /** 直链解析成功率权重：解析不出来 = 完全看不了。 */
    public static final int WEIGHT_RESOLVED = 55;
    /** 探测可播率权重。 */
    public static final int WEIGHT_PLAYABLE = 30;
    /** 线路数权重（最多 3 条线路给满）。 */
    public static final int WEIGHT_LINES = 5;
    /** 集数权重。 */
    public static final int WEIGHT_EPISODES = 10;
    /** 403 防盗链按 0.6 折计入，不清零。 */
    public static final double BLOCKED_FACTOR = 0.6;
    /** 样本不足 3 条时的置信度折扣。 */
    public static final double SMALL_SAMPLE_DISCOUNT = 0.92;
    public static final int SMALL_SAMPLE_THRESHOLD = 3;

    private QualityScorer() {
    }

    /** 评分结果。字段为 public final，便于 Gson 序列化；proguard 需 keep（见 §13.8 教训）。 */
    public static final class QualityReport {
        public final int sampled;
        public final int resolved;
        public final int playable;
        public final int blocked;
        public final int score;
        public final String grade;
        public final boolean ok;
        public final String note;

        QualityReport(int sampled, int resolved, int playable, int blocked,
                      int score, String grade, boolean ok, String note) {
            this.sampled = sampled;
            this.resolved = resolved;
            this.playable = playable;
            this.blocked = blocked;
            this.score = score;
            this.grade = grade;
            this.ok = ok;
            this.note = note;
        }
    }

    /**
     * 计算可用度评分。
     *
     * @param sampled  实际抽样集数（桌面为最多 2 线路 × 首/中/尾 3 集 = 6）
     * @param resolved 成功解析出直链的集数
     * @param playable 探测可播的集数
     * @param blocked  403 防盗链拦下的集数
     * @param lines    线路数
     * @param episodes 总集数
     */
    public static QualityReport score(int sampled, int resolved, int playable,
                                      int blocked, int lines, int episodes) {
        if (sampled <= 0) {
            return new QualityReport(0, resolved, playable, blocked, 0, "差", false,
                    "没有抽到任何剧集，无法评估");
        }
        double rRate = (double) resolved / sampled;
        double effective = playable + blocked * BLOCKED_FACTOR;
        double pRate = Math.min(1.0, effective / sampled);

        double score = rRate * WEIGHT_RESOLVED + pRate * WEIGHT_PLAYABLE;
        score += (double) Math.min(lines, 3) / 3 * WEIGHT_LINES;
        if (episodes >= 20) {
            score += WEIGHT_EPISODES;
        } else if (episodes > 0) {
            score += WEIGHT_EPISODES / 2.0;
        }
        if (sampled < SMALL_SAMPLE_THRESHOLD) {
            score *= SMALL_SAMPLE_DISCOUNT;
        }

        int rounded = BigDecimal.valueOf(score)
                .setScale(0, RoundingMode.HALF_EVEN)
                .intValue();
        String grade = gradeOf(rounded);
        boolean ok = resolved > 0 && (playable > 0 || blocked > 0);
        return new QualityReport(sampled, resolved, playable, blocked,
                rounded, grade, ok, noteOf(resolved, playable, blocked));
    }

    private static String gradeOf(int score) {
        if (score >= 80) {
            return "优";
        }
        if (score >= 60) {
            return "良";
        }
        if (score >= 40) {
            return "一般";
        }
        return "差";
    }

    /** 五类结论，文案对齐 {@code source_probe.py:1633-1645}。 */
    private static String noteOf(int resolved, int playable, int blocked) {
        if (resolved == 0) {
            return "一条直链都没解析出来，该站点的播放页可能需专用解析器/WebView";
        }
        if (playable == 0 && blocked > 0) {
            return blocked + " 条被 403 防盗链拦下。这不是死链：播放器带对 Referer 时多数能播，实际可用度应高于本分数";
        }
        if (playable == 0) {
            return "能解析出直链，但探测全部失败——地址可能已过期";
        }
        if (playable + blocked < resolved) {
            return (resolved - playable - blocked) + " 条探测失败，换线路可提高成功率";
        }
        return "抽样全部可探";
    }
}
