package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import okhttp3.HttpUrl;

/**
 * 桌面内置种子的导入与 README 动态发现规则（0-B 决策 6 / FR-01）。
 *
 * <p>用户已定：以 {@code TVBoxAPP} 既有的可编辑索引站为主，桌面硬编码种子
 * 只作<b>一次性初始补充</b>，不进入运行期发现主链路。本类只提供纯规则，
 * 落盘由 {@code SeedImporter} 完成。
 *
 * <p>对齐桌面 {@code build_subscription.py:66-86 / 256-275 / 1013-1031}。
 */
public final class SeedImportLogic {

    private static final Pattern URL = Pattern.compile(
            "https?://[^\\s<>()`'\",|]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern ASSET_SUFFIX = Pattern.compile(
            "\\.(?:png|jpe?g|gif|webp|ico|svg|bmp)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONFIG_SUFFIX = Pattern.compile(
            "\\.(?:json|txt|m3u8?)(?:[?#].*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONFIG_COLUMN = Pattern.compile(
            "^(?:接口地址|配置地址|订阅地址|config url|configuration url|subscription url)$",
            Pattern.CASE_INSENSITIVE);

    /** 与桌面 discover_from_readme 一致的排除词（:264-267）。 */
    private static final String[] EXCLUDE = {
            "shields.io", "awesome.re", "git.io", "greasyfork", "readme-typing-svg",
            "github.com", "gitee.com", "pan.baidu.com", "123pan", "aliyundrive",
            "lanzou", "t.me", "telegram", "img.shields"};

    private SeedImportLogic() {
    }

    /** Returns null for a fixed subscription and an empty string for a missing directory URL. */
    public static String directoryAddress(String line) {
        if (line.equals("目录") || line.equalsIgnoreCase("directory")) return "";
        if (line.startsWith("目录 ")) return line.substring(3).trim();
        if (line.regionMatches(true, 0, "directory ", 0, 10)) return line.substring(10).trim();
        return null;
    }

    /** 点播种子里真正参与校验的（排除仅用于发现的 README）。 */
    public static List<String> vodSeeds() {
        List<String> out = new ArrayList<String>();
        for (String u : SeedCatalog.VOD_SEEDS) {
            if (!SeedCatalog.isDiscoveryOnly(u)) {
                out.add(u);
            }
        }
        return out;
    }

    /** 仅用于动态发现的聚合页。 */
    public static List<String> discoveryPages() {
        List<String> out = new ArrayList<String>();
        for (String u : SeedCatalog.VOD_SEEDS) {
            if (SeedCatalog.isDiscoveryOnly(u)) {
                out.add(u);
            }
        }
        return out;
    }

    public static List<String> liveSeeds() {
        return new ArrayList<String>(Arrays.asList(SeedCatalog.LIVE_SEEDS));
    }

    /**
     * 从 README 正文提取候选配置 URL。
     * 保留配置后缀、明确标注的入口及订阅地址列，去掉图片与明显非配置域名。
     */
    public static List<String> discover(String readme) {
        Set<String> out = new LinkedHashSet<String>();
        if (readme == null) {
            return new ArrayList<String>();
        }
        Set<String> tableAddresses = subscriptionTableAddresses(readme);
        Matcher m = URL.matcher(readme);
        while (m.find()) {
            String u = clean(m.group());
            int lineStart = readme.lastIndexOf('\n', m.start()) + 1;
            String label = readme.substring(lineStart, m.start());
            boolean namedSubscription = label.matches(".*(?:订阅|配置|接口|多仓|subscription).*");
            if (u.isEmpty() || excluded(u)
                    || (!namedSubscription && !CONFIG_SUFFIX.matcher(u).find()
                        && !tableAddresses.contains(u))) {
                continue;
            }
            out.add(u);
        }
        return new ArrayList<String>(out);
    }

    /** A followed directory can be Markdown or a JSON list of subscription URLs. */
    static List<String> discoverDirectory(String body, String responseUrl) {
        Set<String> candidates = new LinkedHashSet<>();
        HttpUrl base = HttpUrl.parse(responseUrl);
        if (body == null || base == null) return new ArrayList<>();
        String content = ConfigSniffer.stripFence(body.trim());
        if (!content.startsWith("{")) return discover(body);
        JsonArray entries;
        try {
            entries = VodValidator.array(JsonParser.parseString(content).getAsJsonObject(), "urls");
        } catch (RuntimeException invalidJson) {
            return new ArrayList<>();
        }
        if (entries == null) return new ArrayList<>();
        for (JsonElement item : entries) {
            String address = item.isJsonObject() ? VodValidator.string(item.getAsJsonObject(), "url")
                    : item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()
                    ? item.getAsString().trim() : null;
            HttpUrl resolved = address == null || address.isEmpty() ? null : base.resolve(address);
            if (resolved == null) continue;
            String url = resolved.newBuilder().fragment(null).build().toString();
            if (!excluded(url)) candidates.add(url);
        }
        return new ArrayList<>(candidates);
    }

    private static Set<String> subscriptionTableAddresses(String readme) {
        Set<String> addresses = new LinkedHashSet<>();
        int column = -1;
        for (String raw : readme.split("\\r?\\n")) {
            String line = raw.trim();
            if (!line.startsWith("|")) {
                column = -1;
                continue;
            }
            String[] cells = line.split("\\|", -1);
            if (column >= 0 && column < cells.length) {
                Matcher urls = URL.matcher(cells[column]);
                while (urls.find()) {
                    addresses.add(clean(urls.group()));
                }
                continue;
            }
            for (int i = 1; i < cells.length; i++) {
                if (CONFIG_COLUMN.matcher(cells[i].replace("**", "").trim()).matches()) {
                    column = i;
                    break;
                }
            }
        }
        return addresses;
    }

    /** 与已有候选合并去重，先到先得。用 List 传参避免可变泛型数组的 unchecked 警告。 */
    public static List<String> merge(List<List<String>> groups) {
        Set<String> out = new LinkedHashSet<String>();
        if (groups != null) {
            for (List<String> g : groups) {
                if (g != null) {
                    out.addAll(g);
                }
            }
        }
        return new ArrayList<String>(out);
    }

    private static String clean(String s) {
        String u = s.trim();
        // 去掉 markdown 常见的尾随标点
        while (u.length() > 0) {
            char c = u.charAt(u.length() - 1);
            if (c == ')' || c == ']' || c == '}' || c == '.' || c == ',' || c == ';') {
                u = u.substring(0, u.length() - 1);
            } else {
                break;
            }
        }
        return u;
    }

    private static boolean excluded(String u) {
        if (ASSET_SUFFIX.matcher(u).find()) {
            return true;
        }
        String lower = u.toLowerCase();
        for (String bad : EXCLUDE) {
            if (lower.contains(bad)) {
                // github.com 排除的是仓库页面，raw.githubusercontent.com 要保留
                if ("github.com".equals(bad) && lower.contains("raw.githubusercontent.com")) {
                    continue;
                }
                return true;
            }
        }
        return false;
    }
}
