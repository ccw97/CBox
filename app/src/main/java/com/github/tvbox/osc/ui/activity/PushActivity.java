package com.github.tvbox.osc.ui.activity;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.widget.TextView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.receiver.PushReceiver;
import com.github.tvbox.osc.server.LanRemote;
import com.github.tvbox.osc.server.LanRemoteDialog;

public class PushActivity extends BaseActivity {
    private boolean prompted;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_push;
    }

    @Override
    protected void init() {
        findViewById(R.id.pushMobile).setOnClickListener(v -> LanRemoteDialog.open(this));
        findViewById(R.id.pushLocal).setOnClickListener(v -> {
            ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager == null) return;
            ClipData clip = manager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            CharSequence text = clip.getItemAt(0).coerceToText(this);
            if (text != null) PushReceiver.send(this, text.toString().trim());
        });
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) return;
        TextView mobile = findViewById(R.id.pushMobile);
        boolean connected = LanRemote.get().isActive();
        mobile.setText(connected ? "管理手机连接" : "扫码连接手机");
        if (!prompted) {
            prompted = true;
            mobile.requestFocus();
            if (!connected) LanRemoteDialog.open(this);
        }
    }
}
