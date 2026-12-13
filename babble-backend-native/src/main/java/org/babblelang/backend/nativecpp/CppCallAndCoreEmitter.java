package org.babblelang.backend.nativecpp;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.CoreRuntimeTypes;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.PortabilityChecker;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirParam;

/**
 * Emits restricted-C++17 function calls ({@code bcall<SiteId>} cold exception tracking, {@code
 * BABBLE_MUSTTAIL} / tail-loop lowering), portable core methods, and built-in intrinsics ({@code
 * BIP050-I1}, {@code BIP050-D4}).
 */
final class CppCallAndCoreEmitter {
    private final CppFunctionEmitter fe;

    CppCallAndCoreEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
    }

    CppVal emitDirectBabbleCall(EmitCtx ctx, HirExpr.DirectBabbleCall c) {
        FunctionEntry target = null;
        if (c.targetFunctionId() >= 0) {
            target = ctx.module.functions.get(c.targetFunctionId());
        } else if (c.externalTarget() != null) {
            target =
                    fe.linker.resolveExternalFunction(
                            ctx.module,
                            c.externalTarget().moduleKey(),
                            c.externalTarget().moduleName(),
                            c.externalTarget().exportName(),
                            c.externalTarget().targetFunctionId());
            // Ensure imported module is initialized before calling its exported function
            if (c.callee() != null) {
                fe.emitStmt(ctx, c.callee());
            }
        }
        if (target == null) {
            fe.linker.reportUnsupported(c.meta().line(), "unresolved direct function call");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        List<String> boundArgs = bindCallArgs(ctx, target, c.args(), c.binding(), c.meta().line());
        return emitFunctionInvocation(ctx, target, boundArgs, c.meta());
    }

    CppVal emitSelfRecurseCall(EmitCtx ctx, HirExpr.SelfRecurseCall c) {
        FunctionEntry target = ctx.function;
        if (target == null) {
            fe.linker.reportUnsupported(c.meta().line(), "recurse outside function");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        List<String> boundArgs = bindCallArgs(ctx, target, c.args(), c.binding(), c.meta().line());
        return emitFunctionInvocation(ctx, target, boundArgs, c.meta());
    }

    void emitSelfTailCall(EmitCtx ctx, HirExpr.SelfTailCall stc) {
        FunctionEntry target = ctx.function;
        if (target == null) {
            fe.linker.reportUnsupported(stc.meta().line(), "tail-call outside function");
            return;
        }
        List<HirExpr> argExprs = stc.args().stream().map(HirCallArg::value).toList();
        List<String> boundArgs =
                bindCallArgs(ctx, target, argExprs, stc.binding(), stc.meta().line());
        if (ctx.useMustTail) {
            // BIP050-D3 / BIP050-D4: constant-stack [[gnu::musttail]] with zero bcall wrapper
            ctx.emitLine(
                    "BABBLE_MUSTTAIL return "
                            + target.cppName()
                            + "("
                            + String.join(", ", boundArgs)
                            + ");");
            return;
        }
        // RAII-safe constant-stack tail-loop fallback: stage all next args before reassigning
        // params
        List<HirParam> params = target.hir().params();
        List<String> staged = new ArrayList<>(params.size());
        for (int i = 0; i < params.size(); i++) {
            CppType pt = target.paramTypes().get(i);
            String tmp = ctx.nextTemp("tc_arg");
            ctx.emitLine(pt.cppName() + " " + tmp + " = " + boundArgs.get(i) + ";");
            staged.add(tmp);
        }
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            if (p.var() != null) {
                LocalSlot slot = ctx.locals.get(p.var().id());
                if (slot != null) {
                    ctx.emitLine(slot.cppName() + " = std::move(" + staged.get(i) + ");");
                }
            }
        }
        ctx.emitLine("continue;");
    }

    private CppVal emitFunctionInvocation(
            EmitCtx ctx, FunctionEntry target, List<String> argExprs, ExprMeta callMeta) {
        // Evaluate arguments into temporaries before bcall so argument-throw sites aren't
        // misattributed to the callee's call site and evaluation order is strictly left-to-right!
        List<String> staged = new ArrayList<>(argExprs.size());
        for (int i = 0; i < argExprs.size(); i++) {
            CppType pt = target.paramTypes().get(i);
            String tmp = ctx.nextTemp("arg");
            ctx.emitLine(pt.cppName() + " " + tmp + " = " + argExprs.get(i) + ";");
            staged.add(tmp);
        }
        String rawCall = target.cppName() + "(" + String.join(", ", staged) + ")";
        if (target.nothrow()) {
            return new CppVal(rawCall, target.returnType());
        }
        int site = fe.recordSite(ctx, callMeta);
        String wrapped = "babble::bcall<" + site + "u>([&]() { return " + rawCall + "; })";
        return new CppVal(wrapped, target.returnType());
    }

    private List<String> bindCallArgs(
            EmitCtx ctx,
            FunctionEntry target,
            List<HirExpr> rawArgs,
            LoweringTargets.ArgumentBinding binding,
            int line) {
        List<HirParam> params = target.hir().params();
        List<CppVal> evaluated = new ArrayList<>(rawArgs.size());
        for (HirExpr a : rawArgs) {
            evaluated.add(fe.exprs.eval(ctx, a));
        }
        List<String> out = new ArrayList<>(params.size());
        for (int p = 0; p < params.size(); p++) {
            CppType pt = target.paramTypes().get(p);
            int argIdx =
                    binding != null && p < binding.paramToArg().length
                            ? binding.paramToArg()[p]
                            : (p < evaluated.size() ? p : -1);
            if (argIdx >= 0 && argIdx < evaluated.size()) {
                out.add(fe.exprs.coerce(ctx, evaluated.get(argIdx), pt, line).expr());
            } else if (params.get(p).defaultValue() != null) {
                out.add(fe.exprs.evalCoerced(ctx, params.get(p).defaultValue(), pt).expr());
            } else {
                out.add(pt.defaultInitExpr());
            }
        }
        return out;
    }

    private static HirExpr unwrapCallee(HirExpr e) {
        while (true) {
            if (e instanceof HirExpr.Narrow n) e = n.operand();
            else if (e instanceof HirExpr.Move m) e = m.operand();
            else if (e instanceof HirExpr.Freeze f) e = f.operand();
            else if (e instanceof HirExpr.TypeApply t) e = t.inner();
            else if (e instanceof HirExpr.Literally l) e = l.body();
            else if (e instanceof HirExpr.Block b && b.statements().size() == 1)
                e = b.statements().get(0);
            else return e;
        }
    }

    private static HirExpr unwrapTrivialBox(HirExpr e) {
        if (e instanceof HirExpr.Convert cv
                && !cv.isChecked()
                && cv.targetKind() == PrimitiveKind.NONE) {
            return cv.operand();
        }
        return e;
    }

    CppVal emitDynamicCall(EmitCtx ctx, HirExpr.DynamicCall c) {
        HirExpr callee = unwrapCallee(c.callee());
        // 1. Direct lambda/function-ref invocation `(fn (...) -> ...) (args)`
        if (callee instanceof HirExpr.FunctionRef fr) {
            FunctionEntry target = ctx.module.functions.get(fr.functionId());
            if (target != null) {
                List<HirExpr> rawArgs = c.args().stream().map(HirCallArg::value).toList();
                List<String> bound =
                        bindCallArgs(ctx, target, rawArgs, c.binding(), c.meta().line());
                return emitFunctionInvocation(ctx, target, bound, c.meta());
            }
        }
        // 1b. Call to a local alias of a known function or builtin (`def $callee = ...` from
        // inlining/CSE)
        if (callee instanceof HirExpr.VarRead vr) {
            if (ctx.module.localFnAliasVars.containsKey(vr.var().id())) {
                FunctionEntry target =
                        ctx.module.functions.get(ctx.module.localFnAliasVars.get(vr.var().id()));
                if (target != null) {
                    List<HirExpr> rawArgs = c.args().stream().map(HirCallArg::value).toList();
                    List<String> bound =
                            bindCallArgs(ctx, target, rawArgs, c.binding(), c.meta().line());
                    return emitFunctionInvocation(ctx, target, bound, c.meta());
                }
            }
            if (ctx.module.localBuiltinAliasVars.containsKey(vr.var().id())) {
                CppVal builtin =
                        emitBuiltinCall(
                                ctx,
                                ctx.module.localBuiltinAliasVars.get(vr.var().id()),
                                c.args(),
                                c.meta());
                if (builtin != null) {
                    return builtin;
                }
            }
        }
        // 1c. Call to a known top-level Babble function binding
        if (callee instanceof HirExpr.NameRead nr
                && ctx.module.topLevelFnBindings.containsKey(nr.name())) {
            FunctionEntry target =
                    ctx.module.functions.get(ctx.module.topLevelFnBindings.get(nr.name()));
            if (target != null) {
                List<HirExpr> rawArgs = c.args().stream().map(HirCallArg::value).toList();
                List<String> bound =
                        bindCallArgs(ctx, target, rawArgs, c.binding(), c.meta().line());
                return emitFunctionInvocation(ctx, target, bound, c.meta());
            }
        }
        // 2. Built-ins and static import("...")
        if (callee instanceof HirExpr.NameRead nr && !ctx.module.globals.containsKey(nr.name())) {
            String name = nr.name();
            if ("import".equals(name) || "importe".equals(name)) {
                Integer targetModIdx = fe.exprs.resolveStaticImportModule(ctx.module, c);
                if (targetModIdx != null) {
                    String initCall = fe.linker.modules.get(targetModIdx).initCppName + "()";
                    int site = fe.recordSite(ctx, c.meta());
                    ctx.emitLine("babble::bcall<" + site + "u>([&]() { " + initCall + "; });");
                    return new CppVal("babble::Unit{}", CppTypes.UNIT);
                }
            }
            CppVal builtin = emitBuiltinCall(ctx, name, c.args(), c.meta());
            if (builtin != null) {
                return builtin;
            }
        }
        // 3. Core exception constructor `exception("msg"[, cause])`
        if (callee instanceof HirExpr.CoreExceptionRef) {
            return emitExceptionConstruct(ctx, c.args().stream().map(HirCallArg::value).toList());
        }
        fe.linker.reportUnsupported(
                c.meta().line(), "dynamic/closure call on " + callee + " (BIP050-P2)");
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    private CppVal emitBuiltinCall(EmitCtx ctx, String name, List<HirCallArg> args, ExprMeta meta) {
        return switch (name) {
            case "print", "affiche" -> {
                List<String> exprs = new ArrayList<>(args.size());
                for (HirCallArg a : args) {
                    exprs.add(fe.exprs.eval(ctx, a.value()).expr());
                }
                yield new CppVal(
                        "babble::bb_print(" + String.join(", ", exprs) + ")", CppTypes.UNIT);
            }
            case "println", "afficherc" -> {
                List<String> exprs = new ArrayList<>(args.size());
                for (HirCallArg a : args) {
                    exprs.add(fe.exprs.eval(ctx, a.value()).expr());
                }
                yield new CppVal(
                        "babble::bb_println(" + String.join(", ", exprs) + ")", CppTypes.UNIT);
            }
            case "assert", "suppose" -> {
                int site = fe.recordSite(ctx, meta);
                if (args.isEmpty()) {
                    yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                }
                CppVal cond = fe.exprs.evalAsBool(ctx, args.get(0).value());
                if (args.size() >= 2) {
                    CppVal det = fe.exprs.eval(ctx, args.get(1).value());
                    yield new CppVal(
                            "babble::bb_assert("
                                    + cond.expr()
                                    + ", babble::bb_to_str("
                                    + det.expr()
                                    + "), "
                                    + site
                                    + "u)",
                            CppTypes.UNIT);
                }
                yield new CppVal(
                        "babble::bb_assert(" + cond.expr() + ", " + site + "u)", CppTypes.UNIT);
            }
            case "same" -> {
                if (args.size() != 2) {
                    yield new CppVal("false", new CppType.Scalar(PrimitiveKind.BOOL));
                }
                CppVal a = fe.exprs.eval(ctx, unwrapTrivialBox(args.get(0).value()));
                CppVal b = fe.exprs.eval(ctx, unwrapTrivialBox(args.get(1).value()));
                yield new CppVal(
                        fe.exprs.emitSameExpr(a, b), new CppType.Scalar(PrimitiveKind.BOOL));
            }
            case "string" -> {
                if (args.isEmpty()) {
                    yield new CppVal(fe.linker.internStringExpr(""), CppTypes.STR);
                }
                CppVal v = fe.exprs.eval(ctx, args.get(0).value());
                yield new CppVal("babble::bb_to_str(" + v.expr() + ")", CppTypes.STR);
            }
            case "exception" ->
                    emitExceptionConstruct(ctx, args.stream().map(HirCallArg::value).toList());
            default -> null;
        };
    }

    private CppVal emitExceptionConstruct(EmitCtx ctx, List<HirExpr> args) {
        if (args.isEmpty()) {
            return new CppVal("babble::RcExc::create(babble::RcStr())", CppTypes.EXC);
        }
        CppVal msg = fe.exprs.eval(ctx, args.get(0));
        String msgStr =
                msg.type() instanceof CppType.Str
                        ? msg.expr()
                        : (msg.type() instanceof CppType.UnitType
                                ? "babble::RcStr()"
                                : "babble::bb_to_str(" + msg.expr() + ")");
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
        if (CoreRuntimeTypes.isException(decl)) {
            return emitExceptionConstruct(ctx, c.args());
        }
        fe.linker.reportUnsupported(c.meta().line(), decl.getName());
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    CppVal emitCoreMethodCall(EmitCtx ctx, HirExpr.CoreMethodCall c) {
        return emitPortableMethod(
                ctx, c.coreKind(), c.memberName(), c.receiver(), c.args(), c.meta());
    }

    CppVal emitJavaMethodCall(EmitCtx ctx, HirExpr.JavaMethodCall c) {
        Method m = c.target().method();
        Class<?> owner = m.getDeclaringClass();
        String name = m.getName();
        // Double.compare / Float.compare total order (BIP061-I5 / BIP050-P1)
        if (owner == Double.class && "compare".equals(name) && c.args().size() == 2) {
            CppVal a =
                    fe.exprs.evalCoerced(
                            ctx, c.args().get(0), new CppType.Scalar(PrimitiveKind.DOUBLE));
            CppVal b =
                    fe.exprs.evalCoerced(
                            ctx, c.args().get(1), new CppType.Scalar(PrimitiveKind.DOUBLE));
            return new CppVal(
                    "babble::bb_f64_total_cmp(" + a.expr() + ", " + b.expr() + ")",
                    new CppType.Scalar(PrimitiveKind.INT));
        }
        if (owner == Float.class && "compare".equals(name) && c.args().size() == 2) {
            CppVal a =
                    fe.exprs.evalCoerced(
                            ctx, c.args().get(0), new CppType.Scalar(PrimitiveKind.FLOAT));
            CppVal b =
                    fe.exprs.evalCoerced(
                            ctx, c.args().get(1), new CppType.Scalar(PrimitiveKind.FLOAT));
            return new CppVal(
                    "babble::bb_f32_total_cmp(" + a.expr() + ", " + b.expr() + ")",
                    new CppType.Scalar(PrimitiveKind.INT));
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
                CppVal recv = fe.exprs.evalCoerced(ctx, receiver, CppTypes.STR_NULLABLE);
                return switch (name) {
                    case "length" ->
                            new CppVal(
                                    "babble::bb_str_length(" + recv.expr() + ", " + site + "u)",
                                    new CppType.Scalar(PrimitiveKind.INT));
                    case "isEmpty" ->
                            new CppVal(
                                    "babble::bb_str_is_empty(" + recv.expr() + ", " + site + "u)",
                                    new CppType.Scalar(PrimitiveKind.BOOL));
                    case "charAt" -> {
                        CppVal idx =
                                fe.exprs.evalCoerced(
                                        ctx, args.get(0), new CppType.Scalar(PrimitiveKind.INT));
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
                                fe.exprs.evalCoerced(
                                        ctx, args.get(0), new CppType.Scalar(PrimitiveKind.INT));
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
                        CppVal e =
                                fe.exprs.evalCoerced(
                                        ctx, args.get(1), new CppType.Scalar(PrimitiveKind.INT));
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
                                    "babble::bb_str_hash_code(" + recv.expr() + ", " + site + "u)",
                                    new CppType.Scalar(PrimitiveKind.INT));
                    case "startsWith" -> {
                        CppVal p = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                        yield new CppVal(
                                "babble::bb_str_starts_with("
                                        + recv.expr()
                                        + ", "
                                        + p.expr()
                                        + ", "
                                        + site
                                        + "u)",
                                new CppType.Scalar(PrimitiveKind.BOOL));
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
                                new CppType.Scalar(PrimitiveKind.BOOL));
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
                                new CppType.Scalar(PrimitiveKind.BOOL));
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
                                new CppType.Scalar(PrimitiveKind.INT));
                    }
                    case "concat" -> {
                        CppVal o = fe.exprs.evalCoerced(ctx, args.get(0), CppTypes.STR_NULLABLE);
                        yield new CppVal(
                                "babble::bb_concat(" + recv.expr() + ", " + o.expr() + ")",
                                CppTypes.STR);
                    }
                    case "equals" -> {
                        CppVal o = fe.exprs.eval(ctx, args.get(0));
                        yield new CppVal(
                                fe.exprs.emitEqualsExpr(recv, o),
                                new CppType.Scalar(PrimitiveKind.BOOL));
                    }
                    case "toString" -> recv;
                    default -> {
                        fe.linker.reportUnsupported(meta.line(), "String." + name + " (BIP050-P3)");
                        yield new CppVal("babble::RcStr()", CppTypes.STR);
                    }
                };
            }
            case "exception" -> {
                CppVal recv = fe.exprs.evalCoerced(ctx, receiver, new CppType.Exc(true));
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
                    default -> {
                        fe.linker.reportUnsupported(meta.line(), "exception." + name);
                        yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                    }
                };
            }
            case "math" -> {
                CppType resT =
                        meta.kind() != PrimitiveKind.NONE
                                ? new CppType.Scalar(meta.kind())
                                : new CppType.Scalar(PrimitiveKind.DOUBLE);
                if (args.size() == 1) {
                    CppVal a = fe.exprs.eval(ctx, args.get(0));
                    return switch (name) {
                        case "sqrt" -> new CppVal("std::sqrt(" + a.expr() + ")", resT);
                        case "floor" -> new CppVal("std::floor(" + a.expr() + ")", resT);
                        case "ceil" -> new CppVal("std::ceil(" + a.expr() + ")", resT);
                        case "rint" -> new CppVal("std::rint(" + a.expr() + ")", resT);
                        case "abs" -> new CppVal("std::abs(" + a.expr() + ")", resT);
                        default -> {
                            fe.linker.reportUnsupported(meta.line(), "Math." + name);
                            yield new CppVal(resT.defaultInitExpr(), resT);
                        }
                    };
                }
                if (args.size() == 2) {
                    CppVal a = fe.exprs.evalCoerced(ctx, args.get(0), resT);
                    CppVal b = fe.exprs.evalCoerced(ctx, args.get(1), resT);
                    return switch (name) {
                        case "min" ->
                                new CppVal(
                                        "(" + a.expr() + " < " + b.expr() + " ? " + a.expr() + " : "
                                                + b.expr() + ")",
                                        resT);
                        case "max" ->
                                new CppVal(
                                        "(" + a.expr() + " > " + b.expr() + " ? " + a.expr() + " : "
                                                + b.expr() + ")",
                                        resT);
                        case "copySign" ->
                                new CppVal(
                                        "std::copysign(" + a.expr() + ", " + b.expr() + ")", resT);
                        default -> {
                            fe.linker.reportUnsupported(meta.line(), "Math." + name);
                            yield new CppVal(resT.defaultInitExpr(), resT);
                        }
                    };
                }
            }
            case "int_bits" -> {
                CppVal a =
                        fe.exprs.evalCoerced(
                                ctx, args.get(0), new CppType.Scalar(PrimitiveKind.INT));
                CppType intT = new CppType.Scalar(PrimitiveKind.INT);
                return switch (name) {
                    case "numberOfLeadingZeros" ->
                            new CppVal("babble::bb_clz32(" + a.expr() + ")", intT);
                    case "numberOfTrailingZeros" ->
                            new CppVal("babble::bb_ctz32(" + a.expr() + ")", intT);
                    case "bitCount" -> new CppVal("babble::bb_popcnt32(" + a.expr() + ")", intT);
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
                        CppVal b = fe.exprs.evalCoerced(ctx, args.get(1), intT);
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
                        fe.exprs.evalCoerced(
                                ctx, args.get(0), new CppType.Scalar(PrimitiveKind.LONG));
                CppType intT = new CppType.Scalar(PrimitiveKind.INT);
                CppType longT = new CppType.Scalar(PrimitiveKind.LONG);
                return switch (name) {
                    case "numberOfLeadingZeros" ->
                            new CppVal("babble::bb_clz64(" + a.expr() + ")", intT);
                    case "numberOfTrailingZeros" ->
                            new CppVal("babble::bb_ctz64(" + a.expr() + ")", intT);
                    case "bitCount" -> new CppVal("babble::bb_popcnt64(" + a.expr() + ")", intT);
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
                        CppVal b = fe.exprs.evalCoerced(ctx, args.get(1), longT);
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
            default -> {}
        }
        fe.linker.reportUnsupported(meta.line(), kind + "." + name + " (BIP050-P2)");
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }
}
