package com.kmdgc.c2guard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/** Direct-argv process execution with bounded output and hard timeout. Never invokes an outer shell. */
final class ProcessRunner {
    static final class Run {
        final int code;
        final String out;
        final boolean timedOut;
        final long durationMs;
        Run(int code, String out, boolean timedOut, long durationMs) {
            this.code = code; this.out = out == null ? "" : out; this.timedOut = timedOut; this.durationMs = durationMs;
        }
    }

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "tvguard-proc-reader"); t.setDaemon(true); return t;
    });

    static Run run(List<String> argv, long timeoutMs, int maxChars, AtomicReference<Process> activeSlot) {
        long start = System.currentTimeMillis();
        if (argv == null || argv.isEmpty()) return new Run(-12, "empty argv", false, 0L);
        final AtomicReference<Process> local = new AtomicReference<>();
        Future<Run> task = POOL.submit(() -> {
            Process p = null;
            try {
                p = new ProcessBuilder(argv).redirectErrorStream(true).start();
                local.set(p); activeSlot.set(p);
                ByteArrayOutputStream b = new ByteArrayOutputStream(Math.min(maxChars, 32768));
                try (InputStream in = p.getInputStream()) {
                    byte[] buf = new byte[4096]; int n;
                    while ((n = in.read(buf)) != -1) {
                        if (b.size() < maxChars) b.write(buf, 0, Math.min(n, maxChars - b.size()));
                    }
                }
                int code = p.waitFor();
                return new Run(code, new String(b.toByteArray(), StandardCharsets.UTF_8), false, System.currentTimeMillis() - start);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (p != null) p.destroyForcibly();
                return new Run(-15, "interrupted", false, System.currentTimeMillis() - start);
            } catch (IOException e) {
                return new Run(-11, "IO: " + (e.getMessage() == null ? "start_failed" : e.getMessage()), false, System.currentTimeMillis() - start);
            } finally {
                if (p != null) p.destroy();
                activeSlot.compareAndSet(local.get(), null);
            }
        });
        try {
            return task.get(Math.max(200L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            Process p = local.get();
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) {} try { p.destroyForcibly(); } catch (Throwable ignored) {} }
            return new Run(-4, "TIMEOUT", true, System.currentTimeMillis() - start);
        } catch (Exception e) {
            task.cancel(true);
            Process p = local.get(); if (p != null) try { p.destroyForcibly(); } catch (Throwable ignored) {}
            return new Run(-13, "CANCELLED", false, System.currentTimeMillis() - start);
        }
    }

    private ProcessRunner() {}
}
