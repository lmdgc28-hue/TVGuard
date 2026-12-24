package com.kmdgc.c2guard;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

/**
 * 跨进程界面桥：运行在默认主进程（与 GuardService / ShieldEngine / Shizuku 同进程），
 * 为运行在独立 :ui 进程的 MainActivity 转发状态快照与命令。
 * 界面退到后台即销毁并退出 :ui 进程，原生渲染/Skia/驱动缓存可 100% 归还系统，主守护进程保持轻量。
 */
public class UiBridgeService extends Service {
    static final int MSG_ATTACH = 1;
    static final int MSG_DETACH = 2;
    static final int MSG_CMD = 3;
    static final int MSG_CFG = 4;

    static final int EVT_STATE = 101;
    static final int EVT_FEEDBACK = 102;
    static final int EVT_PARAM = 103;
    static final int EVT_REPORT = 104;

    private final Handler handler = new Handler(Looper.getMainLooper(), new Handler.Callback() {
        @Override public boolean handleMessage(Message msg) {
            switch (msg.what) {
                case MSG_ATTACH:
                    clearClient();
                    client = msg.replyTo;
                    if (client != null) {
                        clientBinder = client.getBinder();
                        try { clientBinder.linkToDeath(clientDeath, 0); } catch (Throwable t) { clearClient(); return true; }
                    }
                    // 重绑确保拿到最新快照与最近 20 秒内的反馈提示
                    engine().attachUi(engineListener);
                    return true;
                case MSG_DETACH:
                    if (client == null || msg.replyTo == null || msg.replyTo.equals(client)) {
                        clearClient();
                    }
                    return true;
                case MSG_CMD: {
                    Bundle b = msg.getData();
                    String cmd = b.getString("cmd", "");
                    long reqId = b.getLong("reqId", 0L);
                    engine().requestCommand(reqId, cmd);
                    return true;
                }
                case MSG_CFG: {
                    Bundle b = msg.getData();
                    String key = b.getString("key", "");
                    String val = b.getString("value", "");
                    long reqId = b.getLong("reqId", 0L);
                    engine().requestSetCfg(reqId, key, val);
                    return true;
                }
                default:
                    return false;
            }
        }
    });
    private final Messenger messenger = new Messenger(handler);
    private volatile Messenger client;
    private volatile IBinder clientBinder;
    private ShieldEngine engine;

    private final IBinder.DeathRecipient clientDeath = new IBinder.DeathRecipient() {
        @Override public void binderDied() {
            clearClient();
        }
    };

    private void clearClient() {
        IBinder b = clientBinder;
        client = null;
        clientBinder = null;
        if (b != null) try { b.unlinkToDeath(clientDeath, 0); } catch (Throwable ignored) {}
        engine().detachUi(engineListener);
    }

    private ShieldEngine engine() {
        if (engine == null) engine = ShieldEngine.get(getApplicationContext());
        return engine;
    }

    private void send(Message m) {
        Messenger c = client;
        if (c == null) { m.recycle(); return; }
        try {
            c.send(m);
        } catch (RemoteException e) {
            m.recycle();
            clearClient();
        }
    }

    private final ShieldEngine.EngineListener engineListener = new ShieldEngine.EngineListener() {
        @Override public void onEngineState(GuardState st) {
            Message m = Message.obtain(null, EVT_STATE);
            Bundle b = new Bundle();
            b.putSerializable("st", st);
            m.setData(b);
            send(m);
        }
        @Override public void onEngineFeedback(String msg) {
            Message m = Message.obtain(null, EVT_FEEDBACK);
            Bundle b = new Bundle();
            b.putString("msg", msg);
            m.setData(b);
            send(m);
        }
        @Override public void onEngineParamResult(long reqId, String key, boolean ok, String code) {
            Message m = Message.obtain(null, EVT_PARAM);
            Bundle b = new Bundle();
            b.putLong("reqId", reqId);
            b.putString("key", key);
            b.putBoolean("ok", ok);
            b.putString("code", code);
            m.setData(b);
            send(m);
        }
        @Override public void onEngineReport(String content) {
            Message m = Message.obtain(null, EVT_REPORT);
            Bundle b = new Bundle();
            b.putString("content", content);
            m.setData(b);
            send(m);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        engine();
    }

    @Override public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override public boolean onUnbind(Intent intent) {
        clearClient();
        return false;
    }

    @Override public void onDestroy() {
        if (engine != null) clearClient();
        super.onDestroy();
    }
}
