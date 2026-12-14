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
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;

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
}
