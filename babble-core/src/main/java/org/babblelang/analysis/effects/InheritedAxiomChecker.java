package org.babblelang.analysis.effects;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.OpenCollectionSpec;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;
import org.babblelang.effects.Effect;

/**
 * AST-free verifier checking that Babble class/object methods (both directly declared and inherited
 * from Babble interface defaults) obey every inherited Java supertype axiom contract ({@code
 * BIP019} §3.2, {@code BIP032}, {@code BIP053-I1}).
 */
final class InheritedAxiomChecker {
    private InheritedAxiomChecker() {}

    static void verifyMethod(
            EffectChecker ec, TypedProgramTree tree, TypedCallable fn, CallableSummary verified) {
        if (fn.ownerTypeDeclId() <= 0 || fn.isStaticMethod()) {
            return;
        }
        TypedTypeDecl owner = tree.typeDecl(fn.ownerTypeDeclId());
        if (owner == null || owner.typeDescriptor() == null) {
            return;
        }
        String methodName = fn.memberName() != null ? fn.memberName() : fn.displayName();
        if (methodName == null) {
            return;
        }
        int[] range = callableArityRange(fn);
        verifyFor(
                ec,
                owner.typeDescriptor(),
                methodName,
                range[0],
                range[1],
                verified,
                fn.span(),
                fn.id());
    }

    static void verifyInheritedInterfaceDefaults(EffectChecker ec, TypedProgramTree tree) {
        for (TypedTypeDecl td : tree.types()) {
            TypeDescriptor node = td.typeDescriptor();
            if (node == null || td.isInterface() || !td.inFile()) {
                continue;
            }
            if (JavaEffectResolver.collectJavaSupertypes(node).isEmpty()) {
                continue;
            }
            for (TypedFieldDecl f : td.fields()) {
                if (f.isPrivate() || f.initializer() == null) {
                    continue;
                }
                TypedExpr v = CoreEffectAnalyzer.unwrapParens(f.initializer());
                if (v instanceof TypedExpr.OverloadLiteral ov) {
                    for (TypedExpr alt : ov.alternatives()) {
                        TypedExpr ua = CoreEffectAnalyzer.unwrapParens(alt);
                        if (ua instanceof TypedExpr.Lambda) {
                            continue; // already verified by verifyMethod
                        }
                        verifyNonLiteralMemberArm(ec, tree, node, f.name(), ua, alt.span());
                    }
                } else if (f.isMethod() && !(v instanceof TypedExpr.Lambda)) {
                    verifyNonLiteralMemberArm(ec, tree, node, f.name(), v, f.initializer().span());
                }
            }
            Set<TypeDescriptor> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            ArrayDeque<TypeDescriptor> queue = new ArrayDeque<>();
            for (Object parent : node.parents) {
                if (parent instanceof TypeDescriptor iface && visited.add(iface)) {
                    queue.add(iface);
                }
            }
            while (!queue.isEmpty()) {
                TypeDescriptor iface = queue.poll();
                for (Object gp : iface.parents) {
                    if (gp instanceof TypeDescriptor gIface && visited.add(gIface)) {
                        queue.add(gIface);
                    }
                }
                for (TypeDescriptor.Member m : iface.members.values()) {
                    if (m.isPrivate() || node.members.containsKey(m.name)) {
                        continue;
                    }
                    verifyInheritedMember(ec, tree, td, node, iface, m);
                }
            }
        }
    }

    private static void verifyNonLiteralMemberArm(
            EffectChecker ec,
            TypedProgramTree tree,
            TypeDescriptor node,
            String methodName,
            TypedExpr arm,
            SourceSpan reportAt) {
        Type armType = arm.type();
        List<FunctionType> fns = new ArrayList<>();
        if (armType instanceof FunctionType tf) {
            fns.add(tf);
        } else if (armType instanceof Type.Overloaded ov) {
            fns.addAll(ov.alternatives());
        }
        for (FunctionType tf : fns) {
            int cid = tree.typingFacts().functionLiteralId(tf);
            CallableSummary sum = cid > 0 ? ec.summaries.get(cid) : null;
            if (sum == null) {
                sum = summaryFromFunctionType(tf);
            }
            int[] range = functionTypeArityRange(tf);
            verifyFor(ec, node, methodName, range[0], range[1], sum, reportAt, cid);
        }
    }

    private static void verifyInheritedMember(
            EffectChecker ec,
            TypedProgramTree tree,
            TypedTypeDecl td,
            TypeDescriptor node,
            TypeDescriptor iface,
            TypeDescriptor.Member m) {
        TypedTypeDecl ifaceDecl = tree.typeDeclByNodeId(iface.id);
        if (ifaceDecl != null) {
            TypedFieldDecl matched = null;
            for (TypedFieldDecl f : ifaceDecl.fields()) {
                if (m.name.equals(f.name())) {
                    matched = f;
                    break;
                }
            }
            if (matched != null && matched.initializer() != null) {
                List<Integer> cids = new ArrayList<>();
                TypedExpr v = CoreEffectAnalyzer.unwrapParens(matched.initializer());
                if (v instanceof TypedExpr.Lambda lam) {
                    cids.add(lam.callableId());
                } else if (v instanceof TypedExpr.OverloadLiteral ov) {
                    for (TypedExpr alt : ov.alternatives()) {
                        if (CoreEffectAnalyzer.unwrapParens(alt) instanceof TypedExpr.Lambda lam) {
                            cids.add(lam.callableId());
                        }
                    }
                }
                for (int cid : cids) {
                    CallableSummary sum = ec.summaries.get(cid);
                    TypedCallable fn = tree.callable(cid);
                    if (sum != null && fn != null) {
                        int[] range = callableArityRange(fn);
                        verifyFor(ec, node, m.name, range[0], range[1], sum, td.span(), cid);
                    }
                }
                return;
            }
        }
        if (m.hasFunction) {
            Type mt = ec.host.memberType(iface, m);
            List<FunctionType> fns = new ArrayList<>();
            if (mt instanceof FunctionType tf) {
                fns.add(tf);
            } else if (mt instanceof Type.Overloaded ov) {
                fns.addAll(ov.alternatives());
            }
            for (FunctionType tf : fns) {
                int[] range = functionTypeArityRange(tf);
                verifyFor(
                        ec,
                        node,
                        m.name,
                        range[0],
                        range[1],
                        summaryFromFunctionType(tf),
                        td.span(),
                        -1);
            }
        }
    }

    private static int[] functionTypeArityRange(FunctionType tf) {
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (CallableParam p : tf.parameters()) {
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

    private static CallableSummary summaryFromFunctionType(FunctionType tf) {
        int n = tf.parameters().size();
        boolean[] mutP = new boolean[n];
        boolean[] borrowP = new boolean[n];
        boolean[] uniqueP = new boolean[n];
        for (int i = 0; i < n; i++) {
            CallableParam p = tf.parameters().get(i);
            mutP[i] = p.mut();
            borrowP[i] = p.borrow();
            uniqueP[i] = p.unique();
        }
        return new CallableSummary(tf.effects(), mutP, borrowP, uniqueP);
    }

    private static int[] callableArityRange(TypedCallable fn) {
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (TypedParam p : fn.params()) {
            if (p.isRest()) {
                hasRest = true;
            } else {
                total++;
                if (!p.hasDefault()) {
                    min++;
                }
            }
        }
        return new int[] {min, hasRest ? Integer.MAX_VALUE : total};
    }

    static boolean isGuaranteedShallowInterfaceCall(
            EffectChecker ec, Type recvType, String methodName, int arity) {
        return recvType instanceof InstanceType inst
                && inst.descriptor().isInterface()
                && descriptorGuaranteesShallow(ec, inst.descriptor(), methodName, arity);
    }

    private static boolean descriptorGuaranteesShallow(
            EffectChecker ec, TypeDescriptor desc, String methodName, int arity) {
        if ("removeAt".equals(methodName)
                && arity == 1
                && desc.allOpenCollectionSpecs().contains(OpenCollectionSpec.LIST)) {
            return true;
        }
        Set<Class<?>> javaSupertypes = JavaEffectResolver.collectJavaSupertypes(desc);
        for (Class<?> root : javaSupertypes) {
            for (Class<?> owner : AxiomData.supertypesOf(root)) {
                AxiomData.MemberAxiom c =
                        ec.host.hostEffects().axiomRegistry().ownContract(owner, methodName, arity);
                if (c != null
                        && c.shallow()
                        && JavaEffectResolver.hasJavaMethodWithArity(owner, methodName, arity)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void verifyFor(
            EffectChecker ec,
            TypeDescriptor memberOf,
            String methodName,
            int minArity,
            int maxArity,
            CallableSummary verified,
            SourceSpan reportSite,
            int callableId) {
        if ("removeAt".equals(methodName)
                && minArity <= 1
                && maxArity >= 1
                && memberOf.allOpenCollectionSpecs().contains(OpenCollectionSpec.LIST)
                && !verified.effects().isIO()
                && verified.deepMutThis()) {
            report(
                    ec,
                    "Function removeAt violates shallow guarantee of axiom java.util.List.remove",
                    "axiom java.util.List.remove",
                    reportSite);
            return;
        }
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
                    c = ec.host.hostEffects().axiomRegistry().ownContract(owner, methodName, arity);
                }
                if (c != null
                        && JavaEffectResolver.hasJavaMethodWithArity(
                                c.ownerClass(), methodName, arity)
                        && checkContract(
                                ec, memberOf, reportSite, verified, c, methodName, callableId)) {
                    return;
                }
            }
        }
    }

    private static boolean report(
            EffectChecker ec, String message, String axiomLabel, SourceSpan at) {
        ec.host.effectDiagnostic(
                message, at, null, List.of(JavaTrustNotes.contract(axiomLabel)), null);
        return true;
    }

    private static boolean checkContract(
            EffectChecker ec,
            TypeDescriptor memberOf,
            SourceSpan fnSpan,
            CallableSummary verified,
            AxiomData.MemberAxiom contract,
            String methodName,
            int callableId) {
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
                return report(
                        ec,
                        prefixMsg + " violates pure guarantee of " + axiomLabel,
                        axiomLabel,
                        fnSpan);
            }
        } else if (required.isHermetic() && !actual.isHermetic()) {
            return report(
                    ec,
                    prefixMsg + " violates hermetic guarantee of " + axiomLabel,
                    axiomLabel,
                    fnSpan);
        }
        if (required.isDeterministic() && !actual.isDeterministic()) {
            violated =
                    report(
                            ec,
                            prefixMsg + " violates deterministic guarantee of " + axiomLabel,
                            axiomLabel,
                            fnSpan);
        }
        if (required.isNothrow() && !actual.isNothrow()) {
            ec.reportNothrowViolation(
                    prefixMsg + " violates nothrow guarantee of " + axiomLabel,
                    fnSpan,
                    ec.callableThrowSites.get(callableId),
                    JavaTrustNotes.contract(axiomLabel));
            violated = true;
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
                                    axiomLabel,
                                    fnSpan);
                }
            }
        }
        if (required.uniqueResult() && !actual.uniqueResult()) {
            violated =
                    report(
                            ec,
                            prefixMsg + " violates unique guarantee of " + axiomLabel,
                            axiomLabel,
                            fnSpan);
        }
        if (contract.borrowReceiver() && !actual.borrowThis()) {
            violated =
                    report(
                            ec,
                            prefixMsg + " violates borrow guarantee of " + axiomLabel,
                            axiomLabel,
                            fnSpan);
        }
        if (contract.shallow() && verified.deepMutThis()) {
            violated =
                    report(
                            ec,
                            prefixMsg + " violates shallow guarantee of " + axiomLabel,
                            axiomLabel,
                            fnSpan);
        }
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
                            axiomLabel,
                            fnSpan);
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
                violated =
                        report(
                                ec,
                                prefixMsg + " violates pure guarantee of " + axiomLabel,
                                axiomLabel,
                                fnSpan);
                break;
            }
            if (reqBorrow && !actualBorrowParams[i]) {
                violated =
                        report(
                                ec,
                                prefixMsg + " violates borrow guarantee of " + axiomLabel,
                                axiomLabel,
                                fnSpan);
                break;
            }
        }
        return violated;
    }

    private static boolean hasMutNextMethod(EffectChecker ec, TypeDescriptor memberOf) {
        if (memberOf == null) {
            return false;
        }
        TypeDescriptor.Member nextMember = ec.host.findMember(memberOf, "next");
        if (nextMember == null) {
            return false;
        }
        int cid = ec.host.memberCallableId(nextMember);
        if (cid > 0 && ec.summaries.containsKey(cid)) {
            return ec.summaries.get(cid).effects().mutThis();
        }
        Type mt = ec.host.memberType(memberOf, nextMember);
        if (mt instanceof FunctionType tf) {
            return tf.effects().mutThis();
        }
        return false;
    }
}
