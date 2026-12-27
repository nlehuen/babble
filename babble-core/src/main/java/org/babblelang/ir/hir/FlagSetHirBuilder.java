package org.babblelang.ir.hir;

import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;

/**
 * HIR lowering for unboxed {@code flagset of E} operations ({@code BIP082-D1}, {@code BIP082-D2},
 * {@code BIP082-D3}).
 */
final class FlagSetHirBuilder {
    private static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

    private FlagSetHirBuilder() {}

    /**
     * Returns {@link HirFlagSetMeta} when {@code type} (unwrapped of refinements, NOT nullability)
     * is an unboxed {@link Type.FlagSet}, or {@code null} otherwise.
     */
    static HirFlagSetMeta metaFor(HirBuilder builder, Type type) {
        if (type == null) {
            return null;
        }
        Type t = Type.unrefined(type);
        if (t instanceof Type.FlagSet fs) {
            Integer cid = builder.localClassIdsByShapeId.get(fs.enumType().descriptor().id);
            return HirFlagSetMeta.from(fs, cid != null ? cid : -1);
        }
        return null;
    }

    static Object maskConst(boolean wide, long bits) {
        return wide ? Long.valueOf(bits) : (Object) Integer.valueOf((int) bits);
    }

    /** Produces an unboxed {@code int}/{@code long} bitmask expression for a single enum value. */
    static HirExpr enumBitExpr(
            HirBuilder builder, HirFlagSetMeta fsMeta, HirExpr enumExpr, int line) {
        ExprMeta fsExprMeta = flagSetExprMeta(line, fsMeta);
        if (enumExpr instanceof HirExpr.EnumConstRef ecr
                && (ecr.receiver() == null
                        || (ecr.receiver() instanceof HirExpr.NameRead nr && nr.definitelyDefined())
                        || (ecr.receiver() instanceof HirExpr.VarRead vr
                                && vr.var().definitelyDefined()))) {
            int ord = ecr.ordinal();
            if (ord >= 0 && ord < fsMeta.constantCount()) {
                long bit = fsMeta.bitOfOrdinal(ord);
                return new HirExpr.Const(maskConst(fsMeta.isWide(), bit), fsExprMeta);
            }
        }
        return HirExpr.Intrinsic.flagSetOp(
                HirIntrinsic.FlagSetIntrinsicKind.ENUM_BIT,
                fsMeta,
                enumExpr,
                List.of(),
                fsExprMeta);
    }

    static ExprMeta flagSetExprMeta(int line, HirFlagSetMeta fsMeta) {
        return new ExprMeta(line, fsMeta.storageKind(), -1, null, EffectSet.EMPTY, true, false)
                .withFlagSet(fsMeta);
    }

    static HirExpr lowerFlagSetOp(HirBuilder builder, TypedExpr.FlagSetOp op) {
        HirFlagSetMeta fsMeta = metaFor(builder, op.flagSetType());
        if (fsMeta == null) {
            throw new IllegalStateException("Missing FlagSetLayout for " + op.flagSetType());
        }
        int line = op.span().line();
        ExprMeta meta = builder.metaOf(op);
        if (op.safeNull() && op.receiver() != null) {
            HirExpr recvBoxed = builder.lowerExpr(op.receiver());
            HirVar tmp = builder.freshTempVar("$fsRecv", PrimitiveKind.NONE);
            ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
            HirExpr defTmp = new HirExpr.Def(tmp.name(), LEXICAL_DEF, tmp, recvBoxed, refMeta);
            HirExpr cond =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.EQ,
                            new HirExpr.VarRead(tmp, refMeta),
                            new HirExpr.Const(null, refMeta),
                            tmp.name(),
                            "null",
                            ExprMeta.of(line, PrimitiveKind.BOOL));
            HirExpr unboxedRecv =
                    HirExpr.Coerce.unboxFlagSet(
                            new HirExpr.VarRead(tmp, refMeta),
                            fsMeta,
                            flagSetExprMeta(line, fsMeta));
            ExprMeta innerMeta = nonNullInnerMeta(op.kind(), fsMeta, line);
            HirExpr inner = lowerNonNullFlagSetOp(builder, op, fsMeta, unboxedRecv, innerMeta);
            HirExpr branch =
                    new HirExpr.If(
                            cond,
                            new HirExpr.Const(null, ExprMeta.of(line, PrimitiveKind.NONE)),
                            inner,
                            meta.withKind(PrimitiveKind.NONE).withFlagSet(null));
            return new HirExpr.Block(
                    List.of(defTmp, branch),
                    false,
                    new String[0],
                    List.of(tmp),
                    -1,
                    meta.withKind(PrimitiveKind.NONE).withFlagSet(null));
        }
        HirExpr recv =
                (op.receiver() != null
                                && op.kind() != LoweringTargets.FlagSetOpKind.EMPTY
                                && op.kind() != LoweringTargets.FlagSetOpKind.ALL
                                && op.kind() != LoweringTargets.FlagSetOpKind.OF
                                && op.kind() != LoweringTargets.FlagSetOpKind.FROM_BITS
                                && op.kind() != LoweringTargets.FlagSetOpKind.FROM_BITS_TRUNCATING)
                        ? builder.lowerExpr(op.receiver())
                        : null;
        return lowerNonNullFlagSetOp(builder, op, fsMeta, recv, meta);
    }

    private static ExprMeta nonNullInnerMeta(
            LoweringTargets.FlagSetOpKind kind, HirFlagSetMeta fsMeta, int line) {
        return switch (kind) {
            case EMPTY, ALL, OF, FROM_BITS_TRUNCATING, WITH, WITHOUT ->
                    flagSetExprMeta(line, fsMeta);
            case FROM_BITS -> ExprMeta.of(line, PrimitiveKind.NONE);
            case BITS -> ExprMeta.of(line, fsMeta.storageKind());
            case HAS, HAS_ALL, HAS_ANY, IS_EMPTY, EQUALS -> ExprMeta.of(line, PrimitiveKind.BOOL);
            case SIZE, HASH_CODE -> ExprMeta.of(line, PrimitiveKind.INT);
            case TO_STRING ->
                    new ExprMeta(line, PrimitiveKind.NONE, -1, null, EffectSet.EMPTY, true, true);
        };
    }

    private static HirExpr lowerNonNullFlagSetOp(
            HirBuilder builder,
            TypedExpr.FlagSetOp op,
            HirFlagSetMeta fsMeta,
            HirExpr recv,
            ExprMeta meta) {
        int line = op.span().line();
        boolean wide = fsMeta.isWide();
        PrimitiveKind sk = fsMeta.storageKind();
        ExprMeta rawMeta = ExprMeta.of(line, sk);
        ExprMeta fsExprMeta = flagSetExprMeta(line, fsMeta);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL);
        HirExpr zero = new HirExpr.Const(maskConst(wide, 0L), rawMeta);

        return switch (op.kind()) {
            case EMPTY -> new HirExpr.Const(maskConst(wide, 0L), meta.withFlagSet(fsMeta));
            case ALL ->
                    new HirExpr.Const(maskConst(wide, fsMeta.allMask()), meta.withFlagSet(fsMeta));
            case OF -> {
                if (op.args().isEmpty()) {
                    yield new HirExpr.Const(maskConst(wide, 0L), meta.withFlagSet(fsMeta));
                }
                HirExpr acc =
                        enumBitExpr(
                                builder, fsMeta, builder.lowerExpr(op.args().get(0).expr()), line);
                for (int i = 1; i < op.args().size(); i++) {
                    HirExpr nextBit =
                            enumBitExpr(
                                    builder,
                                    fsMeta,
                                    builder.lowerExpr(op.args().get(i).expr()),
                                    line);
                    acc =
                            new HirExpr.Binary(
                                    HirExpr.BinaryOp.BIT_OR, acc, nextBit, "", "", fsExprMeta);
                }
                yield acc.withMeta(meta.withFlagSet(fsMeta));
            }
            case FROM_BITS ->
                    HirExpr.Intrinsic.flagSetOp(
                            HirIntrinsic.FlagSetIntrinsicKind.FROM_BITS,
                            fsMeta,
                            null,
                            List.of(builder.lowerExpr(op.args().get(0).expr())),
                            meta);
            case FROM_BITS_TRUNCATING ->
                    HirExpr.Intrinsic.flagSetOp(
                            HirIntrinsic.FlagSetIntrinsicKind.FROM_BITS_TRUNCATING,
                            fsMeta,
                            null,
                            List.of(builder.lowerExpr(op.args().get(0).expr())),
                            meta.withFlagSet(fsMeta));
            case BITS ->
                    HirExpr.Intrinsic.flagSetOp(
                            HirIntrinsic.FlagSetIntrinsicKind.BITS,
                            fsMeta,
                            recv,
                            List.of(),
                            meta.withFlagSet(null));
            case HAS -> {
                HirExpr bit =
                        enumBitExpr(
                                builder, fsMeta, builder.lowerExpr(op.args().get(0).expr()), line);
                HirExpr masked =
                        new HirExpr.Binary(HirExpr.BinaryOp.BIT_AND, recv, bit, "", "", rawMeta);
                yield new HirExpr.Binary(HirExpr.BinaryOp.NEQ, masked, zero, "", "0", meta);
            }
            case HAS_ALL -> {
                HirExpr other = builder.lowerExpr(op.args().get(0).expr());
                HirVar recvVar = builder.freshTempVar("$fsL", sk).withFlagSet(fsMeta);
                HirVar otherVar = builder.freshTempVar("$fsR", sk).withFlagSet(fsMeta);
                HirExpr defL =
                        new HirExpr.Def(recvVar.name(), LEXICAL_DEF, recvVar, recv, fsExprMeta);
                HirExpr defR =
                        new HirExpr.Def(otherVar.name(), LEXICAL_DEF, otherVar, other, fsExprMeta);
                HirExpr masked =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.BIT_AND,
                                new HirExpr.VarRead(recvVar, rawMeta),
                                new HirExpr.VarRead(otherVar, rawMeta),
                                "",
                                "",
                                rawMeta);
                HirExpr cmp =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.EQ,
                                masked,
                                new HirExpr.VarRead(otherVar, rawMeta),
                                "",
                                "",
                                boolMeta);
                yield new HirExpr.Block(
                        List.of(defL, defR, cmp),
                        false,
                        new String[0],
                        List.of(recvVar, otherVar),
                        -1,
                        meta);
            }
            case HAS_ANY -> {
                HirExpr other = builder.lowerExpr(op.args().get(0).expr());
                HirExpr masked =
                        new HirExpr.Binary(HirExpr.BinaryOp.BIT_AND, recv, other, "", "", rawMeta);
                yield new HirExpr.Binary(HirExpr.BinaryOp.NEQ, masked, zero, "", "0", meta);
            }
            case WITH -> {
                HirExpr bit =
                        enumBitExpr(
                                builder, fsMeta, builder.lowerExpr(op.args().get(0).expr()), line);
                yield new HirExpr.Binary(
                        HirExpr.BinaryOp.BIT_OR, recv, bit, "", "", meta.withFlagSet(fsMeta));
            }
            case WITHOUT -> {
                HirExpr bit =
                        enumBitExpr(
                                builder, fsMeta, builder.lowerExpr(op.args().get(0).expr()), line);
                HirExpr inv =
                        new HirExpr.Unary(
                                HirExpr.UnaryOp.BIT_NOT, bit.withMeta(rawMeta), "", rawMeta);
                yield new HirExpr.Binary(
                        HirExpr.BinaryOp.BIT_AND, recv, inv, "", "", meta.withFlagSet(fsMeta));
            }
            case IS_EMPTY -> new HirExpr.Binary(HirExpr.BinaryOp.EQ, recv, zero, "", "0", meta);
            case SIZE ->
                    HirExpr.Intrinsic.flagSetOp(
                            HirIntrinsic.FlagSetIntrinsicKind.SIZE, fsMeta, recv, List.of(), meta);
            case TO_STRING ->
                    HirExpr.Intrinsic.flagSetOp(
                            HirIntrinsic.FlagSetIntrinsicKind.TO_STRING,
                            fsMeta,
                            recv,
                            List.of(),
                            meta);
            case HASH_CODE ->
                    HirExpr.Intrinsic.flagSetOp(
                            HirIntrinsic.FlagSetIntrinsicKind.HASH_CODE,
                            fsMeta,
                            recv,
                            List.of(),
                            meta);
            case EQUALS -> {
                TypedExpr arg0 = op.args().get(0).expr();
                HirExpr other = builder.lowerExpr(arg0);
                HirFlagSetMeta otherFs = metaFor(builder, arg0.type());
                if (otherFs != null && otherFs.enumTypeId().equals(fsMeta.enumTypeId())) {
                    yield new HirExpr.Binary(HirExpr.BinaryOp.EQ, recv, other, "", "", meta);
                }
                HirExpr boxedRecv =
                        HirExpr.Coerce.boxFlagSet(
                                recv, fsMeta, ExprMeta.of(line, PrimitiveKind.NONE));
                if (otherFs != null) {
                    other =
                            HirExpr.Coerce.boxFlagSet(
                                    other, otherFs, ExprMeta.of(line, PrimitiveKind.NONE));
                }
                yield new HirExpr.Binary(HirExpr.BinaryOp.EQ, boxedRecv, other, "", "", meta);
            }
        };
    }

    /** Lowers {@code ~fs} as {@code fs ^ ALL_MASK}. */
    static HirExpr lowerUnaryBitNot(HirBuilder builder, TypedExpr.UnaryOp u) {
        HirFlagSetMeta fsMeta = metaFor(builder, u.type());
        if (fsMeta == null) {
            return null;
        }
        int line = u.span().line();
        HirExpr operand = builder.lowerExpr(u.operand());
        Object maskVal = maskConst(fsMeta.isWide(), fsMeta.allMask());
        HirExpr maskConst = new HirExpr.Const(maskVal, ExprMeta.of(line, fsMeta.storageKind()));
        return new HirExpr.Binary(
                HirExpr.BinaryOp.BIT_XOR,
                operand,
                maskConst,
                builder.tree.textOf(u.operandSpan()),
                "all",
                builder.metaOf(u).withFlagSet(fsMeta));
    }

    /**
     * Lowers binary {@code |}, {@code &}, {@code ^}, {@code ==}, {@code !=}, and string {@code +}
     * when either operand is an unboxed {@code flagset of E}, or returns {@code null} otherwise.
     */
    static HirExpr lowerBinary(HirBuilder builder, TypedExpr.BinaryOp bin, HirExpr.BinaryOp op) {
        HirFlagSetMeta lFs = metaFor(builder, bin.left().type());
        HirFlagSetMeta rFs = metaFor(builder, bin.right().type());
        if (lFs == null && rFs == null) {
            return null;
        }
        int line = bin.span().line();
        ExprMeta meta = builder.metaOf(bin);
        if (op == HirExpr.BinaryOp.BIT_OR
                || op == HirExpr.BinaryOp.BIT_AND
                || op == HirExpr.BinaryOp.BIT_XOR) {
            HirFlagSetMeta fsMeta = lFs != null ? lFs : rFs;
            HirExpr left = builder.lowerExpr(bin.left());
            HirExpr right = builder.lowerExpr(bin.right());
            if (lFs == null) {
                left = enumBitExpr(builder, fsMeta, left, line);
            }
            if (rFs == null) {
                right = enumBitExpr(builder, fsMeta, right, line);
            }
            return new HirExpr.Binary(
                    op,
                    left,
                    right,
                    builder.tree.textOf(bin.leftSpan()),
                    builder.tree.textOf(bin.rightSpan()),
                    meta.withFlagSet(fsMeta));
        }
        if (op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
            HirExpr left = builder.lowerExpr(bin.left());
            HirExpr right = builder.lowerExpr(bin.right());
            if (lFs != null && rFs != null && lFs.enumTypeId().equals(rFs.enumTypeId())) {
                return new HirExpr.Binary(
                        op,
                        left,
                        right,
                        builder.tree.textOf(bin.leftSpan()),
                        builder.tree.textOf(bin.rightSpan()),
                        meta);
            }
            if (lFs != null) {
                left = HirExpr.Coerce.boxFlagSet(left, lFs, ExprMeta.of(line, PrimitiveKind.NONE));
            }
            if (rFs != null) {
                right =
                        HirExpr.Coerce.boxFlagSet(
                                right, rFs, ExprMeta.of(line, PrimitiveKind.NONE));
            }
            return new HirExpr.Binary(
                    op,
                    left,
                    right,
                    builder.tree.textOf(bin.leftSpan()),
                    builder.tree.textOf(bin.rightSpan()),
                    meta);
        }
        if (op == HirExpr.BinaryOp.ADD && meta.stringType()) {
            HirExpr left = builder.lowerExpr(bin.left());
            HirExpr right = builder.lowerExpr(bin.right());
            ExprMeta strMeta =
                    new ExprMeta(line, PrimitiveKind.NONE, -1, null, EffectSet.EMPTY, true, true);
            if (lFs != null) {
                left =
                        HirExpr.Intrinsic.flagSetOp(
                                HirIntrinsic.FlagSetIntrinsicKind.TO_STRING,
                                lFs,
                                left,
                                List.of(),
                                strMeta);
            }
            if (rFs != null) {
                right =
                        HirExpr.Intrinsic.flagSetOp(
                                HirIntrinsic.FlagSetIntrinsicKind.TO_STRING,
                                rFs,
                                right,
                                List.of(),
                                strMeta);
            }
            return new HirExpr.Binary(
                    op,
                    left,
                    right,
                    builder.tree.textOf(bin.leftSpan()),
                    builder.tree.textOf(bin.rightSpan()),
                    meta);
        }
        return null;
    }

    /**
     * Lowers {@code e in fs} / {@code e not in fs} directly to {@code (bit(e) & fs) != 0} (or
     * {@code == 0}) when {@code e} is statically known to be a non-null constant of {@code E}.
     */
    static HirExpr tryLowerFastIn(HirBuilder builder, TypedExpr.In in) {
        HirFlagSetMeta fsMeta = metaFor(builder, in.right().type());
        if (fsMeta == null) {
            return null;
        }
        Type lt = Type.unrefined(in.left().type());
        if (!(lt instanceof InstanceType inst)
                || !inst.descriptor().isEnum()
                || !inst.descriptor().id.equals(fsMeta.enumTypeId())) {
            return null;
        }
        int line = in.span().line();
        HirExpr bit = enumBitExpr(builder, fsMeta, builder.lowerExpr(in.left()), line);
        HirExpr fsExpr = builder.lowerExpr(in.right());
        ExprMeta rawMeta = ExprMeta.of(line, fsMeta.storageKind());
        HirExpr masked = new HirExpr.Binary(HirExpr.BinaryOp.BIT_AND, bit, fsExpr, "", "", rawMeta);
        HirExpr zero = new HirExpr.Const(maskConst(fsMeta.isWide(), 0L), rawMeta);
        return new HirExpr.Binary(
                in.negated() ? HirExpr.BinaryOp.EQ : HirExpr.BinaryOp.NEQ,
                masked,
                zero,
                "",
                "0",
                builder.metaOf(in).withKind(PrimitiveKind.BOOL));
    }

    /**
     * Converts the RHS of a compound flagset assignment ({@code |=}, {@code &=}, {@code ^=}) from a
     * single enum value {@code E} to its unboxed bitmask when needed.
     */
    static HirExpr adaptCompoundRhs(
            HirBuilder builder, Type lhsType, TypedExpr rhs, HirExpr loweredRhs, int line) {
        HirFlagSetMeta fsMeta = metaFor(builder, lhsType);
        if (fsMeta == null) {
            return loweredRhs;
        }
        if (metaFor(builder, rhs.type()) != null) {
            return loweredRhs;
        }
        return enumBitExpr(builder, fsMeta, loweredRhs, line);
    }
}
