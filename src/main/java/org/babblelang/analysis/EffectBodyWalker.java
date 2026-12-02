package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.common.ClassShape;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Operators;

/**
 * Intra-procedural ANTLR body walker extracted from {@link EffectChecker} ({@code BIP027-I3},
 * refactored in {@code BIP052-I1} to isolate flow state in {@link EffectFlowState} and abstract
 * ownership/escape transitions in {@link EffectEscapeRules}, with zero {@code java.lang.reflect.*}
 * imports).
 */
final class EffectBodyWalker implements EffectDiagnosticPort {
    final EffectChecker ec;
    final TypingResults typingResults;
    final CallTargetResolver calls;

    final ParserRuleContext owner;
    final ScopeNode ownerScope;
    final List<? extends ParserRuleContext> params;
    final EffectChecker.ParsedPrefix declaredPrefix;
    final Set<BabbleParser.FunctionLiteralContext> frameChain;
    final Set<BabbleParser.FunctionLiteralContext> callingFrameChain;

    final EffectFlowState state;
    final EffectFlowState.CallableConfig config;
    final EffectFlowState.FlowEnv flow;
    final EffectFlowState.EffectAccum accum;
    final EffectFlowState.SymbolicFlowBuilder symbolic;

    final Set<String> reportedMessages = new HashSet<>();
    final Deque<MatchEffectAnalyzer.CasePureFrame> casePureStack = new ArrayDeque<>();

    EffectBodyWalker(
            EffectChecker ec,
            ParserRuleContext owner,
            ScopeNode ownerScope,
            List<? extends ParserRuleContext> params,
            boolean inferMut,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean mutThis,
            boolean borrowThis,
            EffectChecker.ParsedPrefix declaredPrefix,
            Set<BabbleParser.FunctionLiteralContext> frameChain,
            boolean emitDiagnostics) {
        this(
                ec,
                owner,
                ownerScope,
                params,
                inferMut,
                mutParams,
                borrowParams,
                uniqueParams,
                mutThis,
                borrowThis,
                declaredPrefix,
                frameChain,
                emitDiagnostics,
                emitDiagnostics);
    }

    EffectBodyWalker(
            EffectChecker ec,
            ParserRuleContext owner,
            ScopeNode ownerScope,
            List<? extends ParserRuleContext> params,
            boolean inferMut,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean mutThis,
            boolean borrowThis,
            EffectChecker.ParsedPrefix declaredPrefix,
            Set<BabbleParser.FunctionLiteralContext> frameChain,
            boolean emitDiagnostics,
            boolean verifyCasePurity) {
        this.ec = ec;
        this.typingResults = ec.checker.results();
        this.calls = new CallTargetResolver(ec, this);
        this.owner = owner;
        this.ownerScope = ownerScope;
        this.params = params;
        this.declaredPrefix = declaredPrefix;
        this.frameChain = frameChain;
        this.callingFrameChain =
                owner instanceof BabbleParser.FunctionLiteralContext fnOwner
                        ? ec.activeCallingFrameChain(fnOwner)
                        : Set.of();

        int pCount = params.size();
        List<Object> paramKeys = new ArrayList<>(pCount);
        Map<Object, Integer> paramIndex = new IdentityHashMap<>();
        String[] paramNames = new String[pCount];
        boolean[] paramDeclaredShared = new boolean[pCount];
        boolean[] paramDeclaredUnique = new boolean[pCount];
        boolean[] paramInCalling = new boolean[pCount];
        boolean isFn = owner instanceof BabbleParser.FunctionLiteralContext;
        boolean isFnOrInit = isFn || owner instanceof BabbleParser.InitExpressionContext;
        for (int i = 0; i < pCount; i++) {
            ParserRuleContext p = params.get(i);
            paramKeys.add(p);
            paramIndex.put(p, i);
            String name = ScopeAnalysis.paramId(p).getText();
            paramNames[i] = name;
            if (isFnOrInit) {
                EffectChecker.ParamMods pm = ec.modifiers.parseParamMods(p, false);
                paramDeclaredShared[i] = pm.shared();
                paramDeclaredUnique[i] = pm.unique();
                paramInCalling[i] =
                        isFn
                                ? EffectModifiers.inCallingClause(
                                        (BabbleParser.FunctionLiteralContext) owner, name)
                                : EffectModifiers.inCallingClause(
                                        (BabbleParser.InitExpressionContext) owner, name);
            }
        }
        Set<Integer> forwardedParams =
                owner instanceof BabbleParser.FunctionLiteralContext fn
                        ? EffectModifiers.resolveForwardedParamIndices(fn)
                        : owner instanceof BabbleParser.InitExpressionContext init
                                ? EffectModifiers.resolveForwardedParamIndices(init)
                                : Set.of();
        Map<Object, Integer> pseudoForwarded = new IdentityHashMap<>();
        Map<Integer, String> pseudoForwardedNames = new HashMap<>();
        if (owner instanceof BabbleParser.FunctionLiteralContext fn
                && EffectModifiers.capturesCallbacks(fn)) {
            for (org.antlr.v4.runtime.tree.TerminalNode id :
                    fn.effectPrefix().callingClause().ID()) {
                ParserRuleContext captured =
                        TypeAnnotations.enclosingParameter(fn.effectPrefix(), id.getText());
                if (captured instanceof BabbleParser.FnParamContext param
                        && EffectModifiers.capturesCallback(fn, param)
                        && !pseudoForwarded.containsKey(param)) {
                    int bit = pCount + pseudoForwarded.size();
                    pseudoForwarded.put(param, bit);
                    pseudoForwardedNames.put(bit, param.ID().getText());
                }
            }
        }
        boolean trackSymbolic =
                !emitDiagnostics
                        && isFn
                        && !declaredPrefix.axiom()
                        && !declaredPrefix.explicitVolatile()
                        && forwardedParams.isEmpty()
                        && !params.isEmpty();
        boolean constrainedPureOrHermetic =
                !declaredPrefix.axiom()
                        && (declaredPrefix.effects().contains(Effect.PURE)
                                || declaredPrefix.effects().contains(Effect.HERMETIC));
        Set<Object> frameKeys = Collections.newSetFromMap(new IdentityHashMap<>());
        frameKeys.addAll(frameChain);
        Set<Object> callingFrameKeys = Collections.newSetFromMap(new IdentityHashMap<>());
        callingFrameKeys.addAll(callingFrameChain);

        EffectFlowState.CallableConfig cfg =
                new EffectFlowState.CallableConfig(
                        owner,
                        List.copyOf(paramKeys),
                        paramIndex,
                        paramNames,
                        paramDeclaredShared,
                        paramDeclaredUnique,
                        paramInCalling,
                        inferMut,
                        isFn,
                        isFnOrInit,
                        declaredPrefix.axiom(),
                        declaredPrefix.explicitVolatile(),
                        declaredPrefix.explicitSharedThis(),
                        constrainedPureOrHermetic,
                        forwardedParams,
                        pseudoForwarded,
                        pseudoForwardedNames,
                        frameKeys,
                        callingFrameKeys,
                        trackSymbolic,
                        emitDiagnostics,
                        verifyCasePurity);
        boolean terminating =
                !ec.cyclicCallables.contains(owner) || ec.scpTerminatingCallables.contains(owner);
        this.state =
                new EffectFlowState(
                        cfg,
                        mutParams,
                        borrowParams,
                        uniqueParams,
                        mutThis,
                        borrowThis,
                        terminating);
        this.config = state.config;
        this.flow = state.flow;
        this.accum = state.accum;
        this.symbolic = state.symbolic;

        for (int i = 0; i < pCount; i++) {
            ParserRuleContext p = params.get(i);
            Type pType = ec.checker.typeOfDeclarationForEffects(p);
            boolean isUnique = i < uniqueParams.length && uniqueParams[i];
            if (isUnique) {
                boolean borrowed = i < borrowParams.length && borrowParams[i];
                flow.env.put(
                        p,
                        Reachability.Origin.ofUniqueParam(
                                i, p, ec.javaResolver.isDeeplyImmutable(pType), borrowed));
            } else {
                flow.env.put(
                        p,
                        Reachability.Origin.ofParam(
                                i, p, ec.javaResolver.isDeeplyImmutable(pType)));
            }
        }
    }

    // ---------------------------------------------------------------- EffectDiagnosticPort

    @Override
    public void report(String message, Object siteKey) {
        if (siteKey instanceof ParserRuleContext at) {
            reportOnce(message, at);
        }
    }

    @Override
    public void checkCaseTargetMutation(
            Reachability.Origin target, String reason, Object siteKey, boolean shallow) {
        MatchEffectAnalyzer.checkCaseTargetMutation(
                this, target, reason, siteKey instanceof ParserRuleContext p ? p : owner, shallow);
    }

    @Override
    public void checkCaseConsume(Object declKey, String action, Object siteKey) {
        if (declKey instanceof ParserRuleContext decl && siteKey instanceof ParserRuleContext at) {
            MatchEffectAnalyzer.checkCaseConsume(this, decl, action, at);
        }
    }

    @Override
    public void checkCaseFrameWrite(Object siteKey) {
        MatchEffectAnalyzer.checkCaseFrameWrite(
                this, siteKey instanceof BabbleParser.ExpressionContext p ? p : null);
    }

    @Override
    public void checkCaseForwardedCallback(Object siteKey) {
        if (siteKey instanceof BabbleParser.ExpressionContext at) {
            MatchEffectAnalyzer.checkCaseForwardedCallback(this, at);
        }
    }

    @Override
    public void recordReturnedFrameLocals(Reachability.Origin retOrigin) {
        Set<Object> roots = Collections.newSetFromMap(new IdentityHashMap<>());
        roots.addAll(retOrigin.directKeys);
        for (Reachability.PathKey pk : retOrigin.paths) {
            roots.add(pk.root());
        }
        for (Reachability.PathKey pk : retOrigin.elementPaths) {
            roots.add(pk.root());
        }
        for (Object root : roots) {
            if (root instanceof ParserRuleContext decl) {
                BabbleParser.FunctionLiteralContext declFn = enclosingFunctionOfDecl(decl);
                if (declFn != null && declFn != owner && frameChain.contains(declFn)) {
                    ec.returnedFrameLocals
                            .computeIfAbsent(
                                    owner, k -> Collections.newSetFromMap(new IdentityHashMap<>()))
                            .add(decl);
                }
            }
        }
    }

    @Override
    public boolean isDeeplyImmutable(Type type) {
        return ec.javaResolver.isDeeplyImmutable(type);
    }

    // ---------------------------------------------------------------- Delegating escape helpers

    void recordTargetRead(Reachability.Origin orig, Type targetType) {
        EffectEscapeRules.recordTargetRead(state, orig, targetType, this);
    }

    void demoteUniqueOwner(Object ownerKey, Reachability.Origin taint) {
        EffectEscapeRules.demoteUniqueOwner(state, ownerKey, taint);
    }

    void dropUniqueKeepFresh(Object ownerKey) {
        EffectEscapeRules.dropUniqueKeepFresh(state, ownerKey);
    }

    void absorbElementIntoLocalContainer(Object ownerKey, Reachability.Origin taint) {
        EffectEscapeRules.absorbElementIntoLocalContainer(state, ownerKey, taint);
    }

    void absorbFieldIntoLocalContainer(
            Object ownerKey, String fieldName, Reachability.Origin taint) {
        EffectEscapeRules.absorbFieldIntoLocalContainer(state, ownerKey, fieldName, taint);
    }

    boolean isUnattachedUniqueOrImmutable(Reachability.Origin orig, Type type) {
        return EffectEscapeRules.isUnattachedUniqueOrImmutable(orig, type, this);
    }

    static boolean containsFrozen(Type type) {
        return EffectEscapeRules.containsFrozen(type);
    }

    Reachability.Origin bindLocalOrigin(
            ParserRuleContext decl, Reachability.Origin rhs, Type localType) {
        return EffectEscapeRules.bindLocalOrigin(state, decl, rhs, localType, this);
    }

    Reachability.Origin withLocalAliasKey(Reachability.Origin base, Object localKey, Type type) {
        return EffectEscapeRules.withLocalAliasKey(base, localKey, type, this);
    }

    void recordTargetMutation(
            Reachability.Origin target,
            ParserRuleContext targetExpr,
            String reason,
            ParserRuleContext at,
            boolean shallow) {
        boolean isErr =
                targetExpr instanceof BabbleParser.ExpressionContext expr
                        && effectiveType(expr) == Type.ERROR;
        EffectEscapeRules.recordTargetMutation(state, target, isErr, reason, at, shallow, this);
    }

    void markStoredIntoTarget(
            Reachability.Origin target,
            Reachability.Origin value,
            Type valueType,
            String fieldName,
            ParserRuleContext at) {
        EffectEscapeRules.markStoredIntoTarget(
                state, target, value, valueType, fieldName, at, this);
    }

    void markStoredOrigin(Reachability.Origin value, String destination, ParserRuleContext at) {
        EffectEscapeRules.markStoredOrigin(state, value, destination, at, false, this);
    }

    void markParamEscaped(int p, String destination, ParserRuleContext at) {
        EffectEscapeRules.markParamEscaped(state, p, destination, at, this);
    }

    void recordReturnOrigin(Reachability.Origin value, ParserRuleContext at) {
        EffectEscapeRules.recordReturnOrigin(
                state, value, at instanceof BabbleParser.ReturnExpressionContext, at, this);
    }

    Map<Object, Reachability.Origin> mergeEnvs(
            Map<Object, Reachability.Origin> a, Map<Object, Reachability.Origin> b) {
        return EffectFlowState.FlowEnv.mergeEnvs(a, b);
    }

    Map<Object, Reachability.Origin> widenEnvs(
            Map<Object, Reachability.Origin> a, Map<Object, Reachability.Origin> b) {
        return EffectFlowState.FlowEnv.widenEnvs(a, b);
    }

    static boolean envsEqual(
            Map<Object, Reachability.Origin> a, Map<Object, Reachability.Origin> b) {
        return EffectFlowState.FlowEnv.envsEqual(a, b);
    }

    void applyEffects(EffectSet callee) {
        accum.applyEffects(callee);
    }

    void applyCallableSummaryEffects(EffectChecker.CallableSummary summary) {
        accum.applyEffects(summary.effects());
        if (summary.throwsJavaError()) {
            accum.throwsJavaError = true;
        }
        accum.applyFrameOwners(config, summary.frameReadOwners(), summary.frameWriteOwners(), this);
    }

    void recordCallbackArgFlow(int cbIdx, int slotIdx, Reachability.Origin argOrigin) {
        symbolic.recordCallbackArgFlow(cbIdx, slotIdx, argOrigin);
    }

    SymbolicEffectSummary buildSymbolicSummary(
            EffectChecker.CallableSummary residual, EffectSet[] defaultCbEffects) {
        return symbolic.build(residual, defaultCbEffects);
    }

    // ---------------------------------------------------------------- Diagnostics & utilities

    static BabbleParser.ExpressionContext unwrapParens(BabbleParser.ExpressionContext expr) {
        while (expr instanceof BabbleParser.BlockExpressionContext be
                && be.block().expression().size() == 1) {
            expr = be.block().expression(0);
        }
        return expr;
    }

    ParserRuleContext resolveOwnedLocalDecl(BabbleParser.ExpressionContext expr) {
        BabbleParser.ExpressionContext unwrapped = unwrapParens(expr);
        if (!(unwrapped instanceof BabbleParser.SelectorContext sel) || sel.expression() != null) {
            return null;
        }
        ScopeNode occScope = ec.checker.occurrenceScopeOf(sel);
        Object resolved = ec.checker.resolveNameForEffects(sel.ID().getText(), occScope);
        if (!(resolved instanceof ParserRuleContext decl)) {
            return null;
        }
        if (config.paramIndex().containsKey(decl)) {
            return decl;
        }
        ScopeNode declScope = ec.pass.definitionScopes.get(decl);
        LoweringTargets.DefKind dKind =
                decl instanceof BabbleParser.DefExpressionContext d
                        ? ec.pass.analysis.lowering().defTarget(d).kind()
                        : null;
        if (owner instanceof BabbleParser.FunctionLiteralContext
                && isOwnedScopeLocal(decl, declScope, dKind)) {
            return decl;
        }
        return null;
    }

    void reportOnce(String msg, ParserRuleContext at) {
        if (!config.emitDiagnostics()) {
            return;
        }
        String key =
                at.getStart().getLine() + ":" + at.getStart().getCharPositionInLine() + ":" + msg;
        if (reportedMessages.add(key)) {
            ec.checker.effectDiagnostic(msg, at);
        }
    }

    void reportCasePureOnce(String msg, ParserRuleContext at) {
        if (!config.verifyCasePurity()) {
            return;
        }
        String key =
                at.getStart().getLine() + ":" + at.getStart().getCharPositionInLine() + ":" + msg;
        if (reportedMessages.add(key)) {
            ec.checker.effectDiagnostic(msg, at);
        }
    }

    // ---------------------------------------------------------------- AST body walking

    Reachability.Origin evalBlock(BabbleParser.BlockContext block, boolean isFunctionBody) {
        return evalBlock(block, isFunctionBody, false);
    }

    Reachability.Origin evalBlock(
            BabbleParser.BlockContext block, boolean isFunctionBody, boolean discardLast) {
        if (block == null) {
            return Reachability.Origin.IMMUTABLE;
        }
        List<BabbleParser.ExpressionContext> stmts = block.expression();
        Reachability.Origin last = Reachability.Origin.IMMUTABLE;
        for (int i = 0; i < stmts.size(); i++) {
            BabbleParser.ExpressionContext stmt = stmts.get(i);
            if (i < stmts.size() - 1 || discardLast) {
                evalDiscarded(stmt);
                last = Reachability.Origin.IMMUTABLE;
            } else {
                last = eval(stmt);
            }
            flow.recordActiveTryUnwinds();
        }
        return last;
    }

    void evalDiscarded(BabbleParser.ExpressionContext stmt) {
        if (stmt == null) {
            return;
        }
        if (stmt instanceof BabbleParser.DefExpressionContext
                || stmt instanceof BabbleParser.AxiomExpressionContext
                || stmt instanceof BabbleParser.TypeAliasExpressionContext
                || stmt instanceof BabbleParser.AssignExpressionContext
                || stmt instanceof BabbleParser.ReturnExpressionContext
                || stmt instanceof BabbleParser.WhileExpressionContext
                || stmt instanceof BabbleParser.BreakExpressionContext
                || stmt instanceof BabbleParser.ContinueExpressionContext
                || stmt instanceof BabbleParser.ThrowExpressionContext) {
            eval(stmt);
            return;
        }
        if (stmt instanceof BabbleParser.BlockExpressionContext be) {
            evalBlock(be.block(), false, true);
            return;
        }
        boolean prevHermetic = accum.hermetic;
        boolean prevNothrow = accum.nothrow;
        boolean prevTerminating = accum.terminating;
        boolean prevSideEffect = accum.stmtHasSideEffect;
        boolean prevError = accum.stmtHasError;
        accum.hermetic = true;
        accum.nothrow = true;
        accum.terminating = true;
        accum.stmtHasSideEffect = false;
        accum.stmtHasError = false;
        Object prevDiscarded = flow.discardedExprKey;
        flow.discardedExprKey = unwrapParens(stmt);
        try {
            eval(stmt);
        } finally {
            flow.discardedExprKey = prevDiscarded;
        }
        boolean stmtPure = accum.hermetic && !accum.stmtHasSideEffect;
        boolean stmtNothrow = accum.nothrow;
        boolean stmtTerminating = accum.terminating;
        boolean hadError = accum.stmtHasError;
        accum.hermetic = prevHermetic && accum.hermetic;
        accum.nothrow = prevNothrow && accum.nothrow;
        accum.terminating = prevTerminating && accum.terminating;
        accum.stmtHasSideEffect = prevSideEffect || accum.stmtHasSideEffect || !stmtPure;
        accum.stmtHasError = prevError || hadError;
        if (stmtPure
                && stmtNothrow
                && stmtTerminating
                && !hadError
                && !hasPriorDiagnostic(stmt)
                && !(unwrapParens(stmt) instanceof BabbleParser.CallContext cc
                        && ec.pass.analysis.calls().isDelegatingThisCall(cc))) {
            Type stmtType = ec.checker.rawTypeOf(stmt);
            if (stmtType != Type.ERROR) {
                reportOnce("Unused pure expression", stmt);
            }
        }
    }

    boolean hasPriorDiagnostic(ParserRuleContext stmt) {
        if (stmt == null || stmt.getStart() == null || stmt.getStop() == null) {
            return false;
        }
        if (ec.checker.hasTypeDiagnosticIn(stmt)) {
            return true;
        }
        int startLine = stmt.getStart().getLine();
        int startCol = stmt.getStart().getCharPositionInLine() + 1;
        int endLine = stmt.getStop().getLine();
        int endCol =
                stmt.getStop().getCharPositionInLine()
                        + Math.max(1, stmt.getStop().getText().length());
        for (ScopeAnalysis.Warning w : ec.pass.analysis.typeDiagnostics()) {
            if ((w.line() > startLine || (w.line() == startLine && w.column() >= startCol))
                    && (w.line() < endLine || (w.line() == endLine && w.column() <= endCol))) {
                return true;
            }
        }
        return false;
    }

    void evalClassBody(BabbleParser.BlockContext block) {
        if (block == null) {
            return;
        }
        for (BabbleParser.ExpressionContext stmt : block.expression()) {
            if (stmt instanceof BabbleParser.InitExpressionContext) {
                continue;
            }
            if (stmt instanceof BabbleParser.DefExpressionContext def
                    && def.value instanceof BabbleParser.FunctionLiteralContext) {
                continue;
            }
            evalDiscarded(stmt);
        }
    }

    Reachability.Origin eval(ParserRuleContext ctx) {
        if (ctx == null) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.ExpressionContext expr
                && ec.checker.rawTypeOf(expr) == Type.ERROR) {
            accum.stmtHasError = true;
        }
        if (ctx instanceof BabbleParser.BlockContext b) {
            return evalBlock(b, false);
        }
        if (ctx instanceof BabbleParser.BlockExpressionContext be) {
            return evalBlock(be.block(), false);
        }
        if (ctx instanceof BabbleParser.ForeverExpressionContext f) {
            return eval(f.expression());
        }
        if (ctx instanceof BabbleParser.NullContext
                || ctx instanceof BabbleParser.BooleanContext
                || ctx instanceof BabbleParser.IntegerContext
                || ctx instanceof BabbleParser.DoubleContext
                || ctx instanceof BabbleParser.StringContext) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.ThisExpressionContext) {
            ScopeNode ts = BlockScopes.thisScope(ec.checker.occurrenceScopeOf(ctx));
            Type thisType = ts != null && ts.type != null ? new Type.Instance(ts.type) : Type.ANY;
            return Reachability.Origin.ofThis(
                    Reachability.THIS_KEY, ec.javaResolver.isDeeplyImmutable(thisType));
        }
        if (ctx instanceof BabbleParser.RecurseContext) {
            if (!ec.scpTerminatingCallables.contains(owner)) {
                accum.terminating = false;
            }
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.FunctionLiteralContext lit) {
            return checkClosureCaptureEscape(lit);
        }
        if (ctx instanceof BabbleParser.ClassExpressionContext cls) {
            return InitEffectAnalyzer.evalClassExpression(ec, this, cls);
        }
        if (ctx instanceof BabbleParser.InterfaceExpressionContext iface) {
            return InitEffectAnalyzer.evalInterfaceExpression(ec, this, iface);
        }
        if (ctx instanceof BabbleParser.ObjectExpressionContext obj) {
            return InitEffectAnalyzer.evalObjectExpression(ec, this, obj);
        }
        if (ctx instanceof BabbleParser.DefExpressionContext def) {
            return evalDef(def);
        }
        if (ctx instanceof BabbleParser.AssignExpressionContext assign) {
            return evalAssign(assign);
        }
        if (ctx instanceof BabbleParser.SelectorContext sel) {
            return evalSelector(sel);
        }
        if (ctx instanceof BabbleParser.CallContext call) {
            return calls.evalCall(call);
        }
        if (ctx instanceof BabbleParser.IfExpressionContext ifCtx) {
            return evalIf(ifCtx.ifExpr());
        }
        if (ctx instanceof BabbleParser.IfExprContext ifCtx) {
            return evalIf(ifCtx);
        }
        if (ctx instanceof BabbleParser.MatchExpressionContext matchCtx) {
            return MatchEffectAnalyzer.evalMatch(this, matchCtx);
        }
        if (ctx instanceof BabbleParser.WhileExpressionContext whileCtx) {
            return evalWhile(whileCtx);
        }
        if (ctx instanceof BabbleParser.ForExpressionContext forCtx) {
            return OperatorAndLoopEffectAnalyzer.evalFor(this, forCtx);
        }
        if (ctx instanceof BabbleParser.TryExpressionContext tryCtx) {
            return TryEffectAnalyzer.evalTry(this, tryCtx);
        }
        if (ctx instanceof BabbleParser.BooleanOpContext boolOp) {
            return evalBooleanOp(boolOp);
        }
        if (ctx instanceof BabbleParser.BooleanNotContext notCtx) {
            eval(notCtx.expression());
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.NegateContext neg) {
            Reachability.Origin opOrig = eval(neg.operand);
            Type opType = effectiveType(neg.operand);
            if (opType != Type.ERROR && !hasPriorDiagnostic(neg)) {
                Reachability.Origin opRes =
                        OperatorAndLoopEffectAnalyzer.applyOperatorMethodEffects(
                                this,
                                neg,
                                Operators.NEGATE,
                                neg.operand,
                                opOrig,
                                opType,
                                null,
                                null);
                if (opRes != null) {
                    return opRes;
                }
            }
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.BinaryOpContext bin) {
            return OperatorAndLoopEffectAnalyzer.evalBinaryOp(this, bin);
        }
        if (ctx instanceof BabbleParser.RangeExpressionContext range) {
            return OperatorAndLoopEffectAnalyzer.evalRange(this, range);
        }
        if (ctx instanceof BabbleParser.IsExpressionContext isCtx) {
            eval(isCtx.left);
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.InExpressionContext in) {
            return MatchEffectAnalyzer.evalIn(this, in);
        }
        if (ctx instanceof BabbleParser.NonNullAssertionContext nna) {
            Reachability.Origin orig = eval(nna.expression());
            if (ec.pass.analysis.lowering().nonNullAssertionTarget(nna) != null) {
                accum.nothrow = false;
            }
            Type dst = ec.checker.rawTypeOf(nna);
            return ec.javaResolver.isDeeplyImmutable(dst) ? Reachability.Origin.IMMUTABLE : orig;
        }
        if (ctx instanceof BabbleParser.OverloadExpressionContext ov) {
            Reachability.Origin joined = Reachability.Origin.IMMUTABLE;
            for (BabbleParser.ExpressionContext op : ov.expression()) {
                Reachability.Origin arm = eval(op);
                if (arm != Reachability.Origin.IMMUTABLE) {
                    joined = joined == Reachability.Origin.IMMUTABLE ? arm : joined.join(arm);
                }
            }
            return joined;
        }
        if (ctx instanceof BabbleParser.TypeApplyContext ta) {
            return eval(ta.expression());
        }
        if (ctx instanceof BabbleParser.CoreCollectionContext
                || ctx instanceof BabbleParser.CoreExceptionRefContext) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.AsExpressionContext asCtx) {
            Reachability.Origin leftOrig = eval(asCtx.left);
            Type src = effectiveType(asCtx.left);
            Type dst = ec.checker.rawTypeOf(asCtx);
            if (!isRedundantCast(src, dst)) {
                accum.nothrow = false;
            }
            if (typingResults.asSamTargets.containsKey(asCtx)) {
                CallContract.RetainedContract rc =
                        JavaCallLowering.resolveRetainedContract(ec, null, "as", dst);
                if (rc != null) {
                    Type unwrappedSrc = TypeAlgebra.unwrapFrozen(Type.withoutNull(src));
                    if (unwrappedSrc == Type.ANY
                            || unwrappedSrc == Type.ERROR
                            || !TypeAlgebra.isCallable(unwrappedSrc)) {
                        reportOnce(
                                "Cannot adapt "
                                        + src
                                        + " to "
                                        + dst
                                        + ": callback effects are unknown",
                                asCtx);
                    } else {
                        Class<?> samCls =
                                JavaTypeBridge.javaClassOf(
                                        TypeAlgebra.unwrapFrozen(Type.withoutNull(dst)));
                        List<CallTransfer.CallbackCandidate> cands =
                                samCls != null
                                        ? JavaCallLowering.buildSamCandidates(
                                                ec, unwrappedSrc, samCls)
                                        : List.of();
                        CallTransfer.CallArg syntheticArg =
                                new CallTransfer.CallArg(
                                        0,
                                        "as",
                                        asCtx.left.getText(),
                                        asCtx,
                                        unwrappedSrc,
                                        leftOrig,
                                        leftOrig,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        -1,
                                        cands);
                        CallbackTransfer.checkRetainedCallbackCandidates(syntheticArg, rc, this);
                    }
                }
            }
            return ec.javaResolver.isDeeplyImmutable(dst)
                    ? Reachability.Origin.IMMUTABLE
                    : leftOrig;
        }
        if (ctx instanceof BabbleParser.ReturnExpressionContext ret) {
            accum.stmtHasSideEffect = true;
            MatchEffectAnalyzer.checkCaseControlFlow(this, ret, "return");
            Reachability.Origin val =
                    ret.expression() != null
                            ? eval(ret.expression())
                            : Reachability.Origin.IMMUTABLE;
            recordReturnOrigin(val, ret);
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.BreakExpressionContext brk) {
            accum.stmtHasSideEffect = true;
            MatchEffectAnalyzer.checkCaseControlFlow(this, brk, "break");
            Reachability.Origin val =
                    brk.expression() != null
                            ? eval(brk.expression())
                            : Reachability.Origin.IMMUTABLE;
            Reachability.Origin[] acc = flow.loopBreakOrigins.peek();
            if (acc != null) {
                acc[0] =
                        acc[0] == null
                                ? val
                                : EffectEscapeRules.joinBranchValues(state, acc[0], val);
            }
            List<Map<Object, Reachability.Origin>> brkEnvs = flow.loopBreakEnvs.peek();
            if (brkEnvs != null) {
                brkEnvs.add(flow.snapshot());
            }
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.ContinueExpressionContext) {
            accum.stmtHasSideEffect = true;
            MatchEffectAnalyzer.checkCaseControlFlow(this, ctx, "continue");
            List<Map<Object, Reachability.Origin>> contEnvs = flow.loopContinueEnvs.peek();
            if (contEnvs != null) {
                contEnvs.add(flow.snapshot());
            }
            return Reachability.Origin.IMMUTABLE;
        }
        if (ctx instanceof BabbleParser.ThrowExpressionContext throwCtx) {
            return TryEffectAnalyzer.evalThrow(this, throwCtx);
        }
        if (ctx instanceof BabbleParser.SuperExpressionContext) {
            return Reachability.Origin.ofThis(Reachability.THIS_KEY, false);
        }
        return Reachability.Origin.IMMUTABLE;
    }

    Reachability.Origin evalDef(BabbleParser.DefExpressionContext def) {
        accum.stmtHasSideEffect = true;
        LoweringTargets.DefKind kind = ec.pass.analysis.lowering().defTarget(def).kind();
        if (kind == LoweringTargets.DefKind.REQUIRED) {
            return Reachability.Origin.IMMUTABLE;
        }
        Reachability.Origin init =
                def.value != null ? eval(def.value) : Reachability.Origin.IMMUTABLE;
        ScopeNode defScope = ec.pass.definitionScopes.get(def);
        Type defType = ec.checker.typeOfDeclarationForEffects(def);
        if (kind == LoweringTargets.DefKind.MEMBER) {
            if (!flow.constructingSelf) {
                accum.hermetic = false;
            }
            if (init.unique && init.uniqueOwner != null) {
                demoteUniqueOwner(init.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            markStoredOrigin(init, "field " + def.name.getText(), def);
        } else if (isOwnedScopeLocal(def, defScope, kind)) {
            Reachability.Origin localOrig =
                    (owner instanceof BabbleParser.FunctionLiteralContext
                                    || !casePureStack.isEmpty())
                            ? bindLocalOrigin(def, init, defType)
                            : (ec.javaResolver.isDeeplyImmutable(defType)
                                    ? Reachability.Origin.IMMUTABLE
                                    : withLocalAliasKey(init, def, defType));
            flow.env.put(def, localOrig);
        } else {
            if (init.unique && init.uniqueOwner != null) {
                demoteUniqueOwner(init.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            markStoredOrigin(init, "outer binding " + def.name.getText(), def);
        }
        return Reachability.Origin.IMMUTABLE;
    }

    boolean isOwnedScopeLocal(
            ParserRuleContext decl, ScopeNode declScope, LoweringTargets.DefKind kind) {
        if (kind == LoweringTargets.DefKind.STATIC
                || declScope == null
                || ec.escapedCapturedLocals.contains(decl)) {
            return false;
        }
        BabbleParser.FunctionLiteralContext declFn = enclosingFunctionOfDecl(decl);
        if (owner instanceof BabbleParser.FunctionLiteralContext) {
            return declFn == owner && declScope.kind != ScopeNode.Kind.FILE;
        }
        if (owner instanceof BabbleParser.FileContext
                || owner instanceof BabbleParser.BlockContext) {
            return declFn == null;
        }
        return InitEffectAnalyzer.isInitOwnedLocal(
                owner, decl, declFn, enclosingFunctionOfDecl(owner));
    }

    Reachability.Origin evalAssign(BabbleParser.AssignExpressionContext assign) {
        accum.stmtHasSideEffect = true;
        String compoundOp = Operators.compound(assign.op.getText());
        BabbleParser.ExpressionContext recv = ScopeAnalysis.assignReceiver(assign);
        String assignedName = ScopeAnalysis.assignName(assign);
        if (recv == null) {
            Reachability.Origin rhs = eval(assign.value);
            ScopeNode occScope = ec.checker.occurrenceScopeOf(assign);
            Object resolved = ec.checker.resolveNameForEffects(assignedName, occScope);
            MatchEffectAnalyzer.checkCaseVarAssign(this, resolved, assignedName, assign);
            Reachability.Origin assignedVal = rhs;
            if (compoundOp != null) {
                Reachability.Origin lhsOrig =
                        resolved instanceof ParserRuleContext d
                                ? flow.env.getOrDefault(d, Reachability.Origin.IMMUTABLE)
                                : Reachability.Origin.IMMUTABLE;
                Type lhsType =
                        resolved instanceof ParserRuleContext d
                                ? ec.checker.typeOfDeclarationForEffects(d)
                                : ec.checker.rawTypeOf(assign);
                assignedVal = checkCompoundAssignEffects(compoundOp, lhsType, lhsOrig, rhs, assign);
            }
            if (!flow.activeTryStack.isEmpty()) {
                // Snapshot post-RHS env (including any `move(x)` inside RHS) before overwriting
                // `decl`, so a throw from RHS leaves `x` moved on unwind into `catch` (BIP032 O3).
                flow.activeTryStack.peek().recordUnwindEnv(flow.env);
            }
            if (resolved instanceof ParserRuleContext decl) {
                if (compoundOp != null) {
                    Reachability.Origin cur = flow.env.get(decl);
                    if (cur != null && cur.moved) {
                        reportOnce("Use of moved variable " + assignedName, assign);
                    }
                }
                if (config.paramIndex().containsKey(decl)) {
                    Type pType = ec.checker.typeOfDeclarationForEffects(decl);
                    Reachability.Origin merged = bindLocalOrigin(decl, assignedVal, pType);
                    flow.env.put(decl, merged);
                    return merged;
                }
                BabbleParser.FunctionLiteralContext declFn = enclosingFunctionOfDecl(decl);
                ScopeNode declScope = ec.pass.definitionScopes.get(decl);
                LoweringTargets.DefKind dKind =
                        decl instanceof BabbleParser.DefExpressionContext d
                                ? ec.pass.analysis.lowering().defTarget(d).kind()
                                : null;
                if (isOwnedScopeLocal(decl, declScope, dKind)) {
                    Type dType = ec.checker.typeOfDeclarationForEffects(decl);
                    Reachability.Origin next =
                            (owner instanceof BabbleParser.FunctionLiteralContext
                                            || !casePureStack.isEmpty())
                                    ? bindLocalOrigin(decl, assignedVal, dType)
                                    : withLocalAliasKey(assignedVal, decl, dType);
                    flow.env.put(decl, next);
                    return next;
                }
                if (declFn != null
                        && frameChain.contains(declFn)
                        && !ec.escapedCapturedLocals.contains(decl)) {
                    accum.frameWriteOwners.add(declFn);
                    if (assignedVal.unique && assignedVal.uniqueOwner != null) {
                        demoteUniqueOwner(assignedVal.uniqueOwner, Reachability.Origin.IMMUTABLE);
                    }
                    markStoredOrigin(assignedVal, "outer variable " + assignedName, assign);
                    return assignedVal;
                }
                accum.hermetic = false;
                if (assignedVal.unique && assignedVal.uniqueOwner != null) {
                    demoteUniqueOwner(assignedVal.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
                markStoredOrigin(assignedVal, "outer variable " + assignedName, assign);
                return assignedVal;
            }
            accum.hermetic = false;
            return assignedVal;
        }

        Reachability.Origin recvOrig = eval(recv);
        Reachability.Origin rhs = eval(assign.value);
        Type recvType = effectiveType(recv);
        if (compoundOp != null) {
            Type lhsType = memberTypeForCompoundAssign(recvType, assignedName, assign);
            Reachability.Origin lhsOrig =
                    recvOrig.deriveMember(assignedName, ec.javaResolver.isDeeplyImmutable(lhsType));
            rhs = checkCompoundAssignEffects(compoundOp, lhsType, lhsOrig, rhs, assign);
        }
        if (recvType == Type.ERROR
                || recvType == Type.ANY
                || Type.containsNull(recvType)
                || Type.isCoreScalar(recvType)
                || recvType instanceof Type.Function) {
            if (recvType != Type.ERROR) {
                MatchEffectAnalyzer.checkCaseFieldAssign(this, assignedName, assign);
            }
            return rhs;
        }
        if (recvType instanceof Type.JavaClassValue
                || recvType instanceof Type.ClassValue
                || recvType instanceof Type.Module) {
            accum.hermetic = false;
            if (rhs.unique && rhs.uniqueOwner != null) {
                demoteUniqueOwner(rhs.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            markStoredOrigin(rhs, "static member " + assignedName, assign);
            return rhs;
        }
        if (flow.constructingSelf && InitEffectAnalyzer.isDirectThisExpr(recv)) {
            MatchEffectAnalyzer.checkCaseConstructingFieldAssign(this, recv, assignedName, assign);
            return InitEffectAnalyzer.recordConstructingFieldStore(
                    this, rhs, effectiveType(assign.value), assignedName, assign);
        }
        recordTargetMutation(recvOrig, recv, "field assignment ." + assignedName, assign, true);
        markStoredIntoTarget(recvOrig, rhs, effectiveType(assign.value), assignedName, assign);
        return rhs;
    }

    private Type memberTypeForCompoundAssign(
            Type recvType, String fieldName, BabbleParser.AssignExpressionContext assign) {
        Type unwrapped = TypeAlgebra.unwrapFrozen(recvType);
        List<Type> memberTypes = new ArrayList<>();
        for (Type m : Type.membersOf(unwrapped)) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member member = ec.checker.findMemberOnNode(inst.node(), fieldName);
                if (member != null) {
                    memberTypes.add(ec.checker.memberTypeForEffects(inst.node(), member));
                }
            }
        }
        if (!memberTypes.isEmpty()) {
            return memberTypes.size() == 1 ? memberTypes.get(0) : Type.union(memberTypes);
        }
        return ec.checker.rawTypeOf(assign);
    }

    Reachability.Origin checkCompoundAssignEffects(
            String op,
            Type lhsType,
            Reachability.Origin lhsOrig,
            Reachability.Origin rhsOrig,
            BabbleParser.AssignExpressionContext assign) {
        Type resType = ec.checker.rawTypeOf(assign);
        if (resType == Type.ERROR || lhsType == Type.ERROR || hasPriorDiagnostic(assign)) {
            return Reachability.Origin.IMMUTABLE;
        }
        String opMethod = Operators.method(op);
        BabbleParser.ExpressionContext recv = ScopeAnalysis.assignReceiver(assign);
        if (opMethod != null && lhsType != null) {
            Reachability.Origin opOrig =
                    OperatorAndLoopEffectAnalyzer.applyOperatorMethodEffects(
                            this,
                            assign,
                            opMethod,
                            recv != null ? recv : assign,
                            lhsOrig,
                            lhsType,
                            assign.value,
                            rhsOrig);
            if (opOrig != null) {
                return opOrig;
            }
        }
        if ("+".equals(op) && resType == Type.STRING) {
            Type rhsType = effectiveType(assign.value);
            applyEffects(ec.javaResolver.toStringProfile(rhsType));
            if (rhsType instanceof Type.Array) {
                recordTargetRead(rhsOrig, rhsType);
            }
        } else if (("//".equals(op) || "mod".equals(op) || "%".equals(op))
                && !(resType instanceof Type.Instance)
                && !isNonZeroIntegerConstant(assign.value)) {
            accum.nothrow = false;
        }
        return Reachability.Origin.IMMUTABLE;
    }

    Reachability.Origin evalSelector(BabbleParser.SelectorContext sel) {
        if (sel.expression() == null) {
            ScopeNode occScope = ec.checker.occurrenceScopeOf(sel);
            Object resolved = ec.checker.resolveNameForEffects(sel.ID().getText(), occScope);
            if (resolved instanceof ParserRuleContext decl) {
                Type declType = ec.checker.rawTypeOf(sel);
                boolean imm = ec.javaResolver.isDeeplyImmutable(declType);
                boolean narrowedImm =
                        declType != null
                                && declType != Type.ERROR
                                && declType != Type.NOTHING
                                && imm;
                if (config.paramIndex().containsKey(decl)) {
                    Reachability.Origin orig =
                            flow.env.getOrDefault(
                                    decl,
                                    Reachability.Origin.ofParam(
                                            config.paramIndex().get(decl), decl, imm));
                    if (orig.moved) {
                        reportOnce("Use of moved variable " + sel.ID().getText(), sel);
                    }
                    return (!orig.moved && narrowedImm) ? Reachability.Origin.IMMUTABLE : orig;
                }
                if (config.pseudoForwarded().containsKey(decl)) {
                    return Reachability.Origin.ofParam(
                            config.pseudoForwarded().get(decl), decl, false);
                }
                BabbleParser.FunctionLiteralContext declFn = enclosingFunctionOfDecl(decl);
                ScopeNode declScope = ec.pass.definitionScopes.get(decl);
                LoweringTargets.DefKind dKind =
                        decl instanceof BabbleParser.DefExpressionContext d
                                ? ec.pass.analysis.lowering().defTarget(d).kind()
                                : null;
                if (isOwnedScopeLocal(decl, declScope, dKind)) {
                    Reachability.Origin orig =
                            flow.env.getOrDefault(decl, Reachability.Origin.ofExternal(decl, imm));
                    if (orig.moved) {
                        reportOnce("Use of moved variable " + sel.ID().getText(), sel);
                    }
                    return (!orig.moved && narrowedImm) ? Reachability.Origin.IMMUTABLE : orig;
                }
                if (declFn != null
                        && frameChain.contains(declFn)
                        && !ec.escapedCapturedLocals.contains(decl)) {
                    accum.frameReadOwners.add(declFn);
                    return Reachability.Origin.ofExternal(decl, imm);
                }
                if (ec.checker.isReassigned(decl) || !isImmutableOuterBinding(decl, declType)) {
                    accum.deterministic = false;
                }
                if (decl instanceof BabbleParser.DefExpressionContext defDecl
                        && !(defDecl.value instanceof BabbleParser.FunctionLiteralContext)
                        && defDecl.getStart() != null
                        && sel.getStart() != null
                        && defDecl.getStart().getStartIndex() > sel.getStart().getStartIndex()) {
                    accum.nothrow = false;
                }
                return Reachability.Origin.ofExternal(decl, imm);
            }
            if (resolved == null) {
                Type selType = ec.checker.rawTypeOf(sel);
                if (selType == Type.ANY || selType == Type.NULLABLE_ANY || selType == Type.ERROR) {
                    accum.deterministic = false;
                    accum.nothrow = false;
                    return Reachability.Origin.ofExternal(null, false);
                }
                if (ec.checker.hasCallCheck(sel)) {
                    accum.nothrow = false;
                }
                if (ec.checker.isBabbleValueAxiomForEffects(sel.ID().getText(), occScope)) {
                    boolean imm = ec.javaResolver.isDeeplyImmutable(selType);
                    return Reachability.Origin.ofExternal(null, imm);
                }
                return Reachability.Origin.IMMUTABLE;
            }
            return Reachability.Origin.IMMUTABLE;
        }

        Reachability.Origin recvOrig = eval(sel.expression());
        Type recvType = effectiveType(sel.expression());
        Type resType = ec.checker.rawTypeOf(sel);
        boolean immRes = ec.javaResolver.isDeeplyImmutable(resType);
        String fieldName = ScopeAnalysis.selectorName(sel);

        LoweringTargets.JavaFieldTarget jft = ec.checker.javaFieldTargetOf(sel);
        if (jft != null) {
            if (JavaEffectResolver.isStaticField(jft)) {
                if (!JavaEffectResolver.isFinalField(jft)) {
                    accum.deterministic = false;
                }
            } else if (!JavaEffectResolver.isFinalField(jft)) {
                recordTargetRead(recvOrig, recvType);
            }
            if (ec.checker.hasCallCheck(sel)) {
                accum.nothrow = false;
            }
            return immRes ? Reachability.Origin.IMMUTABLE : recvOrig.deriveMember(fieldName, false);
        }
        if (recvType instanceof Type.JavaClassValue jcv) {
            if (JavaEffectResolver.isMutableStaticJavaField(jcv.type(), fieldName)) {
                accum.deterministic = false;
            }
            if (ec.checker.hasCallCheck(sel)) {
                accum.nothrow = false;
            }
            return Reachability.Origin.ofExternal(null, immRes);
        }
        if (recvType instanceof Type.ClassValue cv) {
            TypeNode.Member sm = cv.node().statics.get(fieldName);
            if (sm != null
                    && (sm.isMutable() || !ec.javaResolver.isImmutableConstantValue(resType))) {
                accum.deterministic = false;
            }
            return Reachability.Origin.ofExternal(null, immRes);
        }
        if (recvType instanceof Type.Module mod) {
            if (!ec.checker.isModuleExportImmutable(mod.module(), fieldName, resType)) {
                accum.deterministic = false;
            }
            return Reachability.Origin.ofExternal(null, immRes);
        }
        if (ec.checker.hasCallCheck(sel)) {
            accum.nothrow = false;
        }
        boolean isFunctionType = resType instanceof Type.Function;
        boolean isBoundMethod =
                isFunctionType
                        || resType instanceof Type.Overloaded
                        || resType instanceof Type.JavaMethod;
        if (!isFunctionType && mayThrowFieldTdz(recvType, fieldName)) {
            accum.nothrow = false;
        }
        boolean isMutBound = isMutBoundMethodSelection(recvType, fieldName, resType);
        if (isMutBound) {
            if (containsFrozen(recvType)) {
                reportOnce("Cannot call mut method on frozen value", sel);
            } else {
                if (recvOrig.aliasesThis) {
                    recordTargetMutation(
                            recvOrig, sel, "bound mut method " + fieldName, sel, false);
                }
                if (!recvOrig.params.isEmpty()) {
                    for (int p = recvOrig.params.nextSetBit(0);
                            p >= 0;
                            p = recvOrig.params.nextSetBit(p + 1)) {
                        if (p < config.paramCount()
                                && p < accum.mutParams.length
                                && !accum.mutParams[p]) {
                            if (config.inferMut()) {
                                accum.mutParams[p] = true;
                            } else {
                                String pName = config.paramName(p);
                                reportOnce(
                                        "Cannot mutate parameter "
                                                + pName
                                                + " (bound mut method "
                                                + fieldName
                                                + "): mark parameter as mut "
                                                + pName,
                                        sel);
                            }
                        }
                    }
                }
            }
        }
        if (readsMutableBabbleMember(recvType, fieldName, isFunctionType)) {
            recordTargetRead(recvOrig, recvType);
        }
        Reachability.Origin derived = recvOrig.deriveMember(fieldName, immRes);
        if (isBoundMethod && (isMutBound || recvOrig != Reachability.Origin.IMMUTABLE)) {
            boolean shallowMut =
                    isMutBound && isShallowBoundMethodSelection(recvType, fieldName, resType);
            boolean frozenRecv = containsFrozen(recvType);
            Reachability.CaptureInfo cap =
                    Reachability.CaptureInfo.of(
                            List.of(
                                    new Reachability.CapturedSlot(
                                            recvOrig,
                                            isMutBound,
                                            shallowMut,
                                            frozenRecv,
                                            sel.expression().getText())),
                            Set.of(),
                            Set.of());
            return derived.withCapture(cap);
        }
        return derived;
    }

    private boolean isShallowBoundMethodSelection(Type recvType, String fieldName, Type resType) {
        if (resType instanceof Type.Function tf) {
            BabbleParser.FunctionLiteralContext lit = typingResults.literalOf(tf);
            if (lit != null) {
                EffectChecker.CallableSummary sum = ec.summaries.get(lit);
                if (sum != null) {
                    return !sum.deepMutThis();
                }
            }
            return false;
        }
        if (resType instanceof Type.Overloaded ov) {
            boolean allShallow = !ov.alternatives().isEmpty();
            for (Type.Function alt : ov.alternatives()) {
                allShallow &= isShallowBoundMethodSelection(recvType, fieldName, alt);
            }
            return allShallow;
        }
        if (resType instanceof Type.JavaMethod jm) {
            EffectChecker.JavaCallProfile prof =
                    ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name());
            return prof.shallow();
        }
        return false;
    }

    private boolean mayThrowFieldTdz(Type recvType, String fieldName) {
        if (recvType == null || fieldName == null) {
            return false;
        }
        for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(Type.withoutNull(recvType)))) {
            if (m instanceof Type.Instance inst) {
                if (inst.node().ctx instanceof BabbleParser.ClassExpressionContext clsCtx
                        && ec.checker.inFile(clsCtx)
                        && FieldInitAnalysis.classMayThrowFieldTdz(
                                ec.pass.analysis.typedTree(),
                                ec.pass.analysis.typedTree() != null
                                        ? ec.pass
                                                .analysis
                                                .typedTree()
                                                .typeDeclByNodeId(inst.node().id())
                                        : null)) {
                    TypeNode.Member member = inst.node().members.get(fieldName);
                    if (member != null
                            && !member.isMethod()
                            && !member.hasFunction
                            && !inst.node().parameterMembers.contains(member.index)) {
                        return true;
                    }
                } else if (inst.node().ctx instanceof BabbleParser.ObjectExpressionContext
                        || inst.node().isInterface()) {
                    TypeNode.Member member = ec.checker.findMemberOnNode(inst.node(), fieldName);
                    if (member != null && !member.isMethod() && !member.hasFunction) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean isMutBoundMethodSelection(Type recvType, String fieldName, Type resType) {
        if (resType instanceof Type.Function tf) {
            if (tf.effects().mutThis()) {
                return true;
            }
            BabbleParser.FunctionLiteralContext lit = typingResults.literalOf(tf);
            if (lit != null) {
                EffectChecker.CallableSummary sum = ec.summaries.get(lit);
                if (sum != null && sum.effects().mutThis()) {
                    return true;
                }
            }
        } else if (resType instanceof Type.Overloaded ov) {
            for (Type.Function alt : ov.alternatives()) {
                if (isMutBoundMethodSelection(recvType, fieldName, alt)) {
                    return true;
                }
            }
        } else if (resType instanceof Type.JavaMethod jm) {
            EffectChecker.JavaCallProfile prof =
                    ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name());
            return prof.mutReceiver();
        }
        if (recvType != null && fieldName != null) {
            for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(Type.withoutNull(recvType)))) {
                if (m instanceof Type.Instance inst) {
                    TypeNode.Member member = ec.checker.findMemberOnNode(inst.node(), fieldName);
                    if (member != null && member.function != null) {
                        EffectChecker.CallableSummary sum = ec.summaries.get(member.function);
                        if (sum != null && sum.effects().mutThis()) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    boolean readsMutableBabbleMember(Type recvType, String fieldName, boolean isFunctionType) {
        if (recvType == null
                || containsFrozen(recvType)
                || ec.javaResolver.isDeeplyImmutable(recvType)) {
            return false;
        }
        for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
            if (m instanceof Type.Instance inst) {
                ClassShape.Kind kind = inst.node().kind;
                if (kind == ClassShape.Kind.VALUE_CLASS) {
                    continue;
                }
                if (kind == ClassShape.Kind.INTERFACE) {
                    if (!isFunctionType) {
                        return true;
                    }
                    continue;
                }
                TypeNode.Member member = inst.node().members.get(fieldName);
                if (member == null || member.isMutable()) {
                    return true;
                }
            } else if (m instanceof Type.Intersection inter) {
                for (Type part : inter.members()) {
                    if (readsMutableBabbleMember(part, fieldName, isFunctionType)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    boolean isImmutableOuterBinding(ParserRuleContext decl, Type type) {
        if (ec.checker.isReassigned(decl)) {
            return false;
        }
        return ec.javaResolver.isImmutableConstantValue(type);
    }

    Reachability.Origin checkClosureCaptureEscape(BabbleParser.FunctionLiteralContext inner) {
        return InitEffectAnalyzer.checkClosureCaptureEscape(ec, this, inner);
    }

    boolean innerContainsThis(ParseTree tree) {
        if (tree instanceof BabbleParser.ClassExpressionContext
                || tree instanceof BabbleParser.ObjectExpressionContext
                || tree instanceof BabbleParser.InterfaceExpressionContext) {
            return false;
        }
        if (tree instanceof BabbleParser.ThisExpressionContext) {
            return true;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            if (innerContainsThis(tree.getChild(i))) {
                return true;
            }
        }
        return false;
    }

    Reachability.Origin evalIf(BabbleParser.IfExprContext ctx) {
        eval(ctx.test);
        Map<Object, Reachability.Origin> snapshot = flow.snapshot();
        List<Object> addedReadOnly = collectUnsoundMutableNarrowedKeys(ctx.test);
        for (Object k : addedReadOnly) {
            flow.readOnlyNarrowedKeys.add(k);
        }
        Reachability.Origin thenOrig;
        try {
            thenOrig = eval(ctx.thenBlock);
            if (!addedReadOnly.isEmpty()
                    && EffectEscapeRules.touchesReadOnlyNarrowed(state, thenOrig)
                    && flow.discardedExprKey != ctx
                    && flow.discardedExprKey != ctx.getParent()) {
                reportOnce(
                        "Type error: cannot escape erased narrowed value from if expression", ctx);
            }
        } finally {
            for (Object k : addedReadOnly) {
                flow.readOnlyNarrowedKeys.remove(k);
            }
        }
        Map<Object, Reachability.Origin> afterThen = flow.env;

        flow.restore(snapshot);
        ParserRuleContext otherwise = ctx.elseBlock != null ? ctx.elseBlock : ctx.elseIf;
        Reachability.Origin elseOrig =
                otherwise != null ? eval(otherwise) : Reachability.Origin.IMMUTABLE;
        Map<Object, Reachability.Origin> afterElse = flow.env;

        flow.env = mergeEnvs(afterThen, afterElse);
        return EffectEscapeRules.joinBranchValues(state, thenOrig, elseOrig);
    }

    private List<Object> collectUnsoundMutableNarrowedKeys(BabbleParser.ExpressionContext expr) {
        List<Object> keys = new ArrayList<>();
        collectUnsoundMutableNarrowedKeysInto(expr, keys);
        return keys;
    }

    private void collectUnsoundMutableNarrowedKeysInto(
            BabbleParser.ExpressionContext raw, List<Object> out) {
        if (raw == null) {
            return;
        }
        BabbleParser.ExpressionContext u = unwrapParens(raw);
        if (u instanceof BabbleParser.BooleanOpContext bo && "and".equals(bo.op.getText())) {
            collectUnsoundMutableNarrowedKeysInto(bo.left, out);
            collectUnsoundMutableNarrowedKeysInto(bo.right, out);
            return;
        }
        if (u instanceof BabbleParser.IsExpressionContext isCtx) {
            Type target = typingResults.isTargetTypes.get(isCtx);
            Type before = effectiveType(isCtx.left);
            if (target != null
                    && before != null
                    && ec.checker.isUnsoundMutableNarrow(before, target)) {
                BabbleParser.ExpressionContext lhs = unwrapParens(isCtx.left);
                if (lhs instanceof BabbleParser.SelectorContext sel && sel.expression() == null) {
                    Object decl =
                            ec.checker.resolveNameForEffects(
                                    ScopeAnalysis.selectorName(sel),
                                    ec.checker.occurrenceScopeOf(sel));
                    if (decl != null && !flow.readOnlyNarrowedKeys.contains(decl)) {
                        out.add(decl);
                    }
                }
            }
        }
    }

    Reachability.Origin evalWhile(BabbleParser.WhileExpressionContext ctx) {
        accum.terminating = false;
        accum.stmtHasSideEffect = true;
        Reachability.Origin[] breakAcc = new Reachability.Origin[1];
        List<Map<Object, Reachability.Origin>> breakEnvs = new ArrayList<>();
        List<Map<Object, Reachability.Origin>> continueEnvs = new ArrayList<>();
        flow.loopBreakOrigins.push(breakAcc);
        flow.loopBreakEnvs.push(breakEnvs);
        flow.loopContinueEnvs.push(continueEnvs);
        Reachability.Origin bodyOrig = Reachability.Origin.IMMUTABLE;
        boolean outerNothrow = accum.nothrow;
        accum.nothrow = true;
        try {
            int iter = 0;
            while (true) {
                breakEnvs.clear();
                continueEnvs.clear();
                Map<Object, Reachability.Origin> before = flow.snapshot();
                eval(ctx.test);
                bodyOrig = eval(ctx.whileBlock);
                Map<Object, Reachability.Origin> backEdge = flow.env;
                for (Map<Object, Reachability.Origin> ce : continueEnvs) {
                    backEdge = mergeEnvs(backEdge, ce);
                }
                Map<Object, Reachability.Origin> merged =
                        iter++ < 2 ? mergeEnvs(before, backEdge) : widenEnvs(before, backEdge);
                if (envsEqual(merged, before)) {
                    for (Map<Object, Reachability.Origin> be : breakEnvs) {
                        merged = mergeEnvs(merged, be);
                    }
                    flow.env = merged;
                    break;
                }
                flow.env = merged;
            }
        } finally {
            flow.loopBreakOrigins.pop();
            flow.loopBreakEnvs.pop();
            flow.loopContinueEnvs.pop();
            ec.loopNothrow.put(ctx, accum.nothrow);
            accum.nothrow = outerNothrow && accum.nothrow;
        }
        return breakAcc[0] != null
                ? EffectEscapeRules.joinBranchValues(state, bodyOrig, breakAcc[0])
                : bodyOrig;
    }

    Reachability.Origin evalBooleanOp(BabbleParser.BooleanOpContext ctx) {
        eval(ctx.left);
        Map<Object, Reachability.Origin> before = flow.snapshot();
        eval(ctx.right);
        flow.env = mergeEnvs(before, flow.env);
        return Reachability.Origin.IMMUTABLE;
    }

    static Long tryEvalIntegerConstant(BabbleParser.ExpressionContext expr) {
        while (expr instanceof BabbleParser.BlockExpressionContext b
                && b.block().expression().size() == 1) {
            expr = b.block().expression(0);
        }
        if (expr instanceof BabbleParser.IntegerContext lit) {
            try {
                return Long.parseLong(lit.getText());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (expr instanceof BabbleParser.LongLiteralContext lit) {
            String text = lit.getText();
            try {
                return Long.parseLong(text.substring(0, text.length() - 1));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (expr instanceof BabbleParser.NegateContext neg) {
            Long inner = tryEvalIntegerConstant(neg.operand);
            return inner != null && inner != Long.MIN_VALUE ? -inner : null;
        }
        return null;
    }

    static boolean isNonZeroIntegerConstant(BabbleParser.ExpressionContext expr) {
        Long v = tryEvalIntegerConstant(expr);
        return v != null && v != 0L;
    }

    static boolean isPositiveIntegerConstant(BabbleParser.ExpressionContext expr) {
        Long v = tryEvalIntegerConstant(expr);
        return v != null && v > 0L;
    }

    int resolveParamCallbackIndex(BabbleParser.ExpressionContext expr) {
        if (!config.trackSymbolic() || expr == null) {
            return -1;
        }
        BabbleParser.ExpressionContext u = unwrapParens(expr);
        if (u instanceof BabbleParser.SelectorContext sel && sel.expression() == null) {
            Object resolved =
                    ec.checker.resolveNameForEffects(
                            sel.ID().getText(), ec.checker.occurrenceScopeOf(sel));
            if (resolved instanceof ParserRuleContext decl) {
                Integer idx = config.paramIndex().get(decl);
                if (idx != null && !config.forwardedParams().contains(idx)) {
                    return idx;
                }
            }
        }
        return -1;
    }

    Type effectiveType(BabbleParser.ExpressionContext expr) {
        BabbleParser.ExpressionContext unwrapped = unwrapParens(expr);
        return ec.checker.rawTypeOf(
                unwrapped instanceof BabbleParser.SelectorContext sel && sel.expression() == null
                        ? unwrapped
                        : expr);
    }

    boolean isRedundantCast(Type src, Type dst) {
        if (src == null || dst == null || src == Type.ERROR || dst == Type.ERROR) {
            return true;
        }
        return ec.checker.assignableNoWidening(src, dst);
    }

    BabbleParser.FunctionLiteralContext enclosingFunctionOfDecl(ParserRuleContext decl) {
        ScopeNode s = ec.pass.definitionScopes.get(decl);
        while (s != null) {
            if (s.kind == ScopeNode.Kind.FUNCTION
                    && s.owner instanceof BabbleParser.FunctionLiteralContext fn) {
                return fn;
            }
            if (s.kind == ScopeNode.Kind.CLASS_BODY
                    || s.kind == ScopeNode.Kind.STATIC_BODY
                    || s.kind == ScopeNode.Kind.INTERFACE_BODY) {
                return null;
            }
            s = s.parent;
        }
        return null;
    }
}
