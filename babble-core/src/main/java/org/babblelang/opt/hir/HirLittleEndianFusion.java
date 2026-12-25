package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets.ArrayOpKind;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirExpr.BinaryOp;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;

/**
 * Little-endian {@code byte[]} multi-byte load ({@code GET_U16_LE}, {@code GET_I32_LE}, {@code
 * GET_I64_LE}) and store ({@code SET_I16_LE}, {@code SET_I32_LE}, {@code SET_I64_LE}) fusion helper
 * for {@link HirArrayIdiomPass} ({@code BIP064-I4}, {@code BIP064-D6}).
 */
final class HirLittleEndianFusion {
    private HirLittleEndianFusion() {}

    private record ByteLaneLoad(
            int lane,
            HirExpr receiver,
            String receiverText,
            OffsetForm offset,
            boolean inBounds,
            int line) {}

    private record OffsetForm(String baseKey, HirExpr rawExpr, int delta) {}

    private record StoreLaneMatch(HirExpr valueExpr, String valueKey) {}

    static HirExpr tryFuseLittleEndianRead(
            HirExpr.Binary bin, Map<Integer, HirExpr> immutableDefs) {
        if (bin.meta().checkedType() != null || bin.meta().wideningRank() >= 0) {
            return null;
        }
        BinaryOp op = bin.op();
        if (op != BinaryOp.BIT_OR && op != BinaryOp.BIT_XOR && op != BinaryOp.ADD) {
            return null;
        }
        PrimitiveKind kind = bin.meta().kind();
        if (kind == PrimitiveKind.INT) {
            return tryFuseIntLeRead(bin, immutableDefs);
        }
        if (kind == PrimitiveKind.LONG) {
            return tryFuseLongLeRead(bin, immutableDefs);
        }
        return null;
    }

    private static HirExpr tryFuseIntLeRead(
            HirExpr.Binary bin, Map<Integer, HirExpr> immutableDefs) {
        List<HirExpr> terms = new ArrayList<>(4);
        collectDisjointBitTerms(bin, PrimitiveKind.INT, terms);
        if (terms.size() < 2 || terms.size() > 4) {
            return null;
        }
        ByteLaneLoad[] lanes = new ByteLaneLoad[4];
        int populated = 0;
        int maxLane = -1;
        boolean allInBounds = true;
        boolean ascendingOrder = true;
        int prevLane = -1;
        for (HirExpr term : terms) {
            ByteLaneLoad pairLow = matchU16PairTerm(term, immutableDefs);
            if (pairLow != null) {
                int l0 = pairLow.lane;
                int l1 = l0 + 1;
                if (l1 >= 4 || lanes[l0] != null || lanes[l1] != null) {
                    return null;
                }
                if (l0 <= prevLane) {
                    ascendingOrder = false;
                }
                prevLane = l1;
                allInBounds &= pairLow.inBounds;
                lanes[l0] = pairLow;
                lanes[l1] =
                        new ByteLaneLoad(
                                l1,
                                pairLow.receiver,
                                pairLow.receiverText,
                                new OffsetForm(
                                        pairLow.offset.baseKey,
                                        pairLow.offset.rawExpr,
                                        pairLow.offset.delta + 1),
                                pairLow.inBounds,
                                pairLow.line);
                populated += 2;
                maxLane = Math.max(maxLane, l1);
                continue;
            }
            ByteLaneLoad load = matchIntByteLane(term, 4, immutableDefs);
            if (load == null || lanes[load.lane] != null) {
                return null;
            }
            if (load.lane <= prevLane) {
                ascendingOrder = false;
            }
            prevLane = load.lane;
            allInBounds &= load.inBounds;
            lanes[load.lane] = load;
            populated++;
            maxLane = Math.max(maxLane, load.lane);
        }
        if ((populated != 2 && populated != 4) || maxLane != populated - 1) {
            return null;
        }
        if (!ascendingOrder && !allInBounds) {
            return null;
        }
        return buildLeReadOp(
                lanes,
                populated,
                populated == 2 ? ArrayOpKind.GET_U16_LE : ArrayOpKind.GET_I32_LE,
                allInBounds,
                bin.meta(),
                immutableDefs);
    }

    private static ByteLaneLoad matchU16PairTerm(
            HirExpr term, Map<Integer, HirExpr> immutableDefs) {
        HirExpr u = unwrapSingleDefBlocks(term, immutableDefs);
        int shiftBits = 0;
        if (u instanceof HirExpr.Binary b
                && b.op() == BinaryOp.SHL
                && b.meta().checkedType() == null) {
            Long sh = HirArrayIdiomPass.extractConstLong(b.right());
            if (sh == null || sh != 16L) {
                return null;
            }
            shiftBits = 16;
            u = unwrapSingleDefBlocks(b.left(), immutableDefs);
        }
        HirExpr.Intrinsic in = HirMatchers.asArrayOp(u);
        if (in != null
                && HirMatchers.arrayOp(in).kind() == ArrayOpKind.GET_U16_LE
                && isRepeatablePureArray(in.receiver())) {
            HirIntrinsic.ArrayOp op = HirMatchers.arrayOp(in);
            OffsetForm off = parseOffset(in.args().get(0), immutableDefs);
            if (off != null) {
                return new ByteLaneLoad(
                        shiftBits / 8,
                        in.receiver(),
                        op.receiverText(),
                        off,
                        op.inBounds(),
                        in.meta().line());
            }
        }
        return null;
    }

    private static HirExpr tryFuseLongLeRead(
            HirExpr.Binary bin, Map<Integer, HirExpr> immutableDefs) {
        HirExpr twoHalves = matchTwoI32Halves(bin.left(), bin.right(), bin.meta(), immutableDefs);
        if (twoHalves != null) {
            return twoHalves;
        }
        List<HirExpr> terms = new ArrayList<>(8);
        collectDisjointBitTerms(bin, PrimitiveKind.LONG, terms);
        if (terms.size() != 8) {
            return null;
        }
        ByteLaneLoad[] lanes = new ByteLaneLoad[8];
        boolean allInBounds = true;
        boolean ascendingOrder = true;
        for (int idx = 0; idx < 8; idx++) {
            ByteLaneLoad load = matchLongByteLane(terms.get(idx), immutableDefs);
            if (load == null || lanes[load.lane] != null) {
                return null;
            }
            if (load.lane != idx) {
                ascendingOrder = false;
            }
            allInBounds &= load.inBounds;
            lanes[load.lane] = load;
        }
        if (!ascendingOrder && !allInBounds) {
            return null;
        }
        return buildLeReadOp(
                lanes, 8, ArrayOpKind.GET_I64_LE, allInBounds, bin.meta(), immutableDefs);
    }

    private static HirExpr buildLeReadOp(
            ByteLaneLoad[] lanes,
            int width,
            ArrayOpKind opKind,
            boolean allInBounds,
            ExprMeta meta,
            Map<Integer, HirExpr> immutableDefs) {
        ByteLaneLoad lane0 = lanes[0];
        String recvKey = exprStructuralKey(lane0.receiver, immutableDefs);
        if (recvKey == null) {
            return null;
        }
        for (int k = 1; k < width; k++) {
            ByteLaneLoad lk = lanes[k];
            if (!recvKey.equals(exprStructuralKey(lk.receiver, immutableDefs))
                    || !lane0.offset.baseKey.equals(lk.offset.baseKey)
                    || lk.offset.delta != lane0.offset.delta + k) {
                return null;
            }
        }
        return HirExpr.Intrinsic.arrayOp(
                opKind,
                lane0.receiver,
                lane0.receiverText,
                PrimitiveKind.BYTE,
                HirArrayElementType.from(PrimitiveKind.BYTE, null, false, 0, byte.class),
                byte[].class,
                byte.class,
                List.of(lane0.offset.rawExpr),
                allInBounds,
                meta);
    }

    private static HirExpr matchTwoI32Halves(
            HirExpr loExpr,
            HirExpr hiExpr,
            ExprMeta resultMeta,
            Map<Integer, HirExpr> immutableDefs) {
        HirExpr uLo = unwrapSingleDefBlocks(loExpr, immutableDefs);
        if (!(uLo instanceof HirExpr.Binary loMask)
                || loMask.op() != BinaryOp.BIT_AND
                || loMask.meta().checkedType() != null
                || !HirArrayIdiomPass.isLongConst(loMask.right(), 0xFFFF_FFFFL)) {
            return null;
        }
        HirExpr.Intrinsic loIn = unwrapLongConvertedI32Read(loMask.left(), immutableDefs);
        if (loIn == null) {
            return null;
        }
        HirIntrinsic.ArrayOp loOp = HirMatchers.arrayOp(loIn);

        HirExpr uHi = unwrapSingleDefBlocks(hiExpr, immutableDefs);
        if (!(uHi instanceof HirExpr.Binary hiShift)
                || hiShift.op() != BinaryOp.SHL
                || hiShift.meta().checkedType() != null
                || !HirArrayIdiomPass.isIntegralConst(hiShift.right(), 32L)) {
            return null;
        }
        HirExpr.Intrinsic hiIn = unwrapLongConvertedI32Read(hiShift.left(), immutableDefs);
        if (hiIn == null) {
            return null;
        }
        HirIntrinsic.ArrayOp hiOp = HirMatchers.arrayOp(hiIn);

        String recvKey = exprStructuralKey(loIn.receiver(), immutableDefs);
        if (recvKey == null || !recvKey.equals(exprStructuralKey(hiIn.receiver(), immutableDefs))) {
            return null;
        }
        OffsetForm loOff = parseOffset(loIn.args().get(0), immutableDefs);
        OffsetForm hiOff = parseOffset(hiIn.args().get(0), immutableDefs);
        if (loOff == null
                || hiOff == null
                || !loOff.baseKey.equals(hiOff.baseKey)
                || hiOff.delta != loOff.delta + 4) {
            return null;
        }
        return HirExpr.Intrinsic.arrayOp(
                ArrayOpKind.GET_I64_LE,
                loIn.receiver(),
                loOp.receiverText(),
                PrimitiveKind.BYTE,
                HirArrayElementType.from(PrimitiveKind.BYTE, null, false, 0, byte.class),
                byte[].class,
                byte.class,
                List.of(loOff.rawExpr),
                loOp.inBounds() && hiOp.inBounds(),
                resultMeta);
    }

    private static HirExpr.Intrinsic unwrapLongConvertedI32Read(
            HirExpr expr, Map<Integer, HirExpr> immutableDefs) {
        HirExpr.Coerce c = HirMatchers.asProvenConvert(unwrapSingleDefBlocks(expr, immutableDefs));
        if (c == null || HirMatchers.provenConvert(c).targetKind() != PrimitiveKind.LONG) {
            return null;
        }
        HirExpr.Intrinsic in =
                HirMatchers.asArrayOp(unwrapSingleDefBlocks(c.operand(), immutableDefs));
        if (in != null
                && HirMatchers.arrayOp(in).kind() == ArrayOpKind.GET_I32_LE
                && in.meta().checkedType() == null) {
            return in;
        }
        return null;
    }

    private static void collectDisjointBitTerms(
            HirExpr expr, PrimitiveKind kind, List<HirExpr> out) {
        HirExpr u = HirArrayIdiomPass.unwrapTransparent(expr);
        if (u instanceof HirExpr.Binary b
                && b.meta().kind() == kind
                && b.meta().checkedType() == null
                && b.meta().wideningRank() < 0
                && (b.op() == BinaryOp.BIT_OR
                        || b.op() == BinaryOp.BIT_XOR
                        || b.op() == BinaryOp.ADD)) {
            collectDisjointBitTerms(b.left(), kind, out);
            collectDisjointBitTerms(b.right(), kind, out);
            return;
        }
        out.add(u);
    }

    private static ByteLaneLoad matchIntByteLane(
            HirExpr term, int width, Map<Integer, HirExpr> immutableDefs) {
        return matchByteLane(term, width, PrimitiveKind.INT, immutableDefs);
    }

    private static ByteLaneLoad matchLongByteLane(
            HirExpr term, Map<Integer, HirExpr> immutableDefs) {
        return matchByteLane(term, 8, PrimitiveKind.LONG, immutableDefs);
    }

    private static ByteLaneLoad matchByteLane(
            HirExpr term, int width, PrimitiveKind outerKind, Map<Integer, HirExpr> immutableDefs) {
        HirExpr u = unwrapSingleDefBlocks(term, immutableDefs);
        int shiftBits = 0;
        boolean masked = false;
        if (u instanceof HirExpr.Binary b
                && b.op() == BinaryOp.SHL
                && b.meta().checkedType() == null) {
            Long sh = HirArrayIdiomPass.extractConstLong(b.right());
            if (sh == null || sh <= 0 || sh >= width * 8L || (sh % 8L) != 0L) {
                return null;
            }
            shiftBits = sh.intValue();
            u = unwrapSingleDefBlocks(b.left(), immutableDefs);
        }
        if (u instanceof HirExpr.Binary b
                && b.op() == BinaryOp.BIT_AND
                && b.meta().checkedType() == null
                && HirArrayIdiomPass.isIntegralConst(b.right(), 0xFFL)) {
            masked = true;
            u = unwrapSingleDefBlocks(b.left(), immutableDefs);
        }
        int topShift = (width == 8) ? 56 : 24;
        if (!masked && !(width >= 4 && shiftBits == topShift)) {
            return null;
        }
        HirExpr.Intrinsic getIn = unwrapConvertedByteGet(u, outerKind, immutableDefs);
        if (getIn == null) {
            return null;
        }
        HirIntrinsic.ArrayOp getOp = HirMatchers.arrayOp(getIn);
        OffsetForm off = parseOffset(getIn.args().get(0), immutableDefs);
        if (off == null) {
            return null;
        }
        return new ByteLaneLoad(
                shiftBits / 8,
                getIn.receiver(),
                getOp.receiverText(),
                off,
                getOp.inBounds(),
                getIn.meta().line());
    }

    private static HirExpr.Intrinsic unwrapConvertedByteGet(
            HirExpr expr, PrimitiveKind expectedOuter, Map<Integer, HirExpr> immutableDefs) {
        HirExpr cur = unwrapSingleDefBlocks(expr, immutableDefs);
        HirExpr.Coerce c;
        while ((c = HirMatchers.asProvenConvert(cur)) != null
                && (HirMatchers.provenConvert(c).targetKind() == expectedOuter
                        || HirMatchers.provenConvert(c).targetKind() == PrimitiveKind.INT)
                && c.meta().checkedType() == null) {
            cur = unwrapSingleDefBlocks(c.operand(), immutableDefs);
        }
        HirExpr.Intrinsic in = HirMatchers.asArrayOp(cur);
        if (in != null) {
            HirIntrinsic.ArrayOp op = HirMatchers.arrayOp(in);
            if (op.kind() == ArrayOpKind.GET
                    && op.elemKind() == PrimitiveKind.BYTE
                    && in.meta().checkedType() == null
                    && isRepeatablePureArray(in.receiver())) {
                return in;
            }
        }
        return null;
    }

    static HirExpr tryFuseLittleEndianStores(
            List<HirExpr> stmts, int start, int width, Map<Integer, HirExpr> immutableDefs) {
        HirExpr.Intrinsic firstIn = asByteSetOp(stmts.get(start));
        if (firstIn == null || !isRepeatablePureArray(firstIn.receiver())) {
            return null;
        }
        HirIntrinsic.ArrayOp first = HirMatchers.arrayOp(firstIn);
        String dstKey = exprStructuralKey(firstIn.receiver(), immutableDefs);
        OffsetForm off0 = dstKey != null ? parseOffset(firstIn.args().get(0), immutableDefs) : null;
        StoreLaneMatch val0 =
                off0 != null
                        ? matchStoredByteLane(firstIn.args().get(1), 0, width, immutableDefs)
                        : null;
        if (val0 == null) {
            return null;
        }
        for (int k = 1; k < width; k++) {
            HirExpr.Intrinsic opK = asByteSetOp(stmts.get(start + k));
            if (opK == null || !dstKey.equals(exprStructuralKey(opK.receiver(), immutableDefs))) {
                return null;
            }
            OffsetForm offK = parseOffset(opK.args().get(0), immutableDefs);
            if (offK == null
                    || !off0.baseKey.equals(offK.baseKey)
                    || offK.delta != off0.delta + k) {
                return null;
            }
            StoreLaneMatch valK = matchStoredByteLane(opK.args().get(1), k, width, immutableDefs);
            if (valK == null || !val0.valueKey.equals(valK.valueKey)) {
                return null;
            }
        }
        ArrayOpKind setKind =
                switch (width) {
                    case 2 -> ArrayOpKind.SET_I16_LE;
                    case 4 -> ArrayOpKind.SET_I32_LE;
                    default -> ArrayOpKind.SET_I64_LE;
                };
        PrimitiveKind targetValKind = width == 8 ? PrimitiveKind.LONG : PrimitiveKind.INT;
        HirExpr emitVal = val0.valueExpr;
        if (emitVal.meta().kind() != targetValKind) {
            emitVal =
                    HirExpr.Coerce.provenConvert(
                            emitVal,
                            targetValKind,
                            ExprMeta.of(emitVal.meta().line(), targetValKind));
        }
        return HirExpr.Intrinsic.arrayOp(
                setKind,
                firstIn.receiver(),
                first.receiverText(),
                PrimitiveKind.BYTE,
                first.elementType(),
                byte[].class,
                byte.class,
                List.of(off0.rawExpr, emitVal),
                false,
                firstIn.meta());
    }

    private static HirExpr.Intrinsic asByteSetOp(HirExpr stmt) {
        HirExpr.Intrinsic in = HirMatchers.asArrayOp(stmt);
        if (in != null) {
            HirIntrinsic.ArrayOp op = HirMatchers.arrayOp(in);
            if (op.kind() == ArrayOpKind.SET
                    && op.elemKind() == PrimitiveKind.BYTE
                    && in.meta().checkedType() == null
                    && in.meta().wideningRank() < 0) {
                return in;
            }
        }
        return null;
    }

    private static StoreLaneMatch matchStoredByteLane(
            HirExpr valArg, int expectedLane, int width, Map<Integer, HirExpr> immutableDefs) {
        HirExpr cur = unwrapSingleDefBlocks(valArg, immutableDefs);
        HirExpr.Coerce c = HirMatchers.asProvenConvert(cur);
        if (c == null
                || HirMatchers.provenConvert(c).targetKind() != PrimitiveKind.BYTE
                || c.meta().checkedType() != null) {
            return null;
        }
        cur = unwrapSingleDefBlocks(c.operand(), immutableDefs);
        while (true) {
            HirExpr.Coerce cInt;
            if (cur instanceof HirExpr.Binary mask
                    && mask.op() == BinaryOp.BIT_AND
                    && HirArrayIdiomPass.isIntegralConst(mask.right(), 0xFFL)) {
                cur = unwrapSingleDefBlocks(mask.left(), immutableDefs);
            } else if ((cInt = HirMatchers.asProvenConvert(cur)) != null
                    && HirMatchers.provenConvert(cInt).targetKind() == PrimitiveKind.INT
                    && cInt.operand().meta().kind() == PrimitiveKind.LONG) {
                cur = unwrapSingleDefBlocks(cInt.operand(), immutableDefs);
            } else {
                break;
            }
        }
        int shiftBits = 0;
        if (cur instanceof HirExpr.Binary sh
                && (sh.op() == BinaryOp.USHR || sh.op() == BinaryOp.SHR)
                && sh.meta().checkedType() == null) {
            Long s = HirArrayIdiomPass.extractConstLong(sh.right());
            if (s == null || s < 0 || s >= width * 8L || (s % 8L) != 0L) {
                return null;
            }
            shiftBits = s.intValue();
            cur = unwrapSingleDefBlocks(sh.left(), immutableDefs);
        }
        if (shiftBits != expectedLane * 8) {
            return null;
        }
        PrimitiveKind vk = cur.meta().kind();
        if ((vk != PrimitiveKind.INT && vk != PrimitiveKind.LONG)
                || (width == 8 && vk != PrimitiveKind.LONG)
                || !HirArrayIdiomPass.isRepeatablePureScalar(cur)) {
            return null;
        }
        String key = exprStructuralKey(cur, immutableDefs);
        return key != null ? new StoreLaneMatch(cur, key) : null;
    }

    private static OffsetForm parseOffset(HirExpr rawIdx, Map<Integer, HirExpr> immutableDefs) {
        HirExpr u = unwrapSingleDefBlocks(rawIdx, immutableDefs);
        if (u.meta().kind() != PrimitiveKind.INT
                || u.meta().checkedType() != null
                || !HirArrayIdiomPass.isRepeatablePureScalar(u)) {
            return null;
        }
        HirExpr resolved = resolveImmutableVar(u, immutableDefs);
        if (resolved instanceof HirExpr.Const c && c.value() instanceof Number n) {
            int val = n.intValue();
            return val >= 0 ? new OffsetForm("#const", rawIdx, val) : null;
        }
        if (resolved instanceof HirExpr.Binary b
                && b.op() == BinaryOp.ADD
                && b.meta().kind() == PrimitiveKind.INT) {
            Long rConst = HirArrayIdiomPass.extractConstLong(b.right());
            if (rConst != null && rConst >= 0 && rConst <= Integer.MAX_VALUE - 8) {
                HirExpr base = resolveImmutableVar(b.left(), immutableDefs);
                String bk = exprStructuralKey(base, immutableDefs);
                if (bk != null) {
                    return new OffsetForm(bk, rawIdx, rConst.intValue());
                }
            }
        }
        String bk = exprStructuralKey(resolved, immutableDefs);
        return bk != null ? new OffsetForm(bk, rawIdx, 0) : null;
    }

    private static HirExpr resolveImmutableVar(HirExpr expr, Map<Integer, HirExpr> immutableDefs) {
        HirExpr u = HirArrayIdiomPass.unwrapTransparent(expr);
        if (u instanceof HirExpr.VarRead vr && !vr.var().cell() && !vr.var().mutable()) {
            HirExpr mapped = immutableDefs.get(vr.var().id());
            if (mapped != null) {
                return HirArrayIdiomPass.unwrapTransparent(mapped);
            }
        }
        return u;
    }

    private static HirExpr unwrapSingleDefBlocks(
            HirExpr expr, Map<Integer, HirExpr> outerImmutableDefs) {
        HirExpr cur = HirArrayIdiomPass.unwrapTransparent(expr);
        if (cur instanceof HirExpr.Block b
                && !b.opensNamespaceScope()
                && b.innerWideningRank() < 0
                && b.meta().wideningRank() < 0
                && b.meta().checkedType() == null
                && b.statements().size() >= 2) {
            Map<Integer, HirExpr> subst = new HashMap<>(outerImmutableDefs);
            for (int i = 0; i < b.statements().size() - 1; i++) {
                if (!(b.statements().get(i) instanceof HirExpr.Def d)
                        || d.var() == null
                        || d.var().cell()
                        || d.var().mutable()
                        || d.value() == null) {
                    return cur;
                }
                HirExpr sv = HirArrayIdiomPass.substituteVars(d.value(), subst);
                if (!HirArrayIdiomPass.isRepeatablePureScalar(sv)) {
                    return cur;
                }
                subst.put(d.var().id(), sv);
            }
            HirExpr tail =
                    HirArrayIdiomPass.substituteVars(
                            b.statements().get(b.statements().size() - 1), subst);
            return HirArrayIdiomPass.unwrapTransparent(tail);
        }
        return cur;
    }

    private static String exprStructuralKey(HirExpr expr, Map<Integer, HirExpr> immutableDefs) {
        HirExpr u = resolveImmutableVar(expr, immutableDefs);
        if (u.meta().checkedType() != null) {
            return null;
        }
        HirExpr.FieldGet tfGet = HirMatchers.asThisFieldGet(u);
        if (tfGet != null) {
            HirFieldTarget.ThisField tf = HirMatchers.thisField(tfGet);
            if (!tf.definitelyDefined() || !tfGet.receiver().meta().nonNull()) {
                return null;
            }
            String rk = exprStructuralKey(tfGet.receiver(), immutableDefs);
            return rk != null ? "FG:" + rk + ":" + tf.classId() + ":" + tf.memberName() : null;
        }
        return switch (u) {
            case HirExpr.Const c -> "C:" + c.meta().kind() + ":" + c.value();
            case HirExpr.VarRead vr ->
                    (!vr.var().cell()
                                    && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined()))
                            ? "V:" + vr.var().id()
                            : null;
            case HirExpr.ThisRef tr -> "THIS:" + tr.enclosingClassId();
            case HirExpr.Binary b -> {
                if (!HirArrayIdiomPass.isPureNothrowScalarBinary(b)) {
                    yield null;
                }
                String lk = exprStructuralKey(b.left(), immutableDefs);
                String rk = exprStructuralKey(b.right(), immutableDefs);
                yield (lk != null && rk != null)
                        ? "B:" + b.op() + ":" + b.meta().kind() + "(" + lk + "," + rk + ")"
                        : null;
            }
            default -> null;
        };
    }

    private static boolean isRepeatablePureArray(HirExpr expr) {
        HirExpr u = HirArrayIdiomPass.unwrapTransparent(expr);
        if (u.meta().checkedType() != null) {
            return false;
        }
        if (u instanceof HirExpr.VarRead vr) {
            return !vr.var().cell() && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined());
        }
        HirExpr.FieldGet fg = HirMatchers.asThisFieldGet(u);
        return fg != null
                && HirMatchers.thisField(fg).definitelyDefined()
                && fg.receiver().meta().nonNull()
                && isRepeatablePureReceiver(fg.receiver());
    }

    private static boolean isRepeatablePureReceiver(HirExpr expr) {
        HirExpr u = HirArrayIdiomPass.unwrapTransparent(expr);
        if (u.meta().checkedType() != null) {
            return false;
        }
        return switch (u) {
            case HirExpr.ThisRef ignored -> true;
            case HirExpr.VarRead vr ->
                    !vr.var().cell()
                            && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined());
            default -> false;
        };
    }
}
