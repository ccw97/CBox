package com.github.tvbox.osc.finder;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.tvbox.osc.util.MD5;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/** 已应用实验室配置上的首帧与进度证据。 */
public final class SitePlaybackEvidence {

    private SitePlaybackEvidence() {
    }

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("lab_playback_evidence", Context.MODE_PRIVATE);
    }

    public static boolean confirmsPlayback(long startedAt, long startPosition, long seekRevision,
                                           long now, long position, long currentRevision) {
        return now - startedAt >= 4000 && position - startPosition >= 1000
                && seekRevision == currentRevision;
    }

    public static synchronized void record(Context context, String version, String site,
                                           String title, String line, String episode, String player) {
        SharedPreferences preferences = store(context);
        SharedPreferences.Editor editor = preferences.edit();
        if (!version.equals(preferences.getString("config", ""))) {
            editor.clear().putString("config", version);
        }
        JsonObject evidence = new JsonObject();
        evidence.addProperty("title", title);
        evidence.addProperty("line", line);
        evidence.addProperty("episode", episode);
        evidence.addProperty("player", player);
        evidence.addProperty("time", System.currentTimeMillis());
        editor.putString("site/" + site, evidence.toString()).apply();
    }

    public static synchronized void recordObservation(Context context, String version, String site,
                                                      String item, String player, long observedMs,
                                                      long bufferingMs, boolean failed) {
        SharedPreferences preferences = store(context);
        SharedPreferences.Editor editor = preferences.edit();
        boolean sameVersion = version.equals(preferences.getString("config", ""));
        if (!sameVersion) editor.clear().putString("config", version);
        String key = "observations/" + site;
        JsonArray observations = sameVersion ? observations(preferences, key) : new JsonArray();
        while (observations.size() >= 30) observations.remove(0);
        JsonObject sample = new JsonObject();
        sample.addProperty("time", System.currentTimeMillis());
        sample.addProperty("item", MD5.encode(item));
        sample.addProperty("player", player);
        sample.addProperty("observedMs", observedMs);
        sample.addProperty("bufferingMs", bufferingMs);
        sample.addProperty("qualified", !failed && SiteStability.qualifies(observedMs, bufferingMs));
        observations.add(sample);
        editor.putString(key, observations.toString()).apply();
    }

    private static JsonArray observations(SharedPreferences preferences, String key) {
        try {
            return JsonParser.parseString(preferences.getString(key, "[]")).getAsJsonArray();
        } catch (RuntimeException invalid) {
            return new JsonArray();
        }
    }

    public static final class Selection {
        public final String json;
        public final int total;
        public final List<String> details;
        public final String sourceVersion;

        Selection(String json, int total, List<String> details) {
            this(json, total, details, "");
        }

        Selection(String json, int total, List<String> details, String sourceVersion) {
            this.json = json;
            this.total = total;
            this.details = details;
            this.sourceVersion = sourceVersion;
        }
    }

    public static void linkSelection(Context context, String url, Selection selection) {
        store(context).edit().putString("export/" + url,
                MD5.encode(url + "\n" + selection.json) + "/" + selection.sourceVersion).apply();
    }

    public static String sourceVersion(Context context, String url, String activeVersion) {
        if (LocalSourceStore.LAB_URL.equals(url)) return activeVersion;
        if (!LocalSourceStore.VERIFIED_URL.equals(url) && !LocalSourceStore.STABLE_URL.equals(url)) return "";
        SharedPreferences preferences = store(context);
        String version = preferences.getString("config", "");
        String link = preferences.getString("export/" + url, "");
        return !version.isEmpty() && (activeVersion + "/" + version).equals(link) ? version : "";
    }

    private static final class RankedSite {
        final JsonObject site;
        final boolean stable;
        final int samples;
        final long checkedAt;
        final String detail;

        RankedSite(JsonObject site, boolean stable, int samples, long checkedAt, String detail) {
            this.site = site;
            this.stable = stable;
            this.samples = samples;
            this.checkedAt = checkedAt;
            this.detail = detail;
        }
    }

    public static synchronized Selection select(Context context, boolean stableOnly) {
        List<String> details = new ArrayList<>();
        String source = LocalSourceStore.read(context, LocalSourceStore.LAB_URL);
        if (source == null) return new Selection(null, 0, details);
        try {
            JsonObject config = JsonParser.parseString(source).getAsJsonObject();
            JsonArray sites = config.getAsJsonArray("sites");
            if (sites == null) return new Selection(null, 0, details);
            SharedPreferences preferences = store(context);
            String version = MD5.encode(LocalSourceStore.LAB_URL + "\n" + source);
            if (!version.equals(preferences.getString("config", ""))) {
                return new Selection(null, sites.size(), details);
            }
            long now = System.currentTimeMillis();
            List<RankedSite> matches = new ArrayList<>();
            for (JsonElement element : sites) {
                if (!element.isJsonObject()) continue;
                JsonObject site = element.getAsJsonObject();
                String key = VodValidator.string(site, "key");
                if (key == null) continue;
                String saved = preferences.getString("site/" + key, "");
                if (saved.isEmpty()) continue;
                JsonObject evidence = JsonParser.parseString(saved).getAsJsonObject();
                long age = now - evidence.get("time").getAsLong();
                if (age < 0 || age >= SiteStability.WINDOW_MS) continue;
                String player = evidence.get("player").getAsString();
                JsonArray samples = observations(preferences, "observations/" + key);
                boolean stable = SiteStability.stable(samples, player, now);
                int recent = 0;
                for (JsonElement item : samples) {
                    JsonObject sample = item.getAsJsonObject();
                    long sampleAge = now - sample.get("time").getAsLong();
                    if (sampleAge >= 0 && sampleAge < SiteStability.WINDOW_MS
                            && player.equals(VodValidator.string(sample, "player"))
                            && sample.get("qualified").getAsBoolean()) recent++;
                }
                if (stableOnly && !stable) continue;
                long checkedAt = evidence.get("time").getAsLong();
                String detail = VodValidator.string(site, "name") + " · "
                        + evidence.get("title").getAsString() + " · "
                        + evidence.get("line").getAsString() + " / "
                        + evidence.get("episode").getAsString() + " · "
                        + player + (stable ? " · 近期稳定" : "")
                        + " · 达标观测 " + recent + " 次 · "
                        + java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(
                                checkedAt));
                matches.add(new RankedSite(site, stable, recent, checkedAt, detail));
            }
            java.util.Collections.sort(matches, (left, right) -> {
                if (left.stable != right.stable) return left.stable ? -1 : 1;
                if (left.samples != right.samples) return Integer.compare(right.samples, left.samples);
                return Long.compare(right.checkedAt, left.checkedAt);
            });
            JsonArray selected = new JsonArray();
            for (RankedSite match : matches) {
                selected.add(match.site);
                details.add(match.detail);
            }
            config.add("sites", selected);
            return new Selection(selected.size() == 0 ? null : config.toString(), sites.size(), details,
                    version);
        } catch (RuntimeException invalid) {
            return new Selection(null, 0, new ArrayList<>());
        }
    }
}
