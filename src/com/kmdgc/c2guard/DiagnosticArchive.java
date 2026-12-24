package com.kmdgc.c2guard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Pure-Java bounded ZIP builder used by DiagnosticExporter and JVM tests. */
final class DiagnosticArchive {
    static final class Entry {
        final String name;
        final byte[] data;
        Entry(String name, String text) {
            String safe = sanitize(name);
            this.name = safe;
            this.data = Redaction.redact(text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        }
        Entry(String name, byte[] raw) { this.name = sanitize(name); this.data = raw == null ? new byte[0] : raw; }

        /**
         * For machine-generated JSON/JSONL whose string fields were already redacted before serialization
         * (JsonLite / JsonObject builders). Running free-text regexes over serialized JSON breaks numbers
         * and JSON structure, so structured entries bypass whole-document regex redaction.
         */
        static Entry structuredJson(String name, String text) {
            return new Entry(name, (text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
        }
    }

    static String sanitize(String name) {
        String n = name == null ? "entry.txt" : name.replace('\\', '/').replace("..", "_");
        while (n.startsWith("/")) n = n.substring(1);
        if (n.length() == 0) n = "entry.txt";
        return n.length() > 120 ? n.substring(0, 120) : n;
    }

    static void writeZip(OutputStream out, List<Entry> entries) throws IOException {
        if (out == null) throw new IOException("null output stream");
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            int total = 0;
            for (Entry e : entries) {
                if (e == null || e.data.length > 512 * 1024 || total + e.data.length > 3 * 1024 * 1024) continue;
                total += e.data.length;
                zip.putNextEntry(new ZipEntry(sanitize(e.name)));
                zip.write(e.data);
                zip.closeEntry();
            }
        }
    }

    static byte[] toZipBytes(List<Entry> entries) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(65536);
        writeZip(b, entries);
        return b.toByteArray();
    }

    private DiagnosticArchive() {}
}
