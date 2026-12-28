package org.cipherforward.core.config;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

import org.cipherforward.core.engine.ActivityLog;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;
import org.cipherforward.core.engine.StateStore;
import org.cipherforward.core.mail.Credentials;
import org.cipherforward.core.pgp.KeyProblemException;
import org.cipherforward.core.pgp.RecipientKey;

/** Everything the app stores, in one folder. Shared by the desktop and Android apps. */
public final class Profile {
    private final File dir;
    private final SecretStore secrets;
    private final StateStore state;
    private final ActivityLog log;

    public Profile(File dir, SecretStore secrets) throws IOException {
        Files.createDirectories(dir.toPath());
        this.dir = dir;
        this.secrets = secrets;
        this.state = new StateStore(new File(dir, "state.properties"));
        this.log = new ActivityLog(new File(dir, "activity.log"));
    }

    public StateStore state() {
        return state;
    }

    public ActivityLog log() {
        return log;
    }

    private Properties read() throws IOException {
        Properties p = new Properties();
        File f = new File(dir, "settings.properties");
        if (f.exists()) {
            try (InputStream in = new FileInputStream(f)) {
                p.load(in);
            }
        }
        return p;
    }

    public synchronized Settings settings() throws IOException {
        try {
            return Settings.fromProperties(read());
        } catch (IllegalArgumentException e) {
            throw new IOException("The settings file is damaged: " + e.getMessage(), e);
        }
    }

    /** Whether the setup has been completed. A key or password that cannot be read has to be entered again. */
    public boolean configured() throws IOException {
        if (!settings().problems().isEmpty()) {
            return false;
        }
        try {
            return key() != null && !loadSecret("imap").isEmpty();
        } catch (IOException | KeyProblemException e) {
            return false;
        }
    }

    /** Whether forwarding should be running, also after a restart. */
    public synchronized boolean enabled() throws IOException {
        return Boolean.parseBoolean(read().getProperty("app.enabled"));
    }

    public synchronized void setEnabled(boolean enabled) throws IOException {
        Properties p = read();
        p.setProperty("app.enabled", String.valueOf(enabled));
        write("settings.properties", p);
    }

    public synchronized void saveSettings(Settings s) throws IOException {
        Properties p = read();
        p.putAll(s.toProperties());
        write("settings.properties", p);
    }

    /** The recipient key, or null if none has been imported yet. */
    public synchronized RecipientKey key() throws IOException, KeyProblemException {
        File f = new File(dir, "recipient.asc");
        return f.exists() ? RecipientKey.parse(Files.readAllBytes(f.toPath())) : null;
    }

    public synchronized void saveKey(RecipientKey key) throws IOException, KeyProblemException {
        write("recipient.asc", key.armored().getBytes(StandardCharsets.UTF_8));
    }

    public Credentials credentials() throws IOException {
        return new Credentials(secrets.load("imap"), secrets.load("smtp"));
    }

    public void saveCredentials(String imapPassword, String smtpPassword) throws IOException {
        secrets.save("imap", imapPassword);
        secrets.save("smtp", smtpPassword);
    }

    public String loadSecret(String name) throws IOException {
        return secrets.load(name);
    }

    /** Creates an engine from what is stored. */
    public ForwardingEngine engine(EngineListener listener) throws IOException, KeyProblemException {
        RecipientKey key = key();
        if (key == null) {
            throw new KeyProblemException("Import the recipient's public key first.");
        }
        return new ForwardingEngine(settings(), credentials(), key, state, listener);
    }

    private void write(String name, Properties p) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        p.store(out, null);
        write(name, out.toByteArray());
    }

    private void write(String name, byte[] data) throws IOException {
        File target = new File(dir, name);
        File tmp = new File(dir, name + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.getFD().sync();
        }
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE);
    }
}
