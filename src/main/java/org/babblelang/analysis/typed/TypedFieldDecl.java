package org.babblelang.analysis.typed;

import java.util.List;
import org.babblelang.analysis.Capability;
import org.babblelang.analysis.Type;

/** A resolved instance or static field/method member of a {@link TypedTypeDecl}. */
public record TypedFieldDecl(
        int index,
        String name,
        BindingId binding,
        Type type,
        Capability capability,
        boolean isVar,
        boolean isPrivate,
        boolean isStatic,
        boolean isParamField,
        boolean isMethod,
        boolean isOverload,
        TypedExpr initializer,
        int methodCallableId,
        List<Integer> overloadCallableIds,
        SourceSpan span,
        Object astOrigin) {

    public TypedFieldDecl {
        overloadCallableIds =
                overloadCallableIds != null ? List.copyOf(overloadCallableIds) : List.of();
    }

    public boolean hasInitializer() {
        return initializer != null;
    }
}
