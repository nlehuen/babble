package org.babblelang.analysis;

import org.babblelang.analysis.model.Type;

/**
 * AST-free diagnostic, case-purity, and immutability callback port used by {@link
 * EffectEscapeRules} and {@link CallTransfer} ({@code BIP052-I1}).
 */
interface EffectDiagnosticPort {
    void report(String message, Object siteKey);

    default void checkCaseTargetMutation(
            Reachability.Origin target, String reason, Object siteKey, boolean shallow) {}

    default void checkCaseConsume(Object declKey, String action, Object siteKey) {}

    default void checkCaseFrameWrite(Object siteKey) {}

    default void checkCaseForwardedCallback(Object siteKey) {}

    default void recordReturnedFrameLocals(Reachability.Origin retOrigin) {}

    default boolean isEncapsulatedPrivateField(String fieldName) {
        return false;
    }

    default void recordPrivateFieldEscape(Reachability.Origin orig) {}

    boolean isDeeplyImmutable(Type type);
}
