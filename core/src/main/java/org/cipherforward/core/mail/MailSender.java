package org.cipherforward.core.mail;

import org.cipherforward.core.ForwardException;

/** Sends finished messages to the configured destination. */
public interface MailSender extends AutoCloseable {
    /** Connects and logs in if necessary. */
    void connect() throws ForwardException;

    /** Returns only once the server has accepted responsibility for the message. */
    void send(byte[] message) throws ForwardException;

    @Override
    void close();
}
