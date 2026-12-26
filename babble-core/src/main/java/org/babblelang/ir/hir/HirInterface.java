package org.babblelang.ir.hir;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.common.ClassShape;

/**
 * Compiled {@code interface} declaration in {@link HirModule} (BIP014-I1).
 *
 * <p>{@code fieldNominalDescriptors} maps each instance field the interface declares to the nominal
 * reference descriptor of its declared type ({@code NominalRefTypes}), for fields of a {@code
 * string}, class, enum, interface or array type; backends may type a read of the field with it
 * ({@code BIP071-D13}).
 */
public record HirInterface(
        int id,
        ClassShape shape,
        String jvmName,
        List<String> extendedJvmInterfaces,
        Map<String, Integer> defaultFunctionIds,
        Map<String, List<Integer>> defaultOverloadFunctionIds,
        List<HirTypeRef> extendedTypes,
        List<HirExpr> body,
        HirStaticBlock staticBlock,
        Map<String, String> fieldNominalDescriptors,
        int line,
        boolean isSealed,
        List<String> permittedSubtypeJvmNames) {
    public HirInterface(
            int id,
            ClassShape shape,
            String jvmName,
            List<String> extendedJvmInterfaces,
            Map<String, Integer> defaultFunctionIds,
            Map<String, List<Integer>> defaultOverloadFunctionIds,
            List<HirTypeRef> extendedTypes,
            List<HirExpr> body,
            HirStaticBlock staticBlock,
            Map<String, String> fieldNominalDescriptors,
            int line) {
        this(
                id,
                shape,
                jvmName,
                extendedJvmInterfaces,
                defaultFunctionIds,
                defaultOverloadFunctionIds,
                extendedTypes,
                body,
                staticBlock,
                fieldNominalDescriptors,
                line,
                false,
                List.of());
    }

    public HirInterface {
        extendedJvmInterfaces = List.copyOf(extendedJvmInterfaces);
        defaultFunctionIds = Collections.unmodifiableMap(new LinkedHashMap<>(defaultFunctionIds));
        Map<String, List<Integer>> ovCopy = new LinkedHashMap<>();
        if (defaultOverloadFunctionIds != null) {
            defaultOverloadFunctionIds.forEach((k, v) -> ovCopy.put(k, List.copyOf(v)));
        }
        defaultOverloadFunctionIds = Collections.unmodifiableMap(ovCopy);
        extendedTypes = List.copyOf(extendedTypes);
        body = List.copyOf(body);
        fieldNominalDescriptors =
                fieldNominalDescriptors != null
                        ? Collections.unmodifiableMap(new LinkedHashMap<>(fieldNominalDescriptors))
                        : Map.of();
        permittedSubtypeJvmNames =
                permittedSubtypeJvmNames != null
                        ? List.copyOf(permittedSubtypeJvmNames)
                        : List.of();
    }

    /** Stable target-neutral Babble type identifier ({@code BIP025-D3}). */
    public String typeId() {
        return shape != null ? shape.id() : null;
    }

    public String displayName() {
        return HirClass.displayNameFromJvm(jvmName, shape);
    }

    public HirInterface withBodyAndStatic(List<HirExpr> newBody, HirStaticBlock newStatic) {
        return new HirInterface(
                id,
                shape,
                jvmName,
                extendedJvmInterfaces,
                defaultFunctionIds,
                defaultOverloadFunctionIds,
                extendedTypes,
                newBody,
                newStatic,
                fieldNominalDescriptors,
                line,
                isSealed,
                permittedSubtypeJvmNames);
    }
}
