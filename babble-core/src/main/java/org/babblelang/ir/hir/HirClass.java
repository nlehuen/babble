package org.babblelang.ir.hir;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.ClassShape;

/**
 * Compiled {@code class}, {@code record}, or {@code object} declaration in {@link HirModule}
 * (BIP014-I1, BIP050-I2).
 */
public record HirClass(
        int id,
        boolean isObject,
        ClassShape shape,
        String jvmName,
        List<String> implementedJvmInterfaces,
        List<Class<?>> javaInterfaces,
        List<HirVar> declaredVars,
        List<HirVar> capturedVars,
        List<HirParam> params,
        PrimitiveKind[] memberKinds,
        int[] primDefBits,
        int primDefCount,
        Map<String, Integer> methodFunctionIds,
        Map<String, List<Integer>> overloadMethodFunctionIds,
        List<HirTypeRef> implementedTypes,
        List<HirExpr> body,
        List<HirConstructor> constructors,
        boolean allDefFieldsFinalSafe,
        HirStaticBlock staticBlock,
        boolean fastRecord,
        int fastConstructorMask,
        HirEnumInfo enumInfo,
        int line,
        String[] memberNominalDescriptors,
        Map<String, Integer> unboxedMethodFunctionIds,
        int directJvmInitMask,
        boolean singletonBabbleClass,
        Capability[] memberCapabilities,
        boolean acyclic) {
    private static Capability[] defaultMemberCapabilities(int len) {
        Capability[] caps = new Capability[Math.max(0, len)];
        Arrays.fill(caps, Capability.CONST_SHARED);
        return caps;
    }

    public HirClass(
            int id,
            boolean isObject,
            ClassShape shape,
            String jvmName,
            List<String> implementedJvmInterfaces,
            List<Class<?>> javaInterfaces,
            List<HirVar> declaredVars,
            List<HirVar> capturedVars,
            List<HirParam> params,
            PrimitiveKind[] memberKinds,
            int[] primDefBits,
            int primDefCount,
            Map<String, Integer> methodFunctionIds,
            Map<String, List<Integer>> overloadMethodFunctionIds,
            List<HirTypeRef> implementedTypes,
            List<HirExpr> body,
            List<HirConstructor> constructors,
            boolean allDefFieldsFinalSafe,
            HirStaticBlock staticBlock,
            boolean fastRecord,
            int fastConstructorMask,
            HirEnumInfo enumInfo,
            int line,
            String[] memberNominalDescriptors,
            Map<String, Integer> unboxedMethodFunctionIds,
            int directJvmInitMask,
            boolean singletonBabbleClass) {
        this(
                id,
                isObject,
                shape,
                jvmName,
                implementedJvmInterfaces,
                javaInterfaces,
                declaredVars,
                capturedVars,
                params,
                memberKinds,
                primDefBits,
                primDefCount,
                methodFunctionIds,
                overloadMethodFunctionIds,
                implementedTypes,
                body,
                constructors,
                allDefFieldsFinalSafe,
                staticBlock,
                fastRecord,
                fastConstructorMask,
                enumInfo,
                line,
                memberNominalDescriptors,
                unboxedMethodFunctionIds,
                directJvmInitMask,
                singletonBabbleClass,
                defaultMemberCapabilities(memberKinds != null ? memberKinds.length : 0),
                false);
    }

    public HirClass(
            int id,
            boolean isObject,
            ClassShape shape,
            String jvmName,
            List<String> implementedJvmInterfaces,
            List<Class<?>> javaInterfaces,
            List<HirVar> declaredVars,
            List<HirVar> capturedVars,
            List<HirParam> params,
            PrimitiveKind[] memberKinds,
            int[] primDefBits,
            int primDefCount,
            Map<String, Integer> methodFunctionIds,
            Map<String, List<Integer>> overloadMethodFunctionIds,
            List<HirTypeRef> implementedTypes,
            List<HirExpr> body,
            List<HirConstructor> constructors,
            boolean allDefFieldsFinalSafe,
            HirStaticBlock staticBlock,
            boolean fastRecord,
            int fastConstructorMask,
            HirEnumInfo enumInfo,
            int line,
            String[] memberNominalDescriptors,
            Map<String, Integer> unboxedMethodFunctionIds) {
        this(
                id,
                isObject,
                shape,
                jvmName,
                implementedJvmInterfaces,
                javaInterfaces,
                declaredVars,
                capturedVars,
                params,
                memberKinds,
                primDefBits,
                primDefCount,
                methodFunctionIds,
                overloadMethodFunctionIds,
                implementedTypes,
                body,
                constructors,
                allDefFieldsFinalSafe,
                staticBlock,
                fastRecord,
                fastConstructorMask,
                enumInfo,
                line,
                memberNominalDescriptors,
                unboxedMethodFunctionIds,
                0,
                false);
    }

    public HirClass(
            int id,
            boolean isObject,
            ClassShape shape,
            String jvmName,
            List<String> implementedJvmInterfaces,
            List<Class<?>> javaInterfaces,
            List<HirVar> declaredVars,
            List<HirVar> capturedVars,
            List<HirParam> params,
            PrimitiveKind[] memberKinds,
            int[] primDefBits,
            int primDefCount,
            Map<String, Integer> methodFunctionIds,
            Map<String, List<Integer>> overloadMethodFunctionIds,
            List<HirTypeRef> implementedTypes,
            List<HirExpr> body,
            List<HirConstructor> constructors,
            boolean allDefFieldsFinalSafe,
            HirStaticBlock staticBlock,
            boolean fastRecord,
            int fastConstructorMask,
            HirEnumInfo enumInfo,
            int line,
            String[] memberNominalDescriptors) {
        this(
                id,
                isObject,
                shape,
                jvmName,
                implementedJvmInterfaces,
                javaInterfaces,
                declaredVars,
                capturedVars,
                params,
                memberKinds,
                primDefBits,
                primDefCount,
                methodFunctionIds,
                overloadMethodFunctionIds,
                implementedTypes,
                body,
                constructors,
                allDefFieldsFinalSafe,
                staticBlock,
                fastRecord,
                fastConstructorMask,
                enumInfo,
                line,
                memberNominalDescriptors,
                Map.of());
    }

    public HirClass(
            int id,
            boolean isObject,
            ClassShape shape,
            String jvmName,
            List<String> implementedJvmInterfaces,
            List<Class<?>> javaInterfaces,
            List<HirVar> declaredVars,
            List<HirVar> capturedVars,
            List<HirParam> params,
            PrimitiveKind[] memberKinds,
            int[] primDefBits,
            int primDefCount,
            Map<String, Integer> methodFunctionIds,
            Map<String, List<Integer>> overloadMethodFunctionIds,
            List<HirTypeRef> implementedTypes,
            List<HirExpr> body,
            List<HirConstructor> constructors,
            boolean allDefFieldsFinalSafe,
            HirStaticBlock staticBlock,
            boolean fastRecord,
            int fastConstructorMask,
            HirEnumInfo enumInfo,
            int line) {
        this(
                id,
                isObject,
                shape,
                jvmName,
                implementedJvmInterfaces,
                javaInterfaces,
                declaredVars,
                capturedVars,
                params,
                memberKinds,
                primDefBits,
                primDefCount,
                methodFunctionIds,
                overloadMethodFunctionIds,
                implementedTypes,
                body,
                constructors,
                allDefFieldsFinalSafe,
                staticBlock,
                fastRecord,
                fastConstructorMask,
                enumInfo,
                line,
                org.babblelang.analysis.model.NominalRefTypes.defaultRefDescs(memberKinds),
                Map.of());
    }

    public HirClass(
            int id,
            boolean isObject,
            ClassShape shape,
            String jvmName,
            List<String> implementedJvmInterfaces,
            List<Class<?>> javaInterfaces,
            List<HirVar> declaredVars,
            List<HirVar> capturedVars,
            List<HirParam> params,
            PrimitiveKind[] memberKinds,
            int[] primDefBits,
            int primDefCount,
            Map<String, Integer> methodFunctionIds,
            Map<String, List<Integer>> overloadMethodFunctionIds,
            List<HirTypeRef> implementedTypes,
            List<HirExpr> body,
            List<HirConstructor> constructors,
            boolean allDefFieldsFinalSafe,
            HirStaticBlock staticBlock,
            boolean fastRecord,
            int fastConstructorMask,
            int line) {
        this(
                id,
                isObject,
                shape,
                jvmName,
                implementedJvmInterfaces,
                javaInterfaces,
                declaredVars,
                capturedVars,
                params,
                memberKinds,
                primDefBits,
                primDefCount,
                methodFunctionIds,
                overloadMethodFunctionIds,
                implementedTypes,
                body,
                constructors,
                allDefFieldsFinalSafe,
                staticBlock,
                fastRecord,
                fastConstructorMask,
                null,
                line);
    }

    public HirClass {
        implementedJvmInterfaces = List.copyOf(implementedJvmInterfaces);
        javaInterfaces = List.copyOf(javaInterfaces);
        declaredVars = List.copyOf(declaredVars);
        capturedVars = List.copyOf(capturedVars);
        params = List.copyOf(params);
        memberKinds = memberKinds != null ? memberKinds.clone() : new PrimitiveKind[0];
        primDefBits = primDefBits != null ? primDefBits.clone() : new int[0];
        methodFunctionIds = Collections.unmodifiableMap(new LinkedHashMap<>(methodFunctionIds));
        Map<String, List<Integer>> ovCopy = new LinkedHashMap<>();
        if (overloadMethodFunctionIds != null) {
            overloadMethodFunctionIds.forEach((k, v) -> ovCopy.put(k, List.copyOf(v)));
        }
        overloadMethodFunctionIds = Collections.unmodifiableMap(ovCopy);
        implementedTypes = List.copyOf(implementedTypes);
        body = List.copyOf(body);
        constructors = constructors != null ? List.copyOf(constructors) : List.of();
        memberNominalDescriptors =
                memberNominalDescriptors != null
                        ? memberNominalDescriptors.clone()
                        : org.babblelang.analysis.model.NominalRefTypes.defaultRefDescs(
                                memberKinds);
        unboxedMethodFunctionIds =
                unboxedMethodFunctionIds != null && !unboxedMethodFunctionIds.isEmpty()
                        ? Collections.unmodifiableMap(new LinkedHashMap<>(unboxedMethodFunctionIds))
                        : Map.of();
        memberCapabilities =
                memberCapabilities != null
                        ? memberCapabilities.clone()
                        : defaultMemberCapabilities(memberKinds.length);
    }

    /** Resolved {@code BIP053} capability of member {@code index}. */
    public Capability memberCapability(int index) {
        return memberCapabilities != null && index >= 0 && index < memberCapabilities.length
                ? memberCapabilities[index]
                : Capability.CONST_SHARED;
    }

    /** Target-neutral nominal JVM descriptor for member {@code index}. */
    public String memberNominalDescriptor(int index) {
        if (memberNominalDescriptors != null
                && index >= 0
                && index < memberNominalDescriptors.length
                && memberNominalDescriptors[index] != null) {
            return memberNominalDescriptors[index];
        }
        return index >= 0 && index < memberKinds.length
                ? org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(memberKinds[index])
                : org.babblelang.analysis.model.NominalRefTypes.OBJECT_DESC;
    }

    /** Stable target-neutral Babble type identifier ({@code BIP025-D3}). */
    public String typeId() {
        return shape != null ? shape.id() : null;
    }

    /** Whether this declaration is a Babble {@code enum} ({@code BIP056}). */
    public boolean isEnum() {
        return shape != null && shape.isEnum();
    }

    /** Whether this class/object emits a dedicated plain JVM class. */
    public boolean hasCompiledClass() {
        return jvmName != null;
    }

    /** Bitmask of primary-constructor parameters that declare a default value. */
    public int optionalParamBits() {
        return optionalParamBits(0);
    }

    /** Bitmask of constructor {@code ctorIndex} parameters that declare a default value. */
    public int optionalParamBits(int ctorIndex) {
        List<HirParam> ctorParams =
                ctorIndex >= 0 && ctorIndex < constructors.size()
                        ? constructors.get(ctorIndex).params()
                        : params;
        int bits = 0;
        for (int i = 0; i < ctorParams.size() && i < 32; i++) {
            if (ctorParams.get(i).defaultValue() != null) {
                bits |= (1 << i);
            }
        }
        return bits;
    }

    /**
     * Whether at least one constructor of this {@code record} emits a direct {@code $new} factory.
     */
    public boolean hasFastConstructors() {
        return fastRecord || fastConstructorMask != 0;
    }

    /**
     * Whether constructor {@code ctorIndex} emits a direct {@code <init>} or {@code $new} / {@code
     * $new$<k>} factory ({@code BIP065-I3}).
     */
    public boolean isFastConstructor(int ctorIndex) {
        if (ctorIndex < 0 || ctorIndex >= 32) {
            return false;
        }
        return (fastConstructorMask & (1 << ctorIndex)) != 0 || (ctorIndex == 0 && fastRecord);
    }

    /**
     * Whether constructor {@code ctorIndex} is invoked directly via {@code NEW + DUP +
     * INVOKESPECIAL <init>} with no {@code $new} static factory ({@code BIP065-I3}).
     */
    public boolean isDirectJvmInitConstructor(int ctorIndex) {
        if (ctorIndex < 0 || ctorIndex >= 32) {
            return false;
        }
        return (directJvmInitMask & (1 << ctorIndex)) != 0
                || (ctorIndex == 0 && fastRecord && optionalParamBits(0) == 0);
    }

    /**
     * Whether every constructor of this class/record has a direct typed JVM entry ({@code <init>}
     * or {@code $new[/$<k>]}) so no {@code cls$*$<Name>} wrapper is needed ({@code BIP065-I3}).
     */
    public boolean allConstructorsFast() {
        if (isObject || isEnum()) {
            return false;
        }
        if (constructors.isEmpty()) {
            return fastRecord;
        }
        for (int k = 0; k < constructors.size(); k++) {
            if (!isFastConstructor(k)) {
                return false;
            }
        }
        return true;
    }

    public String displayName() {
        return displayNameFromJvm(jvmName, shape);
    }

    public static String displayNameFromJvm(String jvmName, ClassShape shape) {
        if (jvmName != null && !jvmName.isEmpty()) {
            int slash = jvmName.lastIndexOf('/');
            String simple = slash >= 0 ? jvmName.substring(slash + 1) : jvmName;
            int dollar = simple.lastIndexOf('$');
            if (dollar > 0 && dollar + 1 < simple.length()) {
                boolean allDigits = true;
                for (int i = dollar + 1; i < simple.length(); i++) {
                    if (!Character.isDigit(simple.charAt(i))) {
                        allDigits = false;
                        break;
                    }
                }
                if (allDigits) {
                    return simple.substring(0, dollar);
                }
            }
            return simple;
        }
        return shape != null ? shape.name() : "type";
    }

    public String methodName(String member) {
        return org.babblelang.analysis.model.JvmMethodNames.interfaceBaseMethodName(member, null);
    }

    public HirClass withBodyAndStatic(
            List<HirParam> newParams, List<HirExpr> newBody, HirStaticBlock newStatic) {
        return withBodyAndStatic(newParams, newBody, constructors, newStatic);
    }

    public HirClass withBodyAndStatic(
            List<HirParam> newParams,
            List<HirExpr> newBody,
            List<HirConstructor> newConstructors,
            HirStaticBlock newStatic) {
        return new HirClass(
                id,
                isObject,
                shape,
                jvmName,
                implementedJvmInterfaces,
                javaInterfaces,
                declaredVars,
                capturedVars,
                newParams,
                memberKinds,
                primDefBits,
                primDefCount,
                methodFunctionIds,
                overloadMethodFunctionIds,
                implementedTypes,
                newBody,
                newConstructors,
                allDefFieldsFinalSafe,
                newStatic,
                fastRecord,
                fastConstructorMask,
                enumInfo,
                line,
                memberNominalDescriptors,
                unboxedMethodFunctionIds,
                directJvmInitMask,
                singletonBabbleClass,
                memberCapabilities,
                acyclic);
    }

    public HirClass withEnumInfo(HirEnumInfo newEnumInfo) {
        return new HirClass(
                id,
                isObject,
                shape,
                jvmName,
                implementedJvmInterfaces,
                javaInterfaces,
                declaredVars,
                capturedVars,
                params,
                memberKinds,
                primDefBits,
                primDefCount,
                methodFunctionIds,
                overloadMethodFunctionIds,
                implementedTypes,
                body,
                constructors,
                allDefFieldsFinalSafe,
                staticBlock,
                fastRecord,
                fastConstructorMask,
                newEnumInfo,
                line,
                memberNominalDescriptors,
                unboxedMethodFunctionIds,
                directJvmInitMask,
                singletonBabbleClass,
                memberCapabilities,
                acyclic);
    }

    public HirClass withUnboxedMethodFunctionIds(Map<String, Integer> newUnboxed) {
        return new HirClass(
                id,
                isObject,
                shape,
                jvmName,
                implementedJvmInterfaces,
                javaInterfaces,
                declaredVars,
                capturedVars,
                params,
                memberKinds,
                primDefBits,
                primDefCount,
                methodFunctionIds,
                overloadMethodFunctionIds,
                implementedTypes,
                body,
                constructors,
                allDefFieldsFinalSafe,
                staticBlock,
                fastRecord,
                fastConstructorMask,
                enumInfo,
                line,
                memberNominalDescriptors,
                newUnboxed,
                directJvmInitMask,
                singletonBabbleClass,
                memberCapabilities,
                acyclic);
    }
}
