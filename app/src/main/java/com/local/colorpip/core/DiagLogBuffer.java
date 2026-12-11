package com.local.colorpip.core;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Lightweight thread-safe circular ring buffer recording recent ColorPiP runtime milestones
 * for rootless diagnostic log export.
 */
public final class DiagLogBuffer {

    private static final int CAPACITY = 64;
    private static final String[] ENTRIES = new String[CAPACITY];
    private static int nextIndex;
    private static int count;

    private DiagLogBuffer() {}

    public static synchronized void record(String tag, String message) {
        if (message == null) {
            return;
        }
        String prefix = (tag != null && !tag.isEmpty()) ? (tag + " ") : "";
        String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date());
        ENTRIES[nextIndex] = ts + " " + prefix + message;
        nextIndex = (nextIndex + 1) % CAPACITY;
        if (count < CAPACITY) {
            count++;
        }
    }

    public static synchronized String dump() {
        if (count == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(count * 80);
        int start = (nextIndex - count + CAPACITY) % CAPACITY;
        for (int i = 0; i < count; i++) {
            String line = ENTRIES[(start + i) % CAPACITY];
            if (line != null) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(line);
            }
        }
        return sb.toString();
    }
}
