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
    private final int[] cpToChar;

    /**
     * @param source the file's text
     * @param starts the first code-point offset of each kept token, in increasing order
     * @param stops the last code-point offset (inclusive) of each kept token, parallel to {@code
     *     starts}
     */
    public SourceTokens(String source, int[] starts, int[] stops) {
        if (starts.length != stops.length) {
            throw new IllegalArgumentException("starts and stops differ in length");
        }
        this.source = source != null ? source : "";
        this.starts = starts.clone();
        this.stops = stops.clone();
        this.cpToChar = buildCodePointOffsets(this.source);
    }

    private static int[] buildCodePointOffsets(String s) {
        int len = s.length();
        boolean hasAstral = false;
        for (int i = 0; i < len; i++) {
            if (Character.isHighSurrogate(s.charAt(i))
                    && i + 1 < len
                    && Character.isLowSurrogate(s.charAt(i + 1))) {
                hasAstral = true;
                break;
            }
        }
        if (!hasAstral) {
            return null;
        }
        int cpCount = s.codePointCount(0, len);
        int[] map = new int[cpCount + 1];
        int cp = 0;
        for (int i = 0; i < len; ) {
            map[cp++] = i;
            i += Character.charCount(s.codePointAt(i));
        }
        map[cp] = len;
        return map;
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
            if (cpToChar != null) {
                int sIdx = starts[i];
                int eIdx = stops[i] + 1;
                if (sIdx >= 0 && eIdx < cpToChar.length) {
                    sb.append(source, cpToChar[sIdx], cpToChar[eIdx]);
                }
            } else if (stops[i] < source.length()) {
                sb.append(source, starts[i], stops[i] + 1);
            }
        }
        return sb.toString();
    }

    /**
     * Whether the raw source slice covered by {@code span} contains a {@code ;;} line or block
     * comment ({@code BIP066-I3} {@code EmptyCatch}).
     */
    public boolean containsComment(SourceSpan span) {
        if (span == null || !span.hasOffsets() || source.isEmpty()) {
            return false;
        }
        int startCp = span.startIndex();
        int endCpExcl = span.stopIndex() + 1;
        int startChar;
        int endChar;
        if (cpToChar != null) {
            if (startCp < 0 || endCpExcl >= cpToChar.length) {
                return false;
            }
            startChar = cpToChar[startCp];
            endChar = cpToChar[endCpExcl];
        } else {
            if (startCp < 0 || endCpExcl > source.length()) {
                return false;
            }
            startChar = startCp;
            endChar = endCpExcl;
        }
        return source.indexOf(";;", startChar) >= startChar
                && source.indexOf(";;", startChar) < endChar;
    }
}
