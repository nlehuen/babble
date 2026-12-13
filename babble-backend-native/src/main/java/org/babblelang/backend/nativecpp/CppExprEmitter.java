package org.babblelang.backend.nativecpp;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppProgramLinker.GlobalEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirExpr;

/**
 * Emits restricted-C++17 scalar, nullable {@code Opt<T>}, UTF-8 {@code RcStr}, variable, operator,
 * conversion, and type-test expressions ({@code BIP050-I1}).
 */
final class CppExprEmitter {
    private final CppFunctionEmitter fe;

    CppExprEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
    }

    CppVal eval(EmitCtx ctx, HirExpr expr) {
        if (expr == null) {
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        fe.maybeEmitLineDirective(ctx, expr.meta());
        CppVal raw =
                switch (expr) {
                    case HirExpr.Const c -> emitConstObject(c.value());
                    case HirExpr.IntParseFallback f -> emitIntParseFallback(ctx, f);
                    case HirExpr.VarRead v -> emitVarRead(ctx, v);
                    case HirExpr.NameRead nr -> emitNameRead(ctx, nr);
                    case HirExpr.Def d -> emitDefExpr(ctx, d);
                    case HirExpr.VarAssign a -> emitVarAssign(ctx, a);
                    case HirExpr.NameAssign a -> emitNameAssign(ctx, a);
                    case HirExpr.ModuleExportGet g -> emitModuleExportGet(ctx, g);
                    case HirExpr.Unary u -> emitUnary(ctx, u);
                    case HirExpr.Binary b -> emitBinary(ctx, b);
                    case HirExpr.Logic l -> emitLogic(ctx, l);
                    case HirExpr.NonNull n -> emitNonNull(ctx, n);
                    case HirExpr.Convert cv -> emitConvert(ctx, cv);
                    case HirExpr.ProvenConvert pv -> emitProvenConvert(ctx, pv);
                    case HirExpr.Widen w -> widenToRank(eval(ctx, w.operand()), w.wideningRank());
                    case HirExpr.Narrow n -> eval(ctx, n.operand());
                    case HirExpr.Move m -> eval(ctx, m.operand());
                    case HirExpr.Freeze f -> eval(ctx, f.operand());
                    case HirExpr.TypeApply t -> eval(ctx, t.inner());
                    case HirExpr.Literally l -> eval(ctx, l.body());
                    case HirExpr.Is is -> emitIs(ctx, is);
                    case HirExpr.As as -> emitAs(ctx, as);
                    case HirExpr.Block b -> {
                        if (b.isTransparentSingleExpr()) {
                            yield eval(ctx, b.statements().get(0));
                        }
                        yield fe.hoistControlExpr(ctx, b, CppTypes.fromMeta(b.meta()));
                    }
                    case HirExpr.If i -> emitIfExpr(ctx, i);
                    case HirExpr.While w ->
                            fe.hoistControlExpr(
                                    ctx, w, CppTypes.makeNullable(CppTypes.fromMeta(w.meta())));
                    case HirExpr.For f ->
                            fe.hoistControlExpr(
                                    ctx, f, CppTypes.makeNullable(CppTypes.fromMeta(f.meta())));
                    case HirExpr.Try t -> fe.hoistControlExpr(ctx, t, CppTypes.fromMeta(t.meta()));
                    case HirExpr.Match m ->
                            fe.hoistControlExpr(ctx, m, CppTypes.fromMeta(m.meta()));
                    case HirExpr.Break b -> fe.hoistControlExpr(ctx, b, CppTypes.UNIT);
                    case HirExpr.Continue c -> fe.hoistControlExpr(ctx, c, CppTypes.UNIT);
                    case HirExpr.Return r -> fe.hoistControlExpr(ctx, r, CppTypes.UNIT);
                    case HirExpr.Throw t -> fe.hoistControlExpr(ctx, t, CppTypes.UNIT);
                    case HirExpr.DirectBabbleCall c -> fe.calls.emitDirectBabbleCall(ctx, c);
                    case HirExpr.SelfRecurseCall c -> fe.calls.emitSelfRecurseCall(ctx, c);
                    case HirExpr.SelfTailCall stc -> fe.hoistControlExpr(ctx, stc, ctx.returnType);
                    case HirExpr.CoreMethodCall c -> fe.calls.emitCoreMethodCall(ctx, c);
                    case HirExpr.JavaMethodCall c -> fe.calls.emitJavaMethodCall(ctx, c);
                    case HirExpr.JavaConstructorCall c -> fe.calls.emitJavaConstructorCall(ctx, c);
                    case HirExpr.DynamicCall c -> fe.calls.emitDynamicCall(ctx, c);
                    case HirExpr.FunctionRef ignored -> new CppVal("babble::Unit{}", CppTypes.UNIT);
                    case HirExpr.CoreExceptionRef ignored ->
                            new CppVal("babble::Unit{}", CppTypes.UNIT);
                    default -> {
                        fe.linker.reportUnsupported(
                                expr.meta().line(), expr.getClass().getSimpleName());
                        yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                    }
                };
        if (expr.meta() != null && expr.meta().wideningRank() >= 0) {
            return widenToRank(raw, expr.meta().wideningRank());
        }
        return raw;
    }

    CppVal evalCoerced(EmitCtx ctx, HirExpr expr, CppType targetType) {
        CppVal v = eval(ctx, expr);
        return coerce(ctx, v, targetType, expr != null ? expr.meta().line() : 0);
    }

    CppVal evalAsBool(EmitCtx ctx, HirExpr expr) {
        return evalCoerced(ctx, expr, new CppType.Scalar(PrimitiveKind.BOOL));
    }

    CppVal coerce(EmitCtx ctx, CppVal val, CppType target, int line) {
        if (val.type().equals(target)) {
            return val;
        }
        if (target instanceof CppType.UnitType) {
            return new CppVal("((void)(" + val.expr() + "), babble::Unit{})", CppTypes.UNIT);
        }
        if (val.type() instanceof CppType.UnitType && "babble::kNull".equals(val.expr())) {
            if (target instanceof CppType.OptScalar
                    || target instanceof CppType.Str
                    || target instanceof CppType.Exc) {
                return new CppVal("babble::kNull", target);
            }
        }
        if (target instanceof CppType.OptScalar optT) {
            if (val.type() instanceof CppType.UnitType) {
                return new CppVal(optT.cppName() + "::none()", optT);
            }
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
        }
        if (target instanceof CppType.Scalar scT) {
            if (val.type() instanceof CppType.Scalar scFrom) {
                if (scFrom.kind() == scT.kind()) {
                    return val;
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
        if (target instanceof CppType.Str && val.type() instanceof CppType.UnitType) {
            return new CppVal("babble::RcStr(babble::kNull)", target);
        }
        if (target instanceof CppType.Exc && val.type() instanceof CppType.Exc) {
            return new CppVal(val.expr(), target);
        }
        if (target instanceof CppType.Exc && val.type() instanceof CppType.UnitType) {
            return new CppVal("babble::RcExc(babble::kNull)", target);
        }
        return val;
    }

    private static CppVal widenToRank(CppVal v, int rank) {
        if (rank < 0) return v;
        PrimitiveKind targetKind = PrimitiveKind.ofNumericRank(rank);
        if (targetKind == PrimitiveKind.NONE) return v;
        if (v.type() instanceof CppType.Scalar sc && sc.kind() != targetKind) {
            CppType target = new CppType.Scalar(targetKind);
            return new CppVal("static_cast<" + target.cppName() + ">(" + v.expr() + ")", target);
        }
        return v;
    }

    CppVal emitConstObject(Object val) {
        if (val == null) {
            return new CppVal("babble::kNull", CppTypes.UNIT);
        }
        if (val instanceof Boolean b) {
            return new CppVal(b ? "true" : "false", new CppType.Scalar(PrimitiveKind.BOOL));
        }
        if (val instanceof Byte b) {
            return new CppVal(
                    "static_cast<int8_t>(" + b.intValue() + ")",
                    new CppType.Scalar(PrimitiveKind.BYTE));
        }
        if (val instanceof Short s) {
            return new CppVal(
                    "static_cast<int16_t>(" + s.intValue() + ")",
                    new CppType.Scalar(PrimitiveKind.SHORT));
        }
        if (val instanceof Integer i) {
            return new CppVal(CppNameMangler.formatInt32(i), new CppType.Scalar(PrimitiveKind.INT));
        }
        if (val instanceof Long l) {
            return new CppVal(
                    CppNameMangler.formatInt64(l), new CppType.Scalar(PrimitiveKind.LONG));
        }
        if (val instanceof Float f) {
            return new CppVal(
                    CppNameMangler.formatFloat32(f), new CppType.Scalar(PrimitiveKind.FLOAT));
        }
        if (val instanceof Double d) {
            return new CppVal(
                    CppNameMangler.formatFloat64(d), new CppType.Scalar(PrimitiveKind.DOUBLE));
        }
        if (val instanceof Character c) {
            int cp = c.charValue();
            String lit =
                    (cp >= 0x20 && cp <= 0x7E && cp != '\'' && cp != '\\')
                            ? "u'" + (char) cp + "'"
                            : "static_cast<char16_t>(" + cp + "u)";
            return new CppVal(lit, new CppType.Scalar(PrimitiveKind.CHAR));
        }
        if (val instanceof String s) {
            return new CppVal(fe.linker.internStringExpr(s), CppTypes.STR);
        }
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    private CppVal emitIntParseFallback(EmitCtx ctx, HirExpr.IntParseFallback f) {
        int site = fe.recordSite(ctx, f.meta());
        boolean isLong = f.text() != null && (f.text().endsWith("L") || f.text().endsWith("l"));
        String typeName = isLong ? "long" : "int";
        PrimitiveKind kind = isLong ? PrimitiveKind.LONG : PrimitiveKind.INT;
        CppType t = new CppType.Scalar(kind);
        String msg = "Out of the " + typeName + " range: \"" + f.text() + "\"";
        fe.emitStmt(ctx, null);
        String tmp = ctx.nextTemp("ipf");
        ctx.emitLine(t.cppName() + " " + tmp + " = 0;");
        ctx.emitLine(
                "babble::bb_throw_msg("
                        + CppNameMangler.formatCStringLiteral(msg)
                        + ", "
                        + site
                        + "u);");
        return new CppVal(tmp, t);
    }

    private CppVal emitVarRead(EmitCtx ctx, HirExpr.VarRead vr) {
        LocalSlot slot = fe.ensureLocal(ctx, vr.var(), CppTypes.fromMeta(vr.meta()), true);
        if (slot.needsDefFlag() && !vr.var().definitelyDefined()) {
            int site = fe.recordSite(ctx, vr.meta());
            String msg = "Name used before definition: " + vr.var().name();
            ctx.emitLine(
                    "if (!"
                            + slot.cppName()
                            + "_def) babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral(msg)
                            + ", "
                            + site
                            + "u);");
        }
        return new CppVal(slot.cppName(), slot.type());
    }

    private CppVal emitNameRead(EmitCtx ctx, HirExpr.NameRead nr) {
        GlobalEntry ge = ctx.module.globals.get(nr.name());
        if (ge != null) {
            if (!nr.definitelyDefined()) {
                int site = fe.recordSite(ctx, nr.meta());
                String msg = "Name used before definition: " + nr.name();
                ctx.emitLine(
                        "if (!"
                                + ge.cppName()
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(msg)
                                + ", "
                                + site
                                + "u);");
            }
            return new CppVal(ge.cppName(), ge.type());
        }
        int site = fe.recordSite(ctx, nr.meta());
        String msg = "No such name: " + nr.name();
        ctx.emitLine(
                "babble::bb_throw_msg("
                        + CppNameMangler.formatCStringLiteral(msg)
                        + ", "
                        + site
                        + "u);");
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    void emitDefStmt(EmitCtx ctx, HirExpr.Def d) {
        if (d.var() != null) {
            if (ctx.module.localFnAliasVars.containsKey(d.var().id())
                    || ctx.module.localBuiltinAliasVars.containsKey(d.var().id())) {
                return;
            }
            CppType declared = d.value() != null ? CppTypes.fromMeta(d.value().meta()) : null;
            LocalSlot slot = fe.ensureLocal(ctx, d.var(), declared, true);
            if (d.value() != null) {
                CppVal val = evalCoerced(ctx, d.value(), slot.type());
                ctx.emitLine(slot.cppName() + " = " + val.expr() + ";");
                if (slot.needsDefFlag()) {
                    ctx.emitLine(slot.cppName() + "_def = true;");
                }
            }
            return;
        }
        GlobalEntry ge = ctx.module.globals.get(d.name());
        if (ge != null) {
            if (d.value() != null && !(d.value() instanceof HirExpr.FunctionRef)) {
                CppVal val = evalCoerced(ctx, d.value(), ge.type());
                ctx.emitLine(ge.cppName() + " = " + val.expr() + ";");
            }
            ctx.emitLine(ge.cppName() + "_def = true;");
        } else if (d.value() != null) {
            fe.emitStmt(ctx, d.value());
        }
    }

    private CppVal emitDefExpr(EmitCtx ctx, HirExpr.Def d) {
        emitDefStmt(ctx, d);
        if (d.var() != null) {
            LocalSlot slot = ctx.locals.get(d.var().id());
            return new CppVal(slot.cppName(), slot.type());
        }
        GlobalEntry ge = ctx.module.globals.get(d.name());
        if (ge != null) {
            return new CppVal(ge.cppName(), ge.type());
        }
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    private CppVal emitVarAssign(EmitCtx ctx, HirExpr.VarAssign a) {
        LocalSlot slot = fe.ensureLocal(ctx, a.var(), CppTypes.fromMeta(a.meta()), true);
        if (slot.needsDefFlag() && !a.var().definitelyDefined()) {
            int site = fe.recordSite(ctx, a.meta());
            String msg = "Name used before definition: " + a.var().name();
            ctx.emitLine(
                    "if (!"
                            + slot.cppName()
                            + "_def) babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral(msg)
                            + ", "
                            + site
                            + "u);");
        }
        CppVal rhs =
                computeAssignValue(
                        ctx,
                        new CppVal(slot.cppName(), slot.type()),
                        a.operator(),
                        a.value(),
                        a.meta());
        CppVal coerced = coerce(ctx, rhs, slot.type(), a.meta().line());
        ctx.emitLine(slot.cppName() + " = " + coerced.expr() + ";");
        return new CppVal(slot.cppName(), slot.type());
    }

    private CppVal emitNameAssign(EmitCtx ctx, HirExpr.NameAssign a) {
        GlobalEntry ge = ctx.module.globals.get(a.name());
        if (ge == null) {
            int site = fe.recordSite(ctx, a.meta());
            ctx.emitLine(
                    "babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral("No such name: " + a.name())
                            + ", "
                            + site
                            + "u);");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        int site = fe.recordSite(ctx, a.meta());
        ctx.emitLine(
                "if (!"
                        + ge.cppName()
                        + "_def) babble::bb_throw_msg("
                        + CppNameMangler.formatCStringLiteral(
                                "Name used before definition: " + a.name())
                        + ", "
                        + site
                        + "u);");
        CppVal rhs =
                computeAssignValue(
                        ctx,
                        new CppVal(ge.cppName(), ge.type()),
                        a.operator(),
                        a.value(),
                        a.meta());
        CppVal coerced = coerce(ctx, rhs, ge.type(), a.meta().line());
        ctx.emitLine(ge.cppName() + " = " + coerced.expr() + ";");
        return new CppVal(ge.cppName(), ge.type());
    }

    private CppVal computeAssignValue(
            EmitCtx ctx,
            CppVal current,
            String operator,
            HirExpr valueExpr,
            org.babblelang.ir.hir.ExprMeta meta) {
        if (operator == null || "=".equals(operator)) {
            return eval(ctx, valueExpr);
        }
        String op =
                operator.endsWith("=") && !operator.equals("==")
                        ? operator.substring(0, operator.length() - 1)
                        : operator;
        HirExpr.BinaryOp binOp =
                switch (op) {
                    case "+" -> HirExpr.BinaryOp.ADD;
                    case "-" -> HirExpr.BinaryOp.SUB;
                    case "*" -> HirExpr.BinaryOp.MUL;
                    case "/" -> HirExpr.BinaryOp.DIV;
                    case "//" -> HirExpr.BinaryOp.FLOOR_DIV;
                    case "mod" -> HirExpr.BinaryOp.MOD;
                    case "&" -> HirExpr.BinaryOp.BIT_AND;
                    case "|" -> HirExpr.BinaryOp.BIT_OR;
                    case "^" -> HirExpr.BinaryOp.BIT_XOR;
                    case "<<" -> HirExpr.BinaryOp.SHL;
                    case ">>" -> HirExpr.BinaryOp.SHR;
                    case ">>>" -> HirExpr.BinaryOp.USHR;
                    default -> null;
                };
        CppVal rhs = eval(ctx, valueExpr);
        if (binOp == null) {
            return rhs;
        }
        return emitBinaryValues(ctx, binOp, current, rhs, meta);
    }

    private CppVal emitModuleExportGet(EmitCtx ctx, HirExpr.ModuleExportGet g) {
        Integer targetModIdx =
                g.target().moduleKey() != null
                        ? fe.linker.moduleIndexByKey.get(g.target().moduleKey())
                        : resolveStaticImportModule(ctx.module, g.receiver());
        fe.emitStmt(ctx, g.receiver());
        if (targetModIdx != null) {
            ModuleEntry targetMod = fe.linker.modules.get(targetModIdx);
            GlobalEntry exp = targetMod.globals.get(g.target().name());
            if (exp != null) {
                return new CppVal(exp.cppName(), exp.type());
            }
        }
        fe.linker.reportUnsupported(
                g.meta().line(), "module export read '" + g.target().name() + "'");
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    Integer resolveStaticImportModule(ModuleEntry caller, HirExpr expr) {
        if (expr instanceof HirExpr.DynamicCall dc
                && dc.callee() instanceof HirExpr.NameRead nr
                && ("import".equals(nr.name()) || "importe".equals(nr.name()))
                && dc.args().size() == 1
                && dc.args().get(0).value() instanceof HirExpr.Const cst
                && cst.value() instanceof String path) {
            return caller.staticImportTargets.get(path);
        }
        return null;
    }

    private CppVal emitUnary(EmitCtx ctx, HirExpr.Unary u) {
        CppVal op = eval(ctx, u.operand());
        return switch (u.op()) {
            case NOT -> {
                CppVal b = coerce(ctx, op, new CppType.Scalar(PrimitiveKind.BOOL), u.meta().line());
                yield new CppVal("(!" + b.expr() + ")", new CppType.Scalar(PrimitiveKind.BOOL));
            }
            case NEGATE -> {
                PrimitiveKind resK =
                        u.meta().kind() != PrimitiveKind.NONE
                                ? u.meta().kind()
                                : (op.type() instanceof CppType.Scalar sc
                                        ? sc.kind()
                                        : PrimitiveKind.INT);
                CppType resT = new CppType.Scalar(resK);
                CppVal num = coerce(ctx, op, resT, u.meta().line());
                if (resK == PrimitiveKind.FLOAT || resK == PrimitiveKind.DOUBLE) {
                    yield new CppVal("(-" + num.expr() + ")", resT);
                }
                yield new CppVal(
                        "static_cast<" + resT.cppName() + ">(-(" + num.expr() + "))", resT);
            }
            case BIT_NOT -> {
                PrimitiveKind resK =
                        u.meta().kind() != PrimitiveKind.NONE ? u.meta().kind() : PrimitiveKind.INT;
                CppType resT = new CppType.Scalar(resK);
                CppVal num = coerce(ctx, op, resT, u.meta().line());
                yield new CppVal(
                        "static_cast<" + resT.cppName() + ">(~(" + num.expr() + "))", resT);
            }
        };
    }

    private CppVal emitBinary(EmitCtx ctx, HirExpr.Binary b) {
        CppVal lhs = eval(ctx, b.left());
        CppVal rhs = eval(ctx, b.right());
        return emitBinaryValues(ctx, b.op(), lhs, rhs, b.meta());
    }

    private CppVal emitBinaryValues(
            EmitCtx ctx,
            HirExpr.BinaryOp op,
            CppVal lhs,
            CppVal rhs,
            org.babblelang.ir.hir.ExprMeta meta) {
        if (op == HirExpr.BinaryOp.ADD
                && ((meta != null && meta.stringType())
                        || lhs.type() instanceof CppType.Str
                        || rhs.type() instanceof CppType.Str)) {
            return new CppVal(
                    "babble::bb_concat(babble::bb_to_str("
                            + lhs.expr()
                            + "), babble::bb_to_str("
                            + rhs.expr()
                            + "))",
                    CppTypes.STR);
        }
        if (op.isComparison()) {
            return new CppVal(
                    emitComparisonOp(op, lhs, rhs), new CppType.Scalar(PrimitiveKind.BOOL));
        }

        PrimitiveKind kL = lhs.type() instanceof CppType.Scalar s ? s.kind() : PrimitiveKind.INT;
        PrimitiveKind kR = rhs.type() instanceof CppType.Scalar s ? s.kind() : PrimitiveKind.INT;
        PrimitiveKind resKind =
                (meta != null && meta.kind() != PrimitiveKind.NONE)
                        ? meta.kind()
                        : (op.isShift()
                                ? (kL == PrimitiveKind.LONG
                                        ? PrimitiveKind.LONG
                                        : PrimitiveKind.INT)
                                : PrimitiveKind.promoteNumeric(kL, kR));
        if (op == HirExpr.BinaryOp.DIV
                && resKind != PrimitiveKind.FLOAT
                && resKind != PrimitiveKind.DOUBLE) {
            // In Babble, `/` on numbers promotes to double unless explicitly typed otherwise in HIR
            if (meta != null
                    && (meta.kind() == PrimitiveKind.DOUBLE
                            || meta.kind() == PrimitiveKind.FLOAT)) {
                resKind = meta.kind();
            }
        }
        CppType resType = new CppType.Scalar(resKind);
        int line = meta != null ? meta.line() : 0;

        if (op.isShift()) {
            boolean is64 = resKind == PrimitiveKind.LONG;
            CppType lhsTarget = new CppType.Scalar(is64 ? PrimitiveKind.LONG : PrimitiveKind.INT);
            CppVal cL = coerce(ctx, lhs, lhsTarget, line);
            CppVal cR = coerce(ctx, rhs, lhsTarget, line);
            String fn =
                    switch (op) {
                        case SHL -> is64 ? "babble::bb_shl64" : "babble::bb_shl32";
                        case SHR -> is64 ? "babble::bb_shr64" : "babble::bb_shr32";
                        case USHR -> is64 ? "babble::bb_ushr64" : "babble::bb_ushr32";
                        default -> throw new AssertionError();
                    };
            return new CppVal(fn + "(" + cL.expr() + ", " + cR.expr() + ")", lhsTarget);
        }

        CppVal cL = coerce(ctx, lhs, resType, line);
        CppVal cR = coerce(ctx, rhs, resType, line);
        boolean isFp = resKind == PrimitiveKind.FLOAT || resKind == PrimitiveKind.DOUBLE;

        return switch (op) {
            case ADD -> new CppVal("(" + cL.expr() + " + " + cR.expr() + ")", resType);
            case SUB -> new CppVal("(" + cL.expr() + " - " + cR.expr() + ")", resType);
            case MUL -> new CppVal("(" + cL.expr() + " * " + cR.expr() + ")", resType);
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
                    if (resKind == PrimitiveKind.FLOAT) {
                        e = "static_cast<float>(" + e + ")";
                    }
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
                    if (resKind == PrimitiveKind.FLOAT) {
                        e = "static_cast<float>(" + e + ")";
                    }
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
            return "(" + lhs.expr() + " " + cppOp + " " + rhs.expr() + ")";
        }
        // Opt<T> vs Scalar<T>
        if (lhs.type() instanceof CppType.OptScalar oL && rhs.type() instanceof CppType.Scalar) {
            String rOpt =
                    oL.cppName()
                            + "::some(static_cast<"
                            + CppTypes.primitiveCppName(oL.kind())
                            + ">("
                            + rhs.expr()
                            + "))";
            return "(" + lhs.expr() + " " + cppOp + " " + rOpt + ")";
        }
        if (lhs.type() instanceof CppType.Scalar && rhs.type() instanceof CppType.OptScalar oR) {
            String lOpt =
                    oR.cppName()
                            + "::some(static_cast<"
                            + CppTypes.primitiveCppName(oR.kind())
                            + ">("
                            + lhs.expr()
                            + "))";
            return "(" + lOpt + " " + cppOp + " " + rhs.expr() + ")";
        }
        // String ordering (<, <=, >, >=)
        if ((op != HirExpr.BinaryOp.EQ && op != HirExpr.BinaryOp.NEQ)
                && lhs.type() instanceof CppType.Str
                && rhs.type() instanceof CppType.Str) {
            return "(babble::bb_str_compare_to("
                    + lhs.expr()
                    + ", "
                    + rhs.expr()
                    + ", 0u) "
                    + cppOp
                    + " 0)";
        }
        // Null checks when one side is Unit/kNull and the other is non-nullable Scalar
        if (lhs.type() instanceof CppType.Scalar && rhs.type() instanceof CppType.UnitType) {
            return op == HirExpr.BinaryOp.NEQ ? "true" : "false";
        }
        if (lhs.type() instanceof CppType.UnitType && rhs.type() instanceof CppType.Scalar) {
            return op == HirExpr.BinaryOp.NEQ ? "true" : "false";
        }
        return "(" + lhs.expr() + " " + cppOp + " " + rhs.expr() + ")";
    }

    String emitEqualsExpr(CppVal a, CppVal b) {
        return emitComparisonOp(HirExpr.BinaryOp.EQ, a, b);
    }

    /** Total-order structural identity ({@code same(a, b)} and {@code match} value patterns). */
    String emitSameExpr(CppVal a, CppVal b) {
        if (a.type() instanceof CppType.Scalar sA && b.type() instanceof CppType.Scalar sB) {
            if (sA.kind() == PrimitiveKind.DOUBLE && sB.kind() == PrimitiveKind.DOUBLE) {
                return "(babble::bb_f64_total_cmp(" + a.expr() + ", " + b.expr() + ") == 0)";
            }
            if (sA.kind() == PrimitiveKind.FLOAT && sB.kind() == PrimitiveKind.FLOAT) {
                return "(babble::bb_f32_total_cmp(" + a.expr() + ", " + b.expr() + ") == 0)";
            }
            if (sA.kind() != sB.kind()) {
                return "false";
            }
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
        }
        if (a.type() instanceof CppType.OptScalar oA && b.type() instanceof CppType.Scalar sB) {
            if (oA.kind() != sB.kind()) return "false";
            if (oA.kind() == PrimitiveKind.DOUBLE) {
                return "babble::bb_opt_f64_same("
                        + a.expr()
                        + ", babble::Opt<double>::some("
                        + b.expr()
                        + "))";
            }
            if (oA.kind() == PrimitiveKind.FLOAT) {
                return "babble::bb_opt_f32_same("
                        + a.expr()
                        + ", babble::Opt<float>::some("
                        + b.expr()
                        + "))";
            }
        }
        if (a.type() instanceof CppType.Scalar sA && b.type() instanceof CppType.OptScalar oB) {
            if (sA.kind() != oB.kind()) return "false";
            if (oB.kind() == PrimitiveKind.DOUBLE) {
                return "babble::bb_opt_f64_same(babble::Opt<double>::some("
                        + a.expr()
                        + "), "
                        + b.expr()
                        + ")";
            }
            if (oB.kind() == PrimitiveKind.FLOAT) {
                return "babble::bb_opt_f32_same(babble::Opt<float>::some("
                        + a.expr()
                        + "), "
                        + b.expr()
                        + ")";
            }
        }
        return emitEqualsExpr(a, b);
    }

    String emitIsNullExpr(CppVal v) {
        if (v.type() instanceof CppType.Scalar) {
            return "false";
        }
        if (v.type() instanceof CppType.UnitType) {
            return "true";
        }
        return "(" + v.expr() + ".is_null())";
    }

    private CppVal emitLogic(EmitCtx ctx, HirExpr.Logic l) {
        CppType boolType = new CppType.Scalar(PrimitiveKind.BOOL);
        String tmp = ctx.nextTemp("lg");
        CppVal left = evalAsBool(ctx, l.left());
        if (l.op() == HirExpr.LogicOp.AND) {
            ctx.emitLine("bool " + tmp + " = false;");
            ctx.emitLine("if (" + left.expr() + ") {");
            ctx.indent++;
            CppVal right = evalAsBool(ctx, l.right());
            ctx.emitLine(tmp + " = " + right.expr() + ";");
            ctx.indent--;
            ctx.emitLine("}");
        } else {
            ctx.emitLine("bool " + tmp + " = true;");
            ctx.emitLine("if (!(" + left.expr() + ")) {");
            ctx.indent++;
            CppVal right = evalAsBool(ctx, l.right());
            ctx.emitLine(tmp + " = " + right.expr() + ";");
            ctx.indent--;
            ctx.emitLine("}");
        }
        return new CppVal(tmp, boolType);
    }

    private CppVal emitIfExpr(EmitCtx ctx, HirExpr.If i) {
        CppType resType = CppTypes.fromMeta(i.meta());
        if (i.elseBranch() == null) {
            resType = CppTypes.makeNullable(resType);
        }
        return fe.hoistControlExpr(ctx, i, resType);
    }

    private CppVal emitNonNull(EmitCtx ctx, HirExpr.NonNull n) {
        CppVal op = eval(ctx, n.operand());
        if (op.type() instanceof CppType.Scalar) {
            return op;
        }
        int site = fe.recordSite(ctx, n.meta());
        String expected = n.expectedType() != null ? n.expectedType() : "non-null";
        if (op.type() instanceof CppType.OptScalar opt) {
            return new CppVal(
                    "babble::bb_non_null("
                            + op.expr()
                            + ", "
                            + CppNameMangler.formatCStringLiteral(expected)
                            + ", "
                            + site
                            + "u)",
                    new CppType.Scalar(opt.kind()));
        }
        if (op.type() instanceof CppType.Str) {
            return new CppVal(
                    "babble::bb_non_null("
                            + op.expr()
                            + ", "
                            + CppNameMangler.formatCStringLiteral(expected)
                            + ", "
                            + site
                            + "u)",
                    CppTypes.STR);
        }
        return op;
    }

    private CppVal emitConvert(EmitCtx ctx, HirExpr.Convert cv) {
        CppVal op = eval(ctx, cv.operand());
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
                    case CHAR -> "babble::bb_check_to_char";
                    case FLOAT, DOUBLE, BOOL, NONE -> null;
                };
        if (helper == null) {
            return coerce(ctx, op, resType, cv.meta().line());
        }
        return new CppVal(
                helper + "(" + op.expr() + ", " + argTextLit + ", " + site + "u)", resType);
    }

    private CppVal emitProvenConvert(EmitCtx ctx, HirExpr.ProvenConvert pv) {
        CppVal op = eval(ctx, pv.operand());
        CppType target = new CppType.Scalar(pv.targetKind());
        return coerce(ctx, op, target, pv.meta().line());
    }

    private CppVal emitIs(EmitCtx ctx, HirExpr.Is is) {
        CppVal op = eval(ctx, is.left());
        String cond = emitDescriptorTestExpr(op, is.builtin(), is.descriptor(), is.meta().line());
        return new CppVal(cond, new CppType.Scalar(PrimitiveKind.BOOL));
    }

    String emitDescriptorTestExpr(CppVal val, String builtin, String descriptor, int line) {
        if ("null".equals(builtin) || (descriptor != null && descriptor.startsWith("null|"))) {
            return emitIsNullExpr(val);
        }
        if (descriptor != null && descriptor.startsWith("bounded|")) {
            return emitBoundedCheckExpr(val, descriptor);
        }
        String notNull = "(!(" + emitIsNullExpr(val) + "))";
        if (val.type() instanceof CppType.OptScalar
                || val.type() instanceof CppType.Str
                || val.type() instanceof CppType.Exc) {
            return notNull;
        }
        if (val.type() instanceof CppType.Scalar) {
            return "true";
        }
        return "false";
    }

    private static String emitBoundedCheckExpr(CppVal val, String descriptor) {
        int last = descriptor.lastIndexOf('|');
        String payload = last >= 0 ? descriptor.substring(last + 1) : "";
        int colon = payload.indexOf(':');
        if (colon < 0) return "true";
        String valExpr =
                val.type() instanceof CppType.OptScalar ? "(" + val.expr() + ".val)" : val.expr();
        String prefix =
                val.type() instanceof CppType.OptScalar ? "(" + val.expr() + ".has && (" : "(";
        String suffix = val.type() instanceof CppType.OptScalar ? "))" : ")";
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

    private CppVal emitAs(EmitCtx ctx, HirExpr.As as) {
        CppVal op = eval(ctx, as.left());
        String desc = as.targetDescriptor();
        int site = fe.recordSite(ctx, as.meta());
        String display = extractDescriptorDisplay(desc);
        if (desc != null && desc.startsWith("bounded|")) {
            String tmp = ctx.nextTemp("as_v");
            ctx.emitLine(op.type().cppName() + " " + tmp + " = " + op.expr() + ";");
            CppVal tmpVal = new CppVal(tmp, op.type());
            String ok = emitBoundedCheckExpr(tmpVal, desc);
            ctx.emitLine(
                    "if (!"
                            + ok
                            + ") babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr("
                            + CppNameMangler.formatCStringLiteral(
                                    "Type error: expected " + display + ", got ")
                            + "), babble::bb_to_str("
                            + tmp
                            + ")), "
                            + site
                            + "u);");
            CppType target = CppTypes.fromMeta(as.meta());
            return coerce(ctx, tmpVal, target, as.meta().line());
        }
        CppType target = CppTypes.fromMeta(as.meta());
        return coerce(ctx, op, target, as.meta().line());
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
