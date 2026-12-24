package com.kmdgc.c2guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;

import java.util.concurrent.atomic.AtomicBoolean;

/** Dynamically registered SCREEN_OFF hook (manifest registration is not reliable for screen broadcasts). */
final class StandbyTrigger {
    private static final AtomicBoolean registered = new AtomicBoolean(false);

    static void register(Context context) {
        if (!registered.compareAndSet(false, true)) return;
        final Context app = context.getApplicationContext();
        try {
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    if (intent == null || !Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) return;
                    SharedPreferences p = app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE);
                    if (!FeatureFlags.get(app, FeatureFlags.STANDBY_MAINT)) return;
                    long now = System.currentTimeMillis();
                    long last = p.getLong("last_standby_check_at", 0L);
                    if (now - last < 15L * 60 * 1000L) return;
                    p.edit().putLong("last_standby_check_at", now).apply();
                    try {
                        app.sendBroadcast(new Intent(app, MaintenanceReceiver.class).setAction(MaintenanceScheduler.ACTION_RUN)
                                .putExtra(MaintenanceScheduler.EXTRA_KIND, "standby"));
                    } catch (Throwable ignored) { }
                }
            };
            app.registerReceiver(r, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        } catch (Throwable ignored) { }
    }

    private StandbyTrigger() {}
}
