package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.runtime.wasm.WasmCollectionOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;

/**
 * Emits Babble function calls, {@code BIP024} tail calls ({@code return_call}), {@code BIP021}
 * optional/named/reordered argument binding, direct built-in / host-import calls, and delegates
 * trampolines to {@link WasmTrampolineEmitter} and overloads to {@link WasmOverloadEmitter} ({@code
 * BIP025-I1}).
 */
public final class WasmCallEmitter {
    private final WasmProgramLinker linker;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmRuntimeOpsGen ops;
    private final WasmTrampolineEmitter trampolines;
    private final WasmOverloadEmitter overloads;
    private WasmFuncEmitter fe;

    public WasmCallEmitter(WasmProgramLinker linker) {
        this.linker = linker;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.ops = linker.ops();
        this.trampolines = new WasmTrampolineEmitter(linker);
        this.overloads = new WasmOverloadEmitter(linker, this);
    }

    public void setFuncEmitter(WasmFuncEmitter fe) {
        this.fe = fe;
        this.overloads.setFuncEmitter(fe);
    }

    // ---------------------------------------------------------------- DirectBabbleCall,
    // SelfRecurseCall, SelfTailCall

    public void emitDirectBabbleCall(HirExpr.DirectBabbleCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker.FuncInfo fi = null;
        if (call.externalTarget() != null) {
            LoweringTargets.ExportedFunctionTarget ext = call.externalTarget();
            WasmProgramLinker.ModuleLinkInfo extMod =
                    ext.moduleKey() != null ? linker.moduleByKey(ext.moduleKey()) : null;
            if (extMod == null && ext.ownerJvmName() != null) {
                extMod = linker.moduleByKey(ext.ownerJvmName());
            }
            if (extMod != null) {
                String lookupKey =
                        ext.overloadAltIndex() >= 0
                                ? ext.exportName() + "$" + ext.overloadAltIndex()
                                : ext.exportName();
                fi = extMod.immutableTopLevelFuncs.get(lookupKey);
            }
        } else {
            fi = ctx.modInfo.functions.get(call.targetFunctionId());
        }
        if (fi == null) {
            // Fallback to dynamic call if target function is not in this module
            emitGenericCallExpr(call.callee(), call.args(), call.meta().kind(), call.meta().line());
            return;
        }
        int envTemp = -1;
        if (fi.hasEnvParam) {
            fe.emitBoxed(call.callee());
            envTemp = ctx.newLocal("$callEnv", WasmValType.refNull(fi.closureStructType));
            c.refCast(fi.closureStructType).localSet(envTemp);
        } else if (call.callee() != null && !isGuaranteedDefinedPureRef(call.callee())) {
            fe.emitVoid(call.callee());
        }
        int linMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callLinearMask(ctx, fi, call.args(), null, call.binding())
                        : 0;
        int ownerParamMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callOwnerParamMask(ctx, fi, call.args(), null, call.binding())
                        : 0;
        WasmLinearSpecializer.CloneInfo linClone =
                (linMask != 0 || ownerParamMask != 0)
                        ? linker.linearSpecializer()
                                .requestClone(fi, linMask, false, ownerParamMask)
                        : null;
        emitBoundDirectArgs(
                fi,
                envTemp,
                call.args(),
                null,
                call.binding(),
                call.meta().line(),
                linClone != null ? linMask : 0);
        c.call(linClone != null ? linClone.funcIdx() : fi.directFuncIdx);
        ctx.stackKind = fi.hir.returnKind();
    }

    public void emitDirectStaticMethodCall(HirExpr.DirectStaticMethodCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        WasmProgramLinker.FuncInfo fi = null;
        if (call.externalTarget() != null) {
            LoweringTargets.ExportedFunctionTarget ext = call.externalTarget();
            String key =
                    ext.overloadAltIndex() >= 0
                            ? ext.staticMemberName() + "$" + ext.overloadAltIndex()
                            : ext.staticMemberName();
            WasmObjectSystem.ClassInfo ci = linker.objects().classByTypeId(ext.staticOwnerTypeId());
            if (ci != null) {
                fi = ci.immutableStaticMethods.get(key);
            } else {
                WasmObjectSystem.IfaceInfo ii =
                        linker.objects().ifaceByTypeId(ext.staticOwnerTypeId());
                if (ii != null) {
                    fi = ii.immutableStaticMethods.get(key);
                }
            }
        } else {
            fi = ctx.modInfo.functions.get(call.targetFunctionId());
        }
        if (fi == null || fi.hasEnvParam || fi.hasThisParam) {
            HirExpr sel =
                    new HirExpr.DynamicSelect(
                            call.receiver(),
                            null,
                            call.memberName(),
                            false,
                            org.babblelang.ir.hir.ExprMeta.of(line, PrimitiveKind.NONE));
            HirExpr callee =
                    call.overloadAltIndex() >= 0
                            ? new HirExpr.OverloadSelect(
                                    sel,
                                    call.overloadAltIndex(),
                                    "",
                                    true,
                                    org.babblelang.ir.hir.ExprMeta.of(line, PrimitiveKind.NONE))
                            : sel;
            List<HirCallArg> callArgs = new java.util.ArrayList<>(call.args().size());
            for (HirExpr a : call.args()) {
                callArgs.add(new HirCallArg(null, a));
            }
            emitGenericCallWithCallArgs(callee, callArgs, call.binding(), call.meta().kind(), line);
            return;
        }
        boolean mayHitTdz =
                call.externalTarget() == null
                        && !(call.receiver() instanceof HirExpr.NameRead nr
                                && nr.finalBinding()
                                && nr.definitelyDefined());
        if (mayHitTdz) {
            // Preserve static-block TDZ check (`Used before definition`) by evaluating member read.
            fe.emitVoid(
                    new HirExpr.DynamicSelect(
                            call.receiver(),
                            null,
                            call.memberName(),
                            false,
                            org.babblelang.ir.hir.ExprMeta.of(line, PrimitiveKind.NONE)));
        } else if (call.receiver() != null && !isGuaranteedDefinedPureRef(call.receiver())) {
            fe.emitVoid(call.receiver());
        }
        int linMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callLinearMask(ctx, fi, call.args(), null, call.binding())
                        : 0;
        int ownerParamMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callOwnerParamMask(ctx, fi, call.args(), null, call.binding())
                        : 0;
        WasmLinearSpecializer.CloneInfo linClone =
                (linMask != 0 || ownerParamMask != 0)
                        ? linker.linearSpecializer()
                                .requestClone(fi, linMask, false, ownerParamMask)
                        : null;
        emitBoundDirectArgs(
                fi, -1, call.args(), null, call.binding(), line, linClone != null ? linMask : 0);
        c.call(linClone != null ? linClone.funcIdx() : fi.directFuncIdx);
        ctx.stackKind = fi.hir.returnKind();
    }

    public boolean isGuaranteedDefinedPureRef(HirExpr expr) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        if (expr instanceof HirExpr.FunctionRef) {
            return true;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            return vr.var() != null && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined());
        }
        if (expr instanceof HirExpr.NameRead nr) {
            if (fe.isShadowedInNsScope(nr.name())) {
                return false;
            }
            if (nr.definitelyDefined()) {
                return true;
            }
            Integer defIdx = ctx.modInfo.topLevelDefIndex.get(nr.name());
            return defIdx != null
                    && ctx.currentTopLevelStmtIdx >= 0
                    && defIdx < ctx.currentTopLevelStmtIdx;
        }
        if (expr instanceof HirExpr.ModuleExportGet meg) {
            return meg.target().definitelyInitialized()
                    && isGuaranteedDefinedPureRef(meg.receiver());
        }
        return false;
    }

    public void emitSelfRecurseCall(HirExpr.SelfRecurseCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmProgramLinker.FuncInfo fi = ctx.modInfo.functions.get(call.functionId());
        int linMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callLinearMask(ctx, fi, call.args(), null, call.binding())
                        : 0;
        int ownerParamMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callOwnerParamMask(ctx, fi, call.args(), null, call.binding())
                        : 0;
        boolean ownerThis =
                ctx.linearOwnerSpec != null && ctx.linearOwnerSpec.ci() == fi.ownerClass;
        WasmLinearSpecializer.CloneInfo linClone =
                (linMask != 0 || ownerThis || ownerParamMask != 0)
                        ? linker.linearSpecializer()
                                .requestClone(fi, linMask, ownerThis, ownerParamMask)
                        : null;
        emitBoundDirectArgs(
                fi,
                ctx.envLocal,
                call.args(),
                null,
                call.binding(),
                call.meta().line(),
                linClone != null ? linMask : 0);
        ctx.code.call(linClone != null ? linClone.funcIdx() : fi.directFuncIdx);
        ctx.stackKind = fi.hir.returnKind();
    }

    /**
     * Emits a {@code BIP024} self tail call using Wasm 3.0 {@code return_call} ($O(1)$ stack
     * space).
     */
    public void emitSelfTailCall(HirExpr.SelfTailCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmProgramLinker.FuncInfo fi = ctx.modInfo.functions.get(call.functionId());
        int linMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callLinearMask(ctx, fi, null, call.args(), call.binding())
                        : 0;
        int ownerParamMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callOwnerParamMask(ctx, fi, null, call.args(), call.binding())
                        : 0;
        boolean ownerThis =
                ctx.linearOwnerSpec != null && ctx.linearOwnerSpec.ci() == fi.ownerClass;
        WasmLinearSpecializer.CloneInfo linClone =
                (linMask != 0 || ownerThis || ownerParamMask != 0)
                        ? linker.linearSpecializer()
                                .requestClone(fi, linMask, ownerThis, ownerParamMask)
                        : null;
        emitBoundDirectArgs(
                fi,
                ctx.envLocal,
                null,
                call.args(),
                call.binding(),
                call.meta().line(),
                linClone != null ? linMask : 0);
        if (org.babblelang.runtime.wasm.WasmLinearArrayEmitter.hasLinearCleanup(ctx)) {
            org.babblelang.runtime.wasm.WasmLinearArrayEmitter.emitCleanup(
                    ctx, fe.linker().linearMem());
        }
        ctx.code.returnCall(linClone != null ? linClone.funcIdx() : fi.directFuncIdx);
        ctx.stackKind = fi.hir.returnKind();
    }

    /**
     * Evaluates arguments in strict left-to-right source order, reorders into callee parameter
     * order per {@link LoweringTargets.ArgumentBinding}, and pushes {@code [$env,] p0..pn [,
     * $optMask]}.
     */
    private void emitBoundDirectArgs(
            WasmProgramLinker.FuncInfo fi,
            int envLocal,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            int line) {
        emitBoundDirectArgs(fi, envLocal, plainArgs, callArgs, binding, line, 0);
    }

    private void emitBoundDirectArgs(
            WasmProgramLinker.FuncInfo fi,
            int envLocal,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            int line,
            int linMask) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        HirFunction hf = fi.hir;
        int paramCount = hf.params().size();
        int srcCount = plainArgs != null ? plainArgs.size() : callArgs.size();

        // Fast path: identity positional args, no reordering, no omitted, no rest
        if (binding == null || binding.isIdentityPositional()) {
            if (fi.ownerClass != null || fi.isInterfaceDefault) {
                c.localGet(ctx.thisLocal).refAsNonNull();
            } else if (fi.hasEnvParam) {
                c.localGet(envLocal).refAsNonNull();
            }
            for (int p = 0; p < paramCount; p++) {
                HirParam hp = hf.params().get(p);
                boolean boxedOpt = fi.hasBoxedMissingOptParams && hp.defaultValue() != null;
                if (p < srcCount) {
                    if (linMask != 0 && (linMask & (1 << p)) != 0) {
                        var slot =
                                org.babblelang.runtime.wasm.WasmLinearArrayEmitter.materializeSlot(
                                        fe, argAt(plainArgs, callArgs, p));
                        c.localGet(slot.ptrLocal()).localGet(slot.lenLocal());
                    } else if (boxedOpt) {
                        fe.emitBoxed(argAt(plainArgs, callArgs, p));
                    } else {
                        fe.emitAs(argAt(plainArgs, callArgs, p), hp.kind());
                        fi.castArg(c, p);
                    }
                } else if (boxedOpt) {
                    c.globalGet(rt.gMissing);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(hp.kind()));
                    fi.castArg(c, p);
                }
            }
            if (fi.hasOptMaskParam) {
                int mask = 0;
                int optBit = 0;
                for (int p = 0; p < paramCount; p++) {
                    if (hf.params().get(p).defaultValue() != null) {
                        if (p >= srcCount) {
                            mask |= (1 << optBit);
                        }
                        optBit++;
                    }
                }
                c.i32Const(mask);
            }
            return;
        }

        // General path: evaluate all source args strictly left-to-right into temps first!
        int[] argLocals = new int[srcCount];
        PrimitiveKind[] argKinds = new PrimitiveKind[srcCount];
        for (int a = 0; a < srcCount; a++) {
            HirExpr argExpr = argAt(plainArgs, callArgs, a);
            PrimitiveKind targetKind = PrimitiveKind.NONE;
            for (int p = 0; p < binding.paramToArg().length && p < paramCount; p++) {
                if (p != binding.restParam() && binding.paramToArg()[p] == a) {
                    HirParam hp = hf.params().get(p);
                    targetKind =
                            (fi.hasBoxedMissingOptParams && hp.defaultValue() != null)
                                    ? PrimitiveKind.NONE
                                    : hp.kind();
                    break;
                }
            }
            fe.emitAs(argExpr, targetKind);
            argKinds[a] = targetKind;
            argLocals[a] = ctx.newLocal("$arg" + a, ts.valTypeFor(targetKind));
            c.localSet(argLocals[a]);
        }

        if (fi.ownerClass != null || fi.isInterfaceDefault) {
            c.localGet(ctx.thisLocal).refAsNonNull();
        } else if (fi.hasEnvParam) {
            c.localGet(envLocal).refAsNonNull();
        }
        for (int p = 0; p < paramCount; p++) {
            HirParam hp = hf.params().get(p);
            boolean boxedOpt = fi.hasBoxedMissingOptParams && hp.defaultValue() != null;
            if (binding.hasRest() && p == binding.restParam()) {
                int[] restIdxs = binding.restArgs();
                boolean[] isSpreads = binding.restArgIsSpread();
                int restList = ctx.newLocal("$restList", WasmValType.ref(ts.listType));
                c.i32Const(Math.max(4, restIdxs.length))
                        .call(linker.collections().fnListNew)
                        .localSet(restList);
                for (int k = 0; k < restIdxs.length; k++) {
                    int rIdx = restIdxs[k];
                    boolean isSpread = k < isSpreads.length && isSpreads[k];
                    c.localGet(restList);
                    c.localGet(argLocals[rIdx]);
                    fe.convertRawValue(argKinds[rIdx], PrimitiveKind.NONE, line);
                    if (isSpread) {
                        c.i32Const(line).call(linker.collections().fnListAddAll).drop();
                    } else {
                        c.call(linker.collections().fnListAdd).drop();
                    }
                }
                c.localGet(restList);
                if (binding.isPackRest()) {
                    c.call(linker.tuples().fnTupleFromList);
                }
            } else {
                int srcIdx = p < binding.paramToArg().length ? binding.paramToArg()[p] : -1;
                if (srcIdx >= 0) {
                    c.localGet(argLocals[srcIdx]);
                    fe.convertRawValue(
                            argKinds[srcIdx], boxedOpt ? PrimitiveKind.NONE : hp.kind(), line);
                    if (!boxedOpt) {
                        fi.castArg(c, p);
                    }
                } else if (boxedOpt) {
                    c.globalGet(rt.gMissing);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(hp.kind()));
                    fi.castArg(c, p);
                }
            }
        }
        if (fi.hasOptMaskParam) {
            int mask = (int) binding.specMaskFor(hf.optionalFlags());
            c.i32Const(mask);
        }
    }

    private static HirExpr argAt(List<HirExpr> plain, List<HirCallArg> callArgs, int idx) {
        return plain != null ? plain.get(idx) : callArgs.get(idx).value();
    }

    // ---------------------------------------------------------------- DynamicCall & Direct
    // Built-ins

    public void emitDynamicCall(HirExpr.DynamicCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        // 0. Static module import("path") / importe("path") (BIP025-I2)
        if (call.callee() instanceof HirExpr.NameRead nr
                && ("import".equals(nr.name()) || "importe".equals(nr.name()))
                && !isShadowedLocalOrGlobal(nr.name())
                && call.args().size() == 1
                && call.args().get(0).value() instanceof HirExpr.Const cst
                && cst.value() instanceof String importPath) {
            String targetKey = ctx.modInfo.input.staticImports().get(importPath);
            WasmProgramLinker.ModuleLinkInfo targetMod =
                    targetKey != null ? linker.moduleByKey(targetKey) : null;
            if (targetMod != null) {
                ctx.code
                        .call(targetMod.initFuncIdx)
                        .drop()
                        .globalGet(targetMod.modValGlobalIdx)
                        .refAsNonNull();
                ctx.stackKind = PrimitiveKind.NONE;
                return;
            }
        }
        // 0b. Direct Wasm host import call: wasm.<mod>.<name>(...) (BIP025-I4, BIP025-D9)
        if (call.callee() instanceof HirExpr.DynamicSelect fnSel
                && !fnSel.safe()
                && fnSel.receiver() instanceof HirExpr.DynamicSelect modSel
                && !modSel.safe()
                && modSel.receiver() instanceof HirExpr.NameRead wasmNr
                && "wasm".equals(wasmNr.name())
                && !isShadowedLocalOrGlobal("wasm")) {
            WasmProgramLinker.WasmImportBinding binding =
                    linker.wasmImport(modSel.memberName(), fnSel.memberName());
            if (binding != null) {
                emitWasmHostImportCall(binding, call.args());
                return;
            }
        }
        // 1. Direct built-in recognition (print, println, assert, conversions, same, classof,
        // exception)
        if (call.callee() instanceof HirExpr.NameRead nr
                && WasmFuncEmitter.isBuiltinName(nr.name())
                && !isShadowedLocalOrGlobal(nr.name())) {
            if (emitDirectBuiltinCall(nr.name(), call)) {
                return;
            }
        }
        if (call.callee() instanceof HirExpr.CoreExceptionRef) {
            emitExceptionConstructorCall(call.args(), call.meta().line());
            return;
        }
        // 1a. Core collection constructors via TypeApply(CoreCollectionRef): e.g. (set of
        // int)(capacity: 4)
        {
            HirExpr unwrapped = call.callee();
            while (unwrapped instanceof HirExpr.TypeApply ta) {
                unwrapped = ta.inner();
            }
            if (unwrapped instanceof HirExpr.CoreCollectionRef ccr) {
                fe.core()
                        .emitCoreCollectionCall(
                                new HirExpr.CoreCollectionCall(
                                        ccr.collectionKind(), call.args(), call.meta()));
                return;
            }
        }
        // 1a2. Core collection static factories: list.of(...), (list of T).of(...),
        // set.copyOf(...), etc.
        if (call.callee() instanceof HirExpr.DynamicSelect ds
                && !ds.safe()
                && ("of".equals(ds.memberName()) || "copyOf".equals(ds.memberName()))) {
            HirExpr recv = ds.receiver();
            while (recv instanceof HirExpr.TypeApply ta) {
                recv = ta.inner();
            }
            if (recv instanceof HirExpr.CoreCollectionRef ccr) {
                fe.core()
                        .emitCollectionFactoryCall(
                                ccr.collectionKind(),
                                ds.memberName(),
                                call.args(),
                                call.meta().line());
                return;
            }
        }
        // 1a3. Dynamic array protocol calls (e.g. a.set(0, value: 9), a.get(index: 0), a.size())
        if (call.callee() instanceof HirExpr.DynamicSelect ds
                && !ds.safe()
                && ("set".equals(ds.memberName())
                        || "get".equals(ds.memberName())
                        || "size".equals(ds.memberName()))) {
            emitDynamicArrayProtocolCall(ds, call);
            return;
        }
        // 1a4. Built-in Object methods (equals, hashCode, toString) on Tensor / TensorBuilder
        if (call.callee() instanceof HirExpr.DynamicSelect ds
                && !ds.safe()
                && (("toString".equals(ds.memberName()) && call.args().isEmpty())
                        || ("hashCode".equals(ds.memberName()) && call.args().isEmpty())
                        || ("equals".equals(ds.memberName())
                                && call.args().size() == 1
                                && call.args().get(0).name() == null
                                && !call.args().get(0).spread()))) {
            emitDynamicTensorObjectMethod(ds, call);
            return;
        }
        // 1b. Overloaded portable String.replace lowered as DynamicCall
        if (call.callee() instanceof HirExpr.DynamicSelect ds
                && !ds.safe()
                && "replace".equals(ds.memberName())
                && call.args().size() == 2) {
            emitDynamicStringReplace(ds, call);
            return;
        }
        // 1b-bis. Overloaded collection .remove(arg) lowered as DynamicCall
        if (call.callee() instanceof HirExpr.DynamicSelect ds
                && !ds.safe()
                && "remove".equals(ds.memberName())
                && call.args().size() == 1
                && call.args().get(0).name() == null) {
            emitDynamicCollectionRemove(ds, call);
            return;
        }
        // 1c. Direct static dispatch for immutable cross-module functions, static methods, and
        // imported top-level functions.
        WasmProgramLinker.FuncInfo staticTarget = resolveDirectStaticCallee(call);
        if (staticTarget != null && canDirectStaticDispatch(staticTarget, call)) {
            emitBoundDirectArgs(
                    staticTarget, -1, null, call.args(), call.binding(), call.meta().line());
            ctx.code.call(staticTarget.directFuncIdx);
            ctx.stackKind = staticTarget.hir.returnKind();
            return;
        }
        // 1d. Direct typed constructor call for immutable non-capturing classes
        if (fe.constructors().tryEmitDirectConstructorCall(call)) {
            return;
        }
        // 2. General indirect call via $FnBase.genericCall
        emitGenericCallWithCallArgs(
                call.callee(), call.args(), call.binding(), call.meta().kind(), call.meta().line());
    }

    private void emitDynamicArrayProtocolCall(HirExpr.DynamicSelect ds, HirExpr.DynamicCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        fe.emitBoxed(ds.receiver());
        int r = ctx.newLocal("$dynArrR", ts.anyRef());
        c.localTee(r).refTest(ts.arrayBaseType).if_(ts.anyRef());
        ctx.pushBlock("dyn_arr_call");
        if ("size".equals(ds.memberName()) && call.args().isEmpty()) {
            c.localGet(r)
                    .refCast(ts.arrayBaseType)
                    .call(linker.arrays().fnArraySize)
                    .call(rt.fnBoxInt);
        } else if ("get".equals(ds.memberName()) && call.args().size() == 1) {
            c.localGet(r).refCast(ts.arrayBaseType);
            fe.emitAs(call.args().get(0).value(), PrimitiveKind.INT);
            c.i32Const(line).call(linker.arrays().fnArrayGetBoxed);
        } else if ("set".equals(ds.memberName()) && call.args().size() == 2) {
            int idxL = ctx.newLocal("$daIdx", WasmValType.I32);
            int valL = ctx.newLocal("$daVal", ts.anyRef());
            HirCallArg a0 = call.args().get(0);
            HirCallArg a1 = call.args().get(1);
            if ("value".equals(a0.name())) {
                fe.emitBoxed(a0.value());
                c.localSet(valL);
                fe.emitAs(a1.value(), PrimitiveKind.INT);
                c.localSet(idxL);
            } else {
                fe.emitAs(a0.value(), PrimitiveKind.INT);
                c.localSet(idxL);
                fe.emitBoxed(a1.value());
                c.localSet(valL);
            }
            c.localGet(r)
                    .refCast(ts.arrayBaseType)
                    .localGet(idxL)
                    .localGet(valL)
                    .i32Const(line)
                    .call(linker.arrays().fnArraySetBoxed);
        } else {
            rt.emitStringLit(c, "No such member: " + ds.memberName());
            c.i32Const(line).call(rt.fnThrowMsg).unreachable();
        }
        c.else_();
        if (("size".equals(ds.memberName()) && call.args().isEmpty())
                || ("get".equals(ds.memberName()) && call.args().size() == 1)) {
            c.localGet(r).refTest(ts.tupleType).if_(ts.anyRef());
            ctx.pushBlock("dyn_tup_call");
            if ("size".equals(ds.memberName())) {
                c.localGet(r)
                        .refCast(ts.tupleType)
                        .call(linker.tuples().fnTupleSize)
                        .call(rt.fnBoxInt);
            } else {
                HirCallArg a0 = call.args().get(0);
                c.localGet(r).refCast(ts.tupleType);
                if (a0.spread()) {
                    fe.emitBoxed(a0.value());
                    c.refCast(ts.tupleType)
                            .i32Const(0)
                            .i32Const(line)
                            .call(linker.tuples().fnTupleGet);
                    fe.convertRawValue(PrimitiveKind.NONE, PrimitiveKind.INT, line);
                } else {
                    fe.emitAs(a0.value(), PrimitiveKind.INT);
                }
                c.i32Const(line).call(linker.tuples().fnTupleGet);
            }
            c.else_();
            emitDynamicMethodOnReceiverLocal(r, ds.memberName(), call.args(), call.binding(), line);
            ctx.popBlock();
            c.end();
        } else {
            emitDynamicMethodOnReceiverLocal(r, ds.memberName(), call.args(), call.binding(), line);
        }
        ctx.popBlock();
        c.end();
        finishBoxedResult(call.meta().kind(), line);
    }

    private void emitDynamicTensorObjectMethod(HirExpr.DynamicSelect ds, HirExpr.DynamicCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        fe.emitBoxed(ds.receiver());
        int r = ctx.newLocal("$dynTenR", ts.anyRef());
        c.localTee(r)
                .refTest(ts.tensorType)
                .localGet(r)
                .refTest(ts.tensorBuilderType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_(ts.anyRef());
        ctx.pushBlock("dyn_ten_obj");
        if ("equals".equals(ds.memberName())) {
            c.localGet(r);
            fe.emitBoxed(call.args().get(0).value());
            c.call(rt.fnEquals).call(rt.fnBoxBool);
        } else if ("hashCode".equals(ds.memberName())) {
            c.localGet(r).call(rt.fnHashCode).call(rt.fnBoxInt);
        } else {
            c.localGet(r).call(rt.fnFormat);
        }
        c.else_();
        emitDynamicMethodOnReceiverLocal(r, ds.memberName(), call.args(), call.binding(), line);
        ctx.popBlock();
        c.end();
        finishBoxedResult(call.meta().kind(), line);
    }

    private void emitDynamicStringReplace(HirExpr.DynamicSelect ds, HirExpr.DynamicCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        fe.emitBoxed(ds.receiver());
        int r = ctx.newLocal("$strRepR", ts.anyRef());
        c.localTee(r).refTest(ts.stringType).if_(ts.anyRef());
        ctx.pushBlock("str_rep");
        fe.emitBoxed(call.args().get(0).value());
        int a0 = ctx.newLocal("$strRepA0", ts.anyRef());
        c.localSet(a0);
        fe.emitBoxed(call.args().get(1).value());
        int a1 = ctx.newLocal("$strRepA1", ts.anyRef());
        c.localSet(a1);
        c.localGet(a0)
                .refTest(ts.boxCharType)
                .localGet(a1)
                .refTest(ts.boxCharType)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_(ts.anyRef())
                .localGet(r)
                .refCast(ts.stringType)
                .localGet(a0)
                .refCast(ts.boxCharType)
                .structGet(ts.boxCharType, 0)
                .localGet(a1)
                .refCast(ts.boxCharType)
                .structGet(ts.boxCharType, 0)
                .call(linker.strings().fnReplaceChar)
                .else_()
                .localGet(a0)
                .refTest(ts.stringType)
                .localGet(a1)
                .refTest(ts.stringType)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_(ts.anyRef())
                .localGet(r)
                .refCast(ts.stringType)
                .localGet(a0)
                .refCast(ts.stringType)
                .localGet(a1)
                .refCast(ts.stringType)
                .call(linker.strings().fnReplaceStr)
                .else_();
        rt.emitStringLit(c, "Type error: String.replace expects (char, char) or (string, string)");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable().end().end().else_();
        emitDynamicMethodOnReceiverLocal(r, "replace", call.args(), call.binding(), line);
        ctx.popBlock();
        c.end();
        finishBoxedResult(call.meta().kind(), line);
    }

    private void emitDynamicCollectionRemove(HirExpr.DynamicSelect ds, HirExpr.DynamicCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        WasmCollectionOpsGen cols = linker.collections();
        fe.emitBoxed(ds.receiver());
        int r = ctx.newLocal("$remR", ts.anyRef());
        c.localTee(r).refTest(ts.listType).if_(ts.anyRef());
        ctx.pushBlock("rem_list");
        fe.emitBoxed(call.args().get(0).value());
        int a0 = ctx.newLocal("$remA0", ts.anyRef());
        c.localSet(a0);
        int[] intBoxTypes = {ts.boxIntType, ts.boxByteType, ts.boxShortType};
        for (int boxType : intBoxTypes) {
            c.localGet(a0)
                    .refTest(boxType)
                    .if_(ts.anyRef())
                    .localGet(r)
                    .refCast(ts.listType)
                    .localGet(a0)
                    .refCast(boxType)
                    .structGet(boxType, 0)
                    .i32Const(line)
                    .call(cols.fnListRemoveAt)
                    .else_();
        }
        c.localGet(r)
                .refCast(ts.listType)
                .localGet(a0)
                .call(cols.fnListRemoveVal)
                .call(rt.fnBoxBool)
                .end()
                .end()
                .end()
                .else_()
                .localGet(r)
                .refTest(ts.setType)
                .if_(ts.anyRef());
        ctx.pushBlock("rem_set");
        fe.emitBoxed(call.args().get(0).value());
        int s0 = ctx.newLocal("$remS0", ts.anyRef());
        c.localSet(s0)
                .localGet(r)
                .refCast(ts.setType)
                .localGet(s0)
                .call(cols.fnSetRemove)
                .call(rt.fnBoxBool)
                .else_()
                .localGet(r)
                .refTest(ts.mapType)
                .if_(ts.anyRef());
        ctx.pushBlock("rem_map");
        fe.emitBoxed(call.args().get(0).value());
        int m0 = ctx.newLocal("$remM0", ts.anyRef());
        c.localSet(m0).localGet(r).refCast(ts.mapType).localGet(m0).call(cols.fnMapRemove).else_();
        emitDynamicMethodOnReceiverLocal(r, "remove", call.args(), call.binding(), line);
        ctx.popBlock();
        c.end();
        ctx.popBlock();
        c.end();
        ctx.popBlock();
        c.end();
        finishBoxedResult(call.meta().kind(), line);
    }

    private void finishBoxedResult(PrimitiveKind expectedKind, int line) {
        fe.ctx().stackKind = PrimitiveKind.NONE;
        if (expectedKind.isPrimitive()) {
            fe.convertStack(PrimitiveKind.NONE, expectedKind, line);
        }
    }

    private WasmProgramLinker.FuncInfo resolveDirectStaticCallee(HirExpr.DynamicCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        int curStmt = ctx.currentTopLevelStmtIdx;
        HirExpr callee = call.callee();
        while (callee instanceof HirExpr.TypeApply ta) {
            callee = ta.inner();
        }
        if (callee instanceof HirExpr.ModuleExportGet meg
                && meg.receiver() instanceof HirExpr.NameRead modNr) {
            if (fe.isShadowedInNsScope(modNr.name())
                    || (!modNr.definitelyDefined()
                            && !isDefinedBeforeStmt(ctx.modInfo, modNr.name(), curStmt))) {
                return null;
            }
            WasmProgramLinker.ModuleLinkInfo targetMod =
                    ctx.modInfo.immutableModuleImports.get(modNr.name());
            return targetMod != null
                    ? targetMod.immutableTopLevelFuncs.get(meg.target().name())
                    : null;
        }
        if (callee instanceof HirExpr.DynamicSelect ds && !ds.safe()) {
            WasmObjectSystem.ClassInfo ci = fe.members().resolveDirectImmutableClass(ds.receiver());
            return ci != null ? ci.immutableStaticMethods.get(ds.memberName()) : null;
        }
        if (callee instanceof HirExpr.NameRead fnNr) {
            if (fe.isShadowedInNsScope(fnNr.name())
                    || (!fnNr.definitelyDefined()
                            && !isDefinedBeforeStmt(ctx.modInfo, fnNr.name(), curStmt))) {
                return null;
            }
            return ctx.modInfo.immutableTopLevelFuncs.get(fnNr.name());
        }
        return null;
    }

    private static boolean isDefinedBeforeStmt(
            WasmProgramLinker.ModuleLinkInfo modInfo, String name, int curStmt) {
        if (curStmt < 0) {
            return false;
        }
        Integer defIdx = modInfo.topLevelDefIndex.get(name);
        return defIdx != null && defIdx < curStmt;
    }

    private static boolean canDirectStaticDispatch(
            WasmProgramLinker.FuncInfo fi, HirExpr.DynamicCall call) {
        if (fi.hasEnvParam || fi.hasThisParam) {
            return false;
        }
        HirFunction hf = fi.hir;
        LoweringTargets.ArgumentBinding binding = call.binding();
        if (binding != null) {
            return binding.paramCount() == hf.params().size();
        }
        if (hf.effectiveRestIndex() >= 0) {
            return false;
        }
        List<HirCallArg> args = call.args();
        if (args.size() > hf.params().size()) {
            return false;
        }
        for (HirCallArg a : args) {
            if (a.name() != null || a.spread() || a.value() instanceof HirExpr.SpreadAdapt) {
                return false;
            }
        }
        for (int p = args.size(); p < hf.params().size(); p++) {
            if (hf.params().get(p).defaultValue() == null) {
                return false;
            }
        }
        return true;
    }

    private boolean isShadowedLocalOrGlobal(String name) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        return fe.isShadowedInNsScope(name) || ctx.modInfo.topLevelGlobals.containsKey(name);
    }

    private boolean emitDirectBuiltinCall(String name, HirExpr.DynamicCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        List<HirCallArg> args = call.args();

        switch (name) {
            case "print", "affiche", "println", "afficherc" -> {
                boolean nl = "println".equals(name) || "afficherc".equals(name);
                int[] valLocals = new int[args.size()];
                int valCount = 0;
                int toLocal = ctx.newLocal("$printTo", ts.anyRef());
                c.refNull(ts.anyType).localSet(toLocal);
                for (HirCallArg a : args) {
                    if ("to".equals(a.name())) {
                        fe.emitBoxed(a.value());
                        c.localSet(toLocal);
                    } else {
                        fe.emitBoxed(a.value());
                        int vl = ctx.newLocal("$pval", ts.anyRef());
                        c.localSet(vl);
                        valLocals[valCount++] = vl;
                    }
                }
                for (int i = 0; i < valCount; i++) {
                    c.localGet(valLocals[i]);
                }
                c.arrayNewFixed(ts.anyArrType, valCount)
                        .localGet(toLocal)
                        .i32Const(nl ? 1 : 0)
                        .i32Const(line)
                        .call(rt.fnPrint);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "assert", "suppose" -> {
                if (args.isEmpty()) {
                    rt.emitStringLit(c, "assert() called without parameters");
                    c.i32Const(fe.siteIdForLine(line)).call(rt.fnThrowMsg).unreachable();
                    ctx.stackKind = PrimitiveKind.BOOL;
                    return true;
                }
                String exprText =
                        call.callSite() != null && call.callSite().argTexts().length > 0
                                ? call.callSite().argTexts()[0]
                                : "assert";
                fe.emitBoxed(args.get(0).value());
                if (args.size() > 1) {
                    fe.emitBoxed(args.get(1).value());
                } else {
                    c.refNull(ts.anyType);
                }
                rt.emitStringLit(c, exprText);
                c.i32Const(fe.siteIdForLine(line)).call(rt.fnAssert);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "same" -> {
                if (args.size() == 2) {
                    fe.emitBoxed(args.get(0).value());
                    fe.emitBoxed(args.get(1).value());
                    c.call(rt.fnSame);
                    ctx.stackKind = PrimitiveKind.BOOL;
                    return true;
                }
                return false;
            }
            case "classof" -> {
                if (args.size() == 1) {
                    fe.emitBoxed(args.get(0).value());
                    c.call(ops.fnClassof);
                    ctx.stackKind = PrimitiveKind.NONE;
                    return true;
                }
                return false;
            }
            case "move", "freeze" -> {
                if (args.size() == 1) {
                    fe.emitAndWiden(args.get(0).value());
                    return true;
                }
                return false;
            }
            case "discard" -> {
                for (HirCallArg a : args) {
                    fe.emitVoid(a.value());
                }
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "string" -> {
                if (args.size() == 1) {
                    fe.emitBoxed(args.get(0).value());
                    c.call(rt.fnFormat);
                    ctx.stackKind = PrimitiveKind.NONE;
                    return true;
                }
                return false;
            }
            case "byte" -> {
                return emitDirectConv(args, call, ops.fnConvByte, PrimitiveKind.BYTE);
            }
            case "short" -> {
                return emitDirectConv(args, call, ops.fnConvShort, PrimitiveKind.SHORT);
            }
            case "int" -> {
                return emitDirectConv(args, call, ops.fnConvInt, PrimitiveKind.INT);
            }
            case "long" -> {
                return emitDirectConv(args, call, ops.fnConvLong, PrimitiveKind.LONG);
            }
            case "float16" -> {
                return emitDirectConv(args, call, ops.fnConvFloat16, PrimitiveKind.FLOAT16);
            }
            case "bfloat16" -> {
                return emitDirectConv(args, call, ops.fnConvBFloat16, PrimitiveKind.BFLOAT16);
            }
            case "float" -> {
                return emitDirectConv(args, call, ops.fnConvFloat, PrimitiveKind.FLOAT);
            }
            case "double" -> {
                return emitDirectConv(args, call, ops.fnConvDouble, PrimitiveKind.DOUBLE);
            }
            case "bool" -> {
                return emitDirectConv(args, call, ops.fnConvBool, PrimitiveKind.BOOL);
            }
            case "char" -> {
                return emitDirectConv(args, call, ops.fnConvChar, PrimitiveKind.CHAR);
            }
            case "exception" -> {
                emitExceptionConstructorCall(args, line);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private boolean emitDirectConv(
            List<HirCallArg> args, HirExpr.DynamicCall call, int convFn, PrimitiveKind outKind) {
        if (args.size() != 1) {
            return false;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        String argText =
                call.callSite() != null && call.callSite().argTexts().length > 0
                        ? call.callSite().argTexts()[0]
                        : "";
        fe.emitBoxed(args.get(0).value());
        rt.emitStringLit(c, argText);
        c.i32Const(call.meta().line()).call(convFn);
        ctx.stackKind = outKind;
        return true;
    }

    private void emitFormatNullableToStringLocal(HirExpr expr, int msgLocal) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(expr);
        int tmp = ctx.newLocal("$mTmp", ts.anyRef());
        c.localTee(tmp)
                .refIsNull()
                .if_(WasmValType.refNull(ts.stringType))
                .refNull(ts.stringType)
                .else_()
                .localGet(tmp)
                .call(rt.fnFormat)
                .end()
                .localSet(msgLocal);
    }

    private void emitExceptionConstructorCall(List<HirCallArg> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int msgLocal = ctx.newLocal("$exMsg", WasmValType.refNull(ts.stringType));
        int causeLocal = ctx.newLocal("$exCause", ts.anyRef());
        int pos = 0;
        for (HirCallArg a : args) {
            if ("cause".equals(a.name())) {
                fe.emitBoxed(a.value());
                c.localSet(causeLocal);
            } else if ("message".equals(a.name()) || pos == 0) {
                emitFormatNullableToStringLocal(a.value(), msgLocal);
                if (a.name() == null) pos++;
            } else if (pos == 1) {
                fe.emitBoxed(a.value());
                c.localSet(causeLocal);
                pos++;
            } else {
                fe.emitVoid(a.value());
            }
        }
        c.localGet(msgLocal).localGet(causeLocal).i32Const(line).call(rt.fnMakeExn);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private int checkCallableOnStackToLocal(String fnName, String tmpName, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int fnLocal = ctx.newLocal(fnName, WasmValType.refNull(ts.fnBaseType));
        int tmp = ctx.newLocal(tmpName, ts.anyRef());
        c.localTee(tmp).refTest(ts.fnBaseType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "Not callable");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(tmp).refCast(ts.fnBaseType).localSet(fnLocal);
        return fnLocal;
    }

    private void emitGenericCallExpr(
            HirExpr callee, List<HirExpr> args, PrimitiveKind expectedKind, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(callee);
        int fnLocal = checkCallableOnStackToLocal("$callee", "$calleeAny", line);
        for (HirExpr a : args) {
            fe.emitBoxed(a);
        }
        int arrLocal = ctx.newLocal("$callArgs", WasmValType.ref(ts.anyArrType));
        c.arrayNewFixed(ts.anyArrType, args.size()).localSet(arrLocal);
        c.localGet(fnLocal)
                .refAsNonNull()
                .localGet(arrLocal)
                .refNull(ts.anyArrType)
                .localGet(fnLocal)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType);
        finishBoxedResult(expectedKind, line);
    }

    public void emitDynamicMethodOnReceiverLocal(
            int recvLocal,
            String memberName,
            List<HirCallArg> args,
            LoweringTargets.ArgumentBinding binding,
            int line) {
        fe.members().emitDynamicMemberRead(recvLocal, memberName, line);
        int fnLocal = checkCallableOnStackToLocal("$dmrFn", "$dmrAny", line);
        emitGenericInvokeOnFnLocal(fnLocal, args, binding, line);
    }

    private void emitGenericCallWithCallArgs(
            HirExpr callee,
            List<HirCallArg> args,
            LoweringTargets.ArgumentBinding binding,
            PrimitiveKind expectedKind,
            int line) {
        fe.emitBoxed(callee);
        int fnLocal = checkCallableOnStackToLocal("$callee", "$calleeAny", line);
        emitGenericInvokeOnFnLocal(fnLocal, args, binding, line);
        finishBoxedResult(expectedKind, line);
    }

    /** Copies a {@code $List} local into a newly allocated exact-sized {@code $AnyArr} local. */
    int copyListToAnyArray(int listLocal, String blockPrefix, String arrName, String lenName) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int alLen = ctx.newLocal(lenName, WasmValType.I32);
        int arrLocal = ctx.newLocal(arrName, WasmValType.ref(ts.anyArrType));
        int alI = ctx.newLocal("$" + blockPrefix + "I", WasmValType.I32);
        c.localGet(listLocal)
                .structGet(ts.listType, 1)
                .localTee(alLen)
                .arrayNewDefault(ts.anyArrType)
                .localSet(arrLocal);
        c.i32Const(0).localSet(alI);
        int bD = ctx.pushBlock(blockPrefix + "_brk");
        c.block();
        int lD = ctx.pushBlock(blockPrefix + "_loop");
        c.loop();
        c.localGet(alI).localGet(alLen).op(WasmInstr.SimpleOp.I32_GE_S).brIf(ctx.relDepth(bD));
        c.localGet(arrLocal)
                .localGet(alI)
                .localGet(listLocal)
                .localGet(alI)
                .i32Const(0)
                .call(fe.linker().collections().fnListGet)
                .arraySet(ts.anyArrType);
        c.localGet(alI)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(alI)
                .br(ctx.relDepth(lD));
        ctx.popBlock();
        c.end();
        ctx.popBlock();
        c.end();
        return arrLocal;
    }

    public void emitGenericInvokeOnFnLocal(
            int fnLocal, List<HirCallArg> args, LoweringTargets.ArgumentBinding binding, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if (binding != null) {
            int srcCount = args.size();
            int[] argLocals = new int[srcCount];
            for (int a = 0; a < srcCount; a++) {
                fe.emitBoxed(args.get(a).value());
                argLocals[a] = ctx.newLocal("$gcArg" + a, ts.anyRef());
                c.localSet(argLocals[a]);
            }
            int pCount = binding.paramToArg().length;
            int arrLocal;
            int namesLocal = -1;
            if (binding.hasRest()) {
                boolean hasKwOnly = false;
                for (int p = binding.restParam() + 1; p < pCount; p++) {
                    int srcIdx = binding.paramToArg()[p];
                    if (srcIdx >= 0 && srcIdx < srcCount && args.get(srcIdx).name() != null) {
                        hasKwOnly = true;
                        break;
                    }
                }
                int argList = ctx.newLocal("$gcArgL", WasmValType.ref(ts.listType));
                c.i32Const(Math.max(4, pCount + srcCount))
                        .call(linker.collections().fnListNew)
                        .localSet(argList);
                for (int p = 0; p <= binding.restParam(); p++) {
                    if (p == binding.restParam()) {
                        int[] rArgs = binding.restArgs();
                        boolean[] rSpreads = binding.restArgIsSpread();
                        for (int ri = 0; ri < rArgs.length; ri++) {
                            c.localGet(argList).localGet(argLocals[rArgs[ri]]);
                            if (ri < rSpreads.length && rSpreads[ri]) {
                                c.i32Const(line).call(linker.collections().fnListAddAll).drop();
                            } else {
                                c.call(linker.collections().fnListAdd).drop();
                            }
                        }
                    } else {
                        int srcIdx = binding.paramToArg()[p];
                        c.localGet(argList);
                        if (srcIdx >= 0 && srcIdx < srcCount) {
                            fe.emitSpreadAdaptValue(
                                    argLocals[srcIdx], binding.adaptForArg(srcIdx), line);
                        } else {
                            c.globalGet(rt.gMissing);
                        }
                        c.call(linker.collections().fnListAdd).drop();
                    }
                }
                int posLen = ctx.newLocal("$gcPosLen", WasmValType.I32);
                c.localGet(argList).structGet(ts.listType, 1).localSet(posLen);
                List<String> kwNames = new java.util.ArrayList<>();
                for (int p = binding.restParam() + 1; p < pCount; p++) {
                    int srcIdx = binding.paramToArg()[p];
                    if (srcIdx >= 0 && srcIdx < srcCount) {
                        c.localGet(argList);
                        fe.emitSpreadAdaptValue(
                                argLocals[srcIdx], binding.adaptForArg(srcIdx), line);
                        c.call(linker.collections().fnListAdd).drop();
                        kwNames.add(args.get(srcIdx).name());
                    }
                }
                arrLocal = copyListToAnyArray(argList, "gc_al", "$callArgs", "$gcAlLen");
                if (hasKwOnly) {
                    namesLocal = ctx.newLocal("$callNames", WasmValType.refNull(ts.anyArrType));
                    c.localGet(arrLocal)
                            .arrayLen()
                            .arrayNewDefault(ts.anyArrType)
                            .localSet(namesLocal);
                    for (int ki = 0; ki < kwNames.size(); ki++) {
                        String kn = kwNames.get(ki);
                        if (kn != null) {
                            c.localGet(namesLocal)
                                    .refAsNonNull()
                                    .localGet(posLen)
                                    .i32Const(ki)
                                    .op(WasmInstr.SimpleOp.I32_ADD);
                            rt.emitStringLit(c, kn);
                            c.arraySet(ts.anyArrType);
                        }
                    }
                }
            } else {
                for (int p = 0; p < pCount; p++) {
                    int srcIdx = binding.paramToArg()[p];
                    if (srcIdx >= 0 && srcIdx < srcCount) {
                        fe.emitSpreadAdaptValue(
                                argLocals[srcIdx], binding.adaptForArg(srcIdx), line);
                    } else {
                        c.globalGet(rt.gMissing);
                    }
                }
                arrLocal = ctx.newLocal("$callArgs", WasmValType.ref(ts.anyArrType));
                c.arrayNewFixed(ts.anyArrType, pCount).localSet(arrLocal);
            }
            c.localGet(fnLocal).refAsNonNull().localGet(arrLocal);
            if (namesLocal >= 0) {
                c.localGet(namesLocal);
            } else {
                c.refNull(ts.anyArrType);
            }
            c.localGet(fnLocal)
                    .refAsNonNull()
                    .structGet(ts.fnBaseType, 0)
                    .callRef(ts.genericCallSigType);
            return;
        }

        boolean hasNames = false;
        boolean hasSpreads = false;
        for (HirCallArg a : args) {
            if (a.name() != null) {
                hasNames = true;
            }
            if (a.spread()) {
                hasSpreads = true;
            }
        }
        int arrLocal;
        int namesLocal = -1;
        if (hasSpreads) {
            int argList = ctx.newLocal("$spArgL", WasmValType.ref(ts.listType));
            c.i32Const(Math.max(4, args.size()))
                    .call(linker.collections().fnListNew)
                    .localSet(argList);
            int nameList = -1;
            if (hasNames) {
                nameList = ctx.newLocal("$spNameL", WasmValType.ref(ts.listType));
                c.i32Const(Math.max(4, args.size()))
                        .call(linker.collections().fnListNew)
                        .localSet(nameList);
            }
            for (HirCallArg a : args) {
                if (a.spread()) {
                    int tupL = ctx.newLocal("$spTup", WasmValType.ref(ts.tupleType));
                    fe.emitBoxed(a.value());
                    c.refCast(ts.tupleType).localSet(tupL);
                    c.localGet(argList)
                            .localGet(tupL)
                            .i32Const(line)
                            .call(linker.collections().fnListAddAll)
                            .drop();
                    if (hasNames) {
                        int n = ctx.newLocal("$spN", WasmValType.I32);
                        int k = ctx.newLocal("$spK", WasmValType.I32);
                        c.localGet(tupL)
                                .call(linker.tuples().fnTupleSize)
                                .localSet(n)
                                .i32Const(0)
                                .localSet(k);
                        ctx.pushBlock("sp_nb");
                        c.block();
                        ctx.pushBlock("sp_nl");
                        c.loop()
                                .localGet(k)
                                .localGet(n)
                                .op(WasmInstr.SimpleOp.I32_GE_S)
                                .brIf(1)
                                .localGet(nameList)
                                .refNull(ts.anyType)
                                .call(linker.collections().fnListAdd)
                                .drop()
                                .localGet(k)
                                .i32Const(1)
                                .op(WasmInstr.SimpleOp.I32_ADD)
                                .localSet(k)
                                .br(0)
                                .end()
                                .end();
                        ctx.popBlock();
                        ctx.popBlock();
                    }
                } else {
                    c.localGet(argList);
                    fe.emitBoxed(a.value());
                    c.call(linker.collections().fnListAdd).drop();
                    if (hasNames) {
                        c.localGet(nameList);
                        if (a.name() != null) {
                            rt.emitStringLit(c, a.name());
                        } else {
                            c.refNull(ts.anyType);
                        }
                        c.call(linker.collections().fnListAdd).drop();
                    }
                }
            }
            arrLocal = copyListToAnyArray(argList, "sp_al", "$callArgs", "$spAlLen");
            if (hasNames) {
                namesLocal = copyListToAnyArray(nameList, "sp_nlc", "$callNames", "$spNlLen");
            }
        } else {
            for (HirCallArg a : args) {
                fe.emitBoxed(a.value());
            }
            arrLocal = ctx.newLocal("$callArgs", WasmValType.ref(ts.anyArrType));
            c.arrayNewFixed(ts.anyArrType, args.size()).localSet(arrLocal);

            if (hasNames) {
                for (HirCallArg a : args) {
                    if (a.name() != null) {
                        rt.emitStringLit(c, a.name());
                    } else {
                        c.refNull(ts.anyType);
                    }
                }
                namesLocal = ctx.newLocal("$callNames", WasmValType.refNull(ts.anyArrType));
                c.arrayNewFixed(ts.anyArrType, args.size()).localSet(namesLocal);
            }
        }

        c.localGet(fnLocal).refAsNonNull().localGet(arrLocal);
        if (hasNames) {
            c.localGet(namesLocal);
        } else {
            c.refNull(ts.anyArrType);
        }
        c.localGet(fnLocal)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType);
    }

    // ---------------------------------------------------------------- Trampoline & Overload
    // Delegation

    public void emitGenericTrampoline(
            WasmProgramLinker.ModuleLinkInfo modInfo, WasmProgramLinker.FuncInfo fi) {
        trampolines.emitGenericTrampoline(fi);
    }

    public void emitBoundMethodTrampoline(
            WasmModule.FuncDef fn, WasmObjectSystem.ClassInfo ci, WasmProgramLinker.FuncInfo mfi) {
        trampolines.emitBoundMethodTrampoline(fn, ci, mfi);
    }

    public void emitMakeOverloadSet(HirExpr.MakeOverloadSet m) {
        overloads.emitMakeOverloadSet(m);
    }

    public int getOrCreateOverloadGenericCall() {
        return overloads.getOrCreateOverloadGenericCall();
    }

    /** The function index of the shared {@code overload_generic_call} dispatcher. */
    int overloadGenericCallFn() {
        return overloads.getOrCreateOverloadGenericCall();
    }

    public void emitOverloadSelect(HirExpr.OverloadSelect s) {
        overloads.emitOverloadSelect(s);
    }

    public void emitOverloadDispatch(HirExpr.OverloadDispatch d) {
        overloads.emitOverloadDispatch(d);
    }

    // ---------------------------------------------------------------- Portable core
    // JavaConstructorCall & Wasm host import calls

    public void emitPortableJavaConstructorCall(HirExpr.JavaConstructorCall call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        String owner = call.target().constructor().getDeclaringClass().getName();
        int line = call.meta().line();
        if (org.babblelang.analysis.CoreRuntimeTypes.isExceptionName(owner)) {
            if (!call.pureStaticCallee() && call.callee() != null) {
                fe.emitVoid(call.callee());
            }
            int msgLocal = ctx.newLocal("$exMsg", WasmValType.refNull(ts.stringType));
            int causeLocal = ctx.newLocal("$exCause", ts.anyRef());
            if (call.args().size() >= 1) {
                emitFormatNullableToStringLocal(call.args().get(0), msgLocal);
            }
            if (call.args().size() >= 2) {
                fe.emitBoxed(call.args().get(1));
                c.localSet(causeLocal);
            }
            c.localGet(msgLocal).localGet(causeLocal).i32Const(line).call(rt.fnMakeExn);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        if ("java.lang.ArithmeticException".equals(owner)
                && call.pureStaticCallee()
                && call.callee() == null) {
            rt.emitStringLit(c, "java.lang.ArithmeticException: ");
            if (call.args().size() >= 1) {
                fe.emitBoxed(call.args().get(0));
                c.call(rt.fnFormat).call(rt.fnStrConcat);
            }
            c.refNull(ts.anyType).i32Const(line).call(rt.fnMakeExn);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        rt.emitStringLit(c, "Unsupported Java constructor on Wasm: " + owner);
        c.i32Const(line).call(rt.fnThrowMsg).unreachable();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /**
     * Emits a direct Wasm host import call declared via {@code axiom wasm.<mod>.<name>: fn ...}
     * ({@code BIP025-D9}).
     */
    private void emitWasmHostImportCall(
            WasmProgramLinker.WasmImportBinding binding, List<HirCallArg> args) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        LoweringTargets.WasmImportSpec spec = binding.spec();
        int n = spec.paramKinds().length;
        for (int i = 0; i < n; i++) {
            HirExpr arg = i < args.size() ? args.get(i).value() : null;
            if (spec.paramIsString()[i]) {
                if (arg == null) {
                    c.refNull(WasmValType.HeapType.Abstract.EXTERN);
                } else {
                    fe.emitBoxed(arg);
                    int tmp = ctx.newLocal("$wStrArg", ts.anyRef());
                    c.localTee(tmp)
                            .refIsNull()
                            .if_(WasmValType.EXTERNREF)
                            .refNull(WasmValType.HeapType.Abstract.EXTERN)
                            .else_()
                            .localGet(tmp)
                            .refCast(ts.stringType)
                            .call(rt.fnToExternStr)
                            .end();
                }
            } else if (spec.paramIsByteArray()[i]) {
                if (arg == null) {
                    c.refNull(ts.i8ArrType);
                } else {
                    fe.emitBoxed(arg);
                    int tmp = ctx.newLocal("$wBytesArg", ts.anyRef());
                    c.localTee(tmp)
                            .refIsNull()
                            .if_(WasmValType.refNull(ts.i8ArrType))
                            .refNull(ts.i8ArrType)
                            .else_()
                            .localGet(tmp)
                            .refCast(ts.byteArrayType)
                            .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .end();
                }
            } else if (spec.paramKinds()[i] != PrimitiveKind.NONE) {
                if (arg == null) {
                    ts.emitDefaultValue(c, ts.valTypeFor(spec.paramKinds()[i]));
                } else {
                    fe.emitAs(arg, spec.paramKinds()[i]);
                }
            } else {
                if (arg == null) {
                    c.refNull(WasmValType.HeapType.Abstract.EXTERN);
                } else {
                    fe.emitBoxed(arg);
                    int tmp = ctx.newLocal("$wAnyArg", ts.anyRef());
                    c.localTee(tmp)
                            .refIsNull()
                            .if_(WasmValType.EXTERNREF)
                            .refNull(WasmValType.HeapType.Abstract.EXTERN)
                            .else_()
                            .localGet(tmp)
                            .call(rt.fnFormat)
                            .call(rt.fnToExternStr)
                            .end();
                }
            }
        }
        c.call(binding.funcIdx());
        if (spec.returnIsVoid()) {
            c.refNull(ts.anyType);
            ctx.stackKind = PrimitiveKind.NONE;
        } else if (spec.returnIsByteArray()) {
            int arrTmp = ctx.newLocal("$wRetBytes", WasmValType.refNull(ts.i8ArrType));
            c.localTee(arrTmp)
                    .refIsNull()
                    .if_(ts.anyRef())
                    .refNull(ts.anyType)
                    .else_()
                    .globalGet(linker.arrays().gTdByte)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(arrTmp)
                    .refAsNonNull()
                    .structNew(ts.byteArrayType)
                    .end();
            ctx.stackKind = PrimitiveKind.NONE;
        } else if (spec.returnIsString() || spec.returnKind() == PrimitiveKind.NONE) {
            int extTmp = ctx.newLocal("$wRetExt", WasmValType.EXTERNREF);
            c.localTee(extTmp)
                    .refIsNull()
                    .if_(ts.anyRef())
                    .refNull(ts.anyType)
                    .else_()
                    .localGet(extTmp)
                    .call(rt.fnFromExternStr)
                    .end();
            ctx.stackKind = PrimitiveKind.NONE;
        } else {
            ctx.stackKind = spec.returnKind();
        }
    }
}
