package org.cipherforward.desktop;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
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
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.ProviderPresets;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.config.Settings.AfterForward;
import org.cipherforward.core.config.Settings.Security;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.engine.ForwardingEngine;
import org.cipherforward.core.engine.StateStore;
import org.cipherforward.core.pgp.RecipientKey;

final class MainWindow implements EngineListener {
    private static final Color GOOD = new Color(0x1b7f3b);
    private static final Color BUSY = new Color(0x8a5a00);
    private static final Color BAD = new Color(0xb3261e);

    private final Profile profile;
    /** Runs everything that may block, one at a time: this also guarantees that only one engine exists. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "worker"));
    private final JFrame frame = new JFrame("CipherForward");
    private final JTabbedPane tabs = new JTabbedPane();

    private final JTextField email = new JTextField(28);
    private final JPasswordField password = new JPasswordField(28);
    private final JLabel advice = new JLabel(" ");
    private final JTextField imapHost = new JTextField(20);
    private final JSpinner imapPort = spinner(993, 1, 65535);
    private final JComboBox<Security> imapSecurity = new JComboBox<>(Security.values());
    private final JTextField imapUser = new JTextField(28);
    private final JTextField folder = new JTextField(28);
    private final JTextField smtpHost = new JTextField(20);
    private final JSpinner smtpPort = spinner(465, 1, 65535);
    private final JComboBox<Security> smtpSecurity = new JComboBox<>(Security.values());
    private final JTextField smtpUser = new JTextField(28);
    private final JPasswordField smtpPassword = new JPasswordField(28);

    private final JTextField destination = new JTextField(28);
    private final JTextArea keyInfo = new JTextArea(9, 50);
    private final JCheckBox requirePq = new JCheckBox("Refuse to send unless the key is post-quantum");

    private final JTextField subject = new JTextField(28);
    private final JCheckBox attach = new JCheckBox("Attach the original as an unmodified .eml file");
    private final JComboBox<String> after = new JComboBox<>(
        new String[] {"Leave it untouched", "Mark it as read", "Move it to a folder"});
    private final JTextField moveFolder = new JTextField(28);
    private final JSpinner maxMb = spinner(25, 1, 100);
    private final JTextField caFile = new JTextField(28);
    private final JCheckBox autoStart = new JCheckBox("Start with Windows");

    private final JList<String> activity = new JList<>();
    private final JLabel failures = new JLabel();
    private final JButton saveSent = new JButton("Save last sent message...");
    private final JButton retry = new JButton("Retry failed");
    private final JButton forget = new JButton("Clear failed");

    private final JLabel status = new JLabel("Stopped");
    private final JButton toggle = new JButton("Start forwarding");
    private final JButton checkNow = new JButton("Check now");

    private RecipientKey key;
    private TrayIcon tray;
    private volatile ForwardingEngine engine;
    private Thread engineThread;
    private boolean running;

    MainWindow(Profile profile) throws IOException {
        this.profile = profile;
        tabs.addTab("Mailbox", page(accountTab()));
        tabs.addTab("Destination and key", page(keyTab()));
        tabs.addTab("Options", page(optionsTab()));
        tabs.addTab("Activity", activityTab());
        frame.add(tabs, BorderLayout.CENTER);
        frame.add(footer(), BorderLayout.SOUTH);
        frame.setIconImage(icon(64));
        load();
        refreshActivity();
        frame.pack();
        frame.setMinimumSize(new Dimension(640, 480));
        // Room for the provider advice, which appears later.
        frame.setSize(frame.getWidth() + 30, frame.getHeight() + 50);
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
        if (!minimized || tray == null) {
            frame.setVisible(true);
        }
        if (profile.enabled()) {
            start();
        }
    }

    // ---- Layout

    private static JSpinner spinner(int value, int min, int max) {
        JSpinner s = new JSpinner(new SpinnerNumberModel(value, min, max, 1));
        s.setEditor(new JSpinner.NumberEditor(s, "#"));
        return s;
    }

    private static JComponent page(JComponent content) {
        JPanel top = new JPanel(new BorderLayout());
        top.add(content, BorderLayout.NORTH);
        JScrollPane s = new JScrollPane(top);
        s.setBorder(null);
        s.getVerticalScrollBar().setUnitIncrement(16);
        return s;
    }

    /** A two-column form: label on the left, field on the right. */
    private static final class Form extends JPanel {
        private int row;

        Form() {
            super(new GridBagLayout());
            setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        }

        Form heading(String text) {
            JLabel l = new JLabel(text);
            l.setFont(l.getFont().deriveFont(Font.BOLD, l.getFont().getSize2D() + 1));
            return wide(l, row == 0 ? 0 : 14);
        }

        Form row(String label, JComponent field) {
            JLabel l = new JLabel(label);
            l.setLabelFor(field);
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = row;
            c.anchor = GridBagConstraints.LINE_START;
            c.insets = new Insets(4, 0, 4, 14);
            add(l, c);
            c.gridx = 1;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(4, 0, 4, 0);
            add(field, c);
            row++;
            return this;
        }

        Form wide(JComponent field, int gapAbove) {
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = row++;
            c.gridwidth = 2;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(gapAbove, 0, 4, 0);
            add(field, c);
            return this;
        }
    }

    private static JPanel line(Component... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        for (Component c : parts) {
            if (p.getComponentCount() > 0) {
                p.add(Box.createHorizontalStrut(8));
            }
            p.add(c);
        }
        return p;
    }

    private JComponent accountTab() {
        email.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                applyPreset();
            }
        });
        name(imapPort, "Incoming port");
        name(imapSecurity, "Incoming security");
        name(smtpPort, "Outgoing port");
        name(smtpSecurity, "Outgoing security");
        JButton test = new JButton("Test connection");
        test.addActionListener(e -> withEngine("Both logins work.", ForwardingEngine::testConnections, false));
        smtpUser.putClientProperty("JTextField.placeholderText", "Same as incoming");
        smtpPassword.putClientProperty("JTextField.placeholderText", "Same as incoming");
        return new Form()
            .heading("Mailbox to watch")
            .row("Email address", email)
            .row("Password or app password", password)
            .wide(advice, 0)
            .heading("Incoming mail (IMAP)")
            .row("Server", line(imapHost, new JLabel("Port"), imapPort, imapSecurity))
            .row("User name", imapUser)
            .row("Folder", folder)
            .heading("Outgoing mail (SMTP)")
            .row("Server", line(smtpHost, new JLabel("Port"), smtpPort, smtpSecurity))
            .row("User name", smtpUser)
            .row("Password", smtpPassword)
            .wide(line(test), 12);
    }

    private static void name(JComponent c, String name) {
        c.getAccessibleContext().setAccessibleName(name);
    }

    private JComponent keyTab() {
        JButton paste = new JButton("Paste key...");
        paste.addActionListener(e -> pasteKey());
        JButton file = new JButton("Import from file...");
        file.addActionListener(e -> importKeyFile());
        JButton test = new JButton("Send encrypted test message");
        test.addActionListener(e -> withEngine("A test message was sent to " + destination.getText().trim() + ".",
            ForwardingEngine::sendTestMessage, true));
        keyInfo.setEditable(false);
        keyInfo.setLineWrap(true);
        keyInfo.setWrapStyleWord(true);
        keyInfo.setMargin(new Insets(8, 8, 8, 8));
        name(keyInfo, "Recipient key details");
        return new Form()
            .heading("Where to forward")
            .row("Forward to", destination)
            .heading("Recipient's OpenPGP public key")
            .wide(line(paste, file), 0)
            .wide(new JScrollPane(keyInfo), 6)
            .wide(requirePq, 4)
            .wide(line(test), 12);
    }

    private JComponent optionsTab() {
        after.addActionListener(e -> moveFolder.setEnabled(after.getSelectedIndex() == 2));
        Form f = new Form()
            .heading("Forwarded message")
            .row("Visible subject", subject)
            .wide(new JLabel("The real sender and subject are only visible after decryption."), 0)
            .wide(attach, 0)
            .row("Largest message (MB)", line(maxMb))
            .heading("Original message, after forwarding")
            .row("Action", after)
            .row("Folder", moveFolder)
            .heading("Advanced")
            .row("Extra CA certificate (PEM)", caFile);
        if (AutoStart.available()) {
            autoStart.setSelected(AutoStart.enabled());
            autoStart.addActionListener(e -> AutoStart.set(autoStart.isSelected()));
            f.wide(autoStart, 8);
        }
        return f;
    }

    private JComponent activityTab() {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        name(activity, "Activity, newest first");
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
        p.add(line(failures, retry, forget, saveSent), BorderLayout.SOUTH);
        return p;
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

    private JComponent footer() {
        JButton save = new JButton("Save");
        save.addActionListener(e -> {
            if (save()) {
                if (running) {
                    start();
                } else {
                    setStatus("Settings saved", GOOD);
                }
            }
        });
        toggle.addActionListener(e -> {
            if (running) {
                stop();
            } else if (save()) {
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
        JPanel p = new JPanel(new BorderLayout(12, 0));
        p.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(0xd0d0d0)),
            BorderFactory.createEmptyBorder(10, 20, 10, 20)));
        p.add(status, BorderLayout.CENTER);
        p.add(line(checkNow, save, toggle), BorderLayout.EAST);
        return p;
    }

    // ---- Settings

    private void load() throws IOException {
        Settings s = profile.settings();
        email.setText(s.fromAddress);
        showServers(s);
        imapUser.setText(s.imapUser);
        folder.setText(s.imapFolder);
        smtpUser.setText(s.smtpUser);
        destination.setText(s.destination);
        requirePq.setSelected(s.requirePostQuantum);
        subject.setText(s.outerSubject);
        attach.setSelected(s.attachOriginal);
        after.setSelectedIndex(s.afterForward.ordinal());
        moveFolder.setText(s.moveFolder);
        maxMb.setValue(s.maxMessageMb);
        caFile.setText(s.caFile);
        try {
            password.setText(profile.loadSecret("imap"));
            smtpPassword.setText(profile.loadSecret("smtp"));
        } catch (IOException e) {
            setStatus(e.getMessage(), BAD);
        }
        try {
            key = profile.key();
        } catch (ForwardException e) {
            setStatus(e.getMessage(), BAD);
        }
        showKey();
    }

    private void showServers(Settings s) {
        imapHost.setText(s.imapHost);
        imapPort.setValue(s.imapPort);
        imapSecurity.setSelectedItem(s.imapSecurity);
        smtpHost.setText(s.smtpHost);
        smtpPort.setValue(s.smtpPort);
        smtpSecurity.setSelectedItem(s.smtpSecurity);
    }

    private Settings read() throws IOException {
        Settings s = profile.settings();
        s.fromAddress = email.getText().trim();
        s.imapHost = imapHost.getText().trim();
        s.imapPort = (Integer) imapPort.getValue();
        s.imapSecurity = (Security) imapSecurity.getSelectedItem();
        s.imapUser = imapUser.getText().trim();
        s.imapFolder = folder.getText().trim();
        s.smtpHost = smtpHost.getText().trim();
        s.smtpPort = (Integer) smtpPort.getValue();
        s.smtpSecurity = (Security) smtpSecurity.getSelectedItem();
        s.smtpUser = smtpUser.getText().trim();
        s.destination = destination.getText().trim();
        s.requirePostQuantum = requirePq.isSelected();
        s.outerSubject = subject.getText().trim();
        s.attachOriginal = attach.isSelected();
        s.afterForward = AfterForward.values()[after.getSelectedIndex()];
        s.moveFolder = moveFolder.getText().trim();
        s.maxMessageMb = (Integer) maxMb.getValue();
        s.caFile = caFile.getText().trim();
        return s;
    }

    private void applyPreset() {
        String address = email.getText().trim();
        if (!address.contains("@")) {
            return;
        }
        if (imapUser.getText().isEmpty()) {
            imapUser.setText(address);
        }
        if (imapHost.getText().isEmpty()) {
            Settings s = new Settings();
            String hint = ProviderPresets.apply(address, s);
            if (!s.imapHost.isEmpty()) {
                showServers(s);
            }
            advice.setText(hint == null ? " " : "<html><body style='width:380px'>" + hint + "</body></html>");
        }
    }

    /** Validates and stores the form; shows what is wrong and returns false otherwise. */
    private boolean save() {
        try {
            Settings s = read();
            List<String> problems = s.problems();
            if (password.getPassword().length == 0) {
                problems.add(0, "Enter the mailbox password.");
            }
            if (key == null) {
                problems.add("Import the recipient's public key.");
            }
            if (!problems.isEmpty()) {
                error(String.join("\n", problems));
                return false;
            }
            key.checkUsable(s.requirePostQuantum);
            profile.saveSettings(s);
            profile.saveCredentials(new String(password.getPassword()), new String(smtpPassword.getPassword()));
            profile.saveKey(key);
            return true;
        } catch (IOException | ForwardException e) {
            error(e.getMessage());
            return false;
        }
    }

    // ---- Key

    private void pasteKey() {
        JTextArea area = new JTextArea(16, 66);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        if (JOptionPane.showConfirmDialog(frame, new JScrollPane(area), "Paste the recipient's public key",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                confirmKey(RecipientKey.parse(area.getText()));
            } catch (ForwardException e) {
                error(e.getMessage());
            }
        }
    }

    private void importKeyFile() {
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
            File f = chooser.getSelectedFile();
            try {
                if (f.length() > 5_000_000) {
                    throw new IOException("This file is too large to be a public key.");
                }
                confirmKey(RecipientKey.parse(Files.readAllBytes(f.toPath())));
            } catch (IOException | ForwardException e) {
                error(e.getMessage());
            }
        }
    }

    /** Encrypting to the wrong key hands all mail to someone else, so the fingerprint is always shown. */
    private void confirmKey(RecipientKey candidate) throws ForwardException {
        candidate.checkUsable(false);
        JTextArea text = new JTextArea(candidate.describe()
            + "\n\nCompare the fingerprint with the recipient's before you continue.");
        text.setEditable(false);
        text.setOpaque(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setColumns(48);
        if (JOptionPane.showConfirmDialog(frame, text, "Use this key?", JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE) == JOptionPane.OK_OPTION) {
            key = candidate;
            showKey();
        }
    }

    private void showKey() {
        keyInfo.setText(key == null ? "No key imported yet." : key.describe());
        keyInfo.setCaretPosition(0);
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
                SwingUtilities.invokeLater(() -> error(e.getMessage()));
            }
            SwingUtilities.invokeLater(this::refreshActivity);
        });
    }

    private interface EngineJob {
        void run(ForwardingEngine e) throws ForwardException;
    }

    private void withEngine(String success, EngineJob job, boolean confirm) {
        if (!save()) {
            return;
        }
        setStatus(confirm ? "Sending..." : "Testing...", BUSY);
        background(() -> {
            String error = null;
            try {
                job.run(profile.engine(this));
            } catch (ForwardException e) {
                error = e.getMessage();
            }
            String problem = error;
            SwingUtilities.invokeLater(() -> {
                setStatus(problem == null ? success : problem, problem == null ? GOOD : BAD);
                if (problem != null) {
                    error(problem);
                }
            });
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
                    setStatus("Not forwarding: " + problem.getMessage(), BAD);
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
                case WATCHING: setStatus("Watching for new mail", GOOD); break;
                case FORWARDING: setStatus("Forwarding...", GOOD); break;
                case CONNECTING: setStatus("Connecting...", BUSY); break;
                case RETRYING: setStatus("Will retry: " + detail, BUSY); break;
                case ERROR: setStatus("Not forwarding: " + detail, BAD); break;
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

    private void error(String message) {
        JTextArea text = new JTextArea(message);
        text.setEditable(false);
        text.setOpaque(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setColumns(44);
        JOptionPane.showMessageDialog(frame, text, "CipherForward", JOptionPane.WARNING_MESSAGE);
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
