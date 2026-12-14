package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.CaptureFieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;

/**
 * Emits per-evaluation heap {@code BabbleClassVal} envelopes for nested/capturing Babble classes,
 * objects, and interfaces ({@code BIP050-I2}).
 */
final class CppPerEvalTypeEmitter {
    private CppPerEvalTypeEmitter() {}

    static CppVal emitPerEvalClassExpr(
            CppFunctionEmitter fe, EmitCtx ctx, ClassInfo ci, ExprMeta meta, int site) {
        String evRaw = ctx.nextTemp("ev_cls");
        String evAny = ctx.nextTemp("ev_any");
        ctx.emitLine(
                "auto* "
                        + evRaw
                        + " = babble::bb_alloc_raw<"
                        + ci.evalStructName
                        + ">(babble::TypeIds::kClassVal);");
        ctx.emitLine(evRaw + "->represented_type_id = " + ci.runtimeTypeId + "u;");
        ctx.emitLine(evRaw + "->is_interface = false;");
        ctx.emitLine(
                evRaw + "->name = " + CppNameMangler.formatCStringLiteral(ci.shape.name()) + ";");
        ctx.emitLine(
                evRaw
                        + "->ctor_call_fn = "
                        + (ci.hir.isObject() ? "nullptr" : "&" + ci.structName + "_generic_ctor")
                        + ";");
        ctx.emitLine(evRaw + "->static_get_fn = &" + ci.evalStructName + "_sget;");
        ctx.emitLine(evRaw + "->static_set_fn = &" + ci.evalStructName + "_sset;");
        ctx.emitLine(evRaw + "->env_destroy = &" + ci.evalStructName + "_destroy;");
        ctx.emitLine(evRaw + "->env_trace_mut = &" + ci.evalStructName + "_trace;");
        ctx.emitLine(evRaw + "->env_clear_mut = &" + ci.evalStructName + "_clear;");
        for (CaptureFieldInfo cfi : ci.captures) {
            if (!cfi.isOuter()) continue;
            String capT =
                    cfi.isCell()
                            ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                    + cfi.storageType().cppName()
                                    + ">>"
                            : cfi.storageType().cppName();
            String initVal =
                    cfi.isCell()
                            ? fe.closures.readCurrentCellHandleExpr(
                                    ctx, cfi.var(), cfi.storageType())
                            : fe.exprs
                                    .coerce(
                                            ctx,
                                            fe.exprs.readVarOrCaptureValue(ctx, cfi.var(), meta),
                                            cfi.storageType(),
                                            meta.line())
                                    .expr();
            ctx.emitLine(
                    "new (&" + evRaw + "->" + cfi.cppName() + ") " + capT + "(" + initVal + ");");
        }
        for (IfaceInfo ii : ci.implementedIfaces) {
            if (!ii.captures.isEmpty()) {
                ctx.emitLine(
                        "new (&"
                                + evRaw
                                + "->_ev_if_"
                                + ii.ifaceId
                                + ") babble::BabbleAny(g_last_ev_if_"
                                + ii.ifaceId
                                + ");");
            }
        }
        for (var se : ci.staticFieldGlobals.entrySet()) {
            CppType st = ci.staticFieldTypes.get(se.getKey());
            if (!st.isTriviallyDestructible()) {
                ctx.emitLine(
                        "new (&"
                                + evRaw
                                + "->"
                                + se.getValue()
                                + ") "
                                + st.cppName()
                                + "("
                                + st.defaultInitExpr()
                                + ");");
            } else {
                ctx.emitLine(evRaw + "->" + se.getValue() + " = " + st.defaultInitExpr() + ";");
            }
            ctx.emitLine(evRaw + "->" + se.getValue() + "_def = false;");
        }
        ctx.emitLine(
                "babble::BabbleAny "
                        + evAny
                        + " = babble::BabbleAny::adopt(reinterpret_cast<babble::BabbleObj*>("
                        + evRaw
                        + "));");

        ClassInfo prevOwnerCls = ctx.ownerClass;
        IfaceInfo prevOwnerIf = ctx.ownerIface;
        String prevThisExpr = ctx.thisExpr;
        CppType prevThisType = ctx.thisType;
        String prevPerEval = ctx.perEvalClassValExpr;
        ctx.ownerClass = ci;
        ctx.ownerIface = null;
        ctx.thisExpr = evAny;
        ctx.thisType = CppTypes.ANY_NON_NULL;
        ctx.perEvalClassValExpr = evAny;
        try {
            for (HirExpr s : ci.hir.body()) {
                if (s instanceof HirExpr.Def d
                        && d.target() != null
                        && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                    fe.objectRuntime.emitStaticMemberDef(
                            ctx, evRaw + "->", ci.staticFieldGlobals, ci.staticFieldTypes, d);
                }
            }
            if (ci.hir.staticBlock() != null) {
                for (HirExpr s : ci.hir.staticBlock().body()) {
                    if (s instanceof HirExpr.Def d
                            && d.target() != null
                            && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                        fe.objectRuntime.emitStaticMemberDef(
                                ctx, evRaw + "->", ci.staticFieldGlobals, ci.staticFieldTypes, d);
                    } else {
                        fe.emitStmt(ctx, s);
                    }
                }
            }
        } finally {
            ctx.ownerClass = prevOwnerCls;
            ctx.ownerIface = prevOwnerIf;
            ctx.thisExpr = prevThisExpr;
            ctx.thisType = prevThisType;
            ctx.perEvalClassValExpr = prevPerEval;
        }

        if (ci.hir.isObject()) {
            CtorInfo ctor = ci.ctors.get(0);
            List<String> cArgs = new ArrayList<>();
            cArgs.add(evAny);
            if (ctor.hasOptMask()) cArgs.add("0ULL");
            String call = ctor.cppName() + "(" + String.join(", ", cArgs) + ")";
            return new CppVal(
                    "babble::bcall<" + site + "u>([&]() { return " + call + "; })",
                    ctor.returnType());
        }
        return new CppVal(evAny, CppTypes.ANY_NON_NULL);
    }

    static CppVal emitPerEvalInterfaceExpr(
            CppFunctionEmitter fe, EmitCtx ctx, IfaceInfo ii, ExprMeta meta) {
        String evRaw = ctx.nextTemp("ev_if");
        String evAny = ctx.nextTemp("ev_if_any");
        ctx.emitLine(
                "auto* "
                        + evRaw
                        + " = babble::bb_alloc_raw<"
                        + ii.evalStructName
                        + ">(babble::TypeIds::kClassVal);");
        ctx.emitLine(evRaw + "->represented_type_id = " + ii.ifaceId + "u;");
        ctx.emitLine(evRaw + "->is_interface = true;");
        ctx.emitLine(
                evRaw
                        + "->name = "
                        + CppNameMangler.formatCStringLiteral(ii.hir.displayName())
                        + ";");
        ctx.emitLine(evRaw + "->ctor_call_fn = nullptr;");
        ctx.emitLine(evRaw + "->static_get_fn = &" + ii.evalStructName + "_sget;");
        ctx.emitLine(evRaw + "->static_set_fn = &" + ii.evalStructName + "_sset;");
        ctx.emitLine(evRaw + "->env_destroy = &" + ii.evalStructName + "_destroy;");
        ctx.emitLine(evRaw + "->env_trace_mut = &" + ii.evalStructName + "_trace;");
        ctx.emitLine(evRaw + "->env_clear_mut = &" + ii.evalStructName + "_clear;");
        for (CaptureFieldInfo cfi : ii.captures) {
            String capT =
                    cfi.isCell()
                            ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                    + cfi.storageType().cppName()
                                    + ">>"
                            : cfi.storageType().cppName();
            String initVal =
                    cfi.isCell()
                            ? fe.closures.readCurrentCellHandleExpr(
                                    ctx, cfi.var(), cfi.storageType())
                            : fe.exprs
                                    .coerce(
                                            ctx,
                                            fe.exprs.readVarOrCaptureValue(ctx, cfi.var(), meta),
                                            cfi.storageType(),
                                            meta.line())
                                    .expr();
            ctx.emitLine(
                    "new (&" + evRaw + "->" + cfi.cppName() + ") " + capT + "(" + initVal + ");");
        }
        for (var se : ii.staticFieldGlobals.entrySet()) {
            CppType st = ii.staticFieldTypes.get(se.getKey());
            if (!st.isTriviallyDestructible()) {
                ctx.emitLine(
                        "new (&"
                                + evRaw
                                + "->"
                                + se.getValue()
                                + ") "
                                + st.cppName()
                                + "("
                                + st.defaultInitExpr()
                                + ");");
            } else {
                ctx.emitLine(evRaw + "->" + se.getValue() + " = " + st.defaultInitExpr() + ";");
            }
            ctx.emitLine(evRaw + "->" + se.getValue() + "_def = false;");
        }
        ctx.emitLine(
                "babble::BabbleAny "
                        + evAny
                        + " = babble::BabbleAny::adopt(reinterpret_cast<babble::BabbleObj*>("
                        + evRaw
                        + "));");

        ClassInfo prevOwnerCls = ctx.ownerClass;
        IfaceInfo prevOwnerIf = ctx.ownerIface;
        String prevThisExpr = ctx.thisExpr;
        CppType prevThisType = ctx.thisType;
        String prevPerEval = ctx.perEvalClassValExpr;
        ctx.ownerClass = null;
        ctx.ownerIface = ii;
        ctx.thisExpr = evAny;
        ctx.thisType = CppTypes.ANY_NON_NULL;
        ctx.perEvalClassValExpr = evAny;
        try {
            for (HirExpr s : ii.hir.body()) {
                if (s instanceof HirExpr.Def d
                        && d.target() != null
                        && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                    fe.objectRuntime.emitStaticMemberDef(
                            ctx, evRaw + "->", ii.staticFieldGlobals, ii.staticFieldTypes, d);
                }
            }
            if (ii.hir.staticBlock() != null) {
                for (HirExpr s : ii.hir.staticBlock().body()) {
                    if (s instanceof HirExpr.Def d
                            && d.target() != null
                            && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                        fe.objectRuntime.emitStaticMemberDef(
                                ctx, evRaw + "->", ii.staticFieldGlobals, ii.staticFieldTypes, d);
                    } else {
                        fe.emitStmt(ctx, s);
                    }
                }
            }
        } finally {
            ctx.ownerClass = prevOwnerCls;
            ctx.ownerIface = prevOwnerIf;
            ctx.thisExpr = prevThisExpr;
            ctx.thisType = prevThisType;
            ctx.perEvalClassValExpr = prevPerEval;
        }
        if (!ii.captures.isEmpty()) {
            ctx.emitLine("g_last_ev_if_" + ii.ifaceId + " = " + evAny + ";");
        }
        return new CppVal(evAny, CppTypes.ANY_NON_NULL);
    }
}
