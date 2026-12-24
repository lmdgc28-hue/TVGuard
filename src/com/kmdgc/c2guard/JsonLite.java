package com.kmdgc.c2guard;

/** Minimal deterministic JSON builder usable on Android and desktop JVM tests without org.json stubs. */
final class JsonLite {
    private final StringBuilder sb = new StringBuilder(512);
    private final boolean array;
    private boolean first = true;

    private JsonLite(boolean array) { this.array = array; sb.append(array ? '[' : '{'); }
    static JsonLite object() { return new JsonLite(false); }
    static JsonLite array() { return new JsonLite(true); }

    JsonLite put(String key, String value) {
        comma(); field(key); if (value == null) sb.append("null"); else sb.append(quote(Redaction.redactField(key, value)));
        return this;
    }
    JsonLite putRaw(String key, String value) { comma(); field(key); sb.append(value == null ? "null" : value); return this; }
    JsonLite put(String key, boolean value) { comma(); field(key); sb.append(value); return this; }
    JsonLite put(String key, long value) { comma(); field(key); sb.append(value); return this; }
    JsonLite put(String key, int value) { comma(); field(key); sb.append(value); return this; }
    JsonLite putNumber(String key, double value) {
        comma(); field(key); sb.append(Double.isNaN(value) || Double.isInfinite(value) ? "null" : Double.toString(value)); return this;
    }
    JsonLite add(String rawJson) { comma(); sb.append(rawJson == null ? "null" : rawJson); return this; }
    JsonLite addString(String value) { return add(value == null ? "null" : quote(Redaction.redact(value))); }

    String finish() { return sb.append(array ? ']' : '}').toString(); }

    private void comma() { if (!first) sb.append(','); first = false; }
    private void field(String k) { sb.append(quote(k)).append(':'); }

    static String quote(String s) {
        if (s == null) return "null";
        StringBuilder out = new StringBuilder(s.length() + 16).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20) out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    else out.append(c);
            }
        }
        return out.append('"').toString();
    }

    static String quoteArray(String[] values) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) { if (i > 0) b.append(','); b.append(quote(values[i])); }
        return b.append(']').toString();
    }

    static String stringArray(java.util.List<String> items) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) { if (i > 0) b.append(','); b.append(quote(Redaction.redact(items.get(i)))); }
        return b.append(']').toString();
    }
}
