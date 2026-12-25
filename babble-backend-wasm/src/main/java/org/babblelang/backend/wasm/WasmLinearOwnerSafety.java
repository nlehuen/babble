package org.babblelang.backend.wasm;

import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * {@code BIP089-D12} / {@code BIP089-I8}: Class-body, constructor, and method safety checker for
 * {@link WasmLinearOwnerSpecializer}; delegates local/parameter owner verification to {@link
 * WasmLinearOwnerVarSafety} and chain/alias analysis to {@link WasmLinearOwnerAliasAnalysis}.
 */
final class WasmLinearOwnerSafety {
    private final WasmLinearSpecializer linSpec;
    private final Map<WasmProgramLinker.FuncInfo, Map<Integer, OwnerClassSpec>> eligibleOwnerParams;
    private final WasmLinearOwnerVarSafety varSafety;

    WasmLinearOwnerSafety(
            WasmLinearSpecializer linSpec,
            Map<WasmProgramLinker.FuncInfo, Map<Integer, OwnerClassSpec>> eligibleOwnerParams) {
        this.linSpec = linSpec;
        this.eligibleOwnerParams = eligibleOwnerParams;
        this.varSafety = new WasmLinearOwnerVarSafety(linSpec, eligibleOwnerParams);
    }

    boolean isOwnerVarSafeInBody(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            List<HirExpr> body,
            int varId,
            OwnerClassSpec spec,
            boolean isOwnedLocal) {
        return varSafety.isOwnerVarSafeInBody(modInfo, body, varId, spec, isOwnedLocal);
    }

    void checkOwnerBody(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            OwnerClassSpec spec,
            List<HirExpr> stmts,
            boolean isClassBodyInit,
            Set<Integer> badFields,
            Set<Integer> badSubs,
            boolean[] selfCallRejected) {
        Map<Integer, ChainMatch> subAliases =
                isClassBodyInit
                        ? Map.of()
                        : WasmLinearOwnerAliasAnalysis.collectSubAliases(stmts, -1, spec);
        Map<Integer, AliasInfo> aliases =
                isClassBodyInit
                        ? Map.of()
                        : WasmLinearOwnerAliasAnalysis.collectSafeAliases(
                                stmts, -1, spec, subAliases);
        for (int i = 0; i < stmts.size(); i++) {
            boolean resultUsed = !isClassBodyInit && (i == stmts.size() - 1);
            scanOwnerExpr(
                    modInfo,
                    spec,
                    stmts.get(i),
                    resultUsed,
                    isClassBodyInit,
                    aliases,
                    subAliases,
                    badFields,
                    badSubs,
                    selfCallRejected);
        }
    }

    private void scanOwnerExpr(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            OwnerClassSpec spec,
            HirExpr expr,
            boolean resultUsed,
            boolean isClassBodyInit,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases,
            Set<Integer> badFields,
            Set<Integer> badSubs,
            boolean[] selfCallRejected) {
        if (expr == null) return;
        switch (expr) {
            case HirExpr.Literally lit ->
                    disqualifyAllOwnerFields(
                            lit.body(), spec, aliases, subAliases, badFields, badSubs);
            case HirExpr.VarRead vr -> {
                if (vr.var() != null) {
                    AliasInfo ai = aliases.get(vr.var().id());
                    if (ai != null) {
                        WasmLinearOwnerAliasAnalysis.markAliasBad(ai, badFields, badSubs);
                    }
                    ChainMatch sm = subAliases.get(vr.var().id());
                    if (sm != null && sm.rootSubMember() >= 0) badSubs.add(sm.rootSubMember());
                }
            }
            case HirExpr.Def d -> {
                if (isClassBodyInit
                        && d.target() != null
                        && d.target().kind() == LoweringTargets.DefKind.MEMBER) {
                    int m = d.target().index();
                    if (spec.linearFields().containsKey(m)
                            && d.value() instanceof HirExpr.Intrinsic in
                            && in.op() instanceof HirIntrinsic.ArrayCreate ac
                            && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                            && in.args().size() == 1) {
                        scanOwnerExpr(
                                modInfo,
                                spec,
                                in.args().get(0),
                                true,
                                false,
                                aliases,
                                subAliases,
                                badFields,
                                badSubs,
                                selfCallRejected);
                        return;
                    }
                    if (spec.ownedSubs().containsKey(m)
                            && d.value() instanceof HirExpr.DirectNew dn) {
                        for (HirExpr a : dn.args()) {
                            scanOwnerExpr(
                                    modInfo,
                                    spec,
                                    a,
                                    true,
                                    false,
                                    aliases,
                                    subAliases,
                                    badFields,
                                    badSubs,
                                    selfCallRejected);
                        }
                        return;
                    }
                }
                if (d.var() != null
                        && (aliases.containsKey(d.var().id())
                                || subAliases.containsKey(d.var().id()))) {
                    return;
                }
                scanOwnerExpr(
                        modInfo,
                        spec,
                        d.value(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
            }
            case HirExpr.FieldGet g when g.target() instanceof HirFieldTarget.ThisField tf -> {
                ChainMatch cm =
                        WasmLinearOwnerAliasAnalysis.resolveThisChain(
                                g.receiver(), spec, subAliases);
                if (cm != null
                        && WasmLinearOwnerSpecializer.matchesClassField(
                                tf.classId(), tf.memberIndex(), tf.memberName(), cm.spec().ci())) {
                    int m = tf.memberIndex();
                    if (cm.spec().linearFields().containsKey(m)
                            || cm.spec().ownedSubs().containsKey(m)) {
                        if (cm.rootSubMember() >= 0) {
                            badSubs.add(cm.rootSubMember());
                        } else if (cm.spec().linearFields().containsKey(m)) {
                            badFields.add(m);
                        } else {
                            badSubs.add(m);
                        }
                    }
                } else {
                    scanOwnerExpr(
                            modInfo,
                            spec,
                            g.receiver(),
                            true,
                            false,
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                }
            }
            case HirExpr.FieldSet a when a.target() instanceof HirFieldTarget.ThisField tf -> {
                ChainMatch cm =
                        WasmLinearOwnerAliasAnalysis.resolveThisChain(
                                a.receiver(), spec, subAliases);
                if (cm != null
                        && WasmLinearOwnerSpecializer.matchesClassField(
                                tf.classId(), tf.memberIndex(), tf.memberName(), cm.spec().ci())) {
                    int m = tf.memberIndex();
                    if (cm.spec().ownedSubs().containsKey(m)) {
                        badSubs.add(cm.rootSubMember() >= 0 ? cm.rootSubMember() : m);
                    }
                    LinearFieldSpec lf = cm.spec().linearFields().get(m);
                    if (lf != null) {
                        boolean validOp = a.operator() == null || "=".equals(a.operator());
                        if (!resultUsed && validOp && a.value() instanceof HirExpr.Intrinsic in) {
                            if (in.op() instanceof HirIntrinsic.ArrayCreate ac
                                    && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                                    && in.args().size() == 1
                                    && ac.elemKind() == lf.elemKind()) {
                                scanOwnerExpr(
                                        modInfo,
                                        spec,
                                        in.args().get(0),
                                        true,
                                        false,
                                        aliases,
                                        subAliases,
                                        badFields,
                                        badSubs,
                                        selfCallRejected);
                                return;
                            }
                            if (in.op() instanceof HirIntrinsic.ArrayOp ao
                                    && ao.kind() == LoweringTargets.ArrayOpKind.COPY_OF
                                    && in.args().size() == 1
                                    && WasmLinearOwnerAliasAnalysis.matchesCopyOfSource(
                                            in.receiver(), a.receiver(), m, aliases)) {
                                scanOwnerExpr(
                                        modInfo,
                                        spec,
                                        in.args().get(0),
                                        true,
                                        false,
                                        aliases,
                                        subAliases,
                                        badFields,
                                        badSubs,
                                        selfCallRejected);
                                return;
                            }
                        }
                        if (cm.rootSubMember() >= 0) {
                            badSubs.add(cm.rootSubMember());
                        } else {
                            badFields.add(m);
                        }
                        scanOwnerExpr(
                                modInfo,
                                spec,
                                a.value(),
                                true,
                                false,
                                aliases,
                                subAliases,
                                badFields,
                                badSubs,
                                selfCallRejected);
                        return;
                    }
                    scanOwnerExpr(
                            modInfo,
                            spec,
                            a.value(),
                            true,
                            false,
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                    return;
                }
                scanOwnerExpr(
                        modInfo,
                        spec,
                        a.receiver(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                scanOwnerExpr(
                        modInfo,
                        spec,
                        a.value(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
            }
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayOp ao -> {
                boolean allowedRecv =
                        (WasmLinearSpecializer.isSupportedLinearArrayOpPublic(ao.kind())
                                        || ao.kind() == LoweringTargets.ArrayOpKind.COPY_OF)
                                && WasmLinearOwnerAliasAnalysis.isThisLinearFieldOrAlias(
                                        in.receiver(), spec, aliases, subAliases);
                if (!allowedRecv) {
                    scanOwnerExpr(
                            modInfo,
                            spec,
                            in.receiver(),
                            true,
                            false,
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                }
                for (int i = 0; i < in.args().size(); i++) {
                    HirExpr arg = in.args().get(i);
                    boolean allowedArg =
                            i == 0
                                    && (ao.kind() == LoweringTargets.ArrayOpKind.COPY_TO
                                            || ao.kind() == LoweringTargets.ArrayOpKind.EQUALS
                                            || ao.kind() == LoweringTargets.ArrayOpKind.MISMATCH)
                                    && WasmLinearOwnerAliasAnalysis.isThisLinearFieldOrAlias(
                                            arg, spec, aliases, subAliases);
                    if (!allowedArg) {
                        scanOwnerExpr(
                                modInfo,
                                spec,
                                arg,
                                true,
                                false,
                                aliases,
                                subAliases,
                                badFields,
                                badSubs,
                                selfCallRejected);
                    }
                }
            }
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.SliceOp so -> {
                if (WasmLinearCompareAndSliceEmitter.isSupportedLinearSliceConsumerKind(
                        so.kind())) {
                    scanOwnerSliceOperand(
                            modInfo,
                            spec,
                            in.receiver(),
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                    for (int i = 0; i < in.args().size(); i++) {
                        HirExpr arg = in.args().get(i);
                        if (i == 0
                                && (so.kind() == LoweringTargets.SliceOpKind.MISMATCH
                                        || so.kind() == LoweringTargets.SliceOpKind.EQUALS)) {
                            scanOwnerSliceOperand(
                                    modInfo,
                                    spec,
                                    arg,
                                    aliases,
                                    subAliases,
                                    badFields,
                                    badSubs,
                                    selfCallRejected);
                        } else if (i == 0
                                && so.kind() == LoweringTargets.SliceOpKind.COPY_TO
                                && WasmLinearOwnerAliasAnalysis.isThisLinearFieldOrAlias(
                                        arg, spec, aliases, subAliases)) {
                            // Allowed linear dst
                        } else {
                            scanOwnerExpr(
                                    modInfo,
                                    spec,
                                    arg,
                                    true,
                                    false,
                                    aliases,
                                    subAliases,
                                    badFields,
                                    badSubs,
                                    selfCallRejected);
                        }
                    }
                    return;
                }
                scanOwnerExpr(
                        modInfo,
                        spec,
                        in.receiver(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                for (HirExpr arg : in.args()) {
                    scanOwnerExpr(
                            modInfo,
                            spec,
                            arg,
                            true,
                            false,
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                }
            }
            case HirExpr.Call call
                    when call.target() instanceof HirCallTarget.DirectThisMethod dtm -> {
                WasmProgramLinker.FuncInfo callee =
                        linSpec.resolveDirectThisMethodCallPublic(modInfo, dtm);
                ChainMatch recvMatch =
                        WasmLinearOwnerAliasAnalysis.resolveThisChain(
                                call.receiver(), spec, subAliases);
                if (recvMatch != null) {
                    if (callee == null || !recvMatch.spec().isLinearSafeMethod(callee)) {
                        if (recvMatch.rootSubMember() >= 0) {
                            badSubs.add(recvMatch.rootSubMember());
                        } else {
                            selfCallRejected[0] = true;
                        }
                    }
                } else {
                    scanOwnerExpr(
                            modInfo,
                            spec,
                            call.receiver(),
                            true,
                            false,
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                }
                scanOwnerCallArgs(
                        modInfo,
                        spec,
                        callee,
                        null,
                        call.args(),
                        dtm.binding(),
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
            }
            case HirExpr.Call call when call.target() instanceof HirCallTarget.DirectBabble db -> {
                WasmProgramLinker.FuncInfo callee =
                        linSpec.resolveDirectBabbleCallPublic(modInfo, db);
                scanOwnerExpr(
                        modInfo,
                        spec,
                        call.receiver(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                scanOwnerCallArgs(
                        modInfo,
                        spec,
                        callee,
                        null,
                        call.args(),
                        db.binding(),
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
            }
            case HirExpr.Call call
                    when call.target() instanceof HirCallTarget.DirectStaticMethod dsm -> {
                WasmProgramLinker.FuncInfo callee =
                        linSpec.resolveDirectStaticMethodCallPublic(modInfo, dsm);
                scanOwnerExpr(
                        modInfo,
                        spec,
                        call.receiver(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                scanOwnerCallArgs(
                        modInfo,
                        spec,
                        callee,
                        null,
                        call.args(),
                        dsm.binding(),
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
            }
            case HirExpr.Call call when call.target() instanceof HirCallTarget.Interface ic -> {
                WasmProgramLinker.FuncInfo callee =
                        linSpec.resolveSingleImplInterfaceCallPublic(ic);
                scanOwnerExpr(
                        modInfo,
                        spec,
                        call.receiver(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                scanOwnerCallArgs(
                        modInfo,
                        spec,
                        callee,
                        null,
                        call.args(),
                        ic.binding(),
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
            }
            case HirExpr.Block b -> {
                List<HirExpr> ss = b.statements();
                for (int i = 0; i < ss.size(); i++) {
                    scanOwnerExpr(
                            modInfo,
                            spec,
                            ss.get(i),
                            resultUsed && i == ss.size() - 1,
                            isClassBodyInit,
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                }
            }
            case HirExpr.If iff -> {
                scanOwnerExpr(
                        modInfo,
                        spec,
                        iff.cond(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                scanOwnerExpr(
                        modInfo,
                        spec,
                        iff.thenBranch(),
                        resultUsed,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                if (iff.elseBranch() != null) {
                    scanOwnerExpr(
                            modInfo,
                            spec,
                            iff.elseBranch(),
                            resultUsed,
                            false,
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                }
            }
            case HirExpr.While w -> {
                scanOwnerExpr(
                        modInfo,
                        spec,
                        w.cond(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                scanOwnerExpr(
                        modInfo,
                        spec,
                        w.body(),
                        false,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
            }
            case HirExpr.For f -> {
                scanOwnerExpr(
                        modInfo,
                        spec,
                        f.iterable(),
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
                for (HirExpr s : f.body()) {
                    scanOwnerExpr(
                            modInfo,
                            spec,
                            s,
                            false,
                            false,
                            aliases,
                            subAliases,
                            badFields,
                            badSubs,
                            selfCallRejected);
                }
            }
            default ->
                    expr.forEachChild(child -> {
                        scanOwnerExpr(
                                modInfo,
                                spec,
                                child,
                                true,
                                false,
                                aliases,
                                subAliases,
                                badFields,
                                badSubs,
                                selfCallRejected);
                    });
        }
    }

    private void scanOwnerSliceOperand(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            OwnerClassSpec spec,
            HirExpr expr,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases,
            Set<Integer> badFields,
            Set<Integer> badSubs,
            boolean[] selfCallRejected) {
        if (expr instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.SliceOp inner
                && WasmLinearCompareAndSliceEmitter.isSliceCreationKind(inner.kind())
                && HirLinearEscapePass.isSupportedPrimitive(inner.elemKind())
                && WasmLinearOwnerAliasAnalysis.isThisLinearFieldOrAlias(
                        in.receiver(), spec, aliases, subAliases)) {
            for (HirExpr a : in.args()) {
                scanOwnerExpr(
                        modInfo,
                        spec,
                        a,
                        true,
                        false,
                        aliases,
                        subAliases,
                        badFields,
                        badSubs,
                        selfCallRejected);
            }
            return;
        }
        scanOwnerExpr(
                modInfo,
                spec,
                expr,
                true,
                false,
                aliases,
                subAliases,
                badFields,
                badSubs,
                selfCallRejected);
    }

    private void scanOwnerCallArgs(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            OwnerClassSpec spec,
            WasmProgramLinker.FuncInfo callee,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases,
            Set<Integer> badFields,
            Set<Integer> badSubs,
            boolean[] selfCallRejected) {
        boolean identity = binding == null || binding.isIdentityPositional();
        int allowedLin = (callee != null && identity) ? linSpec.eligibleParamMask(callee) : 0;
        Map<Integer, OwnerClassSpec> allowedOwn =
                (callee != null && identity)
                        ? eligibleOwnerParams.getOrDefault(callee, Map.of())
                        : Map.of();
        int n = plainArgs != null ? plainArgs.size() : callArgs.size();
        for (int i = 0; i < n; i++) {
            HirExpr arg = plainArgs != null ? plainArgs.get(i) : callArgs.get(i).value();
            if (WasmLinearOwnerAliasAnalysis.isThisLinearFieldOrAlias(
                            arg, spec, aliases, subAliases)
                    && i < 30
                    && (allowedLin & (1 << i)) != 0) {
                continue;
            }
            ChainMatch subMatch =
                    WasmLinearOwnerAliasAnalysis.resolveThisChain(arg, spec, subAliases);
            if (subMatch != null
                    && subMatch.rootSubMember() >= 0
                    && allowedOwn.get(i) == subMatch.spec()) {
                continue;
            }
            scanOwnerExpr(
                    modInfo,
                    spec,
                    arg,
                    true,
                    false,
                    aliases,
                    subAliases,
                    badFields,
                    badSubs,
                    selfCallRejected);
        }
    }

    private static void disqualifyAllOwnerFields(
            HirExpr expr,
            OwnerClassSpec spec,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases,
            Set<Integer> badFields,
            Set<Integer> badSubs) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarRead vr && vr.var() != null) {
            AliasInfo ai = aliases.get(vr.var().id());
            if (ai != null) WasmLinearOwnerAliasAnalysis.markAliasBad(ai, badFields, badSubs);
            ChainMatch sm = subAliases.get(vr.var().id());
            if (sm != null && sm.rootSubMember() >= 0) badSubs.add(sm.rootSubMember());
        } else if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField tf
                && WasmLinearOwnerSpecializer.isOwnerThisField(g, spec.ci())) {
            if (spec.linearFields().containsKey(tf.memberIndex())) badFields.add(tf.memberIndex());
            if (spec.ownedSubs().containsKey(tf.memberIndex())) badSubs.add(tf.memberIndex());
        } else if (expr instanceof HirExpr.FieldSet a
                && a.target() instanceof HirFieldTarget.ThisField tf
                && WasmLinearOwnerSpecializer.isOwnerThisFieldAssign(a, spec.ci())) {
            if (spec.linearFields().containsKey(tf.memberIndex())) badFields.add(tf.memberIndex());
            if (spec.ownedSubs().containsKey(tf.memberIndex())) badSubs.add(tf.memberIndex());
        }
        expr.forEachChild(child ->
                disqualifyAllOwnerFields(child, spec, aliases, subAliases, badFields, badSubs));
    }
}
