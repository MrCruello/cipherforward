package org.cipherforward.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Properties;

import org.cipherforward.core.TestData;
import org.cipherforward.core.mime.MailFormat;
import org.junit.jupiter.api.Test;

class SettingsTest {
    @Test
    void roundTripsThroughProperties() {
        Settings s = TestData.settings();
        s.requirePostQuantum = true;
        s.afterForward = Settings.AfterForward.MOVE;
        s.moveFolder = "Done";
        s.smtpSecurity = Settings.Security.STARTTLS;
        assertEquals(s.toProperties(), Settings.fromProperties(s.toProperties()).toProperties());
        assertTrue(s.problems().isEmpty(), s.problems().toString());
    }

    @Test
    void settingsFromVersion1UseTheWidelySupportedFormat() {
        Properties old = TestData.settings().toProperties();
        old.remove("forward.format");
        assertEquals(MailFormat.C, Settings.fromProperties(old).format);
        old.setProperty("forward.format", "B");
        assertEquals("B", Settings.fromProperties(old).toProperties().getProperty("forward.format"));
    }

    @Test
    void typosInSecurityOptionsAreErrorsNotDefaults() {
        for (String[] kv : new String[][] {{"forward.require-post-quantum", "yes"}, {"imap.security", "none"},
            {"imap.port", "x"}, {"forward.format", "D"}}) {
            Properties p = new Properties();
            p.setProperty(kv[0], kv[1]);
            assertThrows(IllegalArgumentException.class, () -> Settings.fromProperties(p), kv[0]);
        }
    }

    @Test
    void findsProblems() {
        assertFalse(new Settings().problems().isEmpty());
        for (String bad : new String[] {"", "x", "a b@c.d", "a@b\r\nBcc: x@y.z", "<a@b.c>", "a@b.c,d@e.f"}) {
            Settings s = TestData.settings();
            s.destination = bad;
            assertEquals(1, s.problems().size(), bad);
        }
        Settings s = TestData.settings();
        s.fromAddress = "john.doe@gmail.com";
        s.destination = "JohnDoe+fwd@googlemail.com";
        assertTrue(s.problems().toString().contains("loop"));
        s.destination = "other@gmail.com";
        assertTrue(s.problems().isEmpty());
    }
}
