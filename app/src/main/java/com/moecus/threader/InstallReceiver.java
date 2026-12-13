package com.moecus.threader;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** What Android's installer says about an update: it asks the user first, then reports the result. */
public class InstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(confirm);
            }
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Updater.state = "done";
            Updater.message = "Обновлено.";
        } else {
            Updater.state = "error";
            String why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Updater.message = status == PackageInstaller.STATUS_FAILURE_ABORTED ? "Установка отменена."
                    : "Android не установил обновление" + (why != null ? ": " + why : ".");
        }
    }
}
