package org.cipherforward.android;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.IOException;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.ForwardException.Kind;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;

/** One check for new mail. */
public final class SyncWorker extends Worker {
    private volatile ForwardingEngine engine;

    public SyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        App app = App.of(getApplicationContext());
        // The mail library finds its parts through this class loader.
        Thread.currentThread().setContextClassLoader(App.class.getClassLoader());
        if (WatchService.checkNow() || !app.engineLock.tryLock()) {
            return Result.success();
        }
        try {
            if (!app.profile().enabled()) {
                return Result.success();
            }
            ForwardingEngine e = app.profile().engine(app);
            engine = e;
            if (!isStopped()) {
                e.syncOnce();
            }
            return Result.success();
        } catch (ForwardException e) {
            // The engine has already reported it. Repeating a rejected login early could lock the account.
            // A waiting retry of a manual check would swallow further taps; the periodic check retries instead.
            return e.kind() == Kind.AUTH || e.kind() == Kind.CONFIG || getTags().contains(Schedule.NOW)
                ? Result.success() : Result.retry();
        } catch (IOException e) {
            app.onEvent(EngineListener.Level.ERROR, String.valueOf(e.getMessage()));
            return Result.success();
        } finally {
            engine = null;
            app.engineLock.unlock();
        }
    }

    @Override
    public void onStopped() {
        ForwardingEngine e = engine;
        if (e != null) {
            // Closing waits for the network, which is not allowed on this thread.
            new Thread(e::stop, "sync-stop").start();
        }
    }
}
