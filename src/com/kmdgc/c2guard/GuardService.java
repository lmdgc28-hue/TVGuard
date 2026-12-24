package com.kmdgc.c2guard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * 轻量前台巡检服务：保证用户退出面板后引擎仍按 INTERVAL 周期巡检。
 * 使用 IMPORTANCE_MIN 静默通道，不弹窗、不发声；无任何解码器或系统进程操作。
 */
public class GuardService extends Service {
    private static final String TAG = "ShieldEngine";
    private static final String CH = "shield_guard_bg";
    private static final int NID = 62;
    private static volatile boolean serviceRunning = false;
    private boolean fgStarted = false;

    static boolean isServiceRunning() { return serviceRunning; }

    public static void start(Context ctx) {
        try {
            Intent it = new Intent(ctx, GuardService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(it);
            else ctx.startService(it);
        } catch (Throwable t) {
            Log.w(TAG, "GuardService.start failed: " + t);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        boolean ok = false;
        try {
            String chName = "后台流畅守护";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) {
                    NotificationChannel ch = new NotificationChannel(CH, chName, NotificationManager.IMPORTANCE_MIN);
                    ch.setShowBadge(false);
                    nm.createNotificationChannel(ch);
                }
            }
            Intent open = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE : PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setContentTitle("TV 流畅守护")
                    .setContentText("后台内存与交换压力守护中")
                    .setOngoing(true)
                    .setPriority(Notification.PRIORITY_MIN)
                    .setContentIntent(pi);
            startForeground(NID, b.build());
            ok = true;
        } catch (Throwable t) {
            Log.e(TAG, "GuardService startForeground failed", t);
        }
        if (!ok) {
            // 未成功挂起前台服务就不要留下「看似守护、实际不跑」的半活服务。
            try { stopSelf(); } catch (Throwable ignored) {}
            return;
        }
        fgStarted = true;
        serviceRunning = true;
        try { MaintenanceScheduler.sync(this); StandbyTrigger.register(this); } catch (Throwable ignored) {}
        try { BackendCoordinator.get(this).syncState(); } catch (Throwable ignored) {}
        ShieldEngine.get(this).setBackgroundServiceActive(true);
        Log.i(TAG, "GuardService foreground active");
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!fgStarted) return START_NOT_STICKY;
        serviceRunning = true;
        ShieldEngine.get(this).setBackgroundServiceActive(true);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        serviceRunning = false;
        fgStarted = false;
        ShieldEngine.get(this).setBackgroundServiceActive(false);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
