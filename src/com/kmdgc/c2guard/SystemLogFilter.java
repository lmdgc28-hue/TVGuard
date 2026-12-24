package com.kmdgc.c2guard;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Filters only TVGuard tags and high-signal system events, redacts and attributes near recent cleanups. */
final class SystemLogFilter {
    static final int MAX_LINES = 400;
    static final int MAX_BYTES = 96 * 1024;
    private static final Pattern TS_RE = Pattern.compile("(\\d{2})-(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2})\\.(\\d{3})");

    static final class Result {
        int fatal, anr, lmk, amKill, tvguardTag, afterCleanLines;
        final List<String> matched = new ArrayList<>();
        final List<Long> times = new ArrayList<>();

        String textFile() {
            StringBuilder sb = new StringBuilder();
            sb.append("# TVGuard filtered logcat: TVGuard/ShieldEngine tags plus FATAL EXCEPTION, ANR in, lowmemorykiller, am_kill.\n");
            sb.append("# Secrets/identifiers are hashed; app crash reports remain under crash/.\n");
            int bytes = 512;
            for (String line : matched) {
                byte[] b = (line + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (bytes + b.length > MAX_BYTES) break;
                sb.append(line).append('\n'); bytes += b.length;
            }
            return sb.toString();
        }

        String summaryJson(long lastCleanAt) {
            JsonLite samples = JsonLite.array();
            int from = Math.max(0, matched.size() - 30);
            for (int i = from; i < matched.size(); i++) {
                boolean near = isWithinTwoMinutesAfter(times.get(i), lastCleanAt);
                samples.add(JsonLite.object().put("line", matched.get(i)).put("within2mAfterClean", near).finish());
            }
            return JsonLite.object().put("schemaVersion", 1).put("source", "system_logcat_filtered_not_crash_journal")
                    .put("fatal", fatal).put("anr", anr).put("lowmemorykiller", lmk).put("amKill", amKill)
                    .put("tvguardTagLines", tvguardTag).put("lastCleanAt", lastCleanAt)
                    .put("eventsWithin2mAfterClean", afterCleanLines).putRaw("samples", samples.finish()).finish();
        }
    }

    static Result filter(String rawLogcat, long lastCleanAt, long now) {
        Result r = new Result();
        if (rawLogcat == null) return r;
        String[] lines = rawLogcat.split("\n");
        for (String raw : lines) {
            if (r.matched.size() >= MAX_LINES) break;
            if (raw == null) continue;
            String l = raw;
            boolean tv = l.contains("TVGuard") || l.contains("ShieldEngine") || l.contains("com.kmdgc.c2guard");
            boolean fatal = l.contains("FATAL EXCEPTION");
            boolean anr = l.contains("ANR in ");
            boolean lmk = l.contains("lowmemorykiller") || l.contains("lmkd");
            boolean kill = l.contains("am_kill");
            if (!(tv || fatal || anr || lmk || kill)) continue;
            if (fatal) r.fatal++;
            if (anr) r.anr++;
            if (lmk) r.lmk++;
            if (kill) r.amKill++;
            if (tv) r.tvguardTag++;
            String red = Redaction.redact(l.trim());
            if (red.length() > 360) red = red.substring(0, 360);
            long ts = parseLogcatTime(l, now);
            r.matched.add(red); r.times.add(ts);
            if (isWithinTwoMinutesAfter(ts, lastCleanAt)) r.afterCleanLines++;
        }
        return r;
    }

    static boolean isWithinTwoMinutesAfter(long eventTs, long cleanTs) {
        if (eventTs <= 0L || cleanTs <= 0L) return false;
        long delta = eventTs - cleanTs;
        return delta >= 0L && delta <= 120000L;
    }

    static long parseLogcatTime(String line, long now) {
        Matcher m = TS_RE.matcher(line);
        if (!m.find()) return 0L;
        try {
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(now);
            cal.set(Calendar.MONTH, Integer.parseInt(m.group(1)) - 1);
            cal.set(Calendar.DAY_OF_MONTH, Integer.parseInt(m.group(2)));
            cal.set(Calendar.HOUR_OF_DAY, Integer.parseInt(m.group(3)));
            cal.set(Calendar.MINUTE, Integer.parseInt(m.group(4)));
            cal.set(Calendar.SECOND, Integer.parseInt(m.group(5)));
            cal.set(Calendar.MILLISECOND, Integer.parseInt(m.group(6)));
            long t = cal.getTimeInMillis();
            if (t - now > 24L * 3600000L) t -= 365L * 24L * 3600000L;
            return t;
        } catch (Exception ignored) { return 0L; }
    }

    /** Counts LMK/am_kill mentions per package for restart-loop profiling. */
    static java.util.Map<String, Integer> restartMentions(String rawLogcat) {
        java.util.Map<String, Integer> map = new java.util.HashMap<>();
        if (rawLogcat == null) return map;
        Pattern pkgPat = Pattern.compile("([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)");
        for (String line : rawLogcat.split("\n")) {
            if (!(line.contains("lowmemorykiller") || line.contains("am_kill") || line.contains("lmkd"))) continue;
            Matcher m = pkgPat.matcher(line);
            while (m.find()) {
                String p = m.group(1);
                if (p.startsWith("android.") || p.startsWith("com.android.")) continue;
                Integer old = map.get(p); map.put(p, old == null ? 1 : old + 1);
                break;
            }
        }
        return map;
    }

    private SystemLogFilter() {}
}
