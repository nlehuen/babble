package org.babblelang.analysis.typed;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;

/**
 * A resolved {@code class}, {@code record}, {@code object}, {@code interface}, or {@code enum}
 * declaration.
 */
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
        List<TypedEnumConstant> enumConstants,
        SourceSpan span,
        Object astOrigin) {

    /** Canonical enum constant AST-free declaration ({@code BIP056-D11}). */
    public record TypedEnumConstant(
            String name, int ordinal, TypedExpr initExpr, SourceSpan span) {}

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
        enumConstants = TypedTreeWalk.copyList(enumConstants);
    }

    public TypedTypeDecl(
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
        this(
                id,
                typeNodeId,
                kind,
                name,
                typeDescriptor,
                inFile,
                isStaticTopLevel,
                typeParameters,
                parents,
                parentTypeRefs,
                fields,
                staticFields,
                inits,
                methods,
                staticMethods,
                bodyStatements,
                staticStatements,
                hasStaticBlock,
                staticBlockSpan,
                staticBlockIsNamespaceScope,
                staticBlockDeclaredBindings,
                declaredFrameBindings,
                capturedBindings,
                hasPrimaryHeader,
                uninitializedFields,
                List.of(),
                span,
                astOrigin);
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

    public boolean isEnum() {
        return kind == ClassShape.Kind.ENUM;
    }
}
