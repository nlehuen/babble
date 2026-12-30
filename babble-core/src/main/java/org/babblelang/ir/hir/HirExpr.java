package org.babblelang.ir.hir;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.CallSite;

/**
 * Sealed hierarchy of High-Level Typed IR ({@code HIR}) expressions (BIP014-I1).
 *
 * <p>Every node is an immutable Java 21 {@code record} detached from ANTLR4 {@code
 * ParserRuleContext}, carrying its resolved {@link ExprMeta} so Nanopass rewriters and {@code
 * HirEmitter} can pattern-match exhaustively without consulting parse-tree side tables.
 */
public sealed interface HirExpr
        permits HirExpr.Const,
                HirExpr.CoreCollectionRef,
                HirExpr.CoreExceptionRef,
                HirExpr.VarRead,
                HirExpr.NameRead,
                HirExpr.ThisRef,
                HirExpr.RecurseRef,
                HirExpr.Def,
                HirExpr.VarAssign,
                HirExpr.NameAssign,
                HirExpr.FieldSet,
                HirExpr.FieldGet,
                HirExpr.Intrinsic,
                HirExpr.TensorFusedKernel,
                HirExpr.Unary,
                HirExpr.Binary,
                HirExpr.Logic,
                HirExpr.Is,
                HirExpr.As,
                HirExpr.Coerce,
                HirExpr.Annotation,
                HirExpr.Block,
                HirExpr.If,
                HirExpr.Match,
                HirExpr.While,
                HirExpr.For,
                HirExpr.Try,
                HirExpr.Parallel,
                HirExpr.Break,
                HirExpr.Continue,
                HirExpr.Return,
                HirExpr.Throw,
                HirExpr.Call,
                HirExpr.SelfTailCall,
                HirExpr.MakeOverloadSet,
                HirExpr.OverloadSelect,
                HirExpr.FunctionRef,
                HirExpr.ClassExpr,
                HirExpr.InterfaceExpr,
                HirExpr.EnumConstRef,
                HirExpr.DirectNew,
                HirExpr.RecordReuse,
                HirExpr.Literally {

    ExprMeta meta();

    /**
     * Visits every immediate child {@link HirExpr} operand in exact left-to-right evaluation order
     * with zero heap allocation ({@code BIP091-D2}).
     */
    default void forEachChild(Consumer<HirExpr> visitor) {
        HirExprTraversal.forEachChild(this, visitor);
    }

    /**
     * Transforms every immediate child {@link HirExpr} operand copy-on-write, returning {@code
     * this} by reference identity when no child changed ({@code BIP091-D2}).
     */
    default HirExpr mapChildren(UnaryOperator<HirExpr> transform) {
        return HirExprTraversal.mapChildren(this, transform);
    }

    /**
     * Returns a copy of this node carrying {@code meta} while preserving every other component, or
     * {@code this} when {@code meta == meta()} ({@code BIP091-D2}).
     */
    default HirExpr withMeta(ExprMeta meta) {
        return meta == meta() ? this : HirExprTraversal.withMeta(this, meta);
    }

    /**
     * Returns {@code true} when this node is a purely structural or compile-time-only wrapper that
     * emits zero JVM bytecode or WebAssembly instructions (non-empty non-scope {@link Block} or
     * {@link Annotation}). Its child expressions still contribute their own cost in flattened node
     * counts.
     */
    default boolean isZeroCostWrapper() {
        return switch (this) {
            case Block b -> !b.opensNamespaceScope() && !b.statements().isEmpty();
            case Annotation ignored -> true;
            default -> false;
        };
    }

    enum UnaryOp {
        NEGATE,
        NOT,
        BIT_NOT
    }

    enum BinaryOp {
        ADD("+"),
        SUB("-"),
        MUL("*"),
        DIV("/"),
        FLOOR_DIV("//"),
        MOD("%"),
        BIT_AND("&"),
        BIT_OR("|"),
        BIT_XOR("^"),
        SHL("<<"),
        SHR(">>"),
        USHR(">>>"),
        LT("<"),
        LTE("<="),
        EQ("=="),
        NEQ("!="),
        GTE(">="),
        GT(">");

        private final String symbol;

        BinaryOp(String symbol) {
            this.symbol = symbol;
        }

        public String symbol() {
            return symbol;
        }

        public static BinaryOp ofSymbol(String symbol) {
            for (BinaryOp op : values()) {
                if (op.symbol.equals(symbol)) {
                    return op;
                }
            }
            throw new IllegalArgumentException("Unknown binary operator: " + symbol);
        }

        public boolean isComparison() {
            return switch (this) {
                case LT, LTE, EQ, NEQ, GTE, GT -> true;
                default -> false;
            };
        }

        public boolean isBitwise() {
            return switch (this) {
                case BIT_AND, BIT_OR, BIT_XOR, SHL, SHR, USHR -> true;
                default -> false;
            };
        }

        public boolean isShift() {
            return switch (this) {
                case SHL, SHR, USHR -> true;
                default -> false;
            };
        }

        public boolean isArithmetic() {
            return !isComparison();
        }
    }

    enum LogicOp {
        AND,
        OR
    }

    // ---------------------------------------------------------------- literals

    /**
     * Compile-time constant: {@code null}, {@code Boolean}, {@code Byte}, {@code Short}, {@code
     * Integer}, {@code Long}, {@code Float}, {@code Double}, {@code Character}, or {@code String}.
     */
    record Const(Object value, ExprMeta meta) implements HirExpr {}

    /**
     * Bare core collection constructor reference ({@code list}, {@code set}, {@code map}, etc.).
     */
    record CoreCollectionRef(String collectionKind, ExprMeta meta) implements HirExpr {}

    /**
     * Core {@code exception} class reference ({@code BabbleException}) as a value ({@code
     * BIP028-D2}).
     */
    record CoreExceptionRef(ExprMeta meta) implements HirExpr {}

    // ---------------------------------------------------------------- variables & names

    record VarRead(HirVar var, ExprMeta meta) implements HirExpr {}

    record NameRead(String name, boolean finalBinding, boolean definitelyDefined, ExprMeta meta)
            implements HirExpr {

        public NameRead asDefinitelyDefined() {
            return definitelyDefined ? this : new NameRead(name, finalBinding, true, meta);
        }
    }

    record ThisRef(HirVar var, int enclosingClassId, ExprMeta meta) implements HirExpr {}

    record RecurseRef(HirVar var, ExprMeta meta) implements HirExpr {}

    // ---------------------------------------------------------------- definitions & assignments

    record Def(
            String name, LoweringTargets.DefTarget target, HirVar var, HirExpr value, ExprMeta meta)
            implements HirExpr {}

    record VarAssign(
            HirVar var,
            String operator,
            HirExpr value,
            String targetText,
            String valueText,
            ExprMeta meta)
            implements HirExpr {}

    record NameAssign(
            String name,
            String operator,
            HirExpr value,
            String targetText,
            String valueText,
            ExprMeta meta)
            implements HirExpr {}

    /**
     * Unified member/field write ({@link HirFieldTarget}) ({@code BIP091-D1}).
     *
     * <p>{@code receiver} is {@code null} for {@link HirFieldTarget.ThisFieldInit} and static
     * {@link HirFieldTarget.JavaField} writes without a receiver expression.
     */
    record FieldSet(
            HirFieldTarget target, HirExpr receiver, String operator, HirExpr value, ExprMeta meta)
            implements HirExpr {

        public FieldSet withReceiverAndValue(HirExpr newReceiver, HirExpr newValue) {
            return (newReceiver == receiver && newValue == value)
                    ? this
                    : new FieldSet(target, newReceiver, operator, newValue, meta);
        }

        public FieldSet withValue(HirExpr newValue) {
            return newValue == value
                    ? this
                    : new FieldSet(target, receiver, operator, newValue, meta);
        }

        @Override
        public FieldSet withMeta(ExprMeta newMeta) {
            return newMeta == meta
                    ? this
                    : new FieldSet(target, receiver, operator, value, newMeta);
        }

        public static FieldSet thisFieldInit(
                int classId, int memberIndex, String memberName, HirExpr value, ExprMeta meta) {
            return new FieldSet(
                    new HirFieldTarget.ThisFieldInit(classId, memberIndex, memberName),
                    null,
                    null,
                    value,
                    meta);
        }

        public static FieldSet thisField(
                HirExpr receiver,
                String receiverText,
                int classId,
                String externalClassJvmName,
                int memberIndex,
                String memberName,
                String operator,
                HirExpr value,
                String targetText,
                String valueText,
                PrimitiveKind fieldKind,
                String fieldNominalDescriptor,
                boolean definitelyDefined,
                ExprMeta meta) {
            return new FieldSet(
                    new HirFieldTarget.ThisField(
                            receiverText,
                            classId,
                            externalClassJvmName,
                            memberIndex,
                            memberName,
                            fieldKind,
                            fieldNominalDescriptor,
                            false,
                            definitelyDefined,
                            targetText,
                            valueText),
                    receiver,
                    operator,
                    value,
                    meta);
        }

        public static FieldSet thisField(
                HirExpr receiver,
                String receiverText,
                int classId,
                String externalClassJvmName,
                int memberIndex,
                String memberName,
                String operator,
                HirExpr value,
                String targetText,
                String valueText,
                PrimitiveKind fieldKind,
                String fieldNominalDescriptor,
                ExprMeta meta) {
            return thisField(
                    receiver,
                    receiverText,
                    classId,
                    externalClassJvmName,
                    memberIndex,
                    memberName,
                    operator,
                    value,
                    targetText,
                    valueText,
                    fieldKind,
                    fieldNominalDescriptor,
                    false,
                    meta);
        }

        public static FieldSet thisField(
                HirExpr receiver,
                int classId,
                int memberIndex,
                String memberName,
                String operator,
                HirExpr value,
                String targetText,
                String valueText,
                ExprMeta meta) {
            return thisField(
                    receiver,
                    null,
                    classId,
                    null,
                    memberIndex,
                    memberName,
                    operator,
                    value,
                    targetText,
                    valueText,
                    PrimitiveKind.NONE,
                    null,
                    false,
                    meta);
        }

        public static FieldSet javaField(
                HirExpr receiver,
                String receiverText,
                boolean pureStaticReceiver,
                LoweringTargets.JavaFieldTarget target,
                String operator,
                HirExpr value,
                String targetText,
                String valueText,
                ExprMeta meta) {
            return new FieldSet(
                    new HirFieldTarget.JavaField(
                            receiverText, pureStaticReceiver, target, targetText, valueText),
                    receiver,
                    operator,
                    value,
                    meta);
        }

        public static FieldSet dynamic(
                HirExpr receiver,
                String receiverText,
                String memberName,
                String operator,
                HirExpr value,
                String targetText,
                String valueText,
                ExprMeta meta) {
            return new FieldSet(
                    new HirFieldTarget.DynamicMember(
                            receiverText, memberName, false, -1, null, targetText, valueText),
                    receiver,
                    operator,
                    value,
                    meta);
        }
    }

    // ---------------------------------------------------------------- member selection

    /** Unified member/field read ({@link HirFieldTarget}) ({@code BIP091-D1}). */
    record FieldGet(HirFieldTarget target, HirExpr receiver, ExprMeta meta) implements HirExpr {
        public FieldGet withReceiver(HirExpr newReceiver) {
            return newReceiver == receiver ? this : new FieldGet(target, newReceiver, meta);
        }

        @Override
        public FieldGet withMeta(ExprMeta newMeta) {
            return newMeta == meta ? this : new FieldGet(target, receiver, newMeta);
        }

        public static FieldGet thisField(
                HirExpr receiver,
                String receiverText,
                int classId,
                String externalClassJvmName,
                int memberIndex,
                String memberName,
                PrimitiveKind fieldKind,
                boolean immutableField,
                boolean definitelyDefined,
                ExprMeta meta,
                String fieldNominalDescriptor,
                boolean nonNullField,
                org.babblelang.analysis.model.CoreCollectionSpec defaultCollectionKind) {
            return new FieldGet(
                    new HirFieldTarget.ThisField(
                            receiverText,
                            classId,
                            externalClassJvmName,
                            memberIndex,
                            memberName,
                            fieldKind,
                            fieldNominalDescriptor,
                            immutableField,
                            definitelyDefined,
                            null,
                            null,
                            nonNullField,
                            defaultCollectionKind),
                    receiver,
                    meta);
        }

        public static FieldGet thisField(
                HirExpr receiver,
                String receiverText,
                int classId,
                String externalClassJvmName,
                int memberIndex,
                String memberName,
                PrimitiveKind fieldKind,
                boolean immutableField,
                boolean definitelyDefined,
                ExprMeta meta,
                String fieldNominalDescriptor) {
            return thisField(
                    receiver,
                    receiverText,
                    classId,
                    externalClassJvmName,
                    memberIndex,
                    memberName,
                    fieldKind,
                    immutableField,
                    definitelyDefined,
                    meta,
                    fieldNominalDescriptor,
                    fieldKind != null && fieldKind.isPrimitive(),
                    null);
        }

        public static FieldGet thisField(
                HirExpr receiver,
                String receiverText,
                int classId,
                String externalClassJvmName,
                int memberIndex,
                String memberName,
                PrimitiveKind fieldKind,
                boolean immutableField,
                boolean definitelyDefined,
                ExprMeta meta) {
            return thisField(
                    receiver,
                    receiverText,
                    classId,
                    externalClassJvmName,
                    memberIndex,
                    memberName,
                    fieldKind,
                    immutableField,
                    definitelyDefined,
                    meta,
                    org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(fieldKind));
        }

        public static FieldGet javaField(
                HirExpr receiver,
                String receiverText,
                boolean pureStaticReceiver,
                LoweringTargets.JavaFieldTarget target,
                ExprMeta meta) {
            return new FieldGet(
                    new HirFieldTarget.JavaField(
                            receiverText, pureStaticReceiver, target, null, null),
                    receiver,
                    meta);
        }

        public static FieldGet moduleExport(
                HirExpr receiver, LoweringTargets.ModuleExportTarget target, ExprMeta meta) {
            return new FieldGet(new HirFieldTarget.ModuleExport(target), receiver, meta);
        }

        public static FieldGet dynamicSelect(
                HirExpr receiver,
                String receiverText,
                String memberName,
                boolean safe,
                int staticFieldSlotIndex,
                String interfaceTypeId,
                ExprMeta meta) {
            return new FieldGet(
                    new HirFieldTarget.DynamicMember(
                            receiverText,
                            memberName,
                            safe,
                            staticFieldSlotIndex,
                            interfaceTypeId,
                            null,
                            null),
                    receiver,
                    meta);
        }

        public static FieldGet dynamicSelect(
                HirExpr receiver,
                String receiverText,
                String memberName,
                boolean safe,
                int staticFieldSlotIndex,
                ExprMeta meta) {
            return dynamicSelect(
                    receiver, receiverText, memberName, safe, staticFieldSlotIndex, null, meta);
        }

        public static FieldGet dynamicSelect(
                HirExpr receiver,
                String receiverText,
                String memberName,
                boolean safe,
                ExprMeta meta) {
            return dynamicSelect(receiver, receiverText, memberName, safe, -1, null, meta);
        }
    }

    /**
     * Unified domain intrinsic operation ({@link HirIntrinsic}) ({@code BIP091-D1}).
     *
     * <p>Covers {@code ArrayCreate}, {@code ArrayOp}, {@code SliceOp}, {@code TensorOp}, {@code
     * EnumOp}, {@code Range}, and {@code IntParseFallback} with a single child layout ({@code
     * receiver} followed by {@code args} in left-to-right evaluation order).
     */
    record Intrinsic(HirIntrinsic op, HirExpr receiver, List<HirExpr> args, ExprMeta meta)
            implements HirExpr {
        public Intrinsic {
            args = args == null ? List.of() : List.copyOf(args);
        }

        @Override
        public Intrinsic withMeta(ExprMeta newMeta) {
            return newMeta == meta ? this : new Intrinsic(op, receiver, args, newMeta);
        }

        public Intrinsic withOp(HirIntrinsic newOp) {
            return newOp == op ? this : new Intrinsic(newOp, receiver, args, meta);
        }

        public Intrinsic withReceiver(HirExpr newReceiver) {
            return newReceiver == receiver ? this : new Intrinsic(op, newReceiver, args, meta);
        }

        public Intrinsic withArgs(List<HirExpr> newArgs) {
            return newArgs == args ? this : new Intrinsic(op, receiver, newArgs, meta);
        }

        public Intrinsic withReceiverAndArgs(HirExpr newReceiver, List<HirExpr> newArgs) {
            return (newReceiver == receiver && newArgs == args)
                    ? this
                    : new Intrinsic(op, newReceiver, newArgs, meta);
        }

        public static Intrinsic intParseFallback(String text, ExprMeta meta) {
            return new Intrinsic(new HirIntrinsic.IntParseFallback(text), null, List.of(), meta);
        }

        public static Intrinsic arrayCreate(
                LoweringTargets.ArrayCreationKind kind,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                String componentInternalName,
                boolean componentIsJavaInterface,
                Class<?> componentClass,
                List<HirExpr> args,
                boolean linearStackEligible,
                ExprMeta meta) {
            return new Intrinsic(
                    new HirIntrinsic.ArrayCreate(
                            kind,
                            elemKind,
                            elementType,
                            componentInternalName,
                            componentIsJavaInterface,
                            componentClass,
                            linearStackEligible),
                    null,
                    args,
                    meta);
        }

        public static Intrinsic arrayCreate(
                LoweringTargets.ArrayCreationKind kind,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                String componentInternalName,
                boolean componentIsJavaInterface,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            return arrayCreate(
                    kind,
                    elemKind,
                    elementType,
                    componentInternalName,
                    componentIsJavaInterface,
                    componentClass,
                    args,
                    false,
                    meta);
        }

        public static Intrinsic arrayCreate(
                LoweringTargets.ArrayCreationKind kind,
                PrimitiveKind elemKind,
                String componentInternalName,
                boolean componentIsJavaInterface,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            return arrayCreate(
                    kind,
                    elemKind,
                    HirArrayElementType.from(elemKind, null, false, 0, componentClass),
                    componentInternalName,
                    componentIsJavaInterface,
                    componentClass,
                    args,
                    false,
                    meta);
        }

        public static Intrinsic arrayOp(
                LoweringTargets.ArrayOpKind kind,
                HirExpr receiver,
                String receiverText,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                Class<?> arrayClass,
                Class<?> componentClass,
                List<HirExpr> args,
                boolean inBounds,
                ExprMeta meta) {
            return new Intrinsic(
                    new HirIntrinsic.ArrayOp(
                            kind,
                            receiverText,
                            elemKind,
                            elementType,
                            arrayClass,
                            componentClass,
                            inBounds),
                    receiver,
                    args,
                    meta);
        }

        public static Intrinsic arrayOp(
                LoweringTargets.ArrayOpKind kind,
                HirExpr receiver,
                String receiverText,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                Class<?> arrayClass,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            return arrayOp(
                    kind,
                    receiver,
                    receiverText,
                    elemKind,
                    elementType,
                    arrayClass,
                    componentClass,
                    args,
                    false,
                    meta);
        }

        public static Intrinsic arrayOp(
                LoweringTargets.ArrayOpKind kind,
                HirExpr receiver,
                String receiverText,
                PrimitiveKind elemKind,
                Class<?> arrayClass,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            return arrayOp(
                    kind,
                    receiver,
                    receiverText,
                    elemKind,
                    HirArrayElementType.from(elemKind, null, false, 0, componentClass),
                    arrayClass,
                    componentClass,
                    args,
                    false,
                    meta);
        }

        public static Intrinsic sliceOp(
                LoweringTargets.SliceOpKind kind,
                HirExpr receiver,
                String receiverText,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                Class<?> arrayClass,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            return new Intrinsic(
                    new HirIntrinsic.SliceOp(
                            kind, receiverText, elemKind, elementType, arrayClass, componentClass),
                    receiver,
                    args,
                    meta);
        }

        public static Intrinsic tensorOp(
                org.babblelang.analysis.model.TensorCallPlan plan,
                HirExpr target,
                List<HirExpr> dims,
                List<HirExpr> callArgs,
                boolean reuseFirstUnique,
                ExprMeta meta) {
            int dimCount = dims == null ? 0 : dims.size();
            return new Intrinsic(
                    new HirIntrinsic.TensorOp(plan, dimCount, reuseFirstUnique),
                    target,
                    HirIntrinsic.TensorOp.packArgs(dims, callArgs),
                    meta);
        }

        public static Intrinsic ndSeqOp(
                org.babblelang.analysis.model.SeqCallPlan plan,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                LoweringTargets.ArrayCreationTarget creationTarget,
                HirExpr receiver,
                List<HirExpr> dims,
                List<HirExpr> callArgs,
                boolean uniqueSource,
                ExprMeta meta) {
            int dimCount = dims == null ? 0 : dims.size();
            return new Intrinsic(
                    new HirIntrinsic.NdSeqOp(
                            plan, elemKind, elementType, creationTarget, dimCount, uniqueSource),
                    receiver,
                    HirIntrinsic.TensorOp.packArgs(dims, callArgs),
                    meta);
        }

        public static Intrinsic autogradOp(
                org.babblelang.analysis.model.AutogradPlan plan,
                HirExpr receiver,
                List<HirExpr> args,
                ExprMeta meta) {
            return new Intrinsic(new HirIntrinsic.AutogradOp(plan), receiver, args, meta);
        }

        public static Intrinsic enumOp(
                EnumOpKind op,
                HirExpr receiver,
                HirExpr arg,
                String typeId,
                String enumName,
                PrimitiveKind valueKind,
                String valueJvmDesc,
                boolean nothrowOp,
                ExprMeta meta) {
            return new Intrinsic(
                    new HirIntrinsic.EnumOp(
                            op, typeId, enumName, valueKind, valueJvmDesc, nothrowOp),
                    receiver,
                    arg == null ? List.of() : List.of(arg),
                    meta);
        }

        public static Intrinsic range(
                HirExpr start,
                HirExpr end,
                boolean inclusive,
                PrimitiveKind elemKind,
                boolean stringElement,
                String enumTypeId,
                ExprMeta meta) {
            return new Intrinsic(
                    new HirIntrinsic.Range(inclusive, elemKind, stringElement, enumTypeId),
                    null,
                    List.of(start, end),
                    meta);
        }

        public static Intrinsic range(
                HirExpr start,
                HirExpr end,
                boolean inclusive,
                PrimitiveKind elemKind,
                boolean stringElement,
                ExprMeta meta) {
            return range(start, end, inclusive, elemKind, stringElement, null, meta);
        }

        public static Intrinsic flagSetOp(
                HirIntrinsic.FlagSetIntrinsicKind kind,
                HirFlagSetMeta flagSet,
                HirExpr receiver,
                List<HirExpr> args,
                ExprMeta meta) {
            return new Intrinsic(new HirIntrinsic.FlagSetOp(kind, flagSet), receiver, args, meta);
        }
    }

    // ---------------------------------------------------------------- operators

    record Unary(UnaryOp op, HirExpr operand, String operandText, ExprMeta meta)
            implements HirExpr {}

    record Binary(
            BinaryOp op,
            HirExpr left,
            HirExpr right,
            String leftText,
            String rightText,
            ExprMeta meta)
            implements HirExpr {}

    record Logic(LogicOp op, HirExpr left, HirExpr right, boolean rightNarrowed, ExprMeta meta)
            implements HirExpr {
        public Logic(LogicOp op, HirExpr left, HirExpr right, ExprMeta meta) {
            this(op, left, right, false, meta);
        }
    }

    // ---------------------------------------------------------------- type operations

    record Is(
            HirExpr left,
            String builtin,
            LoweringTargets.IsTarget target,
            List<LoweringTargets.IsTarget> intersectionTargets,
            String descriptor,
            ExprMeta meta)
            implements HirExpr {
        public Is {
            intersectionTargets =
                    intersectionTargets == null ? List.of() : List.copyOf(intersectionTargets);
        }
    }

    record As(
            HirExpr left,
            LoweringTargets.IsTarget target,
            LoweringTargets.JavaSamTarget samTarget,
            String targetDescriptor,
            ExprMeta meta)
            implements HirExpr {}

    /** Runtime single-operand coercion or adapter ({@link CoerceOp}) ({@code BIP091-D1}). */
    record Coerce(CoerceOp op, HirExpr operand, ExprMeta meta) implements HirExpr {
        public Coerce withOperand(HirExpr newOperand) {
            return newOperand == operand ? this : new Coerce(op, newOperand, meta);
        }

        @Override
        public Coerce withMeta(ExprMeta newMeta) {
            return newMeta == meta ? this : new Coerce(op, operand, newMeta);
        }

        public boolean isDroppableStmtCoerce() {
            return switch (op) {
                case CoerceOp.Convert c -> !c.isChecked() && c.targetKind() == PrimitiveKind.NONE;
                case CoerceOp.ProvenConvert ignored -> true;
                case CoerceOp.BoxFlagSet ignored -> true;
                case CoerceOp.UnboxFlagSet ignored -> false;
                case CoerceOp.Widen ignored -> operand.meta().kind().isPrimitive();
                case CoerceOp.NonNull ignored -> false;
                case CoerceOp.SpreadAdapt ignored -> false;
                case CoerceOp.JavaSamAdapt ignored -> false;
            };
        }

        public static Coerce convert(
                HirExpr operand, PrimitiveKind targetKind, String checkedArgText, ExprMeta meta) {
            return new Coerce(new CoerceOp.Convert(targetKind, checkedArgText), operand, meta);
        }

        public static Coerce convert(HirExpr operand, PrimitiveKind targetKind, ExprMeta meta) {
            return new Coerce(new CoerceOp.Convert(targetKind, null), operand, meta);
        }

        public static Coerce provenConvert(
                HirExpr operand, PrimitiveKind targetKind, ExprMeta meta) {
            return new Coerce(new CoerceOp.ProvenConvert(targetKind), operand, meta);
        }

        public static Coerce widen(HirExpr operand, int wideningRank, ExprMeta meta) {
            return new Coerce(new CoerceOp.Widen(wideningRank), operand, meta);
        }

        public static Coerce nonNull(HirExpr operand, String expectedType, ExprMeta meta) {
            return new Coerce(new CoerceOp.NonNull(expectedType), operand, meta);
        }

        public static Coerce spreadAdapt(
                HirExpr operand, LoweringTargets.SpreadAdapt adapt, ExprMeta meta) {
            return new Coerce(new CoerceOp.SpreadAdapt(adapt), operand, meta);
        }

        public static Coerce javaSamAdapt(
                HirExpr operand, LoweringTargets.JavaSamTarget target, ExprMeta meta) {
            return new Coerce(new CoerceOp.JavaSamAdapt(target), operand, meta);
        }

        public static Coerce boxFlagSet(HirExpr operand, HirFlagSetMeta flagSet, ExprMeta meta) {
            return new Coerce(new CoerceOp.BoxFlagSet(flagSet), operand, meta);
        }

        public static Coerce unboxFlagSet(HirExpr operand, HirFlagSetMeta flagSet, ExprMeta meta) {
            return new Coerce(new CoerceOp.UnboxFlagSet(flagSet), operand, meta);
        }
    }

    /**
     * Compile-time-only zero-cost annotation wrapper ({@link AnnotationOp}) ({@code BIP091-D1}).
     */
    record Annotation(AnnotationOp op, HirExpr operand, ExprMeta meta) implements HirExpr {
        public Annotation withOperand(HirExpr newOperand) {
            return newOperand == operand ? this : new Annotation(op, newOperand, meta);
        }

        @Override
        public Annotation withMeta(ExprMeta newMeta) {
            return newMeta == meta ? this : new Annotation(op, operand, newMeta);
        }

        public static Annotation narrow(
                HirExpr operand,
                NarrowKind narrowKind,
                int guardId,
                String targetDesc,
                ExprMeta meta) {
            return new Annotation(
                    new AnnotationOp.Narrow(narrowKind, guardId, targetDesc), operand, meta);
        }

        public static Annotation move(HirVar var, HirExpr operand, ExprMeta meta) {
            return new Annotation(new AnnotationOp.Move(var), operand, meta);
        }

        public static Annotation freeze(HirExpr operand, ExprMeta meta) {
            return new Annotation(AnnotationOp.Freeze.INSTANCE, operand, meta);
        }

        public static Annotation typeApply(HirExpr operand, ExprMeta meta) {
            return new Annotation(AnnotationOp.TypeApply.INSTANCE, operand, meta);
        }
    }

    // ---------------------------------------------------------------- control flow

    record Block(
            List<HirExpr> statements,
            boolean opensNamespaceScope,
            String[] declaredNames,
            List<HirVar> declaredVars,
            int innerWideningRank,
            ExprMeta meta)
            implements HirExpr {
        public Block {
            statements = List.copyOf(statements);
            declaredNames = declaredNames != null ? declaredNames.clone() : new String[0];
            declaredVars = List.copyOf(declaredVars);
        }

        public boolean isTransparentSingleExpr() {
            return statements.size() == 1
                    && !opensNamespaceScope
                    && declaredVars.isEmpty()
                    && innerWideningRank < 0
                    && meta.wideningRank() < 0;
        }
    }

    record If(HirExpr cond, HirExpr thenBranch, HirExpr elseBranch, ExprMeta meta)
            implements HirExpr {}

    record MatchArm(
            HirPattern pattern,
            List<HirVar> boundVars,
            HirExpr guard,
            HirExpr body,
            int bodyWideningRank,
            int line) {
        public MatchArm {
            boundVars = List.copyOf(boundVars);
        }
    }

    record MatchElse(HirVar var, HirExpr body, int bodyWideningRank, int line) {}

    record Match(
            HirExpr scrutinee,
            HirVar scrutineeVar,
            List<MatchArm> arms,
            MatchElse elseArm,
            boolean exhaustive,
            ExprMeta meta)
            implements HirExpr {
        public Match {
            arms = List.copyOf(arms);
        }
    }

    record While(HirExpr cond, HirExpr body, ExprMeta meta) implements HirExpr {}

    record CountedRangeLoop(
            HirExpr start,
            HirExpr end,
            HirExpr step,
            boolean inclusive,
            boolean descending,
            PrimitiveKind elemKind) {
        public CountedRangeLoop {
            elemKind = elemKind != null ? elemKind : PrimitiveKind.INT;
        }
    }

    record For(
            HirExpr iterable,
            LoweringTargets.ForLoopTarget target,
            HirVar loopVar,
            List<HirVar> bodyDeclaredVars,
            List<HirExpr> body,
            int bodyWideningRank,
            LoweringTargets.JavaSamTarget elemSamTarget,
            CountedRangeLoop countedRange,
            ExprMeta meta)
            implements HirExpr {
        public For {
            bodyDeclaredVars = List.copyOf(bodyDeclaredVars);
            body = List.copyOf(body);
        }

        public For(
                HirExpr iterable,
                LoweringTargets.ForLoopTarget target,
                HirVar loopVar,
                List<HirVar> bodyDeclaredVars,
                List<HirExpr> body,
                int bodyWideningRank,
                LoweringTargets.JavaSamTarget elemSamTarget,
                ExprMeta meta) {
            this(
                    iterable,
                    target,
                    loopVar,
                    bodyDeclaredVars,
                    body,
                    bodyWideningRank,
                    elemSamTarget,
                    null,
                    meta);
        }
    }

    record HirCatch(
            HirVar var,
            LoweringTargets.CatchTarget target,
            List<HirExpr> body,
            List<HirVar> declaredVars,
            boolean opensNamespaceScope,
            String[] declaredNames,
            int wideningRank,
            int line) {
        public HirCatch {
            body = List.copyOf(body);
            declaredVars = List.copyOf(declaredVars);
            declaredNames = declaredNames != null ? declaredNames.clone() : new String[0];
        }
    }

    record Try(
            List<HirExpr> tryBody,
            List<HirVar> tryDeclaredVars,
            boolean tryOpensNamespaceScope,
            String[] tryDeclaredNames,
            int tryWideningRank,
            List<HirCatch> catches,
            List<HirExpr> finallyBody,
            List<HirVar> finallyDeclaredVars,
            boolean finallyOpensNamespaceScope,
            String[] finallyDeclaredNames,
            boolean finallyNothrow,
            boolean hasFinally,
            ExprMeta meta)
            implements HirExpr {
        public Try {
            tryBody = List.copyOf(tryBody);
            tryDeclaredVars = List.copyOf(tryDeclaredVars);
            tryDeclaredNames = tryDeclaredNames != null ? tryDeclaredNames.clone() : new String[0];
            catches = List.copyOf(catches);
            finallyBody = List.copyOf(finallyBody);
            finallyDeclaredVars = List.copyOf(finallyDeclaredVars);
            finallyDeclaredNames =
                    finallyDeclaredNames != null ? finallyDeclaredNames.clone() : new String[0];
        }
    }

    /** One concurrent branch of a {@link Parallel} fork-join expression ({@code BIP043-I4}). */
    record ParallelBranch(String name, HirVar target, HirExpr value) {}

    /** Structured fork-join {@code parallel (...) [then (...)]} expression ({@code BIP043-I4}). */
    record Parallel(
            List<ParallelBranch> branches,
            List<HirExpr> joinBody,
            List<HirVar> joinDeclaredVars,
            boolean joinOpensNamespaceScope,
            String[] joinDeclaredNames,
            boolean hasJoin,
            ExprMeta meta)
            implements HirExpr {
        public Parallel {
            branches = List.copyOf(branches);
            joinBody = List.copyOf(joinBody);
            joinDeclaredVars = List.copyOf(joinDeclaredVars);
            joinDeclaredNames =
                    joinDeclaredNames != null ? joinDeclaredNames.clone() : new String[0];
        }
    }

    record Break(HirExpr value, ExprMeta meta) implements HirExpr {}

    record Continue(ExprMeta meta) implements HirExpr {}

    record Return(HirExpr value, ExprMeta meta) implements HirExpr {}

    record Throw(HirExpr value, boolean isJavaThrowable, ExprMeta meta) implements HirExpr {}

    // ---------------------------------------------------------------- calls

    /**
     * Unified eager call expression ({@code BIP091-D1}).
     *
     * <p>All 13 eager call forms carry their target-specific payload in {@link HirCallTarget},
     * optional {@code receiver} (or callee expression), unified {@code List<HirCallArg> args}, and
     * {@link ExprMeta}. {@link SelfTailCall} stays distinct as a control-flow jump.
     */
    record Call(HirCallTarget target, HirExpr receiver, List<HirCallArg> args, ExprMeta meta)
            implements HirExpr {
        public Call {
            args = List.copyOf(args);
        }

        /** Zero-allocation {@link List} view of argument expressions ({@link HirCallArg#value}). */
        public List<HirExpr> argExprs() {
            return HirCallArg.argValues(args);
        }

        public HirExpr argExpr(int index) {
            return args.get(index).value();
        }

        @Override
        public Call withMeta(ExprMeta newMeta) {
            return newMeta == meta ? this : new Call(target, receiver, args, newMeta);
        }

        public Call withTarget(HirCallTarget newTarget) {
            return newTarget == target ? this : new Call(newTarget, receiver, args, meta);
        }

        public Call withReceiver(HirExpr newReceiver) {
            return newReceiver == receiver ? this : new Call(target, newReceiver, args, meta);
        }

        public Call withArgs(List<HirCallArg> newArgs) {
            return newArgs == args ? this : new Call(target, receiver, newArgs, meta);
        }

        public Call withArgExprs(List<HirExpr> newArgExprs) {
            return new Call(target, receiver, HirCallArg.positionalList(newArgExprs), meta);
        }

        public Call withReceiverAndArgs(HirExpr newReceiver, List<HirCallArg> newArgs) {
            return (newReceiver == receiver && newArgs == args)
                    ? this
                    : new Call(target, newReceiver, newArgs, meta);
        }

        public Call withReceiverAndArgExprs(HirExpr newReceiver, List<HirExpr> newArgExprs) {
            return new Call(target, newReceiver, HirCallArg.positionalList(newArgExprs), meta);
        }

        public static Call coreCollection(
                String collectionKind, List<HirCallArg> args, ExprMeta meta) {
            return new Call(new HirCallTarget.CoreCollection(collectionKind), null, args, meta);
        }

        public static Call superCall(
                HirVar thisVar,
                int ownerClassId,
                String memberName,
                LoweringTargets.SuperTargetInfo targetInfo,
                HirTypeRef superTypeRef,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                CallSite callSite,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.Super(
                            thisVar,
                            ownerClassId,
                            memberName,
                            targetInfo,
                            superTypeRef,
                            binding,
                            callSite),
                    null,
                    args,
                    meta);
        }

        public static Call selfRecurse(
                int functionId,
                List<HirExpr> args,
                LoweringTargets.ArgumentBinding binding,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.SelfRecurse(functionId, binding),
                    null,
                    HirCallArg.positionalList(args),
                    meta);
        }

        public static Call directBabble(
                HirExpr callee,
                int targetFunctionId,
                LoweringTargets.ExportedFunctionTarget externalTarget,
                List<HirExpr> args,
                LoweringTargets.ArgumentBinding binding,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.DirectBabble(targetFunctionId, externalTarget, binding),
                    callee,
                    HirCallArg.positionalList(args),
                    meta);
        }

        public static Call directBabble(
                HirExpr callee,
                int targetFunctionId,
                List<HirExpr> args,
                LoweringTargets.ArgumentBinding binding,
                ExprMeta meta) {
            return directBabble(callee, targetFunctionId, null, args, binding, meta);
        }

        public static Call directStaticMethod(
                HirExpr receiver,
                String memberName,
                int overloadAltIndex,
                int targetFunctionId,
                LoweringTargets.ExportedFunctionTarget externalTarget,
                List<HirExpr> args,
                LoweringTargets.ArgumentBinding binding,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.DirectStaticMethod(
                            memberName,
                            overloadAltIndex,
                            targetFunctionId,
                            externalTarget,
                            binding),
                    receiver,
                    HirCallArg.positionalList(args),
                    meta);
        }

        public static Call directThisMethod(
                HirExpr receiver,
                String receiverText,
                int classId,
                String externalClassJvmName,
                String classTypeId,
                String memberName,
                int overloadAltIndex,
                int targetFunctionId,
                LoweringTargets.FunctionSignature externalSignature,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                CallSite callSite,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.DirectThisMethod(
                            receiverText,
                            classId,
                            externalClassJvmName,
                            classTypeId,
                            memberName,
                            overloadAltIndex,
                            targetFunctionId,
                            externalSignature,
                            binding,
                            callSite),
                    receiver,
                    args,
                    meta);
        }

        public static Call directThisMethod(
                HirExpr receiver,
                String receiverText,
                int classId,
                String memberName,
                int overloadAltIndex,
                int targetFunctionId,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                CallSite callSite,
                ExprMeta meta) {
            return directThisMethod(
                    receiver,
                    receiverText,
                    classId,
                    null,
                    null,
                    memberName,
                    overloadAltIndex,
                    targetFunctionId,
                    null,
                    args,
                    binding,
                    callSite,
                    meta);
        }

        public static Call directThisMethod(
                HirExpr receiver,
                int classId,
                String memberName,
                int targetFunctionId,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                CallSite callSite,
                ExprMeta meta) {
            return directThisMethod(
                    receiver,
                    null,
                    classId,
                    null,
                    null,
                    memberName,
                    -1,
                    targetFunctionId,
                    null,
                    args,
                    binding,
                    callSite,
                    meta);
        }

        public static Call interfaceCall(
                HirExpr receiver,
                String receiverText,
                int selectorLine,
                String interfaceTypeId,
                String memberName,
                LoweringTargets.FunctionSignature signature,
                List<HirExpr> args,
                LoweringTargets.ArgumentBinding binding,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.Interface(
                            receiverText,
                            selectorLine,
                            interfaceTypeId,
                            memberName,
                            signature,
                            binding),
                    receiver,
                    HirCallArg.positionalList(args),
                    meta);
        }

        public static Call javaConstructor(
                HirExpr callee,
                String calleeText,
                boolean pureStaticCallee,
                LoweringTargets.JavaConstructorTarget target,
                List<HirExpr> args,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.JavaConstructor(calleeText, pureStaticCallee, target),
                    callee,
                    HirCallArg.positionalList(args),
                    meta);
        }

        public static Call javaMethod(
                HirExpr receiver,
                String receiverText,
                int selectorLine,
                boolean pureStaticReceiver,
                LoweringTargets.JavaCallTarget target,
                List<HirExpr> args,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.JavaMethod(
                            receiverText, selectorLine, pureStaticReceiver, target),
                    receiver,
                    HirCallArg.positionalList(args),
                    meta);
        }

        public static Call coreMethod(
                HirExpr receiver,
                String receiverText,
                int selectorLine,
                String coreKind,
                String memberName,
                List<HirExpr> args,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.CoreMethod(receiverText, selectorLine, coreKind, memberName),
                    receiver,
                    HirCallArg.positionalList(args),
                    meta);
        }

        public static Call safe(
                HirExpr receiver,
                String receiverText,
                String memberName,
                int selectorLine,
                String selectorCheckedType,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                LoweringTargets.FunctionSignature babbleSig,
                CallSite callSite,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.Safe(
                            receiverText,
                            memberName,
                            selectorLine,
                            selectorCheckedType,
                            binding,
                            babbleSig,
                            callSite),
                    receiver,
                    args,
                    meta);
        }

        public static Call dynamic(
                HirExpr callee,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                LoweringTargets.FunctionSignature babbleSig,
                CallSite callSite,
                int constructorIndex,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.Dynamic(binding, babbleSig, callSite, constructorIndex),
                    callee,
                    args,
                    meta);
        }

        public static Call dynamic(
                HirExpr callee,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                LoweringTargets.FunctionSignature babbleSig,
                CallSite callSite,
                ExprMeta meta) {
            return dynamic(callee, args, binding, babbleSig, callSite, -1, meta);
        }

        public static Call overloadDispatch(
                HirExpr callee,
                String calleeText,
                CallSite callSite,
                List<HirExpr> args,
                List<OverloadBranch> branches,
                ExprMeta meta) {
            return new Call(
                    new HirCallTarget.OverloadDispatch(calleeText, callSite, branches),
                    callee,
                    HirCallArg.positionalList(args),
                    meta);
        }
    }

    /**
     * A self tail call (BIP024): a call of function {@code functionId} to itself whose value is the
     * function's result, run as a jump back to the start of the function with new arguments. It
     * only ever appears in the body of that function.
     */
    record SelfTailCall(
            int functionId,
            List<HirCallArg> args,
            LoweringTargets.ArgumentBinding binding,
            ExprMeta meta)
            implements HirExpr {
        public SelfTailCall {
            args = List.copyOf(args);
        }
    }

    // ---------------------------------------------------------------- overload sets (BIP021-I5)

    record MakeOverloadSet(
            List<HirExpr> operands, List<LoweringTargets.OverloadAltMetaInfo> metas, ExprMeta meta)
            implements HirExpr {
        public MakeOverloadSet {
            operands = List.copyOf(operands);
            metas = List.copyOf(metas);
        }
    }

    record OverloadSelect(
            HirExpr set, int index, String signatureKey, boolean exactSet, ExprMeta meta)
            implements HirExpr {}

    record OverloadBranch(
            List<LoweringTargets.OverloadSplitCheck> checks,
            int directFunctionId,
            int altIndex,
            String signatureKey,
            boolean exactSet,
            LoweringTargets.FunctionSignature signature,
            LoweringTargets.ArgumentBinding binding,
            PrimitiveKind resultKind) {
        public OverloadBranch {
            checks = List.copyOf(checks);
        }
    }

    // ---------------------------------------------------------------- value constructors

    record FunctionRef(int functionId, ExprMeta meta) implements HirExpr {}

    /**
     * A class, record or object expression. {@code typeRefVars} are the local variables its {@code
     * implements} clause reads when it is evaluated (the root of each type reference), which
     * liveness and dead-code elimination count as uses (BIP032 round 19).
     */
    record ClassExpr(int classId, List<HirVar> typeRefVars, ExprMeta meta) implements HirExpr {
        public ClassExpr {
            typeRefVars = List.copyOf(typeRefVars);
        }

        public ClassExpr(int classId, ExprMeta meta) {
            this(classId, List.of(), meta);
        }
    }

    /** An interface expression, with the local variables its extended type references read. */
    record InterfaceExpr(int interfaceId, List<HirVar> typeRefVars, ExprMeta meta)
            implements HirExpr {
        public InterfaceExpr {
            typeRefVars = List.copyOf(typeRefVars);
        }

        public InterfaceExpr(int interfaceId, ExprMeta meta) {
            this(interfaceId, List.of(), meta);
        }
    }

    /**
     * Direct reference to a Babble {@code enum} constant (or resolved alias) ({@code BIP056-D11}).
     */
    record EnumConstRef(
            HirExpr receiver,
            int classId,
            String externalEnumJvmName,
            String typeId,
            String enumName,
            String constantName,
            int ordinal,
            ExprMeta meta)
            implements HirExpr {
        public EnumConstRef(
                HirExpr receiver,
                int classId,
                String typeId,
                String enumName,
                String constantName,
                int ordinal,
                ExprMeta meta) {
            this(receiver, classId, null, typeId, enumName, constantName, ordinal, meta);
        }
    }

    /** Built-in target-neutral Babble {@code enum} operations ({@code BIP056-D5}, {@code D11}). */
    enum EnumOpKind {
        NAME,
        ORDINAL,
        VALUE,
        VALUES,
        VALUE_OF,
        FROM_VALUE,
        COMPARE_TO
    }

    // ---------------------------------------------------------------- record & ownership ops
    // (BIP014-I4)

    /**
     * Direct fast constructor call for a capture-free compiled {@code record} or {@code class}
     * ({@code BIP014-I4}, {@code BIP065-I3}).
     */
    record DirectNew(
            int classId,
            String classTypeId,
            String classJvmName,
            int ctorIndex,
            boolean plainRecord,
            HirExpr classRef,
            boolean classRefIsInstance,
            PrimitiveKind[] paramKinds,
            int optionalParamBits,
            List<HirExpr> args,
            LoweringTargets.ArgumentBinding binding,
            ExprMeta meta,
            String[] paramNominalDescriptors,
            boolean valueType,
            boolean directJvmInit,
            boolean singletonBabbleClass)
            implements HirExpr {
        public DirectNew {
            paramKinds = paramKinds != null ? paramKinds.clone() : new PrimitiveKind[0];
            args = List.copyOf(args);
            paramNominalDescriptors =
                    paramNominalDescriptors != null
                            ? paramNominalDescriptors.clone()
                            : org.babblelang.analysis.model.NominalRefTypes.defaultRefDescs(
                                    paramKinds);
        }

        public DirectNew(
                int classId,
                String classTypeId,
                String classJvmName,
                int ctorIndex,
                boolean plainRecord,
                HirExpr classRef,
                boolean classRefIsInstance,
                PrimitiveKind[] paramKinds,
                int optionalParamBits,
                List<HirExpr> args,
                LoweringTargets.ArgumentBinding binding,
                ExprMeta meta,
                String[] paramNominalDescriptors) {
            this(
                    classId,
                    classTypeId,
                    classJvmName,
                    ctorIndex,
                    plainRecord,
                    classRef,
                    classRefIsInstance,
                    paramKinds,
                    optionalParamBits,
                    args,
                    binding,
                    meta,
                    paramNominalDescriptors,
                    true,
                    false,
                    false);
        }

        public DirectNew(
                int classId,
                String classTypeId,
                String classJvmName,
                int ctorIndex,
                boolean plainRecord,
                HirExpr classRef,
                boolean classRefIsInstance,
                PrimitiveKind[] paramKinds,
                int optionalParamBits,
                List<HirExpr> args,
                LoweringTargets.ArgumentBinding binding,
                ExprMeta meta) {
            this(
                    classId,
                    classTypeId,
                    classJvmName,
                    ctorIndex,
                    plainRecord,
                    classRef,
                    classRefIsInstance,
                    paramKinds,
                    optionalParamBits,
                    args,
                    binding,
                    meta,
                    org.babblelang.analysis.model.NominalRefTypes.defaultRefDescs(paramKinds),
                    true,
                    false,
                    false);
        }

        public DirectNew withRefAndArgs(HirExpr newClassRef, List<HirExpr> newArgs) {
            return new DirectNew(
                    classId,
                    classTypeId,
                    classJvmName,
                    ctorIndex,
                    plainRecord,
                    newClassRef,
                    classRefIsInstance,
                    paramKinds,
                    optionalParamBits,
                    newArgs,
                    binding,
                    meta,
                    paramNominalDescriptors,
                    valueType,
                    directJvmInit,
                    singletonBabbleClass);
        }

        @Override
        public DirectNew withMeta(ExprMeta newMeta) {
            return new DirectNew(
                    classId,
                    classTypeId,
                    classJvmName,
                    ctorIndex,
                    plainRecord,
                    classRef,
                    classRefIsInstance,
                    paramKinds,
                    optionalParamBits,
                    args,
                    binding,
                    newMeta,
                    paramNominalDescriptors,
                    valueType,
                    directJvmInit,
                    singletonBabbleClass);
        }

        public String paramNominalDescriptor(int index) {
            if (paramNominalDescriptors != null
                    && index >= 0
                    && index < paramNominalDescriptors.length
                    && paramNominalDescriptors[index] != null) {
                return paramNominalDescriptors[index];
            }
            return index >= 0 && index < paramKinds.length
                    ? org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(paramKinds[index])
                    : org.babblelang.analysis.model.NominalRefTypes.OBJECT_DESC;
        }

        public boolean hasOptionalMask() {
            return optionalParamBits != 0;
        }
    }

    /**
     * Functional-but-in-place ({@code O10}) update of a uniquely owned {@code record} instance
     * ({@code BIP014-I4}).
     */
    record RecordReuse(
            HirExpr target,
            int classId,
            String classTypeId,
            String classJvmName,
            PrimitiveKind[] paramKinds,
            List<HirExpr> args,
            ExprMeta meta)
            implements HirExpr {
        public RecordReuse {
            paramKinds = paramKinds != null ? paramKinds.clone() : new PrimitiveKind[0];
            args = List.copyOf(args);
        }
    }

    // ---------------------------------------------------------------- guard anchors (BIP039-D3)

    /**
     * Kind of runtime invariant established by an enclosing guard ({@code BIP039-D3}, {@code
     * BIP047-D6}).
     */
    enum NarrowKind {
        NON_NULL,
        IS_TYPE,
        BOUNDS
    }

    /**
     * One elementwise instruction inside a fused tensor kernel ({@code BIP033-I5}, {@code
     * BIP090-I2}). Supports unary ({@code isUnary == true}), binary ({@code thirdRef < 0}), and
     * ternary ({@code thirdRef >= 0}, e.g. {@code CLAMP}) operations.
     */
    record FusedTensorStep(String op, int leftRef, int rightRef, int thirdRef, boolean isUnary) {
        public FusedTensorStep(String op, int leftRef, int rightRef, boolean isUnary) {
            this(op, leftRef, rightRef, -1, isUnary);
        }

        public boolean isTernary() {
            return thirdRef >= 0;
        }
    }

    /**
     * Fused chain of elementwise tensor operations emitted by {@code TensorFusionPass} ({@code
     * BIP033-I5}), lowered to a single tight loop with zero intermediate allocations.
     */
    record TensorFusedKernel(
            String dtypeName,
            List<FusedTensorStep> steps,
            List<HirExpr> inputs,
            boolean reuseFirstUnique,
            ExprMeta meta)
            implements HirExpr {
        public TensorFusedKernel {
            steps = List.copyOf(steps);
            inputs = List.copyOf(inputs);
        }

        public TensorFusedKernel withReuse(boolean reuse) {
            return reuse == reuseFirstUnique
                    ? this
                    : new TensorFusedKernel(dtypeName, steps, inputs, reuse, meta);
        }
    }

    // ---------------------------------------------------------------- optimization barrier

    /**
     * {@code literally ( body )} ({@code BIP048-D8}): an optimization barrier. Every {@code
     * -O1}/{@code -O2} pass leaves {@code body} at its {@code -O0} HIR and treats the node as an
     * opaque, unremovable, unmovable value of {@code meta}'s type; analyses that must see what
     * {@code body} reads, writes or declares (liveness, slots, renaming, verification) still walk
     * it. It has no runtime representation: backends emit {@code body} in its place ({@code
     * BIP048-D9}).
     */
    record Literally(HirExpr body, ExprMeta meta) implements HirExpr {}
}
