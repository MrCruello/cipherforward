package org.cipherforward.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.io.IOException;

/** Resumes forwarding after a restart or an app update. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            try {
                Schedule.apply(context);
            } catch (IOException e) {
                App.of(context).showProblem(String.valueOf(e.getMessage()));
            }
        }
    }
}
