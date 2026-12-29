package org.cipherforward.android;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.os.Bundle;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.bouncycastle.openpgp.api.OpenPGPKey;
import org.bouncycastle.openpgp.api.OpenPGPMessageInputStream;
import org.bouncycastle.openpgp.api.OpenPGPMessageProcessor;
import org.bouncycastle.openpgp.api.bc.BcOpenPGPApi;
import org.bouncycastle.openpgp.api.bc.BcOpenPGPImplementation;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Profiles;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.pgp.PgpEncryptor;
import org.cipherforward.core.pgp.RecipientKey;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Proves that the crypto and mail libraries work on Android itself, not just on a desktop JVM. */
@RunWith(AndroidJUnit4.class)
public class DeviceTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private static byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] vector(String name) throws IOException {
        return all(InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("vectors/" + name));
    }

    private File newDir(String name) {
        File d = new File(app.getCacheDir(), name + System.nanoTime());
        d.mkdirs();
        return d;
    }

    @Test
    public void encryptsToOfficialKeys() throws Exception {
        byte[] text = "On the device \u20ac".getBytes(StandardCharsets.UTF_8);
        String[][] pairs = {{"rfc9580-A.3", "rfc9580-A.4"}, {"rfc9980-A.1.2", "rfc9980-A.1.1"},
            {"rfc9980-A.2.2", "rfc9980-A.2.1"}, {"rfc9980-A.3.2", "rfc9980-A.3.1"},
            {"rfc9980-A.4.2", "rfc9980-A.4.1"}, {"rfc9980-A.5.2", "rfc9980-A.5.1"}};
        for (String[] p : pairs) {
            byte[] message = PgpEncryptor.encrypt(RecipientKey.parse(vector(p[0] + "-public.asc")), text, false);
            OpenPGPKey secret = new BcOpenPGPApi().readKeyOrCertificate().parseKey(vector(p[1] + "-private.asc"));
            OpenPGPMessageInputStream in = new OpenPGPMessageProcessor(new BcOpenPGPImplementation())
                .addDecryptionKey(secret).process(new ByteArrayInputStream(message));
            assertArrayEquals(p[0], text, all(in));
            in.close();
        }
    }

    @Test
    public void storesPasswordsEncrypted() throws Exception {
        File dir = newDir("secrets");
        AndroidSecrets s = new AndroidSecrets(dir);
        assertEquals("", s.load("imap"));
        s.save("imap", "p\u00e4ssword");
        assertEquals("p\u00e4ssword", new AndroidSecrets(dir).load("imap"));
        byte[] stored = Files.readAllBytes(new File(dir, "secret-imap").toPath());
        assertFalse(new String(stored, StandardCharsets.ISO_8859_1).contains("ssword"));
    }

    /** Needs a mail server: -e mailHost 10.0.2.2 -e mailCa (base64 PEM). The host delivers one message. */
    @Test
    public void forwardsMailOverTls() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        assumeTrue(args.getString("mailHost") != null);
        File dir = newDir("profile");
        File ca = new File(dir, "ca.pem");
        Files.write(ca.toPath(), android.util.Base64.decode(args.getString("mailCa"), android.util.Base64.DEFAULT));
        Profile p = new Profiles(dir, AndroidSecrets::new).create();
        Settings s = new Settings();
        s.imapHost = s.smtpHost = args.getString("mailHost");
        s.imapPort = 3993;
        s.smtpPort = 3465;
        s.imapUser = s.fromAddress = "me@example.org";
        s.destination = "safe@example.net";
        s.caFile = ca.getPath();
        p.saveSettings(s);
        p.saveCredentials("pw", "");
        p.saveKey(RecipientKey.parse(vector("rfc9980-A.3.2-public.asc")));
        EngineListener quiet = new EngineListener() {
            @Override
            public void onState(State state, String detail) {
            }

            @Override
            public void onEvent(Level level, String text) {
            }
        };
        assertEquals(0, p.engine(quiet).syncOnce());
        // Forwarding "to ourselves" through the test message is not possible, so ask the host for new mail.
        p.engine(quiet).sendTestMessage();
        int forwarded = 0;
        for (int i = 0; i < 60 && forwarded == 0; i++) {
            Thread.sleep(1000);
            forwarded = p.engine(quiet).syncOnce();
        }
        assertEquals(1, forwarded);
    }
}
