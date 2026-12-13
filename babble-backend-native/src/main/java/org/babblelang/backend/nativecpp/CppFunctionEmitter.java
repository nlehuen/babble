package org.babblelang.backend.nativecpp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;

/**
 * Emits restricted-C++17 function definitions, module {@code init} routines, and structured control
 * flow ({@code Block}, {@code If}, {@code While}, {@code For}, {@code Try}, {@code Match}) ({@code
 * BIP050-I1}).
 */
final class CppFunctionEmitter {
    record CppVal(String expr, CppType type) {}

    record LocalSlot(int id, String cppName, CppType type, boolean needsDefFlag) {}

    record LoopCtx(String breakLabel, String continueLabel, String resultVar, CppType resultType) {}

    static final class EmitCtx {
        final ModuleEntry module;
        final FunctionEntry function; // null inside module init
        final String frameSymbol;
        final CppType returnType;
        final Map<Integer, LocalSlot> locals = new LinkedHashMap<>();
        final Deque<LoopCtx> loops = new ArrayDeque<>();
        boolean useMustTail;
        boolean useTailLoop;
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

    CppFunctionEmitter(CppProgramLinker linker) {
        this.linker = linker;
        this.exprs = new CppExprEmitter(this);
        this.calls = new CppCallAndCoreEmitter(this);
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
        if (v.cell()) {
            linker.reportUnsupported(0, "captured heap cell variable '" + v.name() + "'");
        }
        CppType effectiveHint = hintType;
        if ((effectiveHint == null || effectiveHint instanceof CppType.UnitType)
                && ctx.module.inferredOptVars.containsKey(v.id())) {
            effectiveHint = new CppType.OptScalar(ctx.module.inferredOptVars.get(v.id()));
        }
        CppType t = CppTypes.fromVar(v, effectiveHint);
        if (t instanceof CppType.Unsupported u) {
            linker.reportUnsupported(0, "variable '" + v.name() + "' " + u.reason());
            t = CppTypes.UNIT;
        }
        String cppName = CppNameMangler.localVarName(v.name(), v.id());
        boolean needsDef = v.mayBeUndefined() && !v.definitelyDefined();
        LocalSlot slot = new LocalSlot(v.id(), cppName, t, needsDef);
        ctx.locals.put(v.id(), slot);
        if (declareNow) {
            String pad = ctx.useTailLoop ? "        " : "    ";
            ctx.prologue
                    .append(pad)
                    .append(t.cppName())
                    .append(' ')
                    .append(cppName)
                    .append(" = ")
                    .append(t.defaultInitExpr())
                    .append(";\n");
            if (needsDef) {
                ctx.prologue.append(pad).append("bool ").append(cppName).append("_def = false;\n");
            }
        }
        return slot;
    }

    CppModuleModel.RenderedFunc emitFunction(ModuleEntry me, FunctionEntry fe) {
        HirFunction fn = fe.hir();
        EmitCtx ctx = new EmitCtx(me, fe, fe.frameSymbol(), fe.returnType());

        StringBuilder sig = new StringBuilder();
        sig.append("static ")
                .append(fe.returnType().cppName())
                .append(' ')
                .append(fe.cppName())
                .append('(');
        List<HirParam> params = fn.params();
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            CppType pt = fe.paramTypes().get(i);
            String pCpp =
                    p.var() != null
                            ? CppNameMangler.localVarName(p.name(), p.var().id())
                            : "p_" + CppNameMangler.sanitize(p.name()) + "_" + i;
            if (p.var() != null) {
                ctx.locals.put(p.var().id(), new LocalSlot(p.var().id(), pCpp, pt, false));
            }
            if (i > 0) {
                sig.append(", ");
            }
            sig.append(pt.cppName()).append(' ').append(pCpp);
        }
        sig.append(')');
        if (fe.nothrow()) {
            sig.append(" noexcept");
        }
        String decl = sig + ";";

        boolean hasSelfTail = containsSelfTailCall(fn.body());
        boolean hasTry = containsTry(fn.body());
        boolean allTrivial = fe.returnType().isTriviallyDestructible();
        for (CppType pt : fe.paramTypes()) {
            if (!pt.isTriviallyDestructible()) {
                allTrivial = false;
                break;
            }
        }
        if (allTrivial && containsNonTrivialDef(fn.body())) {
            allTrivial = false;
        }
        ctx.useMustTail = hasSelfTail && allTrivial && !hasTry;
        ctx.useTailLoop = hasSelfTail && !ctx.useMustTail;

        StringBuilder full = new StringBuilder();
        full.append(sig).append(" {\n");
        if (ctx.useTailLoop) {
            full.append("    for (;;) {\n");
            ctx.indent = 2;
        }
        emitBodyForReturn(ctx, fn.body(), fe.returnType());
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
        full.append("    if (g_m").append(me.index).append("_state != 0) return;\n");
        full.append("    g_m").append(me.index).append("_state = 1;\n");
        if (!stmts.isEmpty()) {
            full.append("    try {\n");
            full.append(ctx.prologue);
            full.append(ctx.out);
            full.append("    } catch (...) {\n");
            full.append("        g_m").append(me.index).append("_state = 0;\n");
            full.append("        throw;\n");
            full.append("    }\n");
        }
        full.append("    g_m").append(me.index).append("_state = 2;\n");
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
                    ctx.emitLine("{");
                    ctx.indent++;
                    emitBodyForReturn(ctx, b.statements(), expectedReturn);
                    ctx.indent--;
                    ctx.emitLine("}");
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
                CppVal val = exprs.evalCoerced(ctx, expr, expectedReturn);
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
                if (v.var().mayBeUndefined() && !v.var().definitelyDefined()) {
                    exprs.eval(ctx, expr);
                }
            }
            case HirExpr.FunctionRef ignored -> {}
            case HirExpr.Block b -> {
                if (!b.statements().isEmpty()) {
                    ctx.emitLine("{");
                    ctx.indent++;
                    for (HirExpr s : b.statements()) {
                        emitStmt(ctx, s);
                    }
                    ctx.indent--;
                    ctx.emitLine("}");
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
            case HirExpr.Try t -> emitTry(ctx, t, null, CppTypes.UNIT);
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

    /**
     * Evaluates a statement list, storing its final expression into {@code targetVar} if non-null.
     */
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
                ctx.emitLine("{");
                ctx.indent++;
                emitStmtListInto(ctx, b.statements(), targetVar, targetType);
                ctx.indent--;
                ctx.emitLine("}");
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
            case HirExpr.Try t -> emitTry(ctx, t, targetVar, targetType);
            case HirExpr.Match m -> emitMatch(ctx, m, targetVar, targetType);
            case HirExpr.Literally l -> emitExprInto(ctx, l.body(), targetVar, targetType);
            default -> {
                CppVal val = exprs.evalCoerced(ctx, expr, targetType);
                ctx.emitLine(targetVar + " = " + val.expr() + ";");
            }
        }
    }

    CppVal hoistControlExpr(EmitCtx ctx, HirExpr expr, CppType resultType) {
        if (resultType instanceof CppType.Unsupported u) {
            linker.reportUnsupported(expr.meta().line(), u.reason());
            resultType = CppTypes.UNIT;
        }
        String tmp = ctx.nextTemp("t");
        ctx.emitLine(resultType.cppName() + " " + tmp + " = " + resultType.defaultInitExpr() + ";");
        emitExprInto(ctx, expr, tmp, resultType);
        return new CppVal(tmp, resultType);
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
            emitStmt(ctx, w.body());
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
            linker.reportUnsupported(f.meta().line(), "iterator/collection for-loop (BIP050-P2)");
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
                            + " <= 0) babble::bb_throw_msg(\"Range step must be > 0\", "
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
            ctx.emitLine(lvSlot.cppName() + " = " + castIdx + ";");
            if (lvSlot.needsDefFlag()) {
                ctx.emitLine(lvSlot.cppName() + "_def = true;");
            }
        }
        ctx.loops.push(new LoopCtx(brkLbl, cntLbl, targetVar, targetType));
        try {
            ctx.emitLine("{");
            ctx.indent++;
            for (HirExpr s : f.body()) {
                emitStmt(ctx, s);
            }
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

    private void emitTry(EmitCtx ctx, HirExpr.Try t, String targetVar, CppType targetType) {
        boolean hasFinally = t.hasFinally() && !t.finallyBody().isEmpty();
        ctx.emitLine("{");
        ctx.indent++;
        String finFnName = null;
        if (hasFinally) {
            finFnName = ctx.nextTemp("fin_fn");
            ctx.emitLine("auto " + finFnName + " = [&]() {");
            ctx.indent++;
            for (HirExpr fs : t.finallyBody()) {
                emitStmt(ctx, fs);
            }
            ctx.indent--;
            ctx.emitLine("};");
            if (t.finallyNothrow()) {
                String guardName = ctx.nextTemp("fin_guard");
                ctx.emitLine("auto " + guardName + " = babble::make_finally(" + finFnName + ");");
            }
        }

        if (hasFinally && !t.finallyNothrow()) {
            ctx.emitLine("try {");
            ctx.indent++;
            String guardName = ctx.nextTemp("fin_tguard");
            ctx.emitLine(
                    "auto " + guardName + " = babble::make_throwing_finally(" + finFnName + ");");
            emitTryAndCatches(ctx, t, targetVar, targetType);
            ctx.indent--;
            String primVar = ctx.nextTemp("prim_ex");
            String secVar = ctx.nextTemp("sec_ex");
            ctx.emitLine("} catch (babble::BabbleThrown& " + primVar + ") {");
            ctx.indent++;
            ctx.emitLine("try {");
            ctx.indent++;
            ctx.emitLine(finFnName + "();");
            ctx.indent--;
            ctx.emitLine("} catch (babble::BabbleThrown& " + secVar + ") {");
            ctx.indent++;
            ctx.emitLine(primVar + ".exc.add_suppressed(" + secVar + ".exc);");
            ctx.indent--;
            ctx.emitLine("}");
            ctx.emitLine("throw;");
            ctx.indent--;
            ctx.emitLine("}");
        } else {
            emitTryAndCatches(ctx, t, targetVar, targetType);
        }
        ctx.indent--;
        ctx.emitLine("}");
    }

    private void emitTryAndCatches(
            EmitCtx ctx, HirExpr.Try t, String targetVar, CppType targetType) {
        if (t.catches().isEmpty()) {
            emitStmtListInto(ctx, t.tryBody(), targetVar, targetType);
            return;
        }
        ctx.emitLine("try {");
        ctx.indent++;
        emitStmtListInto(ctx, t.tryBody(), targetVar, targetType);
        ctx.indent--;
        String caughtVar = ctx.nextTemp("caught");
        ctx.emitLine("} catch (babble::BabbleThrown& " + caughtVar + ") {");
        ctx.indent++;
        boolean handledAll = false;
        for (int i = 0; i < t.catches().size(); i++) {
            HirExpr.HirCatch hc = t.catches().get(i);
            String cond = buildCatchCondition(hc, caughtVar);
            if ("true".equals(cond)) {
                if (i > 0) {
                    ctx.emitLine("else {");
                    ctx.indent++;
                }
                bindCatchVar(ctx, hc, caughtVar);
                emitStmtListInto(ctx, hc.body(), targetVar, targetType);
                if (i > 0) {
                    ctx.indent--;
                    ctx.emitLine("}");
                }
                handledAll = true;
                break;
            } else {
                ctx.emitLine((i == 0 ? "if (" : "else if (") + cond + ") {");
                ctx.indent++;
                bindCatchVar(ctx, hc, caughtVar);
                emitStmtListInto(ctx, hc.body(), targetVar, targetType);
                ctx.indent--;
                ctx.emitLine("}");
            }
        }
        if (!handledAll) {
            ctx.emitLine("else { throw; }");
        }
        ctx.indent--;
        ctx.emitLine("}");
    }

    private static String buildCatchCondition(HirExpr.HirCatch hc, String caughtVar) {
        if (hc.target() == null || hc.target().jvmCatchTypes() == null) {
            return "true";
        }
        for (String jt : hc.target().jvmCatchTypes()) {
            if (jt == null
                    || jt.contains("BabbleException")
                    || jt.contains("ThrownException")
                    || jt.equals("java/lang/Throwable")
                    || jt.equals("java/lang/Exception")
                    || jt.equals("java/lang/RuntimeException")) {
                return "true";
            }
            if (jt.equals("java/lang/ArithmeticException")) {
                return "("
                        + caughtVar
                        + ".exc.get() && "
                        + caughtVar
                        + ".exc.get()->is_java_arith)";
            }
        }
        return "true";
    }

    private void bindCatchVar(EmitCtx ctx, HirExpr.HirCatch hc, String caughtVar) {
        if (hc.var() != null) {
            LocalSlot slot = ensureLocal(ctx, hc.var(), CppTypes.EXC, true);
            ctx.emitLine(slot.cppName() + " = " + caughtVar + ".exc;");
            if (slot.needsDefFlag()) {
                ctx.emitLine(slot.cppName() + "_def = true;");
            }
        }
    }

    private void emitMatch(EmitCtx ctx, HirExpr.Match m, String targetVar, CppType targetType) {
        ctx.emitLine("{");
        ctx.indent++;
        CppVal scrut = exprs.eval(ctx, m.scrutinee());
        String sVar;
        if (m.scrutineeVar() != null) {
            LocalSlot slot = ensureLocal(ctx, m.scrutineeVar(), scrut.type(), true);
            ctx.emitLine(slot.cppName() + " = " + scrut.expr() + ";");
            sVar = slot.cppName();
        } else {
            sVar = ctx.nextTemp("scrut");
            ctx.emitLine(scrut.type().cppName() + " " + sVar + " = " + scrut.expr() + ";");
        }
        CppVal scrutVal = new CppVal(sVar, scrut.type());
        String doneLbl = ctx.nextTemp("m_done");

        for (HirExpr.MatchArm arm : m.arms()) {
            ctx.emitLine("{");
            ctx.indent++;
            for (HirVar bv : arm.boundVars()) {
                ensureLocal(ctx, bv, scrutVal.type(), true);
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
                ctx.emitLine(slot.cppName() + " = " + sVar + ";");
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

    private String emitPatternTest(EmitCtx ctx, CppVal scrut, HirPattern pat) {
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
                    exprs.emitDescriptorTestExpr(scrut, tt.builtin(), tt.descriptor(), tt.line());
            case HirPattern.Bind b -> {
                String inner = b.inner() != null ? emitPatternTest(ctx, scrut, b.inner()) : "true";
                String condTmp = ctx.nextTemp("p_ok");
                ctx.emitLine("bool " + condTmp + " = (" + inner + ");");
                if (b.var() != null) {
                    CppType bt =
                            (b.inner() instanceof HirPattern.TypeTest tt && tt.descriptor() != null)
                                    ? CppTypes.fromDescriptorAndChecked(
                                            tt.descriptor(), null, false)
                                    : scrut.type();
                    LocalSlot slot = ensureLocal(ctx, b.var(), bt, true);
                    ctx.emitLine(
                            "if ("
                                    + condTmp
                                    + ") { "
                                    + slot.cppName()
                                    + " = "
                                    + exprs.coerce(ctx, scrut, slot.type(), b.line()).expr()
                                    + "; }");
                }
                yield condTmp;
            }
            case HirPattern.Or o -> {
                List<String> parts = new ArrayList<>(o.alternatives().size());
                for (HirPattern alt : o.alternatives()) {
                    parts.add("(" + emitPatternTest(ctx, scrut, alt) + ")");
                }
                yield parts.isEmpty() ? "false" : String.join(" || ", parts);
            }
            case HirPattern.Relational r -> {
                CppVal rhs = exprs.eval(ctx, r.rhs());
                yield exprs.emitComparisonOp(r.op(), scrut, rhs);
            }
            case HirPattern.RangeTest rt -> {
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
            case HirPattern.BabbleEnumConst ec -> {
                linker.reportUnsupported(ec.line(), "enum match pattern (BIP050-P2)");
                yield "false";
            }
            case HirPattern.Membership mb -> {
                linker.reportUnsupported(mb.line(), "collection membership pattern (BIP050-P2)");
                yield "false";
            }
            case HirPattern.RecordDestructure rd -> {
                linker.reportUnsupported(rd.line(), "record destructure pattern (BIP050-P2)");
                yield "false";
            }
            case HirPattern.SequenceDestructure sd -> {
                linker.reportUnsupported(sd.line(), "sequence destructure pattern (BIP050-P2)");
                yield "false";
            }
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
        if (ctx.function == null) {
            if (r.value() != null) {
                emitStmt(ctx, r.value());
            }
            ctx.emitLine("return;");
            return;
        }
        if (r.value() == null) {
            ctx.emitLine("return " + ctx.returnType.defaultInitExpr() + ";");
        } else {
            CppVal val = exprs.evalCoerced(ctx, r.value(), ctx.returnType);
            ctx.emitLine("return " + val.expr() + ";");
        }
    }

    private void emitThrowStmt(EmitCtx ctx, HirExpr.Throw t) {
        int site = recordSite(ctx, t.meta());
        CppVal v = exprs.eval(ctx, t.value());
        if (v.type() instanceof CppType.Exc) {
            ctx.emitLine("babble::bb_throw_exc(" + v.expr() + ", " + site + "u);");
        } else {
            ctx.emitLine(
                    "babble::bb_throw_str(babble::bb_to_str(" + v.expr() + "), " + site + "u);");
        }
    }

    private static boolean containsNonTrivialDef(List<HirExpr> list) {
        for (HirExpr e : list) {
            if (containsNonTrivialDefExpr(e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsNonTrivialDefExpr(HirExpr e) {
        if (e == null) return false;
        return switch (e) {
            case HirExpr.Def d -> {
                if (d.value() != null) {
                    CppType dt = CppTypes.fromMeta(d.value().meta());
                    if (!dt.isTriviallyDestructible()) yield true;
                }
                yield containsNonTrivialDefExpr(d.value());
            }
            case HirExpr.Binary b -> {
                if (b.meta() != null && b.meta().stringType()) yield true;
                yield containsNonTrivialDefExpr(b.left()) || containsNonTrivialDefExpr(b.right());
            }
            case HirExpr.Block b -> containsNonTrivialDef(b.statements());
            case HirExpr.If i ->
                    containsNonTrivialDefExpr(i.cond())
                            || containsNonTrivialDefExpr(i.thenBranch())
                            || containsNonTrivialDefExpr(i.elseBranch());
            case HirExpr.While w ->
                    containsNonTrivialDefExpr(w.cond()) || containsNonTrivialDefExpr(w.body());
            case HirExpr.For f -> containsNonTrivialDef(f.body());
            case HirExpr.Match m -> {
                if (!CppTypes.fromMeta(m.scrutinee().meta()).isTriviallyDestructible()) yield true;
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (containsNonTrivialDefExpr(arm.body())) yield true;
                }
                yield m.elseArm() != null && containsNonTrivialDefExpr(m.elseArm().body());
            }
            case HirExpr.Literally l -> containsNonTrivialDefExpr(l.body());
            default -> false;
        };
    }

    private static boolean containsSelfTailCall(List<HirExpr> list) {
        for (HirExpr e : list) {
            if (containsSelfTailCallExpr(e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsSelfTailCallExpr(HirExpr e) {
        if (e == null) return false;
        return switch (e) {
            case HirExpr.SelfTailCall ignored -> true;
            case HirExpr.Block b -> containsSelfTailCall(b.statements());
            case HirExpr.If i ->
                    containsSelfTailCallExpr(i.thenBranch())
                            || containsSelfTailCallExpr(i.elseBranch());
            case HirExpr.Match m -> {
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (containsSelfTailCallExpr(arm.body())) yield true;
                }
                yield m.elseArm() != null && containsSelfTailCallExpr(m.elseArm().body());
            }
            case HirExpr.Try t ->
                    containsSelfTailCall(t.tryBody())
                            || t.catches().stream().anyMatch(c -> containsSelfTailCall(c.body()))
                            || containsSelfTailCall(t.finallyBody());
            case HirExpr.Literally l -> containsSelfTailCallExpr(l.body());
            default -> false;
        };
    }

    private static boolean containsTry(List<HirExpr> list) {
        for (HirExpr e : list) {
            if (containsTryExpr(e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTryExpr(HirExpr e) {
        if (e == null) return false;
        return switch (e) {
            case HirExpr.Try ignored -> true;
            case HirExpr.Block b -> containsTry(b.statements());
            case HirExpr.If i ->
                    containsTryExpr(i.cond())
                            || containsTryExpr(i.thenBranch())
                            || containsTryExpr(i.elseBranch());
            case HirExpr.While w -> containsTryExpr(w.cond()) || containsTryExpr(w.body());
            case HirExpr.For f -> containsTry(f.body());
            case HirExpr.Match m -> {
                if (containsTryExpr(m.scrutinee())) yield true;
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (containsTryExpr(arm.guard()) || containsTryExpr(arm.body())) yield true;
                }
                yield m.elseArm() != null && containsTryExpr(m.elseArm().body());
            }
            case HirExpr.Def d -> containsTryExpr(d.value());
            case HirExpr.Literally l -> containsTryExpr(l.body());
            default -> false;
        };
    }
}
