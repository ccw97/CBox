package com.github.tvbox.osc.finder;

import android.content.Context;
import android.util.AtomicFile;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;

/**
 * 本地合并源的存储。
 *
 * <p>文件放在 App 私有目录 {@code files/finder/}，用 {@code local://文件名} 作为配置地址，
 * 由 {@code ApiConfig} 直接读文件。不用 {@code file://}：那条路径会被转成 clan 地址、
 * 经本地 HTTP 服务读外部存储，API 23+ 需要存储权限，API 24+ 还受 file:// 暴露限制。
 */
public final class LocalSourceStore {

    public static final String SCHEME = "local://";
    /** 自动获取（后台合并）产物。 */
    public static final String MERGED_FILE = "merged_sources.json";
    public static final String MERGED_URL = SCHEME + MERGED_FILE;
    public static final String MERGED_NAME = "本地合并源";

    /**
     * 源实验室（深度扫描）产物 —— ★ 必须与 MERGED_FILE 分开。
     *
     * <p>AutoSourceManager.runCycle() 每 1 小时后台刷新会重写 merged_sources.json，
     * 若两者共用，用户「应用此结果」后最多一小时扫描结果就被悄悄换掉。
     * ApiConfig 的 local:// 分支按前缀判定（isLocal），任意单文件名都能直接读，
     * 所以新增一个独立文件即可，无需改动配置加载链路。
     */
    public static final String LAB_FILE = "lab_sources.json";
    public static final String LAB_URL = SCHEME + LAB_FILE;
    public static final String LAB_NAME = "源实验室扫描结果";
    public static final String VERIFIED_URL = SCHEME + "lab_verified.json";
    public static final String STABLE_URL = SCHEME + "lab_stable.json";

    public static boolean writeVerified(Context context, String json, boolean stableOnly) {
        return writePublished(fileFor(context, stableOnly ? STABLE_URL : VERIFIED_URL), json);
    }

    private static synchronized boolean writePublished(File file, String json) {
        AtomicFile target = new AtomicFile(file);
        FileOutputStream stream = null;
        try {
            stream = target.startWrite();
            stream.write(json.getBytes(UTF_8));
            stream.getFD().sync();
            target.finishWrite(stream);
            return true;
        } catch (IOException error) {
            if (stream != null) target.failWrite(stream);
            return false;
        }
    }

    private static final String DIR = "finder";
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private LocalSourceStore() {
    }

    public static boolean isLocal(String url) {
        return url != null && url.startsWith(SCHEME);
    }

    public static File mergedFile(Context context) {
        return new File(new File(context.getFilesDir(), DIR), MERGED_FILE);
    }

    /** 读 local:// 地址对应的文件；地址非法或文件不存在返回 null。 */
    public static String read(Context context, String url) {
        File file = fileFor(context, url);
        if (LAB_URL.equals(url) || VERIFIED_URL.equals(url) || STABLE_URL.equals(url)) {
            return readPublished(file);
        }
        if (file == null || !file.isFile()) {
            return null;
        }
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), UTF_8);
        } catch (IOException e) {
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    /** 自动获取产物写入（后台合并源）。 */
    public static boolean writeMerged(Context context, String json) {
        return write(context, MERGED_FILE, json);
    }

    /** 源实验室产物写入（独立文件，不会被后台自动合并覆盖）。 */
    public static boolean writeLab(Context context, String json) {
        return writePublished(fileFor(context, LAB_URL), json);
    }

    private static synchronized String readPublished(File file) {
        try {
            return new String(new AtomicFile(file).readFully(), UTF_8);
        } catch (IOException error) {
            return null;
        }
    }

    public static boolean hasPublishedLab(Context context) {
        return containsSites(read(context, LAB_URL));
    }

    static boolean containsSites(String json) {
        if (json == null) return false;
        try {
            JsonArray sites = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("sites");
            if (sites == null) return false;
            for (JsonElement site : sites) {
                if (site.isJsonObject() && site.getAsJsonObject().has("key")) return true;
            }
        } catch (RuntimeException malformedConfig) {
            return false;
        }
        return false;
    }

    /** 先写临时文件再替换，避免写一半时被首页读到残缺配置。 */
    private static boolean write(Context context, String fileName, String json) {
        File dir = new File(context.getFilesDir(), DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            return false;
        }
        File target = new File(dir, fileName);
        File tmp = new File(dir, fileName + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(json.getBytes(UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            closeQuietly(out);
            tmp.delete();
            return false;
        }
        closeQuietly(out);
        // File.renameTo 在部分老设备上不会覆盖已存在的目标
        if (target.exists() && !target.delete()) {
            tmp.delete();
            return false;
        }
        return tmp.renameTo(target);
    }

    /** 只允许 files/finder/ 下的单个文件名，防止 ../ 越界读取。 */
    static File fileFor(Context context, String url) {
        if (!isLocal(url)) {
            return null;
        }
        String name = url.substring(SCHEME.length()).trim();
        if (name.isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            return null;
        }
        return new File(new File(context.getFilesDir(), DIR), name);
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }
}
