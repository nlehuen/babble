package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Reads an overloaded method of a Babble object as its whole overload set: {@code obj.m} is an
 * {@code $OverloadSet} of the alternatives bound to {@code obj}, as on the JVM, so {@code
 * OverloadSelect} picks the alternative the type checker chose, also across modules.
 */
final class WasmOverloadMembers {
    private WasmOverloadMembers() {}

    /**
     * Emits one bound-method trampoline per alternative of each overloaded method whose overload
     * set metas the class body declares, so that {@code obj.m} on an overloaded method is the whole
     * overload set, as on the JVM, instead of the single alternative {@link #emitClassBoundMethods}
     * picks for Java-style bridging.
     */
    static void emitBoundAlternatives(
            WasmModule mod, WasmTypeSystem ts, WasmObjectSystem.ClassInfo ci, WasmCallEmitter ce) {
        for (Map.Entry<String, List<Integer>> e : ci.hir.overloadMethodFunctionIds().entrySet()) {
            List<LoweringTargets.OverloadAltMetaInfo> metas = null;
            for (HirExpr stmt : ci.hir.body()) {
                if (stmt instanceof HirExpr.Def d
                        && e.getKey().equals(d.name())
                        && d.value() instanceof HirExpr.MakeOverloadSet mos) {
                    metas = mos.metas();
                    break;
                }
            }
            if (metas == null || metas.size() != e.getValue().size()) {
                continue;
            }
            List<Integer> fns = new ArrayList<>();
            for (int k = 0; k < e.getValue().size(); k++) {
                WasmProgramLinker.FuncInfo mfi = ci.modInfo.functions.get(e.getValue().get(k));
                if (mfi == null) {
                    fns = null;
                    break;
                }
                WasmModule.FuncDef bm =
                        mod.addFunction(
                                "C"
                                        + ci.classId
                                        + "_bm_"
                                        + WasmProgramLinker.sanitizeName(e.getKey())
                                        + "$"
                                        + k,
                                ts.genericCallSigType,
                                List.of("self", "args", "names"));
                mod.declareFuncRef(bm.funcIndex());
                ce.emitBoundMethodTrampoline(bm, ci, mfi);
                fns.add(bm.funcIndex());
            }
            if (fns != null) {
                ci.overloadBoundMethodFns.put(e.getKey(), fns);
                ci.overloadAltMetas.put(e.getKey(), metas);
            }
        }
    }

    /**
     * Returns, from a {@code $getMember} hook, the {@code $OverloadSet} of the alternatives of the
     * overloaded method {@code mname} bound to the receiver (local {@code 0}), laid out like {@code
     * WasmOverloadEmitter.emitMakeOverloadSet}'s sets.
     */
    static void emitBoundOverloadSet(
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmCodeBuilder c,
            WasmCallEmitter ce,
            String mname,
            int memberIdx,
            List<Integer> altFns,
            List<LoweringTargets.OverloadAltMetaInfo> metas) {
        StringBuilder display = new StringBuilder("overload (");
        for (int k = 0; k < metas.size(); k++) {
            if (k > 0) display.append(", ");
            display.append(metas.get(k).display());
        }
        display.append(")");
        c.refFunc(ce.overloadGenericCallFn());
        rt.emitStringLit(c, display.toString());
        c.i32Const(-2);
        for (int fn : altFns) {
            c.refFunc(fn);
            rt.emitStringLit(c, mname);
            c.i32Const(memberIdx).localGet(0).structNew(ts.boundMethodType);
        }
        c.arrayNewFixed(ts.anyArrType, altFns.size());
        for (LoweringTargets.OverloadAltMetaInfo meta : metas) {
            rt.emitStringLit(c, meta.signatureKey() != null ? meta.signatureKey() : "");
        }
        c.arrayNewFixed(ts.anyArrType, metas.size());
        c.structNew(ts.overloadSetType).return_();
    }
}
