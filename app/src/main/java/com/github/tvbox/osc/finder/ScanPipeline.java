package com.github.tvbox.osc.finder;

import android.content.Context;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * 深度扫描主状态机（方案第 5 章，扩展既有 {@code finder/} 而非新建第二套系统）。
 *
 * <p>四阶段与桌面 CLI 一致（{@link ScanPhases}）：
 * 收集候选 → 点播校验 → 直播校验 → 聚合输出。
 * 产物落在 App 私有目录 {@code files/finder/}，主配置写
 * {@link LocalSourceStore#LAB_URL}（独立文件，避免被后台自动合并覆盖），
 * 由 {@code ApiConfig} 的 local:// 分支直接读取。
 *
 * <p>并发按 TV 设备下调：点播 8 / 直播 4（桌面是 16 / 6），
 * 判据、阈值、排序口径一律不变——「语义等价」不等于「参数照抄」。
 *
 * <p>取消：{@link #cancel()} 置标志 + 关掉在途请求；每个阶段边界与写盘前都检查，
 * 取消后不覆盖已有产物。
 */
public final class ScanPipeline {

    /** 进度回调；实现方负责切回主线程更新 UI。 */
    public interface Progress {
        void onProgress(int stage, double progress, String message);
    }

    public static final class Outcome {
        public boolean ok;
        public boolean cancelled;
        public String message = "";
        public ScanReport report;
        public JsonObject config;
    }

    private static final int VOD_WORKERS = 8;
    private static final int LIVE_WORKERS = 4;
    /** FR-10 只对排名靠前的源做取数，避免一次扫描打几十个站点。 */
    private static final int QUALITY_SAMPLE_LIMIT = 3;

    private final Context context;
    private final ScanHttp http;
    private final ScanOptions options;
    private final Progress progress;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    public ScanPipeline(Context context, ScanHttp http, ScanOptions options, Progress progress) {
        this.context = context.getApplicationContext();
        this.http = http;
        this.options = options == null ? ScanOptions.defaults() : options;
        this.progress = progress;
    }

    public void cancel() {
        cancelled.set(true);
        http.cancelAll();
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public Outcome run(List<ScanCandidate> externalCandidates) {
        try (SubscriptionOrigins origins = new SubscriptionOrigins(context)) {
            return run(externalCandidates, origins);
        }
    }

    private Outcome run(List<ScanCandidate> externalCandidates, SubscriptionOrigins origins) {
        long start = System.currentTimeMillis();
        Outcome out = new Outcome();
        ScanReport report = new ScanReport();
        out.report = report;
        report.optionsSummary = options.summary();
        report.flavor = options.pythonCapable ? "python" : "java";
        report.assetMode = options.selfContained
                ? "本地端点 /lab/assets/（R-16 绕行）" : "绝对 URL（local:// 直读）";

        SubscriptionSnapshots snapshots = new SubscriptionSnapshots(context);
        final VodValidator vodValidator = new VodValidator(http, options, this::isCancelled,
                snapshots, origins::recordChildren);
        final LiveValidator liveValidator = new LiveValidator(http, options);

        // ---------- [1/4] 收集候选 ----------
        emit(1, 0, "整理候选");
        List<ScanCandidate> all = new ArrayList<ScanCandidate>();
        if (options.discover && externalCandidates != null) {
            all.addAll(externalCandidates);
        }
        // 桌面 15 条种子：一次性导入，与既有索引站结果合并去重（决策 6）
        all.addAll(SeedImporter.loadCandidates(context));
        if (options.discover && !isCancelled()) {
            List<String> pages = SeedImportLogic.discoveryPages();
            String entries = context.getSharedPreferences("lab_discovery_inputs", Context.MODE_PRIVATE)
                    .getString("entries", "");
            for (String raw : entries.split("\\r?\\n")) {
                String line = raw.trim();
                String address = SeedImportLogic.directoryAddress(line);
                if (address != null) {
                    if (okhttp3.HttpUrl.parse(address) != null) {
                        pages.add(address);
                    }
                } else if (!line.isEmpty()) {
                    all.add(new ScanCandidate("用户订阅", line, "用户固定", SeedImporter.looksLive(line)));
                }
            }
            pages = new ArrayList<>(new java.util.LinkedHashSet<>(pages));
            for (int i = 0; i < Math.min(pages.size(), 20) && !isCancelled(); i++) {
                ScanReply r = http.get(pages.get(i), null, 20);
                if (r.ok) {
                    String finalUrl = r.header("X-Scan-Final-Url");
                    for (String u : SeedImportLogic.discoverDirectory(r.text,
                            finalUrl.isEmpty() ? pages.get(i) : finalUrl)) {
                        all.add(new ScanCandidate("发现", u, pages.get(i), SeedImporter.looksLive(u)));
                    }
                }
                emit(1, (double) (i + 1) / pages.size(), "动态发现 " + (i + 1) + "/" + pages.size());
            }
        }
        origins.recordDirect(all);
        List<ScanCandidate> distinct = ScanCandidate.dedup(all);
        List<ScanCandidate> vod = ScanCandidate.only(distinct, false);
        List<ScanCandidate> live = ScanCandidate.only(distinct, true);
        report.vodCandidates = vod.size();
        report.liveCandidates = live.size();
        emit(1, 1, "点播 " + vod.size() + " · 直播 " + live.size());
        if (isCancelled()) {
            return cancelled(out);
        }

        ScanBatchCheckpoint checkpoint = new ScanBatchCheckpoint(
                snapshots, options, distinct, System.currentTimeMillis());
        // ---------- [2/4] 点播校验 ----------
        List<VodValidator.Validation> vodResults = parallel(2, VOD_WORKERS, vod,
                candidate -> checkpoint.vod(candidate, vodValidator, this::isCancelled));
        if (isCancelled()) {
            return cancelled(out);
        }

        // ---------- [3/4] 直播校验 ----------
        List<LiveValidator.Validation> liveResults = parallel(3, LIVE_WORKERS, live,
                candidate -> checkpoint.live(candidate, liveValidator, this::isCancelled));
        if (isCancelled()) {
            return cancelled(out);
        }
        report.reusedValidations = checkpoint.reusedCount();

        // ---------- [4/4] 排序 / 合并 / 分流 / 落地 ----------
        emit(4, 0, "排序与合并");
        sortVod(vodResults);
        sortLive(liveResults);
        // 报告按排序后的顺序填写，与桌面 report.md「按响应时间 / 可达率排序」一致
        for (VodValidator.Validation v : vodResults) {
            if (v == null) {
                continue;
            }
            report.vodRecords.add(v.record);
            v.record.previousOrigins.addAll(origins.directOrigins(v.record.url));
            v.record.previousOrigins.removeAll(v.record.origins);
            v.record.childEdges.addAll(origins.childEdges(v.record.url));
            report.pendingChildren += v.record.pendingChildren;
            if (v.record.ok) {
                report.vodPassed++;
            } else {
                report.addFailure(v.record.url, v.record.error);
            }
        }
        for (LiveValidator.Validation v : liveResults) {
            if (v == null) {
                continue;
            }
            report.liveRecords.add(v.record);
            v.record.previousOrigins.addAll(origins.directOrigins(v.record.url));
            v.record.previousOrigins.removeAll(v.record.origins);
            if (v.record.ok) {
                report.livePassed++;
            } else {
                report.addFailure(v.record.url, v.record.error);
            }
        }
        if (RankKeys.fastModeDegradesToRandom(options.fast, options.vodLimit,
                hasAnyLiveProbe(liveResults))) {
            report.fastWarning = "快速模式下没有测流数据，限量截断实为随机截取";
        }

        // FR-10：只对排名前 3 的通过源取数评分
        if (!isCancelled()) {
            QualitySampler sampler = new QualitySampler(http);
            int assessed = 0;
            for (VodValidator.Validation v : vodResults) {
                if (v == null || !v.record.ok || assessed >= QUALITY_SAMPLE_LIMIT) {
                    continue;
                }
                for (JsonObject root : v.roots) {
                    QualityScorer.QualityReport q = sampler.assess(root);
                    if (q != null) {
                        v.record.qualityScore = q.score;
                        v.record.qualityGrade = q.grade;
                        assessed++;
                        break;
                    }
                }
            }
        }

        List<LocalSourceMerger.Input> inputs = new ArrayList<LocalSourceMerger.Input>();
        int takenVod = 0;
        for (VodValidator.Validation v : vodResults) {
            if (v == null || !v.record.ok) {
                continue;
            }
            if (options.vodLimit > 0 && takenVod >= options.vodLimit) {
                break;
            }
            takenVod++;
            for (JsonObject root : v.roots) {
                inputs.add(new LocalSourceMerger.Input(v.record.name, v.record.url, root));
            }
        }
        LocalSourceMerger.Result merged = LocalSourceMerger.merge(inputs);
        JsonObject config = merged.config.deepCopy().getAsJsonObject();
        report.dupKeys = merged.duplicateCount;

        // FR-14：java flavor 剔除 .py 站点并显式记账
        report.skippedPySites = applyFlavorFilter(config, options.pythonCapable);

        // 决策 5：直播组写入 lives[]
        JsonArray lives = new JsonArray();
        int takenLive = 0;
        for (LiveValidator.Validation v : liveResults) {
            if (v == null || !v.record.ok || v.group == null) {
                continue;
            }
            if (options.liveLimit > 0 && takenLive >= options.liveLimit) {
                break;
            }
            lives.add(v.group);
            takenLive++;
        }
        if (lives.size() > 0) {
            config.add("lives", lives);
        }
        report.liveGroups = lives.size();
        emit(4, 0.5, "写入产物");
        if (isCancelled()) {
            return cancelled(out);
        }

        // 依赖本地化（默认关闭；开启时走 R-16 的本地端点绝对地址）
        if (options.selfContained) {
            AssetLocalizer.Result ar = new AssetLocalizer(context, http,
                    com.github.tvbox.osc.server.RemoteServer.serverPort).localize(config);
            config = ar.config;
            report.assetAttempted = ar.attempted;
            report.assetOk = ar.ok;
            report.assetFailed = ar.failed;
            report.sitesDropped = ar.sitesDropped;
            report.assetBytes = ar.bytes;
        }

        if (isCancelled()) {
            return cancelled(out);
        }
        JsonArray sites = VodValidator.array(config, "sites");
        report.fullSites = sites == null ? 0 : sites.size();
        report.liteSites = countLite(sites);

        // 写产物：★ 源实验室写独立文件 lab_sources.json，不碰自动获取的 merged_sources.json
        // （后者每 1 小时被 AutoSourceManager.runCycle() 后台重写，共用会覆盖扫描结果）
        String main = toJson(config);
        boolean configWritten = report.hasUsableConfig();
        if (configWritten) {
            if (!LocalSourceStore.writeLab(context, main)) {
                out.message = "写入源实验室产物失败";
                return out;
            }
            writeFile("tvbox.json", main);
            writeFile("tvbox_lite.json", toJson(liteConfig(config)));
        }
        // ★ 全军覆没时不写空配置：保留上一次可用的 lab 产物，避免「应用此结果」把首页换空。
        // report.json 仍然写出，便于查看失败原因（实测：外网 DNS 不可达时 L1 全灭）。

        report.elapsedSec = Math.round((System.currentTimeMillis() - start) / 100d) / 10d;
        report.generatedAt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date());
        writeFile("report.json", new GsonBuilder().setPrettyPrinting()
                .disableHtmlEscaping().create().toJson(report));
        checkpoint.publishFinished(distinct);

        out.ok = true;
        out.config = config;
        out.message = configWritten ? report.brief()
                : report.brief() + " · 无可用站点，未生成本机配置（保留上次产物）";
        emit(4, 1, out.message);
        return out;
    }

    // ---------------- 排序 ----------------

    private void sortVod(List<VodValidator.Validation> list) {
        Collections.sort(list, new Comparator<VodValidator.Validation>() {
            @Override
            public int compare(VodValidator.Validation a, VodValidator.Validation b) {
                if (a == null || b == null) {
                    return a == b ? 0 : (a == null ? 1 : -1);
                }
                if (a.record.ok != b.record.ok) {
                    return a.record.ok ? -1 : 1;
                }
                long ka = RankKeys.vodKey(a.record.elapsedMs);
                long kb = RankKeys.vodKey(b.record.elapsedMs);
                return ka < kb ? -1 : (ka == kb ? 0 : 1);
            }
        });
    }

    private void sortLive(List<LiveValidator.Validation> list) {
        Collections.sort(list, new Comparator<LiveValidator.Validation>() {
            @Override
            public int compare(LiveValidator.Validation a, LiveValidator.Validation b) {
                if (a == null || b == null) {
                    return a == b ? 0 : (a == null ? 1 : -1);
                }
                if (a.record.ok != b.record.ok) {
                    return a.record.ok ? -1 : 1;
                }
                return RankKeys.liveKey(a.record.okRate, a.record.avgMs)
                        .compareTo(RankKeys.liveKey(b.record.okRate, b.record.avgMs));
            }
        });
    }

    private static boolean hasAnyLiveProbe(List<LiveValidator.Validation> list) {
        for (LiveValidator.Validation v : list) {
            if (v != null && v.record.sampled > 0) {
                return true;
            }
        }
        return false;
    }

    // ---------------- 产物 ----------------

    private static int applyFlavorFilter(JsonObject config, boolean pythonCapable) {
        if (pythonCapable) {
            return 0;
        }
        JsonArray sites = VodValidator.array(config, "sites");
        if (sites == null) {
            return 0;
        }
        JsonArray kept = new JsonArray();
        int skipped = 0;
        for (JsonElement el : sites) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject site = el.getAsJsonObject();
            String api = VodValidator.string(site, "api");
            if (FlavorSupport.isPythonOnly(api)) {
                skipped++;
            } else {
                kept.add(site);
            }
        }
        config.add("sites", kept);
        return skipped;
    }

    /** 精简版只收无 jar 依赖的 type 0/1 站点（桌面 {@code merge_vod():659}）。 */
    private static JsonObject liteConfig(JsonObject full) {
        JsonObject lite = new JsonObject();
        JsonArray sites = new JsonArray();
        JsonArray src = VodValidator.array(full, "sites");
        if (src != null) {
            for (JsonElement el : src) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject site = el.getAsJsonObject();
                JsonElement type = site.get("type");
                if (type == null || !type.isJsonPrimitive()) {
                    continue;
                }
                int t;
                try {
                    t = type.getAsInt();
                } catch (Throwable th) {
                    continue;
                }
                if (t != 0 && t != 1) {
                    continue;
                }
                String jar = VodValidator.string(site, "jar");
                if (jar != null && jar.length() > 0) {
                    continue;
                }
                sites.add(site.deepCopy());
            }
        }
        lite.add("sites", sites);
        return lite;
    }

    private static int countLite(JsonArray sites) {
        if (sites == null) {
            return 0;
        }
        JsonObject tmp = new JsonObject();
        tmp.add("sites", sites);
        return VodValidator.array(liteConfig(tmp), "sites").size();
    }

    private static String toJson(JsonObject obj) {
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping()
                .create().toJson(obj);
    }

    private void writeFile(String name, String content) {
        File dir = new File(context.getFilesDir(), "finder");
        if (!dir.exists() && !dir.mkdirs()) {
            return;
        }
        File target = new File(dir, name);
        File tmp = new File(dir, name + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(content.getBytes("UTF-8"));
            out.getFD().sync();
            out.close();
            out = null;
            if (target.exists()) {
                target.delete();
            }
            tmp.renameTo(target);
        } catch (Throwable ignored) {
            tmp.delete();
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ---------------- 并发 ----------------

    private interface CallableFor<T> {
        T call(ScanCandidate candidate);
    }

    private <T> List<T> parallel(int stage, int workers, List<ScanCandidate> items, CallableFor<T> fn) {
        List<T> out = new ArrayList<T>();
        if (items.isEmpty()) {
            return out;
        }
        int total = items.size();
        int n = Math.min(workers, total);
        AtomicInteger next = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        AtomicReferenceArray<T> results = new AtomicReferenceArray<>(total);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    while (!isCancelled()) {
                        int index = next.getAndIncrement();
                        if (index >= total || isCancelled()) break;
                        try {
                            results.set(index, fn.call(items.get(index)));
                        } catch (RuntimeException failed) {
                            android.util.Log.w("LabScan", "Candidate validation failed", failed);
                        }
                        synchronized (completed) {
                            if (!isCancelled()) {
                                int done = completed.incrementAndGet();
                                emit(stage, (double) done / total, done + "/" + total);
                            }
                        }
                    }
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (InterruptedException interrupted) {
                    cancel();
                    Thread.currentThread().interrupt();
                    break;
                } catch (java.util.concurrent.ExecutionException failed) {
                    android.util.Log.w("LabScan", "Validation worker failed", failed);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        for (int i = 0; i < total; i++) out.add(results.get(i));
        return out;
    }

    private void emit(int stage, double sub, String detail) {
        if (progress != null) {
            progress.onProgress(stage, ScanPhases.progress(stage, sub),
                    ScanPhases.stageLine(stage, detail));
        }
    }

    private Outcome cancelled(Outcome out) {
        out.cancelled = true;
        out.ok = false;
        out.message = "已取消，未覆盖上次产物";
        return out;
    }
}
