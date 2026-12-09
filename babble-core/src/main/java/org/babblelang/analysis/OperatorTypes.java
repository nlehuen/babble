package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;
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

    Type binaryOp(BabbleParser.BinaryOpContext ctx, Type left, Type right) {
        NumericAndBitwiseBugChecker.checkOperatorPrecedence(
                checker, ctx.op.getType(), ctx, ctx.left, ctx.right, left);
        return binaryOp(
                ctx.op.getType(),
                ctx.op.getText(),
                ctx,
                ctx.left.getText(),
                ctx.left,
                left,
                ctx.right.getText(),
                ctx.right,
                right);
    }

    Type bitOrOp(BabbleParser.BitOrOpContext ctx, Type left, Type right) {
        NumericAndBitwiseBugChecker.checkOperatorPrecedence(
                checker, BabbleLexer.PIPE, ctx, ctx.left, ctx.right, left);
        return binaryOp(
                ctx.op.getType(),
                ctx.op.getText(),
                ctx,
                ctx.left.getText(),
                ctx.left,
                left,
                ctx.right.getText(),
                ctx.right,
                right);
    }

    /**
     * {@code left op right}, given the operands' source texts and where to report each: the
     * operands of a binary expression, or the target and the value of a compound assignment.
     */
    Type binaryOp(
            int op,
            String operator,
            ParserRuleContext ctx,
            String leftText,
            ParserRuleContext leftAt,
            Type left,
            String rightText,
            ParserRuleContext rightAt,
            Type right) {
        if (op == BabbleLexer.EQ || op == BabbleLexer.NEQ) {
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
        if (method != null && left instanceof Type.Instance) {
            return operatorCall(left, method, rightAt, right, ctx, leftText);
        }
        if (method != null
                && left instanceof Type.Union union
                && !Type.containsNull(union)
                && union.members().stream().allMatch(m -> m instanceof Type.Instance)) {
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
            case BabbleLexer.PLUS:
                if (left == Type.STRING) {
                    return Type.STRING;
                }
                if (TypeChecker.isUnresolved(left)
                        && !(seeding && left == Type.NOTHING && isNumber(right))) {
                    return left;
                }
            // Fall through: anything but a string on the left adds numbers.
            case BabbleLexer.MINUS:
            case BabbleLexer.MUL:
            case BabbleLexer.DIV:
                if (left == Type.ERROR) {
                    // Already failed: suppress cascading operator errors.
                    return Type.ERROR;
                }
                if (isRangeType(left) || isRangeType(right)) {
                    reportRangeArithmeticHint(operator, ctx, leftAt, left, rightAt, right);
                    return Type.ERROR;
                }
                boolean numbers =
                        number(left, leftText, leftAt) & number(right, rightText, rightAt);
                if (op == BabbleLexer.DIV) {
                    if (!numbers
                            || TypeChecker.isUnresolved(left)
                            || TypeChecker.isUnresolved(right)) {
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
                if (!numbers || TypeChecker.isUnresolved(left) || TypeChecker.isUnresolved(right)) {
                    return Type.ERROR;
                }
                Type arithRes = arithmeticResult(left, right);
                NumericAndBitwiseBugChecker.checkConstantOverflow(checker, op, ctx, arithRes);
                return arithRes;
            case BabbleLexer.MOD:
            case BabbleLexer.FLOOR_DIV:
                if (left == Type.ERROR) {
                    return Type.ERROR;
                }
                if (isRangeType(left) || isRangeType(right)) {
                    reportRangeArithmeticHint(operator, ctx, leftAt, left, rightAt, right);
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
                if (!ints || TypeChecker.isUnresolved(left) || TypeChecker.isUnresolved(right)) {
                    return Type.ERROR;
                }
                if (isLiteralZero(rightAt)) {
                    checker.analysisWarn(
                            (op == BabbleLexer.MOD ? "Modulo" : "Division")
                                    + " by zero: always throws java.lang.ArithmeticException",
                            ctx);
                }
                Type divRes = integralDivisionResult(left, right);
                NumericAndBitwiseBugChecker.checkConstantOverflow(checker, op, ctx, divRes);
                return divRes;
            case BabbleLexer.AMP:
            case BabbleLexer.PIPE:
            case BabbleLexer.CARET:
                if (left == Type.ERROR) {
                    return Type.ERROR;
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
                if (!bitInts || TypeChecker.isUnresolved(left) || TypeChecker.isUnresolved(right)) {
                    return Type.ERROR;
                }
                NumericAndBitwiseBugChecker.checkBitwiseAndXor(
                        checker, op, ctx, leftAt, left, rightAt, right);
                Type bitRes = integralDivisionResult(left, right);
                NumericAndBitwiseBugChecker.checkConstantOverflow(checker, op, ctx, bitRes);
                return bitRes;
            case BabbleLexer.SHL:
            case BabbleLexer.SHR:
            case BabbleLexer.USHR:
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
                if (!shiftInts
                        || TypeChecker.isUnresolved(left)
                        || TypeChecker.isUnresolved(right)) {
                    return Type.ERROR;
                }
                NumericAndBitwiseBugChecker.checkShift(
                        checker, ctx, operator, left, rightAt, right);
                Type shiftRes = integralUnaryResult(left);
                NumericAndBitwiseBugChecker.checkConstantOverflow(checker, op, ctx, shiftRes);
                return shiftRes;
            default:
                if (!comparable(left, right, checker.algebra)) {
                    if (left instanceof Type.Instance li
                            && right instanceof Type.Instance ri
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

    private void reportRangeArithmeticHint(
            String operator,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        String base =
                "Operator "
                        + operator
                        + ": "
                        + TypeDisplay.display(left)
                        + " and "
                        + TypeDisplay.display(right);
        String suggestion = buildRangeBoundSuggestion(operator, ctx, leftAt, rightAt);
        if (suggestion != null) {
            checker.warn(base + ". Parenthesize arithmetic range bounds: " + suggestion, ctx);
        } else {
            checker.warn(base + ". Parenthesize arithmetic range bounds", ctx);
        }
    }

    private static String buildRangeBoundSuggestion(
            String operator,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            ParserRuleContext rightAt) {
        if (rightAt instanceof BabbleParser.RangeExpressionContext r) {
            String leftBound =
                    "(" + leftAt.getText() + " " + operator + " " + r.left.getText() + ")";
            String rightBound = r.right.getText();
            if (ctx.getParent() instanceof BabbleParser.BinaryOpContext parent
                    && parent.left == ctx) {
                String pOp = parent.op.getText();
                if ("+".equals(pOp)
                        || "-".equals(pOp)
                        || "*".equals(pOp)
                        || "/".equals(pOp)
                        || "//".equals(pOp)
                        || "mod".equals(pOp)) {
                    rightBound = "(" + rightBound + " " + pOp + " " + parent.right.getText() + ")";
                }
            }
            return leftBound + r.op.getText() + rightBound;
        }
        if (leftAt instanceof BabbleParser.RangeExpressionContext r) {
            return r.left.getText()
                    + r.op.getText()
                    + "("
                    + r.right.getText()
                    + " "
                    + operator
                    + " "
                    + rightAt.getText()
                    + ")";
        }
        return null;
    }

    static boolean isLiteralZero(ParserRuleContext expr) {
        expr = ScopeAnalysis.unwrap(expr);
        while (expr instanceof BabbleParser.BlockExpressionContext b
                && b.block().expression().size() == 1) {
            expr = ScopeAnalysis.unwrap(b.block().expression(0));
        }
        if (expr instanceof BabbleParser.NegateContext neg) {
            return isLiteralZero(neg.operand);
        }
        if (expr instanceof BabbleParser.IntegerContext lit) {
            try {
                return Long.parseLong(lit.getText()) == 0L;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        if (expr instanceof BabbleParser.LongLiteralContext lit) {
            String text = lit.getText();
            try {
                return Long.parseLong(text.substring(0, text.length() - 1)) == 0L;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    static Type integralUnaryResult(Type operand) {
        List<Type> results = new ArrayList<>();
        for (Type l : Type.membersOf(operand)) {
            Type lu = Type.unrefined(l);
            boolean isLong =
                    lu == Type.LONG
                            || (lu instanceof Type.JavaInstance jl && jl.type() == Long.class);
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
        return type instanceof Type.JavaInstance ji && ji.type() == Boolean.class;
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
                                || (lu instanceof Type.JavaInstance jl && jl.type() == Long.class)
                                || (ru instanceof Type.JavaInstance jr && jr.type() == Long.class);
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
        int rl = Type.numericRank(l);
        int rr = Type.numericRank(r);
        if (rl < 0 || rr < 0) {
            return Type.DOUBLE;
        }
        int max = Math.max(rl, rr);
        return max <= 2 ? Type.INT : Type.numericOfRank(max);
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
        int rl = Type.numericRank(l);
        int rr = Type.numericRank(r);
        if (rl < 0 || rr < 0) {
            return Type.DOUBLE;
        }
        Type lu = Type.unrefined(l);
        Type ru = Type.unrefined(r);
        // float / {byte, short, int, float} (either side) stays float; everything else is double.
        boolean hasFloat = (lu == Type.FLOAT || ru == Type.FLOAT);
        boolean hasWide =
                (lu == Type.DOUBLE || ru == Type.DOUBLE || lu == Type.LONG || ru == Type.LONG);
        return hasFloat && !hasWide ? Type.FLOAT : Type.DOUBLE;
    }

    static Type negateResult(Type operand) {
        List<Type> results = new ArrayList<>();
        for (Type m : Type.membersOf(operand)) {
            int r = Type.numericRank(m);
            results.add(r < 0 ? Type.DOUBLE : (r <= 2 ? Type.INT : Type.unrefined(m)));
        }
        return Type.union(results);
    }

    static final EffectSet PURE_DET_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    false,
                    false,
                    true);
    static final EffectSet PURE_DET_NOTHROW_UNIQUE =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    false,
                    true,
                    true);

    private static final Type.TypeVar MOVE_TV = new Type.TypeVar(new Type.SymbolId("move"), "T", 0);
    private static final Type.TypeVar FREEZE_TV =
            new Type.TypeVar(new Type.SymbolId("freeze"), "T", 0);
    static final Type.Function MOVE_FUNCTION =
            new Type.Function(
                    List.of(MOVE_TV),
                    List.of(
                            new Type.Parameter(
                                    "value",
                                    MOVE_TV,
                                    false,
                                    false,
                                    false,
                                    org.babblelang.analysis.model.Capability.MUT_UNIQUE)),
                    MOVE_TV,
                    org.babblelang.analysis.model.Capability.MUT_UNIQUE,
                    PURE_DET_NOTHROW_UNIQUE,
                    Set.of(),
                    Set.of());
    static final Type.Function FREEZE_FUNCTION =
            new Type.Function(
                    List.of(FREEZE_TV),
                    List.of(
                            new Type.Parameter(
                                    "value",
                                    FREEZE_TV,
                                    false,
                                    false,
                                    false,
                                    org.babblelang.analysis.model.Capability.MUT_UNIQUE)),
                    FREEZE_TV,
                    org.babblelang.analysis.model.Capability.CONST_UNIQUE,
                    PURE_DET_NOTHROW_UNIQUE,
                    Set.of(),
                    Set.of());
    static final Type.Function DISCARD_FUNCTION =
            new Type.Function(
                    List.of(),
                    List.of(
                            new Type.Parameter(
                                    "value",
                                    Type.NULLABLE_ANY,
                                    false,
                                    false,
                                    false,
                                    org.babblelang.analysis.model.Capability.CONST_BORROWED)),
                    Type.NULL,
                    org.babblelang.analysis.model.Capability.CONST_SHARED,
                    PURE_DET_NOTHROW,
                    Set.of(),
                    Set.of());
    static final Type.Function IMPORT_FUNCTION =
            new Type.Function(List.of(new Type.Parameter("name", Type.STRING, false)), Type.ANY);
    static final Type STDOUT_TYPE = new Type.JavaInstance(java.io.PrintWriter.class);
    static final Type ARGS_TYPE = new Type.JavaInstance(java.util.List.class, List.of(Type.STRING));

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

    /** The lexer's token for an arithmetic or bitwise operator. */
    static int arithmeticToken(String operator) {
        return switch (operator) {
            case "+" -> BabbleLexer.PLUS;
            case "-" -> BabbleLexer.MINUS;
            case "*" -> BabbleLexer.MUL;
            case "/" -> BabbleLexer.DIV;
            case "//" -> BabbleLexer.FLOOR_DIV;
            case "mod" -> BabbleLexer.MOD;
            case "&" -> BabbleLexer.AMP;
            case "|" -> BabbleLexer.PIPE;
            case "^" -> BabbleLexer.CARET;
            case "<<" -> BabbleLexer.SHL;
            case ">>" -> BabbleLexer.SHR;
            case ">>>" -> BabbleLexer.USHR;
            default -> throw new IllegalArgumentException(operator);
        };
    }

    static boolean isNumber(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(OperatorTypes::isNumber);
        }
        return Type.isNumericScalar(type);
    }

    /** Whether an operand can be a number, reporting it when it can't. */
    boolean number(Type type, ParserRuleContext operand) {
        return number(type, operand.getText(), operand);
    }

    static boolean isNumeric(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(OperatorTypes::isNumeric);
        }
        return Type.isNumericScalar(type)
                || (type instanceof Type.JavaInstance instance
                        && Number.class.isAssignableFrom(instance.type()));
    }

    boolean number(Type type, String text, ParserRuleContext at) {
        if (TypeChecker.isUnresolved(type) || isNumeric(type)) {
            return true;
        }
        checker.warn("Not a number: " + text, at);
        return false;
    }

    static boolean isIntegral(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(OperatorTypes::isIntegral);
        }
        if (Type.isIntegralScalar(type)) {
            return true;
        }
        if (type instanceof Type.JavaInstance instance) {
            Class<?> c = instance.type();
            return c == Byte.class || c == Short.class || c == Integer.class || c == Long.class;
        }
        return false;
    }

    boolean integer(Type type, String text, ParserRuleContext at) {
        if (TypeChecker.isUnresolved(type) || isIntegral(type)) {
            return true;
        }
        checker.warn("Not an integer: " + text, at);
        return false;
    }

    /** {@code Operators.compare}: two numbers, or a Comparable and a value of its class. */
    static boolean comparable(Type left, Type right) {
        return comparable(left, right, null);
    }

    static boolean comparable(Type left, Type right, TypeAlgebra algebra) {
        if (TypeChecker.isUnresolved(left) || TypeChecker.isUnresolved(right)) {
            return true;
        }
        if (left instanceof Type.TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return comparable(tv.bound(), right, algebra);
        }
        if (right instanceof Type.TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return comparable(left, tv.bound(), algebra);
        }
        if (left instanceof Type.Union uLeft) {
            return uLeft.members().stream().allMatch(m -> comparable(m, right, algebra));
        }
        if (right instanceof Type.Union uRight) {
            return uRight.members().stream().allMatch(m -> comparable(left, m, algebra));
        }
        if (isNumeric(left) && isNumeric(right)) {
            return true;
        }
        if (left instanceof Type.Tuple lt && right instanceof Type.Tuple rt) {
            if (algebra != null) {
                if (!TuplePackAlgebra.isComparableTuple(algebra, lt)
                        || !TuplePackAlgebra.isComparableTuple(algebra, rt)) {
                    return false;
                }
            } else {
                for (Type.TupleElem e : lt.elements()) {
                    if (!comparable(e.type(), e.type(), null)) {
                        return false;
                    }
                }
                for (Type.TupleElem e : rt.elements()) {
                    if (!comparable(e.type(), e.type(), null)) {
                        return false;
                    }
                }
            }
            if (lt.isConcrete() && rt.isConcrete()) {
                int min = Math.min(lt.size(), rt.size());
                for (int i = 0; i < min; i++) {
                    if (!comparable(
                            lt.elements().get(i).type(), rt.elements().get(i).type(), algebra)) {
                        return false;
                    }
                }
            } else {
                int fixedMin = Math.min(lt.fixedPrefixCount(), rt.fixedPrefixCount());
                for (int i = 0; i < fixedMin; i++) {
                    if (!comparable(
                            lt.elements().get(i).type(), rt.elements().get(i).type(), algebra)) {
                        return false;
                    }
                }
                for (int i = fixedMin; i < lt.elements().size(); i++) {
                    Type ltElem = tupleElemUpperType(lt.elements().get(i));
                    for (int j = fixedMin; j < rt.elements().size(); j++) {
                        Type rtElem = tupleElemUpperType(rt.elements().get(j));
                        if (!comparable(ltElem, rtElem, algebra)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }
        if (left instanceof Type.Tuple || right instanceof Type.Tuple) {
            return false;
        }
        if (left instanceof Type.Instance li
                && right instanceof Type.Instance ri
                && li.descriptor().isEnum()
                && ri.descriptor().isEnum()) {
            return li.descriptor() == ri.descriptor();
        }
        Class<?> leftClass = JavaTypeBridge.javaClassOf(left);
        Class<?> rightClass = JavaTypeBridge.javaClassOf(right);
        return leftClass != null
                && rightClass != null
                && Comparable.class.isAssignableFrom(leftClass)
                && leftClass.isAssignableFrom(rightClass);
    }

    private static Type tupleElemUpperType(Type.TupleElem elem) {
        if (elem.spread() && elem.type() instanceof Type.TypeVar tv) {
            return tv.effectiveBound();
        }
        return elem.type();
    }

    /**
     * {@code a + b}, or {@code -a}, on an instance of a class or interface: typed as the call of
     * its operator method, {@code a.plus(b)} ({@code argument} null for {@code a.neg()}).
     */
    Type operatorCall(
            Type receiver,
            String method,
            ParserRuleContext argument,
            Type argumentType,
            ParserRuleContext at,
            String receiverText) {
        return checker.callSolver.operatorCall(
                receiver, method, argument, argumentType, at, receiverText);
    }

    // ---------------------------------------------------------------- EffectChecker bridge

    /** Whether a function type is one of the built-in functions'. */
    static boolean isBuiltinFunction(Type.Function fn) {
        return fn == MOVE_FUNCTION
                || fn == FREEZE_FUNCTION
                || fn == DISCARD_FUNCTION
                || fn == IMPORT_FUNCTION
                || BuiltinAxioms.current().isBuiltinFunction(fn);
    }
}
