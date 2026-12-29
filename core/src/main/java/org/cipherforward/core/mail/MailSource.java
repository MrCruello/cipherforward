package org.cipherforward.core.mail;

import java.util.List;

import org.cipherforward.core.ForwardException;

/** The watched mailbox folder. Used from one thread, except {@link #wake()} and {@link #close()}. */
public interface MailSource extends AutoCloseable {
    final class Incoming {
        public final long uid;
        public final long size;
        /** Server arrival time in milliseconds, or 0 if unknown. */
        public final long receivedAt;

        public Incoming(long uid, long size, long receivedAt) {
            this.uid = uid;
            this.size = size;
            this.receivedAt = receivedAt;
        }
    }

    void connect() throws ForwardException;

    long uidValidity() throws ForwardException;

    /** Highest UID currently in the folder or ever assigned, 0 if none. */
    long highestUid() throws ForwardException;

    /** Messages with a UID above the given one, oldest first. */
    List<Incoming> newerThan(long uid) throws ForwardException;

    /** The complete original message without marking it read, or null if it no longer exists. */
    byte[] fetch(long uid) throws ForwardException;

    void markRead(long uid) throws ForwardException;

    void move(long uid, String targetFolder) throws ForwardException;

    /**
     * Moves just this message to the trash. Returns false if it no longer exists.
     *
     * @throws ForwardException of kind MESSAGE if trying again would not help
     */
    boolean trash(long uid) throws ForwardException;

    /** Like {@link #trash}, but removes the message for good. */
    boolean delete(long uid) throws ForwardException;

    /** Blocks until new mail may have arrived, {@link #wake()} is called or the time is up. */
    void waitForMail(long maxMillis) throws ForwardException;

    void wake();

    @Override
    void close();
}
