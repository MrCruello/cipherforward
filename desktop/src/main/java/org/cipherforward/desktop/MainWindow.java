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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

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
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Profiles;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.engine.EngineListener.Level;
import org.cipherforward.core.engine.EngineListener.State;

/** Shows all mailboxes and what happens to them. Everything that is entered lives in {@link SetupWindow}. */
final class MainWindow implements MailboxRunner.Owner {
    private final Profiles profiles;
    private final List<MailboxRunner> mailboxes = new ArrayList<>();
    private final JFrame frame = new JFrame("CipherForward");

    private final JLabel status = new JLabel("Stopped");
    private final Mailboxes model = new Mailboxes();
    private final JTable table = new JTable(model);
    private final JButton change = new JButton("Change setup...");
    private final JButton options = new JButton("Options...");
    private final JButton toggleOne = new JButton("Stop");
    private final JButton remove = new JButton("Remove...");
    private final JList<String> activity = new JList<>();
    private final JLabel failures = new JLabel();
    private final JButton saveSent = new JButton("Save last sent message...");
    private final JButton retry = new JButton("Retry failed");
    private final JButton forget = new JButton("Clear failed");
    private final JButton toggle = new JButton("Start forwarding");
    private final JButton checkNow = new JButton("Check now");

    private SetupWindow setup;
    private TrayIcon tray;

    MainWindow(Profiles profiles) {
        this.profiles = profiles;
        for (Profile p : profiles.list()) {
            mailboxes.add(new MailboxRunner(p, this));
        }
        frame.setIconImages(List.of(icon(16), icon(32), icon(64)));
        frame.add(header(), BorderLayout.NORTH);
        frame.add(activityList(), BorderLayout.CENTER);
        frame.add(Ui.footer(new JLabel(), checkNow, toggle), BorderLayout.SOUTH);
        toggle.addActionListener(e -> toggleAll());
        checkNow.addActionListener(e -> mailboxes.forEach(MailboxRunner::checkNow));
        select(0);
        changed();
        refreshActivity();
        frame.setMinimumSize(new Dimension(700, 480));
        frame.setSize(820, 600);
        frame.setLocationRelativeTo(null);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (tray != null) {
                    frame.setVisible(false);
                    if (anyRunning()) {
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
        if (mailboxes.isEmpty()) {
            openSetup(null, false, true);
            return;
        }
        if (!minimized || tray == null) {
            frame.setVisible(true);
        }
        for (MailboxRunner m : mailboxes) {
            try {
                if (m.profile.enabled()) {
                    m.start();
                }
            } catch (IOException e) {
                problem(m, e.getMessage());
            }
        }
    }

    // ---- Layout

    /** One row per mailbox. */
    private final class Mailboxes extends AbstractTableModel {
        private final String[] names = {"Mailbox", "Forwarded to", "State"};

        @Override
        public int getRowCount() {
            return mailboxes.size();
        }

        @Override
        public int getColumnCount() {
            return names.length;
        }

        @Override
        public String getColumnName(int column) {
            return names[column];
        }

        @Override
        public Object getValueAt(int row, int column) {
            MailboxRunner m = mailboxes.get(row);
            if (column == 0) {
                return m.profile.name();
            }
            if (column == 2) {
                return m.text();
            }
            try {
                Settings s = m.profile.settings();
                return s.destination + "  (format " + s.format + ")";
            } catch (IOException e) {
                return "";
            }
        }
    }

    private JComponent header() {
        status.setFont(status.getFont().deriveFont(Font.BOLD, status.getFont().getSize2D() + 5));
        Ui.name(table, "Mailboxes");
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(table.getRowHeight() + 8);
        table.getTableHeader().setReorderingAllowed(false);
        table.getColumnModel().getColumn(0).setPreferredWidth(200);
        table.getColumnModel().getColumn(1).setPreferredWidth(230);
        table.getColumnModel().getColumn(2).setPreferredWidth(320);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public java.awt.Component getTableCellRendererComponent(JTable t, Object value, boolean selected,
                                                                    boolean focused, int row, int column) {
                super.getTableCellRendererComponent(t, value, selected, false, row, column);
                setToolTipText(String.valueOf(value));
                if (!selected) {
                    setForeground(column == 2 ? mailboxes.get(row).color() : t.getForeground());
                }
                return this;
            }
        });
        table.getSelectionModel().addListSelectionListener(e -> showButtons());
        JScrollPane list = new JScrollPane(table);
        list.setPreferredSize(new Dimension(600, 150));

        JButton add = new JButton("Add mailbox...");
        add.addActionListener(e -> openSetup(null, false, false));
        change.addActionListener(e -> changeSetup());
        options.addActionListener(e -> editOptions());
        toggleOne.addActionListener(e -> {
            MailboxRunner m = selected();
            if (m.running()) {
                m.stop();
            } else {
                m.start();
            }
            changed();
        });
        remove.addActionListener(e -> removeMailbox());

        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setBorder(BorderFactory.createEmptyBorder(16, 20, 8, 20));
        p.add(status, BorderLayout.NORTH);
        p.add(list, BorderLayout.CENTER);
        p.add(Ui.line(add, change, options, toggleOne, remove), BorderLayout.SOUTH);
        return p;
    }

    private JComponent activityList() {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setBorder(BorderFactory.createEmptyBorder(8, 20, 12, 20));
        Ui.name(activity, "Activity, newest first");
        p.add(new JScrollPane(activity), BorderLayout.CENTER);
        retry.addActionListener(e -> mailboxes.forEach(m -> m.background(() -> {
            m.profile.state().retryFailures();
            m.checkNow();
        }, this::refreshActivity)));
        forget.addActionListener(e -> mailboxes.forEach(m -> m.background(() ->
            m.profile.state().forgetFailures(), this::refreshActivity)));
        saveSent.setToolTipText("The encrypted message of the selected mailbox exactly as it was sent, to compare it "
            + "with what arrived");
        saveSent.addActionListener(e -> saveLastSent());
        p.add(Ui.line(failures, retry, forget, saveSent), BorderLayout.SOUTH);
        return p;
    }

    /** The selected mailbox, or null. */
    private MailboxRunner selected() {
        int row = table.getSelectedRow();
        return row < 0 || row >= mailboxes.size() ? null : mailboxes.get(row);
    }

    private void select(int row) {
        if (row >= 0 && row < mailboxes.size()) {
            table.setRowSelectionInterval(row, row);
        }
    }

    private boolean anyRunning() {
        return mailboxes.stream().anyMatch(MailboxRunner::running);
    }

    private void showButtons() {
        MailboxRunner m = selected();
        change.setEnabled(m != null);
        options.setEnabled(m != null);
        remove.setEnabled(m != null);
        toggleOne.setEnabled(m != null);
        toggleOne.setText(m != null && !m.running() ? "Start" : "Stop");
        toggleOne.setVisible(mailboxes.size() > 1);
        saveSent.setEnabled(m != null && m.profile.state().lastSent() != null);
    }

    // ---- Setup

    /** Never beside a running engine of the same mailbox. The others go on. */
    private void changeSetup() {
        MailboxRunner m = selected();
        boolean resume = m.running();
        frame.setVisible(false);
        m.pause(() -> openSetup(m, resume, false));
    }

    /** @param m the mailbox to change, or null to add one */
    private void openSetup(MailboxRunner m, boolean resume, boolean firstStart) {
        frame.setVisible(false);
        try {
            Profile p = m == null ? profiles.create() : m.profile;
            setup = new SetupWindow(profiles, p, completed -> setupClosed(m, p, completed, resume, firstStart));
            setup.open();
        } catch (IOException e) {
            Ui.warn(null, e.getMessage());
            setup = null;
            frame.setVisible(true);
        }
    }

    private void setupClosed(MailboxRunner existing, Profile p, boolean completed, boolean resume,
                             boolean firstStart) {
        setup = null;
        if (!completed && firstStart) {
            quit();
            return;
        }
        MailboxRunner m = existing;
        if (completed && existing == null) {
            m = new MailboxRunner(p, this);
            mailboxes.add(m);
            model.fireTableDataChanged();
            select(mailboxes.size() - 1);
        } else if (!completed && existing == null) {
            try {
                profiles.discard(p);
            } catch (IOException e) {
                Ui.warn(null, e.getMessage());
            }
        }
        frame.setVisible(true);
        if (completed || resume) {
            m.start();
        }
        changed();
        refreshActivity();
        if (completed) {
            offerKey(p);
        }
    }

    /** Replacing a key usually concerns every mailbox that forwards to the same address. */
    private void offerKey(Profile p) {
        List<Profile> others = profiles.withOldKey(p);
        if (others.isEmpty()) {
            return;
        }
        StringBuilder names = new StringBuilder();
        others.forEach(o -> names.append("\n").append(o.name()));
        if (!Ui.second(frame, "These mailboxes forward to the same address with a different key:" + names
            + "\n\nUse the new key for them too?", "Keep their key", "Use the new key")) {
            return;
        }
        for (MailboxRunner m : mailboxes) {
            if (others.contains(m.profile)) {
                m.background(() -> profiles.copyKey(p, m.profile), () -> {
                    if (m.running()) {
                        m.start();
                    }
                });
            }
        }
    }

    private void editOptions() {
        MailboxRunner m = selected();
        try {
            if (OptionsDialog.edit(frame, profiles, m.profile)) {
                if (m.running()) {
                    m.start();
                }
                changed();
            }
        } catch (IOException e) {
            Ui.warn(frame, e.getMessage());
        }
    }

    private void removeMailbox() {
        MailboxRunner m = selected();
        if (!Ui.second(frame, "Remove " + m.profile.name() + " from the list?\n\nIts password, key and history are "
            + "deleted here, and its new mail is no longer forwarded. Mail in the mailbox is not touched.", "Keep",
            "Remove")) {
            return;
        }
        m.pause(() -> m.background(() -> profiles.remove(m.profile), () -> {
            int row = mailboxes.indexOf(m);
            m.shutdown();
            mailboxes.remove(m);
            model.fireTableDataChanged();
            select(Math.min(row, mailboxes.size() - 1));
            changed();
            refreshActivity();
        }));
    }

    // ---- Forwarding

    private void toggleAll() {
        boolean stop = anyRunning();
        for (MailboxRunner m : mailboxes) {
            if (stop && m.running()) {
                m.stop();
            } else if (!stop) {
                m.start();
            }
        }
        changed();
    }

    private void saveLastSent() {
        byte[] message = selected().profile.state().lastSent();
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
        // Keeps the "enabled" settings, so forwarding resumes at the next start.
        List<Future<?>> ended = new ArrayList<>();
        mailboxes.forEach(m -> ended.add(m.shutdown()));
        new Thread(() -> {
            for (Future<?> f : ended) {
                try {
                    f.get();
                } catch (InterruptedException | ExecutionException e) {
                    // Quitting anyway.
                }
            }
            System.exit(0);
        }, "quit").start();
    }

    private String named(MailboxRunner m, String text) {
        return mailboxes.size() > 1 ? m.profile.name() + ": " + text : text;
    }

    @Override
    public void changed() {
        if (!mailboxes.isEmpty()) {
            model.fireTableRowsUpdated(0, mailboxes.size() - 1);
        }
        showButtons();
        boolean on = anyRunning();
        boolean several = mailboxes.size() > 1;
        toggle.setText((on ? "Stop " : "Start ") + (several ? "all" : "forwarding"));
        toggle.setEnabled(!mailboxes.isEmpty());
        checkNow.setEnabled(on);
        showStatus();
    }

    /** The most important state of all mailboxes. */
    private void showStatus() {
        if (mailboxes.isEmpty()) {
            setStatus("No mailbox", Color.DARK_GRAY);
            return;
        }
        for (State s : new State[] {State.ERROR, State.RETRYING, State.CONNECTING}) {
            for (MailboxRunner m : mailboxes) {
                if (m.state() == s) {
                    setStatus(named(m, m.text()), m.color());
                    return;
                }
            }
        }
        long on = mailboxes.stream().filter(MailboxRunner::running).count();
        if (on == 0) {
            setStatus("Stopped", Color.DARK_GRAY);
        } else if (mailboxes.size() == 1) {
            setStatus(mailboxes.get(0).text(), mailboxes.get(0).color());
        } else {
            setStatus("Watching " + (on == mailboxes.size() ? "" : on + " of ") + mailboxes.size() + " mailboxes",
                Ui.GOOD);
        }
    }

    @Override
    public void event(MailboxRunner from, Level level, String text) {
        refreshActivity();
        if (level == Level.ERROR && tray != null && !frame.isVisible()) {
            tray.displayMessage("CipherForward", named(from, text), TrayIcon.MessageType.ERROR);
        }
    }

    @Override
    public void problem(MailboxRunner from, String text) {
        Ui.warn(frame, named(from, text));
        refreshActivity();
    }

    private void refreshActivity() {
        activity.setListData(profiles.activity().toArray(new String[0]));
        int failed = mailboxes.stream().mapToInt(m -> m.profile.state().failures().size()).sum();
        failures.setText(failed == 0 ? "No failed messages" : failed + " could not be forwarded");
        retry.setEnabled(failed > 0);
        forget.setEnabled(failed > 0);
        showButtons();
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
