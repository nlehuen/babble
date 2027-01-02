package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

/**
 * Lowers {@code std/autograd.checkGrad(f, x, eps, rtol, atol)} into a synthesized boolean verifier
 * function comparing analytical {@code grad(f, x)} against central finite differences across every
 * floating leaf in {@code x} ({@code BIP107-I3}).
 */
final class HirCheckGradLowerer {

    private HirCheckGradLowerer() {}

    static HirExpr lowerCheckGrad(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            AutogradPlan plan,
            List<HirExpr> args,
            HirExpr analyticalGradExpr,
            int line) {
        List<HirExpr> stmts = new ArrayList<>();
        HirVar fnVar = ctx.freshVar(ownerId, "$cgFn", PrimitiveKind.NONE, false, ownerVars);
        HirVar xVar =
                ctx.freshVar(ownerId, "$cgX", plan.paramTree().storageKind(), false, ownerVars);
        HirVar epsVar = ctx.freshVar(ownerId, "$cgEps", PrimitiveKind.DOUBLE, false, ownerVars);
        HirVar rtolVar = ctx.freshVar(ownerId, "$cgRtol", PrimitiveKind.DOUBLE, false, ownerVars);
        HirVar atolVar = ctx.freshVar(ownerId, "$cgAtol", PrimitiveKind.DOUBLE, false, ownerVars);
        HirVar adVar =
                ctx.freshVar(ownerId, "$cgAd", plan.paramTree().storageKind(), false, ownerVars);
        stmts.add(HirAdContext.def(fnVar, args.get(0), line));
        stmts.add(HirAdContext.def(xVar, args.get(1), line));
        stmts.add(HirAdContext.def(epsVar, args.get(2), line));
        stmts.add(HirAdContext.def(rtolVar, args.get(3), line));
        stmts.add(HirAdContext.def(atolVar, args.get(4), line));
        stmts.add(HirAdContext.def(adVar, analyticalGradExpr, line));

        HirFunction directFn = ctx.resolveCallback(args.get(0), 1);

        int chkFnId = ctx.nextOwnerId++;
        List<HirVar> chkDeclared = new ArrayList<>();
        HirVar pFn = paramVar(ctx, chkFnId, "f", PrimitiveKind.NONE);
        HirVar pX = paramVar(ctx, chkFnId, "x", plan.paramTree().storageKind());
        HirVar pAd = paramVar(ctx, chkFnId, "ad", plan.paramTree().storageKind());
        HirVar pEps = paramVar(ctx, chkFnId, "eps", PrimitiveKind.DOUBLE);
        HirVar pRtol = paramVar(ctx, chkFnId, "rtol", PrimitiveKind.DOUBLE);
        HirVar pAtol = paramVar(ctx, chkFnId, "atol", PrimitiveKind.DOUBLE);
        List<HirParam> chkParams =
                List.of(
                        new HirParam("f", pFn, PrimitiveKind.NONE, -1, null, -1, null, null, line),
                        new HirParam("x", pX, pX.primitiveKind(), -1, null, -1, null, null, line),
                        new HirParam(
                                "ad", pAd, pAd.primitiveKind(), -1, null, -1, null, null, line),
                        new HirParam(
                                "eps", pEps, PrimitiveKind.DOUBLE, -1, null, -1, null, null, line),
                        new HirParam(
                                "rtol",
                                pRtol,
                                PrimitiveKind.DOUBLE,
                                -1,
                                null,
                                -1,
                                null,
                                null,
                                line),
                        new HirParam(
                                "atol",
                                pAtol,
                                PrimitiveKind.DOUBLE,
                                -1,
                                null,
                                -1,
                                null,
                                null,
                                line));

        List<HirExpr> chkBody = new ArrayList<>();
        chkBody.add(
                new HirExpr.If(
                        HirAdContext.scalarCmp(
                                HirExpr.BinaryOp.GT,
                                HirAdContext.varRead(pEps, line),
                                HirAdContext.constDouble(0.0, line),
                                PrimitiveKind.DOUBLE,
                                line),
                        HirAdContext.constNull(line),
                        HirAdContext.throwMsg(
                                "checkGrad requires eps > 0", PrimitiveKind.NONE, line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));
        appendCheckGradTree(
                ctx,
                chkFnId,
                chkDeclared,
                plan.paramTree(),
                HirAdContext.varRead(pX, line),
                HirAdContext.varRead(pAd, line),
                xCand ->
                        evalLossAsDouble(
                                plan.outputTree(),
                                HirAdContext.callFunction(
                                        directFn,
                                        HirAdContext.varRead(pFn, line),
                                        List.of(xCand),
                                        plan.outputTree().storageKind(),
                                        line),
                                line),
                HirAdContext.varRead(pEps, line),
                HirAdContext.varRead(pRtol, line),
                HirAdContext.varRead(pAtol, line),
                chkBody,
                line);
        chkBody.add(HirAdContext.constBool(true, line));

        HirFunction chkFn =
                ctx.registerFunctionWithId(
                        chkFnId,
                        "$ad_checkGrad$" + (ctx.synthCounter++),
                        chkParams,
                        chkDeclared,
                        List.of(),
                        PrimitiveKind.BOOL,
                        "Z",
                        chkBody,
                        line);

        stmts.add(
                HirAdContext.callDirectFn(
                        chkFn,
                        List.of(
                                HirAdContext.varRead(fnVar, line),
                                HirAdContext.varRead(xVar, line),
                                HirAdContext.varRead(adVar, line),
                                HirAdContext.varRead(epsVar, line),
                                HirAdContext.varRead(rtolVar, line),
                                HirAdContext.varRead(atolVar, line)),
                        line));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.BOOL, line);
    }

    private static HirVar paramVar(HirAdContext ctx, int fnId, String name, PrimitiveKind kind) {
        return new HirVar(
                ctx.nextVarId++,
                name,
                VariableKind.PARAMETER,
                fnId,
                kind,
                false,
                true,
                false,
                true);
    }

    @FunctionalInterface
    private interface SubTreeRebuilder {
        HirExpr rebuildWith(HirExpr replacementSubTree);
    }

    private static HirExpr evalLossAsDouble(ParamTreeNode lossNode, HirExpr rawLoss, int line) {
        if (lossNode instanceof ParamTreeNode.FloatTensorLeaf t) {
            return HirAdContext.coerceToKind(
                    HirAdContext.tensorItem(rawLoss, t.elemKind(), line),
                    PrimitiveKind.DOUBLE,
                    line);
        }
        return HirAdContext.coerceToKind(rawLoss, PrimitiveKind.DOUBLE, line);
    }

    private static void appendCheckGradTree(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            ParamTreeNode node,
            HirExpr curX,
            HirExpr curAd,
            SubTreeRebuilder rebuildAndEvalLoss,
            HirExpr epsD,
            HirExpr rtolD,
            HirExpr atolD,
            List<HirExpr> stmts,
            int line) {
        switch (node) {
            case ParamTreeNode.PassiveLeaf _ -> {}
            case ParamTreeNode.FloatScalarLeaf s -> {
                PrimitiveKind pk = s.kind();
                HirVar xLeaf = ctx.freshVar(fnId, "$cxs", pk, false, declVars);
                HirVar adLeaf = ctx.freshVar(fnId, "$cads", PrimitiveKind.DOUBLE, false, declVars);
                stmts.add(HirAdContext.def(xLeaf, HirAdContext.coerceToKind(curX, pk, line), line));
                stmts.add(
                        HirAdContext.def(
                                adLeaf,
                                HirAdContext.coerceToKind(
                                        HirAdContext.coerceToKind(curAd, pk, line),
                                        PrimitiveKind.DOUBLE,
                                        line),
                                line));
                HirExpr hTyped = HirAdContext.coerceToKind(epsD, pk, line);
                HirVar xp = ctx.freshVar(fnId, "$cxp", pk, false, declVars);
                HirVar xm = ctx.freshVar(fnId, "$cxm", pk, false, declVars);
                stmts.add(
                        HirAdContext.def(
                                xp,
                                HirAdContext.scalarBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(xLeaf, line),
                                        hTyped,
                                        pk,
                                        line),
                                line));
                stmts.add(
                        HirAdContext.def(
                                xm,
                                HirAdContext.scalarBin(
                                        HirExpr.BinaryOp.SUB,
                                        HirAdContext.varRead(xLeaf, line),
                                        hTyped,
                                        pk,
                                        line),
                                line));
                appendFiniteDiffCheck(
                        ctx,
                        fnId,
                        declVars,
                        rebuildAndEvalLoss.rebuildWith(HirAdContext.varRead(xp, line)),
                        rebuildAndEvalLoss.rebuildWith(HirAdContext.varRead(xm, line)),
                        HirAdContext.coerceToKind(
                                HirAdContext.varRead(xp, line), PrimitiveKind.DOUBLE, line),
                        HirAdContext.coerceToKind(
                                HirAdContext.varRead(xm, line), PrimitiveKind.DOUBLE, line),
                        HirAdContext.varRead(adLeaf, line),
                        rtolD,
                        atolD,
                        stmts,
                        line);
            }
            case ParamTreeNode.FloatTensorLeaf t ->
                    appendCheckGradTensor(
                            ctx,
                            fnId,
                            declVars,
                            t,
                            curX,
                            curAd,
                            rebuildAndEvalLoss,
                            epsD,
                            rtolD,
                            atolD,
                            stmts,
                            line);
            case ParamTreeNode.NullableNode nn -> {
                HirVar xv = ctx.freshVar(fnId, "$cxo", PrimitiveKind.NONE, false, declVars);
                HirVar adv = ctx.freshVar(fnId, "$cado", PrimitiveKind.NONE, false, declVars);
                stmts.add(HirAdContext.def(xv, curX, line));
                stmts.add(HirAdContext.def(adv, curAd, line));
                List<HirExpr> thenB = new ArrayList<>();
                appendCheckGradTree(
                        ctx,
                        fnId,
                        declVars,
                        nn.inner(),
                        HirAdContext.varRead(xv, line),
                        HirAdContext.varRead(adv, line),
                        rebuildAndEvalLoss,
                        epsD,
                        rtolD,
                        atolD,
                        thenB,
                        line);
                stmts.add(
                        new HirExpr.If(
                                HirAdContext.refNeqNull(HirAdContext.varRead(xv, line), line),
                                HirAdContext.block(thenB, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.constNull(line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
            }
            case ParamTreeNode.TupleNode tup -> {
                HirVar xv = ctx.freshVar(fnId, "$cxtup", PrimitiveKind.NONE, false, declVars);
                HirVar adv = ctx.freshVar(fnId, "$cadtup", PrimitiveKind.NONE, false, declVars);
                stmts.add(HirAdContext.def(xv, curX, line));
                stmts.add(HirAdContext.def(adv, curAd, line));
                int n = tup.elements().size();
                for (int i = 0; i < n; i++) {
                    final int pos = i;
                    ParamTreeNode ch = tup.elements().get(i);
                    appendCheckGradTree(
                            ctx,
                            fnId,
                            declVars,
                            ch,
                            HirAdContext.tupleGet(
                                    HirAdContext.varRead(xv, line), i, ch.storageKind(), line),
                            HirAdContext.tupleGet(
                                    HirAdContext.varRead(adv, line), i, ch.storageKind(), line),
                            rep -> {
                                List<HirExpr> elems = new ArrayList<>(n);
                                for (int j = 0; j < n; j++) {
                                    elems.add(
                                            j == pos
                                                    ? rep
                                                    : HirAdContext.tupleGet(
                                                            HirAdContext.varRead(xv, line),
                                                            j,
                                                            tup.elements().get(j).storageKind(),
                                                            line));
                                }
                                return rebuildAndEvalLoss.rebuildWith(
                                        HirAdContext.tupleCreate(elems, line));
                            },
                            epsD,
                            rtolD,
                            atolD,
                            stmts,
                            line);
                }
            }
            case ParamTreeNode.RecordNode rec -> {
                HirVar xv = ctx.freshVar(fnId, "$cxrec", PrimitiveKind.NONE, false, declVars);
                HirVar adv = ctx.freshVar(fnId, "$cadrec", PrimitiveKind.NONE, false, declVars);
                stmts.add(HirAdContext.def(xv, curX, line));
                stmts.add(HirAdContext.def(adv, curAd, line));
                int n = rec.fields().size();
                for (int i = 0; i < n; i++) {
                    final int pos = i;
                    ParamTreeNode ch = rec.fields().get(i);
                    appendCheckGradTree(
                            ctx,
                            fnId,
                            declVars,
                            ch,
                            ctx.recordFieldGet(rec, HirAdContext.varRead(xv, line), i, line),
                            ctx.recordFieldGet(rec, HirAdContext.varRead(adv, line), i, line),
                            rep -> {
                                List<HirExpr> flds = new ArrayList<>(n);
                                for (int j = 0; j < n; j++) {
                                    flds.add(
                                            j == pos
                                                    ? rep
                                                    : ctx.recordFieldGet(
                                                            rec,
                                                            HirAdContext.varRead(xv, line),
                                                            j,
                                                            line));
                                }
                                return rebuildAndEvalLoss.rebuildWith(
                                        ctx.recordConstruct(
                                                rec, HirAdContext.varRead(xv, line), flds, line));
                            },
                            epsD,
                            rtolD,
                            atolD,
                            stmts,
                            line);
                }
            }
            case ParamTreeNode.ListNode ln -> {
                HirVar xv = ctx.freshVar(fnId, "$cxlst", PrimitiveKind.NONE, false, declVars);
                HirVar adv = ctx.freshVar(fnId, "$cadlst", PrimitiveKind.NONE, false, declVars);
                HirVar len = ctx.freshVar(fnId, "$cllen", PrimitiveKind.INT, false, declVars);
                HirVar idx = ctx.freshVar(fnId, "$cli", PrimitiveKind.INT, true, declVars);
                stmts.add(HirAdContext.def(xv, curX, line));
                stmts.add(HirAdContext.def(adv, curAd, line));
                stmts.add(
                        HirAdContext.def(
                                len,
                                HirAdContext.listSize(HirAdContext.varRead(xv, line), line),
                                line));
                stmts.add(HirAdContext.def(idx, HirAdContext.constInt(0, line), line));
                List<HirExpr> loop = new ArrayList<>();
                PrimitiveKind ek = ln.element().storageKind();
                appendCheckGradTree(
                        ctx,
                        fnId,
                        declVars,
                        ln.element(),
                        HirAdContext.listGet(
                                HirAdContext.varRead(xv, line),
                                HirAdContext.varRead(idx, line),
                                ek,
                                line),
                        HirAdContext.listGet(
                                HirAdContext.varRead(adv, line),
                                HirAdContext.varRead(idx, line),
                                ek,
                                line),
                        rep ->
                                rebuildAndEvalLoss.rebuildWith(
                                        buildReplacedList(
                                                ctx,
                                                fnId,
                                                declVars,
                                                HirAdContext.varRead(xv, line),
                                                HirAdContext.varRead(len, line),
                                                HirAdContext.varRead(idx, line),
                                                rep,
                                                ek,
                                                line)),
                        epsD,
                        rtolD,
                        atolD,
                        loop,
                        line);
                loop.add(
                        HirAdContext.assign(
                                idx,
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(idx, line),
                                        HirAdContext.constInt(1, line),
                                        line),
                                line));
                stmts.add(
                        new HirExpr.While(
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.LT,
                                        HirAdContext.varRead(idx, line),
                                        HirAdContext.varRead(len, line),
                                        line),
                                HirAdContext.block(loop, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
            }
            case ParamTreeNode.ArrayNode an -> {
                HirVar xv = ctx.freshVar(fnId, "$cxarr", PrimitiveKind.NONE, false, declVars);
                HirVar adv = ctx.freshVar(fnId, "$cadarr", PrimitiveKind.NONE, false, declVars);
                HirVar len = ctx.freshVar(fnId, "$calen", PrimitiveKind.INT, false, declVars);
                HirVar idx = ctx.freshVar(fnId, "$cai", PrimitiveKind.INT, true, declVars);
                stmts.add(HirAdContext.def(xv, curX, line));
                stmts.add(HirAdContext.def(adv, curAd, line));
                stmts.add(
                        HirAdContext.def(
                                len,
                                ctx.arraySize(an.arrayType(), HirAdContext.varRead(xv, line), line),
                                line));
                stmts.add(HirAdContext.def(idx, HirAdContext.constInt(0, line), line));
                List<HirExpr> loop = new ArrayList<>();
                appendCheckGradTree(
                        ctx,
                        fnId,
                        declVars,
                        an.element(),
                        ctx.arrayGet(
                                an.arrayType(),
                                HirAdContext.varRead(xv, line),
                                HirAdContext.varRead(idx, line),
                                line),
                        ctx.arrayGet(
                                an.arrayType(),
                                HirAdContext.varRead(adv, line),
                                HirAdContext.varRead(idx, line),
                                line),
                        rep ->
                                rebuildAndEvalLoss.rebuildWith(
                                        buildReplacedArray(
                                                ctx,
                                                fnId,
                                                declVars,
                                                an.arrayType(),
                                                HirAdContext.varRead(xv, line),
                                                HirAdContext.varRead(len, line),
                                                HirAdContext.varRead(idx, line),
                                                rep,
                                                line)),
                        epsD,
                        rtolD,
                        atolD,
                        loop,
                        line);
                loop.add(
                        HirAdContext.assign(
                                idx,
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(idx, line),
                                        HirAdContext.constInt(1, line),
                                        line),
                                line));
                stmts.add(
                        new HirExpr.While(
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.LT,
                                        HirAdContext.varRead(idx, line),
                                        HirAdContext.varRead(len, line),
                                        line),
                                HirAdContext.block(loop, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
            }
            case ParamTreeNode.DynamicTreeNode _ -> {}
        }
    }

    private static void appendCheckGradTensor(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            ParamTreeNode.FloatTensorLeaf t,
            HirExpr curX,
            HirExpr curAd,
            SubTreeRebuilder rebuildAndEvalLoss,
            HirExpr epsD,
            HirExpr rtolD,
            HirExpr atolD,
            List<HirExpr> stmts,
            int line) {
        PrimitiveKind ek = t.elemKind();
        String dt = HirAdContext.dtypeNameOf(ek);
        HirVar xt = ctx.freshVar(fnId, "$cxt", PrimitiveKind.NONE, false, declVars);
        HirVar adt = ctx.freshVar(fnId, "$cadt", PrimitiveKind.NONE, false, declVars);
        HirVar nElem = ctx.freshVar(fnId, "$cgn", PrimitiveKind.INT, false, declVars);
        HirVar xFlat = ctx.freshVar(fnId, "$cxFlat", PrimitiveKind.NONE, false, declVars);
        HirVar adFlat = ctx.freshVar(fnId, "$cadFlat", PrimitiveKind.NONE, false, declVars);
        stmts.add(HirAdContext.def(xt, curX, line));
        stmts.add(HirAdContext.def(adt, curAd, line));
        stmts.add(
                HirAdContext.def(
                        nElem,
                        HirAdContext.coerceToKind(
                                HirAdContext.tensorSize(HirAdContext.varRead(xt, line), line),
                                PrimitiveKind.INT,
                                line),
                        line));
        stmts.add(
                HirAdContext.def(
                        xFlat,
                        HirAdContext.tensorReshape(
                                HirAdContext.varRead(xt, line),
                                List.of(HirAdContext.varRead(nElem, line)),
                                dt,
                                line),
                        line));
        stmts.add(
                HirAdContext.def(
                        adFlat,
                        HirAdContext.tensorReshape(
                                HirAdContext.varRead(adt, line),
                                List.of(HirAdContext.varRead(nElem, line)),
                                dt,
                                line),
                        line));
        List<HirExpr> origDims =
                HirAdContext.extractRuntimeDims(HirAdContext.varRead(xt, line), t.shape(), line);
        HirVar kVar = ctx.freshVar(fnId, "$cgk", PrimitiveKind.INT, true, declVars);
        stmts.add(HirAdContext.def(kVar, HirAdContext.constInt(0, line), line));

        List<HirExpr> loop = new ArrayList<>();
        HirVar origVal = ctx.freshVar(fnId, "$cOrig", ek, false, declVars);
        HirExpr hTyped = HirAdContext.coerceToKind(epsD, ek, line);
        HirVar vpVar = ctx.freshVar(fnId, "$cvp", ek, false, declVars);
        HirVar vmVar = ctx.freshVar(fnId, "$cvm", ek, false, declVars);
        loop.add(
                HirAdContext.def(
                        origVal,
                        HirAdContext.tensorGet(
                                HirAdContext.varRead(xFlat, line),
                                List.of(HirAdContext.varRead(kVar, line)),
                                ek,
                                line),
                        line));
        loop.add(
                HirAdContext.def(
                        vpVar,
                        HirAdContext.scalarBin(
                                HirExpr.BinaryOp.ADD,
                                HirAdContext.varRead(origVal, line),
                                hTyped,
                                ek,
                                line),
                        line));
        loop.add(
                HirAdContext.def(
                        vmVar,
                        HirAdContext.scalarBin(
                                HirExpr.BinaryOp.SUB,
                                HirAdContext.varRead(origVal, line),
                                hTyped,
                                ek,
                                line),
                        line));
        HirExpr flatPlus =
                HirAdContext.tensorSliceUpdate(
                        HirAdContext.varRead(xFlat, line),
                        0,
                        HirAdContext.varRead(kVar, line),
                        HirAdContext.tensorOf(
                                dt,
                                List.of(HirAdContext.constInt(1, line)),
                                List.of(HirAdContext.varRead(vpVar, line)),
                                line),
                        dt,
                        line);
        HirExpr flatMinus =
                HirAdContext.tensorSliceUpdate(
                        HirAdContext.varRead(xFlat, line),
                        0,
                        HirAdContext.varRead(kVar, line),
                        HirAdContext.tensorOf(
                                dt,
                                List.of(HirAdContext.constInt(1, line)),
                                List.of(HirAdContext.varRead(vmVar, line)),
                                line),
                        dt,
                        line);
        HirExpr shapedPlus =
                origDims != null
                        ? HirAdContext.tensorReshape(flatPlus, origDims, dt, line)
                        : flatPlus;
        HirExpr shapedMinus =
                origDims != null
                        ? HirAdContext.tensorReshape(flatMinus, origDims, dt, line)
                        : flatMinus;
        HirExpr adElem =
                HirAdContext.coerceToKind(
                        HirAdContext.tensorGet(
                                HirAdContext.varRead(adFlat, line),
                                List.of(HirAdContext.varRead(kVar, line)),
                                ek,
                                line),
                        PrimitiveKind.DOUBLE,
                        line);
        appendFiniteDiffCheck(
                ctx,
                fnId,
                declVars,
                rebuildAndEvalLoss.rebuildWith(shapedPlus),
                rebuildAndEvalLoss.rebuildWith(shapedMinus),
                HirAdContext.coerceToKind(
                        HirAdContext.varRead(vpVar, line), PrimitiveKind.DOUBLE, line),
                HirAdContext.coerceToKind(
                        HirAdContext.varRead(vmVar, line), PrimitiveKind.DOUBLE, line),
                adElem,
                rtolD,
                atolD,
                loop,
                line);
        loop.add(
                HirAdContext.assign(
                        kVar,
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.ADD,
                                HirAdContext.varRead(kVar, line),
                                HirAdContext.constInt(1, line),
                                line),
                        line));
        stmts.add(
                new HirExpr.While(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.LT,
                                HirAdContext.varRead(kVar, line),
                                HirAdContext.varRead(nElem, line),
                                line),
                        HirAdContext.block(loop, List.of(), PrimitiveKind.NONE, line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));
    }

    private static HirExpr buildReplacedList(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            HirExpr srcList,
            HirExpr lenExpr,
            HirExpr targetIdx,
            HirExpr repElem,
            PrimitiveKind elemKind,
            int line) {
        List<HirExpr> stmts = new ArrayList<>();
        HirVar repVar = ctx.freshVar(fnId, "$lrep", elemKind, false, declVars);
        HirVar out = ctx.freshVar(fnId, "$lcp", PrimitiveKind.NONE, false, declVars);
        HirVar j = ctx.freshVar(fnId, "$lj", PrimitiveKind.INT, true, declVars);
        stmts.add(HirAdContext.def(repVar, repElem, line));
        stmts.add(HirAdContext.def(out, HirAdContext.listNewEmpty(line), line));
        stmts.add(HirAdContext.def(j, HirAdContext.constInt(0, line), line));
        HirExpr chosen =
                new HirExpr.If(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.EQ,
                                HirAdContext.varRead(j, line),
                                targetIdx,
                                line),
                        HirAdContext.varRead(repVar, line),
                        HirAdContext.listGet(
                                srcList, HirAdContext.varRead(j, line), elemKind, line),
                        HirAdContext.meta(line, elemKind));
        List<HirExpr> loop =
                List.of(
                        HirAdContext.listAdd(HirAdContext.varRead(out, line), chosen, line),
                        HirAdContext.assign(
                                j,
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(j, line),
                                        HirAdContext.constInt(1, line),
                                        line),
                                line));
        stmts.add(
                new HirExpr.While(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.LT, HirAdContext.varRead(j, line), lenExpr, line),
                        HirAdContext.block(loop, List.of(), PrimitiveKind.NONE, line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));
        stmts.add(HirAdContext.varRead(out, line));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }

    private static HirExpr buildReplacedArray(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            Type.Array arrType,
            HirExpr srcArr,
            HirExpr lenExpr,
            HirExpr targetIdx,
            HirExpr repElem,
            int line) {
        PrimitiveKind ek = PrimitiveKind.storageOf(arrType.element());
        List<HirExpr> stmts = new ArrayList<>();
        HirVar repVar = ctx.freshVar(fnId, "$arep", ek, false, declVars);
        HirVar out = ctx.freshVar(fnId, "$acp", PrimitiveKind.NONE, false, declVars);
        HirVar j = ctx.freshVar(fnId, "$aj", PrimitiveKind.INT, true, declVars);
        stmts.add(HirAdContext.def(repVar, repElem, line));
        stmts.add(HirAdContext.def(out, ctx.arrayNewOfSize(arrType, lenExpr, line), line));
        stmts.add(HirAdContext.def(j, HirAdContext.constInt(0, line), line));
        HirExpr chosen =
                new HirExpr.If(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.EQ,
                                HirAdContext.varRead(j, line),
                                targetIdx,
                                line),
                        HirAdContext.varRead(repVar, line),
                        ctx.arrayGet(arrType, srcArr, HirAdContext.varRead(j, line), line),
                        HirAdContext.meta(line, ek));
        List<HirExpr> loop =
                List.of(
                        ctx.arraySet(
                                arrType,
                                HirAdContext.varRead(out, line),
                                HirAdContext.varRead(j, line),
                                chosen,
                                line),
                        HirAdContext.assign(
                                j,
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(j, line),
                                        HirAdContext.constInt(1, line),
                                        line),
                                line));
        stmts.add(
                new HirExpr.While(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.LT, HirAdContext.varRead(j, line), lenExpr, line),
                        HirAdContext.block(loop, List.of(), PrimitiveKind.NONE, line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));
        stmts.add(HirAdContext.varRead(out, line));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }

    private static void appendFiniteDiffCheck(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            HirExpr fPlusExpr,
            HirExpr fMinusExpr,
            HirExpr vPlusD,
            HirExpr vMinusD,
            HirExpr adDExpr,
            HirExpr rtolD,
            HirExpr atolD,
            List<HirExpr> stmts,
            int line) {
        HirVar fp = ctx.freshVar(fnId, "$fp", PrimitiveKind.DOUBLE, false, declVars);
        HirVar fm = ctx.freshVar(fnId, "$fm", PrimitiveKind.DOUBLE, false, declVars);
        HirVar span = ctx.freshVar(fnId, "$span", PrimitiveKind.DOUBLE, false, declVars);
        HirVar ad = ctx.freshVar(fnId, "$adv", PrimitiveKind.DOUBLE, false, declVars);
        HirVar fd = ctx.freshVar(fnId, "$fd", PrimitiveKind.DOUBLE, false, declVars);
        stmts.add(HirAdContext.def(fp, fPlusExpr, line));
        stmts.add(HirAdContext.def(fm, fMinusExpr, line));
        stmts.add(
                HirAdContext.def(
                        span,
                        HirAdContext.scalarBin(
                                HirExpr.BinaryOp.SUB, vPlusD, vMinusD, PrimitiveKind.DOUBLE, line),
                        line));
        stmts.add(HirAdContext.def(ad, adDExpr, line));
        HirExpr fdExpr =
                new HirExpr.If(
                        HirAdContext.scalarCmp(
                                HirExpr.BinaryOp.NEQ,
                                HirAdContext.varRead(span, line),
                                HirAdContext.constDouble(0.0, line),
                                PrimitiveKind.DOUBLE,
                                line),
                        HirAdContext.scalarBin(
                                HirExpr.BinaryOp.DIV,
                                HirAdContext.scalarBin(
                                        HirExpr.BinaryOp.SUB,
                                        HirAdContext.varRead(fp, line),
                                        HirAdContext.varRead(fm, line),
                                        PrimitiveKind.DOUBLE,
                                        line),
                                HirAdContext.varRead(span, line),
                                PrimitiveKind.DOUBLE,
                                line),
                        HirAdContext.constDouble(0.0, line),
                        HirAdContext.meta(line, PrimitiveKind.DOUBLE));
        stmts.add(HirAdContext.def(fd, fdExpr, line));
        HirExpr diff =
                HirAdContext.mathAbs(
                        HirAdContext.scalarBin(
                                HirExpr.BinaryOp.SUB,
                                HirAdContext.varRead(ad, line),
                                HirAdContext.varRead(fd, line),
                                PrimitiveKind.DOUBLE,
                                line),
                        line);
        HirExpr tol =
                HirAdContext.scalarBin(
                        HirExpr.BinaryOp.ADD,
                        atolD,
                        HirAdContext.scalarBin(
                                HirExpr.BinaryOp.MUL,
                                rtolD,
                                HirAdContext.mathMax(
                                        HirAdContext.mathAbs(HirAdContext.varRead(ad, line), line),
                                        HirAdContext.mathAbs(HirAdContext.varRead(fd, line), line),
                                        line),
                                PrimitiveKind.DOUBLE,
                                line),
                        PrimitiveKind.DOUBLE,
                        line);
        HirExpr notOk =
                new HirExpr.Unary(
                        HirExpr.UnaryOp.NOT,
                        HirAdContext.scalarCmp(
                                HirExpr.BinaryOp.LTE, diff, tol, PrimitiveKind.DOUBLE, line),
                        null,
                        HirAdContext.meta(line, PrimitiveKind.BOOL));
        stmts.add(
                new HirExpr.If(
                        notOk,
                        new HirExpr.Return(
                                HirAdContext.constBool(false, line),
                                HirAdContext.meta(line, PrimitiveKind.BOOL)),
                        HirAdContext.constNull(line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));
    }
}
