package org.babblelang.backend.nativecpp;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirPattern;

/**
 * Lowers Babble symbolic and value-backed {@code enum} declarations, {@link HirExpr.EnumConstRef},
 * {@link HirExpr.EnumOp}, and {@link HirPattern.BabbleEnumConst} ({@code BIP050-I2}, {@code
 * BIP056}).
 */
final class CppEnumEmitter {
    private final CppFunctionEmitter fe;

    CppEnumEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
    }

    static String valueOfFnName(ClassInfo ci) {
        return ci.enumInitFnName + "_value_of";
    }

    static String fromValueFnName(ClassInfo ci) {
        return ci.enumInitFnName + "_from_value";
    }

    void emitEnumDeclsAndDefs(ClassInfo ci, StringBuilder declSb, StringBuilder defSb) {
        if (!ci.hir.isEnum() || ci.hir.enumInfo() == null) {
            return;
        }
        HirEnumInfo ei = ci.hir.enumInfo();
        List<HirEnumInfo.HirEnumConstant> consts = ei.constants();
        int n = consts.size();
        String ptrType = "babble::shared_ptr<const " + ci.structName + ">";

        declSb.append("static void ").append(ci.enumInitFnName).append("();\n");
        declSb.append("static ")
                .append(ptrType)
                .append(' ')
                .append(valueOfFnName(ci))
                .append("(const babble::RcStr& name);\n");
        if (ei.hasValue()) {
            declSb.append("static ")
                    .append(ptrType)
                    .append(' ')
                    .append(fromValueFnName(ci))
                    .append('(')
                    .append(ci.enumValueCppType.cppName())
                    .append(" v);\n");
        }

        // 1. enum_init_<tag>()
        EmitCtx ctx = new EmitCtx(ci.mod, null, ci.shape.name() + ".<enum>", CppTypes.UNIT);
        ctx.indent = 2;
        for (int i = 0; i < n; i++) {
            HirEnumInfo.HirEnumConstant ec = consts.get(i);
            String rawVar = "_ec_" + i;
            ctx.emitLine(
                    "auto* "
                            + rawVar
                            + " = babble::bb_alloc_raw<"
                            + ci.structName
                            + ">("
                            + ci.runtimeTypeId
                            + ");");
            ctx.emitLine(rawVar + "->hdr.rc = babble::kImmortalRc;");
            ctx.emitLine(
                    "new (&"
                            + rawVar
                            + "->enum_name) babble::RcStr("
                            + fe.linker.internStringExpr(ec.name())
                            + ");");
            ctx.emitLine(rawVar + "->enum_ordinal = " + ec.ordinal() + ";");
            if (ei.hasValue()) {
                ctx.emitLine(
                        "new (&"
                                + rawVar
                                + "->enum_value) "
                                + ci.enumValueCppType.cppName()
                                + "("
                                + ci.enumValueCppType.defaultInitExpr()
                                + ");");
            }
            ctx.emitLine(
                    ci.enumConstArrayName
                            + "["
                            + i
                            + "] = "
                            + ptrType
                            + "::adopt("
                            + rawVar
                            + ");");
        }

        // Evaluate backing values after constant singletons exist
        if (ei.hasValue()) {
            for (int i = 0; i < n; i++) {
                HirEnumInfo.HirEnumConstant ec = consts.get(i);
                CppVal initVal;
                if (ec.initExpr() != null) {
                    initVal = fe.exprs.evalCoerced(ctx, ec.initExpr(), ci.enumValueCppType);
                } else if (ec.hasConstNull()) {
                    initVal =
                            fe.exprs.coerce(
                                    ctx,
                                    new CppVal("babble::kNull", CppTypes.UNIT),
                                    ci.enumValueCppType,
                                    ci.hir.line());
                } else {
                    initVal =
                            fe.exprs.coerce(
                                    ctx,
                                    fe.exprs.emitConstObject(ec.constScalarValue()),
                                    ci.enumValueCppType,
                                    ci.hir.line());
                }
                ctx.emitLine(
                        "const_cast<"
                                + ci.structName
                                + "*>("
                                + ci.enumConstArrayName
                                + "["
                                + i
                                + "].get())->enum_value = "
                                + initVal.expr()
                                + ";");
            }
            if (ei.needsRuntimeDuplicateCheck() && n > 1) {
                int site =
                        fe.linker.siteTable.recordDirect(
                                ci.mod.input.displayName(), ci.shape.name(), ci.hir.line());
                for (int i = 1; i < n; i++) {
                    CppVal vi =
                            new CppVal(
                                    ci.enumConstArrayName + "[" + i + "]->enum_value",
                                    ci.enumValueCppType);
                    for (int j = 0; j < i; j++) {
                        CppVal vj =
                                new CppVal(
                                        ci.enumConstArrayName + "[" + j + "]->enum_value",
                                        ci.enumValueCppType);
                        String eq = fe.exprs.emitEqualsExpr(vi, vj);
                        String fmtVal = fe.exprs.boxToAnyExpr(ctx, vi, ci.hir.line());
                        ctx.emitLine(
                                "if ("
                                        + eq
                                        + ") babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"Duplicate enum value: \"), babble::bb_any_to_str("
                                        + fmtVal
                                        + ".is_null() ? nullptr : &"
                                        + fmtVal
                                        + "->hdr, "
                                        + site
                                        + "u)), "
                                        + site
                                        + "u);");
                    }
                }
            }
        }

        // Populate canonical values() list
        ctx.emitLine("auto _elist = babble::BabbleList::create(" + n + ");");
        for (int i = 0; i < n; i++) {
            ctx.emitLine(
                    "_elist->add(babble::BabbleAny(" + ci.enumConstArrayName + "[" + i + "]));");
        }
        ctx.emitLine(
                ci.enumValuesListName
                        + " = babble::mut_shared_ptr<babble::BabbleList>(std::move(_elist));");

        // Populate static field globals for constants & aliases
        for (int i = 0; i < n; i++) {
            String g = ci.staticFieldGlobals.get(consts.get(i).name());
            if (g != null) {
                CppType gt = ci.staticFieldTypes.get(consts.get(i).name());
                CppVal cVal =
                        new CppVal(
                                ci.enumConstArrayName + "[" + i + "]",
                                ci.instanceType(Capability.CONST_SHARED, BorrowFlavor.NONE, false));
                ctx.emitLine(
                        g + " = " + fe.exprs.coerce(ctx, cVal, gt, ci.hir.line()).expr() + ";");
                ctx.emitLine(g + "_def = true;");
            }
        }
        for (Map.Entry<String, Integer> a : ei.aliases().entrySet()) {
            String g = ci.staticFieldGlobals.get(a.getKey());
            if (g != null && a.getValue() >= 0 && a.getValue() < n) {
                CppType gt = ci.staticFieldTypes.get(a.getKey());
                CppVal cVal =
                        new CppVal(
                                ci.enumConstArrayName + "[" + a.getValue() + "]",
                                ci.instanceType(Capability.CONST_SHARED, BorrowFlavor.NONE, false));
                ctx.emitLine(
                        g + " = " + fe.exprs.coerce(ctx, cVal, gt, ci.hir.line()).expr() + ";");
                ctx.emitLine(g + "_def = true;");
            }
        }

        if (ci.hir.staticBlock() != null) {
            for (HirExpr s : ci.hir.staticBlock().body()) {
                fe.emitStmt(ctx, s);
            }
        }

        defSb.append("static void ").append(ci.enumInitFnName).append("() {\n");
        defSb.append("    if (").append(ci.enumInitFnName).append("_state != 0) return;\n");
        defSb.append("    ").append(ci.enumInitFnName).append("_state = 1;\n");
        defSb.append("    try {\n");
        defSb.append(ctx.prologue);
        defSb.append(ctx.out);
        defSb.append("    } catch (...) {\n");
        defSb.append("        ").append(ci.enumInitFnName).append("_state = 0;\n");
        defSb.append("        throw;\n");
        defSb.append("    }\n");
        defSb.append("    ").append(ci.enumInitFnName).append("_state = 2;\n");
        defSb.append("}\n\n");

        // 2. valueOf(name)
        defSb.append("static ")
                .append(ptrType)
                .append(' ')
                .append(valueOfFnName(ci))
                .append("(const babble::RcStr& name) {\n");
        defSb.append("    ").append(ci.enumInitFnName).append("();\n");
        defSb.append("    if (name.is_null()) return ").append(ptrType).append("();\n");
        for (HirEnumInfo.HirEnumConstant ec : consts) {
            defSb.append("    if (name == ")
                    .append(fe.linker.internStringExpr(ec.name()))
                    .append(") return ")
                    .append(ci.enumConstArrayName)
                    .append('[')
                    .append(ec.ordinal())
                    .append("];\n");
        }
        for (Map.Entry<String, Integer> a : ei.aliases().entrySet()) {
            defSb.append("    if (name == ")
                    .append(fe.linker.internStringExpr(a.getKey()))
                    .append(") return ")
                    .append(ci.enumConstArrayName)
                    .append('[')
                    .append(a.getValue())
                    .append("];\n");
        }
        defSb.append("    return ").append(ptrType).append("();\n}\n\n");

        // 3. fromValue(v)
        if (ei.hasValue()) {
            defSb.append("static ")
                    .append(ptrType)
                    .append(' ')
                    .append(fromValueFnName(ci))
                    .append('(')
                    .append(ci.enumValueCppType.cppName())
                    .append(" v) {\n");
            defSb.append("    ").append(ci.enumInitFnName).append("();\n");
            CppVal vVal = new CppVal("v", ci.enumValueCppType);
            for (int i = 0; i < n; i++) {
                CppVal cVal =
                        new CppVal(
                                ci.enumConstArrayName + "[" + i + "]->enum_value",
                                ci.enumValueCppType);
                defSb.append("    if (")
                        .append(fe.exprs.emitEqualsExpr(cVal, vVal))
                        .append(") return ")
                        .append(ci.enumConstArrayName)
                        .append('[')
                        .append(i)
                        .append("];\n");
            }
            defSb.append("    return ").append(ptrType).append("();\n}\n\n");
        }
    }

    private ClassInfo resolveEnumClass(
            EmitCtx ctx, int classId, String typeId, String externalJvm) {
        ClassInfo ci = fe.linker.objects.classByTypeId(typeId);
        if (ci == null && classId >= 0) {
            ci = fe.linker.objects.classInModule(ctx.module.index, classId);
        }
        if (ci == null && externalJvm != null) {
            ci = fe.linker.objects.classByJvmName(externalJvm);
        }
        return ci;
    }

    CppVal emitEnumConstRef(EmitCtx ctx, HirExpr.EnumConstRef ecr) {
        if (ecr.receiver() != null) {
            fe.emitStmt(ctx, ecr.receiver());
        }
        ClassInfo ci =
                resolveEnumClass(ctx, ecr.classId(), ecr.typeId(), ecr.externalEnumJvmName());
        if (ci == null) {
            fe.linker.reportUnsupported(ecr.meta().line(), "unresolved enum " + ecr.enumName());
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        int site = fe.recordSite(ctx, ecr.meta());
        ctx.emitLine("babble::bcall<" + site + "u>([&]() { " + ci.enumInitFnName + "(); });");
        CppType retT = ci.instanceType(Capability.CONST_SHARED, BorrowFlavor.NONE, false);
        return new CppVal(ci.enumConstArrayName + "[" + ecr.ordinal() + "]", retT);
    }

    CppVal emitEnumOp(EmitCtx ctx, HirExpr.EnumOp op) {
        ClassInfo ci = fe.linker.objects.classByTypeId(op.typeId());
        if (ci == null) {
            fe.linker.reportUnsupported(op.meta().line(), "unresolved enum op " + op.enumName());
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        int site = fe.recordSite(ctx, op.meta());
        CppType enumPtrT = ci.instanceType(Capability.CONST_SHARED, BorrowFlavor.NONE, true);
        return switch (op.op()) {
            case NAME -> {
                CppVal r = fe.exprs.evalCoerced(ctx, op.receiver(), enumPtrT);
                String tmp = ctx.nextTemp("en");
                ctx.emitLine(enumPtrT.cppName() + " " + tmp + " = " + r.expr() + ";");
                ctx.emitLine(
                        "if ("
                                + tmp
                                + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                + site
                                + "u);");
                yield new CppVal(tmp + "->enum_name", CppTypes.STR);
            }
            case ORDINAL -> {
                CppVal r = fe.exprs.evalCoerced(ctx, op.receiver(), enumPtrT);
                String tmp = ctx.nextTemp("eo");
                ctx.emitLine(enumPtrT.cppName() + " " + tmp + " = " + r.expr() + ";");
                ctx.emitLine(
                        "if ("
                                + tmp
                                + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                + site
                                + "u);");
                yield new CppVal(tmp + "->enum_ordinal", new CppType.Scalar(PrimitiveKind.INT));
            }
            case VALUE -> {
                CppVal r = fe.exprs.evalCoerced(ctx, op.receiver(), enumPtrT);
                String tmp = ctx.nextTemp("ev");
                ctx.emitLine(enumPtrT.cppName() + " " + tmp + " = " + r.expr() + ";");
                ctx.emitLine(
                        "if ("
                                + tmp
                                + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                + site
                                + "u);");
                yield new CppVal(tmp + "->enum_value", ci.enumValueCppType);
            }
            case VALUES -> {
                if (op.receiver() != null) fe.emitStmt(ctx, op.receiver());
                ctx.emitLine(
                        "babble::bcall<" + site + "u>([&]() { " + ci.enumInitFnName + "(); });");
                yield new CppVal(
                        ci.enumValuesListName,
                        CppType.HeapRef.coreObj(
                                22,
                                "babble::BabbleList",
                                Capability.MUT_SHARED,
                                BorrowFlavor.NONE,
                                false,
                                false,
                                false));
            }
            case VALUE_OF -> {
                if (op.receiver() != null) fe.emitStmt(ctx, op.receiver());
                CppVal nameVal = fe.exprs.evalCoerced(ctx, op.arg(), CppTypes.STR_NULLABLE);
                yield new CppVal(
                        "babble::bcall<"
                                + site
                                + "u>([&]() { return "
                                + valueOfFnName(ci)
                                + "("
                                + nameVal.expr()
                                + "); })",
                        enumPtrT);
            }
            case FROM_VALUE -> {
                if (op.receiver() != null) fe.emitStmt(ctx, op.receiver());
                CppVal vVal = fe.exprs.evalCoerced(ctx, op.arg(), ci.enumValueCppType);
                yield new CppVal(
                        "babble::bcall<"
                                + site
                                + "u>([&]() { return "
                                + fromValueFnName(ci)
                                + "("
                                + vVal.expr()
                                + "); })",
                        enumPtrT);
            }
            case COMPARE_TO -> {
                CppVal r = fe.exprs.evalCoerced(ctx, op.receiver(), enumPtrT);
                CppVal a = fe.exprs.evalCoerced(ctx, op.arg(), enumPtrT);
                String tr = ctx.nextTemp("ec_l");
                String ta = ctx.nextTemp("ec_r");
                ctx.emitLine(enumPtrT.cppName() + " " + tr + " = " + r.expr() + ";");
                ctx.emitLine(enumPtrT.cppName() + " " + ta + " = " + a.expr() + ";");
                ctx.emitLine(
                        "if ("
                                + tr
                                + ".is_null() || "
                                + ta
                                + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                + site
                                + "u);");
                yield new CppVal(
                        "(" + tr + "->enum_ordinal - " + ta + "->enum_ordinal)",
                        new CppType.Scalar(PrimitiveKind.INT));
            }
        };
    }

    String emitEnumPatternTest(EmitCtx ctx, CppVal scrut, HirPattern.BabbleEnumConst pat) {
        ClassInfo ci = fe.linker.objects.classByTypeId(pat.typeId());
        if (ci == null) {
            return "false";
        }
        ctx.emitLine(ci.enumInitFnName + "();");
        if (scrut.type() instanceof CppType.HeapRef hr && hr.runtimeTypeId() == ci.runtimeTypeId) {
            String ptr = hr.isRawPointer() ? scrut.expr() : scrut.expr() + ".get()";
            return "(" + ptr + " != nullptr && " + ptr + "->enum_ordinal == " + pat.ordinal() + ")";
        }
        String anyExpr = fe.exprs.boxToAnyExpr(ctx, scrut, pat.line());
        String tmp = ctx.nextTemp("ep");
        ctx.emitLine("babble::BabbleAny " + tmp + " = " + anyExpr + ";");
        return "(!"
                + tmp
                + ".is_null() && "
                + tmp
                + "->hdr.type_id == "
                + ci.runtimeTypeId
                + " && reinterpret_cast<const "
                + ci.structName
                + "*>(&"
                + tmp
                + "->hdr)->enum_ordinal == "
                + pat.ordinal()
                + ")";
    }
}
