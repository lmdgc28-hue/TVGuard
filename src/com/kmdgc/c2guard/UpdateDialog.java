package com.kmdgc.c2guard;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 「检查更新」原生玻璃弹窗（OverlayScaffold + GlassDrawable + QrCode）：
 * - 学 Aerial：只展示状态与更新日志，绝不自动下载；下载完成后交系统安装器，禁安装/无浏览器时兜底二维码。
 * - 同版本（仓库 v6.2-universal 为旧上游原版）强制下载时弹出二次确认警告且默认焦点在「取消」，防覆盖定制版。
 */
final class UpdateDialog {
    private final Activity activity;
    private final DiagTheme theme;
    private final UpdateManager mgr;
    private final LinearLayout root;
    private final TextView verView, tagView, statusView, notesView, progressText;
    private final ScrollView notesScroll;
    private final LinearLayout progressRow;
    private final ProgressBar bar;
    private final Button btnPrimary, btnRepo, btnClose;
    private final ImageView qrImage;
    private OverlayScaffold scaffold;
    private String lastNotes = null;
    private Bitmap qrBmp = null;
    private String qrUrlBuilt = "";
    private boolean pendingInstall = false;
    private final UpdateManager.Callback listener = m -> onManagerUpdate(m);

    private UpdateDialog(Activity activity) {
        this.activity = activity;
        this.theme = DiagTheme.resolve(activity);
        this.mgr = UpdateManager.getInstance();
        mgr.currentVersionOf(activity);

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(24), px(20), px(24), px(18));

        // 顶部标题与仓库名
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FontWidgets.Label title = new FontWidgets.Label(activity, 3, UiTokens.FS_TITLE, theme.text, 2);
        title.setText("检查更新");
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView repoTv = label(UpdateManager.REPO_OWNER_NAME, UiTokens.FS_CAPTION, theme.text2, 1);
        head.addView(repoTv);
        root.addView(head, new LinearLayout.LayoutParams(-1, -2));

        // 中部：左侧状态卡 + 更新日志；右侧二维码卡
        LinearLayout mid = new LinearLayout(activity);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(-1, -2);
        midLp.setMargins(0, px(12), 0, 0);
        root.addView(mid, midLp);

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, -2, 1);
        lLp.setMargins(0, 0, px(14), 0);
        mid.addView(left, lLp);

        LinearLayout statusCard = new LinearLayout(activity);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(px(16), px(10), px(16), px(10));
        statusCard.setBackground(glassBg(statusCard, 0, UiTokens.R_LG));
        verView = label("", UiTokens.FS_BODY, theme.text, 1);
        tagView = label("", UiTokens.FS_BODY, theme.text, 1);
        statusView = label("", UiTokens.FS_BODY, theme.accent, 2);
        statusView.setPadding(0, px(4), 0, 0);
        statusCard.addView(verView);
        statusCard.addView(tagView);
        statusCard.addView(statusView);
        left.addView(statusCard, new LinearLayout.LayoutParams(-1, -2));

        TextView notesCap = label("最新 Release 更新说明", UiTokens.FS_CAPTION, theme.text2, 1);
        LinearLayout.LayoutParams nCapLp = new LinearLayout.LayoutParams(-1, -2);
        nCapLp.setMargins(px(4), px(10), 0, px(4));
        left.addView(notesCap, nCapLp);
        notesScroll = new ScrollView(activity);
        notesScroll.setVerticalScrollBarEnabled(true);
        notesScroll.setFocusable(true);
        notesView = label("", UiTokens.FS_CAPTION, theme.text, 0);
        notesView.setLineSpacing(px(2), 1.12f);
        notesView.setPadding(px(10), px(6), px(10), px(6));
        notesScroll.addView(notesView, new ScrollView.LayoutParams(-1, -2));
        notesScroll.setBackground(glassBg(notesScroll, 1, UiTokens.R_MD));
        left.addView(notesScroll, new LinearLayout.LayoutParams(-1, px(96)));

        progressRow = new LinearLayout(activity);
        progressRow.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(-1, -2);
        prLp.setMargins(0, px(10), 0, 0);
        bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(false);
        progressText = label("", UiTokens.FS_CAPTION, theme.accent, 1);
        progressRow.addView(bar, new LinearLayout.LayoutParams(-1, px(8)));
        progressRow.addView(progressText, new LinearLayout.LayoutParams(-1, -2));
        progressRow.setVisibility(View.INVISIBLE); // INVISIBLE 保留固定高度，避免高度锁定的 OverlayScaffold 底部按钮位移
        left.addView(progressRow, prLp);

        // 右侧二维码卡（白底静区保证深色玻璃下也能被手机一扫即中）
        LinearLayout qrCard = new LinearLayout(activity);
        qrCard.setOrientation(LinearLayout.VERTICAL);
        qrCard.setGravity(Gravity.CENTER_HORIZONTAL);
        qrCard.setPadding(px(12), px(12), px(12), px(10));
        qrCard.setBackground(glassBg(qrCard, 1, UiTokens.R_LG));
        qrImage = new ImageView(activity);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrImage.setPadding(px(6), px(6), px(6), px(6));
        GradientDrawable qrBg = new GradientDrawable();
        qrBg.setColor(0xFFFFFFFF);
        qrBg.setCornerRadius(px(10));
        qrImage.setBackground(qrBg);
        qrCard.addView(qrImage, new LinearLayout.LayoutParams(px(136), px(136)));
        TextView qrTip = label("手机扫码查看 Release\n或下载 APK 手动安装", UiTokens.FS_CAPTION, theme.text2, 0);
        qrTip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams qrTipLp = new LinearLayout.LayoutParams(-1, -2);
        qrTipLp.setMargins(0, px(8), 0, 0);
        qrCard.addView(qrTip, qrTipLp);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(px(168), -2);
        qrLp.gravity = Gravity.TOP;
        mid.addView(qrCard, qrLp);

        // 底部按钮行
        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
        bLp.setMargins(0, px(16), 0, 0);
        root.addView(btns, bLp);

        btnPrimary = makeBtn("检查中…");
        btnRepo = makeBtn("打开仓库 Release");
        btnClose = makeBtn("关闭");
        stylePrimary(btnPrimary, true);
        btnPrimary.setText("检查中…");

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, px(42), 1);
        b1.setMargins(0, 0, px(6), 0);
        btns.addView(btnPrimary, b1);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, px(42), 1);
        b2.setMargins(px(4), 0, px(4), 0);
        btns.addView(btnRepo, b2);
        LinearLayout.LayoutParams b3 = new LinearLayout.LayoutParams(0, px(42), 1);
        b3.setMargins(px(6), 0, 0, 0);
        btns.addView(btnClose, b3);

        btnRepo.setOnClickListener(v -> mgr.openReleasePage(activity, mgr.releaseHtmlUrl));
        btnClose.setOnClickListener(v -> { if (scaffold != null) scaffold.dismiss(); });
        btnPrimary.setOnClickListener(v -> onPrimaryClick());

        scaffold = OverlayScaffold.modal(activity, theme, root, 0.62f, 0.88f);
        scaffold.setOnDismissed(() -> mgr.removeListener(listener));
        scaffold.show(btnPrimary);
        mgr.addListener(listener);
        mgr.checkNow(activity, listener, false);
        renderState();
        updateQrImage();
    }

    static void show(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        new UpdateDialog(activity);
    }

    private int px(float canvasUnits) {
        return Math.round(canvasUnits * activity.getResources().getDisplayMetrics().widthPixels / UiConfig.W);
    }

    private TextView label(String text, float canvasSize, int color, int weight) {
        FontWidgets.Label tv = new FontWidgets.Label(activity, 3, canvasSize, color, weight);
        tv.setText(text);
        return tv;
    }

    private android.graphics.drawable.Drawable glassBg(View v, int mode, int radiusDp) {
        if (theme.glass) return new GlassDrawable(v, activity instanceof MainActivity ? ((MainActivity) activity).paletteInstance() : null, theme, mode, px(radiusDp));
        GradientDrawable g = new GradientDrawable();
        g.setColor(theme.card);
        g.setCornerRadius(px(radiusDp));
        g.setStroke(Math.max(2, px(1)), theme.sep);
        return g;
    }

    private Button makeBtn(String text) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setClickable(true);
        b.setStateListAnimator(null);
        b.setMinHeight(0); b.setMinimumHeight(0); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setPadding(px(8), 0, px(8), 0);
        b.setGravity(Gravity.CENTER);
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        UiTokens.applyText(activity, b, UiTokens.FS_BODY, theme.text, 1);
        styleSecondary(b);
        b.setOnFocusChangeListener((v, f) -> styleSecondary((Button) v));
        return b;
    }

    private void stylePrimary(Button b, boolean enabled) {
        UiTokens.applyText(activity, b, UiTokens.FS_BODY, enabled ? 0xFFFFFFFF : 0xD8FFFFFF, 2);
        GradientDrawable g = new GradientDrawable();
        g.setColor(enabled ? 0xFF0057C2 : 0x7A0057C2); // 与白色文字对比 ≥4.5:1
        g.setCornerRadius(px(14));
        b.setBackground(g);
        b.setAlpha(enabled ? 1f : 0.8f);
        b.setOnFocusChangeListener((v, f) -> {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(enabled ? (f ? 0xFF00489E : 0xFF0057C2) : 0x7A0057C2);
            bg.setCornerRadius(px(14));
            if (f) bg.setStroke(Math.max(2, px(1.6f)), theme.light ? 0xFF00489E : 0xFFFFFFFF);
            b.setBackground(bg);
        });
    }

    private void styleSecondary(Button b) {
        b.setTextColor(theme.text);
        GradientDrawable g = new GradientDrawable();
        g.setColor(theme.glass ? (theme.light ? 0x66FFFFFF : 0x4D2A3140) : theme.inset);
        g.setCornerRadius(px(14));
        boolean f = b.isFocused();
        g.setStroke(Math.max(2, px(1.4f)), f ? (theme.light ? 0xFF0057C2 : 0xFF64D2FF) : theme.cardStroke);
        b.setBackground(g);
    }

    private void onManagerUpdate(UpdateManager m) {
        if (scaffold == null || !scaffold.isShowing()) return;
        renderState();
        if (m.state == UpdateManager.DOWNLOADED && pendingInstall) {
            pendingInstall = false;
            if (mgr.downloadedFile != null) mgr.installApk(activity, mgr.downloadedFile);
        } else if (m.state == UpdateManager.ERROR || m.state == UpdateManager.UP_TO_DATE || m.state == UpdateManager.AVAILABLE) {
            if (m.state != UpdateManager.DOWNLOADING) pendingInstall = false;
        }
    }

    private void onPrimaryClick() {
        int s = mgr.state;
        if (s == UpdateManager.IDLE || s == UpdateManager.ERROR) {
            mgr.checkNow(activity, listener, true);
        } else if (s == UpdateManager.UP_TO_DATE) {
            // 同版本：仅当用户明确确认后才下载上游正式版（默认焦点在取消）
            IosDialog.show(activity, "下载并覆盖为仓库正式版？",
                    "当前本地版本号已与仓库最新 Release（" + (mgr.latestTag.isEmpty() ? UpdateManager.FALLBACK_TAG : mgr.latestTag) + "）一致。\n" +
                    "注意：仓库原版正式版不包含本机后续新增的磨砂玻璃、粗体字体与调色盘等定制功能，覆盖后这些定制将失效。\n\n确认要下载仓库原版正式版 APK 吗？",
                    null, "确认下载原版", "取消", () -> startDownloadFlow(true), null);
        } else if (s == UpdateManager.AVAILABLE) {
            startDownloadFlow(true);
        } else if (s == UpdateManager.DOWNLOADED && mgr.downloadedFile != null) {
            mgr.installApk(activity, mgr.downloadedFile);
        }
    }

    private void startDownloadFlow(boolean autoInstallAfter) {
        pendingInstall = autoInstallAfter;
        mgr.startDownload(activity, null);
    }

    private void renderState() {
        String cv = mgr.currentVersion.isEmpty() ? "6.2-universal" : mgr.currentVersion;
        verView.setText("当前版本 v" + (cv.startsWith("v") ? cv.substring(1) : cv));
        String tagLine = "最新 Release：" + (mgr.latestTag.isEmpty() ? "查询中…" : mgr.latestTag);
        if (!mgr.releaseName.isEmpty() && !mgr.releaseName.equals(mgr.latestTag)) tagLine += " · " + mgr.releaseName;
        tagView.setText(tagLine);

        int st = mgr.state;
        String statusStr;
        int statusColor;
        String btnStr;
        boolean btnEnabled = true;
        switch (st) {
            case UpdateManager.CHECKING:
                statusStr = "正在连接 GitHub 检查最新 Release…";
                statusColor = theme.light ? 0xFF0057C2 : 0xFF64D2FF;
                btnStr = "检查中…"; btnEnabled = false;
                break;
            case UpdateManager.UP_TO_DATE:
                statusStr = "版本号已与仓库最新正式版（" + mgr.latestTag + "）一致";
                statusColor = theme.green;
                btnStr = "下载仓库原版 APK";
                break;
            case UpdateManager.AVAILABLE:
                statusStr = "发现新版本 " + mgr.latestTag + "，点击「下载并安装」升级";
                statusColor = theme.light ? 0xFF0057C2 : 0xFF64D2FF;
                btnStr = "下载并安装";
                break;
            case UpdateManager.DOWNLOADING:
                statusStr = "正在后台下载安装包，可最小化此窗口或继续查看更新日志";
                statusColor = theme.light ? 0xFF0057C2 : 0xFF64D2FF;
                btnStr = "下载中 " + mgr.progressPct + "%"; btnEnabled = false;
                break;
            case UpdateManager.DOWNLOADED:
                statusStr = "APK 下载并校验完成，点「立即安装」调起系统安装器";
                statusColor = theme.green;
                btnStr = "立即安装";
                break;
            case UpdateManager.ERROR:
                statusStr = mgr.errorMsg;
                statusColor = theme.orange;
                btnStr = "重新检查更新";
                break;
            default:
                statusStr = "正在准备检查 GitHub 仓库…";
                statusColor = theme.text2;
                btnStr = "检查更新";
                break;
        }
        statusView.setText(statusStr);
        statusView.setTextColor(statusColor);
        
        String notes = mgr.releaseNotes.isEmpty()
                ? (st == UpdateManager.ERROR ? "暂时未能获取更新日志。您可以直接点击下方「打开仓库 Release」或用手机扫描右侧二维码查看更新内容并下载安装。" : "正在从 GitHub 拉取最新 Release 更新日志…")
                : mgr.releaseNotes + "\n\n（在浏览器打开可查看完整 Markdown 排版）";
        if (!notes.equals(lastNotes)) {
            lastNotes = notes;
            notesView.setText(notes);
            notesScroll.scrollTo(0, 0);
        }

        boolean showProg = (st == UpdateManager.DOWNLOADING || st == UpdateManager.DOWNLOADED);
        progressRow.setVisibility(showProg ? View.VISIBLE : View.INVISIBLE);
        if (showProg) {
            bar.setProgress(mgr.progressPct);
            progressText.setText(progressLabelText(st));
        }

        btnPrimary.setText(btnStr);
        stylePrimary(btnPrimary, btnEnabled);
        btnPrimary.setEnabled(btnEnabled);
        updateQrImage();
    }

    private String progressLabelText(int st) {
        if (st == UpdateManager.DOWNLOADED) return "下载完成 · 文件已通过 PK 头与大小校验";
        long mb10 = Math.round(mgr.downloadedBytes * 10.0 / 1048576.0);
        String mb = (mb10 / 10) + "." + (mb10 % 10);
        if (mgr.totalBytes > 0L) {
            long tot10 = Math.round(mgr.totalBytes * 10.0 / 1048576.0);
            return "已下载 " + mb + " MiB / " + (tot10 / 10) + "." + (tot10 % 10) + " MiB（" + mgr.progressPct + "%）";
        }
        return "已下载 " + mb + " MiB…";
    }

    private void updateQrImage() {
        String url = (mgr.releaseHtmlUrl != null && mgr.releaseHtmlUrl.startsWith("https://")) ? mgr.releaseHtmlUrl : UpdateManager.REPO_HTML;
        if (url.equals(qrUrlBuilt) && qrBmp != null) return;
        qrUrlBuilt = url;
        try {
            boolean[][] m = QrCode.encode(url);
            if (m == null || m.length == 0) return;
            int n = m.length, quiet = 4, total = n + quiet * 2, scale = 8;
            Bitmap bmp = Bitmap.createBitmap(total * scale, total * scale, Bitmap.Config.ARGB_8888);
            int[] px = new int[total * scale * (total * scale)];
            for (int y = 0; y < total * scale; y++) {
                int my = y / scale - quiet;
                for (int x = 0; x < total * scale; x++) {
                    int mx = x / scale - quiet;
                    boolean on = mx >= 0 && mx < n && my >= 0 && my < n && m[my][mx];
                    px[y * total * scale + x] = on ? 0xFF111114 : 0xFFFFFFFF;
                }
            }
            bmp.setPixels(px, 0, total * scale, 0, 0, total * scale, total * scale);
            if (qrBmp != null && !qrBmp.isRecycled()) qrBmp.recycle();
            qrBmp = bmp;
            qrImage.setImageBitmap(bmp);
        } catch (Throwable ignored) {}
    }
}
