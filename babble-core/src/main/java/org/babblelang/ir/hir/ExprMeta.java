package org.babblelang.ir.hir;

import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.effects.Effect;

/**
 * Per-expression static metadata carried on every {@link HirExpr} node (BIP014-I1).
 *
 * <p>Detaches downstream optimization passes and bytecode emission from ANTLR4 {@code
 * ParserRuleContext} side tables in {@code ScopeAnalysis}.
 */
public record ExprMeta(
        int line,
        PrimitiveKind kind,
        int wideningRank,
        String checkedType,
        EffectSet effects,
        boolean deeplyImmutable,
        boolean stringType,
        boolean frozen,
        boolean unique,
        IntBounds bounds,
        boolean valueIdentity) {
    public ExprMeta {
        kind = kind != null ? kind : PrimitiveKind.NONE;
        effects = effects != null ? effects : EffectSet.EMPTY;
    }

    public ExprMeta(
            int line,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            EffectSet effects,
            boolean deeplyImmutable,
            boolean stringType,
            boolean frozen,
            boolean unique,
            IntBounds bounds) {
        this(
                line,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                (kind != null && kind.isPrimitive()) || stringType);
    }

    public ExprMeta(
            int line,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            EffectSet effects,
            boolean deeplyImmutable,
            boolean stringType,
            boolean frozen,
            boolean unique) {
        this(
                line,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                null,
                (kind != null && kind.isPrimitive()) || stringType);
    }

    public ExprMeta(
            int line,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            EffectSet effects,
            boolean deeplyImmutable,
            boolean stringType) {
        this(
                line,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                false,
                false,
                null,
                (kind != null && kind.isPrimitive()) || stringType);
    }

    public static ExprMeta of(int line, PrimitiveKind kind) {
        boolean imm = kind != null && kind.isPrimitive();
        return new ExprMeta(
                line, kind, -1, null, EffectSet.EMPTY, imm, false, false, false, null, imm);
    }

    public static ExprMeta of(
            int line, PrimitiveKind kind, boolean deeplyImmutable, boolean stringType) {
        return new ExprMeta(
                line,
                kind,
                -1,
                null,
                EffectSet.EMPTY,
                deeplyImmutable,
                stringType,
                false,
                false,
                null,
                (kind != null && kind.isPrimitive()) || stringType);
    }

    public ExprMeta withLine(int newLine) {
        return new ExprMeta(
                newLine,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity);
    }

    public ExprMeta withKind(PrimitiveKind newKind) {
        IntBounds kept =
                (bounds != null && IntBounds.isDiscreteIntegral(newKind) && newKind == kind)
                        ? bounds
                        : null;
        return new ExprMeta(
                line,
                newKind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                kept,
                valueIdentity || (newKind != null && newKind.isPrimitive()));
    }

    public ExprMeta withWideningRank(int newRank) {
        return new ExprMeta(
                line,
                kind,
                newRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity);
    }

    public ExprMeta withCheckedType(String newCheckedType) {
        return new ExprMeta(
                line,
                kind,
                wideningRank,
                newCheckedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity);
    }

    public ExprMeta withFrozen(boolean newFrozen) {
        return new ExprMeta(
                line,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                newFrozen,
                unique,
                bounds,
                valueIdentity);
    }

    public ExprMeta withUnique(boolean newUnique) {
        return new ExprMeta(
                line,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                newUnique,
                bounds,
                valueIdentity);
    }

    public ExprMeta withBounds(IntBounds newBounds) {
        if (java.util.Objects.equals(bounds, newBounds)) {
            return this;
        }
        return new ExprMeta(
                line,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                newBounds,
                valueIdentity);
    }

    public ExprMeta withValueIdentity(boolean newValueIdentity) {
        if (valueIdentity == newValueIdentity) {
            return this;
        }
        return new ExprMeta(
                line,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                newValueIdentity);
    }

    public ExprMeta withoutBounds() {
        return bounds == null ? this : withBounds(null);
    }

    public boolean isPure() {
        return effects.isPure();
    }

    public boolean isCommutative() {
        return effects.has(Effect.COMMUTATIVE);
    }
}
