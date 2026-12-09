package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 苹果CMS 播放列表解析（FR-10 取数），对齐桌面 {@code source_probe.py:830-922 _split_play()}
 * 与 {@code :1477-1490 _pick_samples()}。
 *
 * <p>字段结构固定为三段，顺序不能乱：
 * <pre>
 *   vod_play_from = "线路A$$$线路B"
 *   vod_play_url  = "第1集$url1#第2集$url2$$$第1集$url3#..."
 *                   └ 按 $$$ 分线路 ─┘
 *                        每线路按 # 分集，每集按 $ 分「集名 / 地址」
 * </pre>
 *
 * <p>抽样口径：取<b>集数最多的前 2 条线路</b>，每条均匀取「首 / 中 / 尾」3 集，
 * 最多 6 集。样本不足 3 条时由 {@link QualityScorer} 打 0.92 折扣。
 */
public final class EpisodeParser {

    private EpisodeParser() {
    }

    public static final class Episode {
        public final String name;
        public final String url;

        public Episode(String name, String url) {
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
        }
    }

    public static final class Line {
        public final String name;
        public final List<Episode> episodes;

        Line(String name, List<Episode> episodes) {
            this.name = name == null ? "" : name;
            this.episodes = episodes;
        }
    }

    public static List<Line> parse(String playFrom, String playUrl) {
        List<Line> out = new ArrayList<Line>();
        if (playUrl == null || playUrl.trim().length() == 0) {
            return out;
        }
        String[] froms = (playFrom == null ? "" : playFrom).split("\\$\\$\\$", -1);
        String[] blocks = playUrl.split("\\$\\$\\$", -1);
        for (int i = 0; i < blocks.length; i++) {
            String block = blocks[i].trim();
            if (block.length() == 0) {
                continue;
            }
            String name = i < froms.length ? froms[i].trim() : ("线路" + (i + 1));
            if (name.length() == 0) {
                name = "线路" + (i + 1);
            }
            List<Episode> episodes = new ArrayList<Episode>();
            for (String part : block.split("#", -1)) {
                String p = part.trim();
                if (p.length() == 0) {
                    continue;
                }
                int dollar = p.indexOf('$');
                String epName;
                String epUrl;
                if (dollar >= 0) {
                    epName = p.substring(0, dollar).trim();
                    epUrl = p.substring(dollar + 1).trim();
                } else {
                    epName = "第" + (episodes.size() + 1) + "集";
                    epUrl = p;
                }
                if (epUrl.length() > 0) {
                    episodes.add(new Episode(epName, epUrl));
                }
            }
            if (!episodes.isEmpty()) {
                out.add(new Line(name, episodes));
            }
        }
        return out;
    }

    /** 按集数降序取前 {@code maxLines} 条线路（桌面 {@code assess_quality(max_lines=2)}）。 */
    public static List<Line> topLines(List<Line> lines, int maxLines) {
        List<Line> copy = lines == null
                ? new ArrayList<Line>() : new ArrayList<Line>(lines);
        Collections.sort(copy, new Comparator<Line>() {
            @Override
            public int compare(Line a, Line b) {
                return b.episodes.size() - a.episodes.size();
            }
        });
        int n = Math.min(Math.max(maxLines, 0), copy.size());
        return new ArrayList<Line>(copy.subList(0, n));
    }

    /** 均匀抽样的下标集合：{@code 0, n/2, n-1}，不足 k 个时从 1 起顺序补齐。 */
    public static int[] pickIndices(int n, int k) {
        if (n <= 0 || k <= 0) {
            return new int[0];
        }
        Set<Integer> picked = new LinkedHashSet<Integer>();
        picked.add(0);
        picked.add(n / 2);
        picked.add(n - 1);
        for (int i = 1; picked.size() < Math.min(k, n) && i < n; i++) {
            picked.add(i);
        }
        int[] out = new int[picked.size()];
        int at = 0;
        for (Integer v : picked) {
            out[at++] = v;
        }
        return out;
    }

    public static List<Episode> pickSamples(List<Episode> episodes, int k) {
        List<Episode> out = new ArrayList<Episode>();
        if (episodes == null || episodes.isEmpty()) {
            return out;
        }
        for (int idx : pickIndices(episodes.size(), k)) {
            out.add(episodes.get(idx));
        }
        return out;
    }

    public static int totalEpisodes(List<Line> lines) {
        int n = 0;
        if (lines == null) {
            return 0;
        }
        for (Line line : lines) {
            n += line.episodes.size();
        }
        return n;
    }
}
