package com.github.tvbox.osc.finder;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.NormalizedUri;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 播放前对选中线路做一次轻量探测（设计文档 08 · WP3 / 审阅意见 3）。
 *
 * <p>★ P0 是**可验证的最小实现**，不是规格 §3.2 的完整测速：
 * 单连接小样本（默认 4MiB）+ 一次采样，未启用 4 并发与 3 次抖动采样，
 * 所以 {@code concurrencyGain} 固定 1.0、{@code jitter} 为 0——**不编造数据**。
 * 等弹窗/TTL 链路在真机验证通过、且 <3s 预算确认后，再按 §3.2 接 50MiB×4×3。
 *
 * <p>总预算 3s（Future.get 限时）；无外网时由 {@link Reachability} 短路，
 * 记 {@code NO_NET} 而不是 TIMEOUT，避免把「没发请求」算成失败。
 */
public final class SourceProbe {

    public static final long BUDGET_MS = 3000L;
    private static final Pattern BANDWIDTH = Pattern.compile("BANDWIDTH=(\\d+)");

    /** 限时等待 + 结果回主线程；等待发生在本线程，不在调用线程，故不会 ANR。 */
    private static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "source-probe-gate");
                    t.setDaemon(true);
                    return t;
                }
            });

    /** 真正发网络请求的线程池；与 WORKER 分离，才能对单次探测做 Future.get 限时。 */
    private static final ExecutorService EXECUTOR =
            Executors.newCachedThreadPool(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "source-probe-io");
                    t.setDaemon(true);
                    return t;
                }
            });

    public interface Callback {
        void onDone(ProbeResult result);
    }

    private SourceProbe() {
    }

    public static void probe(final Context context, final String sourceKey,
                             final String url, final Map<String, String> headers,
                             final ProbeCounters counters, final Callback callback) {
        counters.begin();
        final Handler main = new Handler(Looper.getMainLooper());
        // ★ 全程后台 + 硬预算：主线程只排队，等待放在 WORKER 后台线程。
        //   早先版本在调用线程 future.get(3s) 会卡住界面（已修）；
        //   随后改为纯异步却又把限时整个丢掉，真机量出 3361ms（三个请求
        //   connect/read 超时叠加）。现在用独立 IO 线程池 + 后台线程 Future.get
        //   把总耗时钉死在 BUDGET_MS，超时按 TIMEOUT 记账，不丢计数守恒。
        WORKER.execute(new Runnable() {
            @Override
            public void run() {
                Future<ProbeResult> future = EXECUTOR.submit(new Callable<ProbeResult>() {
                    @Override
                    public ProbeResult call() {
                        return doProbe(context, sourceKey, url, headers);
                    }
                });
                ProbeResult r;
                try {
                    r = future.get(BUDGET_MS, TimeUnit.MILLISECONDS);
                } catch (Throwable timeout) {
                    future.cancel(true);
                    r = new ProbeResult();
                    r.reason = "TIMEOUT";
                    r.level = "UNKNOWN";
                    r.evidence = "NONE";
                    r.url = url == null ? "" : url;
                    r.sourceId = sourceKey == null ? "" : sourceKey;
                    r.durationMs = BUDGET_MS;
                    LOG.i("线路探测: 超过 " + BUDGET_MS + "ms 预算，按 TIMEOUT 记账");
                }
                counters.record(r.reason);
                if (!counters.invariant()) {
                    LOG.w("探测计数不守恒: " + counters.brief());
                }
                final ProbeResult out = r;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback != null) {
                            callback.onDone(out);
                        }
                    }
                });
            }
        });
    }

    private static ProbeResult doProbe(Context context, String sourceKey, String url,
                                       Map<String, String> headers) {
        long start = System.nanoTime() / 1_000_000L;
        ProbeResult r = new ProbeResult();
        r.sourceId = sourceKey == null ? "" : sourceKey;
        r.url = url == null ? "" : url;
        r.reason = "OK";

        // 前置判网：无连接/外网不可达时一个请求都不发
        if (!Reachability.check(context).online()) {
            r.reason = "NO_NET";
            r.level = "UNKNOWN";
            r.evidence = "NONE";
            r.durationMs = System.nanoTime() / 1_000_000L - start;
            return r;
        }

        Map<String, String> h = headers == null
                ? new LinkedHashMap<String, String>() : new LinkedHashMap<String, String>(headers);
        OkScanHttp http = new OkScanHttp();

        // ① Range 支持判定：206 支持；200 不支持，立即停止后续大流量读取
        ScanReply probe = http.range(url, "bytes=0-1023", h, 1);
        r.httpCode = probe.status;
        r.rangeSupported = probe.ok && probe.status == 206;
        r.contentLength = parseContentLength(probe.header("Content-Range"),
                probe.header("Content-Length"));
        r.cacheStatus = probe.header("X-Cache") + "/" + probe.header("Age");
        r.ttfbMs = probe.latencyMs;
        if (!probe.ok) {
            r.reason = "TIMEOUT";
            r.level = "UNKNOWN";
            r.evidence = "NONE";
            r.durationMs = System.nanoTime() / 1_000_000L - start;
            return r;
        }

        if (r.rangeSupported) {
            // ② 单连接小样本测速。ScanHttp.download() 没有 headers 参数，
            //    P0 改用 get()（内部上限 8MB，够覆盖 4MiB 默认样本且能带 UA/Referer）。
            //    ProbePolicy.sampleBytes() 的配置在 P1 接回 download 重载后生效。
            ScanReply dl = http.get(url, h, 1);
            long bytes = dl.ok ? dl.bytes.length : 0;
            long ms = Math.max(1L, dl.latencyMs);
            r.throughputBps = bytes * 1000L / ms;
            if (dl.ok) {
                r.ttfbMs = Math.min(r.ttfbMs >= 0 ? r.ttfbMs : ms, ms);
            }
        } else {
            // 不支持 Range：只读上面那 1KB，不下载整文件
            r.throughputBps = 0L;
        }
        // P0 不做多连接并发，明确写 1.0 而不是造一个假增益
        r.multiThroughputBps = r.throughputBps;
        r.concurrencyGain = 1.0;

        // ③ 码率需求：m3u8 取 BANDWIDTH，其余按 8Mbps 保守值
        r.bitrateBps = probeBitrate(http, url, h);
        r.throughputMargin = r.bitrateBps > 0
                ? (double) Math.max(r.throughputBps, r.multiThroughputBps) / r.bitrateBps : 0;
        r.jitter = 0;

        // ★ S0：P0 探测对象是 m3u8 列表（配置），不是视频分片，
        //   证据强度恒为 WEAK —— 分数只能作链路参考，不得据此断言「会卡顿」。
        //   等 S1 真正对媒体分片测速后才允许置 STRONG。
        r.evidence = "WEAK";
        r.score = TransportScorer.score(r.throughputMargin, r.ttfbMs, r.jitter, r.httpCode);
        r.level = TransportScorer.level(r.score).name();
        r.probedAtElapsed = System.nanoTime() / 1_000_000L;
        r.durationMs = r.probedAtElapsed - start;
        // ★ 真机纠正：外层 3s 预算超时会 future.cancel(true) 中断本线程，
        //   但 OkHttp 的 socket read 未必响应中断，doProbe 可能仍跑完。
        //   此时它的结果已被丢弃，再打一条「DEAD/OK」日志会与 TIMEOUT 自相矛盾。
        if (!Thread.currentThread().isInterrupted()) {
            LOG.i("线路探测: " + NormalizedUri.cacheKey(url) + " → " + r.level
                    + " (" + r.score + ") " + r.reason + " " + r.durationMs + "ms");
        }
        return r;
    }

    private static long probeBitrate(OkScanHttp http, String url, Map<String, String> h) {
        if (url != null && url.contains(".m3u8")) {
            ScanReply playlist = http.get(url, h, 1);
            if (playlist.ok) {
                Matcher m = BANDWIDTH.matcher(playlist.text);
                if (m.find()) {
                    try {
                        long bps = Long.parseLong(m.group(1));
                        // ★ 真机纠正：部分 m3u8 会写 BANDWIDTH=128 之类非视频码率值，
                        //   直接采信会得到 16 B/s 的荒谬「所需速度」，还会让 margin 虚高、
                        //   分数被误判成 FLUID。只接受 100kbps~100Mbps 的视频码率区间，
                        //   越界一律回退到保守默认值（与展示层 displayBitrate 同口径）。
                        if (bps >= 100_000L && bps <= 100_000_000L) {
                            return bps / 8L;   // bps → B/s
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return 8L * 1024 * 1024 / 8;   // 8Mbps → 1MB/s
    }

    private static long parseContentLength(String contentRange, String contentLength) {
        if (contentRange != null && contentRange.contains("/")) {
            String total = contentRange.substring(contentRange.lastIndexOf('/') + 1).trim();
            try {
                return Long.parseLong(total);
            } catch (Throwable ignored) {
            }
        }
        try {
            return Long.parseLong(contentLength.trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }
}
