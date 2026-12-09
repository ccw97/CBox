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
import java.util.ArrayList;
import java.util.List;

/**
 * S2/S3 的独立留痕（设计文档 08 §10.7）。
 *
 * <p>★ 两个产物都<b>独立成文件</b>，不追加到扫描侧 {@code report.json}，
 * 也不与 {@code probe_report.json} 共写——两个写入者共写同一文件会互相覆盖
 * （05 报告 merged/lab 分文件的教训）。
 *
 * <p>★ 用 {@code FileInputStream} 而非 {@code java.nio.file}：工程 minSdk 19，
 * NIO.2 在旧设备上会直接抛异常（上一轮已踩过）。所有异常静默吞掉，
 * 留痕失败绝不影响播放。
 */
public final class QualityStore {

    public static final String PLAYBACK_FILE = "playback_quality.json";
    public static final String FEEDBACK_FILE = "quality_feedback.json";
    private static final int MAX_RECORDS = 100;
    private static final Gson GSON = new Gson();
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().create();

    private QualityStore() {
    }

    public static void appendPlayback(Context context, PlaybackQuality q) {
        if (context == null || q == null) return;
        append(context, PLAYBACK_FILE, "playback", GSON.toJsonTree(q, PlaybackQuality.class));
    }

    public static void appendFeedback(Context context, QualityFeedback.Entry e) {
        if (context == null || e == null) return;
        append(context, FEEDBACK_FILE, "feedback", GSON.toJsonTree(e, QualityFeedback.Entry.class));
    }

    /** 读回全部反馈记录，交给纯 JDK 的 {@link QualityFeedback} 过滤与判定。 */
    public static List<QualityFeedback.Entry> feedback(Context context) {
        List<QualityFeedback.Entry> out = new ArrayList<QualityFeedback.Entry>();
        if (context == null) return out;
        JsonObject root = readRoot(context, FEEDBACK_FILE);
        JsonArray arr = root.has("feedback") && root.get("feedback").isJsonArray()
                ? root.getAsJsonArray("feedback") : new JsonArray();
        for (JsonElement el : arr) {
            try {
                QualityFeedback.Entry e = GSON.fromJson(el, QualityFeedback.Entry.class);
                if (e != null) out.add(e);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static void append(Context context, String fileName, String key, JsonElement item) {
        try {
            JsonObject root = readRoot(context, fileName);
            JsonArray arr = root.has(key) && root.get(key).isJsonArray()
                    ? root.getAsJsonArray(key) : new JsonArray();
            arr.add(item);
            while (arr.size() > MAX_RECORDS) arr.remove(0);
            root.add(key, arr);
            root.addProperty("updatedAt", System.currentTimeMillis());
            writeRoot(context, fileName, root);
        } catch (Throwable ignored) {
        }
    }

    private static File dir(Context context) {
        File d = new File(context.getApplicationContext().getFilesDir(), "finder");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static JsonObject readRoot(Context context, String fileName) {
        File target = new File(dir(context), fileName);
        if (!target.isFile()) return new JsonObject();
        FileInputStream in = null;
        try {
            in = new FileInputStream(target);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            JsonElement el = JsonParser.parseString(new String(buf.toByteArray(), "UTF-8"));
            if (el != null && el.isJsonObject()) return el.getAsJsonObject();
        } catch (Throwable ignored) {
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
        return new JsonObject();
    }

    private static void writeRoot(Context context, String fileName, JsonObject root) {
        File target = new File(dir(context), fileName);
        File tmp = new File(dir(context), fileName + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(PRETTY.toJson(root).getBytes("UTF-8"));
            out.flush();
            out.close();
            out = null;
            if (target.exists() && !target.delete()) {
                tmp.delete();
                return;
            }
            tmp.renameTo(target);
        } catch (Throwable ignored) {
            try { tmp.delete(); } catch (Throwable ignored2) { }
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }
}
