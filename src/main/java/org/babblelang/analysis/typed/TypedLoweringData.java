package org.babblelang.analysis.typed;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.EffectSet;
import org.babblelang.analysis.LoweringTargets;
import org.babblelang.analysis.PrimitiveKind;
import org.babblelang.common.ClassShape;

/**
 * ANTLR-free lowering, dispatch, hierarchy, effect, and tail-call facts attached to a {@link
 * TypedProgramTree} and consumed directly by {@code HirBuilder} ({@code BIP053-I1}).
 *
 * <p>Keyed exclusively by {@code typedNodeId}, {@code callableId}, {@code typeDeclId}, and {@link
 * BindingId} — zero {@code ParserRuleContext} or {@code ScopeAnalysis} references.
 */
public final class TypedLoweringData {
    /**
     * ANTLR-free overload call alternative target (mirrors {@code
     * CallMetadata.OverloadCallTarget}).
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

    private final Map<Integer, PrimitiveKind> exprKinds = new HashMap<>();
    private final Set<Integer> exprDeeplyImmutable = new HashSet<>();
    private final Set<Integer> exprStrings = new HashSet<>();
    private final Set<Integer> exprFrozen = new HashSet<>();
    private final Map<Integer, Integer> numericWidenings = new HashMap<>();
    private final Map<Integer, String> checkedTypes = new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaSamTarget> samTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.IsTarget> isTargets = new HashMap<>();
    private final Map<Integer, List<LoweringTargets.IsTarget>> isIntersectionTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.IsTarget> asTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.RangeTarget> rangeTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.ForLoopTarget> forLoopTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.ThrowTarget> throwTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.CatchTarget> catchTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.DefTarget> defTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaCallTarget> javaCallTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaConstructorTarget> javaConstructorTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.JavaFieldTarget> javaFieldTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.InterfaceCallTarget> interfaceCallTargets =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.FunctionSignature> babbleCallSignatures =
            new HashMap<>();
    private final Map<Integer, Integer> babbleCallTargets = new HashMap<>();
    private final Map<Integer, LoweringTargets.ArgumentBinding> argumentBindings = new HashMap<>();
    private final Map<Integer, LoweringTargets.SpreadAdapt[]> spreadAdapts = new HashMap<>();
    private final Map<Integer, OverloadDispatchTarget> overloadDispatches = new HashMap<>();
    private final Map<Integer, List<LoweringTargets.OverloadAltMetaInfo>> overloadMetas =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.RecordDestructureTarget> recordDestructures =
            new HashMap<>();
    private final Map<Integer, LoweringTargets.SequenceDestructureTarget> seqDestructures =
            new HashMap<>();
    private final Map<Integer, PrimitiveKind> relationalScrutineeKinds = new HashMap<>();
    private final Map<Integer, Integer> thisFieldInitMembers = new HashMap<>();
    private final Set<Integer> selfTailCalls = new HashSet<>();
    private final Set<Integer> definitelyDefinedExprs = new HashSet<>();
    private final Set<Integer> tryFinallyNothrow = new HashSet<>();
    private final Map<Integer, EffectSet> callEffects = new HashMap<>();
    private final Map<Integer, EffectSet> forEffects = new HashMap<>();

    private final Map<Integer, EffectSet> callableEffects = new HashMap<>();
    private final Map<Integer, PrimitiveKind> callableReturnKinds = new HashMap<>();
    private final Map<BindingId, PrimitiveKind> bindingKinds = new HashMap<>();
    private final Map<BindingId, LoweringTargets.ParamOwnership> paramOwnerships = new HashMap<>();

    private final Map<Integer, ClassShape> shapes = new HashMap<>();
    private final Set<Integer> allDefFieldsFinalSafeTypes = new HashSet<>();
    private final Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies = new HashMap<>();
    private final Map<Integer, List<Class<?>>> javaInterfaces = new HashMap<>();

    public void setExprKind(int nodeId, PrimitiveKind kind) {
        if (kind != null && kind != PrimitiveKind.NONE) {
            exprKinds.put(nodeId, kind);
        }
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

    public void markExprString(int nodeId) {
        exprStrings.add(nodeId);
    }

    public boolean isExprString(int nodeId) {
        return exprStrings.contains(nodeId);
    }

    public void markExprFrozen(int nodeId) {
        exprFrozen.add(nodeId);
    }

    public boolean isExprFrozen(int nodeId) {
        return exprFrozen.contains(nodeId);
    }

    public void setNumericWidening(int nodeId, int rank) {
        if (rank > 0) {
            numericWidenings.put(nodeId, rank);
        }
    }

    public int numericWidening(int nodeId) {
        return numericWidenings.getOrDefault(nodeId, 0);
    }

    public void setCheckedType(int nodeId, String descriptor) {
        if (descriptor != null) {
            checkedTypes.put(nodeId, descriptor);
        }
    }

    public String checkedType(int nodeId) {
        return checkedTypes.get(nodeId);
    }

    public void setSamTarget(int nodeId, LoweringTargets.JavaSamTarget target) {
        if (target != null) {
            samTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.JavaSamTarget samTarget(int nodeId) {
        return samTargets.get(nodeId);
    }

    public void setIsTarget(int nodeId, LoweringTargets.IsTarget target) {
        if (target != null) {
            isTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.IsTarget isTarget(int nodeId) {
        return isTargets.get(nodeId);
    }

    public void setIsIntersectionTargets(int nodeId, List<LoweringTargets.IsTarget> targets) {
        if (targets != null && !targets.isEmpty()) {
            isIntersectionTargets.put(nodeId, List.copyOf(targets));
        }
    }

    public List<LoweringTargets.IsTarget> isIntersectionTargets(int nodeId) {
        return isIntersectionTargets.getOrDefault(nodeId, List.of());
    }

    public void setAsTarget(int nodeId, LoweringTargets.IsTarget target) {
        if (target != null) {
            asTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.IsTarget asTarget(int nodeId) {
        return asTargets.get(nodeId);
    }

    public void setRangeTarget(int nodeId, LoweringTargets.RangeTarget target) {
        if (target != null) {
            rangeTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.RangeTarget rangeTarget(int nodeId) {
        return rangeTargets.get(nodeId);
    }

    public void setForLoopTarget(int nodeId, LoweringTargets.ForLoopTarget target) {
        if (target != null) {
            forLoopTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.ForLoopTarget forLoopTarget(int nodeId) {
        return forLoopTargets.get(nodeId);
    }

    public void setThrowTarget(int nodeId, LoweringTargets.ThrowTarget target) {
        if (target != null) {
            throwTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.ThrowTarget throwTarget(int nodeId) {
        return throwTargets.get(nodeId);
    }

    public void setCatchTarget(int nodeId, LoweringTargets.CatchTarget target) {
        if (target != null) {
            catchTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.CatchTarget catchTarget(int nodeId) {
        return catchTargets.get(nodeId);
    }

    public void setDefTarget(int nodeId, LoweringTargets.DefTarget target) {
        if (target != null) {
            defTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.DefTarget defTarget(int nodeId) {
        return defTargets.get(nodeId);
    }

    public void setJavaCallTarget(int nodeId, LoweringTargets.JavaCallTarget target) {
        if (target != null) {
            javaCallTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.JavaCallTarget javaCallTarget(int nodeId) {
        return javaCallTargets.get(nodeId);
    }

    public void setJavaConstructorTarget(int nodeId, LoweringTargets.JavaConstructorTarget target) {
        if (target != null) {
            javaConstructorTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.JavaConstructorTarget javaConstructorTarget(int nodeId) {
        return javaConstructorTargets.get(nodeId);
    }

    public void setJavaFieldTarget(int nodeId, LoweringTargets.JavaFieldTarget target) {
        if (target != null) {
            javaFieldTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.JavaFieldTarget javaFieldTarget(int nodeId) {
        return javaFieldTargets.get(nodeId);
    }

    public void setInterfaceCallTarget(int nodeId, LoweringTargets.InterfaceCallTarget target) {
        if (target != null) {
            interfaceCallTargets.put(nodeId, target);
        }
    }

    public LoweringTargets.InterfaceCallTarget interfaceCallTarget(int nodeId) {
        return interfaceCallTargets.get(nodeId);
    }

    public void setBabbleCallTarget(
            int nodeId, int targetCallableId, LoweringTargets.FunctionSignature signature) {
        if (targetCallableId > 0) {
            babbleCallTargets.put(nodeId, targetCallableId);
        }
        if (signature != null) {
            babbleCallSignatures.put(nodeId, signature);
        }
    }

    public int babbleCallTarget(int nodeId) {
        return babbleCallTargets.getOrDefault(nodeId, -1);
    }

    public LoweringTargets.FunctionSignature babbleCallSignature(int nodeId) {
        return babbleCallSignatures.get(nodeId);
    }

    public void setArgumentBinding(int nodeId, LoweringTargets.ArgumentBinding binding) {
        if (binding != null) {
            argumentBindings.put(nodeId, binding);
        }
    }

    public LoweringTargets.ArgumentBinding argumentBinding(int nodeId) {
        return argumentBindings.get(nodeId);
    }

    public void setSpreadAdapts(int nodeId, LoweringTargets.SpreadAdapt[] adapts) {
        if (adapts != null) {
            spreadAdapts.put(nodeId, adapts);
        }
    }

    public LoweringTargets.SpreadAdapt[] spreadAdapts(int nodeId) {
        return spreadAdapts.get(nodeId);
    }

    public void setOverloadDispatch(int nodeId, OverloadDispatchTarget target) {
        if (target != null) {
            overloadDispatches.put(nodeId, target);
        }
    }

    public OverloadDispatchTarget overloadDispatch(int nodeId) {
        return overloadDispatches.get(nodeId);
    }

    public void setOverloadMetas(int nodeId, List<LoweringTargets.OverloadAltMetaInfo> metas) {
        if (metas != null) {
            overloadMetas.put(nodeId, List.copyOf(metas));
        }
    }

    public List<LoweringTargets.OverloadAltMetaInfo> overloadMetas(int nodeId) {
        return overloadMetas.getOrDefault(nodeId, List.of());
    }

    public void setRecordDestructure(int nodeId, LoweringTargets.RecordDestructureTarget target) {
        if (target != null) {
            recordDestructures.put(nodeId, target);
        }
    }

    public LoweringTargets.RecordDestructureTarget recordDestructure(int nodeId) {
        return recordDestructures.get(nodeId);
    }

    public void setSeqDestructure(int nodeId, LoweringTargets.SequenceDestructureTarget target) {
        if (target != null) {
            seqDestructures.put(nodeId, target);
        }
    }

    public LoweringTargets.SequenceDestructureTarget seqDestructure(int nodeId) {
        return seqDestructures.get(nodeId);
    }

    public void setRelationalScrutineeKind(int nodeId, PrimitiveKind kind) {
        if (kind != null) {
            relationalScrutineeKinds.put(nodeId, kind);
        }
    }

    public PrimitiveKind relationalScrutineeKind(int nodeId) {
        return relationalScrutineeKinds.getOrDefault(nodeId, PrimitiveKind.NONE);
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

    public void markDefinitelyDefined(int nodeId) {
        definitelyDefinedExprs.add(nodeId);
    }

    public boolean isDefinitelyDefined(int nodeId) {
        return definitelyDefinedExprs.contains(nodeId);
    }

    public void markTryFinallyNothrow(int nodeId) {
        tryFinallyNothrow.add(nodeId);
    }

    public boolean isTryFinallyNothrow(int nodeId) {
        return tryFinallyNothrow.contains(nodeId);
    }

    public void setCallEffects(int nodeId, EffectSet effects) {
        if (effects != null) {
            callEffects.put(nodeId, effects);
        }
    }

    public EffectSet callEffects(int nodeId) {
        return callEffects.getOrDefault(nodeId, EffectSet.EMPTY);
    }

    public void setForEffects(int nodeId, EffectSet effects) {
        if (effects != null) {
            forEffects.put(nodeId, effects);
        }
    }

    public EffectSet forEffects(int nodeId) {
        return forEffects.getOrDefault(nodeId, EffectSet.EMPTY);
    }

    public void setCallableEffects(int callableId, EffectSet effects) {
        if (effects != null) {
            callableEffects.put(callableId, effects);
        }
    }

    public EffectSet callableEffects(int callableId) {
        return callableEffects.getOrDefault(callableId, EffectSet.EMPTY);
    }

    public void setCallableReturnKind(int callableId, PrimitiveKind kind) {
        if (kind != null) {
            callableReturnKinds.put(callableId, kind);
        }
    }

    public PrimitiveKind callableReturnKind(int callableId) {
        return callableReturnKinds.getOrDefault(callableId, PrimitiveKind.NONE);
    }

    public void setBindingKind(BindingId binding, PrimitiveKind kind) {
        if (binding != null && kind != null) {
            bindingKinds.put(binding, kind);
        }
    }

    public PrimitiveKind bindingKind(BindingId binding) {
        return bindingKinds.getOrDefault(binding, PrimitiveKind.NONE);
    }

    public void setParamOwnership(BindingId binding, LoweringTargets.ParamOwnership ownership) {
        if (binding != null && ownership != null) {
            paramOwnerships.put(binding, ownership);
        }
    }

    public LoweringTargets.ParamOwnership paramOwnership(BindingId binding) {
        return paramOwnerships.getOrDefault(binding, LoweringTargets.ParamOwnership.DEFAULT);
    }

    public void setShape(int typeDeclId, ClassShape shape) {
        if (shape != null) {
            shapes.put(typeDeclId, shape);
        }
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
        if (typeId != null && hierarchy != null) {
            typeHierarchies.put(typeId, hierarchy);
        }
    }

    public LoweringTargets.TypeHierarchyInfo typeHierarchy(String typeId) {
        return typeHierarchies.get(typeId);
    }

    public Map<String, LoweringTargets.TypeHierarchyInfo> allTypeHierarchies() {
        return Map.copyOf(typeHierarchies);
    }

    public void setJavaInterfaces(int typeDeclId, List<Class<?>> interfaces) {
        if (interfaces != null && !interfaces.isEmpty()) {
            javaInterfaces.put(typeDeclId, List.copyOf(interfaces));
        }
    }

    public List<Class<?>> javaInterfaces(int typeDeclId) {
        return javaInterfaces.getOrDefault(typeDeclId, List.of());
    }
}
