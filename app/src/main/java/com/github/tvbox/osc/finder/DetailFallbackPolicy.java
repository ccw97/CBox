package com.github.tvbox.osc.finder;

/**
 * 详情页「回退搜索」的批次调度策略（真机 BUG 修复，2026-11-19）。
 *
 * <p>背景：从首页点一个影视内容进详情页后，若当前源的 detail() 取不到分集，
 * 会在 {@code getDedupedSourceBeanList()} 里筛出「可搜索+可换源」的候选源，
 * 逐批并发搜索片名，取回候选后逐个尝试 detail()。上游基线（2e5b945）的行为是：
 * <b>一次 8 秒全局倒计时，到点就把 nextIndex 跳到末尾，直接判空</b>。
 * 真机（OXF-AN10）实测「嫁金钗」首批 20 源 8 秒内零返回 → 剩余 176 源根本没搜，
 * 显示「没找到数据」；而同一机制下「八仙！」由其中某源 1.2 秒命中，说明源池是好的，
 * 问题在「首批运气差就放弃全部」的调度策略。
 *
 * <p>本策略把「一次全局超时即终止」改为「逐批超时、连续续扫」：
 * 每批超时后继续下一批，直到扫完、找到候选、或撞到总预算上限。
 * 总预算存在的原因：196 源 / 20 每批 = 10 批，若每批都等满 8 秒会到 80 秒，
 * 用户不可接受；用 {@link #TOTAL_BUDGET_MS} 封顶，兼顾覆盖率与等待时间。
 *
 * <p>纯 JDK，不依赖 android.*，便于 JVM 单测（与 ScanPhases/ProbePolicy 同范式）。
 */
public final class DetailFallbackPolicy {

    /** 每批并发搜索的源数（沿用上游值）。 */
    public static final int BATCH_SIZE = 20;
    /** 单批搜索的超时（沿用上游值）。 */
    public static final long BATCH_TIMEOUT_MS = 8000L;
    /** 整个回退搜索的总预算：3 批 × 8s = 24s，防止冷门片无限等待。 */
    public static final long TOTAL_BUDGET_MS = 24000L;

    private DetailFallbackPolicy() {
    }

    /**
     * 单批超时后，是否还有余量继续扫下一批。
     *
     * @param nextSourceIndex   下一批的起始下标（已递增过）
     * @param totalSources      源池总数
     * @param elapsedMs         从开始搜索到现在的耗时
     * @param foundCandidate    当前是否已收集到候选（有则不必再扫）
     * @return true 表示应继续调度下一批；false 表示收尾（扫完 / 超总预算 / 已有候选）
     */
    public static boolean shouldContinue(int nextSourceIndex, int totalSources,
                                         long elapsedMs, boolean foundCandidate) {
        if (foundCandidate) {
            return false;
        }
        if (nextSourceIndex >= totalSources) {
            return false;
        }
        if (elapsedMs >= TOTAL_BUDGET_MS) {
            return false;
        }
        return true;
    }

    /**
     * 单批超时的 remnants：超时后本批仍 inflight 的请求应视为放弃，
     * 但其 pending 标记需要清空，否则下一批会被 {@code !pendingSources.isEmpty()} 卡住。
     * 这里给出「放弃本批后，下一批的起始下标」——就是传进来的 nextSourceIndex（不再跳到 size）。
     */
    public static int nextIndexAfterBatchTimeout(int nextSourceIndex, int totalSources) {
        return Math.min(nextSourceIndex, totalSources);
    }
}
