package com.github.tvbox.osc.finder;

/** 源实验室的初始订阅目录。README 条目仅用于发现其他订阅。 */
public final class SeedCatalog {

    // 肥猫.net 的 IDNA 地址，使用订阅方提供的 HTTP 根路径。
    public static final String FEIMAO = "http://xn--z7x900a.net/";

    public static final String[] VOD_SEEDS = {
            "https://raw.githubusercontent.com/qist/tvbox/master/dianshi.json",
            "https://raw.githubusercontent.com/qist/tvbox/master/jsm.json",
            "https://raw.githubusercontent.com/qist/tvbox/master/js.json",
            "https://raw.githubusercontent.com/qist/tvbox/master/0825.json",
            "https://raw.githubusercontent.com/qist/tvbox/master/367.json",
            "https://raw.githubusercontent.com/qist/tvbox/master/0821.json",
            "https://raw.githubusercontent.com/qist/tvbox/master/fty.json",
            "https://raw.githubusercontent.com/qist/tvbox/master/tools/dianshi.json",
            "https://raw.githubusercontent.com/qist/tvbox/master/cat/tjs/tv_config.json",
            FEIMAO,
            "https://raw.githubusercontent.com/Zhou-Li-Bin/Tvbox-QingNing/main/README.md"
    };

    /** 直播候选 5 条（{@code SEED_LIVE, :80-86}）。★ 决策 5：直播采集进第一版。 */
    public static final String[] LIVE_SEEDS = {
            "https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u",
            "https://raw.githubusercontent.com/kimwang1978/collect-txt/main/bbxx365.m3u",
            "https://raw.githubusercontent.com/Guovin/iptv-api/gd/output/result.m3u",
            "https://iptv-org.github.io/iptv/countries/cn.m3u",
            "https://raw.githubusercontent.com/YueChan/Live/refs/heads/main/IPTV.m3u"
    };

    /** 仅用于动态发现 README 的条目，不参与配置校验（对齐 {@code main():1013-1018}）。 */
    public static boolean isDiscoveryOnly(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase();
        return (lower.endsWith(".md") || lower.endsWith(".txt")) && lower.contains("readme");
    }

    private SeedCatalog() {
    }
}
