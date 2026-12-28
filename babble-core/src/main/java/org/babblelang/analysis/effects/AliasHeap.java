package org.babblelang.analysis.effects;

import static org.babblelang.analysis.effects.AliasHeapModel.*;

import com.google.errorprone.annotations.CheckReturnValue;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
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
public final class AliasHeap {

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

    public static final AliasHeap EMPTY =
            new AliasHeap(Map.of(NodeId.External.INSTANCE, EXTERNAL_NODE));

    private final Map<NodeId, HeapNode> nodes;

    public AliasHeap(Map<NodeId, HeapNode> nodes) {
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

    public Map<NodeId, HeapNode> nodes() {
        return nodes;
    }

    public HeapNode node(NodeId id) {
        return nodes.get(id);
    }

    // ---------------------------------------------------------------- seeding (§5.3 rule 1)

    /**
     * Seeds a parameter node ({@code UNIQUE} when declared {@code unique}, else {@code SHARED} with
     * {@code Region}).
     */
    public AliasHeap seedParam(int index, boolean uniqueParam) {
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
    public AliasHeap seedThis() {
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
    public AliasHeap ensureOuterBinding(Object binding) {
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
    public AliasHeap seedCallbackReturn(int cbIdx, boolean uniqueResult) {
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
    public AllocResult allocate(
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
    public AliasHeap mergeRecentIntoSummary(int siteId) {
        if (!nodes.containsKey(new NodeId.AllocSite(siteId, true))) {
            return this;
        }
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        mergeRecentIntoSummary(next, siteId);
        return new AliasHeap(next);
    }

    /** Creates or joins into a summarized allocation node {@code AllocSite(siteId, false)}. */
    public AliasHeap ensureSummarizedAlloc(int siteId, Ownership ownership) {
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
    public ReadResult readField(ValueRef base, String field, boolean encapsulatedThisField) {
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
                if (next == null) {
                    next = new LinkedHashMap<>(nodes);
                }
                if (!next.containsKey(fp)) {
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
                next.put(id, addFieldEdge(next.get(id), field, Set.of(fp)));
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
                    if (!field.startsWith("[")) {
                        out.addAll(cur.elements());
                        for (Set<NodeId> iv : cur.indexedElements().values()) {
                            out.addAll(iv);
                        }
                    }
                    if (out.isEmpty() && cur.wildcardFields().isEmpty()) {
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
                    if (!field.startsWith("[")) {
                        for (Set<NodeId> iv : cur.indexedElements().values()) {
                            out.addAll(iv);
                        }
                    }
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
    public AliasHeap writeField(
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
     * The targets stored under {@code constIndexKey} in every node of {@code base}, when each is an
     * unpinned, non-summary UNIQUE container tracking that index exactly; null otherwise (BIP032
     * round 28: tuple spread exclusivity).
     */
    public Set<NodeId> exactIndexedElements(
            ValueRef base, Object constIndexKey, Set<NodeId> pinned) {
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

    private static boolean hasNamedObjectFields(HeapNode cur) {
        for (String k : cur.fields().keySet()) {
            if (!k.isEmpty() && k.charAt(0) != '[') {
                return true;
            }
        }
        return false;
    }

    public ReadResult readElement(ValueRef base, Object constIndexKey, Set<NodeId> pinnedNodes) {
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
            boolean hasObjFields = !(id instanceof NodeId.Region) && hasNamedObjectFields(cur);
            // Fast path: strong constant-index tracking on unpinned, non-summary UNIQUE container
            if (constIndexKey != null
                    && !hasObjFields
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
            if (hasObjFields) {
                for (Map.Entry<String, Set<NodeId>> fe : cur.fields().entrySet()) {
                    if (!fe.getKey().isEmpty() && fe.getKey().charAt(0) != '[') {
                        out.addAll(fe.getValue());
                    }
                }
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
    public AliasHeap writeElement(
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
    public AliasHeap demoteShallow(Set<NodeId> roots, Ownership maxOwnership) {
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
    public AliasHeap demoteReachable(Set<NodeId> roots, Ownership maxOwnership) {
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
    public AliasHeap escapeToExternal(ValueRef ref) {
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
    public AliasHeap havocMutGraph(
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
                if (tn == null || (tn.ownership() != Ownership.UNIQUE && !tn.frozen())) {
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

    public static AliasHeap join(AliasHeap a, AliasHeap b) {
        return combine(a, b, false);
    }

    public static AliasHeap widen(AliasHeap a, AliasHeap b) {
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
    public AliasHeap importReachable(AliasHeap from, Set<NodeId> roots) {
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

    /**
     * Marks every node reachable from {@code roots} (excluding {@code excludeRoots} and any node
     * rooted at {@link NodeId.External}) as deeply immutable ({@code BIP101-D1}).
     */
    public AliasHeap markFrozen(Set<NodeId> roots, Set<NodeId> excludeRoots) {
        if (roots == null || roots.isEmpty()) {
            return this;
        }
        Set<NodeId> excl = excludeRoots != null ? excludeRoots : Set.of();
        Map<NodeId, HeapNode> next = null;
        for (NodeId id : reachable(roots, false)) {
            if (excl.contains(id) || rootOf(id) instanceof NodeId.External) {
                continue;
            }
            HeapNode cur = nodes.get(id);
            if (cur != null && !cur.frozen()) {
                if (next == null) {
                    next = new LinkedHashMap<>(nodes);
                }
                next.put(id, cur.withFrozen(true));
            }
        }
        return next != null ? new AliasHeap(next) : this;
    }

    public Set<NodeId> reachable(Set<NodeId> start, boolean shallow) {
        return AliasHeapQueries.reachable(this, start, shallow);
    }

    public RootSummary exposes(ValueRef ref) {
        return AliasHeapQueries.exposes(this, ref);
    }

    public Set<String> exposedPrivateThisFields(ValueRef ref) {
        return AliasHeapQueries.exposedPrivateThisFields(this, ref);
    }

    public RootSummary owners(Set<NodeId> targetNodes, boolean shallow) {
        return AliasHeapQueries.owners(this, targetNodes, shallow);
    }

    public boolean isConfinedToEncapsulatedThis(
            Set<NodeId> targetNodes, boolean shallow, Predicate<String> isEncapsulatedField) {
        return AliasHeapQueries.isConfinedToEncapsulatedThis(
                this, targetNodes, shallow, isEncapsulatedField);
    }

    public boolean staticallyAliases(ValueRef a, boolean aShallow, ValueRef b, boolean bShallow) {
        return AliasHeapQueries.staticallyAliases(this, a, aShallow, b, bShallow);
    }

    public Set<NodeId> reachableForExclusivity(Set<NodeId> start, boolean shallow) {
        return AliasHeapQueries.reachableForExclusivity(this, start, shallow);
    }

    public boolean mayAlias(ValueRef a, ValueRef b) {
        return AliasHeapQueries.mayAlias(this, a, b);
    }

    public boolean isDeeplyUnique(ValueRef ref, Set<NodeId> pinnedNodes) {
        return AliasHeapQueries.isDeeplyUnique(this, ref, pinnedNodes);
    }

    public String deepUniquenessFailureReason(ValueRef ref, Set<NodeId> pinnedNodes) {
        return AliasHeapQueries.deepUniquenessFailureReason(this, ref, pinnedNodes);
    }

    public boolean isOwnedShell(ValueRef ref) {
        return AliasHeapQueries.isOwnedShell(this, ref);
    }

    public boolean isLocalFreshShell(ValueRef ref) {
        return AliasHeapQueries.isLocalFreshShell(this, ref);
    }

    public Set<NodeId> pinnedNodes(
            Collection<?> liveBindings,
            Map<Object, ValueRef> env,
            Collection<ValueRef> inFlightRefs) {
        return AliasHeapQueries.pinnedNodes(this, liveBindings, env, inFlightRefs);
    }

    public static Set<NodeId> resolveCapturedSlotNodes(
            CaptureInfo.CapturedSlot slot, Map<Object, ValueRef> env) {
        return AliasHeapQueries.resolveCapturedSlotNodes(slot, env);
    }

    public CaptureInfo captureOf(ValueRef ref) {
        return AliasHeapQueries.captureOf(this, ref);
    }

    // ---------------------------------------------------------------- internal helpers

    private AliasHeap withNode(HeapNode node) {
        Map<NodeId, HeapNode> next = new LinkedHashMap<>(nodes);
        next.put(node.id(), node);
        return new AliasHeap(next);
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
