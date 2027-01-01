package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Compiled function literal, class/object method, or interface default method in {@link HirModule}
 * (BIP014-I1, BIP065-D3).
 */
public record HirFunction(
        int id,
        String name,
        String jvmMethodName,
        int ownerClassId,
        String memberName,
        boolean namespaceScope,
        String[] declaredNames,
        List<HirVar> declaredVars,
        List<HirVar> capturedVars,
        List<HirParam> params,
        int requiredParams,
        int keywordOnlyStart,
        int restIndex,
        int packRestIndex,
        PrimitiveKind returnKind,
        int bodyWideningRank,
        EffectSet effects,
        List<HirExpr> body,
        int line,
        String sourceModule,
        String returnNominalDescriptor,
        boolean isInterfaceDefault,
        int ownerInterfaceId,
        String lambdaOwnerJvmName,
        boolean lambdaOwnerIsInterface,
        HirFlagSetMeta returnFlagSet) {
    /** Maximum spread arity for untyped {@code Bootstrap.call} {@code invokedynamic} sites. */
    public static final int MAX_SPREAD = 8;

    /** Maximum JVM parameter slots for a single typed callable entry point ({@code BIP065-D3}). */
    public static final int MAX_TYPED_SLOTS = 240;

    /**
     * Maximum optional parameters tracked in an {@code int}/{@code long} mask ({@code BIP065-D4}).
     */
    public static final int MAX_OPTIONAL_MASK_PARAMS = 64;

    public enum OptionalMaskKind {
        NONE,
        INT,
        LONG
    }

    public HirFunction {
        declaredNames = declaredNames != null ? declaredNames.clone() : new String[0];
        declaredVars = List.copyOf(declaredVars);
        capturedVars = List.copyOf(capturedVars);
        params = List.copyOf(params);
        returnKind = returnKind != null ? returnKind : PrimitiveKind.NONE;
        effects = effects != null ? effects : EffectSet.EMPTY;
        body = List.copyOf(body);
        returnNominalDescriptor =
                returnNominalDescriptor != null
                        ? returnNominalDescriptor
                        : org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(returnKind);
    }

    public HirFunction(
            int id,
            String name,
            String jvmMethodName,
            int ownerClassId,
            String memberName,
            boolean namespaceScope,
            String[] declaredNames,
            List<HirVar> declaredVars,
            List<HirVar> capturedVars,
            List<HirParam> params,
            int requiredParams,
            int keywordOnlyStart,
            int restIndex,
            int packRestIndex,
            PrimitiveKind returnKind,
            int bodyWideningRank,
            EffectSet effects,
            List<HirExpr> body,
            int line,
            String sourceModule,
            String returnNominalDescriptor,
            boolean isInterfaceDefault,
            int ownerInterfaceId,
            String lambdaOwnerJvmName,
            boolean lambdaOwnerIsInterface) {
        this(
                id,
                name,
                jvmMethodName,
                ownerClassId,
                memberName,
                namespaceScope,
                declaredNames,
                declaredVars,
                capturedVars,
                params,
                requiredParams,
                keywordOnlyStart,
                restIndex,
                packRestIndex,
                returnKind,
                bodyWideningRank,
                effects,
                body,
                line,
                sourceModule,
                returnNominalDescriptor,
                isInterfaceDefault,
                ownerInterfaceId,
                lambdaOwnerJvmName,
                lambdaOwnerIsInterface,
                null);
    }

    public HirFunction(
            int id,
            String name,
            String jvmMethodName,
            int ownerClassId,
            String memberName,
            boolean namespaceScope,
            String[] declaredNames,
            List<HirVar> declaredVars,
            List<HirVar> capturedVars,
            List<HirParam> params,
            int requiredParams,
            int keywordOnlyStart,
            int restIndex,
            int packRestIndex,
            PrimitiveKind returnKind,
            int bodyWideningRank,
            EffectSet effects,
            List<HirExpr> body,
            int line,
            String sourceModule,
            String returnNominalDescriptor,
            boolean isInterfaceDefault) {
        this(
                id,
                name,
                jvmMethodName,
                ownerClassId,
                memberName,
                namespaceScope,
                declaredNames,
                declaredVars,
                capturedVars,
                params,
                requiredParams,
                keywordOnlyStart,
                restIndex,
                packRestIndex,
                returnKind,
                bodyWideningRank,
                effects,
                body,
                line,
                sourceModule,
                returnNominalDescriptor,
                isInterfaceDefault,
                -1,
                null,
                false,
                null);
    }

    public boolean isCompiledClassMethod() {
        return ownerClassId >= 0;
    }

    /**
     * Rest parameter index for either a homogeneous {@code ...x} or a pack rest {@code ...x:
     * Args...}.
     */
    public int effectiveRestIndex() {
        return restIndex >= 0 ? restIndex : packRestIndex;
    }

    public String[] paramNames() {
        String[] names = new String[params.size()];
        for (int i = 0; i < params.size(); i++) {
            names[i] = params.get(i).name();
        }
        return names;
    }

    public int optionalCount() {
        int count = 0;
        for (HirParam p : params) {
            if (p.defaultValue() != null) {
                count++;
            }
        }
        return count;
    }

    public boolean[] optionalFlags() {
        boolean[] flags = new boolean[params.size()];
        for (int i = 0; i < params.size(); i++) {
            flags[i] = params.get(i).defaultValue() != null;
        }
        return flags;
    }

    /** Bitmask of parameter indices (for {@code i < 32}) that have a default value. */
    public int optionalParamBits() {
        int bits = 0;
        for (int i = 0; i < params.size() && i < 32; i++) {
            if (params.get(i).defaultValue() != null) {
                bits |= (1 << i);
            }
        }
        return bits;
    }

    /** Total JVM parameter slots required by this callable's parameters and optional mask. */
    public int jvmParamSlots() {
        int slots = 0;
        for (HirParam p : params) {
            slots += p.kind().slots();
        }
        int opt = optionalCount();
        if (opt > 0) {
            slots += opt <= 32 ? 1 : 2;
        }
        return slots;
    }

    public OptionalMaskKind optionalMaskKind() {
        if (!hasSpec()) {
            return OptionalMaskKind.NONE;
        }
        int opt = optionalCount();
        if (opt == 0) {
            return OptionalMaskKind.NONE;
        }
        return opt <= 32 ? OptionalMaskKind.INT : OptionalMaskKind.LONG;
    }

    public boolean hasOptionalMask() {
        return optionalMaskKind() != OptionalMaskKind.NONE;
    }

    public boolean isSpread() {
        return hasSpec();
    }

    public boolean hasSpec() {
        return jvmParamSlots() <= MAX_TYPED_SLOTS && optionalCount() <= MAX_OPTIONAL_MASK_PARAMS;
    }

    public HirFunction withBody(List<HirExpr> newBody) {
        return new HirFunction(
                id,
                name,
                jvmMethodName,
                ownerClassId,
                memberName,
                namespaceScope,
                declaredNames,
                declaredVars,
                capturedVars,
                params,
                requiredParams,
                keywordOnlyStart,
                restIndex,
                packRestIndex,
                returnKind,
                bodyWideningRank,
                effects,
                newBody,
                line,
                sourceModule,
                returnNominalDescriptor,
                isInterfaceDefault,
                ownerInterfaceId,
                lambdaOwnerJvmName,
                lambdaOwnerIsInterface,
                returnFlagSet);
    }

    /** This function, which also captures {@code more}. */
    public HirFunction withMoreCaptures(Collection<HirVar> more) {
        Set<HirVar> all = new LinkedHashSet<>(capturedVars);
        if (!all.addAll(more)) {
            return this;
        }
        return new HirFunction(
                id,
                name,
                jvmMethodName,
                ownerClassId,
                memberName,
                namespaceScope,
                declaredNames,
                declaredVars,
                new ArrayList<>(all),
                params,
                requiredParams,
                keywordOnlyStart,
                restIndex,
                packRestIndex,
                returnKind,
                bodyWideningRank,
                effects,
                body,
                line,
                sourceModule,
                returnNominalDescriptor,
                isInterfaceDefault,
                ownerInterfaceId,
                lambdaOwnerJvmName,
                lambdaOwnerIsInterface,
                returnFlagSet);
    }

    public HirFunction withEffects(EffectSet newEffects) {
        EffectSet normalized = newEffects != null ? newEffects : EffectSet.EMPTY;
        if (normalized.equals(effects)) {
            return this;
        }
        return new HirFunction(
                id,
                name,
                jvmMethodName,
                ownerClassId,
                memberName,
                namespaceScope,
                declaredNames,
                declaredVars,
                capturedVars,
                params,
                requiredParams,
                keywordOnlyStart,
                restIndex,
                packRestIndex,
                returnKind,
                bodyWideningRank,
                normalized,
                body,
                line,
                sourceModule,
                returnNominalDescriptor,
                isInterfaceDefault,
                ownerInterfaceId,
                lambdaOwnerJvmName,
                lambdaOwnerIsInterface,
                returnFlagSet);
    }

    public HirFunction withSourceIdentity(String newName, String newSourceModule) {
        return new HirFunction(
                id,
                newName != null ? newName : name,
                jvmMethodName,
                ownerClassId,
                memberName,
                namespaceScope,
                declaredNames,
                declaredVars,
                capturedVars,
                params,
                requiredParams,
                keywordOnlyStart,
                restIndex,
                packRestIndex,
                returnKind,
                bodyWideningRank,
                effects,
                body,
                line,
                newSourceModule,
                returnNominalDescriptor,
                isInterfaceDefault,
                ownerInterfaceId,
                lambdaOwnerJvmName,
                lambdaOwnerIsInterface,
                returnFlagSet);
    }

    public HirFunction withBodyAndDeclaredVars(
            List<HirExpr> newBody, List<HirVar> newDeclaredVars) {
        return new HirFunction(
                id,
                name,
                jvmMethodName,
                ownerClassId,
                memberName,
                namespaceScope,
                declaredNames,
                newDeclaredVars,
                capturedVars,
                params,
                requiredParams,
                keywordOnlyStart,
                restIndex,
                packRestIndex,
                returnKind,
                bodyWideningRank,
                effects,
                newBody,
                line,
                sourceModule,
                returnNominalDescriptor,
                isInterfaceDefault,
                ownerInterfaceId,
                lambdaOwnerJvmName,
                lambdaOwnerIsInterface,
                returnFlagSet);
    }

    public HirFunction withParamsAndBody(List<HirParam> newParams, List<HirExpr> newBody) {
        return withParamsBodyAndWideningRank(newParams, newBody, bodyWideningRank);
    }

    public HirFunction withParamsBodyAndWideningRank(
            List<HirParam> newParams, List<HirExpr> newBody, int newBodyWideningRank) {
        return new HirFunction(
                id,
                name,
                jvmMethodName,
                ownerClassId,
                memberName,
                namespaceScope,
                declaredNames,
                declaredVars,
                capturedVars,
                newParams,
                requiredParams,
                keywordOnlyStart,
                restIndex,
                packRestIndex,
                returnKind,
                newBodyWideningRank,
                effects,
                newBody,
                line,
                sourceModule,
                returnNominalDescriptor,
                isInterfaceDefault,
                ownerInterfaceId,
                lambdaOwnerJvmName,
                lambdaOwnerIsInterface,
                returnFlagSet);
    }
}
