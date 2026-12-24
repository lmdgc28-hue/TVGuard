package com.kmdgc.c2guard;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Cross-process key=value store with file locks. Avoids Android SharedPreferences cross-process cache staleness. */
final class KeyValueFile {
    private final File file, lockFile;
    private final Map<String, String> cache = new LinkedHashMap<>();

    KeyValueFile(File directory, String name) {
        file = new File(directory, name);
        lockFile = new File(directory, name + ".lock");
    }

    String get(String key) {
        String v = readAll().get(key);
        return v == null ? "" : v;
    }

    Map<String, String> snapshot() { return new LinkedHashMap<>(readAll()); }

    void set(String key, String value) {
        try {
            CrossProcessLock.withLock(lockFile, () -> {
                Map<String, String> all = readAllUnlocked();
                all.put(key, clean(value));
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> e : all.entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
                CrossProcessLock.atomicWrite(file, sb.toString());
                return null;
            });
        } catch (Exception ignored) {}
    }

    private Map<String, String> readAll() {
        try {
            return CrossProcessLock.withLock(lockFile, this::readAllUnlocked);
        } catch (Exception e) {
            synchronized (cache) { return new LinkedHashMap<>(cache); }
        }
    }

    private Map<String, String> readAllUnlocked() {
        Map<String, String> out = new LinkedHashMap<>();
        if (file.isFile()) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq > 0) out.put(line.substring(0, eq).trim(), line.substring(eq + 1));
                }
            } catch (Exception ignored) {}
        }
        synchronized (cache) { cache.clear(); cache.putAll(out); }
        return out;
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace('\n', ' ').replace('\r', ' ').replace('=', '_').trim();
    }
}
