package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;

/**
 * Verifies that Babble class/object methods (both directly declared and inherited from Babble
 * interface defaults) obey every inherited Java supertype axiom contract ({@code BIP019} §3.2,
 * {@code BIP032}).
 */
final class InheritedAxiomChecker {
    private InheritedAxiomChecker() {}

    static void verifyMethod(
            EffectChecker ec,
            BabbleParser.FunctionLiteralContext fn,
            EffectChecker.CallableSummary verified) {
        ScopeNode fnScope = ec.pass.scopeNodes.get(fn);
        if (fnScope == null || fnScope.memberOf == null) {
            return;
        }
        String methodName = ScopeAnalysis.functionName(fn);
        if (methodName == null) {
            return;
        }
        int[] range = functionArityRange(fn);
        verifyFor(ec, fnScope.memberOf, methodName, range[0], range[1], verified, fn);
    }

    static void verifyInheritedInterfaceDefaults(EffectChecker ec) {
        for (TypeNode node : ec.pass.typeNodes.values()) {
            if (node.isInterface() || node.ctx == null || !ec.checker.inFile(node.ctx)) {
                continue;
            }
            if (JavaEffectResolver.collectJavaSupertypes(node).isEmpty()) {
                continue;
            }
            for (TypeNode.Member m : node.members.values()) {
                if (m.isPrivate()
                        || !(m.declaration instanceof BabbleParser.DefExpressionContext def)
                        || def.value == null) {
                    continue;
                }
                BabbleParser.ExpressionContext v = EffectBodyWalker.unwrapParens(def.value);
                if (v instanceof BabbleParser.OverloadExpressionContext ov) {
                    for (BabbleParser.ExpressionContext alt : ov.expression()) {
                        BabbleParser.ExpressionContext ua = EffectBodyWalker.unwrapParens(alt);
                        if (ua instanceof BabbleParser.FunctionLiteralContext) {
                            continue; // already verified by verifyMethod
                        }
                        verifyNonLiteralMemberArm(ec, node, m.name, ua, alt);
                    }
                } else if (m.isMethod() && !(v instanceof BabbleParser.FunctionLiteralContext)) {
                    verifyNonLiteralMemberArm(ec, node, m.name, v, def.value);
                }
            }
            Set<TypeNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            ArrayDeque<TypeNode> queue = new ArrayDeque<>();
            for (Object parent : node.parents) {
                if (parent instanceof TypeNode iface && visited.add(iface)) {
                    queue.add(iface);
                }
            }
            while (!queue.isEmpty()) {
                TypeNode iface = queue.poll();
                for (Object gp : iface.parents) {
                    if (gp instanceof TypeNode gIface && visited.add(gIface)) {
                        queue.add(gIface);
                    }
                }
                for (TypeNode.Member m : iface.members.values()) {
                    if (m.isPrivate() || node.members.containsKey(m.name)) {
                        continue;
                    }
                    verifyInheritedMember(ec, node, iface, m);
                }
            }
        }
    }

    private static void verifyNonLiteralMemberArm(
            EffectChecker ec,
            TypeNode node,
            String methodName,
            BabbleParser.ExpressionContext arm,
            ParserRuleContext reportAt) {
        Type armType = ec.checker.rawTypeOf(arm);
        List<Type.Function> fns = new ArrayList<>();
        if (armType instanceof Type.Function tf) {
            fns.add(tf);
        } else if (armType instanceof Type.Overloaded ov) {
            fns.addAll(ov.alternatives());
        }
        for (Type.Function tf : fns) {
            BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(tf);
            EffectChecker.CallableSummary sum = lit != null ? ec.summaries.get(lit) : null;
            if (sum == null) {
                sum = summaryFromFunctionType(tf);
            }
            int[] range = functionTypeArityRange(tf);
            verifyFor(ec, node, methodName, range[0], range[1], sum, reportAt);
        }
    }

    private static void verifyInheritedMember(
            EffectChecker ec, TypeNode node, TypeNode iface, TypeNode.Member m) {
        if (m.declaration instanceof BabbleParser.DefExpressionContext def && def.value != null) {
            List<BabbleParser.FunctionLiteralContext> lits = new ArrayList<>();
            BabbleParser.ExpressionContext v = EffectBodyWalker.unwrapParens(def.value);
            if (v instanceof BabbleParser.FunctionLiteralContext fl) {
                lits.add(fl);
            } else if (v instanceof BabbleParser.OverloadExpressionContext ov) {
                for (BabbleParser.ExpressionContext alt : ov.expression()) {
                    if (EffectBodyWalker.unwrapParens(alt)
                            instanceof BabbleParser.FunctionLiteralContext fl) {
                        lits.add(fl);
                    }
                }
            }
            for (BabbleParser.FunctionLiteralContext fl : lits) {
                EffectChecker.CallableSummary sum = ec.summaries.get(fl);
                if (sum != null) {
                    int[] range = functionArityRange(fl);
                    verifyFor(ec, node, m.name, range[0], range[1], sum, node.ctx);
                }
            }
        } else if (m.hasFunction) {
            Type mt = ec.checker.memberTypeForEffects(iface, m);
            List<Type.Function> fns = new ArrayList<>();
            if (mt instanceof Type.Function tf) {
                fns.add(tf);
            } else if (mt instanceof Type.Overloaded ov) {
                fns.addAll(ov.alternatives());
            }
            for (Type.Function tf : fns) {
                int[] range = functionTypeArityRange(tf);
                verifyFor(
                        ec,
                        node,
                        m.name,
                        range[0],
                        range[1],
                        summaryFromFunctionType(tf),
                        node.ctx);
            }
        }
    }

    private static int[] functionTypeArityRange(Type.Function tf) {
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (Type.Parameter p : tf.parameters()) {
            if (p.rest()) {
                hasRest = true;
            } else {
                total++;
                if (!p.optional()) {
                    min++;
                }
            }
        }
        return new int[] {min, hasRest ? Integer.MAX_VALUE : total};
    }

    private static EffectChecker.CallableSummary summaryFromFunctionType(Type.Function tf) {
        int n = tf.parameters().size();
        boolean[] mutP = new boolean[n];
        boolean[] borrowP = new boolean[n];
        boolean[] uniqueP = new boolean[n];
        for (int i = 0; i < n; i++) {
            Type.Parameter p = tf.parameters().get(i);
            mutP[i] = p.mut();
            borrowP[i] = p.borrow();
            uniqueP[i] = p.unique();
        }
        return new EffectChecker.CallableSummary(tf.effects(), mutP, borrowP, uniqueP);
    }

    private static int[] functionArityRange(BabbleParser.FunctionLiteralContext fn) {
        if (fn.fnParameters() == null) {
            return new int[] {0, 0};
        }
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (BabbleParser.FnParamContext p : fn.fnParameters().fnParam()) {
            if (p.rest != null) {
                hasRest = true;
            } else {
                total++;
                if (p.defaultValue == null) {
                    min++;
                }
            }
        }
        return new int[] {min, hasRest ? Integer.MAX_VALUE : total};
    }

    private static void verifyFor(
            EffectChecker ec,
            TypeNode memberOf,
            String methodName,
            int minArity,
            int maxArity,
            EffectChecker.CallableSummary verified,
            ParserRuleContext reportSite) {
        Set<Class<?>> javaSupertypes = JavaEffectResolver.collectJavaSupertypes(memberOf);
        Set<Class<?>> owners = new LinkedHashSet<>();
        for (Class<?> root : javaSupertypes) {
            owners.addAll(AxiomData.supertypesOf(root));
        }
        // Liskov: the method is called through every Java supertype declaring it at any arity
        // accepted by `[minArity, maxArity]` (covering optional/rest parameters, BIP032).
        for (Class<?> owner : owners) {
            Set<Integer> candidateArities = new LinkedHashSet<>();
            for (Method m : owner.getMethods()) {
                if (m.getName().equals(methodName) && !Modifier.isStatic(m.getModifiers())) {
                    int pc = m.getParameterCount();
                    if (pc >= minArity && pc <= maxArity) {
                        candidateArities.add(pc);
                    }
                }
            }
            for (int arity : candidateArities) {
                AxiomData.AxiomTable axioms = ec.localAxioms();
                java.util.function.Function<Class<?>, List<AxiomData.MemberAxiom>> only =
                        cls -> cls == owner ? axioms.directMembers(cls) : List.of();
                AxiomData.MemberAxiom c =
                        axioms.isEmpty()
                                ? null
                                : AxiomData.lookupInheritedContract(
                                        Set.of(owner), methodName, arity, only);
                if (c == null) {
                    c = ec.host.hostEffects().builtinAxioms().ownContract(owner, methodName, arity);
                }
                if (c != null
                        && JavaEffectResolver.hasJavaMethodWithArity(
                                c.ownerClass(), methodName, arity)
                        && checkContract(ec, memberOf, reportSite, verified, c, methodName)) {
                    return;
                }
            }
        }
    }

    private static boolean report(EffectChecker ec, String message, ParserRuleContext at) {
        ec.checker.effectDiagnostic(message, at);
        return true;
    }

    private static boolean checkContract(
            EffectChecker ec,
            TypeNode memberOf,
            ParserRuleContext fn,
            EffectChecker.CallableSummary verified,
            AxiomData.MemberAxiom contract,
            String methodName) {
        boolean violated = false;
        EffectSet required = contract.effects();
        if (required.isIO()) {
            return false;
        }
        EffectSet actual = verified.effects();
        String axiomLabel = "axiom " + contract.ownerClass().getName() + "." + contract.name();
        String prefixMsg = "Function " + methodName;
        if (required.isPure()) {
            if (!actual.isPure() || actual.mutThis() || !verified.purity().mutatesNothing()) {
                return report(ec, prefixMsg + " violates pure guarantee of " + axiomLabel, fn);
            }
        } else if (required.isHermetic() && !actual.isHermetic()) {
            return report(ec, prefixMsg + " violates hermetic guarantee of " + axiomLabel, fn);
        }
        if (required.isDeterministic() && !actual.isDeterministic()) {
            violated =
                    report(
                            ec,
                            prefixMsg + " violates deterministic guarantee of " + axiomLabel,
                            fn);
        }
        if (required.isNothrow() && !actual.isNothrow()) {
            violated = report(ec, prefixMsg + " violates nothrow guarantee of " + axiomLabel, fn);
        }
        for (Effect req : required.effects()) {
            if (req == Effect.IDEMPOTENT
                    || req == Effect.COMMUTATIVE
                    || req == Effect.ASSOCIATIVE
                    || req == Effect.MONOTONE
                    || req == Effect.INJECTIVE) {
                if (!actual.has(req)) {
                    violated =
                            report(
                                    ec,
                                    prefixMsg
                                            + " violates "
                                            + EffectSet.keywordOf(req)
                                            + " guarantee of "
                                            + axiomLabel,
                                    fn);
                }
            }
        }
        if (required.uniqueResult() && !actual.uniqueResult()) {
            violated = report(ec, prefixMsg + " violates unique guarantee of " + axiomLabel, fn);
        }
        if (contract.borrowReceiver() && !actual.borrowThis()) {
            violated = report(ec, prefixMsg + " violates borrow guarantee of " + axiomLabel, fn);
        }
        if (contract.shallow() && verified.deepMutThis()) {
            violated = report(ec, prefixMsg + " violates shallow guarantee of " + axiomLabel, fn);
        }
        // `Iterable.iterator()` is curated as a read-only view (`for x in s` and `list(from: s)`
        // accept `frozen Iterable`), so returning `this` when `this` has a `mut` `next()` would
        // let iteration mutate a `frozen` Iterable (BIP032 O2).
        if (contract.ownerClass() == Iterable.class
                && "iterator".equals(methodName)
                && verified.returnThis()
                && hasMutNextMethod(ec, memberOf)) {
            violated =
                    report(
                            ec,
                            prefixMsg
                                    + " cannot return this when next is mut (violates "
                                    + axiomLabel
                                    + ")",
                            fn);
        }
        boolean[] actualBorrowParams = verified.borrowParams();
        boolean[] actualMutParams = verified.mutParams();
        for (int i = 0; i < actualBorrowParams.length; i++) {
            boolean reqBorrow =
                    contract.hasSignature()
                            ? (i < contract.borrowParams().length && contract.borrowParams()[i])
                            : !contract.sharedReceiver();
            boolean allowMut =
                    contract.hasSignature()
                            && i < contract.mutParams().length
                            && contract.mutParams()[i];
            if (actualMutParams[i] && !allowMut) {
                violated = report(ec, prefixMsg + " violates pure guarantee of " + axiomLabel, fn);
                break;
            }
            if (reqBorrow && !actualBorrowParams[i]) {
                violated =
                        report(ec, prefixMsg + " violates borrow guarantee of " + axiomLabel, fn);
                break;
            }
        }
        return violated;
    }

    private static boolean hasMutNextMethod(EffectChecker ec, TypeNode memberOf) {
        if (memberOf == null) {
            return false;
        }
        TypeNode.Member nextMember = ec.checker.findMemberOnNode(memberOf, "next");
        if (nextMember == null) {
            return false;
        }
        if (nextMember.function != null && ec.summaries.containsKey(nextMember.function)) {
            return ec.summaries.get(nextMember.function).effects().mutThis();
        }
        Type mt = ec.checker.memberTypeForEffects(memberOf, nextMember);
        if (mt instanceof Type.Function tf) {
            return tf.effects().mutThis();
        }
        return false;
    }
}
