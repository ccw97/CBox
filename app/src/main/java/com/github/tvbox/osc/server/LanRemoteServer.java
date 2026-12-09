package com.github.tvbox.osc.server;

import android.content.res.AssetManager;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import fi.iki.elonen.NanoHTTPD;

final class LanRemoteServer extends NanoHTTPD {
    final String address;
    private final AssetManager assets;
    private final LanRemote remote;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Semaphore requests = new Semaphore(6);

    LanRemoteServer(String address, AssetManager assets, LanRemote remote) {
        super(address, 0);
        this.address = address;
        this.assets = assets;
        this.remote = remote;
    }

    String origin() {
        return "http://" + address + ":" + getListeningPort();
    }

    @Override public Response serve(IHTTPSession request) {
        Map<String, String> headers = request.getHeaders();
        String host = origin().substring(7);
        if (!host.equals(headers.get("host"))) return error(Response.Status.FORBIDDEN, "unauthorized");
        String path = request.getUri();
        if (request.getMethod() == Method.GET) {
            switch (path) {
                case "/": return asset("index.html", "text/html; charset=utf-8");
                case "/remote.css": return asset("remote.css", "text/css; charset=utf-8");
                case "/remote.js": return asset("remote.js", "application/javascript; charset=utf-8");
                case "/remote/state":
                case "/remote/approval":
                    return execute(path, headers.get("x-cbox-token"), new JSONObject());
                default: return error(Response.Status.NOT_FOUND, "invalid");
            }
        }
        if (request.getMethod() != Method.POST || !origin().equals(headers.get("origin"))
                || !"application/json".equals(headers.get("content-type"))
                || headers.containsKey("transfer-encoding")) {
            return error(Response.Status.FORBIDDEN, "unauthorized");
        }
        switch (path) {
            case "/remote/pair":
            case "/remote/draft":
            case "/remote/text":
            case "/remote/push":
            case "/remote/disconnect":
            case "/remote/key":
            case "/remote/pointer":
                break;
            default: return error(Response.Status.NOT_FOUND, "invalid");
        }
        if (!requests.tryAcquire()) return error(Response.Status.SERVICE_UNAVAILABLE, "busy");
        try {
            int length = Integer.parseInt(headers.get("content-length"));
            boolean textRequest = "/remote/draft".equals(path) || "/remote/text".equals(path) || "/remote/push".equals(path);
            if (length < 2 || length > (textRequest ? 65000 : 512)) {
                return error(Response.Status.BAD_REQUEST, "invalid");
            }
            byte[] bytes = new byte[length];
            int offset = 0;
            while (offset < length) {
                int read = request.getInputStream().read(bytes, offset, length - offset);
                if (read < 1) return error(Response.Status.BAD_REQUEST, "invalid");
                offset += read;
            }
            JSONObject body = new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
            return onMain(path, headers.get("x-cbox-token"), body);
        } catch (Exception error) {
            return error(Response.Status.BAD_REQUEST, "invalid");
        } finally {
            requests.release();
        }
    }

    private Response execute(String path, String auth, JSONObject command) {
        if (!requests.tryAcquire()) return error(Response.Status.SERVICE_UNAVAILABLE, "busy");
        try {
            return onMain(path, auth, command);
        } finally {
            requests.release();
        }
    }

    private Response onMain(String path, String auth, JSONObject command) {
        FutureTask<JSONObject> task = new FutureTask<>(() -> remote.process(this, path, auth, command));
        main.post(task);
        try {
            JSONObject result = task.get(900, TimeUnit.MILLISECONDS);
            return decorate(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", result.toString()));
        } catch (Exception error) {
            task.cancel(false);
            main.removeCallbacks(task);
            return error(Response.Status.SERVICE_UNAVAILABLE, "busy");
        }
    }

    private Response asset(String name, String mime) {
        try {
            return decorate(newChunkedResponse(Response.Status.OK, mime, assets.open("lan_remote/" + name)));
        } catch (IOException error) {
            return error(Response.Status.NOT_FOUND, "invalid");
        }
    }

    private static Response error(Response.Status code, String status) {
        return decorate(newFixedLengthResponse(code, "application/json; charset=utf-8",
                "{\"status\":\"" + status + "\"}"));
    }

    private static Response decorate(Response response) {
        response.addHeader("Cache-Control", "no-store");
        response.addHeader("X-Content-Type-Options", "nosniff");
        response.addHeader("X-Frame-Options", "DENY");
        response.addHeader("Referrer-Policy", "no-referrer");
        response.addHeader("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        return response;
    }
}
