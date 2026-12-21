package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/** Emits Wasm operator-method dispatch hooks ({@code plus}, {@code bitOr}, {@code bitNot}, ...). */
final class WasmObjectOpHooks {
    private static final String[] OPS_LIST = {
        "plus",
        "minus",
        "times",
        "div",
        "floorDiv",
        "mod",
        "neg",
        "bitAnd",
        "bitOr",
        "bitXor",
        "shl",
        "shr",
        "ushr",
        "bitNot",
        "compareTo"
    };

    private WasmObjectOpHooks() {}

    static void emitOpHook(WasmTypeSystem ts, WasmRuntimeGen rt, WasmObjectSystem.ClassInfo ci) {
        WasmCodeBuilder c = ci.opDef.code();
        for (String opName : OPS_LIST) {
            boolean unary = "neg".equals(opName) || "bitNot".equals(opName);
            Integer mId = ci.hir.methodFunctionIds().get(opName);
            List<Integer> ovIds = ci.hir.overloadMethodFunctionIds().get(opName);
            if (mId == null && (ovIds == null || ovIds.isEmpty())) continue;
            c.localGet(1);
            rt.emitStringLit(c, opName);
            c.call(rt.fnStrEq).if_();
            if (mId != null) {
                WasmProgramLinker.FuncInfo mfi = ci.modInfo.functions.get(mId);
                if (mfi != null) {
                    emitOpDirectCall(ts, rt, c, ci, opName, mfi);
                    c.return_();
                }
            } else {
                // Overloaded operator methods: pick first matching alt by runtime argument type (or
                // exact arity for unary ops)
                for (int altId : ovIds) {
                    WasmProgramLinker.FuncInfo mfi = ci.modInfo.functions.get(altId);
                    if (mfi == null) continue;
                    if (unary) {
                        if (acceptsArity(mfi, 0)) {
                            emitOpDirectCall(ts, rt, c, ci, opName, mfi);
                            c.return_();
                        }
                    } else if (!mfi.hir.params().isEmpty()) {
                        PrimitiveKind pk = mfi.hir.params().get(0).kind();
                        if (pk.isPrimitive()) {
                            emitPrimMatchCheck(ts, rt, c, 2, pk);
                            c.if_();
                            emitOpDirectCall(ts, rt, c, ci, opName, mfi);
                            c.return_().end();
                        }
                    }
                }
                // Fallback to non-primitive / widest alt
                for (int altId : ovIds) {
                    WasmProgramLinker.FuncInfo mfi = ci.modInfo.functions.get(altId);
                    if (mfi != null && (unary ? acceptsArity(mfi, 0) : acceptsArity(mfi, 1))) {
                        emitOpDirectCall(ts, rt, c, ci, opName, mfi);
                        c.return_();
                        break;
                    }
                }
            }
            c.end();
        }
        c.localGet(1);
        rt.emitStringLit(c, "compareTo");
        c.call(rt.fnStrEq).if_();
        if (ci.hir.isEnum()) {
            int ordIdx = ci.shape.memberIndex("ordinal");
            int ordField = ordIdx >= 0 ? ci.memberToStructField[ordIdx] : 2;
            c.localGet(2)
                    .refTest(ci.structTypeIdx)
                    .if_()
                    .localGet(0)
                    .refCast(ci.structTypeIdx)
                    .structGet(ci.structTypeIdx, ordField)
                    .localGet(2)
                    .refCast(ci.structTypeIdx)
                    .structGet(ci.structTypeIdx, ordField)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .call(rt.fnBoxInt)
                    .return_()
                    .end();
        }
        c.globalGet(rt.gUndefined).return_().end();
        rt.emitStringLit(c, "Operator method not defined on " + ci.shape.name() + ": ");
        c.localGet(1)
                .call(rt.fnStrConcat)
                .i32Const(ci.hir.line())
                .call(rt.fnThrowMsg)
                .unreachable();
    }

    static boolean acceptsArity(WasmProgramLinker.FuncInfo mfi, int provided) {
        var params = mfi.hir.params();
        int restIdx = mfi.hir.effectiveRestIndex();
        int required = 0;
        for (int i = 0; i < params.size(); i++) {
            if (i != restIdx && params.get(i).defaultValue() == null) {
                required++;
            }
        }
        return provided >= required && (restIdx >= 0 || provided <= params.size());
    }

    static void emitTrailingMissingParams(
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmCodeBuilder c,
            WasmProgramLinker.FuncInfo mfi,
            int providedCount) {
        var params = mfi.hir.params();
        int restIdx = mfi.hir.effectiveRestIndex();
        for (int p = providedCount; p < params.size(); p++) {
            var hp = params.get(p);
            if (p == restIdx) {
                c.i32Const(0).arrayNewDefault(ts.anyArrType).i32Const(0).structNew(ts.listType);
            } else if (mfi.hasBoxedMissingOptParams && hp.defaultValue() != null) {
                c.globalGet(rt.gMissing);
            } else {
                ts.emitDefaultValue(c, ts.valTypeFor(hp.kind()));
                mfi.castArg(c, p);
            }
        }
        if (mfi.hasOptMaskParam) {
            int mask = 0;
            int optBit = 0;
            for (int p = 0; p < params.size(); p++) {
                if (params.get(p).defaultValue() != null) {
                    if (p >= providedCount) mask |= (1 << optBit);
                    optBit++;
                }
            }
            c.i32Const(mask);
        }
    }

    private static void emitOpDirectCall(
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmCodeBuilder c,
            WasmObjectSystem.ClassInfo ci,
            String opName,
            WasmProgramLinker.FuncInfo mfi) {
        c.localGet(0).refCast(ci.structTypeIdx);
        boolean unary = "neg".equals(opName) || "bitNot".equals(opName);
        int provided = 0;
        if (!unary && !mfi.hir.params().isEmpty()) {
            var p0 = mfi.hir.params().get(0);
            c.localGet(2);
            boolean boxedOpt0 = mfi.hasBoxedMissingOptParams && p0.defaultValue() != null;
            if (!boxedOpt0 && p0.kind().isPrimitive()) {
                c.i32Const(ci.hir.line()).call(rt.unboxFuncFor(p0.kind()));
            } else if (!boxedOpt0) {
                mfi.castArg(c, 0);
            }
            provided = 1;
        }
        emitTrailingMissingParams(ts, rt, c, mfi, provided);
        c.call(mfi.directFuncIdx);
        if (mfi.hir.returnKind().isPrimitive()) {
            c.call(rt.boxFuncFor(mfi.hir.returnKind()));
        }
    }

    private static void emitPrimMatchCheck(
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmCodeBuilder c,
            int localIdx,
            PrimitiveKind pk) {
        switch (pk) {
            case BYTE -> c.localGet(localIdx).refTest(ts.boxByteType);
            case SHORT ->
                    c.localGet(localIdx)
                            .refTest(ts.boxShortType)
                            .localGet(localIdx)
                            .refTest(ts.boxByteType)
                            .op(WasmInstr.SimpleOp.I32_OR);
            case INT ->
                    c.localGet(localIdx)
                            .refTest(ts.boxIntType)
                            .localGet(localIdx)
                            .refTest(ts.boxShortType)
                            .op(WasmInstr.SimpleOp.I32_OR)
                            .localGet(localIdx)
                            .refTest(ts.boxByteType)
                            .op(WasmInstr.SimpleOp.I32_OR);
            case LONG ->
                    c.localGet(localIdx)
                            .call(rt.fnNumRank)
                            .i32Const(0)
                            .op(WasmInstr.SimpleOp.I32_GE_S)
                            .localGet(localIdx)
                            .call(rt.fnNumRank)
                            .i32Const(3)
                            .op(WasmInstr.SimpleOp.I32_LE_S)
                            .op(WasmInstr.SimpleOp.I32_AND);
            case FLOAT16 -> c.localGet(localIdx).refTest(ts.boxFloat16Type);
            case BFLOAT16 -> c.localGet(localIdx).refTest(ts.boxBFloat16Type);
            case FLOAT ->
                    c.localGet(localIdx)
                            .call(rt.fnNumRank)
                            .i32Const(0)
                            .op(WasmInstr.SimpleOp.I32_GE_S)
                            .localGet(localIdx)
                            .call(rt.fnNumRank)
                            .i32Const(5)
                            .op(WasmInstr.SimpleOp.I32_NE)
                            .op(WasmInstr.SimpleOp.I32_AND);
            case DOUBLE ->
                    c.localGet(localIdx)
                            .call(rt.fnNumRank)
                            .i32Const(0)
                            .op(WasmInstr.SimpleOp.I32_GE_S);
            case BOOL -> c.localGet(localIdx).refTest(ts.boxBoolType);
            case CHAR -> c.localGet(localIdx).refTest(ts.boxCharType);
            default -> c.i32Const(1);
        }
    }
}
