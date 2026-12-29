package org.cipherforward.core.engine;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import com.icegreen.greenmail.store.MailFolder;
import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.Flags;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.ForwardException.Kind;
import org.cipherforward.core.TestData;
import org.cipherforward.core.TestKeys;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.mail.Credentials;
import org.cipherforward.core.pgp.RecipientKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real IMAP and SMTP over TLS against a local server. */
@Timeout(60)
class EndToEndTest {
    @TempDir static File tls;
    @TempDir File dir;
    static final List<String> LOG = new CopyOnWriteArrayList<>();
    static final EngineListener LISTENER = new EngineListener() {
        @Override public void onState(State s, String d) { }
        @Override public void onEvent(Level l, String t) { LOG.add(t); }
    };

    GreenMail server;
    GreenMailUser watched;
    Settings settings;
    RecipientKey key;

    @BeforeAll
    static void certificate() throws Exception {
        String tool = System.getProperty("java.home") + "/bin/keytool";
        String ks = new File(tls, "ks.p12").getPath();
        run(tool, "-genkeypair", "-alias", "k", "-keyalg", "RSA", "-dname", "CN=localhost", "-ext",
            "san=dns:localhost", "-keystore", ks, "-storetype", "PKCS12", "-storepass", "changeit");
        run(tool, "-exportcert", "-rfc", "-alias", "k", "-keystore", ks, "-storepass", "changeit", "-file",
            new File(tls, "ca.pem").getPath());
        System.setProperty("greenmail.tls.keystore.file", ks);
        System.setProperty("greenmail.tls.keystore.password", "changeit");
    }

    static void run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), out);
    }

    @BeforeEach
    void start() throws Exception {
        server = new GreenMail(new ServerSetup[] {
            new ServerSetup(0, "localhost", ServerSetup.PROTOCOL_IMAPS),
            new ServerSetup(0, "localhost", ServerSetup.PROTOCOL_SMTPS)});
        server.start();
        watched = server.setUser("watched@example.org", "watched@example.org", "pw");
        server.setUser("safe@example.net", "safe@example.net", "pw2");
        settings = TestData.settings();
        settings.imapPort = server.getImaps().getPort();
        settings.smtpPort = server.getSmtps().getPort();
        settings.caFile = new File(tls, "ca.pem").getPath();
        key = RecipientKey.parse(TestKeys.resource("rfc9980-A.4.2-public.asc"));
        LOG.clear();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    ForwardingEngine engine(String password) throws Exception {
        return new ForwardingEngine(settings, new Credentials(password, ""), key,
            new StateStore(new File(dir, "state")), LISTENER);
    }

    void deliver(String raw) throws Exception {
        watched.deliver(new MimeMessage(null, new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8))));
    }

    MailFolder folder(String user) throws Exception {
        return server.getManagers().getImapHostManager().getInbox(server.getUserManager().getUser(user));
    }

    static void await(BooleanSupplier c) throws Exception {
        for (long end = System.currentTimeMillis() + 20_000; !c.getAsBoolean(); Thread.sleep(20)) {
            assertTrue(System.currentTimeMillis() < end, "timed out; log: " + LOG);
        }
    }

    @Test
    void severalMailboxesAtOnceAndOneWithAWrongPassword() throws Exception {
        int n = 4;
        List<ForwardingEngine> engines = new java.util.ArrayList<>();
        List<Thread> threads = new java.util.ArrayList<>();
        List<GreenMailUser> users = new java.util.ArrayList<>();
        StateStore first = null;
        for (int i = 0; i < n; i++) {
            String address = "box" + i + "@p" + i + ".example";
            users.add(server.setUser(address, address, "pw" + i));
            Settings s = Settings.fromProperties(settings.toProperties());
            s.imapUser = s.fromAddress = address;
            StateStore state = new StateStore(new File(dir, "state" + i), first == null ? null : first.installId());
            first = first == null ? state : first;
            engines.add(new ForwardingEngine(s, new Credentials(i == 1 ? "wrong" : "pw" + i, ""), key, state,
                LISTENER));
            threads.add(new Thread(engines.get(i)::run));
        }
        threads.forEach(Thread::start);
        await(() -> LOG.stream().filter(l -> l.startsWith("Started watching")).count() == n - 1);
        await(() -> LOG.stream().anyMatch(l -> l.contains("rejected")));
        for (int k = 0; k < 3; k++) {
            for (GreenMailUser u : users) {
                u.deliver(new MimeMessage(null, new ByteArrayInputStream(
                    ("From: x@y.example\r\nSubject: s" + k + "\r\n\r\nhi\r\n").getBytes(StandardCharsets.UTF_8))));
            }
        }
        await(() -> LOG.stream().filter(l -> l.contains("encrypted and forwarded")).count() == 3 * (n - 1));
        engines.forEach(ForwardingEngine::stop);
        for (Thread t : threads) {
            t.join(10_000);
            assertFalse(t.isAlive());
        }
        assertEquals(3 * (n - 1), folder("safe@example.net").getMessageCount());
    }

    MimeMessage decrypted(int index) throws Exception {
        MimeMessage outer = folder("safe@example.net").getMessages().get(index).getMimeMessage();
        MimeMultipart mp = (MimeMultipart) outer.getContent();
        byte[] inner = TestKeys.decrypt(TestKeys.secret(TestKeys.resource("rfc9980-A.4.1-private.asc")),
            mp.getBodyPart(1).getInputStream().readAllBytes());
        return new MimeMessage(null, new ByteArrayInputStream(inner));
    }

    @Test
    void forwardsNewMailEncryptedAndLeavesOriginalUntouched() throws Exception {
        deliver("Subject: old\r\n\r\nold mail");
        assertEquals(0, engine("pw").syncOnce());
        deliver("From: bob@example.com\r\nSubject: Caf\u00e9\r\nContent-Type: text/plain; charset=utf-8\r\n"
            + "Content-Transfer-Encoding: 8bit\r\n\r\n.leading dot\r\nna\u00efve \u20ac\r\n");
        assertEquals(1, engine("pw").syncOnce());
        assertEquals(0, engine("pw").syncOnce());

        assertEquals(1, folder("safe@example.net").getMessageCount());
        MimeMessage inner = decrypted(0);
        assertEquals("Caf\u00e9", inner.getSubject());
        MimeBodyPart body = (MimeBodyPart) ((MimeMultipart) inner.getContent()).getBodyPart(1);
        assertEquals(".leading dot\r\nna\u00efve \u20ac",
            new String(body.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim());
        folder("watched@example.org").getMessages()
            .forEach(m -> assertFalse(m.getFlags().contains(Flags.Flag.SEEN)));
        assertFalse(LOG.toString().contains("Caf"), "the log must not contain subjects");
    }

    @Test
    void watcherReactsToPushAndSurvivesServerRestart() throws Exception {
        ForwardingEngine e = engine("pw");
        Thread t = new Thread(e::run);
        t.start();
        await(() -> LOG.toString().contains("Started watching"));
        deliver("Subject: one\r\n\r\n1");
        await(() -> LOG.toString().contains("#1 was encrypted"));

        // Drops every connection. GreenMail also forgets all mail, so the mailbox gets a new UIDVALIDITY.
        server.reset();
        watched = server.setUser("watched@example.org", "watched@example.org", "pw");
        server.setUser("safe@example.net", "safe@example.net", "pw2");
        settings.imapPort = server.getImaps().getPort();
        settings.smtpPort = server.getSmtps().getPort();
        deliver("Subject: two\r\n\r\n2");
        await(() -> {
            e.checkNow();
            try {
                return folder("safe@example.net").getMessageCount() == 1;
            } catch (Exception x) {
                throw new IllegalStateException(x);
            }
        });
        assertEquals("two", decrypted(0).getSubject());
        e.stop();
        t.join(10_000);
        assertFalse(t.isAlive());
    }

    /** Mail arriving in the instant before IDLE starts must not wait for the next refresh. */
    @Test
    void noticesMailThatArrivesJustBeforeWaiting() throws Exception {
        java.util.concurrent.atomic.AtomicInteger delivered = new java.util.concurrent.atomic.AtomicInteger();
        EngineListener racing = new EngineListener() {
            @Override public void onState(State s, String d) {
                if (s == State.WATCHING && delivered.get() < 5) {
                    try {
                        deliver("Subject: r" + delivered.incrementAndGet() + "\r\n\r\nx");
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
            @Override public void onEvent(Level l, String t) { LOG.add(t); }
        };
        ForwardingEngine e = new ForwardingEngine(settings, new Credentials("pw", ""), key,
            new StateStore(new File(dir, "state")), racing);
        Thread t = new Thread(e::run);
        t.start();
        await(() -> LOG.toString().contains("#5 was encrypted"));
        e.stop();
        t.join(10_000);
        assertFalse(t.isAlive());
    }

    @Test
    void marksReadOrMoves() throws Exception {
        settings.afterForward = Settings.AfterForward.MARK_READ;
        engine("pw").syncOnce();
        deliver("Subject: a\r\n\r\na");
        assertEquals(1, engine("pw").syncOnce());
        assertTrue(folder("watched@example.org").getMessages().get(0).getFlags().contains(Flags.Flag.SEEN));
        settings.afterForward = Settings.AfterForward.MOVE;
        settings.moveFolder = "Forwarded";
        deliver("Subject: b\r\n\r\nb");
        assertEquals(1, engine("pw").syncOnce());
        assertEquals(1, server.getManagers().getImapHostManager().getFolder(watched, "Forwarded").getMessageCount());
    }

    @Test
    void showsTheSenderButSendsFromTheOwnAddress() throws Exception {
        settings.showSender = true;
        engine("pw").syncOnce();
        deliver("From: Anna Smith <anna@example.com>\r\nSubject: s\r\n\r\nx");
        assertEquals(1, engine("pw").syncOnce());
        MimeMessage m = folder("safe@example.net").getMessages().get(0).getMimeMessage();
        assertEquals("\"Anna Smith (anna@example.com)\" <" + settings.fromAddress + ">", m.getHeader("From", null));
        assertEquals("<anna@example.com>", m.getHeader("Reply-To", null));
        assertEquals("<" + settings.fromAddress + ">", m.getHeader("Return-Path", null), "bounces come to the user");
    }

    private MailFolder create(String name) throws Exception {
        return server.getManagers().getImapHostManager().createMailbox(watched, name);
    }

    /** Leaves a message marked as deleted by the user, one to keep, and one that was just forwarded. */
    private void forwardNextToOthers(Settings.AfterForward action) throws Exception {
        settings.afterForward = action;
        deliver("Subject: marked\r\n\r\nx");
        deliver("Subject: keep\r\n\r\nx");
        folder("watched@example.org").getMessages().get(0).setFlag(Flags.Flag.DELETED, true);
        engine("pw").syncOnce();
        deliver("Subject: new\r\n\r\nx");
        assertEquals(1, engine("pw").syncOnce());
        assertEquals(1, folder("safe@example.net").getMessageCount());
    }

    private static List<String> subjects(MailFolder f) throws Exception {
        List<String> all = new java.util.ArrayList<>();
        for (var m : f.getMessages()) {
            all.add(m.getMimeMessage().getSubject());
        }
        return all;
    }

    private ImapFilter filter(java.util.function.UnaryOperator<String> change) throws Exception {
        ImapFilter f = new ImapFilter(new File(tls, "ks.p12"), server.getImaps().getPort(), change);
        settings.imapPort = f.port();
        return f;
    }

    private static String without(String line, String... words) {
        if (line.contains("CAPABILITY")) {
            for (String w : words) {
                line = line.replace(" " + w, "");
            }
        }
        return line;
    }

    private static String gmail(String line) {
        if (line.contains("CAPABILITY IMAP4rev1")) {
            return line.replace("IMAP4rev1", "IMAP4rev1 X-GM-EXT-1");
        }
        return line.startsWith("* LIST") && line.contains("Corbeille") ? line.replaceFirst("\\(", "(\\\\Trash ") : line;
    }

    @Test
    void movesJustTheForwardedMessageToTheTrash() throws Exception {
        MailFolder trash = create("Trash");
        forwardNextToOthers(Settings.AfterForward.TRASH);
        assertEquals(List.of("marked", "keep"), subjects(folder("watched@example.org")));
        assertEquals(List.of("new"), subjects(trash));
        assertTrue(LOG.toString().contains("moved to the trash"), LOG.toString());
    }

    @Test
    void deletesJustTheForwardedMessage() throws Exception {
        MailFolder trash = create("Trash");
        forwardNextToOthers(Settings.AfterForward.DELETE);
        assertEquals(List.of("marked", "keep"), subjects(folder("watched@example.org")));
        assertEquals(List.of(), subjects(trash));
        assertTrue(LOG.toString().contains("deleted permanently"), LOG.toString());
    }

    @Test
    void movesToTheTrashWithoutTheMoveCommand() throws Exception {
        MailFolder trash = create("Trash");
        try (ImapFilter f = filter(l -> without(l, "MOVE"))) {
            forwardNextToOthers(Settings.AfterForward.TRASH);
            assertTrue(f.commands.stream().noneMatch(c -> c.contains("MOVE")), f.commands.toString());
        }
        assertEquals(List.of("marked", "keep"), subjects(folder("watched@example.org")));
        assertEquals(List.of("new"), subjects(trash));
    }

    @Test
    void leavesTheOriginalIfItCannotBeErasedSafely() throws Exception {
        MailFolder trash = create("Trash");
        try (ImapFilter f = filter(l -> without(l, "MOVE", "UIDPLUS"))) {
            for (Settings.AfterForward a : List.of(Settings.AfterForward.TRASH, Settings.AfterForward.DELETE)) {
                settings.afterForward = a;
                engine("pw").syncOnce();
                deliver("Subject: new\r\n\r\nx");
                assertEquals(1, engine("pw").syncOnce());
                assertEquals(0, engine("pw").syncOnce());
            }
            assertTrue(f.commands.stream().noneMatch(c -> c.matches(".*(EXPUNGE|COPY|STORE).*")),
                f.commands.toString());
        }
        assertEquals(2, folder("watched@example.org").getMessageCount());
        assertEquals(0, trash.getMessageCount());
        assertEquals(2, LOG.stream().filter(l -> l.contains("cannot remove a single message")).count(), LOG.toString());
    }

    @Test
    void leavesTheOriginalIfThereIsNoTrash() throws Exception {
        create("Projects");
        forwardNextToOthers(Settings.AfterForward.TRASH);
        assertEquals(List.of("marked", "keep", "new"), subjects(folder("watched@example.org")));
        assertTrue(LOG.toString().contains("no trash folder was found"), LOG.toString());
    }

    @Test
    void onGmailDeletesFromTheTrashThatTheServerNames() throws Exception {
        MailFolder own = create("Trash"); // one that the user made
        MailFolder trash = create("Corbeille");
        trash.store(new MimeMessage(null, new ByteArrayInputStream("Subject: old\r\n\r\nx".getBytes())));
        try (ImapFilter f = filter(EndToEndTest::gmail)) {
            forwardNextToOthers(Settings.AfterForward.DELETE);
            assertTrue(f.commands.stream().anyMatch(c -> c.contains("MOVE") && c.contains("Corbeille")),
                f.commands.toString());
            assertTrue(f.commands.stream().anyMatch(c -> c.contains("UID EXPUNGE")), f.commands.toString());
        }
        assertEquals(List.of("marked", "keep"), subjects(folder("watched@example.org")));
        assertEquals(List.of("old"), subjects(trash));
        assertEquals(0, own.getMessageCount());
        assertTrue(LOG.toString().contains("deleted permanently"), LOG.toString());
    }

    @Test
    void onGmailNothingIsDeletedUnlessTheMessageIsKnownForCertain() throws Exception {
        MailFolder trash = create("Corbeille");
        trash.store(new MimeMessage(null, new ByteArrayInputStream("Subject: old\r\n\r\nx".getBytes())));
        for (String wrong : new String[] {"[X", "[COPYUID 1 999 1]", "[COPYUID 1 1:3 1:3]"}) {
            LOG.clear();
            int before = trash.getMessageCount();
            try (ImapFilter f = filter(l -> gmail(l).replaceAll("\\[COPYUID [^\\]]*\\]", java.util.regex.Matcher
                .quoteReplacement(wrong)))) {
                settings.afterForward = Settings.AfterForward.DELETE;
                engine("pw").syncOnce();
                deliver("Subject: new\r\n\r\nx");
                assertEquals(1, engine("pw").syncOnce());
                assertTrue(f.commands.stream().noneMatch(c -> c.contains("EXPUNGE")), f.commands.toString());
            }
            assertEquals(before + 1, trash.getMessageCount());
            assertTrue(LOG.toString().contains("moved to the trash, but could not be deleted"), LOG.toString());
        }
        assertEquals("old", subjects(trash).get(0));
    }

    @Test
    void reportsWrongPasswordAndUntrustedCertificate() throws Exception {
        engine("pw").testConnections();
        engine("pw").sendTestMessage();
        assertEquals(1, folder("safe@example.net").getMessageCount());
        assertEquals(Kind.AUTH, assertThrows(ForwardException.class, () -> engine("bad").testConnections()).kind());
        settings.caFile = "";
        ForwardException e = assertThrows(ForwardException.class, () -> engine("pw").testConnections());
        assertTrue(e.getMessage().contains("secure"), e.getMessage());
        // Right CA, wrong host name.
        settings.caFile = new File(tls, "ca.pem").getPath();
        settings.imapHost = "127.0.0.1";
        assertThrows(ForwardException.class, () -> engine("pw").testConnections());
    }

    @Test
    void refusesServersWithoutStartTls() throws Exception {
        GreenMail plain = new GreenMail(new ServerSetup(0, "localhost", ServerSetup.PROTOCOL_IMAP));
        plain.start();
        try {
            plain.setUser("watched@example.org", "watched@example.org", "pw");
            settings.imapPort = plain.getImap().getPort();
            settings.imapSecurity = Settings.Security.STARTTLS;
            assertThrows(ForwardException.class, () -> engine("pw").testConnections());
        } finally {
            plain.stop();
        }
    }
}
