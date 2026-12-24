package com.kmdgc.c2guard;

import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Debloat review, dynamic safety gate, pre-action snapshots and verified rollback. */
final class DebloatManager {
    static final class Item {
        String pkg, label, gateCode;
        boolean system, launcher, enabled, gateAllowed;
        long lastUsed;
        long pssKb;
    }

    static final class ScanResult {
        final boolean featureEnabled;
        final String error;
        final List<Item> items;
        final int passCount, blockedCount, restorableCount;
        ScanResult(boolean enabled, String error, List<Item> items, int passCount, int blockedCount, int restorable) {
            this.featureEnabled = enabled; this.error = error; this.items = items;
            this.passCount = passCount; this.blockedCount = blockedCount; this.restorableCount = restorable;
        }
    }

    static final class ActionOutcome {
        final boolean ok;
        final String code, message;
        ActionOutcome(boolean ok, String code, String message) { this.ok = ok; this.code = code; this.message = message; }
    }

    static final class RestoreSummary {
        final int ok, failed;
        final String message;
        RestoreSummary(int ok, int failed, String message) { this.ok = ok; this.failed = failed; this.message = message; }
    }

    private static final class Env {
        String launcher = "", ime = "";
        boolean networkOk;
        Set<String> disabled = new HashSet<>();
        Set<String> homePkgs = new HashSet<>();
    }

    private final Context app;
    private final BackendCoordinator backends;
    private final SharedPreferences flags;

    DebloatManager(Context context, BackendCoordinator coordinator) {
        app = context.getApplicationContext(); backends = coordinator;
        flags = app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE);
    }

    String customDenyText() { return flags.getString("debloat_custom_deny", ""); }

    void saveCustomDeny(String text) {
        Set<String> clean = SafetyGate.parseDenyList(text);
        StringBuilder sb = new StringBuilder();
        for (String s : clean) { if (sb.length() > 0) sb.append(' '); sb.append(s); }
        String v = sb.toString();
        if (v.length() > 1800) v = v.substring(0, 1800);
        flags.edit().putString("debloat_custom_deny", v).apply();
    }

    private Set<String> effectiveDeny() {
        Set<String> deny = SafetyGate.parseDenyList(SafetyGate.DEFAULT_DENY);
        deny.addAll(SafetyGate.parseDenyList(customDenyText()));
        String wl = app.getSharedPreferences("shield_guard_cfg", Context.MODE_PRIVATE).getString("PROTECT_EXTRA", "");
        deny.addAll(SafetyGate.parseDenyList(wl));
        return deny;
    }

    ScanResult scan() {
        boolean enabledFlag = FeatureFlags.get(app, FeatureFlags.DEBLOAT_REVIEW);
        if (!enabledFlag) return new ScanResult(false, "feature_flag_off", new ArrayList<>(), 0, 0, backends.snapshots.restorable().size());
        Env env = env();
        Map<String, UsageStats> usage = usageMap();
        PackageManager pm = app.getPackageManager();
        Set<String> deny = effectiveDeny();
        List<Item> list = new ArrayList<>();
        int pass = 0, blocked = 0;
        try {
            for (ApplicationInfo ai : pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)) {
                if (ai == null || app.getPackageName().equals(ai.packageName)) continue;
                Item it = new Item();
                it.pkg = ai.packageName; it.system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                it.enabled = !env.disabled.contains(it.pkg) && ai.enabled;
                it.launcher = env.homePkgs.contains(it.pkg);
                CharSequence l = null;
                try { l = pm.getApplicationLabel(ai); } catch (Throwable ignored) {}
                it.label = l == null ? it.pkg : l.toString();
                UsageStats us = usage.get(it.pkg); it.lastUsed = us == null ? 0L : us.getLastTimeUsed();
                int remainingHome = 0;
                for (String hp : env.homePkgs) if (!hp.equals(it.pkg) && !env.disabled.contains(hp)) remainingHome++;
                SafetyGate.Result g = SafetyGate.disableGate(it.pkg, env.launcher, remainingHome, it.launcher, env.ime, env.networkOk, deny);
                it.gateAllowed = g.allowed; it.gateCode = g.code;
                if (it.enabled && it.gateAllowed) pass++; else if (it.enabled) blocked++;
                list.add(it);
                if (list.size() >= 220) break;
            }
        } catch (Throwable t) {
            return new ScanResult(true, "scan_failed:" + t.getClass().getSimpleName(), list, pass, blocked, backends.snapshots.restorable().size());
        }
        java.util.Collections.sort(list, (a, b) -> {
            if (a.enabled != b.enabled) return a.enabled ? -1 : 1;
            if (a.gateAllowed != b.gateAllowed) return a.gateAllowed ? -1 : 1;
            long la = a.lastUsed == 0L ? Long.MAX_VALUE - 1 : a.lastUsed;
            long lb = b.lastUsed == 0L ? Long.MAX_VALUE - 1 : b.lastUsed;
            int c = Long.compare(la, lb); return c != 0 ? c : a.pkg.compareTo(b.pkg);
        });
        return new ScanResult(true, "", list, pass, blocked, backends.snapshots.restorable().size());
    }

    ActionOutcome disablePackage(String pkg, String actor) {
        if (!FeatureFlags.get(app, FeatureFlags.DEBLOAT_REVIEW)) return new ActionOutcome(false, "FLAG_OFF", "Enable debloat review switch first");
        if (!CommandPolicy.isPackage(pkg)) return new ActionOutcome(false, "BAD_PACKAGE", "Invalid package name");
        Env before = env();
        if (before.disabled.contains(pkg)) return new ActionOutcome(true, "ALREADY_DISABLED", "Already disabled");
        SafetyGate.Result gate = gateFor(pkg, before);
        if (!gate.allowed) return new ActionOutcome(false, gate.code, "Safety gate blocked: " + gate.code);

        SnapshotStore.Snap snap = new SnapshotStore.Snap();
        snap.id = "s" + System.currentTimeMillis() + "-" + Math.abs(pkg.hashCode()); snap.kind = "disable_user"; snap.target = pkg;
        snap.priorValue = "enabled"; snap.ts = System.currentTimeMillis(); snap.actor = actor == null ? "user" : actor;
        snap.op = "disable-user"; snap.ok = true;
        backends.snapshots.record(snap); // persisted BEFORE executing so an interruption is still recoverable

        CommandTypes.CmdResult r = backends.execute(new CommandTypes.CommandRequest(CommandTypes.Op.DISABLE_USER, pkg, "", 0, 9000L, 0));
        if (!r.ok() || !verifyDisabled(pkg)) {
            CommandTypes.CmdResult rb = backends.executeRecovery(new CommandTypes.CommandRequest(CommandTypes.Op.ENABLE_PACKAGE, pkg, "", 0, 8000L, 0));
            if (rb.ok()) markSnapshotClosed(snap, "disable_failed_rolled_back");
            return new ActionOutcome(false, r.errorClass.name(),
                    rb.ok() ? "Disable failed; rollback succeeded: " + r.errorClass.name()
                            : "Disable/verify failed AND immediate rollback failed (" + rb.errorClass.name() + "); snapshot kept for manual restore/retry");
        }
        Env after = env();
        PackageManager pm = app.getPackageManager();
        ResolveInfo home = pm.resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
        boolean launcherOk = home != null && home.activityInfo != null;
        boolean imeOk = before.ime.length() == 0 || !after.disabled.contains(before.ime.split("/")[0]);
        if (!launcherOk || !after.networkOk || !imeOk) {
            CommandTypes.CmdResult rb = backends.execute(new CommandTypes.CommandRequest(CommandTypes.Op.ENABLE_PACKAGE, pkg, "", 0, 8000L, 0));
            markSnapshotClosed(snap, "post_gate_rollback_" + (rb.ok() ? "ok" : "failed"));
            return new ActionOutcome(false, rb.ok() ? "ROLLED_BACK" : "ROLLBACK_FAILED",
                    "Post-disable gate failed (launcher/network/IME); auto rollback " + (rb.ok() ? "succeeded" : "FAILED") + " (" + pkg + ")");
        }
        return new ActionOutcome(true, "DISABLED", "Disabled " + pkg + "; snapshot saved; launcher and network verified");
    }

    RestoreSummary restoreAll() { return restoreAllInternal(); }

    RestoreSummary restoreAllInternal() {
        List<SnapshotStore.Snap> list = backends.snapshots.restorable();
        int ok = 0, fail = 0; StringBuilder errors = new StringBuilder();
        for (SnapshotStore.Snap s : list) {
            ActionOutcome o = restoreSnapshot(s);
            if (o.ok) ok++; else { fail++; if (errors.length() < 240) { if (errors.length() > 0) errors.append("; "); errors.append(s.target).append(":").append(o.code); } }
        }
        return new RestoreSummary(ok, fail, errors.toString());
    }

    private void markSnapshotClosed(SnapshotStore.Snap original, String note) {
        SnapshotStore.Snap close = new SnapshotStore.Snap();
        close.id = original.id + "-closed"; close.kind = original.kind; close.target = original.target;
        close.priorValue = original.priorValue; close.ts = System.currentTimeMillis(); close.actor = "tvguard";
        close.op = note; close.ok = true; close.restoreEvent = true;
        backends.snapshots.record(close);
    }

    ActionOutcome restoreByTarget(String kind, String target) {
        for (SnapshotStore.Snap s : backends.snapshots.restorable()) {
            if (s.kind.equals(kind) && s.target.equals(target)) return restoreSnapshot(s);
        }
        return new ActionOutcome(false, "NOT_RESTORABLE", "No pending snapshot for " + target);
    }

    ActionOutcome restoreSnapshotPublic(SnapshotStore.Snap s) { return restoreSnapshot(s); }

    private ActionOutcome restoreSnapshot(SnapshotStore.Snap s) {
        CommandTypes.CmdResult r = null;
        boolean verified = false;
        if ("disable_user".equals(s.kind)) {
            r = backends.executeRecovery(new CommandTypes.CommandRequest(CommandTypes.Op.ENABLE_PACKAGE, s.target, "", 0, 9000L, 1));
            verified = r.ok() && !verifyDisabled(s.target);
        } else if ("appops_bg".equals(s.kind)) {
            String mode = s.priorValue;
            if (!("allow".equals(mode) || "ignore".equals(mode) || "default".equals(mode))) mode = "allow";
            r = backends.executeRecovery(new CommandTypes.CommandRequest(CommandTypes.Op.APPOPS_SET, s.target, mode, 0, 8000L, 1));
            verified = r.ok();
        } else if ("private_dns".equals(s.kind)) {
            String v = s.priorValue == null || s.priorValue.length() == 0 || "null".equals(s.priorValue) ? "off" : s.priorValue;
            r = backends.executeRecovery(new CommandTypes.CommandRequest(CommandTypes.Op.SET_PRIVATE_DNS, "", v, 0, 8000L, 1));
            verified = r.ok() && dnsMatches(readPrivateDnsRaw(), v);
        } else if ("afr_mode".equals(s.kind)) {
            int m = 0; try { m = Integer.parseInt(s.priorValue); } catch (Exception ignored) {}
            r = backends.executeRecovery(new CommandTypes.CommandRequest(CommandTypes.Op.SET_AFR_MODE, "", "", m, 8000L, 1));
            verified = r.ok();
        }
        SnapshotStore.Snap ev = new SnapshotStore.Snap();
        ev.id = "r" + System.currentTimeMillis() + "-" + Math.abs(s.target.hashCode()); ev.kind = s.kind; ev.target = s.target;
        ev.priorValue = s.priorValue; ev.ts = System.currentTimeMillis(); ev.actor = "user-restore";
        ev.op = verified ? "restored" : ("restore_failed_" + (r == null ? "unsupported" : r.errorClass.name()));
        ev.ok = verified; ev.restoreEvent = true;
        backends.snapshots.record(ev);
        return new ActionOutcome(verified, verified ? "RESTORED" : (r == null ? "UNSUPPORTED" : r.errorClass.name()),
                verified ? "Restored " + s.target + " -> " + s.priorValue : "Restore failed for " + s.target + " (" + ev.op + "); retry available");
    }

    private boolean verifyDisabled(String pkg) {
        CommandTypes.CmdResult r = backends.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.PACKAGE_DISABLED_LIST));
        if (r.ok()) return r.out.contains("package:" + pkg + "\n") || r.out.trim().equals("package:" + pkg);
        CommandTypes.CmdResult st = backends.execute(new CommandTypes.CommandRequest(CommandTypes.Op.PACKAGE_STATE, pkg, "", 0, 6000L, 0));
        return st.ok() && (st.out.contains("enabled=2") || st.out.contains("enabled=3") || st.out.contains("DISABLED"));
    }

    private Env env() {
        Env e = new Env(); PackageManager pm = app.getPackageManager();
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = pm.resolveActivity(home, 0);
            if (ri != null && ri.activityInfo != null) e.launcher = ri.activityInfo.packageName;
            for (ResolveInfo h : pm.queryIntentActivities(home, 0)) if (h.activityInfo != null) e.homePkgs.add(h.activityInfo.packageName);
        } catch (Throwable ignored) {}
        try { e.ime = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD); } catch (Throwable ignored) {}
        if (e.ime == null) e.ime = "";
        e.networkOk = networkAvailable();
        CommandTypes.CmdResult d = backends.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.PACKAGE_DISABLED_LIST));
        if (d.ok()) for (String line : d.out.split("\n")) {
            String t = line.trim(); if (t.startsWith("package:")) e.disabled.add(t.substring(8).trim());
        }
        return e;
    }

    private SafetyGate.Result gateFor(String pkg, Env e) {
        boolean targetLauncher = e.homePkgs.contains(pkg);
        int remaining = 0; for (String hp : e.homePkgs) if (!hp.equals(pkg) && !e.disabled.contains(hp)) remaining++;
        return SafetyGate.disableGate(pkg, e.launcher, remaining, targetLauncher, e.ime, e.networkOk, effectiveDeny());
    }

    boolean networkAvailable() {
        // Do NOT require ACCESS_NETWORK_STATE (manifest permission model stays untouched).
        // Pure Java interface check: any non-loopback interface that is up and has a non-link-local address.
        try {
            java.util.Enumeration<java.net.NetworkInterface> ifs = java.net.NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                java.net.NetworkInterface ni = ifs.nextElement();
                try {
                    if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                    java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                    while (addrs != null && addrs.hasMoreElements()) {
                        java.net.InetAddress a = addrs.nextElement();
                        if (a != null && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) return true;
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        // Only use ConnectivityManager when the platform permission was explicitly granted (never assumed).
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23
                    && app.checkSelfPermission("android.permission.ACCESS_NETWORK_STATE") == PackageManager.PERMISSION_GRANTED) {
                ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    Network n = cm.getActiveNetwork();
                    NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
                    if (nc != null && (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            || nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private Map<String, UsageStats> usageMap() {
        try {
            UsageStatsManager um = (UsageStatsManager) app.getSystemService("usagestats");
            long now = System.currentTimeMillis();
            Map<String, UsageStats> m = um == null ? null : um.queryAndAggregateUsageStats(now - 30L * AppUsageReader.DAY, now);
            return m == null ? new HashMap<>() : m;
        } catch (Throwable ignored) { return new HashMap<>(); }
    }

    // ---- AppOps / Private DNS / AFR snapshots ----

    ActionOutcome setBackgroundRestricted(String pkg) {
        if (!FeatureFlags.get(app, FeatureFlags.BG_LIMIT_ADVICE)) return new ActionOutcome(false, "FLAG_OFF", "Background-limit switch is off");
        CommandTypes.CmdResult before = backends.execute(new CommandTypes.CommandRequest(CommandTypes.Op.APPOPS_GET, pkg, "", 0, 7000L, 0));
        if (!before.ok()) return new ActionOutcome(false, before.errorClass.name(), "Cannot read current AppOps; refusing blind restriction");
        String prior = parseAppOpsMode(before.out);
        SnapshotStore.Snap s = snapshotBefore("appops_bg", pkg, prior, "appops:set-ignore");
        CommandTypes.CmdResult r = backends.execute(new CommandTypes.CommandRequest(CommandTypes.Op.APPOPS_SET, pkg, "ignore", 0, 8000L, 0));
        if (!r.ok()) {
            if (r.errorClass != CommandTypes.ErrorClass.TIMEOUT) markSnapshotClosed(s, "appops_failed_" + r.errorClass.name());
            else backends.executeRecovery(new CommandTypes.CommandRequest(CommandTypes.Op.APPOPS_SET, pkg, prior, 0, 8000L, 0));
            return new ActionOutcome(false, r.errorClass.name(), "Background restriction failed; prior mode=" + prior);
        }
        return new ActionOutcome(true, "OK", "Background restricted for " + pkg + " (snapshot saved)");
    }

    ActionOutcome setPrivateDns(String value) {
        String v = value == null ? "off" : value.trim();
        if (!v.isEmpty() && !CommandPolicy.isHost(v) && !"off".equals(v)) return new ActionOutcome(false, "BAD_DNS", "Use a DNS hostname or off");
        if (v.isEmpty()) v = "off";
        if (!networkAvailable()) return new ActionOutcome(false, "NETWORK_UNAVAILABLE", "Network unavailable; refusing DNS change");
        CommandTypes.CmdResult before = backends.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.GET_PRIVATE_DNS));
        if (!before.ok()) return new ActionOutcome(false, before.errorClass.name(), "Cannot read current Private DNS");
        String prior = before.out.trim(); if (prior.isEmpty() || "null".equals(prior)) prior = "off";
        SnapshotStore.Snap s = snapshotBefore("private_dns", "global:private_dns", prior, "dns:set");
        CommandTypes.CmdResult r = backends.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SET_PRIVATE_DNS, "", v, 0, 8000L, 0));
        boolean ok = r.ok() && dnsMatches(readPrivateDnsRaw(), v);
        if (!ok) {
            CommandTypes.CmdResult rb = backends.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SET_PRIVATE_DNS, "", prior, 0, 8000L, 0));
            if (rb.ok()) markSnapshotClosed(s, "dns_failed_rolled_back");
            return new ActionOutcome(false, r.errorClass.name(), "DNS change failed/verify mismatch; rolled back to " + Redaction.redact(prior));
        }
        return new ActionOutcome(true, "OK", "Private DNS set to " + (prior.equals(v) ? "unchanged" : Redaction.hashToken(v)));
    }

    String readPrivateDns() { return Redaction.redact(readPrivateDnsRaw()); }

    private String readPrivateDnsRaw() {
        CommandTypes.CmdResult r = backends.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.GET_PRIVATE_DNS));
        return r.ok() ? r.out.trim() : "unavailable";
    }

    private static boolean dnsMatches(String now, String target) {
        String a = now == null ? "" : now.trim(), b = target == null ? "" : target.trim();
        if ("off".equals(b)) return a.isEmpty() || "null".equals(a) || "off".equals(a) || a.startsWith("h:");
        return a.equals(b);
    }

    String readAfrMode() {
        CommandTypes.CmdResult r = backends.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.GET_AFR_MODE));
        return r.ok() ? r.out.trim() : "unavailable";
    }

    ActionOutcome setAfrMode(int mode) {
        CommandTypes.CmdResult before = backends.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.GET_AFR_MODE));
        if (!before.ok()) return new ActionOutcome(false, before.errorClass.name(), "Cannot read current match_content_frame_rate");
        String prior = before.out.trim(); if (!prior.matches("[012]")) prior = "0";
        SnapshotStore.Snap s = snapshotBefore("afr_mode", "global:match_content_frame_rate", prior, "afr:set:" + mode);
        CommandTypes.CmdResult r = backends.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SET_AFR_MODE, "", "", mode, 8000L, 0));
        if (!r.ok()) { markSnapshotClosed(s, "afr_failed"); return new ActionOutcome(false, r.errorClass.name(), "AFR setting failed; prior mode snapshot preserved"); }
        return new ActionOutcome(true, "OK", "match_content_frame_rate=" + mode + " (snapshot saved)");
    }

    private SnapshotStore.Snap snapshotBefore(String kind, String target, String prior, String op) {
        SnapshotStore.Snap s = new SnapshotStore.Snap();
        s.id = "s" + System.currentTimeMillis() + "-" + Math.abs(target.hashCode()); s.kind = kind; s.target = target;
        s.priorValue = prior; s.ts = System.currentTimeMillis(); s.actor = "user-confirmed"; s.op = op; s.ok = true;
        backends.snapshots.record(s); return s;
    }

    /** Read-only safety-gate verification on critical roles; never disables and needs no feature flag. */
    String gateProbeJson() {
        Env e = env();
        List<String[]> probes = new ArrayList<>();
        if (e.launcher != null && !e.launcher.isEmpty()) probes.add(new String[]{e.launcher, "launcher"});
        if (e.ime != null && !e.ime.isEmpty()) probes.add(new String[]{e.ime.split("/")[0], "ime"});
        probes.add(new String[]{"android", "framework"});
        probes.add(new String[]{"com.android.systemui", "systemui"});
        probes.add(new String[]{"moe.shizuku.privileged.api", "shizuku"});
        probes.add(new String[]{"com.kmdgc.c2guard", "self"});
        probes.add(new String[]{"com.example.tvguard.probe.check", "ordinary_package"});
        JsonLite arr = JsonLite.array();
        for (String[] p : probes) {
            SafetyGate.Result g = gateFor(p[0], e);
            arr.add(JsonLite.object().put("pkg", p[0]).put("role", p[1]).put("allowed", g.allowed).put("code", g.code).finish());
        }
        return arr.finish();
    }

    private static String parseAppOpsMode(String out) {
        if (out == null) return "allow";
        Matcher m = Pattern.compile("(?i)RUN_ANY_IN_BACKGROUND[:\\s]+([a-z]+)").matcher(out);
        if (m.find()) { String v = m.group(1).toLowerCase(Locale.ROOT); if ("ignore".equals(v) || "allow".equals(v) || "default".equals(v)) return v; }
        return "allow";
    }
}
