package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.Kind;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirVar;

/**
 * Lowers static parameter-tree combinators ({@code zerosLike}..{@code zipLeaves4}) and {@code
 * stopGradient} into standard typed {@link HirExpr} and {@code TensorOp} nodes ({@code BIP107-I3}).
 */
final class HirTreeIntrinsicLowerer {

    private HirTreeIntrinsicLowerer() {}

    static HirExpr lowerTreeOp(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            AutogradPlan plan,
            List<HirExpr> args,
            PrimitiveKind targetKind,
            int line) {
        List<HirExpr> stmts = new ArrayList<>();
        Kind kind = plan.kind();
        HirVar[] argVars = new HirVar[args.size()];
        for (int i = 0; i < args.size(); i++) {
            HirExpr a = args.get(i);
            HirVar av = ctx.freshVar(ownerId, "$ta", a.meta().kind(), false, ownerVars);
            stmts.add(ctx.constant(av, a, line));
            argVars[i] = av;
        }

        ParamTreeNode tree = plan.paramTree();
        HirExpr result =
                switch (kind) {
                    case TREE_ZEROS_LIKE ->
                            buildZerosOrOnes(
                                    ctx,
                                    ownerId,
                                    ownerVars,
                                    tree,
                                    HirAdContext.varRead(argVars[0], line),
                                    false,
                                    line);
                    case TREE_ONES_LIKE ->
                            buildZerosOrOnes(
                                    ctx,
                                    ownerId,
                                    ownerVars,
                                    tree,
                                    HirAdContext.varRead(argVars[0], line),
                                    true,
                                    line);
                    case TREE_ADD, TREE_SUB, TREE_MUL, TREE_MAX ->
                            buildZipFixed(
                                    ctx,
                                    ownerId,
                                    ownerVars,
                                    tree,
                                    List.of(
                                            HirAdContext.varRead(argVars[0], line),
                                            HirAdContext.varRead(argVars[1], line)),
                                    sameShapes(
                                            ctx,
                                            ownerId,
                                            ownerVars,
                                            line,
                                            (ln, ls) ->
                                                    applyBinaryLeaf(
                                                            kind, ln, ls.get(0), ls.get(1), line)),
                                    line);
                    case TREE_SCALE -> {
                        HirExpr alpha = HirAdContext.varRead(argVars[1], line);
                        yield buildMapFixed(
                                ctx,
                                ownerId,
                                ownerVars,
                                tree,
                                HirAdContext.varRead(argVars[0], line),
                                (ln, lf) -> applyScaleLeaf(ln, lf, alpha, line),
                                line);
                    }
                    case TREE_CLAMP -> {
                        HirExpr lo = HirAdContext.varRead(argVars[1], line);
                        HirExpr hi = HirAdContext.varRead(argVars[2], line);
                        yield buildMapFixed(
                                ctx,
                                ownerId,
                                ownerVars,
                                tree,
                                HirAdContext.varRead(argVars[0], line),
                                (ln, lf) -> applyClampLeaf(ln, lf, lo, hi, line),
                                line);
                    }
                    case TREE_AXPBY -> {
                        HirExpr alpha = HirAdContext.varRead(argVars[1], line);
                        HirExpr beta = HirAdContext.varRead(argVars[3], line);
                        yield buildZipFixed(
                                ctx,
                                ownerId,
                                ownerVars,
                                tree,
                                List.of(
                                        HirAdContext.varRead(argVars[0], line),
                                        HirAdContext.varRead(argVars[2], line)),
                                sameShapes(
                                        ctx,
                                        ownerId,
                                        ownerVars,
                                        line,
                                        (ln, ls) ->
                                                applyAxpbyLeaf(
                                                        ln, ls.get(0), alpha, ls.get(1), beta,
                                                        line)),
                                line);
                    }
                    case TREE_EMA_SQ -> {
                        HirExpr beta = HirAdContext.varRead(argVars[1], line);
                        yield buildZipFixed(
                                ctx,
                                ownerId,
                                ownerVars,
                                tree,
                                List.of(
                                        HirAdContext.varRead(argVars[0], line),
                                        HirAdContext.varRead(argVars[2], line)),
                                sameShapes(
                                        ctx,
                                        ownerId,
                                        ownerVars,
                                        line,
                                        (ln, ls) ->
                                                applyEmaSqLeaf(
                                                        ln, ls.get(0), beta, ls.get(1), line)),
                                line);
                    }
                    case TREE_ADAM_STEP -> {
                        HirExpr pScale = HirAdContext.varRead(argVars[1], line);
                        HirExpr stepScale = HirAdContext.varRead(argVars[4], line);
                        HirExpr invBc2Sqrt = HirAdContext.varRead(argVars[5], line);
                        HirExpr eps = HirAdContext.varRead(argVars[6], line);
                        yield buildZipFixed(
                                ctx,
                                ownerId,
                                ownerVars,
                                tree,
                                List.of(
                                        HirAdContext.varRead(argVars[0], line),
                                        HirAdContext.varRead(argVars[2], line),
                                        HirAdContext.varRead(argVars[3], line)),
                                sameShapes(
                                        ctx,
                                        ownerId,
                                        ownerVars,
                                        line,
                                        (ln, ls) ->
                                                applyAdamStepLeaf(
                                                        ln,
                                                        ls.get(0),
                                                        pScale,
                                                        ls.get(1),
                                                        ls.get(2),
                                                        stepScale,
                                                        invBc2Sqrt,
                                                        eps,
                                                        line)),
                                line);
                    }
                    case TREE_SUM_SQ -> {
                        HirVar acc =
                                ctx.freshVar(
                                        ownerId, "$sumSq", PrimitiveKind.DOUBLE, true, ownerVars);
                        stmts.add(HirAdContext.def(acc, HirAdContext.constDouble(0.0, line), line));
                        appendSumSq(
                                ctx,
                                ownerId,
                                ownerVars,
                                tree,
                                HirAdContext.varRead(argVars[0], line),
                                acc,
                                stmts,
                                line);
                        yield HirAdContext.varRead(acc, line);
                    }
                    case TREE_MAP_LEAVES,
                            TREE_ZIP_LEAVES_2,
                            TREE_ZIP_LEAVES_3,
                            TREE_ZIP_LEAVES_4 -> {
                        int arity =
                                switch (kind) {
                                    case TREE_MAP_LEAVES -> 1;
                                    case TREE_ZIP_LEAVES_2 -> 2;
                                    case TREE_ZIP_LEAVES_3 -> 3;
                                    default -> 4;
                                };
                        List<HirExpr> treeExprs = new ArrayList<>(arity);
                        for (int i = 0; i < arity; i++) {
                            treeExprs.add(HirAdContext.varRead(argVars[i], line));
                        }
                        HirExpr cbExpr = HirAdContext.varRead(argVars[arity], line);
                        HirFunction directCb = ctx.resolveCallback(args.get(arity), arity);
                        yield buildZipFixed(
                                ctx,
                                ownerId,
                                ownerVars,
                                tree,
                                treeExprs,
                                sameShapes(
                                        ctx,
                                        ownerId,
                                        ownerVars,
                                        line,
                                        (ln, ls) ->
                                                applyUserLeafCallback(
                                                        ctx, ownerId, ownerVars, ln, ls, cbExpr,
                                                        directCb, line)),
                                line);
                    }
                    default -> throw new IllegalStateException("Unexpected tree op: " + kind);
                };
        stmts.add(HirAdContext.coerceToKind(result, targetKind, line));
        return HirAdContext.block(stmts, List.of(), targetKind, line);
    }

    static HirExpr buildTreeAdd(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            ParamTreeNode tree,
            HirExpr a,
            HirExpr b,
            int line) {
        return buildZipFixed(
                ctx,
                ownerId,
                ownerVars,
                tree,
                List.of(a, b),
                (ln, ls) -> applyBinaryLeaf(Kind.TREE_ADD, ln, ls.get(0), ls.get(1), line),
                line);
    }

    /** Checks at run time that tensors have the same shape where the type leaves it open. */
    private static ZipLeafFn sameShapes(
            HirAdContext ctx, int ownerId, List<HirVar> ownerVars, int line, ZipLeafFn combine) {
        return (node, leaves) -> {
            if (!(node instanceof ParamTreeNode.FloatTensorLeaf leaf) || isKnown(leaf.shape())) {
                return combine.apply(node, leaves);
            }
            List<HirExpr> stmts = new ArrayList<>();
            List<HirVar> vars = bindTreeVars(ctx, ownerId, ownerVars, leaves, "$leaf", stmts, line);
            List<HirExpr> reads = new ArrayList<>(vars.size());
            for (HirVar v : vars) {
                reads.add(HirAdContext.varRead(v, line));
                if (v != vars.get(0)) {
                    appendTensorShapeMatchAssert(
                            ctx,
                            ownerId,
                            ownerVars,
                            reads.get(0),
                            HirAdContext.varRead(v, line),
                            stmts,
                            line);
                }
            }
            stmts.add(combine.apply(node, reads));
            return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
        };
    }

    private static boolean isKnown(TensorShape shape) {
        return shape != null
                && shape.isFixedRank()
                && shape.items().stream()
                        .noneMatch(i ->
                                i instanceof TensorShape.ShapeItem.Axis a
                                        && a.dim() instanceof TensorShape.DimExpr.Dyn);
    }

    @FunctionalInterface
    interface UnaryLeafFn {
        HirExpr apply(ParamTreeNode leafNode, HirExpr leafVal);
    }

    @FunctionalInterface
    interface ZipLeafFn {
        HirExpr apply(ParamTreeNode leafNode, List<HirExpr> leafVals);
    }

    static HirExpr buildZerosOrOnes(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            ParamTreeNode node,
            HirExpr valExpr,
            boolean ones,
            int line) {
        return buildMapFixed(
                ctx,
                ownerId,
                ownerVars,
                node,
                valExpr,
                (leafNode, leaf) ->
                        switch (leafNode) {
                            case ParamTreeNode.FloatScalarLeaf s ->
                                    HirAdContext.constFloatScalar(ones ? 1.0 : 0.0, s.kind(), line);
                            case ParamTreeNode.FloatTensorLeaf t ->
                                    ones
                                            ? HirAdContext.tensorOnesLike(
                                                    leaf, t.elemKind(), t.shape(), line)
                                            : HirAdContext.tensorZerosLike(
                                                    leaf, t.elemKind(), t.shape(), line);
                            default -> leaf;
                        },
                line);
    }

    static HirExpr buildCopy(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            ParamTreeNode node,
            HirExpr value,
            int line) {
        return buildMapFixed(ctx, ownerId, ownerVars, node, value, (_, leaf) -> leaf, line);
    }

    private static HirExpr buildMapFixed(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            ParamTreeNode node,
            HirExpr valExpr,
            UnaryLeafFn leafFn,
            int line) {
        return buildZipFixed(
                ctx,
                ownerId,
                ownerVars,
                node,
                List.of(valExpr),
                (ln, ls) -> leafFn.apply(ln, ls.get(0)),
                line);
    }

    static HirExpr buildZipFixed(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            ParamTreeNode node,
            List<HirExpr> trees,
            ZipLeafFn leafFn,
            int line) {
        return switch (node) {
            case ParamTreeNode.FloatScalarLeaf s -> {
                List<HirExpr> unboxed = new ArrayList<>(trees.size());
                for (HirExpr te : trees) {
                    unboxed.add(HirAdContext.coerceToKind(te, s.kind(), line));
                }
                yield leafFn.apply(node, unboxed);
            }
            case ParamTreeNode.FloatTensorLeaf _ -> leafFn.apply(node, trees);
            case ParamTreeNode.PassiveLeaf _ -> trees.get(0);
            case ParamTreeNode.NullableNode nn -> {
                List<HirExpr> stmts = new ArrayList<>();
                List<HirVar> tVars = new ArrayList<>(trees.size());
                List<HirExpr> nonNullReads = new ArrayList<>(trees.size());
                for (HirExpr te : trees) {
                    HirVar tv = ctx.freshVar(ownerId, "$opt", PrimitiveKind.NONE, false, ownerVars);
                    stmts.add(HirAdContext.def(tv, te, line));
                    tVars.add(tv);
                    nonNullReads.add(HirAdContext.varRead(tv, line));
                }
                List<HirExpr> thenStmts = new ArrayList<>();
                List<HirExpr> elseStmts = new ArrayList<>();
                for (int i = 1; i < tVars.size(); i++) {
                    thenStmts.add(
                            new HirExpr.If(
                                    HirAdContext.refEqNull(
                                            HirAdContext.varRead(tVars.get(i), line), line),
                                    HirAdContext.throwMsg(
                                            "Parameter tree nullability mismatch across tree arguments",
                                            PrimitiveKind.NONE,
                                            line),
                                    HirAdContext.constNull(line),
                                    HirAdContext.meta(line, PrimitiveKind.NONE)));
                    elseStmts.add(
                            new HirExpr.If(
                                    HirAdContext.refNeqNull(
                                            HirAdContext.varRead(tVars.get(i), line), line),
                                    HirAdContext.throwMsg(
                                            "Parameter tree nullability mismatch across tree arguments",
                                            PrimitiveKind.NONE,
                                            line),
                                    HirAdContext.constNull(line),
                                    HirAdContext.meta(line, PrimitiveKind.NONE)));
                }
                PrimitiveKind innerKind = nn.inner().storageKind();
                List<HirExpr> innerReads = new ArrayList<>(nonNullReads.size());
                for (HirExpr nr : nonNullReads) {
                    innerReads.add(HirAdContext.coerceToKind(nr, innerKind, line));
                }
                thenStmts.add(
                        HirAdContext.coerceToKind(
                                buildZipFixed(
                                        ctx,
                                        ownerId,
                                        ownerVars,
                                        nn.inner(),
                                        innerReads,
                                        leafFn,
                                        line),
                                PrimitiveKind.NONE,
                                line));
                elseStmts.add(HirAdContext.constNull(line));
                stmts.add(
                        new HirExpr.If(
                                HirAdContext.refNeqNull(
                                        HirAdContext.varRead(tVars.get(0), line), line),
                                HirAdContext.block(thenStmts, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.block(elseStmts, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
                yield HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
            }
            case ParamTreeNode.TupleNode tup -> {
                List<HirExpr> stmts = new ArrayList<>();
                List<HirVar> tVars =
                        bindTreeVars(ctx, ownerId, ownerVars, trees, "$tup", stmts, line);
                List<HirExpr> outElems = new ArrayList<>(tup.elements().size());
                for (int i = 0; i < tup.elements().size(); i++) {
                    ParamTreeNode childNode = tup.elements().get(i);
                    PrimitiveKind ck = childNode.storageKind();
                    List<HirExpr> childTrees = new ArrayList<>(tVars.size());
                    for (HirVar tv : tVars) {
                        childTrees.add(
                                HirAdContext.tupleGet(HirAdContext.varRead(tv, line), i, ck, line));
                    }
                    outElems.add(
                            buildZipFixed(
                                    ctx, ownerId, ownerVars, childNode, childTrees, leafFn, line));
                }
                stmts.add(HirAdContext.tupleCreate(outElems, line));
                yield HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
            }
            case ParamTreeNode.RecordNode rec -> {
                List<HirExpr> stmts = new ArrayList<>();
                List<HirVar> tVars =
                        bindTreeVars(ctx, ownerId, ownerVars, trees, "$rec", stmts, line);
                List<HirExpr> outFields = new ArrayList<>(rec.fields().size());
                for (int i = 0; i < rec.fields().size(); i++) {
                    ParamTreeNode childNode = rec.fields().get(i);
                    List<HirExpr> childTrees = new ArrayList<>(tVars.size());
                    for (HirVar tv : tVars) {
                        childTrees.add(
                                ctx.recordFieldGet(rec, HirAdContext.varRead(tv, line), i, line));
                    }
                    outFields.add(
                            buildZipFixed(
                                    ctx, ownerId, ownerVars, childNode, childTrees, leafFn, line));
                }
                stmts.add(
                        ctx.recordConstruct(
                                rec, HirAdContext.varRead(tVars.get(0), line), outFields, line));
                yield HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
            }
            case ParamTreeNode.ListNode ln -> {
                List<HirExpr> stmts = new ArrayList<>();
                List<HirVar> tVars =
                        bindTreeVars(ctx, ownerId, ownerVars, trees, "$lst", stmts, line);
                HirVar lenVar = ctx.freshVar(ownerId, "$len", PrimitiveKind.INT, false, ownerVars);
                stmts.add(
                        HirAdContext.def(
                                lenVar,
                                HirAdContext.listSize(
                                        HirAdContext.varRead(tVars.get(0), line), line),
                                line));
                for (int k = 1; k < tVars.size(); k++) {
                    stmts.add(
                            new HirExpr.If(
                                    HirAdContext.intBin(
                                            HirExpr.BinaryOp.NEQ,
                                            HirAdContext.listSize(
                                                    HirAdContext.varRead(tVars.get(k), line), line),
                                            HirAdContext.varRead(lenVar, line),
                                            line),
                                    HirAdContext.throwMsg(
                                            "Parameter tree list length mismatch",
                                            PrimitiveKind.NONE,
                                            line),
                                    HirAdContext.constNull(line),
                                    HirAdContext.meta(line, PrimitiveKind.NONE)));
                }
                HirVar outVar =
                        ctx.freshVar(ownerId, "$outLst", PrimitiveKind.NONE, false, ownerVars);
                HirVar idxVar = ctx.freshVar(ownerId, "$li", PrimitiveKind.INT, true, ownerVars);
                stmts.add(HirAdContext.def(outVar, HirAdContext.listNewEmpty(line), line));
                stmts.add(HirAdContext.def(idxVar, HirAdContext.constInt(0, line), line));
                PrimitiveKind ek = ln.element().storageKind();
                List<HirExpr> elemReads = new ArrayList<>(tVars.size());
                for (HirVar tv : tVars) {
                    elemReads.add(
                            HirAdContext.listGet(
                                    HirAdContext.varRead(tv, line),
                                    HirAdContext.varRead(idxVar, line),
                                    ek,
                                    line));
                }
                HirExpr mapped =
                        buildZipFixed(
                                ctx, ownerId, ownerVars, ln.element(), elemReads, leafFn, line);
                List<HirExpr> loopBody =
                        List.of(
                                HirAdContext.listAdd(
                                        HirAdContext.varRead(outVar, line), mapped, line),
                                HirAdContext.assign(
                                        idxVar,
                                        HirAdContext.intBin(
                                                HirExpr.BinaryOp.ADD,
                                                HirAdContext.varRead(idxVar, line),
                                                HirAdContext.constInt(1, line),
                                                line),
                                        line));
                stmts.add(
                        new HirExpr.While(
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.LT,
                                        HirAdContext.varRead(idxVar, line),
                                        HirAdContext.varRead(lenVar, line),
                                        line),
                                HirAdContext.block(loopBody, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
                stmts.add(HirAdContext.varRead(outVar, line));
                yield HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
            }
            case ParamTreeNode.ArrayNode an -> {
                List<HirExpr> stmts = new ArrayList<>();
                List<HirVar> tVars =
                        bindTreeVars(ctx, ownerId, ownerVars, trees, "$arr", stmts, line);
                HirVar lenVar = ctx.freshVar(ownerId, "$alen", PrimitiveKind.INT, false, ownerVars);
                stmts.add(
                        HirAdContext.def(
                                lenVar,
                                ctx.arraySize(
                                        an.arrayType(),
                                        HirAdContext.varRead(tVars.get(0), line),
                                        line),
                                line));
                for (int k = 1; k < tVars.size(); k++) {
                    stmts.add(
                            new HirExpr.If(
                                    HirAdContext.intBin(
                                            HirExpr.BinaryOp.NEQ,
                                            ctx.arraySize(
                                                    an.arrayType(),
                                                    HirAdContext.varRead(tVars.get(k), line),
                                                    line),
                                            HirAdContext.varRead(lenVar, line),
                                            line),
                                    HirAdContext.throwMsg(
                                            "Parameter tree array length mismatch",
                                            PrimitiveKind.NONE,
                                            line),
                                    HirAdContext.constNull(line),
                                    HirAdContext.meta(line, PrimitiveKind.NONE)));
                }
                HirVar outVar =
                        ctx.freshVar(ownerId, "$outArr", PrimitiveKind.NONE, false, ownerVars);
                HirVar idxVar = ctx.freshVar(ownerId, "$ai", PrimitiveKind.INT, true, ownerVars);
                stmts.add(
                        HirAdContext.def(
                                outVar,
                                ctx.arrayNewOfSize(
                                        an.arrayType(), HirAdContext.varRead(lenVar, line), line),
                                line));
                stmts.add(HirAdContext.def(idxVar, HirAdContext.constInt(0, line), line));
                List<HirExpr> elemReads = new ArrayList<>(tVars.size());
                for (HirVar tv : tVars) {
                    elemReads.add(
                            ctx.arrayGet(
                                    an.arrayType(),
                                    HirAdContext.varRead(tv, line),
                                    HirAdContext.varRead(idxVar, line),
                                    line));
                }
                HirExpr mapped =
                        buildZipFixed(
                                ctx, ownerId, ownerVars, an.element(), elemReads, leafFn, line);
                List<HirExpr> loopBody =
                        List.of(
                                ctx.arraySet(
                                        an.arrayType(),
                                        HirAdContext.varRead(outVar, line),
                                        HirAdContext.varRead(idxVar, line),
                                        mapped,
                                        line),
                                HirAdContext.assign(
                                        idxVar,
                                        HirAdContext.intBin(
                                                HirExpr.BinaryOp.ADD,
                                                HirAdContext.varRead(idxVar, line),
                                                HirAdContext.constInt(1, line),
                                                line),
                                        line));
                stmts.add(
                        new HirExpr.While(
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.LT,
                                        HirAdContext.varRead(idxVar, line),
                                        HirAdContext.varRead(lenVar, line),
                                        line),
                                HirAdContext.block(loopBody, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
                stmts.add(HirAdContext.varRead(outVar, line));
                yield HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
            }
            case ParamTreeNode.DynamicTreeNode _ -> throw new IllegalStateException("Template");
        };
    }

    private static List<HirVar> bindTreeVars(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            List<HirExpr> exprs,
            String stem,
            List<HirExpr> stmts,
            int line) {
        List<HirVar> out = new ArrayList<>(exprs.size());
        for (HirExpr e : exprs) {
            if (e instanceof HirExpr.VarRead vr && !vr.var().mutable()) {
                out.add(vr.var());
            } else {
                HirVar v = ctx.freshVar(ownerId, stem, PrimitiveKind.NONE, false, ownerVars);
                stmts.add(HirAdContext.def(v, e, line));
                out.add(v);
            }
        }
        return out;
    }

    static HirExpr applyBinaryLeaf(Kind kind, ParamTreeNode leaf, HirExpr a, HirExpr b, int line) {
        String op =
                switch (kind) {
                    case TREE_ADD -> "ADD";
                    case TREE_SUB -> "SUB";
                    case TREE_MUL -> "MUL";
                    case TREE_MAX -> "MAX";
                    default -> throw new IllegalArgumentException(kind.toString());
                };
        if (leaf instanceof ParamTreeNode.FloatScalarLeaf s) {
            PrimitiveKind pk = s.kind();
            if ("MAX".equals(op)) {
                return HirAdContext.coerceToKind(HirAdContext.mathMax(a, b, line), pk, line);
            }
            HirExpr.BinaryOp bop =
                    switch (op) {
                        case "ADD" -> HirExpr.BinaryOp.ADD;
                        case "SUB" -> HirExpr.BinaryOp.SUB;
                        default -> HirExpr.BinaryOp.MUL;
                    };
            return HirAdContext.scalarBin(bop, a, b, pk, line);
        }
        ParamTreeNode.FloatTensorLeaf t = (ParamTreeNode.FloatTensorLeaf) leaf;
        return HirAdContext.tensorBinary(
                op, a, b, HirAdContext.dtypeNameOf(t.elemKind()), t.shape(), null, null, line);
    }

    private static HirExpr applyScaleLeaf(
            ParamTreeNode leaf, HirExpr x, HirExpr alphaDouble, int line) {
        if (leaf instanceof ParamTreeNode.FloatScalarLeaf s) {
            return HirAdContext.scalarBin(
                    HirExpr.BinaryOp.MUL,
                    x,
                    HirAdContext.coerceToKind(alphaDouble, s.kind(), line),
                    s.kind(),
                    line);
        }
        ParamTreeNode.FloatTensorLeaf t = (ParamTreeNode.FloatTensorLeaf) leaf;
        return HirAdContext.tensorBinaryScalar(
                "MUL",
                x,
                HirAdContext.coerceToKind(alphaDouble, t.elemKind(), line),
                HirAdContext.dtypeNameOf(t.elemKind()),
                false,
                line);
    }

    private static HirExpr applyClampLeaf(
            ParamTreeNode leaf, HirExpr x, HirExpr loDouble, HirExpr hiDouble, int line) {
        if (leaf instanceof ParamTreeNode.FloatScalarLeaf s) {
            return HirAdContext.coerceToKind(
                    HirAdContext.mathMin(HirAdContext.mathMax(x, loDouble, line), hiDouble, line),
                    s.kind(),
                    line);
        }
        ParamTreeNode.FloatTensorLeaf t = (ParamTreeNode.FloatTensorLeaf) leaf;
        return HirAdContext.tensorClamp(
                x, loDouble, hiDouble, HirAdContext.dtypeNameOf(t.elemKind()), line);
    }

    private static HirExpr applyAxpbyLeaf(
            ParamTreeNode leaf, HirExpr a, HirExpr alphaD, HirExpr b, HirExpr betaD, int line) {
        if (leaf instanceof ParamTreeNode.FloatScalarLeaf s) {
            PrimitiveKind pk = s.kind();
            HirExpr t1 =
                    HirAdContext.scalarBin(
                            HirExpr.BinaryOp.MUL,
                            a,
                            HirAdContext.coerceToKind(alphaD, pk, line),
                            pk,
                            line);
            HirExpr t2 =
                    HirAdContext.scalarBin(
                            HirExpr.BinaryOp.MUL,
                            b,
                            HirAdContext.coerceToKind(betaD, pk, line),
                            pk,
                            line);
            return HirAdContext.scalarBin(HirExpr.BinaryOp.ADD, t1, t2, pk, line);
        }
        ParamTreeNode.FloatTensorLeaf t = (ParamTreeNode.FloatTensorLeaf) leaf;
        PrimitiveKind ek = t.elemKind();
        String dt = HirAdContext.dtypeNameOf(ek);
        HirExpr t1 =
                HirAdContext.tensorBinaryScalar(
                        "MUL", a, HirAdContext.coerceToKind(alphaD, ek, line), dt, false, line);
        HirExpr t2 =
                HirAdContext.tensorBinaryScalar(
                        "MUL", b, HirAdContext.coerceToKind(betaD, ek, line), dt, false, line);
        return HirAdContext.tensorBinary("ADD", t1, t2, dt, t.shape(), null, null, line);
    }

    private static HirExpr applyEmaSqLeaf(
            ParamTreeNode leaf, HirExpr v, HirExpr betaD, HirExpr g, int line) {
        HirExpr oneMinusBeta =
                HirAdContext.scalarBin(
                        HirExpr.BinaryOp.SUB,
                        HirAdContext.constDouble(1.0, line),
                        betaD,
                        PrimitiveKind.DOUBLE,
                        line);
        if (leaf instanceof ParamTreeNode.FloatScalarLeaf s) {
            HirExpr gSq = HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, g, g, s.kind(), line);
            return applyAxpbyLeaf(leaf, v, betaD, gSq, oneMinusBeta, line);
        }
        ParamTreeNode.FloatTensorLeaf t = (ParamTreeNode.FloatTensorLeaf) leaf;
        String dt = HirAdContext.dtypeNameOf(t.elemKind());
        HirExpr gSq = HirAdContext.tensorBinary("MUL", g, g, dt, t.shape(), null, null, line);
        return applyAxpbyLeaf(leaf, v, betaD, gSq, oneMinusBeta, line);
    }

    private static HirExpr applyAdamStepLeaf(
            ParamTreeNode leaf,
            HirExpr p,
            HirExpr pScaleD,
            HirExpr m,
            HirExpr v,
            HirExpr stepScaleD,
            HirExpr invBc2SqrtD,
            HirExpr epsD,
            int line) {
        if (leaf instanceof ParamTreeNode.FloatScalarLeaf s) {
            HirExpr pD = HirAdContext.coerceToKind(p, PrimitiveKind.DOUBLE, line);
            HirExpr mD = HirAdContext.coerceToKind(m, PrimitiveKind.DOUBLE, line);
            HirExpr vD = HirAdContext.coerceToKind(v, PrimitiveKind.DOUBLE, line);
            HirExpr denom =
                    HirAdContext.scalarBin(
                            HirExpr.BinaryOp.ADD,
                            HirAdContext.scalarBin(
                                    HirExpr.BinaryOp.MUL,
                                    HirAdContext.mathSqrt(vD, line),
                                    invBc2SqrtD,
                                    PrimitiveKind.DOUBLE,
                                    line),
                            epsD,
                            PrimitiveKind.DOUBLE,
                            line);
            HirExpr step =
                    HirAdContext.scalarBin(
                            HirExpr.BinaryOp.MUL,
                            stepScaleD,
                            HirAdContext.scalarBin(
                                    HirExpr.BinaryOp.DIV, mD, denom, PrimitiveKind.DOUBLE, line),
                            PrimitiveKind.DOUBLE,
                            line);
            HirExpr updated =
                    HirAdContext.scalarBin(
                            HirExpr.BinaryOp.ADD,
                            HirAdContext.scalarBin(
                                    HirExpr.BinaryOp.MUL, pD, pScaleD, PrimitiveKind.DOUBLE, line),
                            step,
                            PrimitiveKind.DOUBLE,
                            line);
            return HirAdContext.coerceToKind(updated, s.kind(), line);
        }
        ParamTreeNode.FloatTensorLeaf t = (ParamTreeNode.FloatTensorLeaf) leaf;
        PrimitiveKind ek = t.elemKind();
        String dt = HirAdContext.dtypeNameOf(ek);
        HirExpr pTerm =
                HirAdContext.tensorBinaryScalar(
                        "MUL", p, HirAdContext.coerceToKind(pScaleD, ek, line), dt, false, line);
        HirExpr vSqrt = HirAdContext.tensorUnary("SQRT", v, dt, line);
        HirExpr denom =
                HirAdContext.tensorBinaryScalar(
                        "ADD",
                        HirAdContext.tensorBinaryScalar(
                                "MUL",
                                vSqrt,
                                HirAdContext.coerceToKind(invBc2SqrtD, ek, line),
                                dt,
                                false,
                                line),
                        HirAdContext.coerceToKind(epsD, ek, line),
                        dt,
                        false,
                        line);
        HirExpr ratio = HirAdContext.tensorBinary("DIV", m, denom, dt, t.shape(), null, null, line);
        HirExpr step =
                HirAdContext.tensorBinaryScalar(
                        "MUL",
                        ratio,
                        HirAdContext.coerceToKind(stepScaleD, ek, line),
                        dt,
                        false,
                        line);
        return HirAdContext.tensorBinary("ADD", pTerm, step, dt, t.shape(), null, null, line);
    }

    private static void appendSumSq(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            ParamTreeNode node,
            HirExpr val,
            HirVar acc,
            List<HirExpr> stmts,
            int line) {
        switch (node) {
            case ParamTreeNode.PassiveLeaf _ -> {}
            case ParamTreeNode.FloatScalarLeaf s -> {
                HirVar dv = ctx.freshVar(ownerId, "$leafD", PrimitiveKind.DOUBLE, false, ownerVars);
                stmts.add(
                        HirAdContext.def(
                                dv,
                                HirAdContext.coerceToKind(
                                        HirAdContext.coerceToKind(val, s.kind(), line),
                                        PrimitiveKind.DOUBLE,
                                        line),
                                line));
                HirExpr sq =
                        HirAdContext.scalarBin(
                                HirExpr.BinaryOp.MUL,
                                HirAdContext.varRead(dv, line),
                                HirAdContext.varRead(dv, line),
                                PrimitiveKind.DOUBLE,
                                line);
                stmts.add(
                        HirAdContext.assign(
                                acc,
                                HirAdContext.scalarBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(acc, line),
                                        sq,
                                        PrimitiveKind.DOUBLE,
                                        line),
                                line));
            }
            case ParamTreeNode.FloatTensorLeaf t -> {
                HirVar tv = ctx.freshVar(ownerId, "$tLeaf", PrimitiveKind.NONE, false, ownerVars);
                stmts.add(HirAdContext.def(tv, val, line));
                HirExpr dTensor =
                        t.elemKind() == PrimitiveKind.DOUBLE
                                ? HirAdContext.varRead(tv, line)
                                : HirAdContext.tensorCast(
                                        HirAdContext.varRead(tv, line), "double", line);
                HirVar dVar = ctx.freshVar(ownerId, "$tDbl", PrimitiveKind.NONE, false, ownerVars);
                stmts.add(HirAdContext.def(dVar, dTensor, line));
                HirExpr sq =
                        HirAdContext.tensorBinary(
                                "MUL",
                                HirAdContext.varRead(dVar, line),
                                HirAdContext.varRead(dVar, line),
                                "double",
                                t.shape(),
                                null,
                                null,
                                line);
                HirExpr item =
                        HirAdContext.tensorItem(
                                HirAdContext.tensorReduce("SUM", sq, null, false, "double", line),
                                PrimitiveKind.DOUBLE,
                                line);
                stmts.add(
                        HirAdContext.assign(
                                acc,
                                HirAdContext.scalarBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(acc, line),
                                        item,
                                        PrimitiveKind.DOUBLE,
                                        line),
                                line));
            }
            case ParamTreeNode.NullableNode nn -> {
                HirVar opt = ctx.freshVar(ownerId, "$optS", PrimitiveKind.NONE, false, ownerVars);
                stmts.add(HirAdContext.def(opt, val, line));
                List<HirExpr> thenBody = new ArrayList<>();
                appendSumSq(
                        ctx,
                        ownerId,
                        ownerVars,
                        nn.inner(),
                        HirAdContext.coerceToKind(
                                HirAdContext.varRead(opt, line), nn.inner().storageKind(), line),
                        acc,
                        thenBody,
                        line);
                stmts.add(
                        new HirExpr.If(
                                HirAdContext.refNeqNull(HirAdContext.varRead(opt, line), line),
                                HirAdContext.block(thenBody, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.constNull(line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
            }
            case ParamTreeNode.TupleNode tup -> {
                HirVar tv = ctx.freshVar(ownerId, "$tupS", PrimitiveKind.NONE, false, ownerVars);
                stmts.add(HirAdContext.def(tv, val, line));
                for (int i = 0; i < tup.elements().size(); i++) {
                    ParamTreeNode ch = tup.elements().get(i);
                    appendSumSq(
                            ctx,
                            ownerId,
                            ownerVars,
                            ch,
                            HirAdContext.tupleGet(
                                    HirAdContext.varRead(tv, line), i, ch.storageKind(), line),
                            acc,
                            stmts,
                            line);
                }
            }
            case ParamTreeNode.RecordNode rec -> {
                HirVar rv = ctx.freshVar(ownerId, "$recS", PrimitiveKind.NONE, false, ownerVars);
                stmts.add(HirAdContext.def(rv, val, line));
                for (int i = 0; i < rec.fields().size(); i++) {
                    appendSumSq(
                            ctx,
                            ownerId,
                            ownerVars,
                            rec.fields().get(i),
                            ctx.recordFieldGet(rec, HirAdContext.varRead(rv, line), i, line),
                            acc,
                            stmts,
                            line);
                }
            }
            case ParamTreeNode.ListNode ln -> {
                HirVar lv = ctx.freshVar(ownerId, "$lstS", PrimitiveKind.NONE, false, ownerVars);
                HirVar len = ctx.freshVar(ownerId, "$lstLen", PrimitiveKind.INT, false, ownerVars);
                HirVar idx = ctx.freshVar(ownerId, "$lsi", PrimitiveKind.INT, true, ownerVars);
                stmts.add(HirAdContext.def(lv, val, line));
                stmts.add(
                        HirAdContext.def(
                                len,
                                HirAdContext.listSize(HirAdContext.varRead(lv, line), line),
                                line));
                stmts.add(HirAdContext.def(idx, HirAdContext.constInt(0, line), line));
                List<HirExpr> body = new ArrayList<>();
                appendSumSq(
                        ctx,
                        ownerId,
                        ownerVars,
                        ln.element(),
                        HirAdContext.listGet(
                                HirAdContext.varRead(lv, line),
                                HirAdContext.varRead(idx, line),
                                ln.element().storageKind(),
                                line),
                        acc,
                        body,
                        line);
                body.add(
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
                                HirAdContext.block(body, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
            }
            case ParamTreeNode.ArrayNode an -> {
                HirVar av = ctx.freshVar(ownerId, "$arrS", PrimitiveKind.NONE, false, ownerVars);
                HirVar len = ctx.freshVar(ownerId, "$arrLen", PrimitiveKind.INT, false, ownerVars);
                HirVar idx = ctx.freshVar(ownerId, "$asi", PrimitiveKind.INT, true, ownerVars);
                stmts.add(HirAdContext.def(av, val, line));
                stmts.add(
                        HirAdContext.def(
                                len,
                                ctx.arraySize(an.arrayType(), HirAdContext.varRead(av, line), line),
                                line));
                stmts.add(HirAdContext.def(idx, HirAdContext.constInt(0, line), line));
                List<HirExpr> body = new ArrayList<>();
                appendSumSq(
                        ctx,
                        ownerId,
                        ownerVars,
                        an.element(),
                        ctx.arrayGet(
                                an.arrayType(),
                                HirAdContext.varRead(av, line),
                                HirAdContext.varRead(idx, line),
                                line),
                        acc,
                        body,
                        line);
                body.add(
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
                                HirAdContext.block(body, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
            }
            case ParamTreeNode.DynamicTreeNode _ -> throw new IllegalStateException("Template");
        }
    }

    private static HirExpr applyUserLeafCallback(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            ParamTreeNode leafNode,
            List<HirExpr> leaves,
            HirExpr cbExpr,
            HirFunction directCb,
            int line) {
        PrimitiveKind retKind = leafNode.storageKind();
        List<HirExpr> stmts = new ArrayList<>();
        HirVar origVar = null;
        List<HirExpr> callInputs = new ArrayList<>(leaves.size());
        for (int i = 0; i < leaves.size(); i++) {
            HirVar lv = ctx.freshVar(ownerId, "$lf", retKind, false, ownerVars);
            stmts.add(HirAdContext.def(lv, leaves.get(i), line));
            if (i == 0) {
                origVar = lv;
            }
            callInputs.add(HirAdContext.varRead(lv, line));
        }
        HirExpr rawRes = HirAdContext.callFunction(directCb, cbExpr, callInputs, retKind, line);
        if (leafNode instanceof ParamTreeNode.FloatTensorLeaf) {
            HirVar resVar = ctx.freshVar(ownerId, "$mRes", PrimitiveKind.NONE, false, ownerVars);
            stmts.add(HirAdContext.def(resVar, rawRes, line));
            appendTensorShapeMatchAssert(
                    ctx,
                    ownerId,
                    ownerVars,
                    HirAdContext.varRead(origVar, line),
                    HirAdContext.varRead(resVar, line),
                    stmts,
                    line);
            stmts.add(HirAdContext.varRead(resVar, line));
            return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
        }
        stmts.add(HirAdContext.coerceToKind(rawRes, retKind, line));
        return HirAdContext.block(stmts, List.of(), retKind, line);
    }

    static void appendTensorShapeMatchAssert(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            HirExpr orig,
            HirExpr res,
            List<HirExpr> stmts,
            int line) {
        HirVar rk = ctx.freshVar(ownerId, "$rk", PrimitiveKind.INT, false, ownerVars);
        stmts.add(HirAdContext.def(rk, HirAdContext.tensorRank(orig, line), line));
        stmts.add(
                new HirExpr.If(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.NEQ,
                                HirAdContext.tensorRank(res, line),
                                HirAdContext.varRead(rk, line),
                                line),
                        HirAdContext.throwMsg(
                                "Tensor shape mismatch in parameter tree: rank changed",
                                PrimitiveKind.NONE,
                                line),
                        HirAdContext.constNull(line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));
        HirVar ax = ctx.freshVar(ownerId, "$ax", PrimitiveKind.INT, true, ownerVars);
        stmts.add(HirAdContext.def(ax, HirAdContext.constInt(0, line), line));
        List<HirExpr> loop =
                List.of(
                        new HirExpr.If(
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.NEQ,
                                        HirAdContext.tensorDimDynamic(
                                                orig, HirAdContext.varRead(ax, line), line),
                                        HirAdContext.tensorDimDynamic(
                                                res, HirAdContext.varRead(ax, line), line),
                                        line),
                                HirAdContext.throwMsg(
                                        "Tensor shape mismatch in parameter tree: dimension changed",
                                        PrimitiveKind.NONE,
                                        line),
                                HirAdContext.constNull(line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)),
                        HirAdContext.assign(
                                ax,
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(ax, line),
                                        HirAdContext.constInt(1, line),
                                        line),
                                line));
        stmts.add(
                new HirExpr.While(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.LT,
                                HirAdContext.varRead(ax, line),
                                HirAdContext.varRead(rk, line),
                                line),
                        HirAdContext.block(loop, List.of(), PrimitiveKind.NONE, line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));
    }
}
