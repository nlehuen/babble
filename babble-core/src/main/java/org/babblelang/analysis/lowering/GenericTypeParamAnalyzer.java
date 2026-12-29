package org.babblelang.analysis.lowering;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;

/**
 * AST-free generic type-parameter hygiene analyzer over {@link TypedProgramTree} ({@code
 * BIP066-I4}):
 *
 * <ul>
 *   <li>{@code W0020} ({@code UnusedTypeParameter}): a generic type parameter {@code of T} on a
 *       nominal type or function is never referenced in its signature, bounds, parents, or body.
 *   <li>{@code W0020} ({@code TypeParameterUnusedInFormals}): a generic type parameter on a
 *       non-axiom, non-interface function appears solely as the bare return type ({@code fn of T
 *       (...): T}) without appearing in any formal parameter or upper bound.
 * </ul>
 */
public final class GenericTypeParamAnalyzer {
    private final TypedProgramTree tree;
    private final Function<TypeDescriptor, List<TypeVar>> typeVarsOf;
    private final BiFunction<TypeDescriptor, Integer, Type> parentTypeOf;
    private final String sourceName;
    private final Consumer<Diagnostic> emitWarning;

    private GenericTypeParamAnalyzer(
            TypedProgramTree tree,
            Function<TypeDescriptor, List<TypeVar>> typeVarsOf,
            BiFunction<TypeDescriptor, Integer, Type> parentTypeOf,
            String sourceName,
            Consumer<Diagnostic> emitWarning) {
        this.tree = tree;
        this.typeVarsOf = typeVarsOf;
        this.parentTypeOf = parentTypeOf;
        this.sourceName = sourceName;
        this.emitWarning = emitWarning;
    }

    public static void analyze(
            TypedProgramTree tree,
            Function<TypeDescriptor, List<TypeVar>> typeVarsOf,
            BiFunction<TypeDescriptor, Integer, Type> parentTypeOf,
            String sourceName,
            Consumer<Diagnostic> emitWarning) {
        if (tree == null) {
            return;
        }
        new GenericTypeParamAnalyzer(tree, typeVarsOf, parentTypeOf, sourceName, emitWarning).run();
    }

    private void run() {
        if (typeVarsOf != null) {
            for (TypedTypeDecl td : tree.types()) {
                checkTypeDecl(td);
            }
        }
        for (TypedCallable c : tree.callables()) {
            checkCallable(c);
        }
    }

    private void checkTypeDecl(TypedTypeDecl td) {
        if (!td.inFile() || td.typeParameters().isEmpty() || td.typeDescriptor() == null) {
            return;
        }
        List<TypeVar> vars = typeVarsOf.apply(td.typeDescriptor());
        if (vars == null || vars.isEmpty()) {
            return;
        }
        Set<TypeVar> used = new HashSet<>();
        collectTypeVarsInTypeDecl(td, vars, used);
        SourceSpan sp = resolveSpan(td.span());
        if (!sp.hasLocation()) {
            return;
        }
        String tdLabel = td.name() != null ? td.name() : td.typeDescriptor().name;
        for (TypeVar tv : vars) {
            if (!isOptedOut(tv.name()) && !used.contains(tv)) {
                emitWarning.accept(
                        Diagnostic.warning(
                                        DiagnosticCode.W0020,
                                        "Unused type parameter '"
                                                + tv.name()
                                                + "' on '"
                                                + tdLabel
                                                + "'",
                                        sp)
                                .primaryLabel(
                                        "type parameter '" + tv.name() + "' is never referenced")
                                .help(
                                        "remove '"
                                                + tv.name()
                                                + "' or prefix with '_"
                                                + tv.name()
                                                + "' if used as a phantom tag")
                                .build());
            }
        }
    }

    private void checkCallable(TypedCallable c) {
        if (!c.inFile()
                || !c.isFunction()
                || c.declaredEffects().axiom()
                || c.signature() == null
                || c.signature().typeParameters().isEmpty()) {
            return;
        }
        List<TypeVar> vars = c.signature().typeParameters();
        Set<TypeVar> usedInFormalsOrBounds = new HashSet<>();
        for (TypeVar tv : vars) {
            if (tv.bound() != null) {
                collectMatchingTypeVars(tv.bound(), vars, usedInFormalsOrBounds);
            }
        }
        for (org.babblelang.analysis.model.TensorShape.DimConstraint dc :
                c.signature().dimConstraints()) {
            dc.left().collectVars(usedInFormalsOrBounds);
            dc.right().collectVars(usedInFormalsOrBounds);
        }
        for (CallableParam p : c.signature().parameters()) {
            collectMatchingTypeVars(p.type(), vars, usedInFormalsOrBounds);
        }
        for (TypedParam p : c.params()) {
            collectMatchingTypeVars(p.type(), vars, usedInFormalsOrBounds);
            collectMatchingTypeVars(p.declaredType(), vars, usedInFormalsOrBounds);
        }

        Set<TypeVar> usedAnywhere = new HashSet<>(usedInFormalsOrBounds);
        collectMatchingTypeVars(c.signature().result(), vars, usedAnywhere);
        collectMatchingTypeVars(c.declaredReturnType(), vars, usedAnywhere);
        Set<Integer> seen = new HashSet<>();
        if (c.body() != null) {
            collectTypeVarsInExpr(c.body(), vars, usedAnywhere, seen);
        }
        for (TypedParam p : c.params()) {
            if (p.defaultValue() != null) {
                collectTypeVarsInExpr(p.defaultValue(), vars, usedAnywhere, seen);
            }
        }
        for (TypedCallable nested : tree.callables()) {
            if (nested.inFile() && isEnclosedIn(nested, c.id())) {
                if (nested.signature() != null) {
                    collectMatchingTypeVars(nested.signature(), vars, usedAnywhere);
                }
                if (nested.body() != null) {
                    collectTypeVarsInExpr(nested.body(), vars, usedAnywhere, seen);
                }
            }
        }

        SourceSpan sp = resolveSpan(c.span());
        if (!sp.hasLocation()) {
            return;
        }
        for (TypeVar tv : vars) {
            if (isOptedOut(tv.name())) {
                continue;
            }
            if (!usedAnywhere.contains(tv)) {
                emitWarning.accept(
                        Diagnostic.warning(
                                        DiagnosticCode.W0020,
                                        "Unused type parameter '" + tv.name() + "'",
                                        sp)
                                .primaryLabel(
                                        "type parameter '" + tv.name() + "' is never referenced")
                                .help("remove unused type parameter '" + tv.name() + "'")
                                .build());
            } else if (!usedInFormalsOrBounds.contains(tv)
                    && !c.isInterfaceMember()
                    && tv.equals(c.signature().result())) {
                emitWarning.accept(
                        Diagnostic.warning(
                                        DiagnosticCode.W0020,
                                        "Type parameter '"
                                                + tv.name()
                                                + "' is used only as the bare return type and"
                                                + " never in any formal parameter",
                                        sp)
                                .primaryLabel(
                                        "return-only type parameter '"
                                                + tv.name()
                                                + "' cannot be constrained by arguments")
                                .build());
            }
        }
    }

    private boolean isEnclosedIn(TypedCallable candidate, int ancestorCid) {
        int cur = candidate.enclosingCallableId();
        int guard = 0;
        while (cur > 0 && guard++ < 32) {
            if (cur == ancestorCid) {
                return true;
            }
            TypedCallable parent = tree.callable(cur);
            cur = parent != null ? parent.enclosingCallableId() : 0;
        }
        return false;
    }

    private void collectTypeVarsInTypeDecl(
            TypedTypeDecl td, List<TypeVar> targets, Set<TypeVar> out) {
        for (TypeVar tv : targets) {
            if (tv.bound() != null) {
                collectMatchingTypeVars(tv.bound(), targets, out);
            }
        }
        if (parentTypeOf != null && td.typeDescriptor() != null) {
            for (int i = 0; i < td.parents().size(); i++) {
                collectMatchingTypeVars(parentTypeOf.apply(td.typeDescriptor(), i), targets, out);
            }
        }
        Set<Integer> seen = new HashSet<>();
        for (TypedFieldDecl f : td.fields()) {
            collectMatchingTypeVars(f.type(), targets, out);
            collectTypeVarsInExpr(f.initializer(), targets, out, seen);
        }
        for (TypedFieldDecl sf : td.staticFields()) {
            collectMatchingTypeVars(sf.type(), targets, out);
            collectTypeVarsInExpr(sf.initializer(), targets, out, seen);
        }
        for (TypedExpr s : td.bodyStatements()) {
            collectTypeVarsInExpr(s, targets, out, seen);
        }
        for (TypedExpr s : td.staticStatements()) {
            collectTypeVarsInExpr(s, targets, out, seen);
        }
        List<TypedCallable> members = new ArrayList<>();
        members.addAll(td.inits());
        members.addAll(td.methods());
        members.addAll(td.staticMethods());
        for (TypedCallable c : members) {
            if (c.signature() != null) {
                collectMatchingTypeVars(c.signature(), targets, out);
            }
            collectMatchingTypeVars(c.declaredReturnType(), targets, out);
            for (TypedParam p : c.params()) {
                collectMatchingTypeVars(p.type(), targets, out);
                collectMatchingTypeVars(p.declaredType(), targets, out);
                collectTypeVarsInExpr(p.defaultValue(), targets, out, seen);
            }
            collectTypeVarsInExpr(c.body(), targets, out, seen);
        }
    }

    private void collectTypeVarsInExpr(
            TypedExpr expr, List<TypeVar> targets, Set<TypeVar> out, Set<Integer> seen) {
        if (expr == null || out.size() == targets.size() || !seen.add(expr.nodeId())) {
            return;
        }
        collectMatchingTypeVars(expr.type(), targets, out);
        switch (expr) {
            case TypedExpr.LocalDecl ld -> collectMatchingTypeVars(ld.declaredType(), targets, out);
            case TypedExpr.For fe -> collectMatchingTypeVars(fe.varType(), targets, out);
            case TypedExpr.Try te -> {
                for (TypedExpr.TypedCatch c : te.catches()) {
                    collectMatchingTypeVars(c.targetType(), targets, out);
                }
            }
            case TypedExpr.Parallel pe -> {
                for (TypedExpr.ParallelBranch b : pe.branches()) {
                    collectMatchingTypeVars(b.declaredType(), targets, out);
                }
            }
            case TypedExpr.Match me -> {
                for (TypedExpr.TypedMatchArm arm : me.arms()) {
                    collectTypeVarsInPattern(arm.pattern(), targets, out);
                }
            }
            case TypedExpr.CallBabble cb -> collectTypeList(cb.typeArgs(), targets, out);
            case TypedExpr.CallMethod cm -> collectTypeList(cm.typeArgs(), targets, out);
            case TypedExpr.NewBabble nb -> collectTypeList(nb.typeArgs(), targets, out);
            case TypedExpr.ArrayNew an -> collectMatchingTypeVars(an.elementType(), targets, out);
            case TypedExpr.CollectionNew cn -> collectTypeList(cn.typeArgs(), targets, out);
            case TypedExpr.TensorOp to -> collectMatchingTypeVars(to.type(), targets, out);
            case TypedExpr.SeqOp so -> collectMatchingTypeVars(so.type(), targets, out);
            case TypedExpr.FlagSetOp fs -> collectMatchingTypeVars(fs.type(), targets, out);
            case TypedExpr.TypeApplyExpr ta -> collectTypeList(ta.typeArgs(), targets, out);
            case TypedExpr.TypeTest tt -> collectMatchingTypeVars(tt.targetType(), targets, out);
            case TypedExpr.TypeCast tc -> collectMatchingTypeVars(tc.targetType(), targets, out);
            case TypedExpr.TypeDeclExpr tde -> {
                TypedTypeDecl nested = tree.typeDecl(tde.typeDeclId());
                if (nested != null) {
                    collectTypeVarsInTypeDecl(nested, targets, out);
                }
            }
            default -> {}
        }
        TypedTreeWalk.forEachChild(expr, child -> collectTypeVarsInExpr(child, targets, out, seen));
    }

    private static void collectTypeVarsInPattern(
            TypedPattern pat, List<TypeVar> targets, Set<TypeVar> out) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.Bind b -> {
                collectMatchingTypeVars(b.targetType(), targets, out);
                collectTypeVarsInPattern(b.nested(), targets, out);
            }
            case TypedPattern.TypeTest tt -> {
                collectMatchingTypeVars(tt.targetType(), targets, out);
                collectTypeVarsInPattern(tt.nested(), targets, out);
            }
            case TypedPattern.RecordDestructure rd -> {
                collectMatchingTypeVars(rd.targetType(), targets, out);
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    collectMatchingTypeVars(f.fieldType(), targets, out);
                    collectTypeVarsInPattern(f.pattern(), targets, out);
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                collectMatchingTypeVars(sd.targetType(), targets, out);
                collectMatchingTypeVars(sd.elementType(), targets, out);
                collectTypeList(sd.elementTypes(), targets, out);
                for (TypedPattern sub : sd.prefix()) {
                    collectTypeVarsInPattern(sub, targets, out);
                }
            }
            case TypedPattern.Or orPat -> {
                for (TypedPattern alt : orPat.alternatives()) {
                    collectTypeVarsInPattern(alt, targets, out);
                }
            }
            default -> {}
        }
    }

    private static void collectTypeList(List<Type> types, List<TypeVar> targets, Set<TypeVar> out) {
        for (Type t : types) {
            collectMatchingTypeVars(t, targets, out);
        }
    }

    public static void collectMatchingTypeVars(Type type, List<TypeVar> targets, Set<TypeVar> out) {
        if (type == null || out.size() == targets.size()) {
            return;
        }
        Type.anyMatch(
                type,
                t -> {
                    if (t instanceof TypeVar tv) {
                        for (TypeVar target : targets) {
                            if (target.equals(tv)) {
                                out.add(target);
                            }
                        }
                        if (tv.bound() != null && !out.contains(tv)) {
                            collectMatchingTypeVars(tv.bound(), targets, out);
                        }
                    } else if (t instanceof Type.ClassValue cv) {
                        collectTypeList(cv.typeArguments(), targets, out);
                    } else if (t instanceof Type.JavaClassValue jcv) {
                        collectTypeList(jcv.typeArguments(), targets, out);
                    } else if (t instanceof JavaMethodType jm) {
                        collectTypeList(jm.methodTypeArguments(), targets, out);
                    } else if (t instanceof FunctionType fn) {
                        for (TypeVar innerTv : fn.typeParameters()) {
                            if (innerTv.bound() != null) {
                                collectMatchingTypeVars(innerTv.bound(), targets, out);
                            }
                        }
                    }
                    return out.size() == targets.size();
                });
    }

    private static boolean isOptedOut(String name) {
        return name == null || name.isEmpty() || name.startsWith("_");
    }

    private SourceSpan resolveSpan(SourceSpan span) {
        if (span == null || !span.hasLocation()) {
            return SourceSpan.UNKNOWN;
        }
        return span.sourceName() == null && sourceName != null
                ? span.withSourceName(sourceName)
                : span;
    }
}
