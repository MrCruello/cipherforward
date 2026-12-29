package org.cipherforward.core.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

import org.cipherforward.core.mime.PgpMimeBuilder;

/** Remembers which messages were handled. Every change is on disk before the method returns. */
public final class StateStore {
    public static final class Failure {
        public final long uid;
        public final String reason;
        public final boolean retryRequested;

        Failure(long uid, String reason, boolean retryRequested) {
            this.uid = uid;
            this.reason = reason;
            this.retryRequested = retryRequested;
        }
    }

    private static final int MAX_REMEMBERED_BYTES = 1024 * 1024;

    private final File file;
    private final Properties p = new Properties();
    /** In memory only. */
    private byte[] lastSent;

    public StateStore(File file) throws IOException {
        this(file, null);
    }

    /** @param installId used if the file does not contain one yet; null means a new one */
    public StateStore(File file, String installId) throws IOException {
        this.file = file;
        if (file.exists()) {
            try (InputStream in = new FileInputStream(file)) {
                p.load(in);
            } catch (IllegalArgumentException e) {
                throw new IOException("The state file is damaged: " + file, e);
            }
        }
        if (p.getProperty("install.id") == null) {
            p.setProperty("install.id", installId == null ? PgpMimeBuilder.randomToken() : installId);
            save();
        }
    }

    public synchronized String installId() {
        return p.getProperty("install.id");
    }

    /** Keeps the encrypted message as it was handed to the server, unless it is large. */
    synchronized void rememberSent(byte[] message) {
        lastSent = message.length <= MAX_REMEMBERED_BYTES ? message : null;
    }

    /** The last message sent since the app was started, to compare it with what arrived; null if there is none. */
    public synchronized byte[] lastSent() {
        return lastSent;
    }

    /** Identifies the watched folder, so that switching accounts starts afresh. */
    public synchronized String mailbox() {
        return p.getProperty("mailbox", "");
    }

    public synchronized long uidValidity() {
        return number("uid.validity");
    }

    public synchronized long lastUid() {
        return number("uid.last");
    }

    /** Arrival time of the newest handled message, or of the baseline. */
    public synchronized long lastReceivedAt() {
        return number("received.last");
    }

    public synchronized long attempts(long uid) {
        return number("attempt.uid") == uid ? number("attempt.count") : 0;
    }

    private long number(String key) {
        try {
            return Long.parseLong(p.getProperty(key, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    synchronized void startFrom(String mailbox, long uidValidity, long uid, long receivedAt) throws IOException {
        p.setProperty("mailbox", mailbox);
        p.setProperty("uid.validity", String.valueOf(uidValidity));
        p.setProperty("uid.last", String.valueOf(uid));
        p.setProperty("received.last", String.valueOf(receivedAt));
        p.keySet().removeIf(k -> k.toString().matches("(failed|retry|attempt|erase)\\..*"));
        save();
    }

    synchronized void markDone(long uid, long receivedAt) throws IOException {
        if (uid > lastUid()) {
            p.setProperty("uid.last", String.valueOf(uid));
            p.setProperty("received.last", String.valueOf(receivedAt > 0 ? receivedAt : lastReceivedAt()));
        }
        p.remove("failed." + uid);
        p.remove("retry." + uid);
        p.remove("attempt.uid");
        p.remove("attempt.count");
        save();
    }

    /** Like {@link #markDone}, and notes in the same step that the original still has to be erased. */
    synchronized void markSent(long uid, long receivedAt, boolean erase) throws IOException {
        if (erase) {
            p.setProperty("erase." + uid, "0");
        }
        markDone(uid, receivedAt);
    }

    /** Forwarded messages whose original still has to be erased. */
    synchronized List<Long> toErase() {
        List<Long> result = new ArrayList<>();
        for (String k : p.stringPropertyNames()) {
            if (k.startsWith("erase.")) {
                result.add(Long.parseLong(k.substring(6)));
            }
        }
        result.sort(null);
        return result;
    }

    synchronized void doneErasing(long uid) throws IOException {
        p.remove("erase." + uid);
        save();
    }

    /** Returns how often erasing this one has failed, including now. */
    synchronized long countEraseFailure(long uid) throws IOException {
        long n = number("erase." + uid) + 1;
        p.setProperty("erase." + uid, String.valueOf(n));
        save();
        return n;
    }

    synchronized void markFailed(long uid, long receivedAt, String reason) throws IOException {
        markDone(uid, receivedAt);
        p.setProperty("failed." + uid, reason);
        save();
    }

    synchronized void countAttempt(long uid) throws IOException {
        p.setProperty("attempt.count", String.valueOf(attempts(uid) + 1));
        p.setProperty("attempt.uid", String.valueOf(uid));
        save();
    }

    public synchronized List<Failure> failures() {
        Map<Long, Failure> sorted = new TreeMap<>();
        for (String k : p.stringPropertyNames()) {
            if (k.startsWith("failed.")) {
                long uid = Long.parseLong(k.substring(7));
                sorted.put(uid, new Failure(uid, p.getProperty(k), p.getProperty("retry." + uid) != null));
            }
        }
        return new ArrayList<>(sorted.values());
    }

    /** Queues all failed messages for another try at the next check. */
    public synchronized void retryFailures() throws IOException {
        for (Failure f : failures()) {
            p.setProperty("retry." + f.uid, "true");
        }
        save();
    }

    public synchronized void forgetFailures() throws IOException {
        p.keySet().removeIf(k -> k.toString().startsWith("failed.") || k.toString().startsWith("retry."));
        save();
    }

    private void save() throws IOException {
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            p.store(out, null);
            out.getFD().sync();
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
