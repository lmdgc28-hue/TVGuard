package com.kmdgc.c2guard;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/** Inexact AlarmManager scheduling without SCHEDULE_EXACT_ALARM; default disabled and non-storming. */
final class MaintenanceScheduler {
    static final String ACTION_RUN = "com.kmdgc.c2guard.action.MAINTENANCE";
    static final String EXTRA_KIND = "kind";
    private static final int REQ = 7713;

    static long intervalMs(Context c) {
        int hours = c.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE).getInt("maint_interval_hours", 12);
        if (hours != 6 && hours != 12 && hours != 24) hours = 12;
        return hours * 3600000L;
    }

    static synchronized void sync(Context app) {
        SharedPreferences p = app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE);
        if (FeatureFlags.get(app, FeatureFlags.SCHED_MAINT)) schedule(app, intervalMs(app), "periodic");
        else cancelScheduled(app);
    }

    static synchronized void schedule(Context app, long delayMs, String kind) {
        long safeDelay = Math.max(15L * 60 * 1000L, Math.min(24L * 3600000L, delayMs));
        try {
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent it = new Intent(app, MaintenanceReceiver.class).setAction(ACTION_RUN).putExtra(EXTRA_KIND, kind);
            PendingIntent pi = PendingIntent.getBroadcast(app, REQ, it, pendingFlags());
            am.setWindow(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + safeDelay, 10L * 60 * 1000L, pi);
            app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putLong("maint_next_at", System.currentTimeMillis() + safeDelay).apply();
        } catch (Throwable t) {
            WatchdogStore.recordEvent(app, "ALARM_SCHEDULE_FAILED", t.getClass().getSimpleName(), false);
        }
    }

    static synchronized void cancelScheduled(Context app) {
        try {
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            Intent it = new Intent(app, MaintenanceReceiver.class).setAction(ACTION_RUN);
            PendingIntent pi = PendingIntent.getBroadcast(app, REQ, it, pendingFlags());
            if (am != null) am.cancel(pi);
            pi.cancel();
        } catch (Throwable ignored) {}
        app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE).edit().putLong("maint_next_at", 0L).apply();
    }

    private static int pendingFlags() {
        return Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE : PendingIntent.FLAG_UPDATE_CURRENT;
    }

    private MaintenanceScheduler() {}
}
