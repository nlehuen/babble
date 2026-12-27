package org.babblelang.analysis.typed;

import java.util.List;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;

/**
 * AST-free resolution result for a call or operator targeting an overload set ({@code BIP021},
 * {@code BIP053-I1}).
 */
public record TypedOverloadResolution(
        int altIndex,
        FunctionType altType,
        boolean exactSet,
        int directCallableId,
        boolean directTargetInFile,
        Type resultType,
        List<SplitBranch> splitBranches) {

    public record SplitBranch(
            List<LoweringTargets.OverloadSplitCheck> checks,
            int altIndex,
            FunctionType altType,
            boolean exactSet,
            int directCallableId,
            boolean directTargetInFile,
            Type resultType,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            PrimitiveKind restKind) {
        public SplitBranch {
            checks = TypedTreeWalk.copyList(checks);
        }
    }

    public TypedOverloadResolution {
        splitBranches = TypedTreeWalk.copyList(splitBranches);
    }

    public boolean isSplit() {
        return !splitBranches.isEmpty();
    }
}
