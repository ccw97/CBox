package com.github.tvbox.osc.finder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 资源可用度取数（FR-10，第一版 Must）。
 *
 * <p>{@link QualityScorer} 只负责算分，本类负责把分算出来所需的六个数字取齐：
 * <pre>
 *   关键词搜索 → 取第一条 → 详情 → $$$/#/$ 拆线路剧集
 *   → 集数最多的前 2 条线路 × 首/中/尾 3 集（最多 6 集）
 *   → 每集解析直链（扩展名直判 / 6 条正则提播放器地址）
 *   → Range: bytes=0-4095 探测，三态 ok / 403 / dead
 *   → QualityScorer.score(sampled, resolved, playable, blocked, lines, episodes)
 * </pre>
 * 对齐桌面 {@code source_probe.py:1411-1645} 与 {@code tools/smoke_test.py:47-184}。
 *
 * <p><b>只走 type 0/1 的 HTTP 接口站</b>：不经过 {@code Spider} 引擎，
 * 因此 java/python flavor 通用，也不会触发远程 jar 执行。
 * type 3 站点在真机上「能不能播」由播放器直接验证，不需要这里打分；
 * 遇不支持引擎时返回 null，界面显示「未评估」，而不是误导性的 0 分（FR-14）。
 */
public final class QualitySampler {

    /** 与桌面 smoke_test 一致，用一部常见剧名做搜索探针。 */
    public static final String KEYWORD = "庆余年";

    private static final int SEARCH_TIMEOUT = 10;
    private static final int DETAIL_TIMEOUT = 15;
    private static final int PLAY_TIMEOUT = 12;
    private static final int SAMPLES_PER_LINE = 3;
    private static final int MAX_LINES = 2;
    private static final String PROBE_RANGE = "bytes=0-4095";

    private final ScanHttp http;

    public QualitySampler(ScanHttp http) {
        this.http = http;
    }

    /**
     * 评估一个点播配置。取不到可评分样本时返回 null。
     *
     * @param root 已通过校验的配置根对象
     */
    public QualityScorer.QualityReport assess(JsonObject root) {
        if (root == null || http == null) {
            return null;
        }
        JsonArray sites = VodValidator.array(root, "sites");
        if (sites == null || sites.size() == 0) {
            return null;
        }
        String api = "";
        int type = -1;
        for (JsonElement el : sites) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject site = el.getAsJsonObject();
            int t = intOf(site, "type");
            // 只认 0(xml) / 1(json)；type 4 需要 filter 参数，接口形态不同
            if (t != 0 && t != 1) {
                continue;
            }
            String a = VodValidator.string(site, "api");
            if (a != null && a.startsWith("http")) {
                api = a;
                type = t;
                break;
            }
        }
        if (api.length() == 0) {
            return null;
        }

        // ---------- 搜索 ----------
        String searchUrl = SearchHits.searchUrl(api, type, KEYWORD);
        ScanReply searchReply = http.get(searchUrl, null, SEARCH_TIMEOUT);
        if (!searchReply.ok) {
            return null;
        }
        List<SearchHits.Hit> hits = type == 0
                ? SearchHits.parseXml(searchReply.text)
                : SearchHits.parseJson(searchReply.text);
        if (hits.isEmpty()) {
            return null;
        }

        // ---------- 详情 ----------
        String detailUrl = SearchHits.detailUrl(api, type, hits.get(0).id);
        ScanReply detailReply = http.get(detailUrl, null, DETAIL_TIMEOUT);
        if (!detailReply.ok) {
            return null;
        }
        String playFrom = SearchHits.jsonField(detailReply.text, "vod_play_from");
        String playUrl = SearchHits.jsonField(detailReply.text, "vod_play_url");
        List<EpisodeParser.Line> lines = EpisodeParser.parse(playFrom, playUrl);
        if (lines.isEmpty()) {
            return null;
        }
        int totalEpisodes = EpisodeParser.totalEpisodes(lines);

        // ---------- 抽样 ----------
        List<EpisodeParser.Line> top = EpisodeParser.topLines(lines, MAX_LINES);
        List<EpisodeParser.Episode> picks = new ArrayList<EpisodeParser.Episode>();
        for (EpisodeParser.Line line : top) {
            picks.addAll(EpisodeParser.pickSamples(line.episodes, SAMPLES_PER_LINE));
        }
        if (picks.isEmpty()) {
            return null;
        }

        int resolved = 0;
        int playable = 0;
        int blocked = 0;
        for (EpisodeParser.Episode ep : picks) {
            PlayUrlResolver.Resolved play;
            if (PlayUrlResolver.isDirect(ep.url)) {
                play = PlayUrlResolver.direct(ep.url);
            } else {
                ScanReply page = http.get(ep.url, referer(ep.url), PLAY_TIMEOUT);
                play = PlayUrlResolver.fromHtml(page.ok ? page.text : "", ep.url);
            }
            if (PlayUrlResolver.PAGE.equals(play.kind) || "page".equals(play.via)) {
                continue;   // 需要 WebView 嗅探，TVBox 原生能力覆盖，不在本工具计分
            }
            resolved++;
            ScanReply probe = http.range(play.url, PROBE_RANGE, referer(play.url), PLAY_TIMEOUT);
            if (probe.ok && (probe.bytes.length > 0 || probe.text.length() > 0)) {
                playable++;
            } else if (probe.is403()) {
                blocked++;
            }
        }
        return QualityScorer.score(picks.size(), resolved, playable, blocked,
                top.size(), totalEpisodes);
    }

    /** Referer 用播放页 / 直链的 origin，桌面 {@code _origin()}。 */
    static Map<String, String> referer(String url) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        if (url == null) {
            return h;
        }
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) {
            return h;
        }
        int pathStart = url.indexOf('/', schemeEnd + 3);
        String origin = pathStart < 0 ? url : url.substring(0, pathStart);
        h.put("Referer", origin + "/");
        return h;
    }

    private static int intOf(JsonObject obj, String key) {
        JsonElement e = obj == null ? null : obj.get(key);
        if (e == null || !e.isJsonPrimitive()) {
            return -1;
        }
        try {
            return e.getAsInt();
        } catch (Throwable th) {
            return -1;
        }
    }
}
