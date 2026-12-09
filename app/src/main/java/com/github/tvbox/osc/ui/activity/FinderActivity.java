package com.github.tvbox.osc.ui.activity;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.ConfigBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.finder.AutoSourceManager;
import com.github.tvbox.osc.finder.DeepScanManager;
import com.github.tvbox.osc.finder.DisclaimerText;
import com.github.tvbox.osc.finder.LocalConfigInstaller;
import com.github.tvbox.osc.finder.ScanOptions;
import com.github.tvbox.osc.finder.ScanOptionsStore;
import com.github.tvbox.osc.finder.ScanPhases;
import com.github.tvbox.osc.finder.ScanPipeline;
import com.github.tvbox.osc.finder.ScanReport;
import com.github.tvbox.osc.finder.ScanResultRow;
import com.github.tvbox.osc.finder.LocalSourceStore;
import com.github.tvbox.osc.finder.SitePlaybackEvidence;
import com.github.tvbox.osc.finder.SeedImportLogic;
import com.github.tvbox.osc.server.LanRemote;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.ui.dialog.BaseDialog;
import android.widget.EditText;
import android.view.WindowManager;
import com.github.tvbox.osc.util.ConfigManager;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.greenrobot.eventbus.EventBus;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 源实验室主界面 —— 按方案 6.3「主界面线框」实现。
 *
 * <p>三区结构：顶部标题栏 / 中部左参数面板(320) + 右执行状态 / 底部结果表。
 * 对照 6.3：3 个 Stepper（－/＋ 双向调档）、3 个 Toggle、独立的开始与终止按钮、
 * 四阶段方块、进度条与计时、已通过/候选统计、最多 6 行实时日志、指标行、
 * 点播/直播双 Tab、仅显示可用、应用此结果；6.4 的 6 列结果表与焦点详情面板。
 *
 * <p><b>只重做 UI 层</b>：扫描、排序、依赖本地化、评分、flavor 分流与应用配置
 * 仍由 {@link DeepScanManager} / {@link ScanPipeline} / {@link LocalConfigInstaller}
 * 承担，这些方法在 M2 已被 85 个纯 JVM 用例验证过，本类不改动其判据。
 *
 * <p>设计约束：所有可交互控件保持 focusable（TV 遥控器靠焦点导航，
 * 用 setEnabled(false) 会让焦点掉走）；免责首次确认 + 结果页常驻（FR-13）。
 */
public class FinderActivity extends BaseActivity implements AutoSourceManager.Listener {

    // 顶部
    private TextView tvLabTitle;
    private TextView tvLabStatus;
    private TextView tvLabClock;
    // 左参数面板
    private TextView tvVodValue;
    private TextView tvLiveValue;
    private TextView tvDaysValue;
    private TextView toggleSelfContained;
    private TextView toggleFast;
    private TextView toggleSeedOnly;
    private TextView btnStartScan;
    private TextView btnStopScan;
    // 右执行状态
    private TextView[] stages;
    private ProgressBar pbScan;
    private TextView tvProgress;
    private TextView tvStats;
    private TextView tvLog;
    private TextView tvMetrics;
    private TextView tvDisclaimer;
    // 底部结果区
    private TextView btnTabVod;
    private TextView btnTabLive;
    private TextView toggleOnlyOk;
    private TextView btnApplyResult;
    private TextView[] heads;
    private TvRecyclerView scanResultList;
    private TextView detailPanel;

    private ScanResultAdapter scanAdapter;
    private ScanOptions options;
    private ScanReport currentReport;
    private List<ScanResultRow> allRows = new ArrayList<>();

    private boolean showingLiveResults;
    private boolean onlyOk;
    private boolean scanning;
    private boolean mergingNow;
    private long scanStartMs;
    private int lastPercent;
    private final List<String> logLines = new ArrayList<>();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable clockTask = new Runnable() {
        @Override
        public void run() {
            tvLabClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(new Date()));
            if (scanning) {
                tvProgress.setText(lastPercent + "%   " + elapsedText());
            }
            handler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_finder;
    }

    @Override
    protected void init() {
        bindViews();
        options = ScanOptionsStore.load(this);
        refreshOptions();

        tvDisclaimer.setText(DisclaimerText.PERSISTENT);
        tvLabTitle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        scanResultList.setLayoutManager(new V7LinearLayoutManager(this, 1, false));
        scanAdapter = new ScanResultAdapter();
        scanResultList.setAdapter(scanAdapter);

        bindSteppers();
        bindToggles();
        bindActions();
        setTabHeaders(false);

        showDisclaimerIfNeeded();
        currentReport = DeepScanManager.get(this).lastReport();
        if (currentReport != null) {
            showScanResults(currentReport, false);
            fillReport(currentReport);
        } else {
            applyFilter();
        }
        handler.post(clockTask);
    }

    private void bindViews() {
        tvLabTitle = findViewById(R.id.tvLabTitle);
        tvLabStatus = findViewById(R.id.tvLabStatus);
        tvLabClock = findViewById(R.id.tvLabClock);

        tvVodValue = findViewById(R.id.tvVodValue);
        tvLiveValue = findViewById(R.id.tvLiveValue);
        tvDaysValue = findViewById(R.id.tvDaysValue);
        toggleSelfContained = findViewById(R.id.toggleSelfContained);
        toggleFast = findViewById(R.id.toggleFast);
        toggleSeedOnly = findViewById(R.id.toggleSeedOnly);
        btnStartScan = findViewById(R.id.btnStartScan);
        btnStopScan = findViewById(R.id.btnStopScan);

        stages = new TextView[]{
                findViewById(R.id.stage1), findViewById(R.id.stage2),
                findViewById(R.id.stage3), findViewById(R.id.stage4)};
        pbScan = findViewById(R.id.pbScan);
        tvProgress = findViewById(R.id.tvProgress);
        tvStats = findViewById(R.id.tvStats);
        tvLog = findViewById(R.id.tvLog);
        tvMetrics = findViewById(R.id.tvMetrics);
        tvDisclaimer = findViewById(R.id.tvDisclaimer);

        btnTabVod = findViewById(R.id.btnTabVod);
        btnTabLive = findViewById(R.id.btnTabLive);
        toggleOnlyOk = findViewById(R.id.toggleOnlyOk);
        btnApplyResult = findViewById(R.id.btnApplyResult);
        heads = new TextView[]{
                findViewById(R.id.tvHead0), findViewById(R.id.tvHead1),
                findViewById(R.id.tvHead2), findViewById(R.id.tvHead3),
                findViewById(R.id.tvHead4), findViewById(R.id.tvHead5)};
        scanResultList = findViewById(R.id.scanResultList);
        detailPanel = findViewById(R.id.detailPanel);
    }

    // ---------------- 参数面板 ----------------

    private void bindSteppers() {
        stepper(R.id.stepVodMinus, R.id.stepVodPlus, ScanOptions.KEY_VOD_LIMIT);
        stepper(R.id.stepLiveMinus, R.id.stepLivePlus, ScanOptions.KEY_LIVE_LIMIT);
        stepper(R.id.stepDaysMinus, R.id.stepDaysPlus, ScanOptions.KEY_AGE_DAYS);
    }

    private void stepper(int minusId, int plusId, final String key) {
        findViewById(minusId).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                options.cycleBack(key);
                afterOptionChange();
            }
        });
        findViewById(plusId).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                options.cycle(key);
                afterOptionChange();
            }
        });
    }

    private void bindToggles() {
        toggle(toggleSelfContained, ScanOptions.KEY_SELF_CONTAINED);
        toggle(toggleFast, ScanOptions.KEY_FAST);
        toggle(toggleSeedOnly, ScanOptions.KEY_DISCOVER);
    }

    private void toggle(TextView view, final String key) {
        view.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                options.cycle(key);
                afterOptionChange();
            }
        });
    }

    private void afterOptionChange() {
        refreshOptions();
        ScanOptionsStore.save(this, options);
    }

    private void refreshOptions() {
        tvVodValue.setText(options.vodLimit == 0 ? "不限" : String.valueOf(options.vodLimit));
        tvLiveValue.setText(options.liveLimit == 0 ? "不限" : String.valueOf(options.liveLimit));
        tvDaysValue.setText(options.maxAgeDays == 0 ? "不限" : String.valueOf(options.maxAgeDays));
        toggleSelfContained.setText((options.selfContained ? "☑ " : "☐ ")
                + "自包含（依赖落地）");
        toggleFast.setText((options.fast ? "☑ " : "☐ ") + "快速模式（跳过测流）");
        // 6.3「仅用内置种子」= 关闭动态发现
        toggleSeedOnly.setText((options.discover ? "☐ " : "☑ ") + "仅用内置种子");
    }

    // ---------------- 动作 ----------------

    private boolean cancelling;

    private void bindActions() {
        findViewById(R.id.btnVerifiedSites).setOnClickListener(v -> showVerifiedSites(false));
        findViewById(R.id.btnDiscoveryInputs).setOnClickListener(v -> editDiscoveryInputs());
        btnStartScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startDeepScan();
            }
        });
        btnStopScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (scanning && !cancelling) {
                    cancelling = true;
                    btnStopScan.setEnabled(false);
                    tvLabStatus.setText("● 正在取消");
                    DeepScanManager.get(FinderActivity.this).cancel();
                    appendLog("已请求终止扫描");
                } else {
                    Toast.makeText(FinderActivity.this, "当前没有进行中的扫描",
                            Toast.LENGTH_SHORT).show();
                }
            }
        });
        btnTabVod.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (currentReport == null) {
                    noReportYet();
                    return;
                }
                showScanResults(currentReport, false);
            }
        });
        btnTabLive.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (currentReport == null) {
                    noReportYet();
                    return;
                }
                showScanResults(currentReport, true);
            }
        });
        toggleOnlyOk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onlyOk = !onlyOk;
                toggleOnlyOk.setText((onlyOk ? "☑ " : "☐ ") + "仅显示可用");
                applyFilter();
            }
        });
        btnApplyResult.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyCurrent();
            }
        });
    }

    private void editDiscoveryInputs() {
        if (scanning) {
            Toast.makeText(this, "请在扫描结束后编辑入口", Toast.LENGTH_SHORT).show();
            return;
        }
        android.content.SharedPreferences prefs = getSharedPreferences("lab_discovery_inputs", MODE_PRIVATE);
        BaseDialog dialog = labDialog("订阅与发现目录",
                "每行填写一个 HTTP 或 HTTPS 地址。\n"
                        + "已有订阅可直接粘贴地址。关注目录时，在地址前输入「目录」或「directory」，再加一个空格。\n"
                        + "保存后取消勾选「仅用内置种子」，再选择「开始扫描」让这些入口参与扫描。");
        EditText editor = dialog.findViewById(R.id.labDialogInput);
        TextView inputError = dialog.findViewById(R.id.labDialogInputError);
        ScrollView content = dialog.findViewById(R.id.labDialogScroll);
        editor.setVisibility(View.VISIBLE);
        editor.setText(prefs.getString("entries", ""));
        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                inputError.setVisibility(View.GONE);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        ((TextView) dialog.findViewById(R.id.labDialogBack)).setText("取消");
        TextView save = dialog.findViewById(R.id.labDialogConfirm);
        save.setText("保存");
        save.setVisibility(View.VISIBLE);
        dialog.setOnDismissListener(d -> LanRemote.get().closeDraft(dialog.getWindow(), false));
        save.setOnClickListener(v -> {
            String input = editor.getText().toString();
            String[] lines = input.split("\\r?\\n");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                String directory = SeedImportLogic.directoryAddress(line);
                String url = directory == null ? line : directory;
                if (!line.isEmpty() && okhttp3.HttpUrl.parse(url) == null) {
                    inputError.setText("第 " + (i + 1) + " 行需要有效的 HTTP 或 HTTPS 地址");
                    inputError.setVisibility(View.VISIBLE);
                    content.post(() -> content.smoothScrollTo(0, inputError.getBottom()));
                    return;
                }
            }
            prefs.edit().putString("entries", input).apply();
            LanRemote.get().closeDraft(dialog.getWindow(), true);
            dialog.dismiss();
        });
        showLabDialog(dialog);
        if (dialog.isShowing()) LanRemote.get().registerDraft(dialog.getWindow(), editor);
    }

    private BaseDialog labDialog(String title, String instructions) {
        BaseDialog dialog = new BaseDialog(this);
        dialog.setContentView(R.layout.dialog_lab);
        dialog.setCanceledOnTouchOutside(false);
        ((TextView) dialog.findViewById(R.id.labDialogTitle)).setText(title);
        ((TextView) dialog.findViewById(R.id.labDialogInstructions)).setText(instructions);
        dialog.findViewById(R.id.labDialogBack).setOnClickListener(v -> dialog.dismiss());
        return dialog;
    }

    private void showLabDialog(BaseDialog dialog) {
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN);
        dialog.findViewById(R.id.labDialogBack).requestFocus();
        dialog.show();
        android.util.DisplayMetrics display = getResources().getDisplayMetrics();
        dialog.getWindow().setLayout(
                Math.min(Math.round(560 * display.density), Math.round(display.widthPixels * 0.92f)),
                Math.min(Math.round(360 * display.density), Math.round(display.heightPixels * 0.86f)));

    }

    private void noReportYet() {
        Toast.makeText(this, "还没有扫描记录，先点「开始扫描」", Toast.LENGTH_SHORT).show();
    }

    // ---------------- 深度扫描（复用 M2 已验证的逻辑） ----------------

    private void startDeepScan() {
        if (scanning) {
            Toast.makeText(this, "已有扫描在进行中", Toast.LENGTH_SHORT).show();
            return;
        }
        options.pythonCapable = ScanOptions.detectPythonCapable();
        scanning = true;
        scanStartMs = SystemClock.elapsedRealtime();
        lastPercent = 0;
        logLines.clear();
        appendLog("开始扫描 · " + options.summary());
        setScanUi(true);

        boolean started = DeepScanManager.get(this).start(options,
                AutoSourceManager.get(this).allCached(),
                new DeepScanManager.Callback() {
                    @Override
                    public void onProgress(int stage, double progress, String message) {
                        if (isFinishing() || cancelling) {
                            return;
                        }
                        lastPercent = (int) Math.round(progress * 100);
                        pbScan.setProgress(lastPercent);
                        tvProgress.setText(ScanPhases.percent(progress) + "   " + elapsedText());
                        highlightStages(stage);
                        appendLog(ScanPhases.stageLine(stage, message));
                        tvLabStatus.setText("● 扫描中 " + ScanPhases.percent(progress));
                    }

                    @Override
                    public void onDone(ScanPipeline.Outcome outcome) {
                        scanning = false;
                        cancelling = false;
                        btnStopScan.setEnabled(true);
                        setScanUi(false);
                        if (isFinishing()) {
                            return;
                        }
                        if (outcome.cancelled) {
                            tvLabStatus.setText("● 已取消");
                            appendLog(outcome.message);
                            return;
                        }
                        if (!outcome.ok || outcome.report == null) {
                            tvLabStatus.setText("● 扫描失败");
                            appendLog("失败：" + outcome.message);
                            Toast.makeText(FinderActivity.this, outcome.message,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        currentReport = outcome.report;
                        showScanResults(currentReport, false);
                        fillReport(currentReport);
                        pbScan.setProgress(100);
                        tvProgress.setText("100%   " + elapsedText());
                        tvLabStatus.setText("● 扫描完成");
                        appendLog("完成：" + currentReport.brief());
                        if (currentReport.fastWarning.length() > 0) {
                            appendLog("⚠ " + currentReport.fastWarning);
                        }
                        Toast.makeText(FinderActivity.this,
                                currentReport.hasUsableConfig()
                                        ? "扫描完成，点「应用此结果」生效"
                                        : "扫描完成但无通过站点，未生成配置；请检查网络后重扫",
                                Toast.LENGTH_LONG).show();
                    }
                });
        if (!started) {
            scanning = false;
            setScanUi(false);
            appendLog("已有扫描在进行中");
            Toast.makeText(this, "已有扫描在进行中", Toast.LENGTH_SHORT).show();
        }
    }

    private void setScanUi(boolean running) {
        btnStartScan.setText(running ? "▶  扫描中…" : "▶  开始扫描");
        btnStartScan.setAlpha(running ? 0.45f : 1.0f);
        btnStopScan.setAlpha(running ? 1.0f : 0.45f);
        if (!running) {
            highlightStages(ScanPhases.COUNT + 1);
        }
    }

    private void highlightStages(int active) {
        for (int i = 0; i < stages.length; i++) {
            int no = i + 1;
            if (no < active) {
                stages[i].setBackgroundColor(Color.parseColor("#1B5E20"));
                stages[i].setTextColor(Color.WHITE);
            } else if (no == active) {
                stages[i].setBackgroundColor(Color.parseColor("#E65100"));
                stages[i].setTextColor(Color.WHITE);
            } else {
                stages[i].setBackgroundColor(Color.parseColor("#32364E"));
                stages[i].setTextColor(Color.parseColor("#CCFFFFFF"));
            }
        }
    }

    private void appendLog(String line) {
        if (line == null || line.length() == 0) {
            return;
        }
        logLines.add(line);
        while (logLines.size() > 6) {
            logLines.remove(0);
        }
        tvLog.setText(TextUtils.join("\n", logLines));
    }

    private String elapsedText() {
        long sec = (SystemClock.elapsedRealtime() - scanStartMs) / 1000L;
        return String.format(Locale.getDefault(), "%02d:%02d", sec / 60, sec % 60);
    }

    // ---------------- 结果表 ----------------

    private void showScanResults(ScanReport report, boolean live) {
        showingLiveResults = live;
        setTabHeaders(live);
        allRows = live ? ScanResultRow.fromLive(report) : ScanResultRow.fromVod(report);
        btnTabVod.setText("点播源 " + report.vodRecords.size());
        btnTabLive.setText("直播源 " + report.liveRecords.size());
        highlightTab(live);
        applyFilter();
    }

    private void applyFilter() {
        List<ScanResultRow> rows = new ArrayList<>();
        for (ScanResultRow r : allRows) {
            if (!onlyOk || r.ok) {
                rows.add(r);
            }
        }
        // 6.3 线框底部结果表：无记录时给一行说明，避免整片空白看不出这是表格
        if (rows.isEmpty() && currentReport == null) {
            String[] cells = {"—", "暂无扫描结果", "点「开始扫描」开始", "", "", ""};
            rows.add(new ScanResultRow("暂无扫描结果", "", "", "", "", false, cells));
        }
        scanAdapter.setNewData(rows);
    }

    /** 6.4：点播 6 列 / 直播 6 列，表头随 Tab 切换。 */
    private void setTabHeaders(boolean live) {
        String[] names = live
                ? new String[]{"#", "可达率", "平均ms", "403", "频道", "地址"}
                : new String[]{"#", "状态", "响应", "站点", "地址", "更新时间"};
        for (int i = 0; i < heads.length; i++) {
            heads[i].setText(names[i]);
        }
    }

    private void highlightTab(boolean live) {
        btnTabVod.setBackgroundColor(Color.parseColor(live ? "#32364E" : "#E65100"));
        btnTabLive.setBackgroundColor(Color.parseColor(live ? "#E65100" : "#32364E"));
    }

    private void fillReport(ScanReport report) {
        tvStats.setText("已通过 " + report.vodPassed + " / " + report.vodCandidates
                + "     候选 " + report.vodCandidates
                + "     命中 " + report.fullSites);
        tvMetrics.setText("指标：站点 " + report.fullSites
                + " · 直播 " + report.liveGroups + " 组"
                + " · 依赖 " + report.assetOk + "/" + report.assetAttempted
                + " · " + report.elapsedSec + "s");
    }

    private void showDetail(ScanResultRow item) {
        StringBuilder sb = new StringBuilder();
        sb.append(item.name).append('\n').append(item.url).append('\n')
                .append(item.info);
        if (item.score.length() > 0 && !"—".equals(item.score)) {
            sb.append("\n可用度评分：").append(item.score);
        }
        detailPanel.setText(sb.toString());
        detailPanel.setVisibility(View.VISIBLE);
    }

    // ---------------- 应用结果 ----------------

    private void showVerifiedSites(boolean stableOnly) {
        if (DeepScanManager.get(this).isRunning()) {
            Toast.makeText(this, "请在扫描结束后查看精选", Toast.LENGTH_SHORT).show();
            return;
        }
        SitePlaybackEvidence.Selection selection = SitePlaybackEvidence.select(this, stableOnly);
        String instructions = stableOnly
                ? "近期稳定要求同一站点和播放器内核在最近 7 天内至少有 3 次达标观测，"
                        + "覆盖至少两集和两个自然日。每次观看至少 60 秒，再缓冲占比不超过 5%。"
                : "先应用完整扫描结果，再从首页搜索并播放影片。确认出画且播放进度自然推进后，站点会出现在本次可播。";
        if (selection.json != null) {
            instructions += "\n选择「应用精选」切换配置；要恢复全部站点，返回源实验室选择「应用此结果」。";
        } else {
            instructions += "\n当前没有可应用的站点。";
        }
        BaseDialog dialog = labDialog((stableOnly ? "近期稳定 " : "本次可播 ")
                + selection.details.size() + " / " + selection.total, instructions);
        TextView toggle = dialog.findViewById(R.id.labDialogToggle);
        toggle.setText(stableOnly ? "本次可播" : "近期稳定");
        toggle.setVisibility(View.VISIBLE);
        toggle.setOnClickListener(v -> {
            dialog.dismiss();
            showVerifiedSites(!stableOnly);
        });
        if (selection.json != null) {
            TextView results = dialog.findViewById(R.id.labDialogResults);
            results.setText(TextUtils.join("\n\n", selection.details));
            results.setVisibility(View.VISIBLE);
            TextView apply = dialog.findViewById(R.id.labDialogConfirm);
            apply.setText("应用精选");
            apply.setVisibility(View.VISIBLE);
            apply.setOnClickListener(v -> {
                if (DeepScanManager.get(this).isRunning()
                        || !LocalSourceStore.writeVerified(this, selection.json, stableOnly)) {
                    Toast.makeText(this, "精选保存失败，请稍后重试", Toast.LENGTH_LONG).show();
                    return;
                }
                SitePlaybackEvidence.linkSelection(this,
                        stableOnly ? LocalSourceStore.STABLE_URL : LocalSourceStore.VERIFIED_URL, selection);
                LocalConfigInstaller.apply(LocalConfigInstaller.ensureVerified(stableOnly));
                dialog.dismiss();
                Toast.makeText(this, stableOnly ? "已应用近期稳定精选" : "已应用实播精选",
                        Toast.LENGTH_SHORT).show();
            });
        }
        showLabDialog(dialog);
    }

    private void applyCurrent() {
        if (DeepScanManager.get(this).isRunning()) {
            Toast.makeText(this, "请在扫描结束后应用结果", Toast.LENGTH_SHORT).show();
            return;
        }
        if (LocalSourceStore.hasPublishedLab(this)) {
            confirmApply(currentReport != null && currentReport.hasUsableConfig() ? currentReport : null);
            return;
        }
        if (currentReport != null) {
            Toast.makeText(this, "没有可用的完整扫描配置，请检查网络后重扫",
                    Toast.LENGTH_LONG).show();
            return;
        }
        // 没有扫描报告时，退回到既有的「自动找源合并」能力，不丢功能
        mergeToLocal();
    }

    /** 扫描完成后显式确认再应用；URL 固定，不重启首页不会读到新内容。 */
    private void confirmApply(final ScanReport report) {
        StringBuilder tip = new StringBuilder(report == null
                ? "将上次保存的完整扫描配置设为当前配置。"
                : "将完整扫描配置设为当前配置。\n" + report.brief());
        if (report != null && report.skippedPySites > 0) {
            tip.append("\n\n本包为 java flavor，已剔除 ").append(report.skippedPySites)
                    .append(" 个 .py 站点（避免看得见用不了）");
        }
        if (report != null && report.fastWarning.length() > 0) {
            tip.append("\n\n⚠ ").append(report.fastWarning);
        }
        if (report != null && report.assetMode.length() > 0 && options.selfContained) {
            tip.append("\n\n依赖已本地化，播放时请保持本机服务运行");
        }
        BaseDialog dialog = labDialog("应用完整扫描配置", tip.toString());
        ((TextView) dialog.findViewById(R.id.labDialogBack)).setText("稍后");
        TextView apply = dialog.findViewById(R.id.labDialogConfirm);
        apply.setText("应用");
        apply.setVisibility(View.VISIBLE);
        apply.setOnClickListener(v -> {
            if (DeepScanManager.get(this).isRunning() || !LocalSourceStore.hasPublishedLab(this)) {
                Toast.makeText(this, "完整扫描配置暂不可用", Toast.LENGTH_SHORT).show();
                return;
            }
            ConfigBean bean = LocalConfigInstaller.ensureLab();
            LocalConfigInstaller.apply(bean);
            dialog.dismiss();
            Toast.makeText(this, "已应用：" + bean.displayName(), Toast.LENGTH_SHORT).show();
        });
        showLabDialog(dialog);
    }

    private void mergeToLocal() {
        AutoSourceManager manager = AutoSourceManager.get(this);
        if (mergingNow) {
            Toast.makeText(this, "正在合并，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        if (manager.usableCached().isEmpty()) {
            Toast.makeText(this, "还没有可用源，先点「开始扫描」或等自动找源完成",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        mergingNow = true;
        appendLog("合并可用源到本地…");
        manager.mergeToLocalAsync(new AutoSourceManager.MergeCallback() {
            @Override
            public void onDone(boolean ok, String message, ConfigBean config, int spiderSiteCount) {
                mergingNow = false;
                if (isFinishing()) {
                    return;
                }
                if (!ok || config == null) {
                    appendLog("合并失败：" + message);
                    Toast.makeText(FinderActivity.this, message, Toast.LENGTH_LONG).show();
                    return;
                }
                appendLog("合并完成：" + message);
                confirmUseMerged(message, config, spiderSiteCount);
            }
        });
    }

    private void confirmUseMerged(String message, final ConfigBean config, int spiderSiteCount) {
        String tip = message + "\n\n已保存为配置「" + config.displayName() + "」，现在切换过去？";
        if (spiderSiteCount > 0) {
            tip = tip + "\n\n⚠ 其中包含 " + spiderSiteCount + " 个爬虫站，"
                    + "使用时会从远程下载并执行其代码。";
        }
        new TipDialog(this, tip, "切换", "稍后", new TipDialog.OnListener() {
            @Override
            public void left() {
                config.enabled = true;
                ConfigManager.updateConfig(config);
                ConfigManager.setHomeConfigId(config.id);
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_HOME_SOURCE_CHANGE));
                Toast.makeText(FinderActivity.this, "已设为当前配置: " + config.displayName(),
                        Toast.LENGTH_SHORT).show();
            }

            @Override
            public void right() {
            }

            @Override
            public void cancel() {
            }
        }).show();
    }

    // ---------------- 免责（FR-13） ----------------

    private void showDisclaimerIfNeeded() {
        if (ScanOptionsStore.disclaimerAccepted(this)) {
            return;
        }
        new TipDialog(this, DisclaimerText.FIRST_RUN, "我已了解", "退出",
                new TipDialog.OnListener() {
                    @Override
                    public void left() {
                        ScanOptionsStore.setDisclaimerAccepted(FinderActivity.this, true);
                    }

                    @Override
                    public void right() {
                        finish();
                    }

                    @Override
                    public void cancel() {
                        finish();
                    }
                }).show();
    }

    // ---------------- 生命周期 ----------------

    @Override
    protected void onResume() {
        super.onResume();
        AutoSourceManager.get(this).addListener(this);
        AutoSourceManager.get(this).start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AutoSourceManager.get(this).removeListener(this);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(clockTask);
        super.onDestroy();
    }

    @Override
    public void onState(AutoSourceManager.State state) {
        if (!scanning) {
            tvLabStatus.setText("● " + state.describe());
        }
    }

    // ---------------- 适配器（6.4 六列表格） ----------------

    private class ScanResultAdapter extends BaseQuickAdapter<ScanResultRow, BaseViewHolder> {

        ScanResultAdapter() {
            super(R.layout.item_scan_result, new ArrayList<ScanResultRow>());
        }

        @Override
        protected void convert(BaseViewHolder helper, final ScanResultRow item) {
            helper.setText(R.id.tvColIndex, safe(item.cells, 0));
            helper.setText(R.id.tvColA, safe(item.cells, 1));
            helper.setText(R.id.tvColB, safe(item.cells, 2));
            helper.setText(R.id.tvColC, safe(item.cells, 3));
            helper.setText(R.id.tvColD, safe(item.cells, 4));
            helper.setText(R.id.tvColE, safe(item.cells, 5));

            TextView state = helper.getView(R.id.tvColA);
            state.setTextColor(getResources().getColor(
                    item.ok ? R.color.color_00FF0A : R.color.color_FFB800));

            // 6.4：焦点落到某行 → 右侧详情面板
            helper.itemView.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    if (hasFocus) {
                        showDetail(item);
                    }
                }
            });
        }

        private String safe(String[] cells, int i) {
            return cells != null && i < cells.length && cells[i] != null ? cells[i] : "";
        }
    }
}
