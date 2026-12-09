package com.github.tvbox.osc.util.parser;
import android.util.Base64;
import com.github.catvod.crawler.SpiderDebug;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 并发解析，直到获得第一个结果
 */
public class JsonParallel {

    public static JSONObject parse(LinkedHashMap<String, String> jx, String url) {
        if (jx == null || jx.isEmpty()) return new JSONObject();
        OkHttpClient client = new OkHttpClient();
        ExecutorService executor = Executors.newFixedThreadPool(5);
        CompletionService<JSONObject> completed = new ExecutorCompletionService<>(executor);
        List<Future<JSONObject>> futures = new ArrayList<>();
        try {
            for (Map.Entry<String, String> entry : jx.entrySet()) {
                String name = entry.getKey();
                String parserUrl = entry.getValue();
                futures.add(completed.submit(() -> {
                    HashMap<String, String> headers = getReqHeader(parserUrl);
                    String urlPrefix = headers.remove("url");
                    Request request = new Request.Builder().url(urlPrefix + url)
                            .headers(Headers.of(headers)).build();
                    try (Response response = client.newCall(request).execute()) {
                        if (response.body() == null) return null;
                        JSONObject result = Utils.jsonParse(url, response.body().string());
                        if (result != null) result.put("jxFrom", name);
                        return result;
                    }
                }));
            }
            for (int i = 0; i < futures.size(); i++) {
                try {
                    JSONObject result = completed.take().get();
                    if (result != null) return result;
                } catch (ExecutionException e) {
                    SpiderDebug.log(e);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            client.dispatcher().cancelAll();
            for (Future<JSONObject> future : futures) future.cancel(true);
            executor.shutdownNow();
        }
        return new JSONObject();
    }

    public static HashMap<String, String> getReqHeader(String url) {
        HashMap<String, String> reqHeaders = new HashMap<>();
        reqHeaders.put("url", url);
        if (url.contains("cat_ext")) {
            try {
                int start = url.indexOf("cat_ext=");
                int end = url.indexOf("&", start);
                String ext = url.substring(start + 8, end);
                ext = new String(Base64.decode(ext, Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP));
                String newUrl = url.substring(0, start) + url.substring(end + 1);
                JSONObject jsonObject = new JSONObject(ext);
                if (jsonObject.has("header")) {
                    JSONObject headerJson = jsonObject.optJSONObject("header");
                    Iterator<String> keys = headerJson.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        reqHeaders.put(key, headerJson.optString(key, ""));
                    }
                }
                reqHeaders.put("url", newUrl);
            } catch (Throwable th) {

            }
        }
        return reqHeaders;
    }
}
