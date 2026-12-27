package org.babblelang.analysis.typed;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimRoot;

/**
 * Module-wide AST-free side tables attached to a {@link TypedProgramTree} ({@code BIP053-I1},
 * {@code BIP098-D10}). Per-expression call, member, literal, and check resolutions live directly on
 * {@link TypedExpr} and {@link ResolvedTarget}.
 */
public final class TypedTypingFacts {
    public static final TypedTypingFacts EMPTY =
            new TypedTypingFacts(Map.of(), List.of(), Map.of());

    private final Map<FunctionType, Integer> functionLiteralIds;
    private final List<DimConstraint> activeDimConstraints;
    private final Map<BindingId, DimRoot> bindingDimRoots;

    public TypedTypingFacts(
            Map<FunctionType, Integer> functionLiteralIds,
            List<DimConstraint> activeDimConstraints,
            Map<BindingId, DimRoot> bindingDimRoots) {
        if (functionLiteralIds == null || functionLiteralIds.isEmpty()) {
            this.functionLiteralIds = Map.of();
        } else {
            IdentityHashMap<FunctionType, Integer> idMap =
                    new IdentityHashMap<>(functionLiteralIds);
            this.functionLiteralIds = Collections.unmodifiableMap(idMap);
        }
        this.activeDimConstraints =
                activeDimConstraints == null || activeDimConstraints.isEmpty()
                        ? List.of()
                        : List.copyOf(activeDimConstraints);
        this.bindingDimRoots =
                bindingDimRoots == null || bindingDimRoots.isEmpty()
                        ? Map.of()
                        : Collections.unmodifiableMap(new HashMap<>(bindingDimRoots));
    }

    public int functionLiteralId(FunctionType fn) {
        return fn != null ? functionLiteralIds.getOrDefault(fn, -1) : -1;
    }

    public List<DimConstraint> activeDimConstraints() {
        return activeDimConstraints;
    }

    public Map<BindingId, DimRoot> bindingDimRoots() {
        return bindingDimRoots;
    }
}
