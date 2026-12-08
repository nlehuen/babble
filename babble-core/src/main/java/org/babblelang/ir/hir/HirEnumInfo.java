package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TypeDescriptor;

/**
 * Target-neutral HIR metadata attached to {@link HirClass} when {@code shape.isEnum()} ({@code
 * BIP056-D11}). {@code perEval} and {@code perEvalValues} mirror {@code
 * TypeDescriptor.enumPerEval}/{@code enumPerEvalValues}: a backend that shares enum constants
 * across evaluations of one compiled script gives such an enum per-evaluation class state (and
 * backing values).
 */
public record HirEnumInfo(
        List<HirEnumConstant> constants,
        Map<String, Integer> aliases,
        PrimitiveKind valueKind,
        String valueJvmDesc,
        TypeDescriptor.ValueOrder valueOrder,
        boolean hasValue,
        boolean needsRuntimeDuplicateCheck,
        boolean perEval,
        boolean perEvalValues) {

    public record HirEnumConstant(
            String name,
            int ordinal,
            HirExpr initExpr,
            Object constScalarValue,
            PrimitiveKind constScalarKind,
            boolean hasConstNull) {
        public HirEnumConstant {
            constScalarKind = constScalarKind != null ? constScalarKind : PrimitiveKind.NONE;
        }

        public boolean hasConstValue() {
            return constScalarValue != null || hasConstNull;
        }

        public HirEnumConstant withInitExpr(HirExpr newInit) {
            return new HirEnumConstant(
                    name, ordinal, newInit, constScalarValue, constScalarKind, hasConstNull);
        }
    }

    public HirEnumInfo {
        constants = constants != null ? List.copyOf(constants) : List.of();
        aliases =
                aliases != null
                        ? Collections.unmodifiableMap(new LinkedHashMap<>(aliases))
                        : Map.of();
        valueKind = valueKind != null ? valueKind : PrimitiveKind.NONE;
        valueOrder = valueOrder != null ? valueOrder : TypeDescriptor.ValueOrder.NONE;
    }

    public HirEnumInfo withConstants(List<HirEnumConstant> newConstants) {
        return new HirEnumInfo(
                newConstants,
                aliases,
                valueKind,
                valueJvmDesc,
                valueOrder,
                hasValue,
                needsRuntimeDuplicateCheck,
                perEval,
                perEvalValues);
    }

    /** Rewrites all constant initializer expressions, returning {@code this} if unchanged. */
    public HirEnumInfo rewriteInits(UnaryOperator<HirExpr> fn) {
        List<HirEnumConstant> copy = null;
        for (int i = 0; i < constants.size(); i++) {
            HirEnumConstant c = constants.get(i);
            if (c.initExpr() != null) {
                HirExpr ni = fn.apply(c.initExpr());
                if (ni != c.initExpr()) {
                    if (copy == null) {
                        copy = new ArrayList<>(constants);
                    }
                    copy.set(i, c.withInitExpr(ni));
                }
            }
        }
        return copy == null ? this : withConstants(copy);
    }

    /** Resolves a canonical constant or alias name to its canonical ordinal, or {@code -1}. */
    public int resolveOrdinal(String name) {
        for (HirEnumConstant c : constants) {
            if (c.name().equals(name)) {
                return c.ordinal();
            }
        }
        Integer aliasOrd = aliases.get(name);
        return aliasOrd != null ? aliasOrd : -1;
    }
}
