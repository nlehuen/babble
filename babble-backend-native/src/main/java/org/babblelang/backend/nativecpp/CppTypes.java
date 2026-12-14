package org.babblelang.backend.nativecpp;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

/** Restricted C++17 static type representation for {@code BIP050-I1}..{@code BIP050-I5}. */
public final class CppTypes {
    private CppTypes() {}

    public enum BorrowFlavor {
        NONE,
        RAW_PTR,
        LOAN
    }

    /** Callback lookup supplied by {@link CppObjectModel} during closed-world linking. */
    public interface TypeResolver {
        TypeResolver NONE = new TypeResolver() {};

        default CppType resolveByTypeId(
                String typeId, Capability cap, BorrowFlavor borrow, boolean nullable) {
            return null;
        }

        default CppType resolveByJvmDescriptor(
                String jvmDesc, Capability cap, BorrowFlavor borrow, boolean nullable) {
            return null;
        }

        default CppType resolveClassInCurrentModule(
                int classId, Capability cap, BorrowFlavor borrow, boolean nullable) {
            return null;
        }

        default CppType resolveDynamicCtorCall(
                org.babblelang.ir.hir.HirExpr.DynamicCall dc,
                Capability cap,
                BorrowFlavor borrow,
                boolean nullable) {
            return null;
        }

        default CppType resolveDirectBabbleCall(
                org.babblelang.ir.hir.HirExpr.DirectBabbleCall call) {
            return null;
        }

        default CppType resolveLocalVar(HirVar v) {
            return null;
        }
    }

    public sealed interface CppType
            permits CppType.Scalar,
                    CppType.OptScalar,
                    CppType.Str,
                    CppType.Exc,
                    CppType.PodRecord,
                    CppType.HeapRef,
                    CppType.AnyRef,
                    CppType.UnitType,
                    CppType.Unsupported {
        String cppName();

        boolean isTriviallyDestructible();

        String defaultInitExpr();

        record Scalar(PrimitiveKind kind) implements CppType {
            @Override
            public String cppName() {
                return primitiveCppName(kind);
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return switch (kind) {
                    case BOOL -> "false";
                    case FLOAT -> "0.0f";
                    case DOUBLE -> "0.0";
                    case CHAR -> "u'\\0'";
                    case LONG -> "static_cast<int64_t>(0)";
                    case BYTE, SHORT, INT -> "0";
                    case NONE -> "babble::Unit{}";
                };
            }
        }

        record OptScalar(PrimitiveKind kind) implements CppType {
            @Override
            public String cppName() {
                return "babble::Opt<" + primitiveCppName(kind) + ">";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return cppName() + "::none()";
            }
        }

        record Str(boolean nullable) implements CppType {
            @Override
            public String cppName() {
                return "babble::RcStr";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return false;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::RcStr()";
            }
        }

        record Exc(boolean nullable) implements CppType {
            @Override
            public String cppName() {
                return "babble::RcExc";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return false;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::RcExc()";
            }
        }

        /**
         * Unboxed {@code <= 32} B pure-scalar Babble {@code record} passed in CPU/SIMD registers
         * and stored inline on the stack and in {@code BabblePrimArray<PodStruct>} ({@code
         * BIP050-D5}).
         */
        record PodRecord(
                int runtimeTypeId, String babbleTypeId, String podStructName, String boxStructName)
                implements CppType {
            @Override
            public String cppName() {
                return podStructName;
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return podStructName + "{}";
            }
        }

        /**
         * Concrete heap object managed by Babble's 2x3 capability smart-pointer matrix ({@code
         * BIP050-D2}): user {@code class}/heap {@code record}/{@code object}/{@code enum}, typed
         * {@code BabblePrimArray<T>} / {@code BabbleRefArray}, or core collection/tuple/range.
         */
        record HeapRef(
                int runtimeTypeId,
                String babbleTypeId,
                String structName,
                Capability cap,
                BorrowFlavor borrow,
                boolean nullable,
                boolean acyclic,
                boolean copyableValue,
                PrimitiveKind arrayElemKind,
                PodRecord podArrayElem)
                implements CppType {
            public HeapRef {
                cap = cap != null ? cap : Capability.CONST_SHARED;
                borrow = borrow != null ? borrow : BorrowFlavor.NONE;
                arrayElemKind = arrayElemKind != null ? arrayElemKind : PrimitiveKind.NONE;
            }

            public static HeapRef userType(
                    int runtimeTypeId,
                    String babbleTypeId,
                    String structName,
                    Capability cap,
                    BorrowFlavor borrow,
                    boolean nullable,
                    boolean acyclic,
                    boolean copyableValue) {
                return new HeapRef(
                        runtimeTypeId,
                        babbleTypeId,
                        structName,
                        cap,
                        borrow,
                        nullable,
                        acyclic,
                        copyableValue,
                        PrimitiveKind.NONE,
                        null);
            }

            public static HeapRef primArray(
                    PrimitiveKind elemKind, Capability cap, BorrowFlavor borrow, boolean nullable) {
                return new HeapRef(
                        primArrayTypeId(elemKind),
                        null,
                        primArrayStructName(elemKind),
                        cap,
                        borrow,
                        nullable,
                        true,
                        false,
                        elemKind,
                        null);
            }

            public static HeapRef podArray(
                    PodRecord pod, Capability cap, BorrowFlavor borrow, boolean nullable) {
                return new HeapRef(
                        33, // TypeIds::kArrPod (trivially destructible inline POD buffer)
                        null,
                        "babble::BabblePrimArray<" + pod.podStructName() + ">",
                        cap,
                        borrow,
                        nullable,
                        true,
                        false,
                        PrimitiveKind.NONE,
                        pod);
            }

            public static HeapRef refArray(Capability cap, BorrowFlavor borrow, boolean nullable) {
                return new HeapRef(
                        19,
                        null,
                        "babble::BabbleRefArray",
                        cap,
                        borrow,
                        nullable,
                        false,
                        false,
                        PrimitiveKind.NONE,
                        null);
            }

            public static HeapRef coreObj(
                    int runtimeTypeId,
                    String structName,
                    Capability cap,
                    BorrowFlavor borrow,
                    boolean nullable,
                    boolean acyclic,
                    boolean copyableValue) {
                return new HeapRef(
                        runtimeTypeId,
                        null,
                        structName,
                        cap,
                        borrow,
                        nullable,
                        acyclic,
                        copyableValue,
                        PrimitiveKind.NONE,
                        null);
            }

            public HeapRef withCapAndBorrow(Capability newCap, BorrowFlavor newBorrow) {
                if (copyableValue && newBorrow == BorrowFlavor.NONE) {
                    newCap = Capability.CONST_SHARED;
                }
                return new HeapRef(
                        runtimeTypeId,
                        babbleTypeId,
                        structName,
                        newCap,
                        newBorrow,
                        nullable,
                        acyclic,
                        copyableValue,
                        arrayElemKind,
                        podArrayElem);
            }

            public HeapRef asNullable(boolean n) {
                return nullable == n
                        ? this
                        : new HeapRef(
                                runtimeTypeId,
                                babbleTypeId,
                                structName,
                                cap,
                                borrow,
                                n,
                                acyclic,
                                copyableValue,
                                arrayElemKind,
                                podArrayElem);
            }

            public boolean isRawPointer() {
                return borrow == BorrowFlavor.RAW_PTR;
            }

            public boolean isLoanPtr() {
                return borrow == BorrowFlavor.LOAN;
            }

            public boolean isUniquePtr() {
                return borrow == BorrowFlavor.NONE && !copyableValue && cap.isUnique();
            }

            public boolean isConstSharedPtr() {
                return borrow == BorrowFlavor.NONE
                        && (copyableValue
                                || cap == Capability.CONST_SHARED
                                || cap == Capability.CONST_BORROWED);
            }

            public boolean isMutSharedPtr() {
                return borrow == BorrowFlavor.NONE
                        && !copyableValue
                        && (cap == Capability.MUT_SHARED || cap == Capability.MUT_BORROWED);
            }

            @Override
            public String cppName() {
                if (borrow == BorrowFlavor.RAW_PTR) {
                    return cap.isConst() ? ("const " + structName + "*") : (structName + "*");
                }
                if (borrow == BorrowFlavor.LOAN) {
                    return cap.isConst()
                            ? ("babble::loan_ptr<const " + structName + ">")
                            : ("babble::loan_ptr<" + structName + ">");
                }
                if (copyableValue) {
                    return "babble::shared_ptr<const " + structName + ">";
                }
                return switch (cap) {
                    case MUT_UNIQUE -> "babble::unique_ptr<" + structName + ">";
                    case CONST_UNIQUE -> "babble::unique_ptr<const " + structName + ">";
                    case CONST_SHARED, CONST_BORROWED ->
                            "babble::shared_ptr<const " + structName + ">";
                    case MUT_SHARED, MUT_BORROWED -> "babble::mut_shared_ptr<" + structName + ">";
                };
            }

            @Override
            public boolean isTriviallyDestructible() {
                return borrow == BorrowFlavor.RAW_PTR;
            }

            @Override
            public String defaultInitExpr() {
                if (borrow == BorrowFlavor.RAW_PTR) {
                    return "nullptr";
                }
                return cppName() + "()";
            }
        }

        /** Polymorphic 8-byte erased reference ({@code any}, {@code interface}, general union). */
        record AnyRef(boolean nullable) implements CppType {
            @Override
            public String cppName() {
                return "babble::BabbleAny";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return false;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::BabbleAny()";
            }
        }

        record UnitType() implements CppType {
            @Override
            public String cppName() {
                return "babble::Unit";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::Unit{}";
            }
        }

        record Unsupported(String reason) implements CppType {
            @Override
            public String cppName() {
                return "/* unsupported */ babble::Unit";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::Unit{}";
            }
        }
    }

    public static final CppType UNIT = new CppType.UnitType();
    public static final CppType STR = new CppType.Str(false);
    public static final CppType STR_NULLABLE = new CppType.Str(true);
    public static final CppType EXC = new CppType.Exc(false);
    public static final CppType ANY = new CppType.AnyRef(true);
    public static final CppType ANY_NON_NULL = new CppType.AnyRef(false);

    public static int primArrayTypeId(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> 11;
            case SHORT -> 12;
            case INT -> 13;
            case LONG -> 14;
            case FLOAT -> 15;
            case DOUBLE -> 16;
            case BOOL -> 17;
            case CHAR -> 18;
            case NONE -> 19;
        };
    }

    public static String primArrayStructName(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "babble::BabbleByteArray";
            case SHORT -> "babble::BabbleShortArray";
            case INT -> "babble::BabbleIntArray";
            case LONG -> "babble::BabbleLongArray";
            case FLOAT -> "babble::BabbleFloatArray";
            case DOUBLE -> "babble::BabbleDoubleArray";
            case BOOL -> "babble::BabbleBoolArray";
            case CHAR -> "babble::BabbleCharArray";
            case NONE -> "babble::BabbleRefArray";
        };
    }

    public static String primitiveCppName(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "int8_t";
            case SHORT -> "int16_t";
            case INT -> "int32_t";
            case LONG -> "int64_t";
            case FLOAT -> "float";
            case DOUBLE -> "double";
            case BOOL -> "bool";
            case CHAR -> "char16_t";
            case NONE -> "babble::Unit";
        };
    }

    public static int scalarByteSize(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE, BOOL -> 1;
            case SHORT, CHAR -> 2;
            case INT, FLOAT -> 4;
            case LONG, DOUBLE -> 8;
            case NONE -> 0;
        };
    }

    public static CppType arrayTypeForElement(
            HirArrayElementType elemType,
            TypeResolver resolver,
            Capability cap,
            BorrowFlavor borrow,
            boolean nullable) {
        if (elemType instanceof HirArrayElementType.Primitive p && p.kind().isPrimitive()) {
            return CppType.HeapRef.primArray(p.kind(), cap, borrow, nullable);
        }
        if (elemType instanceof HirArrayElementType.BabbleType bt && !bt.isInterface()) {
            CppType resolved =
                    resolver.resolveByTypeId(
                            bt.typeId(), Capability.CONST_SHARED, BorrowFlavor.NONE, false);
            if (resolved instanceof CppType.PodRecord pod) {
                return CppType.HeapRef.podArray(pod, cap, borrow, nullable);
            }
        }
        return CppType.HeapRef.refArray(cap, borrow, nullable);
    }

    public static CppType fromMeta(ExprMeta meta) {
        return fromMeta(meta, TypeResolver.NONE);
    }

    public static CppType fromExpr(org.babblelang.ir.hir.HirExpr expr, TypeResolver resolver) {
        if (expr == null) {
            return UNIT;
        }
        return switch (expr) {
            case org.babblelang.ir.hir.HirExpr.FunctionRef ignored -> ANY_NON_NULL;
            case org.babblelang.ir.hir.HirExpr.MakeOverloadSet ignored -> ANY_NON_NULL;
            case org.babblelang.ir.hir.HirExpr.ClassExpr ce ->
                    (ce.meta() != null
                                    && ce.meta().checkedType() != null
                                    && ce.meta().checkedType().startsWith("babble|"))
                            ? fromMeta(ce.meta(), resolver)
                            : ANY_NON_NULL;
            case org.babblelang.ir.hir.HirExpr.InterfaceExpr ignored -> ANY_NON_NULL;
            case org.babblelang.ir.hir.HirExpr.CoreCollectionRef ignored -> ANY_NON_NULL;
            case org.babblelang.ir.hir.HirExpr.ArrayCreate ac -> {
                Capability acCap =
                        ac.meta() != null && ac.meta().frozen()
                                ? Capability.CONST_UNIQUE
                                : Capability.MUT_UNIQUE;
                if (("SIZE".equals(ac.kind().name())
                                && !(ac.elementType() instanceof HirArrayElementType.Primitive))
                        || (ac.meta() != null
                                && ac.meta().checkedType() != null
                                && ac.meta().checkedType().startsWith("array|"))) {
                    CppType byMeta = fromMeta(ac.meta(), resolver);
                    if (byMeta instanceof CppType.HeapRef mhr) {
                        yield mhr.withCapAndBorrow(acCap, BorrowFlavor.NONE);
                    }
                    yield CppType.HeapRef.refArray(acCap, BorrowFlavor.NONE, false);
                }
                yield arrayTypeForElement(
                        ac.elementType(), resolver, acCap, BorrowFlavor.NONE, false);
            }
            case org.babblelang.ir.hir.HirExpr.DirectNew dn -> {
                Capability cap =
                        dn.plainRecord() || (dn.meta() != null && dn.meta().frozen())
                                ? Capability.CONST_SHARED
                                : Capability.MUT_UNIQUE;
                if (dn.classTypeId() != null && !dn.classTypeId().isEmpty()) {
                    CppType user =
                            resolver.resolveByTypeId(
                                    dn.classTypeId(), cap, BorrowFlavor.NONE, false);
                    if (user != null) yield user;
                }
                if (dn.classId() >= 0) {
                    CppType local =
                            resolver.resolveClassInCurrentModule(
                                    dn.classId(), cap, BorrowFlavor.NONE, false);
                    if (local != null) yield local;
                }
                if (dn.classJvmName() != null && !dn.classJvmName().isEmpty()) {
                    String jvmDesc =
                            dn.classJvmName().startsWith("L")
                                    ? dn.classJvmName()
                                    : "L" + dn.classJvmName() + ";";
                    CppType user =
                            resolver.resolveByJvmDescriptor(jvmDesc, cap, BorrowFlavor.NONE, false);
                    if (user != null) yield user;
                }
                yield fromMeta(dn.meta(), resolver);
            }
            case org.babblelang.ir.hir.HirExpr.RecordReuse rr -> {
                Capability cap = Capability.CONST_SHARED;
                if (rr.classTypeId() != null && !rr.classTypeId().isEmpty()) {
                    CppType user =
                            resolver.resolveByTypeId(
                                    rr.classTypeId(), cap, BorrowFlavor.NONE, false);
                    if (user != null) yield user;
                }
                if (rr.classId() >= 0) {
                    CppType local =
                            resolver.resolveClassInCurrentModule(
                                    rr.classId(), cap, BorrowFlavor.NONE, false);
                    if (local != null) yield local;
                }
                yield fromMeta(rr.meta(), resolver);
            }
            case org.babblelang.ir.hir.HirExpr.EnumConstRef ecr -> {
                CppType et =
                        resolver.resolveByTypeId(
                                ecr.typeId(), Capability.CONST_SHARED, BorrowFlavor.NONE, false);
                if (et == null && ecr.classId() >= 0 && ecr.externalEnumJvmName() == null) {
                    et =
                            resolver.resolveClassInCurrentModule(
                                    ecr.classId(),
                                    Capability.CONST_SHARED,
                                    BorrowFlavor.NONE,
                                    false);
                }
                yield et != null ? et : fromMeta(ecr.meta(), resolver);
            }
            case org.babblelang.ir.hir.HirExpr.VarRead vr -> {
                if (vr.meta() != null && vr.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(vr.meta().kind());
                }
                CppType vt = resolver.resolveLocalVar(vr.var());
                yield (vt != null
                                && !(vt instanceof CppType.UnitType)
                                && !(vt instanceof CppType.AnyRef))
                        ? vt
                        : fromMeta(vr.meta(), resolver);
            }
            case org.babblelang.ir.hir.HirExpr.DirectBabbleCall dbc -> {
                if (dbc.meta() != null && dbc.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(dbc.meta().kind());
                }
                CppType rt = resolver.resolveDirectBabbleCall(dbc);
                yield (rt != null
                                && !(rt instanceof CppType.UnitType)
                                && !(rt instanceof CppType.Unsupported)
                                && !(rt instanceof CppType.AnyRef))
                        ? rt
                        : fromMeta(dbc.meta(), resolver);
            }
            case org.babblelang.ir.hir.HirExpr.DynamicCall dc -> {
                Capability cap =
                        dc.meta() != null && dc.meta().frozen()
                                ? Capability.CONST_UNIQUE
                                : Capability.MUT_UNIQUE;
                CppType ctor = resolver.resolveDynamicCtorCall(dc, cap, BorrowFlavor.NONE, false);
                if (ctor != null) yield ctor;
                yield fromMeta(dc.meta(), resolver);
            }
            case org.babblelang.ir.hir.HirExpr.Is ignored -> new CppType.Scalar(PrimitiveKind.BOOL);
            case org.babblelang.ir.hir.HirExpr.Throw ignored -> UNIT;
            case org.babblelang.ir.hir.HirExpr.Return ignored -> UNIT;
            case org.babblelang.ir.hir.HirExpr.Break ignored -> UNIT;
            case org.babblelang.ir.hir.HirExpr.Continue ignored -> UNIT;
            case org.babblelang.ir.hir.HirExpr.Move m -> fromExpr(m.operand(), resolver);
            case org.babblelang.ir.hir.HirExpr.TypeApply t -> fromExpr(t.inner(), resolver);
            case org.babblelang.ir.hir.HirExpr.Literally l -> fromExpr(l.body(), resolver);
            case org.babblelang.ir.hir.HirExpr.Freeze f -> {
                CppType inner = fromExpr(f.operand(), resolver);
                if (inner instanceof CppType.HeapRef hr) {
                    yield hr.withCapAndBorrow(
                            hr.cap().isUnique() ? Capability.CONST_UNIQUE : Capability.CONST_SHARED,
                            hr.borrow());
                }
                yield inner;
            }
            case org.babblelang.ir.hir.HirExpr.Narrow n -> {
                org.babblelang.ir.hir.HirExpr inner = n.operand();
                while (inner instanceof org.babblelang.ir.hir.HirExpr.Narrow nn) {
                    inner = nn.operand();
                }
                if (inner instanceof org.babblelang.ir.hir.HirExpr.FunctionRef
                        || inner instanceof org.babblelang.ir.hir.HirExpr.MakeOverloadSet
                        || inner instanceof org.babblelang.ir.hir.HirExpr.ClassExpr
                        || inner instanceof org.babblelang.ir.hir.HirExpr.InterfaceExpr) {
                    yield ANY_NON_NULL;
                }
                yield fromMeta(n.meta(), resolver);
            }
            case org.babblelang.ir.hir.HirExpr.Widen w -> {
                CppType inner = fromExpr(w.operand(), resolver);
                PrimitiveKind tk = PrimitiveKind.ofNumericRank(w.wideningRank());
                if (tk != PrimitiveKind.NONE) {
                    if (inner instanceof CppType.Scalar sc
                            && sc.kind().isNumeric()
                            && sc.kind().numericRank() < w.wideningRank()) {
                        yield new CppType.Scalar(tk);
                    }
                    if (inner instanceof CppType.OptScalar opt
                            && opt.kind().isNumeric()
                            && opt.kind().numericRank() < w.wideningRank()) {
                        yield new CppType.OptScalar(tk);
                    }
                }
                yield inner;
            }
            case org.babblelang.ir.hir.HirExpr.Convert cv -> {
                if (cv.targetKind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(cv.targetKind());
                }
                if (!cv.isChecked()) {
                    yield fromExpr(cv.operand(), resolver);
                }
                yield fromMeta(cv.meta(), resolver);
            }
            case org.babblelang.ir.hir.HirExpr.Block b ->
                    b.statements().isEmpty()
                            ? UNIT
                            : fromExpr(b.statements().get(b.statements().size() - 1), resolver);
            case org.babblelang.ir.hir.HirExpr.If i -> {
                if (i.elseBranch() == null) {
                    yield makeNullable(fromExpr(i.thenBranch(), resolver), resolver);
                }
                CppType tT = fromExpr(i.thenBranch(), resolver);
                CppType eT = fromExpr(i.elseBranch(), resolver);
                if (tT instanceof CppType.UnitType || isNullBranch(i.thenBranch())) {
                    yield makeNullable(eT, resolver);
                }
                if (eT instanceof CppType.UnitType || isNullBranch(i.elseBranch())) {
                    yield makeNullable(tT, resolver);
                }
                if (tT.equals(eT)) yield tT;
                yield fromMeta(i.meta(), resolver);
            }
            default -> fromMeta(expr.meta(), resolver);
        };
    }

    private static boolean isNullBranch(org.babblelang.ir.hir.HirExpr e) {
        while (e instanceof org.babblelang.ir.hir.HirExpr.Block b && b.statements().size() == 1) {
            e = b.statements().get(0);
        }
        while (e instanceof org.babblelang.ir.hir.HirExpr.Narrow n) e = n.operand();
        return e instanceof org.babblelang.ir.hir.HirExpr.Const c && c.value() == null;
    }

    public static CppType fromMeta(ExprMeta meta, TypeResolver resolver) {
        if (meta == null) {
            return UNIT;
        }
        if (meta.kind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(meta.kind());
        }
        if (meta.stringType()) {
            return meta.nonNull() ? STR : STR_NULLABLE;
        }
        Capability cap =
                meta.unique()
                        ? (meta.frozen() ? Capability.CONST_UNIQUE : Capability.MUT_UNIQUE)
                        : (meta.frozen() ? Capability.CONST_SHARED : Capability.MUT_SHARED);
        if (meta.checkedType() != null && !meta.checkedType().isEmpty()) {
            return fromDescriptorAndChecked(
                    meta.checkedType(), null, !meta.nonNull(), resolver, cap, BorrowFlavor.NONE);
        }
        return ANY;
    }

    public static CppType fromParam(HirParam param, TypeResolver resolver) {
        return fromParam(param, resolver, true);
    }

    public static CppType fromParam(HirParam param, TypeResolver resolver, boolean allowNull) {
        if (param.kind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(param.kind());
        }
        Capability cap = param.capability();
        BorrowFlavor borrow = cap.isBorrowed() ? BorrowFlavor.RAW_PTR : BorrowFlavor.NONE;
        CppType resolved =
                fromDescriptorAndChecked(
                        param.checkedType(),
                        param.nominalDescriptor(),
                        allowNull,
                        resolver,
                        cap,
                        borrow);
        if (resolved instanceof CppType.UnitType) {
            return ANY;
        }
        return resolved;
    }

    public static boolean exprGuaranteesNonNull(org.babblelang.ir.hir.HirExpr e) {
        if (e == null) {
            return false;
        }
        if (e.meta() != null && e.meta().nonNull()) {
            return true;
        }
        return switch (e) {
            case org.babblelang.ir.hir.HirExpr.Block b ->
                    !b.statements().isEmpty()
                            && exprGuaranteesNonNull(b.statements().get(b.statements().size() - 1));
            case org.babblelang.ir.hir.HirExpr.If i ->
                    i.elseBranch() != null
                            && exprGuaranteesNonNull(i.thenBranch())
                            && exprGuaranteesNonNull(i.elseBranch());
            case org.babblelang.ir.hir.HirExpr.Return ignored -> true;
            case org.babblelang.ir.hir.HirExpr.Throw ignored -> true;
            default -> false;
        };
    }

    public static boolean functionMayReturnNull(HirFunction fn) {
        if (fn.returnKind().isPrimitive()) {
            return false;
        }
        if (fn.body().isEmpty()) {
            return true;
        }
        for (org.babblelang.ir.hir.HirExpr s : fn.body()) {
            if (CppHirPredicates.containsNullableReturn(s)) {
                return true;
            }
        }
        return !exprGuaranteesNonNull(fn.body().get(fn.body().size() - 1));
    }

    public static CppType fromFunctionReturn(HirFunction fn, TypeResolver resolver) {
        if (fn.returnKind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(fn.returnKind());
        }
        Capability cap = fn.returnCapability();
        BorrowFlavor borrow = cap.isBorrowed() ? BorrowFlavor.LOAN : BorrowFlavor.NONE;
        boolean allowNull = functionMayReturnNull(fn);
        String desc = fn.returnNominalDescriptor();
        if (desc == null || desc.isEmpty() || "Ljava/lang/Object;".equals(desc)) {
            if (!fn.body().isEmpty()) {
                java.util.List<CppType> retTypes = new java.util.ArrayList<>();
                for (org.babblelang.ir.hir.HirExpr s : fn.body()) {
                    CppHirPredicates.collectExplicitReturnTypes(s, resolver, retTypes);
                }
                CppType tail = fromExpr(fn.body().get(fn.body().size() - 1), resolver);
                if (!(tail instanceof CppType.UnitType) && !(tail instanceof CppType.Unsupported)) {
                    retTypes.add(tail);
                }
                if (!retTypes.isEmpty()) {
                    CppType acc = retTypes.get(0);
                    for (int i = 1; i < retTypes.size(); i++) {
                        CppType next = retTypes.get(i);
                        if (!acc.equals(next)) {
                            acc = ANY;
                            break;
                        }
                    }
                    CppType withCap = applyCapAndBorrow(acc, cap, borrow);
                    return allowNull ? makeNullable(withCap, resolver) : withCap;
                }
            }
            return "Ljava/lang/Object;".equals(desc) ? ANY : UNIT;
        }
        CppType t = fromDescriptorAndChecked(null, desc, allowNull, resolver, cap, borrow);
        return (t instanceof CppType.UnitType && !"V".equals(desc)) ? ANY : t;
    }

    public static CppType fromVar(HirVar v, CppType initType, TypeResolver resolver) {
        if (v.primitiveKind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(v.primitiveKind());
        }
        Capability cap = v.capability();
        // Borrowed local bindings use loan_ptr<T> so both zero-RC borrows and owned loans work
        // soundly across BorrowLiveness early moves and loop reassignments (BIP050-D2).
        BorrowFlavor borrow =
                (!v.mutable() && !v.cell() && cap.isBorrowed())
                        ? BorrowFlavor.LOAN
                        : BorrowFlavor.NONE;
        if (v.mutable() || v.cell()) {
            if (cap.isUnique() || cap.isBorrowed()) {
                cap = cap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED;
            }
        }
        if (initType != null && !(initType instanceof CppType.Unsupported)) {
            if (initType instanceof CppType.UnitType) {
                return ANY;
            }
            return applyCapAndBorrow(initType, cap, borrow);
        }
        return ANY;
    }

    public static CppType applyCapAndBorrow(CppType base, Capability cap, BorrowFlavor borrow) {
        if (base instanceof CppType.HeapRef hr) {
            return hr.withCapAndBorrow(cap, borrow);
        }
        return base;
    }

    public static CppType fromDescriptorAndChecked(
            String checkedType, String nominalDesc, boolean allowNull) {
        return fromDescriptorAndChecked(
                checkedType,
                nominalDesc,
                allowNull,
                TypeResolver.NONE,
                Capability.CONST_SHARED,
                BorrowFlavor.NONE);
    }

    public static CppType fromDescriptorAndChecked(
            String checkedType,
            String nominalDesc,
            boolean allowNull,
            TypeResolver resolver,
            Capability cap,
            BorrowFlavor borrow) {
        if (checkedType != null && !checkedType.isEmpty()) {
            CppType parsed = parseRuntimeTypeDescriptor(checkedType, resolver, cap, borrow);
            if (parsed != null && !(parsed instanceof CppType.Unsupported)) {
                return parsed;
            }
        }
        if (nominalDesc != null && !nominalDesc.isEmpty()) {
            CppType byJvm = parseJvmDescriptor(nominalDesc, allowNull, resolver, cap, borrow);
            if (byJvm != null) {
                return byJvm;
            }
        }
        if (checkedType != null && !checkedType.isEmpty()) {
            CppType parsed = parseRuntimeTypeDescriptor(checkedType, resolver, cap, borrow);
            if (parsed != null) {
                return parsed;
            }
        }
        if ("Ljava/lang/Object;".equals(nominalDesc)) {
            return ANY;
        }
        if (nominalDesc == null) {
            return UNIT;
        }
        return ANY;
    }

    public static CppType parseJvmDescriptor(
            String nominalDesc,
            boolean allowNull,
            TypeResolver resolver,
            Capability cap,
            BorrowFlavor borrow) {
        return switch (nominalDesc) {
            case "B" -> new CppType.Scalar(PrimitiveKind.BYTE);
            case "S" -> new CppType.Scalar(PrimitiveKind.SHORT);
            case "I" -> new CppType.Scalar(PrimitiveKind.INT);
            case "J" -> new CppType.Scalar(PrimitiveKind.LONG);
            case "F" -> new CppType.Scalar(PrimitiveKind.FLOAT);
            case "D" -> new CppType.Scalar(PrimitiveKind.DOUBLE);
            case "Z" -> new CppType.Scalar(PrimitiveKind.BOOL);
            case "C" -> new CppType.Scalar(PrimitiveKind.CHAR);
            case "V" -> UNIT;
            case "Ljava/lang/String;" -> allowNull ? STR_NULLABLE : STR;
            case "Ljava/lang/Byte;" -> new CppType.OptScalar(PrimitiveKind.BYTE);
            case "Ljava/lang/Short;" -> new CppType.OptScalar(PrimitiveKind.SHORT);
            case "Ljava/lang/Integer;" -> new CppType.OptScalar(PrimitiveKind.INT);
            case "Ljava/lang/Long;" -> new CppType.OptScalar(PrimitiveKind.LONG);
            case "Ljava/lang/Float;" -> new CppType.OptScalar(PrimitiveKind.FLOAT);
            case "Ljava/lang/Double;" -> new CppType.OptScalar(PrimitiveKind.DOUBLE);
            case "Ljava/lang/Boolean;" -> new CppType.OptScalar(PrimitiveKind.BOOL);
            case "Ljava/lang/Character;" -> new CppType.OptScalar(PrimitiveKind.CHAR);
            case "Lorg/babblelang/runtime/jvm/BabbleException;",
                    "Ljava/lang/Throwable;",
                    "Ljava/lang/Exception;",
                    "Ljava/lang/RuntimeException;" ->
                    new CppType.Exc(allowNull);
            case "[B" -> CppType.HeapRef.primArray(PrimitiveKind.BYTE, cap, borrow, allowNull);
            case "[S" -> CppType.HeapRef.primArray(PrimitiveKind.SHORT, cap, borrow, allowNull);
            case "[I" -> CppType.HeapRef.primArray(PrimitiveKind.INT, cap, borrow, allowNull);
            case "[J" -> CppType.HeapRef.primArray(PrimitiveKind.LONG, cap, borrow, allowNull);
            case "[F" -> CppType.HeapRef.primArray(PrimitiveKind.FLOAT, cap, borrow, allowNull);
            case "[D" -> CppType.HeapRef.primArray(PrimitiveKind.DOUBLE, cap, borrow, allowNull);
            case "[Z" -> CppType.HeapRef.primArray(PrimitiveKind.BOOL, cap, borrow, allowNull);
            case "[C" -> CppType.HeapRef.primArray(PrimitiveKind.CHAR, cap, borrow, allowNull);
            case "Ljava/util/List;", "Ljava/util/ArrayList;" ->
                    CppType.HeapRef.coreObj(
                            22, "babble::BabbleList", cap, borrow, allowNull, false, false);
            case "Ljava/util/Set;",
                    "Ljava/util/LinkedHashSet;",
                    "Ljava/util/SortedSet;",
                    "Ljava/util/NavigableSet;",
                    "Ljava/util/TreeSet;" ->
                    CppType.HeapRef.coreObj(
                            23, "babble::BabbleSet", cap, borrow, allowNull, false, false);
            case "Ljava/util/Map;",
                    "Ljava/util/LinkedHashMap;",
                    "Ljava/util/SortedMap;",
                    "Ljava/util/NavigableMap;",
                    "Ljava/util/TreeMap;" ->
                    CppType.HeapRef.coreObj(
                            24, "babble::BabbleMap", cap, borrow, allowNull, false, false);
            case "Ljava/util/Map$Entry;" ->
                    CppType.HeapRef.coreObj(
                            25, "babble::BabbleEntry", cap, borrow, allowNull, false, false);
            case "Lorg/babblelang/runtime/BabbleTuple;" ->
                    CppType.HeapRef.coreObj(
                            20, "babble::BabbleTuple", cap, borrow, allowNull, true, true);
            case "Lorg/babblelang/runtime/BabbleRange;",
                    "Lorg/babblelang/runtime/BabbleIntRange;",
                    "Lorg/babblelang/runtime/BabbleLongRange;",
                    "Lorg/babblelang/runtime/BabbleCharRange;",
                    "Lorg/babblelang/runtime/BabbleDoubleRange;",
                    "Lorg/babblelang/runtime/BabbleStringRange;",
                    "Lorg/babblelang/runtime/BabbleEnumRange;" ->
                    CppType.HeapRef.coreObj(
                            21, "babble::BabbleRange", cap, borrow, allowNull, true, true);
            case "Ljava/lang/Object;" -> ANY;
            default -> {
                if (nominalDesc.startsWith("[")) {
                    if (nominalDesc.startsWith("[L") && nominalDesc.endsWith(";")) {
                        CppType elem =
                                resolver.resolveByJvmDescriptor(
                                        nominalDesc.substring(1),
                                        Capability.CONST_SHARED,
                                        BorrowFlavor.NONE,
                                        false);
                        if (elem instanceof CppType.PodRecord pod) {
                            yield CppType.HeapRef.podArray(pod, cap, borrow, allowNull);
                        }
                    }
                    yield CppType.HeapRef.refArray(cap, borrow, allowNull);
                }
                CppType user = resolver.resolveByJvmDescriptor(nominalDesc, cap, borrow, allowNull);
                yield user != null ? user : ANY;
            }
        };
    }

    public static CppType parseRuntimeTypeDescriptor(String descriptor) {
        return parseRuntimeTypeDescriptor(
                descriptor, TypeResolver.NONE, Capability.CONST_SHARED, BorrowFlavor.NONE);
    }

    public static CppType parseRuntimeTypeDescriptor(
            String descriptor, TypeResolver resolver, Capability cap, BorrowFlavor borrow) {
        if (descriptor == null || descriptor.isEmpty()) {
            return null;
        }
        int first = descriptor.indexOf('|');
        int last = descriptor.lastIndexOf('|');
        String kind = first < 0 ? descriptor : descriptor.substring(0, first);
        String payload = (first >= 0 && last > first) ? descriptor.substring(last + 1) : "";
        return switch (kind) {
            case "null" -> UNIT;
            case "any" -> ANY_NON_NULL;
            case "nullable_any", "nothing" -> ANY;
            case "byte" -> new CppType.Scalar(PrimitiveKind.BYTE);
            case "short" -> new CppType.Scalar(PrimitiveKind.SHORT);
            case "int" -> new CppType.Scalar(PrimitiveKind.INT);
            case "long" -> new CppType.Scalar(PrimitiveKind.LONG);
            case "float" -> new CppType.Scalar(PrimitiveKind.FLOAT);
            case "double" -> new CppType.Scalar(PrimitiveKind.DOUBLE);
            case "bool" -> new CppType.Scalar(PrimitiveKind.BOOL);
            case "char" -> new CppType.Scalar(PrimitiveKind.CHAR);
            case "string" -> STR;
            case "exception" -> EXC;
            case "bounded" -> {
                int colon = payload.indexOf(':');
                String base = colon > 0 ? payload.substring(0, colon) : "int";
                yield parseRuntimeTypeDescriptor(base, resolver, cap, borrow);
            }
            case "union" -> parseUnion(payload, resolver, cap, borrow);
            case "babble", "instance" -> {
                String typeId = payload;
                int semi = typeId.indexOf(';');
                if (semi >= 0) {
                    typeId = typeId.substring(0, semi);
                }
                CppType user = resolver.resolveByTypeId(typeId, cap, borrow, false);
                yield user != null ? user : ANY_NON_NULL;
            }
            case "babble_array" -> {
                int sep = payload.indexOf(':');
                if (sep > 0) {
                    int dims = Integer.parseInt(payload.substring(0, sep));
                    String typeId = payload.substring(sep + 1);
                    if (dims == 1) {
                        CppType elemT =
                                resolver.resolveByTypeId(
                                        typeId, Capability.CONST_SHARED, BorrowFlavor.NONE, false);
                        if (elemT instanceof CppType.PodRecord pod) {
                            yield CppType.HeapRef.podArray(pod, cap, borrow, false);
                        }
                    }
                }
                yield CppType.HeapRef.refArray(cap, borrow, false);
            }
            case "array" -> {
                String elemDesc = decodeDesc(payload);
                CppType elemT =
                        parseRuntimeTypeDescriptor(
                                elemDesc, resolver, Capability.CONST_SHARED, BorrowFlavor.NONE);
                if (elemT instanceof CppType.Scalar sc && sc.kind().isPrimitive()) {
                    yield CppType.HeapRef.primArray(sc.kind(), cap, borrow, false);
                }
                if (elemT instanceof CppType.PodRecord pod) {
                    yield CppType.HeapRef.podArray(pod, cap, borrow, false);
                }
                yield CppType.HeapRef.refArray(cap, borrow, false);
            }
            case "list" ->
                    CppType.HeapRef.coreObj(
                            22, "babble::BabbleList", cap, borrow, false, false, false);
            case "set", "sortedset" ->
                    CppType.HeapRef.coreObj(
                            23, "babble::BabbleSet", cap, borrow, false, false, false);
            case "map", "sortedmap" ->
                    CppType.HeapRef.coreObj(
                            24, "babble::BabbleMap", cap, borrow, false, false, false);
            case "entry" ->
                    CppType.HeapRef.coreObj(
                            25, "babble::BabbleEntry", cap, borrow, false, false, false);
            case "tuple" ->
                    CppType.HeapRef.coreObj(
                            20, "babble::BabbleTuple", cap, borrow, false, true, true);
            case "range" ->
                    CppType.HeapRef.coreObj(
                            21, "babble::BabbleRange", cap, borrow, false, true, true);
            case "fn", "overload", "class", "module", "inter", "intersection" -> ANY_NON_NULL;
            case "java" -> parseJavaClassPayload(payload, resolver, cap, borrow);
            default -> ANY;
        };
    }

    private static CppType parseJavaClassPayload(
            String payload, TypeResolver resolver, Capability cap, BorrowFlavor borrow) {
        return switch (payload) {
            case "java.lang.String" -> STR;
            case "org.babblelang.runtime.jvm.BabbleException",
                    "java.lang.Throwable",
                    "java.lang.Exception",
                    "java.lang.RuntimeException",
                    "java.lang.ArithmeticException" ->
                    EXC;
            case "[B" -> CppType.HeapRef.primArray(PrimitiveKind.BYTE, cap, borrow, false);
            case "[S" -> CppType.HeapRef.primArray(PrimitiveKind.SHORT, cap, borrow, false);
            case "[I" -> CppType.HeapRef.primArray(PrimitiveKind.INT, cap, borrow, false);
            case "[J" -> CppType.HeapRef.primArray(PrimitiveKind.LONG, cap, borrow, false);
            case "[F" -> CppType.HeapRef.primArray(PrimitiveKind.FLOAT, cap, borrow, false);
            case "[D" -> CppType.HeapRef.primArray(PrimitiveKind.DOUBLE, cap, borrow, false);
            case "[Z" -> CppType.HeapRef.primArray(PrimitiveKind.BOOL, cap, borrow, false);
            case "[C" -> CppType.HeapRef.primArray(PrimitiveKind.CHAR, cap, borrow, false);
            case "java.util.List", "java.util.ArrayList" ->
                    CppType.HeapRef.coreObj(
                            22, "babble::BabbleList", cap, borrow, false, false, false);
            case "java.util.Set",
                    "java.util.LinkedHashSet",
                    "java.util.SortedSet",
                    "java.util.NavigableSet",
                    "java.util.TreeSet" ->
                    CppType.HeapRef.coreObj(
                            23, "babble::BabbleSet", cap, borrow, false, false, false);
            case "java.util.Map",
                    "java.util.LinkedHashMap",
                    "java.util.SortedMap",
                    "java.util.NavigableMap",
                    "java.util.TreeMap" ->
                    CppType.HeapRef.coreObj(
                            24, "babble::BabbleMap", cap, borrow, false, false, false);
            case "java.util.Map$Entry" ->
                    CppType.HeapRef.coreObj(
                            25, "babble::BabbleEntry", cap, borrow, false, false, false);
            case "org.babblelang.runtime.BabbleTuple", "org.babblelang.runtime.Tuple" ->
                    CppType.HeapRef.coreObj(
                            20, "babble::BabbleTuple", cap, borrow, false, true, true);
            case "org.babblelang.runtime.BabbleRange",
                    "org.babblelang.runtime.BabbleIntRange",
                    "org.babblelang.runtime.BabbleLongRange",
                    "org.babblelang.runtime.BabbleCharRange",
                    "org.babblelang.runtime.BabbleDoubleRange",
                    "org.babblelang.runtime.BabbleStringRange",
                    "org.babblelang.runtime.BabbleEnumRange" ->
                    CppType.HeapRef.coreObj(
                            21, "babble::BabbleRange", cap, borrow, false, true, true);
            default -> {
                if (payload.startsWith("[")) {
                    if (payload.startsWith("[L") && payload.endsWith(";")) {
                        String jvmDesc =
                                "L"
                                        + payload.substring(2, payload.length() - 1)
                                                .replace('.', '/')
                                        + ";";
                        CppType elem =
                                resolver.resolveByJvmDescriptor(
                                        jvmDesc, Capability.CONST_SHARED, BorrowFlavor.NONE, false);
                        if (elem instanceof CppType.PodRecord pod) {
                            yield CppType.HeapRef.podArray(pod, cap, borrow, false);
                        }
                    }
                    yield CppType.HeapRef.refArray(cap, borrow, false);
                }
                yield ANY_NON_NULL;
            }
        };
    }

    private static CppType parseUnion(
            String payload, TypeResolver resolver, Capability cap, BorrowFlavor borrow) {
        String[] parts = payload.split(",", -1);
        if (parts.length == 2) {
            String a = decodeDesc(parts[0]);
            String b = decodeDesc(parts[1]);
            String nonNullPart = null;
            if (a.startsWith("null|") || "null".equals(a)) {
                nonNullPart = b;
            } else if (b.startsWith("null|") || "null".equals(b)) {
                nonNullPart = a;
            }
            if (nonNullPart != null) {
                CppType inner = parseRuntimeTypeDescriptor(nonNullPart, resolver, cap, borrow);
                if (inner != null) {
                    return makeNullable(inner, resolver);
                }
            }
        }
        return ANY;
    }

    public static CppType makeNullable(CppType type) {
        return makeNullable(type, TypeResolver.NONE);
    }

    public static CppType makeNullable(CppType type, TypeResolver resolver) {
        return switch (type) {
            case CppType.Scalar s ->
                    s.kind() == PrimitiveKind.NONE ? UNIT : new CppType.OptScalar(s.kind());
            case CppType.OptScalar o -> o;
            case CppType.Str ignored -> STR_NULLABLE;
            case CppType.Exc ignored -> new CppType.Exc(true);
            case CppType.PodRecord pod ->
                    CppType.HeapRef.userType(
                            pod.runtimeTypeId(),
                            pod.babbleTypeId(),
                            pod.boxStructName(),
                            Capability.CONST_SHARED,
                            BorrowFlavor.NONE,
                            true,
                            true,
                            true);
            case CppType.HeapRef hr -> hr.asNullable(true);
            case CppType.AnyRef ignored -> ANY;
            case CppType.UnitType u -> u;
            case CppType.Unsupported u -> u;
        };
    }

    static String decodeDesc(String raw) {
        if (raw == null || raw.indexOf('%') < 0) {
            return raw == null ? "" : raw;
        }
        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }
}
