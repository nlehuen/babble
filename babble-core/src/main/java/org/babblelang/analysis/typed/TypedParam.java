package org.babblelang.analysis.typed;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;

/** A resolved parameter of a {@link TypedCallable} (function, primary ctor, or {@code init}). */
public record TypedParam(
        int index,
        BindingId binding,
        String name,
        Type type,
        Type declaredType,
        boolean isVar,
        boolean isPrivate,
        boolean isFieldParam,
        int memberIndex,
        boolean isRest,
        boolean isNullableRest,
        boolean isKeywordOnly,
        boolean isMut,
        boolean isShared,
        boolean isUnique,
        boolean inCallingClause,
        TypedExpr defaultValue,
        int widenRank,
        LoweringTargets.JavaSamTarget samTarget,
        String checkedType,
        SourceSpan span,
        Object astOrigin) {

    public boolean hasDefault() {
        return defaultValue != null;
    }

    public boolean hasExplicitType() {
        return declaredType != null;
    }
}
