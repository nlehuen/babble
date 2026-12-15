package org.babblelang.backend.nativecpp;

import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.backend.nativecpp.CppTypes.TypeResolver;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;

/**
 * Closed-world HIR expression type inference and non-nullability analysis for {@code BIP050} native
 * code generation, keeping {@link CppTypes} focused on {@link CppType} descriptors and layouts.
 */
final class CppExprTypeResolver {
    private CppExprTypeResolver() {}

    static CppType fromExpr(HirExpr expr, TypeResolver resolver) {
        if (expr == null) {
            return CppTypes.UNIT;
        }
        return switch (expr) {
            case HirExpr.Const c -> fromConst(c.value());
            case HirExpr.FunctionRef ignored -> CppTypes.ANY_NON_NULL;
            case HirExpr.MakeOverloadSet ignored -> CppTypes.ANY_NON_NULL;
            case HirExpr.ClassExpr ce ->
                    (ce.meta() != null
                                    && ce.meta().checkedType() != null
                                    && ce.meta().checkedType().startsWith("babble|"))
                            ? CppTypes.fromMeta(ce.meta(), resolver)
                            : CppTypes.ANY_NON_NULL;
            case HirExpr.InterfaceExpr ignored -> CppTypes.ANY_NON_NULL;
            case HirExpr.CoreCollectionRef ignored -> CppTypes.ANY_NON_NULL;
            case HirExpr.CoreExceptionRef ignored -> CppTypes.ANY_NON_NULL;
            case HirExpr.ArrayCreate ac -> {
                Capability acCap =
                        ac.meta() != null && ac.meta().frozen()
                                ? Capability.CONST_UNIQUE
                                : Capability.MUT_UNIQUE;
                if (("SIZE".equals(ac.kind().name())
                                && !(ac.elementType() instanceof HirArrayElementType.Primitive))
                        || (ac.meta() != null
                                && ac.meta().checkedType() != null
                                && ac.meta().checkedType().startsWith("array|"))) {
                    CppType byMeta = CppTypes.fromMeta(ac.meta(), resolver);
                    if (byMeta instanceof CppType.HeapRef mhr) {
                        yield mhr.withCapAndBorrow(acCap, BorrowFlavor.NONE);
                    }
                    yield CppType.HeapRef.refArray(acCap, BorrowFlavor.NONE, false);
                }
                yield CppTypes.arrayTypeForElement(
                        ac.elementType(), resolver, acCap, BorrowFlavor.NONE, false);
            }
            case HirExpr.ArrayOp ao -> resolveArrayOp(ao, resolver);
            case HirExpr.DirectNew dn -> {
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
                yield CppTypes.fromMeta(dn.meta(), resolver);
            }
            case HirExpr.RecordReuse rr -> {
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
                yield CppTypes.fromMeta(rr.meta(), resolver);
            }
            case HirExpr.EnumConstRef ecr -> {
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
                yield et != null ? et : CppTypes.fromMeta(ecr.meta(), resolver);
            }
            case HirExpr.VarRead vr -> {
                if (vr.meta() != null && vr.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(vr.meta().kind());
                }
                CppType vt = resolver.resolveLocalVar(vr.var());
                yield isConcreteType(vt) ? vt : CppTypes.fromMeta(vr.meta(), resolver);
            }
            case HirExpr.NameRead nr -> {
                if (nr.meta() != null && nr.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(nr.meta().kind());
                }
                CppType gt = resolver.resolveGlobalRead(nr.name());
                yield isConcreteType(gt) ? gt : CppTypes.fromMeta(nr.meta(), resolver);
            }
            case HirExpr.ModuleExportGet eg -> {
                if (eg.meta() != null && eg.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(eg.meta().kind());
                }
                CppType et = resolver.resolveModuleExportGet(eg);
                yield isConcreteType(et) ? et : CppTypes.fromMeta(eg.meta(), resolver);
            }
            case HirExpr.ThisRef tr -> {
                if (tr.var() != null) {
                    CppType vt = resolver.resolveLocalVar(tr.var());
                    if (isConcreteType(vt)) yield vt;
                }
                Capability tCap = resolver.resolveActiveThisCapability(tr);
                if (tr.enclosingClassId() >= 0
                        && (tr.meta() == null
                                || tr.meta().checkedType() == null
                                || !tr.meta().checkedType().startsWith("class|"))) {
                    CppType ct =
                            resolver.resolveClassInCurrentModule(
                                    tr.enclosingClassId(), tCap, BorrowFlavor.RAW_PTR, false);
                    if (ct != null) yield ct;
                }
                CppType byMeta = CppTypes.fromMeta(tr.meta(), resolver);
                if (byMeta instanceof CppType.HeapRef hr) {
                    yield hr.withCapAndBorrow(tCap, BorrowFlavor.RAW_PTR);
                }
                yield byMeta;
            }
            case HirExpr.ThisFieldGet fg -> {
                if (fg.meta() != null && fg.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(fg.meta().kind());
                }
                CppType ft = resolver.resolveFieldGet(fg);
                if (isConcreteType(ft)) {
                    yield fg.meta() != null && fg.meta().nonNull()
                            ? stripNullability(ft, resolver)
                            : ft;
                }
                yield CppTypes.fromMeta(fg.meta(), resolver);
            }
            case HirExpr.DynamicSelect ds -> {
                if (ds.meta() != null && ds.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(ds.meta().kind());
                }
                CppType dt = resolver.resolveDynamicSelect(ds);
                if (isConcreteType(dt)) {
                    yield (!ds.safe() && ds.meta() != null && ds.meta().nonNull())
                            ? stripNullability(dt, resolver)
                            : dt;
                }
                CppType byMeta = CppTypes.fromMeta(ds.meta(), resolver);
                yield ds.safe() ? CppTypes.makeNullable(byMeta, resolver) : byMeta;
            }
            case HirExpr.DirectBabbleCall dbc -> {
                if (dbc.meta() != null && dbc.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(dbc.meta().kind());
                }
                CppType rt = resolver.resolveDirectBabbleCall(dbc);
                yield isConcreteType(rt) ? rt : CppTypes.fromMeta(dbc.meta(), resolver);
            }
            case HirExpr.SelfRecurseCall src -> {
                if (src.meta() != null && src.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(src.meta().kind());
                }
                CppType rt = resolver.resolveFunctionInCurrentModule(src.functionId());
                if (rt instanceof CppType.UnitType) {
                    yield CppTypes.UNIT;
                }
                yield isConcreteType(rt) ? rt : CppTypes.fromMeta(src.meta(), resolver);
            }
            case HirExpr.DirectThisMethodCall mc -> {
                if (mc.meta() != null && mc.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(mc.meta().kind());
                }
                CppType rt = resolver.resolveDirectThisMethodCall(mc);
                yield isConcreteType(rt) ? rt : CppTypes.fromMeta(mc.meta(), resolver);
            }
            case HirExpr.DirectStaticMethodCall sc -> {
                if (sc.meta() != null && sc.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(sc.meta().kind());
                }
                CppType rt = resolver.resolveDirectStaticMethodCall(sc);
                yield isConcreteType(rt) ? rt : CppTypes.fromMeta(sc.meta(), resolver);
            }
            case HirExpr.InterfaceCall ic -> {
                if (ic.meta() != null && ic.meta().kind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(ic.meta().kind());
                }
                CppType rt = resolver.resolveInterfaceCall(ic);
                yield isConcreteType(rt) ? rt : CppTypes.fromMeta(ic.meta(), resolver);
            }
            case HirExpr.DynamicCall dc -> {
                Capability cap =
                        dc.meta() != null && dc.meta().frozen()
                                ? Capability.CONST_UNIQUE
                                : Capability.MUT_UNIQUE;
                CppType ctor = resolver.resolveDynamicCtorCall(dc, cap, BorrowFlavor.NONE, false);
                if (ctor != null) yield ctor;
                yield CppTypes.fromMeta(dc.meta(), resolver);
            }
            case HirExpr.Unary u ->
                    resolveUnaryType(u.op(), fromExpr(u.operand(), resolver), u.meta(), resolver);
            case HirExpr.Binary b ->
                    resolveBinaryType(
                            b.op(),
                            fromExpr(b.left(), resolver),
                            fromExpr(b.right(), resolver),
                            b.meta(),
                            resolver);
            case HirExpr.Logic ignored -> new CppType.Scalar(PrimitiveKind.BOOL);
            case HirExpr.Is ignored -> new CppType.Scalar(PrimitiveKind.BOOL);
            case HirExpr.As as -> {
                CppType opT = fromExpr(as.left(), resolver);
                boolean frozen = as.meta() != null && as.meta().frozen();
                Capability cap =
                        as.meta() != null && as.meta().unique()
                                ? (frozen ? Capability.CONST_UNIQUE : Capability.MUT_UNIQUE)
                                : (frozen ? Capability.CONST_SHARED : Capability.MUT_SHARED);
                BorrowFlavor borrow = BorrowFlavor.NONE;
                if (opT instanceof CppType.HeapRef srcHr && srcHr.cap().isBorrowed()) {
                    cap = frozen ? Capability.CONST_BORROWED : srcHr.cap();
                    borrow = BorrowFlavor.LOAN;
                }
                CppType target = CppTypes.fromMeta(as.meta(), resolver);
                if (!isConcreteType(target)
                        && as.targetDescriptor() != null
                        && !as.targetDescriptor().isEmpty()) {
                    CppType parsed =
                            CppTypes.parseRuntimeTypeDescriptor(
                                    as.targetDescriptor(), resolver, cap, borrow);
                    if (parsed != null && !(parsed instanceof CppType.Unsupported)) {
                        target = parsed;
                    }
                }
                if (target instanceof CppType.HeapRef dstHr && borrow == BorrowFlavor.LOAN) {
                    yield dstHr.withCapAndBorrow(cap, BorrowFlavor.LOAN);
                }
                yield target;
            }
            case HirExpr.NonNull nn -> {
                CppType opT = fromExpr(nn.operand(), resolver);
                CppType stripped = stripNullability(opT, resolver);
                if (isConcreteType(stripped)) yield stripped;
                yield stripNullability(CppTypes.fromMeta(nn.meta(), resolver), resolver);
            }
            case HirExpr.Throw ignored -> CppTypes.UNIT;
            case HirExpr.Return ignored -> CppTypes.UNIT;
            case HirExpr.Break ignored -> CppTypes.UNIT;
            case HirExpr.Continue ignored -> CppTypes.UNIT;
            case HirExpr.Move m -> fromExpr(m.operand(), resolver);
            case HirExpr.TypeApply t -> fromExpr(t.inner(), resolver);
            case HirExpr.Literally l -> fromExpr(l.body(), resolver);
            case HirExpr.Freeze f -> {
                CppType inner = fromExpr(f.operand(), resolver);
                if (inner instanceof CppType.HeapRef hr) {
                    yield hr.withCapAndBorrow(
                            hr.cap().isUnique() ? Capability.CONST_UNIQUE : Capability.CONST_SHARED,
                            hr.borrow());
                }
                yield inner;
            }
            case HirExpr.Narrow n -> {
                HirExpr inner = n.operand();
                while (inner instanceof HirExpr.Narrow nn) {
                    inner = nn.operand();
                }
                if (inner instanceof HirExpr.FunctionRef
                        || inner instanceof HirExpr.MakeOverloadSet
                        || inner instanceof HirExpr.ClassExpr
                        || inner instanceof HirExpr.InterfaceExpr) {
                    yield CppTypes.ANY_NON_NULL;
                }
                CppType byMeta = CppTypes.fromMeta(n.meta(), resolver);
                yield isConcreteType(byMeta) ? byMeta : fromExpr(n.operand(), resolver);
            }
            case HirExpr.Widen w -> {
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
            case HirExpr.Convert cv -> {
                if (cv.targetKind() != PrimitiveKind.NONE) {
                    yield new CppType.Scalar(cv.targetKind());
                }
                if (!cv.isChecked()) {
                    yield fromExpr(cv.operand(), resolver);
                }
                yield CppTypes.fromMeta(cv.meta(), resolver);
            }
            case HirExpr.ProvenConvert pv ->
                    pv.targetKind() != PrimitiveKind.NONE
                            ? new CppType.Scalar(pv.targetKind())
                            : fromExpr(pv.operand(), resolver);
            case HirExpr.Block b ->
                    b.statements().isEmpty()
                            ? CppTypes.UNIT
                            : fromExpr(b.statements().get(b.statements().size() - 1), resolver);
            case HirExpr.If i -> {
                if (i.elseBranch() == null) {
                    yield CppTypes.makeNullable(fromExpr(i.thenBranch(), resolver), resolver);
                }
                CppType tT = fromExpr(i.thenBranch(), resolver);
                CppType eT = fromExpr(i.elseBranch(), resolver);
                if (tT instanceof CppType.UnitType || isNullBranch(i.thenBranch())) {
                    yield isDivergingBranch(i.thenBranch())
                            ? eT
                            : CppTypes.makeNullable(eT, resolver);
                }
                if (eT instanceof CppType.UnitType || isNullBranch(i.elseBranch())) {
                    yield isDivergingBranch(i.elseBranch())
                            ? tT
                            : CppTypes.makeNullable(tT, resolver);
                }
                if (tT.equals(eT)) yield tT;
                CppType byMeta = CppTypes.fromMeta(i.meta(), resolver);
                yield isConcreteType(byMeta)
                        ? byMeta
                        : CppHirPredicates.unifyVarRepresentations(tT, eT, resolver);
            }
            case HirExpr.Match m -> resolveMatchType(m, resolver);
            case HirExpr.Try t -> resolveTryType(t, resolver);
            default -> CppTypes.fromMeta(expr.meta(), resolver);
        };
    }

    private static CppType resolveMatchType(HirExpr.Match m, TypeResolver resolver) {
        CppType byMeta = CppTypes.fromMeta(m.meta(), resolver);
        if (isConcreteType(byMeta)) {
            return byMeta;
        }
        CppType acc = null;
        for (HirExpr.MatchArm arm : m.arms()) {
            if (isDivergingBranch(arm.body())) continue;
            CppType at = fromExpr(arm.body(), resolver);
            acc = acc == null ? at : CppHirPredicates.unifyVarRepresentations(acc, at, resolver);
        }
        if (m.elseArm() != null) {
            if (!isDivergingBranch(m.elseArm().body())) {
                CppType et = fromExpr(m.elseArm().body(), resolver);
                acc =
                        acc == null
                                ? et
                                : CppHirPredicates.unifyVarRepresentations(acc, et, resolver);
            }
        } else if (acc != null && (m.meta() == null || !m.meta().nonNull())) {
            acc = CppTypes.makeNullable(acc, resolver);
        }
        return acc != null ? acc : byMeta;
    }

    private static CppType resolveTryType(HirExpr.Try t, TypeResolver resolver) {
        CppType byMeta = CppTypes.fromMeta(t.meta(), resolver);
        if (isConcreteType(byMeta)) {
            return byMeta;
        }
        CppType acc =
                t.tryBody().isEmpty()
                        ? CppTypes.UNIT
                        : fromExpr(t.tryBody().get(t.tryBody().size() - 1), resolver);
        for (HirExpr.HirCatch hc : t.catches()) {
            if (hc.body().isEmpty()) {
                acc = CppTypes.makeNullable(acc, resolver);
            } else if (!isDivergingBranch(hc.body().get(hc.body().size() - 1))) {
                CppType ct = fromExpr(hc.body().get(hc.body().size() - 1), resolver);
                acc = CppHirPredicates.unifyVarRepresentations(acc, ct, resolver);
            }
        }
        return acc;
    }

    static CppType resolveUnaryType(
            HirExpr.UnaryOp op, CppType operandT, ExprMeta meta, TypeResolver resolver) {
        if (op == HirExpr.UnaryOp.NOT) {
            return new CppType.Scalar(PrimitiveKind.BOOL);
        }
        if (meta != null && meta.kind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(meta.kind());
        }
        if (operandT instanceof CppType.Scalar sc && sc.kind().isNumeric()) {
            PrimitiveKind rk =
                    op == HirExpr.UnaryOp.BIT_NOT
                                    || sc.kind().numericRank() < PrimitiveKind.INT.numericRank()
                            ? (sc.kind() == PrimitiveKind.LONG
                                    ? PrimitiveKind.LONG
                                    : PrimitiveKind.INT)
                            : sc.kind();
            return new CppType.Scalar(rk);
        }
        CppType user = resolver.resolveUserUnaryOp(op, operandT);
        if (isConcreteType(user)) {
            return user;
        }
        return CppTypes.fromMeta(meta, resolver);
    }

    static CppType resolveBinaryType(
            HirExpr.BinaryOp op, CppType lhsT, CppType rhsT, ExprMeta meta, TypeResolver resolver) {
        if (op.isComparison() || op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
            return new CppType.Scalar(PrimitiveKind.BOOL);
        }
        if (meta != null && meta.kind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(meta.kind());
        }
        if (op == HirExpr.BinaryOp.ADD
                && ((meta != null && meta.stringType())
                        || lhsT instanceof CppType.Str
                        || rhsT instanceof CppType.Str)) {
            return CppTypes.STR;
        }
        boolean bothScalar =
                (lhsT instanceof CppType.Scalar || lhsT instanceof CppType.OptScalar)
                        && (rhsT instanceof CppType.Scalar || rhsT instanceof CppType.OptScalar);
        if (bothScalar) {
            PrimitiveKind kL =
                    lhsT instanceof CppType.Scalar s ? s.kind() : ((CppType.OptScalar) lhsT).kind();
            PrimitiveKind kR =
                    rhsT instanceof CppType.Scalar s ? s.kind() : ((CppType.OptScalar) rhsT).kind();
            PrimitiveKind rk =
                    op.isShift()
                            ? (kL == PrimitiveKind.LONG ? PrimitiveKind.LONG : PrimitiveKind.INT)
                            : PrimitiveKind.promoteNumeric(kL, kR);
            if (rk != PrimitiveKind.NONE) {
                return new CppType.Scalar(rk);
            }
        }
        CppType user = resolver.resolveUserBinaryOp(op, lhsT, rhsT);
        if (isConcreteType(user)) {
            return user;
        }
        return CppTypes.fromMeta(meta, resolver);
    }

    static HirExpr.BinaryOp compoundBinaryOp(String assignOp) {
        if (assignOp == null || "=".equals(assignOp)) {
            return null;
        }
        String op =
                assignOp.endsWith("=") && !assignOp.equals("==")
                        ? assignOp.substring(0, assignOp.length() - 1)
                        : assignOp;
        return switch (op) {
            case "+" -> HirExpr.BinaryOp.ADD;
            case "-" -> HirExpr.BinaryOp.SUB;
            case "*" -> HirExpr.BinaryOp.MUL;
            case "/" -> HirExpr.BinaryOp.DIV;
            case "//" -> HirExpr.BinaryOp.FLOOR_DIV;
            case "%" -> HirExpr.BinaryOp.MOD;
            case "&" -> HirExpr.BinaryOp.BIT_AND;
            case "|" -> HirExpr.BinaryOp.BIT_OR;
            case "^" -> HirExpr.BinaryOp.BIT_XOR;
            case "<<" -> HirExpr.BinaryOp.SHL;
            case ">>" -> HirExpr.BinaryOp.SHR;
            case ">>>" -> HirExpr.BinaryOp.USHR;
            default -> null;
        };
    }

    private static CppType resolveArrayOp(HirExpr.ArrayOp ao, TypeResolver resolver) {
        if (ao.kind() == LoweringTargets.ArrayOpKind.SIZE) {
            return new CppType.Scalar(PrimitiveKind.INT);
        }
        if (ao.kind() == LoweringTargets.ArrayOpKind.GET) {
            CppType recvT = fromExpr(ao.receiver(), resolver);
            if (recvT instanceof CppType.HeapRef hr) {
                if (hr.arrayElemKind().isPrimitive()) {
                    return new CppType.Scalar(hr.arrayElemKind());
                }
                if (hr.podArrayElem() != null) {
                    return hr.podArrayElem();
                }
            }
        }
        return CppTypes.fromMeta(ao.meta(), resolver);
    }

    private static CppType fromConst(Object val) {
        if (val == null) return CppTypes.UNIT;
        if (val instanceof Boolean) return new CppType.Scalar(PrimitiveKind.BOOL);
        if (val instanceof Byte) return new CppType.Scalar(PrimitiveKind.BYTE);
        if (val instanceof Short) return new CppType.Scalar(PrimitiveKind.SHORT);
        if (val instanceof Integer) return new CppType.Scalar(PrimitiveKind.INT);
        if (val instanceof Long) return new CppType.Scalar(PrimitiveKind.LONG);
        if (val instanceof Float) return new CppType.Scalar(PrimitiveKind.FLOAT);
        if (val instanceof Double) return new CppType.Scalar(PrimitiveKind.DOUBLE);
        if (val instanceof Character) return new CppType.Scalar(PrimitiveKind.CHAR);
        if (val instanceof String) return CppTypes.STR;
        return CppTypes.UNIT;
    }

    static CppType stripNullability(CppType type, TypeResolver resolver) {
        if (type == null) return CppTypes.ANY;
        return switch (type) {
            case CppType.OptScalar opt -> new CppType.Scalar(opt.kind());
            case CppType.OptPod optP -> optP.pod();
            case CppType.Str ignored -> CppTypes.STR;
            case CppType.Exc ignored -> CppTypes.EXC;
            case CppType.HeapRef hr -> {
                if (hr.babbleTypeId() != null) {
                    CppType unboxed =
                            resolver.resolveByTypeId(
                                    hr.babbleTypeId(), hr.cap(), hr.borrow(), false);
                    if (unboxed != null) yield unboxed;
                }
                yield hr.asNullable(false);
            }
            case CppType.AnyRef ignored -> CppTypes.ANY_NON_NULL;
            default -> type;
        };
    }

    static boolean isConcreteType(CppType t) {
        return t != null
                && !(t instanceof CppType.UnitType)
                && !(t instanceof CppType.Unsupported)
                && !(t instanceof CppType.AnyRef);
    }

    static boolean isTypeGuaranteedNonNull(CppType type) {
        if (type == null) return false;
        return switch (type) {
            case CppType.Scalar s -> s.kind() != PrimitiveKind.NONE;
            case CppType.PodRecord ignored -> true;
            case CppType.Str s -> !s.nullable();
            case CppType.Exc ex -> !ex.nullable();
            case CppType.HeapRef hr -> !hr.nullable() && !hr.isRawPointer();
            case CppType.AnyRef ar -> !ar.nullable();
            default -> false;
        };
    }

    static boolean exprGuaranteesNonNull(HirExpr e, TypeResolver resolver) {
        if (e == null) {
            return false;
        }
        if (e.meta() != null && e.meta().nonNull()) {
            return true;
        }
        return switch (e) {
            case HirExpr.Const c -> c.value() != null;
            case HirExpr.DirectNew ignored -> true;
            case HirExpr.RecordReuse ignored -> true;
            case HirExpr.ArrayCreate ignored -> true;
            case HirExpr.CoreCollectionCall ignored -> true;
            case HirExpr.Range ignored -> true;
            case HirExpr.EnumConstRef ignored -> true;
            case HirExpr.FunctionRef ignored -> true;
            case HirExpr.MakeOverloadSet ignored -> true;
            case HirExpr.ClassExpr ignored -> true;
            case HirExpr.InterfaceExpr ignored -> true;
            case HirExpr.CoreCollectionRef ignored -> true;
            case HirExpr.CoreExceptionRef ignored -> true;
            case HirExpr.Is ignored -> true;
            case HirExpr.Logic ignored -> true;
            case HirExpr.NonNull ignored -> true;
            case HirExpr.Return ignored -> true;
            case HirExpr.Throw ignored -> true;
            case HirExpr.Break ignored -> true;
            case HirExpr.Continue ignored -> true;
            case HirExpr.Block b ->
                    !b.statements().isEmpty()
                            && exprGuaranteesNonNull(
                                    b.statements().get(b.statements().size() - 1), resolver);
            case HirExpr.If i ->
                    i.elseBranch() != null
                            && exprGuaranteesNonNull(i.thenBranch(), resolver)
                            && exprGuaranteesNonNull(i.elseBranch(), resolver);
            case HirExpr.While w ->
                    isTrueConst(w.cond()) && allUnnestedBreaksNonNull(w.body(), resolver);
            case HirExpr.Match m ->
                    m.elseArm() != null
                            && exprGuaranteesNonNull(m.elseArm().body(), resolver)
                            && m.arms().stream()
                                    .allMatch(a -> exprGuaranteesNonNull(a.body(), resolver));
            case HirExpr.Try t ->
                    !t.tryBody().isEmpty()
                            && exprGuaranteesNonNull(
                                    t.tryBody().get(t.tryBody().size() - 1), resolver)
                            && t.catches().stream()
                                    .allMatch(c ->
                                            !c.body().isEmpty()
                                                    && exprGuaranteesNonNull(
                                                            c.body().get(c.body().size() - 1),
                                                            resolver));
            case HirExpr.Move m -> exprGuaranteesNonNull(m.operand(), resolver);
            case HirExpr.Freeze f -> exprGuaranteesNonNull(f.operand(), resolver);
            case HirExpr.TypeApply t -> exprGuaranteesNonNull(t.inner(), resolver);
            case HirExpr.Literally l -> exprGuaranteesNonNull(l.body(), resolver);
            case HirExpr.Widen w -> exprGuaranteesNonNull(w.operand(), resolver);
            case HirExpr.Narrow n ->
                    isTypeGuaranteedNonNull(CppTypes.fromMeta(n.meta(), resolver))
                            || exprGuaranteesNonNull(n.operand(), resolver);
            case HirExpr.Convert cv ->
                    cv.targetKind() != PrimitiveKind.NONE
                            || (!cv.isChecked() && exprGuaranteesNonNull(cv.operand(), resolver))
                            || isTypeGuaranteedNonNull(CppTypes.fromMeta(cv.meta(), resolver));
            case HirExpr.ProvenConvert pv ->
                    pv.targetKind() != PrimitiveKind.NONE
                            || exprGuaranteesNonNull(pv.operand(), resolver);
            case HirExpr.DirectBabbleCall ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.SelfRecurseCall ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.DirectThisMethodCall ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.DirectStaticMethodCall ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.InterfaceCall ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.ThisFieldGet ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.DynamicSelect ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.Binary ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.Unary ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            case HirExpr.ArrayOp ignored ->
                    resolver != TypeResolver.NONE && isTypeGuaranteedNonNull(fromExpr(e, resolver));
            default -> false;
        };
    }

    static boolean functionMayReturnNull(HirFunction fn, TypeResolver resolver) {
        if (fn.returnKind().isPrimitive()) {
            return false;
        }
        if (fn.body().isEmpty()) {
            return true;
        }
        for (HirExpr s : fn.body()) {
            if (CppHirPredicates.containsNullableReturn(s, resolver)) {
                return true;
            }
        }
        return !exprGuaranteesNonNull(fn.body().get(fn.body().size() - 1), resolver);
    }

    private static boolean isTrueConst(HirExpr e) {
        while (e instanceof HirExpr.Narrow n) e = n.operand();
        return e instanceof HirExpr.Const c && Boolean.TRUE.equals(c.value());
    }

    private static boolean allUnnestedBreaksNonNull(HirExpr e, TypeResolver resolver) {
        if (e == null) return true;
        return switch (e) {
            case HirExpr.While ignored -> true;
            case HirExpr.For ignored -> true;
            case HirExpr.Break b -> b.value() != null && exprGuaranteesNonNull(b.value(), resolver);
            case HirExpr.Block b ->
                    b.statements().stream().allMatch(s -> allUnnestedBreaksNonNull(s, resolver));
            case HirExpr.If i ->
                    allUnnestedBreaksNonNull(i.thenBranch(), resolver)
                            && allUnnestedBreaksNonNull(i.elseBranch(), resolver);
            case HirExpr.Match m ->
                    m.arms().stream().allMatch(a -> allUnnestedBreaksNonNull(a.body(), resolver))
                            && (m.elseArm() == null
                                    || allUnnestedBreaksNonNull(m.elseArm().body(), resolver));
            case HirExpr.Try t ->
                    t.tryBody().stream().allMatch(s -> allUnnestedBreaksNonNull(s, resolver))
                            && t.catches().stream()
                                    .allMatch(c ->
                                            c.body().stream()
                                                    .allMatch(s ->
                                                            allUnnestedBreaksNonNull(s, resolver)))
                            && t.finallyBody().stream()
                                    .allMatch(s -> allUnnestedBreaksNonNull(s, resolver));
            case HirExpr.Literally l -> allUnnestedBreaksNonNull(l.body(), resolver);
            default -> true;
        };
    }

    private static boolean isNullBranch(HirExpr e) {
        while (e instanceof HirExpr.Block b && b.statements().size() == 1) {
            e = b.statements().get(0);
        }
        while (e instanceof HirExpr.Narrow n) e = n.operand();
        return e instanceof HirExpr.Const c && c.value() == null;
    }

    private static boolean isDivergingBranch(HirExpr e) {
        while (e instanceof HirExpr.Block b && !b.statements().isEmpty()) {
            e = b.statements().get(b.statements().size() - 1);
        }
        return e instanceof HirExpr.Return
                || e instanceof HirExpr.Throw
                || e instanceof HirExpr.Break
                || e instanceof HirExpr.Continue;
    }

    static LoweringTargets.ArgumentBinding bindDynamicCallToTarget(
            HirFunction target,
            java.util.List<org.babblelang.ir.hir.HirCallArg> args,
            LoweringTargets.ArgumentBinding existing) {
        var params = target.params();
        int pCount = params.size();
        int restIdx = target.effectiveRestIndex();
        boolean isPackRest = target.packRestIndex() >= 0;
        if (existing != null) {
            int[] sMap = existing.paramToArg();
            int sRest = existing.restParam();
            if (sMap.length == pCount && sRest == restIdx) {
                return existing;
            }
            int[] paramToArg = new int[pCount];
            java.util.Arrays.fill(paramToArg, -1);
            if (restIdx < 0) {
                if (sRest >= 0 || sMap.length > pCount) {
                    return null;
                }
                System.arraycopy(sMap, 0, paramToArg, 0, sMap.length);
            } else {
                int sPosEnd = sRest >= 0 ? sRest : sMap.length;
                if (sPosEnd < restIdx) {
                    return null;
                }
                System.arraycopy(sMap, 0, paramToArg, 0, restIdx);
                java.util.List<Integer> rArgs = new java.util.ArrayList<>();
                java.util.List<Boolean> rSpreads = new java.util.ArrayList<>();
                for (int k = restIdx; k < sPosEnd; k++) {
                    if (sMap[k] >= 0) {
                        rArgs.add(sMap[k]);
                        rSpreads.add(false);
                    }
                }
                if (sRest >= 0) {
                    int[] eRest = existing.restArgs();
                    boolean[] eSpr = existing.restArgIsSpread();
                    for (int j = 0; j < eRest.length; j++) {
                        rArgs.add(eRest[j]);
                        rSpreads.add(j < eSpr.length && eSpr[j]);
                    }
                    for (int sKw = sRest + 1; sKw < sMap.length; sKw++) {
                        int ai = sMap[sKw];
                        if (ai < 0 || ai >= args.size()) continue;
                        String kw = args.get(ai).name();
                        int tFound = -1;
                        if (kw != null && !kw.isEmpty()) {
                            for (int p = restIdx + 1; p < pCount; p++) {
                                if (kw.equals(params.get(p).name())) {
                                    tFound = p;
                                    break;
                                }
                            }
                        }
                        if (tFound < 0) {
                            int cand = restIdx + (sKw - sRest);
                            if (cand > restIdx && cand < pCount && paramToArg[cand] < 0) {
                                tFound = cand;
                            }
                        }
                        if (tFound < 0 || paramToArg[tFound] >= 0) {
                            return null;
                        }
                        paramToArg[tFound] = ai;
                    }
                }
                int missingBits = computeMissingBitsOrFail(params, restIdx, paramToArg);
                if (missingBits == Integer.MIN_VALUE) {
                    return null;
                }
                int[] restArr = rArgs.stream().mapToInt(Integer::intValue).toArray();
                boolean[] sprArr = new boolean[rSpreads.size()];
                for (int j = 0; j < sprArr.length; j++) sprArr[j] = rSpreads.get(j);
                return new LoweringTargets.ArgumentBinding(
                        paramToArg,
                        args.size(),
                        existing.reordered(),
                        missingBits,
                        restIdx,
                        restArr,
                        sprArr,
                        PrimitiveKind.NONE,
                        null,
                        isPackRest);
            }
            int missingBits = computeMissingBitsOrFail(params, restIdx, paramToArg);
            if (missingBits == Integer.MIN_VALUE) {
                return null;
            }
            return new LoweringTargets.ArgumentBinding(
                    paramToArg,
                    args.size(),
                    existing.reordered(),
                    missingBits,
                    -1,
                    new int[0],
                    new boolean[0],
                    PrimitiveKind.NONE,
                    null,
                    false);
        }
        for (var p : params) {
            if (p.checkedType() != null && p.checkedType().startsWith("bounded|")) {
                return null;
            }
        }
        int[] paramToArg = new int[pCount];
        java.util.Arrays.fill(paramToArg, -1);
        java.util.List<Integer> restList = new java.util.ArrayList<>();
        int pos = 0;
        boolean reordered = false;
        for (int i = 0; i < args.size(); i++) {
            var ca = args.get(i);
            if (ca.spread()) {
                return null;
            }
            if (ca.name() != null && !ca.name().isEmpty()) {
                int found = -1;
                for (int p = 0; p < pCount; p++) {
                    if (p != restIdx && ca.name().equals(params.get(p).name())) {
                        found = p;
                        break;
                    }
                }
                if (found < 0 || paramToArg[found] >= 0) {
                    return null;
                }
                paramToArg[found] = i;
                if (found != i) {
                    reordered = true;
                }
            } else if (restIdx >= 0) {
                if (pos < restIdx) {
                    if (paramToArg[pos] >= 0) {
                        return null;
                    }
                    paramToArg[pos++] = i;
                } else {
                    restList.add(i);
                }
            } else {
                if (pos >= pCount || paramToArg[pos] >= 0) {
                    return null;
                }
                paramToArg[pos++] = i;
            }
        }
        int missingBits = computeMissingBitsOrFail(params, restIdx, paramToArg);
        if (missingBits == Integer.MIN_VALUE) {
            return null;
        }
        int[] restArgs = restList.stream().mapToInt(Integer::intValue).toArray();
        return new LoweringTargets.ArgumentBinding(
                paramToArg,
                args.size(),
                reordered,
                missingBits,
                restIdx,
                restArgs,
                new boolean[restArgs.length],
                PrimitiveKind.NONE,
                null,
                isPackRest);
    }

    private static int computeMissingBitsOrFail(
            java.util.List<org.babblelang.ir.hir.HirParam> params, int restIdx, int[] paramToArg) {
        int missingBits = 0;
        for (int p = 0; p < params.size(); p++) {
            if (p == restIdx) continue;
            if (paramToArg[p] < 0) {
                if (params.get(p).defaultValue() == null) {
                    return Integer.MIN_VALUE;
                }
                if (p < 32) {
                    missingBits |= (1 << p);
                }
            }
        }
        return missingBits;
    }
}
