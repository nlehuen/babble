package org.babblelang.ir.hir;

/**
 * Compile-time-only zero-cost annotation operations carried by {@link HirExpr.Annotation} ({@code
 * BIP091-D1}).
 */
public sealed interface AnnotationOp
        permits AnnotationOp.Narrow,
                AnnotationOp.Move,
                AnnotationOp.Freeze,
                AnnotationOp.TypeApply {

    /**
     * Zero-cost guard dependency anchor ({@code BIP039-D3}).
     *
     * <p>Wraps a narrowed read inside an {@code if}, {@code &&}/{@code ||}, {@code while}, or
     * {@code match} guard scope. Both JVM and Wasm emitters emit the operand directly with zero
     * runtime instructions, while {@code guardId} structurally prevents LICM, AEGraph, and
     * predicate reordering from moving this read above its guarding condition.
     */
    record Narrow(HirExpr.NarrowKind narrowKind, int guardId, String targetDesc)
            implements AnnotationOp {}

    /**
     * Ownership transfer marker ({@code move(x)}), zero-cost at runtime ({@code BIP007-I2}, {@code
     * BIP014-I4}).
     */
    record Move(HirVar var) implements AnnotationOp {}

    /**
     * Deep-immutability marker ({@code freeze(expr)}), zero-cost at runtime ({@code BIP007-I2},
     * {@code BIP014-I4}).
     */
    record Freeze() implements AnnotationOp {
        public static final Freeze INSTANCE = new Freeze();
    }

    /** Explicit generic type application marker ({@code f of T}), zero-cost at runtime. */
    record TypeApply() implements AnnotationOp {
        public static final TypeApply INSTANCE = new TypeApply();
    }
}
