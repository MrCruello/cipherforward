package org.cipherforward.core.engine;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.ForwardException.Kind;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.engine.EngineListener.Level;
import org.cipherforward.core.engine.EngineListener.State;
import org.cipherforward.core.mail.Credentials;
import org.cipherforward.core.mail.ImapMailSource;
import org.cipherforward.core.mail.MailSender;
import org.cipherforward.core.mail.MailSource;
import org.cipherforward.core.mail.MailSource.Incoming;
import org.cipherforward.core.mail.SmtpMailSender;
import org.cipherforward.core.mime.PgpMimeBuilder;
import org.cipherforward.core.mime.RawMessage;
import org.cipherforward.core.pgp.RecipientKey;

/**
 * Watches one folder and forwards every new message, encrypted, to one address.
 *
 * <p>A message counts as handled only after the outgoing server accepted it, so a crash can at worst cause a
 * duplicate, never a silent loss. There is no code path that sends unencrypted content.
 */
public final class ForwardingEngine {
    static final int MAX_TRANSIENT_ATTEMPTS = 8;
    /** After this many refusals in a row the server, not the message, is the likely problem. */
    static final int MAX_REFUSALS_IN_A_ROW = 3;
    static final int MAX_ERASE_ATTEMPTS = 20;
    private static final long IDLE_REFRESH_MS = TimeUnit.MINUTES.toMillis(9);
    private static final long FIRST_BACKOFF_MS = TimeUnit.SECONDS.toMillis(15);
    private static final long MAX_BACKOFF_MS = TimeUnit.MINUTES.toMillis(15);

    /** Shared by all engines: several large messages at once could use up the memory of a phone. */
    private static final ReentrantLock ONE_MESSAGE = new ReentrantLock(true);

    private final Settings settings;
    private final RecipientKey key;
    private final StateStore state;
    private final EngineListener listener;
    private final MailSource source;
    private final MailSender sender;
    private final PgpMimeBuilder builder;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private volatile boolean stopped;
    private boolean checkRequested;
    private int refusalsInARow;

    public ForwardingEngine(Settings settings, Credentials credentials, RecipientKey key, StateStore state,
                            EngineListener listener) {
        this(settings, key, state, listener, new ImapMailSource(settings, credentials),
            new SmtpMailSender(settings, credentials));
    }

    ForwardingEngine(Settings settings, RecipientKey key, StateStore state, EngineListener listener,
                     MailSource source, MailSender sender) {
        this.settings = settings;
        this.key = key;
        this.state = state;
        this.listener = listener;
        this.source = source;
        this.sender = sender;
        this.builder = new PgpMimeBuilder(settings, key, state.installId());
    }

    /** Checks settings and both logins without touching any message. */
    public void testConnections() throws ForwardException {
        requireUsableSetup();
        try {
            source.connect();
            sender.connect();
        } finally {
            closeAll();
        }
    }

    /** Sends an encrypted test message to the destination. */
    public void sendTestMessage() throws ForwardException {
        requireUsableSetup();
        try {
            send(builder.testMessage());
        } finally {
            closeAll();
        }
    }

    /** Connects, forwards everything new and disconnects. Returns the number of messages forwarded. */
    public int syncOnce() throws ForwardException {
        try {
            requireUsableSetup();
            listener.onState(State.CONNECTING, "");
            source.connect();
            int n = forwardNew();
            listener.onState(State.WATCHING, "");
            return n;
        } catch (ForwardException e) {
            report(e, isFatal(e) ? State.ERROR : State.RETRYING);
            throw e;
        } finally {
            closeAll();
        }
    }

    /** Watches until {@link #stop()} is called, reconnecting as needed. */
    public void run() {
        long backoff = FIRST_BACKOFF_MS;
        while (!stopped) {
            try {
                requireUsableSetup();
                listener.onState(State.CONNECTING, "");
                source.connect();
                while (!stopped) {
                    forwardNew();
                    backoff = FIRST_BACKOFF_MS;
                    // Free the outgoing connection; servers drop idle ones anyway.
                    sender.close();
                    listener.onState(State.WATCHING, "");
                    source.waitForMail(IDLE_REFRESH_MS);
                }
            } catch (ForwardException e) {
                if (stopped) {
                    break;
                }
                boolean fatal = isFatal(e);
                report(e, fatal ? State.ERROR : State.RETRYING);
                // Repeating a rejected login quickly can lock the account.
                pause(fatal ? MAX_BACKOFF_MS : backoff);
                backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
            } catch (RuntimeException e) {
                if (stopped) {
                    break;
                }
                report(new ForwardException(Kind.NETWORK, "Unexpected problem ("
                    + e.getClass().getSimpleName() + "); trying again."), State.RETRYING);
                pause(backoff);
                backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
            } finally {
                closeAll();
            }
        }
        listener.onState(State.STOPPED, "");
    }

    /** Ends {@link #run()} from another thread. The engine cannot be restarted. */
    public void stop() {
        stopped = true;
        signal();
        closeAll();
    }

    /** Asks a running engine to check for mail now, skipping any waiting time. */
    public void checkNow() {
        signal();
        source.wake();
    }

    private void signal() {
        lock.lock();
        try {
            checkRequested = true;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    private void pause(long millis) {
        lock.lock();
        try {
            checkRequested = false;
            long nanos = TimeUnit.MILLISECONDS.toNanos(millis);
            while (!checkRequested && !stopped && nanos > 0) {
                nanos = changed.awaitNanos(nanos);
            }
        } catch (InterruptedException e) {
            stopped = true;
            Thread.currentThread().interrupt();
        } finally {
            lock.unlock();
        }
    }

    /** Problems that only the user can solve. */
    private static boolean isFatal(ForwardException e) {
        return e.kind() == Kind.AUTH || e.kind() == Kind.CONFIG;
    }

    private void closeAll() {
        sender.close();
        source.close();
    }

    private void report(ForwardException e, State s) {
        listener.onState(s, e.getMessage());
        listener.onEvent(s == State.ERROR ? Level.ERROR : Level.WARNING, e.getMessage());
    }

    private void requireUsableSetup() throws ForwardException {
        List<String> problems = settings.problems();
        if (!problems.isEmpty()) {
            throw new ForwardException(Kind.CONFIG, String.join(" ", problems));
        }
        key.checkUsable(settings.requirePostQuantum);
    }

    private int forwardNew() throws ForwardException {
        try {
            prepareState();
            for (long uid : state.toErase()) {
                if (stopped) {
                    return 0;
                }
                if (settings.afterForward.erases()) {
                    erase(uid);
                } else {
                    state.doneErasing(uid); // the user changed their mind
                }
            }
            int forwarded = 0;
            for (StateStore.Failure f : state.failures()) {
                if (f.retryRequested && !stopped) {
                    forwarded += handle(new Incoming(f.uid, 0, 0)) ? 1 : 0;
                }
            }
            List<Incoming> batch = source.newerThan(state.lastUid());
            while (!batch.isEmpty() && !stopped) {
                for (Incoming m : batch) {
                    if (stopped) {
                        return forwarded;
                    }
                    forwarded += handle(m) ? 1 : 0;
                }
                batch = source.newerThan(state.lastUid());
            }
            return forwarded;
        } catch (IOException e) {
            // Without a record of what was sent we would send duplicates forever, so stop here.
            throw new ForwardException(Kind.CONFIG, "Cannot save progress: " + e.getMessage(), e);
        }
    }

    /** Establishes where to start: at "now" the first time, or after the server renumbered the folder. */
    private void prepareState() throws ForwardException, IOException {
        String mailbox = settings.imapUser + "@" + settings.imapHost + "/" + settings.imapFolder;
        long validity = source.uidValidity();
        if (!mailbox.equals(state.mailbox())) {
            state.startFrom(mailbox, validity, source.highestUid(), System.currentTimeMillis());
            listener.onEvent(Level.INFO, "Started watching. Mail that arrives from now on is forwarded.");
        } else if (validity != state.uidValidity()) {
            // Message numbers are meaningless now; continue by arrival time instead. When in doubt, a message is
            // sent twice rather than missed.
            long since = state.lastReceivedAt();
            long last = 0;
            for (Incoming m : source.newerThan(0)) {
                if (m.receivedAt >= since) {
                    break;
                }
                last = m.uid;
            }
            if (!state.failures().isEmpty()) {
                listener.onEvent(Level.WARNING, "The list of failed messages was cleared because the server "
                    + "renumbered the mailbox.");
            }
            if (!state.toErase().isEmpty()) {
                listener.onEvent(Level.WARNING, "Some forwarded originals stay in the mailbox, because the server "
                    + "renumbered it before they could be erased.");
            }
            state.startFrom(mailbox, validity, last, since);
            listener.onEvent(Level.WARNING, "The server renumbered the mailbox; continuing by arrival time. "
                + "A message may be forwarded twice.");
        }
    }

    /** Returns true if the message was forwarded, false if it was skipped or recorded as failed. */
    private boolean handle(Incoming m) throws ForwardException, IOException {
        // Checked per message because a key can expire while we are running.
        key.checkUsable(settings.requirePostQuantum);
        listener.onState(State.FORWARDING, "");
        if (!awaitTurn()) {
            return false;
        }
        try {
            tooLarge(m.size);
            byte[] data = source.fetch(m.uid);
            if (data == null) {
                state.markDone(m.uid, m.receivedAt);
                listener.onEvent(Level.WARNING, label(m) + " was deleted before it could be forwarded.");
                return false;
            }
            tooLarge(data.length);
            RawMessage raw = new RawMessage(data);
            if (PgpMimeBuilder.isLoop(raw, state.installId())) {
                state.markDone(m.uid, m.receivedAt);
                listener.onEvent(Level.WARNING, label(m) + " was skipped: it is a copy or bounce of a message this "
                    + "app sent.");
                return false;
            }
            send(builder.forward(raw));
            state.markSent(m.uid, m.receivedAt, settings.afterForward.erases());
            refusalsInARow = 0;
            listener.onEvent(Level.INFO, label(m) + " was encrypted and forwarded ("
                + Math.max(1, data.length / 1024) + " KB).");
        } catch (ForwardException e) {
            handleFailure(m, e);
            return false;
        } catch (RuntimeException | OutOfMemoryError e) {
            // A malformed or huge message must not stop the watcher.
            handleFailure(m, new ForwardException(Kind.MESSAGE, "It could not be processed ("
                + e.getClass().getSimpleName() + ")."));
            return false;
        } finally {
            ONE_MESSAGE.unlock();
        }
        afterForward(m);
        return true;
    }

    /** Waits until no other engine processes a message. Returns false if this one was stopped meanwhile. */
    private boolean awaitTurn() {
        try {
            while (!stopped) {
                if (ONE_MESSAGE.tryLock(200, TimeUnit.MILLISECONDS)) {
                    return true;
                }
            }
        } catch (InterruptedException e) {
            stopped = true;
            Thread.currentThread().interrupt();
        }
        return false;
    }

    private void send(byte[] message) throws ForwardException {
        sender.send(message);
        state.rememberSent(message);
    }

    private void tooLarge(long size) throws ForwardException {
        if (size > settings.maxMessageMb * 1024L * 1024L) {
            throw new ForwardException(Kind.MESSAGE, "It is larger than the limit of " + settings.maxMessageMb
                + " MB.");
        }
    }

    private void handleFailure(Incoming m, ForwardException e) throws ForwardException, IOException {
        if (e.kind() == Kind.TRANSIENT) {
            state.countAttempt(m.uid);
            if (state.attempts(m.uid) < MAX_TRANSIENT_ATTEMPTS) {
                throw e;
            }
        } else if (e.kind() != Kind.MESSAGE) {
            throw e;
        }
        boolean refusedByServer = e.getCause() != null;
        if (refusedByServer && ++refusalsInARow >= MAX_REFUSALS_IN_A_ROW
            && state.attempts(m.uid) < MAX_TRANSIENT_ATTEMPTS) {
            state.countAttempt(m.uid);
            throw new ForwardException(Kind.CONFIG, "The outgoing server keeps refusing messages, so forwarding is "
                + "paused. Last reason: " + e.getMessage(), e);
        }
        state.markFailed(m.uid, m.receivedAt, e.getMessage());
        listener.onEvent(Level.ERROR, label(m) + " could not be forwarded. " + e.getMessage());
    }

    /** Runs after the message is safely sent, so problems here must not cause it to be sent again. */
    private void afterForward(Incoming m) throws IOException {
        if (settings.afterForward.erases()) {
            erase(m.uid);
            return;
        }
        try {
            if (settings.afterForward == Settings.AfterForward.MARK_READ) {
                source.markRead(m.uid);
            } else if (settings.afterForward == Settings.AfterForward.MOVE) {
                source.move(m.uid, settings.moveFolder);
            }
        } catch (ForwardException e) {
            listener.onEvent(Level.WARNING, label(m) + " was forwarded, but: " + e.getMessage());
        }
    }

    /** Only for messages that were forwarded. A failure is noted, so that the next check tries again. */
    private void erase(long uid) throws IOException {
        boolean permanent = settings.afterForward == Settings.AfterForward.DELETE;
        ForwardException problem;
        try {
            boolean found = permanent ? source.delete(uid) : source.trash(uid);
            state.doneErasing(uid);
            if (found) {
                listener.onEvent(Level.INFO, label(uid) + ": the original was "
                    + (permanent ? "deleted permanently." : "moved to the trash."));
            }
            return;
        } catch (ForwardException e) {
            problem = e;
        } catch (RuntimeException e) {
            problem = new ForwardException(Kind.NETWORK, "The original could not be erased ("
                + e.getClass().getSimpleName() + ")");
        }
        long failures = state.countEraseFailure(uid);
        if (problem.kind() == Kind.MESSAGE) {
            state.doneErasing(uid);
            listener.onEvent(Level.WARNING, label(uid) + " was forwarded, but: " + problem.getMessage());
        } else if (failures >= MAX_ERASE_ATTEMPTS) {
            state.doneErasing(uid);
            listener.onEvent(Level.WARNING, label(uid) + " was forwarded, but its original stays in the mailbox "
                + "after many attempts. " + problem.getMessage());
        } else if (failures == 1) {
            listener.onEvent(Level.WARNING, label(uid) + " was forwarded, but: " + problem.getMessage()
                + ". It is tried again at the next check.");
        }
    }

    private static String label(Incoming m) {
        return label(m.uid);
    }

    private static String label(long uid) {
        return String.format(Locale.ROOT, "Message #%d", uid);
    }
}
