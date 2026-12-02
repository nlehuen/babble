package org.babblelang.analysis.typed;

import org.babblelang.analysis.Capability;
import org.babblelang.analysis.PrimitiveKind;
import org.babblelang.analysis.Resolution;
import org.babblelang.analysis.Type;

/**
 * Resolved declaration and frame-capture metadata for a {@link BindingId}, replacing {@link
 * Resolution.Variable} and {@code TypingResults.declarationTypes} downstream.
 */
public record BindingInfo(
        BindingId id,
        Type type,
        Type declaredType,
        Capability capability,
        PrimitiveKind primitiveKind,
        boolean isVar,
        boolean isReassigned,
        boolean isExported,
        boolean isPrivate,
        boolean inFile,
        boolean isValueAxiom,
        int ownerCallableId,
        int ownerTypeDeclId,
        int enclosingFunctionCallableId,
        boolean isMemberOrStaticDef,
        boolean isFileScope,
        boolean isStaticBodyScope,
        boolean isClassOrInterfaceBodyScope,
        boolean isFrameVar,
        Resolution.Variable.Kind resolutionKind,
        boolean isCell,
        boolean isCapturedByValue,
        boolean isUsed,
        SourceSpan span,
        Object astOrigin) {

    public boolean isCaptured() {
        return isCell || isCapturedByValue;
    }

    public boolean mayBeUndefined() {
        return resolutionKind == Resolution.Variable.Kind.DEFINITION
                || (resolutionKind == Resolution.Variable.Kind.PARAMETER && isCell);
    }
}
