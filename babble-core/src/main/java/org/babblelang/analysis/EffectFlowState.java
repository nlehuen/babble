package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.typed.StructuredFlow;

/**
 * AST-free, reflection-free lifetime-separated state of a single intra-procedural effect walk
 * ({@code BIP052-D6}, {@code BIP052-I1}).
 *
 * <p>Replaces the ~35 tangled mutable fields formerly held directly on {@link EffectBodyWalker}
 * with four explicit sub-objects:
 *
 * <ol>
 *   <li>{@link CallableConfig}: immutable configuration fixed for the callable being walked.
 *   <li>{@link FlowEnv}: flow-sensitive alias/ownership environment and control-flow stacks.
 *   <li>{@link EffectAccum}: monotone summary accumulator widened across the body.
 *   <li>{@link SymbolicFlowBuilder}: parametric higher-order callback flow matrices ({@code
 *       BIP027-I4}).
 * </ol>
 */
final class EffectFlowState {

    /** Immutable callable configuration for one effect walk. */
    record CallableConfig(
            Object ownerKey,
            List<Object> paramKeys,
            Map<Object, Integer> paramIndex,
            String[] paramNames,
            boolean[] paramDeclaredShared,
            boolean[] paramDeclaredUnique,
            boolean[] paramInCalling,
            boolean inferMut,
            boolean isFunctionLiteral,
            boolean isFunctionOrInit,
            boolean isAxiom,
            boolean explicitVolatile,
            boolean explicitSharedThis,
            boolean constrainedPureOrHermetic,
            Set<Integer> forwardedParams,
            Map<Object, Integer> pseudoForwarded,
            Map<Integer, String> pseudoForwardedNames,
            Set<Object> frameChain,
            Set<Object> callingFrameChain,
            boolean trackSymbolic,
            boolean emitDiagnostics,
            boolean verifyCasePurity) {

        int paramCount() {
            return paramKeys.size();
        }

        String paramName(int index) {
            return index >= 0 && index < paramNames.length ? paramNames[index] : ("#" + index);
        }

        String pseudoForwardedName(int bit) {
            return pseudoForwardedNames.get(bit);
        }
    }

    static final class ActiveForLoop {
        final Reachability.Origin iterableOrigin;
        boolean mutated;

        ActiveForLoop(Reachability.Origin iterableOrigin) {
            this.iterableOrigin = iterableOrigin;
        }
    }

    static final class TryFrame {
        final int level;
        final Object catchClauses;
        final Reachability.Origin[] caughtOrigins;
        final StructuredFlow.TryScope<Map<Object, Reachability.Origin>> scope;
        Reachability.Origin nonLocalStoredOrigins;
        boolean hadLocalThrow;
        boolean hadEscapingThrow;
        boolean hadEscapingJavaError;

        TryFrame(
                int level,
                Object catchClauses,
                int catchCount,
                StructuredFlow.TryScope<Map<Object, Reachability.Origin>> scope) {
            this.level = level;
            this.catchClauses = catchClauses;
            this.caughtOrigins = new Reachability.Origin[catchCount];
            this.scope = scope;
        }
    }

    /** Flow-sensitive alias/ownership environment and active loop/try/branch stacks. */
    static final class FlowEnv {
        static final StructuredFlow.Domain<Map<Object, Reachability.Origin>> ENV_DOMAIN =
                new StructuredFlow.Domain<>() {
                    @Override
                    public Map<Object, Reachability.Origin> join(
                            Map<Object, Reachability.Origin> a,
                            Map<Object, Reachability.Origin> b) {
                        return mergeEnvs(a, b);
                    }

                    @Override
                    public Map<Object, Reachability.Origin> copy(
                            Map<Object, Reachability.Origin> state) {
                        return new HashMap<>(state);
                    }

                    @Override
                    public Map<Object, Reachability.Origin> widen(
                            Map<Object, Reachability.Origin> prev,
                            Map<Object, Reachability.Origin> next,
                            int iteration) {
                        return iteration < 2 ? mergeEnvs(prev, next) : widenEnvs(prev, next);
                    }

                    @Override
                    public boolean same(
                            Map<Object, Reachability.Origin> a,
                            Map<Object, Reachability.Origin> b) {
                        return envsEqual(a, b);
                    }
                };

        Map<Object, Reachability.Origin> env = new HashMap<>();
        final StructuredFlow<Map<Object, Reachability.Origin>> structured =
                new StructuredFlow<>(ENV_DOMAIN);
        final List<ActiveForLoop> activeForIterables = new ArrayList<>();
        final Deque<Reachability.Origin[]> loopBreakOrigins = new ArrayDeque<>();
        final Set<Object> readOnlyNarrowedKeys = new HashSet<>();
        final Map<Reachability.Origin, Reachability.Origin> uniqueBranchJoins =
                new IdentityHashMap<>();
        final Deque<TryFrame> activeTryStack = new ArrayDeque<>();
        int deepestThrowEscapeLevel = Integer.MAX_VALUE;
        boolean constructingSelf;
        Object discardedExprKey;

        Map<Object, Reachability.Origin> snapshot() {
            return new HashMap<>(env);
        }

        void restore(Map<Object, Reachability.Origin> saved) {
            this.env = new HashMap<>(saved);
        }

        void recordActiveTryUnwinds() {
            structured.mayThrow(env);
        }

        void recordStoredInActiveTry(Reachability.Origin flat) {
            if (activeTryStack.isEmpty() || flat == null || flat == Reachability.Origin.IMMUTABLE) {
                return;
            }
            for (TryFrame frame : activeTryStack) {
                frame.nonLocalStoredOrigins =
                        frame.nonLocalStoredOrigins == null
                                ? flat
                                : frame.nonLocalStoredOrigins.join(flat);
            }
        }

        static Map<Object, Reachability.Origin> mergeEnvs(
                Map<Object, Reachability.Origin> a, Map<Object, Reachability.Origin> b) {
            Map<Object, Reachability.Origin> out = new HashMap<>();
            Set<Object> keys = new HashSet<>(a.keySet());
            keys.addAll(b.keySet());
            for (Object k : keys) {
                Reachability.Origin oa = a.get(k);
                Reachability.Origin ob = b.get(k);
                if (oa == null) {
                    out.put(k, ob);
                } else if (ob == null) {
                    out.put(k, oa);
                } else {
                    out.put(k, oa.join(ob));
                }
            }
            return out;
        }

        static Map<Object, Reachability.Origin> widenEnvs(
                Map<Object, Reachability.Origin> a, Map<Object, Reachability.Origin> b) {
            Map<Object, Reachability.Origin> out = new HashMap<>();
            Set<Object> keys = new HashSet<>(a.keySet());
            keys.addAll(b.keySet());
            for (Object k : keys) {
                Reachability.Origin oa = a.get(k);
                Reachability.Origin ob = b.get(k);
                if (oa == null) {
                    out.put(k, ob);
                } else if (ob == null) {
                    out.put(k, oa);
                } else {
                    out.put(k, oa.widen(ob));
                }
            }
            return out;
        }

        static boolean envsEqual(
                Map<Object, Reachability.Origin> a, Map<Object, Reachability.Origin> b) {
            if (a.size() != b.size()) {
                return false;
            }
            for (Map.Entry<Object, Reachability.Origin> e : a.entrySet()) {
                if (!Objects.equals(e.getValue(), b.get(e.getKey()))) {
                    return false;
                }
            }
            return true;
        }
    }

    /** Monotone summary accumulator widened across the callable body. */
    static final class EffectAccum {
        boolean hermetic = true;
        boolean deterministic = true;
        boolean nothrow = true;
        boolean throwsJavaError;
        boolean uniqueResult = true;
        boolean terminating;
        boolean mutThis;
        boolean deepMutThis;
        boolean borrowThis;
        boolean readsThis;
        final boolean[] mutParams;
        final boolean[] borrowParams;
        final boolean[] uniqueParams;
        final boolean[] readParams;
        final BitSet returnParams = new BitSet();
        boolean returnThis;
        boolean returnExternal;
        final BitSet ctorStoredParams = new BitSet();
        boolean stmtHasSideEffect;
        boolean stmtHasError;
        final Set<Object> frameReadOwners = new HashSet<>();
        final Set<Object> frameWriteOwners = new HashSet<>();
        final Map<Object, Boolean> mutatedOuterDecls = new HashMap<>();
        final Set<Object> escapedOuterDecls = new HashSet<>();

        EffectAccum(
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                boolean mutThis,
                boolean borrowThis,
                boolean terminating) {
            this.mutParams = mutParams;
            this.borrowParams = borrowParams;
            this.uniqueParams = uniqueParams;
            this.readParams = new boolean[mutParams.length];
            this.mutThis = mutThis;
            this.borrowThis = borrowThis;
            this.terminating = terminating;
        }

        void applyEffects(EffectSet callee) {
            if (!callee.isHermetic()) {
                hermetic = false;
            }
            if (!callee.isDeterministic()) {
                deterministic = false;
            }
            if (!callee.isNothrow()) {
                nothrow = false;
            }
            if (!callee.terminating()) {
                terminating = false;
            }
        }

        void applyFrameOwners(
                CallableConfig config,
                Set<Object> readOwners,
                Set<Object> writeOwners,
                EffectDiagnosticPort port) {
            for (Object readOwner : readOwners) {
                if (readOwner != config.ownerKey()) {
                    if (config.frameChain().contains(readOwner)) {
                        frameReadOwners.add(readOwner);
                    } else {
                        deterministic = false;
                    }
                }
            }
            for (Object writeOwner : writeOwners) {
                stmtHasSideEffect = true;
                port.checkCaseFrameWrite(null);
                if (writeOwner != config.ownerKey()) {
                    if (config.frameChain().contains(writeOwner)) {
                        frameWriteOwners.add(writeOwner);
                    } else {
                        hermetic = false;
                        deterministic = false;
                    }
                }
            }
        }
    }

    /**
     * Parametric higher-order callback flow accumulator ({@code BIP027-I4}, {@code BIP052-D13}).
     */
    static final class SymbolicFlowBuilder {
        final boolean enabled;
        final BitSet calledCallbacks = new BitSet();
        final long[][] symParamFlow;
        final boolean[][] symThisFlow;
        final boolean[][] symExtFlow;
        final CallContract.CallbackReturnSink[] returnSinks;
        final Object[] callbackReturnTokens;
        final Map<Object, Integer> callbackReturnKeys = new IdentityHashMap<>();

        SymbolicFlowBuilder(boolean enabled, int paramCount) {
            this.enabled = enabled;
            this.symParamFlow = enabled ? new long[paramCount][] : null;
            this.symThisFlow = enabled ? new boolean[paramCount][] : null;
            this.symExtFlow = enabled ? new boolean[paramCount][] : null;
            this.returnSinks = new CallContract.CallbackReturnSink[paramCount];
            Arrays.fill(this.returnSinks, CallContract.CallbackReturnSink.DISCARDED);
            this.callbackReturnTokens = new Object[paramCount];
        }

        Reachability.Origin freshCallbackReturnOrigin(
                int cbIdx, boolean uniqueResult, boolean immutable) {
            if (immutable || cbIdx < 0 || cbIdx >= returnSinks.length) {
                return Reachability.Origin.IMMUTABLE;
            }
            Object token = callbackReturnTokens[cbIdx];
            if (token == null) {
                token = new Object();
                callbackReturnTokens[cbIdx] = token;
                callbackReturnKeys.put(token, cbIdx);
            }
            return new Reachability.Origin(
                    new BitSet(0),
                    false,
                    false,
                    uniqueResult,
                    uniqueResult ? Reachability.Provenance.EMPTY : null,
                    false,
                    null,
                    Set.of(token),
                    Set.of(new Reachability.PathKey(token, List.of())),
                    Set.of());
        }

        void recordCallbackReturnSink(int cbIdx, CallContract.CallbackReturnSink sink) {
            if (cbIdx < 0 || cbIdx >= returnSinks.length || sink == null) {
                return;
            }
            returnSinks[cbIdx] = CallContract.CallbackReturnSink.join(returnSinks[cbIdx], sink);
        }

        boolean recordOriginSink(Reachability.Origin value, CallContract.CallbackReturnSink sink) {
            if (callbackReturnKeys.isEmpty()
                    || value == null
                    || value == Reachability.Origin.IMMUTABLE) {
                return false;
            }
            boolean matched = false;
            for (Object k : value.directKeys) {
                Integer cbIdx = callbackReturnKeys.get(k);
                if (cbIdx != null) {
                    recordCallbackReturnSink(cbIdx, sink);
                    matched = true;
                }
            }
            for (Reachability.PathKey pk : value.allReachablePaths()) {
                Integer cbIdx = callbackReturnKeys.get(pk.root());
                if (cbIdx != null) {
                    recordCallbackReturnSink(cbIdx, sink);
                    matched = true;
                }
            }
            return matched;
        }

        boolean hasNonDiscardedReturnSinks() {
            for (CallContract.CallbackReturnSink s : returnSinks) {
                if (s != null && !(s instanceof CallContract.CallbackReturnSink.Discarded)) {
                    return true;
                }
            }
            return false;
        }

        void recordCallbackArgFlow(int cbIdx, int slotIdx, Reachability.Origin argOrigin) {
            if (!enabled || cbIdx < 0 || cbIdx >= symParamFlow.length || slotIdx < 0) {
                return;
            }
            calledCallbacks.set(cbIdx);
            ensureFlowCapacity(cbIdx, slotIdx + 1);
            if (argOrigin == null || argOrigin == Reachability.Origin.IMMUTABLE) {
                return;
            }
            Reachability.Origin flat = argOrigin.flattenElements();
            long mask = 0L;
            for (int p = flat.params.nextSetBit(0);
                    p >= 0 && p < 64;
                    p = flat.params.nextSetBit(p + 1)) {
                mask |= (1L << p);
            }
            symParamFlow[cbIdx][slotIdx] |= mask;
            if (flat.aliasesThis) {
                symThisFlow[cbIdx][slotIdx] = true;
            }
            if (flat.external) {
                symExtFlow[cbIdx][slotIdx] = true;
            }
        }

        private void ensureFlowCapacity(int cbIdx, int minSlots) {
            if (symParamFlow[cbIdx] == null || symParamFlow[cbIdx].length < minSlots) {
                symParamFlow[cbIdx] =
                        symParamFlow[cbIdx] == null
                                ? new long[minSlots]
                                : Arrays.copyOf(symParamFlow[cbIdx], minSlots);
                symThisFlow[cbIdx] =
                        symThisFlow[cbIdx] == null
                                ? new boolean[minSlots]
                                : Arrays.copyOf(symThisFlow[cbIdx], minSlots);
                symExtFlow[cbIdx] =
                        symExtFlow[cbIdx] == null
                                ? new boolean[minSlots]
                                : Arrays.copyOf(symExtFlow[cbIdx], minSlots);
            }
        }

        SymbolicEffectSummary build(
                EffectChecker.CallableSummary residual, EffectSet[] defaultCbEffects) {
            return new SymbolicEffectSummary(
                    residual,
                    false,
                    residual.effects(),
                    residual.mutParams().clone(),
                    residual.borrowParams().clone(),
                    residual.readParams().clone(),
                    residual.readsThis(),
                    (BitSet) calledCallbacks.clone(),
                    defaultCbEffects,
                    symParamFlow,
                    symThisFlow,
                    symExtFlow,
                    returnSinks.clone());
        }
    }

    final CallableConfig config;
    final FlowEnv flow = new FlowEnv();
    final EffectAccum accum;
    final SymbolicFlowBuilder symbolic;

    EffectFlowState(
            CallableConfig config,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean mutThis,
            boolean borrowThis,
            boolean terminating) {
        this.config = config;
        this.accum =
                new EffectAccum(
                        mutParams, borrowParams, uniqueParams, mutThis, borrowThis, terminating);
        this.symbolic = new SymbolicFlowBuilder(config.trackSymbolic(), config.paramCount());
    }
}
