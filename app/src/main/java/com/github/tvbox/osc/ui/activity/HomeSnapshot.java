package com.github.tvbox.osc.ui.activity;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.Movie;
import com.google.gson.Gson;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A bounded last-successful snapshot per recommendation mode. */
final class HomeSnapshot {
    interface Callback {
        void loaded(AbsSortXml snapshot);
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Gson GSON = new Gson();
    private static final int MAX_JSON_CHARS = 512 * 1024;

    private HomeSnapshot() {}

    static void read(Context context, String version, String source, int mode, Callback callback) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            AbsSortXml snapshot = null;
            try {
                SharedPreferences prefs = preferences(app);
                String slot = String.valueOf(mode);
                if (identity(version, source).equals(prefs.getString(slot + "_key", ""))) {
                    snapshot = GSON.fromJson(prefs.getString(slot, ""), AbsSortXml.class);
                }
            } catch (RuntimeException ignored) {
                // A corrupt or incompatible snapshot can be replaced by the next success.
            }
            AbsSortXml result = snapshot;
            MAIN.post(() -> callback.loaded(result));
        });
    }

    static void save(Context context, String version, String source, int mode, AbsSortXml result,
                     List<Movie.Video> recommendations) {
        if (version.isEmpty() || result == null) return;
        Context app = context.getApplicationContext();
        AbsSortXml snapshot = new AbsSortXml();
        snapshot.sourceKey = source;
        snapshot.classes = result.classes;
        snapshot.videoList = recommendations;
        IO.execute(() -> {
            try {
                String encoded = GSON.toJson(snapshot);
                if (encoded.length() > MAX_JSON_CHARS) return;
                String slot = String.valueOf(mode);
                preferences(app).edit().putString(slot + "_key", identity(version, source))
                        .putString(slot, encoded).apply();
            } catch (RuntimeException ignored) {
                // Keep the previous usable snapshot.
            }
        });
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("home_snapshot_v1", Context.MODE_PRIVATE);
    }

    private static String identity(String version, String source) {
        return version + ":" + source;
    }
}
