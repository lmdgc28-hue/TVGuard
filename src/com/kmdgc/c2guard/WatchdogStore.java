package com.kmdgc.c2guard;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Bounded watchdog and maintenance event journal. */
final class WatchdogStore {
    private static final class Row {
        long ts; String event, detail; boolean restart;
        String line() {
            String d = detail == null ? "" : Redaction.redact(detail).replace('\t', ' ').replace('\n', ' ');
            if (d.length() > 180) d = d.substring(0, 180);
            return ts + "\t" + event + "\t" + (restart ? 1 : 0) + "\t" + d + "\n";
        }
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "diagnostics/watchdog_events.tsv"); }

    static synchronized void recordEvent(Context c, String event, String detail, boolean restart) {
        try { CrossProcessLock.withLock(new File(c.getFilesDir(), "diagnostics/watchdog.lock"),
                () -> { recordEventUnlocked(c, event, detail, restart); return null; }); }
        catch (Exception ignored) {}
    }

    private static void recordEventUnlocked(Context c, String event, String detail, boolean restart) {
        File f = file(c); File dir = f.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return;
        Row r = new Row(); r.ts = System.currentTimeMillis(); r.event = event; r.detail = detail; r.restart = restart;
        StringBuilder sb = new StringBuilder();
        List<String> lines = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line; while ((line = br.readLine()) != null) { lines.add(line); if (lines.size() > 220) lines.remove(0); }
        } catch (Exception ignored) {}
        lines.add(r.line().trim());
        for (String s : lines) sb.append(s).append('\n');
        try { CrossProcessLock.atomicWrite(f, sb.toString()); }
        catch (Exception ignored) {}
    }

    static synchronized int recentRestarts(Context c, long windowMs) {
        long cutoff = System.currentTimeMillis() - windowMs; int n = 0;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file(c)), StandardCharsets.UTF_8))) {
            String line; while ((line = br.readLine()) != null) {
                String[] p = line.split("\t");
                if (p.length >= 3 && "1".equals(p[2]) && Long.parseLong(p[0]) >= cutoff) n++;
            }
        } catch (Exception ignored) {}
        return n;
    }

    static synchronized long[] recentRestartTimes(Context c) {
        List<Long> ts = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file(c)), StandardCharsets.UTF_8))) {
            String line; while ((line = br.readLine()) != null) {
                String[] p = line.split("\t");
                if (p.length >= 3 && "1".equals(p[2])) ts.add(Long.parseLong(p[0]));
            }
        } catch (Exception ignored) {}
        long[] out = new long[ts.size()];
        for (int i = 0; i < out.length; i++) out[i] = ts.get(i);
        return out;
    }

    static synchronized String exportText(Context c) {
        StringBuilder sb = new StringBuilder("# Watchdog/maintenance events (no TV restart, only app service recovery)\n");
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file(c)), StandardCharsets.UTF_8))) {
            String line; while ((line = br.readLine()) != null) sb.append(Redaction.redact(line)).append('\n');
        } catch (Exception ignored) {}
        return sb.toString();
    }
}
