package org.babblelang.backend.nativecpp;

import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.CaptureFieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.GlobalEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Emits restricted-C++17 expressions, variable/cell/capture reads & writes, and scalar &
 * polymorphic operators ({@code BIP050-I1}, {@code BIP050-I2}).
 */
final class CppExprEmitter {
    private final CppFunctionEmitter fe;
    final CppCoerceAndTypeCheckEmitter coercions;
    final CppOperatorEmitter ops;

    CppExprEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
        this.coercions = new CppCoerceAndTypeCheckEmitter(fe, this);
        this.ops = new CppOperatorEmitter(fe);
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
                    case HirExpr.CoreCollectionRef r -> fe.collections.emitCoreCollectionRef(r);
                    case HirExpr.CoreExceptionRef ignored ->
                            new CppVal(
                                    "babble::bb_builtin_fn_ref(\"exception\")",
                                    CppTypes.ANY_NON_NULL);
                    case HirExpr.VarRead v -> emitVarRead(ctx, v);
                    case HirExpr.NameRead nr -> emitNameRead(ctx, nr);
                    case HirExpr.ThisRef tr -> fe.members.emitThisRef(ctx, tr);
                    case HirExpr.RecurseRef rr -> fe.closures.emitRecurseRef(ctx, rr);
                    case HirExpr.Def d -> emitDefExpr(ctx, d);
                    case HirExpr.VarAssign a -> emitVarAssign(ctx, a);
                    case HirExpr.NameAssign a -> emitNameAssign(ctx, a);
                    case HirExpr.ThisFieldInit fi -> fe.members.emitThisFieldInit(ctx, fi);
                    case HirExpr.ThisFieldGet fg -> fe.members.emitThisFieldGet(ctx, fg);
                    case HirExpr.ThisFieldAssign fa -> fe.members.emitThisFieldAssign(ctx, fa);
                    case HirExpr.DynamicSelect ds -> fe.members.emitDynamicSelect(ctx, ds);
                    case HirExpr.DynamicFieldAssign da ->
                            fe.members.emitDynamicFieldAssign(ctx, da);
                    case HirExpr.ModuleExportGet g -> emitModuleExportGet(ctx, g);
                    case HirExpr.ArrayCreate ac -> fe.members.emitArrayCreate(ctx, ac);
                    case HirExpr.ArrayOp ao -> fe.members.emitArrayOp(ctx, ao);
                    case HirExpr.CoreCollectionCall cc ->
                            fe.collections.emitCoreCollectionCall(ctx, cc);
                    case HirExpr.Range r -> fe.collections.emitRange(ctx, r);
                    case HirExpr.Unary u -> ops.emitUnary(ctx, u);
                    case HirExpr.Binary b -> ops.emitBinary(ctx, b);
                    case HirExpr.Logic l -> emitLogic(ctx, l);
                    case HirExpr.NonNull n -> emitNonNull(ctx, n);
                    case HirExpr.Convert cv -> coercions.emitConvert(ctx, cv);
                    case HirExpr.ProvenConvert pv -> coercions.emitProvenConvert(ctx, pv);
                    case HirExpr.Widen w ->
                            CppCoerceAndTypeCheckEmitter.widenToRank(
                                    eval(ctx, w.operand()), w.wideningRank());
                    case HirExpr.Narrow n -> emitNarrow(ctx, n);
                    case HirExpr.Move m -> emitMove(ctx, m);
                    case HirExpr.Freeze f -> emitFreeze(ctx, f);
                    case HirExpr.TypeApply t -> eval(ctx, t.inner());
                    case HirExpr.Literally l -> eval(ctx, l.body());
                    case HirExpr.SpreadAdapt sa -> fe.closures.emitSpreadAdapt(ctx, sa);
                    case HirExpr.Is is -> coercions.emitIs(ctx, is);
                    case HirExpr.As as -> coercions.emitAs(ctx, as);
                    case HirExpr.Block b -> {
                        if (b.isTransparentSingleExpr()) {
                            yield eval(ctx, b.statements().get(0));
                        }
                        yield fe.hoistControlExpr(
                                ctx,
                                b,
                                CppTypes.fromExpr(b, fe.linker.objects.forModule(ctx.module)));
                    }
                    case HirExpr.If i -> emitIfExpr(ctx, i);
                    case HirExpr.While w ->
                            fe.hoistControlExpr(
                                    ctx,
                                    w,
                                    CppTypes.makeNullable(
                                            CppTypes.fromMeta(w.meta(), fe.linker.objects),
                                            fe.linker.objects));
                    case HirExpr.For f ->
                            fe.hoistControlExpr(
                                    ctx,
                                    f,
                                    CppTypes.makeNullable(
                                            CppTypes.fromMeta(f.meta(), fe.linker.objects),
                                            fe.linker.objects));
                    case HirExpr.Parallel p ->
                            fe.hoistControlExpr(
                                    ctx,
                                    p,
                                    CppTypes.fromExpr(p, fe.linker.objects.forModule(ctx.module)));
                    case HirExpr.Try t ->
                            fe.hoistControlExpr(
                                    ctx,
                                    t,
                                    CppTypes.fromExpr(t, fe.linker.objects.forModule(ctx.module)));
                    case HirExpr.Match m ->
                            fe.hoistControlExpr(
                                    ctx,
                                    m,
                                    CppTypes.fromExpr(m, fe.linker.objects.forModule(ctx.module)));
                    case HirExpr.Break b -> fe.hoistControlExpr(ctx, b, CppTypes.UNIT);
                    case HirExpr.Continue c -> fe.hoistControlExpr(ctx, c, CppTypes.UNIT);
                    case HirExpr.Return r -> fe.hoistControlExpr(ctx, r, CppTypes.UNIT);
                    case HirExpr.Throw t -> fe.hoistControlExpr(ctx, t, CppTypes.UNIT);
                    case HirExpr.DirectBabbleCall c -> fe.calls.emitDirectBabbleCall(ctx, c);
                    case HirExpr.DirectThisMethodCall c ->
                            fe.members.emitDirectThisMethodCall(ctx, c);
                    case HirExpr.DirectStaticMethodCall c ->
                            fe.members.emitDirectStaticMethodCall(ctx, c);
                    case HirExpr.InterfaceCall c -> fe.members.emitInterfaceCall(ctx, c);
                    case HirExpr.SuperCall c -> fe.members.emitSuperCall(ctx, c);
                    case HirExpr.SafeCall c -> fe.members.emitSafeCall(ctx, c);
                    case HirExpr.SelfRecurseCall c -> fe.calls.emitSelfRecurseCall(ctx, c);
                    case HirExpr.SelfTailCall stc -> fe.hoistControlExpr(ctx, stc, ctx.returnType);
                    case HirExpr.CoreMethodCall c -> fe.calls.emitCoreMethodCall(ctx, c);
                    case HirExpr.JavaMethodCall c -> fe.calls.emitJavaMethodCall(ctx, c);
                    case HirExpr.JavaConstructorCall c -> fe.calls.emitJavaConstructorCall(ctx, c);
                    case HirExpr.DynamicCall c -> fe.calls.emitDynamicCall(ctx, c);
                    case HirExpr.FunctionRef fr -> fe.closures.emitFunctionRef(ctx, fr);
                    case HirExpr.ClassExpr ce -> fe.members.emitClassExpr(ctx, ce);
                    case HirExpr.InterfaceExpr ie -> fe.members.emitInterfaceExpr(ctx, ie);
                    case HirExpr.EnumConstRef ecr -> fe.enums.emitEnumConstRef(ctx, ecr);
                    case HirExpr.EnumOp eop -> fe.enums.emitEnumOp(ctx, eop);
                    case HirExpr.DirectNew dn -> fe.members.emitDirectNew(ctx, dn);
                    case HirExpr.RecordReuse rr -> fe.members.emitRecordReuse(ctx, rr);
                    case HirExpr.MakeOverloadSet mos -> fe.closures.emitMakeOverloadSet(ctx, mos);
                    case HirExpr.OverloadSelect os -> fe.closures.emitOverloadSelect(ctx, os);
                    case HirExpr.OverloadDispatch od -> fe.closures.emitOverloadDispatch(ctx, od);
                    default -> {
                        fe.linker.reportUnsupported(
                                expr.meta().line(), expr.getClass().getSimpleName());
                        yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                    }
                };
        if (expr.meta() != null && expr.meta().wideningRank() >= 0) {
            return CppCoerceAndTypeCheckEmitter.widenToRank(raw, expr.meta().wideningRank());
        }
        return raw;
    }

    private CppVal emitNarrow(EmitCtx ctx, HirExpr.Narrow n) {
        CppVal inner = eval(ctx, n.operand());
        if (n.meta() == null) {
            return inner;
        }
        CppType narrowed = CppTypes.fromMeta(n.meta(), fe.linker.objects);
        if (inner.type() instanceof CppType.HeapRef srcHr
                && (srcHr.isLoanPtr() || srcHr.isRawPointer())
                && narrowed instanceof CppType.HeapRef dstHr) {
            narrowed = dstHr.withCapAndBorrow(srcHr.cap(), BorrowFlavor.LOAN);
        }
        if (narrowed instanceof CppType.UnitType
                || narrowed instanceof CppType.Unsupported
                || narrowed instanceof CppType.AnyRef
                || narrowed.equals(inner.type())) {
            return inner;
        }
        return coerce(ctx, inner, narrowed, n.meta().line());
    }

    private CppVal emitMove(EmitCtx ctx, HirExpr.Move m) {
        HirExpr inner = m.operand();
        while (inner instanceof HirExpr.Narrow n) {
            inner = n.operand();
        }
        if (inner instanceof HirExpr.VarRead vr) {
            LocalSlot slot = ctx.locals.get(vr.var().id());
            if (slot != null && !slot.isCell() && !slot.type().isTriviallyDestructible()) {
                return new CppVal("std::move(" + slot.cppName() + ")", slot.type(), true);
            }
        }
        CppVal v = eval(ctx, m.operand());
        return new CppVal(v.expr(), v.type(), true);
    }

    private CppVal emitFreeze(EmitCtx ctx, HirExpr.Freeze f) {
        CppVal v = eval(ctx, f.operand());
        if (v.type() instanceof CppType.HeapRef hr
                && hr.borrow() == BorrowFlavor.NONE
                && !hr.copyableValue()
                && hr.cap() == Capability.MUT_UNIQUE) {
            CppType frozenT = hr.withCapAndBorrow(Capability.CONST_UNIQUE, BorrowFlavor.NONE);
            return new CppVal("babble::bb_freeze(std::move(" + v.expr() + "))", frozenT, true);
        }
        return v;
    }

    CppVal evalCoerced(EmitCtx ctx, HirExpr expr, CppType targetType) {
        CppVal v = eval(ctx, expr);
        return coerce(ctx, v, targetType, expr != null ? expr.meta().line() : 0);
    }

    CppVal evalReturnCoerced(EmitCtx ctx, HirExpr expr, CppType targetType) {
        CppVal v = eval(ctx, expr);
        if (targetType instanceof CppType.HeapRef dst && dst.isLoanPtr()) {
            if (v.type() instanceof CppType.HeapRef src
                    && src.structName().equals(dst.structName())) {
                if (src.isRawPointer()) {
                    return new CppVal(dst.cppName() + "::borrowed(" + v.expr() + ")", dst, true);
                }
                if (src.isLoanPtr()) {
                    return new CppVal("std::move(" + v.expr() + ")", dst, true);
                }
                if (src.isUniquePtr()) {
                    return new CppVal(
                            dst.cppName() + "::from_unique(std::move(" + v.expr() + "))",
                            dst,
                            true);
                }
                return new CppVal(
                        dst.cppName() + "::retain_shared((" + v.expr() + ").get())", dst, true);
            }
        }
        return coerce(ctx, v, targetType, expr != null ? expr.meta().line() : 0);
    }

    CppVal evalAsBool(EmitCtx ctx, HirExpr expr) {
        CppVal v = eval(ctx, expr);
        if (v.type() instanceof CppType.Scalar sc && sc.kind() == PrimitiveKind.BOOL) {
            return v;
        }
        return new CppVal(
                "babble::bb_truth(" + v.expr() + ")", new CppType.Scalar(PrimitiveKind.BOOL));
    }

    String boxToAnyExpr(EmitCtx ctx, CppVal val, int line) {
        return coercions.boxToAnyExpr(ctx, val, line);
    }

    CppVal coerce(EmitCtx ctx, CppVal val, CppType target, int line) {
        return coercions.coerce(ctx, val, target, line);
    }

    String emitSingleIsTargetTestExpr(CppVal val, LoweringTargets.IsTarget target) {
        return coercions.emitSingleIsTargetTestExpr(val, target);
    }

    String emitDescriptorTestExpr(
            EmitCtx ctx,
            CppVal val,
            String builtin,
            LoweringTargets.IsTarget target,
            List<LoweringTargets.IsTarget> intersectionTargets,
            String descriptor,
            int line) {
        return coercions.emitDescriptorTestExpr(
                ctx, val, builtin, target, intersectionTargets, descriptor, line);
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

    CppVal readVarOrCaptureValue(EmitCtx ctx, HirVar v, ExprMeta meta) {
        // 1. Capture-free local function alias read as a first-class value
        if (ctx.module.localFnAliasVars.containsKey(v.id())) {
            int fnId = ctx.module.localFnAliasVars.get(v.id());
            return fe.closures.emitFunctionRef(ctx, new HirExpr.FunctionRef(fnId, meta));
        }
        // 2. Closure environment capture (`_env->cap_*`)
        if (ctx.envExpr != null && ctx.function != null) {
            for (HirVar cv : ctx.function.hir().capturedVars()) {
                if (cv.id() == v.id()) {
                    CppType payload = fe.linker.objects.resolveVarPayloadType(ctx.module, cv);
                    String fName = CppClosureAndOverloadEmitter.envCaptureFieldName(cv);
                    if (cv.cell()) {
                        int site = fe.recordSite(ctx, meta);
                        return new CppVal(
                                ctx.envExpr
                                        + "->"
                                        + fName
                                        + "->get_checked("
                                        + CppNameMangler.formatCStringLiteral(v.name())
                                        + ", "
                                        + site
                                        + "u)",
                                payload);
                    }
                    return new CppVal(ctx.envExpr + "->" + fName, payload);
                }
            }
        }
        // 3. Class/method outer or internal hidden capture (`_self->cap_*` / `_self->hcap_*`)
        if (ctx.ownerClass != null && ctx.thisExpr != null && !ctx.locals.containsKey(v.id())) {
            CaptureFieldInfo cfi = ctx.ownerClass.captureByVarId.get(v.id());
            if (cfi != null) {
                if (cfi.isCell()) {
                    int site = fe.recordSite(ctx, meta);
                    return new CppVal(
                            ctx.thisExpr
                                    + "->"
                                    + cfi.cppName()
                                    + "->get_checked("
                                    + CppNameMangler.formatCStringLiteral(v.name())
                                    + ", "
                                    + site
                                    + "u)",
                            cfi.storageType());
                }
                return new CppVal(ctx.thisExpr + "->" + cfi.cppName(), cfi.storageType());
            }
        }
        // 3.2. Interface default method capture (`_if_env->cap_*`)
        if (ctx.ownerIface != null && !ctx.locals.containsKey(v.id())) {
            CaptureFieldInfo cfi = ctx.ownerIface.captureByVarId.get(v.id());
            if (cfi != null) {
                if (cfi.isCell()) {
                    int site = fe.recordSite(ctx, meta);
                    return new CppVal(
                            "_if_env->"
                                    + cfi.cppName()
                                    + "->get_checked("
                                    + CppNameMangler.formatCStringLiteral(v.name())
                                    + ", "
                                    + site
                                    + "u)",
                            cfi.storageType());
                }
                return new CppVal("_if_env->" + cfi.cppName(), cfi.storageType());
            }
        }
        // 3.5. Implicit `this` variable read inside instance/static context
        if (ctx.thisExpr != null
                && ctx.thisType != null
                && !ctx.locals.containsKey(v.id())
                && ("this".equals(v.name())
                        || v.kind() == org.babblelang.analysis.model.VariableKind.THIS)) {
            return new CppVal(ctx.thisExpr, ctx.thisType);
        }
        // 4. Local slot (plain or BabbleCell<T>)
        LocalSlot slot = fe.ensureLocal(ctx, v, CppTypes.fromMeta(meta, fe.linker.objects), true);
        if (slot.needsDefFlag() && !v.definitelyDefined()) {
            int site = fe.recordSite(ctx, meta);
            String msg = "Name used before definition: " + v.name();
            ctx.emitLine(
                    "if (!"
                            + slot.cppName()
                            + "_def) babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral(msg)
                            + ", "
                            + site
                            + "u);");
        }
        if (slot.isCell()) {
            if (!v.definitelyDefined()) {
                int site = fe.recordSite(ctx, meta);
                return new CppVal(
                        slot.cppName()
                                + "->get_checked("
                                + CppNameMangler.formatCStringLiteral(v.name())
                                + ", "
                                + site
                                + "u)",
                        slot.type());
            }
            return new CppVal(slot.cppName() + "->value", slot.type());
        }
        if (slot.borrowedAnyPtr()) {
            return new CppVal(
                    "babble::BabbleAny::retain(const_cast<babble::BabbleObj*>("
                            + slot.cppName()
                            + "))",
                    slot.type());
        }
        return new CppVal(slot.cppName(), slot.type());
    }

    void writeLocalSlot(EmitCtx ctx, LocalSlot slot, CppVal val, int line) {
        CppVal coerced = coerce(ctx, val, slot.type(), line);
        if (slot.isCell()) {
            ctx.emitLine(slot.cppName() + "->define(" + coerced.expr() + ");");
        } else {
            ctx.emitLine(slot.cppName() + " = " + coerced.expr() + ";");
        }
        if (slot.needsDefFlag()) {
            ctx.emitLine(slot.cppName() + "_def = true;");
        }
    }

    private void emitBorrowedAnyLocalWrite(EmitCtx ctx, LocalSlot slot, HirExpr rhsExpr) {
        CppSuperCallEmitter.emitBorrowedAnyLocalWrite(ctx, this, slot, rhsExpr);
    }

    private CppVal emitVarRead(EmitCtx ctx, HirExpr.VarRead vr) {
        return readVarOrCaptureValue(ctx, vr.var(), vr.meta());
    }

    private CppVal emitNameRead(EmitCtx ctx, HirExpr.NameRead nr) {
        for (int i = ctx.nsScopes.size() - 1; i >= 0; i--) {
            LocalSlot nsSlot = ctx.nsScopes.get(i).get(nr.name());
            if (nsSlot != null) {
                if (!nr.definitelyDefined() && nsSlot.needsDefFlag()) {
                    int site = fe.recordSite(ctx, nr.meta());
                    ctx.emitLine(
                            "if (!"
                                    + nsSlot.cppName()
                                    + "_def) babble::bb_throw_msg("
                                    + CppNameMangler.formatCStringLiteral(
                                            "Name used before definition: " + nr.name())
                                    + ", "
                                    + site
                                    + "u);");
                }
                return new CppVal(nsSlot.cppName(), nsSlot.type());
            }
        }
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
        if ("STDOUT".equals(nr.name())) {
            return new CppVal("babble::bb_host_stream_ref(false)", CppTypes.ANY_NON_NULL);
        }
        if ("STDERR".equals(nr.name())) {
            return new CppVal("babble::bb_host_stream_ref(true)", CppTypes.ANY_NON_NULL);
        }
        if (isFirstClassBuiltinFn(nr.name())) {
            return new CppVal(
                    "babble::bb_builtin_fn_ref("
                            + CppNameMangler.formatCStringLiteral(nr.name())
                            + ")",
                    CppTypes.ANY_NON_NULL);
        }
        int site = fe.recordSite(ctx, nr.meta());
        String msg = "No such name: " + nr.name();
        ctx.emitLine(
                "babble::bb_throw_msg("
                        + CppNameMangler.formatCStringLiteral(msg)
                        + ", "
                        + site
                        + "u);");
        CppType fallback = CppTypes.fromMeta(nr.meta(), fe.linker.objects);
        if (fallback instanceof CppType.UnitType || fallback instanceof CppType.Unsupported) {
            fallback = CppTypes.ANY;
        }
        return new CppVal(fallback.defaultInitExpr(), fallback);
    }

    private static boolean isFirstClassBuiltinFn(String name) {
        return switch (name) {
            case "byte",
                    "short",
                    "int",
                    "long",
                    "float",
                    "double",
                    "bool",
                    "char",
                    "string",
                    "exception",
                    "print",
                    "affiche",
                    "println",
                    "afficherc",
                    "same",
                    "classof",
                    "classed",
                    "move",
                    "freeze",
                    "discard",
                    "assert",
                    "suppose" ->
                    true;
            default -> false;
        };
    }

    void emitDefStmt(EmitCtx ctx, HirExpr.Def d) {
        // Class/interface member or static def inside class/interface body!
        if (d.target() != null && d.target().kind() == LoweringTargets.DefKind.REQUIRED) {
            return;
        }
        if (d.target() != null
                && d.target().kind() == LoweringTargets.DefKind.STATIC
                && ctx.ownerClass != null) {
            if (ctx.perEvalClassValExpr != null) {
                fe.objectRuntime.emitStaticMemberDef(
                        ctx,
                        "reinterpret_cast<"
                                + ctx.ownerClass.evalStructName
                                + "*>(&"
                                + ctx.perEvalClassValExpr
                                + "->hdr)->",
                        ctx.ownerClass.staticFieldGlobals,
                        ctx.ownerClass.staticFieldTypes,
                        d);
            } else {
                fe.objectRuntime.emitStaticMemberDef(
                        ctx, ctx.ownerClass.staticFieldGlobals, ctx.ownerClass.staticFieldTypes, d);
            }
            return;
        }
        if (d.target() != null
                && d.target().kind() == LoweringTargets.DefKind.STATIC
                && ctx.ownerIface != null) {
            if (ctx.perEvalClassValExpr != null) {
                fe.objectRuntime.emitStaticMemberDef(
                        ctx,
                        "reinterpret_cast<"
                                + ctx.ownerIface.evalStructName
                                + "*>(&"
                                + ctx.perEvalClassValExpr
                                + "->hdr)->",
                        ctx.ownerIface.staticFieldGlobals,
                        ctx.ownerIface.staticFieldTypes,
                        d);
            } else {
                fe.objectRuntime.emitStaticMemberDef(
                        ctx, ctx.ownerIface.staticFieldGlobals, ctx.ownerIface.staticFieldTypes, d);
            }
            return;
        }
        if (d.target() != null
                && d.target().kind() == LoweringTargets.DefKind.MEMBER
                && ctx.ownerClass != null
                && ctx.thisExpr != null) {
            FieldInfo fi = ctx.ownerClass.fieldByMemberIdx.get(d.target().index());
            if (fi != null && d.value() != null) {
                String sep = ctx.thisType instanceof CppType.PodRecord ? "." : "->";
                CppVal v = evalCoerced(ctx, d.value(), fi.type());
                ctx.emitLine(ctx.thisExpr + sep + fi.cppName() + " = " + v.expr() + ";");
                if (fi.needsDefFlag()) {
                    ctx.emitLine(ctx.thisExpr + sep + fi.cppName() + "_def = true;");
                }
                if (d.var() != null) {
                    CaptureFieldInfo hcap = ctx.ownerClass.captureByVarId.get(d.var().id());
                    if (hcap != null && !hcap.isOuter()) {
                        CppVal cv =
                                coerce(
                                        ctx,
                                        new CppVal(ctx.thisExpr + "->" + fi.cppName(), fi.type()),
                                        hcap.storageType(),
                                        d.meta().line());
                        if (hcap.isCell()) {
                            ctx.emitLine(
                                    ctx.thisExpr
                                            + "->"
                                            + hcap.cppName()
                                            + "->define("
                                            + cv.expr()
                                            + ");");
                        } else {
                            ctx.emitLine(
                                    ctx.thisExpr + "->" + hcap.cppName() + " = " + cv.expr() + ";");
                        }
                    }
                }
                return;
            }
        }

        if (d.var() != null) {
            if (ctx.module.localFnAliasVars.containsKey(d.var().id())
                    || ctx.module.localBuiltinAliasVars.containsKey(d.var().id())) {
                return;
            }
            // Hidden class-body local captured by a class method
            if (ctx.ownerClass != null
                    && ctx.thisExpr != null
                    && ctx.function == null
                    && ctx.ownerClass.captureByVarId.containsKey(d.var().id())) {
                CaptureFieldInfo hcap = ctx.ownerClass.captureByVarId.get(d.var().id());
                if (!hcap.isOuter() && d.value() != null) {
                    CppVal v = evalCoerced(ctx, d.value(), hcap.storageType());
                    if (hcap.isCell()) {
                        ctx.emitLine(
                                ctx.thisExpr
                                        + "->"
                                        + hcap.cppName()
                                        + "->define("
                                        + v.expr()
                                        + ");");
                    } else {
                        ctx.emitLine(ctx.thisExpr + "->" + hcap.cppName() + " = " + v.expr() + ";");
                    }
                    return;
                }
            }

            if (CppLocalScopeAnalyzer.tryEmitBlockScopedDefStmt(fe, ctx, d)) {
                return;
            }
            CppType declared =
                    d.value() != null
                            ? CppTypes.fromExpr(d.value(), fe.linker.objects.forModule(ctx.module))
                            : null;
            LocalSlot slot = fe.ensureLocal(ctx, d.var(), declared, true);
            if (d.value() != null) {
                if (slot.borrowedAnyPtr()) {
                    emitBorrowedAnyLocalWrite(ctx, slot, d.value());
                } else {
                    CppVal val = eval(ctx, d.value());
                    writeLocalSlot(ctx, slot, val, d.meta().line());
                }
            }
            return;
        }
        if (!ctx.nsScopes.isEmpty()) {
            var scope = ctx.nsScopes.get(ctx.nsScopes.size() - 1);
            LocalSlot nsSlot = scope.get(d.name());
            if (nsSlot == null) {
                String cName = ctx.nextTemp("ns_" + CppNameMangler.sanitize(d.name()) + "_");
                ctx.prologue
                        .append("    babble::BabbleAny ")
                        .append(cName)
                        .append(" = babble::BabbleAny();\n    bool ")
                        .append(cName)
                        .append("_def = false;\n");
                nsSlot = new LocalSlot(-1, cName, CppTypes.ANY, true, false);
                scope.put(d.name(), nsSlot);
            }
            if (d.value() != null) {
                CppVal val = evalCoerced(ctx, d.value(), nsSlot.type());
                ctx.emitLine(nsSlot.cppName() + " = " + val.expr() + ";");
            }
            ctx.emitLine(nsSlot.cppName() + "_def = true;");
            return;
        }
        GlobalEntry ge = ctx.module.globals.get(d.name());
        if (ge != null) {
            if (d.value() != null) {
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
            return readVarOrCaptureValue(ctx, d.var(), d.meta());
        }
        if (!ctx.nsScopes.isEmpty()) {
            var scope = ctx.nsScopes.get(ctx.nsScopes.size() - 1);
            LocalSlot nsSlot = scope.get(d.name());
            if (nsSlot != null) {
                return new CppVal(nsSlot.cppName(), nsSlot.type());
            }
        }
        GlobalEntry ge = ctx.module.globals.get(d.name());
        if (ge != null) {
            return new CppVal(ge.cppName(), ge.type());
        }
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    private CppVal emitVarAssign(EmitCtx ctx, HirExpr.VarAssign a) {
        int site = fe.recordSite(ctx, a.meta());
        String varNameLit = CppNameMangler.formatCStringLiteral(a.var().name());
        // Check closure env cell capture first!
        if (ctx.envExpr != null && ctx.function != null) {
            for (HirVar cv : ctx.function.hir().capturedVars()) {
                if (cv.id() == a.var().id() && cv.cell()) {
                    CppType payload = fe.linker.objects.resolveVarPayloadType(ctx.module, cv);
                    String cellPtr =
                            ctx.envExpr
                                    + "->"
                                    + CppClosureAndOverloadEmitter.envCaptureFieldName(cv);
                    String readExpr = cellPtr + "->get_checked(" + varNameLit + ", " + site + "u)";
                    CppVal rhs =
                            computeAssignValue(
                                    ctx,
                                    new CppVal(readExpr, payload),
                                    a.operator(),
                                    a.value(),
                                    a.meta());
                    CppVal coerced = coerce(ctx, rhs, payload, a.meta().line());
                    ctx.emitLine(
                            cellPtr
                                    + "->set_checked("
                                    + coerced.expr()
                                    + ", "
                                    + varNameLit
                                    + ", "
                                    + site
                                    + "u);");
                    return new CppVal(cellPtr + "->value", payload);
                }
            }
        }
        // Check class hidden/outer cell capture
        if (ctx.ownerClass != null
                && ctx.thisExpr != null
                && !ctx.locals.containsKey(a.var().id())) {
            CaptureFieldInfo cfi = ctx.ownerClass.captureByVarId.get(a.var().id());
            if (cfi != null && cfi.isCell()) {
                String cellPtr = ctx.thisExpr + "->" + cfi.cppName();
                String readExpr = cellPtr + "->get_checked(" + varNameLit + ", " + site + "u)";
                CppVal rhs =
                        computeAssignValue(
                                ctx,
                                new CppVal(readExpr, cfi.storageType()),
                                a.operator(),
                                a.value(),
                                a.meta());
                CppVal coerced = coerce(ctx, rhs, cfi.storageType(), a.meta().line());
                ctx.emitLine(
                        cellPtr
                                + "->set_checked("
                                + coerced.expr()
                                + ", "
                                + varNameLit
                                + ", "
                                + site
                                + "u);");
                return new CppVal(cellPtr + "->value", cfi.storageType());
            }
        }
        // Check interface default method outer cell capture (`_if_env->cap_*`)
        if (ctx.ownerIface != null && !ctx.locals.containsKey(a.var().id())) {
            CaptureFieldInfo cfi = ctx.ownerIface.captureByVarId.get(a.var().id());
            if (cfi != null && cfi.isCell()) {
                String cellPtr = "_if_env->" + cfi.cppName();
                String readExpr = cellPtr + "->get_checked(" + varNameLit + ", " + site + "u)";
                CppVal rhs =
                        computeAssignValue(
                                ctx,
                                new CppVal(readExpr, cfi.storageType()),
                                a.operator(),
                                a.value(),
                                a.meta());
                CppVal coerced = coerce(ctx, rhs, cfi.storageType(), a.meta().line());
                ctx.emitLine(
                        cellPtr
                                + "->set_checked("
                                + coerced.expr()
                                + ", "
                                + varNameLit
                                + ", "
                                + site
                                + "u);");
                return new CppVal(cellPtr + "->value", cfi.storageType());
            }
        }

        LocalSlot slot =
                fe.ensureLocal(ctx, a.var(), CppTypes.fromMeta(a.meta(), fe.linker.objects), true);
        if (slot.needsDefFlag() && !a.var().definitelyDefined()) {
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
        if (slot.isCell()) {
            String readExpr =
                    a.var().definitelyDefined()
                            ? slot.cppName() + "->value"
                            : slot.cppName() + "->get_checked(" + varNameLit + ", " + site + "u)";
            CppVal rhs =
                    computeAssignValue(
                            ctx,
                            new CppVal(readExpr, slot.type()),
                            a.operator(),
                            a.value(),
                            a.meta());
            CppVal coerced = coerce(ctx, rhs, slot.type(), a.meta().line());
            if (a.var().definitelyDefined()) {
                ctx.emitLine(slot.cppName() + "->value = " + coerced.expr() + ";");
            } else {
                ctx.emitLine(
                        slot.cppName()
                                + "->set_checked("
                                + coerced.expr()
                                + ", "
                                + varNameLit
                                + ", "
                                + site
                                + "u);");
            }
            return new CppVal(slot.cppName() + "->value", slot.type());
        }
        String curExpr = slot.cppName();
        CppVal rhs =
                computeAssignValue(
                        ctx, new CppVal(curExpr, slot.type()), a.operator(), a.value(), a.meta());
        writeLocalSlot(ctx, slot, rhs, a.meta().line());
        return new CppVal(curExpr, slot.type());
    }

    private CppVal emitNameAssign(EmitCtx ctx, HirExpr.NameAssign a) {
        for (int i = ctx.nsScopes.size() - 1; i >= 0; i--) {
            LocalSlot nsSlot = ctx.nsScopes.get(i).get(a.name());
            if (nsSlot != null) {
                int site = fe.recordSite(ctx, a.meta());
                ctx.emitLine(
                        "if (!"
                                + nsSlot.cppName()
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(
                                        "Name used before definition: " + a.name())
                                + ", "
                                + site
                                + "u);");
                CppVal rhs =
                        computeAssignValue(
                                ctx,
                                new CppVal(nsSlot.cppName(), nsSlot.type()),
                                a.operator(),
                                a.value(),
                                a.meta());
                CppVal coerced = coerce(ctx, rhs, nsSlot.type(), a.meta().line());
                ctx.emitLine(nsSlot.cppName() + " = " + coerced.expr() + ";");
                return new CppVal(nsSlot.cppName(), nsSlot.type());
            }
        }
        GlobalEntry ge = ctx.module.globals.get(a.name());
        if (ge == null) {
            int site = fe.recordSite(ctx, a.meta());
            ctx.emitLine(
                    "babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral("No such name: " + a.name())
                            + ", "
                            + site
                            + "u);");
            CppType fallback = CppTypes.fromMeta(a.meta(), fe.linker.objects);
            if (fallback instanceof CppType.UnitType || fallback instanceof CppType.Unsupported) {
                fallback = CppTypes.ANY;
            }
            return new CppVal(fallback.defaultInitExpr(), fallback);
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

    CppVal computeAssignValue(
            EmitCtx ctx, CppVal current, String operator, HirExpr valueExpr, ExprMeta meta) {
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
                    case "%" -> HirExpr.BinaryOp.MOD;
                    case "&" -> HirExpr.BinaryOp.BIT_AND;
                    case "|" -> HirExpr.BinaryOp.BIT_OR;
                    case "^" -> HirExpr.BinaryOp.BIT_XOR;
                    case "<<" -> HirExpr.BinaryOp.SHL;
                    case ">>" -> HirExpr.BinaryOp.SHR;
                    case ">>>" -> HirExpr.BinaryOp.USHR;
                    default -> null;
                };
        current = materializeForSeq(ctx, current);
        CppVal rhs = eval(ctx, valueExpr);
        if (binOp == null) {
            return rhs;
        }
        return ops.emitBinaryValues(ctx, binOp, current, rhs, meta);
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
                if (!g.target().definitelyInitialized()) {
                    int site = fe.recordSite(ctx, g.meta());
                    ctx.emitLine(
                            "if (!"
                                    + exp.cppName()
                                    + "_def) babble::bb_throw_msg("
                                    + CppNameMangler.formatCStringLiteral(
                                            "Member used before definition: " + g.target().name())
                                    + ", "
                                    + site
                                    + "u);");
                }
                return new CppVal(exp.cppName(), exp.type());
            }
        }
        // Dynamic ModuleVal fallback
        CppVal recv = eval(ctx, g.receiver());
        int site = fe.recordSite(ctx, g.meta());
        String rAny = boxToAnyExpr(ctx, recv, g.meta().line());
        String call =
                "babble::bb_dynamic_get_member(babble::bb_hdr_of("
                        + rAny
                        + "), "
                        + CppNameMangler.formatCStringLiteral(g.target().name())
                        + ", false, "
                        + site
                        + "u)";
        return coerce(
                ctx,
                new CppVal(call, CppTypes.ANY),
                CppTypes.fromMeta(g.meta(), fe.linker.objects),
                g.meta().line());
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

    CppVal evalPinnedForSeq(EmitCtx ctx, HirExpr expr) {
        CppVal v = eval(ctx, expr);
        if (isPinnedImmutableReadExpr(ctx, expr) && isPinnedArgExpr(v)) {
            return v;
        }
        return materializeForSeq(ctx, v);
    }

    static boolean isPinnedImmutableReadExpr(EmitCtx ctx, HirExpr expr) {
        HirExpr cur = expr;
        while (true) {
            if (cur instanceof HirExpr.Narrow n) cur = n.operand();
            else if (cur instanceof HirExpr.TypeApply t) cur = t.inner();
            else if (cur instanceof HirExpr.Literally l) cur = l.body();
            else if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr())
                cur = b.statements().get(0);
            else break;
        }
        if (cur instanceof HirExpr.VarRead vr && vr.var() != null) {
            if (vr.var().mutable() || vr.var().cell()) {
                return false;
            }
            LocalSlot slot = ctx.locals.get(vr.var().id());
            if (slot != null) {
                return slot.immutable();
            }
            return true;
        }
        return cur instanceof HirExpr.ThisRef;
    }

    boolean isPinnedArgExpr(CppVal v) {
        if (v.moved()) {
            return false;
        }
        String e = v.expr();
        return isPlainIdentifier(e) || e.startsWith("_env->cap_") || e.startsWith("_self->cap_");
    }

    CppVal materializeForSeq(EmitCtx ctx, CppVal v) {
        if (v.type() instanceof CppType.UnitType) {
            if (!"babble::Unit{}".equals(v.expr()) && !"babble::kNull".equals(v.expr())) {
                ctx.emitLine("(void)(" + v.expr() + ");");
            }
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        if (isImmutableLiteralExpr(v.expr())) {
            return v;
        }
        if (v.type() instanceof CppType.HeapRef hr
                && hr.isUniquePtr()
                && !v.moved()
                && isPlainIdentifier(v.expr())) {
            return v;
        }
        String tmp = ctx.nextTemp("seq");
        ctx.emitLine(v.type().cppName() + " " + tmp + " = " + v.expr() + ";");
        boolean moveOut =
                v.type() instanceof CppType.HeapRef hr && (hr.isUniquePtr() || hr.isLoanPtr());
        return new CppVal(moveOut ? "std::move(" + tmp + ")" : tmp, v.type(), moveOut);
    }

    static boolean isPlainIdentifier(String e) {
        if (e == null || e.isEmpty()) return false;
        for (int i = 0; i < e.length(); i++) {
            char c = e.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    static boolean isImmutableLiteralExpr(String e) {
        return "true".equals(e)
                || "false".equals(e)
                || "nullptr".equals(e)
                || "0".equals(e)
                || "1".equals(e)
                || "-1".equals(e)
                || "0.0".equals(e)
                || "babble::BabbleAny()".equals(e)
                || e.startsWith("babble::RcStr::immortal(");
    }

    static String inlineBoxExpr(CppVal v) {
        return CppOperatorEmitter.inlineBoxExpr(v);
    }

    String emitComparisonOp(HirExpr.BinaryOp op, CppVal lhs, CppVal rhs) {
        return ops.emitComparisonOp(op, lhs, rhs);
    }

    String emitEqualsExpr(CppVal a, CppVal b) {
        return ops.emitEqualsExpr(a, b);
    }

    String emitSameExpr(CppVal a, CppVal b) {
        return ops.emitSameExpr(a, b);
    }

    String emitIsNullExpr(CppVal v) {
        return ops.emitIsNullExpr(v);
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
        CppType resType = CppTypes.fromExpr(i, fe.linker.objects.forModule(ctx.module));
        return fe.hoistControlExpr(ctx, i, resType);
    }

    private CppVal emitNonNull(EmitCtx ctx, HirExpr.NonNull n) {
        CppVal op = eval(ctx, n.operand());
        if (op.type() instanceof CppType.Scalar || op.type() instanceof CppType.PodRecord) {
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
        if (op.type() instanceof CppType.OptPod optP) {
            return new CppVal(
                    "babble::bb_non_null("
                            + op.expr()
                            + ", "
                            + CppNameMangler.formatCStringLiteral(expected)
                            + ", "
                            + site
                            + "u)",
                    optP.pod());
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
        String tmp = ctx.nextTemp("nn");
        String initExpr =
                (op.type() instanceof CppType.HeapRef hr
                                && hr.isUniquePtr()
                                && !op.moved()
                                && !op.expr().endsWith(")")
                                && !op.expr().startsWith("std::move("))
                        ? "std::move(" + op.expr() + ")"
                        : op.expr();
        ctx.emitLine(op.type().cppName() + " " + tmp + " = " + initExpr + ";");
        CppVal lval = new CppVal(tmp, op.type());
        ctx.emitLine(
                "if ("
                        + emitIsNullExpr(lval)
                        + ") babble::bb_throw_msg("
                        + CppNameMangler.formatCStringLiteral(
                                "Type error: expected " + expected + ", got null")
                        + ", "
                        + site
                        + "u);");
        if (op.type() instanceof CppType.HeapRef hr && hr.babbleTypeId() != null) {
            ClassInfo ci = fe.linker.objects.classByTypeId(hr.babbleTypeId());
            if (ci != null && ci.isPodRecord) {
                return new CppVal(
                        tmp + "->to_pod()",
                        ci.instanceType(Capability.CONST_SHARED, BorrowFlavor.NONE, false));
            }
            return CppFunctionEmitter.rvalueTemp(tmp, hr.asNullable(false));
        }
        return CppFunctionEmitter.rvalueTemp(tmp, op.type());
    }
}
