package com.github.tvbox.osc.finder;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 新鲜度判据（五层校验的 L3），对齐桌面 {@code build_subscription.py:217-251 / 361-372 / 420-430}。
 *
 * <p>取时间两条路：① GitHub Commits API 的 {@code commit.committer.date}
 * （ISO-8601，如 {@code 2026-10-30T16:05:13Z}）；
 * ② 回退到 HEAD 响应头的 {@code Last-Modified}
 * （RFC 1123，如 {@code Wed, 21 Oct 2015 07:28:00 GMT}）。
 * 两条都取不到时<b>只记 warning，不淘汰</b>——这是桌面版刻意的选择，
 * 照抄成「取不到就淘汰」会把大批没有时间信息的源误杀。
 *
 * <p>⚠️ 不能用 {@code java.time.*}：本工程 minSdk 19，java.time 要 API 26。
 * 用 {@link SimpleDateFormat}，每次新建实例以避免线程安全问题。
 */
public final class Freshness {

    /** 取不到时间时的哨兵，与桌面 {@code rec["age_days"] = None} 对应。 */
    public static final int UNKNOWN_AGE = -1;

    private Freshness() {
    }

    /** 解析 ISO-8601 UTC 时间；失败返回 -1。 */
    public static long parseIso8601(String value) {
        if (value == null || value.trim().length() < 10) {
            return -1;
        }
        String s = value.trim();
        // GitHub 给的是 ...Z；个别镜像会给 +00:00 或带毫秒
        if (s.endsWith("Z")) {
            s = s.substring(0, s.length() - 1) + "+0000";
        } else {
            int plus = s.lastIndexOf('+');
            if (plus > 10 && s.length() - plus == 6) {
                s = s.substring(0, plus + 1) + s.substring(plus + 1).replace(":", "");
            }
        }
        String[] patterns = {
                "yyyy-MM-dd'T'HH:mm:ssZ",
                "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
                "yyyy-MM-dd'T'HH:mm:ss",
                "yyyy-MM-dd"};
        for (String p : patterns) {
            SimpleDateFormat fmt = new SimpleDateFormat(p, Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            try {
                Date d = fmt.parse(s);
                return d == null ? -1 : d.getTime();
            } catch (ParseException ignored) {
                // 试下一个格式
            }
        }
        return -1;
    }

    /** 解析 HTTP {@code Last-Modified}；失败返回 -1。 */
    public static long parseHttpDate(String value) {
        if (value == null || value.trim().length() == 0) {
            return -1;
        }
        String[] patterns = {
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM dd HH:mm:ss yyyy"};
        for (String p : patterns) {
            SimpleDateFormat fmt = new SimpleDateFormat(p, Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            try {
                Date d = fmt.parse(value.trim());
                return d == null ? -1 : d.getTime();
            } catch (ParseException ignored) {
                // 试下一个格式
            }
        }
        return -1;
    }

    /** 与桌面 {@code age = (now - dt).days} 一致：按天向下取整。 */
    public static int ageDays(long thenUtcMs, long nowUtcMs) {
        if (thenUtcMs <= 0) {
            return UNKNOWN_AGE;
        }
        long delta = nowUtcMs - thenUtcMs;
        if (delta < 0) {
            return 0;   // 源站时间比本机还新，按 0 天处理
        }
        return (int) (delta / 86400000L);
    }

    /** {@code maxAgeDays > 0 且 age > maxAgeDays} 才淘汰；UNKNOWN_AGE 永不淘汰。 */
    public static boolean stale(int ageDays, int maxAgeDays) {
        return maxAgeDays > 0 && ageDays != UNKNOWN_AGE && ageDays > maxAgeDays;
    }

    public static String describe(int ageDays) {
        if (ageDays == UNKNOWN_AGE) {
            return "更新时间未知";
        }
        return ageDays == 0 ? "今天更新" : ageDays + " 天前更新";
    }
}
