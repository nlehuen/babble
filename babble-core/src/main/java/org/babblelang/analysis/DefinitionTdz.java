package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;

/**
 * Which {@code def}/{@code var} bindings may still be undefined when a callable starts running
 * ({@code BIP032}).
 *
 * <p>A function body may name a function defined further down, so that mutually recursive functions
 * can call each other. Reading that name throws {@code Name used before definition} only if the
 * function runs before the later {@code def} has. This analysis follows every read of a function or
 * type binding, and every creation of an anonymous function or object, and collects for each
 * callable the bindings of enclosing frames that may still be undefined on entry: the bindings that
 * the reading frame defines after the read, plus those that may be undefined when the reading frame
 * itself runs. {@link CoreEffectAnalyzer} charges a throw for reading such a binding, and for
 * reading a binding of its own frame before the binding's definition.
 */
final class DefinitionTdz {
    private static final Map<TypedProgramTree, DefinitionTdz> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** Frame (callable id, {@code 0} for the file) to its def/var bindings with their offsets. */
    private final Map<Integer, List<Decl>> frameDecls = new HashMap<>();

    /** Callable id to the bindings of enclosing frames that may be undefined on entry. */
    private final Map<Integer, Set<BindingId>> undefinedOnEntry = new HashMap<>();

    private record Decl(BindingId binding, int start) {}

    /** A callable ({@code type == false}) or type declaration ({@code type == true}). */
    private record Node(boolean type, int id) {}

    /** Set only while {@link #compute} runs, so the cached value never keeps its key alive. */
    private TypedProgramTree tree;

    private DefinitionTdz() {}

    /**
     * Whether reading {@code binding} at {@code at} inside frame {@code frame} of {@code tree} may
     * find it undefined. The cached analysis holds no reference to {@code tree}, so the weak cache
     * releases it with the tree.
     */
    static boolean mayBeUndefinedAt(
            TypedProgramTree tree, int frame, BindingId binding, SourceSpan at) {
        return CACHE.computeIfAbsent(tree, DefinitionTdz::compute)
                .mayBeUndefined(tree, frame, binding, at);
    }

    /** {@code frame} is a callable id, {@code 0} at file level, negative when unknown. */
    private boolean mayBeUndefined(
            TypedProgramTree tree, int frame, BindingId binding, SourceSpan at) {
        if (frame < 0 || binding == null || !isDefOrVar(binding.kind())) {
            return false;
        }
        BindingInfo info = tree.bindingInfo(binding);
        if (info == null || info.isStaticBodyScope()) {
            return false;
        }
        if (!info.inFile()) {
            // Defined by an earlier session input, which ran before this one
            return false;
        }
        if (info.enclosingFunctionCallableId() == frame) {
            int start = start(info.span());
            return start >= 0 && at != null && at.hasOffsets() && start > at.startIndex();
        }
        return undefinedOnEntry.getOrDefault(frame, Set.of()).contains(binding);
    }

    /** The frame {@link #mayBeUndefinedAt} expects for an effect analyzer's owner. */
    static int frame(CoreEffectAnalyzer.OwnerKind kind, int callableId) {
        return switch (kind) {
            case FUNCTION, PRIMARY_CTOR, SECONDARY_CTOR, OBJECT_INIT -> callableId;
            case TOP_LEVEL -> 0;
            case STATIC_BLOCK, PROBE -> -1;
        };
    }

    private static boolean isDefOrVar(BindingId.BindingKind kind) {
        return kind == BindingId.BindingKind.LOCAL_DEF
                || kind == BindingId.BindingKind.LOCAL_VAR
                || kind == BindingId.BindingKind.GLOBAL_DEF
                || kind == BindingId.BindingKind.GLOBAL_VAR;
    }

    private static int start(SourceSpan span) {
        return span != null && span.hasOffsets() ? span.startIndex() : -1;
    }

    // ---- construction ----

    /** Bindings bound to a callable or type declaration ({@code def f = fn ...}). */
    private final Map<BindingId, List<Node>> boundNodes = new HashMap<>();

    /** Seeds: node to the bindings undefined when it may start, before propagation. */
    private final Map<Node, Set<BindingId>> seeds = new HashMap<>();

    /** Propagation edges: a frame's undefined-on-entry set flows into these nodes. */
    private final Map<Node, Set<Node>> edges = new HashMap<>();

    private static DefinitionTdz compute(TypedProgramTree tree) {
        DefinitionTdz tdz = new DefinitionTdz();
        tdz.tree = tree;
        tdz.build();
        tdz.tree = null;
        tdz.frameDecls.clear();
        tdz.boundNodes.clear();
        tdz.seeds.clear();
        tdz.edges.clear();
        return tdz;
    }

    private void build() {
        for (BindingInfo info : tree.bindings().values()) {
            if (info.id() != null
                    && isDefOrVar(info.id().kind())
                    && !info.isStaticBodyScope()
                    && start(info.span()) >= 0) {
                frameDecls
                        .computeIfAbsent(info.enclosingFunctionCallableId(), k -> new ArrayList<>())
                        .add(new Decl(info.id(), start(info.span())));
            }
        }
        for (TypedExpr stmt : tree.topLevelStatements()) {
            collectBound(stmt);
        }
        for (TypedCallable c : tree.callables()) {
            for (TypedParam p : c.params()) {
                collectBound(p.defaultValue());
            }
            collectBound(c.body());
        }
        for (TypedTypeDecl td : tree.types()) {
            for (TypedExpr stmt : td.bodyStatements()) {
                collectBound(stmt);
            }
            for (TypedExpr stmt : td.staticStatements()) {
                collectBound(stmt);
            }
        }
        for (TypedExpr stmt : tree.topLevelStatements()) {
            walk(stmt, 0);
        }
        for (TypedCallable c : tree.callables()) {
            for (TypedParam p : c.params()) {
                walk(p.defaultValue(), c.id());
            }
            walk(c.body(), c.id());
        }
        for (TypedTypeDecl td : tree.types()) {
            Node typeNode = new Node(true, td.id());
            int bodyFrame = -1;
            for (TypedCallable init : td.inits()) {
                link(typeNode, new Node(false, init.id()));
                if (init.isPrimaryConstructor()) {
                    bodyFrame = init.id();
                }
            }
            for (TypedCallable m : td.methods()) {
                link(typeNode, new Node(false, m.id()));
            }
            for (TypedCallable m : td.staticMethods()) {
                link(typeNode, new Node(false, m.id()));
            }
            if (bodyFrame > 0) {
                for (TypedExpr stmt : td.bodyStatements()) {
                    walk(stmt, bodyFrame);
                }
            }
        }
        propagate();
    }

    private void collectBound(TypedExpr expr) {
        if (expr == null) {
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl d && d.binding() != null && !d.isVar()) {
            TypedExpr init = unwrap(d.init());
            List<Node> nodes = new ArrayList<>();
            switch (init) {
                case TypedExpr.Lambda lam -> nodes.add(new Node(false, lam.callableId()));
                case TypedExpr.OverloadLiteral ov -> {
                    for (TypedExpr alt : ov.alternatives()) {
                        if (unwrap(alt) instanceof TypedExpr.Lambda lam) {
                            nodes.add(new Node(false, lam.callableId()));
                        }
                    }
                }
                case TypedExpr.TypeDeclExpr t -> nodes.add(new Node(true, t.typeDeclId()));
                case null, default -> {}
            }
            if (!nodes.isEmpty()) {
                boundNodes.put(d.binding(), nodes);
            }
        }
        TypedTreeWalk.forEachChild(expr, this::collectBound);
    }

    private static TypedExpr unwrap(TypedExpr expr) {
        while (expr instanceof TypedExpr.Block b && b.statements().size() == 1) {
            expr = b.statements().get(0);
        }
        return expr;
    }

    /** Visits {@code expr} running in frame {@code frame}. */
    private void walk(TypedExpr expr, int frame) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case TypedExpr.VarRef ref -> {
                List<Node> targets = boundNodes.get(ref.binding());
                if (targets != null) {
                    for (Node n : targets) {
                        reach(n, frame, start(ref.span()));
                    }
                }
            }
            case TypedExpr.LocalDecl d when boundNodes.containsKey(d.binding()) -> {
                // A bound function runs only when its binding is read; a bound type runs its
                // static code and enum constructors at its definition.
                if (unwrap(d.init()) instanceof TypedExpr.TypeDeclExpr t) {
                    walkStaticCode(t, frame, false);
                }
            }
            case TypedExpr.Lambda lam ->
                    reach(new Node(false, lam.callableId()), frame, start(lam.span()));
            case TypedExpr.TypeDeclExpr t -> walkStaticCode(t, frame, true);
            default -> TypedTreeWalk.forEachChild(expr, child -> walk(child, frame));
        }
    }

    private void walkStaticCode(TypedExpr.TypeDeclExpr t, int frame, boolean anonymous) {
        TypedTypeDecl td = tree.typeDecl(t.typeDeclId());
        if (td == null) {
            return;
        }
        if (anonymous || !td.enumConstants().isEmpty()) {
            reach(new Node(true, td.id()), frame, start(t.span()));
        }
        for (TypedExpr stmt : td.staticStatements()) {
            walk(stmt, frame);
        }
        for (TypedTypeDecl.TypedEnumConstant ec : td.enumConstants()) {
            walk(ec.initExpr(), frame);
        }
    }

    /** {@code node} may start running from frame {@code frame} at offset {@code at} or later. */
    private void reach(Node node, int frame, int at) {
        Set<BindingId> seed = seeds.computeIfAbsent(node, k -> new HashSet<>());
        for (Decl d : frameDecls.getOrDefault(frame, List.of())) {
            if (at < 0 || d.start() > at) {
                seed.add(d.binding());
            }
        }
        if (frame > 0) {
            link(new Node(false, frame), node);
        }
    }

    private void link(Node from, Node to) {
        edges.computeIfAbsent(from, k -> new HashSet<>()).add(to);
    }

    private void propagate() {
        Map<Node, Set<BindingId>> sets = new HashMap<>();
        Deque<Node> work = new ArrayDeque<>();
        for (Map.Entry<Node, Set<BindingId>> e : seeds.entrySet()) {
            sets.computeIfAbsent(e.getKey(), k -> new HashSet<>()).addAll(e.getValue());
            work.add(e.getKey());
        }
        while (!work.isEmpty()) {
            Node from = work.poll();
            Set<BindingId> src = sets.getOrDefault(from, Set.of());
            for (Node to : edges.getOrDefault(from, Set.of())) {
                Set<BindingId> dst = sets.computeIfAbsent(to, k -> new HashSet<>());
                if (dst.addAll(src)) {
                    work.add(to);
                }
            }
        }
        for (Map.Entry<Node, Set<BindingId>> e : sets.entrySet()) {
            if (!e.getKey().type() && !e.getValue().isEmpty()) {
                undefinedOnEntry.put(e.getKey().id(), e.getValue());
            }
        }
    }
}
