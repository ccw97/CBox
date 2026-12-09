package com.github.tvbox.osc.finder;

import java.util.Map;

/**
 * 扫描器网络抽象（纯 JDK 接口）。
 *
 * <p>三种请求对应桌面三种手法：
 * <ul>
 *   <li>{@code get} — 拉配置 / 搜索 / 详情（{@code http_get}）</li>
 *   <li>{@code head} — L4 判 jar 可达、L3 读 {@code Last-Modified}（{@code head_ok}）</li>
 *   <li>{@code range} — L5 直播抽样与 FR-10 可播性探测（{@code Range: bytes=0-N}）</li>
 * </ul>
 *
 * <p>实现见 {@link OkScanHttp}；测试可注入内存实现。
 */
public interface ScanHttp {

    ScanReply get(String url, Map<String, String> headers, int timeoutSeconds);

    ScanReply head(String url, Map<String, String> headers, int timeoutSeconds);

    ScanReply range(String url, String rangeValue, Map<String, String> headers,
                    int timeoutSeconds);

    /** 下载二进制依赖到内存，{@code maxBytes} 是上限（桌面 {@code limit=64MB}）。 */
    ScanReply download(String url, long maxBytes, int timeoutSeconds);

    void cancelAll();
}
