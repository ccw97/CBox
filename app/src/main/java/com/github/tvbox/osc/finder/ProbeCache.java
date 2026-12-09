package com.github.tvbox.osc.finder;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 播放前探测结果缓存：源 + 线路，TTL 10 分钟（审阅意见 3 指定值）。
 *
 * <p>★ 用 {@link System#nanoTime()} 做单调时钟：NTP 校时不会让挂钟倒退量出负 TTL，
 * 同时保持纯 JDK 可单测（不需要 android.os.SystemClock）。
 * 内存 LRU，进程重启即失效——探测结论强时效，落盘反而会读到过期数据。
 *
 * <p>★ 真机纠正：缓存必须是**进程级单例**，不能是 PlayFragment 的实例成员。
 * 用户从播放页返回首页再进同一部片时 Fragment 会重建，实例级缓存随之丢失，
 * 同一条「源+线路」在 10 分钟内被重复探测（真机日志出现两次 DEFER / 线路探测）。
 * 保留 public 构造函数供单测注入短 TTL；业务侧一律用 {@link #INSTANCE}。
 */
public final class ProbeCache {

    /** 进程级共享实例：TTL 跨页面、跨 Fragment 重建仍然有效。 */
    public static final ProbeCache INSTANCE = new ProbeCache();

    public static final long DEFAULT_TTL_MS = 10L * 60L * 1000L;
    private static final int MAX_ENTRIES = 64;

    private final long ttlMs;
    private final LinkedHashMap<String, Entry> entries =
            new LinkedHashMap<String, Entry>(16, 0.75f, true);
    private final Set<String> inFlight = new HashSet<String>();

    public ProbeCache() {
        this(DEFAULT_TTL_MS);
    }

    public ProbeCache(long ttlMs) {
        this.ttlMs = ttlMs > 0 ? ttlMs : DEFAULT_TTL_MS;
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /** 缓存键：sourceKey + 规范化 URL + header 指纹。 */
    public static String key(String sourceKey, String url, Map<String, String> headers) {
        return (sourceKey == null ? "" : sourceKey) + "|"
                + com.github.tvbox.osc.util.NormalizedUri.keyWithHeaders(url, headers);
    }

    public synchronized ProbeResult get(String key) {
        Entry e = entries.get(key);
        if (e == null) {
            return null;
        }
        if (now() - e.at >= ttlMs) {
            entries.remove(key);
            return null;
        }
        return e.result;
    }

    public synchronized void put(String key, ProbeResult result) {
        if (key == null || result == null) {
            return;
        }
        result.probedAtElapsed = now();
        entries.put(key, new Entry(result, now()));
        while (entries.size() > MAX_ENTRIES) {
            String oldest = entries.keySet().iterator().next();
            entries.remove(oldest);
        }
    }

    /** 同一 key 并发只探一次；探测结束/超时必须 clearInFlight。 */
    public synchronized boolean markInFlight(String key) {
        return inFlight.add(key);
    }

    public synchronized void clearInFlight(String key) {
        inFlight.remove(key);
    }

    public synchronized boolean isInFlight(String key) {
        return inFlight.contains(key);
    }

    public synchronized void invalidateSource(String sourceKey) {
        if (sourceKey == null) {
            return;
        }
        java.util.Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getKey().startsWith(sourceKey + "|")) {
                it.remove();
            }
        }
    }

    public synchronized int size() {
        return entries.size();
    }

    private static final class Entry {
        final ProbeResult result;
        final long at;

        Entry(ProbeResult result, long at) {
            this.result = result;
            this.at = at;
        }
    }
}
