package org.cipherforward.core.pgp;

/** How the content is encrypted. Both are integrity-protected and work with post-quantum keys. */
public enum Encryption {
    /** RFC 9580 authenticated encryption (SEIPD v2 with OCB) whenever the key announces support for it. */
    MODERN,
    /** Always the older SEIPD v1, for mail programs that cannot read the modern form yet. */
    COMPATIBLE
}
