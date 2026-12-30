package org.babblelang.analysis.typed;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.Type;
import org.babblelang.common.ClassShape;

/**
 * AST-free lowering, dispatch, hierarchy, effect, and tail-call facts attached to a {@link
 * TypedProgramTree} and consumed directly by {@code HirBuilder} ({@code BIP053-I1}).
 *
 * <p>Keyed exclusively by {@code typedNodeId}, {@code patternId}, {@code catchId}, {@code
 * callableId}, {@code typeDeclId}, and {@link BindingId} — zero {@code ParserRuleContext} or {@code
 * ScopeAnalysis} references.
 */
public final class TypedLoweringData {
    /**
     * AST-free overload call alternative target (mirrors {@code CallMetadata.OverloadCallTarget}).
     */
    public record OverloadCallTarget(
            int altIndex,
            String signatureKey,
            boolean exactSet,
            int directCallableId,
            LoweringTargets.FunctionSignature signature,
            LoweringTargets.ArgumentBinding binding) {}

    public record OverloadSplitBranch(
            List<LoweringTargets.OverloadSplitCheck> checks,
            OverloadCallTarget target,
            PrimitiveKind resultKind) {}

    public record OverloadDispatchTarget(
            OverloadCallTarget direct,
            List<OverloadSplitBranch> splitBranches,
            PrimitiveKind resultKind) {
        public boolean isSplit() {
            return splitBranches != null && !splitBranches.isEmpty();
        }
    }

    private static <K, V> void putNonNull(Map<K, V> map, K key, V value) {
        if (key != null && value != null) {
            map.put(key, value);
        }
    }

    private static <K> void putPrimitive(Map<K, PrimitiveKind> map, K key, PrimitiveKind kind) {
        if (key != null && kind != null && kind != PrimitiveKind.NONE) {
            map.put(key, kind);
        }
    }

    private static <K> void putWiden(Map<K, Integer> map, K key, int rank) {
        if (key != null && rank >= 1 && rank <= 5) {
            map.merge(key, rank, Math::max);
        }
    }

    private static <K, E> void putNonEmptyList(Map<K, List<E>> map, K key, List<E> list) {
        if (list != null && !list.isEmpty()) {
            map.put(key, List.copyOf(list));
        }
    }

    // Expression-level facts (keyed by TypedExpr.nodeId())
    private final Map<Integer, PrimitiveKind> exprKinds = new HashMap<>();
    private final Set<Integer> exprDeeplyImmutable = new HashSet<>();
    private final Set<Integer> exprValueIdentity = new HashSet<>();
    private final Set<Integer> exprNonNull = new HashSet<>();
    private final Set<Integer> exprStrings = new HashSet<>();
    private final Set<Integer> exprEnums = new HashSet<>();
    private final Set<Integer> exprFrozen = new HashSet<>();
    private final Set<Integer> exprUnique = new HashSet<>();
    private final Set<Integer> logicRightNarrowed = new HashSet<>();
    private List<LoweringTargets.WasmImportSpec> wasmImports = List.of();
    private final Map<Integer, Integer> numericWidenings = new HashMap<>();
    private final Map<Integer, Object> resolvedLiterals = new HashMap<>();
    private final Map<Integer, String> checkedTypes = new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaSamTarget> samTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaSamTarget> forElemSamTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaSamTarget> asSamTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.IsTarget> isTargets = new HashMap<>();
    private final Map<Integer, List<LoweringTargets.IsTarget>> isIntersectionTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.IsTarget> asTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.RangeTarget> rangeTargets = new HashMap<>();
    private final Map<Integer, TypedExpr.TypedCountedRange> countedRangeSources = new HashMap<>();
    private final Map<Integer, LoweringTargets.ForLoopTarget> forLoopTargets = new HashMap<>();
    private final Set<Integer> indexedListFors = new HashSet<>();
    private final Map<Integer, LoweringTargets.ThrowTarget> throwTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.DefTarget> defTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaCallTarget> javaCallTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaConstructorTarget> javaConstructorTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaFieldTarget> javaFieldTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.InterfaceCallTarget> interfaceCallTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.DirectMethodTarget> directMethodTargets =
            new HashMap<>();
    private final Map<Integer, Integer> directMethodCallableIds = new HashMap<>();
    private final Map<Integer, LoweringTargets.ModuleExportTarget> moduleExportTargets =
            new HashMap<>();
    private final Set<Integer> publicStaticDefSelects = new HashSet<>();
    private final Map<Integer, LoweringTargets.ClassFieldTarget> classFieldTargets =
            new HashMap<>();
    private final Map<Integer, String> builtinOwnershipCalls = new HashMap<>();
    private final Map<Integer, LoweringTargets.RecordNewTarget> recordNewTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.ExportedFunctionTarget> externalFunctionTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.ArrayCreationTarget> arrayCreationTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.ArrayOpTarget> arrayOpTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.SliceOpTarget> sliceOpTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.MembershipTarget> exprMembershipTargets =
            new HashMap<>();
    private final Map<Integer, org.babblelang.analysis.model.TensorCallPlan> tensorPlans =
            new HashMap<>();
    private final Map<Integer, org.babblelang.analysis.model.SeqCallPlan> seqPlans =
            new HashMap<>();
    private final Map<Integer, Type.Tensor> forElemTensorCoercions = new HashMap<>();
    private final Set<Integer> uniqueTensorCoercions = new HashSet<>();
    private final Map<Integer, org.babblelang.analysis.model.AutogradPlan> autogradPlans =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.FunctionSignature> babbleCallSignatures =
            new HashMap<>();
    private final Map<Integer, Integer> babbleCallTargets = new HashMap<>();
    private final Set<Integer> staticMethodDirectCalls = new HashSet<>();
    private final Map<Integer, LoweringTargets.ArgumentBinding> argumentBindings = new HashMap<>();
    private final Map<Integer, LoweringTargets.SpreadAdapt[]> spreadAdapts = new HashMap<>();
    private final Map<Integer, LoweringTargets.OverloadSelection> overloadSelections =
            new HashMap<>();
    private final Map<Integer, OverloadDispatchTarget> overloadDispatches = new HashMap<>();
    private final Map<Integer, List<LoweringTargets.OverloadAltMetaInfo>> overloadMetas =
            new HashMap<>();
    private final Set<Integer> matchExhaustive = new HashSet<>();
    private final Map<Integer, Integer> thisFieldInitMembers = new HashMap<>();
    private final Set<Integer> selfTailCalls = new HashSet<>();
    private final Set<Integer> definitelyDefinedExprs = new HashSet<>();
    private final Set<Integer> tryFinallyNothrow = new HashSet<>();
    private final Map<Integer, EffectSet> callEffects = new HashMap<>();
    private final Map<Integer, EffectSet> forEffects = new HashMap<>();

    // Catch-clause facts (keyed by TypedCatch.catchId())
    private final Map<Integer, LoweringTargets.CatchTarget> catchTargets = new HashMap<>();

    // Pattern-level facts (keyed by TypedPattern.patternId())
    private final Map<Integer, LoweringTargets.PatternConst> patternConsts = new HashMap<>();
    private final Map<Integer, LoweringTargets.PatternTypeTarget> patternTypeTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.MembershipTarget> patternMembershipTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.RecordDestructureTarget> recordDestructures =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.SequenceDestructureTarget> seqDestructures =
            new HashMap<>();
    private final Map<Integer, PrimitiveKind> relationalScrutineeKinds = new HashMap<>();

    // Callable-level facts (keyed by TypedCallable.id())
    private final Map<Integer, EffectSet> callableEffects = new HashMap<>();
    private final Map<Integer, EffectSet> frontEndCallableEffects = new HashMap<>();
    private final Map<Integer, List<ThrowSite>> callableThrowSites = new HashMap<>();
    private final Map<Integer, Integer> hirFnToCallableId = new HashMap<>();
    private final Map<Integer, PrimitiveKind> callableReturnKinds = new HashMap<>();
    private final Map<Integer, String> callableCheckedTypes = new HashMap<>();

    // Binding-level facts (keyed by BindingId)
    private final Map<BindingId, PrimitiveKind> bindingKinds = new HashMap<>();
    private final Map<BindingId, String> bindingCheckedTypes = new HashMap<>();
    private final Map<BindingId, Integer> bindingWidenRanks = new HashMap<>();
    private final Map<BindingId, LoweringTargets.JavaSamTarget> bindingSamTargets = new HashMap<>();
    private final Map<BindingId, LoweringTargets.ParamOwnership> paramOwnerships = new HashMap<>();
    private final Set<BindingId> definitelyDefinedBindings = new HashSet<>();

    // Type-declaration facts (keyed by TypedTypeDecl.id() or TypeNode.id())
    private final Map<Integer, ClassShape> shapes = new HashMap<>();
    private final Set<Integer> allDefFieldsFinalSafeTypes = new HashSet<>();
    private final Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies = new HashMap<>();
    private final Map<Integer, List<Class<?>>> javaInterfaces = new HashMap<>();

    public void setExprKind(int nodeId, PrimitiveKind kind) {
        putPrimitive(exprKinds, nodeId, kind);
    }

    public PrimitiveKind exprKind(int nodeId) {
        return exprKinds.getOrDefault(nodeId, PrimitiveKind.NONE);
    }

    public void markExprDeeplyImmutable(int nodeId) {
        exprDeeplyImmutable.add(nodeId);
    }

    public boolean isExprDeeplyImmutable(int nodeId) {
        return exprDeeplyImmutable.contains(nodeId);
    }

    public void markExprValueIdentity(int nodeId) {
        exprValueIdentity.add(nodeId);
    }

    public boolean isExprValueIdentity(int nodeId) {
        return exprValueIdentity.contains(nodeId);
    }

    public void markExprNonNull(int nodeId) {
        exprNonNull.add(nodeId);
    }

    public boolean isExprNonNull(int nodeId) {
        return exprNonNull.contains(nodeId);
    }

    public void markExprString(int nodeId) {
        exprStrings.add(nodeId);
    }

    public boolean isExprString(int nodeId) {
        return exprStrings.contains(nodeId);
    }

    public void markExprEnum(int nodeId) {
        exprEnums.add(nodeId);
    }

    public boolean isExprEnum(int nodeId) {
        return exprEnums.contains(nodeId);
    }

    public void markExprFrozen(int nodeId) {
        exprFrozen.add(nodeId);
    }

    public boolean isExprFrozen(int nodeId) {
        return exprFrozen.contains(nodeId);
    }

    public void markExprUnique(int nodeId) {
        exprUnique.add(nodeId);
    }

    public boolean isExprUnique(int nodeId) {
        return exprUnique.contains(nodeId);
    }

    public void markLogicRightNarrowed(int nodeId) {
        logicRightNarrowed.add(nodeId);
    }

    public boolean isLogicRightNarrowed(int nodeId) {
        return logicRightNarrowed.contains(nodeId);
    }

    public void setWasmImports(List<LoweringTargets.WasmImportSpec> imports) {
        this.wasmImports = TypedTreeWalk.copyList(imports);
    }

    public List<LoweringTargets.WasmImportSpec> wasmImports() {
        return wasmImports;
    }

    public void setNumericWidening(int nodeId, int rank) {
        putWiden(numericWidenings, nodeId, rank);
    }

    public int numericWidening(int nodeId) {
        return numericWidenings.getOrDefault(nodeId, 0);
    }

    public void setResolvedLiteral(int nodeId, Object value) {
        putNonNull(resolvedLiterals, nodeId, value);
    }

    public Object resolvedLiteral(int nodeId) {
        return resolvedLiterals.get(nodeId);
    }

    public void setCheckedType(int nodeId, String descriptor) {
        putNonNull(checkedTypes, nodeId, descriptor);
    }

    public String checkedType(int nodeId) {
        return checkedTypes.get(nodeId);
    }

    public void setSamTarget(int nodeId, LoweringTargets.JavaSamTarget target) {
        putNonNull(samTargets, nodeId, target);
    }

    public LoweringTargets.JavaSamTarget samTarget(int nodeId) {
        return samTargets.get(nodeId);
    }

    public void setForElemSamTarget(int nodeId, LoweringTargets.JavaSamTarget target) {
        putNonNull(forElemSamTargets, nodeId, target);
    }

    public LoweringTargets.JavaSamTarget forElemSamTarget(int nodeId) {
        return forElemSamTargets.get(nodeId);
    }

    public void setAsSamTarget(int nodeId, LoweringTargets.JavaSamTarget target) {
        putNonNull(asSamTargets, nodeId, target);
    }

    public LoweringTargets.JavaSamTarget asSamTarget(int nodeId) {
        return asSamTargets.get(nodeId);
    }

    public void setIsTarget(int nodeId, LoweringTargets.IsTarget target) {
        putNonNull(isTargets, nodeId, target);
    }

    public LoweringTargets.IsTarget isTarget(int nodeId) {
        return isTargets.get(nodeId);
    }

    public void setIsIntersectionTargets(int nodeId, List<LoweringTargets.IsTarget> targets) {
        putNonEmptyList(isIntersectionTargets, nodeId, targets);
    }

    public List<LoweringTargets.IsTarget> isIntersectionTargets(int nodeId) {
        return isIntersectionTargets.getOrDefault(nodeId, List.of());
    }

    public void setAsTarget(int nodeId, LoweringTargets.IsTarget target) {
        putNonNull(asTargets, nodeId, target);
    }

    public LoweringTargets.IsTarget asTarget(int nodeId) {
        return asTargets.get(nodeId);
    }

    public void setRangeTarget(int nodeId, LoweringTargets.RangeTarget target) {
        putNonNull(rangeTargets, nodeId, target);
    }

    public LoweringTargets.RangeTarget rangeTarget(int nodeId) {
        return rangeTargets.get(nodeId);
    }

    public void setCountedRangeSource(int nodeId, TypedExpr.TypedCountedRange range) {
        putNonNull(countedRangeSources, nodeId, range);
    }

    public TypedExpr.TypedCountedRange countedRangeSource(int nodeId) {
        return countedRangeSources.get(nodeId);
    }

    public void setForLoopTarget(int nodeId, LoweringTargets.ForLoopTarget target) {
        putNonNull(forLoopTargets, nodeId, target);
    }

    public LoweringTargets.ForLoopTarget forLoopTarget(int nodeId) {
        return forLoopTargets.get(nodeId);
    }

    public void markIndexedListFor(int nodeId) {
        indexedListFors.add(nodeId);
    }

    public boolean isIndexedListFor(int nodeId) {
        return indexedListFors.contains(nodeId);
    }

    public void setThrowTarget(int nodeId, LoweringTargets.ThrowTarget target) {
        putNonNull(throwTargets, nodeId, target);
    }

    public LoweringTargets.ThrowTarget throwTarget(int nodeId) {
        return throwTargets.get(nodeId);
    }

    public void setCatchTarget(int catchId, LoweringTargets.CatchTarget target) {
        putNonNull(catchTargets, catchId, target);
    }

    public LoweringTargets.CatchTarget catchTarget(int catchId) {
        return catchTargets.get(catchId);
    }

    public void setDefTarget(int nodeId, LoweringTargets.DefTarget target) {
        putNonNull(defTargets, nodeId, target);
    }

    public LoweringTargets.DefTarget defTarget(int nodeId) {
        return defTargets.get(nodeId);
    }

    public void setJavaCallTarget(int nodeId, LoweringTargets.JavaCallTarget target) {
        putNonNull(javaCallTargets, nodeId, target);
    }

    public LoweringTargets.JavaCallTarget javaCallTarget(int nodeId) {
        return javaCallTargets.get(nodeId);
    }

    public void setJavaConstructorTarget(int nodeId, LoweringTargets.JavaConstructorTarget target) {
        putNonNull(javaConstructorTargets, nodeId, target);
    }

    public LoweringTargets.JavaConstructorTarget javaConstructorTarget(int nodeId) {
        return javaConstructorTargets.get(nodeId);
    }

    public void setJavaFieldTarget(int nodeId, LoweringTargets.JavaFieldTarget target) {
        putNonNull(javaFieldTargets, nodeId, target);
    }

    public LoweringTargets.JavaFieldTarget javaFieldTarget(int nodeId) {
        return javaFieldTargets.get(nodeId);
    }

    public void setInterfaceCallTarget(int nodeId, LoweringTargets.InterfaceCallTarget target) {
        putNonNull(interfaceCallTargets, nodeId, target);
    }

    public LoweringTargets.InterfaceCallTarget interfaceCallTarget(int nodeId) {
        return interfaceCallTargets.get(nodeId);
    }

    public void setDirectMethodTarget(int nodeId, LoweringTargets.DirectMethodTarget target) {
        putNonNull(directMethodTargets, nodeId, target);
    }

    public LoweringTargets.DirectMethodTarget directMethodTarget(int nodeId) {
        return directMethodTargets.get(nodeId);
    }

    public void setDirectMethodCallableId(int nodeId, int callableId) {
        if (callableId > 0) {
            directMethodCallableIds.put(nodeId, callableId);
        }
    }

    public int directMethodCallableId(int nodeId) {
        return directMethodCallableIds.getOrDefault(nodeId, -1);
    }

    public void setModuleExportTarget(int nodeId, LoweringTargets.ModuleExportTarget target) {
        putNonNull(moduleExportTargets, nodeId, target);
    }

    public LoweringTargets.ModuleExportTarget moduleExportTarget(int nodeId) {
        return moduleExportTargets.get(nodeId);
    }

    public void markPublicStaticDefSelect(int nodeId) {
        publicStaticDefSelects.add(nodeId);
    }

    public boolean isPublicStaticDefSelect(int nodeId) {
        return publicStaticDefSelects.contains(nodeId);
    }

    public void setClassFieldTarget(int nodeId, LoweringTargets.ClassFieldTarget target) {
        putNonNull(classFieldTargets, nodeId, target);
    }

    public LoweringTargets.ClassFieldTarget classFieldTarget(int nodeId) {
        return classFieldTargets.get(nodeId);
    }

    public void setBuiltinOwnershipCall(int nodeId, String builtin) {
        putNonNull(builtinOwnershipCalls, nodeId, builtin);
    }

    public String builtinOwnershipCall(int nodeId) {
        return builtinOwnershipCalls.get(nodeId);
    }

    public void setRecordNewTarget(int nodeId, LoweringTargets.RecordNewTarget target) {
        putNonNull(recordNewTargets, nodeId, target);
    }

    public LoweringTargets.RecordNewTarget recordNewTarget(int nodeId) {
        return recordNewTargets.get(nodeId);
    }

    public void setExternalFunctionTarget(int nodeId, LoweringTargets.ExportedFunctionTarget ext) {
        putNonNull(externalFunctionTargets, nodeId, ext);
    }

    public LoweringTargets.ExportedFunctionTarget externalFunctionTarget(int nodeId) {
        return externalFunctionTargets.get(nodeId);
    }

    public void setArrayCreationTarget(int nodeId, LoweringTargets.ArrayCreationTarget target) {
        putNonNull(arrayCreationTargets, nodeId, target);
    }

    public LoweringTargets.ArrayCreationTarget arrayCreationTarget(int nodeId) {
        return arrayCreationTargets.get(nodeId);
    }

    public void setArrayOpTarget(int nodeId, LoweringTargets.ArrayOpTarget target) {
        putNonNull(arrayOpTargets, nodeId, target);
    }

    public LoweringTargets.ArrayOpTarget arrayOpTarget(int nodeId) {
        return arrayOpTargets.get(nodeId);
    }

    public void setSliceOpTarget(int nodeId, LoweringTargets.SliceOpTarget target) {
        putNonNull(sliceOpTargets, nodeId, target);
    }

    public LoweringTargets.SliceOpTarget sliceOpTarget(int nodeId) {
        return sliceOpTargets.get(nodeId);
    }

    public void setExprMembershipTarget(int nodeId, LoweringTargets.MembershipTarget target) {
        putNonNull(exprMembershipTargets, nodeId, target);
    }

    public LoweringTargets.MembershipTarget exprMembershipTarget(int nodeId) {
        return exprMembershipTargets.get(nodeId);
    }

    public void setBabbleCallTarget(
            int nodeId, int targetCallableId, LoweringTargets.FunctionSignature signature) {
        if (targetCallableId > 0) {
            babbleCallTargets.put(nodeId, targetCallableId);
        }
        putNonNull(babbleCallSignatures, nodeId, signature);
    }

    public int babbleCallTarget(int nodeId) {
        return babbleCallTargets.getOrDefault(nodeId, -1);
    }

    public LoweringTargets.FunctionSignature babbleCallSignature(int nodeId) {
        return babbleCallSignatures.get(nodeId);
    }

    public void setArgumentBinding(int nodeId, LoweringTargets.ArgumentBinding binding) {
        putNonNull(argumentBindings, nodeId, binding);
    }

    public LoweringTargets.ArgumentBinding argumentBinding(int nodeId) {
        return argumentBindings.get(nodeId);
    }

    public void setSpreadAdapts(int nodeId, LoweringTargets.SpreadAdapt[] adapts) {
        putNonNull(spreadAdapts, nodeId, adapts);
    }

    public LoweringTargets.SpreadAdapt[] spreadAdapts(int nodeId) {
        return spreadAdapts.get(nodeId);
    }

    public void setOverloadSelection(int nodeId, LoweringTargets.OverloadSelection selection) {
        putNonNull(overloadSelections, nodeId, selection);
    }

    public LoweringTargets.OverloadSelection overloadSelection(int nodeId) {
        return overloadSelections.get(nodeId);
    }

    public void setOverloadDispatch(int nodeId, OverloadDispatchTarget target) {
        putNonNull(overloadDispatches, nodeId, target);
    }

    public OverloadDispatchTarget overloadDispatch(int nodeId) {
        return overloadDispatches.get(nodeId);
    }

    public void setOverloadMetas(int nodeId, List<LoweringTargets.OverloadAltMetaInfo> metas) {
        putNonEmptyList(overloadMetas, nodeId, metas);
    }

    public List<LoweringTargets.OverloadAltMetaInfo> overloadMetas(int nodeId) {
        return overloadMetas.getOrDefault(nodeId, List.of());
    }

    public void markMatchExhaustive(int nodeId) {
        matchExhaustive.add(nodeId);
    }

    public boolean isMatchExhaustive(int nodeId) {
        return matchExhaustive.contains(nodeId);
    }

    public void setPatternConst(int patternId, LoweringTargets.PatternConst constant) {
        putNonNull(patternConsts, patternId, constant);
    }

    public LoweringTargets.PatternConst patternConst(int patternId) {
        return patternConsts.get(patternId);
    }

    public void setPatternTypeTarget(int patternId, LoweringTargets.PatternTypeTarget target) {
        putNonNull(patternTypeTargets, patternId, target);
    }

    public LoweringTargets.PatternTypeTarget patternTypeTarget(int patternId) {
        return patternTypeTargets.get(patternId);
    }

    public void setPatternMembershipTarget(int patternId, LoweringTargets.MembershipTarget target) {
        putNonNull(patternMembershipTargets, patternId, target);
    }

    public LoweringTargets.MembershipTarget patternMembershipTarget(int patternId) {
        return patternMembershipTargets.get(patternId);
    }

    public void setRecordDestructure(
            int patternId, LoweringTargets.RecordDestructureTarget target) {
        putNonNull(recordDestructures, patternId, target);
    }

    public LoweringTargets.RecordDestructureTarget recordDestructure(int patternId) {
        return recordDestructures.get(patternId);
    }

    public void setSeqDestructure(int patternId, LoweringTargets.SequenceDestructureTarget target) {
        putNonNull(seqDestructures, patternId, target);
    }

    public LoweringTargets.SequenceDestructureTarget seqDestructure(int patternId) {
        return seqDestructures.get(patternId);
    }

    public void setRelationalScrutineeKind(int patternId, PrimitiveKind kind) {
        putPrimitive(relationalScrutineeKinds, patternId, kind);
    }

    public PrimitiveKind relationalScrutineeKind(int patternId) {
        return relationalScrutineeKinds.getOrDefault(patternId, PrimitiveKind.NONE);
    }

    public void setThisFieldInitMember(int nodeId, int memberIndex) {
        thisFieldInitMembers.put(nodeId, memberIndex);
    }

    public int thisFieldInitMember(int nodeId) {
        return thisFieldInitMembers.getOrDefault(nodeId, -1);
    }

    public void markSelfTailCall(int nodeId) {
        selfTailCalls.add(nodeId);
    }

    public boolean isSelfTailCall(int nodeId) {
        return selfTailCalls.contains(nodeId);
    }

    public void markStaticMethodDirectCall(int nodeId) {
        staticMethodDirectCalls.add(nodeId);
    }

    public boolean isStaticMethodDirectCall(int nodeId) {
        return staticMethodDirectCalls.contains(nodeId);
    }

    public void markDefinitelyDefined(int nodeId) {
        definitelyDefinedExprs.add(nodeId);
    }

    public boolean isDefinitelyDefined(int nodeId) {
        return definitelyDefinedExprs.contains(nodeId);
    }

    public void markDefinitelyDefinedBinding(BindingId binding) {
        if (binding != null) {
            definitelyDefinedBindings.add(binding);
        }
    }

    public boolean isDefinitelyDefinedBinding(BindingId binding) {
        return binding != null && definitelyDefinedBindings.contains(binding);
    }

    public void markTryFinallyNothrow(int nodeId) {
        tryFinallyNothrow.add(nodeId);
    }

    public boolean isTryFinallyNothrow(int nodeId) {
        return tryFinallyNothrow.contains(nodeId);
    }

    public void setCallEffects(int nodeId, EffectSet effects) {
        putNonNull(callEffects, nodeId, effects);
    }

    public EffectSet callEffects(int nodeId) {
        return callEffects.getOrDefault(nodeId, EffectSet.EMPTY);
    }

    public void setForEffects(int nodeId, EffectSet effects) {
        putNonNull(forEffects, nodeId, effects);
    }

    public EffectSet forEffects(int nodeId) {
        return forEffects.getOrDefault(nodeId, EffectSet.EMPTY);
    }

    public void setCallableEffects(int callableId, EffectSet effects) {
        putNonNull(callableEffects, callableId, effects);
    }

    public EffectSet callableEffects(int callableId) {
        return callableEffects.getOrDefault(callableId, EffectSet.EMPTY);
    }

    public void setFrontEndCallableEffects(int callableId, EffectSet effects) {
        putNonNull(frontEndCallableEffects, callableId, effects);
    }

    public EffectSet frontEndCallableEffects(int callableId) {
        return frontEndCallableEffects.getOrDefault(callableId, EffectSet.EMPTY);
    }

    public void setCallableThrowSites(int callableId, List<ThrowSite> sites) {
        if (sites != null && !sites.isEmpty()) {
            callableThrowSites.put(callableId, List.copyOf(sites));
        }
    }

    public List<ThrowSite> callableThrowSites(int callableId) {
        return callableThrowSites.getOrDefault(callableId, List.of());
    }

    public void setHirFnCallableId(int hirFnId, int callableId) {
        if (hirFnId > 0 && callableId > 0) {
            hirFnToCallableId.put(hirFnId, callableId);
        }
    }

    public int callableIdForHirFunction(int hirFnId) {
        return hirFnToCallableId.getOrDefault(hirFnId, -1);
    }

    public void setCallableReturnKind(int callableId, PrimitiveKind kind) {
        putPrimitive(callableReturnKinds, callableId, kind);
    }

    public PrimitiveKind callableReturnKind(int callableId) {
        return callableReturnKinds.getOrDefault(callableId, PrimitiveKind.NONE);
    }

    public void setCallableCheckedType(int callableId, String descriptor) {
        putNonNull(callableCheckedTypes, callableId, descriptor);
    }

    public String callableCheckedType(int callableId) {
        return callableCheckedTypes.get(callableId);
    }

    public void setBindingKind(BindingId binding, PrimitiveKind kind) {
        putPrimitive(bindingKinds, binding, kind);
    }

    public PrimitiveKind bindingKind(BindingId binding) {
        return bindingKinds.getOrDefault(binding, PrimitiveKind.NONE);
    }

    public void setBindingCheckedType(BindingId binding, String descriptor) {
        putNonNull(bindingCheckedTypes, binding, descriptor);
    }

    public String bindingCheckedType(BindingId binding) {
        return bindingCheckedTypes.get(binding);
    }

    public void setBindingWidenRank(BindingId binding, int rank) {
        putWiden(bindingWidenRanks, binding, rank);
    }

    public int bindingWidenRank(BindingId binding) {
        return bindingWidenRanks.getOrDefault(binding, 0);
    }

    public void setBindingSamTarget(BindingId binding, LoweringTargets.JavaSamTarget target) {
        putNonNull(bindingSamTargets, binding, target);
    }

    public LoweringTargets.JavaSamTarget bindingSamTarget(BindingId binding) {
        return bindingSamTargets.get(binding);
    }

    public void setParamOwnership(BindingId binding, LoweringTargets.ParamOwnership ownership) {
        putNonNull(paramOwnerships, binding, ownership);
    }

    public LoweringTargets.ParamOwnership paramOwnership(BindingId binding) {
        return paramOwnerships.getOrDefault(binding, LoweringTargets.ParamOwnership.DEFAULT);
    }

    public void setShape(int typeDeclId, ClassShape shape) {
        putNonNull(shapes, typeDeclId, shape);
    }

    public ClassShape shape(int typeDeclId) {
        return shapes.get(typeDeclId);
    }

    public void markAllDefFieldsFinalSafe(int typeDeclId) {
        allDefFieldsFinalSafeTypes.add(typeDeclId);
    }

    public boolean isAllDefFieldsFinalSafe(int typeDeclId) {
        return allDefFieldsFinalSafeTypes.contains(typeDeclId);
    }

    public void setTypeHierarchy(String typeId, LoweringTargets.TypeHierarchyInfo hierarchy) {
        putNonNull(typeHierarchies, typeId, hierarchy);
    }

    public LoweringTargets.TypeHierarchyInfo typeHierarchy(String typeId) {
        return typeHierarchies.get(typeId);
    }

    public Map<String, LoweringTargets.TypeHierarchyInfo> allTypeHierarchies() {
        return Map.copyOf(typeHierarchies);
    }

    public void setJavaInterfaces(int typeDeclId, List<Class<?>> interfaces) {
        putNonEmptyList(javaInterfaces, typeDeclId, interfaces);
    }

    public List<Class<?>> javaInterfaces(int typeDeclId) {
        return javaInterfaces.getOrDefault(typeDeclId, List.of());
    }

    public void setTensorPlan(int nodeId, org.babblelang.analysis.model.TensorCallPlan plan) {
        putNonNull(tensorPlans, nodeId, plan);
    }

    public org.babblelang.analysis.model.TensorCallPlan tensorPlan(int nodeId) {
        return tensorPlans.get(nodeId);
    }

    public void setSeqPlan(int nodeId, org.babblelang.analysis.model.SeqCallPlan plan) {
        putNonNull(seqPlans, nodeId, plan);
    }

    public org.babblelang.analysis.model.SeqCallPlan seqPlan(int nodeId) {
        return seqPlans.get(nodeId);
    }

    public void setForElemTensorCoerce(int nodeId, Type.Tensor target) {
        putNonNull(forElemTensorCoercions, nodeId, target);
    }

    public Type.Tensor forElemTensorCoerce(int nodeId) {
        return forElemTensorCoercions.get(nodeId);
    }

    public void markUniqueTensorCoerce(int nodeId) {
        uniqueTensorCoercions.add(nodeId);
    }

    public boolean isUniqueTensorCoerce(int nodeId) {
        return uniqueTensorCoercions.contains(nodeId);
    }

    public void setAutogradPlan(int nodeId, org.babblelang.analysis.model.AutogradPlan plan) {
        putNonNull(autogradPlans, nodeId, plan);
    }

    public org.babblelang.analysis.model.AutogradPlan autogradPlan(int nodeId) {
        return autogradPlans.get(nodeId);
    }
}
