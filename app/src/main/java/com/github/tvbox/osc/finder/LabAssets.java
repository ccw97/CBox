package com.github.tvbox.osc.finder;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;

import fi.iki.elonen.NanoHTTPD;

/**
 * 依赖本地化产物的受控 HTTP 端点（FR-04 / R-16）。
 *
 * <p>只服务 {@code files/finder/assets/} 下的单个文件，路径经
 * {@link LabAssetPath#resolve(String)} 白名单校验，拒绝目录穿越。
 * <b>不</b>复用既有 {@code /file/} 端点：那个端点的根目录是外部存储、
 * 能遍历目录且无鉴权（决策 5 明确不动它），把扫描产物挂上去等于扩大暴露面。
 *
 * <p>回环校验是 best-effort：NanoHTTPD 的实现不一定给每个请求填 remote-addr，
 * 拿不到来源时依靠「只认固定前缀 + 文件名白名单 + 固定私有目录」兜底。
 */
public final class LabAssets {

    private LabAssets() {
    }

    public static NanoHTTPD.Response serve(Context context, String uri, String remoteAddress) {
        if (remoteAddress != null && remoteAddress.length() > 0
                && !LabAssetPath.isLoopback(remoteAddress)) {
            return forbidden("loopback only");
        }
        String name = LabAssetPath.resolve(uri);
        if (name == null) {
            return forbidden("bad path");
        }
        File dir = new File(new File(context.getFilesDir(), "finder"), LabAssetPath.ASSET_DIR);
        File target = new File(dir, name);
        if (!target.isFile()) {
            return notFound();
        }
        try {
            return NanoHTTPD.newChunkedResponse(
                    NanoHTTPD.Response.Status.OK, mimeOf(name), new FileInputStream(target));
        } catch (Throwable th) {
            return notFound();
        }
    }

    private static String mimeOf(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".js")) {
            return "application/javascript";
        }
        if (lower.endsWith(".json")) {
            return "application/json";
        }
        if (lower.endsWith(".py") || lower.endsWith(".txt")) {
            return "text/plain; charset=utf-8";
        }
        return "application/octet-stream";
    }

    private static NanoHTTPD.Response forbidden(String reason) {
        return NanoHTTPD.newFixedLengthResponse(
                NanoHTTPD.Response.Status.FORBIDDEN, NanoHTTPD.MIME_PLAINTEXT, reason);
    }

    private static NanoHTTPD.Response notFound() {
        return NanoHTTPD.newFixedLengthResponse(
                NanoHTTPD.Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "not found");
    }
}
