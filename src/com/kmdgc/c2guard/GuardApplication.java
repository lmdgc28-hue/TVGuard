package com.kmdgc.c2guard;

import android.app.ActivityManager;
import android.app.Application;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * 进程入口兜底：主进程无论因 Service、Receiver 还是 ShizukuProvider 被系统拉起，
 * 都确保 GuardService 进入前台巡检状态，避免只留下一个带 Provider 的 cch-empty 空进程。
 * 独立 :ui 进程跳过此逻辑，保持退后台彻底释放。
 */
public class GuardApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        try { UiTokens.initTypefaces(this); } catch (Throwable ignored) { }
        try { CrashJournal.install(this); } catch (RuntimeException ignored) { }
        if (!isMainProcess()) return;
        try { GuardWatchdog.start(this); } catch (Throwable ignored) {}
        try { MaintenanceScheduler.sync(this); StandbyTrigger.register(this); } catch (Throwable ignored) {}
        Handler main = new Handler(Looper.getMainLooper());
        ensureLater(main, 800L);
        ensureLater(main, 8000L);
        ensureLater(main, 30000L);
    }

    private void ensureLater(final Handler main, long delayMs) {
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (!GuardService.isServiceRunning()) GuardService.start(GuardApplication.this);
            }
        }, delayMs);
    }

    private boolean isMainProcess() {
        String proc = null;
        if (Build.VERSION.SDK_INT >= 28) {
            try { proc = getProcessName(); } catch (Throwable ignored) {}
        }
        if (proc == null) {
            try {
                ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                int myPid = android.os.Process.myPid();
                if (am != null && am.getRunningAppProcesses() != null) {
                    for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
                        if (p != null && p.pid == myPid) { proc = p.processName; break; }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return proc == null || getPackageName().equals(proc);
    }
}
