package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.NoSuchElementException;
import org.babblelang.analysis.model.FlagSetLayout;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.BabbleEnumConstant;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.BabbleFlagSet;
import org.babblelang.runtime.jvm.BabbleTypeId;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Java-value edge cases of {@link FlagSetLayout}, {@link BabbleFlagSet}, and {@link
 * Type.FlagSet} ({@code BIP082}).
 */
public class FlagSetTestCase {

    @BabbleTypeId("test#Perm")
    private enum SamplePerm implements BabbleEnumConstant {
        READ,
        WRITE,
        EXEC;

        @Override
        public List<?> enumValues() {
            return List.of(values());
        }
    }

    @BabbleTypeId("test#Wide")
    private enum SampleWide implements BabbleEnumConstant {
        LOW(1L),
        HIGH(1L << 63);

        private final long bit;

        SampleWide(long bit) {
            this.bit = bit;
        }

        @Override
        public long enumFlagBit() {
            return bit;
        }

        @Override
        public List<?> enumValues() {
            return List.of(values());
        }
    }

    private static TypeDescriptor symbolicEnum(String id, String name, int count) {
        TypeDescriptor d = new TypeDescriptor(id, ClassShape.Kind.ENUM, name, List.of(), true);
        for (int i = 0; i < count; i++) {
            d.enumConstants.add(
                    new TypeDescriptor.EnumConstant("F" + i, i, null, PrimitiveKind.NONE, false));
        }
        return d;
    }

    private static TypeDescriptor valuedEnum(
            String id, String name, Type backing, List<TypeDescriptor.EnumConstant> constants) {
        TypeDescriptor d = new TypeDescriptor(id, ClassShape.Kind.ENUM, name, List.of(), true);
        d.enumValueType = backing;
        d.enumConstants.addAll(constants);
        return d;
    }

    @Test
    public void testLayoutValidationDense32And64() {
        TypeDescriptor d32 = symbolicEnum("e#32", "E32", 32);
        FlagSetLayout l32 = FlagSetLayout.validate(d32).layout();
        assertNotNull(l32);
        assertEquals(PrimitiveKind.INT, l32.storageKind());
        assertFalse(l32.isWide());
        assertFalse(l32.isSparse());
        assertEquals(0xFFFF_FFFFL, l32.allMask());
        assertEquals(-1, l32.intAllMask());
        assertEquals(Type.INT, l32.boundedBitsType());

        TypeDescriptor d33 = symbolicEnum("e#33", "E33", 33);
        FlagSetLayout l33 = FlagSetLayout.validate(d33).layout();
        assertNotNull(l33);
        assertEquals(PrimitiveKind.LONG, l33.storageKind());
        assertTrue(l33.isWide());
        assertEquals((1L << 33) - 1L, l33.allMask());

        TypeDescriptor d64 = symbolicEnum("e#64", "E64", 64);
        FlagSetLayout l64 = FlagSetLayout.validate(d64).layout();
        assertNotNull(l64);
        assertEquals(-1L, l64.allMask());
        assertEquals(Type.LONG, l64.boundedBitsType());

        TypeDescriptor d65 = symbolicEnum("e#65", "E65", 65);
        FlagSetLayout.Validation v65 = FlagSetLayout.validate(d65);
        assertFalse(v65.isValid());
        assertTrue(v65.error().contains("more than 64"));
    }

    @Test
    public void testLayoutValidationSparseErrors() {
        TypeDescriptor nonEnum =
                new TypeDescriptor("c#1", ClassShape.Kind.CLASS, "C", List.of(), true);
        assertFalse(FlagSetLayout.validate(nonEnum).isValid());
        assertFalse(FlagSetLayout.validate(null).isValid());

        TypeDescriptor badZero =
                valuedEnum(
                        "e#zero",
                        "Zero",
                        Type.INT,
                        List.of(
                                new TypeDescriptor.EnumConstant(
                                        "Z", 0, 0, PrimitiveKind.INT, false)));
        assertFalse(FlagSetLayout.validate(badZero).isValid());

        TypeDescriptor dupBit =
                valuedEnum(
                        "e#dup",
                        "Dup",
                        Type.INT,
                        List.of(
                                new TypeDescriptor.EnumConstant(
                                        "A", 0, 1, PrimitiveKind.INT, false),
                                new TypeDescriptor.EnumConstant(
                                        "B", 1, 1, PrimitiveKind.INT, false)));
        FlagSetLayout.Validation dupRes = FlagSetLayout.validate(dupBit);
        assertFalse(dupRes.isValid());
        assertTrue(dupRes.error().contains("distinct bit"));

        TypeDescriptor badLong =
                valuedEnum(
                        "e#badlong",
                        "BadLong",
                        Type.LONG,
                        List.of(
                                new TypeDescriptor.EnumConstant(
                                        "THREE", 0, 3L, PrimitiveKind.LONG, false)));
        assertFalse(FlagSetLayout.validate(badLong).isValid());

        TypeDescriptor nonConst =
                valuedEnum(
                        "e#nc",
                        "NonConst",
                        Type.INT,
                        List.of(
                                new TypeDescriptor.EnumConstant(
                                        "X", 0, null, PrimitiveKind.NONE, false)));
        assertFalse(FlagSetLayout.validate(nonConst).isValid());
    }

    @Test
    public void testTypeFlagSetDisplayAndEquality() {
        TypeDescriptor permDesc = symbolicEnum("e#perm", "Perm", 2);
        Type.FlagSet fsType = new Type.FlagSet(new InstanceType(permDesc));
        assertEquals("flagset of Perm", fsType.toString());
        assertEquals(fsType, new Type.FlagSet(new InstanceType(permDesc)));
        assertNotNull(fsType.layout());
        assertEquals(2, fsType.layout().constantCount());
    }

    @Test
    public void testBabbleFlagSetBoxUnboxAndIterator() {
        BabbleFlagSet fs32 =
                BabbleFlagSet.box32(SamplePerm.class, "test#Perm", "Perm", false, 0b101);
        assertEquals("flagset(READ, EXEC)", fs32.toString());
        assertEquals(2, fs32.size());
        assertFalse(fs32.isEmpty());
        assertTrue(fs32.has(SamplePerm.READ));
        assertFalse(fs32.has(SamplePerm.WRITE));
        assertFalse(fs32.has(null));
        assertFalse(fs32.has("READ"));
        assertEquals(0b101, BabbleFlagSet.unbox32(fs32, "test#Perm", "flagset of Perm"));
        assertThrows(
                BabbleException.class,
                () -> BabbleFlagSet.unbox32(fs32, "test#Other", "flagset of Other"));

        var it = fs32.iterator();
        assertEquals(SamplePerm.READ, it.next());
        assertEquals(SamplePerm.EXEC, it.next());
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);

        BabbleFlagSet fs64 =
                BabbleFlagSet.box64(SampleWide.class, "test#Wide", "Wide", true, 1L | (1L << 63));
        assertEquals("flagset(LOW, HIGH)", fs64.toString());
        assertEquals(1L | (1L << 63), BabbleFlagSet.unbox64(fs64, "test#Wide", "flagset of Wide"));
        assertThrows(
                BabbleException.class,
                () -> BabbleFlagSet.unbox64(fs64, "test#Other", "flagset of Other"));
        assertThrows(
                BabbleException.class,
                () -> BabbleFlagSet.unbox64("nope", "test#Wide", "flagset of Wide"));
        assertThrows(
                BabbleException.class,
                () -> BabbleFlagSet.unbox32("nope", "test#Perm", "flagset of Perm"));
        assertEquals(Long.hashCode(1L | (1L << 63)), fs64.hashCode());
        assertEquals(Integer.hashCode(0b101), fs32.hashCode());
        assertNotEquals(fs32, fs64);
        assertNotEquals(fs32, "not-a-flagset");
        assertThrows(BabbleException.class, () -> fs32.union(fs64));
        assertThrows(BabbleException.class, () -> fs32.union(null));
    }

    private enum PlainJavaEnum {
        A
    }

    @Test
    public void testBabbleFlagSetDynamicMembersAndErrors() {
        BabbleFlagSet.Schema permSchema =
                BabbleFlagSet.Schema.forCompiled(
                        SamplePerm.class, "test#Perm", "Perm", false, false);
        BabbleFlagSet.Schema wideSchema =
                BabbleFlagSet.Schema.forCompiled(SampleWide.class, "test#Wide", "Wide", true, true);
        assertEquals("test#Perm", permSchema.enumTypeId());
        assertEquals("Perm", permSchema.enumName());
        assertFalse(permSchema.isWide());
        assertFalse(permSchema.isSparse());
        assertEquals(0b111L, permSchema.allMask());
        assertEquals(3, permSchema.constantCount());
        assertEquals(
                3,
                BabbleFlagSet.bitTable(SamplePerm.class, "test#Perm", "Perm", false, false).length);
        assertEquals(
                "flagset()",
                BabbleFlagSet.format32(SamplePerm.class, "test#Perm", "Perm", false, 0));
        assertEquals(
                "flagset(LOW, HIGH)",
                BabbleFlagSet.format64(
                        SampleWide.class, "test#Wide", "Wide", true, 1L | (1L << 63)));
        assertThrows(BabbleException.class, () -> permSchema.bitOf("bad"));

        BabbleFlagSet rw = BabbleFlagSet.of(permSchema, 0b011L);
        BabbleFlagSet w = BabbleFlagSet.of(permSchema, 0b010L);
        assertEquals(permSchema, rw.schema());
        assertEquals("test#Perm", rw.enumTypeId());
        assertFalse(rw.isWide());
        assertEquals(0b011, rw.intBits());
        assertEquals(0b011L, rw.longBits());
        assertEquals(Integer.valueOf(0b011), rw.bitsValue());
        assertTrue(rw.hasAll(w));
        assertTrue(rw.hasAny(w));
        assertFalse(rw.has(SampleWide.LOW));
        assertFalse(rw.has(PlainJavaEnum.A));
        assertEquals(0b111, rw.with(SamplePerm.EXEC).intBits());
        assertEquals(0b001, rw.without(SamplePerm.WRITE).intBits());
        assertEquals(0b010, rw.intersect(w).intBits());
        assertEquals(0b001, rw.xor(w).intBits());
        assertEquals(0b100, rw.complement().intBits());
        assertNull(BabbleFlagSet.fromBits(permSchema, 0b1000L));
        assertEquals(rw, BabbleFlagSet.fromBits(permSchema, 0b011L));
        assertEquals(rw, BabbleFlagSet.fromBitsTruncating(permSchema, 0b1011L));

        BabbleFlagSet wideAll = BabbleFlagSet.all(wideSchema);
        assertTrue(wideAll.isWide());
        assertEquals(Long.valueOf(1L | (1L << 63)), wideAll.bitsValue());
        assertNull(BabbleFlagSet.fromBits(wideSchema, 2L));
        assertEquals(wideAll, BabbleFlagSet.fromBits(wideSchema, 1L | (1L << 63)));
        assertEquals(wideAll, BabbleFlagSet.fromBitsTruncating(wideSchema, -1L));

        // Dynamic Factory & member dispatch
        BabbleFlagSet.Factory bare = BabbleFlagSet.BARE_FACTORY;
        assertNull(bare.schema());
        assertThrows(BabbleException.class, () -> bare.ofArgs(new Object[0]));
        assertThrows(BabbleException.class, () -> bare.ofArgs(new Object[] {"bad"}));
        assertThrows(BabbleException.class, () -> BabbleFlagSet.factoryMember(bare, "empty"));

        BabbleFlagSet.Factory fac = new BabbleFlagSet.Factory(permSchema);
        assertEquals(permSchema, fac.schema());
        assertEquals(BabbleFlagSet.empty(permSchema), BabbleFlagSet.factoryMember(fac, "empty"));
        assertEquals(BabbleFlagSet.all(permSchema), BabbleFlagSet.factoryMember(fac, "all"));
        assertEquals(
                rw,
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.factoryMember(fac, "of"))
                        .call(null, new Object[] {SamplePerm.READ, SamplePerm.WRITE}, null, null));
        assertEquals(
                rw,
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.factoryMember(fac, "fromBits"))
                        .call(null, new Object[] {3}, null, null));
        assertEquals(
                rw,
                ((org.babblelang.runtime.jvm.Callable)
                                BabbleFlagSet.factoryMember(fac, "fromBitsTruncating"))
                        .call(null, new Object[] {11}, null, null));
        assertThrows(BabbleException.class, () -> BabbleFlagSet.factoryMember(fac, "nope"));

        assertEquals(3, BabbleFlagSet.member(rw, "bits"));
        assertEquals(
                Boolean.TRUE,
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "has"))
                        .call(null, new Object[] {SamplePerm.READ}, null, null));
        assertEquals(
                Boolean.TRUE,
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "hasAll"))
                        .call(null, new Object[] {w}, null, null));
        assertEquals(
                Boolean.TRUE,
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "hasAny"))
                        .call(null, new Object[] {w}, null, null));
        assertEquals(
                BabbleFlagSet.all(permSchema),
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "with"))
                        .call(null, new Object[] {SamplePerm.EXEC}, null, null));
        assertEquals(
                BabbleFlagSet.of(permSchema, 0b001L),
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "without"))
                        .call(null, new Object[] {SamplePerm.WRITE}, null, null));
        assertEquals(
                Boolean.FALSE,
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "isEmpty"))
                        .call(null, new Object[0], null, null));
        assertEquals(
                2,
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "size"))
                        .call(null, new Object[0], null, null));
        assertEquals(
                "flagset(READ, WRITE)",
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "toString"))
                        .call(null, new Object[0], null, null));
        assertEquals(
                Integer.hashCode(3),
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "hashCode"))
                        .call(null, new Object[0], null, null));
        assertEquals(
                Boolean.TRUE,
                ((org.babblelang.runtime.jvm.Callable) BabbleFlagSet.member(rw, "equals"))
                        .call(null, new Object[] {rw}, null, null));
        assertThrows(BabbleException.class, () -> BabbleFlagSet.member(rw, "nope"));
    }
}
