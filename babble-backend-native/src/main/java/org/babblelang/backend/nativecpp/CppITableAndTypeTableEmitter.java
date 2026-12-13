package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.CaptureFieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ITableSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.CppType;

/**
 * Emits interface bitset words, {@code $ITable} dispatch tables (including {@code $u0}
 * unboxed-record companion thunks), {@code BabbleClassVal} singletons, and the program-wide {@code
 * g_user_type_descs} table ({@code BIP050-I2}).
 */
final class CppITableAndTypeTableEmitter {
    private final CppFunctionEmitter fe;
    private final CppObjectModel objects;
    private final CppObjectRuntimeEmitter runtimeEmitter;

    CppITableAndTypeTableEmitter(
            CppFunctionEmitter fe, CppObjectModel objects, CppObjectRuntimeEmitter runtimeEmitter) {
        this.fe = fe;
        this.objects = objects;
        this.runtimeEmitter = runtimeEmitter;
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
            sig.append(", ").append(slot.paramTypes().get(i).cppName()).append(" a").append(i);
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

        if (slot.unboxedCompanion() != null) {
            Integer unbId = ci.hir.unboxedMethodFunctionIds().get(slot.memberName());
            FunctionEntry ufn = unbId != null ? ci.mod.functions.get(unbId) : null;
            if (ufn != null && ufn.paramTypes().size() == slot.paramTypes().size()) {
                List<String> callArgs = new ArrayList<>();
                callArgs.add(CppObjectRuntimeEmitter.selfArgFromHeader(ci, "_self", ufn));
                for (int i = 0; i < slot.paramTypes().size(); i++) {
                    CppVal av =
                            fe.exprs.coerce(
                                    tctx,
                                    new CppVal("a" + i, slot.paramTypes().get(i)),
                                    ufn.paramTypes().get(i),
                                    ci.hir.line());
                    callArgs.add(av.expr());
                }
                if (ufn.hasOptMask()) callArgs.add("0ULL");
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
                for (int i = 0; i < layouts.length; i++) {
                    LoweringTargets.UnboxParamLayout up = layouts[i];
                    CppType targetPt = bfn.paramTypes().get(i);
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
                        ClassInfo rci = objects.classByTypeId(up.recordTypeId());
                        CtorInfo rctor = rci.ctors.get(0);
                        List<String> rArgs = new ArrayList<>();
                        for (int f = 0; f < up.fieldCount(); f++) {
                            CppVal fv =
                                    fe.exprs.coerce(
                                            tctx,
                                            new CppVal(
                                                    "a" + flatIdx, slot.paramTypes().get(flatIdx)),
                                            rctor.paramTypes().get(f),
                                            ci.hir.line());
                            rArgs.add(fv.expr());
                            flatIdx++;
                        }
                        if (rctor.hasOptMask()) rArgs.add("0ULL");
                        String built = rctor.cppName() + "(" + String.join(", ", rArgs) + ")";
                        CppVal rv =
                                fe.exprs.coerce(
                                        tctx,
                                        new CppVal(built, rctor.returnType()),
                                        targetPt,
                                        ci.hir.line());
                        callArgs.add(rv.expr());
                    }
                }
                if (bfn.hasOptMask()) callArgs.add("0ULL");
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
            defSb.append("    (void)_self; std::abort();\n}\n\n");
            return;
        }
        List<String> callArgs = new ArrayList<>();
        callArgs.add(CppObjectRuntimeEmitter.selfArgFromHeader(ci, "_self", impl));
        for (int i = 0; i < impl.paramTypes().size(); i++) {
            if (i < slot.paramTypes().size()) {
                CppType spt = slot.paramTypes().get(i);
                CppVal srcArg =
                        spt.isTriviallyDestructible()
                                ? new CppVal("a" + i, spt)
                                : new CppVal("std::move(a" + i + ")", spt, true);
                CppVal av = fe.exprs.coerce(tctx, srcArg, impl.paramTypes().get(i), ci.hir.line());
                callArgs.add(av.expr());
            } else {
                callArgs.add(impl.paramTypes().get(i).defaultInitExpr());
            }
        }
        if (impl.hasOptMask()) {
            callArgs.add(slot.hasOptMask() ? "_opt_mask" : "0ULL");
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
        String sgetName = ci.structName + "_sget";
        defSb.append("static babble::BabbleAny ")
                .append(sgetName)
                .append("(const babble::BabbleHeader*, const char* member, uint32_t site) {\n");
        if (ci.hir.isEnum()) {
            defSb.append("    ").append(ci.enumInitFnName).append("();\n");
        } else {
            defSb.append("    ").append(ci.staticInitFnName).append("();\n");
        }
        runtimeEmitter.emitStaticGetterCases(
                defSb, ci.mod, ci.shape.name(), ci.staticFieldGlobals, ci.staticFieldTypes);
        defSb.append(
                "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such static member: \"), babble::RcStr::from_cstr(member)), site);\n}\n\n");

        String ctorGenPtr = "nullptr";
        if (!ci.hir.isEnum()
                && !ci.hir.isObject()
                && ci.captures.stream().noneMatch(CaptureFieldInfo::isOuter)) {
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
                .append("};\n\n");
    }

    void emitTypeDescriptorTable(StringBuilder sb) {
        if (objects.allClasses.isEmpty()) {
            return;
        }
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
            String tracePtr = ci.acyclic ? "nullptr" : "&" + tag + "_trace_mut";
            String clearPtr = ci.acyclic ? "nullptr" : "&" + tag + "_clear_mut";
            FunctionEntry customCmp = objects.findClassOrDefaultMethod(ci, "compareTo", -1, null);
            String cmpPtr =
                    ((customCmp != null && customCmp.hir().params().size() == 1) || ci.hir.isEnum())
                            ? "&" + tag + "_compare"
                            : "nullptr";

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
                    .append("u, &")
                    .append(tag)
                    .append("_destroy, ")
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
                    .append("_set_member, &")
                    .append(ci.classValName)
                    .append('}');
            if (i + 1 < objects.allClasses.size()) sb.append(',');
            sb.append('\n');
        }
        sb.append("};\n\n");
    }
}
