package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 苹果CMS 搜索结果解析（FR-10 取数第一步），对齐桌面
 * {@code source_probe.py:656-724 _parse_search_json() / _parse_search_xml()}。
 *
 * <p>刻意用正则而不是 {@code org.json} / Gson：站点返回的"JSON"经常带尾随逗号、
 * 未转义控制字符，XML 也常不闭合；桌面版同样用正则兜底，宁可少收几条也不要整批失败。
 *
 * <p>纯 JDK。
 */
public final class SearchHits {

    public static final int MAX_HITS_PER_SITE = 30;

    private static final Pattern JSON_OBJECT = Pattern.compile("\\{([^{}]*)\\}");
    private static final Pattern VIDEO_BLOCK = Pattern.compile(
            "<video[^>]*>(.*?)</video>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern XML_TAG = Pattern.compile(
            "<(id|name|note|state|year|area|type|pic)>(.*?)</\\1>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private SearchHits() {
    }

    public static final class Hit {
        public final String id;
        public final String name;

        public Hit(String id, String name) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
        }
    }

    /** JSON：字段兼容 {@code vod_id/id}、{@code vod_name/name}。 */
    public static List<Hit> parseJson(String body) {
        List<Hit> out = new ArrayList<Hit>();
        if (body == null) {
            return out;
        }
        Matcher m = JSON_OBJECT.matcher(body);
        while (m.find() && out.size() < MAX_HITS_PER_SITE) {
            String obj = m.group(1);
            String id = jsonField(obj, "vod_id");
            if (id.length() == 0) {
                id = jsonField(obj, "id");
            }
            String name = jsonField(obj, "vod_name");
            if (name.length() == 0) {
                name = jsonField(obj, "name");
            }
            if (id.length() > 0 && name.length() > 0) {
                out.add(new Hit(id, htmlUnescape(name)));
            }
        }
        return out;
    }

    /** XML：{@code <video>...</video>} 里按标签取值。 */
    public static List<Hit> parseXml(String body) {
        List<Hit> out = new ArrayList<Hit>();
        if (body == null) {
            return out;
        }
        Matcher m = VIDEO_BLOCK.matcher(body);
        while (m.find() && out.size() < MAX_HITS_PER_SITE) {
            String block = m.group(1);
            String id = "";
            String name = "";
            Matcher tag = XML_TAG.matcher(block);
            while (tag.find()) {
                String key = tag.group(1).toLowerCase();
                String value = htmlUnescape(tag.group(2).trim());
                if ("id".equals(key)) {
                    id = value;
                } else if ("name".equals(key)) {
                    name = value;
                }
            }
            if (id.length() > 0 && name.length() > 0) {
                out.add(new Hit(id, name));
            }
        }
        return out;
    }

    /** 搜索接口拼接：type1 用 {@code ?wd=}，type0 用 {@code ?ac=videolist&wd=}（桌面 :614-653）。 */
    public static String searchUrl(String api, int type, String keyword) {
        if (api == null || api.length() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(api);
        sb.append(api.contains("?") ? "&" : "?");
        if (type == 0) {
            sb.append("ac=videolist&");
        }
        sb.append("wd=").append(encode(keyword));
        return sb.toString();
    }

    /** 详情接口：JSON 用 {@code ac=detail}，XML 用 {@code ac=videolist}（桌面 :776-827）。 */
    public static String detailUrl(String api, int type, String id) {
        if (api == null || api.length() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(api);
        sb.append(api.contains("?") ? "&" : "?");
        sb.append("ac=").append(type == 0 ? "videolist" : "detail");
        sb.append("&ids=").append(encode(id));
        return sb.toString();
    }

    /** 从详情文本里取 {@code vod_play_from} / {@code vod_play_url}。 */
    public static String jsonField(String body, String key) {
        if (body == null || key == null) {
            return "";
        }
        Pattern p = Pattern.compile("[\"']" + Pattern.quote(key)
                + "[\"']\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
        Matcher m = p.matcher(body);
        if (m.find()) {
            return unescape(m.group(1));
        }
        // 兼容无引号值（数字 id）
        Pattern p2 = Pattern.compile("[\"']" + Pattern.quote(key)
                + "[\"']\\s*:\\s*([^,}\\s]+)");
        Matcher m2 = p2.matcher(body);
        return m2.find() ? m2.group(1).trim() : "";
    }

    private static String unescape(String s) {
        return s.replace("\\/", "/").replace("\\\"", "\"")
                .replace("\\n", "").replace("\\r", "").replace("\\\\", "\\");
    }

    private static String htmlUnescape(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&nbsp;", " ");
    }

    private static String encode(String s) {
        if (s == null) {
            return "";
        }
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Throwable th) {
            return s;
        }
    }
}
