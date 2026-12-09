package com.github.tvbox.osc.finder;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 扫描器统一的网络响应模型（纯 JDK）。
 *
 * <p>把 okhttp3 的类型挡在 {@code OkScanHttp} 内部：判据层只认这个 POJO，
 * 于是所有校验 / 评分逻辑都能注入假响应做单测——这是"环境后补"期间
 * 唯一能真正验证网络分支正确性的办法。
 */
public final class ScanReply {

    public final boolean ok;
    public final int status;
    public final String text;
    public final byte[] bytes;
    public final long latencyMs;
    public final String message;
    public final Map<String, String> headers;

    ScanReply(boolean ok, int status, String text, byte[] bytes,
              long latencyMs, String message, Map<String, String> headers) {
        this.ok = ok;
        this.status = status;
        this.text = text == null ? "" : text;
        this.bytes = bytes == null ? new byte[0] : bytes;
        this.latencyMs = latencyMs;
        this.message = message == null ? "" : message;
        this.headers = headers == null
                ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, String>(headers));
    }

    public static ScanReply ok(int status, String text, byte[] bytes,
                               long latencyMs, Map<String, String> headers) {
        return new ScanReply(true, status, text, bytes, latencyMs, "", headers);
    }

    public static ScanReply fail(int status, String message, long latencyMs) {
        return new ScanReply(false, status, "", new byte[0], latencyMs, message, null);
    }

    /** 头名大小写不敏感。 */
    public String header(String name) {
        if (name == null) {
            return "";
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (name.equalsIgnoreCase(e.getKey())) {
                return e.getValue() == null ? "" : e.getValue();
            }
        }
        return "";
    }

    /** 是否是可播放列表（桌面 {@code body.startswith(b"#EXTM3U")}）。 */
    public boolean isPlaylist() {
        if (bytes.length >= 7) {
            return new String(bytes, 0, Math.min(7, bytes.length)).startsWith("#EXTM3U");
        }
        return text.trim().startsWith("#EXTM3U");
    }

    public boolean is403() {
        return status == 403;
    }
}
