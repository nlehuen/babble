package org.babblelang.analysis.model;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.common.ClassShape;

/**
 * AST-free lowering, signature, binding, and hierarchy value types produced by static analysis and
 * consumed by {@code ir.hir}, {@code opt}, and {@code compiler} without importing {@link
 * ScopeAnalysis} (BIP027-D3).
 */
public final class LoweringTargets {
    private LoweringTargets() {}

    /** What a {@code def} defines. */
    public enum DefKind {
        /** A lexical variable. */
        LEXICAL,
        /** A member of a class or object, initialised on the instance being constructed. */
        MEMBER,
        /** A static member of a class or interface value. */
        STATIC,
        /** A default method of an interface. */
        DEFAULT,
        /** A required member of an interface: nothing happens at runtime. */
        REQUIRED
    }

    public record DefTarget(DefKind kind, int index) {}

    public record JavaCallTarget(
            java.lang.reflect.Method method,
            boolean isStatic,
            boolean unwrapReceiver,
            boolean varArgs) {
        public JavaCallTarget(
                java.lang.reflect.Method method, boolean isStatic, boolean unwrapReceiver) {
            this(method, isStatic, unwrapReceiver, false);
        }
    }

    public record JavaConstructorTarget(
            java.lang.reflect.Constructor<?> constructor, boolean varArgs) {
        public JavaConstructorTarget(java.lang.reflect.Constructor<?> constructor) {
            this(constructor, false);
        }
    }

    public record JavaFieldTarget(
            java.lang.reflect.Field field, boolean isStatic, boolean unwrapReceiver) {}

    public record ModuleExportTarget(
            int index,
            String name,
            String moduleName,
            String moduleKey,
            boolean definitelyInitialized,
            Object constantValue,
            boolean nonNullExport) {
        public ModuleExportTarget(
                int index,
                String name,
                String moduleName,
                String moduleKey,
                boolean definitelyInitialized,
                Object constantValue) {
            this(index, name, moduleName, moduleKey, definitelyInitialized, constantValue, false);
        }

        public ModuleExportTarget(
                int index,
                String name,
                String moduleName,
                String moduleKey,
                boolean definitelyInitialized) {
            this(index, name, moduleName, moduleKey, definitelyInitialized, null, false);
        }
    }

    /**
     * Direct static JVM target of a compiled top-level exported Babble function, exported overload
     * alternative, or exported class/record/interface static method.
     */
    public record ExportedFunctionTarget(
            String moduleKey,
            String moduleName,
            String exportName,
            String ownerJvmName,
            boolean ownerIsInterface,
            String jvmMethodName,
            FunctionSignature signature,
            boolean hasMutParam,
            EffectSet effects,
            IntBounds returnBounds,
            String staticOwnerTypeId,
            String staticMemberName,
            int staticSlotIndex,
            int overloadAltIndex,
            boolean captureFreeStatic,
            int targetFunctionId,
            Type callableType) {
        public ExportedFunctionTarget {
            effects = effects != null ? effects : EffectSet.EMPTY;
        }

        public ExportedFunctionTarget(
                String moduleKey,
                String moduleName,
                String exportName,
                String ownerJvmName,
                boolean ownerIsInterface,
                String jvmMethodName,
                FunctionSignature signature,
                boolean hasMutParam,
                EffectSet effects,
                IntBounds returnBounds,
                String staticOwnerTypeId,
                String staticMemberName,
                int staticSlotIndex,
                int overloadAltIndex,
                boolean captureFreeStatic,
                int targetFunctionId) {
            this(
                    moduleKey,
                    moduleName,
                    exportName,
                    ownerJvmName,
                    ownerIsInterface,
                    jvmMethodName,
                    signature,
                    hasMutParam,
                    effects,
                    returnBounds,
                    staticOwnerTypeId,
                    staticMemberName,
                    staticSlotIndex,
                    overloadAltIndex,
                    captureFreeStatic,
                    targetFunctionId,
                    null);
        }

        public ExportedFunctionTarget(
                String moduleKey,
                String moduleName,
                String exportName,
                String ownerJvmName,
                String jvmMethodName,
                FunctionSignature signature,
                boolean hasMutParam,
                EffectSet effects,
                IntBounds returnBounds,
                String staticOwnerTypeId,
                String staticMemberName,
                int staticSlotIndex,
                int overloadAltIndex,
                boolean captureFreeStatic,
                int targetFunctionId) {
            this(
                    moduleKey,
                    moduleName,
                    exportName,
                    ownerJvmName,
                    false,
                    jvmMethodName,
                    signature,
                    hasMutParam,
                    effects,
                    returnBounds,
                    staticOwnerTypeId,
                    staticMemberName,
                    staticSlotIndex,
                    overloadAltIndex,
                    captureFreeStatic,
                    targetFunctionId);
        }

        public ExportedFunctionTarget(
                String moduleKey,
                String moduleName,
                String exportName,
                String ownerJvmName,
                String jvmMethodName,
                FunctionSignature signature,
                boolean hasMutParam,
                EffectSet effects,
                IntBounds returnBounds,
                String staticOwnerTypeId,
                String staticMemberName,
                int staticSlotIndex,
                int overloadAltIndex) {
            this(
                    moduleKey,
                    moduleName,
                    exportName,
                    ownerJvmName,
                    false,
                    jvmMethodName,
                    signature,
                    hasMutParam,
                    effects,
                    returnBounds,
                    staticOwnerTypeId,
                    staticMemberName,
                    staticSlotIndex,
                    overloadAltIndex,
                    false,
                    -1);
        }

        public ExportedFunctionTarget(
                String moduleKey,
                String moduleName,
                String exportName,
                String ownerJvmName,
                String jvmMethodName,
                FunctionSignature signature,
                boolean hasMutParam,
                EffectSet effects,
                IntBounds returnBounds) {
            this(
                    moduleKey,
                    moduleName,
                    exportName,
                    ownerJvmName,
                    false,
                    jvmMethodName,
                    signature,
                    hasMutParam,
                    effects,
                    returnBounds,
                    null,
                    null,
                    -1,
                    -1,
                    false,
                    -1);
        }

        public ExportedFunctionTarget(
                String moduleKey,
                String moduleName,
                String exportName,
                String ownerJvmName,
                String jvmMethodName,
                FunctionSignature signature,
                boolean hasMutParam,
                EffectSet effects) {
            this(
                    moduleKey,
                    moduleName,
                    exportName,
                    ownerJvmName,
                    false,
                    jvmMethodName,
                    signature,
                    hasMutParam,
                    effects,
                    null,
                    null,
                    null,
                    -1,
                    -1,
                    false,
                    -1);
        }

        public boolean isStaticMethod() {
            return staticOwnerTypeId != null;
        }

        public ExportedFunctionTarget withReturnBounds(IntBounds bounds) {
            return java.util.Objects.equals(returnBounds, bounds)
                    ? this
                    : new ExportedFunctionTarget(
                            moduleKey,
                            moduleName,
                            exportName,
                            ownerJvmName,
                            ownerIsInterface,
                            jvmMethodName,
                            signature,
                            hasMutParam,
                            effects,
                            bounds,
                            staticOwnerTypeId,
                            staticMemberName,
                            staticSlotIndex,
                            overloadAltIndex,
                            captureFreeStatic,
                            targetFunctionId);
        }

        public ExportedFunctionTarget withCaptureFreeStatic(boolean cf) {
            return captureFreeStatic == cf
                    ? this
                    : new ExportedFunctionTarget(
                            moduleKey,
                            moduleName,
                            exportName,
                            ownerJvmName,
                            ownerIsInterface,
                            jvmMethodName,
                            signature,
                            hasMutParam,
                            effects,
                            returnBounds,
                            staticOwnerTypeId,
                            staticMemberName,
                            staticSlotIndex,
                            overloadAltIndex,
                            cf,
                            targetFunctionId,
                            callableType);
        }

        public ExportedFunctionTarget withEffects(EffectSet newEffects) {
            EffectSet normalized = newEffects != null ? newEffects : EffectSet.EMPTY;
            return Objects.equals(effects, normalized)
                    ? this
                    : new ExportedFunctionTarget(
                            moduleKey,
                            moduleName,
                            exportName,
                            ownerJvmName,
                            ownerIsInterface,
                            jvmMethodName,
                            signature,
                            hasMutParam,
                            normalized,
                            returnBounds,
                            staticOwnerTypeId,
                            staticMemberName,
                            staticSlotIndex,
                            overloadAltIndex,
                            captureFreeStatic,
                            targetFunctionId,
                            callableType);
        }

        public String canonicalKey() {
            String base =
                    staticOwnerTypeId != null
                            ? "@static:" + staticOwnerTypeId + "#" + staticMemberName
                            : (moduleKey != null ? moduleKey : moduleName) + "#" + exportName;
            return overloadAltIndex >= 0 ? base + "$" + overloadAltIndex : base;
        }
    }

    public record FunctionSignature(
            PrimitiveKind[] parameterKinds,
            PrimitiveKind returnKind,
            int optionalParamBits,
            int restIndex,
            String[] parameterJvmDescriptors,
            String returnJvmDescriptor,
            boolean[] optionalParams,
            String jvmMethodName,
            Type.FlagSet[] flagSets,
            long constBorrowedParamBits) {
        public static final int MAX_TYPED_SLOTS = 240;
        public static final int MAX_OPTIONAL_MASK_PARAMS = 64;

        public FunctionSignature {
            parameterKinds = parameterKinds != null ? parameterKinds : new PrimitiveKind[0];
            returnKind = returnKind != null ? returnKind : PrimitiveKind.NONE;
            parameterJvmDescriptors =
                    parameterJvmDescriptors != null
                            ? parameterJvmDescriptors
                            : NominalRefTypes.defaultRefDescs(parameterKinds);
            returnJvmDescriptor =
                    returnJvmDescriptor != null
                            ? returnJvmDescriptor
                            : NominalRefTypes.primitiveDesc(returnKind);
            if (optionalParams != null) {
                optionalParams = optionalParams.clone();
            } else {
                optionalParams = new boolean[parameterKinds.length];
                for (int i = 0; i < parameterKinds.length && i < 32; i++) {
                    optionalParams[i] = (optionalParamBits & (1 << i)) != 0;
                }
            }
        }

        /**
         * The unboxed {@code flagset of E} parameters and result ({@code BIP082}), whose kinds do
         * not tell them from an {@code int} or {@code long}: one entry per parameter plus a last
         * one for the result, or {@code null} without any.
         */
        public FunctionSignature withFlagSets(Type[] parameterTypes, Type result) {
            Type.FlagSet[] found = null;
            for (int i = 0; i <= parameterKinds.length; i++) {
                boolean isResult = i == parameterKinds.length;
                PrimitiveKind kind = isResult ? returnKind : parameterKinds[i];
                Type type = isResult ? result : parameterTypes[i];
                if (kind.isPrimitive()
                        && type != null
                        && Type.unrefined(type) instanceof Type.FlagSet fs) {
                    if (found == null) {
                        found = new Type.FlagSet[parameterKinds.length + 1];
                    }
                    found[i] = fs;
                }
            }
            return found == null
                    ? this
                    : new FunctionSignature(
                            parameterKinds,
                            returnKind,
                            optionalParamBits,
                            restIndex,
                            parameterJvmDescriptors,
                            returnJvmDescriptor,
                            optionalParams,
                            jvmMethodName,
                            found,
                            constBorrowedParamBits);
        }

        public FunctionSignature withConstBorrowedParamBits(long bits) {
            return constBorrowedParamBits == bits
                    ? this
                    : new FunctionSignature(
                            parameterKinds,
                            returnKind,
                            optionalParamBits,
                            restIndex,
                            parameterJvmDescriptors,
                            returnJvmDescriptor,
                            optionalParams,
                            jvmMethodName,
                            flagSets,
                            bits);
        }

        /** The flagset type of parameter {@code index} when it is passed unboxed, else null. */
        public Type.FlagSet flagSet(int index) {
            return flagSets != null ? flagSets[index] : null;
        }

        /** The flagset type of the result when it is returned unboxed, else null. */
        public Type.FlagSet returnFlagSet() {
            return flagSet(parameterKinds.length);
        }

        public FunctionSignature(
                PrimitiveKind[] parameterKinds,
                PrimitiveKind returnKind,
                int optionalParamBits,
                int restIndex,
                String[] parameterJvmDescriptors,
                String returnJvmDescriptor,
                boolean[] optionalParams,
                String jvmMethodName) {
            this(
                    parameterKinds,
                    returnKind,
                    optionalParamBits,
                    restIndex,
                    parameterJvmDescriptors,
                    returnJvmDescriptor,
                    optionalParams,
                    jvmMethodName,
                    null,
                    0L);
        }

        public FunctionSignature(
                PrimitiveKind[] parameterKinds,
                PrimitiveKind returnKind,
                int optionalParamBits,
                int restIndex,
                String[] parameterJvmDescriptors,
                String returnJvmDescriptor,
                boolean[] optionalParams,
                long constBorrowedParamBits) {
            this(
                    parameterKinds,
                    returnKind,
                    optionalParamBits,
                    restIndex,
                    parameterJvmDescriptors,
                    returnJvmDescriptor,
                    optionalParams,
                    null,
                    null,
                    constBorrowedParamBits);
        }

        public FunctionSignature(
                PrimitiveKind[] parameterKinds,
                PrimitiveKind returnKind,
                int optionalParamBits,
                int restIndex,
                String[] parameterJvmDescriptors,
                String returnJvmDescriptor,
                boolean[] optionalParams) {
            this(
                    parameterKinds,
                    returnKind,
                    optionalParamBits,
                    restIndex,
                    parameterJvmDescriptors,
                    returnJvmDescriptor,
                    optionalParams,
                    null,
                    null,
                    0L);
        }

        public FunctionSignature(
                PrimitiveKind[] parameterKinds,
                PrimitiveKind returnKind,
                int optionalParamBits,
                int restIndex,
                String[] parameterJvmDescriptors,
                String returnJvmDescriptor) {
            this(
                    parameterKinds,
                    returnKind,
                    optionalParamBits,
                    restIndex,
                    parameterJvmDescriptors,
                    returnJvmDescriptor,
                    null,
                    null,
                    null,
                    0L);
        }

        public FunctionSignature withJvmMethodName(String name) {
            return java.util.Objects.equals(jvmMethodName, name)
                    ? this
                    : new FunctionSignature(
                            parameterKinds,
                            returnKind,
                            optionalParamBits,
                            restIndex,
                            parameterJvmDescriptors,
                            returnJvmDescriptor,
                            optionalParams,
                            name,
                            flagSets,
                            constBorrowedParamBits);
        }

        public boolean isConstBorrowedParam(int index) {
            return index >= 0 && index < 64 && (constBorrowedParamBits & (1L << index)) != 0L;
        }

        public FunctionSignature(PrimitiveKind[] parameterKinds, PrimitiveKind returnKind) {
            this(parameterKinds, returnKind, 0, -1);
        }

        public FunctionSignature(
                PrimitiveKind[] parameterKinds, PrimitiveKind returnKind, int optionalParamBits) {
            this(parameterKinds, returnKind, optionalParamBits, -1);
        }

        public FunctionSignature(
                PrimitiveKind[] parameterKinds,
                PrimitiveKind returnKind,
                int optionalParamBits,
                int restIndex) {
            this(
                    parameterKinds,
                    returnKind,
                    optionalParamBits,
                    restIndex,
                    NominalRefTypes.defaultRefDescs(parameterKinds),
                    NominalRefTypes.primitiveDesc(returnKind),
                    null,
                    null,
                    null,
                    0L);
        }

        public String parameterJvmDescriptor(int index) {
            if (parameterJvmDescriptors != null
                    && index >= 0
                    && index < parameterJvmDescriptors.length
                    && parameterJvmDescriptors[index] != null) {
                return parameterJvmDescriptors[index];
            }
            return index >= 0 && index < parameterKinds.length
                    ? NominalRefTypes.primitiveDesc(parameterKinds[index])
                    : NominalRefTypes.OBJECT_DESC;
        }

        public int optionalCount() {
            int count = 0;
            for (boolean b : optionalParams) {
                if (b) {
                    count++;
                }
            }
            return count;
        }

        public int optionalOrdinal(int index) {
            if (!isOptional(index)) {
                return -1;
            }
            int ord = 0;
            for (int i = 0; i < index; i++) {
                if (optionalParams[i]) {
                    ord++;
                }
            }
            return ord;
        }

        public int jvmParamSlots() {
            int slots = 0;
            for (PrimitiveKind pk : parameterKinds) {
                slots += pk.slots();
            }
            int opt = optionalCount();
            if (opt > 0) {
                slots += opt <= 32 ? 1 : 2;
            }
            return slots;
        }

        public boolean isLongOptionalMask() {
            return optionalCount() > 32;
        }

        public boolean hasOptionalMask() {
            int opt = optionalCount();
            return opt > 0 && opt <= MAX_OPTIONAL_MASK_PARAMS && jvmParamSlots() <= MAX_TYPED_SLOTS;
        }

        public boolean isOptional(int index) {
            return index >= 0 && index < optionalParams.length && optionalParams[index];
        }

        public boolean isSpread() {
            return hasSpec();
        }

        public boolean hasSpec() {
            return jvmParamSlots() <= MAX_TYPED_SLOTS
                    && optionalCount() <= MAX_OPTIONAL_MASK_PARAMS;
        }
    }

    /**
     * How a spread call argument ({@code ...e}) is adapted to its target parameter ({@code
     * BIP021-D7}).
     */
    public enum SpreadKind {
        NONE,
        AS_IS,
        TO_ITERABLE,
        TO_LIST_BORROWED,
        TO_LIST_COPY,
        TO_ARRAY,
        TO_SAM
    }

    /** Per-argument spread adaptation metadata ({@code BIP021-D7}, {@code BIP022-D7}). */
    public record SpreadAdapt(
            SpreadKind kind,
            Class<?> arrayComponentType,
            JavaSamTarget elementSamTarget,
            String arrayComponentNominalDesc) {
        public SpreadAdapt(
                SpreadKind kind, Class<?> arrayComponentType, JavaSamTarget elementSamTarget) {
            this(kind, arrayComponentType, elementSamTarget, null);
        }

        public static final SpreadAdapt NONE = new SpreadAdapt(SpreadKind.NONE, null, null);
        public static final SpreadAdapt AS_IS = new SpreadAdapt(SpreadKind.AS_IS, null, null);
        public static final SpreadAdapt TO_ITERABLE =
                new SpreadAdapt(SpreadKind.TO_ITERABLE, null, null);
        public static final SpreadAdapt TO_LIST_BORROWED =
                new SpreadAdapt(SpreadKind.TO_LIST_BORROWED, null, null);
        public static final SpreadAdapt TO_LIST_COPY =
                new SpreadAdapt(SpreadKind.TO_LIST_COPY, null, null);

        public static SpreadAdapt toArray(Class<?> componentType, JavaSamTarget elementSamTarget) {
            return new SpreadAdapt(SpreadKind.TO_ARRAY, componentType, elementSamTarget, null);
        }

        public static SpreadAdapt toArray(
                Class<?> componentType,
                JavaSamTarget elementSamTarget,
                String arrayComponentNominalDesc) {
            return new SpreadAdapt(
                    SpreadKind.TO_ARRAY,
                    componentType,
                    elementSamTarget,
                    arrayComponentNominalDesc);
        }

        public static SpreadAdapt toList(boolean borrowed, JavaSamTarget elementSamTarget) {
            if (elementSamTarget == null) {
                return borrowed ? TO_LIST_BORROWED : TO_LIST_COPY;
            }
            return new SpreadAdapt(
                    borrowed ? SpreadKind.TO_LIST_BORROWED : SpreadKind.TO_LIST_COPY,
                    null,
                    elementSamTarget);
        }

        public static SpreadAdapt toIterable(JavaSamTarget elementSamTarget) {
            return elementSamTarget == null
                    ? TO_ITERABLE
                    : new SpreadAdapt(SpreadKind.TO_ITERABLE, null, elementSamTarget);
        }

        public static SpreadAdapt toSam(JavaSamTarget elementSamTarget) {
            return elementSamTarget == null
                    ? NONE
                    : new SpreadAdapt(SpreadKind.TO_SAM, null, elementSamTarget);
        }
    }

    /**
     * Static argument binding for a Babble call ({@code BIP021-D4}, {@code BIP021-D5}, {@code
     * BIP021-D7}). {@code paramToArg[p]} is the source call-argument index {@code 0..argCount-1}
     * supplying parameter {@code p}, or {@code -1} if parameter {@code p} is omitted (or is the
     * rest parameter). {@code missingParamBits} has bit {@code p} set when {@code p < 32 &&
     * paramToArg[p] < 0 && p != restParam}.
     */
    public record ArgumentBinding(
            int[] paramToArg,
            int argCount,
            boolean reordered,
            int missingParamBits,
            int restParam,
            int[] restArgs,
            boolean[] restArgIsSpread,
            PrimitiveKind restElementKind,
            SpreadAdapt[] argAdapts,
            boolean isPackRest) {
        private static final int[] NO_INTS = new int[0];
        private static final boolean[] NO_BOOLS = new boolean[0];

        public ArgumentBinding {
            restArgs = restArgs != null ? restArgs : NO_INTS;
            restArgIsSpread = restArgIsSpread != null ? restArgIsSpread : NO_BOOLS;
            restElementKind = restElementKind != null ? restElementKind : PrimitiveKind.NONE;
        }

        public ArgumentBinding(
                int[] paramToArg,
                int argCount,
                boolean reordered,
                int missingParamBits,
                int restParam,
                int[] restArgs,
                boolean[] restArgIsSpread,
                PrimitiveKind restElementKind,
                SpreadAdapt[] argAdapts) {
            this(
                    paramToArg,
                    argCount,
                    reordered,
                    missingParamBits,
                    restParam,
                    restArgs,
                    restArgIsSpread,
                    restElementKind,
                    argAdapts,
                    false);
        }

        public boolean hasRest() {
            return restParam >= 0;
        }

        public boolean hasSpreads() {
            if (argAdapts != null) {
                for (SpreadAdapt a : argAdapts) {
                    if (a != null && a.kind() != SpreadKind.NONE) {
                        return true;
                    }
                }
            }
            for (boolean s : restArgIsSpread) {
                if (s) {
                    return true;
                }
            }
            return false;
        }

        public SpreadAdapt adaptForArg(int argIndex) {
            return argAdapts != null
                            && argIndex >= 0
                            && argIndex < argAdapts.length
                            && argAdapts[argIndex] != null
                    ? argAdapts[argIndex]
                    : SpreadAdapt.NONE;
        }

        public boolean hasOmitted() {
            for (int p = 0; p < paramToArg.length; p++) {
                if (p != restParam && paramToArg[p] < 0) {
                    return true;
                }
            }
            return false;
        }

        public int paramCount() {
            return paramToArg.length;
        }

        public boolean isIdentityPositional() {
            return !reordered
                    && !hasOmitted()
                    && !hasRest()
                    && !hasSpreads()
                    && paramToArg.length == argCount;
        }

        /**
         * Computes the callee's {@code $spec} optional-ordinal mask from {@code
         * calleeOptionalParamBits}.
         */
        public int specMaskFor(int calleeOptionalParamBits, int calleeParamCount) {
            int mask = 0;
            int optBit = 0;
            for (int p = 0; p < calleeParamCount; p++) {
                if (p < 32 && (calleeOptionalParamBits & (1 << p)) != 0) {
                    if (p >= paramToArg.length || (p != restParam && paramToArg[p] < 0)) {
                        mask |= (1 << optBit);
                    }
                    optBit++;
                }
            }
            return mask;
        }

        /**
         * Computes the callee's ordinal optional-parameter mask (up to 64 optionals) from {@code
         * calleeOptionalParams} ({@code BIP065-D4}).
         */
        public long specMaskFor(boolean[] calleeOptionalParams) {
            if (calleeOptionalParams == null) {
                return 0L;
            }
            long mask = 0L;
            int optBit = 0;
            for (int p = 0; p < calleeOptionalParams.length; p++) {
                if (calleeOptionalParams[p]) {
                    if (p >= paramToArg.length || (p != restParam && paramToArg[p] < 0)) {
                        mask |= (1L << optBit);
                    }
                    optBit++;
                }
            }
            return mask;
        }
    }

    public record ParentRef(String babbleTypeId, Class<?> javaClass) {}

    public record UnboxParamLayout(
            String recordTypeId,
            PrimitiveKind[] fieldKinds,
            String[] fieldNames,
            int[] memberIndices,
            boolean hasCtorOptionalMask,
            boolean singletonBabbleClass) {
        public UnboxParamLayout {
            fieldKinds = fieldKinds != null ? fieldKinds.clone() : new PrimitiveKind[0];
            fieldNames = fieldNames != null ? fieldNames.clone() : new String[0];
            memberIndices = memberIndices != null ? memberIndices.clone() : new int[0];
        }

        public UnboxParamLayout(
                String recordTypeId,
                PrimitiveKind[] fieldKinds,
                String[] fieldNames,
                int[] memberIndices,
                boolean hasCtorOptionalMask) {
            this(recordTypeId, fieldKinds, fieldNames, memberIndices, hasCtorOptionalMask, false);
        }

        public int fieldCount() {
            return fieldKinds.length;
        }
    }

    public record UnboxedCompanionSpec(
            UnboxParamLayout[] paramLayouts, FunctionSignature unboxedSignature) {
        public static final String SUFFIX = "$u0";

        public UnboxedCompanionSpec {
            paramLayouts = paramLayouts != null ? paramLayouts.clone() : new UnboxParamLayout[0];
        }
    }

    public record MemberSpec(
            String name,
            boolean hasDefault,
            boolean required,
            boolean callable,
            FunctionSignature declaredSignature,
            List<FunctionSignature> overloadSignatures,
            List<String> overloadSignatureKeys,
            UnboxedCompanionSpec unboxedCompanion) {
        public MemberSpec(
                String name,
                boolean hasDefault,
                boolean required,
                boolean callable,
                FunctionSignature declaredSignature) {
            this(
                    name,
                    hasDefault,
                    required,
                    callable,
                    declaredSignature,
                    List.of(),
                    List.of(),
                    null);
        }

        public MemberSpec(
                String name,
                boolean hasDefault,
                boolean required,
                boolean callable,
                FunctionSignature declaredSignature,
                List<FunctionSignature> overloadSignatures,
                List<String> overloadSignatureKeys) {
            this(
                    name,
                    hasDefault,
                    required,
                    callable,
                    declaredSignature,
                    overloadSignatures,
                    overloadSignatureKeys,
                    null);
        }

        public boolean isOverloaded() {
            return overloadSignatures != null && !overloadSignatures.isEmpty();
        }
    }

    public record TypeHierarchyInfo(
            String id,
            ClassShape.Kind kind,
            String name,
            List<ParentRef> directParents,
            Set<String> allBabbleInterfaceIds,
            Set<Class<?>> allJavaInterfaces,
            Map<String, MemberSpec> interfaceMembers,
            Map<String, Integer> javaBridgeOverloads,
            Map<String, Integer> babbleBridgeOverloads) {}

    public record SuperTargetInfo(
            String ownerTypeId,
            boolean ownerIsInterface,
            String directBabbleTypeId,
            Class<?> directJavaClass,
            String providerBabbleTypeId,
            Class<?> providerJavaClass,
            String memberName) {}

    public record IsTarget(
            String typeId, ClassShape.Kind kind, String jvmInternalName, int arrayDims) {
        public IsTarget(String typeId, ClassShape.Kind kind) {
            this(typeId, kind, null, 0);
        }

        public IsTarget(String typeId, ClassShape.Kind kind, String jvmInternalName) {
            this(typeId, kind, jvmInternalName, 0);
        }
    }

    /**
     * Java SAM interface (plus optional marker interfaces and inbound Babble parameter check
     * descriptors) for eager callable conversion ({@code BIP022-D7}, {@code BIP032}).
     */
    public record JavaSamTarget(
            Class<?> samInterface, Class<?>[] markers, String[] paramDescriptors) {
        private static final Class<?>[] NO_MARKERS = new Class<?>[0];
        private static final String[] NO_PARAM_DESCRIPTORS = new String[0];

        public JavaSamTarget {
            markers = markers == null || markers.length == 0 ? NO_MARKERS : markers.clone();
            paramDescriptors =
                    paramDescriptors == null || paramDescriptors.length == 0
                            ? NO_PARAM_DESCRIPTORS
                            : paramDescriptors.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof JavaSamTarget other
                    && samInterface == other.samInterface
                    && Arrays.equals(markers, other.markers)
                    && Arrays.equals(paramDescriptors, other.paramDescriptors);
        }

        @Override
        public int hashCode() {
            int h = 31 * Objects.hashCode(samInterface) + Arrays.hashCode(markers);
            return 31 * h + Arrays.hashCode(paramDescriptors);
        }
    }

    public record InterfaceCallTarget(
            String interfaceTypeId,
            String memberName,
            FunctionSignature signature,
            boolean guaranteedCallable) {}

    /** Per-alternative runtime metadata for {@code overload (...)} construction (BIP021-D16). */
    public record OverloadAltMetaInfo(
            String signatureKey,
            String display,
            int minArity,
            int maxArity,
            int restIndex,
            String[] paramDescriptors) {}

    /** Coercion from an overload set expression to a single alternative (BIP021-D12). */
    public record OverloadSelection(int index, String signatureKey, boolean exactSet) {}

    /** One runtime type check at a union-split argument position (BIP021-D11 #4). */
    public record OverloadSplitCheck(int argIndex, List<String> descriptors, boolean isNull) {}

    public enum ForKind {
        ARRAY,
        SLICE,
        ND_SEQ,
        FLAGSET,
        COUNTED_RANGE,
        JAVA_ITERABLE,
        JAVA_ITERATOR,
        BABBLE_TO_JAVA_ITERABLE,
        BABBLE_ITERABLE,
        BABBLE_ITERATOR,
        DYNAMIC_UNION
    }

    public record RangeTarget(PrimitiveKind elemKind, boolean stringElement, String enumTypeId) {
        public RangeTarget(PrimitiveKind elemKind, boolean stringElement) {
            this(elemKind, stringElement, null);
        }

        public boolean isEnum() {
            return enumTypeId != null;
        }
    }

    /** Compile-time constant for a {@code match} value pattern ({@code BIP038}, {@code BIP056}). */
    public record PatternConst(
            Object value,
            Class<?> enumClass,
            String enumConstantName,
            PrimitiveKind kind,
            String babbleEnumTypeId,
            String babbleEnumName,
            int babbleEnumOrdinal) {
        public PatternConst {
            kind = kind != null ? kind : PrimitiveKind.NONE;
        }

        public PatternConst(
                Object value, Class<?> enumClass, String enumConstantName, PrimitiveKind kind) {
            this(value, enumClass, enumConstantName, kind, null, null, -1);
        }

        public static PatternConst babbleEnum(
                String typeId, String enumName, String constantName, int ordinal) {
            return new PatternConst(
                    null, null, constantName, PrimitiveKind.NONE, typeId, enumName, ordinal);
        }

        public boolean isEnum() {
            return enumClass != null && enumConstantName != null;
        }

        public boolean isBabbleEnum() {
            return babbleEnumTypeId != null && babbleEnumOrdinal >= 0;
        }

        public boolean isNull() {
            return value == null && enumClass == null && babbleEnumTypeId == null;
        }
    }

    /** Type-test lowering info for {@code is T} and {@code def x: T} patterns ({@code BIP038}). */
    public record PatternTypeTarget(
            String builtin,
            IsTarget target,
            List<IsTarget> intersectionTargets,
            String descriptor) {
        public PatternTypeTarget {
            intersectionTargets =
                    intersectionTargets == null ? List.of() : List.copyOf(intersectionTargets);
        }
    }

    /** Container classification for {@code case in container} patterns ({@code BIP038}). */
    public enum MembershipKind {
        RANGE,
        COLLECTION,
        MAP,
        ARRAY,
        FLAGSET,
        DYNAMIC
    }

    public record MembershipTarget(MembershipKind kind, PrimitiveKind elemKind) {
        public MembershipTarget {
            elemKind = elemKind != null ? elemKind : PrimitiveKind.NONE;
        }
    }

    /**
     * Record destructuring lowering target for Babble and Java {@code record} patterns ({@code
     * BIP038-D6}).
     */
    public record RecordDestructureTarget(
            boolean isJavaRecord,
            String babbleTypeId,
            Class<?> javaRecordClass,
            String[] fieldNames,
            int[] babbleMemberIndices,
            PrimitiveKind[] fieldKinds,
            java.lang.reflect.Method[] javaAccessors,
            PatternTypeTarget typeTest,
            String[] fieldNominalDescriptors) {
        public RecordDestructureTarget(
                boolean isJavaRecord,
                String babbleTypeId,
                Class<?> javaRecordClass,
                String[] fieldNames,
                int[] babbleMemberIndices,
                PrimitiveKind[] fieldKinds,
                java.lang.reflect.Method[] javaAccessors,
                PatternTypeTarget typeTest) {
            this(
                    isJavaRecord,
                    babbleTypeId,
                    javaRecordClass,
                    fieldNames,
                    babbleMemberIndices,
                    fieldKinds,
                    javaAccessors,
                    typeTest,
                    NominalRefTypes.defaultRefDescs(fieldKinds));
        }

        public RecordDestructureTarget {
            fieldNames = fieldNames != null ? fieldNames.clone() : new String[0];
            babbleMemberIndices =
                    babbleMemberIndices != null ? babbleMemberIndices.clone() : new int[0];
            fieldKinds = fieldKinds != null ? fieldKinds.clone() : new PrimitiveKind[0];
            javaAccessors =
                    javaAccessors != null ? javaAccessors.clone() : new java.lang.reflect.Method[0];
            fieldNominalDescriptors =
                    fieldNominalDescriptors != null
                            ? fieldNominalDescriptors.clone()
                            : NominalRefTypes.defaultRefDescs(fieldKinds);
        }
    }

    /**
     * Sequence destructuring lowering target for {@code list} and {@code array} patterns ({@code
     * BIP038-D7}).
     */
    public record SequenceDestructureTarget(
            boolean isArray,
            boolean isTuple,
            Class<?> arrayClass,
            PrimitiveKind elemKind,
            int fixedCount,
            boolean hasRest,
            PatternTypeTarget typeTest) {
        public SequenceDestructureTarget {
            elemKind = elemKind != null ? elemKind : PrimitiveKind.NONE;
        }

        public SequenceDestructureTarget(
                boolean isArray,
                Class<?> arrayClass,
                PrimitiveKind elemKind,
                int fixedCount,
                boolean hasRest,
                PatternTypeTarget typeTest) {
            this(isArray, false, arrayClass, elemKind, fixedCount, hasRest, typeTest);
        }
    }

    public record ForLoopTarget(
            ForKind kind,
            Class<?> arrayClass,
            PrimitiveKind elemKind,
            String elemCheck,
            int elemWidenRank,
            InterfaceCallTarget iteratorInterfaceTarget,
            FunctionSignature hasNextSig,
            InterfaceCallTarget hasNextInterfaceTarget,
            FunctionSignature nextSig,
            InterfaceCallTarget nextInterfaceTarget,
            boolean indexedList) {
        public ForLoopTarget(
                ForKind kind,
                Class<?> arrayClass,
                PrimitiveKind elemKind,
                String elemCheck,
                int elemWidenRank,
                InterfaceCallTarget iteratorInterfaceTarget,
                FunctionSignature hasNextSig,
                InterfaceCallTarget hasNextInterfaceTarget,
                FunctionSignature nextSig,
                InterfaceCallTarget nextInterfaceTarget) {
            this(
                    kind,
                    arrayClass,
                    elemKind,
                    elemCheck,
                    elemWidenRank,
                    iteratorInterfaceTarget,
                    hasNextSig,
                    hasNextInterfaceTarget,
                    nextSig,
                    nextInterfaceTarget,
                    false);
        }
    }

    public enum ArrayCreationKind {
        SIZE,
        OF,
        FROM,
        SIZE_INIT,
        SIZE_FN
    }

    public record ArrayCreationTarget(
            ArrayCreationKind kind,
            PrimitiveKind elemKind,
            Class<?> componentClass,
            String babbleTypeId,
            String babbleDisplayName,
            Set<String> babbleConformIds,
            int nestedDims) {}

    public enum ArrayOpKind {
        SIZE,
        GET,
        SET,
        COPY,
        FILL,
        FILL_ALL,
        FILL_RANGE,
        COPY_OF,
        COPY_OF_STRICT,
        COPY_TO,
        GET_U8,
        GET_I16_LE,
        GET_I16_BE,
        GET_U16_LE,
        GET_U16_BE,
        GET_I32_LE,
        GET_I32_BE,
        GET_I64_LE,
        GET_I64_BE,
        GET_F32_LE,
        GET_F32_BE,
        GET_F64_LE,
        GET_F64_BE,
        SET_I16_LE,
        SET_I16_BE,
        SET_I32_LE,
        SET_I32_BE,
        SET_I64_LE,
        SET_I64_BE,
        SET_F32_LE,
        SET_F32_BE,
        SET_F64_LE,
        SET_F64_BE,
        EQUALS,
        MISMATCH,
        HASH_CODE,
        TO_STRING;

        /** Whether the result is not made of elements. */
        public boolean isQuery() {
            return switch (this) {
                case SIZE, EQUALS, MISMATCH, HASH_CODE, TO_STRING -> true;
                default -> false;
            };
        }

        public boolean isVoidWrite() {
            return switch (this) {
                case SET,
                        COPY,
                        FILL,
                        FILL_ALL,
                        FILL_RANGE,
                        COPY_TO,
                        SET_I16_LE,
                        SET_I16_BE,
                        SET_I32_LE,
                        SET_I32_BE,
                        SET_I64_LE,
                        SET_I64_BE,
                        SET_F32_LE,
                        SET_F32_BE,
                        SET_F64_LE,
                        SET_F64_BE ->
                        true;
                case SIZE,
                        GET,
                        COPY_OF,
                        COPY_OF_STRICT,
                        GET_U8,
                        GET_I16_LE,
                        GET_I16_BE,
                        GET_U16_LE,
                        GET_U16_BE,
                        GET_I32_LE,
                        GET_I32_BE,
                        GET_I64_LE,
                        GET_I64_BE,
                        GET_F32_LE,
                        GET_F32_BE,
                        GET_F64_LE,
                        GET_F64_BE,
                        EQUALS,
                        MISMATCH,
                        HASH_CODE,
                        TO_STRING ->
                        false;
            };
        }
    }

    public record ArrayOpTarget(
            ArrayOpKind kind,
            PrimitiveKind elemKind,
            Class<?> arrayClass,
            Class<?> componentClass) {}

    /** Lowering operation kind for {@code slice of T} and array slice creation ({@code BIP078}). */
    /** Domain operations on {@code flagset of E} and {@code (flagset of E)} ({@code BIP082}). */
    public enum FlagSetOpKind {
        EMPTY,
        ALL,
        OF,
        FROM_BITS,
        FROM_BITS_TRUNCATING,
        BITS,
        HAS,
        HAS_ALL,
        HAS_ANY,
        WITH,
        WITHOUT,
        IS_EMPTY,
        SIZE,
        TO_STRING,
        HASH_CODE,
        EQUALS
    }

    /** Lowering metadata for a {@code flagset of E} expression ({@code BIP082}). */
    public record FlagSetTarget(
            String enumTypeId,
            String enumName,
            boolean wide,
            boolean sparse,
            long allMask,
            long[] ordinalBits,
            String[] constantNames) {}

    public enum SliceOpKind {
        OF_ARRAY,
        OF_RANGE,
        OF_LEN,
        SUB_RANGE,
        SUB_LEN,
        SPLIT_ARRAY_AT,
        SPLIT_SLICE_AT,
        CHUNKS_ARRAY,
        CHUNKS_SLICE,
        SIZE,
        GET,
        SET,
        FILL_ALL,
        FILL_RANGE,
        COPY_TO,
        COPY_FROM_ARRAY,
        TO_ARRAY,
        EQUALS,
        MISMATCH,
        HASH_CODE,
        TO_STRING,
        GET_U8,
        GET_I16_LE,
        GET_I16_BE,
        GET_U16_LE,
        GET_U16_BE,
        GET_I32_LE,
        GET_I32_BE,
        GET_I64_LE,
        GET_I64_BE,
        GET_F32_LE,
        GET_F32_BE,
        GET_F64_LE,
        GET_F64_BE,
        SET_I16_LE,
        SET_I16_BE,
        SET_I32_LE,
        SET_I32_BE,
        SET_I64_LE,
        SET_I64_BE,
        SET_F32_LE,
        SET_F32_BE,
        SET_F64_LE,
        SET_F64_BE,
        DOT,
        SCALE,
        AXPY,
        DOT_RAW,
        SCALE_RAW,
        AXPY_RAW;

        public boolean isVoidWrite() {
            return switch (this) {
                case SET,
                        FILL_ALL,
                        FILL_RANGE,
                        COPY_TO,
                        COPY_FROM_ARRAY,
                        SET_I16_LE,
                        SET_I16_BE,
                        SET_I32_LE,
                        SET_I32_BE,
                        SET_I64_LE,
                        SET_I64_BE,
                        SET_F32_LE,
                        SET_F32_BE,
                        SET_F64_LE,
                        SET_F64_BE,
                        SCALE,
                        AXPY,
                        SCALE_RAW,
                        AXPY_RAW ->
                        true;
                default -> false;
            };
        }

        public boolean isArrayReceiver() {
            return switch (this) {
                case OF_ARRAY,
                        OF_RANGE,
                        OF_LEN,
                        SPLIT_ARRAY_AT,
                        CHUNKS_ARRAY,
                        COPY_FROM_ARRAY,
                        DOT_RAW,
                        SCALE_RAW,
                        AXPY_RAW ->
                        true;
                default -> false;
            };
        }
    }

    public record SliceOpTarget(
            SliceOpKind kind,
            PrimitiveKind elemKind,
            Class<?> arrayClass,
            Class<?> componentClass) {}

    /** Static lowering info for {@code throw expr} ({@code BIP028-D2}). */
    public record ThrowTarget(boolean isJavaThrowable) {}

    /** Static lowering info for a {@code catch} clause ({@code BIP028-D2}, {@code BIP028-D4}). */
    public record CatchTarget(
            String typeDescriptor,
            List<String> jvmCatchTypes,
            boolean catchesBabble,
            boolean catchesNonErrorAny,
            boolean catchesJavaThrowable,
            boolean skipsThrownException,
            List<IsTarget> babbleTargets) {}

    /**
     * Direct compiled Babble class/record field read target ({@code BIP014-I4}, {@code BIP034-I3}).
     */
    public record ClassFieldTarget(
            String classTypeId,
            String memberName,
            int memberIndex,
            PrimitiveKind fieldKind,
            boolean immutableField,
            boolean definitelyDefined,
            String fieldJvmDescriptor,
            boolean nonNullField,
            CoreCollectionSpec defaultCollectionKind) {
        public ClassFieldTarget {
            fieldKind = fieldKind != null ? fieldKind : PrimitiveKind.NONE;
            fieldJvmDescriptor =
                    fieldJvmDescriptor != null
                            ? fieldJvmDescriptor
                            : NominalRefTypes.primitiveDesc(fieldKind);
        }

        public ClassFieldTarget(
                String classTypeId,
                String memberName,
                int memberIndex,
                PrimitiveKind fieldKind,
                boolean immutableField,
                boolean definitelyDefined,
                String fieldJvmDescriptor) {
            this(
                    classTypeId,
                    memberName,
                    memberIndex,
                    fieldKind,
                    immutableField,
                    definitelyDefined,
                    fieldJvmDescriptor,
                    fieldKind != null && fieldKind.isPrimitive(),
                    null);
        }

        public ClassFieldTarget(
                String classTypeId,
                String memberName,
                int memberIndex,
                PrimitiveKind fieldKind,
                boolean immutableField,
                boolean definitelyDefined) {
            this(
                    classTypeId,
                    memberName,
                    memberIndex,
                    fieldKind,
                    immutableField,
                    definitelyDefined,
                    NominalRefTypes.primitiveDesc(fieldKind),
                    fieldKind != null && fieldKind.isPrimitive(),
                    null);
        }
    }

    /**
     * Direct fast constructor target for a capture-free compiled {@code record} or {@code class}
     * ({@code BIP014-I4}, {@code BIP065-I3}).
     */
    public record RecordNewTarget(
            String classTypeId,
            int ctorIndex,
            PrimitiveKind[] paramKinds,
            int optionalParamBits,
            boolean plainRecord,
            String[] paramJvmDescriptors,
            boolean valueType,
            boolean directJvmInit,
            boolean singletonBabbleClass) {
        public RecordNewTarget {
            paramKinds = paramKinds != null ? paramKinds.clone() : new PrimitiveKind[0];
            paramJvmDescriptors =
                    paramJvmDescriptors != null
                            ? paramJvmDescriptors.clone()
                            : NominalRefTypes.defaultRefDescs(paramKinds);
        }

        public RecordNewTarget(
                String classTypeId,
                int ctorIndex,
                PrimitiveKind[] paramKinds,
                int optionalParamBits,
                boolean plainRecord,
                String[] paramJvmDescriptors) {
            this(
                    classTypeId,
                    ctorIndex,
                    paramKinds,
                    optionalParamBits,
                    plainRecord,
                    paramJvmDescriptors,
                    true,
                    false,
                    false);
        }

        public RecordNewTarget(
                String classTypeId,
                int ctorIndex,
                PrimitiveKind[] paramKinds,
                int optionalParamBits,
                boolean plainRecord) {
            this(
                    classTypeId,
                    ctorIndex,
                    paramKinds,
                    optionalParamBits,
                    plainRecord,
                    NominalRefTypes.defaultRefDescs(paramKinds),
                    true,
                    false,
                    false);
        }

        public RecordNewTarget(String classTypeId, PrimitiveKind[] paramKinds) {
            this(classTypeId, 0, paramKinds, 0, true);
        }
    }

    /** Direct compiled Babble class/record method or operator call target ({@code BIP014-I4}). */
    public record DirectMethodTarget(
            String classTypeId,
            String memberName,
            int overloadAltIndex,
            FunctionSignature signature,
            boolean recordValue,
            String jvmMethodName) {
        public DirectMethodTarget(
                String classTypeId,
                String memberName,
                int overloadAltIndex,
                FunctionSignature signature,
                boolean recordValue) {
            this(classTypeId, memberName, overloadAltIndex, signature, recordValue, null);
        }
    }

    /**
     * Converged ownership and static record-type metadata of a function parameter ({@code
     * BIP014-I4}).
     */
    public record ParamOwnership(boolean mut, boolean borrow, boolean unique, String recordTypeId) {
        public static final ParamOwnership DEFAULT = new ParamOwnership(false, true, false, null);
    }

    /**
     * Declared WebAssembly host-import signature from {@code axiom wasm.<mod>.<name>: fn ...}
     * ({@code BIP025-D9}, {@code BIP073-D10}).
     */
    public record WasmImportSpec(
            String module,
            String name,
            PrimitiveKind[] paramKinds,
            boolean[] paramIsString,
            boolean[] paramIsByteArray,
            PrimitiveKind returnKind,
            boolean returnIsString,
            boolean returnIsByteArray,
            boolean returnIsVoid,
            int line) {
        public WasmImportSpec {
            paramKinds = paramKinds != null ? paramKinds.clone() : new PrimitiveKind[0];
            paramIsString = paramIsString != null ? paramIsString.clone() : new boolean[0];
            paramIsByteArray =
                    paramIsByteArray != null
                            ? paramIsByteArray.clone()
                            : new boolean[paramKinds.length];
        }

        public WasmImportSpec(
                String module,
                String name,
                PrimitiveKind[] paramKinds,
                boolean[] paramIsString,
                PrimitiveKind returnKind,
                boolean returnIsString,
                boolean returnIsVoid,
                int line) {
            this(
                    module,
                    name,
                    paramKinds,
                    paramIsString,
                    new boolean[paramKinds != null ? paramKinds.length : 0],
                    returnKind,
                    returnIsString,
                    false,
                    returnIsVoid,
                    line);
        }

        public boolean sameSignature(WasmImportSpec other) {
            return other != null
                    && java.util.Arrays.equals(paramKinds, other.paramKinds)
                    && java.util.Arrays.equals(paramIsString, other.paramIsString)
                    && java.util.Arrays.equals(paramIsByteArray, other.paramIsByteArray)
                    && returnKind == other.returnKind
                    && returnIsString == other.returnIsString
                    && returnIsByteArray == other.returnIsByteArray
                    && returnIsVoid == other.returnIsVoid;
        }
    }
}
