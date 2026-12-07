package org.babblelang.ir.hir;

import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Compiled function literal, class/object method, or interface default method in {@link HirModule}
 * (BIP014-I1).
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
        String returnNominalDescriptor) {
    public static final int MAX_SPREAD = 8;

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
            int line) {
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
                null,
                org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(returnKind));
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
            PrimitiveKind returnKind,
            int bodyWideningRank,
            EffectSet effects,
            List<HirExpr> body,
            int line) {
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
                -1,
                returnKind,
                bodyWideningRank,
                effects,
                body,
                line);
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

    public boolean hasOptionalMask() {
        int opt = optionalCount();
        return opt > 0 && opt <= 32 && params.size() <= 32;
    }

    public boolean isSpread() {
        return params.size() <= MAX_SPREAD;
    }

    public boolean hasSpec() {
        if (!isSpread()) {
            return false;
        }
        int opt = optionalCount();
        if (opt > 32 || (opt > 0 && params.size() > 32)) {
            return false;
        }
        int slots = 3 + (opt > 0 ? 1 : 0);
        for (HirParam param : params) {
            slots += param.kind().slots();
        }
        return slots <= 250;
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
                returnNominalDescriptor);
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
                returnNominalDescriptor);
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
                returnNominalDescriptor);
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
                returnNominalDescriptor);
    }
}
