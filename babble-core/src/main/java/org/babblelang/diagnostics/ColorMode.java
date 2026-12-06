package org.babblelang.diagnostics;

import java.util.Locale;

/** ANSI color policy ({@code --color=auto|always|never}, honoring {@code NO_COLOR}). */
public enum ColorMode {
    AUTO,
    ALWAYS,
    NEVER;

    public static ColorMode parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    "Empty color mode (expected auto, always, or never)");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "auto" -> AUTO;
            case "always" -> ALWAYS;
            case "never" -> NEVER;
            default ->
                    throw new IllegalArgumentException(
                            "Unknown color mode: " + value + " (expected auto, always, or never)");
        };
    }

    public static ColorMode parseOrDefault(String value, ColorMode fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return parse(value);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    /** Resolves whether ANSI escape sequences should be emitted for a stream. */
    public boolean useColor(boolean isTty) {
        return useColor(isTty, System.getenv("NO_COLOR"));
    }

    /** Package-friendly deterministic overload for testing {@code NO_COLOR} handling. */
    public boolean useColor(boolean isTty, String noColorEnv) {
        return switch (this) {
            case ALWAYS -> true;
            case NEVER -> false;
            case AUTO -> isTty && (noColorEnv == null || noColorEnv.isEmpty());
        };
    }
}
