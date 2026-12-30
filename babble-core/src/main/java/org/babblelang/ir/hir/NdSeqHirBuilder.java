package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.model.SeqCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.common.SourceSpan;

/**
 * Lowers {@link TypedExpr.SeqOp} and multi-index {@link TypedExpr.IndexWrite} into HIR, routing
 * unit-stride rank-1 operations directly to {@link HirIntrinsic.ArrayOp} / {@link
 * HirIntrinsic.SliceOp} so existing SROA and loop-idiom optimizations fire unchanged, while
 * lowering N-D arrays, strided slices, 2-D BLAS, and zero-copy {@code tensor} coercions to {@link
 * HirIntrinsic.NdSeqOp} ({@code BIP108}).
 */
final class NdSeqHirBuilder {
    private static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

    private NdSeqHirBuilder() {}

    static HirExpr lowerSeqOp(HirBuilder b, TypedExpr.SeqOp op) {
        SeqCallPlan plan = op.plan();
        if (plan == null) {
            return new HirExpr.Const(null, b.metaOf(op));
        }
        if (isNullSafe(op, plan)) {
            return lowerNullSafe(b, op, plan);
        }
        HirExpr fast1D = tryLowerRank1FastPath(b, op, plan);
        if (fast1D != null) {
            return fast1D;
        }
        HirExpr recv = op.receiver() != null ? b.lowerExpr(op.receiver()) : null;
        HirFlagSetMeta fsMeta =
                plan.kind() == OpKind.OP_AT ? FlagSetHirBuilder.metaFor(b, plan.elemType()) : null;
        ExprMeta callMeta =
                fsMeta != null ? ExprMeta.of(op.span().line(), PrimitiveKind.NONE) : b.metaOf(op);
        HirExpr ndExpr = lowerPlan(b, op, plan, recv, callMeta);
        return fsMeta != null ? HirExpr.Coerce.unboxFlagSet(ndExpr, fsMeta, b.metaOf(op)) : ndExpr;
    }

    /** A nullable receiver only reaches a call through {@code ?.}; coercions map null to null. */
    private static boolean isNullSafe(TypedExpr.SeqOp op, SeqCallPlan plan) {
        return op.receiver() != null
                && plan.kind() != OpKind.COERCE_TO_TENSOR
                && Type.containsNull(op.receiver().type());
    }

    /** {@code recv?.op(args)}: a null receiver yields null without evaluating the arguments. */
    private static HirExpr lowerNullSafe(HirBuilder b, TypedExpr.SeqOp op, SeqCallPlan plan) {
        int line = op.span().line();
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        HirVar tmp = b.freshTempVar("$safeSeq", PrimitiveKind.NONE);
        HirExpr def =
                new HirExpr.Def(tmp.name(), LEXICAL_DEF, tmp, b.lowerExpr(op.receiver()), objMeta);
        HirExpr isNull =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.EQ,
                        new HirExpr.VarRead(tmp, objMeta),
                        new HirExpr.Const(null, objMeta),
                        tmp.name(),
                        "null",
                        ExprMeta.of(line, PrimitiveKind.BOOL, true, false));
        HirExpr call = lowerPlan(b, op, plan, new HirExpr.VarRead(tmp, objMeta), b.metaOf(op));
        HirExpr guarded =
                new HirExpr.If(isNull, new HirExpr.Const(null, objMeta), call, b.metaOf(op));
        return new HirExpr.Block(
                List.of(def, guarded), false, new String[0], List.of(tmp), -1, b.metaOf(op));
    }

    private static HirExpr lowerPlan(
            HirBuilder b, TypedExpr.SeqOp op, SeqCallPlan plan, HirExpr recv, ExprMeta callMeta) {
        List<HirExpr> callArgs = new ArrayList<>(op.args().size());
        for (TypedExpr.CallArg arg : op.args()) {
            callArgs.add(b.lowerExpr(arg.expr()));
        }
        List<HirExpr> dims = buildStaticDimExprs(b, op, plan);
        PrimitiveKind elemKind =
                plan.elemType() != null ? PrimitiveKind.of(plan.elemType()) : PrimitiveKind.NONE;
        LoweringTargets.ArrayCreationTarget act = b.lowering.arrayCreationTarget(op.nodeId());
        HirArrayElementType hirElem = buildHirElementType(plan.elemType(), elemKind, act);
        boolean uniqueSource =
                plan.kind() == OpKind.COERCE_TO_TENSOR
                        && b.lowering.isUniqueTensorCoerce(op.nodeId());
        return HirExpr.Intrinsic.ndSeqOp(
                plan, elemKind, hirElem, act, recv, dims, callArgs, uniqueSource, callMeta);
    }

    private static HirExpr tryLowerRank1FastPath(
            HirBuilder b, TypedExpr.SeqOp op, SeqCallPlan plan) {
        if (op.receiver() == null) {
            return null;
        }
        Type recvType = Type.withoutNull(op.receiver().type());
        boolean isRank1Array = recvType instanceof Type.Array arr && arr.isRank1();
        boolean isRank1Slice = recvType instanceof Type.Slice sl && sl.isRank1();
        if (!isRank1Array && !isRank1Slice) {
            return null;
        }
        Type elemType =
                isRank1Array
                        ? ((Type.Array) recvType).element()
                        : ((Type.Slice) recvType).element();
        PrimitiveKind elemKind = PrimitiveKind.of(elemType);
        Class<?> arrCls = JavaTypeBridge.checkedArrayClass(new Type.Array(elemType));
        Class<?> compCls = arrCls.getComponentType();
        HirArrayElementType hirElem = buildHirElementType(elemType, elemKind, null);
        String recvText = b.tree.textOf(op.receiver().span());
        ExprMeta meta = b.metaOf(op);

        if (isRank1Array) {
            return switch (plan.kind()) {
                case OP_AT ->
                        op.args().size() == 1
                                ? HirExpr.Intrinsic.arrayOp(
                                        LoweringTargets.ArrayOpKind.GET,
                                        b.lowerExpr(op.receiver()),
                                        recvText,
                                        elemKind,
                                        hirElem,
                                        arrCls,
                                        compCls,
                                        List.of(b.lowerExpr(op.args().getFirst().expr())),
                                        meta)
                                : null;
                case OP_SET ->
                        op.args().size() == 2
                                ? HirExpr.Intrinsic.arrayOp(
                                        LoweringTargets.ArrayOpKind.SET,
                                        b.lowerExpr(op.receiver()),
                                        recvText,
                                        elemKind,
                                        hirElem,
                                        arrCls,
                                        compCls,
                                        List.of(
                                                b.lowerExpr(op.args().get(0).expr()),
                                                b.lowerExpr(op.args().get(1).expr())),
                                        meta)
                                : null;
                case META_SIZE ->
                        HirExpr.Intrinsic.arrayOp(
                                LoweringTargets.ArrayOpKind.SIZE,
                                b.lowerExpr(op.receiver()),
                                recvText,
                                elemKind,
                                hirElem,
                                arrCls,
                                compCls,
                                List.of(),
                                meta);
                case VIEW_AS_SLICE, VIEW_AS_SLICE_MUT ->
                        HirExpr.Intrinsic.sliceOp(
                                LoweringTargets.SliceOpKind.OF_ARRAY,
                                b.lowerExpr(op.receiver()),
                                recvText,
                                elemKind,
                                hirElem,
                                arrCls,
                                compCls,
                                List.of(),
                                meta);
                case VIEW_LEGACY_SLICE_1D, VIEW_LEGACY_SLICE_1D_MUT ->
                        HirExpr.Intrinsic.sliceOp(
                                LoweringTargets.SliceOpKind.OF_RANGE,
                                b.lowerExpr(op.receiver()),
                                recvText,
                                elemKind,
                                hirElem,
                                arrCls,
                                compCls,
                                List.of(
                                        b.lowerExpr(op.args().get(0).expr()),
                                        b.lowerExpr(op.args().get(1).expr())),
                                meta);
                case VIEW_SLICE, VIEW_SLICE_MUT -> {
                    if (op.args().size() != 1) {
                        yield null;
                    }
                    if (plan.selectorKinds() != null
                            && plan.selectorKinds()[0] == SeqCallPlan.SEL_ALL) {
                        yield HirExpr.Intrinsic.sliceOp(
                                LoweringTargets.SliceOpKind.OF_ARRAY,
                                b.lowerExpr(op.receiver()),
                                recvText,
                                elemKind,
                                hirElem,
                                arrCls,
                                compCls,
                                List.of(),
                                meta);
                    }
                    TypedExpr arg0 = unwrapWiden(op.args().getFirst().expr());
                    if (arg0 instanceof TypedExpr.RangeExpr rng && rng.exclusive()) {
                        yield HirExpr.Intrinsic.sliceOp(
                                LoweringTargets.SliceOpKind.OF_RANGE,
                                b.lowerExpr(op.receiver()),
                                recvText,
                                elemKind,
                                hirElem,
                                arrCls,
                                compCls,
                                List.of(b.lowerExpr(rng.start()), b.lowerExpr(rng.end())),
                                meta);
                    }
                    yield null;
                }
                case VIEW_SPLIT_AT, VIEW_SPLIT_AT_MUT ->
                        op.args().size() == 1
                                ? HirExpr.Intrinsic.sliceOp(
                                        LoweringTargets.SliceOpKind.SPLIT_ARRAY_AT,
                                        b.lowerExpr(op.receiver()),
                                        recvText,
                                        elemKind,
                                        hirElem,
                                        arrCls,
                                        compCls,
                                        List.of(b.lowerExpr(op.args().getFirst().expr())),
                                        meta)
                                : null;
                case VIEW_CHUNKS, VIEW_CHUNKS_MUT ->
                        op.args().size() == 1
                                ? HirExpr.Intrinsic.sliceOp(
                                        LoweringTargets.SliceOpKind.CHUNKS_ARRAY,
                                        b.lowerExpr(op.receiver()),
                                        recvText,
                                        elemKind,
                                        hirElem,
                                        arrCls,
                                        compCls,
                                        List.of(b.lowerExpr(op.args().getFirst().expr())),
                                        meta)
                                : null;
                default -> null;
            };
        }

        // Rank-1 Slice fast paths
        return switch (plan.kind()) {
            case OP_AT ->
                    op.args().size() == 1
                            ? HirExpr.Intrinsic.sliceOp(
                                    LoweringTargets.SliceOpKind.GET,
                                    b.lowerExpr(op.receiver()),
                                    recvText,
                                    elemKind,
                                    hirElem,
                                    arrCls,
                                    compCls,
                                    List.of(b.lowerExpr(op.args().getFirst().expr())),
                                    meta)
                            : null;
            case OP_SET ->
                    op.args().size() == 2
                            ? HirExpr.Intrinsic.sliceOp(
                                    LoweringTargets.SliceOpKind.SET,
                                    b.lowerExpr(op.receiver()),
                                    recvText,
                                    elemKind,
                                    hirElem,
                                    arrCls,
                                    compCls,
                                    List.of(
                                            b.lowerExpr(op.args().get(0).expr()),
                                            b.lowerExpr(op.args().get(1).expr())),
                                    meta)
                            : null;
            case META_SIZE ->
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.SIZE,
                            b.lowerExpr(op.receiver()),
                            recvText,
                            elemKind,
                            hirElem,
                            arrCls,
                            compCls,
                            List.of(),
                            meta);
            case OP_TO_ARRAY ->
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.TO_ARRAY,
                            b.lowerExpr(op.receiver()),
                            recvText,
                            elemKind,
                            hirElem,
                            arrCls,
                            compCls,
                            List.of(),
                            meta);
            case VIEW_LEGACY_SLICE_1D, VIEW_LEGACY_SLICE_1D_MUT ->
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.SUB_RANGE,
                            b.lowerExpr(op.receiver()),
                            recvText,
                            elemKind,
                            hirElem,
                            arrCls,
                            compCls,
                            List.of(
                                    b.lowerExpr(op.args().get(0).expr()),
                                    b.lowerExpr(op.args().get(1).expr())),
                            meta);
            case VIEW_SLICE, VIEW_SLICE_MUT -> {
                if (op.args().size() != 1) {
                    yield null;
                }
                TypedExpr arg0 = unwrapWiden(op.args().getFirst().expr());
                if (arg0 instanceof TypedExpr.RangeExpr rng && rng.exclusive()) {
                    yield HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.SUB_RANGE,
                            b.lowerExpr(op.receiver()),
                            recvText,
                            elemKind,
                            hirElem,
                            arrCls,
                            compCls,
                            List.of(b.lowerExpr(rng.start()), b.lowerExpr(rng.end())),
                            meta);
                }
                yield null;
            }
            case VIEW_SPLIT_AT, VIEW_SPLIT_AT_MUT ->
                    op.args().size() == 1
                            ? HirExpr.Intrinsic.sliceOp(
                                    LoweringTargets.SliceOpKind.SPLIT_SLICE_AT,
                                    b.lowerExpr(op.receiver()),
                                    recvText,
                                    elemKind,
                                    hirElem,
                                    arrCls,
                                    compCls,
                                    List.of(b.lowerExpr(op.args().getFirst().expr())),
                                    meta)
                            : null;
            case VIEW_CHUNKS, VIEW_CHUNKS_MUT ->
                    op.args().size() == 1
                            ? HirExpr.Intrinsic.sliceOp(
                                    LoweringTargets.SliceOpKind.CHUNKS_SLICE,
                                    b.lowerExpr(op.receiver()),
                                    recvText,
                                    elemKind,
                                    hirElem,
                                    arrCls,
                                    compCls,
                                    List.of(b.lowerExpr(op.args().getFirst().expr())),
                                    meta)
                            : null;
            case BLAS_DOT ->
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.DOT,
                            b.lowerExpr(op.receiver()),
                            recvText,
                            elemKind,
                            hirElem,
                            arrCls,
                            compCls,
                            List.of(b.lowerExpr(op.args().getFirst().expr())),
                            meta);
            case BLAS_SCALE ->
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.SCALE,
                            b.lowerExpr(op.receiver()),
                            recvText,
                            elemKind,
                            hirElem,
                            arrCls,
                            compCls,
                            List.of(b.lowerExpr(op.args().getFirst().expr())),
                            meta);
            case BLAS_AXPY ->
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.AXPY,
                            b.lowerExpr(op.receiver()),
                            recvText,
                            elemKind,
                            hirElem,
                            arrCls,
                            compCls,
                            List.of(
                                    b.lowerExpr(op.args().get(0).expr()),
                                    b.lowerExpr(op.args().get(1).expr())),
                            meta);
            default -> null;
        };
    }

    private static TypedExpr unwrapWiden(TypedExpr e) {
        while (e instanceof TypedExpr.Widen w) {
            e = w.expr();
        }
        return e;
    }

    private static List<HirExpr> buildStaticDimExprs(
            HirBuilder b, TypedExpr.SeqOp op, SeqCallPlan plan) {
        TensorShape shape = plan.targetShape();
        if (shape == null || !shape.isFixedRank()) {
            return List.of();
        }
        boolean needsStaticShape =
                switch (plan.kind()) {
                    case FACTORY_STATIC_SHAPE, FACTORY_SHAPED_OF, VIEW_RESHAPE, VIEW_RESHAPE_MUT ->
                            true;
                    case FACTORY_INIT_FN -> op.args().size() == 1;
                    default -> false;
                };
        if (!needsStaticShape) {
            return List.of();
        }
        SourceSpan span = op.span();
        List<HirExpr> dims = new ArrayList<>(shape.fixedRank());
        for (ShapeItem item : shape.items()) {
            ShapeItem.Axis ax = (ShapeItem.Axis) item;
            dims.add(DependentDimLowering.lowerDimExpr(b, ax.dim(), span, null));
        }
        return dims;
    }

    static HirArrayElementType buildHirElementType(
            Type elemType,
            PrimitiveKind elemKind,
            LoweringTargets.ArrayCreationTarget creationTarget) {
        if (elemType == null) {
            return HirArrayElementType.from(elemKind, null, false, 0, null);
        }
        if (creationTarget != null) {
            boolean isIface = false;
            Type cur = Type.withoutNull(elemType);
            while (cur instanceof Type.Array na && na.isRank1()) {
                cur = Type.withoutNull(na.element());
            }
            if (cur instanceof org.babblelang.analysis.model.InstanceType inst) {
                isIface = inst.descriptor().isInterface();
            }
            return HirArrayElementType.from(
                    elemKind,
                    creationTarget.babbleTypeId(),
                    isIface,
                    creationTarget.nestedDims(),
                    creationTarget.componentClass());
        }
        Class<?> compCls =
                JavaTypeBridge.checkedArrayClass(new Type.Array(elemType)).getComponentType();
        Type cur = Type.withoutNull(elemType);
        int nested = 0;
        while (cur instanceof Type.Array na && na.isRank1()) {
            nested++;
            cur = Type.withoutNull(na.element());
        }
        if (cur instanceof org.babblelang.analysis.model.InstanceType inst) {
            return HirArrayElementType.from(
                    elemKind, inst.descriptor().id, inst.descriptor().isInterface(), nested, null);
        }
        return HirArrayElementType.from(elemKind, null, false, nested, compCls);
    }

    /**
     * Lowers multi-index {@code recv.at(i0, ..., i_{R-1}) =/op= rhs} on N-D {@code array} and
     * {@code slice} ({@code BIP108-D6}).
     */
    static HirExpr lowerMultiIndexWrite(HirBuilder builder, TypedExpr.IndexWrite iw) {
        int line = iw.span().line();
        Type recvType = Type.withoutNull(iw.receiver().type());
        Type elemType = iw.elemType() != null ? iw.elemType() : iw.type();
        HirFlagSetMeta elemFsMeta = FlagSetHirBuilder.metaFor(builder, elemType);
        HirFlagSetMeta resFsMeta = FlagSetHirBuilder.metaFor(builder, iw.type());
        PrimitiveKind elemKind = PrimitiveKind.storageOf(elemType);
        PrimitiveKind resKind = PrimitiveKind.storageOf(iw.type());
        PrimitiveKind rawElemKind = PrimitiveKind.of(elemType);
        HirArrayElementType hirElem = buildHirElementType(elemType, rawElemKind, null);
        TensorShape recvShape =
                recvType instanceof Type.Array a
                        ? a.shape()
                        : recvType instanceof Type.Slice s ? s.shape() : TensorShape.DYN_RANK;
        String recvText = builder.tree.textOf(iw.receiverSpan());

        HirExpr recvExpr = builder.lowerExpr(iw.receiver());
        List<HirExpr> idxExprs = new ArrayList<>(iw.indices().size());
        for (TypedExpr ix : iw.indices()) {
            idxExprs.add(builder.lowerExpr(ix));
        }
        HirExpr rhsExpr = builder.wrapJavaSam(builder.lowerExpr(iw.rhs()), iw.nodeId());
        if (iw.compoundOp() != null && elemFsMeta != null) {
            rhsExpr =
                    FlagSetHirBuilder.adaptCompoundRhs(builder, elemType, iw.rhs(), rhsExpr, line);
        }

        int ownerId =
                builder.currentCallableId > 0
                        ? builder.functionIds.getOrDefault(builder.currentCallableId, 0)
                        : 0;
        HirVar recvVar =
                new HirVar(
                        builder.nextVarId++,
                        "$atRecv",
                        VariableKind.DEFINITION,
                        ownerId,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true,
                        false,
                        false,
                        HirBuilder.jvmRefInternalName(recvType, PrimitiveKind.NONE));

        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta recvMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
        ExprMeta elemMeta = ExprMeta.of(line, elemKind).withFlagSet(elemFsMeta);
        ExprMeta rawReadMeta =
                elemFsMeta != null ? ExprMeta.of(line, PrimitiveKind.NONE) : elemMeta;
        ExprMeta resMeta = builder.metaOf(iw);

        List<HirVar> decls = new ArrayList<>(3 + idxExprs.size());
        List<HirExpr> stmts = new ArrayList<>(5 + idxExprs.size());
        decls.add(recvVar);
        stmts.add(new HirExpr.Def("$atRecv", LEXICAL_DEF, recvVar, recvExpr, recvMeta));

        List<HirVar> idxVars = new ArrayList<>(idxExprs.size());
        for (int i = 0; i < idxExprs.size(); i++) {
            HirVar iv =
                    new HirVar(
                            builder.nextVarId++,
                            "$atIdx" + i,
                            VariableKind.DEFINITION,
                            ownerId,
                            PrimitiveKind.INT,
                            false,
                            true,
                            false,
                            true,
                            false,
                            false);
            idxVars.add(iv);
            decls.add(iv);
            stmts.add(new HirExpr.Def(iv.name(), LEXICAL_DEF, iv, idxExprs.get(i), intMeta));
        }

        HirExpr storedExpr;
        if (iw.compoundOp() == null) {
            storedExpr = rhsExpr;
        } else {
            HirVar curVar =
                    new HirVar(
                            builder.nextVarId++,
                            "$atCur",
                            VariableKind.DEFINITION,
                            ownerId,
                            elemKind,
                            false,
                            true,
                            false,
                            true,
                            false,
                            false,
                            HirBuilder.jvmRefInternalName(elemType, elemKind),
                            elemFsMeta);
            decls.add(curVar);
            List<HirExpr> readIdxs = new ArrayList<>(idxVars.size());
            for (HirVar iv : idxVars) {
                readIdxs.add(new HirExpr.VarRead(iv, intMeta));
            }
            SeqCallPlan getPlan =
                    new SeqCallPlan(
                            OpKind.OP_AT,
                            elemType,
                            recvShape,
                            null,
                            null,
                            false,
                            false,
                            false,
                            false);
            HirExpr readExpr =
                    HirExpr.Intrinsic.ndSeqOp(
                            getPlan,
                            rawElemKind,
                            hirElem,
                            null,
                            new HirExpr.VarRead(recvVar, recvMeta),
                            List.of(),
                            readIdxs,
                            false,
                            rawReadMeta);
            if (elemFsMeta != null) {
                readExpr = HirExpr.Coerce.unboxFlagSet(readExpr, elemFsMeta, elemMeta);
            }
            stmts.add(new HirExpr.Def("$atCur", LEXICAL_DEF, curVar, readExpr, elemMeta));
            HirExpr curRead = new HirExpr.VarRead(curVar, elemMeta);
            org.babblelang.analysis.model.TensorCallPlan tp =
                    builder.lowering.tensorPlan(iw.nodeId());
            if (tp != null) {
                storedExpr =
                        HirExpr.Intrinsic.tensorOp(
                                tp, curRead, List.of(), List.of(rhsExpr), false, resMeta);
            } else {
                storedExpr =
                        new HirExpr.Binary(
                                HirBulkCallLowerer.compoundBinaryOp(iw.compoundOp()),
                                curRead,
                                rhsExpr,
                                recvText + ".at(...)",
                                builder.tree.textOf(iw.valueSpan()),
                                resMeta);
            }
        }

        HirVar valVar =
                new HirVar(
                        builder.nextVarId++,
                        "$atVal",
                        VariableKind.DEFINITION,
                        ownerId,
                        resKind,
                        false,
                        true,
                        false,
                        true,
                        false,
                        false,
                        HirBuilder.jvmRefInternalName(iw.type(), resKind),
                        resFsMeta);
        decls.add(valVar);
        stmts.add(new HirExpr.Def("$atVal", LEXICAL_DEF, valVar, storedExpr, resMeta));

        HirExpr valForContainer = new HirExpr.VarRead(valVar, resMeta);
        if (resFsMeta != null) {
            valForContainer =
                    HirExpr.Coerce.boxFlagSet(
                            valForContainer, resFsMeta, ExprMeta.of(line, PrimitiveKind.NONE));
        }
        List<HirExpr> setArgs = new ArrayList<>(idxVars.size() + 1);
        for (HirVar iv : idxVars) {
            setArgs.add(new HirExpr.VarRead(iv, intMeta));
        }
        setArgs.add(valForContainer);
        SeqCallPlan setPlan =
                new SeqCallPlan(
                        OpKind.OP_SET, elemType, recvShape, null, null, false, true, false, false);
        HirExpr writeExpr =
                HirExpr.Intrinsic.ndSeqOp(
                        setPlan,
                        rawElemKind,
                        hirElem,
                        null,
                        new HirExpr.VarRead(recvVar, recvMeta),
                        List.of(),
                        setArgs,
                        false,
                        ExprMeta.of(line, PrimitiveKind.NONE));
        stmts.add(writeExpr);
        stmts.add(new HirExpr.VarRead(valVar, resMeta));
        return new HirExpr.Block(stmts, false, new String[0], decls, -1, resMeta);
    }
}
