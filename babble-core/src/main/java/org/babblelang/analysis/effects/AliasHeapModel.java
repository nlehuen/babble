package org.babblelang.analysis.effects;

import java.util.BitSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable abstract heap node identities, ownership lattice, value references, and persistent
 * set/edge helpers for {@link AliasHeap} ({@code BIP053-I2}, {@code BIP098-D4}).
 */
public final class AliasHeapModel {
    private AliasHeapModel() {}

    public static final int MAX_FIELD_PROJ_DEPTH = 3;

    /**
     * Sentinel {@link ValueRef#sourceBinding()} attached to field and element projections ({@code
     * p.a}, {@code xs.get(i)}) to mark that the container still holds a reference to the projected
     * node, preventing unsound {@code freeze}/move/re-wrapping without demotion.
     */
    public static final Object ATTACHED_PROJECTION = new Object();

    /** Finite set of abstract heap node identities fixed by a callable's syntax. */
    public sealed interface NodeId {
        record Param(int index) implements NodeId {}

        record This() implements NodeId {
            public static final This INSTANCE = new This();
        }

        record External() implements NodeId {
            public static final External INSTANCE = new External();
        }

        /**
         * Captured binding declared in an enclosing function (external-like root with identity).
         */
        record OuterBinding(Object binding) implements NodeId {
            public OuterBinding {
                Objects.requireNonNull(binding, "binding");
            }
        }

        /** Summary node for all pre-existing objects reachable from a root. */
        record Region(NodeId root) implements NodeId {
            public Region {
                Objects.requireNonNull(root, "root");
            }
        }

        /** Field or constant-index projection keyed on immediate parent (depth <= 3 below root). */
        record FieldProj(NodeId parent, String field) implements NodeId {
            public FieldProj {
                Objects.requireNonNull(parent, "parent");
                Objects.requireNonNull(field, "field");
            }
        }

        /** Allocation site with Balakrishnan–Reps recency bit (most recent vs. earlier summary). */
        record AllocSite(int typedNodeId, boolean recent) implements NodeId {}

        /**
         * Symbolic identity token for a higher-order callback's return value ({@code BIP052-D13}).
         */
        record CallbackReturn(int cbParamIndex) implements NodeId {}
    }

    /** Three-level ownership lattice: {@code UNIQUE > LOCAL_FRESH > SHARED}. */
    public enum Ownership {
        /** Deeply sole-owned subgraph (fresh alloc or {@code unique} param). */
        UNIQUE,
        /** Fresh local outer shell holding non-unique elements or aliased internal references. */
        LOCAL_FRESH,
        /** Potentially aliased, external, or escaped object. */
        SHARED;

        public static Ownership meet(Ownership a, Ownership b) {
            if (a == b) {
                return a;
            }
            if (a == SHARED || b == SHARED) {
                return SHARED;
            }
            return LOCAL_FRESH;
        }
    }

    /** Immutable state of one node in {@link AliasHeap}. */
    public record HeapNode(
            NodeId id,
            Ownership ownership,
            boolean summary,
            Map<String, Set<NodeId>> fields,
            Set<NodeId> wildcardFields,
            Set<NodeId> elements,
            Map<Object, Set<NodeId>> indexedElements,
            CaptureInfo captures,
            boolean frozen) {

        public HeapNode(
                NodeId id,
                Ownership ownership,
                boolean summary,
                Map<String, Set<NodeId>> fields,
                Set<NodeId> wildcardFields,
                Set<NodeId> elements,
                Map<Object, Set<NodeId>> indexedElements,
                CaptureInfo captures) {
            this(
                    id,
                    ownership,
                    summary,
                    fields,
                    wildcardFields,
                    elements,
                    indexedElements,
                    captures,
                    false);
        }

        public HeapNode {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(ownership, "ownership");
            fields = freezeMapOfSets(fields);
            wildcardFields = freezeSet(wildcardFields);
            elements = freezeSet(elements);
            if (ownership != Ownership.UNIQUE
                    || summary
                    || indexedElements == null
                    || indexedElements.isEmpty()) {
                indexedElements = Map.of();
            } else {
                indexedElements = freezeMapOfSets(indexedElements);
            }
            if (captures != null && captures.isEmpty()) {
                captures = null;
            }
        }

        /** Necessary condition for a strong update (§5.3 rule 4 adds closure pinning). */
        public boolean allowsStrongUpdate() {
            return !summary
                    && (ownership == Ownership.UNIQUE || ownership == Ownership.LOCAL_FRESH);
        }

        public HeapNode withOwnership(Ownership nextOwnership) {
            if (nextOwnership == ownership) {
                return this;
            }
            if (nextOwnership != Ownership.UNIQUE && !indexedElements.isEmpty()) {
                return new HeapNode(
                        id,
                        nextOwnership,
                        summary,
                        fields,
                        wildcardFields,
                        flushIndexedInto(elements, indexedElements),
                        Map.of(),
                        captures,
                        frozen);
            }
            return new HeapNode(
                    id,
                    nextOwnership,
                    summary,
                    fields,
                    wildcardFields,
                    elements,
                    indexedElements,
                    captures,
                    frozen);
        }

        public HeapNode withFrozen(boolean nextFrozen) {
            if (nextFrozen == frozen) {
                return this;
            }
            return new HeapNode(
                    id,
                    ownership,
                    summary,
                    fields,
                    wildcardFields,
                    elements,
                    indexedElements,
                    captures,
                    nextFrozen);
        }

        public HeapNode asSummary(NodeId targetId) {
            Set<NodeId> mergedElems = flushIndexedInto(elements, indexedElements);
            return new HeapNode(
                    targetId,
                    ownership,
                    true,
                    fields,
                    wildcardFields,
                    mergedElems,
                    Map.of(),
                    captures,
                    frozen);
        }

        public static HeapNode join(HeapNode a, HeapNode b, boolean widenCaptures) {
            Ownership mergedOwn = Ownership.meet(a.ownership, b.ownership);
            boolean mergedSum = a.summary || b.summary;
            Map<String, Set<NodeId>> mergedFields = unionMapsOfSets(a.fields, b.fields);
            Set<NodeId> mergedWild = unionSets(a.wildcardFields, b.wildcardFields);
            Set<NodeId> mergedElems = unionSets(a.elements, b.elements);
            Map<Object, Set<NodeId>> mergedIdx;
            if (mergedOwn == Ownership.UNIQUE && !mergedSum) {
                mergedIdx = unionMapsOfSets(a.indexedElements, b.indexedElements);
            } else {
                mergedElems = flushIndexedInto(mergedElems, a.indexedElements);
                mergedElems = flushIndexedInto(mergedElems, b.indexedElements);
                mergedIdx = Map.of();
            }
            CaptureInfo mergedCap =
                    widenCaptures
                            ? CaptureInfo.widen(a.captures, b.captures)
                            : CaptureInfo.join(a.captures, b.captures);
            return new HeapNode(
                    a.id,
                    mergedOwn,
                    mergedSum,
                    mergedFields,
                    mergedWild,
                    mergedElems,
                    mergedIdx,
                    mergedCap,
                    a.frozen && b.frozen);
        }

        public HeapNode remapEdges(NodeId from, NodeId to) {
            Map<String, Set<NodeId>> nextFields = remapMapValues(fields, from, to);
            Set<NodeId> nextWild = remapSet(wildcardFields, from, to);
            Set<NodeId> nextElems = remapSet(elements, from, to);
            Map<Object, Set<NodeId>> nextIdx = remapMapValues(indexedElements, from, to);
            CaptureInfo nextCap = captures != null ? captures.remapNode(from, to) : null;
            if (nextFields == fields
                    && nextWild == wildcardFields
                    && nextElems == elements
                    && nextIdx == indexedElements
                    && nextCap == captures) {
                return this;
            }
            return new HeapNode(
                    id,
                    ownership,
                    summary,
                    nextFields,
                    nextWild,
                    nextElems,
                    nextIdx,
                    nextCap,
                    frozen);
        }
    }

    /** Value reference carried by expressions and environment bindings. */
    public record ValueRef(Set<NodeId> nodes, boolean moved, Object sourceBinding) {
        public static final ValueRef EMPTY = new ValueRef(Set.of(), false, null);
        public static final ValueRef MOVED = new ValueRef(Set.of(), true, null);
        public static final ValueRef THIS = new ValueRef(Set.of(NodeId.This.INSTANCE), false, null);
        public static final ValueRef EXTERNAL =
                new ValueRef(Set.of(NodeId.External.INSTANCE), false, null);

        public ValueRef {
            nodes = freezeSet(nodes);
        }

        public ValueRef(Set<NodeId> nodes, boolean moved) {
            this(nodes, moved, null);
        }

        public static ValueRef of(NodeId node) {
            return node == null ? EMPTY : new ValueRef(Set.of(node), false, null);
        }

        public static ValueRef of(Set<NodeId> nodes) {
            return nodes == null || nodes.isEmpty() ? EMPTY : new ValueRef(nodes, false, null);
        }

        public boolean isEmpty() {
            return nodes.isEmpty() && !moved;
        }

        public ValueRef withSourceBinding(Object binding) {
            if (moved || nodes.isEmpty() || Objects.equals(sourceBinding, binding)) {
                return this;
            }
            return new ValueRef(nodes, false, binding);
        }

        public ValueRef withoutSourceBinding() {
            return sourceBinding == null ? this : new ValueRef(nodes, moved, null);
        }

        public ValueRef remapNode(NodeId from, NodeId to) {
            if (!nodes.contains(from)) {
                return this;
            }
            return new ValueRef(remapSet(nodes, from, to), moved, sourceBinding);
        }

        public static ValueRef join(ValueRef a, ValueRef b) {
            if (a == null || a.isEmpty()) {
                return b == null ? EMPTY : b;
            }
            if (b == null || b.isEmpty()) {
                return a;
            }
            if (a.equals(b)) {
                return a;
            }
            Object mergedSource =
                    Objects.equals(a.sourceBinding, b.sourceBinding) ? a.sourceBinding : null;
            return new ValueRef(unionSets(a.nodes, b.nodes), a.moved || b.moved, mergedSource);
        }
    }

    /**
     * Result of a heap read that may lazily materialize {@link NodeId.FieldProj} or {@link
     * NodeId.Region}.
     */
    public record ReadResult(AliasHeap heap, ValueRef value) {}

    /** Result of a heap allocation (including recency merge info when inside a loop). */
    public record AllocResult(
            AliasHeap heap,
            NodeId allocatedNode,
            boolean mergedRecentToSummary,
            NodeId summaryNode) {}

    /** Roots exposed by a value or owning a mutated target. */
    public record RootSummary(
            BitSet params,
            boolean hasThis,
            boolean hasExternal,
            Set<Object> outerBindings,
            Set<Integer> callbackReturns) {
        public static final RootSummary EMPTY =
                new RootSummary(new BitSet(0), false, false, Set.of(), Set.of());

        public boolean isEmpty() {
            return params.isEmpty()
                    && !hasThis
                    && !hasExternal
                    && outerBindings.isEmpty()
                    && callbackReturns.isEmpty();
        }

        public boolean hasExternalOrOuter() {
            return hasExternal || !outerBindings.isEmpty();
        }
    }

    // ---------------------------------------------------------------- root & depth utilities

    public static NodeId rootOf(NodeId id) {
        NodeId cur = id;
        while (cur != null) {
            switch (cur) {
                case NodeId.Param p -> {
                    return p;
                }
                case NodeId.This t -> {
                    return t;
                }
                case NodeId.External e -> {
                    return e;
                }
                case NodeId.OuterBinding ob -> {
                    return ob;
                }
                case NodeId.Region r -> cur = r.root();
                case NodeId.FieldProj fp -> cur = fp.parent();
                case NodeId.AllocSite ignored -> {
                    return null;
                }
                case NodeId.CallbackReturn ignored -> {
                    return null;
                }
            }
        }
        return null;
    }

    public static int projectionDepth(NodeId id) {
        int depth = 0;
        NodeId cur = id;
        while (cur instanceof NodeId.FieldProj fp) {
            depth++;
            cur = fp.parent();
        }
        return depth;
    }

    public static boolean distinctAllocSites(NodeId a, NodeId b) {
        return a instanceof NodeId.AllocSite aa
                && b instanceof NodeId.AllocSite ab
                && (aa.typedNodeId() != ab.typedNodeId() || aa.recent() != ab.recent());
    }

    public static RootSummary summarizeNodes(Set<NodeId> nodeSet) {
        BitSet params = null;
        boolean hasThis = false;
        boolean hasExternal = false;
        Set<Object> outers = null;
        Set<Integer> cbReturns = null;

        for (NodeId id : nodeSet) {
            if (id instanceof NodeId.CallbackReturn cr) {
                if (cbReturns == null) {
                    cbReturns = new LinkedHashSet<>();
                }
                cbReturns.add(cr.cbParamIndex());
                continue;
            }
            NodeId r = rootOf(id);
            if (r == null) {
                continue;
            }
            switch (r) {
                case NodeId.Param p -> {
                    if (params == null) {
                        params = new BitSet();
                    }
                    params.set(p.index());
                }
                case NodeId.This ignored -> hasThis = true;
                case NodeId.External ignored -> hasExternal = true;
                case NodeId.OuterBinding ob -> {
                    if (outers == null) {
                        outers = new LinkedHashSet<>();
                    }
                    outers.add(ob.binding());
                }
                case NodeId.CallbackReturn cr -> {
                    if (cbReturns == null) {
                        cbReturns = new LinkedHashSet<>();
                    }
                    cbReturns.add(cr.cbParamIndex());
                }
                default -> {}
            }
        }
        if (params == null && !hasThis && !hasExternal && outers == null && cbReturns == null) {
            return RootSummary.EMPTY;
        }
        return new RootSummary(
                params != null ? params : new BitSet(0),
                hasThis,
                hasExternal,
                outers != null ? Collections.unmodifiableSet(outers) : Set.of(),
                cbReturns != null ? Collections.unmodifiableSet(cbReturns) : Set.of());
    }

    public static void addReverse(Map<NodeId, Set<NodeId>> rev, NodeId src, Set<NodeId> targets) {
        for (NodeId dst : targets) {
            rev.computeIfAbsent(dst, k -> new HashSet<>()).add(src);
        }
    }

    public static HeapNode addFieldEdge(HeapNode node, String field, Set<NodeId> add) {
        Set<NodeId> cur = node.fields().get(field);
        if (cur != null && cur.containsAll(add)) {
            return node;
        }
        Map<String, Set<NodeId>> nextFields = new LinkedHashMap<>(node.fields());
        nextFields.put(field, cur == null ? add : unionSets(cur, add));
        return new HeapNode(
                node.id(),
                node.ownership(),
                node.summary(),
                nextFields,
                node.wildcardFields(),
                node.elements(),
                node.indexedElements(),
                node.captures(),
                node.frozen());
    }

    public static HeapNode addWildcardEdges(HeapNode node, Set<NodeId> add) {
        if (node.wildcardFields().containsAll(add)) {
            return node;
        }
        return new HeapNode(
                node.id(),
                node.ownership(),
                node.summary(),
                node.fields(),
                unionSets(node.wildcardFields(), add),
                node.elements(),
                node.indexedElements(),
                node.captures(),
                node.frozen());
    }

    public static Set<NodeId> flushIndexedInto(Set<NodeId> base, Map<Object, Set<NodeId>> indexed) {
        if (indexed == null || indexed.isEmpty()) {
            return base;
        }
        Set<NodeId> out = new LinkedHashSet<>(base);
        for (Set<NodeId> vals : indexed.values()) {
            out.addAll(vals);
        }
        return Collections.unmodifiableSet(out);
    }

    public static Set<NodeId> freezeSet(Set<NodeId> set) {
        if (set == null || set.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(set);
    }

    public static <K> Map<K, Set<NodeId>> freezeMapOfSets(Map<K, Set<NodeId>> map) {
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        Map<K, Set<NodeId>> out = new LinkedHashMap<>(map.size());
        for (Map.Entry<K, Set<NodeId>> e : map.entrySet()) {
            Set<NodeId> v = freezeSet(e.getValue());
            if (!v.isEmpty()) {
                out.put(e.getKey(), v);
            }
        }
        return out.isEmpty() ? Map.of() : Collections.unmodifiableMap(out);
    }

    public static Set<NodeId> unionSets(Set<NodeId> a, Set<NodeId> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        if (a.containsAll(b)) {
            return a;
        }
        if (b.containsAll(a)) {
            return b;
        }
        Set<NodeId> out = new LinkedHashSet<>(a.size() + b.size());
        out.addAll(a);
        out.addAll(b);
        return Collections.unmodifiableSet(out);
    }

    public static <K> Map<K, Set<NodeId>> unionMapsOfSets(
            Map<K, Set<NodeId>> a, Map<K, Set<NodeId>> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        Map<K, Set<NodeId>> out = new LinkedHashMap<>(a);
        for (Map.Entry<K, Set<NodeId>> e : b.entrySet()) {
            out.merge(e.getKey(), e.getValue(), AliasHeapModel::unionSets);
        }
        return Collections.unmodifiableMap(out);
    }

    public static Set<NodeId> remapSet(Set<NodeId> set, NodeId from, NodeId to) {
        if (!set.contains(from)) {
            return set;
        }
        Set<NodeId> out = new LinkedHashSet<>(set.size());
        for (NodeId n : set) {
            out.add(n.equals(from) ? to : n);
        }
        return Collections.unmodifiableSet(out);
    }

    public static <K> Map<K, Set<NodeId>> remapMapValues(
            Map<K, Set<NodeId>> map, NodeId from, NodeId to) {
        if (map.isEmpty()) {
            return map;
        }
        Map<K, Set<NodeId>> out = null;
        for (Map.Entry<K, Set<NodeId>> e : map.entrySet()) {
            Set<NodeId> remapped = remapSet(e.getValue(), from, to);
            if (remapped != e.getValue()) {
                if (out == null) {
                    out = new LinkedHashMap<>(map);
                }
                out.put(e.getKey(), remapped);
            }
        }
        return out != null ? Collections.unmodifiableMap(out) : map;
    }
}
