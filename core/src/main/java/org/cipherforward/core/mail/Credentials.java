package org.cipherforward.core.mail;

/** Mailbox passwords, held only in memory. */
public final class Credentials {
    public final String imapPassword;
    public final String smtpPassword;

    /** @param smtpPassword blank or null to use the IMAP password */
    public Credentials(String imapPassword, String smtpPassword) {
        this.imapPassword = imapPassword == null ? "" : imapPassword;
        this.smtpPassword = smtpPassword == null || smtpPassword.isEmpty() ? this.imapPassword : smtpPassword;
    }

    @Override
    public String toString() {
        return "Credentials[hidden]";
    }
}
