package org.babblelang.engine.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.runtime.jvm.ArraySupport;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.Slice;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorRuntimeBridge;

/**
 * Derivative traces of the reference interpreter ({@code BIP107}).
 *
 * <p>A trace knows the values that depend on its input by object identity: every tensor and every
 * boxed scalar that {@link #record} returns is a new object. So values keep their derivative
 * through variables, records, tuples, lists, calls and closures without help from the interpreter,
 * which only reports the operations that compute new numbers.
 *
 * <p>Derivative rules are written with operations that record themselves, and run in the traces
 * that enclose the one they serve. That gives derivatives of any order.
 */
final class InterpreterAdTape {

    private static final Trace[] NONE = {};
    private static final ScopedValue<Trace[]> ACTIVE = ScopedValue.newInstance();

    private InterpreterAdTape() {}

    /**
     * A linear map from a tangent of an input to its share of the output's tangent, or from the
     * output's cotangent to a share of the input's cotangent. {@code y} is the output.
     */
    @FunctionalInterface
    interface Linear {
        Object apply(Object y, Object v);
    }

    /** How the output of an operation depends on one input: forwards and backwards. */
    record Edge(Object input, Linear push, Linear pull) {}

    static Edge edge(Tensor input, UnaryOperator<Tensor> push, UnaryOperator<Tensor> pull) {
        return new Edge(input, (y, d) -> push.apply((Tensor) d), (y, g) -> pull.apply((Tensor) g));
    }

    /** An operation run again in reverse. It may read any cotangent when {@code node} is -1. */
    private record Step(int node, Backward rule) {}

    @FunctionalInterface
    interface Backward {
        void run(Object cotangent, Cotangents cotangents);
    }

    /** The cotangents of one reverse pass, by node. */
    static final class Cotangents {
        private final Object[] values;

        private Cotangents(int nodes) {
            values = new Object[nodes];
        }

        Object get(int node) {
            return values[node];
        }

        boolean anyBetween(int from, int to) {
            return Arrays.stream(values, from, to).anyMatch(java.util.Objects::nonNull);
        }

        void add(int node, Object delta) {
            values[node] =
                    values[node] == null
                            ? delta
                            : InterpreterAdRules.arith("ADD", values[node], delta);
        }
    }

    /** One {@code jvp} (forward) or {@code grad}/{@code vjp} (reverse) in progress. */
    static final class Trace {
        final boolean forward;
        private final IdentityHashMap<Object, Integer> nodes = new IdentityHashMap<>();
        private final List<Object> tangents = new ArrayList<>();
        private final List<Step> steps = new ArrayList<>();
        private final IdentityHashMap<Object, Object[]> arrays = new IdentityHashMap<>();

        Trace(boolean forward) {
            this.forward = forward;
        }

        boolean tracks(Object value) {
            return nodes.containsKey(value);
        }

        /** The node of {@code value}, or -1 when it doesn't depend on the input. */
        int nodeOf(Object value) {
            return nodes.getOrDefault(value, -1);
        }

        int nodeCount() {
            return tangents.size();
        }

        /** A copy of {@code value} that this trace tracks as an input. */
        Object seed(Object value) {
            return seed(value, null);
        }

        Object seed(Object value, Object tangent) {
            Object copy = alias(value);
            attach(copy, tangent);
            return copy;
        }

        /** Tracks {@code value}, with its tangent in a forward trace. */
        int attach(Object value, Object tangent) {
            int node = tangents.size();
            tangents.add(tangent);
            nodes.put(value, node);
            return node;
        }

        Object tangentOf(Object value) {
            int node = nodeOf(value);
            return node >= 0 ? tangents.get(node) : constantLike(value, 0.0);
        }

        void addStep(int node, Backward rule) {
            steps.add(new Step(node, rule));
        }

        Cotangents newCotangents() {
            return new Cotangents(tangents.size());
        }

        void runBackward(Cotangents cotangents) {
            for (Step step : steps.reversed()) {
                Object cotangent = step.node() < 0 ? null : cotangents.get(step.node());
                if (step.node() < 0 || cotangent != null) {
                    step.rule().run(cotangent, cotangents);
                }
            }
        }
    }

    static Trace[] active() {
        return ACTIVE.orElse(NONE);
    }

    static boolean isTracing() {
        return active().length > 0;
    }

    /** Whether any active trace tracks {@code value}. */
    static boolean isTracked(Object value) {
        return Arrays.stream(active()).anyMatch(t -> t.tracks(value));
    }

    static <T> T in(Trace[] traces, Supplier<T> body) {
        return ScopedValue.where(ACTIVE, traces).call(body::get);
    }

    static <T> T untraced(Supplier<T> body) {
        return in(NONE, body);
    }

    /** Runs {@code body} with {@code trace} inside the active ones. */
    static <T> T with(Trace trace, Supplier<T> body) {
        Trace[] outer = active();
        Trace[] all = Arrays.copyOf(outer, outer.length + 1);
        all[outer.length] = trace;
        return in(all, body);
    }

    /** Runs {@code body} with every active trace but {@code trace}. */
    static <T> T without(Trace trace, Supplier<T> body) {
        return in(Arrays.stream(active()).filter(t -> t != trace).toArray(Trace[]::new), body);
    }

    /** The innermost reverse trace, or null. */
    static Trace innermostReverse() {
        Trace[] traces = active();
        for (int i = traces.length - 1; i >= 0; i--) {
            if (!traces[i].forward) {
                return traces[i];
            }
        }
        return null;
    }

    /**
     * Returns a new object with the value of {@code raw}, tracked by each trace that tracks an
     * input of {@code edges}.
     */
    static Object record(Object raw, Edge... edges) {
        Trace[] traces = active();
        if (traces.length == 0 || !isDifferentiable(raw)) {
            return raw;
        }
        Object y = fresh(raw);
        for (int i = 0; i < traces.length; i++) {
            Trace trace = traces[i];
            List<Edge> live = Arrays.stream(edges).filter(e -> trace.tracks(e.input())).toList();
            if (live.isEmpty()) {
                continue;
            }
            if (trace.forward) {
                Object tangent =
                        in(
                                Arrays.copyOf(traces, i),
                                () ->
                                        live.stream()
                                                .map(e ->
                                                        e.push()
                                                                .apply(
                                                                        y,
                                                                        trace.tangentOf(e.input())))
                                                .reduce((a, b) ->
                                                        InterpreterAdRules.arith("ADD", a, b))
                                                .map(sum -> conform(sum, y))
                                                .orElseThrow());
                trace.attach(y, tangent);
            } else {
                int[] targets = live.stream().mapToInt(e -> trace.nodeOf(e.input())).toArray();
                trace.addStep(
                        trace.attach(y, null),
                        (g, cotangents) -> {
                            for (int k = 0; k < targets.length; k++) {
                                Edge e = live.get(k);
                                cotangents.add(
                                        targets[k], conform(e.pull().apply(y, g), e.input()));
                            }
                        });
            }
        }
        return y;
    }

    /**
     * The element of an array. An array of primitives keeps no boxes, so the traces remember those
     * that {@link #arrayPut} gave it.
     */
    static Object arrayGet(Object array, int index) {
        Object value = ArraySupport.get(array, index);
        return Arrays.stream(active())
                .map(t -> t.arrays.get(array))
                .filter(boxes -> boxes != null && value.equals(boxes[index]))
                .findFirst()
                .map(boxes -> boxes[index])
                .orElse(value);
    }

    static void arrayPut(Object array, int index, Object value) {
        boolean tracked = isTracked(value);
        for (Trace t : active()) {
            if (tracked) {
                t.arrays.computeIfAbsent(array, a -> new Object[ArraySupport.size(a)]);
            }
            Object[] boxes = t.arrays.get(array);
            if (boxes != null) {
                boxes[index] = value;
            }
        }
    }

    static Object arraySlice(Object array, int start) {
        Object out = ArraySupport.slice(array, start);
        if (isTracing()) {
            int n = ArraySupport.size(out);
            for (int i = 0; i < n; i++) {
                arrayPut(out, i, arrayGet(array, start + i));
            }
        }
        return out;
    }

    /** Reports that the derivative of {@code operation} is unknown if it uses a tracked value. */
    static void rejectTracked(String operation, Object... values) {
        if (isTracing() && Arrays.stream(values).anyMatch(InterpreterAdTape::containsTracked)) {
            throw unsupported(operation);
        }
    }

    /** The error of compiled code for an {@code operation} without a derivative rule. */
    static BabbleException unsupported(String operation) {
        return new BabbleException(
                "Cannot differentiate " + operation + " at line " + Interpreter.currentLine());
    }

    /** An array counts once a tracked value was written to it, as in compiled code. */
    private static boolean containsTracked(Object value) {
        return isTracked(value)
                || (value instanceof List<?> list
                        && list.stream().anyMatch(InterpreterAdTape::containsTracked))
                || (value instanceof Slice slice && containsTracked(slice.backing))
                || Arrays.stream(active()).anyMatch(t -> t.arrays.containsKey(value));
    }

    /** {@code v} with the element type of {@code like}. */
    static Object conform(Object v, Object like) {
        PrimitiveKind kind = elementKind(like);
        if (elementKind(v) == kind) {
            return v;
        }
        Object raw =
                v instanceof Tensor t ? t.cast(((Tensor) like).dtype()) : scalar(toDouble(v), kind);
        return InterpreterAdRules.same(raw, v);
    }

    /** A new object with the value of {@code v} that only the traces around {@code v} know. */
    static Object alias(Object v) {
        Object copy = fresh(v);
        for (Trace t : active()) {
            if (t.tracks(v)) {
                t.nodes.put(copy, t.nodes.get(v));
            }
        }
        return copy;
    }

    /** A new object with the value of {@code v}, which no trace tracks. */
    static Object fresh(Object v) {
        return v instanceof Tensor t ? t.shallowViewClone() : scalar(toDouble(v), kindOf(v));
    }

    /** Whether {@code v} is a floating-point scalar or tensor. */
    static boolean isDifferentiable(Object v) {
        return v instanceof Tensor t ? t.dtype().isFloating() : isFloatingScalar(v);
    }

    // ---------------------------------------------------------------- Numbers

    static boolean isFloatingScalar(Object v) {
        return kindOf(v) != PrimitiveKind.NONE;
    }

    /** The kind of a floating-point scalar, else {@code NONE}. */
    static PrimitiveKind kindOf(Object v) {
        return switch (v) {
            case Double _ -> PrimitiveKind.DOUBLE;
            case Float _ -> PrimitiveKind.FLOAT;
            case Float16 _ -> PrimitiveKind.FLOAT16;
            case BFloat16 _ -> PrimitiveKind.BFLOAT16;
            case null, default -> PrimitiveKind.NONE;
        };
    }

    static double toDouble(Object v) {
        return switch (v) {
            case Float16 h -> h.floatValue();
            case BFloat16 b -> b.floatValue();
            default -> ((Number) v).doubleValue();
        };
    }

    /** A new box. */
    static Object scalar(double v, PrimitiveKind kind) {
        return switch (kind) {
            case FLOAT -> (Object) (float) v;
            case FLOAT16 -> Float16.fromFloat((float) v);
            case BFLOAT16 -> BFloat16.fromFloat((float) v);
            default -> (Object) v;
        };
    }

    /** The kind of a tensor's elements, or of a scalar. */
    static PrimitiveKind elementKind(Object v) {
        return v instanceof Tensor t
                ? switch (t.dtype()) {
                    case DOUBLE -> PrimitiveKind.DOUBLE;
                    case FLOAT -> PrimitiveKind.FLOAT;
                    case FLOAT16 -> PrimitiveKind.FLOAT16;
                    case BFLOAT16 -> PrimitiveKind.BFLOAT16;
                    default -> PrimitiveKind.NONE;
                }
                : kindOf(v);
    }

    /** {@code c} in the shape and type of {@code v}. */
    static Object constantLike(Object v, double c) {
        Object s = scalar(c, elementKind(v));
        return v instanceof Tensor t
                ? TensorRuntimeBridge.full(t.dtype().babbleName(), s, t.shape())
                : s;
    }
}
