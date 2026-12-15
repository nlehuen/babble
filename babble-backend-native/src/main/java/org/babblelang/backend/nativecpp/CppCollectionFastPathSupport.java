package org.babblelang.backend.nativecpp;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirExpr;

/**
 * Unboxed {@code int32_t} and {@code RcStr} fast paths for {@code BabbleMap} and {@code BabbleSet}
 * SwissTable lookups and removals, avoiding heap {@code BoxInt} allocation and {@code BabbleAny}
 * reference-count churn ({@code BIP050}).
 */
final class CppCollectionFastPathSupport {
    private CppCollectionFastPathSupport() {}

    static CppVal emitSetContainsOrRemove(
            CppFunctionEmitter fe,
            EmitCtx ctx,
            String sp,
            String baseFn,
            HirExpr keyExpr,
            int site,
            int line) {
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        CppVal kv = fe.exprs.eval(ctx, keyExpr);
        String call =
                switch (classifyKey(kv)) {
                    case INT -> sp + "->" + baseFn + "_i32(" + kv.expr() + ", " + site + "u)";
                    case STR -> sp + "->" + baseFn + "_str(" + kv.expr() + ", " + site + "u)";
                    case ANY ->
                            sp
                                    + "->"
                                    + baseFn
                                    + "("
                                    + fe.exprs.boxToAnyExpr(ctx, kv, line)
                                    + ", "
                                    + site
                                    + "u)";
                };
        return new CppVal(call, boolT);
    }

    static CppVal emitMapLookupOrRemove(
            CppFunctionEmitter fe,
            EmitCtx ctx,
            String mp,
            String baseFn,
            HirExpr keyExpr,
            CppType outT,
            int site,
            int line) {
        CppVal kv = fe.exprs.eval(ctx, keyExpr);
        String call =
                switch (classifyKey(kv)) {
                    case INT -> mp + "->" + baseFn + "_i32(" + kv.expr() + ", " + site + "u)";
                    case STR -> mp + "->" + baseFn + "_str(" + kv.expr() + ", " + site + "u)";
                    case ANY ->
                            mp
                                    + "->"
                                    + baseFn
                                    + "("
                                    + fe.exprs.boxToAnyExpr(ctx, kv, line)
                                    + ", "
                                    + site
                                    + "u)";
                };
        if ("contains_key".equals(baseFn)) {
            return new CppVal(call, new CppType.Scalar(PrimitiveKind.BOOL));
        }
        return fe.exprs.coerce(ctx, new CppVal(call, CppTypes.ANY), outT, line);
    }

    static CppVal emitMapGetOrDefault(
            CppFunctionEmitter fe,
            EmitCtx ctx,
            String mp,
            List<HirExpr> args,
            CppType outT,
            int site,
            int line) {
        CppVal kv = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, args.get(0)));
        String defAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(1)), line);
        String call =
                switch (classifyKey(kv)) {
                    case INT ->
                            mp
                                    + "->get_or_default_i32("
                                    + kv.expr()
                                    + ", "
                                    + defAny
                                    + ", "
                                    + site
                                    + "u)";
                    case STR ->
                            mp
                                    + "->get_or_default_str("
                                    + kv.expr()
                                    + ", "
                                    + defAny
                                    + ", "
                                    + site
                                    + "u)";
                    case ANY ->
                            mp
                                    + "->get_or_default("
                                    + fe.exprs.boxToAnyExpr(ctx, kv, line)
                                    + ", "
                                    + defAny
                                    + ", "
                                    + site
                                    + "u)";
                };
        return fe.exprs.coerce(ctx, new CppVal(call, CppTypes.ANY), outT, line);
    }

    private enum KeyKind {
        INT,
        STR,
        ANY
    }

    private static KeyKind classifyKey(CppVal kv) {
        if (kv.type() instanceof CppType.Scalar sc && sc.kind() == PrimitiveKind.INT) {
            return KeyKind.INT;
        }
        if (kv.type() instanceof CppType.Str) {
            return KeyKind.STR;
        }
        return KeyKind.ANY;
    }
}
