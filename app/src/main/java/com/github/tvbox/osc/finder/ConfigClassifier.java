package com.github.tvbox.osc.finder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 配置内容分类（五层校验的 L2），对齐桌面 {@code build_subscription.py:280-329 classify()}。
 *
 * <p>桌面版先 {@code json.loads} 再按顶层字段判定；这里刻意<b>不</b>做完整 JSON 解析：
 * 本类只回答「这是哪一类文本」，真正的 sites / urls / lives 数组由
 * {@code VodValidator} 用 Gson 解析。这样分类层保持纯 JDK、可单测，
 * 也不会因为某个字段类型奇怪就把整份配置判死。
 *
 * <p>判据逐条对齐：
 * <ul>
 *   <li>首字符 {@code [} → {@code LIVE_JSON}（分组数组）</li>
 *   <li>首字符 {@code {}：含 {@code "sites"} → {@code VOD_SITE}；
 *       含 {@code "urls"} → {@code VOD_MULTI}；含 {@code "lives"} → {@code LIVE_ONLY}；
 *       否则 {@code JSON_OTHER}</li>
 *   <li>以 {@code #EXTM3U} 开头，或前 3000 字符含 {@code #EXTINF} → {@code LIVE_M3U}</li>
 *   <li>含 {@code #genre#} → {@code LIVE_TXT}</li>
 *   <li>返回 HTML 时 → {@code HTML}（桌面 source_probe 的 {@code _looks_like_html}）</li>
 *   <li>其余 {@code UNKNOWN}</li>
 * </ul>
 */
public final class ConfigClassifier {

    public static final String VOD_SITE = "VOD_SITE";
    public static final String VOD_MULTI = "VOD_MULTI";
    public static final String LIVE_ONLY = "LIVE_ONLY";
    public static final String LIVE_JSON = "LIVE_JSON";
    public static final String LIVE_M3U = "LIVE_M3U";
    public static final String LIVE_TXT = "LIVE_TXT";
    public static final String JSON_OTHER = "JSON_OTHER";
    public static final String HTML = "HTML";
    public static final String UNKNOWN = "UNKNOWN";

    private static final Pattern JSON_KEY = Pattern.compile(
            "\"(sites|urls|lives|spider)\"\\s*:", Pattern.CASE_INSENSITIVE);

    private ConfigClassifier() {
    }

    public static final class Result {
        public final String kind;
        public final String head;
        public final boolean hasSites;
        public final boolean hasUrls;
        public final boolean hasLives;

        Result(String kind, String head, boolean hasSites, boolean hasUrls, boolean hasLives) {
            this.kind = kind;
            this.head = head;
            this.hasSites = hasSites;
            this.hasUrls = hasUrls;
            this.hasLives = hasLives;
        }
    }

    /** 点播校验只接受这三类；桌面 {@code validate_vod():353-359}。 */
    public static boolean isVod(String kind) {
        return VOD_SITE.equals(kind) || VOD_MULTI.equals(kind) || LIVE_ONLY.equals(kind);
    }

    /** 直播校验只接受 {@code LIVE_} 前缀；桌面 {@code validate_live():413-418}。 */
    public static boolean isLive(String kind) {
        return kind != null && kind.startsWith("LIVE_");
    }

    public static Result classify(String text) {
        if (text == null || text.length() == 0) {
            return new Result(UNKNOWN, "", false, false, false);
        }
        String s = lstrip(text);
        String head = s.length() > 60 ? s.substring(0, 60) : s;
        String lowerHead = s.length() > 600 ? s.substring(0, 600).toLowerCase() : s.toLowerCase();
        if (lowerHead.contains("<!doctype") || lowerHead.contains("<html")
                || lowerHead.contains("<head")) {
            return new Result(HTML, head, false, false, false);
        }

        char first = s.charAt(0);
        if (first == '[' || first == '{') {
            boolean sites = false;
            boolean urls = false;
            boolean lives = false;
            Matcher m = JSON_KEY.matcher(s);
            while (m.find()) {
                String k = m.group(1).toLowerCase();
                if ("sites".equals(k)) sites = true;
                else if ("urls".equals(k)) urls = true;
                else if ("lives".equals(k)) lives = true;
            }
            if (first == '[') {
                return new Result(LIVE_JSON, head, sites, urls, lives);
            }
            // 与真机 parseApiCollection() 一致：有 sites 就忽略 urls
            if (sites) {
                return new Result(VOD_SITE, head, true, urls, lives);
            }
            if (urls) {
                return new Result(VOD_MULTI, head, false, true, lives);
            }
            if (lives) {
                return new Result(LIVE_ONLY, head, false, false, true);
            }
            return new Result(JSON_OTHER, head, false, false, false);
        }

        String look = s.substring(0, Math.min(3000, s.length()));
        if (s.startsWith("#EXTM3U") || look.contains("#EXTINF")) {
            return new Result(LIVE_M3U, head, false, false, false);
        }
        if (s.contains("#genre#")) {
            return new Result(LIVE_TXT, head, false, false, false);
        }
        return new Result(UNKNOWN, head, false, false, false);
    }

    private static String lstrip(String s) {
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
