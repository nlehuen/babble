package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Operators;

/**
 * Builds the intra-file call graph over Babble callables (functions, constructors, operators, and
 * implicit {@code toString} targets) for {@link EffectChecker}'s SCC fixpoint driver.
 */
final class EffectCallGraph {
    private EffectCallGraph() {}

    static Map<ParserRuleContext, Set<ParserRuleContext>> build(
            EffectChecker ec, List<ParserRuleContext> callables) {
        Set<ParserRuleContext> callableSet = Collections.newSetFromMap(new IdentityHashMap<>());
        callableSet.addAll(callables);
        Map<ParserRuleContext, Set<ParserRuleContext>> edges = new IdentityHashMap<>();
        for (ParserRuleContext c : callables) {
            Set<ParserRuleContext> targets = Collections.newSetFromMap(new IdentityHashMap<>());
            collectCallsInCallable(ec, c, c, callableSet, targets);
            edges.put(c, targets);
        }
        return edges;
    }

    private static void collectCallsInCallable(
            EffectChecker ec,
            ParseTree tree,
            ParserRuleContext owner,
            Set<ParserRuleContext> callableSet,
            Set<ParserRuleContext> out) {
        if (tree != owner
                && (tree instanceof BabbleParser.FunctionLiteralContext
                        || tree instanceof BabbleParser.ClassExpressionContext
                        || (tree instanceof BabbleParser.InitExpressionContext initTree
                                && initTree.fnParameters() != null))) {
            if (tree instanceof BabbleParser.FunctionLiteralContext innerFn
                    && ec.frameLocalOwner.containsKey(innerFn)) {
                out.add(innerFn);
            }
            return;
        }
        if (tree instanceof BabbleParser.CallContext call) {
            if (ec.pass.analysis.calls().isDelegatingThisCall(call)) {
                ScopeNode ownerScope = ec.checker.scopeOf(owner);
                TypeNode ownerNode = ownerScope != null ? ownerScope.type : null;
                int targetIdx = ec.checker.resolvedConstructorIndexForEffects(call);
                if (ownerNode != null
                        && targetIdx >= 0
                        && targetIdx < ownerNode.constructors.size()) {
                    TypeNode.Constructor target = ownerNode.constructors.get(targetIdx);
                    ParserRuleContext key = target.isPrimary ? ownerNode.ctx : target.initBlock;
                    if (key != null && callableSet.contains(key)) {
                        out.add(key);
                    }
                }
            }
            if (call.expression() instanceof BabbleParser.SelectorContext sel
                    && sel.expression() == null) {
                Object resolved =
                        ec.checker.resolveNameForEffects(
                                sel.ID().getText(), ec.checker.occurrenceScopeOf(sel));
                if (resolved instanceof BabbleParser.DefExpressionContext def
                        && def.value instanceof BabbleParser.FunctionLiteralContext lit
                        && callableSet.contains(lit)) {
                    out.add(lit);
                }
            }
            Type callee = ec.checker.rawTypeOf(call.expression());
            for (Type m : Type.membersOf(callee)) {
                if (m instanceof Type.Function fn) {
                    BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
                    if (lit != null && callableSet.contains(lit)) {
                        out.add(lit);
                    }
                } else if (m instanceof Type.Overloaded ov) {
                    for (Type.Function fn : ov.alternatives()) {
                        BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
                        if (lit != null && callableSet.contains(lit)) {
                            out.add(lit);
                        }
                    }
                } else if (m instanceof Type.ClassValue cv) {
                    int ctorIdx = ec.checker.resolvedConstructorIndexForEffects(call);
                    ParserRuleContext key = cv.node().ctx;
                    if (ctorIdx >= 0 && ctorIdx < cv.node().constructors.size()) {
                        TypeNode.Constructor c = cv.node().constructors.get(ctorIdx);
                        key = c.isPrimary ? cv.node().ctx : c.initBlock;
                    }
                    if (key != null && callableSet.contains(key)) {
                        out.add(key);
                    }
                }
            }
            for (BabbleParser.CallParameterContext arg : call.callParameters().callParameter()) {
                Type argType = ec.checker.rawTypeOf(arg.expression());
                for (Type m : Type.membersOf(argType)) {
                    if (m instanceof Type.Function fn) {
                        BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
                        if (lit != null && callableSet.contains(lit)) {
                            out.add(lit);
                        }
                    }
                }
            }
        } else if (tree instanceof BabbleParser.SelectorContext sel && sel.expression() != null) {
            Type recv = ec.checker.rawTypeOf(sel.expression());
            for (Type m : Type.membersOf(recv)) {
                if (m instanceof Type.Instance inst) {
                    TypeNode.Member mem = inst.node().members.get(ScopeAnalysis.selectorName(sel));
                    if (mem != null && mem.function != null && callableSet.contains(mem.function)) {
                        out.add(mem.function);
                    }
                }
            }
        } else if (tree instanceof BabbleParser.BinaryOpContext bin) {
            String op = bin.op.getText();
            if ("+".equals(op)) {
                addToStringTargets(ec, ec.checker.rawTypeOf(bin.left), callableSet, out);
                addToStringTargets(ec, ec.checker.rawTypeOf(bin.right), callableSet, out);
            }
            String opMethod = Operators.method(op);
            if (opMethod != null) {
                addOperatorTargets(ec, ec.checker.rawTypeOf(bin.left), opMethod, callableSet, out);
            }
        } else if (tree instanceof BabbleParser.NegateContext neg) {
            addOperatorTargets(
                    ec, ec.checker.rawTypeOf(neg.operand), Operators.NEGATE, callableSet, out);
        } else if (tree instanceof BabbleParser.AssignExpressionContext assign) {
            String baseOp = Operators.compound(assign.op.getText());
            if ("+".equals(baseOp)) {
                addToStringTargets(ec, compoundAssignLhsType(ec, assign), callableSet, out);
                addToStringTargets(ec, ec.checker.rawTypeOf(assign.value), callableSet, out);
            }
            String opMethod = baseOp != null ? Operators.method(baseOp) : null;
            if (opMethod != null) {
                addOperatorTargets(
                        ec, compoundAssignLhsType(ec, assign), opMethod, callableSet, out);
                addOperatorTargets(ec, ec.checker.rawTypeOf(assign), opMethod, callableSet, out);
            }
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            collectCallsInCallable(ec, tree.getChild(i), owner, callableSet, out);
        }
    }

    private static void addOperatorTargets(
            EffectChecker ec,
            Type type,
            String methodName,
            Set<ParserRuleContext> callableSet,
            Set<ParserRuleContext> out) {
        if (type == null) {
            return;
        }
        for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(type))) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member mem = ec.checker.findMemberOnNode(inst.node(), methodName);
                if (mem == null) {
                    continue;
                }
                if (mem.function != null && callableSet.contains(mem.function)) {
                    out.add(mem.function);
                }
                Type mt = ec.checker.memberTypeForEffects(inst.node(), mem);
                if (mt instanceof Type.Function tf) {
                    BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(tf);
                    if (lit != null && callableSet.contains(lit)) {
                        out.add(lit);
                    }
                } else if (mt instanceof Type.Overloaded ov) {
                    for (Type.Function tf : ov.alternatives()) {
                        BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(tf);
                        if (lit != null && callableSet.contains(lit)) {
                            out.add(lit);
                        }
                    }
                }
            }
        }
    }

    static Type compoundAssignLhsType(
            EffectChecker ec, BabbleParser.AssignExpressionContext assign) {
        BabbleParser.ExpressionContext recv = ScopeAnalysis.assignReceiver(assign);
        String name = ScopeAnalysis.assignName(assign);
        if (recv == null) {
            Object resolved =
                    ec.checker.resolveNameForEffects(name, ec.checker.occurrenceScopeOf(assign));
            return resolved instanceof ParserRuleContext decl
                    ? ec.checker.typeOfDeclarationForEffects(decl)
                    : ec.checker.rawTypeOf(assign);
        }
        Type recvType = TypeAlgebra.unwrapFrozen(ec.checker.rawTypeOf(recv));
        List<Type> memberTypes = new ArrayList<>();
        for (Type m : Type.membersOf(recvType)) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member member = ec.checker.findMemberOnNode(inst.node(), name);
                if (member != null) {
                    memberTypes.add(ec.checker.memberTypeForEffects(inst.node(), member));
                }
            }
        }
        if (!memberTypes.isEmpty()) {
            return memberTypes.size() == 1 ? memberTypes.get(0) : Type.union(memberTypes);
        }
        return ec.checker.rawTypeOf(assign);
    }

    static void addToStringTargets(
            EffectChecker ec,
            Type type,
            Set<? extends ParserRuleContext> callableSet,
            Set<ParserRuleContext> out) {
        addToStringTargets(ec, type, callableSet, out, new HashSet<>());
    }

    private static void addToStringTargets(
            EffectChecker ec,
            Type type,
            Set<? extends ParserRuleContext> callableSet,
            Set<ParserRuleContext> out,
            Set<Type> visited) {
        if (type == null || !visited.add(type)) {
            return;
        }
        if (type instanceof Type.Frozen f) {
            addToStringTargets(ec, f.of(), callableSet, out, visited);
            return;
        }
        if (type instanceof Type.Array arr) {
            addToStringTargets(ec, arr.element(), callableSet, out, visited);
            return;
        }
        if (type instanceof Type.Intersection inter) {
            for (Type m : inter.members()) {
                addToStringTargets(ec, m, callableSet, out, visited);
            }
            return;
        }
        for (Type m : Type.membersOf(type)) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member ts = ec.checker.findMemberOnNode(inst.node(), "toString");
                if (ts != null && ts.function != null && callableSet.contains(ts.function)) {
                    out.add(ts.function);
                } else if (ts == null && inst.node().kind == ClassShape.Kind.VALUE_CLASS) {
                    for (TypeNode.Member field : inst.node().members.values()) {
                        if (!field.isMethod()) {
                            addToStringTargets(
                                    ec,
                                    ec.checker.memberTypeForEffects(inst.node(), field),
                                    callableSet,
                                    out,
                                    visited);
                        }
                    }
                }
            } else if (m instanceof Type.JavaInstance ji) {
                for (Type arg : ji.typeArguments()) {
                    addToStringTargets(ec, arg, callableSet, out, visited);
                }
            } else if (m != type) {
                addToStringTargets(ec, m, callableSet, out, visited);
            }
        }
    }
}
