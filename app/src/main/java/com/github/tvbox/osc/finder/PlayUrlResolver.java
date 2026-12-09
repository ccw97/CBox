package com.github.tvbox.osc.finder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 播放页直链提取（FR-10 取数），对齐桌面 {@code source_probe.py:86-94 / 927-940 / 943-1061}。
 *
 * <p>顺序与桌面一致：① 按 URL 扩展名直接判类型就不抓页面；
 * ② 抓 HTML 按 6 条正则依次命中即停；③ 全失败返回 {@code page}，
 * 表示「需在 TVBox 内用 WebView 嗅探」——融合后这条由 TVBox 原生能力覆盖，
 * 本工具只把它记成"未解析"，不算解析失败率里的隐藏成功。
 *
 * <p>纯 JDK，不依赖 WebView / Spider。
 */
public final class PlayUrlResolver {

    public static final String HLS = "hls";
    public static final String DASH = "dash";
    public static final String VIDEO = "video";
    public static final String FLV = "flv";
    public static final String PAGE = "page";

    /** 桌面 {@code _PLAYER_PATTERNS} 6 条，按命中优先级排列。 */
    private static final Pattern[] PATTERNS = {
            Pattern.compile("var\\s+main\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("var\\s+url\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("[\"']url[\"']\\s*:\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("player_aaaa\\s*=\\s*\\{[^}]*?[\"'](?:url|main|src|video)[\"']\\s*:\\s*[\"']([^\"']+)[\"']",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("((?:https?:)?//[^\\s\"'<>]+?\\.(?:m3u8|mp4)[^\\s\"'<>]*)",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("[\"'](/[^\\s\"']+?\\.(?:m3u8|mp4))[\"']",
                    Pattern.CASE_INSENSITIVE)
    };

    private PlayUrlResolver() {
    }

    public static final class Resolved {
        public final String url;
        public final String kind;
        public final String via;   // direct / pattern / page

        Resolved(String url, String kind, String via) {
            this.url = url;
            this.kind = kind;
            this.via = via;
        }
    }

    /** 按扩展名判断媒体类型；含 m3u8 字样的 URL 一律算 HLS。 */
    public static String guessKind(String url) {
        if (url == null || url.length() == 0) {
            return PAGE;
        }
        String s = url.toLowerCase();
        if (s.contains(".m3u8") || s.contains("m3u8")) {
            return HLS;
        }
        if (s.contains(".mpd")) {
            return DASH;
        }
        if (s.contains(".mp4") || s.contains(".m4v") || s.contains(".webm") || s.contains(".ts")) {
            return VIDEO;
        }
        if (s.contains(".flv")) {
            return FLV;
        }
        return PAGE;
    }

    /** 命中直接媒体地址时不再抓页面（桌面 {@code resolve_play()} 第一步）。 */
    public static boolean isDirect(String url) {
        return !PAGE.equals(guessKind(url));
    }

    public static Resolved direct(String url) {
        return new Resolved(url, guessKind(url), "direct");
    }

    /** 从 HTML 里抽直链；抽不到返回 {@code via=page}。 */
    public static Resolved fromHtml(String html, String baseUrl) {
        if (html != null) {
            for (Pattern p : PATTERNS) {
                Matcher m = p.matcher(html);
                if (m.find()) {
                    String hit = m.group(1).trim();
                    if (hit.length() > 0) {
                        String abs = absolutize(baseUrl, unescapeJs(hit));
                        if (abs.length() > 0) {
                            return new Resolved(abs, guessKind(abs), "pattern");
                        }
                    }
                }
            }
        }
        return new Resolved(baseUrl == null ? "" : baseUrl, PAGE, "page");
    }

    /**
     * 相对转绝对。这里不用 {@link java.net.URI#resolve(String)}：播放页地址常带
     * 查询串与自定义 scheme，URI 会把 {@code //} 归一化掉（与 AssetRules 同一个坑）。
     */
    public static String absolutize(String baseUrl, String ref) {
        if (ref == null || ref.length() == 0) {
            return "";
        }
        String r = ref.trim();
        if (r.startsWith("http://") || r.startsWith("https://") || r.startsWith("rtmp")
                || r.startsWith("rtsp")) {
            return r;
        }
        if (baseUrl == null || baseUrl.length() == 0) {
            return r;
        }
        int schemeEnd = baseUrl.indexOf("://");
        if (schemeEnd < 0) {
            return r;
        }
        String scheme = baseUrl.substring(0, schemeEnd);
        if (r.startsWith("//")) {
            return scheme + ":" + r;
        }
        int pathStart = baseUrl.indexOf('/', schemeEnd + 3);
        String authority = pathStart < 0
                ? baseUrl.substring(schemeEnd + 3)
                : baseUrl.substring(schemeEnd + 3, pathStart);
        if (r.startsWith("/")) {
            return scheme + "://" + authority + r;
        }
        String base = baseUrl.split("#", 2)[0].split("\\?", 2)[0];
        int slash = base.lastIndexOf('/');
        String dir = slash > schemeEnd + 3 ? base.substring(0, slash + 1) : base + "/";
        return dir + r;
    }

    private static String unescapeJs(String s) {
        return s.replace("\\/", "/").replace("\\u0026", "&");
    }
}
