package org.babblelang.ir.hir;

import java.util.List;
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
                HirExpr.IntParseFallback,
                HirExpr.CoreCollectionRef,
                HirExpr.CoreExceptionRef,
                HirExpr.VarRead,
                HirExpr.NameRead,
                HirExpr.ThisRef,
                HirExpr.RecurseRef,
                HirExpr.Def,
                HirExpr.VarAssign,
                HirExpr.NameAssign,
                HirExpr.ThisFieldInit,
                HirExpr.ThisFieldAssign,
                HirExpr.JavaFieldAssign,
                HirExpr.DynamicFieldAssign,
                HirExpr.ThisFieldGet,
                HirExpr.JavaFieldGet,
                HirExpr.ArrayCreate,
                HirExpr.ArrayOp,
                HirExpr.SliceOp,
                HirExpr.TensorOp,
                HirExpr.TensorFusedKernel,
                HirExpr.ModuleExportGet,
                HirExpr.DynamicSelect,
                HirExpr.Unary,
                HirExpr.Binary,
                HirExpr.Range,
                HirExpr.Logic,
                HirExpr.Is,
                HirExpr.As,
                HirExpr.NonNull,
                HirExpr.SpreadAdapt,
                HirExpr.JavaSamAdapt,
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
                HirExpr.CoreCollectionCall,
                HirExpr.SuperCall,
                HirExpr.SelfRecurseCall,
                HirExpr.SelfTailCall,
                HirExpr.DirectBabbleCall,
                HirExpr.DirectStaticMethodCall,
                HirExpr.DirectThisMethodCall,
                HirExpr.InterfaceCall,
                HirExpr.JavaConstructorCall,
                HirExpr.JavaMethodCall,
                HirExpr.CoreMethodCall,
                HirExpr.SafeCall,
                HirExpr.DynamicCall,
                HirExpr.MakeOverloadSet,
                HirExpr.OverloadSelect,
                HirExpr.OverloadDispatch,
                HirExpr.FunctionRef,
                HirExpr.ClassExpr,
                HirExpr.InterfaceExpr,
                HirExpr.EnumConstRef,
                HirExpr.EnumOp,
                HirExpr.TypeApply,
                HirExpr.DirectNew,
                HirExpr.RecordReuse,
                HirExpr.Move,
                HirExpr.Freeze,
                HirExpr.Narrow,
                HirExpr.Convert,
                HirExpr.ProvenConvert,
                HirExpr.Widen,
                HirExpr.Literally {

    ExprMeta meta();

    /**
     * Returns {@code true} when this node is a purely structural or compile-time-only wrapper that
     * emits zero JVM bytecode or WebAssembly instructions (non-empty non-scope {@link Block},
     * {@link Narrow}, {@link Move}, {@link Freeze}, {@link TypeApply}). Its child expressions still
     * contribute their own cost in flattened node counts.
     */
    default boolean isZeroCostWrapper() {
        return switch (this) {
            case Block b -> !b.opensNamespaceScope() && !b.statements().isEmpty();
            case Narrow n -> true;
            case Move m -> true;
            case Freeze f -> true;
            case TypeApply t -> true;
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
     * Out-of-range integer literal kept to throw the exact runtime {@code NumberFormatException}.
     */
    record IntParseFallback(String text, ExprMeta meta) implements HirExpr {}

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
     * One-time initialization of a declared field of {@code this} inside an {@code init} block
     * ({@code BIP040-D10}). Emitted as {@code PUTFIELD} inside JVM {@code <init>} (legal on {@code
     * ACC_FINAL} fields) or local staging in Wasm 3.0.
     */
    record ThisFieldInit(
            int classId, int memberIndex, String memberName, HirExpr value, ExprMeta meta)
            implements HirExpr {}

    record ThisFieldAssign(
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
            ExprMeta meta)
            implements HirExpr {
        public ThisFieldAssign {
            if (fieldKind == null) {
                fieldKind = PrimitiveKind.NONE;
            }
        }

        public ThisFieldAssign(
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
            this(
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

        public ThisFieldAssign(
                HirExpr receiver,
                int classId,
                int memberIndex,
                String memberName,
                String operator,
                HirExpr value,
                String targetText,
                String valueText,
                ExprMeta meta) {
            this(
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

        public ThisFieldAssign withReceiverAndValue(HirExpr newReceiver, HirExpr newValue) {
            return new ThisFieldAssign(
                    newReceiver,
                    receiverText,
                    classId,
                    externalClassJvmName,
                    memberIndex,
                    memberName,
                    operator,
                    newValue,
                    targetText,
                    valueText,
                    fieldKind,
                    fieldNominalDescriptor,
                    definitelyDefined,
                    meta);
        }

        public ThisFieldAssign withMeta(ExprMeta newMeta) {
            return new ThisFieldAssign(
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
                    definitelyDefined,
                    newMeta);
        }
    }

    record JavaFieldAssign(
            HirExpr receiver,
            String receiverText,
            boolean pureStaticReceiver,
            LoweringTargets.JavaFieldTarget target,
            String operator,
            HirExpr value,
            String targetText,
            String valueText,
            ExprMeta meta)
            implements HirExpr {}

    record DynamicFieldAssign(
            HirExpr receiver,
            String receiverText,
            String memberName,
            String operator,
            HirExpr value,
            String targetText,
            String valueText,
            ExprMeta meta)
            implements HirExpr {}

    // ---------------------------------------------------------------- member selection

    record ThisFieldGet(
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
            String fieldNominalDescriptor)
            implements HirExpr {
        public ThisFieldGet {
            fieldKind = fieldKind != null ? fieldKind : PrimitiveKind.NONE;
            fieldNominalDescriptor =
                    fieldNominalDescriptor != null
                            ? fieldNominalDescriptor
                            : org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(
                                    fieldKind);
        }

        public ThisFieldGet(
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
            this(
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
    }

    record JavaFieldGet(
            HirExpr receiver,
            String receiverText,
            boolean pureStaticReceiver,
            LoweringTargets.JavaFieldTarget target,
            ExprMeta meta)
            implements HirExpr {}

    record ArrayCreate(
            LoweringTargets.ArrayCreationKind kind,
            PrimitiveKind elemKind,
            HirArrayElementType elementType,
            String componentInternalName,
            boolean componentIsJavaInterface,
            Class<?> componentClass,
            List<HirExpr> args,
            boolean linearStackEligible,
            ExprMeta meta)
            implements HirExpr {
        public ArrayCreate {
            elementType =
                    elementType != null
                            ? elementType
                            : HirArrayElementType.from(elemKind, null, false, 0, componentClass);
            args = List.copyOf(args);
        }

        public ArrayCreate(
                LoweringTargets.ArrayCreationKind kind,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                String componentInternalName,
                boolean componentIsJavaInterface,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            this(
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

        public ArrayCreate(
                LoweringTargets.ArrayCreationKind kind,
                PrimitiveKind elemKind,
                String componentInternalName,
                boolean componentIsJavaInterface,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            this(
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
                    args,
                    eligible,
                    meta);
        }
    }

    record ArrayOp(
            LoweringTargets.ArrayOpKind kind,
            HirExpr receiver,
            String receiverText,
            PrimitiveKind elemKind,
            HirArrayElementType elementType,
            Class<?> arrayClass,
            Class<?> componentClass,
            List<HirExpr> args,
            boolean inBounds,
            ExprMeta meta)
            implements HirExpr {
        public ArrayOp {
            elementType =
                    elementType != null
                            ? elementType
                            : HirArrayElementType.from(elemKind, null, false, 0, componentClass);
            args = List.copyOf(args);
        }

        public ArrayOp(
                LoweringTargets.ArrayOpKind kind,
                HirExpr receiver,
                String receiverText,
                PrimitiveKind elemKind,
                HirArrayElementType elementType,
                Class<?> arrayClass,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            this(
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

        public ArrayOp(
                LoweringTargets.ArrayOpKind kind,
                HirExpr receiver,
                String receiverText,
                PrimitiveKind elemKind,
                Class<?> arrayClass,
                Class<?> componentClass,
                List<HirExpr> args,
                ExprMeta meta) {
            this(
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

        public ArrayOp withInBounds(boolean provenInBounds) {
            if (inBounds == provenInBounds) {
                return this;
            }
            return new ArrayOp(
                    kind,
                    receiver,
                    receiverText,
                    elemKind,
                    elementType,
                    arrayClass,
                    componentClass,
                    args,
                    provenInBounds,
                    meta);
        }
    }

    /** Zero-copy {@code slice of T} creation and protocol operations ({@code BIP078}). */
    record SliceOp(
            LoweringTargets.SliceOpKind kind,
            HirExpr receiver,
            String receiverText,
            PrimitiveKind elemKind,
            HirArrayElementType elementType,
            Class<?> arrayClass,
            Class<?> componentClass,
            List<HirExpr> args,
            ExprMeta meta)
            implements HirExpr {
        public SliceOp {
            elementType =
                    elementType != null
                            ? elementType
                            : HirArrayElementType.from(elemKind, null, false, 0, componentClass);
            args = List.copyOf(args);
        }
    }

    record ModuleExportGet(
            HirExpr receiver, LoweringTargets.ModuleExportTarget target, ExprMeta meta)
            implements HirExpr {}

    /**
     * Member read by name. {@code interfaceTypeId}, when set, names the static top-level interface
     * that declares the field the receiver is statically typed by, so a backend may dispatch on the
     * receiver's class instead of looking the name up (BIP025-D16); backends may ignore it.
     */
    record DynamicSelect(
            HirExpr receiver,
            String receiverText,
            String memberName,
            boolean safe,
            int staticFieldSlotIndex,
            String interfaceTypeId,
            ExprMeta meta)
            implements HirExpr {
        public DynamicSelect(
                HirExpr receiver,
                String receiverText,
                String memberName,
                boolean safe,
                int staticFieldSlotIndex,
                ExprMeta meta) {
            this(receiver, receiverText, memberName, safe, staticFieldSlotIndex, null, meta);
        }

        public DynamicSelect(
                HirExpr receiver,
                String receiverText,
                String memberName,
                boolean safe,
                ExprMeta meta) {
            this(receiver, receiverText, memberName, safe, -1, null, meta);
        }

        public DynamicSelect withReceiver(HirExpr newReceiver) {
            return new DynamicSelect(
                    newReceiver,
                    receiverText,
                    memberName,
                    safe,
                    staticFieldSlotIndex,
                    interfaceTypeId,
                    meta);
        }

        public DynamicSelect withMeta(ExprMeta newMeta) {
            return new DynamicSelect(
                    receiver,
                    receiverText,
                    memberName,
                    safe,
                    staticFieldSlotIndex,
                    interfaceTypeId,
                    newMeta);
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

    record NonNull(HirExpr operand, String expectedType, ExprMeta meta) implements HirExpr {}

    record SpreadAdapt(HirExpr value, LoweringTargets.SpreadAdapt adapt, ExprMeta meta)
            implements HirExpr {}

    /** Java-interop SAM / SAM+markers adapter conversion ({@code BIP022-D7}). */
    record JavaSamAdapt(HirExpr value, LoweringTargets.JavaSamTarget target, ExprMeta meta)
            implements HirExpr {}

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

    record Range(
            HirExpr start,
            HirExpr end,
            boolean inclusive,
            PrimitiveKind elemKind,
            boolean stringElement,
            String enumTypeId,
            ExprMeta meta)
            implements HirExpr {
        public Range {
            elemKind = elemKind != null ? elemKind : PrimitiveKind.NONE;
        }

        public Range(
                HirExpr start,
                HirExpr end,
                boolean inclusive,
                PrimitiveKind elemKind,
                boolean stringElement,
                ExprMeta meta) {
            this(start, end, inclusive, elemKind, stringElement, null, meta);
        }

        public boolean isEnum() {
            return enumTypeId != null;
        }
    }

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

    record CoreCollectionCall(String collectionKind, List<HirCallArg> args, ExprMeta meta)
            implements HirExpr {
        public CoreCollectionCall {
            args = List.copyOf(args);
        }
    }

    record SuperCall(
            HirVar thisVar,
            int ownerClassId,
            String memberName,
            LoweringTargets.SuperTargetInfo targetInfo,
            HirTypeRef superTypeRef,
            List<HirCallArg> args,
            LoweringTargets.ArgumentBinding binding,
            CallSite callSite,
            ExprMeta meta)
            implements HirExpr {
        public SuperCall {
            args = List.copyOf(args);
        }
    }

    record SelfRecurseCall(
            int functionId,
            List<HirExpr> args,
            LoweringTargets.ArgumentBinding binding,
            ExprMeta meta)
            implements HirExpr {
        public SelfRecurseCall {
            args = List.copyOf(args);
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

    record DirectBabbleCall(
            HirExpr callee,
            int targetFunctionId,
            LoweringTargets.ExportedFunctionTarget externalTarget,
            List<HirExpr> args,
            LoweringTargets.ArgumentBinding binding,
            ExprMeta meta)
            implements HirExpr {
        public DirectBabbleCall {
            args = List.copyOf(args);
        }

        public DirectBabbleCall(
                HirExpr callee,
                int targetFunctionId,
                List<HirExpr> args,
                LoweringTargets.ArgumentBinding binding,
                ExprMeta meta) {
            this(callee, targetFunctionId, null, args, binding, meta);
        }
    }

    /**
     * Direct call to an immutable static method (plain or overloaded) on a top-level compiled
     * Babble class, record, or interface, either within the current module ({@code targetFunctionId
     * >= 0}) or across a non-cyclic imported module ({@code externalTarget != null}).
     */
    record DirectStaticMethodCall(
            HirExpr receiver,
            String memberName,
            int overloadAltIndex,
            int targetFunctionId,
            LoweringTargets.ExportedFunctionTarget externalTarget,
            List<HirExpr> args,
            LoweringTargets.ArgumentBinding binding,
            ExprMeta meta)
            implements HirExpr {
        public DirectStaticMethodCall {
            args = List.copyOf(args);
        }
    }

    record DirectThisMethodCall(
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
            ExprMeta meta)
            implements HirExpr {
        public DirectThisMethodCall {
            args = List.copyOf(args);
        }

        public DirectThisMethodCall(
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
            this(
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

        public DirectThisMethodCall(
                HirExpr receiver,
                int classId,
                String memberName,
                int targetFunctionId,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                CallSite callSite,
                ExprMeta meta) {
            this(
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
    }

    record InterfaceCall(
            HirExpr receiver,
            String receiverText,
            int selectorLine,
            String interfaceTypeId,
            String memberName,
            LoweringTargets.FunctionSignature signature,
            List<HirExpr> args,
            LoweringTargets.ArgumentBinding binding,
            ExprMeta meta)
            implements HirExpr {
        public InterfaceCall {
            args = List.copyOf(args);
        }
    }

    record JavaConstructorCall(
            HirExpr callee,
            String calleeText,
            boolean pureStaticCallee,
            LoweringTargets.JavaConstructorTarget target,
            List<HirExpr> args,
            ExprMeta meta)
            implements HirExpr {
        public JavaConstructorCall {
            args = List.copyOf(args);
        }
    }

    record JavaMethodCall(
            HirExpr receiver,
            String receiverText,
            int selectorLine,
            boolean pureStaticReceiver,
            LoweringTargets.JavaCallTarget target,
            List<HirExpr> args,
            ExprMeta meta)
            implements HirExpr {
        public JavaMethodCall {
            args = List.copyOf(args);
        }
    }

    /**
     * Target-neutral portable core method call on {@code string}, core collections ({@code
     * list}..{@code entry}), {@code exception}, or portable {@code Appendable} ({@code BIP025-D3},
     * {@code BIP025-D6}, {@code BIP025-D12}).
     */
    record CoreMethodCall(
            HirExpr receiver,
            String receiverText,
            int selectorLine,
            String coreKind,
            String memberName,
            List<HirExpr> args,
            ExprMeta meta)
            implements HirExpr {
        public CoreMethodCall {
            args = List.copyOf(args);
        }
    }

    record SafeCall(
            HirExpr receiver,
            String receiverText,
            String memberName,
            int selectorLine,
            String selectorCheckedType,
            List<HirCallArg> args,
            LoweringTargets.ArgumentBinding binding,
            LoweringTargets.FunctionSignature babbleSig,
            CallSite callSite,
            ExprMeta meta)
            implements HirExpr {
        public SafeCall {
            args = List.copyOf(args);
        }
    }

    record DynamicCall(
            HirExpr callee,
            List<HirCallArg> args,
            LoweringTargets.ArgumentBinding binding,
            LoweringTargets.FunctionSignature babbleSig,
            CallSite callSite,
            int constructorIndex,
            ExprMeta meta)
            implements HirExpr {
        public DynamicCall {
            args = List.copyOf(args);
        }

        public DynamicCall(
                HirExpr callee,
                List<HirCallArg> args,
                LoweringTargets.ArgumentBinding binding,
                LoweringTargets.FunctionSignature babbleSig,
                CallSite callSite,
                ExprMeta meta) {
            this(callee, args, binding, babbleSig, callSite, -1, meta);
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

    record OverloadDispatch(
            HirExpr callee,
            String calleeText,
            CallSite callSite,
            List<HirExpr> args,
            List<OverloadBranch> branches,
            ExprMeta meta)
            implements HirExpr {
        public OverloadDispatch {
            args = List.copyOf(args);
            branches = List.copyOf(branches);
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

    /** Built-in enum field read or static/instance helper call ({@code BIP056-D5}, {@code D11}). */
    record EnumOp(
            EnumOpKind op,
            HirExpr receiver,
            HirExpr arg,
            String typeId,
            String enumName,
            PrimitiveKind valueKind,
            String valueJvmDesc,
            boolean nothrowOp,
            ExprMeta meta)
            implements HirExpr {
        public EnumOp {
            valueKind = valueKind != null ? valueKind : PrimitiveKind.NONE;
        }
    }

    record TypeApply(HirExpr inner, ExprMeta meta) implements HirExpr {}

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

    /**
     * Ownership transfer marker ({@code move(x)}), zero-cost at runtime ({@code BIP007-I2}, {@code
     * BIP014-I4}).
     */
    record Move(HirVar var, HirExpr operand, ExprMeta meta) implements HirExpr {}

    /**
     * Deep-immutability marker ({@code freeze(expr)}), zero-cost at runtime ({@code BIP007-I2},
     * {@code BIP014-I4}).
     */
    record Freeze(HirExpr operand, ExprMeta meta) implements HirExpr {}

    // ---------------------------------------------------------------- guard anchors & explicit
    // conversions (BIP039-D3, BIP039-D4)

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
     * Zero-cost guard dependency anchor ({@code BIP039-D3}).
     *
     * <p>Wraps a narrowed read inside an {@code if}, {@code &&}/{@code ||}, {@code while}, or
     * {@code match} guard scope. Both JVM and Wasm emitters emit {@code operand} directly with zero
     * runtime instructions, while {@code guardId} structurally prevents LICM, AEGraph, and
     * predicate reordering from moving this read above its guarding condition.
     */
    record Narrow(
            HirExpr operand, NarrowKind narrowKind, int guardId, String targetDesc, ExprMeta meta)
            implements HirExpr {}

    /**
     * Explicit boxing, unboxing, primitive widening, or range-checked scalar conversion ({@code
     * BIP039-D4}, {@code BIP064-I2}).
     *
     * <p>When {@code checkedArgText != null}, represents an explicit narrowing conversion call
     * (e.g. {@code byte(v: int)}) that performs an unboxed range check at runtime and throws {@code
     * Out of the <type> range: <detail>} if out of bounds.
     */
    record Convert(HirExpr operand, PrimitiveKind targetKind, String checkedArgText, ExprMeta meta)
            implements HirExpr {
        public Convert(HirExpr operand, PrimitiveKind targetKind, ExprMeta meta) {
            this(operand, targetKind, null, meta);
        }

        public boolean isChecked() {
            return checkedArgText != null;
        }

        public Convert withOperand(HirExpr newOperand) {
            return new Convert(newOperand, targetKind, checkedArgText, meta);
        }

        public Convert withMeta(ExprMeta newMeta) {
            return new Convert(operand, targetKind, checkedArgText, newMeta);
        }
    }

    /**
     * Statically proven infallible ({@code pure nothrow}) conversion between two concrete {@link
     * PrimitiveKind}s ({@code BIP064-I2}).
     */
    record ProvenConvert(HirExpr operand, PrimitiveKind targetKind, ExprMeta meta)
            implements HirExpr {}

    /**
     * Explicit numeric widening to target rank {@code 1..5} (short, int, long, float, double)
     * ({@code BIP039-D4}).
     */
    record Widen(HirExpr operand, int wideningRank, ExprMeta meta) implements HirExpr {}

    /**
     * Structured tensor factory, view, elementwise, reduction, contraction, update, or builder
     * operation ({@code BIP033-I3}–{@code P5}).
     */
    record TensorOp(
            org.babblelang.analysis.model.TensorCallPlan plan,
            HirExpr target,
            List<HirExpr> dims,
            List<HirExpr> args,
            boolean reuseFirstUnique,
            ExprMeta meta)
            implements HirExpr {
        public TensorOp {
            dims = dims != null ? List.copyOf(dims) : List.of();
            args = args != null ? List.copyOf(args) : List.of();
        }

        public TensorOp withReuse(boolean reuse) {
            return reuse == reuseFirstUnique
                    ? this
                    : new TensorOp(plan, target, dims, args, reuse, meta);
        }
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
