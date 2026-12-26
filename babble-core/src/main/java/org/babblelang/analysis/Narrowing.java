package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstWalk;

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
     * Resolves {@code expr} to a narrowable {@link TypeEnv.PathKey} ({@code BIP077-D2}): either a
     * bare narrowable local declaration or an immutable {@code def} field chain {@code a.f1.f2...}
     * (or {@code this.f1.f2...}) where every step resolves to a non-mutable, non-method {@code def}
     * field on a concrete Babble {@code record}, {@code class}, {@code object}, or {@code enum}
     * (never a {@code var} field, interface getter, or Java field).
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
            if (member == null || member.isMutable() || member.isMethod() || member.hasFunction) {
                return null;
            }
            reversedFields.add(fieldName);
            cur = unwrapExpr(recvExpr);
        }
        if (reversedFields.isEmpty()) {
            return null;
        }
        AstNode rootDecl;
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
        } else {
            rootDecl = narrowableDeclaration(cur);
            if (rootDecl == null) {
                return null;
            }
        }
        Collections.reverse(reversedFields);
        return TypeEnv.PathKey.ofFields(rootDecl, reversedFields);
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
