package org.babblelang.analysis.model;

import java.util.Objects;

/**
 * Declarative specification of a single fixed-schema core member operation ({@code BIP098-D5}),
 * uniting typing signature instantiation, effect/capability transfer metadata, and lowering
 * dispatch rules in one immutable record.
 */
public record CoreOpSpec(
        CoreOpId id,
        CoreTypeFamily ownerFamily,
        String methodName,
        ElementFilter elementFilter,
        SignatureTemplate signature,
        CoreEffectSpec effectContract,
        CoreLoweringSpec loweringSpec) {

    public CoreOpSpec {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(ownerFamily, "ownerFamily");
        Objects.requireNonNull(methodName, "methodName");
        Objects.requireNonNull(elementFilter, "elementFilter");
        Objects.requireNonNull(signature, "signature");
        Objects.requireNonNull(effectContract, "effectContract");
        Objects.requireNonNull(loweringSpec, "loweringSpec");
    }

    public Type instantiateType(Type receiver) {
        return signature.instantiate(receiver, null);
    }

    public Type instantiateType(Type receiver, MapLookupContext mapCtx) {
        return signature.instantiate(receiver, mapCtx);
    }

    public boolean isSizeQuery() {
        return id == CoreOpId.ARRAY_SIZE || id == CoreOpId.SLICE_SIZE;
    }

    /** Receiver element/scalar eligibility gate for specialized operations. */
    public enum ElementFilter {
        ANY,
        BYTE_ONLY,
        FLOAT_OR_DOUBLE,
        DISCRETE_RANGE,
        BYTE_OR_SHORT,
        INT_ONLY;

        public boolean matches(Type receiver) {
            return switch (this) {
                case ANY -> true;
                case BYTE_ONLY -> {
                    Type elem = extractArrayOrSliceElement(receiver);
                    yield elem != null && Type.unrefined(elem) == Type.BYTE;
                }
                case FLOAT_OR_DOUBLE -> {
                    Type elem = extractArrayOrSliceElement(receiver);
                    if (elem == null) {
                        yield false;
                    }
                    Type base = Type.unrefined(elem);
                    yield base == Type.FLOAT || base == Type.DOUBLE;
                }
                case DISCRETE_RANGE -> {
                    Type elem = Type.rangeElement(receiver);
                    yield elem != null && Type.isDiscreteRangeElement(Type.unrefined(elem));
                }
                case BYTE_OR_SHORT -> {
                    Type base = Type.unrefined(receiver);
                    yield base == Type.BYTE || base == Type.SHORT;
                }
                case INT_ONLY -> Type.unrefined(receiver) == Type.INT;
            };
        }

        private static Type extractArrayOrSliceElement(Type receiver) {
            if (receiver instanceof Type.Array arr) {
                return arr.element();
            }
            if (receiver instanceof Type.Slice sl) {
                return sl.element();
            }
            return null;
        }
    }

    /** Pre-resolved map key/value types, capabilities, and axiom effects for {@code getOrBuild}. */
    public record MapLookupContext(
            Type keyType,
            Type valueType,
            Capability keyCap,
            Capability valueCap,
            EffectSet effects) {}

    /** Instantiates a core member's static {@link Type} for a concrete {@code receiver}. */
    @FunctionalInterface
    public interface SignatureTemplate {
        Type instantiate(Type receiver, MapLookupContext mapCtx);
    }

    /** Declarative effect and reference-capability transfer contract for a core member call. */
    public record CoreEffectSpec(
            EffectRule effectRule,
            boolean explicitNothrow,
            ReceiverModeKind receiverMode,
            ParamModeKind paramMode,
            ReturnKind returnKind,
            boolean localFreshRecvConfined,
            boolean sliceOverlapRead,
            boolean sliceArgStyle) {

        public static final CoreEffectSpec DELEGATED =
                new CoreEffectSpec(
                        EffectRule.DELEGATED,
                        false,
                        ReceiverModeKind.CONST_BORROW,
                        ParamModeKind.NONE,
                        ReturnKind.IMMUTABLE_CONST_SHARED,
                        false,
                        false,
                        false);

        public enum EffectRule {
            DELEGATED,
            PURE_NOTHROW,
            PURE_THROWING,
            ALLOC_NOTHROW,
            ALLOC_THROWING,
            FILL_ARITY_DEPENDENT,
            COPY_OF_ARITY_DEPENDENT,
            ELEM_EQUALITY,
            ELEM_HASH_CODE,
            ELEM_TO_STRING
        }

        public enum ReceiverModeKind {
            IMMUTABLE_BORROW,
            CONST_BORROW,
            MUT_NO_REF_WRITE,
            MUT_ELEM_DEPENDENT
        }

        public enum ParamModeKind {
            NONE,
            SINGLE_INDEX_BORROW,
            SINGLE_OPTIONAL_CONST_BORROW,
            ALL_IMMUTABLE_BORROW,
            ALL_CONST_BORROW,
            VALUE_AT_1,
            VALUE_AT_0,
            DST_AT_0,
            DST_AT_0_WITH_MUT_CAP,
            CONST_BORROW_X_AT_1
        }

        public enum ReturnKind {
            IMMUTABLE_CONST_SHARED,
            BORROW_VIEW_CONST,
            BORROW_VIEW_MUT,
            ELEMENT_PROJECTION,
            FRESH_ARRAY_COPY_ELEM_ALIAS,
            FRESH_ARRAY_UNALIASED
        }
    }

    /** Declarative lowering target specification for a core member operation. */
    public sealed interface CoreLoweringSpec {
        CoreLoweringSpec NONE = new None();

        enum ArityRule {
            EXACT_POSITIONAL_0,
            EXACT_POSITIONAL_1,
            EXACT_POSITIONAL_2,
            FILL_1_TO_3,
            COPY_OF_0_TO_1,
            COPY_TO_1_TO_4
        }

        enum RangeOpKind {
            START,
            END,
            INCLUSIVE,
            IS_EMPTY,
            CONTAINS,
            STEP,
            REVERSED,
            ITERATOR,
            EQUALS,
            HASH_CODE,
            TO_STRING
        }

        enum CollectionHelperKind {
            COPY,
            LIST_SLICE,
            LIST_AT,
            LIST_REMOVE_AT,
            MAP_GET_OR_BUILD,
            MAP_GET_OR_FILL
        }

        enum ScalarOpKind {
            WRAP_BYTE,
            WRAP_SHORT,
            WRAP_INT,
            TO_UNSIGNED_INT,
            TO_UNSIGNED_LONG
        }

        record None() implements CoreLoweringSpec {}

        record ArrayOp(
                LoweringTargets.ArrayOpKind primaryKind,
                LoweringTargets.ArrayOpKind altKind,
                ArityRule arityRule)
                implements CoreLoweringSpec {
            public ArrayOp(LoweringTargets.ArrayOpKind kind, ArityRule arityRule) {
                this(kind, null, arityRule);
            }

            public LoweringTargets.ArrayOpKind resolve(
                    boolean hasNamed, int argCount, boolean hasDefaultElement) {
                return switch (arityRule) {
                    case EXACT_POSITIONAL_0 -> !hasNamed && argCount == 0 ? primaryKind : null;
                    case EXACT_POSITIONAL_1 -> !hasNamed && argCount == 1 ? primaryKind : null;
                    case EXACT_POSITIONAL_2 -> !hasNamed && argCount == 2 ? primaryKind : null;
                    case FILL_1_TO_3 ->
                            !hasNamed && argCount == 1
                                    ? primaryKind
                                    : (argCount >= 1 && argCount <= 3 ? altKind : null);
                    case COPY_OF_0_TO_1 ->
                            argCount <= 1 ? (hasDefaultElement ? primaryKind : altKind) : null;
                    case COPY_TO_1_TO_4 -> argCount >= 1 && argCount <= 4 ? primaryKind : null;
                };
            }
        }

        record SliceOp(
                LoweringTargets.SliceOpKind primaryKind,
                LoweringTargets.SliceOpKind altKind,
                ArityRule arityRule)
                implements CoreLoweringSpec {
            public SliceOp(LoweringTargets.SliceOpKind kind, ArityRule arityRule) {
                this(kind, null, arityRule);
            }

            public LoweringTargets.SliceOpKind resolve(boolean hasNamed, int argCount) {
                return switch (arityRule) {
                    case EXACT_POSITIONAL_0 -> !hasNamed && argCount == 0 ? primaryKind : null;
                    case EXACT_POSITIONAL_1 -> !hasNamed && argCount == 1 ? primaryKind : null;
                    case EXACT_POSITIONAL_2 -> !hasNamed && argCount == 2 ? primaryKind : null;
                    case FILL_1_TO_3 ->
                            !hasNamed && argCount == 1
                                    ? primaryKind
                                    : (argCount >= 1 && argCount <= 3 ? altKind : null);
                    case COPY_OF_0_TO_1 -> argCount <= 1 ? primaryKind : null;
                    case COPY_TO_1_TO_4 -> argCount >= 1 && argCount <= 4 ? primaryKind : null;
                };
            }
        }

        record RangeOp(RangeOpKind kind, int arity) implements CoreLoweringSpec {}

        record FlagSetOp(
                LoweringTargets.FlagSetOpKind kind, boolean isProperty, boolean isStaticFactory)
                implements CoreLoweringSpec {}

        record CollectionHelper(CollectionHelperKind kind, int minArity, int maxArity)
                implements CoreLoweringSpec {}

        record ScalarOp(ScalarOpKind kind, int arity) implements CoreLoweringSpec {}
    }
}
