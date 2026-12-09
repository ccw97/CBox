package com.github.tvbox.osc.finder;

import com.github.tvbox.osc.api.ApiConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * 点播配置五层校验中的 L1~L4（方案 FR-02）。
 *
 * <p>桌面 {@code build_subscription.py:332-393} 的四层，逐条对齐：
 * <ol>
 *   <li><b>L1 可达</b>：GET 10s、status &lt; 400、正文非空（{@code http_get}）</li>
 *   <li><b>L2 结构</b>：只接受 VOD_SITE / VOD_MULTI / LIVE_ONLY（{@code classify}）</li>
 *   <li><b>L3 新鲜度</b>：GitHub Commits API → 回退 Last-Modified；
 *       <b>取不到时间只记 warning 不淘汰</b>（{@code :361-372}）</li>
 *   <li><b>L4 依赖 jar 可达</b>：HEAD 顶层 spider，不可达即淘汰（{@code :374-390}）</li>
 * </ol>
 * 第 5 层是直播抽样测流，见 {@link LiveValidator}。
 *
 * <p>安全：只做文本解析，绝不调用 {@code ApiConfig.parseJson()}（会清空当前配置），
 * 也绝不 {@code loadJar()} / {@code getCSP()}（等于执行远程 jar）。
 * 复用 {@link ConfigSniffer} 的纯函数约定。
 */
public final class VodValidator {

    private static final int CONNECT_TIMEOUT = 10;
    private static final int FRESHNESS_TIMEOUT = 15;
    private static final int HEAD_TIMEOUT = 10;
    private static final int MAX_SUB_CONFIGS = 40;
    private static final int MAX_DISCOVERED_CHILDREN = 250;
    private static final int MAX_SUB_DEPTH = 3;

    interface Cancellation {
        boolean requested();
    }
    interface Snapshots {
        ScanReply get(ScanHttp http, String url, int seconds);
        JsonObject read(String kind, String key);
        void write(String kind, String key, JsonObject object);
        void remove(String kind, String key);
    }
    interface ChildOrigins {
        void record(String root, String parent, List<String> children);
    }
    private final Cancellation cancellation;
    private final Snapshots snapshots;
    private final ChildOrigins childOrigins;

    private final ScanHttp http;
    private final ScanOptions options;

    public VodValidator(ScanHttp http, ScanOptions options) {
        this(http, options, () -> false);
    }

    VodValidator(ScanHttp http, ScanOptions options, Cancellation cancellation) {
        this(http, options, cancellation, null);
    }

    VodValidator(ScanHttp http, ScanOptions options, Cancellation cancellation,
                 Snapshots snapshots) {
        this(http, options, cancellation, snapshots, (root, parent, children) -> {});
    }

    VodValidator(ScanHttp http, ScanOptions options, Cancellation cancellation,
                 Snapshots snapshots, ChildOrigins childOrigins) {
        this.snapshots = snapshots;
        this.cancellation = cancellation;
        this.childOrigins = childOrigins;
        this.http = http;
        this.options = options == null ? ScanOptions.defaults() : options;
    }

    public static final class Validation {
        public final ScanReport.VodRecord record;
        /** 通过校验的配置根对象，供聚合阶段使用；多仓时可能有多个。 */
        public final List<JsonObject> roots;

        Validation(ScanReport.VodRecord record, List<JsonObject> roots) {
            this.record = record;
            this.roots = roots;
        }
    }

    public Validation validate(ScanCandidate candidate) {
        ScanReport.VodRecord rec = new ScanReport.VodRecord();
        rec.url = candidate.url;
        rec.name = candidate.name;
        rec.origins.addAll(candidate.origins());
        List<JsonObject> roots = new ArrayList<JsonObject>();

        if (!candidate.valid()) {
            rec.error = "地址非法";
            return new Validation(rec, roots);
        }
        long start = System.currentTimeMillis();
        ScanReply reply = subscription(candidate.url);
        rec.elapsedMs = reply.latencyMs;
        if (!reply.ok) {
            rec.error = "L1 下载失败：" + reply.message;
            return new Validation(rec, roots);
        }
        if (reply.text.trim().length() == 0) {
            rec.error = "L1 空响应体";
            return new Validation(rec, roots);
        }

        // ---------- L2 结构 ----------
        ConfigClassifier.Result cls = ConfigClassifier.classify(reply.text);
        rec.kind = cls.kind;
        if (!ConfigClassifier.isVod(cls.kind)) {
            rec.error = "L2 非点播配置：" + cls.kind;
            return new Validation(rec, roots);
        }
        String baseUrl = finalUrl(reply, candidate.url);
        JsonObject root = parseRoot(reply.text, baseUrl);
        if (root == null) {
            rec.error = "L2 JSON 解析失败";
            return new Validation(rec, roots);
        }
        // 真机 parseApiCollection() 的口径：有 sites 就忽略 urls
        JsonArray sites = array(root, "sites");
        if (sites == null || sites.size() == 0) {
            if (array(root, "urls") != null) {
                return expandMulti(candidate, root, baseUrl, rec, roots);
            }
            rec.error = "L2 没有 sites";
            return new Validation(rec, roots);
        }
        rec.siteCount = sites.size();

        // ---------- L3 新鲜度 ----------
        if (applyFreshness(candidate.url, rec)) {
            return new Validation(rec, roots);
        }

        // ---------- L4 依赖 jar 可达 ----------
        String spider = string(root, "spider");
        if (spider != null && spider.length() > 0 && spider.startsWith("http")) {
            AssetRules.Md5Ref split = AssetRules.stripMd5(spider);
            String abs = AssetRules.absolutize(baseUrl, split.path);
            ScanReply head = http.head(abs, null, HEAD_TIMEOUT);
            rec.jarOk = head.ok;
            String len = head.header("Content-Length");
            rec.jarSize = parseLong(len);
            if (!head.ok) {
                rec.error = "L4 jar 不可达：" + head.message;
                return new Validation(rec, roots);
            }
        } else {
            // 没有 spider 不算失败：纯 type 0/1 配置本来就不需要 jar
            rec.jarOk = true;
        }

        rec.ok = true;
        roots.add(root);
        return new Validation(rec, roots);
    }

    private ScanReply subscription(String url) {
        return snapshots == null ? http.get(url, null, CONNECT_TIMEOUT)
                : snapshots.get(http, url, CONNECT_TIMEOUT);
    }

    private static String finalUrl(ScanReply reply, String requested) {
        String address = reply.header("X-Scan-Final-Url");
        return address.isEmpty() ? requested : address;
    }

    private static final class Child {
        final String url;
        final int depth;

        Child(String url, int depth) {
            this.url = url;
            this.depth = depth;
        }
    }

    private void enqueueChildren(ArrayDeque<Child> queue, Set<String> seen, JsonObject root,
                                 String rootUrl, String base, int depth) {
        JsonArray urls = array(root, "urls");
        if (urls == null || depth > MAX_SUB_DEPTH) {
            return;
        }
        okhttp3.HttpUrl parent = okhttp3.HttpUrl.parse(base);
        if (parent == null) {
            return;
        }
        List<String> children = new ArrayList<>();
        for (JsonElement entry : urls) {
            if (seen.size() > MAX_DISCOVERED_CHILDREN || children.size() >= MAX_DISCOVERED_CHILDREN) {
                break;
            }
            String address = entry.isJsonObject() ? string(entry.getAsJsonObject(), "url")
                    : entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString()
                    ? entry.getAsString() : null;
            okhttp3.HttpUrl resolved = address == null || address.trim().isEmpty()
                    ? null : parent.resolve(address.trim());
            if (resolved != null) {
                String url = resolved.newBuilder().fragment(null).build().toString();
                children.add(url);
                if (seen.add(url)) {
                    queue.addLast(new Child(url, depth));
                }
            }
        }
        childOrigins.record(rootUrl, base, children);
    }

    /** 在三层及四十个子入口预算内展开多仓。 */
    private Validation expandMulti(ScanCandidate candidate, JsonObject shell, String baseUrl,
                                   ScanReport.VodRecord rec, List<JsonObject> roots) {
        ArrayDeque<Child> queue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        String fingerprint = SubscriptionSnapshots.digest(baseUrl + "\n" + shell);
        if (!restore(candidate.url, fingerprint, queue, seen, roots)) {
            seen.add(candidate.url);
            seen.add(baseUrl);
            enqueueChildren(queue, seen, shell, candidate.url, baseUrl, 1);
        }
        int requests = 0;
        while (!queue.isEmpty() && !cancellation.requested() && requests < MAX_SUB_CONFIGS) {
            if (requests % 10 == 0) {
                checkpoint(candidate.url, fingerprint, queue, seen, roots);
            }
            Child child = queue.peekFirst();
            ScanReply reply = subscription(child.url);
            if (cancellation.requested()) break;
            queue.removeFirst();
            requests++;
            if (!reply.ok) {
                continue;
            }
            String childBase = finalUrl(reply, child.url);
            if (!childBase.equals(child.url) && !seen.add(childBase)) {
                continue;
            }
            JsonObject sub = parseRoot(reply.text, childBase);
            if (sub == null) {
                continue;
            }
            JsonArray sites = array(sub, "sites");
            if (sites == null || sites.size() == 0) {
                enqueueChildren(queue, seen, sub, candidate.url, childBase, child.depth + 1);
                continue;
            }
            roots.add(sub);
        }
        rec.pendingChildren = queue.size();
        checkpoint(candidate.url, fingerprint, queue, seen, roots);
        for (JsonObject root : roots) {
            rec.siteCount += array(root, "sites").size();
        }
        if (cancellation.requested()) return new Validation(rec, roots);
        if (roots.isEmpty()) {
            rec.error = "L2 多仓线路均不可用";
            return new Validation(rec, roots);
        }
        rec.kind = ConfigClassifier.VOD_MULTI;
        if (applyFreshness(candidate.url, rec)) {
            return new Validation(rec, roots);
        }
        rec.jarOk = true;
        rec.ok = true;
        return new Validation(rec, roots);
    }

    private boolean restore(String url, String fingerprint, ArrayDeque<Child> queue,
                            Set<String> seen, List<JsonObject> roots) {
        if (snapshots == null) return false;
        JsonObject state = snapshots.read("work", url);
        if (!fingerprint.equals(string(state, "fingerprint"))) return false;
        try {
            for (JsonElement entry : state.getAsJsonArray("pending")) {
                JsonObject item = entry.getAsJsonObject();
                queue.add(new Child(item.get("url").getAsString(), item.get("depth").getAsInt()));
            }
            for (JsonElement entry : state.getAsJsonArray("seen")) seen.add(entry.getAsString());
            for (JsonElement entry : state.getAsJsonArray("roots")) {
                JsonObject root = entry.getAsJsonObject();
                if (array(root, "sites") == null) throw new IllegalArgumentException("站点快照不完整");
                roots.add(root);
            }
            return true;
        } catch (RuntimeException invalid) {
            queue.clear();
            seen.clear();
            roots.clear();
            return false;
        }
    }

    private void checkpoint(String url, String fingerprint, ArrayDeque<Child> queue,
                            Set<String> seen, List<JsonObject> roots) {
        if (snapshots == null) return;
        if (queue.isEmpty()) {
            snapshots.remove("work", url);
            return;
        }
        JsonObject state = new JsonObject();
        state.addProperty("fingerprint", fingerprint);
        JsonArray pending = new JsonArray();
        for (Child child : queue) {
            JsonObject item = new JsonObject();
            item.addProperty("url", child.url);
            item.addProperty("depth", child.depth);
            pending.add(item);
        }
        state.add("pending", pending);
        JsonArray visited = new JsonArray();
        for (String address : seen) visited.add(address);
        state.add("seen", visited);
        JsonArray completed = new JsonArray();
        for (JsonObject root : roots) completed.add(root);
        state.add("roots", completed);
        snapshots.write("work", url, state);
    }

    /** @return true 表示已过期、调用方应立即返回（不要再覆写 rec.ok）。 */
    private boolean applyFreshness(String url, ScanReport.VodRecord rec) {
        long updatedMs = -1;
        String api = githubCommitApi(url);
        if (api != null) {
            ScanReply r = http.get(api, null, FRESHNESS_TIMEOUT);
            if (r.ok) {
                try {
                    JsonElement el = JsonParser.parseString(r.text);
                    if (el.isJsonArray() && el.getAsJsonArray().size() > 0) {
                        JsonObject first = el.getAsJsonArray().get(0).getAsJsonObject();
                        String date = first.getAsJsonObject("commit")
                                .getAsJsonObject("committer").get("date").getAsString();
                        updatedMs = Freshness.parseIso8601(date);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (updatedMs < 0) {
            ScanReply head = http.head(url, null, HEAD_TIMEOUT);
            updatedMs = Freshness.parseHttpDate(head.header("Last-Modified"));
        }
        rec.ageDays = Freshness.ageDays(updatedMs, System.currentTimeMillis());
        rec.updated = updatedMs > 0 ? new java.text.SimpleDateFormat(
                "yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date(updatedMs)) : "";
        if (Freshness.stale(rec.ageDays, options.maxAgeDays)) {
            rec.ok = false;
            rec.error = "L3 源已过期：" + Freshness.describe(rec.ageDays);
            return true;
        }
        return false;
    }

    /** 仅 raw.githubusercontent.com/&lt;owner&gt;/&lt;repo&gt;/&lt;branch&gt;/&lt;path&gt; 可查。 */
    static String githubCommitApi(String url) {
        final String prefix = "https://raw.githubusercontent.com/";
        if (url == null || !url.startsWith(prefix)) {
            return null;
        }
        String rest = url.substring(prefix.length());
        String[] parts = rest.split("/", 4);
        if (parts.length < 4) {
            return null;
        }
        try {
            String path = java.net.URLEncoder.encode(parts[3], "UTF-8");
            return "https://api.github.com/repos/" + parts[0] + "/" + parts[1]
                    + "/commits?path=" + path + "&per_page=1";
        } catch (Throwable th) {
            return null;
        }
    }

    /** 解密（复用上游纯函数）→ 去围栏 → 相对路径展开 → Gson 解析。 */
    private static JsonObject parseRoot(String raw, String baseUrl) {
        try {
            String json = ApiConfig.FindResult(raw, null);
            if (json == null) {
                json = raw;
            }
            json = ConfigSniffer.stripFence(json.trim());
            if (baseUrl.startsWith("http")) {
                json = LocalSourceMerger.resolveRelativePaths(json, baseUrl);
            }
            JsonElement el = JsonParser.parseString(json);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Throwable th) {
            return null;
        }
    }

    static JsonArray array(JsonObject obj, String key) {
        if (obj == null) {
            return null;
        }
        JsonElement e = obj.get(key);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : null;
    }

    static String string(JsonObject obj, String key) {
        if (obj == null) {
            return null;
        }
        JsonElement e = obj.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return null;
        }
        return e.getAsString().trim();
    }

    private static long parseLong(String s) {
        if (s == null || s.length() == 0) {
            return -1;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
