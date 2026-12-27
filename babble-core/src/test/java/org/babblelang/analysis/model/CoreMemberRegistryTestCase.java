package org.babblelang.analysis.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import org.babblelang.analysis.model.CoreOpSpec.CoreEffectSpec.EffectRule;
import org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.Range;
import org.junit.jupiter.api.Test;

/**
 * Invariant and metadata consistency suite for {@link CoreMemberRegistry} and {@link CoreOpSpec}
 * ({@code BIP098-D5}, {@code BIP098-I5}).
 */
class CoreMemberRegistryTestCase {

    private static Type sampleReceiver(CoreOpSpec spec) {
        Type elem =
                switch (spec.elementFilter()) {
                    case BYTE_ONLY -> Type.BYTE;
                    case FLOAT_OR_DOUBLE -> Type.DOUBLE;
                    default -> Type.INT;
                };
        return switch (spec.ownerFamily()) {
            case ARRAY -> new Type.Array(elem);
            case SLICE -> new Type.Slice(elem);
            case RANGE -> new JavaInstanceType(Range.class, List.of(Type.INT));
            case LIST -> new JavaInstanceType(List.class, List.of(Type.STRING));
            case SET -> new JavaInstanceType(Set.class, List.of(Type.STRING));
            case SORTED_SET -> new JavaInstanceType(SortedSet.class, List.of(Type.STRING));
            case MAP -> new JavaInstanceType(Map.class, List.of(Type.STRING, Type.INT));
            case SORTED_MAP ->
                    new JavaInstanceType(SortedMap.class, List.of(Type.STRING, Type.INT));
            case FLAGSET, FLAGSET_FACTORY -> {
                TypeDescriptor enumDesc =
                        new TypeDescriptor(
                                "Perm@test", ClassShape.Kind.ENUM, "Perm", List.of(), true);
                enumDesc.enumConstants.add(
                        new TypeDescriptor.EnumConstant(
                                "READ", 0, null, PrimitiveKind.NONE, false));
                enumDesc.enumConstants.add(
                        new TypeDescriptor.EnumConstant(
                                "WRITE", 1, null, PrimitiveKind.NONE, false));
                InstanceType enumInst = new InstanceType(enumDesc);
                yield spec.ownerFamily() == CoreTypeFamily.FLAGSET
                        ? new Type.FlagSet(enumInst)
                        : new Type.CoreFlagSet(enumInst);
            }
            case SCALAR ->
                    spec.elementFilter() == CoreOpSpec.ElementFilter.INT_ONLY
                            ? Type.INT
                            : Type.BYTE;
            case SCALAR_STATIC -> null;
        };
    }

    @Test
    void everyCoreOpIdIsRegisteredWithConsistentFacets() {
        List<CoreOpSpec> specs = CoreMemberRegistry.allSpecs();
        assertFalse(specs.isEmpty());
        assertEquals(CoreOpId.values().length, specs.size());

        EnumSet<CoreOpId> seenIds = EnumSet.noneOf(CoreOpId.class);
        Map<CoreTypeFamily, Set<String>> seenNamesByFamily = new HashMap<>();

        for (CoreOpSpec spec : specs) {
            assertNotNull(spec.id());
            assertTrue(seenIds.add(spec.id()), "Duplicate CoreOpId: " + spec.id());
            assertEquals(spec, CoreMemberRegistry.byId(spec.id()));
            assertFalse(spec.methodName().isBlank());
            assertNotNull(spec.effectContract());
            assertNotNull(spec.loweringSpec());

            if (spec.ownerFamily() != CoreTypeFamily.SCALAR_STATIC) {
                assertTrue(
                        seenNamesByFamily
                                .computeIfAbsent(spec.ownerFamily(), k -> new HashSet<>())
                                .add(spec.methodName()),
                        "Duplicate (family, name): "
                                + spec.ownerFamily()
                                + "."
                                + spec.methodName());
                assertEquals(
                        spec, CoreMemberRegistry.lookupRaw(spec.ownerFamily(), spec.methodName()));
            }

            // Every ARRAY and SLICE operation must declare a concrete non-DELEGATED effect rule.
            if (spec.ownerFamily() == CoreTypeFamily.ARRAY
                    || spec.ownerFamily() == CoreTypeFamily.SLICE) {
                assertNotEquals(
                        EffectRule.DELEGATED,
                        spec.effectContract().effectRule(),
                        "Expected concrete effect rule for " + spec.id());
                if (spec.id() != CoreOpId.SLICE_AS_SLICE) {
                    assertTrue(
                            spec.loweringSpec() instanceof CoreLoweringSpec.ArrayOp
                                    || spec.loweringSpec() instanceof CoreLoweringSpec.SliceOp,
                            "Expected ArrayOp or SliceOp lowering for " + spec.id());
                }
            }

            Type sample = sampleReceiver(spec);
            Type instantiated = spec.instantiateType(sample);
            assertNotNull(instantiated, "Null instantiated type for " + spec.id());
            assertNotEquals(Type.ERROR, instantiated, "ERROR instantiated type for " + spec.id());

            if (sample != null) {
                assertEquals(spec, CoreMemberRegistry.lookup(sample, spec.methodName()));
            }
        }
    }

    @Test
    void elementFiltersGateSpecializedOperations() {
        Type.Array intArr = new Type.Array(Type.INT);
        Type.Array byteArr = new Type.Array(Type.BYTE);
        assertNull(CoreMemberRegistry.lookup(intArr, "getI32LE"));
        assertNotNull(CoreMemberRegistry.lookup(byteArr, "getI32LE"));

        Type.Slice intSlice = new Type.Slice(Type.INT);
        Type.Slice floatSlice = new Type.Slice(Type.FLOAT);
        assertNull(CoreMemberRegistry.lookup(intSlice, "dot"));
        assertNotNull(CoreMemberRegistry.lookup(floatSlice, "dot"));

        Type doubleRange = new JavaInstanceType(Range.class, List.of(Type.DOUBLE));
        assertNotNull(CoreMemberRegistry.lookup(doubleRange, "contains"));
        assertNull(CoreMemberRegistry.lookup(doubleRange, "step"));
        assertNotNull(CoreMemberRegistry.lookupRaw(CoreTypeFamily.RANGE, "step"));

        assertNotNull(CoreMemberRegistry.scalarStaticMemberType("byte", "wrap"));
        assertNotNull(CoreMemberRegistry.scalarStaticMemberType("short", "wrap"));
        assertNotNull(CoreMemberRegistry.scalarStaticMemberType("int", "wrap"));
        assertNull(CoreMemberRegistry.scalarStaticMemberType("long", "wrap"));
    }
}
