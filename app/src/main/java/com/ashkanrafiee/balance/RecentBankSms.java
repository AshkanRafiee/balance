package com.ashkanrafiee.balance;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.os.Build;
import android.provider.Telephony.Sms;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Android 17 may hide an OTP for three hours, then reveal it behind the scan cursor.
 * Keep only recent bank row IDs, separately for each successful scanner checkpoint. */
final class RecentBankSms {
    private static final long DELAY = 3 * 60 * 60_000L;
    private final String key;
    private final long cutoff;
    private final Set<String> ids = new HashSet<>();

    RecentBankSms(String cursorKey, long now) {
        key = cursorKey + "_recent";
        cutoff = now - DELAY;
    }

    void record(long date, long id) {
        if (Build.VERSION.SDK_INT >= 37 && date >= cutoff) ids.add(Long.toString(id));
    }

    /** Check the window at the previous scan, even if the next refresh is days later.
     * A newly visible row requires chronological reconciliation, not an out-of-order append. */
    boolean needsRebuild(Context context, SharedPreferences prefs, long date, long id) {
        if (Build.VERSION.SDK_INT < 37) return false;
        long from = prefs.getLong(key + "_from", date - DELAY);
        if (from > date) return false;
        Set<String> known = prefs.getStringSet(key, Collections.emptySet());
        String filter = Sms.DATE + " >= ? AND (" + Sms.DATE + " < ? OR ("
            + Sms.DATE + " = ? AND " + Sms._ID + " <= ?))";
        String end = Long.toString(date);
        try (Cursor rows = context.getContentResolver().query(Sms.Inbox.CONTENT_URI,
                new String[]{Sms._ID, Sms.DATE, Sms.ADDRESS}, filter,
                new String[]{Long.toString(from), end, end, Long.toString(id)}, null)) {
            if (rows == null) throw new IllegalStateException("Recent SMS query failed");
            while (rows.moveToNext()) {
                if (BankRules.resolve(rows.getString(2)) == null) continue;
                long rowId = rows.getLong(0);
                if (!known.contains(Long.toString(rowId))) {
                    ids.clear();
                    return true;
                }
                record(rows.getLong(1), rowId);
            }
        }
        return false;
    }

    void save(SharedPreferences.Editor editor) {
        if (Build.VERSION.SDK_INT >= 37)
            editor.putLong(key + "_from", cutoff).putStringSet(key, ids);
    }

    static void clear(SharedPreferences.Editor editor, String cursorKey) {
        editor.remove(cursorKey + "_recent").remove(cursorKey + "_recent_from");
    }
}
