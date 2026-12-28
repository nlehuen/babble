package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.CallSite;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * Automatic {@code $u0} unboxed-record interface call rewriting and compiled implementor method
 * synthesis ({@code BIP061-D6}, {@code BIP061-I7}), running immediately before {@link
 * UnboxedBorrowSpecializer} and {@link ScalarReplacePass} local record scalarization.
 */
final class InterfaceUnboxSpecializer {
    private InterfaceUnboxSpecializer() {}

    static HirModule specializeInterfaceUnboxed(
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            Set<String> initBindings,
            int[] nextVarId,
            int[] nextOwnerId,
            int[] rewrites) {
        // Phase A BEFORE Phase B: rewriting interface calls first reduces pass-through `p` uses in
        // combinators (e.g. `this.base.distance(p)`) to pure `ThisFieldGet` projections so those
        // combinators immediately qualify for `m$<name>$u0` synthesis in Phase B.
        HirModule cur =
                rewriteInterfaceCalls(module, localLayouts, initBindings, nextVarId, rewrites);
        cur = synthesizeClassUnboxedMethods(cur, localLayouts, nextVarId, nextOwnerId, rewrites);
        return cur;
    }

    // ---------------------------------------------------------------- Phase A: call rewriting

    private static HirModule rewriteInterfaceCalls(
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            Set<String> initBindings,
            int[] nextVarId,
            int[] rewrites) {
        return HirRewriter.rewriteModule(
                module,
                (ownerId, fnId, stmts) -> {
                    int enclosingOwnerId = fnId >= 0 ? fnId : ownerId;
                    return HirRewriter.rewriteList(
                            stmts,
                            s ->
                                    rewriteInterfaceCallExpr(
                                            s,
                                            enclosingOwnerId,
                                            module,
                                            localLayouts,
                                            initBindings,
                                            nextVarId,
                                            rewrites));
                },
                ex -> {
                    List<HirExpr> rw =
                            HirRewriter.rewriteList(
                                    List.of(ex),
                                    s ->
                                            rewriteInterfaceCallExpr(
                                                    s,
                                                    -1,
                                                    module,
                                                    localLayouts,
                                                    initBindings,
                                                    nextVarId,
                                                    rewrites));
                    return rw.size() == 1 ? rw.get(0) : ex;
                },
                () -> nextVarId[0]);
    }

    private static HirExpr rewriteInterfaceCallExpr(
            HirExpr expr,
            int ownerMethodId,
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            Set<String> initBindings,
            int[] nextVarId,
            int[] rewrites) {
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5: calls inside keep their -O0 target
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child ->
                                rewriteInterfaceCallExpr(
                                        child,
                                        ownerMethodId,
                                        module,
                                        localLayouts,
                                        initBindings,
                                        nextVarId,
                                        rewrites));
        if (!(cur instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.Interface ic)) {
            return cur;
        }
        if (ic.memberName().endsWith(LoweringTargets.UnboxedCompanionSpec.SUFFIX)
                || ic.signature().hasOptionalMask()
                || ic.signature().restIndex() >= 0
                || (ic.binding() != null && !ic.binding().isIdentityPositional())
                || c.meta().checkedType() != null) {
            return c;
        }
        LoweringTargets.MemberSpec spec =
                findInterfaceMemberSpec(module, ic.interfaceTypeId(), ic.memberName());
        if (spec == null || spec.unboxedCompanion() == null) {
            return c;
        }
        LoweringTargets.UnboxedCompanionSpec comp = spec.unboxedCompanion();
        LoweringTargets.UnboxParamLayout[] upLayouts = comp.paramLayouts();
        List<HirExpr> argExprs = c.argExprs();
        if (argExprs.size() != upLayouts.length
                || ic.signature().returnKind() != comp.unboxedSignature().returnKind()) {
            return c;
        }

        RecordLayout[] paramLayouts = new RecordLayout[upLayouts.length];
        for (int i = 0; i < upLayouts.length; i++) {
            LoweringTargets.UnboxParamLayout up = upLayouts[i];
            if (up != null) {
                RecordLayout layout = resolveRecordLayout(up, localLayouts, module);
                if (layout == null) {
                    return c;
                }
                paramLayouts[i] = layout;
            }
        }

        int n = paramLayouts.length;
        @SuppressWarnings("unchecked")
        List<HirVar>[] argPrefixVars = new List[n];
        @SuppressWarnings("unchecked")
        List<HirExpr>[] argPrefixStmts = new List[n];
        HirExpr[] leaves = new HirExpr[n];
        boolean anyPrefixStmts = false;

        for (int i = 0; i < n; i++) {
            RecordLayout layout = paramLayouts[i];
            HirExpr arg = argExprs.get(i);
            if (layout == null) {
                argPrefixVars[i] = List.of();
                argPrefixStmts[i] = List.of();
                leaves[i] = arg;
                continue;
            }
            List<HirVar> pVars = new ArrayList<>();
            List<HirExpr> pStmts = new ArrayList<>();
            HirExpr leaf = peelUnboxArg(arg, pVars, pStmts);
            if (leaf instanceof HirExpr.DirectNew r) {
                if (!r.plainRecord()
                        || r.ctorIndex() != 0
                        || !r.classTypeId().equals(layout.classTypeId())
                        || !RecordLayout.isPureClassRef(
                                r.classRef(), r.classRefIsInstance(), module, initBindings)
                        || (r.binding() != null && !r.binding().isIdentityPositional())
                        || r.args().size() != layout.fieldCount()
                        || r.meta().checkedType() != null
                        || r.meta().wideningRank() >= 0
                        || !allArgsMatchFieldKinds(r.args(), layout)) {
                    return c;
                }
            } else if (leaf instanceof HirExpr.VarRead vr) {
                if (vr.var().isCaptured()
                        || (vr.var().mayBeUndefined() && !vr.var().definitelyDefined())
                        || vr.meta().checkedType() != null
                        || vr.meta().wideningRank() >= 0
                        || assignedInExprList(vr.var().id(), argExprs, i + 1)) {
                    return c;
                }
            } else {
                return c;
            }
            argPrefixVars[i] = pVars;
            argPrefixStmts[i] = pStmts;
            leaves[i] = leaf;
            if (!pStmts.isEmpty()) {
                anyPrefixStmts = true;
            }
        }

        if (anyPrefixStmts) {
            boolean recvGuaranteedNonNull =
                    c.receiver().meta().nonNull() || c.receiver() instanceof HirExpr.ThisRef;
            if (!recvGuaranteedNonNull) {
                for (int i = 0; i < n; i++) {
                    if (!argPrefixStmts[i].isEmpty()
                            && !HirEffectAnalysis.isPureNothrowTerminating(
                                    argExprs.get(i), module)) {
                        return c;
                    }
                }
            }
            for (int i = 0; i < n; i++) {
                if (hasLaterPrefix(argPrefixStmts, i)
                        && hasAnyWideningArg(paramLayouts[i], leaves[i])) {
                    return c;
                }
            }
        }

        if (!anyPrefixStmts) {
            List<HirExpr> flatArgs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                appendFlattenedArg(flatArgs, paramLayouts[i], leaves[i], c.meta().line());
            }
            rewrites[0]++;
            return HirExpr.Call.interfaceCall(
                    c.receiver(),
                    ic.receiverText(),
                    ic.selectorLine(),
                    ic.interfaceTypeId(),
                    ic.memberName() + LoweringTargets.UnboxedCompanionSpec.SUFFIX,
                    comp.unboxedSignature(),
                    flatArgs,
                    null,
                    c.meta());
        }

        List<HirVar> outerDecls = new ArrayList<>();
        List<HirExpr> outerStmts = new ArrayList<>();

        HirExpr recvExpr = c.receiver();
        if (!isSimpleStableReceiver(recvExpr, argExprs)) {
            HirVar recvVar =
                    new HirVar(
                            nextVarId[0]++,
                            "$u0_recv",
                            VariableKind.DEFINITION,
                            ownerMethodId,
                            PrimitiveKind.NONE,
                            false,
                            true,
                            false,
                            true);
            outerDecls.add(recvVar);
            outerStmts.add(
                    new HirExpr.Def(
                            recvVar.name(),
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            recvVar,
                            recvExpr,
                            recvExpr.meta()));
            ExprMeta readMeta =
                    new ExprMeta(
                            ic.selectorLine(),
                            PrimitiveKind.NONE,
                            -1,
                            null,
                            EffectSet.EMPTY,
                            recvExpr.meta().deeplyImmutable(),
                            recvExpr.meta().stringType(),
                            recvExpr.meta().frozen(),
                            recvExpr.meta().unique(),
                            null,
                            recvExpr.meta().valueIdentity(),
                            recvExpr.meta().nonNull());
            recvExpr = new HirExpr.VarRead(recvVar, readMeta);
        }

        List<HirExpr> flatArgs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            outerDecls.addAll(argPrefixVars[i]);
            outerStmts.addAll(argPrefixStmts[i]);
            List<HirExpr> piece = new ArrayList<>();
            appendFlattenedArg(piece, paramLayouts[i], leaves[i], c.meta().line());
            if (hasLaterPrefix(argPrefixStmts, i)) {
                for (HirExpr fe : piece) {
                    if (fe instanceof HirExpr.Const || fe instanceof HirExpr.ThisRef) {
                        flatArgs.add(fe);
                    } else {
                        PrimitiveKind pk = fe.meta().kind();
                        HirVar tmp =
                                new HirVar(
                                        nextVarId[0]++,
                                        "$u0_a",
                                        VariableKind.DEFINITION,
                                        ownerMethodId,
                                        pk,
                                        false,
                                        true,
                                        false,
                                        true);
                        outerDecls.add(tmp);
                        outerStmts.add(
                                new HirExpr.Def(
                                        tmp.name(),
                                        new LoweringTargets.DefTarget(
                                                LoweringTargets.DefKind.LEXICAL, -1),
                                        tmp,
                                        fe,
                                        fe.meta()));
                        ExprMeta rMeta =
                                new ExprMeta(
                                        fe.meta().line(),
                                        pk,
                                        -1,
                                        null,
                                        EffectSet.EMPTY,
                                        fe.meta().deeplyImmutable(),
                                        fe.meta().stringType(),
                                        fe.meta().frozen(),
                                        fe.meta().unique(),
                                        fe.meta().bounds(),
                                        fe.meta().valueIdentity(),
                                        fe.meta().nonNull());
                        flatArgs.add(new HirExpr.VarRead(tmp, rMeta));
                    }
                }
            } else {
                flatArgs.addAll(piece);
            }
        }

        HirExpr.Call unboxedCall =
                HirExpr.Call.interfaceCall(
                        recvExpr,
                        ic.receiverText(),
                        ic.selectorLine(),
                        ic.interfaceTypeId(),
                        ic.memberName() + LoweringTargets.UnboxedCompanionSpec.SUFFIX,
                        comp.unboxedSignature(),
                        flatArgs,
                        null,
                        c.meta());
        outerStmts.add(unboxedCall);
        ExprMeta blockMeta =
                new ExprMeta(
                        c.meta().line(),
                        c.meta().kind(),
                        -1,
                        null,
                        c.meta().effects(),
                        c.meta().deeplyImmutable(),
                        c.meta().stringType(),
                        c.meta().frozen(),
                        c.meta().unique(),
                        c.meta().bounds(),
                        c.meta().valueIdentity(),
                        c.meta().nonNull());
        rewrites[0]++;
        return new HirExpr.Block(outerStmts, false, new String[0], outerDecls, -1, blockMeta);
    }

    private static boolean hasLaterPrefix(List<HirExpr>[] argPrefixStmts, int idx) {
        for (int j = idx + 1; j < argPrefixStmts.length; j++) {
            if (!argPrefixStmts[j].isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnyWideningArg(RecordLayout layout, HirExpr leaf) {
        if (layout == null) {
            return leaf.meta().wideningRank() >= 0;
        }
        if (leaf instanceof HirExpr.DirectNew r) {
            for (HirExpr a : r.args()) {
                if (a.meta().wideningRank() >= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSimpleStableReceiver(HirExpr recv, List<HirExpr> args) {
        if (recv instanceof HirExpr.ThisRef) {
            return true;
        }
        if (recv instanceof HirExpr.VarRead vr) {
            return !vr.var().isCaptured()
                    && !vr.var().cell()
                    && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                    && !assignedInExprList(vr.var().id(), args, 0);
        }
        return false;
    }

    private static HirExpr peelUnboxArg(
            HirExpr arg, List<HirVar> prefixVars, List<HirExpr> prefixStmts) {
        HirExpr cur = arg;
        while (true) {
            if (cur instanceof HirExpr.Annotation a
                    && (a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Move
                            || a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Freeze)
                    && a.meta().checkedType() == null
                    && a.meta().wideningRank() < 0) {
                cur = a.operand();
            } else if (cur instanceof HirExpr.Block b
                    && !b.opensNamespaceScope()
                    && b.declaredNames().length == 0
                    && b.innerWideningRank() < 0
                    && b.meta().wideningRank() < 0
                    && b.meta().checkedType() == null
                    && !b.statements().isEmpty()) {
                prefixVars.addAll(b.declaredVars());
                int sz = b.statements().size();
                for (int k = 0; k < sz - 1; k++) {
                    prefixStmts.add(b.statements().get(k));
                }
                cur = b.statements().get(sz - 1);
            } else {
                return cur;
            }
        }
    }

    private static boolean allArgsMatchFieldKinds(List<HirExpr> args, RecordLayout layout) {
        for (int f = 0; f < layout.fieldCount(); f++) {
            HirExpr a = args.get(f);
            if (a.meta().wideningRank() >= 0 || a.meta().kind() != layout.paramKinds()[f]) {
                return false;
            }
        }
        return true;
    }

    private static void appendFlattenedArg(
            List<HirExpr> flatArgs, RecordLayout layout, HirExpr leaf, int callLine) {
        if (layout == null) {
            flatArgs.add(leaf);
            return;
        }
        if (leaf instanceof HirExpr.DirectNew r) {
            flatArgs.addAll(r.args());
            return;
        }
        HirExpr.VarRead vr = (HirExpr.VarRead) leaf;
        for (int f = 0; f < layout.fieldCount(); f++) {
            PrimitiveKind fk = layout.paramKinds()[f];
            ExprMeta fm =
                    new ExprMeta(callLine, fk, -1, null, EffectSet.EMPTY, fk.isPrimitive(), false);
            flatArgs.add(
                    HirExpr.FieldGet.thisField(
                            vr,
                            vr.var().name(),
                            layout.classId(),
                            layout.classId() < 0 ? layout.classJvmName() : null,
                            layout.memberIndices()[f],
                            layout.fieldNames()[f],
                            fk,
                            true,
                            true,
                            fm));
        }
    }

    private static boolean assignedInExprList(int varId, List<HirExpr> exprs, int startIdx) {
        boolean[] assigned = {false};
        for (int i = startIdx; i < exprs.size() && !assigned[0]; i++) {
            scanAssignedVar(exprs.get(i), varId, assigned);
        }
        return assigned[0];
    }

    private static void scanAssignedVar(HirExpr expr, int varId, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign va && va.var().id() == varId) {
            found[0] = true;
            return;
        }
        expr.forEachChild(child -> scanAssignedVar(child, varId, found));
    }

    static LoweringTargets.MemberSpec findInterfaceMemberSpec(
            HirModule module, String ifaceTypeId, String memberName) {
        LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(ifaceTypeId);
        if (thi == null) {
            return null;
        }
        LoweringTargets.MemberSpec direct = thi.interfaceMembers().get(memberName);
        if (direct != null) {
            return direct;
        }
        if (thi.allBabbleInterfaceIds() != null) {
            for (String ancId : thi.allBabbleInterfaceIds()) {
                LoweringTargets.TypeHierarchyInfo ancInfo = module.typeHierarchy(ancId);
                if (ancInfo != null) {
                    LoweringTargets.MemberSpec ancSpec = ancInfo.interfaceMembers().get(memberName);
                    if (ancSpec != null) {
                        return ancSpec;
                    }
                }
            }
        }
        return null;
    }

    private static RecordLayout resolveRecordLayout(
            LoweringTargets.UnboxParamLayout up,
            Map<String, RecordLayout> localLayouts,
            HirModule module) {
        RecordLayout local = localLayouts.get(up.recordTypeId());
        if (local != null) {
            return local.fieldCount() == up.fieldCount() ? local : null;
        }
        String jvmName = module.allClassJvmNames().get(up.recordTypeId());
        if (jvmName == null) {
            return null;
        }
        return new RecordLayout(
                -1,
                up.recordTypeId(),
                jvmName,
                up.fieldKinds(),
                up.memberIndices(),
                up.fieldNames());
    }

    // ---------------------------------------------------------------- Phase B: class method
    // synthesis

    private static HirModule synthesizeClassUnboxedMethods(
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            int[] nextVarId,
            int[] nextOwnerId,
            int[] rewrites) {
        Map<Integer, HirFunction> newFns = null;
        Map<Integer, HirClass> newClasses = null;

        for (Map.Entry<Integer, HirClass> entry : module.classes().entrySet()) {
            HirClass cls = entry.getValue();
            if (!cls.hasCompiledClass() || cls.isEnum() || cls.typeId() == null) {
                continue;
            }
            LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(cls.typeId());
            if (thi == null) {
                continue;
            }
            Map<String, LoweringTargets.UnboxedCompanionSpec> ifaceCompanions =
                    collectInterfaceUnboxedCompanions(module, thi);
            if (ifaceCompanions.isEmpty()) {
                continue;
            }

            Map<String, Integer> updatedUnboxedIds = null;
            for (Map.Entry<String, LoweringTargets.UnboxedCompanionSpec> ce :
                    ifaceCompanions.entrySet()) {
                String memberName = ce.getKey();
                LoweringTargets.UnboxedCompanionSpec comp = ce.getValue();
                if (cls.unboxedMethodFunctionIds().containsKey(memberName)) {
                    continue;
                }
                int ownIdx = cls.shape().memberIndex(memberName);
                if (ownIdx < 0
                        || !cls.shape().isMethod(ownIdx)
                        || cls.shape().isMutable(ownIdx)
                        || cls.overloadMethodFunctionIds().containsKey(memberName)) {
                    continue;
                }
                Integer fnId = cls.methodFunctionIds().get(memberName);
                HirFunction fn =
                        fnId != null
                                ? (newFns != null ? newFns.get(fnId) : module.function(fnId))
                                : null;
                if (fn == null
                        || !fn.isCompiledClassMethod()
                        || fn.ownerClassId() != cls.id()
                        || fn.namespaceScope()
                        || !fn.capturedVars().isEmpty()
                        || fn.effectiveRestIndex() >= 0
                        || fn.optionalCount() > 0
                        || fn.hasOptionalMask()
                        || fn.params().size() != comp.paramLayouts().length
                        || fn.returnKind() != comp.unboxedSignature().returnKind()) {
                    continue;
                }
                if (UnboxedBorrowSpecializer.containsSelfRecursion(fn.body())
                        || UnboxedBorrowSpecializer.hasCapturedLocals(fn, module)) {
                    continue;
                }

                RecordLayout[] methodPlan =
                        analyzeClassMethodParams(fn, comp, localLayouts, module);
                if (methodPlan == null) {
                    continue;
                }

                int unboxedId = nextOwnerId[0]++;
                String fnLabel = (fn.name() != null ? fn.name() : memberName) + "$u0";
                String jvmMethodName =
                        org.babblelang.analysis.model.JvmMethodNames.interfaceBaseMethodName(
                                        memberName, comp.unboxedSignature())
                                + LoweringTargets.UnboxedCompanionSpec.SUFFIX;
                HirFunction unboxedMethod =
                        UnboxedBorrowSpecializer.synthesizeUnboxedFunction(
                                fn,
                                unboxedId,
                                cls.id(),
                                fnLabel,
                                memberName + LoweringTargets.UnboxedCompanionSpec.SUFFIX,
                                jvmMethodName,
                                methodPlan,
                                nextVarId);
                if (!unboxedMethod.hasSpec()) {
                    continue;
                }

                if (newFns == null) {
                    newFns = new LinkedHashMap<>(module.functions());
                }
                if (newClasses == null) {
                    newClasses = new LinkedHashMap<>(module.classes());
                }
                if (updatedUnboxedIds == null) {
                    updatedUnboxedIds = new LinkedHashMap<>(cls.unboxedMethodFunctionIds());
                }
                newFns.put(unboxedId, unboxedMethod);
                updatedUnboxedIds.put(memberName, unboxedId);
                rewrites[0]++;
            }
            if (updatedUnboxedIds != null) {
                newClasses.put(cls.id(), cls.withUnboxedMethodFunctionIds(updatedUnboxedIds));
            }
        }

        if (newClasses == null) {
            return module;
        }
        return module.withUpdates(
                module.topLevelStatements(),
                newFns,
                newClasses,
                module.interfaces(),
                nextVarId[0],
                nextOwnerId[0]);
    }

    private static Map<String, LoweringTargets.UnboxedCompanionSpec>
            collectInterfaceUnboxedCompanions(
                    HirModule module, LoweringTargets.TypeHierarchyInfo thi) {
        Map<String, LoweringTargets.UnboxedCompanionSpec> out = new LinkedHashMap<>();
        Set<String> conflicted = new HashSet<>();
        recordCompanions(thi.interfaceMembers(), out, conflicted);
        if (thi.allBabbleInterfaceIds() != null) {
            for (String ancId : thi.allBabbleInterfaceIds()) {
                LoweringTargets.TypeHierarchyInfo ancInfo = module.typeHierarchy(ancId);
                if (ancInfo != null) {
                    recordCompanions(ancInfo.interfaceMembers(), out, conflicted);
                }
            }
        }
        for (String name : conflicted) {
            out.remove(name);
        }
        return out;
    }

    private static void recordCompanions(
            Map<String, LoweringTargets.MemberSpec> members,
            Map<String, LoweringTargets.UnboxedCompanionSpec> out,
            Set<String> conflicted) {
        if (members == null) {
            return;
        }
        for (LoweringTargets.MemberSpec spec : members.values()) {
            if (spec.unboxedCompanion() == null || conflicted.contains(spec.name())) {
                continue;
            }
            LoweringTargets.UnboxedCompanionSpec existing = out.get(spec.name());
            if (existing == null) {
                out.put(spec.name(), spec.unboxedCompanion());
            } else if (!sameCompanionShape(existing, spec.unboxedCompanion())) {
                conflicted.add(spec.name());
            }
        }
    }

    private static boolean sameCompanionShape(
            LoweringTargets.UnboxedCompanionSpec a, LoweringTargets.UnboxedCompanionSpec b) {
        LoweringTargets.FunctionSignature sa = a.unboxedSignature();
        LoweringTargets.FunctionSignature sb = b.unboxedSignature();
        if (sa.returnKind() != sb.returnKind()
                || sa.parameterKinds().length != sb.parameterKinds().length) {
            return false;
        }
        for (int i = 0; i < sa.parameterKinds().length; i++) {
            if (sa.parameterKinds()[i] != sb.parameterKinds()[i]) {
                return false;
            }
        }
        return true;
    }

    private static RecordLayout[] analyzeClassMethodParams(
            HirFunction fn,
            LoweringTargets.UnboxedCompanionSpec comp,
            Map<String, RecordLayout> localLayouts,
            HirModule module) {
        LoweringTargets.UnboxParamLayout[] upLayouts = comp.paramLayouts();
        RecordLayout[] methodPlan = new RecordLayout[fn.params().size()];
        Map<Integer, RecordLayout> paramVarLayouts = new HashMap<>();
        int flatIdx = 0;
        PrimitiveKind[] flatSigKinds = comp.unboxedSignature().parameterKinds();

        for (int i = 0; i < fn.params().size(); i++) {
            HirParam hp = fn.params().get(i);
            LoweringTargets.UnboxParamLayout up = upLayouts[i];
            if (hp.defaultValue() != null || hp.samTarget() != null || hp.wideningRank() >= 0) {
                return null;
            }
            if (up == null) {
                if (flatIdx >= flatSigKinds.length || hp.kind() != flatSigKinds[flatIdx]) {
                    return null;
                }
                flatIdx++;
                continue;
            }
            if (hp.var() == null
                    || hp.var().cell()
                    || hp.var().isCaptured()
                    || hp.mutable()
                    || hp.kind() != PrimitiveKind.NONE
                    || hp.ownership() == null
                    || !up.recordTypeId().equals(hp.ownership().recordTypeId())) {
                return null;
            }
            RecordLayout layout = resolveRecordLayout(up, localLayouts, module);
            if (layout == null) {
                return null;
            }
            methodPlan[i] = layout;
            paramVarLayouts.put(hp.var().id(), layout);
            flatIdx += up.fieldCount();
        }
        if (paramVarLayouts.isEmpty()) {
            return null;
        }

        Set<Integer> disqualified = new HashSet<>();
        for (HirExpr s : fn.body()) {
            UnboxedBorrowSpecializer.checkBorrowParamUses(s, paramVarLayouts, disqualified);
        }
        if (!disqualified.isEmpty()) {
            return null;
        }
        return methodPlan;
    }

    // ---------------------------------------------------------------- Phase C: single-impl
    // devirtualization (BIP096-I3)

    static HirModule devirtualizeSingleImplInterfaces(
            HirModule module, PassContext context, int[] rewrites) {
        Map<String, HirClass> singleImpls = collectSingleImplInterfaces(module, context);
        if (singleImpls.isEmpty()) {
            return module;
        }
        return HirRewriter.rewriteModule(
                module,
                (ownerId, fnId, stmts) ->
                        HirRewriter.rewriteList(
                                stmts,
                                s ->
                                        devirtualizeSingleImplExpr(
                                                s, ownerId, fnId, module, singleImpls, rewrites)),
                ex -> {
                    List<HirExpr> rw =
                            HirRewriter.rewriteList(
                                    List.of(ex),
                                    s ->
                                            devirtualizeSingleImplExpr(
                                                    s, -1, -1, module, singleImpls, rewrites));
                    return rw.size() == 1 ? rw.get(0) : ex;
                },
                module::nextVarId);
    }

    private static Map<String, HirClass> collectSingleImplInterfaces(
            HirModule module, PassContext context) {
        if (module.interfaces().isEmpty() || module.classes().isEmpty()) {
            return Map.of();
        }
        boolean sessionInput = context != null && context.sessionInput();
        Set<String> exportedNames = Set.of(module.exports());
        Set<Integer> exportedIfaceIds = collectExportedInterfaceIds(module, exportedNames);
        Set<String> subInterfacedIds = collectSubInterfacedIds(module);
        Map<String, HirClass> out = new LinkedHashMap<>();
        for (HirInterface iface : module.interfaces().values()) {
            String ifaceTypeId = iface.typeId();
            if (ifaceTypeId == null
                    || !module.ownInterfaceJvmNames().containsKey(ifaceTypeId)
                    || subInterfacedIds.contains(ifaceTypeId)) {
                continue;
            }
            boolean sealedSingle = iface.isSealed() && iface.permittedSubtypeJvmNames().size() == 1;
            boolean unexported =
                    !sessionInput
                            && iface.shape() != null
                            && iface.shape().name() != null
                            && !exportedNames.contains(iface.shape().name())
                            && !exportedIfaceIds.contains(iface.id());
            if (!unexported && !sealedSingle) {
                continue;
            }
            HirClass onlyImpl = findUniqueImplementer(module, iface);
            if (onlyImpl == null || !onlyImpl.hasCompiledClass() || onlyImpl.isEnum()) {
                continue;
            }
            if (sealedSingle
                    && (onlyImpl.jvmName() == null
                            || !onlyImpl.jvmName()
                                    .equals(iface.permittedSubtypeJvmNames().get(0)))) {
                continue;
            }
            out.put(ifaceTypeId, onlyImpl);
        }
        return out;
    }

    private static Set<Integer> collectExportedInterfaceIds(
            HirModule module, Set<String> exportedNames) {
        if (exportedNames.isEmpty()) {
            return Set.of();
        }
        Set<Integer> ids = new HashSet<>();
        for (HirExpr stmt : module.topLevelStatements()) {
            if (stmt instanceof HirExpr.Def d
                    && exportedNames.contains(d.name())
                    && HirRewriter.unwrapTransparent(d.value())
                            instanceof HirExpr.InterfaceExpr ie) {
                ids.add(ie.interfaceId());
            }
        }
        return ids;
    }

    private static Set<String> collectSubInterfacedIds(HirModule module) {
        Set<String> extended = new HashSet<>();
        for (HirInterface other : module.interfaces().values()) {
            String otherTypeId = other.typeId();
            if (otherTypeId != null) {
                LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(otherTypeId);
                if (thi != null && thi.allBabbleInterfaceIds() != null) {
                    for (String ancId : thi.allBabbleInterfaceIds()) {
                        if (!ancId.equals(otherTypeId)) {
                            extended.add(ancId);
                        }
                    }
                }
            }
            if (!other.extendedJvmInterfaces().isEmpty()) {
                for (HirInterface candidate : module.interfaces().values()) {
                    if (candidate.id() != other.id()
                            && candidate.typeId() != null
                            && candidate.jvmName() != null
                            && other.extendedJvmInterfaces().contains(candidate.jvmName())) {
                        extended.add(candidate.typeId());
                    }
                }
            }
        }
        return extended;
    }

    private static HirClass findUniqueImplementer(HirModule module, HirInterface iface) {
        String ifaceTypeId = iface.typeId();
        String ifaceJvm = iface.jvmName();
        HirClass found = null;
        for (HirClass cls : module.classes().values()) {
            boolean implementsIface = false;
            if (cls.typeId() != null) {
                LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(cls.typeId());
                if (thi != null
                        && thi.allBabbleInterfaceIds() != null
                        && thi.allBabbleInterfaceIds().contains(ifaceTypeId)) {
                    implementsIface = true;
                }
            }
            if (!implementsIface
                    && ifaceJvm != null
                    && cls.implementedJvmInterfaces().contains(ifaceJvm)) {
                implementsIface = true;
            }
            if (implementsIface) {
                if (found != null) {
                    return null;
                }
                found = cls;
            }
        }
        return found;
    }

    private static HirExpr devirtualizeSingleImplExpr(
            HirExpr expr,
            int enclosingOwnerId,
            int enclosingFnId,
            HirModule module,
            Map<String, HirClass> singleImpls,
            int[] rewrites) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr;
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child ->
                                devirtualizeSingleImplExpr(
                                        child,
                                        enclosingOwnerId,
                                        enclosingFnId,
                                        module,
                                        singleImpls,
                                        rewrites));
        if (!(cur instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.Interface ic)) {
            return cur;
        }
        HirClass impl = singleImpls.get(ic.interfaceTypeId());
        if (impl == null) {
            return cur;
        }
        // (a) No runtime checkedType cast on the call result.
        if (c.meta().checkedType() != null) {
            return cur;
        }
        // (b) Receiver must be proven non-null and non-TDZ.
        if (!isProvenNonNullAndNonTdz(c.receiver(), enclosingOwnerId, enclosingFnId, impl)) {
            return cur;
        }
        // (c) Concrete class must materialize a single non-overloaded DirectThisMethod (never an
        // un-overridden interface default method).
        String memberName = ic.memberName();
        boolean isUnboxed = memberName.endsWith(LoweringTargets.UnboxedCompanionSpec.SUFFIX);
        String baseName =
                isUnboxed
                        ? memberName.substring(
                                0,
                                memberName.length()
                                        - LoweringTargets.UnboxedCompanionSpec.SUFFIX.length())
                        : memberName;
        if (impl.overloadMethodFunctionIds().containsKey(baseName)
                || impl.overloadMethodFunctionIds().containsKey(memberName)) {
            return cur;
        }
        Integer fnId =
                isUnboxed
                        ? impl.unboxedMethodFunctionIds().get(baseName)
                        : impl.methodFunctionIds().get(memberName);
        if (fnId == null || fnId < 0) {
            return cur;
        }
        HirFunction implMethod = module.function(fnId);
        if (implMethod == null
                || implMethod.isInterfaceDefault()
                || !implMethod.isCompiledClassMethod()
                || implMethod.ownerClassId() != impl.id()) {
            return cur;
        }
        // (d) Signature and identity-positional binding must match.
        if (ic.binding() != null && !ic.binding().isIdentityPositional()) {
            return cur;
        }
        LoweringTargets.FunctionSignature sig = ic.signature();
        if (sig == null
                || !implMethod.hasSpec()
                || implMethod.hasOptionalMask()
                || sig.hasOptionalMask()
                || implMethod.optionalCount() > 0
                || sig.optionalCount() > 0
                || implMethod.effectiveRestIndex() >= 0
                || sig.restIndex() >= 0
                || c.args().size() != implMethod.params().size()
                || sig.parameterKinds().length != implMethod.params().size()
                || implMethod.returnKind() != sig.returnKind()) {
            return cur;
        }
        for (int i = 0; i < implMethod.params().size(); i++) {
            if (implMethod.params().get(i).kind() != sig.parameterKinds()[i]) {
                return cur;
            }
        }

        String recvText =
                c.receiver() instanceof HirExpr.ThisRef
                        ? null
                        : (ic.receiverText() != null && !ic.receiverText().isEmpty()
                                ? ic.receiverText()
                                : "receiver");
        String targetLabel = (recvText != null ? recvText : "this") + "." + memberName;
        CallSite callSite =
                new CallSite(
                        module.sourceName(),
                        c.meta().line(),
                        targetLabel,
                        new String[c.args().size()]);
        rewrites[0]++;
        return HirExpr.Call.directThisMethod(
                c.receiver(),
                recvText,
                impl.id(),
                null,
                impl.typeId(),
                memberName,
                -1,
                implMethod.id(),
                null,
                c.args(),
                ic.binding(),
                callSite,
                c.meta().withEffects(implMethod.effects()));
    }

    private static boolean isProvenNonNullAndNonTdz(
            HirExpr receiver, int enclosingOwnerId, int enclosingFnId, HirClass impl) {
        if (receiver == null) {
            return false;
        }
        if (enclosingFnId < 0 && enclosingOwnerId == impl.id() && !impl.fastRecord()) {
            return false;
        }
        HirExpr u = HirRewriter.unwrapTransparent(receiver);
        boolean nonNull =
                receiver.meta().nonNull()
                        || u instanceof HirExpr.ThisRef
                        || u instanceof HirExpr.DirectNew
                        || HirEffectAnalysis.isNonNull(u);
        if (!nonNull) {
            return false;
        }
        if (u instanceof HirExpr.VarRead vr) {
            return !vr.var().mayBeUndefined() || vr.var().definitelyDefined();
        }
        if (u instanceof HirExpr.NameRead nr) {
            return nr.finalBinding() && nr.definitelyDefined();
        }
        if (u instanceof HirExpr.ThisRef tr) {
            if (tr.var() != null && tr.var().mayBeUndefined() && !tr.var().definitelyDefined()) {
                return false;
            }
            return (enclosingFnId >= 0 && enclosingOwnerId != impl.id()) || impl.fastRecord();
        }
        return true;
    }
}
