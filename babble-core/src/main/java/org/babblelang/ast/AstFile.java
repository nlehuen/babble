package org.babblelang.ast;

import java.util.List;
import org.babblelang.common.SourceSpan;

/** Root AST node of a parsed Babble file or REPL input ({@code BIP015-D4}). */
public record AstFile(List<AstExpr> expressions, SourceSpan span, String source)
        implements AstNode {
    public AstFile(List<AstExpr> expressions, SourceSpan span) {
        this(expressions, span, "");
    }
}
