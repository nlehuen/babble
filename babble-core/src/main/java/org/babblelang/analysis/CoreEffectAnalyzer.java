package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.AliasHeap.NodeId;
import org.babblelang.analysis.AliasHeap.Ownership;
import org.babblelang.analysis.AliasHeap.RootSummary;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.Liveness;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.Operators;

/**
 * AST-free, reflection-free intra-procedural effect body analyzer on {@link TypedProgramTree} and
 * {@link AliasHeap} ({@code BIP053-I1}, {@code BIP053-I2}).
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
    final Liveness.Result liveness;
    final Map<Integer, SourceSpan> allocSpans = new HashMap<>();
    final Map<Integer, Capability> exprCaps = new HashMap<>();
    final Capability thisCap;
    Capability inferredReturnCap;
    int currentExprNodeId = -1;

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
        this.liveness = computeLiveness(tree, ownerKind, ownerCallable, ownerTypeDecl);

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

        this.thisCap =
                (ownerKind == OwnerKind.PRIMARY_CTOR
                                || ownerKind == OwnerKind.SECONDARY_CTOR
                                || ownerKind == OwnerKind.OBJECT_INIT)
                        ? Capability.MUT_BORROWED
                        : this.declaredPrefix.receiverCapability();

        if (this.ownerHasThis) {
            flow.heap = flow.heap.seedThis();
        }
        for (int i = 0; i < pCount; i++) {
            TypedParam p = this.params.get(i);
            BindingId key = p.binding();
            if (key == null) {
                continue;
            }
            Type pType = p.type();
            if (ec.javaResolver.isDeeplyImmutable(pType)) {
                flow.env.put(key, ValueRef.EMPTY);
                flow.setBindingCap(key, Capability.CONST_SHARED);
                ec.recordBindingCap(key, Capability.CONST_SHARED);
            } else {
                boolean isUnique = i < uniqueParams.length && uniqueParams[i];
                flow.heap = flow.heap.seedParam(i, isUnique);
                flow.env.put(key, ValueRef.of(new NodeId.Param(i)));
                Capability pCap =
                        (inferMut
                                        && i < mutParams.length
                                        && mutParams[i]
                                        && !p.capability().isMut())
                                ? Capability.of(
                                        Capability.Mutability.MUT, p.capability().ownership())
                                : p.capability();
                flow.setBindingCap(key, pCap);
                ec.recordBindingCap(key, pCap);
            }
        }
        for (Integer pseudoIdx : pseudoForwarded.values()) {
            flow.heap = flow.heap.seedParam(pseudoIdx, false);
        }
    }

    private static Liveness.Result computeLiveness(
            TypedProgramTree tree,
            OwnerKind ownerKind,
            TypedCallable ownerCallable,
            TypedTypeDecl ownerTypeDecl) {
        if (tree == null) {
            return Liveness.Result.EMPTY;
        }
        return switch (ownerKind) {
            case FUNCTION -> Liveness.analyze(tree, ownerCallable);
            case TOP_LEVEL -> Liveness.analyzeTopLevel(tree);
            case PRIMARY_CTOR, OBJECT_INIT ->
                    ownerTypeDecl != null
                            ? Liveness.analyzeStatements(tree, ownerTypeDecl.bodyStatements())
                            : Liveness.Result.EMPTY;
            case SECONDARY_CTOR -> {
                if (ownerTypeDecl != null
                        && ownerCallable != null
                        && ownerCallable.body() != null) {
                    List<TypedExpr> combined =
                            new ArrayList<>(ownerTypeDecl.bodyStatements().size() + 1);
                    combined.addAll(ownerTypeDecl.bodyStatements());
                    combined.add(ownerCallable.body());
                    yield Liveness.analyzeStatements(tree, combined);
                }
                yield Liveness.analyze(tree, ownerCallable);
            }
            case STATIC_BLOCK, PROBE -> Liveness.Result.EMPTY;
        };
    }

    SourceSpan allocSpan(int siteId) {
        return allocSpans.get(siteId);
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
            ValueRef target, String reason, Object siteKey, boolean shallow) {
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
    public void recordReturnedFrameLocals(ValueRef retRef) {
        if (ownerCallableId <= 0 || retRef == null || retRef.isEmpty()) {
            return;
        }
        RootSummary exp = flow.heap.exposes(retRef);
        for (Object root : exp.outerBindings()) {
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
        TypeDescriptor tn = ownerTypeDecl != null ? ownerTypeDecl.typeDescriptor() : null;
        return ec.isEncapsulatedPrivateField(tn, fieldName);
    }

    @Override
    public void recordPrivateFieldEscape(ValueRef ref) {
        TypeDescriptor tn = ownerTypeDecl != null ? ownerTypeDecl.typeDescriptor() : null;
        if (tn == null || ref == null || ref.isEmpty()) {
            return;
        }
        for (String field : flow.heap.exposedPrivateThisFields(ref)) {
            ec.disqualifyPrivateField(tn, field);
        }
    }

    private boolean isShellFreshOrImmutable(ValueRef ref) {
        if (ref == null || ref.isEmpty()) {
            return true;
        }
        if (!flow.heap.isOwnedShell(ref)) {
            return false;
        }
        return flow.heap.owners(ref.nodes(), true).isEmpty();
    }

    void recordPrivateFieldWrite(TypeDescriptor targetNode, String fieldName, ValueRef rhs) {
        if (targetNode == null || fieldName == null) {
            return;
        }
        if (!isShellFreshOrImmutable(rhs)) {
            ec.disqualifyPrivateField(targetNode, fieldName);
        }
    }

    @Override
    public boolean isDeadAfterExpr(Object exprKey, Object bindingKey) {
        if (liveness == null
                || !(exprKey instanceof TypedExpr te)
                || te.nodeId() <= 0
                || !(bindingKey instanceof BindingId bid)
                || !liveness.hasNode(te.nodeId())) {
            return false;
        }
        return !liveness.liveBindingsAfter(te.nodeId()).contains(bid);
    }

    @Override
    public boolean hasOnlyImmutableInterfaceSurface(Type type) {
        if (type == null) {
            return false;
        }
        Type unwrapped = Type.withoutNull(type);
        if (!(unwrapped instanceof Type.Instance inst) || !inst.descriptor().isInterface()) {
            return false;
        }
        if (inst.descriptor().members.isEmpty()) {
            return false;
        }
        for (TypeDescriptor.Member m : inst.descriptor().members.values()) {
            Type mt = ec.host.memberType(inst.descriptor(), m);
            if (mt instanceof Type.Function tf) {
                if (!ec.javaResolver.isDeeplyImmutable(tf.result())) {
                    return false;
                }
            } else if (mt instanceof Type.Overloaded ov) {
                for (Type.Function alt : ov.alternatives()) {
                    if (!ec.javaResolver.isDeeplyImmutable(alt.result())) {
                        return false;
                    }
                }
            } else if (mt != null && !ec.javaResolver.isDeeplyImmutable(mt)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean isCapturedClassDef(Object binding) {
        if (ownerTypeDecl == null
                || !(binding instanceof BindingId decl)
                || !ownerTypeDecl.capturedBindings().contains(decl)) {
            return false;
        }
        if (Integer.valueOf(ownerTypeDecl.id()).equals(ec.privateLocalClassVars.get(decl))) {
            return true;
        }
        BindingInfo info = tree.bindingInfo(decl);
        return info != null
                && !info.isReassigned()
                && !info.isFileScope()
                && !info.isStaticBodyScope();
    }

    @Override
    public boolean isDeeplyImmutable(Type type) {
        return ec.javaResolver.isDeeplyImmutable(type);
    }

    @Override
    public Set<NodeId> pinnedNodesAt(Object siteKey) {
        int nodeId = siteKey instanceof TypedExpr te ? te.nodeId() : currentExprNodeId;
        Set<?> liveBindings =
                nodeId > 0 && liveness.hasNode(nodeId)
                        ? liveness.liveBindingsAfter(nodeId)
                        : flow.env.keySet();
        return flow.heap.pinnedNodes(liveBindings, flow.env, flow.inFlightOperands);
    }

    // ---------------------------------------------------------------- Delegating escape helpers

    void recordTargetRead(ValueRef ref, Type targetType) {
        EffectEscapeRules.recordTargetRead(state, ref, targetType, this);
    }

    void recordTargetRead(ValueRef ref, Type targetType, Capability targetCap) {
        EffectEscapeRules.recordTargetRead(state, ref, targetType, targetCap, this);
    }

    boolean isUnattachedUniqueOrImmutable(ValueRef ref, Type type, Object siteKey) {
        return EffectEscapeRules.isUnattachedUniqueOrImmutable(state, ref, type, siteKey, this);
    }

    private EvalResult recordCap(TypedExpr expr, EvalResult raw) {
        Capability cap = raw.cap();
        if (expr == null) {
            return raw;
        }
        Capability normalized =
                (isDeeplyImmutable(expr.type()) && !cap.isUnique()) ? Capability.CONST_SHARED : cap;
        if (expr.nodeId() > 0) {
            exprCaps.put(expr.nodeId(), normalized);
        }
        return normalized == cap ? raw : EvalResult.of(raw.ref(), normalized);
    }

    Capability capOf(TypedExpr expr) {
        if (expr == null) {
            return Capability.CONST_SHARED;
        }
        Capability c = expr.nodeId() > 0 ? exprCaps.get(expr.nodeId()) : null;
        if (isDeeplyImmutable(expr.type())) {
            return (c != null && c.isUnique()) ? c : Capability.CONST_SHARED;
        }
        return c != null ? c : Capability.CONST_BORROWED;
    }

    boolean isFrozenCap(TypedExpr expr) {
        if (expr == null) {
            return false;
        }
        return isDeeplyImmutable(expr.type()) || capOf(expr).guaranteesDeepImmutability();
    }

    @Override
    public Set<?> liveBindingsAt(Object siteKey) {
        int nodeId = siteKey instanceof TypedExpr te ? te.nodeId() : currentExprNodeId;
        return nodeId > 0 && liveness.hasNode(nodeId)
                ? liveness.liveBindingsAfter(nodeId)
                : flow.env.keySet();
    }

    @Override
    public String bindingDisplayName(Object binding) {
        return binding instanceof BindingId bid ? bid.name() : String.valueOf(binding);
    }

    Capability resolvedReturnCapability() {
        if (inferredReturnCap != null) {
            return inferredReturnCap;
        }
        if (ownerCallable != null
                && ownerCallable.signature() != null
                && isDeeplyImmutable(ownerCallable.signature().result())) {
            return Capability.CONST_SHARED;
        }
        return accum.uniqueResult ? Capability.MUT_UNIQUE : Capability.CONST_BORROWED;
    }

    boolean checkTransfer(
            ValueRef srcRef,
            Capability srcCap,
            Capability dstCap,
            Type srcType,
            Type dstType,
            String targetDesc,
            Object siteKey) {
        return EffectEscapeRules.checkTransfer(
                state, srcRef, srcCap, dstCap, srcType, dstType, targetDesc, siteKey, this);
    }

    ValueRef bindLocalRef(BindingId decl, ValueRef rhs, Type localType, Capability targetCap) {
        return EffectEscapeRules.bindLocalRef(state, decl, rhs, localType, targetCap, this);
    }

    void recordTargetMutation(
            ValueRef target, TypedExpr targetExpr, String reason, Object siteKey, boolean shallow) {
        recordTargetMutation(target, targetExpr, reason, siteKey, shallow, false);
    }

    void recordTargetMutation(
            ValueRef target,
            TypedExpr targetExpr,
            String reason,
            Object siteKey,
            boolean shallow,
            boolean writesRef) {
        Type targetType = targetExpr != null ? effectiveType(targetExpr) : null;
        boolean isErr = targetType == Type.ERROR;
        EffectEscapeRules.recordTargetMutation(
                state, target, isErr, reason, siteKey, shallow, writesRef, targetType, this);
    }

    void markStoredIntoField(
            ValueRef target,
            ValueRef value,
            Type valueType,
            String fieldName,
            boolean encapsulatedThisField,
            Object siteKey) {
        EffectEscapeRules.markStoredIntoField(
                state, target, value, valueType, fieldName, encapsulatedThisField, siteKey, this);
    }

    void markStoredRef(ValueRef value, String destination, Object siteKey) {
        EffectEscapeRules.markStoredRef(state, value, destination, siteKey, false, this);
    }

    void markParamEscaped(int p, String destination, Object siteKey) {
        EffectEscapeRules.markParamEscaped(state, p, destination, siteKey, this);
    }

    void recordReturnRef(ValueRef value, boolean isExplicitReturn, Object siteKey) {
        recordReturnRef(value, null, null, isExplicitReturn, siteKey);
    }

    void recordReturnRef(
            ValueRef value,
            Capability valueCap,
            TypedExpr valueExpr,
            boolean isExplicitReturn,
            Object siteKey) {
        EffectEscapeRules.recordReturnRef(state, value, isExplicitReturn, siteKey, this);
        if (valueCap != null) {
            Capability cursorBackedCap = flow.constBackedCursorCap(value);
            if (cursorBackedCap != null && !cursorBackedCap.isMut()) {
                ec.recordReturnedConstBackedCursor(ownerCallableId, cursorBackedCap);
            }
            Capability declaredRet =
                    ownerCallable != null ? ownerCallable.declaredReturnCapability() : null;
            Type valType = valueExpr != null ? effectiveType(valueExpr) : Type.ANY;
            Type retType =
                    ownerCallable != null && ownerCallable.signature() != null
                            ? ownerCallable.signature().result()
                            : Type.ANY;
            if (declaredRet != null) {
                checkTransfer(value, valueCap, declaredRet, valType, retType, "return", siteKey);
            } else {
                inferredReturnCap =
                        inferredReturnCap == null
                                ? valueCap
                                : Capability.join(inferredReturnCap, valueCap);
            }
        }
    }

    ValueRef readFieldRef(ValueRef base, String fieldName, boolean encapThis) {
        AliasHeap.ReadResult rr = flow.heap.readField(base, fieldName, encapThis);
        flow.heap = rr.heap();
        return rr.value();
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

    void recordCallbackArgFlow(int cbIdx, int slotIdx, ValueRef argRef) {
        symbolic.recordCallbackArgFlow(cbIdx, slotIdx, flow.heap, argRef);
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
        if (isOwnedScopeLocal(decl, info)
                && !(ownerKind == OwnerKind.TOP_LEVEL && tree.exports().contains(decl.name()))) {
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

    EvalResult evalBlockExpr(TypedExpr expr, boolean discardLast) {
        if (expr == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (expr instanceof TypedExpr.Block blk) {
            EvalResult out = evalStatements(blk.statements(), discardLast);
            return recordCap(blk, discardLast ? EvalResult.EMPTY_CONST_SHARED : out);
        }
        if (discardLast) {
            evalDiscarded(expr);
            flow.recordActiveTryUnwinds();
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult last = eval(expr);
        flow.recordActiveTryUnwinds();
        return last;
    }

    EvalResult evalStatements(List<TypedExpr> stmts, boolean discardLast) {
        if (stmts == null || stmts.isEmpty()) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult last = EvalResult.EMPTY_CONST_SHARED;
        for (int i = 0; i < stmts.size(); i++) {
            TypedExpr stmt = stmts.get(i);
            if (i < stmts.size() - 1 || discardLast) {
                evalDiscarded(stmt);
                last = EvalResult.EMPTY_CONST_SHARED;
            } else {
                last = eval(stmt);
            }
            flow.recordActiveTryUnwinds();
        }
        return last;
    }

    void evalIgnored(TypedExpr expr) {
        var unused = eval(expr);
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
            evalIgnored(stmt);
            return;
        }
        if (stmt instanceof TypedExpr.Block blk) {
            var unusedBlk = recordCap(blk, evalStatements(blk.statements(), true));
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
            evalIgnored(stmt);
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

    EvalResult eval(TypedExpr expr) {
        if (expr == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (expr.type() == Type.ERROR) {
            accum.stmtHasError = true;
        }
        if (expr.nodeId() > 0 && expr.span() != null) {
            allocSpans.putIfAbsent(expr.nodeId(), expr.span());
        }
        int prevNodeId = currentExprNodeId;
        currentExprNodeId = expr.nodeId();
        try {
            return recordCap(expr, evalImpl(expr));
        } finally {
            currentExprNodeId = prevNodeId;
        }
    }

    private EvalResult evalImpl(TypedExpr expr) {
        return switch (expr) {
            case TypedExpr.Block b -> evalBlockExpr(b, b == flow.discardedExprKey);
            case TypedExpr.Forever f -> eval(f.body());
            case TypedExpr.Literally lit -> eval(lit.body());
            case TypedExpr.Literal lit -> EvalResult.EMPTY_CONST_SHARED;
            case TypedExpr.CoreTypeRef ctr -> EvalResult.EMPTY_CONST_SHARED;
            case TypedExpr.NoOp nop -> EvalResult.EMPTY_CONST_SHARED;
            case TypedExpr.ThisRef t -> {
                Type thisType = t.type() != null && t.type() != Type.ERROR ? t.type() : Type.ANY;
                if (!flow.constructingSelf && ec.javaResolver.isDeeplyImmutable(thisType)) {
                    yield EvalResult.of(ValueRef.EMPTY, thisCap);
                }
                flow.heap = flow.heap.seedThis();
                yield EvalResult.of(ValueRef.THIS, thisCap);
            }
            case TypedExpr.SuperRef s -> {
                flow.heap = flow.heap.seedThis();
                yield EvalResult.of(ValueRef.THIS, thisCap);
            }
            case TypedExpr.RecurseRef rec -> {
                if (ownerCallableId > 0 && !ec.scpTerminatingCallables.contains(ownerCallableId)) {
                    accum.terminating = false;
                }
                yield EvalResult.EMPTY_CONST_SHARED;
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
            case TypedExpr.BabbleEnumConstRef er -> {
                if (er.receiver() != null) {
                    evalIgnored(er.receiver());
                }
                yield EvalResult.EMPTY_CONST_SHARED;
            }
            case TypedExpr.BoundMethod bm ->
                    evalMemberRead(
                            bm, bm.receiver(), bm.methodName(), tree.textOf(bm.receiverSpan()));
            case TypedExpr.CallBabble cb -> calls.evalCall(cb);
            case TypedExpr.CallMethod cm -> calls.evalCall(cm);
            case TypedExpr.CallJava cj -> calls.evalCall(cj);
            case TypedExpr.CallCollection cc -> calls.evalCall(cc);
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
            case TypedExpr.Parallel par -> ParallelEffectAnalyzer.evalParallel(this, par);
            case TypedExpr.BooleanOp boolOp -> evalBooleanOp(boolOp);
            case TypedExpr.UnaryOp un -> evalUnaryOp(un);
            case TypedExpr.BinaryOp bin -> OperatorAndLoopEffectAnalyzer.evalBinaryOp(this, bin);
            case TypedExpr.RangeExpr range -> OperatorAndLoopEffectAnalyzer.evalRange(this, range);
            case TypedExpr.TypeTest tt -> {
                evalIgnored(tt.expr());
                yield EvalResult.EMPTY_CONST_SHARED;
            }
            case TypedExpr.In inExpr -> MatchEffectAnalyzer.evalIn(this, inExpr);
            case TypedExpr.NonNullAssert nna -> {
                EvalResult inner = eval(nna.expr());
                if (nna.expectedDescriptor() != null) {
                    accum.nothrow = false;
                    flow.recordActiveTryUnwinds();
                }
                Type dst = nna.type();
                ValueRef ref =
                        ec.javaResolver.isDeeplyImmutable(dst) ? ValueRef.EMPTY : inner.ref();
                yield EvalResult.of(ref, inner.cap());
            }
            case TypedExpr.OverloadLiteral ov -> {
                ValueRef joined = ValueRef.EMPTY;
                Capability joinedCap = null;
                for (TypedExpr alt : ov.alternatives()) {
                    EvalResult armRes = eval(alt);
                    ValueRef arm = armRes.ref();
                    Capability ac = armRes.cap();
                    joinedCap = joinedCap == null ? ac : Capability.join(joinedCap, ac);
                    if (!arm.isEmpty()) {
                        joined = joined.isEmpty() ? arm : ValueRef.join(joined, arm);
                    }
                }
                yield EvalResult.of(
                        joined, joinedCap != null ? joinedCap : Capability.CONST_SHARED);
            }
            case TypedExpr.TypeApplyExpr ta -> eval(ta.target());
            case TypedExpr.Widen w -> eval(w.expr());
            case TypedExpr.TypeCast cast -> evalTypeCast(cast);
            case TypedExpr.Return ret -> {
                accum.stmtHasSideEffect = true;
                MatchEffectAnalyzer.checkCaseControlFlow(this, ret, "return");
                EvalResult retRes =
                        ret.value() != null ? eval(ret.value()) : EvalResult.EMPTY_CONST_SHARED;
                recordReturnRef(retRes.ref(), retRes.cap(), ret.value(), true, ret);
                yield EvalResult.EMPTY_CONST_SHARED;
            }
            case TypedExpr.Break brk -> {
                accum.stmtHasSideEffect = true;
                MatchEffectAnalyzer.checkCaseControlFlow(this, brk, "break");
                EvalResult brkRes =
                        brk.value() != null ? eval(brk.value()) : EvalResult.EMPTY_CONST_SHARED;
                EffectFlowState.LoopBreakAcc acc = flow.loopBreaks.peek();
                if (acc != null) {
                    acc.ref =
                            acc.ref == null
                                    ? brkRes.ref()
                                    : EffectEscapeRules.joinBranchValues(
                                            state, acc.ref, brkRes.ref());
                    if (brk.value() != null) {
                        acc.cap =
                                EffectEscapeRules.joinBranchCap(
                                        acc.cap, brkRes.cap(), effectiveType(brk.value()), this);
                    }
                }
                flow.structured.recordBreak(brk.targetLoop(), flow.snapshot());
                yield EvalResult.EMPTY_CONST_SHARED;
            }
            case TypedExpr.Continue cont -> {
                accum.stmtHasSideEffect = true;
                MatchEffectAnalyzer.checkCaseControlFlow(this, cont, "continue");
                flow.structured.recordContinue(cont.targetLoop(), flow.snapshot());
                yield EvalResult.EMPTY_CONST_SHARED;
            }
            case TypedExpr.Throw throwExpr -> TryEffectAnalyzer.evalThrow(this, throwExpr);
        };
    }

    private EvalResult evalTypeDeclExpr(TypedExpr.TypeDeclExpr tdExpr) {
        TypedTypeDecl td = tree.typeDecl(tdExpr.typeDeclId());
        if (td == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        return switch (td.kind()) {
            case OBJECT -> InitEffectAnalyzer.evalObjectExpression(ec, this, tdExpr, td);
            case INTERFACE -> InitEffectAnalyzer.evalInterfaceExpression(ec, this, tdExpr, td);
            case CLASS, VALUE_CLASS -> InitEffectAnalyzer.evalClassExpression(ec, this, tdExpr, td);
            case ENUM -> InitEffectAnalyzer.evalEnumExpression(ec, this, tdExpr, td);
        };
    }

    private EvalResult evalUnaryOp(TypedExpr.UnaryOp un) {
        if (un.op() == TypedExpr.UnaryKind.NOT) {
            evalIgnored(un.operand());
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult opEval = eval(un.operand());
        Type opType = effectiveType(un.operand());
        if (opType != Type.ERROR && !hasPriorDiagnostic(un)) {
            String opMethod =
                    un.op() == TypedExpr.UnaryKind.BIT_NOT ? Operators.BIT_NOT : Operators.NEGATE;
            EvalResult opRes =
                    OperatorAndLoopEffectAnalyzer.applyOperatorMethodEffects(
                            this,
                            un,
                            opMethod,
                            un.operand(),
                            opEval.ref(),
                            opEval.cap(),
                            opType,
                            null,
                            null,
                            null);
            if (opRes != null) {
                return opRes;
            }
        }
        return EvalResult.EMPTY_CONST_SHARED;
    }

    private EvalResult evalTypeCast(TypedExpr.TypeCast cast) {
        EvalResult leftEval = eval(cast.expr());
        ValueRef leftRef = leftEval.ref();
        Type src = effectiveType(cast.expr());
        Type dst = cast.type();
        Capability srcCap = leftEval.cap();
        Capability castCap =
                ec.javaResolver.isDeeplyImmutable(dst)
                        ? Capability.CONST_SHARED
                        : (ec.host.isErasedOrCovariantNarrow(src, dst)
                                ? Capability.CONST_BORROWED
                                : srcCap);
        if (cast.explicitTargetCapability() != null
                && !ec.javaResolver.isDeeplyImmutable(dst)
                && !Capability.view(castCap, cast.explicitTargetCapability())) {
            reportOnce(
                    "Cannot cast "
                            + castCap.display()
                            + " to "
                            + cast.explicitTargetCapability().display(),
                    cast);
        } else if (cast.explicitTargetCapability() != null
                && !ec.javaResolver.isDeeplyImmutable(dst)) {
            castCap = cast.explicitTargetCapability();
        }
        if (cast.samTarget() != null
                && cast.explicitTargetCapability() == null
                && !ec.javaResolver.isDeeplyImmutable(dst)) {
            castCap =
                    (srcCap.isBorrowed()
                                    && InitEffectAnalyzer.hasBorrowedCaptureOrOwner(this, leftRef))
                            ? Capability.MUT_BORROWED
                            : Capability.MUT_UNIQUE;
        }
        if (!isRedundantCast(src, dst)) {
            accum.nothrow = false;
            flow.recordActiveTryUnwinds();
        }
        if (cast.samTarget() != null) {
            CallContract.RetainedContract rc =
                    JavaCallLowering.resolveRetainedContract(ec, null, "as", dst);
            if (rc != null) {
                Type unwrappedSrc = Type.withoutNull(src);
                if (unwrappedSrc == Type.ANY
                        || unwrappedSrc == Type.ERROR
                        || !TypeAlgebra.isCallable(unwrappedSrc)) {
                    reportOnce(
                            "Cannot adapt " + src + " to " + dst + ": callback effects are unknown",
                            cast);
                } else {
                    Class<?> samCls = JavaTypeBridge.javaClassOf(Type.withoutNull(dst));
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
                                    leftRef,
                                    leftRef,
                                    false,
                                    false,
                                    false,
                                    srcCap,
                                    false,
                                    -1,
                                    cands);
                    CallbackTransfer.checkRetainedCallbackCandidates(syntheticArg, rc, this);
                }
            }
            if (ec.javaResolver.isDeeplyImmutable(dst)) {
                return EvalResult.of(ValueRef.EMPTY, castCap);
            }
            ValueRef fresh = flow.allocate(cast.nodeId(), Ownership.UNIQUE, null);
            if (!leftRef.isEmpty()) {
                flow.heap = flow.heap.writeField(fresh, "$sam", leftRef, false, false, Set.of());
            }
            return EvalResult.of(fresh, castCap);
        }
        return EvalResult.of(
                ec.javaResolver.isDeeplyImmutable(dst) ? ValueRef.EMPTY : leftRef, castCap);
    }

    EvalResult evalDef(TypedExpr.LocalDecl def) {
        accum.stmtHasSideEffect = true;
        LoweringTargets.DefKind kind = def.defKind();
        if (kind == LoweringTargets.DefKind.REQUIRED) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult initEval = def.init() != null ? eval(def.init()) : EvalResult.EMPTY_CONST_SHARED;
        ValueRef init = initEval.ref();
        Capability initCap = initEval.cap();
        BindingId binding = def.binding();
        BindingInfo info = binding != null ? tree.bindingInfo(binding) : null;
        Type defType = info != null ? info.type() : def.type();
        if (kind == LoweringTargets.DefKind.MEMBER) {
            if (!flow.constructingSelf) {
                accum.hermetic = false;
            }
            String fieldName = def.name();
            if (def.declaredCapability() != null && def.init() != null) {
                checkTransfer(
                        init,
                        initCap,
                        def.declaredCapability(),
                        effectiveType(def.init()),
                        defType,
                        "field " + fieldName,
                        def);
            }
            TypeDescriptor tn = ownerTypeDecl != null ? ownerTypeDecl.typeDescriptor() : null;
            recordPrivateFieldWrite(tn, fieldName, init);
            boolean encapThis = tn != null && ec.isEncapsulatedPrivateField(tn, fieldName);
            if (init != null && !init.isEmpty()) {
                boolean rhsUniqueOrImm = isUnattachedUniqueOrImmutable(init, defType, def);
                if (!rhsUniqueOrImm
                        && init.sourceBinding() != null
                        && flow.heap.isOwnedShell(init)) {
                    flow.heap = flow.heap.demoteReachable(init.nodes(), Ownership.SHARED);
                }
                EffectEscapeRules.markStoredRef(
                        state, init, "field " + fieldName, def, false, true, !encapThis, this);
                flow.heap =
                        flow.heap.writeField(
                                ValueRef.THIS,
                                fieldName,
                                init,
                                rhsUniqueOrImm,
                                encapThis,
                                pinnedNodesAt(def));
            }
        } else if (binding != null && isOwnedScopeLocal(binding, info, kind)) {
            Capability boundCap;
            if (def.declaredCapability() != null) {
                boundCap = def.declaredCapability();
                if (def.init() != null) {
                    checkTransfer(
                            init,
                            initCap,
                            boundCap,
                            effectiveType(def.init()),
                            defType,
                            "local " + def.name(),
                            def);
                }
            } else {
                // Unannotated local: aliasing a named UNIQUE binding without move(...) demotes
                // both to SHARED (§4.7, §5.3 rule 11).
                if (init != null
                        && init.sourceBinding() != null
                        && !init.sourceBinding().equals(binding)
                        && initCap.isUnique()) {
                    Capability demoted =
                            initCap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED;
                    flow.setBindingCap(init.sourceBinding(), demoted);
                    boundCap = demoted;
                } else {
                    boundCap =
                            (isDeeplyImmutable(defType) && !initCap.isUnique())
                                    ? Capability.CONST_SHARED
                                    : initCap;
                }
            }
            if (def.declaredCapability() == null
                    && info != null
                    && info.isVar()
                    && info.isCaptured()) {
                Capability outerCap = ec.bindingCapabilities.get(binding);
                if (outerCap != null) {
                    boundCap = Capability.join(boundCap, outerCap);
                }
            }
            flow.env.put(binding, bindLocalRef(binding, init, defType, boundCap));
            flow.setBindingCap(binding, boundCap);
            ec.recordBindingCap(binding, boundCap);
        } else {
            InitEffectAnalyzer.evalOuterDef(this, def, init, binding, info, defType, kind);
        }
        return EvalResult.EMPTY_CONST_SHARED;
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

    EvalResult evalVarAssign(TypedExpr.Assign assign) {
        accum.stmtHasSideEffect = true;
        String compoundOp = assign.compoundOp();
        String assignedName = assign.name();
        BindingId decl = assign.binding();
        boolean prevNothrow = accum.nothrow;
        accum.nothrow = true;
        EvalResult rhsEval = eval(assign.rhs());
        MatchEffectAnalyzer.checkCaseVarAssign(this, decl, assignedName, assign);
        EvalResult assignedEval = rhsEval;
        BindingInfo info = decl != null ? tree.bindingInfo(decl) : null;
        if (compoundOp != null) {
            ValueRef lhsRef =
                    decl != null ? flow.env.getOrDefault(decl, ValueRef.EMPTY) : ValueRef.EMPTY;
            Capability lhsCap =
                    decl != null
                            ? (flow.bindingCap(decl) != null
                                    ? flow.bindingCap(decl)
                                    : ec.bindingCapabilities.get(decl))
                            : null;
            Type lhsType = info != null ? info.type() : assign.type();
            assignedEval =
                    checkCompoundAssignEffects(
                            compoundOp,
                            lhsType,
                            lhsRef,
                            lhsCap,
                            rhsEval,
                            assign,
                            null,
                            assign.rhs());
        }
        ValueRef assignedVal = assignedEval.ref();
        Capability rhsCap = assignedEval.cap();
        boolean rhsThrew = !accum.nothrow;
        accum.nothrow = prevNothrow && accum.nothrow;
        if (rhsThrew) {
            flow.recordActiveTryUnwinds();
        }
        Type rhsType = compoundOp != null ? assign.type() : effectiveType(assign.rhs());
        if (decl != null) {
            if (compoundOp != null) {
                ValueRef cur = flow.env.get(decl);
                if (cur != null && cur.moved()) {
                    reportOnce("Use of moved variable " + assignedName, assign);
                }
            }
            if (config.paramIndex().containsKey(decl)) {
                Type pType = info != null ? info.type() : assign.type();
                Capability pCap = flow.bindingCap(decl);
                if (pCap != null) {
                    checkTransfer(
                            assignedVal,
                            rhsCap,
                            pCap,
                            rhsType,
                            pType,
                            "parameter " + assignedName,
                            assign);
                }
                ValueRef merged = bindLocalRef(decl, assignedVal, pType, pCap);
                flow.env.put(decl, merged);
                return EvalResult.of(merged, rhsCap);
            }
            int declFn = info != null ? info.enclosingFunctionCallableId() : 0;
            if (isOwnedScopeLocal(decl, info)) {
                ParallelEffectAnalyzer.onLocalAssign(this, decl, assignedName);
                Type dType = info != null ? info.type() : assign.type();
                Capability curCap = flow.bindingCaps.get(decl);
                if (info != null && info.declaredType() != null && curCap != null) {
                    checkTransfer(
                            assignedVal,
                            rhsCap,
                            curCap,
                            rhsType,
                            dType,
                            "variable " + assignedName,
                            assign);
                } else {
                    Capability boundCap = curCap != null ? Capability.join(curCap, rhsCap) : rhsCap;
                    if (assignedVal != null
                            && assignedVal.sourceBinding() != null
                            && rhsCap.isUnique()) {
                        Capability demoted =
                                rhsCap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED;
                        flow.setBindingCap(assignedVal.sourceBinding(), demoted);
                        boundCap = curCap != null ? Capability.join(curCap, demoted) : demoted;
                    }
                    flow.setBindingCap(decl, boundCap);
                }
                Capability finalCap = flow.bindingCap(decl);
                ValueRef next = bindLocalRef(decl, assignedVal, dType, finalCap);
                flow.env.put(decl, next);
                return EvalResult.of(next, rhsCap);
            }
            if (declFn > 0
                    && frameChain.contains(declFn)
                    && !ec.escapedCapturedLocals.contains(decl)) {
                accum.frameWriteOwners.add(declFn);
                accum.markNonThreadsafe("writes mutable variable '" + assignedName + "'");
                Type dType = info != null ? info.type() : assign.type();
                InitEffectAnalyzer.checkOuterVarAssign(
                        this,
                        decl,
                        info,
                        assignedVal,
                        rhsCap,
                        rhsType,
                        dType,
                        assignedName,
                        assign);
                accum.recordAssignedOuterVar(
                        decl,
                        flow.heap,
                        assignedVal,
                        ec.javaResolver.isDeeplyImmutable(dType),
                        config.paramCount());
                recordFrameOuterVarAssign(declFn, assignedName, assignedVal, assign);
                return EvalResult.of(assignedVal, rhsCap);
            }
            if (isCapturedClassDef(decl)) {
                Type dType = info != null ? info.type() : assign.type();
                EffectEscapeRules.recordCapturedClassVarAssign(
                        state,
                        assignedVal,
                        rhsCap,
                        ec.bindingCapabilities.get(decl),
                        rhsType,
                        dType,
                        assignedName,
                        assign,
                        this);
                return EvalResult.of(assignedVal, rhsCap);
            }
            accum.hermetic = false;
            accum.markNonThreadsafe("writes mutable variable '" + assignedName + "'");
            Type dType = info != null ? info.type() : assign.type();
            InitEffectAnalyzer.checkOuterVarAssign(
                    this, decl, info, assignedVal, rhsCap, rhsType, dType, assignedName, assign);
            if (assignedVal != null
                    && assignedVal.sourceBinding() != null
                    && flow.heap.isOwnedShell(assignedVal)) {
                EffectEscapeRules.demoteToShared(state, assignedVal);
            }
            markStoredRef(assignedVal, "outer variable " + assignedName, assign);
            return EvalResult.of(assignedVal, rhsCap);
        }
        accum.hermetic = false;
        accum.markNonThreadsafe("writes mutable variable '" + assignedName + "'");
        return EvalResult.of(assignedVal, rhsCap);
    }

    private void recordFrameOuterVarAssign(
            int targetDeclFn, String assignedName, ValueRef value, Object atKey) {
        EffectEscapeRules.recordFrameOuterVarAssign(
                state,
                targetDeclFn,
                assignedName,
                value,
                atKey,
                this,
                ob -> ob instanceof BindingId b ? enclosingFunctionOfDecl(b) : 0);
    }

    EvalResult evalMemberAssign(
            TypedExpr assign,
            TypedExpr recv,
            String assignedName,
            String compoundOp,
            TypedExpr rhsExpr) {
        accum.stmtHasSideEffect = true;
        EvalResult recvEval = eval(recv);
        ValueRef recvRef = recvEval.ref();
        Capability recvCap = recvEval.cap();
        Type recvType = effectiveType(recv);
        Capability fieldCap =
                MemberReadEffectAnalyzer.resolveMemberFieldCapability(this, recvType, assignedName);
        EvalResult rhsEval;
        boolean rhsThrew;
        flow.pushOperand(recvRef);
        try {
            boolean prevNothrow = accum.nothrow;
            accum.nothrow = true;
            rhsEval = eval(rhsExpr);
            if (compoundOp != null) {
                Type lhsType = memberTypeForCompoundAssign(recvType, assignedName, assign);
                boolean encapThis =
                        InitEffectAnalyzer.isDirectThisExpr(recv)
                                && isEncapsulatedPrivateField(assignedName);
                ValueRef lhsRef =
                        ec.javaResolver.isDeeplyImmutable(lhsType)
                                ? ValueRef.EMPTY
                                : readFieldRef(recvRef, assignedName, encapThis);
                Capability lhsCap = Capability.adapt(recvCap, fieldCap);
                rhsEval =
                        checkCompoundAssignEffects(
                                compoundOp,
                                lhsType,
                                lhsRef,
                                lhsCap,
                                rhsEval,
                                assign,
                                recv,
                                rhsExpr);
            }
            rhsThrew = !accum.nothrow;
            accum.nothrow = prevNothrow && accum.nothrow;
        } finally {
            flow.popOperand();
        }
        ValueRef rhs = rhsEval.ref();
        Capability rhsCap = rhsEval.cap();
        if (rhsThrew) {
            flow.recordActiveTryUnwinds();
        }
        if (recvType == Type.ERROR
                || recvType == Type.ANY
                || Type.containsNull(recvType)
                || Type.isCoreScalar(recvType)
                || recvType instanceof Type.Function) {
            if (recvType != Type.ERROR) {
                MatchEffectAnalyzer.checkCaseFieldAssign(this, assignedName, assign);
            }
            return EvalResult.of(rhs, rhsCap);
        }
        Type rhsType = compoundOp != null ? assign.type() : effectiveType(rhsExpr);
        if (recvType instanceof Type.JavaClassValue
                || recvType instanceof Type.ClassValue
                || recvType instanceof Type.Module) {
            accum.hermetic = false;
            MemberReadEffectAnalyzer.checkStaticMemberAssign(
                    this, recvType, assignedName, rhs, rhsCap, rhsType, assign);
            if (rhs != null && rhs.sourceBinding() != null && flow.heap.isOwnedShell(rhs)) {
                EffectEscapeRules.demoteToShared(state, rhs);
            }
            markStoredRef(rhs, "static member " + assignedName, assign);
            return EvalResult.of(rhs, rhsCap);
        }
        boolean isDirectThis = InitEffectAnalyzer.isDirectThisExpr(recv);
        if (flow.constructingSelf && isDirectThis) {
            MatchEffectAnalyzer.checkCaseConstructingFieldAssign(this, recv, assignedName, assign);
            checkTransfer(
                    rhs,
                    rhsCap,
                    fieldCap,
                    rhsType,
                    assign.type(),
                    "field ." + assignedName,
                    assign);
            TypeDescriptor tn = ownerTypeDecl != null ? ownerTypeDecl.typeDescriptor() : null;
            recordPrivateFieldWrite(tn, assignedName, rhs);
            ValueRef stored =
                    InitEffectAnalyzer.recordConstructingFieldStore(
                            this, rhs, rhsType, assignedName, assign);
            return EvalResult.of(stored, rhsCap);
        }
        if (isDirectThis) {
            TypeDescriptor tn = ownerTypeDecl != null ? ownerTypeDecl.typeDescriptor() : null;
            recordPrivateFieldWrite(tn, assignedName, rhs);
        } else {
            for (Type m : Type.membersOf(recvType)) {
                if (m instanceof Type.Instance inst) {
                    ec.disqualifyPrivateField(inst.descriptor(), assignedName);
                }
            }
        }
        if (!recvCap.isMut()
                && !(flow.constructingSelf && isDirectThis)
                && assign.type() != Type.ERROR
                && !ec.host.hasTypeDiagnosticIn(assign.span())
                && !EffectEscapeRules.canInferMutMemberAssign(state, recvRef)) {
            reportOnce(
                    "Cannot assign to field ."
                            + assignedName
                            + " through "
                            + recvCap.display()
                            + " reference",
                    assign);
        } else {
            checkTransfer(
                    rhs,
                    rhsCap,
                    fieldCap,
                    rhsType,
                    assign.type(),
                    "field ." + assignedName,
                    assign);
        }
        boolean encapThis = isDirectThis && isEncapsulatedPrivateField(assignedName);
        boolean writesRef =
                !ec.javaResolver.isDeeplyImmutable(rhsType)
                        && !(encapThis && isUnattachedUniqueOrImmutable(rhs, rhsType, assign));
        recordTargetMutation(
                recvRef, recv, "field assignment ." + assignedName, assign, true, writesRef);
        markStoredIntoField(recvRef, rhs, rhsType, assignedName, encapThis, assign);
        return EvalResult.of(rhs, rhsCap);
    }

    private Type memberTypeForCompoundAssign(Type recvType, String fieldName, TypedExpr assign) {
        List<Type> memberTypes = new ArrayList<>();
        for (Type m : Type.membersOf(recvType)) {
            if (m instanceof Type.Instance inst) {
                TypeDescriptor.Member member = ec.host.findMember(inst.descriptor(), fieldName);
                if (member != null) {
                    memberTypes.add(ec.host.memberType(inst.descriptor(), member));
                }
            }
        }
        if (!memberTypes.isEmpty()) {
            return memberTypes.size() == 1 ? memberTypes.get(0) : Type.union(memberTypes);
        }
        return assign.type();
    }

    EvalResult checkCompoundAssignEffects(
            String op,
            Type lhsType,
            ValueRef lhsRef,
            Capability lhsCap,
            EvalResult rhsEval,
            TypedExpr assign,
            TypedExpr recv,
            TypedExpr rhsExpr) {
        return OperatorAndLoopEffectAnalyzer.checkCompoundAssignEffects(
                this, op, lhsType, lhsRef, lhsCap, rhsEval, assign, recv, rhsExpr);
    }

    EvalResult evalVarRef(TypedExpr.VarRef ref) {
        BindingId decl = ref.binding();
        int frame = DefinitionTdz.frame(ownerKind, ownerCallableId);
        if (DefinitionTdz.mayBeUndefinedAt(tree, frame, decl, ref.span())) {
            accum.nothrow = false;
            flow.recordActiveTryUnwinds();
        }
        if (decl != null) {
            Type declType = ref.type();
            boolean imm = ec.javaResolver.isDeeplyImmutable(declType);
            boolean narrowedImm =
                    declType != null && declType != Type.ERROR && declType != Type.NOTHING && imm;
            Capability boundCap = flow.bindingCap(decl);
            if (boundCap == null) {
                boundCap = ec.bindingCapabilities.get(decl);
            }
            Capability refCap;
            if (boundCap != null) {
                refCap = (narrowedImm && !boundCap.isUnique()) ? Capability.CONST_SHARED : boundCap;
            } else {
                refCap =
                        narrowedImm
                                ? Capability.CONST_SHARED
                                : (ref.name().equals("STDOUT") || ref.name().equals("STDERR")
                                        ? Capability.MUT_SHARED
                                        : Capability.CONST_SHARED);
            }
            if (config.paramIndex().containsKey(decl)) {
                int pIdx = config.paramIndex().get(decl);
                ValueRef val =
                        flow.env.getOrDefault(
                                decl, imm ? ValueRef.EMPTY : ValueRef.of(new NodeId.Param(pIdx)));
                if (val.moved()) {
                    reportOnce("Use of moved variable " + ref.name(), ref);
                }
                ValueRef out =
                        (!val.moved() && narrowedImm)
                                ? ValueRef.EMPTY
                                : val.withSourceBinding(decl);
                return EvalResult.of(out, refCap);
            }
            if (config.pseudoForwarded().containsKey(decl)) {
                int pIdx = config.pseudoForwarded().get(decl);
                flow.heap = flow.heap.seedParam(pIdx, false);
                return EvalResult.of(ValueRef.of(new NodeId.Param(pIdx)), refCap);
            }
            BindingInfo info = tree.bindingInfo(decl);
            int declFn = info != null ? info.enclosingFunctionCallableId() : 0;
            if (isOwnedScopeLocal(decl, info)) {
                ParallelEffectAnalyzer.onLocalRead(this, decl, info, declType, refCap, ref);
                ValueRef val = flow.env.get(decl);
                if (val == null) {
                    if (imm) {
                        return EvalResult.of(ValueRef.EMPTY, refCap);
                    }
                    flow.heap = flow.heap.ensureOuterBinding(decl);
                    return EvalResult.of(ValueRef.of(new NodeId.OuterBinding(decl)), refCap);
                }
                if (val.moved()) {
                    reportOnce("Use of moved variable " + ref.name(), ref);
                }
                ValueRef out =
                        (!val.moved() && narrowedImm)
                                ? ValueRef.EMPTY
                                : val.withSourceBinding(decl);
                return EvalResult.of(out, refCap);
            }
            if (declFn > 0
                    && frameChain.contains(declFn)
                    && !ec.escapedCapturedLocals.contains(decl)) {
                accum.frameReadOwners.add(declFn);
                ParallelEffectAnalyzer.onOuterRead(this, decl, info, declType, refCap, ref);
                if (imm) {
                    return EvalResult.of(ValueRef.EMPTY, refCap);
                }
                flow.heap = flow.heap.ensureOuterBinding(decl);
                return EvalResult.of(ValueRef.of(new NodeId.OuterBinding(decl)), refCap);
            }
            ParallelEffectAnalyzer.onOuterRead(this, decl, info, declType, refCap, ref);
            if (isCapturedClassDef(decl)) {
                accum.readsThis = true;
            } else if ((info != null && info.isReassigned())
                    || (!isImmutableOuterBinding(info, declType)
                            && !refCap.guaranteesDeepImmutability())) {
                accum.deterministic = false;
            }
            // A read before its definition may throw; a definition from an earlier session input
            // is always there, and its offsets are not comparable with this input's
            if (info != null
                    && info.inFile()
                    && isDefBindingKind(decl.kind())
                    && tree.boundCallableId(decl) <= 0
                    && info.span() != null
                    && info.span().hasOffsets()
                    && ref.span() != null
                    && ref.span().hasOffsets()
                    && info.span().startIndex() > ref.span().startIndex()) {
                accum.nothrow = false;
                flow.recordActiveTryUnwinds();
            }
            if (imm) {
                return EvalResult.of(ValueRef.EMPTY, refCap);
            }
            flow.heap = flow.heap.ensureOuterBinding(decl);
            return EvalResult.of(ValueRef.of(new NodeId.OuterBinding(decl)), refCap);
        }
        Type selType = ref.type();
        Capability refCap;
        if (ref.name().equals("STDOUT") || ref.name().equals("STDERR")) {
            refCap = Capability.MUT_SHARED;
        } else if (selType != null && ec.javaResolver.isDeeplyImmutable(selType)) {
            refCap = Capability.CONST_SHARED;
        } else if (ref.refKind() == TypedExpr.VarRefKind.BABBLE_AXIOM) {
            refCap =
                    ref.axiomCapability() != null
                            ? ref.axiomCapability()
                            : (selType instanceof Type.Function
                                    ? Capability.CONST_SHARED
                                    : Capability.MUT_SHARED);
        } else {
            refCap = Capability.CONST_SHARED;
        }
        if (selType == Type.ANY || selType == Type.NULLABLE_ANY || selType == Type.ERROR) {
            accum.deterministic = false;
            accum.nothrow = false;
            flow.recordActiveTryUnwinds();
            return EvalResult.of(ValueRef.EXTERNAL, refCap);
        }
        if (tree.typingFacts().exprCallChecks().containsKey(ref.nodeId())) {
            accum.nothrow = false;
            flow.recordActiveTryUnwinds();
        }
        if (ref.refKind() == TypedExpr.VarRefKind.BABBLE_AXIOM) {
            ValueRef axRef =
                    (ec.javaResolver.isDeeplyImmutable(selType)
                                    || refCap.guaranteesDeepImmutability())
                            ? ValueRef.EMPTY
                            : ValueRef.EXTERNAL;
            return EvalResult.of(axRef, refCap);
        }
        return EvalResult.of(ValueRef.EMPTY, refCap);
    }

    private static boolean isDefBindingKind(BindingId.BindingKind kind) {
        return kind == BindingId.BindingKind.LOCAL_DEF
                || kind == BindingId.BindingKind.LOCAL_VAR
                || kind == BindingId.BindingKind.GLOBAL_DEF
                || kind == BindingId.BindingKind.GLOBAL_VAR
                || kind == BindingId.BindingKind.FIELD
                || kind == BindingId.BindingKind.STATIC_FIELD;
    }

    EvalResult evalMemberRead(
            TypedExpr sel, TypedExpr recvExpr, String fieldName, String receiverText) {
        return MemberReadEffectAnalyzer.evalMemberRead(
                this, sel, recvExpr, fieldName, receiverText);
    }

    boolean readsMutableBabbleMember(Type recvType, String fieldName, boolean isFunctionType) {
        return MemberReadEffectAnalyzer.readsMutableBabbleMember(
                this, recvType, fieldName, isFunctionType);
    }

    boolean isImmutableOuterBinding(BindingInfo info, Type type) {
        if (info != null && info.isReassigned()) {
            return false;
        }
        return ec.javaResolver.isImmutableConstantValue(type);
    }

    EvalResult checkClosureCaptureEscape(TypedExpr.Lambda lam) {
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

    EvalResult evalIf(TypedExpr.If ctx) {
        evalIgnored(ctx.condition());
        EffectFlowState.FlowSnapshot snapshot = flow.snapshot();
        InitEffectAnalyzer.applyErasedNarrowCaps(this, ctx.condition());
        EvalResult thenRes = eval(ctx.thenBranch());
        ValueRef thenRef = thenRes.ref();
        Capability thenCap =
                EffectEscapeRules.adaptSamBranchCap(
                        thenRes.cap(), effectiveType(ctx.thenBranch()), ctx.type());
        boolean thenDead = InitEffectAnalyzer.endsWithReturn(ctx.thenBranch());
        EffectFlowState.FlowSnapshot afterThen = flow.snapshot();

        flow.restore(snapshot);
        InitEffectAnalyzer.applyErasedNarrowCapsNegated(this, ctx.condition());
        EvalResult elseRes =
                ctx.elseBranch() != null ? eval(ctx.elseBranch()) : EvalResult.EMPTY_CONST_SHARED;
        ValueRef elseRef = elseRes.ref();
        Capability elseCap =
                ctx.elseBranch() != null
                        ? EffectEscapeRules.adaptSamBranchCap(
                                elseRes.cap(), effectiveType(ctx.elseBranch()), ctx.type())
                        : Capability.CONST_SHARED;
        boolean elseDead =
                ctx.elseBranch() != null && InitEffectAnalyzer.endsWithReturn(ctx.elseBranch());
        EffectFlowState.FlowSnapshot afterElse = flow.snapshot();

        if (thenDead && !elseDead) {
            flow.restore(afterElse);
            return EvalResult.of(elseRef, elseCap);
        }
        if (elseDead && !thenDead) {
            flow.restore(afterThen);
            return EvalResult.of(thenRef, thenCap);
        }
        flow.restore(EffectFlowState.FlowSnapshot.join(afterThen, afterElse, false));
        Capability joined =
                EffectEscapeRules.joinBranchCap(
                        null, thenCap, effectiveType(ctx.thenBranch()), this);
        if (ctx.elseBranch() != null) {
            joined =
                    EffectEscapeRules.joinBranchCap(
                            joined, elseCap, effectiveType(ctx.elseBranch()), this);
        }
        return EvalResult.of(
                EffectEscapeRules.joinBranchValues(state, thenRef, elseRef),
                joined != null ? joined : Capability.CONST_SHARED);
    }

    EvalResult evalWhile(TypedExpr.While ctx) {
        accum.terminating = false;
        accum.stmtHasSideEffect = true;
        EffectFlowState.LoopBreakAcc breakAcc = new EffectFlowState.LoopBreakAcc();
        flow.loopBreaks.push(breakAcc);
        ValueRef[] bodyRef = {ValueRef.EMPTY};
        Capability[] bodyCap = {null};
        boolean outerNothrow = accum.nothrow;
        accum.nothrow = true;
        flow.loopDepth++;
        try {
            EffectFlowState.FlowSnapshot postLoop =
                    flow.structured.runLoopFixpoint(
                            ctx.loopId(),
                            flow.snapshot(),
                            null,
                            cur -> {
                                flow.restore(cur);
                                evalIgnored(ctx.condition());
                                Map<Object, Capability> savedNarrowCaps = flow.snapshotNarrowCaps();
                                InitEffectAnalyzer.applyErasedNarrowCaps(this, ctx.condition());
                                EvalResult bodyRes;
                                try {
                                    bodyRes = eval(ctx.body());
                                } finally {
                                    flow.restoreNarrowCaps(savedNarrowCaps);
                                }
                                bodyRef[0] = bodyRes.ref();
                                bodyCap[0] =
                                        EffectEscapeRules.joinBranchCap(
                                                bodyCap[0],
                                                bodyRes.cap(),
                                                effectiveType(ctx.body()),
                                                this);
                                return flow.snapshot();
                            });
            flow.restore(postLoop);
        } finally {
            flow.loopDepth--;
            flow.loopBreaks.pop();
            ec.loopNothrow.put(ctx.nodeId(), accum.nothrow);
            accum.nothrow = outerNothrow && accum.nothrow;
        }
        Capability finalCap = bodyCap[0];
        if (breakAcc.cap != null) {
            finalCap = finalCap == null ? breakAcc.cap : Capability.join(finalCap, breakAcc.cap);
        }
        ValueRef finalRef =
                breakAcc.ref != null
                        ? EffectEscapeRules.joinBranchValues(state, bodyRef[0], breakAcc.ref)
                        : bodyRef[0];
        return EvalResult.of(finalRef, finalCap != null ? finalCap : Capability.CONST_SHARED);
    }

    EvalResult evalBooleanOp(TypedExpr.BooleanOp ctx) {
        evalIgnored(ctx.left());
        EffectFlowState.FlowSnapshot before = flow.snapshot();
        if (ctx.isAnd()) {
            InitEffectAnalyzer.applyErasedNarrowCaps(this, ctx.left());
        } else {
            InitEffectAnalyzer.applyErasedNarrowCapsNegated(this, ctx.left());
        }
        evalIgnored(ctx.right());
        flow.restore(EffectFlowState.FlowSnapshot.join(before, flow.snapshot(), false));
        return EvalResult.EMPTY_CONST_SHARED;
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
