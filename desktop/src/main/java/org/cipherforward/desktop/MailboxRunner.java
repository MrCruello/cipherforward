package org.cipherforward.desktop;

import java.awt.Color;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.swing.SwingUtilities;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;

/** Forwards the mail of one mailbox, independently of the others. All methods belong to the window's thread. */
final class MailboxRunner implements EngineListener {
    interface Owner {
        /** Something that is displayed has changed. */
        void changed();

        void event(MailboxRunner from, Level level, String text);

        void problem(MailboxRunner from, String text);
    }

    interface Job {
        void run() throws IOException, ForwardException;
    }

    final Profile profile;
    private final Owner owner;
    /** Runs everything that may block, one at a time: this also guarantees that only one engine exists. */
    private final ExecutorService worker;
    private volatile ForwardingEngine engine;
    private Thread engineThread;

    private boolean running;
    private State state = State.STOPPED;
    private String detail = "";

    MailboxRunner(Profile profile, Owner owner) {
        this.profile = profile;
        this.owner = owner;
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "mailbox-" + profile.id());
            t.setDaemon(true);
            return t;
        });
    }

    // ---- What is displayed

    boolean running() {
        return running;
    }

    State state() {
        return state;
    }

    String text() {
        switch (state) {
            case WATCHING: return "Watching for new mail";
            case FORWARDING: return "Forwarding...";
            case CONNECTING: return "Connecting...";
            case RETRYING: return "Will retry: " + detail;
            case ERROR: return "Not forwarding: " + detail;
            default: return "Stopped";
        }
    }

    Color color() {
        switch (state) {
            case WATCHING:
            case FORWARDING: return Ui.GOOD;
            case CONNECTING:
            case RETRYING: return Ui.BUSY;
            case ERROR: return Ui.BAD;
            default: return Color.DARK_GRAY;
        }
    }

    private void show(State s, String d) {
        state = s;
        detail = d;
        owner.changed();
    }

    // ---- Engine

    /** Runs a job, then something on the window's thread if the job succeeded. */
    void background(Job job, Runnable whenDone) {
        worker.execute(() -> {
            try {
                job.run();
            } catch (IOException | ForwardException e) {
                SwingUtilities.invokeLater(() -> owner.problem(this, e.getMessage()));
                return;
            }
            SwingUtilities.invokeLater(whenDone);
        });
    }

    /** Also replaces a running engine, to use changed settings. */
    void start() {
        running = true;
        show(State.CONNECTING, "");
        background(() -> {
            stopEngine();
            ForwardingEngine e;
            try {
                profile.setEnabled(true);
                e = profile.engine(this);
            } catch (IOException | ForwardException problem) {
                SwingUtilities.invokeLater(() -> {
                    running = false;
                    show(State.ERROR, problem.getMessage());
                });
                throw problem;
            }
            engine = e;
            engineThread = new Thread(e::run, "engine-" + profile.id());
            engineThread.start();
        }, owner::changed);
    }

    void stop() {
        running = false;
        background(() -> {
            profile.setEnabled(false);
            stopEngine();
        }, () -> {
            if (!running) {
                show(State.STOPPED, "");
            }
        });
    }

    /** Ends the engine but keeps the "enabled" setting, so that forwarding resumes later. */
    void pause(Runnable whenDone) {
        running = false;
        background(this::stopEngine, whenDone);
    }

    /** Ends everything for good. The result is done when the engine has ended. */
    Future<?> shutdown() {
        Future<?> ended = worker.submit(this::stopEngine);
        worker.shutdown();
        return ended;
    }

    void checkNow() {
        ForwardingEngine current = engine;
        if (current != null) {
            current.checkNow();
        }
    }

    /** Waits for the old engine to end: two at once would send duplicates. Only called on the worker thread. */
    private void stopEngine() {
        if (engine != null) {
            engine.stop();
            try {
                engineThread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            engine = null;
        }
    }

    @Override
    public void onState(State s, String d) {
        SwingUtilities.invokeLater(() -> show(s, d));
    }

    @Override
    public void onEvent(Level level, String text) {
        profile.log().add(level, text);
        SwingUtilities.invokeLater(() -> owner.event(this, level, text));
    }
}
