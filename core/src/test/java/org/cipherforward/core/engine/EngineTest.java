package org.cipherforward.core.engine;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.TreeMap;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.ForwardException.Kind;
import org.cipherforward.core.TestData;
import org.cipherforward.core.TestKeys;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.mail.MailSender;
import org.cipherforward.core.mail.MailSource;
import org.cipherforward.core.pgp.RecipientKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class EngineTest {
    /** Mailbox and outgoing server in memory, with scripted failures. */
    static final class Fake implements MailSource, MailSender, EngineListener {
        final TreeMap<Long, Incoming> box = new TreeMap<>();
        final Deque<ForwardException> sendErrors = new ArrayDeque<>();
        final List<Long> fetched = new ArrayList<>();
        final List<Long> moved = new ArrayList<>();
        final List<String> erased = new ArrayList<>();
        final Deque<Exception> eraseErrors = new ArrayDeque<>();
        final List<byte[]> sent = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        long validity = 7;
        byte[] content = "Subject: s\r\n\r\nhello".getBytes();
        /** If set, fetching reports to the first and waits for the second. */
        java.util.concurrent.CountDownLatch fetching;
        java.util.concurrent.CountDownLatch mayFetch;

        void add(long uid, long at) {
            box.put(uid, new Incoming(uid, 100, at));
        }

        @Override public void connect() { }
        @Override public long uidValidity() { return validity; }
        @Override public long highestUid() { return box.isEmpty() ? 0 : box.lastKey(); }
        @Override public List<Incoming> newerThan(long uid) { return new ArrayList<>(box.tailMap(uid, false).values()); }
        @Override public byte[] fetch(long uid) {
            fetched.add(uid);
            if (fetching != null) {
                fetching.countDown();
                try {
                    mayFetch.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            return box.containsKey(uid) ? content : null; }
        @Override public void markRead(long uid) { }
        @Override public void move(long uid, String f) throws ForwardException {
            moved.add(uid);
            throw new ForwardException(Kind.NETWORK, "move failed");
        }
        @Override public boolean trash(long uid) throws ForwardException { return erase("trash ", uid); }
        @Override public boolean delete(long uid) throws ForwardException { return erase("delete ", uid); }
        private boolean erase(String how, long uid) throws ForwardException {
            if (!eraseErrors.isEmpty()) {
                Exception e = eraseErrors.pop();
                if (e instanceof RuntimeException) {
                    throw (RuntimeException) e;
                }
                throw (ForwardException) e;
            }
            erased.add(how + uid);
            return box.remove(uid) != null;
        }
        @Override public void waitForMail(long ms) { }
        @Override public void wake() { }
        @Override public void close() { }
        @Override public void send(byte[] m) throws ForwardException {
            if (!sendErrors.isEmpty()) {
                throw sendErrors.pop();
            }
            sent.add(m);
        }
        @Override public void onState(State s, String d) { }
        @Override public void onEvent(Level l, String t) { events.add(t); }
    }

    @TempDir File dir;
    Fake fake;
    Settings settings;
    RecipientKey key;

    @BeforeEach
    void setUp() throws Exception {
        fake = new Fake();
        settings = TestData.settings();
        key = RecipientKey.parse(TestKeys.resource("rfc9980-A.1.2-public.asc"));
    }

    /** Each call simulates a restart: a new engine that knows only what is on disk. */
    int sync() throws Exception {
        return new ForwardingEngine(settings, key, store(), fake, fake, fake).syncOnce();
    }

    StateStore store() throws IOException {
        return new StateStore(new File(dir, "state"));
    }

    static ForwardException refusal(Kind k) {
        return new ForwardException(k, "refused", new Exception("server"));
    }

    @Test
    void forwardsOnlyNewMailOnceAcrossRestarts() throws Exception {
        fake.add(1, 10);
        fake.add(2, 20);
        assertEquals(0, sync());
        fake.add(5, 30);
        fake.add(6, 40);
        assertEquals(2, sync());
        assertEquals(0, sync());
        assertEquals(List.of(5L, 6L), fake.fetched);
    }

    @Test
    void remembersOnlyWhatWasReallySent() throws Exception {
        StateStore state = store();
        fake.sendErrors.add(refusal(Kind.NETWORK));
        ForwardingEngine engine = new ForwardingEngine(settings, key, state, fake, fake, fake);
        assertThrows(ForwardException.class, engine::sendTestMessage);
        assertNull(state.lastSent());
        engine.sendTestMessage();
        assertArrayEquals(fake.sent.get(0), state.lastSent());
        assertNull(store().lastSent(), "kept in memory only");
    }

    @Test
    void networkFailureKeepsMessageQueued() throws Exception {
        sync();
        fake.add(1, 10);
        for (int i = 0; i < 20; i++) {
            fake.sendErrors.add(refusal(Kind.NETWORK));
            assertThrows(ForwardException.class, this::sync);
        }
        assertEquals(1, sync());
        assertTrue(store().failures().isEmpty());
    }

    @Test
    void repeatedTemporaryRefusalIsEventuallyListedAndCanBeRetried() throws Exception {
        sync();
        fake.add(1, 10);
        fake.add(2, 20);
        for (int i = 1; i < ForwardingEngine.MAX_TRANSIENT_ATTEMPTS; i++) {
            fake.sendErrors.add(refusal(Kind.TRANSIENT));
            assertThrows(ForwardException.class, this::sync);
        }
        fake.sendErrors.add(refusal(Kind.TRANSIENT));
        assertEquals(1, sync());
        assertEquals(1, store().failures().size());
        assertEquals(0, sync());
        store().retryFailures();
        assertEquals(1, sync());
        assertTrue(store().failures().isEmpty());
        assertEquals(2, store().lastUid());
    }

    @Test
    void oneBadMessageDoesNotBlockOthersButManyPauseEverything() throws Exception {
        sync();
        for (int i = 1; i <= 5; i++) {
            fake.add(i, i);
        }
        fake.sendErrors.add(refusal(Kind.MESSAGE));
        assertEquals(4, sync());
        for (int i = 6; i <= 10; i++) {
            fake.add(i, i);
            fake.sendErrors.add(refusal(Kind.MESSAGE));
        }
        assertEquals(Kind.CONFIG, assertThrows(ForwardException.class, this::sync).kind());
        assertEquals(7, store().lastUid(), "messages 8 to 10 must stay queued");
    }

    @Test
    void unusableKeyMeansNothingIsFetchedOrSent() throws Exception {
        sync();
        fake.add(1, 10);
        settings.requirePostQuantum = true;
        RecipientKey good = key;
        key = RecipientKey.parse(TestKeys.resource("rfc9580-A.3-public.asc"));
        assertEquals(Kind.CONFIG, assertThrows(ForwardException.class, this::sync).kind());
        assertTrue(fake.sent.isEmpty() && fake.fetched.isEmpty());
        key = good;
        assertEquals(1, sync());
    }

    @Test
    void renumberedMailboxContinuesByArrivalTime() throws Exception {
        sync();
        fake.add(1, 1000);
        assertEquals(1, sync());
        fake.box.clear();
        fake.validity = 8;
        fake.add(50, 500);
        fake.add(51, 1000);
        fake.add(52, 2000);
        assertEquals(2, sync());
        assertEquals(List.of(1L, 51L, 52L), fake.fetched);
    }

    @Test
    void failedCleanupDoesNotResend() throws Exception {
        settings.afterForward = Settings.AfterForward.MOVE;
        settings.moveFolder = "Done";
        sync();
        fake.add(1, 10);
        assertEquals(1, sync());
        assertEquals(0, sync());
        assertEquals(List.of(1L), fake.moved);
    }

    private static final Settings.AfterForward TRASH = Settings.AfterForward.TRASH;
    private static final Settings.AfterForward DELETE = Settings.AfterForward.DELETE;

    @Test
    void erasesOnlyWhatWasForwardedAfterItWasSwitchedOn() throws Exception {
        fake.add(1, 10);
        sync();
        fake.add(2, 20);
        assertEquals(1, sync());
        settings.afterForward = TRASH;
        assertEquals(0, sync());
        assertEquals(List.of(), fake.erased);
        fake.add(3, 30);
        assertEquals(1, sync());
        settings.afterForward = DELETE;
        fake.add(4, 40);
        assertEquals(1, sync());
        assertEquals(List.of("trash 3", "delete 4"), fake.erased);
        assertEquals(java.util.Set.of(1L, 2L), fake.box.keySet());
    }

    @Test
    void neverErasesWhatWasNotForwarded() throws Exception {
        settings.afterForward = DELETE;
        sync();
        fake.add(1, 10);
        fake.sendErrors.add(refusal(Kind.MESSAGE));
        assertEquals(0, sync());
        fake.add(2, 20);
        fake.sendErrors.add(refusal(Kind.NETWORK));
        assertThrows(ForwardException.class, this::sync);
        fake.box.remove(2L);
        fake.box.put(3L, new MailSource.Incoming(3, 26L << 20, 30));
        assertEquals(0, sync());
        fake.content = ("X-CipherForward-Trace: " + store().installId() + "\r\n\r\nx").getBytes();
        fake.add(4, 40);
        assertEquals(0, sync());
        assertEquals(List.of(), fake.erased);
        assertEquals(java.util.Set.of(1L, 3L, 4L), fake.box.keySet());
        // The refused one is erased once a retry succeeds.
        fake.content = "Subject: s\r\n\r\nhello".getBytes();
        StateStore s = store();
        s.retryFailures();
        fake.box.remove(3L);
        assertEquals(1, sync());
        assertTrue(fake.erased.contains("delete 1"));
    }

    @Test
    void erasingIsTriedAgainWithoutSendingAgain() throws Exception {
        settings.afterForward = DELETE;
        sync();
        fake.add(1, 10);
        for (int i = 0; i < 3; i++) {
            fake.eraseErrors.add(refusal(Kind.NETWORK));
        }
        fake.eraseErrors.add(new IllegalArgumentException("unexpected"));
        assertEquals(1, sync());
        for (int i = 0; i < 3; i++) {
            assertEquals(0, sync());
        }
        assertEquals(1, fake.events.stream().filter(e -> e.contains("tried again")).count(), "one warning only");
        assertEquals(List.of(), fake.erased);
        assertEquals(0, sync());
        assertEquals(0, sync());
        assertEquals(List.of("delete 1"), fake.erased);
        assertEquals(1, fake.sent.size());
    }

    @Test
    void erasingEndsWhenItIsHopelessOrNoLongerWanted() throws Exception {
        settings.afterForward = TRASH;
        sync();
        fake.add(1, 10);
        fake.eraseErrors.add(refusal(Kind.MESSAGE));
        assertEquals(1, sync());
        fake.add(2, 20);
        for (int i = 0; i < ForwardingEngine.MAX_ERASE_ATTEMPTS; i++) {
            fake.eraseErrors.add(refusal(Kind.NETWORK));
        }
        for (int i = 0; i < ForwardingEngine.MAX_ERASE_ATTEMPTS + 2; i++) {
            sync();
        }
        assertEquals(0, fake.eraseErrors.size());
        fake.add(3, 30);
        fake.eraseErrors.add(refusal(Kind.NETWORK));
        sync();
        assertEquals(List.of(3L), store().toErase());
        settings.afterForward = Settings.AfterForward.NOTHING;
        sync();
        settings.afterForward = TRASH;
        sync();
        // After renumbering, the noted number could belong to another message.
        fake.add(4, 40);
        fake.eraseErrors.add(refusal(Kind.NETWORK));
        sync();
        fake.validity = 8;
        sync();
        assertEquals(List.of(), store().toErase());
        assertEquals(List.of(), fake.erased.stream().filter(e -> !e.equals("trash 4")).collect(java.util.stream.Collectors.toList()));
        assertEquals(1, fake.events.stream().filter(e -> e.contains("renumbered it before")).count());
    }

    @Test
    void oversizedAndLoopingMessagesAreNotSent() throws Exception {
        sync();
        fake.box.put(1L, new MailSource.Incoming(1, 26L << 20, 1));
        assertEquals(0, sync());
        assertTrue(store().failures().get(0).reason.contains("larger"));
        fake.content = ("X-CipherForward-Trace: " + store().installId() + "\r\n\r\nx").getBytes();
        fake.add(2, 2);
        assertEquals(0, sync());
        assertTrue(fake.sent.isEmpty());
        assertEquals(2, store().lastUid());
    }

    @Test
    void enginesTakeTurnsAndAWaitingOneCanBeStopped() throws Exception {
        sync();
        Fake other = new Fake();
        StateStore otherState = new StateStore(new File(dir, "other"));
        new ForwardingEngine(settings, key, otherState, other, other, other).syncOnce();
        fake.add(1, 10);
        other.add(1, 10);
        fake.fetching = new java.util.concurrent.CountDownLatch(1);
        fake.mayFetch = new java.util.concurrent.CountDownLatch(1);
        ForwardingEngine first = new ForwardingEngine(settings, key, store(), fake, fake, fake);
        ForwardingEngine second = new ForwardingEngine(settings, key, otherState, other, other, other);
        Thread t1 = new Thread(first::run);
        Thread t2 = new Thread(second::run);
        t1.start();
        fake.fetching.await();
        t2.start();
        t2.join(500);
        assertTrue(t2.isAlive() && other.fetched.isEmpty());
        second.stop();
        t2.join(5_000);
        assertFalse(t2.isAlive());
        assertEquals(0, otherState.lastUid(), "still queued");
        fake.mayFetch.countDown();
        assertEquals(1, new ForwardingEngine(settings, key, otherState, other, other, other).syncOnce());
        first.stop();
        t1.join(5_000);
        assertEquals(1, fake.sent.size());
    }
}
