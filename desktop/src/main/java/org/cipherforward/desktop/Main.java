package org.cipherforward.desktop;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import com.formdev.flatlaf.FlatLightLaf;
import com.sun.jna.Platform;
import org.cipherforward.core.config.Profiles;

public final class Main {
    private static final String USAGE = String.join(System.lineSeparator(),
        "CipherForward: forwards new mail encrypted with OpenPGP (including v6 and post-quantum keys).",
        "",
        "  (no options)                   open the window",
        "  --minimized                    open in the notification area",
        "  --data-dir <folder>            where the window version keeps its settings",
        "  --headless --config <file>     run without a window, until stopped; repeat --config <file> for each",
        "                                 further mailbox",
        "  --once                         with --headless: check once and exit",
        "  --test                         with --headless: check key and logins, forward nothing",
        "  --help                         show this text");

    /** Held for the life of the process. */
    private static final List<FileLock> LOCKS = new ArrayList<>();

    private Main() {
    }

    public static void main(String[] args) {
        boolean headless = false;
        boolean minimized = false;
        HeadlessRunner.Mode mode = HeadlessRunner.Mode.WATCH;
        List<File> configs = new ArrayList<>();
        File data = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--headless": headless = true; break;
                case "--minimized": minimized = true; break;
                case "--once": mode = HeadlessRunner.Mode.ONCE; break;
                case "--test": mode = HeadlessRunner.Mode.TEST; break;
                case "--config": configs.add(new File(value(args, ++i))); break;
                case "--data-dir": data = new File(value(args, ++i)); break;
                case "--help": System.out.println(USAGE); return;
                default: usageError("Unknown option: " + args[i]);
            }
        }
        if (headless) {
            if (configs.isEmpty()) {
                usageError("--headless needs --config <file>.");
            }
            System.setProperty("java.awt.headless", "true");
            System.exit(HeadlessRunner.run(configs, mode));
        }
        if (!configs.isEmpty() || mode != HeadlessRunner.Mode.WATCH) {
            usageError("--config, --once and --test need --headless.");
        }
        if (GraphicsEnvironment.isHeadless()) {
            usageError("No display is available. Use --headless --config <file>.");
        }
        startWindow(data == null ? defaultDataDir() : data, minimized);
    }

    private static String value(String[] args, int i) {
        if (i >= args.length) {
            usageError("A value is missing after " + args[i - 1] + ".");
        }
        return args[i];
    }

    private static void usageError(String message) {
        System.err.println(message + System.lineSeparator() + System.lineSeparator() + USAGE);
        System.exit(2);
    }

    /** Two copies watching the same mailbox would forward everything twice. */
    static boolean acquireLock(File dir) throws IOException {
        Files.createDirectories(dir.toPath());
        @SuppressWarnings("resource") // closing the file would release the lock
        RandomAccessFile f = new RandomAccessFile(new File(dir, "lock"), "rw");
        FileLock lock = null;
        try {
            lock = f.getChannel().tryLock();
        } catch (OverlappingFileLockException e) {
            // Held by this process for another mailbox.
        }
        return lock != null && LOCKS.add(lock);
    }

    private static void startWindow(File dir, boolean minimized) {
        SwingUtilities.invokeLater(() -> {
            FlatLightLaf.setup();
            try {
                if (!acquireLock(dir)) {
                    JOptionPane.showMessageDialog(null, "CipherForward is already running. Look for its icon in the "
                        + "notification area.", "CipherForward", JOptionPane.INFORMATION_MESSAGE);
                    System.exit(1);
                }
                new MainWindow(new Profiles(dir, DesktopSecrets::new)).open(minimized);
            } catch (IOException e) {
                JOptionPane.showMessageDialog(null, e.getMessage(), "CipherForward", JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
        });
    }

    private static File defaultDataDir() {
        String home = System.getProperty("user.home");
        if (Platform.isWindows()) {
            String appData = System.getenv("APPDATA");
            return new File(appData == null ? home : appData, "CipherForward");
        }
        if (Platform.isMac()) {
            return new File(home, "Library/Application Support/CipherForward");
        }
        String xdg = System.getenv("XDG_CONFIG_HOME");
        return new File(xdg == null || xdg.isEmpty() ? home + "/.config" : xdg, "cipherforward");
    }
}
