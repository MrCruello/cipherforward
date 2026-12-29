package org.cipherforward.android;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.ForwardException.Kind;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;

/** One check for new mail in all mailboxes at the same time, so that a slow one does not hold up the others. */
public final class SyncWorker extends Worker {
    private final Set<ForwardingEngine> engines = ConcurrentHashMap.newKeySet();

    public SyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        App app = App.of(getApplicationContext());
        AtomicBoolean retry = new AtomicBoolean();
        List<Thread> threads = new ArrayList<>();
        try {
            for (Profile p : app.profiles().list()) {
                Mailbox m = app.mailbox(p.id());
                if (!m.checkIfWatched()) {
                    Thread t = new Thread(() -> {
                        if (!check(m)) {
                            retry.set(true);
                        }
                    }, "sync-" + m.id);
                    // The mail library finds its parts through this class loader.
                    t.setContextClassLoader(App.class.getClassLoader());
                    t.start();
                    threads.add(t);
                }
            }
        } catch (IOException e) {
            app.showProblem(2, app.getString(R.string.problem_title), String.valueOf(e.getMessage()));
        }
        for (Thread t : threads) {
            boolean ended = false;
            while (!ended) {
                try {
                    t.join();
                    ended = true;
                } catch (InterruptedException e) {
                    // Android stopped this work. The engines were told to stop, and are waited for.
                    stopEngines();
                }
            }
        }
        // A waiting retry of a manual check would swallow further taps; the periodic check retries instead.
        return retry.get() && !getTags().contains(Schedule.NOW) ? Result.retry() : Result.success();
    }

    /** Returns false if it makes sense to try again soon. */
    private boolean check(Mailbox m) {
        if (!m.lock.tryLock()) {
            return true;
        }
        ForwardingEngine e = null;
        try {
            Profile p = m.profile();
            if (p == null || !p.enabled()) {
                return true;
            }
            e = p.engine(m);
            engines.add(e);
            m.engine = e;
            if (!isStopped()) {
                e.syncOnce();
            }
            return true;
        } catch (ForwardException problem) {
            // The engine has already reported it. Repeating a rejected login early could lock the account.
            return problem.kind() == Kind.AUTH || problem.kind() == Kind.CONFIG;
        } catch (IOException problem) {
            m.onEvent(EngineListener.Level.ERROR, String.valueOf(problem.getMessage()));
            return true;
        } finally {
            m.engine = null;
            if (e != null) {
                engines.remove(e);
            }
            m.lock.unlock();
        }
    }

    private void stopEngines() {
        // Closing waits for the network, which is not allowed on every thread.
        for (ForwardingEngine e : engines) {
            new Thread(e::stop, "sync-stop").start();
        }
    }

    @Override
    public void onStopped() {
        stopEngines();
    }
}
