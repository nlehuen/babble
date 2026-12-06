package org.babblelang.analysis.typed;

import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.common.SourceSpan;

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
        Capability capability,
        boolean inCallingClause,
        TypedExpr defaultValue,
        int widenRank,
        LoweringTargets.JavaSamTarget samTarget,
        String checkedType,
        SourceSpan span,
        Object astOrigin) {

    public TypedParam {
        capability = capability != null ? capability : Capability.CONST_BORROWED;
    }

    public boolean isMut() {
        return capability.isMut();
    }

    public boolean isShared() {
        return capability.isShared();
    }

    public boolean isUnique() {
        return capability.isUnique();
    }

    public boolean hasDefault() {
        return defaultValue != null;
    }

    public boolean hasExplicitType() {
        return declaredType != null;
    }
}
