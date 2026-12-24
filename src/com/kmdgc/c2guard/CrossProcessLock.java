package com.kmdgc.c2guard;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;

/** Pure-Java cross-process lock file helper (TVGuard :ui and main process share diagnostic stores). */
final class CrossProcessLock {
    interface Body<T> { T run() throws Exception; }

    private static final java.util.Map<String, Object> LOCAL_LOCKS = new java.util.HashMap<>();

    private CrossProcessLock() {}

    static <T> T withLock(File lockFile, Body<T> body) throws Exception {
        Object monitor;
        String key = lockFile.getAbsolutePath();
        synchronized (LOCAL_LOCKS) {
            monitor = LOCAL_LOCKS.get(key);
            if (monitor == null) { monitor = new Object(); LOCAL_LOCKS.put(key, monitor); }
        }
        synchronized (monitor) {
            File parent = lockFile.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            try (RandomAccessFile raf = new RandomAccessFile(lockFile, "rw")) {
                FileLock fl = raf.getChannel().lock();
                try { return body.run(); }
                finally { try { fl.release(); } catch (Throwable ignored) {} }
            }
        }
    }

    static void atomicWrite(File target, String content) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())
            throw new java.io.IOException("cannot create directory");
        File tmp = new File(parent, target.getName() + ".tmp." + System.nanoTime() + "." + Thread.currentThread().getId());
        try (java.io.OutputStreamWriter w = new java.io.OutputStreamWriter(new FileOutputStream(tmp, false), StandardCharsets.UTF_8)) {
            w.write(content);
        }
        if (!tmp.renameTo(target)) {
            // Windows / busy target fallback: delete then rename inside the same lock scope.
            if (target.exists() && target.delete() && tmp.renameTo(target)) return;
            throw new java.io.IOException("atomic rename failed for " + target.getName());
        }
    }
}
