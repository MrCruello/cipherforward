package org.cipherforward.core.engine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Stands between the app and the test server and changes what the server says, to imitate other servers. */
final class ImapFilter implements AutoCloseable {
    /** What the app sent, without its login. */
    final List<String> commands = new CopyOnWriteArrayList<>();
    private final SSLServerSocket listening;
    private final SSLContext tls;
    private final int serverPort;
    private final UnaryOperator<String> change;

    /** @param change gets every line of the server that is not part of a message; null as its result drops the line */
    ImapFilter(File keystore, int serverPort, UnaryOperator<String> change) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keystore)) {
            ks.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        tls = SSLContext.getInstance("TLS");
        tls.init(kmf.getKeyManagers(), new TrustManager[] {new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) { }
            @Override public void checkServerTrusted(X509Certificate[] c, String a) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        this.serverPort = serverPort;
        this.change = change;
        listening = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket(0);
        start(this::accept);
    }

    int port() {
        return listening.getLocalPort();
    }

    private interface Work {
        void run() throws IOException;
    }

    private static void start(Work w) {
        Thread t = new Thread(() -> {
            try {
                w.run();
            } catch (IOException e) {
                // closed
            }
        }, "imap-filter");
        t.setDaemon(true);
        t.start();
    }

    private void accept() throws IOException {
        while (true) {
            Socket app = listening.accept();
            Socket server = tls.getSocketFactory().createSocket("localhost", serverPort);
            start(() -> copy(app, server, line -> {
                if (!line.contains("LOGIN") && !line.contains("AUTHENTICATE")) {
                    commands.add(line.trim());
                }
                return line;
            }));
            start(() -> copy(server, app, change));
        }
    }

    private static void copy(Socket from, Socket to, UnaryOperator<String> change) throws IOException {
        try (from; to) {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                for (int i = 0; i < n; i++) {
                    line.write(buf[i]);
                    if (buf[i] == '\n') {
                        String s = change.apply(line.toString(StandardCharsets.ISO_8859_1));
                        if (s != null) {
                            out.write(s.getBytes(StandardCharsets.ISO_8859_1));
                        }
                        line.reset();
                    }
                }
                out.flush();
            }
        }
    }

    @Override
    public void close() throws IOException {
        listening.close();
    }
}
