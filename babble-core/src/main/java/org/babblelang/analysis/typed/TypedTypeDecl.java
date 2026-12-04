package org.babblelang.analysis.typed;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.ClassShape;

/** A resolved {@code class}, {@code record}, {@code object}, or {@code interface} declaration. */
public record TypedTypeDecl(
        int id,
        String typeNodeId,
        ClassShape.Kind kind,
        String name,
        TypeDescriptor typeDescriptor,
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
        typeParameters = TypedTreeWalk.copyList(typeParameters);
        parents = TypedTreeWalk.copyList(parents);
        parentTypeRefs = TypedTreeWalk.copyList(parentTypeRefs);
        fields = TypedTreeWalk.copyList(fields);
        staticFields = TypedTreeWalk.copyList(staticFields);
        inits = TypedTreeWalk.copyList(inits);
        methods = TypedTreeWalk.copyList(methods);
        staticMethods = TypedTreeWalk.copyList(staticMethods);
        bodyStatements = TypedTreeWalk.copyList(bodyStatements);
        staticStatements = TypedTreeWalk.copyList(staticStatements);
        staticBlockDeclaredBindings = TypedTreeWalk.copyList(staticBlockDeclaredBindings);
        declaredFrameBindings = TypedTreeWalk.copyList(declaredFrameBindings);
        capturedBindings = TypedTreeWalk.copyList(capturedBindings);
        uninitializedFields = TypedTreeWalk.copySet(uninitializedFields);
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
