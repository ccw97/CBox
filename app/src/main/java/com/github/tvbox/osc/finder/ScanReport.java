package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.List;

/**
 * 扫描报告（方案 FR-08）。
 *
 * <p>字段命名刻意贴近桌面 {@code dist/report.json}（{@code build_subscription.py:1124-1139}），
 * 但不强求逐字相同——决策 7 已冻结桌面版，Android 侧按真机口径保留 type=4 后站点数必然更多，
 * 「两份产物逐项相等」不再是验收标准。这里是<b>界面与回看用的本机报告</b>。
 *
 * <p>所有字段 public、类无方法副作用，Gson 可直接序列化；
 * 新增模型类必须补 proguard keep（§13.8 的 release 静默失效教训）。
 */
public final class ScanReport {

    public String generatedAt = "";
    public double elapsedSec = 0;
    public String optionsSummary = "";
    public String flavor = "";

    public int pendingChildren;
    public int reusedValidations;
    public int vodCandidates = 0;
    public int vodPassed = 0;
    public int liveCandidates = 0;
    public int livePassed = 0;

    public int fullSites = 0;
    public int liteSites = 0;
    public int liveGroups = 0;
    public int dupKeys = 0;
    /** FR-14：java flavor 剔除的 .py 站点数，必须为 0 或与原产物 py 站点数一致。 */
    public int skippedPySites = 0;

    public int assetAttempted = 0;
    public int assetOk = 0;
    public int assetFailed = 0;
    public int sitesDropped = 0;
    public long assetBytes = 0;

    /** fast + 有限量 + 全无 probe 时，截断退化为随机截取，必须提示（{@code :973-986}）。 */
    public String fastWarning = "";
    /** R-16 说明，写进报告便于排查产物路径问题。 */
    public String assetMode = "";

    public final List<VodRecord> vodRecords = new ArrayList<VodRecord>();
    public final List<LiveRecord> liveRecords = new ArrayList<LiveRecord>();
    public final List<String> failures = new ArrayList<String>();

    public static final class VodRecord {
        public final List<String> origins = new ArrayList<>();
        public final List<String> previousOrigins = new ArrayList<>();
        public final List<String> childEdges = new ArrayList<>();
        public String url = "";
        public String name = "";
        public String kind = "";
        public boolean ok = false;
        public long elapsedMs = -1;
        public int pendingChildren;
        public int siteCount = 0;
        public int ageDays = -1;
        public String updated = "";
        public String error = "";
        public boolean jarOk = false;
        public long jarSize = -1;
        /** FR-10：未评估为 -1，避免把"没测"显示成 0 分。 */
        public int qualityScore = -1;
        public String qualityGrade = "";
    }

    public static final class LiveRecord {
        public final List<String> origins = new ArrayList<>();
        public final List<String> previousOrigins = new ArrayList<>();
        public String url = "";
        public String name = "";
        public String kind = "";
        public boolean ok = false;
        public int channels = 0;
        public int httpChannels = 0;
        public int sampled = 0;
        public int alive = 0;
        public int blocked403 = 0;
        public double okRate = 0;
        public long avgMs = -1;
        public String error = "";
        public String epg = "";
    }

    /**
     * 是否产出了可用的本机配置。
     *
     * <p>★ 真机发现的边界：外网 DNS 全不可达时 118 个候选会在 L1 全灭，
     * 此时 config 里 sites 为空。若仍把这份空配置写成 lab_sources.json，
     * 用户点「应用此结果」会把首页换成空配置（旧结果也被覆盖）。
     * 所以「扫描执行完成」与「产物可应用」必须分开判断。
     */
    public boolean hasUsableConfig() {
        return fullSites > 0;
    }

    public String brief() {
        return "点播 " + vodPassed + "/" + vodCandidates
                + " · 直播 " + livePassed + "/" + liveCandidates
                + " · 站点 " + fullSites
                + " · 直播组 " + liveGroups
                + (reusedValidations > 0 ? " · 续用校验 " + reusedValidations : "")
                + (pendingChildren > 0 ? " · 待续扫 " + pendingChildren : "")
                + " · 耗时 " + elapsedSec + "s";
    }

    /** 失败原因最多留 40 条，对齐桌面 {@code report.md} 的 {@code fails[:40]}。 */
    public void addFailure(String url, String reason) {
        if (failures.size() < 40) {
            failures.add(url + "：" + reason);
        }
    }
}
