package org.babblelang.ir.hir;

import java.util.Objects;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.SourceSpan;
import org.babblelang.effects.Effect;

/**
 * Per-expression static metadata carried on every {@link HirExpr} node ({@code BIP014-I1}, {@code
 * BIP062-D7}).
 *
 * <p>Carries a full file-aware {@link SourceSpan} and optional {@link InlineSite} provenance chain
 * alongside type, effect, capability, and value-range metadata while preserving {@link #line()} for
 * concise downstream checks.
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
        boolean valueIdentity) {

    public ExprMeta {
        span = span != null ? span : SourceSpan.UNKNOWN;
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
            IntBounds bounds,
            boolean valueIdentity) {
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
                valueIdentity);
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
                SourceSpan.lineOnly(null, line),
                null,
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
        return of(SourceSpan.lineOnly(null, line), kind);
    }

    public static ExprMeta of(SourceSpan span, PrimitiveKind kind) {
        boolean imm = kind != null && kind.isPrimitive();
        return new ExprMeta(
                span, null, kind, -1, null, EffectSet.EMPTY, imm, false, false, false, null, imm);
    }

    public static ExprMeta of(
            int line, PrimitiveKind kind, boolean deeplyImmutable, boolean stringType) {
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
                (kind != null && kind.isPrimitive()) || stringType);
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
                valueIdentity);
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
                valueIdentity);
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
                valueIdentity);
    }

    public ExprMeta withSpanAndInlineSite(SourceSpan newSpan, InlineSite newInlineSite) {
        return new ExprMeta(
                newSpan != null ? newSpan : SourceSpan.UNKNOWN,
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
                valueIdentity);
    }

    public ExprMeta withKind(PrimitiveKind newKind) {
        IntBounds kept =
                (bounds != null && IntBounds.isDiscreteIntegral(newKind) && newKind == kind)
                        ? bounds
                        : null;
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
                valueIdentity || (newKind != null && newKind.isPrimitive()));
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
                valueIdentity);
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
                valueIdentity);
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
                valueIdentity);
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
                valueIdentity);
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
                valueIdentity);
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
