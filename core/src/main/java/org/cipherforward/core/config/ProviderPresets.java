package org.cipherforward.core.config;

import java.util.Locale;

import org.cipherforward.core.config.Settings.Security;

/** Server names for common mail providers, chosen from the e-mail address. */
public final class ProviderPresets {
    private ProviderPresets() {
    }

    /**
     * Fills in the server fields if the provider is known.
     *
     * @return advice to show the user, or null if the provider is unknown
     */
    public static String apply(String email, Settings s) {
        String domain = email.substring(email.indexOf('@') + 1).trim().toLowerCase(Locale.ROOT);
        switch (domain) {
            case "gmail.com":
            case "googlemail.com":
                servers(s, "imap.gmail.com", "smtp.gmail.com", 465, Security.TLS);
                return "Gmail needs an app password: turn on 2-Step Verification in your Google Account, then "
                    + "create one at myaccount.google.com/apppasswords.";
            case "fastmail.com":
            case "fastmail.fm":
                servers(s, "imap.fastmail.com", "smtp.fastmail.com", 465, Security.TLS);
                return "Fastmail needs an app password, created under Settings > Privacy & Security.";
            case "yahoo.com":
            case "ymail.com":
                servers(s, "imap.mail.yahoo.com", "smtp.mail.yahoo.com", 465, Security.TLS);
                return "Yahoo needs an app password, created under Account security.";
            case "icloud.com":
            case "me.com":
            case "mac.com":
                servers(s, "imap.mail.me.com", "smtp.mail.me.com", 587, Security.STARTTLS);
                return "iCloud needs an app-specific password, created at account.apple.com.";
            case "aol.com":
                servers(s, "imap.aol.com", "smtp.aol.com", 465, Security.TLS);
                return "AOL needs an app password, created under Account security.";
            case "gmx.de":
            case "gmx.net":
            case "gmx.at":
            case "gmx.ch":
                servers(s, "imap.gmx.net", "mail.gmx.net", 465, Security.TLS);
                return "First allow POP3 and IMAP access in the GMX web settings, under E-Mail empfangen.";
            case "web.de":
                servers(s, "imap.web.de", "smtp.web.de", 465, Security.TLS);
                return "First allow POP3 and IMAP access in the WEB.DE web settings, under E-Mail empfangen.";
            case "gmx.com":
                servers(s, "imap.gmx.com", "mail.gmx.com", 465, Security.TLS);
                return "Turn on IMAP access in the GMX web settings first.";
            case "outlook.com":
            case "hotmail.com":
            case "live.com":
            case "msn.com":
                return "Microsoft accounts are not supported: Microsoft no longer accepts passwords for IMAP.";
            default:
                return null;
        }
    }

    private static void servers(Settings s, String imap, String smtp, int smtpPort, Security smtpSecurity) {
        s.imapHost = imap;
        s.imapPort = 993;
        s.imapSecurity = Security.TLS;
        s.smtpHost = smtp;
        s.smtpPort = smtpPort;
        s.smtpSecurity = smtpSecurity;
    }
}
