package org.babblelang.analysis.effects;

import java.util.Collection;
import java.util.Set;
import org.babblelang.analysis.model.Type;

/**
 * AST-free diagnostic, case-purity, liveness-pinning, and immutability callback port used by {@link
 * EffectEscapeRules} and {@link CallTransfer} ({@code BIP052-I1}, {@code BIP053-I2}).
 */
interface EffectDiagnosticPort {
    void report(String message, Object siteKey);

    default void checkCaseTargetMutation(
            AliasHeapModel.ValueRef target, String reason, Object siteKey, boolean shallow) {}

    default void checkCaseConsume(Object declKey, String action, Object siteKey) {}

    default void checkCaseFrameWrite(Object siteKey) {}

    default void checkCaseForwardedCallback(Object siteKey) {}

    default void recordReturnedFrameLocals(AliasHeapModel.ValueRef retRef) {}

    default boolean isEncapsulatedPrivateField(String fieldName) {
        return false;
    }

    default void recordPrivateFieldEscape(AliasHeapModel.ValueRef ref) {}

    default void checkNoLiveTensorBorrow(
            AliasHeapModel.ValueRef target, String reason, Object siteKey) {}

    /**
     * Returns the set of {@link AliasHeapModel.NodeId}s pinned by live closures or in-flight
     * operands at {@code siteKey} ({@code BIP053} §5.3 rule 9).
     */
    default Set<AliasHeapModel.NodeId> pinnedNodesAt(Object siteKey) {
        return Set.of();
    }

    default boolean isDeadAfterExpr(Object exprKey, Object bindingKey) {
        return false;
    }

    /**
     * Returns the bindings live immediately after {@code siteKey} for intra-procedural {@link
     * BorrowLiveness} checking ({@code BIP053} §4.6).
     */
    default Collection<?> liveBindingsAt(Object siteKey) {
        return Set.of();
    }

    /** Human-readable name for a binding key in diagnostics. */
    default String bindingDisplayName(Object binding) {
        return String.valueOf(binding);
    }

    default boolean hasOnlyImmutableInterfaceSurface(Type type) {
        return false;
    }

    default boolean isCapturedClassDef(Object binding) {
        return false;
    }

    default boolean isScopedConstBorrowedOuter(Object binding) {
        return false;
    }

    boolean isDeeplyImmutable(Type type);
}
