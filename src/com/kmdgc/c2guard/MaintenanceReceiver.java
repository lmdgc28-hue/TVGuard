package com.kmdgc.c2guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.PowerManager;

/** Trigger receiver for scheduled/standby maintenance; all checks are conservative and user playback-aware. */
public class MaintenanceReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !MaintenanceScheduler.ACTION_RUN.equals(intent.getAction())) return;
        final Context app = context.getApplicationContext();
        final String kind = intent.getStringExtra(MaintenanceScheduler.EXTRA_KIND);
        final PendingResult pending = goAsync();
        new Thread(() -> {
            int retry = app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE).getInt("maint_retry", 0);
            try {
                boolean ok = runOnce(app, kind == null ? "periodic" : kind);
                if (ok) {
                    app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE).edit().putInt("maint_retry", 0).apply();
                    MaintenanceScheduler.schedule(app, MaintenanceScheduler.intervalMs(app), "periodic");
                } else {
                    retry++;
                    app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE).edit().putInt("maint_retry", retry).apply();
                    if (retry <= 2) MaintenanceScheduler.schedule(app, 15L * 60 * 1000L, "retry");
                    else {
                        app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE).edit().putInt("maint_retry", 0).apply();
                        MaintenanceScheduler.schedule(app, MaintenanceScheduler.intervalMs(app), "periodic");
                    }
                }
            } catch (Throwable t) {
                WatchdogStore.recordEvent(app, "MAINT_EXCEPTION", t.getClass().getSimpleName(), false);
            } finally {
                try { pending.finish(); } catch (Throwable ignored) {}
            }
        }, "tvguard-maintenance").start();
    }

    private static boolean runOnce(Context app, String kind) {
        SharedPreferences flags = app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE);
        boolean standbyKind = "standby".equals(kind);
        boolean enabled = FeatureFlags.get(app, standbyKind ? FeatureFlags.STANDBY_MAINT : FeatureFlags.SCHED_MAINT);
        if (!enabled) { WatchdogStore.recordEvent(app, "MAINT_SKIPPED_DISABLED", kind, false); return true; }
        boolean ro = FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY);
        boolean paused = app.getSharedPreferences("shield_guard_cfg", Context.MODE_PRIVATE).getBoolean("paused", false);
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        boolean interactive = pm == null || pm.isInteractive();
        if (ro || paused) { WatchdogStore.recordEvent(app, "MAINT_SKIPPED_SAFETY_MODE", "ro=" + ro + ",paused=" + paused, false); return true; }
        if (ShieldEngine.mediaBusyNow) { WatchdogStore.recordEvent(app, "MAINT_SKIPPED_MEDIA", "playing/casting", false); return true; }
        if (standbyKind && interactive && !ShieldEngine.screensaverForegroundNow) {
            // Do not interrupt an app the user is actively watching/using.
            WatchdogStore.recordEvent(app, "MAINT_SKIPPED_INTERACTIVE", "user foreground active", false);
            return false;
        }
        boolean deep = FeatureFlags.get(app, FeatureFlags.MAINT_DEEP);
        boolean accepted = ShieldEngine.triggerExternalMaintenance(app, deep, standbyKind ? "standby" : "timer");
        WatchdogStore.recordEvent(app, accepted ? "MAINT_TRIGGERED" : "MAINT_DEFERRED", "kind=" + kind + ",deep=" + deep, false);
        return accepted;
    }
}
