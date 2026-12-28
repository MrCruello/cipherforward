package org.cipherforward.core.mail;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Properties;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.ForwardException.Kind;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.config.Settings.Security;

final class MailSessions {
    private MailSessions() {
    }

    static String protocol(String base, Security security) {
        return security == Security.TLS ? base + "s" : base;
    }

    static Session create(String base, Security security, Settings settings) throws ForwardException {
        String prefix = "mail." + protocol(base, security) + ".";
        Properties p = new Properties();
        p.setProperty(prefix + "connectiontimeout", "30000");
        p.setProperty(prefix + "timeout", "60000");
        p.setProperty(prefix + "writetimeout", "60000");
        p.setProperty(prefix + "ssl.checkserveridentity", "true");
        p.setProperty(prefix + "ssl.protocols", "TLSv1.3 TLSv1.2");
        if (security == Security.STARTTLS) {
            p.setProperty(prefix + "starttls.enable", "true");
            // Refuse to continue in plaintext if the server does not offer (or an attacker strips) STARTTLS.
            p.setProperty(prefix + "starttls.required", "true");
        }
        if (base.equals("smtp")) {
            p.setProperty(prefix + "auth", "true");
            p.setProperty(prefix + "from", settings.fromAddress);
            // Do not disclose this device's host name in the EHLO greeting.
            p.setProperty(prefix + "localhost", "[127.0.0.1]");
        } else {
            p.setProperty(prefix + "fetchsize", "524288");
            p.setProperty(prefix + "peek", "true");
        }
        if (!settings.caFile.trim().isEmpty()) {
            p.put(prefix + "ssl.socketFactory", factoryTrusting(settings.caFile.trim()));
        }
        return Session.getInstance(p);
    }

    /** Trusts the system's certificate authorities plus the certificates in a PEM file. */
    private static SSLSocketFactory factoryTrusting(String caFile) throws ForwardException {
        try (InputStream in = new FileInputStream(caFile)) {
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            int n = 0;
            for (Certificate c : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                ks.setCertificateEntry("extra" + n++, c);
            }
            if (n == 0) {
                throw new ForwardException(Kind.CONFIG, "The CA file contains no certificates: " + caFile);
            }
            for (X509Certificate c : trustManager(null).getAcceptedIssuers()) {
                ks.setCertificateEntry("system" + n++, c);
            }
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[] {trustManager(ks)}, null);
            return ctx.getSocketFactory();
        } catch (IOException | GeneralSecurityException e) {
            throw new ForwardException(Kind.CONFIG, "The CA file could not be read: " + caFile, e);
        }
    }

    private static X509TrustManager trustManager(KeyStore ks) throws GeneralSecurityException {
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(ks);
        for (TrustManager t : f.getTrustManagers()) {
            if (t instanceof X509TrustManager) {
                return (X509TrustManager) t;
            }
        }
        throw new GeneralSecurityException("No X.509 trust manager");
    }

    /** Classifies login and connection failures. */
    static ForwardException connectFailure(String server, MessagingException e) {
        if (e instanceof AuthenticationFailedException) {
            return new ForwardException(Kind.AUTH, "Login to " + server + " was rejected. Check the user name and "
                + "(app) password.", e);
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof javax.net.ssl.SSLException) {
                return new ForwardException(Kind.NETWORK, "No secure connection to " + server + ": "
                    + firstLine(t), e);
            }
        }
        return new ForwardException(Kind.NETWORK, "Cannot connect to " + server + ": " + firstLine(e), e);
    }

    static ForwardException network(String action, MessagingException e) {
        return new ForwardException(Kind.NETWORK, action + ": " + firstLine(e), e);
    }

    static String firstLine(Throwable t) {
        String m = t.getMessage();
        return m == null ? t.getClass().getSimpleName() : m.split("[\r\n;]", 2)[0];
    }
}
