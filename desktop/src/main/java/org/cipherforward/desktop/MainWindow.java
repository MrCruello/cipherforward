package org.cipherforward.desktop;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;
import org.cipherforward.core.engine.StateStore;

/** Shows what the app is doing. Everything that is entered lives in {@link SetupWindow} and {@link OptionsDialog}. */
final class MainWindow implements EngineListener {
    private final Profile profile;
    /** Runs everything that may block, one at a time: this also guarantees that only one engine exists. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "worker"));
    private final JFrame frame = new JFrame("CipherForward");

    private final JLabel status = new JLabel("Stopped");
    private final JLabel route = new JLabel(" ");
    private final JList<String> activity = new JList<>();
    private final JLabel failures = new JLabel();
    private final JButton saveSent = new JButton("Save last sent message...");
    private final JButton retry = new JButton("Retry failed");
    private final JButton forget = new JButton("Clear failed");
    private final JButton toggle = new JButton("Start forwarding");
    private final JButton checkNow = new JButton("Check now");

    private SetupWindow setup;
    private TrayIcon tray;
    private volatile ForwardingEngine engine;
    private Thread engineThread;
    private boolean running;

    MainWindow(Profile profile) throws IOException {
        this.profile = profile;
        frame.setIconImages(List.of(icon(16), icon(32), icon(64)));
        frame.add(header(), BorderLayout.NORTH);
        frame.add(activityList(), BorderLayout.CENTER);
        frame.add(buttons(), BorderLayout.SOUTH);
        showRoute();
        refreshActivity();
        frame.setMinimumSize(new Dimension(640, 400));
        frame.setSize(760, 520);
        frame.setLocationRelativeTo(null);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (tray != null) {
                    frame.setVisible(false);
                    if (running) {
                        tray.displayMessage("CipherForward", "Still forwarding in the background.",
                            TrayIcon.MessageType.INFO);
                    }
                } else {
                    quit();
                }
            }
        });
    }

    void open(boolean minimized) throws IOException {
        installTray();
        if (!profile.configured()) {
            openSetup(false);
            return;
        }
        if (!minimized || tray == null) {
            frame.setVisible(true);
        }
        if (profile.enabled()) {
            start();
        }
    }

    // ---- Layout

    private JComponent header() {
        status.setFont(status.getFont().deriveFont(Font.BOLD, status.getFont().getSize2D() + 5));
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setBorder(BorderFactory.createEmptyBorder(16, 20, 4, 20));
        p.add(status, BorderLayout.NORTH);
        p.add(route, BorderLayout.SOUTH);
        return p;
    }

    private JComponent activityList() {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setBorder(BorderFactory.createEmptyBorder(8, 20, 12, 20));
        Ui.name(activity, "Activity, newest first");
        p.add(new JScrollPane(activity), BorderLayout.CENTER);
        retry.addActionListener(e -> background(() -> {
            profile.state().retryFailures();
            ForwardingEngine running = engine;
            if (running != null) {
                running.checkNow();
            }
        }));
        forget.addActionListener(e -> background(() -> profile.state().forgetFailures()));
        saveSent.setToolTipText("The encrypted message exactly as it was sent, to compare it with what arrived");
        saveSent.addActionListener(e -> saveLastSent());
        p.add(Ui.line(failures, retry, forget, saveSent), BorderLayout.SOUTH);
        return p;
    }

    private JComponent buttons() {
        JButton change = new JButton("Change setup...");
        change.addActionListener(e -> changeSetup());
        JButton options = new JButton("Options...");
        options.addActionListener(e -> editOptions());
        toggle.addActionListener(e -> {
            if (running) {
                stop();
            } else {
                start();
            }
        });
        checkNow.setEnabled(false);
        checkNow.addActionListener(e -> {
            ForwardingEngine current = engine;
            if (current != null) {
                current.checkNow();
            }
        });
        return Ui.footer(Ui.line(change, options), checkNow, toggle);
    }

    private void showRoute() throws IOException {
        Settings s = profile.settings();
        route.setText(s.fromAddress.isEmpty() ? " "
            : s.fromAddress + "  \u2192  " + s.destination + "   (format " + s.format + ")");
    }

    // ---- Setup

    /** Never beside a running engine, because both would use the mailbox. */
    private void changeSetup() {
        boolean resume = running;
        frame.setVisible(false);
        background(() -> {
            stopEngine();
            SwingUtilities.invokeLater(() -> openSetup(resume));
        });
    }

    private void openSetup(boolean resume) {
        try {
            setup = new SetupWindow(profile, completed -> setupClosed(completed, resume));
            setup.open();
        } catch (IOException e) {
            Ui.warn(null, e.getMessage());
            setupClosed(false, resume);
        }
    }

    private void setupClosed(boolean completed, boolean resume) {
        setup = null;
        try {
            if (!completed && !profile.configured()) {
                quit();
                return;
            }
            showRoute();
        } catch (IOException e) {
            Ui.warn(null, e.getMessage());
        }
        frame.setVisible(true);
        if (completed || resume) {
            start();
        }
    }

    private void editOptions() {
        try {
            if (OptionsDialog.edit(frame, profile)) {
                showRoute();
                if (running) {
                    start();
                }
            }
        } catch (IOException e) {
            Ui.warn(frame, e.getMessage());
        }
    }

    // ---- Engine

    private interface Job {
        void run() throws IOException, ForwardException;
    }

    private void background(Job job) {
        worker.execute(() -> {
            try {
                job.run();
            } catch (IOException | ForwardException e) {
                SwingUtilities.invokeLater(() -> Ui.warn(frame, e.getMessage()));
            }
            SwingUtilities.invokeLater(this::refreshActivity);
        });
    }

    private void showRunning(boolean on) {
        running = on;
        toggle.setText(on ? "Stop forwarding" : "Start forwarding");
        checkNow.setEnabled(on);
    }

    private void start() {
        showRunning(true);
        background(() -> {
            stopEngine();
            profile.setEnabled(true);
            ForwardingEngine e;
            try {
                e = profile.engine(this);
            } catch (IOException | ForwardException problem) {
                SwingUtilities.invokeLater(() -> {
                    showRunning(false);
                    setStatus("Not forwarding: " + problem.getMessage(), Ui.BAD);
                });
                throw problem;
            }
            engine = e;
            engineThread = new Thread(e::run, "engine");
            engineThread.start();
        });
    }

    private void stop() {
        showRunning(false);
        background(() -> {
            profile.setEnabled(false);
            stopEngine();
        });
    }

    /** Waits for the old engine to end: two at once would send duplicates. Only called on the worker thread. */
    private void stopEngine() {
        if (engine != null) {
            engine.stop();
            try {
                engineThread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            engine = null;
        }
    }

    private void saveLastSent() {
        byte[] message = profile.state().lastSent();
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("last-sent.eml"));
        if (message == null || chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File target = chooser.getSelectedFile();
        if (target.exists() && JOptionPane.showConfirmDialog(frame, "Replace " + target.getName() + "?",
            "CipherForward", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) {
            return;
        }
        try {
            Files.write(target.toPath(), message);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(frame, "The file could not be saved: " + e.getMessage(), "CipherForward",
                JOptionPane.ERROR_MESSAGE);
        }
    }

    private void quit() {
        frame.setVisible(false);
        if (tray != null) {
            SystemTray.getSystemTray().remove(tray);
        }
        // Keeps the "enabled" setting, so forwarding resumes at the next start.
        worker.execute(() -> {
            stopEngine();
            System.exit(0);
        });
    }

    @Override
    public void onState(State state, String detail) {
        SwingUtilities.invokeLater(() -> {
            switch (state) {
                case WATCHING: setStatus("Watching for new mail", Ui.GOOD); break;
                case FORWARDING: setStatus("Forwarding...", Ui.GOOD); break;
                case CONNECTING: setStatus("Connecting...", Ui.BUSY); break;
                case RETRYING: setStatus("Will retry: " + detail, Ui.BUSY); break;
                case ERROR: setStatus("Not forwarding: " + detail, Ui.BAD); break;
                default: setStatus("Stopped", Color.DARK_GRAY);
            }
        });
    }

    @Override
    public void onEvent(Level level, String text) {
        profile.log().add(level, text);
        SwingUtilities.invokeLater(() -> {
            refreshActivity();
            if (level == Level.ERROR && tray != null && !frame.isVisible()) {
                tray.displayMessage("CipherForward", text, TrayIcon.MessageType.ERROR);
            }
        });
    }

    private void refreshActivity() {
        activity.setListData(profile.log().recent().toArray(new String[0]));
        saveSent.setEnabled(profile.state().lastSent() != null);
        List<StateStore.Failure> failed = profile.state().failures();
        failures.setText(failed.isEmpty() ? "No failed messages" : failed.size() + " could not be forwarded");
        retry.setEnabled(!failed.isEmpty());
        forget.setEnabled(!failed.isEmpty());
    }

    private void setStatus(String text, Color color) {
        status.setText(text);
        status.setToolTipText(text);
        status.setForeground(color);
        if (tray != null) {
            // Windows cuts tooltips at 127 characters.
            String tip = "CipherForward: " + text;
            tray.setToolTip(tip.substring(0, Math.min(120, tip.length())));
        }
    }

    // ---- Notification area

    private void installTray() {
        if (!SystemTray.isSupported()) {
            return;
        }
        PopupMenu menu = new PopupMenu();
        MenuItem open = new MenuItem("Open CipherForward");
        open.addActionListener(e -> show());
        MenuItem exit = new MenuItem("Quit");
        exit.addActionListener(e -> quit());
        menu.add(open);
        menu.add(exit);
        int size = SystemTray.getSystemTray().getTrayIconSize().width;
        TrayIcon icon = new TrayIcon(icon(size), "CipherForward", menu);
        icon.addActionListener(e -> show());
        try {
            SystemTray.getSystemTray().add(icon);
            tray = icon;
        } catch (java.awt.AWTException e) {
            // No notification area: closing the window then quits the app.
        }
    }

    private void show() {
        if (setup != null) {
            setup.open();
            return;
        }
        frame.setVisible(true);
        frame.setExtendedState(JFrame.NORMAL);
        frame.toFront();
    }

    /** An envelope with a padlock. */
    static Image icon(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale(size / 32.0, size / 32.0);
        g.setColor(new Color(0x1f5fbf));
        g.fillRoundRect(1, 5, 30, 22, 5, 5);
        g.setColor(Color.WHITE);
        g.setStroke(new java.awt.BasicStroke(2f));
        g.drawPolyline(new int[] {4, 16, 28}, new int[] {9, 18, 9}, 3);
        g.setColor(new Color(0xffc53d));
        g.fillRoundRect(17, 19, 13, 11, 3, 3);
        g.setStroke(new java.awt.BasicStroke(2.2f));
        g.drawArc(20, 13, 7, 11, 0, 180);
        g.dispose();
        return img;
    }
}
