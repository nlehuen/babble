package org.babblelang.analysis;

import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.parser.BabbleParser;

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

    static boolean isInsideLiterally(ParserRuleContext ctx) {
        for (ParserRuleContext p = ctx; p != null; p = p.getParent()) {
            if (p instanceof BabbleParser.LiterallyExpressionContext) {
                return true;
            }
        }
        return false;
    }

    static void checkEquality(
            TypeChecker checker,
            String operator,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || TypeChecker.isUnresolved(left)
                || TypeChecker.isUnresolved(right)) {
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
        checker.diagSink.addDiagnostic(
                Diagnostic.error(DiagnosticCode.E0234, msg, span)
                        .primaryLabel("'" + disp + "' is non-nullable")
                        .build());
    }

    static void checkIsTest(
            TypeChecker checker, BabbleParser.IsExpressionContext ctx, Type source, Type target) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || isInsideLiterally(ctx)
                || TypeChecker.isUnresolved(source)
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

    private static boolean isExplicitNaNConstant(
            TypeChecker checker, ParserRuleContext expr, Type type) {
        if (expr == null) {
            return false;
        }
        if (!Type.isFloatingScalar(type)
                && !(type instanceof Type.JavaInstance ji
                        && (ji.type() == Double.class
                                || ji.type() == Float.class
                                || ji.type() == org.babblelang.runtime.jvm.Float16.class
                                || ji.type() == org.babblelang.runtime.jvm.BFloat16.class))) {
            return false;
        }
        ParserRuleContext cur = unwrapParens(expr);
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
        if (cur instanceof BabbleParser.SelectorContext sel) {
            String member = ScopeAnalysis.selectorName(sel);
            if ("NaN".equals(member) && sel.nonOrExpr() != null) {
                Type recv = checker.walk.types.get(sel.nonOrExpr());
                if (recv instanceof Type.JavaClassValue jc
                        && (jc.type() == Double.class
                                || jc.type() == Float.class
                                || jc.type() == org.babblelang.runtime.jvm.Float16.class
                                || jc.type() == org.babblelang.runtime.jvm.BFloat16.class)) {
                    return true;
                }
            }
            if ("NAN".equals(member) && sel.nonOrExpr() != null) {
                Type recv = checker.walk.types.get(sel.nonOrExpr());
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

    private static ParserRuleContext unwrapParens(ParserRuleContext expr) {
        ParserRuleContext cur = ScopeAnalysis.unwrap(expr);
        while (cur instanceof BabbleParser.BlockExpressionContext b
                && b.block().expression().size() == 1) {
            cur = ScopeAnalysis.unwrap(b.block().expression(0));
        }
        return cur;
    }
}
