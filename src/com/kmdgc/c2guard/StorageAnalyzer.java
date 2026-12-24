package com.kmdgc.c2guard;

import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;
import android.os.StatFs;
import android.os.storage.StorageManager;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Read-only cache, app size, partition and uninstalled-data residue analysis. Never deletes user data. */
final class StorageAnalyzer {
    static final class Item {
        String pkg, label;
        long cacheBytes, dataBytes, appBytes;
        long sortBytes() { return cacheBytes + dataBytes + appBytes; }
        String summaryJson() {
            return JsonLite.object().put("cacheMiB", cacheBytes / 1048576L)
                    .put("dataMiB", dataBytes / 1048576L).put("apkMiB", appBytes / 1048576L).finish();
        }
        String toJson() {
            return JsonLite.object().put("pkg", pkg).put("cacheMiB", cacheBytes / 1048576L)
                    .put("dataMiB", dataBytes / 1048576L).put("apkMiB", appBytes / 1048576L).finish();
        }
    }

    static final class Summary {
        boolean enabled, statsAvailable;
        long dataTotalBytes, dataFreeBytes, cacheSumBytes;
        int deniedPackages, uninstalledWithDataCount;
        final List<Item> top = new ArrayList<>();
        final List<String> residuePackages = new ArrayList<>();
        String statusNote = "";

        String toJson() {
            JsonLite arr = JsonLite.array();
            for (Item i : top.subList(0, Math.min(10, top.size()))) arr.add(i.summaryJson());
            return JsonLite.object().put("schemaVersion", 1).put("featureEnabled", enabled)
                    .put("storageStatsAvailable", statsAvailable).put("dataTotalBytes", dataTotalBytes).put("dataFreeBytes", dataFreeBytes)
                    .put("appCacheSumMiB", cacheSumBytes / 1048576L).put("statsDeniedPackages", deniedPackages)
                    .put("uninstalledPackagesWithData", uninstalledWithDataCount).putRaw("topCachePackages", arr.finish())
                    .put("note", "Package names omitted from summary JSON; sizes and suggestions only; never auto-deletes user data.").finish();
        }
    }

    static Summary scan(Context app, BackendCoordinator bc) {
        Summary s = new Summary();
        s.enabled = FeatureFlags.get(app, FeatureFlags.STORAGE_SCAN);
        if (!s.enabled) { s.statusNote = "feature_flag_off"; return s; }
        try {
            StatFs st = new StatFs(new File("/data").getAbsolutePath());
            s.dataTotalBytes = st.getTotalBytes(); s.dataFreeBytes = st.getAvailableBytes();
        } catch (Throwable ignored) { }
        PackageManager pm = app.getPackageManager();
        List<ApplicationInfo> apps;
        try { apps = pm.getInstalledApplications(0); } catch (Throwable t) { s.statusNote = "package_query_failed"; return s; }
        Set<String> installed = new HashSet<>();
        for (ApplicationInfo ai : apps) installed.add(ai.packageName);
        StorageStatsManager ssm = null;
        if (Build.VERSION.SDK_INT >= 26) {
            try { ssm = (StorageStatsManager) app.getSystemService(Context.STORAGE_STATS_SERVICE); } catch (Throwable ignored) {}
        }
        List<Item> all = new ArrayList<>();
        for (ApplicationInfo ai : apps) {
            if (ai == null || app.getPackageName().equals(ai.packageName)) continue;
            Item it = new Item(); it.pkg = ai.packageName;
            try { CharSequence l = pm.getApplicationLabel(ai); it.label = l == null ? it.pkg : l.toString(); } catch (Throwable e) { it.label = it.pkg; }
            if (ssm != null && Build.VERSION.SDK_INT >= 26) {
                try {
                    StorageStats st = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, it.pkg, Process.myUserHandle());
                    it.cacheBytes = st.getCacheBytes(); it.dataBytes = st.getDataBytes(); it.appBytes = st.getAppBytes();
                    s.statsAvailable = true;
                } catch (Throwable t) { s.deniedPackages++; }
            }
            if (it.appBytes == 0L && ai.sourceDir != null) {
                try { it.appBytes = Math.max(0L, new File(ai.sourceDir).length()); } catch (Throwable ignored) {}
            }
            s.cacheSumBytes += Math.max(0L, it.cacheBytes);
            all.add(it);
        }
        java.util.Collections.sort(all, (a, b) -> Long.compare(b.cacheBytes * 2L + b.appBytes, a.cacheBytes * 2L + a.appBytes));
        for (int i = 0; i < Math.min(60, all.size()); i++) s.top.add(all.get(i));

        // `pm list packages -u` is union(installed, uninstalled-with-data); set difference isolates retained data packages.
        CommandTypes.CmdResult u = bc.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.PACKAGE_UNINSTALLED_LIST));
        CommandTypes.CmdResult p = bc.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.PACKAGE_LIST));
        if (u.ok() && p.ok()) {
            Set<String> listed = new HashSet<>();
            for (String line : p.out.split("\n")) { String t = line.trim(); if (t.startsWith("package:")) listed.add(t.substring(8)); }
            for (String line : u.out.split("\n")) {
                String t = line.trim();
                if (t.startsWith("package:") && !listed.contains(t.substring(8)) && s.residuePackages.size() < 30) {
                    s.residuePackages.add(t.substring(8)); s.uninstalledWithDataCount++;
                }
            }
        }
        s.statusNote = s.statsAvailable ? "ok" : (s.deniedPackages > 0 ? "storage_stats_permission_limited_apk_size_shown" : "statfs_and_apk_size_only");
        return s;
    }

    private StorageAnalyzer() {}
}
