package org.cipherforward.core.mime;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import jakarta.mail.internet.MailDateFormat;
import jakarta.mail.internet.MimeUtility;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.pgp.PgpEncryptor;
import org.cipherforward.core.pgp.RecipientKey;

/**
 * Builds RFC 3156 multipart/encrypted messages. Everything about the original message, including its sender
 * and subject, is placed inside the encryption.
 */
public final class PgpMimeBuilder {
    /** Lists every CipherForward installation a message has passed through, to break forwarding loops. */
    public static final String TRACE_HEADER = "X-CipherForward-Trace";

    private static final SecureRandom RANDOM = new SecureRandom();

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
        ByteArrayOutputStream inner = new ByteArrayOutputStream(original.data().length + 2048);
        String boundary = randomToken();
        raw(inner, "Content-Type: multipart/mixed; boundary=\"" + boundary + "\"; protected-headers=\"v1\"\r\n");
        String subject = original.decodedHeader("Subject");
        // "Protected headers": supporting mail apps show this in place of the generic outer subject.
        raw(inner, "Subject: " + encodeHeader(subject.isEmpty() ? "(no subject)" : subject, 9) + "\r\n\r\n");

        raw(inner, "--" + boundary + "\r\n");
        textPart(inner, summary(original));
        raw(inner, "\r\n--" + boundary + "\r\n");
        if (settings.attachOriginal) {
            raw(inner, "Content-Type: message/rfc822\r\n"
                + "Content-Disposition: attachment; filename=\"original.eml\"\r\n\r\n");
            inner.write(original.data(), 0, original.data().length);
        } else {
            raw(inner, original.rawContentHeaders());
            raw(inner, "\r\n");
            inner.write(original.data(), original.bodyStart(), original.data().length - original.bodyStart());
        }
        raw(inner, "\r\n--" + boundary + "--\r\n");

        StringBuilder trace = new StringBuilder();
        for (String t : original.headers(TRACE_HEADER)) {
            for (String id : t.split("[\\s,]+")) {
                // Copy only well-formed ids: this value comes from an untrusted message.
                if (id.matches("[0-9a-f]{32}") && trace.length() < 500) {
                    trace.append(id).append(",\r\n ");
                }
            }
        }
        return wrap(inner.toByteArray(), trace + installId);
    }

    /** An encrypted message to confirm that the whole chain works. */
    public byte[] testMessage() throws ForwardException {
        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        textPart(inner, "This is a test message from CipherForward.\r\n\r\n"
            + "If you can read it, sending and encryption both work.\r\n");
        return wrap(inner.toByteArray(), installId);
    }

    private byte[] wrap(byte[] inner, String trace) throws ForwardException {
        byte[] encrypted = PgpEncryptor.encrypt(key, inner, settings.requirePostQuantum);
        String boundary = randomToken();
        String from = settings.fromAddress;
        ByteArrayOutputStream out = new ByteArrayOutputStream(encrypted.length + 2048);
        raw(out, "From: <" + from + ">\r\n"
            + "To: <" + settings.destination + ">\r\n"
            + "Subject: " + encodeHeader(settings.outerSubject, 9) + "\r\n"
            + "Date: " + new MailDateFormat().format(new Date()) + "\r\n"
            + "Message-ID: <" + randomToken() + "@" + from.substring(from.indexOf('@') + 1) + ">\r\n"
            + "Auto-Submitted: auto-forwarded\r\n"
            + TRACE_HEADER + ": " + trace + "\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/encrypted; protocol=\"application/pgp-encrypted\";\r\n"
            + " boundary=\"" + boundary + "\"\r\n\r\n"
            + "This is an OpenPGP/MIME encrypted message (RFC 9580 and RFC 3156)\r\n"
            + "--" + boundary + "\r\n"
            + "Content-Type: application/pgp-encrypted\r\n"
            + "Content-Description: PGP/MIME version identification\r\n\r\n"
            + "Version: 1\r\n\r\n"
            + "--" + boundary + "\r\n"
            + "Content-Type: application/octet-stream; name=\"encrypted.asc\"\r\n"
            + "Content-Description: OpenPGP encrypted message\r\n"
            + "Content-Disposition: inline; filename=\"encrypted.asc\"\r\n\r\n");
        writeWithCrlf(out, encrypted);
        raw(out, "\r\n--" + boundary + "--\r\n");
        return out.toByteArray();
    }

    private static String summary(RawMessage m) {
        StringBuilder sb = new StringBuilder("---------- Forwarded message ----------\r\n");
        for (String h : new String[] {"From", "Date", "Subject", "To", "Cc", "Reply-To"}) {
            String v = m.decodedHeader(h);
            if (!v.isEmpty()) {
                sb.append(h).append(": ").append(v).append("\r\n");
            }
        }
        return sb.append("\r\n").toString();
    }

    private static void textPart(ByteArrayOutputStream out, String text) {
        raw(out, "Content-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n");
        raw(out, Base64.getMimeEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)) + "\r\n");
    }

    private static String encodeHeader(String value, int used) {
        String clean = value.replaceAll("\\p{Cntrl}+", " ").trim();
        try {
            return MimeUtility.fold(used, MimeUtility.encodeText(clean, "UTF-8", null));
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Armor uses the platform's line separator; mail requires CRLF. */
    private static void writeWithCrlf(ByteArrayOutputStream out, byte[] data) {
        for (byte b : data) {
            if (b == '\n') {
                out.write('\r');
                out.write('\n');
            } else if (b != '\r') {
                out.write(b);
            }
        }
    }

    private static void raw(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
        out.write(b, 0, b.length);
    }

    /** 128 random bits as hex; also the format of installation ids. */
    public static String randomToken() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format(Locale.ROOT, "%02x", x));
        }
        return sb.toString();
    }

    /** True if this installation already forwarded the message, or it is a bounce of something we sent. */
    public static boolean isLoop(RawMessage m, String installId) {
        for (String t : m.headers(TRACE_HEADER)) {
            if (t.contains(installId)) {
                return true;
            }
        }
        List<String> type = m.headers("Content-Type");
        List<String> returnPath = m.headers("Return-Path");
        boolean bounce = (!type.isEmpty() && type.get(0).toLowerCase(Locale.ROOT).startsWith("multipart/report"))
            || returnPath.contains("<>");
        return bounce && new String(m.data(), StandardCharsets.ISO_8859_1).contains(installId);
    }
}
