package org.cipherforward.core.mime;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import jakarta.mail.internet.MimeUtility;

/** A received message as header fields and body. Works on positions in the original bytes, which never change. */
public final class RawMessage {
    private static final class Field {
        final String name;
        /** The whole field with name, folding and line ending. ISO-8859-1 maps every byte to one character. */
        String raw;

        Field(String name, String raw) {
            this.name = name;
            this.raw = raw;
        }

        String value() {
            return raw.substring(raw.indexOf(':') + 1).replaceAll("\r?\n(?=[ \t])", "").trim();
        }
    }

    private final byte[] data;
    private final List<Field> fields = new ArrayList<>();
    private final int bodyStart;

    public RawMessage(byte[] data) {
        this.data = data;
        this.bodyStart = readHeader();
    }

    /** Fills {@link #fields} and returns where the body starts. Accepts CRLF and LF, and damaged headers. */
    private int readHeader() {
        Field last = null;
        for (int start = 0; start < data.length; ) {
            int end = endOfLine(start);
            String line = new String(data, start, end - start, StandardCharsets.ISO_8859_1);
            if (line.equals("\r\n") || line.equals("\n")) {
                return end;
            }
            String name = fieldName(line);
            if (last != null && (line.charAt(0) == ' ' || line.charAt(0) == '\t')) {
                last.raw += line;
            } else if (name != null) {
                last = new Field(name, line);
                fields.add(last);
            } else if (line.startsWith("From ") || line.startsWith(">From ")) {
                // A mailbox file's separator line, left behind by some servers.
                last = null;
            } else {
                // Not a header line: the body begins without the empty line.
                return start;
            }
            start = end;
        }
        return data.length;
    }

    private int endOfLine(int from) {
        int i = from;
        while (i < data.length && data[i] != '\n') {
            i++;
        }
        return Math.min(i + 1, data.length);
    }

    private static String fieldName(String line) {
        int colon = line.indexOf(':');
        String name = colon > 0 ? line.substring(0, colon).trim() : "";
        return name.matches("[!-~]+") ? name : null;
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
                values.add(f.value());
            }
        }
        return values;
    }

    /** Unencoded non-ASCII text is UTF-8 today (RFC 6532). */
    static String unicode(String raw) {
        String utf8 = new String(raw.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        return utf8.indexOf('\uFFFD') < 0 ? utf8 : raw;
    }

    /** The first value of a header as readable text on one line, or "" if it is missing. */
    public String decodedHeader(String name) {
        List<String> values = headers(name);
        if (values.isEmpty()) {
            return "";
        }
        String text = unicode(values.get(0));
        try {
            text = MimeUtility.decodeText(text);
        } catch (UnsupportedEncodingException | RuntimeException e) {
            // An unknown character set is no reason to lose the message; show the text as it is.
        }
        return text.replaceAll("\\p{Cntrl}+", " ").trim();
    }

    /** The untouched Content-* fields, which describe the body. */
    String rawContentHeaders() {
        StringBuilder sb = new StringBuilder();
        for (Field f : fields) {
            if (f.name.toLowerCase(Locale.ROOT).startsWith("content-")) {
                sb.append(f.raw).append(f.raw.endsWith("\n") ? "" : "\r\n");
            }
        }
        return sb.toString();
    }
}
