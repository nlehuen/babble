package org.babblelang.analysis;

/**
 * ANTLR-free diagnostic, case-purity, and immutability callback port used by {@link
 * EffectEscapeRules} and {@link CallTransfer} ({@code BIP052-P1}).
 */
interface EffectDiagnosticPort {
    void report(String message, Object siteKey);

    default void checkCaseTargetMutation(
            Reachability.Origin target, String reason, Object siteKey, boolean shallow) {}

    default void checkCaseConsume(Object declKey, String action, Object siteKey) {}

    default void checkCaseFrameWrite(Object siteKey) {}

    default void checkCaseForwardedCallback(Object siteKey) {}

    default void recordReturnedFrameLocals(Reachability.Origin retOrigin) {}

    default boolean isDeeplyImmutable(Type type) {
        return Type.isCoreScalar(type)
                || type instanceof Type.Frozen
                || type == Type.NULL
                || type == Type.NOTHING;
    }
}
