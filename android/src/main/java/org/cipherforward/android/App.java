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
import java.util.concurrent.locks.ReentrantLock;

import org.cipherforward.core.config.Profile;
import org.cipherforward.core.engine.EngineListener;

/** Holds what the screen, the periodic check and the watching service share. */
public final class App extends Application implements EngineListener {
    static final String CHANNEL_WATCH = "watch";
    private static final String CHANNEL_PROBLEMS = "problems";
    private static final int PROBLEM_ID = 2;

    /** Only the holder may run an engine: two at once would forward everything twice. */
    final ReentrantLock engineLock = new ReentrantLock();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Profile profile;
    private Runnable observer;
    volatile State state = State.STOPPED;
    volatile String detail = "";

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

    synchronized Profile profile() throws IOException {
        if (profile == null) {
            File dir = new File(getFilesDir(), "profile");
            profile = new Profile(dir, new AndroidSecrets(dir));
        }
        return profile;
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

    @Override
    public void onState(State s, String d) {
        state = s;
        detail = d;
        if (s == State.WATCHING) {
            getSystemService(NotificationManager.class).cancel(PROBLEM_ID);
        }
        notifyObserver();
    }

    @Override
    public void onEvent(Level level, String text) {
        try {
            profile().log().add(level, text);
        } catch (IOException e) {
            // Without storage there is no history to add to.
        }
        if (level == Level.ERROR) {
            showProblem(text);
        }
        notifyObserver();
    }

    /** The same intent as the app icon's, so that it returns to an open setup instead of covering it. */
    PendingIntent openScreen() {
        Intent icon = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, icon, PendingIntent.FLAG_IMMUTABLE);
    }

    void showProblem(String text) {
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        getSystemService(NotificationManager.class).notify(PROBLEM_ID,
            new NotificationCompat.Builder(this, CHANNEL_PROBLEMS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.problem_title))
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openScreen())
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build());
    }
}
