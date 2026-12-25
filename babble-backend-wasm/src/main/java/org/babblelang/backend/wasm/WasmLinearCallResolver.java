package org.babblelang.backend.wasm;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.hir.HirLinearEscapePass;
import org.babblelang.runtime.wasm.WasmLinearCompareAndSliceEmitter;

/**
 * {@code BIP089-D11} / {@code BIP089-D12}: Closed-world direct call target resolvers, linear-array
 * use scanner, and supported operation predicate shared by {@link WasmLinearSpecializer} and {@link
 * WasmLinearOwnerSpecializer}.
 */
final class WasmLinearCallResolver {
    private WasmLinearCallResolver() {}

    static void scanUses(
            WasmProgramLinker linker,
            WasmLinearSpecializer spec,
            WasmProgramLinker.ModuleLinkInfo modInfo,
            WasmProgramLinker.FuncInfo currentFn,
            HirExpr expr,
            Set<Integer> tracked,
            Set<Integer> sliceVars,
            boolean ownedLocalPhase,
            Set<Integer> disqualified) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Literally lit -> scanDisqualifyAll(lit.body(), tracked, disqualified);
            case HirExpr.VarRead vr -> {
                if (vr.var() != null && tracked.contains(vr.var().id())) {
                    disqualified.add(vr.var().id());
                }
            }
            case HirExpr.Def d -> {
                if (d.var() != null
                        && sliceVars.contains(d.var().id())
                        && d.value() instanceof HirExpr.SliceOp so
                        && WasmLinearCompareAndSliceEmitter.isSliceCreationKind(so.kind())) {
                    for (HirExpr arg : so.args()) {
                        scanUses(
                                linker,
                                spec,
                                modInfo,
                                currentFn,
                                arg,
                                tracked,
                                sliceVars,
                                ownedLocalPhase,
                                disqualified);
                    }
                    return;
                }
                scanUses(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        d.value(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        disqualified);
            }
            case HirExpr.ArrayOp ao -> {
                boolean allowedRecv =
                        isSupportedLinearArrayOp(ao.kind())
                                && ao.receiver() instanceof HirExpr.VarRead vr
                                && vr.var() != null
                                && !sliceVars.contains(vr.var().id());
                if (!allowedRecv) {
                    scanUses(
                            linker,
                            spec,
                            modInfo,
                            currentFn,
                            ao.receiver(),
                            tracked,
                            sliceVars,
                            ownedLocalPhase,
                            disqualified);
                }
                for (int i = 0; i < ao.args().size(); i++) {
                    HirExpr arg = ao.args().get(i);
                    boolean allowedArg =
                            i == 0
                                    && (ao.kind() == LoweringTargets.ArrayOpKind.COPY_TO
                                            || ao.kind() == LoweringTargets.ArrayOpKind.EQUALS
                                            || ao.kind() == LoweringTargets.ArrayOpKind.MISMATCH)
                                    && arg instanceof HirExpr.VarRead avr
                                    && avr.var() != null
                                    && !sliceVars.contains(avr.var().id());
                    if (!allowedArg) {
                        scanUses(
                                linker,
                                spec,
                                modInfo,
                                currentFn,
                                arg,
                                tracked,
                                sliceVars,
                                ownedLocalPhase,
                                disqualified);
                    }
                }
            }
            case HirExpr.SliceOp so -> {
                if (so.kind() == LoweringTargets.SliceOpKind.DOT_RAW
                        || so.kind() == LoweringTargets.SliceOpKind.SCALE_RAW
                        || so.kind() == LoweringTargets.SliceOpKind.AXPY_RAW) {
                    boolean allowedRecv =
                            so.receiver() instanceof HirExpr.VarRead vr
                                    && vr.var() != null
                                    && !sliceVars.contains(vr.var().id());
                    if (!allowedRecv) {
                        scanUses(
                                linker,
                                spec,
                                modInfo,
                                currentFn,
                                so.receiver(),
                                tracked,
                                sliceVars,
                                ownedLocalPhase,
                                disqualified);
                    }
                    for (int i = 0; i < so.args().size(); i++) {
                        HirExpr arg = so.args().get(i);
                        boolean allowedArg =
                                ((so.kind() == LoweringTargets.SliceOpKind.DOT_RAW && i == 2)
                                                || (so.kind()
                                                                == LoweringTargets.SliceOpKind
                                                                        .AXPY_RAW
                                                        && i == 3))
                                        && arg instanceof HirExpr.VarRead avr
                                        && avr.var() != null
                                        && !sliceVars.contains(avr.var().id());
                        if (!allowedArg) {
                            scanUses(
                                    linker,
                                    spec,
                                    modInfo,
                                    currentFn,
                                    arg,
                                    tracked,
                                    sliceVars,
                                    ownedLocalPhase,
                                    disqualified);
                        }
                    }
                    return;
                }
                if (WasmLinearCompareAndSliceEmitter.isSupportedLinearSliceConsumerKind(
                        so.kind())) {
                    scanSliceOperand(
                            linker,
                            spec,
                            modInfo,
                            currentFn,
                            so.receiver(),
                            tracked,
                            sliceVars,
                            ownedLocalPhase,
                            disqualified);
                    for (int i = 0; i < so.args().size(); i++) {
                        HirExpr arg = so.args().get(i);
                        if (i == 0
                                && (so.kind() == LoweringTargets.SliceOpKind.MISMATCH
                                        || so.kind() == LoweringTargets.SliceOpKind.EQUALS)) {
                            scanSliceOperand(
                                    linker,
                                    spec,
                                    modInfo,
                                    currentFn,
                                    arg,
                                    tracked,
                                    sliceVars,
                                    ownedLocalPhase,
                                    disqualified);
                        } else if (i == 0
                                && so.kind() == LoweringTargets.SliceOpKind.COPY_TO
                                && arg instanceof HirExpr.VarRead) {
                            // Linear COPY_TO destination (array or slice slot) is allowed!
                        } else {
                            scanUses(
                                    linker,
                                    spec,
                                    modInfo,
                                    currentFn,
                                    arg,
                                    tracked,
                                    sliceVars,
                                    ownedLocalPhase,
                                    disqualified);
                        }
                    }
                    return;
                }
                scanUses(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        so.receiver(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        disqualified);
                for (HirExpr arg : so.args()) {
                    scanUses(
                            linker,
                            spec,
                            modInfo,
                            currentFn,
                            arg,
                            tracked,
                            sliceVars,
                            ownedLocalPhase,
                            disqualified);
                }
            }
            case HirExpr.DirectBabbleCall call -> {
                WasmProgramLinker.FuncInfo callee = resolveDirectBabbleCall(linker, modInfo, call);
                scanUses(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        call.callee(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        disqualified);
                scanCallArgs(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        callee,
                        call.args(),
                        null,
                        call.binding(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        false,
                        disqualified);
            }
            case HirExpr.DirectStaticMethodCall call -> {
                WasmProgramLinker.FuncInfo callee =
                        resolveDirectStaticMethodCall(linker, modInfo, call);
                scanUses(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        call.receiver(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        disqualified);
                scanCallArgs(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        callee,
                        call.args(),
                        null,
                        call.binding(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        false,
                        disqualified);
            }
            case HirExpr.DirectThisMethodCall call -> {
                WasmProgramLinker.FuncInfo callee =
                        resolveDirectThisMethodCall(linker, modInfo, call);
                scanUses(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        call.receiver(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        disqualified);
                scanCallArgs(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        callee,
                        null,
                        call.args(),
                        call.binding(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        false,
                        disqualified);
            }
            case HirExpr.InterfaceCall call -> {
                WasmProgramLinker.FuncInfo callee = resolveSingleImplInterfaceCall(linker, call);
                scanUses(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        call.receiver(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        disqualified);
                scanCallArgs(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        callee,
                        call.args(),
                        null,
                        call.binding(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        false,
                        disqualified);
            }
            case HirExpr.SelfRecurseCall call -> {
                WasmProgramLinker.FuncInfo callee = modInfo.functions.get(call.functionId());
                scanCallArgs(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        callee,
                        call.args(),
                        null,
                        call.binding(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        false,
                        disqualified);
            }
            case HirExpr.SelfTailCall call -> {
                WasmProgramLinker.FuncInfo callee = modInfo.functions.get(call.functionId());
                scanCallArgs(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        callee,
                        null,
                        call.args(),
                        call.binding(),
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        true,
                        disqualified);
            }
            default ->
                    HirRewriter.rewriteChildren(
                            expr,
                            child -> {
                                scanUses(
                                        linker,
                                        spec,
                                        modInfo,
                                        currentFn,
                                        child,
                                        tracked,
                                        sliceVars,
                                        ownedLocalPhase,
                                        disqualified);
                                return child;
                            });
        }
    }

    private static void scanSliceOperand(
            WasmProgramLinker linker,
            WasmLinearSpecializer spec,
            WasmProgramLinker.ModuleLinkInfo modInfo,
            WasmProgramLinker.FuncInfo currentFn,
            HirExpr expr,
            Set<Integer> tracked,
            Set<Integer> sliceVars,
            boolean ownedLocalPhase,
            Set<Integer> disqualified) {
        if (expr instanceof HirExpr.VarRead vr
                && vr.var() != null
                && sliceVars.contains(vr.var().id())) {
            return;
        }
        if (expr instanceof HirExpr.SliceOp inner
                && WasmLinearCompareAndSliceEmitter.isSliceCreationKind(inner.kind())
                && HirLinearEscapePass.isSupportedPrimitive(inner.elemKind())
                && inner.receiver() instanceof HirExpr.VarRead) {
            for (HirExpr a : inner.args()) {
                scanUses(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        a,
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        disqualified);
            }
            return;
        }
        scanUses(
                linker,
                spec,
                modInfo,
                currentFn,
                expr,
                tracked,
                sliceVars,
                ownedLocalPhase,
                disqualified);
    }

    private static void scanCallArgs(
            WasmProgramLinker linker,
            WasmLinearSpecializer spec,
            WasmProgramLinker.ModuleLinkInfo modInfo,
            WasmProgramLinker.FuncInfo currentFn,
            WasmProgramLinker.FuncInfo callee,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            Set<Integer> tracked,
            Set<Integer> sliceVars,
            boolean ownedLocalPhase,
            boolean isSelfTailCall,
            Set<Integer> disqualified) {
        boolean identity = binding == null || binding.isIdentityPositional();
        int allowed = (callee != null && identity) ? spec.eligibleParamMask(callee) : 0;
        int n = plainArgs != null ? plainArgs.size() : callArgs.size();
        for (int i = 0; i < n; i++) {
            HirExpr arg = plainArgs != null ? plainArgs.get(i) : callArgs.get(i).value();
            boolean allowLinearArg =
                    !(ownedLocalPhase && isSelfTailCall)
                            && i < 30
                            && (allowed & (1 << i)) != 0
                            && arg instanceof HirExpr.VarRead vr
                            && vr.var() != null
                            && !sliceVars.contains(vr.var().id());
            if (!allowLinearArg) {
                scanUses(
                        linker,
                        spec,
                        modInfo,
                        currentFn,
                        arg,
                        tracked,
                        sliceVars,
                        ownedLocalPhase,
                        disqualified);
            }
        }
    }

    private static void scanDisqualifyAll(
            HirExpr expr, Set<Integer> tracked, Set<Integer> disqualified) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarRead vr
                && vr.var() != null
                && tracked.contains(vr.var().id())) {
            disqualified.add(vr.var().id());
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanDisqualifyAll(child, tracked, disqualified);
                    return child;
                });
    }

    static boolean isSupportedLinearArrayOp(LoweringTargets.ArrayOpKind kind) {
        return switch (kind) {
            case SIZE,
                    GET,
                    SET,
                    FILL,
                    FILL_ALL,
                    FILL_RANGE,
                    COPY_TO,
                    EQUALS,
                    MISMATCH,
                    GET_U8,
                    GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I16_LE,
                    SET_I16_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F32_LE,
                    SET_F32_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    true;
            default -> false;
        };
    }

    static WasmProgramLinker.FuncInfo resolveDirectBabbleCall(
            WasmProgramLinker linker,
            WasmProgramLinker.ModuleLinkInfo modInfo,
            HirExpr.DirectBabbleCall call) {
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
                return extMod.immutableTopLevelFuncs.get(lookupKey);
            }
            return null;
        }
        return modInfo.functions.get(call.targetFunctionId());
    }

    static WasmProgramLinker.FuncInfo resolveDirectStaticMethodCall(
            WasmProgramLinker linker,
            WasmProgramLinker.ModuleLinkInfo modInfo,
            HirExpr.DirectStaticMethodCall call) {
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
            fi = modInfo.functions.get(call.targetFunctionId());
        }
        if (fi == null || fi.hasEnvParam || fi.hasThisParam) {
            return null;
        }
        return fi;
    }

    static WasmProgramLinker.FuncInfo resolveDirectThisMethodCall(
            WasmProgramLinker linker,
            WasmProgramLinker.ModuleLinkInfo modInfo,
            HirExpr.DirectThisMethodCall call) {
        WasmObjectSystem.ClassInfo ci =
                linker.objects()
                        .resolveClass(
                                modInfo.index,
                                call.classId(),
                                call.classTypeId(),
                                call.externalClassJvmName());
        if (ci == null) return null;
        int fnId = call.targetFunctionId();
        WasmProgramLinker.FuncInfo mfi = fnId >= 0 ? ci.modInfo.functions.get(fnId) : null;
        if (mfi == null && call.overloadAltIndex() >= 0) {
            List<Integer> ovIds = ci.hir.overloadMethodFunctionIds().get(call.memberName());
            if (ovIds != null && call.overloadAltIndex() < ovIds.size()) {
                mfi = ci.modInfo.functions.get(ovIds.get(call.overloadAltIndex()));
            }
        }
        if (mfi == null) {
            Integer mId = ci.hir.methodFunctionIds().get(call.memberName());
            if (mId != null) {
                mfi = ci.modInfo.functions.get(mId);
            }
        }
        if (mfi == null || mfi.hir.packRestIndex() >= 0) return null;
        return mfi;
    }

    static WasmProgramLinker.FuncInfo resolveSingleImplInterfaceCall(
            WasmProgramLinker linker, HirExpr.InterfaceCall call) {
        WasmObjectSystem.IfaceInfo ii = linker.objects().ifaceByTypeId(call.interfaceTypeId());
        if (ii == null) return null;
        WasmObjectSystem.ITableSlot slot = ii.slotByName.get(call.memberName());
        if (slot == null) {
            for (String supId : ii.allSuperIfaceIds) {
                WasmObjectSystem.IfaceInfo sup = linker.objects().ifaceByTypeId(supId);
                if (sup != null && sup.slotByName.containsKey(call.memberName())) {
                    ii = sup;
                    slot = sup.slotByName.get(call.memberName());
                    break;
                }
            }
        }
        if (slot == null || ii.implementers.size() != 1) return null;
        WasmObjectSystem.ClassInfo onlyImpl = ii.implementers.get(0);
        WasmProgramLinker.FuncInfo mfi;
        if (slot.unboxedCompanion() != null) {
            Integer unbId = onlyImpl.hir.unboxedMethodFunctionIds().get(slot.memberName());
            mfi = unbId != null ? onlyImpl.modInfo.functions.get(unbId) : null;
        } else {
            mfi =
                    linker.objects()
                            .findClassOrDefaultImpl(
                                    onlyImpl,
                                    ii,
                                    slot.memberName(),
                                    slot.overloadAltIndex(),
                                    slot.sig());
        }
        if (mfi == null
                || mfi.hir.packRestIndex() >= 0
                || mfi.hir.effectiveRestIndex() != slot.sig().restIndex()) {
            return null;
        }
        return mfi;
    }
}
