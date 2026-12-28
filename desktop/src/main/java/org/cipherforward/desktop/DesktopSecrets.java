package org.cipherforward.desktop;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Crypt32Util;
import org.cipherforward.core.config.SecretStore;

/**
 * On Windows, passwords are encrypted with DPAPI, so only the same Windows account can read them. Elsewhere they
 * are kept in files only the owner can read.
 */
final class DesktopSecrets implements SecretStore {
    private final File dir;

    DesktopSecrets(File dir) {
        this.dir = dir;
    }

    private Path path(String name) {
        return new File(dir, "secret-" + name).toPath();
    }

    @Override
    public String load(String name) throws IOException {
        if (!Files.exists(path(name))) {
            return "";
        }
        byte[] data = Files.readAllBytes(path(name));
        if (data.length > 0 && Platform.isWindows()) {
            try {
                data = Crypt32Util.cryptUnprotectData(data);
            } catch (RuntimeException e) {
                throw new IOException("The saved password belongs to a different Windows account. Enter it again.", e);
            }
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    @Override
    public void save(String name, String secret) throws IOException {
        byte[] data = secret.getBytes(StandardCharsets.UTF_8);
        Path file = path(name);
        if (Platform.isWindows()) {
            Files.write(file, data.length == 0 ? data : Crypt32Util.cryptProtectData(data));
            return;
        }
        // Create with the right permissions from the start, not afterwards.
        try {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (FileAlreadyExistsException e) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
        Files.write(file, data);
    }
}
