package org.babblelang.backend.nativecpp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;

/**
 * Emits restricted-C++17 function/method definitions, module {@code init} routines, and structured
 * control flow ({@code Block}, {@code If}, {@code While}, {@code For}, {@code Parallel}, {@code
 * Try}, {@code Match}) ({@code BIP050-I1}, {@code BIP050-I2}).
 */
final class CppFunctionEmitter {
    record CppVal(String expr, CppType type, boolean moved) {
        CppVal(String expr, CppType type) {
            this(expr, type, false);
        }
    }

    record LocalSlot(
            int id,
            String cppName,
            CppType type,
            boolean needsDefFlag,
            boolean isCell,
            boolean immutable,
            boolean borrowedAnyPtr) {
        LocalSlot(int id, String cppName, CppType type, boolean needsDefFlag, boolean isCell) {
            this(id, cppName, type, needsDefFlag, isCell, false, false);
        }

        LocalSlot(
                int id,
                String cppName,
                CppType type,
                boolean needsDefFlag,
                boolean isCell,
                boolean immutable) {
            this(id, cppName, type, needsDefFlag, isCell, immutable, false);
        }
    }

    record LoopCtx(String breakLabel, String continueLabel, String resultVar, CppType resultType) {}

    static final class EmitCtx {
        final ModuleEntry module;
        final FunctionEntry function; // null inside module/static/ctor init
        final String frameSymbol;
        final CppType returnType;
        final Map<Integer, LocalSlot> locals = new LinkedHashMap<>();
        final Deque<LoopCtx> loops = new ArrayDeque<>();
        final List<Map<String, LocalSlot>> nsScopes = new ArrayList<>();
        ClassInfo ownerClass;
        IfaceInfo ownerIface;
        String thisExpr;
        CppType thisType;
        String envExpr;
        String perEvalClassValExpr;
        boolean useMustTail;
        boolean useTailLoop;
        java.util.Set<Integer> singleWriteVars;
        java.util.Set<Integer> borrowedAnyVars;
        java.util.Set<Integer> blockScopedVars;
        int tempCounter = 0;
        int indent = 1;
        int lastDebugLine = -1;
        final StringBuilder prologue = new StringBuilder();
        final StringBuilder out = new StringBuilder();

        EmitCtx(
                ModuleEntry module,
                FunctionEntry function,
                String frameSymbol,
                CppType returnType) {
            this.module = module;
            this.function = function;
            this.frameSymbol = frameSymbol;
            this.returnType = returnType;
        }

        String nextTemp(String prefix) {
            return "_" + prefix + (tempCounter++);
        }

        void appendIndent() {
            for (int i = 0; i < indent; i++) {
                out.append("    ");
            }
        }

        void emitLine(String lineText) {
            appendIndent();
            out.append(lineText).append('\n');
        }
    }

    final CppProgramLinker linker;
    final CppExprEmitter exprs;
    final CppCallAndCoreEmitter calls;
    final CppObjectRuntimeEmitter objectRuntime;
    final CppEnumEmitter enums;
    final CppClosureAndOverloadEmitter closures;
    final CppMemberAndArrayEmitter members;
    final CppCollectionAndMatchEmitter collections;

    CppFunctionEmitter(CppProgramLinker linker) {
        this.linker = linker;
        this.exprs = new CppExprEmitter(this);
        this.calls = new CppCallAndCoreEmitter(this);
        this.objectRuntime = new CppObjectRuntimeEmitter(this);
        this.enums = new CppEnumEmitter(this);
        this.closures = new CppClosureAndOverloadEmitter(this);
        this.members = new CppMemberAndArrayEmitter(this);
        this.collections = new CppCollectionAndMatchEmitter(this);
    }

    int recordSite(EmitCtx ctx, ExprMeta meta) {
        return linker.siteTable.recordSite(meta, ctx.module.input.displayName(), ctx.frameSymbol);
    }

    void maybeEmitLineDirective(EmitCtx ctx, ExprMeta meta) {
        if (!linker.options.debug() || meta == null) {
            return;
        }
        int line = meta.line();
        if (line > 0 && line != ctx.lastDebugLine) {
            ctx.lastDebugLine = line;
            String src =
                    meta.span().sourceName() != null && !meta.span().sourceName().isEmpty()
                            ? meta.span().sourceName()
                            : ctx.module.input.displayName();
            ctx.out
                    .append("#line ")
                    .append(line)
                    .append(' ')
                    .append(CppNameMangler.formatCStringLiteral(src))
                    .append('\n');
        }
    }

    LocalSlot ensureLocal(EmitCtx ctx, HirVar v, CppType hintType, boolean declareNow) {
        LocalSlot existing = ctx.locals.get(v.id());
        if (existing != null) {
            return existing;
        }
        CppType effectiveHint = hintType;
        if (ctx.module.inferredVarTypes.containsKey(v.id())) {
            effectiveHint = ctx.module.inferredVarTypes.get(v.id());
        } else if ((effectiveHint == null
                        || effectiveHint instanceof CppType.UnitType
                        || effectiveHint instanceof CppType.AnyRef)
                && ctx.module.inferredOptVars.containsKey(v.id())) {
            effectiveHint = new CppType.OptScalar(ctx.module.inferredOptVars.get(v.id()));
        }
        CppType t = CppTypes.fromVar(v, effectiveHint, linker.objects);
        if (t instanceof CppType.Unsupported u) {
            linker.reportUnsupported(0, "variable '" + v.name() + "' " + u.reason());
            t = CppTypes.ANY;
        }
        if (ctx.module.nullableVarIds.contains(v.id())) {
            t = CppTypes.makeNullable(t, linker.objects);
        }
        if (v.cell() && t instanceof CppType.HeapRef hr && !hr.copyableValue() && !hr.isLoanPtr()) {
            t = hr.withCapAndBorrow(Capability.MUT_SHARED, BorrowFlavor.NONE);
        }
        String cppName = CppNameMangler.localVarName(v.name(), v.id());
        boolean needsDef = !v.cell() && v.mayBeUndefined() && !v.definitelyDefined();
        boolean imm =
                !v.mutable()
                        && !v.cell()
                        && !needsDef
                        && ctx.singleWriteVars != null
                        && ctx.singleWriteVars.contains(v.id());
        boolean borrowedAny =
                imm
                        && !v.capturedByValue()
                        && t instanceof CppType.AnyRef
                        && ctx.borrowedAnyVars != null
                        && ctx.borrowedAnyVars.contains(v.id());
        LocalSlot slot = new LocalSlot(v.id(), cppName, t, needsDef, v.cell(), imm, borrowedAny);
        ctx.locals.put(v.id(), slot);
        if (declareNow) {
            CppSuperCallEmitter.appendLocalPrologueDecl(ctx, slot);
        }
        return slot;
    }

    CppModuleModel.RenderedFunc emitFunction(ModuleEntry me, FunctionEntry fe) {
        HirFunction fn = fe.hir();
        EmitCtx ctx = new EmitCtx(me, fe, fe.frameSymbol(), fe.returnType());

        boolean hasSelfTail = CppHirPredicates.containsSelfTailCall(fn.body());
        Map<Integer, Integer> varWriteCounts = new java.util.HashMap<>();
        java.util.Set<Integer> movedVarIds = new java.util.HashSet<>();
        CppHirPredicates.collectVarWriteCountsAndMoves(fn.body(), varWriteCounts, movedVarIds);
        java.util.Set<Integer> singleWrites = new java.util.HashSet<>();
        for (Map.Entry<Integer, Integer> we : varWriteCounts.entrySet()) {
            if (we.getValue() == 1 && !movedVarIds.contains(we.getKey())) {
                singleWrites.add(we.getKey());
            }
        }
        ctx.singleWriteVars = singleWrites;
        List<String> sigParams = new ArrayList<>();
        int selfSigIdx = -1;
        if (fn.ownerClassId() >= 0) {
            ClassInfo ci = linker.objects.classInModule(me.index, fn.ownerClassId());
            ctx.ownerClass = ci;
            if (ci != null) {
                if (ci.isPodRecord) {
                    CppType.PodRecord podT = ci.podType();
                    String selfSig =
                            (!hasSelfTail && podT.passByConstRef())
                                    ? "const " + podT.cppName() + "& _self"
                                    : podT.cppName() + " _self";
                    sigParams.add(selfSig);
                    ctx.thisExpr = "_self";
                    ctx.thisType = podT;
                } else {
                    Capability rCap = fn.receiverCapability();
                    if (rCap.isUnique()) {
                        rCap = rCap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED;
                    }
                    CppType selfT =
                            CppType.HeapRef.userType(
                                    ci.runtimeTypeId,
                                    ci.babbleTypeId,
                                    ci.structName,
                                    rCap,
                                    BorrowFlavor.RAW_PTR,
                                    false,
                                    ci.acyclic,
                                    ci.copyableValue);
                    selfSigIdx = sigParams.size();
                    sigParams.add(selfT.cppName() + " _self");
                    ctx.thisExpr = "_self";
                    ctx.thisType = selfT;
                }
            }
        } else if (fn.isInterfaceDefault()) {
            ctx.ownerIface = linker.objects.ifaceInModule(me.index, fn.ownerInterfaceId());
            sigParams.add("const babble::BabbleHeader* _self");
            ctx.thisExpr =
                    "babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(_self)))";
            ctx.thisType = CppTypes.ANY_NON_NULL;
        } else {
            ClassInfo stCi = linker.objects.staticOwnerClassForFn(me.index, fe.fnId());
            IfaceInfo stIi = linker.objects.staticOwnerIfaceForFn(me.index, fe.fnId());
            if (stCi != null) {
                ctx.thisExpr =
                        stCi.perEval
                                ? "_env->_static_this"
                                : "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClassVal*>(&"
                                        + stCi.classValName
                                        + ")))";
                ctx.thisType = CppTypes.ANY_NON_NULL;
            } else if (stIi != null) {
                ctx.thisExpr =
                        stIi.perEval
                                ? "_env->_static_this"
                                : "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClassVal*>(&"
                                        + stIi.classValName
                                        + ")))";
                ctx.thisType = CppTypes.ANY_NON_NULL;
            }
        }

        if (fe.hasEnv()) {
            String envName = CppClosureAndOverloadEmitter.envStructName(fe);
            sigParams.add("const " + envName + "* _env");
            ctx.envExpr = "_env";
        }
        ctx.borrowedAnyVars =
                CppSuperCallEmitter.collectBorrowedAnyLocalVars(
                        fn, ctx.ownerClass, linker.objects, me, singleWrites, hasSelfTail);
        ctx.blockScopedVars =
                CppLocalScopeAnalyzer.collectBlockScopedVarIds(fn, me, ctx.borrowedAnyVars);

        boolean[] restrictFlags =
                CppHirPredicates.computeRestrictFlags(fe, ctx.thisType, hasSelfTail);
        if (selfSigIdx >= 0 && restrictFlags[0]) {
            sigParams.set(selfSigIdx, ctx.thisType.cppName() + " BABBLE_RESTRICT _self");
        }
        List<HirParam> params = fn.params();
        List<String> cellParamInits = new ArrayList<>();
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            CppType pt = fe.paramTypes().get(i);
            String baseCpp =
                    p.var() != null
                            ? CppNameMangler.localVarName(p.name(), p.var().id())
                            : "p_" + CppNameMangler.sanitize(p.name()) + "_" + i;
            if (p.var() != null && p.var().cell()) {
                String rawParam = baseCpp + "_in";
                sigParams.add(pt.cppName() + " " + rawParam);
                CppType cellT =
                        (pt instanceof CppType.HeapRef hr && hr.isRawPointer())
                                ? hr.withCapAndBorrow(hr.cap(), BorrowFlavor.LOAN)
                                : ((pt instanceof CppType.HeapRef hr
                                                && !hr.copyableValue()
                                                && !hr.isLoanPtr())
                                        ? hr.withCapAndBorrow(
                                                hr.cap().isConst()
                                                        ? Capability.CONST_SHARED
                                                        : Capability.MUT_SHARED,
                                                BorrowFlavor.NONE)
                                        : pt);
                ctx.locals.put(
                        p.var().id(), new LocalSlot(p.var().id(), baseCpp, cellT, false, true));
                String initExpr =
                        cellT.equals(pt)
                                ? rawParam
                                : exprs.coerce(ctx, new CppVal(rawParam, pt), cellT, p.line())
                                        .expr();
                cellParamInits.add(
                        "babble::mut_shared_ptr<babble::BabbleCell<"
                                + cellT.cppName()
                                + ">> "
                                + baseCpp
                                + " = babble::BabbleCell<"
                                + cellT.cppName()
                                + ">::create("
                                + initExpr
                                + ");");
            } else {
                boolean paramImmutable =
                        !fe.hasOptMask()
                                && p.defaultValue() == null
                                && p.var() != null
                                && !p.var().mutable()
                                && varWriteCounts.getOrDefault(p.var().id(), 0) == 0
                                && !movedVarIds.contains(p.var().id());
                String sigType =
                        (!hasSelfTail
                                        && paramImmutable
                                        && CppHirPredicates.isConstRefParamEligible(pt))
                                ? "const " + pt.cppName() + "&"
                                : pt.cppName();
                String qual = restrictFlags[1 + i] ? " BABBLE_RESTRICT " : " ";
                sigParams.add(sigType + qual + baseCpp);
                if (p.var() != null) {
                    ctx.locals.put(
                            p.var().id(),
                            new LocalSlot(p.var().id(), baseCpp, pt, false, false, paramImmutable));
                }
            }
        }
        if (fe.hasOptMask()) {
            sigParams.add(params.size() > 64 ? "const uint64_t* _opt_masks" : "uint64_t _opt_mask");
        }

        StringBuilder sig = new StringBuilder();
        sig.append("static ")
                .append(fe.returnType().cppName())
                .append(' ')
                .append(fe.cppName())
                .append('(')
                .append(String.join(", ", sigParams))
                .append(')');
        if (fe.nothrow()) {
            sig.append(" noexcept");
        }
        String decl = sig + ";";

        boolean hasTry = CppHirPredicates.containsTry(fn.body());
        boolean allTrivial =
                fe.nothrow()
                        && !fe.hasEnv()
                        && cellParamInits.isEmpty()
                        && fe.returnType().isTriviallyDestructible();
        for (CppType pt : fe.paramTypes()) {
            if (!pt.isTriviallyDestructible()) {
                allTrivial = false;
                break;
            }
        }
        if (allTrivial && CppHirPredicates.containsNonTrivialDef(linker.objects, fn.body())) {
            allTrivial = false;
        }
        boolean hasSanitizer =
                linker.options.cxxCompiler() != null
                        && linker.options.cxxCompiler().contains("-fsanitize");
        ctx.useMustTail =
                linker.options.optLevel() > 0
                        && hasSelfTail
                        && allTrivial
                        && !hasTry
                        && !hasSanitizer;
        ctx.useTailLoop = false;

        // Function-entry setup (cell parameter boxing & initial _opt_mask defaults) must run ONCE
        // before any `for (;;) {` tail-call loop so subsequent tail-loop iterations do not clobber
        // updated parameters or cell captures with entry arguments!
        for (String ciLine : cellParamInits) {
            ctx.emitLine(ciLine);
        }
        List<String> optBorrowHolders = new ArrayList<>();
        if (fe.hasOptMask()) {
            boolean wideMask = params.size() > 64;
            for (int i = 0; i < params.size(); i++) {
                HirParam p = params.get(i);
                if (p.defaultValue() == null || p.var() == null) continue;
                LocalSlot slot = ctx.locals.get(p.var().id());
                String maskTest =
                        wideMask
                                ? "((_opt_masks["
                                        + (i >>> 6)
                                        + "] & (1ULL << "
                                        + (i & 63)
                                        + ")) != 0ULL)"
                                : "((_opt_mask & (1ULL << " + i + ")) != 0ULL)";
                ctx.emitLine("if (" + maskTest + ") {");
                ctx.indent++;
                if (slot != null
                        && !slot.isCell()
                        && slot.type() instanceof CppType.HeapRef hr
                        && hr.isRawPointer()) {
                    CppType holdT = hr.withCapAndBorrow(hr.cap(), BorrowFlavor.LOAN);
                    String holdVar = "_opt_hold_" + i;
                    optBorrowHolders.add("    " + holdT.cppName() + " " + holdVar + ";\n");
                    CppVal dv = exprs.evalCoerced(ctx, p.defaultValue(), holdT);
                    ctx.emitLine(holdVar + " = " + dv.expr() + ";");
                    ctx.emitLine(
                            slot.cppName()
                                    + " = "
                                    + (hr.cap().isConst()
                                            ? holdVar + ".get()"
                                            : "const_cast<"
                                                    + hr.structName()
                                                    + "*>("
                                                    + holdVar
                                                    + ".get())")
                                    + ";");
                } else {
                    CppVal dv = exprs.eval(ctx, p.defaultValue());
                    exprs.writeLocalSlot(ctx, slot, dv, p.line());
                }
                ctx.indent--;
                ctx.emitLine("}");
            }
        }
        String entryPrologue = String.join("", optBorrowHolders) + ctx.prologue.toString();
        String entryOut = ctx.out.toString();
        ctx.prologue.setLength(0);
        ctx.out.setLength(0);

        ctx.useTailLoop = hasSelfTail && !ctx.useMustTail;
        if (ctx.useTailLoop) {
            ctx.indent = 2;
        }
        if (ctx.thisExpr != null && ctx.thisType != null) {
            for (HirVar dv : fn.declaredVars()) {
                if (("this".equals(dv.name())
                                || dv.kind() == org.babblelang.analysis.model.VariableKind.THIS)
                        && (dv.cell() || dv.capturedByValue())) {
                    LocalSlot slot = ensureLocal(ctx, dv, ctx.thisType, true);
                    exprs.writeLocalSlot(
                            ctx, slot, new CppVal(ctx.thisExpr, ctx.thisType), fn.line());
                }
            }
        }

        StringBuilder full = new StringBuilder();
        full.append(sig).append(" {\n");
        if (fn.isInterfaceDefault()
                && ctx.ownerIface != null
                && !ctx.ownerIface.captures.isEmpty()) {
            full.append("    const ")
                    .append(ctx.ownerIface.evalStructName)
                    .append("* _if_env = get_ev_if_")
                    .append(ctx.ownerIface.ifaceId)
                    .append("(_self); (void)_if_env;\n");
        }
        full.append(entryPrologue);
        full.append(entryOut);
        if (ctx.useTailLoop) {
            full.append("    for (;;) {\n        _bb_tail_entry:;\n");
        }
        Capability prevThisCap = me.activeThisCap;
        if (ctx.thisType instanceof CppType.HeapRef selfHr) {
            me.activeThisCap = selfHr.cap();
        }
        try {
            emitBodyForReturn(ctx, fn.body(), fe.returnType());
        } finally {
            me.activeThisCap = prevThisCap;
        }
        full.append(ctx.prologue);
        full.append(ctx.out);
        if (ctx.useTailLoop) {
            full.append("    }\n");
        }
        full.append('}');
        return new CppModuleModel.RenderedFunc(
                me.index,
                me.input.displayName(),
                fe.fnId(),
                fe.babbleName(),
                fe.cppName(),
                decl,
                full.toString());
    }

    CppModuleModel.RenderedInit emitModuleInit(ModuleEntry me) {
        EmitCtx ctx = new EmitCtx(me, null, "<module>", CppTypes.UNIT);
        List<HirExpr> stmts = me.input.hir().topLevelStatements();
        if (!stmts.isEmpty()) {
            ctx.indent = 2;
            for (HirExpr stmt : stmts) {
                emitStmt(ctx, stmt);
            }
        }
        StringBuilder full = new StringBuilder();
        full.append("static void ").append(me.initCppName).append("() {\n");
        full.append("    if (g_bb_mstate_").append(me.index).append(" != 0) return;\n");
        full.append("    g_bb_mstate_").append(me.index).append(" = 1;\n");
        if (!stmts.isEmpty()) {
            if (linker.options.isNoGc()) {
                full.append(ctx.prologue);
                full.append(ctx.out);
            } else {
                full.append("    try {\n");
                full.append(ctx.prologue);
                full.append(ctx.out);
                full.append("    } catch (...) {\n");
                full.append("        g_bb_mstate_").append(me.index).append(" = 0;\n");
                full.append("        throw;\n");
                full.append("    }\n");
            }
        }
        full.append("    g_bb_mstate_").append(me.index).append(" = 2;\n");
        full.append('}');
        return new CppModuleModel.RenderedInit(
                me.index, me.input.displayName(), me.initCppName, full.toString());
    }

    void emitBodyForReturn(EmitCtx ctx, List<HirExpr> stmts, CppType expectedReturn) {
        if (stmts.isEmpty()) {
            ctx.emitLine("return " + expectedReturn.defaultInitExpr() + ";");
            return;
        }
        for (int i = 0; i < stmts.size() - 1; i++) {
            emitStmt(ctx, stmts.get(i));
        }
        emitTailReturnExpr(ctx, stmts.get(stmts.size() - 1), expectedReturn);
    }

    private void emitTailReturnExpr(EmitCtx ctx, HirExpr expr, CppType expectedReturn) {
        maybeEmitLineDirective(ctx, expr.meta());
        switch (expr) {
            case HirExpr.Return r -> emitReturnStmt(ctx, r);
            case HirExpr.Throw t -> emitThrowStmt(ctx, t);
            case HirExpr.SelfTailCall stc -> calls.emitSelfTailCall(ctx, stc);
            case HirExpr.Block b -> {
                if (b.statements().isEmpty()) {
                    ctx.emitLine("return " + expectedReturn.defaultInitExpr() + ";");
                } else {
                    boolean pushNs =
                            b.opensNamespaceScope()
                                    && CppHirPredicates.hasDirectNamespaceDef(b.statements());
                    if (pushNs) ctx.nsScopes.add(new LinkedHashMap<>());
                    try {
                        ctx.emitLine("{");
                        ctx.indent++;
                        emitBodyForReturn(ctx, b.statements(), expectedReturn);
                        ctx.indent--;
                        ctx.emitLine("}");
                    } finally {
                        if (pushNs) ctx.nsScopes.remove(ctx.nsScopes.size() - 1);
                    }
                }
            }
            case HirExpr.If i -> {
                CppVal cond = exprs.evalAsBool(ctx, i.cond());
                ctx.emitLine("if (" + cond.expr() + ") {");
                ctx.indent++;
                emitTailReturnExpr(ctx, i.thenBranch(), expectedReturn);
                ctx.indent--;
                if (i.elseBranch() != null) {
                    ctx.emitLine("} else {");
                    ctx.indent++;
                    emitTailReturnExpr(ctx, i.elseBranch(), expectedReturn);
                    ctx.indent--;
                    ctx.emitLine("}");
                } else {
                    ctx.emitLine("}");
                    ctx.emitLine("return " + expectedReturn.defaultInitExpr() + ";");
                }
            }
            case HirExpr.Literally l -> emitTailReturnExpr(ctx, l.body(), expectedReturn);
            default -> {
                CppVal val = exprs.evalReturnCoerced(ctx, expr, expectedReturn);
                ctx.emitLine("return " + val.expr() + ";");
            }
        }
    }

    void emitStmt(EmitCtx ctx, HirExpr expr) {
        if (expr == null) {
            return;
        }
        maybeEmitLineDirective(ctx, expr.meta());
        switch (expr) {
            case HirExpr.Const ignored -> {}
            case HirExpr.VarRead v -> {
                if (v.var().cell() || (v.var().mayBeUndefined() && !v.var().definitelyDefined())) {
                    CppVal ev = exprs.eval(ctx, expr);
                    ctx.emitLine("(void)" + ev.expr() + ";");
                }
            }
            case HirExpr.FunctionRef ignored -> {}
            case HirExpr.Block b -> {
                if (!b.statements().isEmpty()) {
                    boolean pushNs =
                            b.opensNamespaceScope()
                                    && CppHirPredicates.hasDirectNamespaceDef(b.statements());
                    if (pushNs) ctx.nsScopes.add(new LinkedHashMap<>());
                    try {
                        ctx.emitLine("{");
                        ctx.indent++;
                        for (HirExpr s : b.statements()) {
                            emitStmt(ctx, s);
                        }
                        ctx.indent--;
                        ctx.emitLine("}");
                    } finally {
                        if (pushNs) ctx.nsScopes.remove(ctx.nsScopes.size() - 1);
                    }
                }
            }
            case HirExpr.If i -> {
                CppVal cond = exprs.evalAsBool(ctx, i.cond());
                ctx.emitLine("if (" + cond.expr() + ") {");
                ctx.indent++;
                emitStmt(ctx, i.thenBranch());
                ctx.indent--;
                if (i.elseBranch() != null) {
                    ctx.emitLine("} else {");
                    ctx.indent++;
                    emitStmt(ctx, i.elseBranch());
                    ctx.indent--;
                }
                ctx.emitLine("}");
            }
            case HirExpr.While w -> emitWhile(ctx, w, null, CppTypes.UNIT);
            case HirExpr.For f -> emitFor(ctx, f, null, CppTypes.UNIT);
            case HirExpr.Parallel p -> collections.emitParallel(ctx, p, null, CppTypes.UNIT);
            case HirExpr.Try t -> collections.control.emitTry(ctx, t, null, CppTypes.UNIT);
            case HirExpr.Match m -> emitMatch(ctx, m, null, CppTypes.UNIT);
            case HirExpr.Break b -> emitBreakStmt(ctx, b);
            case HirExpr.Continue ignored -> emitContinueStmt(ctx);
            case HirExpr.Return r -> emitReturnStmt(ctx, r);
            case HirExpr.Throw t -> emitThrowStmt(ctx, t);
            case HirExpr.SelfTailCall stc -> calls.emitSelfTailCall(ctx, stc);
            case HirExpr.Def d -> exprs.emitDefStmt(ctx, d);
            case HirExpr.Literally l -> emitStmt(ctx, l.body());
            case HirExpr.Convert cv -> {
                if (cv.isChecked()) {
                    CppVal v = exprs.eval(ctx, cv);
                    ctx.emitLine("(void)" + v.expr() + ";");
                } else {
                    emitStmt(ctx, cv.operand());
                }
            }
            case HirExpr.Widen w -> emitStmt(ctx, w.operand());
            case HirExpr.Narrow n -> emitStmt(ctx, n.operand());
            case HirExpr.Move m -> emitStmt(ctx, m.operand());
            case HirExpr.Freeze f -> emitStmt(ctx, f.operand());
            default -> {
                CppVal v = exprs.eval(ctx, expr);
                ctx.emitLine("(void)" + v.expr() + ";");
            }
        }
    }

    void emitStmtListInto(EmitCtx ctx, List<HirExpr> stmts, String targetVar, CppType targetType) {
        if (stmts.isEmpty()) {
            if (targetVar != null) {
                ctx.emitLine(targetVar + " = " + targetType.defaultInitExpr() + ";");
            }
            return;
        }
        for (int i = 0; i < stmts.size() - 1; i++) {
            emitStmt(ctx, stmts.get(i));
        }
        emitExprInto(ctx, stmts.get(stmts.size() - 1), targetVar, targetType);
    }

    void emitExprInto(EmitCtx ctx, HirExpr expr, String targetVar, CppType targetType) {
        if (targetVar == null) {
            emitStmt(ctx, expr);
            return;
        }
        maybeEmitLineDirective(ctx, expr.meta());
        switch (expr) {
            case HirExpr.Return r -> emitReturnStmt(ctx, r);
            case HirExpr.Throw t -> emitThrowStmt(ctx, t);
            case HirExpr.Break b -> emitBreakStmt(ctx, b);
            case HirExpr.Continue ignored -> emitContinueStmt(ctx);
            case HirExpr.SelfTailCall stc -> calls.emitSelfTailCall(ctx, stc);
            case HirExpr.Block b -> {
                boolean pushNs =
                        b.opensNamespaceScope()
                                && CppHirPredicates.hasDirectNamespaceDef(b.statements());
                if (pushNs) ctx.nsScopes.add(new LinkedHashMap<>());
                try {
                    ctx.emitLine("{");
                    ctx.indent++;
                    emitStmtListInto(ctx, b.statements(), targetVar, targetType);
                    ctx.indent--;
                    ctx.emitLine("}");
                } finally {
                    if (pushNs) ctx.nsScopes.remove(ctx.nsScopes.size() - 1);
                }
            }
            case HirExpr.If i -> {
                CppVal cond = exprs.evalAsBool(ctx, i.cond());
                ctx.emitLine("if (" + cond.expr() + ") {");
                ctx.indent++;
                emitExprInto(ctx, i.thenBranch(), targetVar, targetType);
                ctx.indent--;
                ctx.emitLine("} else {");
                ctx.indent++;
                if (i.elseBranch() != null) {
                    emitExprInto(ctx, i.elseBranch(), targetVar, targetType);
                } else {
                    ctx.emitLine(targetVar + " = " + targetType.defaultInitExpr() + ";");
                }
                ctx.indent--;
                ctx.emitLine("}");
            }
            case HirExpr.While w -> emitWhile(ctx, w, targetVar, targetType);
            case HirExpr.For f -> emitFor(ctx, f, targetVar, targetType);
            case HirExpr.Parallel p -> collections.emitParallel(ctx, p, targetVar, targetType);
            case HirExpr.Try t -> collections.control.emitTry(ctx, t, targetVar, targetType);
            case HirExpr.Match m -> emitMatch(ctx, m, targetVar, targetType);
            case HirExpr.Literally l -> emitExprInto(ctx, l.body(), targetVar, targetType);
            default -> {
                CppVal val = exprs.evalCoerced(ctx, expr, targetType);
                if (val.type().equals(targetType)) {
                    ctx.emitLine(targetVar + " = " + val.expr() + ";");
                } else {
                    ctx.emitLine("(void)(" + val.expr() + ");");
                }
            }
        }
    }

    static CppVal rvalueTemp(String tmp, CppType t) {
        boolean moveOut = t instanceof CppType.HeapRef hr && (hr.isUniquePtr() || hr.isLoanPtr());
        return new CppVal(moveOut ? "std::move(" + tmp + ")" : tmp, t, moveOut);
    }

    CppVal hoistControlExpr(EmitCtx ctx, HirExpr expr, CppType resultType) {
        if (resultType instanceof CppType.Unsupported u) {
            linker.reportUnsupported(expr.meta().line(), u.reason());
            resultType = CppTypes.UNIT;
        }
        String tmp = ctx.nextTemp("t");
        ctx.emitLine(resultType.cppName() + " " + tmp + " = " + resultType.defaultInitExpr() + ";");
        emitExprInto(ctx, expr, tmp, resultType);
        return rvalueTemp(tmp, resultType);
    }

    private void emitWhile(EmitCtx ctx, HirExpr.While w, String targetVar, CppType targetType) {
        String brkLbl = ctx.nextTemp("w_brk");
        String cntLbl = ctx.nextTemp("w_cnt");
        if (targetVar != null) {
            ctx.emitLine(targetVar + " = " + targetType.defaultInitExpr() + ";");
        }
        ctx.emitLine("for (;;) {");
        ctx.indent++;
        CppVal cond = exprs.evalAsBool(ctx, w.cond());
        ctx.emitLine("if (!(" + cond.expr() + ")) break;");
        ctx.loops.push(new LoopCtx(brkLbl, cntLbl, targetVar, targetType));
        try {
            ctx.emitLine("{");
            ctx.indent++;
            emitExprInto(ctx, w.body(), targetVar, targetType);
            ctx.indent--;
            ctx.emitLine("}");
        } finally {
            ctx.loops.pop();
        }
        ctx.emitLine(cntLbl + ": ;");
        ctx.indent--;
        ctx.emitLine("}");
        ctx.emitLine(brkLbl + ": ;");
    }

    private void emitFor(EmitCtx ctx, HirExpr.For f, String targetVar, CppType targetType) {
        if (f.countedRange() == null) {
            collections.emitGeneralForLoop(ctx, f, targetVar, targetType);
            return;
        }
        HirExpr.CountedRangeLoop cr = f.countedRange();
        PrimitiveKind elemKind = cr.elemKind();
        boolean isLong = elemKind == PrimitiveKind.LONG;
        PrimitiveKind loopKind = isLong ? PrimitiveKind.LONG : PrimitiveKind.INT;
        CppType loopCppType = new CppType.Scalar(loopKind);
        String loopT = loopCppType.cppName();
        String uT = isLong ? "uint64_t" : "uint32_t";

        if (targetVar != null) {
            ctx.emitLine(targetVar + " = " + targetType.defaultInitExpr() + ";");
        }
        String brkLbl = ctx.nextTemp("f_brk");
        String cntLbl = ctx.nextTemp("f_cnt");

        ctx.emitLine("{");
        ctx.indent++;
        CppVal startVal = exprs.evalCoerced(ctx, cr.start(), loopCppType);
        String vStart = ctx.nextTemp("r_start");
        ctx.emitLine(loopT + " " + vStart + " = " + startVal.expr() + ";");

        CppVal endVal = exprs.evalCoerced(ctx, cr.end(), loopCppType);
        String vEnd = ctx.nextTemp("r_end");
        ctx.emitLine(loopT + " " + vEnd + " = " + endVal.expr() + ";");

        String vStep = ctx.nextTemp("r_step");
        if (cr.step() == null) {
            ctx.emitLine(loopT + " " + vStep + " = 1;");
        } else {
            CppVal stepVal = exprs.evalCoerced(ctx, cr.step(), loopCppType);
            ctx.emitLine(loopT + " " + vStep + " = " + stepVal.expr() + ";");
            int site = recordSite(ctx, f.meta());
            ctx.emitLine(
                    "if ("
                            + vStep
                            + " <= 0) babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_utf8(\"Range step must be positive: \", 29), babble::bb_to_str("
                            + vStep
                            + ")), "
                            + site
                            + "u);");
        }

        String nonEmptyCmp = cr.inclusive() ? " <= " : " < ";
        ctx.emitLine("if (" + vStart + nonEmptyCmp + vEnd + ") {");
        ctx.indent++;
        String vSpan = ctx.nextTemp("r_span");
        String exclSub = cr.inclusive() ? "0u" : "1u";
        ctx.emitLine(
                uT
                        + " "
                        + vSpan
                        + " = static_cast<"
                        + uT
                        + ">("
                        + vEnd
                        + ") - static_cast<"
                        + uT
                        + ">("
                        + vStart
                        + ") - "
                        + exclSub
                        + ";");
        String vLast = ctx.nextTemp("r_last");
        ctx.emitLine(
                loopT
                        + " "
                        + vLast
                        + " = static_cast<"
                        + loopT
                        + ">(static_cast<"
                        + uT
                        + ">("
                        + vStart
                        + ") + ("
                        + vSpan
                        + " / static_cast<"
                        + uT
                        + ">("
                        + vStep
                        + ")) * static_cast<"
                        + uT
                        + ">("
                        + vStep
                        + "));");

        String vIdx = ctx.nextTemp("r_idx");
        String initIdx = cr.descending() ? vLast : vStart;
        String stopIdx = cr.descending() ? vStart : vLast;
        ctx.emitLine(loopT + " " + vIdx + " = " + initIdx + ";");
        ctx.emitLine("for (;;) {");
        ctx.indent++;
        if (f.loopVar() != null) {
            CppType lvType = new CppType.Scalar(elemKind);
            LocalSlot lvSlot = ensureLocal(ctx, f.loopVar(), lvType, true);
            String castIdx =
                    elemKind == loopKind
                            ? vIdx
                            : "static_cast<" + lvType.cppName() + ">(" + vIdx + ")";
            exprs.writeLocalSlot(ctx, lvSlot, new CppVal(castIdx, lvType), f.meta().line());
        }
        ctx.loops.push(new LoopCtx(brkLbl, cntLbl, targetVar, targetType));
        try {
            ctx.emitLine("{");
            ctx.indent++;
            emitStmtListInto(ctx, f.body(), targetVar, targetType);
            ctx.indent--;
            ctx.emitLine("}");
        } finally {
            ctx.loops.pop();
        }
        ctx.emitLine(cntLbl + ": ;");
        ctx.emitLine("if (" + vIdx + " == " + stopIdx + ") break;");
        String stepOp = cr.descending() ? " - " : " + ";
        ctx.emitLine(
                vIdx
                        + " = static_cast<"
                        + loopT
                        + ">(static_cast<"
                        + uT
                        + ">("
                        + vIdx
                        + ")"
                        + stepOp
                        + "static_cast<"
                        + uT
                        + ">("
                        + vStep
                        + "));");
        ctx.indent--;
        ctx.emitLine("}");
        ctx.indent--;
        ctx.emitLine("}");
        ctx.emitLine(brkLbl + ": ;");
        ctx.indent--;
        ctx.emitLine("}");
    }

    private void emitMatch(EmitCtx ctx, HirExpr.Match m, String targetVar, CppType targetType) {
        ctx.emitLine("{");
        ctx.indent++;
        CppVal scrut = exprs.eval(ctx, m.scrutinee());
        String sVar;
        CppType sType;
        if (m.scrutineeVar() != null) {
            LocalSlot slot = ensureLocal(ctx, m.scrutineeVar(), scrut.type(), true);
            exprs.writeLocalSlot(ctx, slot, scrut, m.meta().line());
            sVar = slot.isCell() ? slot.cppName() + "->value" : slot.cppName();
            sType = slot.type();
        } else {
            sVar = ctx.nextTemp("scrut");
            sType = scrut.type();
            String sInit =
                    (sType instanceof CppType.HeapRef hr
                                    && hr.isUniquePtr()
                                    && !scrut.moved()
                                    && !scrut.expr().endsWith(")")
                                    && !scrut.expr().startsWith("std::move("))
                            ? "std::move(" + scrut.expr() + ")"
                            : scrut.expr();
            ctx.emitLine(sType.cppName() + " " + sVar + " = " + sInit + ";");
        }
        CppVal scrutVal = new CppVal(sVar, sType);
        String doneLbl = ctx.nextTemp("m_done");

        for (HirExpr.MatchArm arm : m.arms()) {
            if (CppLocalScopeAnalyzer.tryEmitBlockScopedMatchArm(
                    this, ctx, scrutVal, arm, doneLbl, targetVar, targetType)) continue;
            ctx.emitLine("{");
            ctx.indent++;
            for (HirVar bv : arm.boundVars()) {
                ensureLocal(ctx, bv, linker.objects.resolveVarPayloadType(ctx.module, bv), true);
            }
            String patCond = emitPatternTest(ctx, scrutVal, arm.pattern());
            ctx.emitLine("if (" + patCond + ") {");
            ctx.indent++;
            if (arm.guard() != null) {
                CppVal gVal = exprs.evalAsBool(ctx, arm.guard());
                ctx.emitLine("if (" + gVal.expr() + ") {");
                ctx.indent++;
                emitExprInto(ctx, arm.body(), targetVar, targetType);
                ctx.emitLine("goto " + doneLbl + ";");
                ctx.indent--;
                ctx.emitLine("}");
            } else {
                emitExprInto(ctx, arm.body(), targetVar, targetType);
                ctx.emitLine("goto " + doneLbl + ";");
            }
            ctx.indent--;
            ctx.emitLine("}");
            ctx.indent--;
            ctx.emitLine("}");
        }
        if (m.elseArm() != null) {
            ctx.emitLine("{");
            ctx.indent++;
            if (m.elseArm().var() != null) {
                LocalSlot slot = ensureLocal(ctx, m.elseArm().var(), scrutVal.type(), true);
                exprs.writeLocalSlot(ctx, slot, scrutVal, m.elseArm().line());
            }
            emitExprInto(ctx, m.elseArm().body(), targetVar, targetType);
            ctx.indent--;
            ctx.emitLine("}");
        } else if (!m.exhaustive()) {
            int site = recordSite(ctx, m.meta());
            ctx.emitLine("babble::bb_throw_msg(\"Non-exhaustive match\", " + site + "u);");
        }
        ctx.emitLine(doneLbl + ": ;");
        ctx.indent--;
        ctx.emitLine("}");
    }

    String emitPatternTest(EmitCtx ctx, CppVal scrut, HirPattern pat) {
        return switch (pat) {
            case HirPattern.Wildcard ignored -> "true";
            case HirPattern.Const c -> {
                if (c.isNull()) {
                    yield exprs.emitIsNullExpr(scrut);
                }
                CppVal lit = exprs.emitConstObject(c.value());
                yield exprs.emitSameExpr(scrut, lit);
            }
            case HirPattern.ValueExpr v -> {
                CppVal rhs = exprs.eval(ctx, v.expr());
                yield exprs.emitSameExpr(scrut, rhs);
            }
            case HirPattern.TypeTest tt ->
                    exprs.emitDescriptorTestExpr(
                            ctx,
                            scrut,
                            tt.builtin(),
                            tt.target(),
                            tt.intersectionTargets(),
                            tt.descriptor(),
                            tt.line());
            case HirPattern.Bind b -> {
                String inner = b.inner() != null ? emitPatternTest(ctx, scrut, b.inner()) : "true";
                String condTmp = ctx.nextTemp("p_ok");
                ctx.emitLine("bool " + condTmp + " = (" + inner + ");");
                if (b.var() != null) {
                    CppType bt =
                            (b.inner() instanceof HirPattern.TypeTest tt && tt.descriptor() != null)
                                    ? CppTypes.fromDescriptorAndChecked(
                                            tt.descriptor(),
                                            null,
                                            false,
                                            linker.objects,
                                            b.var().capability(),
                                            BorrowFlavor.NONE)
                                    : scrut.type();
                    LocalSlot slot = ensureLocal(ctx, b.var(), bt, true);
                    ctx.emitLine("if (" + condTmp + ") {");
                    ctx.indent++;
                    CppVal bindVal =
                            (!scrut.type().equals(slot.type())
                                            && !(scrut.type() instanceof CppType.AnyRef)
                                            && !(slot.type() instanceof CppType.AnyRef))
                                    ? new CppVal(
                                            exprs.boxToAnyExpr(ctx, scrut, b.line()), CppTypes.ANY)
                                    : scrut;
                    exprs.writeLocalSlot(ctx, slot, bindVal, b.line());
                    ctx.indent--;
                    ctx.emitLine("}");
                }
                yield condTmp;
            }
            case HirPattern.Or o -> {
                if (o.alternatives().isEmpty()) {
                    yield "false";
                }
                String orTmp = ctx.nextTemp("or_ok");
                ctx.emitLine("bool " + orTmp + " = false;");
                for (HirPattern alt : o.alternatives()) {
                    ctx.emitLine("if (!" + orTmp + ") {");
                    ctx.indent++;
                    String c = emitPatternTest(ctx, scrut, alt);
                    ctx.emitLine(orTmp + " = (" + c + ");");
                    ctx.indent--;
                    ctx.emitLine("}");
                }
                yield orTmp;
            }
            case HirPattern.Relational r -> {
                CppVal rhs = exprs.materializeForSeq(ctx, exprs.eval(ctx, r.rhs()));
                if (r.op() != HirExpr.BinaryOp.EQ && r.op() != HirExpr.BinaryOp.NEQ) {
                    boolean scrutNullable = !(scrut.type() instanceof CppType.Scalar);
                    boolean rhsNullable = !(rhs.type() instanceof CppType.Scalar);
                    if (scrutNullable || rhsNullable) {
                        List<String> guards = new ArrayList<>(3);
                        if (scrutNullable) guards.add("!(" + exprs.emitIsNullExpr(scrut) + ")");
                        if (rhsNullable) guards.add("!(" + exprs.emitIsNullExpr(rhs) + ")");
                        CppVal s2 =
                                scrut.type() instanceof CppType.OptScalar oS
                                        ? new CppVal(
                                                "(" + scrut.expr() + ").val",
                                                new CppType.Scalar(oS.kind()))
                                        : scrut;
                        CppVal r2 =
                                rhs.type() instanceof CppType.OptScalar oR
                                        ? new CppVal(
                                                "(" + rhs.expr() + ").val",
                                                new CppType.Scalar(oR.kind()))
                                        : rhs;
                        guards.add("(" + exprs.emitComparisonOp(r.op(), s2, r2) + ")");
                        yield "(" + String.join(" && ", guards) + ")";
                    }
                }
                yield exprs.emitComparisonOp(r.op(), scrut, rhs);
            }
            case HirPattern.RangeTest rt -> {
                if (rt.isEnum()
                        || rt.stringElement()
                        || rt.elemKind() == PrimitiveKind.DOUBLE
                        || rt.step() != null
                        || !(scrut.type() instanceof CppType.Scalar)) {
                    CppVal rng =
                            collections.emitRange(
                                    ctx,
                                    new HirExpr.Range(
                                            rt.lo(),
                                            rt.hi(),
                                            rt.inclusive(),
                                            rt.elemKind(),
                                            rt.stringElement(),
                                            rt.enumTypeId(),
                                            ExprMeta.of(rt.line(), PrimitiveKind.NONE)));
                    if (rt.step() != null) {
                        CppVal st =
                                exprs.evalCoerced(
                                        ctx, rt.step(), new CppType.Scalar(PrimitiveKind.LONG));
                        rng =
                                new CppVal(
                                        "(" + rng.expr() + ")->with_step(" + st.expr() + ", 0u)",
                                        rng.type());
                    }
                    String eAny = exprs.boxToAnyExpr(ctx, scrut, rt.line());
                    String rAny = exprs.boxToAnyExpr(ctx, rng, rt.line());
                    yield "babble::bb_any_in_container(" + eAny + ", " + rAny + ", 0u)";
                }
                CppVal lo = exprs.eval(ctx, rt.lo());
                CppVal hi = exprs.eval(ctx, rt.hi());
                String ge = exprs.emitComparisonOp(HirExpr.BinaryOp.GTE, scrut, lo);
                String le =
                        exprs.emitComparisonOp(
                                rt.inclusive() ? HirExpr.BinaryOp.LTE : HirExpr.BinaryOp.LT,
                                scrut,
                                hi);
                if (rt.step() != null) {
                    CppVal step = exprs.eval(ctx, rt.step());
                    yield "(("
                            + ge
                            + ") && ("
                            + le
                            + ") && ((("
                            + scrut.expr()
                            + " - "
                            + lo.expr()
                            + ") % "
                            + step.expr()
                            + ") == 0))";
                }
                yield "((" + ge + ") && (" + le + "))";
            }
            case HirPattern.BabbleEnumConst ignored ->
                    collections.emitAdvancedPatternTest(ctx, scrut, pat);
            case HirPattern.Membership ignored ->
                    collections.emitAdvancedPatternTest(ctx, scrut, pat);
            case HirPattern.RecordDestructure ignored ->
                    collections.emitAdvancedPatternTest(ctx, scrut, pat);
            case HirPattern.SequenceDestructure ignored ->
                    collections.emitAdvancedPatternTest(ctx, scrut, pat);
        };
    }

    private void emitBreakStmt(EmitCtx ctx, HirExpr.Break b) {
        LoopCtx loop = ctx.loops.peek();
        if (loop == null) {
            linker.reportUnsupported(b.meta().line(), "break outside loop");
            return;
        }
        if (b.value() != null) {
            if (loop.resultVar() != null) {
                CppVal v = exprs.evalCoerced(ctx, b.value(), loop.resultType());
                ctx.emitLine(loop.resultVar() + " = " + v.expr() + ";");
            } else {
                emitStmt(ctx, b.value());
            }
        } else if (loop.resultVar() != null) {
            ctx.emitLine(loop.resultVar() + " = " + loop.resultType().defaultInitExpr() + ";");
        }
        ctx.emitLine("goto " + loop.breakLabel() + ";");
    }

    private static void emitContinueStmt(EmitCtx ctx) {
        LoopCtx loop = ctx.loops.peek();
        if (loop != null) {
            ctx.emitLine("goto " + loop.continueLabel() + ";");
        }
    }

    private void emitReturnStmt(EmitCtx ctx, HirExpr.Return r) {
        if (ctx.function == null && ctx.ownerClass == null) {
            if (r.value() != null) {
                emitStmt(ctx, r.value());
            }
            ctx.emitLine("return;");
            return;
        }
        if (ctx.function == null && ctx.ownerClass != null) {
            // Early `return` inside an `init` constructor returns the constructed `_self_handle`
            if (r.value() != null) {
                emitStmt(ctx, r.value());
            }
            ctx.emitLine("return _self_handle;");
            return;
        }
        if (r.value() == null) {
            ctx.emitLine("return " + ctx.returnType.defaultInitExpr() + ";");
        } else {
            CppVal val = exprs.evalReturnCoerced(ctx, r.value(), ctx.returnType);
            ctx.emitLine("return " + val.expr() + ";");
        }
    }

    private void emitThrowStmt(EmitCtx ctx, HirExpr.Throw t) {
        int site = recordSite(ctx, t.meta());
        CppVal v = exprs.eval(ctx, t.value());
        if (v.type() instanceof CppType.Exc) {
            ctx.emitLine("babble::bb_throw_exc(" + v.expr() + ", " + site + "u);");
        } else if (v.type() instanceof CppType.Str) {
            ctx.emitLine("babble::bb_throw_str(" + v.expr() + ", " + site + "u);");
        } else if (v.type() instanceof CppType.Scalar) {
            ctx.emitLine(
                    "babble::bb_throw_str(babble::bb_to_str(" + v.expr() + "), " + site + "u);");
        } else {
            String anyExpr = exprs.boxToAnyExpr(ctx, v, t.meta().line());
            ctx.emitLine("babble::bb_throw_any(" + anyExpr + ", " + site + "u);");
        }
    }
}
