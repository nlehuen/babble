package org.babblelang.ir.hir;

import org.babblelang.analysis.Resolution;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;

/**
 * AST-free frame variable identity in {@link HirModule} (BIP014-I1, BIP096-I6).
 *
 * <p>Replaces {@link Resolution.Variable} throughout the HIR, optimizer passes, and bytecode
 * emitter. Equality and hashing are keyed solely on {@link #id()}, so passes can clone or
 * alpha-rename variables cleanly by allocating fresh IDs.
 */
public record HirVar(
        int id,
        String name,
        VariableKind kind,
        int ownerMethodId,
        PrimitiveKind primitiveKind,
        boolean cell,
        boolean used,
        boolean mayBeUndefined,
        boolean definitelyDefined,
        boolean mutable,
        boolean capturedByValue,
        String refInternalName,
        HirFlagSetMeta flagSet,
        boolean nonNullSlot) {
    /**
     * Name prefix of the temporaries {@code HirAeGraphPass} hoists for common subexpressions.
     * Babble identifiers cannot contain {@code $}, so no user variable carries it.
     */
    public static final String CSE_TEMP_PREFIX = "$cse";

    public HirVar {
        primitiveKind = primitiveKind != null ? primitiveKind : PrimitiveKind.NONE;
        nonNullSlot = nonNullSlot || primitiveKind.isPrimitive();
    }

    public HirVar(
            int id,
            String name,
            VariableKind kind,
            int ownerMethodId,
            PrimitiveKind primitiveKind,
            boolean cell,
            boolean used,
            boolean mayBeUndefined,
            boolean definitelyDefined,
            boolean mutable,
            boolean capturedByValue,
            String refInternalName,
            HirFlagSetMeta flagSet) {
        this(
                id,
                name,
                kind,
                ownerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                mutable,
                capturedByValue,
                refInternalName,
                flagSet,
                primitiveKind != null && primitiveKind.isPrimitive());
    }

    public HirVar(
            int id,
            String name,
            VariableKind kind,
            int ownerMethodId,
            PrimitiveKind primitiveKind,
            boolean cell,
            boolean used,
            boolean mayBeUndefined,
            boolean definitelyDefined,
            boolean mutable,
            boolean capturedByValue,
            String refInternalName) {
        this(
                id,
                name,
                kind,
                ownerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                mutable,
                capturedByValue,
                refInternalName,
                null,
                primitiveKind != null && primitiveKind.isPrimitive());
    }

    public HirVar(
            int id,
            String name,
            VariableKind kind,
            int ownerMethodId,
            PrimitiveKind primitiveKind,
            boolean cell,
            boolean used,
            boolean mayBeUndefined,
            boolean definitelyDefined,
            boolean mutable,
            boolean capturedByValue) {
        this(
                id,
                name,
                kind,
                ownerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                mutable,
                capturedByValue,
                null,
                null,
                primitiveKind != null && primitiveKind.isPrimitive());
    }

    public HirVar(
            int id,
            String name,
            VariableKind kind,
            int ownerMethodId,
            PrimitiveKind primitiveKind,
            boolean cell,
            boolean used,
            boolean mayBeUndefined,
            boolean definitelyDefined,
            boolean mutable) {
        this(
                id,
                name,
                kind,
                ownerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                mutable,
                false);
    }

    public HirVar(
            int id,
            String name,
            VariableKind kind,
            int ownerMethodId,
            PrimitiveKind primitiveKind,
            boolean cell,
            boolean used,
            boolean mayBeUndefined,
            boolean definitelyDefined) {
        this(
                id,
                name,
                kind,
                ownerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                false,
                false);
    }

    /**
     * Whether any nested method captures this variable (either via a heap {@code Cell} or by
     * value).
     */
    public boolean isCaptured() {
        return cell || capturedByValue;
    }

    /** Whether this is a common-subexpression temporary hoisted by {@code HirAeGraphPass}. */
    public boolean isCseTemp() {
        return name != null && name.startsWith(CSE_TEMP_PREFIX);
    }

    /** Synthetic hidden field name on a compiled class for a constructor-captured variable. */
    public String hiddenFieldName() {
        return "$v$" + name;
    }

    public HirVar withIdAndOwner(int newId, int newOwnerMethodId) {
        return new HirVar(
                newId,
                name,
                kind,
                newOwnerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                mutable,
                capturedByValue,
                refInternalName,
                flagSet,
                nonNullSlot);
    }

    public HirVar withFlagSet(HirFlagSetMeta newFlagSet) {
        if (newFlagSet == this.flagSet) {
            return this;
        }
        return new HirVar(
                id,
                name,
                kind,
                ownerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                mutable,
                capturedByValue,
                refInternalName,
                newFlagSet,
                nonNullSlot);
    }

    public HirVar withNonNullSlot(boolean nextNonNullSlot) {
        boolean resolved = nextNonNullSlot || primitiveKind.isPrimitive();
        if (resolved == this.nonNullSlot) {
            return this;
        }
        return new HirVar(
                id,
                name,
                kind,
                ownerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                mutable,
                capturedByValue,
                refInternalName,
                flagSet,
                resolved);
    }

    /** This variable as a closure that captures its value reads it. */
    public HirVar asCapturedByValue() {
        return new HirVar(
                id,
                name,
                kind,
                ownerMethodId,
                primitiveKind,
                cell,
                used,
                mayBeUndefined,
                definitelyDefined,
                mutable,
                true,
                refInternalName,
                flagSet,
                nonNullSlot);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof HirVar other && this.id == other.id;
    }

    @Override
    public int hashCode() {
        return Integer.hashCode(id);
    }

    @Override
    public String toString() {
        return name + "#" + id + (cell ? "(cell)" : capturedByValue ? "(val)" : "");
    }
}
