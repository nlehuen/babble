package org.babblelang.opt.hir;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorSymbolicShape;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;

/**
 * Whole-function facts {@link TensorOptPass} needs again for every nested statement list, computed
 * at most once per function during one run of the pass.
 *
 * <p>Every fact describes the module the pass started from, which never changes during the run, so
 * nothing here is ever invalidated. An instance belongs to one run and one thread.
 */
final class HirTensorFacts {
    private final HirModule module;
    private final List<DimConstraint> constraints;
    private final Map<HirFunction, Map<Integer, TensorInfo>> varInfos = new IdentityHashMap<>();
    private final Map<HirFunction, Map<Integer, Integer>> bodyReads = new IdentityHashMap<>();
    private final Map<HirFunction, Set<Integer>> bodyMutations = new IdentityHashMap<>();
    private final Map<DimExpr, DimExpr> canonicalDims = new HashMap<>();

    HirTensorFacts(HirModule module) {
        this.module = module;
        this.constraints = module != null ? module.tensorSymMeta().dimConstraints() : List.of();
    }

    HirModule module() {
        return module;
    }

    List<DimConstraint> constraints() {
        return constraints;
    }

    /** {@link HirTensorInfoInference#collectFunctionVarInfos} of {@code fn} (may be null). */
    Map<Integer, TensorInfo> varInfos(HirFunction fn) {
        if (fn == null) {
            return Map.of();
        }
        return varInfos.computeIfAbsent(
                fn,
                f ->
                        Collections.unmodifiableMap(
                                HirTensorInfoInference.collectFunctionVarInfos(f, module)));
    }

    /** How often each variable is read in the whole body of {@code fn}. */
    Map<Integer, Integer> bodyReads(HirFunction fn) {
        return bodyReads.computeIfAbsent(
                fn,
                f ->
                        Collections.unmodifiableMap(
                                HirTensorInfoInference.countVarReadsInList(f.body())));
    }

    /** The variables assigned anywhere in the body of {@code fn}. */
    Set<Integer> bodyMutations(HirFunction fn) {
        return bodyMutations.computeIfAbsent(
                fn,
                f ->
                        Collections.unmodifiableSet(
                                HirTensorInfoInference.collectMutatedVars(f.body())));
    }

    /** {@link TensorSymbolicShape#canonicalizeDim} under the module's dimension constraints. */
    DimExpr canonicalizeDim(DimExpr dim) {
        if (constraints.isEmpty() || dim instanceof DimExpr.Const) {
            return TensorSymbolicShape.canonicalizeDim(dim, constraints);
        }
        return canonicalDims.computeIfAbsent(
                dim, d -> TensorSymbolicShape.canonicalizeDim(d, constraints));
    }
}
