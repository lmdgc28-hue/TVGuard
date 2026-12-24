package com.kmdgc.c2guard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-app consecutive failure circuit breaker. Pure Java and persistable. */
final class CircuitBreaker {
    static final class State {
        int failures;
        boolean open;
        String reason = "";
        long lastFailureAt;
    }

    private final int threshold;
    private final Map<String, State> states = new LinkedHashMap<>();

    CircuitBreaker(int threshold) { this.threshold = Math.max(2, Math.min(5, threshold)); }

    synchronized boolean allow(String pkg) {
        State s = states.get(pkg);
        return s == null || !s.open;
    }

    synchronized int openCount() {
        int n = 0; for (State s : states.values()) if (s.open) n++; return n;
    }

    synchronized void record(String pkg, boolean ok, String reason) {
        if (pkg == null || pkg.length() == 0) return;
        if (ok) { states.remove(pkg); return; }
        State s = states.get(pkg);
        if (s == null) { s = new State(); states.put(pkg, s); }
        s.failures++; s.lastFailureAt = System.currentTimeMillis();
        s.reason = clean(reason);
        if (s.failures >= threshold) s.open = true;
    }

    /** Manual health checkup re-includes circuit-broken apps and gives them a clean slate. */
    synchronized int resetForManualCheckup() {
        int reopened = openCount();
        states.clear();
        return reopened;
    }

    synchronized String describe(String pkg) {
        State s = states.get(pkg);
        if (s == null) return "0";
        return s.failures + (s.open ? "(open)" : "");
    }

    synchronized String serialize() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, State> e : states.entrySet()) {
            State s = e.getValue();
            sb.append(e.getKey()).append('|').append(s.failures).append('|').append(s.open ? 1 : 0)
                    .append('|').append(s.lastFailureAt).append('|').append(s.reason).append('\n');
        }
        return sb.toString();
    }

    synchronized void restore(String text) {
        states.clear();
        if (text == null) return;
        for (String line : text.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length < 5 || !CommandPolicy.isPackage(p[0])) continue;
            try {
                State s = new State();
                s.failures = Math.max(0, Integer.parseInt(p[1])); s.open = "1".equals(p[2]);
                s.lastFailureAt = Long.parseLong(p[3]); s.reason = clean(p[4]);
                states.put(p[0], s);
            } catch (Exception ignored) { }
        }
    }

    synchronized List<String> openSummaries() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, State> e : states.entrySet()) if (e.getValue().open)
            out.add(e.getKey() + ": " + e.getValue().reason + " (" + e.getValue().failures + ")");
        return out;
    }

    private static String clean(String s) {
        if (s == null) return "unknown";
        String t = s.replace('|', '/').replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 120 ? t.substring(0, 120) : t;
    }
}
