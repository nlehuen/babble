package org.babblelang.analysis;

import java.util.function.BiConsumer;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;
import org.babblelang.parser.StringLiterals;

/**
 * Parses and validates Layer 2 {@code scalarBounds} AST clauses ({@code int(> 0, != 5)}, {@code
 * char('a'..'z')}, {@code int(!= 0..100)}) into canonical {@link IntBounds} and {@link Type}
 * instances ({@code BIP047-D9}, {@code BIP047-D10}).
 */
final class ScalarBoundParser {

    private ScalarBoundParser() {}

    /**
     * Resolves {@code base} combined with {@code boundsCtx} into a normalized {@link Type} ({@link
     * Type.BoundedScalar}, {@code base} if the constraints cover the full domain, or {@link
     * Type#ERROR} on diagnostic failure).
     */
    static Type parseType(
            Type base,
            BabbleParser.ScalarBoundsContext boundsCtx,
            ParserRuleContext wholeTypeCtx,
            BiConsumer<String, ParserRuleContext> errorSink) {
        if (boundsCtx == null) {
            return base;
        }
        PrimitiveKind kind =
                base instanceof Type.Simple ? PrimitiveKind.of(base) : PrimitiveKind.NONE;
        if (!IntBounds.isDiscreteIntegral(kind)) {
            errorSink.accept(
                    "Scalar bounds require a discrete scalar type (byte, short, char, int, long), got "
                            + base,
                    wholeTypeCtx);
            return Type.ERROR;
        }
        IntBounds parsed = parseBounds(kind, boundsCtx, wholeTypeCtx, errorSink);
        if (parsed == null) {
            return Type.ERROR;
        }
        return Type.bounded((Type.Simple) base, parsed);
    }

    /**
     * Parses {@code boundsCtx} for {@code kind} into a non-empty {@link IntBounds} clamped to
     * {@code [minValue(kind), maxValue(kind)]}, or returns {@code null} after reporting an {@code
     * E0239} diagnostic to {@code errorSink}.
     */
    static IntBounds parseBounds(
            PrimitiveKind kind,
            BabbleParser.ScalarBoundsContext boundsCtx,
            ParserRuleContext wholeTypeCtx,
            BiConsumer<String, ParserRuleContext> errorSink) {
        if (!IntBounds.isDiscreteIntegral(kind)) {
            errorSink.accept(
                    "Scalar bounds require a discrete scalar type (byte, short, char, int, long)",
                    wholeTypeCtx);
            return null;
        }
        IntBounds current = IntBounds.full(kind);
        for (BabbleParser.ScalarConstraintContext c : boundsCtx.scalarConstraint()) {
            IntBounds clause = evalConstraint(kind, c, errorSink);
            if (clause == null) {
                return null;
            }
            current = IntBounds.meet(current, clause);
        }
        if (current == null) {
            errorSink.accept(
                    "Empty scalar bound: " + TypeAnnotations.sourceText(wholeTypeCtx),
                    wholeTypeCtx);
            return null;
        }
        return current;
    }

    private static IntBounds evalConstraint(
            PrimitiveKind kind,
            BabbleParser.ScalarConstraintContext c,
            BiConsumer<String, ParserRuleContext> errorSink) {
        long kMin = IntBounds.minValue(kind);
        long kMax = IntBounds.maxValue(kind);
        if (c.NEQ() != null) {
            Long lo = evalLiteral(kind, c.lo, errorSink);
            if (lo == null) {
                return null;
            }
            if (c.rangeOp == null) {
                IntBounds res = IntBounds.full(kind).excluding(lo);
                if (res == null) {
                    errorSink.accept("Empty scalar bound: " + TypeAnnotations.sourceText(c), c);
                }
                return res;
            }
            Long hi = evalLiteral(kind, c.hi, errorSink);
            if (hi == null) {
                return null;
            }
            boolean inclusive = c.rangeOp.getType() == BabbleLexer.RANGE;
            if (inclusive ? lo > hi : lo >= hi) {
                errorSink.accept(
                        "Invalid scalar bound: empty excluded range "
                                + TypeAnnotations.sourceText(c),
                        c);
                return null;
            }
            long effHi = inclusive ? hi : hi - 1L;
            IntBounds res = IntBounds.full(kind).excludingRange(lo, effHi);
            if (res == null) {
                errorSink.accept("Empty scalar bound: " + TypeAnnotations.sourceText(c), c);
            }
            return res;
        }
        if (c.op != null) {
            Long bound = evalLiteral(kind, c.bound, errorSink);
            if (bound == null) {
                return null;
            }
            IntBounds res =
                    switch (c.op.getType()) {
                        case BabbleLexer.LT ->
                                bound <= kMin ? null : IntBounds.of(kMin, bound - 1L);
                        case BabbleLexer.LTE -> IntBounds.of(kMin, bound);
                        case BabbleLexer.GT ->
                                bound >= kMax ? null : IntBounds.of(bound + 1L, kMax);
                        case BabbleLexer.GTE -> IntBounds.of(bound, kMax);
                        case BabbleLexer.EQ -> IntBounds.exact(bound);
                        default -> null;
                    };
            if (res == null) {
                errorSink.accept("Empty scalar bound: " + TypeAnnotations.sourceText(c), c);
            }
            return res;
        }
        // Positive range constraint: lo..hi or lo..<hi
        Long lo = evalLiteral(kind, c.lo, errorSink);
        Long hi = evalLiteral(kind, c.hi, errorSink);
        if (lo == null || hi == null) {
            return null;
        }
        boolean inclusive = c.rangeOp.getType() == BabbleLexer.RANGE;
        if (inclusive ? lo > hi : lo >= hi) {
            errorSink.accept("Empty scalar bound: " + TypeAnnotations.sourceText(c), c);
            return null;
        }
        return IntBounds.of(lo, inclusive ? hi : hi - 1L);
    }

    private static Long evalLiteral(
            PrimitiveKind kind,
            BabbleParser.ConstScalarLitContext lit,
            BiConsumer<String, ParserRuleContext> errorSink) {
        String raw = TypeAnnotations.sourceText(lit);
        if (lit.CHAR_LIT() != null) {
            if (kind != PrimitiveKind.CHAR) {
                errorSink.accept(
                        "Invalid scalar bound: character literal "
                                + raw
                                + " is not valid for "
                                + IntBounds.surfaceKindName(kind),
                        lit);
                return null;
            }
            char ch = StringLiterals.decodeChar(lit.CHAR_LIT().getText());
            return (long) ch;
        }
        if (kind == PrimitiveKind.CHAR) {
            errorSink.accept(
                    "Invalid scalar bound: char bound requires a character literal, got " + raw,
                    lit);
            return null;
        }
        boolean neg = lit.MINUS() != null;
        if (lit.LONG_LIT() != null) {
            if (kind != PrimitiveKind.LONG) {
                errorSink.accept(
                        "Invalid scalar bound: long literal "
                                + raw
                                + " is not valid for "
                                + IntBounds.surfaceKindName(kind),
                        lit);
                return null;
            }
            try {
                return org.babblelang.parser.NumericLiterals.parseLong(
                        lit.LONG_LIT().getText(), neg);
            } catch (NumberFormatException e) {
                errorSink.accept("Invalid scalar bound: literal " + raw + " overflows long", lit);
                return null;
            }
        }
        String digits = lit.INT().getText();
        long kMin = IntBounds.minValue(kind);
        long kMax = IntBounds.maxValue(kind);
        long value;
        if (org.babblelang.parser.NumericLiterals.isNonDecimal(digits)) {
            try {
                if (!neg) {
                    long unsignedMag =
                            org.babblelang.parser.NumericLiterals.parseUnsignedIntMagnitude(digits);
                    if (isExclusiveUpperPlusOne(kind, unsignedMag, lit)) {
                        return unsignedMag;
                    }
                }
                value =
                        switch (kind) {
                            case BYTE ->
                                    org.babblelang.parser.NumericLiterals.parseByte(digits, neg);
                            case SHORT ->
                                    org.babblelang.parser.NumericLiterals.parseShort(digits, neg);
                            case INT, LONG ->
                                    org.babblelang.parser.NumericLiterals.parseInt(digits, neg);
                            default -> throw new NumberFormatException();
                        };
            } catch (NumberFormatException e) {
                errorSink.accept(
                        "Invalid scalar bound: literal "
                                + raw
                                + " is out of range for "
                                + IntBounds.surfaceKindName(kind)
                                + " ("
                                + kMin
                                + ".."
                                + kMax
                                + ")",
                        lit);
                return null;
            }
        } else {
            try {
                value = org.babblelang.parser.NumericLiterals.parseLong(digits, neg);
            } catch (NumberFormatException e) {
                errorSink.accept(
                        "Invalid scalar bound: literal "
                                + raw
                                + " overflows "
                                + IntBounds.surfaceKindName(kind),
                        lit);
                return null;
            }
        }
        // The exclusive upper bound of `..<` may be one past the base maximum: byte(0..<128),
        // short(0..<32768), int(0..<2147483648).
        if (value < kMin || value > kMax) {
            if (isExclusiveUpperPlusOne(kind, value, lit)) {
                return value;
            }
            errorSink.accept(
                    "Invalid scalar bound: literal "
                            + raw
                            + " is out of range for "
                            + IntBounds.surfaceKindName(kind)
                            + " ("
                            + kMin
                            + ".."
                            + kMax
                            + ")",
                    lit);
            return null;
        }
        return value;
    }

    private static boolean isExclusiveUpperPlusOne(
            PrimitiveKind kind, long value, BabbleParser.ConstScalarLitContext lit) {
        if (kind == PrimitiveKind.LONG) {
            return false;
        }
        if (lit.getParent() instanceof BabbleParser.ScalarConstraintContext sc
                && sc.hi == lit
                && sc.rangeOp != null
                && sc.rangeOp.getType() == BabbleLexer.RANGE_EXCL) {
            return value == IntBounds.maxValue(kind) + 1L;
        }
        return false;
    }
}
