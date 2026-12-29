package org.cipherforward.core.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import org.cipherforward.core.mime.MailFormat;

/** All user settings except passwords and the recipient key, which are stored separately. */
public final class Settings {
    /** Unencrypted connections are deliberately not offered. */
    public enum Security { TLS, STARTTLS }

    public enum AfterForward {
        NOTHING, MARK_READ, MOVE, TRASH, DELETE;

        /** Whether the original is taken away from the user's mail. */
        public boolean erases() {
            return this == TRASH || this == DELETE;
        }
    }

    /** Android only: how new mail is noticed. */
    public enum SyncMode { PERIODIC, INSTANT }

    private static final List<String> TRASH_NAMES = List.of("trash", "bin", "deleted", "deleted items",
        "deleted messages", "papierkorb", "gel\u00f6scht", "gel\u00f6schte elemente", "corbeille",
        "\u00e9l\u00e9ments supprim\u00e9s", "papelera", "elementos eliminados", "cestino", "posta eliminata");

    public String imapHost = "";
    public int imapPort = 993;
    public Security imapSecurity = Security.TLS;
    public String imapUser = "";
    public String imapFolder = "INBOX";

    public String smtpHost = "";
    public int smtpPort = 465;
    public Security smtpSecurity = Security.TLS;
    /** Blank means: same login as IMAP. */
    public String smtpUser = "";
    public String fromAddress = "";

    public String destination = "";
    public String outerSubject = "Encrypted message";
    /** Shows the subject of the original, readable for everyone on the way, instead of {@link #outerSubject}. */
    public boolean keepSubject;
    /** Shows who wrote the original, readable for everyone on the way, and lets replies go there. */
    public boolean showSender;
    /** C by default, because every OpenPGP program of recent years can read it. */
    public MailFormat format = MailFormat.C;
    public boolean requirePostQuantum;
    public boolean attachOriginal;

    public AfterForward afterForward = AfterForward.NOTHING;
    public String moveFolder = "";
    public int maxMessageMb = 25;
    /** Used when the server has no push support. */
    public int pollMinutes = 5;
    public SyncMode syncMode = SyncMode.PERIODIC;
    /** Optional PEM file with an extra CA certificate, for self-hosted servers. Desktop and headless only. */
    public String caFile = "";

    /** Returns readable problems; empty means the settings are complete. */
    public List<String> problems() {
        List<String> p = new ArrayList<>();
        checkServer(p, "Incoming (IMAP)", imapHost, imapPort);
        if (imapUser.trim().isEmpty()) {
            p.add("Enter the mailbox user name.");
        }
        if (imapFolder.trim().isEmpty()) {
            p.add("Enter the folder to watch.");
        }
        checkServer(p, "Outgoing (SMTP)", smtpHost, smtpPort);
        boolean fromOk = checkAddress(p, "sender", fromAddress);
        boolean toOk = checkAddress(p, "destination", destination);
        if (toOk && (sameAddress(destination, fromAddress) || sameAddress(destination, imapUser)) && fromOk) {
            p.add("The destination is the watched mailbox itself, which would loop forever.");
        }
        if (afterForward == AfterForward.MOVE) {
            if (moveFolder.trim().isEmpty()) {
                p.add("Enter the folder to move forwarded messages to.");
            } else if (moveFolder.trim().equalsIgnoreCase(imapFolder.trim())) {
                p.add("The folder to move messages to must differ from the watched folder.");
            }
        }
        if (afterForward.erases() && isTrash(imapFolder)) {
            p.add("The watched folder is the trash itself, so originals cannot be erased from it.");
        }
        if (maxMessageMb < 1 || maxMessageMb > 100) {
            p.add("The size limit must be between 1 and 100 MB.");
        }
        if (pollMinutes < 1 || pollMinutes > 1440) {
            p.add("The check interval must be between 1 and 1440 minutes.");
        }
        return p;
    }

    private static void checkServer(List<String> p, String label, String host, int port) {
        if (!host.trim().matches("[A-Za-z0-9.:_-]+")) {
            p.add(label + ": enter a valid server name.");
        }
        if (port < 1 || port > 65535) {
            p.add(label + ": the port must be between 1 and 65535.");
        }
    }

    private static boolean checkAddress(List<String> p, String label, String address) {
        if (isAddress(address)) {
            return true;
        }
        p.add("Enter a valid " + label + " address.");
        return false;
    }

    /** Strict on purpose: these values are written into message headers. */
    public static boolean isAddress(String address) {
        if (address.matches("[!-~&&[^<>\",;:()\\[\\]\\\\]]+@[A-Za-z0-9.-]+")) {
            try {
                new InternetAddress(address, true);
                return true;
            } catch (AddressException e) {
                // fall through
            }
        }
        return false;
    }

    /** Recognises a trash folder by its usual names, because not every server says which one it is. */
    public static boolean isTrash(String folder) {
        String s = folder.trim().toLowerCase(Locale.ROOT);
        return TRASH_NAMES.contains(s.substring(Math.max(s.lastIndexOf('/'), s.lastIndexOf('.')) + 1));
    }

    /** Compares addresses the way Gmail delivers them too: ignoring case, "+tag" and, for Gmail, dots. */
    static boolean sameAddress(String a, String b) {
        return canonical(a).equals(canonical(b));
    }

    private static String canonical(String address) {
        String s = address.trim().toLowerCase(Locale.ROOT);
        int at = s.lastIndexOf('@');
        if (at < 0) {
            return s;
        }
        String local = s.substring(0, at);
        String domain = s.substring(at + 1);
        int plus = local.indexOf('+');
        if (plus > 0) {
            local = local.substring(0, plus);
        }
        if (domain.equals("gmail.com") || domain.equals("googlemail.com")) {
            local = local.replace(".", "");
            domain = "gmail.com";
        }
        return local + "@" + domain;
    }

    public String effectiveSmtpUser() {
        return smtpUser.trim().isEmpty() ? imapUser : smtpUser;
    }

    public Properties toProperties() {
        Properties p = new Properties();
        p.setProperty("imap.host", imapHost.trim());
        p.setProperty("imap.port", String.valueOf(imapPort));
        p.setProperty("imap.security", imapSecurity.name());
        p.setProperty("imap.user", imapUser.trim());
        p.setProperty("imap.folder", imapFolder.trim());
        p.setProperty("smtp.host", smtpHost.trim());
        p.setProperty("smtp.port", String.valueOf(smtpPort));
        p.setProperty("smtp.security", smtpSecurity.name());
        p.setProperty("smtp.user", smtpUser.trim());
        p.setProperty("smtp.from", fromAddress.trim());
        p.setProperty("forward.to", destination.trim());
        p.setProperty("forward.subject", outerSubject.trim());
        p.setProperty("forward.keep-subject", String.valueOf(keepSubject));
        p.setProperty("forward.show-sender", String.valueOf(showSender));
        p.setProperty("forward.format", format.name());
        p.setProperty("forward.require-post-quantum", String.valueOf(requirePostQuantum));
        p.setProperty("forward.attach-original", String.valueOf(attachOriginal));
        p.setProperty("forward.max-message-mb", String.valueOf(maxMessageMb));
        p.setProperty("after.action", afterForward.name());
        p.setProperty("after.move-folder", moveFolder.trim());
        p.setProperty("poll.minutes", String.valueOf(pollMinutes));
        p.setProperty("sync.mode", syncMode.name());
        p.setProperty("tls.ca-file", caFile.trim());
        return p;
    }

    /** @throws IllegalArgumentException with a readable message if a value cannot be parsed */
    public static Settings fromProperties(Properties p) {
        Settings d = new Settings();
        d.imapHost = text(p, "imap.host", d.imapHost);
        d.imapPort = number(p, "imap.port", d.imapPort);
        d.imapSecurity = choice(p, "imap.security", d.imapSecurity);
        d.imapUser = text(p, "imap.user", d.imapUser);
        d.imapFolder = text(p, "imap.folder", d.imapFolder);
        d.smtpHost = text(p, "smtp.host", d.smtpHost);
        d.smtpPort = number(p, "smtp.port", d.smtpPort);
        d.smtpSecurity = choice(p, "smtp.security", d.smtpSecurity);
        d.smtpUser = text(p, "smtp.user", d.smtpUser);
        d.fromAddress = text(p, "smtp.from", d.fromAddress);
        d.destination = text(p, "forward.to", d.destination);
        d.outerSubject = text(p, "forward.subject", d.outerSubject);
        d.keepSubject = flag(p, "forward.keep-subject");
        d.showSender = flag(p, "forward.show-sender");
        d.format = choice(p, "forward.format", d.format);
        d.requirePostQuantum = flag(p, "forward.require-post-quantum");
        d.attachOriginal = flag(p, "forward.attach-original");
        d.maxMessageMb = number(p, "forward.max-message-mb", d.maxMessageMb);
        d.afterForward = choice(p, "after.action", d.afterForward);
        d.moveFolder = text(p, "after.move-folder", d.moveFolder);
        d.pollMinutes = number(p, "poll.minutes", d.pollMinutes);
        d.syncMode = choice(p, "sync.mode", d.syncMode);
        d.caFile = text(p, "tls.ca-file", d.caFile);
        return d;
    }

    private static String text(Properties p, String key, String fallback) {
        String v = p.getProperty(key);
        return v == null ? fallback : v.trim();
    }

    private static int number(Properties p, String key, int fallback) {
        String v = text(p, key, "");
        if (v.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a whole number, not \"" + v + "\"");
        }
    }

    /** Strict, so that a typo cannot silently switch off a security option. */
    private static boolean flag(Properties p, String key) {
        String v = text(p, key, "false").toLowerCase(Locale.ROOT);
        if (!v.equals("true") && !v.equals("false") && !v.isEmpty()) {
            throw new IllegalArgumentException(key + " must be true or false, not \"" + v + "\"");
        }
        return v.equals("true");
    }

    private static <E extends Enum<E>> E choice(Properties p, String key, E fallback) {
        String v = text(p, key, "");
        if (v.isEmpty()) {
            return fallback;
        }
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), v.toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(key + " has an unknown value \"" + v + "\"");
        }
    }
}
