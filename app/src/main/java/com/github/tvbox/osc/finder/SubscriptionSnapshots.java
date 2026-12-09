package com.github.tvbox.osc.finder;

import android.content.Context;
import android.util.AtomicFile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/** 本机订阅快照及多仓续扫进度，独立于已应用配置。 */
final class SubscriptionSnapshots implements VodValidator.Snapshots {
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final long STORAGE_LIMIT = 48L * 1024 * 1024;
    private final File directory;

    SubscriptionSnapshots(Context context) {
        directory = new File(context.getFilesDir(), "finder/subscription_snapshots");
    }

    @Override
    public ScanReply get(ScanHttp http, String url, int seconds) {
        JsonObject cached = read("http", url);
        Map<String, String> headers = new LinkedHashMap<>();
        if (cached != null) {
            putIfPresent(headers, "If-None-Match", value(cached, "etag"));
            putIfPresent(headers, "If-Modified-Since", value(cached, "modified"));
        }
        ScanReply reply = http.get(url, headers, seconds);
        if (reply.status == 304) {
            ScanReply reused = reuseNotModified(reply, cached);
            return reused == null ? http.get(url, null, seconds) : reused;
        }
        if (reply.ok && acceptsSnapshot(reply.text)
                && (!reply.header("ETag").isEmpty() || !reply.header("Last-Modified").isEmpty())
                && !reply.header("Cache-Control").toLowerCase(java.util.Locale.ROOT).contains("no-store")) {
            JsonObject record = new JsonObject();
            record.addProperty("body", reply.text);
            record.addProperty("etag", reply.header("ETag"));
            record.addProperty("modified", reply.header("Last-Modified"));
            record.addProperty("finalUrl", reply.header("X-Scan-Final-Url"));
            write("http", url, record);
        } else if (reply.ok) {
            remove("http", url);
        }
        return reply;
    }

    static ScanReply reuseNotModified(ScanReply reply, JsonObject cached) {
        if (cached == null) return null;
        String body = value(cached, "body");
        if (!acceptsSnapshot(body)) return null;
        Map<String, String> metadata = new LinkedHashMap<>();
        String finalUrl = value(cached, "finalUrl");
        putIfPresent(metadata, "X-Scan-Final-Url",
                finalUrl.isEmpty() ? reply.header("X-Scan-Final-Url") : finalUrl);
        putIfPresent(metadata, "Last-Modified", value(cached, "modified"));
        return ScanReply.ok(304, body, null, reply.latencyMs, metadata);
    }

    static boolean acceptsSnapshot(String body) {
        try {
            JsonElement parsed = JsonParser.parseString(ConfigSniffer.stripFence(body.trim()));
            if (!parsed.isJsonObject()) return false;
            JsonObject root = parsed.getAsJsonObject();
            return nonempty(root, "sites") || nonempty(root, "urls");
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean nonempty(JsonObject root, String key) {
        JsonElement element = root.get(key);
        return element != null && element.isJsonArray() && element.getAsJsonArray().size() > 0;
    }

    @Override
    public synchronized JsonObject read(String kind, String key) {
        File file = file(kind, key);
        if (file.length() > MAX_BYTES) return null;
        try {
            return JsonParser.parseString(new String(new AtomicFile(file).readFully(), UTF_8)).getAsJsonObject();
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    @Override
    public synchronized void write(String kind, String key, JsonObject object) {
        byte[] bytes = object.toString().getBytes(UTF_8);
        if (bytes.length > MAX_BYTES || (!directory.isDirectory() && !directory.mkdirs())) return;
        AtomicFile target = new AtomicFile(file(kind, key));
        FileOutputStream stream = null;
        try {
            stream = target.startWrite();
            stream.write(bytes);
            target.finishWrite(stream);
            trim();
        } catch (IOException error) {
            if (stream != null) target.failWrite(stream);
        }
    }

    @Override
    public synchronized void remove(String kind, String key) {
        new AtomicFile(file(kind, key)).delete();
    }

    private void trim() {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null) return;
        long bytes = 0;
        for (File file : files) bytes += file.length();
        if (bytes <= STORAGE_LIMIT) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File file : files) {
            if (bytes <= STORAGE_LIMIT) break;
            long length = file.length();
            if (file.delete()) bytes -= length;
        }
    }

    private File file(String kind, String key) {
        return new File(directory, kind + "-" + digest(key) + ".json");
    }

    static String digest(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(UTF_8));
            StringBuilder name = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                name.append(Character.forDigit((value >>> 4) & 15, 16));
                name.append(Character.forDigit(value & 15, 16));
            }
            return name.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void putIfPresent(Map<String, String> headers, String key, String value) {
        if (!value.isEmpty()) headers.put(key, value);
    }

    private static String value(JsonObject root, String key) {
        JsonElement element = root.get(key);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : "";
    }
}
