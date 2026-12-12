package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Clones an eligible {@code fastRecord}-returning function/method into its WebAssembly 3.0
 * multi-value {@code $r0} companion ({@code BIP068}), rewriting own-level returns and the tail
 * value to {@link HirExpr.ReturnFields} and rewriting {@link HirExpr.SelfRecurseCall} to an
 * explicit call so caller-side SROA can retarget it.
 */
final class UnboxedReturnCompanionBuilder {
    private UnboxedReturnCompanionBuilder() {}

    static HirFunction synthesizeReturnCompanion(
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

        String compName =
                orig.name() != null ? orig.name() + UnboxedReturnSpecializer.SUFFIX : null;
        String compMember =
                orig.memberName() != null
                        ? orig.memberName() + UnboxedReturnSpecializer.SUFFIX
                        : null;
        String compJvm = orig.jvmMethodName() + UnboxedReturnSpecializer.SUFFIX;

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
