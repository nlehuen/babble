package org.babblelang.engine.impl;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.function.BinaryOperator;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ast.AstExpr;
import org.babblelang.common.CallSite;
import org.babblelang.engine.impl.InterpreterAdTape.Cotangents;
import org.babblelang.engine.impl.InterpreterAdTape.Trace;
import org.babblelang.opt.hir.ad.HirAdScalarRules;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Calls;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Tuple;
import org.babblelang.runtime.tensor.Tensor;

/**
 * {@code std/autograd} in the reference interpreter ({@code BIP107}): {@code grad}, {@code vjp},
 * {@code jvp}, {@code checkpoint}, {@code customVjp}, {@code checkGrad} and the parameter-tree
 * functions, over the traces of {@link InterpreterAdTape}.
 */
final class InterpreterAutogradOps {
    private final ScriptRuntime rt;
    private final CallSite site;
    private final AutogradPlan plan;

    private InterpreterAutogradOps(ScriptRuntime rt, CallSite site, AutogradPlan plan) {
        this.rt = rt;
        this.site = site;
        this.plan = plan;
    }

    // ---------------------------------------------------------------- What the interpreter reports

    static Object binary(String op, Object a, Object b, Object result) {
        return InterpreterAdTape.isTracing() ? InterpreterAdRules.binary(op, a, b, result) : result;
    }

    static Object negate(Object x, Object result) {
        return InterpreterAdTape.isTracing()
                ? InterpreterAdRules.same(result, InterpreterAdRules.scale(x, -1.0))
                : result;
    }

    /** A conversion of {@code x} to {@code result}, which may be {@code x} itself. */
    static Object cast(Object x, Object result) {
        return x != result && InterpreterAdTape.isTracing()
                ? InterpreterAdRules.same(result, x)
                : result;
    }

    static Object javaCall(Method method, Object[] args, Object result) {
        if (!InterpreterAdTape.isTracing()
                || InterpreterAdTape.kindOf(result) == PrimitiveKind.NONE) {
            return result;
        }
        Class<?> owner = method.getDeclaringClass();
        if ((owner == Math.class || owner == StrictMath.class)
                && HirAdScalarRules.hasRule(method.getName())) {
            return InterpreterAdRules.mathCall(method.getName(), args, result);
        }
        InterpreterAdTape.rejectTracked(owner.getSimpleName() + "." + method.getName(), args);
        return result;
    }

    // ---------------------------------------------------------------- Calls

    static Object executeCall(Interpreter interp, AstExpr.Call ctx, AutogradPlan plan) {
        List<AstExpr.CallArg> callArgs = ctx.args();
        interp.eval(ctx.callee() instanceof AstExpr.Select sel ? sel.target() : ctx.callee());
        Object[] args = new Object[callArgs.size()];
        for (int i = 0; i < args.length; i++) {
            args[i] = interp.eval(callArgs.get(i).value());
        }
        return new InterpreterAutogradOps(interp.runtime, interp.callSite(ctx), plan)
                .execute(callArgs, args);
    }

    private Object execute(List<AstExpr.CallArg> callArgs, Object[] args) {
        return switch (plan.kind()) {
            case GRAD -> valueAndGrad(args[0], args[1]).get(1);
            case VALUE_AND_GRAD -> valueAndGrad(args[0], args[1]);
            case GRAD_HOF ->
                    (Callable) (rt, fnArgs, names, at) -> valueAndGrad(args[0], fnArgs[0]).get(1);
            case VALUE_AND_GRAD_HOF ->
                    (Callable) (rt, fnArgs, names, at) -> valueAndGrad(args[0], fnArgs[0]);
            case VJP -> {
                Reverse reverse = new Reverse(args[0], args[1]);
                Callable pullback = (rt, fnArgs, names, at) -> reverse.pull(fnArgs[0]);
                yield Tuple.of(new Object[] {reverse.output, pullback});
            }
            case JVP -> jvp(args[0], args[1], args[2]);
            // The reference engine keeps what the reverse pass needs instead
            case CHECKPOINT -> call(args[0], args[1]);
            case CUSTOM_VJP -> customVjp(args[0], args[1], args[2]);
            case CHECK_GRAD -> checkGrad(callArgs, args);
            case STOP_GRADIENT -> mapLeaves(InterpreterAdTape::fresh, args[0]);
            case TREE_ZEROS_LIKE -> mapLeaves(x -> InterpreterAdTape.constantLike(x, 0.0), args[0]);
            case TREE_ONES_LIKE -> mapLeaves(x -> InterpreterAdTape.constantLike(x, 1.0), args[0]);
            case TREE_SUM_SQ -> {
                Object[] total = {0.0};
                mapLeaves(
                        x -> {
                            total[0] = InterpreterAdRules.add(total[0], sumOfSquares(x));
                            return x;
                        },
                        args[0]);
                yield total[0];
            }
            case TREE_ADD -> zip(InterpreterAdRules::add, args[0], args[1]);
            case TREE_SUB -> zip(InterpreterAdRules::sub, args[0], args[1]);
            case TREE_MUL -> zip(InterpreterAdRules::mul, args[0], args[1]);
            case TREE_MAX -> zip((a, b) -> InterpreterAdRules.arith("MAX", a, b), args[0], args[1]);
            case TREE_SCALE -> mapLeaves(x -> InterpreterAdRules.times(x, args[1]), args[0]);
            case TREE_AXPBY ->
                    zip(
                            (a, b) ->
                                    InterpreterAdRules.add(
                                            InterpreterAdRules.times(a, args[1]),
                                            InterpreterAdRules.times(b, args[3])),
                            args[0],
                            args[2]);
            case TREE_EMA_SQ -> {
                Object rest = InterpreterAdRules.sub(1.0, args[1]);
                yield zip(
                        (v, g) ->
                                InterpreterAdRules.add(
                                        InterpreterAdRules.times(v, args[1]),
                                        InterpreterAdRules.times(
                                                InterpreterAdRules.mul(g, g), rest)),
                        args[0],
                        args[2]);
            }
            case TREE_ADAM_STEP -> map(leaf -> adamStep(leaf, args), args[0], args[2], args[3]);
            case TREE_CLAMP ->
                    mapLeaves(
                            x -> InterpreterAdRules.clamp(x, asDouble(args[1]), asDouble(args[2])),
                            args[0]);
            case TREE_MAP_LEAVES, TREE_ZIP_LEAVES_2, TREE_ZIP_LEAVES_3, TREE_ZIP_LEAVES_4 -> {
                int trees = args.length - 1;
                yield map(
                        leaf -> {
                            Object out = call(args[trees], leaf);
                            if (out instanceof Tensor t) {
                                InterpreterAdTrees.requireSameShape((Tensor) leaf[0], t);
                            }
                            return out;
                        },
                        java.util.Arrays.copyOf(args, trees));
            }
            case SPECIALIZED_TREE_CALL ->
                    throw new IllegalStateException("Handled directly by Interpreter.evalCall");
        };
    }

    private Object call(Object fn, Object... args) {
        return Calls.callable(fn, site).call(rt, args, null, site);
    }

    private static double asDouble(Object number) {
        return ((Number) number).doubleValue();
    }

    // ---------------------------------------------------------------- Parameter trees

    private Object map(InterpreterAdTrees.LeafMapper mapper, Object... trees) {
        return InterpreterAdTrees.map(plan.paramTree(), rt, mapper, trees);
    }

    private Object mapLeaves(UnaryOperator<Object> f, Object tree) {
        return map(leaf -> f.apply(leaf[0]), tree);
    }

    private Object zip(BinaryOperator<Object> f, Object a, Object b) {
        return map(leaf -> f.apply(leaf[0], leaf[1]), a, b);
    }

    private static Object sumOfSquares(Object x) {
        Object wide = InterpreterAdRules.asDouble(x);
        Object square = InterpreterAdRules.mul(wide, wide);
        return square instanceof Tensor t ? InterpreterAdRules.total(t) : square;
    }

    /** {@code p * pScale + stepScale * m / (sqrt(v) * invBc2Sqrt + eps)}. */
    private static Object adamStep(Object[] leaf, Object[] args) {
        Object root = InterpreterAdRules.sqrt(leaf[2]);
        Object bottom =
                InterpreterAdRules.plus(InterpreterAdRules.times(root, args[5]), asDouble(args[6]));
        Object step = InterpreterAdRules.times(InterpreterAdRules.div(leaf[1], bottom), args[4]);
        return InterpreterAdTape.conform(
                InterpreterAdRules.add(InterpreterAdRules.times(leaf[0], args[1]), step), leaf[0]);
    }

    // ---------------------------------------------------------------- Reverse mode

    /** A call of {@code fn}, kept to be run backwards. */
    private final class Reverse {
        final Trace trace = new Trace(false);
        final Object input;
        final Object output;

        Reverse(Object fn, Object x) {
            input = InterpreterAdTape.with(trace, () -> mapLeaves(trace::seed, x));
            output = InterpreterAdTape.with(trace, () -> call(fn, input));
        }

        /** The gradient of the input for the cotangent {@code dy} of the output. */
        Object pull(Object dy) {
            Cotangents cotangents = trace.newCotangents();
            addTree(plan.outputTree(), output, dy, trace, cotangents);
            trace.runBackward(cotangents);
            return gather(plan.paramTree(), input, trace, cotangents);
        }
    }

    private void addTree(
            ParamTreeNode node, Object tree, Object delta, Trace trace, Cotangents cotangents) {
        mapIn(
                trace,
                node,
                leaf -> {
                    int at = trace.nodeOf(leaf[0]);
                    if (at >= 0) {
                        cotangents.add(at, leaf[1]);
                    }
                    return leaf[0];
                },
                tree,
                delta);
    }

    private Object gather(ParamTreeNode node, Object tree, Trace trace, Cotangents cotangents) {
        return mapIn(
                trace,
                node,
                leaf -> {
                    Object g = cotangents.get(trace.nodeOf(leaf[0]));
                    return g != null ? g : InterpreterAdTape.constantLike(leaf[0], 0.0);
                },
                tree);
    }

    /** Maps trees whose arrays may hold values that only {@code trace} knows. */
    private Object mapIn(
            Trace trace,
            ParamTreeNode node,
            InterpreterAdTrees.LeafMapper mapper,
            Object... trees) {
        return InterpreterAdTape.with(trace, () -> InterpreterAdTrees.map(node, rt, mapper, trees));
    }

    private Tuple valueAndGrad(Object fn, Object x) {
        Reverse reverse = new Reverse(fn, x);
        Object seed = InterpreterAdTape.constantLike(reverse.output, 1.0);
        return Tuple.of(new Object[] {reverse.output, reverse.pull(seed)});
    }

    // ---------------------------------------------------------------- Forward mode

    private Object jvp(Object fn, Object x, Object dx) {
        Trace trace = new Trace(true);
        Object input = InterpreterAdTape.with(trace, () -> zip(trace::seed, x, dx));
        Object y = InterpreterAdTape.with(trace, () -> call(fn, input));
        Object dy = mapIn(trace, plan.outputTree(), leaf -> trace.tangentOf(leaf[0]), y);
        return Tuple.of(new Object[] {y, dy});
    }

    // ---------------------------------------------------------------- Custom reverse passes

    private Object customVjp(Object x, Object forward, Object backward) {
        Trace trace = InterpreterAdTape.innermostReverse();
        Tuple result = (Tuple) InterpreterAdTape.without(trace, () -> call(forward, x));
        return withPullback(trace, x, result.get(0), dy -> call(backward, result.get(1), dy));
    }

    /** Makes {@code y} depend on {@code x} in {@code trace}, if any, through {@code pullback}. */
    private Object withPullback(Trace trace, Object x, Object y, UnaryOperator<Object> pullback) {
        boolean[] active = {false};
        mapLeaves(
                leaf -> {
                    active[0] |= trace != null && trace.tracks(leaf);
                    return leaf;
                },
                x);
        if (!active[0]) {
            return y;
        }
        int first = trace.nodeCount();
        Object output =
                InterpreterAdTrees.map(plan.outputTree(), rt, leaf -> trace.seed(leaf[0]), y);
        int end = trace.nodeCount();
        trace.addStep(
                -1,
                (unused, cotangents) -> {
                    if (cotangents.anyBetween(first, end)) {
                        Object dy = gather(plan.outputTree(), output, trace, cotangents);
                        addTree(plan.paramTree(), x, pullback.apply(dy), trace, cotangents);
                    }
                });
        return output;
    }

    // ---------------------------------------------------------------- checkGrad

    /** Compares the gradient with central finite differences. */
    private Object checkGrad(List<AstExpr.CallArg> callArgs, Object[] args) {
        double[] options = {1.0e-3, 1.0e-2, 1.0e-3};
        List<String> names = Arrays.asList("eps", "rtol", "atol");
        for (int i = 2; i < args.length; i++) {
            int named = names.indexOf(callArgs.get(i).label());
            options[named >= 0 ? named : i - 2] = asDouble(args[i]);
        }
        double eps = options[0];
        if (!(eps > 0.0)) {
            throw new BabbleException("checkGrad requires eps > 0");
        }
        return InterpreterAdTape.untraced(() -> {
            ParamTreeNode tree = plan.paramTree();
            double[] grad =
                    InterpreterAdTrees.flatten(tree, rt, valueAndGrad(args[0], args[1]).get(1));
            for (int i = 0; i < grad.length; i++) {
                Object above = InterpreterAdTrees.perturb(tree, rt, args[1], i, eps);
                Object below = InterpreterAdTrees.perturb(tree, rt, args[1], i, -eps);
                // What was added after rounding, which matters for 16-bit types
                double span =
                        InterpreterAdTrees.flatten(tree, rt, above)[i]
                                - InterpreterAdTrees.flatten(tree, rt, below)[i];
                double rise = loss(args[0], above) - loss(args[0], below);
                double slope = span != 0.0 ? rise / span : 0.0;
                double tolerance =
                        options[2] + options[1] * Math.max(Math.abs(grad[i]), Math.abs(slope));
                if (!(Math.abs(grad[i] - slope) <= tolerance)) {
                    return false;
                }
            }
            return true;
        });
    }

    private double loss(Object fn, Object x) {
        Object y = call(fn, x);
        return InterpreterAdTape.toDouble(y instanceof Tensor t ? t.item() : y);
    }
}
