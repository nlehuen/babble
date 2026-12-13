package org.babblelang.backend.nativecpp;

import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirPattern;

/**
 * Lowers core collections ({@code list}, {@code set}, {@code sortedset}, {@code map}, {@code
 * sortedmap}, {@code entry}), {@code tuple}s, and portable collection/string/iterator methods
 * ({@code BIP050-I2}).
 */
final class CppCollectionAndMatchEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;
    final CppLoopTryAndPatternEmitter control;

    CppCollectionAndMatchEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
        this.objects = fe.linker.objects;
        this.control = new CppLoopTryAndPatternEmitter(fe, objects, this);
    }

    CppVal emitCoreCollectionRef(HirExpr.CoreCollectionRef r) {
        return new CppVal(
                "babble::bb_core_collection_ref("
                        + CppNameMangler.formatCStringLiteral(r.collectionKind())
                        + ")",
                CppTypes.ANY_NON_NULL);
    }

    CppVal emitCoreCollectionCall(EmitCtx ctx, HirExpr.CoreCollectionCall c) {
        int site = fe.recordSite(ctx, c.meta());
        Capability cap = c.meta().frozen() ? Capability.CONST_UNIQUE : Capability.MUT_UNIQUE;
        String kind = c.collectionKind();
        return switch (kind) {
            case "list", "list$reuse" -> {
                String lVar = ctx.nextTemp("lst");
                int startArg = "list$reuse".equals(kind) && !c.args().isEmpty() ? 1 : 0;
                if (startArg == 1) {
                    fe.emitStmt(ctx, c.args().get(0).value());
                }
                ctx.emitLine(
                        "auto "
                                + lVar
                                + " = babble::BabbleList::create("
                                + Math.max(0, c.args().size() - startArg)
                                + ", "
                                + site
                                + "u);");
                for (int i = startArg; i < c.args().size(); i++) {
                    HirCallArg a = c.args().get(i);
                    CppVal av = fe.exprs.eval(ctx, a.value());
                    String boxed = fe.exprs.boxToAnyExpr(ctx, av, c.meta().line());
                    if (a.spread()) {
                        ctx.emitLine(
                                "for (auto& _e : babble::bb_to_any_vec("
                                        + boxed
                                        + ", "
                                        + site
                                        + "u)) "
                                        + lVar
                                        + "->add(std::move(_e));");
                    } else {
                        ctx.emitLine(lVar + "->add(" + boxed + ");");
                    }
                }
                CppType resT =
                        CppType.HeapRef.coreObj(
                                22,
                                "babble::BabbleList",
                                cap,
                                BorrowFlavor.NONE,
                                false,
                                false,
                                false);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                "std::move(" + lVar + ")",
                                CppType.HeapRef.coreObj(
                                        22,
                                        "babble::BabbleList",
                                        Capability.MUT_UNIQUE,
                                        BorrowFlavor.NONE,
                                        false,
                                        false,
                                        false)),
                        resT,
                        c.meta().line());
            }
            case "set", "sortedset", "set$reuse" -> {
                boolean sorted = "sortedset".equals(kind);
                int startArg = "set$reuse".equals(kind) && !c.args().isEmpty() ? 1 : 0;
                if (startArg == 1) {
                    fe.emitStmt(ctx, c.args().get(0).value());
                }
                String sVar = ctx.nextTemp("set");
                ctx.emitLine(
                        "auto "
                                + sVar
                                + " = babble::BabbleSet::create("
                                + (sorted ? "true" : "false")
                                + ");");
                for (int i = startArg; i < c.args().size(); i++) {
                    HirCallArg a = c.args().get(i);
                    CppVal av = fe.exprs.eval(ctx, a.value());
                    String boxed = fe.exprs.boxToAnyExpr(ctx, av, c.meta().line());
                    if (a.spread()) {
                        ctx.emitLine(
                                "for (auto& _e : babble::bb_to_any_vec("
                                        + boxed
                                        + ", "
                                        + site
                                        + "u)) "
                                        + sVar
                                        + "->add(std::move(_e), "
                                        + site
                                        + "u);");
                    } else {
                        ctx.emitLine(sVar + "->add(" + boxed + ", " + site + "u);");
                    }
                }
                CppType resT =
                        CppType.HeapRef.coreObj(
                                23,
                                "babble::BabbleSet",
                                cap,
                                BorrowFlavor.NONE,
                                false,
                                false,
                                false);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                "std::move(" + sVar + ")",
                                CppType.HeapRef.coreObj(
                                        23,
                                        "babble::BabbleSet",
                                        Capability.MUT_UNIQUE,
                                        BorrowFlavor.NONE,
                                        false,
                                        false,
                                        false)),
                        resT,
                        c.meta().line());
            }
            case "map", "sortedmap", "map$reuse" -> {
                boolean sorted = "sortedmap".equals(kind);
                int startArg = "map$reuse".equals(kind) && !c.args().isEmpty() ? 1 : 0;
                if (startArg == 1) {
                    fe.emitStmt(ctx, c.args().get(0).value());
                }
                String mVar = ctx.nextTemp("map");
                ctx.emitLine(
                        "auto "
                                + mVar
                                + " = babble::BabbleMap::create("
                                + (sorted ? "true" : "false")
                                + ");");
                for (int i = startArg; i < c.args().size(); i++) {
                    HirCallArg a = c.args().get(i);
                    CppVal av = fe.exprs.eval(ctx, a.value());
                    String boxed = fe.exprs.boxToAnyExpr(ctx, av, c.meta().line());
                    if (a.name() != null && !a.name().isEmpty()) {
                        ctx.emitLine(
                                mVar
                                        + "->put("
                                        + fe.linker.internStringExpr(a.name())
                                        + ".to_any(), "
                                        + boxed
                                        + ", "
                                        + site
                                        + "u);");
                    } else if (a.spread()) {
                        String spTmp = ctx.nextTemp("mp_s");
                        ctx.emitLine("babble::BabbleAny " + spTmp + " = " + boxed + ";");
                        ctx.emitLine(
                                "if (!"
                                        + spTmp
                                        + ".is_null() && "
                                        + spTmp
                                        + "->hdr.type_id == babble::TypeIds::kMap) {");
                        ctx.indent++;
                        ctx.emitLine(
                                "for (const auto& _kv : reinterpret_cast<const babble::BabbleMap*>(&"
                                        + spTmp
                                        + "->hdr)->entries) "
                                        + mVar
                                        + "->put(_kv.first, _kv.second, "
                                        + site
                                        + "u);");
                        ctx.indent--;
                        ctx.emitLine("} else {");
                        ctx.indent++;
                        ctx.emitLine(
                                "for (auto& _e : babble::bb_to_any_vec("
                                        + spTmp
                                        + ", "
                                        + site
                                        + "u)) { if (!_e.is_null() && _e->hdr.type_id == babble::TypeIds::kEntry) { auto* _en = reinterpret_cast<const babble::BabbleEntry*>(&_e->hdr); "
                                        + mVar
                                        + "->put(_en->key, _en->value, "
                                        + site
                                        + "u); } }");
                        ctx.indent--;
                        ctx.emitLine("}");
                    } else {
                        String enTmp = ctx.nextTemp("mp_e");
                        ctx.emitLine("babble::BabbleAny " + enTmp + " = " + boxed + ";");
                        ctx.emitLine(
                                "if (!"
                                        + enTmp
                                        + ".is_null() && "
                                        + enTmp
                                        + "->hdr.type_id == babble::TypeIds::kEntry) { auto* _en = reinterpret_cast<const babble::BabbleEntry*>(&"
                                        + enTmp
                                        + "->hdr); "
                                        + mVar
                                        + "->put(_en->key, _en->value, "
                                        + site
                                        + "u); }");
                    }
                }
                CppType resT =
                        CppType.HeapRef.coreObj(
                                24,
                                "babble::BabbleMap",
                                cap,
                                BorrowFlavor.NONE,
                                false,
                                false,
                                false);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                "std::move(" + mVar + ")",
                                CppType.HeapRef.coreObj(
                                        24,
                                        "babble::BabbleMap",
                                        Capability.MUT_UNIQUE,
                                        BorrowFlavor.NONE,
                                        false,
                                        false,
                                        false)),
                        resT,
                        c.meta().line());
            }
            case "entry" -> {
                String kTmp = ctx.nextTemp("ek");
                String kAny =
                        c.args().size() >= 1
                                ? fe.exprs.boxToAnyExpr(
                                        ctx,
                                        fe.exprs.eval(ctx, c.args().get(0).value()),
                                        c.meta().line())
                                : "babble::BabbleAny()";
                ctx.emitLine("babble::BabbleAny " + kTmp + " = " + kAny + ";");
                String vAny =
                        c.args().size() >= 2
                                ? fe.exprs.boxToAnyExpr(
                                        ctx,
                                        fe.exprs.eval(ctx, c.args().get(1).value()),
                                        c.meta().line())
                                : "babble::BabbleAny()";
                yield new CppVal(
                        "babble::BabbleEntry::create(" + kTmp + ", " + vAny + ")",
                        CppType.HeapRef.coreObj(
                                25,
                                "babble::BabbleEntry",
                                Capability.MUT_SHARED,
                                BorrowFlavor.NONE,
                                false,
                                false,
                                false));
            }
            case "tuple" -> {
                boolean hasSpread = c.args().stream().anyMatch(HirCallArg::spread);
                CppType tupT =
                        CppType.HeapRef.coreObj(
                                20,
                                "babble::BabbleTuple",
                                Capability.CONST_SHARED,
                                BorrowFlavor.NONE,
                                false,
                                true,
                                true);
                if (!hasSpread) {
                    int n = c.args().size();
                    if (n == 0) {
                        yield new CppVal("babble::BabbleTuple::create(nullptr, 0)", tupT);
                    }
                    String arrVar = ctx.nextTemp("tup_a");
                    ctx.emitLine("babble::BabbleAny " + arrVar + "[" + n + "];");
                    for (int i = 0; i < n; i++) {
                        CppVal av = fe.exprs.eval(ctx, c.args().get(i).value());
                        ctx.emitLine(
                                arrVar
                                        + "["
                                        + i
                                        + "] = "
                                        + fe.exprs.boxToAnyExpr(ctx, av, c.meta().line())
                                        + ";");
                    }
                    yield new CppVal(
                            "babble::BabbleTuple::create(" + arrVar + ", " + n + ")", tupT);
                }
                String vecVar = ctx.nextTemp("tup_v");
                ctx.emitLine("std::vector<babble::BabbleAny> " + vecVar + ";");
                for (HirCallArg a : c.args()) {
                    CppVal av = fe.exprs.eval(ctx, a.value());
                    String boxed = fe.exprs.boxToAnyExpr(ctx, av, c.meta().line());
                    if (a.spread()) {
                        ctx.emitLine(
                                "for (auto& _e : babble::bb_to_any_vec("
                                        + boxed
                                        + ", "
                                        + site
                                        + "u)) "
                                        + vecVar
                                        + ".push_back(std::move(_e));");
                    } else {
                        ctx.emitLine(vecVar + ".push_back(" + boxed + ");");
                    }
                }
                yield new CppVal(
                        "babble::BabbleTuple::create("
                                + vecVar
                                + ".data(), static_cast<int32_t>("
                                + vecVar
                                + ".size()))",
                        tupT);
            }
            default -> {
                fe.linker.reportUnsupported(c.meta().line(), "CoreCollectionCall " + kind);
                yield new CppVal("babble::BabbleAny()", CppTypes.ANY);
            }
        };
    }

    CppVal emitRange(EmitCtx ctx, HirExpr.Range r) {
        return control.emitRange(ctx, r);
    }

    CppVal emitExtendedCoreMethod(
            EmitCtx ctx,
            String kind,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            ExprMeta meta) {
        int site = fe.recordSite(ctx, meta);
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        CppType outT = CppTypes.fromMeta(meta, objects);

        if ("string".equals(kind)) {
            CppVal recv =
                    fe.exprs.materializeForSeq(
                            ctx, fe.exprs.evalCoerced(ctx, receiver, CppTypes.STR_NULLABLE));
            return switch (name) {
                case "isBlank" ->
                        new CppVal(
                                "babble::bb_str_is_blank(" + recv.expr() + ", " + site + "u)",
                                boolT);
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
                                fe.exprs.materializeForSeq(
                                        ctx, fe.exprs.evalCoerced(ctx, a0, intT));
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
                                fe.exprs.materializeForSeq(
                                        ctx, fe.exprs.evalCoerced(ctx, a0, intT));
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
                case "trim", "strip" ->
                        new CppVal(
                                "babble::bb_str_trim(" + recv.expr() + ", " + site + "u)",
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
                            meta.line());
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
                                meta.line());
                case "getBytes" ->
                        fe.exprs.coerce(
                                ctx,
                                new CppVal(
                                        "babble::bb_str_get_bytes("
                                                + recv.expr()
                                                + ", "
                                                + site
                                                + "u)",
                                        CppType.HeapRef.primArray(
                                                PrimitiveKind.BYTE,
                                                Capability.MUT_UNIQUE,
                                                BorrowFlavor.NONE,
                                                false)),
                                outT,
                                meta.line());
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
                                meta.line());
                default -> {
                    fe.linker.reportUnsupported(meta.line(), "String." + name);
                    yield new CppVal("babble::RcStr()", CppTypes.STR);
                }
            };
        }

        // Universal Object/Comparable/Iterable helpers
        if ("toString".equals(name) && args.isEmpty()) {
            CppVal r = fe.exprs.eval(ctx, receiver);
            String t = ctx.nextTemp("ts_r");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + t
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, r, meta.line())
                            + ";");
            return new CppVal(
                    "babble::bb_any_to_str("
                            + t
                            + ".is_null() ? nullptr : &"
                            + t
                            + "->hdr, "
                            + site
                            + "u)",
                    CppTypes.STR);
        }
        if ("hashCode".equals(name) && args.isEmpty()) {
            CppVal r = fe.exprs.eval(ctx, receiver);
            String t = ctx.nextTemp("hc_r");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + t
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, r, meta.line())
                            + ";");
            return new CppVal(
                    "babble::bb_any_hash("
                            + t
                            + ".is_null() ? nullptr : &"
                            + t
                            + "->hdr, "
                            + site
                            + "u)",
                    intT);
        }
        if ("equals".equals(name) && args.size() == 1) {
            CppVal r = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, receiver));
            CppVal o = fe.exprs.eval(ctx, args.get(0));
            String ta = ctx.nextTemp("eq_a");
            String tb = ctx.nextTemp("eq_b");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + ta
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, r, meta.line())
                            + ";");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + tb
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, o, meta.line())
                            + ";");
            return new CppVal(
                    "babble::bb_any_equals("
                            + ta
                            + ".is_null() ? nullptr : &"
                            + ta
                            + "->hdr, "
                            + tb
                            + ".is_null() ? nullptr : &"
                            + tb
                            + "->hdr, false, "
                            + site
                            + "u)",
                    boolT);
        }
        if ("compareTo".equals(name) && args.size() == 1) {
            CppVal r = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, receiver));
            CppVal o = fe.exprs.eval(ctx, args.get(0));
            String ta = ctx.nextTemp("cm_a");
            String tb = ctx.nextTemp("cm_b");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + ta
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, r, meta.line())
                            + ";");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + tb
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, o, meta.line())
                            + ";");
            return new CppVal(
                    "babble::bb_any_compare("
                            + ta
                            + ".is_null() ? nullptr : &"
                            + ta
                            + "->hdr, "
                            + tb
                            + ".is_null() ? nullptr : &"
                            + tb
                            + "->hdr, "
                            + site
                            + "u)",
                    intT);
        }

        return switch (kind) {
            case "list", "collection" ->
                    emitListMethod(ctx, name, receiver, args, outT, site, meta.line());
            case "set", "sortedset" ->
                    emitSetMethod(ctx, name, receiver, args, outT, site, meta.line());
            case "map", "sortedmap" ->
                    emitMapMethod(ctx, name, receiver, args, outT, site, meta.line());
            case "entry" -> emitEntryMethod(ctx, name, receiver, outT, site, meta.line());
            case "tuple" ->
                    control.emitTupleMethod(ctx, name, receiver, args, outT, site, meta.line());
            case "range" ->
                    control.emitRangeMethod(ctx, name, receiver, args, outT, site, meta.line());
            case "iterator", "iterable" ->
                    emitIteratorOrIterableMethod(ctx, name, receiver, outT, site, meta.line());
            default -> {
                fe.linker.reportUnsupported(meta.line(), kind + "." + name);
                yield new CppVal(outT.defaultInitExpr(), outT);
            }
        };
    }

    String evalCheckedCorePtr(
            EmitCtx ctx, HirExpr receiver, String structName, boolean mut, int site, int line) {
        CppVal r = fe.exprs.eval(ctx, receiver);
        String pVar = ctx.nextTemp("cp");
        String ptrType = (mut ? "" : "const ") + structName + "*";
        if (r.type() instanceof CppType.HeapRef hr && structName.equals(hr.structName())) {
            String raw;
            if (hr.isRawPointer()) {
                raw = r.expr();
            } else if (!r.moved() && !r.expr().endsWith(")")) {
                raw = "(" + r.expr() + ").get()";
            } else {
                String hold = ctx.nextTemp("ch");
                ctx.emitLine(hr.cppName() + " " + hold + " = " + r.expr() + ";");
                raw = hold + ".get()";
            }
            if ("nullptr".equals(raw)) {
                raw = "static_cast<" + ptrType + ">(nullptr)";
            } else if (mut) {
                raw = "const_cast<" + structName + "*>(" + raw + ")";
            }
            ctx.emitLine(ptrType + " " + pVar + " = " + raw + ";");
            ctx.emitLine(
                    "if (!"
                            + pVar
                            + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                            + site
                            + "u);");
            return pVar;
        }
        String anyR = fe.exprs.boxToAnyExpr(ctx, r, line);
        String aTmp = ctx.nextTemp("ca");
        ctx.emitLine("babble::BabbleAny " + aTmp + " = " + anyR + ";");
        ctx.emitLine(
                "if ("
                        + aTmp
                        + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                        + site
                        + "u);");
        String cast =
                mut
                        ? "reinterpret_cast<" + structName + "*>(&" + aTmp + "->hdr)"
                        : "reinterpret_cast<const " + structName + "*>(&" + aTmp + "->hdr)";
        ctx.emitLine(ptrType + " " + pVar + " = " + cast + ";");
        return pVar;
    }

    private CppVal emitListMethod(
            EmitCtx ctx,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            CppType outT,
            int site,
            int line) {
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        boolean mut =
                switch (name) {
                    case "add", "addAll", "set", "remove", "removeAt", "clear" -> true;
                    default -> false;
                };
        String lp = evalCheckedCorePtr(ctx, receiver, "babble::BabbleList", mut, site, line);
        return switch (name) {
            case "size" -> new CppVal(lp + "->size()", intT);
            case "isEmpty" -> new CppVal("(" + lp + "->size() == 0)", boolT);
            case "get" -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                lp + "->at_checked(" + idx.expr() + ", " + site + "u)",
                                CppTypes.ANY),
                        outT,
                        line);
            }
            case "set" -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                String valAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(1)), line);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                lp
                                        + "->set_checked("
                                        + idx.expr()
                                        + ", "
                                        + valAny
                                        + ", "
                                        + site
                                        + "u)",
                                CppTypes.ANY),
                        outT,
                        line);
            }
            case "add" -> {
                if (args.size() == 2) {
                    CppVal idx = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                    String valAny =
                            fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(1)), line);
                    ctx.emitLine(
                            lp + "->add_at(" + idx.expr() + ", " + valAny + ", " + site + "u);");
                    yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                }
                String valAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(lp + "->add(" + valAny + ")", boolT);
            }
            case "addAll" -> {
                String srcAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                String chg = ctx.nextTemp("aa_c");
                ctx.emitLine("bool " + chg + " = false;");
                ctx.emitLine(
                        "for (auto& _e : babble::bb_to_any_vec("
                                + srcAny
                                + ", "
                                + site
                                + "u)) { "
                                + lp
                                + "->add(std::move(_e)); "
                                + chg
                                + " = true; }");
                yield new CppVal(chg, boolT);
            }
            case "removeAt" -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                lp + "->remove_at(" + idx.expr() + ", " + site + "u)",
                                CppTypes.ANY),
                        outT,
                        line);
            }
            case "remove" -> {
                HirExpr a0 = args.get(0);
                if (a0.meta().kind() == PrimitiveKind.INT
                        && !(outT instanceof CppType.Scalar s && s.kind() == PrimitiveKind.BOOL)) {
                    CppVal idx = fe.exprs.evalCoerced(ctx, a0, intT);
                    yield fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    lp + "->remove_at(" + idx.expr() + ", " + site + "u)",
                                    CppTypes.ANY),
                            outT,
                            line);
                }
                String valAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, a0), line);
                yield new CppVal(lp + "->remove_val(" + valAny + ", " + site + "u)", boolT);
            }
            case "contains" -> {
                String valAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(lp + "->contains(" + valAny + ", " + site + "u)", boolT);
            }
            case "indexOf" -> {
                String valAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(lp + "->index_of(" + valAny + ", " + site + "u)", intT);
            }
            case "lastIndexOf" -> {
                String valAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(lp + "->last_index_of(" + valAny + ", " + site + "u)", intT);
            }
            case "clear" -> {
                ctx.emitLine(lp + "->clear();");
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case "subList" -> {
                CppVal f = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                CppVal t = fe.exprs.evalCoerced(ctx, args.get(1), intT);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                lp
                                        + "->sub_list("
                                        + f.expr()
                                        + ", "
                                        + t.expr()
                                        + ", "
                                        + site
                                        + "u)",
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
            }
            case "iterator" ->
                    emitIteratorOrIterableMethod(ctx, "iterator", receiver, outT, site, line);
            default -> {
                fe.linker.reportUnsupported(line, "list." + name);
                yield new CppVal(outT.defaultInitExpr(), outT);
            }
        };
    }

    private CppVal emitSetMethod(
            EmitCtx ctx,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            CppType outT,
            int site,
            int line) {
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        boolean mut =
                switch (name) {
                    case "add", "addAll", "remove", "clear" -> true;
                    default -> false;
                };
        String sp = evalCheckedCorePtr(ctx, receiver, "babble::BabbleSet", mut, site, line);
        return switch (name) {
            case "size" -> new CppVal(sp + "->size()", intT);
            case "isEmpty" -> new CppVal("(" + sp + "->size() == 0)", boolT);
            case "contains" -> {
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(sp + "->contains(" + v + ", " + site + "u)", boolT);
            }
            case "add" -> {
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(sp + "->add(" + v + ", " + site + "u)", boolT);
            }
            case "addAll" -> {
                String src = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                String chg = ctx.nextTemp("sa_c");
                ctx.emitLine("bool " + chg + " = false;");
                ctx.emitLine(
                        "for (auto& _e : babble::bb_to_any_vec("
                                + src
                                + ", "
                                + site
                                + "u)) if ("
                                + sp
                                + "->add(std::move(_e), "
                                + site
                                + "u)) "
                                + chg
                                + " = true;");
                yield new CppVal(chg, boolT);
            }
            case "remove" -> {
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(sp + "->remove_val(" + v + ", " + site + "u)", boolT);
            }
            case "clear" -> {
                ctx.emitLine(sp + "->clear();");
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case "first" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(sp + "->first(" + site + "u)", CppTypes.ANY),
                            outT,
                            line);
            case "last" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(sp + "->last(" + site + "u)", CppTypes.ANY),
                            outT,
                            line);
            case "iterator" ->
                    emitIteratorOrIterableMethod(ctx, "iterator", receiver, outT, site, line);
            default -> {
                fe.linker.reportUnsupported(line, "set." + name);
                yield new CppVal(outT.defaultInitExpr(), outT);
            }
        };
    }

    private CppVal emitMapMethod(
            EmitCtx ctx,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            CppType outT,
            int site,
            int line) {
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        boolean mut =
                switch (name) {
                    case "put", "putIfAbsent", "putAll", "remove", "clear" -> true;
                    default -> false;
                };
        String mp = evalCheckedCorePtr(ctx, receiver, "babble::BabbleMap", mut, site, line);
        return switch (name) {
            case "size" -> new CppVal(mp + "->size()", intT);
            case "isEmpty" -> new CppVal("(" + mp + "->size() == 0)", boolT);
            case "get" -> {
                String k = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(mp + "->get_val(" + k + ", " + site + "u)", CppTypes.ANY),
                        outT,
                        line);
            }
            case "getOrDefault" -> {
                String k = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                String d = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(1)), line);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                mp + "->get_or_default(" + k + ", " + d + ", " + site + "u)",
                                CppTypes.ANY),
                        outT,
                        line);
            }
            case "containsKey" -> {
                String k = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(mp + "->contains_key(" + k + ", " + site + "u)", boolT);
            }
            case "containsValue" -> {
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield new CppVal(mp + "->contains_value(" + v + ", " + site + "u)", boolT);
            }
            case "put" -> {
                String k = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(1)), line);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(mp + "->put(" + k + ", " + v + ", " + site + "u)", CppTypes.ANY),
                        outT,
                        line);
            }
            case "putIfAbsent" -> {
                String k = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                String v = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(1)), line);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                mp + "->put_if_absent(" + k + ", " + v + ", " + site + "u)",
                                CppTypes.ANY),
                        outT,
                        line);
            }
            case "remove" -> {
                String k = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(mp + "->remove_key(" + k + ", " + site + "u)", CppTypes.ANY),
                        outT,
                        line);
            }
            case "clear" -> {
                ctx.emitLine(mp + "->clear();");
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case "firstKey" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(mp + "->first_key(" + site + "u)", CppTypes.ANY),
                            outT,
                            line);
            case "lastKey" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(mp + "->last_key(" + site + "u)", CppTypes.ANY),
                            outT,
                            line);
            case "keySet", "keys" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    mp + "->key_set(" + site + "u)",
                                    CppType.HeapRef.coreObj(
                                            23,
                                            "babble::BabbleSet",
                                            Capability.MUT_UNIQUE,
                                            BorrowFlavor.NONE,
                                            false,
                                            false,
                                            false)),
                            outT,
                            line);
            case "values" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    mp + "->values_list()",
                                    CppType.HeapRef.coreObj(
                                            22,
                                            "babble::BabbleList",
                                            Capability.MUT_UNIQUE,
                                            BorrowFlavor.NONE,
                                            false,
                                            false,
                                            false)),
                            outT,
                            line);
            case "entrySet", "entries" ->
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    mp + "->entry_set(" + site + "u)",
                                    CppType.HeapRef.coreObj(
                                            23,
                                            "babble::BabbleSet",
                                            Capability.MUT_UNIQUE,
                                            BorrowFlavor.NONE,
                                            false,
                                            false,
                                            false)),
                            outT,
                            line);
            default -> {
                fe.linker.reportUnsupported(line, "map." + name);
                yield new CppVal(outT.defaultInitExpr(), outT);
            }
        };
    }

    private CppVal emitEntryMethod(
            EmitCtx ctx, String name, HirExpr receiver, CppType outT, int site, int line) {
        String ep = evalCheckedCorePtr(ctx, receiver, "babble::BabbleEntry", false, site, line);
        return switch (name) {
            case "getKey", "key" ->
                    fe.exprs.coerce(ctx, new CppVal(ep + "->key", CppTypes.ANY), outT, line);
            case "getValue", "value" ->
                    fe.exprs.coerce(ctx, new CppVal(ep + "->value", CppTypes.ANY), outT, line);
            default -> {
                fe.linker.reportUnsupported(line, "entry." + name);
                yield new CppVal(outT.defaultInitExpr(), outT);
            }
        };
    }

    CppVal emitIteratorOrIterableMethod(
            EmitCtx ctx, String name, HirExpr receiver, CppType outT, int site, int line) {
        CppVal r = fe.exprs.eval(ctx, receiver);
        String rAny = fe.exprs.boxToAnyExpr(ctx, r, line);
        if ("iterator".equals(name)) {
            return fe.exprs.coerce(
                    ctx,
                    new CppVal(
                            "babble::bcall<"
                                    + site
                                    + "u>([&]() { return babble::bb_iter_open("
                                    + rAny
                                    + ", true, "
                                    + site
                                    + "u); })",
                            CppTypes.ANY_NON_NULL),
                    outT,
                    line);
        }
        if ("hasNext".equals(name)) {
            return new CppVal(
                    "babble::bcall<"
                            + site
                            + "u>([&]() { return babble::bb_iter_has_next("
                            + rAny
                            + ", "
                            + site
                            + "u); })",
                    new CppType.Scalar(PrimitiveKind.BOOL));
        }
        if ("next".equals(name)) {
            return fe.exprs.coerce(
                    ctx,
                    new CppVal(
                            "babble::bcall<"
                                    + site
                                    + "u>([&]() { return babble::bb_iter_next("
                                    + rAny
                                    + ", "
                                    + site
                                    + "u); })",
                            CppTypes.ANY),
                    outT,
                    line);
        }
        fe.linker.reportUnsupported(line, "iterator." + name);
        return new CppVal(outT.defaultInitExpr(), outT);
    }

    void emitGeneralForLoop(EmitCtx ctx, HirExpr.For f, String targetVar, CppType targetType) {
        control.emitGeneralForLoop(ctx, f, targetVar, targetType);
    }

    void emitParallel(EmitCtx ctx, HirExpr.Parallel p, String targetVar, CppType targetType) {
        control.emitParallel(ctx, p, targetVar, targetType);
    }

    String emitAdvancedPatternTest(EmitCtx ctx, CppVal scrut, HirPattern pat) {
        return control.emitAdvancedPatternTest(ctx, scrut, pat);
    }
}
