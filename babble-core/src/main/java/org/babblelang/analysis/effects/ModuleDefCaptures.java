package org.babblelang.analysis.effects;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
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
 * The module defs a closure, class, object or enum names, directly or through the closures and
 * types nested in it.
 *
 * <p>A callable reads a {@code FILE}-scope binding as a global, so the resolver leaves it out of
 * {@link TypedCallable#capturedBindings()}, and it adds nothing to the closure's or instance's
 * capability ({@code BIP053} §4.8 rule 7 counts lexical captures only; the effect axis tracks
 * globals). Ownership still has to see it: once top-level code creates a closure or type that can
 * reach a module def, the def is no longer unique, so it cannot be moved out, and a def already
 * moved cannot be named ({@code BIP032} round 30).
 */
final class ModuleDefCaptures {
    private final TypedProgramTree tree;

    private ModuleDefCaptures(TypedProgramTree tree) {
        this.tree = tree;
    }

    /** The module defs callable {@code cid} names. */
    static Set<BindingId> ofCallable(TypedProgramTree tree, int cid) {
        return tree.moduleDefsByCallable()
                .computeIfAbsent(
                        cid,
                        id -> {
                            Walk walk = new ModuleDefCaptures(tree).new Walk();
                            walk.callable(tree.callable(id));
                            return Collections.unmodifiableSet(walk.found);
                        });
    }

    /** The module defs type declaration {@code typeDeclId} names. */
    static Set<BindingId> ofType(TypedProgramTree tree, int typeDeclId) {
        return tree.moduleDefsByType()
                .computeIfAbsent(
                        typeDeclId,
                        id -> {
                            Walk walk = new ModuleDefCaptures(tree).new Walk();
                            walk.type(tree.typeDecl(id));
                            return Collections.unmodifiableSet(walk.found);
                        });
    }

    /**
     * The module defs that the closures and types a top-level statement creates name. A def they
     * name before it is defined is demoted once it is, as it would be had they come after it.
     */
    static Set<BindingId> namedByClosuresIn(TypedProgramTree tree, TypedExpr statement) {
        Walk walk = new ModuleDefCaptures(tree).new Walk();
        walk.created(statement);
        return walk.found;
    }

    /**
     * An imported module, a class or a Java class or package is a namespace: it is never unique,
     * never moved, and naming it does not make a closure mutable or borrowed.
     */
    private static boolean isNamespace(Type type) {
        return type instanceof Type.Module
                || type instanceof Type.ClassValue
                || type instanceof Type.JavaClassValue
                || type instanceof Type.JavaPackage;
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

        /** Walks only what the closures and types {@code e} creates run, not {@code e} itself. */
        void created(TypedExpr e) {
            if (e instanceof TypedExpr.Lambda lam) {
                callable(tree.callable(lam.callableId()));
            } else if (e instanceof TypedExpr.TypeDeclExpr td) {
                type(tree.typeDecl(td.typeDeclId()));
            } else if (e instanceof TypedExpr.NoOp noOp && noOp.initCallableId() > 0) {
                callable(tree.callable(noOp.initCallableId()));
            } else if (e != null) {
                TypedTreeWalk.forEachChild(e, this::created);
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
            if (info != null && info.inFile() && info.isFileScope() && !isNamespace(info.type())) {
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
