package org.cipherforward.core.pgp;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.bouncycastle.bcpg.PublicKeyAlgorithmTags;
import org.bouncycastle.bcpg.SymmetricEncIntegrityPacket;
import org.bouncycastle.openpgp.PGPEncryptedData;
import org.bouncycastle.openpgp.PGPEncryptedDataList;
import org.bouncycastle.openpgp.PGPPublicKeyEncryptedData;
import org.bouncycastle.openpgp.api.OpenPGPKey;
import org.bouncycastle.openpgp.api.bc.BcOpenPGPApi;
import org.bouncycastle.openpgp.operator.PGPKeyPairGenerator;
import org.cipherforward.core.TestKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PgpTest {
    private static final byte[] TEXT = "Grüße, quantum world\n".getBytes(StandardCharsets.UTF_8);

    private static Set<Integer> recipientAlgorithms(byte[] message) throws Exception {
        Set<Integer> algs = new TreeSet<>();
        for (PGPEncryptedData d : TestKeys.packets(message)) {
            algs.add(((PGPPublicKeyEncryptedData) d).getAlgorithm());
        }
        return algs;
    }

    private static int seipdVersion(byte[] message) throws Exception {
        PGPEncryptedDataList l = TestKeys.packets(message);
        return ((SymmetricEncIntegrityPacket) l.getEncryptedData()).getVersion();
    }

    /** Official sample keys: encrypt to the public key, decrypt with the published secret key. */
    @ParameterizedTest(name = "{0}: v{2}, algorithm {3}")
    @CsvSource({
        // public key, secret key, key version, expected encryption algorithm, SEIPD version
        "rfc9580-A.3-public.asc,   rfc9580-A.4-private.asc,   6, 25, 2",
        "rfc9980-A.1.2-public.asc, rfc9980-A.1.1-private.asc, 6, 35, 2",
        "rfc9980-A.2.2-public.asc, rfc9980-A.2.1-private.asc, 4, 35, 2",
        "rfc9980-A.3.2-public.asc, rfc9980-A.3.1-private.asc, 6, 35, 2",
        "rfc9980-A.4.2-public.asc, rfc9980-A.4.1-private.asc, 6, 36, 2",
        "rfc9980-A.5.2-public.asc, rfc9980-A.5.1-private.asc, 6, 35, 2",
        "rfc9980-A.6.2-public.asc, rfc9980-A.6.1-private.asc, 6, 35, 2",
        "rfc9980-A.7.2-public.asc, rfc9980-A.7.1-private.asc, 6, 36, 2",
    })
    void encryptsToOfficialSampleKeys(String pub, String sec, int version, int algorithm, int seipd)
        throws Exception {
        RecipientKey key = RecipientKey.parse(TestKeys.resource(pub));
        assertEquals(version, key.version());
        assertEquals(algorithm >= 35, key.isPostQuantum());
        byte[] message = PgpEncryptor.encrypt(key, TEXT, algorithm >= 35);
        assertEquals(Set.of(algorithm), recipientAlgorithms(message));
        assertEquals(seipd, seipdVersion(message));
        assertArrayEquals(TEXT, TestKeys.decrypt(TestKeys.secret(TestKeys.resource(sec)), message));

        // The compatible form changes only the outer encryption, never which key protects it.
        message = PgpEncryptor.encrypt(key, TEXT, algorithm >= 35, Encryption.COMPATIBLE);
        assertEquals(Set.of(algorithm), recipientAlgorithms(message));
        assertEquals(1, seipdVersion(message));
        assertArrayEquals(TEXT, TestKeys.decrypt(TestKeys.secret(TestKeys.resource(sec)), message));
    }

    @Test
    void noticesKeysOfOtherAddresses() throws Exception {
        BcOpenPGPApi api = new BcOpenPGPApi();
        RecipientKey key = RecipientKey.parse(
            api.generateKey(6).ed25519x25519Key("Jo <Jo@example.org>").build().toCertificate().toAsciiArmoredString());
        assertEquals(RecipientKey.Owner.SAME_ADDRESS, key.ownerIs(" jo@EXAMPLE.org"));
        assertEquals(RecipientKey.Owner.SAME_ADDRESS, key.ownerIs("jo+mail@example.org"));
        assertEquals(RecipientKey.Owner.OTHER_ADDRESS, key.ownerIs("joe@example.org"));
        RecipientKey bare = RecipientKey.parse(
            api.generateKey(6).ed25519x25519Key("jo@example.org").build().toCertificate().toAsciiArmoredString());
        assertEquals(RecipientKey.Owner.SAME_ADDRESS, bare.ownerIs("jo@example.org"));
        RecipientKey unnamed = RecipientKey.parse(
            api.generateKey(6).ed25519x25519Key("Jo").build().toCertificate().toAsciiArmoredString());
        assertEquals(RecipientKey.Owner.NOT_NAMED, unnamed.ownerIs("jo@example.org"));
    }

    /** Proves the library reads the RFC's own ciphertext, not just what it wrote itself. */
    @ParameterizedTest
    @CsvSource({
        "rfc9980-A.1.1-private.asc, rfc9980-A.1.3-message.asc",
        "rfc9980-A.2.1-private.asc, rfc9980-A.2.3-message.asc",
        "rfc9980-A.2.1-private.asc, rfc9980-A.2.4-message.asc",
        "rfc9980-A.3.1-private.asc, rfc9980-A.3.3-message.asc",
        "rfc9980-A.4.1-private.asc, rfc9980-A.4.3-message.asc",
        "rfc9980-A.5.1-private.asc, rfc9980-A.5.3-message.asc",
    })
    void decryptsOfficialSampleMessages(String sec, String msg) throws Exception {
        byte[] plain = TestKeys.decrypt(TestKeys.secret(TestKeys.resource(sec)),
            TestKeys.resource(msg).getBytes(StandardCharsets.US_ASCII));
        assertEquals("Testing\n", new String(plain, StandardCharsets.UTF_8));
    }

    @Test
    void importSurvivesSaveAndLoad() throws Exception {
        RecipientKey key = RecipientKey.parse(TestKeys.resource("rfc9980-A.4.2-public.asc"));
        RecipientKey again = RecipientKey.parse(key.armored());
        assertEquals(key.fingerprint(), again.fingerprint());
        assertEquals(key.describe(), again.describe());
        assertTrue(key.describe().contains("ML-KEM-1024+X448"), key.describe());
    }

    @Test
    void acceptsTextAroundTheKeyAndWindowsLineEndings() throws Exception {
        String k = TestKeys.resource("rfc9980-A.1.2-public.asc");
        assertEquals(RecipientKey.parse(k).fingerprint(),
            RecipientKey.parse("Hi, here is my key:\r\n\r\n" + k.replace("\n", "\r\n") + "\r\nBye").fingerprint());
    }

    @Test
    void rejectsUnusableInput() throws Exception {
        String sec = TestKeys.resource("rfc9980-A.1.1-private.asc");
        String a = TestKeys.resource("rfc9980-A.1.2-public.asc");
        String b = TestKeys.resource("rfc9580-A.3-public.asc");
        assertThrows(KeyProblemException.class, () -> RecipientKey.parse(""));
        assertThrows(KeyProblemException.class, () -> RecipientKey.parse("hello"));
        assertThrows(KeyProblemException.class, () -> RecipientKey.parse(a.substring(0, 400)));
        assertTrue(assertThrows(KeyProblemException.class, () -> RecipientKey.parse(sec))
            .getMessage().contains("private key"));
        assertThrows(KeyProblemException.class,
            () -> RecipientKey.parse(TestKeys.secret(sec).getPGPKeyRing().getEncoded()));
        assertTrue(assertThrows(KeyProblemException.class, () -> RecipientKey.parse(a + "\n" + b))
            .getMessage().contains("2 keys"));
    }

    private static OpenPGPKey mixedKey(boolean postQuantumFirst) throws Exception {
        var gen = new BcOpenPGPApi().generateKey(6).withPrimaryKey().addUserId("Mixed <m@example.org>");
        if (postQuantumFirst) {
            gen.addEncryptionSubkey(PGPKeyPairGenerator::generateMLKEM768X25519KeyPair);
        }
        gen.addEncryptionSubkey(PGPKeyPairGenerator::generateX25519KeyPair);
        if (!postQuantumFirst) {
            gen.addEncryptionSubkey(PGPKeyPairGenerator::generateMLKEM768X25519KeyPair);
        }
        return gen.build();
    }

    @Test
    void neverAlsoEncryptsToAClassicalSubkey() throws Exception {
        for (boolean first : new boolean[] {true, false}) {
            OpenPGPKey sec = mixedKey(first);
            RecipientKey key = RecipientKey.parse(sec.toCertificate().toAsciiArmoredString());
            byte[] m = PgpEncryptor.encrypt(key, TEXT, false);
            assertEquals(Set.of(PublicKeyAlgorithmTags.MLKEM768_X25519), recipientAlgorithms(m));
            assertArrayEquals(TEXT, TestKeys.decrypt(sec, m));
        }
    }

    @Test
    void requirePostQuantumRefusesClassicalKeys() throws Exception {
        RecipientKey key = RecipientKey.parse(TestKeys.resource("rfc9580-A.3-public.asc"));
        key.checkUsable(false);
        assertThrows(KeyProblemException.class, () -> key.checkUsable(true));
        assertThrows(KeyProblemException.class, () -> PgpEncryptor.encrypt(key, TEXT, true));
    }

    @Test
    void refusesRevokedExpiredAndSignOnlyKeys() throws Exception {
        BcOpenPGPApi api = new BcOpenPGPApi();
        OpenPGPKey good = api.generateKey(6).ed25519x25519Key("A <a@example.org>").build();
        RecipientKey.parse(good.toCertificate().toAsciiArmoredString()).checkUsable(false);

        OpenPGPKey revoked = api.editKey(good).revokeKey().done();
        KeyProblemException e = assertThrows(KeyProblemException.class,
            () -> PgpEncryptor.encrypt(RecipientKey.parse(revoked.toCertificate().toAsciiArmoredString()), TEXT,
                false));
        assertTrue(e.getMessage().contains("revoked"), e.getMessage());

        OpenPGPKey signOnly = api.generateKey(6).signOnlyKey().build();
        assertThrows(KeyProblemException.class,
            () -> RecipientKey.parse(signOnly.toCertificate().toAsciiArmoredString()).checkUsable(false));

        Date lastYear = new Date(System.currentTimeMillis() - 365L * 86400_000);
        OpenPGPKey expired = api.generateKey(6, lastYear).withPrimaryKey(PGPKeyPairGenerator::generateEd25519KeyPair,
            org.bouncycastle.openpgp.api.SignatureParameters.Callback.Util.modifyHashedSubpackets(s -> {
                s.setKeyExpirationTime(86400);
                return s;
            })).addUserId("E <e@example.org>").addEncryptionSubkey().build();
        e = assertThrows(KeyProblemException.class,
            () -> RecipientKey.parse(expired.toCertificate().toAsciiArmoredString()).checkUsable(false));
        assertTrue(e.getMessage().contains("expired"), e.getMessage());
    }

    @Test
    void refusesTamperedKeys() throws Exception {
        OpenPGPKey good = new BcOpenPGPApi().generateKey(6).ed25519x25519Key("A <a@example.org>").build();
        byte[] enc = good.toCertificate().getEncoded();
        // The last bytes belong to the encryption subkey's binding signature.
        enc[enc.length - 5] ^= 1;
        assertThrows(KeyProblemException.class, () -> RecipientKey.parse(enc).checkUsable(false));
    }

    @Test
    void handlesLargeAndEmptyContent() throws Exception {
        RecipientKey key = RecipientKey.parse(TestKeys.resource("rfc9980-A.1.2-public.asc"));
        OpenPGPKey sec = TestKeys.secret(TestKeys.resource("rfc9980-A.1.1-private.asc"));
        byte[] big = new byte[3_000_001];
        Arrays.fill(big, (byte) 0xA7);
        for (byte[] data : List.of(big, new byte[0])) {
            assertArrayEquals(data, TestKeys.decrypt(sec, PgpEncryptor.encrypt(key, data, true)));
        }
    }
}
