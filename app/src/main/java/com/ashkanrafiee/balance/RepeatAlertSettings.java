package com.ashkanrafiee.balance;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.widget.CheckBox;

import java.util.ArrayList;

final class RepeatAlertSettings {
    private static final String ENABLED = "repeat_alerts";

    private RepeatAlertSettings() {}

    static boolean enabled(Context context) {
        return context.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(ENABLED, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(ENABLED, enabled).apply();
        if (!enabled) RepeatDebitReceiver.clear(context);
    }

    static CheckBox toggle(Context context) {
        CheckBox box = new CheckBox(context);
        box.setText(R.string.repeat_alerts_label);
        box.setMinHeight(ExpressiveUi.dp(context, ExpressiveUi.MIN_TOUCH_DP));
        box.setChecked(enabled(context));
        box.setOnCheckedChangeListener((button, on) -> setEnabled(context, on));
        return box;
    }

    static String[] missingPermissions(Context context) {
        ArrayList<String> missing = new ArrayList<>();
        if (context.checkSelfPermission(Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED)
            missing.add(Manifest.permission.RECEIVE_SMS);
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.POST_NOTIFICATIONS);
        return missing.toArray(new String[0]);
    }

    static boolean needsAccess(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (missingPermissions(context).length != 0 || manager == null || !manager.areNotificationsEnabled())
            return true;
        var channel = manager.getNotificationChannel(RepeatDebitNotification.CHANNEL_ID);
        return channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE;
    }
}
