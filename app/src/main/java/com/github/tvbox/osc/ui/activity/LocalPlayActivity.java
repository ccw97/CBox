package com.github.tvbox.osc.ui.activity;

import android.widget.SeekBar;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.PlayerHelper;

import xyz.doikki.videoplayer.player.VideoView;

/**
 * 本地缓存文件播放。
 *
 * <p>A 原本没有独立的播放 Activity（点播走 DetailActivity 内的 PlayFragment，
 * 直播走 LivePlayActivity），这里为「播放已下载的本地文件」单独开一个轻量页，
 * 复用 A 的 {@code PlayerHelper} 播放器配置与 {@code VideoView}。
 */
public class LocalPlayActivity extends BaseActivity {

    private VideoView mVideoView;
    private TextView tvTitle;
    private TextView tvError;
    private String playUrl;
    private SeekBar seekBar;
    private boolean dragging;
    private View retryButton;
    private int retryPosition;
    private boolean pendingSeek;
    private final Runnable refreshPosition = new Runnable() {
        @Override public void run() {
            long duration = mVideoView.getDuration();
            if (!dragging && duration > 0) {
                seekBar.setEnabled(true);
                if (!pendingSeek) retryPosition = (int) Math.min(Integer.MAX_VALUE, mVideoView.getCurrentPosition());
                seekBar.setProgress((int) (mVideoView.getCurrentPosition() * 1000d / duration));
            }
            seekBar.postDelayed(this, 1000);
        }
    };
    private com.github.tvbox.osc.download.OfflineMedia media;
    private com.github.tvbox.osc.player.PlaybackWaitIndicator waitIndicator;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_local_play;
    }

    @Override
    protected void init() {
        mVideoView = findViewById(R.id.mVideoView);
        tvTitle = findViewById(R.id.tvTitle);
        tvError = findViewById(R.id.tvError);
        retryButton = findViewById(R.id.cachePlaybackRetry);
        retryButton.setOnClickListener(v -> {
            retryButton.setVisibility(View.GONE);
            tvError.setVisibility(View.GONE);
            mVideoView.skipPositionWhenPlay(retryPosition);
            mVideoView.replay(false);
        });

        String title = getIntent() != null ? getIntent().getStringExtra("title") : null;
        playUrl = getIntent() != null ? getIntent().getStringExtra("url") : null;
        if (!TextUtils.isEmpty(title)) tvTitle.setText(title);

        PlayerHelper.updateCfg(mVideoView);
        String taskId = getIntent().getStringExtra("taskId");
        if (taskId != null) {
            for (com.github.tvbox.osc.bean.CacheTask task : com.github.tvbox.osc.download.DownloadManager.getInstance().getTasks()) {
                if (!taskId.equals(task.id) || task.mediaUrl == null) continue;
                try {
                    media = com.github.tvbox.osc.download.OfflineMedia.acquire(task);
                    mVideoView.setPlayerFactory(media.playerFactory());
                    playUrl = task.mediaUrl;
                    LOG.i("缓存播放: " + task.id + " 状态=" + task.state + " 下载=" + task.downloadedPercent + "%");
                } catch (java.io.IOException e) {
                    showError(e.getMessage());
                    return;
                }
                break;
            }
        }
        if (TextUtils.isEmpty(playUrl)) {
            showError("播放地址为空");
            return;
        }
        waitIndicator = new com.github.tvbox.osc.player.PlaybackWaitIndicator(mVideoView, tvError);
        mVideoView.setOnStateChangeListener(new VideoView.SimpleOnStateChangeListener() {
            @Override
            public void onPlayStateChanged(int playState) {
                waitIndicator.state(playState);
                if (playState == VideoView.STATE_PLAYING || playState == VideoView.STATE_BUFFERED) {
                    pendingSeek = false;
                    if (media != null) LOG.i("缓存播放: 正在播放");
                }
                if (playState == VideoView.STATE_ERROR) {
                    showError(media == null ? "播放失败，文件可能已损坏" : "未能读取此位置，请检查网络后重试");
                    if (media != null) {
                        retryButton.setVisibility(View.VISIBLE);
                        retryButton.requestFocus();
                    }
                }
            }
        });
        if (media != null) initSeekBar();
        mVideoView.setUrl(playUrl);
        mVideoView.start();
    }

    private void showError(String msg) {
        tvError.setText(msg);
        tvError.setVisibility(View.VISIBLE);
    }

    private void initSeekBar() {
        seekBar = findViewById(R.id.cacheSeekBar);
        seekBar.setVisibility(View.VISIBLE);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                seek(bar);
            }
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && !dragging) seek(bar);
            }
            private void seek(SeekBar bar) {
                long duration = mVideoView.getDuration();
                if (duration > 0) mVideoView.seekTo((long) (bar.getProgress() / 1000d * duration));
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (seekBar != null) seekBar.post(refreshPosition);
        if (mVideoView != null) mVideoView.resume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (seekBar != null) seekBar.removeCallbacks(refreshPosition);
        if (mVideoView != null) mVideoView.pause();
    }

    @Override
    protected void onDestroy() {
        if (mVideoView != null) {
            mVideoView.release();
            mVideoView = null;
        }
        if (waitIndicator != null) waitIndicator.stop();
        if (media != null) media.release();
        super.onDestroy();
    }
}