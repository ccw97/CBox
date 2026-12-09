package com.github.tvbox.osc.finder;

import android.content.Context;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 线路探测结果的独立产物（设计文档 08 · WP3 §3.7）。
 *
 * <p>★ 写 {@code files/finder/probe_report.json}，**不碰扫描侧的 {@code report.json}**：
 * {@code ScanPipeline:281} 每次扫描都会重写那份文件，两个写入者共写会互相覆盖
 * ——这正是 05 对比报告里 merged/lab 产物冲突的同一教训。
 *
 * <p>先写 tmp 再 rename，避免播放页读到半截 JSON；最多保留最近 50 条。
 */
public final class ProbeReportStore {

    public static final String FILE_NAME = "probe_report.json";
    private static final int MAX_RECORDS = 50;

    private ProbeReportStore() {
    }

    public static void append(Context context, ProbeResult result, ProbeCounters counters) {
        if (context == null || result == null) {
            return;
        }
        try {
            File dir = new File(context.getFilesDir(), "finder");
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            File target = new File(dir, FILE_NAME);
            File tmp = new File(dir, FILE_NAME + ".tmp");
            JsonObject root = readRoot(target);
            JsonArray records = root.has("records") && root.get("records").isJsonArray()
                    ? root.getAsJsonArray("records") : new JsonArray();
            records.add(new Gson().toJsonTree(result, ProbeResult.class));
            while (records.size() > MAX_RECORDS) {
                records.remove(0);
            }
            root.add("records", records);
            root.addProperty("updatedAt", System.currentTimeMillis());
            if (counters != null) {
                root.addProperty("counters", counters.brief());
            }
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(new GsonBuilder().setPrettyPrinting().create()
                        .toJson(root).getBytes("UTF-8"));
                out.flush();
            } finally {
                out.close();
            }
            if (target.exists() && !target.delete()) {
                tmp.delete();
                return;
            }
            tmp.renameTo(target);
        } catch (Throwable ignored) {
            // 留痕失败绝不能影响播放
        }
    }

    private static JsonObject readRoot(File target) {
        try {
            if (target.isFile()) {
                // ★ minSdk 19/21：java.nio.file.Files 是 API 26+，这里必须用流读
                FileInputStream in = new FileInputStream(target);
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                try {
                    byte[] chunk = new byte[4096];
                    int n;
                    while ((n = in.read(chunk)) > 0) {
                        buf.write(chunk, 0, n);
                    }
                } finally {
                    in.close();
                }
                JsonElement el = JsonParser.parseString(
                        new String(buf.toByteArray(), "UTF-8"));
                if (el != null && el.isJsonObject()) {
                    return el.getAsJsonObject();
                }
            }
        } catch (Throwable ignored) {
        }
        return new JsonObject();
    }
}
