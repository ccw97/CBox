package com.github.tvbox.osc.finder;

/**
 * 界面免责提示文案（FR-13，决策 6）。
 *
 * <p>TV 上不做长法律文本：首次进入用一个可确认对话框，之后结果页常驻一行小字。
 * 「常驻」是刻意的——一次性点掉的提示在电视上等于没有。
 */
public final class DisclaimerText {

    public static final String FIRST_RUN =
            "本功能仅对你提供的订阅地址做连通性、格式与可用性检测，"
                    + "不提供、不存储、不判断任何影视内容的授权状态。\n\n"
                    + "检测结果取决于当时的网络与源站状况，仅供参考。"
                    + "配置中的爬虫站会在使用时从远程下载并执行代码，请仅添加你信任的来源。\n\n"
                    + "请遵守所在地法律法规，自行承担使用后果。";

    public static final String PERSISTENT =
            "仅做协议检测，不判断内容授权；结果受网络波动影响，请仅使用信任的来源";

    private DisclaimerText() {
    }
}
