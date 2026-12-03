package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.Operators;

/**
 * AST-free, reflection-free intra-procedural effect body analyzer on {@link TypedProgramTree}
 * ({@code BIP053-I1}, replacing {@code EffectBodyWalker}).
 *
 * <p>Isolates flow state in {@link EffectFlowState} and ownership/escape transitions in {@link
 * EffectEscapeRules}, delegating calls to {@link CallTargetResolver}, loops/operators to {@link
 * OperatorAndLoopEffectAnalyzer}, try/catch to {@link TryEffectAnalyzer}, match to {@link
 * MatchEffectAnalyzer}, and closures/constructors/inits to {@link InitEffectAnalyzer}.
 */
final class CoreEffectAnalyzer implements EffectDiagnosticPort {

    enum OwnerKind {
        FUNCTION,
        PRIMARY_CTOR,
        SECONDARY_CTOR,
        OBJECT_INIT,
        TOP_LEVEL,
        STATIC_BLOCK,
        PROBE
    }

    final EffectChecker ec;
    final TypedProgramTree tree;
    final CallTargetResolver calls;

    final OwnerKind ownerKind;
    final int ownerCallableId;
    final TypedCallable ownerCallable;
    final TypedTypeDecl ownerTypeDecl;
    final SourceSpan ownerSpan;
    final boolean ownerHasThis;
    final List<TypedParam> params;
    final ParsedEffectPrefix declaredPrefix;
    final Set<Integer> frameChain;
    final Set<Integer> callingFrameChain;

    final EffectFlowState state;
    final EffectFlowState.CallableConfig config;
    final EffectFlowState.FlowEnv flow;
    final EffectFlowState.EffectAccum accum;
    final EffectFlowState.SymbolicFlowBuilder symbolic;

    final Set<String> reportedMessages = new HashSet<>();
    final Deque<MatchEffectAnalyzer.CasePureFrame> casePureStack = new ArrayDeque<>();

    CoreEffectAnalyzer(
            EffectChecker ec,
            TypedProgramTree tree,
            OwnerKind ownerKind,
            TypedCallable ownerCallable,
            TypedTypeDecl ownerTypeDecl,
            SourceSpan ownerSpan,
            boolean ownerHasThis,
            List<TypedParam> params,
            boolean inferMut,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean mutThis,
            boolean borrowThis,
            ParsedEffectPrefix declaredPrefix,
            Set<Integer> frameChain,
            boolean emitDiagnostics) {
        this(
                ec,
                tree,
                ownerKind,
                ownerCallable,
                ownerTypeDecl,
                ownerSpan,
                ownerHasThis,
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

    CoreEffectAnalyzer(
            EffectChecker ec,
            TypedProgramTree tree,
            OwnerKind ownerKind,
            TypedCallable ownerCallable,
            TypedTypeDecl ownerTypeDecl,
            SourceSpan ownerSpan,
            boolean ownerHasThis,
            List<TypedParam> params,
            boolean inferMut,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean mutThis,
            boolean borrowThis,
            ParsedEffectPrefix declaredPrefix,
            Set<Integer> frameChain,
            boolean emitDiagnostics,
            boolean verifyCasePurity) {
        this.ec = ec;
        this.tree = tree;
        this.calls = new CallTargetResolver(ec, this);
        this.ownerKind = ownerKind;
        this.ownerCallable = ownerCallable;
        this.ownerCallableId = ownerCallable != null ? ownerCallable.id() : 0;
        this.ownerTypeDecl = ownerTypeDecl;
        this.ownerSpan = ownerSpan != null ? ownerSpan : SourceSpan.UNKNOWN;
        this.ownerHasThis = ownerHasThis;
        this.params = params != null ? params : List.of();
        this.declaredPrefix = declaredPrefix != null ? declaredPrefix : ParsedEffectPrefix.EMPTY;
        this.frameChain = frameChain != null ? frameChain : Set.of();
        this.callingFrameChain =
                ownerKind == OwnerKind.FUNCTION && ownerCallableId > 0
                        ? ec.activeCallingFrameChain(ownerCallableId)
                        : Set.of();

        int pCount = this.params.size();
        List<Object> paramKeys = new ArrayList<>(pCount);
        Map<Object, Integer> paramIndex = new HashMap<>();
        String[] paramNames = new String[pCount];
        boolean[] paramDeclaredShared = new boolean[pCount];
        boolean[] paramDeclaredUnique = new boolean[pCount];
        boolean[] paramInCalling = new boolean[pCount];
        boolean isFn = ownerKind == OwnerKind.FUNCTION;
        boolean isFnOrInit = isFn || ownerKind == OwnerKind.SECONDARY_CTOR;
        for (int i = 0; i < pCount; i++) {
            TypedParam p = this.params.get(i);
            BindingId key = p.binding();
            paramKeys.add(key);
            if (key != null) {
                paramIndex.put(key, i);
            }
            paramNames[i] = p.name();
            if (isFnOrInit) {
                paramDeclaredShared[i] = p.isShared();
                paramDeclaredUnique[i] = p.isUnique();
                paramInCalling[i] = p.inCallingClause();
            }
        }
        Set<Integer> forwardedParams =
                ownerCallable != null ? ownerCallable.forwardedParams() : Set.of();
        Map<Object, Integer> pseudoForwarded = new HashMap<>();
        Map<Integer, String> pseudoForwardedNames = new HashMap<>();
        if (ownerCallable != null && !ownerCallable.pseudoForwarded().isEmpty()) {
            pseudoForwarded.putAll(ownerCallable.pseudoForwarded());
            pseudoForwardedNames.putAll(ownerCallable.pseudoForwardedNames());
        }
        boolean trackSymbolic =
                !emitDiagnostics
                        && isFn
                        && !this.declaredPrefix.axiom()
                        && !this.declaredPrefix.explicitVolatile()
                        && forwardedParams.isEmpty()
                        && !this.params.isEmpty();
        boolean constrainedPureOrHermetic =
                !this.declaredPrefix.axiom()
                        && (this.declaredPrefix.effects().contains(Effect.PURE)
                                || this.declaredPrefix.effects().contains(Effect.HERMETIC));
        Set<Object> frameKeys = new HashSet<>(this.frameChain);
        Set<Object> callingFrameKeys = new HashSet<>(this.callingFrameChain);

        EffectFlowState.CallableConfig cfg =
                new EffectFlowState.CallableConfig(
                        ownerCallableId,
                        List.copyOf(paramKeys),
                        paramIndex,
                        paramNames,
                        paramDeclaredShared,
                        paramDeclaredUnique,
                        paramInCalling,
                        inferMut,
                        isFn,
                        isFnOrInit,
                        this.declaredPrefix.axiom(),
                        this.declaredPrefix.explicitVolatile(),
                        this.declaredPrefix.explicitSharedThis(),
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
                ownerCallableId <= 0
                        || !ec.cyclicCallables.contains(ownerCallableId)
                        || ec.scpTerminatingCallables.contains(ownerCallableId);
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
            TypedParam p = this.params.get(i);
            BindingId key = p.binding();
            if (key == null) {
                continue;
            }
            Type pType = p.type();
            boolean isUnique = i < uniqueParams.length && uniqueParams[i];
            if (isUnique) {
                boolean borrowed = i < borrowParams.length && borrowParams[i];
                flow.env.put(
                        key,
                        Reachability.Origin.ofUniqueParam(
                                i, key, ec.javaResolver.isDeeplyImmutable(pType), borrowed));
            } else {
                flow.env.put(
                        key,
                        Reachability.Origin.ofParam(
                                i, key, ec.javaResolver.isDeeplyImmutable(pType)));
            }
        }
    }

    // ---------------------------------------------------------------- EffectDiagnosticPort

    SourceSpan spanOf(Object siteKey) {
        if (siteKey instanceof SourceSpan sp) {
            return sp;
        }
        if (siteKey instanceof TypedExpr e) {
            return e.span();
        }
        if (siteKey instanceof TypedPattern p) {
            return p.span();
        }
        if (siteKey instanceof TypedParam p) {
            return p.span();
        }
        if (siteKey instanceof TypedCallable c) {
            return c.span();
        }
        if (siteKey instanceof TypedTypeDecl td) {
            return td.span();
        }
        return ownerSpan;
    }

    @Override
    public void report(String message, Object siteKey) {
        SourceSpan sp = spanOf(siteKey);
        if (sp != null && sp.hasLocation()) {
            reportOnce(message, sp);
        }
    }

    @Override
    public void checkCaseTargetMutation(
            Reachability.Origin target, String reason, Object siteKey, boolean shallow) {
        MatchEffectAnalyzer.checkCaseTargetMutation(this, target, reason, spanOf(siteKey), shallow);
    }

    @Override
    public void checkCaseConsume(Object declKey, String action, Object siteKey) {
        if (declKey instanceof BindingId decl) {
            String label = siteKey instanceof TypedExpr e ? tree.exprLabel(e) : decl.name();
            MatchEffectAnalyzer.checkCaseConsume(this, decl, action, label, spanOf(siteKey));
        }
    }

    @Override
    public void checkCaseFrameWrite(Object siteKey) {
        MatchEffectAnalyzer.checkCaseFrameWrite(this, siteKey != null ? spanOf(siteKey) : null);
    }

    @Override
    public void checkCaseForwardedCallback(Object siteKey) {
        if (siteKey instanceof TypedExpr at) {
            MatchEffectAnalyzer.checkCaseForwardedCallback(this, at);
        }
    }

    @Override
    public void recordReturnedFrameLocals(Reachability.Origin retOrigin) {
        if (ownerCallableId <= 0) {
            return;
        }
        Set<Object> roots = new HashSet<>();
        roots.addAll(retOrigin.directKeys);
        for (Reachability.PathKey pk : retOrigin.paths) {
            roots.add(pk.root());
        }
        for (Reachability.PathKey pk : retOrigin.elementPaths) {
            roots.add(pk.root());
        }
        for (Object root : roots) {
            if (root instanceof BindingId decl) {
                int declFn = enclosingFunctionOfDecl(decl);
                if (declFn > 0 && declFn != ownerCallableId && frameChain.contains(declFn)) {
                    ec.returnedFrameLocals
                            .computeIfAbsent(ownerCallableId, k -> new HashSet<>())
                            .add(decl);
                }
            }
        }
    }

    @Override
    public boolean isEncapsulatedPrivateField(String fieldName) {
        TypeNode tn = ownerTypeDecl != null ? ownerTypeDecl.typeNode() : null;
        return ec.isEncapsulatedPrivateField(tn, fieldName);
    }

    @Override
    public void recordPrivateFieldEscape(Reachability.Origin orig) {
        TypeNode tn = ownerTypeDecl != null ? ownerTypeDecl.typeNode() : null;
        if (tn == null || orig == null || orig == Reachability.Origin.IMMUTABLE) {
            return;
        }
        checkPathsForPrivateFieldEscape(tn, orig.paths);
        checkPathsForPrivateFieldEscape(tn, orig.elementPaths);
        checkPathsForPrivateFieldEscape(tn, orig.allFieldPaths());
    }

    private void checkPathsForPrivateFieldEscape(TypeNode tn, Set<Reachability.PathKey> paths) {
        for (Reachability.PathKey pk : paths) {
            if (pk.root() == Reachability.THIS_KEY
                    && pk.segments().size() == 1
                    && !pk.truncated()) {
                ec.disqualifyPrivateField(tn, pk.segments().get(0));
            }
        }
    }

    private static boolean isShellFreshOrImmutable(Reachability.Origin orig) {
        return orig == null
                || orig == Reachability.Origin.IMMUTABLE
                || (orig.owned() && !orig.external && orig.params.isEmpty() && !orig.aliasesThis);
    }

    void recordPrivateFieldWrite(TypeNode targetNode, String fieldName, Reachability.Origin rhs) {
        if (targetNode == null || fieldName == null) {
            return;
        }
        if (!isShellFreshOrImmutable(rhs)) {
            ec.disqualifyPrivateField(targetNode, fieldName);
        }
    }

    void tagPrivateFieldOwnerAlias(String fieldName, Object localOwner) {
        TypeNode tn = ownerTypeDecl != null ? ownerTypeDecl.typeNode() : null;
        if (tn == null || fieldName == null || localOwner == null) {
            return;
        }
        if (!ec.isEncapsulatedPrivateField(tn, fieldName)) {
            return;
        }
        Reachability.Origin cur = flow.env.get(localOwner);
        if (cur != null
                && cur != Reachability.Origin.IMMUTABLE
                && cur != Reachability.Origin.MOVED) {
            flow.env.put(
                    localOwner,
                    cur.withAddedPaths(
                            Set.of(
                                    new Reachability.PathKey(
                                            Reachability.THIS_KEY, List.of(fieldName)))));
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

    Reachability.Origin bindLocalOrigin(BindingId decl, Reachability.Origin rhs, Type localType) {
        return EffectEscapeRules.bindLocalOrigin(state, decl, rhs, localType, this);
    }

    Reachability.Origin withLocalAliasKey(Reachability.Origin base, Object localKey, Type type) {
        return EffectEscapeRules.withLocalAliasKey(base, localKey, type, this);
    }

    void recordTargetMutation(
            Reachability.Origin target,
            TypedExpr targetExpr,
            String reason,
            Object siteKey,
            boolean shallow) {
        boolean isErr = targetExpr != null && effectiveType(targetExpr) == Type.ERROR;
        EffectEscapeRules.recordTargetMutation(
                state, target, isErr, reason, siteKey, shallow, this);
    }

    void markStoredIntoTarget(
            Reachability.Origin target,
            Reachability.Origin value,
            Type valueType,
            String fieldName,
            Object siteKey) {
        EffectEscapeRules.markStoredIntoTarget(
                state, target, value, valueType, fieldName, siteKey, this);
    }

    void markStoredOrigin(Reachability.Origin value, String destination, Object siteKey) {
        EffectEscapeRules.markStoredOrigin(state, value, destination, siteKey, false, this);
    }

    void markParamEscaped(int p, String destination, Object siteKey) {
        EffectEscapeRules.markParamEscaped(state, p, destination, siteKey, this);
    }

    void recordReturnOrigin(Reachability.Origin value, boolean isExplicitReturn, Object siteKey) {
        EffectEscapeRules.recordReturnOrigin(state, value, isExplicitReturn, siteKey, this);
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

    static TypedExpr unwrapParens(TypedExpr expr) {
        TypedExpr cur = expr;
        while (true) {
            if (cur instanceof TypedExpr.Block b && b.statements().size() == 1) {
                cur = b.statements().get(0);
            } else if (cur instanceof TypedExpr.Widen w) {
                cur = w.expr();
            } else {
                return cur;
            }
        }
    }

    BindingId resolveOwnedLocalDecl(TypedExpr expr) {
        TypedExpr unwrapped = unwrapParens(expr);
        if (!(unwrapped instanceof TypedExpr.VarRef ref) || ref.binding() == null) {
            return null;
        }
        BindingId decl = ref.binding();
        if (config.paramIndex().containsKey(decl)) {
            return decl;
        }
        BindingInfo info = tree.bindingInfo(decl);
        if (ownerKind == OwnerKind.FUNCTION && isOwnedScopeLocal(decl, info)) {
            return decl;
        }
        return null;
    }

    void reportOnce(String msg, Object siteKey) {
        reportOnce(msg, spanOf(siteKey));
    }

    void reportOnce(String msg, SourceSpan at) {
        if (!config.emitDiagnostics() || at == null || !at.hasLocation()) {
            return;
        }
        String key = at.line() + ":" + (at.column() - 1) + ":" + msg;
        if (reportedMessages.add(key)) {
            ec.host.effectDiagnostic(msg, at);
        }
    }

    void reportCasePureOnce(String msg, Object siteKey) {
        reportCasePureOnce(msg, spanOf(siteKey));
    }

    void reportCasePureOnce(String msg, SourceSpan at) {
        if (!config.verifyCasePurity() || at == null || !at.hasLocation()) {
            return;
        }
        String key = at.line() + ":" + (at.column() - 1) + ":" + msg;
        if (reportedMessages.add(key)) {
            ec.host.effectDiagnostic(msg, at);
        }
    }

    // ---------------------------------------------------------------- Body walking

    Reachability.Origin evalBlockExpr(TypedExpr expr, boolean discardLast) {
        if (expr == null) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (expr instanceof TypedExpr.Block blk) {
            return evalStatements(blk.statements(), discardLast);
        }
        if (discardLast) {
            evalDiscarded(expr);
            flow.recordActiveTryUnwinds();
            return Reachability.Origin.IMMUTABLE;
        }
        Reachability.Origin last = eval(expr);
        flow.recordActiveTryUnwinds();
        return last;
    }

    Reachability.Origin evalStatements(List<TypedExpr> stmts, boolean discardLast) {
        if (stmts == null || stmts.isEmpty()) {
            return Reachability.Origin.IMMUTABLE;
        }
        Reachability.Origin last = Reachability.Origin.IMMUTABLE;
        for (int i = 0; i < stmts.size(); i++) {
            TypedExpr stmt = stmts.get(i);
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

    void evalDiscarded(TypedExpr stmt) {
        if (stmt == null) {
            return;
        }
        if (stmt instanceof TypedExpr.LocalDecl
                || stmt instanceof TypedExpr.NoOp
                || stmt instanceof TypedExpr.Assign
                || stmt instanceof TypedExpr.FieldWrite
                || stmt instanceof TypedExpr.JavaFieldWrite
                || stmt instanceof TypedExpr.Return
                || stmt instanceof TypedExpr.While
                || stmt instanceof TypedExpr.Break
                || stmt instanceof TypedExpr.Continue
                || stmt instanceof TypedExpr.Throw) {
            eval(stmt);
            return;
        }
        if (stmt instanceof TypedExpr.Block blk) {
            evalStatements(blk.statements(), true);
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
        TypedExpr unwrapped = unwrapParens(stmt);
        flow.discardedExprKey = unwrapped;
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
                && !(unwrapped instanceof TypedExpr.CallBabble cb && cb.isDelegatingThis())
                // literally (...) asks for its body to run even when its value is unused
                // (BIP048-D5).
                && !(unwrapped instanceof TypedExpr.Literally)) {
            Type stmtType = stmt.type();
            if (stmtType != Type.ERROR) {
                reportOnce("Unused pure expression", stmt);
            }
        }
    }

    boolean hasPriorDiagnostic(TypedExpr stmt) {
        if (stmt == null) {
            return false;
        }
        return ec.host.hasTypeDiagnosticIn(stmt.span());
    }

    void evalClassBody(List<TypedExpr> bodyStatements) {
        if (bodyStatements == null) {
            return;
        }
        for (TypedExpr stmt : bodyStatements) {
            if (stmt instanceof TypedExpr.NoOp noOp && noOp.initCallableId() > 0) {
                continue;
            }
            if (stmt instanceof TypedExpr.LocalDecl def && def.init() instanceof TypedExpr.Lambda) {
                continue;
            }
            evalDiscarded(stmt);
        }
    }

    Reachability.Origin eval(TypedExpr expr) {
        if (expr == null) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (expr.type() == Type.ERROR) {
            accum.stmtHasError = true;
        }
        return switch (expr) {
            case TypedExpr.Block b -> evalStatements(b.statements(), false);
            case TypedExpr.Forever f -> eval(f.body());
            case TypedExpr.Literally lit -> eval(lit.body());
            case TypedExpr.Literal ignored -> Reachability.Origin.IMMUTABLE;
            case TypedExpr.CoreTypeRef ignored -> Reachability.Origin.IMMUTABLE;
            case TypedExpr.NoOp ignored -> Reachability.Origin.IMMUTABLE;
            case TypedExpr.ThisRef t -> {
                Type thisType = t.type() != null && t.type() != Type.ERROR ? t.type() : Type.ANY;
                yield Reachability.Origin.ofThis(
                        Reachability.THIS_KEY, ec.javaResolver.isDeeplyImmutable(thisType));
            }
            case TypedExpr.SuperRef ignored ->
                    Reachability.Origin.ofThis(Reachability.THIS_KEY, false);
            case TypedExpr.RecurseRef ignored -> {
                if (ownerCallableId > 0 && !ec.scpTerminatingCallables.contains(ownerCallableId)) {
                    accum.terminating = false;
                }
                yield Reachability.Origin.IMMUTABLE;
            }
            case TypedExpr.Lambda lam -> checkClosureCaptureEscape(lam);
            case TypedExpr.TypeDeclExpr tdExpr -> evalTypeDeclExpr(tdExpr);
            case TypedExpr.LocalDecl def -> evalDef(def);
            case TypedExpr.Assign assign -> evalVarAssign(assign);
            case TypedExpr.FieldWrite fw ->
                    evalMemberAssign(fw, fw.receiver(), fw.fieldName(), fw.compoundOp(), fw.rhs());
            case TypedExpr.JavaFieldWrite jfw ->
                    evalMemberAssign(
                            jfw, jfw.receiver(), jfw.fieldName(), jfw.compoundOp(), jfw.rhs());
            case TypedExpr.VarRef ref -> evalVarRef(ref);
            case TypedExpr.FieldRead fr ->
                    evalMemberRead(
                            fr, fr.receiver(), fr.fieldName(), tree.textOf(fr.receiverSpan()));
            case TypedExpr.JavaFieldRead jfr ->
                    evalMemberRead(
                            jfr, jfr.receiver(), jfr.fieldName(), tree.textOf(jfr.receiverSpan()));
            case TypedExpr.BoundMethod bm ->
                    evalMemberRead(
                            bm, bm.receiver(), bm.methodName(), tree.textOf(bm.receiverSpan()));
            case TypedExpr.CallBabble cb -> calls.evalCall(cb);
            case TypedExpr.CallMethod cm -> calls.evalCall(cm);
            case TypedExpr.CallJava cj -> calls.evalCall(cj);
            case TypedExpr.CallSuper cs -> calls.evalCall(cs);
            case TypedExpr.InvokeValue iv -> calls.evalCall(iv);
            case TypedExpr.NewBabble nb -> calls.evalCall(nb);
            case TypedExpr.ArrayNew an -> calls.evalCall(an);
            case TypedExpr.CollectionNew cn -> calls.evalCall(cn);
            case TypedExpr.If ifExpr -> evalIf(ifExpr);
            case TypedExpr.Match matchExpr -> MatchEffectAnalyzer.evalMatch(this, matchExpr);
            case TypedExpr.While whileExpr -> evalWhile(whileExpr);
            case TypedExpr.For forExpr -> OperatorAndLoopEffectAnalyzer.evalFor(this, forExpr);
            case TypedExpr.Try tryExpr -> TryEffectAnalyzer.evalTry(this, tryExpr);
            case TypedExpr.BooleanOp boolOp -> evalBooleanOp(boolOp);
            case TypedExpr.UnaryOp un -> evalUnaryOp(un);
            case TypedExpr.BinaryOp bin -> OperatorAndLoopEffectAnalyzer.evalBinaryOp(this, bin);
            case TypedExpr.RangeExpr range -> OperatorAndLoopEffectAnalyzer.evalRange(this, range);
            case TypedExpr.TypeTest tt -> {
                eval(tt.expr());
                yield Reachability.Origin.IMMUTABLE;
            }
            case TypedExpr.In inExpr -> MatchEffectAnalyzer.evalIn(this, inExpr);
            case TypedExpr.NonNullAssert nna -> {
                Reachability.Origin orig = eval(nna.expr());
                if (nna.expectedDescriptor() != null) {
                    accum.nothrow = false;
                }
                Type dst = nna.type();
                yield ec.javaResolver.isDeeplyImmutable(dst) ? Reachability.Origin.IMMUTABLE : orig;
            }
            case TypedExpr.OverloadLiteral ov -> {
                Reachability.Origin joined = Reachability.Origin.IMMUTABLE;
                for (TypedExpr alt : ov.alternatives()) {
                    Reachability.Origin arm = eval(alt);
                    if (arm != Reachability.Origin.IMMUTABLE) {
                        joined = joined == Reachability.Origin.IMMUTABLE ? arm : joined.join(arm);
                    }
                }
                yield joined;
            }
            case TypedExpr.TypeApplyExpr ta -> eval(ta.target());
            case TypedExpr.Widen w -> eval(w.expr());
            case TypedExpr.TypeCast cast -> evalTypeCast(cast);
            case TypedExpr.Return ret -> {
                accum.stmtHasSideEffect = true;
                MatchEffectAnalyzer.checkCaseControlFlow(this, ret, "return");
                Reachability.Origin val =
                        ret.value() != null ? eval(ret.value()) : Reachability.Origin.IMMUTABLE;
                recordReturnOrigin(val, true, ret);
                yield Reachability.Origin.IMMUTABLE;
            }
            case TypedExpr.Break brk -> {
                accum.stmtHasSideEffect = true;
                MatchEffectAnalyzer.checkCaseControlFlow(this, brk, "break");
                Reachability.Origin val =
                        brk.value() != null ? eval(brk.value()) : Reachability.Origin.IMMUTABLE;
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
                yield Reachability.Origin.IMMUTABLE;
            }
            case TypedExpr.Continue cont -> {
                accum.stmtHasSideEffect = true;
                MatchEffectAnalyzer.checkCaseControlFlow(this, cont, "continue");
                List<Map<Object, Reachability.Origin>> contEnvs = flow.loopContinueEnvs.peek();
                if (contEnvs != null) {
                    contEnvs.add(flow.snapshot());
                }
                yield Reachability.Origin.IMMUTABLE;
            }
            case TypedExpr.Throw throwExpr -> TryEffectAnalyzer.evalThrow(this, throwExpr);
        };
    }

    private Reachability.Origin evalTypeDeclExpr(TypedExpr.TypeDeclExpr tdExpr) {
        TypedTypeDecl td = tree.typeDecl(tdExpr.typeDeclId());
        if (td == null) {
            return Reachability.Origin.IMMUTABLE;
        }
        return switch (td.kind()) {
            case OBJECT -> InitEffectAnalyzer.evalObjectExpression(ec, this, tdExpr, td);
            case INTERFACE -> InitEffectAnalyzer.evalInterfaceExpression(ec, this, tdExpr, td);
            case CLASS, VALUE_CLASS -> InitEffectAnalyzer.evalClassExpression(ec, this, tdExpr, td);
        };
    }

    private Reachability.Origin evalUnaryOp(TypedExpr.UnaryOp un) {
        if (un.op() == TypedExpr.UnaryKind.NOT) {
            eval(un.operand());
            return Reachability.Origin.IMMUTABLE;
        }
        Reachability.Origin opOrig = eval(un.operand());
        Type opType = effectiveType(un.operand());
        if (opType != Type.ERROR && !hasPriorDiagnostic(un)) {
            String opMethod =
                    un.op() == TypedExpr.UnaryKind.BIT_NOT ? Operators.BIT_NOT : Operators.NEGATE;
            Reachability.Origin opRes =
                    OperatorAndLoopEffectAnalyzer.applyOperatorMethodEffects(
                            this, un, opMethod, un.operand(), opOrig, opType, null, null);
            if (opRes != null) {
                return opRes;
            }
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalTypeCast(TypedExpr.TypeCast cast) {
        Reachability.Origin leftOrig = eval(cast.expr());
        Type src = effectiveType(cast.expr());
        Type dst = cast.type();
        if (!isRedundantCast(src, dst)) {
            accum.nothrow = false;
        }
        if (cast.samTarget() != null) {
            CallContract.RetainedContract rc =
                    JavaCallLowering.resolveRetainedContract(ec, null, "as", dst);
            if (rc != null) {
                Type unwrappedSrc = TypeAlgebra.unwrapFrozen(Type.withoutNull(src));
                if (unwrappedSrc == Type.ANY
                        || unwrappedSrc == Type.ERROR
                        || !TypeAlgebra.isCallable(unwrappedSrc)) {
                    reportOnce(
                            "Cannot adapt " + src + " to " + dst + ": callback effects are unknown",
                            cast);
                } else {
                    Class<?> samCls =
                            JavaTypeBridge.javaClassOf(
                                    TypeAlgebra.unwrapFrozen(Type.withoutNull(dst)));
                    List<CallTransfer.CallbackCandidate> cands =
                            samCls != null
                                    ? JavaCallLowering.buildSamCandidates(ec, unwrappedSrc, samCls)
                                    : List.of();
                    CallTransfer.CallArg syntheticArg =
                            new CallTransfer.CallArg(
                                    0,
                                    "as",
                                    tree.exprLabel(cast.expr()),
                                    cast,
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
        return ec.javaResolver.isDeeplyImmutable(dst) ? Reachability.Origin.IMMUTABLE : leftOrig;
    }

    Reachability.Origin evalDef(TypedExpr.LocalDecl def) {
        accum.stmtHasSideEffect = true;
        LoweringTargets.DefKind kind = def.defKind();
        if (kind == LoweringTargets.DefKind.REQUIRED) {
            return Reachability.Origin.IMMUTABLE;
        }
        Reachability.Origin init =
                def.init() != null ? eval(def.init()) : Reachability.Origin.IMMUTABLE;
        BindingId binding = def.binding();
        BindingInfo info = binding != null ? tree.bindingInfo(binding) : null;
        Type defType = info != null ? info.type() : def.type();
        if (kind == LoweringTargets.DefKind.MEMBER) {
            if (!flow.constructingSelf) {
                accum.hermetic = false;
            }
            if (init.unique && init.uniqueOwner != null) {
                demoteUniqueOwner(init.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            String fieldName = def.name();
            Object rhsOwner = init.owned() ? init.uniqueOwner : null;
            TypeNode tn = ownerTypeDecl != null ? ownerTypeDecl.typeNode() : null;
            recordPrivateFieldWrite(tn, fieldName, init);
            markStoredOrigin(init, "field " + fieldName, def);
            tagPrivateFieldOwnerAlias(fieldName, rhsOwner);
        } else if (binding != null && isOwnedScopeLocal(binding, info, kind)) {
            Reachability.Origin localOrig =
                    (ownerKind == OwnerKind.FUNCTION || !casePureStack.isEmpty())
                            ? bindLocalOrigin(binding, init, defType)
                            : (ec.javaResolver.isDeeplyImmutable(defType)
                                    ? Reachability.Origin.IMMUTABLE
                                    : withLocalAliasKey(init, binding, defType));
            flow.env.put(binding, localOrig);
        } else {
            if (init.unique && init.uniqueOwner != null) {
                demoteUniqueOwner(init.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            markStoredOrigin(init, "outer binding " + def.name(), def);
        }
        return Reachability.Origin.IMMUTABLE;
    }

    boolean isOwnedScopeLocal(BindingId decl, BindingInfo info) {
        if (decl == null || info == null) {
            return false;
        }
        LoweringTargets.DefKind kind =
                info.isStaticBodyScope() || decl.kind() == BindingId.BindingKind.STATIC_FIELD
                        ? LoweringTargets.DefKind.STATIC
                        : null;
        return isOwnedScopeLocal(decl, info, kind);
    }

    boolean isOwnedScopeLocal(
            BindingId decl, BindingInfo info, LoweringTargets.DefKind explicitKind) {
        if (decl == null
                || info == null
                || explicitKind == LoweringTargets.DefKind.STATIC
                || info.isStaticBodyScope()
                || decl.kind() == BindingId.BindingKind.STATIC_FIELD
                || ec.escapedCapturedLocals.contains(decl)) {
            return false;
        }
        int declFn = info.enclosingFunctionCallableId();
        if (ownerKind == OwnerKind.FUNCTION) {
            return declFn == ownerCallableId && !info.isFileScope();
        }
        if (ownerKind == OwnerKind.TOP_LEVEL
                || ownerKind == OwnerKind.STATIC_BLOCK
                || ownerKind == OwnerKind.PROBE) {
            return declFn == 0;
        }
        return InitEffectAnalyzer.isInitOwnedLocal(ownerKind, ownerSpan, info);
    }

    Reachability.Origin evalVarAssign(TypedExpr.Assign assign) {
        accum.stmtHasSideEffect = true;
        String compoundOp = assign.compoundOp();
        String assignedName = assign.name();
        BindingId decl = assign.binding();
        Reachability.Origin rhs = eval(assign.rhs());
        MatchEffectAnalyzer.checkCaseVarAssign(this, decl, assignedName, assign);
        Reachability.Origin assignedVal = rhs;
        BindingInfo info = decl != null ? tree.bindingInfo(decl) : null;
        if (compoundOp != null) {
            Reachability.Origin lhsOrig =
                    decl != null
                            ? flow.env.getOrDefault(decl, Reachability.Origin.IMMUTABLE)
                            : Reachability.Origin.IMMUTABLE;
            Type lhsType = info != null ? info.type() : assign.type();
            assignedVal =
                    checkCompoundAssignEffects(
                            compoundOp, lhsType, lhsOrig, rhs, assign, null, assign.rhs());
        }
        if (!flow.activeTryStack.isEmpty()) {
            flow.activeTryStack.peek().recordUnwindEnv(flow.env);
        }
        if (decl != null) {
            if (compoundOp != null) {
                Reachability.Origin cur = flow.env.get(decl);
                if (cur != null && cur.moved) {
                    reportOnce("Use of moved variable " + assignedName, assign);
                }
            }
            if (config.paramIndex().containsKey(decl)) {
                Type pType = info != null ? info.type() : assign.type();
                Reachability.Origin merged = bindLocalOrigin(decl, assignedVal, pType);
                flow.env.put(decl, merged);
                return merged;
            }
            int declFn = info != null ? info.enclosingFunctionCallableId() : 0;
            if (isOwnedScopeLocal(decl, info)) {
                Type dType = info != null ? info.type() : assign.type();
                Reachability.Origin next =
                        (ownerKind == OwnerKind.FUNCTION || !casePureStack.isEmpty())
                                ? bindLocalOrigin(decl, assignedVal, dType)
                                : withLocalAliasKey(assignedVal, decl, dType);
                flow.env.put(decl, next);
                return next;
            }
            if (declFn > 0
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

    Reachability.Origin evalMemberAssign(
            TypedExpr assign,
            TypedExpr recv,
            String assignedName,
            String compoundOp,
            TypedExpr rhsExpr) {
        accum.stmtHasSideEffect = true;
        Reachability.Origin recvOrig = eval(recv);
        Reachability.Origin rhs = eval(rhsExpr);
        Type recvType = effectiveType(recv);
        if (compoundOp != null) {
            Type lhsType = memberTypeForCompoundAssign(recvType, assignedName, assign);
            Reachability.Origin lhsOrig =
                    recvOrig.deriveMember(assignedName, ec.javaResolver.isDeeplyImmutable(lhsType));
            rhs =
                    checkCompoundAssignEffects(
                            compoundOp, lhsType, lhsOrig, rhs, assign, recv, rhsExpr);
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
            Object rhsOwner = rhs.owned() ? rhs.uniqueOwner : null;
            TypeNode tn = ownerTypeDecl != null ? ownerTypeDecl.typeNode() : null;
            recordPrivateFieldWrite(tn, assignedName, rhs);
            Reachability.Origin res =
                    InitEffectAnalyzer.recordConstructingFieldStore(
                            this, rhs, effectiveType(rhsExpr), assignedName, assign);
            tagPrivateFieldOwnerAlias(assignedName, rhsOwner);
            return res;
        }
        Object rhsOwner = rhs.owned() ? rhs.uniqueOwner : null;
        if (InitEffectAnalyzer.isDirectThisExpr(recv)) {
            TypeNode tn = ownerTypeDecl != null ? ownerTypeDecl.typeNode() : null;
            recordPrivateFieldWrite(tn, assignedName, rhs);
        } else {
            for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(recvType))) {
                if (m instanceof Type.Instance inst) {
                    ec.disqualifyPrivateField(inst.node(), assignedName);
                }
            }
        }
        recordTargetMutation(recvOrig, recv, "field assignment ." + assignedName, assign, true);
        markStoredIntoTarget(recvOrig, rhs, effectiveType(rhsExpr), assignedName, assign);
        if (InitEffectAnalyzer.isDirectThisExpr(recv)) {
            tagPrivateFieldOwnerAlias(assignedName, rhsOwner);
        }
        return rhs;
    }

    private Type memberTypeForCompoundAssign(Type recvType, String fieldName, TypedExpr assign) {
        Type unwrapped = TypeAlgebra.unwrapFrozen(recvType);
        List<Type> memberTypes = new ArrayList<>();
        for (Type m : Type.membersOf(unwrapped)) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member member = ec.host.findMember(inst.node(), fieldName);
                if (member != null) {
                    memberTypes.add(ec.host.memberType(inst.node(), member));
                }
            }
        }
        if (!memberTypes.isEmpty()) {
            return memberTypes.size() == 1 ? memberTypes.get(0) : Type.union(memberTypes);
        }
        return assign.type();
    }

    Reachability.Origin checkCompoundAssignEffects(
            String op,
            Type lhsType,
            Reachability.Origin lhsOrig,
            Reachability.Origin rhsOrig,
            TypedExpr assign,
            TypedExpr recv,
            TypedExpr rhsExpr) {
        Type resType = assign.type();
        if (resType == Type.ERROR || lhsType == Type.ERROR || hasPriorDiagnostic(assign)) {
            return Reachability.Origin.IMMUTABLE;
        }
        String opMethod = Operators.method(op);
        if (opMethod != null && lhsType != null) {
            Reachability.Origin opOrig =
                    OperatorAndLoopEffectAnalyzer.applyOperatorMethodEffects(
                            this,
                            assign,
                            opMethod,
                            recv != null ? recv : assign,
                            lhsOrig,
                            lhsType,
                            rhsExpr,
                            rhsOrig);
            if (opOrig != null) {
                return opOrig;
            }
        }
        if ("+".equals(op) && resType == Type.STRING) {
            Type rhsType = effectiveType(rhsExpr);
            applyEffects(ec.javaResolver.toStringProfile(rhsType));
            if (rhsType instanceof Type.Array) {
                recordTargetRead(rhsOrig, rhsType);
            }
        } else if (("//".equals(op) || "mod".equals(op) || "%".equals(op))
                && !(resType instanceof Type.Instance)
                && !isNonZeroIntegerConstant(rhsExpr)) {
            accum.nothrow = false;
        }
        return Reachability.Origin.IMMUTABLE;
    }

    Reachability.Origin evalVarRef(TypedExpr.VarRef ref) {
        BindingId decl = ref.binding();
        if (decl != null) {
            Type declType = ref.type();
            boolean imm = ec.javaResolver.isDeeplyImmutable(declType);
            boolean narrowedImm =
                    declType != null && declType != Type.ERROR && declType != Type.NOTHING && imm;
            if (config.paramIndex().containsKey(decl)) {
                Reachability.Origin orig =
                        flow.env.getOrDefault(
                                decl,
                                Reachability.Origin.ofParam(
                                        config.paramIndex().get(decl), decl, imm));
                if (orig.moved) {
                    reportOnce("Use of moved variable " + ref.name(), ref);
                }
                return (!orig.moved && narrowedImm) ? Reachability.Origin.IMMUTABLE : orig;
            }
            if (config.pseudoForwarded().containsKey(decl)) {
                return Reachability.Origin.ofParam(config.pseudoForwarded().get(decl), decl, false);
            }
            BindingInfo info = tree.bindingInfo(decl);
            int declFn = info != null ? info.enclosingFunctionCallableId() : 0;
            if (isOwnedScopeLocal(decl, info)) {
                Reachability.Origin orig =
                        flow.env.getOrDefault(decl, Reachability.Origin.ofExternal(decl, imm));
                if (orig.moved) {
                    reportOnce("Use of moved variable " + ref.name(), ref);
                }
                return (!orig.moved && narrowedImm) ? Reachability.Origin.IMMUTABLE : orig;
            }
            if (declFn > 0
                    && frameChain.contains(declFn)
                    && !ec.escapedCapturedLocals.contains(decl)) {
                accum.frameReadOwners.add(declFn);
                return Reachability.Origin.ofExternal(decl, imm);
            }
            if ((info != null && info.isReassigned()) || !isImmutableOuterBinding(info, declType)) {
                accum.deterministic = false;
            }
            if (info != null
                    && isDefBindingKind(decl.kind())
                    && tree.boundCallableId(decl) <= 0
                    && info.span() != null
                    && info.span().hasOffsets()
                    && ref.span() != null
                    && ref.span().hasOffsets()
                    && info.span().startIndex() > ref.span().startIndex()) {
                accum.nothrow = false;
            }
            return Reachability.Origin.ofExternal(decl, imm);
        }
        Type selType = ref.type();
        if (selType == Type.ANY || selType == Type.NULLABLE_ANY || selType == Type.ERROR) {
            accum.deterministic = false;
            accum.nothrow = false;
            return Reachability.Origin.ofExternal(null, false);
        }
        if (tree.typingFacts().exprCallChecks().containsKey(ref.nodeId())) {
            accum.nothrow = false;
        }
        if (ref.refKind() == TypedExpr.VarRefKind.BABBLE_AXIOM) {
            boolean imm = ec.javaResolver.isDeeplyImmutable(selType);
            return Reachability.Origin.ofExternal(null, imm);
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private static boolean isDefBindingKind(BindingId.BindingKind kind) {
        return kind == BindingId.BindingKind.LOCAL_DEF
                || kind == BindingId.BindingKind.LOCAL_VAR
                || kind == BindingId.BindingKind.GLOBAL_DEF
                || kind == BindingId.BindingKind.GLOBAL_VAR
                || kind == BindingId.BindingKind.FIELD
                || kind == BindingId.BindingKind.STATIC_FIELD;
    }

    Reachability.Origin evalMemberRead(
            TypedExpr sel, TypedExpr recvExpr, String fieldName, String receiverText) {
        Reachability.Origin recvOrig = eval(recvExpr);
        Type recvType = effectiveType(recvExpr);
        Type resType = sel.type();
        boolean immRes = ec.javaResolver.isDeeplyImmutable(resType);

        LoweringTargets.JavaFieldTarget jft = tree.typingFacts().exprJavaFieldTarget(sel.nodeId());
        if (jft != null) {
            if (JavaEffectResolver.isStaticField(jft)) {
                if (!JavaEffectResolver.isFinalField(jft)) {
                    accum.deterministic = false;
                }
            } else if (!JavaEffectResolver.isFinalField(jft)) {
                recordTargetRead(recvOrig, recvType);
            }
            if (tree.typingFacts().exprCallChecks().containsKey(sel.nodeId())) {
                accum.nothrow = false;
            }
            return immRes ? Reachability.Origin.IMMUTABLE : recvOrig.deriveMember(fieldName, false);
        }
        if (recvType instanceof Type.JavaClassValue jcv) {
            if (JavaEffectResolver.isMutableStaticJavaField(jcv.type(), fieldName)) {
                accum.deterministic = false;
            }
            if (tree.typingFacts().exprCallChecks().containsKey(sel.nodeId())) {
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
            if (!ec.host.isModuleExportImmutable(mod.module(), fieldName, resType)) {
                accum.deterministic = false;
            }
            return Reachability.Origin.ofExternal(null, immRes);
        }
        if (tree.typingFacts().exprCallChecks().containsKey(sel.nodeId())) {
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
            String label = receiverText != null ? receiverText : tree.exprLabel(recvExpr);
            Reachability.CaptureInfo cap =
                    Reachability.CaptureInfo.of(
                            List.of(
                                    new Reachability.CapturedSlot(
                                            recvOrig, isMutBound, shallowMut, frozenRecv, label)),
                            Set.of(),
                            Set.of());
            return derived.withCapture(cap);
        }
        return derived;
    }

    private boolean isShallowBoundMethodSelection(Type recvType, String fieldName, Type resType) {
        if (resType instanceof Type.Function tf) {
            int cid = tree.typingFacts().functionLiteralId(tf);
            if (cid > 0) {
                EffectChecker.CallableSummary sum = ec.summaries.get(cid);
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
                TypedTypeDecl td = tree.typeDeclByNodeId(inst.node().id);
                if (td != null
                        && td.inFile()
                        && (td.kind() == ClassShape.Kind.CLASS
                                || td.kind() == ClassShape.Kind.VALUE_CLASS)
                        && FieldInitAnalysis.classMayThrowFieldTdz(tree, td)) {
                    TypeNode.Member member = inst.node().members.get(fieldName);
                    if (member != null
                            && !member.isMethod()
                            && !member.hasFunction
                            && !inst.node().parameterMembers.contains(member.index)) {
                        return true;
                    }
                } else if (inst.node().kind == ClassShape.Kind.OBJECT
                        || inst.node().isInterface()) {
                    TypeNode.Member member = ec.host.findMember(inst.node(), fieldName);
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
            int cid = tree.typingFacts().functionLiteralId(tf);
            if (cid > 0) {
                EffectChecker.CallableSummary sum = ec.summaries.get(cid);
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
                    TypeNode.Member member = ec.host.findMember(inst.node(), fieldName);
                    if (member != null) {
                        int mcid = ec.host.memberCallableId(member);
                        if (mcid > 0) {
                            EffectChecker.CallableSummary sum = ec.summaries.get(mcid);
                            if (sum != null && sum.effects().mutThis()) {
                                return true;
                            }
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

    boolean isImmutableOuterBinding(BindingInfo info, Type type) {
        if (info != null && info.isReassigned()) {
            return false;
        }
        return ec.javaResolver.isImmutableConstantValue(type);
    }

    Reachability.Origin checkClosureCaptureEscape(TypedExpr.Lambda lam) {
        return InitEffectAnalyzer.checkClosureCaptureEscape(ec, this, lam);
    }

    boolean callableContainsThis(TypedCallable callable) {
        if (callable == null) {
            return false;
        }
        boolean[] found = {false};
        for (TypedParam p : callable.params()) {
            if (p.defaultValue() != null) {
                scanThisWithoutNestedTypes(p.defaultValue(), found);
                if (found[0]) {
                    return true;
                }
            }
        }
        if (callable.body() != null) {
            scanThisWithoutNestedTypes(callable.body(), found);
        }
        return found[0];
    }

    private void scanThisWithoutNestedTypes(TypedExpr root, boolean[] found) {
        if (root == null || found[0]) {
            return;
        }
        if (root instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (root instanceof TypedExpr.ThisRef) {
            found[0] = true;
            return;
        }
        if (root instanceof TypedExpr.Lambda lam) {
            TypedCallable inner = tree.callable(lam.callableId());
            if (inner != null && callableContainsThis(inner)) {
                found[0] = true;
            }
            return;
        }
        TypedTreeWalk.forEachChild(root, child -> scanThisWithoutNestedTypes(child, found));
    }

    Reachability.Origin evalIf(TypedExpr.If ctx) {
        eval(ctx.condition());
        Map<Object, Reachability.Origin> snapshot = flow.snapshot();
        List<Object> addedReadOnly = collectUnsoundMutableNarrowedKeys(ctx.condition());
        for (Object k : addedReadOnly) {
            flow.readOnlyNarrowedKeys.add(k);
        }
        Reachability.Origin thenOrig;
        try {
            thenOrig = eval(ctx.thenBranch());
            if (!addedReadOnly.isEmpty()
                    && EffectEscapeRules.touchesReadOnlyNarrowed(state, thenOrig)
                    && flow.discardedExprKey != ctx) {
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
        Reachability.Origin elseOrig =
                ctx.elseBranch() != null ? eval(ctx.elseBranch()) : Reachability.Origin.IMMUTABLE;
        Map<Object, Reachability.Origin> afterElse = flow.env;

        flow.env = mergeEnvs(afterThen, afterElse);
        return EffectEscapeRules.joinBranchValues(state, thenOrig, elseOrig);
    }

    private List<Object> collectUnsoundMutableNarrowedKeys(TypedExpr expr) {
        List<Object> keys = new ArrayList<>();
        collectUnsoundMutableNarrowedKeysInto(expr, keys);
        return keys;
    }

    private void collectUnsoundMutableNarrowedKeysInto(TypedExpr raw, List<Object> out) {
        if (raw == null) {
            return;
        }
        TypedExpr u = unwrapParens(raw);
        if (u instanceof TypedExpr.BooleanOp bo && bo.isAnd()) {
            collectUnsoundMutableNarrowedKeysInto(bo.left(), out);
            collectUnsoundMutableNarrowedKeysInto(bo.right(), out);
            return;
        }
        if (u instanceof TypedExpr.TypeTest isExpr) {
            Type target = isExpr.targetType();
            Type before = effectiveType(isExpr.expr());
            if (target != null
                    && before != null
                    && ec.host.isUnsoundMutableNarrow(before, target)) {
                TypedExpr lhs = unwrapParens(isExpr.expr());
                if (lhs instanceof TypedExpr.VarRef ref
                        && ref.binding() != null
                        && !flow.readOnlyNarrowedKeys.contains(ref.binding())) {
                    out.add(ref.binding());
                }
            }
        }
    }

    Reachability.Origin evalWhile(TypedExpr.While ctx) {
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
                eval(ctx.condition());
                bodyOrig = eval(ctx.body());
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
            ec.loopNothrow.put(ctx.nodeId(), accum.nothrow);
            accum.nothrow = outerNothrow && accum.nothrow;
        }
        return breakAcc[0] != null
                ? EffectEscapeRules.joinBranchValues(state, bodyOrig, breakAcc[0])
                : bodyOrig;
    }

    Reachability.Origin evalBooleanOp(TypedExpr.BooleanOp ctx) {
        eval(ctx.left());
        Map<Object, Reachability.Origin> before = flow.snapshot();
        eval(ctx.right());
        flow.env = mergeEnvs(before, flow.env);
        return Reachability.Origin.IMMUTABLE;
    }

    static Long tryEvalIntegerConstant(TypedExpr expr) {
        TypedExpr cur = unwrapParens(expr);
        if (cur instanceof TypedExpr.Literal lit) {
            if (lit.kind() == TypedExpr.LiteralKind.INT
                    || lit.kind() == TypedExpr.LiteralKind.LONG
                    || lit.kind() == TypedExpr.LiteralKind.BYTE
                    || lit.kind() == TypedExpr.LiteralKind.SHORT) {
                if (lit.value() instanceof Number num) {
                    return num.longValue();
                }
            }
            return null;
        }
        if (cur instanceof TypedExpr.UnaryOp un && un.op() == TypedExpr.UnaryKind.NEGATE) {
            Long inner = tryEvalIntegerConstant(un.operand());
            return inner != null && inner != Long.MIN_VALUE ? -inner : null;
        }
        if (cur instanceof TypedExpr.UnaryOp un && un.op() == TypedExpr.UnaryKind.BIT_NOT) {
            Long inner = tryEvalIntegerConstant(un.operand());
            return inner != null ? ~inner : null;
        }
        return null;
    }

    static boolean isNonZeroIntegerConstant(TypedExpr expr) {
        Long v = tryEvalIntegerConstant(expr);
        return v != null && v != 0L;
    }

    static boolean isPositiveIntegerConstant(TypedExpr expr) {
        Long v = tryEvalIntegerConstant(expr);
        return v != null && v > 0L;
    }

    int resolveParamCallbackIndex(TypedExpr expr) {
        if (!config.trackSymbolic() || expr == null) {
            return -1;
        }
        TypedExpr u = unwrapParens(expr);
        if (u instanceof TypedExpr.VarRef ref && ref.binding() != null) {
            Integer idx = config.paramIndex().get(ref.binding());
            if (idx != null && !config.forwardedParams().contains(idx)) {
                return idx;
            }
        }
        return -1;
    }

    Type effectiveType(TypedExpr expr) {
        if (expr == null) {
            return Type.ERROR;
        }
        TypedExpr unwrapped = unwrapParens(expr);
        return unwrapped instanceof TypedExpr.VarRef ? unwrapped.type() : expr.type();
    }

    private boolean isRedundantCast(Type src, Type dst) {
        if (src == null || dst == null || src == Type.ERROR || dst == Type.ERROR) {
            return true;
        }
        return ec.host.assignableNoWidening(src, dst);
    }

    int enclosingFunctionOfDecl(BindingId decl) {
        if (decl == null) {
            return 0;
        }
        BindingInfo info = tree.bindingInfo(decl);
        return info != null ? info.enclosingFunctionCallableId() : 0;
    }
}
