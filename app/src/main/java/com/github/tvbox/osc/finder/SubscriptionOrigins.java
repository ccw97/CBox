package com.github.tvbox.osc.finder;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import okhttp3.HttpUrl;

/** Persists discovery relationships without adding historical candidates to a scan. */
final class SubscriptionOrigins extends SQLiteOpenHelper {
    private static final int MAX_EDGES = 10000;
    private static final int DETAILS_LIMIT = 20;
    private static final String DIRECT = "direct";
    private static final String CHILD = "child";

    SubscriptionOrigins(Context context) {
        super(context, "lab_subscription_origins.db", null, 1);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE origin_edge (scope TEXT NOT NULL, kind TEXT NOT NULL,"
                + " parent_id TEXT NOT NULL, child_id TEXT NOT NULL, parent_label TEXT NOT NULL,"
                + " child_label TEXT NOT NULL, seen INTEGER NOT NULL,"
                + " PRIMARY KEY(scope, kind, parent_id, child_id))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {}

    void recordDirect(List<ScanCandidate> candidates) {
        List<ContentValues> rows = new ArrayList<>();
        for (ScanCandidate candidate : candidates) {
            if (candidate != null && candidate.valid() && !candidate.origin.isEmpty()) {
                rows.add(edge(candidate.url, DIRECT, candidate.origin, candidate.url));
            }
        }
        record(rows);
    }

    void recordChildren(String root, String parent, List<String> children) {
        List<ContentValues> rows = new ArrayList<>(children.size());
        for (String child : children) {
            rows.add(edge(root, CHILD, parent, child));
        }
        record(rows);
    }

    private static ContentValues edge(String scope, String kind, String parent, String child) {
        ContentValues values = new ContentValues();
        values.put("scope", identity(scope));
        values.put("kind", kind);
        values.put("parent_id", identity(parent));
        values.put("child_id", identity(child));
        values.put("parent_label", label(parent));
        values.put("child_label", label(child));
        values.put("seen", System.currentTimeMillis());
        return values;
    }

    private void record(List<ContentValues> rows) {
        if (rows.isEmpty()) return;
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                for (ContentValues row : rows) {
                    db.insertWithOnConflict("origin_edge", null, row, SQLiteDatabase.CONFLICT_REPLACE);
                }
                db.execSQL("DELETE FROM origin_edge WHERE rowid IN (SELECT rowid FROM origin_edge"
                        + " ORDER BY seen DESC, rowid DESC LIMIT -1 OFFSET " + MAX_EDGES + ")");
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (SQLiteException unavailable) {
            Log.w("LabOrigins", "Could not record subscription origins", unavailable);
        }
    }

    List<String> directOrigins(String url) {
        return descriptions(url, DIRECT);
    }

    List<String> childEdges(String url) {
        return descriptions(url, CHILD);
    }

    private List<String> descriptions(String url, String kind) {
        try (Cursor cursor = getReadableDatabase().query("origin_edge",
                new String[]{"parent_label", "child_label"}, "scope = ? AND kind = ?",
                new String[]{identity(url), kind}, null, null, "seen DESC, rowid DESC",
                Integer.toString(DETAILS_LIMIT))) {
            List<String> result = new ArrayList<>();
            while (cursor.moveToNext()) {
                String parent = cursor.getString(0);
                String description = CHILD.equals(kind) ? parent + " → " + cursor.getString(1) : parent;
                if (!result.contains(description)) result.add(description);
            }
            return result;
        } catch (SQLiteException unavailable) {
            Log.w("LabOrigins", "Could not read subscription origins", unavailable);
            return Collections.emptyList();
        }
    }

    static String identity(String address) {
        HttpUrl url = HttpUrl.parse(address);
        return SubscriptionSnapshots.digest(url == null ? address
                : url.newBuilder().fragment(null).build().toString());
    }

    static String label(String address) {
        HttpUrl url = HttpUrl.parse(address);
        return url == null ? address : url.newBuilder().username("").password("")
                .query(null).fragment(null).build().toString();
    }
}
