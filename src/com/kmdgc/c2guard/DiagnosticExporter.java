package com.kmdgc.c2guard;

import android.app.ActivityManager;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.util.DisplayMetrics;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Extended unified diagnostic exporter. Retains original crash/device/prefs entries and redaction. */
final class DiagnosticExporter {
    static final class ExportOutcome {
        boolean ok, fallbackToPrivate;
        Uri uri;
        File file;
        String pathHint = "", error = "";
    }

    static volatile ExportOutcome lastOutcome = new ExportOutcome();

    static void write(Context context, Uri destination) {
        ExportOutcome out = new ExportOutcome();
        lastOutcome = out;
        List<DiagnosticArchive.Entry> entries;
        try { entries = buildEntries(context); }
        catch (Throwable t) {
            out.error = "build_failed:" + t.getClass().getSimpleName();
            // Even if an optional collector fails, export minimal crash/device bundle rather than crashing.
            entries = minimalEntries(context);
        }
        if (destination != null) {
            try (OutputStream stream = context.getContentResolver().openOutputStream(destination, "w")) {
                if (stream == null) throw new IOException("null output stream");
                DiagnosticArchive.writeZip(stream, entries);
                out.ok = true; out.uri = destination; out.pathHint = String.valueOf(destination.getLastPathSegment());
                return;
            } catch (Throwable t) {
                out.error = "destination_unwritable:" + t.getClass().getSimpleName();
            }
        }
        // Graceful fallback: app-specific external storage first, then internal filesDir; never crashes UI.
        File[] candidates = { context.getExternalFilesDir("diagnostics"), new File(context.getFilesDir(), "diagnostics/exported") };
        for (File dir : candidates) {
            try {
                if (dir == null) continue;
                if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) continue;
                File file = new File(dir, "TVGuard-diagnostics-" + System.currentTimeMillis() + ".zip");
                try (OutputStream stream = new FileOutputStream(file)) { DiagnosticArchive.writeZip(stream, entries); }
                out.ok = true; out.fallbackToPrivate = true; out.file = file; out.pathHint = file.getAbsolutePath();
                return;
            } catch (Throwable t) { out.error += ";fallback:" + t.getClass().getSimpleName(); }
        }
    }

    static List<DiagnosticArchive.Entry> buildEntries(Context context) throws Exception {
        Context app = context.getApplicationContext();
        File diagDir = new File(app.getFilesDir(), "diagnostics");
        File uiDir = new File(diagDir, "ui");
        CleanReportStore reports = new CleanReportStore(diagDir);
        SnapshotStore snapshots = new SnapshotStore(diagDir);
        CommandAudit audit = new CommandAudit(diagDir);
        List<DiagnosticArchive.Entry> list = new ArrayList<>();
        for (File file : CrashJournal.records(app)) {
            try { list.add(new DiagnosticArchive.Entry("crash/" + file.getName(), CrashJournal.read(file))); }
            catch (java.io.FileNotFoundException ignored) { }
        }
        list.add(DiagnosticArchive.Entry.structuredJson("device.json", deviceJson(app)));
        list.add(DiagnosticArchive.Entry.structuredJson("prefs_redacted.json", prefsJson(app)));

        // Main process prepares fresh shell-backed artifacts in diagnostics/ui before export (never touches su from :ui).
        String logTxt = readFresh(new File(uiDir, "export_logcat.txt"), 180000L);
        String logSum = readFresh(new File(uiDir, "export_syslogs_summary.json"), 180000L);
        String capsJson = readFreshCaps(new File(uiDir, "status.json"), 180000L);
        list.add(new DiagnosticArchive.Entry("logcat.txt", logTxt != null ? logTxt : "# logcat snapshot unavailable before export deadline\n"));
        list.add(DiagnosticArchive.Entry.structuredJson("system_log_summary.json", logSum != null ? logSum : "{\"unavailable\":true}"));
        list.add(DiagnosticArchive.Entry.structuredJson("backend_capabilities.json", capsJson != null ? capsJson :
                JsonLite.object().put("schemaVersion", 1).put("note", "main_process_snapshot_unavailable").finish()));
        list.add(DiagnosticArchive.Entry.structuredJson("audit.jsonl", audit.recentJsonlBounded(220)));
        list.add(DiagnosticArchive.Entry.structuredJson("clean_report.json", reports.exportJson()));
        list.add(DiagnosticArchive.Entry.structuredJson("snapshots.json", snapshots.exportJson()));
        list.add(new DiagnosticArchive.Entry("watchdog_events.txt", WatchdogStore.exportText(app)));
        String net = SystemInsights.lastNetworkSummaryJson(app);
        list.add(DiagnosticArchive.Entry.structuredJson("network_health_last.json", net == null || net.isEmpty() ? "{}" : net));
        list.add(new DiagnosticArchive.Entry("README.txt",
                "TVGuard unified diagnostics\nschemaVersion=2\n"
                        + "crash/: TVGuard's own bounded crash records (exception messages and source paths omitted).\n"
                        + "device.json, prefs_redacted.json: non-identifying device and feature-toggle summary.\n"
                        + "logcat.txt: bounded lines for TVGuard tags and FATAL EXCEPTION, ANR in, lowmemorykiller, am_kill only.\n"
                        + "system_log_summary.json: system event counts and whether lines occurred within 2 minutes after last clean (separate from crash/).\n"
                        + "backend_capabilities.json: ADB L1/L2/L3 and Root capability matrix, switch state and fallback state.\n"
                        + "audit.jsonl, clean_report.json, watchdog_events.txt: redacted command audit, clean before/after and recovery history.\n"
                        + "snapshots.json: TVGuard-recorded state snapshots used for rollback.\n"
                        + "network_health_last.json: latency/loss/jitter metrics only (no SSID or IP).\n"
                        + "Redaction: serial, Android ID, MAC, IP, SSID, accounts and personal user paths are removed or SHA-256 tagged.\n"));
        return list;
    }

    private static String readFresh(File f, long maxAgeMs) {
        try {
            if (f == null || !f.isFile() || System.currentTimeMillis() - f.lastModified() > maxAgeMs) return null;
            byte[] b = new byte[(int) Math.min(524288L, f.length())];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int n = in.read(b);
                return n > 0 ? new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8) : null;
            }
        } catch (Throwable ignored) { return null; }
    }

    private static String readFreshCaps(File statusFile, long maxAgeMs) {
        String s = readFresh(statusFile, maxAgeMs);
        if (s == null) return null;
        try { return new JSONObject(s).optString("capsJson", null); } catch (Throwable ignored) { return null; }
    }

    private static List<DiagnosticArchive.Entry> minimalEntries(Context app) {
        List<DiagnosticArchive.Entry> list = new ArrayList<>();
        for (File file : CrashJournal.records(app)) try { list.add(new DiagnosticArchive.Entry("crash/" + file.getName(), CrashJournal.read(file))); } catch (Exception ignored) {}
        try { list.add(DiagnosticArchive.Entry.structuredJson("device.json", deviceJson(app))); } catch (Exception ignored) {}
        list.add(new DiagnosticArchive.Entry("README.txt", "TVGuard minimal diagnostic export after collector failure. crash/ and device.json retained.\n"));
        return list;
    }

    private static String deviceJson(Context app) throws Exception {
        JSONObject d = new JSONObject();
        d.put("schemaVersion", 1); d.put("appVersion", CrashJournal.appVersion(app));
        d.put("manufacturer", Build.MANUFACTURER); d.put("model", Build.MODEL); d.put("api", Build.VERSION.SDK_INT);
        d.put("abis", new JSONArray(Arrays.asList(Build.SUPPORTED_ABIS)));
        DisplayMetrics dm = app.getResources().getDisplayMetrics();
        d.put("widthPx", dm.widthPixels); d.put("heightPx", dm.heightPixels); d.put("densityDpi", dm.densityDpi);
        ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo(); am.getMemoryInfo(info);
            d.put("totalMemoryBytes", info.totalMem); d.put("lowMemoryDevice", am.isLowRamDevice());
        }
        return d.toString(2);
    }

    private static String prefsJson(Context app) {
        android.content.SharedPreferences old = DiagnosticPanel.preferences(app);
        android.content.SharedPreferences flags = app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE);
        JsonLite j = JsonLite.object().put("schemaVersion", 1)
                .put("showTrends", old.getBoolean("trends", true))
                .put("showAppUsage", old.getBoolean("usage", false))
                .put("showIntroduction", old.getBoolean("intro", true));
        for (FeatureFlags.Flag f : FeatureFlags.ALL) j.put(f.key, FeatureFlags.get(app, f.key));
        return j.finish();
    }

    private DiagnosticExporter() {}
}
