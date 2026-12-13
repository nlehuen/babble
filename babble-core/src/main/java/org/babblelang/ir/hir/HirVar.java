package org.babblelang.ir.hir;

import java.util.Objects;
import org.babblelang.analysis.Resolution;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;

/**
 * AST-free frame variable identity in {@link HirModule} (BIP014-I1, BIP050-P2).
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
        Capability capability) {
    /**
     * Name prefix of the temporaries {@code HirAeGraphPass} hoists for common subexpressions.
     * Babble identifiers cannot contain {@code $}, so no user variable carries it.
     */
    public static final String CSE_TEMP_PREFIX = "$cse";

    public HirVar {
        primitiveKind = Objects.requireNonNullElse(primitiveKind, PrimitiveKind.NONE);
        capability = Objects.requireNonNullElse(capability, Capability.CONST_SHARED);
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
                Capability.CONST_SHARED);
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
                capability);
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
