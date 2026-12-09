package com.github.tvbox.osc.finder;

import com.github.catvod.net.OkHttp;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * {@link ScanHttp} 的 OkHttp 实现。
 *
 * <p>复用 {@link OkHttp} 而不是自己建 client：它带着本工程的 TLS 1.2 兼容层
 * 与 DoH DNS，API 19 设备上直接建 OkHttpClient 会大面积握手失败
 * （{@code FinderHttp} 的类注释记着同一个教训）。
 *
 * <p>但保留三个隔离：
 * <ul>
 *   <li><b>独立超时</b>：{@link OkHttp#client(long)} 由全局 client newBuilder 而来，
 *       不动主流程的 20s 默认；</li>
 *   <li><b>独立 tag</b>：{@link #TAG}，取消时只杀自己的请求，不误伤首页/搜索；</li>
 *   <li><b>读取上限</b>：所有响应都按 maxBytes 截断，大文件不会把 TV 设备打爆。</li>
 * </ul>
 *
 * <p>安全：这里<b>不改</b>全局 SSL 策略。方案 5.7 曾考虑改回系统 CA，但上游
 * {@code OkGoHelper.setOkHttpSsl()} 的三个 TrustManager 方法全是空实现，
 * 大量自签证书源依赖它；改全局会打断现有功能。扫描器只用系统自带 client，
 * 不额外放宽，也不额外收紧。
 */
public final class OkScanHttp implements ScanHttp {

    private final java.util.Set<Call> active = new java.util.HashSet<>();
    private boolean cancelled;

    public static final String TAG = "tvbox-deep-scan";

    /** 与桌面 source_probe.py 的 UA 一致（Android 13 / SM-G991B / Chrome 119）。 */
    private static final String UA = "Mozilla/5.0 (Linux; Android 13; SM-G991B) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/119.0.0.0 Mobile Safari/537.36";

    private static final long MAX_TEXT_BYTES = 8L * 1024 * 1024;   // 配置 8MB
    private static final long MAX_RANGE_BYTES = 64L * 1024;         // 探测只读前 64KB

    public OkScanHttp() {
    }

    @Override
    public ScanReply get(String url, Map<String, String> headers, int timeoutSeconds) {
        return execute("GET", url, headers, MAX_TEXT_BYTES, timeoutSeconds);
    }

    @Override
    public ScanReply head(String url, Map<String, String> headers, int timeoutSeconds) {
        return execute("HEAD", url, headers, 0L, timeoutSeconds);
    }

    @Override
    public ScanReply range(String url, String rangeValue, Map<String, String> headers,
                           int timeoutSeconds) {
        Map<String, String> all = new LinkedHashMap<String, String>();
        if (headers != null) {
            all.putAll(headers);
        }
        all.put("Range", rangeValue);
        return execute("GET", url, all, MAX_RANGE_BYTES, timeoutSeconds);
    }

    @Override
    public ScanReply download(String url, long maxBytes, int timeoutSeconds) {
        return execute("GET", url, null,
                maxBytes <= 0 ? MAX_TEXT_BYTES : maxBytes, timeoutSeconds);
    }

    @Override
    public synchronized void cancelAll() {
        cancelled = true;
        for (Call call : active) {
            call.cancel();
        }
    }

    private ScanReply execute(String method, String url, Map<String, String> headers,
                              long maxBytes, int timeoutSeconds) {
        if (url == null || !url.startsWith("http")) {
            return ScanReply.fail(0, "URL 非法: " + url, 0);
        }
        long start = System.currentTimeMillis();
        Response response = null;
        Call call = null;
        try {
            int seconds = timeoutSeconds <= 0 ? 10 : timeoutSeconds;
            OkHttpClient client = OkHttp.client(TimeUnit.SECONDS.toMillis(seconds));
            Request.Builder builder = new Request.Builder()
                    .url(url)
                    .tag(TAG)
                    .header("User-Agent", UA)
                    .header("Accept", "*/*")
                    .header("Accept-Language", "zh-CN");
            if (headers != null && !headers.isEmpty()) {
                // header() 而非 headers()：后者会覆盖掉上面设的 UA
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        builder.header(e.getKey(), e.getValue());
                    }
                }
            }
            if ("HEAD".equals(method)) {
                builder.head();
            } else {
                builder.get();
            }
            synchronized (this) {
                if (cancelled) {
                    return ScanReply.fail(0, "已取消", 0);
                }
                call = client.newCall(builder.build());
                active.add(call);
            }
            response = call.execute();
            long elapsed = System.currentTimeMillis() - start;
            Map<String, String> respHeaders = new LinkedHashMap<String, String>();
            Headers hs = response.headers();
            for (int i = 0; i < hs.size(); i++) {
                respHeaders.put(hs.name(i), hs.value(i));
            }
            respHeaders.put("X-Scan-Final-Url", response.request().url().toString());
            if (response.code() == 304) {
                return ScanReply.ok(304, "", null, elapsed, respHeaders);
            }
            if (!response.isSuccessful()) {
                return ScanReply.fail(response.code(), "HTTP " + response.code(), elapsed);
            }
            byte[] bytes = readBody(response.body(), maxBytes);
            String text = "HEAD".equals(method) ? "" : TextDecoder.decode(bytes);
            return ScanReply.ok(response.code(), text, bytes, elapsed, respHeaders);
        } catch (Throwable th) {
            String msg = th.getMessage();
            return ScanReply.fail(0, msg == null ? th.getClass().getSimpleName() : msg,
                    System.currentTimeMillis() - start);
        } finally {
            synchronized (this) {
                active.remove(call);
            }
            if (response != null) {
                try {
                    response.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 只读前 maxBytes，不把整个响应体读进内存。 */
    private static byte[] readBody(ResponseBody body, long maxBytes) throws Exception {
        if (body == null || maxBytes <= 0) {
            return new byte[0];
        }
        InputStream in = body.byteStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while (total < maxBytes && (n = in.read(buf, 0,
                    (int) Math.min(buf.length, maxBytes - total))) != -1) {
                out.write(buf, 0, n);
                total += n;
            }
            return out.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
