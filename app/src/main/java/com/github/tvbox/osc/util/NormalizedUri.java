package com.github.tvbox.osc.util;

import java.net.URI;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * URL / 请求头规范化（设计文档 08 · S0 共用底座，纯 JDK）。
 *
 * <p>三处共用同一套规则，避免「同一个 URL 在三处算出不同 key」：
 * <ul>
 *   <li>WP1：Exo {@code CacheKeyFactory} 的缓存键</li>
 *   <li>WP2：ijkio {@code .file}/{@code .map} 的缓存键</li>
 *   <li>WP3：{@code ProbeCache} 的「源 + 线路」TTL 键</li>
 * </ul>
 *
 * <p>★ 铁律：缓存键里<b>绝不能含 {@code position} / {@code length}</b>——
 * 同一资源的不同 Range 必须得到同一个 key，否则分片缓存 100% miss。
 * 本类只吃 URL 字符串，天然不接触 DataSpec 的区间字段。
 *
 * <p>纯 JDK 实现（不依赖 android.* / Exo），因此可直接跑 JVM 单测。
 */
public final class NormalizedUri {

    /** 带签名/时效的一次性参数；变化不应造成缓存 miss。 */
    private static final Set<String> VOLATILE_PARAMS = new HashSet<String>(Arrays.asList(
            "token", "sign", "signature", "expires", "expire", "timestamp", "ts", "_ts",
            "nonce", "auth", "key", "auth_key", "session", "sid", "t"));

    /** 参与 header 指纹的三项；顺序无关。 */
    private static final String[] FINGERPRINT_HEADERS = {"User-Agent", "Referer", "Cookie"};

    private NormalizedUri() {
    }

    /**
     * 规范化 URL：小写 scheme/host、去默认端口、去尾斜杠、
     * 剥离易变 query 参数、其余参数按 key 排序后重建。
     * 解析失败时返回去空白的原串，绝不抛异常（缓存键不能让播放崩）。
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.length() == 0) {
            return "";
        }
        try {
            URI u = new URI(s);
            String scheme = lower(u.getScheme());
            String host = lower(u.getHost());
            if (scheme.length() == 0 || host.length() == 0) {
                // 相对路径 / 非标准 scheme：只做轻量归一
                return stripTrailingSlash(s);
            }
            int port = u.getPort();
            if (port == 80 && "http".equals(scheme)
                    || port == 443 && "https".equals(scheme)) {
                port = -1;
            }
            String path = u.getRawPath() == null ? "" : u.getRawPath();
            path = stripTrailingSlash(path);
            StringBuilder sb = new StringBuilder();
            sb.append(scheme).append("://").append(host);
            if (port > 0) {
                sb.append(':').append(port);
            }
            sb.append(path);
            String query = stableQuery(u.getRawQuery());
            if (query.length() > 0) {
                sb.append('?').append(query);
            }
            // fragment 不参与缓存键（只影响客户端定位）
            return sb.toString();
        } catch (Throwable ignored) {
            return stripTrailingSlash(s);
        }
    }

    /** 缓存键：当前等于 normalize，单独留一个语义入口便于以后加命名空间。 */
    public static String cacheKey(String url) {
        return normalize(url);
    }

    /** Media bytes require the exact URL: even token/key/ts can select different content. */
    public static String mediaCacheKey(String url) {
        int fragment = url.indexOf('#');
        String requestUrl = fragment < 0 ? url : url.substring(0, fragment);
        return "media-v2:" + sha256Short(requestUrl);
    }

    /**
     * 请求头指纹：只取 UA / Referer / Cookie，大小写不敏感、顺序无关。
     * 用于区分「同 URL 但鉴权头不同」的缓存，避免串味。
     */
    public static String headerFingerprint(Map<String, String> headers) {
        TreeMap<String, String> picked = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) {
                    continue;
                }
                for (String h : FINGERPRINT_HEADERS) {
                    if (h.equalsIgnoreCase(e.getKey())) {
                        picked.put(h, e.getValue().trim());
                        break;
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : picked.entrySet()) {
            sb.append(lower(e.getKey())).append('=').append(e.getValue()).append('|');
        }
        return sha256Short(sb.toString());
    }

    /** 供 Exo / ijk 拼完整 key：URL + 头指纹。 */
    public static String keyWithHeaders(String url, Map<String, String> headers) {
        return cacheKey(url) + "|" + headerFingerprint(headers);
    }

    private static String stableQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.trim().length() == 0) {
            return "";
        }
        List<String> kept = new ArrayList<String>();
        for (String pair : rawQuery.split("&")) {
            if (pair.length() == 0) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            if (VOLATILE_PARAMS.contains(lower(k))) {
                continue;
            }
            kept.add(pair);
        }
        Collections.sort(kept);
        StringBuilder sb = new StringBuilder();
        for (String p : kept) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(p);
        }
        return sb.toString();
    }

    private static String stripTrailingSlash(String s) {
        if (s == null) {
            return "";
        }
        String out = s;
        while (out.length() > 1 && out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.US);
    }

    private static String sha256Short(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i] & 0xff));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            // 极老设备无 SHA-256 时退化成稳定哈希，不能让缓存键计算失败
            return Long.toHexString((long) s.hashCode() & 0xffffffffL);
        }
    }
}
