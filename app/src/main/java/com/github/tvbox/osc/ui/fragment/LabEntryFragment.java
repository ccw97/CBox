package com.github.tvbox.osc.ui.fragment;

import android.content.Intent;
import android.view.View;
import android.widget.TextView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.finder.DeepScanManager;
import com.github.tvbox.osc.finder.DisclaimerText;
import com.github.tvbox.osc.finder.ScanReport;
import com.github.tvbox.osc.ui.activity.FinderActivity;

/**
 * 设置页「源实验室」分组（方案 6.2）。
 *
 * <p>本页是入口而非主界面：显示上次扫描摘要与常驻免责，按 OK 进入
 * {@link FinderActivity}（按 6.3 线框实现的三区主界面）。
 * 这样 6.3 的扫描逻辑只有一份实现，不会在 Fragment 与 Activity 之间漂移。
 *
 * <p>焦点：进入按钮默认聚焦，TV 遥控器按 OK 即可进入；左右键由
 * {@code SettingActivity} 的左侧菜单统一管理，不在此处拦截。
 */
public class LabEntryFragment extends BaseLazyFragment {

    public static LabEntryFragment newInstance() {
        return new LabEntryFragment();
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.fragment_lab_entry;
    }

    @Override
    protected void init() {
        TextView lastScan = rootView.findViewById(R.id.tvLabLastScan);
        ScanReport report = DeepScanManager.get(mActivity).lastReport();
        lastScan.setText(report == null
                ? "上次扫描：暂无记录"
                : "上次扫描：" + report.brief());

        TextView disclaimer = rootView.findViewById(R.id.tvLabEntryDisclaimer);
        disclaimer.setText(DisclaimerText.PERSISTENT);

        View enter = rootView.findViewById(R.id.btnEnterLab);
        enter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mActivity != null) {
                    startActivity(new Intent(mActivity, FinderActivity.class));
                }
            }
        });
        enter.setFocusable(true);
        enter.setFocusableInTouchMode(true);
        enter.requestFocus();
    }

    /** 从主界面返回时刷新摘要（ViewPager 里的 Fragment 不会重新走 init）。 */
    @Override
    public void onResume() {
        super.onResume();
        if (rootView == null || mActivity == null) {
            return;
        }
        TextView lastScan = rootView.findViewById(R.id.tvLabLastScan);
        ScanReport report = DeepScanManager.get(mActivity).lastReport();
        lastScan.setText(report == null
                ? "上次扫描：暂无记录"
                : "上次扫描：" + report.brief());
    }
}
