package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.TestOnly;

/**
 * Cranelift-style Acyclic E-Graph ({@code AEGraph}) for Babble's unified structured {@code HIR}
 * ({@code BIP057-D1}, {@code BIP057-D6}).
 *
 * <p>Guarantees structural acyclicity by construction:
 *
 * <ol>
 *   <li>Every redirect points strictly downward ({@code redirect[id] < id} to a canonical frozen
 *       class).
 *   <li>Once {@link #addAndElaborate} returns class {@code id}, its e-node list and redirect are
 *       permanently frozen.
 *   <li>Every child of an e-node in class {@code id} points to a strictly older frozen class or a
 *       frozen helper class created during {@code id}'s elaboration whose children are strictly
 *       older than {@code id}.
 * </ol>
 *
 * <p>Lexical dominator scoping uses {@link ScopedHashMap} ({@code O(1)} {@link #enterScope()},
 * {@code O(delta)} {@link #exitScope()}), unifying GVN/CSE, store-to-load forwarding, and scoped
 * branch facts without copying maps on control-flow branches.
 */
public final class AeGraph implements EGraphView {
    public static final String MAX_NODES_PROP = "babble.aegraph.maxNodes";
    public static final int DEFAULT_MAX_FUNCTION_NODES = 1024;
    public static final int DEFAULT_MAX_ECLASS_ENODES = 8;
    public static final int DEFAULT_MAX_REWRITE_DEPTH = 3;

    private static final class EClassEntry {
        final int id;
        int redirect = -1;
        final List<ENode> enodes = new ArrayList<>(4);
        ENode constNode;
        IntBounds baseBounds;
        boolean nonNull;
        boolean reflexiveEq;
        boolean droppable;
        boolean pureDroppable;
        boolean nonMutating;

        /** Pure, deterministic and terminating, but maybe throwing ({@code BIP096-D4}). */
        boolean reorderable;

        boolean frozen;

        EClassEntry(int id, boolean droppable, boolean pureDroppable, boolean nonMutating) {
            this.id = id;
            this.droppable = droppable;
            this.pureDroppable = pureDroppable;
            this.nonMutating = nonMutating;
        }
    }

    private final List<EClassEntry> arena = new ArrayList<>();
    private final ScopedHashMap<ENode, Integer> gvn = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, IntBounds> scopedBounds = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, Boolean> scopedNonNull = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, Boolean> scopedDroppable = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, Boolean> scopedPureDroppable = new ScopedHashMap<>();
    private final Map<String, EGraph.CallProps> callProps = new HashMap<>();
    private final List<RewriteRule> rules;
    private final int maxNodes;
    private final int maxEClassNodes;
    private final int maxRewriteDepth;
    private final boolean allowEffectRetainingRewrite;

    private int rewriteDepth = 0;
    private int activeElaboratingId = -1;
    private int freshOpaqueCounter = 0;

    public AeGraph(List<RewriteRule> rules) {
        this(
                rules,
                configuredMaxNodes(),
                DEFAULT_MAX_ECLASS_ENODES,
                DEFAULT_MAX_REWRITE_DEPTH,
                true);
    }

    public AeGraph(List<RewriteRule> rules, int maxNodes, int maxEClassNodes, int maxRewriteDepth) {
        this(rules, maxNodes, maxEClassNodes, maxRewriteDepth, true);
    }

    public AeGraph(
            List<RewriteRule> rules,
            int maxNodes,
            int maxEClassNodes,
            int maxRewriteDepth,
            boolean allowEffectRetainingRewrite) {
        this.rules = List.copyOf(rules);
        this.maxNodes = Math.max(1, maxNodes);
        this.maxEClassNodes = Math.max(1, maxEClassNodes);
        this.maxRewriteDepth = Math.max(0, maxRewriteDepth);
        this.allowEffectRetainingRewrite = allowEffectRetainingRewrite;
    }

    public static int configuredMaxNodes() {
        String prop = System.getProperty(MAX_NODES_PROP);
        if (prop != null && !prop.isBlank()) {
            try {
                int parsed = Integer.parseInt(prop.trim());
                if (parsed > 0) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // Fall back to default budget on invalid system property value.
            }
        }
        return DEFAULT_MAX_FUNCTION_NODES;
    }

    public void enterScope() {
        gvn.enterScope();
        scopedBounds.enterScope();
        scopedNonNull.enterScope();
        scopedDroppable.enterScope();
        scopedPureDroppable.enterScope();
    }

    public void exitScope() {
        scopedPureDroppable.exitScope();
        scopedDroppable.exitScope();
        scopedNonNull.exitScope();
        scopedBounds.exitScope();
        gvn.exitScope();
    }

    public boolean overBudget() {
        return arena.size() >= maxNodes;
    }

    @TestOnly
    public int classCount() {
        return arena.size();
    }

    public void registerCallProps(String symbol, EGraph.CallProps props) {
        if (symbol != null && props != null) {
            callProps.put(symbol, props);
        }
    }

    @Override
    public EGraph.CallProps callProps(String symbol) {
        return callProps.getOrDefault(symbol, EGraph.CallProps.NONE);
    }

    @Override
    public int find(int id) {
        int cur = id;
        while (true) {
            int r = arena.get(cur).redirect;
            if (r < 0) {
                return cur;
            }
            cur = r;
        }
    }

    @TestOnly
    public boolean areEquivalent(int a, int b) {
        return find(a) == find(b);
    }

    @Override
    public Collection<ENode> nodesIn(int classId) {
        EClassEntry entry = arena.get(find(classId));
        return entry.frozen
                ? Collections.unmodifiableList(entry.enodes)
                : new ArrayList<>(entry.enodes);
    }

    @Override
    public ENode constantOf(int classId) {
        return arena.get(find(classId)).constNode;
    }

    @Override
    public IntBounds boundsOf(int classId) {
        int root = find(classId);
        EClassEntry entry = arena.get(root);
        if (entry.constNode != null) {
            Long v = entry.constNode.asIntegralLong();
            if (v != null) {
                return IntBounds.exact(v);
            }
        }
        IntBounds scoped = scopedBounds.get(root);
        return scoped != null ? scoped : entry.baseBounds;
    }

    /** Records scoped {@link IntBounds} on {@code classId} (popped automatically on scope exit). */
    public void recordBounds(int classId, IntBounds bounds) {
        if (bounds == null) {
            return;
        }
        int root = find(classId);
        IntBounds prev = boundsOf(root);
        IntBounds merged = prev == null ? bounds : IntBounds.meet(prev, bounds);
        if (merged == null) {
            return;
        }
        if (scopedBounds.scopeDepth() == 0 && !arena.get(root).frozen) {
            arena.get(root).baseBounds = merged;
        } else {
            scopedBounds.put(root, merged);
        }
    }

    @Override
    public boolean isReflexiveEq(int classId) {
        return arena.get(find(classId)).reflexiveEq;
    }

    @Override
    public boolean isNonNull(int classId) {
        int root = find(classId);
        return arena.get(root).nonNull || Boolean.TRUE.equals(scopedNonNull.get(root));
    }

    /** Marks {@code classId} as guaranteed non-null in the current scope. */
    public void markNonNull(int classId) {
        int root = find(classId);
        if (!arena.get(root).nonNull) {
            if (scopedNonNull.scopeDepth() == 0 && !arena.get(root).frozen) {
                arena.get(root).nonNull = true;
            } else {
                scopedNonNull.put(root, Boolean.TRUE);
            }
        }
    }

    @Override
    public boolean isDroppable(int classId) {
        int root = find(classId);
        return arena.get(root).droppable || Boolean.TRUE.equals(scopedDroppable.get(root));
    }

    /**
     * Marks an already-evaluated throw-only e-class (e.g. a {@code NonNull} or {@code Narrow}
     * already executed in a dominating statement) as droppable for the remainder of the current
     * scope.
     */
    public void markDroppableInScope(int classId) {
        int root = find(classId);
        if (!arena.get(root).droppable) {
            scopedDroppable.put(root, Boolean.TRUE);
        }
        if (!arena.get(root).pureDroppable) {
            scopedPureDroppable.put(root, Boolean.TRUE);
        }
    }

    @Override
    public boolean allowsEffectRetainingRewrite() {
        return allowEffectRetainingRewrite;
    }

    @Override
    public boolean canSwapOperands(int a, int b) {
        int fa = find(a);
        int fb = find(b);
        if (isDroppable(fa) && isDroppable(fb)) {
            return true;
        }
        // Tier 2a (BIP096-I1): allow swapping when at most one side is non-droppable and the
        // droppable side either reads no mutable memory or the non-droppable side cannot mutate
        // memory. Tier 2b (BIP096-D4): two operands that may both throw swap when both are
        // reorderable, and never otherwise (effects, non-termination, literally).
        if (!isDroppable(fa) && !isDroppable(fb)) {
            return isReorderable(fa) && isReorderable(fb);
        }
        if (isDroppable(fa)) {
            return isPureDroppable(fa) || isNonMutating(fb);
        }
        return isPureDroppable(fb) || isNonMutating(fa);
    }

    private boolean isPureDroppable(int classId) {
        int root = find(classId);
        return arena.get(root).pureDroppable || Boolean.TRUE.equals(scopedPureDroppable.get(root));
    }

    private boolean isReorderable(int classId) {
        return arena.get(find(classId)).reorderable || isPureDroppable(classId);
    }

    private boolean isNonMutating(int classId) {
        return arena.get(find(classId)).nonMutating;
    }

    @Override
    public boolean canonicalizesCommutative() {
        return true;
    }

    @Override
    public boolean allowAssociativeExpansion() {
        return rewriteDepth == 0;
    }

    /**
     * Binds {@code key} to {@code targetId} in the current lexical scope's GVN table (used for
     * epoch-keyed store-to-load forwarding without separate forwarding maps).
     */
    public void bindGvn(ENode key, int targetId) {
        ENode canon = canonicalize(key);
        gvn.put(canon, find(targetId));
    }

    /** Allocates a fresh frozen opaque leaf e-class with explicit analysis metadata. */
    public int addOpaque(
            String symbol,
            PrimitiveKind kind,
            boolean droppable,
            boolean nonNull,
            boolean reflexiveEq,
            IntBounds bounds) {
        return addOpaque(
                symbol, kind, droppable, droppable, droppable, nonNull, reflexiveEq, bounds);
    }

    /**
     * Allocates a fresh frozen opaque leaf e-class with separate drop, pure-droppable, and
     * non-mutating flags ({@code BIP096-I1}).
     */
    public int addOpaque(
            String symbol,
            PrimitiveKind kind,
            boolean droppable,
            boolean pureDroppable,
            boolean nonMutating,
            boolean nonNull,
            boolean reflexiveEq,
            IntBounds bounds) {
        String sym = symbol != null ? symbol : ("$op" + (freshOpaqueCounter++));
        ENode node = ENode.opaque(sym, kind);
        EClassEntry entry =
                allocateEntry(
                        node, droppable, pureDroppable && droppable, nonMutating || droppable);
        entry.nonNull = nonNull;
        entry.reflexiveEq =
                (reflexiveEq && kind != PrimitiveKind.FLOAT && kind != PrimitiveKind.DOUBLE)
                        || node.isReflexiveEq();
        entry.baseBounds = bounds;
        entry.frozen = true;
        return entry.id;
    }

    /**
     * Inserts a constant e-node into the graph, reusing any dominating e-class in the current
     * scope.
     */
    public int addConst(Object literal, PrimitiveKind kind) {
        return addAndElaborate(ENode.constVal(literal, kind), true);
    }

    /**
     * Inserts {@code raw} into the acyclic e-graph with canonicalization, eager constant folding,
     * dominator-scoped GVN lookup, and bounded bottom-up elaboration.
     */
    public int addAndElaborate(ENode raw, boolean droppable) {
        return addAndElaborate(raw, droppable, droppable);
    }

    /**
     * Inserts {@code raw} with independent drop-safety ({@code droppable}) and GVN participation
     * ({@code allowGvn}, e.g. for deterministic terminating {@code READ}s whose dominating first
     * load or store already proved non-nullability and initialization).
     */
    public int addAndElaborate(ENode raw, boolean droppable, boolean allowGvn) {
        return addAndElaborate(raw, droppable, allowGvn, false);
    }

    /**
     * Inserts {@code raw}, whose expression is {@code reorderable} when it is pure, deterministic
     * and terminating but may throw ({@code BIP096-D4}, {@code IrEffect.isReorderable}).
     */
    public int addAndElaborate(
            ENode raw, boolean droppable, boolean allowGvn, boolean reorderable) {
        ENode canon = canonicalize(raw);
        if (canon.isConst()) {
            return internConst(canon);
        }
        ENode folded = allChildrenDroppable(canon) ? ENodeConstFolder.tryFold(this, canon) : null;
        if (folded != null) {
            int constId = internConst(folded);
            if (allowGvn) {
                gvn.put(canon, constId);
            }
            return constId;
        }
        if (allowGvn) {
            Integer existing = gvn.get(canon);
            if (existing != null) {
                return find(existing);
            }
        }
        boolean pureDrop = droppable && !isMemoryReadOp(canon) && allChildrenPureDroppable(canon);
        boolean nonMut =
                droppable
                        || (allowGvn
                                && canon.op() != ENode.Op.OPAQUE
                                && allChildrenNonMutating(canon));
        boolean reorder = reorderable && allChildrenReorderable(canon);
        if (arena.size() >= maxNodes) {
            EClassEntry fallback = allocateEntry(canon, droppable, pureDrop, nonMut);
            fallback.reorderable = reorder;
            fallback.frozen = true;
            return fallback.id;
        }
        EClassEntry entry = allocateEntry(canon, droppable, pureDrop, nonMut);
        entry.reorderable = reorder;
        int id = entry.id;
        if (allowGvn) {
            gvn.put(canon, id);
        }
        int prevActive = activeElaboratingId;
        activeElaboratingId = id;
        try {
            elaborateNode(entry, canon, 0, allowGvn);
        } finally {
            activeElaboratingId = prevActive;
        }
        entry.frozen = true;
        return find(id);
    }

    @Override
    public int addHelper(ENode raw) {
        ENode canon = canonicalize(raw);
        if (canon.isConst()) {
            return internConst(canon);
        }
        ENode folded = allChildrenDroppable(canon) ? ENodeConstFolder.tryFold(this, canon) : null;
        if (folded != null) {
            return internConst(folded);
        }
        Integer existing = gvn.get(canon);
        if (existing != null) {
            return find(existing);
        }
        // Helpers must never reference the currently elaborating parent class (acyclicity).
        for (int i = 0; i < canon.arity(); i++) {
            if (find(canon.child(i)) == activeElaboratingId) {
                throw new IllegalStateException(
                        "Cyclic helper edge to active class #" + activeElaboratingId);
            }
        }
        boolean helperDroppable = isSafeHelperOp(canon) && allChildrenDroppable(canon);
        boolean helperPureDrop =
                helperDroppable && !isMemoryReadOp(canon) && allChildrenPureDroppable(canon);
        boolean helperNonMut = isSafeHelperOp(canon) && allChildrenNonMutating(canon);
        EClassEntry helper = allocateEntry(canon, helperDroppable, helperPureDrop, helperNonMut);
        helper.reorderable = isSafeHelperOp(canon) && allChildrenReorderable(canon);
        if (helperDroppable) {
            gvn.put(canon, helper.id);
        }
        helper.frozen = true;
        return helper.id;
    }

    private static boolean isSafeHelperOp(ENode node) {
        return switch (node.op()) {
            case CONST,
                    NOT,
                    NEG,
                    BIT_NOT,
                    ADD,
                    SUB,
                    MUL,
                    BIT_AND,
                    BIT_OR,
                    BIT_XOR,
                    SHL,
                    SHR,
                    USHR,
                    EQ,
                    NEQ,
                    LT,
                    LTE,
                    GT,
                    GTE,
                    STR_ADD,
                    AND,
                    OR,
                    ITE ->
                    true;
            case CALL -> {
                String sym = node.symbol();
                yield AlgebraicRules.SYM_MIN.equals(sym)
                        || AlgebraicRules.SYM_MAX.equals(sym)
                        || AlgebraicRules.SYM_ABS.equals(sym);
            }
            default -> false;
        };
    }

    private int internConst(ENode constNode) {
        Integer existing = gvn.get(constNode);
        if (existing != null) {
            int root = find(existing);
            EClassEntry found = arena.get(root);
            if (found.droppable && constNode.equals(found.constNode)) {
                return root;
            }
        }
        EClassEntry entry = allocateEntry(constNode, true, true, true);
        entry.constNode = constNode;
        entry.nonNull = constNode.literal() != null;
        entry.reflexiveEq = constNode.isReflexiveEq();
        entry.frozen = true;
        gvn.put(constNode, entry.id);
        return entry.id;
    }

    private EClassEntry allocateEntry(
            ENode node, boolean droppable, boolean pureDroppable, boolean nonMutating) {
        int id = arena.size();
        EClassEntry entry = new EClassEntry(id, droppable, pureDroppable, nonMutating);
        entry.enodes.add(node);
        updateEntryMetadata(entry, node);
        arena.add(entry);
        return entry;
    }

    private void updateEntryMetadata(EClassEntry entry, ENode node) {
        if (node.isConst() && entry.constNode == null) {
            entry.constNode = node;
        }
        if (node.isReflexiveEq()) {
            entry.reflexiveEq = true;
        }
        if (node.isGuaranteedNonNull() || isPrimitiveBoxNode(node)) {
            entry.nonNull = true;
        }
    }

    private boolean isPrimitiveBoxNode(ENode node) {
        if (node.op() != ENode.Op.CONVERT
                || node.kind() != PrimitiveKind.NONE
                || node.arity() != 1) {
            return false;
        }
        for (ENode ch : nodesIn(node.child(0))) {
            if (ch.kind().isPrimitive()) {
                return true;
            }
        }
        return false;
    }

    private boolean allChildrenDroppable(ENode node) {
        for (int i = 0; i < node.arity(); i++) {
            if (!isDroppable(node.child(i))) {
                return false;
            }
        }
        return true;
    }

    private boolean allChildrenPureDroppable(ENode node) {
        for (int i = 0; i < node.arity(); i++) {
            if (!isPureDroppable(node.child(i))) {
                return false;
            }
        }
        return true;
    }

    private boolean allChildrenReorderable(ENode node) {
        for (int i = 0; i < node.arity(); i++) {
            if (!isReorderable(node.child(i))) {
                return false;
            }
        }
        return true;
    }

    private boolean allChildrenNonMutating(ENode node) {
        for (int i = 0; i < node.arity(); i++) {
            if (!isNonMutating(node.child(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMemoryReadOp(ENode node) {
        return switch (node.op()) {
            case FIELD_GET, JAVA_FIELD_GET, ARRAY_GET -> true;
            case NAME_READ -> !(node.literal() instanceof Integer ep && ep < 0);
            default -> false;
        };
    }

    private ENode canonicalize(ENode node) {
        int n = node.arity();
        if (n == 0) {
            return node;
        }
        int[] kids = new int[n];
        boolean changed = false;
        for (int i = 0; i < n; i++) {
            int c = node.child(i);
            int fc = find(c);
            kids[i] = fc;
            if (fc != c) {
                changed = true;
            }
        }
        if (n == 2 && isCommutative(node) && canSwapOperands(kids[0], kids[1])) {
            int a = kids[0];
            int b = kids[1];
            boolean aConst = constantOf(a) != null;
            boolean bConst = constantOf(b) != null;
            boolean swap = (aConst && !bConst) || (aConst == bConst && a > b);
            if (swap) {
                kids[0] = b;
                kids[1] = a;
                changed = true;
            }
        }
        return changed ? node.withChildren(kids) : node;
    }

    private boolean isCommutative(ENode node) {
        if (node.op().isCommutativeBinaryOp()) {
            return true;
        }
        return node.op() == ENode.Op.CALL
                && node.arity() == 2
                && callProps(node.symbol()).commutative();
    }

    private void elaborateNode(EClassEntry entry, ENode node, int depth, boolean allowGvn) {
        if (entry.redirect >= 0 || depth > maxRewriteDepth) {
            return;
        }
        List<Integer> pendingUnions = new ArrayList<>(2);
        List<ENode> pendingAdds = new ArrayList<>(4);
        MatchRecorder recorder =
                new MatchRecorder() {
                    @Override
                    public void union(int classId, int targetClassId) {
                        if (find(classId) == entry.id) {
                            pendingUnions.add(targetClassId);
                        }
                    }

                    @Override
                    public void addAndUnion(int classId, ENode replacement) {
                        if (find(classId) == entry.id) {
                            pendingAdds.add(replacement);
                        }
                    }
                };

        int prevDepth = rewriteDepth;
        rewriteDepth = depth;
        try {
            for (RewriteRule rule : rules) {
                rule.apply(this, entry.id, node, recorder);
                if (!pendingUnions.isEmpty()) {
                    break;
                }
            }
        } finally {
            rewriteDepth = prevDepth;
        }

        for (int target : pendingUnions) {
            if (tryRedirectDownward(entry, node, target, allowGvn)) {
                return;
            }
        }

        for (ENode altRaw : pendingAdds) {
            if (entry.redirect >= 0) {
                return;
            }
            ENode altCanon = canonicalize(altRaw);
            if (referencesSelf(altCanon, entry.id)) {
                continue;
            }
            ENode folded =
                    altCanon.isConst()
                            ? altCanon
                            : (allChildrenDroppable(altCanon)
                                    ? ENodeConstFolder.tryFold(this, altCanon)
                                    : null);
            if (folded != null) {
                if (!entry.droppable && !allowEffectRetainingRewrite) {
                    continue;
                }
                Integer existingConst = gvn.get(folded);
                if (existingConst != null && find(existingConst) < entry.id) {
                    int rootConst = find(existingConst);
                    EClassEntry ce = arena.get(rootConst);
                    if (ce.droppable && folded.equals(ce.constNode)) {
                        if (tryRedirectDownward(entry, node, rootConst, allowGvn)) {
                            return;
                        }
                    }
                }
                if (entry.constNode == null) {
                    if (allChildrenDroppable(altCanon) || allowEffectRetainingRewrite) {
                        entry.droppable = true;
                        entry.pureDroppable = true;
                        entry.nonMutating = true;
                        entry.constNode = folded;
                        entry.nonNull |= folded.literal() != null;
                        entry.reflexiveEq |= folded.isReflexiveEq();
                        if (!entry.enodes.contains(folded)
                                && entry.enodes.size() < maxEClassNodes) {
                            entry.enodes.add(folded);
                        }
                        if (allowGvn) {
                            gvn.put(folded, entry.id);
                        }
                    }
                }
                continue;
            }
            if (allowGvn) {
                Integer existing = gvn.get(altCanon);
                if (existing != null && find(existing) < entry.id) {
                    if (tryRedirectDownward(entry, node, existing, allowGvn)) {
                        return;
                    }
                }
            }
            if (entry.enodes.size() < maxEClassNodes && !entry.enodes.contains(altCanon)) {
                entry.enodes.add(altCanon);
                updateEntryMetadata(entry, altCanon);
                if (allowGvn) {
                    gvn.put(altCanon, entry.id);
                }
                if (depth + 1 <= maxRewriteDepth) {
                    elaborateNode(entry, altCanon, depth + 1, allowGvn);
                    if (entry.redirect >= 0) {
                        return;
                    }
                }
            }
        }
    }

    private boolean tryRedirectDownward(
            EClassEntry entry, ENode primaryNode, int target, boolean allowGvn) {
        int t = find(target);
        if (t == entry.id) {
            return false;
        }
        if (t < entry.id) {
            EClassEntry targetEntry = arena.get(t);
            if (entry.constNode != null && targetEntry.constNode == null) {
                if (!targetEntry.droppable && !allowEffectRetainingRewrite) {
                    return false;
                }
                targetEntry.constNode = entry.constNode;
                targetEntry.droppable = true;
                targetEntry.pureDroppable = true;
                targetEntry.nonMutating = true;
            }
            targetEntry.nonNull |= entry.nonNull;
            targetEntry.reflexiveEq |= entry.reflexiveEq;
            entry.redirect = t;
            if (allowGvn) {
                gvn.put(primaryNode, t);
            }
            return true;
        }
        // Target is a freshly created helper (> entry.id): absorb its enodes without violating
        // strict downward redirects.
        EClassEntry helper = arena.get(t);
        for (ENode hn : helper.enodes) {
            if (!referencesSelf(hn, entry.id)
                    && entry.enodes.size() < maxEClassNodes
                    && !entry.enodes.contains(hn)) {
                if (hn.isConst() && !entry.droppable && !allowEffectRetainingRewrite) {
                    continue;
                }
                entry.enodes.add(hn);
                if (!hn.isConst() || entry.droppable) {
                    updateEntryMetadata(entry, hn);
                }
                if (allowGvn && (!hn.isConst() || entry.droppable)) {
                    gvn.put(hn, entry.id);
                }
            }
        }
        return false;
    }

    private boolean referencesSelf(ENode node, int selfId) {
        for (int i = 0; i < node.arity(); i++) {
            if (find(node.child(i)) == selfId) {
                return true;
            }
        }
        return false;
    }

    /**
     * Verifies the Cranelift AEGraph structural acyclicity invariant across the entire arena (used
     * under {@code -Dbabble.verify=true} and by Tier-3 property tests).
     */
    public void verifyAcyclicityInvariants() {
        int n = arena.size();
        int[] color = new int[n]; // 0=unvisited, 1=visiting, 2=done
        for (int id = 0; id < n; id++) {
            EClassEntry e = arena.get(id);
            if (!e.frozen) {
                throw new AssertionError("Class #" + id + " is not frozen");
            }
            if (e.redirect >= 0) {
                if (e.redirect >= id) {
                    throw new AssertionError(
                            "Non-downward redirect: #" + id + " -> #" + e.redirect);
                }
                if (arena.get(e.redirect).redirect >= 0) {
                    throw new AssertionError(
                            "Redirect target #" + e.redirect + " is not canonical");
                }
            } else if (e.constNode != null && !isDroppable(id)) {
                throw new AssertionError(
                        "Non-droppable canonical class #" + id + " carries constNode");
            }
        }
        for (int id = 0; id < n; id++) {
            if (arena.get(id).redirect < 0 && color[id] == 0) {
                dfsCheckAcyclic(id, color);
            }
        }
    }

    private void dfsCheckAcyclic(int id, int[] color) {
        color[id] = 1;
        EClassEntry e = arena.get(id);
        for (ENode node : e.enodes) {
            for (int i = 0; i < node.arity(); i++) {
                int ch = find(node.child(i));
                if (color[ch] == 1) {
                    throw new AssertionError("Cycle detected through class #" + ch);
                }
                if (color[ch] == 0) {
                    dfsCheckAcyclic(ch, color);
                }
            }
        }
        color[id] = 2;
    }
}
