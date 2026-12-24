package com.kmdgc.c2guard;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 内置局域网壁纸上传 HTTP 服务（v6.0）：
 * - 页面级生命周期；失败 socket 立即关闭，不在绘制循环里重试；
 * - 启动时一次计算最优局域网 URL（优先 wlan/eth、排除 VPN/link-local），不在每帧枚举网卡；
 * - 回调绑定 session generation，离开页面后旧任务不再篡改当前壁纸；
 * - 保存直接返回刚落盘的壁纸 ID，原子写入，清理旧图时豁免当前正在使用的壁纸。
 */
final class LanUploader {
    interface Listener { void onUploaded(String wpId, int sessionCount); }

    private final android.content.Context appCtx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private ServerSocket server;
    private Thread acceptThread;
    private ExecutorService pool;
    private volatile boolean running = false;
    private volatile long sessionGen = 0L;
    private volatile String sessionToken = "";
    private String cachedUrl = "";
    int port = 17890;
    private final AtomicInteger sessionCount = new AtomicInteger(0);

    LanUploader(android.content.Context ctx, Listener l) {
        this.appCtx = ctx.getApplicationContext();
        this.listener = l;
    }

    boolean isRunning() { return running; }

    String url() { return cachedUrl; }

    static String localIp() {
        // Prefer Wi-Fi / Ethernet interfaces, avoid tun/ppp/169.254 link-local addresses
        String fallback = "";
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            String best = null;
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (ni == null) continue;
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.US);
                if (!ni.isUp() || ni.isLoopback() || name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("docker")) continue;
                Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as != null && as.hasMoreElements()) {
                    InetAddress a = as.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null || ip.startsWith("169.254.")) continue;
                    if (name.startsWith("wlan") || name.startsWith("wifi")) { best = ip; break; }
                    if (name.startsWith("eth")) { if (best == null) best = ip; }
                    else if (fallback.length() == 0) fallback = ip;
                }
            }
            if (best != null) return best;
            if (fallback.length() > 0) return fallback;
        } catch (Throwable ignored) {}
        return "";
    }

    synchronized void start() {
        if (running) return;
        sessionCount.set(0);
        sessionGen++;
        ServerSocket ss = null;
        int boundPort = -1;
        for (int p = 17890; p <= 17895; p++) {
            ServerSocket cand = null;
            try {
                cand = new ServerSocket();
                cand.setReuseAddress(true);
                cand.bind(new InetSocketAddress("0.0.0.0", p));
                ss = cand; boundPort = p;
                break;
            } catch (Throwable ignored) {
                if (cand != null) try { cand.close(); } catch (IOException ignored2) {}
            }
        }
        if (ss == null) {
            cachedUrl = "";
            return;
        }
        port = boundPort;
        java.security.SecureRandom sr = new java.security.SecureRandom();
        byte[] tokBytes = new byte[8];
        sr.nextBytes(tokBytes);
        StringBuilder tsb = new StringBuilder(16);
        for (byte tb : tokBytes) tsb.append(Character.forDigit((tb >> 4) & 0xF, 16)).append(Character.forDigit(tb & 0xF, 16));
        sessionToken = tsb.toString();
        String ip = localIp();
        cachedUrl = ip.length() > 0 ? ("http://" + ip + ":" + port + "/?t=" + sessionToken) : ("http://<请查看路由器分配IP>:" + port + "/?t=" + sessionToken);
        server = ss;
        running = true;
        final long gen = sessionGen;
        pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "c2-lan-worker");
            t.setDaemon(true);
            return t;
        });
        final ServerSocket activeServer = ss;
        acceptThread = new Thread(() -> {
            while (running && sessionGen == gen) {
                Socket s = null;
                try {
                    s = activeServer.accept();
                    s.setSoTimeout(12000);
                    final Socket fs = s;
                    pool.execute(() -> handleClient(fs, gen));
                } catch (Throwable t) {
                    if (s != null) try { s.close(); } catch (IOException ignored) {}
                    if (!running || sessionGen != gen) break;
                }
            }
        }, "c2-lan-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    synchronized void stop() {
        running = false;
        sessionGen++;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        server = null;
        if (pool != null) { pool.shutdownNow(); pool = null; }
        acceptThread = null; // accept thread exits immediately on closed ServerSocket
        sessionToken = "";
        cachedUrl = "";
    }

    private void handleClient(Socket s, long gen) {
        try (Socket sock = s) {
            InputStream in = sock.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int state = 0, b, headerEnd = -1;
            while (head.size() < 32768) {
                b = in.read();
                if (b < 0) return;
                head.write(b);
                if ((state == 0 || state == 2) && b == '\r') state++;
                else if ((state == 1 || state == 3) && b == '\n') state++;
                else state = 0;
                if (state == 4) { headerEnd = head.size(); break; }
            }
            if (headerEnd < 0) { sendText(sock, 400, "请求头过大"); return; }
            String headerText = new String(head.toByteArray(), "ISO-8859-1");
            String[] lines = headerText.split("\r\n");
            if (lines.length == 0) return;
            String[] req = lines[0].split(" ");
            if (req.length < 2) { sendText(sock, 400, "Bad Request"); return; }
            String method = req[0], rawTarget = req[1];
            String path = rawTarget;
            String query = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx + 1);
            }
            String expectTok = sessionToken;
            if (expectTok.length() == 0 || !tokenMatches(query, expectTok)) {
                sendText(sock, 403, "链接已失效：请回到电视上传页面，重新扫码或点击最新二维码链接");
                return;
            }

            long contentLen = 0;
            for (int i = 1; i < lines.length; i++) {
                String ln = lines[i].toLowerCase(Locale.US);
                if (ln.startsWith("content-length:")) {
                    try { contentLen = Long.parseLong(ln.substring(15).trim()); } catch (Exception ignored) {}
                }
            }

            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                byte[] html = buildHtml().getBytes("UTF-8");
                sendBytes(sock, 200, "text/html; charset=utf-8", html);
                return;
            }
            if ("GET".equals(method) && "/health".equals(path)) {
                sendText(sock, 200, "ok:" + Wallpapers.countOf(3));
                return;
            }
            if ("POST".equals(method) && "/upload".equals(path)) {
                if (contentLen <= 0 || contentLen > 40L * 1024 * 1024) {
                    sendText(sock, 400, "文件为空或超过 40MB 上限");
                    return;
                }
                String savedId = saveUploadedImage(in, contentLen);
                if (savedId != null) {
                    Wallpapers.refreshCustomNow(appCtx);
                    int total = Wallpapers.countOf(3);
                    final int sc = sessionCount.incrementAndGet();
                    main.post(() -> {
                        if (listener != null && running && sessionGen == gen) listener.onUploaded(savedId, sc);
                    });
                    sendText(sock, 200, "OK|" + savedId + "|" + total);
                } else {
                    sendText(sock, 400, "图片保存失败或格式不支持（建议 JPG / PNG）");
                }
                return;
            }
            sendText(sock, 404, "Not Found");
        } catch (Throwable ignored) {
        }
    }

    /** 返回刚保存成功的壁纸 ID（cw:文件名），失败返回 null。 */
    private String saveUploadedImage(InputStream in, long contentLen) {
        File dir = new File(appCtx.getFilesDir(), "custom_wps");
        if (!dir.exists()) dir.mkdirs();
        File tmp = new File(dir, "part_" + System.nanoTime() + ".tmp");
        FileOutputStream fos = null;
        Bitmap raw = null, out = null;
        try {
            fos = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            long remain = contentLen;
            while (remain > 0) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, remain));
                if (r < 0) break;
                fos.write(buf, 0, r);
                remain -= r;
            }
            fos.close(); fos = null;
            if (remain > 0) { tmp.delete(); return null; }

            BitmapFactory.Options bnd = new BitmapFactory.Options();
            bnd.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(tmp.getAbsolutePath(), bnd);
            if (bnd.outWidth <= 0 || bnd.outHeight <= 0 || bnd.outWidth * (long) bnd.outHeight > 200000000L) {
                tmp.delete(); return null;
            }
            int sample = 1;
            while (bnd.outWidth / (sample * 2) >= 1920 || bnd.outHeight / (sample * 2) >= 1080) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample; opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
            raw = BitmapFactory.decodeFile(tmp.getAbsolutePath(), opt);
            tmp.delete();
            if (raw == null) return null;

            out = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Wallpapers.drawCenterCrop(c, raw, 0f, 0f, 1920f, 1080f);
            raw.recycle(); raw = null;

            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
            File dst = new File(dir, "cw_" + stamp + "_" + (System.nanoTime() % 1000) + ".jpg");
            File jpgTmp = new File(dir, dst.getName() + ".part");
            FileOutputStream outJpg = new FileOutputStream(jpgTmp);
            boolean compressed = out.compress(Bitmap.CompressFormat.JPEG, 88, outJpg);
            outJpg.getFD().sync();
            outJpg.close();
            out.recycle(); out = null;
            if (!compressed || !jpgTmp.renameTo(dst)) { jpgTmp.delete(); return null; }

            // Prune beyond 24 items, never evict currently applied wallpaper
            String activeWp = appCtx.getSharedPreferences(UiConfig.PREFS_NAME, 0).getString("glass_wallpaper", "");
            String keepName = activeWp != null && activeWp.startsWith("cw:") ? activeWp.substring(3) : "";
            File[] all = dir.listFiles((d, name) -> name.startsWith("cw_") && name.endsWith(".jpg"));
            if (all != null && all.length > 24) {
                java.util.Arrays.sort(all, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                for (int i = 24; i < all.length; i++) {
                    if (!all[i].getName().equals(keepName)) all[i].delete();
                }
            }
            return "cw:" + dst.getName();
        } catch (Throwable t) {
            try { if (fos != null) fos.close(); } catch (IOException ignored) {}
            if (tmp.exists()) tmp.delete();
            return null;
        } finally {
            if (raw != null && !raw.isRecycled()) raw.recycle();
            if (out != null && !out.isRecycled()) out.recycle();
        }
    }

    private static void sendText(Socket s, int code, String msg) throws IOException {
        sendBytes(s, code, "text/plain; charset=utf-8", msg.getBytes("UTF-8"));
    }

    private static boolean tokenMatches(String query, String expect) {
        if (query == null) return false;
        String[] parts = query.split("&");
        for (String p : parts) {
            if (p.startsWith("t=")) {
                String got = p.substring(2);
                // 常量时间比较，避免按字符提前返回的时序侧信道
                return java.security.MessageDigest.isEqual(got.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        expect.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
        }
        return false;
    }

    private static void sendBytes(Socket s, int code, String type, byte[] body) throws IOException {
        String status = code == 200 ? "200 OK" : (code == 400 ? "400 Bad Request" : (code == 403 ? "403 Forbidden" : (code == 404 ? "404 Not Found" : "500 Error")));
        String hdr = "HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'\r\nConnection: close\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(hdr.getBytes("ISO-8859-1"));
        out.write(body);
        out.flush();
    }

    private static String buildHtml() {
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1\">"
                + "<title>传壁纸到电视</title><style>"
                + "body{font-family:-apple-system,'PingFang SC',sans-serif;background:#F2F2F7;color:#111;margin:0;padding:22px 18px;max-width:560px;margin:0 auto}"
                + "h1{font-size:24px;margin:6px 0 6px}.sub{color:#5A5A62;font-size:14px;margin-bottom:22px;line-height:1.5}"
                + ".drop{background:#fff;border-radius:20px;padding:34px 18px;text-align:center;box-shadow:0 4px 18px rgba(0,0,0,.06);cursor:pointer;border:2px dashed #C7C7CC}"
                + ".drop b{font-size:20px;display:block;margin-bottom:8px}.drop span{color:#6C6C70;font-size:14px}"
                + "#st{margin-top:18px;font-size:15px;line-height:1.7}.ok{color:#1D8A3E}.err{color:#D70015}"
                + ".tip{margin-top:22px;background:#fff;border-radius:16px;padding:14px 16px;color:#4A4A54;font-size:13px;line-height:1.7}"
                + "</style></head><body>"
                + "<h1>传壁纸到电视</h1><div class=\"sub\">同一局域网内直接传输，图片不上传公网。支持 JPG / PNG，电视端会自动裁成横屏比例并应用预览。</div>"
                + "<div class=\"drop\" id=\"drop\"><b>点击选择照片</b><span>手机相册选图，可多选（电脑也可直接拖图片到这里）</span><input id=\"f\" type=\"file\" accept=\"image/*\" multiple style=\"display:none\"></div>"
                + "<div id=\"st\"></div>"
                + "<div class=\"tip\">小提示：上传后电视会立即换新背景预览；遥控器「查看自定义壁纸」可在全部已传壁纸里挑选切换。</div>"
                + "<script>"
                + "var inp=document.getElementById('f'),st=document.getElementById('st'),drop=document.getElementById('drop');"
                + "function log(t,cls){var d=document.createElement('div');if(cls)d.className=cls;d.textContent=t;st.prepend(d);}"
                + "async function up(files){for(var i=0;i<files.length;i++){var f=files[i];log('正在传输：'+f.name+' …');"
                + "try{var r=await fetch('/upload'+location.search,{method:'POST',headers:{'Content-Type':'application/octet-stream'},body:f});var t=await r.text();"
                + "if(r.ok){log('已传成功并应用：'+f.name,'ok');}else{log('失败：'+t,'err');}}catch(e){log('网络异常：'+f.name,'err');}}"
                + "inp.value='';}"
                + "inp.onchange=function(){if(inp.files.length)up(inp.files);};drop.onclick=function(){inp.click();};"
                + "drop.ondragover=function(e){e.preventDefault();};drop.ondrop=function(e){e.preventDefault();if(e.dataTransfer.files.length)up(e.dataTransfer.files);};"
                + "</script></body></html>";
    }
}
