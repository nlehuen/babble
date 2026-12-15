package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ITableSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Resolves closed-world value {@code record} unboxed {@code Pod_*} layouts bottom-up across all
 * modules, including nested {@link CppType.PodRecord} and {@link CppType.OptPod} fields up to
 * {@link #MAX_POD_BYTES}, and produces a topological C++ struct emission order ({@code BIP050-D5}).
 */
final class CppPodRecordPlanner {
    static final int MAX_POD_BYTES = 192;

    private CppPodRecordPlanner() {}

    static List<ClassInfo> resolvePodRecords(CppObjectModel objects) {
        Map<ClassInfo, Integer> podAlignments = new HashMap<>();
        List<ClassInfo> topoOrder = new ArrayList<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (ClassInfo ci : objects.allClasses) {
                if (ci.isPodRecord || !isStructurallyEligible(ci)) {
                    continue;
                }
                int[] sizeAndAlign = tryComputePodLayout(objects, ci, podAlignments);
                if (sizeAndAlign != null && sizeAndAlign[0] <= MAX_POD_BYTES) {
                    ci.promoteToPod(sizeAndAlign[0]);
                    podAlignments.put(ci, sizeAndAlign[1]);
                    topoOrder.add(ci);
                    changed = true;
                }
            }
        }
        return List.copyOf(topoOrder);
    }

    private static boolean isStructurallyEligible(ClassInfo ci) {
        if (ci.perEval) {
            return false;
        }
        HirClass hc = ci.hir;
        if (!hc.shape().isValue()
                || hc.isEnum()
                || hc.isObject()
                || !hc.allDefFieldsFinalSafe()
                || !hc.capturedVars().isEmpty()
                || CppObjectModel.hasInternalMethodCaptures(hc)
                || hc.constructors().size() > 1) {
            return false;
        }
        for (HirVar dv : hc.declaredVars()) {
            if (dv.cell() || dv.capturedByValue()) return false;
        }
        if (!hc.constructors().isEmpty()) {
            HirConstructor c0 = hc.constructors().get(0);
            if (!c0.isPrimary() || c0.isDelegating()) return false;
            for (HirVar dv : c0.declaredVars()) {
                if (dv.cell() || dv.capturedByValue()) return false;
            }
        }
        ClassShape shape = hc.shape();
        for (int m = 0; m < shape.memberCount(); m++) {
            if (!shape.isMethod(m) && shape.isMutable(m)) {
                return false;
            }
        }
        return true;
    }

    private static int[] tryComputePodLayout(
            CppObjectModel objects, ClassInfo ci, Map<ClassInfo, Integer> podAlignments) {
        HirClass hc = ci.hir;
        ClassShape shape = hc.shape();
        PrimitiveKind[] kinds = hc.memberKinds();
        int offset = 0;
        int maxAlign = 1;
        for (int m = 0; m < shape.memberCount(); m++) {
            if (shape.isMethod(m)) {
                continue;
            }
            PrimitiveKind pk = m < kinds.length ? kinds[m] : PrimitiveKind.NONE;
            int sz;
            int align;
            if (pk.isPrimitive()) {
                sz = CppTypes.scalarByteSize(pk);
                align = sz;
            } else {
                String mChecked = shape.memberType(m);
                String mNom = hc.memberNominalDescriptor(m);
                boolean allowNull = mChecked == null || !mChecked.startsWith("instance|");
                CppType fType =
                        CppTypes.fromDescriptorAndChecked(
                                mChecked,
                                mNom,
                                allowNull,
                                objects,
                                hc.memberCapability(m),
                                BorrowFlavor.NONE);
                switch (fType) {
                    case CppType.Scalar sc -> {
                        if (!sc.kind().isPrimitive()) return null;
                        sz = CppTypes.scalarByteSize(sc.kind());
                        align = sz;
                    }
                    case CppType.OptScalar os -> {
                        if (!os.kind().isPrimitive()) return null;
                        int valSz = CppTypes.scalarByteSize(os.kind());
                        align = valSz;
                        sz = alignUp(valSz + 1, align);
                    }
                    case CppType.PodRecord subPod -> {
                        ClassInfo subCi = objects.classByTypeId(subPod.babbleTypeId());
                        if (subCi == null || !subCi.isPodRecord) return null;
                        align = podAlignments.getOrDefault(subCi, 8);
                        sz = subCi.podByteSize;
                    }
                    case CppType.OptPod optPod -> {
                        ClassInfo subCi = objects.classByTypeId(optPod.pod().babbleTypeId());
                        if (subCi == null || !subCi.isPodRecord) return null;
                        align = podAlignments.getOrDefault(subCi, 8);
                        sz = alignUp(subCi.podByteSize + 1, align);
                    }
                    default -> {
                        return null;
                    }
                }
            }
            maxAlign = Math.max(maxAlign, align);
            offset = alignUp(offset, align) + sz;
        }
        int totalAligned = Math.max(1, alignUp(offset, maxAlign));
        return new int[] {totalAligned, maxAlign};
    }

    private static int alignUp(int offset, int align) {
        return (offset + (align - 1)) & ~(align - 1);
    }

    static boolean isDeeplyImmutableCopyable(
            HirModule hir, HirClass hc, boolean perEval, boolean rcHeap) {
        if (hc.isEnum()) {
            return true;
        }
        ClassShape shape = hc.shape();
        if (hc.isObject()) {
            if (perEval || !hc.capturedVars().isEmpty()) return false;
            for (int m = 0; m < shape.memberCount(); m++) {
                if (!shape.isMethod(m)) return false;
            }
            return true;
        }
        if (!rcHeap
                || perEval
                || !hc.capturedVars().isEmpty()
                || CppObjectModel.hasInternalMethodCaptures(hc)) {
            return false;
        }
        Capability[] mCaps = hc.memberCapabilities();
        PrimitiveKind[] mKinds = hc.memberKinds();
        String[] mNom = hc.memberNominalDescriptors();
        for (int m = 0; m < shape.memberCount(); m++) {
            if (shape.isMethod(m)) continue;
            if (shape.isMutable(m) || (m < mCaps.length && mCaps[m] != null && mCaps[m].isMut())) {
                return false;
            }
            boolean prim = m < mKinds.length && mKinds[m].isPrimitive();
            String rtDesc = shape.memberType(m);
            String nomDesc = (mNom != null && m < mNom.length) ? mNom[m] : null;
            // Reject erased generic TypeVar fields (no runtime descriptor & Object nominal)
            if (!prim
                    && (rtDesc == null || rtDesc.isEmpty())
                    && (nomDesc == null || "Ljava/lang/Object;".equals(nomDesc))) {
                return false;
            }
        }
        if (!shape.isValue()) {
            for (int fnId : hc.methodFunctionIds().values()) {
                HirFunction mf = hir.functions().get(fnId);
                if (mf != null && mf.receiverCapability().isMut()) return false;
            }
            for (List<Integer> ovs : hc.overloadMethodFunctionIds().values()) {
                for (int fnId : ovs) {
                    HirFunction mf = hir.functions().get(fnId);
                    if (mf != null && mf.receiverCapability().isMut()) return false;
                }
            }
        }
        return true;
    }

    static void refineITableSlotReturnCapabilities(CppObjectModel objects) {
        for (IfaceInfo ii : objects.allIfaces) {
            for (int s = 0; s < ii.slots.size(); s++) {
                ITableSlot slot = ii.slots.get(s);
                if (!(slot.returnType() instanceof CppType.HeapRef hr)) continue;
                CppType refinedRet;
                if (hr.copyableValue()) {
                    refinedRet = hr.withCapAndBorrow(Capability.CONST_SHARED, BorrowFlavor.NONE);
                } else {
                    Capability joined = joinImplementerReturnCapabilities(objects, ii, slot);
                    if (joined == null) continue;
                    BorrowFlavor bf = joined.isBorrowed() ? BorrowFlavor.LOAN : BorrowFlavor.NONE;
                    refinedRet = hr.withCapAndBorrow(joined, bf);
                }
                if (!refinedRet.equals(slot.returnType())) {
                    ITableSlot updated =
                            new ITableSlot(
                                    slot.slotIdx(),
                                    slot.slotKey(),
                                    slot.memberName(),
                                    slot.overloadAltIndex(),
                                    slot.sig(),
                                    refinedRet,
                                    slot.paramTypes(),
                                    slot.hasOptMask(),
                                    slot.unboxedCompanion(),
                                    slot.cppFieldName());
                    ii.slots.set(s, updated);
                    ii.slotByKey.put(slot.slotKey(), updated);
                }
            }
        }
    }

    private static Capability joinImplementerReturnCapabilities(
            CppObjectModel objects, IfaceInfo ii, ITableSlot slot) {
        Capability acc = null;
        if (slot.overloadAltIndex() == CppInterfacePropertySupport.GETTER_ALT) {
            for (ClassInfo ci : objects.allClasses) {
                if (!ci.implementedIfaces.contains(ii)) continue;
                FieldInfo fi = ci.fieldByName.get(slot.memberName());
                if (fi != null && fi.type() instanceof CppType.HeapRef fhr) {
                    Capability fCap =
                            fhr.cap().isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED;
                    acc = acc == null ? fCap : Capability.join(acc, fCap);
                }
            }
            return acc;
        }
        for (ClassInfo ci : objects.allClasses) {
            if (!ci.implementedIfaces.contains(ii)) continue;
            HirFunction hf = findClassOrDefaultHirMethod(ci, slot);
            if (hf != null) {
                acc =
                        acc == null
                                ? hf.returnCapability()
                                : Capability.join(acc, hf.returnCapability());
            }
        }
        return acc;
    }

    private static HirFunction findClassOrDefaultHirMethod(ClassInfo ci, ITableSlot slot) {
        HirFunction own =
                findHirMethodInMap(
                        ci.mod.input.hir(),
                        ci.hir.methodFunctionIds(),
                        ci.hir.overloadMethodFunctionIds(),
                        slot);
        if (own != null) return own;
        for (IfaceInfo cand : ci.implementedIfaces) {
            HirFunction defFn =
                    findHirMethodInMap(
                            cand.mod.input.hir(),
                            cand.hir.defaultFunctionIds(),
                            cand.hir.defaultOverloadFunctionIds(),
                            slot);
            if (defFn != null) return defFn;
        }
        return null;
    }

    private static HirFunction findHirMethodInMap(
            HirModule hir,
            Map<String, Integer> singleMap,
            Map<String, List<Integer>> ovMap,
            ITableSlot slot) {
        List<Integer> ovs = ovMap.get(slot.memberName());
        if (ovs != null && !ovs.isEmpty()) {
            if (slot.overloadAltIndex() >= 0 && slot.overloadAltIndex() < ovs.size()) {
                return hir.functions().get(ovs.get(slot.overloadAltIndex()));
            }
            int wantArity = slot.sig() != null ? slot.sig().parameterKinds().length : -1;
            for (int fnId : ovs) {
                HirFunction cand = hir.functions().get(fnId);
                if (cand != null && (wantArity < 0 || cand.params().size() == wantArity)) {
                    return cand;
                }
            }
        }
        Integer fnId = singleMap.get(slot.memberName());
        return fnId != null ? hir.functions().get(fnId) : null;
    }

    static void refineITablePodParameters(CppObjectModel objects) {
        for (IfaceInfo ii : objects.allIfaces) {
            for (int s = 0; s < ii.slots.size(); s++) {
                ITableSlot slot = ii.slots.get(s);
                if (slot.hasOptMask() || slot.unboxedCompanion() != null) continue;
                int slotRest = slot.sig() != null ? slot.sig().restIndex() : -1;
                List<CppType> refined = null;
                for (int p = 0; p < slot.paramTypes().size(); p++) {
                    if (p == slotRest
                            || !(slot.paramTypes().get(p) instanceof CppType.OptPod optPod)) {
                        continue;
                    }
                    if (allImplementersRequireNonNullPod(objects, ii, slot, p, optPod.pod())) {
                        if (refined == null) {
                            refined = new ArrayList<>(slot.paramTypes());
                        }
                        refined.set(p, optPod.pod());
                    }
                }
                if (refined != null) {
                    ITableSlot updated =
                            new ITableSlot(
                                    slot.slotIdx(),
                                    slot.slotKey(),
                                    slot.memberName(),
                                    slot.overloadAltIndex(),
                                    slot.sig(),
                                    slot.returnType(),
                                    List.copyOf(refined),
                                    slot.hasOptMask(),
                                    slot.unboxedCompanion(),
                                    slot.cppFieldName());
                    ii.slots.set(s, updated);
                    ii.slotByKey.put(slot.slotKey(), updated);
                }
            }
        }
    }

    private static boolean allImplementersRequireNonNullPod(
            CppObjectModel objects,
            IfaceInfo ii,
            ITableSlot slot,
            int paramIdx,
            CppType.PodRecord expectedPod) {
        boolean foundImpl = false;
        for (ClassInfo ci : objects.allClasses) {
            if (!ci.implementedIfaces.contains(ii)) continue;
            foundImpl = true;
            FunctionEntry impl =
                    objects.findClassOrDefaultMethod(
                            ci, slot.memberName(), slot.overloadAltIndex(), slot.sig());
            if (impl == null
                    || paramIdx >= impl.paramTypes().size()
                    || paramIdx == impl.hir().effectiveRestIndex()
                    || !expectedPod.equals(impl.paramTypes().get(paramIdx))) {
                return false;
            }
        }
        return foundImpl;
    }

    static void emitPodConstructor(
            CppFunctionEmitter fe, ClassInfo ci, CtorInfo ctor, String sig, StringBuilder defSb) {
        EmitCtx ctx = new EmitCtx(ci.mod, null, ci.hir.displayName() + ".init", ctor.returnType());
        ctx.ownerClass = ci;
        ctx.thisExpr = "_pod";
        ctx.thisType = ci.podType();
        ctx.emitLine(ci.podStructName + " _pod{};");
        fe.objectRuntime.registerCtorParamsAndDefaults(ctx, ci, ctor, null);
        for (int i = 0; i < ctor.params().size(); i++) {
            HirParam p = ctor.params().get(i);
            FieldInfo fi =
                    p.memberIndex() >= 0
                            ? ci.fieldByMemberIdx.get(p.memberIndex())
                            : ci.fieldByName.get(p.name());
            if (fi != null) {
                String pRead = CppObjectRuntimeEmitter.readCtorParamExpr(ci, p, i);
                CppVal pv =
                        fe.exprs.coerce(
                                ctx,
                                new CppVal(pRead, ctor.paramTypes().get(i)),
                                fi.type(),
                                p.line());
                ctx.emitLine("_pod." + fi.cppName() + " = " + pv.expr() + ";");
            }
        }
        if (!ci.hir.fastRecord()) {
            for (HirExpr s : ci.hir.body()) {
                if (!CppObjectRuntimeEmitter.isSkippedClassBodyDef(ci, s)) {
                    fe.emitStmt(ctx, s);
                }
            }
            HirConstructor podHc = ctor.hir();
            if (podHc != null) {
                for (HirExpr s : podHc.body()) {
                    fe.emitStmt(ctx, s);
                }
            }
        }
        ctx.emitLine("return _pod;");
        defSb.append(sig).append(" {\n");
        defSb.append(ctx.prologue);
        defSb.append(ctx.out);
        defSb.append("}\n\n");
    }

    static boolean isPodCtorNoexcept(CppProgramLinker linker, ClassInfo ci, CtorInfo ctor) {
        if (!ci.isPodRecord || ci.perEval || !ci.captures.isEmpty() || ctor.hasOptMask()) {
            return false;
        }
        if (ci.hir.fastRecord()) {
            return true;
        }
        for (HirExpr s : ci.hir.body()) {
            if (!CppObjectRuntimeEmitter.isSkippedClassBodyDef(ci, s)
                    && !isConcreteNoexceptExpr(linker, ci.mod, ci, s, 0)) {
                return false;
            }
        }
        HirConstructor hc = ctor.hir();
        if (hc != null) {
            for (HirExpr s : hc.body()) {
                if (!isConcreteNoexceptExpr(linker, ci.mod, ci, s, 0)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static long fnKey(int modIdx, int fnId) {
        return ((long) modIdx << 32) | (fnId & 0xFFFFFFFFL);
    }

    static void refineCrossModuleNothrowFunctions(CppProgramLinker linker) {
        Set<Long> safe = new HashSet<>();
        for (ModuleEntry me : linker.modules) {
            for (FunctionEntry fe : me.functions.values()) {
                HirFunction fn = fe.hir();
                boolean frontEndSafe =
                        fn.effects().isNothrow() && !fnHasDirectCxxThrow(linker, me, fn);
                if (frontEndSafe || isConcretePodMathFnNothrow(linker, me, fe)) {
                    safe.add(fnKey(me.index, fe.fnId()));
                }
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            var it = safe.iterator();
            while (it.hasNext()) {
                long k = it.next();
                int modIdx = (int) (k >>> 32);
                int fnId = (int) k;
                ModuleEntry me = linker.modules.get(modIdx);
                FunctionEntry fe = me.functions.get(fnId);
                if (fe == null || fnCallsNonSafeFn(linker, me, fe.hir(), safe)) {
                    it.remove();
                    changed = true;
                }
            }
        }
        for (ModuleEntry me : linker.modules) {
            for (FunctionEntry fe : List.copyOf(me.functions.values())) {
                boolean isSafe = safe.contains(fnKey(me.index, fe.fnId()));
                if (fe.nothrow() != isSafe) {
                    me.functions.put(fe.fnId(), fe.withNothrow(isSafe));
                }
            }
        }
    }

    private static boolean fnHasDirectCxxThrow(
            CppProgramLinker linker, ModuleEntry me, HirFunction fn) {
        for (var cv : fn.capturedVars()) {
            if (cv.cell() && !cv.definitelyDefined()) return true;
        }
        for (var p : fn.params()) {
            if (p.defaultValue() != null && exprMayThrowCxx(linker, me, p.defaultValue())) {
                return true;
            }
        }
        for (HirExpr s : fn.body()) {
            if (exprMayThrowCxx(linker, me, s)) return true;
        }
        return false;
    }

    private static boolean exprMayThrowCxx(CppProgramLinker linker, ModuleEntry me, HirExpr expr) {
        if (expr == null) return false;
        switch (expr) {
            case HirExpr.DirectStaticMethodCall ignored -> {
                return true;
            }
            case HirExpr.DirectThisMethodCall mc -> {
                if (resolvePodThisMethodTarget(linker, me, mc) == null) return true;
            }
            case HirExpr.DynamicSelect ignored -> {
                return true;
            }
            case HirExpr.NameAssign ignored -> {
                return true;
            }
            case HirExpr.Throw ignored -> {
                return true;
            }
            case HirExpr.Try t -> {
                if (!t.catches().isEmpty()) return true;
            }
            case HirExpr.NameRead nr -> {
                if (me.globals.containsKey(nr.name()) && !nr.definitelyDefined()) return true;
            }
            case HirExpr.VarRead vr -> {
                if ((vr.var().cell() || vr.var().mayBeUndefined())
                        && !vr.var().definitelyDefined()) {
                    return true;
                }
            }
            case HirExpr.VarAssign va -> {
                if ((va.var().cell() || va.var().mayBeUndefined())
                        && !va.var().definitelyDefined()) {
                    return true;
                }
            }
            case HirExpr.ThisFieldGet fg -> {
                if (!fg.definitelyDefined() && !isPodFieldGet(linker, me, fg)) return true;
            }
            case HirExpr.ThisFieldAssign fa -> {
                if (!fa.definitelyDefined()) return true;
            }
            case HirExpr.ModuleExportGet eg -> {
                if (!eg.target().definitelyInitialized()) return true;
            }
            default -> {}
        }
        boolean[] hit = {false};
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    if (!hit[0] && exprMayThrowCxx(linker, me, child)) hit[0] = true;
                    return child;
                });
        return hit[0];
    }

    private static boolean isConcretePodMathFnNothrow(
            CppProgramLinker linker, ModuleEntry me, FunctionEntry fe) {
        HirFunction fn = fe.hir();
        if (fe.hasEnv()
                || fe.hasOptMask()
                || fn.namespaceScope()
                || !fn.capturedVars().isEmpty()
                || fe.returnType() instanceof CppType.AnyRef) {
            return false;
        }
        ClassInfo ownerPod = null;
        if (fn.ownerClassId() >= 0) {
            ownerPod = linker.objects.classInModule(me.index, fn.ownerClassId());
            if (ownerPod == null || !ownerPod.isPodRecord) {
                return false;
            }
        } else if (fn.isInterfaceDefault()) {
            return false;
        }
        for (HirParam p : fn.params()) {
            if ((p.var() != null && p.var().cell()) || p.defaultValue() != null) {
                return false;
            }
            int idx = fn.params().indexOf(p);
            if (idx >= 0
                    && idx < fe.paramTypes().size()
                    && fe.paramTypes().get(idx) instanceof CppType.AnyRef) {
                return false;
            }
        }
        for (HirExpr s : fn.body()) {
            if (!isConcreteNoexceptExpr(linker, me, ownerPod, s, 0)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isConcreteNoexceptExpr(
            CppProgramLinker linker, ModuleEntry me, ClassInfo ownerPod, HirExpr expr, int depth) {
        if (expr == null) return true;
        if (depth > 48 || (expr.meta() != null && expr.meta().checkedType() != null)) {
            return false;
        }
        CppTypes.TypeResolver resolver = linker.objects.forModule(me);
        CppType exprT = CppTypes.fromExpr(expr, resolver);
        if (exprT instanceof CppType.AnyRef || exprT instanceof CppType.Unsupported) {
            return false;
        }
        return switch (expr) {
            case HirExpr.Const ignored -> true;
            case HirExpr.ThisRef tr -> tr.var() == null && ownerPod != null;
            case HirExpr.VarRead vr ->
                    vr.var() != null
                            && !vr.var().cell()
                            && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                            && !(linker.objects.resolveVarPayloadType(me, vr.var())
                                    instanceof CppType.AnyRef);
            case HirExpr.NameRead nr -> nr.definitelyDefined() && me.globals.containsKey(nr.name());
            case HirExpr.Def d ->
                    d.var() != null
                            && !d.var().cell()
                            && isConcreteNoexceptExpr(linker, me, ownerPod, d.value(), depth + 1);
            case HirExpr.VarAssign va ->
                    va.var() != null
                            && !va.var().cell()
                            && (!va.var().mayBeUndefined() || va.var().definitelyDefined())
                            && "=".equals(va.operator())
                            && !(linker.objects.resolveVarPayloadType(me, va.var())
                                    instanceof CppType.AnyRef)
                            && isConcreteNoexceptExpr(linker, me, ownerPod, va.value(), depth + 1);
            case HirExpr.ThisFieldInit fi ->
                    ownerPod != null
                            && isConcreteNoexceptExpr(linker, me, ownerPod, fi.value(), depth + 1);
            case HirExpr.ThisFieldGet fg ->
                    isPodFieldGet(linker, me, fg)
                            && isConcreteNoexceptExpr(
                                    linker, me, ownerPod, fg.receiver(), depth + 1);
            case HirExpr.Block b ->
                    b.statements().stream()
                            .allMatch(s ->
                                    isConcreteNoexceptExpr(linker, me, ownerPod, s, depth + 1));
            case HirExpr.If i ->
                    isConcreteNoexceptExpr(linker, me, ownerPod, i.cond(), depth + 1)
                            && isConcreteNoexceptExpr(
                                    linker, me, ownerPod, i.thenBranch(), depth + 1)
                            && isConcreteNoexceptExpr(
                                    linker, me, ownerPod, i.elseBranch(), depth + 1);
            case HirExpr.While w ->
                    isConcreteNoexceptExpr(linker, me, ownerPod, w.cond(), depth + 1)
                            && isConcreteNoexceptExpr(linker, me, ownerPod, w.body(), depth + 1);
            case HirExpr.Break brk ->
                    brk.value() == null
                            || isConcreteNoexceptExpr(linker, me, ownerPod, brk.value(), depth + 1);
            case HirExpr.Continue ignored -> true;
            case HirExpr.Return ret ->
                    ret.value() == null
                            || isConcreteNoexceptExpr(linker, me, ownerPod, ret.value(), depth + 1);
            case HirExpr.Logic lg ->
                    isConcreteNoexceptExpr(linker, me, ownerPod, lg.left(), depth + 1)
                            && isConcreteNoexceptExpr(linker, me, ownerPod, lg.right(), depth + 1);
            case HirExpr.Widen wd ->
                    isConcreteNoexceptExpr(linker, me, ownerPod, wd.operand(), depth + 1);
            case HirExpr.Convert cv ->
                    !cv.isChecked()
                            && isConcreteNoexceptExpr(
                                    linker, me, ownerPod, cv.operand(), depth + 1);
            case HirExpr.ProvenConvert pv ->
                    isConcreteNoexceptExpr(linker, me, ownerPod, pv.operand(), depth + 1);
            case HirExpr.Unary u -> {
                if (!isConcreteNoexceptExpr(linker, me, ownerPod, u.operand(), depth + 1)) {
                    yield false;
                }
                CppType opT = CppTypes.fromExpr(u.operand(), resolver);
                if (opT instanceof CppType.Scalar) {
                    yield true;
                }
                if (opT instanceof CppType.PodRecord pod && u.op() != HirExpr.UnaryOp.NOT) {
                    ClassInfo ci = linker.objects.classByTypeId(pod.babbleTypeId());
                    String m = u.op() == HirExpr.UnaryOp.NEGATE ? "neg" : "bitNot";
                    yield ci != null
                            && linker.objects.findClassOrDefaultMethod(ci, m, -1, null) != null;
                }
                yield false;
            }
            case HirExpr.Binary b -> {
                if (!isConcreteNoexceptExpr(linker, me, ownerPod, b.left(), depth + 1)
                        || !isConcreteNoexceptExpr(linker, me, ownerPod, b.right(), depth + 1)) {
                    yield false;
                }
                CppType lT = CppTypes.fromExpr(b.left(), resolver);
                CppType rT = CppTypes.fromExpr(b.right(), resolver);
                if (b.op() == HirExpr.BinaryOp.ADD
                        && ((b.meta() != null && b.meta().stringType())
                                || lT instanceof CppType.Str
                                || rT instanceof CppType.Str)) {
                    yield false;
                }
                if (lT instanceof CppType.Scalar sL && rT instanceof CppType.Scalar sR) {
                    if (b.op() == HirExpr.BinaryOp.FLOOR_DIV || b.op() == HirExpr.BinaryOp.MOD) {
                        yield false;
                    }
                    if (b.op() == HirExpr.BinaryOp.DIV) {
                        yield sL.kind() == PrimitiveKind.DOUBLE
                                || sL.kind() == PrimitiveKind.FLOAT
                                || sR.kind() == PrimitiveKind.DOUBLE
                                || sR.kind() == PrimitiveKind.FLOAT;
                    }
                    yield true;
                }
                if ((b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ)
                        && ((b.left() instanceof HirExpr.Const cl && cl.value() == null)
                                || (b.right() instanceof HirExpr.Const cr && cr.value() == null))) {
                    yield true;
                }
                if (lT instanceof CppType.PodRecord pod) {
                    if (b.op().isComparison()
                            && (rT instanceof CppType.PodRecord || rT instanceof CppType.OptPod)) {
                        yield true;
                    }
                    ClassInfo ci = linker.objects.classByTypeId(pod.babbleTypeId());
                    yield resolvePodBinaryOpTarget(linker, ci, b.op(), rT) != null;
                }
                yield false;
            }
            case HirExpr.CoreMethodCall cmc ->
                    cmc.receiver() == null
                            && ("math".equals(cmc.coreKind())
                                    || "int_bits".equals(cmc.coreKind())
                                    || "long_bits".equals(cmc.coreKind())
                                    || "float_bits".equals(cmc.coreKind())
                                    || "double_bits".equals(cmc.coreKind()))
                            && cmc.args().stream()
                                    .allMatch(a ->
                                            isConcreteNoexceptExpr(
                                                    linker, me, ownerPod, a, depth + 1));
            case HirExpr.DirectNew dn -> {
                ClassInfo ci =
                        resolveClassStatic(
                                linker,
                                me,
                                dn.classId(),
                                dn.classTypeId(),
                                dn.classJvmName(),
                                dn.classRef());
                if (ci == null
                        || !ci.isPodRecord
                        || ci.perEval
                        || !ci.captures.isEmpty()
                        || ci.ctors.size() != 1
                        || !isPodStaticBlockSimpleNoexcept(linker, ci, depth + 1)
                        || !isPodCtorNoexcept(linker, ci, ci.ctors.get(0))) {
                    yield false;
                }
                if (dn.classRef() != null
                        && !(dn.classRef() instanceof HirExpr.ClassExpr)
                        && !isConcreteNoexceptExpr(
                                linker, me, ownerPod, dn.classRef(), depth + 1)) {
                    yield false;
                }
                yield dn.args().stream()
                        .allMatch(a -> isConcreteNoexceptExpr(linker, me, ownerPod, a, depth + 1));
            }
            case HirExpr.DirectBabbleCall dbc -> {
                FunctionEntry tgt = resolveDirectBabbleTarget(linker, me, dbc);
                yield tgt != null
                        && !tgt.hasEnv()
                        && !tgt.hasOptMask()
                        && (dbc.callee() == null
                                || dbc.callee() instanceof HirExpr.FunctionRef
                                || isConcreteNoexceptExpr(
                                        linker, me, ownerPod, dbc.callee(), depth + 1))
                        && dbc.args().stream()
                                .allMatch(a ->
                                        isConcreteNoexceptExpr(linker, me, ownerPod, a, depth + 1));
            }
            case HirExpr.DirectThisMethodCall mc -> {
                FunctionEntry tgt = resolvePodThisMethodTarget(linker, me, mc);
                yield tgt != null
                        && !tgt.hasEnv()
                        && !tgt.hasOptMask()
                        && isConcreteNoexceptExpr(linker, me, ownerPod, mc.receiver(), depth + 1)
                        && mc.args().stream()
                                .map(HirCallArg::value)
                                .allMatch(a ->
                                        isConcreteNoexceptExpr(linker, me, ownerPod, a, depth + 1));
            }
            default -> false;
        };
    }

    private static boolean isPodStaticBlockSimpleNoexcept(
            CppProgramLinker linker, ClassInfo ci, int depth) {
        if (ci.hir.staticBlock() == null) return true;
        if (depth > 48) return false;
        for (HirExpr s : ci.hir.staticBlock().body()) {
            if (s instanceof HirExpr.Def d && d.value() instanceof HirExpr.FunctionRef) {
                continue;
            }
            if (s instanceof HirExpr.Def d
                    && isConcreteNoexceptExpr(linker, ci.mod, null, d.value(), depth + 1)) {
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean fnCallsNonSafeFn(
            CppProgramLinker linker, ModuleEntry me, HirFunction fn, Set<Long> safe) {
        for (var p : fn.params()) {
            if (p.defaultValue() != null
                    && exprCallsNonSafeFn(linker, me, p.defaultValue(), safe)) {
                return true;
            }
        }
        for (HirExpr s : fn.body()) {
            if (exprCallsNonSafeFn(linker, me, s, safe)) return true;
        }
        return false;
    }

    private static boolean exprCallsNonSafeFn(
            CppProgramLinker linker, ModuleEntry me, HirExpr expr, Set<Long> safe) {
        if (expr == null) return false;
        CppTypes.TypeResolver resolver = linker.objects.forModule(me);
        switch (expr) {
            case HirExpr.DirectBabbleCall dbc -> {
                FunctionEntry tgt = resolveDirectBabbleTarget(linker, me, dbc);
                if (tgt == null || !safe.contains(fnKey(tgt.modIdx(), tgt.fnId()))) return true;
            }
            case HirExpr.DirectThisMethodCall mc -> {
                FunctionEntry tgt = resolvePodThisMethodTarget(linker, me, mc);
                if (tgt == null || !safe.contains(fnKey(tgt.modIdx(), tgt.fnId()))) return true;
            }
            case HirExpr.Unary u -> {
                if (u.op() != HirExpr.UnaryOp.NOT) {
                    CppType opT = CppTypes.fromExpr(u.operand(), resolver);
                    if (opT instanceof CppType.PodRecord pod) {
                        ClassInfo ci = linker.objects.classByTypeId(pod.babbleTypeId());
                        String m = u.op() == HirExpr.UnaryOp.NEGATE ? "neg" : "bitNot";
                        FunctionEntry tgt =
                                ci != null
                                        ? linker.objects.findClassOrDefaultMethod(ci, m, -1, null)
                                        : null;
                        if (tgt == null || !safe.contains(fnKey(tgt.modIdx(), tgt.fnId()))) {
                            return true;
                        }
                    }
                }
            }
            case HirExpr.Binary b -> {
                if (!b.op().isComparison()) {
                    CppType lT = CppTypes.fromExpr(b.left(), resolver);
                    if (lT instanceof CppType.PodRecord pod) {
                        CppType rT = CppTypes.fromExpr(b.right(), resolver);
                        ClassInfo ci = linker.objects.classByTypeId(pod.babbleTypeId());
                        FunctionEntry tgt = resolvePodBinaryOpTarget(linker, ci, b.op(), rT);
                        if (tgt == null || !safe.contains(fnKey(tgt.modIdx(), tgt.fnId()))) {
                            return true;
                        }
                    }
                }
            }
            default -> {}
        }
        boolean[] hit = {false};
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    if (!hit[0] && exprCallsNonSafeFn(linker, me, child, safe)) hit[0] = true;
                    return child;
                });
        return hit[0];
    }

    private static FunctionEntry resolveDirectBabbleTarget(
            CppProgramLinker linker, ModuleEntry me, HirExpr.DirectBabbleCall dbc) {
        if (dbc.targetFunctionId() >= 0) {
            return me.functions.get(dbc.targetFunctionId());
        }
        if (dbc.externalTarget() != null) {
            return linker.resolveExternalStaticOrTopFunction(me, dbc.externalTarget());
        }
        return null;
    }

    private static FunctionEntry resolvePodThisMethodTarget(
            CppProgramLinker linker, ModuleEntry me, HirExpr.DirectThisMethodCall mc) {
        ClassInfo ci =
                resolveClassStatic(
                        linker,
                        me,
                        mc.classId(),
                        mc.classTypeId(),
                        mc.externalClassJvmName(),
                        mc.receiver());
        if (ci == null
                || !ci.isPodRecord
                || !(CppTypes.fromExpr(mc.receiver(), linker.objects.forModule(me))
                        instanceof CppType.PodRecord)) {
            return null;
        }
        FunctionEntry target =
                mc.targetFunctionId() >= 0 && ci.mod.functions.containsKey(mc.targetFunctionId())
                        ? ci.mod.functions.get(mc.targetFunctionId())
                        : linker.objects.findClassOrDefaultMethod(
                                ci, mc.memberName(), mc.overloadAltIndex(), mc.externalSignature());
        return target != null && target.hir().ownerClassId() >= 0 ? target : null;
    }

    private static FunctionEntry resolvePodBinaryOpTarget(
            CppProgramLinker linker, ClassInfo ci, HirExpr.BinaryOp op, CppType rhsT) {
        String opMethod = CppOperatorEmitter.operatorMethodName(op);
        if (ci == null || opMethod == null) return null;
        Integer singleId = ci.hir.methodFunctionIds().get(opMethod);
        if (singleId != null && ci.mod.functions.containsKey(singleId)) {
            return ci.mod.functions.get(singleId);
        }
        List<Integer> ovIds = ci.hir.overloadMethodFunctionIds().get(opMethod);
        if (ovIds != null) {
            boolean rhsScalar = rhsT instanceof CppType.Scalar || rhsT instanceof CppType.OptScalar;
            for (int fid : ovIds) {
                FunctionEntry cand = ci.mod.functions.get(fid);
                if (cand == null || cand.paramTypes().isEmpty()) continue;
                CppType p0 = cand.paramTypes().get(0);
                if (p0.equals(rhsT) || (rhsScalar && p0 instanceof CppType.Scalar)) {
                    return cand;
                }
            }
        }
        return linker.objects.findClassOrDefaultMethod(ci, opMethod, -1, null);
    }

    private static boolean isPodFieldGet(
            CppProgramLinker linker, ModuleEntry me, HirExpr.ThisFieldGet fg) {
        ClassInfo ci =
                resolveClassStatic(
                        linker, me, fg.classId(), null, fg.externalClassJvmName(), fg.receiver());
        if (ci == null
                || !ci.isPodRecord
                || !(CppTypes.fromExpr(fg.receiver(), linker.objects.forModule(me))
                        instanceof CppType.PodRecord)) {
            return false;
        }
        FieldInfo fi =
                fg.memberIndex() >= 0
                        ? ci.fieldByMemberIdx.get(fg.memberIndex())
                        : ci.fieldByName.get(fg.memberName());
        return fi != null;
    }

    private static ClassInfo resolveClassStatic(
            CppProgramLinker linker,
            ModuleEntry me,
            int classId,
            String classTypeId,
            String externalJvmName,
            HirExpr recvExpr) {
        if (classId >= 0) return linker.objects.classInModule(me.index, classId);
        if (classTypeId != null) {
            ClassInfo byTid = linker.objects.classByTypeId(classTypeId);
            if (byTid != null) return byTid;
        }
        if (externalJvmName != null) {
            ClassInfo byExt = linker.objects.classByJvmName(externalJvmName);
            if (byExt != null) return byExt;
        }
        if (recvExpr != null) {
            CppType rt = CppTypes.fromExpr(recvExpr, linker.objects.forModule(me));
            if (rt instanceof CppType.PodRecord pod) {
                return linker.objects.classByTypeId(pod.babbleTypeId());
            }
            if (rt instanceof CppType.HeapRef hr && hr.babbleTypeId() != null) {
                return linker.objects.classByTypeId(hr.babbleTypeId());
            }
        }
        return null;
    }
}
