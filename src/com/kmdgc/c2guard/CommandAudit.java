package com.kmdgc.c2guard;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Append-only bounded JSONL command audit with redaction and rotation. */
final class CommandAudit {
    static final long MAX_FILE_BYTES = 128 * 1024L;
    static final int MAX_FILES = 4;

    static final class Entry {
        final long ts = System.currentTimeMillis();
        final String backend, capability, summary, commandDigest;
        final long timeoutMs;
        final int maxRetries, attempt, exitCode;
        final long durationMs;
        final boolean timedOut;
        final CommandTypes.ErrorClass errorClass;
        final String reason;

        Entry(String backend, String capability, String summary, long timeoutMs, int maxRetries,
              int attempt, int exitCode, long durationMs, boolean timedOut,
              CommandTypes.ErrorClass errorClass, String reason) {
            this.backend = backend; this.capability = capability; this.summary = Redaction.redact(summary);
            this.commandDigest = Redaction.hashToken(summary);
            this.timeoutMs = timeoutMs; this.maxRetries = maxRetries; this.attempt = attempt;
            this.exitCode = exitCode; this.durationMs = durationMs; this.timedOut = timedOut;
            this.errorClass = errorClass == null ? CommandTypes.ErrorClass.NONE : errorClass;
            this.reason = Redaction.redact(reason == null ? "" : reason);
        }

        String toJson() {
            return JsonLite.object().put("ts", ts).put("backend", backend).put("capability", capability)
                    .put("cmd", summary).put("cmdHash", commandDigest).put("timeoutMs", timeoutMs)
                    .put("maxRetries", maxRetries).put("attempt", attempt).put("exitCode", exitCode)
                    .put("durationMs", durationMs).put("timedOut", timedOut).put("errorClass", errorClass.name())
                    .put("reason", reason).finish();
        }
    }

    private final File dir;
    private final long maxBytes;
    private final int maxFiles;

    CommandAudit(File directory) { this(directory, MAX_FILE_BYTES, MAX_FILES); }
    CommandAudit(File directory, long maxBytes, int maxFiles) {
        this.dir = directory; this.maxBytes = Math.max(2048L, maxBytes); this.maxFiles = Math.max(1, maxFiles);
    }

    synchronized void record(Entry e) {
        if (e == null) return;
        try {
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return;
            CrossProcessLock.withLock(new File(dir, "audit.lock"), () -> { writeEntryUnlocked(e); return null; });
        } catch (Exception ignored) { }
    }

    private void writeEntryUnlocked(Entry e) {
        try {
            File current = file(0);
            String line = e.toJson() + "\n";
            if (current.length() + line.getBytes(StandardCharsets.UTF_8).length > maxBytes) rotate();
            try (Writer w = new OutputStreamWriter(new FileOutputStream(current, true), StandardCharsets.UTF_8)) {
                w.write(line);
            }
        } catch (Exception ignored) { }
    }

    private File file(int index) { return index == 0 ? new File(dir, "audit.jsonl") : new File(dir, "audit." + index + ".jsonl"); }

    private void rotate() throws IOException {
        File oldest = file(maxFiles - 1);
        if (oldest.exists() && !oldest.delete() && oldest.exists()) throw new IOException("cannot rotate oldest audit");
        for (int i = maxFiles - 2; i >= 0; i--) {
            File from = file(i), to = file(i + 1);
            if (from.exists() && !from.renameTo(to)) {
                try (FileInputStream in = new FileInputStream(from); FileOutputStream out = new FileOutputStream(to)) {
                    byte[] b = new byte[4096]; int n;
                    while ((n = in.read(b)) != -1) out.write(b, 0, n);
                }
                from.delete();
            }
        }
    }

    synchronized String recentJsonl(int maxLines) {
        int limit = Math.max(1, Math.min(500, maxLines));
        List<String> all = new ArrayList<>();
        for (int i = maxFiles - 1; i >= 0; i--) {
            File f = file(i);
            if (!f.isFile()) continue;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    all.add(line);
                    if (all.size() > 2000) all.remove(0);
                }
            } catch (IOException | SecurityException ignored) { }
        }
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, all.size() - limit);
        int bytes = 0;
        for (int i = from; i < all.size(); i++) {
            String safe = Redaction.redact(all.get(i));
            bytes += safe.length();
            if (bytes > 180000) break;
            sb.append(safe).append('\n');
        }
        return sb.toString();
    }

    private static String readTail(File f, int maxBytes) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            long len = f.length(), skip = Math.max(0L, len - maxBytes);
            long left = skip; while (left > 0) { long s = in.skip(left); if (s <= 0) { if (in.read() < 0) break; s = 1; } left -= s; }
            StringBuilder b = new StringBuilder((int) Math.min(len - skip, 200000));
            byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) != -1) b.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            return b.toString();
        }
    }

    synchronized String recentJsonlBounded(int maxLines) {
        int limit = Math.max(1, Math.min(500, maxLines));
        List<String> lines = new ArrayList<>();
        for (int i = maxFiles - 1; i >= 0; i--) {
            File f = file(i); if (!f.isFile()) continue;
            try {
                String content = readTail(f, (int) MAX_FILE_BYTES + 2048);
                for (String s : content.split("\n")) if (!s.trim().isEmpty()) lines.add(s);
            } catch (Exception ignored) { }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, lines.size() - limit); i < lines.size(); i++) sb.append(Redaction.redact(lines.get(i))).append('\n');
        return sb.toString();
    }
}
