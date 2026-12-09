package com.github.tvbox.osc.finder;

/**
 * 深度扫描参数（方案 FR-01~FR-06 / FR-14 / 0-B 决策 3、5、6）。
 *
 * <p>默认值对齐桌面 GUI（{@code tvbox_gui.py:1681-1689}）：点播 8 / 直播 4 /
 * 时效 45 天 / 自包含开 / 快速关 / 动态发现开。
 * <b>唯一有意的差异是 {@link #selfContained} 默认关</b>——见下方 R-16 说明。
 *
 * <p>★ R-16 已就地查清（{@code ApiConfig.java:387-415}）：{@code local://} 分支
 * 直接读文件后返回，<b>不经过 {@code fixContentPath()}</b>，因此配置里的
 * {@code ./assets/xxx.jar} 会原样进入 {@code parseJson()}，再由 {@code loadJar()}
 * 当成 URL 请求 → 必然是坏地址。所以「依赖本地化」不能写成相对路径：
 * <ul>
 *   <li>默认关闭：产物内 jar / api / ext 全为绝对 URL，{@code local://} 直接可用；</li>
 *   <li>开启时：依赖引用改写成 {@code http://127.0.0.1:9978/lab/assets/<name>}，
 *       由 {@code RemoteServer} 新增的受控端点提供（见 {@link LabAssetPath}）。</li>
 * </ul>
 *
 * <p>TV 遥控器交互：数值参数每次增减 1，布尔参数每次切换开关状态。
 *
 * <p>纯 JDK 实现，不依赖 android.* / Gson，便于环境补齐前单测。
 */
public final class ScanOptions {

    /** python flavor 才会打进包里的类；用它做运行时 flavor 探测，比 BuildConfig.FLAVOR 稳。 */
    public static final String PYTHON_LOADER_CLASS = "com.undcover.freedom.pyramid.PythonLoader";

    public static final String KEY_VOD_LIMIT = "vodLimit";
    public static final String KEY_LIVE_LIMIT = "liveLimit";
    public static final String KEY_AGE_DAYS = "ageDays";
    public static final String KEY_SELF_CONTAINED = "selfContained";
    public static final String KEY_FAST = "fast";
    public static final String KEY_DISCOVER = "discover";

    public static final String[] KEYS = {
            KEY_VOD_LIMIT, KEY_LIVE_LIMIT, KEY_AGE_DAYS,
            KEY_SELF_CONTAINED, KEY_FAST, KEY_DISCOVER};

    private static final int MAX_VOD_LIMIT = 32;
    private static final int MAX_LIVE_LIMIT = 16;
    private static final int MAX_AGE_DAYS = 180;

    /** 点播取前 N，0 = 不限。 */
    public int vodLimit = 8;
    /** 直播取前 N，0 = 不限。决策 5：直播采集进第一版。 */
    public int liveLimit = 4;
    /** 新鲜度上限天数，0 = 不限。 */
    public int maxAgeDays = 45;
    /** 依赖本地化。默认 false，理由见类注释 R-16。 */
    public boolean selfContained = false;
    /** 快速模式：跳过直播抽样测流。 */
    public boolean fast = false;
    /** 从聚合 README 动态发现新候选。 */
    public boolean discover = true;
    /** 每个直播源抽样频道数（桌面 {@code SAMPLE_CHANNELS=10}）。fast 时置 0。 */
    public int sampleChannels = 10;
    /** 当前 flavor 能否执行 .py 站点（FR-14）。 */
    public boolean pythonCapable = false;

    /** 运行时探测 python flavor：{@code PythonLoader} 只在 {@code app/src/python/java} 下。 */
    public static boolean detectPythonCapable() {
        try {
            Class.forName(PYTHON_LOADER_CLASS);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static ScanOptions defaults() {
        ScanOptions o = new ScanOptions();
        o.pythonCapable = detectPythonCapable();
        return o;
    }

    /** 供测试注入固定值，避免依赖运行环境。 */
    public static ScanOptions forTest(boolean pythonCapable) {
        ScanOptions o = new ScanOptions();
        o.pythonCapable = pythonCapable;
        return o;
    }

    /** 增加 1 或切换开关，返回参数的新文案。 */
    public String cycle(String key) {
        return step(key, 1);
    }

    /** 减少 1 或切换开关，返回参数的新文案。 */
    public String cycleBack(String key) {
        return step(key, -1);
    }

    private String step(String key, int delta) {
        if (KEY_VOD_LIMIT.equals(key)) {
            vodLimit = stepWithinRange(vodLimit, delta, MAX_VOD_LIMIT);
        } else if (KEY_LIVE_LIMIT.equals(key)) {
            liveLimit = stepWithinRange(liveLimit, delta, MAX_LIVE_LIMIT);
        } else if (KEY_AGE_DAYS.equals(key)) {
            maxAgeDays = stepWithinRange(maxAgeDays, delta, MAX_AGE_DAYS);
        } else if (KEY_SELF_CONTAINED.equals(key)) {
            // 布尔开关只有两态，前进/后退都是翻转
            selfContained = !selfContained;
        } else if (KEY_FAST.equals(key)) {
            fast = !fast;
        } else if (KEY_DISCOVER.equals(key)) {
            discover = !discover;
        }
        syncSampleChannels();
        return label(key);
    }

    public String label(String key) {
        if (KEY_VOD_LIMIT.equals(key)) {
            return "点播上限 " + limitText(vodLimit);
        }
        if (KEY_LIVE_LIMIT.equals(key)) {
            return "直播上限 " + limitText(liveLimit);
        }
        if (KEY_AGE_DAYS.equals(key)) {
            return "时效 " + (maxAgeDays == 0 ? "不限" : maxAgeDays + " 天");
        }
        if (KEY_SELF_CONTAINED.equals(key)) {
            return "依赖本地化 " + onOff(selfContained);
        }
        if (KEY_FAST.equals(key)) {
            return "快速模式 " + onOff(fast);
        }
        if (KEY_DISCOVER.equals(key)) {
            return "动态发现 " + onOff(discover);
        }
        return "";
    }

    /** 结果页顶部一行状态文案。 */
    public String summary() {
        return "点播 " + limitText(vodLimit) + " · 直播 " + limitText(liveLimit)
                + " · 时效 " + (maxAgeDays == 0 ? "不限" : maxAgeDays + "天")
                + " · 抽样 " + sampleChannels + " 条/源"
                + " · " + (pythonCapable ? "python flavor" : "java flavor");
    }

    /** fast 与抽样数联动，避免两处状态不一致。 */
    public void syncSampleChannels() {
        sampleChannels = fast ? 0 : 10;
    }

    /** 从持久化值恢复；未知键忽略。 */
    public void put(String key, int value) {
        if (KEY_VOD_LIMIT.equals(key)) {
            vodLimit = value;
        } else if (KEY_LIVE_LIMIT.equals(key)) {
            liveLimit = value;
        } else if (KEY_AGE_DAYS.equals(key)) {
            maxAgeDays = value;
        } else if (KEY_SELF_CONTAINED.equals(key)) {
            selfContained = value != 0;
        } else if (KEY_FAST.equals(key)) {
            fast = value != 0;
        } else if (KEY_DISCOVER.equals(key)) {
            discover = value != 0;
        }
        syncSampleChannels();
    }

    public int get(String key) {
        if (KEY_VOD_LIMIT.equals(key)) {
            return vodLimit;
        }
        if (KEY_LIVE_LIMIT.equals(key)) {
            return liveLimit;
        }
        if (KEY_AGE_DAYS.equals(key)) {
            return maxAgeDays;
        }
        if (KEY_SELF_CONTAINED.equals(key)) {
            return selfContained ? 1 : 0;
        }
        if (KEY_FAST.equals(key)) {
            return fast ? 1 : 0;
        }
        if (KEY_DISCOVER.equals(key)) {
            return discover ? 1 : 0;
        }
        return 0;
    }

    private static int stepWithinRange(int current, int delta, int max) {
        int bounded = Math.max(0, Math.min(max, current));
        return Math.max(0, Math.min(max, bounded + delta));
    }

    private static String limitText(int v) {
        return v == 0 ? "不限" : String.valueOf(v);
    }

    private static String onOff(boolean v) {
        return v ? "开" : "关";
    }
}
