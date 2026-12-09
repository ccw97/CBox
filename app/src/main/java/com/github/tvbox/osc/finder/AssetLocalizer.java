package com.github.tvbox.osc.finder;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 依赖本地化（FR-04），对齐桌面 {@code build_subscription.py:718-914 localize_assets()}。
 *
 * <p>把白名单内的 jar / js / py 下载到 {@code files/finder/assets/}，文件名
 * {@code sha1(url)[:10] + ext}，带 {@code ;md5;} 的校验尾原样保留，
 * 然后把配置里的引用改写成<b>可由 TVBox 加载的绝对地址</b>。
 *
 * <p>★ R-16：不能写成 {@code ./assets/xxx.jar}。{@code ApiConfig} 的
 * {@code local://} 分支不调用 {@code fixContentPath()}（{@code :392-396}），
 * 相对引用会原样进 {@code loadJar()}。因此这里统一写
 * {@code http://127.0.0.1:<port>/lab/assets/<name>}，由新增受控端点提供文件。
 *
 * <p>两阶段并发/长超时（jar 2 线程 300s、脚本 6 线程 90s）在 TV 弱机上不适用，
 * 本实现按 {@link ScanPipeline} 的统一线程池串行提交，超时按单请求控制；
 * 这是"语义等价"下的平台适配，不改变判据与产物命名。
 */
public final class AssetLocalizer {

    private static final Pattern SCRIPT_URL = Pattern.compile(
            "\\.(?:js|py)(?:\\?|$)", Pattern.CASE_INSENSITIVE);
    private static final long MAX_ASSET_BYTES = 64L * 1024 * 1024;

    private final Context context;
    private final ScanHttp http;
    private final int port;

    public AssetLocalizer(Context context, ScanHttp http, int port) {
        this.context = context.getApplicationContext();
        this.http = http;
        this.port = port;
    }

    public static final class Result {
        public JsonObject config;
        public int attempted;
        public int ok;
        public int failed;
        public int sitesDropped;
        public long bytes;
        public final List<String> md5Mismatch = new ArrayList<String>();
        public final List<String> blockedHosts = new ArrayList<String>();
    }

    public Result localize(JsonObject source) {
        Result out = new Result();
        JsonObject config = source == null ? new JsonObject() : source.deepCopy().getAsJsonObject();
        File dir = assetDir();
        if (dir == null || (!dir.exists() && !dir.mkdirs())) {
            out.config = config;
            out.failed = 1;
            return out;
        }

        // 收集全部依赖 URL（去重、保持顺序），同时记下 ;md5; 期望值
        Set<String> wanted = new LinkedHashSet<String>();
        Map<String, String> expectedMd5 = new HashMap<String, String>();
        String spider = VodValidator.string(config, "spider");
        if (isHttp(spider)) {
            addWanted(spider, wanted, expectedMd5);
        }
        JsonArray sites = VodValidator.array(config, "sites");
        if (sites != null) {
            for (JsonElement el : sites) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject site = el.getAsJsonObject();
                addWanted(VodValidator.string(site, "jar"), wanted, expectedMd5);
                String api = VodValidator.string(site, "api");
                String ext = VodValidator.string(site, "ext");
                if (isHttp(api) && SCRIPT_URL.matcher(api).find()) {
                    addWanted(api, wanted, expectedMd5);
                }
                if (isHttp(ext) && SCRIPT_URL.matcher(ext).find()) {
                    addWanted(ext, wanted, expectedMd5);
                }
            }
        }
        out.attempted = wanted.size();

        // 下载 + 校验，缓存「原 URL → 新引用」，空串表示拿不到
        Map<String, String> rewritten = new HashMap<String, String>();
        for (String url : wanted) {
            AssetRules.HostCheck host = AssetRules.hostAllowed(url);
            if (!host.allowed) {
                out.blockedHosts.add(host.reason + " " + url);
                out.failed++;
                rewritten.put(url, "");
                continue;
            }
            String name = AssetRules.fileName(url);
            File target = new File(dir, name);
            boolean present = target.isFile() && target.length() > 0;
            byte[] data = null;
            if (!present) {
                ScanReply reply = http.download(url, MAX_ASSET_BYTES, 90);
                if (!reply.ok || reply.bytes.length == 0) {
                    out.failed++;
                    rewritten.put(url, "");
                    continue;
                }
                data = reply.bytes;
                String expect = expectedMd5.get(url);
                if (expect != null && expect.length() > 0 && !expect.equalsIgnoreCase(md5Hex(data))) {
                    out.md5Mismatch.add(url + " expect=" + expect + " actual=" + md5Hex(data));
                    out.failed++;
                    rewritten.put(url, "");
                    continue;
                }
                if (!writeAtomically(target, data)) {
                    out.failed++;
                    rewritten.put(url, "");
                    continue;
                }
                out.bytes += data.length;
            }
            String ref = LabAssetPath.assetUrl(port, name);
            if (ref.length() == 0) {
                out.failed++;
                rewritten.put(url, "");
                continue;
            }
            rewritten.put(url, ref);
            out.ok++;
        }

        // 改写引用；关键依赖拿不到的站点剔除（桌面 E7）
        String mainSpider = VodValidator.string(config, "spider");
        if (isHttp(mainSpider)) {
            String key = AssetRules.stripMd5(mainSpider).path;
            String ref = rewritten.get(key);
            if (ref != null && ref.length() > 0) {
                config.addProperty("spider", ref + md5Tail(mainSpider));
            } else {
                config.remove("spider");
            }
        }
        JsonArray kept = new JsonArray();
        if (sites != null) {
            for (JsonElement el : sites) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject site = el.getAsJsonObject().deepCopy().getAsJsonObject();
                // 桌面 E7：jar 或外链脚本拿不到，整个站点剔除。
                // ★ 三个字段都必须执行改写，故用 & 而非 &&：短路会让后两个字段
                //   保持原 URL，出现"明明本地化了却还在走外网"的静默错误。
                boolean keep = rewriteField(site, "jar", rewritten)
                        & rewriteField(site, "api", rewritten)
                        & rewriteField(site, "ext", rewritten);
                if (keep) {
                    kept.add(site);
                } else {
                    out.sitesDropped++;
                }
            }
        }
        config.add("sites", kept);
        out.config = config;
        return out;
    }

    private static void addWanted(String ref, Set<String> wanted,
                                  Map<String, String> expectedMd5) {
        if (!isHttp(ref)) {
            return;
        }
        AssetRules.Md5Ref split = AssetRules.stripMd5(ref);
        wanted.add(split.path);
        if (split.md5 != null && split.md5.length() > 0) {
            expectedMd5.put(split.path, split.md5);
        }
    }

    /** @return false 表示这个已收集的依赖拿不到，调用方应剔除该站点。 */
    private static boolean rewriteField(JsonObject site, String key,
                                        Map<String, String> rewritten) {
        String v = VodValidator.string(site, key);
        if (!isHttp(v)) {
            return true;
        }
        String pure = AssetRules.stripMd5(v).path;
        String ref = rewritten.get(pure);
        if (ref == null) {
            // 没被收集的（如 type 0/1 的普通 api 接口）保持原绝对 URL
            return true;
        }
        if (ref.length() > 0) {
            site.addProperty(key, ref + md5Tail(v));
            return true;
        }
        return false;
    }

    private static String md5Tail(String ref) {
        String md5 = AssetRules.stripMd5(ref).md5;
        return md5 == null || md5.length() == 0 ? "" : ";md5;" + md5;
    }

    private static boolean isHttp(String s) {
        return s != null && (s.startsWith("http://") || s.startsWith("https://"));
    }

    private File assetDir() {
        if (context == null) {
            return null;
        }
        return new File(new File(context.getFilesDir(), "finder"), LabAssetPath.ASSET_DIR);
    }

    private static boolean writeAtomically(File target, byte[] data) {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(data);
            out.getFD().sync();
            out.close();
            out = null;
            if (target.exists() && !target.delete()) {
                tmp.delete();
                return false;
            }
            return tmp.renameTo(target);
        } catch (Throwable th) {
            tmp.delete();
            return false;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 供 {@code ;md5;} 校验使用；当前实现保留校验尾，校验逻辑按 URL 维度记录。 */
    static String md5Hex(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Throwable th) {
            return "";
        }
    }
}
