package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.List;

/**
 * Facade aggregating Babble's modular, strictly bit-exact {@code -O2} tensor E-graph rewrite rules,
 * two-stage saturation schedule, and contiguity/element-count cost model ({@code BIP076-I3}, {@code
 * BIP085-D1}–{@code D4}).
 *
 * <p>Zero AST or HIR dependencies: operates purely on {@link ENode} / {@link EGraphView} so all
 * rule families can be unit-tested independently in {@code TensorRulesTestCase} and verified via Z3
 * SMT ({@code BIP085-D7}).
 */
public final class TensorRules {
    public static final String MAX_NODES_PROP = "babble.tensor.egraph.maxNodes";
    public static final int DEFAULT_MAX_NODES = 512;
    public static final int STAGE1_MAX_ITERS = 6;
    public static final int STAGE2_MAX_ITERS = 4;

    private TensorRules() {}

    public static int configuredMaxNodes() {
        return parseMaxNodes(System.getProperty(MAX_NODES_PROP));
    }

    public static int parseMaxNodes(String prop) {
        if (prop != null && !prop.isBlank()) {
            try {
                int parsed = Integer.parseInt(prop.trim());
                if (parsed > 0) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // Fall back to default budget on invalid system property value.
            }
        }
        return DEFAULT_MAX_NODES;
    }

    public static List<EGraphView.RewriteRule> stage1NormalRules() {
        List<EGraphView.RewriteRule> rules = new ArrayList<>();
        rules.addAll(TensorViewRules.normalRules());
        rules.addAll(TensorAlgebraRules.normalRules());
        rules.addAll(TensorLinearRules.normalRules());
        rules.addAll(TensorIntegralRules.normalRules());
        return List.copyOf(rules);
    }

    public static List<EGraphView.RewriteRule> stage1ExpansiveRules() {
        List<EGraphView.RewriteRule> rules = new ArrayList<>();
        rules.addAll(TensorViewRules.expansiveRules());
        rules.addAll(TensorAlgebraRules.expansiveRules());
        rules.addAll(TensorLinearRules.expansiveRules());
        rules.addAll(TensorIntegralRules.expansiveRules());
        return List.copyOf(rules);
    }

    public static List<EGraphView.RewriteRule> stage2FusionRules() {
        return TensorFusionRules.fusionRules();
    }

    /**
     * Builds the default two-stage saturation schedule ({@code BIP085-D4}): Stage 1 runs algebraic,
     * view, linear, and integral rules with backoff capped at 75% of {@code maxNodes}, reserving
     * guaranteed headroom for Stage 2 kernel fusion.
     */
    public static List<EGraph.Stage> stages(int maxNodes) {
        int cap = Math.max(16, maxNodes);
        int stage1Budget = Math.max(16, (cap * 3) / 4);
        return List.of(
                new EGraph.Stage(
                        stage1NormalRules(),
                        stage1ExpansiveRules(),
                        STAGE1_MAX_ITERS,
                        stage1Budget),
                new EGraph.Stage(stage2FusionRules(), List.of(), STAGE2_MAX_ITERS, cap));
    }

    /** Flat list of all tensor rules (convenience helper for single-stage saturation tests). */
    public static List<EGraphView.RewriteRule> allRules() {
        List<EGraphView.RewriteRule> all = new ArrayList<>();
        all.addAll(stage1NormalRules());
        all.addAll(stage1ExpansiveRules());
        all.addAll(stage2FusionRules());
        return List.copyOf(all);
    }

    public static EGraph.CostModel costModel() {
        return TensorCostModel.treeCostModel();
    }

    public static EGraph.RichCostModel richCostModel() {
        return TensorCostModel.richCostModel();
    }

    /** Self cost of a single {@link ENode} (shared with DAG cost evaluation). */
    public static int nodeSelfCost(ENode node) {
        return TensorCostModel.nodeSelfCost(node);
    }

    public static TensorInfo infoOf(ENode node) {
        return TensorRuleSupport.infoOf(node);
    }
}
