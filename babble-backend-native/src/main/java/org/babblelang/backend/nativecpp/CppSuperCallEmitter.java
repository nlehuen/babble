package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ITableSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Lowers {@link HirExpr.SuperCall} to direct or overloaded interface default method calls,
 * including inside nested lambdas that capture {@code this} via {@link HirExpr.SuperCall#thisVar()}
 * ({@code BIP050-I2}, {@code BIP050-I3}).
 */
final class CppSuperCallEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;
    private final CppMemberAndArrayEmitter members;

    CppSuperCallEmitter(
            CppFunctionEmitter fe, CppObjectModel objects, CppMemberAndArrayEmitter members) {
        this.fe = fe;
        this.objects = objects;
        this.members = members;
    }

    CppVal emitSuperCall(EmitCtx ctx, HirExpr.SuperCall sc) {
        IfaceInfo ii = resolveSuperTargetInterface(ctx, sc);
        String selfHdr = resolveSuperReceiverHeader(ctx, sc);
        if (ii == null || selfHdr == null) {
            fe.linker.reportUnsupported(sc.meta().line(), "unresolved super." + sc.memberName());
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        List<Integer> ovIds = ii.hir.defaultOverloadFunctionIds().get(sc.memberName());
        if (ovIds == null || ovIds.isEmpty()) {
            FunctionEntry target =
                    objects.findInterfaceDefaultMethod(ii, sc.memberName(), -1, null);
            if (target == null) {
                fe.linker.reportUnsupported(
                        sc.meta().line(), "unresolved super." + sc.memberName());
                return new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            List<HirExpr> rawArgs = sc.args().stream().map(HirCallArg::value).toList();
            CppCallAndCoreEmitter.BoundCall bound =
                    fe.calls.bindArgsWithRestAndOptMask(
                            ctx,
                            target.hir().params(),
                            target.paramTypes(),
                            target.hir().effectiveRestIndex(),
                            target.hir().packRestIndex() >= 0,
                            target.hasOptMask(),
                            rawArgs,
                            sc.binding(),
                            sc.meta().line());
            return fe.calls.emitMethodOrFnCallWithPrefix(
                    ctx, target, List.of(selfHdr), bound, sc.meta());
        }
        return emitOverloadedSuperCall(ctx, ii, ovIds, selfHdr, sc);
    }

    private String resolveSuperReceiverHeader(EmitCtx ctx, HirExpr.SuperCall sc) {
        if (sc.thisVar() != null) {
            CppVal selfVal =
                    members.emitThisRef(
                            ctx,
                            new HirExpr.ThisRef(
                                    sc.thisVar(),
                                    sc.ownerClassId(),
                                    ExprMeta.of(sc.meta().line(), PrimitiveKind.NONE)));
            return toReceiverHeaderExpr(ctx, selfVal, sc.meta().line());
        }
        if (ctx.function != null && ctx.function.hir().isInterfaceDefault()) {
            return "_self";
        }
        if (ctx.thisExpr != null && ctx.thisType != null) {
            return toReceiverHeaderExpr(
                    ctx, new CppVal(ctx.thisExpr, ctx.thisType), sc.meta().line());
        }
        return null;
    }

    private String toReceiverHeaderExpr(EmitCtx ctx, CppVal selfVal, int line) {
        if (selfVal.type() instanceof CppType.PodRecord pod) {
            String boxedTmp = ctx.nextTemp("sup_b");
            ctx.emitLine(
                    "auto "
                            + boxedTmp
                            + " = "
                            + pod.boxStructName()
                            + "::box("
                            + selfVal.expr()
                            + ");");
            return "&" + boxedTmp + "->hdr";
        }
        if (selfVal.type() instanceof CppType.HeapRef hr && hr.isRawPointer()) {
            return "reinterpret_cast<const babble::BabbleHeader*>(" + selfVal.expr() + ")";
        }
        String selfAny = fe.exprs.boxToAnyExpr(ctx, selfVal, line);
        String sTmp = ctx.nextTemp("sup_s");
        ctx.emitLine("babble::BabbleAny " + sTmp + " = " + selfAny + ";");
        return "&" + sTmp + "->hdr";
    }

    private IfaceInfo resolveSuperTargetInterface(EmitCtx ctx, HirExpr.SuperCall sc) {
        String provId =
                sc.targetInfo() != null && sc.targetInfo().providerBabbleTypeId() != null
                        ? sc.targetInfo().providerBabbleTypeId()
                        : (sc.targetInfo() != null ? sc.targetInfo().directBabbleTypeId() : null);
        IfaceInfo direct = objects.ifaceByTypeId(provId);
        if (direct != null) return direct;

        String targetRefName = sc.superTypeRef() != null ? sc.superTypeRef().text() : null;
        ClassInfo oc = ctx.ownerClass;
        if (oc == null && sc.ownerClassId() >= 0) {
            oc = objects.classInModule(ctx.module.index, sc.ownerClassId());
        }
        List<IfaceInfo> cands = new ArrayList<>();
        if (oc != null) {
            for (IfaceInfo imp : oc.implementedIfaces) {
                if (targetRefName != null && !targetRefName.equals(imp.hir.shape().name()))
                    continue;
                if (imp.hir.defaultFunctionIds().containsKey(sc.memberName())
                        || imp.hir.defaultOverloadFunctionIds().containsKey(sc.memberName())) {
                    cands.add(imp);
                }
            }
        } else {
            IfaceInfo oi = findEnclosingInterface(ctx);
            if (oi != null) {
                for (String supId : oi.allSuperIfaceIds) {
                    if (supId.equals(oi.babbleTypeId)) continue;
                    IfaceInfo sup = objects.ifaceByTypeId(supId);
                    if (sup == null) continue;
                    if (targetRefName != null && !targetRefName.equals(sup.hir.shape().name())) {
                        continue;
                    }
                    if (sup.hir.defaultFunctionIds().containsKey(sc.memberName())
                            || sup.hir.defaultOverloadFunctionIds().containsKey(sc.memberName())) {
                        cands.add(sup);
                    }
                }
            }
        }
        if (cands.isEmpty()) return null;
        for (IfaceInfo cand : cands) {
            String cid = cand.babbleTypeId;
            boolean overridden = false;
            if (cid != null) {
                for (IfaceInfo other : cands) {
                    if (other != cand && other.allSuperIfaceIds.contains(cid)) {
                        overridden = true;
                        break;
                    }
                }
            }
            if (!overridden) return cand;
        }
        return cands.get(0);
    }

    private IfaceInfo findEnclosingInterface(EmitCtx ctx) {
        if (ctx.ownerIface != null) return ctx.ownerIface;
        if (ctx.function == null) return null;
        int targetFn = ctx.function.fnId();
        var modHir = ctx.module.input.hir();
        for (var hi : modHir.interfaces().values()) {
            Set<Integer> reachable = new HashSet<>();
            for (int dfId : hi.defaultFunctionIds().values()) reachable.add(dfId);
            for (List<Integer> ov : hi.defaultOverloadFunctionIds().values()) reachable.addAll(ov);
            boolean grew = true;
            while (grew && !reachable.contains(targetFn)) {
                grew = false;
                Set<Integer> next = new HashSet<>();
                for (int fid : reachable) {
                    var fn = modHir.functions().get(fid);
                    if (fn != null) CppHirPredicates.collectStaticFnIds(fn.body(), next);
                }
                if (reachable.addAll(next)) grew = true;
            }
            if (reachable.contains(targetFn)) {
                return objects.ifaceInModule(ctx.module.index, hi.id());
            }
        }
        return null;
    }

    private CppVal emitOverloadedSuperCall(
            EmitCtx ctx, IfaceInfo ii, List<Integer> ovIds, String selfHdr, HirExpr.SuperCall sc) {
        int line = sc.meta().line();
        int site = fe.recordSite(ctx, sc.meta());
        CppType outT = CppTypes.fromMeta(sc.meta(), objects);
        List<LoweringTargets.OverloadAltMetaInfo> metas = null;
        for (HirExpr stmt : ii.hir.body()) {
            if (stmt instanceof HirExpr.Def d
                    && sc.memberName().equals(d.name())
                    && d.value() instanceof HirExpr.MakeOverloadSet mos) {
                metas = mos.metas();
                break;
            }
        }
        String hdrTmp = ctx.nextTemp("sup_h");
        ctx.emitLine("const babble::BabbleHeader* " + hdrTmp + " = " + selfHdr + ";");
        int n = sc.args().size();
        String[] argTemps = new String[n];
        for (int i = 0; i < n; i++) {
            String boxed =
                    fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, sc.args().get(i).value()), line);
            argTemps[i] = ctx.nextTemp("sup_a");
            ctx.emitLine("babble::BabbleAny " + argTemps[i] + " = " + boxed + ";");
        }
        String resVar = ctx.nextTemp("sup_r");
        if (!(outT instanceof CppType.UnitType)) {
            ctx.emitLine(outT.cppName() + " " + resVar + " = " + outT.defaultInitExpr() + ";");
        }
        String matchedVar = ctx.nextTemp("sup_ok");
        ctx.emitLine("bool " + matchedVar + " = false;");

        for (int k = 0; k < ovIds.size(); k++) {
            FunctionEntry altFn = ii.mod.functions.get(ovIds.get(k));
            if (altFn == null) continue;
            var params = altFn.hir().params();
            int pCount = params.size();
            int[] boundIdx = new int[pCount];
            Arrays.fill(boundIdx, -1);
            boolean namesMatch = true;
            for (int a = 0; a < n; a++) {
                String argName = sc.args().get(a).name();
                if (argName == null) {
                    if (a >= pCount || boundIdx[a] >= 0) {
                        namesMatch = false;
                        break;
                    }
                    boundIdx[a] = a;
                } else {
                    int found = -1;
                    for (int p = 0; p < pCount; p++) {
                        if (argName.equals(params.get(p).name())) {
                            found = p;
                            break;
                        }
                    }
                    if (found < 0 || boundIdx[found] >= 0) {
                        namesMatch = false;
                        break;
                    }
                    boundIdx[found] = a;
                }
            }
            if (!namesMatch) continue;
            for (int p = 0; p < pCount; p++) {
                if (boundIdx[p] < 0 && params.get(p).defaultValue() == null) {
                    namesMatch = false;
                    break;
                }
            }
            if (!namesMatch) continue;

            ctx.emitLine("if (!" + matchedVar + ") {");
            ctx.indent++;
            String[] paramDescs =
                    (metas != null && k < metas.size()) ? metas.get(k).paramDescriptors() : null;
            List<String> conds = new ArrayList<>();
            for (int p = 0; p < pCount; p++) {
                if (boundIdx[p] < 0) continue;
                String desc = (paramDescs != null && p < paramDescs.length) ? paramDescs[p] : null;
                if (desc == null || desc.isEmpty()) {
                    desc = params.get(p).checkedType();
                }
                if (desc != null && !desc.isEmpty()) {
                    conds.add(
                            fe.exprs.coercions.descriptors.emitRuntimeDescriptorCheck(
                                    ctx,
                                    new CppVal(argTemps[boundIdx[p]], CppTypes.ANY),
                                    desc,
                                    line,
                                    true));
                }
            }
            if (!conds.isEmpty()) {
                ctx.emitLine("if (" + String.join(" && ", conds) + ") {");
                ctx.indent++;
            }
            ctx.emitLine(matchedVar + " = true;");
            List<String> callArgs = new ArrayList<>();
            callArgs.add(hdrTmp);
            long missingMask = 0L;
            for (int p = 0; p < pCount; p++) {
                CppType pt = altFn.paramTypes().get(p);
                if (boundIdx[p] >= 0) {
                    CppVal unb =
                            fe.exprs.coercions.emitCheckedConvertFromAny(
                                    ctx,
                                    argTemps[boundIdx[p]],
                                    params.get(p).checkedType(),
                                    pt,
                                    site + "u",
                                    line);
                    callArgs.add(unb.expr());
                } else {
                    missingMask |= (1L << p);
                    callArgs.add(pt.defaultInitExpr());
                }
            }
            if (altFn.hasOptMask()) {
                callArgs.add("0x" + Long.toUnsignedString(missingMask, 16) + "ULL");
            }
            String rawCall =
                    "babble::bcall<"
                            + site
                            + "u>([&]() { return "
                            + altFn.cppName()
                            + "("
                            + String.join(", ", callArgs)
                            + "); })";
            CppVal callVal = new CppVal(rawCall, altFn.returnType());
            if (outT instanceof CppType.UnitType) {
                ctx.emitLine("(void)" + callVal.expr() + ";");
            } else {
                CppVal coerced = fe.exprs.coerce(ctx, callVal, outT, line);
                ctx.emitLine(resVar + " = " + coerced.expr() + ";");
            }
            if (!conds.isEmpty()) {
                ctx.indent--;
                ctx.emitLine("}");
            }
            ctx.indent--;
            ctx.emitLine("}");
        }
        ctx.emitLine(
                "if (!"
                        + matchedVar
                        + ") babble::bb_throw_msg(\"No matching overload\", "
                        + site
                        + "u);");
        return outT instanceof CppType.UnitType
                ? new CppVal("babble::Unit{}", CppTypes.UNIT)
                : new CppVal(resVar, outT);
    }

    CppVal emitInterfaceCall(EmitCtx ctx, HirExpr.InterfaceCall ic) {
        IfaceInfo ii = objects.ifaceByTypeId(ic.interfaceTypeId());
        ITableSlot slot = ii != null ? CppObjectModel.resolveInterfaceSlot(ii, ic) : null;
        if (ii != null && slot == null) {
            for (String supId : ii.allSuperIfaceIds) {
                IfaceInfo sup = objects.ifaceByTypeId(supId);
                if (sup != null) {
                    ITableSlot s = CppObjectModel.resolveInterfaceSlot(sup, ic);
                    if (s != null) {
                        ii = sup;
                        slot = s;
                        break;
                    }
                }
            }
        }
        if (ii == null || slot == null) {
            CppVal sel =
                    members.emitDynamicSelect(
                            ctx,
                            new HirExpr.DynamicSelect(
                                    ic.receiver(),
                                    ic.receiverText(),
                                    ic.memberName(),
                                    false,
                                    ExprMeta.of(ic.meta().line(), PrimitiveKind.NONE)));
            List<CppVal> aVals =
                    ic.args().stream()
                            .map(a -> fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, a)))
                            .toList();
            String selAny = fe.exprs.boxToAnyExpr(ctx, sel, ic.meta().line());
            return fe.calls.emitInvokeAnyValues(ctx, selAny, aVals, ic.binding(), ic.meta());
        }

        int site = fe.recordSite(ctx, ic.meta());
        String hdrExpr = tryEmitBorrowedInterfaceReceiverHdr(ctx, ic.receiver(), site);
        if (hdrExpr == null) {
            CppVal recv = fe.exprs.eval(ctx, ic.receiver());
            String rTmp = ctx.nextTemp("if_r");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + rTmp
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, recv, ic.meta().line())
                            + ";");
            ctx.emitLine(
                    "if ("
                            + rTmp
                            + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                            + site
                            + "u);");
            hdrExpr = "&" + rTmp + "->hdr";
        }

        List<CppVal> evalArgs = new ArrayList<>(ic.args().size());
        for (HirExpr a : ic.args()) {
            evalArgs.add(fe.exprs.evalPinnedForSeq(ctx, a));
        }

        LoweringTargets.ArgumentBinding binding = ic.binding();
        int slotRest = slot.sig() != null ? slot.sig().restIndex() : -1;
        List<String> callArgs = new ArrayList<>(slot.paramTypes().size() + 2);
        callArgs.add(hdrExpr);
        long missingMask = 0L;
        for (int p = 0; p < slot.paramTypes().size(); p++) {
            CppType pt = slot.paramTypes().get(p);
            boolean passByValOrConstRef =
                    pt.isTriviallyDestructible()
                            || CppITableAndTypeTableEmitter.isConstRefSlotParam(pt);
            if (p == slotRest) {
                String staged = ctx.nextTemp("if_a");
                int[] restArgIndices =
                        (binding != null && binding.restParam() == p) ? binding.restArgs() : null;
                boolean[] restSpreads =
                        (binding != null && binding.restParam() == p)
                                ? binding.restArgIsSpread()
                                : null;
                String vecVar = ctx.nextTemp("if_rv");
                ctx.emitLine("std::vector<babble::BabbleAny> " + vecVar + ";");
                if (restArgIndices != null) {
                    for (int k = 0; k < restArgIndices.length; k++) {
                        int ai = restArgIndices[k];
                        if (ai < 0 || ai >= evalArgs.size()) continue;
                        String boxed =
                                fe.exprs.boxToAnyExpr(ctx, evalArgs.get(ai), ic.meta().line());
                        boolean isSp =
                                restSpreads != null && k < restSpreads.length && restSpreads[k];
                        if (isSp) {
                            ctx.emitLine(
                                    "for (auto& _e : babble::bb_to_any_vec("
                                            + boxed
                                            + ", "
                                            + site
                                            + "u)) "
                                            + vecVar
                                            + ".push_back(std::move(_e));");
                        } else {
                            ctx.emitLine(vecVar + ".push_back(" + boxed + ");");
                        }
                    }
                } else {
                    for (int ai = p; ai < evalArgs.size(); ai++) {
                        String boxed =
                                fe.exprs.boxToAnyExpr(ctx, evalArgs.get(ai), ic.meta().line());
                        ctx.emitLine(vecVar + ".push_back(" + boxed + ");");
                    }
                }
                String built =
                        fe.calls.buildRestContainerFromVectorExpr(
                                ctx, vecVar, pt, false, ic.meta().line());
                ctx.emitLine(pt.cppName() + " " + staged + " = " + built + ";");
                callArgs.add(passByValOrConstRef ? staged : "std::move(" + staged + ")");
                continue;
            }
            int argIdx =
                    binding != null && p < binding.paramToArg().length
                            ? binding.paramToArg()[p]
                            : (p < evalArgs.size() ? p : -1);
            if (argIdx >= 0 && argIdx < evalArgs.size()) {
                CppVal cv = fe.exprs.coerce(ctx, evalArgs.get(argIdx), pt, ic.meta().line());
                if (passByValOrConstRef && fe.exprs.isPinnedArgExpr(cv)) {
                    callArgs.add(cv.expr());
                } else {
                    String staged = ctx.nextTemp("if_a");
                    ctx.emitLine(pt.cppName() + " " + staged + " = " + cv.expr() + ";");
                    callArgs.add(passByValOrConstRef ? staged : "std::move(" + staged + ")");
                }
            } else {
                missingMask |= (1L << p);
                if (passByValOrConstRef) {
                    callArgs.add(pt.defaultInitExpr());
                } else {
                    String staged = ctx.nextTemp("if_a");
                    ctx.emitLine(pt.cppName() + " " + staged + " = " + pt.defaultInitExpr() + ";");
                    callArgs.add("std::move(" + staged + ")");
                }
            }
        }
        if (slot.hasOptMask()) {
            callArgs.add("0x" + Long.toUnsignedString(missingMask, 16) + "ULL");
        }
        String rawCall =
                "babble::bb_itable_direct(g_itable_i"
                        + ii.ifaceId
                        + ", "
                        + hdrExpr
                        + ")->"
                        + slot.cppFieldName()
                        + "("
                        + String.join(", ", callArgs)
                        + ")";
        String wrapped = "babble::bcall<" + site + "u>([&]() { return " + rawCall + "; })";
        return new CppVal(wrapped, slot.returnType());
    }

    private static HirExpr unwrapBorrowedReceiver(HirExpr e) {
        HirExpr cur = e;
        while (true) {
            if (cur instanceof HirExpr.Narrow n) cur = n.operand();
            else if (cur instanceof HirExpr.TypeApply t) cur = t.inner();
            else if (cur instanceof HirExpr.Literally l) cur = l.body();
            else if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr())
                cur = b.statements().get(0);
            else return cur;
        }
    }

    String tryEmitBorrowedInterfaceReceiverHdr(EmitCtx ctx, HirExpr recvExpr, int site) {
        HirExpr cur = unwrapBorrowedReceiver(recvExpr);
        if (cur instanceof HirExpr.ThisRef tr && tr.var() == null) {
            if (ctx.thisExpr != null
                    && ctx.thisType instanceof CppType.HeapRef thr
                    && thr.isRawPointer()) {
                return "&(" + ctx.thisExpr + ")->hdr";
            }
            return null;
        }
        if (cur instanceof HirExpr.VarRead vr && vr.var() != null) {
            if (vr.var().mutable() || vr.var().cell()) return null;
            var slot = ctx.locals.get(vr.var().id());
            if (slot != null) {
                if (!slot.immutable()) return null;
                if (slot.borrowedAnyPtr()) {
                    String hTmp = ctx.nextTemp("if_h");
                    ctx.emitLine(
                            "const babble::BabbleHeader* "
                                    + hTmp
                                    + " = "
                                    + slot.cppName()
                                    + " ? &"
                                    + slot.cppName()
                                    + "->hdr : nullptr;");
                    ctx.emitLine(
                            "if (!"
                                    + hTmp
                                    + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                    + site
                                    + "u);");
                    return hTmp;
                }
                return emitBorrowedHdrFromPinnedRef(ctx, slot.cppName(), slot.type(), site);
            }
            if (ctx.envExpr != null && ctx.function != null) {
                for (HirVar cv : ctx.function.hir().capturedVars()) {
                    if (cv.id() == vr.var().id() && !cv.cell()) {
                        CppType capT = objects.resolveVarPayloadType(ctx.module, cv);
                        return emitBorrowedHdrFromPinnedRef(
                                ctx,
                                ctx.envExpr
                                        + "->"
                                        + CppClosureAndOverloadEmitter.envCaptureFieldName(cv),
                                capT,
                                site);
                    }
                }
            }
            return null;
        }
        if (cur instanceof HirExpr.ThisFieldGet fg && ctx.function != null) {
            ClassInfo ci =
                    members.resolveClass(
                            ctx, fg.classId(), null, fg.externalClassJvmName(), fg.receiver());
            FieldInfo fi =
                    ci != null
                            ? (fg.memberIndex() >= 0
                                    ? ci.fieldByMemberIdx.get(fg.memberIndex())
                                    : ci.fieldByName.get(fg.memberName()))
                            : null;
            if (ci == null || fi == null || fi.mutable() || ci.isPodRecord) return null;
            if (!(fi.type() instanceof CppType.AnyRef || fi.type() instanceof CppType.HeapRef)) {
                return null;
            }
            String ownerPtr = tryResolvePinnedOwnerStructPtr(ctx, fg.receiver(), ci, site);
            if (ownerPtr == null) return null;
            if (fi.needsDefFlag() && !fg.definitelyDefined()) {
                ctx.emitLine(
                        "if (!"
                                + ownerPtr
                                + "->"
                                + fi.cppName()
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(
                                        "Member used before definition: " + fi.name())
                                + ", "
                                + site
                                + "u);");
            }
            return emitBorrowedHdrFromPinnedRef(
                    ctx, ownerPtr + "->" + fi.cppName(), fi.type(), site);
        }
        return null;
    }

    private String tryResolvePinnedOwnerStructPtr(
            EmitCtx ctx, HirExpr ownerExpr, ClassInfo ci, int site) {
        HirExpr cur = ownerExpr == null ? null : unwrapBorrowedReceiver(ownerExpr);
        if (cur == null || cur instanceof HirExpr.ThisRef) {
            if (ctx.ownerClass == ci
                    && ctx.thisExpr != null
                    && ctx.thisType instanceof CppType.HeapRef thr
                    && thr.isRawPointer()) {
                return ctx.thisExpr;
            }
            return null;
        }
        if (cur instanceof HirExpr.VarRead vr && vr.var() != null) {
            var slot = ctx.locals.get(vr.var().id());
            if (slot == null
                    || !slot.immutable()
                    || !(slot.type() instanceof CppType.HeapRef shr)
                    || shr.runtimeTypeId() != ci.runtimeTypeId) {
                return null;
            }
            String ptrTmp = ctx.nextTemp("if_o");
            String raw = shr.isRawPointer() ? slot.cppName() : slot.cppName() + ".get()";
            ctx.emitLine("const " + ci.structName + "* " + ptrTmp + " = " + raw + ";");
            if (shr.nullable() || shr.isRawPointer()) {
                ctx.emitLine(
                        "if (!"
                                + ptrTmp
                                + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                + site
                                + "u);");
            }
            return ptrTmp;
        }
        return null;
    }

    private static String emitBorrowedHdrFromPinnedRef(
            EmitCtx ctx, String refExpr, CppType t, int site) {
        if (t instanceof CppType.AnyRef) {
            String hTmp = ctx.nextTemp("if_h");
            ctx.emitLine(
                    "const babble::BabbleHeader* "
                            + hTmp
                            + " = ("
                            + refExpr
                            + ").is_null() ? nullptr : &("
                            + refExpr
                            + ")->hdr;");
            ctx.emitLine(
                    "if (!"
                            + hTmp
                            + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                            + site
                            + "u);");
            return hTmp;
        }
        if (t instanceof CppType.HeapRef hr) {
            String hTmp = ctx.nextTemp("if_h");
            String init =
                    hr.isRawPointer()
                            ? "(" + refExpr + " ? &(" + refExpr + ")->hdr : nullptr)"
                            : "((" + refExpr + ").is_null() ? nullptr : &(" + refExpr + ")->hdr)";
            ctx.emitLine("const babble::BabbleHeader* " + hTmp + " = " + init + ";");
            if (hr.nullable() || hr.isRawPointer()) {
                ctx.emitLine(
                        "if (!"
                                + hTmp
                                + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                + site
                                + "u);");
            }
            return hTmp;
        }
        return null;
    }

    static void appendLocalPrologueDecl(EmitCtx ctx, CppFunctionEmitter.LocalSlot slot) {
        String pad = ctx.useTailLoop ? "        " : "    ";
        CppType t = slot.type();
        String cppName = slot.cppName();
        if (slot.isCell()) {
            ctx.prologue
                    .append(pad)
                    .append("babble::mut_shared_ptr<babble::BabbleCell<")
                    .append(t.cppName())
                    .append(">> ")
                    .append(cppName)
                    .append(" = babble::BabbleCell<")
                    .append(t.cppName())
                    .append(">::create(")
                    .append(t.defaultInitExpr())
                    .append(", false);\n");
        } else if (slot.borrowedAnyPtr()) {
            ctx.prologue
                    .append(pad)
                    .append("const babble::BabbleObj* ")
                    .append(cppName)
                    .append(" = nullptr;\n");
        } else {
            ctx.prologue
                    .append(pad)
                    .append(t.cppName())
                    .append(' ')
                    .append(cppName)
                    .append(" = ")
                    .append(t.defaultInitExpr())
                    .append(";\n");
        }
        if (slot.needsDefFlag()) {
            ctx.prologue.append(pad).append("bool ").append(cppName).append("_def = false;\n");
        }
    }

    static void emitBorrowedAnyLocalWrite(
            EmitCtx ctx, CppExprEmitter exprs, CppFunctionEmitter.LocalSlot slot, HirExpr rhsExpr) {
        HirExpr unw = unwrapSimpleBorrowExpr(rhsExpr);
        if (unw instanceof HirExpr.VarRead vr && vr.var() != null) {
            var src = ctx.locals.get(vr.var().id());
            if (src != null && src.borrowedAnyPtr()) {
                ctx.emitLine(slot.cppName() + " = " + src.cppName() + ";");
                return;
            }
        }
        CppVal val = exprs.eval(ctx, rhsExpr);
        String ptr =
                val.type() instanceof CppType.AnyRef
                        ? "(" + val.expr() + ").get()"
                        : (val.type() instanceof CppType.HeapRef hr
                                ? "reinterpret_cast<const babble::BabbleObj*>("
                                        + (hr.isRawPointer()
                                                ? val.expr()
                                                : "(" + val.expr() + ").get()")
                                        + ")"
                                : "nullptr");
        ctx.emitLine(slot.cppName() + " = " + ptr + ";");
    }

    static Set<Integer> collectBorrowedAnyLocalVars(
            org.babblelang.ir.hir.HirFunction fn,
            ClassInfo ownerClass,
            CppObjectModel objects,
            CppProgramLinker.ModuleEntry me,
            Set<Integer> singleWrites,
            boolean hasSelfTail) {
        if (hasSelfTail || fn.body() == null || singleWrites.isEmpty()) return Set.of();
        Set<Integer> pinned = new HashSet<>();
        for (org.babblelang.ir.hir.HirParam p : fn.params()) {
            if (p.var() != null
                    && !p.var().mutable()
                    && !p.var().cell()
                    && p.defaultValue() == null) {
                pinned.add(p.var().id());
            }
        }
        Set<Integer> cands = new HashSet<>();
        java.util.Map<Integer, HirExpr> candInits = new java.util.LinkedHashMap<>();
        collectPinnedDefStatements(
                fn.body(),
                ownerClass,
                objects,
                me,
                singleWrites,
                pinned,
                cands,
                candInits,
                fn.ownerClassId() >= 0);
        if (cands.isEmpty()) return Set.of();
        boolean changed = true;
        while (changed && !cands.isEmpty()) {
            changed = false;
            Set<Integer> allowedReads = new HashSet<>();
            countAllowedBorrowedAnyReads(fn.body(), objects, cands, candInits, allowedReads);
            Set<Integer> totalReads = new HashSet<>();
            Set<Integer> badReads = new HashSet<>();
            findDisallowedBorrowedAnyReads(
                    fn.body(), objects, cands, candInits, totalReads, badReads);
            if (!badReads.isEmpty()) {
                changed = cands.removeAll(badReads);
            }
            for (var it = cands.iterator(); it.hasNext(); ) {
                int id = it.next();
                if (!allowedReads.contains(id)) {
                    it.remove();
                    changed = true;
                }
            }
        }
        return cands;
    }

    private static HirExpr unwrapSimpleBorrowExpr(HirExpr e) {
        HirExpr cur = e;
        while (cur != null) {
            if (cur instanceof HirExpr.Narrow n) cur = n.operand();
            else if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr())
                cur = b.statements().get(0);
            else return cur;
        }
        return null;
    }

    private static void collectPinnedDefStatements(
            List<HirExpr> stmts,
            ClassInfo ownerClass,
            CppObjectModel objects,
            CppProgramLinker.ModuleEntry me,
            Set<Integer> singleWrites,
            Set<Integer> pinned,
            Set<Integer> cands,
            java.util.Map<Integer, HirExpr> candInits,
            boolean hasInstanceSelf) {
        if (stmts == null) return;
        for (HirExpr s : stmts) {
            scanPinnedDefsInExpr(
                    s,
                    true,
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
        }
    }

    private static void scanPinnedDefsInExpr(
            HirExpr expr,
            boolean isStmtPos,
            ClassInfo ownerClass,
            CppObjectModel objects,
            CppProgramLinker.ModuleEntry me,
            Set<Integer> singleWrites,
            Set<Integer> pinned,
            Set<Integer> cands,
            java.util.Map<Integer, HirExpr> candInits,
            boolean hasInstanceSelf) {
        if (expr == null) return;
        if (isStmtPos
                && expr instanceof HirExpr.Def d
                && d.var() != null
                && d.value() != null
                && (d.target() == null
                        || (d.target().kind() != LoweringTargets.DefKind.REQUIRED
                                && d.target().kind() != LoweringTargets.DefKind.STATIC
                                && d.target().kind() != LoweringTargets.DefKind.MEMBER))) {
            HirVar v = d.var();
            if (!v.mutable()
                    && !v.cell()
                    && !v.capturedByValue()
                    && (!v.mayBeUndefined() || v.definitelyDefined())
                    && singleWrites.contains(v.id())
                    && isPinnedImmutableBorrowExpr(
                            d.value(), ownerClass, objects, me, pinned, hasInstanceSelf)) {
                pinned.add(v.id());
                cands.add(v.id());
                candInits.put(v.id(), d.value());
            }
        }
        if (expr instanceof HirExpr.Block b) {
            List<HirExpr> bs = b.statements();
            for (int i = 0; i < bs.size(); i++) {
                boolean childStmt = isStmtPos || i + 1 < bs.size();
                scanPinnedDefsInExpr(
                        bs.get(i),
                        childStmt,
                        ownerClass,
                        objects,
                        me,
                        singleWrites,
                        pinned,
                        cands,
                        candInits,
                        hasInstanceSelf);
            }
            return;
        }
        if (expr instanceof HirExpr.For f) {
            scanPinnedDefsInExpr(
                    f.iterable(),
                    false,
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            collectPinnedDefStatements(
                    f.body(),
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            return;
        }
        if (expr instanceof HirExpr.While w) {
            scanPinnedDefsInExpr(
                    w.cond(),
                    false,
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            scanPinnedDefsInExpr(
                    w.body(),
                    true,
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            return;
        }
        if (expr instanceof HirExpr.Try t) {
            collectPinnedDefStatements(
                    t.tryBody(),
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            for (var c : t.catches())
                collectPinnedDefStatements(
                        c.body(),
                        ownerClass,
                        objects,
                        me,
                        singleWrites,
                        pinned,
                        cands,
                        candInits,
                        hasInstanceSelf);
            collectPinnedDefStatements(
                    t.finallyBody(),
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            return;
        }
        if (expr instanceof HirExpr.If i) {
            scanPinnedDefsInExpr(
                    i.cond(),
                    false,
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            scanPinnedDefsInExpr(
                    i.thenBranch(),
                    isStmtPos,
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            scanPinnedDefsInExpr(
                    i.elseBranch(),
                    isStmtPos,
                    ownerClass,
                    objects,
                    me,
                    singleWrites,
                    pinned,
                    cands,
                    candInits,
                    hasInstanceSelf);
            return;
        }
        org.babblelang.opt.HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanPinnedDefsInExpr(
                            child,
                            false,
                            ownerClass,
                            objects,
                            me,
                            singleWrites,
                            pinned,
                            cands,
                            candInits,
                            hasInstanceSelf);
                    return child;
                });
    }

    private static boolean isPinnedImmutableBorrowExpr(
            HirExpr expr,
            ClassInfo ownerClass,
            CppObjectModel objects,
            CppProgramLinker.ModuleEntry me,
            Set<Integer> pinned,
            boolean hasInstanceSelf) {
        HirExpr cur = unwrapSimpleBorrowExpr(expr);
        if (cur instanceof HirExpr.VarRead vr && vr.var() != null) {
            return pinned.contains(vr.var().id());
        }
        if (cur instanceof HirExpr.ThisFieldGet fg) {
            ClassInfo ci =
                    fg.classId() >= 0
                            ? objects.classInModule(me.index, fg.classId())
                            : (fg.externalClassJvmName() != null
                                    ? objects.classByJvmName(fg.externalClassJvmName())
                                    : ownerClass);
            if (ci == null || ci.isPodRecord) return false;
            FieldInfo fi =
                    fg.memberIndex() >= 0
                            ? ci.fieldByMemberIdx.get(fg.memberIndex())
                            : ci.fieldByName.get(fg.memberName());
            if (fi == null || fi.mutable() || (fi.needsDefFlag() && !fg.definitelyDefined()))
                return false;
            HirExpr recv = unwrapSimpleBorrowExpr(fg.receiver());
            if (recv == null) {
                return hasInstanceSelf && ownerClass == ci;
            }
            if (recv instanceof HirExpr.ThisRef tr) {
                return hasInstanceSelf
                        && ownerClass == ci
                        && (tr.var() == null || !tr.var().cell());
            }
            if (recv instanceof HirExpr.VarRead rvr && rvr.var() != null) {
                return pinned.contains(rvr.var().id())
                        || (hasInstanceSelf
                                && ownerClass == ci
                                && !rvr.var().cell()
                                && (rvr.var().kind()
                                                == org.babblelang.analysis.model.VariableKind.THIS
                                        || "this".equals(rvr.var().name())));
            }
        }
        return false;
    }

    private static void countAllowedBorrowedAnyReads(
            List<HirExpr> list,
            CppObjectModel objects,
            Set<Integer> cands,
            java.util.Map<Integer, HirExpr> candInits,
            Set<Integer> allowed) {
        if (list == null) return;
        for (HirExpr e : list) scanAllowedReads(e, objects, cands, candInits, allowed);
    }

    private static void scanAllowedReads(
            HirExpr e,
            CppObjectModel objects,
            Set<Integer> cands,
            java.util.Map<Integer, HirExpr> candInits,
            Set<Integer> allowed) {
        if (e == null) return;
        if (e instanceof HirExpr.InterfaceCall ic
                && objects.ifaceByTypeId(ic.interfaceTypeId()) != null) {
            HirExpr r = unwrapSimpleBorrowExpr(ic.receiver());
            if (r instanceof HirExpr.VarRead vr
                    && vr.var() != null
                    && cands.contains(vr.var().id())) {
                allowed.add(vr.var().id());
            }
        } else if (e instanceof HirExpr.DynamicSelect ds
                && !ds.safe()
                && CppInterfacePropertySupport.resolveDynamicSelectInterface(objects, ds) != null) {
            HirExpr r = unwrapSimpleBorrowExpr(ds.receiver());
            if (r instanceof HirExpr.VarRead vr
                    && vr.var() != null
                    && cands.contains(vr.var().id())) {
                allowed.add(vr.var().id());
            }
        } else if (e instanceof HirExpr.Def d
                && d.var() != null
                && cands.contains(d.var().id())
                && candInits.get(d.var().id()) == d.value()) {
            HirExpr r = unwrapSimpleBorrowExpr(d.value());
            if (r instanceof HirExpr.VarRead vr
                    && vr.var() != null
                    && cands.contains(vr.var().id())) {
                allowed.add(vr.var().id());
            }
        }
        org.babblelang.opt.HirRewriter.rewriteChildren(
                e,
                child -> {
                    scanAllowedReads(child, objects, cands, candInits, allowed);
                    return child;
                });
    }

    private static void findDisallowedBorrowedAnyReads(
            List<HirExpr> list,
            CppObjectModel objects,
            Set<Integer> cands,
            java.util.Map<Integer, HirExpr> candInits,
            Set<Integer> total,
            Set<Integer> bad) {
        if (list == null) return;
        for (HirExpr e : list) scanDisallowedReads(e, false, objects, cands, candInits, total, bad);
    }

    private static void scanDisallowedReads(
            HirExpr e,
            boolean okSlot,
            CppObjectModel objects,
            Set<Integer> cands,
            java.util.Map<Integer, HirExpr> candInits,
            Set<Integer> total,
            Set<Integer> bad) {
        if (e == null) return;
        if (e instanceof HirExpr.VarRead vr && vr.var() != null && cands.contains(vr.var().id())) {
            total.add(vr.var().id());
            if (!okSlot) bad.add(vr.var().id());
            return;
        }
        if (okSlot
                && (e instanceof HirExpr.Narrow
                        || (e instanceof HirExpr.Block b && b.isTransparentSingleExpr()))) {
            org.babblelang.opt.HirRewriter.rewriteChildren(
                    e,
                    child -> {
                        scanDisallowedReads(child, true, objects, cands, candInits, total, bad);
                        return child;
                    });
            return;
        }
        if (e instanceof HirExpr.InterfaceCall ic
                && objects.ifaceByTypeId(ic.interfaceTypeId()) != null) {
            scanDisallowedReads(ic.receiver(), true, objects, cands, candInits, total, bad);
            for (HirExpr a : ic.args()) {
                scanDisallowedReads(a, false, objects, cands, candInits, total, bad);
            }
            return;
        }
        if (e instanceof HirExpr.DynamicSelect ds
                && !ds.safe()
                && CppInterfacePropertySupport.resolveDynamicSelectInterface(objects, ds) != null) {
            scanDisallowedReads(ds.receiver(), true, objects, cands, candInits, total, bad);
            return;
        }
        if (e instanceof HirExpr.Def d
                && d.var() != null
                && cands.contains(d.var().id())
                && candInits.get(d.var().id()) == d.value()) {
            scanDisallowedReads(d.value(), true, objects, cands, candInits, total, bad);
            return;
        }
        org.babblelang.opt.HirRewriter.rewriteChildren(
                e,
                child -> {
                    scanDisallowedReads(child, false, objects, cands, candInits, total, bad);
                    return child;
                });
    }
}
