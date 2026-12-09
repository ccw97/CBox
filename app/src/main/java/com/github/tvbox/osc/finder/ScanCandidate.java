package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 扫描候选（纯 JDK）。
 *
 * <p>{@code DeepScanManager} 把既有 {@code Finding} / 种子 / README 发现结果统一转成它，
 * {@link ScanPipeline} 因此不依赖 Android 类型，也不碰 {@code AutoSourceManager} 的私有缓存。
 */
public final class ScanCandidate {

    public final String name;
    public final String url;
    public final String origin;
    private final Set<String> origins = new LinkedHashSet<>();
    /** true = 走直播链路（LIVE_M3U / LIVE_TXT / LIVE_JSON），false = 点播配置。 */
    public final boolean live;

    public ScanCandidate(String name, String url, String origin, boolean live) {
        this.name = name == null ? "" : name;
        String input = url == null ? "" : url.trim();
        okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(input);
        this.url = parsed == null ? input : parsed.newBuilder().fragment(null).build().toString();
        this.origin = origin == null ? "" : origin;
        if (!this.origin.isEmpty()) {
            okhttp3.HttpUrl originUrl = okhttp3.HttpUrl.parse(this.origin);
            origins.add(originUrl == null ? this.origin : originUrl.newBuilder()
                    .username("").password("").query(null).fragment(null).build().toString());
        }
        this.live = live;
    }

    public List<String> origins() {
        return new ArrayList<>(origins);
    }

    public boolean valid() {
        return url.startsWith("http://") || url.startsWith("https://")
                || url.startsWith("assets://");
    }

    /** 按 URL 去重，保持先到先得（种子先于 README 发现结果）。 */
    public static List<ScanCandidate> dedup(List<ScanCandidate> input) {
        List<ScanCandidate> out = new ArrayList<ScanCandidate>();
        if (input == null) {
            return out;
        }
        Map<String, ScanCandidate> seen = new LinkedHashMap<>();
        for (ScanCandidate c : input) {
            if (c == null || !c.valid()) {
                continue;
            }
            ScanCandidate existing = seen.get(c.url);
            if (existing == null) {
                existing = new ScanCandidate(c.name, c.url, c.origin, c.live);
                seen.put(c.url, existing);
                out.add(existing);
            }
            existing.origins.addAll(c.origins);
        }
        return out;
    }

    public static List<ScanCandidate> only(List<ScanCandidate> input, boolean live) {
        List<ScanCandidate> out = new ArrayList<ScanCandidate>();
        if (input == null) {
            return out;
        }
        for (ScanCandidate c : input) {
            if (c != null && c.live == live) {
                out.add(c);
            }
        }
        return out;
    }
}
