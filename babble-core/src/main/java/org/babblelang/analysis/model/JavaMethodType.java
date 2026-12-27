package org.babblelang.analysis.model;

import java.util.List;

/**
 * The methods of a Java class with one name, selected through the class or an instance ({@code
 * BIP098-D2}).
 */
public record JavaMethodType(
        Class<?> owner,
        List<Type> typeArguments,
        List<Capability> typeArgCapabilities,
        String name,
        List<Type> methodTypeArguments)
        implements Type {
    public JavaMethodType {
        typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
        typeArgCapabilities = Type.normalizeCaps(typeArguments, typeArgCapabilities);
        methodTypeArguments =
                methodTypeArguments != null ? List.copyOf(methodTypeArguments) : List.of();
    }

    public JavaMethodType(Class<?> owner, List<Type> typeArguments, String name) {
        this(owner, typeArguments, List.of(), name, List.of());
    }

    public JavaMethodType(
            Class<?> owner, List<Type> typeArguments, String name, List<Type> methodTypeArguments) {
        this(owner, typeArguments, List.of(), name, methodTypeArguments);
    }

    @Override
    public String toString() {
        return owner.getName() + "." + name;
    }
}
