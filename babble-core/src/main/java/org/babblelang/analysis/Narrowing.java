package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstWalk;
import org.babblelang.effects.Effect;

/**
 * Flow-sensitive narrowing ({@code BIP010} §4.4): the {@link TypeEnv.Refinement} a test implies
 * when it holds and when it fails ({@code is}, {@code == null}, {@code != null}, truthiness, {@code
 * not}, {@code and}, {@code or}), which declarations can be narrowed, and the locals a loop assigns
 * (evicted before its test).
 */
final class Narrowing {
    private final TypeChecker checker;
    private final Map<AstNode, Set<AstNode>> assignedLoopLocals = new IdentityHashMap<>();

    Narrowing(TypeChecker checker) {
        this.checker = checker;
    }

    Set<AstNode> assignedLocals(AstNode ctx) {
        return assignedLoopLocals.computeIfAbsent(
                ctx,
                node -> {
                    Set<AstNode> assigned = Collections.newSetFromMap(new IdentityHashMap<>());
                    collectAssignedLocals(node, assigned);
                    return Collections.unmodifiableSet(assigned);
                });
    }

    private void collectAssignedLocals(AstNode tree, Set<AstNode> assigned) {
        if (tree instanceof AstExpr.Fn
                || tree instanceof AstExpr.ClassDef
                || tree instanceof AstExpr.InterfaceDef
                || tree instanceof AstExpr.EnumDef) {
            return;
        }
        if (tree instanceof AstExpr.Assign assign && ScopeAnalysis.assignReceiver(assign) == null) {
            ScopeNode scope = checker.occurrenceScope(assign);
            String name = ScopeAnalysis.assignName(assign);
            if (scope != null
                    && name != null
                    && TypeChecker.resolveName(assign, name, scope) instanceof AstNode decl) {
                assigned.add(decl);
            }
        }
        AstWalk.forEachChild(tree, child -> collectAssignedLocals(child, assigned));
    }

    private record LoopMutationSummary(
            Set<AstNode> assignedLocals, Set<String> mutatedFields, boolean hasMutatingCall) {}

    private final Map<AstNode, LoopMutationSummary> loopMutations = new IdentityHashMap<>();

    TypeEnv evictForLoop(TypeEnv env, AstNode ctx) {
        env = env.evictAll(assignedLocals(ctx));
        if (!env.hasVarFieldNarrowings()) {
            return env;
        }
        LoopMutationSummary summary = loopMutationSummary(ctx);
        if (summary.hasMutatingCall()) {
            return env.evictAllVarFields();
        }
        for (String f : summary.mutatedFields()) {
            env = env.evictVarField(f);
        }
        return env;
    }

    void afterCall(AstExpr.Call ctx) {
        if (!checker.walk.env.hasVarFieldNarrowings()) {
            return;
        }
        if (!isMutationFreeCallForVarFields(ctx)) {
            checker.walk.env = checker.walk.env.evictAllVarFields();
        }
    }

    private LoopMutationSummary loopMutationSummary(AstNode ctx) {
        return loopMutations.computeIfAbsent(
                ctx,
                node -> {
                    Set<String> fields = new java.util.HashSet<>();
                    boolean[] hasMutCall = {false};
                    collectLoopVarFieldMutations(node, fields, hasMutCall);
                    return new LoopMutationSummary(
                            assignedLocals(node), Set.copyOf(fields), hasMutCall[0]);
                });
    }

    private void collectLoopVarFieldMutations(
            AstNode tree, Set<String> mutatedFields, boolean[] hasMutCall) {
        if (tree instanceof AstExpr.Fn
                || tree instanceof AstExpr.ClassDef
                || tree instanceof AstExpr.InterfaceDef
                || tree instanceof AstExpr.EnumDef) {
            return;
        }
        if (tree instanceof AstExpr.Assign assign && ScopeAnalysis.assignReceiver(assign) != null) {
            String fieldName = ScopeAnalysis.assignName(assign);
            if (fieldName != null) {
                mutatedFields.add(fieldName);
            } else {
                hasMutCall[0] = true;
            }
        } else if (tree instanceof AstExpr.Call call && !isMutationFreeCallForVarFields(call)) {
            hasMutCall[0] = true;
        }
        AstWalk.forEachChild(
                tree, child -> collectLoopVarFieldMutations(child, mutatedFields, hasMutCall));
    }

    /**
     * Conservative {@code BIP032}-sound predicate: returns {@code true} only when {@code call}
     * cannot mutate any Babble {@code var} field reachable from scope ({@code BIP099-D5}).
     */
    private boolean isMutationFreeCallForVarFields(AstExpr.Call call) {
        AstExpr callee = call.callee();
        while (callee instanceof AstExpr.TypeApply ta) {
            callee = ta.target();
        }
        if (callee instanceof AstExpr.CoreScalar || callee instanceof AstExpr.CoreCollection) {
            return true;
        }
        Type calleeType = checker.walk.types.get(callee);
        if (calleeType instanceof Type.ClassValue cv && cv.descriptor().isRecord()) {
            return true;
        }
        if (calleeType instanceof Type.JavaMethod jm) {
            return isMutationFreeJavaCall(call, callee, jm);
        }
        if (!(calleeType instanceof Type.Function fn)) {
            return false;
        }
        if (!fn.effects().isHermetic() || fn.effects().has(Effect.MUT)) {
            return false;
        }
        for (Type.Parameter p : fn.parameters()) {
            if (p.mut()) {
                return false;
            }
        }
        if (callee instanceof AstExpr.Ident id) {
            ScopeNode scope = checker.occurrenceScope(id);
            Object resolved = scope != null ? TypeChecker.resolveName(id, id.name(), scope) : null;
            if (resolved instanceof AstExpr.Def def) {
                ScopeNode defScope = checker.scopeOf(def);
                return defScope != null && defScope.kind == ScopeNode.Kind.FILE;
            }
            return resolved == null; // prelude / builtin function
        }
        if (callee instanceof AstExpr.Select sel && !sel.safe()) {
            Type recvType = checker.walk.types.get(sel.target());
            if (recvType instanceof Type.Module || recvType instanceof Type.ClassValue) {
                return true;
            }
            if (recvType instanceof Type.Instance inst
                    && !inst.descriptor().isInterface()
                    && inst.descriptor().fileScope) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a Java call leaves every Babble {@code var} field alone ({@code BIP100-D2}): a
     * hermetic, non-{@code mut} method of {@code string}, a core {@code java.util} collection, or
     * {@code Map.Entry}, such as {@code ent.getKey()} or {@code s.trim()}.
     *
     * <p>Every argument must be a scalar or a {@code string}. Any other argument could carry Babble
     * code that the method calls back (a comparator, a closure, an {@code equals}).
     */
    private boolean isMutationFreeJavaCall(
            AstExpr.Call call, AstExpr callee, Type.JavaMethod method) {
        if (!(callee instanceof AstExpr.Select sel) || sel.safe()) {
            return false;
        }
        Type receiver = checker.walk.types.get(sel.target());
        boolean coreReceiver =
                receiver == Type.STRING
                        || (receiver instanceof Type.JavaInstance ji
                                && (ji.type() == Map.Entry.class
                                        || (ji.type().getName().startsWith("java.util.")
                                                && ArrayMemberTypes.collectionCopyKind(ji)
                                                        != null)));
        if (!coreReceiver) {
            return false;
        }
        for (AstExpr.CallArg arg : call.args()) {
            Type argType = checker.walk.types.get(arg.value());
            if (arg.spread()
                    || argType == null
                    || !(argType == Type.STRING || Type.isPrimitiveScalar(argType))) {
                return false;
            }
        }
        return checker.effectChecker.javaResolver.isMutationFree(
                method.owner(), method.name(), call.args().size());
    }

    Type narrowedType(AstNode declaration) {
        if (checker.isCapturedReassigned(declaration)) {
            return null;
        }
        return checker.walk.env.lookup(declaration);
    }

    /**
     * Looks up a narrowed type for an immutable {@code def} field chain {@code a.f1.f2...} ({@code
     * BIP077-D2}). Fast-returns {@code null} when the narrowing environment is empty.
     */
    Type narrowedFieldChain(AstExpr.Select selector) {
        if (checker.walk.env.isEmpty() || selector.safe()) {
            return null;
        }
        TypeEnv.PathKey key = narrowablePath(selector);
        if (key == null) {
            return null;
        }
        if (checker.isCapturedReassigned(key.root())) {
            return null;
        }
        return checker.walk.env.lookup(key);
    }

    Type preferMoreSpecific(Type a, Type b) {
        if (Type.unrefined(a) == Type.unrefined(b)
                && Type.unrefined(a) instanceof Type.Simple simpleBase) {
            org.babblelang.analysis.model.IntBounds ba = Type.effectiveIntBounds(a);
            org.babblelang.analysis.model.IntBounds bb = Type.effectiveIntBounds(b);
            if (ba != null && bb != null) {
                org.babblelang.analysis.model.IntBounds met =
                        org.babblelang.analysis.model.IntBounds.meet(ba, bb);
                if (met != null) {
                    return Type.bounded(simpleBase, met);
                }
            }
        }
        return checker.algebra.runtimeSubtype(a, b) && !checker.algebra.runtimeSubtype(b, a)
                ? a
                : b;
    }

    TypeEnv.Refinement extractRefinement(AstNode expr) {
        if (expr instanceof AstExpr.Block block && block.expressions().size() == 1) {
            return extractRefinement(block.expressions().getFirst());
        }
        if (expr instanceof AstExpr.Not notCtx) {
            return extractRefinement(notCtx.operand()).invert();
        }
        if (expr instanceof AstExpr.BoolOpExpr opCtx) {
            TypeEnv.Refinement left = extractRefinement(opCtx.left());
            TypeEnv.Refinement right = extractRefinement(opCtx.right());
            Set<AstNode> rightAssigned = assignedLocals(opCtx.right());
            if (!rightAssigned.isEmpty()) {
                left = left.without(rightAssigned);
            }
            LoopMutationSummary rightMuts = loopMutationSummary(opCtx.right());
            if (rightMuts.hasMutatingCall()) {
                left = left.withoutAllVarFields();
            } else {
                for (String f : rightMuts.mutatedFields()) {
                    left = left.withoutVarField(f);
                }
            }
            return opCtx.op() == AstExpr.BoolOp.AND
                    ? left.and(right, this::preferMoreSpecific)
                    : left.or(right, this::preferMoreSpecific);
        }
        if (expr instanceof AstExpr.Binary opCtx
                && (opCtx.op() == AstExpr.BinaryOp.EQ || opCtx.op() == AstExpr.BinaryOp.NEQ)) {
            AstExpr other = null;
            if (isNullLiteral(opCtx.right())) {
                other = opCtx.left();
            } else if (isNullLiteral(opCtx.left())) {
                other = opCtx.right();
            }
            if (other != null) {
                TypeEnv.PathKey path = narrowablePath(other);
                if (path != null) {
                    Type current = checker.synth(other);
                    if (!TypeChecker.isUnresolved(current) && Type.containsNull(current)) {
                        Type nonNull = Type.withoutNull(current);
                        Map<TypeEnv.PathKey, Type> whenNotNull =
                                nonNull != Type.NOTHING ? Map.of(path, nonNull) : Map.of();
                        TypeEnv.Refinement eqNull =
                                new TypeEnv.Refinement(Map.of(path, Type.NULL), whenNotNull);
                        return opCtx.op() == AstExpr.BinaryOp.EQ ? eqNull : eqNull.invert();
                    }
                }
            }
            TypeEnv.Refinement scalarRef =
                    StaticScalarBounds.extractComparisonRefinement(checker, opCtx);
            org.babblelang.analysis.model.TensorShape.DimExpr lDim =
                    checker.pathDims.exprToDimExpr(opCtx.left());
            org.babblelang.analysis.model.TensorShape.DimExpr rDim =
                    checker.pathDims.exprToDimExpr(opCtx.right());
            if (lDim != null && rDim != null && !lDim.hasDyn() && !rDim.hasDyn()) {
                var dc =
                        List.of(
                                new org.babblelang.analysis.model.TensorShape.DimConstraint(
                                        lDim, rDim));
                return opCtx.op() == AstExpr.BinaryOp.EQ
                        ? scalarRef.withDims(dc, List.of())
                        : scalarRef.withDims(List.of(), dc);
            }
            return scalarRef;
        }
        if (expr instanceof AstExpr.Binary opCtx) {
            return StaticScalarBounds.extractComparisonRefinement(checker, opCtx);
        }
        if (expr instanceof AstExpr.In inCtx) {
            TypeEnv.Refinement ref =
                    StaticScalarBounds.extractRangeMembershipRefinement(
                            checker, inCtx.left(), inCtx.right());
            return inCtx.negated() ? ref.invert() : ref;
        }
        if (expr instanceof AstExpr.Call callCtx
                && callCtx.callee() instanceof AstExpr.Select sel
                && !sel.safe()
                && "contains".equals(sel.member())
                && callCtx.args().size() == 1
                && !callCtx.args().getFirst().spread()) {
            return StaticScalarBounds.extractRangeMembershipRefinement(
                    checker, callCtx.args().getFirst().value(), sel.target());
        }
        if (expr instanceof AstExpr.Is isCtx) {
            TypeEnv.PathKey path = narrowablePath(isCtx.expr());
            if (path == null) {
                return TypeEnv.Refinement.EMPTY;
            }
            Type target = checker.diag.resolveIsTarget(isCtx);
            Type current = checker.synth(isCtx.expr());
            if (target == null
                    || target == Type.ERROR
                    || (!TypeChecker.isUnresolved(current)
                            && checker.algebra.runtimeSubtype(current, target))) {
                return TypeEnv.Refinement.EMPTY;
            }
            Type narrowedTrue =
                    !TypeChecker.isUnresolved(current)
                            ? checker.algebra.narrowTarget(current, target)
                            : rigidRawArguments(target);
            Type subtracted =
                    !TypeChecker.isUnresolved(current)
                            ? checker.algebra.subtractType(current, target)
                            : Type.NOTHING;
            Map<TypeEnv.PathKey, Type> whenFalse =
                    (subtracted != Type.NOTHING && !subtracted.equals(current))
                            ? Map.of(path, subtracted)
                            : Map.of();
            return new TypeEnv.Refinement(Map.of(path, narrowedTrue), whenFalse);
        }
        TypeEnv.PathKey path = narrowablePath(expr);
        if (path != null) {
            Type current = checker.synth(expr);
            if (!TypeChecker.isUnresolved(current) && Type.containsNull(current)) {
                Type nonNull = Type.withoutNull(current);
                if (nonNull != Type.NOTHING) {
                    return new TypeEnv.Refinement(Map.of(path, nonNull), Map.of());
                }
            }
        }
        return TypeEnv.Refinement.EMPTY;
    }

    private static boolean isNullLiteral(AstNode expr) {
        return unwrapExpr(expr) instanceof AstExpr.NullLit;
    }

    /**
     * Resolves {@code expr} to a narrowable {@link TypeEnv.PathKey} ({@code BIP077-D2}, {@code
     * BIP099-D5}): a bare narrowable local declaration, an immutable {@code def} field chain, or a
     * concrete Babble {@code var}-field chain (Tier 1 unconditional when the root is {@code const
     * shared}/{@code const unique} or deeply immutable; Tier 2 flow-sensitive with alias-safe
     * eviction otherwise). Never narrows interface getters or Java fields.
     */
    TypeEnv.PathKey narrowablePath(AstNode expr) {
        expr = unwrapExpr(expr);
        if (expr instanceof AstExpr.Ident id) {
            AstNode decl = narrowableDeclaration(id);
            return decl != null ? TypeEnv.PathKey.ofDecl(decl) : null;
        }
        if (!(expr instanceof AstExpr.Select sel) || sel.safe()) {
            return null;
        }
        List<String> reversedFields = new ArrayList<>(4);
        boolean sawVarField = false;
        AstNode cur = sel;
        while (cur instanceof AstExpr.Select step && !step.safe()) {
            AstExpr recvExpr = step.target();
            Type recvType = checker.walk.types.get(recvExpr);
            if (!(recvType instanceof Type.Instance inst)) {
                return null;
            }
            TypeDescriptor desc = inst.descriptor();
            if (desc.isInterface()) {
                return null;
            }
            String fieldName = step.member();
            TypeDescriptor.Member member = desc.members.get(fieldName);
            if (member == null || member.isMethod() || member.hasFunction) {
                return null;
            }
            if (member.isMutable()) {
                sawVarField = true;
            }
            reversedFields.add(fieldName);
            cur = unwrapExpr(recvExpr);
        }
        if (reversedFields.isEmpty()) {
            return null;
        }
        AstNode rootDecl;
        boolean rootDeeplyImmutable = false;
        if (cur instanceof AstExpr.This thisExpr) {
            ScopeNode scope = checker.occurrenceScope(thisExpr);
            TypeNode owner = null;
            for (ScopeNode s = scope; s != null; s = s.parent) {
                if (s.type != null) {
                    owner = s.type;
                    break;
                }
            }
            if (owner == null || owner.isInterface()) {
                return null;
            }
            rootDecl = owner.ctx;
            AstExpr.Fn enclosingFn = checker.enclosingFunction(thisExpr);
            if (enclosingFn != null
                    && enclosingFn.effects() != null
                    && enclosingFn.effects().sharing() != null
                    && "shared".equals(enclosingFn.effects().sharing().text())
                    && (enclosingFn.effects().mutability() == null
                            || !"mut".equals(enclosingFn.effects().mutability().text()))) {
                rootDeeplyImmutable = true;
            }
        } else {
            rootDecl = narrowableDeclaration(cur);
            if (rootDecl == null) {
                return null;
            }
            Capability rootCap = rootCapability(rootDecl);
            if (rootCap == Capability.CONST_SHARED || rootCap == Capability.CONST_UNIQUE) {
                rootDeeplyImmutable = true;
            } else {
                Type rootType = checker.walk.types.get(cur);
                if (rootType != null && checker.isDeeplyImmutable(rootType)) {
                    rootDeeplyImmutable = true;
                }
            }
        }
        Collections.reverse(reversedFields);
        boolean hasVarStep = sawVarField && !rootDeeplyImmutable;
        return TypeEnv.PathKey.ofFields(rootDecl, reversedFields, hasVarStep);
    }

    private Capability rootCapability(AstNode decl) {
        Capability cap = checker.walk.declaredCapabilities.get(decl);
        if (cap != null) {
            return cap;
        }
        if (ScopeAnalysis.isParamDecl(decl) && ScopeAnalysis.paramType(decl) != null) {
            return checker.annotator
                    .qualAnnotation(
                            ScopeAnalysis.paramType(decl),
                            checker.scopeOf(decl),
                            Capability.Position.PARAM)
                    .capability();
        }
        return null;
    }

    /**
     * Resolves the declared (unnarrowed) type of a {@link TypeEnv.PathKey}, walking immutable
     * {@code def} fields when {@code !key.isBareDecl()} ({@code BIP077-D2}).
     */
    Type declaredPathType(TypeEnv.PathKey key) {
        if (key.isBareDecl()) {
            return checker.typeOfDeclaration(key.root());
        }
        Type cur = checker.typeOfDeclaration(key.root());
        if (cur == null) {
            ScopeNode scope = checker.scopeOf(key.root());
            if (scope != null && scope.type != null) {
                cur = new Type.Instance(scope.type.descriptor);
            }
        }
        for (String field : key.fields()) {
            if (!(cur instanceof Type.Instance inst)) {
                return null;
            }
            MemberTypes.ResolvedMember resolved = checker.members.findMember(inst, field);
            if (resolved == null) {
                return null;
            }
            Type rawMember = checker.memberType(resolved.owner(), resolved.member());
            cur = checker.algebra.substitute(rawMember, resolved.env());
        }
        return cur;
    }

    private static AstNode unwrapExpr(AstNode expr) {
        while (expr instanceof AstExpr.Block block && block.expressions().size() == 1) {
            expr = block.expressions().getFirst();
        }
        return expr;
    }

    AstNode narrowableDeclaration(AstNode expr) {
        expr = unwrapExpr(expr);
        if (expr instanceof AstExpr.Ident selector) {
            Object resolved =
                    TypeChecker.resolveName(
                            selector, selector.name(), checker.occurrenceScope(selector));
            // A for loop's variable, catch clause variable, or match pattern variable is a fresh
            // read-only binding: narrowable too.
            if (resolved instanceof AstExpr.Def
                    || resolved instanceof AstPattern.DefTupleElem.Bind
                    || resolved instanceof AstPattern.DefRecordElem.Bind
                    || resolved instanceof AstExpr.For
                    || resolved instanceof AstExpr.CatchClause
                    || resolved instanceof AstPattern.Binding
                    || resolved instanceof AstPattern.RestPattern
                    || resolved instanceof AstExpr.ElseClause
                    || (resolved instanceof AstNode node && ScopeAnalysis.isParamDecl(node))) {
                AstNode decl = (AstNode) resolved;
                if (!checker.isCapturedReassigned(decl)
                        && (!checker.isReassigned(decl)
                                || Objects.equals(
                                        TypeChecker.callableScope(
                                                checker.occurrenceScope(selector)),
                                        TypeChecker.callableScope(checker.scopeOf(decl))))) {
                    return decl;
                }
            }
        }
        return null;
    }

    /**
     * A test against a generic type checks only its erased class, so the type arguments it leaves
     * as {@code any?} are unknown, not {@code any?}: each becomes a rigid type variable, readable
     * as {@code any?} but accepting no argument ({@code x is Sink}, then {@code x.put(42)} on a
     * {@code Sink of string}; BIP032 round 28).
     */
    static Type rigidRawArguments(Type target) {
        return switch (target) {
            case Type.Instance inst when inst.typeArguments().contains(Type.NULLABLE_ANY) -> {
                List<Type> args = new ArrayList<>(inst.typeArguments());
                TypeDescriptor node = inst.descriptor();
                for (int i = 0; i < args.size(); i++) {
                    if (Type.NULLABLE_ANY.equals(args.get(i)) && i < node.typeParameters.size()) {
                        args.set(
                                i,
                                new Type.TypeVar(
                                        node.rawTypeArgOwner, node.typeParameters.get(i), i));
                    }
                }
                yield new Type.Instance(node, args, inst.typeArgCapabilities());
            }
            case Type.JavaInstance ji when ji.typeArguments().contains(Type.NULLABLE_ANY) -> {
                List<Type> args = new ArrayList<>(ji.typeArguments());
                Type rigid = JavaTypeBridge.rigidRawJavaInstance(ji.type());
                List<Type> rigidArgs =
                        rigid instanceof Type.JavaInstance r ? r.typeArguments() : List.of();
                for (int i = 0; i < args.size() && i < rigidArgs.size(); i++) {
                    if (Type.NULLABLE_ANY.equals(args.get(i))) {
                        args.set(i, rigidArgs.get(i));
                    }
                }
                yield new Type.JavaInstance(ji.type(), args, ji.typeArgCapabilities());
            }
            case Type.Union u -> {
                List<Type> members = new ArrayList<>(u.members().size());
                for (Type m : u.members()) {
                    members.add(rigidRawArguments(m));
                }
                yield Type.union(members);
            }
            default -> target;
        };
    }
}
