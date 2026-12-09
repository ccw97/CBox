package com.github.tvbox.osc.server;

import android.app.Activity;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.ui.dialog.BaseDialog;
import com.github.tvbox.osc.ui.tv.QRCodeGen;

import java.io.IOException;

public final class LanRemoteDialog extends BaseDialog implements LanRemote.PairingView {
    private final LanRemote remote = LanRemote.get();
    private final TextView instructions;
    private final TextView confirm;
    private final TextView back;
    private final ImageView qr;

    public static void open(Activity activity) {
        LanRemoteDialog dialog = new LanRemoteDialog(activity);
        dialog.show();
        if (!dialog.isShowing()) return;
        DisplayMetrics display = activity.getResources().getDisplayMetrics();
        dialog.getWindow().setLayout(
                Math.min(Math.round(530 * display.density), Math.round(display.widthPixels * .92f)),
                Math.min(Math.round(380 * display.density), Math.round(display.heightPixels * .88f)));
        dialog.configure(activity);
        dialog.back.requestFocus();
    }

    private LanRemoteDialog(Activity activity) {
        super(activity);
        setContentView(R.layout.dialog_lab);
        setCanceledOnTouchOutside(false);
        ((TextView) findViewById(R.id.labDialogTitle)).setText("手机连接");
        instructions = findViewById(R.id.labDialogInstructions);
        confirm = findViewById(R.id.labDialogConfirm);
        back = findViewById(R.id.labDialogBack);
        qr = findViewById(R.id.labDialogRemoteQr);
        back.setText("关闭");
        back.setOnClickListener(view -> dismiss());
        setOnDismissListener(dialog -> remote.closePairing(this));
    }

    private void configure(Activity activity) {
        if (remote.isActive()) {
            instructions.setText("手机已连接到这台 CBox。关闭此窗口继续操作，或在这里断开。");
            confirm.setText("断开连接");
            confirm.setVisibility(View.VISIBLE);
            confirm.setOnClickListener(view -> { remote.stop(); dismiss(); });
            return;
        }
        try {
            String url = remote.start(activity, getWindow(), this);
            qr.setImageBitmap(QRCodeGen.generateBitmap(url, 512, 512, 4));
            qr.setVisibility(View.VISIBLE);
            instructions.setText("手机和电视连到同一家庭网络。扫码后核对验证码，再在电视允许连接。"
                    + "配对后可返回首页，继续遥控或输入。"
                    + "\n也可在手机浏览器输入配对地址：\n" + url);
            back.setText("拒绝或取消");
        } catch (IOException error) {
            instructions.setText("无法开启手机遥控。请确认电视已连接家庭 Wi-Fi 或网线，再重新打开。");
        }
    }

    @Override public void waiting(String code) {
        qr.setVisibility(View.GONE);
        instructions.setText("请核对手机网页显示的验证码：\n" + code + "\n一致时，在电视选择「允许连接」。");
        confirm.setText("允许连接");
        confirm.setVisibility(View.VISIBLE);
        confirm.setOnClickListener(view -> {
            if (remote.approve(this)) {
                Toast.makeText(getContext(), "手机已连接", Toast.LENGTH_SHORT).show();
                dismiss();
            }
        });
    }

    @Override public void expired() {
        qr.setVisibility(View.GONE);
        confirm.setVisibility(View.GONE);
        back.setText("关闭");
        instructions.setText("配对已结束。关闭此窗口后可重新开启。");
    }
}
