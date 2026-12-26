package org.babblelang.ast;

import java.util.List;
import org.babblelang.common.SourceSpan;

/**
 * Sealed Java 25 AST hierarchy for {@code axiom} declarations ({@code BIP019}, {@code BIP054},
 * {@code BIP015-D4}).
 */
public final class AstAxiom {
    private AstAxiom() {}

    public record Target(List<String> segments, SourceSpan span) implements AstNode {
        public String dotted() {
            return String.join(".", segments);
        }
    }

    public record AxiomEffectPrefix(
            List<AstExpr.WordToken> words, AstExpr.CallingClause callingClause, SourceSpan span)
            implements AstNode {}

    public record AxiomMember(String name, SourceSpan nameSpan, AxiomType type, SourceSpan span)
            implements AstNode {}

    public sealed interface AxiomType extends AstNode
            permits AxiomType.Fn, AxiomType.Class, AxiomType.Value {
        record Fn(
                List<AstType.TypeParam> typeParams,
                AxiomEffectPrefix effectPrefix,
                AstType.FnTypeParams params,
                AstType returnType,
                SourceSpan span)
                implements AxiomType {}

        record Class(
                List<AstExpr.WordToken> classWords,
                List<AxiomMember> instanceMembers,
                List<AxiomMember> staticMembers,
                SourceSpan span)
                implements AxiomType {}

        record Value(AstType type, SourceSpan span) implements AxiomType {}
    }
}
