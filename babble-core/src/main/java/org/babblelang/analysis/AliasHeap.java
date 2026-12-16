package org.babblelang.analysis;

import com.google.errorprone.annotations.CheckReturnValue;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * AST-free, reflection-free finite-height points-to and ownership region graph ({@code BIP053-I2},
 * {@code BIP053-D6}, {@code BIP053-D7}).
 *
 * <p>Replaces the flat {@code Reachability.Origin} + {@code PathKey} + {@code Provenance} model
 * with a shared persistent copy-on-write abstract heap supporting sound strong updates on recent
 * unpinned owned nodes, Balakrishnan–Reps recency abstraction for loop allocations, closure
 * pinning, havoc of {@code mut} call graphs, shell-encapsulated {@code private} fields, and sound
 * {@link #mayAlias} certification.
 */
@CheckReturnValue
final class AliasHeap {

    static final int MAX_FIELD_PROJ_DEPTH = 3;

    /**
     * Sentinel {@link ValueRef#sourceBinding()} attached to field and element projections ({@code
     * p.a}, {@code xs.get(i)}) to mark that the container still holds a reference to the projected
     * node, preventing unsound {@code freeze}/move/re-wrapping without demotion.
     */
    static final Object ATTACHED_PROJECTION = new Object();

    /** Finite set of abstract heap node identities fixed by a callable's syntax. */
    sealed interface NodeId {
        record Param(int index) implements NodeId {}

        record This() implements NodeId {
            static final This INSTANCE = new This();
        }

        record External() implements NodeId {
            static final External INSTANCE = new External();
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
    enum Ownership {
        /** Deeply sole-owned subgraph (fresh alloc or {@code unique} param). */
        UNIQUE,
        /** Fresh local outer shell holding non-unique elements or aliased internal references. */
        LOCAL_FRESH,
        /** Potentially aliased, external, or escaped object. */
        SHARED;

        static Ownership meet(Ownership a, Ownership b) {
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
    record HeapNode(
            NodeId id,
            Ownership ownership,
            boolean summary,
            Map<String, Set<NodeId>> fields,
            Set<NodeId> wildcardFields,
            Set<NodeId> elements,
            Map<Object, Set<NodeId>> indexedElements,
            CaptureInfo captures) {

        HeapNode {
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
        boolean allowsStrongUpdate() {
            return !summary
                    && (ownership == Ownership.UNIQUE || ownership == Ownership.LOCAL_FRESH);
        }

        HeapNode withOwnership(Ownership nextOwnership) {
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
                        captures);
            }
            return new HeapNode(
                    id,
                    nextOwnership,
                    summary,
                    fields,
                    wildcardFields,
                    elements,
                    indexedElements,
                    captures);
        }

        HeapNode asSummary(NodeId targetId) {
            Set<NodeId> mergedElems = flushIndexedInto(elements, indexedElements);
            return new HeapNode(
                    targetId,
                    ownership,
                    true,
                    fields,
                    wildcardFields,
                    mergedElems,
                    Map.of(),
                    captures);
        }

        static HeapNode join(HeapNode a, HeapNode b, boolean widenCaptures) {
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
                    mergedCap);
        }

        HeapNode remapEdges(NodeId from, NodeId to) {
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
                    id, ownership, summary, nextFields, nextWild, nextElems, nextIdx, nextCap);
        }
    }

    /** Value reference carried by expressions and environment bindings. */
    record ValueRef(Set<NodeId> nodes, boolean moved, Object sourceBinding) {
        static final ValueRef EMPTY = new ValueRef(Set.of(), false, null);
        static final ValueRef MOVED = new ValueRef(Set.of(), true, null);
        static final ValueRef THIS = new ValueRef(Set.of(NodeId.This.INSTANCE), false, null);
        static final ValueRef EXTERNAL =
                new ValueRef(Set.of(NodeId.External.INSTANCE), false, null);

        ValueRef {
            nodes = freezeSet(nodes);
        }

        ValueRef(Set<NodeId> nodes, boolean moved) {
            this(nodes, moved, null);
        }

        static ValueRef of(NodeId node) {
            return node == null ? EMPTY : new ValueRef(Set.of(node), false, null);
        }

        static ValueRef of(Set<NodeId> nodes) {
            return nodes == null || nodes.isEmpty() ? EMPTY : new ValueRef(nodes, false, null);
        }

        boolean isEmpty() {
            return nodes.isEmpty() && !moved;
        }

        ValueRef withSourceBinding(Object binding) {
            if (moved || nodes.isEmpty() || Objects.equals(sourceBinding, binding)) {
                return this;
            }
            return new ValueRef(nodes, false, binding);
        }

        ValueRef withoutSourceBinding() {
            return sourceBinding == null ? this : new ValueRef(nodes, moved, null);
        }

        ValueRef remapNode(NodeId from, NodeId to) {
            if (!nodes.contains(from)) {
                return this;
            }
            return new ValueRef(remapSet(nodes, from, to), moved, sourceBinding);
        }

        static ValueRef join(ValueRef a, ValueRef b) {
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
    record ReadResult(AliasHeap heap, ValueRef value) {}

    /** Result of a heap allocation (including recency merge info when inside a loop). */
    record AllocResult(
            AliasHeap heap,
            NodeId allocatedNode,
            boolean mergedRecentToSummary,
            NodeId summaryNode) {}

    /** Roots exposed by a value or owning a mutated target. */
    record RootSummary(
            BitSet params,
            boolean hasThis,
            boolean hasExternal,
            Set<Object> outerBindings,
            Set<Integer> callbackReturns) {
        static final RootSummary EMPTY =
                new RootSummary(new BitSet(0), false, false, Set.of(), Set.of());

        boolean isEmpty() {
            return params.isEmpty()
                    && !hasThis
                    && !hasExternal
                    && outerBindings.isEmpty()
                    && callbackReturns.isEmpty();
        }

        boolean hasExternalOrOuter() {
            return hasExternal || !outerBindings.isEmpty();
        }
    }

    private static final HeapNode EXTERNAL_NODE =
            new HeapNode(
                    NodeId.External.INSTANCE,
                    Ownership.SHARED,
                    true,
                    Map.of(),
                    Set.of(NodeId.External.INSTANCE),
                    Set.of(NodeId.External.INSTANCE),
                    Map.of(),
                    null);

    static final AliasHeap EMPTY = new AliasHeap(Map.of(NodeId.External.INSTANCE, EXTERNAL_NODE));

    private final Map<NodeId, HeapNode> nodes;

    AliasHeap(Map<NodeId, HeapNode> nodes) {
        if (nodes == null || !nodes.containsKey(NodeId.External.INSTANCE)) {
            Map<NodeId, HeapNode> copy = new LinkedHashMap<>();
            copy.put(NodeId.External.INSTANCE, EXTERNAL_NODE);
            if (nodes != null) {
                copy.putAll(nodes);
            }
            this.nodes = Collections.unmodifiableMap(copy);
        } else {
            this.nodes = Collections.unmodifiableMap(new LinkedHashMap<>(nodes));
        }
    }

    Map<NodeId, HeapNode> nodes() {
        return nodes;
    }

    HeapNode node(NodeId id) {
        return nodes.get(id);
    }

    // ---------------------------------------------------------------- root & depth utilities

    static NodeId rootOf(NodeId id) {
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

    static int projectionDepth(NodeId id) {
        int depth = 0;
        NodeId cur = id;
        while (cur instanceof NodeId.FieldProj fp) {
            depth++;
            cur = fp.parent();
        }
        return depth;
    }

    static boolean distinctAllocSites(NodeId a, NodeId b) {
        return a instanceof NodeId.AllocSite aa
                && b instanceof NodeId.AllocSite ab
                && (aa.typedNodeId() != ab.typedNodeId() || aa.recent() != ab.recent());
    }

    // ---------------------------------------------------------------- seeding (§5.3 rule 1)

    /**
     * Seeds a parameter node ({@code UNIQUE} when declared {@code unique}, else {@code SHARED} with
     * {@code Region}).
     */
    AliasHeap seedParam(int index, boolean uniqueParam) {
        NodeId.Param p = new NodeId.Param(index);
        if (nodes.containsKey(p)) {
            return this;
        }
        if (uniqueParam) {
            return withNode(
                    new HeapNode(
                            p,
                            Ownership.UNIQUE,
                            false,
                            Map.of(),
                            Set.of(),
                            Set.of(),
                            Map.of(),
                            null));
        }
        NodeId.Region reg = new NodeId.Region(p);
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        next.put(reg, selfLoopingRegion(reg, Ownership.SHARED));
        next.put(
                p,
                new HeapNode(
                        p,
                        Ownership.SHARED,
                        false,
                        Map.of(),
                        Set.of(reg),
                        Set.of(reg),
                        Map.of(),
                        null));
        return new AliasHeap(next);
    }

    /**
     * Seeds {@code this} as {@code SHARED} with its {@code Region(This)} (never pointing to {@code
     * External}).
     */
    AliasHeap seedThis() {
        NodeId.This t = NodeId.This.INSTANCE;
        if (nodes.containsKey(t)) {
            return this;
        }
        NodeId.Region reg = new NodeId.Region(t);
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        next.put(reg, selfLoopingRegion(reg, Ownership.SHARED));
        next.put(
                t,
                new HeapNode(
                        t,
                        Ownership.SHARED,
                        false,
                        Map.of(),
                        Set.of(reg),
                        Set.of(reg),
                        Map.of(),
                        null));
        return new AliasHeap(next);
    }

    /** Ensures an {@link NodeId.OuterBinding} node and its {@code Region} exist in the heap. */
    AliasHeap ensureOuterBinding(Object binding) {
        NodeId.OuterBinding ob = new NodeId.OuterBinding(binding);
        if (nodes.containsKey(ob)) {
            return this;
        }
        NodeId.Region reg = new NodeId.Region(ob);
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        next.put(reg, selfLoopingRegion(reg, Ownership.SHARED));
        next.put(
                ob,
                new HeapNode(
                        ob,
                        Ownership.SHARED,
                        false,
                        Map.of(),
                        Set.of(reg),
                        Set.of(reg),
                        Map.of(),
                        null));
        return new AliasHeap(next);
    }

    /** Seeds a symbolic callback return node ({@code BIP052-D13}). */
    AliasHeap seedCallbackReturn(int cbIdx, boolean uniqueResult) {
        NodeId.CallbackReturn cr = new NodeId.CallbackReturn(cbIdx);
        Ownership own = uniqueResult ? Ownership.UNIQUE : Ownership.SHARED;
        return withNode(new HeapNode(cr, own, false, Map.of(), Set.of(), Set.of(), Map.of(), null));
    }

    private static HeapNode selfLoopingRegion(NodeId.Region reg, Ownership ownership) {
        return new HeapNode(
                reg, ownership, true, Map.of(), Set.of(reg), Set.of(reg), Map.of(), null);
    }

    // ---------------------------------------------------------------- allocation & recency (§5.3
    // rule 2)

    /**
     * Allocates a fresh node at {@code siteId}. Inside a loop, merges any existing recent node
     * {@code AllocSite(siteId, true)} into {@code AllocSite(siteId, false)} first
     * (Balakrishnan–Reps recency abstraction).
     */
    AllocResult allocate(
            int siteId, boolean inLoop, Ownership initialOwnership, CaptureInfo captures) {
        NodeId.AllocSite recentId = new NodeId.AllocSite(siteId, true);
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        boolean merged = false;
        NodeId.AllocSite summaryId = null;

        if (inLoop && next.containsKey(recentId)) {
            merged = true;
            mergeRecentIntoSummary(next, siteId);
            summaryId = new NodeId.AllocSite(siteId, false);
        }
        next.put(
                recentId,
                new HeapNode(
                        recentId,
                        initialOwnership,
                        false,
                        Map.of(),
                        Set.of(),
                        Set.of(),
                        Map.of(),
                        captures));
        return new AllocResult(new AliasHeap(next), recentId, merged, summaryId);
    }

    /**
     * Folds the recent node of {@code siteId} into its summary node, redirecting every edge ({@code
     * next} must hold the recent node).
     */
    private static void mergeRecentIntoSummary(Map<NodeId, HeapNode> next, int siteId) {
        NodeId.AllocSite recentId = new NodeId.AllocSite(siteId, true);
        NodeId.AllocSite summaryId = new NodeId.AllocSite(siteId, false);
        HeapNode promoted = next.remove(recentId).asSummary(summaryId);
        HeapNode existingSum = next.get(summaryId);
        next.put(
                summaryId,
                existingSum == null ? promoted : HeapNode.join(existingSum, promoted, false));
        for (Map.Entry<NodeId, HeapNode> entry : new LinkedHashMap<>(next).entrySet()) {
            HeapNode remapped = entry.getValue().remapEdges(recentId, summaryId);
            if (remapped != entry.getValue()) {
                next.put(entry.getKey(), remapped);
            }
        }
    }

    /**
     * Folds the recent node of {@code siteId} into its summary node, as a loop allocation at that
     * site does, without allocating a new recent node; returns this heap when it holds no recent
     * node there ({@code BIP070-D8}).
     */
    AliasHeap mergeRecentIntoSummary(int siteId) {
        if (!nodes.containsKey(new NodeId.AllocSite(siteId, true))) {
            return this;
        }
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        mergeRecentIntoSummary(next, siteId);
        return new AliasHeap(next);
    }

    /** Creates or joins into a summarized allocation node {@code AllocSite(siteId, false)}. */
    AliasHeap ensureSummarizedAlloc(int siteId, Ownership ownership) {
        NodeId.AllocSite summaryId = new NodeId.AllocSite(siteId, false);
        HeapNode freshSum =
                new HeapNode(
                        summaryId, ownership, true, Map.of(), Set.of(), Set.of(), Map.of(), null);
        HeapNode existing = nodes.get(summaryId);
        if (existing == null) {
            return withNode(freshSum);
        }
        return withNode(HeapNode.join(existing, freshSum, false));
    }

    // ---------------------------------------------------------------- field read & write (§5.3
    // rules 3 & 4)

    /**
     * Reads field {@code field} through {@code base}, lazily materializing {@link NodeId.FieldProj}
     * nodes up to depth 3 (collapsing deeper paths into {@link NodeId.Region}).
     */
    ReadResult readField(ValueRef base, String field, boolean encapsulatedThisField) {
        if (base == null || base.nodes().isEmpty() || field == null) {
            return new ReadResult(this, ValueRef.EMPTY);
        }
        Map<NodeId, HeapNode> next = null;
        Set<NodeId> out = new LinkedHashSet<>();

        for (NodeId id : base.nodes()) {
            HeapNode cur = (next != null ? next : nodes).get(id);
            if (cur == null) {
                continue;
            }
            if (id instanceof NodeId.External
                    || (id instanceof NodeId.Region reg && reg.root() instanceof NodeId.External)) {
                out.add(NodeId.External.INSTANCE);
                continue;
            }
            Set<NodeId> explicit = cur.fields().get(field);
            if (explicit != null) {
                out.addAll(explicit);
            }

            if (id instanceof NodeId.This && encapsulatedThisField) {
                NodeId.FieldProj fp = new NodeId.FieldProj(NodeId.This.INSTANCE, field);
                if (!(next != null ? next : nodes).containsKey(fp)) {
                    if (next == null) {
                        next = new LinkedHashMap<>(nodes);
                    }
                    next.put(
                            fp,
                            new HeapNode(
                                    fp,
                                    Ownership.LOCAL_FRESH,
                                    true,
                                    Map.of(),
                                    Set.of(),
                                    Set.of(),
                                    Map.of(),
                                    null));
                }
                out.add(fp);
                continue;
            }

            NodeId r = rootOf(id);
            HeapNode rootNode = r != null ? (next != null ? next : nodes).get(r) : null;
            boolean underUniqueRoot =
                    (r != null && rootNode != null && rootNode.ownership() == Ownership.UNIQUE)
                            || (r == null && cur.ownership() == Ownership.UNIQUE);

            if (underUniqueRoot) {
                out.addAll(cur.wildcardFields());
                if (explicit == null || explicit.isEmpty()) {
                    if (cur.wildcardFields().isEmpty()) {
                        NodeId mat = materializeUnderUnique(id, field);
                        if (next == null) {
                            next = new LinkedHashMap<>(nodes);
                        }
                        ensureMaterializedUniqueNode(next, id, cur, field, mat);
                        out.add(mat);
                    }
                }
            } else if (r != null) {
                // Under a non-UNIQUE root (Param, This, External, OuterBinding):
                // include explicit writes + path-name FieldProj whose wildcard points to Region(r).
                if (next == null) {
                    next = new LinkedHashMap<>(nodes);
                }
                NodeId.Region reg = ensureSharedRegion(next, r);
                if (id instanceof NodeId.Region) {
                    out.add(reg);
                } else {
                    // Add non-Region wildcard targets (e.g. from havoc), keep FieldProj as shallow
                    // path name
                    for (NodeId w : cur.wildcardFields()) {
                        if (!(w instanceof NodeId.Region)) {
                            out.add(w);
                        }
                    }
                    NodeId pathNode;
                    if (projectionDepth(id) < MAX_FIELD_PROJ_DEPTH) {
                        NodeId.FieldProj fp = new NodeId.FieldProj(id, field);
                        if (!next.containsKey(fp)) {
                            next.put(
                                    fp,
                                    new HeapNode(
                                            fp,
                                            Ownership.SHARED,
                                            true,
                                            Map.of(),
                                            Set.of(reg),
                                            Set.of(reg),
                                            Map.of(),
                                            null));
                        }
                        // Record fp on cur.fields[field] so deep reachability from root reaches fp
                        HeapNode updatedCur = addFieldEdge(next.get(id), field, Set.of(fp));
                        next.put(id, updatedCur);
                        pathNode = fp;
                    } else {
                        pathNode = reg;
                    }
                    out.add(pathNode);
                }
            } else {
                // Fresh LOCAL_FRESH or SHARED AllocSite / CallbackReturn
                out.addAll(cur.wildcardFields());
                if (explicit == null || explicit.isEmpty()) {
                    out.addAll(cur.elements());
                    if (out.isEmpty()
                            && cur.ownership() == Ownership.LOCAL_FRESH
                            && projectionDepth(id) < MAX_FIELD_PROJ_DEPTH) {
                        if (next == null) {
                            next = new LinkedHashMap<>(nodes);
                        }
                        NodeId.FieldProj fp = new NodeId.FieldProj(id, field);
                        if (!next.containsKey(fp)) {
                            next.put(
                                    fp,
                                    new HeapNode(
                                            fp,
                                            Ownership.LOCAL_FRESH,
                                            cur.summary(),
                                            Map.of(),
                                            Set.of(),
                                            Set.of(),
                                            Map.of(),
                                            null));
                        }
                        out.add(fp);
                    }
                }
            }
        }
        AliasHeap nextHeap = next != null ? new AliasHeap(next) : this;
        ValueRef val = ValueRef.of(out);
        return new ReadResult(
                nextHeap, val.isEmpty() ? val : val.withSourceBinding(ATTACHED_PROJECTION));
    }

    private static NodeId materializeUnderUnique(NodeId parentId, String field) {
        if (projectionDepth(parentId) < MAX_FIELD_PROJ_DEPTH) {
            return new NodeId.FieldProj(parentId, field);
        }
        NodeId root = rootOf(parentId);
        return new NodeId.Region(root != null ? root : parentId);
    }

    private static void ensureMaterializedUniqueNode(
            Map<NodeId, HeapNode> next,
            NodeId parentId,
            HeapNode parentNode,
            String field,
            NodeId mat) {
        if (!next.containsKey(mat)) {
            if (mat instanceof NodeId.Region reg) {
                next.put(reg, selfLoopingRegion(reg, parentNode.ownership()));
            } else {
                next.put(
                        mat,
                        new HeapNode(
                                mat,
                                parentNode.ownership(),
                                parentNode.summary(),
                                Map.of(),
                                Set.of(),
                                Set.of(),
                                Map.of(),
                                null));
            }
        }
        HeapNode curParent = next.get(parentId);
        if (curParent != null) {
            next.put(parentId, addFieldEdge(curParent, field, Set.of(mat)));
        }
    }

    private static NodeId.Region ensureSharedRegion(Map<NodeId, HeapNode> map, NodeId root) {
        NodeId.Region reg = new NodeId.Region(root);
        if (!map.containsKey(reg)) {
            map.put(reg, selfLoopingRegion(reg, Ownership.SHARED));
        }
        return reg;
    }

    /**
     * Writes {@code rhs} into {@code base.field} (§5.3 rule 4, {@code BIP053-D7}). Performs a sound
     * strong update iff {@code base} is a singleton recent unpinned {@code UNIQUE}/{@code
     * LOCAL_FRESH} node; otherwise performs a weak update and demotes {@code rhs} when stored into
     * a {@code SHARED} base.
     */
    AliasHeap writeField(
            ValueRef base,
            String field,
            ValueRef rhs,
            boolean rhsDeeplyUniqueOrImmutable,
            boolean encapsulatedThisField,
            Set<NodeId> pinnedNodes) {
        if (base == null || base.nodes().isEmpty() || field == null) {
            return this;
        }
        Set<NodeId> rhsNodes = rhs != null ? rhs.nodes() : Set.of();
        Set<NodeId> pinned = pinnedNodes != null ? pinnedNodes : Set.of();
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);

        // Check strong-update eligibility (§5.3 rule 4)
        if (base.nodes().size() == 1) {
            NodeId only = base.nodes().iterator().next();
            HeapNode cur = next.get(only);
            if (cur != null && cur.allowsStrongUpdate() && !pinned.contains(only)) {
                Ownership nextOwn =
                        cur.ownership() == Ownership.UNIQUE && !rhsDeeplyUniqueOrImmutable
                                ? Ownership.LOCAL_FRESH
                                : cur.ownership();
                Map<String, Set<NodeId>> nextFields = new LinkedHashMap<>(cur.fields());
                if (rhsNodes.isEmpty()) {
                    nextFields.remove(field);
                } else {
                    nextFields.put(field, rhsNodes);
                }
                Set<NodeId> nextElems =
                        nextOwn != Ownership.UNIQUE
                                ? flushIndexedInto(cur.elements(), cur.indexedElements())
                                : cur.elements();
                Map<Object, Set<NodeId>> nextIdx =
                        nextOwn == Ownership.UNIQUE ? cur.indexedElements() : Map.of();
                next.put(
                        only,
                        new HeapNode(
                                only,
                                nextOwn,
                                cur.summary(),
                                nextFields,
                                cur.wildcardFields(),
                                nextElems,
                                nextIdx,
                                cur.captures()));
                return new AliasHeap(next);
            }
        }

        // Weak update
        boolean anySharedNonEncapsulated = false;
        boolean exclusivelyEncapsulatedThis = true;
        for (NodeId id : base.nodes()) {
            HeapNode cur = next.get(id);
            if (cur == null) {
                exclusivelyEncapsulatedThis = false;
                continue;
            }
            boolean isEncapThis = id instanceof NodeId.This && encapsulatedThisField;
            if (!isEncapThis) {
                exclusivelyEncapsulatedThis = false;
            }
            HeapNode updated = rhsNodes.isEmpty() ? cur : addFieldEdge(cur, field, rhsNodes);
            if (updated.ownership() == Ownership.UNIQUE && !rhsDeeplyUniqueOrImmutable) {
                updated = updated.withOwnership(Ownership.LOCAL_FRESH);
            }
            next.put(id, updated);

            NodeId r = rootOf(id);
            HeapNode rootNode = r != null ? next.get(r) : null;
            if (r != null
                    && rootNode != null
                    && rootNode.ownership() != Ownership.UNIQUE
                    && !isEncapThis) {
                if (!rhsNodes.isEmpty()) {
                    NodeId.Region reg = ensureSharedRegion(next, r);
                    next.put(reg, addWildcardEdges(next.get(reg), rhsNodes));
                }
            }
            if (cur.ownership() == Ownership.SHARED && !isEncapThis) {
                anySharedNonEncapsulated = true;
            }
        }

        AliasHeap updatedHeap = new AliasHeap(next);
        if (!rhsNodes.isEmpty()) {
            if (anySharedNonEncapsulated) {
                updatedHeap = updatedHeap.demoteReachable(rhsNodes, Ownership.SHARED);
            } else if (exclusivelyEncapsulatedThis) {
                updatedHeap = updatedHeap.demoteReachable(rhsNodes, Ownership.LOCAL_FRESH);
            }
        }
        return updatedHeap;
    }

    // ---------------------------------------------------------------- element read & write (§5.3
    // rule 5)

    /**
     * Reads an element from {@code base}, using strong constant-key {@code indexedElements} when
     * {@code constIndexKey != null} and {@code base} is unpinned, non-summary {@code UNIQUE}.
     */
    /**
     * The targets stored under {@code constIndexKey} in every node of {@code base}, when each is an
     * unpinned, non-summary UNIQUE container tracking that index exactly; null otherwise (BIP032
     * round 28: tuple spread exclusivity).
     */
    Set<NodeId> exactIndexedElements(ValueRef base, Object constIndexKey, Set<NodeId> pinned) {
        if (base == null || base.nodes().isEmpty()) {
            return null;
        }
        Set<NodeId> out = new LinkedHashSet<>();
        for (NodeId id : base.nodes()) {
            HeapNode cur = nodes.get(id);
            if (cur == null
                    || pinned.contains(id)
                    || cur.ownership() != Ownership.UNIQUE
                    || cur.summary()
                    || !cur.wildcardFields().isEmpty()) {
                return null;
            }
            Set<NodeId> exact = cur.indexedElements().get(constIndexKey);
            if (exact == null || exact.isEmpty()) {
                return null;
            }
            out.addAll(exact);
        }
        return out;
    }

    ReadResult readElement(ValueRef base, Object constIndexKey, Set<NodeId> pinnedNodes) {
        if (base == null || base.nodes().isEmpty()) {
            return new ReadResult(this, ValueRef.EMPTY);
        }
        Set<NodeId> pinned = pinnedNodes != null ? pinnedNodes : Set.of();
        Map<NodeId, HeapNode> next = null;
        Set<NodeId> out = new LinkedHashSet<>();

        for (NodeId id : base.nodes()) {
            HeapNode cur = (next != null ? next : nodes).get(id);
            if (cur == null) {
                continue;
            }
            if (id instanceof NodeId.External
                    || (id instanceof NodeId.Region reg && reg.root() instanceof NodeId.External)) {
                out.add(NodeId.External.INSTANCE);
                continue;
            }
            // Fast path: strong constant-index tracking on unpinned, non-summary UNIQUE container
            if (constIndexKey != null
                    && cur.ownership() == Ownership.UNIQUE
                    && !cur.summary()
                    && !pinned.contains(id)
                    && cur.wildcardFields().isEmpty()) {
                Set<NodeId> exact = cur.indexedElements().get(constIndexKey);
                if (exact != null && !exact.isEmpty()) {
                    out.addAll(exact);
                    continue;
                }
                if (next == null) {
                    next = new LinkedHashMap<>(nodes);
                }
                String seg = "[" + constIndexKey + "]";
                NodeId mat = materializeUnderUnique(id, seg);
                ensureMaterializedUniqueNode(next, id, cur, seg, mat);
                out.add(mat);
                continue;
            }

            // General element read
            out.addAll(cur.elements());
            for (Set<NodeId> v : cur.indexedElements().values()) {
                out.addAll(v);
            }

            NodeId r = rootOf(id);
            HeapNode rootNode = r != null ? (next != null ? next : nodes).get(r) : null;
            boolean underUniqueRoot =
                    (r != null && rootNode != null && rootNode.ownership() == Ownership.UNIQUE)
                            || (r == null && cur.ownership() == Ownership.UNIQUE);

            if (underUniqueRoot) {
                out.addAll(cur.wildcardFields());
                if (out.isEmpty()) {
                    if (next == null) {
                        next = new LinkedHashMap<>(nodes);
                    }
                    String seg = constIndexKey != null ? "[" + constIndexKey + "]" : "[*]";
                    NodeId mat = materializeUnderUnique(id, seg);
                    ensureMaterializedUniqueNode(next, id, cur, seg, mat);
                    out.add(mat);
                }
            } else if (r != null) {
                if (next == null) {
                    next = new LinkedHashMap<>(nodes);
                }
                NodeId.Region reg = ensureSharedRegion(next, r);
                if (constIndexKey != null
                        && !(id instanceof NodeId.Region)
                        && projectionDepth(id) < MAX_FIELD_PROJ_DEPTH) {
                    // Constant-indexed path name on SHARED param/this keeps swap(arr[0], arr[1])
                    // disjoint
                    // for shallow exclusivity while deep/mayAlias still see Region(r)!
                    out.remove(reg);
                    String seg = "[" + constIndexKey + "]";
                    NodeId.FieldProj fp = new NodeId.FieldProj(id, seg);
                    if (!next.containsKey(fp)) {
                        next.put(
                                fp,
                                new HeapNode(
                                        fp,
                                        Ownership.SHARED,
                                        true,
                                        Map.of(),
                                        Set.of(reg),
                                        Set.of(reg),
                                        Map.of(),
                                        null));
                    }
                    next.put(id, addFieldEdge(next.get(id), seg, Set.of(fp)));
                    out.add(fp);
                } else {
                    out.addAll(cur.wildcardFields());
                    out.add(reg);
                }
            } else {
                out.addAll(cur.wildcardFields());
                if (constIndexKey != null
                        && out.isEmpty()
                        && projectionDepth(id) < MAX_FIELD_PROJ_DEPTH) {
                    if (next == null) {
                        next = new LinkedHashMap<>(nodes);
                    }
                    NodeId.FieldProj fp = new NodeId.FieldProj(id, "[" + constIndexKey + "]");
                    if (!next.containsKey(fp)) {
                        next.put(
                                fp,
                                new HeapNode(
                                        fp,
                                        cur.ownership(),
                                        cur.summary(),
                                        Map.of(),
                                        Set.of(),
                                        Set.of(),
                                        Map.of(),
                                        null));
                    }
                    out.add(fp);
                }
            }
        }
        AliasHeap nextHeap = next != null ? new AliasHeap(next) : this;
        ValueRef val = ValueRef.of(out);
        return new ReadResult(
                nextHeap, val.isEmpty() ? val : val.withSourceBinding(ATTACHED_PROJECTION));
    }

    /**
     * Writes {@code rhs} as an element of {@code base} (§5.3 rule 5). Uses strong {@code
     * indexedElements} when {@code constIndexKey != null} and {@code base} is singleton unpinned
     * non-summary {@code UNIQUE}; otherwise performs a weak element update and evicts {@code
     * indexedElements}.
     */
    AliasHeap writeElement(
            ValueRef base,
            Object constIndexKey,
            ValueRef rhs,
            boolean rhsDeeplyUniqueOrImmutable,
            Set<NodeId> pinnedNodes) {
        if (base == null || base.nodes().isEmpty()) {
            return this;
        }
        Set<NodeId> rhsNodes = rhs != null ? rhs.nodes() : Set.of();
        Set<NodeId> pinned = pinnedNodes != null ? pinnedNodes : Set.of();
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);

        // Strong constant-indexed write on singleton unpinned non-summary UNIQUE node
        if (constIndexKey != null && base.nodes().size() == 1) {
            NodeId only = base.nodes().iterator().next();
            HeapNode cur = next.get(only);
            if (cur != null
                    && cur.ownership() == Ownership.UNIQUE
                    && !cur.summary()
                    && !pinned.contains(only)
                    && rhsDeeplyUniqueOrImmutable) {
                Map<Object, Set<NodeId>> nextIdx = new LinkedHashMap<>(cur.indexedElements());
                if (rhsNodes.isEmpty()) {
                    nextIdx.remove(constIndexKey);
                } else {
                    nextIdx.put(constIndexKey, rhsNodes);
                }
                next.put(
                        only,
                        new HeapNode(
                                only,
                                Ownership.UNIQUE,
                                false,
                                cur.fields(),
                                cur.wildcardFields(),
                                cur.elements(),
                                nextIdx,
                                cur.captures()));
                return new AliasHeap(next);
            }
        }

        // Weak element write
        boolean anyShared = false;
        for (NodeId id : base.nodes()) {
            HeapNode cur = next.get(id);
            if (cur == null) {
                continue;
            }
            Ownership nextOwn =
                    cur.ownership() == Ownership.UNIQUE && !rhsDeeplyUniqueOrImmutable
                            ? Ownership.LOCAL_FRESH
                            : cur.ownership();
            Set<NodeId> mergedElems = flushIndexedInto(cur.elements(), cur.indexedElements());
            if (!rhsNodes.isEmpty()) {
                mergedElems = unionSets(mergedElems, rhsNodes);
            }
            next.put(
                    id,
                    new HeapNode(
                            id,
                            nextOwn,
                            cur.summary(),
                            cur.fields(),
                            cur.wildcardFields(),
                            mergedElems,
                            Map.of(),
                            cur.captures()));
            NodeId r = rootOf(id);
            HeapNode rootNode = r != null ? next.get(r) : null;
            if (r != null
                    && rootNode != null
                    && rootNode.ownership() != Ownership.UNIQUE
                    && !(id instanceof NodeId.FieldProj fp
                            && fp.parent() instanceof NodeId.This
                            && cur.ownership() == Ownership.LOCAL_FRESH)) {
                if (!rhsNodes.isEmpty()) {
                    NodeId.Region reg = ensureSharedRegion(next, r);
                    HeapNode regNode = next.get(reg);
                    next.put(
                            reg,
                            new HeapNode(
                                    reg,
                                    regNode.ownership(),
                                    true,
                                    regNode.fields(),
                                    regNode.wildcardFields(),
                                    unionSets(regNode.elements(), rhsNodes),
                                    Map.of(),
                                    regNode.captures()));
                }
            }
            if (cur.ownership() == Ownership.SHARED) {
                anyShared = true;
            }
        }
        AliasHeap updatedHeap = new AliasHeap(next);
        if (anyShared && !rhsNodes.isEmpty()) {
            updatedHeap = updatedHeap.demoteReachable(rhsNodes, Ownership.SHARED);
        }
        return updatedHeap;
    }

    // ---------------------------------------------------------------- demotion & havoc (§5.3 rules
    // 10 & 11)

    /** Demotes every node in {@code roots} (not descending) to at most {@code maxOwnership}. */
    AliasHeap demoteShallow(Set<NodeId> roots, Ownership maxOwnership) {
        if (roots == null || roots.isEmpty() || maxOwnership == Ownership.UNIQUE) {
            return this;
        }
        Map<NodeId, HeapNode> next = null;
        for (NodeId id : roots) {
            HeapNode cur = nodes.get(id);
            if (cur != null) {
                Ownership target = Ownership.meet(cur.ownership(), maxOwnership);
                if (target != cur.ownership()) {
                    if (next == null) {
                        next = new LinkedHashMap<>(nodes);
                    }
                    next.put(id, cur.withOwnership(target));
                }
            }
        }
        return next != null ? new AliasHeap(next) : this;
    }

    /** Demotes every node reachable from {@code roots} to at most {@code maxOwnership}. */
    AliasHeap demoteReachable(Set<NodeId> roots, Ownership maxOwnership) {
        if (roots == null || roots.isEmpty() || maxOwnership == Ownership.UNIQUE) {
            return this;
        }
        Set<NodeId> reach = reachable(roots, false);
        return demoteShallow(reach, maxOwnership);
    }

    /**
     * Records that {@code ref} escaped to external state (adds {@code External -> ref} edge and
     * demotes to {@code SHARED}).
     */
    AliasHeap escapeToExternal(ValueRef ref) {
        if (ref == null || ref.nodes().isEmpty()) {
            return this;
        }
        AliasHeap demoted = demoteReachable(ref.nodes(), Ownership.SHARED);
        HeapNode ext = demoted.nodes.get(NodeId.External.INSTANCE);
        return demoted.withNode(addWildcardEdges(ext, ref.nodes()));
    }

    /**
     * Havocs every node reachable from a {@code mut} call argument (§5.3 rule 10, Law 11).
     *
     * <p>Adds weak {@code wildcardFields} and {@code elements} edges to {@code C = storedTargets ∪
     * (mayInternalAlias ? G : ∅) ∪ (!isHermetic ? {External} : ∅)}. Pure primitive-only mutators
     * ({@code C == ∅}) leave {@code UNIQUE} intact; any non-empty {@code C} that introduces
     * external, non-unique, or internal aliasing demotes {@code UNIQUE} nodes in {@code G} to
     * {@code LOCAL_FRESH} (and evicts {@code indexedElements}).
     */
    AliasHeap havocMutGraph(
            AliasHeap preCallHeap,
            ValueRef argRef,
            Set<NodeId> storedTargets,
            boolean shallow,
            boolean mayInternalAlias,
            boolean isHermetic) {
        if (argRef == null || argRef.nodes().isEmpty()) {
            return this;
        }
        AliasHeap scopeHeap = preCallHeap != null ? preCallHeap : this;
        Set<NodeId> graph = scopeHeap.reachableForExclusivity(argRef.nodes(), shallow);
        Set<NodeId> targets = new LinkedHashSet<>();
        boolean anyStoredNonUnique = false;
        if (storedTargets != null) {
            for (NodeId t : storedTargets) {
                targets.add(t);
                HeapNode tn = nodes.get(t);
                if (tn == null || tn.ownership() != Ownership.UNIQUE) {
                    anyStoredNonUnique = true;
                }
            }
        }
        if (mayInternalAlias) {
            targets.addAll(graph);
        }
        if (!isHermetic) {
            targets.add(NodeId.External.INSTANCE);
        }
        if (targets.isEmpty()) {
            return this;
        }

        boolean demoteOutOfUnique = !isHermetic || mayInternalAlias || anyStoredNonUnique;
        // Pure/hermetic shallow container mutators (list.add, list.set, map.put, array.set)
        // only update container elements (already recorded via writeElement), never object
        // fields on the receiver; do not pollute wildcardFields of shared Regions.
        boolean writeWildcardFields = !shallow || mayInternalAlias || !isHermetic;
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        for (NodeId id : graph) {
            HeapNode cur = next.get(id);
            if (cur == null) {
                continue;
            }
            NodeId root = rootOf(id);
            if (root != null && root.equals(id) && cur.ownership() == Ownership.SHARED) {
                NodeId.Region reg = ensureSharedRegion(next, root);
                HeapNode regNode = next.get(reg);
                next.put(
                        reg,
                        new HeapNode(
                                reg,
                                regNode.ownership(),
                                true,
                                regNode.fields(),
                                writeWildcardFields
                                        ? unionSets(regNode.wildcardFields(), targets)
                                        : regNode.wildcardFields(),
                                unionSets(regNode.elements(), targets),
                                Map.of(),
                                regNode.captures()));
                continue;
            }
            Ownership nextOwn =
                    demoteOutOfUnique && cur.ownership() == Ownership.UNIQUE
                            ? Ownership.LOCAL_FRESH
                            : cur.ownership();
            Set<NodeId> nextWild =
                    writeWildcardFields
                            ? unionSets(cur.wildcardFields(), targets)
                            : cur.wildcardFields();
            Set<NodeId> nextElems =
                    unionSets(flushIndexedInto(cur.elements(), cur.indexedElements()), targets);
            next.put(
                    id,
                    new HeapNode(
                            id,
                            nextOwn,
                            cur.summary(),
                            cur.fields(),
                            nextWild,
                            nextElems,
                            Map.of(),
                            cur.captures()));
        }
        return new AliasHeap(next);
    }

    // ---------------------------------------------------------------- join & widen (§5.3 rule 6)

    static AliasHeap join(AliasHeap a, AliasHeap b) {
        return combine(a, b, false);
    }

    static AliasHeap widen(AliasHeap a, AliasHeap b) {
        return combine(a, b, true);
    }

    private static AliasHeap combine(AliasHeap a, AliasHeap b, boolean widenCaptures) {
        if (a == b) {
            return a;
        }
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        Map<NodeId, HeapNode> out = new LinkedHashMap<>(Math.max(a.nodes.size(), b.nodes.size()));
        for (Map.Entry<NodeId, HeapNode> e : a.nodes.entrySet()) {
            NodeId id = e.getKey();
            HeapNode na = e.getValue();
            HeapNode nb = b.nodes.get(id);
            out.put(id, nb == null ? na : HeapNode.join(na, nb, widenCaptures));
        }
        for (Map.Entry<NodeId, HeapNode> e : b.nodes.entrySet()) {
            if (!a.nodes.containsKey(e.getKey())) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return new AliasHeap(out);
    }

    /**
     * Imports into this heap every node of {@code from} reachable from {@code roots}: a node this
     * heap lacks is copied, a node both hold is joined ({@code BIP070-D8}: a parallel branch's
     * result keeps the provenance it had inside the branch).
     */
    AliasHeap importReachable(AliasHeap from, Set<NodeId> roots) {
        if (from == this || roots.isEmpty()) {
            return this;
        }
        Map<NodeId, HeapNode> next = null;
        for (NodeId id : from.reachable(roots, false)) {
            HeapNode theirs = from.nodes.get(id);
            if (theirs == null) {
                continue;
            }
            HeapNode ours = nodes.get(id);
            HeapNode merged = ours == null ? theirs : HeapNode.join(ours, theirs, false);
            if (!merged.equals(ours)) {
                if (next == null) {
                    next = new LinkedHashMap<>(nodes);
                }
                next.put(id, merged);
            }
        }
        return next == null ? this : new AliasHeap(next);
    }

    // ---------------------------------------------------------------- queries (§5.3 rules 7 & 9)

    /**
     * Standard BFS reachability from {@code start}; {@code shallow == true} returns {@code start}.
     */
    Set<NodeId> reachable(Set<NodeId> start, boolean shallow) {
        return reachableWithMode(start, shallow, true, true);
    }

    private Set<NodeId> reachableWithMode(
            Set<NodeId> start, boolean shallow, boolean includeExternal, boolean expandExternal) {
        if (start == null || start.isEmpty()) {
            return Set.of();
        }
        if (shallow && includeExternal) {
            return start;
        }
        Set<NodeId> visited = new LinkedHashSet<>();
        Deque<NodeId> work = new ArrayDeque<>();
        enqueueWithMode(start, visited, work, includeExternal, expandExternal);
        if (shallow) {
            return visited;
        }
        while (!work.isEmpty()) {
            NodeId id = work.poll();
            HeapNode n = nodes.get(id);
            if (n == null) {
                continue;
            }
            for (Set<NodeId> targets : n.fields().values()) {
                enqueueWithMode(targets, visited, work, includeExternal, expandExternal);
            }
            enqueueWithMode(n.wildcardFields(), visited, work, includeExternal, expandExternal);
            enqueueWithMode(n.elements(), visited, work, includeExternal, expandExternal);
            for (Set<NodeId> targets : n.indexedElements().values()) {
                enqueueWithMode(targets, visited, work, includeExternal, expandExternal);
            }
            if (n.captures() != null) {
                for (CaptureInfo.CapturedSlot slot : n.captures().slots()) {
                    enqueueWithMode(
                            slot.targetNodes(), visited, work, includeExternal, expandExternal);
                }
            }
        }
        return visited;
    }

    private static void enqueueWithMode(
            Set<NodeId> targets,
            Set<NodeId> visited,
            Deque<NodeId> work,
            boolean includeExternal,
            boolean expandExternal) {
        for (NodeId t : targets) {
            boolean isExt = t instanceof NodeId.External;
            if (isExt && !includeExternal) {
                continue;
            }
            if (visited.add(t) && (!isExt || expandExternal)) {
                work.add(t);
            }
        }
    }

    private static void enqueueAll(Set<NodeId> targets, Set<NodeId> visited, Deque<NodeId> work) {
        for (NodeId t : targets) {
            if (visited.add(t)) {
                work.add(t);
            }
        }
    }

    /** Returns every non-null root exposed by {@code ref} (downward reachability, §5.3 rule 7). */
    RootSummary exposes(ValueRef ref) {
        if (ref == null || ref.nodes().isEmpty()) {
            return RootSummary.EMPTY;
        }
        return summarizeNodes(reachable(ref.nodes(), false));
    }

    /**
     * Returns all {@code private} fields of {@code this} exposed by {@code ref}, detecting both
     * {@code FieldProj(This, f)} AND any node reachable from {@code H[This].fields[f]} (Law 15).
     */
    Set<String> exposedPrivateThisFields(ValueRef ref) {
        if (ref == null || ref.nodes().isEmpty()) {
            return Set.of();
        }
        Set<NodeId> reach = reachable(ref.nodes(), false);
        Set<String> exposed = null;
        for (NodeId id : reach) {
            if (id instanceof NodeId.FieldProj fp && fp.parent() instanceof NodeId.This) {
                if (exposed == null) {
                    exposed = new LinkedHashSet<>();
                }
                exposed.add(fp.field());
            }
        }
        HeapNode thisNode = nodes.get(NodeId.This.INSTANCE);
        if (thisNode != null && !thisNode.fields().isEmpty()) {
            for (Map.Entry<String, Set<NodeId>> e : thisNode.fields().entrySet()) {
                Set<NodeId> fieldReach = reachable(e.getValue(), false);
                for (NodeId fn : fieldReach) {
                    if (reach.contains(fn)) {
                        if (exposed == null) {
                            exposed = new LinkedHashSet<>();
                        }
                        exposed.add(e.getKey());
                        break;
                    }
                }
            }
        }
        return exposed != null ? exposed : Set.of();
    }

    /**
     * Returns whose state a mutation of {@code targetNodes} changes via upward reachability through
     * reverse edges (§5.3 rule 7, Law 8).
     */
    RootSummary owners(Set<NodeId> targetNodes, boolean shallow) {
        if (targetNodes == null || targetNodes.isEmpty()) {
            return RootSummary.EMPTY;
        }
        Set<NodeId> seed =
                shallow ? targetNodes : reachableWithMode(targetNodes, false, true, false);
        Map<NodeId, Set<NodeId>> rev = buildReverseAdjacency();
        Set<NodeId> ancestors = new LinkedHashSet<>(seed);
        Deque<NodeId> work = new ArrayDeque<>(seed);
        while (!work.isEmpty()) {
            NodeId cur = work.poll();
            Set<NodeId> parents = rev.get(cur);
            if (parents != null) {
                enqueueAll(parents, ancestors, work);
            }
        }
        return summarizeNodes(ancestors);
    }

    /**
     * Returns {@code true} iff a shallow mutation of {@code targetNodes} is confined to {@code
     * this} itself and shell-encapsulated {@code private} fields of {@code this} (§5.3 rule 1, Law
     * 15), keeping {@code deepMutThis == false}.
     */
    boolean isConfinedToEncapsulatedThis(
            Set<NodeId> targetNodes, boolean shallow, Predicate<String> isEncapsulatedField) {
        if (!shallow || targetNodes == null || targetNodes.isEmpty()) {
            return false;
        }
        RootSummary own = owners(targetNodes, true);
        if (!own.hasThis() || !own.params().isEmpty() || own.hasExternalOrOuter()) {
            return false;
        }
        HeapNode thisNode = nodes.get(NodeId.This.INSTANCE);
        Set<NodeId> encapsulatedTargets = new HashSet<>();
        if (thisNode != null) {
            for (Map.Entry<String, Set<NodeId>> e : thisNode.fields().entrySet()) {
                if (isEncapsulatedField.test(e.getKey())) {
                    encapsulatedTargets.addAll(e.getValue());
                }
            }
        }
        for (NodeId id : targetNodes) {
            if (id instanceof NodeId.This) {
                continue;
            }
            if (id instanceof NodeId.FieldProj fp
                    && fp.parent() instanceof NodeId.This
                    && isEncapsulatedField.test(fp.field())) {
                continue;
            }
            if (id instanceof NodeId.AllocSite && encapsulatedTargets.contains(id)) {
                continue;
            }
            return false;
        }
        return true;
    }

    /**
     * Shallow/deep static aliasing check for call-site exclusivity ({@code BIP007-D9}, §5.3 rule
     * 7).
     */
    boolean staticallyAliases(ValueRef a, boolean aShallow, ValueRef b, boolean bShallow) {
        if (a == null || b == null || a.nodes().isEmpty() || b.nodes().isEmpty()) {
            return false;
        }
        Set<NodeId> ra = reachableForExclusivity(a.nodes(), aShallow);
        Set<NodeId> rb = reachableForExclusivity(b.nodes(), bShallow);
        for (NodeId n : ra) {
            if (rb.contains(n)) {
                return true;
            }
            if (n instanceof NodeId.Region reg) {
                for (NodeId m : rb) {
                    if (m instanceof NodeId.FieldProj fp
                            && fp.field().startsWith("[")
                            && reg.root().equals(rootOf(m))) {
                        return true;
                    }
                }
            }
        }
        for (NodeId m : rb) {
            if (m instanceof NodeId.Region reg) {
                for (NodeId n : ra) {
                    if (n instanceof NodeId.FieldProj fp
                            && fp.field().startsWith("[")
                            && reg.root().equals(rootOf(n))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private Set<NodeId> reachableForExclusivity(Set<NodeId> start, boolean shallow) {
        return reachableWithMode(start, shallow, false, false);
    }

    /**
     * Sound may-alias query used where soundness depends on the answer ({@code for}-loop
     * certification, §5.3 rule 7, Law 13).
     */
    boolean mayAlias(ValueRef a, ValueRef b) {
        if (a == null || b == null || a.nodes().isEmpty() || b.nodes().isEmpty()) {
            return false;
        }
        Set<NodeId> ra = reachable(a.nodes(), false);
        Set<NodeId> rb = reachable(b.nodes(), false);
        for (NodeId n1 : ra) {
            if (rb.contains(n1)) {
                return true;
            }
            HeapNode h1 = nodes.get(n1);
            if (h1 == null || h1.ownership() != Ownership.SHARED) {
                continue;
            }
            for (NodeId n2 : rb) {
                HeapNode h2 = nodes.get(n2);
                if (h2 != null
                        && h2.ownership() == Ownership.SHARED
                        && !distinctAllocSites(n1, n2)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Deep sole-ownership check gating {@code freeze} and transfers into {@code unique} slots
     * (§4.5, §5.3 rule 7).
     */
    boolean isDeeplyUnique(ValueRef ref, Set<NodeId> pinnedNodes) {
        if (ref == null || ref.moved()) {
            return false;
        }
        if (ref.nodes().isEmpty()) {
            return true;
        }
        Set<NodeId> pinned = pinnedNodes != null ? pinnedNodes : Set.of();
        for (NodeId id : reachable(ref.nodes(), false)) {
            HeapNode n = nodes.get(id);
            if (n == null || n.ownership() != Ownership.UNIQUE || pinned.contains(id)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Shortest field/element path explaining why {@link #isDeeplyUnique(ValueRef, Set)} failed, or
     * {@code null} when deeply unique ({@code BIP053} §4.5).
     */
    String deepUniquenessFailureReason(ValueRef ref, Set<NodeId> pinnedNodes) {
        return BorrowLiveness.deepUniquenessFailureReason(this, ref, pinnedNodes);
    }

    /**
     * Returns {@code true} iff every node in {@code ref} is {@code UNIQUE} or {@code LOCAL_FRESH}.
     */
    boolean isOwnedShell(ValueRef ref) {
        if (ref == null || ref.moved() || ref.nodes().isEmpty()) {
            return false;
        }
        for (NodeId id : ref.nodes()) {
            HeapNode n = nodes.get(id);
            if (n == null || n.ownership() == Ownership.SHARED) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns {@code true} iff every node in {@code ref} is {@code LOCAL_FRESH} (and not {@code
     * UNIQUE}).
     */
    boolean isLocalFreshShell(ValueRef ref) {
        if (ref == null || ref.moved() || ref.nodes().isEmpty()) {
            return false;
        }
        boolean anyLocalFresh = false;
        for (NodeId id : ref.nodes()) {
            HeapNode n = nodes.get(id);
            if (n == null || n.ownership() == Ownership.SHARED) {
                return false;
            }
            if (n.ownership() == Ownership.LOCAL_FRESH) {
                anyLocalFresh = true;
            }
        }
        return anyLocalFresh;
    }

    /**
     * Collects all nodes pinned by closures reachable from live bindings or in-flight operands
     * (§5.3 rule 9, Law 14).
     */
    Set<NodeId> pinnedNodes(
            Collection<?> liveBindings,
            Map<Object, ValueRef> env,
            Collection<ValueRef> inFlightRefs) {
        Set<NodeId> roots = new LinkedHashSet<>();
        if (liveBindings != null && env != null) {
            for (Object b : liveBindings) {
                ValueRef r = env.get(b);
                if (r != null && !r.moved() && !r.nodes().isEmpty()) {
                    roots.addAll(r.nodes());
                }
            }
        }
        if (inFlightRefs != null) {
            for (ValueRef r : inFlightRefs) {
                if (r != null && !r.moved() && !r.nodes().isEmpty()) {
                    roots.addAll(r.nodes());
                }
            }
        }
        if (roots.isEmpty()) {
            return Set.of();
        }
        Set<NodeId> liveReach = reachable(roots, false);
        Set<NodeId> capturedSeeds = null;
        for (NodeId id : liveReach) {
            HeapNode n = nodes.get(id);
            if (n != null && n.captures() != null) {
                for (CaptureInfo.CapturedSlot slot : n.captures().slots()) {
                    Set<NodeId> target = resolveCapturedSlotNodes(slot, env);
                    if (!target.isEmpty()) {
                        if (capturedSeeds == null) {
                            capturedSeeds = new LinkedHashSet<>();
                        }
                        capturedSeeds.addAll(target);
                    }
                }
            }
        }
        if (capturedSeeds == null || capturedSeeds.isEmpty()) {
            return Set.of();
        }
        return reachable(capturedSeeds, false);
    }

    /** Resolves a captured slot against the current {@code env} (for captured {@code var}s). */
    static Set<NodeId> resolveCapturedSlotNodes(
            CaptureInfo.CapturedSlot slot, Map<Object, ValueRef> env) {
        if (slot.varBinding() != null && env != null) {
            ValueRef cur = env.get(slot.varBinding());
            if (cur != null && !cur.moved() && !cur.nodes().isEmpty()) {
                return cur.nodes();
            }
        }
        return slot.targetNodes();
    }

    /** Collects combined {@link CaptureInfo} across all nodes in {@code ref}. */
    CaptureInfo captureOf(ValueRef ref) {
        if (ref == null || ref.nodes().isEmpty()) {
            return null;
        }
        CaptureInfo combined = null;
        for (NodeId id : ref.nodes()) {
            HeapNode n = nodes.get(id);
            if (n != null && n.captures() != null) {
                combined = CaptureInfo.join(combined, n.captures());
            }
        }
        return combined;
    }

    // ---------------------------------------------------------------- internal helpers

    private AliasHeap withNode(HeapNode node) {
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        next.put(node.id(), node);
        return new AliasHeap(next);
    }

    private RootSummary summarizeNodes(Set<NodeId> nodeSet) {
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

    private Map<NodeId, Set<NodeId>> buildReverseAdjacency() {
        Map<NodeId, Set<NodeId>> rev = new HashMap<>(nodes.size());
        for (HeapNode n : nodes.values()) {
            NodeId src = n.id();
            for (Set<NodeId> targets : n.fields().values()) {
                addReverse(rev, src, targets);
            }
            addReverse(rev, src, n.wildcardFields());
            addReverse(rev, src, n.elements());
            for (Set<NodeId> targets : n.indexedElements().values()) {
                addReverse(rev, src, targets);
            }
            if (n.captures() != null) {
                for (CaptureInfo.CapturedSlot slot : n.captures().slots()) {
                    addReverse(rev, src, slot.targetNodes());
                }
            }
        }
        return rev;
    }

    private static void addReverse(Map<NodeId, Set<NodeId>> rev, NodeId src, Set<NodeId> targets) {
        for (NodeId dst : targets) {
            rev.computeIfAbsent(dst, k -> new HashSet<>()).add(src);
        }
    }

    private static HeapNode addFieldEdge(HeapNode node, String field, Set<NodeId> add) {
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
                node.captures());
    }

    private static HeapNode addWildcardEdges(HeapNode node, Set<NodeId> add) {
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
                node.captures());
    }

    private static Set<NodeId> flushIndexedInto(
            Set<NodeId> base, Map<Object, Set<NodeId>> indexed) {
        if (indexed == null || indexed.isEmpty()) {
            return base;
        }
        Set<NodeId> out = new LinkedHashSet<>(base);
        for (Set<NodeId> vals : indexed.values()) {
            out.addAll(vals);
        }
        return Collections.unmodifiableSet(out);
    }

    private static Set<NodeId> freezeSet(Set<NodeId> set) {
        if (set == null || set.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(set);
    }

    private static <K> Map<K, Set<NodeId>> freezeMapOfSets(Map<K, Set<NodeId>> map) {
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

    private static Set<NodeId> unionSets(Set<NodeId> a, Set<NodeId> b) {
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

    private static <K> Map<K, Set<NodeId>> unionMapsOfSets(
            Map<K, Set<NodeId>> a, Map<K, Set<NodeId>> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        Map<K, Set<NodeId>> out = new LinkedHashMap<>(a);
        for (Map.Entry<K, Set<NodeId>> e : b.entrySet()) {
            out.merge(e.getKey(), e.getValue(), AliasHeap::unionSets);
        }
        return Collections.unmodifiableMap(out);
    }

    private static Set<NodeId> remapSet(Set<NodeId> set, NodeId from, NodeId to) {
        if (!set.contains(from)) {
            return set;
        }
        Set<NodeId> out = new LinkedHashSet<>(set.size());
        for (NodeId n : set) {
            out.add(n.equals(from) ? to : n);
        }
        return Collections.unmodifiableSet(out);
    }

    private static <K> Map<K, Set<NodeId>> remapMapValues(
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

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof AliasHeap that && nodes.equals(that.nodes));
    }

    @Override
    public int hashCode() {
        return nodes.hashCode();
    }

    @Override
    public String toString() {
        return "AliasHeap" + nodes.keySet();
    }
}
