package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Type-annotation resolution and validation for {@link Type.Tuple} and variadic type parameter
 * packs ({@code BIP059-D2}, {@code BIP059-D3}, {@code BIP059-D4}, {@code BIP059-D6}).
 */
final class TupleTypeAnnotations {
    private TupleTypeAnnotations() {}

    /**
     * Whether {@code simple} (which resolved to a variadic {@link Type.TypeVar}) stands directly in
     * a pack-expansion site: {@code fn (args: Args...)}, {@code fn (Args...)}, or a parenthesized
     * {@code typeArg} with trailing {@code ...} ({@code tuple of (Args...)}, {@code Memo of
     * (Args..., R)}).
     */
    static boolean isPackExpansionPosition(BabbleParser.SimpleTypeContext simple) {
        if (simple.nullMod != null) {
            return false;
        }
        ParserRuleContext p = simple.getParent();
        if (!(p instanceof BabbleParser.NonParenSimpleContext)) {
            return false;
        }
        p = p.getParent();
        if (!(p instanceof BabbleParser.NonParenTypeContext)) {
            return false;
        }
        p = p.getParent();
        if (!(p instanceof BabbleParser.IntersectionTypeContext inter)
                || inter.nullableType().size() != 1) {
            return false;
        }
        p = inter.getParent();
        if (!(p instanceof BabbleParser.UnionTypeContext union)
                || union.intersectionType().size() != 1) {
            return false;
        }
        p = union.getParent();
        if (!(p instanceof BabbleParser.TypeContext)) {
            return false;
        }
        ParserRuleContext owner = p.getParent();
        if (owner instanceof BabbleParser.TypeArgContext ta) {
            return ScopeAnalysis.isTypeArgPack(ta);
        }
        if (owner instanceof BabbleParser.FnParamContext fp) {
            return fp.rest != null;
        }
        if (owner instanceof BabbleParser.FnTypeParamContext ftp) {
            return ftp.rest != null;
        }
        return false;
    }

    /** Resolves {@code tuple} or {@code tuple of (...)} in a type annotation. */
    static Type instantiateTupleType(
            TypeAnnotations ann,
            BabbleParser.SimpleTypeContext simple,
            ScopeNode scope,
            boolean allowRaw) {
        if (simple.OF() == null) {
            if (allowRaw) {
                return new Type.JavaInstance(org.babblelang.runtime.jvm.Tuple.class);
            }
            ann.checker.warn("Missing type arguments: tuple", simple);
            return Type.ERROR;
        }
        BabbleParser.TypeArgumentsContext targCtx = simple.typeArguments();
        if (targCtx.nonParenNullableType() != null) {
            Type elem = ann.nonParenAnnotation(targCtx.nonParenNullableType(), scope, false);
            if (elem == Type.ERROR) {
                return Type.ERROR;
            }
            Capability cap =
                    resolveSingleStoredCap(
                            ann,
                            targCtx.capPrefix(),
                            TypeAnnotations.extractSimpleType(targCtx.nonParenNullableType()),
                            targCtx.nonParenNullableType(),
                            elem,
                            scope);
            return new Type.Tuple(List.of(new Type.TupleElem(elem, cap, false)));
        }
        List<BabbleParser.TypeArgContext> typeArgs = targCtx.typeArg();
        if (typeArgs.isEmpty()) {
            return Type.Tuple.EMPTY;
        }
        List<Type.TupleElem> elems = new ArrayList<>(typeArgs.size());
        for (BabbleParser.TypeArgContext ta : typeArgs) {
            BabbleParser.TypeContext tc = ScopeAnalysis.typeArgType(ta);
            if (tc == null) {
                ann.checker.warn("Expected type argument, got dimension expression", ta);
                return Type.ERROR;
            }
            String bare = TensorTypeAnnotations.bareUnqualifiedId(tc);
            if (ScopeAnalysis.isTypeArgPack(ta) && "dyn".equals(bare)) {
                return new Type.ShapeArg(org.babblelang.analysis.model.TensorShape.DYN_RANK);
            }
            if ("dyn".equals(bare)
                    && ann.resolveTypeVar("dyn", ta, scope) == null
                    && TypeChecker.resolveName(null, "dyn", scope) == null) {
                return new Type.DimArg(org.babblelang.analysis.model.TensorShape.DYN_DIM, null);
            }
            Type resolved = ann.annotation(tc, scope, false);
            if (resolved == Type.ERROR) {
                return Type.ERROR;
            }
            Capability cap =
                    resolveSingleStoredCap(
                            ann,
                            tc.capPrefix(),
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
            BabbleParser.CapPrefixContext cp,
            BabbleParser.SimpleTypeContext argSimple,
            ParserRuleContext at,
            Type elemType,
            ScopeNode scope) {
        Capability cap;
        if (cp != null && cp.BORROWED() != null && cp.MUT() == null) {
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
    static Type resolveTypeArg(
            TypeAnnotations ann, BabbleParser.TypeArgContext ta, ScopeNode scope) {
        BabbleParser.TypeContext tc = ScopeAnalysis.typeArgType(ta);
        if (tc == null) {
            return TensorTypeAnnotations.resolveDimOrLabelTypeArg(ann, ta, scope);
        }
        String bare = TensorTypeAnnotations.bareUnqualifiedId(tc);
        if (ScopeAnalysis.isTypeArgPack(ta) && "dyn".equals(bare)) {
            return new Type.ShapeArg(org.babblelang.analysis.model.TensorShape.DYN_RANK);
        }
        if ("dyn".equals(bare)
                && ann.resolveTypeVar("dyn", ta, scope) == null
                && TypeChecker.resolveName(null, "dyn", scope) == null) {
            return new Type.DimArg(org.babblelang.analysis.model.TensorShape.DYN_DIM, null);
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
                        new org.babblelang.analysis.model.TensorShape(
                                List.of(
                                        new org.babblelang.analysis.model.TensorShape.ShapeItem
                                                .Spread(tv))));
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

    private static boolean isSyntaxAligned(BabbleParser.SimpleTypeContext simple, Type.Tuple tup) {
        return simple != null
                && simple.typeArguments() != null
                && (simple.typeArguments().nonParenNullableType() != null
                        ? tup.size() == 1
                        : simple.typeArguments().typeArg().size() == tup.size());
    }

    /**
     * Applies borrowed-view element defaults to a {@link Type.Tuple} under a {@code const borrowed}
     * param.
     */
    static Type.Tuple applyBorrowedViewTuple(
            TypeAnnotations ann,
            BabbleParser.SimpleTypeContext simple,
            Type.Tuple tup,
            ScopeNode scope) {
        if (tup.elements().isEmpty()) {
            return tup;
        }
        boolean syntaxAligned = isSyntaxAligned(simple, tup);
        List<Type.TupleElem> updated = new ArrayList<>(tup.size());
        boolean changed = false;
        for (int i = 0; i < tup.size(); i++) {
            Type.TupleElem elem = tup.elements().get(i);
            BabbleParser.CapPrefixContext argCap =
                    syntaxAligned ? TypeAnnotations.simpleTypeArgCapPrefix(simple, i) : null;
            ParserRuleContext argNode =
                    syntaxAligned ? TypeAnnotations.simpleTypeArgNode(simple, i) : simple;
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
            TypeAnnotations ann,
            BabbleParser.SimpleTypeContext simple,
            ParserRuleContext atFallback,
            Type.Tuple tup) {
        boolean aligned = isSyntaxAligned(simple, tup);
        for (int i = 0; i < tup.size(); i++) {
            Type.TupleElem elem = tup.elements().get(i);
            ParserRuleContext at =
                    aligned ? TypeAnnotations.simpleTypeArgNode(simple, i) : atFallback;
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
            TypeAnnotations ann,
            List<Type.TypeVar> vars,
            List<Type> args,
            BabbleParser.SimpleTypeContext simple) {
        if (!TensorCallSolver.validateAndNormalizeKindedArgs(
                ann.checker, vars, args, simple.typeArguments(), simple)) {
            return false;
        }
        for (int i = 0; i < vars.size(); i++) {
            Type.TypeVar tv = vars.get(i);
            Type arg = args.get(i);
            boolean hasPackEllipsis =
                    simple.typeArguments() != null
                            && simple.typeArguments().nonParenNullableType() == null
                            && simple.typeArguments().INT() == null
                            && ScopeAnalysis.isTypeArgPack(simple.typeArguments().typeArg(i));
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
     * Classifies a function/function-type parameter with {@code rest != null} as either a
     * heterogeneous pack rest ({@code packRest = true}) or a homogeneous {@code BIP021} rest
     * ({@code rest = true}), validating {@code BIP059-D4} trailing placement and rejecting {@code
     * ?...} on packs.
     */
    static boolean isPackRestParam(
            TypeAnnotations ann,
            Type paramType,
            org.antlr.v4.runtime.Token restToken,
            boolean isLastParam,
            ParserRuleContext at) {
        if (restToken == null) {
            return false;
        }
        if (paramType instanceof Type.TypeVar tv && tv.isVariadic()) {
            if (restToken.getType() == BabbleLexer.Q_ELLIPSIS) {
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
            TypeAnnotations ann, BabbleParser.TypeArgumentsContext ta, ScopeNode scope) {
        if (ta.INT() != null) {
            return List.of(TensorTypeAnnotations.resolveSingleIntTypeArg(ann, ta));
        }
        if (ta.nonParenNullableType() != null) {
            return List.of(ann.nonParenAnnotation(ta.nonParenNullableType(), scope, false));
        }
        List<Type> args = new ArrayList<>(ta.typeArg().size());
        for (BabbleParser.TypeArgContext arg : ta.typeArg()) {
            args.add(resolveTypeArg(ann, arg, scope));
        }
        return args;
    }

    static List<Capability> resolveTypeArgumentCapabilities(
            TypeAnnotations ann, BabbleParser.TypeArgumentsContext ta, ScopeNode scope) {
        if (ta.INT() != null) {
            return List.of(Capability.CONST_SHARED);
        }
        if (ta.nonParenNullableType() != null) {
            return List.of(
                    ann.resolvePrefixOrAliasCap(
                            ta.capPrefix(),
                            TypeAnnotations.extractSimpleType(ta.nonParenNullableType()),
                            scope,
                            Capability.Position.STORED,
                            ta.nonParenNullableType()));
        }
        List<Capability> caps = new ArrayList<>(ta.typeArg().size());
        for (BabbleParser.TypeArgContext arg : ta.typeArg()) {
            BabbleParser.TypeContext tc = ScopeAnalysis.typeArgType(arg);
            if (tc == null) {
                caps.add(Capability.CONST_SHARED);
                continue;
            }
            caps.add(
                    ann.resolvePrefixOrAliasCap(
                            tc.capPrefix(),
                            TypeAnnotations.singleSimpleType(tc),
                            scope,
                            Capability.Position.STORED,
                            tc));
        }
        return List.copyOf(caps);
    }

    static List<Capability> resolveStoredTypeArgCaps(
            TypeAnnotations ann,
            BabbleParser.SimpleTypeContext simple,
            List<Type> args,
            ScopeNode scope) {
        List<Capability> caps = new ArrayList<>(args.size());
        for (int i = 0; i < args.size(); i++) {
            BabbleParser.CapPrefixContext cp = TypeAnnotations.simpleTypeArgCapPrefix(simple, i);
            ParserRuleContext at = TypeAnnotations.simpleTypeArgNode(simple, i);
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
