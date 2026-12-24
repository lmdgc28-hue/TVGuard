package com.kmdgc.c2guard;

/** Pure-Java command model shared by ADB and Root backends. No arbitrary shell text is accepted. */
final class CommandTypes {
    enum Op {
        SHELL_ID("adb.shell"), BIN_CHECK("shell.bin"), PACKAGE_LIST("pm.list"),
        PACKAGE_DISABLED_LIST("pm.list.disabled"), PACKAGE_UNINSTALLED_LIST("pm.list.u"),
        PACKAGE_STATE("package.state"), KILL_BG("clean.kill"), FORCE_STOP("clean.force_stop"),
        TRIM_CACHES("clean.trim_caches"), DISABLE_USER("pkg.disable"), ENABLE_PACKAGE("pkg.enable"),
        PACKAGE_PATH("pm.path"), LOGCAT_SYSTEM("logcat.read"), DUMP_OOM("dumpsys.oom"),
        DUMP_ACTIVITIES("dumpsys.activities"), DUMP_SERVICES("dumpsys.services"),
        DUMP_LRU("dumpsys.lru"), DUMP_THERMAL("dumpsys.thermal"), DUMP_MEDIA_SESSION("dumpsys.media_session"),
        DUMP_MEDIA_PLAYER("dumpsys.media_player"), DUMP_DISPLAY("dumpsys.display"),
        DUMP_DISKSTATS("dumpsys.diskstats"), PING_HOST("network.ping"), APPOPS_GET("appops.get"),
        APPOPS_SET("appops.set"), GET_PRIVATE_DNS("dns.get"), SET_PRIVATE_DNS("dns.set"),
        GET_AFR_MODE("afr.get"), SET_AFR_MODE("afr.set"), THERMAL_SYSFS("thermal.sysfs"),
        SLEEP_TEST("test.sleep"), SELFTEST_ECHO("test.echo"), SELFTEST_FALSE("test.false"),
        SELFTEST_ECHO_B("test.echo_b"), QUERY_BOOT_RECEIVERS("pkg.boot_receivers");

        final String capability;
        Op(String capability) { this.capability = capability; }
    }

    enum ErrorClass {
        NONE, BAD_REQUEST, TIMEOUT, CHANNEL_UNAVAILABLE, PERMISSION_DENIED, COMMAND_MISSING,
        NON_ZERO_EXIT, CANCELLED, IO_ERROR, SAFETY_GATE, CIRCUIT_OPEN, READ_ONLY, CAPABILITY_MISSING
    }

    enum Level { L1_FULL, L2_DEGRADED, L3_READ_ONLY }

    static final class CommandRequest {
        final Op op;
        final String target;
        final String value;
        final int intArg;
        final long timeoutMs;
        final int retries;

        CommandRequest(Op op, String target, String value, int intArg, long timeoutMs, int retries) {
            this.op = op;
            this.target = target == null ? "" : target;
            this.value = value == null ? "" : value;
            this.intArg = intArg;
            this.timeoutMs = Math.max(500L, Math.min(60000L, timeoutMs));
            this.retries = Math.max(0, Math.min(2, retries));
        }

        static CommandRequest of(Op op, String target) { return new CommandRequest(op, target, "", 0, 8000L, 0); }
        static CommandRequest of(Op op, String target, long timeoutMs) { return new CommandRequest(op, target, "", 0, timeoutMs, 0); }
        static CommandRequest simple(Op op) { return new CommandRequest(op, "", "", 0, 8000L, 0); }
        static CommandRequest withInt(Op op, int intArg, long timeoutMs) { return new CommandRequest(op, "", "", intArg, timeoutMs, 0); }
        CommandRequest retry(int count) { return new CommandRequest(op, target, value, intArg, timeoutMs, count); }
    }

    static final class CmdResult {
        final int code;
        final String out;
        final String err;
        final long durationMs;
        final int attempts;
        final boolean timedOut;
        final ErrorClass errorClass;
        final String backendId;
        final String fallbackFrom;
        final String detail;

        CmdResult(int code, String out, String err, long durationMs, int attempts, boolean timedOut,
                  ErrorClass errorClass, String backendId, String fallbackFrom, String detail) {
            this.code = code;
            this.out = out == null ? "" : out;
            this.err = err == null ? "" : err;
            this.durationMs = Math.max(0L, durationMs);
            this.attempts = Math.max(1, attempts);
            this.timedOut = timedOut;
            this.errorClass = errorClass == null ? (code == 0 ? ErrorClass.NONE : ErrorClass.NON_ZERO_EXIT) : errorClass;
            this.backendId = backendId == null ? "unknown" : backendId;
            this.fallbackFrom = fallbackFrom;
            this.detail = detail == null ? "" : detail;
        }

        boolean ok() { return code == 0 && errorClass == ErrorClass.NONE; }

        CmdResult fromFallback(String from) {
            return new CmdResult(code, out, err, durationMs, attempts, timedOut, errorClass, backendId, from, detail);
        }

        static CmdResult failure(int code, ErrorClass type, String backend, String message, long costMs) {
            return new CmdResult(code, "", message, costMs, 1, type == ErrorClass.TIMEOUT, type, backend, null, message);
        }
    }

    static final class Capabilities {
        boolean transportReady;
        boolean granted;
        boolean rootModeEnabled;
        boolean rootBinaryPresent;
        int uid = -1;
        Level level = Level.L3_READ_ONLY;
        String transport = "none";
        String detail = "";
        long probedAt = System.currentTimeMillis();
        boolean am, pm, cmd, dumpsys, ping, logcat, settings, ps, du, thermalservice, appops;

        boolean supports(CommandTypes.Op op) {
            if (op == null) return false;
            if (level == Level.L3_READ_ONLY) return false;
            switch (op) {
                case SHELL_ID: return transportReady;
                case KILL_BG: return am;
                case FORCE_STOP: return level == Level.L1_FULL && am;
                case TRIM_CACHES: return level == Level.L1_FULL && pm;
                case DISABLE_USER: return level == Level.L1_FULL && pm;
                case ENABLE_PACKAGE: return level == Level.L1_FULL && pm;
                case APPOPS_SET: case SET_PRIVATE_DNS: case SET_AFR_MODE:
                    return level == Level.L1_FULL && (cmd || settings);
                case APPOPS_GET: case QUERY_BOOT_RECEIVERS: return cmd;
                case GET_PRIVATE_DNS: case GET_AFR_MODE: return settings;
                case PING_HOST: return ping;
                case LOGCAT_SYSTEM: return logcat;
                case THERMAL_SYSFS: return transportReady && (level == Level.L1_FULL || level == Level.L2_DEGRADED);
                case PACKAGE_STATE: return dumpsys && pm;
                case PACKAGE_LIST: case PACKAGE_DISABLED_LIST: case PACKAGE_UNINSTALLED_LIST:
                case PACKAGE_PATH: return pm;
                case DUMP_OOM: case DUMP_ACTIVITIES: case DUMP_SERVICES: case DUMP_LRU:
                case DUMP_THERMAL: case DUMP_MEDIA_SESSION: case DUMP_MEDIA_PLAYER:
                case DUMP_DISPLAY: case DUMP_DISKSTATS: return dumpsys;
                default: return transportReady;
            }
        }
    }

    static boolean isMutating(Op op) {
        switch (op) {
            case KILL_BG: case FORCE_STOP: case TRIM_CACHES: case DISABLE_USER: case ENABLE_PACKAGE:
            case APPOPS_SET: case SET_PRIVATE_DNS: case SET_AFR_MODE: return true;
            default: return false;
        }
    }

    private CommandTypes() {}
}
