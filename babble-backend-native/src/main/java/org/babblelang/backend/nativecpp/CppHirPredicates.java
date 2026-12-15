package org.babblelang.backend.nativecpp;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirCaptureFreeAnalysis;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Pure static HIR structural predicates for tail-call lowering, method temporal dead zones, and
 * single-evaluation top-level class/interface detection ({@code BIP050-I2}, {@code BIP050-I3}).
 */
final class CppHirPredicates {
    private CppHirPredicates() {}

    static boolean containsNonTrivialDef(CppObjectModel objects, List<HirExpr> list) {
        for (HirExpr e : list) {
            if (containsNonTrivialDefExpr(objects, e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsNonTrivialDefExpr(CppObjectModel objects, HirExpr e) {
        if (e == null) return false;
        if (e.meta() != null) {
            CppType et = CppTypes.fromMeta(e.meta(), objects);
            if (!et.isTriviallyDestructible()) {
                return true;
            }
        }
        return switch (e) {
            case HirExpr.Def d -> {
                if (d.var() != null && d.var().cell()) yield true;
                if (d.value() != null) {
                    CppType dt = CppTypes.fromExpr(d.value(), objects);
                    if (!dt.isTriviallyDestructible()) yield true;
                }
                yield containsNonTrivialDefExpr(objects, d.value());
            }
            case HirExpr.Binary b -> {
                if (b.meta() != null && b.meta().stringType()) yield true;
                yield containsNonTrivialDefExpr(objects, b.left())
                        || containsNonTrivialDefExpr(objects, b.right());
            }
            case HirExpr.Block b -> containsNonTrivialDef(objects, b.statements());
            case HirExpr.If i ->
                    containsNonTrivialDefExpr(objects, i.cond())
                            || containsNonTrivialDefExpr(objects, i.thenBranch())
                            || containsNonTrivialDefExpr(objects, i.elseBranch());
            case HirExpr.While w ->
                    containsNonTrivialDefExpr(objects, w.cond())
                            || containsNonTrivialDefExpr(objects, w.body());
            case HirExpr.For f ->
                    f.countedRange() == null || containsNonTrivialDef(objects, f.body());
            case HirExpr.Match m -> {
                if (!CppTypes.fromExpr(m.scrutinee(), objects).isTriviallyDestructible())
                    yield true;
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (containsNonTrivialDefExpr(objects, arm.body())) yield true;
                }
                yield m.elseArm() != null && containsNonTrivialDefExpr(objects, m.elseArm().body());
            }
            case HirExpr.ArrayCreate ignored -> true;
            case HirExpr.CoreCollectionCall ignored -> true;
            case HirExpr.Range ignored -> true;
            case HirExpr.MakeOverloadSet ignored -> true;
            case HirExpr.DirectNew ignored -> true;
            case HirExpr.DirectBabbleCall c -> containsNonTrivialDef(objects, c.args());
            case HirExpr.DirectThisMethodCall c ->
                    containsNonTrivialDefExpr(objects, c.receiver())
                            || c.args().stream()
                                    .anyMatch(a -> containsNonTrivialDefExpr(objects, a.value()));
            case HirExpr.DirectStaticMethodCall c ->
                    containsNonTrivialDefExpr(objects, c.receiver())
                            || containsNonTrivialDef(objects, c.args());
            case HirExpr.InterfaceCall c ->
                    containsNonTrivialDefExpr(objects, c.receiver())
                            || containsNonTrivialDef(objects, c.args());
            case HirExpr.SuperCall c ->
                    c.args().stream().anyMatch(a -> containsNonTrivialDefExpr(objects, a.value()));
            case HirExpr.SafeCall c ->
                    containsNonTrivialDefExpr(objects, c.receiver())
                            || c.args().stream()
                                    .anyMatch(a -> containsNonTrivialDefExpr(objects, a.value()));
            case HirExpr.CoreMethodCall c ->
                    containsNonTrivialDefExpr(objects, c.receiver())
                            || containsNonTrivialDef(objects, c.args());
            case HirExpr.JavaMethodCall c ->
                    containsNonTrivialDefExpr(objects, c.receiver())
                            || containsNonTrivialDef(objects, c.args());
            case HirExpr.SelfRecurseCall c -> containsNonTrivialDef(objects, c.args());
            case HirExpr.SelfTailCall c ->
                    c.args().stream().anyMatch(a -> containsNonTrivialDefExpr(objects, a.value()));
            case HirExpr.DynamicCall c ->
                    containsNonTrivialDefExpr(objects, c.callee())
                            || c.args().stream()
                                    .anyMatch(a -> containsNonTrivialDefExpr(objects, a.value()));
            case HirExpr.Unary u -> containsNonTrivialDefExpr(objects, u.operand());
            case HirExpr.Logic l ->
                    containsNonTrivialDefExpr(objects, l.left())
                            || containsNonTrivialDefExpr(objects, l.right());
            case HirExpr.Convert cv -> containsNonTrivialDefExpr(objects, cv.operand());
            case HirExpr.ProvenConvert pv -> containsNonTrivialDefExpr(objects, pv.operand());
            case HirExpr.Widen w -> containsNonTrivialDefExpr(objects, w.operand());
            case HirExpr.Narrow n -> containsNonTrivialDefExpr(objects, n.operand());
            case HirExpr.NonNull n -> containsNonTrivialDefExpr(objects, n.operand());
            case HirExpr.Return r -> containsNonTrivialDefExpr(objects, r.value());
            case HirExpr.Throw ignored -> true;
            case HirExpr.Parallel ignored -> true;
            case HirExpr.Literally l -> containsNonTrivialDefExpr(objects, l.body());
            default -> false;
        };
    }

    static boolean containsSelfTailCall(List<HirExpr> list) {
        for (HirExpr e : list) {
            if (containsSelfTailCallExpr(e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsSelfTailCallExpr(HirExpr e) {
        if (e == null) return false;
        return switch (e) {
            case HirExpr.SelfTailCall ignored -> true;
            case HirExpr.Return r -> containsSelfTailCallExpr(r.value());
            case HirExpr.Block b -> containsSelfTailCall(b.statements());
            case HirExpr.If i ->
                    containsSelfTailCallExpr(i.thenBranch())
                            || containsSelfTailCallExpr(i.elseBranch());
            case HirExpr.While w -> containsSelfTailCallExpr(w.body());
            case HirExpr.For f -> containsSelfTailCall(f.body());
            case HirExpr.Match m -> {
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (containsSelfTailCallExpr(arm.body())) yield true;
                }
                yield m.elseArm() != null && containsSelfTailCallExpr(m.elseArm().body());
            }
            case HirExpr.Try t ->
                    containsSelfTailCall(t.tryBody())
                            || t.catches().stream().anyMatch(c -> containsSelfTailCall(c.body()))
                            || containsSelfTailCall(t.finallyBody());
            case HirExpr.Literally l -> containsSelfTailCallExpr(l.body());
            default -> false;
        };
    }

    static boolean hasDirectNamespaceDef(List<HirExpr> stmts) {
        for (HirExpr s : stmts) {
            if (s instanceof HirExpr.Def d && d.var() == null) {
                return true;
            }
        }
        return false;
    }

    static boolean containsTry(List<HirExpr> list) {
        for (HirExpr e : list) {
            if (containsTryExpr(e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTryExpr(HirExpr e) {
        if (e == null) return false;
        return switch (e) {
            case HirExpr.Try ignored -> true;
            case HirExpr.Block b -> containsTry(b.statements());
            case HirExpr.If i ->
                    containsTryExpr(i.cond())
                            || containsTryExpr(i.thenBranch())
                            || containsTryExpr(i.elseBranch());
            case HirExpr.While w -> containsTryExpr(w.cond()) || containsTryExpr(w.body());
            case HirExpr.For f -> containsTry(f.body());
            case HirExpr.Match m -> {
                if (containsTryExpr(m.scrutinee())) yield true;
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (containsTryExpr(arm.guard()) || containsTryExpr(arm.body())) yield true;
                }
                yield m.elseArm() != null && containsTryExpr(m.elseArm().body());
            }
            case HirExpr.Def d -> containsTryExpr(d.value());
            case HirExpr.Literally l -> containsTryExpr(l.body());
            default -> false;
        };
    }

    static Set<Integer> evaluatedOnceClassIds(HirModule hir) {
        Set<Integer> once = new HashSet<>();
        for (HirExpr stmt : hir.topLevelStatements()) {
            HirExpr v = stmt instanceof HirExpr.Def d ? d.value() : stmt;
            while (v instanceof HirExpr.TypeApply ta) {
                v = ta.inner();
            }
            if (v instanceof HirExpr.ClassExpr ce) {
                once.add(ce.classId());
            }
        }
        return once;
    }

    static Set<Integer> evaluatedOnceIfaceIds(HirModule hir) {
        Set<Integer> once = new HashSet<>();
        for (HirExpr stmt : hir.topLevelStatements()) {
            HirExpr v = stmt instanceof HirExpr.Def d ? d.value() : stmt;
            while (v instanceof HirExpr.TypeApply ta) {
                v = ta.inner();
            }
            if (v instanceof HirExpr.InterfaceExpr ie) {
                once.add(ie.interfaceId());
            }
        }
        return once;
    }

    static Map<Integer, Integer> methodTdzOrdinals(HirClass hc) {
        if (hc.shape().isValue()) {
            return Map.of();
        }
        Map<Integer, Integer> ordinals = new LinkedHashMap<>();
        boolean reaching = false;
        boolean needed = false;
        for (HirExpr stmt : hc.body()) {
            if (isCompiledMethodDef(hc, stmt)) {
                ordinals.put(((HirExpr.Def) stmt).target().index(), ordinals.size() + 1);
                needed |= reaching;
            } else if (!reaching
                    && (stmtEscapesThisOutsideFields(stmt, hc.id())
                            || readsMethodMember(stmt, hc))) {
                reaching = true;
            }
        }
        return needed ? ordinals : Map.of();
    }

    static boolean isCompiledMethodDef(HirClass hc, HirExpr stmt) {
        if (!(stmt instanceof HirExpr.Def d)
                || d.target() == null
                || d.target().kind() != LoweringTargets.DefKind.MEMBER) {
            return false;
        }
        int idx = d.target().index();
        if (idx < 0 || idx >= hc.shape().memberCount() || !hc.shape().isMethod(idx)) {
            return false;
        }
        String mname = hc.shape().member(idx);
        List<Integer> ovIds = hc.overloadMethodFunctionIds().get(mname);
        return hc.methodFunctionIds().containsKey(mname)
                || (ovIds != null && !ovIds.isEmpty() && ovIds.stream().allMatch(id -> id >= 0));
    }

    private static boolean readsMethodMember(HirExpr expr, HirClass hc) {
        if (expr == null) return false;
        if (expr instanceof HirExpr.ThisFieldGet g
                && g.classId() == hc.id()
                && g.memberIndex() >= 0
                && g.memberIndex() < hc.shape().memberCount()
                && hc.shape().isMethod(g.memberIndex())) {
            return true;
        }
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    if (!found[0] && readsMethodMember(child, hc)) {
                        found[0] = true;
                    }
                    return child;
                });
        return found[0];
    }

    private static boolean stmtEscapesThisOutsideFields(HirExpr expr, int classId) {
        if (expr == null) return false;
        switch (expr) {
            case HirExpr.ThisRef t -> {
                return t.enclosingClassId() == classId || t.enclosingClassId() < 0;
            }
            case HirExpr.VarRead v -> {
                return v.var() != null
                        && (v.var().kind() == VariableKind.THIS || "this".equals(v.var().name()));
            }
            case HirExpr.ThisFieldInit a -> {
                return stmtEscapesThisOutsideFields(a.value(), classId);
            }
            case HirExpr.ThisFieldGet g -> {
                if (g.receiver() instanceof HirExpr.ThisRef t
                        && (t.enclosingClassId() == classId || t.enclosingClassId() < 0)
                        && g.classId() == classId
                        && g.memberIndex() >= 0) {
                    return false;
                }
                return stmtEscapesThisOutsideFields(g.receiver(), classId);
            }
            case HirExpr.ThisFieldAssign a -> {
                if (a.receiver() instanceof HirExpr.ThisRef t
                        && (t.enclosingClassId() == classId || t.enclosingClassId() < 0)
                        && a.classId() == classId
                        && a.memberIndex() >= 0) {
                    return stmtEscapesThisOutsideFields(a.value(), classId);
                }
                return stmtEscapesThisOutsideFields(a.receiver(), classId)
                        || stmtEscapesThisOutsideFields(a.value(), classId);
            }
            case HirExpr.FunctionRef ignored -> {
                return true;
            }
            default -> {}
        }
        boolean[] escaped = {false};
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    if (!escaped[0] && stmtEscapesThisOutsideFields(child, classId)) {
                        escaped[0] = true;
                    }
                    return child;
                });
        return escaped[0];
    }

    static void collectStaticFnIds(List<HirExpr> exprs, Set<Integer> out) {
        if (exprs == null) return;
        for (HirExpr e : exprs) {
            collectStaticFnIdsFromExpr(e, out);
        }
    }

    private static void collectStaticFnIdsFromExpr(HirExpr e, Set<Integer> out) {
        if (e == null) return;
        switch (e) {
            case HirExpr.FunctionRef fr -> out.add(fr.functionId());
            case HirExpr.Def d -> collectStaticFnIdsFromExpr(d.value(), out);
            case HirExpr.Block b -> collectStaticFnIds(b.statements(), out);
            case HirExpr.If i -> {
                collectStaticFnIdsFromExpr(i.cond(), out);
                collectStaticFnIdsFromExpr(i.thenBranch(), out);
                collectStaticFnIdsFromExpr(i.elseBranch(), out);
            }
            case HirExpr.MakeOverloadSet mos -> collectStaticFnIds(mos.operands(), out);
            default -> {}
        }
    }

    static String computeFrameSymbol(
            String displayName,
            org.babblelang.ir.hir.HirFunction fn,
            String resolvedName,
            String ownerDisplay,
            String staticOwnerDisplay) {
        if (ownerDisplay != null && fn.memberName() != null && !fn.memberName().isEmpty()) {
            return ownerDisplay + "." + fn.memberName();
        }
        if (staticOwnerDisplay != null && fn.name() != null && !fn.name().isEmpty()) {
            return staticOwnerDisplay + "." + fn.name();
        }
        if (resolvedName != null && !resolvedName.isEmpty()) {
            return resolvedName;
        }
        if (fn.jvmMethodName() != null && fn.jvmMethodName().startsWith("lambda$")) {
            String rest = fn.jvmMethodName().substring("lambda$".length());
            int lastDollar = rest.lastIndexOf('$');
            String enc = lastDollar > 0 ? rest.substring(0, lastDollar) : "";
            if (!enc.isEmpty()) {
                return enc + ".<fn>";
            }
        } else if (fn.jvmMethodName() != null && fn.jvmMethodName().contains("$fn$")) {
            return fn.jvmMethodName().substring(0, fn.jvmMethodName().indexOf("$fn$")) + ".<fn>";
        }
        if (fn.line() > 0) {
            return "<fn at " + displayName + ":" + fn.line() + ">";
        }
        return "<fn>";
    }

    static int computeJavaIfaceMask(
            CppObjectModel.ClassInfo ci, CppProgramLinker.FunctionEntry customCmp) {
        int mask = 0;
        if (ci.hir.isEnum() || (customCmp != null && customCmp.hir().params().size() == 1)) {
            mask |= 16; // kComparable
        }
        for (String j : ci.hir.implementedJvmInterfaces()) {
            mask |= javaIfaceBit(j);
        }
        for (CppObjectModel.IfaceInfo ii : ci.implementedIfaces) {
            for (String j : ii.hir.extendedJvmInterfaces()) {
                mask |= javaIfaceBit(j);
            }
        }
        return mask;
    }

    private static int javaIfaceBit(String j) {
        return switch (j.replace('.', '/')) {
            case "java/lang/Iterable" -> 1;
            case "java/util/Iterator" -> 2;
            case "java/lang/CharSequence" -> 4;
            case "java/lang/Appendable" -> 8;
            case "java/lang/Comparable" -> 16;
            case "java/lang/Runnable" -> 32;
            default -> 0;
        };
    }

    static boolean containsNullableReturn(HirExpr e) {
        return containsNullableReturn(e, CppTypes.TypeResolver.NONE);
    }

    static boolean containsNullableReturn(HirExpr e, CppTypes.TypeResolver resolver) {
        if (e == null) return false;
        return switch (e) {
            case HirExpr.Return r ->
                    r.value() == null || !CppTypes.exprGuaranteesNonNull(r.value(), resolver);
            case HirExpr.Block b ->
                    b.statements().stream().anyMatch(s -> containsNullableReturn(s, resolver));
            case HirExpr.If i ->
                    containsNullableReturn(i.cond(), resolver)
                            || containsNullableReturn(i.thenBranch(), resolver)
                            || containsNullableReturn(i.elseBranch(), resolver);
            case HirExpr.While w ->
                    containsNullableReturn(w.cond(), resolver)
                            || containsNullableReturn(w.body(), resolver);
            case HirExpr.For f ->
                    f.body().stream().anyMatch(s -> containsNullableReturn(s, resolver));
            case HirExpr.Try t ->
                    t.tryBody().stream().anyMatch(s -> containsNullableReturn(s, resolver))
                            || t.catches().stream()
                                    .anyMatch(c ->
                                            c.body().stream()
                                                    .anyMatch(s ->
                                                            containsNullableReturn(s, resolver)))
                            || t.finallyBody().stream()
                                    .anyMatch(s -> containsNullableReturn(s, resolver));
            case HirExpr.Match m ->
                    m.arms().stream().anyMatch(a -> containsNullableReturn(a.body(), resolver))
                            || (m.elseArm() != null
                                    && containsNullableReturn(m.elseArm().body(), resolver));
            case HirExpr.Literally l -> containsNullableReturn(l.body(), resolver);
            default -> false;
        };
    }

    static void collectExplicitReturnTypes(
            HirExpr e, CppTypes.TypeResolver resolver, List<CppType> out) {
        if (e == null) return;
        switch (e) {
            case HirExpr.Return r -> {
                if (r.value() != null) {
                    CppType rt = CppTypes.fromExpr(r.value(), resolver);
                    if (!(rt instanceof CppType.UnitType) && !(rt instanceof CppType.Unsupported)) {
                        out.add(rt);
                    }
                }
            }
            case HirExpr.Block b ->
                    b.statements().forEach(s -> collectExplicitReturnTypes(s, resolver, out));
            case HirExpr.If i -> {
                collectExplicitReturnTypes(i.thenBranch(), resolver, out);
                collectExplicitReturnTypes(i.elseBranch(), resolver, out);
            }
            case HirExpr.While w -> collectExplicitReturnTypes(w.body(), resolver, out);
            case HirExpr.For f ->
                    f.body().forEach(s -> collectExplicitReturnTypes(s, resolver, out));
            case HirExpr.Try t -> {
                t.tryBody().forEach(s -> collectExplicitReturnTypes(s, resolver, out));
                t.catches()
                        .forEach(c ->
                                c.body()
                                        .forEach(
                                                s -> collectExplicitReturnTypes(s, resolver, out)));
                t.finallyBody().forEach(s -> collectExplicitReturnTypes(s, resolver, out));
            }
            case HirExpr.Match m -> {
                m.arms().forEach(a -> collectExplicitReturnTypes(a.body(), resolver, out));
                if (m.elseArm() != null) {
                    collectExplicitReturnTypes(m.elseArm().body(), resolver, out);
                }
            }
            case HirExpr.Literally l -> collectExplicitReturnTypes(l.body(), resolver, out);
            default -> {}
        }
    }

    static CppType unifyVarRepresentations(CppType a, CppType b, CppTypes.TypeResolver objects) {
        if (a.equals(b)) return a;
        if (a instanceof CppType.UnitType) return CppTypes.makeNullable(b, objects);
        if (b instanceof CppType.UnitType) return CppTypes.makeNullable(a, objects);
        if (a instanceof CppType.AnyRef || b instanceof CppType.AnyRef) return CppTypes.ANY;
        if (a instanceof CppType.Scalar sA && b instanceof CppType.OptScalar oB) {
            return sA.kind() == oB.kind() ? oB : CppTypes.ANY;
        }
        if (a instanceof CppType.OptScalar oA && b instanceof CppType.Scalar sB) {
            return oA.kind() == sB.kind() ? oA : CppTypes.ANY;
        }
        if (a instanceof CppType.Str sA && b instanceof CppType.Str sB) {
            return (sA.nullable() || sB.nullable()) ? CppTypes.STR_NULLABLE : CppTypes.STR;
        }
        if (a instanceof CppType.Exc eA && b instanceof CppType.Exc eB) {
            return new CppType.Exc(eA.nullable() || eB.nullable());
        }
        if (a instanceof CppType.PodRecord pA && b instanceof CppType.OptPod oB) {
            return pA.podStructName().equals(oB.pod().podStructName()) ? oB : CppTypes.ANY;
        }
        if (a instanceof CppType.OptPod oA && b instanceof CppType.PodRecord pB) {
            return oA.pod().podStructName().equals(pB.podStructName()) ? oA : CppTypes.ANY;
        }
        if (a instanceof CppType.OptPod oA && b instanceof CppType.HeapRef hB) {
            return oA.pod().boxStructName().equals(hB.structName())
                    ? hB.asNullable(true)
                    : CppTypes.ANY;
        }
        if (a instanceof CppType.HeapRef hA && b instanceof CppType.OptPod oB) {
            return hA.structName().equals(oB.pod().boxStructName())
                    ? hA.asNullable(true)
                    : CppTypes.ANY;
        }
        if (a instanceof CppType.PodRecord pA && b instanceof CppType.HeapRef hB) {
            return pA.boxStructName().equals(hB.structName()) ? hB.asNullable(true) : CppTypes.ANY;
        }
        if (a instanceof CppType.HeapRef hA && b instanceof CppType.PodRecord pB) {
            return hA.structName().equals(pB.boxStructName()) ? hA.asNullable(true) : CppTypes.ANY;
        }
        if (a instanceof CppType.HeapRef hA && b instanceof CppType.HeapRef hB) {
            if (hA.structName().equals(hB.structName())
                    && hA.arrayElemKind() == hB.arrayElemKind()
                    && java.util.Objects.equals(hA.podArrayElem(), hB.podArrayElem())) {
                org.babblelang.analysis.model.Capability jc =
                        org.babblelang.analysis.model.Capability.join(hA.cap(), hB.cap());
                if (jc.isUnique()) {
                    jc =
                            jc.isConst()
                                    ? org.babblelang.analysis.model.Capability.CONST_SHARED
                                    : org.babblelang.analysis.model.Capability.MUT_SHARED;
                }
                CppTypes.BorrowFlavor jb =
                        (jc.isBorrowed()
                                        && !(hA.copyableValue()
                                                && hA.borrow() == CppTypes.BorrowFlavor.NONE
                                                && hB.borrow() == CppTypes.BorrowFlavor.NONE))
                                ? CppTypes.BorrowFlavor.LOAN
                                : CppTypes.BorrowFlavor.NONE;
                return hA.withCapAndBorrow(jc, jb).asNullable(hA.nullable() || hB.nullable());
            }
        }
        return CppTypes.ANY;
    }

    static Set<Integer> computeCxxNothrowFunctionIds(
            org.babblelang.ir.hir.HirModule hir, Set<String> moduleGlobals) {
        Set<Integer> safe = new java.util.HashSet<>();
        for (org.babblelang.ir.hir.HirFunction fn : hir.functions().values()) {
            if (fn.effects().isNothrow() && !fnHasDirectRuntimeThrow(fn, moduleGlobals)) {
                safe.add(fn.id());
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            var it = safe.iterator();
            while (it.hasNext()) {
                int id = it.next();
                org.babblelang.ir.hir.HirFunction fn = hir.functions().get(id);
                if (fn != null && fnCallsNonSafeBabbleFn(fn, safe)) {
                    it.remove();
                    changed = true;
                }
            }
        }
        return safe;
    }

    private static boolean fnHasDirectRuntimeThrow(
            org.babblelang.ir.hir.HirFunction fn, Set<String> moduleGlobals) {
        for (var cv : fn.capturedVars()) {
            if (cv.cell() && !cv.definitelyDefined()) {
                return true;
            }
        }
        for (var p : fn.params()) {
            if (p.defaultValue() != null && exprMayThrowTdz(p.defaultValue(), moduleGlobals)) {
                return true;
            }
        }
        for (HirExpr s : fn.body()) {
            if (exprMayThrowTdz(s, moduleGlobals)) return true;
        }
        return false;
    }

    private static boolean exprMayThrowTdz(HirExpr expr, Set<String> moduleGlobals) {
        if (expr == null) return false;
        switch (expr) {
            case HirExpr.DirectStaticMethodCall ignored -> {
                return true;
            }
            case HirExpr.DirectThisMethodCall ignored -> {
                return true;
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
                if (moduleGlobals.contains(nr.name()) && !nr.definitelyDefined()) return true;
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
                if (!fg.definitelyDefined()) return true;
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
                    if (!hit[0] && exprMayThrowTdz(child, moduleGlobals)) hit[0] = true;
                    return child;
                });
        return hit[0];
    }

    private static boolean fnCallsNonSafeBabbleFn(
            org.babblelang.ir.hir.HirFunction fn, Set<Integer> safe) {
        for (var p : fn.params()) {
            if (p.defaultValue() != null && exprCallsNonSafe(p.defaultValue(), safe)) return true;
        }
        for (HirExpr s : fn.body()) {
            if (exprCallsNonSafe(s, safe)) return true;
        }
        return false;
    }

    private static boolean exprCallsNonSafe(HirExpr expr, Set<Integer> safe) {
        if (expr == null) return false;
        if (expr instanceof HirExpr.DirectBabbleCall dbc
                && !safe.contains(dbc.targetFunctionId())) {
            return true;
        }
        boolean[] hit = {false};
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    if (!hit[0] && exprCallsNonSafe(child, safe)) hit[0] = true;
                    return child;
                });
        return hit[0];
    }

    /**
     * Computes {@code BABBLE_RESTRICT} eligibility flags ({@code [0]} = {@code _self}, {@code [1 +
     * i]} = parameter {@code i}) for raw-pointer parameters proven alias-free ({@code BIP050-I4}).
     *
     * <p>In Babble's {@code BIP044} hierarchy, concrete classes and typed primitive arrays have no
     * class-to-class subtyping. A concrete raw-pointer parameter {@code S*} cannot alias any other
     * root when (1) the function has no closure {@code _env}, self-tail loop, or {@code _opt_mask}
     * holder rebinding, (2) the parameter binding is never reassigned, (3) no other parameter or
     * {@code _self} can hold {@code S} (or erased {@code BabbleObj}/{@code BabbleHeader}), and (4)
     * the function body is local-only (does not touch module globals or invoke external functions
     * that might reach {@code *p} via a shared global).
     */
    static boolean[] computeRestrictFlags(
            CppProgramLinker.FunctionEntry fe, CppType selfType, boolean hasSelfTail) {
        var fn = fe.hir();
        int n = fn.params().size();
        boolean[] flags = new boolean[1 + n];
        if (fe.hasEnv() || hasSelfTail || fe.hasOptMask()) {
            return flags;
        }
        Set<Integer> assignedVars = new HashSet<>();
        for (HirExpr s : fn.body()) {
            if (!scanLocalRestrictBody(s, assignedVars)) {
                return flags;
            }
        }
        List<CppType> allSigTypes = new java.util.ArrayList<>(1 + n);
        if (selfType != null) {
            allSigTypes.add(selfType);
        }
        allSigTypes.addAll(fe.paramTypes());
        if (isRestrictEligibleType(selfType, allSigTypes)) {
            flags[0] = true;
        }
        for (int i = 0; i < n; i++) {
            var p = fn.params().get(i);
            if (p.var() != null && (p.var().cell() || assignedVars.contains(p.var().id()))) {
                continue;
            }
            if (isRestrictEligibleType(fe.paramTypes().get(i), allSigTypes)) {
                flags[1 + i] = true;
            }
        }
        return flags;
    }

    private static boolean isRestrictEligibleType(CppType candidate, List<CppType> allSigTypes) {
        if (!(candidate instanceof CppType.HeapRef hr) || !hr.isRawPointer()) {
            return false;
        }
        String s = hr.structName();
        if ("babble::BabbleObj".equals(s) || "babble::BabbleHeader".equals(s)) {
            return false;
        }
        int potentialAliases = 0;
        for (CppType other : allSigTypes) {
            if (other instanceof CppType.AnyRef) {
                return false;
            }
            if (other instanceof CppType.HeapRef ohr) {
                String os = ohr.structName();
                if (s.equals(os)
                        || "babble::BabbleObj".equals(os)
                        || "babble::BabbleHeader".equals(os)) {
                    potentialAliases++;
                }
            }
        }
        return potentialAliases == 1;
    }

    private static boolean scanLocalRestrictBody(HirExpr expr, Set<Integer> assignedVars) {
        if (expr == null) {
            return true;
        }
        switch (expr) {
            case HirExpr.VarAssign va -> assignedVars.add(va.var().id());
            case HirExpr.NameRead ignored -> {
                return false;
            }
            case HirExpr.NameAssign ignored -> {
                return false;
            }
            case HirExpr.ModuleExportGet ignored -> {
                return false;
            }
            case HirExpr.DirectBabbleCall ignored -> {
                return false;
            }
            case HirExpr.DirectThisMethodCall ignored -> {
                return false;
            }
            case HirExpr.DirectStaticMethodCall ignored -> {
                return false;
            }
            case HirExpr.InterfaceCall ignored -> {
                return false;
            }
            case HirExpr.SuperCall ignored -> {
                return false;
            }
            case HirExpr.SafeCall ignored -> {
                return false;
            }
            case HirExpr.DynamicCall ignored -> {
                return false;
            }
            case HirExpr.DynamicSelect ignored -> {
                return false;
            }
            case HirExpr.SelfRecurseCall ignored -> {
                return false;
            }
            default -> {}
        }
        boolean[] ok = {true};
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    if (ok[0] && !scanLocalRestrictBody(child, assignedVars)) {
                        ok[0] = false;
                    }
                    return child;
                });
        return ok[0];
    }

    static HirExpr unwrapCallee(HirExpr e) {
        while (true) {
            if (e instanceof HirExpr.Narrow n) e = n.operand();
            else if (e instanceof HirExpr.Move m) e = m.operand();
            else if (e instanceof HirExpr.Freeze f) e = f.operand();
            else if (e instanceof HirExpr.TypeApply t) e = t.inner();
            else if (e instanceof HirExpr.Literally l) e = l.body();
            else if (e instanceof HirExpr.Convert cv
                    && !cv.isChecked()
                    && cv.targetKind() == PrimitiveKind.NONE) e = cv.operand();
            else return e;
        }
    }

    static boolean isPureDefinedCallee(HirExpr rawCallee) {
        if (rawCallee == null) {
            return true;
        }
        if (rawCallee.meta() != null && rawCallee.meta().checkedType() != null) {
            return false;
        }
        HirExpr e = unwrapCallee(rawCallee);
        if (e.meta() != null && e.meta().checkedType() != null) {
            return false;
        }
        if (e instanceof HirExpr.FunctionRef) {
            return true;
        }
        if (e instanceof HirExpr.VarRead vr) {
            return vr.var().definitelyDefined() || !vr.var().mayBeUndefined();
        }
        return HirCaptureFreeAnalysis.isPureDefinedStaticCallee(e);
    }

    static boolean isBorrowableClosureLvalue(
            CppFunctionEmitter.EmitCtx ctx, CppObjectModel objects, HirExpr rawCallee) {
        if (rawCallee == null
                || (rawCallee.meta() != null && rawCallee.meta().checkedType() != null)) {
            return false;
        }
        HirExpr e = unwrapCallee(rawCallee);
        if (!(e instanceof HirExpr.VarRead vr)
                || (e.meta() != null && e.meta().checkedType() != null)) {
            return false;
        }
        HirVar v = vr.var();
        if (v.mutable()
                || v.cell()
                || (!v.definitelyDefined() && v.mayBeUndefined())
                || ctx.module.localFnAliasVars.containsKey(v.id())) {
            return false;
        }
        if (ctx.envExpr != null && ctx.function != null) {
            for (HirVar ecv : ctx.function.hir().capturedVars()) {
                if (ecv.id() == v.id()) {
                    return !ecv.cell()
                            && objects.resolveVarPayloadType(ctx.module, ecv)
                                    instanceof CppType.AnyRef;
                }
            }
        }
        if (ctx.ownerClass != null && ctx.thisExpr != null && !ctx.locals.containsKey(v.id())) {
            var cfi = ctx.ownerClass.captureByVarId.get(v.id());
            if (cfi != null) {
                return !cfi.isCell() && cfi.storageType() instanceof CppType.AnyRef;
            }
        }
        if (ctx.ownerIface != null && !ctx.locals.containsKey(v.id())) {
            var cfi = ctx.ownerIface.captureByVarId.get(v.id());
            if (cfi != null) {
                return !cfi.isCell() && cfi.storageType() instanceof CppType.AnyRef;
            }
        }
        var slot = ctx.locals.get(v.id());
        return slot != null
                && !slot.isCell()
                && !slot.needsDefFlag()
                && slot.type() instanceof CppType.AnyRef;
    }

    static boolean canSynthesizeStackEnv(
            CppFunctionEmitter.EmitCtx ctx,
            CppObjectModel objects,
            CppProgramLinker.FunctionEntry target,
            String explicitStaticThisExpr) {
        if (target == null || !target.hasEnv()) {
            return true;
        }
        if (ctx.function != null
                && ctx.function.modIdx() == target.modIdx()
                && ctx.function.fnId() == target.fnId()
                && ctx.envExpr != null
                && explicitStaticThisExpr == null) {
            return true;
        }
        if (target.modIdx() != ctx.module.index) {
            return false;
        }
        for (HirVar cv : target.hir().capturedVars()) {
            if (!isCaptureVarAvailableInCtx(ctx, cv)) {
                return false;
            }
        }
        if (objects.isPerEvalStaticFn(target.modIdx(), target.fnId())) {
            return explicitStaticThisExpr != null
                    || ctx.perEvalClassValExpr != null
                    || (ctx.function != null
                            && ctx.envExpr != null
                            && objects.isPerEvalStaticFn(
                                    ctx.function.modIdx(), ctx.function.fnId()));
        }
        return true;
    }

    private static boolean isCaptureVarAvailableInCtx(CppFunctionEmitter.EmitCtx ctx, HirVar cv) {
        if (cv.cell()) {
            var local = ctx.locals.get(cv.id());
            if (local != null && local.isCell()) {
                return true;
            }
            if (ctx.envExpr != null && ctx.function != null) {
                for (HirVar ecv : ctx.function.hir().capturedVars()) {
                    if (ecv.id() == cv.id() && ecv.cell()) {
                        return true;
                    }
                }
            }
            if (ctx.ownerClass != null && ctx.thisExpr != null) {
                var cfi = ctx.ownerClass.captureByVarId.get(cv.id());
                if (cfi != null && cfi.isCell()) {
                    return true;
                }
            }
            if (ctx.ownerIface != null) {
                var cfi = ctx.ownerIface.captureByVarId.get(cv.id());
                if (cfi != null && cfi.isCell()) {
                    return true;
                }
            }
            return false;
        }
        if (ctx.module.localFnAliasVars.containsKey(cv.id())) {
            return true;
        }
        if (ctx.envExpr != null && ctx.function != null) {
            for (HirVar ecv : ctx.function.hir().capturedVars()) {
                if (ecv.id() == cv.id()) {
                    return true;
                }
            }
        }
        if (ctx.ownerClass != null
                && ctx.thisExpr != null
                && !ctx.locals.containsKey(cv.id())
                && ctx.ownerClass.captureByVarId.containsKey(cv.id())) {
            return true;
        }
        if (ctx.ownerIface != null
                && !ctx.locals.containsKey(cv.id())
                && ctx.ownerIface.captureByVarId.containsKey(cv.id())) {
            return true;
        }
        if (ctx.thisExpr != null
                && ctx.thisType != null
                && !ctx.locals.containsKey(cv.id())
                && ("this".equals(cv.name()) || cv.kind() == VariableKind.THIS)) {
            return true;
        }
        var local = ctx.locals.get(cv.id());
        return local != null && !local.needsDefFlag();
    }

    static boolean isConstRefParamEligible(CppType pt) {
        if (pt instanceof CppType.AnyRef
                || pt instanceof CppType.Str
                || pt instanceof CppType.Exc) {
            return true;
        }
        if (pt instanceof CppType.PodRecord pod && pod.passByConstRef()) {
            return true;
        }
        if (pt instanceof CppType.OptPod op && op.passByConstRef()) {
            return true;
        }
        return pt instanceof CppType.HeapRef hr && (hr.isConstSharedPtr() || hr.isMutSharedPtr());
    }

    static void collectVarWriteCountsAndMoves(
            List<HirExpr> body, Map<Integer, Integer> writeCounts, Set<Integer> movedVars) {
        if (body == null) return;
        for (HirExpr e : body) {
            scanVarWritesAndMoves(e, writeCounts, movedVars);
        }
    }

    private static void scanVarWritesAndMoves(
            HirExpr expr, Map<Integer, Integer> writeCounts, Set<Integer> movedVars) {
        if (expr == null) return;
        switch (expr) {
            case HirExpr.Def d -> {
                if (d.var() != null) {
                    writeCounts.merge(d.var().id(), 1, Integer::sum);
                }
            }
            case HirExpr.VarAssign va -> {
                if (va.var() != null) {
                    writeCounts.merge(va.var().id(), 2, Integer::sum);
                }
            }
            case HirExpr.For f -> {
                if (f.loopVar() != null) {
                    writeCounts.merge(f.loopVar().id(), 1, Integer::sum);
                }
            }
            case HirExpr.Parallel p -> {
                for (HirExpr.ParallelBranch br : p.branches()) {
                    if (br.target() != null) {
                        writeCounts.merge(br.target().id(), 1, Integer::sum);
                    }
                }
            }
            case HirExpr.Try t -> {
                for (HirExpr.HirCatch hc : t.catches()) {
                    if (hc.var() != null) {
                        writeCounts.merge(hc.var().id(), 1, Integer::sum);
                    }
                }
            }
            case HirExpr.Match m -> {
                for (HirExpr.MatchArm arm : m.arms()) {
                    scanPatternVarWrites(arm.pattern(), writeCounts);
                }
            }
            case HirExpr.Move mv -> markMovedOperandVar(mv.operand(), movedVars);
            case HirExpr.Freeze fr -> markMovedOperandVar(fr.operand(), movedVars);
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanVarWritesAndMoves(child, writeCounts, movedVars);
                    return child;
                });
    }

    private static void markMovedOperandVar(HirExpr op, Set<Integer> movedVars) {
        HirExpr cur = op;
        while (cur instanceof HirExpr.Narrow n) cur = n.operand();
        if (cur instanceof HirExpr.VarRead vr && vr.var() != null) {
            movedVars.add(vr.var().id());
        }
    }

    static LoweringTargets.ArgumentBinding bindDynamicCallToTarget(
            org.babblelang.ir.hir.HirFunction target,
            List<org.babblelang.ir.hir.HirCallArg> args,
            LoweringTargets.ArgumentBinding existing) {
        var params = target.params();
        int pCount = params.size();
        int restIdx = target.effectiveRestIndex();
        boolean isPackRest = target.packRestIndex() >= 0;
        if (existing == null) {
            for (var p : params) {
                if (p.checkedType() != null && p.checkedType().startsWith("bounded|")) {
                    return null;
                }
            }
        }
        int[] paramToArg = new int[pCount];
        java.util.Arrays.fill(paramToArg, -1);
        List<Integer> restList = new java.util.ArrayList<>();
        int pos = 0;
        boolean reordered = false;
        for (int i = 0; i < args.size(); i++) {
            var ca = args.get(i);
            if (ca.spread()) {
                return null;
            }
            if (ca.name() != null && !ca.name().isEmpty()) {
                int found = -1;
                for (int p = 0; p < pCount; p++) {
                    if (p != restIdx && ca.name().equals(params.get(p).name())) {
                        found = p;
                        break;
                    }
                }
                if (found < 0 || paramToArg[found] >= 0) {
                    return null;
                }
                paramToArg[found] = i;
                if (found != i) {
                    reordered = true;
                }
            } else if (restIdx >= 0) {
                if (pos < restIdx) {
                    if (paramToArg[pos] >= 0) {
                        return null;
                    }
                    paramToArg[pos++] = i;
                } else {
                    restList.add(i);
                }
            } else {
                if (pos >= pCount || paramToArg[pos] >= 0) {
                    return null;
                }
                paramToArg[pos++] = i;
            }
        }
        int missingBits = 0;
        for (int p = 0; p < pCount; p++) {
            if (p == restIdx) continue;
            if (paramToArg[p] < 0) {
                if (params.get(p).defaultValue() == null) {
                    return null;
                }
                if (p < 32) {
                    missingBits |= (1 << p);
                }
            }
        }
        int[] restArgs = restList.stream().mapToInt(Integer::intValue).toArray();
        return new LoweringTargets.ArgumentBinding(
                paramToArg,
                args.size(),
                reordered,
                missingBits,
                restIdx,
                restArgs,
                new boolean[restArgs.length],
                PrimitiveKind.NONE,
                null,
                isPackRest);
    }

    private static void scanPatternVarWrites(
            org.babblelang.ir.hir.HirPattern pat, Map<Integer, Integer> writeCounts) {
        if (pat == null) return;
        switch (pat) {
            case org.babblelang.ir.hir.HirPattern.Or o -> {
                for (var alt : o.alternatives()) scanPatternVarWrites(alt, writeCounts);
            }
            case org.babblelang.ir.hir.HirPattern.Bind b -> {
                if (b.var() != null) writeCounts.merge(b.var().id(), 1, Integer::sum);
                scanPatternVarWrites(b.inner(), writeCounts);
            }
            case org.babblelang.ir.hir.HirPattern.SequenceDestructure sd -> {
                if (sd.restVar() != null) writeCounts.merge(sd.restVar().id(), 1, Integer::sum);
                for (var el : sd.elemPatterns()) scanPatternVarWrites(el, writeCounts);
            }
            case org.babblelang.ir.hir.HirPattern.RecordDestructure rd -> {
                for (var fp : rd.fieldPatterns()) scanPatternVarWrites(fp, writeCounts);
            }
            default -> {}
        }
    }
}
