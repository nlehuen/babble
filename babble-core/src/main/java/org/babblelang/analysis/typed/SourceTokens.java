package org.babblelang.analysis.typed;

import java.util.Arrays;
import org.babblelang.common.SourceSpan;

/**
 * The source of one file and the character offsets of the tokens the parser kept (no whitespace, no
 * comments), so the text of a {@link SourceSpan} can be rebuilt without the AST ({@code
 * BIP053-I1}).
 *
 * <p>{@link #text(SourceSpan)} concatenates the tokens inside a span, which is exactly what the
 * parse tree's {@code getText()} returns for the node the span was taken from. Tree nodes carry
 * spans rather than source strings, and diagnostic labels and runtime messages ask for the text
 * here; no analysis decides anything on it.
 */
public final class SourceTokens {
    public static final SourceTokens EMPTY = new SourceTokens("", new int[0], new int[0]);

    private final String source;
    private final int[] starts;
    private final int[] stops;

    /**
     * @param source the file's text
     * @param starts the first UTF-16 character offset of each kept token, in increasing order
     * @param stops the last UTF-16 character offset (inclusive) of each kept token, parallel to
     *     {@code starts}
     */
    public SourceTokens(String source, int[] starts, int[] stops) {
        if (starts.length != stops.length) {
            throw new IllegalArgumentException("starts and stops differ in length");
        }
        this.source = source != null ? source : "";
        this.starts = starts.clone();
        this.stops = stops.clone();
    }

    /** The file's text. */
    public String source() {
        return source;
    }

    /**
     * The text of the tokens inside {@code span}, or null when the span has no character offsets.
     */
    public String text(SourceSpan span) {
        if (span == null || !span.hasOffsets()) {
            return null;
        }
        int i = Arrays.binarySearch(starts, span.startIndex());
        if (i < 0) {
            i = -i - 1;
        }
        StringBuilder sb = new StringBuilder();
        for (; i < starts.length && stops[i] <= span.stopIndex(); i++) {
            if (starts[i] >= 0 && stops[i] < source.length()) {
                sb.append(source, starts[i], stops[i] + 1);
            }
        }
        return sb.toString();
    }

    /**
     * Whether the raw source slice covered by {@code span} contains a {@code #} line or block
     * comment ({@code BIP066-I3} {@code EmptyCatch}).
     */
    public boolean containsComment(SourceSpan span) {
        if (span == null || !span.hasOffsets() || source.isEmpty()) {
            return false;
        }
        int startChar = span.startIndex();
        int endChar = span.stopIndex() + 1;
        if (startChar < 0 || endChar > source.length()) {
            return false;
        }
        int idx = source.indexOf('#', startChar);
        return idx >= startChar && idx < endChar;
    }
}
