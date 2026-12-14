package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;

/**
 * Emits static C ABI {@code extern "C"} symbol bindings ({@code axiom native.c.<sym>: fn ...}) via
 * {@code BABBLE_ASM_CSYM} (avoiding C++ standard-header prototype conflicts while compiling to a
 * direct {@code call <sym>}) and internal POSIX/runtime PAL calls ({@code axiom native.rt.<sym>: fn
 * ...}) ({@code BIP050-D8}, {@code BIP050-I3}, {@code BIP051-D20}).
 */
final class CppFfiEmitter {
    record NativeImportBinding(LoweringTargets.NativeImportSpec spec, String cppAliasName) {}

    private final Map<String, NativeImportBinding> cImports = new LinkedHashMap<>();
    private final Map<String, LoweringTargets.NativeImportSpec> rtImports = new LinkedHashMap<>();

    void registerModules(List<CppProgramLinker.ModuleEntry> modules) {
        int idx = 0;
        for (CppProgramLinker.ModuleEntry me : modules) {
            for (LoweringTargets.NativeImportSpec spec : me.input.hir().nativeImports()) {
                String key = spec.namespace() + "." + spec.symbol();
                if ("c".equals(spec.namespace())) {
                    if (!cImports.containsKey(key)) {
                        String alias =
                                "bb_c_ffi_"
                                        + (idx++)
                                        + "_"
                                        + CppNameMangler.sanitize(spec.symbol());
                        cImports.put(key, new NativeImportBinding(spec, alias));
                    }
                } else if ("rt".equals(spec.namespace())) {
                    rtImports.putIfAbsent(key, spec);
                }
            }
        }
    }

    void emitExternCDeclarations(StringBuilder declSb) {
        if (cImports.isEmpty()) {
            return;
        }
        for (NativeImportBinding b : cImports.values()) {
            LoweringTargets.NativeImportSpec spec = b.spec();
            declSb.append("extern \"C\" ")
                    .append(cAbiReturnType(spec))
                    .append(' ')
                    .append(b.cppAliasName())
                    .append('(');
            for (int i = 0; i < spec.paramKinds().length; i++) {
                if (i > 0) declSb.append(", ");
                declSb.append(cAbiParamType(spec.paramKinds()[i], spec.paramIsString()[i]));
            }
            declSb.append(')');
            if (spec.nothrow()) {
                declSb.append(" noexcept");
            }
            declSb.append(" BABBLE_ASM_CSYM(")
                    .append(CppNameMangler.formatCStringLiteral(spec.symbol()))
                    .append(");\n");
        }
    }

    private static String cAbiParamType(PrimitiveKind kind, boolean isString) {
        if (isString) {
            return "const char*";
        }
        return CppTypes.primitiveCppName(kind);
    }

    private static String cAbiReturnType(LoweringTargets.NativeImportSpec spec) {
        if (spec.returnIsVoid()) {
            return "void";
        }
        if (spec.returnIsString()) {
            return "const char*";
        }
        return CppTypes.primitiveCppName(spec.returnKind());
    }

    CppVal tryEmitNativeAxiomCall(
            CppFunctionEmitter fe, EmitCtx ctx, HirExpr callee, HirExpr.DynamicCall call) {
        if (!(callee instanceof HirExpr.DynamicSelect fnSel)
                || fnSel.safe()
                || !(fnSel.receiver() instanceof HirExpr.DynamicSelect nsSel)
                || nsSel.safe()
                || !(nsSel.receiver() instanceof HirExpr.NameRead rootNr)
                || !"native".equals(rootNr.name())
                || isShadowed(ctx, "native")) {
            return null;
        }
        String ns = nsSel.memberName();
        String sym = fnSel.memberName();
        String key = ns + "." + sym;
        if ("c".equals(ns)) {
            NativeImportBinding b = cImports.get(key);
            if (b != null) {
                return emitStaticCFfiCall(fe, ctx, b, call.args(), call.meta());
            }
        } else if ("rt".equals(ns)) {
            LoweringTargets.NativeImportSpec spec = rtImports.get(key);
            if (spec != null) {
                return emitRuntimePalCall(fe, ctx, spec, call.args(), call.meta());
            }
        }
        return null;
    }

    private static boolean isShadowed(EmitCtx ctx, String name) {
        if (ctx.module.globals.containsKey(name)) {
            return true;
        }
        for (int i = ctx.nsScopes.size() - 1; i >= 0; i--) {
            if (ctx.nsScopes.get(i).containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    private CppVal emitStaticCFfiCall(
            CppFunctionEmitter fe,
            EmitCtx ctx,
            NativeImportBinding b,
            List<HirCallArg> args,
            ExprMeta meta) {
        LoweringTargets.NativeImportSpec spec = b.spec();
        List<String> cArgs = new ArrayList<>(args.size());
        for (int i = 0; i < args.size() && i < spec.paramKinds().length; i++) {
            HirExpr argExpr = args.get(i).value();
            if (spec.paramIsString()[i]) {
                CppVal sv = fe.exprs.evalCoerced(ctx, argExpr, CppTypes.STR_NULLABLE);
                String tmp = ctx.nextTemp("cstr");
                ctx.emitLine("babble::RcStr " + tmp + " = " + sv.expr() + ";");
                cArgs.add("(" + tmp + ".is_null() ? nullptr : " + tmp + ".c_str())");
            } else {
                CppType pt = new CppType.Scalar(spec.paramKinds()[i]);
                CppVal pv = fe.exprs.evalCoerced(ctx, argExpr, pt);
                String tmp = ctx.nextTemp("carg");
                ctx.emitLine(pt.cppName() + " " + tmp + " = " + pv.expr() + ";");
                cArgs.add(tmp);
            }
        }
        String rawCall = b.cppAliasName() + "(" + String.join(", ", cArgs) + ")";
        if (spec.returnIsVoid()) {
            ctx.emitLine(rawCall + ";");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        if (spec.returnIsString()) {
            String tmp = ctx.nextTemp("cret");
            ctx.emitLine("const char* " + tmp + " = " + rawCall + ";");
            CppType strT = meta.nonNull() ? CppTypes.STR : CppTypes.STR_NULLABLE;
            String wrapped =
                    "(" + tmp + " ? babble::RcStr::from_cstr(" + tmp + ") : babble::RcStr())";
            return new CppVal(wrapped, strT);
        }
        CppType retT = new CppType.Scalar(spec.returnKind());
        return new CppVal(rawCall, retT);
    }

    private CppVal emitRuntimePalCall(
            CppFunctionEmitter fe,
            EmitCtx ctx,
            LoweringTargets.NativeImportSpec spec,
            List<HirCallArg> args,
            ExprMeta meta) {
        if ("sys_collect_cycles".equals(spec.symbol()) && args.isEmpty()) {
            ctx.emitLine("babble::bb_collect_cycles(true);");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        int line = meta.line();
        int site = fe.recordSite(ctx, meta);
        List<String> rtArgs = new ArrayList<>(args.size() + 1);
        for (int i = 0; i < args.size() && i < spec.paramKinds().length; i++) {
            HirExpr argExpr = args.get(i).value();
            if (spec.paramKinds()[i] != PrimitiveKind.NONE) {
                CppType pt = new CppType.Scalar(spec.paramKinds()[i]);
                CppVal pv = fe.exprs.evalCoerced(ctx, argExpr, pt);
                String tmp = ctx.nextTemp("rta");
                ctx.emitLine(pt.cppName() + " " + tmp + " = " + pv.expr() + ";");
                rtArgs.add(tmp);
            } else if (spec.paramIsString()[i]) {
                CppVal sv = fe.exprs.evalCoerced(ctx, argExpr, CppTypes.STR_NULLABLE);
                String tmp = ctx.nextTemp("rts");
                ctx.emitLine("babble::RcStr " + tmp + " = " + sv.expr() + ";");
                rtArgs.add(tmp);
            } else {
                CppVal av = fe.exprs.eval(ctx, argExpr);
                String tmp = ctx.nextTemp("rto");
                ctx.emitLine(
                        "babble::BabbleAny "
                                + tmp
                                + " = "
                                + fe.exprs.boxToAnyExpr(ctx, av, line)
                                + ";");
                rtArgs.add(tmp);
            }
        }
        rtArgs.add(site + "u");
        String callExpr = "babble::rt::" + spec.symbol() + "(" + String.join(", ", rtArgs) + ")";
        if (!spec.nothrow()) {
            callExpr = "babble::bcall<" + site + "u>([&]() { return " + callExpr + "; })";
        }
        if (spec.returnIsVoid()) {
            ctx.emitLine("(void)" + callExpr + ";");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        if (spec.returnKind() != PrimitiveKind.NONE) {
            return new CppVal(callExpr, new CppType.Scalar(spec.returnKind()));
        }
        if (spec.returnIsString()) {
            return new CppVal(callExpr, meta.nonNull() ? CppTypes.STR : CppTypes.STR_NULLABLE);
        }
        CppType targetT = CppTypes.fromMeta(meta, fe.linker.objects.forModule(ctx.module));
        return fe.exprs.coerce(ctx, new CppVal(callExpr, CppTypes.ANY), targetT, line);
    }
}
