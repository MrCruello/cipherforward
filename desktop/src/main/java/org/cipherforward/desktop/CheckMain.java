package org.cipherforward.desktop;

import java.io.File;
import java.io.IOException;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import com.formdev.flatlaf.FlatLightLaf;
import org.cipherforward.core.config.Profile;

/** Opens only the setup pages, to find out which format the recipient can read. */
public final class CheckMain {
    private CheckMain() {
    }

    public static void main(String[] args) {
        File dir = args.length == 2 && args[0].equals("--data-dir") ? new File(args[1]) : Main.defaultDataDir();
        SwingUtilities.invokeLater(() -> {
            FlatLightLaf.setup();
            try {
                new SetupWindow(new Profile(dir, new DesktopSecrets(dir))).open();
            } catch (IOException e) {
                JOptionPane.showMessageDialog(null, e.getMessage(), "CipherForward", JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
        });
    }
}
