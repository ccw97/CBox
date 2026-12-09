package com.github.tvbox.osc.util;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.lzy.okgo.OkGo;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Search state is owned by the main thread. Only source calls run in the worker pools. */
public final class SearchSession {
    private static final int SCRIPT_LIMIT = Build.VERSION.SDK_INT >= 35 ? 24
            : Build.VERSION.SDK_INT >= 30 ? 18 : 12;
    private static final int HTTP_LIMIT = 24;
    private static final long SOURCE_TIMEOUT_MS = 15_000L;
    private static final long BUSY_RETRY_MS = 500L;
    private static final ThreadPoolExecutor SCRIPT_WORKERS = workers(SCRIPT_LIMIT);
    private static final ThreadPoolExecutor HTTP_WORKERS = workers(6);
    private static final AtomicInteger NEXT_TOKEN = new AtomicInteger();

    public interface Dispatcher {
        void search(String sourceKey, String token, Request request);
    }

    public static final class Request {
        private FutureTask<Void> worker;
        private volatile boolean stopped;

        public boolean isStopped() {
            return stopped;
        }

        /** Serialize HTTP enqueue with cancellation, including deferred type 4 requests. */
        public synchronized void enqueue(Runnable enqueue) {
            if (!stopped) enqueue.run();
        }

        private synchronized void stop() {
            stopped = true;
            worker.cancel(true);
            OkGo.getInstance().cancelTag(this);
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Boolean> pending = new LinkedHashMap<>();
    private final Map<String, Request> active = new HashMap<>();
    private final ArrayDeque<String> httpQueue = new ArrayDeque<>();
    private final ArrayDeque<String> scriptQueue = new ArrayDeque<>();
    private final Runnable onChanged;
    private final Runnable pump = this::runPump;
    private Dispatcher dispatcher;
    private String token = "";
    private int total;
    private int started;
    private int timedOut;
    private int activeHttp;
    private boolean paused;

    public SearchSession(Runnable onChanged) {
        this.onChanged = onChanged;
    }

    public void start(Map<String, Boolean> sources, Dispatcher dispatch) {
        clear();
        pending.putAll(sources);
        dispatcher = dispatch;
        total = pending.size();
        if (total > 0) begin();
    }

    public void clear() {
        stopRequests();
        pending.clear();
        dispatcher = null;
        total = started = timedOut = 0;
        paused = false;
    }

    public void pause() {
        if (token.isEmpty()) return;
        stopRequests();
        paused = !pending.isEmpty();
    }

    public void resume() {
        if (!paused) return;
        paused = false;
        started = finished();
        begin();
    }

    public boolean accept(String sourceKey, String resultToken) {
        if (token.isEmpty() || !token.equals(resultToken) || !active.containsKey(sourceKey)) return false;
        settle(sourceKey);
        return true;
    }

    public int total() { return total; }
    public int pending() { return pending.size(); }
    public int started() { return started; }
    public int timedOut() { return timedOut; }
    public int finished() { return total - pending(); }
    public boolean isPaused() { return paused; }

    private void begin() {
        token = String.valueOf(NEXT_TOKEN.incrementAndGet());
        for (Map.Entry<String, Boolean> entry : pending.entrySet()) {
            (entry.getValue() ? scriptQueue : httpQueue).addLast(entry.getKey());
        }
        handler.post(pump);
    }

    private void runPump() {
        if (token.isEmpty()) return;
        submit(httpQueue, HTTP_WORKERS, HTTP_LIMIT - activeHttp);
        submit(scriptQueue, SCRIPT_WORKERS, SCRIPT_LIMIT - (active.size() - activeHttp));
        onChanged.run();
        if (!httpQueue.isEmpty() || !scriptQueue.isEmpty()) handler.postDelayed(pump, BUSY_RETRY_MS);
    }

    private void submit(ArrayDeque<String> queue, ThreadPoolExecutor executor, int capacity) {
        while (capacity-- > 0 && !queue.isEmpty()) {
            String sourceKey = queue.peekFirst();
            String requestToken = token;
            Dispatcher dispatch = dispatcher;
            Request request = new Request();
            request.worker = new FutureTask<>(() -> {
                try {
                    dispatch.search(sourceKey, requestToken, request);
                } catch (Throwable error) {
                    LOG.e("搜索源执行失败：" + sourceKey, error);
                    handler.post(() -> {
                        if (accept(sourceKey, requestToken)) onChanged.run();
                    });
                }
            }, null);
            try {
                executor.execute(request.worker);
            } catch (RejectedExecutionException busy) {
                return;
            }
            active.put(sourceKey, request);
            if (queue == httpQueue) activeHttp++;
            queue.removeFirst();
            started++;
            handler.postDelayed(() -> timeout(sourceKey, requestToken, request), SOURCE_TIMEOUT_MS);
        }
    }

    private void timeout(String key, String requestToken, Request request) {
        if (!token.equals(requestToken) || active.get(key) != request) return;
        timedOut++;
        request.stop();
        settle(key);
        onChanged.run();
    }

    private void settle(String key) {
        if (!pending.remove(key)) activeHttp--;
        active.remove(key);
        if (pending.isEmpty()) {
            stopRequests();
        } else {
            handler.removeCallbacks(pump);
            handler.post(pump);
        }
    }

    private void stopRequests() {
        token = "";
        handler.removeCallbacksAndMessages(null);
        for (Request request : active.values()) request.stop();
        active.clear();
        activeHttp = 0;
        httpQueue.clear();
        scriptQueue.clear();
    }

    private static ThreadPoolExecutor workers(int maximum) {
        return new ThreadPoolExecutor(0, maximum, 30L, TimeUnit.SECONDS, new SynchronousQueue<>());
    }
}
