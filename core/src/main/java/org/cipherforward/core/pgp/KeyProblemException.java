package org.cipherforward.core.pgp;

import org.cipherforward.core.ForwardException;

/** The recipient key is missing, invalid, expired, revoked or cannot encrypt. */
public class KeyProblemException extends ForwardException {
    public KeyProblemException(String message) {
        super(Kind.CONFIG, message);
    }

    public KeyProblemException(String message, Throwable cause) {
        super(Kind.CONFIG, message, cause);
    }
}
