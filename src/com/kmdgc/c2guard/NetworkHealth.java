package com.kmdgc.c2guard;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Ping output parser and 4K/1080p network verdict math. Pure Java. */
final class NetworkHealth {
    static final class PingStat {
        float avgMs = Float.NaN, jitterMs = Float.NaN, lossPct = Float.NaN;
        int sent = -1, received = -1;
        boolean ok() { return !Float.isNaN(avgMs) && (Float.isNaN(lossPct) || lossPct < 100f); }
    }

    static final class Summary {
        final float gatewayMs, dnsMs, jitterMs, lossPct, dnsResolveMs;
        final String verdict;
        Summary(float gatewayMs, float dnsMs, float jitterMs, float lossPct, float dnsResolveMs, String verdict) {
            this.gatewayMs = gatewayMs; this.dnsMs = dnsMs; this.jitterMs = jitterMs; this.lossPct = lossPct;
            this.dnsResolveMs = dnsResolveMs; this.verdict = verdict;
        }
        String toJson() {
            return JsonLite.object().putNumber("gatewayMs", gatewayMs).putNumber("dnsMs", dnsMs)
                    .putNumber("jitterMs", jitterMs).putNumber("lossPct", lossPct).putNumber("dnsResolveMs", dnsResolveMs)
                    .put("verdict", verdict).finish();
        }
    }

    private static final Pattern TIME_RE = Pattern.compile("time[=<]([0-9]+(?:\\.[0-9]+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOSS_RE = Pattern.compile("(\\d+)%\\s*packet loss", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUMMARY_RTT_RE = Pattern.compile("=\\s*([0-9.]+)/([0-9.]+)/([0-9.]+)/([0-9.]+)\\s*ms");
    private static final Pattern PACKETS_RE = Pattern.compile("(\\d+)\\s+packets? transmitted,\\s+(\\d+)\\s+(?:packets?\\s+)?received", Pattern.CASE_INSENSITIVE);

    static PingStat parsePing(String output) {
        PingStat s = new PingStat();
        if (output == null) return s;
        List<Float> times = new ArrayList<>();
        Matcher tm = TIME_RE.matcher(output);
        while (tm.find()) { try { times.add(Float.parseFloat(tm.group(1))); } catch (Exception ignored) {} }
        if (!times.isEmpty()) {
            double sum = 0; for (float v : times) sum += v;
            s.avgMs = (float) (sum / times.size());
            if (times.size() >= 2) {
                double diff = 0;
                for (int i = 1; i < times.size(); i++) diff += Math.abs(times.get(i) - times.get(i - 1));
                s.jitterMs = (float) (diff / (times.size() - 1));
            } else s.jitterMs = 0f;
        }
        Matcher pk = PACKETS_RE.matcher(output);
        if (pk.find()) {
            s.sent = Integer.parseInt(pk.group(1)); s.received = Integer.parseInt(pk.group(2));
            if (s.sent > 0) s.lossPct = Math.max(0f, (s.sent - s.received) * 100f / s.sent);
        }
        Matcher loss = LOSS_RE.matcher(output);
        if (loss.find()) s.lossPct = Float.parseFloat(loss.group(1));
        if (Float.isNaN(s.avgMs)) {
            Matcher rtt = SUMMARY_RTT_RE.matcher(output);
            if (rtt.find()) {
                s.avgMs = Float.parseFloat(rtt.group(2)); s.jitterMs = Float.parseFloat(rtt.group(4));
            }
        }
        if (Float.isNaN(s.jitterMs) && !Float.isNaN(s.avgMs)) s.jitterMs = 0f;
        return s;
    }

    static String verdict(float gatewayMs, float dnsMs, float jitterMs, float lossPct) {
        float best = Float.isNaN(gatewayMs) ? dnsMs : (Float.isNaN(dnsMs) ? gatewayMs : Math.min(gatewayMs, dnsMs));
        float loss = Float.isNaN(lossPct) ? 100f : lossPct;
        float jit = Float.isNaN(jitterMs) ? 99f : jitterMs;
        if (Float.isNaN(best) || loss >= 50f) return "OFFLINE";
        if (loss < 1f && best < 35f && jit < 12f) return "4K_READY";
        if (loss < 3f && best < 65f && jit < 25f) return "HD_1080";
        return "CHECK_NETWORK";
    }

    /** Tiny float ring for network latency history. */
    static final class Ring {
        static final int CAPACITY = 60;
        private final float[] values = new float[CAPACITY];
        private int next, size;
        Ring() { for (int i = 0; i < CAPACITY; i++) values[i] = Float.NaN; }
        synchronized void add(float v) { values[next] = v; next = (next + 1) % CAPACITY; size = Math.min(CAPACITY, size + 1); }
        synchronized float[] snapshot() {
            float[] out = new float[size];
            for (int i = 0; i < size; i++) out[i] = values[(next - size + i + CAPACITY) % CAPACITY];
            return out;
        }
    }

    private NetworkHealth() {}
}
