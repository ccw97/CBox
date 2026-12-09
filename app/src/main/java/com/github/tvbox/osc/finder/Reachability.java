package com.github.tvbox.osc.finder;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;

import com.github.tvbox.osc.util.LocalIPAddress;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * 外网可达判定（用户 2026-11-17 要求修掉的「假在线」边界）。
 *
 * <p>原实现用 {@link LocalIPAddress#isNetworkAvailable(Context)} 只回答「有没有一条已连接的
 * 链路」，于是「已连 WiFi 但 DNS 全失败 / 运营商劫持 / 路由器断外网」都会被判成在线，
 * 启动策略据此放行 GitHub 在线发现，118 个候选逐个超时。真机 13:35 那次
 * {@code Unable to resolve host "raw.githubusercontent.com"} 全灭即是这个盲区。
 *
 * <p>本类分三层，按代价从低到高：
 * <ol>
 *   <li><b>连接层</b>：{@code isNetworkAvailable()} 为 false ⇒ <b>必定不可达</b>，
 *       直接短路，连 DNS 都不发（用户明确要求「机器无网络，则肯定是不可达的」）。</li>
 *   <li><b>系统层</b>：API 23+ 读 {@code NET_CAPABILITY_VALIDATED}（系统 captive portal
 *       校验结果），仅作为诊断信息与「探活没跑起来」时的兜底，<b>不单独判定可达</b>——
 *       真机上出现过系统显示已连接但业务 DNS 全挂，必须实测。</li>
 *   <li><b>探活层</b>：纯 {@code java.net} 对一组域名做 <b>DNS 解析 + TCP 443 连接</b>，
 *       任一成功即 {@link State#REACHABLE}；全部失败即 {@link State#UNREACHABLE}。
 *       这样既能抓到 DNS 失败，也不会因为 GitHub 单域名被墙就误判整机离线。</li>
 * </ol>
 *
 * <p>★ <b>必须在后台线程调用 {@link #check(Context)}</b>：{@code App.onCreate} 是主线程，
 * DNS / socket 会触发 NetworkOnMainThreadException 或卡住冷启动。
 * {@code AutoSourceManager} 把启动策略整体搬进后台调度线程后，拿到的永远是探活后的
 * 确定结论，不再需要「未知时保守认为在线」这种猜测。
 *
 * <p>结果带 {@link #TTL_MS} 缓存；连接状态从「无」翻回「有」时强制重探，
 * 避免刚恢复网络却沿用上次 UNREACHABLE 的旧结论。
 *
 * <p>纯 JDK 部分（{@link #decide} / {@link #isFresh} / {@link #evaluate}）与 Android
 * 采集部分分离，可在 JVM 单测里用假 {@link TcpProbe} 完整覆盖，不需要真网络。
 */
public final class Reachability {

    public enum State {
        /** 没有任何已连接链路。 */
        NO_CONNECTION("无网络"),
        /** DNS + TCP 实测通。 */
        REACHABLE("外网可达"),
        /** 有链路，但所有探活域名均不可达。 */
        UNREACHABLE("外网不可达"),
        /** 尚未探测或探测自身异常，不据此放行在线发现。 */
        UNKNOWN("外网状态未知");

        private final String label;

        State(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * 探活域名：两个国内基准 + 两个业务域名。
     * GitHub 系在部分网络本就被墙，因此用「任一可达」而不是「全部可达」，
     * 免得把「能上国内网」误判成离线、反而关掉本可成功的在线发现。
     */
    public static final String[] PROBE_HOSTS = {
            "www.baidu.com", "www.qq.com",
            "raw.githubusercontent.com", "api.github.com"
    };

    public static final int PROBE_PORT = 443;
    /** 单个域名（含 DNS）的硬超时，防止系统 resolver 卡死。 */
    public static final int PER_HOST_TIMEOUT_MS = 1500;
    /** 整轮探活预算，后台线程最多等这么久。 */
    public static final int TOTAL_BUDGET_MS = 6000;
    /** 结论缓存有效期；启动决策与 1 小时周期刷新之间不会重复探活。 */
    public static final long TTL_MS = 60L * 1000L;

    /** 注入点：单测用假实现，生产用 {@link JvmTcpProbe}。 */
    public interface TcpProbe {
        boolean reachable(String host, int port, int timeoutMs);
    }

    public static final class Result {
        public final State state;
        public final String detail;
        public final long checkedAt;
        /** true 表示直接复用了 TTL 内的旧结论。 */
        public final boolean cached;
        /** true 表示本轮真的发了 DNS/TCP 探活。 */
        public final boolean probed;

        Result(State state, String detail, long checkedAt, boolean cached, boolean probed) {
            this.state = state;
            this.detail = detail == null ? "" : detail;
            this.checkedAt = checkedAt;
            this.cached = cached;
            this.probed = probed;
        }

        /** 只有实测可达才允许在线发现通道。 */
        public boolean online() {
            return state == State.REACHABLE;
        }

        Result asCached() {
            return new Result(state, detail, checkedAt, true, false);
        }

        public String describe() {
            return state.label() + (detail.length() > 0 ? "（" + detail + "）" : "")
                    + (cached ? " [缓存]" : "");
        }
    }

    private static volatile Result sLast = new Result(State.UNKNOWN, "尚未探测", 0L, false, false);

    private Reachability() {
    }

    public static Result cached() {
        return sLast;
    }

    /**
     * 纯函数判定：把三层信号合成一个状态。
     *
     * @param hasConnection   链路层是否有连接；false 时无条件 NO_CONNECTION
     * @param systemValidated API23+ 系统校验结果；API&lt;23 或取不到传 null
     * @param probeOk         探活结论；未跑传 null
     */
    public static State decide(boolean hasConnection, Boolean systemValidated, Boolean probeOk) {
        if (!hasConnection) {
            return State.NO_CONNECTION;
        }
        if (probeOk != null) {
            // 实测优先于系统标记：真机出现过「系统已连接、业务 DNS 全挂」。
            return probeOk ? State.REACHABLE : State.UNREACHABLE;
        }
        if (Boolean.TRUE.equals(systemValidated)) {
            return State.REACHABLE;
        }
        return State.UNKNOWN;
    }

    /** 缓存只在「结论确定、且未超时」时可用；NO_CONNECTION 不缓存，网络恢复要立即重探。 */
    public static boolean isFresh(Result previous, long nowMs) {
        return previous != null
                && previous.state != State.UNKNOWN
                && previous.state != State.NO_CONNECTION
                && nowMs - previous.checkedAt >= 0
                && nowMs - previous.checkedAt < TTL_MS;
    }

    /** 纯状态机：便于单测覆盖 TTL、无连接短路与翻转重探。 */
    public static Result evaluate(boolean hasConnection, Boolean systemValidated,
                                  Boolean probeOk, String detail, long nowMs,
                                  Result previous) {
        if (!hasConnection) {
            return new Result(State.NO_CONNECTION, "无网络连接，跳过探活", nowMs, false, false);
        }
        if (isFresh(previous, nowMs)) {
            return previous.asCached();
        }
        return new Result(decide(hasConnection, systemValidated, probeOk),
                detail, nowMs, false, probeOk != null);
    }

    // ---------------- Android 侧采集（只能后台调用） ----------------

    /** 同步检查，含最长 {@link #TOTAL_BUDGET_MS} 的探活；不要在主线程调用。 */
    public static synchronized Result check(Context context) {
        return check(context, new JvmTcpProbe());
    }

    /** 可注入探活实现，供测试与特殊网络环境使用。 */
    public static synchronized Result check(Context context, TcpProbe probe) {
        final long now = System.currentTimeMillis();
        boolean hasConnection;
        try {
            hasConnection = LocalIPAddress.isNetworkAvailable(context);
        } catch (Throwable t) {
            // 取连接状态失败时不能当成「无网络」（可能只是权限/ROM 差异），交给探活裁决
            hasConnection = true;
        }
        if (!hasConnection) {
            sLast = evaluate(false, null, null, "", now, sLast);
            return sLast;
        }

        Result previous = sLast;
        if (isFresh(previous, now)) {
            sLast = previous.asCached();
            return sLast;
        }

        Boolean validated = systemValidated(context);
        List<String> failures = new ArrayList<String>();
        boolean probeOk = false;
        String hit = "";
        long deadline = now + TOTAL_BUDGET_MS;
        for (String host : PROBE_HOSTS) {
            if (System.currentTimeMillis() > deadline) {
                failures.add("探活总预算 " + TOTAL_BUDGET_MS + "ms 已用完");
                break;
            }
            long t = System.currentTimeMillis();
            boolean ok;
            try {
                ok = probe.reachable(host, PROBE_PORT, PER_HOST_TIMEOUT_MS);
            } catch (Throwable th) {
                ok = false;
            }
            if (ok) {
                probeOk = true;
                hit = host + ":" + PROBE_PORT + " " + (System.currentTimeMillis() - t) + "ms";
                break;
            }
            failures.add(host + "(DNS/TCP 失败 " + (System.currentTimeMillis() - t) + "ms)");
        }

        StringBuilder detail = new StringBuilder();
        if (probeOk) {
            detail.append("实测 ").append(hit);
        } else {
            detail.append(PROBE_HOSTS.length).append(" 个域名均不可达：")
                    .append(join(failures));
        }
        if (validated != null) {
            detail.append("；系统校验=").append(validated);
        }
        sLast = evaluate(true, validated, Boolean.valueOf(probeOk),
                detail.toString(), System.currentTimeMillis(), previous);
        return sLast;
    }

    /** API23+ 的系统网络校验标记；取不到返回 null。 */
    static Boolean systemValidated(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return null;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return null;
            }
            Network network = cm.getActiveNetwork();
            if (network == null) {
                return Boolean.FALSE;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            return caps != null
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) {
                sb.append("、");
            }
            sb.append(p);
        }
        return sb.toString();
    }

    /**
     * 真实探活：DNS 解析 + TCP 建连，整个 host 放进 Future 里限时。
     * 单独限时很关键——某些 ROM 的 DNS resolver 不响应中断，
     * 直接调 {@code InetAddress.getAllByName()} 可能卡十几秒。
     */
    public static final class JvmTcpProbe implements TcpProbe {

        private static final ExecutorService EXECUTOR =
                Executors.newSingleThreadExecutor(new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "reachability-probe");
                        t.setDaemon(true);
                        return t;
                    }
                });

        @Override
        public boolean reachable(final String host, final int port, final int timeoutMs) {
            Future<Boolean> future = EXECUTOR.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    InetAddress[] addrs;
                    try {
                        addrs = InetAddress.getAllByName(host);
                    } catch (UnknownHostException e) {
                        return Boolean.FALSE;
                    }
                    if (addrs == null || addrs.length == 0) {
                        return Boolean.FALSE;
                    }
                    for (InetAddress addr : addrs) {
                        Socket socket = new Socket();
                        try {
                            socket.connect(new InetSocketAddress(addr, port), timeoutMs);
                            return Boolean.TRUE;
                        } catch (IOException ignored) {
                            // 试下一个地址
                        } finally {
                            try {
                                socket.close();
                            } catch (IOException ignored) {
                            }
                        }
                    }
                    return Boolean.FALSE;
                }
            });
            try {
                return Boolean.TRUE.equals(future.get(timeoutMs, TimeUnit.MILLISECONDS));
            } catch (Exception e) {
                future.cancel(true);
                return false;
            }
        }
    }
}
