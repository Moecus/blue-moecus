package com.moecus.threader;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/**
 * The queue's alarm: publishes the item that is due ({@link Queue#runDue}), with the phone
 * kept awake meanwhile. Also, after the phone restarts, the app is updated or the time or
 * time zone changes, works out the times again and sets the alarm (alarms do not survive a
 * restart).
 */
public class QueueReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        PendingResult result = goAsync();
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock lock = pm == null ? null : pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BlueMoecus:queue");
        if (lock != null) lock.acquire(55_000);
        String action = intent == null ? null : intent.getAction();
        new Thread(() -> {
            try {
                if (Queue.ACTION.equals(action)) Queue.runDue(app);
                else Queue.refresh(app);
                if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) Notifier.updated(app, Updater.currentVersion(app));
            } finally {
                if (lock != null && lock.isHeld()) lock.release();
                result.finish();
            }
        }, "queue").start();
    }
}
