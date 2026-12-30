package org.babblelang.engine.impl;

import java.util.Locale;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.JavaCallTargetResolver;
import org.babblelang.ast.AstExpr;
import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.ArraySupport;
import org.babblelang.runtime.jvm.Calls;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Values;

/**
 * Interpreter execution helpers for {@code array of T} creation ({@code SIZE}, {@code OF}, {@code
 * FROM}, {@code SIZE_INIT}, {@code SIZE_FN}) ({@code BIP020-I3}, {@code BIP077-D6}).
 */
final class InterpreterArrayOps {
    private InterpreterArrayOps() {}

    static final Object NOT_HANDLED = new Object();

    static Object tryExecuteSpecialCall(
            Interpreter interp, AstExpr.Call ctx, ScopeAnalysis scopes, ScriptRuntime runtime) {
        if (scopes.lowering().isListInitFnCall(ctx)) {
            interp.eval(ctx.callee());
            Object[] args = interp.arguments(ctx);
            interp.setLast(ctx);
            int len = ((Number) args[0]).intValue();
            org.babblelang.runtime.jvm.Callable fn = Calls.callable(args[1], interp.callSite(ctx));
            return org.babblelang.runtime.jvm.CoreCollections.listTabulate(
                    len, fn, runtime, interp.callSite(ctx));
        }
        LoweringTargets.ArrayCreationTarget arrCreate = scopes.lowering().arrayCreationTarget(ctx);
        if (arrCreate != null) {
            Object[] args;
            if (arrCreate.kind() == LoweringTargets.ArrayCreationKind.FROM
                    && ctx.args().isEmpty()) {
                AstExpr.Select selector = (AstExpr.Select) ctx.callee();
                args = new Object[] {interp.eval(selector.target())};
            } else {
                args = interp.arguments(ctx);
            }
            interp.setLast(ctx);
            CallSite site =
                    arrCreate.kind() == LoweringTargets.ArrayCreationKind.SIZE_FN
                            ? interp.callSite(ctx)
                            : null;
            return executeCreate(arrCreate, args, site, runtime);
        }
        return NOT_HANDLED;
    }

    /** A call of an array method in a function that is being differentiated. */
    static Object traceCall(
            Interpreter interp, AstExpr.Call ctx, ScopeAnalysis scopes, ScriptRuntime runtime) {
        LoweringTargets.ArrayOpTarget op = scopes.lowering().arrayOpTarget(ctx);
        if (op == null) {
            return NOT_HANDLED;
        }
        AstExpr.Select selector = (AstExpr.Select) ctx.callee();
        Object receiver = interp.eval(selector.target());
        interp.setLast(selector);
        Object method = Members.select(receiver, selector.member(), selector.member());
        Object[] args = interp.arguments(ctx);
        interp.setLast(ctx);
        Object traced = traceOp(op.kind(), Values.unwrap(receiver), args);
        if (traced != NOT_HANDLED) {
            return traced;
        }
        CallSite site = interp.callSite(ctx);
        return Calls.callable(method, site).call(runtime, args, null, site);
    }

    /**
     * The tracked result of {@code receiver?.m(args)} in a function that is being differentiated,
     * or {@link #NOT_HANDLED} when the method has to run as usual.
     */
    static Object traceSafeCall(AstExpr.Call ctx, String name, Object receiver, Object[] args) {
        Object array = Values.unwrap(receiver);
        if (!InterpreterAdTape.isTracing() || !array.getClass().isArray()) {
            return NOT_HANDLED;
        }
        // Only the member and the shape of the call pick the operation, not the element type.
        JavaCallTargetResolver.ResolvedArrayOp op =
                JavaCallTargetResolver.resolveArrayOp(
                        new Type.Array(Type.DOUBLE),
                        false,
                        name,
                        false,
                        ctx.args().stream().anyMatch(arg -> arg.label() != null),
                        args.length);
        if (op != null) {
            return traceOp(op.target().kind(), array, args);
        }
        InterpreterAdTape.rejectTracked("an operation on arrays or slices", array);
        InterpreterAdTape.rejectTracked("an operation on arrays or slices", args);
        return NOT_HANDLED;
    }

    private static Object traceOp(LoweringTargets.ArrayOpKind kind, Object array, Object[] args) {
        if (kind == LoweringTargets.ArrayOpKind.GET) {
            return InterpreterAdTape.arrayGet(array, ((Number) args[0]).intValue());
        }
        if (kind == LoweringTargets.ArrayOpKind.SET) {
            InterpreterAdTape.arrayPut(array, ((Number) args[0]).intValue(), args[1]);
        } else if (!kind.isQuery()) {
            String operation = "array operation " + kind.name().toLowerCase(Locale.ROOT);
            InterpreterAdTape.rejectTracked(operation, array);
            InterpreterAdTape.rejectTracked(operation, args);
        }
        return NOT_HANDLED;
    }

    static Object executeCreate(
            LoweringTargets.ArrayCreationTarget arrCreate,
            Object[] args,
            CallSite site,
            ScriptRuntime runtime) {
        Object created = create(arrCreate, args, site, runtime);
        if (InterpreterAdTape.isTracing()) {
            if (arrCreate.kind() == LoweringTargets.ArrayCreationKind.OF) {
                for (int i = 0; i < args.length; i++) {
                    InterpreterAdTape.arrayPut(created, i, args[i]);
                }
            } else {
                InterpreterAdTape.rejectTracked("the creation of an array", args);
            }
        }
        return created;
    }

    private static Object create(
            LoweringTargets.ArrayCreationTarget arrCreate,
            Object[] args,
            CallSite site,
            ScriptRuntime runtime) {
        return switch (arrCreate.kind()) {
            case SIZE -> newTypedArray(arrCreate, ((Number) args[0]).intValue());
            case OF ->
                    arrCreate.babbleTypeId() != null
                            ? ArraySupport.ofBabble(
                                    arrCreate.babbleTypeId(),
                                    arrCreate.babbleDisplayName(),
                                    arrCreate.babbleConformIds(),
                                    arrCreate.nestedDims(),
                                    args)
                            : ArraySupport.of(arrCreate.componentClass(), args, runtime);
            case FROM ->
                    arrCreate.babbleTypeId() != null
                            ? ArraySupport.fromBabble(
                                    arrCreate.babbleTypeId(),
                                    arrCreate.babbleDisplayName(),
                                    arrCreate.babbleConformIds(),
                                    arrCreate.nestedDims(),
                                    args[0],
                                    runtime)
                            : ArraySupport.from(arrCreate.componentClass(), args[0], runtime);
            case SIZE_INIT -> {
                int len = ((Number) args[0]).intValue();
                Object arr = newTypedArray(arrCreate, len);
                ArraySupport.fillRangeAny(arr, 0, len, args[1], runtime);
                yield arr;
            }
            case SIZE_FN -> {
                int len = ((Number) args[0]).intValue();
                var initFn = Calls.callable(args[1], site);
                Object arr = newTypedArray(arrCreate, len);
                for (int i = 0; i < len; i++) {
                    Object v = initFn.call(runtime, new Object[] {i}, null, site);
                    ArraySupport.set(arr, i, v, runtime);
                    InterpreterAdTape.arrayPut(arr, i, v);
                }
                yield arr;
            }
        };
    }

    private static Object newTypedArray(LoweringTargets.ArrayCreationTarget arrCreate, int len) {
        if (arrCreate.babbleTypeId() != null) {
            return ArraySupport.newBabbleArray(
                    arrCreate.babbleTypeId(),
                    arrCreate.babbleDisplayName(),
                    arrCreate.babbleConformIds(),
                    arrCreate.nestedDims(),
                    len);
        }
        if (arrCreate.elemKind() == PrimitiveKind.FLOAT16) {
            return ArraySupport.newFloat16Array(len);
        }
        if (arrCreate.elemKind() == PrimitiveKind.BFLOAT16) {
            return ArraySupport.newBFloat16Array(len);
        }
        return ArraySupport.newArray(arrCreate.componentClass(), len);
    }

    /** Element read for {@code recv.at(idx...) op= rhs} ({@code BIP077-D4}, {@code BIP108}). */
    static Object atGet(Object target, int idx, ScriptRuntime runtime) {
        Object unwrapped = org.babblelang.runtime.jvm.Values.unwrap(target);
        if (unwrapped instanceof org.babblelang.runtime.jvm.Slice sl) {
            return sl.get(idx);
        }
        Object viewed = org.babblelang.runtime.jvm.Faces.face(unwrapped);
        if (viewed instanceof java.util.List<?> list) {
            return org.babblelang.runtime.jvm.Values.fromJava(list.get(idx));
        }
        return InterpreterAdTape.arrayGet(unwrapped, idx);
    }

    static Object atGetMulti(Object target, int[] indices, ScriptRuntime runtime) {
        return indices.length != 1 || isNdSeq(target)
                ? org.babblelang.runtime.jvm.NdSeqRuntime.at(target, indices)
                : atGet(target, indices[0], runtime);
    }

    static boolean isNdSeq(Object target) {
        Object raw = org.babblelang.runtime.jvm.Values.unwrap(target);
        return raw instanceof org.babblelang.runtime.jvm.NdArray
                || raw instanceof org.babblelang.runtime.jvm.NdSlice;
    }

    /**
     * Element write for {@code recv.at(idx...) =/op= rhs} ({@code BIP077-D4}, {@code BIP108});
     * returns {@code val}.
     */
    @SuppressWarnings("unchecked")
    static Object atSet(Object target, int idx, Object value, ScriptRuntime runtime) {
        Object unwrapped = org.babblelang.runtime.jvm.Values.unwrap(target);
        if (unwrapped instanceof org.babblelang.runtime.jvm.Slice sl) {
            sl.set(idx, value);
            return value;
        }
        Object viewed = org.babblelang.runtime.jvm.Faces.face(unwrapped);
        if (viewed instanceof java.util.List<?> list) {
            ((java.util.List<Object>) list).set(idx, value);
            return value;
        }
        InterpreterAdTape.arrayPut(unwrapped, idx, value);
        ArraySupport.set(unwrapped, idx, value, runtime);
        return value;
    }

    static Object atSetMulti(Object target, int[] indices, Object value, ScriptRuntime runtime) {
        if (indices.length == 1 && !isNdSeq(target)) {
            return atSet(target, indices[0], value, runtime);
        }
        InterpreterAdTape.rejectTracked("an operation on arrays or slices", value);
        org.babblelang.runtime.jvm.NdSeqRuntime.set(target, indices, value);
        return value;
    }
}
