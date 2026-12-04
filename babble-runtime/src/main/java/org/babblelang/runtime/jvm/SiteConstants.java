package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandles;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.common.OpSite;

/**
 * {@code CONSTANT_Dynamic} ({@code condy}) bootstrap methods for materializing {@link CallSite},
 * {@link OpSite}, and {@link ClassShape} constants lazily on the JVM without coupling {@code
 * org.babblelang.common} to {@code java.lang.invoke} or pulling these types into array-only {@link
 * BabbleConstants} users.
 */
public final class SiteConstants {
    private SiteConstants() {}

    public static CallSite callSite(
            MethodHandles.Lookup lookup,
            String name,
            Class<CallSite> type,
            String sourceName,
            int line,
            String calleeText,
            String packedArgTexts) {
        return new CallSite(
                sourceName, line, calleeText, BabbleConstants.unpackStrings(packedArgTexts));
    }

    public static OpSite opSite(
            MethodHandles.Lookup lookup,
            String name,
            Class<OpSite> type,
            String leftText,
            String rightText) {
        return new OpSite(leftText, rightText);
    }

    public static ClassShape classShape(
            MethodHandles.Lookup lookup, String name, Class<ClassShape> type, String encoded) {
        return ClassShape.decode(encoded);
    }
}
