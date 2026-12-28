package org.cipherforward.desktop;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.swing.BorderFactory;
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
 * Setup, one question per page: which mailbox, where to, and which test message the recipient can read. Reads the
 * stored settings to save typing but changes nothing.
 */
final class SetupWindow {
    private static final Color BUSY = new Color(0x8A5A00);
    private static final Color BAD = new Color(0xB3261E);
    private static final String[] PAGES = {"mailbox", "destination", "formats", "result"};

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "setup"));
    private final JFrame frame = new JFrame("CipherForward setup");
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = new JPanel(cards);
    private final JLabel message = new JLabel(" ");
    private final JButton back = new JButton("Back");
    private final JButton next = new JButton("Continue");
    private int page;

    private final JTextField email = new JTextField(30);
    private final JPasswordField password = new JPasswordField(30);
    private final JLabel advice = text(" ");
    private final JTextField imapHost = new JTextField(20);
    private final JTextField imapPort = new JTextField(5);
    private final JComboBox<Security> imapSecurity = new JComboBox<>(Security.values());
    private final JTextField smtpHost = new JTextField(20);
    private final JTextField smtpPort = new JTextField(5);
    private final JComboBox<Security> smtpSecurity = new JComboBox<>(Security.values());

    private final JTextField destination = new JTextField(30);
    private final JTextArea keyInfo = area(8);
    private final JLabel keyWarning = text(" ");

    private final JButton send = new JButton("Send three test messages");
    private final List<JCheckBox> readable = new ArrayList<>();
    private final JCheckBox none = new JCheckBox("I can't read any of them");
    private final JTextArea result = area(12);

    private final Settings settings;
    private final String installId;
    private Credentials credentials;
    private RecipientKey key;
    private boolean sent;

    SetupWindow(Profile profile) throws IOException {
        settings = profile.settings();
        installId = profile.state().installId();
        for (MailFormat f : MailFormat.values()) {
            readable.add(new JCheckBox("I can read Test " + f));
        }
        pages.add(mailboxPage(), PAGES[0]);
        pages.add(destinationPage(), PAGES[1]);
        pages.add(formatsPage(), PAGES[2]);
        pages.add(resultPage(), PAGES[3]);
        prefill(profile);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
        buttons.add(back);
        buttons.add(next);
        back.addActionListener(e -> show(page - 1));
        next.addActionListener(e -> advance());
        JPanel footer = new JPanel(new BorderLayout(12, 0));
        footer.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(0xCCCCCC)),
            BorderFactory.createEmptyBorder(10, 20, 10, 12)));
        footer.add(message, BorderLayout.CENTER);
        footer.add(buttons, BorderLayout.EAST);
        frame.add(pages, BorderLayout.CENTER);
        frame.add(footer, BorderLayout.SOUTH);
        frame.getRootPane().setDefaultButton(next);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(new Dimension(720, 560));
        frame.setLocationRelativeTo(null);
        show(0);
    }

    void open() {
        frame.setVisible(true);
    }

    // ---- Pages

    private static JTextArea area(int rows) {
        JTextArea a = new JTextArea(rows, 50);
        a.setEditable(false);
        a.setLineWrap(true);
        a.setWrapStyleWord(true);
        a.setMargin(new Insets(8, 8, 8, 8));
        return a;
    }

    /** A label that wraps. */
    private static JLabel text(String s) {
        JLabel l = new JLabel();
        set(l, s);
        return l;
    }

    private static void set(JLabel l, String s) {
        String escaped = s.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>");
        l.setText("<html><body style='width:480px'>" + escaped + "</body></html>");
    }

    private static final class Page extends JPanel {
        private int row;

        Page(String title) {
            super(new GridBagLayout());
            setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));
            JLabel l = new JLabel(title);
            l.setFont(l.getFont().deriveFont(Font.BOLD, l.getFont().getSize2D() + 5));
            wide(l, 0);
        }

        Page wide(JComponent c, int gap) {
            GridBagConstraints g = new GridBagConstraints();
            g.gridy = row++;
            g.gridwidth = 2;
            g.weightx = 1;
            g.fill = GridBagConstraints.HORIZONTAL;
            g.insets = new Insets(gap, 0, 4, 0);
            add(c, g);
            return this;
        }

        Page field(String label, JComponent c, JComponent labelled) {
            JLabel l = new JLabel(label);
            l.setLabelFor(labelled);
            // Fractional display scaling can make text slightly wider than measured.
            l.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 6));
            GridBagConstraints g = new GridBagConstraints();
            g.gridy = row++;
            g.anchor = GridBagConstraints.LINE_START;
            g.insets = new Insets(4, 0, 4, 14);
            add(l, g);
            g.gridx = 1;
            g.weightx = 1;
            g.fill = GridBagConstraints.HORIZONTAL;
            g.insets = new Insets(4, 0, 4, 0);
            add(c, g);
            return this;
        }

        /** Keeps the content at the top. */
        JPanel done() {
            JPanel p = new JPanel(new BorderLayout());
            p.add(this, BorderLayout.NORTH);
            return p;
        }
    }

    private static JPanel line(JComponent... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        for (JComponent c : parts) {
            if (p.getComponentCount() > 0) {
                p.add(javax.swing.Box.createHorizontalStrut(8));
            }
            p.add(c);
        }
        return p;
    }

    private JComponent mailboxPage() {
        email.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                fillServers();
            }
        });
        return new Page("1. Which mailbox should be forwarded?")
            .field("Email address", email, email)
            .field("Password or app password", password, password)
            .wide(advice, 2)
            .wide(text("These are filled in for common providers:"), 10)
            .field("Incoming server (IMAP)", line(imapHost, imapPort, imapSecurity), imapHost)
            .field("Outgoing server (SMTP)", line(smtpHost, smtpPort, smtpSecurity), smtpHost)
            .done();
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
        keyWarning.setForeground(BAD);
        return new Page("2. Where should it go?")
            .field("Forward to", destination, destination)
            .wide(text("Public key of that address. In Proton Mail on the web: Settings, All settings, Encryption and "
                + "keys. Under \"Email encryption keys\", choose this address, then Export and Public key."), 10)
            .wide(line(file, paste), 4)
            .wide(new JScrollPane(keyInfo), 6)
            .wide(keyWarning, 4)
            .done();
    }

    private JComponent formatsPage() {
        send.addActionListener(e -> sendTests());
        Page p = new Page("3. Which messages can you read?")
            .wide(text("Mail services differ in what they can decrypt. This sends three harmless messages, called "
                + "Test A, Test B and Test C, each encrypted to the same key but built differently."), 6)
            .wide(line(send), 6)
            .wide(text("Then open them in the destination mailbox (look in Spam too) and tick each one that shows the "
                + "sentence \"You can read this\". If you see BEGIN PGP MESSAGE, it is not readable."), 14);
        for (JCheckBox c : readable) {
            p.wide(c, 2);
            c.addActionListener(e -> none.setSelected(false));
        }
        none.addActionListener(e -> readable.forEach(c -> c.setSelected(false)));
        return p.wide(none, 2).done();
    }

    private JComponent resultPage() {
        return new Page("Result").wide(new JScrollPane(result), 6).done();
    }

    // ---- Moving between pages

    private void show(int target) {
        page = target;
        cards.show(pages, PAGES[page]);
        back.setEnabled(page > 0);
        next.setText(page == 3 ? "Close" : page == 2 ? "Finish" : "Continue");
        working(null);
        status(" ", BUSY);
    }

    private void advance() {
        switch (page) {
            case 0: checkMailbox(); break;
            case 1: checkDestination(); break;
            case 2: finish(); break;
            default: System.exit(0);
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
        back.setEnabled(what == null && page > 0);
        if (what != null) {
            status(what, BUSY);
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
                working(null);
                status(" ", BUSY);
                if (p == null) {
                    whenDone.run();
                } else {
                    error(p);
                }
            });
        });
    }

    private void error(String s) {
        JOptionPane.showMessageDialog(frame, s, "CipherForward", JOptionPane.WARNING_MESSAGE);
    }

    // ---- 1. Mailbox

    private void prefill(Profile profile) {
        email.setText(settings.fromAddress);
        showServers(settings);
        destination.setText(settings.destination);
        try {
            password.setText(profile.loadSecret("imap"));
            credentials = profile.credentials();
            key = profile.key();
        } catch (IOException | ForwardException e) {
            // Then the user enters it again.
        }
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
        set(advice, hint == null ? " " : hint);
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

    private void checkMailbox() {
        fillServers();
        String address = email.getText().trim();
        String secret = new String(password.getPassword());
        if (!address.contains("@") || secret.isEmpty()) {
            error("Enter the email address and its password.");
            return;
        }
        // Keep separate user names and passwords that were set up earlier for the same mailbox.
        boolean same = address.equals(settings.fromAddress) && !settings.imapUser.isEmpty();
        if (!same) {
            settings.imapUser = address;
            settings.smtpUser = "";
            settings.fromAddress = address;
        }
        if (!same || credentials == null || !secret.equals(credentials.imapPassword)) {
            credentials = new Credentials(secret, "");
        }
        settings.imapHost = imapHost.getText().trim();
        settings.imapPort = port(imapPort);
        settings.imapSecurity = (Security) imapSecurity.getSelectedItem();
        settings.smtpHost = smtpHost.getText().trim();
        settings.smtpPort = port(smtpPort);
        settings.smtpSecurity = (Security) smtpSecurity.getSelectedItem();
        // Only the mailbox is complete at this point.
        Settings probe = Settings.fromProperties(settings.toProperties());
        probe.destination = "someone@example.org";
        if (!probe.problems().isEmpty()) {
            error(String.join("\n", probe.problems()));
            return;
        }
        run("Checking the login...", () -> {
            try (ImapMailSource in = new ImapMailSource(settings, credentials);
                 SmtpMailSender out = new SmtpMailSender(settings, credentials)) {
                in.connect();
                out.connect();
            }
        }, () -> show(1));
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
                error(e.getMessage());
            }
        }
    }

    private void pasteKey() {
        JTextArea area = new JTextArea(16, 66);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        if (JOptionPane.showConfirmDialog(frame, new JScrollPane(area), "Paste the public key",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            use(area.getText().getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
        set(keyWarning, other ? "This key is for " + String.join(", ", key.userIds()) + ", not for " + to
            + ". Mail encrypted with it is probably unreadable there." : " ");
    }

    private void checkDestination() {
        showKey();
        settings.destination = destination.getText().trim();
        List<String> problems = settings.problems();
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
        if (key.ownerIs(settings.destination) == Owner.OTHER_ADDRESS) {
            Object[] options = {"Choose another key", "Use it anyway"};
            int answer = JOptionPane.showOptionDialog(frame, "The key does not name " + settings.destination + ".\n"
                + "Unless you know that it belongs there, the messages will be unreadable.", "Wrong key?",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);
            if (answer != 1) {
                return;
            }
        }
        show(2);
    }

    // ---- 3. Formats

    private void sendTests() {
        run("Sending...", () -> {
            PgpMimeBuilder builder = new PgpMimeBuilder(settings, key, installId);
            try (SmtpMailSender out = new SmtpMailSender(settings, credentials)) {
                for (MailFormat f : MailFormat.values()) {
                    out.send(builder.formatTest(f));
                }
            }
        }, () -> {
            sent = true;
            status("Sent to " + settings.destination + ". They can take a few minutes.", BUSY);
        });
    }

    private void finish() {
        List<String> yes = new ArrayList<>();
        for (int i = 0; i < readable.size(); i++) {
            if (readable.get(i).isSelected()) {
                yes.add(MailFormat.values()[i].name());
            }
        }
        if (!sent) {
            error("Send the test messages first.");
        } else if (yes.isEmpty() && !none.isSelected()) {
            error("Tick the messages you can read, or \"I can't read any of them\".");
        } else {
            result.setText(resultText(yes));
            result.setCaretPosition(0);
            show(3);
        }
    }

    /** Nothing here identifies the user, so it can be passed on as it is. */
    private String resultText(List<String> yes) {
        Owner owner = key.ownerIs(settings.destination);
        String details = "\n\nTo pass on:\nReadable: " + (yes.isEmpty() ? "none" : String.join(", ", yes))
            + "\nKey: OpenPGP version " + key.version() + ", post-quantum " + (key.isPostQuantum() ? "yes" : "no")
            + "\nKey names the destination address: " + (owner == Owner.SAME_ADDRESS ? "yes"
                : owner == Owner.OTHER_ADDRESS ? "NO, another address" : "it names no address");
        if (!yes.isEmpty()) {
            return "Format " + yes.get(0) + " works for this mailbox." + details;
        }
        return "None of the formats works. The usual reasons are:\n"
            + "- The private key for this public key is not in the destination account, or it belongs to another "
            + "address. Export the public key again from the destination address itself.\n"
            + "- The mail service does not support this type of key yet." + details;
    }
}
