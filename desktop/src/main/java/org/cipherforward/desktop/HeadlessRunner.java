package org.cipherforward.desktop;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;
import org.cipherforward.core.engine.StateStore;
import org.cipherforward.core.mail.Credentials;
import org.cipherforward.core.pgp.RecipientKey;

/** Server mode: configured by a file, logs to standard output. */
final class HeadlessRunner {
    enum Mode { WATCH, ONCE, TEST }

    private HeadlessRunner() {
    }

    /** Returns the process exit code: 0 success, 1 runtime failure, 2 wrong configuration. */
    static int run(File config, Mode mode) {
        ForwardingEngine engine;
        try {
            File base = config.getAbsoluteFile().getParentFile();
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(config.toPath(), StandardCharsets.UTF_8)) {
                p.load(r);
            }
            Settings s = Settings.fromProperties(p);
            if (!s.caFile.isEmpty()) {
                s.caFile = resolve(base, s.caFile).getPath();
            }
            if (!s.problems().isEmpty()) {
                s.problems().forEach(System.err::println);
                return 2;
            }
            String keyFile = p.getProperty("pgp.key-file", "").trim();
            if (keyFile.isEmpty()) {
                System.err.println("pgp.key-file is missing: the recipient's public key.");
                return 2;
            }
            RecipientKey key = RecipientKey.parse(Files.readAllBytes(resolve(base, keyFile).toPath()));
            key.checkUsable(s.requirePostQuantum);
            String imap = password(p, base, "imap", "CIPHERFORWARD_IMAP_PASSWORD");
            if (imap.isEmpty()) {
                System.err.println("Set the mailbox password in the environment variable CIPHERFORWARD_IMAP_PASSWORD "
                    + "or name a file in imap.password-file.");
                return 2;
            }
            String smtp = password(p, base, "smtp", "CIPHERFORWARD_SMTP_PASSWORD");
            File data = resolve(base, p.getProperty("data.dir", "cipherforward-data").trim());
            if (!Main.acquireLock(data)) {
                System.err.println("Another CipherForward is already using " + data + ".");
                return 1;
            }
            System.out.println("Recipient key:\n  " + key.describe().replace("\n", "\n  "));
            engine = new ForwardingEngine(s, new Credentials(imap, smtp), key,
                new StateStore(new File(data, "state.properties")), new ConsoleListener());
        } catch (IOException e) {
            System.err.println("Cannot read or write: " + e.getMessage());
            return 2;
        } catch (ForwardException | IllegalArgumentException e) {
            System.err.println(e.getMessage());
            return 2;
        }
        try {
            if (mode == Mode.TEST) {
                engine.testConnections();
                System.out.println("The key and both logins work.");
                return 0;
            }
            if (mode == Mode.ONCE) {
                System.out.println("Forwarded: " + engine.syncOnce());
                return 0;
            }
        } catch (ForwardException e) {
            System.err.println(e.getMessage());
            return 1;
        }
        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // Let a message that is being sent finish, so it is not sent again after the restart.
            engine.stop();
            try {
                main.join(20_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        engine.run();
        return 0;
    }

    private static File resolve(File base, String path) {
        File f = new File(path);
        return f.isAbsolute() ? f : new File(base, path);
    }

    private static String password(Properties p, File base, String kind, String variable) throws IOException {
        if (p.containsKey(kind + ".password")) {
            throw new IllegalArgumentException("Do not put passwords in this file. Use " + kind
                + ".password-file or the environment variable " + variable + ".");
        }
        String file = p.getProperty(kind + ".password-file", "").trim();
        if (!file.isEmpty()) {
            return Files.readString(resolve(base, file).toPath()).trim();
        }
        String env = System.getenv(variable);
        return env == null ? "" : env;
    }

    private static final class ConsoleListener implements EngineListener {
        private State last;

        @Override
        public void onState(State state, String detail) {
            if (state != last && (state == State.WATCHING || state == State.STOPPED)) {
                print(state == State.WATCHING ? "Watching for mail." : "Stopped.");
            }
            if (state != State.CONNECTING && state != State.FORWARDING) {
                last = state;
            }
        }

        @Override
        public void onEvent(Level level, String text) {
            print((level == Level.INFO ? "" : level + ": ") + text);
        }

        private static void print(String s) {
            System.out.println(java.time.LocalDateTime.now().withNano(0) + "  " + s);
        }
    }
}
