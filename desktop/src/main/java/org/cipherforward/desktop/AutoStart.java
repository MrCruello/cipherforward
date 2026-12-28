package org.cipherforward.desktop;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.WinReg;

/** "Start with Windows", for the current user only. */
final class AutoStart {
    private static final String RUN = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    private static final String NAME = "CipherForward";

    private AutoStart() {
    }

    /** Path of the .exe, or null when started as a plain JAR. */
    private static String launcher() {
        // The first is set by the portable launcher, the second by the installed version.
        String path = System.getProperty("cipherforward.exe", System.getProperty("jpackage.app-path"));
        return path == null || path.isEmpty() ? null : path;
    }

    static boolean available() {
        return Platform.isWindows() && launcher() != null;
    }

    static boolean enabled() {
        return available() && Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN, NAME);
    }

    static void set(boolean on) {
        if (on) {
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, RUN, NAME,
                "\"" + launcher() + "\" --minimized");
        } else if (enabled()) {
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, RUN, NAME);
        }
    }
}
