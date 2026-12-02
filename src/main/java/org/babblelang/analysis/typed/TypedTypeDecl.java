package org.babblelang.analysis.typed;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.TypeNode;
import org.babblelang.common.ClassShape;

/** A resolved {@code class}, {@code record}, {@code object}, or {@code interface} declaration. */
public record TypedTypeDecl(
        int id,
        String typeNodeId,
        ClassShape.Kind kind,
        String name,
        TypeNode typeNode,
        boolean inFile,
        boolean isStaticTopLevel,
        List<String> typeParameters,
        List<Object> parents,
        List<TypedTypeRef> parentTypeRefs,
        List<TypedFieldDecl> fields,
        List<TypedFieldDecl> staticFields,
        List<TypedCallable> inits,
        List<TypedCallable> methods,
        List<TypedCallable> staticMethods,
        List<TypedExpr> bodyStatements,
        List<TypedExpr> staticStatements,
        boolean hasStaticBlock,
        SourceSpan staticBlockSpan,
        boolean staticBlockIsNamespaceScope,
        List<BindingId> staticBlockDeclaredBindings,
        List<BindingId> declaredFrameBindings,
        List<BindingId> capturedBindings,
        boolean hasPrimaryHeader,
        Set<String> uninitializedFields,
        SourceSpan span,
        Object astOrigin) {

    public TypedTypeDecl {
        typeParameters = typeParameters != null ? List.copyOf(typeParameters) : List.of();
        parents = parents != null ? List.copyOf(parents) : List.of();
        parentTypeRefs = parentTypeRefs != null ? List.copyOf(parentTypeRefs) : List.of();
        fields = fields != null ? List.copyOf(fields) : List.of();
        staticFields = staticFields != null ? List.copyOf(staticFields) : List.of();
        inits = inits != null ? List.copyOf(inits) : List.of();
        methods = methods != null ? List.copyOf(methods) : List.of();
        staticMethods = staticMethods != null ? List.copyOf(staticMethods) : List.of();
        bodyStatements = bodyStatements != null ? List.copyOf(bodyStatements) : List.of();
        staticStatements = staticStatements != null ? List.copyOf(staticStatements) : List.of();
        staticBlockDeclaredBindings =
                staticBlockDeclaredBindings != null
                        ? List.copyOf(staticBlockDeclaredBindings)
                        : List.of();
        declaredFrameBindings =
                declaredFrameBindings != null ? List.copyOf(declaredFrameBindings) : List.of();
        capturedBindings = capturedBindings != null ? List.copyOf(capturedBindings) : List.of();
        uninitializedFields =
                uninitializedFields != null ? Set.copyOf(uninitializedFields) : Set.of();
    }

    public boolean isInterface() {
        return kind == ClassShape.Kind.INTERFACE;
    }

    public boolean isObject() {
        return kind == ClassShape.Kind.OBJECT;
    }

    public boolean isValueClass() {
        return kind == ClassShape.Kind.VALUE_CLASS;
    }
}
