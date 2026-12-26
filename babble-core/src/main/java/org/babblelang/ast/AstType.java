package org.babblelang.ast;

import java.util.List;
import org.babblelang.common.SourceSpan;

/**
 * Sealed Java 25 AST hierarchy for Babble type expressions, capability qualifiers, scalar bounds,
 * and path-dependent dimension expressions ({@code BIP015-D4}).
 */
public sealed interface AstType extends AstNode
        permits AstType.Qualified,
                AstType.Union,
                AstType.Intersection,
                AstType.Paren,
                AstType.Simple,
                AstType.Function,
                AstType.Overload,
                AstType.Null {

    enum NullMod {
        NONE,
        NULLABLE,
        NONNULL
    }

    enum RestKind {
        NONE,
        VARIADIC,
        OPTIONAL_VARIADIC
    }

    enum DimOp {
        ADD("+"),
        SUB("-"),
        MUL("*"),
        DIV("/");

        private final String symbol;

        DimOp(String symbol) {
            this.symbol = symbol;
        }

        public String symbol() {
            return symbol;
        }
    }

    enum RelOp {
        LT("<"),
        LTE("<="),
        GT(">"),
        GTE(">="),
        EQ("=="),
        NEQ("!=");

        private final String symbol;

        RelOp(String symbol) {
            this.symbol = symbol;
        }

        public String symbol() {
            return symbol;
        }
    }

    /** Capability prefix on a type ({@code const}, {@code mut}, {@code unique}, etc.). */
    record CapPrefix(AstExpr.WordToken mutability, AstExpr.WordToken sharing, SourceSpan span)
            implements AstNode {
        public boolean isConst() {
            return mutability != null && "const".equals(mutability.text());
        }

        public boolean isMut() {
            return mutability != null && "mut".equals(mutability.text());
        }

        public boolean isUnique() {
            return sharing != null && "unique".equals(sharing.text());
        }

        public boolean isBorrowed() {
            return sharing != null && "borrowed".equals(sharing.text());
        }

        public boolean isShared() {
            return sharing != null && "shared".equals(sharing.text());
        }
    }

    /** Capability-qualified type ({@code capPrefix type}). */
    record Qualified(CapPrefix cap, AstType inner, SourceSpan span) implements AstType {}

    /** Union type ({@code A | B | ...}). */
    record Union(List<AstType> members, SourceSpan span) implements AstType {}

    /** Intersection type ({@code A & B & ...}). */
    record Intersection(List<AstType> members, SourceSpan span) implements AstType {}

    /** Parenthesized type ({@code (T)}, {@code (T)?}, {@code (T)!}). */
    record Paren(AstType inner, NullMod nullMod, SourceSpan span) implements AstType {}

    /** Named or scalar type with optional bounds, nullability modifier, and {@code of} args. */
    record Simple(
            List<String> path,
            boolean isCoreScalar,
            ScalarBounds bounds,
            NullMod nullMod,
            TypeArgs typeArgs,
            SourceSpan span)
            implements AstType {
        public String name() {
            return path.size() == 1 ? path.getFirst() : String.join(".", path);
        }
    }

    /** Function type ({@code fn (of ...)? effectPrefix? (...) (: T)?}). */
    record Function(
            List<TypeParam> typeParams,
            AstExpr.EffectPrefix effects,
            FnTypeParams params,
            AstType returnType,
            SourceSpan span)
            implements AstType {}

    /** Overload type ({@code overload (T1, T2, ...)}). */
    record Overload(List<AstType> alternatives, SourceSpan span) implements AstType {}

    /** The {@code null} type. */
    record Null(SourceSpan span) implements AstType {}

    // --- Type parameters & arguments ---

    sealed interface TypeParam extends AstNode permits TypeParam.Named, TypeParam.Constraint {
        record Named(
                String name,
                SourceSpan nameSpan,
                boolean variadic,
                AstType bound,
                DimExpr boundEqDim,
                SourceSpan span)
                implements TypeParam {}

        record Constraint(DimExpr left, DimExpr right, SourceSpan span) implements TypeParam {}
    }

    record TypeArgs(List<TypeArg> args, boolean parenthesized, SourceSpan span)
            implements AstNode {}

    sealed interface TypeArg extends AstNode
            permits TypeArg.LabeledDim,
                    TypeArg.NamedDimRefinement,
                    TypeArg.DimExprArg,
                    TypeArg.TypeOrDimRef {
        record LabeledDim(String label, SourceSpan labelSpan, DimExpr dim, SourceSpan span)
                implements TypeArg {}

        record NamedDimRefinement(String name, SourceSpan nameSpan, DimExpr dim, SourceSpan span)
                implements TypeArg {}

        record DimExprArg(DimExpr dim, SourceSpan span) implements TypeArg {}

        record TypeOrDimRef(AstType type, boolean pack, SourceSpan span) implements TypeArg {}
    }

    record FnTypeParams(List<FnTypeParam> params, int kwOnlyStart, SourceSpan span)
            implements AstNode {}

    record FnTypeParam(
            String name,
            SourceSpan nameSpan,
            AstType type,
            RestKind restKind,
            boolean optional,
            SourceSpan span)
            implements AstNode {}

    // --- Dimension expressions & constraints (BIP033, BIP079) ---

    sealed interface DimExpr extends AstNode
            permits DimExpr.IntConst, DimExpr.Path, DimExpr.Binary, DimExpr.Paren {
        record IntConst(String rawText, SourceSpan span) implements DimExpr {}

        record Path(List<String> segments, SourceSpan span) implements DimExpr {
            public boolean isThisRooted() {
                return !segments.isEmpty() && "this".equals(segments.getFirst());
            }
        }

        record Binary(DimOp op, DimExpr left, DimExpr right, SourceSpan span) implements DimExpr {}

        record Paren(DimExpr inner, SourceSpan span) implements DimExpr {}
    }

    record DimConstraint(DimExpr left, DimExpr right, SourceSpan span) implements AstNode {}

    // --- Bounded discrete scalar constraints (BIP047-I7) ---

    record ScalarBounds(List<ScalarConstraint> constraints, SourceSpan span) implements AstNode {}

    sealed interface ScalarConstraint extends AstNode
            permits ScalarConstraint.Neq, ScalarConstraint.Rel, ScalarConstraint.Range {
        record Neq(ConstScalarLit lo, Boolean inclusive, ConstScalarLit hi, SourceSpan span)
                implements ScalarConstraint {}

        record Rel(RelOp op, ConstScalarLit bound, SourceSpan span) implements ScalarConstraint {}

        record Range(ConstScalarLit lo, boolean inclusive, ConstScalarLit hi, SourceSpan span)
                implements ScalarConstraint {}
    }

    record ConstScalarLit(
            boolean negated, boolean isLong, boolean isChar, String rawText, SourceSpan span)
            implements AstNode {}
}
