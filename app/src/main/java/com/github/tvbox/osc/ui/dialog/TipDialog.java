package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.content.DialogInterface;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;

import org.jetbrains.annotations.NotNull;

public class TipDialog extends BaseDialog {

    public TipDialog(@NonNull @NotNull Context context, String tip, String left, String right, OnListener listener) {
        super(context);
        setContentView(R.layout.dialog_tip);
        setCanceledOnTouchOutside(false);
        TextView tipInfo = findViewById(R.id.tipInfo);
        TextView leftBtn = findViewById(R.id.leftBtn);
        TextView rightBtn = findViewById(R.id.rightBtn);
        tipInfo.setText(tip);
        leftBtn.setText(left);
        rightBtn.setText(right);

        /*
         * ★ 跨版本兜底（真机·Android 12 暴露）：XML 里 ScrollView 的
         * android:maxHeight 在部分系统版本（实测 API 31）对 ScrollView 测量无效，
         * 长文案仍会把按钮挤出可视区——上一台 API 28 上"看起来修好了"是假象。
         * 这里在布局完成后用代码按实际屏幕高度封顶，只缩不放：
         *   - 短文案（测量高度未超上限）保持 wrap_content，不影响其他弹窗紧凑外观；
         *   - 长文案封顶后 ScrollView 内部滚动，按钮始终留在可视区。
         * 上限取屏幕高度 45%，并再夹一个 220dp 绝对上限，双保险。
         */
        final ScrollView scrollTip = findViewById(R.id.scrollTip);
        scrollTip.post(new Runnable() {
            @Override
            public void run() {
                DisplayMetrics dm = new DisplayMetrics();
                getWindow().getWindowManager().getDefaultDisplay().getMetrics(dm);
                int capDp = Math.min((int) (dm.heightPixels / dm.density * 0.45f), 220);
                int capPx = (int) (capDp * dm.density + 0.5f);
                ViewGroup.LayoutParams lp = scrollTip.getLayoutParams();
                if (lp != null && scrollTip.getHeight() > capPx) {
                    lp.height = capPx;
                    scrollTip.setLayoutParams(lp);
                }
            }
        });
        leftBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 确认对话框的标准行为：点按钮先关掉自己，再执行回调。
                // 否则对话框会一直盖在界面上（FinderActivity「使用」、
                // ConfigManageActivity「删除」都依赖它自动关闭）。
                // 先 dismiss 再回调：即使回调里导航到别的页面，本框也已消失。
                // HomeActivity 另有一次显式 dismiss，受 isShowing() 守卫，重复调用安全。
                dismiss();
                listener.left();
            }
        });
        rightBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
                listener.right();
            }
        });
        setOnCancelListener(new OnCancelListener() {
            @Override
            public void onCancel(DialogInterface dialog) {
                listener.cancel();
            }
        });
    }

    public interface OnListener {
        void left();

        void right();

        void cancel();
    }
}
