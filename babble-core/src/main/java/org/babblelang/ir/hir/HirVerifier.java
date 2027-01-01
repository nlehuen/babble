package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;

/**
 * Structural and semantic invariant verifier for {@link HirModule} (BIP014-I1).
 *
 * <p>Runs automatically whenever {@code babble.verify=true} (including all Maven compiled test
 * suites) after HIR construction and after every optimization pass.
 */
public final class HirVerifier {
    private HirVerifier() {}

    private record VarTracker(Set<Integer> defined, List<HirExpr.VarRead> reads) {
        void recordDef(HirVar v) {
            if (defined != null && v != null) {
                defined.add(v.id());
            }
        }

        void recordRead(HirExpr.VarRead vr) {
            if (reads != null) {
                reads.add(vr);
            }
        }
    }

    public static void verify(HirModule module) {
        if (module == null) {
            throw new IllegalStateException("HirVerifier: null HirModule");
        }
        verifyStatements(module, module.topLevelStatements(), -1, 0, null);
        for (HirFunction fn : module.functions().values()) {
            Set<Integer> defined = new HashSet<>();
            List<HirExpr.VarRead> reads = new ArrayList<>();
            VarTracker paramTracker = new VarTracker(defined, null);
            for (HirParam param : fn.params()) {
                paramTracker.recordDef(param.var());
                if (param.defaultValue() != null) {
                    verifyExpr(module, param.defaultValue(), fn.id(), 0, paramTracker);
                }
            }
            verifyStatements(module, fn.body(), fn.id(), 0, new VarTracker(defined, reads));
            checkReadsDefined(reads, fn.id(), defined, "function " + fn.name());
        }
        for (HirClass cls : module.classes().values()) {
            Set<Integer> clsDefined = new HashSet<>();
            VarTracker clsTracker = new VarTracker(clsDefined, null);
            for (HirParam param : cls.params()) {
                clsTracker.recordDef(param.var());
                if (param.defaultValue() != null) {
                    verifyExpr(module, param.defaultValue(), -1, 0, clsTracker);
                }
            }
            verifyStatements(module, cls.body(), -1, 0, clsTracker);
            for (HirConstructor ctor : cls.constructors()) {
                Set<Integer> preDefined = new HashSet<>();
                VarTracker preTracker = new VarTracker(preDefined, null);
                for (HirParam param : ctor.params()) {
                    preTracker.recordDef(param.var());
                    if (param.defaultValue() != null) {
                        verifyExpr(module, param.defaultValue(), -1, 0, preTracker);
                    }
                }
                verifyStatements(module, ctor.preDelegateBody(), -1, 0, preTracker);
                List<HirExpr.VarRead> delegateReads = new ArrayList<>();
                VarTracker delegateTracker = new VarTracker(preDefined, delegateReads);
                for (HirCallArg arg : ctor.delegateArgs()) {
                    verifyExpr(module, arg.value(), -1, 0, delegateTracker);
                }
                String ctorLabel = cls.shape().name() + " constructor #" + ctor.index();
                checkReadsDefined(
                        delegateReads, ctor.ownerId(), preDefined, ctorLabel + " delegateArgs");
                Set<Integer> bodyDefined = new HashSet<>(preDefined);
                if (ctor.isPrimary()) {
                    bodyDefined.addAll(clsDefined);
                }
                List<HirExpr.VarRead> bodyReads = new ArrayList<>();
                verifyStatements(
                        module, ctor.body(), -1, 0, new VarTracker(bodyDefined, bodyReads));
                checkReadsDefined(bodyReads, ctor.ownerId(), bodyDefined, ctorLabel + " body");
            }
            if (cls.enumInfo() != null) {
                for (HirEnumInfo.HirEnumConstant c : cls.enumInfo().constants()) {
                    if (c.ordinal() < 0 || c.ordinal() >= cls.enumInfo().constants().size()) {
                        throw new IllegalStateException(
                                "HirVerifier: invalid enum constant ordinal "
                                        + c.ordinal()
                                        + " on "
                                        + cls.shape().name());
                    }
                    if (c.initExpr() != null) {
                        verifyExpr(module, c.initExpr(), -1, 0, null);
                    }
                }
            }
            if (cls.staticBlock() != null) {
                verifyStatements(module, cls.staticBlock().body(), -1, 0, null);
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            verifyStatements(module, iface.body(), -1, 0, null);
            if (iface.staticBlock() != null) {
                verifyStatements(module, iface.staticBlock().body(), -1, 0, null);
            }
        }
    }

    private static void checkReadsDefined(
            List<HirExpr.VarRead> reads, int ownerId, Set<Integer> defined, String context) {
        for (HirExpr.VarRead vr : reads) {
            HirVar v = vr.var();
            if (v != null
                    && v.ownerMethodId() == ownerId
                    && v.kind() == VariableKind.DEFINITION
                    && (!v.mayBeUndefined() || v.definitelyDefined())
                    && !defined.contains(v.id())) {
                throw new IllegalStateException(
                        "HirVerifier: VarRead of undefined local "
                                + v
                                + " in "
                                + context
                                + " at line "
                                + vr.meta().line());
            }
        }
    }

    private static void verifyStatements(
            HirModule module,
            List<HirExpr> stmts,
            int enclosingFunctionId,
            int loopDepth,
            VarTracker vars) {
        VarTracker reachable = vars;
        for (HirExpr stmt : stmts) {
            verifyExpr(module, stmt, enclosingFunctionId, loopDepth, reachable);
            reachable = after(stmt, reachable);
        }
    }

    /** What tracks the code after {@code done}: a pass may drop what only dead code reads. */
    private static VarTracker after(HirExpr done, VarTracker vars) {
        return vars != null && vars.reads() != null && HirJumps.always(done)
                ? new VarTracker(vars.defined(), null)
                : vars;
    }

    /** A constant folded to a {@code throw}, such as {@code 0 % 0}, has no value to convert. */
    private static boolean isPrimitiveOrJump(HirExpr operand) {
        return operand.meta().kind().isPrimitive() || HirJumps.always(operand);
    }

    private static void verifyExpr(
            HirModule module,
            HirExpr expr,
            int enclosingFunctionId,
            int loopDepth,
            VarTracker vars) {
        if (expr == null) {
            throw new IllegalStateException("HirVerifier: null HirExpr");
        }
        ExprMeta meta = expr.meta();
        if (meta == null) {
            throw new IllegalStateException("HirVerifier: null ExprMeta on " + expr);
        }
        switch (expr) {
            case HirExpr.Const c -> verifyConst(c);
            case HirExpr.CoreCollectionRef r -> {
                if (r.collectionKind() == null) {
                    throw new IllegalStateException("HirVerifier: null CoreCollectionRef kind");
                }
            }
            case HirExpr.VarRead v -> {
                if (v.var() == null) {
                    throw new IllegalStateException("HirVerifier: null VarRead var");
                }
                if (vars != null) {
                    vars.recordRead(v);
                }
            }
            case HirExpr.NameRead n -> {
                if (n.name() == null) {
                    throw new IllegalStateException("HirVerifier: null NameRead name");
                }
            }
            case HirExpr.ThisRef t -> {
                if (t.enclosingClassId() >= 0 && module.clazz(t.enclosingClassId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown enclosingClassId " + t.enclosingClassId());
                }
            }
            case HirExpr.Def d -> {
                if (vars != null) {
                    vars.recordDef(d.var());
                }
            }
            case HirExpr.VarAssign a -> {
                if (a.var() == null) {
                    throw new IllegalStateException("HirVerifier: null VarAssign var");
                }
                if (vars != null) {
                    vars.recordDef(a.var());
                }
            }
            case HirExpr.FieldSet s -> {
                switch (s.target()) {
                    case HirFieldTarget.ThisFieldInit a -> {
                        if (a.classId() >= 0 && module.clazz(a.classId()) == null) {
                            throw new IllegalStateException(
                                    "HirVerifier: unknown classId " + a.classId());
                        }
                    }
                    case HirFieldTarget.ThisField a -> {
                        if (a.classId() >= 0 && module.clazz(a.classId()) == null) {
                            throw new IllegalStateException(
                                    "HirVerifier: unknown classId " + a.classId());
                        }
                    }
                    case HirFieldTarget.JavaField ignored -> {
                        if (s.receiver() == null) {
                            throw new IllegalStateException("HirVerifier: null HirExpr");
                        }
                    }
                    case HirFieldTarget.DynamicMember ignored -> {}
                    case HirFieldTarget.ModuleExport ignored ->
                            throw new IllegalStateException(
                                    "HirVerifier: FieldSet cannot target ModuleExport");
                }
            }
            case HirExpr.FieldGet g -> {
                switch (g.target()) {
                    case HirFieldTarget.ThisField t -> {
                        if (t.classId() >= 0) {
                            HirClass cls = module.clazz(t.classId());
                            if (cls == null) {
                                throw new IllegalStateException(
                                        "HirVerifier: unknown classId " + t.classId());
                            }
                            if (t.immutableField()
                                    && t.memberIndex() >= 0
                                    && t.memberIndex() < cls.shape().memberCount()
                                    && !cls.shape().isValue()
                                    && cls.shape().isMutable(t.memberIndex())) {
                                throw new IllegalStateException(
                                        "HirVerifier: ThisFieldGet marks mutable field "
                                                + cls.shape().name()
                                                + "."
                                                + t.memberName()
                                                + " as immutableField");
                            }
                        }
                    }
                    case HirFieldTarget.JavaField ignored -> {
                        if (g.receiver() == null) {
                            throw new IllegalStateException("HirVerifier: null HirExpr");
                        }
                    }
                    case HirFieldTarget.ModuleExport ignored -> {}
                    case HirFieldTarget.DynamicMember ignored -> {}
                    case HirFieldTarget.ThisFieldInit ignored ->
                            throw new IllegalStateException(
                                    "HirVerifier: FieldGet cannot target ThisFieldInit");
                }
            }
            case HirExpr.Block b -> {
                verifyStatements(module, b.statements(), enclosingFunctionId, loopDepth, vars);
                return;
            }
            case HirExpr.Match m -> {
                if (m.scrutineeVar() == null) {
                    throw new IllegalStateException(
                            "HirVerifier: null Match scrutineeVar at line " + meta.line());
                }
                if (vars != null) {
                    vars.recordDef(m.scrutineeVar());
                }
                verifyExpr(module, m.scrutinee(), enclosingFunctionId, loopDepth, vars);
                VarTracker inArms = after(m.scrutinee(), vars);
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (arm == null) {
                        throw new IllegalStateException(
                                "HirVerifier: null MatchArm at line " + meta.line());
                    }
                    if (vars != null) {
                        for (HirVar bv : arm.boundVars()) {
                            vars.recordDef(bv);
                        }
                    }
                    verifyPattern(module, arm.pattern(), enclosingFunctionId, loopDepth, inArms);
                    if (arm.guard() != null) {
                        verifyExpr(module, arm.guard(), enclosingFunctionId, loopDepth, inArms);
                    }
                    verifyExpr(module, arm.body(), enclosingFunctionId, loopDepth, inArms);
                }
                if (m.elseArm() != null) {
                    if (vars != null) {
                        vars.recordDef(m.elseArm().var());
                    }
                    verifyExpr(module, m.elseArm().body(), enclosingFunctionId, loopDepth, inArms);
                }
                return;
            }
            case HirExpr.If i -> {
                verifyExpr(module, i.cond(), enclosingFunctionId, loopDepth, vars);
                VarTracker inBranches = after(i.cond(), vars);
                verifyExpr(module, i.thenBranch(), enclosingFunctionId, loopDepth, inBranches);
                if (i.elseBranch() != null) {
                    verifyExpr(module, i.elseBranch(), enclosingFunctionId, loopDepth, inBranches);
                }
                return;
            }
            case HirExpr.While w -> {
                verifyExpr(module, w.cond(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, w.body(), enclosingFunctionId, loopDepth + 1, vars);
                return;
            }
            case HirExpr.For f -> {
                if (vars != null) {
                    vars.recordDef(f.loopVar());
                }
                if (f.countedRange() != null) {
                    verifyExpr(
                            module, f.countedRange().start(), enclosingFunctionId, loopDepth, vars);
                    verifyExpr(
                            module, f.countedRange().end(), enclosingFunctionId, loopDepth, vars);
                    if (f.countedRange().step() != null) {
                        verifyExpr(
                                module,
                                f.countedRange().step(),
                                enclosingFunctionId,
                                loopDepth,
                                vars);
                    }
                } else {
                    verifyExpr(module, f.iterable(), enclosingFunctionId, loopDepth, vars);
                }
                verifyStatements(module, f.body(), enclosingFunctionId, loopDepth + 1, vars);
                return;
            }
            case HirExpr.Try t -> {
                if (t.catches().isEmpty() && !t.hasFinally()) {
                    throw new IllegalStateException(
                            "HirVerifier: try without catch or finally at line " + meta.line());
                }
                verifyStatements(module, t.tryBody(), enclosingFunctionId, loopDepth, vars);
                for (HirExpr.HirCatch cc : t.catches()) {
                    if (vars != null) {
                        vars.recordDef(cc.var());
                    }
                    verifyStatements(module, cc.body(), enclosingFunctionId, loopDepth, vars);
                }
                verifyStatements(module, t.finallyBody(), enclosingFunctionId, loopDepth, vars);
                return;
            }
            case HirExpr.Parallel p -> {
                for (HirExpr.ParallelBranch br : p.branches()) {
                    verifyExpr(module, br.value(), enclosingFunctionId, 0, vars);
                }
                for (HirExpr.ParallelBranch br : p.branches()) {
                    if (vars != null && br.target() != null) {
                        vars.recordDef(br.target());
                    }
                }
                if (p.hasJoin()) {
                    verifyStatements(module, p.joinBody(), enclosingFunctionId, loopDepth, vars);
                }
                return;
            }
            case HirExpr.Break b -> {
                if (loopDepth <= 0) {
                    throw new IllegalStateException(
                            "HirVerifier: break outside loop at line " + meta.line());
                }
            }
            case HirExpr.Continue c -> {
                if (loopDepth <= 0) {
                    throw new IllegalStateException(
                            "HirVerifier: continue outside loop at line " + meta.line());
                }
            }
            case HirExpr.Return r -> {
                if (enclosingFunctionId < 0) {
                    throw new IllegalStateException(
                            "HirVerifier: return outside function at line " + meta.line());
                }
                if (r.value() == null) {
                    throw new IllegalStateException("HirVerifier: null HirExpr");
                }
            }
            case HirExpr.Throw th -> {
                if (th.value() == null) {
                    throw new IllegalStateException(
                            "HirVerifier: null Throw value at line " + meta.line());
                }
            }
            case HirExpr.SelfTailCall c -> {
                if (enclosingFunctionId < 0
                        || c.functionId() != enclosingFunctionId
                        || module.function(c.functionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: SelfTailCall outside of its function #"
                                    + c.functionId()
                                    + " (enclosing #"
                                    + enclosingFunctionId
                                    + ") at line "
                                    + meta.line());
                }
            }
            case HirExpr.Call c -> {
                switch (c.target()) {
                    case HirCallTarget.SelfRecurse sr -> {
                        if (module.function(sr.functionId()) == null) {
                            throw new IllegalStateException(
                                    "HirVerifier: unknown SelfRecurseCall functionId "
                                            + sr.functionId());
                        }
                    }
                    case HirCallTarget.DirectBabble db -> {
                        if (db.externalTarget() == null
                                && module.function(db.targetFunctionId()) == null) {
                            throw new IllegalStateException(
                                    "HirVerifier: unknown DirectBabbleCall targetFunctionId "
                                            + db.targetFunctionId());
                        }
                        if (c.receiver() == null) {
                            throw new IllegalStateException("HirVerifier: null HirExpr");
                        }
                    }
                    case HirCallTarget.DirectStaticMethod ds -> {
                        if (ds.externalTarget() == null
                                && module.function(ds.targetFunctionId()) == null) {
                            throw new IllegalStateException(
                                    "HirVerifier: unknown DirectStaticMethodCall targetFunctionId "
                                            + ds.targetFunctionId());
                        }
                        if (c.receiver() == null) {
                            throw new IllegalStateException("HirVerifier: null HirExpr");
                        }
                    }
                    case HirCallTarget.DirectThisMethod dt -> {
                        if (dt.externalClassJvmName() == null) {
                            if (module.clazz(dt.classId()) == null) {
                                throw new IllegalStateException(
                                        "HirVerifier: unknown DirectThisMethodCall classId "
                                                + dt.classId());
                            }
                            if (module.function(dt.targetFunctionId()) == null) {
                                throw new IllegalStateException(
                                        "HirVerifier: unknown DirectThisMethodCall targetFunctionId "
                                                + dt.targetFunctionId());
                            }
                        } else if (dt.externalSignature() == null) {
                            throw new IllegalStateException(
                                    "HirVerifier: external DirectThisMethodCall missing signature for "
                                            + dt.memberName());
                        }
                    }
                    case HirCallTarget.JavaConstructor jc -> {
                        if (!jc.pureStaticCallee() && c.receiver() == null) {
                            throw new IllegalStateException("HirVerifier: null HirExpr");
                        }
                    }
                    case HirCallTarget.JavaMethod _ -> {
                        if (c.receiver() == null) {
                            throw new IllegalStateException("HirVerifier: null HirExpr");
                        }
                    }
                    case HirCallTarget.OverloadDispatch od -> {
                        for (HirExpr.OverloadBranch b : od.branches()) {
                            if (b.directFunctionId() >= 0
                                    && module.function(b.directFunctionId()) == null) {
                                throw new IllegalStateException(
                                        "HirVerifier: unknown OverloadBranch directFunctionId "
                                                + b.directFunctionId());
                            }
                        }
                    }
                    default -> {}
                }
            }
            case HirExpr.FunctionRef f -> {
                if (module.function(f.functionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown FunctionRef functionId " + f.functionId());
                }
            }
            case HirExpr.ClassExpr c -> {
                if (module.clazz(c.classId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown ClassExpr classId " + c.classId());
                }
            }
            case HirExpr.InterfaceExpr i -> {
                if (module.iface(i.interfaceId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown InterfaceExpr interfaceId " + i.interfaceId());
                }
            }
            case HirExpr.DirectNew r -> {
                if (r.ctorIndex() < 0) {
                    throw new IllegalStateException(
                            "HirVerifier: negative RecordNew ctorIndex " + r.ctorIndex());
                }
                if (r.classId() >= 0) {
                    HirClass cls = module.clazz(r.classId());
                    if (cls == null) {
                        throw new IllegalStateException(
                                "HirVerifier: unknown RecordNew classId " + r.classId());
                    }
                    if (!cls.isFastConstructor(r.ctorIndex())) {
                        throw new IllegalStateException(
                                "HirVerifier: non-fast RecordNew ctorIndex "
                                        + r.ctorIndex()
                                        + " on "
                                        + cls.shape().name());
                    }
                }
                if (r.classJvmName() == null) {
                    throw new IllegalStateException("HirVerifier: null RecordNew classJvmName");
                }
            }
            case HirExpr.RecordReuse r -> {
                if (r.classId() >= 0 && module.clazz(r.classId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown RecordReuse classId " + r.classId());
                }
            }
            case HirExpr.Literally l -> {
                if (l.meta().kind() != l.body().meta().kind()) {
                    throw new IllegalStateException(
                            "HirVerifier: literally kind "
                                    + l.meta().kind()
                                    + " differs from its body's "
                                    + l.body().meta().kind());
                }
            }
            case HirExpr.Annotation a -> {
                if (a.op() instanceof AnnotationOp.Narrow n) {
                    if (n.narrowKind() == null) {
                        throw new IllegalStateException("HirVerifier: null Narrow kind");
                    }
                    verifyExpr(module, a.operand(), enclosingFunctionId, loopDepth, vars);
                    PrimitiveKind opKind = a.operand().meta().kind();
                    if (a.meta().kind() != opKind && opKind != PrimitiveKind.NONE) {
                        throw new IllegalStateException(
                                "HirVerifier: Narrow kind mismatch "
                                        + a.meta().kind()
                                        + " vs "
                                        + opKind);
                    }
                    return;
                }
            }
            case HirExpr.Coerce c -> {
                switch (c.op()) {
                    case CoerceOp.Convert cv -> {
                        if (cv.targetKind() == null) {
                            throw new IllegalStateException("HirVerifier: null Convert targetKind");
                        }
                        verifyExpr(module, c.operand(), enclosingFunctionId, loopDepth, vars);
                        if (c.meta().kind() != cv.targetKind()) {
                            throw new IllegalStateException(
                                    "HirVerifier: Convert meta kind "
                                            + c.meta().kind()
                                            + " != targetKind "
                                            + cv.targetKind());
                        }
                        if (cv.isChecked()
                                && (!cv.targetKind().isPrimitive()
                                        || !isPrimitiveOrJump(c.operand()))) {
                            throw new IllegalStateException(
                                    "HirVerifier: checked Convert requires primitive operand &"
                                            + " target: "
                                            + c);
                        }
                        return;
                    }
                    case CoerceOp.ProvenConvert pv -> {
                        if (pv.targetKind() == null || !pv.targetKind().isPrimitive()) {
                            throw new IllegalStateException(
                                    "HirVerifier: ProvenConvert requires primitive targetKind: "
                                            + c);
                        }
                        verifyExpr(module, c.operand(), enclosingFunctionId, loopDepth, vars);
                        if (!isPrimitiveOrJump(c.operand())) {
                            throw new IllegalStateException(
                                    "HirVerifier: ProvenConvert requires primitive operand: " + c);
                        }
                        if (c.meta().kind() != pv.targetKind()) {
                            throw new IllegalStateException(
                                    "HirVerifier: ProvenConvert meta kind "
                                            + c.meta().kind()
                                            + " != targetKind "
                                            + pv.targetKind());
                        }
                        return;
                    }
                    case CoerceOp.Widen w -> {
                        if (w.wideningRank() < 1 || w.wideningRank() > 5) {
                            throw new IllegalStateException(
                                    "HirVerifier: invalid Widen rank " + w.wideningRank());
                        }
                    }
                    case CoerceOp.NonNull ignored -> {}
                    case CoerceOp.SpreadAdapt ignored -> {}
                    case CoerceOp.JavaSamAdapt ignored -> {}
                    case CoerceOp.BoxFlagSet b -> {
                        if (b.flagSet() == null) {
                            throw new IllegalStateException("HirVerifier: null BoxFlagSet meta");
                        }
                        verifyExpr(module, c.operand(), enclosingFunctionId, loopDepth, vars);
                        if (c.meta().kind() != PrimitiveKind.NONE) {
                            throw new IllegalStateException(
                                    "HirVerifier: BoxFlagSet must produce NONE, got "
                                            + c.meta().kind());
                        }
                        return;
                    }
                    case CoerceOp.UnboxFlagSet u -> {
                        if (u.flagSet() == null) {
                            throw new IllegalStateException("HirVerifier: null UnboxFlagSet meta");
                        }
                        verifyExpr(module, c.operand(), enclosingFunctionId, loopDepth, vars);
                        if (c.meta().kind() != u.flagSet().storageKind()) {
                            throw new IllegalStateException(
                                    "HirVerifier: UnboxFlagSet meta kind "
                                            + c.meta().kind()
                                            + " != storageKind "
                                            + u.flagSet().storageKind());
                        }
                        return;
                    }
                }
            }
            case HirExpr.EnumConstRef e -> {
                if (e.typeId() == null || e.constantName() == null || e.ordinal() < 0) {
                    throw new IllegalStateException("HirVerifier: invalid EnumConstRef " + e);
                }
            }
            case HirExpr.Intrinsic in -> {
                if (in.op() instanceof HirIntrinsic.IntParseFallback f) {
                    if (f.text() == null) {
                        throw new IllegalStateException("HirVerifier: null IntParseFallback text");
                    }
                } else if (in.op() instanceof HirIntrinsic.EnumOp e) {
                    if (e.op() == null || e.typeId() == null) {
                        throw new IllegalStateException("HirVerifier: invalid EnumOp " + in);
                    }
                }
            }
            default -> {}
        }
        VarTracker[] reachable = {vars};
        expr.forEachChild(child -> {
            verifyExpr(module, child, enclosingFunctionId, loopDepth, reachable[0]);
            reachable[0] = after(child, reachable[0]);
        });
    }

    private static void verifyPattern(
            HirModule module,
            HirPattern pattern,
            int enclosingFunctionId,
            int loopDepth,
            VarTracker vars) {
        if (pattern == null) {
            throw new IllegalStateException("HirVerifier: null HirPattern");
        }
        switch (pattern) {
            case HirPattern.BabbleEnumConst e -> {
                if (e.typeId() == null || e.constantName() == null || e.ordinal() < 0) {
                    throw new IllegalStateException("HirVerifier: invalid BabbleEnumConst " + e);
                }
            }
            case HirPattern.Bind b -> {
                if (vars != null) {
                    vars.recordDef(b.var());
                }
                if (b.inner() != null) {
                    verifyPattern(module, b.inner(), enclosingFunctionId, loopDepth, vars);
                }
            }
            case HirPattern.Or o -> {
                for (HirPattern alt : o.alternatives()) {
                    verifyPattern(module, alt, enclosingFunctionId, loopDepth, vars);
                }
            }
            case HirPattern.RecordDestructure rd -> {
                for (HirPattern fp : rd.fieldPatterns()) {
                    verifyPattern(module, fp, enclosingFunctionId, loopDepth, vars);
                }
            }
            case HirPattern.SequenceDestructure sd -> {
                if (vars != null) {
                    vars.recordDef(sd.restVar());
                }
                for (HirPattern ep : sd.elemPatterns()) {
                    verifyPattern(module, ep, enclosingFunctionId, loopDepth, vars);
                }
            }
            default ->
                    pattern.forEachChild(child ->
                            verifyExpr(module, child, enclosingFunctionId, loopDepth, vars));
        }
    }

    private static void verifyConst(HirExpr.Const c) {
        Object v = c.value();
        PrimitiveKind k = c.meta().kind();
        if (v == null && k != PrimitiveKind.NONE) {
            throw new IllegalStateException("HirVerifier: null Const has primitive kind " + k);
        }
        if (v instanceof String && k != PrimitiveKind.NONE) {
            throw new IllegalStateException("HirVerifier: String Const has primitive kind " + k);
        }
        Class<?> box = boxOf(k);
        if (v != null && box != null && v.getClass() != box) {
            // A folder that boxes a primitive constant as another class (an int Const holding a
            // Long) crashes the consumer that unboxes it (BIP032 round 16).
            throw new IllegalStateException(
                    "HirVerifier: "
                            + k
                            + " Const holds a "
                            + v.getClass().getSimpleName()
                            + ": "
                            + v);
        }
    }

    private static Class<?> boxOf(PrimitiveKind k) {
        return switch (k) {
            case BYTE -> Byte.class;
            case SHORT -> Short.class;
            case INT -> Integer.class;
            case LONG -> Long.class;
            case FLOAT16 -> org.babblelang.runtime.jvm.Float16.class;
            case BFLOAT16 -> org.babblelang.runtime.jvm.BFloat16.class;
            case FLOAT -> Float.class;
            case DOUBLE -> Double.class;
            case BOOL -> Boolean.class;
            case CHAR -> Character.class;
            case NONE -> null;
        };
    }
}
