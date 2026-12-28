package org.cipherforward.core.engine;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** A short, bounded history shown to the user. */
public final class ActivityLog {
    private static final int KEEP = 300;

    private final File file;
    private final List<String> lines = new ArrayList<>();

    public ActivityLog(File file) {
        this.file = file;
        try {
            if (file.exists()) {
                lines.addAll(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            // History is a convenience; start with an empty one.
        }
    }

    public synchronized void add(EngineListener.Level level, String text) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date()) + "  "
            + (level == EngineListener.Level.INFO ? "" : level + ": ") + text.replaceAll("\\p{Cntrl}+", " ");
        lines.add(line);
        try {
            if (lines.size() > KEEP * 2) {
                lines.subList(0, lines.size() - KEEP).clear();
                Files.write(file.toPath(), lines, StandardCharsets.UTF_8);
            } else {
                Files.write(file.toPath(), Collections.singletonList(line), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (IOException e) {
            // A full disk must not stop forwarding.
        }
    }

    /** Newest first. */
    public synchronized List<String> recent() {
        List<String> copy = new ArrayList<>(lines.subList(Math.max(0, lines.size() - KEEP), lines.size()));
        Collections.reverse(copy);
        return copy;
    }
}
