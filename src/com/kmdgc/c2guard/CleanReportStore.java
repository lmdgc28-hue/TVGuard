package com.kmdgc.c2guard;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Bounded clean history, 24h/7d aggregates and redacted JSON export. Pure Java file storage. */
final class CleanReportStore {
    static final class Entry {
        long ts = System.currentTimeMillis();
        String stage = "A", backend = "adb", level = "L1_FULL";
        int targets, cleaned, killedProcs, failedCommands;
        long beforeAvailKb, afterAvailKb, beforeSwapKb, afterSwapKb;
        int expectedMb, freedPssMb;
        long costMs;
        boolean verifyOk = true;
        String failureReason = "";

        long availDeltaKb() { return afterAvailKb - beforeAvailKb; }

        /** Honest explanation code consumed by bilingual UI and JSON report. */
        String honestyCode() {
            if (!verifyOk) return "VERIFY_LIMITED";
            if (stage != null && stage.startsWith("C")) {
                if (failedCommands > 0 && availDeltaKb() <= 0) return "COMMAND_FAILED";
                return availDeltaKb() < 4L * 1024L ? "NO_EFFECT" : "RECLAIMED";
            }
            if (targets == 0) return "NO_TARGETS";
            if (failedCommands > 0 && cleaned == 0) return "COMMAND_FAILED";
            if (expectedMb > 0 && freedPssMb * 2 < expectedMb) return "BELOW_EXPECTED";
            if (cleaned == 0 && freedPssMb < 16) return "NO_EFFECT";
            return "RECLAIMED";
        }

        String toJson() {
            return JsonLite.object().put("ts", ts).put("stage", stage).put("backend", backend).put("level", level)
                    .put("targets", targets).put("cleanedPackages", cleaned).put("killedProcesses", killedProcs)
                    .put("failedCommands", failedCommands).put("beforeAvailKb", beforeAvailKb).put("afterAvailKb", afterAvailKb)
                    .put("availDeltaMiB", Math.round(availDeltaKb() / 1024.0)).put("beforeSwapKb", beforeSwapKb)
                    .put("afterSwapKb", afterSwapKb).put("expectedReleaseMiB", expectedMb).put("freedPssMiB", freedPssMb)
                    .put("costMs", costMs).put("verifyOk", verifyOk).put("honestyCode", honestyCode())
                    .put("failureReason", Redaction.redact(failureReason)).finish();
        }

        String toLine() {
            return ts + "\t" + clean(stage) + "\t" + clean(backend) + "\t" + clean(level) + "\t" + targets + "\t" + cleaned
                    + "\t" + killedProcs + "\t" + failedCommands + "\t" + beforeAvailKb + "\t" + afterAvailKb + "\t"
                    + beforeSwapKb + "\t" + afterSwapKb + "\t" + expectedMb + "\t" + freedPssMb + "\t" + costMs + "\t"
                    + (verifyOk ? 1 : 0) + "\t" + clean(Redaction.redact(failureReason)) + "\n";
        }

        static Entry fromLine(String line) {
            try {
                String[] p = line.split("\t", -1);
                if (p.length < 17) return null;
                Entry e = new Entry();
                e.ts = Long.parseLong(p[0]); e.stage = p[1]; e.backend = p[2]; e.level = p[3];
                e.targets = Integer.parseInt(p[4]); e.cleaned = Integer.parseInt(p[5]); e.killedProcs = Integer.parseInt(p[6]);
                e.failedCommands = Integer.parseInt(p[7]); e.beforeAvailKb = Long.parseLong(p[8]); e.afterAvailKb = Long.parseLong(p[9]);
                e.beforeSwapKb = Long.parseLong(p[10]); e.afterSwapKb = Long.parseLong(p[11]); e.expectedMb = Integer.parseInt(p[12]);
                e.freedPssMb = Integer.parseInt(p[13]); e.costMs = Long.parseLong(p[14]); e.verifyOk = "1".equals(p[15]);
                e.failureReason = p[16];
                return e;
            } catch (Exception ignored) { return null; }
        }

        private static String clean(String s) {
            if (s == null) return "";
            String t = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
            return t.length() > 180 ? t.substring(0, 180) : t;
        }
    }

    private final File file;

    CleanReportStore(File dir) { file = new File(dir, "clean_history.tsv"); }

    static int estimateReleaseMb(long cleanableKb) {
        long cleanMb = Math.max(0L, cleanableKb / 1024L);
        // PSS overlap with page cache and shared pages means not all candidate PSS becomes MemAvailable.
        return (int) Math.min(4096L, Math.max(0L, cleanMb * 45L / 100L));
    }

    synchronized void append(Entry e) {
        if (e == null) return;
        File lock = new File(file.getParentFile(), "clean_history.lock");
        try { CrossProcessLock.withLock(lock, () -> { appendUnlocked(e); return null; }); }
        catch (Exception ignored) { }
    }

    private void appendUnlocked(Entry e) {
        List<Entry> all = load(500);
        all.add(e);
        List<Entry> keep = all.subList(Math.max(0, all.size() - 240), all.size());
        StringBuilder sb = new StringBuilder(keep.size() * 150);
        for (Entry item : keep) sb.append(item.toLine());
        try {
            File parent = file.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) return;
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(file, false), StandardCharsets.UTF_8)) { w.write(sb.toString()); }
        } catch (Exception ignored) { }
    }

    synchronized List<Entry> load(int limit) {
        List<Entry> out = new ArrayList<>();
        if (!file.isFile()) return out;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                Entry e = Entry.fromLine(line); if (e != null) out.add(e);
                if (out.size() > 1000) out.remove(0);
            }
        } catch (Exception ignored) { }
        if (limit > 0 && out.size() > limit) return new ArrayList<>(out.subList(out.size() - limit, out.size()));
        return out;
    }

    Entry latest() { List<Entry> l = load(1); return l.isEmpty() ? null : l.get(0); }

    String trendJson(long windowMs, long now) {
        List<Entry> all = load(300);
        int n = 0, failedRuns = 0, failedCmds = 0, cleanPkgs = 0;
        long sumExpected = 0, sumFreed = 0, sumAvailDelta = 0;
        for (Entry e : all) {
            if (now - e.ts < 0 || now - e.ts > windowMs) continue;
            n++; cleanPkgs += e.cleaned; failedCmds += e.failedCommands;
            if ("RECLAIMED".equals(e.honestyCode()) == false) failedRuns++;
            sumExpected += e.expectedMb; sumFreed += e.freedPssMb; sumAvailDelta += e.availDeltaKb() / 1024L;
        }
        return JsonLite.object().put("runs", n).put("avgExpectedMiB", n == 0 ? 0 : sumExpected / n)
                .put("avgFreedPssMiB", n == 0 ? 0 : sumFreed / n).put("avgAvailDeltaMiB", n == 0 ? 0 : sumAvailDelta / n)
                .put("cleanedPackages", cleanPkgs).put("runsBelowExpectedOrLimited", failedRuns)
                .put("failedCommands", failedCmds).finish();
    }

    String exportJson() {
        long now = System.currentTimeMillis();
        Entry latest = latest();
        JsonLite a = JsonLite.array();
        List<Entry> recent = load(20);
        for (int i = recent.size() - 1; i >= 0; i--) a.add(recent.get(i).toJson());
        return JsonLite.object().put("schemaVersion", 1).put("generatedAt", now)
                .putRaw("latest", latest == null ? "null" : latest.toJson())
                .putRaw("trend24h", trendJson(24L * 3600000L, now)).putRaw("trend7d", trendJson(7L * 24L * 3600000L, now))
                .putRaw("recent", a.finish()).finish();
    }
}
