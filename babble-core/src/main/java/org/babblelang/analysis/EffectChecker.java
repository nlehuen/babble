package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;
import org.babblelang.common.TestOnly;
import org.babblelang.effects.Effect;

/**
 * AST-free, reflection-free compile-time effect, parameter/receiver mutability, borrow-escape,
 * static {@code mut} exclusivity, flow-sensitive {@code nothrow}, and compositional algebraic
 * checker on {@link TypedProgramTree} ({@code BIP007-I1}, {@code BIP027-I3}, {@code BIP053-I1}).
 *
 * <p>Delegates 7-tier Java effect resolution to {@link JavaEffectResolver}, algebraic property
 * verification to {@link AlgebraicTermExtractor}/{@link AlgebraicVerifier}, intra-procedural body
 * walking to {@link CoreEffectAnalyzer}, and call-site lowering/specialization to {@link
 * CallTargetResolver} and {@link CallTransfer}.
 */
final class EffectChecker {

    record ParsedPrefix(
            EnumSet<Effect> effects,
            boolean mutThis,
            boolean borrowThis,
            boolean explicitSharedThis,
            boolean uniqueReturn,
            boolean axiom,
            boolean io,
            boolean explicitVolatile,
            boolean hasAnyModifier) {
        static final ParsedPrefix EMPTY =
                new ParsedPrefix(
                        EnumSet.noneOf(Effect.class),
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);

        EffectSet toEffectSet() {
            return EffectSet.ofDeclared(
                    effects,
                    mutThis,
                    borrowThis,
                    explicitSharedThis,
                    uniqueReturn,
                    io,
                    explicitVolatile,
                    axiom);
        }
    }

    record ParamMods(boolean mut, boolean shared, boolean unique) {
        static final ParamMods NONE = new ParamMods(false, false, false);

        Capability toCapability(Capability.Position pos) {
            Capability cap = Capability.resolve(pos, mut, shared, unique);
            return cap != null ? cap : Capability.CONST_SHARED;
        }
    }

    static final BitSet EMPTY_SUMMARY_BITS = new BitSet(0);

    record CallableSummary(
            EffectSet effects,
            CallContract.SlotMode receiverMode,
            CallContract.SlotMode[] paramModes,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            BitSet returnParams,
            boolean returnThis,
            boolean returnExternal,
            boolean returnKnown,
            BitSet ctorStoredParams,
            boolean throwsJavaError,
            Capability returnCapability) {

        CallableSummary {
            returnCapability =
                    returnCapability != null
                            ? returnCapability
                            : (effects != null && effects.uniqueResult()
                                    ? Capability.MUT_UNIQUE
                                    : Capability.CONST_BORROWED);
        }

        CallableSummary(
                EffectSet effects,
                CallContract.SlotMode receiverMode,
                CallContract.SlotMode[] paramModes,
                Set<Object> frameReadOwners,
                Set<Object> frameWriteOwners,
                BitSet returnParams,
                boolean returnThis,
                boolean returnExternal,
                boolean returnKnown,
                BitSet ctorStoredParams,
                boolean throwsJavaError) {
            this(
                    effects,
                    receiverMode,
                    paramModes,
                    frameReadOwners,
                    frameWriteOwners,
                    returnParams,
                    returnThis,
                    returnExternal,
                    returnKnown,
                    ctorStoredParams,
                    throwsJavaError,
                    effects != null && effects.uniqueResult()
                            ? Capability.MUT_UNIQUE
                            : Capability.CONST_BORROWED);
        }

        CallableSummary(
                EffectSet effects,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                Set<Object> frameReadOwners,
                Set<Object> frameWriteOwners,
                boolean deepMutThis,
                BitSet returnParams,
                boolean returnThis,
                boolean returnExternal,
                boolean returnKnown,
                BitSet ctorStoredParams,
                boolean[] readParams,
                boolean readsThis,
                boolean throwsJavaError) {
            this(
                    effects,
                    new CallContract.SlotMode(
                            effects.mutThis(),
                            effects.mutThis() && !deepMutThis,
                            effects.borrowThis(),
                            false,
                            readsThis),
                    CallContract.SlotMode.fromArrays(
                            mutParams, borrowParams, uniqueParams, readParams),
                    frameReadOwners,
                    frameWriteOwners,
                    returnParams,
                    returnThis,
                    returnExternal,
                    returnKnown,
                    ctorStoredParams,
                    throwsJavaError);
        }

        CallableSummary(
                EffectSet effects,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                Set<Object> frameReadOwners,
                Set<Object> frameWriteOwners,
                boolean deepMutThis,
                BitSet returnParams,
                boolean returnThis,
                boolean returnExternal,
                boolean returnKnown,
                BitSet ctorStoredParams,
                boolean[] readParams,
                boolean readsThis) {
            this(
                    effects,
                    mutParams,
                    borrowParams,
                    uniqueParams,
                    frameReadOwners,
                    frameWriteOwners,
                    deepMutThis,
                    returnParams,
                    returnThis,
                    returnExternal,
                    returnKnown,
                    ctorStoredParams,
                    readParams,
                    readsThis,
                    false);
        }

        CallableSummary(
                EffectSet effects,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                Set<Object> frameReadOwners,
                Set<Object> frameWriteOwners,
                boolean deepMutThis,
                BitSet returnParams,
                boolean returnThis,
                boolean returnExternal,
                boolean returnKnown,
                BitSet ctorStoredParams) {
            this(
                    effects,
                    mutParams,
                    borrowParams,
                    uniqueParams,
                    frameReadOwners,
                    frameWriteOwners,
                    deepMutThis,
                    returnParams,
                    returnThis,
                    returnExternal,
                    returnKnown,
                    ctorStoredParams,
                    new boolean[mutParams.length],
                    false,
                    false);
        }

        boolean[] mutParams() {
            return CallContract.SlotMode.mutFlags(paramModes);
        }

        boolean[] borrowParams() {
            return CallContract.SlotMode.borrowFlags(paramModes);
        }

        boolean[] uniqueParams() {
            return CallContract.SlotMode.uniqueFlags(paramModes);
        }

        boolean[] readParams() {
            return CallContract.SlotMode.readFlags(paramModes);
        }

        boolean deepMutThis() {
            return receiverMode.mut() && !receiverMode.shallow();
        }

        boolean readsThis() {
            return receiverMode.read();
        }

        Purity purity() {
            return Purity.of(effects, paramModes);
        }

        @TestOnly
        CallableSummary(EffectSet effects, boolean[] mutParams, boolean[] borrowParams) {
            this(
                    effects,
                    mutParams,
                    borrowParams,
                    new boolean[mutParams.length],
                    Set.of(),
                    Set.of(),
                    false,
                    EMPTY_SUMMARY_BITS,
                    false,
                    false,
                    false,
                    EMPTY_SUMMARY_BITS,
                    new boolean[mutParams.length],
                    false);
        }

        CallableSummary(
                EffectSet effects,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams) {
            this(
                    effects,
                    mutParams,
                    borrowParams,
                    uniqueParams,
                    Set.of(),
                    Set.of(),
                    false,
                    EMPTY_SUMMARY_BITS,
                    false,
                    false,
                    false,
                    EMPTY_SUMMARY_BITS,
                    new boolean[mutParams.length],
                    false);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof CallableSummary that)) {
                return false;
            }
            return returnThis == that.returnThis
                    && returnExternal == that.returnExternal
                    && returnKnown == that.returnKnown
                    && throwsJavaError == that.throwsJavaError
                    && Objects.equals(effects, that.effects)
                    && Objects.equals(receiverMode, that.receiverMode)
                    && Arrays.equals(paramModes, that.paramModes)
                    && Objects.equals(frameReadOwners, that.frameReadOwners)
                    && Objects.equals(frameWriteOwners, that.frameWriteOwners)
                    && Objects.equals(returnParams, that.returnParams)
                    && Objects.equals(ctorStoredParams, that.ctorStoredParams)
                    && returnCapability == that.returnCapability;
        }

        @Override
        public int hashCode() {
            int result =
                    Objects.hash(
                            effects,
                            receiverMode,
                            frameReadOwners,
                            frameWriteOwners,
                            returnParams,
                            returnThis,
                            returnExternal,
                            returnKnown,
                            ctorStoredParams,
                            throwsJavaError,
                            returnCapability);
            return 31 * result + Arrays.hashCode(paramModes);
        }
    }

    record JavaCallProfile(
            EffectSet effects,
            CallContract.SlotMode receiverMode,
            CallContract.SlotMode[] paramModes,
            boolean explicitNothrow,
            boolean view,
            boolean fresh,
            Set<Integer> callingParams,
            boolean storesCallback) {

        JavaCallProfile(
                EffectSet effects,
                CallContract.SlotMode receiverMode,
                CallContract.SlotMode[] paramModes,
                boolean explicitNothrow,
                boolean view,
                boolean fresh) {
            this(effects, receiverMode, paramModes, explicitNothrow, view, fresh, Set.of(), false);
        }

        JavaCallProfile(
                EffectSet effects,
                boolean mutReceiver,
                boolean borrowReceiver,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                boolean explicitNothrow,
                boolean view,
                boolean shallow,
                boolean fresh,
                boolean readsReceiver,
                boolean[] readParams,
                Set<Integer> callingParams,
                boolean storesCallback) {
            this(
                    effects,
                    new CallContract.SlotMode(
                            mutReceiver, shallow, borrowReceiver, false, readsReceiver),
                    CallContract.SlotMode.fromArrays(
                            mutParams, borrowParams, uniqueParams, readParams),
                    explicitNothrow,
                    view,
                    fresh,
                    callingParams != null ? callingParams : Set.of(),
                    storesCallback);
        }

        JavaCallProfile(
                EffectSet effects,
                boolean mutReceiver,
                boolean borrowReceiver,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                boolean explicitNothrow,
                boolean view,
                boolean shallow,
                boolean fresh,
                boolean readsReceiver,
                boolean[] readParams) {
            this(
                    effects,
                    mutReceiver,
                    borrowReceiver,
                    mutParams,
                    borrowParams,
                    uniqueParams,
                    explicitNothrow,
                    view,
                    shallow,
                    fresh,
                    readsReceiver,
                    readParams,
                    Set.of(),
                    false);
        }

        JavaCallProfile(
                EffectSet effects,
                boolean mutReceiver,
                boolean borrowReceiver,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                boolean explicitNothrow,
                boolean view,
                boolean shallow,
                boolean fresh) {
            this(
                    effects,
                    mutReceiver,
                    borrowReceiver,
                    mutParams,
                    borrowParams,
                    uniqueParams,
                    explicitNothrow,
                    view,
                    shallow,
                    fresh,
                    true,
                    allTrue(mutParams.length));
        }

        JavaCallProfile(
                EffectSet effects,
                boolean mutReceiver,
                boolean borrowReceiver,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                boolean explicitNothrow) {
            this(
                    effects,
                    mutReceiver,
                    borrowReceiver,
                    mutParams,
                    borrowParams,
                    uniqueParams,
                    explicitNothrow,
                    false,
                    false,
                    false,
                    true,
                    allTrue(mutParams.length));
        }

        JavaCallProfile(
                EffectSet effects,
                boolean mutReceiver,
                boolean borrowReceiver,
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean explicitNothrow) {
            this(
                    effects,
                    mutReceiver,
                    borrowReceiver,
                    mutParams,
                    borrowParams,
                    new boolean[mutParams.length],
                    explicitNothrow,
                    false,
                    false,
                    false,
                    true,
                    allTrue(mutParams.length));
        }

        boolean mutReceiver() {
            return receiverMode.mut();
        }

        boolean borrowReceiver() {
            return receiverMode.borrow();
        }

        boolean shallow() {
            return receiverMode.shallow();
        }

        boolean readsReceiver() {
            return receiverMode.read();
        }

        boolean[] mutParams() {
            return CallContract.SlotMode.mutFlags(paramModes);
        }

        boolean[] borrowParams() {
            return CallContract.SlotMode.borrowFlags(paramModes);
        }

        boolean[] uniqueParams() {
            return CallContract.SlotMode.uniqueFlags(paramModes);
        }

        boolean[] readParams() {
            return CallContract.SlotMode.readFlags(paramModes);
        }

        Purity purity() {
            return Purity.of(effects, paramModes);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof JavaCallProfile that)) {
                return false;
            }
            return explicitNothrow == that.explicitNothrow
                    && view == that.view
                    && fresh == that.fresh
                    && storesCallback == that.storesCallback
                    && Objects.equals(effects, that.effects)
                    && Objects.equals(receiverMode, that.receiverMode)
                    && Objects.equals(callingParams, that.callingParams)
                    && Arrays.equals(paramModes, that.paramModes);
        }

        @Override
        public int hashCode() {
            int result =
                    Objects.hash(
                            effects,
                            receiverMode,
                            explicitNothrow,
                            view,
                            fresh,
                            callingParams,
                            storesCallback);
            return 31 * result + Arrays.hashCode(paramModes);
        }

        private static boolean[] allTrue(int n) {
            boolean[] arr = new boolean[n];
            Arrays.fill(arr, true);
            return arr;
        }
    }

    final EffectHost host;
    final JavaEffectResolver javaResolver;
    final AlgebraicTermExtractor algebraic;

    TypedProgramTree currentTree;

    /** Frame-local closures keyed by callableId -> enclosing function callableId. */
    final Map<Integer, Integer> frameLocalOwner = new HashMap<>();

    final Map<Integer, Integer> callingFrameLocalOwner = new HashMap<>();

    /** Frame locals of enclosing functions that each closure callableId may return. */
    final Map<Integer, Set<BindingId>> returnedFrameLocals = new HashMap<>();

    /** Backing const capability of any cursor returned by each callableId. */
    final Map<Integer, Capability> returnedConstBackedCursors = new HashMap<>();

    void recordReturnedConstBackedCursor(int callableId, Capability cap) {
        if (callableId <= 0 || cap == null || cap.isMut()) {
            return;
        }
        Capability prev = returnedConstBackedCursors.get(callableId);
        Capability next = prev == null ? cap : Capability.join(prev, cap);
        if (!next.equals(prev)) {
            returnedConstBackedCursors.put(callableId, next);
            encapsulatedFieldsChanged = true;
        }
    }

    /** Outer declarations mutated by each closure callableId, mapped to {@code shallow}. */
    final Map<Integer, Map<Object, Boolean>> closureMutatedDecls = new HashMap<>();

    final Map<Integer, Set<Object>> closureEscapedDecls = new HashMap<>();

    /**
     * Outer captured {@code var} reassignments performed by each closure callableId ({@code BIP053}
     * §5.3).
     */
    final Map<Integer, Map<Object, CaptureInfo.AssignedVarEffect>> closureAssignedVars =
            new HashMap<>();

    final Set<BindingId> escapedCapturedLocals = new HashSet<>();

    /** Local {@code var}s owned privately by a single-instance local class ({@code BIP053-D12}). */
    final Map<BindingId, Integer> privateLocalClassVars = new HashMap<>();

    /**
     * Per-class private fields disqualified from shell-encapsulation (assigned a non-fresh value or
     * escaped from {@code this}); grows monotonically across fixed-point rounds.
     */
    final Map<TypeDescriptor, Set<String>> nonEncapsulatedPrivateFields = new IdentityHashMap<>();

    /** Per-class primary-constructor parameters not declared {@code unique}. */
    final Map<TypeDescriptor, Set<String>> nonUniquePrimaryParams = new IdentityHashMap<>();

    boolean encapsulatedFieldsChanged = false;

    /** Converged internal summaries keyed by callableId. */
    final Map<Integer, CallableSummary> summaries = new HashMap<>();

    /** Single-pass symbolic HOF summaries keyed by callableId ({@code BIP027-I4}). */
    final Map<Integer, SymbolicEffectSummary> symbolicSummaries = new HashMap<>();

    /** Whether each {@code while} loop (by {@code TypedExpr.While.nodeId()}) cannot throw. */
    final Map<Integer, Boolean> loopNothrow = new HashMap<>();

    /** Resolved expression capabilities keyed by {@code TypedExpr.nodeId()} ({@code BIP053-I3}). */
    final Map<Integer, Capability> nodeCapabilities = new HashMap<>();

    Capability capabilityOf(int nodeId) {
        return nodeCapabilities.get(nodeId);
    }

    /** Caller-visible summaries keyed by callableId. */
    final Map<Integer, CallableSummary> visibleSummaries = new HashMap<>();

    /** Callables (by callableId) belonging to a cyclic WTO component. */
    final Set<Integer> cyclicCallables = new HashSet<>();

    /** Cyclic callables (by callableId) certified terminating by polynomial SCP. */
    final Set<Integer> scpTerminatingCallables = new HashSet<>();

    EffectChecker(EffectHost host) {
        this.host = host;
        this.javaResolver =
                new JavaEffectResolver(
                        host.hostEffects(),
                        host,
                        host::localAxioms,
                        m -> {
                            int cid = host.memberCallableId(m);
                            return cid > 0 ? summaries.get(cid) : null;
                        });
        this.algebraic = new AlgebraicTermExtractor(typedEffectContext());
    }

    /** Resolved capabilities for module globals and outer bindings captured by nested scopes. */
    final Map<BindingId, Capability> bindingCapabilities = new HashMap<>();

    /** Resolved capabilities for class/interface static fields keyed by {@code typeId#name}. */
    final Map<String, Capability> staticFieldCapabilities = new HashMap<>();

    void recordStaticFieldCap(String typeId, String fieldName, Capability cap) {
        if (typeId == null || typeId.isEmpty() || fieldName == null || cap == null) {
            return;
        }
        Capability shared =
                cap.isUnique()
                        ? (cap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED)
                        : cap;
        String key = typeId + "#" + fieldName;
        Capability prev = staticFieldCapabilities.get(key);
        Capability next = prev == null ? shared : Capability.join(prev, shared);
        if (next != prev) {
            staticFieldCapabilities.put(key, next);
            encapsulatedFieldsChanged = true;
        }
    }

    Capability staticFieldCap(String typeId, String fieldName) {
        return typeId != null && !typeId.isEmpty() && fieldName != null
                ? staticFieldCapabilities.get(typeId + "#" + fieldName)
                : null;
    }

    void recordBindingCap(BindingId binding, Capability cap) {
        if (binding == null || cap == null) {
            return;
        }
        Capability sharedOrBorrowed =
                cap.isUnique()
                        ? (cap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED)
                        : cap;
        Capability prev = bindingCapabilities.get(binding);
        Capability next = prev == null ? sharedOrBorrowed : Capability.join(prev, sharedOrBorrowed);
        if (next != prev) {
            bindingCapabilities.put(binding, next);
            encapsulatedFieldsChanged = true;
        }
    }

    private void seedTopLevelBindingCapabilities(TypedProgramTree tree) {
        InitEffectAnalyzer.seedTopLevelBindingCapabilities(this, tree);
    }

    private void resetInference() {
        frameLocalOwner.clear();
        callingFrameLocalOwner.clear();
        returnedFrameLocals.clear();
        returnedConstBackedCursors.clear();
        closureMutatedDecls.clear();
        closureEscapedDecls.clear();
        closureAssignedVars.clear();
        escapedCapturedLocals.clear();
        privateLocalClassVars.clear();
        nonEncapsulatedPrivateFields.clear();
        nonUniquePrimaryParams.clear();
        encapsulatedFieldsChanged = false;
        summaries.clear();
        symbolicSummaries.clear();
        loopNothrow.clear();
        nodeCapabilities.clear();
        bindingCapabilities.clear();
        staticFieldCapabilities.clear();
        cyclicCallables.clear();
        scpTerminatingCallables.clear();
        visibleSummaries.clear();
    }

    boolean isEncapsulatedPrivateField(TypeDescriptor node, String fieldName) {
        if (node == null || fieldName == null) {
            return false;
        }
        TypeDescriptor.Member m = node.members.get(fieldName);
        if (m == null || !m.isPrivate() || m.hasFunction) {
            return false;
        }
        Set<String> nonUnique = nonUniquePrimaryParams.get(node);
        if (nonUnique != null && nonUnique.contains(fieldName)) {
            return false;
        }
        Set<String> disq = nonEncapsulatedPrivateFields.get(node);
        return disq == null || !disq.contains(fieldName);
    }

    void disqualifyPrivateField(TypeDescriptor node, String fieldName) {
        if (node == null || fieldName == null) {
            return;
        }
        TypeDescriptor.Member m = node.members.get(fieldName);
        if (m == null || !m.isPrivate() || m.hasFunction) {
            return;
        }
        if (nonEncapsulatedPrivateFields
                .computeIfAbsent(node, k -> new HashSet<>())
                .add(fieldName)) {
            encapsulatedFieldsChanged = true;
        }
    }

    JavaEffectResolver javaResolver() {
        return javaResolver;
    }

    AlgebraicTermExtractor algebraic() {
        return algebraic;
    }

    AxiomData.AxiomTable localAxioms() {
        return host.localAxioms();
    }

    boolean isJavaClassDeeplyImmutable(Class<?> cls) {
        return javaResolver.isJavaClassDeeplyImmutable(cls);
    }

    boolean isJavaClassSend(Class<?> cls) {
        return javaResolver.isJavaClassSend(cls);
    }

    boolean isJavaClassSync(Class<?> cls) {
        return javaResolver.isJavaClassSync(cls);
    }

    boolean isImmutableConstantValue(Type type) {
        return javaResolver.isImmutableConstantValue(type);
    }

    int callableIdOf(Type.Function fn) {
        return currentTree != null ? currentTree.typingFacts().functionLiteralId(fn) : -1;
    }

    CallableSummary visibleSummary(int callableId) {
        return visibleSummaries.get(callableId);
    }

    boolean loopNothrow(int whileNodeId) {
        return loopNothrow.getOrDefault(whileNodeId, false);
    }

    boolean inferredNothrow(int callableId) {
        CallableSummary summary = summaries.get(callableId);
        return summary != null && summary.effects().isNothrow();
    }

    TypedModuleSummary.CallableEffectTemplate buildCallableTemplate(
            int callableId, Type.Function fn) {
        if (callableId <= 0) {
            return null;
        }
        SymbolicEffectSummary sym = symbolicSummaries.get(callableId);
        if (sym != null) {
            return new TypedModuleSummary.CallableEffectTemplate(sym);
        }
        CallableSummary base = visibleSummaries.getOrDefault(callableId, summaries.get(callableId));
        if (base == null || fn == null) {
            return null;
        }
        return new TypedModuleSummary.CallableEffectTemplate(
                SymbolicEffectSummary.fixed(base, true));
    }

    // ================================================================ 2. Inference Driver

    void inferAll(TypedProgramTree tree) {
        this.currentTree = tree;
        resetInference();
        for (TypedTypeDecl td : tree.types()) {
            if (td.typeDescriptor() == null) {
                continue;
            }
            for (TypedCallable init : td.inits()) {
                if (init.isPrimaryConstructor()) {
                    for (TypedParam p : init.params()) {
                        if (!p.isUnique()) {
                            nonUniquePrimaryParams
                                    .computeIfAbsent(td.typeDescriptor(), k -> new HashSet<>())
                                    .add(p.name());
                        }
                    }
                    break;
                }
            }
        }
        classifyClosures(tree);
        seedTopLevelBindingCapabilities(tree);

        List<TypedCallable> callables = collectAnalyzedCallables(tree);
        List<Integer> cids = new ArrayList<>(callables.size());
        for (TypedCallable c : callables) {
            cids.add(c.id());
            summaries.put(c.id(), initialSummary(tree, c));
        }

        TypedEffectContext teCtx = typedEffectContext();
        Map<Integer, Set<Integer>> edges = EffectCallGraph.build(teCtx, cids);
        List<EffectFixpointDriver.WtoElement<Integer>> wto =
                EffectFixpointDriver.buildWto(cids, edges);
        cyclicCallables.addAll(EffectFixpointDriver.cyclicNodes(wto));
        // BIP070-D7: inside a recursive component a callee is called before its first analysis, so
        // its return provenance starts optimistic (known, exposing nothing) like its effects do;
        // the component fixpoint then adds whatever the bodies actually expose.
        for (int cid : cyclicCallables) {
            TypedCallable c = tree.callable(cid);
            if (c.isFunction() && !isFixedSummary(c)) {
                summaries.put(cid, withOptimisticReturn(summaries.get(cid)));
            }
        }

        for (EffectFixpointDriver.WtoElement<Integer> el : wto) {
            if (el instanceof EffectFixpointDriver.Component<Integer> comp) {
                List<Integer> compNodes = EffectFixpointDriver.componentNodes(comp);
                if (ScpTerminationExtractor.certifyComponentTermination(teCtx, compNodes)) {
                    scpTerminatingCallables.addAll(compNodes);
                }
            }
        }

        do {
            encapsulatedFieldsChanged = false;
            EffectFixpointDriver.solve(
                    wto,
                    summaries,
                    cid -> {
                        TypedCallable c = tree.callable(cid);
                        return c == null || isFixedSummary(c);
                    },
                    (cid, current) -> recomputeSummary(tree, tree.callable(cid), current, false));
        } while (encapsulatedFieldsChanged);

        for (int cid : EffectFixpointDriver.bottomUpNodes(wto)) {
            TypedCallable c = tree.callable(cid);
            if (c == null) {
                continue;
            }
            CallableSummary internal = finalizeSummary(tree, c, summaries.get(cid));
            summaries.put(cid, internal);
            CallableSummary visible = buildVisibleSummary(c, internal);
            visibleSummaries.put(cid, visible);
            if (c.isFunction()) {
                ParsedEffectPrefix prefix = c.declaredEffects();
                SymbolicEffectSummary rawSym = symbolicSummaries.get(cid);
                DependentCallings.reportEagerCalls(host, c, rawSym);
                boolean locked =
                        c.isInterfaceDefault()
                                || prefix.axiom()
                                || prefix.explicitVolatile()
                                || (prefix.io()
                                        && (rawSym == null || rawSym.calledCallbacks.isEmpty()));
                symbolicSummaries.put(
                        cid,
                        rawSym != null
                                ? rawSym.withFinalizedBase(visible, locked)
                                : SymbolicEffectSummary.fixed(visible, locked));
            }
            tree.lowering().setCallableEffects(cid, visible.effects());
            host.loweringSink().onCallableEffects(c.astOrigin(), visible.effects());
            Type callableType =
                    c.signature() != null
                            ? c.signature()
                            : (c.isPrimaryConstructor() && c.ownerTypeDeclId() > 0
                                    ? typeOfTypeDecl(tree.typeDecl(c.ownerTypeDeclId()))
                                    : null);
            if (callableType != null) {
                host.loweringSink().onCallableType(c.astOrigin(), callableType);
            }
        }
    }

    private static Type typeOfTypeDecl(TypedTypeDecl td) {
        if (td == null || td.typeDescriptor() == null) {
            return null;
        }
        return new Type.ClassValue(td.typeDescriptor());
    }

    private static List<TypedCallable> collectAnalyzedCallables(TypedProgramTree tree) {
        List<TypedCallable> out = new ArrayList<>();
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            if (c.isFunction()
                    || c.kind() == TypedCallable.CallableKind.PRIMARY_CTOR
                    || c.kind() == TypedCallable.CallableKind.SECONDARY_CTOR) {
                out.add(c);
            }
        }
        return out;
    }

    boolean callableSatisfies(Type from, Type.Function target) {
        EffectSet effects;
        boolean[] mutParams;
        boolean[] borrowParams;
        boolean borrowRest;
        if (from instanceof Type.JavaMethod jm) {
            JavaCallProfile profile =
                    javaResolver.resolveJavaMethodForCallableSatisfies(jm, target.parameters());
            effects = profile.effects();
            mutParams = profile.mutParams();
            borrowParams = profile.borrowParams();
            borrowRest = profile.borrowReceiver();
            boolean keepMutThis =
                    effects.mutThis()
                            && target.effects().hasExplicitAnnotations()
                            && !target.effects().isIO();
            if (!effects.borrowThis() || (effects.mutThis() && !keepMutThis)) {
                effects =
                        new EffectSet(
                                effects.effects(),
                                effects.declared(),
                                keepMutThis,
                                true,
                                false,
                                effects.uniqueResult(),
                                effects.explicitUniqueResult(),
                                effects.terminating(),
                                effects.isIO(),
                                effects.explicitVolatile(),
                                effects.axiomatic());
            }
        } else if (from instanceof Type.ClassValue cv && !cv.descriptor().isInterface()) {
            List<TypeDescriptor.Constructor> ctors = cv.descriptor().constructors;
            int targetArity = target.parameters().size();
            boolean anyMatched = false;
            EffectSet joinedEffects = null;
            boolean[] joinedMut = new boolean[targetArity];
            boolean[] joinedBorrow = new boolean[targetArity];
            Arrays.fill(joinedBorrow, true);
            for (int ci = 0; ci < ctors.size(); ci++) {
                TypeDescriptor.Constructor ctor = ctors.get(ci);
                int minA = ctor.requiredParameters;
                int maxA = ctor.restIndex >= 0 ? Integer.MAX_VALUE : ctor.parameters.size();
                if (targetArity < minA || targetArity > maxA) {
                    continue;
                }
                anyMatched = true;
                CallableSummary cs = constructorSummary(cv.descriptor(), ci);
                EffectSet cEff = cs != null ? cs.effects() : EffectSet.EMPTY;
                joinedEffects =
                        joinedEffects == null
                                ? cEff
                                : CallContract.joinEffects(joinedEffects, cEff);
                boolean[] cMut = cs != null ? cs.mutParams() : new boolean[0];
                boolean[] cBorrow = cs != null ? cs.borrowParams() : new boolean[0];
                for (int pi = 0; pi < targetArity; pi++) {
                    if (pi < cMut.length && cMut[pi]) {
                        joinedMut[pi] = true;
                    }
                    if (pi >= cBorrow.length || !cBorrow[pi]) {
                        joinedBorrow[pi] = false;
                    }
                }
            }
            if (anyMatched) {
                effects = joinedEffects;
                mutParams = joinedMut;
                borrowParams = joinedBorrow;
                borrowRest = false;
            } else {
                CallableSummary summary = constructorSummary(cv.descriptor());
                effects = summary != null ? summary.effects() : EffectSet.EMPTY;
                mutParams = summary != null ? summary.mutParams() : new boolean[0];
                borrowParams = summary != null ? summary.borrowParams() : new boolean[0];
                borrowRest = false;
            }
        } else {
            return true;
        }
        if (!effects.satisfies(target.effects())) {
            return false;
        }
        for (int i = 0; i < target.parameters().size(); i++) {
            Type.Parameter tp = target.parameters().get(i);
            boolean mut = i < mutParams.length && mutParams[i];
            boolean borrow = i < borrowParams.length ? borrowParams[i] : borrowRest;
            if ((mut && !tp.mut())
                    || (tp.borrow() && !borrow && !javaResolver.isDeeplyImmutable(tp.type()))) {
                return false;
            }
        }
        return true;
    }

    CallableSummary constructorSummary(TypeDescriptor node) {
        return constructorSummary(node, 0);
    }

    CallableSummary constructorSummary(TypeDescriptor node, int ctorIndex) {
        if (currentTree != null && node != null) {
            TypedTypeDecl td = currentTree.typeDeclByNodeId(node.id);
            if (td != null) {
                for (TypedCallable init : td.inits()) {
                    if (init.isConstructor() && init.ctorIndex() == ctorIndex) {
                        CallableSummary local = visibleSummaries.get(init.id());
                        if (local != null) {
                            return local;
                        }
                        CallableSummary internal = summaries.get(init.id());
                        if (internal != null) {
                            return internal;
                        }
                    }
                }
            }
        }
        return host.remoteConstructorSummary(node, ctorIndex);
    }

    // ================================================================ 3. Frame-Local Closure
    private void classifyClosures(TypedProgramTree tree) {
        ClosureEscapeClassifier.classify(
                tree,
                frameLocalOwner,
                callingFrameLocalOwner,
                escapedCapturedLocals,
                privateLocalClassVars);
    }

    Set<Integer> activeCallingFrameChain(int startCid) {
        Set<Integer> chain = new HashSet<>();
        for (Integer cur = callingFrameLocalOwner.get(startCid);
                cur != null && cur > 0;
                cur = callingFrameLocalOwner.get(cur)) {
            if (!chain.add(cur)) {
                break;
            }
        }
        return chain;
    }

    private Set<Integer> activeFrameChain(int startCid) {
        Set<Integer> chain = new HashSet<>();
        for (Integer cur = frameLocalOwner.get(startCid);
                cur != null && cur > 0;
                cur = frameLocalOwner.get(cur)) {
            if (!chain.add(cur)) {
                break;
            }
        }
        return chain;
    }

    // ================================================================ 4. Initial Summary &
    // TypedEffectContext

    private static boolean isFixedSummary(TypedCallable callable) {
        return callable.isFunction() && callable.declaredEffects().axiom();
    }

    private static CallableSummary withOptimisticReturn(CallableSummary s) {
        return new CallableSummary(
                s.effects(),
                s.receiverMode(),
                s.paramModes(),
                s.frameReadOwners(),
                s.frameWriteOwners(),
                s.returnParams(),
                s.returnThis(),
                s.returnExternal(),
                true,
                s.ctorStoredParams(),
                s.throwsJavaError(),
                s.returnCapability());
    }

    CallableSummary initialSummary(TypedProgramTree tree, TypedCallable callable) {
        if (callable.isFunction()) {
            ParsedEffectPrefix prefix = callable.declaredEffects();
            List<TypedParam> params = callable.params();
            int n = params.size();
            boolean[] mutParams = new boolean[n];
            boolean[] borrowParams = new boolean[n];
            boolean[] uniqueParams = new boolean[n];
            for (int i = 0; i < n; i++) {
                TypedParam p = params.get(i);
                mutParams[i] = p.isMut();
                uniqueParams[i] = p.isUnique();
                borrowParams[i] = !p.isShared() && !p.isUnique();
            }
            if (prefix.axiom()) {
                return new CallableSummary(
                        prefix.toEffectSet(), mutParams, borrowParams, uniqueParams);
            }
            EnumSet<Effect> opt =
                    EnumSet.of(
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE);
            boolean borrowThis = !prefix.explicitSharedThis();
            EffectSet set =
                    new EffectSet(
                            opt,
                            prefix.effects(),
                            prefix.mutThis(),
                            borrowThis,
                            prefix.explicitSharedThis(),
                            true,
                            prefix.uniqueReturn(),
                            true,
                            false,
                            false,
                            false);
            return new CallableSummary(set, mutParams, borrowParams, uniqueParams);
        }
        if (callable.kind() == TypedCallable.CallableKind.SECONDARY_CTOR) {
            return InitEffectAnalyzer.initialInitSummary(this, tree, callable);
        }
        // PRIMARY_CTOR:
        TypedTypeDecl ownerTd = tree.typeDecl(callable.ownerTypeDeclId());
        boolean isValue = ownerTd != null && ownerTd.isValueClass();
        List<TypedParam> params = callable.params();
        int n = params.size();
        boolean[] mutParams = new boolean[n];
        boolean[] borrowParams = new boolean[n];
        boolean[] uniqueParams = new boolean[n];
        BitSet ctorStored = new BitSet();
        for (int i = 0; i < n; i++) {
            TypedParam p = params.get(i);
            boolean storedAsField = isValue || p.isFieldParam();
            if (isValue && !storedAsField && p.isMut()) {
                host.effectDiagnostic(
                        "value class constructor parameter cannot be mut: " + p.name(), p.span());
            }
            mutParams[i] = !storedAsField && !isValue && p.isMut();
            uniqueParams[i] = p.isUnique();
            if (storedAsField && !uniqueParams[i] && !javaResolver.isDeeplyImmutable(p.type())) {
                ctorStored.set(i);
            }
            borrowParams[i] = !storedAsField && !p.isShared() && !uniqueParams[i];
        }
        EnumSet<Effect> opt =
                EnumSet.of(
                        Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW, Effect.THREADSAFE);
        return new CallableSummary(
                EffectSet.ofInferred(opt, false, true, ctorStored.isEmpty(), true),
                mutParams,
                borrowParams,
                uniqueParams,
                Set.of(),
                Set.of(),
                false,
                EMPTY_SUMMARY_BITS,
                false,
                false,
                false,
                ctorStored);
    }

    private TypedEffectContext typedEffectContext() {
        return new TypedEffectContext() {
            @Override
            public TypedProgramTree tree() {
                return currentTree;
            }

            @Override
            public int callableIdOf(Type.Function fn) {
                return EffectChecker.this.callableIdOf(fn);
            }

            @Override
            public Set<Integer> frameLocalCallableIds() {
                return frameLocalOwner.isEmpty() ? Set.of() : Set.copyOf(frameLocalOwner.keySet());
            }

            @Override
            public Type memberType(TypeDescriptor owner, TypeDescriptor.Member member) {
                return host.memberType(owner, member);
            }

            @Override
            public TypeDescriptor.Member findMember(TypeDescriptor owner, String name) {
                return host.findMember(owner, name);
            }

            @Override
            public boolean assignable(Type from, Type to) {
                return host.assignable(from, to);
            }

            @Override
            public boolean isImmutableConstantValue(Type type) {
                return javaResolver.isImmutableConstantValue(type);
            }

            @Override
            public EffectSet resolveCallEffects(TypedExpr call) {
                return CalleeEffectResolver.resolve(EffectChecker.this, currentTree, call);
            }

            @Override
            public CallableSummary constructorSummary(TypeDescriptor node, int ctorIndex) {
                return EffectChecker.this.constructorSummary(node, ctorIndex);
            }

            @Override
            public JavaEffectResolver javaResolver() {
                return javaResolver;
            }

            @Override
            public void effectDiagnostic(String message, SourceSpan at) {
                host.effectDiagnostic(message, at);
            }
        };
    }

    // ================================================================ 5. Body Transfer

    CallableSummary recomputeSummary(
            TypedProgramTree tree,
            TypedCallable callable,
            CallableSummary current,
            boolean emitDiagnostics) {
        if (callable.isFunction()) {
            return analyzeFunctionBody(tree, callable, current, emitDiagnostics, emitDiagnostics);
        }
        if (callable.kind() == TypedCallable.CallableKind.SECONDARY_CTOR) {
            return InitEffectAnalyzer.analyzeInitBody(
                    this, tree, callable, current, emitDiagnostics);
        }
        return analyzePrimaryConstructorBody(tree, callable, current, emitDiagnostics);
    }

    private CallableSummary analyzeFunctionBody(
            TypedProgramTree tree,
            TypedCallable fn,
            CallableSummary current,
            boolean emitDiagnostics,
            boolean verifyCasePurity) {
        ParsedEffectPrefix prefix = fn.declaredEffects();
        List<TypedParam> params = fn.params();
        boolean untyped = fn.isCompletelyUntyped();

        boolean[] mutParams = current.mutParams().clone();
        boolean[] borrowParams = current.borrowParams().clone();
        boolean mutThis = current.effects().mutThis();
        boolean borrowThis = current.effects().borrowThis();
        TypedTypeDecl ownerTd =
                fn.ownerTypeDeclId() > 0 ? tree.typeDecl(fn.ownerTypeDeclId()) : null;

        CoreEffectAnalyzer analyzer =
                new CoreEffectAnalyzer(
                        this,
                        tree,
                        CoreEffectAnalyzer.OwnerKind.FUNCTION,
                        fn,
                        ownerTd,
                        fn.span(),
                        fn.hasThis(),
                        params,
                        untyped,
                        mutParams,
                        borrowParams,
                        current.uniqueParams(),
                        mutThis,
                        borrowThis,
                        prefix,
                        activeFrameChain(fn.id()),
                        emitDiagnostics,
                        verifyCasePurity);

        for (int i = 0; i < params.size(); i++) {
            TypedParam p = params.get(i);
            if (p.defaultValue() != null) {
                InitEffectAnalyzer.bindDefaultParam(analyzer, p, i, p.defaultValue(), p.name());
            }
        }
        EvalResult bodyResult = analyzer.evalBlockExpr(fn.body(), false);
        analyzer.recordReturnRef(
                bodyResult.ref(),
                fn.body() != null ? bodyResult.cap() : Capability.CONST_SHARED,
                fn.body(),
                false,
                fn.body() != null ? fn.body() : fn.span());
        if (emitDiagnostics || verifyCasePurity) {
            nodeCapabilities.putAll(analyzer.exprCaps);
        }
        Capability inferredRetCap =
                fn.declaredReturnCapability() != null
                        ? fn.declaredReturnCapability()
                        : analyzer.resolvedReturnCapability();

        EnumSet<Effect> nextEffects = EnumSet.noneOf(Effect.class);
        if (analyzer.accum.hermetic) {
            nextEffects.add(Effect.HERMETIC);
        }
        if (analyzer.accum.deterministic) {
            nextEffects.add(Effect.DETERMINISTIC);
        }
        if (analyzer.accum.nothrow) {
            nextEffects.add(Effect.NOTHROW);
        }
        if (analyzer.accum.threadsafe
                && (!analyzer.accum.mutThis || prefix.effects().contains(Effect.THREADSAFE))) {
            nextEffects.add(Effect.THREADSAFE);
        }
        EffectSet nextSet =
                new EffectSet(
                        nextEffects,
                        prefix.effects(),
                        analyzer.accum.mutThis,
                        analyzer.accum.borrowThis,
                        prefix.explicitSharedThis(),
                        analyzer.accum.uniqueResult,
                        prefix.uniqueReturn(),
                        analyzer.accum.terminating,
                        false,
                        false,
                        false);
        if (!analyzer.accum.mutatedOuterDecls.isEmpty()) {
            closureMutatedDecls.put(fn.id(), new HashMap<>(analyzer.accum.mutatedOuterDecls));
        } else {
            closureMutatedDecls.remove(fn.id());
        }
        if (!analyzer.accum.escapedOuterDecls.isEmpty()) {
            closureEscapedDecls.put(fn.id(), new HashSet<>(analyzer.accum.escapedOuterDecls));
        } else {
            closureEscapedDecls.remove(fn.id());
        }
        if (!analyzer.accum.assignedOuterVars.isEmpty()) {
            closureAssignedVars.put(fn.id(), new HashMap<>(analyzer.accum.assignedOuterVars));
        } else {
            closureAssignedVars.remove(fn.id());
        }
        CallableSummary residual =
                new CallableSummary(
                        nextSet,
                        new CallContract.SlotMode(
                                nextSet.mutThis(),
                                nextSet.mutThis() && !analyzer.accum.deepMutThis,
                                nextSet.borrowThis(),
                                false,
                                analyzer.accum.readsThis,
                                analyzer.accum.mutThisWritesRef),
                        CallContract.SlotMode.fromArrays(
                                analyzer.accum.mutParams,
                                analyzer.accum.borrowParams,
                                current.uniqueParams(),
                                analyzer.accum.readParams,
                                analyzer.accum.mutParamWritesRef),
                        Set.copyOf(analyzer.accum.frameReadOwners),
                        Set.copyOf(analyzer.accum.frameWriteOwners),
                        (BitSet) analyzer.accum.returnParams.clone(),
                        analyzer.accum.returnThis,
                        analyzer.accum.returnExternal,
                        true,
                        EMPTY_SUMMARY_BITS,
                        analyzer.accum.throwsJavaError,
                        inferredRetCap);

        if (analyzer.config.trackSymbolic() && !analyzer.symbolic.calledCallbacks.isEmpty()) {
            int n = params.size();
            Type.Function[] defaultCbs = new Type.Function[n];
            EffectSet[] defaultCbEffects = new EffectSet[n];
            for (int i = analyzer.symbolic.calledCallbacks.nextSetBit(0);
                    i >= 0 && i < n;
                    i = analyzer.symbolic.calledCallbacks.nextSetBit(i + 1)) {
                Type pt = params.get(i).type();
                if (pt instanceof Type.Function tf) {
                    defaultCbs[i] = tf;
                    defaultCbEffects[i] = tf.effects();
                } else {
                    defaultCbEffects[i] = EffectSet.EMPTY;
                }
            }
            SymbolicEffectSummary sym = analyzer.buildSymbolicSummary(residual, defaultCbEffects);
            CallableSummary defaultInst = sym.instantiate(defaultCbs);
            symbolicSummaries.put(fn.id(), sym.withFinalizedBase(defaultInst, false));
            return defaultInst;
        }
        if (!emitDiagnostics) {
            symbolicSummaries.put(
                    fn.id(),
                    SymbolicEffectSummary.fixed(
                            residual,
                            prefix.axiom() || prefix.explicitVolatile() || prefix.io(),
                            analyzer.symbolic.hasNonDiscardedReturnSinks()
                                    ? analyzer.symbolic.returnSinks.clone()
                                    : null));
        }
        return residual;
    }

    private CallableSummary analyzePrimaryConstructorBody(
            TypedProgramTree tree,
            TypedCallable ctor,
            CallableSummary current,
            boolean emitDiagnostics) {
        TypedTypeDecl ownerTd = tree.typeDecl(ctor.ownerTypeDeclId());
        boolean isValue = ownerTd != null && ownerTd.isValueClass();
        List<TypedParam> params = ctor.params();
        boolean[] mutParams = current.mutParams().clone();
        boolean[] borrowParams = current.borrowParams().clone();
        boolean hasPrimaryInit = ctor.body() != null;
        ParsedEffectPrefix pseudoPrefix =
                hasPrimaryInit
                        ? ctor.declaredEffects()
                        : isValue
                                ? new ParsedEffectPrefix(
                                        EnumSet.of(
                                                Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        true,
                                        Set.of(),
                                        Set.of())
                                : ParsedEffectPrefix.EMPTY;

        CoreEffectAnalyzer analyzer =
                new CoreEffectAnalyzer(
                        this,
                        tree,
                        CoreEffectAnalyzer.OwnerKind.PRIMARY_CTOR,
                        ctor,
                        ownerTd,
                        ctor.span(),
                        true,
                        params,
                        false,
                        mutParams,
                        borrowParams,
                        current.uniqueParams(),
                        true,
                        true,
                        pseudoPrefix,
                        Set.of(),
                        emitDiagnostics);
        analyzer.flow.constructingSelf = true;

        for (int i = 0; i < params.size(); i++) {
            TypedParam p = params.get(i);
            if (p.defaultValue() != null) {
                InitEffectAnalyzer.bindDefaultParam(analyzer, p, i, p.defaultValue(), p.name());
            }
            if ((isValue || p.isFieldParam())
                    && !current.uniqueParams()[i]
                    && !javaResolver.isDeeplyImmutable(p.type())) {
                analyzer.accum.ctorStoredParams.set(i);
            }
        }
        if (ownerTd != null) {
            analyzer.evalClassBody(ownerTd.bodyStatements());
        }
        if (hasPrimaryInit) {
            var unusedPrimaryInit = analyzer.evalBlockExpr(ctor.body(), true);
        }
        if (emitDiagnostics) {
            nodeCapabilities.putAll(analyzer.exprCaps);
        }

        EnumSet<Effect> nextEffects = EnumSet.noneOf(Effect.class);
        if (analyzer.accum.hermetic) {
            nextEffects.add(Effect.HERMETIC);
        }
        if (analyzer.accum.deterministic) {
            nextEffects.add(Effect.DETERMINISTIC);
        }
        if (analyzer.accum.nothrow) {
            nextEffects.add(Effect.NOTHROW);
        }
        if (analyzer.accum.threadsafe) {
            nextEffects.add(Effect.THREADSAFE);
        }
        boolean ctorUnique =
                analyzer.accum.hermetic
                        && analyzer.accum.borrowThis
                        && analyzer.accum.ctorStoredParams.isEmpty();
        EffectSet nextSet =
                EffectSet.ofInferred(
                        nextEffects,
                        false,
                        analyzer.accum.borrowThis,
                        ctorUnique,
                        analyzer.accum.terminating);
        return new CallableSummary(
                nextSet,
                analyzer.accum.mutParams,
                analyzer.accum.borrowParams,
                current.uniqueParams(),
                Set.of(),
                Set.of(),
                false,
                EMPTY_SUMMARY_BITS,
                false,
                false,
                false,
                (BitSet) analyzer.accum.ctorStoredParams.clone(),
                analyzer.accum.readParams,
                false,
                analyzer.accum.throwsJavaError);
    }

    CallableSummary finalizeSummary(
            TypedProgramTree tree, TypedCallable callable, CallableSummary raw) {
        if (isFixedSummary(callable)) {
            return raw;
        }
        EnumSet<Effect> effs = EffectSet.copySet(raw.effects().effects());
        boolean mutThis = raw.effects().mutThis();
        if (raw.purity().mutatesNothing() && !mutThis) {
            effs.add(Effect.PURE);
        } else {
            effs.remove(Effect.PURE);
        }

        if (callable.isFunction()) {
            algebraic.inferAlgebraicProperties(callable, effs, raw.mutParams(), mutThis);
        } else if (callable.isPrimaryConstructor()) {
            TypedTypeDecl ownerTd = tree.typeDecl(callable.ownerTypeDeclId());
            if (ownerTd != null
                    && ownerTd.isValueClass()
                    && effs.contains(Effect.PURE)
                    && effs.contains(Effect.DETERMINISTIC)
                    && !callable.params().isEmpty()
                    && !callable.params().get(0).hasDefault()) {
                effs.add(Effect.INJECTIVE);
            }
        }

        EffectSet finalized =
                new EffectSet(
                        effs,
                        raw.effects().declared(),
                        mutThis,
                        raw.effects().borrowThis(),
                        raw.effects().explicitSharedThis(),
                        raw.effects().uniqueResult(),
                        raw.effects().explicitUniqueResult(),
                        raw.effects().terminating(),
                        false,
                        false,
                        false);
        CallContract.SlotMode finRecv =
                new CallContract.SlotMode(
                        finalized.mutThis(),
                        finalized.mutThis() && !raw.deepMutThis(),
                        finalized.borrowThis(),
                        false,
                        raw.readsThis(),
                        raw.receiverMode().mayWriteRef());
        return new CallableSummary(
                finalized,
                finRecv,
                raw.paramModes(),
                raw.frameReadOwners(),
                raw.frameWriteOwners(),
                raw.returnParams(),
                raw.returnThis(),
                raw.returnExternal(),
                raw.returnKnown(),
                raw.ctorStoredParams(),
                raw.throwsJavaError(),
                raw.returnCapability());
    }

    CallableSummary buildVisibleSummary(TypedCallable callable, CallableSummary internal) {
        if (!callable.isFunction() || callable.isCompletelyUntyped()) {
            return internal;
        }
        ParsedEffectPrefix prefix = callable.declaredEffects();
        if (prefix.axiom()) {
            return internal;
        }
        List<TypedParam> params = callable.params();
        boolean[] visMut = new boolean[params.size()];
        boolean[] visBorrow = new boolean[params.size()];
        boolean[] visUnique = new boolean[params.size()];
        for (int i = 0; i < params.size(); i++) {
            TypedParam p = params.get(i);
            visMut[i] = p.isMut();
            visUnique[i] = p.isUnique();
            visBorrow[i] = !p.isShared() && !p.isUnique() && internal.borrowParams()[i];
        }
        boolean ifaceDefault = callable.isInterfaceDefault();
        EnumSet<Effect> effs =
                ifaceDefault
                        ? EffectSet.copySet(prefix.effects())
                        : EffectSet.copySet(internal.effects().effects());
        EnumSet<Effect> decl = EffectSet.copySet(prefix.effects());
        boolean mutThis = prefix.mutThis();
        boolean borrowThis = !prefix.explicitSharedThis() && internal.effects().borrowThis();
        boolean uniqueResult =
                ifaceDefault
                        ? prefix.uniqueReturn()
                        : (prefix.uniqueReturn()
                                || (!prefix.io() && internal.effects().uniqueResult()));
        // An override need not terminate where the default does (BIP032).
        boolean terminating = !prefix.io() && !ifaceDefault && internal.effects().terminating();
        if (prefix.io()) {
            effs.remove(Effect.PURE);
            effs.remove(Effect.HERMETIC);
            effs.remove(Effect.DETERMINISTIC);
            if (!prefix.effects().contains(Effect.NOTHROW)) {
                effs.remove(Effect.NOTHROW);
            }
            effs.retainAll(prefix.effects());
        } else if (prefix.explicitVolatile()) {
            effs.remove(Effect.DETERMINISTIC);
            for (Effect alg : EffectSet.ALGEBRAIC_ORDER) {
                if (!prefix.effects().contains(alg)) {
                    effs.remove(alg);
                }
            }
            if (mutThis || anyTrue(visMut)) {
                effs.remove(Effect.PURE);
            }
        } else {
            if (mutThis || anyTrue(visMut)) {
                effs.remove(Effect.PURE);
            }
        }
        EffectSet visSet =
                new EffectSet(
                        effs,
                        decl,
                        mutThis,
                        borrowThis,
                        prefix.explicitSharedThis(),
                        uniqueResult,
                        prefix.uniqueReturn(),
                        terminating,
                        prefix.io(),
                        prefix.explicitVolatile(),
                        false);
        CallContract.SlotMode[] visParamModes = new CallContract.SlotMode[params.size()];
        for (int i = 0; i < params.size(); i++) {
            boolean r = i < internal.readParams().length && internal.readParams()[i];
            boolean wr =
                    visMut[i]
                            && (i >= internal.paramModes().length
                                    || internal.paramModes()[i].mayWriteRef());
            visParamModes[i] =
                    new CallContract.SlotMode(visMut[i], false, visBorrow[i], visUnique[i], r, wr);
        }
        CallContract.SlotMode visRecv =
                new CallContract.SlotMode(
                        visSet.mutThis(),
                        visSet.mutThis() && !internal.deepMutThis(),
                        visSet.borrowThis(),
                        false,
                        internal.readsThis(),
                        visSet.mutThis() && internal.receiverMode().mayWriteRef());
        return new CallableSummary(
                visSet,
                visRecv,
                visParamModes,
                internal.frameReadOwners(),
                internal.frameWriteOwners(),
                internal.returnParams(),
                internal.returnThis(),
                internal.returnExternal(),
                internal.returnKnown(),
                internal.ctorStoredParams(),
                internal.throwsJavaError(),
                callable.declaredReturnCapability() != null
                        ? callable.declaredReturnCapability()
                        : internal.returnCapability());
    }

    // ================================================================ 6. Verification Pass

    void verify(TypedProgramTree tree) {
        this.currentTree = tree;
        for (TypedCallable callable : collectAnalyzedCallables(tree)) {
            CallableSummary visible = visibleSummaries.get(callable.id());
            if (visible != null) {
                tree.lowering().setCallableEffects(callable.id(), visible.effects());
                host.loweringSink().onCallableEffects(callable.astOrigin(), visible.effects());
                Type callableType =
                        callable.signature() != null
                                ? callable.signature()
                                : (callable.isPrimaryConstructor() && callable.ownerTypeDeclId() > 0
                                        ? typeOfTypeDecl(tree.typeDecl(callable.ownerTypeDeclId()))
                                        : null);
                if (callableType != null) {
                    host.loweringSink().onCallableType(callable.astOrigin(), callableType);
                }
            }
            verifyCallable(tree, callable);
        }
        InheritedAxiomChecker.verifyInheritedInterfaceDefaults(this, tree);
        InitEffectAnalyzer.verifyTopLevelAndStatics(this, tree);
        recordAllCallEffects(tree);
    }

    private void verifyCallable(TypedProgramTree tree, TypedCallable callable) {
        if (callable.isFunction()) {
            ParsedEffectPrefix prefix = callable.declaredEffects();
            Type.Function tf = callable.signature();
            if (tf != null && !prefix.io()) {
                algebraic.validateAlgebraicSignature(
                        prefix.effects(),
                        tf.parameters(),
                        tf.result(),
                        prefix.mutThis(),
                        prefix.axiom(),
                        callable.span());
            }
            if (prefix.axiom()) {
                analyzeFunctionBody(tree, callable, summaries.get(callable.id()), false, true);
                return;
            }
            CallableSummary converged = summaries.get(callable.id());
            CallableSummary verified =
                    finalizeSummary(
                            tree, callable, recomputeSummary(tree, callable, converged, true));

            if (!callable.isCompletelyUntyped()) {
                EffectSet actual = verified.effects();
                String fnLabel = callable.displayName();
                String prefixMsg = fnLabel != null ? "Function " + fnLabel : "Function";
                if (!prefix.io()) {
                    if (!actual.isHermetic()) {
                        if (prefix.explicitVolatile()) {
                            host.effectDiagnostic(
                                    prefixMsg
                                            + " declared volatile violates hermetic guarantee: mark function as io",
                                    callable.span());
                        } else {
                            host.effectDiagnostic(
                                    prefixMsg
                                            + " violates pure guarantee (performs I/O or external mutation): mark function as io",
                                    callable.span());
                        }
                    } else if (!prefix.explicitVolatile() && !actual.isDeterministic()) {
                        host.effectDiagnostic(
                                prefixMsg
                                        + " violates deterministic guarantee: mark function as volatile (or io)",
                                callable.span());
                    }
                }
                for (Effect req : prefix.effects()) {
                    if (req == Effect.PURE
                            || req == Effect.HERMETIC
                            || req == Effect.DETERMINISTIC) {
                        continue;
                    }
                    if (!actual.has(req)) {
                        host.effectDiagnostic(
                                prefixMsg
                                        + " declared "
                                        + EffectSet.keywordOf(req)
                                        + " violates "
                                        + EffectSet.keywordOf(req)
                                        + " guarantee",
                                callable.span());
                    }
                }
                if (prefix.uniqueReturn() && !actual.uniqueResult()) {
                    host.effectDiagnostic(
                            prefixMsg + " declared unique return violates unique guarantee",
                            callable.span());
                }
            }
            InheritedAxiomChecker.verifyMethod(this, tree, callable, verified);
            return;
        }

        if (callable.kind() == TypedCallable.CallableKind.SECONDARY_CTOR) {
            InitEffectAnalyzer.verifyInit(this, tree, callable);
            return;
        }

        // PRIMARY_CTOR:
        CallableSummary converged = summaries.get(callable.id());
        CallableSummary verified =
                finalizeSummary(tree, callable, recomputeSummary(tree, callable, converged, true));
        TypedTypeDecl ownerTd = tree.typeDecl(callable.ownerTypeDeclId());
        TypeDescriptor node = ownerTd != null ? ownerTd.typeDescriptor() : null;
        boolean isValue = ownerTd != null && ownerTd.isValueClass();
        if (callable.body() != null) {
            InitEffectAnalyzer.verifyInitContract(
                    this, callable.initSpan(), node, isValue, callable.declaredEffects(), verified);
        } else if (isValue && node != null) {
            if (!converged.effects().isPure()) {
                host.effectDiagnostic(
                        "value class " + node.name + " constructor must be pure", callable.span());
            } else if (!converged.effects().isDeterministic()) {
                host.effectDiagnostic(
                        "value class " + node.name + " constructor must be deterministic",
                        callable.span());
            }
        }
    }

    private void recordAllCallEffects(TypedProgramTree tree) {
        Set<Integer> visitedCalls = new HashSet<>();
        for (TypedExpr stmt : tree.topLevelStatements()) {
            recordCallEffectsInExpr(tree, stmt, visitedCalls, false);
        }
        for (TypedTypeDecl td : tree.types()) {
            for (TypedExpr stmt : td.bodyStatements()) {
                recordCallEffectsInExpr(tree, stmt, visitedCalls, true);
            }
            for (TypedExpr stmt : td.staticStatements()) {
                recordCallEffectsInExpr(tree, stmt, visitedCalls, false);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            CallableSummary s = visibleSummaries.get(c.id());
            boolean ownerMutThis =
                    c.isConstructor()
                            || (s != null && s.effects().mutThis())
                            || c.declaredEffects().mutThis();
            for (TypedParam p : c.params()) {
                if (p.defaultValue() != null) {
                    recordCallEffectsInExpr(tree, p.defaultValue(), visitedCalls, ownerMutThis);
                }
            }
            if (c.body() != null) {
                recordCallEffectsInExpr(tree, c.body(), visitedCalls, ownerMutThis);
            }
        }
    }

    private static boolean isCallExpr(TypedExpr expr) {
        return expr instanceof TypedExpr.CallBabble
                || expr instanceof TypedExpr.CallMethod
                || expr instanceof TypedExpr.CallJava
                || expr instanceof TypedExpr.CallCollection
                || expr instanceof TypedExpr.CallSuper
                || expr instanceof TypedExpr.InvokeValue
                || expr instanceof TypedExpr.NewBabble
                || expr instanceof TypedExpr.ArrayNew
                || expr instanceof TypedExpr.CollectionNew;
    }

    private void recordCallEffectsInExpr(
            TypedProgramTree tree,
            TypedExpr expr,
            Set<Integer> visitedCalls,
            boolean ownerMutThis) {
        if (expr == null) {
            return;
        }
        if (isCallExpr(expr) && visitedCalls.add(expr.nodeId())) {
            CoreEffectAnalyzer probe =
                    new CoreEffectAnalyzer(
                            this,
                            tree,
                            CoreEffectAnalyzer.OwnerKind.PROBE,
                            null,
                            null,
                            expr.span(),
                            true,
                            List.of(),
                            ownerMutThis,
                            new boolean[0],
                            new boolean[0],
                            new boolean[0],
                            false,
                            false,
                            ParsedEffectPrefix.EMPTY,
                            Set.of(),
                            false);
            probe.evalIgnored(expr);
            boolean mutates =
                    probe.accum.mutThis
                            || probe.accum.deepMutThis
                            || !probe.accum.frameWriteOwners.isEmpty();
            EnumSet<Effect> effs = EnumSet.noneOf(Effect.class);
            if (probe.accum.hermetic) {
                if (!mutates) {
                    effs.add(Effect.PURE);
                }
                effs.add(Effect.HERMETIC);
            }
            if (probe.accum.deterministic) {
                effs.add(Effect.DETERMINISTIC);
            }
            if (probe.accum.nothrow) {
                effs.add(Effect.NOTHROW);
            }
            if (probe.accum.hermetic && !mutates) {
                EffectSet calleeFx = CalleeEffectResolver.resolve(this, tree, expr);
                if (calleeFx != null && calleeFx.isPure() && calleeFx.isDeterministic()) {
                    for (Effect alg : EffectSet.ALGEBRAIC_ORDER) {
                        if (calleeFx.has(alg)) {
                            effs.add(alg);
                        }
                    }
                }
            }
            EffectSet callFx =
                    EffectSet.ofInferred(
                            effs,
                            mutates,
                            false,
                            probe.accum.uniqueResult,
                            probe.accum.terminating);
            tree.lowering().setCallEffects(expr.nodeId(), callFx);
            host.loweringSink().onCallEffects(expr.astOrigin(), callFx);
        }
        TypedTreeWalk.forEachChild(
                expr, child -> recordCallEffectsInExpr(tree, child, visitedCalls, ownerMutThis));
    }

    static boolean[] allTrue(int n) {
        boolean[] b = new boolean[n];
        for (int i = 0; i < n; i++) {
            b[i] = true;
        }
        return b;
    }

    static boolean anyTrue(boolean[] arr) {
        for (boolean b : arr) {
            if (b) {
                return true;
            }
        }
        return false;
    }
}
