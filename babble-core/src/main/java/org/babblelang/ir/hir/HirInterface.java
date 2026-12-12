package org.babblelang.ir.hir;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.common.ClassShape;

/** Compiled {@code interface} declaration in {@link HirModule} (BIP014-I1). */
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
        int line,
        Set<String> unboxedReturnMembers,
        Map<String, Integer> unboxedReturnDefaultFunctionIds) {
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
                line,
                Set.of(),
                Map.of());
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
        unboxedReturnMembers =
                unboxedReturnMembers != null && !unboxedReturnMembers.isEmpty()
                        ? Collections.unmodifiableSet(new LinkedHashSet<>(unboxedReturnMembers))
                        : Set.of();
        unboxedReturnDefaultFunctionIds =
                unboxedReturnDefaultFunctionIds != null
                                && !unboxedReturnDefaultFunctionIds.isEmpty()
                        ? Collections.unmodifiableMap(
                                new LinkedHashMap<>(unboxedReturnDefaultFunctionIds))
                        : Map.of();
    }

    /** Stable target-neutral Babble type identifier ({@code BIP025-D3}). */
    public String typeId() {
        return shape != null ? shape.id() : null;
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
                line,
                unboxedReturnMembers,
                unboxedReturnDefaultFunctionIds);
    }

    public HirInterface withUnboxedReturnMembers(
            Set<String> newUnboxedReturnMembers,
            Map<String, Integer> newUnboxedReturnDefaultFunctionIds) {
        return new HirInterface(
                id,
                shape,
                jvmName,
                extendedJvmInterfaces,
                defaultFunctionIds,
                defaultOverloadFunctionIds,
                extendedTypes,
                body,
                staticBlock,
                line,
                newUnboxedReturnMembers,
                newUnboxedReturnDefaultFunctionIds);
    }
}
