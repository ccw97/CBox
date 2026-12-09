package com.github.tvbox.osc.finder;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * S2 播放期采样器（设计文档 08 §10.7）。
 *
 * <p>复用工程已有能力，不引入新依赖：{@code VideoView.getTcpSpeed()}（B/s）、
 * {@code getBufferedPercentage()}、{@code onPlayStateChanged}。
 * 每秒采一次，窗口默认 30 秒，交给纯 JDK 的 {@link PlaybackQuality#aggregate}
 * 得出「已发生」的结论。
 *
 * <p>★ 起播缓冲与播放中卡顿分开记：首次进入 PLAYING 之前的等待算
 * {@code startupBufferMs}，之后每次进入 BUFFERING 才算 rebuffer。
 * 用户实测的「缓冲一下然后一直流畅」因此会被判 GOOD，而不是假阳性的「会卡顿」。
 *
 * <p>耗时一律用 {@link System#nanoTime()} 单调时钟，不用挂钟（避免 NTP 校时量出负值）。
 */
public final class PlaybackQualityMonitor {

    // 与 xyz.doikki.videoplayer.player.VideoView 的状态常量保持一致；
    // 这里用字面量是为了让本类不依赖具体播放器实现。
    public static final int STATE_ERROR = -1;
    public static final int STATE_IDLE = 0;
    public static final int STATE_PREPARING = 1;
    public static final int STATE_PLAYING = 3;
    public static final int STATE_PLAYBACK_COMPLETED = 5;

    private static final long INTERVAL_MS = 1000L;

    public interface Source {
        long tcpSpeedBps();
        int bufferedPercent();
        boolean isBuffering();
    }

    public interface Callback {
        void onFinished(PlaybackQuality quality);
    }

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Source mSource;
    private final Callback mCallback;
    private final long mWindowMs;
    private final String mSourceId;
    private final String mUrl;
    private final List<PlaybackQuality.Sample> mSamples = new ArrayList<PlaybackQuality.Sample>();

    private boolean mStarted;
    private boolean mFinished;
    private long mPrepareAt = -1;
    private long mFirstPlayAt = -1;
    private long mStartupBufferMs = -1;

    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            if (mFinished || !mStarted) return;
            long bw = 0;
            int buffered = 0;
            boolean buffering = false;
            try {
                bw = mSource.tcpSpeedBps();
                buffered = mSource.bufferedPercent();
                buffering = mSource.isBuffering();
            } catch (Throwable ignored) {
                // 播放器可能尚未初始化；留一个空样本，不让观测影响播放
            }
            mSamples.add(new PlaybackQuality.Sample(now(), bw, buffered, buffering));
            if (now() - mFirstPlayAt >= mWindowMs) {
                finish();
                return;
            }
            mHandler.postDelayed(mTick, INTERVAL_MS);
        }
    };

    public PlaybackQualityMonitor(Source source, Callback callback, long windowMs,
                                  String sourceId, String url) {
        mSource = source;
        mCallback = callback;
        mWindowMs = windowMs > 0 ? windowMs : 30_000L;
        mSourceId = sourceId == null ? "" : sourceId;
        mUrl = url == null ? "" : url;
    }

    static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    public void onPlayStateChanged(int state) {
        if (mFinished) return;
        if (state == STATE_PREPARING && mPrepareAt < 0) {
            mPrepareAt = now();
        }
        if (state == STATE_PLAYING && mFirstPlayAt < 0) {
            mFirstPlayAt = now();
            mStartupBufferMs = mPrepareAt >= 0 ? Math.max(0L, mFirstPlayAt - mPrepareAt) : 0L;
            mStarted = true;
            mHandler.postDelayed(mTick, INTERVAL_MS);
        }
        if (state == STATE_ERROR || state == STATE_IDLE || state == STATE_PLAYBACK_COMPLETED) {
            // 播放提前结束：样本可能不足，aggregate 会给 UNKNOWN，不编造结论
            finish();
        }
    }

    /** 换集 / 页面销毁：只取消采样，不给结论。 */
    public void stop() {
        if (mFinished) return;
        mFinished = true;
        mHandler.removeCallbacks(mTick);
    }

    private void finish() {
        if (mFinished) return;
        mFinished = true;
        mHandler.removeCallbacks(mTick);
        PlaybackQuality q = PlaybackQuality.aggregate(mSamples, INTERVAL_MS, mStartupBufferMs,
                mFirstPlayAt >= 0 ? now() - mFirstPlayAt : 0L);
        q.sourceId = mSourceId;
        q.url = mUrl;
        q.finishedAt = System.currentTimeMillis();
        if (mCallback != null) mCallback.onFinished(q);
    }
}
