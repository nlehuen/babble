package org.babblelang.analysis.typed;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimRoot;
import org.babblelang.analysis.model.Type;

/**
 * AST-free side facts computed during typing and consumed by {@code EffectChecker}, {@code
 * LoweringAnalyzer}, {@code DispatchTargetDeriver}, and {@code HirBuilder} ({@code BIP053-I1}).
 */
public final class TypedTypingFacts {
    public static final TypedTypingFacts EMPTY =
            new TypedTypingFacts(
                    Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                    Set.of(), Set.of(), Map.of(), Map.of(), Map.of());

    private final Map<Integer, Object> resolvedLiterals;
    private final Map<Integer, String> exprCallChecks;
    private final Map<Integer, LoweringTargets.JavaSamTarget> exprSamTargets;
    private final Map<Integer, LoweringTargets.OverloadSelection> exprOverloadSelections;
    private final Map<Integer, TypedOverloadResolution> resolvedOverloadCalls;
    private final Map<Integer, PrimitiveKind> resolvedRestKinds;
    private final Map<Integer, LoweringTargets.SpreadAdapt[]> resolvedSpreadAdapts;
    private final Map<Type.Function, Integer> functionLiteralIds;
    private final Set<Integer> moduleImportNodeIds;
    private final Set<Integer> nonCyclicStaticImportNodeIds;
    private final Map<Integer, ModuleDescriptor> staticImportedModules;
    private final Map<Integer, LoweringTargets.JavaFieldTarget> exprJavaFieldTargets;
    private final Map<Integer, TypedExpr> exprByNodeId;
    private final List<DimConstraint> activeDimConstraints;
    private final Map<BindingId, DimRoot> bindingDimRoots;

    public TypedTypingFacts(
            Map<Integer, Object> resolvedLiterals,
            Map<Integer, String> exprCallChecks,
            Map<Integer, LoweringTargets.JavaSamTarget> exprSamTargets,
            Map<Integer, LoweringTargets.OverloadSelection> exprOverloadSelections,
            Map<Integer, TypedOverloadResolution> resolvedOverloadCalls,
            Map<Integer, PrimitiveKind> resolvedRestKinds,
            Map<Integer, LoweringTargets.SpreadAdapt[]> resolvedSpreadAdapts,
            Map<Type.Function, Integer> functionLiteralIds,
            Set<Integer> moduleImportNodeIds,
            Set<Integer> nonCyclicStaticImportNodeIds,
            Map<Integer, ModuleDescriptor> staticImportedModules,
            Map<Integer, LoweringTargets.JavaFieldTarget> exprJavaFieldTargets,
            Map<Integer, TypedExpr> exprByNodeId) {
        this(
                resolvedLiterals,
                exprCallChecks,
                exprSamTargets,
                exprOverloadSelections,
                resolvedOverloadCalls,
                resolvedRestKinds,
                resolvedSpreadAdapts,
                functionLiteralIds,
                moduleImportNodeIds,
                nonCyclicStaticImportNodeIds,
                staticImportedModules,
                exprJavaFieldTargets,
                exprByNodeId,
                List.of(),
                Map.of());
    }

    public TypedTypingFacts(
            Map<Integer, Object> resolvedLiterals,
            Map<Integer, String> exprCallChecks,
            Map<Integer, LoweringTargets.JavaSamTarget> exprSamTargets,
            Map<Integer, LoweringTargets.OverloadSelection> exprOverloadSelections,
            Map<Integer, TypedOverloadResolution> resolvedOverloadCalls,
            Map<Integer, PrimitiveKind> resolvedRestKinds,
            Map<Integer, LoweringTargets.SpreadAdapt[]> resolvedSpreadAdapts,
            Map<Type.Function, Integer> functionLiteralIds,
            Set<Integer> moduleImportNodeIds,
            Set<Integer> nonCyclicStaticImportNodeIds,
            Map<Integer, ModuleDescriptor> staticImportedModules,
            Map<Integer, LoweringTargets.JavaFieldTarget> exprJavaFieldTargets,
            Map<Integer, TypedExpr> exprByNodeId,
            List<DimConstraint> activeDimConstraints) {
        this(
                resolvedLiterals,
                exprCallChecks,
                exprSamTargets,
                exprOverloadSelections,
                resolvedOverloadCalls,
                resolvedRestKinds,
                resolvedSpreadAdapts,
                functionLiteralIds,
                moduleImportNodeIds,
                nonCyclicStaticImportNodeIds,
                staticImportedModules,
                exprJavaFieldTargets,
                exprByNodeId,
                activeDimConstraints,
                Map.of());
    }

    public TypedTypingFacts(
            Map<Integer, Object> resolvedLiterals,
            Map<Integer, String> exprCallChecks,
            Map<Integer, LoweringTargets.JavaSamTarget> exprSamTargets,
            Map<Integer, LoweringTargets.OverloadSelection> exprOverloadSelections,
            Map<Integer, TypedOverloadResolution> resolvedOverloadCalls,
            Map<Integer, PrimitiveKind> resolvedRestKinds,
            Map<Integer, LoweringTargets.SpreadAdapt[]> resolvedSpreadAdapts,
            Map<Type.Function, Integer> functionLiteralIds,
            Set<Integer> moduleImportNodeIds,
            Set<Integer> nonCyclicStaticImportNodeIds,
            Map<Integer, ModuleDescriptor> staticImportedModules,
            Map<Integer, LoweringTargets.JavaFieldTarget> exprJavaFieldTargets,
            Map<Integer, TypedExpr> exprByNodeId,
            List<DimConstraint> activeDimConstraints,
            Map<BindingId, DimRoot> bindingDimRoots) {
        this.resolvedLiterals = copyMap(resolvedLiterals);
        this.exprCallChecks = copyMap(exprCallChecks);
        this.exprSamTargets = copyMap(exprSamTargets);
        this.exprOverloadSelections = copyMap(exprOverloadSelections);
        this.resolvedOverloadCalls = copyMap(resolvedOverloadCalls);
        this.resolvedRestKinds = copyMap(resolvedRestKinds);
        this.resolvedSpreadAdapts = copyMap(resolvedSpreadAdapts);
        if (functionLiteralIds == null || functionLiteralIds.isEmpty()) {
            this.functionLiteralIds = Map.of();
        } else {
            IdentityHashMap<Type.Function, Integer> idMap =
                    new IdentityHashMap<>(functionLiteralIds);
            this.functionLiteralIds = Collections.unmodifiableMap(idMap);
        }
        this.moduleImportNodeIds =
                moduleImportNodeIds == null || moduleImportNodeIds.isEmpty()
                        ? Set.of()
                        : Collections.unmodifiableSet(new HashSet<>(moduleImportNodeIds));
        this.nonCyclicStaticImportNodeIds =
                nonCyclicStaticImportNodeIds == null || nonCyclicStaticImportNodeIds.isEmpty()
                        ? Set.of()
                        : Collections.unmodifiableSet(new HashSet<>(nonCyclicStaticImportNodeIds));
        this.staticImportedModules = copyMap(staticImportedModules);
        this.exprJavaFieldTargets = copyMap(exprJavaFieldTargets);
        this.exprByNodeId = copyMap(exprByNodeId);
        this.activeDimConstraints =
                activeDimConstraints == null || activeDimConstraints.isEmpty()
                        ? List.of()
                        : List.copyOf(activeDimConstraints);
        this.bindingDimRoots = copyMap(bindingDimRoots);
    }

    public List<DimConstraint> activeDimConstraints() {
        return activeDimConstraints;
    }

    public Map<BindingId, DimRoot> bindingDimRoots() {
        return bindingDimRoots;
    }

    private static <K, V> Map<K, V> copyMap(Map<K, V> src) {
        return src == null || src.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new HashMap<>(src));
    }

    public Map<Integer, Object> resolvedLiterals() {
        return resolvedLiterals;
    }

    public Map<Integer, String> exprCallChecks() {
        return exprCallChecks;
    }

    public Map<Integer, LoweringTargets.JavaSamTarget> exprSamTargets() {
        return exprSamTargets;
    }

    public Map<Integer, LoweringTargets.OverloadSelection> exprOverloadSelections() {
        return exprOverloadSelections;
    }

    public Map<Integer, TypedOverloadResolution> resolvedOverloadCalls() {
        return resolvedOverloadCalls;
    }

    public TypedOverloadResolution resolvedOverloadCall(int nodeId) {
        return resolvedOverloadCalls.get(nodeId);
    }

    public PrimitiveKind resolvedRestKind(int nodeId) {
        return resolvedRestKinds.get(nodeId);
    }

    public LoweringTargets.SpreadAdapt[] resolvedSpreadAdapts(int nodeId) {
        return resolvedSpreadAdapts.get(nodeId);
    }

    public int functionLiteralId(Type.Function fn) {
        return fn != null ? functionLiteralIds.getOrDefault(fn, -1) : -1;
    }

    public boolean isModuleImportCall(int nodeId) {
        return moduleImportNodeIds.contains(nodeId);
    }

    public boolean isNonCyclicStaticImportCall(int nodeId) {
        return nonCyclicStaticImportNodeIds.contains(nodeId);
    }

    public ModuleDescriptor staticImportedModule(int nodeId) {
        return staticImportedModules.get(nodeId);
    }

    public LoweringTargets.JavaFieldTarget exprJavaFieldTarget(int nodeId) {
        return exprJavaFieldTargets.get(nodeId);
    }

    public TypedExpr exprByNodeId(int nodeId) {
        return exprByNodeId.get(nodeId);
    }
}
