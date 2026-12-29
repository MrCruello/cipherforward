package org.cipherforward.core.mime;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import jakarta.mail.BodyPart;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.cipherforward.core.TestData;
import org.cipherforward.core.TestKeys;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.pgp.RecipientKey;
import org.junit.jupiter.api.Test;

class MimeTest {
    private static final String ID = "0123456789abcdef0123456789abcdef";
    private static final String ORIGINAL = "Return-Path: <alice@secret.example>\r\n"
        + "From: =?UTF-8?Q?J=C3=BCrgen?= <alice@secret.example>\r\n"
        + "To: watched@example.org\r\nSubject: =?UTF-8?B?R2VoZWltIOKCrA==?=\r\n"
        + "Date: Mon, 28 Dec 2026 10:00:00 +0000\r\nMIME-Version: 1.0\r\n"
        + "Content-Type: multipart/mixed;\r\n boundary=\"orig\"\r\n\r\n"
        + "--orig\r\nContent-Type: text/html; charset=iso-8859-1\r\nContent-Transfer-Encoding: 8bit\r\n\r\n"
        + "<p>\u00e4 Zebra</p>\r\n--orig\r\nContent-Type: application/pdf; name=x.pdf\r\n"
        + "Content-Transfer-Encoding: base64\r\n\r\nAAEC/w==\r\n--orig--\r\n";

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static MimeMessage parse(byte[] b) throws Exception {
        return new MimeMessage(null, new ByteArrayInputStream(b));
    }

    static byte[] read(BodyPart p) throws Exception {
        return p.getInputStream().readAllBytes();
    }

    private static byte[] forward(Settings s, String original) throws Exception {
        RecipientKey key = RecipientKey.parse(TestKeys.resource("rfc9980-A.1.2-public.asc"));
        return new PgpMimeBuilder(s, key, ID).forward(new RawMessage(bytes(original)));
    }

    private static MimeMessage decrypt(byte[] outer) throws Exception {
        MimeMultipart mp = (MimeMultipart) parse(outer).getContent();
        return parse(TestKeys.decrypt(TestKeys.secret(TestKeys.resource("rfc9980-A.1.1-private.asc")),
            read(mp.getBodyPart(1))));
    }

    @Test
    void outerMessageFollowsRfc3156AndLeaksNothing() throws Exception {
        for (MailFormat format : MailFormat.values()) {
            Settings s = TestData.settings();
            s.format = format;
            checkOuter(forward(s, ORIGINAL));
        }
    }

    @Test
    void plainFormatHasNothingBeyondTheRfcExample() throws Exception {
        for (MailFormat format : new MailFormat[] {MailFormat.A, MailFormat.C}) {
            Settings s = TestData.settings();
            s.format = format;
            String text = new String(forward(s, ORIGINAL), StandardCharsets.US_ASCII);
            String body = text.substring(text.indexOf("\r\n\r\n") + 4);
            assertTrue(body.matches("(?s)--(\\w+)\r\nContent-Type: application/pgp-encrypted\r\n\r\nVersion: 1\r\n"
                + "\r\n--\\1\r\nContent-Type: application/octet-stream\r\n\r\n-----BEGIN PGP MESSAGE-----\r\n.*"
                + "-----END PGP MESSAGE-----\r\n\r\n--\\1--\r\n"), body.substring(0, 300));
        }
    }

    @Test
    void setupTestsSayWhichFormatTheyAre() throws Exception {
        RecipientKey key = RecipientKey.parse(TestKeys.resource("rfc9980-A.1.2-public.asc"));
        for (MailFormat format : MailFormat.values()) {
            byte[] outer = new PgpMimeBuilder(TestData.settings(), key, ID).formatTest(format);
            assertEquals("Test " + format, parse(outer).getSubject());
            MimeMultipart inner = (MimeMultipart) decrypt(outer).getContent();
            assertEquals("You can read this, so format " + format + " works.",
                new String(read(inner.getBodyPart(1)), StandardCharsets.UTF_8).trim());
        }
    }

    private static void checkOuter(byte[] outer) throws Exception {
        MimeMessage m = parse(outer);
        ContentType ct = new ContentType(m.getContentType());
        assertTrue(ct.match("multipart/encrypted"));
        assertEquals("application/pgp-encrypted", ct.getParameter("protocol"));
        MimeMultipart mp = (MimeMultipart) m.getContent();
        assertEquals(2, mp.getCount());
        assertTrue(mp.getBodyPart(0).isMimeType("application/pgp-encrypted"));
        assertEquals("Version: 1", new String(read(mp.getBodyPart(0)), StandardCharsets.US_ASCII).trim());
        assertTrue(mp.getBodyPart(1).isMimeType("application/octet-stream"));
        assertEquals("auto-forwarded", m.getHeader("Auto-Submitted", null));
        assertEquals("Encrypted message", m.getSubject());
        String text = new String(outer, StandardCharsets.ISO_8859_1);
        assertTrue(text.matches("(?s)\\A.*?\r\nMIME-Version: 1\\.0\r\n.*"), "MIME version");
        assertTrue(text.chars().allMatch(c -> c < 127), "7-bit only");
        // The only OpenPGP data is the whole second part.
        String block = new String(read(mp.getBodyPart(1)), StandardCharsets.US_ASCII).trim();
        assertTrue(block.startsWith("-----BEGIN PGP MESSAGE-----\r\n") && block.endsWith("-----END PGP MESSAGE-----"));
        assertEquals(text.indexOf("BEGIN PGP"), text.lastIndexOf("BEGIN PGP"));
        for (int i = 0; i < 2; i++) {
            assertNull(mp.getBodyPart(i).getHeader("Content-Transfer-Encoding"));
        }
        for (String secret : new String[] {"alice", "secret.example", "Geheim", "R2VoZWlt", "Zebra", "x.pdf"}) {
            assertFalse(text.contains(secret), secret);
        }
        for (String line : text.split("\n", -1)) {
            assertTrue(line.isEmpty() || line.endsWith("\r"), "line ending");
            assertTrue(line.length() <= 999, "line length");
        }
    }

    @Test
    void inlineModeKeepsOriginalContent() throws Exception {
        MimeMessage inner = decrypt(forward(TestData.settings(), ORIGINAL));
        assertEquals("Geheim \u20ac", inner.getSubject());
        MimeMultipart mp = (MimeMultipart) inner.getContent();
        assertEquals(2, mp.getCount());
        String info = new String(read(mp.getBodyPart(0)), StandardCharsets.UTF_8);
        assertTrue(info.contains("From: J\u00fcrgen <alice@secret.example>"), info);
        assertTrue(info.contains("Subject: Geheim \u20ac"), info);
        MimeMultipart orig = (MimeMultipart) mp.getBodyPart(1).getContent();
        assertEquals("<p>\u00e4 Zebra</p>", new String(read(orig.getBodyPart(0)), StandardCharsets.ISO_8859_1));
        assertArrayEquals(new byte[] {0, 1, 2, (byte) 0xff}, read(orig.getBodyPart(1)));
    }

    @Test
    void attachModeKeepsEveryByte() throws Exception {
        Settings s = TestData.settings();
        s.attachOriginal = true;
        MimeMultipart mp = (MimeMultipart) decrypt(forward(s, ORIGINAL)).getContent();
        assertTrue(mp.getBodyPart(1).isMimeType("message/rfc822"));
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ((jakarta.mail.internet.MimeBodyPart) mp.getBodyPart(1)).getRawInputStream().transferTo(raw);
        assertArrayEquals(bytes(ORIGINAL), raw.toByteArray());
    }

    @Test
    void copesWithMalformedMessages() throws Exception {
        for (String odd : new String[] {"", "\r\n", "no headers at all", "Subject: x", "Subject: x\r\n\r\n",
            "Subject: =?bogus?Q?x?=\r\n\r\nbody", ": empty name\r\n\r\nbody", "Subject: a\nContent-Type: text/plain\n\nunix",
            "Content-Type: multipart/mixed\r\n\r\nno boundary", "\tleading fold\r\nSubject: y\r\n\r\nz"}) {
            byte[] outer = forward(TestData.settings(), odd);
            assertTrue(parse(outer).isMimeType("multipart/encrypted"));
            assertNotNull(decrypt(outer).getContent());
        }
    }

    @Test
    void hostileSubjectCannotInjectHeaders() throws Exception {
        String evil = "Subject: =?UTF-8?Q?hi=0D=0ABcc:_evil@example.org?=\r\n\r\nbody";
        MimeMessage inner = decrypt(forward(TestData.settings(), evil));
        assertNull(inner.getHeader("Bcc"));
        assertEquals("hi Bcc: evil@example.org", inner.getSubject());
    }

    @Test
    void theRealSubjectIsVisibleOnlyOnRequest() throws Exception {
        Settings s = TestData.settings();
        s.keepSubject = true;
        assertEquals("Geheim \u20ac", parse(forward(s, ORIGINAL)).getSubject());
        String text = new String(forward(s, ORIGINAL), StandardCharsets.US_ASCII);
        for (String secret : new String[] {"alice", "secret.example", "Zebra", "x.pdf"}) {
            assertFalse(text.contains(secret), secret);
        }
        assertEquals("(no subject)", parse(forward(s, "From: a@b.c\r\n\r\nx")).getSubject());
        assertEquals("(no subject)", parse(forward(s, "Subject:  \r\n\r\nx")).getSubject());

        MimeMessage hostile = parse(forward(s, "Subject: =?UTF-8?Q?hi=0D=0ABcc:_evil@example.org?=\r\n\r\nbody"));
        assertNull(hostile.getHeader("Bcc"));
        assertEquals("hi Bcc: evil@example.org", hostile.getSubject());

        for (String c : new String[] {"x", "\ud83d\ude00", "\u00e4 "}) {
            byte[] outer = forward(s, "Subject: "
                + new String(c.repeat(3000).getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1) + "\r\n\r\nx");
            String subject = parse(outer).getSubject();
            assertTrue(subject.length() <= 403 && subject.startsWith(c) && subject.endsWith("..."), subject);
            assertFalse(subject.contains("\ufffd"));
            for (String line : new String(outer, StandardCharsets.US_ASCII).split("\r\n")) {
                assertTrue(line.length() <= 998);
            }
            assertTrue(decrypt(outer).getSubject().length() > 2500, "the complete one is inside");
        }
        RecipientKey key = RecipientKey.parse(TestKeys.resource("rfc9980-A.1.2-public.asc"));
        assertEquals("Encrypted message", parse(new PgpMimeBuilder(s, key, ID).testMessage()).getSubject());
    }

    private static final String OWN = TestData.settings().fromAddress;

    /** Returns what a mail program shows as sender, and where a reply goes. */
    private static String shown(String headers) throws Exception {
        Settings s = TestData.settings();
        s.showSender = true;
        byte[] outer = forward(s, new String(headers.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1)
            + "\r\nSubject: x\r\n\r\nbody");
        for (String line : new String(outer, StandardCharsets.US_ASCII).split("\r\n")) {
            assertTrue(line.length() <= 998, line);
        }
        MimeMessage m = parse(outer);
        assertNull(m.getHeader("Bcc"));
        assertEquals("Encrypted message", m.getSubject());
        assertEquals(1, m.getFrom().length);
        assertEquals(1, m.getHeader("From").length);
        assertEquals(1, m.getReplyTo().length);
        InternetAddress from = (InternetAddress) m.getFrom()[0];
        assertEquals(OWN, from.getAddress(), "servers insist on the own address");
        return from.getPersonal() + " > " + ((InternetAddress) m.getReplyTo()[0]).getAddress();
    }

    @Test
    void theSenderIsVisibleOnlyOnRequest() throws Exception {
        MimeMessage hidden = parse(forward(TestData.settings(), ORIGINAL));
        assertEquals("<" + OWN + ">", hidden.getHeader("From", null));
        assertNull(hidden.getHeader("Reply-To"));

        assertEquals("Anna Smith (anna@example.com) > anna@example.com", shown("From: Anna Smith <anna@example.com>"));
        assertEquals("anna@example.com > anna@example.com", shown("From: anna@example.com"));
        assertEquals("anna@example.com > anna@example.com", shown("From: \"anna@example.com\" <anna@example.com>"));
        assertEquals("J\u00fcrgen \u20ac (j@example.com) > j@example.com", shown("From: J\u00fcrgen \u20ac <j@example.com>"));
        assertEquals("J\u00fcrgen (j@example.com) > j@example.com",
            shown("From: =?ISO-8859-1?Q?J=FCrgen?=\r\n <j@example.com>"));
        assertEquals("Smith, \"A\" \\ B (a@example.com) > a@example.com",
            shown("From: \"Smith, \\\"A\\\" \\\\ B\" <a@example.com>"));
        assertEquals("A (a@example.com) > a@example.com", shown("From: A <a@example.com>, B <b@example.com>"));
        assertEquals("A (a@example.com) > list@example.com", shown("Reply-To: List <list@example.com>\r\nFrom: A <a@example.com>"));
        assertEquals("A (a@example.com) > a@example.com", shown("Reply-To: broken\r\nFrom: A <a@example.com>"));

        Settings s = TestData.settings();
        s.showSender = true;
        String text = new String(forward(s, ORIGINAL), StandardCharsets.US_ASCII);
        for (String secret : new String[] {"Geheim", "R2VoZWlt", "Zebra", "x.pdf"}) {
            assertFalse(text.contains(secret), secret);
        }
        RecipientKey key = RecipientKey.parse(TestKeys.resource("rfc9980-A.1.2-public.asc"));
        assertNull(parse(new PgpMimeBuilder(s, key, ID).testMessage()).getHeader("Reply-To"));
    }

    @Test
    void unusableOrHostileSendersDoNoHarm() throws Exception {
        for (String none : new String[] {"X-Other: 1", "From: ", "From: nobody", "From: <>", "From: a b <c d@e>",
            "From: undisclosed-recipients:;", "From: \"open <a@b.example", "From: \u00fc@example.com",
            "From: " + "a".repeat(300) + "@example.com"}) {
            assertEquals("null > " + OWN, shown(none), none);
        }
        assertEquals("x Bcc: evil@example.org (a@example.com) > a@example.com",
            shown("From: =?UTF-8?Q?x=0D=0ABcc:_evil@example.org?= <a@example.com>"));
        assertEquals("anna@example.com > anna@example.com",
            shown("From: =?UTF-8?Q?anna@example.com?= <anna@example.com>"));
        assertEquals("a@example.com > a@example.com", shown("From: =?bogus:?Q?x?= <a@example.com>"));
        assertEquals("bank (a@example.com) > a@example.com", shown("From: \u202ebank\u200b <a@example.com>"));
        assertEquals("= ?UTF-8?Q?bank?= (a@example.com) > a@example.com",
            shown("From: =?UTF-8?Q?=3D=3FUTF-8=3FQ=3Fbank=3F=3D?= <a@example.com>"));
        for (String c : new String[] {"x", "x y ", "\ud83d\ude00", "\u00e4"}) {
            String name = shown("From: \"" + c.repeat(500) + "\" <a@example.com>");
            assertTrue(name.startsWith(c) && name.endsWith("... (a@example.com) > a@example.com"), name);
            assertTrue(name.length() < 260 && !name.contains("\ufffd"), name);
        }
    }

    @Test
    void detectsLoopsAndBounces() throws Exception {
        String other = "fedcba9876543210fedcba9876543210";
        RawMessage own = new RawMessage(forward(TestData.settings(), ORIGINAL));
        assertTrue(PgpMimeBuilder.isLoop(own, ID));
        assertFalse(PgpMimeBuilder.isLoop(own, other));
        assertFalse(PgpMimeBuilder.isLoop(new RawMessage(bytes(ORIGINAL)), ID));

        // A loop through a second installation still carries the first one's id.
        RawMessage relayed = new RawMessage(new PgpMimeBuilder(TestData.settings(),
            RecipientKey.parse(TestKeys.resource("rfc9980-A.1.2-public.asc")), other).forward(own));
        assertTrue(PgpMimeBuilder.isLoop(relayed, ID));
        assertTrue(PgpMimeBuilder.isLoop(relayed, other));

        String bounce = "Return-Path: <>\r\nContent-Type: multipart/report; boundary=b\r\n\r\n--b\r\n\r\nfailed\r\n"
            + "--b\r\nContent-Type: message/rfc822\r\n\r\n" + PgpMimeBuilder.TRACE_HEADER + ": " + ID + "\r\n\r\n--b--";
        assertTrue(PgpMimeBuilder.isLoop(new RawMessage(bytes(bounce)), ID));
        assertFalse(PgpMimeBuilder.isLoop(new RawMessage(bytes(bounce)), other));
    }
}
