package org.babblelang.analysis.effects;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.SymbolicEffectSummary;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.ThrowSite.ThrowReason;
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

/**
 * AST-free, reflection-free intra-procedural effect body analyzer on {@link TypedProgramTree} and
 * {@link AliasHeap} ({@code BIP053-I1}, {@code BIP053-I2}).
 *
 * <p>Isolates flow state in {@link EffectFlowState} and ownership/escape transitions in {@link
 * EffectEscapeRules}, delegating calls to {@link CallTargetResolver}, loops/operators to {@link
 * OperatorAndLoopEffectAnalyzer}, local and field assignments to {@link AssignEffectAnalyzer},
 * try/catch to {@link TryEffectAnalyzer}, match to {@link MatchEffectAnalyzer}, and
 * closures/constructors/inits to {@link InitEffectAnalyzer}.
 */
final class CoreEffectAnalyzer implements EffectDiagnosticPort {

    enum OwnerKind {
        FUNCTION,
        PRIMARY_CTOR,
        SECONDARY_CTOR,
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

    /** Node ids of the Java exceptions that a {@code throw} constructs, and of their causes. */
    final Set<Integer> thrownJavaConstructors = new HashSet<>();

    final Deque<MatchEffectAnalyzer.CasePureFrame> casePureStack = new ArrayDeque<>();
    final Map<TypedExpr, NothrowGuardAnalysis.MatchArmGuardInfo> matchArmGuards =
            new IdentityHashMap<>();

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
                (ownerKind == OwnerKind.PRIMARY_CTOR || ownerKind == OwnerKind.SECONDARY_CTOR)
                        ? Capability.MUT_BORROWED
                        : this.declaredPrefix.receiverCapability();

        if (this.ownerHasThis) {
            flow.heap = flow.heap.seedThis();
            if (this.thisCap.guaranteesDeepImmutability()) {
                flow.heap = flow.heap.markFrozen(Set.of(NodeId.This.INSTANCE), Set.of());
            }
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
                if (pCap.guaranteesDeepImmutability()) {
                    flow.heap = flow.heap.markFrozen(Set.of(new NodeId.Param(i)), Set.of());
                }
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
            case TOP_LEVEL ->
                    Liveness.analyzeTopLevel(
                            tree,
                            id -> ModuleDefCaptures.ofCallable(tree, id),
                            id -> ModuleDefCaptures.ofType(tree, id));
            case PRIMARY_CTOR ->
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
            reportOnce(message, siteKey, sp, List::of);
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
        if (!(unwrapped instanceof InstanceType inst) || !inst.descriptor().isInterface()) {
            return false;
        }
        if (inst.descriptor().members.isEmpty()) {
            return false;
        }
        for (TypeDescriptor.Member m : inst.descriptor().members.values()) {
            Type mt = ec.host.memberType(inst.descriptor(), m);
            if (mt instanceof FunctionType tf) {
                if (!ec.javaResolver.isDeeplyImmutable(tf.result())) {
                    return false;
                }
            } else if (mt instanceof Type.Overloaded ov) {
                for (FunctionType alt : ov.alternatives()) {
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
    public boolean isScopedConstBorrowedOuter(Object binding) {
        if (ownerCallableId <= 0
                || !ec.scopedParallelCallbacks.contains(ownerCallableId)
                || !(binding instanceof BindingId decl)) {
            return false;
        }
        BindingInfo info = tree.bindingInfo(decl);
        if (info == null) {
            return false;
        }
        Capability boundCap = flow.bindingCap(decl);
        if (boundCap == null) {
            boundCap = ec.bindingCapabilities.get(decl);
        }
        if (boundCap != null && boundCap.guaranteesDeepImmutability() && !info.isReassigned()) {
            return true;
        }
        return ParallelEffectAnalyzer.canScopedConstBorrowOuter(
                this, decl, info, info.type(), boundCap);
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

    EvalResult recordCap(TypedExpr expr, EvalResult raw) {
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
    public void checkNoLiveTensorBorrow(ValueRef target, String reason, Object siteKey) {
        if (flow.tensorLoanedNodes.isEmpty()
                || target == null
                || target.moved()
                || target.nodes().isEmpty()) {
            return;
        }
        for (Object b : liveBindingsAt(siteKey)) {
            Capability cap = flow.bindingCap(b);
            if (cap != Capability.CONST_BORROWED) {
                continue;
            }
            if (!(b instanceof BindingId bid)) {
                continue;
            }
            BindingInfo bi = tree.bindingInfo(bid);
            if (bi == null
                    || bi.type() == null
                    || !Type.anyMatch(bi.type(), Type.Tensor.class::isInstance)) {
                continue;
            }
            ValueRef bRef = flow.env.get(b);
            if (flow.overlapsTensorLoan(bRef, target)) {
                reportOnce(
                        "Cannot mutate buffer ("
                                + reason
                                + ") while borrowed as immutable tensor '"
                                + bindingDisplayName(b)
                                + "'",
                        siteKey);
                return;
            }
        }
        var opIt = flow.inFlightOperands.iterator();
        var flagIt = flow.inFlightTensorFlags.iterator();
        while (opIt.hasNext() && flagIt.hasNext()) {
            ValueRef opRef = opIt.next();
            boolean isLoan = flagIt.next();
            if (isLoan && flow.overlapsTensorLoan(opRef, target)) {
                reportOnce(
                        "Cannot mutate buffer ("
                                + reason
                                + ") while borrowed by an in-flight tensor operand",
                        siteKey);
                return;
            }
        }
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
        recordTargetMutation(target, targetExpr, reason, siteKey, shallow, writesRef, false);
    }

    void recordTargetMutation(
            ValueRef target,
            TypedExpr targetExpr,
            String reason,
            Object siteKey,
            boolean shallow,
            boolean writesRef,
            boolean skipThisFootprint) {
        Type targetType = targetExpr != null ? effectiveType(targetExpr) : null;
        boolean isErr = targetType == Type.ERROR;
        EffectEscapeRules.recordTargetMutation(
                state,
                target,
                isErr,
                reason,
                siteKey,
                shallow,
                writesRef,
                targetType,
                skipThisFootprint,
                this);
    }

    void markStoredIntoField(
            ValueRef target,
            ValueRef value,
            Capability valueCap,
            Type valueType,
            String fieldName,
            boolean encapsulatedThisField,
            Object siteKey) {
        EffectEscapeRules.markStoredIntoField(
                state,
                target,
                value,
                valueCap,
                valueType,
                fieldName,
                encapsulatedThisField,
                siteKey,
                this);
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

    record TransferTarget(Capability cap, Type expectedType, String desc, Object siteKey) {
        TransferTarget at(Object site) {
            return new TransferTarget(cap, expectedType, desc, site);
        }
    }

    EvalResult evalForTransfer(
            TypedExpr expr, Capability expectedCap, Type expectedType, String desc, Object site) {
        if (expr == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (expectedCap == null) {
            return eval(expr);
        }
        return evalForTransfer(expr, new TransferTarget(expectedCap, expectedType, desc, site));
    }

    EvalResult evalForTransfer(TypedExpr expr, TransferTarget target) {
        return ControlFlowEffectAnalyzer.evalForTransfer(this, expr, target);
    }

    void recordReturnRef(
            ValueRef value,
            Capability valueCap,
            TypedExpr valueExpr,
            boolean isExplicitReturn,
            Object siteKey) {
        recordReturnRef(value, valueCap, valueExpr, isExplicitReturn, siteKey, false);
    }

    void recordReturnRef(
            ValueRef value,
            Capability valueCap,
            TypedExpr valueExpr,
            boolean isExplicitReturn,
            Object siteKey,
            boolean transferChecked) {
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
                if (!transferChecked) {
                    checkTransfer(
                            value, valueCap, declaredRet, valType, retType, "return", siteKey);
                }
            } else {
                Capability returnCap =
                        EffectEscapeRules.joinedViewCap(valueCap, valType, retType, this);
                inferredReturnCap =
                        inferredReturnCap == null
                                ? returnCap
                                : Capability.join(inferredReturnCap, returnCap);
            }
        }
    }

    ValueRef readFieldRef(ValueRef base, String fieldName, boolean encapThis) {
        AliasHeapModel.ReadResult rr = flow.heap.readField(base, fieldName, encapThis);
        flow.heap = rr.heap();
        return rr.value();
    }

    void applyEffects(EffectSet callee) {
        accum.applyEffects(callee);
    }

    void applyCallableSummaryEffects(CallableSummary summary) {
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
            CallableSummary residual, EffectSet[] defaultCbEffects) {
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
        reportOnce(msg, siteKey, spanOf(siteKey), List::of);
    }

    void reportOnce(String msg, Object siteKey, Supplier<List<String>> notes) {
        reportOnce(msg, siteKey, spanOf(siteKey), notes);
    }

    void reportOnce(String msg, SourceSpan at) {
        reportOnce(msg, null, at, List::of);
    }

    private void reportOnce(
            String msg, Object siteKey, SourceSpan at, Supplier<List<String>> notes) {
        if (!shouldEmitDiagnostic(at)) {
            return;
        }
        String key = at.line() + ":" + (at.column() - 1) + ":" + msg;
        if (reportedMessages.add(key)) {
            String help =
                    siteKey instanceof TypedExpr site
                            ? CapabilityHints.helpFor(this, msg, site)
                            : null;
            ec.host.effectDiagnostic(msg, at, null, notes.get(), help);
        }
    }

    void warnOnce(String msg, Object siteKey) {
        SourceSpan at = spanOf(siteKey);
        if (!shouldEmitDiagnostic(at)) {
            return;
        }
        String key = "W:" + at.line() + ":" + (at.column() - 1) + ":" + msg;
        if (reportedMessages.add(key)) {
            ec.host.effectWarning(msg, at);
        }
    }

    private boolean shouldEmitDiagnostic(SourceSpan at) {
        return config.emitDiagnostics() && at != null && at.hasLocation();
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
        return ControlFlowEffectAnalyzer.evalBlockExpr(this, expr, discardLast);
    }

    EvalResult evalStatements(List<TypedExpr> stmts, boolean discardLast) {
        return ControlFlowEffectAnalyzer.evalStatements(this, stmts, discardLast);
    }

    void evalIgnored(TypedExpr expr) {
        ControlFlowEffectAnalyzer.evalIgnored(this, expr);
    }

    void evalDiscarded(TypedExpr stmt) {
        ControlFlowEffectAnalyzer.evalDiscarded(this, stmt);
    }

    boolean hasPriorDiagnostic(TypedExpr stmt) {
        return ControlFlowEffectAnalyzer.hasPriorDiagnostic(this, stmt);
    }

    void evalClassBody(List<TypedExpr> bodyStatements) {
        ControlFlowEffectAnalyzer.evalClassBody(this, bodyStatements);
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
        NothrowGuardAnalysis.applyPendingMatchArmGuard(this, expr);
        try {
            return recordCap(expr, evalImpl(expr));
        } finally {
            currentExprNodeId = prevNodeId;
        }
    }

    EvalResult evalMatchWithGuards(TypedExpr.Match m, TransferTarget target) {
        NothrowGuardAnalysis.prepareMatchArmGuards(this, m);
        boolean prevNothrow = accum.nothrow;
        int serialBefore = accum.throwEventSerial;
        accum.nothrow = true;
        try {
            return MatchEffectAnalyzer.evalMatch(this, m, target);
        } finally {
            boolean matchNothrow = accum.nothrow;
            accum.nothrow = prevNothrow && matchNothrow;
            if (!matchNothrow && accum.throwEventSerial == serialBefore) {
                accum.recordThrowSite(new ThrowSite(m.span(), ThrowReason.OTHER, "match"));
            }
            NothrowGuardAnalysis.cleanupMatchArmGuards(this, m);
        }
    }

    private EvalResult evalTrackedCallOrMember(TypedExpr expr) {
        boolean prevNothrow = accum.nothrow;
        boolean prevHermetic = accum.hermetic;
        int serialBefore = accum.throwEventSerial;
        accum.nothrow = true;
        accum.hermetic = true;
        EvalResult res =
                switch (expr) {
                    case TypedExpr.FieldRead fr ->
                            evalMemberRead(
                                    fr,
                                    fr.receiver(),
                                    fr.fieldName(),
                                    tree.textOf(fr.receiverSpan()));
                    case TypedExpr.JavaFieldRead jfr ->
                            evalMemberRead(
                                    jfr,
                                    jfr.receiver(),
                                    jfr.fieldName(),
                                    tree.textOf(jfr.receiverSpan()));
                    case TypedExpr.BoundMethod bm ->
                            evalMemberRead(
                                    bm,
                                    bm.receiver(),
                                    bm.methodName(),
                                    tree.textOf(bm.receiverSpan()));
                    case TypedExpr.In inExpr -> MatchEffectAnalyzer.evalIn(this, inExpr);
                    default -> evalCallOrAutograd(expr);
                };
        boolean thisNothrow = accum.nothrow;
        boolean thisHermetic = accum.hermetic;
        accum.nothrow = prevNothrow && thisNothrow;
        accum.hermetic = prevHermetic && thisHermetic;
        if (!thisNothrow && accum.throwEventSerial == serialBefore) {
            if (expr instanceof TypedExpr.In) {
                accum.recordThrowSite(new ThrowSite(expr.span(), ThrowReason.OTHER, "in"));
            } else {
                boolean opaqueCb =
                        expr instanceof TypedExpr.InvokeValue iv
                                && isOpaqueCallbackCallee(iv.calleeExpr());
                accum.recordThrowSite(
                        NothrowGuardAnalysis.fallbackCallThrowSite(this, expr, opaqueCb));
            }
        }
        if (expr instanceof TypedExpr.CallBabble cb) {
            invalidateContainersAfterCall(null, cb.args(), thisHermetic);
        } else if (expr instanceof TypedExpr.CallMethod cm) {
            invalidateContainersAfterCall(cm.receiver(), cm.args(), thisHermetic);
        } else if (expr instanceof TypedExpr.CallSuper cs) {
            invalidateContainersAfterCall(null, cs.args(), thisHermetic);
        } else if (expr instanceof TypedExpr.InvokeValue iv) {
            TypedExpr recv =
                    iv.calleeExpr() instanceof TypedExpr.BoundMethod bm
                            ? bm.receiver()
                            : (iv.calleeExpr() instanceof TypedExpr.FieldRead fr
                                    ? fr.receiver()
                                    : null);
            invalidateContainersAfterCall(recv, iv.args(), thisHermetic);
        } else if (expr instanceof TypedExpr.NewBabble nb) {
            invalidateContainersAfterCall(null, nb.args(), thisHermetic);
        }
        return res;
    }

    private boolean isOpaqueCallbackCallee(TypedExpr calleeExpr) {
        if (!(effectiveType(calleeExpr) instanceof FunctionType)) {
            return false;
        }
        TypedExpr unwrapped = CallTargetResolver.unwrapParensAndTypeApply(calleeExpr);
        return switch (unwrapped) {
            case TypedExpr.FieldRead fr -> {
                Type rt = Type.withoutNull(effectiveType(fr.receiver()));
                yield !(rt instanceof Type.Module || rt instanceof Type.ClassValue);
            }
            case TypedExpr.BoundMethod ignored -> false;
            case TypedExpr.Lambda ignored -> false;
            case TypedExpr.OverloadLiteral ignored -> false;
            case TypedExpr.RecurseRef ignored -> false;
            case TypedExpr.VarRef vr -> {
                if (vr.refKind() == TypedExpr.VarRefKind.BABBLE_AXIOM || vr.binding() == null) {
                    yield false;
                }
                yield tree.boundCallableId(vr.binding()) <= 0;
            }
            default -> true;
        };
    }

    private EvalResult evalCallJavaExpr(TypedExpr.CallJava cj) {
        boolean stringCharAt =
                cj.receiver() != null
                        && cj.member() != null
                        && "charAt".equals(cj.member().name())
                        && !cj.safeNull()
                        && cj.checkedType() == null
                        && cj.args().size() == 1
                        && !cj.args().get(0).isSpread()
                        && cj.args().get(0).checkedType() == null
                        && Type.withoutNull(effectiveType(cj.receiver())) == Type.STRING;
        boolean prevNothrow = accum.nothrow;
        boolean prevJavaErr = accum.throwsJavaError;
        boolean prevHermetic = accum.hermetic;
        int serialBefore = accum.throwEventSerial;
        accum.nothrow = true;
        accum.throwsJavaError = false;
        accum.hermetic = true;
        EvalResult res = calls.evalCall(cj);
        boolean callNothrow = accum.nothrow;
        boolean callJavaErr = accum.throwsJavaError;
        boolean callHermetic = accum.hermetic;
        accum.hermetic = prevHermetic && callHermetic;
        boolean indexSafeCall =
                stringCharAt
                        && NothrowGuardAnalysis.isProvenInBounds(
                                this, cj.receiver(), cj.args().get(0).expr());
        if (indexSafeCall && accum.throwEventSerial == serialBefore) {
            accum.nothrow = prevNothrow;
            accum.throwsJavaError = prevJavaErr;
        } else {
            accum.nothrow = prevNothrow && callNothrow;
            accum.throwsJavaError = prevJavaErr || callJavaErr;
            if (!callNothrow && accum.throwEventSerial == serialBefore) {
                if (stringCharAt) {
                    accum.recordThrowSite(
                            new ThrowSite(
                                    cj.span(),
                                    ThrowReason.BOUNDS_CHECK,
                                    NothrowGuardAnalysis.memberDetail(
                                            this, cj.receiver(), "charAt")));
                } else {
                    accum.recordThrowSite(
                            NothrowGuardAnalysis.fallbackCallThrowSite(this, cj, false));
                }
            }
        }
        if (!stringCharAt) {
            invalidateContainersAfterCall(cj.receiver(), cj.args(), callHermetic);
        }
        return res;
    }

    private void invalidateContainersAfterCall(
            TypedExpr recvExpr, List<TypedExpr.CallArg> args, boolean callHermetic) {
        if (flow.nonEmptyContainers.isEmpty()
                && flow.inBoundsOf.isEmpty()
                && flow.upperBoundOf.isEmpty()) {
            return;
        }
        if (!callHermetic) {
            NothrowGuardAnalysis.onExternalOrUnknownMutation(this);
            return;
        }
        if (recvExpr != null) {
            Type rt = Type.withoutNull(effectiveType(recvExpr));
            Capability rc = capOf(recvExpr);
            if (rc != null
                    && rc.isMut()
                    && !ec.javaResolver.isDeeplyImmutable(rt)
                    && !(rt instanceof Type.Array || rt instanceof Type.Slice)) {
                ValueRef rRef =
                        recvExpr instanceof TypedExpr.VarRef vr && vr.binding() != null
                                ? flow.env.getOrDefault(vr.binding(), ValueRef.EMPTY)
                                : ValueRef.EMPTY;
                NothrowGuardAnalysis.onListMutated(this, rRef, recvExpr);
            }
        }
        if (args != null) {
            for (TypedExpr.CallArg arg : args) {
                TypedExpr ae = arg.expr();
                if (ae == null) {
                    continue;
                }
                Type at = effectiveType(ae);
                Capability ac = capOf(ae);
                if (ac != null
                        && ac.isMut()
                        && !ec.javaResolver.isDeeplyImmutable(at)
                        && !(Type.withoutNull(at) instanceof Type.Array
                                || Type.withoutNull(at) instanceof Type.Slice)) {
                    ValueRef ref =
                            ae instanceof TypedExpr.VarRef vr && vr.binding() != null
                                    ? flow.env.getOrDefault(vr.binding(), ValueRef.EMPTY)
                                    : ValueRef.EMPTY;
                    NothrowGuardAnalysis.onListMutated(this, ref, ae);
                }
            }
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
                Capability effThisCap =
                        ParallelEffectAnalyzer.canScopedConstBorrowThis(this, thisType)
                                ? Capability.CONST_BORROWED
                                : thisCap;
                flow.heap = flow.heap.seedThis();
                yield EvalResult.of(ValueRef.THIS, effThisCap);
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
            case TypedExpr.TypeDeclExpr tdExpr ->
                    ControlFlowEffectAnalyzer.evalTypeDeclExpr(this, tdExpr);
            case TypedExpr.LocalDecl def -> evalDef(def);
            case TypedExpr.Assign assign -> AssignEffectAnalyzer.evalVarAssign(this, assign);
            case TypedExpr.FieldWrite fw ->
                    AssignEffectAnalyzer.evalMemberAssign(
                            this, fw, fw.receiver(), fw.fieldName(), fw.compoundOp(), fw.rhs());
            case TypedExpr.IndexWrite iw -> AssignEffectAnalyzer.evalIndexWrite(this, iw);
            case TypedExpr.JavaFieldWrite jfw ->
                    AssignEffectAnalyzer.evalMemberAssign(
                            this,
                            jfw,
                            jfw.receiver(),
                            jfw.fieldName(),
                            jfw.compoundOp(),
                            jfw.rhs());
            case TypedExpr.VarRef ref -> evalVarRef(ref);
            case TypedExpr.FieldRead fr -> evalTrackedCallOrMember(fr);
            case TypedExpr.JavaFieldRead jfr -> evalTrackedCallOrMember(jfr);
            case TypedExpr.BabbleEnumConstRef er -> {
                if (er.receiver() != null) {
                    evalIgnored(er.receiver());
                }
                yield EvalResult.EMPTY_CONST_SHARED;
            }
            case TypedExpr.BoundMethod bm -> evalTrackedCallOrMember(bm);
            case TypedExpr.CallBabble cb -> evalTrackedCallOrMember(cb);
            case TypedExpr.CallMethod cm -> evalTrackedCallOrMember(cm);
            case TypedExpr.CallJava cj -> evalCallJavaExpr(cj);
            case TypedExpr.CallCollection cc -> evalTrackedCallOrMember(cc);
            case TypedExpr.CallSuper cs -> evalTrackedCallOrMember(cs);
            case TypedExpr.InvokeValue iv -> evalTrackedCallOrMember(iv);
            case TypedExpr.NewBabble nb -> evalTrackedCallOrMember(nb);
            case TypedExpr.ArrayNew an -> evalTrackedCallOrMember(an);
            case TypedExpr.CollectionNew cn -> evalTrackedCallOrMember(cn);
            case TypedExpr.TensorOp to -> TensorEffectAnalyzer.evalTensorOp(ec, this, to);
            case TypedExpr.SeqOp so -> SeqEffectAnalyzer.evalSeqOp(ec, this, so);
            case TypedExpr.FlagSetOp fs -> {
                if (fs.receiver() != null) {
                    eval(fs.receiver());
                }
                for (TypedExpr.CallArg arg : fs.args()) {
                    eval(arg.expr());
                }
                yield EvalResult.EMPTY_CONST_SHARED;
            }
            case TypedExpr.If ifExpr -> evalIf(ifExpr);
            case TypedExpr.NullCoalesce nc -> evalNullCoalesce(nc);
            case TypedExpr.Match matchExpr -> evalMatchWithGuards(matchExpr, null);
            case TypedExpr.While whileExpr ->
                    OperatorAndLoopEffectAnalyzer.evalWhile(this, whileExpr);
            case TypedExpr.For forExpr -> OperatorAndLoopEffectAnalyzer.evalFor(this, forExpr);
            case TypedExpr.Try tryExpr -> TryEffectAnalyzer.evalTry(this, tryExpr);
            case TypedExpr.Parallel par -> ParallelEffectAnalyzer.evalParallel(this, par);
            case TypedExpr.BooleanOp boolOp -> evalBooleanOp(boolOp);
            case TypedExpr.UnaryOp un -> ControlFlowEffectAnalyzer.evalUnaryOp(this, un);
            case TypedExpr.BinaryOp bin -> OperatorAndLoopEffectAnalyzer.evalBinaryOp(this, bin);
            case TypedExpr.RangeExpr range -> OperatorAndLoopEffectAnalyzer.evalRange(this, range);
            case TypedExpr.TypeTest tt -> {
                evalIgnored(tt.expr());
                yield EvalResult.EMPTY_CONST_SHARED;
            }
            case TypedExpr.In inExpr -> evalTrackedCallOrMember(inExpr);
            case TypedExpr.NonNullAssert nna -> {
                EvalResult inner = eval(nna.expr());
                if (nna.expectedDescriptor() != null) {
                    accum.markMayThrow(new ThrowSite(nna.span(), ThrowReason.NON_NULL_ASSERT, ""));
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
            case TypedExpr.TypeCast cast -> ControlFlowEffectAnalyzer.evalTypeCast(this, cast);
            case TypedExpr.Return ret -> {
                accum.stmtHasSideEffect = true;
                MatchEffectAnalyzer.checkCaseControlFlow(this, ret, "return");
                Capability declaredRet =
                        ownerCallable != null ? ownerCallable.declaredReturnCapability() : null;
                Type retType =
                        ownerCallable != null && ownerCallable.signature() != null
                                ? ownerCallable.signature().result()
                                : Type.ANY;
                boolean pushed = declaredRet != null && ret.value() != null;
                EvalResult retRes =
                        ret.value() == null
                                ? EvalResult.EMPTY_CONST_SHARED
                                : (pushed
                                        ? evalForTransfer(
                                                ret.value(), declaredRet, retType, "return", ret)
                                        : eval(ret.value()));
                recordReturnRef(retRes.ref(), retRes.cap(), ret.value(), true, ret, pushed);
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
                                        acc.cap,
                                        brkRes.cap(),
                                        effectiveType(brk.value()),
                                        null,
                                        this);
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

    EvalResult evalDef(TypedExpr.LocalDecl def) {
        accum.stmtHasSideEffect = true;
        LoweringTargets.DefKind kind = def.defKind();
        if (kind == LoweringTargets.DefKind.REQUIRED) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        BindingId binding = def.binding();
        BindingInfo info = binding != null ? tree.bindingInfo(binding) : null;
        Type defType = info != null ? info.type() : def.type();
        boolean pushMemberTransfer =
                kind == LoweringTargets.DefKind.MEMBER
                        && def.declaredCapability() != null
                        && def.init() != null;
        boolean pushLocalTransfer =
                kind != LoweringTargets.DefKind.MEMBER
                        && binding != null
                        && isOwnedScopeLocal(binding, info, kind)
                        && def.declaredCapability() != null
                        && def.init() != null;
        EvalResult initEval =
                def.init() == null
                        ? EvalResult.EMPTY_CONST_SHARED
                        : (pushMemberTransfer
                                ? evalForTransfer(
                                        def.init(),
                                        def.declaredCapability(),
                                        defType,
                                        "field " + def.name(),
                                        def)
                                : pushLocalTransfer
                                        ? evalForTransfer(
                                                def.init(),
                                                def.declaredCapability(),
                                                defType,
                                                "local " + def.name(),
                                                def)
                                        : eval(def.init()));
        ValueRef init = initEval.ref();
        Capability initCap = initEval.cap();
        if (kind == LoweringTargets.DefKind.MEMBER) {
            if (!flow.constructingSelf) {
                accum.hermetic = false;
            }
            String fieldName = def.name();
            TypeDescriptor tn = ownerTypeDecl != null ? ownerTypeDecl.typeDescriptor() : null;
            if (pushMemberTransfer && def.declaredCapability().isUnique()) {
                OwnedFieldEffects.checkUnnamed(this, init, initCap, fieldName, def);
            }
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
            if (info != null && !info.isReassigned() && def.init() != null) {
                Class<?> exactCls = JavaCallLowering.exactJavaClassOf(ec, this, def.init(), init);
                if (exactCls != null) {
                    ec.exactBindingJavaClasses.put(binding, exactCls);
                }
            }
            if (info.isFileScope()) {
                ec.recordDefinedCap(binding, boundCap);
            }
            if (def.init() != null) {
                NothrowGuardAnalysis.onVarAssigned(this, binding, info, def.init());
            }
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

    EvalResult evalVarRef(TypedExpr.VarRef ref) {
        BindingId decl = ref.binding();
        int frame = DefinitionTdz.frame(ownerKind, ownerCallableId);
        if (DefinitionTdz.mayBeUndefinedAt(tree, frame, decl, ref.span())) {
            accum.markMayThrow(
                    new ThrowSite(
                            ref.span(),
                            ThrowReason.OTHER,
                            "variable '" + ref.name() + "' before initialization"));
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
                Capability effCap =
                        ParallelEffectAnalyzer.canScopedConstBorrowOuter(
                                        this, decl, info, declType, refCap)
                                ? Capability.CONST_BORROWED
                                : refCap;
                ParallelEffectAnalyzer.onOuterRead(this, decl, info, declType, effCap, ref);
                if (imm) {
                    return EvalResult.of(ValueRef.EMPTY, effCap);
                }
                flow.heap = flow.heap.ensureOuterBinding(decl);
                return EvalResult.of(ValueRef.of(new NodeId.OuterBinding(decl)), effCap);
            }
            boolean scopedOuter =
                    ParallelEffectAnalyzer.canScopedConstBorrowOuter(
                            this, decl, info, declType, refCap);
            Capability effOuterCap = scopedOuter ? Capability.CONST_BORROWED : refCap;
            ParallelEffectAnalyzer.onOuterRead(this, decl, info, declType, effOuterCap, ref);
            if (isCapturedClassDef(decl)) {
                accum.readsThis = true;
            } else if ((info != null && info.isReassigned())
                    || (!isImmutableOuterBinding(info, declType)
                            && !effOuterCap.guaranteesDeepImmutability()
                            && !scopedOuter)) {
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
                accum.markMayThrow(
                        new ThrowSite(
                                ref.span(),
                                ThrowReason.OTHER,
                                "variable '" + ref.name() + "' before initialization"));
                flow.recordActiveTryUnwinds();
            }
            if (imm) {
                return EvalResult.of(ValueRef.EMPTY, effOuterCap);
            }
            flow.heap = flow.heap.ensureOuterBinding(decl);
            return EvalResult.of(ValueRef.of(new NodeId.OuterBinding(decl)), effOuterCap);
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
                            : (selType instanceof FunctionType
                                    ? Capability.CONST_SHARED
                                    : Capability.MUT_SHARED);
        } else {
            refCap = Capability.CONST_SHARED;
        }
        if (selType == Type.ERROR) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (selType == Type.ANY || selType == Type.NULLABLE_ANY) {
            accum.deterministic = false;
            accum.markMayThrow(new ThrowSite(ref.span(), ThrowReason.OTHER, "untyped expression"));
            flow.recordActiveTryUnwinds();
            return EvalResult.of(ValueRef.EXTERNAL, refCap);
        }
        if (ref.checkedType() != null) {
            accum.markMayThrow(new ThrowSite(ref.span(), ThrowReason.CAST, ""));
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
        return ControlFlowEffectAnalyzer.evalIf(this, ctx, null);
    }

    EvalResult evalIf(TypedExpr.If ctx, TransferTarget target) {
        return ControlFlowEffectAnalyzer.evalIf(this, ctx, target);
    }

    EvalResult evalNullCoalesce(TypedExpr.NullCoalesce ctx) {
        return ControlFlowEffectAnalyzer.evalNullCoalesce(this, ctx, null);
    }

    EvalResult evalNullCoalesce(TypedExpr.NullCoalesce ctx, TransferTarget target) {
        return ControlFlowEffectAnalyzer.evalNullCoalesce(this, ctx, target);
    }

    EvalResult evalBooleanOp(TypedExpr.BooleanOp ctx) {
        return ControlFlowEffectAnalyzer.evalBooleanOp(this, ctx);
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

    boolean isRedundantCast(Type src, Type dst) {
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

    private EvalResult evalCallOrAutograd(TypedExpr call) {
        var agPlan = tree.lowering().autogradPlan(call.nodeId());
        if (agPlan != null
                && agPlan.kind()
                        != org.babblelang.analysis.model.AutogradPlan.Kind.SPECIALIZED_TREE_CALL) {
            return AutogradEffectAnalyzer.evalAutogradCall(ec, this, call, agPlan);
        }
        return calls.evalCall(call);
    }
}
