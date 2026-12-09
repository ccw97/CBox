package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 直播频道解析（方案 3.5，决策 5：进第一版）。
 *
 * <p>逐条对齐桌面 {@code build_subscription.py:491-523 parse_live_channels()} 与
 * {@code :280-329 classify()} 的 m3u / txt 判据：
 * <ul>
 *   <li>m3u：去 BOM 与前置空白后，以 {@code #EXTM3U} 开头，或前 3000 字符含 {@code #EXTINF}</li>
 *   <li>{@code #EXTINF} 行取最后一个逗号后的名称；非 {@code #} 行按 {@code |} 切首段</li>
 *   <li>txt：跳过空行、{@code #} 开头行、含 {@code #genre#} 的分组行；按 {@code ,} 分名称与地址，
 *       地址按 {@code #} 拆多线路</li>
 *   <li>只收 {@code http / rtp / rtsp / rtmp} 开头的地址</li>
 * </ul>
 *
 * <p>纯 JDK 实现；HTTP 拉取与 10 条抽样探测由 M2 接线（需 Android/OkHttp 上下文）。
 */
public final class LivePlaylistParser {

    /** {@code #EXTINF:...,频道名} → 取逗号后名称（对应 Python {@code re.search(r",\s*(.+)$")}）。 */
    private static final Pattern EXTINF_NAME = Pattern.compile(",\\s*(.+)$");
    /** m3u 头里的 EPG 地址，桌面在前 1500 字符内查找（{@code :318-329}）。 */
    private static final Pattern EPG_URL = Pattern.compile(
            "(?:x-tvg-url|tvg-url|url-tvg)\\s*=\\s*\"([^\"]+)\"");
    private static final int EPG_SCAN_LIMIT = 1500;

    private LivePlaylistParser() {
    }

    /** 一个频道。group 仅在 txt 的 {@code #genre#} 分组下非空。 */
    public static final class LiveChannel {
        public final String name;
        public final String url;
        public final String group;
        public final String protocol;

        LiveChannel(String name, String url, String group) {
            this.name = name;
            this.url = url;
            this.group = group;
            this.protocol = protocolOf(url);
        }
    }

    /** 解析结果。 */
    public static final class ParseResult {
        public final String kind;              // LIVE_M3U / LIVE_TXT / UNKNOWN
        public final List<LiveChannel> channels;
        public final String epg;
        public final Map<String, Integer> protocols;
        public final int httpChannels;

        ParseResult(String kind, List<LiveChannel> channels, String epg) {
            this.kind = kind;
            this.channels = channels;
            this.epg = epg;
            this.protocols = new LinkedHashMap<String, Integer>();
            int http = 0;
            for (LiveChannel c : channels) {
                Integer n = protocols.get(c.protocol);
                protocols.put(c.protocol, n == null ? 1 : n + 1);
                if ("http".equals(c.protocol)) {
                    http++;
                }
            }
            this.httpChannels = http;
        }
    }

    public static ParseResult parse(String text) {
        if (text == null || text.length() == 0) {
            return new ParseResult("UNKNOWN", new ArrayList<LiveChannel>(), "");
        }
        String trimmed = lstripBomAndSpace(text);
        boolean m3u = trimmed.startsWith("#EXTM3U")
                || trimmed.substring(0, Math.min(3000, trimmed.length())).contains("#EXTINF");
        String epg = findEpg(text);
        List<LiveChannel> channels = m3u ? parseM3u(text) : parseTxt(text);
        return new ParseResult(m3u ? "LIVE_M3U" : "LIVE_TXT", channels, epg);
    }

    private static List<LiveChannel> parseM3u(String text) {
        List<LiveChannel> out = new ArrayList<LiveChannel>();
        String pending = "?";
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.length() == 0) {
                continue;
            }
            if (line.startsWith("#EXTINF")) {
                Matcher m = EXTINF_NAME.matcher(line);
                pending = m.find() ? m.group(1).trim() : "?";
            } else if (line.startsWith("#")) {
                continue;
            } else {
                String u = firstOf(line.split("\\|", -1)).trim();
                if (isMediaUrl(u)) {
                    out.add(new LiveChannel(pending, u, ""));
                }
                pending = "?";
            }
        }
        return out;
    }

    private static List<LiveChannel> parseTxt(String text) {
        List<LiveChannel> out = new ArrayList<LiveChannel>();
        String group = "";
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            // 桌面判据是 `not line or line.startswith("#") or "#genre#" in line`：
            // 含 #genre# 的行一律跳过（它可能不以 # 开头，如「央视,#genre#」）。
            // 这里额外把它记成 group，仅作展示信息，不影响频道集合。
            if (line.length() == 0 || line.startsWith("#") || line.contains("#genre#")) {
                if (line.contains("#genre#")) {
                    group = line.replace("#genre#", "").replace(",", "").trim();
                }
                continue;
            }
            String[] parts = line.split(",", 2);
            if (parts.length < 2) {
                continue;
            }
            String name = parts[0].trim();
            for (String candidate : parts[1].split("#", -1)) {
                String u = firstOf(candidate.trim().split("\\|", -1)).trim();
                if (isMediaUrl(u)) {
                    out.add(new LiveChannel(name, u, group));
                }
            }
        }
        return out;
    }

    private static String findEpg(String text) {
        String head = text.substring(0, Math.min(EPG_SCAN_LIMIT, text.length()));
        Matcher m = EPG_URL.matcher(head);
        return m.find() ? m.group(1) : "";
    }

    private static boolean isMediaUrl(String u) {
        return u.startsWith("http") || u.startsWith("rtp")
                || u.startsWith("rtsp") || u.startsWith("rtmp");
    }

    private static String protocolOf(String u) {
        if (u == null) {
            return "other";
        }
        if (u.startsWith("http")) {
            return "http";
        }
        if (u.startsWith("rtmp")) {
            return "rtmp";
        }
        if (u.startsWith("rtsp")) {
            return "rtsp";
        }
        if (u.startsWith("rtp")) {
            return "rtp";
        }
        return "other";
    }

    private static String firstOf(String[] a) {
        return a.length == 0 ? "" : a[0];
    }

    private static String lstripBomAndSpace(String s) {
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\ufeff' || c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                i++;
            } else {
                break;
            }
        }
        return s.substring(i);
    }
}
