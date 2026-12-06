package org.babblelang.ir.hir;

/**
 * Call argument (positional when {@link #name()} is {@code null}, named otherwise; {@link
 * #spread()} is {@code true} for a {@code ...tuple} spread argument, {@code BIP059}).
 */
public record HirCallArg(String name, HirExpr value, boolean spread) {
    public HirCallArg(String name, HirExpr value) {
        this(name, value, false);
    }

    public HirCallArg withValue(HirExpr newValue) {
        return newValue == value ? this : new HirCallArg(name, newValue, spread);
    }
}
