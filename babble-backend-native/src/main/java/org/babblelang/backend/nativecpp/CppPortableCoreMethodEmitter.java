package org.babblelang.backend.nativecpp;

import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.PortabilityChecker;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;

/**
 * Lowers portable core methods ({@link HirExpr.CoreMethodCall} and portable {@link
 * HirExpr.JavaMethodCall}: basic {@code string}, {@code exception}, {@code Math}, and {@code
 * int}/{@code long}/{@code float}/{@code double} bit intrinsics) ({@code BIP050-I1}, {@code
 * BIP050-I2}).
 */
final class CppPortableCoreMethodEmitter {
    private final CppFunctionEmitter fe;

    CppPortableCoreMethodEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
    }

    CppVal emitCoreMethodCall(EmitCtx ctx, HirExpr.CoreMethodCall c) {
        return emitPortableMethod(
                ctx, c.coreKind(), c.memberName(), c.receiver(), c.args(), c.meta());
    }

    CppVal emitJavaMethodCall(EmitCtx ctx, HirExpr.JavaMethodCall c) {
        Method m = c.target().method();
        Class<?> owner = m.getDeclaringClass();
        String name = m.getName();
        if (owner == Double.class && "compare".equals(name) && c.args().size() == 2) {
            CppVal a =
                    fe.exprs.materializeForSeq(
                            ctx,
                            fe.exprs.evalCoerced(
                                    ctx,
                                    c.args().get(0),
                                    new CppType.Scalar(PrimitiveKind.DOUBLE)));
            CppVal b =
                    fe.exprs.evalCoerced(
                            ctx, c.args().get(1), new CppType.Scalar(PrimitiveKind.DOUBLE));
            return new CppVal(
                    "babble::bb_f64_total_cmp(" + a.expr() + ", " + b.expr() + ")",
                    new CppType.Scalar(PrimitiveKind.INT));
        }
        if (owner == Float.class && "compare".equals(name) && c.args().size() == 2) {
            CppVal a =
                    fe.exprs.materializeForSeq(
                            ctx,
                            fe.exprs.evalCoerced(
                                    ctx, c.args().get(0), new CppType.Scalar(PrimitiveKind.FLOAT)));
            CppVal b =
                    fe.exprs.evalCoerced(
                            ctx, c.args().get(1), new CppType.Scalar(PrimitiveKind.FLOAT));
            return new CppVal(
                    "babble::bb_f32_total_cmp(" + a.expr() + ", " + b.expr() + ")",
                    new CppType.Scalar(PrimitiveKind.INT));
        }
        if (owner == String.class
                && "copyValueOf".equals(name)
                && (c.args().size() == 1 || c.args().size() == 3)) {
            int site = fe.recordSite(ctx, c.meta());
            if (!c.pureStaticReceiver() && c.receiver() != null) {
                fe.emitStmt(ctx, c.receiver());
            }
            CppType charArrPtrT =
                    CppType.HeapRef.primArray(
                            PrimitiveKind.CHAR,
                            org.babblelang.analysis.model.Capability.CONST_BORROWED,
                            CppTypes.BorrowFlavor.RAW_PTR,
                            true);
            CppVal buf = fe.exprs.evalCoerced(ctx, c.args().get(0), charArrPtrT);
            String bTmp = ctx.nextTemp("cvo_b");
            ctx.emitLine("const babble::BabbleCharArray* " + bTmp + " = " + buf.expr() + ";");
            if (c.args().size() == 1) {
                return new CppVal(
                        "babble::bb_str_copy_value_of("
                                + bTmp
                                + ", 0, "
                                + bTmp
                                + " ? "
                                + bTmp
                                + "->len : 0, "
                                + site
                                + "u)",
                        CppTypes.STR);
            }
            CppType intT = new CppType.Scalar(PrimitiveKind.INT);
            CppVal off =
                    fe.exprs.materializeForSeq(
                            ctx, fe.exprs.evalCoerced(ctx, c.args().get(1), intT));
            CppVal cnt = fe.exprs.evalCoerced(ctx, c.args().get(2), intT);
            return new CppVal(
                    "babble::bb_str_copy_value_of("
                            + bTmp
                            + ", "
                            + off.expr()
                            + ", "
                            + cnt.expr()
                            + ", "
                            + site
                            + "u)",
                    CppTypes.STR);
        }
        if (owner == String.class && "valueOf".equals(name) && c.args().size() == 1) {
            if (!c.pureStaticReceiver() && c.receiver() != null) {
                fe.emitStmt(ctx, c.receiver());
            }
            CppVal v = fe.exprs.eval(ctx, c.args().get(0));
            return new CppVal("babble::bb_to_str(" + v.expr() + ")", CppTypes.STR);
        }
        if ((owner == java.util.List.class
                        || owner == java.util.Set.class
                        || owner == java.util.Map.class)
                && ("of".equals(name)
                        || "copyOf".equals(name)
                        || "ofEntries".equals(name)
                        || "entry".equals(name))) {
            if (!c.pureStaticReceiver() && c.receiver() != null) {
                fe.emitStmt(ctx, c.receiver());
            }
            String colKind;
            if ("entry".equals(name)) {
                colKind = "entry";
            } else if (owner == java.util.List.class) {
                colKind = "list";
            } else if (owner == java.util.Set.class) {
                colKind = "set";
            } else {
                colKind = "of".equals(name) ? "map$of" : "map";
            }
            List<org.babblelang.ir.hir.HirCallArg> cargs;
            if ("copyOf".equals(name) && c.args().size() == 1) {
                cargs = List.of(new org.babblelang.ir.hir.HirCallArg("from", c.args().get(0)));
            } else if (m.isVarArgs()
                    && c.args().size() == 1
                    && m.getParameterCount() == 1
                    && m.getParameterTypes()[0].isArray()) {
                cargs = List.of(new org.babblelang.ir.hir.HirCallArg(null, c.args().get(0), true));
            } else {
                cargs = new java.util.ArrayList<>(c.args().size());
                for (HirExpr a : c.args()) {
                    cargs.add(new org.babblelang.ir.hir.HirCallArg(null, a));
                }
            }
            return fe.collections.emitCoreCollectionCall(
                    ctx, new HirExpr.CoreCollectionCall(colKind, cargs, c.meta()));
        }
        String kind = PortabilityChecker.portableCoreKind(c.target());
        if (kind != null) {
            return emitPortableMethod(ctx, kind, name, c.receiver(), c.args(), c.meta());
        }
        fe.linker.reportUnsupported(c.meta().line(), owner.getName() + "." + name);
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    private CppVal emitPortableMethod(
            EmitCtx ctx,
            String kind,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            ExprMeta meta) {
        int site = fe.recordSite(ctx, meta);
        switch (kind) {
            case "string" -> {
                return switch (name) {
                    case "length",
                            "isEmpty",
                            "charAt",
                            "substring",
                            "hashCode",
                            "startsWith",
                            "endsWith",
                            "contains",
                            "compareTo",
                            "concat",
                            "equals",
                            "toString" ->
                            emitCoreStringBasic(ctx, name, receiver, args, site);
                    default ->
                            emitCoreStringExtended(
                                    ctx,
                                    name,
                                    receiver,
                                    args,
                                    CppTypes.fromMeta(meta, fe.linker.objects),
                                    site,
                                    meta.line());
                };
            }
            case "exception" -> {
                CppVal recv =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, receiver, new CppType.Exc(true)));
                return switch (name) {
                    case "getMessage" ->
                            new CppVal(
                                    "(" + recv.expr() + ".get_message())", CppTypes.STR_NULLABLE);
                    case "getCause" ->
                            new CppVal("(" + recv.expr() + ".get_cause())", new CppType.Exc(true));
                    case "addSuppressed" -> {
                        CppVal s = fe.exprs.evalCoerced(ctx, args.get(0), new CppType.Exc(true));
                        yield new CppVal(
                                "(("
                                        + recv.expr()
                                        + ".add_suppressed("
                                        + s.expr()
                                        + ")), babble::Unit{})",
                                CppTypes.UNIT);
                    }
                    case "toString" ->
                            new CppVal("babble::bb_to_str(" + recv.expr() + ")", CppTypes.STR);
                    case "getSuppressed" ->
                            fe.exprs.coerce(
                                    ctx,
                                    new CppVal(
                                            "babble::bb_exc_get_suppressed("
                                                    + recv.expr()
                                                    + ", "
                                                    + site
                                                    + "u)",
                                            CppType.HeapRef.refArray(
                                                    Capability.MUT_UNIQUE,
                                                    BorrowFlavor.NONE,
                                                    false)),
                                    CppTypes.fromMeta(meta, fe.linker.objects),
                                    meta.line());
                    default -> {
                        fe.linker.reportUnsupported(meta.line(), "exception." + name);
                        yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                    }
                };
            }
            case "comparator" -> {
                if ("compare".equals(name) && args.size() == 2) {
                    String r =
                            fe.exprs.boxToAnyExpr(
                                    ctx,
                                    fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, receiver)),
                                    meta.line());
                    String a =
                            fe.exprs.boxToAnyExpr(
                                    ctx,
                                    fe.exprs.materializeForSeq(
                                            ctx, fe.exprs.eval(ctx, args.get(0))),
                                    meta.line());
                    String b =
                            fe.exprs.boxToAnyExpr(
                                    ctx, fe.exprs.eval(ctx, args.get(1)), meta.line());
                    return new CppVal(
                            "babble::bb_comparator_compare("
                                    + r
                                    + ", "
                                    + a
                                    + ", "
                                    + b
                                    + ", "
                                    + site
                                    + "u)",
                            new CppType.Scalar(PrimitiveKind.INT));
                }
                fe.linker.reportUnsupported(meta.line(), "comparator." + name);
                return new CppVal("0", new CppType.Scalar(PrimitiveKind.INT));
            }
            case "appendable" -> {
                if ("append".equals(name) && args.size() == 1) {
                    String r =
                            fe.exprs.boxToAnyExpr(
                                    ctx,
                                    fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, receiver)),
                                    meta.line());
                    String a =
                            fe.exprs.boxToAnyExpr(
                                    ctx, fe.exprs.eval(ctx, args.get(0)), meta.line());
                    return fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    "babble::bb_appendable_append("
                                            + r
                                            + ", "
                                            + a
                                            + ", "
                                            + site
                                            + "u)",
                                    CppTypes.ANY),
                            CppTypes.fromMeta(meta, fe.linker.objects),
                            meta.line());
                }
                fe.linker.reportUnsupported(meta.line(), "appendable." + name);
                return new CppVal("babble::BabbleAny()", CppTypes.ANY);
            }
            case "collection" -> {
                if (!("equals".equals(name) && args.size() == 1)
                        && !("hashCode".equals(name) && args.isEmpty())
                        && !("toString".equals(name) && args.isEmpty())) {
                    return emitCollectionInterfaceMethod(ctx, name, receiver, args, meta, site);
                }
                return fe.collections.emitExtendedCoreMethod(ctx, kind, name, receiver, args, meta);
            }
            case "math" -> {
                return emitMathMethod(ctx, name, args, meta);
            }
            case "int_bits" -> {
                CppVal a =
                        fe.exprs.materializeForSeq(
                                ctx,
                                fe.exprs.evalCoerced(
                                        ctx, args.get(0), new CppType.Scalar(PrimitiveKind.INT)));
                CppType intT = new CppType.Scalar(PrimitiveKind.INT);
                return switch (name) {
                    case "numberOfLeadingZeros" ->
                            new CppVal("babble::bb_clz32(" + a.expr() + ")", intT);
                    case "numberOfTrailingZeros" ->
                            new CppVal("babble::bb_ctz32(" + a.expr() + ")", intT);
                    case "bitCount" -> new CppVal("babble::bb_popcnt32(" + a.expr() + ")", intT);
                    case "reverseBytes" ->
                            new CppVal("babble::bb_reverse_bytes32(" + a.expr() + ")", intT);
                    case "rotateLeft" -> {
                        CppVal d = fe.exprs.evalCoerced(ctx, args.get(1), intT);
                        yield new CppVal(
                                "babble::bb_rotl32(" + a.expr() + ", " + d.expr() + ")", intT);
                    }
                    case "rotateRight" -> {
                        CppVal d = fe.exprs.evalCoerced(ctx, args.get(1), intT);
                        yield new CppVal(
                                "babble::bb_rotr32(" + a.expr() + ", " + d.expr() + ")", intT);
                    }
                    case "compare" -> {
                        CppVal b =
                                fe.exprs.materializeForSeq(
                                        ctx, fe.exprs.evalCoerced(ctx, args.get(1), intT));
                        yield new CppVal(
                                "("
                                        + a.expr()
                                        + " < "
                                        + b.expr()
                                        + " ? -1 : ("
                                        + a.expr()
                                        + " > "
                                        + b.expr()
                                        + " ? 1 : 0))",
                                intT);
                    }
                    default -> new CppVal("0", intT);
                };
            }
            case "long_bits" -> {
                CppVal a =
                        fe.exprs.materializeForSeq(
                                ctx,
                                fe.exprs.evalCoerced(
                                        ctx, args.get(0), new CppType.Scalar(PrimitiveKind.LONG)));
                CppType intT = new CppType.Scalar(PrimitiveKind.INT);
                CppType longT = new CppType.Scalar(PrimitiveKind.LONG);
                return switch (name) {
                    case "numberOfLeadingZeros" ->
                            new CppVal("babble::bb_clz64(" + a.expr() + ")", intT);
                    case "numberOfTrailingZeros" ->
                            new CppVal("babble::bb_ctz64(" + a.expr() + ")", intT);
                    case "bitCount" -> new CppVal("babble::bb_popcnt64(" + a.expr() + ")", intT);
                    case "reverseBytes" ->
                            new CppVal("babble::bb_reverse_bytes64(" + a.expr() + ")", longT);
                    case "rotateLeft" -> {
                        CppVal d = fe.exprs.evalCoerced(ctx, args.get(1), intT);
                        yield new CppVal(
                                "babble::bb_rotl64(" + a.expr() + ", " + d.expr() + ")", longT);
                    }
                    case "rotateRight" -> {
                        CppVal d = fe.exprs.evalCoerced(ctx, args.get(1), intT);
                        yield new CppVal(
                                "babble::bb_rotr64(" + a.expr() + ", " + d.expr() + ")", longT);
                    }
                    case "compare" -> {
                        CppVal b =
                                fe.exprs.materializeForSeq(
                                        ctx, fe.exprs.evalCoerced(ctx, args.get(1), longT));
                        yield new CppVal(
                                "("
                                        + a.expr()
                                        + " < "
                                        + b.expr()
                                        + " ? -1 : ("
                                        + a.expr()
                                        + " > "
                                        + b.expr()
                                        + " ? 1 : 0))",
                                intT);
                    }
                    default -> new CppVal("0", intT);
                };
            }
            case "float_bits" -> {
                CppType fT = new CppType.Scalar(PrimitiveKind.FLOAT);
                CppType iT = new CppType.Scalar(PrimitiveKind.INT);
                CppType bT = new CppType.Scalar(PrimitiveKind.BOOL);
                if ("intBitsToFloat".equals(name)) {
                    CppVal b = fe.exprs.evalCoerced(ctx, args.get(0), iT);
                    return new CppVal("babble::bb_bits_to_f32(" + b.expr() + ")", fT);
                }
                CppVal a = fe.exprs.evalCoerced(ctx, args.get(0), fT);
                return switch (name) {
                    case "floatToRawIntBits" ->
                            new CppVal("babble::bb_f32_to_raw_bits(" + a.expr() + ")", iT);
                    case "floatToIntBits" ->
                            new CppVal("babble::bb_f32_to_bits(" + a.expr() + ")", iT);
                    case "isNaN" -> new CppVal("std::isnan(" + a.expr() + ")", bT);
                    case "isInfinite" -> new CppVal("std::isinf(" + a.expr() + ")", bT);
                    case "isFinite" -> new CppVal("std::isfinite(" + a.expr() + ")", bT);
                    default -> new CppVal("0", iT);
                };
            }
            case "double_bits" -> {
                CppType dT = new CppType.Scalar(PrimitiveKind.DOUBLE);
                CppType lT = new CppType.Scalar(PrimitiveKind.LONG);
                CppType bT = new CppType.Scalar(PrimitiveKind.BOOL);
                if ("longBitsToDouble".equals(name)) {
                    CppVal b = fe.exprs.evalCoerced(ctx, args.get(0), lT);
                    return new CppVal("babble::bb_bits_to_f64(" + b.expr() + ")", dT);
                }
                CppVal a = fe.exprs.evalCoerced(ctx, args.get(0), dT);
                return switch (name) {
                    case "doubleToRawLongBits" ->
                            new CppVal("babble::bb_f64_to_raw_bits(" + a.expr() + ")", lT);
                    case "doubleToLongBits" ->
                            new CppVal("babble::bb_f64_to_bits(" + a.expr() + ")", lT);
                    case "isNaN" -> new CppVal("std::isnan(" + a.expr() + ")", bT);
                    case "isInfinite" -> new CppVal("std::isinf(" + a.expr() + ")", bT);
                    case "isFinite" -> new CppVal("std::isfinite(" + a.expr() + ")", bT);
                    default -> new CppVal("static_cast<int64_t>(0)", lT);
                };
            }
            default -> {
                return fe.collections.emitExtendedCoreMethod(ctx, kind, name, receiver, args, meta);
            }
        }
    }

    private CppVal emitCoreStringBasic(
            EmitCtx ctx, String name, HirExpr receiver, List<HirExpr> args, int site) {
        CppVal recv =
                fe.exprs.materializeForSeq(
                        ctx, fe.exprs.evalCoerced(ctx, receiver, CppTypes.STR_NULLABLE));
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        return switch (name) {
            case "length" ->
                    new CppVal("babble::bb_str_length(" + recv.expr() + ", " + site + "u)", intT);
            case "isEmpty" ->
                    new CppVal(
                            "babble::bb_str_is_empty(" + recv.expr() + ", " + site + "u)", boolT);
            case "charAt" -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                yield new CppVal(
                        "babble::bb_str_char_at("
                                + recv.expr()
                                + ", "
                                + idx.expr()
                                + ", "
                                + site
                                + "u)",
                        new CppType.Scalar(PrimitiveKind.CHAR));
            }
            case "substring" -> {
                CppVal b =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, args.get(0), intT));
                if (args.size() == 1) {
                    yield new CppVal(
                            "babble::bb_str_substring("
                                    + recv.expr()
                                    + ", "
                                    + b.expr()
                                    + ", "
                                    + site
                                    + "u)",
                            CppTypes.STR);
                }
                CppVal e = fe.exprs.evalCoerced(ctx, args.get(1), intT);
                yield new CppVal(
                        "babble::bb_str_substring("
                                + recv.expr()
                                + ", "
                                + b.expr()
                                + ", "
                                + e.expr()
                                + ", "
                                + site
                                + "u)",
                        CppTypes.STR);
            }
            case "hashCode" ->
                    new CppVal(
                            "babble::bb_str_hash_code(" + recv.expr() + ", " + site + "u)", intT);
            case "startsWith" -> {
                CppVal p =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE));
                if (args.size() >= 2) {
                    CppVal off = fe.exprs.evalCoerced(ctx, args.get(1), intT);
                    yield new CppVal(
                            "babble::bb_str_starts_with("
                                    + recv.expr()
                                    + ", "
                                    + p.expr()
                                    + ", "
                                    + off.expr()
                                    + ", "
                                    + site
                                    + "u)",
                            boolT);
                }
                yield new CppVal(
                        "babble::bb_str_starts_with("
                                + recv.expr()
                                + ", "
                                + p.expr()
                                + ", "
                                + site
                                + "u)",
                        boolT);
            }
            case "endsWith" -> {
                CppVal s = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                yield new CppVal(
                        "babble::bb_str_ends_with("
                                + recv.expr()
                                + ", "
                                + s.expr()
                                + ", "
                                + site
                                + "u)",
                        boolT);
            }
            case "contains" -> {
                CppVal n = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                yield new CppVal(
                        "babble::bb_str_contains("
                                + recv.expr()
                                + ", "
                                + n.expr()
                                + ", "
                                + site
                                + "u)",
                        boolT);
            }
            case "compareTo" -> {
                CppVal o = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                yield new CppVal(
                        "babble::bb_str_compare_to("
                                + recv.expr()
                                + ", "
                                + o.expr()
                                + ", "
                                + site
                                + "u)",
                        intT);
            }
            case "concat" -> {
                CppVal o = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                yield new CppVal(
                        "babble::bb_concat(" + recv.expr() + ", " + o.expr() + ")", CppTypes.STR);
            }
            case "equals" -> {
                CppVal o = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, args.get(0)));
                yield new CppVal(fe.exprs.emitEqualsExpr(recv, o), boolT);
            }
            default -> recv;
        };
    }

    private CppVal emitMathMethod(EmitCtx ctx, String name, List<HirExpr> args, ExprMeta meta) {
        PrimitiveKind resKind =
                meta.kind() != PrimitiveKind.NONE ? meta.kind() : PrimitiveKind.DOUBLE;
        CppType resT = new CppType.Scalar(resKind);
        if (args.size() == 1) {
            if ("round".equals(name)) {
                HirExpr a0 = args.get(0);
                if (a0.meta().kind() == PrimitiveKind.FLOAT) {
                    CppVal a =
                            fe.exprs.evalCoerced(ctx, a0, new CppType.Scalar(PrimitiveKind.FLOAT));
                    return new CppVal(
                            "babble::bb_math_round_f32(" + a.expr() + ")",
                            new CppType.Scalar(PrimitiveKind.INT));
                }
                CppVal a = fe.exprs.evalCoerced(ctx, a0, new CppType.Scalar(PrimitiveKind.DOUBLE));
                return new CppVal(
                        "babble::bb_math_round_f64(" + a.expr() + ")",
                        new CppType.Scalar(PrimitiveKind.LONG));
            }
            CppVal a =
                    fe.exprs.materializeForSeq(ctx, fe.exprs.evalCoerced(ctx, args.get(0), resT));
            return switch (name) {
                case "sqrt" -> new CppVal("std::sqrt(" + a.expr() + ")", resT);
                case "cbrt" -> new CppVal("std::cbrt(" + a.expr() + ")", resT);
                case "floor" -> new CppVal("std::floor(" + a.expr() + ")", resT);
                case "ceil" -> new CppVal("std::ceil(" + a.expr() + ")", resT);
                case "rint" -> new CppVal("std::rint(" + a.expr() + ")", resT);
                case "sin" -> new CppVal("std::sin(" + a.expr() + ")", resT);
                case "cos" -> new CppVal("std::cos(" + a.expr() + ")", resT);
                case "tan" -> new CppVal("std::tan(" + a.expr() + ")", resT);
                case "asin" -> new CppVal("std::asin(" + a.expr() + ")", resT);
                case "acos" -> new CppVal("std::acos(" + a.expr() + ")", resT);
                case "atan" -> new CppVal("std::atan(" + a.expr() + ")", resT);
                case "sinh" -> new CppVal("std::sinh(" + a.expr() + ")", resT);
                case "cosh" -> new CppVal("std::cosh(" + a.expr() + ")", resT);
                case "tanh" -> new CppVal("std::tanh(" + a.expr() + ")", resT);
                case "exp" -> new CppVal("std::exp(" + a.expr() + ")", resT);
                case "expm1" -> new CppVal("std::expm1(" + a.expr() + ")", resT);
                case "log" -> new CppVal("std::log(" + a.expr() + ")", resT);
                case "log10" -> new CppVal("std::log10(" + a.expr() + ")", resT);
                case "log1p" -> new CppVal("std::log1p(" + a.expr() + ")", resT);
                case "signum" ->
                        new CppVal(
                                "(std::isnan("
                                        + a.expr()
                                        + ") || "
                                        + a.expr()
                                        + " == 0 ? "
                                        + a.expr()
                                        + " : ("
                                        + a.expr()
                                        + " > 0 ? static_cast<"
                                        + resT.cppName()
                                        + ">(1) : static_cast<"
                                        + resT.cppName()
                                        + ">(-1)))",
                                resT);
                case "abs" -> {
                    if (resKind == PrimitiveKind.INT || resKind == PrimitiveKind.LONG) {
                        String uT = resKind == PrimitiveKind.LONG ? "uint64_t" : "uint32_t";
                        yield new CppVal(
                                "("
                                        + a.expr()
                                        + " < 0 ? static_cast<"
                                        + resT.cppName()
                                        + ">(-static_cast<"
                                        + uT
                                        + ">("
                                        + a.expr()
                                        + ")) : "
                                        + a.expr()
                                        + ")",
                                resT);
                    }
                    yield new CppVal("std::abs(" + a.expr() + ")", resT);
                }
                default -> {
                    fe.linker.reportUnsupported(meta.line(), "Math." + name);
                    yield new CppVal(resT.defaultInitExpr(), resT);
                }
            };
        }
        if (args.size() == 2) {
            CppVal a =
                    fe.exprs.materializeForSeq(ctx, fe.exprs.evalCoerced(ctx, args.get(0), resT));
            CppVal b =
                    fe.exprs.materializeForSeq(ctx, fe.exprs.evalCoerced(ctx, args.get(1), resT));
            return switch (name) {
                case "min" -> {
                    if (resKind == PrimitiveKind.DOUBLE) {
                        yield new CppVal(
                                "babble::bb_math_min_f64(" + a.expr() + ", " + b.expr() + ")",
                                resT);
                    }
                    if (resKind == PrimitiveKind.FLOAT) {
                        yield new CppVal(
                                "babble::bb_math_min_f32(" + a.expr() + ", " + b.expr() + ")",
                                resT);
                    }
                    yield new CppVal(
                            "(" + a.expr() + " < " + b.expr() + " ? " + a.expr() + " : " + b.expr()
                                    + ")",
                            resT);
                }
                case "max" -> {
                    if (resKind == PrimitiveKind.DOUBLE) {
                        yield new CppVal(
                                "babble::bb_math_max_f64(" + a.expr() + ", " + b.expr() + ")",
                                resT);
                    }
                    if (resKind == PrimitiveKind.FLOAT) {
                        yield new CppVal(
                                "babble::bb_math_max_f32(" + a.expr() + ", " + b.expr() + ")",
                                resT);
                    }
                    yield new CppVal(
                            "(" + a.expr() + " > " + b.expr() + " ? " + a.expr() + " : " + b.expr()
                                    + ")",
                            resT);
                }
                case "pow" -> new CppVal("std::pow(" + a.expr() + ", " + b.expr() + ")", resT);
                case "atan2" -> new CppVal("std::atan2(" + a.expr() + ", " + b.expr() + ")", resT);
                case "hypot" -> new CppVal("std::hypot(" + a.expr() + ", " + b.expr() + ")", resT);
                case "copySign" ->
                        new CppVal("std::copysign(" + a.expr() + ", " + b.expr() + ")", resT);
                default -> {
                    fe.linker.reportUnsupported(meta.line(), "Math." + name);
                    yield new CppVal(resT.defaultInitExpr(), resT);
                }
            };
        }
        fe.linker.reportUnsupported(meta.line(), "Math." + name);
        return new CppVal(resT.defaultInitExpr(), resT);
    }

    private CppVal emitCoreStringExtended(
            EmitCtx ctx,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            CppType outT,
            int site,
            int line) {
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        CppVal recv =
                fe.exprs.materializeForSeq(
                        ctx, fe.exprs.evalCoerced(ctx, receiver, CppTypes.STR_NULLABLE));
        return switch (name) {
            case "isBlank" ->
                    new CppVal(
                            "babble::bb_str_is_blank(" + recv.expr() + ", " + site + "u)", boolT);
            case "codePointAt" -> {
                CppVal i = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                yield new CppVal(
                        "babble::bb_str_code_point_at("
                                + recv.expr()
                                + ", "
                                + i.expr()
                                + ", "
                                + site
                                + "u)",
                        intT);
            }
            case "indexOf" -> {
                HirExpr a0 = args.get(0);
                if (a0.meta().kind() == PrimitiveKind.CHAR
                        || a0.meta().kind() == PrimitiveKind.INT) {
                    CppVal ch =
                            fe.exprs.materializeForSeq(ctx, fe.exprs.evalCoerced(ctx, a0, intT));
                    CppVal from =
                            args.size() >= 2
                                    ? fe.exprs.evalCoerced(ctx, args.get(1), intT)
                                    : new CppVal("0", intT);
                    yield new CppVal(
                            "babble::bb_str_index_of_ch("
                                    + recv.expr()
                                    + ", "
                                    + ch.expr()
                                    + ", "
                                    + from.expr()
                                    + ", "
                                    + site
                                    + "u)",
                            intT);
                }
                CppVal sub =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, a0, CppTypes.STR_NULLABLE));
                CppVal from =
                        args.size() >= 2
                                ? fe.exprs.evalCoerced(ctx, args.get(1), intT)
                                : new CppVal("0", intT);
                yield new CppVal(
                        "babble::bb_str_index_of("
                                + recv.expr()
                                + ", "
                                + sub.expr()
                                + ", "
                                + from.expr()
                                + ", "
                                + site
                                + "u)",
                        intT);
            }
            case "lastIndexOf" -> {
                HirExpr a0 = args.get(0);
                if (a0.meta().kind() == PrimitiveKind.CHAR
                        || a0.meta().kind() == PrimitiveKind.INT) {
                    CppVal ch =
                            fe.exprs.materializeForSeq(ctx, fe.exprs.evalCoerced(ctx, a0, intT));
                    CppVal from =
                            args.size() >= 2
                                    ? fe.exprs.evalCoerced(ctx, args.get(1), intT)
                                    : new CppVal("0x7fffffff", intT);
                    yield new CppVal(
                            "babble::bb_str_last_index_of_ch("
                                    + recv.expr()
                                    + ", "
                                    + ch.expr()
                                    + ", "
                                    + from.expr()
                                    + ", "
                                    + site
                                    + "u)",
                            intT);
                }
                CppVal sub =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalCoerced(ctx, a0, CppTypes.STR_NULLABLE));
                if (args.size() >= 2) {
                    CppVal from = fe.exprs.evalCoerced(ctx, args.get(1), intT);
                    yield new CppVal(
                            "babble::bb_str_last_index_of("
                                    + recv.expr()
                                    + ", "
                                    + sub.expr()
                                    + ", "
                                    + from.expr()
                                    + ", "
                                    + site
                                    + "u)",
                            intT);
                }
                yield new CppVal(
                        "babble::bb_str_last_index_of("
                                + recv.expr()
                                + ", "
                                + sub.expr()
                                + ", "
                                + site
                                + "u)",
                        intT);
            }
            case "trim" ->
                    new CppVal(
                            "babble::bb_str_trim(" + recv.expr() + ", " + site + "u)",
                            CppTypes.STR);
            case "strip" ->
                    new CppVal(
                            "babble::bb_str_strip(" + recv.expr() + ", " + site + "u)",
                            CppTypes.STR);
            case "stripLeading" ->
                    new CppVal(
                            "babble::bb_str_strip_leading(" + recv.expr() + ", " + site + "u)",
                            CppTypes.STR);
            case "stripTrailing" ->
                    new CppVal(
                            "babble::bb_str_strip_trailing(" + recv.expr() + ", " + site + "u)",
                            CppTypes.STR);
            case "toLowerCase" ->
                    new CppVal(
                            "babble::bb_str_to_lower(" + recv.expr() + ", " + site + "u)",
                            CppTypes.STR);
            case "toUpperCase" ->
                    new CppVal(
                            "babble::bb_str_to_upper(" + recv.expr() + ", " + site + "u)",
                            CppTypes.STR);
            case "equalsIgnoreCase" -> {
                CppVal o = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                yield new CppVal(
                        "babble::bb_str_equals_ignore_case("
                                + recv.expr()
                                + ", "
                                + o.expr()
                                + ", "
                                + site
                                + "u)",
                        boolT);
            }
            case "repeat" -> {
                CppVal n = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                yield new CppVal(
                        "babble::bb_str_repeat("
                                + recv.expr()
                                + ", "
                                + n.expr()
                                + ", "
                                + site
                                + "u)",
                        CppTypes.STR);
            }
            case "replace" -> {
                if (args.get(0).meta().kind() == PrimitiveKind.CHAR) {
                    CppType chT = new CppType.Scalar(PrimitiveKind.CHAR);
                    CppVal a = fe.exprs.evalCoerced(ctx, args.get(0), chT);
                    CppVal b = fe.exprs.evalCoerced(ctx, args.get(1), chT);
                    yield new CppVal(
                            "babble::bb_str_replace_ch("
                                    + recv.expr()
                                    + ", "
                                    + a.expr()
                                    + ", "
                                    + b.expr()
                                    + ", "
                                    + site
                                    + "u)",
                            CppTypes.STR);
                }
                CppVal a = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                CppVal b = fe.exprs.evalCoerced(ctx, args.get(1), CppTypes.STR_NULLABLE);
                yield new CppVal(
                        "babble::bb_str_replace("
                                + recv.expr()
                                + ", "
                                + a.expr()
                                + ", "
                                + b.expr()
                                + ", "
                                + site
                                + "u)",
                        CppTypes.STR);
            }
            case "split" -> {
                CppVal sep = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                CppVal lim =
                        args.size() >= 2
                                ? fe.exprs.evalCoerced(ctx, args.get(1), intT)
                                : new CppVal("0", intT);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                "babble::bb_str_split("
                                        + recv.expr()
                                        + ", "
                                        + sep.expr()
                                        + ", "
                                        + lim.expr()
                                        + ", "
                                        + site
                                        + "u)",
                                CppType.HeapRef.refArray(
                                        Capability.MUT_UNIQUE, BorrowFlavor.NONE, false)),
                        outT,
                        line);
            }
            case "lines" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    "babble::bb_str_lines(" + recv.expr() + ", " + site + "u)",
                                    CppType.HeapRef.coreObj(
                                            22,
                                            "babble::BabbleList",
                                            Capability.MUT_SHARED,
                                            BorrowFlavor.NONE,
                                            false,
                                            false,
                                            false)),
                            outT,
                            line);
            case "getBytes" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    "babble::bb_str_get_bytes(" + recv.expr() + ", " + site + "u)",
                                    CppType.HeapRef.primArray(
                                            PrimitiveKind.BYTE,
                                            Capability.MUT_UNIQUE,
                                            BorrowFlavor.NONE,
                                            false)),
                            outT,
                            line);
            case "toCharArray" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    "babble::bb_str_to_char_array("
                                            + recv.expr()
                                            + ", "
                                            + site
                                            + "u)",
                                    CppType.HeapRef.primArray(
                                            PrimitiveKind.CHAR,
                                            Capability.MUT_UNIQUE,
                                            BorrowFlavor.NONE,
                                            false)),
                            outT,
                            line);
            default -> {
                fe.linker.reportUnsupported(line, "String." + name);
                yield new CppVal("babble::RcStr()", CppTypes.STR);
            }
        };
    }

    private CppVal emitCollectionInterfaceMethod(
            EmitCtx ctx,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            ExprMeta meta,
            int site) {
        int line = meta.line();
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        CppType outT = CppTypes.fromMeta(meta, fe.linker.objects);
        if ("iterator".equals(name)) {
            return fe.collections.control.emitIteratorOrIterableMethod(
                    ctx, "iterator", receiver, outT, site, line);
        }
        String cAny =
                fe.exprs.boxToAnyExpr(
                        ctx, fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, receiver)), line);
        return switch (name) {
            case "size" -> new CppVal("babble::bb_col_size(" + cAny + ", " + site + "u)", intT);
            case "isEmpty" ->
                    new CppVal("(babble::bb_col_size(" + cAny + ", " + site + "u) == 0)", boolT);
            case "contains" -> {
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(
                        "babble::bb_col_contains(" + cAny + ", " + v + ", " + site + "u)", boolT);
            }
            case "add" -> {
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(
                        "babble::bb_col_add(" + cAny + ", " + v + ", " + site + "u)", boolT);
            }
            case "remove" -> {
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(
                        "babble::bb_col_remove(" + cAny + ", " + v + ", " + site + "u)", boolT);
            }
            case "addAll" -> {
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(
                        "babble::bb_col_add_all(" + cAny + ", " + v + ", " + site + "u)", boolT);
            }
            case "clear" -> {
                ctx.emitLine("babble::bb_col_clear(" + cAny + ", " + site + "u);");
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            default -> {
                fe.linker.reportUnsupported(line, "collection." + name);
                yield new CppVal(outT.defaultInitExpr(), outT);
            }
        };
    }

    CppVal emitExceptionConstruct(EmitCtx ctx, List<HirExpr> args) {
        if (args.isEmpty()) {
            return new CppVal("babble::RcExc::create(babble::RcStr())", CppTypes.EXC);
        }
        CppVal msg = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, args.get(0)));
        String msgStr =
                msg.type() instanceof CppType.Str
                        ? msg.expr()
                        : (msg.type() instanceof CppType.UnitType
                                ? "babble::RcStr()"
                                : CppCallAndCoreEmitter.valueToStrExpr(msg));
        if (args.size() >= 2) {
            CppVal cause = fe.exprs.eval(ctx, args.get(1));
            String causeExpr =
                    cause.type() instanceof CppType.Exc ? cause.expr() : "babble::RcExc()";
            return new CppVal(
                    "babble::RcExc::create(" + msgStr + ", " + causeExpr + ")", CppTypes.EXC);
        }
        return new CppVal("babble::RcExc::create(" + msgStr + ")", CppTypes.EXC);
    }

    CppVal emitJavaConstructorCall(EmitCtx ctx, HirExpr.JavaConstructorCall c) {
        Class<?> decl = c.target().constructor().getDeclaringClass();
        if (decl == ArithmeticException.class) {
            String msg =
                    c.args().isEmpty()
                            ? fe.linker.internStringExpr("java.lang.ArithmeticException")
                            : "babble::bb_concat(babble::RcStr::from_cstr(\"java.lang.ArithmeticException: \"), babble::bb_to_str("
                                    + fe.exprs.eval(ctx, c.args().get(0)).expr()
                                    + "))";
            return new CppVal(
                    "babble::RcExc::create(" + msg + ", babble::RcExc(), true)", CppTypes.EXC);
        }
        if (org.babblelang.analysis.CoreRuntimeTypes.isException(decl)) {
            return emitExceptionConstruct(ctx, c.args());
        }
        fe.linker.reportUnsupported(c.meta().line(), decl.getName());
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }
}
