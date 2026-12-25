package org.babblelang.ir.hir;

import java.util.Arrays;
import java.util.Objects;
import org.babblelang.analysis.model.FlagSetLayout;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;

/**
 * Target-neutral HIR metadata for an unboxed {@code flagset of E} type ({@code BIP082-D1}).
 *
 * <p>Carried on {@link ExprMeta}, {@link HirVar}, {@link HirParam}, {@link HirField}, {@link
 * HirFunction}, {@link HirExpr.Coerce}, {@link HirIntrinsic.FlagSetOp}, and {@link HirExpr.For} so
 * optimizers and backends (JVM &amp; WebAssembly 3.0) know the enum identity, bit width, sparse
 * mapping, and mask without re-consulting front-end {@link Type}s.
 */
public final class HirFlagSetMeta {
    private final String enumTypeId;
    private final String enumName;
    private final int enumClassId;
    private final PrimitiveKind storageKind;
    private final boolean sparse;
    private final long allMask;
    private final long[] ordinalBits;
    private final String[] constantNames;

    public HirFlagSetMeta(
            String enumTypeId,
            String enumName,
            int enumClassId,
            PrimitiveKind storageKind,
            boolean sparse,
            long allMask,
            long[] ordinalBits,
            String[] constantNames) {
        this.enumTypeId = Objects.requireNonNull(enumTypeId, "enumTypeId");
        this.enumName = Objects.requireNonNull(enumName, "enumName");
        this.enumClassId = enumClassId;
        this.storageKind = Objects.requireNonNull(storageKind, "storageKind");
        this.sparse = sparse;
        this.allMask = storageKind == PrimitiveKind.LONG ? allMask : (allMask & 0xFFFF_FFFFL);
        this.ordinalBits = ordinalBits != null ? ordinalBits.clone() : new long[0];
        this.constantNames = constantNames != null ? constantNames.clone() : new String[0];
    }

    public static HirFlagSetMeta from(Type.FlagSet fs, int enumClassId) {
        if (fs == null) {
            return null;
        }
        FlagSetLayout layout = fs.layout();
        if (layout == null) {
            return null;
        }
        TypeDescriptor desc = layout.enumDescriptor();
        String[] names = new String[desc.enumConstants.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = desc.enumConstants.get(i).name();
        }
        return new HirFlagSetMeta(
                desc.id,
                desc.name,
                enumClassId,
                layout.storageKind(),
                layout.isSparse(),
                layout.allMask(),
                layout.ordinalBitsCopy(),
                names);
    }

    public String enumTypeId() {
        return enumTypeId;
    }

    public String enumName() {
        return enumName;
    }

    public int enumClassId() {
        return enumClassId;
    }

    public PrimitiveKind storageKind() {
        return storageKind;
    }

    public boolean isWide() {
        return storageKind == PrimitiveKind.LONG;
    }

    public boolean isSparse() {
        return sparse;
    }

    public long allMask() {
        return allMask;
    }

    public int intAllMask() {
        return (int) allMask;
    }

    public int constantCount() {
        return ordinalBits.length;
    }

    public long bitOfOrdinal(int ordinal) {
        return ordinalBits[ordinal];
    }

    public long[] ordinalBits() {
        return ordinalBits.clone();
    }

    public String[] constantNames() {
        return constantNames.clone();
    }

    public String display() {
        return "flagset of " + enumName;
    }

    /** Formats a constant raw bitmask identically to {@code BabbleFlagSet.toString()}. */
    public String formatBits(long rawBits) {
        long m = isWide() ? rawBits : (rawBits & 0xFFFF_FFFFL);
        if (m == 0L) {
            return "flagset()";
        }
        StringBuilder sb = new StringBuilder("flagset(");
        boolean first = true;
        while (m != 0L) {
            int tz = Long.numberOfTrailingZeros(m);
            if (!first) {
                sb.append(", ");
            }
            first = false;
            String name = bitName(tz);
            sb.append(name != null ? name : tz);
            m &= m - 1L;
        }
        sb.append(')');
        return sb.toString();
    }

    public String bitName(int bitIndex) {
        long target = 1L << bitIndex;
        for (int i = 0; i < ordinalBits.length; i++) {
            if (ordinalBits[i] == target) {
                return constantNames[i];
            }
        }
        return null;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof HirFlagSetMeta other
                && enumTypeId.equals(other.enumTypeId)
                && storageKind == other.storageKind
                && sparse == other.sparse
                && allMask == other.allMask
                && Arrays.equals(ordinalBits, other.ordinalBits);
    }

    @Override
    public int hashCode() {
        return Objects.hash(enumTypeId, storageKind, sparse, allMask);
    }

    @Override
    public String toString() {
        return "flagset(" + enumName + ":" + (isWide() ? "i64" : "i32") + ")";
    }
}
