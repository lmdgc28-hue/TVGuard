package com.kmdgc.c2guard;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persistent app/config snapshots before disable or restriction, with reversible per-item plan. Pure Java. */
final class SnapshotStore {
    static final class Snap {
        String id, kind, target, priorValue, actor, op;
        long ts;
        boolean ok, restoreEvent;

        String toLine() {
            return clean(id) + "\t" + clean(kind) + "\t" + clean(target) + "\t" + clean(priorValue) + "\t"
                    + ts + "\t" + clean(actor) + "\t" + clean(op) + "\t" + (ok ? 1 : 0) + "\t" + (restoreEvent ? 1 : 0) + "\n";
        }
        static Snap fromLine(String line) {
            String[] p = line.split("\t", -1);
            if (p.length < 9) return null;
            try {
                Snap s = new Snap(); s.id = p[0]; s.kind = p[1]; s.target = p[2]; s.priorValue = p[3];
                s.ts = Long.parseLong(p[4]); s.actor = p[5]; s.op = p[6]; s.ok = "1".equals(p[7]); s.restoreEvent = "1".equals(p[8]);
                return s;
            } catch (Exception e) { return null; }
        }
        String toJson() {
            return JsonLite.object().put("id", id).put("kind", kind).put("target", target).put("priorValue", priorValue)
                    .put("ts", ts).put("actor", actor).put("op", op).put("ok", ok).put("restoreEvent", restoreEvent).finish();
        }
        private static String clean(String s) {
            if (s == null) return "";
            String t = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
            return t.length() > 160 ? t.substring(0, 160) : t;
        }
    }

    private final File file;
    SnapshotStore(File dir) { file = new File(dir, "state_snapshots.tsv"); }

    private File lockFile() { return new File(file.getParentFile(), "snapshots.lock"); }

    synchronized void record(Snap s) {
        if (s == null || s.kind == null || s.target == null) return;
        try { CrossProcessLock.withLock(lockFile(), () -> { recordUnlocked(s); return null; }); }
        catch (Exception ignored) { }
    }

    private void recordUnlocked(Snap s) {
        List<Snap> all = loadRaw();
        all.add(s);
        List<Snap> keep = all.subList(Math.max(0, all.size() - 600), all.size());
        StringBuilder sb = new StringBuilder();
        for (Snap item : keep) sb.append(item.toLine());
        try {
            File parent = file.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) return;
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(file, false), StandardCharsets.UTF_8)) { w.write(sb.toString()); }
        } catch (Exception ignored) { }
    }

    private List<Snap> loadRaw() {
        // Caller holds lock when mutating; reads without a lock tolerate partial last lines safely.
        List<Snap> out = new ArrayList<>();
        if (!file.isFile()) return out;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line; while ((line = br.readLine()) != null) { Snap s = Snap.fromLine(line); if (s != null) out.add(s); }
        } catch (Exception ignored) { }
        return out;
    }

    /** Latest successful non-restored state change per target, preserving restore order (newest first). */
    synchronized List<Snap> restorable() {
        Map<String, Snap> latest = new LinkedHashMap<>();
        for (Snap s : loadRaw()) {
            String key = s.kind + "|" + s.target;
            if (s.restoreEvent) { if (s.ok) latest.remove(key); }
            else if (s.ok) latest.put(key, s);
        }
        List<Snap> out = new ArrayList<>(latest.values());
        java.util.Collections.reverse(out);
        return out;
    }

    synchronized List<Snap> all(int max) {
        List<Snap> all = loadRaw();
        java.util.Collections.reverse(all);
        return all.subList(0, Math.min(max, all.size()));
    }

    String exportJson() {
        JsonLite arr = JsonLite.array();
        for (Snap s : all(300)) arr.add(s.toJson());
        return JsonLite.object().put("schemaVersion", 1).put("generatedAt", System.currentTimeMillis())
                .putRaw("snapshots", arr.finish()).finish();
    }
}
