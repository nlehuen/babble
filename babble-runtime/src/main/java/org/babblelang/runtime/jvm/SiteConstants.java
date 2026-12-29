package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.common.OpSite;

/**
 * {@code CONSTANT_Dynamic} ({@code condy}) bootstrap methods for materializing {@link CallSite},
 * {@link OpSite}, {@link ClassShape}, {@link CallableHandles.Meta}, {@link CompiledFunction},
 * {@link CompiledMethod}, and {@link OverloadSet} constants lazily on the JVM without {@code
 * <clinit>} method-constant tables ({@code BIP065-D3}).
 */
public final class SiteConstants {
    private SiteConstants() {}

    public static CallSite callSite(
            MethodHandles.Lookup lookup,
            String name,
            Class<CallSite> type,
            String sourceName,
            int line,
            String calleeText,
            String packedArgTexts) {
        return new CallSite(
                sourceName, line, calleeText, BabbleConstants.unpackStrings(packedArgTexts));
    }

    public static OpSite opSite(
            MethodHandles.Lookup lookup,
            String name,
            Class<OpSite> type,
            String leftText,
            String rightText) {
        return new OpSite(leftText, rightText);
    }

    public static ClassShape classShape(
            MethodHandles.Lookup lookup, String name, Class<ClassShape> type, String encoded) {
        return ClassShape.decode(encoded);
    }

    /**
     * Builds a shared {@link CallableHandles.Meta} descriptor for a compiled Babble function
     * literal.
     */
    public static CallableHandles.Meta functionMeta(
            MethodHandles.Lookup lookup,
            String name,
            Class<CallableHandles.Meta> type,
            MethodHandle target,
            int flags,
            int required,
            int kwStart,
            int restIndex,
            String fnName,
            String packedParams,
            String packedOptionals,
            String packedWidenRanks,
            String packedParamChecks,
            String packedFlagSets) {
        boolean hasSpec = (flags & CallableHandles.FLAG_HAS_SPEC) != 0;
        boolean packRest = (flags & CallableHandles.FLAG_PACK_REST) != 0;
        boolean captureFreeStatic = (flags & CallableHandles.FLAG_CAPTURE_FREE_STATIC) != 0;
        byte retHalfKind = retHalfKind(flags);
        int prefixCount = hasSpec && captureFreeStatic ? 0 : 2;
        String[] params = BabbleConstants.unpackStrings(packedParams);
        boolean[] optionals = BabbleConstants.unpackBooleans(packedOptionals);
        byte[] widenRanks = CallableHandles.unpackWidenRanks(packedWidenRanks, params.length);
        String[] paramChecks =
                packedParamChecks == null || packedParamChecks.isEmpty()
                        ? null
                        : BabbleConstants.unpackStrings(packedParamChecks);
        String resolvedName = fnName == null || fnName.isEmpty() ? null : fnName;
        return new CallableHandles.Meta(
                target,
                hasSpec,
                prefixCount,
                packRest,
                required,
                kwStart,
                restIndex,
                params,
                optionals,
                widenRanks,
                paramChecks,
                resolvedName,
                retHalfKind,
                CallableHandles.unpackFlagSets(lookup, packedFlagSets, params.length));
    }

    private static byte retHalfKind(int flags) {
        if ((flags & CallableHandles.FLAG_RET_FLOAT16) != 0) {
            return 1;
        }
        if ((flags & CallableHandles.FLAG_RET_BFLOAT16) != 0) {
            return 2;
        }
        return 0;
    }

    /**
     * Materializes a {@link CompiledMethod} singleton constant for a compiled Babble class method
     * without emitting a static {@code METHOD<k>} field or {@code <clinit>} initializer.
     */
    public static CompiledMethod compiledMethod(
            MethodHandles.Lookup lookup,
            String name,
            Class<CompiledMethod> type,
            MethodHandle target,
            int flags,
            int required,
            int kwStart,
            int restIndex,
            String memberName,
            String packedParams,
            String packedOptionals,
            String packedWidenRanks,
            String packedParamChecks,
            String packedFlagSets) {
        boolean hasSpec = (flags & CallableHandles.FLAG_HAS_SPEC) != 0;
        boolean packRest = (flags & CallableHandles.FLAG_PACK_REST) != 0;
        byte retHalfKind = retHalfKind(flags);
        String[] params = BabbleConstants.unpackStrings(packedParams);
        boolean[] optionals = BabbleConstants.unpackBooleans(packedOptionals);
        byte[] widenRanks = CallableHandles.unpackWidenRanks(packedWidenRanks, params.length);
        String[] paramChecks =
                packedParamChecks == null || packedParamChecks.isEmpty()
                        ? null
                        : BabbleConstants.unpackStrings(packedParamChecks);
        return new CompiledMethod(
                new CallableHandles.Meta(
                        target,
                        hasSpec,
                        1,
                        packRest,
                        required,
                        kwStart,
                        restIndex,
                        params,
                        optionals,
                        widenRanks,
                        paramChecks,
                        memberName,
                        retHalfKind,
                        CallableHandles.unpackFlagSets(lookup, packedFlagSets, params.length)));
    }

    /**
     * Materializes a non-virtual {@link CompiledMethod} ({@code findSpecial}) for an interface
     * {@code default} method emitted directly on a compiled {@code <Interface>} ({@code
     * BIP065-I4}).
     */
    public static CompiledMethod interfaceDefaultMethod(
            MethodHandles.Lookup lookup,
            String name,
            Class<CompiledMethod> type,
            MethodHandle target,
            Class<?> ifaceClass,
            int flags,
            int required,
            int kwStart,
            int restIndex,
            String memberName,
            String packedParams,
            String packedOptionals,
            String packedWidenRanks,
            String packedParamChecks,
            String packedFlagSets)
            throws ReflectiveOperationException {
        // The interface is passed explicitly: a handle to a default named after a public Object
        // method (toString) reveals Object as its declaring class (BIP032).
        java.lang.invoke.MethodHandleInfo info = lookup.revealDirect(target);
        MethodHandle special =
                lookup.findSpecial(ifaceClass, info.getName(), info.getMethodType(), ifaceClass);
        return compiledMethod(
                lookup,
                name,
                type,
                special,
                flags,
                required,
                kwStart,
                restIndex,
                memberName,
                packedParams,
                packedOptionals,
                packedWidenRanks,
                packedParamChecks,
                packedFlagSets);
    }

    /**
     * Materializes a static {@link OverloadSet} constant for an overloaded compiled class method
     * without {@code OVERLOAD<k>} static fields or {@code <clinit>}.
     */
    public static OverloadSet overloadSet(
            MethodHandles.Lookup lookup,
            String name,
            Class<OverloadSet> type,
            String packedSigKeys,
            String packedDisplays,
            String packedArities,
            String packedParamDescs,
            Object... operands) {
        String[] sigKeys = BabbleConstants.unpackStrings(packedSigKeys);
        String[] displays = BabbleConstants.unpackStrings(packedDisplays);
        int n = sigKeys.length;
        int[] minArities = new int[n];
        int[] maxArities = new int[n];
        int[] restIndices = new int[n];
        String[] arityParts = BabbleConstants.unpackStrings(packedArities);
        for (int i = 0; i < n && i * 3 + 2 < arityParts.length; i++) {
            minArities[i] = Integer.parseInt(arityParts[i * 3]);
            maxArities[i] = Integer.parseInt(arityParts[i * 3 + 1]);
            restIndices[i] = Integer.parseInt(arityParts[i * 3 + 2]);
        }
        String[] packedPerAlt = BabbleConstants.unpackStrings(packedParamDescs);
        String[][] paramDescriptors = new String[n][];
        for (int i = 0; i < n; i++) {
            paramDescriptors[i] =
                    i < packedPerAlt.length
                            ? BabbleConstants.unpackStrings(packedPerAlt[i])
                            : BabbleConstants.EMPTY_STRINGS;
        }
        return OverloadSet.create(
                operands, sigKeys, displays, minArities, maxArities, restIndices, paramDescriptors);
    }

    /**
     * Materializes a {@link ClassBody} backed directly by a typed constructor {@link MethodHandle}
     * ({@code H_NEWINVOKESPECIAL <init>} or {@code H_INVOKESTATIC $new[/$<k>]}) without emitting a
     * {@code cls$*$<Name>} wrapper or {@code ClassBody$$Lambda} hidden class ({@code BIP065-I3}).
     */
    public static ClassBody constructorBody(
            MethodHandles.Lookup lookup,
            String name,
            Class<ClassBody> type,
            MethodHandle target,
            int flags,
            int required,
            int kwStart,
            int restIndex,
            String className,
            String packedParams,
            String packedOptionals,
            String packedWidenRanks,
            String packedParamChecks,
            String packedFlagSets) {
        boolean packRest = (flags & CallableHandles.FLAG_PACK_REST) != 0;
        boolean singleton = (flags & CallableHandles.FLAG_CAPTURE_FREE_STATIC) != 0;
        int prefixCount = singleton ? 0 : 1;
        String[] params = BabbleConstants.unpackStrings(packedParams);
        boolean[] optionals = BabbleConstants.unpackBooleans(packedOptionals);
        byte[] widenRanks = CallableHandles.unpackWidenRanks(packedWidenRanks, params.length);
        String[] paramChecks =
                packedParamChecks == null || packedParamChecks.isEmpty()
                        ? null
                        : BabbleConstants.unpackStrings(packedParamChecks);
        CallableHandles.Meta meta =
                new CallableHandles.Meta(
                        target,
                        true,
                        prefixCount,
                        packRest,
                        required,
                        kwStart,
                        restIndex,
                        params,
                        optionals,
                        widenRanks,
                        paramChecks,
                        className,
                        (byte) 0,
                        CallableHandles.unpackFlagSets(lookup, packedFlagSets, params.length));
        return (bc, inst, args, names, site) ->
                CallableHandles.invokeConstructor(meta, bc, args, names);
    }

    /**
     * Materializes a {@link ClassBody} wrapping a {@code cls$*$<Name>} {@link MethodHandle} without
     * spinning a {@code ClassBody$$Lambda} hidden class ({@code BIP065-I3}).
     */
    public static ClassBody classBody(
            MethodHandles.Lookup lookup, String name, Class<ClassBody> type, MethodHandle target) {
        MethodHandle exact =
                target.asType(
                        java.lang.invoke.MethodType.methodType(
                                Object.class,
                                BabbleClass.class,
                                Object.class,
                                Object[].class,
                                String[].class,
                                CallSite.class));
        return (bc, inst, args, names, site) -> {
            try {
                return exact.invokeExact(bc, inst, args, names, site);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new BabbleException(t.getMessage(), t);
            }
        };
    }

    /**
     * Materializes an {@link InstanceFactory} wrapping an {@code H_NEWINVOKESPECIAL <init>} {@link
     * MethodHandle} without spinning an {@code InstanceFactory$$Lambda} hidden class ({@code
     * BIP065-I3}).
     */
    public static InstanceFactory instanceFactory(
            MethodHandles.Lookup lookup,
            String name,
            Class<InstanceFactory> type,
            MethodHandle ctorHandle) {
        if (ctorHandle.type().parameterCount() == 0) {
            MethodHandle exact0 =
                    ctorHandle.asType(java.lang.invoke.MethodType.methodType(Object.class));
            return bc -> {
                try {
                    return exact0.invokeExact();
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Throwable t) {
                    throw new BabbleException(t.getMessage(), t);
                }
            };
        }
        MethodHandle exact1 =
                ctorHandle.asType(
                        java.lang.invoke.MethodType.methodType(Object.class, BabbleClass.class));
        return bc -> {
            try {
                return exact1.invokeExact(bc);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new BabbleException(t.getMessage(), t);
            }
        };
    }
}
