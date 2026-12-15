package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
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

/**
 * Emits interface bitset words, {@code $ITable} dispatch tables (including {@code $u0}
 * unboxed-record companion thunks and field-backed interface implementations), {@code
 * BabbleClassVal} singletons and per-evaluation {@code EvalCls}/{@code EvalIface} heap structs, and
 * the program-wide {@code g_user_type_descs} table ({@code BIP050-I2}, {@code BIP050-I3}).
 */
final class CppITableAndTypeTableEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;
    private final CppObjectRuntimeEmitter runtimeEmitter;
    final CppTypeTableEmitter typeTables;

    CppITableAndTypeTableEmitter(
            CppFunctionEmitter fe, CppObjectModel objects, CppObjectRuntimeEmitter runtimeEmitter) {
        this.fe = fe;
        this.objects = objects;
        this.runtimeEmitter = runtimeEmitter;
        this.typeTables = new CppTypeTableEmitter(fe, objects);
    }

    static boolean isConstRefSlotParam(CppType pt) {
        return pt instanceof CppType.AnyRef
                || pt instanceof CppType.Str
                || pt instanceof CppType.Exc
                || (pt instanceof CppType.PodRecord pod && pod.passByConstRef())
                || (pt instanceof CppType.OptPod op && op.passByConstRef());
    }

    static String slotParamCppSig(CppType pt) {
        return isConstRefSlotParam(pt) ? "const " + pt.cppName() + "&" : pt.cppName();
    }

    static CppVal thunkSlotArg(int idx, CppType spt) {
        return (spt.isTriviallyDestructible() || isConstRefSlotParam(spt))
                ? new CppVal("a" + idx, spt)
                : new CppVal("std::move(a" + idx + ")", spt, true);
    }

    private static void appendPodFieldTotalEq(StringBuilder sb, String fname, CppType ft) {
        if (ft instanceof CppType.Scalar sc) {
            if (sc.kind() == PrimitiveKind.DOUBLE) {
                sb.append("babble::bb_f64_total_cmp(")
                        .append(fname)
                        .append(", o.")
                        .append(fname)
                        .append(") == 0");
                return;
            }
            if (sc.kind() == PrimitiveKind.FLOAT) {
                sb.append("babble::bb_f32_total_cmp(")
                        .append(fname)
                        .append(", o.")
                        .append(fname)
                        .append(") == 0");
                return;
            }
        } else if (ft instanceof CppType.OptScalar os) {
            if (os.kind() == PrimitiveKind.DOUBLE) {
                sb.append("babble::bb_opt_f64_same(")
                        .append(fname)
                        .append(", o.")
                        .append(fname)
                        .append(')');
                return;
            }
            if (os.kind() == PrimitiveKind.FLOAT) {
                sb.append("babble::bb_opt_f32_same(")
                        .append(fname)
                        .append(", o.")
                        .append(fname)
                        .append(')');
                return;
            }
        }
        sb.append(fname).append(" == o.").append(fname);
    }

    static void emitStructsAndGlobals(CppObjectModel objects, StringBuilder sb) {
        if (objects.allClasses.isEmpty() && objects.allIfaces.isEmpty()) return;
        for (ClassInfo ci : objects.allClasses) {
            if (ci.isPodRecord) sb.append("struct ").append(ci.podStructName).append(";\n");
            sb.append("struct ").append(ci.structName).append(";\n");
        }
        for (IfaceInfo ii : objects.allIfaces) {
            sb.append("struct ").append(ii.itableStructName).append(";\n");
        }
        sb.append('\n');

        List<ClassInfo> podOrder =
                !objects.podClassesInTopoOrder.isEmpty()
                        ? objects.podClassesInTopoOrder
                        : objects.allClasses;
        for (ClassInfo ci : podOrder) {
            if (!ci.isPodRecord) continue;
            sb.append("struct ").append(ci.podStructName).append(" {\n");
            sb.append("    static constexpr bool kIsBabblePod = true;\n");
            for (FieldInfo fi : ci.fields) {
                sb.append("    ")
                        .append(fi.type().cppName())
                        .append(' ')
                        .append(fi.cppName())
                        .append('{')
                        .append(fi.type().defaultInitExpr())
                        .append("};\n");
            }
            sb.append("    bool operator==(const ")
                    .append(ci.podStructName)
                    .append("& o) const noexcept {\n");
            if (ci.fields.isEmpty()) {
                sb.append("        (void)o; return true;\n");
            } else {
                sb.append("        return ");
                for (int i = 0; i < ci.fields.size(); i++) {
                    if (i > 0) sb.append(" && ");
                    FieldInfo fi = ci.fields.get(i);
                    appendPodFieldTotalEq(sb, fi.cppName(), fi.type());
                }
                sb.append(";\n");
            }
            sb.append("    }\n    bool operator!=(const ")
                    .append(ci.podStructName)
                    .append("& o) const noexcept { return !(*this == o); }\n};\n\n");
        }

        for (ClassInfo ci : objects.allClasses) {
            sb.append("struct ")
                    .append(ci.structName)
                    .append(" {\n    static constexpr bool kIsAcyclic = ")
                    .append(ci.acyclic ? "true" : "false")
                    .append(";\n    babble::BabbleHeader hdr;\n");
            if (ci.hir.isEnum()) {
                sb.append("    babble::RcStr enum_name;\n    int32_t enum_ordinal{0};\n");
                if (ci.hir.enumInfo() != null && ci.hir.enumInfo().hasValue()) {
                    sb.append("    ")
                            .append(ci.enumValueCppType.cppName())
                            .append(" enum_value{")
                            .append(ci.enumValueCppType.defaultInitExpr())
                            .append("};\n");
                }
            } else {
                for (FieldInfo fi : ci.fields) {
                    sb.append("    ")
                            .append(fi.type().cppName())
                            .append(' ')
                            .append(fi.cppName())
                            .append('{')
                            .append(fi.type().defaultInitExpr())
                            .append("};\n");
                    if (fi.needsDefFlag())
                        sb.append("    bool ").append(fi.cppName()).append("_def{false};\n");
                }
                for (CaptureFieldInfo cfi : ci.captures) {
                    String capType =
                            cfi.isCell()
                                    ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                            + cfi.storageType().cppName()
                                            + ">>"
                                    : cfi.storageType().cppName();
                    sb.append("    ")
                            .append(capType)
                            .append(' ')
                            .append(cfi.cppName())
                            .append("{};\n");
                }
                if (!ci.methodTdzOrdinals.isEmpty()) sb.append("    int32_t _mdef{0};\n");
                if (ci.perEval) sb.append("    babble::BabbleAny _eval_cls{};\n");
            }
            if (ci.isPodRecord) {
                sb.append("    ")
                        .append(ci.podStructName)
                        .append(" to_pod() const noexcept { return ")
                        .append(ci.podStructName)
                        .append('{');
                for (int i = 0; i < ci.fields.size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(ci.fields.get(i).cppName());
                }
                sb.append("}; }\n    static babble::shared_ptr<const ")
                        .append(ci.structName)
                        .append("> box(const ")
                        .append(ci.podStructName)
                        .append("& p) {\n")
                        .append("        auto* b = babble::bb_alloc_raw<")
                        .append(ci.structName)
                        .append(">(")
                        .append(ci.runtimeTypeId)
                        .append(");\n");
                for (FieldInfo fi : ci.fields) {
                    sb.append("        b->")
                            .append(fi.cppName())
                            .append(" = p.")
                            .append(fi.cppName())
                            .append(";\n");
                }
                sb.append("        return babble::shared_ptr<const ")
                        .append(ci.structName)
                        .append(">::adopt(b);\n    }\n    static babble::BabbleAny box_any(const ")
                        .append(ci.podStructName)
                        .append("& p) { return babble::BabbleAny(box(p)); }\n")
                        .append("    static babble::RcStr pod_to_str(const ")
                        .append(ci.podStructName)
                        .append("& p) { return babble::bb_to_str(box(p)); }\n")
                        .append("    static babble::RcStr opt_to_str(const babble::Opt<")
                        .append(ci.podStructName)
                        .append(
                                ">& o) { return o.is_null() ? babble::RcStr::from_utf8(\"null\", 4) : babble::bb_to_str(box(o.val)); }\n")
                        .append(
                                "    static babble::BabbleAny pod_arr_get(const babble::BabbleHeader* ah, int32_t idx, uint32_t site) {\n")
                        .append(
                                "        return box_any(babble::bb_prim_arr_get(reinterpret_cast<const babble::BabblePrimArray<")
                        .append(ci.podStructName)
                        .append(">*>(ah), idx, false, site));\n    }\n")
                        .append(
                                "    static void pod_arr_set(babble::BabbleHeader* ah, int32_t idx, const babble::BabbleAny& val, uint32_t site) {\n")
                        .append("        if (BABBLE_UNLIKELY(val.is_null() || val->hdr.type_id != ")
                        .append(ci.runtimeTypeId)
                        .append("u)) babble::bb_throw_type_err(")
                        .append(CppNameMangler.formatCStringLiteral(ci.shape.name()))
                        .append(", val.is_null() ? nullptr : &val->hdr, site);\n")
                        .append(
                                "        babble::bb_prim_arr_set(reinterpret_cast<babble::BabblePrimArray<")
                        .append(ci.podStructName)
                        .append(">*>(ah), idx, reinterpret_cast<const ")
                        .append(ci.structName)
                        .append("*>(&val->hdr)->to_pod(), false, site);\n    }\n");
            }
            sb.append("};\n\n");
        }

        for (IfaceInfo ii : objects.allIfaces) {
            sb.append("struct ").append(ii.itableStructName).append(" {\n");
            for (ITableSlot slot : ii.slots) {
                sb.append("    ")
                        .append(slot.returnType().cppName())
                        .append(" (*")
                        .append(slot.cppFieldName())
                        .append(")(const babble::BabbleHeader*");
                for (CppType pt : slot.paramTypes()) sb.append(", ").append(slotParamCppSig(pt));
                if (slot.hasOptMask()) sb.append(", uint64_t");
                sb.append(");\n");
            }
            sb.append("};\n\n");
        }

        emitEvalClassValStructs(objects, sb);

        for (IfaceInfo ii : objects.allIfaces) {
            if (!ii.captures.isEmpty()) {
                sb.append("static babble::BabbleAny g_last_ev_if_")
                        .append(ii.ifaceId)
                        .append(";\n");
            }
            if (ii.perEval) continue;
            sb.append("static uint8_t ").append(ii.staticInitFnName).append("_state = 0;\n");
            for (Map.Entry<String, String> se : ii.staticFieldGlobals.entrySet()) {
                CppType st = ii.staticFieldTypes.get(se.getKey());
                sb.append("static ")
                        .append(st.cppName())
                        .append(' ')
                        .append(se.getValue())
                        .append(" = ")
                        .append(st.defaultInitExpr())
                        .append(";\n")
                        .append("static bool ")
                        .append(se.getValue())
                        .append("_def = false;\n");
            }
        }
        for (ClassInfo ci : objects.allClasses) {
            if (ci.perEval) continue;
            sb.append("static uint8_t ").append(ci.staticInitFnName).append("_state = 0;\n");
            for (Map.Entry<String, String> se : ci.staticFieldGlobals.entrySet()) {
                CppType st = ci.staticFieldTypes.get(se.getKey());
                sb.append("static ")
                        .append(st.cppName())
                        .append(' ')
                        .append(se.getValue())
                        .append(" = ")
                        .append(st.defaultInitExpr())
                        .append(";\n")
                        .append("static bool ")
                        .append(se.getValue())
                        .append("_def = false;\n");
            }
            if (ci.hir.isObject()) {
                CppType objT = ci.instanceType(Capability.MUT_SHARED, BorrowFlavor.NONE, true);
                sb.append("static uint8_t ")
                        .append(ci.objectInitFnName)
                        .append("_state = 0;\n")
                        .append("static ")
                        .append(objT.cppName())
                        .append(' ')
                        .append(ci.objectSingletonName)
                        .append(" = ")
                        .append(objT.defaultInitExpr())
                        .append(";\n");
            }
            if (ci.hir.isEnum()) {
                int count = ci.hir.enumInfo() != null ? ci.hir.enumInfo().constants().size() : 0;
                sb.append("static uint8_t ")
                        .append(ci.enumInitFnName)
                        .append("_state = 0;\n")
                        .append("static babble::shared_ptr<const ")
                        .append(ci.structName)
                        .append("> ")
                        .append(ci.enumConstArrayName)
                        .append('[')
                        .append(Math.max(1, count))
                        .append("];\n")
                        .append("static babble::mut_shared_ptr<babble::BabbleList> ")
                        .append(ci.enumValuesListName)
                        .append(";\n");
            }
        }
        sb.append('\n');
    }

    static void emitEvalClassValStructs(CppObjectModel objects, StringBuilder sb) {
        for (IfaceInfo ii : objects.allIfaces) {
            if (!ii.perEval) continue;
            sb.append("struct ").append(ii.evalStructName).append(" : babble::BabbleClassVal {\n");
            sb.append("    static constexpr bool kIsAcyclic = false;\n");
            for (CaptureFieldInfo cfi : ii.captures) {
                String capType =
                        cfi.isCell()
                                ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                        + cfi.storageType().cppName()
                                        + ">>"
                                : cfi.storageType().cppName();
                sb.append("    ").append(capType).append(' ').append(cfi.cppName()).append("{};\n");
            }
            for (Map.Entry<String, String> se : ii.staticFieldGlobals.entrySet()) {
                CppType st = ii.staticFieldTypes.get(se.getKey());
                sb.append("    ")
                        .append(st.cppName())
                        .append(' ')
                        .append(se.getValue())
                        .append('{')
                        .append(st.defaultInitExpr())
                        .append("};\n")
                        .append("    bool ")
                        .append(se.getValue())
                        .append("_def{false};\n");
            }
            sb.append("};\n\n");
        }
        for (ClassInfo ci : objects.allClasses) {
            if (!ci.perEval) continue;
            sb.append("struct ").append(ci.evalStructName).append(" : babble::BabbleClassVal {\n");
            sb.append("    static constexpr bool kIsAcyclic = false;\n");
            for (CaptureFieldInfo cfi : ci.captures) {
                if (!cfi.isOuter()) continue;
                String capType =
                        cfi.isCell()
                                ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                        + cfi.storageType().cppName()
                                        + ">>"
                                : cfi.storageType().cppName();
                sb.append("    ").append(capType).append(' ').append(cfi.cppName()).append("{};\n");
            }
            for (IfaceInfo ii : ci.implementedIfaces) {
                if (!ii.captures.isEmpty()) {
                    sb.append("    babble::BabbleAny _ev_if_").append(ii.ifaceId).append("{};\n");
                }
            }
            for (Map.Entry<String, String> se : ci.staticFieldGlobals.entrySet()) {
                CppType st = ci.staticFieldTypes.get(se.getKey());
                sb.append("    ")
                        .append(st.cppName())
                        .append(' ')
                        .append(se.getValue())
                        .append('{')
                        .append(st.defaultInitExpr())
                        .append("};\n");
                sb.append("    bool ").append(se.getValue()).append("_def{false};\n");
            }
            sb.append("};\n\n");
        }
    }

    void emitEvalForwardDecls(StringBuilder declSb) {
        for (IfaceInfo ii : objects.allIfaces) {
            if (!ii.perEval) continue;
            emitEvalHookDecls(declSb, ii.evalStructName);
            if (!ii.captures.isEmpty()) {
                declSb.append("static const ")
                        .append(ii.evalStructName)
                        .append("* get_ev_if_")
                        .append(ii.ifaceId)
                        .append("(const babble::BabbleHeader*) noexcept;\n");
            }
        }
        for (ClassInfo ci : objects.allClasses) {
            if (!ci.perEval) continue;
            emitEvalHookDecls(declSb, ci.evalStructName);
            if (!ci.hir.isObject() && !ci.hir.isEnum()) {
                declSb.append("static babble::BabbleAny ")
                        .append(ci.structName)
                        .append(
                                "_generic_ctor(const babble::BabbleHeader*, const babble::BabbleAny*, const babble::RcStr*, int32_t, uint32_t);\n");
            }
        }
    }

    private static void emitEvalHookDecls(StringBuilder declSb, String evalStruct) {
        declSb.append("static babble::BabbleAny ")
                .append(evalStruct)
                .append("_sget(const babble::BabbleHeader*, const char*, uint32_t);\n");
        declSb.append("static void ")
                .append(evalStruct)
                .append(
                        "_sset(babble::BabbleHeader*, const char*, const babble::BabbleAny&, uint32_t);\n");
        declSb.append("static void ")
                .append(evalStruct)
                .append("_destroy(babble::BabbleHeader*) noexcept;\n");
        declSb.append("static void ")
                .append(evalStruct)
                .append(
                        "_trace(babble::BabbleHeader*, void (*)(babble::BabbleHeader*, void*), void*) noexcept;\n");
        declSb.append("static void ")
                .append(evalStruct)
                .append("_clear(babble::BabbleHeader*) noexcept;\n");
    }

    void emitEvalInterfaceHooks(IfaceInfo ii, StringBuilder defSb) {
        emitEvalStructHooksCommon(
                defSb,
                ii.mod,
                ii.hir.displayName(),
                ii.hir.shape(),
                ii.evalStructName,
                ii.captures,
                List.of(),
                ii.staticFieldGlobals,
                ii.staticFieldTypes);
        if (!ii.captures.isEmpty()) {
            defSb.append("static const ")
                    .append(ii.evalStructName)
                    .append("* get_ev_if_")
                    .append(ii.ifaceId)
                    .append("(const babble::BabbleHeader* _self) noexcept {\n")
                    .append("    if (_self) {\n        switch (_self->type_id) {\n");
            for (ClassInfo ci : objects.allClasses) {
                if (!ci.perEval || !ci.implementedIfaces.contains(ii)) continue;
                defSb.append("            case ")
                        .append(ci.runtimeTypeId)
                        .append("u: {\n")
                        .append("                const auto& _ec = reinterpret_cast<const ")
                        .append(ci.structName)
                        .append("*>(_self)->_eval_cls;\n")
                        .append("                if (!_ec.is_null()) {\n")
                        .append("                    const auto& _ei = reinterpret_cast<const ")
                        .append(ci.evalStructName)
                        .append("*>(&_ec->hdr)->_ev_if_")
                        .append(ii.ifaceId)
                        .append(";\n")
                        .append(
                                "                    if (!_ei.is_null()) return reinterpret_cast<const ")
                        .append(ii.evalStructName)
                        .append(
                                "*>(&_ei->hdr);\n                }\n                break;\n            }\n");
            }
            defSb.append("            default: break;\n        }\n    }\n")
                    .append("    return g_last_ev_if_")
                    .append(ii.ifaceId)
                    .append(".is_null() ? nullptr : reinterpret_cast<const ")
                    .append(ii.evalStructName)
                    .append("*>(&g_last_ev_if_")
                    .append(ii.ifaceId)
                    .append("->hdr);\n}\n\n");
        }
    }

    void emitEvalClassHooks(ClassInfo ci, StringBuilder defSb) {
        List<IfaceInfo> capIfaces =
                ci.implementedIfaces.stream().filter(i -> !i.captures.isEmpty()).toList();
        emitEvalStructHooksCommon(
                defSb,
                ci.mod,
                ci.shape.name(),
                ci.shape,
                ci.evalStructName,
                ci.captures,
                capIfaces,
                ci.staticFieldGlobals,
                ci.staticFieldTypes);
        if (!ci.hir.isObject() && !ci.hir.isEnum()) {
            fe.closures.emitGenericConstructorDispatcher(
                    ci, ci.structName + "_generic_ctor", defSb);
        }
        defSb.append("static babble::BabbleAny ")
                .append(ci.structName)
                .append("_classof(const babble::BabbleHeader* h) {\n");
        defSb.append("    return reinterpret_cast<const ")
                .append(ci.structName)
                .append("*>(h)->_eval_cls;\n}\n\n");
    }

    private void emitEvalStructHooksCommon(
            StringBuilder defSb,
            CppProgramLinker.ModuleEntry mod,
            String ownerName,
            ClassShape shape,
            String evalStruct,
            List<CaptureFieldInfo> captures,
            List<IfaceInfo> capIfaces,
            Map<String, String> staticFields,
            Map<String, CppType> staticTypes) {
        // _sget
        defSb.append("static babble::BabbleAny ")
                .append(evalStruct)
                .append(
                        "(const babble::BabbleHeader* h, const char* member, uint32_t site)"
                                .replace("(", "_sget("))
                .append(" {\n");
        defSb.append("    auto* _ev = reinterpret_cast<const ")
                .append(evalStruct)
                .append("*>(h); (void)_ev;\n");
        runtimeEmitter.emitStaticGetterCases(
                defSb, mod, ownerName, "_ev->", staticFields, staticTypes);
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        // _sset
        defSb.append("static void ")
                .append(evalStruct)
                .append(
                        "_sset(babble::BabbleHeader* h, const char* member, const babble::BabbleAny& val, uint32_t site) {\n");
        defSb.append("    auto* _ev = reinterpret_cast<")
                .append(evalStruct)
                .append("*>(h); (void)_ev; (void)val;\n");
        runtimeEmitter.emitStaticSetterCases(
                defSb, mod, ownerName, shape, "_ev->", staticFields, staticTypes);
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        // _destroy
        defSb.append("static void ")
                .append(evalStruct)
                .append("_destroy(babble::BabbleHeader* h) noexcept {\n");
        defSb.append("    auto* _ev = reinterpret_cast<")
                .append(evalStruct)
                .append("*>(h); (void)_ev;\n");
        for (CaptureFieldInfo cfi : captures) {
            if (!cfi.isOuter()) continue;
            if (cfi.isCell()) {
                defSb.append("    _ev->").append(cfi.cppName()).append(".~mut_shared_ptr();\n");
            } else if (!cfi.storageType().isTriviallyDestructible()) {
                CppObjectRuntimeEmitter.emitExplicitDestruct(
                        defSb, "_ev->" + cfi.cppName(), cfi.storageType());
            }
        }
        for (IfaceInfo cii : capIfaces) {
            defSb.append("    _ev->_ev_if_").append(cii.ifaceId).append(".~mut_shared_ptr();\n");
        }
        for (Map.Entry<String, String> se : staticFields.entrySet()) {
            CppType st = staticTypes.get(se.getKey());
            if (!st.isTriviallyDestructible()) {
                CppObjectRuntimeEmitter.emitExplicitDestruct(defSb, "_ev->" + se.getValue(), st);
            }
        }
        defSb.append("}\n\n");

        // _trace
        defSb.append("static void ")
                .append(evalStruct)
                .append(
                        "_trace(babble::BabbleHeader* h, void (*visit)(babble::BabbleHeader*, void*), void* ctx) noexcept {\n");
        defSb.append("    auto* _ev = reinterpret_cast<")
                .append(evalStruct)
                .append("*>(h); (void)_ev; (void)visit; (void)ctx;\n");
        for (CaptureFieldInfo cfi : captures) {
            if (!cfi.isOuter()) continue;
            if (cfi.isCell() || CppObjectRuntimeEmitter.isMutableSharedEdge(cfi.storageType())) {
                defSb.append("    if (!_ev->")
                        .append(cfi.cppName())
                        .append(".is_null()) visit(reinterpret_cast<babble::BabbleHeader*>(_ev->")
                        .append(cfi.cppName())
                        .append(".get()), ctx);\n");
            }
        }
        for (IfaceInfo cii : capIfaces) {
            defSb.append("    if (!_ev->_ev_if_")
                    .append(cii.ifaceId)
                    .append(".is_null()) visit(&_ev->_ev_if_")
                    .append(cii.ifaceId)
                    .append("->hdr, ctx);\n");
        }
        for (Map.Entry<String, String> se : staticFields.entrySet()) {
            CppType st = staticTypes.get(se.getKey());
            if (CppObjectRuntimeEmitter.isMutableSharedEdge(st)) {
                defSb.append("    if (!_ev->")
                        .append(se.getValue())
                        .append(".is_null()) visit(reinterpret_cast<babble::BabbleHeader*>(_ev->")
                        .append(se.getValue())
                        .append(".get()), ctx);\n");
            }
        }
        defSb.append("}\n\n");

        // _clear
        defSb.append("static void ")
                .append(evalStruct)
                .append("_clear(babble::BabbleHeader* h) noexcept {\n");
        defSb.append("    auto* _ev = reinterpret_cast<")
                .append(evalStruct)
                .append("*>(h); (void)_ev;\n");
        for (CaptureFieldInfo cfi : captures) {
            if (!cfi.isOuter()) continue;
            if (cfi.isCell() || CppObjectRuntimeEmitter.isMutableSharedEdge(cfi.storageType())) {
                defSb.append("    _ev->").append(cfi.cppName()).append(" = babble::kNull;\n");
            }
        }
        for (IfaceInfo cii : capIfaces) {
            defSb.append("    _ev->_ev_if_").append(cii.ifaceId).append(" = babble::kNull;\n");
        }
        for (Map.Entry<String, String> se : staticFields.entrySet()) {
            CppType st = staticTypes.get(se.getKey());
            if (CppObjectRuntimeEmitter.isMutableSharedEdge(st)) {
                defSb.append("    _ev->").append(se.getValue()).append(" = babble::kNull;\n");
            }
        }
        defSb.append("}\n\n");
    }

    void emitClassITables(ClassInfo ci, StringBuilder defSb) {
        if (ci.ifaceWords.length > 0) {
            defSb.append("static const uint64_t ")
                    .append(ci.structName)
                    .append("_iface_words[] = {");
            for (int i = 0; i < ci.ifaceWords.length; i++) {
                if (i > 0) defSb.append(", ");
                defSb.append("0x")
                        .append(Long.toUnsignedString(ci.ifaceWords[i], 16))
                        .append("ULL");
            }
            defSb.append("};\n");
        }
        if (ci.implementedIfaces.isEmpty()) {
            return;
        }
        List<String> entryInits = new ArrayList<>();
        for (IfaceInfo ii : ci.implementedIfaces) {
            List<String> thunkPtrs = new ArrayList<>(ii.slots.size());
            for (ITableSlot slot : ii.slots) {
                String thunkName =
                        "thunk_c"
                                + ci.runtimeTypeId
                                + "_i"
                                + ii.ifaceId
                                + "_"
                                + slot.cppFieldName();
                emitITableThunk(ci, slot, thunkName, defSb);
                thunkPtrs.add("&" + thunkName);
            }
            String tblVar = "kITbl_c" + ci.runtimeTypeId + "_i" + ii.ifaceId;
            defSb.append("static const ")
                    .append(ii.itableStructName)
                    .append(' ')
                    .append(tblVar)
                    .append(" = {")
                    .append(String.join(", ", thunkPtrs))
                    .append("};\n");
            entryInits.add("{" + ii.ifaceId + "u, &" + tblVar + "}");
        }
        defSb.append("static const babble::BabbleITableEntry ")
                .append(ci.structName)
                .append("_itables[] = {")
                .append(String.join(", ", entryInits))
                .append("};\n\n");
    }

    private void emitITableThunk(
            ClassInfo ci, ITableSlot slot, String thunkName, StringBuilder defSb) {
        StringBuilder sig = new StringBuilder();
        sig.append("static ")
                .append(slot.returnType().cppName())
                .append(' ')
                .append(thunkName)
                .append("(const babble::BabbleHeader* _self");
        for (int i = 0; i < slot.paramTypes().size(); i++) {
            sig.append(", ")
                    .append(slotParamCppSig(slot.paramTypes().get(i)))
                    .append(" a")
                    .append(i);
        }
        if (slot.hasOptMask()) {
            sig.append(", uint64_t _opt_mask");
        }
        sig.append(')');

        defSb.append(sig).append(" {\n");
        EmitCtx tctx =
                new EmitCtx(
                        ci.mod, null, ci.shape.name() + "." + slot.slotKey(), slot.returnType());
        tctx.indent = 1;
        int site =
                fe.linker.siteTable.recordDirect(
                        ci.mod.input.displayName(),
                        ci.shape.name() + "." + slot.memberName(),
                        ci.hir.line());
        if (CppInterfacePropertySupport.tryEmitPropertyITableThunk(
                fe, ci, slot, tctx, site, defSb)) {
            return;
        }

        int mIdx = ci.shape.memberIndex(slot.memberName());
        Integer mOrd = mIdx >= 0 ? ci.methodTdzOrdinals.get(mIdx) : null;
        if (mOrd != null) {
            tctx.emitLine(
                    "if (reinterpret_cast<const "
                            + ci.structName
                            + "*>(_self)->_mdef < "
                            + mOrd
                            + ") babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral(
                                    "Member used before definition: " + slot.memberName())
                            + ", "
                            + site
                            + "u);");
        }

        if (slot.unboxedCompanion() != null) {
            Integer unbId = ci.hir.unboxedMethodFunctionIds().get(slot.memberName());
            FunctionEntry ufn = unbId != null ? ci.mod.functions.get(unbId) : null;
            if (ufn != null && ufn.paramTypes().size() >= slot.paramTypes().size()) {
                List<String> callArgs = new ArrayList<>();
                callArgs.add(CppObjectRuntimeEmitter.selfArgFromHeader(ci, "_self", ufn));
                for (int i = 0; i < ufn.paramTypes().size(); i++) {
                    if (i < slot.paramTypes().size()) {
                        CppVal av =
                                fe.exprs.coerce(
                                        tctx,
                                        new CppVal("a" + i, slot.paramTypes().get(i)),
                                        ufn.paramTypes().get(i),
                                        ci.hir.line());
                        callArgs.add(av.expr());
                    } else {
                        callArgs.add(ufn.paramTypes().get(i).defaultInitExpr());
                    }
                }
                if (ufn.hasOptMask()) {
                    callArgs.add(
                            extraOptMaskExpr(
                                    slot.paramTypes().size(), ufn.paramTypes().size(), "0ULL"));
                }
                String call = ufn.cppName() + "(" + String.join(", ", callArgs) + ")";
                CppVal ret =
                        fe.exprs.coerce(
                                tctx,
                                new CppVal(call, ufn.returnType()),
                                slot.returnType(),
                                ci.hir.line());
                defSb.append(tctx.out);
                defSb.append("    return ").append(ret.expr()).append(";\n}\n\n");
                return;
            }
            FunctionEntry bfn = objects.findClassOrDefaultMethod(ci, slot.memberName(), -1, null);
            if (bfn != null) {
                List<String> callArgs = new ArrayList<>();
                callArgs.add(CppObjectRuntimeEmitter.selfArgFromHeader(ci, "_self", bfn));
                LoweringTargets.UnboxParamLayout[] layouts = slot.unboxedCompanion().paramLayouts();
                int flatIdx = 0;
                for (int i = 0; i < bfn.paramTypes().size(); i++) {
                    CppType targetPt = bfn.paramTypes().get(i);
                    if (i >= layouts.length) {
                        callArgs.add(targetPt.defaultInitExpr());
                        continue;
                    }
                    LoweringTargets.UnboxParamLayout up = layouts[i];
                    if (up == null) {
                        CppVal av =
                                fe.exprs.coerce(
                                        tctx,
                                        new CppVal("a" + flatIdx, slot.paramTypes().get(flatIdx)),
                                        targetPt,
                                        ci.hir.line());
                        callArgs.add(av.expr());
                        flatIdx++;
                    } else {
                        String built =
                                reconstructUnboxedRecordExpr(
                                        tctx, slot, up, flatIdx, ci.hir.line());
                        flatIdx += up.fieldCount();
                        ClassInfo rci = objects.classByTypeId(up.recordTypeId());
                        CppVal rv =
                                fe.exprs.coerce(
                                        tctx,
                                        new CppVal(built, rci.ctors.get(0).returnType()),
                                        targetPt,
                                        ci.hir.line());
                        callArgs.add(rv.expr());
                    }
                }
                if (bfn.hasOptMask()) {
                    callArgs.add(extraOptMaskExpr(layouts.length, bfn.paramTypes().size(), "0ULL"));
                }
                String call = bfn.cppName() + "(" + String.join(", ", callArgs) + ")";
                CppVal ret =
                        fe.exprs.coerce(
                                tctx,
                                new CppVal(call, bfn.returnType()),
                                slot.returnType(),
                                ci.hir.line());
                defSb.append(tctx.out);
                defSb.append("    return ").append(ret.expr()).append(";\n}\n\n");
                return;
            }
        }

        FunctionEntry impl =
                objects.findClassOrDefaultMethod(
                        ci, slot.memberName(), slot.overloadAltIndex(), slot.sig());
        if (impl == null) {
            // Field-backed interface implementation (`def f: fn (...): R = ...`)
            tctx.emitLine(
                    "babble::BabbleAny _fn_any = "
                            + ci.structName
                            + "_get_member(_self, "
                            + CppNameMangler.formatCStringLiteral(slot.memberName())
                            + ", "
                            + site
                            + "u, nullptr);");
            if (slot.unboxedCompanion() != null) {
                LoweringTargets.UnboxParamLayout[] layouts = slot.unboxedCompanion().paramLayouts();
                tctx.emitLine("babble::BabbleAny _iargs[" + Math.max(1, layouts.length) + "];");
                int flatIdx = 0;
                for (int i = 0; i < layouts.length; i++) {
                    LoweringTargets.UnboxParamLayout up = layouts[i];
                    if (up == null) {
                        CppVal srcArg = thunkSlotArg(flatIdx, slot.paramTypes().get(flatIdx));
                        tctx.emitLine(
                                "_iargs["
                                        + i
                                        + "] = "
                                        + fe.exprs.boxToAnyExpr(tctx, srcArg, ci.hir.line())
                                        + ";");
                        flatIdx++;
                    } else {
                        String built =
                                reconstructUnboxedRecordExpr(
                                        tctx, slot, up, flatIdx, ci.hir.line());
                        flatIdx += up.fieldCount();
                        ClassInfo rci = objects.classByTypeId(up.recordTypeId());
                        tctx.emitLine(
                                "_iargs["
                                        + i
                                        + "] = "
                                        + fe.exprs.boxToAnyExpr(
                                                tctx,
                                                new CppVal(built, rci.ctors.get(0).returnType()),
                                                ci.hir.line())
                                        + ";");
                    }
                }
                String dynCall =
                        "babble::bb_invoke_any(_fn_any.is_null() ? nullptr : &_fn_any->hdr, _iargs, nullptr, "
                                + layouts.length
                                + ", "
                                + site
                                + "u)";
                CppVal ret =
                        fe.exprs.coerce(
                                tctx,
                                new CppVal(dynCall, CppTypes.ANY),
                                slot.returnType(),
                                ci.hir.line());
                defSb.append(tctx.out);
                defSb.append("    return ").append(ret.expr()).append(";\n}\n\n");
                return;
            }
            int nParams = slot.paramTypes().size();
            tctx.emitLine("babble::BabbleAny _iargs[" + Math.max(1, nParams) + "];");
            tctx.emitLine("int32_t _inargs = 0;");
            for (int i = 0; i < nParams; i++) {
                CppVal srcArg = thunkSlotArg(i, slot.paramTypes().get(i));
                if (slot.hasOptMask()) {
                    tctx.emitLine("if ((_opt_mask & (1ULL << " + i + ")) == 0ULL) {");
                    tctx.indent++;
                    String boxed = fe.exprs.boxToAnyExpr(tctx, srcArg, ci.hir.line());
                    tctx.emitLine("_iargs[_inargs++] = " + boxed + ";");
                    tctx.indent--;
                    tctx.emitLine("}");
                } else {
                    String boxed = fe.exprs.boxToAnyExpr(tctx, srcArg, ci.hir.line());
                    tctx.emitLine("_iargs[_inargs++] = " + boxed + ";");
                }
            }
            String dynCall =
                    "babble::bb_invoke_any(_fn_any.is_null() ? nullptr : &_fn_any->hdr, _iargs, nullptr, _inargs, "
                            + site
                            + "u)";
            CppVal ret =
                    fe.exprs.coerce(
                            tctx,
                            new CppVal(dynCall, CppTypes.ANY),
                            slot.returnType(),
                            ci.hir.line());
            defSb.append(tctx.out);
            defSb.append("    return ").append(ret.expr()).append(";\n}\n\n");
            return;
        }
        List<String> callArgs = new ArrayList<>();
        callArgs.add(CppObjectRuntimeEmitter.selfArgFromHeader(ci, "_self", impl));
        int implRest = impl.hir().effectiveRestIndex();
        boolean slotHasRest = slot.sig() != null && slot.sig().restIndex() >= 0;
        for (int i = 0; i < impl.paramTypes().size(); i++) {
            CppType ipt = impl.paramTypes().get(i);
            if (i == implRest && !slotHasRest) {
                String vec = tctx.nextTemp("ith_v");
                tctx.emitLine("std::vector<babble::BabbleAny> " + vec + ";");
                for (int k = i; k < slot.paramTypes().size(); k++) {
                    CppVal sa = thunkSlotArg(k, slot.paramTypes().get(k));
                    if (slot.hasOptMask()) {
                        tctx.emitLine(
                                "if ((_opt_mask & (1ULL << "
                                        + k
                                        + ")) == 0ULL) "
                                        + vec
                                        + ".push_back("
                                        + fe.exprs.boxToAnyExpr(tctx, sa, ci.hir.line())
                                        + ");");
                    } else {
                        tctx.emitLine(
                                vec
                                        + ".push_back("
                                        + fe.exprs.boxToAnyExpr(tctx, sa, ci.hir.line())
                                        + ");");
                    }
                }
                String built =
                        fe.calls.buildRestContainerFromVectorExpr(
                                tctx, vec, ipt, impl.hir().packRestIndex() >= 0, ci.hir.line());
                callArgs.add(built);
            } else if (i < slot.paramTypes().size()) {
                CppVal srcArg = thunkSlotArg(i, slot.paramTypes().get(i));
                if (slot.hasOptMask()) {
                    String ia = tctx.nextTemp("ith_a");
                    tctx.emitLine(ipt.cppName() + " " + ia + " = " + ipt.defaultInitExpr() + ";");
                    tctx.emitLine("if ((_opt_mask & (1ULL << " + i + ")) == 0ULL) {");
                    tctx.indent++;
                    CppVal av = fe.exprs.coerce(tctx, srcArg, ipt, ci.hir.line());
                    tctx.emitLine(ia + " = " + av.expr() + ";");
                    tctx.indent--;
                    tctx.emitLine("}");
                    callArgs.add(ipt.isTriviallyDestructible() ? ia : "std::move(" + ia + ")");
                } else {
                    CppVal av = fe.exprs.coerce(tctx, srcArg, ipt, ci.hir.line());
                    callArgs.add(av.expr());
                }
            } else {
                callArgs.add(ipt.defaultInitExpr());
            }
        }
        if (impl.hasOptMask()) {
            String baseMask = slot.hasOptMask() ? "_opt_mask" : "0ULL";
            if (impl.paramTypes().size() > 64) {
                int words = (impl.paramTypes().size() + 63) >>> 6;
                String mArr = tctx.nextTemp("ith_om");
                tctx.emitLine("uint64_t " + mArr + "[" + words + "] = {};");
                tctx.emitLine(
                        mArr
                                + "[0] = "
                                + extraOptMaskExpr(
                                        slot.paramTypes().size(),
                                        Math.min(64, impl.paramTypes().size()),
                                        baseMask)
                                + ";");
                for (int w = 1; w < words; w++) {
                    int lo = Math.max(0, slot.paramTypes().size() - w * 64);
                    int hi = Math.min(64, impl.paramTypes().size() - w * 64);
                    long mBits = 0L;
                    for (int b = lo; b < hi; b++) mBits |= (1L << b);
                    tctx.emitLine(
                            mArr + "[" + w + "] = 0x" + Long.toUnsignedString(mBits, 16) + "ULL;");
                }
                callArgs.add(mArr);
            } else {
                callArgs.add(
                        extraOptMaskExpr(
                                slot.paramTypes().size(), impl.paramTypes().size(), baseMask));
            }
        }
        String call = impl.cppName() + "(" + String.join(", ", callArgs) + ")";
        CppVal ret =
                fe.exprs.coerce(
                        tctx,
                        new CppVal(call, impl.returnType()),
                        slot.returnType(),
                        ci.hir.line());
        defSb.append(tctx.out);
        defSb.append("    return ").append(ret.expr()).append(";\n}\n\n");
    }

    void emitClassValSingleton(ClassInfo ci, StringBuilder defSb) {
        if (ci.perEval) {
            emitEvalClassHooks(ci, defSb);
            return;
        }
        String sgetName = ci.structName + "_sget";
        String ssetName = ci.structName + "_sset";
        defSb.append("static babble::BabbleAny ")
                .append(sgetName)
                .append("(const babble::BabbleHeader*, const char* member, uint32_t site) {\n");
        if (ci.hir.isEnum()) {
            defSb.append("    ").append(ci.enumInitFnName).append("();\n");
        } else {
            defSb.append("    ").append(ci.staticInitFnName).append("();\n");
        }
        runtimeEmitter.emitStaticGetterCases(
                defSb, ci.mod, ci.shape.name(), "", ci.staticFieldGlobals, ci.staticFieldTypes);
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        defSb.append("static void ")
                .append(ssetName)
                .append(
                        "(babble::BabbleHeader*, const char* member, const babble::BabbleAny& val, uint32_t site) {\n");
        defSb.append("    (void)val;\n");
        if (ci.hir.isEnum()) {
            defSb.append("    ").append(ci.enumInitFnName).append("();\n");
        } else {
            defSb.append("    ").append(ci.staticInitFnName).append("();\n");
        }
        runtimeEmitter.emitStaticSetterCases(
                defSb,
                ci.mod,
                ci.shape.name(),
                ci.shape,
                "",
                ci.staticFieldGlobals,
                ci.staticFieldTypes);
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        String ctorGenPtr = "nullptr";
        if (!ci.hir.isEnum() && !ci.hir.isObject()) {
            ctorGenPtr = "&" + ci.structName + "_generic_ctor";
            fe.closures.emitGenericConstructorDispatcher(
                    ci, ci.structName + "_generic_ctor", defSb);
        }

        defSb.append("const babble::BabbleClassVal ")
                .append(ci.classValName)
                .append(" = {{babble::kImmortalRc, 0, babble::TypeIds::kClassVal}, ")
                .append(ci.runtimeTypeId)
                .append("u, false, ")
                .append(CppNameMangler.formatCStringLiteral(ci.shape.name()))
                .append(", ")
                .append(ctorGenPtr)
                .append(", &")
                .append(sgetName)
                .append(", &")
                .append(ssetName)
                .append("};\n\n");
    }

    void emitTypeDescriptorTable(StringBuilder sb) {
        typeTables.emitTypeDescriptorTable(sb);
    }

    void emitEqualityHashToStrCompareHooks(ClassInfo ci, StringBuilder defSb) {
        typeTables.emitEqualityHashToStrCompareHooks(ci, defSb);
    }

    private String reconstructUnboxedRecordExpr(
            EmitCtx tctx,
            ITableSlot slot,
            LoweringTargets.UnboxParamLayout up,
            int flatIdx,
            int line) {
        ClassInfo rci = objects.classByTypeId(up.recordTypeId());
        CtorInfo rctor = rci.ctors.get(0);
        List<String> rArgs = new ArrayList<>();
        for (int f = 0; f < up.fieldCount(); f++) {
            CppVal fv =
                    fe.exprs.coerce(
                            tctx,
                            new CppVal("a" + (flatIdx + f), slot.paramTypes().get(flatIdx + f)),
                            rctor.paramTypes().get(f),
                            line);
            rArgs.add(fv.expr());
        }
        if (rctor.hasOptMask()) rArgs.add("0ULL");
        return rctor.cppName() + "(" + String.join(", ", rArgs) + ")";
    }

    private static String extraOptMaskExpr(int fromParam, int toParam, String baseExpr) {
        long extra = 0L;
        for (int i = Math.max(0, fromParam); i < Math.min(64, toParam); i++) {
            extra |= (1L << i);
        }
        if (extra == 0L) return baseExpr;
        String lit = "0x" + Long.toUnsignedString(extra, 16) + "ULL";
        return "0ULL".equals(baseExpr) ? lit : "(" + baseExpr + " | " + lit + ")";
    }
}
