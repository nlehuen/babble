package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.effects.Effect;

/**
 * AST-free, reflection-free formal call contract and semilattice ({@code BIP052-D1}, {@code
 * BIP052-D3}, {@code BIP052-D4}, {@code BIP052-D16}, {@code BIP098-D3}).
 *
 * <p>Every call target in Babble (Babble function, method, overload, {@code recurse}, constructor,
 * core collection/array/range op, builtin, Java method/constructor/SAM) lowers to a single {@link
 * CallContract} and executes one uniform {@code CallTransfer.apply} transfer function.
 */
public record CallContract(
        EffectSet effects,
        boolean throwsJavaError,
        boolean explicitNothrow,
        boolean hasRuntimeCallCheck,
        boolean isJavaCall,
        Set<Object> frameReadOwners,
        Set<Object> frameWriteOwners,
        SlotMode receiverMode,
        SlotMode[] paramModes,
        boolean varArgs,
        List<CallbackClause> callbacks,
        ReturnRecipe returnRecipe,
        boolean localFreshRecvConfined,
        boolean keepFreshRecvOnEscape,
        boolean opaqueSlotStore,
        CallableSummary.ThisFieldFootprint thisFootprint) {

    public CallContract(
            EffectSet effects,
            boolean throwsJavaError,
            boolean explicitNothrow,
            boolean hasRuntimeCallCheck,
            boolean isJavaCall,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            SlotMode receiverMode,
            SlotMode[] paramModes,
            boolean varArgs,
            List<CallbackClause> callbacks,
            ReturnRecipe returnRecipe,
            boolean localFreshRecvConfined,
            boolean keepFreshRecvOnEscape,
            boolean opaqueSlotStore) {
        this(
                effects,
                throwsJavaError,
                explicitNothrow,
                hasRuntimeCallCheck,
                isJavaCall,
                frameReadOwners,
                frameWriteOwners,
                receiverMode,
                paramModes,
                varArgs,
                callbacks,
                returnRecipe,
                localFreshRecvConfined,
                keepFreshRecvOnEscape,
                opaqueSlotStore,
                null);
    }

    public CallContract(
            EffectSet effects,
            boolean throwsJavaError,
            boolean explicitNothrow,
            boolean hasRuntimeCallCheck,
            boolean isJavaCall,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            SlotMode receiverMode,
            SlotMode[] paramModes,
            boolean varArgs,
            List<CallbackClause> callbacks,
            ReturnRecipe returnRecipe,
            boolean localFreshRecvConfined) {
        this(
                effects,
                throwsJavaError,
                explicitNothrow,
                hasRuntimeCallCheck,
                isJavaCall,
                frameReadOwners,
                frameWriteOwners,
                receiverMode,
                paramModes,
                varArgs,
                callbacks,
                returnRecipe,
                localFreshRecvConfined,
                false,
                false);
    }

    /**
     * Uniform per-slot reference capability contract (Hierarchy 2, {@code BIP044}, {@code
     * BIP052-D16}, {@code BIP053-I2} §5.3 rule 10).
     *
     * <p>{@code mayWriteRef} is the 1-bit internal-aliasing summary: {@code false} when the callee
     * only writes primitive/deeply-immutable values into this slot's graph, preserving {@code
     * Ownership.UNIQUE} under havoc; {@code true} when it may write a reference (demoting out of
     * {@code UNIQUE}).
     */
    public record SlotMode(
            boolean mut,
            boolean shallow,
            boolean borrow,
            boolean unique,
            boolean read,
            boolean mayWriteRef) {

        public SlotMode {
            if (!mut) {
                shallow = false;
                mayWriteRef = false;
            }
        }

        public SlotMode(
                boolean mut, boolean shallow, boolean borrow, boolean unique, boolean read) {
            this(mut, shallow, borrow, unique, read, mut);
        }

        public static final SlotMode IMMUTABLE_BORROW =
                new SlotMode(false, false, true, false, false, false);
        public static final SlotMode CONST_BORROW =
                new SlotMode(false, false, true, false, true, false);
        public static final SlotMode MUT_BORROW =
                new SlotMode(true, false, true, false, true, true);
        public static final SlotMode SHALLOW_MUT =
                new SlotMode(true, true, true, false, true, true);
        public static final SlotMode SHARED_READ =
                new SlotMode(false, false, false, false, true, false);
        public static final SlotMode UNIQUE_CONSUME =
                new SlotMode(false, false, false, true, true, false);

        /** Pessimistic upper bound for an unknown/opaque callee slot (mutates, escapes, reads). */
        public static final SlotMode UNKNOWN = new SlotMode(true, false, false, false, true, true);

        public int mutRank() {
            return !mut ? 0 : (shallow ? 1 : 2);
        }

        /**
         * Derived law: a {@code frozen} value may enter a slot iff the slot neither mutates,
         * consumes ({@code unique}), nor escapes ({@code !borrow}) it.
         */
        public boolean allowsFrozen() {
            return !mut && !unique && borrow;
        }

        /** Derived law: a slot consumes a live {@code unique} variable on entry. */
        public boolean consumesUnique() {
            return unique && !borrow;
        }

        /** Maps this slot mode onto the 2×3 reference capability grid ({@code BIP053-D1}). */
        public Capability toCapability() {
            return Capability.of(
                    mut ? Capability.Mutability.MUT : Capability.Mutability.CONST,
                    unique
                            ? Capability.Ownership.UNIQUE
                            : (borrow
                                    ? Capability.Ownership.BORROWED
                                    : Capability.Ownership.SHARED));
        }

        /** Sound join when dispatching across a union/overload of candidate contracts. */
        public SlotMode join(SlotMode other) {
            int rank = Math.max(this.mutRank(), other.mutRank());
            return new SlotMode(
                    rank > 0,
                    rank == 1,
                    this.borrow && other.borrow,
                    this.unique || other.unique,
                    this.read || other.read,
                    this.mayWriteRef || other.mayWriteRef);
        }

        public static SlotMode[] fromArrays(
                boolean[] mut, boolean[] borrow, boolean[] unique, boolean[] read) {
            return fromArrays(mut, borrow, unique, read, null);
        }

        public static SlotMode[] fromArrays(
                boolean[] mut,
                boolean[] borrow,
                boolean[] unique,
                boolean[] read,
                boolean[] mayWriteRef) {
            int n = mut != null ? mut.length : 0;
            SlotMode[] out = new SlotMode[n];
            for (int i = 0; i < n; i++) {
                boolean m = mut[i];
                boolean b = borrow != null && i < borrow.length && borrow[i];
                boolean u = unique != null && i < unique.length && unique[i];
                boolean r = read == null || i >= read.length || read[i];
                boolean wr = (mayWriteRef != null && i < mayWriteRef.length) ? mayWriteRef[i] : m;
                out[i] = new SlotMode(m, false, b, u, r, wr);
            }
            return out;
        }

        public static boolean[] mutFlags(SlotMode[] modes) {
            boolean[] out = new boolean[modes.length];
            for (int i = 0; i < modes.length; i++) {
                out[i] = modes[i].mut();
            }
            return out;
        }

        public static boolean[] borrowFlags(SlotMode[] modes) {
            boolean[] out = new boolean[modes.length];
            for (int i = 0; i < modes.length; i++) {
                out[i] = modes[i].borrow();
            }
            return out;
        }

        public static boolean[] uniqueFlags(SlotMode[] modes) {
            boolean[] out = new boolean[modes.length];
            for (int i = 0; i < modes.length; i++) {
                out[i] = modes[i].unique();
            }
            return out;
        }

        public static boolean[] readFlags(SlotMode[] modes) {
            boolean[] out = new boolean[modes.length];
            for (int i = 0; i < modes.length; i++) {
                out[i] = modes[i].read();
            }
            return out;
        }
    }

    public enum CallbackInvocation {
        SYNCHRONOUS,
        RETAINED,
        SYNCHRONOUS_AND_RETAINED;

        public boolean isSynchronous() {
            return this == SYNCHRONOUS || this == SYNCHRONOUS_AND_RETAINED;
        }

        public boolean isRetained() {
            return this == RETAINED || this == SYNCHRONOUS_AND_RETAINED;
        }

        public CallbackInvocation join(CallbackInvocation other) {
            return this == other ? this : SYNCHRONOUS_AND_RETAINED;
        }
    }

    /** Where a higher-order function sends its callback's return value ({@code BIP052-D13}). */
    public sealed interface CallbackReturnSink {
        record Discarded() implements CallbackReturnSink {}

        record Returned() implements CallbackReturnSink {}

        record StoredIntoReceiver() implements CallbackReturnSink {}

        record StoredIntoParams(BitSet paramIndices) implements CallbackReturnSink {}

        record Escaped() implements CallbackReturnSink {}

        CallbackReturnSink DISCARDED = new Discarded();
        CallbackReturnSink RETURNED = new Returned();
        CallbackReturnSink STORED_INTO_RECEIVER = new StoredIntoReceiver();
        CallbackReturnSink ESCAPED = new Escaped();

        static CallbackReturnSink join(CallbackReturnSink a, CallbackReturnSink b) {
            if (a == null || a instanceof Discarded) {
                return b != null ? b : DISCARDED;
            }
            if (b == null || b instanceof Discarded) {
                return a;
            }
            if (a.equals(b)) {
                return a;
            }
            if (a instanceof StoredIntoParams pa && b instanceof StoredIntoParams pb) {
                BitSet merged = (BitSet) pa.paramIndices().clone();
                merged.or(pb.paramIndices());
                return new StoredIntoParams(merged);
            }
            return ESCAPED;
        }
    }

    /** Caller provenance flowing into each formal argument {@code m} of a synchronous callback. */
    public record CallbackArgFlow(
            long[] paramMasks, boolean[] thisFlow, boolean[] extFlow, boolean[] recvElemFlow) {
        public static final CallbackArgFlow NONE =
                new CallbackArgFlow(new long[0], new boolean[0], new boolean[0], new boolean[0]);

        public static CallbackArgFlow recvElements(int arity) {
            boolean[] re = new boolean[arity];
            Arrays.fill(re, true);
            return new CallbackArgFlow(new long[arity], new boolean[arity], new boolean[arity], re);
        }

        public int arity() {
            return Math.max(
                    Math.max(paramMasks.length, thisFlow.length),
                    Math.max(extFlow.length, recvElemFlow.length));
        }

        public CallbackArgFlow join(CallbackArgFlow other) {
            if (other == null || other.arity() == 0) {
                return this;
            }
            if (this.arity() == 0) {
                return other;
            }
            int len = Math.max(this.arity(), other.arity());
            long[] pm = new long[len];
            boolean[] tf = new boolean[len];
            boolean[] ef = new boolean[len];
            boolean[] rf = new boolean[len];
            for (int i = 0; i < len; i++) {
                pm[i] =
                        (i < paramMasks.length ? paramMasks[i] : 0L)
                                | (i < other.paramMasks.length ? other.paramMasks[i] : 0L);
                tf[i] =
                        (i < thisFlow.length && thisFlow[i])
                                || (i < other.thisFlow.length && other.thisFlow[i]);
                ef[i] =
                        (i < extFlow.length && extFlow[i])
                                || (i < other.extFlow.length && other.extFlow[i]);
                rf[i] =
                        (i < recvElemFlow.length && recvElemFlow[i])
                                || (i < other.recvElemFlow.length && other.recvElemFlow[i]);
            }
            return new CallbackArgFlow(pm, tf, ef, rf);
        }
    }

    /** AST-free summary of a curated axiom contract that a retained callback must satisfy. */
    public record RetainedContract(
            String keeperLabel,
            String contractOwnerName,
            String contractMethodName,
            EffectSet requiredEffects,
            boolean allowMutReceiver) {}

    /**
     * Unified callback contract subsuming {@code fn calling f}, {@link SymbolicEffectSummary}, and
     * Java SAM callbacks ({@code BIP052-D3}).
     */
    public record CallbackClause(
            int paramIndex,
            CallbackInvocation invocation,
            boolean explicitForwarding,
            CallbackArgFlow argFlow,
            CallbackReturnSink returnSink,
            RetainedContract retainedContract) {

        public CallbackClause join(CallbackClause other) {
            CallbackArgFlow mergedFlow =
                    argFlow == null
                            ? other.argFlow
                            : (other.argFlow == null ? argFlow : argFlow.join(other.argFlow));
            RetainedContract mergedRet =
                    retainedContract == null
                            ? other.retainedContract
                            : (other.retainedContract == null
                                    ? retainedContract
                                    : (other.retainedContract.requiredEffects().isDeterministic()
                                                    && !retainedContract
                                                            .requiredEffects()
                                                            .isDeterministic()
                                            ? other.retainedContract
                                            : retainedContract));
            return new CallbackClause(
                    paramIndex,
                    invocation.join(other.invocation),
                    explicitForwarding || other.explicitForwarding,
                    mergedFlow,
                    CallbackReturnSink.join(returnSink, other.returnSink),
                    mergedRet);
        }
    }

    /** Sealed algebraic recipe for computing a call's return {@code ValueRef}. */
    public sealed interface ReturnRecipe {
        record Immutable() implements ReturnRecipe {}

        record Fresh(
                BitSet absorbedArgs,
                boolean absorbRecv,
                boolean skipBorrowedImmutableElemContainers,
                boolean aliasesElements)
                implements ReturnRecipe {
            public Fresh(
                    BitSet absorbedArgs,
                    boolean absorbRecv,
                    boolean skipBorrowedImmutableElemContainers) {
                this(absorbedArgs, absorbRecv, skipBorrowedImmutableElemContainers, false);
            }
        }

        record CursorView() implements ReturnRecipe {}

        record BorrowView() implements ReturnRecipe {}

        record Projection(
                boolean fromRecv,
                BitSet fromArgs,
                String literalIndexSegment,
                boolean preserveUniqueWhenNoArgs)
                implements ReturnRecipe {}

        record SummaryFlow(
                boolean known,
                boolean returnThis,
                BitSet returnParams,
                boolean returnExternal,
                Set<Object> returnedFrameLocals,
                boolean purePreserveFresh,
                Capability constBackedCursorCap)
                implements ReturnRecipe {
            public SummaryFlow(
                    boolean known,
                    boolean returnThis,
                    BitSet returnParams,
                    boolean returnExternal,
                    Set<Object> returnedFrameLocals,
                    boolean purePreserveFresh) {
                this(
                        known,
                        returnThis,
                        returnParams,
                        returnExternal,
                        returnedFrameLocals,
                        purePreserveFresh,
                        null);
            }
        }

        record External(boolean joinRecv, BitSet joinArgs) implements ReturnRecipe {}

        ReturnRecipe IMMUTABLE = new Immutable();
        ReturnRecipe CURSOR_VIEW = new CursorView();
        ReturnRecipe BORROW_VIEW = new BorrowView();
        ReturnRecipe OPAQUE_EXTERNAL = new External(true, new BitSet(0));

        static ReturnRecipe join(ReturnRecipe a, ReturnRecipe b) {
            if (a instanceof Immutable) {
                return b;
            }
            if (b instanceof Immutable || a.equals(b)) {
                return a;
            }
            if (a instanceof Fresh fa && b instanceof Fresh fb) {
                BitSet merged = (BitSet) fa.absorbedArgs().clone();
                merged.or(fb.absorbedArgs());
                return new Fresh(
                        merged,
                        fa.absorbRecv() || fb.absorbRecv(),
                        fa.skipBorrowedImmutableElemContainers()
                                && fb.skipBorrowedImmutableElemContainers(),
                        fa.aliasesElements() || fb.aliasesElements());
            }
            if (a instanceof Projection pa && b instanceof Projection pb) {
                BitSet merged = (BitSet) pa.fromArgs().clone();
                merged.or(pb.fromArgs());
                String seg =
                        Objects.equals(pa.literalIndexSegment(), pb.literalIndexSegment())
                                ? pa.literalIndexSegment()
                                : null;
                return new Projection(
                        pa.fromRecv() || pb.fromRecv(),
                        merged,
                        seg,
                        pa.preserveUniqueWhenNoArgs() && pb.preserveUniqueWhenNoArgs());
            }
            if (a instanceof SummaryFlow sa && b instanceof SummaryFlow sb) {
                BitSet merged = (BitSet) sa.returnParams().clone();
                merged.or(sb.returnParams());
                Set<Object> locals = Collections.newSetFromMap(new IdentityHashMap<>());
                locals.addAll(sa.returnedFrameLocals());
                locals.addAll(sb.returnedFrameLocals());
                Capability cursorCap =
                        sa.constBackedCursorCap() == null
                                ? sb.constBackedCursorCap()
                                : (sb.constBackedCursorCap() == null
                                        ? sa.constBackedCursorCap()
                                        : Capability.join(
                                                sa.constBackedCursorCap(),
                                                sb.constBackedCursorCap()));
                return new SummaryFlow(
                        sa.known() && sb.known(),
                        sa.returnThis() || sb.returnThis(),
                        merged,
                        sa.returnExternal() || sb.returnExternal(),
                        locals,
                        sa.purePreserveFresh() && sb.purePreserveFresh(),
                        cursorCap);
            }
            BitSet args = new BitSet();
            boolean recv = collectMentioned(a, args) | collectMentioned(b, args);
            return new External(recv, args);
        }

        private static boolean collectMentioned(ReturnRecipe r, BitSet args) {
            return switch (r) {
                case Immutable ignored -> false;
                case Fresh f -> {
                    args.or(f.absorbedArgs());
                    yield f.absorbRecv();
                }
                case CursorView ignored -> true;
                case BorrowView ignored -> true;
                case Projection p -> {
                    args.or(p.fromArgs());
                    yield p.fromRecv();
                }
                case SummaryFlow s -> {
                    args.or(s.returnParams());
                    yield s.returnThis() || !s.known();
                }
                case External e -> {
                    args.or(e.joinArgs());
                    yield e.joinRecv();
                }
            };
        }
    }

    public SlotMode paramModeFor(int slotIndex) {
        if (paramModes.length == 0) {
            return SlotMode.SHARED_READ;
        }
        if (slotIndex < 0) {
            return SlotMode.SHARED_READ;
        }
        if (slotIndex < paramModes.length) {
            return paramModes[slotIndex];
        }
        return varArgs ? paramModes[paramModes.length - 1] : SlotMode.SHARED_READ;
    }

    /** Pessimistic top contract for unknown/opaque callees ({@code BIP052-D4}). */
    public static CallContract unknown(boolean hasReceiver, int arity) {
        SlotMode[] pModes = new SlotMode[arity];
        Arrays.fill(pModes, SlotMode.UNKNOWN);
        BitSet allArgs = new BitSet(arity);
        if (arity > 0) {
            allArgs.set(0, arity);
        }
        EffectSet topEffects =
                EffectSet.ofInferred(
                        EnumSet.noneOf(Effect.class), hasReceiver, false, false, false);
        return new CallContract(
                topEffects,
                true,
                false,
                false,
                false,
                Set.of(),
                Set.of(),
                hasReceiver ? SlotMode.UNKNOWN : null,
                pModes,
                false,
                List.of(),
                new ReturnRecipe.External(hasReceiver, allArgs),
                false);
    }

    /** Sound join on the {@code CallContract} semilattice (for union/overloaded callees). */
    public CallContract join(CallContract other) {
        EffectSet joinedFx = joinEffects(this.effects, other.effects);
        SlotMode joinedRecv =
                this.receiverMode == null
                        ? other.receiverMode
                        : (other.receiverMode == null
                                ? this.receiverMode
                                : this.receiverMode.join(other.receiverMode));
        int maxArity = Math.max(this.paramModes.length, other.paramModes.length);
        SlotMode[] joinedParams = new SlotMode[maxArity];
        for (int i = 0; i < maxArity; i++) {
            SlotMode a = i < this.paramModes.length ? this.paramModes[i] : this.paramModeFor(i);
            SlotMode b = i < other.paramModes.length ? other.paramModes[i] : other.paramModeFor(i);
            joinedParams[i] = a.join(b);
        }
        Set<Object> reads = unionIdentity(this.frameReadOwners, other.frameReadOwners);
        Set<Object> writes = unionIdentity(this.frameWriteOwners, other.frameWriteOwners);
        List<CallbackClause> mergedCbs = joinCallbacks(this.callbacks, other.callbacks);
        return new CallContract(
                joinedFx,
                this.throwsJavaError || other.throwsJavaError,
                this.explicitNothrow && other.explicitNothrow,
                this.hasRuntimeCallCheck || other.hasRuntimeCallCheck,
                this.isJavaCall && other.isJavaCall,
                reads,
                writes,
                joinedRecv,
                joinedParams,
                this.varArgs || other.varArgs,
                mergedCbs,
                ReturnRecipe.join(this.returnRecipe, other.returnRecipe),
                this.localFreshRecvConfined && other.localFreshRecvConfined,
                this.keepFreshRecvOnEscape && other.keepFreshRecvOnEscape,
                this.opaqueSlotStore && other.opaqueSlotStore,
                (this.thisFootprint != null && other.thisFootprint != null)
                        ? CallableSummary.ThisFieldFootprint.join(
                                this.thisFootprint, other.thisFootprint)
                        : null);
    }

    public static EffectSet joinEffects(EffectSet a, EffectSet b) {
        EnumSet<Effect> kept = EffectSet.copySet(a.effects());
        kept.retainAll(b.effects());
        boolean mutThis = a.mutThis() || b.mutThis();
        boolean borrowThis = a.borrowThis() && b.borrowThis();
        boolean uniqueResult = a.uniqueResult() && b.uniqueResult();
        boolean terminating = a.terminating() && b.terminating();
        if (mutThis) {
            kept.remove(Effect.PURE);
        }
        return EffectSet.ofInferred(kept, mutThis, borrowThis, uniqueResult, terminating);
    }

    private static Set<Object> unionIdentity(Set<Object> a, Set<Object> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        Set<Object> out = new HashSet<>(a);
        out.addAll(b);
        return out;
    }

    private static List<CallbackClause> joinCallbacks(
            List<CallbackClause> a, List<CallbackClause> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        Map<Integer, CallbackClause> byIdx = new HashMap<>();
        for (CallbackClause c : a) {
            byIdx.merge(c.paramIndex(), c, CallbackClause::join);
        }
        for (CallbackClause c : b) {
            byIdx.merge(c.paramIndex(), c, CallbackClause::join);
        }
        List<CallbackClause> out = new ArrayList<>(byIdx.values());
        out.sort((x, y) -> Integer.compare(x.paramIndex(), y.paramIndex()));
        return List.copyOf(out);
    }
}
