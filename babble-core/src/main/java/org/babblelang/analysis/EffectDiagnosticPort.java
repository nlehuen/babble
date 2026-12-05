package org.babblelang.analysis;

import java.util.Set;
import org.babblelang.analysis.model.Type;

/**
 * AST-free diagnostic, case-purity, liveness-pinning, and immutability callback port used by {@link
 * EffectEscapeRules} and {@link CallTransfer} ({@code BIP052-I1}, {@code BIP053-I2}).
 */
interface EffectDiagnosticPort {
    void report(String message, Object siteKey);

    default void checkCaseTargetMutation(
            AliasHeap.ValueRef target, String reason, Object siteKey, boolean shallow) {}

    default void checkCaseConsume(Object declKey, String action, Object siteKey) {}

    default void checkCaseFrameWrite(Object siteKey) {}

    default void checkCaseForwardedCallback(Object siteKey) {}

    default void recordReturnedFrameLocals(AliasHeap.ValueRef retRef) {}

    default boolean isEncapsulatedPrivateField(String fieldName) {
        return false;
    }

    default void recordPrivateFieldEscape(AliasHeap.ValueRef ref) {}

    /**
     * Returns the set of {@link AliasHeap.NodeId}s pinned by live closures or in-flight operands at
     * {@code siteKey} ({@code BIP053} §5.3 rule 9).
     */
    default Set<AliasHeap.NodeId> pinnedNodesAt(Object siteKey) {
        return Set.of();
    }

    default boolean isDeadAfterExpr(Object exprKey, Object bindingKey) {
        return false;
    }

    default boolean hasOnlyImmutableInterfaceSurface(Type type) {
        return false;
    }

    boolean isDeeplyImmutable(Type type);
}
