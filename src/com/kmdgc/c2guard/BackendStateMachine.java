package com.kmdgc.c2guard;

/** Pure-Java ADB capability state machine: L1 full -> L2 degraded -> L3 read-only, with explicit reconnect recovery. */
final class BackendStateMachine {
    private CommandTypes.Level level = CommandTypes.Level.L3_READ_ONLY;
    private int consecutiveTransportFailures;
    private int consecutiveProbeSuccesses;
    private String reason = "not_probed";
    private long changedAt = System.currentTimeMillis();
    private boolean everConnected = false;

    synchronized void onProbe(boolean binderReady, boolean granted, boolean uidOk, boolean coreBinsOk) {
        if (!binderReady || !granted) {
            consecutiveProbeSuccesses = 0;
            consecutiveTransportFailures = 0;
            transition(CommandTypes.Level.L3_READ_ONLY, !binderReady ? "binder_unavailable" : "shizuku_not_granted");
            return;
        }
        if (level == CommandTypes.Level.L3_READ_ONLY && everConnected) {
            if (uidOk) consecutiveProbeSuccesses++; else consecutiveProbeSuccesses = 0;
            if (consecutiveProbeSuccesses >= 2) {
                consecutiveTransportFailures = 0;
                everConnected = true;
                transition(coreBinsOk ? CommandTypes.Level.L1_FULL : CommandTypes.Level.L2_DEGRADED, "reconnect_probe_ok");
            } else reason = "awaiting_second_reconnect_probe";
            return;
        }
        if (level == CommandTypes.Level.L2_DEGRADED) {
            if (uidOk && coreBinsOk) {
                consecutiveProbeSuccesses++;
                if (consecutiveProbeSuccesses >= 2) {
                    consecutiveTransportFailures = 0;
                    transition(CommandTypes.Level.L1_FULL, "probe_recovered");
                } else reason = "l2_probe_first_ok";
            } else if (uidOk) {
                transition(CommandTypes.Level.L2_DEGRADED, "partial_shell_bins");
            } else {
                transition(CommandTypes.Level.L3_READ_ONLY, "uid_probe_failed");
            }
            return;
        }
        if (uidOk) everConnected = true;
        if (uidOk && coreBinsOk) { consecutiveTransportFailures = 0; consecutiveProbeSuccesses = 0; transition(CommandTypes.Level.L1_FULL, "probe_ok"); }
        else if (uidOk) transition(CommandTypes.Level.L2_DEGRADED, coreBinsOk ? "recent_transport_error" : "partial_shell_bins");
        else transition(CommandTypes.Level.L3_READ_ONLY, "uid_probe_failed");
    }

    synchronized void onResult(CommandTypes.CmdResult result) {
        if (result == null) return;
        CommandTypes.ErrorClass e = result.errorClass;
        if (result.ok()) {
            consecutiveTransportFailures = 0;
            if (level == CommandTypes.Level.L2_DEGRADED) {
                consecutiveProbeSuccesses++;
                if (consecutiveProbeSuccesses >= 2) transition(CommandTypes.Level.L1_FULL, "command_recovered");
            }
            return;
        }
        consecutiveProbeSuccesses = 0;
        if (e == CommandTypes.ErrorClass.TIMEOUT || e == CommandTypes.ErrorClass.IO_ERROR) {
            consecutiveTransportFailures++;
            if (level == CommandTypes.Level.L1_FULL) transition(CommandTypes.Level.L2_DEGRADED, "shell_timeout_or_io");
            else if (consecutiveTransportFailures >= 2 || level == CommandTypes.Level.L2_DEGRADED && result.timedOut && consecutiveTransportFailures >= 2)
                transition(CommandTypes.Level.L3_READ_ONLY, "repeated_shell_timeout");
        } else if (e == CommandTypes.ErrorClass.CHANNEL_UNAVAILABLE || e == CommandTypes.ErrorClass.CANCELLED) {
            consecutiveTransportFailures += 2;
            transition(CommandTypes.Level.L3_READ_ONLY, "adb_channel_unavailable");
        } else if (e == CommandTypes.ErrorClass.COMMAND_MISSING || e == CommandTypes.ErrorClass.PERMISSION_DENIED) {
            if (level == CommandTypes.Level.L1_FULL) transition(CommandTypes.Level.L2_DEGRADED, "command_capability_gap");
        }
    }

    /** Pure policy test entry used by deterministic fault-injection tests and simulator UI. */
    synchronized void simulateTransportFailure(boolean timeout) {
        consecutiveProbeSuccesses = 0;
        if (timeout) {
            consecutiveTransportFailures++;
            if (level == CommandTypes.Level.L1_FULL) transition(CommandTypes.Level.L2_DEGRADED, "simulated_timeout");
            else transition(CommandTypes.Level.L3_READ_ONLY, "simulated_second_timeout");
        } else {
            consecutiveTransportFailures += 2;
            transition(CommandTypes.Level.L3_READ_ONLY, "simulated_disconnect");
        }
    }

    private void transition(CommandTypes.Level next, String why) {
        if (level != next) { level = next; changedAt = System.currentTimeMillis(); }
        reason = why;
    }

    synchronized CommandTypes.Level level() { return level; }
    synchronized String reason() { return reason; }
    synchronized long changedAt() { return changedAt; }

    static boolean allowedAtLevel(CommandTypes.Level level, CommandTypes.Op op) {
        if (level == CommandTypes.Level.L3_READ_ONLY) return false;
        if (level == CommandTypes.Level.L2_DEGRADED) {
            switch (op) {
                case KILL_BG: case SHELL_ID: case BIN_CHECK: case PACKAGE_LIST:
                case PACKAGE_DISABLED_LIST: case PACKAGE_UNINSTALLED_LIST: case PACKAGE_STATE:
                case PACKAGE_PATH: case LOGCAT_SYSTEM: case PING_HOST: case APPOPS_GET:
                case GET_PRIVATE_DNS: case GET_AFR_MODE: case THERMAL_SYSFS:
                case SELFTEST_ECHO: case SELFTEST_FALSE: case SELFTEST_ECHO_B:
                    return true;
                default: return CommandTypes.Op.valueOf(op.name()).name().startsWith("DUMP_");
            }
        }
        return true;
    }
}
