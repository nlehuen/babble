package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;

/**
 * The module defs a closure, class or object names, directly or through the closures and types
 * nested in it.
 *
 * <p>A callable reads a {@code FILE}-scope binding as a global, so the resolver leaves it out of
 * {@link TypedCallable#capturedBindings()}. When top-level code creates the closure or type, these
 * bindings join its captures, so the use-after-move check, the demotion of captured {@code unique}
 * values and closure capabilities ({@code BIP053} §4.8 rule 7) see them as they see any other
 * capture ({@code BIP032} round 30).
 */
final class ModuleDefCaptures {
    private final TypedProgramTree tree;

    private ModuleDefCaptures(TypedProgramTree tree) {
        this.tree = tree;
    }

    /** {@code captured} followed by the module defs callable {@code cid} names. */
    static List<BindingId> withCallable(TypedProgramTree tree, List<BindingId> captured, int cid) {
        Walk walk = new ModuleDefCaptures(tree).new Walk();
        walk.callable(tree.callable(cid));
        return join(captured, walk.found);
    }

    /** {@code captured} followed by the module defs type declaration {@code typeDeclId} names. */
    static List<BindingId> withType(
            TypedProgramTree tree, List<BindingId> captured, int typeDeclId) {
        Walk walk = new ModuleDefCaptures(tree).new Walk();
        walk.type(tree.typeDecl(typeDeclId));
        return join(captured, walk.found);
    }

    private static List<BindingId> join(List<BindingId> captured, Set<BindingId> moduleDefs) {
        if (moduleDefs.isEmpty()) {
            return captured;
        }
        Set<BindingId> all = new LinkedHashSet<>(captured != null ? captured : List.of());
        all.addAll(moduleDefs);
        return new ArrayList<>(all);
    }

    private final class Walk {
        final Set<BindingId> found = new LinkedHashSet<>();
        final Set<Integer> seenCallables = new HashSet<>();
        final Set<Integer> seenTypes = new HashSet<>();

        void callable(TypedCallable c) {
            if (c == null || !seenCallables.add(c.id())) {
                return;
            }
            for (TypedParam p : c.params()) {
                expr(p.defaultValue());
            }
            expr(c.body());
        }

        void type(TypedTypeDecl td) {
            if (td == null || !seenTypes.add(td.id())) {
                return;
            }
            for (TypedFieldDecl f : td.fields()) {
                expr(f.initializer());
            }
            for (TypedFieldDecl f : td.staticFields()) {
                expr(f.initializer());
            }
            td.inits().forEach(this::callable);
            td.methods().forEach(this::callable);
            td.staticMethods().forEach(this::callable);
            td.bodyStatements().forEach(this::expr);
            td.staticStatements().forEach(this::expr);
            for (TypedTypeDecl.TypedEnumConstant c : td.enumConstants()) {
                expr(c.initExpr());
            }
        }

        void expr(TypedExpr e) {
            if (e == null) {
                return;
            }
            BindingId b =
                    e instanceof TypedExpr.VarRef ref
                            ? ref.binding()
                            : e instanceof TypedExpr.Assign assign ? assign.binding() : null;
            BindingInfo info = b != null ? tree.bindingInfo(b) : null;
            // An imported module is a namespace: it is never unique, never moved, and naming it
            // does not make a closure mutable.
            if (info != null
                    && info.inFile()
                    && info.isFileScope()
                    && !(info.type() instanceof Type.Module)) {
                found.add(b);
            }
            if (e instanceof TypedExpr.Lambda lam) {
                callable(tree.callable(lam.callableId()));
            } else if (e instanceof TypedExpr.TypeDeclExpr td) {
                type(tree.typeDecl(td.typeDeclId()));
            } else if (e instanceof TypedExpr.NoOp noOp && noOp.initCallableId() > 0) {
                callable(tree.callable(noOp.initCallableId()));
            }
            TypedTreeWalk.forEachChild(e, this::expr);
        }
    }
}
