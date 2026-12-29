package org.cipherforward.desktop;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profiles;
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

    /** Wrong configuration, with a message for the person who wrote it. */
    private static final class Refused extends Exception {
        private static final long serialVersionUID = 1;

        Refused(String message) {
            super(message);
        }
    }

    /** Returns the process exit code: 0 success, 1 runtime failure, 2 wrong configuration. */
    static int run(List<File> configs, Mode mode) {
        List<ForwardingEngine> engines = new ArrayList<>();
        List<Settings> loaded = new ArrayList<>();
        for (File config : configs) {
            String name = configs.size() == 1 ? "" : config.getName() + ": ";
            String problem;
            try {
                engines.add(load(config, name, configs.size() > 1, loaded));
                continue;
            } catch (IOException e) {
                problem = "Cannot read or write: " + e.getMessage();
            } catch (ForwardException | Refused | IllegalArgumentException e) {
                problem = e.getMessage();
            }
            System.err.println(name + problem);
            return 2;
        }
        if (mode == Mode.WATCH) {
            watch(engines);
            return 0;
        }
        int result = 0;
        for (int i = 0; i < engines.size(); i++) {
            String name = configs.size() == 1 ? "" : configs.get(i).getName() + ": ";
            try {
                if (mode == Mode.TEST) {
                    engines.get(i).testConnections();
                    System.out.println(name + "The key and both logins work.");
                } else {
                    System.out.println(name + "Forwarded: " + engines.get(i).syncOnce());
                }
            } catch (ForwardException e) {
                // The other mailboxes still get their turn.
                System.err.println(name + e.getMessage());
                result = 1;
            }
        }
        return result;
    }

    /** @param loaded the settings of the mailboxes before this one, to which its own are added */
    private static ForwardingEngine load(File config, String name, boolean several, List<Settings> loaded)
        throws IOException, ForwardException, Refused {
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
            throw new Refused(String.join(System.lineSeparator(), s.problems()));
        }
        for (Settings other : loaded) {
            List<String> conflicts = Profiles.conflicts(s, other);
            if (!conflicts.isEmpty()) {
                throw new Refused(String.join(System.lineSeparator(), conflicts));
            }
        }
        loaded.add(s);
        String keyFile = p.getProperty("pgp.key-file", "").trim();
        if (keyFile.isEmpty()) {
            throw new Refused("pgp.key-file is missing: the recipient's public key.");
        }
        RecipientKey key = RecipientKey.parse(Files.readAllBytes(resolve(base, keyFile).toPath()));
        key.checkUsable(s.requirePostQuantum);
        String imap = password(p, base, "imap", "CIPHERFORWARD_IMAP_PASSWORD", several);
        if (imap.isEmpty()) {
            throw new Refused(several
                ? "With several mailboxes, each needs its password in a file named in imap.password-file."
                : "Set the mailbox password in the environment variable CIPHERFORWARD_IMAP_PASSWORD or name a file in "
                    + "imap.password-file.");
        }
        String smtp = password(p, base, "smtp", "CIPHERFORWARD_SMTP_PASSWORD", several);
        File data = resolve(base, p.getProperty("data.dir", "cipherforward-data").trim());
        if (!Main.acquireLock(data)) {
            throw new Refused("Another CipherForward or another mailbox is already using " + data
                + ". Each mailbox needs its own data.dir.");
        }
        System.out.println(name + "Recipient key:\n  " + key.describe().replace("\n", "\n  "));
        return new ForwardingEngine(s, new Credentials(imap, smtp), key,
            new StateStore(new File(data, "state.properties")), new ConsoleListener(name));
    }

    /** Runs all engines until the process is stopped. */
    private static void watch(List<ForwardingEngine> engines) {
        List<Thread> threads = new ArrayList<>();
        for (ForwardingEngine e : engines) {
            threads.add(new Thread(e::run, "engine"));
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // Let messages that are being sent finish, so they are not sent again after the restart.
            engines.forEach(ForwardingEngine::stop);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            for (Thread t : threads) {
                try {
                    t.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime())));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }));
        threads.forEach(Thread::start);
        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static File resolve(File base, String path) {
        File f = new File(path);
        return f.isAbsolute() ? f : new File(base, path);
    }

    private static String password(Properties p, File base, String kind, String variable,
                                   boolean several) throws IOException {
        if (p.containsKey(kind + ".password")) {
            throw new IllegalArgumentException("Do not put passwords in this file. Use " + kind
                + ".password-file or the environment variable " + variable + ".");
        }
        String file = p.getProperty(kind + ".password-file", "").trim();
        if (!file.isEmpty()) {
            return Files.readString(resolve(base, file).toPath()).trim();
        }
        // One variable cannot serve several mailboxes, and must not send a password to the wrong provider.
        String env = several ? null : System.getenv(variable);
        return env == null ? "" : env;
    }

    private static final class ConsoleListener implements EngineListener {
        private final String name;
        private State last;

        ConsoleListener(String name) {
            this.name = name;
        }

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

        private void print(String s) {
            System.out.println(java.time.LocalDateTime.now().withNano(0) + "  " + name + s);
        }
    }
}
