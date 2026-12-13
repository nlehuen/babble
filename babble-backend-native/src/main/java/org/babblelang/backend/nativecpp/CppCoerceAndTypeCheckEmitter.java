package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirExpr;

/**
 * Emits 2x3 capability smart-pointer coercions, boxing/unboxing, scalar conversions, and {@code
 * is}/{@code as} runtime type checks ({@code BIP050-I1}, {@code BIP050-I2}).
 */
final class CppCoerceAndTypeCheckEmitter {
    private final CppFunctionEmitter fe;
    private final CppExprEmitter exprs;

    CppCoerceAndTypeCheckEmitter(CppFunctionEmitter fe, CppExprEmitter exprs) {
        this.fe = fe;
        this.exprs = exprs;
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
            if (target instanceof CppType.Str
                    || target instanceof CppType.Exc
                    || target instanceof CppType.HeapRef) {
                return new CppVal(target.defaultInitExpr(), target);
            }
        }

        // Unbox from BabbleAny -> concrete target
        if (val.type() instanceof CppType.AnyRef) {
            int site =
                    fe.linker.siteTable.recordDirect(
                            ctx.module.input.displayName(), ctx.frameSymbol, line);
            return unboxFromAny(ctx, val.expr(), target, site);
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
                                + CppNameMangler.formatCStringLiteral(kindLabel(scT.kind()))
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

        // PodRecord <-> HeapRef box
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
            ctx.emitLine(
                    "if ("
                            + nullCond
                            + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                            + site
                            + "u);");
            return new CppVal(tmp + "->to_pod()", pod);
        }

        // HeapRef <-> HeapRef across 2x3 capability smart pointers (BIP050-D2)
        if (val.type() instanceof CppType.HeapRef src && target instanceof CppType.HeapRef dst) {
            return coerceHeapRef(ctx, val, src, dst);
        }

        if (val.type() instanceof CppType.OptScalar
                || val.type() instanceof CppType.Str
                || val.type() instanceof CppType.Exc
                || val.type() instanceof CppType.PodRecord
                || val.type() instanceof CppType.HeapRef) {
            int site =
                    fe.linker.siteTable.recordDirect(
                            ctx.module.input.displayName(), ctx.frameSymbol, line);
            return unboxFromAny(ctx, boxToAnyExpr(ctx, val, line), target, site);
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
            if (src.isLoanPtr() && sameStruct) {
                return new CppVal(val.expr(), dst, rval);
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
        return new CppVal(
                dst.cppName()
                        + "::retain("
                        + castHeapRawPtr(rawPtrExpr, src.structName(), dst.structName(), true)
                        + ")",
                dst);
    }

    private CppVal unboxFromAny(EmitCtx ctx, String anyExpr, CppType target, int site) {
        return switch (target) {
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
                yield fn == null
                        ? new CppVal("babble::Unit{}", CppTypes.UNIT)
                        : new CppVal(fn + "(" + anyExpr + ", " + site + "u)", sc);
            }
            case CppType.OptScalar opt -> {
                String aTmp = ctx.nextTemp("ua");
                ctx.emitLine("babble::BabbleAny " + aTmp + " = " + anyExpr + ";");
                CppVal inner = unboxFromAny(ctx, aTmp, new CppType.Scalar(opt.kind()), site);
                yield new CppVal(
                        "("
                                + aTmp
                                + ".is_null() ? "
                                + opt.cppName()
                                + "::none() : "
                                + opt.cppName()
                                + "::some("
                                + inner.expr()
                                + "))",
                        opt);
            }
            case CppType.Str st -> {
                String aTmp = ctx.nextTemp("us");
                ctx.emitLine("babble::BabbleAny " + aTmp + " = " + anyExpr + ";");
                if (!st.nullable()) {
                    ctx.emitLine(
                            "if ("
                                    + aTmp
                                    + ".is_null()) babble::bb_throw_msg(\"Type error: expected string, got null\", "
                                    + site
                                    + "u);");
                }
                yield new CppVal(
                        "("
                                + aTmp
                                + ".is_null() ? babble::RcStr() : babble::RcStr::retain(reinterpret_cast<const babble::BabbleString*>(&"
                                + aTmp
                                + "->hdr)))",
                        st);
            }
            case CppType.Exc ex -> {
                String aTmp = ctx.nextTemp("ue");
                ctx.emitLine("babble::BabbleAny " + aTmp + " = " + anyExpr + ";");
                yield new CppVal(
                        "("
                                + aTmp
                                + ".is_null() ? babble::RcExc() : babble::RcExc::retain(reinterpret_cast<babble::BabbleExceptionObj*>(&"
                                + aTmp
                                + "->hdr)))",
                        ex);
            }
            case CppType.PodRecord pod -> {
                String aTmp = ctx.nextTemp("up");
                ctx.emitLine("babble::BabbleAny " + aTmp + " = " + anyExpr + ";");
                ctx.emitLine(
                        "if ("
                                + aTmp
                                + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                + site
                                + "u);");
                yield new CppVal(
                        "reinterpret_cast<const "
                                + pod.boxStructName()
                                + "*>(&"
                                + aTmp
                                + "->hdr)->to_pod()",
                        pod);
            }
            case CppType.HeapRef hr -> {
                String aTmp = ctx.nextTemp("uh");
                ctx.emitLine("babble::BabbleAny " + aTmp + " = " + anyExpr + ";");
                String rawCast =
                        "("
                                + aTmp
                                + ".is_null() ? nullptr : reinterpret_cast<"
                                + hr.structName()
                                + "*>(&"
                                + aTmp
                                + "->hdr))";
                if (hr.isRawPointer()) {
                    yield new CppVal(rawCast, hr);
                }
                if (hr.isLoanPtr()) {
                    yield new CppVal(hr.cppName() + "::retain_shared(" + rawCast + ")", hr, true);
                }
                if (hr.isUniquePtr()) {
                    yield new CppVal(
                            "("
                                    + aTmp
                                    + ".is_null() ? "
                                    + hr.cppName()
                                    + "() : (babble::bb_inc_ref(&"
                                    + aTmp
                                    + "->hdr), "
                                    + hr.cppName()
                                    + "("
                                    + rawCast
                                    + ")))",
                            hr,
                            true);
                }
                yield new CppVal(hr.cppName() + "::retain(" + rawCast + ")", hr);
            }
            default -> new CppVal(target.defaultInitExpr(), target);
        };
    }

    static CppVal widenToRank(CppVal v, int rank) {
        if (rank < 0) return v;
        PrimitiveKind targetKind = PrimitiveKind.ofNumericRank(rank);
        if (targetKind == PrimitiveKind.NONE) return v;
        if (v.type() instanceof CppType.Scalar sc && sc.kind() != targetKind) {
            CppType target = new CppType.Scalar(targetKind);
            return new CppVal("static_cast<" + target.cppName() + ">(" + v.expr() + ")", target);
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
        String maybe = tryEmitSingleIsTargetTestExpr(val, target);
        return maybe != null ? maybe : "false";
    }

    private String tryEmitSingleIsTargetTestExpr(CppVal val, LoweringTargets.IsTarget target) {
        if (target == null) return null;
        if (val.type() instanceof CppType.PodRecord pod) {
            ClassInfo ci = fe.linker.objects.classByTypeId(pod.babbleTypeId());
            if (target.kind() == ClassShape.Kind.INTERFACE) {
                IfaceInfo ii = fe.linker.objects.ifaceByTypeId(target.typeId());
                if (ii == null && target.jvmInternalName() != null) {
                    ii = fe.linker.objects.ifaceByJvmName(target.jvmInternalName());
                }
                if (ii != null) {
                    return (ci != null && ci.implementedIfaces.contains(ii)) ? "true" : "false";
                }
                return null;
            }
            return pod.babbleTypeId().equals(target.typeId()) ? "true" : "false";
        }
        String anyExpr = CppExprEmitter.inlineBoxExpr(val);
        if (target.arrayDims() > 0) {
            return "([&](const babble::BabbleAny& _ist) { return !_ist.is_null() && ((_ist->hdr.type_id >= babble::TypeIds::kArrByte && _ist->hdr.type_id <= babble::TypeIds::kArrRef) || _ist->hdr.type_id == babble::TypeIds::kArrPod); })("
                    + anyExpr
                    + ")";
        }
        if (target.jvmInternalName() != null) {
            String coreBody =
                    switch (target.jvmInternalName()) {
                        case "java/util/List", "java/util/ArrayList" ->
                                "_ist->hdr.type_id == babble::TypeIds::kList";
                        case "java/util/Set", "java/util/LinkedHashSet" ->
                                "_ist->hdr.type_id == babble::TypeIds::kSet";
                        case "java/util/SortedSet", "java/util/NavigableSet", "java/util/TreeSet" ->
                                "_ist->hdr.type_id == babble::TypeIds::kSet && reinterpret_cast<const babble::BabbleSet*>(&_ist->hdr)->is_sorted";
                        case "java/util/Collection" ->
                                "(_ist->hdr.type_id == babble::TypeIds::kList || _ist->hdr.type_id == babble::TypeIds::kSet)";
                        case "java/util/Map", "java/util/LinkedHashMap" ->
                                "_ist->hdr.type_id == babble::TypeIds::kMap";
                        case "java/util/SortedMap", "java/util/NavigableMap", "java/util/TreeMap" ->
                                "_ist->hdr.type_id == babble::TypeIds::kMap && reinterpret_cast<const babble::BabbleMap*>(&_ist->hdr)->is_sorted";
                        case "java/util/Map$Entry" ->
                                "_ist->hdr.type_id == babble::TypeIds::kEntry";
                        case "java/util/Iterator" ->
                                "_ist->hdr.type_id == babble::TypeIds::kIterator";
                        case "java/lang/Iterable" ->
                                "babble::bb_is_builtin_iterable_type(_ist->hdr.type_id)";
                        case "java/lang/String", "java/lang/CharSequence" ->
                                "_ist->hdr.type_id == babble::TypeIds::kString";
                        case "org/babblelang/runtime/BabbleTuple" ->
                                "_ist->hdr.type_id == babble::TypeIds::kTuple";
                        case "org/babblelang/runtime/BabbleRange",
                                "org/babblelang/runtime/BabbleIntRange",
                                "org/babblelang/runtime/BabbleLongRange",
                                "org/babblelang/runtime/BabbleCharRange",
                                "org/babblelang/runtime/BabbleDoubleRange",
                                "org/babblelang/runtime/BabbleStringRange",
                                "org/babblelang/runtime/BabbleEnumRange" ->
                                "_ist->hdr.type_id == babble::TypeIds::kRange";
                        case "org/babblelang/runtime/jvm/BabbleException",
                                "java/lang/Throwable",
                                "java/lang/Exception",
                                "java/lang/RuntimeException" ->
                                "_ist->hdr.type_id == babble::TypeIds::kException";
                        case "java/lang/Number" ->
                                "(_ist->hdr.type_id >= babble::TypeIds::kBoxByte && _ist->hdr.type_id <= babble::TypeIds::kBoxDouble)";
                        default -> null;
                    };
            if (coreBody != null) {
                return "([&](const babble::BabbleAny& _ist) { return !_ist.is_null() && ("
                        + coreBody
                        + "); })("
                        + anyExpr
                        + ")";
            }
        }
        if (target.kind() == ClassShape.Kind.INTERFACE) {
            IfaceInfo ii = fe.linker.objects.ifaceByTypeId(target.typeId());
            if (ii == null && target.jvmInternalName() != null) {
                ii = fe.linker.objects.ifaceByJvmName(target.jvmInternalName());
            }
            if (ii == null) return null;
            return "([&](const babble::BabbleAny& _ist) { return !_ist.is_null() && babble::bb_implements_iface(&_ist->hdr, "
                    + ii.ifaceId
                    + "u); })("
                    + anyExpr
                    + ")";
        }
        ClassInfo ci = fe.linker.objects.classByTypeId(target.typeId());
        if (ci == null && target.jvmInternalName() != null) {
            ci = fe.linker.objects.classByJvmName(target.jvmInternalName());
        }
        if (ci == null) return null;
        return "([&](const babble::BabbleAny& _ist) { return !_ist.is_null() && _ist->hdr.type_id == "
                + ci.runtimeTypeId
                + "u; })("
                + anyExpr
                + ")";
    }

    String emitDescriptorTestExpr(
            EmitCtx ctx,
            CppVal val,
            String builtin,
            LoweringTargets.IsTarget target,
            List<LoweringTargets.IsTarget> intersectionTargets,
            String descriptor,
            int line) {
        val = exprs.materializeForSeq(ctx, val);
        if ("null".equals(builtin) || (descriptor != null && descriptor.startsWith("null|"))) {
            return exprs.emitIsNullExpr(val);
        }
        if ("any".equals(builtin) && (descriptor == null || descriptor.startsWith("any|"))) {
            return "(!(" + exprs.emitIsNullExpr(val) + "))";
        }
        if (intersectionTargets != null && !intersectionTargets.isEmpty()) {
            String tmp = ctx.nextTemp("is_it");
            ctx.emitLine("babble::BabbleAny " + tmp + " = " + boxToAnyExpr(ctx, val, line) + ";");
            CppVal av = new CppVal(tmp, CppTypes.ANY);
            List<String> parts = new ArrayList<>();
            for (LoweringTargets.IsTarget t : intersectionTargets) {
                parts.add(emitSingleIsTargetTestExpr(av, t));
            }
            return "(" + String.join(" && ", parts) + ")";
        }
        if (target != null) {
            String tmp = ctx.nextTemp("is_t");
            ctx.emitLine("babble::BabbleAny " + tmp + " = " + boxToAnyExpr(ctx, val, line) + ";");
            String direct = tryEmitSingleIsTargetTestExpr(new CppVal(tmp, CppTypes.ANY), target);
            if (direct != null) {
                return direct;
            }
        }
        if (descriptor != null && descriptor.startsWith("bounded|")) {
            return emitBoundedCheckExpr(ctx, val, descriptor, line);
        }
        if (descriptor != null && !descriptor.isEmpty()) {
            return emitRuntimeDescriptorCheck(ctx, val, descriptor, line);
        }
        if (builtin != null) {
            return emitRuntimeDescriptorCheck(ctx, val, builtin, line);
        }
        return "(!(" + exprs.emitIsNullExpr(val) + "))";
    }

    private String emitRuntimeDescriptorCheck(
            EmitCtx ctx, CppVal val, String descriptor, int line) {
        int first = descriptor.indexOf('|');
        int last = descriptor.lastIndexOf('|');
        String kind = first < 0 ? descriptor : descriptor.substring(0, first);
        String payload = (first >= 0 && last > first) ? descriptor.substring(last + 1) : "";
        if ("null".equals(kind)) return exprs.emitIsNullExpr(val);
        if ("nullable_any".equals(kind)) return "true";
        if ("any".equals(kind)) return "(!(" + exprs.emitIsNullExpr(val) + "))";
        if ("bounded".equals(kind)) return emitBoundedCheckExpr(ctx, val, descriptor, line);
        if ("union".equals(kind)) {
            String[] parts = payload.split(",", -1);
            List<String> alts = new ArrayList<>(parts.length);
            for (String p : parts) {
                alts.add(
                        "("
                                + emitRuntimeDescriptorCheck(ctx, val, CppTypes.decodeDesc(p), line)
                                + ")");
            }
            return "(" + String.join(" || ", alts) + ")";
        }
        if ("inter".equals(kind) || "intersection".equals(kind)) {
            String[] parts = payload.split(",", -1);
            List<String> conj = new ArrayList<>(parts.length);
            for (String p : parts) {
                conj.add(
                        "("
                                + emitRuntimeDescriptorCheck(ctx, val, CppTypes.decodeDesc(p), line)
                                + ")");
            }
            return "(" + String.join(" && ", conj) + ")";
        }
        if (val.type() instanceof CppType.Scalar sc) {
            return kindLabel(sc.kind()).equals(kind) ? "true" : "false";
        }
        if (val.type() instanceof CppType.OptScalar opt) {
            return kindLabel(opt.kind()).equals(kind)
                    ? "(!(" + val.expr() + ").is_null())"
                    : "false";
        }
        String aTmp = ctx.nextTemp("rd_a");
        ctx.emitLine("babble::BabbleAny " + aTmp + " = " + boxToAnyExpr(ctx, val, line) + ";");
        return switch (kind) {
            case "byte" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoxByte)";
            case "short" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoxShort)";
            case "int" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoxInt)";
            case "long" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoxLong)";
            case "float" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoxFloat)";
            case "double" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoxDouble)";
            case "bool" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoxBool)";
            case "char" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoxChar)";
            case "string" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kString)";
            case "exception" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kException)";
            case "list" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kList)";
            case "set" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kSet)";
            case "sortedset" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kSet && reinterpret_cast<const babble::BabbleSet*>(&"
                            + aTmp
                            + "->hdr)->is_sorted)";
            case "map" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kMap)";
            case "sortedmap" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kMap && reinterpret_cast<const babble::BabbleMap*>(&"
                            + aTmp
                            + "->hdr)->is_sorted)";
            case "entry" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kEntry)";
            case "tuple" -> {
                if (first < 0) {
                    yield "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kTuple)";
                }
                if (payload.isEmpty()) {
                    yield "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kTuple && reinterpret_cast<const babble::BabbleTuple*>(&"
                            + aTmp
                            + "->hdr)->len == 0)";
                }
                String[] parts = payload.split(",", -1);
                String tupOk = ctx.nextTemp("tp_ok");
                ctx.emitLine(
                        "bool "
                                + tupOk
                                + " = (!"
                                + aTmp
                                + ".is_null() && "
                                + aTmp
                                + "->hdr.type_id == babble::TypeIds::kTuple && reinterpret_cast<const babble::BabbleTuple*>(&"
                                + aTmp
                                + "->hdr)->len == "
                                + parts.length
                                + ");");
                ctx.emitLine("if (" + tupOk + ") {");
                ctx.indent++;
                for (int i = 0; i < parts.length; i++) {
                    ctx.emitLine("if (" + tupOk + ") {");
                    ctx.indent++;
                    String elemCheck =
                            emitRuntimeDescriptorCheck(
                                    ctx,
                                    new CppVal(
                                            "reinterpret_cast<const babble::BabbleTuple*>(&"
                                                    + aTmp
                                                    + "->hdr)->items["
                                                    + i
                                                    + "]",
                                            CppTypes.ANY),
                                    CppTypes.decodeDesc(parts[i]),
                                    line);
                    ctx.emitLine(tupOk + " = (" + elemCheck + ");");
                    ctx.indent--;
                    ctx.emitLine("}");
                }
                ctx.indent--;
                ctx.emitLine("}");
                yield tupOk;
            }
            case "range" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange)";
            case "array", "babble_array" -> {
                if ("array".equals(kind) && !payload.isEmpty()) {
                    String elemDesc = CppTypes.decodeDesc(payload);
                    String primArrId =
                            switch (elemDesc) {
                                case "byte" -> "babble::TypeIds::kArrByte";
                                case "short" -> "babble::TypeIds::kArrShort";
                                case "int" -> "babble::TypeIds::kArrInt";
                                case "long" -> "babble::TypeIds::kArrLong";
                                case "float" -> "babble::TypeIds::kArrFloat";
                                case "double" -> "babble::TypeIds::kArrDouble";
                                case "bool" -> "babble::TypeIds::kArrBool";
                                case "char" -> "babble::TypeIds::kArrChar";
                                default -> null;
                            };
                    if (primArrId != null) {
                        yield "(!"
                                + aTmp
                                + ".is_null() && "
                                + aTmp
                                + "->hdr.type_id == "
                                + primArrId
                                + ")";
                    }
                }
                yield "(!"
                        + aTmp
                        + ".is_null() && (("
                        + aTmp
                        + "->hdr.type_id >= babble::TypeIds::kArrByte && "
                        + aTmp
                        + "->hdr.type_id <= babble::TypeIds::kArrRef) || "
                        + aTmp
                        + "->hdr.type_id == babble::TypeIds::kArrPod))";
            }
            case "fn", "overload" ->
                    "(!"
                            + aTmp
                            + ".is_null() && ("
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kClosure || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoundMethod || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kOverloadSet || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kClassVal))";
            case "babble", "instance" -> {
                int semi = payload.indexOf(';');
                String btid = semi >= 0 ? payload.substring(0, semi) : payload;
                ClassInfo ci = fe.linker.objects.classByTypeId(btid);
                if (ci != null) {
                    yield "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == "
                            + ci.runtimeTypeId
                            + "u)";
                }
                IfaceInfo ii = fe.linker.objects.ifaceByTypeId(btid);
                if (ii != null) {
                    yield "(!"
                            + aTmp
                            + ".is_null() && babble::bb_implements_iface(&"
                            + aTmp
                            + "->hdr, "
                            + ii.ifaceId
                            + "u))";
                }
                yield "false";
            }
            case "java" -> emitJavaPayloadRuntimeCheck(aTmp, payload);
            default -> "(!" + aTmp + ".is_null())";
        };
    }

    private String emitBoundedCheckExpr(EmitCtx ctx, CppVal val, String descriptor, int line) {
        int last = descriptor.lastIndexOf('|');
        String payload = last >= 0 ? descriptor.substring(last + 1) : "";
        int colon = payload.indexOf(':');
        if (colon < 0) return "true";
        String baseName = payload.substring(0, colon);
        String valExpr;
        String prefix;
        String suffix;
        if (val.type() instanceof CppType.Scalar) {
            valExpr = val.expr();
            prefix = "(";
            suffix = ")";
        } else if (val.type() instanceof CppType.OptScalar) {
            valExpr = "(" + val.expr() + ".val)";
            prefix = "(" + val.expr() + ".has && (";
            suffix = "))";
        } else {
            String baseOk = emitRuntimeDescriptorCheck(ctx, val, baseName, line);
            String aTmp = ctx.nextTemp("bd_a");
            ctx.emitLine("babble::BabbleAny " + aTmp + " = " + boxToAnyExpr(ctx, val, line) + ";");
            valExpr = "babble::detail::box_as_i64(&" + aTmp + "->hdr)";
            prefix = "((" + baseOk + ") && (";
            suffix = "))";
        }
        String[] parts = payload.substring(colon + 1).split(";", -1);
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; i < parts.length; i++) {
            int dots = parts[i].indexOf("..", 1);
            long lo = Long.parseLong(parts[i].substring(0, dots));
            long hi = Long.parseLong(parts[i].substring(dots + 2));
            if (i > 0) sb.append(" || ");
            sb.append("(static_cast<int64_t>(")
                    .append(valExpr)
                    .append(") >= ")
                    .append(CppNameMangler.formatInt64(lo))
                    .append(" && static_cast<int64_t>(")
                    .append(valExpr)
                    .append(") <= ")
                    .append(CppNameMangler.formatInt64(hi))
                    .append(')');
        }
        sb.append(suffix);
        return sb.toString();
    }

    private static String emitJavaPayloadRuntimeCheck(String aTmp, String payload) {
        return switch (payload) {
            case "java.lang.String" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kString)";
            case "org.babblelang.runtime.jvm.BabbleException",
                    "java.lang.Throwable",
                    "java.lang.Exception",
                    "java.lang.RuntimeException" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kException)";
            case "java.lang.ArithmeticException" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->is_java_arith)";
            case "[B" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrByte)";
            case "[S" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrShort)";
            case "[I" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrInt)";
            case "[J" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrLong)";
            case "[F" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrFloat)";
            case "[D" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrDouble)";
            case "[Z" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrBool)";
            case "[C" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrChar)";
            case "java.util.List", "java.util.ArrayList" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kList)";
            case "java.util.SortedSet", "java.util.NavigableSet", "java.util.TreeSet" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kSet && reinterpret_cast<const babble::BabbleSet*>(&"
                            + aTmp
                            + "->hdr)->is_sorted)";
            case "java.util.Set", "java.util.LinkedHashSet" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kSet)";
            case "java.util.SortedMap", "java.util.NavigableMap", "java.util.TreeMap" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kMap && reinterpret_cast<const babble::BabbleMap*>(&"
                            + aTmp
                            + "->hdr)->is_sorted)";
            case "java.util.Map", "java.util.LinkedHashMap" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kMap)";
            case "java.util.Map$Entry" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kEntry)";
            case "org.babblelang.runtime.BabbleTuple", "org.babblelang.runtime.Tuple" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kTuple)";
            case "org.babblelang.runtime.BabbleRange",
                    "org.babblelang.runtime.BabbleIntRange",
                    "org.babblelang.runtime.BabbleLongRange",
                    "org.babblelang.runtime.BabbleCharRange",
                    "org.babblelang.runtime.BabbleDoubleRange",
                    "org.babblelang.runtime.BabbleStringRange",
                    "org.babblelang.runtime.BabbleEnumRange" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange)";
            default ->
                    payload.startsWith("[")
                            ? "(!"
                                    + aTmp
                                    + ".is_null() && "
                                    + aTmp
                                    + "->hdr.type_id == babble::TypeIds::kArrRef)"
                            : "(!" + aTmp + ".is_null())";
        };
    }

    CppVal emitAs(EmitCtx ctx, HirExpr.As as) {
        CppVal op = exprs.eval(ctx, as.left());
        String desc = as.targetDescriptor();
        int site = fe.recordSite(ctx, as.meta());
        String display = extractDescriptorDisplay(desc);
        String tmp = ctx.nextTemp("as_v");
        ctx.emitLine(op.type().cppName() + " " + tmp + " = " + op.expr() + ";");
        CppVal tmpVal = new CppVal(tmp, op.type(), true);
        String ok =
                emitDescriptorTestExpr(
                        ctx, tmpVal, null, as.target(), List.of(), desc, as.meta().line());
        ctx.emitLine("if (!(" + ok + ")) {");
        ctx.indent++;
        String gotAny = boxToAnyExpr(ctx, new CppVal(tmp, op.type()), as.meta().line());
        ctx.emitLine(
                "babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr("
                        + CppNameMangler.formatCStringLiteral(
                                "Type error: expected " + display + ", got ")
                        + "), babble::bb_to_str("
                        + gotAny
                        + ")), "
                        + site
                        + "u);");
        ctx.indent--;
        ctx.emitLine("}");
        CppType target = CppTypes.fromMeta(as.meta(), fe.linker.objects);
        return coerce(ctx, tmpVal, target, as.meta().line());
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

    private static String kindLabel(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "byte";
            case SHORT -> "short";
            case INT -> "int";
            case LONG -> "long";
            case FLOAT -> "float";
            case DOUBLE -> "double";
            case BOOL -> "bool";
            case CHAR -> "char";
            case NONE -> "any";
        };
    }
}
