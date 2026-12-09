package com.github.tvbox.osc.finder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * flavor 能力判定与站点分流（方案 FR-14）。
 *
 * <p>依据 {@code ApiConfig.getCSP(SourceBean)} 的真实分派顺序：
 * <pre>
 *   api.endsWith(".js") || api.contains(".js?")  → jsLoader  （quickjs 无条件依赖，两 flavor 通用）
 *   api.contains(".py")                          → pyLoader  （java flavor 为 stub，返回 SpiderNull）
 *   其余                                         → jarLoader （DexClassLoader，两 flavor 通用）
 * </pre>
 * 因此 java flavor 唯一不支持的是 {@code .py} 脚本源，jar / js / XML / JSON 源都通用。
 *
 * <p>⚠️ 判据只看 api <b>字符串含不含 ".py"</b>，与 site key 的 {@code py_} 前缀无关：
 * {@code py_} 在 {@code ApiConfig.parseJson()} 里只用于强制 {@code filterable=1}。
 * 真实产物实测 18 个 py 站点的 api 形如 {@code ./assets/b0f551cd83.py}，
 * 且产物中没有任何 {@code py_} 前缀的 key——早期测试曾误把 {@code py_ali} 当作 py 源，已修正。
 *
 * <p>本类为纯 JDK 实现，不依赖 android.*，便于在环境补齐前做静态审查与 JVM 单测。
 * 调用方负责传入 flavor 名与站点 api 列表；遍历 {@code SourceBean} 的接线留到 M2。
 */
public final class FlavorSupport {

    private FlavorSupport() {
    }

    /** 是否走 jsLoader。判定条件与 getCSP() 第一分支逐字一致。 */
    public static boolean isJavaScript(String api) {
        return api != null && (api.endsWith(".js") || api.contains(".js?"));
    }

    /**
     * 是否为「仅 python flavor 可用」的 py 脚本源。
     * 注意必须先排除 js 分支：getCSP() 里 .js 优先于 .py。
     */
    public static boolean isPythonOnly(String api) {
        return api != null && !isJavaScript(api) && api.contains(".py");
    }

    /** flavor 名是否属于 python 系（python / python32 / python64）。 */
    public static boolean supportsPython(String flavorName) {
        return flavorName != null && flavorName.startsWith("python");
    }

    /** 该 api 在当前 flavor 下能否真正取到 Spider（而非 SpiderNull）。 */
    public static boolean isUsable(String api, boolean pythonCapable) {
        if (api == null || api.length() == 0) {
            return false;
        }
        return !isPythonOnly(api) || pythonCapable;
    }

    /** 统计一批 api 中 py 源的数量，用于报告里的 {@code skipped_py_sites}。 */
    public static int countPythonOnly(Collection<String> apis) {
        if (apis == null) {
            return 0;
        }
        int n = 0;
        for (String api : apis) {
            if (isPythonOnly(api)) {
                n++;
            }
        }
        return n;
    }

    /** 分流结果：保留的 api（保持原顺序）与被剔除的 py 源数量。 */
    public static final class Result {
        public final List<String> kept;
        public final int skippedPySites;

        Result(List<String> kept, int skippedPySites) {
            this.kept = kept;
            this.skippedPySites = skippedPySites;
        }
    }

    /**
     * 按 flavor 分流站点 api。
     *
     * <p>FR-14：java* flavor 剔除 .py 站点并在报告记 {@code skipped_py_sites}；
     * python* flavor 原样保留。剔除而非保留，是为了避免用户看到"看得见却用不了"的死站点，
     * 也避免 FR-10 对 SpiderNull 算出误导性的 0 分。
     */
    public static Result filter(Collection<String> apis, boolean pythonCapable) {
        List<String> kept = new ArrayList<String>();
        int skipped = 0;
        if (apis == null) {
            return new Result(kept, 0);
        }
        for (String api : apis) {
            if (isPythonOnly(api) && !pythonCapable) {
                skipped++;
            } else {
                kept.add(api);
            }
        }
        return new Result(kept, skipped);
    }
}
