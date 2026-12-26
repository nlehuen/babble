package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;

/**
 * Type-annotation resolution and validation for {@link Type.Tuple} and variadic type parameter
 * packs ({@code BIP059-D2}, {@code BIP059-D3}, {@code BIP059-D4}, {@code BIP059-D6}, {@code
 * BIP015-P4}).
 */
final class TupleTypeAnnotations {
    private TupleTypeAnnotations() {}

    /**
     * Whether {@code simple} (which resolved to a variadic {@link Type.TypeVar}) stands directly in
     * a pack-expansion site: {@code fn (args: Args...)}, {@code fn (Args...)}, or a parenthesized
     * {@code typeArg} with trailing {@code ...} ({@code tuple of (Args...)}, {@code Memo of
     * (Args..., R)}).
     */
    static boolean isPackExpansionPosition(TypeAnnotations ann, AstType.Simple simple) {
        if (simple.nullMod() != AstType.NullMod.NONE) {
            return false;
        }
        AstNode p = ann.checker.parent(simple);
        if (p instanceof AstType.Qualified) {
            p = ann.checker.parent(p);
        }
        if (p instanceof AstType.TypeArg.TypeOrDimRef td) {
            return td.pack();
        }
        if (p instanceof AstExpr.Param fp) {
            return fp.restKind() != AstType.RestKind.NONE;
        }
        if (p instanceof AstType.FnTypeParam ftp) {
            return ftp.restKind() != AstType.RestKind.NONE;
        }
        return false;
    }

    /** Resolves {@code tuple} or {@code tuple of (...)} in a type annotation. */
    static Type instantiateTupleType(
            TypeAnnotations ann, AstType.Simple simple, ScopeNode scope, boolean allowRaw) {
        if (simple.typeArgs() == null) {
            if (allowRaw) {
                return new Type.JavaInstance(org.babblelang.runtime.jvm.Tuple.class);
            }
            ann.checker.warn("Missing type arguments: tuple", simple);
            return Type.ERROR;
        }
        AstType.TypeArgs targCtx = simple.typeArgs();
        if (!targCtx.parenthesized()
                && targCtx.args().size() == 1
                && targCtx.args().getFirst() instanceof AstType.TypeArg.TypeOrDimRef singleRef) {
            AstType inner = ScopeAnalysis.stripCapPrefix(singleRef.type());
            Type elem = ann.annotation(inner, scope, false);
            if (elem == Type.ERROR) {
                return Type.ERROR;
            }
            Capability cap =
                    resolveSingleStoredCap(
                            ann,
                            ScopeAnalysis.capPrefixOf(singleRef.type()),
                            TypeAnnotations.singleSimpleType(inner),
                            inner,
                            elem,
                            scope);
            return new Type.Tuple(List.of(new Type.TupleElem(elem, cap, false)));
        }
        List<AstType.TypeArg> typeArgs = targCtx.args();
        if (typeArgs.isEmpty()) {
            return Type.Tuple.EMPTY;
        }
        List<Type.TupleElem> elems = new ArrayList<>(typeArgs.size());
        for (AstType.TypeArg ta : typeArgs) {
            AstType tc = ScopeAnalysis.typeArgType(ta);
            if (tc == null) {
                ann.checker.warn("Expected type argument, got dimension expression", ta);
                return Type.ERROR;
            }
            String bare = TensorTypeAnnotations.bareUnqualifiedId(tc);
            if (ScopeAnalysis.isTypeArgPack(ta) && "dyn".equals(bare)) {
                return new Type.ShapeArg(TensorShape.DYN_RANK);
            }
            if ("dyn".equals(bare)
                    && ann.resolveTypeVar("dyn", ta, scope) == null
                    && TypeChecker.resolveName(null, "dyn", scope) == null) {
                return new Type.DimArg(TensorShape.DYN_DIM, null);
            }
            Type resolved = ann.annotation(tc, scope, false);
            if (resolved == Type.ERROR) {
                return Type.ERROR;
            }
            Capability cap =
                    resolveSingleStoredCap(
                            ann,
                            ScopeAnalysis.capPrefixOf(tc),
                            TypeAnnotations.singleSimpleType(tc),
                            tc,
                            resolved,
                            scope);
            if (ScopeAnalysis.isTypeArgPack(ta)) {
                if (resolved instanceof Type.TypeVar tv && tv.isVariadic()) {
                    elems.add(new Type.TupleElem(tv, cap, true));
                } else if (resolved instanceof Type.Tuple inner) {
                    for (Type.TupleElem ie : inner.elements()) {
                        Capability mergedCap =
                                cap == Capability.CONST_SHARED
                                        ? ie.capability()
                                        : (ann.checker.isDeeplyImmutable(ie.type())
                                                ? Capability.CONST_SHARED
                                                : cap);
                        elems.add(new Type.TupleElem(ie.type(), mergedCap, ie.spread()));
                    }
                } else {
                    ann.checker.warn(
                            "Type error: pack expansion ... requires a variadic type parameter or tuple type, got "
                                    + resolved,
                            ta);
                    return Type.ERROR;
                }
            } else {
                elems.add(new Type.TupleElem(resolved, cap, false));
            }
        }
        return new Type.Tuple(elems);
    }

    private static Capability resolveSingleStoredCap(
            TypeAnnotations ann,
            AstType.CapPrefix cp,
            AstType.Simple argSimple,
            AstNode at,
            Type elemType,
            ScopeNode scope) {
        Capability cap;
        if (cp != null && cp.isBorrowed() && !cp.isMut()) {
            cap = Capability.CONST_BORROWED;
        } else if (cp == null) {
            Capability aliasCap = ann.aliasCapability(argSimple, scope);
            cap =
                    aliasCap == Capability.CONST_BORROWED
                            ? Capability.CONST_BORROWED
                            : ann.resolvePrefixOrAliasCap(
                                    null, argSimple, scope, Capability.Position.STORED, at);
        } else {
            cap = ann.resolveCapOrReport(cp, Capability.Position.STORED, at);
        }
        if (ann.checker.isDeeplyImmutable(elemType)) {
            cap = Capability.CONST_SHARED;
        }
        return cap;
    }

    /**
     * Resolves parenthesized {@code typeArg}s on a non-tuple generic type (or {@code expr of
     * (...)}); pack arguments {@code Args...} wrap into {@code tuple of (Args...)}.
     */
    static Type resolveTypeArg(TypeAnnotations ann, AstType.TypeArg ta, ScopeNode scope) {
        AstType tc = ScopeAnalysis.typeArgType(ta);
        if (tc == null) {
            return TensorTypeAnnotations.resolveDimOrLabelTypeArg(ann, ta, scope);
        }
        String bare = TensorTypeAnnotations.bareUnqualifiedId(tc);
        if (ScopeAnalysis.isTypeArgPack(ta) && "dyn".equals(bare)) {
            return new Type.ShapeArg(TensorShape.DYN_RANK);
        }
        if ("dyn".equals(bare)
                && ann.resolveTypeVar("dyn", ta, scope) == null
                && TypeChecker.resolveName(null, "dyn", scope) == null) {
            return new Type.DimArg(TensorShape.DYN_DIM, null);
        }
        Type resolved = ann.annotation(tc, scope, false);
        if (resolved == Type.ERROR) {
            return Type.ERROR;
        }
        if (ScopeAnalysis.isTypeArgPack(ta)) {
            if (resolved instanceof Type.TypeVar tv && tv.isVariadic()) {
                return new Type.Tuple(
                        List.of(new Type.TupleElem(tv, Capability.CONST_SHARED, true)));
            }
            if (resolved instanceof Type.TypeVar tv && tv.isShape()) {
                return new Type.ShapeArg(
                        new TensorShape(List.of(new TensorShape.ShapeItem.Spread(tv))));
            }
            if (resolved instanceof Type.Tuple) {
                return resolved;
            }
            ann.checker.warn(
                    "Type error: pack expansion ... requires a variadic type parameter or tuple type, got "
                            + resolved,
                    ta);
            return Type.ERROR;
        }
        return resolved;
    }

    private static boolean isSyntaxAligned(AstType.Simple simple, Type.Tuple tup) {
        return simple != null
                && simple.typeArgs() != null
                && simple.typeArgs().args().size() == tup.size();
    }

    /**
     * Applies borrowed-view element defaults to a {@link Type.Tuple} under a {@code const borrowed}
     * param.
     */
    static Type.Tuple applyBorrowedViewTuple(
            TypeAnnotations ann, AstType.Simple simple, Type.Tuple tup, ScopeNode scope) {
        if (tup.elements().isEmpty()) {
            return tup;
        }
        boolean syntaxAligned = isSyntaxAligned(simple, tup);
        List<Type.TupleElem> updated = new ArrayList<>(tup.size());
        boolean changed = false;
        for (int i = 0; i < tup.size(); i++) {
            Type.TupleElem elem = tup.elements().get(i);
            AstType.CapPrefix argCap =
                    syntaxAligned ? TypeAnnotations.simpleTypeArgCapPrefix(simple, i) : null;
            AstNode argNode = syntaxAligned ? TypeAnnotations.simpleTypeArgNode(simple, i) : simple;
            if (argNode != null) {
                ann.rejectBorrowedStoredTypeArgs(argNode, elem.type());
            }
            Capability argAliasCap =
                    syntaxAligned && argCap == null
                            ? ann.aliasCapability(
                                    TypeAnnotations.simpleTypeArgSimple(simple, i), scope)
                            : null;
            if (argCap == null
                    && argAliasCap == null
                    && !ann.checker.isDeeplyImmutable(elem.type())
                    && elem.capability() == Capability.CONST_SHARED) {
                updated.add(elem.withCapability(Capability.CONST_BORROWED));
                changed = true;
            } else {
                updated.add(elem);
            }
        }
        return changed ? new Type.Tuple(updated) : tup;
    }

    /** Rejects {@code borrowed} elements inside a stored {@link Type.Tuple}. */
    static void rejectBorrowedStoredTuple(
            TypeAnnotations ann, AstType.Simple simple, AstNode atFallback, Type.Tuple tup) {
        boolean aligned = isSyntaxAligned(simple, tup);
        for (int i = 0; i < tup.size(); i++) {
            Type.TupleElem elem = tup.elements().get(i);
            AstNode at = aligned ? TypeAnnotations.simpleTypeArgNode(simple, i) : atFallback;
            if (elem.capability().isBorrowed()) {
                ann.checker.warn(
                        "Stored position cannot be borrowed: " + TypeAnnotations.sourceText(at),
                        at);
            }
            ann.rejectBorrowedStoredTypeArgs(at, elem.type());
        }
    }

    /**
     * Validates explicit type arguments against {@code vars}: enforces tuple arguments for variadic
     * type parameters ({@code BIP059-D3}), rejects {@code ...} on non-variadic parameters, and
     * checks both ordinary and per-element pack bounds ({@code BIP059-D6}).
     */
    static boolean checkTypeParamBounds(
            TypeAnnotations ann, List<Type.TypeVar> vars, List<Type> args, AstType.Simple simple) {
        if (!TensorCallSolver.validateAndNormalizeKindedArgs(
                ann.checker, vars, args, simple.typeArgs(), simple)) {
            return false;
        }
        for (int i = 0; i < vars.size(); i++) {
            Type.TypeVar tv = vars.get(i);
            Type arg = args.get(i);
            boolean hasPackEllipsis =
                    simple.typeArgs() != null
                            && i < simple.typeArgs().args().size()
                            && ScopeAnalysis.isTypeArgPack(simple.typeArgs().args().get(i));
            if (hasPackEllipsis && !tv.isVariadic()) {
                ann.checker.warn(
                        "Type error: cannot expand pack into non-variadic type parameter "
                                + tv.name(),
                        TypeAnnotations.simpleTypeArgNode(simple, i));
                return false;
            }
            if (tv.isVariadic() && !TypeChecker.isUnresolved(arg) && !(arg instanceof Type.Tuple)) {
                ann.checker.warn(
                        "Type error: variadic type parameter "
                                + tv.name()
                                + " requires a tuple type argument, got "
                                + arg,
                        TypeAnnotations.simpleTypeArgNode(simple, i));
                return false;
            }
        }
        boolean hasBounds = false;
        for (Type.TypeVar tv : vars) {
            if (tv.bound() != null && tv.bound() != Type.ERROR) {
                hasBounds = true;
                break;
            }
        }
        if (!hasBounds) {
            return true;
        }
        Map<Type.TypeVar, Type> env = new HashMap<>(vars.size());
        for (int i = 0; i < vars.size(); i++) {
            env.put(vars.get(i), args.get(i));
        }
        for (int i = 0; i < vars.size(); i++) {
            Type.TypeVar tv = vars.get(i);
            if (tv.bound() != null && tv.bound() != Type.ERROR) {
                Type arg = args.get(i);
                Type subBound = ann.checker.algebra.substitute(tv.bound(), env);
                if (!TypeChecker.isUnresolved(arg) && subBound != Type.ERROR) {
                    boolean ok =
                            tv.isVariadic()
                                    ? TuplePackAlgebra.satisfiesPackBound(
                                            ann.checker.algebra, tv, arg, subBound)
                                    : ann.checker.algebra.assignable(arg, subBound);
                    if (!ok) {
                        ann.checker.warn(
                                "Type error: type argument "
                                        + arg
                                        + " does not satisfy bound "
                                        + subBound,
                                TypeAnnotations.simpleTypeArgNode(simple, i));
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Classifies a function/function-type parameter with {@code restKind != NONE} as either a
     * heterogeneous pack rest ({@code packRest = true}) or a homogeneous {@code BIP021} rest
     * ({@code rest = true}), validating {@code BIP059-D4} trailing placement and rejecting {@code
     * ?...} on packs.
     */
    static boolean isPackRestParam(
            TypeAnnotations ann,
            Type paramType,
            AstType.RestKind restKind,
            boolean isLastParam,
            AstNode at) {
        if (restKind == null || restKind == AstType.RestKind.NONE) {
            return false;
        }
        if (paramType instanceof Type.TypeVar tv && tv.isVariadic()) {
            if (restKind == AstType.RestKind.OPTIONAL_VARIADIC) {
                ann.checker.warn("Type error: variadic pack parameter cannot use ?...", at);
            }
            if (!isLastParam) {
                ann.checker.warn("Type error: variadic pack parameter must be trailing", at);
            }
            return true;
        }
        return false;
    }

    static List<Type> resolveTypeArguments(
            TypeAnnotations ann, AstType.TypeArgs ta, ScopeNode scope) {
        if (ta == null) {
            return List.of();
        }
        if (!ta.parenthesized()
                && ta.args().size() == 1
                && ta.args().getFirst() instanceof AstType.TypeArg.TypeOrDimRef ref) {
            return List.of(ann.annotation(ScopeAnalysis.stripCapPrefix(ref.type()), scope, false));
        }
        List<Type> args = new ArrayList<>(ta.args().size());
        for (AstType.TypeArg arg : ta.args()) {
            args.add(resolveTypeArg(ann, arg, scope));
        }
        return args;
    }

    static List<Capability> resolveTypeArgumentCapabilities(
            TypeAnnotations ann, AstType.TypeArgs ta, ScopeNode scope) {
        if (ta == null) {
            return List.of();
        }
        if (!ta.parenthesized() && ta.args().size() == 1) {
            AstType.TypeArg only = ta.args().getFirst();
            if (only instanceof AstType.TypeArg.TypeOrDimRef ref) {
                AstType inner = ScopeAnalysis.stripCapPrefix(ref.type());
                return List.of(
                        ann.resolvePrefixOrAliasCap(
                                ScopeAnalysis.capPrefixOf(ref.type()),
                                TypeAnnotations.singleSimpleType(inner),
                                scope,
                                Capability.Position.STORED,
                                inner));
            }
            return List.of(Capability.CONST_SHARED);
        }
        List<Capability> caps = new ArrayList<>(ta.args().size());
        for (AstType.TypeArg arg : ta.args()) {
            AstType tc = ScopeAnalysis.typeArgType(arg);
            if (tc == null) {
                caps.add(Capability.CONST_SHARED);
                continue;
            }
            caps.add(
                    ann.resolvePrefixOrAliasCap(
                            ScopeAnalysis.capPrefixOf(tc),
                            TypeAnnotations.singleSimpleType(tc),
                            scope,
                            Capability.Position.STORED,
                            tc));
        }
        return List.copyOf(caps);
    }

    static List<Capability> resolveStoredTypeArgCaps(
            TypeAnnotations ann, AstType.Simple simple, List<Type> args, ScopeNode scope) {
        List<Capability> caps = new ArrayList<>(args.size());
        for (int i = 0; i < args.size(); i++) {
            AstType.CapPrefix cp = TypeAnnotations.simpleTypeArgCapPrefix(simple, i);
            AstNode at = TypeAnnotations.simpleTypeArgNode(simple, i);
            caps.add(
                    resolveSingleStoredCap(
                            ann,
                            cp,
                            TypeAnnotations.simpleTypeArgSimple(simple, i),
                            at,
                            args.get(i),
                            scope));
        }
        return caps;
    }
}
