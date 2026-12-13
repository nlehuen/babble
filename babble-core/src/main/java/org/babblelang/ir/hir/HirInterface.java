package org.babblelang.ir.hir;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        int line) {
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
                line);
    }
}
