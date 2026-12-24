package com.kmdgc.c2guard;

import android.content.Context;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** ADB shell backend backed by the existing Shizuku UID-2000 persistent shell transport. */
final class AdbBackend implements Backend {
    private final Context app;
    private final CommandAudit audit;
    private final BackendStateMachine machine = new BackendStateMachine();
    private final AtomicLong epoch = new AtomicLong();
    private volatile ShizukuBridge shz;
    private volatile CommandTypes.Capabilities cached;
    private volatile long cachedAtElapsed;
    private volatile long simulatedL3UntilElapsed;
    private volatile long simulatedL3EndsWall;

    AdbBackend(Context context, ShizukuBridge shizuku, CommandAudit audit) {
        this.app = context.getApplicationContext(); this.shz = shizuku; this.audit = audit;
    }

    void setShizuku(ShizukuBridge bridge) { this.shz = bridge; cachedAtElapsed = 0L; }

    @Override public String id() { return "adb_shizuku_shell"; }

    ShizukuBridge shizuku() { return shz; }
    boolean isSimulationActive() { return SystemClock.elapsedRealtime() < simulatedL3UntilElapsed; }
    long simulationRemainingSec() {
        return isSimulationActive() ? Math.max(1L, (simulatedL3UntilElapsed - SystemClock.elapsedRealtime()) / 1000L) : 0L;
    }

    void simulateL3For(long durationMs) {
        simulatedL3UntilElapsed = SystemClock.elapsedRealtime() + Math.max(3000L, Math.min(120000L, durationMs));
        simulatedL3EndsWall = System.currentTimeMillis() + durationMs;
        cachedAtElapsed = 0L;
    }

    void clearSimulation() {
        simulatedL3UntilElapsed = 0L; simulatedL3EndsWall = 0L; cachedAtElapsed = 0L;
    }

    /** Real harmless sleep timeout to verify L1->L2 transition and pipe recovery. */
    CommandTypes.CmdResult runSimulatedShellTimeout() {
        CommandTypes.CommandRequest req = CommandTypes.CommandRequest.withInt(CommandTypes.Op.SLEEP_TEST, 6, 900L);
        CommandTypes.CmdResult r = runDirect(req, true, "adb_shizuku_shell", epoch.get(), true);
        machine.onResult(r); syncCachedLevel();
        return new CommandTypes.CmdResult(r.code, r.out, r.err, r.durationMs, r.attempts, r.timedOut, r.errorClass, id(), null, "level_after_timeout=" + machine.level());
    }

    CommandTypes.CmdResult reconnectProbe() {
        clearSimulation();
        ShizukuBridge s = shz;
        if (s != null) s.refresh();
        probe(true);
        probe(true);
        return probe(true).level == CommandTypes.Level.L1_FULL
                ? new CommandTypes.CmdResult(0, "ADB L1 restored", "", 0L, 2, false, CommandTypes.ErrorClass.NONE, id(), null, "reconnect_ok")
                : CommandTypes.CmdResult.failure(-21, CommandTypes.ErrorClass.READ_ONLY, id(), "ADB still degraded; level=" + machine.level(), 0L);
    }

    @Override public CommandTypes.Capabilities probe(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && cached != null && now - cachedAtElapsed < 15000L) {
            cached.level = isSimulationActive() ? CommandTypes.Level.L3_READ_ONLY : machine.level();
            if (isSimulationActive()) cached.detail = "simulated_disconnect_" + simulationRemainingSec() + "s";
            return cached;
        }
        synchronized (this) {
            now = SystemClock.elapsedRealtime();
            if (!force && cached != null && now - cachedAtElapsed < 15000L) return cached;
            ShizukuBridge s = shz;
            CommandTypes.Capabilities c = new CommandTypes.Capabilities();
            c.transport = "Shizuku shell (UID 2000 / ADB identity)";
            if (s == null) {
                c.level = CommandTypes.Level.L3_READ_ONLY; c.detail = "shizuku_bridge_missing";
                cached = c; cachedAtElapsed = now; return c;
            }
            boolean binder = false, granted = false;
            try { binder = s.isBinderReady(); granted = binder && s.refresh(); } catch (Throwable ignored) {}
            c.transportReady = binder; c.granted = granted;
            if (!binder || !granted) {
                machine.onProbe(binder, granted, false, false);
                c.level = CommandTypes.Level.L3_READ_ONLY;
                c.detail = binder ? "shizuku_permission_not_granted" : "shizuku_binder_unavailable";
                cached = c; cachedAtElapsed = now; return c;
            }
            CommandTypes.CmdResult idr = runDirect(new CommandTypes.CommandRequest(CommandTypes.Op.SHELL_ID, "", "", 0, 4500L, 0), false, id(), epoch.get(), false);
            String u = idr.out.trim();
            if (u.contains("\n")) u = u.substring(0, u.indexOf('\n')).trim();
            try { c.uid = Integer.parseInt(u.replaceAll("[^0-9-]", "")); } catch (Exception ignored) { c.uid = -1; }
            boolean uidOk = idr.ok() && (c.uid == 2000 || c.uid == 0);

            String[] names = { "am", "pm", "dumpsys", "ping", "logcat", "settings", "cmd", "ps", "du" };
            int[] codes = new int[names.length];
            List<String> lines = new ArrayList<>();
            for (String n : names) lines.add(CommandPolicy.shellLine(CommandPolicy.argv(new CommandTypes.CommandRequest(CommandTypes.Op.BIN_CHECK, n, "", 0, 4000L, 0))));
            long bt0 = System.currentTimeMillis();
            try {
                ShizukuBridge.BatchRes br = s.execBatch(lines, 9000L);
                for (int i = 0; i < names.length; i++) codes[i] = br.transportCode != 0 ? br.transportCode : br.codeAt(i);
            } catch (Throwable t) {
                for (int i = 0; i < codes.length; i++) codes[i] = -3;
            }
            String[] caps = { "am", "pm", "dumpsys", "ping", "logcat", "settings", "cmd", "ps", "du" };
            for (int i = 0; i < names.length; i++) {
                boolean ok = codes[i] == 0;
                switch (caps[i]) {
                    case "am": c.am = ok; break; case "pm": c.pm = ok; break; case "dumpsys": c.dumpsys = ok; break;
                    case "ping": c.ping = ok; break; case "logcat": c.logcat = ok; break; case "settings": c.settings = ok; break;
                    case "cmd": c.cmd = ok; break; case "ps": c.ps = ok; break; case "du": c.du = ok; break;
                    default: break;
                }
                audit.record(new CommandAudit.Entry(id(), "probe.bin." + names[i], "BIN_CHECK " + names[i], 4000L, 0, 0, codes[i], System.currentTimeMillis() - bt0, codes[i] == -4, codes[i] == 0 ? CommandTypes.ErrorClass.NONE : CommandTypes.ErrorClass.COMMAND_MISSING, codes[i] == 0 ? "" : "binary_missing_or_probe_failed"));
            }
            c.thermalservice = c.dumpsys;
            boolean coreOk = c.am && c.pm && c.dumpsys;
            machine.onProbe(binder, granted, uidOk, coreOk);
            c.level = isSimulationActive() ? CommandTypes.Level.L3_READ_ONLY : machine.level();
            c.detail = isSimulationActive() ? "simulated_disconnect_" + simulationRemainingSec() + "s" : machine.reason();
            cached = c; cachedAtElapsed = now;
            return c;
        }
    }

    @Override public boolean supports(CommandTypes.Op op) {
        CommandTypes.Capabilities c = probe(false);
        return c != null && c.supports(op) && BackendStateMachine.allowedAtLevel(c.level, op);
    }

    @Override public CommandTypes.CmdResult execute(CommandTypes.CommandRequest req) {
        long start = System.currentTimeMillis();
        String invalid = CommandPolicy.validate(req);
        if (invalid != null) return finishFailure(req, 0, CommandTypes.ErrorClass.BAD_REQUEST, invalid, start, 1);
        if (isSimulationActive()) {
            CommandTypes.CmdResult r = CommandTypes.CmdResult.failure(-30, CommandTypes.ErrorClass.CHANNEL_UNAVAILABLE, id(), "simulated_l3_disconnect", 0L);
            audit.record(toEntry(req, r, 1, req.retries, r.errorClass, r.detail));
            return r;
        }
        long myEpoch = epoch.get();
        CommandTypes.Capabilities caps = probe(false);
        if (caps != null && !BackendStateMachine.allowedAtLevel(caps.level, req.op)) {
            CommandTypes.ErrorClass type = caps.level == CommandTypes.Level.L3_READ_ONLY ? CommandTypes.ErrorClass.READ_ONLY : CommandTypes.ErrorClass.SAFETY_GATE;
            return finishFailure(req, -22, type, "adb_level_" + caps.level + "_policy_blocks_" + req.op.name(), start, 1);
        }
        if (caps == null || caps.level == CommandTypes.Level.L3_READ_ONLY || !caps.supports(req.op)) {
            CommandTypes.ErrorClass type = caps != null && caps.level == CommandTypes.Level.L3_READ_ONLY ? CommandTypes.ErrorClass.READ_ONLY : CommandTypes.ErrorClass.CAPABILITY_MISSING;
            return finishFailure(req, -22, type, "adb_capability_gap_" + req.op.capability + "_level_" + (caps != null ? caps.level : "unknown"), start, 1);
        }
        CommandTypes.CmdResult last = null;
        for (int attempt = 0; attempt <= req.retries; attempt++) {
            if (myEpoch != epoch.get()) return finishFailure(req, -15, CommandTypes.ErrorClass.CANCELLED, "cancelled_by_epoch", start, attempt + 1);
            CommandTypes.CmdResult r = runDirect(req, false, id(), myEpoch, false);
            last = new CommandTypes.CmdResult(r.code, r.out, r.err, System.currentTimeMillis() - start, attempt + 1, r.timedOut, r.errorClass, id(), r.fallbackFrom, r.detail);
            machine.onResult(r);
            syncCachedLevel();
            if (r.ok()) return last;
            boolean retryable = r.errorClass == CommandTypes.ErrorClass.TIMEOUT || r.errorClass == CommandTypes.ErrorClass.IO_ERROR || r.errorClass == CommandTypes.ErrorClass.CHANNEL_UNAVAILABLE;
            if (!retryable || attempt >= req.retries) return last;
            try { Thread.sleep(120L * (attempt + 1)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return last;
    }

    private CommandTypes.CmdResult runDirect(CommandTypes.CommandRequest req, boolean timeoutProbe, String backendId, long myEpoch, boolean internalAudit) {
        long start = System.currentTimeMillis();
        ShizukuBridge s = shz;
        if (s == null) {
            CommandTypes.CmdResult r = CommandTypes.CmdResult.failure(-1, CommandTypes.ErrorClass.CHANNEL_UNAVAILABLE, backendId, "shizuku_bridge_null", 0L);
            audit.record(toEntry(req, r, 1, req.retries, r.errorClass, r.detail)); return r;
        }
        try {
            String line = CommandPolicy.shellLine(CommandPolicy.argv(req));
            ShizukuBridge.Res res = s.exec(line, req.timeoutMs);
            boolean timedOut = res.code == -4 || "TIMEOUT".equals(res.err);
            CommandTypes.ErrorClass ec = CommandPolicy.classify(res.code, timedOut, res.err, res.out);
            CommandTypes.CmdResult r = new CommandTypes.CmdResult(res.code, res.out, res.err, System.currentTimeMillis() - start, 1, timedOut, ec, backendId, null, ec.name());
            audit.record(toEntry(req, r, 1, req.retries, ec, shortReason(res.err)));
            return r;
        } catch (Throwable t) {
            CommandTypes.CmdResult r = CommandTypes.CmdResult.failure(-13, CommandTypes.ErrorClass.IO_ERROR, backendId, t.getClass().getSimpleName(), System.currentTimeMillis() - start);
            audit.record(toEntry(req, r, 1, req.retries, r.errorClass, r.detail));
            return r;
        }
    }

    private CommandTypes.CmdResult finishFailure(CommandTypes.CommandRequest req, int code, CommandTypes.ErrorClass type, String reason, long start, int attempts) {
        CommandTypes.CmdResult r = new CommandTypes.CmdResult(code, "", reason, System.currentTimeMillis() - start, attempts, type == CommandTypes.ErrorClass.TIMEOUT, type, id(), null, reason);
        audit.record(toEntry(req, r, attempts, req.retries, type, reason));
        return r;
    }

    private void syncCachedLevel() {
        if (cached != null) cached.level = isSimulationActive() ? CommandTypes.Level.L3_READ_ONLY : machine.level();
    }

    private CommandAudit.Entry toEntry(CommandTypes.CommandRequest req, CommandTypes.CmdResult r, int attempt, int maxRetries, CommandTypes.ErrorClass ec, String reason) {
        return new CommandAudit.Entry(r.backendId, req.op.capability, CommandPolicy.displaySummary(req), req.timeoutMs, maxRetries,
                attempt, r.code, r.durationMs, r.timedOut, ec, reason);
    }

    private static String shortReason(String s) {
        if (s == null || s.isEmpty()) return "";
        String one = s.replace('\n', ' ').replace('\r', ' ').trim();
        return one.length() > 140 ? one.substring(0, 140) : one;
    }

    @Override public void cancelActive() {
        epoch.incrementAndGet();
        ShizukuBridge s = shz;
        if (s != null) s.abortShell();
        cachedAtElapsed = 0L;
    }
}
