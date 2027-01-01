package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorShape;

/**
 * Sealed descriptor for domain intrinsic operations unified under {@link HirExpr.Intrinsic} ({@code
 * BIP091-D1}).
 *
 * <p>Each intrinsic payload carries its target-specific metadata, optimizer-populated flags ({@code
 * linearStackEligible}, {@code inBounds}, {@code reuseFirstUnique}), and self-contained effect and
 * purity traits ({@code BIP091-D3}).
 */
public sealed interface HirIntrinsic
        permits HirIntrinsic.IntParseFallback,
                HirIntrinsic.ArrayCreate,
                HirIntrinsic.ArrayOp,
                HirIntrinsic.SliceOp,
                HirIntrinsic.TensorOp,
                HirIntrinsic.NdSeqOp,
                HirIntrinsic.AutogradOp,
                HirIntrinsic.EnumOp,
                HirIntrinsic.FlagSetOp,
                HirIntrinsic.Range {

    /**
     * Whether evaluating this intrinsic always produces a non-null result (assuming it does not
     * throw).
     */
    default boolean alwaysNonNull() {
        return false;
    }

    /**
     * Whether this intrinsic operation itself is guaranteed pure, non-throwing, and terminating
     * once its operands have been evaluated.
     */
    default boolean isPureNothrowSelf() {
        return false;
    }

    /**
     * Computes the shallow {@link IrEffect} of executing this intrinsic given its receiver and
     * arguments ({@code BIP091-D3}).
     */
    IrEffect shallowEffect(
            HirExpr receiver,
            List<HirExpr> args,
            boolean hasCheck,
            Function<HirExpr, IrEffect.AliasClass> aliasOf,
            Predicate<HirExpr> isNonNull,
            Predicate<HirExpr> isNonNullReceiver,
            Predicate<HirExpr> isNonNegativeInt);

    /**
     * Fallback parser for integer literals that overflowed {@code long} or require runtime parsing.
     */
    record IntParseFallback(String text) implements HirIntrinsic {
        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            return IrEffect.PURE_MAY_THROW;
        }
    }

    /** Typed {@code array of T} allocation ({@code Array.of} / {@code Array.ofSize} / fill). */
    record ArrayCreate(
            LoweringTargets.ArrayCreationKind kind,
            PrimitiveKind elemKind,
            HirArrayElementType elementType,
            String componentInternalName,
            boolean componentIsJavaInterface,
            Class<?> componentClass,
            boolean linearStackEligible)
            implements HirIntrinsic {
        public ArrayCreate {
            elementType =
                    elementType != null
                            ? elementType
                            : HirArrayElementType.from(elemKind, null, false, 0, componentClass);
        }

        public ArrayCreate(
                LoweringTargets.ArrayCreationKind kind,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                String componentInternalName,
                boolean componentIsJavaInterface,
                Class<?> componentClass) {
            this(
                    kind,
                    elemKind,
                    elementType,
                    componentInternalName,
                    componentIsJavaInterface,
                    componentClass,
                    false);
        }

        public ArrayCreate withLinearStackEligible(boolean eligible) {
            if (linearStackEligible == eligible) {
                return this;
            }
            return new ArrayCreate(
                    kind,
                    elemKind,
                    elementType,
                    componentInternalName,
                    componentIsJavaInterface,
                    componentClass,
                    eligible);
        }

        @Override
        public boolean alwaysNonNull() {
            return true;
        }

        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            if (!hasCheck
                    && kind == LoweringTargets.ArrayCreationKind.SIZE
                    && args.size() == 1
                    && isNonNegativeInt.test(args.get(0))) {
                return IrEffect.PURE_NOTHROW;
            }
            return IrEffect.PURE_MAY_THROW;
        }
    }

    /** Typed {@code array of T} element, size, bulk, and byte-endian operations. */
    record ArrayOp(
            LoweringTargets.ArrayOpKind kind,
            String receiverText,
            PrimitiveKind elemKind,
            HirArrayElementType elementType,
            Class<?> arrayClass,
            Class<?> componentClass,
            boolean inBounds)
            implements HirIntrinsic {
        public ArrayOp {
            elementType =
                    elementType != null
                            ? elementType
                            : HirArrayElementType.from(elemKind, null, false, 0, componentClass);
        }

        public ArrayOp(
                LoweringTargets.ArrayOpKind kind,
                String receiverText,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                Class<?> arrayClass,
                Class<?> componentClass) {
            this(kind, receiverText, elemKind, elementType, arrayClass, componentClass, false);
        }

        public ArrayOp withInBounds(boolean provenInBounds) {
            if (inBounds == provenInBounds) {
                return this;
            }
            return new ArrayOp(
                    kind,
                    receiverText,
                    elemKind,
                    elementType,
                    arrayClass,
                    componentClass,
                    provenInBounds);
        }

        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            return switch (kind) {
                case SIZE ->
                        IrEffect.read(
                                IrEffect.AliasClass.FROZEN,
                                isNonNullReceiver.test(receiver) && !hasCheck,
                                true,
                                true);
                case GET,
                        GET_U8,
                        GET_I16_LE,
                        GET_I16_BE,
                        GET_U16_LE,
                        GET_U16_BE,
                        GET_I32_LE,
                        GET_I32_BE,
                        GET_I64_LE,
                        GET_I64_BE,
                        GET_F32_LE,
                        GET_F32_BE,
                        GET_F64_LE,
                        GET_F64_BE ->
                        IrEffect.read(
                                aliasOf.apply(receiver),
                                inBounds && isNonNullReceiver.test(receiver) && !hasCheck,
                                true,
                                true);
                case SET,
                        FILL,
                        SET_I16_LE,
                        SET_I16_BE,
                        SET_I32_LE,
                        SET_I32_BE,
                        SET_I64_LE,
                        SET_I64_BE,
                        SET_F32_LE,
                        SET_F32_BE,
                        SET_F64_LE,
                        SET_F64_BE ->
                        IrEffect.write(
                                aliasOf.apply(receiver),
                                elemKind.isPrimitive()
                                        && inBounds
                                        && isNonNullReceiver.test(receiver)
                                        && !hasCheck);
                case FILL_ALL ->
                        IrEffect.write(
                                aliasOf.apply(receiver),
                                elemKind.isPrimitive()
                                        && isNonNullReceiver.test(receiver)
                                        && !hasCheck);
                case COPY, FILL_RANGE -> IrEffect.write(aliasOf.apply(receiver), false);
                case COPY_TO ->
                        IrEffect.write(
                                args.isEmpty()
                                        ? IrEffect.AliasClass.SHARED
                                        : aliasOf.apply(args.get(0)),
                                false);
                case COPY_OF ->
                        IrEffect.read(
                                aliasOf.apply(receiver),
                                elemKind.isPrimitive()
                                        && !elemKind.isHalfFloat()
                                        && isNonNullReceiver.test(receiver)
                                        && args.size() == 1
                                        && isNonNegativeInt.test(args.get(0))
                                        && !hasCheck,
                                true,
                                true);
                case EQUALS, MISMATCH ->
                        IrEffect.read(
                                IrEffect.mergeAlias(
                                        aliasOf.apply(receiver),
                                        args.isEmpty()
                                                ? IrEffect.AliasClass.SHARED
                                                : aliasOf.apply(args.get(0))),
                                elemKind.isPrimitive()
                                        && isNonNullReceiver.test(receiver)
                                        && args.size() == 1
                                        && isNonNullReceiver.test(args.get(0))
                                        && !hasCheck,
                                true,
                                true);
                case HASH_CODE, TO_STRING ->
                        IrEffect.read(
                                aliasOf.apply(receiver),
                                elemKind.isPrimitive()
                                        && isNonNullReceiver.test(receiver)
                                        && !hasCheck,
                                true,
                                true);
                case COPY_OF_STRICT -> IrEffect.IMPURE_THROW;
            };
        }
    }

    /** Zero-copy {@code slice of T} creation and protocol operations ({@code BIP078}). */
    record SliceOp(
            LoweringTargets.SliceOpKind kind,
            String receiverText,
            PrimitiveKind elemKind,
            HirArrayElementType elementType,
            Class<?> arrayClass,
            Class<?> componentClass,
            boolean inBounds)
            implements HirIntrinsic {
        public SliceOp {
            elementType =
                    elementType != null
                            ? elementType
                            : HirArrayElementType.from(elemKind, null, false, 0, componentClass);
        }

        public SliceOp(
                LoweringTargets.SliceOpKind kind,
                String receiverText,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                Class<?> arrayClass,
                Class<?> componentClass) {
            this(kind, receiverText, elemKind, elementType, arrayClass, componentClass, false);
        }

        public SliceOp withInBounds(boolean provenInBounds) {
            if (inBounds == provenInBounds) {
                return this;
            }
            return new SliceOp(
                    kind,
                    receiverText,
                    elemKind,
                    elementType,
                    arrayClass,
                    componentClass,
                    provenInBounds);
        }

        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            return switch (kind) {
                case SIZE ->
                        IrEffect.read(
                                IrEffect.AliasClass.FROZEN,
                                isNonNullReceiver.test(receiver) && !hasCheck,
                                true,
                                true);
                case GET, GET_U8 ->
                        IrEffect.read(
                                aliasOf.apply(receiver),
                                inBounds && isNonNullReceiver.test(receiver) && !hasCheck,
                                true,
                                true);
                case GET_I16_LE,
                        GET_I16_BE,
                        GET_U16_LE,
                        GET_U16_BE,
                        GET_I32_LE,
                        GET_I32_BE,
                        GET_I64_LE,
                        GET_I64_BE,
                        GET_F32_LE,
                        GET_F32_BE,
                        GET_F64_LE,
                        GET_F64_BE ->
                        // Multi-byte endian reads require unit stride (`BIP108`
                        // `requireUnitStride`), so `inBounds` elides the `[0, length - width]`
                        // check without dropping/speculating the non-unit-stride check.
                        IrEffect.read(aliasOf.apply(receiver), false, true, true);
                case DOT ->
                        IrEffect.read(
                                IrEffect.mergeAlias(
                                        aliasOf.apply(receiver),
                                        args.isEmpty()
                                                ? IrEffect.AliasClass.SHARED
                                                : aliasOf.apply(args.get(0))),
                                false,
                                true,
                                true);
                case DOT_RAW ->
                        IrEffect.read(
                                IrEffect.mergeAlias(
                                        aliasOf.apply(receiver),
                                        args.size() > 2
                                                ? aliasOf.apply(args.get(2))
                                                : IrEffect.AliasClass.SHARED),
                                false,
                                true,
                                true);
                case SET ->
                        IrEffect.write(
                                aliasOf.apply(receiver),
                                elemKind.isPrimitive()
                                        && inBounds
                                        && isNonNullReceiver.test(receiver)
                                        && !hasCheck);
                case SET_I16_LE,
                        SET_I16_BE,
                        SET_I32_LE,
                        SET_I32_BE,
                        SET_I64_LE,
                        SET_I64_BE,
                        SET_F32_LE,
                        SET_F32_BE,
                        SET_F64_LE,
                        SET_F64_BE ->
                        // Multi-byte endian writes require unit stride (`BIP108`).
                        IrEffect.write(aliasOf.apply(receiver), false);
                case FILL_ALL ->
                        IrEffect.write(
                                aliasOf.apply(receiver),
                                elemKind.isPrimitive()
                                        && isNonNullReceiver.test(receiver)
                                        && !hasCheck);
                case FILL_RANGE, COPY_TO, COPY_FROM_ARRAY, SCALE, AXPY, SCALE_RAW, AXPY_RAW ->
                        IrEffect.write(aliasOf.apply(receiver), false);
                case OF_ARRAY ->
                        IrEffect.read(
                                IrEffect.AliasClass.FROZEN,
                                isNonNullReceiver.test(receiver) && !hasCheck,
                                true,
                                true);
                case TO_ARRAY ->
                        IrEffect.read(
                                aliasOf.apply(receiver),
                                isNonNullReceiver.test(receiver) && !hasCheck,
                                true,
                                true);
                case EQUALS, MISMATCH ->
                        IrEffect.read(
                                IrEffect.mergeAlias(
                                        aliasOf.apply(receiver),
                                        args.isEmpty()
                                                ? IrEffect.AliasClass.SHARED
                                                : aliasOf.apply(args.get(0))),
                                elemKind.isPrimitive()
                                        && isNonNullReceiver.test(receiver)
                                        && args.size() == 1
                                        && isNonNullReceiver.test(args.get(0))
                                        && !hasCheck,
                                true,
                                true);
                case HASH_CODE, TO_STRING ->
                        IrEffect.read(
                                aliasOf.apply(receiver),
                                elemKind.isPrimitive()
                                        && isNonNullReceiver.test(receiver)
                                        && !hasCheck,
                                true,
                                true);
                case OF_RANGE,
                        SUB_RANGE,
                        SPLIT_ARRAY_AT,
                        SPLIT_SLICE_AT,
                        CHUNKS_ARRAY,
                        CHUNKS_SLICE ->
                        IrEffect.IMPURE_THROW;
            };
        }
    }

    /**
     * Structured tensor factory, view, elementwise, reduction, contraction, update, or builder
     * operation ({@code BIP033-I3}–{@code P5}).
     *
     * <p>Operands are packed into {@link HirExpr.Intrinsic#args()} as {@code [dims...,
     * callArgs...]} in exact left-to-right evaluation order with {@code dimCount == dims.size()}.
     */
    record TensorOp(TensorCallPlan plan, int dimCount, boolean reuseFirstUnique)
            implements HirIntrinsic {
        public TensorOp withReuse(boolean reuse) {
            return reuse == reuseFirstUnique ? this : new TensorOp(plan, dimCount, reuse);
        }

        public List<HirExpr> dims(List<HirExpr> packedArgs) {
            return dimCount == 0 ? List.of() : packedArgs.subList(0, dimCount);
        }

        public List<HirExpr> callArgs(List<HirExpr> packedArgs) {
            return dimCount == 0 ? packedArgs : packedArgs.subList(dimCount, packedArgs.size());
        }

        public static List<HirExpr> packArgs(List<HirExpr> dims, List<HirExpr> callArgs) {
            boolean noDims = dims == null || dims.isEmpty();
            boolean noArgs = callArgs == null || callArgs.isEmpty();
            if (noDims && noArgs) {
                return List.of();
            }
            if (noDims) {
                return List.copyOf(callArgs);
            }
            if (noArgs) {
                return List.copyOf(dims);
            }
            List<HirExpr> combined = new ArrayList<>(dims.size() + callArgs.size());
            combined.addAll(dims);
            combined.addAll(callArgs);
            return List.copyOf(combined);
        }

        @Override
        public boolean alwaysNonNull() {
            return true;
        }

        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            if (plan == null) {
                return IrEffect.IMPURE_THROW;
            }
            return switch (plan.kind()) {
                case META_RANK,
                        META_SIZE,
                        META_SHAPE,
                        META_DTYPE,
                        META_IS_CONTIGUOUS,
                        OP_HOIST_CONTIG_FLOAT,
                        VIEW_RELABEL ->
                        hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
                case META_DIM ->
                        (!hasCheck && isSafeStaticMetaDim(plan))
                                ? IrEffect.PURE_NOTHROW
                                : IrEffect.PURE_MAY_THROW;
                case BUILDER_SET,
                        BUILDER_FILL,
                        BUILDER_BUILD,
                        OP_COPY_TO,
                        OP_WITH_DIMS,
                        FACTORY_RAND ->
                        IrEffect.IMPURE_THROW;
                default ->
                        (reuseFirstUnique
                                        || TensorCallPlan.hasDetailFlag(plan.opDetail(), "reuseB"))
                                ? IrEffect.IMPURE_THROW
                                : IrEffect.PURE_MAY_THROW;
            };
        }

        private static boolean isSafeStaticMetaDim(TensorCallPlan plan) {
            TensorShape shape = plan.targetShape();
            if (shape == null
                    || !shape.isFixedRank()
                    || plan.resolvedAxes() == null
                    || plan.resolvedAxes().length != 1) {
                return false;
            }
            int rank = shape.fixedRank();
            int ax = plan.resolvedAxes()[0];
            if (ax < 0) {
                ax += rank;
            }
            return ax >= 0 && ax < rank;
        }
    }

    /**
     * Transient pre-{@code PassManager} automatic differentiation &amp; parameter-tree algebra
     * intrinsic ({@code BIP107}), lowered into standard {@link HirExpr} and {@link TensorOp} nodes
     * by {@code HirAdPass} before {@code PassManager} optimization.
     */
    record AutogradOp(AutogradPlan plan) implements HirIntrinsic {
        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            return IrEffect.PURE_MAY_THROW;
        }
    }

    /** Built-in enum field read or static/instance helper call ({@code BIP056-D5}, {@code D11}). */
    record EnumOp(
            HirExpr.EnumOpKind op,
            String typeId,
            String enumName,
            PrimitiveKind valueKind,
            String valueJvmDesc,
            boolean nothrowOp)
            implements HirIntrinsic {
        public EnumOp {
            valueKind = valueKind != null ? valueKind : PrimitiveKind.NONE;
        }

        public HirExpr arg(List<HirExpr> args) {
            return args.isEmpty() ? null : args.get(0);
        }

        @Override
        public boolean isPureNothrowSelf() {
            return nothrowOp;
        }

        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            return (nothrowOp && !hasCheck) ? IrEffect.PURE_NOTHROW : IrEffect.PURE_MAY_THROW;
        }
    }

    /**
     * Range literal {@code start..end} / {@code start..<end} packed with {@code args = [start,
     * end]}.
     */
    record Range(
            boolean inclusive, PrimitiveKind elemKind, boolean stringElement, String enumTypeId)
            implements HirIntrinsic {
        public Range {
            elemKind = elemKind != null ? elemKind : PrimitiveKind.NONE;
        }

        public boolean isEnum() {
            return enumTypeId != null;
        }

        public HirExpr start(List<HirExpr> args) {
            return args.get(0);
        }

        public HirExpr end(List<HirExpr> args) {
            return args.get(1);
        }

        @Override
        public boolean alwaysNonNull() {
            return true;
        }

        @Override
        public boolean isPureNothrowSelf() {
            return elemKind.isPrimitive() || stringElement;
        }

        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            return elemKind.isPrimitive() ? IrEffect.PURE_NOTHROW : IrEffect.PURE_MAY_THROW;
        }
    }

    /** Kind of {@link FlagSetOp} intrinsic operation ({@code BIP082}). */
    enum FlagSetIntrinsicKind {
        ENUM_BIT,
        BITS,
        SIZE,
        FROM_BITS,
        FROM_BITS_TRUNCATING,
        TO_STRING,
        HASH_CODE
    }

    /** Unboxed {@code flagset of E} intrinsic operation ({@code BIP082-D2}, {@code BIP082-D3}). */
    record FlagSetOp(FlagSetIntrinsicKind kind, HirFlagSetMeta flagSet) implements HirIntrinsic {
        @Override
        public boolean alwaysNonNull() {
            return kind != FlagSetIntrinsicKind.FROM_BITS;
        }

        @Override
        public boolean isPureNothrowSelf() {
            return true;
        }

        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            return hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
        }
    }

    /**
     * Multi-dimensional {@code array} / strided {@code slice} operation or zero-copy {@code array}/
     * {@code slice -> tensor} coercion ({@code BIP108}).
     *
     * <p>Operands are packed into {@link HirExpr.Intrinsic#args()} as {@code [dims...,
     * callArgs...]} with {@code dimCount == dims.size()}.
     */
    record NdSeqOp(
            org.babblelang.analysis.model.SeqCallPlan plan,
            PrimitiveKind elemKind,
            HirArrayElementType elementType,
            LoweringTargets.ArrayCreationTarget creationTarget,
            int dimCount,
            boolean uniqueSource)
            implements HirIntrinsic {
        public NdSeqOp {
            elemKind = elemKind != null ? elemKind : PrimitiveKind.NONE;
            elementType =
                    elementType != null
                            ? elementType
                            : HirArrayElementType.from(elemKind, null, false, 0, null);
        }

        public List<HirExpr> dims(List<HirExpr> packedArgs) {
            return dimCount == 0 ? List.of() : packedArgs.subList(0, dimCount);
        }

        public List<HirExpr> callArgs(List<HirExpr> packedArgs) {
            return dimCount == 0 ? packedArgs : packedArgs.subList(dimCount, packedArgs.size());
        }

        @Override
        public boolean alwaysNonNull() {
            if (plan == null) {
                return false;
            }
            return switch (plan.kind()) {
                case OP_AT,
                        OP_SET,
                        OP_FILL,
                        OP_COPY_TO,
                        BLAS_SCALE,
                        BLAS_AXPY,
                        BLAS_GEMV,
                        BLAS_GER,
                        BLAS_GEMM,
                        OP_WITH_DIMS,
                        COERCE_TO_TENSOR ->
                        false;
                default -> true;
            };
        }

        @Override
        public IrEffect shallowEffect(
                HirExpr receiver,
                List<HirExpr> args,
                boolean hasCheck,
                Function<HirExpr, IrEffect.AliasClass> aliasOf,
                Predicate<HirExpr> isNonNull,
                Predicate<HirExpr> isNonNullReceiver,
                Predicate<HirExpr> isNonNegativeInt) {
            if (plan == null) {
                return IrEffect.IMPURE_THROW;
            }
            return switch (plan.kind()) {
                case COERCE_TO_TENSOR -> hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
                case RAISE_BOUNDS -> IrEffect.PURE_MAY_THROW;
                case META_RANK, META_SIZE, META_IS_CONTIGUOUS, RAW_DATA, RAW_OFFSET, RAW_STRIDE ->
                        IrEffect.read(
                                IrEffect.AliasClass.FROZEN,
                                isNonNull.test(receiver) && !hasCheck,
                                true,
                                true);
                case META_DIM ->
                        IrEffect.read(
                                IrEffect.AliasClass.FROZEN,
                                plan.nothrow() && isNonNull.test(receiver) && !hasCheck,
                                true,
                                true);
                case OP_AT, BLAS_DOT ->
                        IrEffect.read(IrEffect.AliasClass.SHARED, false, true, true);
                case OP_SET,
                        OP_FILL,
                        OP_COPY_TO,
                        BLAS_SCALE,
                        BLAS_AXPY,
                        BLAS_GEMV,
                        BLAS_GER,
                        BLAS_GEMM ->
                        IrEffect.write(IrEffect.AliasClass.SHARED, false);
                default -> IrEffect.IMPURE_THROW;
            };
        }
    }
}
