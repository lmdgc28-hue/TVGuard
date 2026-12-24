package com.kmdgc.c2guard;

import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Local, read-only usage summaries. No application data is changed. */
final class AppUsageReader {
    static final long DAY = 24L * 60 * 60 * 1000;
    static final class Item {
        final String label;
        final long lastUsed, foregroundMs;
        final String pkg;
        Item(String label, long lastUsed, long foregroundMs) { this(label, lastUsed, foregroundMs, ""); }
        Item(String label, long lastUsed, long foregroundMs, String pkg) {
            this.label = label; this.lastUsed = lastUsed; this.foregroundMs = foregroundMs; this.pkg = pkg == null ? "" : pkg;
        }
    }
    static final class Result {
        final boolean available;
        final List<Item> items;
        Result(boolean available, List<Item> items) { this.available = available; this.items = items; }
    }

    static Result read(Context context) {
        List<Item> items = new ArrayList<>();
        try {
            // The service name is available on Android 5.0; the named constant was added in API 22.
            UsageStatsManager usage = (UsageStatsManager) context.getSystemService("usagestats");
            PackageManager packages = context.getPackageManager();
            if (usage == null) return new Result(false, items);
            long now = System.currentTimeMillis();
            Map<String, UsageStats> stats = usage.queryAndAggregateUsageStats(now - 30 * DAY, now);
            if (stats == null || stats.isEmpty()) return new Result(false, items);
            for (ApplicationInfo app : packages.getInstalledApplications(0)) {
                if ((app.flags & ApplicationInfo.FLAG_SYSTEM) != 0 || context.getPackageName().equals(app.packageName)) continue;
                UsageStats s = stats.get(app.packageName);
                if (s == null || s.getLastTimeUsed() <= 0) continue;
                CharSequence label = packages.getApplicationLabel(app);
                items.add(new Item(label == null ? app.packageName : label.toString(), s.getLastTimeUsed(), s.getTotalTimeInForeground(), app.packageName));
            }
            Collections.sort(items, new Comparator<Item>() {
                @Override public int compare(Item a, Item b) { return Long.compare(a.lastUsed, b.lastUsed); }
            });
            return new Result(true, items);
        } catch (RuntimeException ignored) { return new Result(false, new ArrayList<>()); }
    }

    private AppUsageReader() {}
}
