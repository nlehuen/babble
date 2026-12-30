package org.babblelang.ir.hir;

import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Sealed target descriptors for {@link HirExpr.FieldGet} and {@link HirExpr.FieldSet} ({@code
 * BIP091-D1}, {@code BIP096-I6}).
 */
public sealed interface HirFieldTarget
        permits HirFieldTarget.ThisField,
                HirFieldTarget.ThisFieldInit,
                HirFieldTarget.JavaField,
                HirFieldTarget.ModuleExport,
                HirFieldTarget.DynamicMember {

    /** Compiled Babble class/record field access (read or write). */
    record ThisField(
            String receiverText,
            int classId,
            String externalClassJvmName,
            int memberIndex,
            String memberName,
            PrimitiveKind fieldKind,
            String fieldNominalDescriptor,
            boolean immutableField,
            boolean definitelyDefined,
            String targetText,
            String valueText,
            boolean nonNullField,
            CoreCollectionSpec defaultCollectionKind)
            implements HirFieldTarget {
        public ThisField {
            fieldKind = fieldKind != null ? fieldKind : PrimitiveKind.NONE;
            fieldNominalDescriptor =
                    fieldNominalDescriptor != null
                            ? fieldNominalDescriptor
                            : NominalRefTypes.primitiveDesc(fieldKind);
            nonNullField = nonNullField || fieldKind.isPrimitive();
        }

        public ThisField(
                String receiverText,
                int classId,
                String externalClassJvmName,
                int memberIndex,
                String memberName,
                PrimitiveKind fieldKind,
                String fieldNominalDescriptor,
                boolean immutableField,
                boolean definitelyDefined,
                String targetText,
                String valueText) {
            this(
                    receiverText,
                    classId,
                    externalClassJvmName,
                    memberIndex,
                    memberName,
                    fieldKind,
                    fieldNominalDescriptor,
                    immutableField,
                    definitelyDefined,
                    targetText,
                    valueText,
                    fieldKind != null && fieldKind.isPrimitive(),
                    null);
        }
    }

    /**
     * One-time initialization of a declared field of {@code this} inside an {@code init} block
     * ({@code BIP040-D10}). Emitted as {@code PUTFIELD} inside JVM {@code <init>} (legal on {@code
     * ACC_FINAL} fields) or local staging in Wasm 3.0.
     */
    record ThisFieldInit(int classId, int memberIndex, String memberName)
            implements HirFieldTarget {}

    /** Java field read or write. */
    record JavaField(
            String receiverText,
            boolean pureStaticReceiver,
            LoweringTargets.JavaFieldTarget target,
            String targetText,
            String valueText)
            implements HirFieldTarget {}

    /** Module export read ({@code mod.export}). */
    record ModuleExport(LoweringTargets.ModuleExportTarget target) implements HirFieldTarget {}

    /**
     * Dynamic member read ({@code x.m} / {@code x?.m}) or write ({@code x.m = v}).
     *
     * <p>{@code interfaceTypeId}, when set on a read, names the static top-level interface that
     * declares the field the receiver is statically typed by, so a backend may dispatch on the
     * receiver's class instead of looking the name up ({@code BIP025-D16}).
     */
    record DynamicMember(
            String receiverText,
            String memberName,
            boolean safe,
            int staticFieldSlotIndex,
            String interfaceTypeId,
            String targetText,
            String valueText)
            implements HirFieldTarget {}
}
