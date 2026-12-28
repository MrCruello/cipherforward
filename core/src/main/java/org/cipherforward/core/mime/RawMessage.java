package org.cipherforward.core.mime;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import jakarta.mail.internet.MimeUtility;

/** A received message split into raw header fields and body, without altering a single byte of either. */
public final class RawMessage {
    private static final class Field {
        final String name;
        /** The complete field including name, folding and line ending, as ISO-8859-1 so bytes survive. */
        final String raw;

        Field(String name, String raw) {
            this.name = name;
            this.raw = raw;
        }
    }

    private final byte[] data;
    private final int bodyStart;
    private final List<Field> fields = new ArrayList<>();

    public RawMessage(byte[] data) {
        this.data = data;
        int pos = 0;
        String name = null;
        StringBuilder current = new StringBuilder();
        while (pos < data.length) {
            int end = pos;
            while (end < data.length && data[end] != '\n') {
                end++;
            }
            int next = Math.min(end + 1, data.length);
            String line = new String(data, pos, next - pos, StandardCharsets.ISO_8859_1);
            boolean continuation = line.charAt(0) == ' ' || line.charAt(0) == '\t';
            if (line.equals("\r\n") || line.equals("\n")) {
                pos = next;
                break;
            }
            if (continuation && name != null) {
                current.append(line);
            } else {
                flush(name, current);
                name = null;
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).trim().matches("[!-~&&[^:]]+")) {
                    name = line.substring(0, colon).trim();
                    current.append(line);
                } else if (!line.startsWith("From ") && !line.startsWith(">From ")) {
                    // Not a header line (nor an mbox marker): the body starts here without a separator.
                    break;
                }
            }
            pos = next;
        }
        flush(name, current);
        this.bodyStart = pos;
    }

    private void flush(String name, StringBuilder current) {
        if (name != null) {
            fields.add(new Field(name, current.toString()));
        }
        current.setLength(0);
    }

    public byte[] data() {
        return data;
    }

    public int bodyStart() {
        return bodyStart;
    }

    /** All values of a header, unfolded but not decoded. */
    public List<String> headers(String name) {
        List<String> values = new ArrayList<>();
        for (Field f : fields) {
            if (f.name.equalsIgnoreCase(name)) {
                values.add(f.raw.substring(f.raw.indexOf(':') + 1).replaceAll("\r?\n(?=[ \t])", "").trim());
            }
        }
        return values;
    }

    /** First value of a header with RFC 2047 words decoded and control characters removed, or "". */
    public String decodedHeader(String name) {
        List<String> values = headers(name);
        if (values.isEmpty()) {
            return "";
        }
        String raw = values.get(0);
        // Raw 8-bit headers are nowadays UTF-8 (RFC 6532).
        String utf8 = new String(raw.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        String text = utf8.indexOf('\uFFFD') >= 0 ? raw : utf8;
        try {
            text = MimeUtility.decodeText(text);
        } catch (UnsupportedEncodingException | RuntimeException e) {
            // Unknown charset: show the undecoded text rather than failing the message.
        }
        return text.replaceAll("\\p{Cntrl}+", " ").trim();
    }

    /** The raw Content-* fields, each CRLF- or LF-terminated as received. */
    String rawContentHeaders() {
        StringBuilder sb = new StringBuilder();
        for (Field f : fields) {
            if (f.name.toLowerCase(Locale.ROOT).startsWith("content-")) {
                sb.append(f.raw);
                if (!f.raw.endsWith("\n")) {
                    sb.append("\r\n");
                }
            }
        }
        return sb.toString();
    }
}
