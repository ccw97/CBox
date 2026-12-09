package com.github.tvbox.osc.finder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 直播抽样测流的统计与淘汰判据（方案 3.5）。
 *
 * <p>逐条对齐桌面 {@code build_subscription.py:450-485}：
 * <ul>
 *   <li>三态：{@code alive}（ok=true）、{@code blocked_403}、{@code dead}</li>
 *   <li>{@code ok_rate = round(alive / sampled, 3)}</li>
 *   <li>{@code avg_ms / p50_ms / min_ms / max_ms} <b>只统计成功项</b>，
 *       把超时的 12000ms 算进平均会得到一个毫无意义的数</li>
 *   <li>{@code p50 = sorted_ms[n / 2]}</li>
 *   <li><b>只有「alive=0 且 blocked=0 且 dead&gt;0」才判不可用</b>——
 *       403 是防盗链，客户端配 UA/header 有机会可播，单独记账不判死</li>
 * </ul>
 *
 * <p>单流探测本身（{@code Range: bytes=0-2047}、timeout 12s、read 512B，见 {@code :526-554}）
 * 需要网络上下文，由 M2 接线；本类只消费探测结果，纯 JDK。
 */
public final class LiveProbeStats {

    private LiveProbeStats() {
    }

    /** 一条频道的探测结果。status 为 HTTP 状态码，非 HTTP 失败为 0。 */
    public static final class ProbeItem {
        public final String name;
        public final boolean ok;
        public final int status;
        public final long ms;   // -1 表示无有效耗时

        public ProbeItem(String name, boolean ok, int status, long ms) {
            this.name = name == null ? "" : name;
            this.ok = ok;
            this.status = status;
            this.ms = ms;
        }
    }

    /** 汇总结果。字段名与桌面 {@code rec["probe"]} 对齐，便于报告 JSON 直接映射。 */
    public static final class Summary {
        public final int sampled;
        public final int alive;
        public final int blocked403;
        public final int dead;
        public final double okRate;
        public final long avgMs;
        public final long p50Ms;
        public final long minMs;
        public final long maxMs;
        public final boolean usable;
        public final List<ProbeItem> detail;

        Summary(int sampled, int alive, int blocked403, int dead, double okRate,
                long avgMs, long p50Ms, long minMs, long maxMs,
                boolean usable, List<ProbeItem> detail) {
            this.sampled = sampled;
            this.alive = alive;
            this.blocked403 = blocked403;
            this.dead = dead;
            this.okRate = okRate;
            this.avgMs = avgMs;
            this.p50Ms = p50Ms;
            this.minMs = minMs;
            this.maxMs = maxMs;
            this.usable = usable;
            this.detail = detail;
        }
    }

    public static Summary summarize(List<ProbeItem> items) {
        List<ProbeItem> source = items == null
                ? new ArrayList<ProbeItem>() : new ArrayList<ProbeItem>(items);
        int alive = 0;
        int blocked = 0;
        int dead = 0;
        List<Long> msOk = new ArrayList<Long>();
        for (ProbeItem it : source) {
            if (it.ok) {
                alive++;
                if (it.ms >= 0) {
                    msOk.add(it.ms);
                }
            } else if (it.status == 403) {
                blocked++;
            } else {
                dead++;
            }
        }
        Collections.sort(msOk);
        int nOk = msOk.size();
        long sum = 0;
        for (Long v : msOk) {
            sum += v;
        }
        double rate = source.isEmpty() ? 0.0
                : round3((double) alive / source.size());
        long avg = nOk == 0 ? -1 : sum / nOk;
        long p50 = nOk == 0 ? -1 : msOk.get(nOk / 2);
        long min = nOk == 0 ? -1 : msOk.get(0);
        long max = nOk == 0 ? -1 : msOk.get(nOk - 1);

        // 只有全死才算不可用；403 单独记账不判死
        boolean usable = !(alive == 0 && blocked == 0 && dead > 0);

        // detail 按 ms 升序，失败（ms<0）排 10^9
        List<ProbeItem> detail = new ArrayList<ProbeItem>(source);
        Collections.sort(detail, new Comparator<ProbeItem>() {
            @Override
            public int compare(ProbeItem a, ProbeItem b) {
                long x = a.ms >= 0 ? a.ms : 1000000000L;
                long y = b.ms >= 0 ? b.ms : 1000000000L;
                return x < y ? -1 : (x == y ? 0 : 1);
            }
        });
        return new Summary(source.size(), alive, blocked, dead, rate,
                avg, p50, min, max, usable, detail);
    }

    /** Python 的 {@code round(x, 3)} 是 half-even，Java Math.round 是 half-up，这里对齐前者。 */
    private static double round3(double v) {
        return BigDecimal.valueOf(v).setScale(3, RoundingMode.HALF_EVEN).doubleValue();
    }
}
