package org.babblelang.ir.hir;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Structural and semantic invariant verifier for {@link HirModule} (BIP014-I1).
 *
 * <p>Runs automatically whenever {@code babble.verify=true} (including all Maven compiled test
 * suites) after HIR construction and after every optimization pass.
 */
public final class HirVerifier {
    private HirVerifier() {}

    public static void verify(HirModule module) {
        if (module == null) {
            throw new IllegalStateException("HirVerifier: null HirModule");
        }
        verifyStatements(module, module.topLevelStatements(), false, 0);
        for (HirFunction fn : module.functions().values()) {
            for (HirParam param : fn.params()) {
                if (param.defaultValue() != null) {
                    verifyExpr(module, param.defaultValue(), true, 0);
                }
            }
            verifyStatements(module, fn.body(), true, 0);
        }
        for (HirClass cls : module.classes().values()) {
            for (HirParam param : cls.params()) {
                if (param.defaultValue() != null) {
                    verifyExpr(module, param.defaultValue(), false, 0);
                }
            }
            verifyStatements(module, cls.body(), false, 0);
            for (HirConstructor ctor : cls.constructors()) {
                for (HirParam param : ctor.params()) {
                    if (param.defaultValue() != null) {
                        verifyExpr(module, param.defaultValue(), false, 0);
                    }
                }
                verifyStatements(module, ctor.preDelegateBody(), false, 0);
                for (HirCallArg arg : ctor.delegateArgs()) {
                    verifyExpr(module, arg.value(), false, 0);
                }
                verifyStatements(module, ctor.body(), false, 0);
            }
            if (cls.staticBlock() != null) {
                verifyStatements(module, cls.staticBlock().body(), false, 0);
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            verifyStatements(module, iface.body(), false, 0);
            if (iface.staticBlock() != null) {
                verifyStatements(module, iface.staticBlock().body(), false, 0);
            }
        }
    }

    private static void verifyStatements(
            HirModule module, List<HirExpr> stmts, boolean inFunction, int loopDepth) {
        for (HirExpr stmt : stmts) {
            verifyExpr(module, stmt, inFunction, loopDepth);
        }
    }

    private static void verifyExpr(
            HirModule module, HirExpr expr, boolean inFunction, int loopDepth) {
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
                if (d.value() != null) {
                    verifyExpr(module, d.value(), inFunction, loopDepth);
                }
            }
            case HirExpr.VarAssign a -> {
                if (a.var() == null) {
                    throw new IllegalStateException("HirVerifier: null VarAssign var");
                }
                verifyExpr(module, a.value(), inFunction, loopDepth);
            }
            case HirExpr.NameAssign a -> verifyExpr(module, a.value(), inFunction, loopDepth);
            case HirExpr.ThisFieldInit a -> {
                verifyExpr(module, a.value(), inFunction, loopDepth);
                if (a.classId() >= 0 && module.clazz(a.classId()) == null) {
                    throw new IllegalStateException("HirVerifier: unknown classId " + a.classId());
                }
            }
            case HirExpr.ThisFieldAssign a -> {
                verifyExpr(module, a.receiver(), inFunction, loopDepth);
                verifyExpr(module, a.value(), inFunction, loopDepth);
                if (a.classId() >= 0 && module.clazz(a.classId()) == null) {
                    throw new IllegalStateException("HirVerifier: unknown classId " + a.classId());
                }
            }
            case HirExpr.JavaFieldAssign a -> {
                verifyExpr(module, a.receiver(), inFunction, loopDepth);
                verifyExpr(module, a.value(), inFunction, loopDepth);
            }
            case HirExpr.DynamicFieldAssign a -> {
                verifyExpr(module, a.receiver(), inFunction, loopDepth);
                verifyExpr(module, a.value(), inFunction, loopDepth);
            }
            case HirExpr.ThisFieldGet g -> {
                verifyExpr(module, g.receiver(), inFunction, loopDepth);
                if (g.classId() >= 0 && module.clazz(g.classId()) == null) {
                    throw new IllegalStateException("HirVerifier: unknown classId " + g.classId());
                }
            }
            case HirExpr.JavaFieldGet g -> verifyExpr(module, g.receiver(), inFunction, loopDepth);
            case HirExpr.ArrayCreate c -> verifyStatements(module, c.args(), inFunction, loopDepth);
            case HirExpr.ArrayOp op -> {
                verifyExpr(module, op.receiver(), inFunction, loopDepth);
                verifyStatements(module, op.args(), inFunction, loopDepth);
            }
            case HirExpr.ModuleExportGet g ->
                    verifyExpr(module, g.receiver(), inFunction, loopDepth);
            case HirExpr.DynamicSelect s -> verifyExpr(module, s.receiver(), inFunction, loopDepth);
            case HirExpr.Unary u -> verifyExpr(module, u.operand(), inFunction, loopDepth);
            case HirExpr.Binary b -> {
                verifyExpr(module, b.left(), inFunction, loopDepth);
                verifyExpr(module, b.right(), inFunction, loopDepth);
            }
            case HirExpr.Range r -> {
                verifyExpr(module, r.start(), inFunction, loopDepth);
                verifyExpr(module, r.end(), inFunction, loopDepth);
            }
            case HirExpr.Logic l -> {
                verifyExpr(module, l.left(), inFunction, loopDepth);
                verifyExpr(module, l.right(), inFunction, loopDepth);
            }
            case HirExpr.Is i -> verifyExpr(module, i.left(), inFunction, loopDepth);
            case HirExpr.As a -> verifyExpr(module, a.left(), inFunction, loopDepth);
            case HirExpr.NonNull n -> verifyExpr(module, n.operand(), inFunction, loopDepth);
            case HirExpr.SpreadAdapt s -> verifyExpr(module, s.value(), inFunction, loopDepth);
            case HirExpr.JavaSamAdapt j -> verifyExpr(module, j.value(), inFunction, loopDepth);
            case HirExpr.Block b -> verifyStatements(module, b.statements(), inFunction, loopDepth);
            case HirExpr.If i -> {
                verifyExpr(module, i.cond(), inFunction, loopDepth);
                verifyExpr(module, i.thenBranch(), inFunction, loopDepth);
                if (i.elseBranch() != null) {
                    verifyExpr(module, i.elseBranch(), inFunction, loopDepth);
                }
            }
            case HirExpr.Match m -> {
                if (m.scrutineeVar() == null) {
                    throw new IllegalStateException(
                            "HirVerifier: null Match scrutineeVar at line " + meta.line());
                }
                verifyExpr(module, m.scrutinee(), inFunction, loopDepth);
                for (HirExpr.MatchArm arm : m.arms()) {
                    verifyPattern(module, arm.pattern(), inFunction, loopDepth);
                    if (arm.guard() != null) {
                        verifyExpr(module, arm.guard(), inFunction, loopDepth);
                    }
                    verifyExpr(module, arm.body(), inFunction, loopDepth);
                }
                if (m.elseArm() != null) {
                    verifyExpr(module, m.elseArm().body(), inFunction, loopDepth);
                }
            }
            case HirExpr.While w -> {
                verifyExpr(module, w.cond(), inFunction, loopDepth);
                verifyExpr(module, w.body(), inFunction, loopDepth + 1);
            }
            case HirExpr.For f -> {
                if (f.countedRange() != null) {
                    verifyExpr(module, f.countedRange().start(), inFunction, loopDepth);
                    verifyExpr(module, f.countedRange().end(), inFunction, loopDepth);
                    if (f.countedRange().step() != null) {
                        verifyExpr(module, f.countedRange().step(), inFunction, loopDepth);
                    }
                } else {
                    verifyExpr(module, f.iterable(), inFunction, loopDepth);
                }
                verifyStatements(module, f.body(), inFunction, loopDepth + 1);
            }
            case HirExpr.Try t -> {
                if (t.catches().isEmpty() && !t.hasFinally()) {
                    throw new IllegalStateException(
                            "HirVerifier: try without catch or finally at line " + meta.line());
                }
                verifyStatements(module, t.tryBody(), inFunction, loopDepth);
                for (HirExpr.HirCatch cc : t.catches()) {
                    verifyStatements(module, cc.body(), inFunction, loopDepth);
                }
                verifyStatements(module, t.finallyBody(), inFunction, loopDepth);
            }
            case HirExpr.Break b -> {
                if (loopDepth <= 0) {
                    throw new IllegalStateException(
                            "HirVerifier: break outside loop at line " + meta.line());
                }
                if (b.value() != null) {
                    verifyExpr(module, b.value(), inFunction, loopDepth);
                }
            }
            case HirExpr.Continue c -> {
                if (loopDepth <= 0) {
                    throw new IllegalStateException(
                            "HirVerifier: continue outside loop at line " + meta.line());
                }
            }
            case HirExpr.Return r -> {
                if (!inFunction) {
                    throw new IllegalStateException(
                            "HirVerifier: return outside function at line " + meta.line());
                }
                verifyExpr(module, r.value(), inFunction, loopDepth);
            }
            case HirExpr.Throw th -> {
                if (th.value() == null) {
                    throw new IllegalStateException(
                            "HirVerifier: null Throw value at line " + meta.line());
                }
                verifyExpr(module, th.value(), inFunction, loopDepth);
            }
            case HirExpr.CoreCollectionCall c ->
                    verifyCallArgs(module, c.args(), inFunction, loopDepth);
            case HirExpr.SuperCall c -> verifyCallArgs(module, c.args(), inFunction, loopDepth);
            case HirExpr.SelfRecurseCall c -> {
                if (module.function(c.functionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown SelfRecurseCall functionId " + c.functionId());
                }
                verifyStatements(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.SelfTailCall c -> {
                // HirEmitter checks that it is in the body of function functionId.
                if (!inFunction || module.function(c.functionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: SelfTailCall outside of its function #"
                                    + c.functionId()
                                    + " at line "
                                    + meta.line());
                }
                verifyCallArgs(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.DirectBabbleCall c -> {
                if (c.externalTarget() == null && module.function(c.targetFunctionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown DirectBabbleCall targetFunctionId "
                                    + c.targetFunctionId());
                }
                verifyExpr(module, c.callee(), inFunction, loopDepth);
                verifyStatements(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.DirectStaticMethodCall c -> {
                if (c.externalTarget() == null && module.function(c.targetFunctionId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown DirectStaticMethodCall targetFunctionId "
                                    + c.targetFunctionId());
                }
                verifyExpr(module, c.receiver(), inFunction, loopDepth);
                verifyStatements(module, c.args(), inFunction, loopDepth);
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
                verifyExpr(module, c.receiver(), inFunction, loopDepth);
                verifyCallArgs(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.InterfaceCall c -> {
                verifyExpr(module, c.receiver(), inFunction, loopDepth);
                verifyStatements(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.JavaConstructorCall c -> {
                if (!c.pureStaticCallee() || c.callee() != null) {
                    verifyExpr(module, c.callee(), inFunction, loopDepth);
                }
                verifyStatements(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.JavaMethodCall c -> {
                verifyExpr(module, c.receiver(), inFunction, loopDepth);
                verifyStatements(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.CoreMethodCall c -> {
                verifyExpr(module, c.receiver(), inFunction, loopDepth);
                verifyStatements(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.SafeCall c -> {
                verifyExpr(module, c.receiver(), inFunction, loopDepth);
                verifyCallArgs(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.DynamicCall c -> {
                verifyExpr(module, c.callee(), inFunction, loopDepth);
                verifyCallArgs(module, c.args(), inFunction, loopDepth);
            }
            case HirExpr.MakeOverloadSet m ->
                    verifyStatements(module, m.operands(), inFunction, loopDepth);
            case HirExpr.OverloadSelect s -> verifyExpr(module, s.set(), inFunction, loopDepth);
            case HirExpr.OverloadDispatch d -> {
                verifyExpr(module, d.callee(), inFunction, loopDepth);
                verifyStatements(module, d.args(), inFunction, loopDepth);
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
            case HirExpr.TypeApply t -> verifyExpr(module, t.inner(), inFunction, loopDepth);
            case HirExpr.RecordNew r -> {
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
                verifyExpr(module, r.classRef(), inFunction, loopDepth);
                verifyStatements(module, r.args(), inFunction, loopDepth);
            }
            case HirExpr.RecordReuse r -> {
                if (r.classId() >= 0 && module.clazz(r.classId()) == null) {
                    throw new IllegalStateException(
                            "HirVerifier: unknown RecordReuse classId " + r.classId());
                }
                verifyExpr(module, r.target(), inFunction, loopDepth);
                verifyStatements(module, r.args(), inFunction, loopDepth);
            }
            case HirExpr.Move m -> verifyExpr(module, m.operand(), inFunction, loopDepth);
            case HirExpr.Freeze f -> verifyExpr(module, f.operand(), inFunction, loopDepth);
            case HirExpr.Literally l -> {
                if (l.meta().kind() != l.body().meta().kind()) {
                    throw new IllegalStateException(
                            "HirVerifier: literally kind "
                                    + l.meta().kind()
                                    + " differs from its body's "
                                    + l.body().meta().kind());
                }
                verifyExpr(module, l.body(), inFunction, loopDepth);
            }
            case HirExpr.Narrow n -> {
                if (n.narrowKind() == null) {
                    throw new IllegalStateException("HirVerifier: null Narrow kind");
                }
                verifyExpr(module, n.operand(), inFunction, loopDepth);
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
                verifyExpr(module, cv.operand(), inFunction, loopDepth);
                if (cv.meta().kind() != cv.targetKind()) {
                    throw new IllegalStateException(
                            "HirVerifier: Convert meta kind "
                                    + cv.meta().kind()
                                    + " != targetKind "
                                    + cv.targetKind());
                }
            }
            case HirExpr.Widen w -> {
                if (w.wideningRank() < 1 || w.wideningRank() > 5) {
                    throw new IllegalStateException(
                            "HirVerifier: invalid Widen rank " + w.wideningRank());
                }
                verifyExpr(module, w.operand(), inFunction, loopDepth);
            }
        }
    }

    private static void verifyPattern(
            HirModule module, HirPattern pattern, boolean inFunction, int loopDepth) {
        if (pattern == null) {
            throw new IllegalStateException("HirVerifier: null HirPattern");
        }
        switch (pattern) {
            case HirPattern.Const ignored -> {}
            case HirPattern.Wildcard ignored -> {}
            case HirPattern.TypeTest ignored -> {}
            case HirPattern.ValueExpr v -> verifyExpr(module, v.expr(), inFunction, loopDepth);
            case HirPattern.Bind b -> {
                if (b.inner() != null) {
                    verifyPattern(module, b.inner(), inFunction, loopDepth);
                }
            }
            case HirPattern.Or o -> {
                for (HirPattern alt : o.alternatives()) {
                    verifyPattern(module, alt, inFunction, loopDepth);
                }
            }
            case HirPattern.Relational r -> verifyExpr(module, r.rhs(), inFunction, loopDepth);
            case HirPattern.RangeTest r -> {
                verifyExpr(module, r.lo(), inFunction, loopDepth);
                verifyExpr(module, r.hi(), inFunction, loopDepth);
                if (r.step() != null) {
                    verifyExpr(module, r.step(), inFunction, loopDepth);
                }
            }
            case HirPattern.Membership m ->
                    verifyExpr(module, m.container(), inFunction, loopDepth);
            case HirPattern.RecordDestructure rd -> {
                for (HirPattern fp : rd.fieldPatterns()) {
                    verifyPattern(module, fp, inFunction, loopDepth);
                }
            }
            case HirPattern.SequenceDestructure sd -> {
                for (HirPattern ep : sd.elemPatterns()) {
                    verifyPattern(module, ep, inFunction, loopDepth);
                }
            }
        }
    }

    private static void verifyCallArgs(
            HirModule module, List<HirCallArg> args, boolean inFunction, int loopDepth) {
        for (HirCallArg arg : args) {
            verifyExpr(module, arg.value(), inFunction, loopDepth);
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
