package com.github.tvbox.osc.finder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class SiteStability {
    static final long WINDOW_MS = 7L * 24 * 60 * 60 * 1000;
    private static final long MIN_OBSERVATION_MS = 60_000;

    private SiteStability() {
    }

    static boolean qualifies(long observedMs, long bufferingMs) {
        return observedMs >= MIN_OBSERVATION_MS && bufferingMs >= 0
                && bufferingMs <= observedMs / 20;
    }

    /** 后续故障只降级发生故障的播放器，重新累积达标样本后可恢复。 */
    static boolean stable(JsonArray samples, String player, long now) {
        Set<String> dates = new HashSet<>();
        Set<String> episodes = new HashSet<>();
        int successes = 0;
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        for (int i = samples.size() - 1; i >= 0; i--) {
            JsonElement item = samples.get(i);
            if (!item.isJsonObject()) continue;
            JsonObject sample = item.getAsJsonObject();
            if (!player.equals(VodValidator.string(sample, "player"))) continue;
            long time = sample.get("time").getAsLong();
            long age = now - time;
            if (age < 0 || age >= WINDOW_MS) continue;
            if (!sample.get("qualified").getAsBoolean()) break;
            dates.add(date.format(new Date(time)));
            episodes.add(sample.get("item").getAsString());
            successes++;
        }
        return successes >= 3 && dates.size() >= 2 && episodes.size() >= 2;
    }
}
