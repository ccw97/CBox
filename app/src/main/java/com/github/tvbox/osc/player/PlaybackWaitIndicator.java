package com.github.tvbox.osc.player;

import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import xyz.doikki.videoplayer.player.VideoView;

/** Uses only the current player's local buffer measurements. */
public final class PlaybackWaitIndicator implements Runnable {
    private final VideoView video;
    private final TextView text;
    private int state;
    private long start, previousTime, previousBuffer;
    private int increasing;
    private long recentGrowth, recentElapsed;
    private String lastText;

    public PlaybackWaitIndicator(VideoView video, TextView text) {
        this.video = video;
        this.text = text;
    }

    public void state(int next) {
        if (next == state && lastText != null) return;
        stop();
        if (next != VideoView.STATE_PREPARING && next != VideoView.STATE_BUFFERING) return;
        state = next;
        start = SystemClock.elapsedRealtime();
        previousBuffer = -1;
        run();
    }

    public void stop() {
        text.removeCallbacks(this);
        if (lastText != null && lastText.contentEquals(text.getText())) text.setVisibility(View.GONE);
        lastText = null;
        resetTrend();
        state = VideoView.STATE_IDLE;
    }

    @Override public void run() {
        if (video.getCurrentPlayState() != state) { stop(); return; }
        long now = SystemClock.elapsedRealtime();
        long buffer = video.getBufferedDurationMs();
        long target = video.getWaitThresholdMs(state == VideoView.STATE_BUFFERING);
        long delta = buffer - previousBuffer;
        long interval = now - previousTime;
        if (previousBuffer >= 0 && delta > 0 && interval >= 500 && interval <= 2500) {
            recentGrowth = increasing == 0 ? delta : (recentGrowth + delta) / 2;
            recentElapsed = increasing == 0 ? interval : (recentElapsed + interval) / 2;
            increasing = Math.min(2, increasing + 1);
        } else {
            resetTrend();
        }
        int eta = estimate(target, buffer, recentGrowth, recentElapsed, increasing);
        String stage = state == VideoView.STATE_BUFFERING ? "正在缓冲" : "正在加载视频";
        lastText = stage + " · 已等待 " + (now - start) / 1000 + " 秒"
                + (buffer >= 1000 ? " · 已缓冲 " + buffer / 1000 + " 秒" : "")
                + (eta > 0 ? " · 预计约 " + eta + " 秒可播放" : " · 暂无法估算播放时间");
        text.setText(lastText);
        text.setVisibility(View.VISIBLE);
        previousTime = now;
        previousBuffer = buffer;
        text.postDelayed(this, 1000);
    }

    private void resetTrend() {
        increasing = 0;
        recentGrowth = 0;
        recentElapsed = 0;
    }

    static int estimate(long target, long buffer, long growth, long elapsed, int samples) {
        if (target <= buffer || buffer < 0 || growth <= 0 || elapsed < 500 || elapsed > 2500 || samples < 2) return -1;
        double seconds = (target - buffer) * (double) elapsed / (growth * 1000d);
        return seconds <= 60 ? Math.max(1, (int) Math.ceil(seconds)) : -1;
    }
}
