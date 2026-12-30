package org.babblelang.opt.hir.ad;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirCaptureFreeAnalysis;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * Analytical JVP and VJP {@link HirExpr} rules for floating-point scalar operators, {@code
 * std/math.*} elementary functions, and {@code java.lang.Math.*} calls ({@code BIP107}).
 */
public final class HirAdScalarRules {

    private static final double LN_2 = 0.6931471805599453;
    private static final double LN_10 = 2.302585092994046;
    private static final double DEG_TO_RAD = Math.PI / 180.0;
    private static final double RAD_TO_DEG = 180.0 / Math.PI;

    /**
     * {@code std/math} and {@code java.lang.Math} functions with an analytic rule here. Any other
     * {@code std/math} function ({@code lerp}, {@code clamp}, {@code smoothstep}, …) is
     * differentiated through its own body.
     */
    private static final Set<String> RULES =
            Set.of(
                    "sin",
                    "cos",
                    "tan",
                    "asin",
                    "acos",
                    "atan",
                    "sinh",
                    "cosh",
                    "tanh",
                    "exp",
                    "fastExp",
                    "expm1",
                    "log",
                    "log2",
                    "log10",
                    "log1p",
                    "sqrt",
                    "rsqrt",
                    "cbrt",
                    "abs",
                    "toRadians",
                    "toDegrees",
                    "floor",
                    "ceil",
                    "rint",
                    "round",
                    "trunc",
                    "signum",
                    "atan2",
                    "hypot",
                    "pow",
                    "max",
                    "min",
                    "copySign",
                    "scalb",
                    "fma");

    private static final String MODULE = "std/math";

    private HirAdScalarRules() {}

    /** Whether the elementary function {@code name} has an analytic derivative rule. */
    public static boolean hasRule(String name) {
        return RULES.contains(name);
    }

    /** Whether {@code function} of {@code module} is a {@code std/math} function with a rule. */
    public static boolean isElementary(String module, String function) {
        return MODULE.equals(module) && hasRule(function);
    }

    static boolean isFloatKind(PrimitiveKind k) {
        return k == PrimitiveKind.FLOAT
                || k == PrimitiveKind.DOUBLE
                || k == PrimitiveKind.FLOAT16
                || k == PrimitiveKind.BFLOAT16;
    }

    /**
     * Returns the elementary math function name if {@code call} invokes {@code std/math.<fn>}, a
     * cloned {@code $imp$<fn>} from {@code std/math}, or {@code java.lang.Math.<fn>}, else {@code
     * null}. Functions without a rule also give {@code null}.
     */
    static String resolveMathOpName(HirExpr.Call call) {
        String name = mathFunctionName(call);
        return name != null && hasRule(name) ? name : null;
    }

    private static String mathFunctionName(HirExpr.Call call) {
        return switch (call.target()) {
            case HirCallTarget.DirectBabble db when db.externalTarget() != null ->
                    MODULE.equals(db.externalTarget().moduleName())
                            ? db.externalTarget().exportName()
                            : null;
            case HirCallTarget.JavaMethod jm ->
                    jm.target().method().getDeclaringClass() == Math.class
                                    || jm.target().method().getDeclaringClass() == StrictMath.class
                            ? jm.target().method().getName()
                            : null;
            case HirCallTarget.Dynamic _
                    when call.receiver() instanceof HirExpr.FieldGet fg
                            && fg.target() instanceof HirFieldTarget.ModuleExport me
                            && MODULE.equals(me.target().moduleName()) ->
                    me.target().name();
            default -> null;
        };
    }

    private record StdMathTarget(
            LoweringTargets.ExportedFunctionTarget fnTarget,
            LoweringTargets.ModuleExportTarget exportTarget) {}

    private static HirExpr extractStdMathModuleExpr(HirExpr.Call origCall, int line) {
        if (origCall != null && origCall.receiver() != null) {
            HirExpr recv = origCall.receiver();
            if (recv instanceof HirExpr.OverloadSelect os) {
                recv = os.set();
            }
            if (recv instanceof HirExpr.FieldGet fg
                    && fg.target() instanceof HirFieldTarget.ModuleExport
                    && fg.receiver() != null
                    && !(fg.receiver() instanceof HirExpr.Const cst && cst.value() == null)) {
                return fg.receiver();
            }
        }
        return HirAdContext.importStd(MODULE, line);
    }

    /**
     * Emits a portable direct call to {@code std/math.<name>} via its {@link
     * LoweringTargets.ExportedFunctionTarget} when {@code std/math} is linked (preserving
     * higher-order AD across {@code sin}/{@code cos}/{@code sinh}/{@code cosh}/{@code pow}/{@code
     * log} on JVM, {@code forcePortable} JVM, and WebAssembly 3.0).
     */
    private static HirExpr callStdMath(
            HirAdContext ctx,
            HirExpr.Call origCall,
            String name,
            List<HirExpr> doubleArgs,
            int line) {
        StdMathTarget hit = findStdMathExportTarget(ctx, name, doubleArgs.size());
        if (hit != null) {
            LoweringTargets.ExportedFunctionTarget ext = hit.fnTarget();
            HirExpr calleeExpr;
            if (ext.captureFreeStatic()) {
                calleeExpr = HirAdContext.constNull(line);
            } else {
                var meta = HirAdContext.meta(line, PrimitiveKind.NONE);
                HirExpr modRecv = extractStdMathModuleExpr(origCall, line);
                HirExpr field = HirExpr.FieldGet.moduleExport(modRecv, hit.exportTarget(), meta);
                calleeExpr =
                        ext.overloadAltIndex() >= 0
                                ? new HirExpr.OverloadSelect(
                                        field, ext.overloadAltIndex(), "", true, meta)
                                : field;
            }
            return HirExpr.Call.directBabble(
                    calleeExpr,
                    -1,
                    ext,
                    doubleArgs,
                    HirAdContext.identityBinding(doubleArgs.size()),
                    HirAdContext.meta(line, PrimitiveKind.DOUBLE));
        }
        // Fallback when only java.lang.Math was used (JVM-only scripts without import("std/math"))
        try {
            Class<?>[] pts = new Class<?>[doubleArgs.size()];
            java.util.Arrays.fill(pts, double.class);
            java.lang.reflect.Method m = Math.class.getMethod(name, pts);
            return HirExpr.Call.javaMethod(
                    HirAdContext.constNull(line),
                    "Math",
                    line,
                    true,
                    new LoweringTargets.JavaCallTarget(m, true, false, false),
                    doubleArgs,
                    HirAdContext.meta(line, PrimitiveKind.DOUBLE));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("Missing std/math function: " + name, e);
        }
    }

    private static StdMathTarget findStdMathExportTarget(HirAdContext ctx, String name, int arity) {
        PrimitiveKind[] doubles = new PrimitiveKind[arity];
        Arrays.fill(doubles, PrimitiveKind.DOUBLE);
        for (HirModule mod : ctx.importedRawHirs.values()) {
            if (!MODULE.equals(mod.sourceName())) {
                continue;
            }
            HirModule synced = HirCaptureFreeAnalysis.syncOwnExportedFunctions(mod);
            for (LoweringTargets.ExportedFunctionTarget t :
                    synced.ownExportedFunctions().values()) {
                if (name.equals(t.exportName())
                        && Arrays.equals(doubles, t.signature().parameterKinds())) {
                    int index = Arrays.asList(synced.exports()).indexOf(name);
                    return new StdMathTarget(
                            t,
                            new LoweringTargets.ModuleExportTarget(
                                    index, name, t.moduleName(), t.moduleKey(), true));
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- Binary arithmetic JVP / VJP

    static HirExpr binaryJvp(
            HirExpr.BinaryOp op,
            HirExpr a,
            HirExpr da,
            HirExpr b,
            HirExpr db,
            PrimitiveKind kind,
            int line) {
        return switch (op) {
            case ADD -> HirAdContext.scalarBin(HirExpr.BinaryOp.ADD, da, db, kind, line);
            case SUB -> HirAdContext.scalarBin(HirExpr.BinaryOp.SUB, da, db, kind, line);
            case MUL ->
                    HirAdContext.scalarBin(
                            HirExpr.BinaryOp.ADD,
                            HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, da, b, kind, line),
                            HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, a, db, kind, line),
                            kind,
                            line);
            case DIV -> {
                HirExpr num =
                        HirAdContext.scalarBin(
                                HirExpr.BinaryOp.SUB,
                                HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, da, b, kind, line),
                                HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, a, db, kind, line),
                                kind,
                                line);
                HirExpr den = HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, b, b, kind, line);
                yield HirAdContext.scalarBin(HirExpr.BinaryOp.DIV, num, den, kind, line);
            }
            default -> throw unknownOperator(op, line);
        };
    }

    static HirExpr binaryVjpLeft(
            HirExpr.BinaryOp op, HirExpr cot, HirExpr b, PrimitiveKind kind, int line) {
        return switch (op) {
            case ADD, SUB -> cot;
            case MUL -> HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, cot, b, kind, line);
            case DIV -> HirAdContext.scalarBin(HirExpr.BinaryOp.DIV, cot, b, kind, line);
            default -> throw unknownOperator(op, line);
        };
    }

    static HirExpr binaryVjpRight(
            HirExpr.BinaryOp op, HirExpr cot, HirExpr a, HirExpr b, PrimitiveKind kind, int line) {
        return switch (op) {
            case ADD -> cot;
            case SUB -> HirAdContext.scalarNeg(cot, kind, line);
            case MUL -> HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, cot, a, kind, line);
            case DIV -> {
                HirExpr num = HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, cot, a, kind, line);
                HirExpr den = HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, b, b, kind, line);
                yield HirAdContext.scalarNeg(
                        HirAdContext.scalarBin(HirExpr.BinaryOp.DIV, num, den, kind, line),
                        kind,
                        line);
            }
            default -> throw unknownOperator(op, line);
        };
    }

    private static BabbleException unknownOperator(HirExpr.BinaryOp op, int line) {
        return new BabbleException(
                "Cannot differentiate operator " + op.symbol() + " at line " + line);
    }

    // ---------------------------------------------------------------- Elementary math JVP & VJP

    static HirExpr mathJvp(
            HirAdContext ctx,
            HirExpr.Call origCall,
            String fn,
            List<HirExpr> primals,
            List<HirExpr> tangents,
            HirExpr y,
            PrimitiveKind outKind,
            int line) {
        HirExpr[] partials = mathPartials(ctx, origCall, fn, primals, y, line);
        HirExpr sum = null;
        for (int i = 0; i < partials.length; i++) {
            HirExpr term = dMul(partials[i], tangents.get(i), line);
            sum = sum == null ? term : dAdd(sum, term, line);
        }
        return HirAdContext.coerceToKind(sum, outKind, line);
    }

    /** The cotangents of the arguments; an integer has null. */
    static HirExpr[] mathVjpPartials(
            HirAdContext ctx,
            HirExpr.Call origCall,
            String fn,
            List<HirExpr> primals,
            HirExpr y,
            HirExpr cotY,
            int line) {
        HirExpr[] out = mathPartials(ctx, origCall, fn, primals, y, line);
        for (int i = 0; i < out.length; i++) {
            PrimitiveKind kind = primals.get(i).meta().kind();
            out[i] =
                    isFloatKind(kind)
                            ? HirAdContext.coerceToKind(dMul(cotY, out[i], line), kind, line)
                            : null;
        }
        return out;
    }

    /** The derivative of {@code y = fn(primals)} by each argument. */
    private static HirExpr[] mathPartials(
            HirAdContext ctx,
            HirExpr.Call origCall,
            String fn,
            List<HirExpr> primals,
            HirExpr y,
            int line) {
        HirExpr yd = HirAdContext.coerceToKind(y, PrimitiveKind.DOUBLE, line);
        HirExpr[] x =
                primals.stream()
                        .map(p -> HirAdContext.coerceToKind(p, PrimitiveKind.DOUBLE, line))
                        .toArray(HirExpr[]::new);
        return switch (x.length) {
            case 1 -> new HirExpr[] {unaryMathDerivative(ctx, origCall, fn, x[0], yd, line)};
            case 2 -> binaryMathPartials(ctx, origCall, fn, x[0], x[1], yd, line);
            // fma(a, b, c) = a * b + c
            default -> new HirExpr[] {x[1], x[0], HirAdContext.constDouble(1.0, line)};
        };
    }

    private static HirExpr unaryMathDerivative(
            HirAdContext ctx, HirExpr.Call origCall, String fn, HirExpr x, HirExpr y, int line) {
        HirExpr zero = HirAdContext.constDouble(0.0, line);
        HirExpr one = HirAdContext.constDouble(1.0, line);
        return switch (fn) {
            case "sin" -> callStdMath(ctx, origCall, "cos", List.of(x), line);
            case "cos" ->
                    HirAdContext.scalarNeg(
                            callStdMath(ctx, origCall, "sin", List.of(x), line),
                            PrimitiveKind.DOUBLE,
                            line);
            case "tan" -> dAdd(one, dMul(y, y, line), line);
            case "asin" ->
                    dDiv(one, HirAdContext.mathSqrt(dSub(one, dMul(x, x, line), line), line), line);
            case "acos" ->
                    HirAdContext.scalarNeg(
                            dDiv(
                                    one,
                                    HirAdContext.mathSqrt(dSub(one, dMul(x, x, line), line), line),
                                    line),
                            PrimitiveKind.DOUBLE,
                            line);
            case "atan" -> dDiv(one, dAdd(one, dMul(x, x, line), line), line);
            case "sinh" -> callStdMath(ctx, origCall, "cosh", List.of(x), line);
            case "cosh" -> callStdMath(ctx, origCall, "sinh", List.of(x), line);
            case "tanh" -> dSub(one, dMul(y, y, line), line);
            case "exp", "fastExp" -> y;
            case "expm1" -> dAdd(y, one, line);
            case "log" -> dDiv(one, x, line);
            case "log2" -> dDiv(one, dMul(x, HirAdContext.constDouble(LN_2, line), line), line);
            case "log10" -> dDiv(one, dMul(x, HirAdContext.constDouble(LN_10, line), line), line);
            case "log1p" -> dDiv(one, dAdd(one, x, line), line);
            case "sqrt" -> dDiv(HirAdContext.constDouble(0.5, line), y, line);
            case "rsqrt" ->
                    dMul(
                            HirAdContext.constDouble(-0.5, line),
                            dMul(y, dMul(y, y, line), line),
                            line);
            case "cbrt" ->
                    dDiv(
                            one,
                            dMul(HirAdContext.constDouble(3.0, line), dMul(y, y, line), line),
                            line);
            case "abs" ->
                    dIf(
                            HirExpr.BinaryOp.GT,
                            x,
                            zero,
                            one,
                            dIf(
                                    HirExpr.BinaryOp.LT,
                                    x,
                                    zero,
                                    HirAdContext.constDouble(-1.0, line),
                                    zero,
                                    line),
                            line);
            case "toRadians" -> HirAdContext.constDouble(DEG_TO_RAD, line);
            case "toDegrees" -> HirAdContext.constDouble(RAD_TO_DEG, line);
            // floor, ceil, rint, round, trunc and signum are piecewise constant
            default -> zero;
        };
    }

    private static HirExpr[] binaryMathPartials(
            HirAdContext ctx,
            HirExpr.Call origCall,
            String fn,
            HirExpr a,
            HirExpr b,
            HirExpr y,
            int line) {
        HirExpr zero = HirAdContext.constDouble(0.0, line);
        HirExpr one = HirAdContext.constDouble(1.0, line);
        return switch (fn) {
            case "atan2" -> {
                HirExpr den = dAdd(dMul(a, a, line), dMul(b, b, line), line);
                yield new HirExpr[] {
                    dDiv(b, den, line),
                    HirAdContext.scalarNeg(dDiv(a, den, line), PrimitiveKind.DOUBLE, line)
                };
            }
            case "hypot" ->
                    new HirExpr[] {
                        dIf(HirExpr.BinaryOp.EQ, y, zero, zero, dDiv(a, y, line), line),
                        dIf(HirExpr.BinaryOp.EQ, y, zero, zero, dDiv(b, y, line), line)
                    };
            case "pow" ->
                    new HirExpr[] {
                        dMul(
                                b,
                                callStdMath(
                                        ctx, origCall, "pow", List.of(a, dSub(b, one, line)), line),
                                line),
                        dIf(
                                HirExpr.BinaryOp.GT,
                                a,
                                zero,
                                dMul(y, callStdMath(ctx, origCall, "log", List.of(a), line), line),
                                zero,
                                line)
                    };
            case "max", "min" -> {
                // Equal arguments share the derivative
                boolean max = fn.equals("max");
                HirExpr da =
                        dIf(
                                HirExpr.BinaryOp.EQ,
                                a,
                                b,
                                HirAdContext.constDouble(0.5, line),
                                dIf(
                                        max ? HirExpr.BinaryOp.GT : HirExpr.BinaryOp.LT,
                                        a,
                                        b,
                                        one,
                                        zero,
                                        line),
                                line);
                yield new HirExpr[] {da, dSub(one, da, line)};
            }
            case "copySign" -> {
                HirExpr signProd =
                        dMul(
                                HirAdContext.mathCopySign(one, a, line),
                                HirAdContext.mathCopySign(one, b, line),
                                line);
                yield new HirExpr[] {signProd, zero};
            }
            // scalb(a, b) = a * 2^b
            default ->
                    new HirExpr[] {
                        callStdMath(
                                ctx,
                                origCall,
                                "pow",
                                List.of(HirAdContext.constDouble(2.0, line), b),
                                line),
                        zero
                    };
        };
    }

    /** {@code x} where {@code a op b}, and otherwise {@code y}. */
    private static HirExpr dIf(
            HirExpr.BinaryOp op, HirExpr a, HirExpr b, HirExpr x, HirExpr y, int line) {
        return new HirExpr.If(
                HirAdContext.scalarCmp(op, a, b, PrimitiveKind.DOUBLE, line),
                x,
                y,
                HirAdContext.meta(line, PrimitiveKind.DOUBLE));
    }

    private static HirExpr dAdd(HirExpr a, HirExpr b, int line) {
        return HirAdContext.scalarBin(HirExpr.BinaryOp.ADD, a, b, PrimitiveKind.DOUBLE, line);
    }

    private static HirExpr dSub(HirExpr a, HirExpr b, int line) {
        return HirAdContext.scalarBin(HirExpr.BinaryOp.SUB, a, b, PrimitiveKind.DOUBLE, line);
    }

    private static HirExpr dMul(HirExpr a, HirExpr b, int line) {
        return HirAdContext.scalarBin(HirExpr.BinaryOp.MUL, a, b, PrimitiveKind.DOUBLE, line);
    }

    private static HirExpr dDiv(HirExpr a, HirExpr b, int line) {
        return HirAdContext.scalarBin(HirExpr.BinaryOp.DIV, a, b, PrimitiveKind.DOUBLE, line);
    }
}
