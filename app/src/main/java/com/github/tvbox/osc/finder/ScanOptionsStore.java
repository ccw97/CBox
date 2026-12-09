package com.github.tvbox.osc.finder;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 扫描参数与免责确认的本地持久化（FR-13 / FR-06）。
 *
 * <p>用独立的 SharedPreferences，不往 {@code HawkConfig} 加键——
 * 这个模块应当能整包摘除，不污染上游的配置命名空间。
 */
public final class ScanOptionsStore {

    private static final String SP_NAME = "finder_scan_options";
    private static final String KEY_DISCLAIMER = "disclaimer_accepted";

    private ScanOptionsStore() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
    }

    public static ScanOptions load(Context context) {
        ScanOptions o = ScanOptions.defaults();
        SharedPreferences p = sp(context);
        for (String key : ScanOptions.KEYS) {
            o.put(key, p.getInt(key, o.get(key)));
        }
        return o;
    }

    public static void save(Context context, ScanOptions o) {
        if (o == null) {
            return;
        }
        SharedPreferences.Editor e = sp(context).edit();
        for (String key : ScanOptions.KEYS) {
            e.putInt(key, o.get(key));
        }
        e.apply();
    }

    public static boolean disclaimerAccepted(Context context) {
        return sp(context).getBoolean(KEY_DISCLAIMER, false);
    }

    public static void setDisclaimerAccepted(Context context, boolean value) {
        sp(context).edit().putBoolean(KEY_DISCLAIMER, value).apply();
    }
}
