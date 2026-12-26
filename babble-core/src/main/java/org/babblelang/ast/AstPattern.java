package org.babblelang.ast;

import java.util.List;
import org.babblelang.common.SourceSpan;

/**
 * Sealed Java 25 AST hierarchy for {@code match} patterns ({@code BIP038}) and irrefutable {@code
 * def}-level destructuring patterns ({@code BIP077-D3}) ({@code BIP015-D4}).
 */
public sealed interface AstPattern extends AstNode
        permits AstPattern.Or,
                AstPattern.Binding,
                AstPattern.TypeOrDestructure,
                AstPattern.Relational,
                AstPattern.Membership,
                AstPattern.Value {

    record Or(List<AstPattern> alternatives, SourceSpan span) implements AstPattern {}

    record Binding(
            String name, SourceSpan nameSpan, AstType type, PatternArgs args, SourceSpan span)
            implements AstPattern {}

    record TypeOrDestructure(AstType type, PatternArgs args, SourceSpan span)
            implements AstPattern {}

    record Relational(AstType.RelOp op, SourceSpan opSpan, AstExpr rhs, SourceSpan span)
            implements AstPattern {}

    record Membership(AstExpr container, SourceSpan span) implements AstPattern {}

    record Value(AstExpr expr, SourceSpan span) implements AstPattern {}

    record PatternArgs(List<PatternArg> args, RestPattern rest, SourceSpan span)
            implements AstNode {}

    record PatternArg(String label, SourceSpan labelSpan, AstPattern pattern, SourceSpan span)
            implements AstNode {}

    record RestPattern(String bindingName, SourceSpan bindingSpan, SourceSpan span)
            implements AstNode {}

    // --- Irrefutable def-level destructuring patterns (BIP077-D3) ---

    sealed interface DefDestrPattern extends AstNode
            permits DefDestrPattern.DefTuple, DefDestrPattern.DefRecord {
        record DefTuple(List<DefTupleElem> elements, SourceSpan span) implements DefDestrPattern {}

        record DefRecord(
                List<String> targetPath,
                SourceSpan targetSpan,
                List<DefRecordArg> args,
                boolean hasRest,
                SourceSpan span)
                implements DefDestrPattern {}
    }

    sealed interface DefTupleElem extends AstNode permits DefTupleElem.Bind, DefTupleElem.Nested {
        record Bind(String name, SourceSpan nameSpan, AstType type, SourceSpan span)
                implements DefTupleElem {}

        record Nested(DefDestrPattern pattern) implements DefTupleElem {
            @Override
            public SourceSpan span() {
                return pattern.span();
            }
        }
    }

    record DefRecordArg(String fieldName, SourceSpan fieldSpan, DefRecordElem elem, SourceSpan span)
            implements AstNode {}

    sealed interface DefRecordElem extends AstNode
            permits DefRecordElem.Bind, DefRecordElem.Nested {
        record Bind(String name, SourceSpan nameSpan, SourceSpan span) implements DefRecordElem {}

        record Nested(DefDestrPattern pattern) implements DefRecordElem {
            @Override
            public SourceSpan span() {
                return pattern.span();
            }
        }
    }
}
