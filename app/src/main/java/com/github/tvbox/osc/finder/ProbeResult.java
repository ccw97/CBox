package com.github.tvbox.osc.finder;

/**
 * 播放前单线路探测结果（设计文档 08 · WP3）。
 *
 * <p>P0 实现：字段对齐规格 §3.1，但吞吐为小样本近似值（见 {@link SourceProbe}），
 * 抖动固定 0（只采样 1 次）。字段即 Gson 的 JSON key，
 * 已在 {@code app/proguard-rules.pro} 补 keep，避免 release 包静默读空。
 */
public final class ProbeResult {

    public String sourceId = "";
    public String url = "";
    public int httpCode = 0;
    public boolean rangeSupported = false;
    public long contentLength = -1;
    public long ttfbMs = -1;
    public long throughputBps = -1;
    public long multiThroughputBps = -1;
    public double concurrencyGain = 0;
    public long bitrateBps = 8L * 1024 * 1024 / 8; // 缺省 8Mbps → 1MB/s
    public double throughputMargin = 0;
    public String cacheStatus = "";
    public double jitter = 0;
    public int score = 0;
    /** FLUID / MARGINAL / RISKY / DEAD / UNKNOWN */
    public String level = "UNKNOWN";
    /**
     * 证据强度（S0）：STRONG = 测到媒体分片且样本有效；WEAK = 只测到 m3u8 列表；
     * NONE = 请求失败 / 未测速。★ P0 探测对象是 playlist，恒为 WEAK/NONE，
     * 因此不允许拿它的分数下「会卡顿」结论——这正是用户实测的假阳性根源。
     */
    public String evidence = "WEAK";
    /** OK / TIMEOUT / NO_NET / CANCELLED / LATE / SKIPPED —— 与 ProbeCounters 一一对应 */
    public String reason = "SKIPPED";
    public long probedAtElapsed = 0;
    public long durationMs = 0;

    /**
     * 是否弹劝退提示。★ S0：只有<b>强证据</b>才允许下「会卡顿」结论。
     * P0 探的是 m3u8 列表，evidence 恒为 WEAK/NONE，因此劝退弹窗不再出现；
     * 播放前只报「链路预检完成」，质量结论交给播放期实测（S2）。
     * 等 S1 真正对媒体分片测速、置 STRONG 后，本方法才会重新放行。
     */
    public boolean needsDecision() {
        return hasStrongEvidence() && ("RISKY".equals(level) || "DEAD".equals(level));
    }

    public boolean hasStrongEvidence() {
        return "STRONG".equals(evidence);
    }

    /** 弱证据时的链路预检文案：只报「通不通」，不预测「卡不卡」。 */
    public String precheckText() {
        StringBuilder sb = new StringBuilder("已完成链路预检\n\n");
        sb.append(reasonOk() ? "线路可连通" : "线路未能完成测速");
        if (rangeSupported) sb.append("，支持拖动进度");
        sb.append('\n');
        sb.append("首屏等待 ").append(ttfbMs >= 0 ? ttfbMs + " 毫秒" : "—").append("\n\n");
        sb.append("播放质量以实际观看为准");
        return sb.toString();
    }

    private boolean reasonOk() {
        return "OK".equals(reason) && httpCode > 0;
    }

    /** 播放页与弹窗展示的三项状态；措辞遵守规格 §3.7 观测边界。 */
    public String summary() {
        return "资源速度 " + String.format(java.util.Locale.US, "%.2f", throughputMargin) + "× 码率"
                + " · 服务器响应 " + (ttfbMs >= 0 ? ttfbMs + "ms" : "—")
                + (concurrencyGain > 1.8 ? " · 检测到单连接受限特征" : "");
    }

    /**
     * ★ 面向普通用户的播放质量说明（纯 JDK，便于单测）。
     *
     * <p>原弹窗是「资源速度 0.06× 码率 · 服务器响应 271ms / RISKY」，
     * 全是术语，用户无法判断这条线路到底好不好。这里改成
     * <b>星级 + 百分制分数 + 一句能听懂的结论 + 实测数据对比 + 分数刻度</b>：
     * 分数给相对好坏，星级给一眼可辨的档位，数据给依据。
     *
     * <p>措辞仍遵守 §3.7 观测边界：只描述「本次链路实测」，
     * 不出现「源站限速 / 服务器性能差 / 已限速」等断言。
     * 每行控制在 20 字左右——{@code dialog_tip.xml} 的 tipInfo 是 wrap_content，
     * 过长会把两个按钮挤出屏幕（该布局已有过一次真机修复）。
     */
    /** 低于 10KB/s 基本是空 body / 探测对象不是媒体分片，不作为「实测速度」展示。 */
    private static final long MIN_VALID_SPEED_BPS = 10L * 1024L;
    private static final long MIN_BITRATE_BPS = 100_000L;
    private static final long MAX_BITRATE_BPS = 100_000_000L;
    private static final long DEFAULT_BITRATE_BPS = 1024L * 1024L;

    public String userFacingReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("播放质量 ").append(stars()).append(' ')
                .append(score).append(" 分／100\n");
        sb.append(verdict()).append("\n\n");
        if (throughputBps >= MIN_VALID_SPEED_BPS) {
            sb.append("本次测速 ").append(speedText(throughputBps)).append('\n');
            sb.append("流畅播放约需 ").append(speedText(displayBitrate()))
                    .append(marginText()).append('\n');
        } else {
            // ★ 真机纠正：P0 探测对象是 m3u8 列表而非媒体分片，曾出现
            //   「实测下载 0 B / 流畅播放约需 16 B/s」这种荒谬数据。
            //   不把无效原始值甩给用户，改为说明「没测出来」+ 保守估算。
            sb.append("本次测速：未能测出有效速度\n");
            sb.append("按常见高清估算约需 ")
                    .append(speedText(DEFAULT_BITRATE_BPS)).append('\n');
        }
        sb.append("首屏等待 ").append(ttfbMs >= 0 ? ttfbMs + " 毫秒" : "—")
                .append(rangeSupported ? " · 可拖动" : " · 不支持拖动").append("\n\n");
        sb.append("60 分以上基本可看\n");
        sb.append("仅反映当前链路实测");
        return sb.toString();
    }

    /** 展示用码率：越界的垃圾 BANDWIDTH 回退到 1MB/s，与 SourceProbe.probeBitrate 同口径。 */
    private long displayBitrate() {
        return (bitrateBps >= MIN_BITRATE_BPS && bitrateBps <= MAX_BITRATE_BPS)
                ? bitrateBps : DEFAULT_BITRATE_BPS;
    }

    /** 中文档位名，用于播放页 Toast 等短提示。 */
    public String levelLabel() {
        if ("FLUID".equals(level)) return "流畅";
        if ("MARGINAL".equals(level)) return "基本流畅";
        if ("RISKY".equals(level)) return "可能卡顿";
        if ("DEAD".equals(level)) return "不建议播放";
        return "未测出";
    }

    /** 一句话结论：直接回答「这条线路能不能看」。 */
    public String verdict() {
        if ("FLUID".equals(level)) return "预计可以流畅播放，放心观看";
        if ("MARGINAL".equals(level)) return "预计基本流畅，偶尔可能缓冲";
        if ("RISKY".equals(level)) return "预计会卡顿，建议换一条线路";
        if ("DEAD".equals(level)) return "预计很难播放，建议换一条线路";
        return "本次探测未完成，结果仅供参考";
    }

    /** 5 档星级；用 ★/☆ 而非术语，普通用户一眼能分辨档位。 */
    public String stars() {
        int full = (score + 19) / 20;
        if (full < 0) full = 0;
        if (full > 5) full = 5;
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < full; i++) s.append('★');
        for (int i = full; i < 5; i++) s.append('☆');
        return s.toString();
    }

    /**
     * 速度与所需速度的差距，用「还差几倍 / 有几倍富余」表达，不用 margin 术语。
     * ★ 用展示层兜底后的码率重新计算，不直接读 {@code throughputMargin} 字段——
     *   那个字段是判据层按原始（可能越界的）码率算的，两者必须自洽。
     */
    private String marginText() {
        long need = displayBitrate();
        if (throughputBps < MIN_VALID_SPEED_BPS || need <= 0) return "";
        double m = (double) throughputBps / (double) need;
        if (m >= 1.0) {
            return String.format(java.util.Locale.US, "（约 %.1f 倍，有富余）", m);
        }
        return String.format(java.util.Locale.US, "（还差 %.0f 倍）", 1.0 / m);
    }

    private static String speedText(long bytesPerSecond) {
        if (bytesPerSecond < 0) return "—";
        if (bytesPerSecond < 1024L) return bytesPerSecond + " B/s";
        if (bytesPerSecond < 1024L * 1024L) {
            return String.format(java.util.Locale.US, "%.0f KB/s", bytesPerSecond / 1024.0);
        }
        return String.format(java.util.Locale.US, "%.1f MB/s",
                bytesPerSecond / (1024.0 * 1024.0));
    }
}
