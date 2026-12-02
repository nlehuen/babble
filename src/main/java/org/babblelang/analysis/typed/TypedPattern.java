package org.babblelang.analysis.typed;

import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.Capability;
import org.babblelang.analysis.LoweringTargets;
import org.babblelang.analysis.PrimitiveKind;
import org.babblelang.analysis.Type;
import org.babblelang.analysis.TypeNode;

/**
 * Sealed, ANTLR-free pattern hierarchy for {@code match}/{@code case} ({@code BIP038}, {@code
 * BIP053-I1}).
 */
public sealed interface TypedPattern {
    int patternId();

    SourceSpan span();

    Object astOrigin();

    /** Wildcard {@code _} or bare binding {@code def x} / {@code def x: T}. */
    record Bind(
            int patternId,
            BindingId binding,
            String name,
            Type targetType,
            boolean hasExplicitTypeTest,
            String builtinName,
            Capability capability,
            boolean readOnlyNarrowed,
            TypedPattern nested,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {}

    /** Value equality pattern {@code case 42} or {@code case expr}. */
    record Value(
            int patternId,
            TypedExpr expr,
            LoweringTargets.PatternConst patternConst,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {}

    /** Range pattern {@code case 1..10}, {@code case 1..<10}, or {@code case (1..10).step(2)}. */
    record Range(
            int patternId,
            TypedExpr low,
            TypedExpr high,
            TypedExpr step,
            boolean inclusive,
            PrimitiveKind elemKind,
            boolean stringElement,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {}

    /** Relational pattern {@code case < 10}, {@code case >= 0}, etc. */
    record Relational(
            int patternId,
            String op,
            TypedExpr rhs,
            TypedExpr.ResolvedOperator resolvedOp,
            PrimitiveKind scrutineeKind,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {}

    /** Membership pattern {@code case in container}. */
    record InCollection(
            int patternId,
            TypedExpr container,
            LoweringTargets.MembershipTarget membershipTarget,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {}

    /** Type test {@code case is T} (optionally wrapping a destructure pattern). */
    record TypeTest(
            int patternId,
            Type targetType,
            String builtinName,
            Capability capability,
            boolean readOnlyNarrowed,
            TypedPattern nested,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {}

    /** One field sub-pattern in a {@link RecordDestructure}. */
    record FieldSubPattern(
            String fieldName, int fieldIndex, Type fieldType, TypedPattern pattern) {}

    /**
     * Positional or named record destructuring {@code is Point(def x, def y)} / {@code def p:
     * Point(...)}.
     */
    record RecordDestructure(
            int patternId,
            TypeNode typeNode,
            boolean isJavaRecord,
            Class<?> javaRecordClass,
            List<Method> javaAccessors,
            Type targetType,
            String builtinName,
            Capability capability,
            boolean readOnlyNarrowed,
            BindingId wholeBinding,
            List<FieldSubPattern> fields,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {
        public RecordDestructure {
            javaAccessors = javaAccessors != null ? List.copyOf(javaAccessors) : List.of();
            fields = fields != null ? List.copyOf(fields) : List.of();
        }
    }

    /** Sequence destructuring {@code is list(def h, ...def tail)} / {@code is array(...)}. */
    record SeqDestructure(
            int patternId,
            boolean isArray,
            Class<?> arrayClass,
            Type targetType,
            String builtinName,
            Type elementType,
            Capability capability,
            boolean readOnlyNarrowed,
            BindingId wholeBinding,
            List<TypedPattern> prefix,
            boolean hasRest,
            BindingId restBinding,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {
        public SeqDestructure {
            prefix = prefix != null ? List.copyOf(prefix) : List.of();
        }
    }

    /** Or-pattern {@code case 1 | 2 | 3}. */
    record Or(int patternId, List<TypedPattern> alternatives, SourceSpan span, Object astOrigin)
            implements TypedPattern {
        public Or {
            alternatives = alternatives != null ? List.copyOf(alternatives) : List.of();
        }
    }
}
