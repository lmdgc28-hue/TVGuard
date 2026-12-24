package com.kmdgc.c2guard;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Process;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** App-owned crash records shared by the UI and service processes. */
final class CrashJournal {
    enum Event { APP_START, DIAGNOSTICS_OPEN, INTRO_COMPLETE, EXPORT_REQUESTED }
    private static final Event[] EVENTS = new Event[12];
    private static int eventCount, eventNext;
    private static volatile boolean installed;
    private static final int MAX_FILES = 8;
    private static final long MAX_BYTES = 256 * 1024;
    private static final String PREFIX = "crash-";

    static synchronized void event(Event event) {
        EVENTS[eventNext] = event;
        eventNext = (eventNext + 1) % EVENTS.length;
        eventCount = Math.min(EVENTS.length, eventCount + 1);
    }

    private static synchronized String events() {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < eventCount; i++) {
            Event e = EVENTS[(eventNext - eventCount + i + EVENTS.length) % EVENTS.length];
            if (i != 0) result.append(',');
            result.append(e.name());
        }
        return result.toString();
    }

    static synchronized void install(Context context) {
        if (installed) return;
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        final String process = processRole(app);
        final String version = appVersion(app);
        final String device = deviceSummary(app);
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                String id = UUID.randomUUID().toString();
                String text = DiagnosticText.crash(error, id, System.currentTimeMillis(), version, process,
                        (thread == LooperHolder.mainThread() ? "main#" : "worker#") + thread.getId(), device, events());
                write(app, id, text);
            } catch (Throwable ignored) {
                // A crash handler must always let the platform finish handling the crash.
            } finally {
                if (previous != null) previous.uncaughtException(thread, error);
                else { Process.killProcess(Process.myPid()); System.exit(10); }
            }
        });
        installed = true;
        event(Event.APP_START);
    }

    private static final class LooperHolder {
        static Thread mainThread() { return android.os.Looper.getMainLooper().getThread(); }
    }

    static String appVersion(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (Exception ignored) { return "unknown"; }
    }

    private static String deviceSummary(Context c) {
        android.util.DisplayMetrics d = c.getResources().getDisplayMetrics();
        String abi = Build.SUPPORTED_ABIS == null || Build.SUPPORTED_ABIS.length == 0 ? "unknown" : Build.SUPPORTED_ABIS[0];
        return field(Build.MANUFACTURER) + "/" + field(Build.MODEL) + " api=" + Build.VERSION.SDK_INT
                + " abi=" + field(abi) + " display=" + d.widthPixels + "x" + d.heightPixels + " dpi=" + d.densityDpi;
    }

    private static String field(String value) {
        if (value == null) return "unknown";
        String clean = value.replace('\n', ' ').replace('\r', ' ');
        return clean.length() > 100 ? clean.substring(0, 100) : clean;
    }

    private static String processRole(Context c) {
        if (Build.VERSION.SDK_INT >= 28) {
            String p = android.app.Application.getProcessName();
            return c.getPackageName().equals(p) ? "service" : "ui";
        }
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null && am.getRunningAppProcesses() != null) {
                for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
                    if (p.pid == Process.myPid()) return c.getPackageName().equals(p.processName) ? "service" : "ui";
                }
            }
        } catch (Exception ignored) {}
        return "unknown";
    }

    private static File directory(Context c) { return new File(c.getFilesDir(), "diagnostics/crash"); }

    private static void write(Context c, String id, String value) throws IOException {
        File dir = directory(c);
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return;
        // Separate UI and service processes can fail at the same time.
        try (RandomAccessFile lockFile = new RandomAccessFile(new File(dir, ".lock"), "rw");
             FileLock lock = lockFile.getChannel().tryLock()) {
            if (lock == null) return;
            File tmp = File.createTempFile("pending-", ".tmp", dir);
            try {
                try (FileOutputStream stream = new FileOutputStream(tmp)) {
                    stream.write(value.getBytes(StandardCharsets.UTF_8));
                }
                String name = String.format(Locale.US, "crash-%013d-%s.txt", System.currentTimeMillis(), id);
                if (!tmp.renameTo(new File(dir, name))) throw new IOException("rename failed");
            } finally { if (tmp.exists()) tmp.delete(); }
            List<File> files = records(c);
            long total = 0;
            for (File f : files) total += f.length();
            while (!files.isEmpty() && (files.size() > MAX_FILES || total > MAX_BYTES)) {
                File oldest = files.remove(0);
                long size = oldest.length();
                if (oldest.delete()) total -= size;
            }
        }
    }

    static List<File> records(Context c) {
        File[] found = directory(c).listFiles((dir, name) ->
                name.startsWith(PREFIX) && name.endsWith(".txt"));
        List<File> result = found == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(found));
        Collections.sort(result, new Comparator<File>() {
            @Override public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
        return result;
    }

    static String read(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[2048];
            int n;
            while ((n = in.read(buffer)) != -1 && out.size() + n <= 100000) out.write(buffer, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static boolean hasUnseen(Context c) {
        List<File> files = records(c);
        if (files.isEmpty()) return false;
        try { return !files.get(files.size() - 1).getName().equals(read(new File(directory(c), ".seen"))); }
        catch (IOException ignored) { return true; }
    }

    static void markSeen(Context c, String name) {
        try (FileOutputStream out = new FileOutputStream(new File(directory(c), ".seen"))) {
            out.write(name.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {}
    }

    static boolean clear(Context c) {
        boolean cleared = true;
        for (File file : records(c)) if (!file.delete() && file.exists()) cleared = false;
        new File(directory(c), ".seen").delete();
        return cleared;
    }

    private CrashJournal() {}
}
