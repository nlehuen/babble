package org.babblelang.analysis.model;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Shared JVM method-name resolution for compiled Babble classes, enums, and interfaces ({@code
 * BIP065-D1}).
 *
 * <p>Emits clean unprefixed Babble member names ({@code hit}, {@code distance}, {@code normSq},
 * {@code toString}) with native JVM descriptor overloading, escaping to {@code m$<name>} (or {@code
 * em$<name>} on {@code enum}s) only when colliding with JVM-reserved {@link Object}/{@link Enum}
 * methods, {@code $babble$*} runtime hooks, incompatible implemented Java interface methods, or
 * incompatible optional-mask ancestor Babble interface methods.
 */
public final class JvmMethodNames {
    private static final Set<String> RESERVED_OBJECT_AND_ENUM_FINAL =
            Set.of(
                    "getClass",
                    "notify",
                    "notifyAll",
                    "wait",
                    "clone",
                    "finalize",
                    "equals",
                    "hashCode",
                    "getDeclaringClass",
                    "describeConstable");

    private static final Set<String> RESERVED_ON_ENUM =
            Set.of("compareTo", "values", "valueOf", "fromValue", "fromValueBoxed");

    private static final String ARRAY_METHOD_PARAM_KEY =
            "([Ljava/lang/Object;[Ljava/lang/String;Lorg/babblelang/common/CallSite;)";

    private JvmMethodNames() {}

    /**
     * Whether a user {@code toString} method can emit directly as {@code public String toString()}.
     */
    public static boolean isDirectObjectToString(
            String memberName,
            LoweringTargets.FunctionSignature sig,
            boolean nonNullStringReturn,
            boolean staticMethodSafe) {
        return "toString".equals(memberName)
                && staticMethodSafe
                && nonNullStringReturn
                && sig != null
                && sig.hasSpec()
                && sig.parameterKinds().length == 0
                && !sig.hasOptionalMask()
                && NominalRefTypes.STRING_DESC.equals(sig.returnJvmDescriptor());
    }

    /**
     * Resolves the base (pre-overload-disambiguation) JVM method name for a Babble interface
     * member.
     */
    public static String interfaceBaseMethodName(
            String memberName, LoweringTargets.FunctionSignature sig) {
        if (memberName == null || memberName.isEmpty()) {
            return "m$";
        }
        if (memberName.startsWith("$") || RESERVED_OBJECT_AND_ENUM_FINAL.contains(memberName)) {
            return "m$" + memberName;
        }
        if ("toString".equals(memberName)
                && sig != null
                && sig.hasSpec()
                && sig.parameterKinds().length == 0
                && !sig.hasOptionalMask()
                && !NominalRefTypes.STRING_DESC.equals(sig.returnJvmDescriptor())) {
            return "m$toString";
        }
        return memberName;
    }

    /**
     * Resolves the JVM method names for an overloaded Babble interface member, sharing the same
     * unmangled name across alternatives whose JVM parameter descriptors differ and appending
     * {@code $<altIdx>} only when erased parameter descriptors collide.
     */
    public static List<String> resolveInterfaceOverloadMethodNames(
            String memberName, List<LoweringTargets.FunctionSignature> sigs) {
        List<String> out = new ArrayList<>(sigs.size());
        Set<String> seenParamKeys = new HashSet<>(sigs.size() * 2);
        for (int k = 0; k < sigs.size(); k++) {
            LoweringTargets.FunctionSignature sig = sigs.get(k);
            String base = interfaceBaseMethodName(memberName, sig);
            String paramKey = rawParamDescriptorKey(sig);
            if (seenParamKeys.add(base + paramKey)) {
                out.add(base);
            } else {
                String escaped = base + "$" + k;
                seenParamKeys.add(escaped + paramKey);
                out.add(escaped);
            }
        }
        return out;
    }

    /** Resolves the JVM method name for a single non-overloaded compiled class/enum method. */
    public static String resolveClassMethodName(
            String memberName,
            LoweringTargets.FunctionSignature sig,
            boolean isEnum,
            boolean nonNullStringReturn,
            boolean staticMethodSafe,
            boolean canImplementJavaPrimitiveDirectly,
            Collection<Class<?>> javaInterfaces,
            Map<String, LoweringTargets.MemberSpec> inheritedBabbleSpecs) {
        return classBaseMethodName(
                memberName,
                sig,
                isEnum,
                nonNullStringReturn,
                staticMethodSafe,
                canImplementJavaPrimitiveDirectly,
                javaInterfaces,
                inheritedBabbleSpecs);
    }

    /**
     * Resolves the JVM method names for an overloaded compiled class/enum method, sharing the same
     * unmangled name whenever JVM parameter descriptors differ.
     */
    public static List<String> resolveClassOverloadMethodNames(
            String memberName,
            List<LoweringTargets.FunctionSignature> sigs,
            boolean isEnum,
            boolean[] nonNullStringReturns,
            boolean staticMethodSafe,
            boolean[] canImplementJavaPrimitiveDirectly,
            Collection<Class<?>> javaInterfaces,
            Map<String, LoweringTargets.MemberSpec> inheritedBabbleSpecs) {
        List<String> out = new ArrayList<>(sigs.size());
        Set<String> seenParamKeys = new HashSet<>(sigs.size() * 2);
        for (int k = 0; k < sigs.size(); k++) {
            LoweringTargets.FunctionSignature sig = sigs.get(k);
            boolean nonNullStr =
                    nonNullStringReturns != null
                            && k < nonNullStringReturns.length
                            && nonNullStringReturns[k];
            boolean directJavaOk =
                    canImplementJavaPrimitiveDirectly != null
                            && k < canImplementJavaPrimitiveDirectly.length
                            && canImplementJavaPrimitiveDirectly[k];
            String base =
                    classBaseMethodName(
                            memberName,
                            sig,
                            isEnum,
                            nonNullStr,
                            staticMethodSafe,
                            directJavaOk,
                            javaInterfaces,
                            inheritedBabbleSpecs);
            String paramKey = rawParamDescriptorKey(sig);
            if (seenParamKeys.add(base + paramKey)) {
                out.add(base);
            } else {
                String escaped = base + "$" + k;
                seenParamKeys.add(escaped + paramKey);
                out.add(escaped);
            }
        }
        return out;
    }

    /**
     * Whether a compiled Babble method whose JVM name & descriptor exactly match {@code jm} can
     * implement {@code jm} directly without a separate Java interface adaptation bridge.
     */
    public static boolean canImplementJavaMethodDirectly(
            Method jm, boolean pureNoIo, boolean hasParamChecksOrWidening) {
        if (!pureNoIo || hasParamChecksOrWidening) {
            return false;
        }
        if (!jm.getReturnType().isPrimitive()) {
            return false;
        }
        for (Class<?> pt : jm.getParameterTypes()) {
            if (!pt.isPrimitive()) {
                return false;
            }
        }
        return true;
    }

    private static String classBaseMethodName(
            String memberName,
            LoweringTargets.FunctionSignature sig,
            boolean isEnum,
            boolean nonNullStringReturn,
            boolean staticMethodSafe,
            boolean canImplementJavaPrimitiveDirectly,
            Collection<Class<?>> javaInterfaces,
            Map<String, LoweringTargets.MemberSpec> inheritedBabbleSpecs) {
        if (memberName == null || memberName.isEmpty()) {
            return "m$";
        }
        if (isEnum && RESERVED_ON_ENUM.contains(memberName)) {
            return "em$" + memberName;
        }
        if (memberName.startsWith("$") || RESERVED_OBJECT_AND_ENUM_FINAL.contains(memberName)) {
            return "m$" + memberName;
        }
        if ("toString".equals(memberName)) {
            boolean zeroJvmParams =
                    sig != null
                            && sig.hasSpec()
                            && sig.parameterKinds().length == 0
                            && !sig.hasOptionalMask();
            boolean rtSafe =
                    javaInterfaces == null
                            || javaInterfaces.isEmpty()
                            || canImplementJavaPrimitiveDirectly;
            if (zeroJvmParams
                    && (!rtSafe
                            || !isDirectObjectToString(
                                    memberName, sig, nonNullStringReturn, staticMethodSafe))) {
                return "m$toString";
            }
        }
        if (sig != null && sig.hasSpec()) {
            String rawFull = rawFullDescriptor(sig);
            if (javaInterfaces != null && !javaInterfaces.isEmpty()) {
                for (Class<?> jc : javaInterfaces) {
                    if (jc == null || !jc.isInterface() || !JavaTypes.isAccessible(jc)) {
                        continue;
                    }
                    for (Method jm : jc.getMethods()) {
                        if (Modifier.isStatic(jm.getModifiers()) || JavaTypes.isObjectMethod(jm)) {
                            continue;
                        }
                        if (memberName.equals(jm.getName())
                                && rawFull.equals(javaMethodDescriptor(jm))
                                && !canImplementJavaMethodDirectly(
                                        jm, canImplementJavaPrimitiveDirectly, false)) {
                            return "m$" + memberName;
                        }
                    }
                }
            }
            LoweringTargets.MemberSpec ancSpec =
                    inheritedBabbleSpecs != null ? inheritedBabbleSpecs.get(memberName) : null;
            if (ancSpec != null) {
                if (ancSpec.callable() && ancSpec.declaredSignature() != null) {
                    LoweringTargets.FunctionSignature ancSig = ancSpec.declaredSignature();
                    String ancName = interfaceBaseMethodName(memberName, ancSig);
                    if (memberName.equals(ancName)
                            && rawFull.equals(rawFullDescriptor(ancSig))
                            && !Arrays.equals(ancSig.optionalParams(), sig.optionalParams())) {
                        return "m$" + memberName;
                    }
                } else if (ancSpec.isOverloaded()) {
                    List<LoweringTargets.FunctionSignature> ancSigs = ancSpec.overloadSignatures();
                    List<String> ancNames =
                            resolveInterfaceOverloadMethodNames(memberName, ancSigs);
                    for (int k = 0; k < ancSigs.size(); k++) {
                        LoweringTargets.FunctionSignature ancSig = ancSigs.get(k);
                        if (memberName.equals(ancNames.get(k))
                                && rawFull.equals(rawFullDescriptor(ancSig))
                                && !Arrays.equals(ancSig.optionalParams(), sig.optionalParams())) {
                            return "m$" + memberName;
                        }
                    }
                }
            }
        }
        return memberName;
    }

    /**
     * Resolves the base JVM method name for a static method emitted onto its owning JVM class,
     * record, enum, or interface.
     */
    public static String staticOwnerBaseMethodName(String memberName, boolean isEnum) {
        if (memberName == null || memberName.isEmpty()) {
            return "m$";
        }
        if (isEnum
                && (RESERVED_ON_ENUM.contains(memberName)
                        || "name".equals(memberName)
                        || "ordinal".equals(memberName)
                        || "enumValues".equals(memberName))) {
            return "em$" + memberName;
        }
        if (memberName.startsWith("$")
                || RESERVED_OBJECT_AND_ENUM_FINAL.contains(memberName)
                || "toString".equals(memberName)) {
            return "m$" + memberName;
        }
        return memberName;
    }

    /**
     * Assigns a collision-free static JVM method name on the owning type, reserving both the
     * capture-free and closure-prefixed signatures in {@code usedOwnerMethodSigs}.
     */
    public static String assignStaticOwnerMethodName(
            String memberName,
            String resolvedParamKey,
            boolean isEnum,
            int overloadAltIdx,
            Set<String> usedOwnerMethodSigs) {
        String base = staticOwnerBaseMethodName(memberName, isEnum);
        if (tryClaimStaticOwnerMethodSig(base, resolvedParamKey, usedOwnerMethodSigs)) {
            return base;
        }
        if (overloadAltIdx >= 0) {
            String altCand = base + "$" + overloadAltIdx;
            if (tryClaimStaticOwnerMethodSig(altCand, resolvedParamKey, usedOwnerMethodSigs)) {
                return altCand;
            }
        }
        int seq = 0;
        while (true) {
            String cand = base + "$" + (seq++);
            if (tryClaimStaticOwnerMethodSig(cand, resolvedParamKey, usedOwnerMethodSigs)) {
                return cand;
            }
        }
    }

    private static boolean tryClaimStaticOwnerMethodSig(
            String cand, String resolvedParamKey, Set<String> usedOwnerMethodSigs) {
        String cfSig = cand + resolvedParamKey;
        String closSig =
                resolvedParamKey.startsWith(ARRAY_METHOD_PARAM_KEY)
                        ? cfSig
                        : cand
                                + "(Lorg/babblelang/runtime/jvm/CompiledFunction;Ljava/lang/Object;"
                                + resolvedParamKey.substring(1);
        if (usedOwnerMethodSigs.contains(cfSig) || usedOwnerMethodSigs.contains(closSig)) {
            return false;
        }
        usedOwnerMethodSigs.add(cfSig);
        usedOwnerMethodSigs.add(closSig);
        return true;
    }

    /**
     * Target-neutral JVM parameter descriptor key (with {@code L@C:}/{@code L@I:} nominal tokens).
     */
    public static String rawParamDescriptorKey(LoweringTargets.FunctionSignature sig) {
        if (sig == null || !sig.hasSpec()) {
            return ARRAY_METHOD_PARAM_KEY;
        }
        StringBuilder sb = new StringBuilder("(");
        PrimitiveKind[] kinds = sig.parameterKinds();
        for (int i = 0; i < kinds.length; i++) {
            sb.append(
                    kinds[i].isPrimitive()
                            ? NominalRefTypes.primitiveDesc(kinds[i])
                            : sig.parameterJvmDescriptor(i));
        }
        if (sig.hasOptionalMask()) {
            sb.append(sig.isLongOptionalMask() ? 'J' : 'I');
        }
        sb.append(')');
        return sb.toString();
    }

    public static String rawFullDescriptor(LoweringTargets.FunctionSignature sig) {
        if (sig == null || !sig.hasSpec()) {
            return ARRAY_METHOD_PARAM_KEY + NominalRefTypes.OBJECT_DESC;
        }
        String ret =
                sig.returnKind().isPrimitive()
                        ? NominalRefTypes.primitiveDesc(sig.returnKind())
                        : sig.returnJvmDescriptor();
        return rawParamDescriptorKey(sig) + ret;
    }

    public static String javaParamDescriptorKey(Method jm) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> pt : jm.getParameterTypes()) {
            sb.append(javaClassDescriptor(pt));
        }
        sb.append(')');
        return sb.toString();
    }

    public static String javaMethodDescriptor(Method jm) {
        return javaParamDescriptorKey(jm) + javaClassDescriptor(jm.getReturnType());
    }

    private static String javaClassDescriptor(Class<?> cls) {
        if (cls == void.class) return "V";
        if (cls == boolean.class) return "Z";
        if (cls == byte.class) return "B";
        if (cls == short.class) return "S";
        if (cls == char.class) return "C";
        if (cls == int.class) return "I";
        if (cls == long.class) return "J";
        if (cls == float.class) return "F";
        if (cls == double.class) return "D";
        if (cls.isArray()) return cls.getName().replace('.', '/');
        return "L" + cls.getName().replace('.', '/') + ";";
    }
}
