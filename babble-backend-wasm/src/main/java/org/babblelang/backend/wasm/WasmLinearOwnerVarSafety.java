package org.babblelang.backend.wasm;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.backend.wasm.WasmLinearOwnerAliasAnalysis.AliasInfo;
import org.babblelang.backend.wasm.WasmLinearOwnerAliasAnalysis.ChainMatch;
import org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.LinearFieldSpec;
import org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.OwnerClassSpec;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.opt.hir.HirLinearEscapePass;
import org.babblelang.runtime.wasm.WasmLinearCompareAndSliceEmitter;

/**
 * {@code BIP089-D12} / {@code BIP089-I8}: Local-owner and owner-parameter escape verifier for
 * {@link WasmLinearOwnerSpecializer}.
 */
final class WasmLinearOwnerVarSafety {
    private final WasmLinearSpecializer linSpec;
    private final Map<WasmProgramLinker.FuncInfo, Map<Integer, OwnerClassSpec>> eligibleOwnerParams;

    WasmLinearOwnerVarSafety(
            WasmLinearSpecializer linSpec,
            Map<WasmProgramLinker.FuncInfo, Map<Integer, OwnerClassSpec>> eligibleOwnerParams) {
        this.linSpec = linSpec;
        this.eligibleOwnerParams = eligibleOwnerParams;
    }

    boolean isOwnerVarSafeInBody(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            List<HirExpr> body,
            int varId,
            OwnerClassSpec spec,
            boolean isOwnedLocal) {
        Map<Integer, ChainMatch> subAliases =
                WasmLinearOwnerAliasAnalysis.collectSubAliases(body, varId, spec);
        Map<Integer, AliasInfo> aliases =
                WasmLinearOwnerAliasAnalysis.collectSafeAliases(body, varId, spec, subAliases);
        boolean[] ok = {true};
        for (int i = 0; i < body.size(); i++) {
            boolean resultUsed = (i == body.size() - 1);
            scanOwnerVarExpr(
                    modInfo,
                    body.get(i),
                    varId,
                    spec,
                    isOwnedLocal,
                    resultUsed,
                    aliases,
                    subAliases,
                    ok);
            if (!ok[0]) return false;
        }
        return true;
    }

    private void scanOwnerVarExpr(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            HirExpr expr,
            int varId,
            OwnerClassSpec spec,
            boolean isOwnedLocal,
            boolean resultUsed,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases,
            boolean[] ok) {
        if (expr == null || !ok[0]) return;
        switch (expr) {
            case HirExpr.Literally lit -> {
                if (WasmLinearOwnerAliasAnalysis.containsVarOrAliasRead(
                        lit.body(), varId, aliases, subAliases)) {
                    ok[0] = false;
                }
            }
            case HirExpr.Def d -> {
                if (d.var() != null
                        && (aliases.containsKey(d.var().id())
                                || subAliases.containsKey(d.var().id()))) {
                    return;
                }
                scanOwnerVarExpr(
                        modInfo,
                        d.value(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.VarRead vr -> {
                if (vr.var() != null
                        && (vr.var().id() == varId
                                || aliases.containsKey(vr.var().id())
                                || subAliases.containsKey(vr.var().id()))) {
                    ok[0] = false;
                }
            }
            case HirExpr.VarAssign va -> {
                if (va.var() != null
                        && (va.var().id() == varId
                                || aliases.containsKey(va.var().id())
                                || subAliases.containsKey(va.var().id()))) {
                    ok[0] = false;
                }
                scanOwnerVarExpr(
                        modInfo,
                        va.value(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.FieldGet g when g.target() instanceof HirFieldTarget.ThisField tf -> {
                ChainMatch cm =
                        WasmLinearOwnerAliasAnalysis.resolveVarChain(
                                g.receiver(), varId, spec, subAliases);
                if (cm != null
                        && WasmLinearOwnerSpecializer.matchesClassField(
                                tf.classId(), tf.memberIndex(), tf.memberName(), cm.spec().ci())) {
                    int m = tf.memberIndex();
                    if (cm.spec().linearFields().containsKey(m)
                            || cm.spec().ownedSubs().containsKey(m)) {
                        ok[0] = false;
                    }
                    return;
                }
                scanOwnerVarExpr(
                        modInfo,
                        g.receiver(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.FieldSet a when a.target() instanceof HirFieldTarget.ThisField tf -> {
                ChainMatch cm =
                        WasmLinearOwnerAliasAnalysis.resolveVarChain(
                                a.receiver(), varId, spec, subAliases);
                if (cm != null
                        && WasmLinearOwnerSpecializer.matchesClassField(
                                tf.classId(), tf.memberIndex(), tf.memberName(), cm.spec().ci())) {
                    int m = tf.memberIndex();
                    if (cm.spec().ownedSubs().containsKey(m)) {
                        ok[0] = false;
                        return;
                    }
                    LinearFieldSpec lf = cm.spec().linearFields().get(m);
                    if (lf != null) {
                        boolean validOp = a.operator() == null || "=".equals(a.operator());
                        if (!resultUsed && validOp && a.value() instanceof HirExpr.Intrinsic in) {
                            if (in.op() instanceof HirIntrinsic.ArrayCreate ac
                                    && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                                    && in.args().size() == 1
                                    && ac.elemKind() == lf.elemKind()) {
                                scanOwnerVarExpr(
                                        modInfo,
                                        in.args().get(0),
                                        varId,
                                        spec,
                                        isOwnedLocal,
                                        true,
                                        aliases,
                                        subAliases,
                                        ok);
                                return;
                            }
                            if (in.op() instanceof HirIntrinsic.ArrayOp ao
                                    && ao.kind() == LoweringTargets.ArrayOpKind.COPY_OF
                                    && in.args().size() == 1
                                    && WasmLinearOwnerAliasAnalysis.matchesCopyOfSource(
                                            in.receiver(), a.receiver(), m, aliases)) {
                                scanOwnerVarExpr(
                                        modInfo,
                                        in.args().get(0),
                                        varId,
                                        spec,
                                        isOwnedLocal,
                                        true,
                                        aliases,
                                        subAliases,
                                        ok);
                                return;
                            }
                        }
                        ok[0] = false;
                        return;
                    }
                    scanOwnerVarExpr(
                            modInfo,
                            a.value(),
                            varId,
                            spec,
                            isOwnedLocal,
                            true,
                            aliases,
                            subAliases,
                            ok);
                    return;
                }
                scanOwnerVarExpr(
                        modInfo,
                        a.receiver(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
                scanOwnerVarExpr(
                        modInfo,
                        a.value(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayOp ao -> {
                boolean allowedRecv =
                        (WasmLinearSpecializer.isSupportedLinearArrayOpPublic(ao.kind())
                                        || ao.kind() == LoweringTargets.ArrayOpKind.COPY_OF)
                                && WasmLinearOwnerAliasAnalysis.isVarLinearFieldOrAlias(
                                        in.receiver(), varId, spec, aliases, subAliases);
                if (!allowedRecv) {
                    scanOwnerVarExpr(
                            modInfo,
                            in.receiver(),
                            varId,
                            spec,
                            isOwnedLocal,
                            true,
                            aliases,
                            subAliases,
                            ok);
                }
                for (int i = 0; i < in.args().size(); i++) {
                    HirExpr arg = in.args().get(i);
                    boolean allowedArg =
                            i == 0
                                    && (ao.kind() == LoweringTargets.ArrayOpKind.COPY_TO
                                            || ao.kind() == LoweringTargets.ArrayOpKind.EQUALS
                                            || ao.kind() == LoweringTargets.ArrayOpKind.MISMATCH)
                                    && WasmLinearOwnerAliasAnalysis.isVarLinearFieldOrAlias(
                                            arg, varId, spec, aliases, subAliases);
                    if (!allowedArg) {
                        scanOwnerVarExpr(
                                modInfo,
                                arg,
                                varId,
                                spec,
                                isOwnedLocal,
                                true,
                                aliases,
                                subAliases,
                                ok);
                    }
                }
            }
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.SliceOp so -> {
                if (WasmLinearCompareAndSliceEmitter.isSupportedLinearSliceConsumerKind(
                        so.kind())) {
                    scanOwnerVarSliceOperand(
                            modInfo,
                            in.receiver(),
                            varId,
                            spec,
                            isOwnedLocal,
                            aliases,
                            subAliases,
                            ok);
                    for (int i = 0; i < in.args().size(); i++) {
                        HirExpr arg = in.args().get(i);
                        if (i == 0
                                && (so.kind() == LoweringTargets.SliceOpKind.MISMATCH
                                        || so.kind() == LoweringTargets.SliceOpKind.EQUALS)) {
                            scanOwnerVarSliceOperand(
                                    modInfo,
                                    arg,
                                    varId,
                                    spec,
                                    isOwnedLocal,
                                    aliases,
                                    subAliases,
                                    ok);
                        } else if (i == 0
                                && so.kind() == LoweringTargets.SliceOpKind.COPY_TO
                                && WasmLinearOwnerAliasAnalysis.isVarLinearFieldOrAlias(
                                        arg, varId, spec, aliases, subAliases)) {
                            // Allowed linear dst
                        } else {
                            scanOwnerVarExpr(
                                    modInfo,
                                    arg,
                                    varId,
                                    spec,
                                    isOwnedLocal,
                                    true,
                                    aliases,
                                    subAliases,
                                    ok);
                        }
                    }
                    return;
                }
                scanOwnerVarExpr(
                        modInfo,
                        in.receiver(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
                for (HirExpr arg : in.args()) {
                    scanOwnerVarExpr(
                            modInfo, arg, varId, spec, isOwnedLocal, true, aliases, subAliases, ok);
                }
            }
            case HirExpr.Call call
                    when call.target() instanceof HirCallTarget.DirectThisMethod dtm -> {
                WasmProgramLinker.FuncInfo callee =
                        linSpec.resolveDirectThisMethodCallPublic(modInfo, dtm);
                ChainMatch recvMatch =
                        WasmLinearOwnerAliasAnalysis.resolveVarChain(
                                call.receiver(), varId, spec, subAliases);
                if (recvMatch != null) {
                    if (callee == null || !recvMatch.spec().isLinearSafeMethod(callee)) {
                        ok[0] = false;
                        return;
                    }
                } else {
                    scanOwnerVarExpr(
                            modInfo,
                            call.receiver(),
                            varId,
                            spec,
                            isOwnedLocal,
                            true,
                            aliases,
                            subAliases,
                            ok);
                }
                scanOwnerVarCallArgs(
                        modInfo,
                        callee,
                        null,
                        call.args(),
                        dtm.binding(),
                        varId,
                        spec,
                        false,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.Call call when call.target() instanceof HirCallTarget.DirectBabble db -> {
                WasmProgramLinker.FuncInfo callee =
                        linSpec.resolveDirectBabbleCallPublic(modInfo, db);
                scanOwnerVarExpr(
                        modInfo,
                        call.receiver(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
                scanOwnerVarCallArgs(
                        modInfo,
                        callee,
                        null,
                        call.args(),
                        db.binding(),
                        varId,
                        spec,
                        false,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.Call call
                    when call.target() instanceof HirCallTarget.DirectStaticMethod dsm -> {
                WasmProgramLinker.FuncInfo callee =
                        linSpec.resolveDirectStaticMethodCallPublic(modInfo, dsm);
                scanOwnerVarExpr(
                        modInfo,
                        call.receiver(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
                scanOwnerVarCallArgs(
                        modInfo,
                        callee,
                        null,
                        call.args(),
                        dsm.binding(),
                        varId,
                        spec,
                        false,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.Call call when call.target() instanceof HirCallTarget.Interface ic -> {
                WasmProgramLinker.FuncInfo callee =
                        linSpec.resolveSingleImplInterfaceCallPublic(ic);
                scanOwnerVarExpr(
                        modInfo,
                        call.receiver(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
                scanOwnerVarCallArgs(
                        modInfo,
                        callee,
                        null,
                        call.args(),
                        ic.binding(),
                        varId,
                        spec,
                        false,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.Call call when call.target() instanceof HirCallTarget.SelfRecurse sr -> {
                WasmProgramLinker.FuncInfo callee = modInfo.functions.get(sr.functionId());
                scanOwnerVarCallArgs(
                        modInfo,
                        callee,
                        null,
                        call.args(),
                        sr.binding(),
                        varId,
                        spec,
                        false,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.SelfTailCall call -> {
                WasmProgramLinker.FuncInfo callee = modInfo.functions.get(call.functionId());
                scanOwnerVarCallArgs(
                        modInfo,
                        callee,
                        null,
                        call.args(),
                        call.binding(),
                        varId,
                        spec,
                        isOwnedLocal,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.Block b -> {
                List<HirExpr> ss = b.statements();
                for (int i = 0; i < ss.size(); i++) {
                    scanOwnerVarExpr(
                            modInfo,
                            ss.get(i),
                            varId,
                            spec,
                            isOwnedLocal,
                            resultUsed && i == ss.size() - 1,
                            aliases,
                            subAliases,
                            ok);
                }
            }
            case HirExpr.If iff -> {
                scanOwnerVarExpr(
                        modInfo,
                        iff.cond(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
                scanOwnerVarExpr(
                        modInfo,
                        iff.thenBranch(),
                        varId,
                        spec,
                        isOwnedLocal,
                        resultUsed,
                        aliases,
                        subAliases,
                        ok);
                if (iff.elseBranch() != null) {
                    scanOwnerVarExpr(
                            modInfo,
                            iff.elseBranch(),
                            varId,
                            spec,
                            isOwnedLocal,
                            resultUsed,
                            aliases,
                            subAliases,
                            ok);
                }
            }
            case HirExpr.While w -> {
                scanOwnerVarExpr(
                        modInfo,
                        w.cond(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
                scanOwnerVarExpr(
                        modInfo,
                        w.body(),
                        varId,
                        spec,
                        isOwnedLocal,
                        false,
                        aliases,
                        subAliases,
                        ok);
            }
            case HirExpr.For f -> {
                scanOwnerVarExpr(
                        modInfo,
                        f.iterable(),
                        varId,
                        spec,
                        isOwnedLocal,
                        true,
                        aliases,
                        subAliases,
                        ok);
                for (HirExpr s : f.body()) {
                    scanOwnerVarExpr(
                            modInfo, s, varId, spec, isOwnedLocal, false, aliases, subAliases, ok);
                }
            }
            default ->
                    expr.forEachChild(child -> {
                        scanOwnerVarExpr(
                                modInfo,
                                child,
                                varId,
                                spec,
                                isOwnedLocal,
                                true,
                                aliases,
                                subAliases,
                                ok);
                    });
        }
    }

    private void scanOwnerVarSliceOperand(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            HirExpr expr,
            int varId,
            OwnerClassSpec spec,
            boolean isOwnedLocal,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases,
            boolean[] ok) {
        if (expr instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.SliceOp inner
                && WasmLinearCompareAndSliceEmitter.isSliceCreationKind(inner.kind())
                && HirLinearEscapePass.isSupportedPrimitive(inner.elemKind())
                && WasmLinearOwnerAliasAnalysis.isVarLinearFieldOrAlias(
                        in.receiver(), varId, spec, aliases, subAliases)) {
            for (HirExpr a : in.args()) {
                scanOwnerVarExpr(
                        modInfo, a, varId, spec, isOwnedLocal, true, aliases, subAliases, ok);
            }
            return;
        }
        scanOwnerVarExpr(modInfo, expr, varId, spec, isOwnedLocal, true, aliases, subAliases, ok);
    }

    private void scanOwnerVarCallArgs(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            WasmProgramLinker.FuncInfo callee,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            int varId,
            OwnerClassSpec spec,
            boolean disallowTailOwned,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases,
            boolean[] ok) {
        boolean identity = binding == null || binding.isIdentityPositional();
        int allowedLin =
                (callee != null && identity && !disallowTailOwned)
                        ? linSpec.eligibleParamMask(callee)
                        : 0;
        Map<Integer, OwnerClassSpec> allowedOwn =
                (callee != null && identity && !disallowTailOwned)
                        ? eligibleOwnerParams.getOrDefault(callee, Map.of())
                        : Map.of();
        int n = plainArgs != null ? plainArgs.size() : callArgs.size();
        for (int i = 0; i < n; i++) {
            HirExpr arg = plainArgs != null ? plainArgs.get(i) : callArgs.get(i).value();
            if (WasmLinearOwnerAliasAnalysis.isVarLinearFieldOrAlias(
                            arg, varId, spec, aliases, subAliases)
                    && i < 30
                    && (allowedLin & (1 << i)) != 0) {
                continue;
            }
            ChainMatch argMatch =
                    WasmLinearOwnerAliasAnalysis.resolveVarChain(arg, varId, spec, subAliases);
            if (argMatch != null && allowedOwn.get(i) == argMatch.spec()) {
                continue;
            }
            scanOwnerVarExpr(
                    modInfo, arg, varId, spec, disallowTailOwned, true, aliases, subAliases, ok);
        }
    }
}
