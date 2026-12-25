package org.babblelang.ir.hir;

import java.util.Objects;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.SourceSpan;
import org.babblelang.effects.Effect;

/**
 * Per-expression static metadata carried on every {@link HirExpr} node ({@code BIP014-I1}, {@code
 * BIP061-I2}, {@code BIP062-D7}, {@code BIP082-D1}).
 *
 * <p>Carries a full file-aware {@link SourceSpan} and optional {@link InlineSite} provenance chain
 * alongside type, effect, capability, value-range, and unboxed flagset metadata while preserving
 * {@link #line()} for concise downstream checks.
 */
public record ExprMeta(
        SourceSpan span,
        InlineSite inlineSite,
        PrimitiveKind kind,
        int wideningRank,
        String checkedType,
        EffectSet effects,
        boolean deeplyImmutable,
        boolean stringType,
        boolean frozen,
        boolean unique,
        IntBounds bounds,
        boolean valueIdentity,
        boolean nonNull,
        boolean enumType,
        HirFlagSetMeta flagSet) {
    public ExprMeta {
        span = span != null ? span : SourceSpan.UNKNOWN;
        kind = kind != null ? kind : PrimitiveKind.NONE;
        effects = effects != null ? effects : EffectSet.EMPTY;
    }

    public ExprMeta(
            SourceSpan span,
            InlineSite inlineSite,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            EffectSet effects,
            boolean deeplyImmutable,
            boolean stringType,
            boolean frozen,
            boolean unique,
            IntBounds bounds,
            boolean valueIdentity,
            boolean nonNull,
            boolean enumType) {
        this(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                null);
    }

    public ExprMeta(
            SourceSpan span,
            InlineSite inlineSite,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            EffectSet effects,
            boolean deeplyImmutable,
            boolean stringType,
            boolean frozen,
            boolean unique,
            IntBounds bounds,
            boolean valueIdentity,
            boolean nonNull) {
        this(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                false,
                null);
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
            IntBounds bounds,
            boolean valueIdentity,
            boolean nonNull) {
        this(
                SourceSpan.lineOnly(null, line),
                null,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull);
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
            IntBounds bounds,
            boolean valueIdentity) {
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
                valueIdentity,
                defaultNonNull(kind, stringType));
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
                defaultNonNull(kind, stringType));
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
                null);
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
                false);
    }

    private static boolean defaultNonNull(PrimitiveKind kind, boolean stringType) {
        return (kind != null && kind.isPrimitive()) || stringType;
    }

    public static ExprMeta of(int line, PrimitiveKind kind) {
        return of(SourceSpan.lineOnly(null, line), kind);
    }

    public static ExprMeta of(SourceSpan span, PrimitiveKind kind) {
        boolean imm = defaultNonNull(kind, false);
        return new ExprMeta(
                span,
                null,
                kind,
                -1,
                null,
                EffectSet.EMPTY,
                imm,
                false,
                false,
                false,
                null,
                imm,
                imm);
    }

    public static ExprMeta of(
            int line, PrimitiveKind kind, boolean deeplyImmutable, boolean stringType) {
        boolean nn = defaultNonNull(kind, stringType);
        return new ExprMeta(
                SourceSpan.lineOnly(null, line),
                null,
                kind,
                -1,
                null,
                EffectSet.EMPTY,
                deeplyImmutable,
                stringType,
                false,
                false,
                null,
                nn,
                nn);
    }

    /** 1-based start line of {@link #span()} (0 if unknown). */
    public int line() {
        return span.line();
    }

    public ExprMeta withLine(int newLine) {
        SourceSpan nextSpan =
                span.line() == newLine ? span : SourceSpan.lineOnly(span.sourceName(), newLine);
        return new ExprMeta(
                nextSpan,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withSpan(SourceSpan newSpan) {
        SourceSpan resolved = newSpan != null ? newSpan : SourceSpan.UNKNOWN;
        if (Objects.equals(span, resolved)) {
            return this;
        }
        return new ExprMeta(
                resolved,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withInlineSite(InlineSite newInlineSite) {
        if (Objects.equals(inlineSite, newInlineSite)) {
            return this;
        }
        return new ExprMeta(
                span,
                newInlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withSpanAndInlineSite(SourceSpan newSpan, InlineSite newInlineSite) {
        return new ExprMeta(
                newSpan,
                newInlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withKind(PrimitiveKind newKind) {
        IntBounds kept =
                (bounds != null && IntBounds.isDiscreteIntegral(newKind) && newKind == kind)
                        ? bounds
                        : null;
        boolean nextEnum = enumType && (newKind == null || !newKind.isPrimitive());
        HirFlagSetMeta nextFs = (newKind == kind) ? flagSet : null;
        return new ExprMeta(
                span,
                inlineSite,
                newKind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                kept,
                valueIdentity || (newKind != null && newKind.isPrimitive()),
                nonNull || (newKind != null && newKind.isPrimitive()),
                nextEnum,
                nextFs);
    }

    public ExprMeta withWideningRank(int newRank) {
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                newRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withCheckedType(String newCheckedType) {
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                newCheckedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withEffects(EffectSet newEffects) {
        EffectSet resolved = newEffects != null ? newEffects : EffectSet.EMPTY;
        if (Objects.equals(effects, resolved)) {
            return this;
        }
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                resolved,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withFrozen(boolean newFrozen) {
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                newFrozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withUnique(boolean newUnique) {
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                newUnique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withBounds(IntBounds newBounds) {
        if (Objects.equals(bounds, newBounds)) {
            return this;
        }
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                newBounds,
                valueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withValueIdentity(boolean newValueIdentity) {
        if (valueIdentity == newValueIdentity) {
            return this;
        }
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                newValueIdentity,
                nonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withNonNull(boolean newNonNull) {
        if (nonNull == newNonNull) {
            return this;
        }
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                newNonNull,
                enumType,
                flagSet);
    }

    public ExprMeta withEnumType(boolean newEnumType) {
        if (enumType == newEnumType) {
            return this;
        }
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                newEnumType,
                flagSet);
    }

    public ExprMeta withFlagSet(HirFlagSetMeta newFlagSet) {
        if (Objects.equals(flagSet, newFlagSet)) {
            return this;
        }
        return new ExprMeta(
                span,
                inlineSite,
                kind,
                wideningRank,
                checkedType,
                effects,
                deeplyImmutable,
                stringType,
                frozen,
                unique,
                bounds,
                valueIdentity,
                nonNull,
                enumType,
                newFlagSet);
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
