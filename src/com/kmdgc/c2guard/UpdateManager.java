package com.kmdgc.c2guard;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

/**
 * GitHub Release 更新检查与下载（学 Aerial 模式）：
 * - 绝不后台静默下载/安装：只在用户打开「检查更新」或主动点击时联网/下载。
 * - 手动检查 5 秒节流防连点；带 User-Agent；10s/12s 超时；版本号数字段比较。
 * - 下载 30s 读停滞超时 + 最多 3 次断点/重试；文件 >100KB 且头两字节 PK 校验，杜绝把 HTML 当 APK。
 * - 安装走系统安装器 + DiagnosticShareProvider，检查未知来源权限；无权限/无安装器时降级二维码与浏览器链接。
 */
final class UpdateManager {
    static final int IDLE = 0, CHECKING = 1, UP_TO_DATE = 2, AVAILABLE = 3, DOWNLOADING = 4, DOWNLOADED = 5, ERROR = 6;

    static final String REPO_OWNER_NAME = "lmdgc28-hue/TVGuard";
    static final String REPO_HTML = "https://github.com/lmdgc28-hue/TVGuard";
    static final String RELEASES_LATEST_API = "https://api.github.com/repos/lmdgc28-hue/TVGuard/releases/latest";
    static final String FALLBACK_APK_URL = "https://github.com/lmdgc28-hue/TVGuard/releases/download/v6.3-universal/c2guard-v6.3-universal-release.apk";
    static final String FALLBACK_TAG = "v6.3-universal";

    interface Callback { void onUpdate(UpdateManager m); }

    private static volatile UpdateManager instance;
    static UpdateManager getInstance() {
        if (instance == null) {
            synchronized (UpdateManager.class) { if (instance == null) instance = new UpdateManager(); }
        }
        return instance;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvguard-update-worker");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Callback> listeners = new CopyOnWriteArrayList<>();
    private long lastCheckStartMs = 0L;

    volatile int state = IDLE;
    volatile String latestTag = "", releaseName = "", releaseNotes = "", releaseHtmlUrl = REPO_HTML + "/releases";
    volatile String apkDownloadUrl = "", errorMsg = "", currentVersion = "";
    volatile int progressPct = 0;
    volatile long downloadedBytes = 0L, totalBytes = 0L;
    volatile File downloadedFile = null;
    private volatile HttpURLConnection activeConn = null;

    private UpdateManager() {}

    void addListener(Callback cb) { if (cb != null && !listeners.contains(cb)) listeners.addIfAbsent(cb); }
    void removeListener(Callback cb) { listeners.remove(cb); }

    private void notifyChange() {
        main.post(() -> { for (Callback cb : listeners) cb.onUpdate(this); });
    }

    String currentVersionOf(Context ctx) {
        if (currentVersion != null && !currentVersion.isEmpty()) return currentVersion;
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            String vn = pi.versionName;
            currentVersion = (vn == null || vn.isEmpty()) ? "unknown" : vn;
        } catch (Throwable t) {
            currentVersion = "unknown";
        }
        return currentVersion;
    }

    void checkNow(Context ctx, Callback cb) { checkNow(ctx, cb, false); }

    void checkNow(Context ctx, Callback cb, boolean force) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        addListener(cb);
        currentVersionOf(app);
        long now = System.currentTimeMillis();
        if (state == CHECKING || (!force && now - lastCheckStartMs < 5000L)) {
            if (state == CHECKING) notifyChange();
            return;
        }
        lastCheckStartMs = now;
        state = CHECKING;
        errorMsg = "";
        notifyChange();
        worker.execute(() -> {
            HttpsURLConnection conn = null;
            try {
                conn = (HttpsURLConnection) new URL(RELEASES_LATEST_API).openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "TVGuard-UpdateChecker");
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(12000);
                conn.setInstanceFollowRedirects(true);
                int code = conn.getResponseCode();
                if (code != 200) {
                    if (code == 403 || code == 404 || code == 429) {
                        errorMsg = "GitHub 访问受限（HTTP " + code + "），请稍后重试或手机扫码查看仓库";
                    } else {
                        errorMsg = "服务器返回 HTTP " + code + "，可扫码查看仓库 Release";
                    }
                    state = ERROR;
                    notifyChange();
                    return;
                }
                StringBuilder sb = new StringBuilder();
                try (InputStream in = conn.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                        if (sb.length() > 512 * 1024) break;
                    }
                }
                JSONObject root = new JSONObject(sb.toString());
                String tag = root.optString("tag_name", "").trim();
                latestTag = tag.isEmpty() ? FALLBACK_TAG : tag;
                releaseName = root.optString("name", "").trim();
                String body = root.optString("body", "").trim();
                if (body.length() > 1500) body = body.substring(0, 1500) + "\n…";
                releaseNotes = body;
                String html = root.optString("html_url", "").trim();
                if (html.startsWith("https://github.com/")) releaseHtmlUrl = html;
                else releaseHtmlUrl = REPO_HTML + "/releases/tag/" + latestTag;
                String apkUrl = "";
                JSONArray assets = root.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String nm = a.optString("name", "");
                        if (nm.endsWith(".apk")) { apkUrl = a.optString("browser_download_url", ""); break; }
                    }
                }
                apkDownloadUrl = apkUrl;
                int cmp = compareVersions(latestTag, currentVersionOf(app));
                state = cmp > 0 ? AVAILABLE : UP_TO_DATE;
                SharedPreferences sp = app.getSharedPreferences(UiConfig.PREFS_NAME, Context.MODE_PRIVATE);
                sp.edit().putBoolean("update_available", state == AVAILABLE).apply();
                notifyChange();
            } catch (Throwable t) {
                errorMsg = "网络异常：" + t.getClass().getSimpleName() + (t.getMessage() != null ? "（" + t.getMessage() + "）" : "") + "。可手机扫码查看仓库";
                state = ERROR;
                notifyChange();
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    /** 比较版本号数字段：去掉前缀 v 后按 . 切分比较整数段（6.2-universal → 6.2）；remote > local 返回 >0。 */
    static int compareVersions(String remoteTag, String localVersion) {
        int[] a = numSegments(remoteTag), b = numSegments(localVersion);
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = i < a.length ? a[i] : 0, y = i < b.length ? b[i] : 0;
            if (x != y) return x > y ? 1 : -1;
        }
        return 0;
    }

    private static int[] numSegments(String v) {
        if (v == null) return new int[]{0};
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        String[] parts = s.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String digits = parts[i].replaceAll("[^0-9]", "");
            try { out[i] = digits.isEmpty() ? 0 : Integer.parseInt(digits); } catch (Exception e) { out[i] = 0; }
        }
        return out.length == 0 ? new int[]{0} : out;
    }

    void startDownload(Context ctx, Callback cb) {
        if (ctx == null || state == DOWNLOADING) return;
        final Context app = ctx.getApplicationContext();
        addListener(cb);
        final String tag = (latestTag == null || latestTag.isEmpty()) ? FALLBACK_TAG : latestTag;
        final String url = (apkDownloadUrl != null && apkDownloadUrl.startsWith("https://"))
                ? apkDownloadUrl : (FALLBACK_TAG.equals(tag) ? FALLBACK_APK_URL
                    : ("https://github.com/lmdgc28-hue/TVGuard/releases/download/" + tag + "/c2guard-" + tag + "-release.apk"));
        state = DOWNLOADING;
        progressPct = 0; downloadedBytes = 0L; totalBytes = 0L; errorMsg = "";
        notifyChange();
        worker.execute(() -> {
            String lastErr = "未知错误";
            File dir = new File(app.getFilesDir(), "updates");
            if (!dir.isDirectory() && !dir.mkdirs()) { /* retry below */ }
            File partFile = new File(dir, "update-" + tag.replaceAll("[^A-Za-z0-9._-]", "") + ".apk.part");
            File finalFile = new File(dir, "update-" + tag.replaceAll("[^A-Za-z0-9._-]", "") + ".apk");
            for (int attempt = 1; attempt <= 3; attempt++) {
                HttpsURLConnection conn = null;
                FileOutputStream fos = null;
                InputStream in = null;
                try {
                    long offset = partFile.isFile() ? partFile.length() : 0L;
                    conn = (HttpsURLConnection) new URL(url).openConnection();
                    activeConn = conn;
                    conn.setRequestMethod("GET");
                    conn.setRequestProperty("User-Agent", "TVGuard-UpdateChecker");
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(30000); // 停滞 30s 无新字节即抛 SocketTimeoutException 触发重试
                    conn.setInstanceFollowRedirects(true);
                    if (offset > 0L) conn.setRequestProperty("Range", "bytes=" + offset + "-");
                    int code = conn.getResponseCode();
                    if (code == 416) { // Range 超出：旧分片损坏，删掉重新下
                        if (partFile.isFile()) partFile.delete();
                        lastErr = "分片需重下";
                        continue;
                    }
                    if (code != 200 && code != 206) throw new java.io.IOException("HTTP " + code);
                    boolean append = (code == 206 && offset > 0L);
                    if (!append) offset = 0L;
                    long contentLen = conn.getContentLength();
                    totalBytes = contentLen > 0L ? (contentLen + (append ? offset : 0L)) : 0L;
                    long[] written = {offset};
                    long startNs = android.os.SystemClock.elapsedRealtime();
                    long lastNotifyNs = 0L;
                    fos = new FileOutputStream(partFile, append);
                    in = conn.getInputStream();
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        fos.write(buf, 0, n);
                        written[0] += n;
                        downloadedBytes = written[0];
                        long nowNs = android.os.SystemClock.elapsedRealtime();
                        if (totalBytes > 0L) progressPct = (int) Math.min(99L, written[0] * 100L / totalBytes);
                        if (nowNs - lastNotifyNs > 200L) { lastNotifyNs = nowNs; notifyChange(); }
                        // 单次连续 30s 下载量过少（<64KB）也视为停滞：弱网防假连接挂死
                        if (nowNs - startNs > 30000L && (written[0] - offset) < 64 * 1024L) {
                            throw new java.io.IOException("下载停滞超时");
                        }
                    }
                    fos.flush(); fos.close(); fos = null;
                    in.close(); in = null;
                    conn.disconnect(); conn = null;
                    if (finalFile.isFile() && !finalFile.delete()) { /* continue */ }
                    if (!partFile.renameTo(finalFile)) throw new java.io.IOException("重命名失败");
                    if (!verifyApkFile(finalFile)) {
                        finalFile.delete();
                        throw new java.io.IOException("文件校验未通过（非有效 APK）");
                    }
                    downloadedFile = finalFile;
                    progressPct = 100;
                    state = DOWNLOADED;
                    errorMsg = "";
                    notifyChange();
                    return;
                } catch (Throwable t) {
                    lastErr = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    try { if (in != null) in.close(); } catch (Throwable ignored) {}
                    try { if (fos != null) fos.close(); } catch (Throwable ignored) {}
                    if (conn != null) conn.disconnect();
                    if (attempt < 3) {
                        try { Thread.sleep(700L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                    }
                } finally {
                    activeConn = null;
                }
            }
            errorMsg = "下载失败（已重试 3 次）：" + lastErr + "。可手机扫码下载";
            state = ERROR;
            notifyChange();
        });
    }

    static boolean verifyApkFile(File f) {
        if (f == null || !f.isFile() || f.length() < 100 * 1024L) return false;
        try (FileInputStream in = new FileInputStream(f)) {
            int b0 = in.read(), b1 = in.read();
            return b0 == 0x50 && b1 == 0x4B; // "PK" ZIP/APK 头
        } catch (Throwable t) { return false; }
    }

    void installApk(Activity activity, File apkFile) {
        if (activity == null || apkFile == null || !apkFile.isFile()) {
            Toast.makeText(activity, "安装包文件不存在，请重新下载", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { activity.startActivity(i); } catch (Throwable ignored) {}
                Toast.makeText(activity, "请允许 TVGuard 安装应用后再点一次「立即安装」", Toast.LENGTH_LONG).show();
                return;
            }
            Uri uri = DiagnosticShareProvider.uriFor(apkFile);
            Intent it = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(it);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, "系统无可用安装器，已尝试打开 Release 页面", Toast.LENGTH_LONG).show();
            openReleasePage(activity, releaseHtmlUrl);
        } catch (Throwable t) {
            Toast.makeText(activity, "无法调起安装器，请扫码下载安装", Toast.LENGTH_LONG).show();
        }
    }

    boolean openReleasePage(Activity activity, String url) {
        String target = (url == null || url.isEmpty()) ? REPO_HTML : url;
        try {
            Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(target));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(it);
            return true;
        } catch (Throwable t) {
            Toast.makeText(activity, "电视未找到浏览器，请用手机扫描弹窗内二维码打开", Toast.LENGTH_LONG).show();
            return false;
        }
    }
}
