package org.babblelang.analysis;

import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.analysis.types.ValueEqualityOverlap;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;

/**
 * Static bug checks on equality ({@code ==} / {@code !=}) and runtime type tests ({@code is})
 * ({@code BIP066-I1}):
 *
 * <ul>
 *   <li>{@code E0236} ({@code EqualsNaN}): {@code ==} or {@code !=} against a known {@code NaN}
 *       constant ({@code java.lang.Double.NaN}, {@code java.lang.Float.NaN}, {@code std/math.NAN}).
 *   <li>{@code E0234} ({@code ImpossibleNullComparison} & {@code EqualsIncompatibleType}):
 *       comparing a non-nullable expression to {@code null}, or comparing two expressions whose
 *       static value domains are disjoint under {@link ValueEqualityOverlap#overlapsEquality}.
 *   <li>{@code W0004} ({@code BadInstanceof} / redundant {@code is}): always-true or always-false
 *       {@code x is T} outside {@code literally (...)}.
 * </ul>
 */
final class EqualityAndTestChecks {
    private EqualityAndTestChecks() {}

    static boolean isInsideLiterally(TypeChecker checker, AstNode ctx) {
        for (AstNode p = ctx; p != null; p = checker.parent(p)) {
            if (p instanceof AstExpr.Literally) {
                return true;
            }
        }
        return false;
    }

    static void checkEquality(
            TypeChecker checker,
            String operator,
            AstNode ctx,
            AstNode leftAt,
            Type left,
            AstNode rightAt,
            Type right) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || Type.isUnresolved(left)
                || Type.isUnresolved(right)) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(src, ctx);
        boolean isEq = "==".equals(operator);

        if (isExplicitNaNConstant(checker, leftAt, left)
                || isExplicitNaNConstant(checker, rightAt, right)) {
            String msg =
                    "Comparison with NaN using '"
                            + operator
                            + "' is always "
                            + !isEq
                            + ": use isNaN(...) instead";
            checker.diagSink.addDiagnostic(
                    Diagnostic.error(DiagnosticCode.E0236, msg, span)
                            .primaryLabel("always evaluates to " + !isEq + " under IEEE-754")
                            .help(
                                    "test for NaN with java.lang.Double.isNaN(x) or std/math.isNaN(x)")
                            .build());
            return;
        }

        if (left == Type.NULL && !ValueEqualityOverlap.canEqualNull(right)) {
            reportImpossibleNull(checker, operator, isEq, right, span);
            return;
        }
        if (right == Type.NULL && !ValueEqualityOverlap.canEqualNull(left)) {
            reportImpossibleNull(checker, operator, isEq, left, span);
            return;
        }

        if (!ValueEqualityOverlap.overlapsEquality(checker.algebra, left, right)) {
            String leftDisp = TypeDisplay.display(left);
            String rightDisp = TypeDisplay.display(right);
            String msg =
                    "Incompatible equality comparison: "
                            + leftDisp
                            + " and "
                            + rightDisp
                            + " can never be equal";
            checker.diagSink.addDiagnostic(
                    Diagnostic.error(DiagnosticCode.E0234, msg, span)
                            .primaryLabel(
                                    "disjoint types '" + leftDisp + "' and '" + rightDisp + "'")
                            .build());
            return;
        }
        NumericAndBitwiseBugChecker.checkEqualityRangeAndBitmask(
                checker, operator, ctx, leftAt, left, rightAt, right);
    }

    private static void reportImpossibleNull(
            TypeChecker checker, String operator, boolean isEq, Type nonNullType, SourceSpan span) {
        String disp = TypeDisplay.display(nonNullType);
        String msg =
                "Impossible null comparison: non-nullable "
                        + disp
                        + " cannot be null (always "
                        + !isEq
                        + " for '"
                        + operator
                        + "')";
        Diagnostic.Builder b =
                Diagnostic.error(DiagnosticCode.E0234, msg, span)
                        .primaryLabel("'" + disp + "' is non-nullable");
        String hint = DiagnosticHints.nullableGenericArgHint(nonNullType);
        if (hint != null) {
            b.help(hint);
        }
        checker.diagSink.addDiagnostic(b.build());
    }

    static void checkIsTest(TypeChecker checker, AstExpr.Is ctx, Type source, Type target) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || isInsideLiterally(checker, ctx)
                || Type.isUnresolved(source)
                || target == null
                || target == Type.ERROR
                || Type.hasTypeVar(source)) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(src, ctx);
        String srcDisp = TypeDisplay.display(source);
        String tgtDisp = TypeDisplay.display(target);
        if (checker.algebra.alwaysIs(source, target)) {
            String msg = "Redundant type test: " + srcDisp + " is always " + tgtDisp;
            checker.diagSink.addWarning(
                    Diagnostic.warning(DiagnosticCode.W0004, msg, span)
                            .primaryLabel("always true")
                            .build());
        } else if (!canEverMatchIs(checker.algebra, source, target)) {
            String msg = "Impossible type test: " + srcDisp + " can never be " + tgtDisp;
            checker.diagSink.addWarning(
                    Diagnostic.warning(DiagnosticCode.W0004, msg, span)
                            .primaryLabel("always false")
                            .build());
        }
    }

    private static boolean canEverMatchIs(TypeAlgebra algebra, Type source, Type target) {
        if (Type.containsNull(source) && Type.containsNull(target)) {
            return true;
        }
        Type srcNonNull = Type.withoutNull(source);
        Type tgtNonNull = Type.withoutNull(target);
        if (srcNonNull == Type.NOTHING || tgtNonNull == Type.NOTHING) {
            return false;
        }
        return algebra.overlapsErased(srcNonNull, tgtNonNull);
    }

    private static boolean isExplicitNaNConstant(TypeChecker checker, AstNode expr, Type type) {
        if (expr == null) {
            return false;
        }
        if (!Type.isFloatingScalar(type)
                && !(type instanceof JavaInstanceType ji
                        && (ji.type() == Double.class
                                || ji.type() == Float.class
                                || ji.type() == org.babblelang.runtime.jvm.Float16.class
                                || ji.type() == org.babblelang.runtime.jvm.BFloat16.class))) {
            return false;
        }
        AstNode cur = unwrapParens(expr);
        Object lit = checker.walk.resolvedLiterals.get(cur);
        if (lit instanceof Double d && Double.isNaN(d)) {
            return true;
        }
        if (lit instanceof Float f && Float.isNaN(f)) {
            return true;
        }
        if (lit instanceof org.babblelang.runtime.jvm.Float16 f16 && f16.isNaN()) {
            return true;
        }
        if (lit instanceof org.babblelang.runtime.jvm.BFloat16 bf16 && bf16.isNaN()) {
            return true;
        }
        if (cur instanceof AstExpr.Select sel) {
            String member = sel.member();
            if ("NaN".equals(member)) {
                Type recv = checker.walk.types.get(sel.target());
                if (recv instanceof Type.JavaClassValue jc
                        && (jc.type() == Double.class
                                || jc.type() == Float.class
                                || jc.type() == org.babblelang.runtime.jvm.Float16.class
                                || jc.type() == org.babblelang.runtime.jvm.BFloat16.class)) {
                    return true;
                }
            }
            if ("NAN".equals(member)) {
                Type recv = checker.walk.types.get(sel.target());
                if (recv instanceof Type.Module mod) {
                    ModuleDescriptor desc = mod.module();
                    if (desc != null
                            && ((desc.name() != null && desc.name().contains("math"))
                                    || (desc.moduleKey() != null
                                            && desc.moduleKey().contains("math")))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static AstNode unwrapParens(AstNode expr) {
        AstNode cur = expr;
        while (cur instanceof AstExpr.Block b && b.expressions().size() == 1) {
            cur = b.expressions().getFirst();
        }
        return cur;
    }
}
