package org.cipherforward.core.mail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.UIDFolder;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.ForwardException.Kind;
import org.cipherforward.core.config.Settings;
import org.eclipse.angus.mail.imap.CopyUID;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.IMAPMessage;
import org.eclipse.angus.mail.imap.IMAPStore;
import org.eclipse.angus.mail.imap.protocol.UIDSet;

public final class ImapMailSource implements MailSource {
    private static final long RECHECK_MS = 3000;

    private final Settings settings;
    private final Credentials credentials;
    private final Object wakeLock = new Object();
    private volatile IMAPStore store;
    private volatile IMAPFolder folder;
    private volatile boolean idling;
    /** Lives as long as this object, so wake() is safe at any moment; its thread ends when unused. */
    private final ScheduledThreadPoolExecutor timer;
    private int countAtLastCheck;
    /** False until a check found nothing new and was followed by a short wait. */
    private boolean settled;
    private boolean woken;

    public ImapMailSource(Settings settings, Credentials credentials) {
        this.settings = settings;
        this.credentials = credentials;
        timer = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "imap-timer");
            t.setDaemon(true);
            return t;
        });
        timer.setRemoveOnCancelPolicy(true);
        timer.setKeepAliveTime(10, TimeUnit.SECONDS);
        timer.allowCoreThreadTimeOut(true);
    }

    @Override
    public void connect() throws ForwardException {
        close();
        String protocol = MailSessions.protocol("imap", settings.imapSecurity);
        try {
            IMAPStore s = (IMAPStore) MailSessions.create("imap", settings.imapSecurity, settings).getStore(protocol);
            store = s;
            s.connect(settings.imapHost, settings.imapPort, settings.imapUser, credentials.imapPassword);
        } catch (MessagingException e) {
            close();
            throw MailSessions.connectFailure(settings.imapHost, e);
        }
        try {
            IMAPFolder f = (IMAPFolder) store.getFolder(settings.imapFolder);
            if (!f.exists()) {
                throw new ForwardException(Kind.CONFIG, "The folder \"" + settings.imapFolder + "\" does not exist.");
            }
            // Read-only unless a message has to be changed afterwards, so nothing can be altered by accident.
            f.open(settings.afterForward == Settings.AfterForward.NOTHING ? Folder.READ_ONLY : Folder.READ_WRITE);
            folder = f;
            settled = false;
        } catch (ForwardException e) {
            close();
            throw e;
        } catch (MessagingException | RuntimeException e) {
            close();
            throw new ForwardException(Kind.NETWORK, "Cannot open the folder \"" + settings.imapFolder + "\": "
                + MailSessions.firstLine(e), e);
        }
    }

    /** Something this server does not offer, so trying again is pointless. */
    private static final class Impossible extends MessagingException {
        Impossible(String message) {
            super(message);
        }
    }

    private interface Action<T> {
        T run(IMAPFolder f) throws MessagingException, IOException;
    }

    private <T> T with(String what, Action<T> action) throws ForwardException {
        IMAPFolder f = folder;
        if (f == null) {
            throw new ForwardException(Kind.NETWORK, "Not connected to the mailbox.");
        }
        try {
            return action.run(f);
        } catch (Impossible e) {
            throw new ForwardException(Kind.MESSAGE, e.getMessage(), e);
        } catch (MessagingException e) {
            throw MailSessions.network(what, e);
        } catch (IOException | IllegalStateException e) {
            throw new ForwardException(Kind.NETWORK, what + ": " + MailSessions.firstLine(e), e);
        }
    }

    @Override
    public long uidValidity() throws ForwardException {
        return with("Cannot read the mailbox state", IMAPFolder::getUIDValidity);
    }

    @Override
    public long highestUid() throws ForwardException {
        return with("Cannot read the mailbox state", f -> {
            long next = f.getUIDNext();
            if (next > 0) {
                return next - 1;
            }
            int n = f.getMessageCount();
            return n == 0 ? 0L : f.getUID(f.getMessage(n));
        });
    }

    @Override
    public List<Incoming> newerThan(long uid) throws ForwardException {
        return with("Cannot list messages", f -> {
            countAtLastCheck = f.getMessageCount();
            Message[] found = f.getMessagesByUID(uid + 1, UIDFolder.LASTUID);
            FetchProfile fp = new FetchProfile();
            fp.add(UIDFolder.FetchProfileItem.UID);
            fp.add(FetchProfile.Item.SIZE);
            fp.add(IMAPFolder.FetchProfileItem.INTERNALDATE);
            f.fetch(found, fp);
            List<Incoming> result = new ArrayList<>();
            for (Message m : found) {
                if (m == null || m.isExpunged()) {
                    continue;
                }
                long id = f.getUID(m);
                // "UID FETCH n:*" always returns the last message, even if its UID is below n.
                if (id > uid) {
                    Date received = m.getReceivedDate();
                    result.add(new Incoming(id, m.getSize(), received == null ? 0 : received.getTime()));
                }
            }
            result.sort((a, b) -> Long.compare(a.uid, b.uid));
            settled &= result.isEmpty();
            return result;
        });
    }

    @Override
    public byte[] fetch(long uid) throws ForwardException {
        byte[] data = with("Cannot download a message", f -> {
            IMAPMessage m = (IMAPMessage) f.getMessageByUID(uid);
            if (m == null || m.isExpunged()) {
                return null;
            }
            m.setPeek(true);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(8192, m.getSize()));
            try (InputStream in = m.getMimeStream()) {
                byte[] buf = new byte[65536];
                for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                    out.write(buf, 0, n);
                }
            }
            m.invalidateHeaders();
            return out.toByteArray();
        });
        if (data != null && data.length == 0) {
            // Limited retries: a message the server can never deliver must not block all later mail.
            throw new ForwardException(Kind.TRANSIENT, "The server returned it without any content.");
        }
        return data;
    }

    @Override
    public void markRead(long uid) throws ForwardException {
        with("Cannot mark a message as read", f -> {
            Message m = f.getMessageByUID(uid);
            if (m != null) {
                m.setFlag(Flags.Flag.SEEN, true);
            }
            return null;
        });
    }

    @Override
    public void move(long uid, String targetFolder) throws ForwardException {
        with("Cannot move a message", f -> {
            Message m = f.getMessageByUID(uid);
            if (m == null) {
                return null;
            }
            IMAPStore s = (IMAPStore) f.getStore();
            Folder target = s.getFolder(targetFolder);
            if (!target.exists() && !target.create(Folder.HOLDS_MESSAGES)) {
                throw new MessagingException("the folder \"" + targetFolder + "\" could not be created");
            }
            if (s.hasCapability("MOVE")) {
                f.moveMessages(new Message[] {m}, target);
            } else {
                f.copyMessages(new Message[] {m}, target);
                if (s.hasCapability("UIDPLUS")) {
                    remove(f, m);
                } else {
                    m.setFlag(Flags.Flag.DELETED, true);
                }
            }
            return null;
        });
    }

    /** Removes just this message; a plain EXPUNGE would also purge others marked as deleted. Needs UIDPLUS. */
    private static void remove(IMAPFolder f, Message m) throws MessagingException {
        m.setFlag(Flags.Flag.DELETED, true);
        f.expunge(new Message[] {m});
    }

    @Override
    public boolean trash(long uid) throws ForwardException {
        return with("The original could not be moved to the trash", f -> {
            Message m = f.getMessageByUID(uid);
            if (m == null) {
                return false;
            }
            IMAPStore s = (IMAPStore) f.getStore();
            Folder trash = trashFolder(f, false);
            if (s.hasCapability("MOVE")) {
                f.moveMessages(new Message[] {m}, trash);
            } else {
                requireSingleRemoval(s);
                f.copyMessages(new Message[] {m}, trash);
                remove(f, m);
            }
            return true;
        });
    }

    @Override
    public boolean delete(long uid) throws ForwardException {
        return with("The original could not be deleted", f -> {
            Message m = f.getMessageByUID(uid);
            if (m == null) {
                return false;
            }
            IMAPStore s = (IMAPStore) f.getStore();
            requireSingleRemoval(s);
            if (s.hasCapability("X-GM-EXT-1")) {
                deleteFromGmail(f, m, uid);
            } else {
                remove(f, m);
            }
            return true;
        });
    }

    private static void requireSingleRemoval(IMAPStore s) throws MessagingException {
        if (!s.hasCapability("UIDPLUS")) {
            throw new Impossible("The original stays in the mailbox, because this server cannot remove a single "
                + "message safely.");
        }
    }

    /** Gmail keeps what is deleted from a folder in "All Mail". Only what is deleted from its trash is gone. */
    private static void deleteFromGmail(IMAPFolder f, Message m, long uid) throws MessagingException {
        IMAPFolder trash = trashFolder(f, true);
        if (!((IMAPStore) f.getStore()).hasCapability("MOVE")) {
            throw new Impossible("The original stays in the mailbox, because the server cannot move messages.");
        }
        // Not moveUIDMessages(): it looks the message up again under the number that it no longer has.
        CopyUID moved = (CopyUID) f.doCommand(p ->
            p.moveuid(m.getMessageNumber(), m.getMessageNumber(), trash.getFullName()));
        try {
            long[] from = moved == null ? null : UIDSet.toArray(moved.src);
            long[] to = moved == null ? null : UIDSet.toArray(moved.dst);
            if (!Arrays.equals(from, new long[] {uid}) || to == null || to.length != 1) {
                throw new MessagingException("the server did not say which message it is");
            }
            trash.open(Folder.READ_WRITE);
            try {
                Message there = trash.getUIDValidity() == moved.uidvalidity ? trash.getMessageByUID(to[0]) : null;
                if (there == null) {
                    throw new MessagingException("it was not found there");
                }
                remove(trash, there);
            } finally {
                trash.close(false);
            }
        } catch (MessagingException | IllegalStateException e) {
            // It has left the watched folder, so a second attempt would not find it.
            throw new Impossible("The original was moved to the trash, but could not be deleted from there ("
                + MailSessions.firstLine(e) + "). Your mail provider empties the trash.");
        }
    }

    /** The folder that the server calls its trash or, unless certainty is needed, one that is named like it. */
    private static IMAPFolder trashFolder(IMAPFolder watched, boolean certain) throws MessagingException {
        IMAPFolder named = null;
        for (Folder candidate : watched.getStore().getDefaultFolder().list("*")) {
            IMAPFolder c = (IMAPFolder) candidate;
            if ((c.getType() & Folder.HOLDS_MESSAGES) == 0) {
                continue;
            }
            for (String attribute : c.getAttributes()) {
                if (attribute.equalsIgnoreCase("\\Trash")) {
                    return notWatched(watched, c);
                }
            }
            // The one nearest to the top, so that "Projects/Trash" does not win.
            if (Settings.isTrash(c.getFullName())
                && (named == null || c.getFullName().length() < named.getFullName().length())) {
                named = c;
            }
        }
        if (named == null || certain) {
            throw new Impossible("The original stays in the mailbox, because no trash folder was found.");
        }
        return notWatched(watched, named);
    }

    private static IMAPFolder notWatched(IMAPFolder watched, IMAPFolder trash) throws MessagingException {
        if (trash.getFullName().equals(watched.getFullName())) {
            throw new Impossible("The original stays, because the watched folder is the trash itself.");
        }
        return trash;
    }

    @Override
    public void waitForMail(long maxMillis) throws ForwardException {
        with("The connection was lost", f -> {
            synchronized (wakeLock) {
                if (woken) {
                    woken = false;
                    return null;
                }
            }
            // Mail that arrived while we were busy does not trigger IDLE again. getMessageCount() alone is not
            // enough: it answers from memory if the connection was used within the last second.
            noop(f);
            if (f.getMessageCount() > countAtLastCheck) {
                return null;
            }
            if (!((IMAPStore) f.getStore()).hasCapability("IDLE")) {
                synchronized (wakeLock) {
                    if (!woken) {
                        try {
                            wakeLock.wait(Math.min(maxMillis, settings.pollMinutes * 60_000L));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    woken = false;
                }
                return null;
            }
            // Some servers do not report mail that arrives in the instant IDLE starts. Mail tends to come in
            // bursts, so look once more shortly after any activity before settling into a long wait.
            long wait = settled ? maxMillis : Math.min(maxMillis, RECHECK_MS);
            settled = true;
            ScheduledFuture<?> limit = timer.schedule(this::interruptIdle, wait, TimeUnit.MILLISECONDS);
            try {
                idling = true;
                f.idle(true);
            } finally {
                idling = false;
                limit.cancel(false);
                synchronized (wakeLock) {
                    woken = false;
                }
            }
            return null;
        });
    }

    private static void noop(IMAPFolder f) throws MessagingException {
        f.doCommand(p -> {
            p.noop();
            return null;
        });
    }

    private void interruptIdle() {
        IMAPFolder f = folder;
        if (idling && f != null) {
            try {
                // Any command from another thread makes a pending IDLE return.
                noop(f);
            } catch (MessagingException | IllegalStateException e) {
                // The waiting thread notices the lost connection itself.
            }
        }
    }

    @Override
    public void wake() {
        synchronized (wakeLock) {
            woken = true;
            wakeLock.notifyAll();
        }
        timer.execute(this::deliverWake);
    }

    /** Repeats until the waiting thread has seen the request, in case it was only just about to wait. */
    private void deliverWake() {
        interruptIdle();
        synchronized (wakeLock) {
            if (woken && folder != null) {
                timer.schedule(this::deliverWake, 250, TimeUnit.MILLISECONDS);
            }
        }
    }

    @Override
    public void close() {
        IMAPStore s = store;
        store = null;
        folder = null;
        synchronized (wakeLock) {
            wakeLock.notifyAll();
        }
        if (s != null) {
            try {
                s.close();
            } catch (MessagingException | RuntimeException e) {
                // Nothing left to release.
            }
        }
    }
}
