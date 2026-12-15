package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;

/**
 * Lowers unary, binary, comparison, equality, {@code same}, and user operator-overloading
 * expressions ({@code plus}, {@code minus}, {@code times}, {@code div}, {@code floorDiv}, {@code
 * mod}, {@code neg}, {@code bitNot}, {@code bitAnd}, {@code bitOr}, {@code bitXor}, {@code shl},
 * {@code shr}, {@code ushr}) with strict left-to-right operand sequencing ({@code BIP050-I2}).
 */
final class CppOperatorEmitter {
    private final CppFunctionEmitter fe;

    CppOperatorEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
    }

    CppVal emitUnary(EmitCtx ctx, HirExpr.Unary u) {
        CppVal op = fe.exprs.eval(ctx, u.operand());
        if (u.op() == HirExpr.UnaryOp.NOT) {
            CppVal b =
                    fe.exprs.coerce(
                            ctx, op, new CppType.Scalar(PrimitiveKind.BOOL), u.meta().line());
            return new CppVal("(!" + b.expr() + ")", new CppType.Scalar(PrimitiveKind.BOOL));
        }
        String opMethod = u.op() == HirExpr.UnaryOp.NEGATE ? "neg" : "bitNot";
        if (!(op.type() instanceof CppType.Scalar) && !(op.type() instanceof CppType.OptScalar)) {
            ClassInfo ci = resolveUserClassOfType(op.type());
            if (ci != null) {
                var target = fe.linker.objects.findClassOrDefaultMethod(ci, opMethod, -1, null);
                if (target != null) {
                    return invokeOperatorMethod(ctx, ci, target, op, null, u.meta());
                }
            }
            int site = fe.recordSite(ctx, u.meta());
            String aAny = fe.exprs.boxToAnyExpr(ctx, op, u.meta().line());
            CppVal dyn =
                    new CppVal(
                            "babble::bcall<"
                                    + site
                                    + "u>([&]() { return babble::bb_dyn_unop("
                                    + CppNameMangler.formatCStringLiteral(opMethod)
                                    + ", "
                                    + aAny
                                    + ", "
                                    + site
                                    + "u); })",
                            CppTypes.ANY);
            return fe.exprs.coerce(
                    ctx, dyn, CppTypes.fromMeta(u.meta(), fe.linker.objects), u.meta().line());
        }
        return switch (u.op()) {
            case NOT -> throw new AssertionError();
            case NEGATE -> {
                PrimitiveKind resK =
                        u.meta().kind() != PrimitiveKind.NONE
                                ? u.meta().kind()
                                : (op.type() instanceof CppType.Scalar sc
                                        ? sc.kind()
                                        : (op.type() instanceof CppType.OptScalar os
                                                ? os.kind()
                                                : PrimitiveKind.INT));
                CppType resT = new CppType.Scalar(resK);
                CppVal num = fe.exprs.coerce(ctx, op, resT, u.meta().line());
                if (resK == PrimitiveKind.FLOAT || resK == PrimitiveKind.DOUBLE) {
                    yield new CppVal("(-" + num.expr() + ")", resT);
                }
                yield new CppVal(
                        "static_cast<"
                                + resT.cppName()
                                + ">(-static_cast<"
                                + (resK == PrimitiveKind.LONG ? "uint64_t" : "uint32_t")
                                + ">("
                                + num.expr()
                                + "))",
                        resT);
            }
            case BIT_NOT -> {
                PrimitiveKind resK =
                        u.meta().kind() != PrimitiveKind.NONE ? u.meta().kind() : PrimitiveKind.INT;
                CppType resT = new CppType.Scalar(resK);
                CppVal num = fe.exprs.coerce(ctx, op, resT, u.meta().line());
                yield new CppVal(
                        "static_cast<" + resT.cppName() + ">(~(" + num.expr() + "))", resT);
            }
        };
    }

    CppVal emitBinary(EmitCtx ctx, HirExpr.Binary b) {
        if ((b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ)
                && b.right() instanceof HirExpr.Const c
                && c.value() == null) {
            CppVal lhs = fe.exprs.eval(ctx, b.left());
            String isN = emitIsNullExpr(lhs);
            return new CppVal(
                    b.op() == HirExpr.BinaryOp.NEQ ? "(!" + isN + ")" : isN,
                    new CppType.Scalar(PrimitiveKind.BOOL));
        }
        if ((b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ)
                && b.left() instanceof HirExpr.Const c
                && c.value() == null) {
            CppVal rhs = fe.exprs.eval(ctx, b.right());
            String isN = emitIsNullExpr(rhs);
            return new CppVal(
                    b.op() == HirExpr.BinaryOp.NEQ ? "(!" + isN + ")" : isN,
                    new CppType.Scalar(PrimitiveKind.BOOL));
        }
        CppVal lhs = fe.exprs.evalPinnedForSeq(ctx, b.left());
        CppVal rhs =
                b.right() instanceof HirExpr.Const
                        ? fe.exprs.eval(ctx, b.right())
                        : fe.exprs.evalPinnedForSeq(ctx, b.right());
        return emitBinaryValues(ctx, b.op(), lhs, rhs, b.meta());
    }

    private ClassInfo resolveUserClassOfType(CppType t) {
        if (t instanceof CppType.PodRecord pod) {
            return fe.linker.objects.classByTypeId(pod.babbleTypeId());
        }
        if (t instanceof CppType.HeapRef hr && hr.babbleTypeId() != null) {
            return fe.linker.objects.classByTypeId(hr.babbleTypeId());
        }
        return null;
    }

    static String operatorMethodName(HirExpr.BinaryOp op) {
        return switch (op) {
            case ADD -> "plus";
            case SUB -> "minus";
            case MUL -> "times";
            case DIV -> "div";
            case FLOOR_DIV -> "floorDiv";
            case MOD -> "mod";
            case BIT_AND -> "bitAnd";
            case BIT_OR -> "bitOr";
            case BIT_XOR -> "bitXor";
            case SHL -> "shl";
            case SHR -> "shr";
            case USHR -> "ushr";
            default -> null;
        };
    }

    private CppVal invokeOperatorMethod(
            EmitCtx ctx,
            ClassInfo ci,
            CppProgramLinker.FunctionEntry target,
            CppVal lhs,
            CppVal rhs,
            ExprMeta meta) {
        int line = meta != null ? meta.line() : 0;
        int site = fe.recordSite(ctx, meta);
        String selfArg;
        if (ci.isPodRecord) {
            CppType podT = ci.podType();
            selfArg = fe.exprs.materializeForSeq(ctx, fe.exprs.coerce(ctx, lhs, podT, line)).expr();
        } else {
            Capability rCap =
                    target.hir().receiverCapability().isConst()
                            ? Capability.CONST_BORROWED
                            : Capability.MUT_BORROWED;
            CppType ptrT = ci.instanceType(rCap, BorrowFlavor.RAW_PTR, false);
            CppVal ptrV = fe.exprs.coerce(ctx, lhs, ptrT, line);
            String tmp = ctx.nextTemp("op_s");
            ctx.emitLine(ptrT.cppName() + " " + tmp + " = " + ptrV.expr() + ";");
            ctx.emitLine(
                    "if (!"
                            + tmp
                            + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                            + site
                            + "u);");
            selfArg = tmp;
        }
        List<String> args = new ArrayList<>();
        long optMask = 0L;
        for (int i = 0; i < target.paramTypes().size(); i++) {
            CppType pt = target.paramTypes().get(i);
            if (i == 0 && rhs != null) {
                args.add(
                        fe.exprs
                                .materializeForSeq(ctx, fe.exprs.coerce(ctx, rhs, pt, line))
                                .expr());
            } else {
                optMask |= (1L << i);
                args.add(pt.defaultInitExpr());
            }
        }
        return fe.calls.emitMethodOrFnCallWithPrefix(
                ctx,
                target,
                List.of(selfArg),
                new CppCallAndCoreEmitter.BoundCall(args, optMask),
                meta);
    }

    private CppProgramLinker.FunctionEntry selectBinaryOperatorOverload(
            ClassInfo ci, String opMethod, CppVal rhs) {
        Integer singleId = ci.hir.methodFunctionIds().get(opMethod);
        if (singleId != null && ci.mod.functions.containsKey(singleId)) {
            return ci.mod.functions.get(singleId);
        }
        List<Integer> ovIds = ci.hir.overloadMethodFunctionIds().get(opMethod);
        if (ovIds != null && !ovIds.isEmpty()) {
            boolean rhsIsScalar =
                    rhs.type() instanceof CppType.Scalar || rhs.type() instanceof CppType.OptScalar;
            for (int fid : ovIds) {
                var cand = ci.mod.functions.get(fid);
                if (cand == null || cand.paramTypes().isEmpty()) continue;
                CppType p0 = cand.paramTypes().get(0);
                if (p0.equals(rhs.type())) return cand;
                if (rhsIsScalar && p0 instanceof CppType.Scalar) return cand;
                if (rhs.type() instanceof CppType.PodRecord rPod
                        && p0 instanceof CppType.HeapRef pHr
                        && pHr.structName().equals(rPod.boxStructName())) {
                    return cand;
                }
                if (rhs.type() instanceof CppType.HeapRef rHr
                        && p0 instanceof CppType.PodRecord pPod
                        && rHr.structName().equals(pPod.boxStructName())) {
                    return cand;
                }
                if (rhs.type() instanceof CppType.HeapRef rHr
                        && p0 instanceof CppType.HeapRef pHr
                        && rHr.structName().equals(pHr.structName())) {
                    return cand;
                }
            }
        }
        return fe.linker.objects.findClassOrDefaultMethod(ci, opMethod, -1, null);
    }

    CppVal emitBinaryValues(
            EmitCtx ctx, HirExpr.BinaryOp op, CppVal lhs, CppVal rhs, ExprMeta meta) {
        if (op == HirExpr.BinaryOp.ADD
                && ((meta != null && meta.stringType())
                        || lhs.type() instanceof CppType.Str
                        || rhs.type() instanceof CppType.Str)) {
            String ls =
                    lhs.type() instanceof CppType.PodRecord podL
                            ? "babble::bb_to_str("
                                    + podL.boxStructName()
                                    + "::box("
                                    + lhs.expr()
                                    + "))"
                            : "babble::bb_to_str(" + lhs.expr() + ")";
            String lStrTmp = ctx.nextTemp("cs_l");
            ctx.emitLine("babble::RcStr " + lStrTmp + " = " + ls + ";");
            String rs =
                    rhs.type() instanceof CppType.PodRecord podR
                            ? "babble::bb_to_str("
                                    + podR.boxStructName()
                                    + "::box("
                                    + rhs.expr()
                                    + "))"
                            : "babble::bb_to_str(" + rhs.expr() + ")";
            return new CppVal("babble::bb_concat(" + lStrTmp + ", " + rs + ")", CppTypes.STR);
        }
        if (op.isComparison()) {
            return new CppVal(
                    emitComparisonOp(op, lhs, rhs), new CppType.Scalar(PrimitiveKind.BOOL));
        }

        boolean bothScalar =
                (lhs.type() instanceof CppType.Scalar || lhs.type() instanceof CppType.OptScalar)
                        && (rhs.type() instanceof CppType.Scalar
                                || rhs.type() instanceof CppType.OptScalar);
        if (!bothScalar) {
            String opMethod = operatorMethodName(op);
            ClassInfo ci = resolveUserClassOfType(lhs.type());
            if (ci != null && opMethod != null) {
                var target = selectBinaryOperatorOverload(ci, opMethod, rhs);
                if (target != null) {
                    return invokeOperatorMethod(ctx, ci, target, lhs, rhs, meta);
                }
            }
            if (opMethod != null) {
                int line = meta != null ? meta.line() : 0;
                int site = fe.recordSite(ctx, meta);
                String aAny = fe.exprs.boxToAnyExpr(ctx, lhs, line);
                String aTmp = ctx.nextTemp("op_l");
                ctx.emitLine("babble::BabbleAny " + aTmp + " = " + aAny + ";");
                String bAny = fe.exprs.boxToAnyExpr(ctx, rhs, line);
                String bTmp = ctx.nextTemp("op_r");
                ctx.emitLine("babble::BabbleAny " + bTmp + " = " + bAny + ";");
                CppVal dyn =
                        new CppVal(
                                "babble::bcall<"
                                        + site
                                        + "u>([&]() { return babble::bb_dyn_binop("
                                        + CppNameMangler.formatCStringLiteral(opMethod)
                                        + ", "
                                        + aTmp
                                        + ", "
                                        + bTmp
                                        + ", "
                                        + site
                                        + "u); })",
                                CppTypes.ANY);
                CppType outT =
                        meta != null ? CppTypes.fromMeta(meta, fe.linker.objects) : CppTypes.ANY;
                if (outT instanceof CppType.UnitType) outT = CppTypes.ANY;
                return fe.exprs.coerce(ctx, dyn, outT, line);
            }
        }

        PrimitiveKind kL =
                lhs.type() instanceof CppType.Scalar s
                        ? s.kind()
                        : (lhs.type() instanceof CppType.OptScalar o
                                ? o.kind()
                                : PrimitiveKind.INT);
        PrimitiveKind kR =
                rhs.type() instanceof CppType.Scalar s
                        ? s.kind()
                        : (rhs.type() instanceof CppType.OptScalar o
                                ? o.kind()
                                : PrimitiveKind.INT);
        PrimitiveKind resKind =
                (meta != null && meta.kind() != PrimitiveKind.NONE)
                        ? meta.kind()
                        : (op.isShift()
                                ? (kL == PrimitiveKind.LONG
                                        ? PrimitiveKind.LONG
                                        : PrimitiveKind.INT)
                                : PrimitiveKind.promoteNumeric(kL, kR));
        CppType resType = new CppType.Scalar(resKind);
        int line = meta != null ? meta.line() : 0;

        if (op.isShift()) {
            boolean is64 = resKind == PrimitiveKind.LONG;
            CppType lhsTarget = new CppType.Scalar(is64 ? PrimitiveKind.LONG : PrimitiveKind.INT);
            CppVal cL = fe.exprs.materializeForSeq(ctx, fe.exprs.coerce(ctx, lhs, lhsTarget, line));
            CppVal cR = fe.exprs.coerce(ctx, rhs, lhsTarget, line);
            String fn =
                    switch (op) {
                        case SHL -> is64 ? "babble::bb_shl64" : "babble::bb_shl32";
                        case SHR -> is64 ? "babble::bb_shr64" : "babble::bb_shr32";
                        case USHR -> is64 ? "babble::bb_ushr64" : "babble::bb_ushr32";
                        default -> throw new AssertionError();
                    };
            return new CppVal(fn + "(" + cL.expr() + ", " + cR.expr() + ")", lhsTarget);
        }

        CppVal cL = fe.exprs.materializeForSeq(ctx, fe.exprs.coerce(ctx, lhs, resType, line));
        CppVal cR = fe.exprs.coerce(ctx, rhs, resType, line);
        boolean isFp = resKind == PrimitiveKind.FLOAT || resKind == PrimitiveKind.DOUBLE;
        boolean isInt32Or64 = resKind == PrimitiveKind.INT || resKind == PrimitiveKind.LONG;
        String uIntT = resKind == PrimitiveKind.LONG ? "uint64_t" : "uint32_t";

        return switch (op) {
            case ADD ->
                    isInt32Or64
                            ? new CppVal(
                                    "static_cast<"
                                            + resType.cppName()
                                            + ">(static_cast<"
                                            + uIntT
                                            + ">("
                                            + cL.expr()
                                            + ") + static_cast<"
                                            + uIntT
                                            + ">("
                                            + cR.expr()
                                            + "))",
                                    resType)
                            : new CppVal("(" + cL.expr() + " + " + cR.expr() + ")", resType);
            case SUB ->
                    isInt32Or64
                            ? new CppVal(
                                    "static_cast<"
                                            + resType.cppName()
                                            + ">(static_cast<"
                                            + uIntT
                                            + ">("
                                            + cL.expr()
                                            + ") - static_cast<"
                                            + uIntT
                                            + ">("
                                            + cR.expr()
                                            + "))",
                                    resType)
                            : new CppVal("(" + cL.expr() + " - " + cR.expr() + ")", resType);
            case MUL ->
                    isInt32Or64
                            ? new CppVal(
                                    "static_cast<"
                                            + resType.cppName()
                                            + ">(static_cast<"
                                            + uIntT
                                            + ">("
                                            + cL.expr()
                                            + ") * static_cast<"
                                            + uIntT
                                            + ">("
                                            + cR.expr()
                                            + "))",
                                    resType)
                            : new CppVal("(" + cL.expr() + " * " + cR.expr() + ")", resType);
            case DIV -> {
                if (isFp) {
                    yield new CppVal("(" + cL.expr() + " / " + cR.expr() + ")", resType);
                }
                int site = fe.recordSite(ctx, meta);
                yield new CppVal(
                        "babble::bb_div_trunc<"
                                + resType.cppName()
                                + ">("
                                + cL.expr()
                                + ", "
                                + cR.expr()
                                + ", "
                                + site
                                + "u)",
                        resType);
            }
            case FLOOR_DIV -> {
                if (isFp) {
                    String e =
                            "babble::bb_floordiv_fp(static_cast<double>("
                                    + cL.expr()
                                    + "), static_cast<double>("
                                    + cR.expr()
                                    + "))";
                    if (resKind == PrimitiveKind.FLOAT) e = "static_cast<float>(" + e + ")";
                    yield new CppVal(e, resType);
                }
                int site = fe.recordSite(ctx, meta);
                yield new CppVal(
                        "babble::bb_floordiv<"
                                + resType.cppName()
                                + ">("
                                + cL.expr()
                                + ", "
                                + cR.expr()
                                + ", "
                                + site
                                + "u)",
                        resType);
            }
            case MOD -> {
                if (isFp) {
                    String e =
                            "babble::bb_floormod_fp(static_cast<double>("
                                    + cL.expr()
                                    + "), static_cast<double>("
                                    + cR.expr()
                                    + "))";
                    if (resKind == PrimitiveKind.FLOAT) e = "static_cast<float>(" + e + ")";
                    yield new CppVal(e, resType);
                }
                int site = fe.recordSite(ctx, meta);
                yield new CppVal(
                        "babble::bb_floormod<"
                                + resType.cppName()
                                + ">("
                                + cL.expr()
                                + ", "
                                + cR.expr()
                                + ", "
                                + site
                                + "u)",
                        resType);
            }
            case BIT_AND ->
                    new CppVal(
                            "static_cast<"
                                    + resType.cppName()
                                    + ">("
                                    + cL.expr()
                                    + " & "
                                    + cR.expr()
                                    + ")",
                            resType);
            case BIT_OR ->
                    new CppVal(
                            "static_cast<"
                                    + resType.cppName()
                                    + ">("
                                    + cL.expr()
                                    + " | "
                                    + cR.expr()
                                    + ")",
                            resType);
            case BIT_XOR ->
                    new CppVal(
                            "static_cast<"
                                    + resType.cppName()
                                    + ">("
                                    + cL.expr()
                                    + " ^ "
                                    + cR.expr()
                                    + ")",
                            resType);
            default -> throw new AssertionError("Unexpected op: " + op);
        };
    }

    String emitComparisonOp(HirExpr.BinaryOp op, CppVal lhs, CppVal rhs) {
        String cppOp =
                switch (op) {
                    case EQ -> "==";
                    case NEQ -> "!=";
                    case LT -> "<";
                    case LTE -> "<=";
                    case GT -> ">";
                    case GTE -> ">=";
                    default -> "==";
                };
        if (lhs.type() instanceof CppType.UnitType) {
            String isN = emitIsNullExpr(rhs);
            return op == HirExpr.BinaryOp.NEQ ? "(!" + isN + ")" : isN;
        }
        if (rhs.type() instanceof CppType.UnitType) {
            String isN = emitIsNullExpr(lhs);
            return op == HirExpr.BinaryOp.NEQ ? "(!" + isN + ")" : isN;
        }
        if (lhs.type() instanceof CppType.Scalar sL && rhs.type() instanceof CppType.Scalar sR) {
            if (sL.kind().isNumeric() && sR.kind().isNumeric()) {
                PrimitiveKind cmpK = PrimitiveKind.comparisonKind(sL.kind(), sR.kind());
                String t = CppTypes.primitiveCppName(cmpK);
                String l =
                        sL.kind() == cmpK
                                ? lhs.expr()
                                : "static_cast<" + t + ">(" + lhs.expr() + ")";
                String r =
                        sR.kind() == cmpK
                                ? rhs.expr()
                                : "static_cast<" + t + ">(" + rhs.expr() + ")";
                return "(" + l + " " + cppOp + " " + r + ")";
            }
            if (sL.kind() != sR.kind()) {
                return "((void)("
                        + lhs.expr()
                        + "), (void)("
                        + rhs.expr()
                        + "), "
                        + (op == HirExpr.BinaryOp.NEQ ? "true" : "false")
                        + ")";
            }
            return "(" + lhs.expr() + " " + cppOp + " " + rhs.expr() + ")";
        }
        if (lhs.type() instanceof CppType.OptScalar oL
                && rhs.type() instanceof CppType.OptScalar oR) {
            if (oL.kind().isNumeric() && oR.kind().isNumeric() && oL.kind() != oR.kind()) {
                PrimitiveKind cmpK = PrimitiveKind.comparisonKind(oL.kind(), oR.kind());
                String t = CppTypes.primitiveCppName(cmpK);
                return "(babble::bb_opt_cast<"
                        + t
                        + ">("
                        + lhs.expr()
                        + ") "
                        + cppOp
                        + " babble::bb_opt_cast<"
                        + t
                        + ">("
                        + rhs.expr()
                        + "))";
            }
            if (oL.kind() != oR.kind()) {
                String bothNull =
                        "((" + lhs.expr() + ").is_null() && (" + rhs.expr() + ").is_null())";
                return op == HirExpr.BinaryOp.NEQ ? "(!" + bothNull + ")" : bothNull;
            }
            return "(" + lhs.expr() + " " + cppOp + " " + rhs.expr() + ")";
        }
        if (lhs.type() instanceof CppType.OptScalar oL && rhs.type() instanceof CppType.Scalar sR) {
            if (oL.kind() != sR.kind() && !(oL.kind().isNumeric() && sR.kind().isNumeric())) {
                return "((void)("
                        + lhs.expr()
                        + "), (void)("
                        + rhs.expr()
                        + "), "
                        + (op == HirExpr.BinaryOp.NEQ ? "true" : "false")
                        + ")";
            }
            PrimitiveKind cmpK =
                    (oL.kind().isNumeric() && sR.kind().isNumeric())
                            ? PrimitiveKind.comparisonKind(oL.kind(), sR.kind())
                            : oL.kind();
            String t = CppTypes.primitiveCppName(cmpK);
            String lOpt =
                    oL.kind() == cmpK
                            ? lhs.expr()
                            : "babble::bb_opt_cast<" + t + ">(" + lhs.expr() + ")";
            String rOpt =
                    "babble::Opt<" + t + ">::some(static_cast<" + t + ">(" + rhs.expr() + "))";
            return "(" + lOpt + " " + cppOp + " " + rOpt + ")";
        }
        if (lhs.type() instanceof CppType.Scalar sL && rhs.type() instanceof CppType.OptScalar oR) {
            if (sL.kind() != oR.kind() && !(sL.kind().isNumeric() && oR.kind().isNumeric())) {
                return "((void)("
                        + lhs.expr()
                        + "), (void)("
                        + rhs.expr()
                        + "), "
                        + (op == HirExpr.BinaryOp.NEQ ? "true" : "false")
                        + ")";
            }
            PrimitiveKind cmpK =
                    (sL.kind().isNumeric() && oR.kind().isNumeric())
                            ? PrimitiveKind.comparisonKind(sL.kind(), oR.kind())
                            : oR.kind();
            String t = CppTypes.primitiveCppName(cmpK);
            String lOpt =
                    "babble::Opt<" + t + ">::some(static_cast<" + t + ">(" + lhs.expr() + "))";
            String rOpt =
                    oR.kind() == cmpK
                            ? rhs.expr()
                            : "babble::bb_opt_cast<" + t + ">(" + rhs.expr() + ")";
            return "(" + lOpt + " " + cppOp + " " + rOpt + ")";
        }
        if (lhs.type() instanceof CppType.Str && rhs.type() instanceof CppType.Str) {
            if (op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
                return "(" + lhs.expr() + " " + cppOp + " " + rhs.expr() + ")";
            }
            return "(babble::bb_str_compare_to("
                    + lhs.expr()
                    + ", "
                    + rhs.expr()
                    + ", 0u) "
                    + cppOp
                    + " 0)";
        }
        if (op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
            CppType.PodRecord pL = extractPodIfDefaultEq(lhs.type());
            CppType.PodRecord pR = extractPodIfDefaultEq(rhs.type());
            if (pL != null && pR != null && pL.podStructName().equals(pR.podStructName())) {
                String eq = emitPodOrOptEqExpr(lhs, rhs);
                return op == HirExpr.BinaryOp.NEQ ? "(!" + eq + ")" : eq;
            }
        }
        String aAny = inlineBoxExpr(lhs);
        String bAny = inlineBoxExpr(rhs);
        if (op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
            String eq = "babble::bb_any_equals(" + aAny + ", " + bAny + ", false, 0u)";
            return op == HirExpr.BinaryOp.NEQ ? "(!" + eq + ")" : eq;
        }
        return "(babble::bb_any_compare(" + aAny + ", " + bAny + ", 0u) " + cppOp + " 0)";
    }

    static String inlineBoxExpr(CppVal v) {
        return switch (v.type()) {
            case CppType.AnyRef ignored -> v.expr();
            case CppType.UnitType ignored -> "babble::BabbleAny()";
            case CppType.Scalar ignored -> "babble::bb_box(" + v.expr() + ")";
            case CppType.OptScalar ignored -> "babble::bb_box(" + v.expr() + ")";
            case CppType.Str ignored -> "(" + v.expr() + ").to_any()";
            case CppType.Exc ignored -> "(" + v.expr() + ").to_any()";
            case CppType.PodRecord pod -> pod.boxStructName() + "::box_any(" + v.expr() + ")";
            case CppType.OptPod op ->
                    "([&](const auto& _op) { return _op.is_null() ? babble::BabbleAny() : "
                            + op.pod().boxStructName()
                            + "::box_any(_op.val); })("
                            + v.expr()
                            + ")";
            case CppType.HeapRef hr -> {
                if (hr.isRawPointer()) {
                    yield "babble::bb_any_retain_raw(" + v.expr() + ")";
                }
                if (hr.isLoanPtr()) {
                    yield "babble::bb_any_from_loan(" + v.expr() + ")";
                }
                if (hr.isUniquePtr()) {
                    yield "babble::bb_any_retain_unique(" + v.expr() + ")";
                }
                yield "babble::BabbleAny(" + v.expr() + ")";
            }
            case CppType.Unsupported ignored -> "babble::BabbleAny()";
        };
    }

    String emitEqualsExpr(CppVal a, CppVal b) {
        return emitComparisonOp(HirExpr.BinaryOp.EQ, a, b);
    }

    String emitSameExpr(CppVal a, CppVal b) {
        if (a.type() instanceof CppType.Scalar sA && b.type() instanceof CppType.Scalar sB) {
            if (sA.kind() == PrimitiveKind.DOUBLE && sB.kind() == PrimitiveKind.DOUBLE) {
                return "(babble::bb_f64_total_cmp(" + a.expr() + ", " + b.expr() + ") == 0)";
            }
            if (sA.kind() == PrimitiveKind.FLOAT && sB.kind() == PrimitiveKind.FLOAT) {
                return "(babble::bb_f32_total_cmp(" + a.expr() + ", " + b.expr() + ") == 0)";
            }
            if (sA.kind() != sB.kind()) {
                if (sA.kind().isNumeric() && sB.kind().isNumeric()) {
                    return "babble::bb_any_equals("
                            + inlineBoxExpr(a)
                            + ", "
                            + inlineBoxExpr(b)
                            + ", true, 0u)";
                }
                return "false";
            }
            return "(" + a.expr() + " == " + b.expr() + ")";
        }
        if (a.type() instanceof CppType.OptScalar oA && b.type() instanceof CppType.OptScalar oB) {
            if (oA.kind() == PrimitiveKind.DOUBLE && oB.kind() == PrimitiveKind.DOUBLE) {
                return "babble::bb_opt_f64_same(" + a.expr() + ", " + b.expr() + ")";
            }
            if (oA.kind() == PrimitiveKind.FLOAT && oB.kind() == PrimitiveKind.FLOAT) {
                return "babble::bb_opt_f32_same(" + a.expr() + ", " + b.expr() + ")";
            }
            if (oA.kind() != oB.kind()) {
                return "(" + a.expr() + ".is_null() && " + b.expr() + ".is_null())";
            }
            return "(" + a.expr() + " == " + b.expr() + ")";
        }
        CppType.PodRecord pA =
                a.type() instanceof CppType.PodRecord p
                        ? p
                        : (a.type() instanceof CppType.OptPod op ? op.pod() : null);
        CppType.PodRecord pB =
                b.type() instanceof CppType.PodRecord p
                        ? p
                        : (b.type() instanceof CppType.OptPod op ? op.pod() : null);
        if (pA != null && pB != null && pA.podStructName().equals(pB.podStructName())) {
            return emitPodOrOptEqExpr(a, b);
        }
        String aAny = inlineBoxExpr(a);
        String bAny = inlineBoxExpr(b);
        return "babble::bb_any_equals(" + aAny + ", " + bAny + ", true, 0u)";
    }

    String emitIsNullExpr(CppVal v) {
        if (v.type() instanceof CppType.Scalar || v.type() instanceof CppType.PodRecord) {
            return "false";
        }
        if (v.type() instanceof CppType.UnitType) {
            return "true";
        }
        if (v.type() instanceof CppType.HeapRef hr && hr.isRawPointer()) {
            return "(" + v.expr() + " == nullptr)";
        }
        return "((" + v.expr() + ").is_null())";
    }

    private CppType.PodRecord extractPodIfDefaultEq(CppType t) {
        CppType.PodRecord pod =
                t instanceof CppType.PodRecord p
                        ? p
                        : (t instanceof CppType.OptPod op ? op.pod() : null);
        if (pod == null) return null;
        ClassInfo ci = fe.linker.objects.classByTypeId(pod.babbleTypeId());
        return (ci != null && fe.linker.objects.findMethodFunction(ci, "equals", -1) == null)
                ? pod
                : null;
    }

    private static String emitPodOrOptEqExpr(CppVal lhs, CppVal rhs) {
        boolean lOpt = lhs.type() instanceof CppType.OptPod;
        boolean rOpt = rhs.type() instanceof CppType.OptPod;
        if (lOpt == rOpt) {
            return "((" + lhs.expr() + ") == (" + rhs.expr() + "))";
        }
        String optE = lOpt ? lhs.expr() : rhs.expr();
        String podE = lOpt ? rhs.expr() : lhs.expr();
        return "([&](const auto& _o, const auto& _p) { return !_o.is_null() && (_o.val == _p); })("
                + optE
                + ", "
                + podE
                + ")";
    }
}
