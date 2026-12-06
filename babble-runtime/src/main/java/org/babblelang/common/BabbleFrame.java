package org.babblelang.common;

/**
 * A single demangled Babble (or host Java interop) call frame for unified stack-trace formatting
 * across the Java {@code Interpreter}, compiled JVM bytecode, WebAssembly 3.0, standalone AOT
 * {@code Launcher}, and {@code babblebabble} ({@code BIP062-D2}, {@code BIP062-D5}).
 */
public record BabbleFrame(String moduleName, String symbolName, int line, boolean inlined) {

    public BabbleFrame {
        moduleName = moduleName != null && !moduleName.isEmpty() ? moduleName : "<unknown>";
        symbolName = symbolName != null && !symbolName.isEmpty() ? symbolName : "<module>";
    }

    /** Formats as {@code at <symbol> (<module>:<line>)[ [inlined]]}. */
    public String format(boolean showInlinedTag) {
        StringBuilder sb = new StringBuilder();
        sb.append("at ").append(symbolName).append(" (").append(moduleName);
        if (line > 0) {
            sb.append(':').append(line);
        }
        sb.append(')');
        if (showInlinedTag && inlined) {
            sb.append(" [inlined]");
        }
        return sb.toString();
    }

    /** Formats with {@code [inlined]} tag preserved when {@link #inlined()} is true. */
    public String format() {
        return format(true);
    }

    /** Returns an equivalent logical frame with {@code inlined = false}. */
    public BabbleFrame withoutInlined() {
        return inlined ? new BabbleFrame(moduleName, symbolName, line, false) : this;
    }
}
