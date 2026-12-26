package org.babblelang.analysis;

import org.babblelang.ast.AstNode;
import org.babblelang.common.SourceSpan;

/** AST factories for {@link SourceSpan} ({@code BIP062-D2}, {@code BIP015-D4}). */
public final class AstSpans {
    private AstSpans() {}

    /** Builds a {@link SourceSpan} for {@code node} attributed to {@code sourceName}. */
    public static SourceSpan of(String sourceName, AstNode node) {
        if (node == null) {
            return SourceSpan.UNKNOWN;
        }
        return sourceName != null ? node.span().withSourceName(sourceName) : node.span();
    }

    /** Builds a {@link SourceSpan} for {@code node} with an unspecified {@code sourceName}. */
    public static SourceSpan of(AstNode node) {
        return node != null ? node.span() : SourceSpan.UNKNOWN;
    }

    /** Attributes {@code span} with {@code sourceName} when non-null. */
    public static SourceSpan of(String sourceName, SourceSpan span) {
        if (span == null) {
            return SourceSpan.UNKNOWN;
        }
        return sourceName != null ? span.withSourceName(sourceName) : span;
    }
}
