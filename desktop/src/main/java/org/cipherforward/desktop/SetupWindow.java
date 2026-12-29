package org.cipherforward.desktop;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Profiles;
import org.cipherforward.core.config.ProviderPresets;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.config.Settings.Security;
import org.cipherforward.core.mail.Credentials;
import org.cipherforward.core.mail.ImapMailSource;
import org.cipherforward.core.mail.SmtpMailSender;
import org.cipherforward.core.mime.MailFormat;
import org.cipherforward.core.mime.PgpMimeBuilder;
import org.cipherforward.core.pgp.RecipientKey;
import org.cipherforward.core.pgp.RecipientKey.Owner;

/**
 * Setup, one question per page: which mailbox, where to, which test message the recipient can read, and start.
 * Nothing is stored before the last page.
 */
final class SetupWindow {
    private static final int MAILBOX = 0;
    private static final int DESTINATION = 1;
    private static final int FORMATS = 2;
    private static final int START = 3;

    private final Profiles profiles;
    private final Profile profile;
    private final Consumer<Boolean> whenClosed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "setup"));
    private boolean closed;

    private final JFrame frame = new JFrame("CipherForward setup");
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = new JPanel(cards);
    private final JLabel message = new JLabel(" ");
    private final JButton back = new JButton("Back");
    private final JButton next = new JButton("Continue");
    private int page;

    private final JTextField email = new JTextField(30);
    private final JPasswordField password = new JPasswordField(30);
    private final JLabel advice = Ui.text(" ");
    private final JTextField imapHost = new JTextField(20);
    private final JTextField imapPort = new JTextField(5);
    private final JComboBox<Security> imapSecurity = new JComboBox<>(Security.values());
    private final JTextField smtpHost = new JTextField(20);
    private final JTextField smtpPort = new JTextField(5);
    private final JComboBox<Security> smtpSecurity = new JComboBox<>(Security.values());
    private final JCheckBox special = new JCheckBox("My server needs special settings");
    private final Ui.Form specialForm = new Ui.Form();
    private final JTextField imapUser = new JTextField(30);
    private final JTextField smtpUser = new JTextField(30);
    private final JPasswordField smtpPassword = new JPasswordField(30);
    private final JTextField caFile = new JTextField(30);

    private final JTextField destination = new JTextField(30);
    private final JTextArea keyInfo = Ui.readOnly(8, "Key details");
    private final JLabel keyWarning = Ui.text(" ");

    private final JButton send = new JButton("Send three test messages");
    private final List<JCheckBox> readable = new ArrayList<>();
    private final JCheckBox none = new JCheckBox("I can't read any of them");
    private final JTextArea summary = Ui.readOnly(17, "Summary");

    private final Settings settings;
    private Credentials credentials;
    private RecipientKey key;
    /** Destination and key that test messages were sent to, and that the ticks belong to. */
    private String sentTarget = "";
    private String tickedTarget = "";

    /** @param whenClosed told whether the setup was completed and stored */
    SetupWindow(Profiles profiles, Profile profile, Consumer<Boolean> whenClosed) throws IOException {
        this.profiles = profiles;
        this.profile = profile;
        this.whenClosed = whenClosed;
        this.settings = profiles.startingSettings(profile);
        for (MailFormat f : MailFormat.values()) {
            readable.add(new JCheckBox("I can read Test " + f));
        }
        pages.add(mailboxPage(), "0");
        pages.add(destinationPage(), "1");
        pages.add(formatsPage(), "2");
        pages.add(new Ui.Form().title("4. Ready to start").wide(new JScrollPane(summary), 6).scrolling(), "3");
        prefill();

        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> close(false));
        back.addActionListener(e -> show(page - 1));
        next.addActionListener(e -> advance());
        frame.add(pages, BorderLayout.CENTER);
        frame.add(Ui.footer(message, cancel, back, next), BorderLayout.SOUTH);
        frame.getRootPane().setDefaultButton(next);
        frame.setIconImage(MainWindow.icon(64));
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                close(false);
            }
        });
        frame.setSize(new Dimension(740, 600));
        frame.setLocationRelativeTo(null);
        show(MAILBOX);
    }

    void open() {
        frame.setVisible(true);
        frame.setExtendedState(JFrame.NORMAL);
        frame.toFront();
    }

    void close(boolean completed) {
        if (!closed) {
            closed = true;
            worker.shutdown();
            frame.dispose();
            whenClosed.accept(completed);
        }
    }

    // ---- Pages

    private JComponent mailboxPage() {
        email.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                fillServers();
            }
        });
        Ui.name(imapPort, "Incoming port");
        Ui.name(imapSecurity, "Incoming security");
        Ui.name(smtpPort, "Outgoing port");
        Ui.name(smtpSecurity, "Outgoing security");
        imapUser.putClientProperty("JTextField.placeholderText", "Same as the email address");
        smtpUser.putClientProperty("JTextField.placeholderText", "Same as incoming");
        smtpPassword.putClientProperty("JTextField.placeholderText", "Same as incoming");
        specialForm.setBorder(null);
        specialForm.row("User name, incoming", imapUser)
            .row("User name, outgoing", smtpUser)
            .row("Password, outgoing", smtpPassword)
            .row("Extra CA certificate (PEM file)", caFile);
        special.addActionListener(e -> specialForm.setVisible(special.isSelected()));
        return new Ui.Form()
            .title("1. Which mailbox should be forwarded?")
            .row("Email address", email)
            .row("Password or app password", password)
            .wide(advice, 2)
            .wide(new JLabel("Filled in for common providers:"), 10)
            .row("Incoming server (IMAP)", Ui.line(imapHost, imapPort, imapSecurity), imapHost)
            .row("Outgoing server (SMTP)", Ui.line(smtpHost, smtpPort, smtpSecurity), smtpHost)
            .wide(special, 6)
            .wide(specialForm, 0)
            .scrolling();
    }

    private JComponent destinationPage() {
        JButton file = new JButton("Choose key file...");
        file.addActionListener(e -> chooseKey());
        JButton paste = new JButton("Paste key...");
        paste.addActionListener(e -> pasteKey());
        destination.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                showKey();
            }
        });
        keyWarning.setForeground(Ui.BAD);
        return new Ui.Form()
            .title("2. Where should it go?")
            .row("Forward to", destination)
            .wide(Ui.text("Public key of that address. In Proton Mail on the web: Settings, All settings, Encryption "
                + "and keys. Under \"Email encryption keys\", choose this address, then Export and Public key."), 10)
            .wide(Ui.line(file, paste), 4)
            .wide(new JScrollPane(keyInfo), 6)
            .wide(keyWarning, 4)
            .scrolling();
    }

    private JComponent formatsPage() {
        send.addActionListener(e -> sendTests());
        Ui.Form p = new Ui.Form()
            .title("3. Which messages can you read?")
            .wide(Ui.text("Mail services differ in what they can decrypt. This sends three harmless messages, called "
                + "Test A, Test B and Test C, each encrypted to the same key but built differently."), 6)
            .wide(Ui.line(send), 6)
            .wide(Ui.text("Then open them in the destination mailbox (look in Spam too) and tick each one that shows "
                + "the sentence \"You can read this\". If you see BEGIN PGP MESSAGE, it is not readable."), 14);
        for (JCheckBox c : readable) {
            p.wide(c, 2);
            c.addActionListener(e -> none.setSelected(false));
        }
        none.addActionListener(e -> readable.forEach(c -> c.setSelected(false)));
        return p.wide(none, 2).scrolling();
    }

    // ---- Moving between pages

    private void show(int target) {
        page = target;
        cards.show(pages, String.valueOf(page));
        next.setText(page == START ? "Start forwarding" : "Continue");
        working(null);
        status(" ", Ui.BUSY);
        if (page == FORMATS && !target().equals(tickedTarget)) {
            tickedTarget = target();
            none.setSelected(false);
            MailFormat known = profiles.knownFormat(key, settings.destination);
            for (int i = 0; i < readable.size(); i++) {
                readable.get(i).setSelected(known == MailFormat.values()[i]);
            }
        }
    }

    private void advance() {
        switch (page) {
            case MAILBOX: checkMailbox(); break;
            case DESTINATION: checkDestination(); break;
            case FORMATS: checkFormats(); break;
            default: finish();
        }
    }

    private void status(String s, Color c) {
        message.setForeground(c);
        message.setText(s);
    }

    /** Blocks the buttons while something runs; null means nothing does. */
    private void working(String what) {
        next.setEnabled(what == null);
        send.setEnabled(what == null);
        back.setEnabled(what == null && page > MAILBOX);
        if (what != null) {
            status(what, Ui.BUSY);
        }
    }

    private interface Job {
        void run() throws ForwardException;
    }

    private void run(String what, Job job, Runnable whenDone) {
        working(what);
        worker.execute(() -> {
            String problem = null;
            try {
                job.run();
            } catch (ForwardException | RuntimeException e) {
                problem = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String p = problem;
            SwingUtilities.invokeLater(() -> {
                if (closed) {
                    return;
                }
                working(null);
                status(" ", Ui.BUSY);
                if (p == null) {
                    whenDone.run();
                } else {
                    error(p);
                }
            });
        });
    }

    private void error(String s) {
        Ui.warn(frame, s);
    }

    // ---- 1. Mailbox

    private void prefill() {
        email.setText(settings.fromAddress);
        showServers(settings);
        imapUser.setText(settings.imapUser.equals(settings.fromAddress) ? "" : settings.imapUser);
        smtpUser.setText(settings.smtpUser);
        caFile.setText(settings.caFile);
        destination.setText(settings.destination);
        try {
            password.setText(profile.loadSecret("imap"));
            smtpPassword.setText(profile.loadSecret("smtp"));
        } catch (IOException e) {
            // Then the user enters them again.
        }
        try {
            key = profiles.startingKey(profile);
        } catch (IOException | ForwardException e) {
            // Likewise.
        }
        special.setSelected(!imapUser.getText().isEmpty() || !smtpUser.getText().isEmpty()
            || smtpPassword.getPassword().length > 0 || !caFile.getText().isEmpty());
        specialForm.setVisible(special.isSelected());
        showKey();
    }

    private void showServers(Settings s) {
        imapHost.setText(s.imapHost);
        imapPort.setText(String.valueOf(s.imapPort));
        imapSecurity.setSelectedItem(s.imapSecurity);
        smtpHost.setText(s.smtpHost);
        smtpPort.setText(String.valueOf(s.smtpPort));
        smtpSecurity.setSelectedItem(s.smtpSecurity);
    }

    private void fillServers() {
        Settings s = new Settings();
        String hint = email.getText().contains("@") ? ProviderPresets.apply(email.getText(), s) : null;
        Ui.text(advice, hint == null ? " " : hint);
        if (!s.imapHost.isEmpty() && imapHost.getText().trim().isEmpty()) {
            showServers(s);
        }
    }

    private static int port(JTextField f) {
        try {
            return Integer.parseInt(f.getText().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** A field of the special settings; hidden ones do not count. */
    private String special(JTextField f) {
        return special.isSelected() ? f.getText().trim() : "";
    }

    private String smtpSecret() {
        return special.isSelected() ? new String(smtpPassword.getPassword()) : "";
    }

    private void checkMailbox() {
        fillServers();
        String secret = new String(password.getPassword());
        settings.fromAddress = email.getText().trim();
        if (!settings.fromAddress.contains("@") || secret.isEmpty()) {
            error("Enter the email address and its password.");
            return;
        }
        String user = special(imapUser);
        settings.imapUser = user.isEmpty() ? settings.fromAddress : user;
        settings.smtpUser = special(smtpUser);
        settings.caFile = special(caFile);
        settings.imapHost = imapHost.getText().trim();
        settings.imapPort = port(imapPort);
        settings.imapSecurity = (Security) imapSecurity.getSelectedItem();
        settings.smtpHost = smtpHost.getText().trim();
        settings.smtpPort = port(smtpPort);
        settings.smtpSecurity = (Security) smtpSecurity.getSelectedItem();
        credentials = new Credentials(secret, smtpSecret());
        // Only the mailbox is complete at this point.
        Settings probe = Settings.fromProperties(settings.toProperties());
        probe.destination = "someone@example.org";
        List<String> problems = probe.problems();
        problems.addAll(profiles.problems(profile, probe));
        if (!problems.isEmpty()) {
            error(String.join("\n", problems));
            return;
        }
        run("Checking the login...", () -> {
            try (ImapMailSource in = new ImapMailSource(settings, credentials);
                 SmtpMailSender out = new SmtpMailSender(settings, credentials)) {
                in.connect();
                out.connect();
            }
        }, () -> show(DESTINATION));
    }

    // ---- 2. Destination

    private void chooseKey() {
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
            File f = chooser.getSelectedFile();
            try {
                if (f.length() > 5_000_000) {
                    throw new IOException("This file is too large to be a public key.");
                }
                use(Files.readAllBytes(f.toPath()));
            } catch (IOException e) {
                error("The file could not be read: " + e.getMessage());
            }
        }
    }

    private void pasteKey() {
        JTextArea area = new JTextArea(16, 66);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        if (JOptionPane.showConfirmDialog(frame, new JScrollPane(area), "Paste the public key",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            use(area.getText().getBytes(StandardCharsets.UTF_8));
        }
    }

    private void use(byte[] data) {
        try {
            RecipientKey candidate = RecipientKey.parse(data);
            candidate.checkUsable(false);
            key = candidate;
            showKey();
        } catch (ForwardException e) {
            error(e.getMessage());
        }
    }

    private void showKey() {
        keyInfo.setText(key == null ? "No key chosen yet." : key.describe());
        keyInfo.setCaretPosition(0);
        String to = destination.getText().trim();
        boolean other = key != null && !to.isEmpty() && key.ownerIs(to) == Owner.OTHER_ADDRESS;
        Ui.text(keyWarning, other ? "This key is for " + String.join(", ", key.userIds()) + ", not for " + to
            + ". Mail encrypted with it is probably unreadable there." : " ");
    }

    private String target() {
        return key == null ? "" : key.fingerprint() + " " + destination.getText().trim();
    }

    private void checkDestination() {
        showKey();
        settings.destination = destination.getText().trim();
        List<String> problems = settings.problems();
        problems.addAll(profiles.problems(profile, settings));
        if (key == null) {
            problems.add("Choose the public key.");
        }
        if (!problems.isEmpty()) {
            error(String.join("\n", problems));
            return;
        }
        try {
            key.checkUsable(settings.requirePostQuantum);
        } catch (ForwardException e) {
            error(e.getMessage());
            return;
        }
        if (key.ownerIs(settings.destination) != Owner.OTHER_ADDRESS
            || Ui.second(frame, "The key does not name " + settings.destination + ".\nUnless you know that it "
                + "belongs there, the messages will be unreadable.", "Choose another key", "Use it anyway")) {
            show(FORMATS);
        }
    }

    // ---- 3. Formats

    private void sendTests() {
        String target = target();
        run("Sending...", () -> {
            PgpMimeBuilder builder = new PgpMimeBuilder(settings, key, profile.state().installId());
            try (SmtpMailSender out = new SmtpMailSender(settings, credentials)) {
                for (MailFormat f : MailFormat.values()) {
                    out.send(builder.formatTest(f));
                }
            }
        }, () -> {
            sentTarget = target;
            status("Sent to " + settings.destination + ". They can take a few minutes.", Ui.GOOD);
        });
    }

    private void checkFormats() {
        MailFormat best = null;
        for (MailFormat f : MailFormat.values()) {
            if (best == null && readable.get(f.ordinal()).isSelected()) {
                best = f;
            }
        }
        if (!target().equals(sentTarget) && profiles.knownFormat(key, settings.destination) == null) {
            error("Send the test messages first.");
        } else if (none.isSelected()) {
            if (Ui.second(frame, "Forwarding cannot start, because you could not read the messages.\n\n"
                + "Usually the public key belongs to another address, or its private key is not in the destination "
                + "account. Export the public key again from the destination address itself.\n\n"
                + "Otherwise the mail service does not support this type of key yet.", "Close",
                "Choose another key")) {
                show(DESTINATION);
            }
        } else if (best == null) {
            error("Tick the messages you can read, or \"I can't read any of them\".");
        } else {
            settings.format = best;
            summary.setText("New mail for " + settings.fromAddress + "\nwill be encrypted and sent to "
                + settings.destination + ".\nMail that is already in the mailbox is not forwarded.\n\nFormat: " + best
                + "\n\nKey:\n" + key.describe());
            summary.setCaretPosition(0);
            show(START);
        }
    }

    // ---- 4. Start

    private void finish() {
        try {
            profile.saveCredentials(new String(password.getPassword()), smtpSecret());
            profile.saveKey(key);
            profile.saveSettings(settings);
        } catch (IOException | ForwardException e) {
            error("The setup could not be saved: " + e.getMessage());
            return;
        }
        close(true);
    }
}
