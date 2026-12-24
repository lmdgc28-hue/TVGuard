package com.kmdgc.c2guard;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SHIELD 专版数据仓库（跨进程客户端）：UI 在独立 :ui 进程运行，通过 Messenger 绑定主进程
 * UiBridgeService 与 ShieldEngine 交互，不依赖 root。保留 v6.0 UI 回调接口与精确请求 ID 回执。
 */
final class StateRepository {
    interface Listener {
        void onState(GuardState state);
        void onFeedback(String message);
        void onParamResult(long reqId, String key, boolean ok, String msgCode);
        void onReport(String content);
        void onInstalledApps(List<String[]> apps);
    }

    private final Context appCtx;
    private final PackageManager pm;
    private final Listener listener;
    private final HandlerThread appsThread;
    private final Handler appsIo;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicLong idGen = new AtomicLong(System.currentTimeMillis() * 1000L);
    private volatile boolean loadingApps = false;
    private volatile boolean attached = false;
    private volatile boolean bound = false;
    private Messenger serviceMessenger = null;
    private final java.util.ArrayDeque<Message> pendingMsgs = new java.util.ArrayDeque<>();

    private final Handler localHandler = new Handler(Looper.getMainLooper(), new Handler.Callback() {
        @Override public boolean handleMessage(Message msg) {
            if (!attached) return true;
            Bundle b = msg.getData();
            switch (msg.what) {
                case UiBridgeService.EVT_STATE:
                    GuardState st = (GuardState) b.getSerializable("st");
                    if (st != null) listener.onState(st);
                    return true;
                case UiBridgeService.EVT_FEEDBACK:
                    listener.onFeedback(b.getString("msg", ""));
                    return true;
                case UiBridgeService.EVT_PARAM:
                    listener.onParamResult(b.getLong("reqId", 0L), b.getString("key", ""), b.getBoolean("ok", false), b.getString("code", ""));
                    return true;
                case UiBridgeService.EVT_REPORT:
                    listener.onReport(b.getString("content", ""));
                    return true;
                default:
                    return false;
            }
        }
    });
    private final Messenger localMessenger = new Messenger(localHandler);

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            serviceMessenger = new Messenger(service);
            if (attached) {
                sendSimple(UiBridgeService.MSG_ATTACH);
                flushPending();
            }
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            serviceMessenger = null;
        }
    };

    StateRepository(Context context, Listener listener) {
        this.appCtx = context.getApplicationContext();
        this.pm = appCtx.getPackageManager();
        this.listener = listener;
        appsThread = new HandlerThread("shield-apps-load");
        appsThread.start();
        appsIo = new Handler(appsThread.getLooper());
    }

    private void sendSimple(int what) {
        Messenger sm = serviceMessenger;
        if (sm == null) return;
        Message m = Message.obtain(null, what);
        if (what == UiBridgeService.MSG_ATTACH) m.replyTo = localMessenger;
        try { sm.send(m); } catch (Exception ignored) {}
    }

    void start() {
        if (!attached) {
            attached = true;
            if (serviceMessenger != null && bound) {
                sendSimple(UiBridgeService.MSG_ATTACH);
            } else if (!bound) {
                try {
                    Intent i = new Intent(appCtx, UiBridgeService.class);
                    bound = appCtx.bindService(i, conn, Context.BIND_AUTO_CREATE);
                } catch (Exception ignored) {}
            }
        }
        loadInstalledAppsAsync(false);
    }

    void stop() {
        attached = false;
        if (serviceMessenger != null) sendSimple(UiBridgeService.MSG_DETACH);
        if (bound) {
            try { appCtx.unbindService(conn); } catch (Exception ignored) {}
            bound = false;
        }
        serviceMessenger = null;
        clearPending(); // 退出页面后不再补发排队中的清理/配置命令，避免过时动作突然生效
    }

    private void clearPending() {
        while (!pendingMsgs.isEmpty()) {
            Message m = pendingMsgs.pollFirst();
            if (m != null) m.recycle();
        }
    }

    private void flushPending() {
        Messenger sm = serviceMessenger;
        if (sm == null || !attached) return;
        while (!pendingMsgs.isEmpty()) {
            Message m = pendingMsgs.pollFirst();
            if (m == null) continue;
            try { sm.send(m); } catch (Exception e) { m.recycle(); return; }
            m.recycle();
        }
    }

    private void sendOrQueue(Message m) {
        Messenger sm = serviceMessenger;
        if (sm != null && attached) {
            try { sm.send(m); m.recycle(); return; } catch (Exception ignored) {}
        }
        if (!attached) { m.recycle(); return; }
        if (pendingMsgs.size() >= 16) { Message old = pendingMsgs.pollFirst(); if (old != null) old.recycle(); }
        pendingMsgs.offerLast(m);
    }

    void release() {
        stop();
        main.removeCallbacksAndMessages(null);
        appsIo.removeCallbacksAndMessages(null);
        appsThread.quitSafely();
    }

    long sendCommand(final String command) {
        final long reqId = idGen.incrementAndGet();
        Message m = Message.obtain(null, UiBridgeService.MSG_CMD);
        Bundle b = new Bundle();
        b.putLong("reqId", reqId);
        b.putString("cmd", command);
        m.setData(b);
        sendOrQueue(m);
        return reqId;
    }

    long sendSetCfg(final String key, final String value) {
        final long reqId = idGen.incrementAndGet();
        Message m = Message.obtain(null, UiBridgeService.MSG_CFG);
        Bundle b = new Bundle();
        b.putLong("reqId", reqId);
        b.putString("key", key);
        b.putString("value", value);
        m.setData(b);
        sendOrQueue(m);
        return reqId;
    }

    void loadInstalledAppsAsync(final boolean force) {
        if (loadingApps && !force) return;
        loadingApps = true;
        appsIo.post(new Runnable() {
            @Override public void run() {
                final List<String[]> out = new ArrayList<>();
                try {
                    List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                    Map<String, String[]> tmp = new HashMap<>();
                    for (ApplicationInfo ai : apps) {
                        String pkg = ai.packageName;
                        if (pkg == null || pkg.length() == 0) continue;
                        if (pm.getLaunchIntentForPackage(pkg) == null) continue;
                        String label;
                        try { label = pm.getApplicationLabel(ai).toString(); } catch (Exception e) { label = pkg; }
                        boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                        tmp.put(pkg, new String[]{pkg, label, isSys ? "1" : "0"});
                    }
                    List<String[]> list = new ArrayList<>(tmp.values());
                    Collections.sort(list, new Comparator<String[]>() {
                        @Override public int compare(String[] a, String[] b) {
                            if (!a[2].equals(b[2])) return a[2].equals("0") ? -1 : 1;
                            return a[1].compareToIgnoreCase(b[1]);
                        }
                    });
                    out.addAll(list);
                } catch (Exception ignored) {}
                loadingApps = false;
                main.post(new Runnable() {
                    @Override public void run() { if (attached) listener.onInstalledApps(out); }
                });
            }
        });
    }
}
