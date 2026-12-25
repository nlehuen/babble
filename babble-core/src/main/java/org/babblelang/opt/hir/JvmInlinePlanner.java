package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirStaticBlock;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.hir.JvmBytecodeEstimator.EstimateEnv;
import org.babblelang.opt.hir.JvmBytecodeEstimator.SiteAssessment;
import org.babblelang.opt.hir.JvmBytecodeEstimator.SynergyKind;

/**
 * Priority-ranked call-site budget selector, non-escaping consumer context walk, and owner-aware
 * module traversal for {@link InlinePass} on {@code CompilationTarget.JVM} ({@code
 * BIP063-D2}–{@code BIP063-D6}).
 */
final class JvmInlinePlanner {
    /**
     * Overflow allowance above {@code T} for {@code BORROW_LAMBDA} / {@code SROA_RECORD} sites
     * ({@code 300 -> 325 B}, matching HotSpot C2's {@code FreqInlineSize = 325 B}).
     */
    static final int BORROW_LAMBDA_CLIFF_ALLOWANCE = 25;

    /** Minimum hard OSR-safe method bytecode ceiling (half of HotSpot's {@code 8,000 B} limit). */
    static final int MIN_HARD_CEILING_BYTES = 4000;

    private JvmInlinePlanner() {}

    enum OwnerKind {
        CALLABLE,
        ONE_SHOT
    }

    record CandidateSite(
            HirExpr callExpr,
            SynergyKind kind,
            boolean unlocksUnboxedParam,
            int priorityTier,
            int loopDepth,
            int effectiveDelta,
            int lexicalIndex)
            implements Comparable<CandidateSite> {
        @Override
        public int compareTo(CandidateSite o) {
            int c = Integer.compare(priorityTier, o.priorityTier);
            if (c != 0) return c;
            c = Boolean.compare(o.unlocksUnboxedParam, unlocksUnboxedParam);
            if (c != 0) return c;
            c = Integer.compare(o.loopDepth, loopDepth);
            if (c != 0) return c;
            c = Integer.compare(effectiveDelta, o.effectiveDelta);
            if (c != 0) return c;
            return Integer.compare(lexicalIndex, o.lexicalIndex);
        }
    }

    private record ScanCtx(
            int ownerMethodId,
            int currentFnId,
            EstimateEnv env,
            Set<Integer> scalarizableVars,
            Set<Integer> unboxedParamVars,
            Set<Integer> escapingVars,
            Map<Integer, List<Integer>> copySources,
            int[] lexicalIdx,
            List<CandidateSite> out) {}

    // ---------------------------------------------------------------- module owner traversal

    static HirModule rewriteModuleCostAware(
            InlinePass pass,
            HirModule module,
            int cliffBytes,
            int maxInlinesPerOwner,
            Map<Integer, HirFunction> inlineableFns,
            Map<Integer, HirFunction> inlineableMethods,
            Map<Integer, InlinePass.StaticMethodInlineInfo> inlineableStaticMethods,
            Map<String, HirFunction> crossModule,
            Set<String> defInitTopFns,
            int[] nextVarId,
            int[] rewrites) {
        EstimateEnv env =
                EstimateEnv.create(
                        module,
                        inlineableFns,
                        inlineableMethods,
                        inlineableStaticMethods,
                        crossModule,
                        defInitTopFns);

        List<HirExpr> newTop =
                approveAndInlineOwner(
                        pass,
                        module.topLevelStatements(),
                        false,
                        8,
                        OwnerKind.ONE_SHOT,
                        0,
                        -1,
                        cliffBytes,
                        maxInlinesPerOwner,
                        env,
                        nextVarId,
                        rewrites);
        boolean changed = newTop != module.topLevelStatements();

        Map<Integer, HirFunction> newFns = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            HirFunction fn = e.getValue();
            int basePrologue = 5 + (JvmBytecodeEstimator.containsNameAccess(fn.body()) ? 9 : 0);
            List<HirExpr> nb =
                    approveAndInlineOwner(
                            pass,
                            fn.body(),
                            true,
                            basePrologue,
                            OwnerKind.CALLABLE,
                            fn.id(),
                            fn.id(),
                            cliffBytes,
                            maxInlinesPerOwner,
                            env,
                            nextVarId,
                            rewrites);
            if (nb != fn.body()) {
                changed = true;
                fn = fn.withParamsAndBody(fn.params(), nb);
            }
            newFns.put(e.getKey(), fn);
        }

        Map<Integer, HirClass> newClasses = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirClass> e : module.classes().entrySet()) {
            HirClass origCls = e.getValue();
            HirClass cls =
                    rewriteClassCostAware(
                            pass,
                            origCls,
                            cliffBytes,
                            maxInlinesPerOwner,
                            env,
                            nextVarId,
                            rewrites);
            if (cls != origCls) {
                changed = true;
            }
            newClasses.put(e.getKey(), cls);
        }

        Map<Integer, HirInterface> newIfaces = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirInterface> e : module.interfaces().entrySet()) {
            HirInterface iface = e.getValue();
            List<HirExpr> nb =
                    approveAndInlineOwner(
                            pass,
                            iface.body(),
                            false,
                            8,
                            OwnerKind.ONE_SHOT,
                            iface.id(),
                            -1,
                            cliffBytes,
                            maxInlinesPerOwner,
                            env,
                            nextVarId,
                            rewrites);
            HirStaticBlock ns = iface.staticBlock();
            if (ns != null) {
                List<HirExpr> nsb =
                        approveAndInlineOwner(
                                pass,
                                ns.body(),
                                false,
                                8,
                                OwnerKind.ONE_SHOT,
                                iface.id(),
                                -1,
                                cliffBytes,
                                maxInlinesPerOwner,
                                env,
                                nextVarId,
                                rewrites);
                if (nsb != ns.body()) {
                    ns = ns.withBody(nsb);
                }
            }
            if (nb != iface.body() || ns != iface.staticBlock()) {
                changed = true;
                iface = iface.withBodyAndStatic(nb, ns);
            }
            newIfaces.put(e.getKey(), iface);
        }

        return changed
                ? module.withUpdates(
                        newTop, newFns, newClasses, newIfaces, nextVarId[0], module.nextOwnerId())
                : module;
    }

    private static HirClass rewriteClassCostAware(
            InlinePass pass,
            HirClass cls,
            int cliffBytes,
            int maxInlinesPerOwner,
            EstimateEnv env,
            int[] nextVarId,
            int[] rewrites) {
        int ctorBase = (cls.singletonBabbleClass() ? 6 : 11) + 3 * cls.params().size();
        List<HirExpr> nb = cls.body();
        List<HirConstructor> newCtors = cls.constructors();
        boolean ctorsChanged = false;

        if (cls.constructors().isEmpty()) {
            nb =
                    approveAndInlineOwner(
                            pass,
                            cls.body(),
                            false,
                            ctorBase,
                            OwnerKind.CALLABLE,
                            cls.id(),
                            -1,
                            cliffBytes,
                            maxInlinesPerOwner,
                            env,
                            nextVarId,
                            rewrites);
        } else {
            List<HirConstructor> ctorsCopy = new ArrayList<>(cls.constructors().size());
            boolean bodyHandledWithRoot = false;
            for (HirConstructor ctor : cls.constructors()) {
                if (!ctor.isDelegating() && !bodyHandledWithRoot) {
                    bodyHandledWithRoot = true;
                    Set<HirExpr> approved =
                            collectAndApproveSites(
                                    List.of(cls.body(), ctor.body()),
                                    false,
                                    ctorBase,
                                    OwnerKind.CALLABLE,
                                    cls.id(),
                                    -1,
                                    cliffBytes,
                                    maxInlinesPerOwner,
                                    env);
                    if (!approved.isEmpty()) {
                        int[] budget = {maxInlinesPerOwner};
                        nb =
                                runApprovedList(
                                        pass,
                                        cls.body(),
                                        cls.id(),
                                        approved,
                                        env,
                                        nextVarId,
                                        budget,
                                        rewrites);
                        List<HirExpr> cBody =
                                runApprovedList(
                                        pass,
                                        ctor.body(),
                                        ctor.ownerId(),
                                        approved,
                                        env,
                                        nextVarId,
                                        budget,
                                        rewrites);
                        if (cBody != ctor.body()) {
                            ctorsChanged = true;
                            ctor =
                                    ctor.withBodies(
                                            ctor.params(),
                                            ctor.preDelegateBody(),
                                            ctor.delegateArgs(),
                                            cBody);
                        }
                    }
                    ctorsCopy.add(ctor);
                } else {
                    HirConstructor rwCtor =
                            rewriteStandaloneConstructor(
                                    pass,
                                    ctor,
                                    ctorBase,
                                    cliffBytes,
                                    maxInlinesPerOwner,
                                    env,
                                    nextVarId,
                                    rewrites);
                    if (rwCtor != ctor) {
                        ctorsChanged = true;
                    }
                    ctorsCopy.add(rwCtor);
                }
            }
            if (!bodyHandledWithRoot && !cls.body().isEmpty()) {
                nb =
                        approveAndInlineOwner(
                                pass,
                                cls.body(),
                                false,
                                ctorBase,
                                OwnerKind.CALLABLE,
                                cls.id(),
                                -1,
                                cliffBytes,
                                maxInlinesPerOwner,
                                env,
                                nextVarId,
                                rewrites);
            }
            if (ctorsChanged) {
                newCtors = ctorsCopy;
            }
        }

        HirStaticBlock ns = cls.staticBlock();
        if (ns != null) {
            List<HirExpr> nsb =
                    approveAndInlineOwner(
                            pass,
                            ns.body(),
                            false,
                            8,
                            OwnerKind.ONE_SHOT,
                            cls.id(),
                            -1,
                            cliffBytes,
                            maxInlinesPerOwner,
                            env,
                            nextVarId,
                            rewrites);
            if (nsb != ns.body()) {
                ns = ns.withBody(nsb);
            }
        }

        HirEnumInfo ne = cls.enumInfo();
        if (ne != null) {
            ne =
                    rewriteEnumInfo(
                            pass,
                            cls.id(),
                            ne,
                            cliffBytes,
                            maxInlinesPerOwner,
                            env,
                            nextVarId,
                            rewrites);
        }

        if (nb == cls.body() && !ctorsChanged && ns == cls.staticBlock() && ne == cls.enumInfo()) {
            return cls;
        }
        HirEnumInfo origEnum = cls.enumInfo();
        HirClass updated = cls.withBodyAndStatic(cls.params(), nb, newCtors, ns);
        return ne != origEnum ? updated.withEnumInfo(ne) : updated;
    }

    private static HirConstructor rewriteStandaloneConstructor(
            InlinePass pass,
            HirConstructor ctor,
            int rootBase,
            int cliffBytes,
            int maxInlinesPerOwner,
            EstimateEnv env,
            int[] nextVarId,
            int[] rewrites) {
        List<HirExpr> delValues = new ArrayList<>(ctor.delegateArgs().size());
        for (HirCallArg da : ctor.delegateArgs()) {
            delValues.add(da.value());
        }
        Set<HirExpr> approved =
                collectAndApproveSites(
                        List.of(ctor.preDelegateBody(), delValues, ctor.body()),
                        false,
                        ctor.isDelegating() ? 8 : rootBase,
                        OwnerKind.CALLABLE,
                        ctor.ownerId(),
                        -1,
                        cliffBytes,
                        maxInlinesPerOwner,
                        env);
        if (approved.isEmpty()) {
            return ctor;
        }
        int[] budget = {maxInlinesPerOwner};
        List<HirExpr> cPre =
                runApprovedList(
                        pass,
                        ctor.preDelegateBody(),
                        ctor.ownerId(),
                        approved,
                        env,
                        nextVarId,
                        budget,
                        rewrites);
        List<HirCallArg> cDel = ctor.delegateArgs();
        if (!cDel.isEmpty()) {
            List<HirCallArg> delCopy = null;
            for (int di = 0; di < cDel.size(); di++) {
                HirCallArg da = cDel.get(di);
                HirExpr nv =
                        pass.inlineExpr(
                                da.value(),
                                ctor.ownerId(),
                                -1,
                                env.module(),
                                env.inlineableFns(),
                                env.inlineableMethods(),
                                env.inlineableStaticMethods(),
                                env.crossModule(),
                                env.defInitTopFns(),
                                approved,
                                nextVarId,
                                budget,
                                rewrites);
                if (nv != da.value()) {
                    if (delCopy == null) {
                        delCopy = new ArrayList<>(cDel);
                    }
                    delCopy.set(di, da.withValue(nv));
                }
            }
            if (delCopy != null) {
                cDel = delCopy;
            }
        }
        List<HirExpr> cBody =
                runApprovedList(
                        pass,
                        ctor.body(),
                        ctor.ownerId(),
                        approved,
                        env,
                        nextVarId,
                        budget,
                        rewrites);
        return (cPre != ctor.preDelegateBody()
                        || cDel != ctor.delegateArgs()
                        || cBody != ctor.body())
                ? ctor.withBodies(ctor.params(), cPre, cDel, cBody)
                : ctor;
    }

    private static HirEnumInfo rewriteEnumInfo(
            InlinePass pass,
            int clsId,
            HirEnumInfo enumInfo,
            int cliffBytes,
            int maxInlinesPerOwner,
            EstimateEnv env,
            int[] nextVarId,
            int[] rewrites) {
        List<HirExpr> enumInits = new ArrayList<>();
        for (HirEnumInfo.HirEnumConstant ec : enumInfo.constants()) {
            if (ec.initExpr() != null) {
                enumInits.add(ec.initExpr());
            }
        }
        if (enumInits.isEmpty()) {
            return enumInfo;
        }
        Set<HirExpr> approved =
                collectAndApproveSites(
                        List.of(enumInits),
                        false,
                        8,
                        OwnerKind.ONE_SHOT,
                        clsId,
                        -1,
                        cliffBytes,
                        maxInlinesPerOwner,
                        env);
        if (approved.isEmpty()) {
            return enumInfo;
        }
        int[] budget = {maxInlinesPerOwner};
        return enumInfo.rewriteInits(init ->
                pass.inlineExpr(
                        init,
                        clsId,
                        -1,
                        env.module(),
                        env.inlineableFns(),
                        env.inlineableMethods(),
                        env.inlineableStaticMethods(),
                        env.crossModule(),
                        env.defInitTopFns(),
                        approved,
                        nextVarId,
                        budget,
                        rewrites));
    }

    private static List<HirExpr> approveAndInlineOwner(
            InlinePass pass,
            List<HirExpr> stmts,
            boolean tailEscapes,
            int basePrologueBytes,
            OwnerKind ownerKind,
            int ownerMethodId,
            int currentFnId,
            int cliffBytes,
            int maxInlinesPerOwner,
            EstimateEnv env,
            int[] nextVarId,
            int[] rewrites) {
        if (stmts.isEmpty()) {
            return stmts;
        }
        Set<HirExpr> approved =
                collectAndApproveSites(
                        List.of(stmts),
                        tailEscapes,
                        basePrologueBytes,
                        ownerKind,
                        ownerMethodId,
                        currentFnId,
                        cliffBytes,
                        maxInlinesPerOwner,
                        env);
        if (approved.isEmpty()) {
            return stmts;
        }
        return pass.inlineList(
                stmts,
                ownerMethodId,
                currentFnId,
                env.module(),
                env.inlineableFns(),
                env.inlineableMethods(),
                env.inlineableStaticMethods(),
                env.crossModule(),
                env.defInitTopFns(),
                approved,
                nextVarId,
                new int[] {maxInlinesPerOwner},
                rewrites);
    }

    private static List<HirExpr> runApprovedList(
            InlinePass pass,
            List<HirExpr> stmts,
            int ownerId,
            Set<HirExpr> approved,
            EstimateEnv env,
            int[] nextVarId,
            int[] budget,
            int[] rewrites) {
        return pass.inlineList(
                stmts,
                ownerId,
                -1,
                env.module(),
                env.inlineableFns(),
                env.inlineableMethods(),
                env.inlineableStaticMethods(),
                env.crossModule(),
                env.defInitTopFns(),
                approved,
                nextVarId,
                budget,
                rewrites);
    }

    // ---------------------------------------------------------------- site selection & budget

    static Set<HirExpr> collectAndApproveSites(
            List<List<HirExpr>> stmtGroups,
            boolean lastGroupTailEscapes,
            int basePrologueBytes,
            OwnerKind ownerKind,
            int ownerMethodId,
            int currentFnId,
            int cliffBytes,
            int maxInlinesPerOwner,
            EstimateEnv env) {
        int callerBytes = basePrologueBytes;
        for (int g = 0; g < stmtGroups.size(); g++) {
            boolean unwrapTail = lastGroupTailEscapes && g == stmtGroups.size() - 1;
            callerBytes +=
                    JvmBytecodeEstimator.estimateStatements(stmtGroups.get(g), unwrapTail, env);
        }

        Set<Integer> unboxedParams = findUnboxableInterfaceParams(currentFnId, env.module());
        Set<Integer> escapingVars = new HashSet<>();
        Map<Integer, List<Integer>> copySources = new LinkedHashMap<>();
        ScanCtx escapeCtx =
                new ScanCtx(
                        ownerMethodId,
                        currentFnId,
                        env,
                        Set.of(),
                        unboxedParams,
                        escapingVars,
                        copySources,
                        new int[] {0},
                        null);
        for (int g = 0; g < stmtGroups.size(); g++) {
            boolean tailEscapes = lastGroupTailEscapes && g == stmtGroups.size() - 1;
            collectInList(stmtGroups.get(g), !tailEscapes, 0, false, escapeCtx);
        }
        propagateEscapingCopies(escapingVars, copySources);

        Set<Integer> scalarizableVars = new HashSet<>(unboxedParams);
        for (List<HirExpr> group : stmtGroups) {
            collectScalarizableRecordVars(
                    group, ownerMethodId, currentFnId, env, escapingVars, scalarizableVars);
        }

        List<CandidateSite> candidates = new ArrayList<>();
        ScanCtx ctx =
                new ScanCtx(
                        ownerMethodId,
                        currentFnId,
                        env,
                        scalarizableVars,
                        unboxedParams,
                        escapingVars,
                        Map.of(),
                        new int[] {0},
                        candidates);
        for (int g = 0; g < stmtGroups.size(); g++) {
            boolean tailEscapes = lastGroupTailEscapes && g == stmtGroups.size() - 1;
            collectInList(stmtGroups.get(g), !tailEscapes, 0, false, ctx);
        }
        if (candidates.isEmpty()) {
            return Set.of();
        }
        Collections.sort(candidates);

        int hardCeiling = Math.max(MIN_HARD_CEILING_BYTES, 2 * cliffBytes);
        int lambdaCliff = cliffBytes + BORROW_LAMBDA_CLIFF_ALLOWANCE;
        Set<HirExpr> approved = Collections.newSetFromMap(new IdentityHashMap<>());
        for (CandidateSite site : candidates) {
            if (approved.size() >= maxInlinesPerOwner) {
                break;
            }
            if (isApproved(site, callerBytes, ownerKind, cliffBytes, lambdaCliff, hardCeiling)) {
                approved.add(site.callExpr());
                callerBytes = Math.max(0, callerBytes + site.effectiveDelta());
            }
        }
        return approved;
    }

    static boolean isApproved(
            CandidateSite site,
            int callerBytes,
            OwnerKind ownerKind,
            int cliffBytes,
            int lambdaCliff,
            int hardCeiling) {
        int delta = site.effectiveDelta();
        if (delta <= 0) {
            return true;
        }
        int projected = callerBytes + delta;
        if (projected > hardCeiling) {
            return false;
        }
        if (ownerKind == OwnerKind.ONE_SHOT
                || projected <= cliffBytes
                || site.unlocksUnboxedParam()) {
            return true;
        }
        if (callerBytes <= cliffBytes) {
            if (site.kind() == SynergyKind.TRIVIAL) {
                return projected <= cliffBytes + JvmBytecodeEstimator.TRIVIAL_DELTA_BYTES;
            }
            if (site.kind() == SynergyKind.BORROW_LAMBDA
                    || site.kind() == SynergyKind.SROA_RECORD) {
                return projected <= lambdaCliff;
            }
            return false;
        }
        return site.kind() != SynergyKind.ORDINARY;
    }

    // ---------------------------------------------------------------- scalarizable record & $u0

    private static Set<Integer> findUnboxableInterfaceParams(int fnId, HirModule module) {
        if (fnId < 0) {
            return Set.of();
        }
        HirFunction fn = module.function(fnId);
        if (fn == null || !fn.isCompiledClassMethod() || fn.ownerClassId() < 0) {
            return Set.of();
        }
        HirClass cls = module.clazz(fn.ownerClassId());
        if (cls == null || cls.typeId() == null) {
            return Set.of();
        }
        String memberName = null;
        for (Map.Entry<String, Integer> e : cls.methodFunctionIds().entrySet()) {
            if (e.getValue() == fnId) {
                memberName = e.getKey();
                break;
            }
        }
        if (memberName == null) {
            return Set.of();
        }
        LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(cls.typeId());
        if (thi == null) {
            return Set.of();
        }
        LoweringTargets.MemberSpec spec = thi.interfaceMembers().get(memberName);
        if (spec == null && thi.allBabbleInterfaceIds() != null) {
            for (String ancId : thi.allBabbleInterfaceIds()) {
                spec = InterfaceUnboxSpecializer.findInterfaceMemberSpec(module, ancId, memberName);
                if (spec != null) {
                    break;
                }
            }
        }
        if (spec == null || spec.unboxedCompanion() == null) {
            return Set.of();
        }
        LoweringTargets.UnboxParamLayout[] layouts = spec.unboxedCompanion().paramLayouts();
        if (layouts.length != fn.params().size()) {
            return Set.of();
        }
        Set<Integer> ids = new HashSet<>();
        for (int i = 0; i < layouts.length; i++) {
            HirParam p = fn.params().get(i);
            if (layouts[i] != null && p.var() != null && !p.var().cell() && !p.var().isCaptured()) {
                ids.add(p.var().id());
            }
        }
        return ids;
    }

    private static void collectScalarizableRecordVars(
            List<HirExpr> stmts,
            int ownerMethodId,
            int currentFnId,
            EstimateEnv env,
            Set<Integer> escapingVars,
            Set<Integer> out) {
        for (HirExpr s : stmts) {
            scanScalarizableRecordVars(s, ownerMethodId, currentFnId, env, escapingVars, out);
        }
    }

    private static void scanScalarizableRecordVars(
            HirExpr expr,
            int ownerMethodId,
            int currentFnId,
            EstimateEnv env,
            Set<Integer> escapingVars,
            Set<Integer> out) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Def d
                && d.target().kind() == LoweringTargets.DefKind.LEXICAL
                && d.var() != null
                && !d.var().cell()
                && !d.var().isCaptured()
                && d.var().primitiveKind() == PrimitiveKind.NONE
                && !escapingVars.contains(d.var().id())
                && isScalarizableRecordExpr(d.value(), ownerMethodId, currentFnId, env, out)) {
            out.add(d.var().id());
        }
        expr.forEachChild(child -> {
            scanScalarizableRecordVars(child, ownerMethodId, currentFnId, env, escapingVars, out);
        });
    }

    private static boolean isScalarizableRecordExpr(
            HirExpr expr,
            int ownerMethodId,
            int currentFnId,
            EstimateEnv env,
            Set<Integer> scalarizableVars) {
        if (expr == null) {
            return false;
        }
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        if (u instanceof HirExpr.VarRead vr) {
            return scalarizableVars.contains(vr.var().id());
        }
        if (u instanceof HirExpr.DirectNew r
                && r.plainRecord()
                && r.ctorIndex() == 0
                && (r.binding() == null || r.binding().isIdentityPositional())
                && (r.classId() < 0 || env.fastRecordTypeIds().contains(r.classTypeId()))) {
            return true;
        }
        if (u instanceof HirExpr.Block b && !b.statements().isEmpty()) {
            return isScalarizableRecordExpr(
                    b.statements().get(b.statements().size() - 1),
                    ownerMethodId,
                    currentFnId,
                    env,
                    scalarizableVars);
        }
        if (u instanceof HirExpr.If i) {
            return isScalarizableRecordExpr(
                            i.thenBranch(), ownerMethodId, currentFnId, env, scalarizableVars)
                    || isScalarizableRecordExpr(
                            i.elseBranch(), ownerMethodId, currentFnId, env, scalarizableVars);
        }
        InlinePass.ResolvedCallSite res =
                InlinePass.tryResolveCallSite(
                        u,
                        ownerMethodId,
                        currentFnId,
                        env.module(),
                        env.inlineableFns(),
                        env.inlineableMethods(),
                        env.inlineableStaticMethods(),
                        env.crossModule(),
                        env.defInitTopFns());
        return res != null && JvmBytecodeEstimator.fastRecordNewFieldCount(res.calleeFn(), env) > 0;
    }

    private static boolean isDirectUnboxedParamRead(HirExpr expr, Set<Integer> unboxedParams) {
        return !unboxedParams.isEmpty()
                && expr != null
                && HirRewriter.unwrapTransparent(expr) instanceof HirExpr.VarRead vr
                && unboxedParams.contains(vr.var().id());
    }

    // ---------------------------------------------------------------- pre-scan & context walk

    private static void collectInList(
            List<HirExpr> stmts,
            boolean tailNonEscaping,
            int loopDepth,
            boolean inThrowBranch,
            ScanCtx ctx) {
        int last = stmts.size() - 1;
        for (int i = 0; i <= last; i++) {
            collectInExpr(
                    stmts.get(i), (i < last) || tailNonEscaping, loopDepth, inThrowBranch, ctx);
        }
    }

    private static void collectInExpr(
            HirExpr expr, boolean nonEscaping, int loopDepth, boolean inThrowBranch, ScanCtx ctx) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }

        EstimateEnv env = ctx.env();
        if (ctx.out() != null) {
            InlinePass.ResolvedCallSite resolved =
                    InlinePass.tryResolveCallSite(
                            expr,
                            ctx.ownerMethodId(),
                            ctx.currentFnId(),
                            env.module(),
                            env.inlineableFns(),
                            env.inlineableMethods(),
                            env.inlineableStaticMethods(),
                            env.crossModule(),
                            env.defInitTopFns());
            if (resolved != null) {
                int myLex = ctx.lexicalIdx()[0]++;
                boolean recvScal =
                        isScalarizableRecordExpr(
                                resolved.receiverExpr(),
                                ctx.ownerMethodId(),
                                ctx.currentFnId(),
                                env,
                                ctx.scalarizableVars());
                boolean touchesUnboxedParam =
                        isDirectUnboxedParamRead(resolved.receiverExpr(), ctx.unboxedParamVars());
                long argScalMask = 0L;
                List<HirExpr> rArgs = resolved.args();
                for (int i = 0; i < rArgs.size() && i < 64; i++) {
                    HirExpr ra = rArgs.get(i);
                    if (isScalarizableRecordExpr(
                            ra,
                            ctx.ownerMethodId(),
                            ctx.currentFnId(),
                            env,
                            ctx.scalarizableVars())) {
                        argScalMask |= (1L << i);
                    }
                    if (isDirectUnboxedParamRead(ra, ctx.unboxedParamVars())) {
                        touchesUnboxedParam = true;
                    }
                }
                SiteAssessment sa =
                        JvmBytecodeEstimator.evaluateCallSite(
                                resolved, nonEscaping, recvScal, argScalMask, env);
                boolean unlocksUnboxed =
                        touchesUnboxedParam
                                && (sa.kind() == SynergyKind.SROA_RECORD
                                        || sa.kind() == SynergyKind.TRIVIAL);
                if (!inThrowBranch
                        || sa.kind() == SynergyKind.TRIVIAL
                        || sa.kind() == SynergyKind.BORROW_LAMBDA) {
                    ctx.out()
                            .add(
                                    new CandidateSite(
                                            expr,
                                            sa.kind(),
                                            unlocksUnboxed,
                                            priorityTierOf(sa.kind(), loopDepth),
                                            loopDepth,
                                            sa.effectiveDelta(),
                                            myLex));
                }
            }
        }

        switch (expr) {
            case HirExpr.Block b ->
                    collectInList(b.statements(), nonEscaping, loopDepth, inThrowBranch, ctx);
            case HirExpr.If i -> {
                collectInExpr(i.cond(), true, loopDepth, inThrowBranch, ctx);
                collectInExpr(
                        i.thenBranch(),
                        nonEscaping,
                        loopDepth,
                        inThrowBranch || JvmBytecodeEstimator.terminatesInThrow(i.thenBranch()),
                        ctx);
                if (i.elseBranch() != null) {
                    collectInExpr(
                            i.elseBranch(),
                            nonEscaping,
                            loopDepth,
                            inThrowBranch || JvmBytecodeEstimator.terminatesInThrow(i.elseBranch()),
                            ctx);
                }
            }
            case HirExpr.Match m -> {
                collectInExpr(
                        m.scrutinee(),
                        isNonEscapingMatchScrutinee(m),
                        loopDepth,
                        inThrowBranch,
                        ctx);
                for (HirExpr.MatchArm arm : m.arms()) {
                    collectInPattern(arm.pattern(), loopDepth, inThrowBranch, ctx);
                    collectInExpr(arm.guard(), true, loopDepth, inThrowBranch, ctx);
                    collectInExpr(
                            arm.body(),
                            nonEscaping,
                            loopDepth,
                            inThrowBranch || JvmBytecodeEstimator.terminatesInThrow(arm.body()),
                            ctx);
                }
                if (m.elseArm() != null) {
                    collectInExpr(
                            m.elseArm().body(),
                            nonEscaping,
                            loopDepth,
                            inThrowBranch
                                    || JvmBytecodeEstimator.terminatesInThrow(m.elseArm().body()),
                            ctx);
                }
            }
            case HirExpr.While w -> {
                collectInExpr(w.cond(), true, loopDepth + 1, inThrowBranch, ctx);
                collectInExpr(w.body(), true, loopDepth + 1, inThrowBranch, ctx);
            }
            case HirExpr.For f -> {
                if (f.countedRange() != null) {
                    HirExpr.CountedRangeLoop cr = f.countedRange();
                    collectInExpr(cr.start(), true, loopDepth, inThrowBranch, ctx);
                    collectInExpr(cr.end(), true, loopDepth, inThrowBranch, ctx);
                    collectInExpr(cr.step(), true, loopDepth, inThrowBranch, ctx);
                } else {
                    collectInExpr(f.iterable(), false, loopDepth, inThrowBranch, ctx);
                }
                collectInList(f.body(), true, loopDepth + 1, inThrowBranch, ctx);
            }
            case HirExpr.VarRead vr -> {
                if (ctx.out() == null && !nonEscaping && vr.var() != null) {
                    ctx.escapingVars().add(vr.var().id());
                }
            }
            case HirExpr.Def d -> {
                boolean localNonEsc =
                        d.target().kind() == LoweringTargets.DefKind.LEXICAL
                                && d.var() != null
                                && !d.var().isCaptured()
                                && !d.var().cell()
                                && !ctx.escapingVars().contains(d.var().id());
                if (ctx.out() == null && localNonEsc) {
                    recordDirectVarSources(d.var().id(), d.value(), ctx.copySources());
                }
                collectInExpr(d.value(), localNonEsc, loopDepth, inThrowBranch, ctx);
            }
            case HirExpr.VarAssign a -> {
                boolean localNonEsc =
                        a.operator() == null
                                && !a.var().isCaptured()
                                && !a.var().cell()
                                && !ctx.escapingVars().contains(a.var().id());
                if (ctx.out() == null && localNonEsc) {
                    recordDirectVarSources(a.var().id(), a.value(), ctx.copySources());
                }
                collectInExpr(a.value(), localNonEsc, loopDepth, inThrowBranch, ctx);
            }
            case HirExpr.FieldGet g when g.target() instanceof HirFieldTarget.ThisField ->
                    collectInExpr(g.receiver(), true, loopDepth, inThrowBranch, ctx);
            case HirExpr.Is i -> collectInExpr(i.left(), true, loopDepth, inThrowBranch, ctx);
            case HirExpr.Coerce c when c.op() instanceof org.babblelang.ir.hir.CoerceOp.NonNull ->
                    collectInExpr(c.operand(), nonEscaping, loopDepth, inThrowBranch, ctx);
            case HirExpr.Binary b -> {
                boolean nullEq =
                        (b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ)
                                && (isNullConst(b.left()) || isNullConst(b.right()));
                collectInExpr(b.left(), nullEq, loopDepth, inThrowBranch, ctx);
                collectInExpr(b.right(), nullEq, loopDepth, inThrowBranch, ctx);
            }
            case HirExpr.Annotation a ->
                    collectInExpr(a.operand(), nonEscaping, loopDepth, inThrowBranch, ctx);
            case HirExpr.Call c -> {
                switch (c.target()) {
                    case HirCallTarget.DirectBabble db -> {
                        collectInExpr(c.receiver(), true, loopDepth, inThrowBranch, ctx);
                        HirFunction targetFn =
                                resolveDirectTargetFn(
                                        db.targetFunctionId(), db.externalTarget(), env);
                        for (int idx = 0; idx < c.args().size(); idx++) {
                            collectInExpr(
                                    c.argExpr(idx),
                                    isNonEscapingParam(targetFn, idx),
                                    loopDepth,
                                    inThrowBranch,
                                    ctx);
                        }
                    }
                    case HirCallTarget.DirectStaticMethod ds -> {
                        collectInExpr(c.receiver(), true, loopDepth, inThrowBranch, ctx);
                        HirFunction targetFn =
                                resolveStaticMethodTargetFn(
                                        ds.targetFunctionId(), ds.externalTarget(), env);
                        for (int idx = 0; idx < c.args().size(); idx++) {
                            collectInExpr(
                                    c.argExpr(idx),
                                    isNonEscapingParam(targetFn, idx),
                                    loopDepth,
                                    inThrowBranch,
                                    ctx);
                        }
                    }
                    case HirCallTarget.DirectThisMethod dt -> {
                        HirFunction targetFn = resolveMethodTargetFn(dt, env);
                        HirClass recvCls = env.module().clazz(dt.classId());
                        boolean hasUnboxed =
                                recvCls != null
                                        && recvCls.unboxedMethodFunctionIds()
                                                .containsKey(dt.memberName());
                        boolean recvFieldOnly =
                                targetFn != null
                                        && JvmBytecodeEstimator.countOnlyThisFieldProjections(
                                                        targetFn.body(), targetFn.ownerClassId())
                                                > 0;
                        collectInExpr(
                                c.receiver(),
                                recvFieldOnly || hasUnboxed,
                                loopDepth,
                                inThrowBranch,
                                ctx);
                        for (int idx = 0; idx < c.args().size(); idx++) {
                            collectInExpr(
                                    c.argExpr(idx),
                                    isNonEscapingParam(targetFn, idx) || hasUnboxed,
                                    loopDepth,
                                    inThrowBranch,
                                    ctx);
                        }
                    }
                    case HirCallTarget.Interface ic -> {
                        collectInExpr(c.receiver(), false, loopDepth, inThrowBranch, ctx);
                        LoweringTargets.MemberSpec spec =
                                InterfaceUnboxSpecializer.findInterfaceMemberSpec(
                                        env.module(), ic.interfaceTypeId(), ic.memberName());
                        LoweringTargets.UnboxParamLayout[] layouts =
                                (spec != null && spec.unboxedCompanion() != null)
                                        ? spec.unboxedCompanion().paramLayouts()
                                        : null;
                        for (int idx = 0; idx < c.args().size(); idx++) {
                            collectInExpr(
                                    c.argExpr(idx),
                                    layouts != null && idx < layouts.length && layouts[idx] != null,
                                    loopDepth,
                                    inThrowBranch,
                                    ctx);
                        }
                    }
                    default ->
                            c.forEachChild(child ->
                                    collectInExpr(child, false, loopDepth, inThrowBranch, ctx));
                }
            }
            default ->
                    expr.forEachChild(
                            child -> collectInExpr(child, false, loopDepth, inThrowBranch, ctx));
        }
    }

    private static boolean isNullConst(HirExpr expr) {
        return HirRewriter.unwrapTransparent(expr) instanceof HirExpr.Const c && c.value() == null;
    }

    private static void recordDirectVarSources(
            int dstVarId, HirExpr expr, Map<Integer, List<Integer>> copySources) {
        if (expr == null) {
            return;
        }
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        if (u instanceof HirExpr.VarRead vr && vr.var() != null) {
            copySources.computeIfAbsent(dstVarId, k -> new ArrayList<>(2)).add(vr.var().id());
        } else if (u instanceof HirExpr.Block b && !b.statements().isEmpty()) {
            recordDirectVarSources(
                    dstVarId, b.statements().get(b.statements().size() - 1), copySources);
        } else if (u instanceof HirExpr.If i) {
            recordDirectVarSources(dstVarId, i.thenBranch(), copySources);
            recordDirectVarSources(dstVarId, i.elseBranch(), copySources);
        }
    }

    private static void propagateEscapingCopies(
            Set<Integer> escapingVars, Map<Integer, List<Integer>> copySources) {
        if (escapingVars.isEmpty() || copySources.isEmpty()) {
            return;
        }
        java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>(escapingVars);
        while (!queue.isEmpty()) {
            List<Integer> srcs = copySources.get(queue.poll());
            if (srcs != null) {
                for (int src : srcs) {
                    if (escapingVars.add(src)) {
                        queue.add(src);
                    }
                }
            }
        }
    }

    private static void collectInPattern(
            HirPattern pat, int loopDepth, boolean inThrowBranch, ScanCtx ctx) {
        switch (pat) {
            case HirPattern.ValueExpr v ->
                    collectInExpr(v.expr(), true, loopDepth, inThrowBranch, ctx);
            case HirPattern.Relational r ->
                    collectInExpr(r.rhs(), true, loopDepth, inThrowBranch, ctx);
            case HirPattern.RangeTest r -> {
                collectInExpr(r.lo(), true, loopDepth, inThrowBranch, ctx);
                collectInExpr(r.hi(), true, loopDepth, inThrowBranch, ctx);
                collectInExpr(r.step(), true, loopDepth, inThrowBranch, ctx);
            }
            case HirPattern.Membership m ->
                    collectInExpr(m.container(), false, loopDepth, inThrowBranch, ctx);
            case HirPattern.Bind b -> {
                if (b.inner() != null) {
                    collectInPattern(b.inner(), loopDepth, inThrowBranch, ctx);
                }
            }
            case HirPattern.Or o ->
                    o.alternatives()
                            .forEach(a -> collectInPattern(a, loopDepth, inThrowBranch, ctx));
            case HirPattern.RecordDestructure rd ->
                    rd.fieldPatterns()
                            .forEach(p -> collectInPattern(p, loopDepth, inThrowBranch, ctx));
            case HirPattern.SequenceDestructure sd ->
                    sd.elemPatterns()
                            .forEach(p -> collectInPattern(p, loopDepth, inThrowBranch, ctx));
            default -> {}
        }
    }

    private static boolean isNonEscapingMatchScrutinee(HirExpr.Match m) {
        if ((m.scrutineeVar() != null && m.scrutineeVar().isCaptured())
                || (m.elseArm() != null && m.elseArm().var() != null)) {
            return false;
        }
        for (HirExpr.MatchArm arm : m.arms()) {
            if (arm.pattern() instanceof HirPattern.Bind) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNonEscapingParam(HirFunction fn, int idx) {
        if (fn == null || idx >= fn.params().size()) {
            return false;
        }
        HirParam p = fn.params().get(idx);
        return p.var() != null
                && !p.var().isCaptured()
                && JvmBytecodeEstimator.countOnlyVarFieldProjections(fn.body(), p.var().id()) > 0;
    }

    private static HirFunction resolveDirectTargetFn(
            int targetFnId, LoweringTargets.ExportedFunctionTarget ext, EstimateEnv env) {
        return ext != null
                ? env.crossModule().get(ext.canonicalKey())
                : env.inlineableFns().get(targetFnId);
    }

    private static HirFunction resolveStaticMethodTargetFn(
            int targetFnId, LoweringTargets.ExportedFunctionTarget ext, EstimateEnv env) {
        if (ext != null) return env.crossModule().get(ext.canonicalKey());
        InlinePass.StaticMethodInlineInfo info = env.inlineableStaticMethods().get(targetFnId);
        return info != null ? info.fn() : null;
    }

    private static HirFunction resolveMethodTargetFn(
            HirCallTarget.DirectThisMethod call, EstimateEnv env) {
        if (call.externalClassJvmName() == null) {
            return env.inlineableMethods().get(call.targetFunctionId());
        }
        if (call.classTypeId() == null) {
            return null;
        }
        String key =
                CrossModuleInlineExporter.METHOD_KEY_PREFIX
                        + call.classTypeId()
                        + "#"
                        + call.memberName()
                        + (call.overloadAltIndex() >= 0 ? "$" + call.overloadAltIndex() : "");
        return env.crossModule().get(key);
    }

    private static int priorityTierOf(SynergyKind kind, int loopDepth) {
        return switch (kind) {
            case BORROW_LAMBDA, TRIVIAL -> 0;
            case SROA_RECORD, CONST_FOLD -> 1;
            case ORDINARY -> loopDepth > 0 ? 2 : 3;
        };
    }
}
