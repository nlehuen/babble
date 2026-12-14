package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirFunction;

/**
 * Emits the program-wide {@code g_user_type_descs} descriptor table and per-class {@code equals},
 * {@code hashCode}, {@code toString}, and {@code compareTo} runtime hooks ({@code BIP050-I2},
 * {@code BIP050-I3}).
 */
final class CppTypeTableEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;

    CppTypeTableEmitter(CppFunctionEmitter fe, CppObjectModel objects) {
        this.fe = fe;
        this.objects = objects;
    }

    void emitObjectInit(ClassInfo ci, StringBuilder defSb) {
        CppType objT = ci.instanceType(Capability.MUT_SHARED, BorrowFlavor.NONE, false);
        boolean staticNoGc = fe.linker.options.isNoGc() && ci.fields.isEmpty() && !ci.perEval;
        if (staticNoGc) {
            defSb.append("alignas(16) static unsigned char ")
                    .append(ci.objectInitFnName)
                    .append("_buf[sizeof(")
                    .append(ci.structName)
                    .append(")];\n");
        }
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
        if (staticNoGc) {
            defSb.append("    auto* _raw = reinterpret_cast<")
                    .append(ci.structName)
                    .append("*>(")
                    .append(ci.objectInitFnName)
                    .append("_buf);\n");
            defSb.append("    _raw->hdr = {babble::kImmortalRc, 0u, ")
                    .append(ci.runtimeTypeId)
                    .append("u};\n");
            defSb.append("    ")
                    .append(ci.objectSingletonName)
                    .append(" = ")
                    .append(objT.cppName())
                    .append("::retain(_raw);\n");
        } else {
            CtorInfo ctor = ci.ctors.get(0);
            defSb.append("    auto _inst = ").append(ctor.cppName()).append("();\n");
            defSb.append("    ").append(ci.objectSingletonName).append(" = std::move(_inst);\n");
        }
        defSb.append("    ").append(ci.objectInitFnName).append("_state = 2;\n");
        defSb.append("    return ").append(ci.objectSingletonName).append(";\n}\n\n");
    }

    void emitTypeDescriptorTable(StringBuilder sb) {
        if (!objects.allClasses.isEmpty()) {
            sb.append("static const babble::BabbleTypeDesc g_user_type_descs[] = {\n");
            for (int i = 0; i < objects.allClasses.size(); i++) {
                ClassInfo ci = objects.allClasses.get(i);
                String tag = ci.structName;
                String kindEnum =
                        ci.hir.isEnum()
                                ? "babble::TypeKind::kEnum"
                                : (ci.hir.isObject()
                                        ? "babble::TypeKind::kObject"
                                        : (ci.shape.isValue()
                                                ? "babble::TypeKind::kRecord"
                                                : "babble::TypeKind::kClass"));
                String ifaceWordsPtr = ci.ifaceWords.length > 0 ? tag + "_iface_words" : "nullptr";
                int ifaceWordCnt = ci.ifaceWords.length;
                String itablesPtr = !ci.implementedIfaces.isEmpty() ? tag + "_itables" : "nullptr";
                int itableCnt = ci.implementedIfaces.size();
                String destroyPtr =
                        CppObjectRuntimeEmitter.hasNonTrivialDestroy(ci)
                                ? "&" + tag + "_destroy"
                                : "nullptr";
                String tracePtr = ci.acyclic ? "nullptr" : "&" + tag + "_trace_mut";
                String clearPtr = ci.acyclic ? "nullptr" : "&" + tag + "_clear_mut";
                FunctionEntry customCmp =
                        objects.findClassOrDefaultMethod(ci, "compareTo", -1, null);
                String cmpPtr =
                        ((customCmp != null && customCmp.hir().params().size() == 1)
                                        || ci.hir.isEnum())
                                ? "&" + tag + "_compare"
                                : "nullptr";
                String clsValPtr = ci.perEval ? "nullptr" : "&" + ci.classValName;
                String clsOfPtr = ci.perEval ? "&" + tag + "_classof" : "nullptr";
                String btidLit =
                        ci.babbleTypeId != null
                                ? CppNameMangler.formatCStringLiteral(ci.babbleTypeId)
                                : "nullptr";

                int javaMask = CppHirPredicates.computeJavaIfaceMask(ci, customCmp);
                sb.append("    {")
                        .append(ci.runtimeTypeId)
                        .append("u, ")
                        .append(kindEnum)
                        .append(", ")
                        .append(ci.acyclic ? "true" : "false")
                        .append(", ")
                        .append(CppNameMangler.formatCStringLiteral(ci.shape.name()))
                        .append(", ")
                        .append(ifaceWordsPtr)
                        .append(", ")
                        .append(ifaceWordCnt)
                        .append("u, ")
                        .append(itablesPtr)
                        .append(", ")
                        .append(itableCnt)
                        .append("u, ")
                        .append(destroyPtr)
                        .append(", ")
                        .append(tracePtr)
                        .append(", ")
                        .append(clearPtr)
                        .append(", &")
                        .append(tag)
                        .append("_equals, &")
                        .append(tag)
                        .append("_hash, &")
                        .append(tag)
                        .append("_to_str, ")
                        .append(cmpPtr)
                        .append(", &")
                        .append(tag)
                        .append("_get_member, &")
                        .append(tag)
                        .append("_set_member, ")
                        .append(clsValPtr)
                        .append(", ")
                        .append(
                                ci.isPodRecord
                                        ? "&" + tag + "::pod_arr_get, &" + tag + "::pod_arr_set"
                                        : "nullptr, nullptr")
                        .append(", ")
                        .append(clsOfPtr)
                        .append(", ")
                        .append(btidLit)
                        .append(", ")
                        .append(javaMask)
                        .append("u, ")
                        .append(ci.podByteSize)
                        .append("u}");
                if (i + 1 < objects.allClasses.size()) sb.append(',');
                sb.append('\n');
            }
            sb.append("};\n\n");
        }
        boolean emittedDirect = false;
        for (CppObjectModel.IfaceInfo ii : objects.allIfaces) {
            if (ii.slots.isEmpty()) continue;
            emittedDirect = true;
            int nCls = Math.max(1, objects.allClasses.size());
            sb.append("const ")
                    .append(ii.itableStructName)
                    .append("* const g_itable_i")
                    .append(ii.ifaceId)
                    .append('[')
                    .append(nCls)
                    .append("] = {");
            if (objects.allClasses.isEmpty()) {
                sb.append("nullptr");
            } else {
                for (int i = 0; i < objects.allClasses.size(); i++) {
                    if (i > 0) sb.append(", ");
                    ClassInfo ci = objects.allClasses.get(i);
                    if (ci.implementedIfaces.contains(ii)) {
                        sb.append("&kITbl_c")
                                .append(ci.runtimeTypeId)
                                .append("_i")
                                .append(ii.ifaceId);
                    } else {
                        sb.append("nullptr");
                    }
                }
            }
            sb.append("};\n");
        }
        if (emittedDirect) sb.append('\n');
    }

    void emitEqualityHashToStrCompareHooks(ClassInfo ci, StringBuilder defSb) {
        String tag = ci.structName;
        defSb.append("static bool ")
                .append(tag)
                .append(
                        "_equals(const babble::BabbleHeader* a, const babble::BabbleHeader* b, bool total_same, uint32_t site) {\n");
        defSb.append("    (void)site;\n");
        defSb.append("    if (a == b && !total_same) return true;\n");
        FunctionEntry customEq = objects.findMethodFunction(ci, "equals", -1);
        if (customEq != null && customEq.hir().params().size() == 1) {
            defSb.append("    if (!total_same) {\n");
            String selfArg = CppObjectRuntimeEmitter.selfArgFromHeader(ci, "a", customEq);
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
            if (ci.perEval) {
                defSb.append("    if (x->_eval_cls.get() != y->_eval_cls.get()) return false;\n");
            }
            for (FieldInfo fi : ci.fields) {
                CppVal fx = new CppVal("x->" + fi.cppName(), fi.type());
                CppVal fy = new CppVal("y->" + fi.cppName(), fi.type());
                boolean useTotal =
                        (fi.type() instanceof CppType.Scalar sc
                                        && (sc.kind() == PrimitiveKind.FLOAT
                                                || sc.kind() == PrimitiveKind.DOUBLE))
                                || (fi.type() instanceof CppType.OptScalar os
                                        && (os.kind() == PrimitiveKind.FLOAT
                                                || os.kind() == PrimitiveKind.DOUBLE));
                String nonTotalEq =
                        useTotal
                                ? fe.exprs.emitSameExpr(fx, fy)
                                : (fi.type() instanceof CppType.AnyRef
                                        ? "babble::bb_structural_equals(x->"
                                                + fi.cppName()
                                                + ".is_null() ? nullptr : &x->"
                                                + fi.cppName()
                                                + "->hdr, y->"
                                                + fi.cppName()
                                                + ".is_null() ? nullptr : &y->"
                                                + fi.cppName()
                                                + "->hdr, site)"
                                        : fe.exprs.emitEqualsExpr(fx, fy));
                defSb.append("    if (total_same ? !(")
                        .append(fe.exprs.emitSameExpr(fx, fy))
                        .append(") : !(")
                        .append(nonTotalEq)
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
            String selfArg = CppObjectRuntimeEmitter.selfArgFromHeader(ci, "h", customHash);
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
                        "      acc = 31u * acc + static_cast<uint32_t>(babble::bb_values_hash(_fv.is_null() ? nullptr : &_fv->hdr, site)); }\n");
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
        FunctionEntry customTs = findZeroArgToStringMethod(ci);
        if (customTs != null) {
            String selfArg = CppObjectRuntimeEmitter.selfArgFromHeader(ci, "h", customTs);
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
                    defSb.append("    acc = babble::bb_concat(acc, ")
                            .append(pod.boxStructName())
                            .append("::pod_to_str(o->")
                            .append(fi.cppName())
                            .append("));\n");
                } else if (fi.type() instanceof CppType.OptPod op) {
                    defSb.append("    acc = babble::bb_concat(acc, ")
                            .append(op.pod().boxStructName())
                            .append("::opt_to_str(o->")
                            .append(fi.cppName())
                            .append("));\n");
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
                String selfArg = CppObjectRuntimeEmitter.selfArgFromHeader(ci, "a", customCmp);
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

    private FunctionEntry findZeroArgToStringMethod(ClassInfo ci) {
        FunctionEntry direct = objects.findClassOrDefaultMethod(ci, "toString", -1, null);
        if (direct != null && acceptsZeroArgs(direct.hir())) return direct;
        List<Integer> ovs = ci.hir.overloadMethodFunctionIds().get("toString");
        if (ovs != null) {
            for (int fnId : ovs) {
                FunctionEntry fn = ci.mod.functions.get(fnId);
                if (fn != null && acceptsZeroArgs(fn.hir())) return fn;
            }
        }
        return null;
    }

    private static boolean acceptsZeroArgs(HirFunction fn) {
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
        args.add(CppObjectRuntimeEmitter.selfArgFromHeader(ci, hdrExpr, fn));
        for (CppType pt : fn.paramTypes()) {
            args.add(pt.defaultInitExpr());
        }
        if (fn.hasOptMask()) {
            args.add(allOptionalMaskLiteral(fn.paramTypes().size()));
        }
        return fn.cppName() + "(" + String.join(", ", args) + ")";
    }
}
