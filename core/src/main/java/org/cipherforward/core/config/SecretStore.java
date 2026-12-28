package org.cipherforward.core.config;

import java.io.IOException;

/** Keeps passwords using the best protection the platform offers. */
public interface SecretStore {
    /** Returns "" if nothing is stored. */
    String load(String name) throws IOException;

    void save(String name, String secret) throws IOException;
}
