package com.github.tvbox.osc.finder;

/**
 * 点播 / 直播的排序口径（顺带收敛附录 C4-1：两套排序谁覆盖谁）。
 *
 * <p>逐条对齐桌面 {@code build_subscription.py:933-987 pick_fastest()}：
 * <ul>
 *   <li>点播：{@code elapsed_ms} 升序；负值/缺失记 {@code 10^9} 排最后</li>
 *   <li>直播：<b>可达率优先，平均延迟次之</b>（{@code :948-956}）——
 *       设想 A 抽 10 条只通 1 条但均延迟 80ms，B 通 9 条但 400ms；
 *       纯按延迟会把 A 排前面，而 A 几乎不能看</li>
 *   <li>无 probe 或 {@code avg_ms < 0} 时平均延迟记 {@code 10^9}</li>
 *   <li>{@code --fast} 且有限量且全部无 probe 时，截断会退化成随机截取，必须告警（{@code :973-986}）</li>
 * </ul>
 *
 * <p>本类给出排序键与比较器；调用方把 {@code Finding} / 直播记录映射成键后排序，
 * 不改 {@code SourceFinder.rank()} 现有行为，两套口径可并存、由调用点选择。
 */
public final class RankKeys {

    /** 无有效数据时的"排最后"哨兵，与桌面 {@code 10 ** 9} 一致。 */
    public static final long MISSING = 1000000000L;

    private RankKeys() {
    }

    /** 点播排序键：响应耗时升序。 */
    public static long vodKey(long elapsedMs) {
        return elapsedMs >= 0 ? elapsedMs : MISSING;
    }

    /** 直播排序键：可达率降序、平均延迟升序。 */
    public static final class LiveKey implements Comparable<LiveKey> {
        public final double okRate;
        public final long avgMs;

        LiveKey(double okRate, long avgMs) {
            this.okRate = okRate;
            this.avgMs = avgMs;
        }

        @Override
        public int compareTo(LiveKey other) {
            int byRate = Double.compare(other.okRate, this.okRate); // 可达率高者在前
            if (byRate != 0) {
                return byRate;
            }
            return this.avgMs < other.avgMs ? -1
                    : (this.avgMs == other.avgMs ? 0 : 1);
        }
    }

    /**
     * @param okRate {@code alive / sampled}，无抽样传 0
     * @param avgMs  成功项平均延迟；无数据或负值传 -1
     */
    public static LiveKey liveKey(double okRate, long avgMs) {
        return new LiveKey(okRate, avgMs >= 0 ? avgMs : MISSING);
    }

    /** 快速模式下若有截断且没有任何 probe 数据，排序等于随机截取，需要提示用户。 */
    public static boolean fastModeDegradesToRandom(boolean fast, int limit, boolean anyProbe) {
        return fast && limit > 0 && !anyProbe;
    }
}
