package org.babblelang.engine.impl;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.ArraySupport;
import org.babblelang.runtime.jvm.Calls;
import org.babblelang.runtime.jvm.ScriptRuntime;

/**
 * Interpreter execution helpers for {@code array of T} creation ({@code SIZE}, {@code OF}, {@code
 * FROM}, {@code SIZE_INIT}, {@code SIZE_FN}) ({@code BIP020-I3}, {@code BIP077-D6}).
 */
final class InterpreterArrayOps {
    private InterpreterArrayOps() {}

    static final Object NOT_HANDLED = new Object();

    static Object tryExecuteSpecialCall(
            Interpreter interp,
            org.babblelang.parser.BabbleParser.CallContext ctx,
            org.babblelang.analysis.ScopeAnalysis scopes,
            ScriptRuntime runtime) {
        if (scopes.lowering().isListInitFn(ctx)) {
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
                    && ctx.callParameters().callParameter().isEmpty()
                    && ctx.nonOrExpr()
                            instanceof org.babblelang.parser.BabbleParser.SelectorContext selector
                    && selector.safe == null) {
                Object receiver = interp.visit(selector.nonOrExpr());
                args = new Object[] {receiver};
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

    static Object executeCreate(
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

    /** Element read for {@code recv.at(idx) op= rhs} ({@code BIP077-D4}). */
    static Object atGet(Object target, int idx, ScriptRuntime runtime) {
        Object unwrapped = org.babblelang.runtime.jvm.Values.unwrap(target);
        if (unwrapped instanceof org.babblelang.runtime.jvm.Slice sl) {
            return sl.get(idx);
        }
        if (target instanceof java.util.List<?> list) {
            return list.get(idx);
        }
        return ArraySupport.get(unwrapped, idx);
    }

    /**
     * Element write for {@code recv.at(idx) =/op= rhs} ({@code BIP077-D4}); returns {@code val}.
     */
    @SuppressWarnings("unchecked")
    static Object atSet(Object target, int idx, Object value, ScriptRuntime runtime) {
        Object unwrapped = org.babblelang.runtime.jvm.Values.unwrap(target);
        if (unwrapped instanceof org.babblelang.runtime.jvm.Slice sl) {
            sl.set(idx, value);
            return value;
        }
        if (target instanceof java.util.List<?> list) {
            ((java.util.List<Object>) list).set(idx, value);
            return value;
        }
        ArraySupport.set(unwrapped, idx, value, runtime);
        return value;
    }
}
