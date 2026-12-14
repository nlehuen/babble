package org.babblelang.analysis;

import java.math.BigDecimal;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Type;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Range;

/**
 * Static bug and hygiene checks on numeric literals, shifts, comparisons, constant integer
 * overflow, bitwise masks, {@code ^} XOR power traps, {@code int}-to-{@code long} widening, and
 * unparenthesized mixed operator precedence ({@code BIP066-I2}):
 *
 * <ul>
 *   <li>{@code E0237} ({@code BadShiftAmount}): constant shift distance outside {@code 0..31}
 *       ({@code int}) or {@code 0..63} ({@code long}).
 *   <li>{@code E0238} ({@code ComparisonOutOfRange} & {@code ConstantOverflow}): comparing a narrow
 *       integral type ({@code byte}, {@code short}, {@code int}) against a constant outside its
 *       representable domain, or compile-time constant integer arithmetic overflow.
 *   <li>{@code W0004} ({@code SizeGreaterThanOrEqualsZero}): tautological {@code c.size() >= 0},
 *       {@code c.size() < 0}, {@code s.length() >= 0}, or {@code s.length() < 0}.
 *   <li>{@code W0008} ({@code AttemptedNegativeZero}): integer {@code -0} / {@code -0L}.
 *   <li>{@code W0009} ({@code FloatingPointLiteralPrecision}): floating-point literal with excess
 *       significant digits that vanish when rounded to IEEE-754 {@code float} or {@code double}.
 *   <li>{@code W0010} ({@code IntLongMath}): non-constant 32-bit {@code int} {@code +}, {@code -},
 *       {@code *}, or {@code <<} expression implicitly widened to {@code long}.
 *   <li>{@code W0011} ({@code ErroneousBitwiseExpression} & {@code XorPower}): {@code x & 0},
 *       impossible bitmask equality {@code (x & m1) == m2}, or decimal {@code 2 ^ k} / {@code 10 ^
 *       k}.
 *   <li>{@code W0012} ({@code OperatorPrecedence}): unparenthesized mixing of distinct operators in
 *       {@code {&, ^, |, and, or}} or mixing {@code {<<, >>, >>>}} with {@code {+, -, *, /, //,
 *       mod}}.
 * </ul>
 */
final class NumericAndBitwiseBugChecker {
    private NumericAndBitwiseBugChecker() {}

    record ConstInt(long value, boolean isLong) {}

    private static final class OverflowDetectedException extends Exception {
        private static final long serialVersionUID = 1L;
        final boolean isLong;

        OverflowDetectedException(boolean isLong) {
            super(null, null, true, false);
            this.isLong = isLong;
        }
    }

    // ---------------------------------------------------------------- W0008 & W0009: Literals

    static boolean isAllZeroDigits(String digits) {
        return digits != null
                && !digits.isEmpty()
                && org.babblelang.parser.NumericLiterals.isZeroInteger(digits);
    }

    static void checkNegativeZeroInt(TypeChecker checker, ParserRuleContext ctx, boolean isLong) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(ctx)) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(src, ctx);
        String raw = isLong ? "-0L" : "-0";
        String zero = isLong ? "0L" : "0";
        String msg =
                "Negative integer zero '"
                        + raw
                        + "' is identical to '"
                        + zero
                        + "' (only floating-point '-0.0' has a negative zero)";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0008, msg, span)
                        .primaryLabel("integer '" + raw + "' equals '" + zero + "'")
                        .build());
    }

    static void checkFloatPrecision(
            TypeChecker checker,
            ParserRuleContext ctx,
            String fullDigits,
            float val,
            boolean explicitSuffix) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(ctx)
                || Float.isNaN(val)
                || Float.isInfinite(val)) {
            return;
        }
        String clean = org.babblelang.parser.NumericLiterals.stripUnderscores(fullDigits);
        String unsignedClean = clean.startsWith("-") ? clean.substring(1) : clean;
        if (org.babblelang.parser.NumericLiterals.isHexFloat(unsignedClean)) {
            double asDouble;
            try {
                asDouble = Double.parseDouble(clean);
            } catch (NumberFormatException e) {
                return;
            }
            if (!Double.isInfinite(asDouble) && asDouble != (double) val) {
                String src = checker.pass.analysis.sourceName();
                SourceSpan span = AstSpans.of(src, ctx);
                String replacement = Float.toHexString(val) + (explicitSuffix ? "f" : "");
                String msg =
                        "Floating-point literal loses precision as float: rounds to '"
                                + replacement
                                + "'";
                checker.diagSink.addWarning(
                        Diagnostic.warning(DiagnosticCode.W0009, msg, span)
                                .primaryLabel(
                                        "cannot be represented with this precision in 32-bit float")
                                .help("write '" + replacement + "' (or use a double literal)")
                                .build());
            }
            return;
        }
        BigDecimal written;
        try {
            written = new BigDecimal(clean);
        } catch (NumberFormatException e) {
            return;
        }
        String shortest = Float.toString(val);
        if (written.compareTo(new BigDecimal(shortest)) == 0
                || written.compareTo(new BigDecimal((double) val)) == 0) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(src, ctx);
        String replacement = shortest + (explicitSuffix ? "f" : "");
        String msg =
                "Floating-point literal loses precision as float: rounds to '" + replacement + "'";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0009, msg, span)
                        .primaryLabel("cannot be represented with this precision in 32-bit float")
                        .help("write '" + replacement + "' (or use a double literal)")
                        .build());
    }

    static void checkDoublePrecision(
            TypeChecker checker,
            ParserRuleContext ctx,
            String fullDigits,
            double val,
            boolean explicitSuffix) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(ctx)
                || Double.isNaN(val)
                || Double.isInfinite(val)) {
            return;
        }
        String clean = org.babblelang.parser.NumericLiterals.stripUnderscores(fullDigits);
        BigDecimal written;
        try {
            written = new BigDecimal(clean);
        } catch (NumberFormatException e) {
            return;
        }
        String shortest = Double.toString(val);
        if (written.compareTo(new BigDecimal(shortest)) == 0
                || written.compareTo(new BigDecimal(val)) == 0) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(src, ctx);
        String replacement = shortest + (explicitSuffix ? "d" : "");
        String msg =
                "Floating-point literal loses precision as double: rounds to '" + replacement + "'";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0009, msg, span)
                        .primaryLabel("cannot be represented with this precision in 64-bit double")
                        .help("write '" + replacement + "'")
                        .build());
    }

    // ---------------------------------------------------------------- E0237: BadShiftAmount

    static void checkShift(
            TypeChecker checker,
            ParserRuleContext ctx,
            String operator,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        if (!checker.inFile(ctx) || checker.seedingRecursion()) {
            return;
        }
        Type promoted = OperatorTypes.integralUnaryResult(left);
        int width = Type.unrefined(promoted) == Type.INT ? 32 : 64;
        ConstInt dist = evalConstIntegral(checker, rightAt, right);
        if (dist == null) {
            return;
        }
        long d = dist.value();
        if (d < 0 || d >= width) {
            int mask = width - 1;
            long effective = d & mask;
            String typeLabel = width == 32 ? "32-bit int" : "64-bit long";
            String msg =
                    "Shift distance "
                            + d
                            + " is out of range 0.."
                            + mask
                            + " for "
                            + typeLabel
                            + " '"
                            + operator
                            + "' (masked at runtime to "
                            + effective
                            + ")";
            String src = checker.pass.analysis.sourceName();
            Diagnostic.Builder b =
                    Diagnostic.error(DiagnosticCode.E0237, msg, AstSpans.of(src, ctx))
                            .primaryLabel("valid shift distance is 0.." + mask);
            if (width == 32 && d >= 32 && d < 64) {
                b.help("widen the left operand to long (e.g. '1L " + operator + " " + d + "')");
            }
            checker.diagSink.addDiagnostic(b.build());
        }
    }

    // ---------------------------------------------------------------- E0238: ConstantOverflow

    static void checkConstantOverflow(
            TypeChecker checker, int op, ParserRuleContext ctx, Type resultType) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(ctx)
                || (Type.unrefined(resultType) != Type.INT
                        && Type.unrefined(resultType) != Type.LONG)
                || !(ctx instanceof BabbleParser.BinaryOpContext
                        || ctx instanceof BabbleParser.BitOrOpContext)) {
            return;
        }
        if (hasEnclosingIntegralBinaryOp(ctx)) {
            return;
        }
        if (op != BabbleLexer.PLUS
                && op != BabbleLexer.MINUS
                && op != BabbleLexer.MUL
                && !containsAddSubMul(ctx)) {
            return;
        }
        try {
            evalConstChecked(checker, ctx, resultType);
        } catch (OverflowDetectedException e) {
            String src = checker.pass.analysis.sourceName();
            SourceSpan span = AstSpans.of(src, ctx);
            String domain = e.isLong ? "64-bit long" : "32-bit int";
            String msg =
                    "Constant integer overflow: expression '"
                            + ctx.getText()
                            + "' overflows "
                            + domain;
            Diagnostic.Builder b =
                    Diagnostic.error(DiagnosticCode.E0238, msg, span)
                            .primaryLabel("overflows " + domain + " at compile time");
            if (!e.isLong) {
                b.help("use a long literal suffix ('L') if 64-bit arithmetic was intended");
            }
            checker.diagSink.addDiagnostic(b.build());
        }
    }

    private static boolean hasEnclosingIntegralBinaryOp(ParserRuleContext ctx) {
        ParserRuleContext p = ctx.getParent();
        while (p instanceof BabbleParser.ValueExpressionContext
                || (p instanceof BabbleParser.BlockExpressionContext b
                        && b.block().expression().size() == 1)
                || (p instanceof BabbleParser.BlockContext blk
                        && blk.expression().size() == 1
                        && blk.getParent() instanceof BabbleParser.BlockExpressionContext)) {
            p = p.getParent();
        }
        if (p instanceof BabbleParser.BitOrOpContext) {
            return true;
        }
        if (p instanceof BabbleParser.BinaryOpContext bin) {
            return switch (bin.op.getType()) {
                case BabbleLexer.PLUS,
                        BabbleLexer.MINUS,
                        BabbleLexer.MUL,
                        BabbleLexer.FLOOR_DIV,
                        BabbleLexer.MOD,
                        BabbleLexer.AMP,
                        BabbleLexer.CARET,
                        BabbleLexer.SHL,
                        BabbleLexer.SHR,
                        BabbleLexer.USHR ->
                        true;
                default -> false;
            };
        }
        return false;
    }

    private static boolean containsAddSubMul(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParensAndValue(expr);
        if (cur instanceof BabbleParser.BinaryOpContext bin) {
            int t = bin.op.getType();
            if (t == BabbleLexer.PLUS || t == BabbleLexer.MINUS || t == BabbleLexer.MUL) {
                return true;
            }
            return containsAddSubMul(bin.left) || containsAddSubMul(bin.right);
        }
        if (cur instanceof BabbleParser.BitOrOpContext bor) {
            return containsAddSubMul(bor.left) || containsAddSubMul(bor.right);
        }
        return false;
    }

    // ---------------------------------------------------------------- E0238, W0004, W0011 on
    // comparisons

    static void checkEqualityRangeAndBitmask(
            TypeChecker checker,
            String operator,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(ctx)) {
            return;
        }
        int op = "==".equals(operator) ? BabbleLexer.EQ : BabbleLexer.NEQ;
        if (checkOutOfRangeComparison(checker, op, operator, ctx, leftAt, left, rightAt, right)) {
            return;
        }
        if (OperatorTypes.isIntegral(left) && OperatorTypes.isIntegral(right)) {
            if (!checkImpossibleBitmaskSide(
                    checker, "==".equals(operator), operator, ctx, leftAt, left, rightAt, right)) {
                checkImpossibleBitmaskSide(
                        checker,
                        "==".equals(operator),
                        operator,
                        ctx,
                        rightAt,
                        right,
                        leftAt,
                        left);
            }
        }
    }

    static void checkRelational(
            TypeChecker checker,
            int op,
            String operator,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(ctx)
                || TypeChecker.isUnresolved(left)
                || TypeChecker.isUnresolved(right)) {
            return;
        }
        if (checkOutOfRangeComparison(checker, op, operator, ctx, leftAt, left, rightAt, right)) {
            return;
        }
        checkSizeComparisonWithZero(checker, op, ctx, leftAt, left, rightAt, right);
    }

    private static boolean checkOutOfRangeComparison(
            TypeChecker checker,
            int op,
            String operator,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        return checkOutOfRangeSide(checker, op, operator, false, ctx, leftAt, left, rightAt, right)
                || checkOutOfRangeSide(
                        checker, op, operator, true, ctx, rightAt, right, leftAt, left);
    }

    private static boolean checkOutOfRangeSide(
            TypeChecker checker,
            int op,
            String operator,
            boolean swapped,
            ParserRuleContext ctx,
            ParserRuleContext narrowAt,
            Type narrowType,
            ParserRuleContext constAt,
            Type constType) {
        long min;
        long max;
        if (Type.unrefined(narrowType) == Type.BYTE
                && (Type.unrefined(constType) == Type.SHORT
                        || Type.unrefined(constType) == Type.INT
                        || Type.unrefined(constType) == Type.LONG)) {
            min = Byte.MIN_VALUE;
            max = Byte.MAX_VALUE;
        } else if (Type.unrefined(narrowType) == Type.SHORT
                && (Type.unrefined(constType) == Type.INT
                        || Type.unrefined(constType) == Type.LONG)) {
            min = Short.MIN_VALUE;
            max = Short.MAX_VALUE;
        } else if (Type.unrefined(narrowType) == Type.INT
                && Type.unrefined(constType) == Type.LONG) {
            min = Integer.MIN_VALUE;
            max = Integer.MAX_VALUE;
        } else {
            return false;
        }
        if (evalConstIntegral(checker, narrowAt, narrowType) != null) {
            return false;
        }
        ConstInt c = evalConstIntegral(checker, constAt, constType);
        if (c == null || (c.value() >= min && c.value() <= max)) {
            return false;
        }
        int effectiveOp = swapped ? flipComparison(op) : op;
        boolean outcome =
                switch (effectiveOp) {
                    case BabbleLexer.EQ -> false;
                    case BabbleLexer.NEQ -> true;
                    case BabbleLexer.LT, BabbleLexer.LTE -> c.value() > max;
                    case BabbleLexer.GT, BabbleLexer.GTE -> c.value() < min;
                    default -> false;
                };
        String narrowDisp = TypeDisplay.display(narrowType);
        String msg =
                "Out-of-range comparison: "
                        + narrowDisp
                        + " (range "
                        + min
                        + ".."
                        + max
                        + ") compared with "
                        + c.value()
                        + " using '"
                        + operator
                        + "' is always "
                        + outcome;
        String src = checker.pass.analysis.sourceName();
        checker.diagSink.addDiagnostic(
                Diagnostic.error(DiagnosticCode.E0238, msg, AstSpans.of(src, ctx))
                        .primaryLabel(
                                "'"
                                        + narrowDisp
                                        + "' is always in "
                                        + min
                                        + ".."
                                        + max
                                        + " (always "
                                        + outcome
                                        + ")")
                        .build());
        return true;
    }

    private static int flipComparison(int op) {
        return switch (op) {
            case BabbleLexer.LT -> BabbleLexer.GT;
            case BabbleLexer.LTE -> BabbleLexer.GTE;
            case BabbleLexer.GT -> BabbleLexer.LT;
            case BabbleLexer.GTE -> BabbleLexer.LTE;
            default -> op;
        };
    }

    private static boolean checkImpossibleBitmaskSide(
            TypeChecker checker,
            boolean isEq,
            String operator,
            ParserRuleContext ctx,
            ParserRuleContext maskSide,
            Type maskType,
            ParserRuleContext otherSide,
            Type otherType) {
        ParserRuleContext unwrapped = unwrapParensAndValue(maskSide);
        if (!(unwrapped instanceof BabbleParser.BinaryOpContext bin)
                || bin.op.getType() != BabbleLexer.AMP) {
            return false;
        }
        ConstInt m2 = evalConstIntegral(checker, otherSide, otherType);
        if (m2 == null) {
            return false;
        }
        ConstInt leftConst = evalConstIntegral(checker, bin.left, checker.walk.types.get(bin.left));
        ConstInt rightConst =
                evalConstIntegral(checker, bin.right, checker.walk.types.get(bin.right));
        if ((leftConst == null) == (rightConst == null)) {
            return false;
        }
        ConstInt m1 = leftConst != null ? leftConst : rightConst;
        boolean useLong =
                Type.unrefined(maskType) == Type.LONG || Type.unrefined(otherType) == Type.LONG;
        boolean impossible =
                useLong
                        ? (m1.value() & m2.value()) != m2.value()
                        : (((int) m1.value()) & ((int) m2.value())) != ((int) m2.value());
        if (!impossible) {
            return false;
        }
        String src = checker.pass.analysis.sourceName();
        String msg =
                "Impossible bitmask comparison: (x & "
                        + m1.value()
                        + ") can never equal "
                        + m2.value()
                        + " (always "
                        + !isEq
                        + " for '"
                        + operator
                        + "')";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0011, msg, AstSpans.of(src, ctx))
                        .primaryLabel("bitmask excludes bits required by " + m2.value())
                        .build());
        return true;
    }

    private static void checkSizeComparisonWithZero(
            TypeChecker checker,
            int op,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        ParserRuleContext sizeExpr = null;
        Boolean alwaysTrue = null;
        if (isContainerSizeCall(checker, leftAt, left) && isSimpleZeroLiteral(rightAt)) {
            if (op == BabbleLexer.GTE) {
                sizeExpr = leftAt;
                alwaysTrue = Boolean.TRUE;
            } else if (op == BabbleLexer.LT) {
                sizeExpr = leftAt;
                alwaysTrue = Boolean.FALSE;
            }
        } else if (isSimpleZeroLiteral(leftAt) && isContainerSizeCall(checker, rightAt, right)) {
            if (op == BabbleLexer.LTE) {
                sizeExpr = rightAt;
                alwaysTrue = Boolean.TRUE;
            } else if (op == BabbleLexer.GT) {
                sizeExpr = rightAt;
                alwaysTrue = Boolean.FALSE;
            }
        }
        if (sizeExpr == null) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(src, ctx);
        String msg =
                alwaysTrue
                        ? "Redundant size comparison: " + sizeExpr.getText() + " is always >= 0"
                        : "Impossible size comparison: " + sizeExpr.getText() + " is never < 0";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0004, msg, span)
                        .primaryLabel(alwaysTrue ? "always true" : "always false")
                        .build());
    }

    private static boolean isContainerSizeCall(
            TypeChecker checker, ParserRuleContext expr, Type exprType) {
        if (Type.unrefined(exprType) != Type.INT || expr == null) {
            return false;
        }
        ParserRuleContext cur = unwrapParensAndValue(expr);
        if (!(cur instanceof BabbleParser.CallContext call)
                || !call.callParameters().callParameter().isEmpty()
                || !(call.nonOrExpr() instanceof BabbleParser.SelectorContext sel)
                || sel.nonOrExpr() == null
                || sel.safe != null) {
            return false;
        }
        String method = ScopeAnalysis.selectorName(sel);
        if (!"size".equals(method) && !"length".equals(method)) {
            return false;
        }
        Type recv = checker.walk.types.get(sel.nonOrExpr());
        if (recv == Type.STRING || recv instanceof Type.Array || recv instanceof Type.Tuple) {
            return true;
        }
        if (recv instanceof Type.JavaInstance ji) {
            Class<?> raw = ji.type();
            return java.util.Collection.class.isAssignableFrom(raw)
                    || java.util.Map.class.isAssignableFrom(raw)
                    || CharSequence.class.isAssignableFrom(raw)
                    || raw == Range.class;
        }
        return false;
    }

    // ---------------------------------------------------------------- W0011: Bitwise & 0 and
    // XorPower

    static void checkBitwiseAndXor(
            TypeChecker checker,
            int op,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(ctx)
                || OperatorTypes.isBool(left)
                || OperatorTypes.isBool(right)) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        if (op == BabbleLexer.AMP
                && (isSimpleZeroLiteral(leftAt) || isSimpleZeroLiteral(rightAt))) {
            String msg = "Bitwise AND with 0 ('" + ctx.getText() + "') always evaluates to 0";
            checker.diagSink.addWarning(
                    Diagnostic.warning(DiagnosticCode.W0011, msg, AstSpans.of(src, ctx))
                            .primaryLabel("always evaluates to 0")
                            .build());
            return;
        }
        if (op == BabbleLexer.CARET) {
            ParserRuleContext baseLeaf = rightmostArithmeticLeaf(leftAt);
            ParserRuleContext expLeaf = leftmostArithmeticLeaf(rightAt);
            ConstInt base = parseDirectDecimalLiteral(baseLeaf);
            ConstInt exp = parseDirectDecimalLiteral(expLeaf);
            if (base != null
                    && exp != null
                    && (base.value() == 2L || base.value() == 10L)
                    && exp.value() >= 0L
                    && exp.value() <= Integer.MAX_VALUE) {
                boolean useLong =
                        Type.unrefined(left) == Type.LONG
                                || Type.unrefined(right) == Type.LONG
                                || base.isLong();
                long b = base.value();
                long k = exp.value();
                long xorVal = b ^ k;
                String suggestion = xorPowerSuggestion(b, k, useLong);
                String msg =
                        "Operator '^' is bitwise XOR, not exponentiation: '"
                                + b
                                + " ^ "
                                + k
                                + "' evaluates to "
                                + xorVal
                                + " (use '"
                                + suggestion
                                + "' for powers of "
                                + b
                                + ")";
                checker.diagSink.addWarning(
                        Diagnostic.warning(DiagnosticCode.W0011, msg, AstSpans.of(src, ctx))
                                .primaryLabel("bitwise XOR evaluates to " + xorVal)
                                .help("use '" + suggestion + "' for exponentiation")
                                .build());
            }
        }
    }

    private static String xorPowerSuggestion(long base, long exp, boolean useLong) {
        if (base == 2L) {
            int maxShift = useLong ? 62 : 30;
            if (exp <= maxShift) {
                return (useLong ? "1L << " : "1 << ") + exp;
            }
            if (exp <= 62) {
                return "1L << " + exp;
            }
            return "java.lang.Math.pow(2.0, " + exp + ")";
        }
        int maxZeros = useLong ? 18 : 9;
        if (exp <= maxZeros) {
            return "1" + "0".repeat((int) exp) + (useLong ? "L" : "");
        }
        if (exp <= 18) {
            return "1" + "0".repeat((int) exp) + "L";
        }
        return "1e" + exp;
    }

    private static ParserRuleContext rightmostArithmeticLeaf(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapValueOnly(expr);
        while (cur instanceof BabbleParser.BinaryOpContext bin
                && isArithmeticToken(bin.op.getType())) {
            cur = unwrapValueOnly(bin.right);
        }
        return cur;
    }

    private static ParserRuleContext leftmostArithmeticLeaf(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapValueOnly(expr);
        while (cur instanceof BabbleParser.BinaryOpContext bin
                && isArithmeticToken(bin.op.getType())) {
            cur = unwrapValueOnly(bin.left);
        }
        return cur;
    }

    private static ConstInt parseDirectDecimalLiteral(ParserRuleContext node) {
        if (node instanceof BabbleParser.IntegerContext lit) {
            try {
                return new ConstInt(
                        org.babblelang.parser.NumericLiterals.parseInt(lit.getText(), false),
                        false);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (node instanceof BabbleParser.LongLiteralContext lit) {
            try {
                return new ConstInt(
                        org.babblelang.parser.NumericLiterals.parseLong(lit.getText(), false),
                        true);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- W0010: IntLongMath

    static void checkIntToLongWidening(
            TypeChecker checker, ParserRuleContext site, Type actual, Type target) {
        if (site == null
                || Type.unrefined(actual) != Type.INT
                || target == null
                || Type.unrefined(Type.withoutNull(target)) != Type.LONG) {
            return;
        }
        ParserRuleContext expr = extractCoercedValueExpr(site);
        if (expr == null
                || !checker.inFile(expr)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(expr)) {
            return;
        }
        BabbleParser.BinaryOpContext risky = findOverflowingIntBinary(checker, expr);
        if (risky == null) {
            return;
        }
        if (evalConstIntegral(checker, expr, Type.INT) != null) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        String msg =
                "Expression of type int ('"
                        + risky.getText()
                        + "') is evaluated in 32-bit arithmetic before widening to long and may"
                        + " overflow";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0010, msg, AstSpans.of(src, expr))
                        .primaryLabel("32-bit int '" + risky.op.getText() + "' widened to long")
                        .help(
                                "widen an operand first (e.g. 'long(x)' or an 'L' literal suffix),"
                                        + " or write 'long("
                                        + expr.getText()
                                        + ")' if 32-bit wrap-around is intended")
                        .build());
    }

    private static ParserRuleContext extractCoercedValueExpr(ParserRuleContext site) {
        ParserRuleContext cur = ScopeAnalysis.unwrap(site);
        if (cur instanceof BabbleParser.DefExpressionContext def) {
            return def.value;
        }
        if (cur instanceof BabbleParser.AssignExpressionContext assign
                && "=".equals(assign.op.getText())) {
            return assign.value;
        }
        if (cur instanceof BabbleParser.ReturnExpressionContext ret) {
            return ret.expression();
        }
        if (cur instanceof BabbleParser.BlockContext blk && !blk.expression().isEmpty()) {
            return blk.expression().get(blk.expression().size() - 1);
        }
        return site;
    }

    private static BabbleParser.BinaryOpContext findOverflowingIntBinary(
            TypeChecker checker, ParserRuleContext expr) {
        BabbleParser.BinaryOpContext found = null;
        ParserRuleContext cur = unwrapParensAndValue(expr);
        while (cur instanceof BabbleParser.BinaryOpContext bin) {
            Type t = checker.walk.types.get(bin);
            if (t != null && Type.unrefined(t) != Type.INT) {
                break;
            }
            int op = bin.op.getType();
            if (op == BabbleLexer.PLUS
                    || op == BabbleLexer.MINUS
                    || op == BabbleLexer.MUL
                    || op == BabbleLexer.SHL) {
                found = bin;
            }
            cur = unwrapParensAndValue(bin.left);
        }
        return found;
    }

    // ---------------------------------------------------------------- W0012: OperatorPrecedence

    static void checkOperatorPrecedence(
            TypeChecker checker,
            int parentOp,
            ParserRuleContext parentCtx,
            ParserRuleContext leftChild,
            ParserRuleContext rightChild,
            Type leftType) {
        if (!checker.inFile(parentCtx) || checker.seedingRecursion()) {
            return;
        }
        if (parentOp == BabbleLexer.PLUS && leftType == Type.STRING) {
            return;
        }
        checkPrecedenceChild(checker, parentOp, leftChild);
        checkPrecedenceChild(checker, parentOp, rightChild);
    }

    private static void checkPrecedenceChild(
            TypeChecker checker, int parentOp, ParserRuleContext child) {
        if (child == null) {
            return;
        }
        ParserRuleContext unwrapped = unwrapValueOnly(child);
        int childOp = directBinaryOpToken(unwrapped);
        if (childOp < 0 || childOp == parentOp) {
            return;
        }
        if (childOp == BabbleLexer.PLUS && unwrapped instanceof BabbleParser.BinaryOpContext bin) {
            if (checker.walk.types.get(bin.left) == Type.STRING) {
                return;
            }
        }
        if (!isConfusingPrecedencePair(parentOp, childOp)) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        String cSym = opSymbol(childOp);
        String pSym = opSymbol(parentOp);
        String msg =
                "Add explicit parentheses to clarify precedence between '"
                        + cSym
                        + "' and '"
                        + pSym
                        + "'";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0012, msg, AstSpans.of(src, unwrapped))
                        .primaryLabel("wrap in '(...)' inside '" + pSym + "'")
                        .build());
    }

    private static int directBinaryOpToken(ParserRuleContext node) {
        if (node instanceof BabbleParser.BooleanOpContext b) {
            return b.op.getType();
        }
        if (node instanceof BabbleParser.BitOrOpContext) {
            return BabbleLexer.PIPE;
        }
        if (node instanceof BabbleParser.BinaryOpContext b) {
            return b.op.getType();
        }
        return -1;
    }

    private static boolean isConfusingPrecedencePair(int parentOp, int childOp) {
        if (isConditionalOrBitwise(parentOp) && isConditionalOrBitwise(childOp)) {
            return true;
        }
        return (isShiftToken(parentOp) && isArithmeticToken(childOp))
                || (isArithmeticToken(parentOp) && isShiftToken(childOp));
    }

    private static boolean isConditionalOrBitwise(int op) {
        return op == BabbleLexer.AND
                || op == BabbleLexer.OR
                || op == BabbleLexer.AMP
                || op == BabbleLexer.PIPE
                || op == BabbleLexer.CARET;
    }

    private static boolean isShiftToken(int op) {
        return op == BabbleLexer.SHL || op == BabbleLexer.SHR || op == BabbleLexer.USHR;
    }

    private static boolean isArithmeticToken(int op) {
        return op == BabbleLexer.PLUS
                || op == BabbleLexer.MINUS
                || op == BabbleLexer.MUL
                || op == BabbleLexer.DIV
                || op == BabbleLexer.FLOOR_DIV
                || op == BabbleLexer.MOD;
    }

    private static String opSymbol(int op) {
        return switch (op) {
            case BabbleLexer.AND -> "and";
            case BabbleLexer.OR -> "or";
            case BabbleLexer.AMP -> "&";
            case BabbleLexer.PIPE -> "|";
            case BabbleLexer.CARET -> "^";
            case BabbleLexer.SHL -> "<<";
            case BabbleLexer.SHR -> ">>";
            case BabbleLexer.USHR -> ">>>";
            case BabbleLexer.PLUS -> "+";
            case BabbleLexer.MINUS -> "-";
            case BabbleLexer.MUL -> "*";
            case BabbleLexer.DIV -> "/";
            case BabbleLexer.FLOOR_DIV -> "//";
            case BabbleLexer.MOD -> "mod";
            default -> "?";
        };
    }

    // ---------------------------------------------------------------- Constant evaluation helpers

    static boolean isSimpleZeroLiteral(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParensAndValue(expr);
        if (cur instanceof BabbleParser.IntegerContext lit) {
            return org.babblelang.parser.NumericLiterals.isZeroInteger(lit.getText());
        }
        if (cur instanceof BabbleParser.LongLiteralContext lit) {
            return org.babblelang.parser.NumericLiterals.isZeroInteger(lit.getText());
        }
        return false;
    }

    static ConstInt evalConstIntegral(TypeChecker checker, ParserRuleContext expr, Type hintType) {
        try {
            return evalConstChecked(checker, expr, hintType);
        } catch (OverflowDetectedException e) {
            return null;
        }
    }

    private static ConstInt evalConstChecked(
            TypeChecker checker, ParserRuleContext expr, Type hintType)
            throws OverflowDetectedException {
        if (expr == null) {
            return null;
        }
        ParserRuleContext cur = unwrapParensAndValue(expr);
        Type nodeType = checker.walk.types.get(cur);
        if (nodeType == null) {
            nodeType = hintType;
        }
        Object resolved = checker.walk.resolvedLiterals.get(cur);
        if (resolved instanceof Long l) {
            return new ConstInt(l, true);
        }
        if (resolved instanceof Integer i) {
            return new ConstInt(i, false);
        }
        if (resolved instanceof Short s) {
            return new ConstInt(s, false);
        }
        if (resolved instanceof Byte b) {
            return new ConstInt(b, false);
        }
        if (cur instanceof BabbleParser.IntegerContext lit) {
            String raw = lit.getText();
            try {
                boolean isLongTarget = Type.unrefined(nodeType) == Type.LONG;
                if (isLongTarget && !org.babblelang.parser.NumericLiterals.isNonDecimal(raw)) {
                    return new ConstInt(
                            org.babblelang.parser.NumericLiterals.parseLong(raw, false), true);
                }
                return new ConstInt(
                        org.babblelang.parser.NumericLiterals.parseInt(raw, false), isLongTarget);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (cur instanceof BabbleParser.LongLiteralContext lit) {
            try {
                return new ConstInt(
                        org.babblelang.parser.NumericLiterals.parseLong(lit.getText(), false),
                        true);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (cur instanceof BabbleParser.NegateContext neg) {
            ConstInt sub =
                    evalConstChecked(checker, neg.operand, checker.walk.types.get(neg.operand));
            if (sub == null) {
                return null;
            }
            return sub.isLong()
                    ? new ConstInt(-sub.value(), true)
                    : new ConstInt(-(int) sub.value(), false);
        }
        if (cur instanceof BabbleParser.BitNotContext bnot) {
            ConstInt sub =
                    evalConstChecked(checker, bnot.operand, checker.walk.types.get(bnot.operand));
            if (sub == null) {
                return null;
            }
            return sub.isLong()
                    ? new ConstInt(~sub.value(), true)
                    : new ConstInt(~(int) sub.value(), false);
        }
        if (cur instanceof BabbleParser.BitOrOpContext bor) {
            ConstInt l = evalConstChecked(checker, bor.left, checker.walk.types.get(bor.left));
            ConstInt r = evalConstChecked(checker, bor.right, checker.walk.types.get(bor.right));
            if (l == null || r == null) {
                return null;
            }
            boolean isLong = l.isLong() || r.isLong() || Type.unrefined(nodeType) == Type.LONG;
            return isLong
                    ? new ConstInt(l.value() | r.value(), true)
                    : new ConstInt(((int) l.value()) | ((int) r.value()), false);
        }
        if (cur instanceof BabbleParser.BinaryOpContext bin) {
            ConstInt l = evalConstChecked(checker, bin.left, checker.walk.types.get(bin.left));
            ConstInt r = evalConstChecked(checker, bin.right, checker.walk.types.get(bin.right));
            if (l == null || r == null) {
                return null;
            }
            int op = bin.op.getType();
            if (isShiftToken(op)) {
                boolean isLong = l.isLong() || Type.unrefined(nodeType) == Type.LONG;
                return switch (op) {
                    case BabbleLexer.SHL ->
                            isLong
                                    ? new ConstInt(l.value() << r.value(), true)
                                    : new ConstInt(((int) l.value()) << ((int) r.value()), false);
                    case BabbleLexer.SHR ->
                            isLong
                                    ? new ConstInt(l.value() >> r.value(), true)
                                    : new ConstInt(((int) l.value()) >> ((int) r.value()), false);
                    case BabbleLexer.USHR ->
                            isLong
                                    ? new ConstInt(l.value() >>> r.value(), true)
                                    : new ConstInt(((int) l.value()) >>> ((int) r.value()), false);
                    default -> null;
                };
            }
            boolean isLong = l.isLong() || r.isLong() || Type.unrefined(nodeType) == Type.LONG;
            try {
                if (isLong) {
                    long lv = l.value();
                    long rv = r.value();
                    return switch (op) {
                        case BabbleLexer.PLUS -> new ConstInt(Math.addExact(lv, rv), true);
                        case BabbleLexer.MINUS -> new ConstInt(Math.subtractExact(lv, rv), true);
                        case BabbleLexer.MUL -> new ConstInt(Math.multiplyExact(lv, rv), true);
                        case BabbleLexer.FLOOR_DIV ->
                                rv == 0L ? null : new ConstInt(Math.floorDiv(lv, rv), true);
                        case BabbleLexer.MOD ->
                                rv == 0L ? null : new ConstInt(Math.floorMod(lv, rv), true);
                        case BabbleLexer.AMP -> new ConstInt(lv & rv, true);
                        case BabbleLexer.CARET -> new ConstInt(lv ^ rv, true);
                        default -> null;
                    };
                } else {
                    int lv = (int) l.value();
                    int rv = (int) r.value();
                    return switch (op) {
                        case BabbleLexer.PLUS -> new ConstInt(Math.addExact(lv, rv), false);
                        case BabbleLexer.MINUS -> new ConstInt(Math.subtractExact(lv, rv), false);
                        case BabbleLexer.MUL -> new ConstInt(Math.multiplyExact(lv, rv), false);
                        case BabbleLexer.FLOOR_DIV ->
                                rv == 0 ? null : new ConstInt(Math.floorDiv(lv, rv), false);
                        case BabbleLexer.MOD ->
                                rv == 0 ? null : new ConstInt(Math.floorMod(lv, rv), false);
                        case BabbleLexer.AMP -> new ConstInt(lv & rv, false);
                        case BabbleLexer.CARET -> new ConstInt(lv ^ rv, false);
                        default -> null;
                    };
                }
            } catch (ArithmeticException e) {
                throw new OverflowDetectedException(isLong);
            }
        }
        return null;
    }

    private static ParserRuleContext unwrapValueOnly(ParserRuleContext expr) {
        ParserRuleContext cur = expr;
        while (cur instanceof BabbleParser.ValueExpressionContext v) {
            cur = v.nonOrExpr();
        }
        return cur;
    }

    private static ParserRuleContext unwrapParensAndValue(ParserRuleContext expr) {
        ParserRuleContext cur = ScopeAnalysis.unwrap(expr);
        while (cur instanceof BabbleParser.BlockExpressionContext b
                && b.block().expression().size() == 1) {
            cur = ScopeAnalysis.unwrap(b.block().expression(0));
        }
        return cur;
    }
}
