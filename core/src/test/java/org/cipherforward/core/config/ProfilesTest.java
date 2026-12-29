package org.cipherforward.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Collectors;

import org.cipherforward.core.TestData;
import org.cipherforward.core.TestKeys;
import org.cipherforward.core.engine.EngineListener.Level;
import org.cipherforward.core.mime.MailFormat;
import org.cipherforward.core.pgp.RecipientKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProfilesTest {
    @TempDir File root;

    /** As the apps store them, but unprotected. */
    private static SecretStore plain(File dir) {
        return new SecretStore() {
            @Override public String load(String name) throws IOException {
                File f = new File(dir, "secret-" + name);
                return f.exists() ? Files.readString(f.toPath()) : "";
            }

            @Override public void save(String name, String secret) throws IOException {
                Files.writeString(new File(dir, "secret-" + name).toPath(), secret);
            }
        };
    }

    private Profiles profiles() throws IOException {
        return new Profiles(root, ProfilesTest::plain);
    }

    private static Settings settings(String address) {
        Settings s = TestData.settings();
        s.imapUser = s.fromAddress = address;
        return s;
    }

    private static Profile fill(Profile p, String address, String key) throws Exception {
        p.saveCredentials("pw of " + address, "");
        p.saveKey(RecipientKey.parse(TestKeys.resource(key)));
        p.saveSettings(settings(address));
        return p;
    }

    private static Profile fill(Profile p, String address) throws Exception {
        return fill(p, address, "rfc9980-A.4.2-public.asc");
    }

    private static List<String> names(Profiles all) {
        return all.list().stream().map(Profile::name).collect(Collectors.toList());
    }

    @Test
    void theFolderOfVersion20IsTheFirstMailbox() throws Exception {
        Profile old = fill(new Profile("1", root, plain(root), null), "a@one.example");
        old.setEnabled(true);
        Profiles all = profiles();
        assertEquals(List.of("a@one.example"), names(all));
        Profile p = all.list().get(0);
        assertTrue(p.configured() && p.enabled());
        assertEquals("pw of a@one.example", p.loadSecret("imap"));
        assertEquals(old.state().installId(), p.state().installId());
    }

    @Test
    void aNewMailboxIsListedOnlyWhenComplete() throws Exception {
        Profiles all = profiles();
        assertTrue(all.list().isEmpty());
        assertEquals("1", all.create().id());
        fill(all.create(), "a@one.example");
        Profile second = all.create();
        assertEquals("2", second.id());
        second.saveCredentials("pw", "");
        all = profiles();
        assertEquals(1, all.list().size());
        assertFalse(new File(root, "mailboxes/2").exists(), "an abandoned setup leaves nothing behind");
        fill(all.open("2"), "b@two.example");
        fill(all.create(), "c@three.example");
        assertEquals(List.of("a@one.example", "b@two.example", "c@three.example"), names(profiles()));
    }

    @Test
    void removingOneLeavesTheOthersAlone() throws Exception {
        Profiles all = profiles();
        fill(all.create(), "a@one.example");
        fill(all.create(), "b@two.example");
        fill(all.create(), "c@three.example");
        String id = all.find("1").state().installId();
        all.remove(all.find("1"));
        all.remove(all.find("2"));
        assertNull(all.find("1"));
        assertFalse(new File(root, "secret-imap").exists());
        assertFalse(new File(root, "recipient.asc").exists());
        assertFalse(new File(root, "mailboxes/2").exists());
        for (Profiles p : List.of(all, profiles())) {
            assertEquals(List.of("c@three.example"), names(p));
            assertEquals("pw of c@three.example", p.find("3").loadSecret("imap"));
            assertEquals(id, p.create().state().installId());
        }
        all.remove(all.find("3"));
        assertEquals("1", all.create().id());
        assertTrue(profiles().list().isEmpty());
    }

    @Test
    void allMailboxesShareTheInstallationId() throws Exception {
        Profiles all = profiles();
        fill(all.create(), "a@one.example");
        fill(all.create(), "b@two.example");
        assertEquals(all.find("1").state().installId(), all.find("2").state().installId());
        assertEquals(all.find("1").state().installId(), profiles().find("2").state().installId());
    }

    @Test
    void aNewMailboxStartsWithTheKnownDestinationButNotTheLogin() throws Exception {
        Profiles all = profiles();
        Profile first = fill(all.create(), "a@one.example");
        Settings s = first.settings();
        s.format = MailFormat.B;
        s.imapFolder = "Work";
        s.keepSubject = true;
        s.showSender = true;
        s.afterForward = Settings.AfterForward.DELETE;
        first.saveSettings(s);
        Profile second = all.create();
        Settings start = all.startingSettings(second);
        assertEquals(s.destination, start.destination);
        assertEquals("", start.fromAddress + start.imapHost + start.imapUser);
        assertEquals("INBOX", start.imapFolder);
        assertTrue(start.keepSubject && start.showSender);
        assertEquals(Settings.AfterForward.NOTHING, start.afterForward, "erasing must be chosen for each mailbox");
        RecipientKey key = all.startingKey(second);
        assertEquals(MailFormat.B, all.knownFormat(key, start.destination));
        assertNull(all.knownFormat(key, "other@example.net"));
        assertEquals("a@one.example", all.startingSettings(first).fromAddress);
    }

    @Test
    void refusesDuplicatesAndCircles() throws Exception {
        Profiles all = profiles();
        Profile first = fill(all.create(), "a@one.example");
        Profile second = all.create();
        assertTrue(all.problems(second, settings("b@two.example")).isEmpty());
        assertTrue(all.problems(first, settings("a@one.example")).isEmpty());
        assertEquals(1, all.problems(second, settings("A@one.example")).size());
        Settings otherFolder = settings("a@one.example");
        otherFolder.imapFolder = "Work";
        assertTrue(all.problems(second, otherFolder).isEmpty());
        Settings circle = settings("b@two.example");
        circle.destination = "a+x@one.example";
        assertTrue(all.problems(second, circle).toString().contains("watched"));
        assertEquals(1, all.problems(second, settings(first.settings().destination)).size());
    }

    @Test
    void offersANewKeyToMailboxesWithTheSameDestination() throws Exception {
        Profiles all = profiles();
        Profile first = fill(all.create(), "a@one.example");
        Profile second = fill(all.create(), "b@two.example");
        assertTrue(all.withOldKey(second).isEmpty());
        fill(second, "b@two.example", "rfc9980-A.1.2-public.asc");
        assertEquals(List.of(first), all.withOldKey(second));
        all.copyKey(second, first);
        assertTrue(all.withOldKey(second).isEmpty());
        assertEquals("a@one.example", first.settings().fromAddress);
    }

    @Test
    void combinesTheActivityAndShowsDamagedMailboxes() throws Exception {
        Profiles all = profiles();
        Profile first = fill(all.create(), "a@one.example");
        first.log().add(Level.INFO, "one");
        assertTrue(all.activity().get(0).endsWith("  one"));
        Profile second = fill(all.create(), "b@two.example");
        second.log().add(Level.ERROR, "two");
        assertEquals(2, all.activity().size());
        assertTrue(all.activity().toString().contains("  a@one.example: one"));
        assertTrue(all.activity().toString().contains("  b@two.example: ERROR: two"));
        Files.writeString(new File(root, "mailboxes/2/settings.properties").toPath(), "imap.port=x");
        Profiles again = profiles();
        assertEquals(List.of("a@one.example", "Mailbox 2"), names(again));
        assertFalse(again.find("2").configured());
    }
}
