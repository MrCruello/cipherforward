package org.cipherforward.android;

import java.io.IOException;
import java.util.concurrent.locks.ReentrantLock;

import org.cipherforward.core.config.Profile;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;

/** What is shared about one mailbox. It exists as long as the process, also if the mailbox is removed. */
final class Mailbox implements EngineListener {
    final String id;
    /** Only the holder may run an engine for this mailbox: two at once would forward everything twice. */
    final ReentrantLock lock = new ReentrantLock();
    /** The running engine. Only changed by the holder of the lock. */
    volatile ForwardingEngine engine;
    /** True if the engine stays connected, and not only for one check. */
    volatile boolean watched;
    volatile State state = State.STOPPED;
    volatile String detail = "";
    private final App app;

    Mailbox(App app, String id) {
        this.app = app;
        this.id = id;
    }

    /** Null if it was removed. */
    Profile profile() throws IOException {
        return app.profiles().find(id);
    }

    /** Returns false if nothing is watching this mailbox. */
    boolean checkIfWatched() {
        ForwardingEngine e = engine;
        if (e == null || !watched) {
            return false;
        }
        new Thread(e::checkNow, "check-now").start();
        return true;
    }

    /** Separate from the first notification, which belongs to the service. */
    int notificationId() {
        return 1 + Integer.parseInt(id);
    }

    @Override
    public void onState(State s, String d) {
        if (s == State.STOPPED && state == State.ERROR) {
            return; // What the user has to solve stays visible until the next attempt.
        }
        state = s;
        detail = d;
        if (s == State.WATCHING) {
            app.clearProblem(this);
        }
        app.notifyObserver();
    }

    @Override
    public void onEvent(Level level, String text) {
        try {
            Profile p = profile();
            if (p == null) {
                return;
            }
            p.log().add(level, text);
        } catch (IOException e) {
            // Without storage there is no history to add to.
        }
        if (level == Level.ERROR) {
            app.showProblem(this, text);
        }
        app.notifyObserver();
    }
}
