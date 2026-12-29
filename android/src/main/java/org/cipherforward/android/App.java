package org.cipherforward.android;

import android.Manifest;
import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.core.app.NotificationCompat;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Profiles;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.config.Settings.SyncMode;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;

/** Holds what the screen, the periodic check and the watching service share. */
public final class App extends Application {
    static final String CHANNEL_WATCH = "watch";
    private static final String CHANNEL_PROBLEMS = "problems";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Mailbox> mailboxes = new HashMap<>();
    private Profiles profiles;
    private Runnable observer;

    static App of(Context c) {
        return (App) c.getApplicationContext();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_WATCH, getString(R.string.channel_watch),
            NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_PROBLEMS, getString(R.string.channel_problems),
            NotificationManager.IMPORTANCE_DEFAULT));
    }

    synchronized Profiles profiles() throws IOException {
        if (profiles == null) {
            profiles = new Profiles(new File(getFilesDir(), "profile"), AndroidSecrets::new);
        }
        return profiles;
    }

    synchronized Mailbox mailbox(String id) {
        return mailboxes.computeIfAbsent(id, i -> new Mailbox(this, i));
    }

    /** The speed is common to all mailboxes. */
    void setSyncMode(SyncMode mode) throws IOException {
        for (Profile p : profiles().list()) {
            Settings s = p.settings();
            if (s.syncMode != mode) {
                s.syncMode = mode;
                p.saveSettings(s);
            }
        }
    }

    /** Stops forwarding a mailbox and deletes what is stored about it, once its engine has ended. */
    void remove(Profile p) throws IOException {
        Mailbox m = mailbox(p.id());
        p.setEnabled(false);
        Schedule.apply(this, p.id());
        new Thread(() -> {
            ForwardingEngine e = m.engine;
            if (e != null) {
                e.stop();
            }
            m.lock.lock();
            try {
                profiles().remove(p);
                m.state = EngineListener.State.STOPPED;
                m.detail = "";
                clearProblem(m);
            } catch (IOException problem) {
                m.onEvent(EngineListener.Level.ERROR, String.valueOf(problem.getMessage()));
            } finally {
                m.lock.unlock();
            }
            notifyObserver();
        }, "remove").start();
    }

    /** Called on the main thread whenever something changes, while the screen is visible. */
    void observe(Runnable r) {
        observer = r;
    }

    void notifyObserver() {
        main.post(() -> {
            if (observer != null) {
                observer.run();
            }
        });
    }

    /** The same intent as the app icon's, so that it returns to an open setup instead of covering it. */
    PendingIntent openScreen() {
        Intent icon = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, icon, PendingIntent.FLAG_IMMUTABLE);
    }

    void clearProblem(Mailbox m) {
        getSystemService(NotificationManager.class).cancel(m.notificationId());
    }

    void showProblem(Mailbox m, String text) {
        String title = getString(R.string.problem_title);
        try {
            Profile p = m.profile();
            if (p != null && profiles().list().size() > 1) {
                title = getString(R.string.problem_title_one, p.name());
            }
        } catch (IOException e) {
            // The general title is right as well.
        }
        showProblem(m.notificationId(), title, text);
    }

    void showProblem(int id, String title, String text) {
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        getSystemService(NotificationManager.class).notify(id,
            new NotificationCompat.Builder(this, CHANNEL_PROBLEMS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openScreen())
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build());
    }
}
