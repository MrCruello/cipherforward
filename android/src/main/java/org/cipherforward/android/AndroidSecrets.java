package org.cipherforward.android;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import org.cipherforward.core.config.SecretStore;

/** Encrypts passwords with a key that cannot leave this device's Android Keystore. */
final class AndroidSecrets implements SecretStore {
    private static final String ALIAS = "passwords";
    private static final int IV_BYTES = 12;

    private final File dir;

    AndroidSecrets(File dir) {
        this.dir = dir;
    }

    private static SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey existing = (SecretKey) ks.getKey(ALIAS, null);
        if (existing != null) {
            return existing;
        }
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        // No unlock requirement: forwarding has to work while the phone is locked.
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
        return g.generateKey();
    }

    @Override
    public synchronized String load(String name) throws IOException {
        File f = new File(dir, "secret-" + name);
        if (!f.exists() || f.length() == 0) {
            return "";
        }
        byte[] data = Files.readAllBytes(f.toPath());
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, data, 0, IV_BYTES));
            c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(data, IV_BYTES, data.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("The saved password can no longer be read. Enter it again.", e);
        }
    }

    @Override
    public synchronized void save(String name, String secret) throws IOException {
        byte[] data = new byte[0];
        if (!secret.isEmpty()) {
            try {
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, key());
                c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
                byte[] encrypted = c.doFinal(secret.getBytes(StandardCharsets.UTF_8));
                data = Arrays.copyOf(c.getIV(), IV_BYTES + encrypted.length);
                System.arraycopy(encrypted, 0, data, IV_BYTES, encrypted.length);
            } catch (GeneralSecurityException e) {
                throw new IOException("The password could not be stored securely.", e);
            }
        }
        Files.write(new File(dir, "secret-" + name).toPath(), data);
    }
}
