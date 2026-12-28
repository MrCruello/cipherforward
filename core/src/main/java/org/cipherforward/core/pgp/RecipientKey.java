package org.cipherforward.core.pgp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import org.bouncycastle.bcpg.PublicKeyAlgorithmTags;
import org.bouncycastle.bcpg.PublicKeyUtils;
import org.bouncycastle.openpgp.api.OpenPGPCertificate;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPComponentKey;
import org.bouncycastle.openpgp.api.OpenPGPImplementation;
import org.bouncycastle.openpgp.api.OpenPGPKeyReader;
import org.bouncycastle.openpgp.api.bc.BcOpenPGPImplementation;

/** An OpenPGP public key (v4 or v6, classical or post-quantum) that mail is encrypted to. */
public final class RecipientKey {
    // Bouncy Castle's lightweight implementation: needs no JCA provider, so it behaves the same on
    // Android, whose built-in "BC" provider is a cut-down version.
    static final OpenPGPImplementation IMPL = new BcOpenPGPImplementation();

    private final OpenPGPCertificate cert;

    private RecipientKey(OpenPGPCertificate cert) {
        this.cert = cert;
    }

    public static RecipientKey parse(String armored) throws KeyProblemException {
        return parse(armored == null ? new byte[0] : armored.getBytes(StandardCharsets.UTF_8));
    }

    /** Reads one armored or binary public key. Secret keys and multi-key files are refused. */
    public static RecipientKey parse(byte[] data) throws KeyProblemException {
        byte[] input = data;
        String text = new String(data, StandardCharsets.ISO_8859_1);
        int armorStart = text.indexOf("-----BEGIN PGP");
        if (text.trim().isEmpty()) {
            throw new KeyProblemException("No key was provided.");
        }
        if (text.contains("-----BEGIN PGP PRIVATE KEY")) {
            throw secretKeyRefused();
        }
        if (armorStart > 0) {
            // Tolerate text pasted before the key block.
            input = text.substring(armorStart).getBytes(StandardCharsets.ISO_8859_1);
        }
        List<OpenPGPCertificate> certs;
        try {
            certs = new OpenPGPKeyReader(IMPL).parseKeysOrCertificates(input);
        } catch (IOException | RuntimeException e) {
            throw new KeyProblemException("This is not a readable OpenPGP public key.", e);
        }
        if (certs.isEmpty()) {
            throw new KeyProblemException("No OpenPGP public key was found.");
        }
        for (OpenPGPCertificate c : certs) {
            if (c.isSecretKey()) {
                throw secretKeyRefused();
            }
        }
        if (certs.size() > 1) {
            throw new KeyProblemException("This contains " + certs.size() + " keys. Provide exactly one.");
        }
        return new RecipientKey(certs.get(0));
    }

    private static KeyProblemException secretKeyRefused() {
        return new KeyProblemException(
            "This is a private key. Only the recipient's public key belongs here; keep the private key on the "
                + "device that reads the mail.");
    }

    /** Throws with a readable reason unless this key can be encrypted to right now. */
    public void checkUsable(boolean requirePostQuantum) throws KeyProblemException {
        encryptionKeys(requirePostQuantum);
    }

    /**
     * Selects the subkeys to encrypt to. If any valid post-quantum subkey exists, only post-quantum subkeys
     * are used: also encrypting the session key to a classical subkey would let a quantum attacker in.
     */
    List<OpenPGPComponentKey> encryptionKeys(boolean requirePostQuantum) throws KeyProblemException {
        List<OpenPGPComponentKey> valid = validEncryptionKeys();
        if (valid.isEmpty()) {
            throw new KeyProblemException(whyUnusable());
        }
        List<OpenPGPComponentKey> pq = new ArrayList<>();
        for (OpenPGPComponentKey k : valid) {
            if (isPostQuantumEncryption(k.getAlgorithm())) {
                pq.add(k);
            }
        }
        if (!pq.isEmpty()) {
            return pq;
        }
        if (requirePostQuantum) {
            throw new KeyProblemException(
                "This key has no post-quantum encryption subkey, but the settings require one.");
        }
        return valid;
    }

    private List<OpenPGPComponentKey> validEncryptionKeys() {
        List<OpenPGPComponentKey> result = new ArrayList<>();
        try {
            for (OpenPGPComponentKey k : cert.getEncryptionKeys(new Date())) {
                if (IMPL.policy().isAcceptablePublicKey(k.getPGPPublicKey())) {
                    result.add(k);
                }
            }
        } catch (RuntimeException e) {
            // Broken self-signatures must read as "unusable", never as "usable".
            return Collections.emptyList();
        }
        return result;
    }

    private String whyUnusable() {
        try {
            if (cert.getRevocation() != null) {
                return "This key has been revoked.";
            }
            Date expires = cert.getExpirationTime();
            if (expires != null && expires.before(new Date())) {
                return "This key expired on " + expires + ".";
            }
        } catch (RuntimeException e) {
            return "This key's signatures could not be verified.";
        }
        return "This key has no valid subkey for encryption (it may be expired, revoked, too weak or sign-only).";
    }

    public boolean isPostQuantum() {
        for (OpenPGPComponentKey k : validEncryptionKeys()) {
            if (isPostQuantumEncryption(k.getAlgorithm())) {
                return true;
            }
        }
        return false;
    }

    public int version() {
        return cert.getPrimaryKey().getVersion();
    }

    /** Upper-case hex in groups of four. */
    public String fingerprint() {
        StringBuilder sb = new StringBuilder();
        byte[] fp = cert.getFingerprint();
        for (int i = 0; i < fp.length; i++) {
            if (i > 0 && i % 2 == 0) {
                sb.append(' ');
            }
            sb.append(String.format(Locale.ROOT, "%02X", fp[i]));
        }
        return sb.toString();
    }

    public List<String> userIds() {
        List<String> ids = new ArrayList<>();
        for (OpenPGPCertificate.OpenPGPUserId id : cert.getAllUserIds()) {
            ids.add(id.getUserId());
        }
        return ids;
    }

    /** Expiry of the key as a whole, or null if it does not expire. */
    public Date expires() {
        try {
            return cert.getExpirationTime();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public String armored() throws KeyProblemException {
        try {
            return cert.toAsciiArmoredString();
        } catch (IOException e) {
            throw new KeyProblemException("The key could not be saved.", e);
        }
    }

    /** Multi-line summary for confirmation screens. */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        for (String id : userIds()) {
            sb.append(id).append('\n');
        }
        sb.append("Fingerprint: ").append(fingerprint()).append('\n');
        sb.append("OpenPGP version: ").append(version()).append('\n');
        sb.append("Signing algorithm: ").append(algorithmName(cert.getPrimaryKey().getAlgorithm())).append('\n');
        try {
            List<OpenPGPComponentKey> keys = encryptionKeys(false);
            sb.append("Encrypts with: ");
            for (int i = 0; i < keys.size(); i++) {
                sb.append(i > 0 ? ", " : "").append(algorithmName(keys.get(i).getAlgorithm()));
            }
            sb.append('\n');
        } catch (KeyProblemException e) {
            sb.append("Cannot be used: ").append(e.getMessage()).append('\n');
        }
        sb.append("Expires: ").append(expires() == null ? "never" : expires().toString()).append('\n');
        sb.append("Post-quantum: ").append(isPostQuantum() ? "yes" : "no");
        return sb.toString();
    }

    static boolean isPostQuantumEncryption(int algorithm) {
        return algorithm == PublicKeyAlgorithmTags.MLKEM768_X25519
            || algorithm == PublicKeyAlgorithmTags.MLKEM1024_X448;
    }

    boolean containsPostQuantumKey() {
        for (OpenPGPComponentKey k : cert.getKeys()) {
            if (PublicKeyUtils.isPQCAlgorithm(k.getAlgorithm())) {
                return true;
            }
        }
        return false;
    }

    static String algorithmName(int algorithm) {
        switch (algorithm) {
            case PublicKeyAlgorithmTags.RSA_GENERAL:
            case PublicKeyAlgorithmTags.RSA_ENCRYPT:
            case PublicKeyAlgorithmTags.RSA_SIGN: return "RSA";
            case PublicKeyAlgorithmTags.DSA: return "DSA";
            case PublicKeyAlgorithmTags.ECDH: return "ECDH";
            case PublicKeyAlgorithmTags.ECDSA: return "ECDSA";
            case PublicKeyAlgorithmTags.EDDSA_LEGACY: return "EdDSA (legacy)";
            case PublicKeyAlgorithmTags.X25519: return "X25519";
            case PublicKeyAlgorithmTags.X448: return "X448";
            case PublicKeyAlgorithmTags.Ed25519: return "Ed25519";
            case PublicKeyAlgorithmTags.Ed448: return "Ed448";
            case PublicKeyAlgorithmTags.MLDSA65_Ed25519: return "ML-DSA-65+Ed25519";
            case PublicKeyAlgorithmTags.MLDSA87_Ed448: return "ML-DSA-87+Ed448";
            case PublicKeyAlgorithmTags.SLHDSA_SHAKE_128s: return "SLH-DSA-SHAKE-128s";
            case PublicKeyAlgorithmTags.SLHDSA_SHAKE_128f: return "SLH-DSA-SHAKE-128f";
            case PublicKeyAlgorithmTags.SLHDSA_SHAKE_256s: return "SLH-DSA-SHAKE-256s";
            case PublicKeyAlgorithmTags.MLKEM768_X25519: return "ML-KEM-768+X25519";
            case PublicKeyAlgorithmTags.MLKEM1024_X448: return "ML-KEM-1024+X448";
            default: return "algorithm " + algorithm;
        }
    }
}
