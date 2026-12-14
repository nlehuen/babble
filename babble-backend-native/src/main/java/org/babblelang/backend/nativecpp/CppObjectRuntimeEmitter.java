package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.CaptureFieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ITableSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirParam;

/**
 * Emits C++17 constructors, {@code object} singletons, {@code static} initializers, and {@code
 * BabbleTypeDesc} memory/equality/formatting hooks ({@code BIP050-I2}).
 */
final class CppObjectRuntimeEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;
    private final CppITableAndTypeTableEmitter itables;

    CppObjectRuntimeEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
        this.objects = fe.linker.objects;
        this.itables = new CppITableAndTypeTableEmitter(fe, objects, this);
    }

    static String ctorParamListSig(ClassInfo ci, CtorInfo ctor) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < ctor.params().size(); i++) {
            HirParam p = ctor.params().get(i);
            CppType pt = ctor.paramTypes().get(i);
            String pName =
                    p.var() != null
                            ? CppNameMangler.localVarName(p.name(), p.var().id())
                            : "p_" + CppNameMangler.sanitize(p.name()) + "_" + i;
            parts.add(pt.cppName() + " " + pName);
        }
        if (ci.perEval) {
            parts.add("babble::BabbleAny _eval_cls");
        } else {
            for (CaptureFieldInfo cfi : ci.captures) {
                if (!cfi.isOuter()) continue;
                String capT =
                        cfi.isCell()
                                ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                        + cfi.storageType().cppName()
                                        + ">>"
                                : cfi.storageType().cppName();
                parts.add(capT + " " + cfi.cppName());
            }
        }
        if (ctor.hasOptMask()) {
            parts.add("uint64_t _opt_mask");
        }
        return String.join(", ", parts);
    }

    void emitForwardDeclarations(StringBuilder declSb) {
        itables.emitEvalForwardDecls(declSb);
        for (IfaceInfo ii : objects.allIfaces) {
            if (ii.perEval) continue;
            declSb.append("static void ").append(ii.staticInitFnName).append("();\n");
            declSb.append("static babble::BabbleAny ")
                    .append(ii.staticInitFnName)
                    .append("_sget(const babble::BabbleHeader*, const char*, uint32_t);\n");
            declSb.append("static void ")
                    .append(ii.staticInitFnName)
                    .append(
                            "_sset(babble::BabbleHeader*, const char*, const babble::BabbleAny&, uint32_t);\n");
            declSb.append("extern const babble::BabbleClassVal ")
                    .append(ii.classValName)
                    .append(";\n");
            if (!ii.slots.isEmpty()) {
                declSb.append("extern const ")
                        .append(ii.itableStructName)
                        .append("* const g_itable_i")
                        .append(ii.ifaceId)
                        .append("[];\n");
            }
        }
        for (ClassInfo ci : objects.allClasses) {
            if (ci.hir.isEnum()) {
                declSb.append("static void ").append(ci.enumInitFnName).append("();\n");
            } else {
                if (!ci.perEval) {
                    declSb.append("static void ").append(ci.staticInitFnName).append("();\n");
                }
                for (CtorInfo ctor : ci.ctors) {
                    declSb.append("static ")
                            .append(ctor.returnType().cppName())
                            .append(' ')
                            .append(ctor.cppName())
                            .append('(')
                            .append(ctorParamListSig(ci, ctor))
                            .append(");\n");
                }
                if (ci.hir.isObject() && !ci.perEval) {
                    CppType objT = ci.instanceType(Capability.MUT_SHARED, BorrowFlavor.NONE, false);
                    declSb.append("static ")
                            .append(objT.cppName())
                            .append(' ')
                            .append(ci.objectInitFnName)
                            .append("();\n");
                }
            }
            if (!ci.perEval) {
                declSb.append("extern const babble::BabbleClassVal ")
                        .append(ci.classValName)
                        .append(";\n");
            }
        }
    }

    void emitAllDefinitions(StringBuilder declSb, StringBuilder defSb, StringBuilder tableSb) {
        if (objects.allClasses.isEmpty() && objects.allIfaces.isEmpty()) {
            return;
        }
        for (IfaceInfo ii : objects.allIfaces) {
            if (ii.perEval) {
                itables.emitEvalInterfaceHooks(ii, defSb);
            } else {
                emitInterfaceInitAndClassVal(ii, defSb);
            }
        }
        for (ClassInfo ci : objects.allClasses) {
            if (ci.hir.isEnum()) {
                fe.enums.emitEnumDeclsAndDefs(ci, declSb, defSb);
            } else {
                if (!ci.perEval) {
                    emitClassStaticInit(ci, defSb);
                }
                for (CtorInfo ctor : ci.ctors) {
                    emitConstructor(ci, ctor, defSb);
                }
                if (ci.hir.isObject() && !ci.perEval) {
                    itables.typeTables.emitObjectInit(ci, defSb);
                }
            }
            emitClassHooksITablesAndClassVal(ci, defSb);
        }
        itables.emitTypeDescriptorTable(tableSb);
    }

    private void emitInterfaceInitAndClassVal(IfaceInfo ii, StringBuilder defSb) {
        EmitCtx ctx = new EmitCtx(ii.mod, null, ii.hir.displayName() + ".<static>", CppTypes.UNIT);
        ctx.ownerIface = ii;
        ctx.thisExpr =
                "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClassVal*>(&"
                        + ii.classValName
                        + ")))";
        ctx.thisType = CppTypes.ANY_NON_NULL;
        ctx.indent = 2;
        for (HirExpr s : ii.hir.body()) {
            if (s instanceof HirExpr.Def d
                    && d.target() != null
                    && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                emitStaticMemberDef(ctx, ii.staticFieldGlobals, ii.staticFieldTypes, d);
            }
        }
        if (ii.hir.staticBlock() != null) {
            for (HirExpr s : ii.hir.staticBlock().body()) {
                if (s instanceof HirExpr.Def d
                        && d.target() != null
                        && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                    emitStaticMemberDef(ctx, ii.staticFieldGlobals, ii.staticFieldTypes, d);
                } else {
                    fe.emitStmt(ctx, s);
                }
            }
        }
        emitGuardedInitFn(defSb, ii.staticInitFnName, ctx);

        defSb.append("static babble::BabbleAny ")
                .append(ii.staticInitFnName)
                .append(
                        "_sget(const babble::BabbleHeader*, const char* member, uint32_t site) {\n");
        defSb.append("    ").append(ii.staticInitFnName).append("();\n");
        emitStaticGetterCases(
                defSb,
                ii.mod,
                ii.hir.displayName(),
                "",
                ii.staticFieldGlobals,
                ii.staticFieldTypes);
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        defSb.append("static void ")
                .append(ii.staticInitFnName)
                .append(
                        "_sset(babble::BabbleHeader*, const char* member, const babble::BabbleAny& val, uint32_t site) {\n");
        defSb.append("    (void)val;\n");
        defSb.append("    ").append(ii.staticInitFnName).append("();\n");
        emitStaticSetterCases(
                defSb,
                ii.mod,
                ii.hir.displayName(),
                ii.hir.shape(),
                "",
                ii.staticFieldGlobals,
                ii.staticFieldTypes);
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        defSb.append("const babble::BabbleClassVal ")
                .append(ii.classValName)
                .append(" = {{babble::kImmortalRc, 0, babble::TypeIds::kClassVal}, ")
                .append(ii.ifaceId)
                .append("u, true, ")
                .append(CppNameMangler.formatCStringLiteral(ii.hir.displayName()))
                .append(", nullptr, &")
                .append(ii.staticInitFnName)
                .append("_sget, &")
                .append(ii.staticInitFnName)
                .append("_sset};\n\n");
    }

    private void emitClassStaticInit(ClassInfo ci, StringBuilder defSb) {
        EmitCtx ctx = new EmitCtx(ci.mod, null, ci.shape.name() + ".<static>", CppTypes.UNIT);
        ctx.ownerClass = ci;
        ctx.thisExpr =
                "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClassVal*>(&"
                        + ci.classValName
                        + ")))";
        ctx.thisType = CppTypes.ANY_NON_NULL;
        ctx.indent = 2;
        for (HirExpr s : ci.hir.body()) {
            if (s instanceof HirExpr.Def d
                    && d.target() != null
                    && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                emitStaticMemberDef(ctx, ci.staticFieldGlobals, ci.staticFieldTypes, d);
            }
        }
        if (ci.hir.staticBlock() != null) {
            for (HirExpr s : ci.hir.staticBlock().body()) {
                if (s instanceof HirExpr.Def d
                        && d.target() != null
                        && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                    emitStaticMemberDef(ctx, ci.staticFieldGlobals, ci.staticFieldTypes, d);
                } else {
                    fe.emitStmt(ctx, s);
                }
            }
        }
        emitGuardedInitFn(defSb, ci.staticInitFnName, ctx);
    }

    void emitStaticMemberDef(
            EmitCtx ctx,
            Map<String, String> staticGlobals,
            Map<String, CppType> staticTypes,
            HirExpr.Def d) {
        emitStaticMemberDef(ctx, "", staticGlobals, staticTypes, d);
    }

    void emitStaticMemberDef(
            EmitCtx ctx,
            String accessPrefix,
            Map<String, String> staticGlobals,
            Map<String, CppType> staticTypes,
            HirExpr.Def d) {
        String gName = staticGlobals.get(d.name());
        CppType gType = staticTypes.get(d.name());
        if (gName != null && gType != null) {
            if (d.value() != null) {
                CppVal v = fe.exprs.evalCoerced(ctx, d.value(), gType);
                ctx.emitLine(accessPrefix + gName + " = " + v.expr() + ";");
            }
            ctx.emitLine(accessPrefix + gName + "_def = true;");
        } else if (d.value() != null) {
            fe.emitStmt(ctx, d.value());
        }
    }

    private void emitGuardedInitFn(StringBuilder defSb, String fnName, EmitCtx ctx) {
        defSb.append("static void ").append(fnName).append("() {\n");
        defSb.append("    if (").append(fnName).append("_state != 0) return;\n");
        defSb.append("    ").append(fnName).append("_state = 1;\n");
        if (ctx.out.length() > 0 || ctx.prologue.length() > 0) {
            if (fe.linker.options.isNoGc()) {
                defSb.append(ctx.prologue);
                defSb.append(ctx.out);
            } else {
                defSb.append("    try {\n");
                defSb.append(ctx.prologue);
                defSb.append(ctx.out);
                defSb.append("    } catch (...) {\n");
                defSb.append("        ").append(fnName).append("_state = 0;\n");
                defSb.append("        throw;\n");
                defSb.append("    }\n");
            }
        }
        defSb.append("    ").append(fnName).append("_state = 2;\n}\n\n");
    }

    void emitStaticGetterCases(
            StringBuilder sb,
            CppProgramLinker.ModuleEntry mod,
            String ownerName,
            String accessPrefix,
            Map<String, String> globals,
            Map<String, CppType> types) {
        for (Map.Entry<String, String> e : globals.entrySet()) {
            String mName = e.getKey();
            String gVar = accessPrefix + e.getValue();
            CppType gT = types.get(mName);
            sb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(mName))
                    .append(") == 0) {\n");
            sb.append("        if (!")
                    .append(gVar)
                    .append("_def) babble::bb_throw_msg(")
                    .append(
                            CppNameMangler.formatCStringLiteral(
                                    "Member used before definition: " + mName))
                    .append(", site);\n");
            EmitCtx dummy = new EmitCtx(mod, null, ownerName, CppTypes.ANY);
            dummy.indent = 2;
            String boxed = fe.exprs.boxToAnyExpr(dummy, new CppVal(gVar, gT), 0);
            sb.append(dummy.out);
            sb.append("        return ").append(boxed).append(";\n    }\n");
        }
    }

    void emitStaticSetterCases(
            StringBuilder sb,
            CppProgramLinker.ModuleEntry mod,
            String ownerName,
            ClassShape shape,
            String accessPrefix,
            Map<String, String> globals,
            Map<String, CppType> types) {
        if (shape == null) return;
        for (int s = 0; s < shape.staticCount(); s++) {
            String mName = shape.staticMember(s);
            sb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(mName))
                    .append(") == 0) {\n");
            if (shape.isStaticMethod(s)) {
                sb.append("        babble::bb_throw_msg(")
                        .append(
                                CppNameMangler.formatCStringLiteral(
                                        "Cannot assign method: " + mName))
                        .append(", site);\n");
            } else if (!shape.isStaticMutable(s)) {
                sb.append("        babble::bb_throw_msg(")
                        .append(
                                CppNameMangler.formatCStringLiteral(
                                        "Cannot assign to def member: " + mName))
                        .append(", site);\n");
            } else {
                String gVar = accessPrefix + globals.get(mName);
                CppType gT = types.get(mName);
                EmitCtx sctx = new EmitCtx(mod, null, ownerName, CppTypes.UNIT);
                sctx.indent = 2;
                CppVal unb =
                        fe.exprs.coercions.emitCheckedConvertFromAny(
                                sctx, "val", shape.staticType(s), gT, "site", 0);
                sb.append(sctx.out);
                sb.append("        ").append(gVar).append(" = ").append(unb.expr()).append(";\n");
                sb.append("        ").append(gVar).append("_def = true;\n");
                sb.append("        return;\n");
            }
            sb.append("    }\n");
        }
    }

    private void emitConstructor(ClassInfo ci, CtorInfo ctor, StringBuilder defSb) {
        String sig =
                "static "
                        + ctor.returnType().cppName()
                        + " "
                        + ctor.cppName()
                        + "("
                        + ctorParamListSig(ci, ctor)
                        + ")";
        if (ci.isPodRecord) {
            EmitCtx ctx =
                    new EmitCtx(ci.mod, null, ci.hir.displayName() + ".init", ctor.returnType());
            ctx.ownerClass = ci;
            registerCtorParamsAndDefaults(ctx, ci, ctor, null);
            defSb.append(sig).append(" {\n");
            defSb.append(ctx.prologue);
            defSb.append(ctx.out);
            defSb.append("    ").append(ci.podStructName).append(" _pod{};\n");
            for (int i = 0; i < ctor.params().size(); i++) {
                HirParam p = ctor.params().get(i);
                FieldInfo fi =
                        p.memberIndex() >= 0
                                ? ci.fieldByMemberIdx.get(p.memberIndex())
                                : ci.fieldByName.get(p.name());
                if (fi != null) {
                    String pCpp =
                            p.var() != null
                                    ? CppNameMangler.localVarName(p.name(), p.var().id())
                                    : "p_" + CppNameMangler.sanitize(p.name()) + "_" + i;
                    defSb.append("    _pod.")
                            .append(fi.cppName())
                            .append(" = ")
                            .append(pCpp)
                            .append(";\n");
                }
            }
            defSb.append("    return _pod;\n}\n\n");
            return;
        }

        EmitCtx ctx = new EmitCtx(ci.mod, null, ci.hir.displayName() + ".init", ctor.returnType());
        ctx.ownerClass = ci;
        ctx.thisExpr = "_self_raw";
        ctx.thisType =
                CppType.HeapRef.userType(
                        ci.runtimeTypeId,
                        ci.babbleTypeId,
                        ci.structName,
                        Capability.MUT_BORROWED,
                        BorrowFlavor.RAW_PTR,
                        false,
                        ci.acyclic,
                        ci.copyableValue);

        HirConstructor hc = ctor.hir();
        if (hc != null && hc.isDelegating()) {
            registerCtorParamsAndDefaults(ctx, ci, ctor, null);
            for (HirExpr s : hc.preDelegateBody()) {
                fe.emitStmt(ctx, s);
            }
            CtorInfo target = ci.ctors.get(hc.delegateIndex());
            List<HirExpr> rawArgs = hc.delegateArgs().stream().map(HirCallArg::value).toList();
            CppCallAndCoreEmitter.BoundCall bound =
                    fe.calls.bindArgsWithOptMask(
                            ctx,
                            target.params(),
                            target.paramTypes(),
                            target.hasOptMask(),
                            rawArgs,
                            hc.delegateBinding(),
                            hc.line());
            List<String> callArgs = new ArrayList<>(bound.args());
            if (ci.perEval) {
                callArgs.add("std::move(_eval_cls)");
            } else {
                for (CaptureFieldInfo cfi : ci.captures) {
                    if (cfi.isOuter()) callArgs.add(cfi.cppName());
                }
            }
            if (target.hasOptMask()) {
                callArgs.add(bound.optMaskLiteral());
            }
            ctx.emitLine(
                    ctor.returnType().cppName()
                            + " _self_handle = "
                            + target.cppName()
                            + "("
                            + String.join(", ", callArgs)
                            + ");");
            ctx.emitLine(
                    ci.structName
                            + "* _self_raw = const_cast<"
                            + ci.structName
                            + "*>(_self_handle.get());");
            bindDeclaredThisVars(ctx, hc.declaredVars(), hc.line());
            for (HirExpr s : hc.body()) {
                fe.emitStmt(ctx, s);
            }
            ctx.emitLine("return _self_handle;");
        } else {
            ctx.emitLine(
                    "auto* _self_raw = babble::bb_alloc_raw<"
                            + ci.structName
                            + ">("
                            + ci.runtimeTypeId
                            + ");");
            for (FieldInfo fi : ci.fields) {
                if (!fi.type().isTriviallyDestructible()) {
                    ctx.emitLine(
                            "new (&_self_raw->"
                                    + fi.cppName()
                                    + ") "
                                    + fi.type().cppName()
                                    + "("
                                    + fi.type().defaultInitExpr()
                                    + ");");
                } else {
                    ctx.emitLine(
                            "_self_raw->"
                                    + fi.cppName()
                                    + " = "
                                    + fi.type().defaultInitExpr()
                                    + ";");
                }
                if (fi.needsDefFlag()) {
                    ctx.emitLine("_self_raw->" + fi.cppName() + "_def = false;");
                }
            }
            if (!ci.methodTdzOrdinals.isEmpty()) {
                ctx.emitLine("_self_raw->_mdef = 0;");
            }
            if (ci.perEval) {
                ctx.emitLine(
                        "new (&_self_raw->_eval_cls) babble::BabbleAny(std::move(_eval_cls));");
            }
            for (CaptureFieldInfo cfi : ci.captures) {
                String capT =
                        cfi.isCell()
                                ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                        + cfi.storageType().cppName()
                                        + ">>"
                                : cfi.storageType().cppName();
                if (cfi.isOuter()) {
                    String srcExpr =
                            ci.perEval
                                    ? "reinterpret_cast<const "
                                            + ci.evalStructName
                                            + "*>(&_self_raw->_eval_cls->hdr)->"
                                            + cfi.cppName()
                                    : "std::move(" + cfi.cppName() + ")";
                    ctx.emitLine(
                            "new (&_self_raw->"
                                    + cfi.cppName()
                                    + ") "
                                    + capT
                                    + "("
                                    + srcExpr
                                    + ");");
                } else if (!cfi.isCell() && cfi.storageType().isTriviallyDestructible()) {
                    ctx.emitLine(
                            "_self_raw->"
                                    + cfi.cppName()
                                    + " = "
                                    + cfi.storageType().defaultInitExpr()
                                    + ";");
                } else {
                    ctx.emitLine("new (&_self_raw->" + cfi.cppName() + ") " + capT + "();");
                }
            }
            // Hold _self_raw inside an RAII smart pointer immediately so any exception thrown in
            // body/init cleans up all constructed fields with zero leaks!
            String handleInit =
                    ctor.returnType() instanceof CppType.HeapRef hr && hr.isUniquePtr()
                            ? ctor.returnType().cppName() + "(_self_raw)"
                            : ctor.returnType().cppName() + "::adopt(_self_raw)";
            ctx.emitLine(ctor.returnType().cppName() + " _self_handle = " + handleInit + ";");

            registerCtorParamsAndDefaults(ctx, ci, ctor, "_self_raw");
            bindDeclaredThisVars(ctx, ci.hir.declaredVars(), ci.hir.line());
            if (hc != null) {
                bindDeclaredThisVars(ctx, hc.declaredVars(), hc.line());
            }

            boolean isPrimary = hc == null || hc.isPrimary();
            if (isPrimary) {
                for (int i = 0; i < ctor.params().size(); i++) {
                    HirParam p = ctor.params().get(i);
                    if (p.memberIndex() >= 0) {
                        FieldInfo fi = ci.fieldByMemberIdx.get(p.memberIndex());
                        if (fi != null) {
                            String pRead = readCtorParamExpr(ci, p, i);
                            CppVal pv =
                                    fe.exprs.coerce(
                                            ctx,
                                            new CppVal(pRead, ctor.paramTypes().get(i)),
                                            fi.type(),
                                            p.line());
                            ctx.emitLine("_self_raw->" + fi.cppName() + " = " + pv.expr() + ";");
                            if (fi.needsDefFlag()) {
                                ctx.emitLine("_self_raw->" + fi.cppName() + "_def = true;");
                            }
                        }
                    }
                }
            }

            // Execute inline class body statements (skipping static and method defs, while
            // advancing method TDZ ordinals)
            for (HirExpr s : ci.hir.body()) {
                if (!ci.methodTdzOrdinals.isEmpty()
                        && CppHirPredicates.isCompiledMethodDef(ci.hir, s)) {
                    Integer ord = ci.methodTdzOrdinals.get(((HirExpr.Def) s).target().index());
                    if (ord != null) {
                        ctx.emitLine("_self_raw->_mdef = " + ord + ";");
                    }
                }
                if (isSkippedClassBodyDef(ci, s)) {
                    continue;
                }
                fe.emitStmt(ctx, s);
            }

            if (hc != null) {
                for (HirExpr s : hc.body()) {
                    fe.emitStmt(ctx, s);
                }
            }
            ctx.emitLine("return _self_handle;");
        }

        defSb.append(sig).append(" {\n");
        defSb.append(ctx.prologue);
        defSb.append(ctx.out);
        defSb.append("}\n\n");
    }

    private static boolean isSkippedClassBodyDef(ClassInfo ci, HirExpr s) {
        if (!(s instanceof HirExpr.Def d)) {
            return false;
        }
        if (d.target() != null) {
            if (d.target().kind() == LoweringTargets.DefKind.STATIC
                    || d.target().kind() == LoweringTargets.DefKind.REQUIRED
                    || d.target().kind() == LoweringTargets.DefKind.DEFAULT) {
                return true;
            }
            if (d.target().kind() == LoweringTargets.DefKind.MEMBER
                    && ci.shape.isMethod(d.target().index())) {
                return true;
            }
        }
        return false;
    }

    private void bindDeclaredThisVars(
            EmitCtx ctx, List<org.babblelang.ir.hir.HirVar> vars, int line) {
        if (ctx.thisExpr == null || ctx.thisType == null) return;
        for (org.babblelang.ir.hir.HirVar dv : vars) {
            if (("this".equals(dv.name())
                            || dv.kind() == org.babblelang.analysis.model.VariableKind.THIS)
                    && (dv.cell() || dv.capturedByValue())) {
                LocalSlot slot = fe.ensureLocal(ctx, dv, ctx.thisType, true);
                fe.exprs.writeLocalSlot(ctx, slot, new CppVal(ctx.thisExpr, ctx.thisType), line);
            }
        }
    }

    private void registerCtorParamsAndDefaults(
            EmitCtx ctx, ClassInfo ci, CtorInfo ctor, String selfRawPtr) {
        for (int i = 0; i < ctor.params().size(); i++) {
            HirParam p = ctor.params().get(i);
            CppType pt = ctor.paramTypes().get(i);
            String pCpp =
                    p.var() != null
                            ? CppNameMangler.localVarName(p.name(), p.var().id())
                            : "p_" + CppNameMangler.sanitize(p.name()) + "_" + i;
            if (p.var() != null) {
                ctx.locals.put(p.var().id(), new LocalSlot(p.var().id(), pCpp, pt, false, false));
            }
            if (ctor.hasOptMask() && p.defaultValue() != null) {
                ctx.emitLine("if ((_opt_mask & (1ULL << " + i + ")) != 0ULL) {");
                ctx.indent++;
                CppVal dv = fe.exprs.evalCoerced(ctx, p.defaultValue(), pt);
                ctx.emitLine(pCpp + " = " + dv.expr() + ";");
                ctx.indent--;
                ctx.emitLine("}");
            }
            if (selfRawPtr != null && p.var() != null) {
                CaptureFieldInfo hcap = ci.captureByVarId.get(p.var().id());
                if (hcap != null && !hcap.isOuter()) {
                    CppVal coerced =
                            fe.exprs.coerce(
                                    ctx, new CppVal(pCpp, pt), hcap.storageType(), p.line());
                    if (hcap.isCell()) {
                        ctx.emitLine(
                                selfRawPtr
                                        + "->"
                                        + hcap.cppName()
                                        + " = babble::BabbleCell<"
                                        + hcap.storageType().cppName()
                                        + ">::create("
                                        + coerced.expr()
                                        + ");");
                    } else {
                        ctx.emitLine(
                                selfRawPtr + "->" + hcap.cppName() + " = " + coerced.expr() + ";");
                    }
                }
            }
        }
    }

    private static String readCtorParamExpr(ClassInfo ci, HirParam p, int idx) {
        if (p.var() != null) {
            CaptureFieldInfo hcap = ci.captureByVarId.get(p.var().id());
            if (hcap != null && !hcap.isOuter()) {
                return hcap.isCell()
                        ? "_self_raw->" + hcap.cppName() + "->value"
                        : "_self_raw->" + hcap.cppName();
            }
            return CppNameMangler.localVarName(p.name(), p.var().id());
        }
        return "p_" + CppNameMangler.sanitize(p.name()) + "_" + idx;
    }

    static boolean hasNonTrivialDestroy(ClassInfo ci) {
        if (ci.hir.isEnum() || ci.perEval) {
            return true;
        }
        for (FieldInfo fi : ci.fields) {
            if (!fi.type().isTriviallyDestructible()) {
                return true;
            }
        }
        for (CaptureFieldInfo cfi : ci.captures) {
            if (cfi.isCell() || !cfi.storageType().isTriviallyDestructible()) {
                return true;
            }
        }
        return false;
    }

    private void emitClassHooksITablesAndClassVal(ClassInfo ci, StringBuilder defSb) {
        String tag = ci.structName;
        // 1. destroy (omitted for pointer-free classes so drain_drop_queue frees directly to slab)
        if (hasNonTrivialDestroy(ci)) {
            defSb.append("static void ")
                    .append(tag)
                    .append("_destroy(babble::BabbleHeader* h) noexcept {\n");
            defSb.append("    auto* o = reinterpret_cast<").append(tag).append("*>(h); (void)o;\n");
            if (ci.hir.isEnum()) {
                defSb.append("    o->enum_name.~RcStr();\n");
                if (ci.hir.enumInfo() != null
                        && ci.hir.enumInfo().hasValue()
                        && !ci.enumValueCppType.isTriviallyDestructible()) {
                    emitExplicitDestruct(defSb, "o->enum_value", ci.enumValueCppType);
                }
            } else {
                for (FieldInfo fi : ci.fields) {
                    if (!fi.type().isTriviallyDestructible()) {
                        emitExplicitDestruct(defSb, "o->" + fi.cppName(), fi.type());
                    }
                }
                for (CaptureFieldInfo cfi : ci.captures) {
                    if (cfi.isCell()) {
                        defSb.append("    o->")
                                .append(cfi.cppName())
                                .append(".~mut_shared_ptr();\n");
                    } else if (!cfi.storageType().isTriviallyDestructible()) {
                        emitExplicitDestruct(defSb, "o->" + cfi.cppName(), cfi.storageType());
                    }
                }
                if (ci.perEval) {
                    defSb.append("    o->_eval_cls.~mut_shared_ptr();\n");
                }
            }
            defSb.append("}\n\n");
        }

        // 2. trace_mut & clear_mut (strictly for !ci.acyclic)
        if (!ci.acyclic) {
            defSb.append("static void ")
                    .append(tag)
                    .append(
                            "_trace_mut(babble::BabbleHeader* h, void (*visit)(babble::BabbleHeader*, void*), void* ctx) noexcept {\n");
            defSb.append("    auto* o = reinterpret_cast<")
                    .append(tag)
                    .append("*>(h); (void)o; (void)visit; (void)ctx;\n");
            for (FieldInfo fi : ci.fields) {
                if (isMutableSharedEdge(fi.type())) {
                    defSb.append("    if (!o->")
                            .append(fi.cppName())
                            .append(".is_null()) visit(reinterpret_cast<babble::BabbleHeader*>(o->")
                            .append(fi.cppName())
                            .append(".get()), ctx);\n");
                }
            }
            for (CaptureFieldInfo cfi : ci.captures) {
                if (cfi.isCell() || isMutableSharedEdge(cfi.storageType())) {
                    defSb.append("    if (!o->")
                            .append(cfi.cppName())
                            .append(".is_null()) visit(reinterpret_cast<babble::BabbleHeader*>(o->")
                            .append(cfi.cppName())
                            .append(".get()), ctx);\n");
                }
            }
            if (ci.perEval) {
                defSb.append("    if (!o->_eval_cls.is_null()) visit(&o->_eval_cls->hdr, ctx);\n");
            }
            defSb.append("}\n\n");

            defSb.append("static void ")
                    .append(tag)
                    .append("_clear_mut(babble::BabbleHeader* h) noexcept {\n");
            defSb.append("    auto* o = reinterpret_cast<").append(tag).append("*>(h); (void)o;\n");
            for (FieldInfo fi : ci.fields) {
                if (isMutableSharedEdge(fi.type())) {
                    defSb.append("    o->").append(fi.cppName()).append(" = babble::kNull;\n");
                }
            }
            for (CaptureFieldInfo cfi : ci.captures) {
                if (cfi.isCell() || isMutableSharedEdge(cfi.storageType())) {
                    defSb.append("    o->").append(cfi.cppName()).append(" = babble::kNull;\n");
                }
            }
            if (ci.perEval) {
                defSb.append("    o->_eval_cls = babble::kNull;\n");
            }
            defSb.append("}\n\n");
        }

        // 3. equals_fn, hash_fn, to_str_fn, compare_fn, get_member_fn, set_member_fn
        itables.emitEqualityHashToStrCompareHooks(ci, defSb);
        emitDynamicMemberHooks(ci, defSb);

        // 4. Interface bitset words & $ITable thunks
        itables.emitClassITables(ci, defSb);

        // 5. BabbleClassVal singleton
        itables.emitClassValSingleton(ci, defSb);
    }

    static boolean isMutableSharedEdge(CppType t) {
        if (t instanceof CppType.AnyRef) return true;
        if (t instanceof CppType.HeapRef hr) {
            return hr.isMutSharedPtr();
        }
        return false;
    }

    static void emitExplicitDestruct(StringBuilder sb, String access, CppType t) {
        String dtor =
                switch (t) {
                    case CppType.Str ignored -> "~RcStr()";
                    case CppType.Exc ignored -> "~RcExc()";
                    case CppType.AnyRef ignored -> "~mut_shared_ptr()";
                    case CppType.HeapRef hr ->
                            hr.isLoanPtr()
                                    ? "~loan_ptr()"
                                    : (hr.isUniquePtr()
                                            ? "~unique_ptr()"
                                            : (hr.isConstSharedPtr()
                                                    ? "~shared_ptr()"
                                                    : "~mut_shared_ptr()"));
                    default -> null;
                };
        if (dtor != null) {
            sb.append("    ").append(access).append('.').append(dtor).append(";\n");
        }
    }

    static String selfArgFromHeader(ClassInfo ci, String hdrExpr, FunctionEntry fn) {
        if (fn.hir().ownerClassId() < 0) {
            // Interface default method takes `const BabbleHeader*`
            return hdrExpr;
        }
        if (ci.isPodRecord) {
            return "reinterpret_cast<const " + ci.structName + "*>(" + hdrExpr + ")->to_pod()";
        }
        if (fn.hir().receiverCapability().isConst()) {
            return "reinterpret_cast<const " + ci.structName + "*>(" + hdrExpr + ")";
        }
        return "const_cast<"
                + ci.structName
                + "*>(reinterpret_cast<const "
                + ci.structName
                + "*>("
                + hdrExpr
                + "))";
    }

    private void emitDynamicMemberHooks(ClassInfo ci, StringBuilder defSb) {
        String tag = ci.structName;
        // Bound method trampolines for dynamic `obj.method` selection
        for (Map.Entry<String, Integer> me : ci.hir.methodFunctionIds().entrySet()) {
            FunctionEntry mfn = ci.mod.functions.get(me.getValue());
            if (mfn == null) continue;
            String bmName = tag + "_bm_" + mfn.fnId() + "_" + CppNameMangler.sanitize(me.getKey());
            fe.closures.emitBoundMethodTrampoline(ci, mfn, bmName, defSb);
        }
        for (Map.Entry<String, List<Integer>> oe : ci.hir.overloadMethodFunctionIds().entrySet()) {
            for (int fnId : oe.getValue()) {
                FunctionEntry mfn = ci.mod.functions.get(fnId);
                if (mfn == null) continue;
                String bmName =
                        tag + "_bm_" + mfn.fnId() + "_" + CppNameMangler.sanitize(oe.getKey());
                fe.closures.emitBoundMethodTrampoline(ci, mfn, bmName, defSb);
            }
        }

        // Inherited interface default methods not overridden on `ci`
        Map<String, List<FunctionEntry>> inheritedDefaults = new LinkedHashMap<>();
        java.util.function.BiConsumer<String, FunctionEntry> addInherited =
                (mName, dfn) -> {
                    if (dfn == null) return;
                    List<FunctionEntry> list =
                            inheritedDefaults.computeIfAbsent(mName, k -> new ArrayList<>());
                    if (list.stream()
                            .noneMatch(e -> e.fnId() == dfn.fnId() && e.modIdx() == dfn.modIdx())) {
                        list.add(dfn);
                        String bmName =
                                tag
                                        + "_bm_def_"
                                        + dfn.modIdx()
                                        + "_"
                                        + dfn.fnId()
                                        + "_"
                                        + CppNameMangler.sanitize(mName);
                        fe.closures.emitBoundMethodTrampoline(ci, dfn, bmName, defSb);
                    }
                };
        for (IfaceInfo ii : ci.implementedIfaces) {
            for (ITableSlot slot : ii.slots) {
                if (slot.unboxedCompanion() != null) continue;
                String mName = slot.memberName();
                if (ci.hir.methodFunctionIds().containsKey(mName)
                        || ci.hir.overloadMethodFunctionIds().containsKey(mName)
                        || ci.fieldByName.containsKey(mName)) {
                    continue;
                }
                addInherited.accept(
                        mName,
                        objects.findClassOrDefaultMethod(
                                ci, mName, slot.overloadAltIndex(), slot.sig()));
            }
            for (String mName : ii.hir.defaultFunctionIds().keySet()) {
                if (ii.hir.defaultOverloadFunctionIds().containsKey(mName)
                        || ci.hir.methodFunctionIds().containsKey(mName)
                        || ci.hir.overloadMethodFunctionIds().containsKey(mName)
                        || ci.fieldByName.containsKey(mName)) {
                    continue;
                }
                addInherited.accept(mName, objects.findClassOrDefaultMethod(ci, mName, -1, null));
            }
            for (Map.Entry<String, List<Integer>> oe :
                    ii.hir.defaultOverloadFunctionIds().entrySet()) {
                String mName = oe.getKey();
                if (ci.hir.methodFunctionIds().containsKey(mName)
                        || ci.hir.overloadMethodFunctionIds().containsKey(mName)
                        || ci.fieldByName.containsKey(mName)) {
                    continue;
                }
                for (int a = 0; a < oe.getValue().size(); a++) {
                    addInherited.accept(
                            mName, objects.findClassOrDefaultMethod(ci, mName, a, null));
                }
            }
        }

        defSb.append("static babble::BabbleAny ")
                .append(tag)
                .append(
                        "_get_member(const babble::BabbleHeader* h, const char* member, uint32_t site, bool* out_found) {\n");
        defSb.append("    if (out_found) *out_found = true;\n");
        defSb.append("    auto* o = reinterpret_cast<const ")
                .append(tag)
                .append("*>(h); (void)o;\n");
        if (ci.hir.isEnum()) {
            defSb.append(
                    "    if (std::strcmp(member, \"name\") == 0) return o->enum_name.to_any();\n");
            defSb.append(
                    "    if (std::strcmp(member, \"ordinal\") == 0) return babble::bb_box(o->enum_ordinal);\n");
            if (ci.hir.enumInfo() != null && ci.hir.enumInfo().hasValue()) {
                EmitCtx ectx = new EmitCtx(ci.mod, null, ci.shape.name(), CppTypes.ANY);
                String boxed =
                        fe.exprs.boxToAnyExpr(
                                ectx, new CppVal("o->enum_value", ci.enumValueCppType), 0);
                defSb.append("    if (std::strcmp(member, \"value\") == 0) {\n");
                defSb.append(ectx.out);
                defSb.append("        return ").append(boxed).append(";\n    }\n");
            }
        } else {
            for (FieldInfo fi : ci.fields) {
                defSb.append("    if (std::strcmp(member, ")
                        .append(CppNameMangler.formatCStringLiteral(fi.name()))
                        .append(") == 0) {\n");
                if (fi.needsDefFlag()) {
                    defSb.append("        if (!o->")
                            .append(fi.cppName())
                            .append("_def) babble::bb_throw_msg(")
                            .append(
                                    CppNameMangler.formatCStringLiteral(
                                            "Member used before definition: " + fi.name()))
                            .append(", site);\n");
                }
                EmitCtx gctx = new EmitCtx(ci.mod, null, ci.shape.name(), CppTypes.ANY);
                String boxed =
                        fe.exprs.boxToAnyExpr(gctx, new CppVal("o->" + fi.cppName(), fi.type()), 0);
                defSb.append(gctx.out);
                defSb.append("        return ").append(boxed).append(";\n    }\n");
            }
        }
        for (Map.Entry<String, Integer> me : ci.hir.methodFunctionIds().entrySet()) {
            if (ci.hir.overloadMethodFunctionIds().containsKey(me.getKey())) continue;
            FunctionEntry mfn = ci.mod.functions.get(me.getValue());
            if (mfn == null) continue;
            String bmName = tag + "_bm_" + mfn.fnId() + "_" + CppNameMangler.sanitize(me.getKey());
            defSb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(me.getKey()))
                    .append(") == 0 || std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(me.getKey() + "$0"))
                    .append(") == 0) {\n");
            emitMethodTdzCheckInGetter(defSb, ci, me.getKey());
            defSb.append(
                            "        return babble::BabbleAny(babble::BabbleBoundMethod::create(babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(h))), &")
                    .append(bmName)
                    .append(", ")
                    .append(CppNameMangler.formatCStringLiteral(me.getKey()))
                    .append("));\n    }\n");
        }
        for (Map.Entry<String, List<Integer>> oe : ci.hir.overloadMethodFunctionIds().entrySet()) {
            List<Integer> ids = oe.getValue();
            for (int i = 0; i < ids.size(); i++) {
                FunctionEntry mfn = ci.mod.functions.get(ids.get(i));
                if (mfn == null) continue;
                String bmName =
                        tag + "_bm_" + mfn.fnId() + "_" + CppNameMangler.sanitize(oe.getKey());
                defSb.append("    if (std::strcmp(member, ")
                        .append(CppNameMangler.formatCStringLiteral(oe.getKey() + "$" + i))
                        .append(") == 0) {\n");
                emitMethodTdzCheckInGetter(defSb, ci, oe.getKey());
                defSb.append(
                                "        return babble::BabbleAny(babble::BabbleBoundMethod::create(babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(h))), &")
                        .append(bmName)
                        .append(", ")
                        .append(CppNameMangler.formatCStringLiteral(oe.getKey()))
                        .append("));\n    }\n");
            }
            defSb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(oe.getKey()))
                    .append(") == 0) {\n");
            emitMethodTdzCheckInGetter(defSb, ci, oe.getKey());
            defSb.append("        auto _ov = babble::BabbleOverloadSet::create(")
                    .append(ids.size())
                    .append(");\n");
            for (int i = 0; i < ids.size(); i++) {
                FunctionEntry mfn = ci.mod.functions.get(ids.get(i));
                if (mfn == null) continue;
                String bmName =
                        tag + "_bm_" + mfn.fnId() + "_" + CppNameMangler.sanitize(oe.getKey());
                defSb.append("        _ov->alts[")
                        .append(i)
                        .append(
                                "].target = babble::BabbleAny(babble::BabbleBoundMethod::create(babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(h))), &")
                        .append(bmName)
                        .append(", ")
                        .append(CppNameMangler.formatCStringLiteral(oe.getKey()))
                        .append("));\n");
                fe.closures.populateOverloadAltArityFromFn(
                        defSb, ci.mod, "_ov->alts[" + i + "]", mfn.hir());
            }
            defSb.append("        return babble::BabbleAny(_ov);\n    }\n");
        }
        for (Map.Entry<String, List<FunctionEntry>> de : inheritedDefaults.entrySet()) {
            List<FunctionEntry> dfns = de.getValue();
            if (dfns.size() == 1) {
                FunctionEntry dfn = dfns.get(0);
                String bmName =
                        tag
                                + "_bm_def_"
                                + dfn.modIdx()
                                + "_"
                                + dfn.fnId()
                                + "_"
                                + CppNameMangler.sanitize(de.getKey());
                defSb.append("    if (std::strcmp(member, ")
                        .append(CppNameMangler.formatCStringLiteral(de.getKey()))
                        .append(") == 0 || std::strcmp(member, ")
                        .append(CppNameMangler.formatCStringLiteral(de.getKey() + "$0"))
                        .append(") == 0) {\n");
                defSb.append(
                                "        return babble::BabbleAny(babble::BabbleBoundMethod::create(babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(h))), &")
                        .append(bmName)
                        .append(", ")
                        .append(CppNameMangler.formatCStringLiteral(de.getKey()))
                        .append("));\n    }\n");
            } else {
                for (int i = 0; i < dfns.size(); i++) {
                    FunctionEntry dfn = dfns.get(i);
                    String bmName =
                            tag
                                    + "_bm_def_"
                                    + dfn.modIdx()
                                    + "_"
                                    + dfn.fnId()
                                    + "_"
                                    + CppNameMangler.sanitize(de.getKey());
                    defSb.append("    if (std::strcmp(member, ")
                            .append(CppNameMangler.formatCStringLiteral(de.getKey() + "$" + i))
                            .append(") == 0) {\n")
                            .append(
                                    "        return babble::BabbleAny(babble::BabbleBoundMethod::create(babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(h))), &")
                            .append(bmName)
                            .append(", ")
                            .append(CppNameMangler.formatCStringLiteral(de.getKey()))
                            .append("));\n    }\n");
                }
                defSb.append("    if (std::strcmp(member, ")
                        .append(CppNameMangler.formatCStringLiteral(de.getKey()))
                        .append(") == 0) {\n")
                        .append("        auto _ov = babble::BabbleOverloadSet::create(")
                        .append(dfns.size())
                        .append(");\n");
                for (int i = 0; i < dfns.size(); i++) {
                    FunctionEntry dfn = dfns.get(i);
                    String bmName =
                            tag
                                    + "_bm_def_"
                                    + dfn.modIdx()
                                    + "_"
                                    + dfn.fnId()
                                    + "_"
                                    + CppNameMangler.sanitize(de.getKey());
                    defSb.append("        _ov->alts[")
                            .append(i)
                            .append(
                                    "].target = babble::BabbleAny(babble::BabbleBoundMethod::create(babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(h))), &")
                            .append(bmName)
                            .append(", ")
                            .append(CppNameMangler.formatCStringLiteral(de.getKey()))
                            .append("));\n");
                    fe.closures.populateOverloadAltArityFromFn(
                            defSb,
                            fe.linker.modules.get(dfn.modIdx()),
                            "_ov->alts[" + i + "]",
                            dfn.hir());
                }
                defSb.append("        return babble::BabbleAny(_ov);\n    }\n");
            }
        }
        defSb.append("    if (out_found) { *out_found = false; return babble::BabbleAny(); }\n");
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        // set_member
        defSb.append("static void ")
                .append(tag)
                .append(
                        "_set_member(babble::BabbleHeader* h, const char* member, const babble::BabbleAny& val, uint32_t site) {\n");
        defSb.append("    auto* o = reinterpret_cast<")
                .append(tag)
                .append("*>(h); (void)o; (void)member; (void)val;\n");
        if (ci.hir.isEnum()) {
            defSb.append(
                    "    babble::bb_throw_msg(\"Enum constants are immutable\", site);\n}\n\n");
            return;
        }
        for (FieldInfo fi : ci.fields) {
            defSb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(fi.name()))
                    .append(") == 0) {\n");
            if (ci.shape.isValue()) {
                defSb.append("        babble::bb_throw_msg(")
                        .append(
                                CppNameMangler.formatCStringLiteral(
                                        "Value members are read-only: " + fi.name()))
                        .append(", site);\n    }\n");
                continue;
            }
            if (!fi.mutable()) {
                defSb.append("        babble::bb_throw_msg(")
                        .append(
                                CppNameMangler.formatCStringLiteral(
                                        "Cannot assign to def member: " + fi.name()))
                        .append(", site);\n    }\n");
                continue;
            }
            if (fi.needsDefFlag()) {
                defSb.append("        if (!o->")
                        .append(fi.cppName())
                        .append("_def) babble::bb_throw_msg(")
                        .append(
                                CppNameMangler.formatCStringLiteral(
                                        "Member used before definition: " + fi.name()))
                        .append(", site);\n");
            }
            EmitCtx sctx = new EmitCtx(ci.mod, null, ci.shape.name(), CppTypes.UNIT);
            sctx.indent = 2;
            CppVal unboxed =
                    fe.exprs.coercions.emitCheckedConvertFromAny(
                            sctx,
                            "val",
                            ci.shape.memberType(fi.memberIndex()),
                            fi.type(),
                            "site",
                            ci.hir.line());
            defSb.append(sctx.out);
            defSb.append("        o->")
                    .append(fi.cppName())
                    .append(" = ")
                    .append(unboxed.expr())
                    .append(";\n");
            if (fi.needsDefFlag()) {
                defSb.append("        o->").append(fi.cppName()).append("_def = true;\n");
            }
            defSb.append("        return;\n    }\n");
        }
        for (int m = 0; m < ci.shape.memberCount(); m++) {
            if (!ci.shape.isMethod(m)) continue;
            String mName = ci.shape.member(m);
            defSb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(mName))
                    .append(") == 0) babble::bb_throw_msg(")
                    .append(CppNameMangler.formatCStringLiteral("Cannot assign method: " + mName))
                    .append(", site);\n");
        }
        for (String mName : inheritedDefaults.keySet()) {
            defSb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(mName))
                    .append(") == 0) babble::bb_throw_msg(")
                    .append(CppNameMangler.formatCStringLiteral("Cannot assign method: " + mName))
                    .append(", site);\n");
        }
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");
    }

    private static void emitMethodTdzCheckInGetter(
            StringBuilder defSb, ClassInfo ci, String memberName) {
        if (ci.methodTdzOrdinals.isEmpty()) return;
        int mIdx = ci.shape.memberIndex(memberName);
        Integer ord = mIdx >= 0 ? ci.methodTdzOrdinals.get(mIdx) : null;
        if (ord != null) {
            defSb.append("        if (o->_mdef < ")
                    .append(ord)
                    .append(") babble::bb_throw_msg(")
                    .append(
                            CppNameMangler.formatCStringLiteral(
                                    "Member used before definition: " + memberName))
                    .append(", site);\n");
        }
    }
}
