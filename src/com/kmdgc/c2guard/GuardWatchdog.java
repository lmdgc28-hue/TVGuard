package com.kmdgc.c2guard;

import android.content.Context;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Independent lightweight heartbeat monitor. Separate thread from ShieldEngine HandlerThread and shell watchdog. */
final class GuardWatchdog {
    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static volatile long lastStaleEventAt = 0L;

    static void start(Context context) {
        if (!started.compareAndSet(false, true)) return;
        final Context app = context.getApplicationContext();
        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "guard-heartbeat-watchdog"); t.setDaemon(true); return t;
        });
        exec.scheduleWithFixedDelay(() -> {
            try { tick(app); } catch (Throwable ignored) { }
        }, 10L, 10L, TimeUnit.SECONDS);
    }

    private static void tick(Context app) {
        long nowWall = System.currentTimeMillis();
        long nowElapsed = android.os.SystemClock.elapsedRealtime();
        long hbElapsed = ShieldEngine.lastHeartbeatElapsed;
        long hbWall = hbElapsed > 0L ? nowWall - Math.max(0L, nowElapsed - hbElapsed) : 0L;
        boolean serviceRunning = GuardService.isServiceRunning();
        boolean manualStop = FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY);
        boolean autoRestart = FeatureFlags.get(app, FeatureFlags.WATCHDOG_RESTART);
        long[] history = WatchdogStore.recentRestartTimes(app);
        WatchdogPolicy.Action action = WatchdogPolicy.decide(nowWall, hbWall, serviceRunning, manualStop, autoRestart, history, history.length);
        if (action == WatchdogPolicy.Action.RECORD_ONLY) {
            if (nowWall - lastStaleEventAt >= 300000L) {
                lastStaleEventAt = nowWall;
                WatchdogStore.recordEvent(app, "HEARTBEAT_STALE", "serviceRunning=" + serviceRunning + ", ageMs=" + (nowWall - hbWall), false);
            }
        } else if (action == WatchdogPolicy.Action.RECOVER) {
            long age = nowWall - hbWall;
            lastStaleEventAt = nowWall;
            try {
                GuardService.start(app);
                WatchdogStore.recordEvent(app, "SERVICE_RESTART_ATTEMPT", "heartbeatAgeMs=" + age, true);
            } catch (Throwable t) {
                WatchdogStore.recordEvent(app, "SERVICE_RESTART_FAILED", t.getClass().getSimpleName(), false);
            }
        }
    }

    private GuardWatchdog() {}
}
