package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.List;

/**
 * 扫描结果列表的一行（FR-06 双 Tab 结果表 / FR-10 评分列）。
 *
 * <p>把 {@link ScanReport} 映射成 UI 只用得到的 5 个字符串，
 * 让 Activity 不含格式化逻辑，也便于纯 JDK 单测。
 */
public final class ScanResultRow {

    public final String name;
    public final String url;
    public final String info;
    public final String state;
    public final String score;
    public final boolean ok;
    /** 方案 6.4 的 6 列表格数据；语义随 Tab 变化（点播/直播表头不同）。 */
    public final String[] cells;

    public ScanResultRow(String name, String url, String info, String state,
                         String score, boolean ok) {
        this(name, url, info, state, score, ok, emptyCells());
    }

    public ScanResultRow(String name, String url, String info, String state,
                         String score, boolean ok, String[] cells) {
        this.name = name == null ? "" : name;
        this.url = url == null ? "" : url;
        this.info = info == null ? "" : info;
        this.state = state == null ? "" : state;
        this.score = score == null ? "" : score;
        this.ok = ok;
        this.cells = cells == null ? emptyCells() : cells;
    }

    private static String[] emptyCells() {
        return new String[]{"", "", "", "", "", ""};
    }

    private static String cell(String v) {
        return v == null ? "" : v;
    }

    public static List<ScanResultRow> fromVod(ScanReport report) {
        List<ScanResultRow> out = new ArrayList<ScanResultRow>();
        if (report == null) {
            return out;
        }
        int i = 0;
        for (ScanReport.VodRecord r : report.vodRecords) {
            i++;
            String info = r.elapsedMs + "ms · " + r.siteCount + " 站 · "
                    + Freshness.describe(r.ageDays)
                    + (r.error.length() > 0 ? " · " + r.error : "")
                    + formatOrigins("本轮来源", r.origins)
                    + formatOrigins("历史来源", r.previousOrigins)
                    + formatOrigins("多仓父子入口", r.childEdges);
            String score = r.qualityScore < 0 ? "—" : r.qualityScore + " " + r.qualityGrade;
            String[] cells = new String[]{
                    pad(i),
                    r.ok ? "✓ 通过" : "✕ 淘汰",
                    r.elapsedMs >= 0 ? r.elapsedMs + "ms" : "—",
                    r.siteCount + " 站",
                    shortUrl(r.url),
                    cell(r.updated.length() > 0 ? r.updated : "—")};
            out.add(new ScanResultRow(pad(i) + " " + (r.name.length() > 0 ? r.name : shortUrl(r.url)),
                    r.url, info, r.ok ? "可用" : "淘汰", score, r.ok, cells));
        }
        return out;
    }

    public static List<ScanResultRow> fromLive(ScanReport report) {
        List<ScanResultRow> out = new ArrayList<ScanResultRow>();
        if (report == null) {
            return out;
        }
        int i = 0;
        for (ScanReport.LiveRecord r : report.liveRecords) {
            i++;
            String info = r.channels + " 频道 · 抽样 " + r.alive + "/" + r.sampled
                    + " · 403 " + r.blocked403
                    + (r.avgMs >= 0 ? " · 均 " + r.avgMs + "ms" : "")
                    + (r.error.length() > 0 ? " · " + r.error : "")
                    + formatOrigins("本轮来源", r.origins)
                    + formatOrigins("历史来源", r.previousOrigins);
            int rate = r.sampled > 0 ? (int) Math.round(r.okRate * 100) : 0;
            String[] cells = new String[]{
                    pad(i),
                    (r.ok ? "✓ " : "✕ ") + r.alive + "/" + r.sampled + " (" + rate + "%)",
                    r.avgMs >= 0 ? r.avgMs + "ms" : "—",
                    String.valueOf(r.blocked403),
                    r.channels + " 频道",
                    shortUrl(r.url)};
            out.add(new ScanResultRow(pad(i) + " " + (r.name.length() > 0 ? r.name : shortUrl(r.url)),
                    r.url, info, r.ok ? "可用" : "淘汰", "—", r.ok, cells));
        }
        return out;
    }

    private static String formatOrigins(String title, List<String> origins) {
        if (origins == null || origins.isEmpty()) return "";
        StringBuilder text = new StringBuilder("\n").append(title);
        for (String origin : origins) text.append("\n").append(origin);
        return text.toString();
    }

    private static String shortUrl(String url) {
        int q = url.indexOf('?');
        String s = q >= 0 ? url.substring(0, q) : url;
        int slash = s.lastIndexOf('/');
        return slash >= 0 && slash + 1 < s.length() ? s.substring(slash + 1) : s;
    }

    private static String pad(int i) {
        return i < 10 ? "0" + i : String.valueOf(i);
    }
}
