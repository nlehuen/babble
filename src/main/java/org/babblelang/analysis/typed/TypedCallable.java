package org.babblelang.analysis.typed;

import java.util.List;
import org.babblelang.analysis.Type;

/**
 * A resolved callable in {@link TypedProgramTree}: function literal, primary class/record
 * constructor, explicit {@code init} constructor, or {@code object} {@code init} block.
 */
public record TypedCallable(
        int id,
        CallableKind kind,
        String displayName,
        Type.Function signature,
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
        int bodyWidenRank,
        SourceSpan span,
        Object astOrigin) {

    public enum CallableKind {
        FUNCTION,
        PRIMARY_CTOR,
        SECONDARY_CTOR,
        OBJECT_INIT
    }

    public TypedCallable {
        params = params != null ? List.copyOf(params) : List.of();
        initDeclaredBindings =
                initDeclaredBindings != null ? List.copyOf(initDeclaredBindings) : List.of();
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
        declaredFrameBindings =
                declaredFrameBindings != null ? List.copyOf(declaredFrameBindings) : List.of();
        capturedBindings = capturedBindings != null ? List.copyOf(capturedBindings) : List.of();
        declaredScopeNames =
                declaredScopeNames != null ? List.copyOf(declaredScopeNames) : List.of();
        declaredScopeFinals =
                declaredScopeFinals != null ? declaredScopeFinals.clone() : new boolean[0];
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
}
