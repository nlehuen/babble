package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OverloadSolver;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstAxiom;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.ast.IdentityKey;

/**
 * Type annotations: what an {@link AstType} denotes (builtins, nullables, unions, function types,
 * classes and interfaces with their type arguments, Java classes, and classes reached through
 * modules and packages), the type variables generic defs and classes declare, and the annotation a
 * def or parameter carries. Resolved once per walk and cached ({@code BIP015-I4}).
 */
final class TypeAnnotations {
    private record QualKey(IdentityKey<AstType> type, Capability.Position pos) {}

    final TypeChecker checker;
    private final Map<AstType, Type> annotations = new IdentityHashMap<>();
    private final Set<AstExpr.Def> referencedTypeDefs =
            Collections.newSetFromMap(new IdentityHashMap<>());

    Set<AstExpr.Def> referencedTypeDefs() {
        return referencedTypeDefs;
    }

    private void markReferencedTypeDef(AstNode useSite, AstExpr.Def def) {
        for (AstNode p = useSite; p != null; p = checker.parent(p)) {
            if (p == def) {
                return;
            }
        }
        referencedTypeDefs.add(def);
    }

    private final Map<QualKey, QualType> qualAnnotations = new HashMap<>();
    private final Map<AstNode, List<TypeVar>> ownerTypeVars = new IdentityHashMap<>();
    private final Map<AstNode, List<TensorShape.DimConstraint>> ownerDimConstraints =
            new IdentityHashMap<>();
    private final Map<AstNode, SymbolId> ownerSymbolIds = new IdentityHashMap<>();
    private final Set<AstNode> boundsResolved = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<TypeDescriptor> activeArrayChecks =
            Collections.newSetFromMap(new IdentityHashMap<>());

    TypeAnnotations(TypeChecker checker) {
        this.checker = checker;
    }

    Map<AstType, Type> annotations() {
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
    SymbolId symbolOf(AstExpr.Def def) {
        return ownerSymbolIds.get(def);
    }

    /** The annotation a def or parameter declares, or null. */
    Type declaredType(AstNode declaration) {
        if (!checker.isLocal(declaration)) {
            return null;
        }
        if (!checker.inFile(declaration) && checker.pass.session != null) {
            Type frozen = checker.pass.session.declarationTypes.get(declaration);
            if (frozen != null) {
                return frozen;
            }
        }
        if (declaration instanceof AstExpr.Def def && def.typeAnnotation() != null) {
            LoweringTargets.DefKind kind = checker.pass.analysis.lowering().defTarget(def).kind();
            Capability.Position pos =
                    (kind == LoweringTargets.DefKind.MEMBER
                                    || kind == LoweringTargets.DefKind.STATIC
                                    || def.isExport())
                            ? ScopeAnalysis.fieldPosition(
                                    def, kind != LoweringTargets.DefKind.MEMBER)
                            : Capability.Position.ANNOTATED_LOCAL;
            Type declared = qualAnnotation(def.typeAnnotation(), checker.scopeOf(def), pos).type();
            if (!def.typeParams().isEmpty() && declared instanceof FunctionType fn) {
                if (!fn.typeParameters().isEmpty()) {
                    checker.warn(
                            "Type parameters declared twice: " + def.name(), def.typeAnnotation());
                    return Type.ERROR;
                }
                return new FunctionType(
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
            if (declaration instanceof AstExpr.ClassParam cp) {
                storedParam =
                        cp.hasBinding()
                                || (checker.parent(cp) instanceof AstExpr.ClassDef cls
                                        && cls.isRecord());
            }
            Capability.Position pos =
                    storedParam
                            ? ScopeAnalysis.fieldPosition(declaration, false)
                            : Capability.Position.PARAM;
            return qualAnnotation(
                            ScopeAnalysis.paramType(declaration), checker.scopeOf(declaration), pos)
                    .type();
        }
        return null;
    }

    private List<TypeVar> typeVarsFor(
            AstNode owner, String label, List<AstType.TypeParam> tpList, ScopeNode scope) {
        if (owner == null || tpList == null || tpList.isEmpty()) {
            return List.of();
        }
        List<TypeVar> vars =
                ownerTypeVars.computeIfAbsent(
                        owner,
                        k ->
                                TensorTypeAnnotations.buildTypeVars(
                                        ownerSymbolIds.computeIfAbsent(
                                                k, ignored -> new SymbolId(label)),
                                        tpList));
        if (boundsResolved.add(owner)) {
            List<TensorShape.DimConstraint> cs =
                    TensorTypeAnnotations.resolveBoundsAndConstraints(this, tpList, vars, scope);
            if (!cs.isEmpty()) {
                ownerDimConstraints.put(owner, cs);
            }
        }
        return vars;
    }

    private AstExpr.Def owningDefOf(AstNode node) {
        AstNode child = node;
        while (checker.parent(child) instanceof AstExpr.Block block
                && block.expressions().size() == 1) {
            child = block;
        }
        if (checker.parent(child) instanceof AstExpr.Def def
                && ScopeAnalysis.isDefValue(def, child)) {
            return def;
        }
        return null;
    }

    List<TensorShape.DimConstraint> dimConstraintsOf(AstNode owner) {
        if (owner == null) {
            return List.of();
        }
        if (owner instanceof AstExpr.Fn lit) {
            typeVarsOf(lit);
            if (!lit.typeParams().isEmpty()) {
                return ownerDimConstraints.getOrDefault(lit, List.of());
            }
            AstExpr.Def def = owningDefOf(lit);
            return def != null ? ownerDimConstraints.getOrDefault(def, List.of()) : List.of();
        }
        return ownerDimConstraints.getOrDefault(owner, List.of());
    }

    List<TypeVar> typeVarsOf(AstExpr.Def def) {
        if (def == null || def.typeParams().isEmpty()) {
            return List.of();
        }
        return typeVarsFor(def, def.name(), def.typeParams(), checker.scopeOf(def));
    }

    List<TypeVar> typeVarsOf(AstExpr.Fn literal) {
        if (literal == null) {
            return List.of();
        }
        if (!literal.typeParams().isEmpty()) {
            return typeVarsFor(literal, "fn", literal.typeParams(), checker.scopeOf(literal));
        }
        AstExpr.Def def = owningDefOf(literal);
        if (def != null && !def.typeParams().isEmpty()) {
            return typeVarsOf(def);
        }
        return List.of();
    }

    List<TypeVar> typeVarsOf(AstType.Function fnType, ScopeNode scope) {
        if (fnType == null || fnType.typeParams().isEmpty()) {
            return List.of();
        }
        return typeVarsFor(fnType, "fn", fnType.typeParams(), scope);
    }

    List<TypeVar> typeVarsOf(TypeNode node) {
        return node != null ? typeVarsOf(node.descriptor) : List.of();
    }

    List<TypeVar> typeVarsOf(TypeDescriptor desc) {
        if (desc == null || desc.typeParameters.isEmpty()) {
            return List.of();
        }
        TypeNode node = checker.pass.typeNode(desc);
        if (node == null || !checker.isLocal(node.ctx)) {
            List<TypeVar> imported = checker.imported().typeVars(desc);
            return imported != null ? imported : List.of();
        }
        if (checker.parent(node.ctx) instanceof AstExpr.Def def
                && ScopeAnalysis.isDefValue(def, node.ctx)) {
            return typeVarsOf(def);
        }
        return List.of();
    }

    TypeVar resolveTypeVar(String name, AstNode at, ScopeNode scope) {
        if (at != null) {
            for (AstNode p = at; p != null; p = checker.parent(p)) {
                if (p instanceof AstType.Function fnType && !fnType.typeParams().isEmpty()) {
                    for (TypeVar tv : typeVarsOf(fnType, scope)) {
                        if (tv.name().equals(name)) {
                            return tv;
                        }
                    }
                } else if (p instanceof AstExpr.Fn lit && !lit.typeParams().isEmpty()) {
                    for (TypeVar tv : typeVarsOf(lit)) {
                        if (tv.name().equals(name)) {
                            return tv;
                        }
                    }
                } else if (checker.parent(p) instanceof AstExpr.Def def
                        && !def.typeParams().isEmpty()
                        && (def.typeAnnotation() == p
                                || p instanceof AstType.TypeParam
                                || (p instanceof AstExpr.TypeAlias && def.value() == p))) {
                    for (TypeVar tv : typeVarsOf(def)) {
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
                for (TypeVar tv : typeVarsOf(s.type)) {
                    if (tv.name().equals(name)) {
                        return tv;
                    }
                }
            } else if (s.kind == ScopeNode.Kind.FUNCTION && s.owner instanceof AstExpr.Fn lit) {
                for (TypeVar tv : typeVarsOf(lit)) {
                    if (tv.name().equals(name)) {
                        return tv;
                    }
                }
            }
        }
        return null;
    }

    private boolean isEnclosingTypeParam(TypeVar tv, ScopeNode scope) {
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
                return new JavaInstanceType(Comparable.class, List.of(new InstanceType(desc)));
            }
            return Type.ERROR;
        }
        AstType parentType = node.parentTypes.get(index);
        Type resolved = annotation(parentType, checker.scopeOf(parentType));
        if (index < node.parents.size()
                && node.parents.get(index) instanceof TypeNode parentNode
                && parentNode.descriptor.openCollectionSpec != null
                && resolved instanceof JavaInstanceType ji) {
            return new InstanceType(
                    parentNode.descriptor, ji.typeArguments(), ji.typeArgCapabilities());
        }
        return resolved;
    }

    Type annotation(AstType type, ScopeNode scope) {
        return annotation(type, scope, false);
    }

    Type annotation(AstType type, ScopeNode scope, boolean allowRaw) {
        if (type == null) {
            return Type.ERROR;
        }
        if (!allowRaw) {
            Type cached = annotations.get(type);
            if (cached != null) {
                return cached;
            }
        }
        // '&' binds tighter than '|': each intersection is one union arm (BIP022-D2, BIP069-D5).
        Type result =
                switch (type) {
                    case AstType.Qualified q -> annotation(q.inner(), scope, allowRaw);
                    case AstType.Union u -> {
                        List<Type> members = new ArrayList<>(u.members().size());
                        for (AstType arm : u.members()) {
                            members.add(annotation(arm, scope, allowRaw));
                        }
                        yield members.contains(Type.ERROR) ? Type.ERROR : Type.union(members);
                    }
                    case AstType.Intersection inter ->
                            resolveIntersection(inter.members(), scope, allowRaw);
                    case AstType.Paren p -> {
                        Type base = annotation(p.inner(), scope, allowRaw);
                        yield base == Type.ERROR ? Type.ERROR : applyNullMod(base, p.nullMod(), p);
                    }
                    case AstType.Simple s -> simpleAnnotation(s, scope, allowRaw);
                    case AstType.Function f ->
                            DimRefinementAlgebra.resolveFunctionType(this, f, scope);
                    case AstType.Overload o ->
                            resolveOverloadTypes(
                                    o.alternatives(), overloadTypeOwnerName(o), o, scope, allowRaw);
                    case AstType.Null ignored -> Type.NULL;
                };
        if (!allowRaw) {
            annotations.put(type, result);
        }
        return result;
    }

    /** Resolves the type of a Babble value axiom ({@code axiom name: T}). */
    Type axiomValueAnnotation(AstAxiom.AxiomType.Value avt, ScopeNode scope) {
        return annotation(avt.type(), scope, false);
    }

    /**
     * Resolves a type annotation together with its 2×3 {@link Capability} in {@code pos} ({@code
     * BIP053-D4}, {@code BIP053-D14}, {@code BIP053-D15}).
     */
    QualType qualAnnotation(AstType type, ScopeNode scope, Capability.Position pos) {
        QualKey key = new QualKey(IdentityKey.of(type), pos);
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
            AstType type, Type resolvedData, ScopeNode scope, Capability.Position pos) {
        if (type == null) {
            return ScopeAnalysis.resolveCapPrefix(null, pos);
        }
        AstType.CapPrefix outerPrefix = ScopeAnalysis.capPrefixOf(type);
        AstType body = ScopeAnalysis.stripCapPrefix(type);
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
        FlagSetTypeAnnotations.checkFlagSetCapability(this, outerPrefix, resolvedData);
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
        if (!(body instanceof AstType.Union) && !(body instanceof AstType.Intersection)) {
            // BIP053-D11: inside a generic type G of T, a bare parameter of type T (or T?)
            // with no explicit capPrefix expects cap(T) (CONST_SHARED inside G, substituted
            // to the concrete type-arg capability at call sites); explicit `borrowed T` has
            // outerPrefix != null and stays CONST_BORROWED.
            if (pos == Capability.Position.PARAM
                    && outerPrefix == null
                    && Type.withoutNull(resolvedData) instanceof TypeVar tv
                    && isEnclosingTypeParam(tv, scope)) {
                return Capability.CONST_SHARED;
            }
            return outerCap;
        }
        // Check per-arm prefixes after '|' / '&' (BIP053-D15).
        List<AstType.CapPrefix> leafCaps = new ArrayList<>();
        List<AstType> leafNodes = new ArrayList<>();
        boolean sawExplicitArm = collectCapabilityLeaves(body, outerPrefix, leafCaps, leafNodes);
        Capability agreedNonImm = null;
        for (int i = 0; i < leafNodes.size(); i++) {
            AstType.CapPrefix leafCap = leafCaps.get(i);
            AstType leafNode = leafNodes.get(i);
            Type armType = annotation(leafNode, scope, false);
            AstType.Simple armSimple = unwrapSingleSimple(leafNode);
            if (leafCap == null && aliasCapability(armSimple, scope) != null) {
                sawExplicitArm = true;
            }
            Capability armCap = resolvePrefixOrAliasCap(leafCap, armSimple, scope, pos, leafNode);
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
        return (sawExplicitArm && agreedNonImm != null) ? agreedNonImm : outerCap;
    }

    private static boolean collectCapabilityLeaves(
            AstType body,
            AstType.CapPrefix outerPrefix,
            List<AstType.CapPrefix> leafCaps,
            List<AstType> leafNodes) {
        boolean sawExplicitArm = false;
        if (body instanceof AstType.Union u) {
            for (AstType arm : u.members()) {
                AstType.CapPrefix armCap = ScopeAnalysis.capPrefixOf(arm);
                AstType armBody = ScopeAnalysis.stripCapPrefix(arm);
                if (armCap != null) {
                    sawExplicitArm = true;
                }
                AstType.CapPrefix firstCap = armCap != null ? armCap : outerPrefix;
                if (armBody instanceof AstType.Intersection inter) {
                    sawExplicitArm |=
                            collectIntersectionLeaves(
                                    inter, firstCap, outerPrefix, leafCaps, leafNodes);
                } else {
                    leafCaps.add(firstCap);
                    leafNodes.add(armBody);
                }
            }
        } else if (body instanceof AstType.Intersection inter) {
            sawExplicitArm =
                    collectIntersectionLeaves(inter, outerPrefix, outerPrefix, leafCaps, leafNodes);
        }
        return sawExplicitArm;
    }

    private static boolean collectIntersectionLeaves(
            AstType.Intersection inter,
            AstType.CapPrefix firstCap,
            AstType.CapPrefix fallbackCap,
            List<AstType.CapPrefix> leafCaps,
            List<AstType> leafNodes) {
        boolean sawExplicit = false;
        List<AstType> parts = inter.members();
        for (int j = 0; j < parts.size(); j++) {
            AstType part = parts.get(j);
            AstType.CapPrefix partCap = ScopeAnalysis.capPrefixOf(part);
            AstType partBody = ScopeAnalysis.stripCapPrefix(part);
            if (partCap != null) {
                sawExplicit = true;
                leafCaps.add(partCap);
            } else {
                leafCaps.add(j == 0 ? firstCap : fallbackCap);
            }
            leafNodes.add(partBody);
        }
        return sawExplicit;
    }

    private boolean isRestParameterType(AstType type) {
        AstNode p = checker.parent(type);
        return (p instanceof AstExpr.Param fp && fp.restKind() != AstType.RestKind.NONE)
                || (p instanceof AstType.FnTypeParam ftp
                        && ftp.restKind() != AstType.RestKind.NONE);
    }

    private static boolean isBuiltinScalarOrNull(Type type) {
        if (type == null || type == Type.ERROR) {
            return false;
        }
        Type u = Type.withoutNull(type);
        return u == Type.NULL || Type.isCoreScalar(u);
    }

    Capability resolveCapOrReport(AstType.CapPrefix prefix, Capability.Position pos, AstNode at) {
        Capability cap = ScopeAnalysis.resolveCapPrefix(prefix, pos);
        if (cap == null) {
            String msg =
                    prefix != null && prefix.isBorrowed()
                            ? "Stored position cannot be borrowed: " + sourceText(at)
                            : (pos == Capability.Position.PRIVATE_FIELD
                                            ? "Conflicting capability modifiers: "
                                            : "Stored position cannot be unique: ")
                                    + sourceText(at);
            checker.warn(msg, at);
            return Capability.CONST_SHARED;
        }
        return cap;
    }

    void rejectBorrowedStoredTypeArgs(AstNode atFallback, Type data) {
        if (data == null || data == Type.ERROR) {
            return;
        }
        AstType.Simple simple = atFallback instanceof AstType tc ? singleSimpleType(tc) : null;
        switch (data) {
            case Type.Array a ->
                    checkStoredArg(simple, 0, atFallback, a.element(), a.elementCapability());
            case TupleType tup ->
                    TupleTypeAnnotations.rejectBorrowedStoredTuple(this, simple, atFallback, tup);
            case JavaInstanceType ji ->
                    checkStoredArgs(
                            simple, atFallback, ji.typeArguments(), ji.typeArgCapabilities());
            case InstanceType inst ->
                    checkStoredArgs(
                            simple, atFallback, inst.typeArguments(), inst.typeArgCapabilities());
            case Type.Union u -> {
                for (Type m : u.members()) {
                    rejectBorrowedStoredTypeArgs(atFallback, m);
                }
            }
            case IntersectionType inter -> {
                for (Type m : inter.members()) {
                    rejectBorrowedStoredTypeArgs(atFallback, m);
                }
            }
            default -> {}
        }
    }

    private void checkStoredArgs(
            AstType.Simple simple, AstNode atFallback, List<Type> args, List<Capability> caps) {
        for (int i = 0; i < caps.size(); i++) {
            Type arg = i < args.size() ? args.get(i) : null;
            checkStoredArg(simple, i, atFallback, arg, caps.get(i));
        }
    }

    private void checkStoredArg(
            AstType.Simple simple, int index, AstNode atFallback, Type arg, Capability cap) {
        AstNode at =
                simple != null && simple.typeArgs() != null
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
    private Type applyBorrowedViewArgDefaults(AstType type, Type data, ScopeNode scope) {
        if (data instanceof Type.Union u) {
            AstType.Simple unwrappedSingle = singleSimpleType(type);
            List<Type> updated = new ArrayList<>(u.members().size());
            boolean changed = false;
            for (Type m : u.members()) {
                AstType.Simple armSimple =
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
        AstType.Simple simple = singleSimpleType(type);
        return simple != null ? applyBorrowedViewSimple(simple, data, scope) : data;
    }

    private Type applyBorrowedViewSimple(AstType.Simple simple, Type data, ScopeNode scope) {
        if (simple == null || simple.typeArgs() == null) {
            return data;
        }
        if (data instanceof Type.Array || data instanceof Type.Slice) {
            AstType.CapPrefix argCap = simpleTypeArgCapPrefix(simple, 0);
            AstNode argNode = simpleTypeArgNode(simple, 0);
            Type elem = data instanceof Type.Array a ? a.element() : ((Type.Slice) data).element();
            rejectBorrowedStoredTypeArgs(argNode, elem);
            Capability argAliasCap =
                    argCap == null ? aliasCapability(simpleTypeArgSimple(simple, 0), scope) : null;
            boolean bareOrBorrowed =
                    (argCap == null
                                    && (argAliasCap == null
                                            || argAliasCap == Capability.CONST_BORROWED))
                            || (argCap != null && argCap.isBorrowed() && !argCap.isMut());
            if (bareOrBorrowed && !checker.isDeeplyImmutable(elem)) {
                return data instanceof Type.Array a
                        ? a.withCapability(Capability.CONST_BORROWED)
                        : ((Type.Slice) data).withCapability(Capability.CONST_BORROWED);
            }
            return data;
        }
        if (data instanceof TupleType tup) {
            return TupleTypeAnnotations.applyBorrowedViewTuple(this, simple, tup, scope);
        }
        if (data instanceof JavaInstanceType ji && !ji.typeArguments().isEmpty()) {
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
        if (data instanceof InstanceType inst && !inst.typeArguments().isEmpty()) {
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
            AstType.Simple simple,
            ScopeNode scope,
            List<Type> args,
            List<Capability> updatedCaps,
            java.util.function.IntPredicate isCovariant) {
        boolean changed = false;
        for (int i = 0; i < args.size(); i++) {
            AstType.CapPrefix argCap = simpleTypeArgCapPrefix(simple, i);
            AstNode argNode = simpleTypeArgNode(simple, i);
            Type argType = args.get(i);
            rejectBorrowedStoredTypeArgs(argNode, argType);
            boolean covariant = isCovariant.test(i);
            Capability argAliasCap =
                    argCap == null ? aliasCapability(simpleTypeArgSimple(simple, i), scope) : null;
            boolean explicitBorrowed =
                    (argCap != null && argCap.isBorrowed())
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

    private AstType.Simple findMatchingSimpleType(AstType type, Type target, ScopeNode scope) {
        if (type == null || target == Type.NULL) {
            return null;
        }
        AstType body = ScopeAnalysis.stripCapPrefix(type);
        if (!(body instanceof AstType.Union) && !(body instanceof AstType.Intersection)) {
            return null;
        }
        List<AstType.CapPrefix> caps = new ArrayList<>();
        List<AstType> leaves = new ArrayList<>();
        collectCapabilityLeaves(body, null, caps, leaves);
        for (AstType part : leaves) {
            AstType.Simple s = unwrapSingleSimple(part);
            if (s != null && Type.withoutNull(annotation(part, scope, false)).equals(target)) {
                return s;
            }
        }
        return null;
    }

    static AstType.Simple singleSimpleType(AstType type) {
        return unwrapSingleSimple(ScopeAnalysis.stripCapPrefix(type));
    }

    private static AstType.Simple unwrapSingleSimple(AstType type) {
        if (type instanceof AstType.Simple s) {
            return s;
        }
        if (type instanceof AstType.Paren p && !(p.inner() instanceof AstType.Qualified)) {
            return unwrapSingleSimple(p.inner());
        }
        return null;
    }

    static AstType.CapPrefix simpleTypeArgCapPrefix(AstType.Simple simple, int index) {
        AstType.TypeArgs ta = simple.typeArgs();
        if (ta == null || index < 0 || index >= ta.args().size()) {
            return null;
        }
        AstType tc = ScopeAnalysis.typeArgType(ta.args().get(index));
        return ScopeAnalysis.capPrefixOf(tc);
    }

    private List<Capability> resolveStoredTypeArgCaps(
            AstType.Simple simple, List<Type> args, ScopeNode scope) {
        return TupleTypeAnnotations.resolveStoredTypeArgCaps(this, simple, args, scope);
    }

    /** One operand of a union: the intersection of several types ({@code BIP022-D1}). */
    private Type resolveIntersection(List<AstType> group, ScopeNode scope, boolean allowRaw) {
        List<Type> operands = new ArrayList<>(group.size());
        for (AstType part : group) {
            Type operand = annotation(part, scope, allowRaw);
            if (operand == Type.ERROR) {
                return Type.ERROR;
            }
            operands.add(operand);
        }
        if (operands.size() == 1) {
            return operands.getFirst();
        }
        String text = intersectionText(group);
        for (int i = 0; i < operands.size(); i++) {
            Type operand = operands.get(i);
            if (Type.containsNull(operand)) {
                checker.warn(
                        "Nullable inside an intersection: "
                                + AstText.compact(ScopeAnalysis.stripCapPrefix(group.get(i)))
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
            if (operand instanceof JavaInstanceType java && java.type() == Object.class) {
                operands.set(i, Type.ANY);
            }
        }
        return Type.intersection(operands);
    }

    private static String intersectionText(List<AstType> group) {
        StringBuilder text = new StringBuilder();
        for (AstType part : group) {
            if (!text.isEmpty()) {
                text.append(" & ");
            }
            text.append(AstText.compact(ScopeAnalysis.stripCapPrefix(part)).replace("?", ""));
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
        if (type instanceof InstanceType instance) {
            return instance.descriptor().isInterface();
        }
        if (type instanceof JavaInstanceType java) {
            return java.type().isInterface() || java.type() == Object.class;
        }
        if (type instanceof IntersectionType) {
            return true;
        }
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(TypeAnnotations::isIntersectable);
        }
        return false;
    }

    private Type applyNullMod(Type base, AstType.NullMod nullMod, AstNode at) {
        if (base == Type.ERROR || nullMod == null || nullMod == AstType.NullMod.NONE) {
            return base;
        }
        if (nullMod == AstType.NullMod.NULLABLE) {
            return Type.nullable(base);
        }
        Type nonNull = Type.withoutNull(base);
        if (nonNull == Type.NOTHING && base != Type.NOTHING) {
            checker.warn("Cannot make null non-nullable: null", at);
            return Type.ERROR;
        }
        return nonNull;
    }

    private Type resolveOverloadTypes(
            List<AstType> typeList, String setName, AstNode at, ScopeNode scope, boolean allowRaw) {
        List<FunctionType> alts = new ArrayList<>();
        boolean failed = false;
        for (AstType operand : typeList) {
            Type t = annotation(operand, scope, allowRaw);
            if (t == Type.ERROR) {
                failed = true;
            } else if (t instanceof FunctionType fn) {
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

    Type simpleAnnotation(AstType.Simple simple, ScopeNode scope, boolean allowRaw) {
        Type result = simpleType(simple, scope, allowRaw);
        if (result == null) {
            checker.warn("Unknown type: " + simple.name(), simple);
            return Type.ERROR;
        }
        if (result == Type.ERROR) {
            return Type.ERROR;
        }
        return applyNullMod(result, simple.nullMod(), simple);
    }

    /**
     * The names of a {@code calling} clause that aren't parameters of its own function but of an
     * enclosing function literal or function type, mapped to that parameter ({@link AstExpr.Param}
     * or {@link AstType.FnTypeParam}, {@code BIP017-D5}).
     */
    Map<String, AstNode> resolveCapturedCallings(
            AstExpr.EffectPrefix prefix, List<CallableParam> ownParams) {
        return resolveCapturedCallings(checker.pass.analysis, prefix, ownParams);
    }

    static Map<String, AstNode> resolveCapturedCallings(
            ScopeAnalysis analysis, AstExpr.EffectPrefix prefix, List<CallableParam> ownParams) {
        if (prefix == null || prefix.callingClause() == null) {
            return Map.of();
        }
        Map<String, AstNode> captured = new TreeMap<>();
        for (AstExpr.WordToken id : prefix.callingClause().names()) {
            String name = id.text();
            if (ownParams.stream().anyMatch(p -> name.equals(p.name()))) {
                continue;
            }
            AstNode param = enclosingParameter(analysis, prefix, name);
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
    static AstNode enclosingParameter(
            ScopeAnalysis analysis, AstExpr.EffectPrefix prefix, String name) {
        AstNode child = prefix;
        AstNode parent = analysis.parent(prefix);
        while (parent != null) {
            if (parent instanceof AstExpr.Fn enclosing && child != enclosing.effects()) {
                if (child instanceof AstExpr.Param) {
                    return null;
                }
                for (AstExpr.Param param : enclosing.params()) {
                    if (name.equals(param.name())) {
                        return param;
                    }
                }
            }
            if (parent instanceof AstType.Function enclosing && child != enclosing.effects()) {
                if (child == enclosing.params()) {
                    return null;
                }
                for (AstType.FnTypeParam param : enclosing.params().params()) {
                    if (param.name() != null && name.equals(param.name())) {
                        return param;
                    }
                }
            }
            child = parent;
            parent = analysis.parent(parent);
        }
        return null;
    }

    /**
     * Resolves {@code calling f} / {@code calling (f, g)} parameter names to 0-based parameter
     * indices ({@code BIP017}).
     */
    static Set<Integer> resolveForwardedParams(
            AstExpr.EffectPrefix prefix, List<CallableParam> params) {
        if (prefix == null || prefix.callingClause() == null) {
            return Set.of();
        }
        Set<Integer> indices = new LinkedHashSet<>();
        for (AstExpr.WordToken id : prefix.callingClause().names()) {
            String name = id.text();
            for (int i = 0; i < params.size(); i++) {
                if (name.equals(params.get(i).name())) {
                    indices.add(i);
                    break;
                }
            }
        }
        return indices.isEmpty() ? Set.of() : Set.copyOf(indices);
    }

    /**
     * Resolves {@code typeArguments} ({@code T} or {@code (T1, T2)}) in {@code expr of
     * typeArguments}.
     */
    List<Type> resolveTypeArguments(AstType.TypeArgs ta, ScopeNode scope) {
        return TupleTypeAnnotations.resolveTypeArguments(this, ta, scope);
    }

    List<Capability> resolveTypeArgumentCapabilities(AstType.TypeArgs ta, ScopeNode scope) {
        return TupleTypeAnnotations.resolveTypeArgumentCapabilities(this, ta, scope);
    }

    /** AST node for the i-th type argument in {@code typeArguments} (for error locations). */
    static AstNode typeArgumentNode(AstType.TypeArgs ta, int index) {
        if (ta == null || index < 0 || index >= ta.args().size()) {
            return ta;
        }
        AstType.TypeArg arg = ta.args().get(index);
        if (!ta.parenthesized()) {
            if (arg instanceof AstType.TypeArg.DimExprArg) {
                return ta;
            }
            AstType tc = ScopeAnalysis.typeArgType(arg);
            return tc != null ? ScopeAnalysis.stripCapPrefix(tc) : arg;
        }
        AstType tc = ScopeAnalysis.typeArgType(arg);
        return tc != null ? tc : arg;
    }

    private static int simpleTypeArgCount(AstType.Simple simple) {
        return simple.typeArgs() == null ? 0 : simple.typeArgs().args().size();
    }

    static AstNode simpleTypeArgNode(AstType.Simple simple, int index) {
        return typeArgumentNode(simple.typeArgs(), index);
    }

    private AstNode climbSingleTypeParent(AstNode node) {
        AstNode p = checker.parent(node);
        while (p instanceof AstType.Qualified) {
            p = checker.parent(p);
        }
        return p;
    }

    boolean isDirectInterfaceMethodType(AstType.Function fn, ScopeNode scope) {
        if (scope == null || scope.kind != ScopeNode.Kind.INTERFACE_BODY) {
            return false;
        }
        AstNode p = climbSingleTypeParent(fn);
        if (p instanceof AstType.Overload ov) {
            p = climbSingleTypeParent(ov);
        }
        return p instanceof AstExpr.Def def && def.value() == null;
    }

    private String overloadTypeOwnerName(AstType.Overload overload) {
        AstNode p = climbSingleTypeParent(overload);
        if (p instanceof AstExpr.Def def) {
            return def.name();
        }
        if (p instanceof AstExpr.Param fp) {
            return fp.name();
        }
        if (p instanceof AstExpr.ClassParam cp) {
            return cp.name();
        }
        if (p instanceof AstType.FnTypeParam ftp && ftp.name() != null) {
            return ftp.name();
        }
        return "overload";
    }

    List<CallableParam> functionTypeParameters(AstType.FnTypeParams declaration, ScopeNode scope) {
        List<CallableParam> result = new ArrayList<>();
        int kwStart = ScopeAnalysis.keywordOnlyStart(declaration);
        int index = 0;
        List<AstType.FnTypeParam> params = declaration.params();
        for (AstType.FnTypeParam parameter : params) {
            QualType qt = qualAnnotation(parameter.type(), scope, Capability.Position.PARAM);
            Type type = qt.type();
            boolean packRest =
                    TupleTypeAnnotations.isPackRestParam(
                            this,
                            type,
                            parameter.restKind(),
                            index == params.size() - 1,
                            parameter);
            boolean rest = parameter.restKind() != AstType.RestKind.NONE && !packRest;
            if (rest && ScopeAnalysis.isParamRestNullable(parameter) && type != Type.ERROR) {
                type = Type.nullable(type);
            }
            if (checker.effectModifiers != null) {
                checker.effectModifiers.parseParamMods(parameter, checker.checkingEffects);
            }
            String name = parameter.name() != null ? parameter.name() : "p" + index;
            if (parameter.name() != null) {
                checker.pathDims.bindDepFnParam(index, name, type, parameter);
            }
            boolean optional = parameter.optional();
            boolean keywordOnly = index >= kwStart;
            result.add(
                    new CallableParam(
                            name, type, optional, keywordOnly, rest, packRest, qt.capability()));
            index++;
        }
        return result;
    }

    /**
     * T1: the built-in names, generic type parameters, a class or interface literal bound to a def
     * (possibly reached through packages or modules), or a Java class. Null when unknown.
     */
    private Type simpleType(AstType.Simple type, ScopeNode scope, boolean allowRaw) {
        List<String> path = type.path();
        boolean isCoreType = ScopeAnalysis.isCoreTypeKeyword(type);
        if (!isCoreType && path.size() == 1) {
            TypeVar tv = resolveTypeVar(path.getFirst(), type, scope);
            if (tv != null) {
                if (type.typeArgs() != null) {
                    checker.warn(
                            "Wrong number of type arguments: expected 0, got "
                                    + simpleTypeArgCount(type),
                            type);
                    return Type.ERROR;
                }
                if (tv.isVariadic() && !TupleTypeAnnotations.isPackExpansionPosition(this, type)) {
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
        Object resolved = isCoreType ? null : TypeChecker.resolveName(null, path.getFirst(), scope);
        if (path.size() == 1 && resolved == null) {
            Type special =
                    switch (path.getFirst()) {
                        case "array" -> instantiateArrayOrSliceType(type, scope, false);
                        case "slice" -> instantiateArrayOrSliceType(type, scope, true);
                        case "flagset" ->
                                FlagSetTypeAnnotations.instantiateFlagSetType(this, type, scope);
                        case "tuple" ->
                                TupleTypeAnnotations.instantiateTupleType(
                                        this, type, scope, allowRaw);
                        case "tensor" ->
                                TensorTypeAnnotations.instantiateTensorType(this, type, scope);
                        case "dim" -> TensorTypeAnnotations.resolveDimTypeSynonym(this, type);
                        default -> null;
                    };
            if (special != null) return special;
            Class<?> coreCollection =
                    switch (path.getFirst()) {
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
            Class<?> preludeJava = BlockScopes.preludeProtocolClass(path.getFirst());
            if (preludeJava != null) {
                return instantiateJavaType(preludeJava, type, scope, allowRaw);
            }
            if (checker.pass.preludeAtoms != null
                    && BlockScopes.isPreludeAtomType(path.getFirst())
                    && checker.pass.preludeAtoms.summary() != null) {
                Type exported = checker.pass.preludeAtoms.summary().exportType(path.getFirst());
                if (exported instanceof Type.ClassValue cv) {
                    return instantiateBabbleType(cv.descriptor(), type, scope, allowRaw);
                }
                if (exported instanceof InstanceType inst) {
                    return instantiateBabbleType(inst.descriptor(), type, scope, allowRaw);
                }
                if (exported instanceof Type.TypeAlias alias) {
                    return instantiateAlias(alias, type, scope, allowRaw);
                }
            }
            Type builtin =
                    switch (path.getFirst()) {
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
                                new JavaInstanceType(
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
            if (type.typeArgs() != null) {
                checker.warn(
                        "Wrong number of type arguments: expected 0, got "
                                + simpleTypeArgCount(type),
                        type);
                return Type.ERROR;
            }
            if (type.bounds() != null) {
                return ScalarBoundParser.parseType(builtin, type.bounds(), type, checker::warn);
            }
            return builtin;
        }
        if (resolved instanceof AstExpr.Def def) {
            markReferencedTypeDef(type, def);
            if (path.size() == 1 && def.value() instanceof AstExpr.TypeAlias) {
                Type alias = aliasOf(def);
                return alias instanceof Type.TypeAlias typeAlias
                        ? instantiateAlias(typeAlias, type, scope, allowRaw)
                        : alias;
            }
            if (path.size() == 1) {
                if (!checker.isReassigned(def)) {
                    TypeNode node = classNode(def.value(), checker.scopeOf(def), 0);
                    if (node != null) {
                        return instantiateBabbleType(node.descriptor, type, scope, allowRaw);
                    }
                }
            } else {
                String imported = importedPackage(def.value());
                if (imported != null) {
                    Class<?> java =
                            JavaTypeBridge.loadClass(
                                    imported + "." + String.join(".", path.subList(1, path.size())),
                                    checker.pass.hostEffects.classLoader());
                    return java != null ? instantiateJavaType(java, type, scope, allowRaw) : null;
                }
            }
            if (fromModule(def.value(), checker.scopeOf(def), 0)) {
                Type through = typeThroughModule(checker.typeOfDeclaration(def), path, type);
                if (through == null || through == Type.ERROR) {
                    return through;
                }
                if (through instanceof InstanceType inst) {
                    return instantiateBabbleType(inst.descriptor(), type, scope, allowRaw);
                }
                if (through instanceof Type.TypeAlias alias) {
                    return instantiateAlias(alias, type, scope, allowRaw);
                }
                return null;
            }
            return null;
        }
        if (resolved == null
                && (path.getFirst().equals("java") || path.getFirst().equals("javax"))) {
            Class<?> java =
                    JavaTypeBridge.loadClass(
                            String.join(".", path), checker.pass.hostEffects.classLoader());
            return java != null ? instantiateJavaType(java, type, scope, allowRaw) : null;
        }
        return null;
    }

    private List<Type> resolveTypeArguments(AstType.Simple type, ScopeNode scope) {
        if (type.typeArgs() == null) {
            return null;
        }
        List<Type> args = resolveTypeArguments(type.typeArgs(), scope);
        return args.contains(Type.ERROR) ? null : new ArrayList<>(args);
    }

    /** Human-readable surface text of an AST node for diagnostics (preserves canonical spacing). */
    static String sourceText(AstNode node) {
        return ScalarBoundParser.formatSourceText(node);
    }

    private Type instantiateArrayOrSliceType(
            AstType.Simple simple, ScopeNode scope, boolean isSlice) {
        if (simple.typeArgs() == null || simple.typeArgs().args().isEmpty()) {
            checker.warn("Missing type arguments: " + sourceText(simple), simple);
            return Type.ERROR;
        }
        List<AstType.TypeArg> rawArgs = simple.typeArgs().args();
        if (rawArgs.size() >= 2) {
            AstType.TypeArg first = rawArgs.getFirst();
            Type elem = TupleTypeAnnotations.resolveTypeArg(this, first, scope);
            if (elem == Type.ERROR) {
                return Type.ERROR;
            }
            Capability cap = TupleTypeAnnotations.resolveTypeArgCapability(this, first, scope);
            if (!isSlice) {
                SliceTypeAnnotations.checkStoredTypeArg(this, elem, simple);
            }
            var shape =
                    TensorTypeAnnotations.parseShapeArgs(
                            this, rawArgs.subList(1, rawArgs.size()), scope, simple);
            if (shape == null) {
                return Type.ERROR;
            }
            return isSlice ? new Type.Slice(elem, shape, cap) : new Type.Array(elem, shape, cap);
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
            SliceTypeAnnotations.checkStoredTypeArg(this, args.getFirst(), simple);
        }
        return isSlice
                ? new Type.Slice(args.getFirst(), caps.getFirst())
                : new Type.Array(args.getFirst(), caps.getFirst());
    }

    private Type.TypeAlias resolveTypeAlias(AstType.Simple simple, ScopeNode scope) {
        if (simple == null || ScopeAnalysis.isCoreTypeKeyword(simple)) {
            return null;
        }
        List<String> path = simple.path();
        Object resolved = TypeChecker.resolveName(null, path.getFirst(), scope);
        Type t = null;
        if (resolved == null
                && path.size() == 1
                && checker.pass.preludeAtoms != null
                && BlockScopes.isPreludeAtomType(path.getFirst())
                && checker.pass.preludeAtoms.summary() != null) {
            t = checker.pass.preludeAtoms.summary().exportType(path.getFirst());
        } else if (resolved instanceof AstExpr.Def def) {
            markReferencedTypeDef(simple, def);
            if (path.size() == 1 && def.value() instanceof AstExpr.TypeAlias) {
                t = aliasOf(def);
            } else if (fromModule(def.value(), checker.scopeOf(def), 0)) {
                t = typeThroughModule(checker.typeOfDeclaration(def), path, simple);
            }
        }
        return t instanceof Type.TypeAlias ta ? ta : null;
    }

    boolean resolvesToArrayAlias(AstType.Simple simple, ScopeNode scope) {
        Type.TypeAlias ta = resolveTypeAlias(simple, scope);
        return ta != null && Type.withoutNull(ta.aliased()) instanceof Type.Array;
    }

    Capability aliasCapability(AstType.Simple simple, ScopeNode scope) {
        Type.TypeAlias ta = resolveTypeAlias(simple, scope);
        return ta != null ? ta.capability() : null;
    }

    Capability aliasCapability(AstType type, ScopeNode scope) {
        return aliasCapability(singleSimpleType(type), scope);
    }

    boolean resolvesToCapabilityAlias(AstType.Simple simple, ScopeNode scope) {
        return aliasCapability(simple, scope) != null;
    }

    Capability resolvePrefixOrAliasCap(
            AstType.CapPrefix prefix,
            AstType.Simple simple,
            ScopeNode scope,
            Capability.Position pos,
            AstNode at) {
        Capability aliasCap = prefix == null ? aliasCapability(simple, scope) : null;
        if (aliasCap == null) {
            return resolveCapOrReport(prefix, pos, at);
        }
        if (pos != Capability.Position.STORED && pos != Capability.Position.PRIVATE_FIELD) {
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

    static AstType.Simple simpleTypeArgSimple(AstType.Simple simple, int index) {
        return extractSimpleType(simpleTypeArgNode(simple, index));
    }

    static AstType.Simple extractSimpleType(AstNode node) {
        return node instanceof AstType tc ? singleSimpleType(tc) : null;
    }

    /**
     * Resolves and validates arity of explicit {@code of ...} type arguments. Returns {@code null}
     * on diagnostic failure (caller returns {@link Type#ERROR}).
     */
    private List<Type> resolveValidatedTypeArguments(
            AstType.Simple simple, ScopeNode scope, int expected, boolean forbidParameterized) {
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
            TypeDescriptor node, AstType.Simple simple, ScopeNode scope, boolean allowRaw) {
        if (simple.typeArgs() != null) {
            Type refined =
                    DimRefinementAlgebra.instantiateWithRefinements(
                            this, node, simple, scope, allowRaw);
            if (refined != null) {
                return refined;
            }
        }
        int expected = node.typeParameters.size();
        if (simple.typeArgs() == null) {
            if (expected == 0) {
                return new InstanceType(node);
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
        return new InstanceType(node, args, caps);
    }

    /** Verifies every upper bound and pack constraint on {@code vars} against {@code args}. */
    private boolean checkTypeParamBounds(
            List<TypeVar> vars, List<Type> args, AstType.Simple simple) {
        return TupleTypeAnnotations.checkTypeParamBounds(this, vars, args, simple);
    }

    /**
     * Checks {@code BIP020-D13} (§2.6) on a generic Babble class or interface instantiation:
     * rejects primitive scalar type arguments when a class/interface type parameter becomes a
     * primitive array element in constructor parameters, members, or parent interfaces.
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
            List<TypeVar> vars = typeVarsOf(desc);
            if (vars.size() != args.size()) {
                return null;
            }
            Map<TypeVar, Type> env = new HashMap<>(vars.size());
            for (int i = 0; i < vars.size(); i++) {
                env.put(vars.get(i), args.get(i));
            }
            TypeNode node = checker.pass.typeNode(desc);
            if (!desc.isInterface()) {
                if (node == null || !checker.isLocal(node.ctx)) {
                    List<CallableParam> importedCtor = checker.imported().constructorParams(desc);
                    if (importedCtor != null) {
                        for (CallableParam p : importedCtor) {
                            TypeAlgebra.BadArraySubstitution bad =
                                    checker.algebra.findPrimitiveArraySubstitution(p.type(), env);
                            if (bad != null) {
                                return toBadArg(vars, bad);
                            }
                        }
                    }
                } else if (node.ctx instanceof AstExpr.ClassDef cls) {
                    ScopeNode clsScope = checker.scopeOf(cls);
                    for (AstExpr.ClassParam p : cls.params()) {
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
                    for (TypeNode.Constructor ctor : node.constructors) {
                        if (!ctor.isPrimary
                                && ctor.initBlock != null
                                && ctor.initBlock.hasParams()) {
                            ScopeNode initScope = checker.scopeOf(ctor.initBlock);
                            for (AstExpr.Param p : ctor.initBlock.params()) {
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
                if (pt instanceof InstanceType parentInst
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
                } else if (pt instanceof JavaInstanceType javaParent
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
            List<CallableParam> params = new ArrayList<>();
            for (AstExpr.Param fp : member.function.params()) {
                Type pt =
                        fp.type() != null
                                ? annotation(fp.type(), fnScope)
                                : checker.slots.inferredType(SlotInference.PARAMS, fp);
                if (pt != null) {
                    params.add(new CallableParam(fp.name(), pt, fp.defaultValue() != null));
                }
            }
            Type ret =
                    member.function.returnType() != null
                            ? annotation(member.function.returnType(), fnScope)
                            : Type.NULLABLE_ANY;
            return new FunctionType(params, ret);
        }
        return checker.slots.inferredType(SlotInference.MEMBERS, member.declaration);
    }

    private static JavaTypeBridge.BadJavaArrayTypeArg toBadArg(
            List<TypeVar> vars, TypeAlgebra.BadArraySubstitution bad) {
        int idx = bad.cause() != null ? vars.indexOf(bad.cause()) : 0;
        return new JavaTypeBridge.BadJavaArrayTypeArg(Math.max(0, idx), bad.message());
    }

    private Type instantiateJavaType(
            Class<?> java, AstType.Simple simple, ScopeNode scope, boolean allowRaw) {
        int expected = JavaTypeBridge.typeParameterCount(java);
        if (simple.typeArgs() == null) {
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
        return new JavaInstanceType(java, args, caps);
    }

    static InstanceType rawInstance(TypeDescriptor node) {
        if (node.typeParameters.isEmpty()) {
            return new InstanceType(node);
        }
        return new InstanceType(
                node, Collections.nCopies(node.typeParameters.size(), Type.NULLABLE_ANY));
    }

    /**
     * Whether a value is {@code import("file.ba")}, or selected from a def of such a value: {@code
     * def shapes = import("shapes.ba"); def Circle = shapes.Circle}.
     */
    private boolean fromModule(AstExpr value, ScopeNode scope, int depth) {
        if (value == null || depth > 16) {
            return false;
        }
        if (value instanceof AstExpr.Call call) {
            return call.callee() instanceof AstExpr.Ident id
                    && "import".equals(id.name())
                    && call.args().size() == 1
                    && call.args().getFirst().value() instanceof AstExpr.StringLit str
                    && org.babblelang.runtime.jvm.Module.isBabbleModulePath(str.value());
        }
        if (value instanceof AstExpr.Select sel) {
            return fromModule(sel.target(), scope, depth + 1);
        }
        if (value instanceof AstExpr.Ident id) {
            return TypeChecker.resolveName(null, id.name(), scope) instanceof AstExpr.Def def
                    && fromModule(def.value(), checker.scopeOf(def), depth + 1);
        }
        return false;
    }

    /**
     * A type named through a module: {@code shapes.Circle}, {@code lib.geo.Point}, or {@code
     * Circle} after {@code def Circle = shapes.Circle}. The class or interface the path ends on, as
     * its own file types it; error when a file on the way can't be typed (a cycle); null when the
     * path names no class or interface.
     */
    private Type typeThroughModule(Type type, List<String> path, AstNode at) {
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
        return type instanceof Type.ClassValue value ? new InstanceType(value.descriptor()) : null;
    }

    private final Map<AstExpr.Def, Type> aliases = new IdentityHashMap<>();
    private final Set<AstExpr.Def> resolvingAliases =
            Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * What {@code def name = type T} stands for ({@code BIP023}): a {@link Type.TypeAlias} of
     * {@code T}, resolved where the def is, generic over the def's type parameters; an error for an
     * alias that names itself.
     */
    Type aliasOf(AstExpr.Def def) {
        Type cached = aliases.get(def);
        if (cached != null) {
            return cached;
        }
        AstExpr.TypeAlias alias = (AstExpr.TypeAlias) def.value();
        if (!resolvingAliases.add(def)) {
            checker.warn("Recursive type alias: " + def.name(), alias.aliased());
            return Type.ERROR;
        }
        Type result;
        try {
            Type aliased = annotation(alias.aliased(), checker.scopeOf(def));
            AstType.CapPrefix cap = ScopeAnalysis.capPrefixOf(alias.aliased());
            Capability aliasCap =
                    cap != null
                            ? ScopeAnalysis.resolveCapPrefix(cap, Capability.Position.PARAM)
                            : aliasCapability(alias.aliased(), checker.scopeOf(def));
            result =
                    aliased == Type.ERROR
                            ? Type.ERROR
                            : new Type.TypeAlias(def.name(), typeVarsOf(def), aliased, aliasCap);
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
            Type.TypeAlias alias, AstType.Simple simple, ScopeNode scope, boolean allowRaw) {
        int expected = alias.typeParameters().size();
        if (simple.typeArgs() == null) {
            if (expected == 0) {
                return alias.aliased();
            }
            if (allowRaw) {
                Map<TypeVar, Type> raw = new HashMap<>();
                for (TypeVar tv : alias.typeParameters()) {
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
        Map<TypeVar, Type> bindings = new HashMap<>();
        for (int i = 0; i < expected; i++) {
            bindings.put(alias.typeParameters().get(i), args.get(i));
        }
        return checker.algebra.substitute(alias.aliased(), bindings);
    }

    private TypeNode classNode(AstExpr value, ScopeNode scope, int depth) {
        if (value == null || depth > 16) {
            return null;
        }
        if (value instanceof AstExpr.ClassDef
                || value instanceof AstExpr.InterfaceDef
                || value instanceof AstExpr.EnumDef) {
            return checker.pass.typeNodes.get(value);
        }
        if (value instanceof AstExpr.Ident id && scope != null) {
            Object resolved = TypeChecker.resolveName(null, id.name(), scope);
            if (resolved instanceof AstExpr.Def def
                    && !checker.isReassigned(def)
                    && def.value() != null) {
                return classNode(def.value(), checker.scopeOf(def), depth + 1);
            }
        }
        return null;
    }

    /** The literal argument of {@code import("…")}, or a subpackage selected from it, or null. */
    private static String importedPackage(AstExpr value) {
        if (value instanceof AstExpr.Select sel) {
            String base = importedPackage(sel.target());
            return base != null ? base + "." + sel.member() : null;
        }
        if (value instanceof AstExpr.Call call
                && call.callee() instanceof AstExpr.Ident id
                && "import".equals(id.name())
                && call.args().size() == 1
                && call.args().getFirst().value() instanceof AstExpr.StringLit str) {
            String name = str.value();
            // A file name imports a Babble module, whose members are not known statically.
            return org.babblelang.runtime.jvm.Module.isBabbleModulePath(name) ? null : name;
        }
        return null;
    }
}
