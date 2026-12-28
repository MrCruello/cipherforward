package org.cipherforward.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.bouncycastle.openpgp.PGPEncryptedDataList;
import org.bouncycastle.openpgp.PGPUtil;
import org.bouncycastle.openpgp.api.OpenPGPKey;
import org.bouncycastle.openpgp.api.OpenPGPMessageInputStream;
import org.bouncycastle.openpgp.api.OpenPGPMessageProcessor;
import org.bouncycastle.openpgp.api.bc.BcOpenPGPApi;
import org.bouncycastle.openpgp.api.bc.BcOpenPGPImplementation;

/** Decryption and key helpers. Only tests ever handle secret keys. */
public final class TestKeys {
    private TestKeys() {
    }

    public static String resource(String name) throws IOException {
        try (InputStream in = TestKeys.class.getResourceAsStream("/vectors/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    public static OpenPGPKey secret(String armored) throws IOException {
        return new BcOpenPGPApi().readKeyOrCertificate().parseKey(armored);
    }

    public static byte[] decrypt(OpenPGPKey key, byte[] message) throws Exception {
        OpenPGPMessageInputStream in = new OpenPGPMessageProcessor(new BcOpenPGPImplementation())
            .addDecryptionKey(key).process(new ByteArrayInputStream(message));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        in.transferTo(out);
        in.close();
        return out.toByteArray();
    }

    public static PGPEncryptedDataList packets(byte[] armored) throws IOException {
        return (PGPEncryptedDataList) new BcOpenPGPImplementation()
            .pgpObjectFactory(PGPUtil.getDecoderStream(new ByteArrayInputStream(armored))).nextObject();
    }
}
