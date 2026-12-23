package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DAG-preserving minimum-cost extractor over {@link EGraph} used by {@code -O2} tensor optimization
 * ({@code BIP076-I3}). Memoizes canonical e-classes so shared subexpressions map to identical
 * {@link EGraph.ExtractedDag} instances.
 */
public final class EGraphDagExtractor {
    private EGraphDagExtractor() {}

    public static EGraph.ExtractedDag extractDag(
            EGraph graph, int rootId, EGraph.CostModel costModel) {
        Map<Integer, EGraph.BestNode> best = graph.computeBestNodes(costModel);
        return buildDag(graph, graph.find(rootId), best, new HashMap<>(), new HashSet<>());
    }

    public static EGraph.ExtractedDag extractDag(
            EGraph graph, int rootId, EGraph.RichCostModel costModel) {
        Map<Integer, EGraph.BestNode> best = graph.computeBestNodes(costModel);
        return buildDag(graph, graph.find(rootId), best, new HashMap<>(), new HashSet<>());
    }

    private static EGraph.ExtractedDag buildDag(
            EGraph graph,
            int classId,
            Map<Integer, EGraph.BestNode> best,
            Map<Integer, EGraph.ExtractedDag> memo,
            Set<Integer> visiting) {
        int root = graph.find(classId);
        EGraph.ExtractedDag cached = memo.get(root);
        if (cached != null) {
            return cached;
        }
        EGraph.BestNode b = best.get(root);
        if (b == null) {
            throw new IllegalStateException(
                    "E-class #" + root + " has no extractable acyclic node");
        }
        if (!visiting.add(root)) {
            throw new IllegalStateException("Cycle detected extracting E-class #" + root);
        }
        ENode node = b.node();
        List<EGraph.ExtractedDag> kids;
        if (node.arity() == 0) {
            kids = List.of();
        } else {
            kids = new ArrayList<>(node.arity());
            for (int i = 0; i < node.arity(); i++) {
                kids.add(buildDag(graph, node.child(i), best, memo, visiting));
            }
        }
        visiting.remove(root);
        EGraph.ExtractedDag dag = new EGraph.ExtractedDag(root, node, List.copyOf(kids));
        memo.put(root, dag);
        return dag;
    }
}
