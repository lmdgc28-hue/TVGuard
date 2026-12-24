package com.kmdgc.c2guard;

/** ADB-first selector. Root is never queried or executed unless explicitly enabled by the user. */
final class BackendSelector implements CommandExecutor {
    interface AuditHook { void record(CommandTypes.CommandRequest request, CommandTypes.CmdResult result); }

    private final Backend adb, root;
    private final AuditHook audit;
    private volatile boolean rootEnabled = false;
    private volatile boolean rootFallbackEnabled = true;
    private volatile boolean readOnlyMode = false;
    private volatile boolean lastUsedFallback = false;
    private volatile String lastFallbackReason = "";
    private volatile long lastFallbackAt = 0L;
    private volatile String lastDecision = "init";

    BackendSelector(Backend adb, Backend root, AuditHook audit) {
        this.adb = adb; this.root = root; this.audit = audit;
    }

    void setRootEnabled(boolean enabled) {
        boolean changed = this.rootEnabled != enabled;
        this.rootEnabled = enabled;
        if (changed) root.cancelActive();
        if (!enabled && changed) clearFallback("root_disabled_by_user");
        lastDecision = enabled ? "root_master_enabled" : "root_master_disabled";
    }

    void setRootFallbackEnabled(boolean enabled) {
        this.rootFallbackEnabled = enabled;
        if (!enabled) clearFallback("root_fallback_disabled_by_user");
        lastDecision = enabled ? "root_fallback_allowed" : "root_fallback_disabled";
    }

    void setReadOnlyMode(boolean readOnly) {
        if (this.readOnlyMode == readOnly) return;
        this.readOnlyMode = readOnly;
        lastDecision = readOnly ? "read_only_mode" : "normal_mode";
        if (readOnly) root.cancelActive();
    }

    boolean isRootEnabled() { return rootEnabled; }
    boolean isRootFallbackEnabled() { return rootFallbackEnabled; }
    boolean isReadOnlyMode() { return readOnlyMode; }
    boolean lastUsedFallback() { return lastUsedFallback; }
    String lastFallbackReason() { return lastFallbackReason; }
    long lastFallbackAt() { return lastFallbackAt; }
    String lastDecision() { return lastDecision; }
    Backend adbBackend() { return adb; }
    Backend rootBackend() { return root; }

    void clearFallback(String reason) {
        lastUsedFallback = false;
        if (reason != null) lastFallbackReason = reason;
    }

    /** Explicit user/emergency snapshot restoration only; still obeys L1/L2/L3 command policy. */
    CommandTypes.CmdResult executeRecovery(CommandTypes.CommandRequest req) {
        if (req == null || req.op == null) return reject(req, CommandTypes.ErrorClass.BAD_REQUEST, "bad_recovery_request", System.currentTimeMillis());
        if (req.op != CommandTypes.Op.ENABLE_PACKAGE && req.op != CommandTypes.Op.APPOPS_SET
                && req.op != CommandTypes.Op.SET_PRIVATE_DNS && req.op != CommandTypes.Op.SET_AFR_MODE) {
            return execute(req);
        }
        CommandTypes.Capabilities caps = adb.probe(false);
        if (caps != null && caps.level == CommandTypes.Level.L2_DEGRADED && !BackendStateMachine.allowedAtLevel(caps.level, req.op)) {
            return reject(req, CommandTypes.ErrorClass.SAFETY_GATE, "recovery_blocked_by_level_" + caps.level, System.currentTimeMillis());
        }
        CommandTypes.CmdResult r = caps != null && caps.level == CommandTypes.Level.L3_READ_ONLY
                ? reject(req, CommandTypes.ErrorClass.READ_ONLY, "adb_l3_read_only", System.currentTimeMillis())
                : adb.execute(req);
        lastDecision = "adb_recovery:" + r.errorClass.name();
        if (r.ok() || !rootEnabled || !rootFallbackEnabled) return r;
        return tryRootFallback(req, r, System.currentTimeMillis());
    }

    @Override public CommandTypes.CmdResult execute(CommandTypes.CommandRequest req) {
        long start = System.currentTimeMillis();
        if (req == null || req.op == null) return reject(req, CommandTypes.ErrorClass.BAD_REQUEST, "bad_request", start);
        if (readOnlyMode && CommandTypes.isMutating(req.op))
            return reject(req, CommandTypes.ErrorClass.READ_ONLY, "read_only_mode_blocks_mutation", start);

        CommandTypes.Capabilities caps = adb.probe(false);
        if (caps != null && caps.level == CommandTypes.Level.L2_DEGRADED && !BackendStateMachine.allowedAtLevel(caps.level, req.op)) {
            // L2 safety policy explicitly forbids Stage B / disable / trim-caches / config writes.
            // Never escalate a policy-blocked mutating operation to Root behind the user's back.
            lastDecision = "adb_level_policy_blocked:" + caps.level;
            return reject(req, CommandTypes.ErrorClass.SAFETY_GATE,
                    "adb_level_policy_blocks_" + req.op.name(), start);
        }
        boolean adbSupports = caps != null && caps.supports(req.op);
        if (adbSupports) {
            CommandTypes.CmdResult r = adb.execute(req);
            lastDecision = "adb_primary:" + r.errorClass.name();
            if (r.ok() || !isFallbackEligible(r.errorClass)) {
                lastUsedFallback = false;
                return r;
            }
            return tryRootFallback(req, r, start);
        }
        CommandTypes.CmdResult gap = new CommandTypes.CmdResult(-23, "", "adb_capability_gap_" + req.op.capability, 0L, 1,
                false, CommandTypes.ErrorClass.CAPABILITY_MISSING, "selector", null, "capability_missing");
        if (audit != null) audit.record(req, gap);
        return tryRootFallback(req, gap, start);
    }

    private CommandTypes.CmdResult tryRootFallback(CommandTypes.CommandRequest req, CommandTypes.CmdResult adbFailure, long start) {
        if (!rootEnabled || !rootFallbackEnabled) {
            lastUsedFallback = false;
            if (adbFailure != null) {
                lastDecision = "adb_only_fallback_closed:" + (rootEnabled ? "fallback_off" : "root_off");
                return adbFailure;
            }
            CommandTypes.CmdResult r = reject(req, CommandTypes.ErrorClass.READ_ONLY, "adb_unavailable_root_off_readonly", start);
            lastDecision = "read_only_no_root_fallback";
            return r;
        }
        CommandTypes.Capabilities rc = root.probe(false);
        if (rc == null || !rc.supports(req.op)) {
            lastDecision = "root_capability_gap";
            if (adbFailure != null) return adbFailure;
            return reject(req, CommandTypes.ErrorClass.CAPABILITY_MISSING, "root_capability_gap", start);
        }
        CommandTypes.CmdResult rr = root.execute(req).fromFallback("adb");
        lastUsedFallback = true;
        String levelName = adb.probe(false) != null ? adb.probe(false).level.name() : "L3_READ_ONLY";
        lastFallbackReason = (adbFailure != null ? "ADB " + adbFailure.errorClass.name() : "ADB " + levelName) + " -> Root (" + req.op.capability + ")";
        lastFallbackAt = System.currentTimeMillis();
        lastDecision = "root_fallback_executed";
        return rr;
    }

    private CommandTypes.CmdResult reject(CommandTypes.CommandRequest req, CommandTypes.ErrorClass type, String reason, long start) {
        CommandTypes.CmdResult r = new CommandTypes.CmdResult(-20, "", reason, System.currentTimeMillis() - start,
                1, false, type, "selector", null, reason);
        if (audit != null) audit.record(req, r);
        return r;
    }

    private static boolean isFallbackEligible(CommandTypes.ErrorClass e) {
        return e == CommandTypes.ErrorClass.TIMEOUT || e == CommandTypes.ErrorClass.CHANNEL_UNAVAILABLE
                || e == CommandTypes.ErrorClass.CAPABILITY_MISSING || e == CommandTypes.ErrorClass.COMMAND_MISSING
                || e == CommandTypes.ErrorClass.PERMISSION_DENIED || e == CommandTypes.ErrorClass.READ_ONLY;
    }
}
