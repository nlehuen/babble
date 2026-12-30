package org.babblelang.backend.wasm;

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
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.hir.HirLinearEscapePass;
import org.babblelang.runtime.wasm.WasmLinearArrayEmitter;
import org.babblelang.runtime.wasm.WasmLinearOwnerEmitter;

/**
 * {@code BIP089-D12} / {@code BIP089-I8}: Whole-program {@code -O2} non-escaping local owner-object
 * linear-field lowering for WebAssembly 3.0.
 *
 * <p>Identifies classes {@code C} whose private {@code mut array of T} fields (and recursively
 * owned private sub-object fields) never escape {@code C}, appends {@code (ptr: mut i32, len: mut
 * i32)} fields to {@code C}'s WasmGC struct only when {@code C} has at least one non-escaping local
 * allocation {@code def obj = C(...)}, and emits deterministic {@code $C$new__lin}, {@code
 * $C$drop__lin}, and {@code $C_m__own} clones — keeping escaping instances of {@code C} 100%
 * unchanged WasmGC with zero leaks and zero dual-representation branches.
 */
public final class WasmLinearOwnerSpecializer {
    /** Metadata for one linear-backed private array field on an active owner class. */
    public static final class LinearFieldSpec {
        private final int memberIndex;
        private final PrimitiveKind elemKind;
        private final int elemShift;
        private int ptrFieldIdx = -1;
        private int lenFieldIdx = -1;

        LinearFieldSpec(int memberIndex, PrimitiveKind elemKind) {
            this.memberIndex = memberIndex;
            this.elemKind = elemKind;
            this.elemShift = WasmLinearArrayEmitter.elemShiftPublic(elemKind);
        }

        public int memberIndex() {
            return memberIndex;
        }

        public PrimitiveKind elemKind() {
            return elemKind;
        }

        public int elemShift() {
            return elemShift;
        }

        public int ptrFieldIdx() {
            return ptrFieldIdx;
        }

        public int lenFieldIdx() {
            return lenFieldIdx;
        }
    }

    /**
     * Metadata for one private immutable owned sub-object field initialized via {@code DirectNew}.
     */
    public record OwnedSubSpec(int memberIndex, OwnerClassSpec subSpec, int ctorIndex) {}

    /** Metadata for one eligible (and potentially active) linear-owner class. */
    public static final class OwnerClassSpec {
        private final WasmObjectSystem.ClassInfo ci;
        private final Map<Integer, LinearFieldSpec> linearFields = new LinkedHashMap<>();
        private final Map<Integer, OwnedSubSpec> ownedSubs = new LinkedHashMap<>();
        private final Set<WasmProgramLinker.FuncInfo> linearSafeMethods = new LinkedHashSet<>();
        private boolean active;
        private WasmModule.FuncDef dropFuncDef;
        private final Map<Integer, WasmModule.FuncDef> linearCtors = new LinkedHashMap<>();

        OwnerClassSpec(WasmObjectSystem.ClassInfo ci) {
            this.ci = ci;
        }

        public WasmObjectSystem.ClassInfo ci() {
            return ci;
        }

        public Map<Integer, LinearFieldSpec> linearFields() {
            return linearFields;
        }

        public LinearFieldSpec linearField(int memberIndex) {
            return linearFields.get(memberIndex);
        }

        public Map<Integer, OwnedSubSpec> ownedSubs() {
            return ownedSubs;
        }

        public OwnedSubSpec ownedSub(int memberIndex) {
            return ownedSubs.get(memberIndex);
        }

        public Set<WasmProgramLinker.FuncInfo> linearSafeMethods() {
            return linearSafeMethods;
        }

        public boolean isLinearSafeMethod(WasmProgramLinker.FuncInfo mfi) {
            return mfi != null && linearSafeMethods.contains(mfi);
        }

        public boolean isActive() {
            return active;
        }

        public WasmModule.FuncDef dropFuncDef() {
            return dropFuncDef;
        }

        public int dropFuncIdx() {
            return dropFuncDef != null ? dropFuncDef.funcIndex() : -1;
        }
    }

    /** Pending cloned linear constructor waiting for Phase 2 body emission. */
    public record CtorCloneJob(
            OwnerClassSpec spec, int ctorIndex, WasmModule.FuncDef targetFnDef) {}

    /** Info for one non-escaping local owner variable inside a function. */
    public record LocalOwnerDef(int varId, OwnerClassSpec spec, int ctorIndex) {}

    private final WasmProgramLinker linker;
    private final WasmLinearSpecializer linSpec;
    private final Map<WasmObjectSystem.ClassInfo, OwnerClassSpec> specsByClass =
            new LinkedHashMap<>();
    // Iterated in insertion order: FuncInfo hashes by identity, which would order the emitted
    // $drop__lin functions differently from one build to the next.
    private final Map<WasmProgramLinker.FuncInfo, Map<Integer, OwnerClassSpec>>
            eligibleOwnerParams = new LinkedHashMap<>();
    private final Map<WasmProgramLinker.FuncInfo, Map<Integer, LocalOwnerDef>> localOwnersByFn =
            new LinkedHashMap<>();
    private final List<OwnerClassSpec> activeSpecs = new ArrayList<>();
    private final Deque<CtorCloneJob> pendingCtors = new ArrayDeque<>();
    private final WasmLinearOwnerSafety safety;

    private WasmLinearOwnerSpecializer(WasmProgramLinker linker, WasmLinearSpecializer linSpec) {
        this.linker = linker;
        this.linSpec = linSpec;
        this.safety = new WasmLinearOwnerSafety(linSpec, eligibleOwnerParams);
    }

    /** Runs whole-program {@code -O2} non-escaping owner analysis and activates used classes. */
    public static WasmLinearOwnerSpecializer analyze(
            WasmProgramLinker linker, WasmLinearSpecializer linSpec) {
        WasmLinearOwnerSpecializer own = new WasmLinearOwnerSpecializer(linker, linSpec);
        own.discoverCandidateClasses();
        if (own.specsByClass.isEmpty()) {
            return own;
        }
        own.computeFixedPoint();
        if (own.specsByClass.isEmpty()) {
            return own;
        }
        own.discoverLocalOwners();
        own.activateReachableClasses();
        return own;
    }

    /** Returns the active {@link OwnerClassSpec} for {@code ci}, or {@code null}. */
    public OwnerClassSpec activeSpec(WasmObjectSystem.ClassInfo ci) {
        if (ci == null) return null;
        OwnerClassSpec s = specsByClass.get(ci);
        return (s != null && s.active) ? s : null;
    }

    /** Returns all local non-escaping owner allocations inside {@code fi}. */
    public Map<Integer, LocalOwnerDef> localOwners(WasmProgramLinker.FuncInfo fi) {
        if (fi == null) return Map.of();
        return localOwnersByFn.getOrDefault(fi, Map.of());
    }

    /** Returns the map of paramIndex -> active {@link OwnerClassSpec} eligible on {@code fi}. */
    public Map<Integer, OwnerClassSpec> eligibleOwnerParams(WasmProgramLinker.FuncInfo fi) {
        if (fi == null) return Map.of();
        return eligibleOwnerParams.getOrDefault(fi, Map.of());
    }

    /**
     * Returns or declares {@code $C$new__lin} for active owner {@code spec} and {@code ctorIdx}.
     */
    public WasmModule.FuncDef requestLinearCtor(OwnerClassSpec spec, int ctorIdx) {
        if (spec == null || !spec.active) return null;
        WasmModule.FuncDef existing = spec.linearCtors.get(ctorIdx);
        if (existing != null) return existing;
        WasmObjectSystem.ClassInfo ci = spec.ci;
        WasmConstructorEmitter.CtorInfo ctor = ci.ctors.get(ctorIdx);
        WasmModule.FuncDef baseDef = ctor.directDef;
        String name = baseDef.name() + "__lin";
        WasmModule.FuncDef cloneDef =
                linker.module().addFunction(name, baseDef.typeIndex(), baseDef.paramNames());
        linker.registerUserFunc(
                cloneDef.funcIndex(),
                ci.modInfo.input.displayName(),
                ci.hir.displayName() + ".init");
        spec.linearCtors.put(ctorIdx, cloneDef);
        pendingCtors.add(new CtorCloneJob(spec, ctorIdx, cloneDef));
        return cloneDef;
    }

    /** Emits all {@code $C$drop__lin} bodies and drains pending linear constructors. */
    public void emitDropsAndPendingCtors(WasmConstructorEmitter ctorEmitter) {
        for (OwnerClassSpec spec : activeSpecs) {
            if (spec.dropFuncDef != null && spec.dropFuncDef.code().isEmpty()) {
                WasmLinearOwnerEmitter.emitDropFunction(linker, spec);
            }
        }
        while (!pendingCtors.isEmpty()) {
            CtorCloneJob job = pendingCtors.poll();
            ctorEmitter.emitLinearRootConstructor(
                    job.spec().ci(),
                    job.spec().ci().ctors.get(job.ctorIndex()),
                    job.spec(),
                    job.targetFnDef());
        }
    }

    public boolean hasPendingCtors() {
        return !pendingCtors.isEmpty();
    }

    // ---------------------------------------------------------------- Step 1: Candidate classes

    private void discoverCandidateClasses() {
        boolean anyLinearFields = false;
        for (WasmObjectSystem.ClassInfo ci : linker.objects().allClasses()) {
            if (!isCandidateClass(ci)) continue;
            OwnerClassSpec spec = new OwnerClassSpec(ci);
            List<HirExpr.Def> bodyMemberDefs = new ArrayList<>();
            collectClassBodyMemberDefs(ci.hir.body(), bodyMemberDefs);
            Map<Integer, PrimitiveKind> initKinds = new LinkedHashMap<>();
            Set<Integer> badFields = new HashSet<>();
            for (HirExpr.Def d : bodyMemberDefs) {
                int m = d.target().index();
                if (m >= 0
                        && m < ci.shape.memberCount()
                        && ci.memberToStructField[m] >= 0
                        && ci.shape.isPrivate(m)
                        && !ci.shape.isHeaderParameterMember(m)
                        && ci.memberKinds[m] == PrimitiveKind.NONE) {
                    if (d.value() instanceof HirExpr.Intrinsic in
                            && in.op() instanceof HirIntrinsic.ArrayCreate ac
                            && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                            && in.args().size() == 1
                            && HirLinearEscapePass.isSupportedPrimitive(ac.elemKind())) {
                        if (initKinds.containsKey(m)) {
                            badFields.add(m);
                        } else {
                            initKinds.put(m, ac.elemKind());
                        }
                    }
                }
            }
            initKinds.keySet().removeAll(badFields);
            for (Map.Entry<Integer, PrimitiveKind> e : initKinds.entrySet()) {
                spec.linearFields.put(e.getKey(), new LinearFieldSpec(e.getKey(), e.getValue()));
                anyLinearFields = true;
            }
            specsByClass.put(ci, spec);
        }
        if (!anyLinearFields) {
            specsByClass.clear();
            return;
        }

        // Second pass: discover candidate private immutable sub-object fields initialized via
        // DirectNew(subCi, ...).
        for (OwnerClassSpec spec : specsByClass.values()) {
            WasmObjectSystem.ClassInfo ci = spec.ci;
            List<HirExpr.Def> bodyMemberDefs = new ArrayList<>();
            collectClassBodyMemberDefs(ci.hir.body(), bodyMemberDefs);
            for (HirExpr.Def d : bodyMemberDefs) {
                int m = d.target().index();
                if (m >= 0
                        && m < ci.shape.memberCount()
                        && ci.memberToStructField[m] >= 0
                        && ci.shape.isPrivate(m)
                        && !ci.shape.isMutable(m)
                        && !ci.shape.isHeaderParameterMember(m)
                        && ci.memberKinds[m] == PrimitiveKind.NONE
                        && d.value() instanceof HirExpr.DirectNew dn) {
                    WasmObjectSystem.ClassInfo subCi =
                            linker.objects()
                                    .resolveClass(
                                            ci.modInfo.index,
                                            dn.classId(),
                                            dn.classTypeId(),
                                            dn.classJvmName());
                    OwnerClassSpec subSpec = subCi != null ? specsByClass.get(subCi) : null;
                    if (subSpec != null
                            && subSpec != spec
                            && isNonDelegatingCtor(subCi, dn.ctorIndex())) {
                        spec.ownedSubs.put(m, new OwnedSubSpec(m, subSpec, dn.ctorIndex()));
                    }
                }
            }
        }

        // Remove classes with neither linear fields nor reachable owned subs before fixed-point.
        boolean pruned = true;
        while (pruned) {
            pruned = false;
            for (OwnerClassSpec spec : specsByClass.values()) {
                if (spec.ownedSubs
                        .entrySet()
                        .removeIf(e ->
                                e.getValue().subSpec().linearFields.isEmpty()
                                        && e.getValue().subSpec().ownedSubs.isEmpty())) {
                    pruned = true;
                }
            }
        }
        specsByClass.values().removeIf(s -> s.linearFields.isEmpty() && s.ownedSubs.isEmpty());
    }

    private static void collectClassBodyMemberDefs(List<HirExpr> stmts, List<HirExpr.Def> out) {
        for (HirExpr stmt : stmts) {
            if (stmt instanceof HirExpr.Def d
                    && d.target() != null
                    && d.target().kind() == LoweringTargets.DefKind.MEMBER) {
                out.add(d);
            } else if (stmt instanceof HirExpr.Block b) {
                collectClassBodyMemberDefs(b.statements(), out);
            }
        }
    }

    private static boolean isCandidateClass(WasmObjectSystem.ClassInfo ci) {
        HirClass hc = ci.hir;
        if (hc.isEnum()
                || ci.shape.isValue()
                || ci.perEvalVTable()
                || ci.hasCaptures
                || ci.hasCapturingIfaces
                || ci.ctors.isEmpty()) {
            return false;
        }
        String key = ci.modInfo.input.key();
        if (key != null
                && (key.endsWith("internal/linear_mem.wasm.ba")
                        || key.endsWith("internal/sys_linear.wasm.ba"))) {
            return false;
        }
        return ci.hiddenCells.isEmpty();
    }

    private static boolean isNonDelegatingCtor(WasmObjectSystem.ClassInfo ci, int ctorIdx) {
        if (ctorIdx < 0 || ctorIdx >= ci.ctors.size()) return false;
        HirConstructor hc = ci.ctors.get(ctorIdx).hir;
        return hc == null || !hc.isDelegating();
    }

    // ---------------------------------------------------------------- Step 2: Fixed-point analysis

    private void computeFixedPoint() {
        for (OwnerClassSpec spec : specsByClass.values()) {
            for (WasmProgramLinker.FuncInfo mfi : allMethodsOf(spec.ci)) {
                spec.linearSafeMethods.add(mfi);
            }
        }
        Map<String, OwnerClassSpec> specByTypeId = new HashMap<>();
        for (OwnerClassSpec spec : specsByClass.values()) {
            if (spec.ci.hir.typeId() != null) {
                specByTypeId.put(spec.ci.hir.typeId(), spec);
            }
        }
        for (WasmProgramLinker.ModuleLinkInfo modInfo : linker.linkedModules()) {
            for (WasmProgramLinker.FuncInfo fi : modInfo.functions.values()) {
                if (!linSpec.isSpecializableFunctionPublic(modInfo, fi)) continue;
                HirFunction hf = fi.hir;
                int n = Math.min(30, hf.params().size());
                Map<Integer, OwnerClassSpec> pMap = new LinkedHashMap<>();
                for (int i = 0; i < n; i++) {
                    HirParam hp = hf.params().get(i);
                    if (hp.var() == null
                            || hp.var().cell()
                            || hp.var().isCaptured()
                            || hp.defaultValue() != null
                            || hp.kind().isPrimitive()) {
                        continue;
                    }
                    OwnerClassSpec targetSpec =
                            resolveOwnerParamSpec(hp.nominalDescriptor(), specByTypeId);
                    if (targetSpec != null) {
                        pMap.put(i, targetSpec);
                    }
                }
                if (!pMap.isEmpty()) {
                    eligibleOwnerParams.put(fi, pMap);
                }
            }
        }

        boolean changed = true;
        while (changed) {
            changed = false;

            // A. Validate constructors & prune empty ownedSubs.
            for (OwnerClassSpec spec : specsByClass.values()) {
                if (spec.linearFields.isEmpty() && spec.ownedSubs.isEmpty()) continue;
                Set<Integer> badSubs = new HashSet<>();
                for (Map.Entry<Integer, OwnedSubSpec> e : spec.ownedSubs.entrySet()) {
                    OwnerClassSpec sub = e.getValue().subSpec();
                    if (sub.linearFields.isEmpty() && sub.ownedSubs.isEmpty()) {
                        badSubs.add(e.getKey());
                    }
                }
                if (spec.ownedSubs.keySet().removeAll(badSubs)) {
                    changed = true;
                }
                Set<Integer> badFields = new HashSet<>();
                Set<Integer> badCtorSubs = new HashSet<>();
                boolean[] ctorSelfRej = {false};
                safety.checkOwnerBody(
                        spec.ci.modInfo,
                        spec,
                        spec.ci.hir.body(),
                        true,
                        badFields,
                        badCtorSubs,
                        ctorSelfRej);
                for (WasmConstructorEmitter.CtorInfo ctor : spec.ci.ctors) {
                    if (ctor.hir != null && !ctor.hir.isDelegating()) {
                        safety.checkOwnerBody(
                                spec.ci.modInfo,
                                spec,
                                ctor.hir.body(),
                                false,
                                badFields,
                                badCtorSubs,
                                ctorSelfRej);
                    }
                }
                if (ctorSelfRej[0]) {
                    badFields.addAll(spec.linearFields.keySet());
                    badCtorSubs.addAll(spec.ownedSubs.keySet());
                }
                if (spec.linearFields.keySet().removeAll(badFields)
                        | spec.ownedSubs.keySet().removeAll(badCtorSubs)) {
                    changed = true;
                }
            }

            // B. Validate each class's linearSafeMethods.
            for (OwnerClassSpec spec : specsByClass.values()) {
                List<WasmProgramLinker.FuncInfo> toRemove = new ArrayList<>();
                Set<Integer> pruneFields = new HashSet<>();
                Set<Integer> pruneSubs = new HashSet<>();
                int totalItems = spec.linearFields.size() + spec.ownedSubs.size();
                for (WasmProgramLinker.FuncInfo mfi : spec.linearSafeMethods) {
                    if (!linSpec.isSpecializableFunctionPublic(spec.ci.modInfo, mfi)) {
                        toRemove.add(mfi);
                        continue;
                    }
                    Set<Integer> badF = new HashSet<>();
                    Set<Integer> badS = new HashSet<>();
                    boolean[] selfCallRejected = {false};
                    safety.checkOwnerBody(
                            spec.ci.modInfo,
                            spec,
                            mfi.hir.body(),
                            false,
                            badF,
                            badS,
                            selfCallRejected);
                    if (selfCallRejected[0]) {
                        toRemove.add(mfi);
                    } else if (!badF.isEmpty() || !badS.isEmpty()) {
                        int badCount = badF.size() + badS.size();
                        if (badCount < totalItems
                                && (isPrivateMethod(spec.ci, mfi) || !returnsArrayOrSlice(mfi))) {
                            pruneFields.addAll(badF);
                            pruneSubs.addAll(badS);
                        } else {
                            toRemove.add(mfi);
                        }
                    }
                }
                if (spec.linearFields.keySet().removeAll(pruneFields)
                        | spec.ownedSubs.keySet().removeAll(pruneSubs)) {
                    changed = true;
                }
                if (spec.linearSafeMethods.removeAll(toRemove)) {
                    changed = true;
                }
            }

            // C. Validate eligibleOwnerParams on all functions.
            for (Map.Entry<WasmProgramLinker.FuncInfo, Map<Integer, OwnerClassSpec>> e :
                    eligibleOwnerParams.entrySet()) {
                WasmProgramLinker.FuncInfo fi = e.getKey();
                Map<Integer, OwnerClassSpec> pMap = e.getValue();
                if (pMap.isEmpty()) continue;
                WasmProgramLinker.ModuleLinkInfo modInfo = linker.moduleInfo(fi.moduleIndex);
                List<Integer> dropParams = new ArrayList<>();
                for (Map.Entry<Integer, OwnerClassSpec> pe : pMap.entrySet()) {
                    int pIdx = pe.getKey();
                    OwnerClassSpec subSpec = pe.getValue();
                    if (subSpec.linearFields.isEmpty() && subSpec.ownedSubs.isEmpty()) {
                        dropParams.add(pIdx);
                        continue;
                    }
                    int vid = fi.hir.params().get(pIdx).var().id();
                    if (!safety.isOwnerVarSafeInBody(modInfo, fi.hir.body(), vid, subSpec, false)) {
                        dropParams.add(pIdx);
                    }
                }
                if (!dropParams.isEmpty()) {
                    for (int pIdx : dropParams) pMap.remove(pIdx);
                    changed = true;
                }
            }
        }

        specsByClass.values().removeIf(s -> s.linearFields.isEmpty() && s.ownedSubs.isEmpty());
    }

    // ---------------------------------------------------------------- Step 3: Local owner
    // discovery

    private void discoverLocalOwners() {
        for (WasmProgramLinker.ModuleLinkInfo modInfo : linker.linkedModules()) {
            for (WasmProgramLinker.FuncInfo fi : modInfo.functions.values()) {
                HirFunction hf = fi.hir;
                if (hf.namespaceScope() || hf.body().isEmpty()) continue;
                Set<Integer> paramIds = new HashSet<>();
                for (HirParam hp : hf.params()) {
                    if (hp.var() != null) paramIds.add(hp.var().id());
                }
                Map<Integer, Integer> defCounts = new HashMap<>();
                Map<Integer, LocalOwnerDef> candidates = new LinkedHashMap<>();
                Set<Integer> disqualified = new HashSet<>();
                collectLocalOwnerDefs(
                        modInfo, hf.body(), true, 0, paramIds, defCounts, candidates, disqualified);
                candidates.keySet().removeAll(disqualified);
                if (candidates.isEmpty()) continue;

                Map<Integer, LocalOwnerDef> verified = new LinkedHashMap<>();
                for (LocalOwnerDef cand : candidates.values()) {
                    if (safety.isOwnerVarSafeInBody(
                            modInfo, hf.body(), cand.varId(), cand.spec(), true)) {
                        verified.put(cand.varId(), cand);
                    }
                }
                if (!verified.isEmpty()) {
                    localOwnersByFn.put(fi, verified);
                }
            }
        }
    }

    // ---------------------------------------------------------------- Step 4: Activate & append
    // fields

    private void activateReachableClasses() {
        Deque<OwnerClassSpec> work = new ArrayDeque<>();
        for (Map<Integer, LocalOwnerDef> map : localOwnersByFn.values()) {
            for (LocalOwnerDef lod : map.values()) {
                if (!lod.spec().active) {
                    lod.spec().active = true;
                    work.add(lod.spec());
                }
            }
        }
        while (!work.isEmpty()) {
            OwnerClassSpec spec = work.poll();
            activeSpecs.add(spec);
            for (OwnedSubSpec sub : spec.ownedSubs.values()) {
                if (!sub.subSpec().active) {
                    sub.subSpec().active = true;
                    work.add(sub.subSpec());
                }
            }
        }

        if (activeSpecs.isEmpty()) {
            return;
        }
        linker.linearMem().ensureLocalMemory();
        WasmModule mod = linker.module();
        WasmTypeSystem ts = linker.types();
        for (OwnerClassSpec spec : activeSpecs) {
            WasmObjectSystem.ClassInfo ci = spec.ci;
            if (!spec.linearFields.isEmpty()) {
                List<WasmTypeDef.Field> extra = new ArrayList<>(spec.linearFields.size() * 2);
                for (LinearFieldSpec lf : spec.linearFields.values()) {
                    String mname = ci.shape.member(lf.memberIndex());
                    extra.add(WasmTypeSystem.field("$lf_ptr_" + mname, WasmValType.I32, true));
                    extra.add(WasmTypeSystem.field("$lf_len_" + mname, WasmValType.I32, true));
                }
                int baseIdx = mod.appendStructFields(ci.structTypeIdx, extra);
                int off = 0;
                for (LinearFieldSpec lf : spec.linearFields.values()) {
                    lf.ptrFieldIdx = baseIdx + off++;
                    lf.lenFieldIdx = baseIdx + off++;
                }
                ci.linearExtraI32Fields = extra.size();
            }
            int dropSig =
                    ts.internFuncType(List.of(WasmValType.refNull(ci.structTypeIdx)), List.of());
            String cname = "C" + ci.classId + "_" + WasmProgramLinker.sanitizeName(ci.shape.name());
            spec.dropFuncDef = mod.addFunction(cname + "$drop__lin", dropSig, List.of("this"));
        }
    }

    // ---------------------------------------------------------------- Local def collection &
    // helpers

    private void collectLocalOwnerDefs(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            List<HirExpr> stmts,
            boolean resultUsed,
            int loopDepth,
            Set<Integer> paramIds,
            Map<Integer, Integer> defCounts,
            Map<Integer, LocalOwnerDef> candidates,
            Set<Integer> disqualified) {
        for (int i = 0; i < stmts.size(); i++) {
            boolean stmtResultUsed = resultUsed && (i == stmts.size() - 1);
            collectLocalOwnerExpr(
                    modInfo,
                    stmts.get(i),
                    stmtResultUsed,
                    loopDepth,
                    paramIds,
                    defCounts,
                    candidates,
                    disqualified);
        }
    }

    private void collectLocalOwnerExpr(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            HirExpr expr,
            boolean resultUsed,
            int loopDepth,
            Set<Integer> paramIds,
            Map<Integer, Integer> defCounts,
            Map<Integer, LocalOwnerDef> candidates,
            Set<Integer> disqualified) {
        if (expr == null || expr instanceof HirExpr.Literally) return;
        switch (expr) {
            case HirExpr.Def d -> {
                HirVar v = d.var();
                if (v != null) {
                    int cnt = defCounts.merge(v.id(), 1, Integer::sum);
                    if (cnt > 1 || paramIds.contains(v.id()) || v.cell() || v.isCaptured()) {
                        disqualified.add(v.id());
                    } else if (!resultUsed
                            && loopDepth == 0
                            && (d.target() == null
                                    || d.target().kind() == LoweringTargets.DefKind.LEXICAL)
                            && d.value() instanceof HirExpr.DirectNew dn) {
                        WasmObjectSystem.ClassInfo ci =
                                linker.objects()
                                        .resolveClass(
                                                modInfo.index,
                                                dn.classId(),
                                                dn.classTypeId(),
                                                dn.classJvmName());
                        OwnerClassSpec spec = ci != null ? specsByClass.get(ci) : null;
                        if (spec != null && isNonDelegatingCtor(ci, dn.ctorIndex())) {
                            candidates.put(v.id(), new LocalOwnerDef(v.id(), spec, dn.ctorIndex()));
                        } else {
                            disqualified.add(v.id());
                        }
                    } else {
                        disqualified.add(v.id());
                    }
                }
                if (d.value() != null) {
                    collectLocalOwnerExpr(
                            modInfo,
                            d.value(),
                            true,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            disqualified);
                }
            }
            case HirExpr.VarAssign va -> {
                if (va.var() != null) disqualified.add(va.var().id());
                collectLocalOwnerExpr(
                        modInfo,
                        va.value(),
                        true,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
            }
            case HirExpr.Block b ->
                    collectLocalOwnerDefs(
                            modInfo,
                            b.statements(),
                            resultUsed,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            disqualified);
            case HirExpr.If iff -> {
                collectLocalOwnerExpr(
                        modInfo,
                        iff.cond(),
                        true,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
                collectLocalOwnerExpr(
                        modInfo,
                        iff.thenBranch(),
                        resultUsed,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
                if (iff.elseBranch() != null) {
                    collectLocalOwnerExpr(
                            modInfo,
                            iff.elseBranch(),
                            resultUsed,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            disqualified);
                }
            }
            case HirExpr.While w -> {
                collectLocalOwnerExpr(
                        modInfo,
                        w.cond(),
                        true,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
                collectLocalOwnerExpr(
                        modInfo,
                        w.body(),
                        false,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
            }
            case HirExpr.For f -> {
                collectLocalOwnerExpr(
                        modInfo,
                        f.iterable(),
                        true,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
                collectLocalOwnerDefs(
                        modInfo,
                        f.body(),
                        false,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
            }
            default ->
                    expr.forEachChild(child -> {
                        collectLocalOwnerExpr(
                                modInfo,
                                child,
                                true,
                                loopDepth,
                                paramIds,
                                defCounts,
                                candidates,
                                disqualified);
                    });
        }
    }

    private List<WasmProgramLinker.FuncInfo> allMethodsOf(WasmObjectSystem.ClassInfo ci) {
        List<WasmProgramLinker.FuncInfo> res = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (int id : ci.hir.methodFunctionIds().values()) {
            if (seen.add(id)) {
                WasmProgramLinker.FuncInfo fi = ci.modInfo.functions.get(id);
                if (fi != null) res.add(fi);
            }
        }
        for (List<Integer> ids : ci.hir.overloadMethodFunctionIds().values()) {
            for (int id : ids) {
                if (id >= 0 && seen.add(id)) {
                    WasmProgramLinker.FuncInfo fi = ci.modInfo.functions.get(id);
                    if (fi != null) res.add(fi);
                }
            }
        }
        return res;
    }

    private static OwnerClassSpec resolveOwnerParamSpec(
            String desc, Map<String, OwnerClassSpec> specByTypeId) {
        if (desc == null
                || !desc.startsWith(org.babblelang.analysis.model.NominalRefTypes.CLASS_PREFIX)
                || !desc.endsWith(";")) {
            return null;
        }
        String typeId =
                desc.substring(
                        org.babblelang.analysis.model.NominalRefTypes.CLASS_PREFIX.length(),
                        desc.length() - 1);
        return specByTypeId.get(typeId);
    }

    private static boolean isPrivateMethod(
            WasmObjectSystem.ClassInfo ci, WasmProgramLinker.FuncInfo mfi) {
        int id = mfi.hir.id();
        for (Map.Entry<String, Integer> e : ci.hir.methodFunctionIds().entrySet()) {
            if (e.getValue() == id) {
                int mIdx = ci.shape.memberIndex(e.getKey());
                return mIdx >= 0 && ci.shape.isPrivate(mIdx);
            }
        }
        return false;
    }

    private static boolean returnsArrayOrSlice(WasmProgramLinker.FuncInfo mfi) {
        String desc = mfi.hir.returnNominalDescriptor();
        if (desc == null) return false;
        return desc.startsWith("[") || desc.contains("Slice");
    }

    public static boolean matchesClassField(
            int classId, int memberIndex, String memberName, WasmObjectSystem.ClassInfo ci) {
        if (memberIndex < 0 || memberIndex >= ci.shape.memberCount()) return false;
        if (classId == ci.hir.id()) return true;
        return classId < 0
                && (memberName == null || memberName.equals(ci.shape.member(memberIndex)));
    }

    public static boolean isOwnerThisField(HirExpr.FieldGet g, WasmObjectSystem.ClassInfo ci) {
        return g.target() instanceof HirFieldTarget.ThisField tf
                && g.receiver() instanceof HirExpr.ThisRef t
                && (t.enclosingClassId() == ci.hir.id() || t.enclosingClassId() < 0)
                && matchesClassField(tf.classId(), tf.memberIndex(), tf.memberName(), ci);
    }

    public static boolean isOwnerThisFieldAssign(
            HirExpr.FieldSet a, WasmObjectSystem.ClassInfo ci) {
        return a.target() instanceof HirFieldTarget.ThisField tf
                && a.receiver() instanceof HirExpr.ThisRef t
                && (t.enclosingClassId() == ci.hir.id() || t.enclosingClassId() < 0)
                && matchesClassField(tf.classId(), tf.memberIndex(), tf.memberName(), ci);
    }
}
