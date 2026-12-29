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

    /** @param changed the id of a mailbox whose settings changed, so that it starts anew; null if it is not only one */
    static void apply(Context c, String changed) throws IOException {
        boolean any = false;
        boolean instant = false;
        IOException damaged = null;
        for (Profile p : App.of(c).profiles().list()) {
            try {
                if (p.enabled()) {
                    any = true;
                    instant |= p.settings().syncMode == SyncMode.INSTANT;
                }
            } catch (IOException e) {
                damaged = e; // The others go on.
            }
        }
        WorkManager wm = WorkManager.getInstance(c);
        Intent watch = new Intent(c, WatchService.class);
        if (any) {
            // Also runs in instant mode, to wake or replace a connection that Android put to sleep.
            wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                new PeriodicWorkRequest.Builder(SyncWorker.class, 15, TimeUnit.MINUTES).setConstraints(online())
                    .build());
        } else {
            wm.cancelUniqueWork(PERIODIC);
            wm.cancelUniqueWork(NOW);
        }
        if (instant) {
            try {
                ContextCompat.startForegroundService(c, watch.putExtra(WatchService.CHANGED, changed));
            } catch (IllegalStateException e) {
                // Android refuses this from the background; the periodic check still forwards.
            }
        } else {
            c.stopService(watch);
            if (any) {
                // After a check that may be running: that one does not know a new mailbox yet.
                check(c, ExistingWorkPolicy.APPEND_OR_REPLACE);
            }
        }
        if (damaged != null) {
            throw damaged;
        }
    }

    static void checkNow(Context c) {
        check(c, ExistingWorkPolicy.KEEP);
    }

    /** Runs at once, even without a network, so that the user sees the result or the error. */
    private static void check(Context c, ExistingWorkPolicy policy) {
        WorkManager.getInstance(c).enqueueUniqueWork(NOW, policy,
            new OneTimeWorkRequest.Builder(SyncWorker.class).addTag(NOW).build());
    }
}
