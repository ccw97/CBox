package com.github.tvbox.osc.finder;

import com.github.tvbox.osc.bean.ConfigBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.util.ConfigManager;

import org.greenrobot.eventbus.EventBus;

import java.util.List;

/**
 * 把源实验室扫描产物登记为一条本机配置，并在用户确认后设为当前首页源。
 *
 * <p>★ 与 {@code AutoSourceManager.ensureMergedConfig()} 的关键区别：
 * 自动获取维护 {@link LocalSourceStore#MERGED_URL}（每 1 小时后台刷新重写），
 * 源实验室维护独立的 {@link LocalSourceStore#LAB_URL}。两者分开后，
 * 「应用此结果」不会被后台自动合并悄悄覆盖。
 *
 * <p>★ 缓存问题已就地核实：{@code ApiConfig.loadConfig()} 里
 * {@code builtIn = apiUrl.startsWith("assets://") || LocalSourceStore.isLocal(apiUrl)}，
 * <b>local:// 不写配置缓存</b>（{@code :206-208}），所以重复扫描后
 * 不需要像 v0.2 设想的那样删 MD5 缓存文件；只要显式重启首页即可读新内容。
 */
public final class LocalConfigInstaller {

    private LocalConfigInstaller() {
    }

    public static ConfigBean ensureVerified(boolean stableOnly) {
        String url = stableOnly ? LocalSourceStore.STABLE_URL : LocalSourceStore.VERIFIED_URL;
        ConfigBean bean = ConfigManager.findConfigByUrl(url);
        if (bean != null) return bean;
        bean = new ConfigBean(stableOnly ? "源实验室近期稳定精选" : "源实验室实播精选", url);
        bean.autoSource = true;
        List<ConfigBean> configs = ConfigManager.getConfigs();
        configs.add(0, bean);
        ConfigManager.saveConfigs(configs);
        return bean;
    }

    /** 配置列表里没有源实验室产物就加一条并排到最前；有则保持用户启停状态。 */
    public static ConfigBean ensureLab() {
        ConfigBean bean = ConfigManager.findConfigByUrl(LocalSourceStore.LAB_URL);
        if (bean == null) {
            bean = new ConfigBean(LocalSourceStore.LAB_NAME, LocalSourceStore.LAB_URL);
            bean.autoSource = true;
            List<ConfigBean> configs = ConfigManager.getConfigs();
            configs.add(0, bean);
            ConfigManager.saveConfigs(configs);
            return bean;
        }
        List<ConfigBean> configs = ConfigManager.getConfigs();
        for (int i = 0; i < configs.size(); i++) {
            ConfigBean exist = configs.get(i);
            if (exist != null && bean.id.equals(exist.id)) {
                if (i > 0) {
                    configs.remove(i);
                    configs.add(0, exist);
                    ConfigManager.saveConfigs(configs);
                }
                return exist;
            }
        }
        return bean;
    }

    /** 应用：设为当前配置并通知首页重载。URL 固定，必须显式发事件才会刷新。 */
    public static void apply(ConfigBean bean) {
        if (bean == null) {
            return;
        }
        bean.enabled = true;
        bean.autoSource = true;
        ConfigManager.updateConfig(bean);
        ConfigManager.setHomeConfigId(bean.id);
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_HOME_SOURCE_CHANGE));
    }
}
