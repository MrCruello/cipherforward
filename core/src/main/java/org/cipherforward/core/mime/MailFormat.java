package org.cipherforward.core.mime;

import org.cipherforward.core.pgp.Encryption;

/**
 * The ways a message can be built. All are RFC 3156 multipart/encrypted. Mail services differ in what they can
 * read, so the recipient chooses by trying them, in this order of preference.
 */
public enum MailFormat {
    /** Exactly the structure shown in RFC 3156, nothing added. */
    A(false, Encryption.MODERN),
    /** With descriptions and a file name on each part, as many mail programs write it. */
    B(true, Encryption.MODERN),
    /** The structure of A with the older, more widely supported encryption. */
    C(false, Encryption.COMPATIBLE);

    final boolean described;
    final Encryption encryption;

    MailFormat(boolean described, Encryption encryption) {
        this.described = described;
        this.encryption = encryption;
    }
}
