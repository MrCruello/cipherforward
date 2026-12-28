package org.cipherforward.android;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import java.io.IOException;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;

/** Keeps a connection open so that mail is forwarded as soon as it arrives. */
public final class WatchService extends Service {
    private static volatile ForwardingEngine current;

    private volatile Thread thread;
    private PowerManager.WakeLock wakeLock;
    private volatile boolean destroyed;
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network n) {
            checkNow();
        }
    };

    /** Returns false if the service is not running. */
    static boolean checkNow() {
        ForwardingEngine e = current;
        if (e == null) {
            return false;
        }
        new Thread(e::checkNow, "check-now").start();
        return true;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ServiceCompat.startForeground(this, 1, new NotificationCompat.Builder(this, App.CHANNEL_WATCH)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.watching))
                .setContentIntent(App.of(this).openScreen())
                .setOngoing(true)
                .build(),
            Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0);
        wakeLock = getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cipherforward:forwarding");
        wakeLock.setReferenceCounted(false);
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        // Called again after settings changed: replace the engine.
        Thread oldThread = thread;
        thread = new Thread(() -> run(oldThread), "engine");
        thread.setContextClassLoader(App.class.getClassLoader());
        thread.start();
        return START_STICKY;
    }

    private void run(Thread oldThread) {
        App app = App.of(this);
        if (oldThread != null) {
            try {
                // Repeated because the old thread may only just be creating its engine.
                while (oldThread.isAlive()) {
                    ForwardingEngine old = current;
                    if (old != null) {
                        old.stop();
                    }
                    oldThread.join(500);
                }
            } catch (InterruptedException e) {
                return;
            }
        }
        // Waits for a periodic check that may still be running.
        app.engineLock.lock();
        try {
            if (destroyed || Thread.currentThread() != thread) {
                return;
            }
            ForwardingEngine e = app.profile().engine(new AwakeWhileBusy(app));
            current = e;
            if (!destroyed) {
                e.run();
            }
        } catch (ForwardException | IOException e) {
            app.onState(EngineListener.State.ERROR, e.getMessage());
            app.onEvent(EngineListener.Level.ERROR, String.valueOf(e.getMessage()));
        } finally {
            current = null;
            wakeLock.release();
            app.engineLock.unlock();
        }
    }

    /** Keeps the processor running from the moment mail arrives until it has been sent. */
    private final class AwakeWhileBusy implements EngineListener {
        private final App app;

        AwakeWhileBusy(App app) {
            this.app = app;
        }

        @Override
        public void onState(State state, String detail) {
            if (state == State.CONNECTING || state == State.FORWARDING) {
                wakeLock.acquire(5 * 60_000L);
            } else {
                wakeLock.release();
            }
            app.onState(state, detail);
        }

        @Override
        public void onEvent(Level level, String text) {
            app.onEvent(level, text);
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        ForwardingEngine e = current;
        if (e != null) {
            new Thread(e::stop, "watch-stop").start();
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
