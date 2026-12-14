package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ITableSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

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
}
