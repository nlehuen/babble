package org.babblelang.analysis.typed;

import java.util.List;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;
import org.babblelang.common.SourceSpan;

/**
 * A resolved callable in {@link TypedProgramTree}: function literal, primary class/record
 * constructor, explicit {@code init} constructor, or {@code object} {@code init} block.
 */
public record TypedCallable(
        int id,
        CallableKind kind,
        String displayName,
        FunctionType signature,
        Type declaredReturnType,
        boolean inFile,
        List<TypedParam> params,
        int requiredParams,
        int keywordOnlyStart,
        int restIndex,
        boolean hasThis,
        int ownerTypeDeclId,
        int enclosingCallableId,
        String memberName,
        boolean isStaticMethod,
        boolean isInterfaceMember,
        boolean isInterfaceDefault,
        boolean isOverloadAlt,
        boolean isExported,
        boolean isPrivate,
        boolean isCompletelyUntyped,
        int ctorIndex,
        int initLine,
        SourceSpan initSpan,
        List<BindingId> initDeclaredBindings,
        ParsedEffectPrefix declaredEffects,
        java.util.Set<Integer> forwardedParams,
        java.util.Map<BindingId, Integer> pseudoForwarded,
        java.util.Map<Integer, String> pseudoForwardedNames,
        List<BindingId> declaredFrameBindings,
        List<BindingId> capturedBindings,
        boolean isNamespaceScope,
        List<String> declaredScopeNames,
        boolean[] declaredScopeFinals,
        TypedExpr body,
        SourceSpan span,
        Object astOrigin) {

    public enum CallableKind {
        FUNCTION,
        PRIMARY_CTOR,
        SECONDARY_CTOR
    }

    public TypedCallable {
        params = TypedTreeWalk.copyList(params);
        initDeclaredBindings = TypedTreeWalk.copyList(initDeclaredBindings);
        declaredEffects = declaredEffects != null ? declaredEffects : ParsedEffectPrefix.EMPTY;
        forwardedParams =
                forwardedParams != null
                        ? java.util.Set.copyOf(forwardedParams)
                        : java.util.Set.of();
        pseudoForwarded =
                pseudoForwarded != null
                        ? java.util.Map.copyOf(pseudoForwarded)
                        : java.util.Map.of();
        pseudoForwardedNames =
                pseudoForwardedNames != null
                        ? java.util.Map.copyOf(pseudoForwardedNames)
                        : java.util.Map.of();
        declaredFrameBindings = TypedTreeWalk.copyList(declaredFrameBindings);
        capturedBindings = TypedTreeWalk.copyList(capturedBindings);
        declaredScopeNames = TypedTreeWalk.copyList(declaredScopeNames);
        declaredScopeFinals = TypedTreeWalk.copyBools(declaredScopeFinals);
    }

    public boolean isFunction() {
        return kind == CallableKind.FUNCTION;
    }

    public boolean isConstructor() {
        return kind == CallableKind.PRIMARY_CTOR || kind == CallableKind.SECONDARY_CTOR;
    }

    public boolean isPrimaryConstructor() {
        return kind == CallableKind.PRIMARY_CTOR;
    }

    /** Index of the trailing heterogeneous pack rest parameter ({@code args: Args...}), or -1. */
    public int packRestIndex() {
        return signature != null ? signature.packRestIndex() : -1;
    }

    public org.babblelang.analysis.model.Capability declaredReturnCapability() {
        return declaredReturnType != null && signature != null
                ? signature.returnCapability()
                : null;
    }
}
