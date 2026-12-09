package com.github.tvbox.osc.finder;

/**
 * 扫描四阶段与进度口径（方案 FR-06）。
 *
 * <p>逐条对齐桌面 GUI 的日志契约（{@code tvbox_gui.py:86-93}）：
 * <pre>
 *   [1/4] 收集候选   start 0.00  →  下一阶段 0.10
 *   [2/4] 点播校验   start 0.10  →  0.60
 *   [3/4] 直播校验   start 0.60  →  0.86
 *   [4/4] 聚合输出   start 0.86  →  1.00（上限 0.985，留 1.5% 给写盘）
 * </pre>
 * 桌面版靠正则解析子进程 stdout；Android 侧是同进程状态机，直接发结构化事件，
 * 但<b>阶段名与权重保持一致</b>，便于用同一份验收清单核对。
 *
 * <p>纯 JDK。
 */
public final class ScanPhases {

    public static final int COUNT = 4;
    public static final String[] NAMES = {"收集候选", "点播校验", "直播校验", "聚合输出"};
    private static final double[] START = {0.00d, 0.10d, 0.60d, 0.86d};
    private static final double CAP = 0.985d;

    private ScanPhases() {
    }

    /** 阶段内子进度 {@code sub in [0,1]} → 全局进度。 */
    public static double progress(int stage, double sub) {
        int s = stage < 1 ? 1 : (stage > COUNT ? COUNT : stage);
        double p = sub < 0 ? 0 : (sub > 1 ? 1 : sub);
        double end = s == COUNT ? 1.00d : START[s];
        double v = START[s - 1] + (end - START[s - 1]) * p;
        return v > CAP ? CAP : v;
    }

    /** 形如 {@code [2/4] 点播校验 · 12/36}。 */
    public static String stageLine(int stage, String detail) {
        int s = stage < 1 ? 1 : (stage > COUNT ? COUNT : stage);
        return "[" + s + "/" + COUNT + "] " + NAMES[s - 1]
                + (detail == null || detail.length() == 0 ? "" : " · " + detail);
    }

    /** 分档进度文本，供状态栏显示。 */
    public static String percent(double progress) {
        int p = (int) Math.round(progress * 100);
        return (p > 100 ? 100 : (p < 0 ? 0 : p)) + "%";
    }
}
