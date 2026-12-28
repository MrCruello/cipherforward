package org.cipherforward.core.pgp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

import org.bouncycastle.bcpg.AEADAlgorithmTags;
import org.bouncycastle.bcpg.CompressionAlgorithmTags;
import org.bouncycastle.bcpg.SymmetricEncIntegrityPacket;
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags;
import org.bouncycastle.bcpg.sig.Features;
import org.bouncycastle.bcpg.sig.PreferredAEADCiphersuites;
import org.bouncycastle.bcpg.sig.PreferredAlgorithms;
import org.bouncycastle.openpgp.PGPEncryptedDataList;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPUtil;
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPComponentKey;
import org.bouncycastle.openpgp.api.OpenPGPEncryptionNegotiator;
import org.bouncycastle.openpgp.api.OpenPGPMessageGenerator;

/** Turns bytes into an ASCII-armored OpenPGP message that only the recipient can read. */
public final class PgpEncryptor {
    private static final int AES_128 = SymmetricKeyAlgorithmTags.AES_128;
    private static final int AES_256 = SymmetricKeyAlgorithmTags.AES_256;

    private PgpEncryptor() {
    }

    public static byte[] encrypt(RecipientKey recipient, byte[] plaintext, boolean requirePostQuantum)
        throws KeyProblemException {
        return encrypt(recipient, plaintext, requirePostQuantum, Encryption.MODERN);
    }

    public static byte[] encrypt(RecipientKey recipient, byte[] plaintext, boolean requirePostQuantum,
                                 Encryption encryption) throws KeyProblemException {
        List<OpenPGPComponentKey> targets = recipient.encryptionKeys(requirePostQuantum);
        boolean modern = encryption == Encryption.MODERN
            && targets.stream().allMatch(PgpEncryptor::readsSeipdV2);
        byte[] message;
        try {
            message = write(targets, mechanism(targets, modern), plaintext);
        } catch (PGPException | IOException | RuntimeException e) {
            throw new KeyProblemException("Encrypting to the recipient key failed.", e);
        }
        verify(message, targets.size(), modern ? 2 : 1);
        return message;
    }

    private static byte[] write(List<OpenPGPComponentKey> targets, MessageEncryptionMechanism mechanism,
                                byte[] plaintext) throws PGPException, IOException {
        OpenPGPMessageGenerator generator = new OpenPGPMessageGenerator(RecipientKey.IMPL);
        for (OpenPGPComponentKey k : targets) {
            generator.addEncryptionCertificate(k);
        }
        generator.setArmored(true);
        // Compressed size would reveal something about the content.
        generator.setCompressionNegotiator((g, policy) -> CompressionAlgorithmTags.UNCOMPRESSED);
        // The library's own choice includes GnuPG's non-standard OCB packet, which we never want.
        generator.setPublicKeyBasedEncryptionNegotiator(new OpenPGPEncryptionNegotiator() {
            @Override
            public MessageEncryptionMechanism negotiateEncryption(OpenPGPMessageGenerator g) {
                return mechanism;
            }
        });
        ByteArrayOutputStream out = new ByteArrayOutputStream(plaintext.length / 2 * 3 + 4096);
        try (OutputStream message = generator.open(out)) {
            message.write(plaintext);
        }
        return out.toByteArray();
    }

    private static MessageEncryptionMechanism mechanism(List<OpenPGPComponentKey> targets, boolean modern) {
        boolean aes256 = targets.stream().allMatch(k -> readsAes256(k, modern));
        int cipher = aes256 ? AES_256 : AES_128;
        return modern
            ? MessageEncryptionMechanism.aead(cipher, AEADAlgorithmTags.OCB)
            : MessageEncryptionMechanism.integrityProtected(cipher);
    }

    private static boolean readsSeipdV2(OpenPGPComponentKey k) {
        Features f = k.getFeatures();
        return k.getVersion() == 6 || (f != null && f.supportsSEIPDv2());
    }

    /** AES-256 unless the key's preferences explicitly leave it out. Post-quantum keys always read it. */
    private static boolean readsAes256(OpenPGPComponentKey k, boolean modern) {
        if (RecipientKey.isPostQuantum(k)) {
            return true;
        }
        PreferredAEADCiphersuites suites = modern ? k.getAEADCipherSuitePreferences() : null;
        if (suites != null) {
            // Only the cipher matters: every RFC 9580 program must support OCB.
            for (PreferredAEADCiphersuites.Combination c : suites.getAlgorithms()) {
                if (c.getSymmetricAlgorithm() == AES_256) {
                    return true;
                }
            }
            return false;
        }
        PreferredAlgorithms ciphers = k.getSymmetricCipherPreferences();
        if (ciphers == null) {
            return true;
        }
        for (int c : ciphers.getPreferences()) {
            if (c == AES_256) {
                return true;
            }
        }
        return false;
    }

    /**
     * Last line of defence: the library writes a plaintext message when it ends up without a recipient. Reads the
     * result back and refuses it unless it is encrypted as intended for the expected number of keys.
     */
    private static void verify(byte[] message, int recipients, int seipdVersion) throws KeyProblemException {
        try {
            Object first = RecipientKey.IMPL
                .pgpObjectFactory(PGPUtil.getDecoderStream(new ByteArrayInputStream(message))).nextObject();
            if (first instanceof PGPEncryptedDataList) {
                PGPEncryptedDataList list = (PGPEncryptedDataList) first;
                if (list.size() == recipients && list.getEncryptedData() instanceof SymmetricEncIntegrityPacket
                    && ((SymmetricEncIntegrityPacket) list.getEncryptedData()).getVersion() == seipdVersion) {
                    return;
                }
            }
        } catch (IOException | RuntimeException e) {
            throw new KeyProblemException("The encrypted result failed its self-check; nothing was sent.", e);
        }
        throw new KeyProblemException("The encrypted result failed its self-check; nothing was sent.");
    }
}
