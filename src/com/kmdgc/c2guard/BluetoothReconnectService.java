package com.kmdgc.c2guard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.Set;

public class BluetoothReconnectService extends Service {
    private String targetAddress() { return BtTargets.getSavedMac(this); }
    private final Handler handler = new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothA2dp a2dp;
    private boolean receiverRegistered;
    private int attemptGeneration = 0;
    private boolean attemptActive = false;
    private String speakerDevAddress = null;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (d == null || speakerDevAddress == null || !speakerDevAddress.equalsIgnoreCase(d.getAddress())) return;
            int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
            if (state == BluetoothProfile.STATE_CONNECTED && attemptActive) finishResult("connected");
        }
    };
    private final BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            a2dp = (BluetoothA2dp) proxy;
            connectAttempt();
        }
        @Override public void onServiceDisconnected(int profile) { a2dp = null; }
    };

    @Override public void onCreate() {
        super.onCreate();
        startNotification();
        BluetoothManager manager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        adapter = manager == null ? null : manager.getAdapter();
        IntentFilter filter = new IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        try { registerReceiver(receiver, filter); receiverRegistered = true; } catch (Exception ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Fresh attempt supersedes any previous one cleanly (cancels stale 45s timeout)
        attemptGeneration++;
        handler.removeCallbacks(timeout);
        attemptActive = true;
        if (adapter == null || !adapter.isEnabled()) {
            finishResult("bluetooth_off_or_unavailable");
            return START_NOT_STICKY;
        }
        if (a2dp != null) {
            try { adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp); } catch (Exception ignored) {}
            a2dp = null;
        }
        handler.postDelayed(timeout, 45000);
        if (!adapter.getProfileProxy(this, listener, BluetoothProfile.A2DP)) {
            finishResult("a2dp_proxy_failed");
        }
        return START_NOT_STICKY;
    }

    private void connectAttempt() {
        if (!attemptActive || a2dp == null || adapter == null) return;
        try {
            BluetoothDevice target = BtTargets.resolve(this, adapter);
            if (target == null) { finishResult("speaker_not_bonded"); return; }
            speakerDevAddress = target.getAddress();
            if (a2dp.getConnectionState(target) == BluetoothProfile.STATE_CONNECTED) { finishResult("already_connected"); return; }
            Method method = BluetoothA2dp.class.getDeclaredMethod("connect", BluetoothDevice.class);
            method.setAccessible(true);
            Object ok = method.invoke(a2dp, target);
            if (Boolean.FALSE.equals(ok)) {
                // Rejected is terminal immediately; never overwrite with a later timeout.
                finishResult("connect_rejected");
            } else {
                writeResult("connect_requested");
            }
        } catch (Throwable e) {
            finishResult("connect_error_" + e.getClass().getSimpleName());
        }
    }

    private final Runnable timeout = new Runnable() { @Override public void run() { finishResult("connect_timeout"); } };
    private void startNotification() {
        String channel = "c2_bt_reconnect";
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(channel, "蓝牙音频回连", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, channel);
        } else b = new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle("蓝牙音箱回连").setContentText("正在检查蓝牙音箱连接").setOngoing(true);
        startForeground(41, b.build());
    }
    private void finishResult(String result) {
        if (!attemptActive) return;
        attemptActive = false;
        handler.removeCallbacks(timeout);
        writeResult(result);
        stopForeground(true);
        stopSelf();
    }
    private void writeResult(String result) {
        File tmp = new File(getFilesDir(), "bt_result.txt.tmp");
        File dst = new File(getFilesDir(), "bt_result.txt");
        try {
            FileOutputStream out = new FileOutputStream(tmp, false);
            out.write(("bt_ts=" + System.currentTimeMillis() + "\nresult=" + result + "\n").getBytes("UTF-8"));
            out.getFD().sync();
            out.close();
            tmp.renameTo(dst);
        } catch (Exception ignored) {
            try { tmp.delete(); } catch (Exception ignored2) {}
        }
    }
    @Override public void onDestroy() {
        attemptActive = false;
        handler.removeCallbacksAndMessages(null);
        if (receiverRegistered) try { unregisterReceiver(receiver); } catch (Exception ignored) {}
        if (adapter != null && a2dp != null) try { adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp); } catch (Exception ignored) {}
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
