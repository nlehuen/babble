package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.PureOperatorRules;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.runtime.jvm.Operators;

/**
 * Operators and implicits: the types of arithmetic, comparisons and equality on numbers, strings
 * and booleans, operator methods on instances ({@code a + b} as {@code a.plus(b)}), and the
 * built-in names ({@code print}, {@code int}, {@code assert}, {@code import}, ...).
 */
final class OperatorTypes {
    private final TypeChecker checker;

    OperatorTypes(TypeChecker checker) {
        this.checker = checker;
    }

    Type binaryOp(AstExpr.Binary ctx, Type left, Type right) {
        NumericAndBitwiseBugChecker.checkOperatorPrecedence(
                checker, ctx.op(), ctx, ctx.left(), ctx.right(), left);
        return binaryOp(
                ctx.op(),
                ctx.op().symbol(),
                ctx,
                AstText.compact(ctx.left()),
                ctx.left(),
                left,
                AstText.compact(ctx.right()),
                ctx.right(),
                right);
    }

    /**
     * {@code left op right}, given the operands' source texts and where to report each: the
     * operands of a binary expression, or the target and the value of a compound assignment.
     */
    Type binaryOp(
            AstExpr.BinaryOp op,
            String operator,
            AstNode ctx,
            String leftText,
            AstNode leftAt,
            Type left,
            String rightText,
            AstNode rightAt,
            Type right) {
        if (op == AstExpr.BinaryOp.EQ || op == AstExpr.BinaryOp.NEQ) {
            if (!seeding(checker)) {
                EqualityAndTestChecks.checkEquality(
                        checker, operator, ctx, leftAt, left, rightAt, right);
            }
            return Type.BOOL;
        }
        boolean seeding = checker.seedingRecursion();
        if (!seeding && (left == Type.NOTHING || right == Type.NOTHING)) {
            // An operand that never yields a value: the operation is never evaluated (outside
            // the seeding of a recursive result, where nothing stands for a result not known yet).
            return Type.NOTHING;
        }
        String method = Operators.method(operator);
        boolean enumOpFlagSet =
                right instanceof Type.FlagSet
                        && (op == AstExpr.BinaryOp.BIT_AND
                                || op == AstExpr.BinaryOp.BIT_OR
                                || op == AstExpr.BinaryOp.BIT_XOR);
        if (method != null && left instanceof InstanceType && !enumOpFlagSet) {
            return operatorCall(left, method, rightAt, right, ctx, leftText);
        }
        if (method != null
                && left instanceof Type.Union union
                && !Type.containsNull(union)
                && union.members().stream().allMatch(m -> m instanceof InstanceType)) {
            List<Type> results = new ArrayList<>(union.members().size());
            for (Type m : union.members()) {
                Type r = operatorCall(m, method, rightAt, right, ctx, leftText);
                if (r == Type.ERROR) {
                    return Type.ERROR;
                }
                results.add(r);
            }
            return Type.union(results);
        }
        switch (op) {
            case ADD:
                if (left == Type.STRING) {
                    return Type.STRING;
                }
                if (Type.isUnresolved(left)
                        && !(seeding && left == Type.NOTHING && isNumber(right))) {
                    return left;
                }
            // Fall through: anything but a string on the left adds numbers.
            case SUB:
            case MUL:
            case DIV:
                if (left == Type.ERROR) {
                    // Already failed: suppress cascading operator errors.
                    return Type.ERROR;
                }
                if (left instanceof Type.Tensor || right instanceof Type.Tensor) {
                    return TensorCallTyping.binaryOp(
                            checker, op, operator, ctx, leftAt, left, rightAt, right);
                }
                if (isRangeType(left) || isRangeType(right)) {
                    reportRangeArithmeticError(operator, ctx, left, right);
                    return Type.ERROR;
                }
                boolean numbers =
                        number(left, leftText, leftAt) & number(right, rightText, rightAt);
                if (numbers && HalfFloatTypes.mixesFloat16AndBFloat16(left, right)) {
                    checker.warn(HalfFloatTypes.MIXED_HALF_FLOAT_ERROR, ctx);
                    return Type.ERROR;
                }
                if (op == AstExpr.BinaryOp.DIV) {
                    if (!numbers || Type.isUnresolved(left) || Type.isUnresolved(right)) {
                        return Type.DOUBLE;
                    }
                    return divisionResult(left, right);
                }
                if (seeding && numbers) {
                    if (left == Type.NOTHING && isNumber(right)) {
                        return right;
                    }
                    if (right == Type.NOTHING && isNumber(left)) {
                        return left;
                    }
                }
                if (!numbers || Type.isUnresolved(left) || Type.isUnresolved(right)) {
                    return Type.ERROR;
                }
                Type arithRes = arithmeticResult(left, right);
                NumericAndBitwiseBugChecker.checkConstantOverflow(checker, op, ctx, arithRes);
                return arithRes;
            case REM:
            case FLOOR_DIV:
                if (left == Type.ERROR) {
                    return Type.ERROR;
                }
                if (isRangeType(left) || isRangeType(right)) {
                    reportRangeArithmeticError(operator, ctx, left, right);
                    return Type.ERROR;
                }
                boolean ints = integer(left, leftText, leftAt) & integer(right, rightText, rightAt);
                if (seeding && ints) {
                    if (left == Type.NOTHING && isIntegral(right)) {
                        return integralDivisionResult(Type.INT, right);
                    }
                    if (right == Type.NOTHING && isIntegral(left)) {
                        return integralDivisionResult(left, Type.INT);
                    }
                }
                if (!ints || Type.isUnresolved(left) || Type.isUnresolved(right)) {
                    return Type.ERROR;
                }
                if (isLiteralZero(rightAt)) {
                    checker.analysisWarn(
                            (op == AstExpr.BinaryOp.REM ? "Modulo" : "Division")
                                    + " by zero: always throws java.lang.ArithmeticException",
                            ctx);
                }
                Type divRes = integralDivisionResult(left, right);
                NumericAndBitwiseBugChecker.checkConstantOverflow(checker, op, ctx, divRes);
                return divRes;
            case BIT_AND:
            case BIT_OR:
            case BIT_XOR:
                if (left == Type.ERROR) {
                    return Type.ERROR;
                }
                Type fsBit = flagSetBinaryBitwiseResult(checker, op, left, right, ctx);
                if (fsBit != null) {
                    return fsBit;
                }
                if (isBool(left) && isBool(right)) {
                    return Type.BOOL;
                }
                if (seeding
                        && ((left == Type.NOTHING && isBool(right))
                                || (right == Type.NOTHING && isBool(left)))) {
                    return Type.BOOL;
                }
                boolean bitInts =
                        integer(left, leftText, leftAt) & integer(right, rightText, rightAt);
                if (seeding && bitInts) {
                    if (left == Type.NOTHING && isIntegral(right)) {
                        return integralDivisionResult(Type.INT, right);
                    }
                    if (right == Type.NOTHING && isIntegral(left)) {
                        return integralDivisionResult(left, Type.INT);
                    }
                }
                if (!bitInts || Type.isUnresolved(left) || Type.isUnresolved(right)) {
                    return Type.ERROR;
                }
                NumericAndBitwiseBugChecker.checkBitwiseAndXor(
                        checker, op, ctx, leftAt, left, rightAt, right);
                Type bitRes = integralDivisionResult(left, right);
                NumericAndBitwiseBugChecker.checkConstantOverflow(checker, op, ctx, bitRes);
                return bitRes;
            case SHL:
            case SHR:
            case USHR:
                if (left == Type.ERROR) {
                    return Type.ERROR;
                }
                boolean shiftInts =
                        integer(left, leftText, leftAt) & integer(right, rightText, rightAt);
                if (seeding && shiftInts) {
                    if (left == Type.NOTHING && isIntegral(right)) {
                        return Type.INT;
                    }
                    if (right == Type.NOTHING && isIntegral(left)) {
                        return integralUnaryResult(left);
                    }
                }
                if (!shiftInts || Type.isUnresolved(left) || Type.isUnresolved(right)) {
                    return Type.ERROR;
                }
                NumericAndBitwiseBugChecker.checkShift(
                        checker, ctx, operator, left, rightAt, right);
                Type shiftRes = integralUnaryResult(left);
                NumericAndBitwiseBugChecker.checkConstantOverflow(checker, op, ctx, shiftRes);
                return shiftRes;
            default:
                if (!comparable(left, right, checker.algebra)) {
                    if (left instanceof InstanceType li
                            && right instanceof InstanceType ri
                            && li.descriptor().isEnum()
                            && ri.descriptor().isEnum()) {
                        checker.warn(
                                "Cannot compare "
                                        + li.descriptor().name
                                        + " and "
                                        + ri.descriptor().name,
                                ctx);
                    } else {
                        checker.warn("Not comparable: " + leftText + " and " + rightText, ctx);
                    }
                } else {
                    NumericAndBitwiseBugChecker.checkRelational(
                            checker, op, operator, ctx, leftAt, left, rightAt, right);
                }
                return Type.BOOL;
        }
    }

    private static boolean seeding(TypeChecker checker) {
        return checker.seedingRecursion();
    }

    private static boolean isRangeType(Type type) {
        return Type.rangeElement(type) != null;
    }

    private void reportRangeArithmeticError(String operator, AstNode ctx, Type left, Type right) {
        checker.warn(
                "Operator "
                        + operator
                        + ": "
                        + TypeDisplay.display(left)
                        + " and "
                        + TypeDisplay.display(right),
                ctx);
    }

    static boolean isLiteralZero(AstNode expr) {
        while (expr instanceof AstExpr.Block b && b.expressions().size() == 1) {
            expr = b.expressions().getFirst();
        }
        if (expr instanceof AstExpr.Negate neg) {
            return isLiteralZero(neg.operand());
        }
        if (expr instanceof AstExpr.IntLit lit) {
            return org.babblelang.parser.NumericLiterals.isZeroInteger(lit.rawText());
        }
        if (expr instanceof AstExpr.LongLit lit) {
            return org.babblelang.parser.NumericLiterals.isZeroInteger(lit.rawText());
        }
        return false;
    }

    static Type integralUnaryResult(Type operand) {
        List<Type> results = new ArrayList<>();
        for (Type l : Type.membersOf(operand)) {
            Type lu = Type.unrefined(l);
            boolean isLong =
                    lu == Type.LONG
                            || (lu instanceof JavaInstanceType jl && jl.type() == Long.class);
            results.add(isLong ? Type.LONG : Type.INT);
        }
        return Type.union(results);
    }

    static boolean isBool(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(OperatorTypes::isBool);
        }
        if (type == Type.BOOL) {
            return true;
        }
        return type instanceof JavaInstanceType ji && ji.type() == Boolean.class;
    }

    static Type integralDivisionResult(Type left, Type right) {
        List<Type> results = new ArrayList<>();
        for (Type l : Type.membersOf(left)) {
            Type lu = Type.unrefined(l);
            for (Type r : Type.membersOf(right)) {
                Type ru = Type.unrefined(r);
                boolean isLong =
                        lu == Type.LONG
                                || ru == Type.LONG
                                || (lu instanceof JavaInstanceType jl && jl.type() == Long.class)
                                || (ru instanceof JavaInstanceType jr && jr.type() == Long.class);
                results.add(isLong ? Type.LONG : Type.INT);
            }
        }
        return Type.union(results);
    }

    static Type arithmeticResult(Type left, Type right) {
        List<Type> results = new ArrayList<>();
        for (Type l : Type.membersOf(left)) {
            for (Type r : Type.membersOf(right)) {
                results.add(promoteArithmetic(l, r));
            }
        }
        return Type.union(results);
    }

    private static Type promoteArithmetic(Type l, Type r) {
        return HalfFloatTypes.promoteArithmetic(l, r);
    }

    static Type divisionResult(Type left, Type right) {
        List<Type> results = new ArrayList<>();
        for (Type l : Type.membersOf(left)) {
            for (Type r : Type.membersOf(right)) {
                results.add(promoteDivision(l, r));
            }
        }
        return Type.union(results);
    }

    private static Type promoteDivision(Type l, Type r) {
        return HalfFloatTypes.promoteDivision(l, r);
    }

    static Type negateResult(Type operand) {
        List<Type> results = new ArrayList<>();
        for (Type m : Type.membersOf(operand)) {
            results.add(HalfFloatTypes.negateMember(m));
        }
        return Type.union(results);
    }

    static final EffectSet PURE_DET_NOTHROW = PureOperatorRules.PURE_DET_NOTHROW;
    static final EffectSet PURE_DET_NOTHROW_UNIQUE = PureOperatorRules.PURE_DET_NOTHROW_UNIQUE;
    static final FunctionType MOVE_FUNCTION = PureOperatorRules.MOVE_FUNCTION;
    static final FunctionType FREEZE_FUNCTION = PureOperatorRules.FREEZE_FUNCTION;
    static final FunctionType DISCARD_FUNCTION = PureOperatorRules.DISCARD_FUNCTION;
    static final FunctionType IMPORT_FUNCTION = PureOperatorRules.IMPORT_FUNCTION;
    static final Type STDOUT_TYPE = PureOperatorRules.STDOUT_TYPE;
    static final Type ARGS_TYPE = PureOperatorRules.ARGS_TYPE;

    /**
     * A name the analysis doesn't declare: a root Java package, special forms ({@code move}, {@code
     * freeze}, {@code discard}, {@code import}, {@code STDOUT}, {@code args}), or ordinary
     * built-ins from {@code builtins.ba}. Returns {@code null} when unknown.
     */
    Type implicitType(String name) {
        return switch (name) {
            case "java", "javax" -> new Type.JavaPackage(name);
            case "move" -> MOVE_FUNCTION;
            case "freeze" -> FREEZE_FUNCTION;
            case "discard" -> DISCARD_FUNCTION;
            case "import", "importe" -> IMPORT_FUNCTION;
            case "STDOUT", "STDERR" -> STDOUT_TYPE;
            case "args" -> ARGS_TYPE;
            default -> BuiltinAxioms.current().builtins().get(name);
        };
    }

    /** The AST binary operator for an arithmetic or bitwise operator symbol. */
    static AstExpr.BinaryOp arithmeticOp(String operator) {
        return switch (operator) {
            case "+" -> AstExpr.BinaryOp.ADD;
            case "-" -> AstExpr.BinaryOp.SUB;
            case "*" -> AstExpr.BinaryOp.MUL;
            case "/" -> AstExpr.BinaryOp.DIV;
            case "//" -> AstExpr.BinaryOp.FLOOR_DIV;
            case "%" -> AstExpr.BinaryOp.REM;
            case "&" -> AstExpr.BinaryOp.BIT_AND;
            case "|" -> AstExpr.BinaryOp.BIT_OR;
            case "^" -> AstExpr.BinaryOp.BIT_XOR;
            case "<<" -> AstExpr.BinaryOp.SHL;
            case ">>" -> AstExpr.BinaryOp.SHR;
            case ">>>" -> AstExpr.BinaryOp.USHR;
            default -> throw new IllegalArgumentException(operator);
        };
    }

    static boolean isNumber(Type type) {
        return PureOperatorRules.isNumber(type);
    }

    /** Whether an operand can be a number, reporting it when it can't. */
    boolean number(Type type, AstNode operand) {
        return number(type, AstText.compact(operand), operand);
    }

    static boolean isNumeric(Type type) {
        return PureOperatorRules.isNumeric(type);
    }

    boolean number(Type type, String text, AstNode at) {
        if (Type.isUnresolved(type) || isNumeric(type)) {
            return true;
        }
        checker.warn("Not a number: " + text, at);
        return false;
    }

    static boolean isIntegral(Type type) {
        return PureOperatorRules.isIntegral(type);
    }

    boolean integer(Type type, String text, AstNode at) {
        if (Type.isUnresolved(type) || isIntegral(type)) {
            return true;
        }
        checker.warn("Not an integer: " + text, at);
        return false;
    }

    /** {@code Operators.compare}: two numbers, or a Comparable and a value of its class. */
    static boolean comparable(Type left, Type right) {
        return PureOperatorRules.comparable(left, right);
    }

    static boolean comparable(Type left, Type right, TypeAlgebra algebra) {
        return PureOperatorRules.comparable(left, right, algebra);
    }

    /**
     * {@code a + b}, or {@code -a}, on an instance of a class or interface: typed as the call of
     * its operator method, {@code a.plus(b)} ({@code argument} null for {@code a.neg()}).
     */
    Type operatorCall(
            Type receiver,
            String method,
            AstNode argument,
            Type argumentType,
            AstNode at,
            String receiverText) {
        return checker.callSolver.operatorCall(
                receiver, method, argument, argumentType, at, receiverText);
    }

    // ---------------------------------------------------------------- EffectChecker bridge

    /** Whether a function type is one of the built-in functions'. */
    static boolean isBuiltinFunction(FunctionType fn) {
        return PureOperatorRules.isBuiltinFunction(fn);
    }

    private static Type flagSetBinaryBitwiseResult(
            TypeChecker checker, AstExpr.BinaryOp op, Type left, Type right, AstNode ctx) {
        if (op != AstExpr.BinaryOp.BIT_OR
                && op != AstExpr.BinaryOp.BIT_AND
                && op != AstExpr.BinaryOp.BIT_XOR) {
            return null;
        }
        if (left instanceof Type.FlagSet lf) {
            if (right == Type.ERROR || right == Type.NOTHING) {
                return right == Type.NOTHING ? lf : Type.ERROR;
            }
            if (right instanceof Type.FlagSet rf) {
                if (lf.enumDescriptor() == rf.enumDescriptor()) {
                    return lf;
                }
                checker.warn("Cannot combine " + lf + " and " + rf, ctx);
                return Type.ERROR;
            }
            if (right instanceof InstanceType ri && ri.descriptor() == lf.enumDescriptor()) {
                return lf;
            }
            checker.warn("Cannot combine " + lf + " with " + TypeDisplay.display(right), ctx);
            return Type.ERROR;
        }
        if (right instanceof Type.FlagSet rf) {
            if (left == Type.ERROR || left == Type.NOTHING) {
                return left == Type.NOTHING ? rf : Type.ERROR;
            }
            if (left instanceof InstanceType li && li.descriptor() == rf.enumDescriptor()) {
                return rf;
            }
            checker.warn("Cannot combine " + TypeDisplay.display(left) + " with " + rf, ctx);
            return Type.ERROR;
        }
        if (left instanceof InstanceType li
                && li.descriptor().isEnum()
                && right instanceof InstanceType ri
                && ri.descriptor().isEnum()) {
            checker.warn(
                    "Bitwise operators cannot be applied to bare enum constants; use flagset(...) instead",
                    ctx);
            return Type.ERROR;
        }
        return null;
    }
}
