package org.babblelang.ir.egraph;

import java.util.Collection;
import java.util.List;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.TensorShape.DimConstraint;

/**
 * Shared read/construct view over both cyclic {@link EGraph} and Cranelift-style acyclic {@link
 * AeGraph} ({@code BIP057-D1}).
 *
 * <p>Zero AST or HIR dependencies: allows {@link AlgebraicRules}, {@link BitwiseRules}, {@link
 * ConversionRules}, and {@link PipelineRules} to run identically against either storage engine.
 */
public interface EGraphView {
    /** Declarative rewrite rule applied during equality saturation or eager elaboration. */
    @FunctionalInterface
    interface RewriteRule {
        /**
         * Inspects {@code node} in canonical e-class {@code classId} and records any discovered
         * equivalent e-nodes or class unions via {@code recorder}.
         */
        void apply(EGraphView graph, int classId, ENode node, MatchRecorder recorder);
    }

    /** Collects rewrites discovered by a {@link RewriteRule}. */
    interface MatchRecorder {
        void union(int classId, int targetClassId);

        void addAndUnion(int classId, ENode replacement);
    }

    /** Resolves {@code id} to its canonical e-class representative. */
    int find(int id);

    /** Returns a snapshot-safe view of the e-nodes currently belonging to {@code classId}. */
    Collection<ENode> nodesIn(int classId);

    /** Returns the known constant e-node for {@code classId}, or {@code null}. */
    ENode constantOf(int classId);

    /** Returns the known {@link IntBounds} for {@code classId}, or {@code null}. */
    IntBounds boundsOf(int classId);

    /** True if {@code a == a -> true} and {@code a != a -> false} are sound for {@code classId}. */
    boolean isReflexiveEq(int classId);

    /** True if {@code classId} is guaranteed non-null (non-null const, box, this, non-null). */
    boolean isNonNull(int classId);

    /**
     * True if replacing an expression with one that omits {@code classId} is semantically sound
     * (pure, nothrow, terminating, or already materialized on a dominating statement). In the
     * cyclic {@link EGraph} every class is droppable unless marked otherwise ({@link
     * EGraph#markNonDroppable}); tracked per e-class in {@link AeGraph}.
     */
    boolean isDroppable(int classId);

    /** Registered algebraic properties for a pure {@link ENode.Op#CALL} symbol. */
    EGraph.CallProps callProps(String symbol);

    /**
     * Interns an intermediate pure e-node needed to build a rewrite RHS (without triggering
     * unbounded symmetric/associative expansion in acyclic mode).
     */
    int addHelper(ENode node);

    /**
     * True when the underlying engine already canonicalizes commutative binary operand order on
     * insertion, so rules need not emit redundant swapped {@code op(b, a)} siblings.
     */
    default boolean canonicalizesCommutative() {
        return false;
    }

    /**
     * Active symbolic dimension equality constraints ({@code where} clauses and immutable {@code
     * def} dim aliases) visible in the lifted scope ({@code BIP087-D1}).
     */
    default List<DimConstraint> dimConstraints() {
        return List.of();
    }

    /**
     * True when non-simplifying associative reassociation ({@code (x + y) + z <-> x + (y + z)}) is
     * allowed at the current rewrite step (always {@code true} in cyclic {@link EGraph}; gated to
     * depth 0 in {@link AeGraph} to prevent Catalan blowup).
     */
    default boolean allowAssociativeExpansion() {
        return true;
    }

    /**
     * True when algebraic/bitwise cancelling or absorbing rules may simplify expressions involving
     * non-droppable operands, relying on the caller to retain non-droppable evaluation prefixes
     * ({@code BIP096-I1}). Always {@code false} on cyclic {@link EGraph}; {@code true} on {@link
     * AeGraph}.
     */
    default boolean allowsEffectRetainingRewrite() {
        return false;
    }

    /**
     * True when {@code a} and {@code b}, both demanded, may be evaluated in swapped order: it
     * preserves values, non-termination and memory reads, and still throws when either throws. Only
     * when both may throw can it raise the other one's exception ({@code BIP096-D4}).
     */
    default boolean canSwapOperands(int a, int b) {
        return isDroppable(a) && isDroppable(b);
    }
}
