package org.babblelang.analysis.effects;

import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.Capability;

/**
 * AST-free, reflection-free capture provenance carried on closure and bound-method {@link
 * AliasHeapModel.HeapNode}s ({@code BIP052-D2}, {@code BIP052-D12}, {@code BIP053-I2} §5.3 rules 2
 * & 9).
 */
public record CaptureInfo(
        Set<CaptureInfo.CapturedSlot> slots,
        Set<Object> frameReadOwners,
        Set<Object> frameWriteOwners,
        Map<Object, CaptureInfo.AssignedVarEffect> assignedVars) {

    public static final CaptureInfo NONE = new CaptureInfo(Set.of(), Set.of(), Set.of(), Map.of());

    public CaptureInfo {
        slots = slots == null || slots.isEmpty() ? Set.of() : Set.copyOf(slots);
        frameReadOwners =
                frameReadOwners == null || frameReadOwners.isEmpty()
                        ? Set.of()
                        : Set.copyOf(frameReadOwners);
        frameWriteOwners =
                frameWriteOwners == null || frameWriteOwners.isEmpty()
                        ? Set.of()
                        : Set.copyOf(frameWriteOwners);
        assignedVars =
                assignedVars == null || assignedVars.isEmpty()
                        ? Map.of()
                        : Collections.unmodifiableMap(new LinkedHashMap<>(assignedVars));
    }

    /**
     * Per-binding capture entry on a callable node ({@code BIP052-D2}, {@code BIP053} §5.3 rule 9).
     *
     * <p>The {@code (mut, shallow)} mode forms a 3-element total order: {@code readOnly (0) <
     * shallowMut (1) < deepMut (2)}; {@code shallow} is normalized to {@code false} whenever {@code
     * !mut}. For captured {@code var} bindings, {@link #varBinding()} is non-null so call sites
     * resolve against the current {@code FlowEnv} rather than creation-time targets alone.
     */
    public record CapturedSlot(
            Set<AliasHeapModel.NodeId> targetNodes,
            Object varBinding,
            boolean mut,
            boolean shallow,
            Capability capability,
            String label) {

        public CapturedSlot {
            targetNodes =
                    targetNodes == null || targetNodes.isEmpty()
                            ? Set.of()
                            : Set.copyOf(targetNodes);
            if (!mut) {
                shallow = false;
            }
            capability = capability != null ? capability : Capability.CONST_BORROWED;
        }

        public CapturedSlot(
                Set<AliasHeapModel.NodeId> targetNodes,
                boolean mut,
                boolean shallow,
                Capability capability,
                String label) {
            this(targetNodes, null, mut, shallow, capability, label);
        }

        public CapturedSlot(
                Set<AliasHeapModel.NodeId> targetNodes,
                boolean mut,
                boolean shallow,
                Capability capability) {
            this(targetNodes, null, mut, shallow, capability, null);
        }

        public boolean guaranteesDeepImmutability() {
            return capability.guaranteesDeepImmutability();
        }

        public boolean isBorrowed() {
            return capability.isBorrowed();
        }

        public int modeRank() {
            return !mut ? 0 : (shallow ? 1 : 2);
        }

        public Object mergeKey() {
            return varBinding != null ? varBinding : targetNodes;
        }

        public CapturedSlot mergeSameKey(CapturedSlot other) {
            int rank = Math.max(this.modeRank(), other.modeRank());
            Set<AliasHeapModel.NodeId> mergedNodes =
                    unionNodes(this.targetNodes, other.targetNodes);
            String mergedLabel =
                    this.label == null
                            ? other.label
                            : (other.label == null
                                    ? this.label
                                    : (this.label.compareTo(other.label) <= 0
                                            ? this.label
                                            : other.label));
            return new CapturedSlot(
                    mergedNodes,
                    this.varBinding,
                    rank > 0,
                    rank == 1,
                    Capability.join(this.capability, other.capability),
                    mergedLabel);
        }

        public CapturedSlot remapNode(AliasHeapModel.NodeId from, AliasHeapModel.NodeId to) {
            if (!targetNodes.contains(from)) {
                return this;
            }
            Set<AliasHeapModel.NodeId> updated = new HashSet<>(targetNodes.size());
            for (AliasHeapModel.NodeId n : targetNodes) {
                updated.add(n.equals(from) ? to : n);
            }
            return new CapturedSlot(updated, varBinding, mut, shallow, capability, label);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof CapturedSlot that
                    && mut == that.mut
                    && shallow == that.shallow
                    && capability == that.capability
                    && Objects.equals(varBinding, that.varBinding)
                    && targetNodes.equals(that.targetNodes);
        }

        @Override
        public int hashCode() {
            return Objects.hash(targetNodes, varBinding, mut, shallow, capability);
        }
    }

    /**
     * Summary of values a closure may assign to an outer captured {@code var} binding ({@code
     * BIP053} §5.3 rules 2 & 9).
     */
    public record AssignedVarEffect(
            Object varBinding,
            BitSet closureParamIndices,
            Set<Object> outerBindings,
            boolean assignsThis,
            boolean assignsExternal,
            boolean assignsFresh) {

        public AssignedVarEffect {
            Objects.requireNonNull(varBinding, "varBinding");
            closureParamIndices =
                    closureParamIndices == null
                            ? new BitSet(0)
                            : (BitSet) closureParamIndices.clone();
            outerBindings =
                    outerBindings == null || outerBindings.isEmpty()
                            ? Set.of()
                            : Set.copyOf(outerBindings);
        }

        public AssignedVarEffect join(AssignedVarEffect other) {
            BitSet params = (BitSet) this.closureParamIndices.clone();
            params.or(other.closureParamIndices);
            Set<Object> outers = unionObjects(this.outerBindings, other.outerBindings);
            return new AssignedVarEffect(
                    this.varBinding,
                    params,
                    outers,
                    this.assignsThis || other.assignsThis,
                    this.assignsExternal || other.assignsExternal,
                    this.assignsFresh || other.assignsFresh);
        }
    }

    public boolean isEmpty() {
        return slots.isEmpty()
                && frameReadOwners.isEmpty()
                && frameWriteOwners.isEmpty()
                && assignedVars.isEmpty();
    }

    public static CaptureInfo of(
            List<CapturedSlot> rawSlots,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners) {
        return of(rawSlots, frameReadOwners, frameWriteOwners, Map.of());
    }

    public static CaptureInfo of(
            List<CapturedSlot> rawSlots,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            Map<Object, AssignedVarEffect> assignedVars) {
        Map<Object, CapturedSlot> byKey = new HashMap<>();
        if (rawSlots != null) {
            for (CapturedSlot s : rawSlots) {
                if (s != null) {
                    byKey.merge(s.mergeKey(), s, CapturedSlot::mergeSameKey);
                }
            }
        }
        Set<CapturedSlot> normSlots = byKey.isEmpty() ? Set.of() : Set.copyOf(byKey.values());
        Set<Object> reads =
                frameReadOwners == null || frameReadOwners.isEmpty()
                        ? Set.of()
                        : Set.copyOf(frameReadOwners);
        Set<Object> writes =
                frameWriteOwners == null || frameWriteOwners.isEmpty()
                        ? Set.of()
                        : Set.copyOf(frameWriteOwners);
        Map<Object, AssignedVarEffect> assigned =
                assignedVars == null || assignedVars.isEmpty() ? Map.of() : assignedVars;
        if (normSlots.isEmpty() && reads.isEmpty() && writes.isEmpty() && assigned.isEmpty()) {
            return null;
        }
        return new CaptureInfo(normSlots, reads, writes, assigned);
    }

    public static CaptureInfo join(CaptureInfo a, CaptureInfo b) {
        if (a == null || a.isEmpty()) {
            return b == null || b.isEmpty() ? null : b;
        }
        if (b == null || b.isEmpty()) {
            return a;
        }
        if (a.equals(b)) {
            return a;
        }
        Map<Object, CapturedSlot> byKey = new HashMap<>();
        for (CapturedSlot s : a.slots) {
            byKey.merge(s.mergeKey(), s, CapturedSlot::mergeSameKey);
        }
        for (CapturedSlot s : b.slots) {
            byKey.merge(s.mergeKey(), s, CapturedSlot::mergeSameKey);
        }
        return new CaptureInfo(
                Set.copyOf(byKey.values()),
                unionObjects(a.frameReadOwners, b.frameReadOwners),
                unionObjects(a.frameWriteOwners, b.frameWriteOwners),
                joinAssignedVars(a.assignedVars, b.assignedVars));
    }

    /**
     * Loop widening: collapses non-var slots sharing the same {@code (mut, shallow)} bucket ({@code
     * <= 3} buckets: readOnly, shallowMut, deepMut) to guarantee finite lattice height ({@code
     * BIP052-D12}).
     */
    public static CaptureInfo widen(CaptureInfo a, CaptureInfo b) {
        if (a == null || a.isEmpty()) {
            return b == null || b.isEmpty() ? null : b;
        }
        if (b == null || b.isEmpty()) {
            return a;
        }
        @SuppressWarnings("unchecked")
        Set<AliasHeapModel.NodeId>[] bucketNodes = new Set[3];
        Capability[] bucketCap = new Capability[3];
        String[] bucketLabel = new String[3];
        Map<Object, CapturedSlot> varSlots = new HashMap<>();
        for (CaptureInfo ci : new CaptureInfo[] {a, b}) {
            for (CapturedSlot s : ci.slots) {
                if (s.varBinding() != null) {
                    varSlots.merge(s.varBinding(), s, CapturedSlot::mergeSameKey);
                } else {
                    int r = s.modeRank();
                    bucketNodes[r] =
                            bucketNodes[r] == null
                                    ? new HashSet<>(s.targetNodes())
                                    : unionMutable(bucketNodes[r], s.targetNodes());
                    bucketCap[r] =
                            bucketCap[r] == null
                                    ? s.capability()
                                    : Capability.join(bucketCap[r], s.capability());
                    if (bucketLabel[r] == null && s.label() != null) {
                        bucketLabel[r] = s.label();
                    }
                }
            }
        }
        Map<Object, CapturedSlot> out = new HashMap<>(varSlots);
        for (int r = 0; r < 3; r++) {
            if (bucketNodes[r] != null) {
                CapturedSlot cs =
                        new CapturedSlot(
                                bucketNodes[r], r > 0, r == 1, bucketCap[r], bucketLabel[r]);
                out.merge(cs.mergeKey(), cs, CapturedSlot::mergeSameKey);
            }
        }
        return new CaptureInfo(
                Set.copyOf(out.values()),
                unionObjects(a.frameReadOwners, b.frameReadOwners),
                unionObjects(a.frameWriteOwners, b.frameWriteOwners),
                joinAssignedVars(a.assignedVars, b.assignedVars));
    }

    public CaptureInfo remapNode(AliasHeapModel.NodeId from, AliasHeapModel.NodeId to) {
        if (slots.isEmpty()) {
            return this;
        }
        boolean changed = false;
        Map<Object, CapturedSlot> byKey = new HashMap<>(slots.size());
        for (CapturedSlot s : slots) {
            CapturedSlot remapped = s.remapNode(from, to);
            if (remapped != s) {
                changed = true;
            }
            byKey.merge(remapped.mergeKey(), remapped, CapturedSlot::mergeSameKey);
        }
        if (!changed) {
            return this;
        }
        return new CaptureInfo(
                Set.copyOf(byKey.values()), frameReadOwners, frameWriteOwners, assignedVars);
    }

    private static Map<Object, AssignedVarEffect> joinAssignedVars(
            Map<Object, AssignedVarEffect> a, Map<Object, AssignedVarEffect> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        Map<Object, AssignedVarEffect> out = new LinkedHashMap<>(a);
        for (Map.Entry<Object, AssignedVarEffect> e : b.entrySet()) {
            out.merge(e.getKey(), e.getValue(), AssignedVarEffect::join);
        }
        return Collections.unmodifiableMap(out);
    }

    private static Set<AliasHeapModel.NodeId> unionNodes(
            Set<AliasHeapModel.NodeId> a, Set<AliasHeapModel.NodeId> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        Set<AliasHeapModel.NodeId> out = new HashSet<>(a.size() + b.size());
        out.addAll(a);
        out.addAll(b);
        return Set.copyOf(out);
    }

    private static Set<AliasHeapModel.NodeId> unionMutable(
            Set<AliasHeapModel.NodeId> acc, Set<AliasHeapModel.NodeId> add) {
        acc.addAll(add);
        return acc;
    }

    private static Set<Object> unionObjects(Set<Object> a, Set<Object> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        Set<Object> out = new HashSet<>(a.size() + b.size());
        out.addAll(a);
        out.addAll(b);
        return Set.copyOf(out);
    }
}
