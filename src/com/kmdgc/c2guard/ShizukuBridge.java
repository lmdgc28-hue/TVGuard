package com.kmdgc.c2guard;

import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/**
 * Shizuku 桥接器：通过官方 API 获取 shell(UID 2000) 权限，并维护常驻 sh 管道。
 * - 所有调用经 execLock 串行化（ShieldEngine 也在单一 HandlerThread 调用）；
 * - 阻塞 readLine 期间不持有会话锁，超时看门狗可直接 destroy 远程进程与流，立即唤醒读线程；
 * - execLock 串行覆盖会话使用与完成标记更新，看门狗关闭当前会话时下一批尚未开始，不会误关新管道；
 * - 批量命令逐条回传退出码并过滤协议标记行，避免「最后一条成功掩盖前面失败」。
 */
final class ShizukuBridge {
    interface Listener {
        void onShizukuStateChanged();
    }

    static final class Res {
        final int code;
        final String out;
        final String err;
        Res(int code, String out, String err) { this.code = code; this.out = out; this.err = err; }
        boolean ok() { return code == 0; }
    }

    static final class BatchRes {
        final int transportCode; // 0 表示批次完整跑完（各条命令成败看 codes[i]）；非 0 为通道/超时错误
        final int[] codes;
        final String out;
        final String err;
        final boolean timedOut;

        BatchRes(int transportCode, int[] codes, String out, String err, boolean timedOut) {
            this.transportCode = transportCode;
            this.codes = codes;
            this.out = out == null ? "" : out;
            this.err = err == null ? "" : err;
            this.timedOut = timedOut;
        }

        int codeAt(int i) {
            return (codes != null && i >= 0 && i < codes.length) ? codes[i] : ShellBatch.UNSET;
        }
    }

    private static final class ShellSession {
        final IRemoteProcess irp;
        final BufferedWriter in;
        final BufferedReader out;
        final InputStream errIn;
        final AtomicBoolean closed = new AtomicBoolean(false);

        ShellSession(IRemoteProcess irp, BufferedWriter in, BufferedReader out, InputStream errIn) {
            this.irp = irp; this.in = in; this.out = out; this.errIn = errIn;
        }

        boolean alive() {
            if (closed.get()) return false;
            try { return irp.alive(); } catch (Throwable t) { return false; }
        }

        void close() {
            if (!closed.compareAndSet(false, true)) return;
            // 先销毁远程进程，让阻塞中的管道读立即收到 EOF/断管，再关本地流，避免 close 时刷缓冲卡住。
            try { irp.destroy(); } catch (Throwable ignored) {}
            try { errIn.close(); } catch (Throwable ignored) {}
            try { in.close(); } catch (Throwable ignored) {}
            try { out.close(); } catch (Throwable ignored) {}
        }
    }

    private static final int REQ_CODE = 20017;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object execLock = new Object();
    private final Object openLock = new Object();
    private final ScheduledExecutorService watchdog;
    private Listener listener;
    private volatile boolean binderReady = false;
    private volatile boolean granted = false;
    private volatile int serverVersion = -1;
    private volatile long lastStateChangeAt = 0L;
    private volatile ShellSession session;
    private long batchSeq = 0L;

    ShizukuBridge() {
        ThreadFactory tf = new ThreadFactory() {
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "shizuku-watchdog");
                t.setDaemon(true);
                return t;
            }
        };
        watchdog = Executors.newSingleThreadScheduledExecutor(tf);

        try {
            Shizuku.addBinderReceivedListenerSticky(new Shizuku.OnBinderReceivedListener() {
                @Override public void onBinderReceived() {
                    refresh();
                    notifyListener();
                }
            }, main);
            Shizuku.addBinderDeadListener(new Shizuku.OnBinderDeadListener() {
                @Override public void onBinderDead() {
                    binderReady = false;
                    granted = false;
                    closeShell();
                    notifyListener();
                }
            }, main);
            Shizuku.addRequestPermissionResultListener(new Shizuku.OnRequestPermissionResultListener() {
                @Override public void onRequestPermissionResult(int requestCode, int grantResult) {
                    android.util.Log.i("ShieldEngine", "SHIZUKU perm result req=" + requestCode + " result=" + grantResult);
                    refresh();
                    notifyListener();
                }
            }, main);
        } catch (Throwable t) {
            android.util.Log.w("ShieldEngine", "SHIZUKU init err: " + t);
        }
        refresh();
    }

    void setListener(Listener l) { this.listener = l; }

    private void notifyListener() {
        final Listener l = listener;
        if (l == null) return;
        main.post(new Runnable() {
            @Override public void run() { l.onShizukuStateChanged(); }
        });
    }

    boolean refresh() {
        try {
            boolean pb = Shizuku.pingBinder();
            boolean oldR = binderReady, oldG = granted;
            binderReady = pb;
            if (pb) {
                granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
                try { serverVersion = Shizuku.getVersion(); } catch (Throwable ignored) {}
            } else {
                granted = false;
                serverVersion = -1;
                closeShell();
            }
            if (oldR != binderReady || oldG != granted) lastStateChangeAt = SystemClock.elapsedRealtime();
            return granted;
        } catch (Throwable t) {
            binderReady = false;
            granted = false;
            closeShell();
            return false;
        }
    }

    boolean isBinderReady() { return binderReady || safePing(); }
    private boolean safePing() { try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; } }

    /** UI 调用：申请 Shizuku 授权（会弹出 Shizuku 管理器的授权界面/对话框）。 */
    boolean requestPermissionUi() {
        try {
            if (!Shizuku.pingBinder()) return false;
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                granted = true;
                return true;
            }
            main.post(new Runnable() {
                @Override public void run() {
                    try { Shizuku.requestPermission(REQ_CODE); } catch (Throwable t) {
                        android.util.Log.w("ShieldEngine", "SHIZUKU requestPermission err " + t);
                    }
                }
            });
            return true;
        } catch (Throwable t) { return false; }
    }

    /** 兼容单条/多行脚本：多行按非空行拆成批量执行，code 取最后一条命令的退出码（通道错误优先）。 */
    Res exec(String script, long timeoutMs) {
        List<String> lines = new ArrayList<>();
        if (script != null) {
            for (String ln : script.split("\n")) {
                String s = ln.trim();
                if (s.length() > 0) lines.add(s);
            }
        }
        if (lines.isEmpty()) lines.add("true");
        BatchRes b = execBatch(lines, timeoutMs);
        int code = b.transportCode != 0 ? b.transportCode : b.codeAt(lines.size() - 1);
        if (code == ShellBatch.UNSET) code = -5;
        return new Res(code, b.out, b.err);
    }

    /** 批量执行单行命令：返回每条命令独立退出码；协议行不会混入 out。 */
    BatchRes execBatch(List<String> commands, long timeoutMs) {
        synchronized (execLock) {
            final String prefix = "__SZB" + (++batchSeq) + "_";
            final String body;
            try { body = ShellBatch.build(commands, prefix); } catch (Throwable t) {
                int[] codes = new int[commands == null ? 0 : commands.size()];
                Arrays.fill(codes, ShellBatch.UNSET);
                return new BatchRes(-6, codes, "", "BAD_COMMANDS: " + t.getMessage(), false);
            }
            final int[] codes = new int[commands.size()];
            Arrays.fill(codes, ShellBatch.UNSET);
            final int[] endFlag = new int[1];
            final AtomicBoolean done = new AtomicBoolean(false);
            final AtomicBoolean timedOut = new AtomicBoolean(false);
            final Object doneLock = new Object();

            ScheduledFuture<?> fut = watchdog.schedule(new Runnable() {
                @Override public void run() {
                    synchronized (doneLock) {
                        if (done.get()) return;
                        timedOut.set(true);
                        // close 不依赖 openLock；只在收尾标记锁内执行，杜绝与下一批重建会话交错。
                        ShellSession s = session;
                        if (s != null) s.close();
                    }
                }
            }, Math.max(500L, timeoutMs), TimeUnit.MILLISECONDS);

            StringBuilder sb = new StringBuilder(8192);
            try {
                if (!refresh()) {
                    synchronized (doneLock) { done.set(true); fut.cancel(false); }
                    return new BatchRes(-1, codes, "", "SHIZUKU_NOT_GRANTED", false);
                }
                ShellSession s = ensureSession();
                if (timedOut.get()) throw new IOException("timeout during shell open");
                BufferedWriter w = s.in;
                BufferedReader r = s.out;
                if (w == null || r == null) throw new IOException("shell stream closed");
                w.write(body);
                w.flush();

                String line;
                while (endFlag[0] == 0 && (line = r.readLine()) != null) {
                    if (!ShellBatch.accept(line, prefix, codes, endFlag)) {
                        if (sb.length() < 250000) sb.append(line).append('\n');
                    }
                }
                synchronized (doneLock) { done.set(true); fut.cancel(false); }
                if (endFlag[0] == 0) {
                    if (session == s) session = null;
                    s.close();
                    return new BatchRes(timedOut.get() ? -4 : -5, codes, sb.toString(),
                            timedOut.get() ? "TIMEOUT" : "EOF", timedOut.get());
                }
                return new BatchRes(0, codes, sb.toString(), "", false);
            } catch (Throwable t) {
                synchronized (doneLock) { done.set(true); fut.cancel(false); }
                ShellSession cur = session;
                if (cur != null) {
                    session = null;
                    cur.close();
                }
                return new BatchRes(timedOut.get() ? -4 : -3, codes, sb.toString(),
                        timedOut.get() ? "TIMEOUT" : ("IO: " + t.getMessage()), timedOut.get());
            }
        }
    }

    private ShellSession ensureSession() throws Exception {
        ShellSession s = session;
        if (s != null && s.alive()) return s;
        synchronized (openLock) {
            s = session;
            if (s != null && s.alive()) return s;
            closeShell();
            return openSession();
        }
    }

    /** Abort current shell from cancellation/watchdog callers without waiting for execLock. */
    void abortShell() { closeShell(); }

    private void closeShell() {
        synchronized (openLock) {
            ShellSession s = session;
            session = null;
            if (s != null) s.close();
        }
    }

    private ShellSession openSession() throws Exception {
        IShizukuService svc = IShizukuService.Stub.asInterface(new ShizukuBinderWrapper(Shizuku.getBinder()));
        IRemoteProcess p = svc.newProcess(new String[]{"/system/bin/sh"}, null, null);
        ParcelFileDescriptor fdIn = p.getInputStream();
        ParcelFileDescriptor fdOut = p.getOutputStream();
        ParcelFileDescriptor fdErr = p.getErrorStream();
        final InputStream errStream = new ParcelFileDescriptor.AutoCloseInputStream(fdErr);
        BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new ParcelFileDescriptor.AutoCloseOutputStream(fdOut), StandardCharsets.UTF_8));
        BufferedReader r = new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(fdIn), StandardCharsets.UTF_8));
        final ShellSession s = new ShellSession(p, w, r, errStream);
        // 在握手读之前先发布 volatile session，使超时看门狗随时能关闭它。
        session = s;

        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                byte[] buf = new byte[1024];
                try { while (errStream.read(buf) != -1) { /* 排空 stderr 防止管道塞满 */ } }
                catch (Throwable ignored) {}
            }
        }, "shizuku-stderr-drain");
        t.setDaemon(true);
        t.start();

        try {
            w.write("export PATH=/system/bin:/system/xbin\nexport LC_ALL=C\n");
            w.write("echo __SZREADY__\n");
            w.flush();
            String line;
            boolean ready = false;
            while ((line = r.readLine()) != null) {
                if ("__SZREADY__".equals(line.trim())) { ready = true; break; }
            }
            if (!ready) throw new IOException("shell handshake EOF");
            if (!s.alive()) throw new IOException("shell exited");
            return s;
        } catch (Throwable e) {
            if (session == s) session = null;
            s.close();
            throw e;
        }
    }
}
