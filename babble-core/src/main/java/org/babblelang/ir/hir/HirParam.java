package org.babblelang.ir.hir;

import java.util.Objects;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Parameter declaration of a {@link HirFunction} or {@link HirClass} constructor (BIP014-I1,
 * BIP050-I2).
 */
public record HirParam(
        String name,
        HirVar var,
        PrimitiveKind kind,
        int wideningRank,
        String checkedType,
        int memberIndex,
        HirExpr defaultValue,
        LoweringTargets.JavaSamTarget samTarget,
        LoweringTargets.ParamOwnership ownership,
        boolean mutable,
        int line,
        String nominalDescriptor,
        Capability capability) {
    public HirParam {
        kind = Objects.requireNonNullElse(kind, PrimitiveKind.NONE);
        ownership = Objects.requireNonNullElse(ownership, LoweringTargets.ParamOwnership.DEFAULT);
        nominalDescriptor =
                nominalDescriptor != null
                        ? nominalDescriptor
                        : org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(kind);
        capability = Objects.requireNonNullElse(capability, Capability.CONST_BORROWED);
    }

    public HirParam(
            String name,
            HirVar var,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            int memberIndex,
            HirExpr defaultValue,
            LoweringTargets.JavaSamTarget samTarget,
            LoweringTargets.ParamOwnership ownership,
            boolean mutable,
            int line,
            String nominalDescriptor) {
        this(
                name,
                var,
                kind,
                wideningRank,
                checkedType,
                memberIndex,
                defaultValue,
                samTarget,
                ownership,
                mutable,
                line,
                nominalDescriptor,
                Capability.CONST_BORROWED);
    }

    public HirParam(
            String name,
            HirVar var,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            int memberIndex,
            HirExpr defaultValue,
            LoweringTargets.JavaSamTarget samTarget,
            LoweringTargets.ParamOwnership ownership,
            boolean mutable,
            int line) {
        this(
                name,
                var,
                kind,
                wideningRank,
                checkedType,
                memberIndex,
                defaultValue,
                samTarget,
                ownership,
                mutable,
                line,
                org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(kind));
    }

    public HirParam(
            String name,
            HirVar var,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            int memberIndex,
            HirExpr defaultValue,
            LoweringTargets.JavaSamTarget samTarget,
            LoweringTargets.ParamOwnership ownership,
            int line) {
        this(
                name,
                var,
                kind,
                wideningRank,
                checkedType,
                memberIndex,
                defaultValue,
                samTarget,
                ownership,
                false,
                line);
    }

    public HirParam(
            String name,
            HirVar var,
            PrimitiveKind kind,
            int wideningRank,
            String checkedType,
            int memberIndex,
            HirExpr defaultValue,
            LoweringTargets.JavaSamTarget samTarget,
            int line) {
        this(
                name,
                var,
                kind,
                wideningRank,
                checkedType,
                memberIndex,
                defaultValue,
                samTarget,
                LoweringTargets.ParamOwnership.DEFAULT,
                false,
                line);
    }

    public boolean isMut() {
        return ownership.mut();
    }

    public boolean isBorrow() {
        return ownership.borrow();
    }

    public boolean isUnique() {
        return ownership.unique();
    }

    public String recordTypeId() {
        return ownership.recordTypeId();
    }

    public HirParam withDefaultValue(HirExpr newDefault) {
        return new HirParam(
                name,
                var,
                kind,
                wideningRank,
                checkedType,
                memberIndex,
                newDefault,
                samTarget,
                ownership,
                mutable,
                line,
                nominalDescriptor,
                capability);
    }
}
