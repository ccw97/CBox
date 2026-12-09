package com.github.tvbox.osc.finder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 依赖本地化的纯规则层（方案 FR-04）。
 *
 * <p>逐条对齐桌面 {@code build_subscription.py}：
 * <ul>
 *   <li>主机白名单 14 / 黑名单 3：{@code :92-120}</li>
 *   <li>相对转绝对 {@code absolutize()}：{@code :156-190}</li>
 *   <li>产物命名 {@code target_name()}：{@code :803-810}</li>
 * </ul>
 *
 * <p>⚠️ 桌面特意<b>不用</b> {@code urljoin} 做归一化：代理型 URL 的 path 里自带
 * {@code https://}，urljoin 会把 {@code //} 压成 {@code /}，拼出
 * {@code https:/raw.githubusercontent.com/...} 这种坏地址。这里同样手工拼目录前缀。
 *
 * <p>纯 JDK 实现；实际下载、磁盘缓存与 {@code assets/} 落地由 M2 接线。
 */
public final class AssetRules {

    /** 代码托管与已知镜像域名，后缀匹配放行（{@code build_subscription.py:92-98}）。 */
    public static final Set<String> HOST_ALLOWLIST = new HashSet<String>(Arrays.asList(
            "raw.githubusercontent.com", "githubusercontent.com",
            "github.com", "objects.githubusercontent.com",
            "gitlab.com", "gitee.com", "raw.gitcode.com", "gitcode.com",
            "cdn.jsdelivr.net", "fastly.jsdelivr.net", "gcore.jsdelivr.net",
            "gh-proxy.com", "ghproxy.net", "ghfast.top"));

    /** 被滥用于分发伪装成 fan.txt 的 spider jar（{@code :101-103}）。 */
    public static final String[] HOST_DENYLIST_SUFFIX = {
            "7moor.com", "7moor-fs1.com", "7moor-fs2.com"};

    /** 允许保留的扩展名，其余一律 {@code .bin}（{@code :807}）。 */
    private static final Set<String> EXT_WHITELIST = new HashSet<String>(Arrays.asList(
            ".jar", ".js", ".py", ".txt", ".json", ".dex"));

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private AssetRules() {
    }

    /** 主机判定结果：{@code allowed} + 便于报告归因的 {@code reason}。 */
    public static final class HostCheck {
        public final boolean allowed;
        public final String reason;

        HostCheck(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason;
        }
    }

    /**
     * 提取主机名。不用 {@link URI#getHost()}：它对中文域名 / 含下划线的 host 会返回 null，
     * 而 Python 的 {@code urlsplit().hostname} 仍会给出字符串。
     */
    public static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        String s = url.trim();
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            s = s.substring(scheme + 3);
        }
        int end = s.length();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '/' || c == '?' || c == '#' || c == '\\') {
                end = i;
                break;
            }
        }
        String authority = s.substring(0, end);
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        // 去掉端口；IPv6 字面量不在本规则的适用范围
        int colon = authority.lastIndexOf(':');
        if (colon > 0 && authority.indexOf(']') < 0) {
            authority = authority.substring(0, colon);
        }
        return authority.toLowerCase();
    }

    /** 对齐 {@code host_allowed()}：黑名单优先，其次白名单后缀匹配。 */
    public static HostCheck hostAllowed(String url) {
        String host = hostOf(url);
        if (host.length() == 0) {
            return new HostCheck(false, "no-host");
        }
        for (String bad : HOST_DENYLIST_SUFFIX) {
            if (host.equals(bad) || host.endsWith("." + bad)) {
                return new HostCheck(false, "denylist:" + bad);
            }
        }
        for (String good : HOST_ALLOWLIST) {
            if (host.equals(good) || host.endsWith("." + good)) {
                return new HostCheck(true, "");
            }
        }
        return new HostCheck(false, "not-in-allowlist");
    }

    /** 从 URL path 取扩展名（忽略 query / fragment）。 */
    public static String extensionOf(String url) {
        if (url == null) {
            return ".bin";
        }
        String path = url;
        int hash = path.indexOf('#');
        if (hash >= 0) {
            path = path.substring(0, hash);
        }
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return ".bin";
        }
        String ext = name.substring(dot).toLowerCase();
        return EXT_WHITELIST.contains(ext) ? ext : ".bin";
    }

    /** {@code sha1(url)[:10] + ext}，对齐 {@code target_name()}。 */
    public static String fileName(String url) {
        return sha1Prefix(url, 10) + extensionOf(url);
    }

    /** 产物在配置里的引用形态：{@code ./assets/<hash><ext>}。 */
    public static String assetRef(String url) {
        return "./assets/" + fileName(url);
    }

    private static String sha1Prefix(String input, int len) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(HEX[(b >> 4) & 0x0f]).append(HEX[b & 0x0f]);
            }
            return sb.substring(0, Math.min(len, sb.length()));
        } catch (NoSuchAlgorithmException e) {
            // SHA-1 是 JDK 强制实现，理论上不会走到这里
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    /** 拆出 {@code path;md5;xxxx} 的校验尾。 */
    public static final class Md5Ref {
        public final String path;
        public final String md5;

        Md5Ref(String path, String md5) {
            this.path = path;
            this.md5 = md5;
        }
    }

    public static Md5Ref stripMd5(String ref) {
        if (ref == null) {
            return new Md5Ref("", "");
        }
        int p = ref.indexOf(";md5;");
        if (p < 0) {
            return new Md5Ref(ref, "");
        }
        return new Md5Ref(ref.substring(0, p), ref.substring(p + 5));
    }

    /**
     * 相对路径转绝对 URL，与桌面 {@code absolutize()} 同构。
     * 顺序很重要：先拆 {@code ;md5;}，再处理 {@code img+}，最后才做目录拼接。
     */
    public static String absolutize(String baseUrl, String ref) {
        if (ref == null || ref.length() == 0) {
            return ref;
        }
        if (ref.contains(";md5;")) {
            Md5Ref split = stripMd5(ref);
            return absolutize(baseUrl, split.path) + ";md5;" + split.md5;
        }
        if (ref.startsWith("http://") || ref.startsWith("https://") || ref.startsWith("clan://")) {
            return ref;
        }
        if (ref.startsWith("img+")) {
            return "img+" + absolutize(baseUrl, ref.substring(4));
        }
        String rel = ref.startsWith("./") ? ref.substring(2) : ref;
        try {
            if (rel.startsWith("/")) {
                URI u = new URI(baseUrl);
                return u.getScheme() + "://" + u.getAuthority() + rel;
            }
            // 手工截取目录前缀，不做任何路径归一化
            String base = baseUrl.split("#", 2)[0].split("\\?", 2)[0];
            String baseDir;
            if (base.endsWith("/")) {
                baseDir = base;
            } else {
                int slash = base.lastIndexOf('/');
                baseDir = slash >= 0 ? base.substring(0, slash + 1) : base + "/";
            }
            return baseDir + rel;
        } catch (Exception e) {
            return ref;
        }
    }
}
