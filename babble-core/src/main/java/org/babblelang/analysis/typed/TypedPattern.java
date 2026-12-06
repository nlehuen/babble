package org.babblelang.analysis.typed;

import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.SourceSpan;

/**
 * Sealed, AST-free pattern hierarchy for {@code match}/{@code case} ({@code BIP038}, {@code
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
            String enumTypeId,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {
        public Range(
                int patternId,
                TypedExpr low,
                TypedExpr high,
                TypedExpr step,
                boolean inclusive,
                PrimitiveKind elemKind,
                boolean stringElement,
                SourceSpan span,
                Object astOrigin) {
            this(
                    patternId,
                    low,
                    high,
                    step,
                    inclusive,
                    elemKind,
                    stringElement,
                    null,
                    span,
                    astOrigin);
        }

        public boolean isEnum() {
            return enumTypeId != null;
        }
    }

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
            TypeDescriptor typeDescriptor,
            boolean isJavaRecord,
            Class<?> javaRecordClass,
            List<Method> javaAccessors,
            Type targetType,
            String builtinName,
            BindingId wholeBinding,
            List<FieldSubPattern> fields,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {
        public RecordDestructure {
            javaAccessors = TypedTreeWalk.copyList(javaAccessors);
            fields = TypedTreeWalk.copyList(fields);
        }
    }

    /**
     * Sequence/tuple destructuring {@code is list(...)} / {@code is array(...)} / {@code is
     * tuple(...)}.
     */
    record SeqDestructure(
            int patternId,
            boolean isArray,
            boolean isTuple,
            Class<?> arrayClass,
            Type targetType,
            String builtinName,
            Type elementType,
            List<Type> elementTypes,
            BindingId wholeBinding,
            List<TypedPattern> prefix,
            boolean hasRest,
            BindingId restBinding,
            SourceSpan span,
            Object astOrigin)
            implements TypedPattern {
        public SeqDestructure {
            prefix = TypedTreeWalk.copyList(prefix);
            elementTypes = TypedTreeWalk.copyList(elementTypes);
        }

        public SeqDestructure(
                int patternId,
                boolean isArray,
                Class<?> arrayClass,
                Type targetType,
                String builtinName,
                Type elementType,
                BindingId wholeBinding,
                List<TypedPattern> prefix,
                boolean hasRest,
                BindingId restBinding,
                SourceSpan span,
                Object astOrigin) {
            this(
                    patternId,
                    isArray,
                    false,
                    arrayClass,
                    targetType,
                    builtinName,
                    elementType,
                    List.of(),
                    wholeBinding,
                    prefix,
                    hasRest,
                    restBinding,
                    span,
                    astOrigin);
        }
    }

    /** Or-pattern {@code case 1 | 2 | 3}. */
    record Or(int patternId, List<TypedPattern> alternatives, SourceSpan span, Object astOrigin)
            implements TypedPattern {
        public Or {
            alternatives = TypedTreeWalk.copyList(alternatives);
        }
    }
}
