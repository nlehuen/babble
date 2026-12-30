package org.babblelang.analysis;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.ResolvedTarget;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;

/**
 * AST-keyed lowering metadata sub-view of {@link ScopeAnalysis} ({@code BIP027-D3}, {@code
 * BIP053-I1}, {@code BIP015-D6}): retains only the metadata read by the AST-based {@code
 * Interpreter}, {@code Function}, front-end emission, and AST-level unit tests; compiler lowering
 * reads {@code TypedLoweringData} instead.
 */
public final class LoweringMetadata {
    private final Map<AstNode, LoweringTargets.ForLoopTarget> forLoopTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.DefTarget> defTargets = new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.IsTarget> isTargets = new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.JavaSamTarget> javaSamTargets =
            new IdentityHashMap<>();
    private final Map<AstExpr.For, LoweringTargets.JavaSamTarget> forElemSamTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.JavaSamTarget> asSamTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.InterfaceCallTarget> interfaceCallTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, String> checkedTypes = new IdentityHashMap<>();
    private final Map<AstNode, String> isBuiltins = new IdentityHashMap<>();
    private final Map<AstNode, Integer> numericWidenings = new IdentityHashMap<>();
    private final Map<AstNode, Object> resolvedLiterals = new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.JavaCallTarget> javaCallTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.ArrayCreationTarget> arrayCreationTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.ArrayOpTarget> arrayOpTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.SliceOpTarget> sliceOpTargets =
            new IdentityHashMap<>();
    private final Map<AstExpr.NonNull, String> nonNullAssertionTargets = new IdentityHashMap<>();
    private final Map<AstExpr.CatchClause, LoweringTargets.CatchTarget> catchTargets =
            new IdentityHashMap<>();
    private final Set<AstNode> ownedFieldOps = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<AstNode> logicRightNarrowed =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<AstExpr.Range, LoweringTargets.RangeTarget> rangeTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.PatternTypeTarget> patternTypeTargets =
            new IdentityHashMap<>();
    private final Map<AstPattern.Value, RangePatternSource> rangePatternSources =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.RecordDestructureTarget> recordDestructureTargets =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.SequenceDestructureTarget>
            sequenceDestructureTargets = new IdentityHashMap<>();
    private final Map<String, LoweringTargets.WasmImportSpec> wasmImports = new LinkedHashMap<>();
    private final Map<AstNode, TensorCallPlan> tensorPlans = new IdentityHashMap<>();
    private final Map<AstNode, org.babblelang.analysis.model.SeqCallPlan> seqPlans =
            new IdentityHashMap<>();
    private final Map<AstNode, Type.Tensor> tensorCoercions = new IdentityHashMap<>();
    private final Map<AstExpr.For, Type.Tensor> forElemTensorCoercions = new IdentityHashMap<>();
    private final Map<AstNode, org.babblelang.analysis.model.AutogradPlan> autogradPlans =
            new IdentityHashMap<>();
    private final Map<AstExpr.Call, List<TensorShape.DimConstraint>> ctorWhereChecks =
            new IdentityHashMap<>();
    private final Map<AstNode, Map<String, TensorShape.DimExpr>> dimRefinements =
            new IdentityHashMap<>();
    private final Map<AstNode, TensorShape> tensorCheckShapes = new IdentityHashMap<>();
    private final Set<AstNode> listInitFnCalls = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<AstNode, LoweringTargets.FlagSetTarget> flagSetTargets =
            new IdentityHashMap<>();
    private final Map<AstExpr.Ident, BuiltinIdentKind> builtinIdents = new IdentityHashMap<>();

    /**
     * Built-in factory kind resolved for an unshadowed {@link AstExpr.Ident} ({@code BIP102-D2}).
     */
    public enum BuiltinIdentKind {
        COLLECTION,
        EXCEPTION,
        FLAGSET
    }

    /**
     * AST-level range-membership pattern decomposition for {@code case lo..hi} / {@code
     * (lo..<hi).step(k)} ({@code BIP038}).
     */
    public record RangePatternSource(
            AstExpr lo,
            AstExpr hi,
            AstExpr step,
            boolean inclusive,
            PrimitiveKind elemKind,
            boolean stringElement,
            String enumTypeId) {
        public RangePatternSource(
                AstExpr lo,
                AstExpr hi,
                AstExpr step,
                boolean inclusive,
                PrimitiveKind elemKind,
                boolean stringElement) {
            this(lo, hi, step, inclusive, elemKind, stringElement, null);
        }

        public boolean isEnum() {
            return enumTypeId != null;
        }
    }

    LoweringMetadata() {}

    void setRangeTarget(AstExpr.Range ctx, LoweringTargets.RangeTarget target) {
        rangeTargets.put(ctx, target);
    }

    public LoweringTargets.RangeTarget rangeTarget(AstExpr.Range ctx) {
        return rangeTargets.get(ctx);
    }

    void setPatternTypeTarget(AstNode ctx, LoweringTargets.PatternTypeTarget target) {
        patternTypeTargets.put(ctx, target);
    }

    public LoweringTargets.PatternTypeTarget patternTypeTarget(AstNode ctx) {
        return patternTypeTargets.get(ctx);
    }

    void setRangePatternSource(AstPattern.Value ctx, RangePatternSource source) {
        rangePatternSources.put(ctx, source);
    }

    public RangePatternSource rangePatternSource(AstPattern.Value ctx) {
        return rangePatternSources.get(ctx);
    }

    void setRecordDestructureTarget(AstNode ctx, LoweringTargets.RecordDestructureTarget target) {
        recordDestructureTargets.put(ctx, target);
    }

    public LoweringTargets.RecordDestructureTarget recordDestructureTarget(AstNode ctx) {
        return recordDestructureTargets.get(ctx);
    }

    void setSequenceDestructureTarget(
            AstNode ctx, LoweringTargets.SequenceDestructureTarget target) {
        sequenceDestructureTargets.put(ctx, target);
    }

    public LoweringTargets.SequenceDestructureTarget sequenceDestructureTarget(AstNode ctx) {
        return sequenceDestructureTargets.get(ctx);
    }

    void setDefTarget(AstExpr.Def def, LoweringTargets.DefTarget target) {
        defTargets.put(def, target);
    }

    public LoweringTargets.DefTarget defTarget(AstExpr.Def def) {
        LoweringTargets.DefTarget target = defTargets.get(def);
        return target != null
                ? target
                : new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
    }

    void setIsTarget(AstExpr.Is ctx, LoweringTargets.IsTarget target) {
        isTargets.put(ctx, target);
    }

    public LoweringTargets.IsTarget isTarget(AstExpr.Is ctx) {
        return isTargets.get(ctx);
    }

    void setJavaSamTarget(AstNode ctx, LoweringTargets.JavaSamTarget target) {
        javaSamTargets.put(ctx, target);
    }

    public LoweringTargets.JavaSamTarget javaSamTarget(AstNode ctx) {
        return javaSamTargets.get(ctx);
    }

    void setForElemSamTarget(AstExpr.For ctx, LoweringTargets.JavaSamTarget target) {
        forElemSamTargets.put(ctx, target);
    }

    public LoweringTargets.JavaSamTarget forElemSamTarget(AstExpr.For ctx) {
        return forElemSamTargets.get(ctx);
    }

    void setAsSamTarget(AstNode ctx, LoweringTargets.JavaSamTarget target) {
        asSamTargets.put(ctx, target);
    }

    public LoweringTargets.JavaSamTarget asSamTarget(AstNode ctx) {
        return asSamTargets.get(ctx);
    }

    void setInterfaceCallTarget(AstExpr.Call ctx, LoweringTargets.InterfaceCallTarget target) {
        interfaceCallTargets.put(ctx, target);
    }

    public LoweringTargets.InterfaceCallTarget interfaceCallTarget(AstExpr.Call ctx) {
        return interfaceCallTargets.get(ctx);
    }

    void setCheckedType(AstNode ctx, String descriptor) {
        checkedTypes.put(ctx, descriptor);
    }

    void setCtorWhereChecks(AstExpr.Call ctx, List<TensorShape.DimConstraint> checks) {
        if (checks == null || checks.isEmpty()) {
            ctorWhereChecks.remove(ctx);
        } else {
            ctorWhereChecks.put(ctx, checks);
        }
    }

    public List<TensorShape.DimConstraint> ctorWhereChecks(AstExpr.Call ctx) {
        return ctorWhereChecks.getOrDefault(ctx, List.of());
    }

    void setDimRefinements(AstNode ctx, Map<String, TensorShape.DimExpr> refs) {
        if (refs == null || refs.isEmpty()) {
            dimRefinements.remove(ctx);
        } else {
            dimRefinements.put(ctx, refs);
        }
    }

    public Map<String, TensorShape.DimExpr> dimRefinements(AstNode ctx) {
        return dimRefinements.getOrDefault(ctx, Map.of());
    }

    void setTensorCheckShape(AstNode ctx, TensorShape shape) {
        if (shape == null) {
            tensorCheckShapes.remove(ctx);
        } else {
            tensorCheckShapes.put(ctx, shape);
        }
    }

    public TensorShape tensorCheckShape(AstNode ctx) {
        return tensorCheckShapes.get(ctx);
    }

    public String checkedType(AstNode ctx) {
        return checkedTypes.get(ctx);
    }

    void setForLoopTarget(AstExpr.For ctx, LoweringTargets.ForLoopTarget target) {
        forLoopTargets.put(ctx, target);
    }

    public LoweringTargets.ForLoopTarget forLoopTarget(AstExpr.For ctx) {
        return forLoopTargets.get(ctx);
    }

    void setIsBuiltin(AstExpr.Is ctx, String type) {
        isBuiltins.put(ctx, type);
    }

    public String isBuiltin(AstExpr.Is ctx) {
        return isBuiltins.get(ctx);
    }

    void widenNumeric(AstNode ctx, int targetRank) {
        numericWidenings.merge(ctx, targetRank, Math::max);
    }

    public int numericWideningRank(AstNode ctx) {
        return numericWidenings.getOrDefault(ctx, -1);
    }

    void setResolvedLiteral(AstNode ctx, Object value) {
        resolvedLiterals.put(ctx, value);
    }

    public Object resolvedLiteral(AstNode ctx) {
        return resolvedLiterals.get(ctx);
    }

    void setJavaCallTarget(AstNode ctx, LoweringTargets.JavaCallTarget target) {
        javaCallTargets.put(ctx, target);
    }

    public LoweringTargets.JavaCallTarget javaCallTarget(AstNode ctx) {
        return javaCallTargets.get(ctx);
    }

    void setArrayCreationTarget(AstNode ctx, LoweringTargets.ArrayCreationTarget target) {
        arrayCreationTargets.put(ctx, target);
    }

    public LoweringTargets.ArrayCreationTarget arrayCreationTarget(AstNode ctx) {
        return arrayCreationTargets.get(ctx);
    }

    public void setArrayOpTarget(AstNode ctx, LoweringTargets.ArrayOpTarget target) {
        arrayOpTargets.put(ctx, target);
    }

    public LoweringTargets.ArrayOpTarget arrayOpTarget(AstNode ctx) {
        return arrayOpTargets.get(ctx);
    }

    public void setSliceOpTarget(AstNode ctx, LoweringTargets.SliceOpTarget target) {
        sliceOpTargets.put(ctx, target);
    }

    public LoweringTargets.SliceOpTarget sliceOpTarget(AstNode ctx) {
        return sliceOpTargets.get(ctx);
    }

    void setNonNullAssertionTarget(AstExpr.NonNull ctx, String expectedType) {
        nonNullAssertionTargets.put(ctx, expectedType);
    }

    public String nonNullAssertionTarget(AstExpr.NonNull ctx) {
        return nonNullAssertionTargets.get(ctx);
    }

    void setCatchTarget(AstExpr.CatchClause ctx, LoweringTargets.CatchTarget target) {
        catchTargets.put(ctx, target);
    }

    public LoweringTargets.CatchTarget catchTarget(AstExpr.CatchClause ctx) {
        return catchTargets.get(ctx);
    }

    void setOwnershipOp(AstNode ctx, String builtin) {
        if (ResolvedTarget.Call.BuiltinOwnership.TAKE.equals(builtin)
                || ResolvedTarget.Call.BuiltinOwnership.PUT.equals(builtin)) {
            ownedFieldOps.add(ctx);
        }
    }

    /** Whether {@code ctx} empties or fills an owned field ({@code BIP109}). */
    public boolean isOwnedFieldOp(AstNode ctx) {
        return ownedFieldOps.contains(ctx);
    }

    void markLogicRightNarrowed(AstNode ctx) {
        logicRightNarrowed.add(ctx);
    }

    public boolean isLogicRightNarrowed(AstNode ctx) {
        return logicRightNarrowed.contains(ctx);
    }

    void addWasmImport(LoweringTargets.WasmImportSpec spec) {
        wasmImports.put(spec.module() + "." + spec.name(), spec);
    }

    public LoweringTargets.WasmImportSpec wasmImport(String module, String name) {
        return wasmImports.get(module + "." + name);
    }

    public List<LoweringTargets.WasmImportSpec> wasmImports() {
        return List.copyOf(wasmImports.values());
    }

    void setTensorPlan(AstNode ctx, TensorCallPlan plan) {
        if (plan != null) {
            tensorPlans.put(ctx, plan);
        }
    }

    public TensorCallPlan tensorPlan(AstNode ctx) {
        return tensorPlans.get(ctx);
    }

    void setSeqPlan(AstNode ctx, org.babblelang.analysis.model.SeqCallPlan plan) {
        if (plan != null) {
            seqPlans.put(ctx, plan);
        }
    }

    public org.babblelang.analysis.model.SeqCallPlan seqPlan(AstNode ctx) {
        return seqPlans.get(ctx);
    }

    void setTensorCoercion(AstNode ctx, Type.Tensor target) {
        if (target != null) {
            tensorCoercions.put(ctx, target);
        }
    }

    void setForElemTensorCoercion(AstExpr.For ctx, Type.Tensor target) {
        forElemTensorCoercions.put(ctx, target);
    }

    /** The tensor each element of the loop converts to, or null when it needs no conversion. */
    public Type.Tensor forElemTensorCoercion(AstExpr.For ctx) {
        return forElemTensorCoercions.get(ctx);
    }

    public Type.Tensor tensorCoercion(AstNode ctx) {
        return tensorCoercions.get(ctx);
    }

    void setAutogradPlan(AstNode ctx, org.babblelang.analysis.model.AutogradPlan plan) {
        if (plan != null) {
            autogradPlans.put(ctx, plan);
        }
    }

    public org.babblelang.analysis.model.AutogradPlan autogradPlan(AstNode ctx) {
        return autogradPlans.get(ctx);
    }

    void setFlagSetTarget(AstNode ctx, LoweringTargets.FlagSetTarget target) {
        if (target != null) {
            flagSetTargets.put(ctx, target);
        }
    }

    public LoweringTargets.FlagSetTarget flagSetTarget(AstNode ctx) {
        return flagSetTargets.get(ctx);
    }

    void markListInitFnCall(AstNode ctx) {
        listInitFnCalls.add(ctx);
    }

    public boolean isListInitFnCall(AstNode ctx) {
        return listInitFnCalls.contains(ctx);
    }

    void setBuiltinIdent(AstExpr.Ident ctx, BuiltinIdentKind kind) {
        builtinIdents.put(ctx, kind);
    }

    public BuiltinIdentKind builtinIdent(AstExpr.Ident ctx) {
        return builtinIdents.get(ctx);
    }
}
