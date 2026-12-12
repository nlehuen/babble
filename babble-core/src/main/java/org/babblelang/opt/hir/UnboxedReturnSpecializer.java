package org.babblelang.opt.hir;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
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
            Set<String> plannedIfaceMembers,
            Set<Integer> keepCompanionIds,
            Map<String, RecordLayout> localLayouts,
            Map<String, LoweringTargets.UnboxParamLayout> externalUnboxedReturnMethods,
            boolean hasExternalCalls,
            boolean synthesizedAny) {
        static final Plan EMPTY =
                new Plan(
                        Map.of(), Map.of(), Map.of(), Set.of(), Set.of(), Set.of(), Map.of(),
                        Map.of(), false, false);

        boolean isEmpty() {
            return fnToCompanionId.isEmpty()
                    && ifaceMemberReturnLayouts.isEmpty()
                    && keepCompanionIds.isEmpty()
                    && !hasExternalCalls;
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
            LoweringTargets.UnboxParamLayout extUp =
                    externalUnboxedReturnLayout(call, externalUnboxedReturnMethods);
            if (extUp != null) {
                return InterfaceUnboxSpecializer.resolveRecordLayout(extUp, localLayouts, module);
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
            if (externalUnboxedReturnLayout(call, externalUnboxedReturnMethods) != null) {
                return call;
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
            Map<String, LoweringTargets.UnboxParamLayout> externalUnboxedReturnMethods,
            int[] nextVarId,
            int[] nextOwnerId) {
        Map<String, LoweringTargets.UnboxParamLayout> extMethods =
                externalUnboxedReturnMethods != null ? externalUnboxedReturnMethods : Map.of();
        // 1. Collect eligible direct callees and index any $r0 companions already synthesized
        // in an earlier PassManager fixpoint iteration so we reuse them instead of duplicating.
        Map<Integer, RecordLayout> eligible = new LinkedHashMap<>();
        Map<String, Integer> existingR0ByBaseJvm = new HashMap<>();
        for (HirFunction fn : module.functions().values()) {
            if (fn.isMultiValueReturn()
                    && fn.jvmMethodName() != null
                    && fn.jvmMethodName().endsWith(SUFFIX)) {
                String base =
                        fn.jvmMethodName()
                                .substring(0, fn.jvmMethodName().length() - SUFFIX.length());
                existingR0ByBaseJvm.put(base, fn.id());
            } else {
                RecordLayout layout = eligibleReturnLayout(fn, module, localLayouts);
                if (layout != null) {
                    eligible.put(fn.id(), layout);
                }
            }
        }

        // 2. Scan potential local, interface, and cross-module call sites.
        Set<Integer> calledCandidates = new LinkedHashSet<>();
        Map<String, RecordLayout> ifaceMemberReturnLayouts = new LinkedHashMap<>();
        boolean[] hasExternalCalls = {false};
        scanPotentialCallSites(
                module,
                localLayouts,
                extMethods,
                eligible,
                calledCandidates,
                ifaceMemberReturnLayouts,
                hasExternalCalls);

        // 2b. Include exported top-level functions & static methods so downstream modules can call
        // their $r0 companions directly across module boundaries.
        for (LoweringTargets.ExportedFunctionTarget eft : module.ownExportedFunctions().values()) {
            int tid = eft.targetFunctionId();
            if (tid >= 0
                    && module.className().equals(eft.ownerJvmName())
                    && eligible.containsKey(tid)) {
                HirFunction orig = module.function(tid);
                if (orig != null && orig.ownerClassId() < 0 && orig.capturedVars().isEmpty()) {
                    calledCandidates.add(tid);
                }
            }
        }

        boolean hasModuleExports = module.exports().length > 0;
        if (calledCandidates.isEmpty()
                && ifaceMemberReturnLayouts.isEmpty()
                && !hasExternalCalls[0]
                && (!hasModuleExports || eligible.isEmpty())) {
            return new Result(module, Plan.EMPTY);
        }

        // 3. Synthesize (or reuse) $r0 companions for direct callees.
        Map<Integer, HirFunction> newFns = new LinkedHashMap<>(module.functions());
        Map<Integer, Integer> fnToCompanionId = new LinkedHashMap<>();
        Map<Integer, RecordLayout> fnReturnLayouts = new LinkedHashMap<>();
        Set<Integer> companionIds = new LinkedHashSet<>();
        Set<Integer> keepCompanionIds = new LinkedHashSet<>();
        boolean[] synthesizedAny = {false};

        for (int origId : calledCandidates) {
            RecordLayout layout = eligible.get(origId);
            getOrCreateCompanion(
                    origId,
                    layout,
                    module,
                    existingR0ByBaseJvm,
                    newFns,
                    fnToCompanionId,
                    companionIds,
                    nextVarId,
                    nextOwnerId,
                    synthesizedAny);
            fnReturnLayouts.put(origId, layout);
        }

        // Publish $r0 metadata on ownExportedFunctions and pin those companions against pruning.
        Map<String, LoweringTargets.ExportedFunctionTarget> updatedExports = null;
        for (Map.Entry<String, LoweringTargets.ExportedFunctionTarget> e :
                module.ownExportedFunctions().entrySet()) {
            LoweringTargets.ExportedFunctionTarget eft = e.getValue();
            int tid = eft.targetFunctionId();
            Integer compId =
                    tid >= 0 && module.className().equals(eft.ownerJvmName())
                            ? fnToCompanionId.get(tid)
                            : null;
            if (compId != null) {
                keepCompanionIds.add(compId);
                if (eft.unboxedReturnFunctionId() != compId) {
                    HirFunction orig = module.function(tid);
                    if (updatedExports == null) {
                        updatedExports = new LinkedHashMap<>(module.ownExportedFunctions());
                    }
                    updatedExports.put(
                            e.getKey(), eft.withUnboxedReturn(compId, orig.returnRecordLayout()));
                    synthesizedAny[0] = true;
                }
            }
        }

        // 4. Synthesize $r0 companions for interface implementors and default methods (BIP068-P2),
        // plus cross-module exported class methods and interface defaults when the module exports.
        Map<Integer, HirClass> newClasses = new LinkedHashMap<>(module.classes());
        Map<Integer, HirInterface> newIfaces = new LinkedHashMap<>(module.interfaces());
        if (!ifaceMemberReturnLayouts.isEmpty()) {
            synthesizeInterfaceReturnCompanions(
                    module,
                    ifaceMemberReturnLayouts,
                    eligible,
                    existingR0ByBaseJvm,
                    newFns,
                    newClasses,
                    newIfaces,
                    fnToCompanionId,
                    companionIds,
                    nextVarId,
                    nextOwnerId,
                    synthesizedAny);
        }
        if (hasModuleExports && !eligible.isEmpty()) {
            synthesizeExportedClassAndDefaultCompanions(
                    module,
                    eligible,
                    existingR0ByBaseJvm,
                    newFns,
                    newClasses,
                    newIfaces,
                    fnToCompanionId,
                    companionIds,
                    keepCompanionIds,
                    nextVarId,
                    nextOwnerId,
                    synthesizedAny);
        }

        if (fnToCompanionId.isEmpty()
                && ifaceMemberReturnLayouts.isEmpty()
                && keepCompanionIds.isEmpty()
                && !hasExternalCalls[0]) {
            return new Result(module, Plan.EMPTY);
        }

        HirModule updated =
                module.withUpdates(
                        module.topLevelStatements(),
                        newFns,
                        newClasses,
                        newIfaces,
                        nextVarId[0],
                        nextOwnerId[0]);
        if (updatedExports != null) {
            updated = updated.withOwnExportedFunctions(updatedExports);
        }
        return new Result(
                updated,
                new Plan(
                        fnToCompanionId,
                        fnReturnLayouts,
                        ifaceMemberReturnLayouts,
                        companionIds,
                        new LinkedHashSet<>(ifaceMemberReturnLayouts.keySet()),
                        keepCompanionIds,
                        localLayouts,
                        extMethods,
                        hasExternalCalls[0],
                        synthesizedAny[0]));
    }

    private static int getOrCreateCompanion(
            int origId,
            RecordLayout layout,
            HirModule module,
            Map<String, Integer> existingR0ByBaseJvm,
            Map<Integer, HirFunction> newFns,
            Map<Integer, Integer> fnToCompanionId,
            Set<Integer> companionIds,
            int[] nextVarId,
            int[] nextOwnerId,
            boolean[] synthesizedAny) {
        Integer existing = fnToCompanionId.get(origId);
        if (existing != null) {
            return existing;
        }
        HirFunction orig = module.function(origId);
        Integer reused = existingR0ByBaseJvm.get(orig.jvmMethodName());
        if (reused != null) {
            fnToCompanionId.put(origId, reused);
            return reused;
        }
        int compId = nextOwnerId[0]++;
        HirFunction comp =
                UnboxedReturnCompanionBuilder.synthesizeReturnCompanion(
                        orig, compId, layout, module, nextVarId);
        newFns.put(compId, comp);
        fnToCompanionId.put(origId, compId);
        existingR0ByBaseJvm.put(orig.jvmMethodName(), compId);
        companionIds.add(compId);
        synthesizedAny[0] = true;
        return compId;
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
        Set<Integer> keepCompanionIds = plan.keepCompanionIds();
        Set<Integer> reachable = new HashSet<>(keepCompanionIds);
        Set<String> usedIfaceMembers = new HashSet<>();
        Deque<Integer> worklist = new ArrayDeque<>(keepCompanionIds);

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
            if (hi.unboxedReturnMembers().isEmpty()
                    && hi.unboxedReturnDefaultFunctionIds().isEmpty()) {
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
            for (Map.Entry<String, Integer> de : hi.unboxedReturnDefaultFunctionIds().entrySet()) {
                if (keepCompanionIds.contains(de.getValue())) {
                    keptDefaults.putIfAbsent(de.getKey(), de.getValue());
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
                if (keepCompanionIds.contains(me.getValue())
                        || classImplementsActiveMember(
                                module, hc, me.getKey(), activeIfaceOwnerMembers)) {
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

    private static LoweringTargets.UnboxParamLayout externalUnboxedReturnLayout(
            HirExpr call,
            Map<String, LoweringTargets.UnboxParamLayout> externalUnboxedReturnMethods) {
        if (call instanceof HirExpr.DirectBabbleCall dc && dc.externalTarget() != null) {
            return dc.externalTarget().unboxedReturnFunctionId() >= 0
                    ? dc.externalTarget().unboxedReturnLayout()
                    : null;
        }
        if (call instanceof HirExpr.DirectStaticMethodCall sc && sc.externalTarget() != null) {
            return sc.externalTarget().unboxedReturnFunctionId() >= 0
                    ? sc.externalTarget().unboxedReturnLayout()
                    : null;
        }
        if (call instanceof HirExpr.DirectThisMethodCall mc
                && mc.externalClassJvmName() != null
                && mc.overloadAltIndex() < 0
                && mc.classTypeId() != null) {
            return externalUnboxedReturnMethods.get(mc.classTypeId() + "#" + mc.memberName());
        }
        return null;
    }

    private static void scanPotentialCallSites(
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            Map<String, LoweringTargets.UnboxParamLayout> extMethods,
            Map<Integer, RecordLayout> eligible,
            Set<Integer> out,
            Map<String, RecordLayout> ifaceMembersOut,
            boolean[] hasExternalCalls) {
        for (HirExpr s : module.topLevelStatements()) {
            scanCallsInExpr(
                    s,
                    module,
                    localLayouts,
                    extMethods,
                    eligible,
                    out,
                    ifaceMembersOut,
                    hasExternalCalls);
        }
        for (HirFunction fn : module.functions().values()) {
            for (HirExpr s : fn.body()) {
                scanCallsInExpr(
                        s,
                        module,
                        localLayouts,
                        extMethods,
                        eligible,
                        out,
                        ifaceMembersOut,
                        hasExternalCalls);
            }
        }
    }

    private static void scanCallsInExpr(
            HirExpr expr,
            HirModule module,
            Map<String, RecordLayout> localLayouts,
            Map<String, LoweringTargets.UnboxParamLayout> extMethods,
            Map<Integer, RecordLayout> eligible,
            Set<Integer> out,
            Map<String, RecordLayout> ifaceMembersOut,
            boolean[] hasExternalCalls) {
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
            } else if (externalUnboxedReturnLayout(expr, extMethods) != null) {
                hasExternalCalls[0] = true;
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
                    scanCallsInExpr(
                            c,
                            module,
                            localLayouts,
                            extMethods,
                            eligible,
                            out,
                            ifaceMembersOut,
                            hasExternalCalls);
                    return c;
                });
    }

    /**
     * Pre-synthesizes {@code $r0} companions for non-private methods of compiled classes and
     * eligible interface default methods in modules with exports, so cross-module callers and
     * {@code WasmITableGen} can bind directly without falling back to boxed thunks.
     */
    private static void synthesizeExportedClassAndDefaultCompanions(
            HirModule module,
            Map<Integer, RecordLayout> eligible,
            Map<String, Integer> existingR0ByBaseJvm,
            Map<Integer, HirFunction> newFns,
            Map<Integer, HirClass> newClasses,
            Map<Integer, HirInterface> newIfaces,
            Map<Integer, Integer> fnToCompanionId,
            Set<Integer> companionIds,
            Set<Integer> keepCompanionIds,
            int[] nextVarId,
            int[] nextOwnerId,
            boolean[] synthesizedAny) {
        for (Map.Entry<Integer, HirClass> e : newClasses.entrySet()) {
            HirClass cls = e.getValue();
            if (!cls.hasCompiledClass() || cls.isEnum() || cls.typeId() == null) {
                continue;
            }
            Map<String, Integer> retMethods = null;
            for (Map.Entry<String, Integer> me : cls.methodFunctionIds().entrySet()) {
                String memberName = me.getKey();
                if (cls.overloadMethodFunctionIds().containsKey(memberName)) {
                    continue;
                }
                int mIdx = cls.shape().memberIndex(memberName);
                if (mIdx >= 0 && cls.shape().isPrivate(mIdx)) {
                    continue;
                }
                Integer existing = cls.unboxedReturnMethodFunctionIds().get(memberName);
                if (existing != null) {
                    keepCompanionIds.add(existing);
                    continue;
                }
                int mid = me.getValue();
                RecordLayout layout = eligible.get(mid);
                if (layout == null) {
                    continue;
                }
                int compId =
                        getOrCreateCompanion(
                                mid,
                                layout,
                                module,
                                existingR0ByBaseJvm,
                                newFns,
                                fnToCompanionId,
                                companionIds,
                                nextVarId,
                                nextOwnerId,
                                synthesizedAny);
                keepCompanionIds.add(compId);
                if (retMethods == null) {
                    retMethods = new LinkedHashMap<>(cls.unboxedReturnMethodFunctionIds());
                }
                retMethods.put(memberName, compId);
                synthesizedAny[0] = true;
            }
            if (retMethods != null) {
                e.setValue(cls.withUnboxedReturnMethodFunctionIds(retMethods));
            }
        }
        for (Map.Entry<Integer, HirInterface> e : newIfaces.entrySet()) {
            HirInterface hi = e.getValue();
            if (hi.typeId() == null || hi.defaultFunctionIds().isEmpty()) {
                continue;
            }
            LoweringTargets.TypeHierarchyInfo thi = module.typeHierarchy(hi.typeId());
            if (thi == null) {
                continue;
            }
            Map<String, Integer> defaults = null;
            for (Map.Entry<String, Integer> de : hi.defaultFunctionIds().entrySet()) {
                String memberName = de.getKey();
                LoweringTargets.MemberSpec ms = thi.interfaceMembers().get(memberName);
                if (ms == null
                        || !ms.callable()
                        || ms.unboxedCompanion() != null
                        || ms.returnLayout() == null
                        || ms.declaredSignature().hasOptionalMask()
                        || ms.declaredSignature().restIndex() >= 0) {
                    continue;
                }
                Integer existing = hi.unboxedReturnDefaultFunctionIds().get(memberName);
                if (existing != null) {
                    keepCompanionIds.add(existing);
                    continue;
                }
                int defFnId = de.getValue();
                RecordLayout layout = eligible.get(defFnId);
                if (layout == null) {
                    continue;
                }
                int compId =
                        getOrCreateCompanion(
                                defFnId,
                                layout,
                                module,
                                existingR0ByBaseJvm,
                                newFns,
                                fnToCompanionId,
                                companionIds,
                                nextVarId,
                                nextOwnerId,
                                synthesizedAny);
                keepCompanionIds.add(compId);
                if (defaults == null) {
                    defaults = new LinkedHashMap<>(hi.unboxedReturnDefaultFunctionIds());
                }
                defaults.put(memberName, compId);
                synthesizedAny[0] = true;
            }
            if (defaults != null) {
                e.setValue(hi.withUnboxedReturnMembers(hi.unboxedReturnMembers(), defaults));
            }
        }
    }

    private static void synthesizeInterfaceReturnCompanions(
            HirModule module,
            Map<String, RecordLayout> ifaceMemberReturnLayouts,
            Map<Integer, RecordLayout> eligible,
            Map<String, Integer> existingR0ByBaseJvm,
            Map<Integer, HirFunction> newFns,
            Map<Integer, HirClass> newClasses,
            Map<Integer, HirInterface> newIfaces,
            Map<Integer, Integer> fnToCompanionId,
            Set<Integer> companionIds,
            int[] nextVarId,
            int[] nextOwnerId,
            boolean[] synthesizedAny) {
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
                        int compId =
                                getOrCreateCompanion(
                                        defFnId,
                                        layout,
                                        module,
                                        existingR0ByBaseJvm,
                                        newFns,
                                        fnToCompanionId,
                                        companionIds,
                                        nextVarId,
                                        nextOwnerId,
                                        synthesizedAny);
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
                    int compId =
                            getOrCreateCompanion(
                                    mid,
                                    layout,
                                    module,
                                    existingR0ByBaseJvm,
                                    newFns,
                                    fnToCompanionId,
                                    companionIds,
                                    nextVarId,
                                    nextOwnerId,
                                    synthesizedAny);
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
}
