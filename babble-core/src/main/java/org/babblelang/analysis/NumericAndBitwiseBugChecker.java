package org.babblelang.analysis;

import java.math.BigDecimal;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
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

    static void checkNegativeZeroInt(TypeChecker checker, AstNode ctx, boolean isLong) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(checker, ctx)) {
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
            AstNode ctx,
            String fullDigits,
            float val,
            boolean explicitSuffix) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(checker, ctx)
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
            AstNode ctx,
            String fullDigits,
            double val,
            boolean explicitSuffix) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(checker, ctx)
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
            AstNode ctx,
            String operator,
            Type left,
            AstNode rightAt,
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
            TypeChecker checker, AstExpr.BinaryOp op, AstNode ctx, Type resultType) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(checker, ctx)
                || (Type.unrefined(resultType) != Type.INT
                        && Type.unrefined(resultType) != Type.LONG)
                || !(ctx instanceof AstExpr.Binary)) {
            return;
        }
        if (hasEnclosingIntegralBinaryOp(checker, ctx)) {
            return;
        }
        if (op != AstExpr.BinaryOp.ADD
                && op != AstExpr.BinaryOp.SUB
                && op != AstExpr.BinaryOp.MUL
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
                            + AstText.compact(ctx)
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

    private static boolean hasEnclosingIntegralBinaryOp(TypeChecker checker, AstNode ctx) {
        AstNode p = checker.parent(ctx);
        while (p instanceof AstExpr.Block b && b.expressions().size() == 1) {
            p = checker.parent(p);
        }
        if (p instanceof AstExpr.Binary bin) {
            return switch (bin.op()) {
                case ADD, SUB, MUL, FLOOR_DIV, REM, BIT_AND, BIT_OR, BIT_XOR, SHL, SHR, USHR ->
                        true;
                default -> false;
            };
        }
        return false;
    }

    private static boolean containsAddSubMul(AstNode expr) {
        AstNode cur = unwrapParens(expr);
        if (cur instanceof AstExpr.Binary bin) {
            AstExpr.BinaryOp op = bin.op();
            if (op == AstExpr.BinaryOp.ADD
                    || op == AstExpr.BinaryOp.SUB
                    || op == AstExpr.BinaryOp.MUL) {
                return true;
            }
            return containsAddSubMul(bin.left()) || containsAddSubMul(bin.right());
        }
        return false;
    }

    // ---------------------------------------------------------------- E0238, W0004, W0011 on
    // comparisons

    static void checkEqualityRangeAndBitmask(
            TypeChecker checker,
            String operator,
            AstNode ctx,
            AstNode leftAt,
            Type left,
            AstNode rightAt,
            Type right) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(checker, ctx)) {
            return;
        }
        AstExpr.BinaryOp op = "==".equals(operator) ? AstExpr.BinaryOp.EQ : AstExpr.BinaryOp.NEQ;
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
            AstExpr.BinaryOp op,
            String operator,
            AstNode ctx,
            AstNode leftAt,
            Type left,
            AstNode rightAt,
            Type right) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(checker, ctx)
                || Type.isUnresolved(left)
                || Type.isUnresolved(right)) {
            return;
        }
        if (checkOutOfRangeComparison(checker, op, operator, ctx, leftAt, left, rightAt, right)) {
            return;
        }
        checkSizeComparisonWithZero(checker, op, ctx, leftAt, left, rightAt, right);
    }

    private static boolean checkOutOfRangeComparison(
            TypeChecker checker,
            AstExpr.BinaryOp op,
            String operator,
            AstNode ctx,
            AstNode leftAt,
            Type left,
            AstNode rightAt,
            Type right) {
        return checkOutOfRangeSide(checker, op, operator, false, ctx, leftAt, left, rightAt, right)
                || checkOutOfRangeSide(
                        checker, op, operator, true, ctx, rightAt, right, leftAt, left);
    }

    private static boolean checkOutOfRangeSide(
            TypeChecker checker,
            AstExpr.BinaryOp op,
            String operator,
            boolean swapped,
            AstNode ctx,
            AstNode narrowAt,
            Type narrowType,
            AstNode constAt,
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
        AstExpr.BinaryOp effectiveOp = swapped ? flipComparison(op) : op;
        boolean outcome =
                switch (effectiveOp) {
                    case EQ -> false;
                    case NEQ -> true;
                    case LT, LTE -> c.value() > max;
                    case GT, GTE -> c.value() < min;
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

    private static AstExpr.BinaryOp flipComparison(AstExpr.BinaryOp op) {
        return switch (op) {
            case LT -> AstExpr.BinaryOp.GT;
            case LTE -> AstExpr.BinaryOp.GTE;
            case GT -> AstExpr.BinaryOp.LT;
            case GTE -> AstExpr.BinaryOp.LTE;
            default -> op;
        };
    }

    private static boolean checkImpossibleBitmaskSide(
            TypeChecker checker,
            boolean isEq,
            String operator,
            AstNode ctx,
            AstNode maskSide,
            Type maskType,
            AstNode otherSide,
            Type otherType) {
        AstNode unwrapped = unwrapParens(maskSide);
        if (!(unwrapped instanceof AstExpr.Binary bin) || bin.op() != AstExpr.BinaryOp.BIT_AND) {
            return false;
        }
        ConstInt m2 = evalConstIntegral(checker, otherSide, otherType);
        if (m2 == null) {
            return false;
        }
        ConstInt leftConst =
                evalConstIntegral(checker, bin.left(), checker.walk.types.get(bin.left()));
        ConstInt rightConst =
                evalConstIntegral(checker, bin.right(), checker.walk.types.get(bin.right()));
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
            AstExpr.BinaryOp op,
            AstNode ctx,
            AstNode leftAt,
            Type left,
            AstNode rightAt,
            Type right) {
        AstNode sizeExpr = null;
        Boolean alwaysTrue = null;
        if (isContainerSizeCall(checker, leftAt, left) && isSimpleZeroLiteral(rightAt)) {
            if (op == AstExpr.BinaryOp.GTE) {
                sizeExpr = leftAt;
                alwaysTrue = Boolean.TRUE;
            } else if (op == AstExpr.BinaryOp.LT) {
                sizeExpr = leftAt;
                alwaysTrue = Boolean.FALSE;
            }
        } else if (isSimpleZeroLiteral(leftAt) && isContainerSizeCall(checker, rightAt, right)) {
            if (op == AstExpr.BinaryOp.LTE) {
                sizeExpr = rightAt;
                alwaysTrue = Boolean.TRUE;
            } else if (op == AstExpr.BinaryOp.GT) {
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
                        ? "Redundant size comparison: "
                                + AstText.compact(sizeExpr)
                                + " is always >= 0"
                        : "Impossible size comparison: "
                                + AstText.compact(sizeExpr)
                                + " is never < 0";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0004, msg, span)
                        .primaryLabel(alwaysTrue ? "always true" : "always false")
                        .build());
    }

    private static boolean isContainerSizeCall(TypeChecker checker, AstNode expr, Type exprType) {
        if (Type.unrefined(exprType) != Type.INT || expr == null) {
            return false;
        }
        AstNode cur = unwrapParens(expr);
        if (!(cur instanceof AstExpr.Call call)
                || !call.args().isEmpty()
                || !(call.callee() instanceof AstExpr.Select sel)
                || sel.safe()) {
            return false;
        }
        String method = sel.member();
        if (!"size".equals(method) && !"length".equals(method)) {
            return false;
        }
        Type recv = checker.walk.types.get(sel.target());
        if (recv == Type.STRING
                || recv instanceof Type.Array
                || recv instanceof Type.Slice
                || recv instanceof TupleType) {
            return true;
        }
        if (recv instanceof JavaInstanceType ji) {
            Class<?> raw = ji.type();
            return raw == Range.class
                    || ("length".equals(method) && CharSequence.class.isAssignableFrom(raw))
                    || java.lang.reflect.Modifier.isFinal(raw.getModifiers())
                    || isDirectBuiltinCollectionFactory(checker, sel.target());
        }
        return false;
    }

    private static boolean isDirectBuiltinCollectionFactory(TypeChecker checker, AstNode expr) {
        AstNode cur = unwrapParens(expr);
        if (!(cur instanceof AstExpr.Call call)) {
            return false;
        }
        AstNode callee = unwrapParens(call.callee());
        if (callee instanceof AstExpr.TypeApply ta) {
            callee = unwrapParens(ta.target());
        }
        return callee instanceof AstExpr.Ident id
                && checker.pass.analysis.lowering().builtinIdent(id)
                        == LoweringMetadata.BuiltinIdentKind.COLLECTION;
    }

    // ---------------------------------------------------------------- W0011: Bitwise & 0 and
    // XorPower

    static void checkBitwiseAndXor(
            TypeChecker checker,
            AstExpr.BinaryOp op,
            AstNode ctx,
            AstNode leftAt,
            Type left,
            AstNode rightAt,
            Type right) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(checker, ctx)
                || OperatorTypes.isBool(left)
                || OperatorTypes.isBool(right)) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        if (op == AstExpr.BinaryOp.BIT_AND
                && (isSimpleZeroLiteral(leftAt) || isSimpleZeroLiteral(rightAt))) {
            String msg =
                    "Bitwise AND with 0 ('" + AstText.compact(ctx) + "') always evaluates to 0";
            checker.diagSink.addWarning(
                    Diagnostic.warning(DiagnosticCode.W0011, msg, AstSpans.of(src, ctx))
                            .primaryLabel("always evaluates to 0")
                            .build());
            return;
        }
        if (op == AstExpr.BinaryOp.BIT_XOR) {
            AstNode baseLeaf = rightmostArithmeticLeaf(leftAt);
            AstNode expLeaf = leftmostArithmeticLeaf(rightAt);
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

    private static AstNode rightmostArithmeticLeaf(AstNode expr) {
        AstNode cur = expr;
        while (cur instanceof AstExpr.Binary bin && isArithmeticOp(bin.op())) {
            cur = bin.right();
        }
        return cur;
    }

    private static AstNode leftmostArithmeticLeaf(AstNode expr) {
        AstNode cur = expr;
        while (cur instanceof AstExpr.Binary bin && isArithmeticOp(bin.op())) {
            cur = bin.left();
        }
        return cur;
    }

    private static ConstInt parseDirectDecimalLiteral(AstNode node) {
        if (node instanceof AstExpr.IntLit lit) {
            return lit.valid() ? new ConstInt(lit.parsed(), false) : null;
        }
        if (node instanceof AstExpr.LongLit lit) {
            return lit.valid() ? new ConstInt(lit.parsed(), true) : null;
        }
        return null;
    }

    // ---------------------------------------------------------------- W0010: IntLongMath

    static void checkIntToLongWidening(
            TypeChecker checker, AstNode site, Type actual, Type target) {
        if (site == null
                || Type.unrefined(actual) != Type.INT
                || target == null
                || Type.unrefined(Type.withoutNull(target)) != Type.LONG) {
            return;
        }
        AstNode expr = extractCoercedValueExpr(site);
        if (expr == null
                || !checker.inFile(expr)
                || checker.seedingRecursion()
                || EqualityAndTestChecks.isInsideLiterally(checker, expr)) {
            return;
        }
        AstExpr.Binary risky = findOverflowingIntBinary(checker, expr);
        if (risky == null) {
            return;
        }
        if (evalConstIntegral(checker, expr, Type.INT) != null) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        String msg =
                "Expression of type int ('"
                        + AstText.compact(risky)
                        + "') is evaluated in 32-bit arithmetic before widening to long and may"
                        + " overflow";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0010, msg, AstSpans.of(src, expr))
                        .primaryLabel("32-bit int '" + risky.op().symbol() + "' widened to long")
                        .help(
                                "widen an operand first (e.g. 'long(x)' or an 'L' literal suffix),"
                                        + " or write 'long("
                                        + AstText.compact(expr)
                                        + ")' if 32-bit wrap-around is intended")
                        .build());
    }

    private static AstNode extractCoercedValueExpr(AstNode site) {
        if (site instanceof AstExpr.Def def) {
            return def.value();
        }
        if (site instanceof AstExpr.Assign assign && assign.op() == AstExpr.AssignOp.ASSIGN) {
            return assign.value();
        }
        if (site instanceof AstExpr.Return ret) {
            return ret.value();
        }
        if (site instanceof AstExpr.Block blk && !blk.expressions().isEmpty()) {
            return blk.expressions().getLast();
        }
        return site;
    }

    private static AstExpr.Binary findOverflowingIntBinary(TypeChecker checker, AstNode expr) {
        AstExpr.Binary found = null;
        AstNode cur = unwrapParens(expr);
        while (cur instanceof AstExpr.Binary bin) {
            Type t = checker.walk.types.get(bin);
            if (t != null && Type.unrefined(t) != Type.INT) {
                break;
            }
            AstExpr.BinaryOp op = bin.op();
            if (op == AstExpr.BinaryOp.ADD
                    || op == AstExpr.BinaryOp.SUB
                    || op == AstExpr.BinaryOp.MUL
                    || op == AstExpr.BinaryOp.SHL) {
                found = bin;
            }
            cur = unwrapParens(bin.left());
        }
        return found;
    }

    // ---------------------------------------------------------------- W0012: OperatorPrecedence

    private enum PrecOp {
        AND("and"),
        OR("or"),
        BIT_AND("&"),
        BIT_OR("|"),
        BIT_XOR("^"),
        SHL("<<"),
        SHR(">>"),
        USHR(">>>"),
        ADD("+"),
        SUB("-"),
        MUL("*"),
        DIV("/"),
        FLOOR_DIV("//"),
        REM("%");

        final String symbol;

        PrecOp(String symbol) {
            this.symbol = symbol;
        }

        static PrecOp of(AstExpr.BinaryOp op) {
            return switch (op) {
                case BIT_AND -> BIT_AND;
                case BIT_OR -> BIT_OR;
                case BIT_XOR -> BIT_XOR;
                case SHL -> SHL;
                case SHR -> SHR;
                case USHR -> USHR;
                case ADD -> ADD;
                case SUB -> SUB;
                case MUL -> MUL;
                case DIV -> DIV;
                case FLOOR_DIV -> FLOOR_DIV;
                case REM -> REM;
                default -> null;
            };
        }

        static PrecOp of(AstExpr.BoolOp op) {
            return op == AstExpr.BoolOp.AND ? AND : OR;
        }

        static PrecOp ofSymbol(String symbol) {
            if (symbol == null) {
                return null;
            }
            return switch (symbol) {
                case "and" -> AND;
                case "or" -> OR;
                case "&" -> BIT_AND;
                case "|" -> BIT_OR;
                case "^" -> BIT_XOR;
                case "<<" -> SHL;
                case ">>" -> SHR;
                case ">>>" -> USHR;
                case "+" -> ADD;
                case "-" -> SUB;
                case "*" -> MUL;
                case "/" -> DIV;
                case "//" -> FLOOR_DIV;
                case "%" -> REM;
                default -> null;
            };
        }
    }

    static void checkOperatorPrecedence(
            TypeChecker checker,
            String parentOpSymbol,
            AstNode parentCtx,
            AstExpr leftChild,
            AstExpr rightChild,
            Type leftType) {
        PrecOp p = PrecOp.ofSymbol(parentOpSymbol);
        if (p != null) {
            checkOperatorPrecedenceInternal(checker, p, parentCtx, leftChild, rightChild, leftType);
        }
    }

    static void checkOperatorPrecedence(
            TypeChecker checker,
            AstExpr.BinaryOp parentOp,
            AstNode parentCtx,
            AstExpr leftChild,
            AstExpr rightChild,
            Type leftType) {
        PrecOp p = PrecOp.of(parentOp);
        if (p != null) {
            checkOperatorPrecedenceInternal(checker, p, parentCtx, leftChild, rightChild, leftType);
        }
    }

    static void checkOperatorPrecedence(
            TypeChecker checker,
            AstExpr.BoolOp parentOp,
            AstNode parentCtx,
            AstExpr leftChild,
            AstExpr rightChild,
            Type leftType) {
        checkOperatorPrecedenceInternal(
                checker, PrecOp.of(parentOp), parentCtx, leftChild, rightChild, leftType);
    }

    private static void checkOperatorPrecedenceInternal(
            TypeChecker checker,
            PrecOp parentOp,
            AstNode parentCtx,
            AstExpr leftChild,
            AstExpr rightChild,
            Type leftType) {
        if (!checker.inFile(parentCtx) || checker.seedingRecursion()) {
            return;
        }
        if (parentOp == PrecOp.ADD && leftType == Type.STRING) {
            return;
        }
        checkPrecedenceChild(checker, parentOp, leftChild);
        checkPrecedenceChild(checker, parentOp, rightChild);
    }

    private static void checkPrecedenceChild(TypeChecker checker, PrecOp parentOp, AstExpr child) {
        if (child == null) {
            return;
        }
        PrecOp childOp = directPrecOp(child);
        if (childOp == null || childOp == parentOp) {
            return;
        }
        if (childOp == PrecOp.ADD && child instanceof AstExpr.Binary bin) {
            if (checker.walk.types.get(bin.left()) == Type.STRING) {
                return;
            }
        }
        if (!isConfusingPrecedencePair(parentOp, childOp)) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        String cSym = childOp.symbol;
        String pSym = parentOp.symbol;
        String msg =
                "Add explicit parentheses to clarify precedence between '"
                        + cSym
                        + "' and '"
                        + pSym
                        + "'";
        checker.diagSink.addWarning(
                Diagnostic.warning(DiagnosticCode.W0012, msg, AstSpans.of(src, child))
                        .primaryLabel("wrap in '(...)' inside '" + pSym + "'")
                        .build());
    }

    private static PrecOp directPrecOp(AstNode node) {
        if (node instanceof AstExpr.BoolOpExpr b) {
            return PrecOp.of(b.op());
        }
        if (node instanceof AstExpr.Binary b) {
            return PrecOp.of(b.op());
        }
        return null;
    }

    private static boolean isConfusingPrecedencePair(PrecOp parentOp, PrecOp childOp) {
        if (isConditionalOrBitwise(parentOp) && isConditionalOrBitwise(childOp)) {
            return true;
        }
        return (isShiftPrecOp(parentOp) && isArithmeticPrecOp(childOp))
                || (isArithmeticPrecOp(parentOp) && isShiftPrecOp(childOp));
    }

    private static boolean isConditionalOrBitwise(PrecOp op) {
        return op == PrecOp.AND
                || op == PrecOp.OR
                || op == PrecOp.BIT_AND
                || op == PrecOp.BIT_OR
                || op == PrecOp.BIT_XOR;
    }

    private static boolean isShiftPrecOp(PrecOp op) {
        return op == PrecOp.SHL || op == PrecOp.SHR || op == PrecOp.USHR;
    }

    private static boolean isArithmeticPrecOp(PrecOp op) {
        return op == PrecOp.ADD
                || op == PrecOp.SUB
                || op == PrecOp.MUL
                || op == PrecOp.DIV
                || op == PrecOp.FLOOR_DIV
                || op == PrecOp.REM;
    }

    private static boolean isShiftOp(AstExpr.BinaryOp op) {
        return op == AstExpr.BinaryOp.SHL
                || op == AstExpr.BinaryOp.SHR
                || op == AstExpr.BinaryOp.USHR;
    }

    private static boolean isArithmeticOp(AstExpr.BinaryOp op) {
        return op == AstExpr.BinaryOp.ADD
                || op == AstExpr.BinaryOp.SUB
                || op == AstExpr.BinaryOp.MUL
                || op == AstExpr.BinaryOp.DIV
                || op == AstExpr.BinaryOp.FLOOR_DIV
                || op == AstExpr.BinaryOp.REM;
    }

    // ---------------------------------------------------------------- Constant evaluation helpers

    static boolean isSimpleZeroLiteral(AstNode expr) {
        AstNode cur = unwrapParens(expr);
        if (cur instanceof AstExpr.IntLit lit) {
            return org.babblelang.parser.NumericLiterals.isZeroInteger(lit.rawText());
        }
        if (cur instanceof AstExpr.LongLit lit) {
            return org.babblelang.parser.NumericLiterals.isZeroInteger(lit.rawText());
        }
        return false;
    }

    static ConstInt evalConstIntegral(TypeChecker checker, AstNode expr, Type hintType) {
        try {
            return evalConstChecked(checker, expr, hintType);
        } catch (OverflowDetectedException e) {
            return null;
        }
    }

    private static ConstInt evalConstChecked(TypeChecker checker, AstNode expr, Type hintType)
            throws OverflowDetectedException {
        if (expr == null) {
            return null;
        }
        AstNode cur = unwrapParens(expr);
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
        if (cur instanceof AstExpr.IntLit lit) {
            String raw = lit.rawText();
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
        if (cur instanceof AstExpr.LongLit lit) {
            return lit.valid() ? new ConstInt(lit.parsed(), true) : null;
        }
        if (cur instanceof AstExpr.Negate neg) {
            ConstInt sub =
                    evalConstChecked(checker, neg.operand(), checker.walk.types.get(neg.operand()));
            if (sub == null) {
                return null;
            }
            return sub.isLong()
                    ? new ConstInt(-sub.value(), true)
                    : new ConstInt(-(int) sub.value(), false);
        }
        if (cur instanceof AstExpr.BitNot bnot) {
            ConstInt sub =
                    evalConstChecked(
                            checker, bnot.operand(), checker.walk.types.get(bnot.operand()));
            if (sub == null) {
                return null;
            }
            return sub.isLong()
                    ? new ConstInt(~sub.value(), true)
                    : new ConstInt(~(int) sub.value(), false);
        }
        if (cur instanceof AstExpr.Binary bin) {
            ConstInt l = evalConstChecked(checker, bin.left(), checker.walk.types.get(bin.left()));
            ConstInt r =
                    evalConstChecked(checker, bin.right(), checker.walk.types.get(bin.right()));
            if (l == null || r == null) {
                return null;
            }
            AstExpr.BinaryOp op = bin.op();
            if (isShiftOp(op)) {
                boolean isLong = l.isLong() || Type.unrefined(nodeType) == Type.LONG;
                return switch (op) {
                    case SHL ->
                            isLong
                                    ? new ConstInt(l.value() << r.value(), true)
                                    : new ConstInt(((int) l.value()) << ((int) r.value()), false);
                    case SHR ->
                            isLong
                                    ? new ConstInt(l.value() >> r.value(), true)
                                    : new ConstInt(((int) l.value()) >> ((int) r.value()), false);
                    case USHR ->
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
                        case ADD -> new ConstInt(Math.addExact(lv, rv), true);
                        case SUB -> new ConstInt(Math.subtractExact(lv, rv), true);
                        case MUL -> new ConstInt(Math.multiplyExact(lv, rv), true);
                        case FLOOR_DIV ->
                                rv == 0L ? null : new ConstInt(Math.floorDiv(lv, rv), true);
                        case REM -> rv == 0L ? null : new ConstInt(Math.floorMod(lv, rv), true);
                        case BIT_AND -> new ConstInt(lv & rv, true);
                        case BIT_OR -> new ConstInt(lv | rv, true);
                        case BIT_XOR -> new ConstInt(lv ^ rv, true);
                        default -> null;
                    };
                } else {
                    int lv = (int) l.value();
                    int rv = (int) r.value();
                    return switch (op) {
                        case ADD -> new ConstInt(Math.addExact(lv, rv), false);
                        case SUB -> new ConstInt(Math.subtractExact(lv, rv), false);
                        case MUL -> new ConstInt(Math.multiplyExact(lv, rv), false);
                        case FLOOR_DIV ->
                                rv == 0 ? null : new ConstInt(Math.floorDiv(lv, rv), false);
                        case REM -> rv == 0 ? null : new ConstInt(Math.floorMod(lv, rv), false);
                        case BIT_AND -> new ConstInt(lv & rv, false);
                        case BIT_OR -> new ConstInt(lv | rv, false);
                        case BIT_XOR -> new ConstInt(lv ^ rv, false);
                        default -> null;
                    };
                }
            } catch (ArithmeticException e) {
                throw new OverflowDetectedException(isLong);
            }
        }
        return null;
    }

    private static AstNode unwrapParens(AstNode expr) {
        AstNode cur = expr;
        while (cur instanceof AstExpr.Block b && b.expressions().size() == 1) {
            cur = b.expressions().getFirst();
        }
        return cur;
    }
}
