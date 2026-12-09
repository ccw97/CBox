package com.github.tvbox.osc.finder;

/**
 * 探测请求守恒计数（设计文档 08 · WP4）。
 *
 * <p>规格 §0 的 {@code pollsSent = responsesOk + timeouts + lateResponses} 来自另一工程语境；
 * 本工程映射为「每个探测请求有且仅有一个归宿」：
 * {@code sent == ok + timeout + cancelled + late + skipped}。
 *
 * <p>★ {@code sent} 的口径：进入 {@code SourceProbe.probe()}、已通过 probeGate 过滤的次数；
 * 在 gate 之前就 return 的分支（T0 跳过、直播、本地代理、TTL 命中）不进 sent。
 * LATE（结果返回时页面已切走）单独记账，绝不计入成功——
 * 「数字自相矛盾比数字难看更危险」，这里把恒等式写成可执行断言。
 */
public final class ProbeCounters {

    public int sent;
    public int ok;
    public int timeout;
    public int cancelled;
    public int late;
    public int skipped;

    public synchronized void begin() {
        sent++;
    }

    /** 唯一出口：按 reason 记一次且只记一次。 */
    public synchronized void record(String reason) {
        if ("OK".equals(reason)) {
            ok++;
        } else if ("TIMEOUT".equals(reason)) {
            timeout++;
        } else if ("CANCELLED".equals(reason)) {
            cancelled++;
        } else if ("LATE".equals(reason)) {
            late++;
        } else {
            // NO_NET / SKIPPED
            skipped++;
        }
    }

    public synchronized boolean invariant() {
        return sent == ok + timeout + cancelled + late + skipped;
    }

    public synchronized String brief() {
        return "探测 " + sent + " = 成功 " + ok + " + 超时 " + timeout
                + " + 取消 " + cancelled + " + 迟到 " + late + " + 跳过 " + skipped
                + (invariant() ? "" : " ★计数不守恒");
    }
}
