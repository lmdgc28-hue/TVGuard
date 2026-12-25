package com.kmdgc.c2guard;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;
import android.widget.FrameLayout;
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
    private volatile GuardState latestGuardState;
    private volatile String lastFeedback = "";
    private volatile long lastFeedbackAt;
    private AppSettings prefs;
    private String pendingBtCommand = null;
    private DiagnosticPanel diagnostics;
    private FrameLayout hudLayer, contentRoot;
    private boolean pendingDiagnosticExport, exportInProgress, resumed;
    private static final int REQ_DIAGNOSTIC_EXPORT = 43;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);

        UiTokens.initTypefaces(this);
        FontStyle.init(this);
        prefs = new AppSettings(this);
        Params.localizeDiagnostics(this);
        palette = new Palette();

        view = new DashboardView(this, palette, prefs);
        repository = new StateRepository(this, new StateRepository.Listener() {
            @Override public void onState(GuardState state) { latestGuardState = state; view.onState(state); }
            @Override public void onFeedback(String message) { lastFeedback = message; lastFeedbackAt = android.os.SystemClock.elapsedRealtime(); view.onFeedback(message); }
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
            @Override public void openDiagnostics(boolean reducedMotion) {
                openDiagnosticPanel(DiagnosticPanel.OVERVIEW, reducedMotion);
            }
            @Override public void openDiagnosticsPage(int page, boolean reducedMotion) {
                openDiagnosticPanel(page, reducedMotion);
            }
        });
        contentRoot = new FrameLayout(this);
        contentRoot.addView(view, new FrameLayout.LayoutParams(-1, -1));
        hudLayer = new FrameLayout(this);
        hudLayer.setFocusable(false); hudLayer.setFocusableInTouchMode(false);
        hudLayer.setClickable(false); hudLayer.setLongClickable(false);
        hudLayer.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        contentRoot.addView(hudLayer, new FrameLayout.LayoutParams(-1, -1));
        setContentView(contentRoot);
        // 顶部 Avail 浮层已按用户要求移除：启动时强制关闭 HUD 开关，不再创建浮层视图
        if (FeatureFlags.get(this, FeatureFlags.HUD)) FeatureFlags.set(this, FeatureFlags.HUD, false);
        GuardService.start(this);
        if (savedInstanceState == null) view.post(this::openStartupTarget);
    }

    private void openStartupTarget() {
        int p = getIntent().getIntExtra("diag_page", -99);
        if (p >= -1 && p <= 8) {
            if (p != DiagnosticPanel.INTRO) DiagnosticPanel.preferences(this).edit().putBoolean("intro", false).apply();
            getIntent().removeExtra("diag_page");
            openDiagnosticPanel(p, false);
            return;
        }
        checkDiagnosticStartup();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!intent.hasExtra("diag_page")) return;
        int p = intent.getIntExtra("diag_page", DiagnosticPanel.OVERVIEW);
        intent.removeExtra("diag_page");
        if (p < -1 || p > 8) return;
        if (p != DiagnosticPanel.INTRO) DiagnosticPanel.preferences(this).edit().putBoolean("intro", false).apply();
        // onNewIntent may run while paused (repository attached=false); start bridge before rendering page so initial panel_* commands are queued instead of dropped.
        if (repository != null) repository.start();
        if (diagnostics != null) { diagnostics.dismiss(); diagnostics = null; }
        openDiagnosticPanel(p, false);
    }

    private void checkDiagnosticStartup() {
        if (!resumed || isFinishing() || isDestroyed() || diagnostics != null) return;
        if (DiagnosticPanel.preferences(this).getBoolean("intro", true)) {
            openDiagnosticPanel(DiagnosticPanel.INTRO, true);
            return;
        }
        new Thread(() -> {
            boolean unseen = CrashJournal.hasUnseen(getApplicationContext());
            if (unseen) runOnUiThread(() -> {
                if (resumed && !isFinishing() && !isDestroyed() && diagnostics == null)
                    openDiagnosticPanel(DiagnosticPanel.CRASHES, true);
            });
        }, "diagnostic-startup").start();
    }

    private void openDiagnosticPanel(int page, boolean reducedMotion) {
        if (diagnostics != null || isFinishing() || isDestroyed()) return;
        CrashJournal.event(CrashJournal.Event.DIAGNOSTICS_OPEN);
        diagnostics = new DiagnosticPanel(this, page, reducedMotion);
        diagnostics.show();
        // 诊断全屏页覆盖期间暂停底层主页 Canvas 帧循环（位移推入由窗口层渲染，结束后恢复）
        if (view != null) view.stopAnimation();
    }

    void onDiagnosticsClosed(DiagnosticPanel panel) {
        if (diagnostics == panel) diagnostics = null;
        if (view != null) {
            view.setTranslationX(0f);
            if (resumed) view.startAnimation();
        }
    }

    void attachFullScreenView(android.view.View v) {
        if (contentRoot == null || v == null) return;
        if (v.getParent() != contentRoot) contentRoot.addView(v, new FrameLayout.LayoutParams(-1, -1));
    }

    void detachFullScreenView(android.view.View v) {
        if (contentRoot != null && v != null && v.getParent() == contentRoot) contentRoot.removeView(v);
    }

    android.view.View dashboardContentView() { return view; }

    @Override public void onBackPressed() {
        if (diagnostics != null) {
            if (diagnostics.handleBackPressed()) return;
            if (!isFinishing()) super.onBackPressed();
            return;
        }
        super.onBackPressed();
    }

    void requestDiagnosticExport() {
        if (pendingDiagnosticExport) return;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, getString(R.string.diag_export_name) + "-" + System.currentTimeMillis() + ".zip");
        try {
            pendingDiagnosticExport = true;
            startActivityForResult(intent, REQ_DIAGNOSTIC_EXPORT);
        } catch (RuntimeException e) {
            pendingDiagnosticExport = false;
            startExport(null); // SAF unavailable: automatically degrade to app-private directory.
        }
    }

    void exportDiagnosticsToPrivate() {
        if (!exportInProgress) startExport(null);
    }

    Palette paletteInstance() { return palette; }
    FrameLayout hudContainer() { return hudLayer; }
    GuardState currentGuardState() { return latestGuardState; }
    String lastFeedbackMessage() { return lastFeedback == null ? "" : lastFeedback; }
    long lastFeedbackElapsed() { return lastFeedbackAt; }

    long sendCommandFromPanel(String cmd) {
        if (repository == null || cmd == null) return -1L;
        return repository.sendCommand(cmd);
    }

    void toggleMinimalHud() {
        FeatureFlags.set(this, FeatureFlags.HUD, false);
    }

    void setHudShown(boolean on) {
        // 顶部浮层已移除：无论开关请求如何都保持关闭，避免再出现遮挡标题的 Avail 条
        FeatureFlags.set(this, FeatureFlags.HUD, false);
    }

    private void startExport(final Uri uri) {
        exportInProgress = true;
        final android.content.Context app = getApplicationContext();
        Toast.makeText(this, R.string.diag_exporting, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            long reqStart = System.currentTimeMillis();
            try {
                sendCommandFromPanel("panel_export_prepare");
                java.io.File st = new java.io.File(app.getFilesDir(), "diagnostics/ui/status.json");
                for (int i = 0; i < 24; i++) {
                    if (st.isFile() && st.lastModified() >= reqStart - 500L) break;
                    Thread.sleep(250L);
                }
            } catch (Throwable ignored) {}
            try { DiagnosticExporter.write(app, uri); } catch (Throwable ignored) { }
            final DiagnosticExporter.ExportOutcome outcome = DiagnosticExporter.lastOutcome;
            runOnUiThread(() -> {
                exportInProgress = false;
                if (isFinishing() || isDestroyed()) return;
                if (outcome == null || !outcome.ok) {
                    Toast.makeText(this, R.string.diag_save_failed, Toast.LENGTH_LONG).show();
                    return;
                }
                IosDialog.show(this, getString(R.string.diag_export_done_title),
                        getString(R.string.diag_export_done_msg, outcome.pathHint), null,
                        getString(R.string.diag_share), getString(R.string.diag_close),
                        () -> shareExport(outcome), null);
            });
        }, "diagnostic-export").start();
    }

    private void shareExport(DiagnosticExporter.ExportOutcome outcome) {
        try {
            Uri shareUri = outcome.uri != null ? outcome.uri : DiagnosticShareProvider.uriFor(outcome.file);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/zip");
            send.putExtra(Intent.EXTRA_STREAM, shareUri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.diag_share)));
        } catch (Throwable t) {
            Toast.makeText(this, getString(R.string.diag_share_failed_path, outcome.pathHint), Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_DIAGNOSTIC_EXPORT) return;
        pendingDiagnosticExport = false;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        startExport(data.getData());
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
        resumed = true;
        if (repository != null) repository.start();
        if (diagnostics != null) diagnostics.resume();
        view.startAnimation();
    }

    @Override protected void onPause() {
        resumed = false;
        if (diagnostics != null) diagnostics.pause();
        repository.stop();
        view.stopAnimation();
        super.onPause();
    }

    @Override protected void onStop() {
        super.onStop();
        if (!isFinishing() && pendingBtCommand == null && !pendingDiagnosticExport && !exportInProgress) finish();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_MODERATE) Wallpapers.trimMemory();
    }

    @Override protected void onDestroy() {
        if (diagnostics != null) diagnostics.dismiss();
        if (repository != null) { repository.release(); repository = null; }
        if (view != null) { view.release(); view = null; }
        Wallpapers.trimMemory();
        super.onDestroy();
        // 独立 :ui 进程销毁后彻底退出；若界面正打开系统蓝牙权限弹窗导致 onStop，onDestroy 杀进程会中断授权结果，
        // 因此等待权限弹窗期间（pendingBtCommand != null）不主动结束进程，由系统自然回收或由下次返回清理。
        if (!isChangingConfigurations() && pendingBtCommand == null && !pendingDiagnosticExport && !exportInProgress) {
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }
}
