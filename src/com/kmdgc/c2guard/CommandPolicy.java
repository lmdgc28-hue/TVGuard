package com.kmdgc.c2guard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Strict command whitelist. Only validated argv lists are produced; shell metacharacters are rejected. */
final class CommandPolicy {
    private static final Set<String> BINS = new HashSet<>(Arrays.asList(
            "am", "pm", "cmd", "dumpsys", "ping", "logcat", "settings", "ps", "du"));
    private static final Set<String> FLAGS = new HashSet<>(Arrays.asList(
            "-c", "-v", "-d", "-t", "-W", "-u", "-U", "-a", "--user"));
    private static final String TOKEN_RE = "[A-Za-z0-9_./:=+-]+";

    static String validate(CommandTypes.CommandRequest r) {
        if (r == null || r.op == null) return "empty_request";
        switch (r.op) {
            case BIN_CHECK:
                if (!BINS.contains(r.target)) return "bin_not_allowed";
                break;
            case KILL_BG: case FORCE_STOP: case DISABLE_USER: case ENABLE_PACKAGE:
            case PACKAGE_PATH: case PACKAGE_STATE: case APPOPS_GET: case APPOPS_SET:
                if (!isPackage(r.target)) return "bad_package";
                if (r.op == CommandTypes.Op.APPOPS_SET && !isAppOpsMode(r.value)) return "bad_appops_mode";
                break;
            case PING_HOST:
                if (!isHost(r.target)) return "bad_host";
                if (r.intArg < 1 || r.intArg > 10) return "bad_ping_count";
                break;
            case TRIM_CACHES:
                if (r.intArg < 16 || r.intArg > 4096) return "bad_trim_mb";
                break;
            case SET_PRIVATE_DNS:
                if (!"off".equals(r.value) && !isHost(r.value)) return "bad_dns";
                break;
            case SET_AFR_MODE:
                if (r.intArg < 0 || r.intArg > 2) return "bad_afr_mode";
                break;
            case THERMAL_SYSFS:
                if (r.intArg < 0 || r.intArg > 63) return "bad_zone";
                break;
            case SLEEP_TEST:
                if (r.intArg < 1 || r.intArg > 30) return "bad_sleep_sec";
                break;
            default: break;
        }
        return null;
    }

    static boolean isPackage(String p) {
        if (p == null || p.length() < 3 || p.length() > 180 || !p.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) return false;
        for (String part : p.split("\\.")) if (part.length() == 0 || part.length() > 60) return false;
        return !p.contains("..");
    }

    static boolean isHost(String h) {
        if (h == null || h.length() < 2 || h.length() > 253) return false;
        if (h.charAt(0) == '-' || h.startsWith(".") || h.contains("..")) return false;
        return h.matches("[A-Za-z0-9.:_-]+") && (h.indexOf('.') > 0 || h.indexOf(':') > 0 || h.matches("[0-9]+"));
    }

    private static boolean isAppOpsMode(String m) { return "ignore".equals(m) || "allow".equals(m) || "default".equals(m); }

    static List<String> argv(CommandTypes.CommandRequest r) {
        String err = validate(r);
        if (err != null) throw new IllegalArgumentException(err);
        List<String> a = new ArrayList<>();
        switch (r.op) {
            case SHELL_ID: a.add("id"); a.add("-u"); break;
            case BIN_CHECK: a.add("command"); a.add("-v"); a.add(r.target); break;
            case PACKAGE_LIST: a.add("pm"); a.add("list"); a.add("packages"); a.add("-U"); break;
            case PACKAGE_DISABLED_LIST: a.add("pm"); a.add("list"); a.add("packages"); a.add("-d"); break;
            case PACKAGE_UNINSTALLED_LIST: a.add("pm"); a.add("list"); a.add("packages"); a.add("-u"); break;
            case PACKAGE_STATE: a.add("dumpsys"); a.add("package"); a.add(r.target); break;
            case KILL_BG: a.add("am"); a.add("kill"); a.add(r.target); break;
            case FORCE_STOP: a.add("am"); a.add("force-stop"); a.add(r.target); break;
            case TRIM_CACHES: a.add("pm"); a.add("trim-caches"); a.add(r.intArg + "M"); break;
            case DISABLE_USER: a.add("pm"); a.add("disable-user"); a.add("--user"); a.add("0"); a.add(r.target); break;
            case ENABLE_PACKAGE: a.add("pm"); a.add("enable"); a.add("--user"); a.add("0"); a.add(r.target); break;
            case PACKAGE_PATH: a.add("pm"); a.add("path"); a.add(r.target); break;
            case LOGCAT_SYSTEM: a.add("logcat"); a.add("-d"); a.add("-v"); a.add("threadtime"); a.add("-t"); a.add("800"); break;
            case DUMP_OOM: add(a, "dumpsys", "activity", "oom"); break;
            case DUMP_ACTIVITIES: add(a, "dumpsys", "activity", "activities"); break;
            case DUMP_SERVICES: add(a, "dumpsys", "activity", "services"); break;
            case DUMP_LRU: add(a, "dumpsys", "activity", "lru"); break;
            case DUMP_THERMAL: add(a, "dumpsys", "thermalservice"); break;
            case DUMP_MEDIA_SESSION: add(a, "dumpsys", "media_session"); break;
            case DUMP_MEDIA_PLAYER: add(a, "dumpsys", "media.player"); break;
            case DUMP_DISPLAY: add(a, "dumpsys", "display"); break;
            case DUMP_DISKSTATS: add(a, "dumpsys", "diskstats"); break;
            case PING_HOST: add(a, "ping", "-c", String.valueOf(r.intArg), "-W", "2", r.target); break;
            case APPOPS_GET: add(a, "cmd", "appops", "get", r.target); break;
            case APPOPS_SET: add(a, "cmd", "appops", "set", r.target, "RUN_ANY_IN_BACKGROUND", r.value); break;
            case GET_PRIVATE_DNS: add(a, "settings", "get", "global", "private_dns_specifier"); break;
            case SET_PRIVATE_DNS: add(a, "settings", "put", "global", "private_dns_specifier", r.value); break;
            case GET_AFR_MODE: add(a, "settings", "get", "global", "match_content_frame_rate"); break;
            case SET_AFR_MODE: add(a, "settings", "put", "global", "match_content_frame_rate", String.valueOf(r.intArg)); break;
            case THERMAL_SYSFS: add(a, "cat", "/sys/class/thermal/thermal_zone" + r.intArg + "/temp"); break;
            case SLEEP_TEST: add(a, "sleep", String.valueOf(r.intArg)); break;
            case SELFTEST_ECHO: add(a, "echo", "SZ_OK_A"); break;
            case SELFTEST_FALSE: a.add("false"); break;
            case SELFTEST_ECHO_B: add(a, "echo", "SZ_OK_B"); break;
            case QUERY_BOOT_RECEIVERS: add(a, "cmd", "package", "query-receivers", "-a", "android.intent.action.BOOT_COMPLETED"); break;
            default: throw new IllegalArgumentException("unsupported op");
        }
        for (String token : a) if (!safeToken(token)) throw new IllegalArgumentException("unsafe_token");
        return java.util.Collections.unmodifiableList(a);
    }

    private static void add(List<String> list, String... values) { for (String v : values) list.add(v); }

    static boolean safeToken(String s) {
        if (s == null || s.length() == 0 || s.length() > 260 || !s.matches(TOKEN_RE)) return false;
        if (s.startsWith("-") && !FLAGS.contains(s)) return false;
        return s.indexOf('\n') < 0 && s.indexOf('\r') < 0 && s.indexOf(' ') < 0 && s.indexOf('\t') < 0;
    }

    /** Returns one line of plain argv. safeToken guarantees no quoting or shell expansion is needed. */
    static String shellLine(List<String> argv) {
        if (argv == null || argv.isEmpty()) throw new IllegalArgumentException("empty_argv");
        StringBuilder sb = new StringBuilder();
        for (String token : argv) {
            if (!safeToken(token)) throw new IllegalArgumentException("unsafe_token");
            if (sb.length() > 0) sb.append(' ');
            sb.append(token);
        }
        return sb.toString();
    }

    static String displaySummary(CommandTypes.CommandRequest r) {
        if (r == null) return "unknown";
        StringBuilder sb = new StringBuilder(r.op.name()).append('[').append(r.op.capability).append(']');
        if (r.target.length() > 0) sb.append(" target=").append(Redaction.redact(r.target));
        if (r.value.length() > 0) sb.append(" value=").append(Redaction.redact(r.value));
        if (r.intArg != 0) sb.append(" arg=").append(r.intArg);
        return sb.toString();
    }

    static CommandTypes.ErrorClass classify(int code, boolean timedOut, String err, String out) {
        String s = ((err == null ? "" : err) + "\n" + (out == null ? "" : out)).toLowerCase(Locale.ROOT);
        if (timedOut || code == -4 || s.contains("timeout")) return CommandTypes.ErrorClass.TIMEOUT;
        if (code == -1 || s.contains("shizuku_not_granted") || s.contains("binder") && s.contains("dead"))
            return CommandTypes.ErrorClass.CHANNEL_UNAVAILABLE;
        if (s.contains("permission denial") || s.contains("securityexception") || s.contains("not allowed") || s.contains("permission denied"))
            return CommandTypes.ErrorClass.PERMISSION_DENIED;
        if (s.contains("inaccessible or not found") || s.contains("command not found") || s.contains("not found:") || s.contains("can't find service"))
            return s.contains("can't find service") ? CommandTypes.ErrorClass.CAPABILITY_MISSING : CommandTypes.ErrorClass.COMMAND_MISSING;
        if (code == -5 || code == -3 || code == -6 || s.startsWith("io:")) return CommandTypes.ErrorClass.IO_ERROR;
        if (code != 0) return CommandTypes.ErrorClass.NON_ZERO_EXIT;
        return CommandTypes.ErrorClass.NONE;
    }

    private CommandPolicy() {}
}
