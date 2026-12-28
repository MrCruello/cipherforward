package org.cipherforward.core;

import org.cipherforward.core.config.Settings;

public final class TestData {
    private TestData() {
    }

    public static Settings settings() {
        Settings s = new Settings();
        s.imapHost = "localhost";
        s.smtpHost = "localhost";
        s.imapUser = "watched@example.org";
        s.fromAddress = "watched@example.org";
        s.destination = "safe@example.net";
        return s;
    }
}
