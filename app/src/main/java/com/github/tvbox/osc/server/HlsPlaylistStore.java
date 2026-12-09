package com.github.tvbox.osc.server;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Keeps a separate immutable proxy playlist for each playback request. */
final class HlsPlaylistStore {
    private static final int MAX_PLAYLISTS = 16;
    private final Map<String, String> playlists = new LinkedHashMap<String, String>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_PLAYLISTS;
        }
    };

    synchronized String publish(String content) {
        String id = UUID.randomUUID().toString();
        playlists.put(id, content);
        return id;
    }

    synchronized String get(String id) {
        return playlists.get(id);
    }
}
