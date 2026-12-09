package com.github.tvbox.osc.finder;

import java.util.regex.Pattern;

/**
 * 依赖本地化产物的 HTTP 端点路径规则（FR-04 / R-16 的绕行方案）。
 *
 * <p>★ 为什么不用 {@code ./assets/}：{@code ApiConfig.fetchConfigAsync()} 的
 * {@code local://} 分支（{@code :392-396}）读完文件就返回，<b>不调用
 * {@code fixContentPath()}</b>；相对引用会原样进入 {@code loadJar()} 被当成 URL 请求。
 * 因此开启「依赖本地化」时，配置里必须写<b>绝对 URL</b>：
 * {@code http://127.0.0.1:<port>/lab/assets/<sha1>.jar}，
 * 由 {@code RemoteServer} 新增的受控端点映射到 {@code files/finder/assets/}。
 *
 * <p>安全约束（决策 5 只说"不加固既有 /file/"，新增端点自身的安全仍要做）：
 * <ul>
 *   <li>只认 {@code /lab/assets/} 前缀；文件名只允许 {@code [A-Za-z0-9._-]}</li>
 *   <li>拒绝 {@code ..}、路径分隔符、空名——防止目录穿越</li>
 *   <li>端点只服务该目录，不触碰外部存储</li>
 *   <li>由调用方额外校验请求来源为回环地址</li>
 * </ul>
 *
 * <p>纯 JDK，便于单测路径白名单。
 */
public final class LabAssetPath {

    public static final String PREFIX = "/lab/assets/";
    public static final String ASSET_DIR = "assets";
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    private LabAssetPath() {
    }

    public static boolean isSafe(String fileName) {
        if (fileName == null || fileName.length() == 0 || fileName.length() > 128) {
            return false;
        }
        if (fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
            return false;
        }
        return SAFE_NAME.matcher(fileName).matches();
    }

    /** URI → 合法文件名；非法返回 null。传入的 uri 不含查询串。 */
    public static String resolve(String uri) {
        if (uri == null || !uri.startsWith(PREFIX)) {
            return null;
        }
        String name = uri.substring(PREFIX.length());
        int q = name.indexOf('?');
        if (q >= 0) {
            name = name.substring(0, q);
        }
        return isSafe(name) ? name : null;
    }

    /** 生成配置里写入的引用地址。 */
    public static String assetUrl(int port, String fileName) {
        if (!isSafe(fileName)) {
            return "";
        }
        return "http://127.0.0.1:" + port + PREFIX + fileName;
    }

    /** 请求来源是否为回环，供 RemoteServer 判断。 */
    public static boolean isLoopback(String remoteAddress) {
        return remoteAddress != null
                && (remoteAddress.startsWith("127.") || "::1".equals(remoteAddress)
                || "0:0:0:0:0:0:0:1".equals(remoteAddress));
    }
}
