package org.babblelang.ir.hir;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Runtime single-operand coercion and adaptation operations carried by {@link HirExpr.Coerce}
 * ({@code BIP091-D1}).
 */
public sealed interface CoerceOp
        permits CoerceOp.Convert,
                CoerceOp.ProvenConvert,
                CoerceOp.Widen,
                CoerceOp.NonNull,
                CoerceOp.SpreadAdapt,
                CoerceOp.JavaSamAdapt,
                CoerceOp.BoxFlagSet,
                CoerceOp.UnboxFlagSet {

    /**
     * Explicit boxing, unboxing, primitive widening, or range-checked scalar conversion ({@code
     * BIP039-D4}, {@code BIP064-I2}).
     *
     * <p>When {@code checkedArgText != null}, represents an explicit narrowing conversion call
     * (e.g. {@code byte(v: int)}) that performs an unboxed range check at runtime and throws {@code
     * Out of the <type> range: <detail>} if out of bounds.
     */
    record Convert(PrimitiveKind targetKind, String checkedArgText) implements CoerceOp {
        public Convert(PrimitiveKind targetKind) {
            this(targetKind, null);
        }

        public boolean isChecked() {
            return checkedArgText != null;
        }
    }

    /**
     * Statically proven infallible ({@code pure nothrow}) conversion between two concrete {@link
     * PrimitiveKind}s ({@code BIP064-I2}).
     */
    record ProvenConvert(PrimitiveKind targetKind) implements CoerceOp {}

    /**
     * Explicit numeric widening to target rank {@code 1..5} (short, int, long, float, double)
     * ({@code BIP039-D4}).
     */
    record Widen(int wideningRank) implements CoerceOp {}

    /** Non-null assertion ({@code x!}) throwing when the operand evaluates to {@code null}. */
    record NonNull(String expectedType) implements CoerceOp {}

    /** Spread adapter coercion ({@code ...tuple}, {@code BIP059}). */
    record SpreadAdapt(LoweringTargets.SpreadAdapt adapt) implements CoerceOp {}

    /** Java-interop SAM / SAM+markers adapter conversion ({@code BIP022-D7}). */
    record JavaSamAdapt(LoweringTargets.JavaSamTarget target) implements CoerceOp {}

    /**
     * Boxes an unboxed {@code int}/{@code long} flagset bitmask to {@code BabbleFlagSet} ({@code
     * BIP082}).
     */
    record BoxFlagSet(HirFlagSetMeta flagSet) implements CoerceOp {}

    /**
     * Unboxes a {@code BabbleFlagSet} reference to an unboxed {@code int}/{@code long} bitmask
     * ({@code BIP082}).
     */
    record UnboxFlagSet(HirFlagSetMeta flagSet) implements CoerceOp {}
}
