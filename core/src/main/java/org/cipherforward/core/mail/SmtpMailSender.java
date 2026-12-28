package org.cipherforward.core.mail;

import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.util.SharedByteArrayInputStream;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.ForwardException.Kind;
import org.cipherforward.core.config.Settings;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.eclipse.angus.mail.smtp.SMTPTransport;

public final class SmtpMailSender implements MailSender {
    private final Settings settings;
    private final Credentials credentials;
    private Session session;
    private volatile SMTPTransport transport;

    public SmtpMailSender(Settings settings, Credentials credentials) {
        this.settings = settings;
        this.credentials = credentials;
    }

    @Override
    public void connect() throws ForwardException {
        SMTPTransport t = transport;
        if (t != null && t.isConnected()) {
            return;
        }
        close();
        try {
            session = MailSessions.create("smtp", settings.smtpSecurity, settings);
            t = (SMTPTransport) session.getTransport(MailSessions.protocol("smtp", settings.smtpSecurity));
            t.connect(settings.smtpHost, settings.smtpPort, settings.effectiveSmtpUser(), credentials.smtpPassword);
            transport = t;
        } catch (MessagingException e) {
            throw MailSessions.connectFailure(settings.smtpHost, e);
        }
    }

    @Override
    public void send(byte[] message) throws ForwardException {
        connect();
        try {
            MimeMessage m = new MimeMessage(session, new SharedByteArrayInputStream(message));
            transport.sendMessage(m, new Address[] {new InternetAddress(settings.destination)});
        } catch (MessagingException e) {
            ForwardException f = classify(e);
            close();
            throw f;
        }
    }

    static ForwardException classify(MessagingException e) {
        int code = -1;
        boolean aboutAddress = false;
        // The specific reason is nested via getNextException().
        for (Exception x = e; x instanceof MessagingException; x = ((MessagingException) x).getNextException()) {
            if (x instanceof SMTPAddressFailedException) {
                code = ((SMTPAddressFailedException) x).getReturnCode();
                aboutAddress = true;
            } else if (x instanceof SMTPSenderFailedException) {
                code = ((SMTPSenderFailedException) x).getReturnCode();
                aboutAddress = true;
            } else if (x instanceof SMTPSendFailedException && code < 0) {
                code = ((SMTPSendFailedException) x).getReturnCode();
            }
        }
        String reason = "The outgoing server refused the message (code " + code + ").";
        if (code >= 500 && code <= 599) {
            // 552 is "message too large", also when reported early in reply to MAIL FROM.
            boolean config = (aboutAddress && code != 552) || code == 530 || code == 535;
            return config
                ? new ForwardException(Kind.CONFIG, "The outgoing server refused the sender or destination address "
                    + "(code " + code + ").", e)
                : new ForwardException(Kind.MESSAGE, reason, e);
        }
        if (code >= 400 && code <= 499) {
            return new ForwardException(Kind.TRANSIENT, reason, e);
        }
        return MailSessions.network("Sending failed", e);
    }

    @Override
    public void close() {
        SMTPTransport t = transport;
        transport = null;
        if (t != null) {
            try {
                t.close();
            } catch (MessagingException | RuntimeException e) {
                // Nothing left to release.
            }
        }
    }
}
