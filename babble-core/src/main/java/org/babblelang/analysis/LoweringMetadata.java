package org.babblelang.analysis;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTreeProperty;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.parser.BabbleParser;

/**
 * AST-keyed lowering metadata sub-view of {@link ScopeAnalysis} (BIP027-D3, {@code BIP053-I1}):
 * retains only the metadata read by the AST-based {@code Interpreter}, {@code Function}, front-end
 * emission, and AST-level unit tests; compiler lowering reads {@code TypedLoweringData} instead.
 */
public final class LoweringMetadata {
    private final ParseTreeProperty<LoweringTargets.ForLoopTarget> forLoopTargets =
            new ParseTreeProperty<>();
    private final ParseTreeProperty<LoweringTargets.DefTarget> defTargets =
            new ParseTreeProperty<>();
    private final ParseTreeProperty<LoweringTargets.IsTarget> isTargets = new ParseTreeProperty<>();
    private final Map<ParserRuleContext, LoweringTargets.JavaSamTarget> javaSamTargets =
            new IdentityHashMap<>();
    private final Map<BabbleParser.ForExpressionContext, LoweringTargets.JavaSamTarget>
            forElemSamTargets = new IdentityHashMap<>();
    private final Map<ParserRuleContext, LoweringTargets.JavaSamTarget> asSamTargets =
            new IdentityHashMap<>();
    private final ParseTreeProperty<LoweringTargets.InterfaceCallTarget> interfaceCallTargets =
            new ParseTreeProperty<>();
    private final ParseTreeProperty<String> checkedTypes = new ParseTreeProperty<>();
    private final ParseTreeProperty<String> isBuiltins = new ParseTreeProperty<>();
    private final Map<ParserRuleContext, Integer> numericWidenings = new IdentityHashMap<>();
    private final Map<ParserRuleContext, Object> resolvedLiterals = new IdentityHashMap<>();
    private final ParseTreeProperty<LoweringTargets.JavaCallTarget> javaCallTargets =
            new ParseTreeProperty<>();
    private final Map<ParserRuleContext, LoweringTargets.ArrayCreationTarget> arrayCreationTargets =
            new IdentityHashMap<>();
    private final Map<ParserRuleContext, LoweringTargets.ArrayOpTarget> arrayOpTargets =
            new IdentityHashMap<>();
    private final Map<ParserRuleContext, LoweringTargets.SliceOpTarget> sliceOpTargets =
            new IdentityHashMap<>();
    private final Map<BabbleParser.NonNullAssertionContext, String> nonNullAssertionTargets =
            new HashMap<>();
    private final Map<BabbleParser.CatchClauseContext, LoweringTargets.CatchTarget> catchTargets =
            new IdentityHashMap<>();
    private final Set<ParserRuleContext> logicRightNarrowed =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<BabbleParser.RangeExpressionContext, LoweringTargets.RangeTarget>
            rangeTargets = new IdentityHashMap<>();
    private final Map<ParserRuleContext, LoweringTargets.PatternTypeTarget> patternTypeTargets =
            new IdentityHashMap<>();
    private final Map<BabbleParser.ValuePatternContext, RangePatternSource> rangePatternSources =
            new IdentityHashMap<>();
    private final Map<ParserRuleContext, LoweringTargets.RecordDestructureTarget>
            recordDestructureTargets = new IdentityHashMap<>();
    private final Map<ParserRuleContext, LoweringTargets.SequenceDestructureTarget>
            sequenceDestructureTargets = new IdentityHashMap<>();
    private final Map<String, LoweringTargets.WasmImportSpec> wasmImports = new LinkedHashMap<>();
    private final Map<ParserRuleContext, org.babblelang.analysis.model.TensorCallPlan> tensorPlans =
            new IdentityHashMap<>();
    private final Map<
                    BabbleParser.CallContext,
                    List<org.babblelang.analysis.model.TensorShape.DimConstraint>>
            ctorWhereChecks = new IdentityHashMap<>();
    private final Map<
                    ParserRuleContext,
                    Map<String, org.babblelang.analysis.model.TensorShape.DimExpr>>
            dimRefinements = new IdentityHashMap<>();
    private final Map<ParserRuleContext, org.babblelang.analysis.model.TensorShape>
            tensorCheckShapes = new IdentityHashMap<>();
    private final Set<ParserRuleContext> listInitFnCalls =
            Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * AST-level range-membership pattern decomposition for {@code case lo..hi} / {@code
     * (lo..<hi).step(k)} ({@code BIP038}).
     */
    public record RangePatternSource(
            ParserRuleContext lo,
            ParserRuleContext hi,
            ParserRuleContext step,
            boolean inclusive,
            PrimitiveKind elemKind,
            boolean stringElement,
            String enumTypeId) {
        public RangePatternSource(
                ParserRuleContext lo,
                ParserRuleContext hi,
                ParserRuleContext step,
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

    void setRangeTarget(
            BabbleParser.RangeExpressionContext ctx, LoweringTargets.RangeTarget target) {
        rangeTargets.put(ctx, target);
    }

    public LoweringTargets.RangeTarget rangeTarget(BabbleParser.RangeExpressionContext ctx) {
        return rangeTargets.get(ctx);
    }

    void setPatternTypeTarget(ParserRuleContext ctx, LoweringTargets.PatternTypeTarget target) {
        patternTypeTargets.put(ctx, target);
    }

    public LoweringTargets.PatternTypeTarget patternTypeTarget(ParserRuleContext ctx) {
        return patternTypeTargets.get(ctx);
    }

    void setRangePatternSource(BabbleParser.ValuePatternContext ctx, RangePatternSource source) {
        rangePatternSources.put(ctx, source);
    }

    public RangePatternSource rangePatternSource(BabbleParser.ValuePatternContext ctx) {
        return rangePatternSources.get(ctx);
    }

    void setRecordDestructureTarget(
            ParserRuleContext ctx, LoweringTargets.RecordDestructureTarget target) {
        recordDestructureTargets.put(ctx, target);
    }

    public LoweringTargets.RecordDestructureTarget recordDestructureTarget(ParserRuleContext ctx) {
        return recordDestructureTargets.get(ctx);
    }

    void setSequenceDestructureTarget(
            ParserRuleContext ctx, LoweringTargets.SequenceDestructureTarget target) {
        sequenceDestructureTargets.put(ctx, target);
    }

    public LoweringTargets.SequenceDestructureTarget sequenceDestructureTarget(
            ParserRuleContext ctx) {
        return sequenceDestructureTargets.get(ctx);
    }

    void setDefTarget(BabbleParser.DefExpressionContext def, LoweringTargets.DefTarget target) {
        defTargets.put(def, target);
    }

    public LoweringTargets.DefTarget defTarget(BabbleParser.DefExpressionContext def) {
        LoweringTargets.DefTarget target = defTargets.get(def);
        return target != null
                ? target
                : new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
    }

    void setIsTarget(BabbleParser.IsExpressionContext ctx, LoweringTargets.IsTarget target) {
        isTargets.put(ctx, target);
    }

    public LoweringTargets.IsTarget isTarget(BabbleParser.IsExpressionContext ctx) {
        return isTargets.get(ctx);
    }

    void setJavaSamTarget(ParserRuleContext ctx, LoweringTargets.JavaSamTarget target) {
        javaSamTargets.put(ctx, target);
    }

    public LoweringTargets.JavaSamTarget javaSamTarget(ParserRuleContext ctx) {
        return javaSamTargets.get(ctx);
    }

    void setForElemSamTarget(
            BabbleParser.ForExpressionContext ctx, LoweringTargets.JavaSamTarget target) {
        forElemSamTargets.put(ctx, target);
    }

    public LoweringTargets.JavaSamTarget forElemSamTarget(BabbleParser.ForExpressionContext ctx) {
        return forElemSamTargets.get(ctx);
    }

    void setAsSamTarget(ParserRuleContext ctx, LoweringTargets.JavaSamTarget target) {
        asSamTargets.put(ctx, target);
    }

    public LoweringTargets.JavaSamTarget asSamTarget(ParserRuleContext ctx) {
        return asSamTargets.get(ctx);
    }

    void setInterfaceCallTarget(
            BabbleParser.CallContext ctx, LoweringTargets.InterfaceCallTarget target) {
        interfaceCallTargets.put(ctx, target);
    }

    public LoweringTargets.InterfaceCallTarget interfaceCallTarget(BabbleParser.CallContext ctx) {
        return interfaceCallTargets.get(ctx);
    }

    void setCheckedType(ParserRuleContext ctx, String descriptor) {
        checkedTypes.put(ctx, descriptor);
    }

    void setCtorWhereChecks(
            BabbleParser.CallContext ctx,
            List<org.babblelang.analysis.model.TensorShape.DimConstraint> checks) {
        if (checks == null || checks.isEmpty()) {
            ctorWhereChecks.remove(ctx);
        } else {
            ctorWhereChecks.put(ctx, checks);
        }
    }

    public List<org.babblelang.analysis.model.TensorShape.DimConstraint> ctorWhereChecks(
            BabbleParser.CallContext ctx) {
        return ctorWhereChecks.getOrDefault(ctx, List.of());
    }

    void setDimRefinements(
            ParserRuleContext ctx,
            Map<String, org.babblelang.analysis.model.TensorShape.DimExpr> refs) {
        if (refs == null || refs.isEmpty()) {
            dimRefinements.remove(ctx);
        } else {
            dimRefinements.put(ctx, refs);
        }
    }

    public Map<String, org.babblelang.analysis.model.TensorShape.DimExpr> dimRefinements(
            ParserRuleContext ctx) {
        return dimRefinements.getOrDefault(ctx, Map.of());
    }

    void setTensorCheckShape(
            ParserRuleContext ctx, org.babblelang.analysis.model.TensorShape shape) {
        if (shape == null) {
            tensorCheckShapes.remove(ctx);
        } else {
            tensorCheckShapes.put(ctx, shape);
        }
    }

    public org.babblelang.analysis.model.TensorShape tensorCheckShape(ParserRuleContext ctx) {
        return tensorCheckShapes.get(ctx);
    }

    /**
     * The target type to check at runtime (a {@code Types} descriptor) for an {@code as} cast, or
     * null when no cast check applies.
     */
    public String checkedType(ParserRuleContext ctx) {
        return checkedTypes.get(ctx);
    }

    void setForLoopTarget(
            BabbleParser.ForExpressionContext ctx, LoweringTargets.ForLoopTarget target) {
        forLoopTargets.put(ctx, target);
    }

    public LoweringTargets.ForLoopTarget forLoopTarget(BabbleParser.ForExpressionContext ctx) {
        return forLoopTargets.get(ctx);
    }

    void setIsBuiltin(BabbleParser.IsExpressionContext ctx, String type) {
        isBuiltins.put(ctx, type);
    }

    /**
     * The built-in type name a {@code value is T} test checks, or null for a normal type
     * expression.
     */
    public String isBuiltin(BabbleParser.IsExpressionContext ctx) {
        return isBuiltins.get(ctx);
    }

    void widenNumeric(ParserRuleContext ctx, int targetRank) {
        numericWidenings.merge(ctx, targetRank, Math::max);
    }

    /**
     * Target numeric rank (1=short, 2=int, 3=long, 4=float, 5=double) if this construct widens
     * numerically, else -1.
     */
    public int numericWideningRank(ParserRuleContext ctx) {
        return numericWidenings.getOrDefault(ctx, -1);
    }

    void setResolvedLiteral(ParserRuleContext ctx, Object value) {
        resolvedLiterals.put(ctx, value);
    }

    /** Contextually typed or range-folded literal value, or null to use default literal parsing. */
    public Object resolvedLiteral(ParserRuleContext ctx) {
        return resolvedLiterals.get(ctx);
    }

    void setJavaCallTarget(ParserRuleContext ctx, LoweringTargets.JavaCallTarget target) {
        javaCallTargets.put(ctx, target);
    }

    public LoweringTargets.JavaCallTarget javaCallTarget(ParserRuleContext ctx) {
        return javaCallTargets.get(ctx);
    }

    void setArrayCreationTarget(ParserRuleContext ctx, LoweringTargets.ArrayCreationTarget target) {
        arrayCreationTargets.put(ctx, target);
    }

    public LoweringTargets.ArrayCreationTarget arrayCreationTarget(ParserRuleContext ctx) {
        return arrayCreationTargets.get(ctx);
    }

    public void setArrayOpTarget(ParserRuleContext ctx, LoweringTargets.ArrayOpTarget target) {
        arrayOpTargets.put(ctx, target);
    }

    public LoweringTargets.ArrayOpTarget arrayOpTarget(ParserRuleContext ctx) {
        return arrayOpTargets.get(ctx);
    }

    public void setSliceOpTarget(ParserRuleContext ctx, LoweringTargets.SliceOpTarget target) {
        sliceOpTargets.put(ctx, target);
    }

    public LoweringTargets.SliceOpTarget sliceOpTarget(ParserRuleContext ctx) {
        return sliceOpTargets.get(ctx);
    }

    void setNonNullAssertionTarget(BabbleParser.NonNullAssertionContext ctx, String expectedType) {
        nonNullAssertionTargets.put(ctx, expectedType);
    }

    /**
     * The non-null target type name for {@code e!}, or {@code null} if {@code e} is statically
     * non-null.
     */
    public String nonNullAssertionTarget(BabbleParser.NonNullAssertionContext ctx) {
        return nonNullAssertionTargets.get(ctx);
    }

    void setCatchTarget(BabbleParser.CatchClauseContext ctx, LoweringTargets.CatchTarget target) {
        catchTargets.put(ctx, target);
    }

    public LoweringTargets.CatchTarget catchTarget(BabbleParser.CatchClauseContext ctx) {
        return catchTargets.get(ctx);
    }

    void markLogicRightNarrowed(ParserRuleContext ctx) {
        logicRightNarrowed.add(ctx);
    }

    public boolean isLogicRightNarrowed(ParserRuleContext ctx) {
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

    void setTensorPlan(ParserRuleContext ctx, org.babblelang.analysis.model.TensorCallPlan plan) {
        if (plan != null) {
            tensorPlans.put(ctx, plan);
        }
    }

    public org.babblelang.analysis.model.TensorCallPlan tensorPlan(ParserRuleContext ctx) {
        return tensorPlans.get(ctx);
    }

    private final Map<ParserRuleContext, LoweringTargets.FlagSetTarget> flagSetTargets =
            new java.util.IdentityHashMap<>();

    void setFlagSetTarget(ParserRuleContext ctx, LoweringTargets.FlagSetTarget target) {
        if (target != null) {
            flagSetTargets.put(ctx, target);
        }
    }

    public LoweringTargets.FlagSetTarget flagSetTarget(ParserRuleContext ctx) {
        return flagSetTargets.get(ctx);
    }

    void markListInitFn(ParserRuleContext ctx) {
        if (ctx != null) {
            listInitFnCalls.add(ctx);
        }
    }

    public boolean isListInitFn(ParserRuleContext ctx) {
        return listInitFnCalls.contains(ctx);
    }
}
