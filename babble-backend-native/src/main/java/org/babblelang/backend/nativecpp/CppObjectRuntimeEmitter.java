package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.CaptureFieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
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
        if (ctor.hasOptMask()) {
            parts.add("uint64_t _opt_mask");
        }
        return String.join(", ", parts);
    }

    void emitForwardDeclarations(StringBuilder declSb) {
        for (IfaceInfo ii : objects.allIfaces) {
            declSb.append("static void ").append(ii.staticInitFnName).append("();\n");
            declSb.append("static babble::BabbleAny ")
                    .append(ii.staticInitFnName)
                    .append("_sget(const babble::BabbleHeader*, const char*, uint32_t);\n");
            declSb.append("extern const babble::BabbleClassVal ")
                    .append(ii.classValName)
                    .append(";\n");
        }
        for (ClassInfo ci : objects.allClasses) {
            if (ci.hir.isEnum()) {
                declSb.append("static void ").append(ci.enumInitFnName).append("();\n");
            } else {
                declSb.append("static void ").append(ci.staticInitFnName).append("();\n");
                for (CtorInfo ctor : ci.ctors) {
                    declSb.append("static ")
                            .append(ctor.returnType().cppName())
                            .append(' ')
                            .append(ctor.cppName())
                            .append('(')
                            .append(ctorParamListSig(ci, ctor))
                            .append(");\n");
                }
                if (ci.hir.isObject()) {
                    CppType objT = ci.instanceType(Capability.MUT_SHARED, BorrowFlavor.NONE, false);
                    declSb.append("static ")
                            .append(objT.cppName())
                            .append(' ')
                            .append(ci.objectInitFnName)
                            .append("();\n");
                }
            }
            declSb.append("extern const babble::BabbleClassVal ")
                    .append(ci.classValName)
                    .append(";\n");
        }
    }

    void emitAllDefinitions(StringBuilder declSb, StringBuilder defSb, StringBuilder tableSb) {
        if (objects.allClasses.isEmpty() && objects.allIfaces.isEmpty()) {
            return;
        }
        for (IfaceInfo ii : objects.allIfaces) {
            emitInterfaceInitAndClassVal(ii, defSb);
        }
        for (ClassInfo ci : objects.allClasses) {
            if (ci.hir.isEnum()) {
                fe.enums.emitEnumDeclsAndDefs(ci, declSb, defSb);
            } else {
                emitClassStaticInit(ci, defSb);
                for (CtorInfo ctor : ci.ctors) {
                    emitConstructor(ci, ctor, defSb);
                }
                if (ci.hir.isObject()) {
                    emitObjectInit(ci, defSb);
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
                defSb, ii.mod, ii.hir.displayName(), ii.staticFieldGlobals, ii.staticFieldTypes);
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such static member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        defSb.append("const babble::BabbleClassVal ")
                .append(ii.classValName)
                .append(" = {{babble::kImmortalRc, 0, babble::TypeIds::kClassVal}, ")
                .append(ii.ifaceId)
                .append("u, true, ")
                .append(CppNameMangler.formatCStringLiteral(ii.hir.displayName()))
                .append(", nullptr, &")
                .append(ii.staticInitFnName)
                .append("_sget};\n\n");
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
        String gName = staticGlobals.get(d.name());
        CppType gType = staticTypes.get(d.name());
        if (gName != null && gType != null) {
            if (d.value() != null) {
                CppVal v = fe.exprs.evalCoerced(ctx, d.value(), gType);
                ctx.emitLine(gName + " = " + v.expr() + ";");
            }
            ctx.emitLine(gName + "_def = true;");
        } else if (d.value() != null) {
            fe.emitStmt(ctx, d.value());
        }
    }

    private static void emitGuardedInitFn(StringBuilder defSb, String fnName, EmitCtx ctx) {
        defSb.append("static void ").append(fnName).append("() {\n");
        defSb.append("    if (").append(fnName).append("_state != 0) return;\n");
        defSb.append("    ").append(fnName).append("_state = 1;\n");
        if (ctx.out.length() > 0 || ctx.prologue.length() > 0) {
            defSb.append("    try {\n");
            defSb.append(ctx.prologue);
            defSb.append(ctx.out);
            defSb.append("    } catch (...) {\n");
            defSb.append("        ").append(fnName).append("_state = 0;\n");
            defSb.append("        throw;\n");
            defSb.append("    }\n");
        }
        defSb.append("    ").append(fnName).append("_state = 2;\n}\n\n");
    }

    void emitStaticGetterCases(
            StringBuilder sb,
            CppProgramLinker.ModuleEntry mod,
            String ownerName,
            Map<String, String> globals,
            Map<String, CppType> types) {
        int site = fe.linker.siteTable.recordDirect(mod.input.displayName(), ownerName, 0);
        for (Map.Entry<String, String> e : globals.entrySet()) {
            String mName = e.getKey();
            String gVar = e.getValue();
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
            String boxed = fe.exprs.boxToAnyExpr(dummy, new CppVal(gVar, gT), site);
            sb.append(dummy.out);
            sb.append("        return ").append(boxed).append(";\n    }\n");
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
            EmitCtx ctx = new EmitCtx(ci.mod, null, ci.shape.name() + ".<init>", ctor.returnType());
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

        EmitCtx ctx = new EmitCtx(ci.mod, null, ci.shape.name() + ".<init>", ctor.returnType());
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
            for (CaptureFieldInfo cfi : ci.captures) {
                if (cfi.isOuter()) callArgs.add(cfi.cppName());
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
            for (CaptureFieldInfo cfi : ci.captures) {
                String capT =
                        cfi.isCell()
                                ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                        + cfi.storageType().cppName()
                                        + ">>"
                                : cfi.storageType().cppName();
                if (cfi.isOuter()) {
                    ctx.emitLine(
                            "new (&_self_raw->"
                                    + cfi.cppName()
                                    + ") "
                                    + capT
                                    + "(std::move("
                                    + cfi.cppName()
                                    + "));");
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

            // Execute inline class body statements (skipping static and method defs)
            for (HirExpr s : ci.hir.body()) {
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

    private void emitObjectInit(ClassInfo ci, StringBuilder defSb) {
        CppType objT = ci.instanceType(Capability.MUT_SHARED, BorrowFlavor.NONE, false);
        CtorInfo ctor = ci.ctors.get(0);
        defSb.append("static ")
                .append(objT.cppName())
                .append(' ')
                .append(ci.objectInitFnName)
                .append("() {\n");
        defSb.append("    if (")
                .append(ci.objectInitFnName)
                .append("_state == 2) return ")
                .append(ci.objectSingletonName)
                .append(";\n");
        defSb.append("    ").append(ci.staticInitFnName).append("();\n");
        defSb.append("    ").append(ci.objectInitFnName).append("_state = 1;\n");
        defSb.append("    auto _inst = ").append(ctor.cppName()).append("();\n");
        defSb.append("    const_cast<")
                .append(ci.structName)
                .append("*>(_inst.get())->hdr.rc = babble::kImmortalRc;\n");
        defSb.append("    ").append(ci.objectSingletonName).append(" = std::move(_inst);\n");
        defSb.append("    ").append(ci.objectInitFnName).append("_state = 2;\n");
        defSb.append("    return ").append(ci.objectSingletonName).append(";\n}\n\n");
    }

    private void emitClassHooksITablesAndClassVal(ClassInfo ci, StringBuilder defSb) {
        String tag = ci.structName;
        // 1. destroy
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
                    defSb.append("    o->").append(cfi.cppName()).append(".~mut_shared_ptr();\n");
                } else if (!cfi.storageType().isTriviallyDestructible()) {
                    emitExplicitDestruct(defSb, "o->" + cfi.cppName(), cfi.storageType());
                }
            }
        }
        defSb.append("}\n\n");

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
            defSb.append("}\n\n");
        }

        // 3. equals_fn, hash_fn, to_str_fn, compare_fn, get_member_fn, set_member_fn
        emitEqualityHashToStrCompareHooks(ci, defSb);
        emitDynamicMemberHooks(ci, defSb);

        // 4. Interface bitset words & $ITable thunks
        itables.emitClassITables(ci, defSb);

        // 5. BabbleClassVal singleton
        itables.emitClassValSingleton(ci, defSb);
    }

    private static boolean isMutableSharedEdge(CppType t) {
        if (t instanceof CppType.AnyRef) return true;
        if (t instanceof CppType.HeapRef hr) {
            return hr.isMutSharedPtr();
        }
        return false;
    }

    private static void emitExplicitDestruct(StringBuilder sb, String access, CppType t) {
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

    private void emitEqualityHashToStrCompareHooks(ClassInfo ci, StringBuilder defSb) {
        String tag = ci.structName;
        // equals
        defSb.append("static bool ")
                .append(tag)
                .append(
                        "_equals(const babble::BabbleHeader* a, const babble::BabbleHeader* b, bool total_same, uint32_t site) {\n");
        defSb.append("    (void)site;\n");
        defSb.append("    if (a == b && !total_same) return true;\n");
        FunctionEntry customEq = objects.findMethodFunction(ci, "equals", -1);
        if (customEq != null && customEq.hir().params().size() == 1) {
            defSb.append("    if (!total_same) {\n");
            String selfArg = selfArgFromHeader(ci, "a", customEq);
            EmitCtx ectx = new EmitCtx(ci.mod, null, ci.shape.name() + ".equals", CppTypes.UNIT);
            CppVal bAny =
                    new CppVal(
                            "babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(b)))",
                            CppTypes.ANY);
            CppVal arg0 = fe.exprs.coerce(ectx, bAny, customEq.paramTypes().get(0), ci.hir.line());
            defSb.append(ectx.out);
            String extraMask = customEq.hasOptMask() ? ", 0ULL" : "";
            String call = customEq.cppName() + "(" + selfArg + ", " + arg0.expr() + extraMask + ")";
            if (customEq.returnType() instanceof CppType.Scalar sc
                    && sc.kind() == PrimitiveKind.BOOL) {
                defSb.append("        return ").append(call).append(";\n");
            } else {
                defSb.append("        auto _eqr = ")
                        .append(call)
                        .append("; return !_eqr.is_null();\n");
            }
            defSb.append("    }\n");
        }
        if (ci.shape.isValue() && !ci.hir.isEnum()) {
            defSb.append("    if (!b || b->type_id != ")
                    .append(ci.runtimeTypeId)
                    .append(") return false;\n");
            defSb.append("    auto* x = reinterpret_cast<const ").append(tag).append("*>(a);\n");
            defSb.append("    auto* y = reinterpret_cast<const ").append(tag).append("*>(b);\n");
            defSb.append("    (void)x; (void)y;\n");
            for (FieldInfo fi : ci.fields) {
                CppVal fx = new CppVal("x->" + fi.cppName(), fi.type());
                CppVal fy = new CppVal("y->" + fi.cppName(), fi.type());
                defSb.append("    if (total_same ? !(")
                        .append(fe.exprs.emitSameExpr(fx, fy))
                        .append(") : !(")
                        .append(fe.exprs.emitEqualsExpr(fx, fy))
                        .append(")) return false;\n");
            }
            defSb.append("    return true;\n");
        } else {
            defSb.append("    return a == b;\n");
        }
        defSb.append("}\n\n");

        // hashCode
        defSb.append("static int32_t ")
                .append(tag)
                .append("_hash(const babble::BabbleHeader* h, uint32_t site) {\n");
        defSb.append("    (void)site;\n");
        FunctionEntry customHash = objects.findMethodFunction(ci, "hashCode", -1);
        if (customHash != null && customHash.hir().params().isEmpty()) {
            String selfArg = selfArgFromHeader(ci, "h", customHash);
            String extraMask = customHash.hasOptMask() ? ", 0ULL" : "";
            defSb.append("    return static_cast<int32_t>(")
                    .append(customHash.cppName())
                    .append('(')
                    .append(selfArg)
                    .append(extraMask)
                    .append("));\n}\n\n");
        } else if (ci.hir.isEnum()) {
            defSb.append("    return reinterpret_cast<const ")
                    .append(tag)
                    .append("*>(h)->enum_ordinal;\n}\n\n");
        } else if (ci.shape.isValue()) {
            defSb.append("    auto* o = reinterpret_cast<const ")
                    .append(tag)
                    .append("*>(h); (void)o;\n");
            defSb.append("    uint32_t acc = 1u;\n");
            EmitCtx hctx = new EmitCtx(ci.mod, null, ci.shape.name() + ".hashCode", CppTypes.UNIT);
            for (FieldInfo fi : ci.fields) {
                String boxed =
                        fe.exprs.boxToAnyExpr(hctx, new CppVal("o->" + fi.cppName(), fi.type()), 0);
                defSb.append(hctx.out);
                hctx.out.setLength(0);
                defSb.append("    { babble::BabbleAny _fv = ").append(boxed).append(";\n");
                defSb.append(
                        "      acc = 31u * acc + static_cast<uint32_t>(babble::bb_any_hash(_fv.is_null() ? nullptr : &_fv->hdr, site)); }\n");
            }
            defSb.append("    return static_cast<int32_t>(acc);\n}\n\n");
        } else {
            defSb.append("    uintptr_t p = reinterpret_cast<uintptr_t>(h);\n");
            defSb.append("    return static_cast<int32_t>((p >> 4) ^ (p >> 20));\n}\n\n");
        }

        // toString
        defSb.append("static babble::RcStr ")
                .append(tag)
                .append("_to_str(const babble::BabbleHeader* h, uint32_t site) {\n");
        defSb.append("    (void)site;\n");
        FunctionEntry customTs = objects.findClassOrDefaultMethod(ci, "toString", -1, null);
        if (customTs != null && acceptsZeroArgs(customTs.hir())) {
            String selfArg = selfArgFromHeader(ci, "h", customTs);
            String optMask =
                    customTs.hasOptMask()
                            ? ", " + allOptionalMaskLiteral(customTs.hir().params().size())
                            : "";
            String rawCall =
                    customTs.hir().params().isEmpty()
                            ? customTs.cppName() + "(" + selfArg + optMask + ")"
                            : emitZeroArgCallWithDefaults(ci, "h", customTs);
            if (customTs.returnType() instanceof CppType.Str) {
                defSb.append("    return ").append(rawCall).append(";\n}\n\n");
            } else {
                defSb.append("    return babble::bb_to_str(").append(rawCall).append(");\n}\n\n");
            }
        } else if (ci.hir.isEnum()) {
            defSb.append("    return reinterpret_cast<const ")
                    .append(tag)
                    .append("*>(h)->enum_name;\n}\n\n");
        } else if (ci.shape.isValue()) {
            defSb.append("    auto* o = reinterpret_cast<const ")
                    .append(tag)
                    .append("*>(h); (void)o;\n");
            defSb.append("    babble::RcStr acc = ")
                    .append(fe.linker.internStringExpr(ci.shape.name() + "("))
                    .append(";\n");
            for (int i = 0; i < ci.fields.size(); i++) {
                FieldInfo fi = ci.fields.get(i);
                String prefix = (i > 0 ? ", " : "") + fi.name() + ": ";
                defSb.append("    acc = babble::bb_concat(acc, ")
                        .append(fe.linker.internStringExpr(prefix))
                        .append(");\n");
                if (fi.type() instanceof CppType.PodRecord pod) {
                    defSb.append("    acc = babble::bb_concat(acc, babble::bb_to_str(")
                            .append(pod.boxStructName())
                            .append("::box(o->")
                            .append(fi.cppName())
                            .append(")));\n");
                } else {
                    defSb.append("    acc = babble::bb_concat(acc, babble::bb_to_str(o->")
                            .append(fi.cppName())
                            .append("));\n");
                }
            }
            defSb.append("    return babble::bb_concat(acc, ")
                    .append(fe.linker.internStringExpr(")"))
                    .append(");\n}\n\n");
        } else {
            defSb.append("    return ")
                    .append(fe.linker.internStringExpr(ci.shape.name()))
                    .append(";\n}\n\n");
        }

        // compareTo (optional)
        FunctionEntry customCmp = objects.findClassOrDefaultMethod(ci, "compareTo", -1, null);
        if ((customCmp != null && customCmp.hir().params().size() == 1) || ci.hir.isEnum()) {
            defSb.append("static int32_t ")
                    .append(tag)
                    .append(
                            "_compare(const babble::BabbleHeader* a, const babble::BabbleHeader* b, uint32_t site) {\n");
            defSb.append("    (void)site;\n");
            if (ci.hir.isEnum()) {
                defSb.append("    return reinterpret_cast<const ")
                        .append(tag)
                        .append("*>(a)->enum_ordinal - reinterpret_cast<const ")
                        .append(tag)
                        .append("*>(b)->enum_ordinal;\n}\n\n");
            } else {
                String selfArg = selfArgFromHeader(ci, "a", customCmp);
                EmitCtx cctx =
                        new EmitCtx(ci.mod, null, ci.shape.name() + ".compareTo", CppTypes.UNIT);
                CppVal bAny =
                        new CppVal(
                                "babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(b)))",
                                CppTypes.ANY);
                CppVal arg0 =
                        fe.exprs.coerce(cctx, bAny, customCmp.paramTypes().get(0), ci.hir.line());
                defSb.append(cctx.out);
                String extra = customCmp.hasOptMask() ? ", 0ULL" : "";
                defSb.append("    return static_cast<int32_t>(")
                        .append(customCmp.cppName())
                        .append('(')
                        .append(selfArg)
                        .append(", ")
                        .append(arg0.expr())
                        .append(extra)
                        .append("));\n}\n\n");
            }
        }
    }

    private static boolean acceptsZeroArgs(org.babblelang.ir.hir.HirFunction fn) {
        for (int i = 0; i < fn.params().size(); i++) {
            if (i == fn.effectiveRestIndex()) continue;
            if (fn.params().get(i).defaultValue() == null) return false;
        }
        return true;
    }

    private static String allOptionalMaskLiteral(int paramCount) {
        if (paramCount <= 0) return "0ULL";
        long mask = paramCount >= 64 ? -1L : ((1L << paramCount) - 1L);
        return "0x" + Long.toHexString(mask) + "ULL";
    }

    private static String emitZeroArgCallWithDefaults(
            ClassInfo ci, String hdrExpr, FunctionEntry fn) {
        List<String> args = new ArrayList<>();
        args.add(selfArgFromHeader(ci, hdrExpr, fn));
        for (CppType pt : fn.paramTypes()) {
            args.add(pt.defaultInitExpr());
        }
        if (fn.hasOptMask()) {
            args.add(allOptionalMaskLiteral(fn.paramTypes().size()));
        }
        return fn.cppName() + "(" + String.join(", ", args) + ")";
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
                    .append(") == 0) {\n");
            defSb.append(
                            "        return babble::BabbleAny(babble::BabbleBoundMethod::create(babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(h))), &")
                    .append(bmName)
                    .append(", ")
                    .append(CppNameMangler.formatCStringLiteral(me.getKey()))
                    .append("));\n    }\n");
        }
        for (Map.Entry<String, List<Integer>> oe : ci.hir.overloadMethodFunctionIds().entrySet()) {
            List<Integer> ids = oe.getValue();
            defSb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(oe.getKey()))
                    .append(") == 0) {\n");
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
                        defSb, "_ov->alts[" + i + "]", mfn.hir());
            }
            defSb.append("        return babble::BabbleAny(_ov);\n    }\n");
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
                .append("*>(h); (void)o; (void)val;\n");
        for (FieldInfo fi : ci.fields) {
            if (!fi.mutable()) continue;
            defSb.append("    if (std::strcmp(member, ")
                    .append(CppNameMangler.formatCStringLiteral(fi.name()))
                    .append(") == 0) {\n");
            EmitCtx sctx = new EmitCtx(ci.mod, null, ci.shape.name(), CppTypes.UNIT);
            CppVal unboxed =
                    fe.exprs.coerce(
                            sctx, new CppVal("val", CppTypes.ANY), fi.type(), ci.hir.line());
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
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such writable member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");
    }
}
