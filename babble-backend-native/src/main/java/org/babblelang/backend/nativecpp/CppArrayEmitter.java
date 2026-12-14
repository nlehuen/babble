package org.babblelang.backend.nativecpp;

import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirExpr;

/**
 * Lowers typed primitive, unboxed POD-record, and covariant-reference array allocation and indexing
 * ({@link HirExpr.ArrayCreate}, {@link HirExpr.ArrayOp}, including {@code BIP064-I4} bulk copy/fill
 * and unaligned little-endian loads/stores) ({@code BIP050-I2}).
 */
final class CppArrayEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;

    CppArrayEmitter(CppFunctionEmitter fe, CppObjectModel objects) {
        this.fe = fe;
        this.objects = objects;
    }

    CppVal emitArrayCreate(EmitCtx ctx, HirExpr.ArrayCreate ac) {
        int site = fe.recordSite(ctx, ac.meta());
        Capability cap = ac.meta().frozen() ? Capability.CONST_UNIQUE : Capability.MUT_UNIQUE;
        CppType arrType = CppTypes.fromExpr(ac, objects.forModule(ctx.module));
        CppType.HeapRef hr =
                arrType instanceof CppType.HeapRef h
                        ? h
                        : (CppType.HeapRef)
                                CppTypes.arrayTypeForElement(
                                        ac.elementType(), objects, cap, BorrowFlavor.NONE, false);

        return switch (ac.kind()) {
            case SIZE -> {
                CppVal nVal =
                        fe.exprs.evalCoerced(
                                ctx, ac.args().get(0), new CppType.Scalar(PrimitiveKind.INT));
                if (hr.arrayElemKind().isPrimitive()) {
                    String raw =
                            hr.structName()
                                    + "::create("
                                    + hr.runtimeTypeId()
                                    + "u, "
                                    + nVal.expr()
                                    + ", "
                                    + site
                                    + "u)";
                    yield fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    raw,
                                    hr.withCapAndBorrow(Capability.MUT_UNIQUE, BorrowFlavor.NONE)),
                            hr,
                            ac.meta().line());
                }
                if (hr.podArrayElem() != null) {
                    String raw =
                            hr.structName()
                                    + "::create("
                                    + hr.runtimeTypeId()
                                    + "u, "
                                    + nVal.expr()
                                    + ", "
                                    + site
                                    + "u, "
                                    + hr.podArrayElem().runtimeTypeId()
                                    + "u)";
                    yield fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    raw,
                                    hr.withCapAndBorrow(Capability.MUT_UNIQUE, BorrowFlavor.NONE)),
                            hr,
                            ac.meta().line());
                }
                String raw = createRefArrayExpr(ac.elementType(), nVal.expr(), site);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                raw, hr.withCapAndBorrow(Capability.MUT_UNIQUE, BorrowFlavor.NONE)),
                        hr,
                        ac.meta().line());
            }
            case OF -> {
                int count = ac.args().size();
                String aTmp = ctx.nextTemp("arr");
                if (hr.arrayElemKind().isPrimitive()) {
                    CppType elemT = new CppType.Scalar(hr.arrayElemKind());
                    ctx.emitLine(
                            "auto "
                                    + aTmp
                                    + " = "
                                    + hr.structName()
                                    + "::create("
                                    + hr.runtimeTypeId()
                                    + "u, "
                                    + count
                                    + ", "
                                    + site
                                    + "u);");
                    for (int i = 0; i < count; i++) {
                        CppVal ev = fe.exprs.evalCoerced(ctx, ac.args().get(i), elemT);
                        ctx.emitLine(aTmp + "->data[" + i + "] = " + ev.expr() + ";");
                    }
                } else if (hr.podArrayElem() != null) {
                    CppType elemT = hr.podArrayElem();
                    ctx.emitLine(
                            "auto "
                                    + aTmp
                                    + " = "
                                    + hr.structName()
                                    + "::create("
                                    + hr.runtimeTypeId()
                                    + "u, "
                                    + count
                                    + ", "
                                    + site
                                    + "u, "
                                    + hr.podArrayElem().runtimeTypeId()
                                    + "u);");
                    for (int i = 0; i < count; i++) {
                        CppVal ev = fe.exprs.evalCoerced(ctx, ac.args().get(i), elemT);
                        ctx.emitLine(aTmp + "->data[" + i + "] = " + ev.expr() + ";");
                    }
                } else {
                    ctx.emitLine(
                            "auto "
                                    + aTmp
                                    + " = "
                                    + createRefArrayExpr(
                                            ac.elementType(), Integer.toString(count), site)
                                    + ";");
                    for (int i = 0; i < count; i++) {
                        CppVal ev = fe.exprs.eval(ctx, ac.args().get(i));
                        String boxed = fe.exprs.boxToAnyExpr(ctx, ev, ac.meta().line());
                        ctx.emitLine(aTmp + "->set_unchecked(" + i + ", " + boxed + ");");
                    }
                }
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                "std::move(" + aTmp + ")",
                                hr.withCapAndBorrow(Capability.MUT_UNIQUE, BorrowFlavor.NONE)),
                        hr,
                        ac.meta().line());
            }
            case FROM -> {
                CppVal src = fe.exprs.eval(ctx, ac.args().get(0));
                String srcAny = fe.exprs.boxToAnyExpr(ctx, src, ac.meta().line());
                yield buildArrayFromIterableAnyExpr(
                        ctx, srcAny, hr, ac.elementType(), site, ac.meta().line());
            }
        };
    }

    CppVal buildArrayFromIterableAnyExpr(
            EmitCtx ctx, String iterableAnyExpr, CppType targetArrT, int site, int line) {
        return buildArrayFromIterableAnyExpr(ctx, iterableAnyExpr, targetArrT, null, site, line);
    }

    CppVal buildArrayFromIterableAnyExpr(
            EmitCtx ctx,
            String iterableAnyExpr,
            CppType targetArrT,
            HirArrayElementType elemType,
            int site,
            int line) {
        CppType.HeapRef hr =
                targetArrT instanceof CppType.HeapRef h
                        ? h
                        : CppType.HeapRef.refArray(Capability.MUT_UNIQUE, BorrowFlavor.NONE, false);
        String vecTmp = ctx.nextTemp("af_v");
        String aTmp = ctx.nextTemp("af_a");
        ctx.emitLine(
                "auto "
                        + vecTmp
                        + " = babble::bb_to_any_vec("
                        + iterableAnyExpr
                        + ", "
                        + site
                        + "u);");
        String szExpr = "static_cast<int32_t>(" + vecTmp + ".size())";
        if (hr.arrayElemKind().isPrimitive()) {
            CppType elemT = new CppType.Scalar(hr.arrayElemKind());
            ctx.emitLine(
                    "auto "
                            + aTmp
                            + " = "
                            + hr.structName()
                            + "::create("
                            + hr.runtimeTypeId()
                            + "u, "
                            + szExpr
                            + ", "
                            + site
                            + "u);");
            ctx.emitLine("for (int32_t _i = 0; _i < " + szExpr + "; ++_i) {");
            ctx.indent++;
            CppVal unb =
                    fe.exprs.coerce(ctx, new CppVal(vecTmp + "[_i]", CppTypes.ANY), elemT, line);
            ctx.emitLine(aTmp + "->data[_i] = " + unb.expr() + ";");
            ctx.indent--;
            ctx.emitLine("}");
        } else if (hr.podArrayElem() != null) {
            CppType elemT = hr.podArrayElem();
            ctx.emitLine(
                    "auto "
                            + aTmp
                            + " = "
                            + hr.structName()
                            + "::create("
                            + hr.runtimeTypeId()
                            + "u, "
                            + szExpr
                            + ", "
                            + site
                            + "u, "
                            + hr.podArrayElem().runtimeTypeId()
                            + "u);");
            ctx.emitLine("for (int32_t _i = 0; _i < " + szExpr + "; ++_i) {");
            ctx.indent++;
            CppVal unb =
                    fe.exprs.coerce(ctx, new CppVal(vecTmp + "[_i]", CppTypes.ANY), elemT, line);
            ctx.emitLine(aTmp + "->data[_i] = " + unb.expr() + ";");
            ctx.indent--;
            ctx.emitLine("}");
        } else {
            String createCall =
                    elemType != null
                            ? createRefArrayExpr(elemType, szExpr, site)
                            : "babble::BabbleRefArray::create("
                                    + szExpr
                                    + ", babble::ArrayElemConstraint::kAny, 0u, "
                                    + site
                                    + "u)";
            ctx.emitLine("auto " + aTmp + " = " + createCall + ";");
            String elemExpr = "std::move(" + vecTmp + "[_i])";
            if (elemType instanceof HirArrayElementType.BoxedPrimitive bp
                    && bp.kind().isNumeric()) {
                elemExpr =
                        "babble::bb_widen_any_numeric("
                                + vecTmp
                                + "[_i], "
                                + bp.kind().numericRank()
                                + ", "
                                + site
                                + "u)";
            }
            ctx.emitLine(
                    "for (int32_t _i = 0; _i < "
                            + szExpr
                            + "; ++_i) "
                            + aTmp
                            + "->set_checked(_i, "
                            + elemExpr
                            + ", "
                            + site
                            + "u);");
        }
        return fe.exprs.coerce(
                ctx,
                new CppVal(
                        "std::move(" + aTmp + ")",
                        hr.withCapAndBorrow(Capability.MUT_UNIQUE, BorrowFlavor.NONE)),
                hr,
                line);
    }

    private String createRefArrayExpr(HirArrayElementType elemType, String lenExpr, int site) {
        int dims = 1;
        HirArrayElementType leaf = elemType;
        while (leaf instanceof HirArrayElementType.Array nested) {
            dims++;
            leaf = nested.element();
        }
        String constraint = "babble::ArrayElemConstraint::kAny";
        int targetId = 0;
        String customNm = "nullptr";
        switch (leaf) {
            case HirArrayElementType.Primitive p -> {
                constraint = "babble::ArrayElemConstraint::kPrimArray";
                targetId =
                        switch (p.kind()) {
                            case BYTE -> 11;
                            case SHORT -> 12;
                            case INT -> 13;
                            case LONG -> 14;
                            case FLOAT -> 15;
                            case DOUBLE -> 16;
                            case BOOL -> 17;
                            case CHAR -> 18;
                            case NONE -> 0;
                        };
            }
            case HirArrayElementType.BoxedPrimitive bp -> {
                constraint = "babble::ArrayElemConstraint::kExactTypeId";
                targetId =
                        switch (bp.kind()) {
                            case BYTE -> 3;
                            case SHORT -> 4;
                            case INT -> 5;
                            case LONG -> 6;
                            case FLOAT -> 7;
                            case DOUBLE -> 8;
                            case BOOL -> 9;
                            case CHAR -> 10;
                            case NONE -> 0;
                        };
            }
            case HirArrayElementType.StringType ignored -> {
                constraint = "babble::ArrayElemConstraint::kExactTypeId";
                targetId = 1;
            }
            case HirArrayElementType.CoreException ignored -> {
                constraint = "babble::ArrayElemConstraint::kExactTypeId";
                targetId = 2;
            }
            case HirArrayElementType.CoreCollection cc -> {
                switch (cc.kind()) {
                    case "tuple" -> {
                        constraint = "babble::ArrayElemConstraint::kExactTypeId";
                        targetId = 20;
                    }
                    case "range" -> {
                        constraint = "babble::ArrayElemConstraint::kExactTypeId";
                        targetId = 21;
                    }
                    case "list" -> {
                        constraint = "babble::ArrayElemConstraint::kExactTypeId";
                        targetId = 22;
                    }
                    case "set" -> {
                        constraint = "babble::ArrayElemConstraint::kExactTypeId";
                        targetId = 23;
                    }
                    case "sortedset" -> constraint = "babble::ArrayElemConstraint::kSortedSet";
                    case "map" -> {
                        constraint = "babble::ArrayElemConstraint::kExactTypeId";
                        targetId = 24;
                    }
                    case "sortedmap" -> constraint = "babble::ArrayElemConstraint::kSortedMap";
                    case "entry" -> {
                        constraint = "babble::ArrayElemConstraint::kExactTypeId";
                        targetId = 25;
                    }
                    default -> {}
                }
            }
            case HirArrayElementType.BabbleType bt -> {
                if (bt.isInterface()) {
                    IfaceInfo ii = objects.ifaceByTypeId(bt.typeId());
                    if (ii != null) {
                        constraint = "babble::ArrayElemConstraint::kInterfaceId";
                        targetId = ii.ifaceId;
                        customNm = CppNameMangler.formatCStringLiteral(ii.hir.shape().name());
                    }
                } else {
                    ClassInfo ci = objects.classByTypeId(bt.typeId());
                    if (ci != null) {
                        constraint = "babble::ArrayElemConstraint::kExactTypeId";
                        targetId = ci.runtimeTypeId;
                    }
                }
            }
            case HirArrayElementType.JavaClass jc -> {
                if (jc.cls() != null) {
                    switch (jc.cls().getName()) {
                        case "java.lang.String" -> {
                            constraint = "babble::ArrayElemConstraint::kExactTypeId";
                            targetId = 1;
                        }
                        case "org.babblelang.runtime.jvm.BabbleException" -> {
                            constraint = "babble::ArrayElemConstraint::kExactTypeId";
                            targetId = 2;
                        }
                        case "org.babblelang.runtime.jvm.Tuple" -> {
                            constraint = "babble::ArrayElemConstraint::kExactTypeId";
                            targetId = 20;
                        }
                        case "org.babblelang.runtime.jvm.Range",
                                "org.babblelang.runtime.jvm.IntRange",
                                "org.babblelang.runtime.jvm.LongRange",
                                "org.babblelang.runtime.jvm.CharRange",
                                "org.babblelang.runtime.jvm.DoubleRange",
                                "org.babblelang.runtime.jvm.EnumRange",
                                "org.babblelang.runtime.jvm.ComparableRange" -> {
                            constraint = "babble::ArrayElemConstraint::kExactTypeId";
                            targetId = 21;
                        }
                        case "java.util.List", "java.util.ArrayList" -> {
                            constraint = "babble::ArrayElemConstraint::kExactTypeId";
                            targetId = 22;
                        }
                        case "java.util.Set", "java.util.LinkedHashSet" -> {
                            constraint = "babble::ArrayElemConstraint::kExactTypeId";
                            targetId = 23;
                        }
                        case "java.util.SortedSet", "java.util.NavigableSet", "java.util.TreeSet" ->
                                constraint = "babble::ArrayElemConstraint::kSortedSet";
                        case "java.util.Map", "java.util.LinkedHashMap" -> {
                            constraint = "babble::ArrayElemConstraint::kExactTypeId";
                            targetId = 24;
                        }
                        case "java.util.SortedMap", "java.util.NavigableMap", "java.util.TreeMap" ->
                                constraint = "babble::ArrayElemConstraint::kSortedMap";
                        case "java.util.Map$Entry" -> {
                            constraint = "babble::ArrayElemConstraint::kExactTypeId";
                            targetId = 25;
                        }
                        default -> {}
                    }
                }
            }
            default -> {}
        }
        return "babble::BabbleRefArray::create("
                + lenExpr
                + ", "
                + constraint
                + ", "
                + targetId
                + "u, "
                + site
                + "u, "
                + dims
                + "u, "
                + customNm
                + ")";
    }

    CppVal emitArrayOp(EmitCtx ctx, HirExpr.ArrayOp ao) {
        int site = fe.recordSite(ctx, ao.meta());
        CppVal recv = fe.exprs.eval(ctx, ao.receiver());
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);

        boolean mutOp = ao.kind().isVoidWrite();
        if (!(recv.type() instanceof CppType.HeapRef)) {
            Capability rCap = mutOp ? Capability.MUT_BORROWED : Capability.CONST_BORROWED;
            if (ao.elemKind().isPrimitive()) {
                recv =
                        fe.exprs.coerce(
                                ctx,
                                recv,
                                CppType.HeapRef.primArray(
                                        ao.elemKind(), rCap, BorrowFlavor.RAW_PTR, true),
                                ao.meta().line());
            } else if (ao.elementType() instanceof HirArrayElementType.BabbleType) {
                CppType recvInf = CppTypes.fromExpr(ao.receiver(), objects.forModule(ctx.module));
                CppType targetCoerce =
                        (recvInf instanceof CppType.HeapRef rhr && rhr.podArrayElem() != null)
                                ? rhr.withCapAndBorrow(rCap, BorrowFlavor.RAW_PTR).asNullable(true)
                                : CppType.HeapRef.refArray(rCap, BorrowFlavor.RAW_PTR, true);
                recv = fe.exprs.coerce(ctx, recv, targetCoerce, ao.meta().line());
            } else if (ao.arrayClass() != null
                    && ao.arrayClass().isArray()
                    && !ao.arrayClass().getComponentType().isPrimitive()) {
                CppType recvInferred =
                        CppTypes.fromExpr(ao.receiver(), objects.forModule(ctx.module));
                if (recvInferred instanceof CppType.HeapRef rhr
                        && (rhr.arrayElemKind().isPrimitive() || rhr.podArrayElem() != null)) {
                    recv =
                            fe.exprs.coerce(
                                    ctx,
                                    recv,
                                    rhr.withCapAndBorrow(rCap, BorrowFlavor.RAW_PTR)
                                            .asNullable(true),
                                    ao.meta().line());
                } else if (ao.kind()
                                == org.babblelang.analysis.model.LoweringTargets.ArrayOpKind.GET
                        && CppTypes.fromMeta(ao.meta(), objects) instanceof CppType.PodRecord pod) {
                    recv =
                            fe.exprs.coerce(
                                    ctx,
                                    recv,
                                    CppType.HeapRef.podArray(pod, rCap, BorrowFlavor.RAW_PTR, true),
                                    ao.meta().line());
                } else if (ao.kind()
                                == org.babblelang.analysis.model.LoweringTargets.ArrayOpKind.SET
                        && ao.args().size() >= 2
                        && CppTypes.fromExpr(ao.args().get(1), objects.forModule(ctx.module))
                                instanceof CppType.PodRecord pod) {
                    recv =
                            fe.exprs.coerce(
                                    ctx,
                                    recv,
                                    CppType.HeapRef.podArray(pod, rCap, BorrowFlavor.RAW_PTR, true),
                                    ao.meta().line());
                } else {
                    recv =
                            fe.exprs.coerce(
                                    ctx,
                                    recv,
                                    CppType.HeapRef.refArray(rCap, BorrowFlavor.RAW_PTR, true),
                                    ao.meta().line());
                }
            }
        }

        if (!(recv.type() instanceof CppType.HeapRef hr)) {
            String anyR = fe.exprs.boxToAnyExpr(ctx, recv, ao.meta().line());
            String rTmp = ctx.nextTemp("ao_any");
            ctx.emitLine("babble::BabbleAny " + rTmp + " = " + anyR + ";");
            ctx.emitLine(
                    "if ("
                            + rTmp
                            + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                            + site
                            + "u);");
            return switch (ao.kind()) {
                case SIZE ->
                        new CppVal(
                                "babble::bb_any_arr_size(&" + rTmp + "->hdr, " + site + "u)", intT);
                case GET -> {
                    CppVal idx = fe.exprs.evalCoerced(ctx, ao.args().get(0), intT);
                    CppType outT = CppTypes.fromMeta(ao.meta(), objects);
                    yield fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    "babble::bb_any_arr_get(&"
                                            + rTmp
                                            + "->hdr, "
                                            + idx.expr()
                                            + ", "
                                            + site
                                            + "u)",
                                    CppTypes.ANY),
                            outT,
                            ao.meta().line());
                }
                case SET -> {
                    CppVal idx =
                            fe.exprs.materializeForSeq(
                                    ctx, fe.exprs.evalCoerced(ctx, ao.args().get(0), intT));
                    CppVal v = fe.exprs.eval(ctx, ao.args().get(1));
                    String boxed = fe.exprs.boxToAnyExpr(ctx, v, ao.meta().line());
                    ctx.emitLine(
                            "babble::bb_any_arr_set(&"
                                    + rTmp
                                    + "->hdr, "
                                    + idx.expr()
                                    + ", "
                                    + boxed
                                    + ", "
                                    + site
                                    + "u);");
                    yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                }
                case TO_STRING ->
                        new CppVal(
                                "babble::bb_any_to_str(&" + rTmp + "->hdr, " + site + "u)",
                                CppTypes.STR);
                case HASH_CODE ->
                        new CppVal("babble::bb_any_hash(&" + rTmp + "->hdr, " + site + "u)", intT);
                case EQUALS -> {
                    CppVal o = fe.exprs.eval(ctx, ao.args().get(0));
                    String oAny = fe.exprs.boxToAnyExpr(ctx, o, ao.meta().line());
                    yield new CppVal(
                            "babble::bb_any_equals(&"
                                    + rTmp
                                    + "->hdr, babble::bb_hdr_of("
                                    + oAny
                                    + "), false, "
                                    + site
                                    + "u)",
                            new CppType.Scalar(PrimitiveKind.BOOL));
                }
                default -> {
                    fe.linker.reportUnsupported(ao.meta().line(), "erased ArrayOp." + ao.kind());
                    yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                }
            };
        }
        String ptrT = (mutOp ? "" : "const ") + hr.structName() + "*";
        String rawPtr;
        if (hr.isRawPointer()) {
            rawPtr = recv.expr();
        } else if (!recv.moved() && !recv.expr().endsWith(")")) {
            rawPtr = "(" + recv.expr() + ").get()";
        } else {
            String hold = ctx.nextTemp("ah");
            ctx.emitLine(hr.cppName() + " " + hold + " = " + recv.expr() + ";");
            rawPtr = hold + ".get()";
        }
        if ("nullptr".equals(rawPtr)) {
            rawPtr = "static_cast<" + ptrT + ">(nullptr)";
        } else if (mutOp) {
            rawPtr = "const_cast<" + hr.structName() + "*>(" + rawPtr + ")";
        }
        String aPtr = ctx.nextTemp("ap");
        ctx.emitLine(ptrT + " " + aPtr + " = " + rawPtr + ";");
        if (hr.nullable() || hr.isRawPointer()) {
            ctx.emitLine(
                    "if (!"
                            + aPtr
                            + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                            + site
                            + "u);");
        }

        return switch (ao.kind()) {
            case SIZE -> new CppVal("(" + aPtr + "->len)", intT);
            case GET -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, ao.args().get(0), intT);
                if (hr.arrayElemKind().isPrimitive()) {
                    CppType elemT = new CppType.Scalar(hr.arrayElemKind());
                    String call =
                            ao.inBounds()
                                    ? aPtr + "->get_unchecked(" + idx.expr() + ")"
                                    : aPtr + "->get_checked(" + idx.expr() + ", " + site + "u)";
                    yield new CppVal(call, elemT);
                }
                if (hr.podArrayElem() != null) {
                    String call =
                            ao.inBounds()
                                    ? aPtr + "->get_unchecked(" + idx.expr() + ")"
                                    : aPtr + "->get_checked(" + idx.expr() + ", " + site + "u)";
                    yield new CppVal(call, hr.podArrayElem());
                }
                String idxTmp = ctx.nextTemp("ai");
                ctx.emitLine("int32_t " + idxTmp + " = " + idx.expr() + ";");
                String call =
                        "("
                                + aPtr
                                + "->hdr.type_id == babble::TypeIds::kArrRef ? "
                                + (ao.inBounds()
                                        ? aPtr + "->get_unchecked(" + idxTmp + ")"
                                        : aPtr + "->get_checked(" + idxTmp + ", " + site + "u)")
                                + " : babble::bb_any_arr_get(&"
                                + aPtr
                                + "->hdr, "
                                + idxTmp
                                + ", "
                                + site
                                + "u))";
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(call, CppTypes.ANY),
                        CppTypes.fromMeta(ao.meta(), objects),
                        ao.meta().line());
            }
            case SET -> {
                CppVal idx =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, ao.args().get(0), intT));
                if (hr.arrayElemKind().isPrimitive()) {
                    CppType elemT = new CppType.Scalar(hr.arrayElemKind());
                    CppVal v = fe.exprs.evalCoerced(ctx, ao.args().get(1), elemT);
                    if (ao.inBounds()) {
                        ctx.emitLine(
                                aPtr + "->set_unchecked(" + idx.expr() + ", " + v.expr() + ");");
                    } else {
                        ctx.emitLine(
                                aPtr
                                        + "->set_checked("
                                        + idx.expr()
                                        + ", "
                                        + v.expr()
                                        + ", "
                                        + site
                                        + "u);");
                    }
                } else if (hr.podArrayElem() != null) {
                    CppVal v = fe.exprs.evalCoerced(ctx, ao.args().get(1), hr.podArrayElem());
                    if (ao.inBounds()) {
                        ctx.emitLine(
                                aPtr + "->set_unchecked(" + idx.expr() + ", " + v.expr() + ");");
                    } else {
                        ctx.emitLine(
                                aPtr
                                        + "->set_checked("
                                        + idx.expr()
                                        + ", "
                                        + v.expr()
                                        + ", "
                                        + site
                                        + "u);");
                    }
                } else {
                    CppVal v = fe.exprs.eval(ctx, ao.args().get(1));
                    String boxed = fe.exprs.boxToAnyExpr(ctx, v, ao.meta().line());
                    ctx.emitLine(
                            aPtr
                                    + "->set_checked("
                                    + idx.expr()
                                    + ", "
                                    + boxed
                                    + ", "
                                    + site
                                    + "u);");
                }
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case COPY -> {
                CppVal dstPos =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, ao.args().get(0), intT));
                CppVal src = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, ao.args().get(1)));
                CppVal srcPos =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, ao.args().get(2), intT));
                CppVal len = fe.exprs.evalCoerced(ctx, ao.args().get(3), intT);
                CppType.HeapRef srcTarget =
                        hr.withCapAndBorrow(Capability.CONST_BORROWED, BorrowFlavor.RAW_PTR);
                String srcRaw;
                if (src.type() instanceof CppType.HeapRef shr && !shr.isRawPointer()) {
                    if (!src.moved() && !src.expr().endsWith(")")) {
                        srcRaw = "(" + src.expr() + ").get()";
                    } else {
                        String hold = ctx.nextTemp("sh");
                        ctx.emitLine(shr.cppName() + " " + hold + " = " + src.expr() + ";");
                        srcRaw = hold + ".get()";
                    }
                } else {
                    srcRaw = fe.exprs.coerce(ctx, src, srcTarget, ao.meta().line()).expr();
                }
                if (hr.arrayElemKind().isPrimitive() || hr.podArrayElem() != null) {
                    ctx.emitLine(
                            "babble::bb_prim_arr_copy("
                                    + aPtr
                                    + ", "
                                    + dstPos.expr()
                                    + ", "
                                    + srcRaw
                                    + ", "
                                    + srcPos.expr()
                                    + ", "
                                    + len.expr()
                                    + ", "
                                    + site
                                    + "u);");
                } else {
                    ctx.emitLine(
                            "babble::bb_ref_arr_copy("
                                    + aPtr
                                    + ", "
                                    + dstPos.expr()
                                    + ", "
                                    + srcRaw
                                    + ", "
                                    + srcPos.expr()
                                    + ", "
                                    + len.expr()
                                    + ", "
                                    + site
                                    + "u);");
                }
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case FILL -> {
                String offExpr =
                        fe.exprs
                                .materializeForSeq(
                                        ctx, fe.exprs.evalCoerced(ctx, ao.args().get(0), intT))
                                .expr();
                String lenExpr =
                        fe.exprs
                                .materializeForSeq(
                                        ctx, fe.exprs.evalCoerced(ctx, ao.args().get(1), intT))
                                .expr();
                if (hr.arrayElemKind().isPrimitive()) {
                    CppVal v =
                            fe.exprs.evalCoerced(
                                    ctx, ao.args().get(2), new CppType.Scalar(hr.arrayElemKind()));
                    ctx.emitLine(
                            "babble::bb_prim_arr_fill("
                                    + aPtr
                                    + ", "
                                    + offExpr
                                    + ", "
                                    + lenExpr
                                    + ", "
                                    + v.expr()
                                    + ", "
                                    + site
                                    + "u);");
                } else if (hr.podArrayElem() != null) {
                    CppVal v = fe.exprs.evalCoerced(ctx, ao.args().get(2), hr.podArrayElem());
                    ctx.emitLine(
                            "babble::bb_prim_arr_fill("
                                    + aPtr
                                    + ", "
                                    + offExpr
                                    + ", "
                                    + lenExpr
                                    + ", "
                                    + v.expr()
                                    + ", "
                                    + site
                                    + "u);");
                } else {
                    CppVal v = fe.exprs.eval(ctx, ao.args().get(2));
                    String boxed = fe.exprs.boxToAnyExpr(ctx, v, ao.meta().line());
                    ctx.emitLine(
                            "babble::bb_ref_arr_fill("
                                    + aPtr
                                    + ", "
                                    + offExpr
                                    + ", "
                                    + lenExpr
                                    + ", "
                                    + boxed
                                    + ", "
                                    + site
                                    + "u);");
                }
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case GET_U16_LE -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, ao.args().get(0), intT);
                yield new CppVal(
                        "babble::bb_arr_get_u16_le("
                                + aPtr
                                + ", "
                                + idx.expr()
                                + ", "
                                + (ao.inBounds() ? "true" : "false")
                                + ", "
                                + site
                                + "u)",
                        intT);
            }
            case GET_I32_LE -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, ao.args().get(0), intT);
                yield new CppVal(
                        "babble::bb_arr_get_i32_le("
                                + aPtr
                                + ", "
                                + idx.expr()
                                + ", "
                                + (ao.inBounds() ? "true" : "false")
                                + ", "
                                + site
                                + "u)",
                        intT);
            }
            case GET_I64_LE -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, ao.args().get(0), intT);
                yield new CppVal(
                        "babble::bb_arr_get_i64_le("
                                + aPtr
                                + ", "
                                + idx.expr()
                                + ", "
                                + (ao.inBounds() ? "true" : "false")
                                + ", "
                                + site
                                + "u)",
                        new CppType.Scalar(PrimitiveKind.LONG));
            }
            case SET_I16_LE -> {
                CppVal idx =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, ao.args().get(0), intT));
                CppVal v = fe.exprs.evalCoerced(ctx, ao.args().get(1), intT);
                ctx.emitLine(
                        "babble::bb_arr_set_i16_le("
                                + aPtr
                                + ", "
                                + idx.expr()
                                + ", "
                                + v.expr()
                                + ", "
                                + (ao.inBounds() ? "true" : "false")
                                + ", "
                                + site
                                + "u);");
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case SET_I32_LE -> {
                CppVal idx =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, ao.args().get(0), intT));
                CppVal v = fe.exprs.evalCoerced(ctx, ao.args().get(1), intT);
                ctx.emitLine(
                        "babble::bb_arr_set_i32_le("
                                + aPtr
                                + ", "
                                + idx.expr()
                                + ", "
                                + v.expr()
                                + ", "
                                + (ao.inBounds() ? "true" : "false")
                                + ", "
                                + site
                                + "u);");
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case SET_I64_LE -> {
                CppVal idx =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, ao.args().get(0), intT));
                CppVal v =
                        fe.exprs.evalCoerced(
                                ctx, ao.args().get(1), new CppType.Scalar(PrimitiveKind.LONG));
                ctx.emitLine(
                        "babble::bb_arr_set_i64_le("
                                + aPtr
                                + ", "
                                + idx.expr()
                                + ", "
                                + v.expr()
                                + ", "
                                + (ao.inBounds() ? "true" : "false")
                                + ", "
                                + site
                                + "u);");
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case TO_STRING ->
                    new CppVal(
                            "babble::bb_any_to_str(reinterpret_cast<const babble::BabbleHeader*>("
                                    + aPtr
                                    + "), "
                                    + site
                                    + "u)",
                            CppTypes.STR);
            case HASH_CODE ->
                    new CppVal(
                            "babble::bb_any_hash(reinterpret_cast<const babble::BabbleHeader*>("
                                    + aPtr
                                    + "), "
                                    + site
                                    + "u)",
                            intT);
            case EQUALS -> {
                CppVal o = fe.exprs.eval(ctx, ao.args().get(0));
                String oAny = fe.exprs.boxToAnyExpr(ctx, o, ao.meta().line());
                yield new CppVal(
                        "babble::bb_any_equals(reinterpret_cast<const babble::BabbleHeader*>("
                                + aPtr
                                + "), babble::bb_hdr_of("
                                + oAny
                                + "), false, "
                                + site
                                + "u)",
                        new CppType.Scalar(PrimitiveKind.BOOL));
            }
        };
    }
}
