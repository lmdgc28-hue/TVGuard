package com.kmdgc.c2guard;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Root su backend: strictly opt-in, whitelisted, timeout-bounded and immediately cancellable. */
final class RootBackend implements Backend {
    private static final String[] SU_PATHS = { "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/product/bin/su" };
    private final Context app;
    private final CommandAudit audit;
    private final SharedPreferences flags;
    private final AtomicLong epoch = new AtomicLong();
    private final AtomicReference<Process> active = new AtomicReference<>();
    private volatile CommandTypes.Capabilities cached;
    private volatile long cachedAtElapsed;
    private volatile long cachedEpoch = -1L;

    RootBackend(Context context, CommandAudit audit) {
        this.app = context.getApplicationContext();
        this.audit = audit;
        this.flags = app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE);
    }

    boolean isEnabled() { return FeatureFlags.get(app, FeatureFlags.ROOT_ENABLED); }

    static boolean suBinaryPresent() {
        for (String p : SU_PATHS) if (new File(p).isFile()) return true;
        return new File("/system/bin/su").exists() || new File("/system/xbin/su").exists();
    }

    private String suExecutable() {
        for (String p : SU_PATHS) if (new File(p).isFile()) return p;
        return "su";
    }

    @Override public String id() { return "root_su"; }

    @Override public CommandTypes.Capabilities probe(boolean force) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (!isEnabled()) {
            // Never execute or probe su while the master switch is off.
            cached = disabledCaps(); cachedAtElapsed = now; cachedEpoch = epoch.get();
            return cached;
        }
        if (!force && cached != null && cachedEpoch == epoch.get() && now - cachedAtElapsed < 20000L) return cached;
        synchronized (this) {
            if (!isEnabled()) return disabledCaps();
            if (!force && cached != null && cachedEpoch == epoch.get() && SystemClockCompat.elapsed() - cachedAtElapsed < 20000L) return cached;
            CommandTypes.Capabilities c = disabledCaps();
            c.rootModeEnabled = true; c.rootBinaryPresent = suBinaryPresent();
            if (!c.rootBinaryPresent) {
                c.detail = "su_binary_missing"; cached = c; cachedAtElapsed = now; return c;
            }
            long myEpoch = epoch.get();
            ProcessRunner.Run r = ProcessRunner.run(Arrays.asList(suExecutable(), "-c", "id -u"), 4500L, 8192, active);
            boolean ok = !r.timedOut && r.code == 0 && r.out.trim().equals("0") && myEpoch == epoch.get();
            CommandTypes.CmdResult cr = new CommandTypes.CmdResult(r.code, r.out, "", r.durationMs, 1, r.timedOut,
                    r.timedOut ? CommandTypes.ErrorClass.TIMEOUT : (ok ? CommandTypes.ErrorClass.NONE : CommandTypes.ErrorClass.PERMISSION_DENIED),
                    id(), null, ok ? "su_uid_0" : "su_denied_or_unavailable");
            audit.record(entry(CommandTypes.CommandRequest.of(CommandTypes.Op.SHELL_ID, ""), cr, cr.errorClass, ok ? "" : "su_probe_failed_or_denied"));
            if (!ok) { c.detail = r.timedOut ? "su_timeout" : "su_not_authorized_or_failed"; cached = c; cachedAtElapsed = now; return c; }
            c.transportReady = true; c.granted = true; c.uid = 0; c.level = CommandTypes.Level.L1_FULL;
            c.am = c.pm = c.cmd = c.dumpsys = c.ping = c.logcat = c.settings = c.ps = c.thermalservice = true;
            c.detail = "su_authorized_uid0"; cached = c; cachedAtElapsed = now; cachedEpoch = myEpoch;
            return c;
        }
    }

    private static CommandTypes.Capabilities disabledCaps() {
        CommandTypes.Capabilities c = new CommandTypes.Capabilities();
        c.rootModeEnabled = false; c.rootBinaryPresent = suBinaryPresent(); c.level = CommandTypes.Level.L3_READ_ONLY;
        c.transport = "Root su (disabled until explicit opt-in)"; c.detail = "root_master_off";
        return c;
    }

    @Override public boolean supports(CommandTypes.Op op) {
        if (!isEnabled()) return false;
        CommandTypes.Capabilities c = probe(false);
        return c != null && c.supports(op);
    }

    @Override public CommandTypes.CmdResult execute(CommandTypes.CommandRequest req) {
        long start = System.currentTimeMillis();
        if (!isEnabled()) return fail(req, -40, CommandTypes.ErrorClass.READ_ONLY, "root_master_switch_off", start, 1);
        String bad = CommandPolicy.validate(req);
        if (bad != null) return fail(req, -41, CommandTypes.ErrorClass.BAD_REQUEST, bad, start, 1);
        long myEpoch = epoch.get();
        CommandTypes.CmdResult last = null;
        for (int attempt = 0; attempt <= req.retries; attempt++) {
            if (!isEnabled() || myEpoch != epoch.get()) return fail(req, -42, CommandTypes.ErrorClass.CANCELLED, "root_disabled_immediately", start, attempt + 1);
            List<String> cmd = new ArrayList<>();
            cmd.add(suExecutable()); cmd.add("-c"); cmd.add(CommandPolicy.shellLine(CommandPolicy.argv(req)));
            ProcessRunner.Run r = ProcessRunner.run(cmd, req.timeoutMs, 200000, active);
            long cost = System.currentTimeMillis() - start;
            if (!isEnabled() || myEpoch != epoch.get()) {
                return fail(req, -42, CommandTypes.ErrorClass.CANCELLED, "root_disabled_during_exec", start, attempt + 1);
            }
            CommandTypes.ErrorClass ec = r.timedOut ? CommandTypes.ErrorClass.TIMEOUT : CommandPolicy.classify(r.code, false, r.out, "");
            last = new CommandTypes.CmdResult(r.code, r.out, "", cost, attempt + 1, r.timedOut, ec, id(), null, ec.name());
            audit.record(entry(req, last, ec, shortReason(r.timedOut ? "TIMEOUT" : ec == CommandTypes.ErrorClass.NON_ZERO_EXIT ? tail(r.out) : "")));
            if (last.ok()) return last;
            if (ec != CommandTypes.ErrorClass.TIMEOUT || attempt >= req.retries) return last;
        }
        return last;
    }

    private CommandTypes.CmdResult fail(CommandTypes.CommandRequest req, int code, CommandTypes.ErrorClass type, String why, long start, int attempts) {
        CommandTypes.CmdResult r = new CommandTypes.CmdResult(code, "", why, System.currentTimeMillis() - start, attempts, type == CommandTypes.ErrorClass.TIMEOUT, type, id(), null, why);
        audit.record(entry(req, r, type, why));
        return r;
    }

    private CommandAudit.Entry entry(CommandTypes.CommandRequest req, CommandTypes.CmdResult r, CommandTypes.ErrorClass ec, String reason) {
        return new CommandAudit.Entry(id(), req.op.capability, CommandPolicy.displaySummary(req), req.timeoutMs, req.retries, r.attempts, r.code, r.durationMs, r.timedOut, ec, reason);
    }

    private static String shortReason(String s) {
        if (s == null) return ""; String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 140 ? t.substring(0, 140) : t;
    }
    private static String tail(String s) { return shortReason(s); }

    @Override public void cancelActive() {
        epoch.incrementAndGet();
        Process p = active.getAndSet(null);
        if (p != null) { try { p.destroy(); } catch (Throwable ignored) {} try { p.destroyForcibly(); } catch (Throwable ignored) {} }
        cachedAtElapsed = 0L; cachedEpoch = -1L;
    }

    private static final class SystemClockCompat { static long elapsed() { return android.os.SystemClock.elapsedRealtime(); } }
}
