package org.babblelang.runtime.jvm;

import java.util.List;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;

/**
 * {@code java.base}-only runtime error classifier ({@code E0601}–{@code E0610}) and single-span
 * rich/plain/JSON formatter shared by standalone AOT {@link Launcher} and {@code babble-core}
 * ({@code BIP062-D12}).
 *
 * <p>Produces byte-for-byte identical output to {@code org.babblelang.diagnostics
 * .DiagnosticRenderer} on single-span runtime errors while keeping {@code babble-runtime} free of
 * any front-end dependency.
 */
public final class RuntimeDiagnosticFormat {
    public static final String CODE_DIV_BY_ZERO = "E0601";
    public static final String CODE_NULL_DEREF = "E0602";
    public static final String CODE_INDEX_BOUNDS = "E0603";
    public static final String CODE_CAST_FAILED = "E0604";
    public static final String CODE_ASSERT_FAILED = "E0605";
    public static final String CODE_UNCAUGHT_THROW = "E0606";
    public static final String CODE_ARITHMETIC_RANGE = "E0607";
    public static final String CODE_JAVA_EXCEPTION = "E0608";
    public static final String CODE_IMPORT_FAILED = "E0609";
    public static final String CODE_STACK_OVERFLOW = "E0610";

    private static final String ANSI_RESET = "\u001B[0m";
    private static final String ANSI_BOLD_RED = "\u001B[1;31m";
    private static final String ANSI_BOLD_BLUE = "\u001B[1;34m";
    private static final String ANSI_BOLD = "\u001B[1m";

    private RuntimeDiagnosticFormat() {}

    /** Classifies a runtime {@link Throwable} into its stable {@code E0601}–{@code E0610} code. */
    public static String classifyCode(Throwable t) {
        if (t instanceof StackOverflowError) {
            return CODE_STACK_OVERFLOW;
        }
        if (t instanceof ThrownException) {
            return CODE_UNCAUGHT_THROW;
        }
        if (t instanceof ArithmeticException) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("/ by zero")) {
                return CODE_DIV_BY_ZERO;
            }
            return CODE_ARITHMETIC_RANGE;
        }
        if (t instanceof NullPointerException) {
            return CODE_NULL_DEREF;
        }
        if (t instanceof ArrayIndexOutOfBoundsException
                || t instanceof IndexOutOfBoundsException
                || t instanceof NegativeArraySizeException) {
            return CODE_INDEX_BOUNDS;
        }
        if (t instanceof ClassCastException || t instanceof ArrayStoreException) {
            return CODE_CAST_FAILED;
        }
        if (t instanceof BabbleException be) {
            String msg = be.getMessage();
            if (msg != null) {
                if (msg.contains("Division by zero") || msg.contains("/ by zero")) {
                    return CODE_DIV_BY_ZERO;
                }
                if (msg.startsWith("Assertion failed") || msg.equals("Assertion failed")) {
                    return CODE_ASSERT_FAILED;
                }
                if (msg.contains("Cannot import ") || msg.startsWith("Use import(")) {
                    return CODE_IMPORT_FAILED;
                }
                if (msg.startsWith("Name used before definition:")) {
                    return "E0105";
                }
                if (msg.startsWith("Null ")
                        || msg.startsWith("Not a scope:")
                        || msg.contains("null value")
                        || msg.contains("Unexpected null")
                        || msg.contains("Cannot unwrap null")
                        || msg.contains("on null")
                        || msg.endsWith(", got null")) {
                    return CODE_NULL_DEREF;
                }
                if (msg.startsWith("Type error:") || msg.contains("Cannot cast")) {
                    return CODE_CAST_FAILED;
                }
                if (msg.contains("Index out of bounds")
                        || msg.contains("out of bounds")
                        || msg.contains("Negative array size")) {
                    return CODE_INDEX_BOUNDS;
                }
                if (msg.contains("step cannot be 0")
                        || msg.contains("Range step")
                        || msg.contains("Not a number")) {
                    return CODE_ARITHMETIC_RANGE;
                }
            }
            return CODE_UNCAUGHT_THROW;
        }
        if (t instanceof IllegalArgumentException) {
            return CODE_ARITHMETIC_RANGE;
        }
        return CODE_JAVA_EXCEPTION;
    }

    /** Short primary caret label describing the runtime error class. */
    public static String classifyLabel(String code) {
        if (code == null) {
            return "runtime error";
        }
        return switch (code) {
            case CODE_DIV_BY_ZERO -> "runtime arithmetic error";
            case CODE_NULL_DEREF -> "null dereference";
            case CODE_INDEX_BOUNDS -> "index out of bounds";
            case CODE_CAST_FAILED -> "runtime cast failed";
            case CODE_ASSERT_FAILED -> "assertion failed here";
            case CODE_UNCAUGHT_THROW -> "thrown here";
            case CODE_ARITHMETIC_RANGE -> "runtime arithmetic error";
            case CODE_JAVA_EXCEPTION -> "Java exception raised here";
            case CODE_IMPORT_FAILED -> "module import failed here";
            case CODE_STACK_OVERFLOW -> "stack overflow";
            default -> "runtime error";
        };
    }

    /** Extracts a human-readable runtime error message consistent across JVM and AOT modes. */
    public static String extractMessage(Throwable t) {
        if (t instanceof StackOverflowError) {
            return "Stack overflow";
        }
        if (t instanceof BabbleException) {
            return t.getMessage() != null ? t.getMessage() : "Babble error";
        }
        if (t instanceof ThrownException te) {
            return ErrorFormat.format(te.value());
        }
        if (t instanceof ArrayStoreException
                || t instanceof ArrayIndexOutOfBoundsException
                || t instanceof NegativeArraySizeException) {
            return ErrorFormat.formatThrowable(t);
        }
        return ErrorFormat.formatJavaException(t);
    }

    /**
     * Formats a legacy plain single-line error: {@code Error: <msg> in <file> at line number L}.
     */
    public static String formatPlain(String message, SourceSpan span) {
        StringBuilder sb = new StringBuilder();
        sb.append("Error: ").append(message);
        if (span != null && span.sourceName() != null) {
            sb.append(" in ").append(span.sourceName());
            if (span.hasLocation()) {
                sb.append(" at line number ").append(span.line());
                if (span.hasColumn()) {
                    sb.append(", column ").append(span.column());
                }
            }
        }
        return sb.toString();
    }

    /**
     * Formats a single-span rich runtime diagnostic matching {@code DiagnosticRenderer} byte for
     * byte, plus optional demangled Babble stack frames.
     */
    public static String formatRich(
            String code,
            String message,
            SourceSpan span,
            String label,
            String sourceText,
            List<BabbleFrame> frames,
            boolean ansiColor,
            boolean showInlinedTag) {
        StringBuilder sb = new StringBuilder();
        if (ansiColor) {
            sb.append(ANSI_BOLD_RED);
        }
        sb.append("error");
        if (code != null && !code.isEmpty()) {
            sb.append('[').append(code).append(']');
        }
        if (ansiColor) {
            sb.append(ANSI_RESET).append(ANSI_BOLD);
        }
        sb.append(": ").append(message);
        if (ansiColor) {
            sb.append(ANSI_RESET);
        }

        if (span != null && span.hasLocation() && span.sourceName() != null) {
            int lineNum = span.line();
            int gutter = Math.max(2, Integer.toString(lineNum).length());
            String pad = " ".repeat(gutter);
            sb.append('\n');
            sb.append(pad);
            if (ansiColor) {
                sb.append(ANSI_BOLD_BLUE);
            }
            sb.append("--> ");
            if (ansiColor) {
                sb.append(ANSI_RESET);
            }
            sb.append(span.sourceName()).append(':').append(lineNum);
            if (span.hasColumn()) {
                sb.append(':').append(span.column());
            }

            String sourceLine = extractLine(sourceText, lineNum);
            if (sourceLine != null) {
                String expanded = expandTabs(sourceLine);
                sb.append('\n').append(pad);
                appendGutterBar(sb, ansiColor);
                sb.append('\n');
                if (ansiColor) {
                    sb.append(ANSI_BOLD_BLUE);
                }
                sb.append(String.format("%" + gutter + "d", lineNum)).append(" | ");
                if (ansiColor) {
                    sb.append(ANSI_RESET);
                }
                sb.append(expanded);
                sb.append('\n').append(pad);
                appendGutterBar(sb, ansiColor);
                sb.append(' ');

                int startDisp;
                int caretLen;
                if (span.hasColumn()) {
                    startDisp = displayCol(sourceLine, span.column());
                    int endCol =
                            span.endLine() == lineNum && span.endColumn() >= span.column()
                                    ? span.endColumn()
                                    : span.column();
                    int endDisp = displayCol(sourceLine, endCol);
                    caretLen = Math.max(1, endDisp - startDisp + 1);
                } else {
                    int firstNonWs = firstNonWhitespaceDisplayCol(expanded);
                    int trimmedLen = expanded.stripTrailing().length();
                    startDisp = firstNonWs;
                    caretLen = Math.max(1, trimmedLen - firstNonWs);
                }
                sb.append(" ".repeat(startDisp));
                if (ansiColor) {
                    sb.append(ANSI_BOLD_RED);
                }
                sb.append("^".repeat(caretLen));
                if (label != null && !label.isEmpty()) {
                    sb.append(' ').append(label);
                }
                if (ansiColor) {
                    sb.append(ANSI_RESET);
                }
            }
        }

        if (frames != null && !frames.isEmpty()) {
            sb.append('\n').append(BabbleStackTrace.formatFrames(frames, showInlinedTag));
        }
        return sb.toString();
    }

    /** Formats a single-span runtime diagnostic as NDJSON matching {@code BIP062} §8.3. */
    public static String formatJson(
            String code, String message, SourceSpan span, String label, List<BabbleFrame> frames) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"code\":").append(jsonStr(code));
        sb.append(",\"severity\":\"error\"");
        sb.append(",\"category\":\"runtime\"");
        sb.append(",\"message\":").append(jsonStr(message));
        sb.append(",\"primary\":");
        if (span != null && span.hasLocation()) {
            sb.append("{\"file\":").append(jsonStr(span.sourceName()));
            sb.append(",\"line\":").append(span.line());
            sb.append(",\"column\":").append(span.column());
            sb.append(",\"endLine\":").append(span.endLine() > 0 ? span.endLine() : span.line());
            sb.append(",\"endColumn\":").append(span.endColumn());
            sb.append(",\"label\":").append(jsonStr(label != null ? label : ""));
            sb.append('}');
        } else {
            sb.append("null");
        }
        sb.append(",\"secondary\":[],\"notes\":[],\"helps\":[],\"frames\":[");
        if (frames != null) {
            for (int i = 0; i < frames.size(); i++) {
                BabbleFrame f = frames.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                sb.append("{\"module\":").append(jsonStr(f.moduleName()));
                sb.append(",\"symbol\":").append(jsonStr(f.symbolName()));
                sb.append(",\"line\":").append(f.line());
                sb.append(",\"inlined\":").append(f.inlined()).append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendGutterBar(StringBuilder sb, boolean ansiColor) {
        if (ansiColor) {
            sb.append(ANSI_BOLD_BLUE);
        }
        sb.append(" |");
        if (ansiColor) {
            sb.append(ANSI_RESET);
        }
    }

    private static String extractLine(String sourceText, int lineNum) {
        if (sourceText == null || lineNum <= 0) {
            return null;
        }
        int cur = 1;
        int start = 0;
        int len = sourceText.length();
        while (cur < lineNum && start <= len) {
            int nl = sourceText.indexOf('\n', start);
            if (nl < 0) {
                return null;
            }
            start = nl + 1;
            cur++;
        }
        if (cur != lineNum || start > len) {
            return null;
        }
        int end = sourceText.indexOf('\n', start);
        if (end < 0) {
            end = len;
        }
        if (end > start && sourceText.charAt(end - 1) == '\r') {
            end--;
        }
        return sourceText.substring(start, end);
    }

    /** Expands {@code \t} to 4 spaces consistently for display and caret alignment. */
    public static String expandTabs(String line) {
        if (line.indexOf('\t') < 0) {
            return line;
        }
        StringBuilder sb = new StringBuilder(line.length() + 16);
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\t') {
                sb.append("    ");
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Maps a 1-based character column in {@code rawLine} to a 0-based expanded display column. */
    public static int displayCol(String rawLine, int oneBasedCol) {
        int col = 0;
        int limit = Math.min(Math.max(0, oneBasedCol - 1), rawLine.length());
        for (int i = 0; i < limit; i++) {
            col += rawLine.charAt(i) == '\t' ? 4 : 1;
        }
        if (oneBasedCol - 1 > rawLine.length()) {
            col += (oneBasedCol - 1) - rawLine.length();
        }
        return col;
    }

    private static int firstNonWhitespaceDisplayCol(String expanded) {
        for (int i = 0; i < expanded.length(); i++) {
            if (!Character.isWhitespace(expanded.charAt(i))) {
                return i;
            }
        }
        return 0;
    }

    /** Escapes a Java string as a JSON string literal. */
    public static String jsonStr(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
