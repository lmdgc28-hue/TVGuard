package com.kmdgc.c2guard;

import java.util.IdentityHashMap;
import java.util.Locale;

/** Bounded crash text. Exception messages and file paths are deliberately omitted. */
final class DiagnosticText {
    static final int MAX_CHARS = 24000;

    static String crash(Throwable error, String id, long time, String version,
                        String process, String thread, String device, String recentEvents) {
        StringBuilder out = new StringBuilder(2048);
        out.append("schemaVersion=1\neventId=").append(id)
                .append("\ntimeMillis=").append(time)
                .append("\nversion=").append(version)
                .append("\nprocess=").append(process)
                .append("\nthread=").append(thread)
                .append("\ndevice=").append(device)
                .append("\nrecentEvents=").append(recentEvents).append('\n');
        IdentityHashMap<Throwable, Boolean> visited = new IdentityHashMap<>();
        int frames = 0;
        for (Throwable t = error; t != null && visited.size() < 4 && !visited.containsKey(t); t = t.getCause()) {
            visited.put(t, Boolean.TRUE);
            out.append("exception=").append(t.getClass().getName()).append('\n');
            for (StackTraceElement frame : t.getStackTrace()) {
                if (++frames > 60 || out.length() >= MAX_CHARS - 300) break;
                out.append("  at ").append(frame.getClassName()).append('.')
                        .append(frame.getMethodName()).append(':')
                        .append(String.format(Locale.US, "%d", frame.getLineNumber())).append('\n');
            }
        }
        if (out.length() > MAX_CHARS) out.setLength(MAX_CHARS);
        return out.toString();
    }

    private DiagnosticText() {}
}
