package org.babblelang.engine.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.engine.impl.InterpreterAdTape.Edge;
import org.babblelang.runtime.jvm.Tuple;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorRuntimeBridge;

/**
 * Derivative rules of the reference interpreter ({@code BIP107}).
 *
 * <p>Every method that returns a tensor or a scalar records itself, so rules built from them can be
 * differentiated again. Operations that only move, copy or drop elements share one rule: {@link
 * #select} and {@link #accumulate}, each the transpose of the other, applied to the positions that
 * the operation itself gives when it runs on a tensor of positions.
 */
final class InterpreterAdRules {
    private static final double GELU_K = 0.7978845608028654; // sqrt(2 / pi)
    private static final double GELU_C = 0.044715;

    private InterpreterAdRules() {}

    // ---------------------------------------------------------------- Arithmetic

    /** {@code a op b} for two scalars, or two tensors of the same shape. */
    static Object arith(String op, Object a, Object b) {
        return binary(op, a, b, rawArith(op, a, b));
    }

    private static Object rawArith(String op, Object a, Object b) {
        if (a instanceof Tensor ta) {
            return TensorRuntimeBridge.binary(ta, (Tensor) b, op, null, null, false);
        }
        double x = InterpreterAdTape.toDouble(a);
        double y = InterpreterAdTape.toDouble(b);
        double z =
                switch (op) {
                    case "ADD" -> x + y;
                    case "SUB" -> x - y;
                    case "MUL" -> x * y;
                    case "DIV" -> x / y;
                    default -> Math.max(x, y);
                };
        PrimitiveKind ka = InterpreterAdTape.kindOf(a);
        PrimitiveKind kb = InterpreterAdTape.kindOf(b);
        // An integer factor takes the type of the other one
        return InterpreterAdTape.scalar(
                z, kb == PrimitiveKind.NONE ? ka : PrimitiveKind.binaryPromote(ka, kb));
    }

    static Object add(Object a, Object b) {
        return arith("ADD", a, b);
    }

    static Object sub(Object a, Object b) {
        return arith("SUB", a, b);
    }

    static Object mul(Object a, Object b) {
        return arith("MUL", a, b);
    }

    static Object div(Object a, Object b) {
        return arith("DIV", a, b);
    }

    static Object neg(Object x) {
        return scale(x, -1.0);
    }

    /** {@code c * x}. */
    static Object scale(Object x, double c) {
        Object raw =
                x instanceof Tensor t
                        ? TensorRuntimeBridge.binaryScalar(t, scalarLike(t, c), "MUL", false, false)
                        : InterpreterAdTape.scalar(
                                InterpreterAdTape.toDouble(x) * c, InterpreterAdTape.kindOf(x));
        return InterpreterAdTape.record(
                raw, new Edge(x, (y, d) -> scale(d, c), (y, g) -> scale(g, c)));
    }

    /** {@code x * s} for a scalar {@code s}. */
    static Object times(Object x, Object s) {
        if (!InterpreterAdTape.isTracked(s)) {
            return scale(x, ((Number) s).doubleValue());
        }
        return x instanceof Tensor t
                ? mul(t, full(s, t.dtype(), t.shape()))
                : InterpreterAdTape.conform(mul(x, s), x);
    }

    /** {@code x + c}. */
    static Object plus(Object x, double c) {
        Object raw =
                x instanceof Tensor t
                        ? TensorRuntimeBridge.binaryScalar(t, scalarLike(t, c), "ADD", false, false)
                        : InterpreterAdTape.scalar(
                                InterpreterAdTape.toDouble(x) + c, InterpreterAdTape.kindOf(x));
        return same(raw, x);
    }

    private static Object oneMinus(Object x) {
        return plus(neg(x), 1.0);
    }

    private static Object scalarLike(Tensor t, double c) {
        return InterpreterAdTape.scalar(c, InterpreterAdTape.elementKind(t));
    }

    /** {@code raw}, whose derivative is that of {@code x}, up to a change of type. */
    static Object same(Object raw, Object x) {
        return InterpreterAdTape.record(raw, new Edge(x, (y, d) -> d, (y, g) -> g));
    }

    /** {@code raw}, computed from {@code x} with slope {@code slope(y)}. */
    private static Object chain(Object raw, Object x, Function<Object, Object> slope) {
        return InterpreterAdTape.record(raw, slopeEdge(x, slope));
    }

    private static Edge slopeEdge(Object x, Function<Object, Object> slope) {
        return new Edge(x, (y, d) -> mul(d, slope.apply(y)), (y, g) -> mul(g, slope.apply(y)));
    }

    /** Records {@code raw = a op b} for two scalars, or two tensors of the same shape. */
    static Object binary(String op, Object a, Object b, Object raw) {
        return switch (op) {
            case "ADD" -> InterpreterAdTape.record(raw, identityEdge(a), identityEdge(b));
            case "SUB" ->
                    InterpreterAdTape.record(
                            raw, identityEdge(a), new Edge(b, (y, d) -> neg(d), (y, g) -> neg(g)));
            case "MUL" -> InterpreterAdTape.record(raw, slopeEdge(a, y -> b), slopeEdge(b, y -> a));
            case "DIV" ->
                    InterpreterAdTape.record(
                            raw,
                            new Edge(a, (y, d) -> div(d, b), (y, g) -> div(g, b)),
                            new Edge(
                                    b,
                                    (y, d) -> neg(div(mul(d, a), mul(b, b))),
                                    (y, g) -> neg(div(mul(g, a), mul(b, b)))));
            case "REM" ->
                    InterpreterAdTape.record(
                            raw, identityEdge(a), slopeEdge(b, y -> div(sub(y, a), b)));
            case "POW" ->
                    InterpreterAdTape.record(
                            raw,
                            slopeEdge(a, y -> mul(b, arith("POW", a, plus(b, -1.0)))),
                            slopeEdge(b, y -> mul(y, logOrZero(a))));
            case "MAX", "MIN" -> {
                Object weight = leftWeight("MAX".equals(op) ? 1 : -1, a, b);
                yield InterpreterAdTape.record(
                        raw, slopeEdge(a, y -> weight), slopeEdge(b, y -> oneMinus(weight)));
            }
            default -> raw;
        };
    }

    private static Edge identityEdge(Object x) {
        return new Edge(x, (y, d) -> d, (y, g) -> g);
    }

    /** {@code log(a)}, or 0 where {@code a <= 0}. */
    private static Object logOrZero(Object a) {
        if (a instanceof Tensor t) {
            Object positive = map(t, v -> v > 0.0 ? 1.0 : 0.0);
            Object safe = add(mul(t, positive), oneMinus(positive));
            return unary("LOG", safe);
        }
        return InterpreterAdTape.toDouble(a) > 0.0 ? math("log", a) : (Object) 0.0;
    }

    /** 1 where {@code a} is the larger (or smaller, for sign -1) operand, 0.5 for a tie, else 0. */
    private static Object leftWeight(int sign, Object a, Object b) {
        BinaryOperator<Double> weight = (x, y) -> (1.0 + sign * Math.signum(x - y)) / 2.0;
        if (a instanceof Tensor ta) {
            double[] x = ta.toDoubleArray();
            double[] y = ((Tensor) b).toDoubleArray();
            Arrays.setAll(x, i -> weight.apply(x[i], y[i]));
            return tensorOf(x, ta.dtype(), ta.shape());
        }
        return weight.apply(InterpreterAdTape.toDouble(a), InterpreterAdTape.toDouble(b));
    }

    // ---------------------------------------------------------------- Elementary functions

    /** {@code x} in double precision. */
    static Object asDouble(Object x) {
        return same(
                x instanceof Tensor t
                        ? t.cast(DType.DOUBLE)
                        : (Object) InterpreterAdTape.toDouble(x),
                x);
    }

    static Object sqrt(Object x) {
        return x instanceof Tensor ? unary("SQRT", x) : math("sqrt", asDouble(x));
    }

    /** {@code name(args)} in double precision, for slopes. */
    private static Object math(String name, Object... args) {
        double x = InterpreterAdTape.toDouble(args[0]);
        double raw =
                switch (name) {
                    case "sin" -> Math.sin(x);
                    case "cos" -> Math.cos(x);
                    case "sinh" -> Math.sinh(x);
                    case "cosh" -> Math.cosh(x);
                    case "log" -> Math.log(x);
                    case "sqrt" -> Math.sqrt(x);
                    default -> Math.pow(x, InterpreterAdTape.toDouble(args[1]));
                };
        return mathCall(name, args, raw);
    }

    /** Records {@code raw}, the result of the elementary function {@code name}. */
    static Object mathCall(String name, Object[] args, Object raw) {
        if (args.length == 1) {
            return chain(raw, args[0], y -> slope(name, asDouble(args[0]), asDouble(y)));
        }
        Edge[] edges = new Edge[args.length];
        for (int i = 0; i < args.length; i++) {
            int arg = i;
            edges[i] = slopeEdge(args[i], y -> partial(name, arg, args, asDouble(y)));
        }
        return InterpreterAdTape.record(raw, edges);
    }

    private static Object slope(String name, Object x, Object y) {
        return switch (name) {
            case "sin" -> math("cos", x);
            case "cos" -> neg(math("sin", x));
            case "tan" -> plus(mul(y, y), 1.0);
            case "asin" -> div(1.0, math("sqrt", oneMinus(mul(x, x))));
            case "acos" -> neg(div(1.0, math("sqrt", oneMinus(mul(x, x)))));
            case "atan" -> div(1.0, plus(mul(x, x), 1.0));
            case "sinh" -> math("cosh", x);
            case "cosh" -> math("sinh", x);
            case "tanh" -> oneMinus(mul(y, y));
            case "exp", "fastExp" -> y;
            case "expm1" -> plus(y, 1.0);
            case "log" -> div(1.0, x);
            case "log2" -> div(1.0, scale(x, Math.log(2.0)));
            case "log10" -> div(1.0, scale(x, Math.log(10.0)));
            case "log1p" -> div(1.0, plus(x, 1.0));
            case "sqrt" -> div(0.5, y);
            case "rsqrt" -> scale(mul(y, mul(y, y)), -0.5);
            case "cbrt" -> div(1.0, scale(mul(y, y), 3.0));
            case "abs" -> Math.signum(InterpreterAdTape.toDouble(x));
            case "toRadians" -> Math.toRadians(1.0);
            case "toDegrees" -> Math.toDegrees(1.0);
            // floor, ceil, rint, round, trunc and signum are piecewise constant
            default -> 0.0;
        };
    }

    /** The slope of a function of two or three arguments along argument {@code arg}. */
    private static Object partial(String name, int arg, Object[] args, Object y) {
        Object a = asDouble(args[0]);
        Object b = asDouble(args[1]);
        boolean first = arg == 0;
        return switch (name) {
            case "atan2" -> {
                Object square = add(mul(a, a), mul(b, b));
                yield first ? div(b, square) : neg(div(a, square));
            }
            case "hypot" ->
                    InterpreterAdTape.toDouble(y) == 0.0 ? (Object) 0.0 : div(first ? a : b, y);
            case "pow" -> first ? mul(b, math("pow", a, plus(b, -1.0))) : mul(y, logOrZero(a));
            case "max", "min" -> {
                Object weight = leftWeight("max".equals(name) ? 1 : -1, a, b);
                yield first ? weight : oneMinus(weight);
            }
            case "fma" -> arg == 2 ? (Object) 1.0 : first ? b : a;
            case "copySign" ->
                    first
                            ? Math.copySign(1.0, InterpreterAdTape.toDouble(a))
                                    * Math.copySign(1.0, InterpreterAdTape.toDouble(b))
                            : (Object) 0.0;
            // The second argument of scalb is an integer
            default -> Math.scalb(1.0, (int) InterpreterAdTape.toDouble(b));
        };
    }

    // ---------------------------------------------------------------- Tensors, elementwise

    static Object unary(String op, Object x) {
        return unary(op, (Tensor) x, TensorRuntimeBridge.unary((Tensor) x, op, false));
    }

    static Object unary(String op, Tensor x, Tensor raw) {
        return chain(raw, x, y -> unarySlope(op, x, y));
    }

    private static Object unarySlope(String op, Tensor x, Object y) {
        return switch (op) {
            case "NEG" -> InterpreterAdTape.constantLike(x, -1.0);
            case "EXP" -> y;
            case "LOG" -> div(InterpreterAdTape.constantLike(x, 1.0), x);
            case "SQRT" -> div(InterpreterAdTape.constantLike(x, 1.0), scale(y, 2.0));
            case "RSQRT" -> scale(mul(mul(y, y), y), -0.5);
            case "ABS" -> map(x, Math::signum);
            case "SIN" -> unary("COS", x);
            case "COS" -> neg(unary("SIN", x));
            case "TANH" -> oneMinus(mul(y, y));
            case "SIGMOID" -> mul(y, oneMinus(y));
            case "SILU" -> {
                Object s = unary("SIGMOID", x);
                yield mul(s, plus(mul(x, oneMinus(s)), 1.0));
            }
            default -> {
                // GELU: x * (1 + tanh(k * (x + c * x^3))) / 2
                Object square = mul(x, x);
                Object t = unary("TANH", scale(add(x, scale(mul(square, x), GELU_C)), GELU_K));
                Object dt =
                        mul(
                                oneMinus(mul(t, t)),
                                scale(plus(scale(square, 3.0 * GELU_C), 1.0), GELU_K));
                yield add(scale(plus(t, 1.0), 0.5), scale(mul(x, dt), 0.5));
            }
        };
    }

    // ---------------------------------------------------------------- Tensors, by position

    private static Tensor tensorOf(double[] values, DType dtype, int[] shape) {
        return Tensor.fromUnique(DType.DOUBLE, values, shape).cast(dtype);
    }

    /** A tensor of constants: {@code f} of each element of {@code x}. */
    private static Tensor map(Tensor x, java.util.function.DoubleUnaryOperator f) {
        return tensorOf(Arrays.stream(x.toDoubleArray()).map(f).toArray(), x.dtype(), x.shape());
    }

    private static int sizeOf(int[] shape) {
        return Arrays.stream(shape).reduce(1, (a, b) -> a * b);
    }

    /** The positions 0, 1, 2... of the elements of a tensor of the given shape. */
    private static Tensor positions(int... shape) {
        int[] all = new int[sizeOf(shape)];
        Arrays.setAll(all, i -> i);
        return Tensor.fromUnique(DType.INT, all, shape);
    }

    private static int[] ints(Tensor t) {
        return Arrays.stream(t.toDoubleArray()).mapToInt(v -> (int) v).toArray();
    }

    /** The tensor whose element {@code i} is element {@code from[i]} of {@code x}, or 0 for -1. */
    static Tensor select(Tensor x, int[] from, int[] shape) {
        double[] in = x.toDoubleArray();
        double[] out = new double[from.length];
        Arrays.setAll(out, i -> from[i] < 0 ? 0.0 : in[from[i]]);
        return moved(x, from, tensorOf(out, x.dtype(), shape));
    }

    /** Records {@code raw = select(x, from, raw.shape())}. */
    private static Tensor moved(Tensor x, int[] from, Tensor raw) {
        return (Tensor)
                InterpreterAdTape.record(
                        raw,
                        InterpreterAdTape.edge(
                                x,
                                d -> select(d, from, raw.shape()),
                                g -> accumulate(g, from, x.shape())));
    }

    /** The transpose of {@link #select}: adds element {@code i} of {@code x} to {@code to[i]}. */
    static Tensor accumulate(Tensor x, int[] to, int[] shape) {
        double[] in = x.toDoubleArray();
        double[] out = new double[sizeOf(shape)];
        for (int i = 0; i < to.length; i++) {
            if (to[i] >= 0) {
                out[to[i]] += in[i];
            }
        }
        return (Tensor)
                InterpreterAdTape.record(
                        tensorOf(out, x.dtype(), shape),
                        InterpreterAdTape.edge(
                                x, d -> accumulate(d, to, shape), g -> select(g, to, x.shape())));
    }

    private static Tensor reshape(Tensor x, int... shape) {
        return select(x, ints(positions(shape)), shape);
    }

    /** {@code x} spread over {@code shape}; {@code axes} gives the axis of x for each, or -1. */
    private static Tensor broadcast(Tensor x, int[] axes, int[] shape) {
        return select(x, ints(positions(x.shape()).alignAxes(axes, shape)), shape);
    }

    /** The transpose of a broadcast from {@code shape}. */
    private static Tensor sumTo(Tensor x, int[] shape) {
        return Arrays.equals(x.shape(), shape)
                ? x
                : accumulate(x, ints(positions(shape).broadcast(x.shape())), shape);
    }

    /** The sum of the elements of {@code x}, as a scalar. */
    static Object total(Tensor x) {
        return item(accumulate(x, new int[(int) x.size()], new int[0]));
    }

    /** {@code x} with {@code delta} added to one element. */
    static Tensor nudged(Tensor x, int index, double delta) {
        double[] values = x.toDoubleArray();
        values[index] += delta;
        return tensorOf(values, x.dtype(), x.shape());
    }

    /** The only element of {@code x}, as a scalar. */
    static Object item(Tensor x) {
        return InterpreterAdTape.record(
                x.item(),
                new Edge(x, (y, d) -> item((Tensor) d), (y, g) -> full(g, x.dtype(), x.shape())));
    }

    /** A tensor filled with the scalar {@code s}. */
    static Tensor full(Object s, DType dtype, int[] shape) {
        double[] out = new double[sizeOf(shape)];
        Arrays.fill(out, InterpreterAdTape.toDouble(s));
        return (Tensor)
                InterpreterAdTape.record(
                        tensorOf(out, dtype, shape),
                        new Edge(s, (y, d) -> full(d, dtype, shape), (y, g) -> total((Tensor) g)));
    }

    // ---------------------------------------------------------------- Tensor calls

    /** Records {@code raw}, which {@code run} computed from {@code operands} for {@code plan}. */
    static Object tensorCall(
            TensorCallPlan plan, Object[] operands, Object raw, Function<Object[], Object> run) {
        if (Arrays.stream(operands).noneMatch(InterpreterAdTape::isTracked)) {
            // What is left may hide in a list or in an array
            InterpreterAdTape.rejectTracked("tensor operation " + plan.methodName(), operands);
            return raw;
        }
        Object x = operands[0];
        return switch (plan.kind()) {
            case OP_UNARY -> unary(plan.opDetail(), (Tensor) x, (Tensor) raw);
            case OP_BINARY -> binaryCall(plan, x, operands[1], (Tensor) raw);
            case OP_CAST -> same(raw, x);
            case OP_CLAMP ->
                    clamp(
                            x,
                            ((Number) operands[1]).doubleValue(),
                            ((Number) operands[2]).doubleValue());
            case OP_REDUCE -> reduce(plan, (Tensor) x, (Tensor) raw);
            case OP_TOPK -> topk((Tensor) x, plan.resolvedAxes()[0], (Tuple) raw);
            case OP_SCATTER_ADD -> {
                Tensor values = (Tensor) operands[3];
                int[] to =
                        ints(
                                positions(((Tensor) x).shape())
                                        .gather(plan.resolvedAxes()[0], (Tensor) operands[2]));
                yield InterpreterAdTape.record(
                        raw,
                        identityEdge(x),
                        InterpreterAdTape.edge(
                                values,
                                d -> accumulate(d, to, ((Tensor) x).shape()),
                                g -> select(g, to, values.shape())));
            }
            case OP_MATMUL, OP_MATMUL_ACCUM, OP_DOT, OP_DOT_SCALAR ->
                    same(raw, contraction((Tensor) x, (Tensor) operands[1], raw));
            case OP_MATMUL_INDEXED ->
                    matmulIndexed(
                            (Tensor) x, (Tensor) operands[1], (Tensor) operands[2], (Tensor) raw);
            case FACTORY_EINSUM ->
                    einsum(
                            plan.opDetail(),
                            Arrays.stream(operands)
                                    .filter(Tensor.class::isInstance)
                                    .toArray(Tensor[]::new),
                            (Tensor) raw);
            case OP_GET, OP_AT, OP_ITEM -> {
                Object[] probe = operands.clone();
                probe[0] = positions(((Tensor) x).shape());
                int from = (Integer) run.apply(probe);
                yield same(raw, item(select((Tensor) x, new int[] {from}, new int[0])));
            }
            case FACTORY_FULL -> same(raw, full(x, ((Tensor) raw).dtype(), ((Tensor) raw).shape()));
            case FACTORY_OF ->
                    plan.nestedOf()
                            ? movedCall(operands, (Tensor) raw, run)
                            : ofScalars(operands, (Tensor) raw);
            // The function that withDims calls has recorded its result
            case OP_SIGN, OP_WITH_DIMS -> raw;
            case OP_AS_SLICE,
                    OP_TO_ARRAY,
                    OP_TO_LIST,
                    OP_COPY_TO,
                    OP_COPY_TO_SLICE,
                    FACTORY_BUILDER,
                    BUILDER_SET,
                    BUILDER_FILL ->
                    throw InterpreterAdTape.unsupported("tensor operation " + plan.methodName());
            default ->
                    raw instanceof Tensor out && InterpreterAdTape.isDifferentiable(out)
                            ? movedCall(operands, out, run)
                            : raw;
        };
    }

    /**
     * Records an operation that moves elements. For each operand it runs again with positions in
     * place of that operand's elements and -1 in place of the others'.
     */
    private static Object movedCall(Object[] operands, Tensor raw, Function<Object[], Object> run) {
        List<Edge> edges = new ArrayList<>();
        for (int k = 0; k < operands.length; k++) {
            if (!InterpreterAdTape.isTracked(operands[k])) {
                continue;
            }
            Object[] probe = operands.clone();
            for (int i = 0; i < probe.length; i++) {
                if (probe[i] instanceof Tensor t && t.dtype().isFloating()) {
                    probe[i] =
                            i == k ? positions(t.shape()) : Tensor.full(DType.INT, -1, t.shape());
                }
            }
            Tensor x = (Tensor) operands[k];
            int[] from = ints((Tensor) run.apply(probe));
            edges.add(
                    InterpreterAdTape.edge(
                            x,
                            d -> select(d, from, raw.shape()),
                            g -> accumulate(g, from, x.shape())));
        }
        return InterpreterAdTape.record(raw, edges.toArray(Edge[]::new));
    }

    private static Object ofScalars(Object[] scalars, Tensor raw) {
        Edge[] edges = new Edge[scalars.length];
        for (int i = 0; i < scalars.length; i++) {
            int[] at = {i};
            edges[i] =
                    new Edge(
                            scalars[i],
                            (y, d) -> accumulate(full(d, raw.dtype(), new int[0]), at, raw.shape()),
                            (y, g) -> item(select((Tensor) g, at, new int[0])));
        }
        return InterpreterAdTape.record(raw, edges);
    }

    static Object binaryCall(TensorCallPlan plan, Object a, Object b, Tensor raw) {
        if (!InterpreterAdTape.isDifferentiable(raw)) {
            return raw;
        }
        return binary(
                plan.opDetail(),
                spread(a, plan.leftBroadcastMap(), raw),
                spread(b, plan.rightBroadcastMap(), raw),
                raw);
    }

    private static Tensor spread(Object x, int[] axes, Tensor like) {
        return x instanceof Tensor t
                ? broadcast(t, axes, like.shape())
                : full(x, like.dtype(), like.shape());
    }

    static Object clamp(Object x, double lo, double hi) {
        if (x instanceof Tensor t) {
            Tensor inside = map(t, v -> v >= lo && v <= hi ? 1.0 : 0.0);
            return chain(t.clamp(lo, hi), x, y -> inside);
        }
        double v = InterpreterAdTape.toDouble(x);
        double inside = v >= lo && v <= hi ? 1.0 : 0.0;
        return chain(
                InterpreterAdTape.scalar(
                        Math.max(lo, Math.min(hi, v)), InterpreterAdTape.kindOf(x)),
                x,
                y -> inside);
    }

    private static Object reduce(TensorCallPlan plan, Tensor x, Tensor raw) {
        int[] axes = plan.resolvedAxes();
        int[] kept = x.shape();
        if (axes.length == 0) {
            Arrays.fill(kept, 1);
        } else {
            for (int axis : axes) {
                kept[Math.floorMod(axis, kept.length)] = 1;
            }
        }
        int[] to = ints(positions(kept).broadcast(x.shape()));
        int groups = sizeOf(kept);
        return switch (plan.opDetail()) {
            case "SUM" -> same(raw, accumulate(x, to, raw.shape()));
            case "MEAN" ->
                    same(raw, scale(accumulate(x, to, raw.shape()), (double) groups / to.length));
            case "PROD" -> same(raw, product(x, to, raw));
            // MAX and MIN: elements that tie share the derivative. ARGMAX has none.
            default -> {
                double[] in = x.toDoubleArray();
                double[] best = raw.toDoubleArray();
                double[] ties = new double[groups];
                for (int i = 0; i < in.length; i++) {
                    ties[to[i]] += in[i] == best[to[i]] ? 1.0 : 0.0;
                }
                double[] share = new double[in.length];
                Arrays.setAll(share, i -> in[i] == best[to[i]] ? 1.0 / ties[to[i]] : 0.0);
                Object weight = tensorOf(share, x.dtype(), x.shape());
                yield same(raw, accumulate((Tensor) mul(x, weight), to, raw.shape()));
            }
        };
    }

    /** The product of the elements of each group, one factor at a time so that zeros are fine. */
    private static Tensor product(Tensor x, int[] to, Tensor raw) {
        int groups = (int) raw.size();
        int factors = groups == 0 ? 0 : to.length / groups;
        int[][] from = new int[factors][groups];
        int[] next = new int[groups];
        for (int i = 0; i < to.length; i++) {
            from[next[to[i]]++][to[i]] = i;
        }
        Object product = InterpreterAdTape.constantLike(raw, 1.0);
        for (int[] factor : from) {
            product = mul(product, select(x, factor, raw.shape()));
        }
        return (Tensor) product;
    }

    private static Tuple topk(Tensor x, int axis, Tuple raw) {
        Tensor values = (Tensor) raw.get(0);
        int[] shape = values.shape();
        int ax = Math.floorMod(axis, shape.length);
        int[] picked = ints((Tensor) raw.get(1));
        // Positions along the axis start from the first slice of x.
        int[] from = ints(positions(x.shape()).slice(ax, 0, shape[ax], 1));
        int[] rank = ints(alongAxis(shape, ax));
        int stride = 1;
        for (int i = ax + 1; i < shape.length; i++) {
            stride *= shape[i];
        }
        for (int i = 0; i < from.length; i++) {
            from[i] += (picked[i] - rank[i]) * stride;
        }
        return Tuple.of(new Object[] {moved(x, from, values), raw.get(1)});
    }

    /** The coordinate along {@code axis} of each element of a tensor of the given shape. */
    private static Tensor alongAxis(int[] shape, int axis) {
        int[] axes = new int[shape.length];
        Arrays.fill(axes, -1);
        axes[axis] = 0;
        return positions(shape[axis]).alignAxes(axes, shape);
    }

    // ---------------------------------------------------------------- Contractions

    private static Object contraction(Tensor a, Tensor b, Object raw) {
        Tensor left = a.rank() == 1 ? reshape(a, 1, a.dim(0)) : a;
        Tensor right = b.rank() == 1 ? reshape(b, b.dim(0), 1) : b;
        Tensor y = matmul(left, right);
        return raw instanceof Tensor t ? reshape(y, t.shape()) : item(y);
    }

    /** The product of matrices, or of stacks of matrices, that have at least two axes. */
    private static Tensor matmul(Tensor a, Tensor b) {
        return (Tensor)
                InterpreterAdTape.record(
                        a.matmul(b),
                        InterpreterAdTape.edge(
                                a,
                                d -> matmul(d, b),
                                g -> sumTo(matmul(g, transposed(b)), a.shape())),
                        InterpreterAdTape.edge(
                                b,
                                d -> matmul(a, d),
                                g -> sumTo(matmul(transposed(a), g), b.shape())));
    }

    private static Tensor transposed(Tensor x) {
        Tensor from = positions(x.shape()).transpose(-2, -1);
        return select(x, ints(from), from.shape());
    }

    /** Multiplies each vector of {@code x} by the matrix that {@code ids} picks for it. */
    private static Object matmulIndexed(Tensor weights, Tensor ids, Tensor x, Tensor raw) {
        String at = ids.rank() == 1 ? "p" : "tb";
        String vector = "k" + at.substring(at.length() - (x.rank() - 1));
        Tensor picked = positions(weights.shape()).gather(0, ids);
        Tensor matrices = select(weights, ints(picked), picked.shape());
        return einsum(at + "mk," + vector + "->m" + at, new Tensor[] {matrices, x}, raw);
    }

    /**
     * Records an einsum as the product of its operands, each spread over every index, summed over
     * the indices that the output leaves out.
     */
    private static Object einsum(String spec, Tensor[] operands, Tensor raw) {
        String[] sides = spec.replace(" ", "").split("->", -1);
        String[] terms = sides[0].split(",", -1);
        // Every index: the letters, then the axes that "..." stands for, counted from the right.
        List<Integer> labels = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        List<int[]> termLabels = new ArrayList<>();
        for (int k = 0; k < operands.length; k++) {
            int[] own = labelsOf(terms[k], operands[k].rank());
            termLabels.add(own);
            for (int i = 0; i < own.length; i++) {
                int at = labels.indexOf(own[i]);
                if (at < 0) {
                    labels.add(own[i]);
                    sizes.add(operands[k].dim(i));
                } else {
                    sizes.set(at, Math.max(sizes.get(at), operands[k].dim(i)));
                }
            }
        }
        int[] space = sizes.stream().mapToInt(Integer::intValue).toArray();
        Object product = null;
        for (int k = 0; k < operands.length; k++) {
            int[] from = spaceMap(termLabels.get(k), operands[k].shape(), labels, space);
            Object factor = select(operands[k], from, space);
            product = product == null ? factor : mul(product, factor);
        }
        int[] out = labelsOf(sides[1], raw.rank());
        return same(
                raw,
                accumulate(
                        (Tensor) product, spaceMap(out, raw.shape(), labels, space), raw.shape()));
    }

    /** A label for each axis: a letter, or a negative number for an axis of "...". */
    private static int[] labelsOf(String term, int rank) {
        int dots = term.indexOf("...");
        if (dots < 0) {
            return term.chars().toArray();
        }
        int batch = rank - (term.length() - 3);
        int[] out = new int[rank];
        for (int i = 0; i < rank; i++) {
            out[i] =
                    i < dots
                            ? term.charAt(i)
                            : i < dots + batch ? i - dots - batch : term.charAt(i - batch + 3);
        }
        return out;
    }

    /** For each point of the index space, the position of the element with those indices. */
    private static int[] spaceMap(int[] own, int[] shape, List<Integer> labels, int[] space) {
        int[] map = new int[sizeOf(space)];
        int stride = 1;
        for (int i = own.length - 1; i >= 0; i--) {
            if (shape[i] > 1) {
                int[] along = ints(alongAxis(space, labels.indexOf(own[i])));
                for (int p = 0; p < map.length; p++) {
                    map[p] += along[p] * stride;
                }
            }
            stride *= shape[i];
        }
        return map;
    }
}
