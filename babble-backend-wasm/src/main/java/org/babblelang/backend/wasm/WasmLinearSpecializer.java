package org.babblelang.backend.wasm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.hir.HirLinearEscapePass;
import org.babblelang.runtime.wasm.WasmLinearCompareAndSliceEmitter;

/**
 * {@code BIP089-D11} / {@code BIP089-I7}: Closed-world {@code -O2} interprocedural linear-array and
 * slice specialization for WebAssembly 3.0.
 *
 * <p>Computes a whole-program greatest fixed-point summary of which direct function and method
 * parameters of primitive {@code array of T} never escape (and only flow into closed linear array
 * ops, scalarized slices, or transitively eligible callees), expands local {@code def a = array of
 * T (n)} shadow-stack promotion accordingly, and emits on-demand cloned Wasm functions ({@code
 * $fn__lin_<mask>}) replacing each specialized array parameter with unboxed {@code (ptr: i32, len:
 * i32)} parameters — zero runtime tag checks, zero GC wrapper overhead, and zero leaks.
 */
public final class WasmLinearSpecializer {
    /** Identifies one unique cloned specialization of a base {@link WasmProgramLinker.FuncInfo}. */
    public record CloneKey(
            int modIdx, int fnId, int linMask, boolean ownerThis, int ownerParamMask) {
        public CloneKey(int modIdx, int fnId, int linMask) {
            this(modIdx, fnId, linMask, false, 0);
        }
    }

    /** Declared Wasm function clone ready for body emission by {@link WasmFuncEmitter}. */
    public record CloneInfo(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            WasmProgramLinker.FuncInfo base,
            int linMask,
            boolean ownerThis,
            int ownerParamMask,
            WasmLinearOwnerSpecializer.OwnerClassSpec ownerThisSpec,
            Map<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec> ownerParamSpecs,
            WasmModule.FuncDef funcDef,
            int[] paramLocalIndices,
            int optMaskLocal,
            int totalParams,
            Map<Integer, PrimitiveKind> paramElemKinds) {
        public int funcIdx() {
            return funcDef.funcIndex();
        }
    }

    private final WasmProgramLinker linker;
    private WasmLinearOwnerSpecializer ownerSpecializer;
    private final Map<WasmProgramLinker.FuncInfo, Integer> eligibleParamMask = new HashMap<>();
    private final Map<WasmProgramLinker.FuncInfo, PrimitiveKind[]> paramElemKindsMap =
            new HashMap<>();
    private final Map<WasmProgramLinker.FuncInfo, Map<Integer, PrimitiveKind>> extraLocalDefs =
            new HashMap<>();
    private final Map<WasmProgramLinker.FuncInfo, Map<Integer, PrimitiveKind>> linearSliceDefs =
            new HashMap<>();
    private final Map<CloneKey, CloneInfo> clones = new LinkedHashMap<>();
    private final Deque<CloneInfo> pendingClones = new ArrayDeque<>();

    private WasmLinearSpecializer(WasmProgramLinker linker) {
        this.linker = linker;
    }

    /** Runs whole-program interprocedural analysis over all linked modules at {@code -O2}. */
    public static WasmLinearSpecializer analyze(WasmProgramLinker linker) {
        WasmLinearSpecializer spec = new WasmLinearSpecializer(linker);
        spec.computeFixedPoint();
        spec.computeExtraLocalDefs();
        return spec;
    }

    /** Returns the bitmask of parameters of {@code fi} that may be passed linearly. */
    public int eligibleParamMask(WasmProgramLinker.FuncInfo fi) {
        if (fi == null) return 0;
        return eligibleParamMask.getOrDefault(fi, 0);
    }

    /** Returns extra local {@code def a = array of T (n)} promoted by interprocedural analysis. */
    public Map<Integer, PrimitiveKind> extraLocalDefs(WasmProgramLinker.FuncInfo fi) {
        if (fi == null) return Map.of();
        return extraLocalDefs.getOrDefault(fi, Map.of());
    }

    /** Returns local {@code def s = linArr.slice*(...)} scalarized into non-owned linear slots. */
    public Map<Integer, PrimitiveKind> linearSliceDefs(WasmProgramLinker.FuncInfo fi) {
        if (fi == null) return Map.of();
        return linearSliceDefs.getOrDefault(fi, Map.of());
    }

    public void setOwnerSpecializer(WasmLinearOwnerSpecializer ownerSpecializer) {
        this.ownerSpecializer = ownerSpecializer;
    }

    public boolean hasPendingClones() {
        return !pendingClones.isEmpty();
    }

    /**
     * Returns (or declares and enqueues) the cloned Wasm specialization for {@code base} with
     * parameter linear mask {@code linMask}, linear-owner {@code this}, and/or linear-owner
     * parameters {@code ownerParamMask}.
     */
    public CloneInfo requestClone(WasmProgramLinker.FuncInfo base, int linMask) {
        return requestClone(base, linMask, false, 0);
    }

    public CloneInfo requestClone(
            WasmProgramLinker.FuncInfo base, int linMask, boolean ownerThis, int ownerParamMask) {
        if (base == null || (linMask == 0 && !ownerThis && ownerParamMask == 0)) {
            return null;
        }
        int allowed = eligibleParamMask(base);
        if ((linMask & ~allowed) != 0) {
            return null;
        }
        WasmLinearOwnerSpecializer.OwnerClassSpec thisSpec = null;
        if (ownerThis) {
            if (ownerSpecializer == null || base.ownerClass == null) return null;
            thisSpec = ownerSpecializer.activeSpec(base.ownerClass);
            if (thisSpec == null || !thisSpec.isLinearSafeMethod(base)) return null;
        }
        Map<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec> ownParams = Map.of();
        if (ownerParamMask != 0) {
            if (ownerSpecializer == null) return null;
            Map<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec> eligOwn =
                    ownerSpecializer.eligibleOwnerParams(base);
            Map<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec> chosen = new LinkedHashMap<>();
            for (int i = 0; i < 30; i++) {
                if ((ownerParamMask & (1 << i)) != 0) {
                    var s = eligOwn.get(i);
                    if (s == null || !s.isActive()) return null;
                    chosen.put(i, s);
                }
            }
            ownParams = chosen;
        }
        CloneKey key =
                new CloneKey(base.moduleIndex, base.hir.id(), linMask, ownerThis, ownerParamMask);
        CloneInfo existing = clones.get(key);
        if (existing != null) {
            return existing;
        }
        WasmProgramLinker.ModuleLinkInfo modInfo = linker.moduleInfo(base.moduleIndex);
        WasmTypeSystem ts = linker.types();
        HirFunction hf = base.hir;
        PrimitiveKind[] pKinds = paramElemKindsMap.get(base);
        linker.linearMem().ensureLocalMemory();

        List<WasmValType> params = new ArrayList<>();
        List<String> paramNames = new ArrayList<>();
        if (base.ownerClass != null) {
            params.add(WasmValType.ref(base.ownerClass.structTypeIdx));
            paramNames.add("$this");
        } else if (base.hasEnvParam) {
            params.add(WasmValType.ref(base.closureStructType));
            paramNames.add("$env");
        }

        int n = hf.params().size();
        int[] paramLocalIndices = new int[n];
        Map<Integer, PrimitiveKind> clonedParamKinds = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            HirParam hp = hf.params().get(i);
            paramLocalIndices[i] = params.size();
            if ((linMask & (1 << i)) != 0) {
                params.add(WasmValType.I32);
                paramNames.add(hp.name() + "$ptr");
                params.add(WasmValType.I32);
                paramNames.add(hp.name() + "$len");
                clonedParamKinds.put(i, pKinds[i]);
            } else if (base.paramRefTypes != null
                    && i < base.paramRefTypes.length
                    && base.paramRefTypes[i] >= 0) {
                params.add(WasmValType.refNull(base.paramRefTypes[i]));
                paramNames.add(hp.name());
            } else {
                params.add(ts.valTypeFor(hp.kind()));
                paramNames.add(hp.name());
            }
        }
        int optMaskLocal = -1;
        if (base.hasOptMaskParam) {
            optMaskLocal = params.size();
            params.add(WasmValType.I32);
            paramNames.add("$optMask");
        }

        WasmValType retType = ts.valTypeFor(hf.returnKind());
        int sigIdx = ts.internFuncType(params, List.of(retType));
        StringBuilder suffix = new StringBuilder();
        if (ownerThis) suffix.append("__own");
        if (linMask != 0) suffix.append("__lin").append(Integer.toHexString(linMask));
        if (ownerParamMask != 0) suffix.append("__op").append(Integer.toHexString(ownerParamMask));
        String cloneName = base.directFuncDef.name() + suffix;
        WasmModule.FuncDef fnDef = linker.module().addFunction(cloneName, sigIdx, paramNames);
        linker.registerUserFunc(fnDef.funcIndex(), modInfo.input.displayName(), hf.name());

        CloneInfo info =
                new CloneInfo(
                        modInfo,
                        base,
                        linMask,
                        ownerThis,
                        ownerParamMask,
                        thisSpec,
                        ownParams,
                        fnDef,
                        paramLocalIndices,
                        optMaskLocal,
                        params.size(),
                        clonedParamKinds);
        clones.put(key, info);
        pendingClones.add(info);
        return info;
    }

    /** Emits all requested linear specializations (and any transitively requested clones). */
    public void emitPendingClones(WasmFuncEmitter funcEmitter) {
        while (!pendingClones.isEmpty()) {
            CloneInfo ci = pendingClones.poll();
            funcEmitter.emitLinearClone(ci);
        }
    }

    /** Resolved direct call target ({@code funcIdx} + active {@code linMask}). */
    public record CallTarget(int funcIdx, int linMask) {}

    /** Resolves a specialized linear/owner clone target for a direct call, or the base func. */
    public static CallTarget resolveCallTarget(
            WasmProgramLinker linker,
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker.FuncInfo fi,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            boolean ownerThis) {
        WasmLinearSpecializer spec = linker.linearSpecializer();
        if (spec == null) {
            return new CallTarget(fi.directFuncIdx, 0);
        }
        int linMask = spec.callLinearMask(ctx, fi, plainArgs, callArgs, binding);
        int ownerParamMask = spec.callOwnerParamMask(ctx, fi, plainArgs, callArgs, binding);
        if (linMask == 0 && !ownerThis && ownerParamMask == 0) {
            return new CallTarget(fi.directFuncIdx, 0);
        }
        CloneInfo clone = spec.requestClone(fi, linMask, ownerThis, ownerParamMask);
        return clone != null
                ? new CallTarget(clone.funcIdx(), linMask)
                : new CallTarget(fi.directFuncIdx, 0);
    }

    /**
     * Computes the linear argument bitmask for a direct call to {@code callee}, or {@code 0} if no
     * argument is a linear slot at an eligible parameter position.
     */
    public int callLinearMask(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker.FuncInfo callee,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding) {
        if (callee == null || (ctx.linearArrays.isEmpty() && ctx.linearOwnerSpec == null)) {
            return 0;
        }
        int allowed = eligibleParamMask(callee);
        if (allowed == 0) {
            return 0;
        }
        if (binding != null && !binding.isIdentityPositional()) {
            return 0;
        }
        int srcCount = plainArgs != null ? plainArgs.size() : callArgs.size();
        int limit = Math.min(srcCount, Math.min(30, callee.hir.params().size()));
        int mask = 0;
        for (int i = 0; i < limit; i++) {
            if ((allowed & (1 << i)) == 0) continue;
            HirExpr arg = plainArgs != null ? plainArgs.get(i) : callArgs.get(i).value();
            if (org.babblelang.runtime.wasm.WasmLinearArrayEmitter.isLinearExpr(ctx, arg)) {
                mask |= (1 << i);
            }
        }
        return mask;
    }

    /** Computes the bitmask of linear-owner object arguments at a direct call site. */
    public int callOwnerParamMask(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker.FuncInfo callee,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding) {
        if (callee == null || ownerSpecializer == null) return 0;
        Map<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec> eligOwn =
                ownerSpecializer.eligibleOwnerParams(callee);
        if (eligOwn.isEmpty()) return 0;
        if (binding != null && !binding.isIdentityPositional()) return 0;
        int srcCount = plainArgs != null ? plainArgs.size() : callArgs.size();
        int limit = Math.min(srcCount, Math.min(30, callee.hir.params().size()));
        int mask = 0;
        for (int i = 0; i < limit; i++) {
            var expected = eligOwn.get(i);
            if (expected == null || !expected.isActive()) continue;
            HirExpr arg = plainArgs != null ? plainArgs.get(i) : callArgs.get(i).value();
            if (resolveLinearOwnerExpr(ctx, arg) == expected) {
                mask |= (1 << i);
            }
        }
        return mask;
    }

    /**
     * Returns the active {@link WasmLinearOwnerSpecializer.OwnerClassSpec} of {@code expr}, if
     * linear-owned.
     */
    public static WasmLinearOwnerSpecializer.OwnerClassSpec resolveLinearOwnerExpr(
            WasmFuncEmitter.EmitCtx ctx, HirExpr expr) {
        if (expr instanceof HirExpr.VarRead vr && vr.var() != null) {
            var owned = ctx.ownedLinearVars.get(vr.var().id());
            if (owned != null) return owned;
            return ctx.borrowedLinearOwnerVars.get(vr.var().id());
        }
        if (ctx.linearOwnerSpec != null
                && expr instanceof HirExpr.ThisRef t
                && (t.enclosingClassId() == ctx.linearOwnerSpec.ci().hir.id()
                        || t.enclosingClassId() < 0)) {
            return ctx.linearOwnerSpec;
        }
        if (expr instanceof HirExpr.ThisFieldGet g) {
            var parentSpec = resolveLinearOwnerExpr(ctx, g.receiver());
            if (parentSpec != null
                    && WasmLinearOwnerSpecializer.matchesClassField(
                            g.classId(), g.memberIndex(), g.memberName(), parentSpec.ci())) {
                var sub = parentSpec.ownedSub(g.memberIndex());
                if (sub != null && sub.subSpec().isActive()) {
                    return sub.subSpec();
                }
            }
        }
        return null;
    }

    boolean isSpecializableFunctionPublic(
            WasmProgramLinker.ModuleLinkInfo modInfo, WasmProgramLinker.FuncInfo fi) {
        return isSpecializableFunction(modInfo, fi);
    }

    static boolean isSupportedLinearArrayOpPublic(LoweringTargets.ArrayOpKind kind) {
        return isSupportedLinearArrayOp(kind);
    }

    WasmProgramLinker.FuncInfo resolveDirectBabbleCallPublic(
            WasmProgramLinker.ModuleLinkInfo modInfo, HirExpr.DirectBabbleCall call) {
        return resolveDirectBabbleCall(modInfo, call);
    }

    WasmProgramLinker.FuncInfo resolveDirectStaticMethodCallPublic(
            WasmProgramLinker.ModuleLinkInfo modInfo, HirExpr.DirectStaticMethodCall call) {
        return resolveDirectStaticMethodCall(modInfo, call);
    }

    WasmProgramLinker.FuncInfo resolveDirectThisMethodCallPublic(
            WasmProgramLinker.ModuleLinkInfo modInfo, HirExpr.DirectThisMethodCall call) {
        return resolveDirectThisMethodCall(modInfo, call);
    }

    WasmProgramLinker.FuncInfo resolveSingleImplInterfaceCallPublic(HirExpr.InterfaceCall call) {
        return resolveSingleImplInterfaceCall(call);
    }

    // ---------------------------------------------------------------- Phase A: Fixed-point summary

    private void computeFixedPoint() {
        List<WasmProgramLinker.FuncInfo> candidates = new ArrayList<>();
        for (WasmProgramLinker.ModuleLinkInfo modInfo : linker.linkedModules()) {
            for (WasmProgramLinker.FuncInfo fi : modInfo.functions.values()) {
                if (!isSpecializableFunction(modInfo, fi)) {
                    continue;
                }
                HirFunction hf = fi.hir;
                int n = Math.min(30, hf.params().size());
                PrimitiveKind[] kinds = new PrimitiveKind[n];
                int initMask = 0;
                Set<Integer> assigned = new HashSet<>();
                collectAssignedVars(hf.body(), assigned);
                for (int i = 0; i < n; i++) {
                    HirParam hp = hf.params().get(i);
                    if (hp.var() == null
                            || hp.var().cell()
                            || hp.var().isCaptured()
                            || hp.defaultValue() != null
                            || hp.kind().isPrimitive()
                            || assigned.contains(hp.var().id())) {
                        continue;
                    }
                    PrimitiveKind ek = primitiveArrayElemKind(hp.nominalDescriptor());
                    if (ek != null) {
                        kinds[i] = ek;
                        initMask |= (1 << i);
                    }
                }
                if (initMask != 0) {
                    eligibleParamMask.put(fi, initMask);
                    paramElemKindsMap.put(fi, kinds);
                    candidates.add(fi);
                }
            }
        }

        // Greatest fixed point: shrink masks until no parameter flows into an ineligible use.
        boolean changed = true;
        while (changed) {
            changed = false;
            for (WasmProgramLinker.FuncInfo fi : candidates) {
                int mask = eligibleParamMask.getOrDefault(fi, 0);
                if (mask == 0) continue;
                WasmProgramLinker.ModuleLinkInfo modInfo = linker.moduleInfo(fi.moduleIndex);
                Map<Integer, Integer> varToBit = new HashMap<>();
                Set<Integer> tracked = new HashSet<>();
                for (int i = 0; i < Math.min(30, fi.hir.params().size()); i++) {
                    if ((mask & (1 << i)) != 0) {
                        int vid = fi.hir.params().get(i).var().id();
                        varToBit.put(vid, i);
                        tracked.add(vid);
                    }
                }
                // Local slices derived from tracked parameters also stay tracked.
                Map<Integer, Integer> sliceVarToBase = new HashMap<>();
                collectDerivedSlices(fi.hir.body(), tracked, sliceVarToBase);
                Set<Integer> allTracked = new HashSet<>(tracked);
                allTracked.addAll(sliceVarToBase.keySet());

                Set<Integer> disqualified = new HashSet<>();
                for (HirExpr stmt : fi.hir.body()) {
                    scanUses(
                            modInfo,
                            fi,
                            stmt,
                            allTracked,
                            sliceVarToBase.keySet(),
                            false,
                            disqualified);
                }
                // Propagate slice disqualifications back to base parameter.
                for (Map.Entry<Integer, Integer> se : sliceVarToBase.entrySet()) {
                    if (disqualified.contains(se.getKey())) {
                        disqualified.add(se.getValue());
                    }
                }
                int newMask = mask;
                for (Map.Entry<Integer, Integer> ve : varToBit.entrySet()) {
                    if (disqualified.contains(ve.getKey())) {
                        newMask &= ~(1 << ve.getValue());
                    }
                }
                if (newMask != mask) {
                    eligibleParamMask.put(fi, newMask);
                    changed = true;
                }
            }
        }
    }

    // ---------------------------------------------------------------- Phase B: Extra local defs

    private void computeExtraLocalDefs() {
        for (WasmProgramLinker.ModuleLinkInfo modInfo : linker.linkedModules()) {
            for (WasmProgramLinker.FuncInfo fi : modInfo.functions.values()) {
                HirFunction hf = fi.hir;
                if (hf.namespaceScope() || hf.body().isEmpty()) {
                    continue;
                }
                if (isLinearMemIntrinsicModule(modInfo)) {
                    continue;
                }
                Set<Integer> paramIds = new HashSet<>();
                Map<Integer, PrimitiveKind> paramLinearKinds = new HashMap<>();
                int pMask = eligibleParamMask(fi);
                PrimitiveKind[] pKinds = paramElemKindsMap.get(fi);
                for (int i = 0; i < hf.params().size(); i++) {
                    HirParam hp = hf.params().get(i);
                    if (hp.var() != null) {
                        paramIds.add(hp.var().id());
                        if (i < 30 && (pMask & (1 << i)) != 0 && pKinds != null) {
                            paramLinearKinds.put(hp.var().id(), pKinds[i]);
                        }
                    }
                }

                Map<Integer, Integer> defCounts = new HashMap<>();
                Map<Integer, PrimitiveKind> localCandidates = new LinkedHashMap<>();
                Set<Integer> alreadyMarked = new HashSet<>();
                Set<Integer> disqualified = new HashSet<>();
                collectLocalArrayDefs(
                        hf.body(),
                        true,
                        0,
                        paramIds,
                        defCounts,
                        localCandidates,
                        alreadyMarked,
                        disqualified);
                localCandidates.keySet().removeAll(disqualified);

                Set<Integer> baseLinearVars = new HashSet<>(localCandidates.keySet());
                baseLinearVars.addAll(paramLinearKinds.keySet());
                if (baseLinearVars.isEmpty()) {
                    continue;
                }

                // Collect local non-escaping slice defs over baseLinearVars (at loopDepth >= 0,
                // because slices don't allocate memory — they just compute ptr+off!).
                Map<Integer, Integer> sliceVarToBase = new HashMap<>();
                collectDerivedSlices(hf.body(), baseLinearVars, sliceVarToBase);

                Set<Integer> allTracked = new HashSet<>(localCandidates.keySet());
                allTracked.addAll(sliceVarToBase.keySet());
                // Re-scan local candidates + derived slices with ownedLocal = true so owned locals
                // cannot flow into SelfTailCall!
                Set<Integer> bad = new HashSet<>();
                for (HirExpr stmt : hf.body()) {
                    scanUses(modInfo, fi, stmt, allTracked, sliceVarToBase.keySet(), true, bad);
                }
                // Propagate slice disqualifications back to local base arrays.
                boolean prop = true;
                while (prop) {
                    prop = false;
                    for (Map.Entry<Integer, Integer> se : sliceVarToBase.entrySet()) {
                        if (bad.contains(se.getKey())
                                && localCandidates.containsKey(se.getValue())) {
                            if (bad.add(se.getValue())) {
                                prop = true;
                            }
                        } else if (bad.contains(se.getValue()) && bad.add(se.getKey())) {
                            prop = true;
                        }
                    }
                }
                localCandidates.keySet().removeAll(bad);
                Map<Integer, PrimitiveKind> extras = new LinkedHashMap<>();
                for (Map.Entry<Integer, PrimitiveKind> e : localCandidates.entrySet()) {
                    if (!alreadyMarked.contains(e.getKey())) {
                        extras.put(e.getKey(), e.getValue());
                    }
                }
                if (!extras.isEmpty()) {
                    extraLocalDefs.put(fi, extras);
                }

                Map<Integer, PrimitiveKind> slices = new LinkedHashMap<>();
                for (Map.Entry<Integer, Integer> se : sliceVarToBase.entrySet()) {
                    int sv = se.getKey();
                    int bv = se.getValue();
                    if (bad.contains(sv)) continue;
                    PrimitiveKind ek =
                            localCandidates.containsKey(bv)
                                    ? localCandidates.get(bv)
                                    : paramLinearKinds.get(bv);
                    if (ek != null) {
                        slices.put(sv, ek);
                    }
                }
                if (!slices.isEmpty()) {
                    linearSliceDefs.put(fi, slices);
                }
            }
        }
    }

    // ---------------------------------------------------------------- AST / HIR walkers

    private boolean isSpecializableFunction(
            WasmProgramLinker.ModuleLinkInfo modInfo, WasmProgramLinker.FuncInfo fi) {
        if (fi == null || fi.hir == null) return false;
        HirFunction hf = fi.hir;
        if (hf.namespaceScope() || hf.body().isEmpty()) return false;
        if (hf.packRestIndex() >= 0 || hf.effectiveRestIndex() >= 0) return false;
        if (fi.hasBoxedMissingOptParams || fi.isInterfaceDefault) return false;
        if (isLinearMemIntrinsicModule(modInfo)) return false;
        return true;
    }

    private static boolean isLinearMemIntrinsicModule(WasmProgramLinker.ModuleLinkInfo modInfo) {
        String key = modInfo.input.key();
        return key != null
                && (key.endsWith("internal/linear_mem.wasm.ba")
                        || key.endsWith("internal/sys_linear.wasm.ba"));
    }

    public static PrimitiveKind primitiveArrayElemKind(String desc) {
        if (desc == null || desc.length() != 2 || desc.charAt(0) != '[') {
            return null;
        }
        return switch (desc.charAt(1)) {
            case 'B' -> PrimitiveKind.BYTE;
            case 'S' -> PrimitiveKind.SHORT;
            case 'I' -> PrimitiveKind.INT;
            case 'J' -> PrimitiveKind.LONG;
            case 'F' -> PrimitiveKind.FLOAT;
            case 'D' -> PrimitiveKind.DOUBLE;
            case 'Z' -> PrimitiveKind.BOOL;
            case 'C' -> PrimitiveKind.CHAR;
            default -> null;
        };
    }

    private static void collectAssignedVars(List<HirExpr> stmts, Set<Integer> assigned) {
        for (HirExpr s : stmts) {
            walkAssigned(s, assigned);
        }
    }

    private static void walkAssigned(HirExpr expr, Set<Integer> assigned) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarAssign va && va.var() != null) {
            assigned.add(va.var().id());
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    walkAssigned(child, assigned);
                    return child;
                });
    }

    private static void collectLocalArrayDefs(
            List<HirExpr> stmts,
            boolean resultUsed,
            int loopDepth,
            Set<Integer> paramIds,
            Map<Integer, Integer> defCounts,
            Map<Integer, PrimitiveKind> candidates,
            Set<Integer> alreadyMarked,
            Set<Integer> disqualified) {
        for (int i = 0; i < stmts.size(); i++) {
            boolean stmtResultUsed = resultUsed && (i == stmts.size() - 1);
            collectLocalArrayExpr(
                    stmts.get(i),
                    stmtResultUsed,
                    loopDepth,
                    paramIds,
                    defCounts,
                    candidates,
                    alreadyMarked,
                    disqualified);
        }
    }

    private static void collectLocalArrayExpr(
            HirExpr expr,
            boolean resultUsed,
            int loopDepth,
            Set<Integer> paramIds,
            Map<Integer, Integer> defCounts,
            Map<Integer, PrimitiveKind> candidates,
            Set<Integer> alreadyMarked,
            Set<Integer> disqualified) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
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
                            && d.value() instanceof HirExpr.ArrayCreate ac
                            && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                            && ac.args().size() == 1
                            && HirLinearEscapePass.isSupportedPrimitive(ac.elemKind())) {
                        candidates.put(v.id(), ac.elemKind());
                        if (ac.linearStackEligible()) {
                            alreadyMarked.add(v.id());
                        }
                    } else {
                        disqualified.add(v.id());
                    }
                }
                if (d.value() != null) {
                    collectLocalArrayExpr(
                            d.value(),
                            true,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            alreadyMarked,
                            disqualified);
                }
            }
            case HirExpr.VarAssign va -> {
                if (va.var() != null) disqualified.add(va.var().id());
                collectLocalArrayExpr(
                        va.value(),
                        true,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        alreadyMarked,
                        disqualified);
            }
            case HirExpr.Block b ->
                    collectLocalArrayDefs(
                            b.statements(),
                            resultUsed,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            alreadyMarked,
                            disqualified);
            case HirExpr.If iff -> {
                collectLocalArrayExpr(
                        iff.cond(),
                        true,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        alreadyMarked,
                        disqualified);
                collectLocalArrayExpr(
                        iff.thenBranch(),
                        resultUsed,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        alreadyMarked,
                        disqualified);
                if (iff.elseBranch() != null) {
                    collectLocalArrayExpr(
                            iff.elseBranch(),
                            resultUsed,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            alreadyMarked,
                            disqualified);
                }
            }
            case HirExpr.While w -> {
                collectLocalArrayExpr(
                        w.cond(),
                        true,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        alreadyMarked,
                        disqualified);
                collectLocalArrayExpr(
                        w.body(),
                        false,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        alreadyMarked,
                        disqualified);
            }
            case HirExpr.For f -> {
                collectLocalArrayExpr(
                        f.iterable(),
                        true,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        alreadyMarked,
                        disqualified);
                if (f.countedRange() != null) {
                    collectLocalArrayExpr(
                            f.countedRange().start(),
                            true,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            alreadyMarked,
                            disqualified);
                    collectLocalArrayExpr(
                            f.countedRange().end(),
                            true,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            alreadyMarked,
                            disqualified);
                    if (f.countedRange().step() != null) {
                        collectLocalArrayExpr(
                                f.countedRange().step(),
                                true,
                                loopDepth,
                                paramIds,
                                defCounts,
                                candidates,
                                alreadyMarked,
                                disqualified);
                    }
                }
                collectLocalArrayDefs(
                        f.body(),
                        false,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        alreadyMarked,
                        disqualified);
            }
            default ->
                    HirRewriter.rewriteChildren(
                            expr,
                            child -> {
                                collectLocalArrayExpr(
                                        child,
                                        true,
                                        loopDepth,
                                        paramIds,
                                        defCounts,
                                        candidates,
                                        alreadyMarked,
                                        disqualified);
                                return child;
                            });
        }
    }

    private static void collectDerivedSlices(
            List<HirExpr> stmts, Set<Integer> baseVars, Map<Integer, Integer> sliceToBase) {
        Map<Integer, Integer> defCounts = new HashMap<>();
        Set<Integer> badSlices = new HashSet<>();
        collectSliceDefsList(stmts, true, baseVars, defCounts, sliceToBase, badSlices);
        sliceToBase.keySet().removeAll(badSlices);
    }

    private static void collectSliceDefsList(
            List<HirExpr> stmts,
            boolean resultUsed,
            Set<Integer> baseVars,
            Map<Integer, Integer> defCounts,
            Map<Integer, Integer> sliceToBase,
            Set<Integer> badSlices) {
        for (int i = 0; i < stmts.size(); i++) {
            boolean stmtResultUsed = resultUsed && (i == stmts.size() - 1);
            collectSliceDefsExpr(
                    stmts.get(i), stmtResultUsed, baseVars, defCounts, sliceToBase, badSlices);
        }
    }

    private static void collectSliceDefsExpr(
            HirExpr expr,
            boolean resultUsed,
            Set<Integer> baseVars,
            Map<Integer, Integer> defCounts,
            Map<Integer, Integer> sliceToBase,
            Set<Integer> badSlices) {
        if (expr == null || expr instanceof HirExpr.Literally) return;
        switch (expr) {
            case HirExpr.Def d -> {
                HirVar v = d.var();
                if (v != null) {
                    int cnt = defCounts.merge(v.id(), 1, Integer::sum);
                    if (cnt > 1 || v.cell() || v.isCaptured()) {
                        badSlices.add(v.id());
                    } else if (!resultUsed
                            && (d.target() == null
                                    || d.target().kind() == LoweringTargets.DefKind.LEXICAL)
                            && d.value() instanceof HirExpr.SliceOp so
                            && WasmLinearCompareAndSliceEmitter.isSliceCreationKind(so.kind())
                            && HirLinearEscapePass.isSupportedPrimitive(so.elemKind())
                            && so.receiver() instanceof HirExpr.VarRead vr
                            && vr.var() != null
                            && baseVars.contains(vr.var().id())) {
                        sliceToBase.put(v.id(), vr.var().id());
                    }
                }
                if (d.value() != null) {
                    collectSliceDefsExpr(
                            d.value(), true, baseVars, defCounts, sliceToBase, badSlices);
                }
            }
            case HirExpr.VarAssign va -> {
                if (va.var() != null) badSlices.add(va.var().id());
                collectSliceDefsExpr(va.value(), true, baseVars, defCounts, sliceToBase, badSlices);
            }
            case HirExpr.Block b ->
                    collectSliceDefsList(
                            b.statements(),
                            resultUsed,
                            baseVars,
                            defCounts,
                            sliceToBase,
                            badSlices);
            case HirExpr.If iff -> {
                collectSliceDefsExpr(iff.cond(), true, baseVars, defCounts, sliceToBase, badSlices);
                collectSliceDefsExpr(
                        iff.thenBranch(), resultUsed, baseVars, defCounts, sliceToBase, badSlices);
                if (iff.elseBranch() != null) {
                    collectSliceDefsExpr(
                            iff.elseBranch(),
                            resultUsed,
                            baseVars,
                            defCounts,
                            sliceToBase,
                            badSlices);
                }
            }
            case HirExpr.While w -> {
                collectSliceDefsExpr(w.cond(), true, baseVars, defCounts, sliceToBase, badSlices);
                collectSliceDefsExpr(w.body(), false, baseVars, defCounts, sliceToBase, badSlices);
            }
            case HirExpr.For f -> {
                collectSliceDefsExpr(
                        f.iterable(), true, baseVars, defCounts, sliceToBase, badSlices);
                collectSliceDefsList(f.body(), false, baseVars, defCounts, sliceToBase, badSlices);
            }
            default ->
                    HirRewriter.rewriteChildren(
                            expr,
                            child -> {
                                collectSliceDefsExpr(
                                        child, true, baseVars, defCounts, sliceToBase, badSlices);
                                return child;
                            });
        }
    }

    private void scanUses(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            WasmProgramLinker.FuncInfo currentFn,
            HirExpr expr,
            Set<Integer> tracked,
            Set<Integer> sliceVars,
            boolean ownedLocalPhase,
            Set<Integer> disqualified) {
        WasmLinearCallResolver.scanUses(
                linker,
                this,
                modInfo,
                currentFn,
                expr,
                tracked,
                sliceVars,
                ownedLocalPhase,
                disqualified);
    }

    private static boolean isSupportedLinearArrayOp(LoweringTargets.ArrayOpKind kind) {
        return WasmLinearCallResolver.isSupportedLinearArrayOp(kind);
    }

    private WasmProgramLinker.FuncInfo resolveDirectBabbleCall(
            WasmProgramLinker.ModuleLinkInfo modInfo, HirExpr.DirectBabbleCall call) {
        return WasmLinearCallResolver.resolveDirectBabbleCall(linker, modInfo, call);
    }

    private WasmProgramLinker.FuncInfo resolveDirectStaticMethodCall(
            WasmProgramLinker.ModuleLinkInfo modInfo, HirExpr.DirectStaticMethodCall call) {
        return WasmLinearCallResolver.resolveDirectStaticMethodCall(linker, modInfo, call);
    }

    private WasmProgramLinker.FuncInfo resolveDirectThisMethodCall(
            WasmProgramLinker.ModuleLinkInfo modInfo, HirExpr.DirectThisMethodCall call) {
        return WasmLinearCallResolver.resolveDirectThisMethodCall(linker, modInfo, call);
    }

    private WasmProgramLinker.FuncInfo resolveSingleImplInterfaceCall(HirExpr.InterfaceCall call) {
        return WasmLinearCallResolver.resolveSingleImplInterfaceCall(linker, call);
    }
}
