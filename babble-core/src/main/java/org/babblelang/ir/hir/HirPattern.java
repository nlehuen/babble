package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Sealed hierarchy of target-neutral HIR patterns for {@link HirExpr.Match} ({@code BIP038-D10}).
 * Every node is an immutable Java 21 {@code record} detached from ANTLR4.
 */
public sealed interface HirPattern
        permits HirPattern.Const,
                HirPattern.BabbleEnumConst,
                HirPattern.ValueExpr,
                HirPattern.TypeTest,
                HirPattern.Bind,
                HirPattern.Wildcard,
                HirPattern.Or,
                HirPattern.Relational,
                HirPattern.RangeTest,
                HirPattern.Membership,
                HirPattern.RecordDestructure,
                HirPattern.SequenceDestructure {

    int line();

    /**
     * Visits every embedded child {@link HirExpr} inside this pattern (and any nested sub-patterns)
     * in exact left-to-right evaluation order with zero heap allocation ({@code BIP091-D2}).
     */
    default void forEachChild(Consumer<HirExpr> visitor) {
        switch (this) {
            case Const ignored -> {}
            case BabbleEnumConst ignored -> {}
            case Wildcard ignored -> {}
            case TypeTest ignored -> {}
            case ValueExpr v -> visitor.accept(v.expr());
            case Bind b -> {
                if (b.inner() != null) {
                    b.inner().forEachChild(visitor);
                }
            }
            case Or o -> {
                for (HirPattern alt : o.alternatives()) {
                    alt.forEachChild(visitor);
                }
            }
            case Relational r -> visitor.accept(r.rhs());
            case RangeTest r -> {
                visitor.accept(r.lo());
                visitor.accept(r.hi());
                if (r.step() != null) {
                    visitor.accept(r.step());
                }
            }
            case Membership m -> visitor.accept(m.container());
            case RecordDestructure rd -> {
                for (HirPattern fp : rd.fieldPatterns()) {
                    fp.forEachChild(visitor);
                }
            }
            case SequenceDestructure sd -> {
                for (HirPattern ep : sd.elemPatterns()) {
                    ep.forEachChild(visitor);
                }
            }
        }
    }

    /**
     * Rewrites every embedded child {@link HirExpr} inside this pattern copy-on-write, returning
     * {@code this} by reference identity when no child changed ({@code BIP091-D2}).
     */
    default HirPattern mapChildren(UnaryOperator<HirExpr> transform) {
        return switch (this) {
            case Const c -> c;
            case BabbleEnumConst e -> e;
            case Wildcard w -> w;
            case TypeTest t -> t;
            case ValueExpr v -> {
                HirExpr ne = transform.apply(v.expr());
                yield ne == v.expr() ? v : new ValueExpr(ne, v.line());
            }
            case Bind b -> {
                HirPattern ni = b.inner() != null ? b.inner().mapChildren(transform) : null;
                yield ni == b.inner() ? b : new Bind(b.var(), ni, b.line());
            }
            case Or o -> {
                List<HirPattern> alts = mapPatternList(o.alternatives(), transform);
                yield alts == o.alternatives() ? o : new Or(alts, o.line());
            }
            case Relational r -> {
                HirExpr nr = transform.apply(r.rhs());
                yield nr == r.rhs() ? r : new Relational(r.op(), nr, r.scrutineeKind(), r.line());
            }
            case RangeTest r -> {
                HirExpr nlo = transform.apply(r.lo());
                HirExpr nhi = transform.apply(r.hi());
                HirExpr ns = r.step() != null ? transform.apply(r.step()) : null;
                yield (nlo == r.lo() && nhi == r.hi() && ns == r.step())
                        ? r
                        : new RangeTest(
                                nlo,
                                nhi,
                                ns,
                                r.inclusive(),
                                r.elemKind(),
                                r.stringElement(),
                                r.enumTypeId(),
                                r.line());
            }
            case Membership m -> {
                HirExpr nc = transform.apply(m.container());
                yield nc == m.container()
                        ? m
                        : new Membership(nc, m.kind(), m.elemKind(), m.line());
            }
            case RecordDestructure rd -> {
                List<HirPattern> fps = mapPatternList(rd.fieldPatterns(), transform);
                yield fps == rd.fieldPatterns()
                        ? rd
                        : new RecordDestructure(
                                rd.typeTest(),
                                rd.isJavaRecord(),
                                rd.babbleClassId(),
                                rd.babbleTypeId(),
                                rd.babbleJvmName(),
                                rd.javaRecordClass(),
                                rd.fieldNames(),
                                rd.babbleMemberIndices(),
                                rd.fieldKinds(),
                                rd.javaAccessors(),
                                fps,
                                rd.line(),
                                rd.fieldNominalDescriptors());
            }
            case SequenceDestructure sd -> {
                List<HirPattern> eps = mapPatternList(sd.elemPatterns(), transform);
                yield eps == sd.elemPatterns()
                        ? sd
                        : new SequenceDestructure(
                                sd.typeTest(),
                                sd.isArray(),
                                sd.isTuple(),
                                sd.arrayClass(),
                                sd.elemKind(),
                                sd.elemKinds(),
                                eps,
                                sd.hasRest(),
                                sd.restVar(),
                                sd.line());
            }
        };
    }

    private static List<HirPattern> mapPatternList(
            List<HirPattern> list, UnaryOperator<HirExpr> transform) {
        List<HirPattern> copy = null;
        for (int i = 0; i < list.size(); i++) {
            HirPattern orig = list.get(i);
            HirPattern next = orig.mapChildren(transform);
            if (next != orig) {
                if (copy == null) {
                    copy = new ArrayList<>(list);
                }
                copy.set(i, next);
            }
        }
        return copy != null ? copy : list;
    }

    /**
     * Compile-time constant: {@code null}, scalar literal, {@code String}, or Java {@code enum}
     * constant.
     */
    record Const(
            Object value, Class<?> enumClass, String enumConstantName, PrimitiveKind kind, int line)
            implements HirPattern {
        public Const {
            kind = kind != null ? kind : PrimitiveKind.NONE;
        }

        public boolean isEnum() {
            return enumClass != null && enumConstantName != null;
        }

        public boolean isNull() {
            return value == null && enumClass == null;
        }
    }

    /** Target-neutral canonical Babble {@code enum} constant pattern ({@code BIP056-D11}). */
    record BabbleEnumConst(
            String typeId, String enumName, String constantName, int ordinal, int line)
            implements HirPattern {}

    /** Runtime expression value pattern compared via Babble {@code ==}. */
    record ValueExpr(HirExpr expr, int line) implements HirPattern {}

    /** Runtime type check ({@code is T}, single or intersection chain). */
    record TypeTest(
            String builtin,
            LoweringTargets.IsTarget target,
            List<LoweringTargets.IsTarget> intersectionTargets,
            String descriptor,
            int line)
            implements HirPattern {
        public TypeTest {
            intersectionTargets =
                    intersectionTargets == null ? List.of() : List.copyOf(intersectionTargets);
        }
    }

    /** Pattern binding {@code def x} with optional inner pattern (e.g. {@link TypeTest}). */
    record Bind(HirVar var, HirPattern inner, int line) implements HirPattern {}

    /** Nested wildcard {@code _}. */
    record Wildcard(int line) implements HirPattern {}

    /** Binding-free OR-pattern {@code p1 | p2 | ...}. */
    record Or(List<HirPattern> alternatives, int line) implements HirPattern {
        public Or {
            alternatives = List.copyOf(alternatives);
        }
    }

    /**
     * Relational pattern ({@code <}, {@code <=}, {@code >}, {@code >=}, {@code ==}, {@code !=}).
     */
    record Relational(HirExpr.BinaryOp op, HirExpr rhs, PrimitiveKind scrutineeKind, int line)
            implements HirPattern {
        public Relational {
            scrutineeKind = scrutineeKind != null ? scrutineeKind : PrimitiveKind.NONE;
        }
    }

    /**
     * Zero-allocation {@code BIP031} range-membership pattern ({@code lo..hi}, {@code lo..<hi},
     * optional {@code .step(k)}).
     */
    record RangeTest(
            HirExpr lo,
            HirExpr hi,
            HirExpr step,
            boolean inclusive,
            PrimitiveKind elemKind,
            boolean stringElement,
            String enumTypeId,
            int line)
            implements HirPattern {
        public RangeTest {
            elemKind = elemKind != null ? elemKind : PrimitiveKind.NONE;
        }

        public RangeTest(
                HirExpr lo,
                HirExpr hi,
                HirExpr step,
                boolean inclusive,
                PrimitiveKind elemKind,
                boolean stringElement,
                int line) {
            this(lo, hi, step, inclusive, elemKind, stringElement, null, line);
        }

        public boolean isEnum() {
            return enumTypeId != null;
        }
    }

    /**
     * Membership pattern {@code in container} ({@code Range}, {@code Collection}, {@code Map}, or
     * {@code array}).
     */
    record Membership(
            HirExpr container,
            LoweringTargets.MembershipKind kind,
            PrimitiveKind elemKind,
            int line)
            implements HirPattern {
        public Membership {
            kind = kind != null ? kind : LoweringTargets.MembershipKind.DYNAMIC;
            elemKind = elemKind != null ? elemKind : PrimitiveKind.NONE;
        }
    }

    /** Babble or Java {@code record} destructuring pattern ({@code BIP038-D6}). */
    record RecordDestructure(
            TypeTest typeTest,
            boolean isJavaRecord,
            int babbleClassId,
            String babbleTypeId,
            String babbleJvmName,
            Class<?> javaRecordClass,
            List<String> fieldNames,
            int[] babbleMemberIndices,
            List<PrimitiveKind> fieldKinds,
            List<java.lang.reflect.Method> javaAccessors,
            List<HirPattern> fieldPatterns,
            int line,
            List<String> fieldNominalDescriptors)
            implements HirPattern {
        public RecordDestructure(
                TypeTest typeTest,
                boolean isJavaRecord,
                int babbleClassId,
                String babbleTypeId,
                String babbleJvmName,
                Class<?> javaRecordClass,
                List<String> fieldNames,
                int[] babbleMemberIndices,
                List<PrimitiveKind> fieldKinds,
                List<java.lang.reflect.Method> javaAccessors,
                List<HirPattern> fieldPatterns,
                int line) {
            this(
                    typeTest,
                    isJavaRecord,
                    babbleClassId,
                    babbleTypeId,
                    babbleJvmName,
                    javaRecordClass,
                    fieldNames,
                    babbleMemberIndices,
                    fieldKinds,
                    javaAccessors,
                    fieldPatterns,
                    line,
                    List.of());
        }

        public RecordDestructure {
            fieldNames = List.copyOf(fieldNames);
            babbleMemberIndices =
                    babbleMemberIndices != null ? babbleMemberIndices.clone() : new int[0];
            fieldKinds = List.copyOf(fieldKinds);
            javaAccessors = javaAccessors != null ? List.copyOf(javaAccessors) : List.of();
            fieldPatterns = List.copyOf(fieldPatterns);
            fieldNominalDescriptors =
                    fieldNominalDescriptors != null
                            ? List.copyOf(fieldNominalDescriptors)
                            : List.of();
        }

        public String fieldNominalDescriptor(int index, PrimitiveKind fk) {
            if (fieldNominalDescriptors != null
                    && index >= 0
                    && index < fieldNominalDescriptors.size()
                    && fieldNominalDescriptors.get(index) != null) {
                return fieldNominalDescriptors.get(index);
            }
            return org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(fk);
        }
    }

    /**
     * Sequence/tuple destructuring pattern for {@code list}, {@code array}, and {@code tuple}
     * ({@code BIP038-D7}, {@code BIP059}).
     */
    record SequenceDestructure(
            TypeTest typeTest,
            boolean isArray,
            boolean isTuple,
            Class<?> arrayClass,
            PrimitiveKind elemKind,
            List<PrimitiveKind> elemKinds,
            List<HirPattern> elemPatterns,
            boolean hasRest,
            HirVar restVar,
            int line)
            implements HirPattern {
        public SequenceDestructure(
                TypeTest typeTest,
                boolean isArray,
                Class<?> arrayClass,
                PrimitiveKind elemKind,
                List<HirPattern> elemPatterns,
                boolean hasRest,
                HirVar restVar,
                int line) {
            this(
                    typeTest,
                    isArray,
                    false,
                    arrayClass,
                    elemKind,
                    List.of(),
                    elemPatterns,
                    hasRest,
                    restVar,
                    line);
        }

        public SequenceDestructure {
            elemKind = elemKind != null ? elemKind : PrimitiveKind.NONE;
            elemKinds = elemKinds != null ? List.copyOf(elemKinds) : List.of();
            elemPatterns = List.copyOf(elemPatterns);
        }

        public PrimitiveKind elemKindAt(int index) {
            return index >= 0 && index < elemKinds.size() ? elemKinds.get(index) : elemKind;
        }
    }
}
