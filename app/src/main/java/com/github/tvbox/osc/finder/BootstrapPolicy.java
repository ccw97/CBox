package com.github.tvbox.osc.finder;

/**
 * 启动场景策略（用户 2026-11-17 拍板）。
 *
 * <p>规则：**首次打开 App / 本地配置为空 / 离线** 三种场景采用「自动获取」兜底；
 * 其余场景保持既有的 1 小时后台刷新节奏；深度扫描始终由用户主动在源实验室发起。
 *
 * <p>为什么这样分：自动获取是后台静默、轻量（3 线程 / 40 候选）、带离线缓存的发现层，
 * 适合在用户还没有可用配置时先把一份能用的配置交出去；源实验室是重校验
 * （五层判据 + 直播抽测 + 依赖本地化，桌面实测 86.1s），必须由用户主动触发。
 *
 * <p>★ 离线的诚实处理：断网时内置索引里的 https 种子同样不可达，
 * 因此有缓存就直接用缓存合并（不发网络请求），无缓存则不假装有结果——
 * 此时只能等用户联网或手动填写配置地址。
 *
 * <p>纯 JDK 实现，不依赖 android.*，便于单元测试；网络可用性由调用方
 * （{@code AutoSourceManager}）通过 {@code LocalIPAddress.isNetworkAvailable()} 传入。
 */
public final class BootstrapPolicy {

    public enum Reason {
        FIRST_RUN("首次打开"),
        NO_LOCAL_CONFIG("本地配置为空"),
        OFFLINE("离线，使用本地缓存"),
        OFFLINE_NO_CACHE("离线且无缓存，等待联网或手动配置"),
        NORMAL("已有配置，按既有节奏刷新");

        private final String label;

        Reason(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public static final class Decision {
        /** 是否立即排一次自动获取刷新（true 覆盖 1 小时间隔）。 */
        public final boolean refreshNow;
        /** 是否允许在线发现通道（GitHub / 索引站 / GitLab / Gitee）。 */
        public final boolean onlineDiscovery;
        /** 是否直接用本地缓存合并出配置，不发起网络请求。 */
        public final boolean preferCache;
        public final Reason reason;

        Decision(boolean refreshNow, boolean onlineDiscovery,
                 boolean preferCache, Reason reason) {
            this.refreshNow = refreshNow;
            this.onlineDiscovery = onlineDiscovery;
            this.preferCache = preferCache;
            this.reason = reason;
        }

        public String describe() {
            return reason.label() + " → "
                    + (preferCache ? "用本地缓存合并"
                    : refreshNow ? (onlineDiscovery ? "立即自动获取（含在线发现）" : "立即自动获取（仅内置索引）")
                    : "保持既有刷新节奏");
        }
    }

    private BootstrapPolicy() {
    }

    /**
     * @param firstRun         从未成功跑过一次「发现 + 验证」
     * @param noLocalConfig    本地没有可用兜底（既无缓存源也无已生成的本地产物）
     * @param online           设备当前是否有可用网络
     * @param hasCachedSources 是否有本地缓存的可用源或已存在的本地产物
     */
    public static Decision decide(boolean firstRun, boolean noLocalConfig,
                                  boolean online, boolean hasCachedSources) {
        if (!online) {
            return hasCachedSources
                    ? new Decision(false, false, true, Reason.OFFLINE)
                    : new Decision(false, false, false, Reason.OFFLINE_NO_CACHE);
        }
        if (firstRun) {
            return new Decision(true, true, false, Reason.FIRST_RUN);
        }
        if (noLocalConfig) {
            return new Decision(true, true, false, Reason.NO_LOCAL_CONFIG);
        }
        return new Decision(false, true, false, Reason.NORMAL);
    }
}
