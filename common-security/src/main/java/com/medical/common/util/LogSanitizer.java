package com.medical.common.util;

/**
 * Sanitizes user-supplied strings for log output to prevent log injection.
 */
public final class LogSanitizer {

    private LogSanitizer() {
    }

    public static String sanitizeForLog(String input) {
        if (input == null) return "null";
        return input.replaceAll("[\\r\\n\\t\\u0085\\u2028\\u2029]", "_");
    }
}
