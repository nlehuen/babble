package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Type annotations: what a {@code type} of the grammar denotes (builtins, nullables, unions,
 * function types, classes and interfaces with their type arguments, Java classes, and classes
 * reached through modules and packages), the type variables generic defs and classes declare, and
 * the annotation a def or parameter carries. Resolved once per walk and cached.
 */
final class TypeAnnotations {
    private record QualKey(BabbleParser.TypeContext type, Capability.Position pos) {}

    final TypeChecker checker;
    private final Map<BabbleParser.TypeContext, Type> annotations = new HashMap<>();
    private final Set<BabbleParser.DefExpressionContext> referencedTypeDefs =
            Collections.newSetFromMap(new IdentityHashMap<>());

    Set<BabbleParser.DefExpressionContext> referencedTypeDefs() {
        return referencedTypeDefs;
    }

    private void markReferencedTypeDef(
            ParserRuleContext useSite, BabbleParser.DefExpressionContext def) {
        for (ParserRuleContext p = useSite; p != null; p = p.getParent()) {
            if (p == def) {
                return;
            }
        }
        referencedTypeDefs.add(def);
    }

    private final Map<QualKey, QualType> qualAnnotations = new HashMap<>();
    private final Map<ParserRuleContext, List<Type.TypeVar>> ownerTypeVars =
            new IdentityHashMap<>();
    private final Map<
                    ParserRuleContext,
                    List<org.babblelang.analysis.model.TensorShape.DimConstraint>>
            ownerDimConstraints = new IdentityHashMap<>();
    private final Map<ParserRuleContext, Type.SymbolId> ownerSymbolIds = new IdentityHashMap<>();
    private final Set<ParserRuleContext> boundsResolved =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<TypeDescriptor> activeArrayChecks =
            Collections.newSetFromMap(new IdentityHashMap<>());

    TypeAnnotations(TypeChecker checker) {
        this.checker = checker;
    }

    Map<BabbleParser.TypeContext, Type> annotations() {
        return annotations;
    }

    /** Forgets the resolved annotations (type variables keep their identity across walks). */
    void clear() {
        annotations.clear();
        qualAnnotations.clear();
        aliases.clear();
        boundsResolved.clear();
        activeArrayChecks.clear();
    }

    /** The identity of the type variables a generic def declares, or null. */
    Type.SymbolId symbolOf(BabbleParser.DefExpressionContext def) {
        return ownerSymbolIds.get(def);
    }

    /** The annotation a def or parameter declares, or null. */
    Type declaredType(ParserRuleContext declaration) {
        if (!checker.isLocal(declaration)) {
            return null;
        }
        if (!checker.inFile(declaration) && checker.pass.session != null) {
            Type frozen = checker.pass.session.declarationTypes.get(declaration);
            if (frozen != null) {
                return frozen;
            }
        }
        if (declaration instanceof BabbleParser.DefExpressionContext def && def.type() != null) {
            LoweringTargets.DefKind kind = checker.pass.analysis.lowering().defTarget(def).kind();
            Capability.Position pos =
                    (kind == LoweringTargets.DefKind.MEMBER
                                    || kind == LoweringTargets.DefKind.STATIC
                                    || def.EXPORT() != null)
                            ? Capability.Position.STORED
                            : Capability.Position.ANNOTATED_LOCAL;
            Type declared = qualAnnotation(def.type(), checker.scopeOf(def), pos).type();
            if (def.typeParameters() != null && declared instanceof Type.Function fn) {
                if (!fn.typeParameters().isEmpty()) {
                    checker.warn(
                            "Type parameters declared twice: " + def.name.getText(), def.type());
                    return Type.ERROR;
                }
                return new Type.Function(
                        typeVarsOf(def),
                        fn.parameters(),
                        fn.result(),
                        fn.returnCapability(),
                        fn.effects(),
                        fn.forwardedEffectParams(),
                        fn.capturedCallings(),
                        dimConstraintsOf(def));
            }
            return declared;
        }
        if (ScopeAnalysis.isParamDecl(declaration)
                && ScopeAnalysis.paramType(declaration) != null) {
            boolean storedParam = false;
            if (declaration instanceof BabbleParser.ClassParamContext cp) {
                storedParam =
                        cp.DEF() != null
                                || cp.VAR() != null
                                || (cp.getParent() != null
                                        && cp.getParent().getParent()
                                                instanceof BabbleParser.ClassExpressionContext cls
                                        && cls.RECORD() != null);
            }
            Capability.Position pos =
                    storedParam ? Capability.Position.STORED : Capability.Position.PARAM;
            return qualAnnotation(
                            ScopeAnalysis.paramType(declaration), checker.scopeOf(declaration), pos)
                    .type();
        }
        return null;
    }

    private List<Type.TypeVar> typeVarsFor(
            ParserRuleContext owner,
            String label,
            BabbleParser.TypeParametersContext tpCtx,
            ScopeNode scope) {
        if (owner == null || tpCtx == null) {
            return List.of();
        }
        List<Type.TypeVar> vars =
                ownerTypeVars.computeIfAbsent(
                        owner,
                        k ->
                                TensorTypeAnnotations.buildTypeVars(
                                        ownerSymbolIds.computeIfAbsent(
                                                k, ignored -> new Type.SymbolId(label)),
                                        tpCtx));
        if (boundsResolved.add(owner)) {
            List<org.babblelang.analysis.model.TensorShape.DimConstraint> cs =
                    TensorTypeAnnotations.resolveBoundsAndConstraints(this, tpCtx, vars, scope);
            if (!cs.isEmpty()) {
                ownerDimConstraints.put(owner, cs);
            }
        }
        return vars;
    }

    List<org.babblelang.analysis.model.TensorShape.DimConstraint> dimConstraintsOf(
            ParserRuleContext owner) {
        if (owner == null) {
            return List.of();
        }
        if (owner instanceof BabbleParser.FunctionLiteralContext lit) {
            typeVarsOf(lit);
            if (lit.typeParameters() != null) {
                return ownerDimConstraints.getOrDefault(lit, List.of());
            }
            BabbleParser.DefExpressionContext def = TypeChecker.owningDef(lit);
            return def != null ? ownerDimConstraints.getOrDefault(def, List.of()) : List.of();
        }
        return ownerDimConstraints.getOrDefault(owner, List.of());
    }

    List<Type.TypeVar> typeVarsOf(BabbleParser.DefExpressionContext def) {
        if (def == null || def.typeParameters() == null) {
            return List.of();
        }
        return typeVarsFor(def, def.name.getText(), def.typeParameters(), checker.scopeOf(def));
    }

    List<Type.TypeVar> typeVarsOf(BabbleParser.FunctionLiteralContext literal) {
        if (literal == null) {
            return List.of();
        }
        if (literal.typeParameters() != null) {
            return typeVarsFor(literal, "fn", literal.typeParameters(), checker.scopeOf(literal));
        }
        ParserRuleContext child = literal;
        while (ScopeAnalysis.parent(child) instanceof BabbleParser.BlockExpressionContext block
                && block.block().expression().size() == 1) {
            child = block;
        }
        if (ScopeAnalysis.parent(child) instanceof BabbleParser.DefExpressionContext def
                && ScopeAnalysis.isDefValue(def, child)
                && def.typeParameters() != null) {
            return typeVarsOf(def);
        }
        return List.of();
    }

    List<Type.TypeVar> typeVarsOf(BabbleParser.FunctionTypeContext fnType, ScopeNode scope) {
        if (fnType == null || fnType.typeParameters() == null) {
            return List.of();
        }
        return typeVarsFor(fnType, "fn", fnType.typeParameters(), scope);
    }

    List<Type.TypeVar> typeVarsOf(TypeNode node) {
        return node != null ? typeVarsOf(node.descriptor) : List.of();
    }

    List<Type.TypeVar> typeVarsOf(TypeDescriptor desc) {
        if (desc == null || desc.typeParameters.isEmpty()) {
            return List.of();
        }
        TypeNode node = checker.pass.typeNode(desc);
        if (node == null || !checker.isLocal(node.ctx)) {
            List<Type.TypeVar> imported = checker.imported().typeVars(desc);
            return imported != null ? imported : List.of();
        }
        if (ScopeAnalysis.parent(node.ctx) instanceof BabbleParser.DefExpressionContext def
                && ScopeAnalysis.isDefValue(def, node.ctx)) {
            return typeVarsOf(def);
        }
        return List.of();
    }

    Type.TypeVar resolveTypeVar(String name, ParserRuleContext at, ScopeNode scope) {
        if (at != null) {
            for (ParserRuleContext p = at; p != null; p = p.getParent()) {
                if (p instanceof BabbleParser.FunctionTypeContext fnType
                        && fnType.typeParameters() != null) {
                    for (Type.TypeVar tv : typeVarsOf(fnType, scope)) {
                        if (tv.name().equals(name)) {
                            return tv;
                        }
                    }
                } else if (p instanceof BabbleParser.FunctionLiteralContext lit
                        && lit.typeParameters() != null) {
                    for (Type.TypeVar tv : typeVarsOf(lit)) {
                        if (tv.name().equals(name)) {
                            return tv;
                        }
                    }
                } else if (p.getParent() instanceof BabbleParser.DefExpressionContext def
                        && def.typeParameters() != null
                        && (def.type() == p
                                || def.typeParameters() == p
                                || (p instanceof BabbleParser.TypeAliasExpressionContext
                                        && def.value == p))) {
                    for (Type.TypeVar tv : typeVarsOf(def)) {
                        if (tv.name().equals(name)) {
                            return tv;
                        }
                    }
                    break;
                }
            }
        }
        for (ScopeNode s = scope; s != null; s = s.parent) {
            if ((s.kind == ScopeNode.Kind.CLASS_BODY
                            || s.kind == ScopeNode.Kind.INTERFACE_BODY
                            || s.kind == ScopeNode.Kind.INIT_BODY)
                    && s.type != null) {
                for (Type.TypeVar tv : typeVarsOf(s.type)) {
                    if (tv.name().equals(name)) {
                        return tv;
                    }
                }
            } else if (s.kind == ScopeNode.Kind.FUNCTION
                    && s.owner instanceof BabbleParser.FunctionLiteralContext lit) {
                for (Type.TypeVar tv : typeVarsOf(lit)) {
                    if (tv.name().equals(name)) {
                        return tv;
                    }
                }
            }
        }
        return null;
    }

    private boolean isEnclosingTypeParam(Type.TypeVar tv, ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            if ((s.kind == ScopeNode.Kind.CLASS_BODY
                            || s.kind == ScopeNode.Kind.INTERFACE_BODY
                            || s.kind == ScopeNode.Kind.INIT_BODY)
                    && s.type != null
                    && typeVarsOf(s.type).contains(tv)) {
                return true;
            }
        }
        return false;
    }

    Type parentAnnotation(TypeNode node, int index) {
        return node != null ? parentAnnotation(node.descriptor, index) : Type.ERROR;
    }

    Type parentAnnotation(TypeDescriptor desc, int index) {
        if (desc == null || index < 0) {
            return Type.ERROR;
        }
        TypeNode node = checker.pass.typeNode(desc);
        if (node == null || !checker.isLocal(node.ctx)) {
            Type imported = checker.imported().parentType(desc, index);
            return imported != null ? imported : Type.ERROR;
        }
        if (index >= node.parentTypes.size()) {
            if (desc.isEnum()
                    && index < desc.parents.size()
                    && desc.parents.get(index) == Comparable.class) {
                return new Type.JavaInstance(Comparable.class, List.of(new Type.Instance(desc)));
            }
            return Type.ERROR;
        }
        BabbleParser.TypeContext parentType = node.parentTypes.get(index);
        return annotation(parentType, checker.scopeOf(parentType));
    }

    Type annotation(BabbleParser.TypeContext type, ScopeNode scope) {
        return annotation(type, scope, false);
    }

    Type annotation(BabbleParser.TypeContext type, ScopeNode scope, boolean allowRaw) {
        if (!allowRaw) {
            Type cached = annotations.get(type);
            if (cached != null) {
                return cached;
            }
        }
        // '&' binds tighter than '|': each intersectionType is one union arm (BIP022-D2,
        // BIP069-D5).
        BabbleParser.UnionTypeContext union = type.unionType();
        List<Type> members = new ArrayList<>(union.intersectionType().size());
        for (BabbleParser.IntersectionTypeContext inter : union.intersectionType()) {
            members.add(groupAnnotation(inter.nullableType(), scope, allowRaw));
        }
        if (members.contains(Type.ERROR)) {
            if (!allowRaw) {
                annotations.put(type, Type.ERROR);
            }
            return Type.ERROR;
        }
        Type result = Type.union(members);
        if (!allowRaw) {
            annotations.put(type, result);
        }
        return result;
    }

    /**
     * Resolves a type annotation together with its 2×3 {@link Capability} in {@code pos} ({@code
     * BIP053-D4}, {@code BIP053-D14}, {@code BIP053-D15}).
     */
    QualType qualAnnotation(
            BabbleParser.TypeContext type, ScopeNode scope, Capability.Position pos) {
        QualKey key = new QualKey(type, pos);
        QualType cached = qualAnnotations.get(key);
        if (cached != null) {
            return cached;
        }
        Type data = annotation(type, scope, false);
        if (data == Type.ERROR) {
            QualType err = new QualType(Type.ERROR, Capability.CONST_BORROWED);
            qualAnnotations.put(key, err);
            return err;
        }
        Capability cap = resolveTypeCapability(type, data, scope, pos);
        if (cap == Capability.CONST_BORROWED) {
            data = applyBorrowedViewArgDefaults(type, data, scope);
        } else {
            rejectBorrowedStoredTypeArgs(type, data);
        }
        QualType result = new QualType(data, cap);
        qualAnnotations.put(key, result);
        return result;
    }

    /**
     * Resolves the capability of {@code type} in {@code pos}, enforcing {@code BIP053-D15}: arm
     * prefixes after {@code |} are allowed when all non-deeply-immutable arms agree (e.g. {@code
     * int | mut Box}, {@code null | mut Box}), while conflicting explicit capabilities on
     * non-immutable arms ({@code mut Box | shared Other}) are diagnosed.
     */
    Capability resolveTypeCapability(
            BabbleParser.TypeContext type,
            Type resolvedData,
            ScopeNode scope,
            Capability.Position pos) {
        if (type == null) {
            return ScopeAnalysis.resolveCapPrefix(null, pos);
        }
        BabbleParser.CapPrefixContext outerPrefix = type.capPrefix();
        if (outerPrefix != null
                && !isRestParameterType(type)
                && isBuiltinScalarOrNull(resolvedData)) {
            checker.warn(
                    "Capability modifier '"
                            + sourceText(outerPrefix)
                            + "' not allowed on deeply immutable type: "
                            + resolvedData,
                    outerPrefix);
        }
        TensorTypeAnnotations.checkTensorCapability(this, outerPrefix, resolvedData);
        Capability sliceCap =
                SliceTypeAnnotations.resolveSliceCapability(
                        this, outerPrefix, resolvedData, pos, type);
        if (sliceCap != null) {
            return sliceCap;
        }
        Capability outerCap =
                outerPrefix != null
                        ? resolveCapOrReport(outerPrefix, pos, type)
                        : resolvePrefixOrAliasCap(null, singleSimpleType(type), scope, pos, type);
        BabbleParser.UnionTypeContext union = type.unionType();
        if (union == null
                || (union.intersectionType().size() == 1
                        && union.intersectionType(0).nullableType().size() <= 1)) {
            // BIP053-D11: inside a generic type G of T, a bare parameter of type T (or T?)
            // with no explicit capPrefix expects cap(T) (CONST_SHARED inside G, substituted
            // to the concrete type-arg capability at call sites); explicit `borrowed T` has
            // outerPrefix != null and stays CONST_BORROWED.
            if (pos == Capability.Position.PARAM
                    && outerPrefix == null
                    && Type.withoutNull(resolvedData) instanceof Type.TypeVar tv
                    && isEnclosingTypeParam(tv, scope)) {
                return Capability.CONST_SHARED;
            }
            return outerCap;
        }
        // Check per-arm prefixes after '|' / '&' (BIP053-D15).
        Capability agreedNonImm = null;
        boolean sawExplicitArm = false;
        BabbleParser.CapPrefixContext pendingPrefix = outerPrefix;
        for (int i = 0; i < union.getChildCount(); i++) {
            ParseTree uChild = union.getChild(i);
            if (uChild instanceof BabbleParser.CapPrefixContext cp) {
                pendingPrefix = cp;
                sawExplicitArm = true;
            } else if (uChild instanceof BabbleParser.IntersectionTypeContext inter) {
                for (int j = 0; j < inter.getChildCount(); j++) {
                    ParseTree iChild = inter.getChild(j);
                    if (iChild instanceof BabbleParser.CapPrefixContext cp) {
                        pendingPrefix = cp;
                        sawExplicitArm = true;
                    } else if (iChild instanceof BabbleParser.NullableTypeContext nt) {
                        Type armType = nullableAnnotation(nt, scope, false);
                        BabbleParser.SimpleTypeContext armSimple = unwrapNullableSimpleType(nt);
                        if (pendingPrefix == null && aliasCapability(armSimple, scope) != null) {
                            sawExplicitArm = true;
                        }
                        Capability armCap =
                                resolvePrefixOrAliasCap(pendingPrefix, armSimple, scope, pos, nt);
                        pendingPrefix = outerPrefix;
                        if (armType != Type.ERROR && !checker.isDeeplyImmutable(armType)) {
                            if (agreedNonImm == null) {
                                agreedNonImm = armCap;
                            } else if (agreedNonImm != armCap) {
                                checker.warn(
                                        "Conflicting capabilities in union type: "
                                                + agreedNonImm.display()
                                                + " and "
                                                + armCap.display()
                                                + " (write a single capability prefix on the whole union)",
                                        type);
                                return Capability.CONST_BORROWED;
                            }
                        }
                    }
                }
            }
        }
        return (sawExplicitArm && agreedNonImm != null) ? agreedNonImm : outerCap;
    }

    private static boolean isRestParameterType(BabbleParser.TypeContext type) {
        ParserRuleContext p = type.getParent();
        return (p instanceof BabbleParser.FnParamContext fp && fp.rest != null)
                || (p instanceof BabbleParser.FnTypeParamContext ftp && ftp.rest != null);
    }

    private static boolean isBuiltinScalarOrNull(Type type) {
        if (type == null || type == Type.ERROR) {
            return false;
        }
        Type u = Type.withoutNull(type);
        return u == Type.NULL || Type.isCoreScalar(u);
    }

    Capability resolveCapOrReport(
            BabbleParser.CapPrefixContext prefix, Capability.Position pos, ParserRuleContext at) {
        Capability cap = ScopeAnalysis.resolveCapPrefix(prefix, pos);
        if (cap == null) {
            String msg =
                    prefix != null && prefix.BORROWED() != null
                            ? "Stored position cannot be borrowed: " + sourceText(at)
                            : "Stored position cannot be unique: " + sourceText(at);
            checker.warn(msg, at);
            return Capability.CONST_SHARED;
        }
        return cap;
    }

    void rejectBorrowedStoredTypeArgs(ParserRuleContext atFallback, Type data) {
        if (data == null || data == Type.ERROR) {
            return;
        }
        BabbleParser.SimpleTypeContext simple =
                atFallback instanceof BabbleParser.TypeContext tc
                        ? singleSimpleType(tc)
                        : (atFallback instanceof BabbleParser.SimpleTypeContext sc ? sc : null);
        switch (data) {
            case Type.Array a ->
                    checkStoredArg(simple, 0, atFallback, a.element(), a.elementCapability());
            case Type.Tuple tup ->
                    TupleTypeAnnotations.rejectBorrowedStoredTuple(this, simple, atFallback, tup);
            case Type.JavaInstance ji ->
                    checkStoredArgs(
                            simple, atFallback, ji.typeArguments(), ji.typeArgCapabilities());
            case Type.Instance inst ->
                    checkStoredArgs(
                            simple, atFallback, inst.typeArguments(), inst.typeArgCapabilities());
            case Type.Union u -> {
                for (Type m : u.members()) {
                    rejectBorrowedStoredTypeArgs(atFallback, m);
                }
            }
            case Type.Intersection inter -> {
                for (Type m : inter.members()) {
                    rejectBorrowedStoredTypeArgs(atFallback, m);
                }
            }
            default -> {}
        }
    }

    private void checkStoredArgs(
            BabbleParser.SimpleTypeContext simple,
            ParserRuleContext atFallback,
            List<Type> args,
            List<Capability> caps) {
        for (int i = 0; i < caps.size(); i++) {
            Type arg = i < args.size() ? args.get(i) : null;
            checkStoredArg(simple, i, atFallback, arg, caps.get(i));
        }
    }

    private void checkStoredArg(
            BabbleParser.SimpleTypeContext simple,
            int index,
            ParserRuleContext atFallback,
            Type arg,
            Capability cap) {
        ParserRuleContext at =
                simple != null && simple.OF() != null
                        ? simpleTypeArgNode(simple, index)
                        : atFallback;
        if (cap.isBorrowed()) {
            checker.warn("Stored position cannot be borrowed: " + sourceText(at), at);
        }
        SliceTypeAnnotations.checkStoredTypeArg(this, arg, at);
        rejectBorrowedStoredTypeArgs(at, arg);
    }

    /**
     * Adjusts bare or explicitly {@code borrowed} type arguments of a {@code const borrowed} outer
     * view ({@code xs: list of Box}, {@code xs: list of borrowed Box}, {@code xs: array of Box},
     * {@code xs: Iterable of T}, including nullable {@code (list of Box)?} and union arms) to
     * {@code CONST_BORROWED} when {@link TypeVariance} proves the parameter read-only covariant
     * ({@code BIP053-D11}, §4.3.2, §4.7), and rejects explicit {@code borrowed} on invariant type
     * parameters.
     */
    private Type applyBorrowedViewArgDefaults(
            BabbleParser.TypeContext type, Type data, ScopeNode scope) {
        if (data instanceof Type.Union u) {
            BabbleParser.SimpleTypeContext unwrappedSingle = singleSimpleType(type);
            List<Type> updated = new ArrayList<>(u.members().size());
            boolean changed = false;
            for (Type m : u.members()) {
                BabbleParser.SimpleTypeContext armSimple =
                        unwrappedSingle != null
                                ? unwrappedSingle
                                : findMatchingSimpleType(type, m, scope);
                Type nm = armSimple != null ? applyBorrowedViewSimple(armSimple, m, scope) : m;
                if (nm != m) {
                    changed = true;
                }
                updated.add(nm);
            }
            return changed ? Type.union(updated) : u;
        }
        BabbleParser.SimpleTypeContext simple = singleSimpleType(type);
        return simple != null ? applyBorrowedViewSimple(simple, data, scope) : data;
    }

    private Type applyBorrowedViewSimple(
            BabbleParser.SimpleTypeContext simple, Type data, ScopeNode scope) {
        if (simple == null || simple.OF() == null) {
            return data;
        }
        if (data instanceof Type.Array arr) {
            BabbleParser.CapPrefixContext argCap = simpleTypeArgCapPrefix(simple, 0);
            ParserRuleContext argNode = simpleTypeArgNode(simple, 0);
            Type elem = arr.element();
            rejectBorrowedStoredTypeArgs(argNode, elem);
            Capability argAliasCap =
                    argCap == null ? aliasCapability(simpleTypeArgSimple(simple, 0), scope) : null;
            boolean bareOrBorrowed =
                    (argCap == null
                                    && (argAliasCap == null
                                            || argAliasCap == Capability.CONST_BORROWED))
                            || (argCap != null
                                    && argCap.BORROWED() != null
                                    && argCap.MUT() == null);
            if (bareOrBorrowed && !checker.isDeeplyImmutable(elem)) {
                return arr.withCapability(Capability.CONST_BORROWED);
            }
            return arr;
        }
        if (data instanceof Type.Tuple tup) {
            return TupleTypeAnnotations.applyBorrowedViewTuple(this, simple, tup, scope);
        }
        if (data instanceof Type.JavaInstance ji && !ji.typeArguments().isEmpty()) {
            List<Capability> updated = new ArrayList<>(ji.typeArgCapabilities());
            boolean changed =
                    applyBorrowedViewTypeArgs(
                            simple,
                            scope,
                            ji.typeArguments(),
                            updated,
                            i -> checker.algebra.isJavaParamReadOnlyCovariant(ji.type(), i));
            return changed ? ji.withCapabilities(updated) : ji;
        }
        if (data instanceof Type.Instance inst && !inst.typeArguments().isEmpty()) {
            List<Capability> updated = new ArrayList<>(inst.typeArgCapabilities());
            boolean changed =
                    applyBorrowedViewTypeArgs(
                            simple,
                            scope,
                            inst.typeArguments(),
                            updated,
                            i ->
                                    checker.algebra.isBabbleParamReadOnlyCovariant(
                                            inst.descriptor(), i));
            return changed ? inst.withCapabilities(updated) : inst;
        }
        return data;
    }

    private boolean applyBorrowedViewTypeArgs(
            BabbleParser.SimpleTypeContext simple,
            ScopeNode scope,
            List<Type> args,
            List<Capability> updatedCaps,
            java.util.function.IntPredicate isCovariant) {
        boolean changed = false;
        for (int i = 0; i < args.size(); i++) {
            BabbleParser.CapPrefixContext argCap = simpleTypeArgCapPrefix(simple, i);
            ParserRuleContext argNode = simpleTypeArgNode(simple, i);
            Type argType = args.get(i);
            rejectBorrowedStoredTypeArgs(argNode, argType);
            boolean covariant = isCovariant.test(i);
            Capability argAliasCap =
                    argCap == null ? aliasCapability(simpleTypeArgSimple(simple, i), scope) : null;
            boolean explicitBorrowed =
                    (argCap != null && argCap.BORROWED() != null)
                            || argAliasCap == Capability.CONST_BORROWED;
            if (explicitBorrowed && !covariant) {
                checker.warn(
                        "Invariant type parameter cannot be borrowed: " + sourceText(argNode),
                        argNode);
                updatedCaps.set(i, Capability.CONST_SHARED);
                changed = true;
            } else if (argCap == null
                    && argAliasCap == null
                    && !checker.isDeeplyImmutable(argType)
                    && covariant) {
                updatedCaps.set(i, Capability.CONST_BORROWED);
                changed = true;
            }
        }
        return changed;
    }

    private BabbleParser.SimpleTypeContext findMatchingSimpleType(
            BabbleParser.TypeContext type, Type target, ScopeNode scope) {
        if (type == null || type.unionType() == null || target == Type.NULL) {
            return null;
        }
        for (BabbleParser.IntersectionTypeContext inter : type.unionType().intersectionType()) {
            for (BabbleParser.NullableTypeContext part : inter.nullableType()) {
                BabbleParser.SimpleTypeContext s = unwrapNullableSimpleType(part);
                if (s != null) {
                    Type resolved = Type.withoutNull(nullableAnnotation(part, scope, false));
                    if (resolved.equals(target)) {
                        return s;
                    }
                }
            }
        }
        return null;
    }

    static BabbleParser.SimpleTypeContext singleSimpleType(BabbleParser.TypeContext type) {
        if (type == null || type.unionType() == null) {
            return null;
        }
        List<BabbleParser.IntersectionTypeContext> inters = type.unionType().intersectionType();
        if (inters.size() != 1) {
            return null;
        }
        List<BabbleParser.NullableTypeContext> parts = inters.get(0).nullableType();
        if (parts.size() != 1) {
            return null;
        }
        return unwrapNullableSimpleType(parts.get(0));
    }

    private static BabbleParser.SimpleTypeContext unwrapNullableSimpleType(
            BabbleParser.NullableTypeContext only) {
        if (only instanceof BabbleParser.NonParenTypeContext npt
                && npt.nonParenNullableType() instanceof BabbleParser.NonParenSimpleContext nps) {
            return nps.simpleType();
        }
        if (only instanceof BabbleParser.ParenTypeContext paren
                && paren.type() != null
                && paren.type().capPrefix() == null) {
            return singleSimpleType(paren.type());
        }
        return null;
    }

    static BabbleParser.CapPrefixContext simpleTypeArgCapPrefix(
            BabbleParser.SimpleTypeContext simple, int index) {
        BabbleParser.TypeArgumentsContext ta = simple.typeArguments();
        if (ta == null) {
            return null;
        }
        if (ta.INT() != null) {
            return null;
        }
        if (ta.nonParenNullableType() != null) {
            return index == 0 ? ta.capPrefix() : null;
        }
        if (index >= 0 && index < ta.typeArg().size()) {
            BabbleParser.TypeContext tc = ScopeAnalysis.typeArgType(ta.typeArg(index));
            return tc != null ? tc.capPrefix() : null;
        }
        return null;
    }

    private List<Capability> resolveStoredTypeArgCaps(
            BabbleParser.SimpleTypeContext simple, List<Type> args, ScopeNode scope) {
        return TupleTypeAnnotations.resolveStoredTypeArgCaps(this, simple, args, scope);
    }

    /** Resolves the type of a Babble value axiom ({@code axiom name: T}). */
    Type axiomValueAnnotation(BabbleParser.AxiomValueTypeContext avt, ScopeNode scope) {
        List<Type> members = new ArrayList<>(1 + avt.intersectionType().size());
        BabbleParser.AxiomIntersectionTypeContext firstInter = avt.axiomIntersectionType();
        Type headType = axiomValueHeadAnnotation(firstInter.axiomValueHead(), scope);
        if (headType == Type.ERROR) {
            return Type.ERROR;
        }
        List<Type> firstGroup = new ArrayList<>(1 + firstInter.nullableType().size());
        List<ParserRuleContext> firstNodes = new ArrayList<>(1 + firstInter.nullableType().size());
        firstGroup.add(headType);
        firstNodes.add(firstInter.axiomValueHead());
        for (BabbleParser.NullableTypeContext part : firstInter.nullableType()) {
            Type operand = nullableAnnotation(part, scope, false);
            if (operand == Type.ERROR) {
                return Type.ERROR;
            }
            firstGroup.add(operand);
            firstNodes.add(part);
        }
        Type firstCombined = combineIntersectionGroup(firstGroup, firstNodes);
        if (firstCombined == Type.ERROR) {
            return Type.ERROR;
        }
        members.add(firstCombined);
        for (BabbleParser.IntersectionTypeContext inter : avt.intersectionType()) {
            Type arm = groupAnnotation(inter.nullableType(), scope, false);
            if (arm == Type.ERROR) {
                return Type.ERROR;
            }
            members.add(arm);
        }
        return Type.union(members);
    }

    private Type axiomValueHeadAnnotation(
            BabbleParser.AxiomValueHeadContext head, ScopeNode scope) {
        if (head.simpleType() != null) {
            return simpleAnnotation(head.simpleType(), scope, false);
        }
        if (head.OVERLOAD() != null) {
            return resolveOverloadTypes(head.type(), "axiom", head, scope, false);
        }
        if (head.NULL() != null) {
            return Type.NULL;
        }
        Type base = annotation(head.type(0), scope, false);
        if (base == Type.ERROR) {
            return Type.ERROR;
        }
        return applyNullMod(base, head.nullMod, head);
    }

    private Type combineIntersectionGroup(List<Type> operands, List<ParserRuleContext> nodes) {
        if (operands.size() == 1) {
            return operands.get(0);
        }
        StringBuilder text = new StringBuilder();
        for (ParserRuleContext node : nodes) {
            if (!text.isEmpty()) {
                text.append(" & ");
            }
            text.append(node.getText().replace("?", ""));
        }
        for (int i = 0; i < operands.size(); i++) {
            Type operand = operands.get(i);
            if (Type.containsNull(operand)) {
                checker.warn(
                        "Nullable inside an intersection: "
                                + nodes.get(i).getText()
                                + " (write ("
                                + text
                                + ")?)",
                        nodes.get(i));
                return Type.ERROR;
            }
            if (!isIntersectable(operand)) {
                checker.warn("Only interfaces intersect: " + text, nodes.get(i));
                return Type.ERROR;
            }
            if (operand instanceof Type.JavaInstance java && java.type() == Object.class) {
                operands.set(i, Type.ANY);
            }
        }
        return Type.intersection(operands);
    }

    /** One operand of a union: a single type, or the intersection of several (BIP022-D1). */
    Type groupAnnotation(
            List<BabbleParser.NullableTypeContext> group, ScopeNode scope, boolean allowRaw) {
        List<Type> operands = new ArrayList<>(group.size());
        for (BabbleParser.NullableTypeContext part : group) {
            Type operand = nullableAnnotation(part, scope, allowRaw);
            if (operand == Type.ERROR) {
                return Type.ERROR;
            }
            operands.add(operand);
        }
        if (operands.size() == 1) {
            return operands.get(0);
        }
        String text = intersectionText(group);
        for (int i = 0; i < operands.size(); i++) {
            Type operand = operands.get(i);
            if (Type.containsNull(operand)) {
                checker.warn(
                        "Nullable inside an intersection: "
                                + group.get(i).getText()
                                + " (write ("
                                + text
                                + ")?)",
                        group.get(i));
                return Type.ERROR;
            }
            if (!isIntersectable(operand)) {
                checker.warn("Only interfaces intersect: " + text, group.get(i));
                return Type.ERROR;
            }
            if (operand instanceof Type.JavaInstance java && java.type() == Object.class) {
                operands.set(i, Type.ANY);
            }
        }
        return Type.intersection(operands);
    }

    private static String intersectionText(List<BabbleParser.NullableTypeContext> group) {
        StringBuilder text = new StringBuilder();
        for (BabbleParser.NullableTypeContext part : group) {
            if (!text.isEmpty()) {
                text.append(" & ");
            }
            text.append(part.getText().replace("?", ""));
        }
        return text.toString();
    }

    /**
     * Interfaces (Babble or Java, generic or not), unions of them, and {@code any} / {@code
     * Object}, which drop out.
     */
    private static boolean isIntersectable(Type type) {
        if (type == Type.ANY || Type.isParallelMarker(type)) {
            return true;
        }
        if (type instanceof Type.Instance instance) {
            return instance.descriptor().isInterface();
        }
        if (type instanceof Type.JavaInstance java) {
            return java.type().isInterface() || java.type() == Object.class;
        }
        if (type instanceof Type.Intersection) {
            return true;
        }
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(TypeAnnotations::isIntersectable);
        }
        return false;
    }

    private Type nullableAnnotation(
            BabbleParser.NullableTypeContext nullable, ScopeNode scope, boolean allowRaw) {
        if (nullable instanceof BabbleParser.NonParenTypeContext nonParen) {
            return nonParenAnnotation(nonParen.nonParenNullableType(), scope, allowRaw);
        }
        BabbleParser.ParenTypeContext paren = (BabbleParser.ParenTypeContext) nullable;
        Type base = annotation(paren.type(), scope, allowRaw);
        if (base == Type.ERROR) {
            return Type.ERROR;
        }
        return applyNullMod(base, paren.nullMod, paren);
    }

    private Type applyNullMod(Type base, Token nullMod, ParserRuleContext at) {
        if (base == Type.ERROR || nullMod == null) {
            return base;
        }
        if (nullMod.getType() == BabbleLexer.QUESTION) {
            return Type.nullable(base);
        }
        Type nonNull = Type.withoutNull(base);
        if (nonNull == Type.NOTHING && base != Type.NOTHING) {
            checker.warn("Cannot make null non-nullable: null", at);
            return Type.ERROR;
        }
        return nonNull;
    }

    Type nonParenAnnotation(
            BabbleParser.NonParenNullableTypeContext primary, ScopeNode scope, boolean allowRaw) {
        if (primary instanceof BabbleParser.FunctionTypeContext function) {
            List<Type.TypeVar> tparams = typeVarsOf(function, scope);
            boolean interfaceMethod = isDirectInterfaceMethodType(function, scope);
            EffectSet effs =
                    checker.effectModifiers != null
                            ? checker.effectModifiers
                                    .parseFunctionTypePrefix(
                                            function, interfaceMethod, checker.checkingEffects)
                                    .toEffectSet()
                            : EffectSet.EMPTY;
            List<Type.Parameter> fnParams =
                    functionTypeParameters(function.fnTypeParameters(), scope);
            java.util.Set<Integer> forwarded =
                    resolveForwardedParams(function.effectPrefix(), fnParams);
            QualType retQt =
                    function.type() != null
                            ? qualAnnotation(function.type(), scope, Capability.Position.RETURN)
                            : new QualType(Type.NULLABLE_ANY, Capability.CONST_BORROWED);
            return new Type.Function(
                    tparams,
                    fnParams,
                    retQt.type(),
                    retQt.capability(),
                    effs,
                    forwarded,
                    resolveCapturedCallings(function.effectPrefix(), fnParams).keySet(),
                    dimConstraintsOf(function));
        }
        if (primary instanceof BabbleParser.OverloadTypeContext overload) {
            return resolveOverloadTypes(
                    overload.type(), overloadTypeOwnerName(overload), overload, scope, allowRaw);
        }
        if (primary instanceof BabbleParser.NullTypeContext) {
            return Type.NULL;
        }
        BabbleParser.SimpleTypeContext simple =
                ((BabbleParser.NonParenSimpleContext) primary).simpleType();
        return simpleAnnotation(simple, scope, allowRaw);
    }

    private Type resolveOverloadTypes(
            List<BabbleParser.TypeContext> typeList,
            String setName,
            ParserRuleContext at,
            ScopeNode scope,
            boolean allowRaw) {
        List<Type.Function> alts = new ArrayList<>();
        boolean failed = false;
        for (BabbleParser.TypeContext operand : typeList) {
            Type t = annotation(operand, scope, allowRaw);
            if (t == Type.ERROR) {
                failed = true;
            } else if (t instanceof Type.Function fn) {
                alts.add(fn);
            } else if (t instanceof Type.Overloaded nested) {
                alts.addAll(nested.alternatives());
            } else {
                checker.warn("Type error: expected function type, got " + t, operand);
                failed = true;
            }
        }
        if (failed) {
            return Type.ERROR;
        }
        String ambig = OverloadSolver.checkWellFormed(checker.algebra, setName, alts);
        if (ambig != null) {
            checker.warn(ambig, at);
            return Type.ERROR;
        }
        return new Type.Overloaded(alts);
    }

    Type simpleAnnotation(
            BabbleParser.SimpleTypeContext simple, ScopeNode scope, boolean allowRaw) {
        Type result = simpleType(simple, scope, allowRaw);
        if (result == null) {
            checker.warn("Unknown type: " + ScopeAnalysis.simpleTypeNameText(simple), simple);
            return Type.ERROR;
        }
        if (result == Type.ERROR) {
            return Type.ERROR;
        }
        return applyNullMod(result, simple.nullMod, simple);
    }

    /**
     * The names of a {@code calling} clause that aren't parameters of its own function but of an
     * enclosing function literal or function type, mapped to that parameter (a {@code
     * FnParamContext} or a {@code FnTypeParamContext}, BIP017-D5): the clause of a function type in
     * the enclosing function's result type, or of a function type or literal in its body, may name
     * the callbacks it captures. Not its parameter types: a callback can't forward a sibling.
     */
    static java.util.Map<String, ParserRuleContext> resolveCapturedCallings(
            BabbleParser.EffectPrefixContext prefix, List<Type.Parameter> ownParams) {
        if (prefix == null || prefix.callingClause() == null) {
            return java.util.Map.of();
        }
        java.util.Map<String, ParserRuleContext> captured = new java.util.TreeMap<>();
        for (BabbleParser.IdentContext id : prefix.callingClause().ident()) {
            String name = id.getText();
            if (ownParams.stream().anyMatch(p -> name.equals(p.name()))) {
                continue;
            }
            ParserRuleContext param = enclosingParameter(prefix, name);
            if (param != null) {
                captured.put(name, param);
            }
        }
        return captured;
    }

    /**
     * The parameter {@code name} of the innermost function literal or function type enclosing
     * {@code prefix} that has one (see above), or null.
     */
    static ParserRuleContext enclosingParameter(
            BabbleParser.EffectPrefixContext prefix, String name) {
        org.antlr.v4.runtime.tree.ParseTree child = prefix;
        org.antlr.v4.runtime.tree.ParseTree parent = prefix.getParent();
        while (parent != null) {
            if (parent instanceof BabbleParser.FunctionLiteralContext enclosing
                    && child != enclosing.effectPrefix()) {
                if (child == enclosing.fnParameters()) {
                    return null;
                }
                for (BabbleParser.FnParamContext param : enclosing.fnParameters().fnParam()) {
                    if (param.ident() != null && name.equals(param.ident().getText())) {
                        return param;
                    }
                }
            }
            if (parent instanceof BabbleParser.FunctionTypeContext enclosing
                    && child != enclosing.effectPrefix()) {
                if (child == enclosing.fnTypeParameters()) {
                    return null;
                }
                for (BabbleParser.FnTypeParamContext param :
                        enclosing.fnTypeParameters().fnTypeParam()) {
                    if (param.ident() != null && name.equals(param.ident().getText())) {
                        return param;
                    }
                }
            }
            child = parent;
            parent = parent.getParent();
        }
        return null;
    }

    /**
     * Resolves {@code calling f} / {@code calling (f, g)} parameter names to 0-based parameter
     * indices (BIP017).
     */
    static java.util.Set<Integer> resolveForwardedParams(
            BabbleParser.EffectPrefixContext prefix, List<Type.Parameter> params) {
        if (prefix == null || prefix.callingClause() == null) {
            return java.util.Set.of();
        }
        java.util.Set<Integer> indices = new java.util.LinkedHashSet<>();
        for (BabbleParser.IdentContext id : prefix.callingClause().ident()) {
            String name = id.getText();
            for (int i = 0; i < params.size(); i++) {
                if (name.equals(params.get(i).name())) {
                    indices.add(i);
                    break;
                }
            }
        }
        return indices.isEmpty() ? java.util.Set.of() : java.util.Set.copyOf(indices);
    }

    /**
     * Resolves {@code typeArguments} ({@code T} or {@code (T1, T2)}) in {@code expr of
     * typeArguments}.
     */
    List<Type> resolveTypeArguments(BabbleParser.TypeArgumentsContext ta, ScopeNode scope) {
        return TupleTypeAnnotations.resolveTypeArguments(this, ta, scope);
    }

    List<Capability> resolveTypeArgumentCapabilities(
            BabbleParser.TypeArgumentsContext ta, ScopeNode scope) {
        return TupleTypeAnnotations.resolveTypeArgumentCapabilities(this, ta, scope);
    }

    /**
     * Parser rule node for the i-th type argument in {@code typeArguments} (for error locations).
     */
    static ParserRuleContext typeArgumentNode(BabbleParser.TypeArgumentsContext ta, int index) {
        if (ta.INT() != null) {
            return ta;
        }
        if (ta.nonParenNullableType() != null) {
            return ta.nonParenNullableType();
        }
        BabbleParser.TypeArgContext arg = ta.typeArg(index);
        BabbleParser.TypeContext tc = ScopeAnalysis.typeArgType(arg);
        return tc != null ? tc : arg;
    }

    private static int simpleTypeArgCount(BabbleParser.SimpleTypeContext simple) {
        BabbleParser.TypeArgumentsContext ta = simple.typeArguments();
        if (ta == null) {
            return 0;
        }
        return (ta.nonParenNullableType() != null || ta.INT() != null) ? 1 : ta.typeArg().size();
    }

    static ParserRuleContext simpleTypeArgNode(BabbleParser.SimpleTypeContext simple, int index) {
        return typeArgumentNode(simple.typeArguments(), index);
    }

    private static ParserRuleContext climbSingleTypeParent(ParserRuleContext node) {
        ParserRuleContext p = node.getParent();
        if (p instanceof BabbleParser.NonParenTypeContext) {
            p = p.getParent();
        }
        if (p instanceof BabbleParser.IntersectionTypeContext inter
                && inter.nullableType().size() == 1) {
            p = p.getParent();
        }
        if (p instanceof BabbleParser.UnionTypeContext union
                && union.intersectionType().size() == 1) {
            p = p.getParent();
        }
        if (p instanceof BabbleParser.TypeContext) {
            p = p.getParent();
        }
        return p;
    }

    private static boolean isDirectInterfaceMethodType(
            BabbleParser.FunctionTypeContext fn, ScopeNode scope) {
        if (scope == null || scope.kind != ScopeNode.Kind.INTERFACE_BODY) {
            return false;
        }
        ParserRuleContext p = climbSingleTypeParent(fn);
        if (p instanceof BabbleParser.OverloadTypeContext ov) {
            p = climbSingleTypeParent(ov);
        }
        return p instanceof BabbleParser.DefExpressionContext def && def.value == null;
    }

    private static String overloadTypeOwnerName(BabbleParser.OverloadTypeContext overload) {
        ParserRuleContext p = climbSingleTypeParent(overload);
        if (p instanceof BabbleParser.DefExpressionContext def) {
            return def.name.getText();
        }
        if (p instanceof BabbleParser.FnParamContext fp) {
            return fp.ident().getText();
        }
        if (p instanceof BabbleParser.ClassParamContext cp) {
            return cp.ident().getText();
        }
        if (p instanceof BabbleParser.FnTypeParamContext ftp && ftp.ident() != null) {
            return ftp.ident().getText();
        }
        return "overload";
    }

    private List<Type.Parameter> functionTypeParameters(
            BabbleParser.FnTypeParametersContext declaration, ScopeNode scope) {
        List<Type.Parameter> result = new ArrayList<>();
        int kwStart = ScopeAnalysis.keywordOnlyStart(declaration);
        int index = 0;
        List<BabbleParser.FnTypeParamContext> params = declaration.fnTypeParam();
        for (BabbleParser.FnTypeParamContext parameter : params) {
            QualType qt = qualAnnotation(parameter.type(), scope, Capability.Position.PARAM);
            Type type = qt.type();
            boolean packRest =
                    TupleTypeAnnotations.isPackRestParam(
                            this, type, parameter.rest, index == params.size() - 1, parameter);
            boolean rest = parameter.rest != null && !packRest;
            if (rest && ScopeAnalysis.isParamRestNullable(parameter) && type != Type.ERROR) {
                type = Type.nullable(type);
            }
            if (checker.effectModifiers != null) {
                checker.effectModifiers.parseParamMods(parameter, checker.checkingEffects);
            }
            String name = parameter.ident() != null ? parameter.ident().getText() : "p" + index;
            boolean optional = parameter.optional != null;
            boolean keywordOnly = index >= kwStart;
            result.add(
                    new Type.Parameter(
                            name, type, optional, keywordOnly, rest, packRest, qt.capability()));
            index++;
        }
        return result;
    }

    /**
     * T1: the built-in names, generic type parameters, a class or interface literal bound to a def
     * (possibly reached through packages or modules), or a Java class. Null when unknown.
     */
    private Type simpleType(
            BabbleParser.SimpleTypeContext type, ScopeNode scope, boolean allowRaw) {
        List<String> path = ScopeAnalysis.simpleTypePath(type);
        if (path.size() == 1) {
            Type.TypeVar tv = resolveTypeVar(path.get(0), type, scope);
            if (tv != null) {
                if (type.OF() != null) {
                    checker.warn(
                            "Wrong number of type arguments: expected 0, got "
                                    + simpleTypeArgCount(type),
                            type);
                    return Type.ERROR;
                }
                if (tv.isVariadic() && !TupleTypeAnnotations.isPackExpansionPosition(type)) {
                    checker.warn(
                            "Type error: variadic type parameter "
                                    + tv.name()
                                    + " must be expanded with ...",
                            type);
                    return Type.ERROR;
                }
                return tv;
            }
        }
        Object resolved =
                ScopeAnalysis.isCoreTypeKeyword(type)
                        ? null
                        : TypeChecker.resolveName(null, path.get(0), scope);
        if (path.size() == 1 && resolved == null) {
            if ("array".equals(path.get(0))) {
                return instantiateArrayOrSliceType(type, scope, false);
            }
            if ("slice".equals(path.get(0))) {
                return instantiateArrayOrSliceType(type, scope, true);
            }
            if ("tuple".equals(path.get(0))) {
                return TupleTypeAnnotations.instantiateTupleType(this, type, scope, allowRaw);
            }
            if ("tensor".equals(path.get(0))) {
                return TensorTypeAnnotations.instantiateTensorType(this, type, scope);
            }
            Class<?> coreCollection =
                    switch (path.get(0)) {
                        case "list" -> java.util.List.class;
                        case "set" -> java.util.Set.class;
                        case "sortedset" -> java.util.SortedSet.class;
                        case "map" -> java.util.Map.class;
                        case "sortedmap" -> java.util.SortedMap.class;
                        case "entry" -> java.util.Map.Entry.class;
                        case "range" -> org.babblelang.runtime.jvm.Range.class;
                        default -> null;
                    };
            if (coreCollection != null) {
                return instantiateJavaType(coreCollection, type, scope, allowRaw);
            }
            Class<?> preludeJava = BlockScopes.preludeProtocolClass(path.get(0));
            if (preludeJava != null) {
                return instantiateJavaType(preludeJava, type, scope, allowRaw);
            }
            if (checker.pass.preludeAtoms != null
                    && BlockScopes.isPreludeAtomType(path.get(0))
                    && checker.pass.preludeAtoms.summary() != null) {
                Type exported = checker.pass.preludeAtoms.summary().exportType(path.get(0));
                if (exported instanceof Type.ClassValue cv) {
                    return instantiateBabbleType(cv.descriptor(), type, scope, allowRaw);
                }
                if (exported instanceof Type.Instance inst) {
                    return instantiateBabbleType(inst.descriptor(), type, scope, allowRaw);
                }
                if (exported instanceof Type.TypeAlias alias) {
                    return instantiateAlias(alias, type, scope, allowRaw);
                }
            }
            Type builtin =
                    switch (path.get(0)) {
                        case "byte" -> Type.BYTE;
                        case "short" -> Type.SHORT;
                        case "int" -> Type.INT;
                        case "long" -> Type.LONG;
                        case "float16" -> Type.FLOAT16;
                        case "bfloat16" -> Type.BFLOAT16;
                        case "float" -> Type.FLOAT;
                        case "double" -> Type.DOUBLE;
                        case "bool" -> Type.BOOL;
                        case "char" -> Type.CHAR;
                        case "string" -> Type.STRING;
                        case "exception" ->
                                new Type.JavaInstance(
                                        org.babblelang.runtime.jvm.BabbleException.class);
                        case "any" -> Type.ANY;
                        case "Send" -> Type.SEND;
                        case "Sync" -> Type.SYNC;
                        case "void" -> Type.NULL;
                        default -> null;
                    };
            if (builtin == null) {
                return null;
            }
            if (type.OF() != null) {
                checker.warn(
                        "Wrong number of type arguments: expected 0, got "
                                + simpleTypeArgCount(type),
                        type);
                return Type.ERROR;
            }
            if (type.scalarBounds() != null) {
                return ScalarBoundParser.parseType(
                        builtin, type.scalarBounds(), type, checker::warn);
            }
            return builtin;
        }
        if (resolved instanceof BabbleParser.DefExpressionContext def) {
            markReferencedTypeDef(type, def);
            if (path.size() == 1 && def.value instanceof BabbleParser.TypeAliasExpressionContext) {
                Type alias = aliasOf(def);
                return alias instanceof Type.TypeAlias typeAlias
                        ? instantiateAlias(typeAlias, type, scope, allowRaw)
                        : alias;
            }
            if (path.size() == 1) {
                if (!checker.isReassigned(def)) {
                    TypeNode node = classNode(def.value, checker.scopeOf(def), 0);
                    if (node != null) {
                        return instantiateBabbleType(node.descriptor, type, scope, allowRaw);
                    }
                }
            } else {
                String imported = importedPackage(def.value);
                if (imported != null) {
                    Class<?> java =
                            JavaTypeBridge.loadClass(
                                    imported + "." + String.join(".", path.subList(1, path.size())),
                                    checker.pass.hostEffects.classLoader());
                    return java != null ? instantiateJavaType(java, type, scope, allowRaw) : null;
                }
            }
            if (fromModule(def.value, checker.scopeOf(def), 0)) {
                Type through = typeThroughModule(checker.typeOfDeclaration(def), path, type);
                if (through == null || through == Type.ERROR) {
                    return through;
                }
                if (through instanceof Type.Instance inst) {
                    return instantiateBabbleType(inst.descriptor(), type, scope, allowRaw);
                }
                if (through instanceof Type.TypeAlias alias) {
                    return instantiateAlias(alias, type, scope, allowRaw);
                }
                return null;
            }
            return null;
        }
        if (resolved == null && (path.get(0).equals("java") || path.get(0).equals("javax"))) {
            Class<?> java =
                    JavaTypeBridge.loadClass(
                            String.join(".", path), checker.pass.hostEffects.classLoader());
            return java != null ? instantiateJavaType(java, type, scope, allowRaw) : null;
        }
        return null;
    }

    private List<Type> resolveTypeArguments(BabbleParser.SimpleTypeContext type, ScopeNode scope) {
        BabbleParser.TypeArgumentsContext ta = type.typeArguments();
        if (ta == null) {
            return null;
        }
        if (ta.INT() != null) {
            Type resolved = TensorTypeAnnotations.resolveSingleIntTypeArg(this, ta);
            return resolved == Type.ERROR ? null : new ArrayList<>(List.of(resolved));
        }
        if (ta.nonParenNullableType() != null) {
            Type resolved = nonParenAnnotation(ta.nonParenNullableType(), scope, false);
            return resolved == Type.ERROR ? null : new ArrayList<>(List.of(resolved));
        }
        List<Type> args = new ArrayList<>(ta.typeArg().size());
        for (BabbleParser.TypeArgContext arg : ta.typeArg()) {
            Type resolved = TupleTypeAnnotations.resolveTypeArg(this, arg, scope);
            if (resolved == Type.ERROR) {
                return null;
            }
            args.add(resolved);
        }
        return args;
    }

    static String sourceText(ParserRuleContext ctx) {
        return ctx.getStart()
                .getInputStream()
                .getText(
                        org.antlr.v4.runtime.misc.Interval.of(
                                ctx.getStart().getStartIndex(), ctx.getStop().getStopIndex()));
    }

    private Type instantiateArrayOrSliceType(
            BabbleParser.SimpleTypeContext simple, ScopeNode scope, boolean isSlice) {
        if (simple.OF() == null) {
            checker.warn("Missing type arguments: " + sourceText(simple), simple);
            return Type.ERROR;
        }
        List<Type> args = resolveTypeArguments(simple, scope);
        if (args == null) {
            return Type.ERROR;
        }
        if (args.size() != 1) {
            checker.warn("Wrong number of type arguments: expected 1, got " + args.size(), simple);
            return Type.ERROR;
        }
        List<Capability> caps = resolveStoredTypeArgCaps(simple, args, scope);
        if (!isSlice) {
            SliceTypeAnnotations.checkStoredTypeArg(this, args.get(0), simple);
        }
        return isSlice
                ? new Type.Slice(args.get(0), caps.get(0))
                : new Type.Array(args.get(0), caps.get(0));
    }

    private Type.TypeAlias resolveTypeAlias(
            BabbleParser.SimpleTypeContext simple, ScopeNode scope) {
        if (simple == null || ScopeAnalysis.isCoreTypeKeyword(simple)) {
            return null;
        }
        List<String> path = ScopeAnalysis.simpleTypePath(simple);
        Object resolved = TypeChecker.resolveName(null, path.get(0), scope);
        Type t = null;
        if (resolved == null
                && path.size() == 1
                && checker.pass.preludeAtoms != null
                && BlockScopes.isPreludeAtomType(path.get(0))
                && checker.pass.preludeAtoms.summary() != null) {
            t = checker.pass.preludeAtoms.summary().exportType(path.get(0));
        } else if (resolved instanceof BabbleParser.DefExpressionContext def) {
            markReferencedTypeDef(simple, def);
            if (path.size() == 1 && def.value instanceof BabbleParser.TypeAliasExpressionContext) {
                t = aliasOf(def);
            } else if (fromModule(def.value, checker.scopeOf(def), 0)) {
                t = typeThroughModule(checker.typeOfDeclaration(def), path, simple);
            }
        }
        return t instanceof Type.TypeAlias ta ? ta : null;
    }

    boolean resolvesToArrayAlias(BabbleParser.SimpleTypeContext simple, ScopeNode scope) {
        Type.TypeAlias ta = resolveTypeAlias(simple, scope);
        return ta != null && Type.withoutNull(ta.aliased()) instanceof Type.Array;
    }

    Capability aliasCapability(BabbleParser.SimpleTypeContext simple, ScopeNode scope) {
        Type.TypeAlias ta = resolveTypeAlias(simple, scope);
        return ta != null ? ta.capability() : null;
    }

    Capability aliasCapability(BabbleParser.TypeContext type, ScopeNode scope) {
        return aliasCapability(singleSimpleType(type), scope);
    }

    boolean resolvesToCapabilityAlias(BabbleParser.SimpleTypeContext simple, ScopeNode scope) {
        return aliasCapability(simple, scope) != null;
    }

    Capability resolvePrefixOrAliasCap(
            BabbleParser.CapPrefixContext prefix,
            BabbleParser.SimpleTypeContext simple,
            ScopeNode scope,
            Capability.Position pos,
            ParserRuleContext at) {
        Capability aliasCap = prefix == null ? aliasCapability(simple, scope) : null;
        if (aliasCap == null) {
            return resolveCapOrReport(prefix, pos, at);
        }
        if (pos != Capability.Position.STORED) {
            return aliasCap;
        }
        return switch (aliasCap) {
            case MUT_BORROWED, MUT_SHARED -> Capability.MUT_SHARED;
            case CONST_SHARED -> Capability.CONST_SHARED;
            case CONST_BORROWED, CONST_UNIQUE, MUT_UNIQUE -> {
                checker.warn(
                        "Stored position cannot be "
                                + (aliasCap.isUnique() ? "unique" : "borrowed")
                                + ": "
                                + sourceText(at),
                        at);
                yield Capability.CONST_SHARED;
            }
        };
    }

    static BabbleParser.SimpleTypeContext simpleTypeArgSimple(
            BabbleParser.SimpleTypeContext simple, int index) {
        return extractSimpleType(simpleTypeArgNode(simple, index));
    }

    static BabbleParser.SimpleTypeContext extractSimpleType(ParserRuleContext node) {
        if (node instanceof BabbleParser.TypeContext tc) {
            return singleSimpleType(tc);
        }
        return node instanceof BabbleParser.NonParenSimpleContext nps ? nps.simpleType() : null;
    }

    /**
     * Resolves and validates arity of explicit {@code of ...} type arguments. Returns {@code null}
     * on diagnostic failure (caller returns {@link Type#ERROR}).
     */
    private List<Type> resolveValidatedTypeArguments(
            BabbleParser.SimpleTypeContext simple,
            ScopeNode scope,
            int expected,
            boolean forbidParameterized) {
        if (forbidParameterized) {
            checker.warn("Cannot cast to parameterized type: " + sourceText(simple), simple);
            return null;
        }
        List<Type> args = resolveTypeArguments(simple, scope);
        if (args == null) {
            return null;
        }
        if (args.size() != expected) {
            checker.warn(
                    "Wrong number of type arguments: expected " + expected + ", got " + args.size(),
                    simple);
            return null;
        }
        return args;
    }

    private Type instantiateBabbleType(
            TypeDescriptor node,
            BabbleParser.SimpleTypeContext simple,
            ScopeNode scope,
            boolean allowRaw) {
        int expected = node.typeParameters.size();
        if (simple.OF() == null) {
            if (expected == 0) {
                return new Type.Instance(node);
            }
            if (allowRaw) {
                return rawInstance(node);
            }
            checker.warn("Missing type arguments: " + sourceText(simple), simple);
            return Type.ERROR;
        }
        List<Type> args = resolveValidatedTypeArguments(simple, scope, expected, allowRaw);
        if (args == null || !checkTypeParamBounds(typeVarsOf(node), args, simple)) {
            return Type.ERROR;
        }
        JavaTypeBridge.BadJavaArrayTypeArg badArr = checkBabbleNodeArrayTypeArgs(node, args);
        if (badArr != null) {
            checker.warn(badArr.message(), simpleTypeArgNode(simple, badArr.index()));
            return Type.ERROR;
        }
        List<Capability> caps = resolveStoredTypeArgCaps(simple, args, scope);
        return new Type.Instance(node, args, caps);
    }

    /** Verifies every upper bound and pack constraint on {@code vars} against {@code args}. */
    private boolean checkTypeParamBounds(
            List<Type.TypeVar> vars, List<Type> args, BabbleParser.SimpleTypeContext simple) {
        return TupleTypeAnnotations.checkTypeParamBounds(this, vars, args, simple);
    }

    /**
     * Checks BIP020-D13 (§2.6) on a generic Babble class or interface instantiation: rejects
     * primitive scalar type arguments when a class/interface type parameter becomes a primitive
     * array element in constructor parameters, members, or parent interfaces.
     */
    JavaTypeBridge.BadJavaArrayTypeArg checkBabbleNodeArrayTypeArgs(
            TypeDescriptor desc, List<Type> args) {
        if (desc == null
                || args.isEmpty()
                || args.stream().noneMatch(Type::isPrimitiveScalar)
                || !activeArrayChecks.add(desc)) {
            return null;
        }
        try {
            List<Type.TypeVar> vars = typeVarsOf(desc);
            if (vars.size() != args.size()) {
                return null;
            }
            Map<Type.TypeVar, Type> env = new HashMap<>(vars.size());
            for (int i = 0; i < vars.size(); i++) {
                env.put(vars.get(i), args.get(i));
            }
            TypeNode node = checker.pass.typeNode(desc);
            if (!desc.isInterface()) {
                if (node == null || !checker.isLocal(node.ctx)) {
                    List<Type.Parameter> importedCtor = checker.imported().constructorParams(desc);
                    if (importedCtor != null) {
                        for (Type.Parameter p : importedCtor) {
                            TypeAlgebra.BadArraySubstitution bad =
                                    checker.algebra.findPrimitiveArraySubstitution(p.type(), env);
                            if (bad != null) {
                                return toBadArg(vars, bad);
                            }
                        }
                    }
                } else if (node.ctx instanceof BabbleParser.ClassExpressionContext cls) {
                    ScopeNode clsScope = checker.scopeOf(cls);
                    if (cls.classParameters() != null) {
                        for (BabbleParser.ClassParamContext p :
                                cls.classParameters().classParam()) {
                            Type pt =
                                    p.type() != null
                                            ? annotation(p.type(), clsScope)
                                            : checker.slots.inferredType(SlotInference.PARAMS, p);
                            TypeAlgebra.BadArraySubstitution bad =
                                    checker.algebra.findPrimitiveArraySubstitution(pt, env);
                            if (bad != null) {
                                return toBadArg(vars, bad);
                            }
                        }
                    }
                    for (TypeNode.Constructor ctor : node.constructors) {
                        if (!ctor.isPrimary
                                && ctor.initBlock != null
                                && ctor.initBlock.fnParameters() != null) {
                            ScopeNode initScope = checker.scopeOf(ctor.initBlock);
                            for (BabbleParser.FnParamContext p :
                                    ctor.initBlock.fnParameters().fnParam()) {
                                Type pt =
                                        p.type() != null
                                                ? annotation(p.type(), initScope)
                                                : checker.slots.inferredType(
                                                        SlotInference.PARAMS, p);
                                TypeAlgebra.BadArraySubstitution bad =
                                        checker.algebra.findPrimitiveArraySubstitution(pt, env);
                                if (bad != null) {
                                    return toBadArg(vars, bad);
                                }
                            }
                        }
                    }
                }
            }
            for (TypeDescriptor.Member member : desc.members.values()) {
                Type mt = memberPatternForArrayCheck(desc, node, member);
                TypeAlgebra.BadArraySubstitution bad =
                        checker.algebra.findPrimitiveArraySubstitution(mt, env);
                if (bad != null) {
                    return toBadArg(vars, bad);
                }
            }
            for (int i = 0; i < desc.parents.size(); i++) {
                Type pt = parentAnnotation(desc, i);
                TypeAlgebra.BadArraySubstitution bad =
                        checker.algebra.findPrimitiveArraySubstitution(pt, env);
                if (bad != null) {
                    return toBadArg(vars, bad);
                }
                if (pt instanceof Type.Instance parentInst
                        && !parentInst.typeArguments().isEmpty()) {
                    List<Type> subParentArgs =
                            parentInst.typeArguments().stream()
                                    .map(a -> checker.algebra.substitute(a, env))
                                    .toList();
                    JavaTypeBridge.BadJavaArrayTypeArg parentBad =
                            checkBabbleNodeArrayTypeArgs(parentInst.descriptor(), subParentArgs);
                    if (parentBad != null) {
                        return parentBad;
                    }
                } else if (pt instanceof Type.JavaInstance javaParent
                        && !javaParent.typeArguments().isEmpty()) {
                    List<Type> subParentArgs =
                            javaParent.typeArguments().stream()
                                    .map(a -> checker.algebra.substitute(a, env))
                                    .toList();
                    JavaTypeBridge.BadJavaArrayTypeArg parentBad =
                            JavaTypeBridge.checkJavaClassArrayTypeArgs(
                                    javaParent.type(), subParentArgs, checker.algebra);
                    if (parentBad != null) {
                        return parentBad;
                    }
                }
            }
            return null;
        } finally {
            activeArrayChecks.remove(desc);
        }
    }

    private Type memberPatternForArrayCheck(
            TypeDescriptor desc, TypeNode node, TypeDescriptor.Member memberDesc) {
        TypeNode.Member member = node != null ? node.members.get(memberDesc.name) : null;
        if (member == null || !checker.isLocal(member.declaration)) {
            return checker.imported().memberType(desc, memberDesc.name);
        }
        Type declared = declaredType(member.declaration);
        if (declared != null) {
            return declared;
        }
        if (member.function != null) {
            ScopeNode fnScope = checker.scopeOf(member.function);
            List<Type.Parameter> params = new ArrayList<>();
            for (BabbleParser.FnParamContext fp : member.function.fnParameters().fnParam()) {
                Type pt =
                        fp.type() != null
                                ? annotation(fp.type(), fnScope)
                                : checker.slots.inferredType(SlotInference.PARAMS, fp);
                if (pt != null) {
                    params.add(
                            new Type.Parameter(fp.ident().getText(), pt, fp.defaultValue != null));
                }
            }
            Type ret =
                    member.function.type() != null
                            ? annotation(member.function.type(), fnScope)
                            : Type.NULLABLE_ANY;
            return new Type.Function(params, ret);
        }
        return checker.slots.inferredType(SlotInference.MEMBERS, member.declaration);
    }

    private static JavaTypeBridge.BadJavaArrayTypeArg toBadArg(
            List<Type.TypeVar> vars, TypeAlgebra.BadArraySubstitution bad) {
        int idx = bad.cause() != null ? vars.indexOf(bad.cause()) : 0;
        return new JavaTypeBridge.BadJavaArrayTypeArg(Math.max(0, idx), bad.message());
    }

    private Type instantiateJavaType(
            Class<?> java,
            BabbleParser.SimpleTypeContext simple,
            ScopeNode scope,
            boolean allowRaw) {
        int expected = JavaTypeBridge.typeParameterCount(java);
        if (simple.OF() == null) {
            if (expected == 0) {
                return JavaTypeBridge.fromJava(java);
            }
            if (allowRaw) {
                return JavaTypeBridge.rawJavaInstance(java);
            }
            checker.warn("Missing type arguments: " + sourceText(simple), simple);
            return Type.ERROR;
        }
        List<Type> args = resolveValidatedTypeArguments(simple, scope, expected, allowRaw);
        if (args == null) {
            return Type.ERROR;
        }
        int badArg = JavaTypeBridge.checkJavaTypeArguments(java, args, checker.algebra);
        if (badArg >= 0) {
            checker.warn(
                    "Type error: type argument "
                            + args.get(badArg)
                            + " does not satisfy bound "
                            + JavaTypeBridge.typeParameterName(java, badArg)
                            + " of "
                            + java.getName(),
                    simpleTypeArgNode(simple, badArg));
            return Type.ERROR;
        }
        JavaTypeBridge.BadJavaArrayTypeArg badArr =
                JavaTypeBridge.checkJavaClassArrayTypeArgs(java, args, checker.algebra);
        if (badArr != null) {
            checker.warn(badArr.message(), simpleTypeArgNode(simple, badArr.index()));
            return Type.ERROR;
        }
        List<Capability> caps = resolveStoredTypeArgCaps(simple, args, scope);
        return new Type.JavaInstance(java, args, caps);
    }

    static Type.Instance rawInstance(TypeDescriptor node) {
        if (node.typeParameters.isEmpty()) {
            return new Type.Instance(node);
        }
        return new Type.Instance(
                node, Collections.nCopies(node.typeParameters.size(), Type.NULLABLE_ANY));
    }

    /**
     * Whether a value is {@code import("file.ba")}, or selected from a def of such a value: {@code
     * def shapes = import("shapes.ba"); def Circle = shapes.Circle}.
     */
    private boolean fromModule(ParserRuleContext value, ScopeNode scope, int depth) {
        if (value == null || depth > 16) {
            return false;
        }
        value = ScopeAnalysis.unwrap(value);
        if (value instanceof BabbleParser.CallContext call) {
            return call.nonOrExpr() instanceof BabbleParser.SelectorContext callee
                    && callee.nonOrExpr() == null
                    && callee.ident().getText().equals("import")
                    && call.callParameters().callParameter().size() == 1
                    && ScopeAnalysis.unwrap(call.callParameters().callParameter(0).expression())
                            instanceof BabbleParser.StringContext string
                    && org.babblelang.runtime.jvm.Module.isBabbleModulePath(
                            org.babblelang.parser.StringLiterals.decode(string));
        }
        if (value instanceof BabbleParser.SelectorContext selector) {
            if (selector.nonOrExpr() != null) {
                return fromModule(selector.nonOrExpr(), scope, depth + 1);
            }
            return TypeChecker.resolveName(null, selector.ident().getText(), scope)
                            instanceof BabbleParser.DefExpressionContext def
                    && fromModule(def.value, checker.scopeOf(def), depth + 1);
        }
        return false;
    }

    /**
     * A type named through a module: {@code shapes.Circle}, {@code lib.geo.Point}, or {@code
     * Circle} after {@code def Circle = shapes.Circle}. The class or interface the path ends on, as
     * its own file types it; error when a file on the way can't be typed (a cycle); null when the
     * path names no class or interface.
     */
    private Type typeThroughModule(Type type, List<String> path, ParserRuleContext at) {
        for (int i = 1; i < path.size() && type != null && type != Type.ERROR; i++) {
            if (type instanceof Type.Module module) {
                if (!module.module().isTyped() && module.module().exports().contains(path.get(i))) {
                    checker.warn(
                            "Missing type: "
                                    + path.get(i)
                                    + " (import cycle with "
                                    + module.module().name()
                                    + ")",
                            at);
                    return Type.ERROR;
                }
                type = MemberTypes.exportType(module.module(), path.get(i));
            } else {
                return null;
            }
        }
        if (type == Type.ERROR) {
            return Type.ERROR;
        }
        if (type instanceof Type.TypeAlias alias) {
            return alias;
        }
        return type instanceof Type.ClassValue value ? new Type.Instance(value.descriptor()) : null;
    }

    private final Map<BabbleParser.DefExpressionContext, Type> aliases = new IdentityHashMap<>();
    private final java.util.Set<BabbleParser.DefExpressionContext> resolvingAliases =
            java.util.Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * What {@code def name = type T} stands for (BIP023): a {@link Type.TypeAlias} of {@code T},
     * resolved where the def is, generic over the def's type parameters; an error for an alias that
     * names itself.
     */
    Type aliasOf(BabbleParser.DefExpressionContext def) {
        Type cached = aliases.get(def);
        if (cached != null) {
            return cached;
        }
        BabbleParser.TypeAliasExpressionContext alias =
                (BabbleParser.TypeAliasExpressionContext) def.value;
        if (!resolvingAliases.add(def)) {
            checker.warn("Recursive type alias: " + def.name.getText(), alias.aliased);
            return Type.ERROR;
        }
        Type result;
        try {
            Type aliased = annotation(alias.aliased, checker.scopeOf(def));
            Capability aliasCap =
                    alias.aliased.capPrefix() != null
                            ? ScopeAnalysis.resolveCapPrefix(
                                    alias.aliased.capPrefix(), Capability.Position.PARAM)
                            : aliasCapability(alias.aliased, checker.scopeOf(def));
            result =
                    aliased == Type.ERROR
                            ? Type.ERROR
                            : new Type.TypeAlias(
                                    def.name.getText(), typeVarsOf(def), aliased, aliasCap);
        } finally {
            resolvingAliases.remove(def);
        }
        aliases.put(def, result);
        return result;
    }

    /**
     * An annotation naming an alias: its type, with the alias's type parameters bound to the
     * annotation's arguments.
     */
    private Type instantiateAlias(
            Type.TypeAlias alias,
            BabbleParser.SimpleTypeContext simple,
            ScopeNode scope,
            boolean allowRaw) {
        int expected = alias.typeParameters().size();
        if (simple.OF() == null) {
            if (expected == 0) {
                return alias.aliased();
            }
            if (allowRaw) {
                Map<Type.TypeVar, Type> raw = new HashMap<>();
                for (Type.TypeVar tv : alias.typeParameters()) {
                    raw.put(tv, Type.NULLABLE_ANY);
                }
                return checker.algebra.substitute(alias.aliased(), raw);
            }
            checker.warn("Missing type arguments: " + sourceText(simple), simple);
            return Type.ERROR;
        }
        List<Type> args = resolveValidatedTypeArguments(simple, scope, expected, false);
        if (args == null || !checkTypeParamBounds(alias.typeParameters(), args, simple)) {
            return Type.ERROR;
        }
        Map<Type.TypeVar, Type> bindings = new HashMap<>();
        for (int i = 0; i < expected; i++) {
            bindings.put(alias.typeParameters().get(i), args.get(i));
        }
        return checker.algebra.substitute(alias.aliased(), bindings);
    }

    private TypeNode classNode(ParserRuleContext value, ScopeNode scope, int depth) {
        if (value == null || depth > 16) {
            return null;
        }
        value = ScopeAnalysis.unwrap(value);
        if (value instanceof BabbleParser.ClassExpressionContext
                || value instanceof BabbleParser.InterfaceExpressionContext
                || value instanceof BabbleParser.EnumExpressionContext) {
            return checker.pass.typeNodes.get(value);
        }
        if (value instanceof BabbleParser.SelectorContext selector
                && selector.nonOrExpr() == null
                && scope != null) {
            Object resolved = TypeChecker.resolveName(null, selector.ident().getText(), scope);
            if (resolved instanceof BabbleParser.DefExpressionContext def
                    && !checker.isReassigned(def)
                    && def.value != null) {
                return classNode(def.value, checker.scopeOf(def), depth + 1);
            }
        }
        return null;
    }

    /** The literal argument of {@code import("…")}, or a subpackage selected from it, or null. */
    private static String importedPackage(ParserRuleContext value) {
        value = ScopeAnalysis.unwrap(value);
        if (value instanceof BabbleParser.SelectorContext selector
                && selector.nonOrExpr() != null) {
            String base = importedPackage(selector.nonOrExpr());
            return base != null ? base + "." + ScopeAnalysis.selectorName(selector) : null;
        }
        if (value instanceof BabbleParser.CallContext call
                && call.nonOrExpr() instanceof BabbleParser.SelectorContext callee
                && callee.nonOrExpr() == null
                && callee.ident().getText().equals("import")
                && call.callParameters().callParameter().size() == 1
                && ScopeAnalysis.unwrap(call.callParameters().callParameter(0).expression())
                        instanceof BabbleParser.StringContext string) {
            String name = org.babblelang.parser.StringLiterals.decode(string);
            // A file name imports a Babble module, whose members are not known statically.
            return org.babblelang.runtime.jvm.Module.isBabbleModulePath(name) ? null : name;
        }
        return null;
    }
}
