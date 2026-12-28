package org.cipherforward.android;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.provider.Settings;

/** Android delays background work of apps that it may restrict to save battery. */
final class Battery {
    private Battery() {
    }

    static boolean unrestricted(Context c) {
        return c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName());
    }

    static void openSettings(Context c) {
        try {
            c.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (ActivityNotFoundException e) {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }
}
