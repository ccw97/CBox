package com.github.tvbox.osc.finder;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 直播源校验与抽样测流（方案 3.5，决策 5：进第一版）。
 *
 * <p>对齐桌面 {@code build_subscription.py:396-488 validate_live()}：
 * <ol>
 *   <li>L1 可达：GET 25s</li>
 *   <li>L2 结构：m3u / txt / JSON 分组，解析出频道列表与协议分布</li>
 *   <li>L5 抽样：从 <b>HTTP 频道</b>里随机抽最多 10 条，每条
 *       {@code Range: bytes=0-2047}、12s 超时、只读前 512 字节；
 *       成功项才计入 avg/p50/min/max；403 单独记账不判死；
 *       <b>只有「全 dead 且无 403」才淘汰</b></li>
 * </ol>
 *
 * <p>L3 新鲜度与 L4 jar 可达是点播专属，直播不走。
 * {@code --fast} 跳过 L5，但会在报告里标注「排序退化为随机截取」。
 */
public final class LiveValidator {

    private static final int FETCH_TIMEOUT = 25;
    private static final int STREAM_TIMEOUT = 12;
    private static final String RANGE = "bytes=0-2047";

    private final ScanHttp http;
    private final ScanOptions options;

    public LiveValidator(ScanHttp http, ScanOptions options) {
        this.http = http;
        this.options = options == null ? ScanOptions.defaults() : options;
    }

    public static final class Validation {
        public final ScanReport.LiveRecord record;
        /** 通过校验时非空，可直接挂进产物的 {@code lives[]}。 */
        public final JsonObject group;

        Validation(ScanReport.LiveRecord record, JsonObject group) {
            this.record = record;
            this.group = group;
        }
    }

    public Validation validate(ScanCandidate candidate) {
        ScanReport.LiveRecord rec = new ScanReport.LiveRecord();
        rec.url = candidate.url;
        rec.name = candidate.name;
        rec.origins.addAll(candidate.origins());

        ScanReply reply = http.get(candidate.url, null, FETCH_TIMEOUT);
        if (!reply.ok) {
            rec.error = "L1 下载失败：" + reply.message;
            return new Validation(rec, null);
        }

        // ---------- L2 频道解析 ----------
        ConfigClassifier.Result cls = ConfigClassifier.classify(reply.text);
        rec.kind = cls.kind;
        if (!cls.kind.startsWith("LIVE_") || ConfigClassifier.LIVE_ONLY.equals(cls.kind)) {
            rec.error = "L2 非直播列表：" + cls.kind;
            return new Validation(rec, null);
        }
        LivePlaylistParser.ParseResult parsed = LivePlaylistParser.parse(reply.text);
        rec.channels = parsed.channels.size();
        rec.httpChannels = parsed.httpChannels;
        rec.epg = parsed.epg;
        if (parsed.channels.isEmpty()) {
            rec.error = "L2 没有解析出频道";
            return new Validation(rec, null);
        }

        // ---------- L5 抽样测流 ----------
        if (options.sampleChannels > 0) {
            List<LivePlaylistParser.LiveChannel> pool =
                    new ArrayList<LivePlaylistParser.LiveChannel>();
            for (LivePlaylistParser.LiveChannel c : parsed.channels) {
                if ("http".equals(c.protocol)) {
                    pool.add(c);
                }
            }
            if (pool.isEmpty()) {
                rec.sampled = 0;
                // 全是 rtp:// 组播时桌面只记 warning，不判死
            } else {
                Collections.shuffle(pool, new Random());
                int n = Math.min(pool.size(), options.sampleChannels);
                List<LiveProbeStats.ProbeItem> items =
                        new ArrayList<LiveProbeStats.ProbeItem>();
                for (int i = 0; i < n; i++) {
                    LivePlaylistParser.LiveChannel c = pool.get(i);
                    ScanReply r = http.range(c.url, RANGE, null, STREAM_TIMEOUT);
                    boolean alive = r.ok && (r.bytes.length > 0 || r.text.length() > 0);
                    items.add(new LiveProbeStats.ProbeItem(
                            c.name, alive, r.status, alive ? r.latencyMs : -1));
                }
                LiveProbeStats.Summary s = LiveProbeStats.summarize(items);
                rec.sampled = s.sampled;
                rec.alive = s.alive;
                rec.blocked403 = s.blocked403;
                rec.okRate = s.okRate;
                rec.avgMs = s.avgMs;
                if (!s.usable) {
                    rec.error = "L5 抽样全部不可达";
                    return new Validation(rec, null);
                }
            }
        } else {
            rec.sampled = 0;
        }

        rec.ok = true;
        return new Validation(rec, buildGroup(candidate, rec));
    }

    /** {@code name = kind|basename} 截 40 字符，与桌面 {@code merge_live():663-677} 一致。 */
    private static JsonObject buildGroup(ScanCandidate c, ScanReport.LiveRecord rec) {
        JsonObject g = new JsonObject();
        String base = c.url;
        int q = base.indexOf('?');
        if (q >= 0) {
            base = base.substring(0, q);
        }
        int slash = base.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < base.length()) {
            base = base.substring(slash + 1);
        }
        String name = (rec.kind + "|" + base);
        if (name.length() > 40) {
            name = name.substring(0, 40);
        }
        g.addProperty("name", name);
        g.addProperty("type", "0");
        g.addProperty("url", c.url);
        if (rec.epg != null && rec.epg.length() > 0) {
            g.addProperty("epg", rec.epg);
        }
        return g;
    }
}
