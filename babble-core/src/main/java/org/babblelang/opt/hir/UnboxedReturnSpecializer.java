package org.babblelang.opt.hir;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Sub-pass 2b of {@link ScalarReplacePass} ({@code BIP068}): synthesizes WebAssembly 3.0
 * multi-value {@code $r0} return companions for functions and methods returning a non-null plain
 * {@code fastRecord} with 1 to 6 primitive fields, and provides caller-side lookup/retargeting for
 * {@link ScalarReplacePass} and {@link RecordBetaReducer}.
 */
final class UnboxedReturnSpecializer {
    static final String SUFFIX = "$r0";

    private UnboxedReturnSpecializer() {}

    record Plan(
            Map<Integer, Integer> fnToCompanionId,
            Map<Integer, RecordLayout> fnReturnLayouts,
            Map<String, RecordLayout> ifaceMemberReturnLayouts,
            Set<Integer> companionIds,
            Set<String> plannedIfaceMembers) {
        static final Plan EMPTY = new Plan(Map.of(), Map.of(), Map.of(), Set.of(), Set.of());

        boolean isEmpty() {
            return fnToCompanionId.isEmpty() && ifaceMemberReturnLayouts.isEmpty();
        }

        /**
         * Returns the returned {@link RecordLayout} if {@code call} is a direct or interface call
         * eligible for {@code $r0} multi-value unpacking, or {@code null} otherwise.
         */
        RecordLayout layoutForCall(HirExpr call, HirModule module) {
            if (isEmpty() || call == null) {
                return null;
            }
            if (call.meta().checkedType() != null || call.meta().wideningRank() >= 0) {
                return null;
            }
            if (call instanceof HirExpr.InterfaceCall ic) {
                if (ic.memberName().endsWith(LoweringTargets.UnboxedCompanionSpec.SUFFIX)
                        || ic.memberName().endsWith(SUFFIX)
                        || ic.signature().hasOptionalMask()
                        || ic.signature().restIndex() >= 0
                        || (ic.binding() != null && !ic.binding().isIdentityPositional())) {
                    return null;
                }
                return ifaceMemberReturnLayouts.get(
                        ifaceMemberKey(ic.interfaceTypeId(), ic.memberName()));
            }
            int targetFnId = resolveDirectTargetFnId(call, module);
            if (targetFnId < 0) {
                return null;
            }
            return fnReturnLayouts.get(targetFnId);
        }

        /**
         * Retargets a qualifying call expression (for which {@link #layoutForCall} returned
         * non-null) to its {@code $r0} companion function or {@code $r0} interface slot.
         */
        HirExpr retargetCall(HirExpr call, HirModule module) {
            if (call instanceof HirExpr.InterfaceCall ic) {
                return new HirExpr.InterfaceCall(
                        ic.receiver(),
                        ic.receiverText(),
                        ic.selectorLine(),
                        ic.interfaceTypeId(),
                        ic.memberName() + SUFFIX,
                        ic.signature(),
                        ic.args(),
                        ic.binding(),
                        ic.meta());
            }
            int targetFnId = resolveDirectTargetFnId(call, module);
            Integer companionId = fnToCompanionId.get(targetFnId);
            if (companionId == null) {
                throw new IllegalStateException(
                        "BIP068: missing $r0 companion for function #" + targetFnId);
            }
            return switch (call) {
                case HirExpr.DirectBabbleCall dc ->
                        new HirExpr.DirectBabbleCall(
                                dc.callee(), companionId, null, dc.args(), dc.binding(), dc.meta());
                case HirExpr.DirectStaticMethodCall sc ->
                        new HirExpr.DirectStaticMethodCall(
                                sc.receiver(),
                                sc.memberName(),
                                sc.overloadAltIndex(),
                                companionId,
                                null,
                                sc.args(),
                                sc.binding(),
                                sc.meta());
                case HirExpr.DirectThisMethodCall mc ->
                        new HirExpr.DirectThisMethodCall(
                                mc.receiver(),
                                mc.receiverText(),
                                mc.classId(),
                                mc.externalClassJvmName(),
                                mc.classTypeId(),
                                mc.memberName(),
                                mc.overloadAltIndex(),
                                companionId,
                                mc.externalSignature(),
                                mc.args(),
                                mc.binding(),
                                mc.callSite(),
                                mc.meta());
                default ->
                        throw new IllegalStateException(
                                "BIP068: unexpected retargetCall node "
                                        + call.getClass().getSimpleName());
            };
        }
    }

    private static String ifaceMemberKey(String ifaceTypeId, String memberName) {
        return ifaceTypeId + "#" + memberName;
    }

    record Result(HirModule module, Plan plan) {}

    /**
     * Identifies eligible functions/methods with at least one potential direct call site, and
     * synthesizes their {@code $r0} companions. Unused companions (e.g. when SROA disqualifies all
     * callers) are pruned afterwards by {@link #pruneUnusedCompanions}.
     */
    static Result planAndSynthesize(
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            int[] nextVarId,
            int[] nextOwnerId) {
        // 1. Collect eligible direct callees.
        Map<Integer, RecordLayout> eligible = new LinkedHashMap<>();
        for (HirFunction fn : module.functions().values()) {
            RecordLayout layout = eligibleReturnLayout(fn, module, localLayouts);
            if (layout != null) {
                eligible.put(fn.id(), layout);
            }
        }
        if (eligible.isEmpty()) {
            return new Result(module, Plan.EMPTY);
        }

        // 2. Filter to candidates that have at least one direct call site in the module, and
        // collect qualifying InterfaceCall targets (BIP068-P2).
        Set<Integer> calledCandidates = new LinkedHashSet<>();
        Map<String, RecordLayout> ifaceMemberReturnLayouts = new LinkedHashMap<>();
        scanPotentialCallSites(
                module, localLayouts, eligible, calledCandidates, ifaceMemberReturnLayouts);
        if (calledCandidates.isEmpty() && ifaceMemberReturnLayouts.isEmpty()) {
            return new Result(module, Plan.EMPTY);
        }

        // 3. Synthesize $r0 companions for direct callees.
        Map<Integer, HirFunction> newFns = new LinkedHashMap<>(module.functions());
        Map<Integer, Integer> fnToCompanionId = new LinkedHashMap<>();
        Map<Integer, RecordLayout> fnReturnLayouts = new LinkedHashMap<>();
        Set<Integer> companionIds = new LinkedHashSet<>();

        for (int origId : calledCandidates) {
            HirFunction orig = module.function(origId);
            RecordLayout layout = eligible.get(origId);
            int compId = nextOwnerId[0]++;
            HirFunction comp = synthesizeReturnCompanion(orig, compId, layout, module, nextVarId);
            newFns.put(compId, comp);
            fnToCompanionId.put(origId, compId);
            fnReturnLayouts.put(origId, layout);
            companionIds.add(compId);
        }

        // 4. Synthesize $r0 companions for interface implementors and default methods (BIP068-P2).
        Map<Integer, HirClass> newClasses = new LinkedHashMap<>(module.classes());
        Map<Integer, HirInterface> newIfaces = new LinkedHashMap<>(module.interfaces());
        if (!ifaceMemberReturnLayouts.isEmpty()) {
            synthesizeInterfaceReturnCompanions(
                    module,
                    ifaceMemberReturnLayouts,
                    eligible,
                    newFns,
                    newClasses,
                    newIfaces,
                    fnToCompanionId,
                    companionIds,
                    nextVarId,
                    nextOwnerId);
        }

        HirModule updated =
                module.withUpdates(
                        module.topLevelStatements(),
                        newFns,
                        newClasses,
                        newIfaces,
                        nextVarId[0],
                        nextOwnerId[0]);
        return new Result(
                updated,
                new Plan(
                        fnToCompanionId,
                        fnReturnLayouts,
                        ifaceMemberReturnLayouts,
                        companionIds,
                        new LinkedHashSet<>(ifaceMemberReturnLayouts.keySet())));
    }

    /**
     * Removes any synthesized {@code $r0} companions that are not reachable from at least one
     * rewritten {@link HirExpr.UnpackCall} in a non-companion function, top-level statement, class
     * body/constructor, or static block.
     */
    static HirModule pruneUnusedCompanions(HirModule module, Plan plan, int[] nextVarId) {
        if (plan.isEmpty()) {
            return module;
        }
        Set<Integer> companionIds = plan.companionIds();
        Set<Integer> reachable = new HashSet<>();
        Set<String> usedIfaceMembers = new HashSet<>();
        Deque<Integer> worklist = new ArrayDeque<>();

        // Seed from all non-companion roots.
        for (HirExpr s : module.topLevelStatements()) {
            collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
        }
        for (HirFunction fn : module.functions().values()) {
            if (companionIds.contains(fn.id())) {
                continue;
            }
            for (HirParam p : fn.params()) {
                collectCalledCompanions(
                        p.defaultValue(), companionIds, reachable, usedIfaceMembers, worklist);
            }
            for (HirExpr s : fn.body()) {
                collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
            }
        }
        for (HirClass cls : module.classes().values()) {
            for (HirParam p : cls.params()) {
                collectCalledCompanions(
                        p.defaultValue(), companionIds, reachable, usedIfaceMembers, worklist);
            }
            for (HirExpr s : cls.body()) {
                collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
            }
            for (var ctor : cls.constructors()) {
                for (HirParam p : ctor.params()) {
                    collectCalledCompanions(
                            p.defaultValue(), companionIds, reachable, usedIfaceMembers, worklist);
                }
                for (HirExpr s : ctor.preDelegateBody()) {
                    collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
                }
                for (HirCallArg a : ctor.delegateArgs()) {
                    collectCalledCompanions(
                            a.value(), companionIds, reachable, usedIfaceMembers, worklist);
                }
                for (HirExpr s : ctor.body()) {
                    collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
                }
            }
            if (cls.staticBlock() != null) {
                for (HirExpr s : cls.staticBlock().body()) {
                    collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
                }
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            for (HirExpr s : iface.body()) {
                collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
            }
            if (iface.staticBlock() != null) {
                for (HirExpr s : iface.staticBlock().body()) {
                    collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
                }
            }
        }

        // Compute which interface members survived, and seed their implementor & default $r0
        // companions into the reachability worklist.
        Set<String> activeIfaceOwnerMembers = resolveUsedOwnerMembers(module, usedIfaceMembers);
        Map<Integer, HirInterface> prunedIfaces = new LinkedHashMap<>();
        boolean ifacesChanged = false;
        for (Map.Entry<Integer, HirInterface> e : module.interfaces().entrySet()) {
            HirInterface hi = e.getValue();
            if (hi.unboxedReturnMembers().isEmpty()) {
                prunedIfaces.put(e.getKey(), hi);
                continue;
            }
            Set<String> keptMembers = new LinkedHashSet<>();
            Map<String, Integer> keptDefaults = new LinkedHashMap<>();
            for (String m : hi.unboxedReturnMembers()) {
                if (activeIfaceOwnerMembers.contains(ifaceMemberKey(hi.typeId(), m))) {
                    keptMembers.add(m);
                    Integer defCompId = hi.unboxedReturnDefaultFunctionIds().get(m);
                    if (defCompId != null) {
                        keptDefaults.put(m, defCompId);
                        if (reachable.add(defCompId)) {
                            worklist.add(defCompId);
                        }
                    }
                }
            }
            if (keptMembers.size() != hi.unboxedReturnMembers().size()
                    || keptDefaults.size() != hi.unboxedReturnDefaultFunctionIds().size()) {
                ifacesChanged = true;
                prunedIfaces.put(
                        e.getKey(), hi.withUnboxedReturnMembers(keptMembers, keptDefaults));
            } else {
                prunedIfaces.put(e.getKey(), hi);
            }
        }

        Map<Integer, HirClass> prunedClasses = new LinkedHashMap<>();
        boolean classesChanged = false;
        for (Map.Entry<Integer, HirClass> e : module.classes().entrySet()) {
            HirClass hc = e.getValue();
            if (hc.unboxedReturnMethodFunctionIds().isEmpty()) {
                prunedClasses.put(e.getKey(), hc);
                continue;
            }
            Map<String, Integer> keptMethods = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> me : hc.unboxedReturnMethodFunctionIds().entrySet()) {
                if (classImplementsActiveMember(module, hc, me.getKey(), activeIfaceOwnerMembers)) {
                    keptMethods.put(me.getKey(), me.getValue());
                    if (reachable.add(me.getValue())) {
                        worklist.add(me.getValue());
                    }
                }
            }
            if (keptMethods.size() != hc.unboxedReturnMethodFunctionIds().size()) {
                classesChanged = true;
                prunedClasses.put(e.getKey(), hc.withUnboxedReturnMethodFunctionIds(keptMethods));
            } else {
                prunedClasses.put(e.getKey(), hc);
            }
        }

        // Transitively mark companions called from reachable companions.
        while (!worklist.isEmpty()) {
            int cid = worklist.poll();
            HirFunction cfn = module.function(cid);
            if (cfn == null) {
                continue;
            }
            for (HirParam p : cfn.params()) {
                collectCalledCompanions(
                        p.defaultValue(), companionIds, reachable, usedIfaceMembers, worklist);
            }
            for (HirExpr s : cfn.body()) {
                collectCalledCompanions(s, companionIds, reachable, usedIfaceMembers, worklist);
            }
        }

        if (reachable.size() == companionIds.size() && !ifacesChanged && !classesChanged) {
            return module;
        }
        Map<Integer, HirFunction> pruned = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            if (!companionIds.contains(e.getKey()) || reachable.contains(e.getKey())) {
                pruned.put(e.getKey(), e.getValue());
            }
        }
        return module.withUpdates(
                module.topLevelStatements(),
                pruned,
                classesChanged ? prunedClasses : module.classes(),
                ifacesChanged ? prunedIfaces : module.interfaces(),
                nextVarId[0],
                module.nextOwnerId());
    }

    // ---------------------------------------------------------------- eligibility & scanning

    private static RecordLayout eligibleReturnLayout(
            HirFunction fn, HirModule module, Map<String, RecordLayout> localLayouts) {
        if (fn.isMultiValueReturn()
                || fn.namespaceScope()
                || fn.body().isEmpty()
                || fn.bodyWideningRank() >= 0
                || fn.returnKind() != PrimitiveKind.NONE
                || fn.packRestIndex() >= 0
                || (fn.optionalCount() > 0
                        && fn.optionalMaskKind() != HirFunction.OptionalMaskKind.INT)
                || fn.jvmMethodName().endsWith(SUFFIX)) {
            return null;
        }
        // Non-method closures carry a per-function $env struct type that cannot be shared with a
        // cloned companion; class methods keep their captures on $this which has the same type.
        if (fn.ownerClassId() < 0 && !fn.capturedVars().isEmpty()) {
            return null;
        }
        LoweringTargets.UnboxParamLayout retUp = fn.returnRecordLayout();
        if (retUp == null) {
            return null;
        }
        RecordLayout layout =
                InterfaceUnboxSpecializer.resolveRecordLayout(retUp, localLayouts, module);
        if (layout == null || layout.fieldCount() < 1 || layout.fieldCount() > 6) {
            return null;
        }
        for (PrimitiveKind fk : layout.paramKinds()) {
            if (fk == null || !fk.isPrimitive()) {
                return null;
            }
        }
        if (UnboxedBorrowSpecializer.hasCapturedLocals(fn, module)) {
            return null;
        }
        if (containsDisqualifyingControlFlow(fn.body())) {
            return null;
        }
        return layout;
    }

    private static boolean containsDisqualifyingControlFlow(List<HirExpr> body) {
        boolean[] bad = {false};
        for (HirExpr s : body) {
            scanDisqualifying(s, bad);
            if (bad[0]) {
                return true;
            }
        }
        return false;
    }

    private static void scanDisqualifying(HirExpr expr, boolean[] bad) {
        if (expr == null || bad[0]) {
            return;
        }
        if (expr instanceof HirExpr.SelfTailCall
                || expr instanceof HirExpr.RecurseRef
                || expr instanceof HirExpr.Try
                || expr instanceof HirExpr.Parallel) {
            bad[0] = true;
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    scanDisqualifying(c, bad);
                    return c;
                });
    }

    private static void scanPotentialCallSites(
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            Map<Integer, RecordLayout> eligible,
            Set<Integer> out,
            Map<String, RecordLayout> ifaceMembersOut) {
        for (HirExpr s : module.topLevelStatements()) {
            scanCallsInExpr(s, module, localLayouts, eligible, out, ifaceMembersOut);
        }
        for (HirFunction fn : module.functions().values()) {
            for (HirExpr s : fn.body()) {
                scanCallsInExpr(s, module, localLayouts, eligible, out, ifaceMembersOut);
            }
        }
    }

    private static void scanCallsInExpr(
            HirExpr expr,
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            Map<Integer, RecordLayout> eligible,
            Set<Integer> out,
            Map<String, RecordLayout> ifaceMembersOut) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr.meta().checkedType() == null && expr.meta().wideningRank() < 0) {
            if (expr instanceof HirExpr.InterfaceCall ic
                    && !ic.memberName().endsWith(LoweringTargets.UnboxedCompanionSpec.SUFFIX)
                    && !ic.memberName().endsWith(SUFFIX)
                    && !ic.signature().hasOptionalMask()
                    && ic.signature().restIndex() < 0
                    && (ic.binding() == null || ic.binding().isIdentityPositional())) {
                LoweringTargets.MemberSpec ms =
                        InterfaceUnboxSpecializer.findInterfaceMemberSpec(
                                module, ic.interfaceTypeId(), ic.memberName());
                if (ms != null
                        && ms.callable()
                        && ms.unboxedCompanion() == null
                        && ms.returnLayout() != null) {
                    RecordLayout layout =
                            InterfaceUnboxSpecializer.resolveRecordLayout(
                                    ms.returnLayout(), localLayouts, module);
                    if (layout != null && layout.fieldCount() >= 1 && layout.fieldCount() <= 6) {
                        ifaceMembersOut.putIfAbsent(
                                ifaceMemberKey(ic.interfaceTypeId(), ic.memberName()), layout);
                    }
                }
            } else {
                int targetId = resolveDirectTargetFnId(expr, module);
                if (targetId >= 0 && eligible.containsKey(targetId)) {
                    out.add(targetId);
                }
            }
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    scanCallsInExpr(c, module, localLayouts, eligible, out, ifaceMembersOut);
                    return c;
                });
    }

    private static void synthesizeInterfaceReturnCompanions(
            HirModule module,
            Map<String, RecordLayout> ifaceMemberReturnLayouts,
            Map<Integer, RecordLayout> eligible,
            Map<Integer, HirFunction> newFns,
            Map<Integer, HirClass> newClasses,
            Map<Integer, HirInterface> newIfaces,
            Map<Integer, Integer> fnToCompanionId,
            Set<Integer> companionIds,
            int[] nextVarId,
            int[] nextOwnerId) {
        // Resolve each called (ifaceTypeId, memberName) to the owning interface that declares it.
        Map<String, RecordLayout> ownerMemberLayouts = new LinkedHashMap<>();
        for (Map.Entry<String, RecordLayout> e : ifaceMemberReturnLayouts.entrySet()) {
            int sep = e.getKey().lastIndexOf('#');
            String ifaceId = e.getKey().substring(0, sep);
            String memberName = e.getKey().substring(sep + 1);
            String ownerIfaceId = findDeclaringInterfaceId(module, ifaceId, memberName);
            if (ownerIfaceId != null) {
                ownerMemberLayouts.putIfAbsent(
                        ifaceMemberKey(ownerIfaceId, memberName), e.getValue());
            }
        }

        // Update interfaces: record unboxedReturnMembers and synthesize $r0 default methods.
        for (Map.Entry<Integer, HirInterface> e : module.interfaces().entrySet()) {
            HirInterface hi = e.getValue();
            if (hi.typeId() == null) {
                continue;
            }
            Set<String> members = new LinkedHashSet<>(hi.unboxedReturnMembers());
            Map<String, Integer> defaults =
                    new LinkedHashMap<>(hi.unboxedReturnDefaultFunctionIds());
            boolean changed = false;
            for (Map.Entry<String, RecordLayout> om : ownerMemberLayouts.entrySet()) {
                int sep = om.getKey().lastIndexOf('#');
                String ownerId = om.getKey().substring(0, sep);
                String memberName = om.getKey().substring(sep + 1);
                if (!ownerId.equals(hi.typeId())) {
                    continue;
                }
                if (members.add(memberName)) {
                    changed = true;
                }
                Integer defFnId = hi.defaultFunctionIds().get(memberName);
                if (defFnId != null && !defaults.containsKey(memberName)) {
                    RecordLayout layout = eligible.get(defFnId);
                    if (layout != null && layout.sameType(om.getValue())) {
                        Integer compId = fnToCompanionId.get(defFnId);
                        if (compId == null) {
                            HirFunction orig = module.function(defFnId);
                            compId = nextOwnerId[0]++;
                            HirFunction comp =
                                    synthesizeReturnCompanion(
                                            orig, compId, layout, module, nextVarId);
                            newFns.put(compId, comp);
                            fnToCompanionId.put(defFnId, compId);
                            companionIds.add(compId);
                        }
                        defaults.put(memberName, compId);
                        changed = true;
                    }
                }
            }
            if (changed) {
                newIfaces.put(e.getKey(), hi.withUnboxedReturnMembers(members, defaults));
            }
        }

        // Synthesize $r0 companions for every implementing class's matching method.
        for (Map.Entry<Integer, HirClass> e : module.classes().entrySet()) {
            HirClass cls = e.getValue();
            if (!cls.hasCompiledClass() || cls.isEnum() || cls.typeId() == null) {
                continue;
            }
            LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(cls.typeId());
            if (thi == null || thi.allBabbleInterfaceIds() == null) {
                continue;
            }
            Map<String, Integer> retMethods = null;
            for (String ifaceId : thi.allBabbleInterfaceIds()) {
                for (Map.Entry<String, RecordLayout> om : ownerMemberLayouts.entrySet()) {
                    int sep = om.getKey().lastIndexOf('#');
                    String ownerId = om.getKey().substring(0, sep);
                    String memberName = om.getKey().substring(sep + 1);
                    if (!ownerId.equals(ifaceId)) {
                        continue;
                    }
                    if ((retMethods != null && retMethods.containsKey(memberName))
                            || cls.unboxedReturnMethodFunctionIds().containsKey(memberName)
                            || cls.overloadMethodFunctionIds().containsKey(memberName)) {
                        continue;
                    }
                    Integer mid = cls.methodFunctionIds().get(memberName);
                    if (mid == null) {
                        continue;
                    }
                    RecordLayout layout = eligible.get(mid);
                    if (layout == null || !layout.sameType(om.getValue())) {
                        continue;
                    }
                    Integer compId = fnToCompanionId.get(mid);
                    if (compId == null) {
                        HirFunction orig = module.function(mid);
                        compId = nextOwnerId[0]++;
                        HirFunction comp =
                                synthesizeReturnCompanion(orig, compId, layout, module, nextVarId);
                        newFns.put(compId, comp);
                        fnToCompanionId.put(mid, compId);
                        companionIds.add(compId);
                    }
                    if (retMethods == null) {
                        retMethods = new LinkedHashMap<>(cls.unboxedReturnMethodFunctionIds());
                    }
                    retMethods.put(memberName, compId);
                }
            }
            if (retMethods != null) {
                newClasses.put(e.getKey(), cls.withUnboxedReturnMethodFunctionIds(retMethods));
            }
        }
    }

    private static String findDeclaringInterfaceId(
            HirModule module, String ifaceTypeId, String memberName) {
        LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(ifaceTypeId);
        if (thi == null) {
            return null;
        }
        if (thi.interfaceMembers().containsKey(memberName)) {
            return ifaceTypeId;
        }
        if (thi.allBabbleInterfaceIds() != null) {
            for (String ancId : thi.allBabbleInterfaceIds()) {
                LoweringTargets.TypeHierarchyInfo ancInfo = module.typeHierarchy(ancId);
                if (ancInfo != null && ancInfo.interfaceMembers().containsKey(memberName)) {
                    return ancId;
                }
            }
        }
        return null;
    }

    private static Set<String> resolveUsedOwnerMembers(
            HirModule module, Set<String> usedIfaceMembers) {
        Set<String> out = new HashSet<>();
        for (String key : usedIfaceMembers) {
            int sep = key.lastIndexOf('#');
            String ifaceId = key.substring(0, sep);
            String memberName = key.substring(sep + 1);
            String owner = findDeclaringInterfaceId(module, ifaceId, memberName);
            if (owner != null) {
                out.add(ifaceMemberKey(owner, memberName));
            }
        }
        return out;
    }

    private static boolean classImplementsActiveMember(
            HirModule module, HirClass hc, String memberName, Set<String> activeIfaceOwnerMembers) {
        if (hc.typeId() == null || activeIfaceOwnerMembers.isEmpty()) {
            return false;
        }
        LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(hc.typeId());
        if (thi == null || thi.allBabbleInterfaceIds() == null) {
            return false;
        }
        for (String ifaceId : thi.allBabbleInterfaceIds()) {
            if (activeIfaceOwnerMembers.contains(ifaceMemberKey(ifaceId, memberName))) {
                return true;
            }
        }
        return false;
    }

    static int resolveDirectTargetFnId(HirExpr expr, HirModule module) {
        if (expr instanceof HirExpr.DirectBabbleCall dc) {
            return dc.externalTarget() == null ? dc.targetFunctionId() : -1;
        }
        if (expr instanceof HirExpr.DirectStaticMethodCall sc) {
            return sc.externalTarget() == null ? sc.targetFunctionId() : -1;
        }
        if (expr instanceof HirExpr.DirectThisMethodCall mc) {
            if (mc.externalClassJvmName() != null) {
                return -1;
            }
            if (mc.targetFunctionId() >= 0) {
                return mc.targetFunctionId();
            }
            if (mc.classId() >= 0) {
                HirClass cls = module.clazz(mc.classId());
                if (cls != null) {
                    if (mc.overloadAltIndex() >= 0) {
                        List<Integer> ovs = cls.overloadMethodFunctionIds().get(mc.memberName());
                        if (ovs != null && mc.overloadAltIndex() < ovs.size()) {
                            return ovs.get(mc.overloadAltIndex());
                        }
                    }
                    Integer mid = cls.methodFunctionIds().get(mc.memberName());
                    if (mid != null) {
                        return mid;
                    }
                }
            }
        }
        return -1;
    }

    private static void collectCalledCompanions(
            HirExpr expr,
            Set<Integer> companionIds,
            Set<Integer> reachable,
            Set<String> usedIfaceMembers,
            Deque<Integer> worklist) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.UnpackCall uc) {
            if (uc.call() instanceof HirExpr.InterfaceCall ic && ic.memberName().endsWith(SUFFIX)) {
                String baseMember =
                        ic.memberName().substring(0, ic.memberName().length() - SUFFIX.length());
                usedIfaceMembers.add(ifaceMemberKey(ic.interfaceTypeId(), baseMember));
            } else {
                int tid =
                        switch (uc.call()) {
                            case HirExpr.DirectBabbleCall dc -> dc.targetFunctionId();
                            case HirExpr.DirectStaticMethodCall sc -> sc.targetFunctionId();
                            case HirExpr.DirectThisMethodCall mc -> mc.targetFunctionId();
                            default -> -1;
                        };
                if (tid >= 0 && companionIds.contains(tid) && reachable.add(tid)) {
                    worklist.add(tid);
                }
            }
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    collectCalledCompanions(c, companionIds, reachable, usedIfaceMembers, worklist);
                    return c;
                });
    }

    // ---------------------------------------------------------------- companion synthesis

    private static HirFunction synthesizeReturnCompanion(
            HirFunction orig, int compId, RecordLayout layout, HirModule module, int[] nextVarId) {
        Map<Integer, HirVar> varRemap = new HashMap<>();
        List<HirParam> newParams = new ArrayList<>(orig.params().size());
        List<HirVar> newDeclaredVars = new ArrayList<>();

        for (HirParam p : orig.params()) {
            HirVar pv = p.var();
            HirVar npv = null;
            if (pv != null) {
                npv = pv.withIdAndOwner(nextVarId[0]++, compId);
                varRemap.put(pv.id(), npv);
            }
            HirExpr newDef =
                    p.defaultValue() != null
                            ? cloneAndRewriteExpr(
                                    p.defaultValue(),
                                    orig,
                                    compId,
                                    null,
                                    layout,
                                    module,
                                    varRemap,
                                    nextVarId)
                            : null;
            newParams.add(
                    new HirParam(
                            p.name(),
                            npv,
                            p.kind(),
                            p.wideningRank(),
                            p.checkedType(),
                            p.memberIndex(),
                            newDef,
                            p.samTarget(),
                            p.ownership(),
                            p.mutable(),
                            p.line(),
                            p.nominalDescriptor()));
        }

        HirVar clonedThisVar = null;
        for (HirVar v : orig.declaredVars()) {
            HirVar nv = varRemap.get(v.id());
            if (nv == null) {
                nv = v.withIdAndOwner(nextVarId[0]++, compId);
                varRemap.put(v.id(), nv);
            }
            newDeclaredVars.add(nv);
            if (orig.ownerClassId() >= 0
                    && (v.kind() == VariableKind.THIS || "this".equals(v.name()))) {
                clonedThisVar = nv;
            }
        }

        List<HirExpr> clonedBody = new ArrayList<>(orig.body().size());
        for (HirExpr stmt : orig.body()) {
            clonedBody.add(
                    cloneAndRewriteExpr(
                            stmt,
                            orig,
                            compId,
                            clonedThisVar,
                            layout,
                            module,
                            varRemap,
                            nextVarId));
        }

        // Convert the tail expression of the body into ReturnFields.
        if (!clonedBody.isEmpty()) {
            int last = clonedBody.size() - 1;
            clonedBody.set(
                    last, wrapTailAsReturnFields(clonedBody.get(last), layout, compId, nextVarId));
        }

        String compName = orig.name() != null ? orig.name() + SUFFIX : null;
        String compMember = orig.memberName() != null ? orig.memberName() + SUFFIX : null;
        String compJvm = orig.jvmMethodName() + SUFFIX;

        return new HirFunction(
                compId,
                compName,
                compJvm,
                orig.ownerClassId(),
                compMember,
                false,
                new String[0],
                newDeclaredVars,
                orig.capturedVars(),
                newParams,
                orig.requiredParams(),
                orig.keywordOnlyStart(),
                orig.restIndex(),
                orig.packRestIndex(),
                orig.returnKind(),
                -1,
                orig.effects(),
                clonedBody,
                orig.line(),
                orig.sourceModule(),
                orig.returnNominalDescriptor(),
                orig.isInterfaceDefault(),
                orig.ownerInterfaceId(),
                orig.lambdaOwnerJvmName(),
                orig.lambdaOwnerIsInterface(),
                layout.paramKinds(),
                orig.returnRecordLayout());
    }

    private static HirExpr cloneAndRewriteExpr(
            HirExpr expr,
            HirFunction orig,
            int compId,
            HirVar clonedThisVar,
            RecordLayout layout,
            HirModule module,
            Map<Integer, HirVar> varRemap,
            int[] nextVarId) {
        if (expr == null) {
            return null;
        }
        HirExpr renamed =
                InlineSubstHelper.alphaRename(
                        expr, varRemap, Map.of(), null, null, null, -1, module, compId, nextVarId);
        return rewriteCompanionReturnsAndRecursion(
                renamed, orig, compId, clonedThisVar, layout, module, varRemap, nextVarId);
    }

    private static HirExpr rewriteCompanionReturnsAndRecursion(
            HirExpr expr,
            HirFunction orig,
            int compId,
            HirVar clonedThisVar,
            RecordLayout layout,
            HirModule module,
            Map<Integer, HirVar> varRemap,
            int[] nextVarId) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.Return r) {
            HirExpr nv =
                    rewriteCompanionReturnsAndRecursion(
                            r.value(),
                            orig,
                            compId,
                            clonedThisVar,
                            layout,
                            module,
                            varRemap,
                            nextVarId);
            return wrapValueAsReturnFields(nv, layout, compId, r.meta().line(), nextVarId);
        }
        if (expr instanceof HirExpr.SelfRecurseCall src) {
            List<HirExpr> newArgs =
                    HirRewriter.rewriteList(
                            src.args(),
                            a ->
                                    rewriteCompanionReturnsAndRecursion(
                                            a,
                                            orig,
                                            compId,
                                            clonedThisVar,
                                            layout,
                                            module,
                                            varRemap,
                                            nextVarId));
            if (orig.ownerClassId() >= 0) {
                HirClass cls = module.clazz(orig.ownerClassId());
                ExprMeta thisMeta =
                        new ExprMeta(
                                src.meta().line(),
                                PrimitiveKind.NONE,
                                -1,
                                null,
                                EffectSet.EMPTY,
                                false,
                                false,
                                false,
                                false,
                                null,
                                false,
                                true);
                HirExpr recv = new HirExpr.ThisRef(clonedThisVar, orig.ownerClassId(), thisMeta);
                List<HirCallArg> callArgs = new ArrayList<>(newArgs.size());
                for (HirExpr a : newArgs) {
                    callArgs.add(new HirCallArg(null, a));
                }
                return new HirExpr.DirectThisMethodCall(
                        recv,
                        null,
                        orig.ownerClassId(),
                        null,
                        cls != null ? cls.typeId() : null,
                        orig.memberName(),
                        -1,
                        orig.id(),
                        null,
                        callArgs,
                        src.binding(),
                        null,
                        src.meta());
            }
            ExprMeta fnRefMeta =
                    new ExprMeta(
                            src.meta().line(),
                            PrimitiveKind.NONE,
                            -1,
                            null,
                            EffectSet.EMPTY,
                            true,
                            false,
                            true,
                            false,
                            null,
                            false,
                            true);
            return new HirExpr.DirectBabbleCall(
                    new HirExpr.FunctionRef(orig.id(), fnRefMeta),
                    orig.id(),
                    null,
                    newArgs,
                    src.binding(),
                    src.meta());
        }
        if (expr instanceof HirExpr.ThisRef tr && tr.var() != null) {
            HirVar mapped = varRemap.get(tr.var().id());
            return mapped != null
                    ? new HirExpr.ThisRef(mapped, tr.enclosingClassId(), tr.meta())
                    : tr;
        }
        return HirRewriter.rewriteChildren(
                expr,
                c ->
                        rewriteCompanionReturnsAndRecursion(
                                c,
                                orig,
                                compId,
                                clonedThisVar,
                                layout,
                                module,
                                varRemap,
                                nextVarId));
    }

    private static HirExpr wrapTailAsReturnFields(
            HirExpr tail, RecordLayout layout, int compId, int[] nextVarId) {
        if (tail instanceof HirExpr.ReturnFields || tail instanceof HirExpr.Throw) {
            return tail;
        }
        if (tail instanceof HirExpr.Block b
                && !b.opensNamespaceScope()
                && !b.statements().isEmpty()
                && b.innerWideningRank() < 0
                && b.meta().wideningRank() < 0
                && b.meta().checkedType() == null) {
            List<HirExpr> stmts = new ArrayList<>(b.statements());
            int last = stmts.size() - 1;
            stmts.set(last, wrapTailAsReturnFields(stmts.get(last), layout, compId, nextVarId));
            return new HirExpr.Block(
                    stmts, false, b.declaredNames(), b.declaredVars(), -1, b.meta());
        }
        if (tail instanceof HirExpr.If i
                && i.elseBranch() != null
                && i.meta().wideningRank() < 0
                && i.meta().checkedType() == null) {
            HirExpr tb = wrapTailAsReturnFields(i.thenBranch(), layout, compId, nextVarId);
            HirExpr eb = wrapTailAsReturnFields(i.elseBranch(), layout, compId, nextVarId);
            return new HirExpr.If(i.cond(), tb, eb, i.meta());
        }
        return wrapValueAsReturnFields(tail, layout, compId, tail.meta().line(), nextVarId);
    }

    private static HirExpr wrapValueAsReturnFields(
            HirExpr value, RecordLayout layout, int compId, int line, int[] nextVarId) {
        int retId = nextVarId[0]++;
        HirVar retVar =
                new HirVar(
                        retId,
                        "$ret",
                        VariableKind.DEFINITION,
                        compId,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true);
        ExprMeta defMeta =
                new ExprMeta(
                        line,
                        PrimitiveKind.NONE,
                        -1,
                        null,
                        value != null ? value.meta().effects() : EffectSet.EMPTY,
                        false,
                        false,
                        false,
                        false,
                        null,
                        false,
                        true);
        HirExpr defStmt =
                new HirExpr.Def(
                        retVar.name(),
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        retVar,
                        value,
                        defMeta);
        ExprMeta readMeta =
                new ExprMeta(
                        line,
                        PrimitiveKind.NONE,
                        -1,
                        null,
                        EffectSet.EMPTY,
                        false,
                        false,
                        false,
                        false,
                        null,
                        false,
                        true);
        HirExpr varRead = new HirExpr.VarRead(retVar, readMeta);
        int n = layout.fieldCount();
        List<HirExpr> fieldReads = new ArrayList<>(n);
        for (int f = 0; f < n; f++) {
            PrimitiveKind fk = layout.paramKinds()[f];
            ExprMeta fm =
                    new ExprMeta(line, fk, -1, null, EffectSet.EMPTY, fk.isPrimitive(), false);
            fieldReads.add(
                    new HirExpr.ThisFieldGet(
                            varRead,
                            retVar.name(),
                            layout.classId(),
                            layout.classId() < 0 ? layout.classJvmName() : null,
                            layout.memberIndices()[f],
                            layout.fieldNames()[f],
                            fk,
                            true,
                            true,
                            fm));
        }
        ExprMeta retMeta =
                new ExprMeta(line, PrimitiveKind.NONE, -1, null, EffectSet.EMPTY, false, false);
        HirExpr retFields = new HirExpr.ReturnFields(fieldReads, retMeta);
        return new HirExpr.Block(
                List.of(defStmt, retFields), false, new String[0], List.of(retVar), -1, retMeta);
    }
}
