package org.babblelang.backend.nativecpp;

import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirExpr;

/**
 * Emits 2x3 capability smart-pointer coercions, boxing/unboxing, scalar conversions, and {@code
 * is}/{@code as} runtime type checks ({@code BIP050-I1}–{@code BIP050-I3}).
 */
final class CppCoerceAndTypeCheckEmitter {
    private final CppFunctionEmitter fe;
    private final CppExprEmitter exprs;
    final CppDescriptorCheckEmitter descriptors;

    CppCoerceAndTypeCheckEmitter(CppFunctionEmitter fe, CppExprEmitter exprs) {
        this.fe = fe;
        this.exprs = exprs;
        this.descriptors = new CppDescriptorCheckEmitter(fe, exprs);
    }

    String boxToAnyExpr(EmitCtx ctx, CppVal val, int line) {
        return switch (val.type()) {
            case CppType.AnyRef ignored -> val.expr();
            case CppType.UnitType ignored ->
                    "babble::kNull".equals(val.expr())
                            ? "babble::BabbleAny()"
                            : "((void)(" + val.expr() + "), babble::BabbleAny())";
            case CppType.Scalar ignored -> "babble::bb_box(" + val.expr() + ")";
            case CppType.OptScalar ignored -> "babble::bb_box(" + val.expr() + ")";
            case CppType.Str ignored -> "(" + val.expr() + ").to_any()";
            case CppType.Exc ignored -> "(" + val.expr() + ").to_any()";
            case CppType.PodRecord pod -> pod.boxStructName() + "::box_any(" + val.expr() + ")";
            case CppType.OptPod op ->
                    "([&](const auto& _op) { return _op.is_null() ? babble::BabbleAny() : "
                            + op.pod().boxStructName()
                            + "::box_any(_op.val); })("
                            + val.expr()
                            + ")";
            case CppType.HeapRef hr -> {
                if (hr.isRawPointer()) {
                    yield "babble::bb_any_retain_raw(" + val.expr() + ")";
                }
                if (hr.isLoanPtr()) {
                    yield "babble::bb_any_from_loan(" + val.expr() + ")";
                }
                if (hr.isUniquePtr()) {
                    if (val.moved() || isTemporaryCExpr(val.expr())) {
                        yield "babble::BabbleAny(std::move(" + val.expr() + "))";
                    }
                    yield "babble::bb_any_retain_unique(" + val.expr() + ")";
                }
                yield "babble::BabbleAny(" + val.expr() + ")";
            }
            case CppType.Unsupported ignored -> "babble::BabbleAny()";
        };
    }

    private static boolean isTemporaryCExpr(String expr) {
        return expr.endsWith(")") || expr.startsWith("std::move(");
    }

    CppVal coerce(EmitCtx ctx, CppVal val, CppType target, int line) {
        if (val.type().equals(target)) {
            if (target instanceof CppType.HeapRef hr
                    && hr.isUniquePtr()
                    && !val.moved()
                    && !isTemporaryCExpr(val.expr())) {
                return new CppVal("std::move(" + val.expr() + ")", target, true);
            }
            return val;
        }
        if (target instanceof CppType.UnitType) {
            return new CppVal("((void)(" + val.expr() + "), babble::Unit{})", CppTypes.UNIT);
        }
        if (target instanceof CppType.AnyRef) {
            return new CppVal(boxToAnyExpr(ctx, val, line), target);
        }
        if (val.type() instanceof CppType.UnitType) {
            if (target instanceof CppType.OptScalar optT) {
                return new CppVal(optT.cppName() + "::none()", optT);
            }
            if (target instanceof CppType.OptPod optP) {
                return new CppVal(optP.defaultInitExpr(), optP);
            }
            if (target instanceof CppType.Str
                    || target instanceof CppType.Exc
                    || target instanceof CppType.HeapRef) {
                return new CppVal(target.defaultInitExpr(), target);
            }
            if ("babble::kNull".equals(val.expr())) {
                int site =
                        fe.linker.siteTable.recordDirect(
                                ctx.module.input.displayName(), ctx.frameSymbol, line);
                return unboxFromAny(ctx, "babble::BabbleAny()", target, site + "u");
            }
            return new CppVal(
                    "((void)(" + val.expr() + "), " + target.defaultInitExpr() + ")", target);
        }

        // Unbox from BabbleAny -> concrete target
        if (val.type() instanceof CppType.AnyRef) {
            int site =
                    fe.linker.siteTable.recordDirect(
                            ctx.module.input.displayName(), ctx.frameSymbol, line);
            return unboxFromAny(ctx, val.expr(), target, site + "u");
        }

        // Scalar <-> OptScalar
        if (target instanceof CppType.OptScalar optT) {
            if (val.type() instanceof CppType.Scalar sc) {
                String cast =
                        sc.kind() == optT.kind()
                                ? val.expr()
                                : "static_cast<"
                                        + CppTypes.primitiveCppName(optT.kind())
                                        + ">("
                                        + val.expr()
                                        + ")";
                return new CppVal(optT.cppName() + "::some(" + cast + ")", optT);
            }
            if (val.type() instanceof CppType.OptScalar) {
                return new CppVal(
                        "babble::bb_opt_cast<"
                                + CppTypes.primitiveCppName(optT.kind())
                                + ">("
                                + val.expr()
                                + ")",
                        optT);
            }
        }
        if (target instanceof CppType.Scalar scT) {
            if (val.type() instanceof CppType.Scalar scFrom) {
                if (scFrom.kind() == scT.kind()) return val;
                if (scT.kind() == PrimitiveKind.BOOL && scFrom.kind() == PrimitiveKind.CHAR) {
                    return new CppVal("((void)(" + val.expr() + "), true)", scT);
                }
                return new CppVal("static_cast<" + scT.cppName() + ">(" + val.expr() + ")", scT);
            }
            if (val.type() instanceof CppType.OptScalar optFrom) {
                int site =
                        fe.linker.siteTable.recordDirect(
                                ctx.module.input.displayName(), ctx.frameSymbol, line);
                String unboxed =
                        "babble::bb_non_null("
                                + val.expr()
                                + ", "
                                + CppNameMangler.formatCStringLiteral(
                                        CppDescriptorCheckEmitter.kindLabel(scT.kind()))
                                + ", "
                                + site
                                + "u)";
                if (optFrom.kind() != scT.kind()) {
                    unboxed = "static_cast<" + scT.cppName() + ">(" + unboxed + ")";
                }
                return new CppVal(unboxed, scT);
            }
        }

        if (target instanceof CppType.Str && val.type() instanceof CppType.Str) {
            return new CppVal(val.expr(), target);
        }
        if (target instanceof CppType.Exc && val.type() instanceof CppType.Exc) {
            return new CppVal(val.expr(), target);
        }

        // PodRecord <-> OptPod <-> HeapRef box
        if (val.type() instanceof CppType.PodRecord pod
                && target instanceof CppType.OptPod optP
                && pod.podStructName().equals(optP.pod().podStructName())) {
            return new CppVal(optP.cppName() + "::some(" + val.expr() + ")", optP);
        }
        if (val.type() instanceof CppType.OptPod optP
                && target instanceof CppType.PodRecord pod
                && optP.pod().podStructName().equals(pod.podStructName())) {
            int site =
                    fe.linker.siteTable.recordDirect(
                            ctx.module.input.displayName(), ctx.frameSymbol, line);
            ClassInfo ci = fe.linker.objects.classByTypeId(pod.babbleTypeId());
            String expected = ci != null ? ci.shape.name() : "record";
            return new CppVal(
                    "babble::bb_non_null("
                            + val.expr()
                            + ", "
                            + CppNameMangler.formatCStringLiteral(expected)
                            + ", "
                            + site
                            + "u)",
                    pod);
        }
        if (val.type() instanceof CppType.PodRecord pod
                && target instanceof CppType.HeapRef hr
                && hr.structName().equals(pod.boxStructName())) {
            CppVal boxed =
                    new CppVal(
                            pod.boxStructName() + "::box(" + val.expr() + ")",
                            hr.withCapAndBorrow(Capability.CONST_SHARED, BorrowFlavor.NONE));
            return coerce(ctx, boxed, target, line);
        }
        if (val.type() instanceof CppType.HeapRef hr
                && target instanceof CppType.PodRecord pod
                && hr.structName().equals(pod.boxStructName())) {
            int site =
                    fe.linker.siteTable.recordDirect(
                            ctx.module.input.displayName(), ctx.frameSymbol, line);
            String tmp = ctx.nextTemp("ub_pod");
            ctx.emitLine(hr.cppName() + " " + tmp + " = " + val.expr() + ";");
            String nullCond = hr.isRawPointer() ? "!" + tmp : tmp + ".is_null()";
            ClassInfo ci = fe.linker.objects.classByTypeId(pod.babbleTypeId());
            String expected = ci != null ? ci.shape.name() : "record";
            ctx.emitLine(
                    "if ("
                            + nullCond
                            + ") babble::bb_throw_type_err("
                            + CppNameMangler.formatCStringLiteral(expected)
                            + ", nullptr, "
                            + site
                            + "u);");
            return new CppVal(tmp + "->to_pod()", pod);
        }

        // HeapRef <-> HeapRef across 2x3 capability smart pointers (BIP050-D2)
        if (val.type() instanceof CppType.HeapRef src && target instanceof CppType.HeapRef dst) {
            return coerceHeapRef(ctx, val, src, dst);
        }

        if (val.type() instanceof CppType.Scalar
                || val.type() instanceof CppType.OptScalar
                || val.type() instanceof CppType.Str
                || val.type() instanceof CppType.Exc
                || val.type() instanceof CppType.PodRecord
                || val.type() instanceof CppType.OptPod
                || val.type() instanceof CppType.HeapRef) {
            int site =
                    fe.linker.siteTable.recordDirect(
                            ctx.module.input.displayName(), ctx.frameSymbol, line);
            return unboxFromAny(ctx, boxToAnyExpr(ctx, val, line), target, site + "u");
        }
        return val;
    }

    private static String castHeapRawPtr(
            String rawPtrExpr, String srcStruct, String dstStruct, boolean mut) {
        if ("nullptr".equals(rawPtrExpr)) {
            return "static_cast<" + (mut ? "" : "const ") + dstStruct + "*>(nullptr)";
        }
        String typedConstPtr =
                srcStruct.equals(dstStruct)
                        ? rawPtrExpr
                        : "reinterpret_cast<const " + dstStruct + "*>(" + rawPtrExpr + ")";
        return mut ? "const_cast<" + dstStruct + "*>(" + typedConstPtr + ")" : typedConstPtr;
    }

    private static CppVal coerceHeapRef(
            EmitCtx ctx, CppVal val, CppType.HeapRef src, CppType.HeapRef dst) {
        boolean rval = val.moved() || isTemporaryCExpr(val.expr());
        boolean sameStruct = src.structName().equals(dst.structName());
        if (!src.isRawPointer() && dst.isRawPointer() && rval) {
            String hold = ctx.nextTemp("ch");
            ctx.emitLine(src.cppName() + " " + hold + " = " + val.expr() + ";");
            val = new CppVal(hold, src);
            rval = false;
        }
        String rawPtrExpr = src.isRawPointer() ? val.expr() : "(" + val.expr() + ").get()";

        if (dst.isRawPointer()) {
            return new CppVal(
                    castHeapRawPtr(
                            rawPtrExpr, src.structName(), dst.structName(), !dst.cap().isConst()),
                    dst);
        }

        if (dst.isLoanPtr()) {
            if (src.isLoanPtr()) {
                if (src.cppName().equals(dst.cppName())) {
                    return new CppVal(val.expr(), dst, rval);
                }
                String inner = rval ? "std::move(" + val.expr() + ")" : val.expr();
                return new CppVal(dst.cppName() + "(" + inner + ")", dst, true);
            }
            if (src.isUniquePtr() && rval) {
                return new CppVal(
                        dst.cppName() + "::from_unique(std::move(" + val.expr() + "))", dst, true);
            }
            if (src.isConstSharedPtr() && rval) {
                return new CppVal(
                        dst.cppName() + "::from_shared(std::move(" + val.expr() + "))", dst, true);
            }
            if (src.isMutSharedPtr() && rval) {
                return new CppVal(
                        dst.cppName() + "::from_mut_shared(std::move(" + val.expr() + "))",
                        dst,
                        true);
            }
            if (src.isRawPointer()) {
                String castPtr =
                        castHeapRawPtr(
                                rawPtrExpr,
                                src.structName(),
                                dst.structName(),
                                !dst.cap().isConst());
                return new CppVal(dst.cppName() + "::borrowed(" + castPtr + ")", dst);
            }
            String castPtr = castHeapRawPtr(rawPtrExpr, src.structName(), dst.structName(), false);
            return new CppVal(dst.cppName() + "::retain_shared(" + castPtr + ")", dst, true);
        }

        if (dst.isUniquePtr()) {
            if (src.isUniquePtr() && rval && sameStruct) {
                if (dst.cap().isConst() && src.cap().isMut()) {
                    return new CppVal(
                            "babble::bb_freeze(std::move(" + val.expr() + "))", dst, true);
                }
                return new CppVal("std::move(" + val.expr() + ")", dst, true);
            }
            return new CppVal(
                    dst.cppName()
                            + "::retain("
                            + castHeapRawPtr(
                                    rawPtrExpr,
                                    src.structName(),
                                    dst.structName(),
                                    !dst.cap().isConst())
                            + ")",
                    dst,
                    true);
        }

        if (dst.isConstSharedPtr()) {
            if (src.isConstSharedPtr() && sameStruct) {
                return new CppVal(val.expr(), dst);
            }
            if (src.isUniquePtr() && rval && sameStruct) {
                return new CppVal(dst.cppName() + "(std::move(" + val.expr() + "))", dst, true);
            }
            if (!dst.copyableValue() && src.cap().isBorrowed()) {
                throw new IllegalStateException(
                        "Illegal borrowed -> const shared coercion: " + src + " -> " + dst);
            }
            if (dst.copyableValue() && src.isLoanPtr() && rval) {
                return new CppVal(
                        "babble::bb_adopt_copyable_loan<"
                                + dst.structName()
                                + ">("
                                + val.expr()
                                + ")",
                        dst,
                        true);
            }
            return new CppVal(
                    dst.cppName()
                            + "::retain("
                            + castHeapRawPtr(rawPtrExpr, src.structName(), dst.structName(), false)
                            + ")",
                    dst);
        }

        // dst is mut_shared_ptr<T>
        if (src.isMutSharedPtr() && sameStruct) {
            return new CppVal(val.expr(), dst);
        }
        if (src.isUniquePtr() && rval && sameStruct) {
            return new CppVal(dst.cppName() + "(std::move(" + val.expr() + "))", dst, true);
        }
        if (src.cap().isBorrowed()) {
            throw new IllegalStateException(
                    "Illegal borrowed -> mut shared coercion: " + src + " -> " + dst);
        }
        return new CppVal(
                dst.cppName()
                        + "::retain("
                        + castHeapRawPtr(rawPtrExpr, src.structName(), dst.structName(), true)
                        + ")",
                dst);
    }

    private CppVal unboxFromAny(EmitCtx ctx, String anyExpr, CppType target, String siteExpr) {
        return switch (target) {
            case CppType.AnyRef ar -> new CppVal(anyExpr, ar);
            case CppType.Scalar sc -> {
                String fn =
                        switch (sc.kind()) {
                            case BOOL -> "babble::bb_unbox_bool";
                            case CHAR -> "babble::bb_unbox_char";
                            case BYTE -> "babble::bb_unbox_byte";
                            case SHORT -> "babble::bb_unbox_short";
                            case INT -> "babble::bb_unbox_int";
                            case LONG -> "babble::bb_unbox_long";
                            case FLOAT -> "babble::bb_unbox_float";
                            case DOUBLE -> "babble::bb_unbox_double";
                            case NONE -> null;
                        };
                if (fn == null) {
                    yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                }
                String aTmp = ctx.nextTemp("us_p");
                String vTmp = ctx.nextTemp("us_v");
                ctx.emitLine("const babble::BabbleAny& " + aTmp + " = " + anyExpr + ";");
                ctx.emitLine(
                        "const "
                                + sc.cppName()
                                + " "
                                + vTmp
                                + " = "
                                + fn
                                + "("
                                + aTmp
                                + ".is_null() ? nullptr : &"
                                + aTmp
                                + "->hdr, "
                                + siteExpr
                                + ");");
                yield new CppVal(vTmp, sc);
            }
            case CppType.OptScalar opt -> {
                String aTmp = ctx.nextTemp("ua");
                String vTmp = ctx.nextTemp("ua_v");
                ctx.emitLine("const babble::BabbleAny& " + aTmp + " = " + anyExpr + ";");
                String fn =
                        switch (opt.kind()) {
                            case BOOL -> "babble::bb_unbox_bool";
                            case CHAR -> "babble::bb_unbox_char";
                            case BYTE -> "babble::bb_unbox_byte";
                            case SHORT -> "babble::bb_unbox_short";
                            case INT -> "babble::bb_unbox_int";
                            case LONG -> "babble::bb_unbox_long";
                            case FLOAT -> "babble::bb_unbox_float";
                            case DOUBLE -> "babble::bb_unbox_double";
                            case NONE -> "babble::bb_unbox_int";
                        };
                ctx.emitLine(
                        "const "
                                + opt.cppName()
                                + " "
                                + vTmp
                                + " = ("
                                + aTmp
                                + ".is_null() ? "
                                + opt.cppName()
                                + "::none() : "
                                + opt.cppName()
                                + "::some("
                                + fn
                                + "(&"
                                + aTmp
                                + "->hdr, "
                                + siteExpr
                                + ")));");
                yield new CppVal(vTmp, opt);
            }
            case CppType.Str st -> {
                String aTmp = ctx.nextTemp("us");
                String vTmp = ctx.nextTemp("us_v");
                ctx.emitLine("const babble::BabbleAny& " + aTmp + " = " + anyExpr + ";");
                String fn = st.nullable() ? "babble::bb_unbox_str" : "babble::bb_unbox_str_nn";
                ctx.emitLine(
                        "babble::RcStr "
                                + vTmp
                                + " = "
                                + fn
                                + "("
                                + aTmp
                                + ".is_null() ? nullptr : &"
                                + aTmp
                                + "->hdr, "
                                + siteExpr
                                + ");");
                yield new CppVal(vTmp, st);
            }
            case CppType.Exc ex -> {
                String aTmp = ctx.nextTemp("ue");
                String vTmp = ctx.nextTemp("ue_v");
                ctx.emitLine("const babble::BabbleAny& " + aTmp + " = " + anyExpr + ";");
                if (!ex.nullable()) {
                    ctx.emitLine(
                            "if ("
                                    + aTmp
                                    + ".is_null() || "
                                    + aTmp
                                    + "->hdr.type_id != babble::TypeIds::kException) babble::bb_throw_type_err(\"exception\", "
                                    + aTmp
                                    + ".is_null() ? nullptr : &"
                                    + aTmp
                                    + "->hdr, "
                                    + siteExpr
                                    + ");");
                } else {
                    ctx.emitLine(
                            "if (!"
                                    + aTmp
                                    + ".is_null() && "
                                    + aTmp
                                    + "->hdr.type_id != babble::TypeIds::kException) babble::bb_throw_type_err(\"exception?\", &"
                                    + aTmp
                                    + "->hdr, "
                                    + siteExpr
                                    + ");");
                }
                ctx.emitLine(
                        "babble::RcExc "
                                + vTmp
                                + " = ("
                                + aTmp
                                + ".is_null() ? babble::RcExc() : babble::RcExc::retain(reinterpret_cast<babble::BabbleExceptionObj*>(&"
                                + aTmp
                                + "->hdr)));");
                yield new CppVal(vTmp, ex);
            }
            case CppType.PodRecord pod -> {
                String aTmp = ctx.nextTemp("up");
                String vTmp = ctx.nextTemp("up_v");
                ctx.emitLine("const babble::BabbleAny& " + aTmp + " = " + anyExpr + ";");
                ClassInfo ci = fe.linker.objects.classByTypeId(pod.babbleTypeId());
                String expected = ci != null ? ci.shape.name() : "record";
                ctx.emitLine(
                        "if ("
                                + aTmp
                                + ".is_null() || "
                                + aTmp
                                + "->hdr.type_id != "
                                + pod.runtimeTypeId()
                                + "u) babble::bb_throw_type_err("
                                + CppNameMangler.formatCStringLiteral(expected)
                                + ", "
                                + aTmp
                                + ".is_null() ? nullptr : &"
                                + aTmp
                                + "->hdr, "
                                + siteExpr
                                + ");");
                ctx.emitLine(
                        "const "
                                + pod.cppName()
                                + " "
                                + vTmp
                                + " = reinterpret_cast<const "
                                + pod.boxStructName()
                                + "*>(&"
                                + aTmp
                                + "->hdr)->to_pod();");
                yield new CppVal(vTmp, pod);
            }
            case CppType.OptPod optP -> {
                String aTmp = ctx.nextTemp("uop");
                String vTmp = ctx.nextTemp("uop_v");
                ctx.emitLine("const babble::BabbleAny& " + aTmp + " = " + anyExpr + ";");
                ClassInfo ci = fe.linker.objects.classByTypeId(optP.pod().babbleTypeId());
                String expected = (ci != null ? ci.shape.name() : "record") + "?";
                ctx.emitLine(
                        "if (!"
                                + aTmp
                                + ".is_null() && "
                                + aTmp
                                + "->hdr.type_id != "
                                + optP.pod().runtimeTypeId()
                                + "u) babble::bb_throw_type_err("
                                + CppNameMangler.formatCStringLiteral(expected)
                                + ", &"
                                + aTmp
                                + "->hdr, "
                                + siteExpr
                                + ");");
                ctx.emitLine(
                        "const "
                                + optP.cppName()
                                + " "
                                + vTmp
                                + " = ("
                                + aTmp
                                + ".is_null() ? "
                                + optP.defaultInitExpr()
                                + " : "
                                + optP.cppName()
                                + "::some(reinterpret_cast<const "
                                + optP.pod().boxStructName()
                                + "*>(&"
                                + aTmp
                                + "->hdr)->to_pod()));");
                yield new CppVal(vTmp, optP);
            }
            case CppType.HeapRef hr -> {
                String aTmp = ctx.nextTemp("uh");
                if (hr.isRawPointer()) {
                    ctx.emitLine("babble::BabbleAny " + aTmp + " = " + anyExpr + ";");
                    emitHeapRefUnboxCheck(ctx, aTmp, hr, siteExpr);
                    String rawCast =
                            "("
                                    + aTmp
                                    + ".is_null() ? nullptr : reinterpret_cast<"
                                    + hr.structName()
                                    + "*>(&"
                                    + aTmp
                                    + "->hdr))";
                    yield new CppVal(rawCast, hr);
                }
                ctx.emitLine("const babble::BabbleAny& " + aTmp + " = " + anyExpr + ";");
                emitHeapRefUnboxCheck(ctx, aTmp, hr, siteExpr);
                String rawCast =
                        "("
                                + aTmp
                                + ".is_null() ? nullptr : reinterpret_cast<"
                                + hr.structName()
                                + "*>(&"
                                + aTmp
                                + "->hdr))";
                String vTmp = ctx.nextTemp("uh_v");
                if (hr.isLoanPtr()) {
                    ctx.emitLine(
                            hr.cppName()
                                    + " "
                                    + vTmp
                                    + " = "
                                    + hr.cppName()
                                    + "::retain_shared("
                                    + rawCast
                                    + ");");
                    yield new CppVal("std::move(" + vTmp + ")", hr, true);
                }
                if (hr.isUniquePtr()) {
                    ctx.emitLine(
                            hr.cppName()
                                    + " "
                                    + vTmp
                                    + " = ("
                                    + aTmp
                                    + ".is_null() ? "
                                    + hr.cppName()
                                    + "() : (babble::bb_inc_ref(&"
                                    + aTmp
                                    + "->hdr), "
                                    + hr.cppName()
                                    + "("
                                    + rawCast
                                    + ")));");
                    yield new CppVal("std::move(" + vTmp + ")", hr, true);
                }
                ctx.emitLine(
                        hr.cppName()
                                + " "
                                + vTmp
                                + " = "
                                + hr.cppName()
                                + "::retain("
                                + rawCast
                                + ");");
                yield new CppVal(vTmp, hr);
            }
            default -> new CppVal(target.defaultInitExpr(), target);
        };
    }

    private void emitHeapRefUnboxCheck(
            EmitCtx ctx, String aTmp, CppType.HeapRef hr, String siteExpr) {
        int rtid = hr.runtimeTypeId();
        if (rtid <= 0) return;
        String expected = expectedHeapRefLabel(hr);
        String typeCond =
                rtid == 19
                        ? "("
                                + aTmp
                                + "->hdr.type_id == babble::TypeIds::kArrRef || "
                                + aTmp
                                + "->hdr.type_id == babble::TypeIds::kArrPod)"
                        : "(" + aTmp + "->hdr.type_id == " + rtid + "u)";
        if (!hr.nullable()) {
            ctx.emitLine(
                    "if ("
                            + aTmp
                            + ".is_null() || !"
                            + typeCond
                            + ") babble::bb_throw_type_err("
                            + CppNameMangler.formatCStringLiteral(expected)
                            + ", "
                            + aTmp
                            + ".is_null() ? nullptr : &"
                            + aTmp
                            + "->hdr, "
                            + siteExpr
                            + ");");
        } else {
            ctx.emitLine(
                    "if (!"
                            + aTmp
                            + ".is_null() && !"
                            + typeCond
                            + ") babble::bb_throw_type_err("
                            + CppNameMangler.formatCStringLiteral(expected + "?")
                            + ", &"
                            + aTmp
                            + "->hdr, "
                            + siteExpr
                            + ");");
        }
    }

    private String expectedHeapRefLabel(CppType.HeapRef hr) {
        if (hr.babbleTypeId() != null) {
            ClassInfo ci = fe.linker.objects.classByTypeId(hr.babbleTypeId());
            if (ci != null) return ci.shape.name();
        }
        return switch (hr.runtimeTypeId()) {
            case 11 -> "array of byte";
            case 12 -> "array of short";
            case 13 -> "array of int";
            case 14 -> "array of long";
            case 15 -> "array of float";
            case 16 -> "array of double";
            case 17 -> "array of bool";
            case 18 -> "array of char";
            case 19, 33 -> "array";
            case 20 -> "tuple";
            case 21 -> "range";
            case 22 -> "list";
            case 23 -> "set";
            case 24 -> "map";
            case 25 -> "entry";
            case 26 -> "iterator";
            default -> "object";
        };
    }

    CppVal emitCheckedConvertFromAny(
            EmitCtx ctx,
            String anyExpr,
            String checkedDesc,
            CppType target,
            String siteExpr,
            int line) {
        if (checkedDesc == null || checkedDesc.isEmpty()) {
            return unboxFromAny(ctx, anyExpr, target, siteExpr);
        }
        String aTmp = ctx.nextTemp("chk_a");
        ctx.emitLine("babble::BabbleAny " + aTmp + " = " + anyExpr + ";");
        CppVal anyVal = new CppVal(aTmp, CppTypes.ANY);
        String ok = descriptors.emitRuntimeDescriptorCheck(ctx, anyVal, checkedDesc, line, true);
        emitTypeMismatchThrowBlock(ctx, ok, aTmp, checkedDesc, siteExpr);
        if (target instanceof CppType.AnyRef) {
            return new CppVal(widenAnyNumericIfNeeded(ctx, aTmp, checkedDesc, siteExpr), target);
        }
        return unboxFromAny(ctx, aTmp, target, siteExpr);
    }

    static CppVal widenToRank(CppVal v, int rank) {
        if (rank < 0) return v;
        PrimitiveKind targetKind = PrimitiveKind.ofNumericRank(rank);
        if (targetKind == PrimitiveKind.NONE) return v;
        if (v.type() instanceof CppType.Scalar sc
                && sc.kind().isNumeric()
                && sc.kind().numericRank() < rank) {
            CppType target = new CppType.Scalar(targetKind);
            return new CppVal("static_cast<" + target.cppName() + ">(" + v.expr() + ")", target);
        }
        if (v.type() instanceof CppType.OptScalar opt
                && opt.kind().isNumeric()
                && opt.kind().numericRank() < rank) {
            CppType.OptScalar target = new CppType.OptScalar(targetKind);
            return new CppVal(
                    "babble::bb_opt_cast<"
                            + CppTypes.primitiveCppName(targetKind)
                            + ">("
                            + v.expr()
                            + ")",
                    target);
        }
        if (v.type() instanceof CppType.AnyRef) {
            return new CppVal(
                    "babble::bb_widen_any_numeric(" + v.expr() + ", " + rank + ", 0u)", v.type());
        }
        return v;
    }

    CppVal emitConvert(EmitCtx ctx, HirExpr.Convert cv) {
        CppVal op = exprs.eval(ctx, cv.operand());
        if (!cv.isChecked()) {
            if (cv.targetKind() == PrimitiveKind.NONE) {
                if (op.type() instanceof CppType.Scalar sc) {
                    CppType.OptScalar optT = new CppType.OptScalar(sc.kind());
                    return new CppVal(optT.cppName() + "::some(" + op.expr() + ")", optT);
                }
                return op;
            }
            if (cv.targetKind() == PrimitiveKind.BOOL) {
                if (op.type() instanceof CppType.Scalar sc && sc.kind() == PrimitiveKind.BOOL) {
                    return op;
                }
                return new CppVal(
                        "babble::bb_truth(" + op.expr() + ")",
                        new CppType.Scalar(PrimitiveKind.BOOL));
            }
            return coerce(ctx, op, new CppType.Scalar(cv.targetKind()), cv.meta().line());
        }
        int site = fe.recordSite(ctx, cv.meta());
        String argTextLit = CppNameMangler.formatCStringLiteral(cv.checkedArgText());
        CppType resType = new CppType.Scalar(cv.targetKind());
        String helper =
                switch (cv.targetKind()) {
                    case BYTE -> "babble::bb_check_to_byte";
                    case SHORT -> "babble::bb_check_to_short";
                    case INT -> "babble::bb_check_to_int";
                    case LONG -> "babble::bb_check_to_long";
                    case FLOAT -> "babble::bb_check_to_float";
                    case DOUBLE -> "babble::bb_check_to_double";
                    case BOOL -> "babble::bb_check_to_bool";
                    case CHAR -> "babble::bb_check_to_char";
                    case NONE -> null;
                };
        if (helper == null) {
            return coerce(ctx, op, resType, cv.meta().line());
        }
        CppType inType =
                (op.type() instanceof CppType.Scalar || op.type() instanceof CppType.Str)
                        ? op.type()
                        : CppTypes.ANY;
        CppVal coercedIn =
                inType.equals(op.type()) ? op : coerce(ctx, op, inType, cv.meta().line());
        return new CppVal(
                helper + "(" + coercedIn.expr() + ", " + argTextLit + ", " + site + "u)", resType);
    }

    CppVal emitProvenConvert(EmitCtx ctx, HirExpr.ProvenConvert pv) {
        CppVal op = exprs.eval(ctx, pv.operand());
        return coerce(ctx, op, new CppType.Scalar(pv.targetKind()), pv.meta().line());
    }

    CppVal emitIs(EmitCtx ctx, HirExpr.Is is) {
        CppVal op = exprs.eval(ctx, is.left());
        String cond =
                emitDescriptorTestExpr(
                        ctx,
                        op,
                        is.builtin(),
                        is.target(),
                        is.intersectionTargets(),
                        is.descriptor(),
                        is.meta().line());
        return new CppVal(cond, new CppType.Scalar(PrimitiveKind.BOOL));
    }

    String emitSingleIsTargetTestExpr(CppVal val, LoweringTargets.IsTarget target) {
        return descriptors.emitSingleIsTargetTestExpr(val, target);
    }

    String emitDescriptorTestExpr(
            EmitCtx ctx,
            CppVal val,
            String builtin,
            LoweringTargets.IsTarget target,
            List<LoweringTargets.IsTarget> intersectionTargets,
            String descriptor,
            int line) {
        return descriptors.emitDescriptorTestExpr(
                ctx, val, builtin, target, intersectionTargets, descriptor, line, false);
    }

    CppVal emitAs(EmitCtx ctx, HirExpr.As as) {
        CppVal op = exprs.eval(ctx, as.left());
        String desc = as.targetDescriptor();
        if ((desc == null || desc.isEmpty()) && as.target() != null) {
            desc =
                    as.target().arrayDims() > 0
                            ? "babble_array|"
                                    + as.target().typeId()
                                    + "|"
                                    + as.target().arrayDims()
                                    + ":"
                                    + as.target().typeId()
                            : "babble|" + as.target().typeId() + "|" + as.target().typeId();
        }
        int site = fe.recordSite(ctx, as.meta());
        String tmp = ctx.nextTemp("as_v");
        String initExpr =
                (op.type() instanceof CppType.HeapRef hr
                                && hr.isUniquePtr()
                                && !op.moved()
                                && !isTemporaryCExpr(op.expr()))
                        ? "std::move(" + op.expr() + ")"
                        : op.expr();
        ctx.emitLine(op.type().cppName() + " " + tmp + " = " + initExpr + ";");
        CppVal lval = new CppVal(tmp, op.type());
        String ok =
                descriptors.emitDescriptorTestExpr(
                        ctx, lval, null, as.target(), List.of(), desc, as.meta().line(), true);
        String gotAnyTmp = ctx.nextTemp("as_any");
        ctx.emitLine("if (!(" + ok + ")) {");
        ctx.indent++;
        String gotAny = boxToAnyExpr(ctx, lval, as.meta().line());
        ctx.emitLine("babble::BabbleAny " + gotAnyTmp + " = " + gotAny + ";");
        emitThrowTypeErrorForDesc(ctx, gotAnyTmp, desc, site + "u");
        ctx.indent--;
        ctx.emitLine("}");
        CppVal rval = CppFunctionEmitter.rvalueTemp(tmp, op.type());
        CppType target = CppTypes.fromMeta(as.meta(), fe.linker.objects);
        if (op.type() instanceof CppType.HeapRef srcHr
                && srcHr.cap().isBorrowed()
                && target instanceof CppType.HeapRef dstHr) {
            Capability asCap =
                    as.meta() != null && as.meta().frozen()
                            ? Capability.CONST_BORROWED
                            : srcHr.cap();
            target = dstHr.withCapAndBorrow(asCap, BorrowFlavor.LOAN);
        }
        if (target instanceof CppType.AnyRef && desc != null) {
            String anyBoxed = boxToAnyExpr(ctx, rval, as.meta().line());
            String widened = widenAnyNumericIfNeeded(ctx, anyBoxed, desc, site + "u");
            return new CppVal(widened, target);
        }
        return coerce(ctx, rval, target, as.meta().line());
    }

    private void emitTypeMismatchThrowBlock(
            EmitCtx ctx, String okCond, String gotAnyVar, String desc, String siteExpr) {
        ctx.emitLine("if (!(" + okCond + ")) {");
        ctx.indent++;
        emitThrowTypeErrorForDesc(ctx, gotAnyVar, desc, siteExpr);
        ctx.indent--;
        ctx.emitLine("}");
    }

    private void emitThrowTypeErrorForDesc(
            EmitCtx ctx, String gotAnyVar, String desc, String siteExpr) {
        String display = extractDescriptorDisplay(desc);
        String gotTmp = ctx.nextTemp("te_got");
        ctx.emitLine(
                "babble::RcStr "
                        + gotTmp
                        + " = babble::bb_describe_type("
                        + gotAnyVar
                        + ".is_null() ? nullptr : &"
                        + gotAnyVar
                        + "->hdr);");
        if (desc != null && desc.startsWith("babble|")) {
            int last = desc.lastIndexOf('|');
            String expectedId = last > 0 ? desc.substring(last + 1) : "";
            int semi = expectedId.indexOf(';');
            if (semi >= 0) expectedId = expectedId.substring(0, semi);
            if (!expectedId.isEmpty()) {
                ctx.emitLine(
                        "if (!"
                                + gotAnyVar
                                + ".is_null() && "
                                + gotAnyVar
                                + "->hdr.type_id >= babble::TypeIds::kFirstUser && "
                                + gotTmp
                                + " == babble::RcStr::from_cstr("
                                + CppNameMangler.formatCStringLiteral(display)
                                + ")) {");
                ctx.indent++;
                ctx.emitLine(
                        "const babble::BabbleTypeDesc* _td = babble::detail::user_desc("
                                + gotAnyVar
                                + "->hdr.type_id);");
                ctx.emitLine(
                        "if (_td && _td->babble_type_id) "
                                + gotTmp
                                + " = babble::bb_concat("
                                + gotTmp
                                + ", babble::bb_concat(babble::RcStr::from_cstr("
                                + CppNameMangler.formatCStringLiteral(
                                        " (expected " + expectedId + ", got ")
                                + "), babble::bb_concat(babble::RcStr::from_cstr(_td->babble_type_id), babble::RcStr::from_cstr(\")\"))));");
                ctx.indent--;
                ctx.emitLine("}");
            }
        }
        ctx.emitLine(
                "babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr("
                        + CppNameMangler.formatCStringLiteral(
                                "Type error: expected " + display + ", got ")
                        + "), "
                        + gotTmp
                        + "), "
                        + siteExpr
                        + ");");
    }

    private static String widenAnyNumericIfNeeded(
            EmitCtx ctx, String anyExpr, String desc, String siteExpr) {
        int[] ranks = CppDescriptorCheckEmitter.numericTargetRanks(desc);
        if (ranks.length == 0) return anyExpr;
        if (ranks.length == 1) {
            return ranks[0] <= 0
                    ? anyExpr
                    : "babble::bb_widen_any_numeric("
                            + anyExpr
                            + ", "
                            + ranks[0]
                            + ", "
                            + siteExpr
                            + ")";
        }
        String wTmp = ctx.nextTemp("wn_a");
        String rTmp = ctx.nextTemp("wn_r");
        ctx.emitLine("babble::BabbleAny " + wTmp + " = " + anyExpr + ";");
        ctx.emitLine(
                "int32_t "
                        + rTmp
                        + " = babble::bb_num_rank_of("
                        + wTmp
                        + ".is_null() ? nullptr : &"
                        + wTmp
                        + "->hdr);");
        ctx.emitLine("if (" + rTmp + " >= 0) {");
        ctx.indent++;
        for (int i = 0; i < ranks.length; i++) {
            String prefix =
                    i == 0
                            ? "if (" + rTmp + " <= " + ranks[i] + ") "
                            : (i + 1 < ranks.length
                                    ? "else if (" + rTmp + " <= " + ranks[i] + ") "
                                    : "else ");
            ctx.emitLine(
                    prefix
                            + wTmp
                            + " = babble::bb_widen_any_numeric("
                            + wTmp
                            + ", "
                            + ranks[i]
                            + ", "
                            + siteExpr
                            + ");");
        }
        ctx.indent--;
        ctx.emitLine("}");
        return wTmp;
    }

    private static String extractDescriptorDisplay(String desc) {
        if (desc == null || desc.isEmpty()) return "value";
        int first = desc.indexOf('|');
        int last = desc.lastIndexOf('|');
        if (first >= 0 && last > first) {
            return desc.substring(first + 1, last);
        }
        return desc;
    }
}
