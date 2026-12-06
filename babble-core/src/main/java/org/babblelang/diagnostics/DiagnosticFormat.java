package org.babblelang.diagnostics;

import java.util.Locale;

/** Output format for diagnostics ({@code --error-format=rich|plain|json}, {@code BIP062-D12}). */
public enum DiagnosticFormat {
    RICH,
    PLAIN,
    JSON;

    public static DiagnosticFormat parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    "Empty error format (expected rich, plain, or json)");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "rich" -> RICH;
            case "plain" -> PLAIN;
            case "json" -> JSON;
            default ->
                    throw new IllegalArgumentException(
                            "Unknown error format: " + value + " (expected rich, plain, or json)");
        };
    }

    public static DiagnosticFormat parseOrDefault(String value, DiagnosticFormat fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return parse(value);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
