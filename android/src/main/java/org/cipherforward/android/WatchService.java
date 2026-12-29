package org.cipherforward.android;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;

/** Keeps a connection to each mailbox open so that mail is forwarded as soon as it arrives. */
public final class WatchService extends Service {
    static final String CHANGED = "changed";
    static final String RESUME = "resume";

    /** By mailbox id. Only used on the main thread. */
    private final Map<String, Watcher> watchers = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network n) {
            main.post(() -> watchers.values().forEach(w -> w.mailbox.checkIfWatched()));
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        show(1);
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
    }

    /** One notification for all mailboxes. */
    private void show(int count) {
        String text = count > 1 ? getResources().getQuantityString(R.plurals.watching_several, count, count)
            : getString(R.string.watching);
        ServiceCompat.startForeground(this, 1, new NotificationCompat.Builder(this, App.CHANNEL_WATCH)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(text)
                .setContentIntent(App.of(this).openScreen())
                .setOngoing(true)
                .build(),
            Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0);
    }

    /** Called again after changes: starts, replaces and ends connections, and leaves the others alone. */
    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        App app = App.of(this);
        String changed = intent == null ? null : intent.getStringExtra(CHANGED);
        boolean resume = intent != null && intent.getBooleanExtra(RESUME, false);
        Set<String> wanted = new HashSet<>();
        try {
            for (Profile p : app.profiles().list()) {
                try {
                    if (p.enabled()) {
                        wanted.add(p.id());
                    }
                } catch (IOException e) {
                    app.mailbox(p.id()).onEvent(EngineListener.Level.ERROR, String.valueOf(e.getMessage()));
                }
            }
        } catch (IOException e) {
            app.showProblem(2, getString(R.string.problem_title), String.valueOf(e.getMessage()));
        }
        for (String id : new ArrayList<>(watchers.keySet())) {
            Watcher w = watchers.get(id);
            // One that ended because of an error starts again if the user starts it, not if another one changes.
            if (!wanted.contains(id) || id.equals(changed) || changed == null && !w.thread.isAlive()
                && (!resume || Schedule.canResume(w.mailbox))) {
                w.stop();
                watchers.remove(id);
            }
        }
        for (String id : wanted) {
            if (!watchers.containsKey(id) && (!resume || Schedule.canResume(app.mailbox(id)))) {
                Watcher w = new Watcher(app.mailbox(id));
                watchers.put(id, w);
                w.thread.start();
            }
        }
        show(watchers.size());
        return START_STICKY;
    }

    /** Runs the engine of one mailbox. */
    private final class Watcher implements Runnable, EngineListener {
        final Mailbox mailbox;
        final Thread thread;
        private final PowerManager.WakeLock wakeLock;
        private volatile ForwardingEngine engine;
        private volatile boolean stopped;

        Watcher(Mailbox mailbox) {
            this.mailbox = mailbox;
            thread = new Thread(this, "engine-" + mailbox.id);
            // The mail library finds its parts through this class loader.
            thread.setContextClassLoader(App.class.getClassLoader());
            wakeLock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cipherforward:forwarding");
            wakeLock.setReferenceCounted(false);
        }

        void stop() {
            stopped = true;
            ForwardingEngine e = engine;
            if (e != null) {
                // Closing waits for the network, which is not allowed on this thread.
                new Thread(e::stop, "watch-stop").start();
            }
        }

        @Override
        public void run() {
            // Waits for the engine that this one replaces, or for a periodic check that may still be running.
            mailbox.lock.lock();
            try {
                Profile p = mailbox.profile();
                if (stopped || p == null) {
                    return;
                }
                ForwardingEngine e = p.engine(this);
                engine = e;
                mailbox.engine = e;
                mailbox.watched = true;
                if (!stopped) {
                    e.run();
                }
            } catch (ForwardException | IOException e) {
                mailbox.onState(State.ERROR, String.valueOf(e.getMessage()));
                mailbox.onEvent(Level.ERROR, String.valueOf(e.getMessage()));
            } finally {
                mailbox.watched = false;
                mailbox.engine = null;
                wakeLock.release();
                mailbox.lock.unlock();
            }
        }

        /** Keeps the processor running from the moment mail arrives until it has been sent. */
        @Override
        public void onState(State state, String detail) {
            if (state == State.CONNECTING || state == State.FORWARDING) {
                wakeLock.acquire(5 * 60_000L);
            } else {
                wakeLock.release();
            }
            mailbox.onState(state, detail);
        }

        @Override
        public void onEvent(Level level, String text) {
            mailbox.onEvent(level, text);
        }
    }

    @Override
    public void onDestroy() {
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        watchers.values().forEach(Watcher::stop);
        watchers.clear();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
