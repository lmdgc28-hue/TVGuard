package com.kmdgc.c2guard;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deterministic redaction for identifiers, credentials, network endpoints and personal paths. */
final class Redaction {
    private static final Pattern[] VALUE_PATTERNS = {
        Pattern.compile("(?i)\\b([0-9a-f]{2}:){5}[0-9a-f]{2}\\b"),
        Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b"),
        Pattern.compile("\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(?i)(android[_-]?id|serial(?:no)?|ro\\.serialno|imei|meid|iccid|account|email|ssid|user(?:name)?|password|passwd|token)\\s*[:=]\\s*[^\\s,;\\\"'}]+"),
        // 16-char hex IDs must contain at least one a-f letter and never touch '.' or other hex digits,
        // so float fractions (e.g. 0.7333323359489441) and pure 16-digit counters are never mangled.
        Pattern.compile("(?<![0-9a-fA-F.])(?=[0-9a-fA-F]{16}(?![0-9a-fA-F.]))(?=[0-9a-fA-F]*[a-fA-F])[0-9a-fA-F]{16}"),
        Pattern.compile("(?i)(?:/home/|/Users/|C:\\\\Users\\\\)[^\\s/\\\\]+"),
        Pattern.compile("(?i)(\"(?:androidId|serial|ssid|email|account)\"\\s*:\\s*\")[^\"]+(\")"),
        Pattern.compile("(?i)((?:android[_-]?id|serial(?:no)?|ro\\.serialno|imei|meid|iccid|account|email|ssid|user(?:name)?|password|passwd|token)[\"']?\\s*[:=]\\s*[\"'])([^\"']{1,200})([\"'])")
    };

    static String hashToken(String value) {
        if (value == null) return "h:empty";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("h:");
            for (int i = 0; i < 6; i++) sb.append(String.format(java.util.Locale.ROOT, "%02x", digest[i] & 255));
            return sb.toString();
        } catch (Exception e) {
            return "h:" + Integer.toHexString(value.hashCode());
        }
    }

    private static final Pattern SENSITIVE_FIELD = Pattern.compile(
            "(?i)^(android[_-]?id|serial(?:no)?|ro\\.serialno|imei|meid|iccid|account|email|ssid|bssid|mac|wifi[_-]?mac|user(?:name)?|password|passwd|token)$");

    /** Field-level redaction for JSON builders: sensitive keys hash even bare values, other values scan for embedded IDs/IPs/MACs/paths. */
    static String redactField(String key, String value) {
        if (value == null || value.isEmpty()) return value == null ? "" : value;
        if (key != null && SENSITIVE_FIELD.matcher(key).matches()) return hashToken(value);
        return redact(value);
    }

    static String redact(String input) {
        if (input == null || input.isEmpty()) return input == null ? "" : input;
        String out = input;
        for (int i = 0; i < VALUE_PATTERNS.length; i++) {
            Pattern p = VALUE_PATTERNS[i];
            Matcher m = p.matcher(out);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String replacement;
                if (i == 3) {
                    String token = m.group(0);
                    int cut = Math.max(token.indexOf('='), token.indexOf(':'));
                    String key = cut > 0 ? token.substring(0, cut + 1) : "id:";
                    String val = cut > 0 && cut + 1 < token.length() ? token.substring(cut + 1) : token;
                    replacement = key + hashToken(val);
                } else if (i == 6) {
                    replacement = m.group(1) + hashToken(m.group(0)) + m.group(2);
                } else if (i == 7) {
                    replacement = m.group(1) + hashToken(m.group(2)) + m.group(3);
                } else {
                    replacement = hashToken(m.group(0));
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            m.appendTail(sb);
            out = sb.toString();
        }
        // Never truncate whole JSON/ZIP documents here: callers bound individual lines/fields,
        // and DiagnosticArchive enforces per-entry and total archive byte limits.
        return out;
    }

    private Redaction() {}
}
