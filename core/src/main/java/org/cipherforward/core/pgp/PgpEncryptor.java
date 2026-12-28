package org.cipherforward.core.pgp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

import org.bouncycastle.bcpg.AEADAlgorithmTags;
import org.bouncycastle.bcpg.CompressionAlgorithmTags;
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

/** Encrypts bytes to a {@link RecipientKey}, producing an ASCII-armored OpenPGP message. */
public final class PgpEncryptor {
    private PgpEncryptor() {
    }

    public static byte[] encrypt(RecipientKey recipient, byte[] plaintext, boolean requirePostQuantum)
        throws KeyProblemException {
        List<OpenPGPComponentKey> keys = recipient.encryptionKeys(requirePostQuantum);
        MessageEncryptionMechanism mechanism = chooseMechanism(recipient, keys);
        ByteArrayOutputStream out = new ByteArrayOutputStream(plaintext.length + plaintext.length / 2 + 4096);
        try {
            OpenPGPMessageGenerator gen = new OpenPGPMessageGenerator(RecipientKey.IMPL);
            for (OpenPGPComponentKey k : keys) {
                gen.addEncryptionCertificate(k);
            }
            gen.setArmored(true);
            gen.setCompressionNegotiator((g, policy) -> CompressionAlgorithmTags.UNCOMPRESSED);
            gen.setPublicKeyBasedEncryptionNegotiator(new OpenPGPEncryptionNegotiator() {
                @Override
                public MessageEncryptionMechanism negotiateEncryption(OpenPGPMessageGenerator configuration) {
                    return mechanism;
                }
            });
            try (OutputStream pgp = gen.open(out)) {
                pgp.write(plaintext);
            }
        } catch (PGPException | IOException | RuntimeException e) {
            throw new KeyProblemException("Encrypting to the recipient key failed.", e);
        }
        byte[] result = out.toByteArray();
        requireEncrypted(result, keys.size());
        return result;
    }

    /**
     * RFC 9580 authenticated encryption (SEIPD v2, OCB) when the key supports it, otherwise SEIPD v1.
     * AES-256 unless an older key explicitly omits it. GnuPG's non-standard OCB packet is never used.
     */
    private static MessageEncryptionMechanism chooseMechanism(RecipientKey recipient, List<OpenPGPComponentKey> keys) {
        boolean v2 = true;
        boolean aes256 = true;
        boolean pq = recipient.containsPostQuantumKey();
        for (OpenPGPComponentKey k : keys) {
            Features f = k.getFeatures();
            v2 &= k.getVersion() == 6 || (f != null && f.supportsSEIPDv2());
        }
        for (OpenPGPComponentKey k : keys) {
            aes256 &= pq || (v2 ? acceptsAes256Ocb(k) : acceptsAes256(k));
        }
        int cipher = aes256 ? SymmetricKeyAlgorithmTags.AES_256 : SymmetricKeyAlgorithmTags.AES_128;
        return v2
            ? MessageEncryptionMechanism.aead(cipher, AEADAlgorithmTags.OCB)
            : MessageEncryptionMechanism.integrityProtected(cipher);
    }

    private static boolean acceptsAes256Ocb(OpenPGPComponentKey k) {
        PreferredAEADCiphersuites prefs = k.getAEADCipherSuitePreferences();
        if (prefs == null) {
            return acceptsAes256(k);
        }
        // Compare ciphers only: OCB is mandatory for every RFC 9580 implementation.
        for (PreferredAEADCiphersuites.Combination c : prefs.getAlgorithms()) {
            if (c.getSymmetricAlgorithm() == SymmetricKeyAlgorithmTags.AES_256) {
                return true;
            }
        }
        return false;
    }

    private static boolean acceptsAes256(OpenPGPComponentKey k) {
        PreferredAlgorithms prefs = k.getSymmetricCipherPreferences();
        if (prefs == null) {
            return true;
        }
        for (int alg : prefs.getPreferences()) {
            if (alg == SymmetricKeyAlgorithmTags.AES_256) {
                return true;
            }
        }
        return false;
    }

    /**
     * Last line of defence. The library emits a plaintext message if it ends up without a recipient, so prove
     * that what we are about to send is an encrypted, integrity-protected message for the expected recipients.
     */
    private static void requireEncrypted(byte[] armored, int recipients) throws KeyProblemException {
        try {
            Object first = RecipientKey.IMPL
                .pgpObjectFactory(PGPUtil.getDecoderStream(new ByteArrayInputStream(armored))).nextObject();
            if (first instanceof PGPEncryptedDataList) {
                PGPEncryptedDataList list = (PGPEncryptedDataList) first;
                if (list.size() == recipients && list.get(0).isIntegrityProtected()) {
                    return;
                }
            }
        } catch (IOException | RuntimeException e) {
            throw new KeyProblemException("The encrypted result failed its self-check; nothing was sent.", e);
        }
        throw new KeyProblemException("The encrypted result failed its self-check; nothing was sent.");
    }
}
