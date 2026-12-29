package org.cipherforward.core.config;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import org.cipherforward.core.mime.MailFormat;
import org.cipherforward.core.pgp.KeyProblemException;
import org.cipherforward.core.pgp.RecipientKey;

/**
 * The watched mailboxes. The first one lives in the main folder, where version 2.0 kept its only one; the others are
 * in "mailboxes/2", "mailboxes/3" and so on.
 */
public final class Profiles {
    private static final int FIRST = 1;
    private static final int MAX_LINES = 300;

    private final File root;
    private final Function<File, SecretStore> secrets;
    private final Map<Integer, Profile> open = new TreeMap<>();
    /** The same for all mailboxes, so that mail cannot run in circles between them. */
    private String installId;

    public Profiles(File root, Function<File, SecretStore> secrets) throws IOException {
        this.root = root;
        this.secrets = secrets;
        String[] names = new File(root, "mailboxes").list();
        if (names != null) {
            for (String name : names) {
                if (name.matches("[1-9][0-9]{0,8}") && Integer.parseInt(name) > FIRST) {
                    Profile p = open(name);
                    if (!p.listed()) {
                        delete(p); // left over from a setup that was not completed
                    }
                }
            }
        }
        open(String.valueOf(FIRST));
    }

    private File folder(int number) {
        return number == FIRST ? root : new File(root, "mailboxes/" + number);
    }

    /** The mailbox with this id. It is created if it does not exist, so that an interrupted setup can go on. */
    public synchronized Profile open(String id) throws IOException {
        int number = Integer.parseInt(id);
        Profile p = open.get(number);
        if (p == null) {
            File dir = folder(number);
            p = new Profile(id, dir, secrets.apply(dir), installId);
            installId = p.state().installId();
            open.put(number, p);
        }
        return p;
    }

    /** All mailboxes whose setup was completed. */
    public synchronized List<Profile> list() {
        List<Profile> result = new ArrayList<>();
        for (Profile p : open.values()) {
            if (p.listed()) {
                result.add(p);
            }
        }
        return result;
    }

    /** The completed mailbox with this id, or null if there is none (any more). */
    public synchronized Profile find(String id) {
        for (Profile p : list()) {
            if (p.id().equals(id)) {
                return p;
            }
        }
        return null;
    }

    /** A place for a new mailbox. It is listed once its settings are saved. */
    public synchronized Profile create() throws IOException {
        if (list().isEmpty()) {
            return open(String.valueOf(FIRST));
        }
        int number = FIRST + 1;
        while (open.containsKey(number)) {
            number++;
        }
        return open(String.valueOf(number));
    }

    /** Deletes what is stored for a mailbox. Its engine must have ended. Mail on the server is not touched. */
    public synchronized void remove(Profile p) throws IOException {
        delete(p);
        if (p.id().equals(String.valueOf(FIRST))) {
            open(p.id());
        }
    }

    /** Forgets a new mailbox whose setup was cancelled. */
    public synchronized void discard(Profile p) throws IOException {
        if (!p.listed() && !p.id().equals(String.valueOf(FIRST))) {
            delete(p);
        }
    }

    private void delete(Profile p) throws IOException {
        p.delete();
        int number = Integer.parseInt(p.id());
        open.remove(number);
        if (number != FIRST) {
            folder(number).delete(); // fails harmlessly if something else is in it
        }
    }

    // ---- Setting up one mailbox next to others

    private Profile template(Profile p) {
        List<Profile> all = list();
        return p.listed() || all.isEmpty() ? p : all.get(all.size() - 1);
    }

    /** What the setup starts with: the stored settings, or for a new mailbox the destination of an existing one. */
    public Settings startingSettings(Profile p) throws IOException {
        Profile from = template(p);
        Settings s = from.settings();
        if (from == p) {
            return s;
        }
        Settings fresh = new Settings();
        fresh.destination = s.destination;
        fresh.format = s.format;
        fresh.outerSubject = s.outerSubject;
        fresh.keepSubject = s.keepSubject;
        fresh.showSender = s.showSender;
        fresh.attachOriginal = s.attachOriginal;
        fresh.requirePostQuantum = s.requirePostQuantum;
        fresh.maxMessageMb = s.maxMessageMb;
        fresh.syncMode = s.syncMode;
        // Not what happens to the originals: erasing mail has to be chosen for each mailbox.
        return fresh;
    }

    /** The key that the setup starts with, or null. */
    public RecipientKey startingKey(Profile p) throws IOException, KeyProblemException {
        return template(p).key();
    }

    /** The format that is already in use for this key and destination, or null if none was found readable yet. */
    public MailFormat knownFormat(RecipientKey key, String destination) {
        for (Profile p : list()) {
            try {
                RecipientKey k = p.key();
                if (k != null && k.fingerprint().equals(key.fingerprint())
                    && p.settings().destination.equals(destination)) {
                    return p.settings().format;
                }
            } catch (IOException | KeyProblemException e) {
                // Then it says nothing about what is readable.
            }
        }
        return null;
    }

    /** Readable reasons why these settings do not fit to the other mailboxes; empty means they do. */
    public List<String> problems(Profile p, Settings s) {
        Set<String> problems = new LinkedHashSet<>(); // each only once
        for (Profile other : list()) {
            Settings o;
            try {
                o = other.settings();
            } catch (IOException e) {
                continue;
            }
            if (other.id().equals(p.id())) {
                continue;
            }
            problems.addAll(conflicts(s, o));
        }
        return new ArrayList<>(problems);
    }

    /** Readable reasons why these mailboxes cannot be watched together; empty means they can. */
    public static List<String> conflicts(Settings s, Settings o) {
        List<String> problems = new ArrayList<>();
        if (s.imapUser.equalsIgnoreCase(o.imapUser) && s.imapHost.equalsIgnoreCase(o.imapHost)
            && s.imapFolder.equals(o.imapFolder)) {
            problems.add("The mailbox " + o.fromAddress + " is already in the list.");
        }
        if (watches(o, s.destination)) {
            problems.add(s.destination + " is itself a watched mailbox. Its mail would be forwarded again.");
        }
        if (watches(s, o.destination)) {
            problems.add("Another mailbox forwards to " + o.destination + ", so that one cannot be watched as well. "
                + "Its mail would be forwarded again.");
        }
        return problems;
    }

    private static boolean watches(Settings s, String address) {
        return !address.isEmpty()
            && (Settings.sameAddress(address, s.fromAddress) || Settings.sameAddress(address, s.imapUser));
    }

    /** Other mailboxes that forward to the same address but encrypt with another key than this one. */
    public List<Profile> withOldKey(Profile p) {
        List<Profile> result = new ArrayList<>();
        try {
            String destination = p.settings().destination;
            String fingerprint = p.key().fingerprint();
            for (Profile other : list()) {
                RecipientKey k = other.key();
                if (!other.id().equals(p.id()) && other.settings().destination.equalsIgnoreCase(destination)
                    && k != null && !k.fingerprint().equals(fingerprint)) {
                    result.add(other);
                }
            }
        } catch (IOException | KeyProblemException e) {
            // An offer only; a damaged mailbox reports its problem itself.
        }
        return result;
    }

    /** Gives another mailbox the key and format of this one. */
    public void copyKey(Profile from, Profile to) throws IOException, KeyProblemException {
        Settings s = to.settings();
        s.format = from.settings().format;
        to.saveKey(from.key());
        to.saveSettings(s);
    }

    /** The newest events of all mailboxes, newest first, with the address if there are several. */
    public List<String> activity() {
        List<Profile> all = list();
        if (all.size() == 1) {
            return all.get(0).log().recent();
        }
        List<String> lines = new ArrayList<>();
        for (Profile p : all) {
            for (String line : p.log().recent()) {
                int text = line.indexOf("  ");
                lines.add(text < 0 ? line : line.substring(0, text) + "  " + p.name() + ": " + line.substring(text + 2));
            }
        }
        // Lines begin with the time. The sort keeps the order of lines from the same second.
        lines.sort(Comparator.comparing((String l) -> l.substring(0, Math.min(19, l.length()))).reversed());
        return lines.size() > MAX_LINES ? lines.subList(0, MAX_LINES) : lines;
    }
}
