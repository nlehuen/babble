package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.CoreRuntimeTypes;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

/**
 * Emits restricted-C++17 direct & dynamic calls ({@code bcall<SiteId>} cold exception tracking,
 * {@code BABBLE_MUSTTAIL} / tail-loop lowering, zero-alloc stack closure environments, optional
 * parameter masks, variadic rest & tuple-pack binding), built-ins, and portable core methods
 * ({@code BIP050-I1}, {@code BIP050-I2}).
 */
final class CppCallAndCoreEmitter {
    record BoundCall(List<String> args, long optMask) {
        String optMaskLiteral() {
            return "0x" + Long.toUnsignedString(optMask, 16) + "ULL";
        }
    }

    private final CppFunctionEmitter fe;
    private final CppPortableCoreMethodEmitter coreMethods;

    CppCallAndCoreEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
        this.coreMethods = new CppPortableCoreMethodEmitter(fe);
    }

    CppVal emitDirectBabbleCall(EmitCtx ctx, HirExpr.DirectBabbleCall c) {
        FunctionEntry target = null;
        if (c.targetFunctionId() >= 0) {
            target = ctx.module.functions.get(c.targetFunctionId());
        } else if (c.externalTarget() != null) {
            target = fe.linker.resolveExternalStaticOrTopFunction(ctx.module, c.externalTarget());
            if (c.callee() != null) {
                fe.emitStmt(ctx, c.callee());
            }
        }
        if (target == null) {
            if (c.callee() != null) {
                List<HirCallArg> callArgs =
                        c.args().stream().map(a -> new HirCallArg(null, a, false)).toList();
                return emitDynamicCall(
                        ctx,
                        new HirExpr.DynamicCall(
                                c.callee(), callArgs, c.binding(), null, null, c.meta()));
            }
            fe.linker.reportUnsupported(c.meta().line(), "unresolved direct function call");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        BoundCall bound =
                bindArgsWithRestAndOptMask(
                        ctx,
                        target.hir().params(),
                        target.paramTypes(),
                        target.hir().effectiveRestIndex(),
                        target.hir().packRestIndex() >= 0,
                        target.hasOptMask(),
                        c.args(),
                        c.binding(),
                        c.meta().line());
        return emitFunctionInvocation(ctx, target, bound, c.meta());
    }

    CppVal emitSelfRecurseCall(EmitCtx ctx, HirExpr.SelfRecurseCall c) {
        FunctionEntry target = ctx.function;
        if (target == null) {
            fe.linker.reportUnsupported(c.meta().line(), "recurse outside function");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        BoundCall bound =
                bindArgsWithRestAndOptMask(
                        ctx,
                        target.hir().params(),
                        target.paramTypes(),
                        target.hir().effectiveRestIndex(),
                        target.hir().packRestIndex() >= 0,
                        target.hasOptMask(),
                        c.args(),
                        c.binding(),
                        c.meta().line());
        List<String> prefix = new ArrayList<>();
        if (target.hir().ownerClassId() >= 0 || target.hir().isInterfaceDefault()) {
            prefix.add("_self");
        }
        if (target.hasEnv()) {
            prefix.add("_env");
        }
        return emitMethodOrFnCallWithPrefix(ctx, target, prefix, bound, c.meta());
    }

    void emitSelfTailCall(EmitCtx ctx, HirExpr.SelfTailCall stc) {
        FunctionEntry target = ctx.function;
        if (target == null) {
            fe.linker.reportUnsupported(stc.meta().line(), "tail-call outside function");
            return;
        }
        List<HirExpr> argExprs = stc.args().stream().map(HirCallArg::value).toList();
        BoundCall bound =
                bindArgsWithRestAndOptMask(
                        ctx,
                        target.hir().params(),
                        target.paramTypes(),
                        target.hir().effectiveRestIndex(),
                        target.hir().packRestIndex() >= 0,
                        target.hasOptMask(),
                        argExprs,
                        stc.binding(),
                        stc.meta().line());
        if (ctx.useMustTail) {
            List<String> allArgs = new ArrayList<>();
            if (target.hir().ownerClassId() >= 0 || target.hir().isInterfaceDefault()) {
                allArgs.add("_self");
            }
            allArgs.addAll(bound.args());
            if (target.hasOptMask()) {
                allArgs.add(bound.optMaskLiteral());
            }
            ctx.emitLine(
                    "BABBLE_MUSTTAIL return "
                            + target.cppName()
                            + "("
                            + String.join(", ", allArgs)
                            + ");");
            return;
        }
        List<HirParam> params = target.hir().params();
        List<String> staged = new ArrayList<>(params.size());
        for (int i = 0; i < params.size(); i++) {
            CppType pt = target.paramTypes().get(i);
            String tmp = ctx.nextTemp("tc_arg");
            ctx.emitLine(pt.cppName() + " " + tmp + " = " + bound.args().get(i) + ";");
            staged.add(tmp);
        }
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            if (p.var() != null) {
                LocalSlot slot = ctx.locals.get(p.var().id());
                if (slot != null) {
                    if (slot.isCell()) {
                        CppVal cv =
                                fe.exprs.coerce(
                                        ctx,
                                        new CppVal(staged.get(i), target.paramTypes().get(i)),
                                        slot.type(),
                                        stc.meta().line());
                        ctx.emitLine(
                                slot.cppName()
                                        + " = babble::BabbleCell<"
                                        + slot.type().cppName()
                                        + ">::create("
                                        + cv.expr()
                                        + ");");
                    } else if (slot.type().isTriviallyDestructible()) {
                        ctx.emitLine(slot.cppName() + " = " + staged.get(i) + ";");
                    } else {
                        ctx.emitLine(slot.cppName() + " = std::move(" + staged.get(i) + ");");
                    }
                }
            }
        }
        if (target.hasOptMask()) {
            for (int i = 0; i < params.size(); i++) {
                HirParam p = params.get(i);
                if (p.defaultValue() != null
                        && p.var() != null
                        && (bound.optMask() & (1L << i)) != 0L) {
                    LocalSlot slot = ctx.locals.get(p.var().id());
                    CppVal dv = fe.exprs.eval(ctx, p.defaultValue());
                    fe.exprs.writeLocalSlot(ctx, slot, dv, p.line());
                }
            }
        }
        ctx.emitLine("continue;");
    }

    CppVal emitFunctionInvocation(
            EmitCtx ctx, FunctionEntry target, BoundCall bound, ExprMeta callMeta) {
        List<String> prefix = new ArrayList<>();
        if (target.hasEnv()) {
            if (ctx.function != null
                    && ctx.function.fnId() == target.fnId()
                    && ctx.envExpr != null) {
                prefix.add(ctx.envExpr);
            } else {
                // Zero-heap-allocation stack closure environment for direct local calls!
                String envName = CppClosureAndOverloadEmitter.envStructName(target);
                String stackEnv = ctx.nextTemp("senv");
                ctx.emitLine(envName + " " + stackEnv + "{};");
                for (HirVar cv : target.hir().capturedVars()) {
                    CppType payload = fe.linker.objects.resolveVarPayloadType(ctx.module, cv);
                    String fName = CppClosureAndOverloadEmitter.envCaptureFieldName(cv);
                    if (cv.cell()) {
                        ctx.emitLine(
                                stackEnv
                                        + "."
                                        + fName
                                        + " = "
                                        + fe.closures.readCurrentCellHandleExpr(ctx, cv, payload)
                                        + ";");
                    } else {
                        CppVal v = fe.exprs.readVarOrCaptureValue(ctx, cv, callMeta);
                        ctx.emitLine(
                                stackEnv
                                        + "."
                                        + fName
                                        + " = "
                                        + fe.exprs.coerce(ctx, v, payload, callMeta.line()).expr()
                                        + ";");
                    }
                }
                prefix.add("&" + stackEnv);
            }
        }
        return emitMethodOrFnCallWithPrefix(ctx, target, prefix, bound, callMeta);
    }

    CppVal emitMethodOrFnCallWithPrefix(
            EmitCtx ctx,
            FunctionEntry target,
            List<String> prefixArgs,
            BoundCall bound,
            ExprMeta callMeta) {
        List<String> callArgs = new ArrayList<>(prefixArgs);
        callArgs.addAll(bound.args());
        if (target.hasOptMask()) {
            callArgs.add(bound.optMaskLiteral());
        }
        String rawCall = target.cppName() + "(" + String.join(", ", callArgs) + ")";
        if (target.nothrow()) {
            return new CppVal(rawCall, target.returnType(), true);
        }
        int site = fe.recordSite(ctx, callMeta);
        String wrapped = "babble::bcall<" + site + "u>([&]() { return " + rawCall + "; })";
        return new CppVal(wrapped, target.returnType(), true);
    }

    BoundCall bindArgsWithOptMask(
            EmitCtx ctx,
            List<HirParam> params,
            List<CppType> paramTypes,
            boolean hasOptMask,
            List<HirExpr> rawArgs,
            LoweringTargets.ArgumentBinding binding,
            int line) {
        int restIdx = binding != null ? binding.restParam() : -1;
        boolean isPackRest = binding != null && binding.isPackRest();
        return bindArgsWithRestAndOptMask(
                ctx, params, paramTypes, restIdx, isPackRest, hasOptMask, rawArgs, binding, line);
    }

    BoundCall bindArgsWithRestAndOptMask(
            EmitCtx ctx,
            List<HirParam> params,
            List<CppType> paramTypes,
            int restIdx,
            boolean isPackRest,
            boolean hasOptMask,
            List<HirExpr> rawArgs,
            LoweringTargets.ArgumentBinding binding,
            int line) {
        List<CppVal> evaluated = new ArrayList<>(rawArgs.size());
        for (HirExpr a : rawArgs) {
            evaluated.add(fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, a)));
        }
        return bindEvaluatedArgsWithOptMask(
                ctx, params, paramTypes, restIdx, isPackRest, hasOptMask, evaluated, binding, line);
    }

    BoundCall bindEvaluatedArgsWithOptMask(
            EmitCtx ctx,
            List<HirParam> params,
            List<CppType> paramTypes,
            int restIdx,
            boolean isPackRest,
            boolean hasOptMask,
            List<CppVal> evaluated,
            LoweringTargets.ArgumentBinding binding,
            int line) {
        List<String> out = new ArrayList<>(params.size());
        long missingMask = 0L;
        int site =
                fe.linker.siteTable.recordDirect(
                        ctx.module.input.displayName(), ctx.frameSymbol, line);

        for (int p = 0; p < params.size(); p++) {
            CppType pt = paramTypes.get(p);
            if (p == restIdx) {
                int[] restArgIndices = binding != null ? binding.restArgs() : null;
                boolean[] restSpreads = binding != null ? binding.restArgIsSpread() : null;
                String vecVar = ctx.nextTemp("ra_v");
                ctx.emitLine("std::vector<babble::BabbleAny> " + vecVar + ";");
                if (restArgIndices != null) {
                    for (int k = 0; k < restArgIndices.length; k++) {
                        int ai = restArgIndices[k];
                        if (ai < 0 || ai >= evaluated.size()) continue;
                        String boxed = fe.exprs.boxToAnyExpr(ctx, evaluated.get(ai), line);
                        boolean isSp =
                                restSpreads != null && k < restSpreads.length && restSpreads[k];
                        if (isSp) {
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
                } else {
                    for (int ai = p; ai < evaluated.size(); ai++) {
                        String boxed = fe.exprs.boxToAnyExpr(ctx, evaluated.get(ai), line);
                        ctx.emitLine(vecVar + ".push_back(" + boxed + ");");
                    }
                }
                CppType holderT =
                        (pt instanceof CppType.HeapRef hr && hr.isRawPointer())
                                ? hr.withCapAndBorrow(
                                        hr.cap().isConst()
                                                ? Capability.CONST_SHARED
                                                : Capability.MUT_SHARED,
                                        BorrowFlavor.NONE)
                                : pt;
                String built =
                        buildRestContainerFromVectorExpr(ctx, vecVar, holderT, isPackRest, line);
                String tmp = ctx.nextTemp("arg");
                ctx.emitLine(holderT.cppName() + " " + tmp + " = " + built + ";");
                out.add(holderT.equals(pt) ? moveIfUnique(tmp, pt) : tmp + ".get()");
                continue;
            }

            int argIdx =
                    binding != null && p < binding.paramToArg().length
                            ? binding.paramToArg()[p]
                            : (p < evaluated.size() ? p : -1);
            if (argIdx >= 0 && argIdx < evaluated.size()) {
                CppVal src = evaluated.get(argIdx);
                // Keep owning temporaries alive in a local before taking a raw borrow pointer!
                if (pt instanceof CppType.HeapRef hr
                        && hr.isRawPointer()
                        && !(src.type() instanceof CppType.HeapRef sHr && sHr.isRawPointer())
                        && !(src.type() instanceof CppType.UnitType)) {
                    String hold = ctx.nextTemp("bh");
                    if (src.type() instanceof CppType.HeapRef sHr
                            && sHr.structName().equals(hr.structName())) {
                        if (sHr.isUniquePtr() && !src.moved() && !src.expr().endsWith(")")) {
                            // Local unique_ptr slot is already alive across the call!
                            out.add(
                                    hr.cap().isConst()
                                            ? "(" + src.expr() + ").get()"
                                            : "const_cast<"
                                                    + hr.structName()
                                                    + "*>(("
                                                    + src.expr()
                                                    + ").get())");
                            continue;
                        }
                        ctx.emitLine(src.type().cppName() + " " + hold + " = " + src.expr() + ";");
                        out.add(
                                hr.cap().isConst()
                                        ? hold + ".get()"
                                        : "const_cast<"
                                                + hr.structName()
                                                + "*>("
                                                + hold
                                                + ".get())");
                        continue;
                    }
                    CppType holdT =
                            hr.withCapAndBorrow(
                                    hr.cap().isConst()
                                            ? Capability.CONST_SHARED
                                            : Capability.MUT_SHARED,
                                    BorrowFlavor.NONE);
                    CppVal hv = fe.exprs.coerce(ctx, src, holdT, line);
                    ctx.emitLine(holdT.cppName() + " " + hold + " = " + hv.expr() + ";");
                    out.add(
                            hr.cap().isConst()
                                    ? hold + ".get()"
                                    : "const_cast<" + hr.structName() + "*>(" + hold + ".get())");
                    continue;
                }
                CppVal cv = fe.exprs.coerce(ctx, src, pt, line);
                String tmp = ctx.nextTemp("arg");
                ctx.emitLine(pt.cppName() + " " + tmp + " = " + cv.expr() + ";");
                out.add(moveIfUnique(tmp, pt));
            } else if (hasOptMask) {
                missingMask |= (1L << p);
                out.add(pt.defaultInitExpr());
            } else if (params.get(p).defaultValue() != null) {
                CppVal dv = fe.exprs.evalCoerced(ctx, params.get(p).defaultValue(), pt);
                String tmp = ctx.nextTemp("arg");
                ctx.emitLine(pt.cppName() + " " + tmp + " = " + dv.expr() + ";");
                out.add(moveIfUnique(tmp, pt));
            } else {
                out.add(pt.defaultInitExpr());
            }
        }
        return new BoundCall(out, missingMask);
    }

    private static String moveIfUnique(String localTmp, CppType pt) {
        if (pt instanceof CppType.HeapRef hr && (hr.isUniquePtr() || hr.isLoanPtr())) {
            return "std::move(" + localTmp + ")";
        }
        return localTmp;
    }

    String buildRestContainerFromVectorExpr(
            EmitCtx ctx, String vecVar, CppType targetType, boolean isPackRest, int line) {
        int site =
                fe.linker.siteTable.recordDirect(
                        ctx.module.input.displayName(), ctx.frameSymbol, line);
        if (isPackRest
                || (targetType instanceof CppType.HeapRef hr
                        && "babble::BabbleTuple".equals(hr.structName()))) {
            CppVal tup =
                    new CppVal(
                            "babble::BabbleTuple::create("
                                    + vecVar
                                    + ".data(), static_cast<int32_t>("
                                    + vecVar
                                    + ".size()))",
                            CppType.HeapRef.coreObj(
                                    20,
                                    "babble::BabbleTuple",
                                    Capability.CONST_SHARED,
                                    BorrowFlavor.NONE,
                                    false,
                                    true,
                                    true),
                            true);
            return fe.exprs.coerce(ctx, tup, targetType, line).expr();
        }
        String lTmp = ctx.nextTemp("rlst");
        ctx.emitLine("auto " + lTmp + " = babble::BabbleList::create(0);");
        ctx.emitLine(lTmp + "->elems = std::move(" + vecVar + ");");
        if (targetType instanceof CppType.HeapRef hr
                && (hr.arrayElemKind().isPrimitive()
                        || hr.podArrayElem() != null
                        || "babble::BabbleRefArray".equals(hr.structName()))) {
            return fe.members
                    .buildArrayFromIterableAnyExpr(
                            ctx, "babble::BabbleAny(std::move(" + lTmp + "))", hr, site, line)
                    .expr();
        }
        CppVal lstVal =
                new CppVal(
                        "std::move(" + lTmp + ")",
                        CppType.HeapRef.coreObj(
                                22,
                                "babble::BabbleList",
                                Capability.MUT_UNIQUE,
                                BorrowFlavor.NONE,
                                false,
                                false,
                                false),
                        true);
        return fe.exprs.coerce(ctx, lstVal, targetType, line).expr();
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
        // 1. Direct lambda/function-ref or inline class-expr invocation
        if (callee instanceof HirExpr.FunctionRef fr && !hasSpreadsInCallArgs(c.args())) {
            FunctionEntry target = ctx.module.functions.get(fr.functionId());
            if (target != null) {
                List<HirExpr> rawArgs = c.args().stream().map(HirCallArg::value).toList();
                BoundCall bound =
                        bindArgsWithRestAndOptMask(
                                ctx,
                                target.hir().params(),
                                target.paramTypes(),
                                target.hir().effectiveRestIndex(),
                                target.hir().packRestIndex() >= 0,
                                target.hasOptMask(),
                                rawArgs,
                                c.binding(),
                                c.meta().line());
                return emitFunctionInvocation(ctx, target, bound, c.meta());
            }
        }
        if (callee instanceof HirExpr.ClassExpr ce && !hasSpreadsInCallArgs(c.args())) {
            CppVal constructed = tryEmitLocalOrTopClassNew(ctx, ce.classId(), c);
            if (constructed != null) {
                return constructed;
            }
        }
        // 1b. Local alias of a capture-free function, local class, or built-in
        if (callee instanceof HirExpr.VarRead vr && !hasSpreadsInCallArgs(c.args())) {
            if (ctx.module.localFnAliasVars.containsKey(vr.var().id())) {
                FunctionEntry target =
                        ctx.module.functions.get(ctx.module.localFnAliasVars.get(vr.var().id()));
                if (target != null) {
                    List<HirExpr> rawArgs = c.args().stream().map(HirCallArg::value).toList();
                    BoundCall bound =
                            bindArgsWithRestAndOptMask(
                                    ctx,
                                    target.hir().params(),
                                    target.paramTypes(),
                                    target.hir().effectiveRestIndex(),
                                    target.hir().packRestIndex() >= 0,
                                    target.hasOptMask(),
                                    rawArgs,
                                    c.binding(),
                                    c.meta().line());
                    return emitFunctionInvocation(ctx, target, bound, c.meta());
                }
            }
            if (ctx.module.localClassAliasVars.containsKey(vr.var().id())) {
                CppVal constructed =
                        tryEmitLocalOrTopClassNew(
                                ctx, ctx.module.localClassAliasVars.get(vr.var().id()), c);
                if (constructed != null) {
                    return constructed;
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
        // 1c. Top-level function or class constructor binding
        if (callee instanceof HirExpr.NameRead nr && !hasSpreadsInCallArgs(c.args())) {
            if (ctx.module.topLevelFnBindings.containsKey(nr.name())) {
                FunctionEntry target =
                        ctx.module.functions.get(ctx.module.topLevelFnBindings.get(nr.name()));
                if (target != null) {
                    List<HirExpr> rawArgs = c.args().stream().map(HirCallArg::value).toList();
                    BoundCall bound =
                            bindArgsWithRestAndOptMask(
                                    ctx,
                                    target.hir().params(),
                                    target.paramTypes(),
                                    target.hir().effectiveRestIndex(),
                                    target.hir().packRestIndex() >= 0,
                                    target.hasOptMask(),
                                    rawArgs,
                                    c.binding(),
                                    c.meta().line());
                    return emitFunctionInvocation(ctx, target, bound, c.meta());
                }
            }
            if (ctx.module.topLevelClassBindings.containsKey(nr.name())) {
                CppVal constructed =
                        tryEmitLocalOrTopClassNew(
                                ctx, ctx.module.topLevelClassBindings.get(nr.name()), c);
                if (constructed != null) {
                    return constructed;
                }
            }
        }
        // 2. Built-ins and static import("...")
        if (callee instanceof HirExpr.NameRead nr && !ctx.module.globals.containsKey(nr.name())) {
            String name = nr.name();
            if ("import".equals(name) || "importe".equals(name)) {
                Integer targetModIdx = fe.exprs.resolveStaticImportModule(ctx.module, c);
                if (targetModIdx != null) {
                    CppProgramLinker.ModuleEntry tMod = fe.linker.modules.get(targetModIdx);
                    int site = fe.recordSite(ctx, c.meta());
                    ctx.emitLine(
                            "babble::bcall<" + site + "u>([&]() { " + tMod.initCppName + "(); });");
                    return new CppVal(
                            "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleModuleVal*>(&"
                                    + tMod.moduleValName
                                    + ")))",
                            CppTypes.ANY_NON_NULL);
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
        // 4. General first-class callable / closure / bound method / overload set / ClassVal call
        CppVal calVal = fe.exprs.eval(ctx, c.callee());
        String calAny = fe.exprs.boxToAnyExpr(ctx, calVal, c.meta().line());
        CppVal rawRes = emitInvokeAnyCallArgs(ctx, calAny, c.args(), c.meta());
        return fe.exprs.coerce(
                ctx, rawRes, CppTypes.fromMeta(c.meta(), fe.linker.objects), c.meta().line());
    }

    private CppVal tryEmitLocalOrTopClassNew(EmitCtx ctx, int cid, HirExpr.DynamicCall c) {
        CppObjectModel.ClassInfo ci = fe.linker.objects.classInModule(ctx.module.index, cid);
        if (ci == null || ci.hir.isObject() || ci.hir.isEnum()) {
            return null;
        }
        int ctorIdx =
                c.constructorIndex() >= 0 ? c.constructorIndex() : (ci.ctors.size() == 1 ? 0 : -1);
        if (ctorIdx < 0 || ctorIdx >= ci.ctors.size()) {
            return null;
        }
        List<HirExpr> rawArgs = c.args().stream().map(HirCallArg::value).toList();
        return fe.members.emitDirectNew(
                ctx,
                new HirExpr.DirectNew(
                        cid,
                        null,
                        null,
                        ctorIdx,
                        false,
                        null,
                        false,
                        new PrimitiveKind[0],
                        0,
                        rawArgs,
                        c.binding(),
                        c.meta()));
    }

    private static boolean hasSpreadsInCallArgs(List<HirCallArg> args) {
        for (HirCallArg a : args) {
            if (a.spread()) return true;
        }
        return false;
    }

    CppVal emitInvokeAnyCallArgs(
            EmitCtx ctx, String calleeAnyExpr, List<HirCallArg> args, ExprMeta meta) {
        int site = fe.recordSite(ctx, meta);
        String calTmp = ctx.nextTemp("dc_fn");
        ctx.emitLine("babble::BabbleAny " + calTmp + " = " + calleeAnyExpr + ";");
        ctx.emitLine(
                "if ("
                        + calTmp
                        + ".is_null()) babble::bb_throw_msg(\"Cannot call null\", "
                        + site
                        + "u);");

        boolean hasSpreads = hasSpreadsInCallArgs(args);
        boolean hasNames = args.stream().anyMatch(a -> a.name() != null && !a.name().isEmpty());
        if (!hasSpreads) {
            int n = args.size();
            String aArr = "nullptr";
            String nArr = "nullptr";
            if (n > 0) {
                aArr = ctx.nextTemp("dc_a");
                ctx.emitLine("babble::BabbleAny " + aArr + "[" + n + "];");
                if (hasNames) {
                    nArr = ctx.nextTemp("dc_n");
                    ctx.emitLine("babble::RcStr " + nArr + "[" + n + "];");
                }
                for (int i = 0; i < n; i++) {
                    HirCallArg ca = args.get(i);
                    CppVal av = fe.exprs.eval(ctx, ca.value());
                    ctx.emitLine(
                            aArr
                                    + "["
                                    + i
                                    + "] = "
                                    + fe.exprs.boxToAnyExpr(ctx, av, meta.line())
                                    + ";");
                    if (hasNames && ca.name() != null && !ca.name().isEmpty()) {
                        ctx.emitLine(
                                nArr
                                        + "["
                                        + i
                                        + "] = "
                                        + fe.linker.internStringExpr(ca.name())
                                        + ";");
                    }
                }
            }
            String call =
                    "babble::bcall<"
                            + site
                            + "u>([&]() { return babble::bb_invoke_any(&"
                            + calTmp
                            + "->hdr, "
                            + aArr
                            + ", "
                            + nArr
                            + ", "
                            + n
                            + ", "
                            + site
                            + "u); })";
            return new CppVal(call, CppTypes.ANY, true);
        }

        String aVec = ctx.nextTemp("dc_av");
        String nVec = ctx.nextTemp("dc_nv");
        ctx.emitLine("std::vector<babble::BabbleAny> " + aVec + ";");
        ctx.emitLine("std::vector<babble::RcStr> " + nVec + ";");
        for (HirCallArg ca : args) {
            CppVal av = fe.exprs.eval(ctx, ca.value());
            String boxed = fe.exprs.boxToAnyExpr(ctx, av, meta.line());
            if (ca.spread()) {
                ctx.emitLine(
                        "for (auto& _e : babble::bb_to_any_vec(" + boxed + ", " + site + "u)) {");
                ctx.indent++;
                ctx.emitLine(aVec + ".push_back(std::move(_e));");
                ctx.emitLine(nVec + ".emplace_back();");
                ctx.indent--;
                ctx.emitLine("}");
            } else {
                ctx.emitLine(aVec + ".push_back(" + boxed + ");");
                if (ca.name() != null && !ca.name().isEmpty()) {
                    ctx.emitLine(
                            nVec + ".push_back(" + fe.linker.internStringExpr(ca.name()) + ");");
                } else {
                    ctx.emitLine(nVec + ".emplace_back();");
                }
            }
        }
        String call =
                "babble::bcall<"
                        + site
                        + "u>([&]() { return babble::bb_invoke_any(&"
                        + calTmp
                        + "->hdr, "
                        + aVec
                        + ".data(), "
                        + (hasNames ? nVec + ".data()" : "nullptr")
                        + ", static_cast<int32_t>("
                        + aVec
                        + ".size()), "
                        + site
                        + "u); })";
        return new CppVal(call, CppTypes.ANY, true);
    }

    CppVal emitInvokeAnyValues(
            EmitCtx ctx,
            String calleeAnyExpr,
            List<CppVal> argVals,
            LoweringTargets.ArgumentBinding binding,
            ExprMeta meta) {
        int site = fe.recordSite(ctx, meta);
        String calTmp = ctx.nextTemp("ia_fn");
        ctx.emitLine("babble::BabbleAny " + calTmp + " = " + calleeAnyExpr + ";");
        ctx.emitLine(
                "if ("
                        + calTmp
                        + ".is_null()) babble::bb_throw_msg(\"Cannot call null\", "
                        + site
                        + "u);");
        int n = argVals.size();
        String aArr = "nullptr";
        if (n > 0) {
            aArr = ctx.nextTemp("ia_a");
            ctx.emitLine("babble::BabbleAny " + aArr + "[" + n + "];");
            for (int i = 0; i < n; i++) {
                ctx.emitLine(
                        aArr
                                + "["
                                + i
                                + "] = "
                                + fe.exprs.boxToAnyExpr(ctx, argVals.get(i), meta.line())
                                + ";");
            }
        }
        String call =
                "babble::bcall<"
                        + site
                        + "u>([&]() { return babble::bb_invoke_any(&"
                        + calTmp
                        + "->hdr, "
                        + aArr
                        + ", nullptr, "
                        + n
                        + ", "
                        + site
                        + "u); })";
        return new CppVal(call, CppTypes.ANY, true);
    }

    private CppVal emitBuiltinCall(EmitCtx ctx, String name, List<HirCallArg> args, ExprMeta meta) {
        return switch (name) {
            case "print", "affiche", "println", "afficherc" -> {
                boolean newline = "println".equals(name) || "afficherc".equals(name);
                HirExpr toTarget = null;
                List<String> exprs = new ArrayList<>(args.size());
                for (HirCallArg a : args) {
                    if ("to".equals(a.name())) {
                        toTarget = a.value();
                        continue;
                    }
                    CppVal v = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, a.value()));
                    if (v.type() instanceof CppType.PodRecord pod) {
                        exprs.add(pod.boxStructName() + "::box(" + v.expr() + ")");
                    } else {
                        exprs.add(v.expr());
                    }
                }
                String stream = "stdout";
                if (toTarget != null) {
                    HirExpr rawTo = unwrapCallee(toTarget);
                    if (rawTo instanceof HirExpr.NameRead nr && "STDERR".equals(nr.name())) {
                        stream = "stderr";
                    } else if (rawTo instanceof HirExpr.NameRead nr && "STDOUT".equals(nr.name())) {
                        stream = "stdout";
                    } else {
                        // Appendable receiver (`append(RcStr)`)
                        int site = fe.recordSite(ctx, meta);
                        CppVal appVal = fe.exprs.eval(ctx, toTarget);
                        String appAny = fe.exprs.boxToAnyExpr(ctx, appVal, meta.line());
                        String appTmp = ctx.nextTemp("pr_to");
                        ctx.emitLine("babble::BabbleAny " + appTmp + " = " + appAny + ";");
                        for (String e : exprs) {
                            ctx.emitLine(
                                    "{ auto _afn = babble::bb_dynamic_get_member(&"
                                            + appTmp
                                            + "->hdr, \"append\", false, "
                                            + site
                                            + "u); babble::BabbleAny _as = babble::bb_to_str("
                                            + e
                                            + ").to_any(); babble::bb_invoke_any(&_afn->hdr, &_as, nullptr, 1, "
                                            + site
                                            + "u); }");
                        }
                        if (newline) {
                            ctx.emitLine(
                                    "{ auto _afn = babble::bb_dynamic_get_member(&"
                                            + appTmp
                                            + "->hdr, \"append\", false, "
                                            + site
                                            + "u); babble::BabbleAny _nl = "
                                            + fe.linker.internStringExpr("\n")
                                            + ".to_any(); babble::bb_invoke_any(&_afn->hdr, &_nl, nullptr, 1, "
                                            + site
                                            + "u); }");
                        }
                        yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                    }
                }
                String fn = newline ? "babble::bb_println_stream" : "babble::bb_print_stream";
                String argList =
                        exprs.isEmpty() ? stream : stream + ", " + String.join(", ", exprs);
                yield new CppVal(fn + "(" + argList + ")", CppTypes.UNIT);
            }
            case "assert", "suppose" -> {
                int site = fe.recordSite(ctx, meta);
                if (args.isEmpty()) {
                    yield new CppVal("babble::Unit{}", CppTypes.UNIT);
                }
                CppVal cond =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.evalAsBool(ctx, args.get(0).value()));
                if (args.size() >= 2) {
                    CppVal det = fe.exprs.eval(ctx, args.get(1).value());
                    String detStr =
                            det.type() instanceof CppType.PodRecord pod
                                    ? "babble::bb_to_str("
                                            + pod.boxStructName()
                                            + "::box("
                                            + det.expr()
                                            + "))"
                                    : "babble::bb_to_str(" + det.expr() + ")";
                    yield new CppVal(
                            "babble::bb_assert(" + cond.expr() + ", " + detStr + ", " + site + "u)",
                            CppTypes.UNIT);
                }
                yield new CppVal(
                        "babble::bb_assert(" + cond.expr() + ", " + site + "u)", CppTypes.UNIT);
            }
            case "same" -> {
                if (args.size() != 2) {
                    yield new CppVal("false", new CppType.Scalar(PrimitiveKind.BOOL));
                }
                CppVal a =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.eval(ctx, unwrapTrivialBox(args.get(0).value())));
                CppVal b =
                        fe.exprs.materializeForSeq(
                                ctx, fe.exprs.eval(ctx, unwrapTrivialBox(args.get(1).value())));
                yield new CppVal(
                        fe.exprs.emitSameExpr(a, b), new CppType.Scalar(PrimitiveKind.BOOL));
            }
            case "classof", "classed" -> {
                int site = fe.recordSite(ctx, meta);
                if (args.size() != 1) {
                    ctx.emitLine(
                            "babble::bb_throw_msg("
                                    + CppNameMangler.formatCStringLiteral(
                                            "classof() takes 1 argument, " + args.size() + " given")
                                    + ", "
                                    + site
                                    + "u);");
                    yield new CppVal("babble::BabbleAny()", CppTypes.ANY);
                }
                CppVal v = fe.exprs.eval(ctx, args.get(0).value());
                String aAny = fe.exprs.boxToAnyExpr(ctx, v, meta.line());
                yield new CppVal(
                        "babble::bcall<"
                                + site
                                + "u>([&]() { return babble::bb_classof("
                                + aAny
                                + ", "
                                + site
                                + "u); })",
                        CppTypes.ANY);
            }
            case "move" ->
                    args.size() == 1
                            ? fe.exprs.eval(ctx, args.get(0).value())
                            : new CppVal("babble::Unit{}", CppTypes.UNIT);
            case "freeze" ->
                    args.size() == 1
                            ? fe.exprs.eval(ctx, new HirExpr.Freeze(args.get(0).value(), meta))
                            : new CppVal("babble::Unit{}", CppTypes.UNIT);
            case "discard" -> {
                for (HirCallArg a : args) {
                    fe.emitStmt(ctx, a.value());
                }
                yield new CppVal("babble::Unit{}", CppTypes.UNIT);
            }
            case "string" -> {
                if (args.isEmpty()) {
                    yield new CppVal(fe.linker.internStringExpr(""), CppTypes.STR);
                }
                CppVal v = fe.exprs.eval(ctx, args.get(0).value());
                if (v.type() instanceof CppType.PodRecord pod) {
                    yield new CppVal(
                            "babble::bb_to_str(" + pod.boxStructName() + "::box(" + v.expr() + "))",
                            CppTypes.STR);
                }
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
        CppVal msg = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, args.get(0)));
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
        return coreMethods.emitCoreMethodCall(ctx, c);
    }

    CppVal emitJavaMethodCall(EmitCtx ctx, HirExpr.JavaMethodCall c) {
        return coreMethods.emitJavaMethodCall(ctx, c);
    }
}
