package org.babblelang.analysis.typed;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.SourceSpan;

/**
 * Resolved declaration and frame-capture metadata for a {@link BindingId}, replacing {@code
 * Resolution.Variable} and {@code TypingResults.declarationTypes} downstream.
 */
public record BindingInfo(
        BindingId id,
        Type type,
        Type declaredType,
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
        VariableKind resolutionKind,
        boolean isCell,
        boolean isCapturedByValue,
        boolean isUsed,
        SourceSpan span,
        Object astOrigin) {

    public boolean isCaptured() {
        return isCell || isCapturedByValue;
    }

    public boolean mayBeUndefined() {
        return resolutionKind == VariableKind.DEFINITION
                || (resolutionKind == VariableKind.PARAMETER && isCell);
    }
}
