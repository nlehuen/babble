package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.DimRoot;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;

/**
 * Checks {@code where} dimension constraints on dependent {@code record}, {@code class}, and {@code
 * interface} declarations, interface conformance, and constructor sites ({@code BIP079-D2}, {@code
 * BIP079-D6}, {@code BIP015-I4}).
 */
final class DependentRecordChecker {
    private DependentRecordChecker() {}

    /** A runtime {@code where} check recorded on a constructor call when not statically proved. */
    record RuntimeWhereCheck(DimExpr left, DimExpr right, String description) {}

    /**
     * Resolves {@code where} dimension constraints on a {@code record}, {@code class}, or {@code
     * interface} declaration and populates {@link TypeDescriptor#dimConstraints}.
     */
    static void resolveWhereConstraints(
            TypeChecker checker,
            TypeDescriptor desc,
            List<AstType.DimConstraint> whereConstraints,
            ScopeNode scope) {
        if (whereConstraints == null || whereConstraints.isEmpty()) {
            return;
        }
        List<DimConstraint> resolved = new ArrayList<>();
        List<TypeVar> classVars = checker.annotator.typeVarsOf(desc);
        checker.pathDims.pushDepHeader(desc);
        try {
            // Seed all known immutable members of desc into header frame so `where` can reference
            // them unqualified (`where H == Hkv * G`).
            for (TypeDescriptor.Member m : desc.members.values()) {
                if (m.isMutable() || m.isMethod()) {
                    continue;
                }
                Type mt = checker.pathDims.memberDeclaredTypeQuick(desc, m, Map.of());
                if (mt != null) {
                    checker.pathDims.bindDepHeaderField(m.name, mt);
                }
            }
            for (AstType.DimConstraint dc : whereConstraints) {
                DimExpr lhs =
                        TensorTypeAnnotations.resolveDimExpr(
                                checker.annotator, dc.left(), scope, classVars);
                DimExpr rhs =
                        TensorTypeAnnotations.resolveDimExpr(
                                checker.annotator, dc.right(), scope, classVars);
                if (lhs != null && rhs != null) {
                    resolved.add(new DimConstraint(lhs, rhs));
                }
            }
        } finally {
            checker.pathDims.popDepHeader();
        }
        desc.dimConstraints.clear();
        desc.dimConstraints.addAll(resolved);
    }

    /**
     * Verifies that an implementing class/record (or extending interface) satisfies all {@code
     * where} dimension constraints declared on {@code parentInst} ({@code BIP079-D2}).
     */
    static void checkInterfaceWhereConformance(
            TypeChecker checker, TypeDescriptor childDesc, InstanceType parentInst, AstNode site) {
        if (childDesc.isInterface()) {
            return;
        }
        TypeDescriptor parentDesc = parentInst.descriptor();
        List<DimConstraint> parentCons =
                PathDimResolver.collectAllDescriptorConstraints(parentDesc);
        if (parentCons.isEmpty()) {
            return;
        }
        Map<TypeVar, Type> env = checker.algebra.instanceEnv(parentInst);
        // Check only childDesc's OWN declared `where` constraints (plus any other non-parent
        // refinements), never inheriting parentDesc's own constraint tautologically!
        List<DimConstraint> childCons = new ArrayList<>(childDesc.dimConstraints);
        // Also add any refinements implied by parentInst
        for (Map.Entry<String, DimExpr> e : parentInst.dimRefinements().entrySet()) {
            childCons.add(
                    new DimConstraint(
                            new DimExpr.Path(new DimRoot.This(childDesc.id), List.of(e.getKey())),
                            e.getValue()));
        }
        for (DimConstraint dc : parentCons) {
            DimExpr lhs =
                    PathDimTransforms.substituteThisTypeId(
                            dc.left().substitute(env), parentDesc.id, childDesc.id);
            DimExpr rhs =
                    PathDimTransforms.substituteThisTypeId(
                            dc.right().substitute(env), parentDesc.id, childDesc.id);
            if (!DimAlgebra.areEquivalent(lhs, rhs, childCons)) {
                checker.warn(
                        "Dimension constraint failed: "
                                + childDesc.name
                                + " does not satisfy "
                                + parentDesc.name
                                + " constraint "
                                + dc.format(),
                        site);
            }
        }
    }

    /**
     * Substitutes {@link DimRoot.This} paths inside constructor parameters using actual arguments,
     * validates {@code where} constraints (hybrid static + runtime per {@code BIP079-D6}), and
     * synthesizes named {@code dimRefinements} on the constructed {@link InstanceType} ({@code
     * BIP079-D3}).
     */
    record DependentCtorResult(
            List<CallableParam> substitutedParams,
            Map<String, DimExpr> synthesizedRefinements,
            List<RuntimeWhereCheck> runtimeChecks) {}

    static DependentCtorResult prepareConstructorCall(
            TypeChecker checker,
            TypeDescriptor node,
            List<CallableParam> parameters,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx) {
        boolean hasDepParams = false;
        for (CallableParam p : parameters) {
            if (PathDimTransforms.hasAnyPath(p.type())) {
                hasDepParams = true;
                break;
            }
        }
        boolean hasWhere = !node.dimConstraints.isEmpty();
        boolean hasDimField = false;
        for (CallableParam p : parameters) {
            TypeDescriptor.Member m = node.members.get(p.name());
            if (Type.isDimCompatible(p.type()) && m != null && !m.isMutable()) {
                hasDimField = true;
                break;
            }
        }
        if (!hasDepParams && !hasWhere && !hasDimField) {
            return new DependentCtorResult(parameters, Map.of(), List.of());
        }

        // Map parameter name -> actual stable path or static DimExpr
        Map<String, DimExpr.Path> argPaths = new HashMap<>();
        Map<String, DimExpr> argDims = new HashMap<>();
        Map<String, DimExpr> refinements = new LinkedHashMap<>();
        for (int i = 0; i < arguments.size(); i++) {
            AstExpr.CallArg arg = arguments.get(i);
            if (arg.spread()) {
                continue;
            }
            int paramIdx = PathDimResolver.resolveArgParamIndex(parameters, arg, i);
            if (paramIdx < 0) {
                continue;
            }
            CallableParam p = parameters.get(paramIdx);
            DimExpr.Path sp = checker.pathDims.exprToStablePath(arg.value());
            if (sp != null) {
                argPaths.put(p.name(), sp);
            }
            DimExpr de = checker.pathDims.exprToDimExpr(arg.value());
            if (de != null) {
                argDims.put(p.name(), de);
                TypeDescriptor.Member m = node.members.get(p.name());
                if (Type.isDimCompatible(p.type()) && m != null && !m.isMutable()) {
                    refinements.put(p.name(), DimAlgebra.simplify(de));
                }
            }
        }

        // Substitute `This(node.id)` inside subsequent parameter types!
        List<CallableParam> substituted = parameters;
        if (hasDepParams) {
            substituted = new ArrayList<>(parameters.size());
            for (CallableParam p : parameters) {
                Type pt = p.type();
                if (PathDimTransforms.hasAnyPath(pt)) {
                    pt = substituteCtorThis(pt, node.id, argPaths, argDims);
                }
                substituted.add(p.withType(pt));
            }
        }

        // Evaluate `where` constraints: static error if provably false, elided if statically
        // proved, runtime check if dynamic (BIP079-D6).
        List<RuntimeWhereCheck> runtimeChecks = new ArrayList<>();
        if (hasWhere) {
            List<DimConstraint> active = checker.activeDimConstraints();
            for (DimConstraint dc : node.dimConstraints) {
                DimExpr lhs = substituteCtorThisDim(dc.left(), node.id, argPaths, argDims);
                DimExpr rhs = substituteCtorThisDim(dc.right(), node.id, argPaths, argDims);
                if (!lhs.hasDyn() && !rhs.hasDyn()) {
                    if (DimAlgebra.areEquivalent(lhs, rhs, active)) {
                        continue; // Statically proven! Zero runtime cost, stays nothrow!
                    }
                    var lc = DimAlgebra.tryConstEval(lhs);
                    var rc = DimAlgebra.tryConstEval(rhs);
                    if (lc.isPresent() && rc.isPresent() && lc.getAsLong() != rc.getAsLong()) {
                        checker.warn(
                                "Dimension constraint failed: expected "
                                        + dc.format()
                                        + ", got "
                                        + lc.getAsLong()
                                        + " == "
                                        + rc.getAsLong(),
                                ctx);
                        continue;
                    }
                }
                runtimeChecks.add(new RuntimeWhereCheck(dc.left(), dc.right(), dc.format()));
            }
        }

        return new DependentCtorResult(
                substituted,
                refinements.isEmpty() ? Map.of() : refinements,
                runtimeChecks.isEmpty() ? List.of() : List.copyOf(runtimeChecks));
    }

    private static Type substituteCtorThis(
            Type type,
            String typeId,
            Map<String, DimExpr.Path> argPaths,
            Map<String, DimExpr> argDims) {
        return PathDimTransforms.mapDimsInType(
                type, d -> substituteCtorThisDim(d, typeId, argPaths, argDims));
    }

    private static DimExpr substituteCtorThisDim(
            DimExpr dim,
            String typeId,
            Map<String, DimExpr.Path> argPaths,
            Map<String, DimExpr> argDims) {
        return dim.mapLeaf(leaf -> {
            if (leaf instanceof DimExpr.Path p
                    && p.root() instanceof DimRoot.This th
                    && th.typeId().equals(typeId)
                    && !p.fields().isEmpty()) {
                String head = p.fields().getFirst();
                List<String> tail = p.fields().subList(1, p.fields().size());
                if (tail.isEmpty() && argDims.containsKey(head)) {
                    return argDims.get(head);
                }
                DimExpr.Path base = argPaths.get(head);
                if (base != null) {
                    return base.appendAll(tail);
                }
                return TensorShape.DYN_DIM;
            }
            return leaf;
        });
    }
}
