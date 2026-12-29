package org.babblelang.analysis.lowering;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;

/**
 * AST-free static bug-pattern and control-flow hazard analyzer over {@link TypedProgramTree}
 * ({@code BIP066-I3}):
 *
 * <ul>
 *   <li>{@code E0314} ({@code DeadException}): exception ({@link Throwable}) constructed and
 *       discarded without {@code throw} or {@code discard(...)}.
 *   <li>{@code W0013} ({@code IdentityBinaryExpression}, {@code SelfComparison}, {@code
 *       SelfEquals}, {@code SelfAssignment}): identical pure non-constant operands on {@code ==},
 *       {@code !=}, {@code <>}, {@code <}, {@code <=}, {@code >}, {@code >=}, {@code -}, {@code /},
 *       {@code //}, {@code mod}, {@code &}, {@code |}, {@code ^}, {@code and}, {@code or} (with
 *       IEEE-754 {@code float}/{@code double} {@code x - x} and {@code x / x} exemptions per {@code
 *       BIP066-D5}), plus {@code x = x} / {@code this.f = this.f}.
 *   <li>{@code W0014} ({@code DuplicateBranches}): identical {@code if}/{@code else} branches or
 *       adjacent unguarded binding-free {@code match} arms with identical bodies.
 *   <li>{@code W0015} ({@code UnreachableCode}, {@code Finally} abrupt throw, {@code EmptyCatch}):
 *       statements following {@link Type#NOTHING}, uncaught {@code throw} inside a {@code finally}
 *       block, or an empty {@code catch} block without an explanatory {@code #} comment.
 * </ul>
 */
public final class TypedBugPatternAnalyzer {
    private static final Type THROWABLE_TYPE = new JavaInstanceType(Throwable.class);

    private final TypedProgramTree tree;
    private final TypeAlgebra algebra;
    private final String sourceName;
    private final Predicate<SourceSpan> hasPriorError;
    private final Consumer<Diagnostic> emitError;
    private final Consumer<Diagnostic> emitWarning;
    private final Set<Integer> visitedNodes = new HashSet<>();
    private int literallyDepth;

    private TypedBugPatternAnalyzer(
            TypedProgramTree tree,
            TypeAlgebra algebra,
            String sourceName,
            Predicate<SourceSpan> hasPriorError,
            Consumer<Diagnostic> emitError,
            Consumer<Diagnostic> emitWarning) {
        this.tree = tree;
        this.algebra = algebra;
        this.sourceName = sourceName;
        this.hasPriorError = hasPriorError;
        this.emitError = emitError;
        this.emitWarning = emitWarning;
    }

    public static void analyze(
            TypedProgramTree tree,
            TypeAlgebra algebra,
            String sourceName,
            Predicate<SourceSpan> hasPriorError,
            Consumer<Diagnostic> emitError,
            Consumer<Diagnostic> emitWarning) {
        if (tree == null) {
            return;
        }
        new TypedBugPatternAnalyzer(
                        tree, algebra, sourceName, hasPriorError, emitError, emitWarning)
                .run();
    }

    private void run() {
        visitStatementList(tree.topLevelStatements(), false);
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile()) {
                continue;
            }
            visitStatementList(td.bodyStatements(), true);
            visitStatementList(td.staticStatements(), true);
            for (TypedTypeDecl.TypedEnumConstant ec : td.enumConstants()) {
                if (ec.initExpr() != null) {
                    visitExpr(ec.initExpr(), false);
                }
            }
            for (TypedFieldDecl f : td.fields()) {
                if (f.initializer() != null) {
                    visitExpr(f.initializer(), false);
                }
            }
            for (TypedFieldDecl sf : td.staticFields()) {
                if (sf.initializer() != null) {
                    visitExpr(sf.initializer(), false);
                }
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            for (TypedParam p : c.params()) {
                if (p.defaultValue() != null) {
                    visitExpr(p.defaultValue(), false);
                }
            }
            if (c.body() != null) {
                boolean discardBody = c.kind() != TypedCallable.CallableKind.FUNCTION;
                visitExpr(c.body(), discardBody);
            }
        }
    }

    private void visitStatementList(List<TypedExpr> stmts, boolean discardLast) {
        if (stmts == null || stmts.isEmpty()) {
            return;
        }
        boolean reportedUnreachable = false;
        boolean diverged = false;
        for (int i = 0; i < stmts.size(); i++) {
            TypedExpr stmt = stmts.get(i);
            if (stmt == null) {
                continue;
            }
            if (diverged && !reportedUnreachable && !(stmt instanceof TypedExpr.NoOp)) {
                reportedUnreachable = true;
                SourceSpan sp = resolveSpan(stmt.span());
                if (sp.hasLocation() && !hasErrorAt(sp)) {
                    emitWarning.accept(
                            Diagnostic.warning(
                                            DiagnosticCode.W0015,
                                            "Unreachable statement after diverging control flow",
                                            sp)
                                    .primaryLabel("never executed")
                                    .build());
                }
            }
            boolean discard = (i < stmts.size() - 1) || discardLast;
            visitExpr(stmt, discard);
            if (stmt.type() == Type.NOTHING) {
                diverged = true;
            }
        }
    }

    private void visitExpr(TypedExpr expr, boolean discarded) {
        if (expr == null || !visitedNodes.add(expr.nodeId())) {
            return;
        }
        if (discarded) {
            checkDeadException(expr);
        }
        switch (expr) {
            case TypedExpr.Block blk -> visitStatementList(blk.statements(), discarded);
            case TypedExpr.Literally lit -> {
                literallyDepth++;
                try {
                    visitExpr(lit.body(), discarded);
                } finally {
                    literallyDepth--;
                }
            }
            case TypedExpr.Forever f -> visitExpr(f.body(), discarded);
            case TypedExpr.If ie -> {
                visitExpr(ie.condition(), false);
                visitExpr(ie.thenBranch(), discarded);
                if (ie.elseBranch() != null) {
                    visitExpr(ie.elseBranch(), discarded);
                }
                checkDuplicateIfBranches(ie);
            }
            case TypedExpr.NullCoalesce nc -> {
                visitExpr(nc.left(), false);
                visitExpr(nc.right(), discarded);
            }
            case TypedExpr.Match me -> {
                visitExpr(me.scrutinee(), false);
                for (TypedExpr.TypedMatchArm arm : me.arms()) {
                    visitPattern(arm.pattern());
                    if (arm.guard() != null) {
                        visitExpr(arm.guard(), false);
                    }
                    visitExpr(arm.body(), discarded);
                }
                if (me.elseArm() != null) {
                    visitExpr(me.elseArm().body(), discarded);
                }
                checkDuplicateMatchArms(me);
            }
            case TypedExpr.While we -> {
                visitExpr(we.condition(), false);
                visitExpr(we.body(), discarded);
            }
            case TypedExpr.For fe -> {
                visitExpr(fe.iterable(), false);
                if (fe.countedRange() != null) {
                    visitExpr(fe.countedRange().start(), false);
                    visitExpr(fe.countedRange().end(), false);
                    if (fe.countedRange().step() != null) {
                        visitExpr(fe.countedRange().step(), false);
                    }
                }
                visitExpr(fe.body(), discarded);
            }
            case TypedExpr.Try te -> {
                visitExpr(te.tryBody(), discarded);
                for (TypedExpr.TypedCatch c : te.catches()) {
                    checkEmptyCatch(c);
                    visitExpr(c.body(), discarded);
                }
                if (te.finallyBody() != null) {
                    checkFinallyAbruptThrow(te.finallyBody());
                    visitExpr(te.finallyBody(), true);
                }
            }
            case TypedExpr.Parallel pe -> {
                for (TypedExpr.ParallelBranch b : pe.branches()) {
                    visitExpr(b.value(), b.target() == null);
                }
                if (pe.joinBlock() != null) {
                    visitExpr(pe.joinBlock(), discarded);
                }
            }
            case TypedExpr.LocalDecl ld -> {
                if (ld.init() != null) {
                    visitExpr(ld.init(), false);
                }
            }
            case TypedExpr.Assign as -> {
                visitExpr(as.rhs(), false);
                checkSelfAssignLocal(as);
            }
            case TypedExpr.FieldWrite fw -> {
                visitExpr(fw.receiver(), false);
                visitExpr(fw.rhs(), false);
                checkSelfAssignField(fw);
            }
            case TypedExpr.IndexWrite iw -> {
                visitExpr(iw.receiver(), false);
                for (TypedExpr idx : iw.indices()) {
                    visitExpr(idx, false);
                }
                visitExpr(iw.rhs(), false);
            }
            case TypedExpr.JavaFieldWrite jfw -> {
                if (jfw.receiver() != null) {
                    visitExpr(jfw.receiver(), false);
                }
                visitExpr(jfw.rhs(), false);
                checkSelfAssignJavaField(jfw);
            }
            case TypedExpr.Return ret -> {
                if (ret.value() != null) {
                    visitExpr(ret.value(), false);
                }
            }
            case TypedExpr.Break brk -> {
                if (brk.value() != null) {
                    visitExpr(brk.value(), false);
                }
            }
            case TypedExpr.Throw thr -> visitExpr(thr.value(), false);
            case TypedExpr.UnaryOp u -> visitExpr(u.operand(), false);
            case TypedExpr.BinaryOp bin -> {
                visitExpr(bin.left(), false);
                visitExpr(bin.right(), false);
                checkIdentityBinary(bin);
            }
            case TypedExpr.BooleanOp bop -> {
                visitExpr(bop.left(), false);
                visitExpr(bop.right(), false);
                checkIdentityBoolean(bop);
            }
            case TypedExpr.RangeExpr re -> {
                visitExpr(re.start(), false);
                visitExpr(re.end(), false);
            }
            case TypedExpr.In inExpr -> {
                visitExpr(inExpr.left(), false);
                visitExpr(inExpr.right(), false);
            }
            case TypedExpr.CallBabble cb -> {
                if (cb.calleeExpr() != null) {
                    visitExpr(cb.calleeExpr(), false);
                }
                visitArgs(cb.args());
            }
            case TypedExpr.CallMethod cm -> {
                if (cm.receiver() != null) {
                    visitExpr(cm.receiver(), false);
                }
                visitArgs(cm.args());
            }
            case TypedExpr.CallJava cj -> {
                if (cj.receiver() != null) {
                    visitExpr(cj.receiver(), false);
                }
                visitArgs(cj.args());
            }
            case TypedExpr.CallCollection cc -> {
                if (cc.receiver() != null) {
                    visitExpr(cc.receiver(), false);
                }
                visitArgs(cc.args());
            }
            case TypedExpr.CallSuper cs -> visitArgs(cs.args());
            case TypedExpr.InvokeValue iv -> {
                visitExpr(iv.calleeExpr(), false);
                visitArgs(iv.args());
            }
            case TypedExpr.NewBabble nb -> {
                if (nb.classExpr() != null) {
                    visitExpr(nb.classExpr(), false);
                }
                visitArgs(nb.args());
            }
            case TypedExpr.ArrayNew an -> {
                if (an.calleeExpr() != null) {
                    visitExpr(an.calleeExpr(), false);
                }
                visitArgs(an.args());
            }
            case TypedExpr.CollectionNew cn -> visitArgs(cn.args());
            case TypedExpr.TensorOp to -> {
                if (to.receiver() != null) {
                    visitExpr(to.receiver(), false);
                }
                visitArgs(to.args());
            }
            case TypedExpr.SeqOp so -> {
                if (so.receiver() != null) {
                    visitExpr(so.receiver(), false);
                }
                visitArgs(so.args());
            }
            case TypedExpr.FlagSetOp fs -> {
                if (fs.receiver() != null) {
                    visitExpr(fs.receiver(), false);
                }
                visitArgs(fs.args());
            }
            case TypedExpr.FieldRead fr -> {
                if (fr.receiver() != null) {
                    visitExpr(fr.receiver(), false);
                }
            }
            case TypedExpr.JavaFieldRead jfr -> {
                if (jfr.receiver() != null) {
                    visitExpr(jfr.receiver(), false);
                }
            }
            case TypedExpr.BabbleEnumConstRef ecr -> {
                if (ecr.receiver() != null) {
                    visitExpr(ecr.receiver(), false);
                }
            }
            case TypedExpr.BoundMethod bm -> {
                if (bm.receiver() != null) {
                    visitExpr(bm.receiver(), false);
                }
            }
            case TypedExpr.OverloadLiteral ol -> {
                for (TypedExpr alt : ol.alternatives()) {
                    visitExpr(alt, false);
                }
            }
            case TypedExpr.TypeApplyExpr ta -> visitExpr(ta.target(), false);
            case TypedExpr.Widen w -> visitExpr(w.expr(), false);
            case TypedExpr.NonNullAssert nna -> visitExpr(nna.expr(), false);
            case TypedExpr.TypeTest tt -> visitExpr(tt.expr(), false);
            case TypedExpr.TypeCast tc -> visitExpr(tc.expr(), false);
            case TypedExpr.Literal ignored -> {}
            case TypedExpr.VarRef ignored -> {}
            case TypedExpr.ThisRef ignored -> {}
            case TypedExpr.SuperRef ignored -> {}
            case TypedExpr.RecurseRef ignored -> {}
            case TypedExpr.CoreTypeRef ignored -> {}
            case TypedExpr.NoOp ignored -> {}
            case TypedExpr.Continue ignored -> {}
            case TypedExpr.Lambda ignored -> {}
            case TypedExpr.TypeDeclExpr ignored -> {}
        }
    }

    private void visitArgs(List<TypedExpr.CallArg> args) {
        if (args == null) {
            return;
        }
        for (TypedExpr.CallArg arg : args) {
            visitExpr(arg.expr(), false);
        }
    }

    private void visitPattern(TypedPattern pat) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.Value v -> visitExpr(v.expr(), false);
            case TypedPattern.Range r -> {
                visitExpr(r.low(), false);
                visitExpr(r.high(), false);
                if (r.step() != null) {
                    visitExpr(r.step(), false);
                }
            }
            case TypedPattern.Relational rel -> visitExpr(rel.rhs(), false);
            case TypedPattern.InCollection ic -> visitExpr(ic.container(), false);
            case TypedPattern.Bind b -> visitPattern(b.nested());
            case TypedPattern.TypeTest tt -> visitPattern(tt.nested());
            case TypedPattern.RecordDestructure rd -> {
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    visitPattern(f.pattern());
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                for (TypedPattern sub : sd.prefix()) {
                    visitPattern(sub);
                }
            }
            case TypedPattern.Or orPat -> {
                for (TypedPattern alt : orPat.alternatives()) {
                    visitPattern(alt);
                }
            }
        }
    }

    // ---------------------------------------------------------------- E0314: DeadException

    private void checkDeadException(TypedExpr stmt) {
        TypedExpr unwrapped = unwrapSingleExprBlocks(stmt);
        boolean isExceptionNew = false;
        if (unwrapped instanceof TypedExpr.CallJava cj
                && cj.member() != null
                && cj.member().isConstructor()
                && cj.member().owner() != null
                && Throwable.class.isAssignableFrom(cj.member().owner())) {
            isExceptionNew = true;
        } else if (unwrapped instanceof TypedExpr.NewBabble nb
                && nb.type() != null
                && nb.type() != Type.ERROR
                && algebra != null
                && algebra.assignable(nb.type(), THROWABLE_TYPE)) {
            isExceptionNew = true;
        }
        if (!isExceptionNew) {
            return;
        }
        SourceSpan sp = resolveSpan(unwrapped.span());
        if (!sp.hasLocation() || hasErrorAt(sp)) {
            return;
        }
        String typeDisp = TypeDisplay.display(unwrapped.type());
        String msg =
                "Dead exception: constructed "
                        + typeDisp
                        + " is never thrown or stored (prefix with 'throw ')";
        emitError.accept(
                Diagnostic.error(DiagnosticCode.E0314, msg, sp)
                        .primaryLabel("constructed exception is immediately discarded")
                        .help("prefix with 'throw ' to raise this exception")
                        .build());
    }

    // ---------------------------------------------------------------- W0013: Self-operations

    private void checkSelfAssignLocal(TypedExpr.Assign as) {
        if (literallyDepth > 0 || as.compoundOp() != null || as.binding() == null) {
            return;
        }
        TypedExpr rhs = unwrapSingleExprBlocks(as.rhs());
        if (rhs instanceof TypedExpr.VarRef vr && as.binding().equals(vr.binding())) {
            SourceSpan sp = resolveSpan(as.span());
            if (sp.hasLocation() && !hasErrorAt(sp)) {
                emitWarning.accept(
                        Diagnostic.warning(
                                        DiagnosticCode.W0013,
                                        "Self-assignment to '" + as.name() + "' has no effect",
                                        sp)
                                .primaryLabel("assigns '" + as.name() + "' to itself")
                                .build());
            }
        }
    }

    private void checkSelfAssignField(TypedExpr.FieldWrite fw) {
        if (literallyDepth > 0 || fw.compoundOp() != null) {
            return;
        }
        TypedExpr rhs = unwrapSingleExprBlocks(fw.rhs());
        if (rhs instanceof TypedExpr.FieldRead fr
                && !fr.safeNull()
                && fw.fieldName().equals(fr.fieldName())
                && areEquivalentPureExprs(fw.receiver(), fr.receiver())) {
            SourceSpan sp = resolveSpan(fw.span());
            if (sp.hasLocation() && !hasErrorAt(sp)) {
                emitWarning.accept(
                        Diagnostic.warning(
                                        DiagnosticCode.W0013,
                                        "Self-assignment to field '"
                                                + fw.fieldName()
                                                + "' has no effect",
                                        sp)
                                .primaryLabel("assigns '" + fw.fieldName() + "' to itself")
                                .build());
            }
        }
    }

    private void checkSelfAssignJavaField(TypedExpr.JavaFieldWrite jfw) {
        if (literallyDepth > 0 || jfw.compoundOp() != null) {
            return;
        }
        TypedExpr rhs = unwrapSingleExprBlocks(jfw.rhs());
        if (rhs instanceof TypedExpr.JavaFieldRead jfr
                && !jfr.safeNull()
                && jfw.isStatic() == jfr.isStatic()
                && Objects.equals(jfw.ownerClass(), jfr.ownerClass())
                && jfw.fieldName().equals(jfr.fieldName())
                && (jfw.isStatic() || areEquivalentPureExprs(jfw.receiver(), jfr.receiver()))) {
            SourceSpan sp = resolveSpan(jfw.span());
            if (sp.hasLocation() && !hasErrorAt(sp)) {
                emitWarning.accept(
                        Diagnostic.warning(
                                        DiagnosticCode.W0013,
                                        "Self-assignment to field '"
                                                + jfw.fieldName()
                                                + "' has no effect",
                                        sp)
                                .primaryLabel("assigns '" + jfw.fieldName() + "' to itself")
                                .build());
            }
        }
    }

    private void checkIdentityBoolean(TypedExpr.BooleanOp bop) {
        if (literallyDepth > 0
                || isConstantOnly(bop.left())
                || !areEquivalentPureExprs(bop.left(), bop.right())) {
            return;
        }
        SourceSpan sp = resolveSpan(bop.span());
        if (!sp.hasLocation() || hasErrorAt(sp)) {
            return;
        }
        String op = bop.isAnd() ? "and" : "or";
        String label = tree.exprLabel(bop.left());
        String msg =
                "Identical operands on '"
                        + op
                        + "'"
                        + (label.isEmpty() ? "" : " ('" + label + "')");
        emitWarning.accept(
                Diagnostic.warning(DiagnosticCode.W0013, msg, sp)
                        .primaryLabel("duplicate '" + op + "' operand")
                        .build());
    }

    private void checkIdentityBinary(TypedExpr.BinaryOp bin) {
        if (literallyDepth > 0
                || bin.methodDispatch() != null
                || isConstantOnly(bin.left())
                || !areEquivalentPureExprs(bin.left(), bin.right())) {
            return;
        }
        String op = bin.op();
        Type operandType = rawType(bin.left());
        switch (op) {
            case "+", "*", "<<", ">>", ">>>" -> {
                return;
            }
            case "-", "/" -> {
                // BIP066-D5: exempt IEEE-754 float/double x - x and x / x, which are NaN rather
                // than 0 or 1 when x is infinite or NaN (and x / x when x is 0).
                if (isFloatingPointType(operandType)) {
                    return;
                }
            }
            case "//", "%", "&", "|", "^", "<", "<=", ">", ">=", "==", "!=" -> {}
            default -> {
                return;
            }
        }
        SourceSpan sp = resolveSpan(bin.span());
        if (!sp.hasLocation() || hasErrorAt(sp)) {
            return;
        }
        boolean isComparison =
                "==".equals(op)
                        || "!=".equals(op)
                        || "<".equals(op)
                        || "<=".equals(op)
                        || ">".equals(op)
                        || ">=".equals(op);
        String label = tree.exprLabel(bin.left());
        String detail = label.isEmpty() ? "" : " ('" + label + "')";
        if (isComparison) {
            Diagnostic.Builder b =
                    Diagnostic.warning(
                                    DiagnosticCode.W0013,
                                    "Self-comparison using '" + op + "'" + detail,
                                    sp)
                            .primaryLabel("both sides of '" + op + "' are identical");
            if (("==".equals(op) || "!=".equals(op)) && mayHoldFloatingPointNaN(operandType)) {
                b.help("use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN");
            }
            emitWarning.accept(b.build());
        } else {
            emitWarning.accept(
                    Diagnostic.warning(
                                    DiagnosticCode.W0013,
                                    "Identical operands on '" + op + "'" + detail,
                                    sp)
                            .primaryLabel("both operands of '" + op + "' are identical")
                            .build());
        }
    }

    private static Type rawType(TypedExpr expr) {
        TypedExpr cur = unwrapSingleExprBlocks(expr);
        while (cur instanceof TypedExpr.Widen w) {
            cur = unwrapSingleExprBlocks(w.expr());
        }
        return cur != null ? cur.type() : null;
    }

    private static boolean isFloatingPointType(Type type) {
        if (Type.isFloatingScalar(type)) {
            return true;
        }
        return type instanceof JavaInstanceType ji
                && (ji.type() == Float.class
                        || ji.type() == Double.class
                        || ji.type() == org.babblelang.runtime.jvm.Float16.class
                        || ji.type() == org.babblelang.runtime.jvm.BFloat16.class);
    }

    private static boolean mayHoldFloatingPointNaN(Type type) {
        if (type == null) {
            return false;
        }
        if (isFloatingPointType(type) || type == Type.ANY || type instanceof TypeVar) {
            return true;
        }
        if (type instanceof JavaInstanceType ji && ji.type() == Number.class) {
            return true;
        }
        if (type instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (mayHoldFloatingPointNaN(m)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- W0014: DuplicateBranches

    private void checkDuplicateIfBranches(TypedExpr.If ie) {
        if (literallyDepth > 0
                || ie.elseBranch() == null
                || ie.elseBranch() instanceof TypedExpr.If) {
            return;
        }
        if (!areEquivalentBranches(ie.thenBranch(), ie.elseBranch(), new HashMap<>())) {
            return;
        }
        SourceSpan sp = resolveSpan(ie.span());
        if (!sp.hasLocation() || hasErrorAt(sp)) {
            return;
        }
        emitWarning.accept(
                Diagnostic.warning(
                                DiagnosticCode.W0014,
                                "Duplicate if/else branches: 'then' and 'else' have identical"
                                        + " bodies",
                                sp)
                        .primaryLabel("both branches execute identical code")
                        .build());
    }

    private void checkDuplicateMatchArms(TypedExpr.Match me) {
        if (literallyDepth > 0 || me.arms().size() < 2) {
            return;
        }
        for (int i = 0; i < me.arms().size() - 1; i++) {
            TypedExpr.TypedMatchArm a = me.arms().get(i);
            TypedExpr.TypedMatchArm b = me.arms().get(i + 1);
            if (a.guard() != null
                    || b.guard() != null
                    || !a.boundVars().isEmpty()
                    || !b.boundVars().isEmpty()) {
                continue;
            }
            if (areEquivalentBranches(a.body(), b.body(), new HashMap<>())) {
                SourceSpan sp = resolveSpan(b.span());
                if (sp.hasLocation() && !hasErrorAt(sp)) {
                    emitWarning.accept(
                            Diagnostic.warning(
                                            DiagnosticCode.W0014,
                                            "Duplicate adjacent match arms: body is identical to"
                                                    + " previous arm (combine patterns with '|')",
                                            sp)
                                    .primaryLabel("identical body to preceding 'case' arm")
                                    .help("merge both cases into an OR-pattern 'case P1 | P2 then'")
                                    .build());
                }
            }
        }
    }

    // ---------------------------------------------------------------- W0015: EmptyCatch & Finally

    private void checkEmptyCatch(TypedExpr.TypedCatch c) {
        if (!(c.body() instanceof TypedExpr.Block blk) || !blk.statements().isEmpty()) {
            return;
        }
        if (tree.sourceTokens().containsComment(blk.span())) {
            return;
        }
        SourceSpan sp = resolveSpan(c.span());
        if (!sp.hasLocation() || hasErrorAt(sp)) {
            return;
        }
        emitWarning.accept(
                Diagnostic.warning(
                                DiagnosticCode.W0015,
                                "Empty 'catch' block silently swallows exceptions",
                                sp)
                        .primaryLabel("swallows caught exception silently")
                        .help(
                                "document why the exception is ignored with a '#' comment inside"
                                        + " the block or call 'discard(...)'")
                        .build());
    }

    private void checkFinallyAbruptThrow(TypedExpr finallyBody) {
        TypedExpr.Throw uncaught = findUncaughtThrow(finallyBody);
        if (uncaught == null) {
            return;
        }
        SourceSpan sp = resolveSpan(uncaught.span());
        if (!sp.hasLocation() || hasErrorAt(sp)) {
            return;
        }
        emitWarning.accept(
                Diagnostic.warning(
                                DiagnosticCode.W0015,
                                "Throwing an exception from a 'finally' block discards any active"
                                        + " exception from the 'try' block",
                                sp)
                        .primaryLabel("abrupt 'throw' inside 'finally'")
                        .build());
    }

    private static TypedExpr.Throw findUncaughtThrow(TypedExpr expr) {
        if (expr == null) {
            return null;
        }
        return switch (expr) {
            case TypedExpr.Throw thr -> thr;
            case TypedExpr.Lambda ignored -> null;
            case TypedExpr.OverloadLiteral ignored -> null;
            case TypedExpr.TypeDeclExpr ignored -> null;
            case TypedExpr.Try innerTry -> {
                if (innerTry.catches().isEmpty()) {
                    TypedExpr.Throw t = findUncaughtThrow(innerTry.tryBody());
                    if (t != null) {
                        yield t;
                    }
                } else {
                    for (TypedExpr.TypedCatch c : innerTry.catches()) {
                        TypedExpr.Throw t = findUncaughtThrow(c.body());
                        if (t != null) {
                            yield t;
                        }
                    }
                }
                yield findUncaughtThrow(innerTry.finallyBody());
            }
            case TypedExpr.Block blk -> {
                for (TypedExpr s : blk.statements()) {
                    TypedExpr.Throw t = findUncaughtThrow(s);
                    if (t != null) {
                        yield t;
                    }
                }
                yield null;
            }
            case TypedExpr.If ie -> {
                TypedExpr.Throw t = findUncaughtThrow(ie.condition());
                if (t != null) {
                    yield t;
                }
                t = findUncaughtThrow(ie.thenBranch());
                yield t != null ? t : findUncaughtThrow(ie.elseBranch());
            }
            case TypedExpr.NullCoalesce nc -> {
                TypedExpr.Throw t = findUncaughtThrow(nc.left());
                yield t != null ? t : findUncaughtThrow(nc.right());
            }
            case TypedExpr.Match me -> {
                TypedExpr.Throw t = findUncaughtThrow(me.scrutinee());
                if (t != null) {
                    yield t;
                }
                for (TypedExpr.TypedMatchArm arm : me.arms()) {
                    t = findUncaughtThrow(arm.guard());
                    if (t != null) {
                        yield t;
                    }
                    t = findUncaughtThrow(arm.body());
                    if (t != null) {
                        yield t;
                    }
                }
                yield me.elseArm() != null ? findUncaughtThrow(me.elseArm().body()) : null;
            }
            case TypedExpr.While we -> {
                TypedExpr.Throw t = findUncaughtThrow(we.condition());
                yield t != null ? t : findUncaughtThrow(we.body());
            }
            case TypedExpr.For fe -> {
                TypedExpr.Throw t = findUncaughtThrow(fe.iterable());
                yield t != null ? t : findUncaughtThrow(fe.body());
            }
            case TypedExpr.Forever f -> findUncaughtThrow(f.body());
            case TypedExpr.Literally l -> findUncaughtThrow(l.body());
            case TypedExpr.LocalDecl ld -> findUncaughtThrow(ld.init());
            case TypedExpr.Assign as -> findUncaughtThrow(as.rhs());
            case TypedExpr.FieldWrite fw -> {
                TypedExpr.Throw t = findUncaughtThrow(fw.receiver());
                yield t != null ? t : findUncaughtThrow(fw.rhs());
            }
            case TypedExpr.IndexWrite iw -> {
                TypedExpr.Throw t = findUncaughtThrow(iw.receiver());
                if (t != null) yield t;
                for (TypedExpr idx : iw.indices()) {
                    t = findUncaughtThrow(idx);
                    if (t != null) yield t;
                }
                yield findUncaughtThrow(iw.rhs());
            }
            case TypedExpr.JavaFieldWrite jfw -> {
                TypedExpr.Throw t = findUncaughtThrow(jfw.receiver());
                yield t != null ? t : findUncaughtThrow(jfw.rhs());
            }
            default -> null;
        };
    }

    // ---------------------------------------------------------------- Structural equivalence

    private static TypedExpr unwrapSingleExprBlocks(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Block blk && blk.statements().size() == 1) {
            cur = blk.statements().get(0);
        }
        return cur;
    }

    private static boolean isConstantOnly(TypedExpr expr) {
        TypedExpr cur = unwrapSingleExprBlocks(expr);
        if (cur == null) {
            return true;
        }
        return switch (cur) {
            case TypedExpr.Literal ignored -> true;
            case TypedExpr.BabbleEnumConstRef ignored -> true;
            case TypedExpr.Widen w -> isConstantOnly(w.expr());
            case TypedExpr.UnaryOp u -> u.methodDispatch() == null && isConstantOnly(u.operand());
            case TypedExpr.BinaryOp b ->
                    b.methodDispatch() == null
                            && isConstantOnly(b.left())
                            && isConstantOnly(b.right());
            case TypedExpr.BooleanOp bop ->
                    isConstantOnly(bop.left()) && isConstantOnly(bop.right());
            default -> false;
        };
    }

    public static boolean areEquivalentPureExprs(TypedExpr a, TypedExpr b) {
        TypedExpr ua = unwrapSingleExprBlocks(a);
        TypedExpr ub = unwrapSingleExprBlocks(b);
        if (ua == null || ub == null) {
            return ua == ub;
        }
        if (ua instanceof TypedExpr.Widen wa) {
            ua = unwrapSingleExprBlocks(wa.expr());
        }
        if (ub instanceof TypedExpr.Widen wb) {
            ub = unwrapSingleExprBlocks(wb.expr());
        }
        if (ua == null || ub == null || ua.getClass() != ub.getClass()) {
            return false;
        }
        return switch (ua) {
            case TypedExpr.Literal la -> {
                TypedExpr.Literal lb = (TypedExpr.Literal) ub;
                yield la.kind() == lb.kind() && Objects.equals(la.value(), lb.value());
            }
            case TypedExpr.VarRef va -> {
                TypedExpr.VarRef vb = (TypedExpr.VarRef) ub;
                yield va.refKind() == vb.refKind()
                        && Objects.equals(va.binding(), vb.binding())
                        && Objects.equals(va.name(), vb.name());
            }
            case TypedExpr.ThisRef ta ->
                    ta.ownerTypeDeclId() == ((TypedExpr.ThisRef) ub).ownerTypeDeclId();
            case TypedExpr.BabbleEnumConstRef ea -> {
                TypedExpr.BabbleEnumConstRef eb = (TypedExpr.BabbleEnumConstRef) ub;
                yield ea.enumDescriptor() == eb.enumDescriptor() && ea.ordinal() == eb.ordinal();
            }
            case TypedExpr.FieldRead fa -> {
                TypedExpr.FieldRead fb = (TypedExpr.FieldRead) ub;
                yield fa.safeNull() == fb.safeNull()
                        && fa.isStatic() == fb.isStatic()
                        && Objects.equals(fa.ownerType(), fb.ownerType())
                        && fa.fieldName().equals(fb.fieldName())
                        && (fa.isStatic() || areEquivalentPureExprs(fa.receiver(), fb.receiver()));
            }
            case TypedExpr.JavaFieldRead jfa -> {
                TypedExpr.JavaFieldRead jfb = (TypedExpr.JavaFieldRead) ub;
                yield jfa.safeNull() == jfb.safeNull()
                        && jfa.isStatic() == jfb.isStatic()
                        && jfa.ownerClass() == jfb.ownerClass()
                        && jfa.fieldName().equals(jfb.fieldName())
                        && (jfa.isStatic()
                                || areEquivalentPureExprs(jfa.receiver(), jfb.receiver()));
            }
            case TypedExpr.UnaryOp uoa -> {
                TypedExpr.UnaryOp uob = (TypedExpr.UnaryOp) ub;
                yield uoa.op() == uob.op()
                        && uoa.methodDispatch() == null
                        && uob.methodDispatch() == null
                        && areEquivalentPureExprs(uoa.operand(), uob.operand());
            }
            case TypedExpr.BinaryOp ba -> {
                TypedExpr.BinaryOp bb = (TypedExpr.BinaryOp) ub;
                yield ba.op().equals(bb.op())
                        && ba.methodDispatch() == null
                        && bb.methodDispatch() == null
                        && areEquivalentPureExprs(ba.left(), bb.left())
                        && areEquivalentPureExprs(ba.right(), bb.right());
            }
            case TypedExpr.BooleanOp boa -> {
                TypedExpr.BooleanOp bob = (TypedExpr.BooleanOp) ub;
                yield boa.isAnd() == bob.isAnd()
                        && areEquivalentPureExprs(boa.left(), bob.left())
                        && areEquivalentPureExprs(boa.right(), bob.right());
            }
            default -> false;
        };
    }

    private static boolean areEquivalentBranches(
            TypedExpr a, TypedExpr b, Map<BindingId, BindingId> localBindings) {
        TypedExpr ua = unwrapSingleExprBlocks(a);
        TypedExpr ub = unwrapSingleExprBlocks(b);
        if (ua == null || ub == null) {
            return ua == ub;
        }
        while (ua instanceof TypedExpr.Widen wa) {
            ua = unwrapSingleExprBlocks(wa.expr());
        }
        while (ub instanceof TypedExpr.Widen wb) {
            ub = unwrapSingleExprBlocks(wb.expr());
        }
        if (ua == null || ub == null || ua.getClass() != ub.getClass()) {
            return false;
        }
        return switch (ua) {
            case TypedExpr.Block ba -> {
                TypedExpr.Block bb = (TypedExpr.Block) ub;
                if (ba.statements().size() != bb.statements().size()) {
                    yield false;
                }
                for (int i = 0; i < ba.statements().size(); i++) {
                    if (!areEquivalentBranches(
                            ba.statements().get(i), bb.statements().get(i), localBindings)) {
                        yield false;
                    }
                }
                yield true;
            }
            case TypedExpr.Literal la -> {
                TypedExpr.Literal lb = (TypedExpr.Literal) ub;
                yield la.kind() == lb.kind() && Objects.equals(la.value(), lb.value());
            }
            case TypedExpr.VarRef va -> {
                TypedExpr.VarRef vb = (TypedExpr.VarRef) ub;
                BindingId mapped =
                        va.binding() != null
                                ? localBindings.getOrDefault(va.binding(), va.binding())
                                : null;
                yield va.refKind() == vb.refKind()
                        && Objects.equals(mapped, vb.binding())
                        && Objects.equals(va.name(), vb.name());
            }
            case TypedExpr.ThisRef ta ->
                    ta.ownerTypeDeclId() == ((TypedExpr.ThisRef) ub).ownerTypeDeclId();
            case TypedExpr.BabbleEnumConstRef ea -> {
                TypedExpr.BabbleEnumConstRef eb = (TypedExpr.BabbleEnumConstRef) ub;
                yield ea.enumDescriptor() == eb.enumDescriptor() && ea.ordinal() == eb.ordinal();
            }
            case TypedExpr.LocalDecl lda -> {
                TypedExpr.LocalDecl ldb = (TypedExpr.LocalDecl) ub;
                if (lda.isVar() != ldb.isVar()
                        || !Objects.equals(lda.name(), ldb.name())
                        || !Objects.equals(lda.declaredType(), ldb.declaredType())
                        || !areEquivalentBranches(lda.init(), ldb.init(), localBindings)) {
                    yield false;
                }
                if (lda.binding() != null && ldb.binding() != null) {
                    localBindings.put(lda.binding(), ldb.binding());
                }
                yield true;
            }
            case TypedExpr.Assign aa -> {
                TypedExpr.Assign ab = (TypedExpr.Assign) ub;
                BindingId mapped =
                        aa.binding() != null
                                ? localBindings.getOrDefault(aa.binding(), aa.binding())
                                : null;
                yield Objects.equals(mapped, ab.binding())
                        && Objects.equals(aa.compoundOp(), ab.compoundOp())
                        && areEquivalentBranches(aa.rhs(), ab.rhs(), localBindings);
            }
            case TypedExpr.FieldRead fa -> {
                TypedExpr.FieldRead fb = (TypedExpr.FieldRead) ub;
                yield fa.safeNull() == fb.safeNull()
                        && fa.isStatic() == fb.isStatic()
                        && Objects.equals(fa.ownerType(), fb.ownerType())
                        && fa.fieldName().equals(fb.fieldName())
                        && (fa.isStatic()
                                || areEquivalentBranches(
                                        fa.receiver(), fb.receiver(), localBindings));
            }
            case TypedExpr.FieldWrite fwa -> {
                TypedExpr.FieldWrite fwb = (TypedExpr.FieldWrite) ub;
                yield fwa.fieldName().equals(fwb.fieldName())
                        && Objects.equals(fwa.compoundOp(), fwb.compoundOp())
                        && areEquivalentBranches(fwa.receiver(), fwb.receiver(), localBindings)
                        && areEquivalentBranches(fwa.rhs(), fwb.rhs(), localBindings);
            }
            case TypedExpr.IndexWrite iwa -> {
                TypedExpr.IndexWrite iwb = (TypedExpr.IndexWrite) ub;
                if (!Objects.equals(iwa.compoundOp(), iwb.compoundOp())
                        || !areEquivalentBranches(iwa.receiver(), iwb.receiver(), localBindings)
                        || iwa.indices().size() != iwb.indices().size()) {
                    yield false;
                }
                for (int i = 0; i < iwa.indices().size(); i++) {
                    if (!areEquivalentBranches(
                            iwa.indices().get(i), iwb.indices().get(i), localBindings)) {
                        yield false;
                    }
                }
                yield areEquivalentBranches(iwa.rhs(), iwb.rhs(), localBindings);
            }
            case TypedExpr.JavaFieldRead jfa -> {
                TypedExpr.JavaFieldRead jfb = (TypedExpr.JavaFieldRead) ub;
                yield jfa.safeNull() == jfb.safeNull()
                        && jfa.isStatic() == jfb.isStatic()
                        && jfa.ownerClass() == jfb.ownerClass()
                        && jfa.fieldName().equals(jfb.fieldName())
                        && (jfa.isStatic()
                                || areEquivalentBranches(
                                        jfa.receiver(), jfb.receiver(), localBindings));
            }
            case TypedExpr.UnaryOp uoa -> {
                TypedExpr.UnaryOp uob = (TypedExpr.UnaryOp) ub;
                yield uoa.op() == uob.op()
                        && Objects.equals(uoa.methodDispatch(), uob.methodDispatch())
                        && areEquivalentBranches(uoa.operand(), uob.operand(), localBindings);
            }
            case TypedExpr.BinaryOp ba -> {
                TypedExpr.BinaryOp bb = (TypedExpr.BinaryOp) ub;
                yield ba.op().equals(bb.op())
                        && Objects.equals(ba.methodDispatch(), bb.methodDispatch())
                        && areEquivalentBranches(ba.left(), bb.left(), localBindings)
                        && areEquivalentBranches(ba.right(), bb.right(), localBindings);
            }
            case TypedExpr.BooleanOp boa -> {
                TypedExpr.BooleanOp bob = (TypedExpr.BooleanOp) ub;
                yield boa.isAnd() == bob.isAnd()
                        && areEquivalentBranches(boa.left(), bob.left(), localBindings)
                        && areEquivalentBranches(boa.right(), bob.right(), localBindings);
            }
            case TypedExpr.If ia -> {
                TypedExpr.If ib = (TypedExpr.If) ub;
                yield areEquivalentBranches(ia.condition(), ib.condition(), localBindings)
                        && areEquivalentBranches(ia.thenBranch(), ib.thenBranch(), localBindings)
                        && areEquivalentBranches(ia.elseBranch(), ib.elseBranch(), localBindings);
            }
            case TypedExpr.NullCoalesce nca -> {
                TypedExpr.NullCoalesce ncb = (TypedExpr.NullCoalesce) ub;
                yield areEquivalentBranches(nca.left(), ncb.left(), localBindings)
                        && areEquivalentBranches(nca.right(), ncb.right(), localBindings);
            }
            case TypedExpr.Return ra ->
                    areEquivalentBranches(
                            ra.value(), ((TypedExpr.Return) ub).value(), localBindings);
            case TypedExpr.Throw tha ->
                    areEquivalentBranches(
                            tha.value(), ((TypedExpr.Throw) ub).value(), localBindings);
            case TypedExpr.Break bra -> {
                TypedExpr.Break brb = (TypedExpr.Break) ub;
                yield Objects.equals(bra.targetLoop(), brb.targetLoop())
                        && areEquivalentBranches(bra.value(), brb.value(), localBindings);
            }
            case TypedExpr.Continue ca ->
                    Objects.equals(ca.targetLoop(), ((TypedExpr.Continue) ub).targetLoop());
            case TypedExpr.CallBabble cba -> {
                TypedExpr.CallBabble cbb = (TypedExpr.CallBabble) ub;
                yield cba.targetCallableId() == cbb.targetCallableId()
                        && areEquivalentBranches(cba.calleeExpr(), cbb.calleeExpr(), localBindings)
                        && areEquivalentArgs(cba.args(), cbb.args(), localBindings);
            }
            case TypedExpr.CallMethod cma -> {
                TypedExpr.CallMethod cmb = (TypedExpr.CallMethod) ub;
                yield cma.safeNull() == cmb.safeNull()
                        && cma.isStatic() == cmb.isStatic()
                        && cma.methodName().equals(cmb.methodName())
                        && Objects.equals(cma.ownerType(), cmb.ownerType())
                        && areEquivalentBranches(cma.receiver(), cmb.receiver(), localBindings)
                        && areEquivalentArgs(cma.args(), cmb.args(), localBindings);
            }
            case TypedExpr.CallJava cja -> {
                TypedExpr.CallJava cjb = (TypedExpr.CallJava) ub;
                yield cja.safeNull() == cjb.safeNull()
                        && Objects.equals(cja.member(), cjb.member())
                        && areEquivalentBranches(cja.receiver(), cjb.receiver(), localBindings)
                        && areEquivalentArgs(cja.args(), cjb.args(), localBindings);
            }
            case TypedExpr.CallCollection cca -> {
                TypedExpr.CallCollection ccb = (TypedExpr.CallCollection) ub;
                yield cca.safeNull() == ccb.safeNull()
                        && cca.methodName().equals(ccb.methodName())
                        && areEquivalentBranches(cca.receiver(), ccb.receiver(), localBindings)
                        && areEquivalentArgs(cca.args(), ccb.args(), localBindings);
            }
            case TypedExpr.NewBabble nba -> {
                TypedExpr.NewBabble nbb = (TypedExpr.NewBabble) ub;
                yield Objects.equals(nba.typeDescriptor(), nbb.typeDescriptor())
                        && nba.ctorIndex() == nbb.ctorIndex()
                        && areEquivalentArgs(nba.args(), nbb.args(), localBindings);
            }
            case TypedExpr.CollectionNew cna -> {
                TypedExpr.CollectionNew cnb = (TypedExpr.CollectionNew) ub;
                yield Objects.equals(cna.spec(), cnb.spec())
                        && areEquivalentArgs(cna.args(), cnb.args(), localBindings);
            }
            case TypedExpr.TypeTest tta -> {
                TypedExpr.TypeTest ttb = (TypedExpr.TypeTest) ub;
                yield Objects.equals(tta.targetType(), ttb.targetType())
                        && areEquivalentBranches(tta.expr(), ttb.expr(), localBindings);
            }
            case TypedExpr.TypeCast tca -> {
                TypedExpr.TypeCast tcb = (TypedExpr.TypeCast) ub;
                yield Objects.equals(tca.targetType(), tcb.targetType())
                        && areEquivalentBranches(tca.expr(), tcb.expr(), localBindings);
            }
            case TypedExpr.NonNullAssert na ->
                    areEquivalentBranches(
                            na.expr(), ((TypedExpr.NonNullAssert) ub).expr(), localBindings);
            default -> false;
        };
    }

    private static boolean areEquivalentArgs(
            List<TypedExpr.CallArg> a,
            List<TypedExpr.CallArg> b,
            Map<BindingId, BindingId> localBindings) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            TypedExpr.CallArg ca = a.get(i);
            TypedExpr.CallArg cb = b.get(i);
            if (ca.isSpread() != cb.isSpread()
                    || !Objects.equals(ca.namedParam(), cb.namedParam())
                    || !areEquivalentBranches(ca.expr(), cb.expr(), localBindings)) {
                return false;
            }
        }
        return true;
    }

    private SourceSpan resolveSpan(SourceSpan span) {
        if (span == null) {
            return SourceSpan.UNKNOWN;
        }
        return span.sourceName() == null && sourceName != null
                ? span.withSourceName(sourceName)
                : span;
    }

    private boolean hasErrorAt(SourceSpan span) {
        return hasPriorError != null && hasPriorError.test(span);
    }
}
