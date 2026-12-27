package org.babblelang.analysis.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An instance of a class, object literal or interface ({@code BIP098-D2}): nominal, with optional
 * named {@code dim} field refinements ({@code ModelConfig of (hiddenDim = 4096)}, {@code
 * BIP079-D3}).
 */
public record InstanceType(
        TypeDescriptor descriptor,
        List<Type> typeArguments,
        List<Capability> typeArgCapabilities,
        Map<String, TensorShape.DimExpr> dimRefinements)
        implements Type {
    public InstanceType {
        typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
        typeArgCapabilities = Type.normalizeCaps(typeArguments, typeArgCapabilities);
        dimRefinements =
                dimRefinements == null || dimRefinements.isEmpty()
                        ? Map.of()
                        : Collections.unmodifiableMap(new LinkedHashMap<>(dimRefinements));
    }

    public InstanceType(
            TypeDescriptor descriptor,
            List<Type> typeArguments,
            List<Capability> typeArgCapabilities) {
        this(descriptor, typeArguments, typeArgCapabilities, Map.of());
    }

    public InstanceType(TypeDescriptor descriptor) {
        this(descriptor, List.of(), List.of(), Map.of());
    }

    public InstanceType(TypeDescriptor descriptor, List<Type> typeArguments) {
        this(descriptor, typeArguments, List.of(), Map.of());
    }

    public Capability typeArgCapability(int index) {
        return index >= 0 && index < typeArgCapabilities.size()
                ? typeArgCapabilities.get(index)
                : Capability.CONST_SHARED;
    }

    public InstanceType withCapabilities(List<Capability> caps) {
        return new InstanceType(descriptor, typeArguments, caps, dimRefinements);
    }

    public InstanceType withDimRefinements(Map<String, TensorShape.DimExpr> refinements) {
        if (refinements == null || refinements.isEmpty()) {
            return dimRefinements.isEmpty()
                    ? this
                    : new InstanceType(descriptor, typeArguments, typeArgCapabilities, Map.of());
        }
        return new InstanceType(descriptor, typeArguments, typeArgCapabilities, refinements);
    }

    public InstanceType withoutDimRefinements() {
        return dimRefinements.isEmpty()
                ? this
                : new InstanceType(descriptor, typeArguments, typeArgCapabilities, Map.of());
    }

    @Override
    public String toString() {
        return dimRefinements.isEmpty()
                ? (typeArguments.isEmpty()
                        ? descriptor.name
                        : descriptor.name
                                + TypeWalk.formatTypeArgs(typeArguments, typeArgCapabilities))
                : TypeWalk.formatInstance(this);
    }
}
