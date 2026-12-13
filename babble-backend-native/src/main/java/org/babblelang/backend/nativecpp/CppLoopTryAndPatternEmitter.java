package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LoopCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;

/**
 * Lowers {@code range}s, general {@code for} loops, sequential {@code parallel (...)}, {@code
 * try}/{@code catch}/{@code finally}, and destructuring/membership/enum {@code match} patterns
 * ({@code BIP050-I1}, {@code BIP050-I2}).
 */
final class CppLoopTryAndPatternEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;
    private final CppCollectionAndMatchEmitter collections;

    CppLoopTryAndPatternEmitter(
            CppFunctionEmitter fe,
            CppObjectModel objects,
            CppCollectionAndMatchEmitter collections) {
        this.fe = fe;
        this.objects = objects;
        this.collections = collections;
    }

    CppVal emitRange(EmitCtx ctx, HirExpr.Range r) {
        int site = fe.recordSite(ctx, r.meta());
        CppType rngT =
                CppType.HeapRef.coreObj(
                        21,
                        "babble::BabbleRange",
                        Capability.CONST_SHARED,
                        BorrowFlavor.NONE,
                        false,
                        true,
                        true);
        if (r.isEnum()) {
            ClassInfo ci = objects.classByTypeId(r.enumTypeId());
            if (ci != null) {
                ctx.emitLine(ci.enumInitFnName + "();");
                CppType enumT = ci.instanceType(Capability.CONST_SHARED, BorrowFlavor.NONE, true);
                CppVal s = fe.exprs.evalCoerced(ctx, r.start(), enumT);
                CppVal e = fe.exprs.evalCoerced(ctx, r.end(), enumT);
                String ts = ctx.nextTemp("er_s");
                String te = ctx.nextTemp("er_e");
                ctx.emitLine(enumT.cppName() + " " + ts + " = " + s.expr() + ";");
                ctx.emitLine(enumT.cppName() + " " + te + " = " + e.expr() + ";");
                ctx.emitLine(
                        "if ("
                                + ts
                                + ".is_null() || "
                                + te
                                + ".is_null()) babble::bb_throw_msg(\"Range bounds cannot be null\", "
                                + site
                                + "u);");
                return new CppVal(
                        "babble::BabbleRange::create_enum("
                                + ts
                                + "->enum_ordinal, "
                                + te
                                + "->enum_ordinal, "
                                + (r.inclusive() ? "true" : "false")
                                + ", 1, "
                                + ci.enumValuesListName
                                + "->elems.data(), "
                                + ci.enumValuesListName
                                + "->size())",
                        rngT);
            }
        }
        if (r.stringElement()) {
            CppVal s = fe.exprs.evalCoerced(ctx, r.start(), CppTypes.STR_NULLABLE);
            CppVal e = fe.exprs.evalCoerced(ctx, r.end(), CppTypes.STR_NULLABLE);
            return new CppVal(
                    "babble::BabbleRange::create_string("
                            + s.expr()
                            + ", "
                            + e.expr()
                            + ", "
                            + (r.inclusive() ? "true" : "false")
                            + ", "
                            + site
                            + "u)",
                    rngT);
        }
        if (r.elemKind() == PrimitiveKind.DOUBLE || r.elemKind() == PrimitiveKind.FLOAT) {
            CppType dT = new CppType.Scalar(PrimitiveKind.DOUBLE);
            CppVal s = fe.exprs.evalCoerced(ctx, r.start(), dT);
            CppVal e = fe.exprs.evalCoerced(ctx, r.end(), dT);
            return new CppVal(
                    "babble::BabbleRange::create_double("
                            + s.expr()
                            + ", "
                            + e.expr()
                            + ", "
                            + (r.inclusive() ? "true" : "false")
                            + ", "
                            + site
                            + "u)",
                    rngT);
        }
        if (r.elemKind() == PrimitiveKind.CHAR) {
            CppType cT = new CppType.Scalar(PrimitiveKind.CHAR);
            CppVal s = fe.exprs.evalCoerced(ctx, r.start(), cT);
            CppVal e = fe.exprs.evalCoerced(ctx, r.end(), cT);
            return new CppVal(
                    "babble::BabbleRange::create_int(babble::RangeKind::kChar, static_cast<int64_t>("
                            + s.expr()
                            + "), static_cast<int64_t>("
                            + e.expr()
                            + "), "
                            + (r.inclusive() ? "true" : "false")
                            + ")",
                    rngT);
        }
        boolean isLong = r.elemKind() == PrimitiveKind.LONG;
        CppType iT = new CppType.Scalar(isLong ? PrimitiveKind.LONG : PrimitiveKind.INT);
        CppVal s = fe.exprs.evalCoerced(ctx, r.start(), iT);
        CppVal e = fe.exprs.evalCoerced(ctx, r.end(), iT);
        String rk = isLong ? "babble::RangeKind::kLong" : "babble::RangeKind::kInt";
        return new CppVal(
                "babble::BabbleRange::create_int("
                        + rk
                        + ", static_cast<int64_t>("
                        + s.expr()
                        + "), static_cast<int64_t>("
                        + e.expr()
                        + "), "
                        + (r.inclusive() ? "true" : "false")
                        + ")",
                rngT);
    }

    CppVal emitTupleMethod(
            EmitCtx ctx,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            CppType outT,
            int site,
            int line) {
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        String tp =
                collections.evalCheckedCorePtr(
                        ctx, receiver, "babble::BabbleTuple", false, site, line);
        if (name.startsWith("_") && name.length() > 1) {
            try {
                int idx = Integer.parseInt(name.substring(1));
                return fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                "babble::bb_tuple_get(" + tp + ", " + idx + ", " + site + "u)",
                                CppTypes.ANY),
                        outT,
                        line);
            } catch (NumberFormatException ignored) {
                // Fall through
            }
        }
        return switch (name) {
            case "size" -> new CppVal("(" + tp + "->len)", intT);
            case "isEmpty" -> new CppVal("(" + tp + "->len == 0)", boolT);
            case "get" -> {
                CppVal idx = fe.exprs.evalCoerced(ctx, args.get(0), intT);
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal(
                                "babble::bb_tuple_get("
                                        + tp
                                        + ", "
                                        + idx.expr()
                                        + ", "
                                        + site
                                        + "u)",
                                CppTypes.ANY),
                        outT,
                        line);
            }
            case "iterator" ->
                    collections.emitIteratorOrIterableMethod(
                            ctx, "iterator", receiver, outT, site, line);
            default -> {
                fe.linker.reportUnsupported(line, "tuple." + name);
                yield new CppVal(outT.defaultInitExpr(), outT);
            }
        };
    }

    CppVal emitRangeMethod(
            EmitCtx ctx,
            String name,
            HirExpr receiver,
            List<HirExpr> args,
            CppType outT,
            int site,
            int line) {
        CppType intT = new CppType.Scalar(PrimitiveKind.INT);
        CppType longT = new CppType.Scalar(PrimitiveKind.LONG);
        CppType boolT = new CppType.Scalar(PrimitiveKind.BOOL);
        CppType rngT =
                CppType.HeapRef.coreObj(
                        21,
                        "babble::BabbleRange",
                        Capability.CONST_SHARED,
                        BorrowFlavor.NONE,
                        false,
                        true,
                        true);
        String rp =
                collections.evalCheckedCorePtr(
                        ctx, receiver, "babble::BabbleRange", false, site, line);
        return switch (name) {
            case "isEmpty" -> new CppVal(rp + "->is_empty(" + site + "u)", boolT);
            case "inclusive", "isInclusive" -> new CppVal("(" + rp + "->inclusive)", boolT);
            case "size", "count" -> {
                if (outT instanceof CppType.Scalar sc && sc.kind() == PrimitiveKind.LONG) {
                    yield new CppVal(rp + "->discrete_count()", longT);
                }
                yield new CppVal("static_cast<int32_t>(" + rp + "->discrete_count())", intT);
            }
            case "step" -> {
                if (args.isEmpty()) {
                    yield fe.exprs.coerce(
                            ctx, new CppVal("(" + rp + "->i_step)", longT), outT, line);
                }
                CppVal k = fe.exprs.evalCoerced(ctx, args.get(0), longT);
                yield new CppVal(rp + "->with_step(" + k.expr() + ", " + site + "u)", rngT);
            }
            case "reversed" -> new CppVal(rp + "->reversed()", rngT);
            case "start" -> {
                if (outT instanceof CppType.Str) yield new CppVal("(" + rp + "->s_start)", outT);
                if (outT instanceof CppType.Scalar sc
                        && (sc.kind() == PrimitiveKind.DOUBLE
                                || sc.kind() == PrimitiveKind.FLOAT)) {
                    yield fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    "(" + rp + "->d_start)",
                                    new CppType.Scalar(PrimitiveKind.DOUBLE)),
                            outT,
                            line);
                }
                if (outT instanceof CppType.Scalar) {
                    yield fe.exprs.coerce(
                            ctx, new CppVal("(" + rp + "->i_start)", longT), outT, line);
                }
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal("(" + rp + "->enum_values[" + rp + "->i_start])", CppTypes.ANY),
                        outT,
                        line);
            }
            case "end" -> {
                if (outT instanceof CppType.Str) yield new CppVal("(" + rp + "->s_end)", outT);
                if (outT instanceof CppType.Scalar sc
                        && (sc.kind() == PrimitiveKind.DOUBLE
                                || sc.kind() == PrimitiveKind.FLOAT)) {
                    yield fe.exprs.coerce(
                            ctx,
                            new CppVal(
                                    "(" + rp + "->d_end)",
                                    new CppType.Scalar(PrimitiveKind.DOUBLE)),
                            outT,
                            line);
                }
                if (outT instanceof CppType.Scalar) {
                    yield fe.exprs.coerce(
                            ctx, new CppVal("(" + rp + "->i_end)", longT), outT, line);
                }
                yield fe.exprs.coerce(
                        ctx,
                        new CppVal("(" + rp + "->enum_values[" + rp + "->i_end])", CppTypes.ANY),
                        outT,
                        line);
            }
            case "contains" -> {
                String elemAny = fe.exprs.boxToAnyExpr(ctx, fe.exprs.eval(ctx, args.get(0)), line);
                String rngAny =
                        "babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>("
                                + rp
                                + ")))";
                yield new CppVal(
                        "babble::bb_any_in_container("
                                + elemAny
                                + ", "
                                + rngAny
                                + ", "
                                + site
                                + "u)",
                        boolT);
            }
            case "iterator" ->
                    collections.emitIteratorOrIterableMethod(
                            ctx, "iterator", receiver, outT, site, line);
            default -> {
                fe.linker.reportUnsupported(line, "range." + name);
                yield new CppVal(outT.defaultInitExpr(), outT);
            }
        };
    }

    void emitGeneralForLoop(EmitCtx ctx, HirExpr.For f, String targetVar, CppType targetType) {
        if (targetVar != null) {
            ctx.emitLine(targetVar + " = " + targetType.defaultInitExpr() + ";");
        }
        int site = fe.recordSite(ctx, f.meta());
        String brkLbl = ctx.nextTemp("f_brk");
        String cntLbl = ctx.nextTemp("f_cnt");
        ctx.emitLine("{");
        ctx.indent++;

        CppVal iterVal = fe.exprs.eval(ctx, f.iterable());

        if (iterVal.type() instanceof CppType.HeapRef hr
                && (hr.arrayElemKind().isPrimitive() || hr.podArrayElem() != null)) {
            String rawPtr;
            if (hr.isRawPointer()) {
                rawPtr = iterVal.expr();
            } else if (!iterVal.moved() && !iterVal.expr().endsWith(")")) {
                rawPtr = "(" + iterVal.expr() + ").get()";
            } else {
                String hold = ctx.nextTemp("fah");
                ctx.emitLine(hr.cppName() + " " + hold + " = " + iterVal.expr() + ";");
                rawPtr = hold + ".get()";
            }
            String aPtr = ctx.nextTemp("fa");
            ctx.emitLine("const " + hr.structName() + "* " + aPtr + " = " + rawPtr + ";");
            ctx.emitLine(
                    "if (!" + aPtr + ") babble::bb_throw_msg(\"Null iterable\", " + site + "u);");
            CppType elemT =
                    hr.arrayElemKind().isPrimitive()
                            ? new CppType.Scalar(hr.arrayElemKind())
                            : hr.podArrayElem();
            String idxV = ctx.nextTemp("fi");
            ctx.emitLine(
                    "for (int32_t "
                            + idxV
                            + " = 0; "
                            + idxV
                            + " < "
                            + aPtr
                            + "->len; ++"
                            + idxV
                            + ") {");
            ctx.indent++;
            bindForLoopElem(
                    ctx,
                    f.loopVar(),
                    new CppVal(aPtr + "->data[" + idxV + "]", elemT),
                    f.meta().line());
            emitForBodyWithLabels(ctx, f.body(), brkLbl, cntLbl, targetVar, targetType);
            ctx.indent--;
            ctx.emitLine("}");
            ctx.emitLine(brkLbl + ": ;");
            ctx.indent--;
            ctx.emitLine("}");
            return;
        }

        boolean allowIterable =
                f.target() == null
                        || (f.target().kind() != LoweringTargets.ForKind.BABBLE_ITERATOR
                                && f.target().kind() != LoweringTargets.ForKind.JAVA_ITERATOR);
        String itAny = ctx.nextTemp("fit");
        String initAny = fe.exprs.boxToAnyExpr(ctx, iterVal, f.meta().line());
        ctx.emitLine(
                "babble::BabbleAny "
                        + itAny
                        + " = babble::bcall<"
                        + site
                        + "u>([&]() { return babble::bb_iter_open("
                        + initAny
                        + ", "
                        + (allowIterable ? "true" : "false")
                        + ", "
                        + site
                        + "u); });");
        ctx.emitLine(
                "while (babble::bcall<"
                        + site
                        + "u>([&]() { return babble::bb_iter_has_next("
                        + itAny
                        + ", "
                        + site
                        + "u); })) {");
        ctx.indent++;
        String elemV = ctx.nextTemp("felem");
        ctx.emitLine(
                "babble::BabbleAny "
                        + elemV
                        + " = babble::bcall<"
                        + site
                        + "u>([&]() { return babble::bb_iter_next("
                        + itAny
                        + ", "
                        + site
                        + "u); });");
        bindForLoopElem(ctx, f.loopVar(), new CppVal(elemV, CppTypes.ANY), f.meta().line());
        emitForBodyWithLabels(ctx, f.body(), brkLbl, cntLbl, targetVar, targetType);
        ctx.indent--;
        ctx.emitLine("}");
        ctx.emitLine(brkLbl + ": ;");
        ctx.indent--;
        ctx.emitLine("}");
    }

    private void bindForLoopElem(EmitCtx ctx, HirVar loopVar, CppVal rawElem, int line) {
        if (loopVar == null) return;
        CppType hint =
                rawElem.type() instanceof CppType.AnyRef
                        ? objects.resolveVarPayloadType(ctx.module, loopVar)
                        : rawElem.type();
        LocalSlot slot = fe.ensureLocal(ctx, loopVar, hint, true);
        fe.exprs.writeLocalSlot(ctx, slot, rawElem, line);
    }

    private void emitForBodyWithLabels(
            EmitCtx ctx,
            List<HirExpr> body,
            String brkLbl,
            String cntLbl,
            String targetVar,
            CppType targetType) {
        ctx.loops.push(new LoopCtx(brkLbl, cntLbl, targetVar, targetType));
        try {
            ctx.emitLine("{");
            ctx.indent++;
            for (HirExpr s : body) {
                fe.emitStmt(ctx, s);
            }
            ctx.indent--;
            ctx.emitLine("}");
        } finally {
            ctx.loops.pop();
        }
        ctx.emitLine(cntLbl + ": ;");
    }

    void emitParallel(EmitCtx ctx, HirExpr.Parallel p, String targetVar, CppType targetType) {
        ctx.emitLine("{");
        ctx.indent++;
        for (HirExpr.ParallelBranch br : p.branches()) {
            if (br.target() != null) {
                CppType hint =
                        br.value() != null ? CppTypes.fromMeta(br.value().meta(), objects) : null;
                LocalSlot slot = fe.ensureLocal(ctx, br.target(), hint, true);
                CppVal val = fe.exprs.eval(ctx, br.value());
                fe.exprs.writeLocalSlot(ctx, slot, val, p.meta().line());
            } else {
                fe.emitStmt(ctx, br.value());
            }
        }
        if (p.hasJoin() && !p.joinBody().isEmpty()) {
            fe.emitStmtListInto(ctx, p.joinBody(), targetVar, targetType);
        } else if (targetVar != null) {
            ctx.emitLine(targetVar + " = " + targetType.defaultInitExpr() + ";");
        }
        ctx.indent--;
        ctx.emitLine("}");
    }

    void emitTry(EmitCtx ctx, HirExpr.Try t, String targetVar, CppType targetType) {
        boolean hasFinally = t.hasFinally() && !t.finallyBody().isEmpty();
        ctx.emitLine("{");
        ctx.indent++;
        String finFnName = null;
        if (hasFinally) {
            finFnName = ctx.nextTemp("fin_fn");
            ctx.emitLine("auto " + finFnName + " = [&]() {");
            ctx.indent++;
            for (HirExpr fs : t.finallyBody()) {
                fe.emitStmt(ctx, fs);
            }
            ctx.indent--;
            ctx.emitLine("};");
            if (t.finallyNothrow()) {
                String guardName = ctx.nextTemp("fin_guard");
                ctx.emitLine("auto " + guardName + " = babble::make_finally(" + finFnName + ");");
            }
        }

        if (hasFinally && !t.finallyNothrow()) {
            ctx.emitLine("try {");
            ctx.indent++;
            String guardName = ctx.nextTemp("fin_tguard");
            ctx.emitLine(
                    "auto " + guardName + " = babble::make_throwing_finally(" + finFnName + ");");
            emitTryAndCatches(ctx, t, targetVar, targetType);
            ctx.indent--;
            String primVar = ctx.nextTemp("prim_ex");
            String secVar = ctx.nextTemp("sec_ex");
            ctx.emitLine("} catch (babble::BabbleThrown& " + primVar + ") {");
            ctx.indent++;
            ctx.emitLine("try {");
            ctx.indent++;
            ctx.emitLine(finFnName + "();");
            ctx.indent--;
            ctx.emitLine("} catch (babble::BabbleThrown& " + secVar + ") {");
            ctx.indent++;
            ctx.emitLine(primVar + ".exc.add_suppressed(" + secVar + ".exc);");
            ctx.indent--;
            ctx.emitLine("}");
            ctx.emitLine("throw;");
            ctx.indent--;
            ctx.emitLine("}");
        } else {
            emitTryAndCatches(ctx, t, targetVar, targetType);
        }
        ctx.indent--;
        ctx.emitLine("}");
    }

    private void emitTryAndCatches(
            EmitCtx ctx, HirExpr.Try t, String targetVar, CppType targetType) {
        if (t.catches().isEmpty()) {
            fe.emitStmtListInto(ctx, t.tryBody(), targetVar, targetType);
            return;
        }
        ctx.emitLine("try {");
        ctx.indent++;
        fe.emitStmtListInto(ctx, t.tryBody(), targetVar, targetType);
        ctx.indent--;
        String caughtVar = ctx.nextTemp("caught");
        ctx.emitLine("} catch (babble::BabbleThrown& " + caughtVar + ") {");
        ctx.indent++;
        boolean handledAll = false;
        for (int i = 0; i < t.catches().size(); i++) {
            HirExpr.HirCatch hc = t.catches().get(i);
            String cond = buildCatchCondition(ctx, hc, caughtVar);
            if ("true".equals(cond)) {
                if (i > 0) {
                    ctx.emitLine("else {");
                    ctx.indent++;
                }
                bindCatchVar(ctx, hc, caughtVar);
                fe.emitStmtListInto(ctx, hc.body(), targetVar, targetType);
                if (i > 0) {
                    ctx.indent--;
                    ctx.emitLine("}");
                }
                handledAll = true;
                break;
            } else {
                ctx.emitLine((i == 0 ? "if (" : "else if (") + cond + ") {");
                ctx.indent++;
                bindCatchVar(ctx, hc, caughtVar);
                fe.emitStmtListInto(ctx, hc.body(), targetVar, targetType);
                ctx.indent--;
                ctx.emitLine("}");
            }
        }
        if (!handledAll) {
            if (ctx.function != null && ctx.function.nothrow()) {
                ctx.emitLine("else { std::abort(); }");
            } else {
                ctx.emitLine("else { throw; }");
            }
        }
        ctx.indent--;
        ctx.emitLine("}");
    }

    private String buildCatchCondition(EmitCtx ctx, HirExpr.HirCatch hc, String caughtVar) {
        LoweringTargets.CatchTarget ct = hc.target();
        if (ct == null) {
            return "true";
        }
        if (ct.catchesJavaThrowable() || (ct.catchesNonErrorAny() && ct.catchesBabble())) {
            return "true";
        }
        List<String> alts = new ArrayList<>();
        if (ct.catchesBabble() && !ct.skipsThrownException()) {
            alts.add("(" + caughtVar + ".nominal.is_null())");
        }
        if (ct.babbleTargets() != null && !ct.babbleTargets().isEmpty()) {
            for (LoweringTargets.IsTarget bt : ct.babbleTargets()) {
                alts.add(
                        fe.exprs.emitSingleIsTargetTestExpr(
                                new CppVal(caughtVar + ".nominal", CppTypes.ANY), bt));
            }
        } else if (ct.typeDescriptor() != null && !ct.catchesBabble()) {
            alts.add(
                    fe.exprs.emitDescriptorTestExpr(
                            ctx,
                            new CppVal(caughtVar + ".nominal", CppTypes.ANY),
                            null,
                            null,
                            List.of(),
                            ct.typeDescriptor(),
                            hc.line()));
        }
        if (ct.jvmCatchTypes() != null) {
            for (String jt : ct.jvmCatchTypes()) {
                if (jt == null) continue;
                if (jt.equals("java/lang/ArithmeticException")) {
                    alts.add(
                            "("
                                    + caughtVar
                                    + ".exc.get() && "
                                    + caughtVar
                                    + ".exc.get()->is_java_arith)");
                } else if (jt.equals("java/lang/Throwable")
                        || jt.equals("java/lang/Exception")
                        || jt.equals("java/lang/RuntimeException")) {
                    return "true";
                }
            }
        }
        return alts.isEmpty() ? "true" : String.join(" || ", alts);
    }

    private void bindCatchVar(EmitCtx ctx, HirExpr.HirCatch hc, String caughtVar) {
        if (hc.var() == null) {
            return;
        }
        LoweringTargets.CatchTarget ct = hc.target();
        CppType hint = CppTypes.EXC;
        boolean bindThrownObj = false;
        if (ct != null && ct.typeDescriptor() != null) {
            CppType parsed =
                    CppTypes.fromDescriptorAndChecked(
                            ct.typeDescriptor(),
                            null,
                            false,
                            objects,
                            hc.var().capability(),
                            BorrowFlavor.NONE);
            if (!(parsed instanceof CppType.Exc)) {
                hint = parsed;
                bindThrownObj = true;
            }
        }
        LocalSlot slot = fe.ensureLocal(ctx, hc.var(), hint, true);
        if (bindThrownObj) {
            String valExpr =
                    "("
                            + caughtVar
                            + ".nominal.is_null() ? "
                            + caughtVar
                            + ".exc.to_any() : "
                            + caughtVar
                            + ".nominal)";
            fe.exprs.writeLocalSlot(ctx, slot, new CppVal(valExpr, CppTypes.ANY), hc.line());
        } else {
            fe.exprs.writeLocalSlot(
                    ctx, slot, new CppVal(caughtVar + ".exc", CppTypes.EXC), hc.line());
        }
    }

    String emitAdvancedPatternTest(EmitCtx ctx, CppVal scrut, HirPattern pat) {
        return switch (pat) {
            case HirPattern.BabbleEnumConst ec -> fe.enums.emitEnumPatternTest(ctx, scrut, ec);
            case HirPattern.Membership mb -> {
                int site =
                        fe.linker.siteTable.recordDirect(
                                ctx.module.input.displayName(), ctx.frameSymbol, mb.line());
                CppVal cont = fe.exprs.eval(ctx, mb.container());
                String eAny = fe.exprs.boxToAnyExpr(ctx, scrut, mb.line());
                String cAny = fe.exprs.boxToAnyExpr(ctx, cont, mb.line());
                yield "babble::bb_any_in_container(" + eAny + ", " + cAny + ", " + site + "u)";
            }
            case HirPattern.RecordDestructure rd -> emitRecordDestructureTest(ctx, scrut, rd);
            case HirPattern.SequenceDestructure sd -> emitSequenceDestructureTest(ctx, scrut, sd);
            default -> "false";
        };
    }

    private String emitRecordDestructureTest(
            EmitCtx ctx, CppVal scrut, HirPattern.RecordDestructure rd) {
        ClassInfo ci = objects.classByTypeId(rd.babbleTypeId());
        if (ci == null && rd.babbleClassId() >= 0) {
            ci = objects.classInModule(ctx.module.index, rd.babbleClassId());
        }
        if (ci == null && rd.babbleJvmName() != null) {
            ci = objects.classByJvmName(rd.babbleJvmName());
        }
        if (ci == null) {
            fe.linker.reportUnsupported(rd.line(), "unresolved RecordDestructure");
            return "false";
        }

        String okVar = ctx.nextTemp("rd_ok");
        String typeCond =
                rd.typeTest() != null
                        ? fe.exprs.emitDescriptorTestExpr(
                                ctx,
                                scrut,
                                rd.typeTest().builtin(),
                                rd.typeTest().target(),
                                rd.typeTest().intersectionTargets(),
                                rd.typeTest().descriptor(),
                                rd.line())
                        : "(!(" + fe.exprs.emitIsNullExpr(scrut) + "))";
        ctx.emitLine("bool " + okVar + " = (" + typeCond + ");");
        ctx.emitLine("if (" + okVar + ") {");
        ctx.indent++;

        List<CppVal> fieldVals = new ArrayList<>(rd.fieldPatterns().size());
        if (scrut.type() instanceof CppType.PodRecord) {
            for (int i = 0; i < rd.fieldPatterns().size(); i++) {
                int mIdx = i < rd.babbleMemberIndices().length ? rd.babbleMemberIndices()[i] : i;
                FieldInfo fi =
                        mIdx >= 0
                                ? ci.fieldByMemberIdx.get(mIdx)
                                : ci.fieldByName.get(rd.fieldNames().get(i));
                fieldVals.add(new CppVal("(" + scrut.expr() + "." + fi.cppName() + ")", fi.type()));
            }
        } else {
            String anyExpr = fe.exprs.boxToAnyExpr(ctx, scrut, rd.line());
            String rTmp = ctx.nextTemp("rd_r");
            ctx.emitLine("babble::BabbleAny " + rTmp + " = " + anyExpr + ";");
            ctx.emitLine(
                    "auto* _rptr = reinterpret_cast<const "
                            + ci.structName
                            + "*>(&"
                            + rTmp
                            + "->hdr); (void)_rptr;");
            for (int i = 0; i < rd.fieldPatterns().size(); i++) {
                int mIdx = i < rd.babbleMemberIndices().length ? rd.babbleMemberIndices()[i] : i;
                FieldInfo fi =
                        mIdx >= 0
                                ? ci.fieldByMemberIdx.get(mIdx)
                                : ci.fieldByName.get(rd.fieldNames().get(i));
                fieldVals.add(new CppVal("_rptr->" + fi.cppName(), fi.type()));
            }
        }

        for (int i = 0; i < rd.fieldPatterns().size(); i++) {
            ctx.emitLine("if (" + okVar + ") {");
            ctx.indent++;
            String subOk = fe.emitPatternTest(ctx, fieldVals.get(i), rd.fieldPatterns().get(i));
            ctx.emitLine(okVar + " = (" + subOk + ");");
            ctx.indent--;
            ctx.emitLine("}");
        }
        ctx.indent--;
        ctx.emitLine("}");
        return okVar;
    }

    private String emitSequenceDestructureTest(
            EmitCtx ctx, CppVal scrut, HirPattern.SequenceDestructure sd) {
        int site =
                fe.linker.siteTable.recordDirect(
                        ctx.module.input.displayName(), ctx.frameSymbol, sd.line());
        String okVar = ctx.nextTemp("sd_ok");
        String typeCond =
                sd.typeTest() != null
                        ? fe.exprs.emitDescriptorTestExpr(
                                ctx,
                                scrut,
                                sd.typeTest().builtin(),
                                sd.typeTest().target(),
                                sd.typeTest().intersectionTargets(),
                                sd.typeTest().descriptor(),
                                sd.line())
                        : "(!(" + fe.exprs.emitIsNullExpr(scrut) + "))";
        ctx.emitLine("bool " + okVar + " = (" + typeCond + ");");
        ctx.emitLine("if (" + okVar + ") {");
        ctx.indent++;

        String sAny = ctx.nextTemp("sd_a");
        ctx.emitLine(
                "babble::BabbleAny "
                        + sAny
                        + " = "
                        + fe.exprs.boxToAnyExpr(ctx, scrut, sd.line())
                        + ";");
        String vecTmp = ctx.nextTemp("sd_v");
        ctx.emitLine("auto " + vecTmp + " = babble::bb_to_any_vec(" + sAny + ", " + site + "u);");
        int fixed = sd.elemPatterns().size();
        String lenCmp =
                sd.hasRest()
                        ? "static_cast<int32_t>(" + vecTmp + ".size()) >= " + fixed
                        : "static_cast<int32_t>(" + vecTmp + ".size()) == " + fixed;
        ctx.emitLine(okVar + " = (" + lenCmp + ");");

        for (int i = 0; i < fixed; i++) {
            ctx.emitLine("if (" + okVar + ") {");
            ctx.indent++;
            String subOk =
                    fe.emitPatternTest(
                            ctx,
                            new CppVal(vecTmp + "[" + i + "]", CppTypes.ANY),
                            sd.elemPatterns().get(i));
            ctx.emitLine(okVar + " = (" + subOk + ");");
            ctx.indent--;
            ctx.emitLine("}");
        }

        if (sd.hasRest() && sd.restVar() != null) {
            ctx.emitLine("if (" + okVar + ") {");
            ctx.indent++;
            CppType restHint = objects.resolveVarPayloadType(ctx.module, sd.restVar());
            LocalSlot restSlot = fe.ensureLocal(ctx, sd.restVar(), restHint, true);
            String restBuilt;
            CppType builtType;
            if (sd.isTuple()) {
                restBuilt =
                        "babble::BabbleTuple::create("
                                + vecTmp
                                + ".data() + "
                                + fixed
                                + ", static_cast<int32_t>("
                                + vecTmp
                                + ".size()) - "
                                + fixed
                                + ")";
                builtType =
                        CppType.HeapRef.coreObj(
                                20,
                                "babble::BabbleTuple",
                                Capability.CONST_SHARED,
                                BorrowFlavor.NONE,
                                false,
                                true,
                                true);
            } else if (sd.isArray()) {
                String tailVec = ctx.nextTemp("sd_tv");
                ctx.emitLine(
                        "std::vector<babble::BabbleAny> "
                                + tailVec
                                + "("
                                + vecTmp
                                + ".begin() + "
                                + fixed
                                + ", "
                                + vecTmp
                                + ".end());");
                String tmpL = ctx.nextTemp("sd_tl");
                ctx.emitLine("auto " + tmpL + " = babble::BabbleList::create(0);");
                ctx.emitLine(tmpL + "->elems = std::move(" + tailVec + ");");
                CppVal arrVal =
                        fe.members.buildArrayFromIterableAnyExpr(
                                ctx,
                                "babble::BabbleAny(std::move(" + tmpL + "))",
                                restSlot.type(),
                                site,
                                sd.line());
                restBuilt = arrVal.expr();
                builtType = arrVal.type();
            } else {
                String tailL = ctx.nextTemp("sd_rl");
                ctx.emitLine("auto " + tailL + " = babble::BabbleList::create(0);");
                ctx.emitLine(
                        "for (size_t _ri = "
                                + fixed
                                + "; _ri < "
                                + vecTmp
                                + ".size(); ++_ri) "
                                + tailL
                                + "->add("
                                + vecTmp
                                + "[_ri]);");
                restBuilt = "babble::mut_shared_ptr<babble::BabbleList>(std::move(" + tailL + "))";
                builtType =
                        CppType.HeapRef.coreObj(
                                22,
                                "babble::BabbleList",
                                Capability.MUT_SHARED,
                                BorrowFlavor.NONE,
                                false,
                                false,
                                false);
            }
            fe.exprs.writeLocalSlot(ctx, restSlot, new CppVal(restBuilt, builtType), sd.line());
            ctx.indent--;
            ctx.emitLine("}");
        }

        ctx.indent--;
        ctx.emitLine("}");
        return okVar;
    }
}
