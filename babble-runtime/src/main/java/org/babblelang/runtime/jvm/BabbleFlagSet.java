package org.babblelang.runtime.jvm;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Immutable runtime value representing a boxed {@code flagset of E} ({@code BIP082-D1}).
 *
 * <p>Compiled Babble code stores non-null {@code flagset of E} values as unboxed {@code int} or
 * {@code long} bitmasks in locals, parameters, returns, and fields; this class is used by the
 * reference interpreter and whenever a compiled flagset crosses a boxed boundary ({@code any},
 * {@code (flagset of E)?}, unions, generic containers, {@code println}, {@code is}, {@code as}).
 */
public final class BabbleFlagSet implements Iterable<Object> {

    /**
     * Per-enum bitmask layout metadata shared by all {@link BabbleFlagSet} instances of one enum.
     */
    public static final class Schema {
        private static final ClassValue<AtomicReference<Schema>> COMPILED_CACHE =
                new ClassValue<>() {
                    @Override
                    protected AtomicReference<Schema> computeValue(Class<?> type) {
                        return new AtomicReference<>();
                    }
                };

        private final String enumTypeId;
        private final String enumName;
        private final boolean wide;
        private final boolean sparse;
        private final long allMask;
        private final Object[] bitTable;
        private final String[] bitNames;
        private final long[] ordinalBits;

        public Schema(
                String enumTypeId,
                String enumName,
                boolean wide,
                boolean sparse,
                long allMask,
                Object[] bitTable,
                String[] bitNames,
                long[] ordinalBits) {
            this.enumTypeId = Objects.requireNonNull(enumTypeId, "enumTypeId");
            this.enumName = Objects.requireNonNull(enumName, "enumName");
            this.wide = wide;
            this.sparse = sparse;
            this.allMask = wide ? allMask : (allMask & 0xFFFF_FFFFL);
            this.bitTable = bitTable;
            this.bitNames = bitNames;
            this.ordinalBits = ordinalBits;
        }

        /**
         * Returns the cached {@link Schema} for a compiled Babble {@link Enum} class, building it
         * once without reflection via {@link Class#getEnumConstants()} and {@link
         * BabbleEnumConstant#enumFlagBit()}.
         */
        public static Schema forCompiled(
                Class<?> enumClass,
                String enumTypeId,
                String enumName,
                boolean wide,
                boolean sparse) {
            AtomicReference<Schema> slot = COMPILED_CACHE.get(enumClass);
            Schema cached = slot.get();
            if (cached != null) {
                return cached;
            }
            Object[] constants = enumClass.getEnumConstants();
            List<Object> list = constants == null ? List.of() : List.of(constants);
            Schema built = build(enumTypeId, enumName, wide, sparse, list);
            return slot.compareAndSet(null, built) ? built : slot.get();
        }

        /** Builds a {@link Schema} for an interpreted Babble {@code enum} from its constants. */
        public static Schema forInterpreted(
                String enumTypeId,
                String enumName,
                boolean wide,
                boolean sparse,
                List<?> canonicalValues) {
            return build(enumTypeId, enumName, wide, sparse, canonicalValues);
        }

        private static Schema build(
                String enumTypeId,
                String enumName,
                boolean wide,
                boolean sparse,
                List<?> canonicalValues) {
            int n = canonicalValues.size();
            long[] ordinalBits = new long[n];
            long allMask = 0L;
            int maxBit = -1;
            for (int i = 0; i < n; i++) {
                BabbleEnumConstant bec = (BabbleEnumConstant) canonicalValues.get(i);
                long bit = sparse ? bec.enumFlagBit() : (1L << i);
                if (!wide) {
                    bit &= 0xFFFF_FFFFL;
                }
                ordinalBits[i] = bit;
                allMask |= bit;
                maxBit = Math.max(maxBit, Long.numberOfTrailingZeros(bit));
            }
            int tableLen = maxBit + 1;
            Object[] bitTable = new Object[tableLen];
            String[] bitNames = new String[tableLen];
            for (int i = 0; i < n; i++) {
                BabbleEnumConstant bec = (BabbleEnumConstant) canonicalValues.get(i);
                int tz = Long.numberOfTrailingZeros(ordinalBits[i]);
                bitTable[tz] = bec;
                bitNames[tz] = bec.name();
            }
            return new Schema(
                    enumTypeId, enumName, wide, sparse, allMask, bitTable, bitNames, ordinalBits);
        }

        public String enumTypeId() {
            return enumTypeId;
        }

        public String enumName() {
            return enumName;
        }

        public boolean isWide() {
            return wide;
        }

        public boolean isSparse() {
            return sparse;
        }

        public long allMask() {
            return allMask;
        }

        public Object[] bitTable() {
            return bitTable;
        }

        public int constantCount() {
            return ordinalBits.length;
        }

        public long bitOf(Object enumConst) {
            if (enumConst instanceof BabbleEnumConstant bec) {
                long bit = sparse ? bec.enumFlagBit() : (1L << bec.ordinal());
                return wide ? bit : (bit & 0xFFFF_FFFFL);
            }
            throw new BabbleException(
                    "Expected " + enumName + " constant, got " + Types.describe(enumConst));
        }

        public String formatBits(long rawBits) {
            long m = wide ? rawBits : (rawBits & 0xFFFF_FFFFL);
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
                sb.append(bitNames[tz]);
                m &= m - 1L;
            }
            sb.append(')');
            return sb.toString();
        }
    }

    private final Schema schema;
    private final long bits;

    private BabbleFlagSet(Schema schema, long bits) {
        this.schema = schema;
        this.bits = schema.wide ? bits : (bits & 0xFFFF_FFFFL);
    }

    public static BabbleFlagSet of(Schema schema, long bits) {
        return new BabbleFlagSet(schema, bits);
    }

    public static BabbleFlagSet empty(Schema schema) {
        return new BabbleFlagSet(schema, 0L);
    }

    public static BabbleFlagSet all(Schema schema) {
        return new BabbleFlagSet(schema, schema.allMask);
    }

    public static BabbleFlagSet fromBits(Schema schema, long raw) {
        long normalized = schema.wide ? raw : (raw & 0xFFFF_FFFFL);
        if ((normalized & ~schema.allMask) != 0L) {
            return null;
        }
        return new BabbleFlagSet(schema, normalized);
    }

    public static BabbleFlagSet fromBitsTruncating(Schema schema, long raw) {
        long normalized = schema.wide ? raw : (raw & 0xFFFF_FFFFL);
        return new BabbleFlagSet(schema, normalized & schema.allMask);
    }

    // ---- Compiled JVM boxing/unboxing/formatting/iteration hooks ----

    public static BabbleFlagSet box32(
            Class<?> enumClass, String enumTypeId, String enumName, boolean sparse, int bits) {
        Schema s = Schema.forCompiled(enumClass, enumTypeId, enumName, false, sparse);
        return new BabbleFlagSet(s, Integer.toUnsignedLong(bits));
    }

    public static BabbleFlagSet box64(
            Class<?> enumClass, String enumTypeId, String enumName, boolean sparse, long bits) {
        Schema s = Schema.forCompiled(enumClass, enumTypeId, enumName, true, sparse);
        return new BabbleFlagSet(s, bits);
    }

    /** {@link #box32} for compiled code that already has the bits on its operand stack. */
    public static BabbleFlagSet boxBits(
            int bits, Class<?> enumClass, String enumTypeId, String enumName, boolean sparse) {
        return box32(enumClass, enumTypeId, enumName, sparse, bits);
    }

    /** {@link #box64} for compiled code that already has the bits on its operand stack. */
    public static BabbleFlagSet boxBits(
            long bits, Class<?> enumClass, String enumTypeId, String enumName, boolean sparse) {
        return box64(enumClass, enumTypeId, enumName, sparse, bits);
    }

    public static int unbox32(Object value, String enumTypeId, String display) {
        if (value instanceof BabbleFlagSet fs && fs.schema.enumTypeId.equals(enumTypeId)) {
            return (int) fs.bits;
        }
        throw new BabbleException(
                "Type error: expected " + display + ", got " + Types.describe(value));
    }

    public static long unbox64(Object value, String enumTypeId, String display) {
        if (value instanceof BabbleFlagSet fs && fs.schema.enumTypeId.equals(enumTypeId)) {
            return fs.bits;
        }
        throw new BabbleException(
                "Type error: expected " + display + ", got " + Types.describe(value));
    }

    public static String format32(
            Class<?> enumClass, String enumTypeId, String enumName, boolean sparse, int bits) {
        return Schema.forCompiled(enumClass, enumTypeId, enumName, false, sparse)
                .formatBits(Integer.toUnsignedLong(bits));
    }

    public static String format64(
            Class<?> enumClass, String enumTypeId, String enumName, boolean sparse, long bits) {
        return Schema.forCompiled(enumClass, enumTypeId, enumName, true, sparse).formatBits(bits);
    }

    public static Object[] bitTable(
            Class<?> enumClass, String enumTypeId, String enumName, boolean wide, boolean sparse) {
        return Schema.forCompiled(enumClass, enumTypeId, enumName, wide, sparse).bitTable();
    }

    // ---- Accessors & set algebra ----

    public Schema schema() {
        return schema;
    }

    public String enumTypeId() {
        return schema.enumTypeId;
    }

    public boolean isWide() {
        return schema.wide;
    }

    public int intBits() {
        return (int) bits;
    }

    public long longBits() {
        return bits;
    }

    public Object bitsValue() {
        if (schema.wide) {
            return Long.valueOf(bits);
        }
        return Integer.valueOf((int) bits);
    }

    public boolean isEmpty() {
        return bits == 0L;
    }

    public int size() {
        return Long.bitCount(bits);
    }

    public boolean has(Object enumConst) {
        if (enumConst == null) {
            return false;
        }
        if (enumConst instanceof InterpretedEnumConstant iec) {
            if (!iec.babbleClass().shape().id().equals(schema.enumTypeId)) {
                return false;
            }
        } else if (enumConst instanceof Enum<?> e) {
            BabbleTypeId ann = e.getDeclaringClass().getDeclaredAnnotation(BabbleTypeId.class);
            if (ann == null || !ann.value().equals(schema.enumTypeId)) {
                return false;
            }
        } else {
            return false;
        }
        long bit = schema.bitOf(enumConst);
        return (bits & bit) != 0L;
    }

    public boolean hasAll(BabbleFlagSet other) {
        requireSameEnum(other);
        return (bits & other.bits) == other.bits;
    }

    public boolean hasAny(BabbleFlagSet other) {
        requireSameEnum(other);
        return (bits & other.bits) != 0L;
    }

    public BabbleFlagSet with(Object enumConst) {
        return new BabbleFlagSet(schema, bits | schema.bitOf(enumConst));
    }

    public BabbleFlagSet without(Object enumConst) {
        return new BabbleFlagSet(schema, bits & ~schema.bitOf(enumConst));
    }

    public BabbleFlagSet union(BabbleFlagSet other) {
        requireSameEnum(other);
        return new BabbleFlagSet(schema, bits | other.bits);
    }

    public BabbleFlagSet intersect(BabbleFlagSet other) {
        requireSameEnum(other);
        return new BabbleFlagSet(schema, bits & other.bits);
    }

    public BabbleFlagSet xor(BabbleFlagSet other) {
        requireSameEnum(other);
        return new BabbleFlagSet(schema, bits ^ other.bits);
    }

    public BabbleFlagSet complement() {
        return new BabbleFlagSet(schema, (~bits) & schema.allMask);
    }

    private void requireSameEnum(BabbleFlagSet other) {
        if (other == null || !schema.enumTypeId.equals(other.schema.enumTypeId)) {
            throw new BabbleException(
                    "Type error: expected flagset of "
                            + schema.enumName
                            + ", got "
                            + Types.describe(other));
        }
    }

    @Override
    public Iterator<Object> iterator() {
        return new Iterator<>() {
            private long remaining = bits;

            @Override
            public boolean hasNext() {
                return remaining != 0L;
            }

            @Override
            public Object next() {
                if (remaining == 0L) {
                    throw new NoSuchElementException();
                }
                int tz = Long.numberOfTrailingZeros(remaining);
                remaining &= remaining - 1L;
                return schema.bitTable[tz];
            }
        };
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof BabbleFlagSet other
                && this.bits == other.bits
                && this.schema.enumTypeId.equals(other.schema.enumTypeId);
    }

    @Override
    public int hashCode() {
        return schema.wide ? Long.hashCode(bits) : Integer.hashCode((int) bits);
    }

    @Override
    public String toString() {
        return schema.formatBits(bits);
    }

    // ---- Dynamic member & factory dispatch (used by Interpreter and boxed dynamic access) ----

    /** Singleton bare {@code flagset} factory value ({@code flagset(e1, e2, ...)}). */
    public static final Factory BARE_FACTORY = new Factory(null);

    /**
     * Runtime factory value for bare {@code flagset} (when {@code schema == null}) or typed {@code
     * flagset of E} ({@code BIP082-D2}).
     */
    public static final class Factory implements Callable {
        private final Schema schema;

        public Factory(Schema schema) {
            this.schema = schema;
        }

        public Schema schema() {
            return schema;
        }

        public BabbleFlagSet ofArgs(Object[] args) {
            Schema s = schema;
            if (s == null) {
                if (args.length == 0) {
                    throw new BabbleException(
                            "Cannot infer enum type for empty flagset(): write 'flagset of E ()'");
                }
                s = schemaFromConstant(args[0]);
            }
            long mask = 0L;
            for (Object arg : args) {
                mask |= s.bitOf(arg);
            }
            return BabbleFlagSet.of(s, mask);
        }

        @Override
        public Object call(
                ScriptRuntime runtime,
                Object[] args,
                String[] names,
                org.babblelang.common.CallSite site) {
            return ofArgs(args);
        }

        private static Schema schemaFromConstant(Object c) {
            if (c instanceof InterpretedEnumConstant iec) {
                List<?> vals = iec.enumValues();
                boolean sparse = iec.hasValue();
                boolean wide = sparse ? (iec.value() instanceof Long) : vals.size() > 32;
                return Schema.forInterpreted(
                        iec.babbleClass().shape().id(),
                        iec.babbleClass().name(),
                        wide,
                        sparse,
                        vals);
            }
            throw new BabbleException(
                    "flagset arguments must be Babble enum constants: " + Types.describe(c));
        }
    }

    /** Dynamic property/method lookup on a {@link Factory} ({@code (flagset of E).<name>}). */
    public static Object factoryMember(Factory factory, String name) {
        Schema s = factory.schema();
        if (s == null) {
            throw new BabbleException(
                    "flagset requires an enum type argument: write (flagset of E)." + name);
        }
        return switch (name) {
            case "empty" -> BabbleFlagSet.empty(s);
            case "all" -> BabbleFlagSet.all(s);
            case "of" ->
                    new BoundMethod((thiz, rt, args, names, site) -> factory.ofArgs(args), factory);
            case "fromBits" ->
                    new BoundMethod(
                            (thiz, rt, args, names, site) ->
                                    BabbleFlagSet.fromBits(s, ((Number) args[0]).longValue()),
                            factory);
            case "fromBitsTruncating" ->
                    new BoundMethod(
                            (thiz, rt, args, names, site) ->
                                    BabbleFlagSet.fromBitsTruncating(
                                            s, ((Number) args[0]).longValue()),
                            factory);
            default -> throw Members.noSuchMember(name);
        };
    }

    /** Dynamic property/method lookup on a {@link BabbleFlagSet} instance. */
    public static Object member(BabbleFlagSet fs, String name) {
        return switch (name) {
            case "bits" -> fs.bitsValue();
            case "has" -> new BoundMethod((thiz, rt, args, names, site) -> fs.has(args[0]), fs);
            case "hasAll" ->
                    new BoundMethod(
                            (thiz, rt, args, names, site) -> fs.hasAll((BabbleFlagSet) args[0]),
                            fs);
            case "hasAny" ->
                    new BoundMethod(
                            (thiz, rt, args, names, site) -> fs.hasAny((BabbleFlagSet) args[0]),
                            fs);
            case "with" -> new BoundMethod((thiz, rt, args, names, site) -> fs.with(args[0]), fs);
            case "without" ->
                    new BoundMethod((thiz, rt, args, names, site) -> fs.without(args[0]), fs);
            case "isEmpty" -> new BoundMethod((thiz, rt, args, names, site) -> fs.isEmpty(), fs);
            case "size" -> new BoundMethod((thiz, rt, args, names, site) -> fs.size(), fs);
            case "toString" -> new BoundMethod((thiz, rt, args, names, site) -> fs.toString(), fs);
            case "hashCode" -> new BoundMethod((thiz, rt, args, names, site) -> fs.hashCode(), fs);
            case "equals" ->
                    new BoundMethod((thiz, rt, args, names, site) -> fs.equals(args[0]), fs);
            default -> throw Members.noSuchMember(name);
        };
    }
}
