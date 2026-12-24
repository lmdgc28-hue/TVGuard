package com.kmdgc.c2guard;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.Locale;

/** Read-only samples. Missing measurements remain missing. */
final class DiagnosticMetrics {
    static final int CAPACITY = 60;
    static final int MEMORY = 0, SWAP = 1, TEMPERATURE = 2, NETWORK = 3;

    static final class Sample {
        final long time;
        final float memoryMiB, swapMiB, temperatureC, networkMs;
        final int thermal;
        Sample(long time, float memoryMiB, float swapMiB, float temperatureC, int thermal) {
            this(time, memoryMiB, swapMiB, temperatureC, thermal, Float.NaN);
        }
        Sample(long time, float memoryMiB, float swapMiB, float temperatureC, int thermal, float networkMs) {
            this.time = time; this.memoryMiB = memoryMiB; this.swapMiB = swapMiB;
            this.temperatureC = temperatureC; this.thermal = thermal; this.networkMs = networkMs;
        }
        float value(int kind) {
            if (kind == MEMORY) return memoryMiB;
            if (kind == SWAP) return swapMiB;
            if (kind == TEMPERATURE) return temperatureC;
            return networkMs;
        }
    }

    static final class History {
        private final Sample[] samples = new Sample[CAPACITY];
        private int next, size;
        synchronized void add(Sample s) {
            samples[next] = s; next = (next + 1) % CAPACITY; size = Math.min(size + 1, CAPACITY);
        }
        synchronized Sample[] snapshot() {
            Sample[] copy = new Sample[size];
            for (int i = 0; i < size; i++) copy[i] = samples[(next - size + i + CAPACITY) % CAPACITY];
            return copy;
        }
    }

    static Sample sample(Context context) {
        float memory = Float.NaN, swap = Float.NaN, temperature = Float.NaN;
        int thermal = -1;
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(info); memory = info.availMem / 1048576f;
            }
        } catch (RuntimeException ignored) {}
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/meminfo"))) {
            long total = -1, free = -1;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("SwapTotal:")) total = parseKb(line);
                if (line.startsWith("SwapFree:")) free = parseKb(line);
            }
            if (total >= 0 && free >= 0 && free <= total) swap = (total - free) / 1024f;
        } catch (IOException | RuntimeException ignored) {}
        try {
            File[] zones = new File("/sys/class/thermal").listFiles((dir, name) -> name.startsWith("thermal_zone"));
            if (zones != null) for (int i = 0; i < Math.min(zones.length, 64); i++) {
                try {
                    String type = firstLine(new File(zones[i], "type")).toLowerCase(Locale.ROOT);
                    if (!(type.contains("cpu") || type.contains("gpu") || type.contains("soc"))) continue;
                    float value = Long.parseLong(firstLine(new File(zones[i], "temp")).trim()) / 1000f;
                    if (value >= -40f && value <= 150f && (Float.isNaN(temperature) || value > temperature)) temperature = value;
                } catch (IOException | RuntimeException ignored) {}
            }
        } catch (RuntimeException ignored) {}
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm != null) thermal = pm.getCurrentThermalStatus();
            } catch (RuntimeException ignored) {}
        }
        float net = Float.NaN;
        try {
            String s = new KeyValueFile(new java.io.File(context.getApplicationContext().getFilesDir(), "diagnostics"), "runtime_flags.properties").get("net_ms");
            if (s != null && !s.isEmpty()) net = Float.parseFloat(s);
        } catch (Throwable ignored) {}
        if (Float.isNaN(net)) net = Float.intBitsToFloat(context.getSharedPreferences("tvguard_backend_state", Context.MODE_PRIVATE)
                .getInt("net_lat_bits", Float.floatToRawIntBits(Float.NaN)));
        return new Sample(System.currentTimeMillis(), memory, swap, temperature, thermal, net);
    }

    private static String firstLine(File file) throws IOException {
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            return line == null ? "" : line;
        }
    }

    static long parseKb(String line) {
        String[] parts = line.trim().split("\\s+");
        try { return parts.length >= 2 ? Long.parseLong(parts[1]) : -1; }
        catch (NumberFormatException ignored) { return -1; }
    }

    private DiagnosticMetrics() {}
}
