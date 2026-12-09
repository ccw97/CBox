package com.github.tvbox.osc.util;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * ijkio 播放缓存索引与配额管理（设计文档 08 · WP2 修复 3）。
 *
 * <p>纯 JDK 实现（只吃 {@link File}），因此可直接跑 JVM 单测。
 * 缓存文件成对存在：{@code <key>.file}（数据）+ {@code <key>.map}（区间索引）。
 * 删除必须**成对**，只删一个会留下无法恢复的孤儿。
 *
 * <p>★ 与 {@code parse_cache_map=1} 的关系：本类不写 .map 内容（由 ijk native 维护），
 * 只负责「不要把它们删掉」——原实现 {@code App.onCreate} 每次冷启动清整个目录，
 * 导致跨会话索引从未生效，这才是运行时冲突的根因。
 */
public final class IjkCacheManager {

    private IjkCacheManager() {
    }

    /** 启动自检：扫描配对，孤儿文件成对清掉。 */
    public static void ensureIndex(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] all = dir.listFiles();
        if (all == null) {
            return;
        }
        Set<String> dataKeys = new HashSet<String>();
        Set<String> mapKeys = new HashSet<String>();
        for (File f : all) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String n = f.getName();
            if (n.endsWith(".file")) {
                dataKeys.add(n.substring(0, n.length() - ".file".length()));
            } else if (n.endsWith(".map")) {
                mapKeys.add(n.substring(0, n.length() - ".map".length()));
            }
        }
        for (String k : dataKeys) {
            if (!mapKeys.contains(k)) {
                safeDelete(new File(dir, k + ".file"));
            }
        }
        for (String k : mapKeys) {
            if (!dataKeys.contains(k)) {
                safeDelete(new File(dir, k + ".map"));
            }
        }
    }

    /** 当前占用（只统计成对存在的 .file，避免把孤儿算进去）。 */
    public static long usedBytes(File dir) {
        long total = 0;
        for (Entry e : pairs(dir)) {
            total += e.data.length();
            total += e.map.length();
        }
        return total;
    }

    /** 超配额按 lastModified（近似 lastAccess）从旧到新淘汰，.file/.map 成对删。 */
    public static void evictTo(File dir, long quotaBytes) {
        List<Entry> list = pairs(dir);
        Collections.sort(list, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return Long.compare(a.data.lastModified(), b.data.lastModified());
            }
        });
        long used = 0;
        for (Entry e : list) {
            used += e.data.length() + e.map.length();
        }
        for (Entry e : list) {
            if (used <= quotaBytes) {
                break;
            }
            long size = e.data.length() + e.map.length();
            safeDelete(e.data);
            safeDelete(e.map);   // ★ 成对删
            used -= size;
        }
    }

    /** 设置页显式「清空播放缓存」；不影响其它目录。 */
    public static void clearAll(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] all = dir.listFiles();
        if (all == null) {
            return;
        }
        for (File f : all) {
            if (f != null && f.isFile()) {
                safeDelete(f);
            }
        }
    }

    /**
     * 近似命中判断：配对文件都在、且 .file 长度覆盖请求的 [from, from+len)。
     * ijk 的 .map 是 native 二进制索引，Java 侧不解析其内容；
     * 精确是否命中由播放器自己决定，这里只用于 UI 与验收统计。
     */
    public static boolean isCached(File dir, String key, long from, long len) {
        if (dir == null || key == null) {
            return false;
        }
        File data = new File(dir, key + ".file");
        File map = new File(dir, key + ".map");
        if (!data.isFile() || !map.isFile()) {
            return false;
        }
        if (len > 0 && data.length() < from + len) {
            return false;
        }
        return true;
    }

    /** 命中后刷新访问时间，供 LRU 淘汰使用。 */
    public static void noteAccess(File dir, String key) {
        if (dir == null || key == null) {
            return;
        }
        File data = new File(dir, key + ".file");
        if (data.isFile()) {
            data.setLastModified(System.currentTimeMillis());
        }
    }

    public static int pairCount(File dir) {
        return pairs(dir).size();
    }

    private static List<Entry> pairs(File dir) {
        List<Entry> out = new ArrayList<Entry>();
        if (dir == null || !dir.isDirectory()) {
            return out;
        }
        File[] all = dir.listFiles();
        if (all == null) {
            return out;
        }
        for (File f : all) {
            if (f == null || !f.isFile() || !f.getName().endsWith(".file")) {
                continue;
            }
            String n = f.getName();
            String key = n.substring(0, n.length() - ".file".length());
            File map = new File(dir, key + ".map");
            if (map.isFile()) {
                out.add(new Entry(f, map));
            }
        }
        return out;
    }

    private static void safeDelete(File f) {
        try {
            if (f != null && f.exists()) {
                f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static final class Entry {
        final File data;
        final File map;

        Entry(File data, File map) {
            this.data = data;
            this.map = map;
        }
    }
}
