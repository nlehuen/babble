package org.babblelang.analysis.typed;

import java.util.List;
import org.babblelang.analysis.LoweringTargets;
import org.babblelang.analysis.PrimitiveKind;
import org.babblelang.analysis.Type;

/**
 * ANTLR-free resolution result for a call or operator targeting an overload set ({@code BIP021},
 * {@code BIP053-I1}).
 */
public record TypedOverloadResolution(
        int altIndex,
        Type.Function altType,
        boolean exactSet,
        int directCallableId,
        boolean directTargetInFile,
        Type resultType,
        List<SplitBranch> splitBranches) {

    public record SplitBranch(
            List<LoweringTargets.OverloadSplitCheck> checks,
            int altIndex,
            Type.Function altType,
            boolean exactSet,
            int directCallableId,
            boolean directTargetInFile,
            Type resultType,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            PrimitiveKind restKind) {
        public SplitBranch {
            checks = checks != null ? List.copyOf(checks) : List.of();
        }
    }

    public TypedOverloadResolution {
        splitBranches = splitBranches != null ? List.copyOf(splitBranches) : List.of();
    }

    public boolean isSplit() {
        return !splitBranches.isEmpty();
    }
}
