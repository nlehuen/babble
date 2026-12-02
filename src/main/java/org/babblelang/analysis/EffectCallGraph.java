package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.Operators;

/**
 * AST-free intra-file call graph builder over {@link TypedCallable}s (functions, constructors,
 * operators, and implicit {@code toString} targets) for {@link EffectChecker}'s SCC fixpoint driver
 * ({@code BIP053-I1}).
 */
final class EffectCallGraph {
    private EffectCallGraph() {}

    static Map<Integer, Set<Integer>> build(TypedEffectContext ctx, List<Integer> callableIds) {
        TypedProgramTree tree = ctx.tree();
        Set<Integer> callableSet = new HashSet<>(callableIds);
        Set<Integer> frameLocals = ctx.frameLocalCallableIds();
        Map<Integer, Set<Integer>> edges = new HashMap<>();
        for (int cid : callableIds) {
            Set<Integer> targets = new LinkedHashSet<>();
            TypedCallable callable = tree.callable(cid);
            if (callable != null) {
                for (TypedParam p : callable.params()) {
                    collectInExpr(
                            ctx, p.defaultValue(), callable, callableSet, frameLocals, targets);
                }
                if (callable.isPrimaryConstructor() && callable.ownerTypeDeclId() >= 0) {
                    TypedTypeDecl owner = tree.typeDecl(callable.ownerTypeDeclId());
                    if (owner != null) {
                        for (TypedExpr stmt : owner.bodyStatements()) {
                            collectInExpr(ctx, stmt, callable, callableSet, frameLocals, targets);
                        }
                    }
                }
                collectInExpr(ctx, callable.body(), callable, callableSet, frameLocals, targets);
            }
            edges.put(cid, targets);
        }
        return edges;
    }

    private static void collectInExpr(
            TypedEffectContext ctx,
            TypedExpr expr,
            TypedCallable owner,
            Set<Integer> callableSet,
            Set<Integer> frameLocals,
            Set<Integer> out) {
        if (expr == null) {
            return;
        }
        TypedProgramTree tree = ctx.tree();
        switch (expr) {
            case TypedExpr.Lambda lam -> {
                if (frameLocals.contains(lam.callableId())
                        && callableSet.contains(lam.callableId())) {
                    out.add(lam.callableId());
                }
                return;
            }
            case TypedExpr.TypeDeclExpr ignored -> {
                return;
            }
            case TypedExpr.CallBabble cb -> {
                if (cb.isDelegatingThis() && owner.ownerTypeDeclId() >= 0) {
                    addCtorTarget(
                            tree,
                            owner.ownerTypeDeclId(),
                            cb.delegatedCtorIndex(),
                            callableSet,
                            out);
                }
                if (cb.targetCallableId() > 0 && callableSet.contains(cb.targetCallableId())) {
                    out.add(cb.targetCallableId());
                }
                if (cb.calleeExpr() != null) {
                    addTypeCallTargets(
                            ctx, cb.calleeExpr().type(), cb.delegatedCtorIndex(), callableSet, out);
                    if (cb.calleeExpr() instanceof TypedExpr.VarRef vr) {
                        int bound = tree.boundCallableId(vr.binding());
                        if (bound > 0 && callableSet.contains(bound)) {
                            out.add(bound);
                        }
                    }
                }
                addArgFunctionTargets(ctx, cb.args(), callableSet, out);
            }
            case TypedExpr.CallMethod cm -> {
                if (cm.targetCallableId() > 0 && callableSet.contains(cm.targetCallableId())) {
                    out.add(cm.targetCallableId());
                }
                if (cm.receiver() != null) {
                    addMemberCallTargets(
                            ctx, cm.receiver().type(), cm.methodName(), callableSet, out);
                }
                addArgFunctionTargets(ctx, cm.args(), callableSet, out);
            }
            case TypedExpr.NewBabble nb -> {
                if (nb.typeDeclId() >= 0) {
                    addCtorTarget(tree, nb.typeDeclId(), nb.ctorIndex(), callableSet, out);
                }
                addArgFunctionTargets(ctx, nb.args(), callableSet, out);
            }
            case TypedExpr.InvokeValue iv -> {
                if (iv.calleeExpr() != null) {
                    addTypeCallTargets(ctx, iv.calleeExpr().type(), 0, callableSet, out);
                    if (iv.calleeExpr() instanceof TypedExpr.VarRef vr) {
                        int bound = tree.boundCallableId(vr.binding());
                        if (bound > 0 && callableSet.contains(bound)) {
                            out.add(bound);
                        }
                    }
                }
                addArgFunctionTargets(ctx, iv.args(), callableSet, out);
            }
            case TypedExpr.CallJava cj -> addArgFunctionTargets(ctx, cj.args(), callableSet, out);
            case TypedExpr.CallSuper cs -> addArgFunctionTargets(ctx, cs.args(), callableSet, out);
            case TypedExpr.FieldRead fr -> {
                if (fr.receiver() != null) {
                    addMemberCallTargets(
                            ctx, fr.receiver().type(), fr.fieldName(), callableSet, out);
                }
            }
            case TypedExpr.BoundMethod bm -> {
                if (bm.targetCallableId() > 0 && callableSet.contains(bm.targetCallableId())) {
                    out.add(bm.targetCallableId());
                }
                if (bm.receiver() != null) {
                    addMemberCallTargets(
                            ctx, bm.receiver().type(), bm.methodName(), callableSet, out);
                }
            }
            case TypedExpr.BinaryOp bin -> {
                String op = bin.op();
                if ("+".equals(op)) {
                    addToStringTargets(ctx, bin.left().type(), callableSet, out);
                    addToStringTargets(ctx, bin.right().type(), callableSet, out);
                }
                String opMethod = Operators.method(op);
                if (opMethod != null) {
                    addOperatorTargets(ctx, bin.left().type(), opMethod, callableSet, out);
                }
            }
            case TypedExpr.UnaryOp un -> {
                if (un.op() == TypedExpr.UnaryKind.NEGATE) {
                    addOperatorTargets(
                            ctx, un.operand().type(), Operators.NEGATE, callableSet, out);
                } else if (un.op() == TypedExpr.UnaryKind.BIT_NOT) {
                    addOperatorTargets(
                            ctx, un.operand().type(), Operators.BIT_NOT, callableSet, out);
                }
            }
            case TypedExpr.Assign assign -> {
                String baseOp = assign.compoundOp();
                if (baseOp != null) {
                    Type lhsType = compoundAssignLhsType(ctx, assign);
                    if ("+".equals(baseOp)) {
                        addToStringTargets(ctx, lhsType, callableSet, out);
                        addToStringTargets(ctx, assign.rhs().type(), callableSet, out);
                    }
                    String opMethod = Operators.method(baseOp);
                    if (opMethod != null) {
                        addOperatorTargets(ctx, lhsType, opMethod, callableSet, out);
                        addOperatorTargets(ctx, assign.type(), opMethod, callableSet, out);
                    }
                }
            }
            case TypedExpr.FieldWrite fw -> {
                String baseOp = fw.compoundOp();
                if (baseOp != null) {
                    Type lhsType = compoundFieldWriteLhsType(ctx, fw);
                    if ("+".equals(baseOp)) {
                        addToStringTargets(ctx, lhsType, callableSet, out);
                        addToStringTargets(ctx, fw.rhs().type(), callableSet, out);
                    }
                    String opMethod = Operators.method(baseOp);
                    if (opMethod != null) {
                        addOperatorTargets(ctx, lhsType, opMethod, callableSet, out);
                        addOperatorTargets(ctx, fw.type(), opMethod, callableSet, out);
                    }
                }
            }
            default -> {}
        }
        TypedTreeWalk.forEachChild(
                expr, child -> collectInExpr(ctx, child, owner, callableSet, frameLocals, out));
    }

    private static void addCtorTarget(
            TypedProgramTree tree,
            int typeDeclId,
            int ctorIndex,
            Set<Integer> callableSet,
            Set<Integer> out) {
        TypedTypeDecl decl = tree.typeDecl(typeDeclId);
        if (decl == null) {
            return;
        }
        for (TypedCallable init : decl.inits()) {
            if (init.ctorIndex() == ctorIndex && callableSet.contains(init.id())) {
                out.add(init.id());
                return;
            }
        }
    }

    private static void addTypeCallTargets(
            TypedEffectContext ctx,
            Type type,
            int ctorIdx,
            Set<Integer> callableSet,
            Set<Integer> out) {
        if (type == null) {
            return;
        }
        for (Type m : Type.membersOf(type)) {
            if (m instanceof Type.Function fn) {
                int cid = ctx.callableIdOf(fn);
                if (cid > 0 && callableSet.contains(cid)) {
                    out.add(cid);
                }
            } else if (m instanceof Type.Overloaded ov) {
                for (Type.Function fn : ov.alternatives()) {
                    int cid = ctx.callableIdOf(fn);
                    if (cid > 0 && callableSet.contains(cid)) {
                        out.add(cid);
                    }
                }
            } else if (m instanceof Type.ClassValue cv) {
                TypedTypeDecl decl = ctx.tree().typeDeclByNodeId(cv.node().id());
                if (decl != null) {
                    addCtorTarget(ctx.tree(), decl.id(), Math.max(0, ctorIdx), callableSet, out);
                }
            }
        }
    }

    private static void addArgFunctionTargets(
            TypedEffectContext ctx,
            List<TypedExpr.CallArg> args,
            Set<Integer> callableSet,
            Set<Integer> out) {
        for (TypedExpr.CallArg arg : args) {
            if (arg.expr() == null) {
                continue;
            }
            for (Type m : Type.membersOf(arg.expr().type())) {
                if (m instanceof Type.Function fn) {
                    int cid = ctx.callableIdOf(fn);
                    if (cid > 0 && callableSet.contains(cid)) {
                        out.add(cid);
                    }
                }
            }
        }
    }

    private static void addMemberCallTargets(
            TypedEffectContext ctx,
            Type recvType,
            String memberName,
            Set<Integer> callableSet,
            Set<Integer> out) {
        if (recvType == null || memberName == null) {
            return;
        }
        TypedProgramTree tree = ctx.tree();
        for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(Type.withoutNull(recvType)))) {
            if (m instanceof Type.Instance inst) {
                TypedTypeDecl decl = tree.typeDeclByNodeId(inst.node().id());
                if (decl != null) {
                    for (TypedFieldDecl f : decl.fields()) {
                        if (f.name().equals(memberName)) {
                            if (f.methodCallableId() > 0
                                    && callableSet.contains(f.methodCallableId())) {
                                out.add(f.methodCallableId());
                            }
                            for (int ovId : f.overloadCallableIds()) {
                                if (callableSet.contains(ovId)) {
                                    out.add(ovId);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    static void addOperatorTargets(
            TypedEffectContext ctx,
            Type type,
            String methodName,
            Set<Integer> callableSet,
            Set<Integer> out) {
        if (type == null || methodName == null) {
            return;
        }
        for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(type))) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member mem = ctx.findMember(inst.node(), methodName);
                if (mem == null) {
                    continue;
                }
                addMemberCallableByDecl(ctx.tree(), inst.node(), methodName, callableSet, out);
                Type mt = ctx.memberType(inst.node(), mem);
                if (mt instanceof Type.Function tf) {
                    int cid = ctx.callableIdOf(tf);
                    if (cid > 0 && callableSet.contains(cid)) {
                        out.add(cid);
                    }
                } else if (mt instanceof Type.Overloaded ov) {
                    for (Type.Function tf : ov.alternatives()) {
                        int cid = ctx.callableIdOf(tf);
                        if (cid > 0 && callableSet.contains(cid)) {
                            out.add(cid);
                        }
                    }
                }
            }
        }
    }

    static Type compoundAssignLhsType(TypedEffectContext ctx, TypedExpr.Assign assign) {
        BindingInfo bi = ctx.tree().bindingInfo(assign.binding());
        return bi != null && bi.type() != null ? bi.type() : assign.type();
    }

    static Type compoundFieldWriteLhsType(TypedEffectContext ctx, TypedExpr.FieldWrite fw) {
        Type recvType = TypeAlgebra.unwrapFrozen(fw.receiver().type());
        List<Type> memberTypes = new ArrayList<>();
        for (Type m : Type.membersOf(recvType)) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member member = ctx.findMember(inst.node(), fw.fieldName());
                if (member != null) {
                    memberTypes.add(ctx.memberType(inst.node(), member));
                }
            }
        }
        if (!memberTypes.isEmpty()) {
            return memberTypes.size() == 1 ? memberTypes.get(0) : Type.union(memberTypes);
        }
        return fw.type();
    }

    static void addToStringTargets(
            TypedEffectContext ctx, Type type, Set<Integer> callableSet, Set<Integer> out) {
        addToStringTargets(ctx, type, callableSet, out, new HashSet<>());
    }

    private static void addToStringTargets(
            TypedEffectContext ctx,
            Type type,
            Set<Integer> callableSet,
            Set<Integer> out,
            Set<Type> visited) {
        if (type == null || !visited.add(type)) {
            return;
        }
        if (type instanceof Type.Frozen f) {
            addToStringTargets(ctx, f.of(), callableSet, out, visited);
            return;
        }
        if (type instanceof Type.Array arr) {
            addToStringTargets(ctx, arr.element(), callableSet, out, visited);
            return;
        }
        if (type instanceof Type.Intersection inter) {
            for (Type m : inter.members()) {
                addToStringTargets(ctx, m, callableSet, out, visited);
            }
            return;
        }
        for (Type m : Type.membersOf(type)) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member ts = ctx.findMember(inst.node(), "toString");
                if (ts != null) {
                    addMemberCallableByDecl(ctx.tree(), inst.node(), "toString", callableSet, out);
                    Type mt = ctx.memberType(inst.node(), ts);
                    if (mt instanceof Type.Function tf) {
                        int cid = ctx.callableIdOf(tf);
                        if (cid > 0 && callableSet.contains(cid)) {
                            out.add(cid);
                        }
                    }
                } else if (inst.node().kind() == ClassShape.Kind.VALUE_CLASS) {
                    for (TypeNode.Member field : inst.node().members.values()) {
                        if (!field.isMethod()) {
                            addToStringTargets(
                                    ctx,
                                    ctx.memberType(inst.node(), field),
                                    callableSet,
                                    out,
                                    visited);
                        }
                    }
                }
            } else if (m instanceof Type.JavaInstance ji) {
                for (Type arg : ji.typeArguments()) {
                    addToStringTargets(ctx, arg, callableSet, out, visited);
                }
            } else if (m != type) {
                addToStringTargets(ctx, m, callableSet, out, visited);
            }
        }
    }

    private static void addMemberCallableByDecl(
            TypedProgramTree tree,
            TypeNode node,
            String name,
            Set<Integer> callableSet,
            Set<Integer> out) {
        TypedTypeDecl decl = tree.typeDeclByNodeId(node.id());
        if (decl == null) {
            return;
        }
        for (TypedFieldDecl f : decl.fields()) {
            if (f.name().equals(name)) {
                if (f.methodCallableId() > 0 && callableSet.contains(f.methodCallableId())) {
                    out.add(f.methodCallableId());
                }
                for (int ovId : f.overloadCallableIds()) {
                    if (callableSet.contains(ovId)) {
                        out.add(ovId);
                    }
                }
                return;
            }
        }
    }
}
