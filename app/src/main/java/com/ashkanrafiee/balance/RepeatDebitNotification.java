package com.ashkanrafiee.balance;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

final class RepeatDebitNotification {
    private static final String CHANNEL_ID = "repeat_debit";
    private static final int NOTIFICATION_ID = 1;

    private RepeatDebitNotification() {}

    static boolean post(Context context) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) return false;

        Context localized = LocaleHelper.forSearch(context);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
            localized.getString(R.string.repeat_notification_channel), NotificationManager.IMPORTANCE_HIGH));
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL_ID);
        if (channel == null || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            return false;
        }

        Intent history = new Intent(context, HistoryActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent tap = PendingIntent.getActivity(context, NOTIFICATION_ID, history,
            PendingIntent.FLAG_IMMUTABLE);
        String body = localized.getString(R.string.repeat_notification_body);
        Notification notification = new Notification.Builder(localized, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_balance_monochrome)
            .setContentTitle(localized.getString(R.string.repeat_notification_title))
            .setContentText(body)
            .setStyle(new Notification.BigTextStyle().bigText(body))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(new Notification.Builder(localized, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_balance_monochrome)
                .setContentTitle(localized.getString(R.string.app_name))
                .build())
            .build();
        try {
            manager.notify(CHANNEL_ID, NOTIFICATION_ID, notification);
            return true;
        } catch (SecurityException denied) {
            // Permission can change between the check and delivery.
            return false;
        }
    }

    static void cancel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(CHANNEL_ID, NOTIFICATION_ID);
    }
}
