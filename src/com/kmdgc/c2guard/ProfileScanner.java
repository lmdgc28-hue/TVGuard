package com.kmdgc.c2guard;

import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only app behavior profiles combining usage stats, processes, LMK/am_kill mentions and boot receivers. */
final class ProfileScanner {
    static final class Result {
        final boolean enabled;
        final String note;
        final List<AppProfiler.Profile> items;
        Result(boolean enabled, String note, List<AppProfiler.Profile> items) { this.enabled = enabled; this.note = note; this.items = items; }

        String toJson() {
            JsonLite arr = JsonLite.array();
            for (int i = 0; i < Math.min(40, items.size()); i++) arr.add(items.get(i).toJson());
            return JsonLite.object().put("schemaVersion", 1).put("adviceOnly", true).put("note", note).putRaw("profiles", arr.finish()).finish();
        }
    }

    static Result scan(Context context, BackendCoordinator bc) {
        Context app = context.getApplicationContext();
        boolean enabled = FeatureFlags.get(app, FeatureFlags.APP_PROFILES);
        if (!enabled) return new Result(false, "feature_flag_off", new ArrayList<>());
        Map<String, UsageStats> usage = new HashMap<>();
        try {
            UsageStatsManager um = (UsageStatsManager) app.getSystemService("usagestats");
            long now = System.currentTimeMillis();
            Map<String, UsageStats> m = um == null ? null : um.queryAndAggregateUsageStats(now - 14L * AppUsageReader.DAY, now);
            if (m != null) usage = m;
        } catch (Throwable ignored) {}

        Map<String, Integer> procCount = new HashMap<>();
        CommandTypes.CmdResult oom = bc.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.DUMP_OOM));
        if (oom.ok()) {
            Matcher m = Pattern.compile("(?m)^\\s*ProcessRecord\\{[^\\s]+\\s+\\d+:(.+?)(?:\\s|:)").matcher(oom.out);
            // Fallback parser for common dumpsys formats like "*APP* ..." / "proc=ProcessRecord{... pkg/u0a...}".
            if (!m.find()) {
                Matcher pm = Pattern.compile("([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/u0a\\d+").matcher(oom.out);
                while (pm.find()) { String p = pm.group(1); Integer c = procCount.get(p); procCount.put(p, c == null ? 1 : c + 1); }
            } else {
                do { String p = m.group(1); Integer c = procCount.get(p); procCount.put(p, c == null ? 1 : c + 1); } while (m.find());
            }
        }

        Map<String, Integer> fgSvc = new HashMap<>();
        CommandTypes.CmdResult svcs = bc.execute(new CommandTypes.CommandRequest(CommandTypes.Op.DUMP_SERVICES, "", "", 0, 10000L, 0));
        if (svcs.ok()) {
            String[] lines = svcs.out.split("\n");
            for (int i = 0; i < lines.length; i++) {
                String ln = lines[i];
                if (!ln.contains("ServiceRecord{")) continue;
                boolean foreground = ln.contains("isForeground=true") || ln.contains("foreground=true")
                        || i + 2 < lines.length && (lines[i + 1].contains("isForeground=true") || lines[i + 2].contains("isForeground=true"));
                if (!foreground) continue;
                Matcher m = Pattern.compile("([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/").matcher(ln);
                if (m.find()) { String p = m.group(1); Integer c = fgSvc.get(p); fgSvc.put(p, c == null ? 1 : c + 1); }
            }
        }

        Map<String, Integer> lmk = new HashMap<>();
        if (FeatureFlags.get(app, FeatureFlags.LOG_ATTRIBUTION)) {
            CommandTypes.CmdResult lg = bc.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.LOGCAT_SYSTEM));
            if (lg.ok()) lmk = SystemLogFilter.restartMentions(lg.out);
        }

        Set<String> bootPkgs = new HashSet<>();
        CommandTypes.CmdResult br = bc.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.QUERY_BOOT_RECEIVERS));
        if (br.ok()) {
            Matcher m = Pattern.compile("([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)(?:/|\\s|$)").matcher(br.out);
            while (m.find()) bootPkgs.add(m.group(1));
        }

        PackageManager pm = app.getPackageManager();
        List<AppProfiler.Profile> list = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if (ai == null || app.getPackageName().equals(ai.packageName)) continue;
            AppProfiler.Input in = new AppProfiler.Input(ai.packageName);
            try { CharSequence l = pm.getApplicationLabel(ai); if (l != null) in.label = l.toString(); } catch (Throwable ignored) {}
            UsageStats us = usage.get(in.pkg);
            if (us != null) { in.lastUsed = us.getLastTimeUsed(); in.foregroundMs = us.getTotalTimeInForeground(); }
            Integer pc = procCount.get(in.pkg); in.processCount = pc == null ? 0 : pc;
            Integer fc = fgSvc.get(in.pkg); in.fgServiceCount = fc == null ? 0 : fc;
            Integer lc = lmk.get(in.pkg); in.lmkOrAmKillCount = lc == null ? 0 : lc;
            in.bootReceiver = bootPkgs.contains(in.pkg);
            list.add(AppProfiler.classify(in, now));
            if (list.size() >= 90) break;
        }
        java.util.Collections.sort(list, (a, b) -> Integer.compare(b.tags.size(), a.tags.size()));
        return new Result(true, oom.ok() ? "ok" : "process_list_limited_to_local_visibility", list);
    }

    private ProfileScanner() {}
}
