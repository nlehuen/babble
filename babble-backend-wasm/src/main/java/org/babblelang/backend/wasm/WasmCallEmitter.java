package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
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

    // ---------------------------------------------------------------- DirectBabble,
    // SelfRecurse, SelfTailCall

    public void emitDirectBabbleCall(HirExpr.Call call, HirCallTarget.DirectBabble db) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker.FuncInfo fi = null;
        if (db.externalTarget() != null) {
            LoweringTargets.ExportedFunctionTarget ext = db.externalTarget();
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
            fi = ctx.modInfo.functions.get(db.targetFunctionId());
        }
        if (fi == null) {
            // Fallback to dynamic call if target function is not in this module
            emitGenericCallExpr(call.receiver(), call.argExprs(), call.meta());
            return;
        }
        int envTemp = -1;
        if (fi.hasEnvParam) {
            fe.emitBoxed(call.receiver());
            envTemp = ctx.newLocal("$callEnv", WasmValType.refNull(fi.closureStructType));
            c.refCast(fi.closureStructType).localSet(envTemp);
        } else if (call.receiver() != null && !isGuaranteedDefinedPureRef(call.receiver())) {
            fe.emitVoid(call.receiver());
        }
        int linMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callLinearMask(ctx, fi, null, call.args(), db.binding())
                        : 0;
        int ownerParamMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callOwnerParamMask(ctx, fi, null, call.args(), db.binding())
                        : 0;
        WasmLinearSpecializer.CloneInfo linClone =
                (linMask != 0 || ownerParamMask != 0)
                        ? linker.linearSpecializer()
                                .requestClone(fi, linMask, false, ownerParamMask)
                        : null;
        emitBoundDirectArgs(
                fi,
                envTemp,
                null,
                call.args(),
                db.binding(),
                call.meta().line(),
                linClone != null ? linMask : 0);
        c.call(linClone != null ? linClone.funcIdx() : fi.directFuncIdx);
        fe.callResult(fi.hir, call.meta());
    }

    public void emitDirectStaticMethodCall(
            HirExpr.Call call, HirCallTarget.DirectStaticMethod dsm) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        WasmProgramLinker.FuncInfo fi = null;
        if (dsm.externalTarget() != null) {
            LoweringTargets.ExportedFunctionTarget ext = dsm.externalTarget();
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
            fi = ctx.modInfo.functions.get(dsm.targetFunctionId());
        }
        if (fi == null || fi.hasEnvParam || fi.hasThisParam) {
            HirExpr sel =
                    HirExpr.FieldGet.dynamicSelect(
                            call.receiver(),
                            null,
                            dsm.memberName(),
                            false,
                            org.babblelang.ir.hir.ExprMeta.of(line, PrimitiveKind.NONE));
            HirExpr callee =
                    dsm.overloadAltIndex() >= 0
                            ? new HirExpr.OverloadSelect(
                                    sel,
                                    dsm.overloadAltIndex(),
                                    "",
                                    true,
                                    org.babblelang.ir.hir.ExprMeta.of(line, PrimitiveKind.NONE))
                            : sel;
            emitGenericCallWithCallArgs(callee, call.args(), dsm.binding(), call.meta());
            return;
        }
        boolean mayHitTdz =
                dsm.externalTarget() == null
                        && !(call.receiver() instanceof HirExpr.NameRead nr
                                && nr.finalBinding()
                                && nr.definitelyDefined());
        if (mayHitTdz) {
            // Preserve static-block TDZ check (`Used before definition`) by evaluating member read.
            fe.emitVoid(
                    HirExpr.FieldGet.dynamicSelect(
                            call.receiver(),
                            null,
                            dsm.memberName(),
                            false,
                            org.babblelang.ir.hir.ExprMeta.of(line, PrimitiveKind.NONE)));
        } else if (call.receiver() != null && !isGuaranteedDefinedPureRef(call.receiver())) {
            fe.emitVoid(call.receiver());
        }
        int linMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callLinearMask(ctx, fi, null, call.args(), dsm.binding())
                        : 0;
        int ownerParamMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callOwnerParamMask(ctx, fi, null, call.args(), dsm.binding())
                        : 0;
        WasmLinearSpecializer.CloneInfo linClone =
                (linMask != 0 || ownerParamMask != 0)
                        ? linker.linearSpecializer()
                                .requestClone(fi, linMask, false, ownerParamMask)
                        : null;
        emitBoundDirectArgs(
                fi, -1, null, call.args(), dsm.binding(), line, linClone != null ? linMask : 0);
        c.call(linClone != null ? linClone.funcIdx() : fi.directFuncIdx);
        fe.callResult(fi.hir, call.meta());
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
        if (expr instanceof HirExpr.FieldGet meg
                && meg.target() instanceof HirFieldTarget.ModuleExport me) {
            return me.target().definitelyInitialized()
                    && isGuaranteedDefinedPureRef(meg.receiver());
        }
        return false;
    }

    public void emitSelfRecurseCall(HirExpr.Call call, HirCallTarget.SelfRecurse sr) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmProgramLinker.FuncInfo fi = ctx.modInfo.functions.get(sr.functionId());
        int linMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callLinearMask(ctx, fi, null, call.args(), sr.binding())
                        : 0;
        int ownerParamMask =
                linker.linearSpecializer() != null
                        ? linker.linearSpecializer()
                                .callOwnerParamMask(ctx, fi, null, call.args(), sr.binding())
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
                sr.binding(),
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
                        fe.emitAs(argAt(plainArgs, callArgs, p), hp.kind(), hp.flagSet());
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
            org.babblelang.ir.hir.HirFlagSetMeta targetFlagSet = null;
            for (int p = 0; p < binding.paramToArg().length && p < paramCount; p++) {
                if (p != binding.restParam() && binding.paramToArg()[p] == a) {
                    HirParam hp = hf.params().get(p);
                    targetKind =
                            (fi.hasBoxedMissingOptParams && hp.defaultValue() != null)
                                    ? PrimitiveKind.NONE
                                    : hp.kind();
                    targetFlagSet = hp.flagSet();
                    break;
                }
            }
            fe.emitAs(argExpr, targetKind, targetFlagSet);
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

    // ---------------------------------------------------------------- Dynamic & Direct Built-ins

    public void emitDynamicCall(HirExpr.Call call, HirCallTarget.Dynamic dyn) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        // 0. Static module import("path") / importe("path") (BIP025-I2)
        if (call.receiver() instanceof HirExpr.NameRead nr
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
        if (call.receiver() instanceof HirExpr.FieldGet fnSel
                && fnSel.target() instanceof HirFieldTarget.DynamicMember fnDm
                && !fnDm.safe()
                && fnSel.receiver() instanceof HirExpr.FieldGet modSel
                && modSel.target() instanceof HirFieldTarget.DynamicMember modDm
                && !modDm.safe()
                && modSel.receiver() instanceof HirExpr.NameRead wasmNr
                && "wasm".equals(wasmNr.name())
                && !isShadowedLocalOrGlobal("wasm")) {
            WasmProgramLinker.WasmImportBinding binding =
                    linker.wasmImport(modDm.memberName(), fnDm.memberName());
            if (binding != null) {
                emitWasmHostImportCall(binding, call.args());
                return;
            }
        }
        // 1. Direct built-in recognition (print, println, assert, conversions, same, classof,
        // exception)
        if (call.receiver() instanceof HirExpr.NameRead nr
                && WasmFuncEmitter.isBuiltinName(nr.name())
                && !isShadowedLocalOrGlobal(nr.name())) {
            if (emitDirectBuiltinCall(nr.name(), call, dyn)) {
                return;
            }
        }
        if (call.receiver() instanceof HirExpr.CoreExceptionRef) {
            emitExceptionConstructorCall(call.args(), call.meta().line());
            return;
        }
        // 1a. Core collection constructors via TypeApply(CoreCollectionRef): e.g. (set of
        // int)(capacity: 4)
        {
            HirExpr unwrapped = call.receiver();
            while (unwrapped instanceof HirExpr.Annotation a
                    && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply) {
                unwrapped = a.operand();
            }
            if (unwrapped instanceof HirExpr.CoreCollectionRef ccr) {
                HirCallTarget.CoreCollection cc =
                        new HirCallTarget.CoreCollection(ccr.collectionKind());
                fe.core()
                        .emitCoreCollectionCall(
                                new HirExpr.Call(cc, null, call.args(), call.meta()), cc);
                return;
            }
        }
        // 1a2. Core collection static factories: list.of(...), (list of T).of(...),
        // set.copyOf(...), etc.
        if (call.receiver() instanceof HirExpr.FieldGet ds
                && ds.target() instanceof HirFieldTarget.DynamicMember dm
                && !dm.safe()
                && ("of".equals(dm.memberName()) || "copyOf".equals(dm.memberName()))) {
            HirExpr recv = ds.receiver();
            while (recv instanceof HirExpr.Annotation a
                    && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply) {
                recv = a.operand();
            }
            if (recv instanceof HirExpr.CoreCollectionRef ccr) {
                fe.core()
                        .emitCollectionFactoryCall(
                                ccr.collectionKind(),
                                dm.memberName(),
                                call.args(),
                                call.meta().line());
                return;
            }
        }
        // 1a3. Dynamic array protocol calls (e.g. a.set(0, value: 9), a.get(index: 0), a.size())
        if (call.receiver() instanceof HirExpr.FieldGet ds
                && ds.target() instanceof HirFieldTarget.DynamicMember dm
                && !dm.safe()
                && ("set".equals(dm.memberName())
                        || "get".equals(dm.memberName())
                        || "size".equals(dm.memberName()))) {
            emitDynamicArrayProtocolCall(ds, dm, call, dyn);
            return;
        }
        // 1a4. Built-in Object methods (equals, hashCode, toString) on Tensor / TensorBuilder
        if (call.receiver() instanceof HirExpr.FieldGet ds
                && ds.target() instanceof HirFieldTarget.DynamicMember dm
                && !dm.safe()
                && (("toString".equals(dm.memberName()) && call.args().isEmpty())
                        || ("hashCode".equals(dm.memberName()) && call.args().isEmpty())
                        || ("equals".equals(dm.memberName())
                                && call.args().size() == 1
                                && call.args().get(0).name() == null
                                && !call.args().get(0).spread()))) {
            emitDynamicTensorObjectMethod(ds, dm, call, dyn);
            return;
        }
        // 1b. Overloaded portable String.replace lowered as Dynamic
        if (call.receiver() instanceof HirExpr.FieldGet ds
                && ds.target() instanceof HirFieldTarget.DynamicMember dm
                && !dm.safe()
                && "replace".equals(dm.memberName())
                && call.args().size() == 2) {
            emitDynamicStringReplace(ds, call, dyn);
            return;
        }
        // 1b-bis. Overloaded collection .remove(arg) lowered as Dynamic
        if (call.receiver() instanceof HirExpr.FieldGet ds
                && ds.target() instanceof HirFieldTarget.DynamicMember dm
                && !dm.safe()
                && "remove".equals(dm.memberName())
                && call.args().size() == 1
                && call.args().get(0).name() == null) {
            emitDynamicCollectionRemove(ds, call, dyn);
            return;
        }
        // 1c. Direct static dispatch for immutable cross-module functions, static methods, and
        // imported top-level functions.
        WasmProgramLinker.FuncInfo staticTarget = resolveDirectStaticCallee(call);
        if (staticTarget != null && canDirectStaticDispatch(staticTarget, call, dyn)) {
            emitBoundDirectArgs(
                    staticTarget, -1, null, call.args(), dyn.binding(), call.meta().line());
            ctx.code.call(staticTarget.directFuncIdx);
            fe.callResult(staticTarget.hir, call.meta());
            return;
        }
        // 1d. Direct typed constructor call for immutable non-capturing classes
        if (fe.constructors().tryEmitDirectConstructorCall(call, dyn)) {
            return;
        }
        // 2. General indirect call via $FnBase.genericCall
        emitGenericCallWithCallArgs(call.receiver(), call.args(), dyn.binding(), call.meta());
    }

    private void emitDynamicArrayProtocolCall(
            HirExpr.FieldGet ds,
            HirFieldTarget.DynamicMember dm,
            HirExpr.Call call,
            HirCallTarget.Dynamic dyn) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        fe.emitBoxed(ds.receiver());
        int r = ctx.newLocal("$dynArrR", ts.anyRef());
        c.localTee(r).refTest(ts.arrayBaseType).if_(ts.anyRef());
        ctx.pushBlock("dyn_arr_call");
        if ("size".equals(dm.memberName()) && call.args().isEmpty()) {
            c.localGet(r)
                    .refCast(ts.arrayBaseType)
                    .call(linker.arrays().fnArraySize)
                    .call(rt.fnBoxInt);
        } else if ("get".equals(dm.memberName()) && call.args().size() == 1) {
            c.localGet(r).refCast(ts.arrayBaseType);
            fe.emitAs(call.args().get(0).value(), PrimitiveKind.INT);
            c.i32Const(line).call(linker.arrays().fnArrayGetBoxed);
        } else if ("set".equals(dm.memberName()) && call.args().size() == 2) {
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
            rt.emitStringLit(c, "No such member: " + dm.memberName());
            c.i32Const(line).call(rt.fnThrowMsg).unreachable();
        }
        c.else_();
        if (("size".equals(dm.memberName()) && call.args().isEmpty())
                || ("get".equals(dm.memberName()) && call.args().size() == 1)) {
            c.localGet(r).refTest(ts.tupleType).if_(ts.anyRef());
            ctx.pushBlock("dyn_tup_call");
            if ("size".equals(dm.memberName())) {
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
            emitDynamicMethodOnReceiverLocal(r, dm.memberName(), call.args(), dyn.binding(), line);
            ctx.popBlock();
            c.end();
        } else {
            emitDynamicMethodOnReceiverLocal(r, dm.memberName(), call.args(), dyn.binding(), line);
        }
        ctx.popBlock();
        c.end();
        finishBoxedResult(call.meta());
    }

    private void emitDynamicTensorObjectMethod(
            HirExpr.FieldGet ds,
            HirFieldTarget.DynamicMember dm,
            HirExpr.Call call,
            HirCallTarget.Dynamic dyn) {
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
                .localGet(r)
                .refTest(ts.ndArrayType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(r)
                .refTest(ts.ndSliceType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_(ts.anyRef());
        ctx.pushBlock("dyn_ten_obj");
        if ("equals".equals(dm.memberName())) {
            c.localGet(r);
            fe.emitBoxed(call.args().get(0).value());
            c.call(rt.fnEquals).call(rt.fnBoxBool);
        } else if ("hashCode".equals(dm.memberName())) {
            c.localGet(r).call(rt.fnHashCode).call(rt.fnBoxInt);
        } else {
            c.localGet(r).call(rt.fnFormat);
        }
        c.else_();
        emitDynamicMethodOnReceiverLocal(r, dm.memberName(), call.args(), dyn.binding(), line);
        ctx.popBlock();
        c.end();
        finishBoxedResult(call.meta());
    }

    private void emitDynamicStringReplace(
            HirExpr.FieldGet ds, HirExpr.Call call, HirCallTarget.Dynamic dyn) {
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
        emitDynamicMethodOnReceiverLocal(r, "replace", call.args(), dyn.binding(), line);
        ctx.popBlock();
        c.end();
        finishBoxedResult(call.meta());
    }

    private void emitDynamicCollectionRemove(
            HirExpr.FieldGet ds, HirExpr.Call call, HirCallTarget.Dynamic dyn) {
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
        emitDynamicMethodOnReceiverLocal(r, "remove", call.args(), dyn.binding(), line);
        ctx.popBlock();
        c.end();
        ctx.popBlock();
        c.end();
        ctx.popBlock();
        c.end();
        finishBoxedResult(call.meta());
    }

    private void finishBoxedResult(ExprMeta expected) {
        fe.ctx().stackKind = PrimitiveKind.NONE;
        if (expected.kind().isPrimitive()) {
            fe.convertStack(
                    PrimitiveKind.NONE, expected.kind(), expected.line(), expected.flagSet());
        }
    }

    private WasmProgramLinker.FuncInfo resolveDirectStaticCallee(HirExpr.Call call) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        int curStmt = ctx.currentTopLevelStmtIdx;
        HirExpr callee = call.receiver();
        while (callee instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply) {
            callee = a.operand();
        }
        if (callee instanceof HirExpr.FieldGet meg
                && meg.target() instanceof HirFieldTarget.ModuleExport me
                && meg.receiver() instanceof HirExpr.NameRead modNr) {
            if (fe.isShadowedInNsScope(modNr.name())
                    || (!modNr.definitelyDefined()
                            && !isDefinedBeforeStmt(ctx.modInfo, modNr.name(), curStmt))) {
                return null;
            }
            WasmProgramLinker.ModuleLinkInfo targetMod =
                    ctx.modInfo.immutableModuleImports.get(modNr.name());
            return targetMod != null
                    ? targetMod.immutableTopLevelFuncs.get(me.target().name())
                    : null;
        }
        if (callee instanceof HirExpr.FieldGet ds
                && ds.target() instanceof HirFieldTarget.DynamicMember dm
                && !dm.safe()) {
            WasmObjectSystem.ClassInfo ci = fe.members().resolveDirectImmutableClass(ds.receiver());
            return ci != null ? ci.immutableStaticMethods.get(dm.memberName()) : null;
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
            WasmProgramLinker.FuncInfo fi, HirExpr.Call call, HirCallTarget.Dynamic dyn) {
        if (fi.hasEnvParam || fi.hasThisParam) {
            return false;
        }
        HirFunction hf = fi.hir;
        LoweringTargets.ArgumentBinding binding = dyn.binding();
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
            if (a.name() != null
                    || a.spread()
                    || (a.value() instanceof HirExpr.Coerce sp
                            && sp.op() instanceof org.babblelang.ir.hir.CoerceOp.SpreadAdapt)) {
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

    private boolean emitDirectBuiltinCall(
            String name, HirExpr.Call call, HirCallTarget.Dynamic dyn) {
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
                        dyn.callSite() != null && dyn.callSite().argTexts().length > 0
                                ? dyn.callSite().argTexts()[0]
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
                return emitDirectConv(args, call, dyn, ops.fnConvByte, PrimitiveKind.BYTE);
            }
            case "short" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvShort, PrimitiveKind.SHORT);
            }
            case "int" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvInt, PrimitiveKind.INT);
            }
            case "long" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvLong, PrimitiveKind.LONG);
            }
            case "float16" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvFloat16, PrimitiveKind.FLOAT16);
            }
            case "bfloat16" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvBFloat16, PrimitiveKind.BFLOAT16);
            }
            case "float" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvFloat, PrimitiveKind.FLOAT);
            }
            case "double" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvDouble, PrimitiveKind.DOUBLE);
            }
            case "bool" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvBool, PrimitiveKind.BOOL);
            }
            case "char" -> {
                return emitDirectConv(args, call, dyn, ops.fnConvChar, PrimitiveKind.CHAR);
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
            List<HirCallArg> args,
            HirExpr.Call call,
            HirCallTarget.Dynamic dyn,
            int convFn,
            PrimitiveKind outKind) {
        if (args.size() != 1) {
            return false;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        String argText =
                dyn.callSite() != null && dyn.callSite().argTexts().length > 0
                        ? dyn.callSite().argTexts()[0]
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

    private void emitGenericCallExpr(HirExpr callee, List<HirExpr> args, ExprMeta expected) {
        int line = expected.line();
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
        finishBoxedResult(expected);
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
            ExprMeta expected) {
        int line = expected.line();
        fe.emitBoxed(callee);
        int fnLocal = checkCallableOnStackToLocal("$callee", "$calleeAny", line);
        emitGenericInvokeOnFnLocal(fnLocal, args, binding, line);
        finishBoxedResult(expected);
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

    public void emitOverloadDispatch(HirExpr.Call d, HirCallTarget.OverloadDispatch od) {
        overloads.emitOverloadDispatch(d, od);
    }

    // ---------------------------------------------------------------- Portable core
    // JavaConstructor & Wasm host import calls

    public void emitPortableJavaConstructorCall(
            HirExpr.Call call, HirCallTarget.JavaConstructor jc) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        String owner = jc.target().constructor().getDeclaringClass().getName();
        int line = call.meta().line();
        if (org.babblelang.analysis.model.CoreRuntimeTypes.isExceptionName(owner)) {
            if (!jc.pureStaticCallee() && call.receiver() != null) {
                fe.emitVoid(call.receiver());
            }
            int msgLocal = ctx.newLocal("$exMsg", WasmValType.refNull(ts.stringType));
            int causeLocal = ctx.newLocal("$exCause", ts.anyRef());
            if (call.args().size() >= 1) {
                emitFormatNullableToStringLocal(call.argExpr(0), msgLocal);
            }
            if (call.args().size() >= 2) {
                fe.emitBoxed(call.argExpr(1));
                c.localSet(causeLocal);
            }
            c.localGet(msgLocal).localGet(causeLocal).i32Const(line).call(rt.fnMakeExn);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        if ("java.lang.ArithmeticException".equals(owner)
                && jc.pureStaticCallee()
                && call.receiver() == null) {
            rt.emitStringLit(c, "java.lang.ArithmeticException: ");
            if (call.args().size() >= 1) {
                fe.emitBoxed(call.argExpr(0));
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

    public void emitSafeCall(HirExpr.Call sc, HirCallTarget.Safe safe) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = sc.meta().line();
        fe.emitBoxed(sc.receiver());
        int recv = ctx.newLocal("$scRecv", ts.anyRef());
        c.localTee(recv).refIsNull().if_(ts.anyRef()).refNull(ts.anyType).else_();
        ctx.pushBlock("safe_call");
        String m = safe.memberName();
        int extraEnds = 0;
        if ("length".equals(m) && sc.args().isEmpty()) {
            c.localGet(recv).refTest(ts.stringType).if_(ts.anyRef());
            ctx.pushBlock("sc_str_len");
            c.localGet(recv)
                    .refCast(ts.stringType)
                    .structGet(ts.stringType, 0)
                    .arrayLen()
                    .call(rt.fnBoxInt)
                    .else_();
            extraEnds = 1;
        } else if ("substring".equals(m) && (sc.args().size() == 1 || sc.args().size() == 2)) {
            c.localGet(recv).refTest(ts.stringType).if_(ts.anyRef());
            ctx.pushBlock("sc_str_sub");
            c.localGet(recv).refCast(ts.stringType);
            fe.emitAs(sc.args().get(0).value(), PrimitiveKind.INT);
            if (sc.args().size() == 1) {
                c.localGet(recv).refCast(ts.stringType).structGet(ts.stringType, 0).arrayLen();
            } else {
                fe.emitAs(sc.args().get(1).value(), PrimitiveKind.INT);
            }
            c.i32Const(line).call(linker.strings().fnSubstring).else_();
            extraEnds = 1;
        } else if ("isEmpty".equals(m) && sc.args().isEmpty()) {
            c.localGet(recv).refTest(ts.stringType).if_(ts.anyRef());
            ctx.pushBlock("sc_emp_str");
            c.localGet(recv)
                    .refCast(ts.stringType)
                    .structGet(ts.stringType, 0)
                    .arrayLen()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .call(rt.fnBoxBool)
                    .else_()
                    .localGet(recv)
                    .refTest(ts.listType)
                    .if_(ts.anyRef());
            ctx.pushBlock("sc_emp_list");
            c.localGet(recv)
                    .refCast(ts.listType)
                    .structGet(ts.listType, 1)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .call(rt.fnBoxBool)
                    .else_()
                    .localGet(recv)
                    .refTest(ts.setType)
                    .if_(ts.anyRef());
            ctx.pushBlock("sc_emp_set");
            c.localGet(recv)
                    .refCast(ts.setType)
                    .call(linker.collections().fnSetSize)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .call(rt.fnBoxBool)
                    .else_()
                    .localGet(recv)
                    .refTest(ts.mapType)
                    .if_(ts.anyRef());
            ctx.pushBlock("sc_emp_map");
            c.localGet(recv)
                    .refCast(ts.mapType)
                    .structGet(ts.mapType, 2)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .call(rt.fnBoxBool)
                    .else_();
            extraEnds = 4;
        } else if ("size".equals(m) && sc.args().isEmpty()) {
            c.localGet(recv).refTest(ts.arrayBaseType).if_(ts.anyRef());
            ctx.pushBlock("sc_sz_arr");
            c.localGet(recv)
                    .refCast(ts.arrayBaseType)
                    .call(linker.arrays().fnArraySize)
                    .call(rt.fnBoxInt)
                    .else_()
                    .localGet(recv)
                    .refTest(ts.listType)
                    .if_(ts.anyRef());
            ctx.pushBlock("sc_sz_list");
            c.localGet(recv)
                    .refCast(ts.listType)
                    .structGet(ts.listType, 1)
                    .call(rt.fnBoxInt)
                    .else_()
                    .localGet(recv)
                    .refTest(ts.setType)
                    .if_(ts.anyRef());
            ctx.pushBlock("sc_sz_set");
            c.localGet(recv)
                    .refCast(ts.setType)
                    .call(linker.collections().fnSetSize)
                    .call(rt.fnBoxInt)
                    .else_()
                    .localGet(recv)
                    .refTest(ts.mapType)
                    .if_(ts.anyRef());
            ctx.pushBlock("sc_sz_map");
            c.localGet(recv).refCast(ts.mapType).structGet(ts.mapType, 2).call(rt.fnBoxInt).else_();
            extraEnds = 4;
        } else if ("toString".equals(m) && sc.args().isEmpty()) {
            c.localGet(recv).call(rt.fnFormat);
            ctx.popBlock();
            c.end();
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        extraEnds += linker.slices().emitSafeCallArms(fe, recv, sc, safe, line);

        // A `?.` call on a portable core collection dispatches like its non-safe `jcall` (BIP032
        // round 23): the dynamic fallback below only knows Babble objects.
        if (sc.args().stream().allMatch(a -> a.name() == null)) {
            List<HirExpr> argVals = new java.util.ArrayList<>(sc.args().size());
            for (HirCallArg a : sc.args()) {
                argVals.add(a.value());
            }
            String[] kinds = {"list", "set", "map", "entry", "tuple"};
            int[] types = {ts.listType, ts.setType, ts.mapType, ts.entryType, ts.tupleType};
            for (int k = 0; k < kinds.length; k++) {
                if (!WasmCollectionEmitter.acceptsArity(kinds[k], m, argVals.size())) {
                    continue;
                }
                c.localGet(recv).refTest(types[k]).if_(ts.anyRef());
                ctx.pushBlock("sc_col_" + kinds[k]);
                if (fe.core()
                        .dispatchCollectionMethod(
                                kinds[k], m, () -> c.localGet(recv), argVals, line)) {
                    fe.convertStack(ctx.stackKind, PrimitiveKind.NONE, line);
                } else {
                    emitDynamicMethodOnReceiverLocal(recv, m, sc.args(), safe.binding(), line);
                }
                c.else_();
                extraEnds++;
            }
        }
        emitDynamicMethodOnReceiverLocal(recv, safe.memberName(), sc.args(), safe.binding(), line);

        for (int e = 0; e < extraEnds; e++) {
            ctx.popBlock();
            c.end();
        }
        ctx.popBlock();
        c.end();
        ctx.stackKind = PrimitiveKind.NONE;
    }
}
