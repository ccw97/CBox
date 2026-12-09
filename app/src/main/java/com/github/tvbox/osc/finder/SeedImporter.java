package com.github.tvbox.osc.finder;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 桌面 15 条内置种子的「一次性导入」（0-B 决策 6）。
 *
 * <p>用户已定：以 {@code TVBoxAPP} 既有的可编辑索引站为主，桌面硬编码种子
 * 只作为初始补充<b>导入一次</b>，此后不进入运行期发现主链路。
 * 本类把 {@link SeedCatalog} 落到 {@code files/finder/seed_catalog.json}，
 * 之后扫描只读这个文件；标记位保证不重复写、也不覆盖用户后续编辑。
 *
 * <p>为什么落文件而不是直接读常量：让"导入结果可编辑、可被索引站替换"，
 * 与既有 {@code SourceIndex} / {@code IndexSiteStore} 的设计取向一致。
 */
public final class SeedImporter {

    private static final String SP_NAME = "finder_seed_import";
    private static final String KEY_DONE = "imported_v1";
    private static final String FILE_NAME = "seed_catalog.json";

    private SeedImporter() {
    }

    public static void ensureImported(Context context) {
        SharedPreferences sp = context.getApplicationContext()
                .getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
        if (sp.getBoolean(KEY_DONE, false)) {
            return;
        }
        JsonObject root = new JsonObject();
        JsonArray vod = new JsonArray();
        for (String u : SeedImportLogic.vodSeeds()) {
            vod.add(u);
        }
        JsonArray live = new JsonArray();
        for (String u : SeedImportLogic.liveSeeds()) {
            live.add(u);
        }
        root.add("vod", vod);
        root.add("live", live);
        root.addProperty("imported_from", "tvbox-dl SEED_SOURCES / SEED_LIVE");
        if (write(context, root.toString())) {
            sp.edit().putBoolean(KEY_DONE, true).apply();
        }
    }

    /** 已导入的种子作为扫描候选；文件损坏时回退到内置常量，保证功能不中断。 */
    public static List<ScanCandidate> loadCandidates(Context context) {
        ensureImported(context);
        List<ScanCandidate> out = new ArrayList<ScanCandidate>();
        JsonObject root = read(context);
        if (root == null) {
            for (String u : SeedImportLogic.vodSeeds()) {
                out.add(new ScanCandidate(SeedCatalog.FEIMAO.equals(u) ? "肥猫" : "内置种子", u, "种子", false));
            }
            for (String u : SeedImportLogic.liveSeeds()) {
                out.add(new ScanCandidate("直播种子", u, "种子", true));
            }
            return out;
        }
        List<String> vod = strings(root, "vod");
        // 已经完成首次导入的安装仍使用旧目录；只补固定入口，保留原有编辑。
        if (!vod.contains(SeedCatalog.FEIMAO)) {
            vod.add(SeedCatalog.FEIMAO);
        }
        for (String u : vod) {
            out.add(new ScanCandidate(SeedCatalog.FEIMAO.equals(u) ? "肥猫" : "内置种子", u, "种子", false));
        }
        for (String u : strings(root, "live")) {
            out.add(new ScanCandidate("直播种子", u, "种子", true));
        }
        return out;
    }

    /** 判断一个外部候选是否属于直播（URL 后缀或已在直播种子里）。 */
    public static boolean looksLive(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase();
        if (lower.contains(".m3u") || lower.contains("#genre#")) {
            return true;
        }
        return Arrays.asList(SeedCatalog.LIVE_SEEDS).contains(url);
    }

    private static List<String> strings(JsonObject root, String key) {
        List<String> out = new ArrayList<String>();
        JsonElement el = root == null ? null : root.get(key);
        if (el == null || !el.isJsonArray()) {
            return out;
        }
        for (JsonElement e : el.getAsJsonArray()) {
            if (e != null && e.isJsonPrimitive()) {
                out.add(e.getAsString());
            }
        }
        return out;
    }

    private static File file(Context context) {
        return new File(new File(context.getFilesDir(), "finder"), FILE_NAME);
    }

    private static boolean write(Context context, String json) {
        File target = file(context);
        File dir = target.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            return false;
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(target);
            out.write(json.getBytes("UTF-8"));
            out.getFD().sync();
            return true;
        } catch (Throwable th) {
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

    private static JsonObject read(Context context) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(file(context));
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            JsonElement el = JsonParser.parseString(
                    new String(bos.toByteArray(), "UTF-8"));
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Throwable th) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
