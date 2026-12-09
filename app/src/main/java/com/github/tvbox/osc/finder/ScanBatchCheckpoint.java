package com.github.tvbox.osc.finder;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** A short-lived checkpoint for completed validations in an unpublished scan. */
final class ScanBatchCheckpoint {
    private static final String MANIFEST = "scan-batch";
    private static final String ACTIVE = "active";
    private static final String RESULT = "scan-result";
    private static final long MAX_AGE_MS = 2 * 60 * 60 * 1000L;
    private static final Gson GSON = new Gson();

    private final VodValidator.Snapshots snapshots;
    private final String batch;
    private final AtomicInteger reused = new AtomicInteger();

    ScanBatchCheckpoint(VodValidator.Snapshots snapshots, ScanOptions options,
                        List<ScanCandidate> candidates, long now) {
        this.snapshots = snapshots;
        String scope = scope(options, candidates);
        JsonObject manifest = snapshots.read(MANIFEST, ACTIVE);
        String previous = resumableBatch(manifest, scope, now);
        batch = previous == null ? UUID.randomUUID().toString() : previous;
        if (previous == null) {
            JsonObject state = new JsonObject();
            state.addProperty("scope", scope);
            state.addProperty("batch", batch);
            state.addProperty("started", now);
            snapshots.write(MANIFEST, ACTIVE, state);
        }
    }

    private static String scope(ScanOptions options, List<ScanCandidate> candidates) {
        JsonArray parameters = new JsonArray();
        for (String key : ScanOptions.KEYS) parameters.add(options.get(key));
        parameters.add(options.sampleChannels);
        parameters.add(options.pythonCapable);
        List<String> entries = new ArrayList<>();
        for (ScanCandidate candidate : candidates) entries.add(entry(candidate));
        Collections.sort(entries);
        return SubscriptionSnapshots.digest(parameters + "\n" + GSON.toJson(entries));
    }

    private static String resumableBatch(JsonObject state, String scope, long now) {
        if (state == null || !scope.equals(VodValidator.string(state, "scope"))) return null;
        try {
            long age = now - state.get("started").getAsLong();
            return age >= 0 && age < MAX_AGE_MS ? VodValidator.string(state, "batch") : null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static String entry(ScanCandidate candidate) {
        return (candidate.live ? "live\n" : "vod\n") + candidate.url;
    }

    private String key(ScanCandidate candidate) {
        return batch + "\n" + entry(candidate);
    }

    VodValidator.Validation vod(ScanCandidate candidate, VodValidator validator,
                                VodValidator.Cancellation cancel) {
        String key = key(candidate);
        JsonObject cached = snapshots.read(RESULT, key);
        if (cached != null) {
            try {
                ScanReport.VodRecord record = GSON.fromJson(cached.get("record"), ScanReport.VodRecord.class);
                List<JsonObject> roots = new ArrayList<>();
                for (JsonElement element : cached.getAsJsonArray("roots")) roots.add(element.getAsJsonObject());
                if (record.ok && candidate.url.equals(record.url)
                        && record.pendingChildren == 0 && !roots.isEmpty()) {
                    record.name = candidate.name;
                    record.origins.clear();
                    record.origins.addAll(candidate.origins());
                    reused.incrementAndGet();
                    return new VodValidator.Validation(record, roots);
                }
            } catch (RuntimeException invalid) {
                snapshots.remove(RESULT, key);
            }
        }
        VodValidator.Validation result = validator.validate(candidate);
        if (!cancel.requested() && result.record.ok && result.record.pendingChildren == 0) {
            JsonObject state = new JsonObject();
            state.add("record", GSON.toJsonTree(result.record));
            state.add("roots", GSON.toJsonTree(result.roots));
            snapshots.write(RESULT, key, state);
        }
        return result;
    }

    LiveValidator.Validation live(ScanCandidate candidate, LiveValidator validator,
                                  VodValidator.Cancellation cancel) {
        String key = key(candidate);
        JsonObject cached = snapshots.read(RESULT, key);
        if (cached != null) {
            try {
                ScanReport.LiveRecord record = GSON.fromJson(cached.get("record"), ScanReport.LiveRecord.class);
                JsonObject group = cached.getAsJsonObject("group");
                if (record.ok && candidate.url.equals(record.url) && group != null) {
                    record.name = candidate.name;
                    record.origins.clear();
                    record.origins.addAll(candidate.origins());
                    reused.incrementAndGet();
                    return new LiveValidator.Validation(record, group);
                }
            } catch (RuntimeException invalid) {
                snapshots.remove(RESULT, key);
            }
        }
        LiveValidator.Validation result = validator.validate(candidate);
        if (!cancel.requested() && result.record.ok && result.group != null) {
            JsonObject state = new JsonObject();
            state.add("record", GSON.toJsonTree(result.record));
            state.add("group", result.group);
            snapshots.write(RESULT, key, state);
        }
        return result;
    }

    int reusedCount() {
        return reused.get();
    }

    void publishFinished(List<ScanCandidate> candidates) {
        snapshots.remove(MANIFEST, ACTIVE);
        for (ScanCandidate candidate : candidates) snapshots.remove(RESULT, key(candidate));
    }
}
