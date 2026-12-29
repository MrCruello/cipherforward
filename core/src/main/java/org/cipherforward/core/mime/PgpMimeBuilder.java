package org.cipherforward.core.mime;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MailDateFormat;
import jakarta.mail.internet.MimeUtility;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.pgp.PgpEncryptor;
import org.cipherforward.core.pgp.RecipientKey;

/**
 * Builds the messages that are sent: RFC 3156 multipart/encrypted, always. Everything about the original message,
 * including who sent it and its subject, goes inside the encryption. Those two are shown outside only on request.
 */
public final class PgpMimeBuilder {
    /** Lists the CipherForward installations a message has passed through, to break forwarding loops. */
    public static final String TRACE_HEADER = "X-CipherForward-Trace";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_TRACE = 500;
    private static final int MAX_VISIBLE_SUBJECT = 200;
    private static final int MAX_VISIBLE_NAME = 100;
    private static final int MAX_ADDRESS = 254;
    private static final Pattern ONE_ADDRESS = Pattern.compile("([^<>]*)<([^<>]*)>\\s*");

    private final Settings settings;
    private final RecipientKey key;
    private final String installId;

    public PgpMimeBuilder(Settings settings, RecipientKey key, String installId) {
        this.settings = settings;
        this.key = key;
        this.installId = installId;
    }

    /** Wraps a received message for forwarding. */
    public byte[] forward(RawMessage original) throws ForwardException {
        return envelope(settings.format, settings.keepSubject ? subject(original) : settings.outerSubject,
            settings.showSender ? senderHeaders(original) : fromHeader(null), trace(original), content(original));
    }

    private static String subject(RawMessage original) {
        String s = original.decodedHeader("Subject");
        if (s.trim().isEmpty()) {
            return "(no subject)";
        }
        return shortened(s, MAX_VISIBLE_SUBJECT);
    }

    /** The complete text is inside; some servers refuse messages with an extremely long header. */
    private static String shortened(String s, int max) {
        return s.codePointCount(0, s.length()) <= max ? s : s.substring(0, s.offsetByCodePoints(0, max)) + "...";
    }

    /** The own address, which servers insist on, with the name that mail programs show in the message list. */
    private String fromHeader(String name) {
        if (name == null) {
            return "From: <" + settings.fromAddress + ">\r\n";
        }
        try {
            String value = new InternetAddress(settings.fromAddress, name, "UTF-8").toString();
            // Long encoded names are already spread over several lines.
            return "From: " + (value.contains("\n") ? value : MimeUtility.fold(6, value)) + "\r\n";
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Shows the original's sender and directs replies there; without a usable address, nothing changes. */
    private String senderHeaders(RawMessage original) {
        InternetAddress sender = firstAddress(original, "From");
        if (sender == null) {
            return fromHeader(null);
        }
        // Invisible characters could disguise the address, and "=?" could make mail programs decode the name again.
        String name = sender.getPersonal() == null ? "" : sender.getPersonal()
            .replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]+", " ").replaceAll("\\p{Cf}", "").replace("=?", "= ?").trim();
        String address = sender.getAddress();
        InternetAddress reply = firstAddress(original, "Reply-To");
        return fromHeader(name.isEmpty() || name.equalsIgnoreCase(address) ? address
                : shortened(name, MAX_VISIBLE_NAME) + " (" + address + ")")
            + "Reply-To: <" + (reply == null ? sender : reply).getAddress() + ">\r\n";
    }

    private static InternetAddress firstAddress(RawMessage original, String header) {
        for (String raw : original.headers(header)) {
            String value = RawMessage.unicode(raw);
            try {
                for (InternetAddress a : InternetAddress.parseHeader(value, false)) {
                    if (usable(a.getAddress())) {
                        return a;
                    }
                }
            } catch (AddressException e) {
                // Perhaps only the name is malformed.
            }
            // Some programs write characters like "@" into an encoded name, which the parser does not accept.
            Matcher m = ONE_ADDRESS.matcher(value);
            if (m.matches() && usable(m.group(2))) {
                try {
                    return new InternetAddress(m.group(2), MimeUtility.decodeText(m.group(1).trim()), "UTF-8");
                } catch (UnsupportedEncodingException | RuntimeException e) {
                    InternetAddress unnamed = new InternetAddress();
                    unnamed.setAddress(m.group(2));
                    return unnamed;
                }
            }
        }
        return null;
    }

    private static boolean usable(String address) {
        return address != null && address.length() <= MAX_ADDRESS && Settings.isAddress(address);
    }

    /** A harmless message in the chosen format. */
    public byte[] testMessage() throws ForwardException {
        return testMessage(settings.format, settings.outerSubject);
    }

    /** One of the messages the recipient compares during setup, built exactly like a forwarded one. */
    public byte[] formatTest(MailFormat format) throws ForwardException {
        return testMessage(format, "Test " + format);
    }

    private byte[] testMessage(MailFormat format, String subject) throws ForwardException {
        String original = "From: CipherForward <" + settings.fromAddress + ">\r\n"
            + "Subject: " + encoded(subject, 9) + "\r\n"
            + "Content-Type: text/plain; charset=utf-8\r\n\r\n"
            + "You can read this, so format " + format + " works.\r\n";
        return envelope(format, subject, fromHeader(null), installId,
            content(new RawMessage(original.getBytes(StandardCharsets.UTF_8))));
    }

    // ---- Inside the encryption

    private byte[] content(RawMessage original) {
        String boundary = randomToken();
        String subject = original.decodedHeader("Subject");
        ByteArrayOutputStream out = new ByteArrayOutputStream(original.data().length + 2048);
        // Mail programs that know "protected headers" show this subject instead of the visible one.
        ascii(out, "Content-Type: multipart/mixed; boundary=\"" + boundary + "\"; protected-headers=\"v1\"\r\n"
            + "Subject: " + encoded(subject.isEmpty() ? "(no subject)" : subject, 9) + "\r\n\r\n"
            + "--" + boundary + "\r\n"
            + "Content-Type: text/plain; charset=utf-8\r\n"
            + "Content-Transfer-Encoding: base64\r\n\r\n"
            + Base64.getMimeEncoder().encodeToString(summary(original).getBytes(StandardCharsets.UTF_8)) + "\r\n"
            + "\r\n--" + boundary + "\r\n");
        int from = 0;
        if (settings.attachOriginal) {
            ascii(out, "Content-Type: message/rfc822\r\n"
                + "Content-Disposition: attachment; filename=\"original.eml\"\r\n\r\n");
        } else {
            ascii(out, original.rawContentHeaders() + "\r\n");
            from = original.bodyStart();
        }
        out.write(original.data(), from, original.data().length - from);
        ascii(out, "\r\n--" + boundary + "--\r\n");
        return out.toByteArray();
    }

    private static String summary(RawMessage original) {
        StringBuilder sb = new StringBuilder("---------- Forwarded message ----------\r\n");
        for (String name : new String[] {"From", "Date", "Subject", "To", "Cc", "Reply-To"}) {
            String value = original.decodedHeader(name);
            if (!value.isEmpty()) {
                sb.append(name).append(": ").append(value).append("\r\n");
            }
        }
        return sb.append("\r\n").toString();
    }

    // ---- Outside the encryption

    private byte[] envelope(MailFormat format, String subject, String fromHeaders, String trace, byte[] content)
        throws ForwardException {
        byte[] armored = PgpEncryptor.encrypt(key, content, settings.requirePostQuantum, format.encryption);
        String boundary = randomToken();
        String from = settings.fromAddress;
        boolean d = format.described;
        ByteArrayOutputStream out = new ByteArrayOutputStream(armored.length / 60 * 62 + 2048);
        ascii(out, fromHeaders
            + "To: <" + settings.destination + ">\r\n"
            + "Subject: " + encoded(subject, 9) + "\r\n"
            + "Date: " + new MailDateFormat().format(new Date()) + "\r\n"
            + "Message-ID: <" + randomToken() + from.substring(from.lastIndexOf('@')) + ">\r\n"
            + "Auto-Submitted: auto-forwarded\r\n"
            + TRACE_HEADER + ": " + trace + "\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/encrypted; protocol=\"application/pgp-encrypted\";\r\n"
            + " boundary=\"" + boundary + "\"\r\n\r\n"
            + (d ? "This is an OpenPGP/MIME encrypted message (RFC 9580 and RFC 3156)\r\n" : "")
            + "--" + boundary + "\r\n"
            + "Content-Type: application/pgp-encrypted\r\n"
            + (d ? "Content-Description: PGP/MIME version identification\r\n" : "")
            + "\r\nVersion: 1\r\n\r\n"
            + "--" + boundary + "\r\n"
            + "Content-Type: application/octet-stream" + (d ? "; name=\"encrypted.asc\"" : "") + "\r\n"
            + (d ? "Content-Description: OpenPGP encrypted message\r\n"
                + "Content-Disposition: inline; filename=\"encrypted.asc\"\r\n" : "")
            + "\r\n");
        // The library ends lines the way the computer does; mail needs CRLF everywhere.
        ascii(out, new String(armored, StandardCharsets.US_ASCII).replace("\r", "").replace("\n", "\r\n"));
        ascii(out, "\r\n--" + boundary + "--\r\n");
        return out.toByteArray();
    }

    /** Installation ids are copied only if well-formed, because the incoming header may come from anyone. */
    private String trace(RawMessage original) {
        StringBuilder sb = new StringBuilder();
        for (String header : original.headers(TRACE_HEADER)) {
            for (String id : header.split("[\\s,]+")) {
                if (id.matches("[0-9a-f]{32}") && sb.length() < MAX_TRACE) {
                    sb.append(id).append(",\r\n ");
                }
            }
        }
        return sb.append(installId).toString();
    }

    /** True if this installation already forwarded the message, or if it is a bounce of something it sent. */
    public static boolean isLoop(RawMessage m, String installId) {
        if (m.headers(TRACE_HEADER).stream().anyMatch(t -> t.contains(installId))) {
            return true;
        }
        boolean bounce = m.headers("Return-Path").contains("<>") || m.headers("Content-Type").stream().limit(1)
            .anyMatch(t -> t.toLowerCase(Locale.ROOT).startsWith("multipart/report"));
        return bounce && new String(m.data(), StandardCharsets.ISO_8859_1).contains(installId);
    }

    // ---- Helpers

    /** 128 random bits in hexadecimal; also the form of installation ids. */
    public static String randomToken() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format(Locale.ROOT, "%02x", x));
        }
        return sb.toString();
    }

    /** A header value that cannot start a new header line, whatever the original contained. */
    private static String encoded(String value, int used) {
        try {
            return MimeUtility.fold(used,
                MimeUtility.encodeText(value.replaceAll("\\p{Cntrl}+", " ").trim(), "UTF-8", null));
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** ISO-8859-1 so that raw header bytes from the original survive. */
    private static void ascii(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
        out.write(b, 0, b.length);
    }
}
