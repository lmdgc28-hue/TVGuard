package com.kmdgc.c2guard;

/** Pure watchdog decision rules: bounded restarts, cooldown and manual-stop respect. */
final class WatchdogPolicy {
    static final long STALE_MS = 45_000L;
    static final long COOLDOWN_MS = 5L * 60 * 1000L;
    static final long WINDOW_MS = 60L * 60 * 1000L;
    static final int MAX_RESTARTS_PER_HOUR = 3;

    enum Action { HEALTHY, RECORD_ONLY, COOLDOWN, RECOVER }

    static Action decide(long now, long lastHeartbeatAt, boolean serviceRunning, boolean manualMaintenanceStopped,
                         boolean autoRestartEnabled, long[] restartHistory, int historyCount) {
        if (manualMaintenanceStopped || lastHeartbeatAt <= 0L) return Action.HEALTHY;
        long age = now - lastHeartbeatAt;
        if (age < STALE_MS && (serviceRunning || !autoRestartEnabled)) return Action.HEALTHY;
        if (age < STALE_MS) return Action.HEALTHY;
        if (!autoRestartEnabled) return Action.RECORD_ONLY;
        int recent = 0;
        long newest = 0L;
        for (int i = 0; i < historyCount; i++) {
            if (now - restartHistory[i] <= WINDOW_MS) { recent++; if (restartHistory[i] > newest) newest = restartHistory[i]; }
        }
        if (recent >= MAX_RESTARTS_PER_HOUR || newest > 0 && now - newest < COOLDOWN_MS) return Action.COOLDOWN;
        return Action.RECOVER;
    }

    /** Thermal pressure stretches background patrol interval: moderate x2, severe+ x3 (never below base). */
    static long stretchedIntervalSec(long baseSec, int thermalStatus) {
        long base = Math.max(15L, baseSec);
        if (thermalStatus >= 3) return base * 3L;
        if (thermalStatus == 2) return base * 2L;
        return base;
    }

    private WatchdogPolicy() {}
}
