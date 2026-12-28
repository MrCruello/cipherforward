package org.cipherforward.core.pgp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import org.bouncycastle.bcpg.PublicKeyAlgorithmTags;
import org.bouncycastle.openpgp.api.OpenPGPCertificate;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPComponentKey;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPUserId;
import org.bouncycastle.openpgp.api.OpenPGPImplementation;
import org.bouncycastle.openpgp.api.OpenPGPKeyReader;
import org.bouncycastle.openpgp.api.bc.BcOpenPGPImplementation;

/** The one public key that mail is encrypted to: OpenPGP v4 or v6, classical or post-quantum. */
public final class RecipientKey {
    /** What the names in the key say about an e-mail address. */
    public enum Owner { SAME_ADDRESS, OTHER_ADDRESS, NOT_NAMED }

    /** The lightweight variant needs no security provider, so Android's reduced built-in one does not matter. */
    static final OpenPGPImplementation IMPL = new BcOpenPGPImplementation();

    private static final String ARMOR = "-----BEGIN PGP";

    private final OpenPGPCertificate certificate;

    private RecipientKey(OpenPGPCertificate certificate) {
        this.certificate = certificate;
    }

    // ---- Reading

    public static RecipientKey parse(String text) throws KeyProblemException {
        return parse(text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    /** Reads exactly one public key, armored (also with text around it) or binary. Private keys are refused. */
    public static RecipientKey parse(byte[] data) throws KeyProblemException {
        String text = new String(data, StandardCharsets.ISO_8859_1);
        if (text.trim().isEmpty()) {
            throw new KeyProblemException("No key was provided.");
        }
        if (text.contains(ARMOR + " PRIVATE KEY")) {
            throw privateKey();
        }
        int start = Math.max(0, text.indexOf(ARMOR));
        List<OpenPGPCertificate> found;
        try {
            found = new OpenPGPKeyReader(IMPL)
                .parseKeysOrCertificates(text.substring(start).getBytes(StandardCharsets.ISO_8859_1));
        } catch (IOException | RuntimeException e) {
            throw new KeyProblemException("This is not a readable OpenPGP public key.", e);
        }
        if (found.stream().anyMatch(OpenPGPCertificate::isSecretKey)) {
            throw privateKey();
        }
        switch (found.size()) {
            case 0: throw new KeyProblemException("No OpenPGP public key was found.");
            case 1: return new RecipientKey(found.get(0));
            default: throw new KeyProblemException("This contains " + found.size() + " keys. Provide exactly one.");
        }
    }

    private static KeyProblemException privateKey() {
        return new KeyProblemException("This is a private key. Only the recipient's public key belongs here; keep the "
            + "private key on the device that reads the mail.");
    }

    public String armored() throws KeyProblemException {
        try {
            return certificate.toAsciiArmoredString();
        } catch (IOException e) {
            throw new KeyProblemException("The key could not be saved.", e);
        }
    }

    // ---- Choosing what to encrypt to

    /** Throws with a readable reason unless mail can be encrypted to this key right now. */
    public void checkUsable(boolean requirePostQuantum) throws KeyProblemException {
        encryptionKeys(requirePostQuantum);
    }

    /**
     * The subkeys to encrypt to. If there is a post-quantum one, classical ones are left out: whoever breaks the
     * weakest copy of the session key can read the message.
     */
    List<OpenPGPComponentKey> encryptionKeys(boolean requirePostQuantum) throws KeyProblemException {
        List<OpenPGPComponentKey> valid = validKeys();
        if (valid.isEmpty()) {
            throw new KeyProblemException(whyUnusable());
        }
        List<OpenPGPComponentKey> strong =
            valid.stream().filter(RecipientKey::isPostQuantum).collect(Collectors.toList());
        if (strong.isEmpty() && requirePostQuantum) {
            throw new KeyProblemException("This key has no post-quantum encryption subkey, but the settings require "
                + "one.");
        }
        return strong.isEmpty() ? valid : strong;
    }

    private List<OpenPGPComponentKey> validKeys() {
        try {
            return certificate.getEncryptionKeys(new Date()).stream()
                .filter(k -> IMPL.policy().isAcceptablePublicKey(k.getPGPPublicKey()))
                .collect(Collectors.toList());
        } catch (RuntimeException e) {
            // Signatures that cannot be checked must never make a key look valid.
            return Collections.emptyList();
        }
    }

    private String whyUnusable() {
        try {
            if (certificate.getRevocation() != null) {
                return "This key has been revoked.";
            }
            Date end = certificate.getExpirationTime();
            if (end != null && end.before(new Date())) {
                return "This key expired on " + end + ".";
            }
        } catch (RuntimeException e) {
            return "This key's signatures could not be verified.";
        }
        return "This key has no valid subkey for encryption (it may be expired, revoked, too weak or sign-only).";
    }

    static boolean isPostQuantum(OpenPGPComponentKey k) {
        return k.getAlgorithm() == PublicKeyAlgorithmTags.MLKEM768_X25519
            || k.getAlgorithm() == PublicKeyAlgorithmTags.MLKEM1024_X448;
    }

    // ---- Describing

    public boolean isPostQuantum() {
        return validKeys().stream().anyMatch(RecipientKey::isPostQuantum);
    }

    public int version() {
        return certificate.getPrimaryKey().getVersion();
    }

    /** Upper-case hexadecimal in groups of four. */
    public String fingerprint() {
        StringBuilder sb = new StringBuilder();
        for (byte b : certificate.getFingerprint()) {
            sb.append(sb.length() % 5 == 4 ? " " : "").append(String.format(Locale.ROOT, "%02X", b));
        }
        return sb.toString();
    }

    public List<String> userIds() {
        return certificate.getAllUserIds().stream().map(OpenPGPUserId::getUserId).collect(Collectors.toList());
    }

    /**
     * Compares an address with the names in the key. The names are only a hint, but a key for another address is the
     * usual reason why the recipient cannot decrypt.
     */
    public Owner ownerIs(String address) {
        Owner result = Owner.NOT_NAMED;
        for (String id : userIds()) {
            int open = id.lastIndexOf('<');
            int close = id.lastIndexOf('>');
            String named = open >= 0 && close > open ? id.substring(open + 1, close) : id;
            if (named.indexOf('@') > 0) {
                if (plain(named).equals(plain(address))) {
                    return Owner.SAME_ADDRESS;
                }
                result = Owner.OTHER_ADDRESS;
            }
        }
        return result;
    }

    /** Lower case and without a "+tag", which mail services deliver to the same mailbox. */
    private static String plain(String address) {
        return address.trim().toLowerCase(Locale.ROOT).replaceFirst("(?<=.)\\+[^@]*(?=@)", "");
    }

    /** Several lines for the user to check before trusting the key. */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        userIds().forEach(id -> sb.append(id).append('\n'));
        sb.append("Fingerprint: ").append(fingerprint()).append('\n');
        sb.append("OpenPGP version: ").append(version()).append('\n');
        sb.append("Signing algorithm: ").append(name(certificate.getPrimaryKey())).append('\n');
        try {
            sb.append("Encrypts with: ").append(encryptionKeys(false).stream().map(RecipientKey::name)
                .collect(Collectors.joining(", "))).append('\n');
        } catch (KeyProblemException e) {
            sb.append("Cannot be used: ").append(e.getMessage()).append('\n');
        }
        sb.append("Expires: ").append(expiry()).append('\n');
        return sb.append("Post-quantum: ").append(isPostQuantum() ? "yes" : "no").toString();
    }

    private String expiry() {
        try {
            Date end = certificate.getExpirationTime();
            return end == null ? "never" : end.toString();
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    private static String name(OpenPGPComponentKey k) {
        switch (k.getAlgorithm()) {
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
            default: return "algorithm " + k.getAlgorithm();
        }
    }
}
