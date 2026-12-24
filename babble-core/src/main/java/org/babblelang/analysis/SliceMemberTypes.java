package org.babblelang.analysis;

import java.util.EnumSet;
import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;

/**
 * Member type signatures for {@code slice of T} and slice-creating methods on {@code array of T}
 * ({@code BIP078-D2}, {@code BIP078-D3}, {@code BIP078-D5}).
 */
final class SliceMemberTypes {
    private SliceMemberTypes() {}

    static final EffectSet SLICE_SIZE_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    static final EffectSet SLICE_READ_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    static final EffectSet SLICE_MUT_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC), true, true, false, true);

    static final EffectSet SLICE_ALLOC_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    true,
                    true);

    static final EffectSet SLICE_COPY_TO_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC), false, true, false, true);

    private static final Type.Parameter START_PARAM =
            new Type.Parameter("start", Type.INT, false, false, true, false);
    private static final Type.Parameter END_PARAM =
            new Type.Parameter("end", Type.INT, false, false, true, false);
    private static final Type.Parameter LEN_PARAM =
            new Type.Parameter("len", Type.INT, false, false, true, false);
    private static final Type.Parameter MID_PARAM =
            new Type.Parameter("mid", Type.INT, false, false, true, false);
    private static final Type.Parameter CHUNK_SIZE_PARAM =
            new Type.Parameter("chunkSize", Type.INT, false, false, true, false);

    static boolean isSliceCreationMethod(String name) {
        return switch (name) {
            case "asSlice",
                    "slice",
                    "sliceLen",
                    "sliceMut",
                    "sliceLenMut",
                    "splitAt",
                    "splitAtMut",
                    "chunksMut" ->
                    true;
            default -> false;
        };
    }

    /** Slice-creating members on {@code array of T} (and sub-slicing on {@code slice of T}). */
    static Type sliceCreationMember(Type element, Capability elemCap, String name) {
        Type.Slice sliceType = new Type.Slice(element, elemCap);
        return switch (name) {
            case "asSlice" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            sliceType,
                            Capability.CONST_BORROWED,
                            SLICE_SIZE_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            case "slice" ->
                    new Type.Function(
                            List.of(),
                            List.of(START_PARAM, END_PARAM),
                            sliceType,
                            Capability.CONST_BORROWED,
                            SLICE_READ_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            case "sliceLen" ->
                    new Type.Function(
                            List.of(),
                            List.of(START_PARAM, LEN_PARAM),
                            sliceType,
                            Capability.CONST_BORROWED,
                            SLICE_READ_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            case "sliceMut" ->
                    new Type.Function(
                            List.of(),
                            List.of(START_PARAM, END_PARAM),
                            sliceType,
                            Capability.MUT_BORROWED,
                            SLICE_MUT_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            case "sliceLenMut" ->
                    new Type.Function(
                            List.of(),
                            List.of(START_PARAM, LEN_PARAM),
                            sliceType,
                            Capability.MUT_BORROWED,
                            SLICE_MUT_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            case "splitAt" ->
                    new Type.Function(
                            List.of(),
                            List.of(MID_PARAM),
                            new Type.Tuple(
                                    List.of(
                                            new Type.TupleElem(
                                                    sliceType, Capability.CONST_BORROWED),
                                            new Type.TupleElem(
                                                    sliceType, Capability.CONST_BORROWED))),
                            Capability.CONST_BORROWED,
                            SLICE_READ_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            case "splitAtMut" ->
                    new Type.Function(
                            List.of(),
                            List.of(MID_PARAM),
                            new Type.Tuple(
                                    List.of(
                                            new Type.TupleElem(sliceType, Capability.MUT_BORROWED),
                                            new Type.TupleElem(
                                                    sliceType, Capability.MUT_BORROWED))),
                            Capability.MUT_BORROWED,
                            SLICE_MUT_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            case "chunksMut" ->
                    new Type.Function(
                            List.of(),
                            List.of(CHUNK_SIZE_PARAM),
                            new Type.JavaInstance(
                                    java.util.List.class,
                                    List.of(sliceType),
                                    List.of(Capability.MUT_BORROWED)),
                            Capability.MUT_BORROWED,
                            SLICE_MUT_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            default -> null;
        };
    }

    /** All members of {@code slice of T}. */
    static Type sliceMember(Type.Slice slice, String name) {
        Type creation = sliceCreationMember(slice.element(), slice.elementCapability(), name);
        if (creation != null) {
            return creation;
        }
        return switch (name) {
            case "size" -> new Type.Function(List.of(), Type.NONNEG_INT, SLICE_SIZE_EFFECTS);
            case "get", "at" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "index", Type.INT, false, false, true, false)),
                            slice.element(),
                            SLICE_READ_EFFECTS);
            case "set" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "index", Type.INT, false, false, true, false),
                                    new Type.Parameter(
                                            "value", slice.element(), false, false, false, true)),
                            Type.NULL,
                            SLICE_MUT_EFFECTS);
            case "fill" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "value", slice.element(), false, false, false, true),
                                    new Type.Parameter("start", Type.INT, true, false, true, false),
                                    new Type.Parameter("end", Type.INT, true, false, true, false)),
                            Type.NULL,
                            SLICE_MUT_EFFECTS);
            case "copyTo" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "dst",
                                            Type.union(
                                                    List.of(
                                                            new Type.Array(
                                                                    slice.element(),
                                                                    slice.elementCapability()),
                                                            slice)),
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.MUT_BORROWED),
                                    new Type.Parameter(
                                            "dstOff", Type.INT, true, false, true, false),
                                    new Type.Parameter(
                                            "srcOff", Type.INT, true, false, true, false),
                                    new Type.Parameter("len", Type.INT, true, false, true, false)),
                            Type.NULL,
                            SLICE_COPY_TO_EFFECTS);
            case "toArray" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            new Type.Array(slice.element(), slice.elementCapability()),
                            Capability.MUT_UNIQUE,
                            SLICE_ALLOC_EFFECTS,
                            java.util.Set.of(),
                            java.util.Set.of());
            case "equals" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "other", Type.NULLABLE_ANY, false, false, true, false)),
                            Type.BOOL,
                            SLICE_READ_EFFECTS);
            case "mismatch" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "other",
                                            slice,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_BORROWED)),
                            Type.INT,
                            SLICE_SIZE_EFFECTS);
            case "hashCode" -> new Type.Function(List.of(), Type.INT, SLICE_READ_EFFECTS);
            case "toString" -> new Type.Function(List.of(), Type.STRING, SLICE_READ_EFFECTS);
            case "dot" -> {
                Type base = Type.unrefined(slice.element());
                if (base == Type.FLOAT || base == Type.DOUBLE) {
                    yield new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "other",
                                            slice,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_BORROWED)),
                            base,
                            SLICE_READ_EFFECTS);
                }
                yield null;
            }
            case "scale" -> {
                Type base = Type.unrefined(slice.element());
                if (base == Type.FLOAT || base == Type.DOUBLE) {
                    yield new Type.Function(
                            List.of(new Type.Parameter("alpha", base, false, false, true, false)),
                            Type.NULL,
                            SLICE_MUT_EFFECTS);
                }
                yield null;
            }
            case "axpy" -> {
                Type base = Type.unrefined(slice.element());
                if (base == Type.FLOAT || base == Type.DOUBLE) {
                    yield new Type.Function(
                            List.of(
                                    new Type.Parameter("alpha", base, false, false, true, false),
                                    new Type.Parameter(
                                            "x",
                                            slice,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_BORROWED)),
                            Type.NULL,
                            SLICE_MUT_EFFECTS);
                }
                yield null;
            }
            default -> ArrayMemberTypes.byteBinaryMember(slice.element(), name);
        };
    }

    static boolean isSliceBlasMethod(String name) {
        return "dot".equals(name) || "scale".equals(name) || "axpy".equals(name);
    }
}
