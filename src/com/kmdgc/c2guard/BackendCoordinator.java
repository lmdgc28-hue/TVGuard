package com.kmdgc.c2guard;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/** Per-process coordinator; cross-process state (read-only, Root switch, fallback visibility) lives in SharedPreferences. */
final class BackendCoordinator {
    private static BackendCoordinator instance;
    static synchronized BackendCoordinator get(Context ctx) { return get(ctx, null); }
    static synchronized BackendCoordinator get(Context ctx, ShizukuBridge bridge) {
        if (instance == null) instance = new BackendCoordinator(ctx.getApplicationContext(), bridge);
        else if (bridge != null) instance.adb.setShizuku(bridge);
        return instance;
    }

    final Context app;
    final CommandAudit audit;
    final AdbBackend adb;
    final RootBackend root;
    final BackendSelector selector;
    final CleanReportStore cleanReports;
    final SnapshotStore snapshots;
    private final SharedPreferences flags, state;

    private BackendCoordinator(Context context, ShizukuBridge bridge) {
        app = context.getApplicationContext();
        File dir = new File(app.getFilesDir(), "diagnostics");
        audit = new CommandAudit(dir);
        cleanReports = new CleanReportStore(dir);
        snapshots = new SnapshotStore(dir);
        flags = app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE);
        state = app.getSharedPreferences("tvguard_backend_state", Context.MODE_PRIVATE);
        ShizukuBridge s = bridge != null ? bridge : new ShizukuBridge();
        adb = new AdbBackend(app, s, audit);
        root = new RootBackend(app, audit);
        selector = new BackendSelector(adb, root, (req, r) -> audit.record(new CommandAudit.Entry(
                "selector", req == null ? "unknown" : req.op.capability, req == null ? "unknown" : CommandPolicy.displaySummary(req),
                req == null ? 0 : req.timeoutMs, req == null ? 0 : req.retries, r.attempts, r.code, r.durationMs, r.timedOut, r.errorClass, r.detail)));
        syncState();
    }

    void syncState() {
        boolean ro = FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY);
        selector.setRootEnabled(FeatureFlags.get(app, FeatureFlags.ROOT_ENABLED));
        selector.setRootFallbackEnabled(FeatureFlags.get(app, FeatureFlags.ROOT_FALLBACK));
        selector.setReadOnlyMode(ro);
        if (ro != state.getBoolean("read_only_mode", false)) state.edit().putBoolean("read_only_mode", ro).apply();
    }

    void setRootMasterEnabled(boolean enabled) {
        FeatureFlags.set(app, FeatureFlags.ROOT_ENABLED, enabled);
        syncState();
    }

    CommandTypes.CmdResult executeRecovery(CommandTypes.CommandRequest req) {
        syncState();
        return selector.executeRecovery(req);
    }

    CommandTypes.CmdResult execute(CommandTypes.CommandRequest req) {
        syncState();
        CommandTypes.CmdResult r = selector.execute(req);
        SharedPreferences.Editor ed = state.edit();
        if (r.fallbackFrom != null || selector.lastUsedFallback()) {
            String why = selector.lastFallbackReason();
            ed.putBoolean("fb_active", true).putString("fb_reason", Redaction.redact(why)).putLong("fb_at", System.currentTimeMillis());
            if (why != null && why.length() > 0) ed.putString("fb_last_reason", Redaction.redact(why)).putLong("fb_last_at", System.currentTimeMillis());
        } else ed.putBoolean("fb_active", false);
        ed.apply();
        return r;
    }

    boolean isReadOnly() { syncState(); return selector.isReadOnlyMode(); }
    void setReadOnly(boolean ro) { FeatureFlags.set(app, FeatureFlags.READ_ONLY_KEY, ro); syncState(); }

    void exitReadOnlyAndResume() {
        setReadOnly(false);
        app.getSharedPreferences("shield_guard_cfg", Context.MODE_PRIVATE).edit().putBoolean("paused", false).apply();
        FeatureFlags.set(app, "auto_paused_override", false);
    }

    void clearSimulationIfAny() { adb.clearSimulation(); }

    void clearFallbackNow() {
        selector.clearFallback("user_dismissed_fallback");
        state.edit().putBoolean("fb_active", false).apply();
    }

    String fallbackBanner() {
        syncState();
        boolean active = state.getBoolean("fb_active", false) || selector.lastUsedFallback();
        String reason = active ? state.getString("fb_reason", selector.lastFallbackReason()) : state.getString("fb_last_reason", "");
        if (reason == null || reason.isEmpty() || "user_dismissed_fallback".equals(reason) || "root_disabled_by_user".equals(reason)) return "";
        long at = state.getLong("fb_at", 0L);
        if (!active) at = state.getLong("fb_last_at", 0L);
        if (System.currentTimeMillis() - at > 10L * 60 * 1000L) return "";
        return (active ? "ACTIVE ROOT FALLBACK: " : "Recent fallback: ") + Redaction.redact(reason);
    }

    String capabilitiesJson() {
        syncState();
        CommandTypes.Capabilities a = adb.probe(false), r = root.probe(false);
        JsonLite aj = capJson(a), rj = capJson(r);
        return JsonLite.object().put("schemaVersion", 1).put("generatedAt", System.currentTimeMillis())
                .put("selectedPolicy", "ADB primary; Root opt-in enhancement only")
                .put("rootMasterEnabled", selector.isRootEnabled()).put("rootFallbackEnabled", selector.isRootFallbackEnabled())
                .put("readOnlyMode", selector.isReadOnlyMode()).put("lastDecision", selector.lastDecision())
                .put("fallbackActive", state.getBoolean("fb_active", false) || selector.lastUsedFallback())
                .put("lastFallbackReason", state.getString("fb_last_reason", ""))
                .put("simulationActive", adb.isSimulationActive()).put("machineReason", "see adb.detail")
                .putRaw("adb", aj.finish()).putRaw("root", rj.finish()).finish();
    }

    private static JsonLite capJson(CommandTypes.Capabilities c) {
        JsonLite j = JsonLite.object().put("level", c.level.name()).put("transport", c.transport).put("detail", c.detail)
                .put("transportReady", c.transportReady).put("granted", c.granted).put("uid", c.uid)
                .put("rootModeEnabled", c.rootModeEnabled).put("rootBinaryPresent", c.rootBinaryPresent);
        String[] names = { "am", "pm", "cmd", "dumpsys", "ping", "logcat", "settings", "ps", "du", "thermalservice" };
        boolean[] vals = { c.am, c.pm, c.cmd, c.dumpsys, c.ping, c.logcat, c.settings, c.ps, c.du, c.thermalservice };
        for (int i = 0; i < names.length; i++) j.put(names[i], vals[i]);
        return j;
    }

    String readOnlyExitMessage() { return "Read-only mode is on. Toggle it off explicitly after emergency recovery."; }

    /** Emergency recovery: stop auto maintenance, enter read-only and restore TVGuard-owned snapshots. */
    EmergencyResult emergencyRecovery() {
        FeatureFlags.set(app, FeatureFlags.READ_ONLY_KEY, true);
        FeatureFlags.set(app, "auto_paused_override", true);
        state.edit().putBoolean("read_only_mode", true).putLong("last_emergency_at", System.currentTimeMillis()).apply();
        app.getSharedPreferences("shield_guard_cfg", Context.MODE_PRIVATE).edit()
                .putBoolean("paused", true).putBoolean("AUTO_CACHE_CLEAN", false).apply();
        FeatureFlags.set(app, FeatureFlags.SCHED_MAINT, false);
        FeatureFlags.set(app, FeatureFlags.STANDBY_MAINT, false);
        MaintenanceScheduler.cancelScheduled(app);
        selector.setRootEnabled(false);
        FeatureFlags.set(app, FeatureFlags.ROOT_ENABLED, false);
        adb.cancelActive(); root.cancelActive();
        DebloatManager dm = new DebloatManager(app, this);
        // Restore while normal read-only lock is temporarily bypassed via executeRecovery, then enforce read-only.
        DebloatManager.RestoreSummary rs = dm.restoreAllInternal();
        setReadOnly(true);
        WatchdogStore.recordEvent(app, "EMERGENCY_RECOVERY", "readOnly=true; restoreOk=" + rs.ok + "; restoreFailed=" + rs.failed, false);
        return new EmergencyResult(rs.ok, rs.failed, rs.message);
    }

    static final class EmergencyResult {
        final int restored, failed;
        final String message;
        EmergencyResult(int restored, int failed, String message) { this.restored = restored; this.failed = failed; this.message = message; }
    }
}
