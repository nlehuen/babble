package org.babblelang.batest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.babblelang.common.TestOnly;

/**
 * Entry point and shared code-budget utilities for {@code .batest.md} (v2) specification files
 * ({@code BIP029-D1}–{@code D10}, retiring legacy v1 {@code .batest}).
 *
 * <p>Enforces readability budgets: each file must not exceed {@link #MAX_FILE_LINES} lines,
 * preambles and virtual modules must be strictly under {@link #MAX_PREAMBLE_CODE_CHARS} code
 * characters, and each test case must be strictly under {@link #MAX_CASE_CODE_CHARS} code
 * characters (excluding Babble comments and outside-fence Markdown prose), unless overridden by
 * {@code ;; babble ... large="<reason>"}.
 */
public final class BatestParser {
    public static final int MAX_FILE_LINES = 1000;
    public static final int MAX_PREAMBLE_CODE_CHARS = 800;
    public static final int MAX_CASE_CODE_CHARS = 400;

    /**
     * Parsing options controlling whether readability size budgets are enforced ({@code
     * BIP041-D4}).
     */
    public record ParseOptions(boolean enforceBudgets) {
        /**
         * Enforces full repository readability budgets (default for {@code
         * babble-tests/src/test/batest/}).
         */
        public static final ParseOptions STRICT = new ParseOptions(true);

        /** Relaxes file-line and code-character budgets for exploratory {@code -crib} probes. */
        public static final ParseOptions RELAXED = new ParseOptions(false);
    }

    private BatestParser() {}

    @TestOnly
    public static BatestFile parse(Path path, String relativePath) throws IOException {
        String content = Files.readString(path, StandardCharsets.UTF_8);
        return parseString(content, relativePath, ParseOptions.STRICT);
    }

    @TestOnly
    public static BatestFile parseString(String content, String sourceName) {
        return parseString(content, sourceName, ParseOptions.STRICT);
    }

    public static BatestFile parseString(String content, String sourceName, ParseOptions options) {
        return BatestV2Parser.parseString(
                content, sourceName, options != null ? options : ParseOptions.STRICT);
    }

    /**
     * Returns the length of {@code source} after removing Babble line ({@code ;; ...}) and block
     * ({@code ;;( ... ;;)}) comments and blank comment-only lines.
     */
    public static int codeLength(String source) {
        return stripComments(source).length();
    }

    /**
     * Strips Babble line and block comments while preserving string and char literals, then drops
     * lines that become blank and trims trailing line whitespace.
     */
    public static String stripComments(String source) {
        if (source == null || source.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(source.length());
        int n = source.length();
        int i = 0;
        while (i < n) {
            char c = source.charAt(i);
            if (c == 'r' && i + 1 < n && source.charAt(i + 1) == '"') {
                if (i + 3 < n && source.charAt(i + 2) == '"' && source.charAt(i + 3) == '"') {
                    out.append("r\"\"\"");
                    i += 4;
                    while (i < n) {
                        if (source.charAt(i) == '"'
                                && i + 2 < n
                                && source.charAt(i + 1) == '"'
                                && source.charAt(i + 2) == '"') {
                            out.append("\"\"\"");
                            i += 3;
                            break;
                        }
                        out.append(source.charAt(i++));
                    }
                } else {
                    out.append("r\"");
                    i += 2;
                    while (i < n) {
                        char sc = source.charAt(i++);
                        out.append(sc);
                        if (sc == '"' || sc == '\n') {
                            break;
                        }
                    }
                }
            } else if (c == '"'
                    && i + 2 < n
                    && source.charAt(i + 1) == '"'
                    && source.charAt(i + 2) == '"') {
                out.append("\"\"\"");
                i += 3;
                while (i < n) {
                    char sc = source.charAt(i);
                    if (sc == '\\' && i + 1 < n) {
                        out.append(sc).append(source.charAt(i + 1));
                        i += 2;
                    } else if (sc == '"'
                            && i + 2 < n
                            && source.charAt(i + 1) == '"'
                            && source.charAt(i + 2) == '"') {
                        out.append("\"\"\"");
                        i += 3;
                        break;
                    } else {
                        out.append(sc);
                        i++;
                    }
                }
            } else if (c == '"') {
                out.append(c);
                i++;
                while (i < n) {
                    char sc = source.charAt(i);
                    out.append(sc);
                    i++;
                    if (sc == '\\' && i < n) {
                        out.append(source.charAt(i));
                        i++;
                    } else if (sc == '"') {
                        break;
                    }
                }
            } else if (c == '\'') {
                out.append(c);
                i++;
                while (i < n) {
                    char cc = source.charAt(i);
                    out.append(cc);
                    i++;
                    if (cc == '\\' && i < n) {
                        out.append(source.charAt(i));
                        i++;
                    } else if (cc == '\'' || cc == '\n') {
                        break;
                    }
                }
            } else if (c == '#') {
                if (i + 1 < n && source.charAt(i + 1) == '(') {
                    i += 2;
                    while (i < n) {
                        if (source.charAt(i) == '#' && i + 1 < n && source.charAt(i + 1) == ')') {
                            i += 2;
                            break;
                        }
                        i++;
                    }
                } else {
                    i += 1;
                    while (i < n && source.charAt(i) != '\n') {
                        i++;
                    }
                }
            } else {
                out.append(c);
                i++;
            }
        }
        String[] rawLines = out.toString().split("\n", -1);
        StringBuilder cleaned = new StringBuilder(out.length());
        for (String line : rawLines) {
            if (!line.isBlank()) {
                if (!cleaned.isEmpty()) {
                    cleaned.append('\n');
                }
                cleaned.append(line.stripTrailing());
            }
        }
        return cleaned.toString().strip();
    }
}
