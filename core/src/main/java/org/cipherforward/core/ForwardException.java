package org.cipherforward.core;

/** A failure while forwarding, classified by how the engine must react. */
public class ForwardException extends Exception {
    public enum Kind {
        /** Connection trouble. Keep the message queued and retry. */
        NETWORK,
        /** The server asked us to try again later. Retry a limited number of times. */
        TRANSIENT,
        /** This one message cannot be forwarded. Record it and carry on with the next. */
        MESSAGE,
        /** Login was rejected. Nothing can proceed until settings change. */
        AUTH,
        /** Settings, addresses or the recipient key are unusable. Nothing can proceed. */
        CONFIG
    }

    private final Kind kind;

    public ForwardException(Kind kind, String message) {
        this(kind, message, null);
    }

    public ForwardException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
