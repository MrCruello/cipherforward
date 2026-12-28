package org.cipherforward.android;

import android.content.Context;
import android.content.Intent;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import androidx.core.content.ContextCompat;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Settings.SyncMode;

/** Turns the stored settings into background work. */
final class Schedule {
    private static final String PERIODIC = "periodic";
    static final String NOW = "now";

    private Schedule() {
    }

    /**
     * Any network that offers internet access. The plain CONNECTED type also demands that Android could reach its own
     * check server, so on networks that block that server mail would silently never be forwarded.
     */
    private static Constraints online() {
        NetworkRequest any = new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
        return new Constraints.Builder().setRequiredNetworkRequest(any, NetworkType.CONNECTED).build();
    }

    static void apply(Context c) throws IOException {
        Profile p = App.of(c).profile();
        WorkManager wm = WorkManager.getInstance(c);
        if (!p.enabled()) {
            wm.cancelUniqueWork(PERIODIC);
            wm.cancelUniqueWork(NOW);
            c.stopService(new Intent(c, WatchService.class));
            return;
        }
        // Also runs in instant mode, to wake or replace a connection that Android put to sleep.
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            new PeriodicWorkRequest.Builder(SyncWorker.class, 15, TimeUnit.MINUTES).setConstraints(online()).build());
        if (p.settings().syncMode == SyncMode.INSTANT) {
            try {
                ContextCompat.startForegroundService(c, new Intent(c, WatchService.class));
            } catch (IllegalStateException e) {
                // Android refuses this from the background; the periodic check still forwards.
            }
        } else {
            c.stopService(new Intent(c, WatchService.class));
            checkNow(c);
        }
    }

    /** Runs at once, even without a network, so that the user sees the result or the error. */
    static void checkNow(Context c) {
        if (!WatchService.checkNow()) {
            WorkManager.getInstance(c).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP,
                new OneTimeWorkRequest.Builder(SyncWorker.class).addTag(NOW).build());
        }
    }
}
