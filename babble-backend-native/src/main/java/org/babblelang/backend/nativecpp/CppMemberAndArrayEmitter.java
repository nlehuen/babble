package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.CaptureFieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Lowers object/record/interface member reads & writes, constructors ({@link HirExpr.DirectNew}),
 * functional-but-in-place record reuse ({@link HirExpr.RecordReuse}), and direct/static/interface/
 * super/safe method calls ({@code BIP050-I2}).
 */
final class CppMemberAndArrayEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;
    final CppArrayEmitter arrays;
    final CppSuperCallEmitter superCalls;

    CppMemberAndArrayEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
        this.objects = fe.linker.objects;
        this.arrays = new CppArrayEmitter(fe, objects);
        this.superCalls = new CppSuperCallEmitter(fe, objects, this);
    }

    ClassInfo resolveClass(EmitCtx ctx, int classId, String typeId, String jvmName, HirExpr recv) {
        ClassInfo ci = objects.classByTypeId(typeId);
        if (ci == null && classId >= 0) {
            ci = objects.classInModule(ctx.module.index, classId);
        }
        if (ci == null && jvmName != null) {
            ci = objects.classByJvmName(jvmName);
        }
        if (ci == null
                && recv != null
                && recv.meta() != null
                && recv.meta().checkedType() != null) {
            CppType rt = CppTypes.fromMeta(recv.meta(), objects);
            if (rt instanceof CppType.PodRecord pod) {
                ci = objects.classByTypeId(pod.babbleTypeId());
            } else if (rt instanceof CppType.OptPod op) {
                ci = objects.classByTypeId(op.pod().babbleTypeId());
            } else if (rt instanceof CppType.HeapRef hr && hr.babbleTypeId() != null) {
                ci = objects.classByTypeId(hr.babbleTypeId());
            }
        }
        return ci;
    }

    CppVal emitThisRef(EmitCtx ctx, HirExpr.ThisRef tr) {
        if (tr.var() != null) {
            HirVar tv = tr.var();
            boolean inEnv =
                    ctx.envExpr != null
                            && ctx.function != null
                            && ctx.function.hir().capturedVars().stream()
                                    .anyMatch(cv -> cv.id() == tv.id());
            if (ctx.locals.containsKey(tv.id()) || inEnv) {
                return fe.exprs.readVarOrCaptureValue(ctx, tv, tr.meta());
            }
        }
        if (ctx.thisExpr != null && ctx.thisType != null) {
            return new CppVal(ctx.thisExpr, ctx.thisType);
        }
        if (tr.enclosingClassId() >= 0) {
            ClassInfo ci = objects.classInModule(ctx.module.index, tr.enclosingClassId());
            if (ci != null) {
                if (ci.perEval) {
                    if (ctx.perEvalClassValExpr != null) {
                        return new CppVal(ctx.perEvalClassValExpr, CppTypes.ANY_NON_NULL);
                    }
                    if (ctx.function != null
                            && ctx.envExpr != null
                            && objects.isPerEvalStaticFn(
                                    ctx.function.modIdx(), ctx.function.fnId())) {
                        return new CppVal(ctx.envExpr + "->_static_this", CppTypes.ANY_NON_NULL);
                    }
                } else {
                    return new CppVal(
                            "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClassVal*>(&"
                                    + ci.classValName
                                    + ")))",
                            CppTypes.ANY_NON_NULL);
                }
            }
        }
        if (tr.var() != null) {
            return fe.exprs.readVarOrCaptureValue(ctx, tr.var(), tr.meta());
        }
        fe.linker.reportUnsupported(tr.meta().line(), "`this` outside class/interface scope");
        return new CppVal("babble::Unit{}", CppTypes.UNIT);
    }

    CppVal emitThisFieldInit(EmitCtx ctx, HirExpr.ThisFieldInit fiExpr) {
        ClassInfo ci = ctx.ownerClass;
        if (ci == null && fiExpr.classId() >= 0) {
            ci = objects.classInModule(ctx.module.index, fiExpr.classId());
        }
        FieldInfo fi = ci != null ? ci.fieldByMemberIdx.get(fiExpr.memberIndex()) : null;
        if (fi == null || ctx.thisExpr == null) {
            fe.linker.reportUnsupported(
                    fiExpr.meta().line(), "unresolved field init " + fiExpr.memberName());
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        String sep = ctx.thisType instanceof CppType.PodRecord ? "." : "->";
        CppVal val;
        if ("->".equals(sep)
                && isDirectSelfThisExpr(ctx, fiExpr.value())
                && fi.type() instanceof CppType.HeapRef dstHr
                && (dstHr.isConstSharedPtr() || dstHr.isMutSharedPtr())
                && ctx.thisType instanceof CppType.HeapRef selfHr
                && selfHr.structName().equals(dstHr.structName())) {
            String ptr =
                    dstHr.isMutSharedPtr()
                            ? "const_cast<" + dstHr.structName() + "*>(" + ctx.thisExpr + ")"
                            : ctx.thisExpr;
            val = new CppVal(dstHr.cppName() + "::retain(" + ptr + ")", dstHr);
        } else {
            val = fe.exprs.evalCoerced(ctx, fiExpr.value(), fi.type());
        }
        ctx.emitLine(ctx.thisExpr + sep + fi.cppName() + " = " + val.expr() + ";");
        if (fi.needsDefFlag()) {
            ctx.emitLine(ctx.thisExpr + sep + fi.cppName() + "_def = true;");
        }
        return new CppVal(ctx.thisExpr + sep + fi.cppName(), fi.type());
    }

    CppVal emitThisFieldGet(EmitCtx ctx, HirExpr.ThisFieldGet fg) {
        ClassInfo ci =
                resolveClass(ctx, fg.classId(), null, fg.externalClassJvmName(), fg.receiver());
        FieldInfo fi =
                ci != null
                        ? (fg.memberIndex() >= 0
                                ? ci.fieldByMemberIdx.get(fg.memberIndex())
                                : ci.fieldByName.get(fg.memberName()))
                        : null;
        if (ci == null || fi == null) {
            return emitDynamicSelect(
                    ctx,
                    new HirExpr.DynamicSelect(
                            fg.receiver(), fg.receiverText(), fg.memberName(), false, fg.meta()));
        }
        CppVal directAnyField =
                CppInterfacePropertySupport.tryEmitPinnedNarrowedAnyFieldGet(fe, ctx, fg, ci, fi);
        if (directAnyField != null) {
            return directAnyField;
        }
        CppVal recv = fe.exprs.eval(ctx, fg.receiver());
        int site = fe.recordSite(ctx, fg.meta());
        if (recv.type() instanceof CppType.PodRecord) {
            return new CppVal("(" + recv.expr() + "." + fi.cppName() + ")", fi.type());
        }
        if (recv.type() instanceof CppType.OptPod op
                && op.pod().runtimeTypeId() == ci.runtimeTypeId) {
            String podRef =
                    "babble::bb_non_null("
                            + recv.expr()
                            + ", "
                            + CppNameMangler.formatCStringLiteral(ci.shape.name())
                            + ", "
                            + site
                            + "u)";
            return new CppVal("(" + podRef + "." + fi.cppName() + ")", fi.type());
        }
        String ptrExpr = extractTypedStructPtr(ctx, recv, ci, false, site);
        if (fi.needsDefFlag() && !fg.definitelyDefined()) {
            ctx.emitLine(
                    "if (!"
                            + ptrExpr
                            + "->"
                            + fi.cppName()
                            + "_def) babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral(
                                    "Member used before definition: " + fi.name())
                            + ", "
                            + site
                            + "u);");
        }
        return new CppVal(ptrExpr + "->" + fi.cppName(), fi.type());
    }

    CppVal emitThisFieldAssign(EmitCtx ctx, HirExpr.ThisFieldAssign fa) {
        ClassInfo ci =
                resolveClass(ctx, fa.classId(), null, fa.externalClassJvmName(), fa.receiver());
        FieldInfo fi =
                ci != null
                        ? (fa.memberIndex() >= 0
                                ? ci.fieldByMemberIdx.get(fa.memberIndex())
                                : ci.fieldByName.get(fa.memberName()))
                        : null;
        if (ci == null || fi == null) {
            return emitDynamicFieldAssign(
                    ctx,
                    new HirExpr.DynamicFieldAssign(
                            fa.receiver(),
                            fa.receiverText(),
                            fa.memberName(),
                            fa.operator(),
                            fa.value(),
                            fa.targetText(),
                            fa.valueText(),
                            fa.meta()));
        }
        CppVal recv = fe.exprs.eval(ctx, fa.receiver());
        int site = fe.recordSite(ctx, fa.meta());
        if (recv.type() instanceof CppType.PodRecord) {
            String targetAccess = recv.expr() + "." + fi.cppName();
            CppVal rhs =
                    fe.exprs.computeAssignValue(
                            ctx,
                            new CppVal(targetAccess, fi.type()),
                            fa.operator(),
                            fa.value(),
                            fa.meta());
            CppVal coerced = fe.exprs.coerce(ctx, rhs, fi.type(), fa.meta().line());
            ctx.emitLine(targetAccess + " = " + coerced.expr() + ";");
            return new CppVal(targetAccess, fi.type());
        }
        String ptrExpr = extractTypedStructPtr(ctx, recv, ci, true, site);
        if (fi.needsDefFlag() && !fa.definitelyDefined()) {
            ctx.emitLine(
                    "if (!"
                            + ptrExpr
                            + "->"
                            + fi.cppName()
                            + "_def) babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral(
                                    "Member used before definition: " + fi.name())
                            + ", "
                            + site
                            + "u);");
        }
        CppVal rhs =
                fe.exprs.computeAssignValue(
                        ctx,
                        new CppVal(ptrExpr + "->" + fi.cppName(), fi.type()),
                        fa.operator(),
                        fa.value(),
                        fa.meta());
        CppVal coerced;
        if ("=".equals(fa.operator())
                && isDirectSelfThisExpr(ctx, fa.receiver())
                && isDirectSelfThisExpr(ctx, fa.value())
                && fi.type() instanceof CppType.HeapRef dstHr
                && (dstHr.isConstSharedPtr() || dstHr.isMutSharedPtr())
                && rhs.type() instanceof CppType.HeapRef rhsHr
                && rhsHr.structName().equals(dstHr.structName())) {
            coerced = new CppVal(dstHr.cppName() + "::retain(" + ptrExpr + ")", dstHr);
        } else {
            coerced = fe.exprs.coerce(ctx, rhs, fi.type(), fa.meta().line());
        }
        ctx.emitLine(ptrExpr + "->" + fi.cppName() + " = " + coerced.expr() + ";");
        if (fi.needsDefFlag()) {
            ctx.emitLine(ptrExpr + "->" + fi.cppName() + "_def = true;");
        }
        return new CppVal(ptrExpr + "->" + fi.cppName(), fi.type());
    }

    private static boolean isDirectSelfThisExpr(EmitCtx ctx, HirExpr expr) {
        if (ctx.thisExpr == null) {
            return false;
        }
        if (expr == null) {
            return true;
        }
        HirExpr e = CppHirPredicates.unwrapCallee(expr);
        if (e instanceof HirExpr.ThisRef tr) {
            return tr.var() == null
                    || "this".equals(tr.var().name())
                    || tr.var().kind() == org.babblelang.analysis.model.VariableKind.THIS;
        }
        return e instanceof HirExpr.VarRead vr
                && vr.var() != null
                && !ctx.locals.containsKey(vr.var().id())
                && ("this".equals(vr.var().name())
                        || vr.var().kind() == org.babblelang.analysis.model.VariableKind.THIS);
    }

    private String extractTypedStructPtr(
            EmitCtx ctx, CppVal recv, ClassInfo ci, boolean mutablePtr, int site) {
        String tmp = ctx.nextTemp("obj");
        String ptrType = (mutablePtr ? "" : "const ") + ci.structName + "*";
        if (recv.type() instanceof CppType.HeapRef hr && hr.runtimeTypeId() == ci.runtimeTypeId) {
            String raw;
            if (hr.isRawPointer()) {
                raw = recv.expr();
            } else if (!recv.moved() && !recv.expr().endsWith(")")) {
                raw = "(" + recv.expr() + ").get()";
            } else {
                String hold = ctx.nextTemp("oh");
                ctx.emitLine(hr.cppName() + " " + hold + " = " + recv.expr() + ";");
                raw = hold + ".get()";
            }
            if ("nullptr".equals(raw)) {
                raw = "static_cast<" + ptrType + ">(nullptr)";
            } else if (mutablePtr) {
                raw = "const_cast<" + ci.structName + "*>(" + raw + ")";
            }
            ctx.emitLine(ptrType + " " + tmp + " = " + raw + ";");
            if (hr.nullable() || hr.isRawPointer()) {
                ctx.emitLine(
                        "if (!"
                                + tmp
                                + ") babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                                + site
                                + "u);");
            }
            return tmp;
        }
        String anyExpr = fe.exprs.boxToAnyExpr(ctx, recv, 0);
        String hTmp = ctx.nextTemp("any_o");
        ctx.emitLine("const babble::BabbleAny& " + hTmp + " = " + anyExpr + ";");
        ctx.emitLine(
                "if ("
                        + hTmp
                        + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                        + site
                        + "u);");
        String cast =
                mutablePtr
                        ? "reinterpret_cast<" + ci.structName + "*>(&" + hTmp + "->hdr)"
                        : "reinterpret_cast<const " + ci.structName + "*>(&" + hTmp + "->hdr)";
        ctx.emitLine(ptrType + " " + tmp + " = " + cast + ";");
        return tmp;
    }

    CppVal emitDynamicSelect(EmitCtx ctx, HirExpr.DynamicSelect ds) {
        if (!ds.safe()) {
            ClassInfo staticCi = resolveDirectClassValueExpr(ctx, ds.receiver());
            if (staticCi != null
                    && !staticCi.perEval
                    && staticCi.staticFieldGlobals.containsKey(ds.memberName())) {
                int site = fe.recordSite(ctx, ds.meta());
                emitStaticReceiverTdzIfNeeded(ctx, ds.receiver(), site);
                String initFn =
                        staticCi.hir.isEnum() ? staticCi.enumInitFnName : staticCi.staticInitFnName;
                emitLazyStaticInitCall(ctx, initFn, site);
                String g = staticCi.staticFieldGlobals.get(ds.memberName());
                CppType gt = staticCi.staticFieldTypes.get(ds.memberName());
                ctx.emitLine(
                        "if (!"
                                + g
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(
                                        "Member used before definition: " + ds.memberName())
                                + ", "
                                + site
                                + "u);");
                return new CppVal(g, gt);
            }
            IfaceInfo staticIi = resolveDirectIfaceValueExpr(ctx, ds.receiver());
            if (staticIi != null
                    && !staticIi.perEval
                    && staticIi.staticFieldGlobals.containsKey(ds.memberName())) {
                int site = fe.recordSite(ctx, ds.meta());
                emitStaticReceiverTdzIfNeeded(ctx, ds.receiver(), site);
                emitLazyStaticInitCall(ctx, staticIi.staticInitFnName, site);
                String g = staticIi.staticFieldGlobals.get(ds.memberName());
                CppType gt = staticIi.staticFieldTypes.get(ds.memberName());
                ctx.emitLine(
                        "if (!"
                                + g
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(
                                        "Member used before definition: " + ds.memberName())
                                + ", "
                                + site
                                + "u);");
                return new CppVal(g, gt);
            }
        }

        CppVal ifProp =
                CppInterfacePropertySupport.tryEmitInterfacePropertySelect(fe, objects, ctx, ds);
        if (ifProp != null) {
            return ifProp;
        }

        CppVal recv = fe.exprs.eval(ctx, ds.receiver());
        int site = fe.recordSite(ctx, ds.meta());
        if (ds.safe() && recv.type() instanceof CppType.OptPod op) {
            ClassInfo sci = objects.classByTypeId(op.pod().babbleTypeId());
            FieldInfo sfi = sci != null ? sci.fieldByName.get(ds.memberName()) : null;
            if (sfi != null) {
                String rTmp =
                        CppExprEmitter.isPlainIdentifier(recv.expr())
                                ? recv.expr()
                                : ctx.nextTemp("ds_op");
                if (!rTmp.equals(recv.expr())) {
                    ctx.emitLine(op.cppName() + " " + rTmp + " = " + recv.expr() + ";");
                }
                CppType outT = CppTypes.makeNullable(sfi.type(), objects);
                String outV = ctx.nextTemp("ds_out");
                ctx.emitLine(outT.cppName() + " " + outV + " = " + outT.defaultInitExpr() + ";");
                ctx.emitLine("if (!" + rTmp + ".is_null()) {");
                ctx.indent++;
                CppVal fv =
                        fe.exprs.coerce(
                                ctx,
                                new CppVal(rTmp + ".val." + sfi.cppName(), sfi.type()),
                                outT,
                                ds.meta().line());
                ctx.emitLine(outV + " = " + fv.expr() + ";");
                ctx.indent--;
                ctx.emitLine("}");
                return new CppVal(outV, outT);
            }
        }
        String anyExpr = fe.exprs.boxToAnyExpr(ctx, recv, ds.meta().line());
        String rTmp = ctx.nextTemp("ds_r");
        ctx.emitLine("babble::BabbleAny " + rTmp + " = " + anyExpr + ";");
        String call =
                "babble::bb_dynamic_get_member("
                        + rTmp
                        + ".is_null() ? nullptr : &"
                        + rTmp
                        + "->hdr, "
                        + CppNameMangler.formatCStringLiteral(ds.memberName())
                        + ", "
                        + (ds.safe() ? "true" : "false")
                        + ", "
                        + site
                        + "u)";
        CppType targetT = CppTypes.fromMeta(ds.meta(), objects);
        if (ds.safe()) {
            targetT = CppTypes.makeNullable(targetT, objects);
        }
        return fe.exprs.coerce(ctx, new CppVal(call, CppTypes.ANY), targetT, ds.meta().line());
    }

    CppVal emitDynamicFieldAssign(EmitCtx ctx, HirExpr.DynamicFieldAssign da) {
        CppVal recv = fe.exprs.eval(ctx, da.receiver());
        int site = fe.recordSite(ctx, da.meta());
        String rTmp = ctx.nextTemp("dfa_r");
        ctx.emitLine(
                "babble::BabbleAny "
                        + rTmp
                        + " = "
                        + fe.exprs.boxToAnyExpr(ctx, recv, da.meta().line())
                        + ";");
        ctx.emitLine(
                "if ("
                        + rTmp
                        + ".is_null()) babble::bb_throw_msg(\"Cannot assign member on null\", "
                        + site
                        + "u);");
        CppVal newVal;
        if (da.operator() != null && !"=".equals(da.operator())) {
            String curCall =
                    "babble::bb_dynamic_get_member(&"
                            + rTmp
                            + "->hdr, "
                            + CppNameMangler.formatCStringLiteral(da.memberName())
                            + ", false, "
                            + site
                            + "u)";
            CppVal curTyped =
                    fe.exprs.coerce(
                            ctx,
                            new CppVal(curCall, CppTypes.ANY),
                            CppTypes.fromMeta(da.meta(), objects),
                            da.meta().line());
            newVal =
                    fe.exprs.computeAssignValue(
                            ctx, curTyped, da.operator(), da.value(), da.meta());
        } else {
            newVal = fe.exprs.eval(ctx, da.value());
        }
        String boxed = fe.exprs.boxToAnyExpr(ctx, newVal, da.meta().line());
        String vTmp = ctx.nextTemp("dfa_v");
        ctx.emitLine("babble::BabbleAny " + vTmp + " = " + boxed + ";");
        ctx.emitLine(
                "babble::bb_dynamic_set_member(&"
                        + rTmp
                        + "->hdr, "
                        + CppNameMangler.formatCStringLiteral(da.memberName())
                        + ", "
                        + vTmp
                        + ", "
                        + site
                        + "u);");
        return fe.exprs.coerce(
                ctx,
                new CppVal(vTmp, CppTypes.ANY),
                CppTypes.fromMeta(da.meta(), objects),
                da.meta().line());
    }

    private void emitStaticReceiverTdzIfNeeded(EmitCtx ctx, HirExpr recv, int site) {
        HirExpr raw = CppHirPredicates.unwrapCallee(recv);
        if (raw instanceof HirExpr.NameRead nr && !nr.definitelyDefined()) {
            var ge = ctx.module.globals.get(nr.name());
            if (ge != null) {
                ctx.emitLine(
                        "if (!"
                                + ge.cppName()
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(
                                        "Name used before definition: " + nr.name())
                                + ", "
                                + site
                                + "u);");
            }
        } else if (raw instanceof HirExpr.VarRead vr && !vr.var().definitelyDefined()) {
            fe.exprs.readVarOrCaptureValue(ctx, vr.var(), vr.meta());
        } else if (raw instanceof HirExpr.ModuleExportGet eg) {
            fe.emitStmt(ctx, eg.receiver());
            if (eg.target() != null && !eg.target().definitelyInitialized()) {
                var ext =
                        fe.linker.findExternalModule(
                                ctx.module, eg.target().moduleKey(), eg.target().moduleName());
                var exp = ext != null ? ext.globals.get(eg.target().name()) : null;
                if (exp != null) {
                    ctx.emitLine(
                            "if (!"
                                    + exp.cppName()
                                    + "_def) babble::bb_throw_msg("
                                    + CppNameMangler.formatCStringLiteral(
                                            "Member used before definition: " + eg.target().name())
                                    + ", "
                                    + site
                                    + "u);");
                }
            }
        } else if (raw instanceof HirExpr.ClassExpr ce) {
            for (HirVar tv : ce.typeRefVars()) {
                fe.exprs.readVarOrCaptureValue(ctx, tv, ce.meta());
            }
        } else if (raw instanceof HirExpr.InterfaceExpr ie) {
            for (HirVar tv : ie.typeRefVars()) {
                fe.exprs.readVarOrCaptureValue(ctx, tv, ie.meta());
            }
        }
    }

    private ClassInfo resolveDirectClassValueExpr(EmitCtx ctx, HirExpr e) {
        HirExpr raw = CppHirPredicates.unwrapCallee(e);
        if (raw instanceof HirExpr.NameRead nr && isShadowedInNsScope(ctx, nr.name())) {
            return null;
        }
        ClassInfo resolved = objects.forModule(ctx.module).resolveStaticClassExpr(raw);
        if (resolved != null) {
            return resolved;
        }
        if (raw instanceof HirExpr.ThisRef tr
                && tr.enclosingClassId() >= 0
                && (ctx.thisExpr == null || ctx.thisType instanceof CppType.AnyRef)) {
            ClassInfo ci = objects.classInModule(ctx.module.index, tr.enclosingClassId());
            if (ci != null && !ci.hir.isObject()) {
                return ci;
            }
        }
        return null;
    }

    private IfaceInfo resolveDirectIfaceValueExpr(EmitCtx ctx, HirExpr e) {
        HirExpr raw = CppHirPredicates.unwrapCallee(e);
        if (raw instanceof HirExpr.NameRead nr && isShadowedInNsScope(ctx, nr.name())) {
            return null;
        }
        return objects.forModule(ctx.module).resolveStaticIfaceExpr(raw);
    }

    private static boolean isShadowedInNsScope(EmitCtx ctx, String name) {
        for (int i = ctx.nsScopes.size() - 1; i >= 0; i--) {
            if (ctx.nsScopes.get(i).containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    CppVal emitClassExpr(EmitCtx ctx, HirExpr.ClassExpr ce) {
        for (HirVar tv : ce.typeRefVars()) {
            fe.exprs.readVarOrCaptureValue(ctx, tv, ce.meta());
        }
        ClassInfo ci = objects.classInModule(ctx.module.index, ce.classId());
        if (ci == null) {
            fe.linker.reportUnsupported(ce.meta().line(), "unresolved class #" + ce.classId());
            return new CppVal("babble::BabbleAny()", CppTypes.ANY);
        }
        int site = fe.recordSite(ctx, ce.meta());
        if (ci.hir.isEnum()) {
            if (!ci.evaluatedOnce && CppEnumEmitter.hasDynamicEnumInit(ci)) {
                ctx.emitLine(ci.enumInitFnName + "_reset();");
            }
            emitLazyStaticInitCall(ctx, ci.enumInitFnName, site);
            return new CppVal(
                    "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClassVal*>(&"
                            + ci.classValName
                            + ")))",
                    CppTypes.ANY_NON_NULL);
        }
        if (ci.perEval) {
            return emitPerEvalClassExpr(ctx, ci, ce.meta(), site);
        }
        emitLazyStaticInitCall(ctx, ci.staticInitFnName, site);
        if (ci.hir.isObject()) {
            CppType objT =
                    ci.instanceType(
                            org.babblelang.analysis.model.Capability.MUT_SHARED,
                            CppTypes.BorrowFlavor.NONE,
                            false);
            return new CppVal(
                    "babble::bcall<" + site + "u>([&]() { return " + ci.objectInitFnName + "(); })",
                    objT);
        }
        return new CppVal(
                "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClassVal*>(&"
                        + ci.classValName
                        + ")))",
                CppTypes.ANY_NON_NULL);
    }

    private CppVal emitPerEvalClassExpr(EmitCtx ctx, ClassInfo ci, ExprMeta meta, int site) {
        return CppPerEvalTypeEmitter.emitPerEvalClassExpr(fe, ctx, ci, meta, site);
    }

    CppVal emitInterfaceExpr(EmitCtx ctx, HirExpr.InterfaceExpr ie) {
        for (HirVar tv : ie.typeRefVars()) {
            fe.exprs.readVarOrCaptureValue(ctx, tv, ie.meta());
        }
        IfaceInfo ii = objects.ifaceInModule(ctx.module.index, ie.interfaceId());
        if (ii == null) {
            fe.linker.reportUnsupported(
                    ie.meta().line(), "unresolved interface #" + ie.interfaceId());
            return new CppVal("babble::BabbleAny()", CppTypes.ANY);
        }
        int site = fe.recordSite(ctx, ie.meta());
        if (ii.perEval) {
            return emitPerEvalInterfaceExpr(ctx, ii, ie.meta());
        }
        emitLazyStaticInitCall(ctx, ii.staticInitFnName, site);
        return new CppVal(
                "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClassVal*>(&"
                        + ii.classValName
                        + ")))",
                CppTypes.ANY_NON_NULL);
    }

    private CppVal emitPerEvalInterfaceExpr(EmitCtx ctx, IfaceInfo ii, ExprMeta meta) {
        return CppPerEvalTypeEmitter.emitPerEvalInterfaceExpr(fe, ctx, ii, meta);
    }

    private List<String> buildOuterCaptureArgs(EmitCtx ctx, ClassInfo ci, ExprMeta meta) {
        List<String> out = new ArrayList<>();
        for (CaptureFieldInfo cfi : ci.captures) {
            if (!cfi.isOuter()) continue;
            if (cfi.isCell()) {
                out.add(fe.closures.readCurrentCellHandleExpr(ctx, cfi.var(), cfi.storageType()));
            } else {
                CppVal v = fe.exprs.readVarOrCaptureValue(ctx, cfi.var(), meta);
                out.add(fe.exprs.coerce(ctx, v, cfi.storageType(), meta.line()).expr());
            }
        }
        return out;
    }

    private static void emitLazyStaticInitCall(EmitCtx ctx, String initFn, int site) {
        ctx.emitLine(
                "if (BABBLE_UNLIKELY("
                        + initFn
                        + "_state == 0)) babble::bcall<"
                        + site
                        + "u>([&]() { "
                        + initFn
                        + "(); });");
    }

    private String resolveCurrentEvalClsExpr(EmitCtx ctx, ClassInfo ci) {
        if (ctx.ownerClass == ci) {
            if (ctx.perEvalClassValExpr != null) {
                return ctx.perEvalClassValExpr;
            }
            if (ctx.function != null
                    && ctx.envExpr != null
                    && objects.isPerEvalStaticFn(ctx.function.modIdx(), ctx.function.fnId())) {
                return ctx.envExpr + "->_static_this";
            }
            if (ctx.thisExpr != null) {
                return ctx.thisExpr + "->_eval_cls";
            }
        }
        return "babble::BabbleAny()";
    }

    CppVal emitDirectNew(EmitCtx ctx, HirExpr.DirectNew dn) {
        ClassInfo ci = resolveClass(ctx, dn.classId(), dn.classTypeId(), dn.classJvmName(), null);
        if (ci == null || ci.ctors.isEmpty()) {
            if (dn.classRef() != null) {
                fe.emitStmt(ctx, dn.classRef());
            }
            fe.linker.reportUnsupported(
                    dn.meta().line(), "unresolved DirectNew " + dn.classJvmName());
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        String evalClsTmp = null;
        if (ci.perEval) {
            if (dn.classRef() != null) {
                CppVal cref = fe.exprs.evalCoerced(ctx, dn.classRef(), CppTypes.ANY);
                evalClsTmp = ctx.nextTemp("dn_cls");
                ctx.emitLine("babble::BabbleAny " + evalClsTmp + " = " + cref.expr() + ";");
            } else {
                evalClsTmp = resolveCurrentEvalClsExpr(ctx, ci);
            }
        } else if (dn.classRef() != null) {
            fe.emitStmt(ctx, dn.classRef());
        }
        int site = fe.recordSite(ctx, dn.meta());
        if (!ci.perEval && ci.hir.staticBlock() != null) {
            emitLazyStaticInitCall(ctx, ci.staticInitFnName, site);
        }
        int cIdx = Math.max(0, Math.min(dn.ctorIndex(), ci.ctors.size() - 1));
        CtorInfo ctor = ci.ctors.get(cIdx);
        CppCallAndCoreEmitter.BoundCall bound =
                fe.calls.bindArgsWithOptMask(
                        ctx,
                        ctor.params(),
                        ctor.paramTypes(),
                        ctor.hasOptMask(),
                        dn.args(),
                        dn.binding(),
                        dn.meta().line());
        List<String> callArgs = new ArrayList<>(bound.args());
        if (ci.perEval) {
            callArgs.add(evalClsTmp);
        } else {
            callArgs.addAll(buildOuterCaptureArgs(ctx, ci, dn.meta()));
        }
        if (ctor.hasOptMask()) {
            callArgs.add(bound.optMaskLiteral());
        }
        String rawCall = ctor.cppName() + "(" + String.join(", ", callArgs) + ")";
        if (ci.isPodRecord && CppPodRecordPlanner.isPodCtorNoexcept(fe.linker, ci, ctor)) {
            return new CppVal(rawCall, ctor.returnType());
        }
        return new CppVal(
                "babble::bcall<" + site + "u>([&]() { return " + rawCall + "; })",
                ctor.returnType());
    }

    CppVal emitRecordReuse(EmitCtx ctx, HirExpr.RecordReuse rr) {
        ClassInfo ci =
                resolveClass(ctx, rr.classId(), rr.classTypeId(), rr.classJvmName(), rr.target());
        if (ci == null || ci.ctors.isEmpty()) {
            fe.linker.reportUnsupported(rr.meta().line(), "unresolved RecordReuse");
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        CtorInfo ctor = ci.ctors.get(0);
        CppVal tgt = fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, rr.target()));
        List<String> evalArgs = new ArrayList<>(ctor.params().size());
        for (int i = 0; i < ctor.params().size(); i++) {
            CppType pt = ctor.paramTypes().get(i);
            CppVal av =
                    i < rr.args().size()
                            ? fe.exprs.evalCoerced(ctx, rr.args().get(i), pt)
                            : new CppVal(pt.defaultInitExpr(), pt);
            String tmp = ctx.nextTemp("rr_a");
            ctx.emitLine(pt.cppName() + " " + tmp + " = " + av.expr() + ";");
            evalArgs.add(tmp);
        }
        if (ci.isPodRecord) {
            if (ctor.hasOptMask()) evalArgs.add("0ULL");
            return new CppVal(
                    ctor.cppName() + "(" + String.join(", ", evalArgs) + ")", ctor.returnType());
        }
        CppVal coercedTgt = fe.exprs.coerce(ctx, tgt, ctor.returnType(), rr.meta().line());
        String resTmp = ctx.nextTemp("rr_out");
        ctx.emitLine(ctor.returnType().cppName() + " " + resTmp + " = " + coercedTgt.expr() + ";");
        ctx.emitLine("if (!" + resTmp + ".is_null() && " + resTmp + "->hdr.rc == 1u) {");
        ctx.indent++;
        ctx.emitLine("auto* _mut = const_cast<" + ci.structName + "*>(" + resTmp + ".get());");
        for (int i = 0; i < ctor.params().size() && i < ci.fields.size(); i++) {
            FieldInfo fi = ci.fields.get(i);
            ctx.emitLine("_mut->" + fi.cppName() + " = std::move(" + evalArgs.get(i) + ");");
        }
        ctx.indent--;
        ctx.emitLine("} else {");
        ctx.indent++;
        List<String> ctorArgs = new ArrayList<>(evalArgs);
        if (ci.perEval) {
            ctorArgs.add(
                    "(" + resTmp + ".is_null() ? babble::BabbleAny() : " + resTmp + "->_eval_cls)");
        }
        if (ctor.hasOptMask()) ctorArgs.add("0ULL");
        ctx.emitLine(resTmp + " = " + ctor.cppName() + "(" + String.join(", ", ctorArgs) + ");");
        ctx.indent--;
        ctx.emitLine("}");
        return new CppVal(resTmp, ctor.returnType());
    }

    CppVal emitDirectThisMethodCall(EmitCtx ctx, HirExpr.DirectThisMethodCall mc) {
        ClassInfo ci =
                resolveClass(
                        ctx,
                        mc.classId(),
                        mc.classTypeId(),
                        mc.externalClassJvmName(),
                        mc.receiver());
        FunctionEntry target = null;
        if (ci != null) {
            if (mc.targetFunctionId() >= 0 && ci.mod.functions.containsKey(mc.targetFunctionId())) {
                target = ci.mod.functions.get(mc.targetFunctionId());
            } else {
                target =
                        objects.findClassOrDefaultMethod(
                                ci, mc.memberName(), mc.overloadAltIndex(), mc.externalSignature());
            }
        } else if (mc.targetFunctionId() >= 0) {
            target = ctx.module.functions.get(mc.targetFunctionId());
        }
        if (ci == null || target == null) {
            CppVal sel =
                    emitDynamicSelect(
                            ctx,
                            new HirExpr.DynamicSelect(
                                    mc.receiver(),
                                    mc.receiverText(),
                                    mc.memberName(),
                                    false,
                                    mc.meta()));
            List<CppVal> aVals =
                    mc.args().stream()
                            .map(a ->
                                    fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, a.value())))
                            .toList();
            String selAny = fe.exprs.boxToAnyExpr(ctx, sel, mc.meta().line());
            return fe.calls.emitInvokeAnyValues(ctx, selAny, aVals, mc.binding(), mc.meta());
        }

        CppVal recv = fe.exprs.eval(ctx, mc.receiver());
        int site = fe.recordSite(ctx, mc.meta());
        String selfArg;
        if (target.hir().ownerClassId() < 0) {
            String anyRecv = fe.exprs.boxToAnyExpr(ctx, recv, mc.meta().line());
            String rTmp = ctx.nextTemp("dm_r");
            ctx.emitLine("babble::BabbleAny " + rTmp + " = " + anyRecv + ";");
            ctx.emitLine(
                    "if ("
                            + rTmp
                            + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                            + site
                            + "u);");
            selfArg = "&" + rTmp + "->hdr";
        } else if (ci.isPodRecord) {
            CppType.PodRecord podT = ci.podType();
            CppVal coerced = fe.exprs.coerce(ctx, recv, podT, mc.meta().line());
            selfArg =
                    (podT.passByConstRef() && isDirectPodLvalue(ctx, mc.receiver(), coerced))
                            ? coerced.expr()
                            : fe.exprs.materializeForSeq(ctx, coerced).expr();
        } else {
            boolean mutRecv = target.hir().receiverCapability().isMut();
            selfArg = extractTypedStructPtr(ctx, recv, ci, mutRecv, site);
            if (!ci.methodTdzOrdinals.isEmpty()) {
                int mIdx = ci.shape.memberIndex(mc.memberName());
                Integer ord = mIdx >= 0 ? ci.methodTdzOrdinals.get(mIdx) : null;
                if (ord != null) {
                    ctx.emitLine(
                            "if ("
                                    + selfArg
                                    + "->_mdef < "
                                    + ord
                                    + ") babble::bb_throw_msg("
                                    + CppNameMangler.formatCStringLiteral(
                                            "Member used before definition: " + mc.memberName())
                                    + ", "
                                    + site
                                    + "u);");
                }
            }
        }

        List<HirExpr> rawArgs = mc.args().stream().map(HirCallArg::value).toList();
        CppCallAndCoreEmitter.BoundCall bound =
                fe.calls.bindArgsWithRestAndOptMask(
                        ctx,
                        target.hir().params(),
                        target.paramTypes(),
                        target.hir().effectiveRestIndex(),
                        target.hir().packRestIndex() >= 0,
                        target.hasOptMask(),
                        rawArgs,
                        mc.binding(),
                        mc.meta().line());
        return fe.calls.emitMethodOrFnCallWithPrefix(
                ctx, target, List.of(selfArg), bound, mc.meta());
    }

    CppVal emitDirectStaticMethodCall(EmitCtx ctx, HirExpr.DirectStaticMethodCall sc) {
        FunctionEntry target = null;
        if (sc.targetFunctionId() >= 0 && ctx.module.functions.containsKey(sc.targetFunctionId())) {
            target = ctx.module.functions.get(sc.targetFunctionId());
        } else if (sc.externalTarget() != null) {
            target = fe.linker.resolveExternalStaticOrTopFunction(ctx.module, sc.externalTarget());
        }
        if (target != null
                && !CppHirPredicates.canSynthesizeStackEnv(
                        ctx, objects, target, sc.receiver() != null ? "_" : null)) {
            HirExpr sel =
                    new HirExpr.DynamicSelect(
                            sc.receiver(),
                            null,
                            sc.memberName(),
                            false,
                            ExprMeta.of(sc.meta().line(), PrimitiveKind.NONE));
            HirExpr dynCallee =
                    sc.overloadAltIndex() >= 0
                            ? new HirExpr.OverloadSelect(
                                    sel,
                                    sc.overloadAltIndex(),
                                    "",
                                    true,
                                    ExprMeta.of(sc.meta().line(), PrimitiveKind.NONE))
                            : sel;
            List<HirCallArg> callArgs =
                    sc.args().stream().map(a -> new HirCallArg(null, a, false)).toList();
            return fe.calls.emitDynamicCall(
                    ctx,
                    new HirExpr.DynamicCall(
                            dynCallee, callArgs, sc.binding(), null, null, sc.meta()));
        }
        String explicitStaticThis = null;
        if (target != null && objects.isPerEvalStaticFn(target.modIdx(), target.fnId())) {
            if (sc.receiver() != null) {
                CppVal rv = fe.exprs.evalCoerced(ctx, sc.receiver(), CppTypes.ANY);
                String rTmp = ctx.nextTemp("st_this");
                ctx.emitLine("babble::BabbleAny " + rTmp + " = " + rv.expr() + ";");
                explicitStaticThis = rTmp;
            }
        } else if (sc.receiver() != null) {
            fe.emitStmt(ctx, sc.receiver());
        }
        if (target == null) {
            fe.linker.reportUnsupported(
                    sc.meta().line(), "unresolved static method " + sc.memberName());
            return new CppVal("babble::Unit{}", CppTypes.UNIT);
        }
        emitStaticMethodTdzCheck(ctx, target, sc.memberName(), explicitStaticThis, sc.meta());
        CppCallAndCoreEmitter.BoundCall bound =
                fe.calls.bindArgsWithRestAndOptMask(
                        ctx,
                        target.hir().params(),
                        target.paramTypes(),
                        target.hir().effectiveRestIndex(),
                        target.hir().packRestIndex() >= 0,
                        target.hasOptMask(),
                        sc.args(),
                        sc.binding(),
                        sc.meta().line());
        return fe.calls.emitFunctionInvocation(ctx, target, bound, sc.meta(), explicitStaticThis);
    }

    CppVal emitInterfaceCall(EmitCtx ctx, HirExpr.InterfaceCall ic) {
        return superCalls.emitInterfaceCall(ctx, ic);
    }

    CppVal emitSuperCall(EmitCtx ctx, HirExpr.SuperCall sc) {
        return superCalls.emitSuperCall(ctx, sc);
    }

    CppVal emitSafeCall(EmitCtx ctx, HirExpr.SafeCall sc) {
        CppType resT = CppTypes.makeNullable(CppTypes.fromMeta(sc.meta(), objects), objects);
        String outVar = ctx.nextTemp("sc_out");
        ctx.emitLine(resT.cppName() + " " + outVar + " = " + resT.defaultInitExpr() + ";");
        CppVal recv = fe.exprs.eval(ctx, sc.receiver());
        String rTmp = ctx.nextTemp("sc_r");
        String recvInit =
                (recv.type() instanceof CppType.HeapRef hr
                                && (hr.isUniquePtr() || hr.isLoanPtr())
                                && !recv.moved()
                                && !recv.expr().endsWith(")"))
                        ? "std::move(" + recv.expr() + ")"
                        : recv.expr();
        ctx.emitLine(recv.type().cppName() + " " + rTmp + " = " + recvInit + ";");
        CppVal savedRecv = new CppVal(rTmp, recv.type());
        ctx.emitLine("if (!(" + fe.exprs.emitIsNullExpr(savedRecv) + ")) {");
        ctx.indent++;
        String rAny = fe.exprs.boxToAnyExpr(ctx, savedRecv, sc.meta().line());
        int site = fe.recordSite(ctx, sc.meta());
        String memTmp = ctx.nextTemp("sc_m");
        ctx.emitLine("babble::BabbleAny _sc_ro = " + rAny + ";");
        ctx.emitLine(
                "babble::BabbleAny "
                        + memTmp
                        + " = babble::bb_dynamic_get_member(&_sc_ro->hdr, "
                        + CppNameMangler.formatCStringLiteral(sc.memberName())
                        + ", false, "
                        + site
                        + "u);");
        List<CppVal> aVals =
                sc.args().stream()
                        .map(a -> fe.exprs.materializeForSeq(ctx, fe.exprs.eval(ctx, a.value())))
                        .toList();
        CppVal invoked = fe.calls.emitInvokeAnyValues(ctx, memTmp, aVals, sc.binding(), sc.meta());
        CppVal coerced = fe.exprs.coerce(ctx, invoked, resT, sc.meta().line());
        ctx.emitLine(outVar + " = " + coerced.expr() + ";");
        ctx.indent--;
        ctx.emitLine("}");
        return CppFunctionEmitter.rvalueTemp(outVar, resT);
    }

    private void emitStaticMethodTdzCheck(
            EmitCtx ctx,
            FunctionEntry target,
            String memberName,
            String explicitStaticThis,
            ExprMeta meta) {
        if (memberName == null) return;
        int site = fe.recordSite(ctx, meta);
        ClassInfo stCi = objects.staticOwnerClassForFn(target.modIdx(), target.fnId());
        if (stCi != null && stCi.staticFieldGlobals.containsKey(memberName)) {
            String g = stCi.staticFieldGlobals.get(memberName);
            if (!stCi.perEval) {
                String initFn = stCi.hir.isEnum() ? stCi.enumInitFnName : stCi.staticInitFnName;
                emitLazyStaticInitCall(ctx, initFn, site);
                ctx.emitLine(
                        "if (!"
                                + g
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(
                                        "Member used before definition: " + memberName)
                                + ", "
                                + site
                                + "u);");
            } else {
                String evExpr =
                        explicitStaticThis != null ? explicitStaticThis : ctx.perEvalClassValExpr;
                if (evExpr != null) {
                    ctx.emitLine(
                            "if (!"
                                    + evExpr
                                    + ".is_null() && !reinterpret_cast<const "
                                    + stCi.evalStructName
                                    + "*>(&"
                                    + evExpr
                                    + "->hdr)->"
                                    + g
                                    + "_def) babble::bb_throw_msg("
                                    + CppNameMangler.formatCStringLiteral(
                                            "Member used before definition: " + memberName)
                                    + ", "
                                    + site
                                    + "u);");
                }
            }
            return;
        }
        IfaceInfo stIi = objects.staticOwnerIfaceForFn(target.modIdx(), target.fnId());
        if (stIi != null && stIi.staticFieldGlobals.containsKey(memberName)) {
            String g = stIi.staticFieldGlobals.get(memberName);
            if (!stIi.perEval) {
                emitLazyStaticInitCall(ctx, stIi.staticInitFnName, site);
                ctx.emitLine(
                        "if (!"
                                + g
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(
                                        "Member used before definition: " + memberName)
                                + ", "
                                + site
                                + "u);");
            } else {
                String evExpr =
                        explicitStaticThis != null ? explicitStaticThis : ctx.perEvalClassValExpr;
                if (evExpr != null) {
                    ctx.emitLine(
                            "if (!"
                                    + evExpr
                                    + ".is_null() && !reinterpret_cast<const "
                                    + stIi.evalStructName
                                    + "*>(&"
                                    + evExpr
                                    + "->hdr)->"
                                    + g
                                    + "_def) babble::bb_throw_msg("
                                    + CppNameMangler.formatCStringLiteral(
                                            "Member used before definition: " + memberName)
                                    + ", "
                                    + site
                                    + "u);");
                }
            }
        }
    }

    CppVal emitArrayCreate(EmitCtx ctx, HirExpr.ArrayCreate ac) {
        return arrays.emitArrayCreate(ctx, ac);
    }

    CppVal buildArrayFromIterableAnyExpr(
            EmitCtx ctx, String iterableAnyExpr, CppType targetArrT, int site, int line) {
        return arrays.buildArrayFromIterableAnyExpr(ctx, iterableAnyExpr, targetArrT, site, line);
    }

    CppVal emitArrayOp(EmitCtx ctx, HirExpr.ArrayOp ao) {
        return arrays.emitArrayOp(ctx, ao);
    }

    private boolean isDirectPodLvalue(EmitCtx ctx, HirExpr recvExpr, CppVal coerced) {
        if (fe.exprs.isPinnedArgExpr(coerced)) {
            return true;
        }
        HirExpr cur = recvExpr;
        while (cur instanceof HirExpr.Narrow n) cur = n.operand();
        if (cur instanceof HirExpr.ThisFieldGet fg && ctx.function != null) {
            ClassInfo oci =
                    resolveClass(ctx, fg.classId(), null, fg.externalClassJvmName(), fg.receiver());
            FieldInfo fi =
                    oci != null
                            ? (fg.memberIndex() >= 0
                                    ? oci.fieldByMemberIdx.get(fg.memberIndex())
                                    : oci.fieldByName.get(fg.memberName()))
                            : null;
            if (oci != null && fi != null && !fi.mutable()) {
                HirExpr inner = fg.receiver();
                while (inner instanceof HirExpr.Narrow n) inner = n.operand();
                if (inner instanceof HirExpr.ThisRef) {
                    return true;
                }
                if (inner instanceof HirExpr.VarRead vr && vr.var() != null) {
                    var slot = ctx.locals.get(vr.var().id());
                    return slot != null && slot.immutable();
                }
            }
        }
        return false;
    }
}
