package org.babblelang.analysis;

import com.google.errorprone.annotations.CheckReturnValue;
import java.util.Objects;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Capability;

/**
 * Result of evaluating one {@code TypedExpr} during effect and capability analysis: pairs the
 * abstract heap value reference with its non-null {@link Capability} so no evaluation branch can
 * silently omit capability propagation.
 */
@CheckReturnValue
record EvalResult(ValueRef ref, Capability cap) {
    static final EvalResult EMPTY_CONST_SHARED =
            new EvalResult(ValueRef.EMPTY, Capability.CONST_SHARED);
    static final EvalResult EMPTY_CONST_BORROWED =
            new EvalResult(ValueRef.EMPTY, Capability.CONST_BORROWED);

    EvalResult {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(cap, "cap");
    }

    static EvalResult of(ValueRef ref, Capability cap) {
        return new EvalResult(ref != null ? ref : ValueRef.EMPTY, cap);
    }

    static EvalResult constShared(ValueRef ref) {
        return (ref == null || ref == ValueRef.EMPTY)
                ? EMPTY_CONST_SHARED
                : new EvalResult(ref, Capability.CONST_SHARED);
    }

    static EvalResult constBorrowed(ValueRef ref) {
        return (ref == null || ref == ValueRef.EMPTY)
                ? EMPTY_CONST_BORROWED
                : new EvalResult(ref, Capability.CONST_BORROWED);
    }
}
