package com.github.tvbox.osc.finder;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.google.gson.Gson;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 深度扫描的生命周期封装（供 {@code FinderActivity} 调用）。
 *
 * <p>单一后台线程 + 主线程 Handler 回调，与既有 {@code AutoSourceManager} 的
 * 线程模型一致；两者<b>不共用线程池</b>，避免一次长扫描把自动找源的调度卡住。
 *
 * <p>UI 只依赖本类的三个方法（start / cancel / isRunning），
 * 不直接碰 {@link ScanPipeline}，方便日后替换为 WorkManager 或前台服务。
 */
public final class DeepScanManager {

    public interface Callback extends ScanPipeline.Progress {
        void onDone(ScanPipeline.Outcome outcome);
    }

    private static volatile DeepScanManager sInstance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile ScanPipeline running;
    private volatile boolean busy;
    private volatile ScanReport lastReport;

    private DeepScanManager(Context context) {
        this.app = context.getApplicationContext();
    }

    public static DeepScanManager get(Context context) {
        if (sInstance == null) {
            synchronized (DeepScanManager.class) {
                if (sInstance == null) {
                    sInstance = new DeepScanManager(context);
                }
            }
        }
        return sInstance;
    }

    public boolean isRunning() {
        return busy;
    }

    public ScanReport lastReport() {
        return lastReport == null ? loadLastReport(app) : lastReport;
    }

    private boolean cancelPending;

    public synchronized void cancel() {
        if (!busy) return;
        cancelPending = true;
        ScanPipeline p = running;
        if (p != null) {
            p.cancel();
        }
    }

    public synchronized boolean start(final ScanOptions options,
                                      final List<Finding> findings,
                                      final Callback callback) {
        if (busy) {
            return false;
        }
        busy = true;
        cancelPending = false;
        final List<ScanCandidate> candidates = new ArrayList<ScanCandidate>();
        if (findings != null) {
            for (Finding f : findings) {
                if (f == null || f.getUrl() == null) {
                    continue;
                }
                // local:// 是自己生成的产物，不能作为候选再喂给自己
                if (LocalSourceStore.isLocal(f.getUrl())) {
                    continue;
                }
                candidates.add(new ScanCandidate(f.getName(), f.getUrl(),
                        f.getOrigin(), SeedImporter.looksLive(f.getUrl())));
            }
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                final OkScanHttp http = new OkScanHttp();
                final ScanPipeline pipeline = new ScanPipeline(app, http, options,
                        new ScanPipeline.Progress() {
                            @Override
                            public void onProgress(final int stage, final double progress,
                                                   final String message) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (callback != null) {
                                            callback.onProgress(stage, progress, message);
                                        }
                                    }
                                });
                            }
                        });
                synchronized (DeepScanManager.this) {
                    running = pipeline;
                    if (cancelPending) pipeline.cancel();
                }
                ScanPipeline.Outcome outcome;
                try {
                    outcome = pipeline.run(candidates);
                } catch (Throwable th) {
                    outcome = new ScanPipeline.Outcome();
                    outcome.ok = false;
                    outcome.message = "扫描异常：" + th.getClass().getSimpleName();
                } finally {
                    running = null;
                }
                if (outcome.ok && !outcome.cancelled && outcome.report != null) {
                    lastReport = outcome.report;
                }
                finish(outcome, callback);
            }
        });
        return true;
    }

    private synchronized void finish(final ScanPipeline.Outcome outcome, final Callback callback) {
        busy = false;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (callback != null) {
                    callback.onDone(outcome);
                }
            }
        });
    }

    /** 回看上次报告；文件不存在或损坏返回 null，UI 显示「暂无扫描记录」。 */
    public static ScanReport loadLastReport(Context context) {
        File f = new File(new File(context.getFilesDir(), "finder"), "report.json");
        if (!f.isFile()) {
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            String json = new String(bos.toByteArray(), "UTF-8");
            JsonParser.parseString(json);  // 先确认是合法 JSON
            return new Gson().fromJson(json, ScanReport.class);
        } catch (Throwable th) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
