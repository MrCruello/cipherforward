package org.cipherforward.core;

import java.nio.file.Files;
import java.nio.file.Path;

import org.cipherforward.core.pgp.Encryption;
import org.cipherforward.core.pgp.PgpEncryptor;
import org.cipherforward.core.pgp.RecipientKey;

/** Command line used by interop/run.sh: encrypts a file so that other OpenPGP programs can decrypt it. */
public final class InteropTool {
    public static void main(String[] a) throws Exception {
        for (int i = 0; i + 2 < a.length; i += 3) {
            RecipientKey key = RecipientKey.parse(Files.readAllBytes(Path.of(a[i])));
            byte[] plain = Files.readAllBytes(Path.of(a[i + 1]));
            Files.write(Path.of(a[i + 2]), PgpEncryptor.encrypt(key, plain, false));
            Files.write(Path.of(a[i + 2] + ".compatible"),
                PgpEncryptor.encrypt(key, plain, false, Encryption.COMPATIBLE));
        }
    }
}
