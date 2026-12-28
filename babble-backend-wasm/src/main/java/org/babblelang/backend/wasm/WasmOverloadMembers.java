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
            emitBoundAlternativeSet(
                    mod,
                    ts,
                    ci,
                    ce,
                    e.getKey(),
                    e.getValue(),
                    ci.hir.body(),
                    ci.modInfo.functions,
                    "_bm_");
        }
        for (WasmObjectSystem.IfaceInfo ii : ci.implementedIfaces) {
            for (Map.Entry<String, List<Integer>> e :
                    ii.hir.defaultOverloadFunctionIds().entrySet()) {
                String defName = e.getKey();
                if (ci.overloadBoundMethodFns.containsKey(defName)
                        || ci.shape.memberIndex(defName) >= 0) {
                    continue;
                }
                emitBoundAlternativeSet(
                        mod,
                        ts,
                        ci,
                        ce,
                        defName,
                        e.getValue(),
                        ii.hir.body(),
                        ii.modInfo.functions,
                        "_bm_def_");
            }
        }
    }

    private static void emitBoundAlternativeSet(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmObjectSystem.ClassInfo ci,
            WasmCallEmitter ce,
            String memberName,
            List<Integer> fnIds,
            List<HirExpr> ownerBody,
            Map<Integer, WasmProgramLinker.FuncInfo> ownerFunctions,
            String prefix) {
        List<LoweringTargets.OverloadAltMetaInfo> metas = null;
        for (HirExpr stmt : ownerBody) {
            if (stmt instanceof HirExpr.Def d
                    && memberName.equals(d.name())
                    && d.value() instanceof HirExpr.MakeOverloadSet mos) {
                metas = mos.metas();
                break;
            }
        }
        if (metas == null || metas.size() != fnIds.size()) {
            return;
        }
        List<Integer> fns = new ArrayList<>();
        for (int k = 0; k < fnIds.size(); k++) {
            WasmProgramLinker.FuncInfo mfi = ownerFunctions.get(fnIds.get(k));
            if (mfi == null) {
                return;
            }
            WasmModule.FuncDef bm =
                    mod.addFunction(
                            "C"
                                    + ci.classId
                                    + prefix
                                    + WasmProgramLinker.sanitizeName(memberName)
                                    + "$"
                                    + k,
                            ts.genericCallSigType,
                            List.of("self", "args", "names"));
            mod.declareFuncRef(bm.funcIndex());
            ce.emitBoundMethodTrampoline(bm, ci, mfi);
            fns.add(bm.funcIndex());
        }
        ci.overloadBoundMethodFns.put(memberName, fns);
        ci.overloadAltMetas.put(memberName, metas);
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
