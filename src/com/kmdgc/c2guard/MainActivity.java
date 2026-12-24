package com.kmdgc.c2guard;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Window;
import android.view.WindowManager;

import java.util.List;

/**
 * 精简入口 Activity：窗口、生命周期、按需权限与数据/视图绑定。
 */
public class MainActivity extends Activity {
    private static final int REQ_BT = 42;
    private DashboardView view;
    private StateRepository repository;
    private Palette palette;
    private AppSettings prefs;
    private String pendingBtCommand = null;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);

        prefs = new AppSettings(this);
        palette = new Palette();

        view = new DashboardView(this, palette, prefs);
        repository = new StateRepository(this, new StateRepository.Listener() {
            @Override public void onState(GuardState state) { view.onState(state); }
            @Override public void onFeedback(String message) { view.onFeedback(message); }
            @Override public void onParamResult(long reqId, String key, boolean ok, String msgCode) { view.onParamResult(reqId, key, ok, msgCode); }
            @Override public void onReport(String content) { view.onReport(content); }
            @Override public void onInstalledApps(List<String[]> apps) { view.onInstalledApps(apps); }
        });

        view.setBridge(new DashboardView.Bridge() {
            @Override public long sendCommand(String cmd) {
                if (needsBtPermission(cmd)) return requestBtPermissionThen(cmd);
                return repository.sendCommand(cmd);
            }
            @Override public long sendSetCfg(String key, String value) { return repository.sendSetCfg(key, value); }
            @Override public void ensureApps() { repository.loadInstalledAppsAsync(true); }
        });
        setContentView(view);
        GuardService.start(this);
    }

    private boolean needsBtPermission(String cmd) {
        return "bt_pick".equals(cmd) || "bt_connect".equals(cmd) || "bt_auto_on".equals(cmd);
    }

    private long requestBtPermissionThen(String cmd) {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            pendingBtCommand = cmd;
            try {
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT);
                return 0L;
            } catch (Throwable t) {
                pendingBtCommand = null;
                view.onFeedback("蓝牙权限申请失败：" + t.getClass().getSimpleName());
                return -1L;
            }
        }
        return repository.sendCommand(cmd);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_BT) return;
        String cmd = pendingBtCommand;
        pendingBtCommand = null;
        if (grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (cmd != null && repository != null) repository.sendCommand(cmd);
        } else if (view != null) {
            view.onFeedback("未授予蓝牙权限，已取消本次音箱操作（不影响内存守护）");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        view.startAnimation();
        repository.start();
    }

    @Override protected void onPause() {
        repository.stop();
        view.stopAnimation();
        super.onPause();
    }

    @Override protected void onStop() {
        super.onStop();
        if (!isFinishing() && pendingBtCommand == null) finish();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_MODERATE) Wallpapers.trimMemory();
    }

    @Override protected void onDestroy() {
        if (repository != null) { repository.release(); repository = null; }
        if (view != null) { view.release(); view = null; }
        Wallpapers.trimMemory();
        super.onDestroy();
        // 独立 :ui 进程销毁后彻底退出；若界面正打开系统蓝牙权限弹窗导致 onStop，onDestroy 杀进程会中断授权结果，
        // 因此等待权限弹窗期间（pendingBtCommand != null）不主动结束进程，由系统自然回收或由下次返回清理。
        if (!isChangingConfigurations() && pendingBtCommand == null) {
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }
}
