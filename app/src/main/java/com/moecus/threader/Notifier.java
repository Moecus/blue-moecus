package com.moecus.threader;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;

/** Notifications about the queue: a post went out, or could not. */
final class Notifier {
    private static final String CHANNEL = "queue";

    private Notifier() {}

    static boolean allowed(Context c) {
        if (Build.VERSION.SDK_INT >= 33
                && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    private static NotificationManager manager(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Очередь постов", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("Пост из очереди опубликован или не смог опубликоваться");
            nm.createNotificationChannel(ch);
        }
        return nm;
    }

    static void posted(Context c, String text, int posts, String link, int left) {
        String title = posts > 1 ? "Опубликован тред из очереди (" + posts + ")" : "Опубликован пост из очереди";
        String more = left == 0 ? "Очередь пуста." : "В очереди ещё " + left + ".";
        Intent open = link.isEmpty() ? new Intent(c, MainActivity.class) : new Intent(Intent.ACTION_VIEW, Uri.parse(link));
        show(c, (int) (System.currentTimeMillis() % 100000), title, preview(text) + "\n" + more, open);
    }

    static void failed(Context c, String text, String error, boolean willRetry) {
        String title = willRetry ? "Пост из очереди не опубликован, будет ещё попытка" : "Пост из очереди не опубликован";
        show(c, 7, title, error + "\n«" + preview(text) + "»", new Intent(c, MainActivity.class));
    }

    /** After an update the app is closed by Android: a note that it is done, tap to open. */
    static void updated(Context c, long build) {
        show(c, 9, "Blue Moecus обновлено", "Установлена сборка " + build + ". Нажмите, чтобы открыть.", new Intent(c, MainActivity.class));
    }

    private static String preview(String text) {
        String t = text.replace('\n', ' ').trim();
        return t.length() > 80 ? t.substring(0, 80) + "…" : t;
    }

    private static void show(Context c, int id, String title, String text, Intent open) {
        if (!allowed(c)) return;
        NotificationManager nm = manager(c);
        if (nm == null) return;
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(id, n);
    }
}
