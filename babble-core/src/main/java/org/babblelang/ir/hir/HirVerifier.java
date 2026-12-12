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
        for (HirExpr stmt : stmts) {
            verifyExpr(module, stmt, enclosingFunctionId, loopDepth, vars);
        }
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
            case HirExpr.IntParseFallback f -> {
                if (f.text() == null) {
                    throw new IllegalStateException("HirVerifier: null IntParseFallback text");
                }
            }
            case HirExpr.CoreCollectionRef r -> {
                if (r.collectionKind() == null) {
                    throw new IllegalStateException("HirVerifier: null CoreCollectionRef kind");
                }
            }
            case HirExpr.CoreExceptionRef r -> {}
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
            case HirExpr.RecurseRef r -> {}
            case HirExpr.Def d -> {
                if (vars != null) {
                    vars.recordDef(d.var());
                }
                if (d.value() != null) {
                    verifyExpr(module, d.value(), enclosingFunctionId, loopDepth, vars);
                }
            }
            case HirExpr.VarAssign a -> {
                if (a.var() == null) {
                    throw new IllegalStateException("HirVerifier: null VarAssign var");
                }
                if (vars != null) {
                    vars.recordDef(a.var());
                }
                verifyExpr(module, a.value(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.NameAssign a ->
                    verifyExpr(module, a.value(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.ThisFieldInit a -> {
                verifyExpr(module, a.value(), enclosingFunctionId, loopDepth, vars);
                if (a.classId() >= 0 && module.clazz(a.classId()) == null) {
                    throw new IllegalStateException("HirVerifier: unknown classId " + a.classId());
                }
            }
            case HirExpr.ThisFieldAssign a -> {
                verifyExpr(module, a.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, a.value(), enclosingFunctionId, loopDepth, vars);
                if (a.classId() >= 0 && module.clazz(a.classId()) == null) {
                    throw new IllegalStateException("HirVerifier: unknown classId " + a.classId());
                }
            }
            case HirExpr.JavaFieldAssign a -> {
                verifyExpr(module, a.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, a.value(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.DynamicFieldAssign a -> {
                verifyExpr(module, a.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, a.value(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.ThisFieldGet g -> {
                verifyExpr(module, g.receiver(), enclosingFunctionId, loopDepth, vars);
                if (g.classId() >= 0) {
                    HirClass cls = module.clazz(g.classId());
                    if (cls == null) {
                        throw new IllegalStateException(
                                "HirVerifier: unknown classId " + g.classId());
                    }
                    if (g.immutableField()
                            && g.memberIndex() >= 0
                            && g.memberIndex() < cls.shape().memberCount()
                            && !cls.shape().isValue()
                            && cls.shape().isMutable(g.memberIndex())) {
                        throw new IllegalStateException(
                                "HirVerifier: ThisFieldGet marks mutable field "
                                        + cls.shape().name()
                                        + "."
                                        + g.memberName()
                                        + " as immutableField");
                    }
                }
            }
            case HirExpr.JavaFieldGet g ->
                    verifyExpr(module, g.receiver(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.ArrayCreate c ->
                    verifyStatements(module, c.args(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.ArrayOp op -> {
                verifyExpr(module, op.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, op.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.ModuleExportGet g ->
                    verifyExpr(module, g.receiver(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.DynamicSelect s ->
                    verifyExpr(module, s.receiver(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.Unary u ->
                    verifyExpr(module, u.operand(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.Binary b -> {
                verifyExpr(module, b.left(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, b.right(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.Range r -> {
                verifyExpr(module, r.start(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, r.end(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.Logic l -> {
                verifyExpr(module, l.left(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, l.right(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.Is i -> verifyExpr(module, i.left(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.As a -> verifyExpr(module, a.left(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.NonNull n ->
                    verifyExpr(module, n.operand(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.SpreadAdapt s ->
                    verifyExpr(module, s.value(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.JavaSamAdapt j ->
                    verifyExpr(module, j.value(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.Block b ->
                    verifyStatements(module, b.statements(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.If i -> {
                verifyExpr(module, i.cond(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, i.thenBranch(), enclosingFunctionId, loopDepth, vars);
                if (i.elseBranch() != null) {
                    verifyExpr(module, i.elseBranch(), enclosingFunctionId, loopDepth, vars);
                }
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
                    verifyPattern(module, arm.pattern(), enclosingFunctionId, loopDepth, vars);
                    if (arm.guard() != null) {
                        verifyExpr(module, arm.guard(), enclosingFunctionId, loopDepth, vars);
                    }
                    verifyExpr(module, arm.body(), enclosingFunctionId, loopDepth, vars);
                }
                if (m.elseArm() != null) {
                    if (vars != null) {
                        vars.recordDef(m.elseArm().var());
                    }
                    verifyExpr(module, m.elseArm().body(), enclosingFunctionId, loopDepth, vars);
                }
            }
            case HirExpr.While w -> {
                verifyExpr(module, w.cond(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, w.body(), enclosingFunctionId, loopDepth + 1, vars);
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
            }
            case HirExpr.Break b -> {
                if (loopDepth <= 0) {
                    throw new IllegalStateException(
                            "HirVerifier: break outside loop at line " + meta.line());
                }
                if (b.value() != null) {
                    verifyExpr(module, b.value(), enclosingFunctionId, loopDepth, vars);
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
                verifyExpr(module, r.value(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.Throw th -> {
                if (th.value() == null) {
                    throw new IllegalStateException(
                            "HirVerifier: null Throw value at line " + meta.line());
                }
                verifyExpr(module, th.value(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.CoreCollectionCall c ->
                    verifyCallArgs(module, c.args(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.SuperCall c ->
                    verifyCallArgs(module, c.args(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.SelfRecurseCall c -> {
                if (module.function(c.functionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown SelfRecurseCall functionId " + c.functionId());
                }
                verifyStatements(module, c.args(), enclosingFunctionId, loopDepth, vars);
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
                verifyCallArgs(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.DirectBabbleCall c -> {
                if (c.externalTarget() == null && module.function(c.targetFunctionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown DirectBabbleCall targetFunctionId "
                                    + c.targetFunctionId());
                }
                verifyExpr(module, c.callee(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.DirectStaticMethodCall c -> {
                if (c.externalTarget() == null && module.function(c.targetFunctionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown DirectStaticMethodCall targetFunctionId "
                                    + c.targetFunctionId());
                }
                verifyExpr(module, c.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.DirectThisMethodCall c -> {
                if (c.externalClassJvmName() == null) {
                    if (module.clazz(c.classId()) == null) {
                        throw new IllegalStateException(
                                "HirVerifier: unknown DirectThisMethodCall classId " + c.classId());
                    }
                    if (module.function(c.targetFunctionId()) == null) {
                        throw new IllegalStateException(
                                "HirVerifier: unknown DirectThisMethodCall targetFunctionId "
                                        + c.targetFunctionId());
                    }
                } else if (c.externalSignature() == null) {
                    throw new IllegalStateException(
                            "HirVerifier: external DirectThisMethodCall missing signature for "
                                    + c.memberName());
                }
                verifyExpr(module, c.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyCallArgs(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.InterfaceCall c -> {
                verifyExpr(module, c.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.JavaConstructorCall c -> {
                if (!c.pureStaticCallee() || c.callee() != null) {
                    verifyExpr(module, c.callee(), enclosingFunctionId, loopDepth, vars);
                }
                verifyStatements(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.JavaMethodCall c -> {
                verifyExpr(module, c.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.CoreMethodCall c -> {
                verifyExpr(module, c.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.SafeCall c -> {
                verifyExpr(module, c.receiver(), enclosingFunctionId, loopDepth, vars);
                verifyCallArgs(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.DynamicCall c -> {
                verifyExpr(module, c.callee(), enclosingFunctionId, loopDepth, vars);
                verifyCallArgs(module, c.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.MakeOverloadSet m ->
                    verifyStatements(module, m.operands(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.OverloadSelect s ->
                    verifyExpr(module, s.set(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.OverloadDispatch d -> {
                verifyExpr(module, d.callee(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, d.args(), enclosingFunctionId, loopDepth, vars);
                for (HirExpr.OverloadBranch b : d.branches()) {
                    if (b.directFunctionId() >= 0
                            && module.function(b.directFunctionId()) == null) {
                        throw new IllegalStateException(
                                "HirVerifier: unknown OverloadBranch directFunctionId "
                                        + b.directFunctionId());
                    }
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
            case HirExpr.TypeApply t ->
                    verifyExpr(module, t.inner(), enclosingFunctionId, loopDepth, vars);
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
                verifyExpr(module, r.classRef(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, r.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.RecordReuse r -> {
                if (r.classId() >= 0 && module.clazz(r.classId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown RecordReuse classId " + r.classId());
                }
                verifyExpr(module, r.target(), enclosingFunctionId, loopDepth, vars);
                verifyStatements(module, r.args(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.ReturnFields rf -> {
                if (enclosingFunctionId < 0) {
                    throw new IllegalStateException(
                            "HirVerifier: ReturnFields outside function at line " + meta.line());
                }
                HirFunction enclosing = module.function(enclosingFunctionId);
                PrimitiveKind[] expectedKinds =
                        enclosing != null ? enclosing.returnFieldKinds() : null;
                if (expectedKinds == null) {
                    throw new IllegalStateException(
                            "HirVerifier: ReturnFields in non-multi-value function #"
                                    + enclosingFunctionId);
                }
                if (rf.fields().size() != expectedKinds.length) {
                    throw new IllegalStateException(
                            "HirVerifier: ReturnFields count "
                                    + rf.fields().size()
                                    + " != returnFieldKinds.length "
                                    + expectedKinds.length);
                }
                for (int i = 0; i < rf.fields().size(); i++) {
                    HirExpr f = rf.fields().get(i);
                    verifyExpr(module, f, enclosingFunctionId, loopDepth, vars);
                    PrimitiveKind fk = f.meta().kind();
                    if (fk != expectedKinds[i] && fk != PrimitiveKind.NONE) {
                        throw new IllegalStateException(
                                "HirVerifier: ReturnFields["
                                        + i
                                        + "] kind "
                                        + fk
                                        + " != expected "
                                        + expectedKinds[i]);
                    }
                }
            }
            case HirExpr.UnpackCall uc -> {
                if (uc.targets().isEmpty()) {
                    throw new IllegalStateException(
                            "HirVerifier: UnpackCall with empty targets at line " + meta.line());
                }
                for (HirVar t : uc.targets()) {
                    if (t == null) {
                        throw new IllegalStateException("HirVerifier: null UnpackCall target");
                    }
                    if (vars != null) {
                        vars.recordDef(t);
                    }
                }
                HirExpr call = uc.call();
                if (!(call instanceof HirExpr.DirectBabbleCall
                        || call instanceof HirExpr.DirectStaticMethodCall
                        || call instanceof HirExpr.DirectThisMethodCall
                        || call instanceof HirExpr.InterfaceCall)) {
                    throw new IllegalStateException(
                            "HirVerifier: invalid UnpackCall callee node "
                                    + (call != null ? call.getClass().getSimpleName() : "null"));
                }
                verifyExpr(module, call, enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.Move m ->
                    verifyExpr(module, m.operand(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.Freeze f ->
                    verifyExpr(module, f.operand(), enclosingFunctionId, loopDepth, vars);
            case HirExpr.Literally l -> {
                if (l.meta().kind() != l.body().meta().kind()) {
                    throw new IllegalStateException(
                            "HirVerifier: literally kind "
                                    + l.meta().kind()
                                    + " differs from its body's "
                                    + l.body().meta().kind());
                }
                verifyExpr(module, l.body(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.Narrow n -> {
                if (n.narrowKind() == null) {
                    throw new IllegalStateException("HirVerifier: null Narrow kind");
                }
                verifyExpr(module, n.operand(), enclosingFunctionId, loopDepth, vars);
                PrimitiveKind opKind = n.operand().meta().kind();
                if (n.meta().kind() != opKind && opKind != PrimitiveKind.NONE) {
                    throw new IllegalStateException(
                            "HirVerifier: Narrow kind mismatch "
                                    + n.meta().kind()
                                    + " vs "
                                    + opKind);
                }
            }
            case HirExpr.Convert cv -> {
                if (cv.targetKind() == null) {
                    throw new IllegalStateException("HirVerifier: null Convert targetKind");
                }
                verifyExpr(module, cv.operand(), enclosingFunctionId, loopDepth, vars);
                if (cv.meta().kind() != cv.targetKind()) {
                    throw new IllegalStateException(
                            "HirVerifier: Convert meta kind "
                                    + cv.meta().kind()
                                    + " != targetKind "
                                    + cv.targetKind());
                }
                if (cv.isChecked()
                        && (!cv.targetKind().isPrimitive()
                                || !cv.operand().meta().kind().isPrimitive())) {
                    throw new IllegalStateException(
                            "HirVerifier: checked Convert requires primitive operand & target: "
                                    + cv);
                }
            }
            case HirExpr.ProvenConvert pv -> {
                if (pv.targetKind() == null || !pv.targetKind().isPrimitive()) {
                    throw new IllegalStateException(
                            "HirVerifier: ProvenConvert requires primitive targetKind: " + pv);
                }
                verifyExpr(module, pv.operand(), enclosingFunctionId, loopDepth, vars);
                if (!pv.operand().meta().kind().isPrimitive()) {
                    throw new IllegalStateException(
                            "HirVerifier: ProvenConvert requires primitive operand: " + pv);
                }
                if (pv.meta().kind() != pv.targetKind()) {
                    throw new IllegalStateException(
                            "HirVerifier: ProvenConvert meta kind "
                                    + pv.meta().kind()
                                    + " != targetKind "
                                    + pv.targetKind());
                }
            }
            case HirExpr.Widen w -> {
                if (w.wideningRank() < 1 || w.wideningRank() > 5) {
                    throw new IllegalStateException(
                            "HirVerifier: invalid Widen rank " + w.wideningRank());
                }
                verifyExpr(module, w.operand(), enclosingFunctionId, loopDepth, vars);
            }
            case HirExpr.EnumConstRef e -> {
                if (e.typeId() == null || e.constantName() == null || e.ordinal() < 0) {
                    throw new IllegalStateException("HirVerifier: invalid EnumConstRef " + e);
                }
                if (e.receiver() != null) {
                    verifyExpr(module, e.receiver(), enclosingFunctionId, loopDepth, vars);
                }
            }
            case HirExpr.EnumOp e -> {
                if (e.op() == null || e.typeId() == null) {
                    throw new IllegalStateException("HirVerifier: invalid EnumOp " + e);
                }
                verifyExpr(module, e.receiver(), enclosingFunctionId, loopDepth, vars);
                if (e.arg() != null) {
                    verifyExpr(module, e.arg(), enclosingFunctionId, loopDepth, vars);
                }
            }
        }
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
            case HirPattern.Const ignored -> {}
            case HirPattern.BabbleEnumConst e -> {
                if (e.typeId() == null || e.constantName() == null || e.ordinal() < 0) {
                    throw new IllegalStateException("HirVerifier: invalid BabbleEnumConst " + e);
                }
            }
            case HirPattern.Wildcard ignored -> {}
            case HirPattern.TypeTest ignored -> {}
            case HirPattern.ValueExpr v ->
                    verifyExpr(module, v.expr(), enclosingFunctionId, loopDepth, vars);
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
            case HirPattern.Relational r ->
                    verifyExpr(module, r.rhs(), enclosingFunctionId, loopDepth, vars);
            case HirPattern.RangeTest r -> {
                verifyExpr(module, r.lo(), enclosingFunctionId, loopDepth, vars);
                verifyExpr(module, r.hi(), enclosingFunctionId, loopDepth, vars);
                if (r.step() != null) {
                    verifyExpr(module, r.step(), enclosingFunctionId, loopDepth, vars);
                }
            }
            case HirPattern.Membership m ->
                    verifyExpr(module, m.container(), enclosingFunctionId, loopDepth, vars);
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
        }
    }

    private static void verifyCallArgs(
            HirModule module,
            List<HirCallArg> args,
            int enclosingFunctionId,
            int loopDepth,
            VarTracker vars) {
        for (HirCallArg arg : args) {
            verifyExpr(module, arg.value(), enclosingFunctionId, loopDepth, vars);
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
            case FLOAT -> Float.class;
            case DOUBLE -> Double.class;
            case BOOL -> Boolean.class;
            case CHAR -> Character.class;
            case NONE -> null;
        };
    }
}
