package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.CaptureFieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

/**
 * Lowers lexical closures, mutable {@code BabbleCell<T>} capture cells, generic boxed call
 * trampolines, bound-method thunks, {@code overload} sets ({@link HirExpr.MakeOverloadSet}, {@link
 * HirExpr.OverloadSelect}, {@link HirExpr.OverloadDispatch}), and {@link HirExpr.SpreadAdapt}
 * ({@code BIP050-I2}).
 */
final class CppClosureAndOverloadEmitter {
    private final CppFunctionEmitter fe;

    CppClosureAndOverloadEmitter(CppFunctionEmitter fe) {
        this.fe = fe;
    }

    static String envStructName(FunctionEntry fn) {
        return "Env_m" + fn.modIdx() + "_f" + fn.fnId();
    }

    static String genericTrampolineName(FunctionEntry fn) {
        return "gen_m" + fn.modIdx() + "_f" + fn.fnId();
    }

    static String staticClosureGlobalName(FunctionEntry fn) {
        return "g_clos_m" + fn.modIdx() + "_f" + fn.fnId();
    }

    static String envCaptureFieldName(HirVar cv) {
        return "cap_" + cv.id() + "_" + CppNameMangler.sanitize(cv.name());
    }

    void emitClosureEnvStructsAndForwardDecls(StringBuilder structSb, StringBuilder declSb) {
        for (CppProgramLinker.ModuleEntry me : fe.linker.modules) {
            for (FunctionEntry fn : me.functions.values()) {
                if (fn.hir().ownerClassId() >= 0 || fn.hir().isInterfaceDefault()) {
                    continue;
                }
                if (fn.hasEnv()) {
                    String envName = envStructName(fn);
                    structSb.append("struct ")
                            .append(envName)
                            .append(" : babble::BabbleClosure {\n");
                    structSb.append("    static constexpr bool kIsAcyclic = false;\n");
                    for (HirVar cv : fn.hir().capturedVars()) {
                        CppType payload = fe.linker.objects.resolveVarPayloadType(me, cv);
                        String ft =
                                cv.cell()
                                        ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                                + payload.cppName()
                                                + ">>"
                                        : payload.cppName();
                        structSb.append("    ")
                                .append(ft)
                                .append(' ')
                                .append(envCaptureFieldName(cv))
                                .append("{};\n");
                    }
                    if (fe.linker.objects.isPerEvalStaticFn(me.index, fn.fnId())) {
                        structSb.append("    babble::BabbleAny _static_this{};\n");
                    }
                    structSb.append("};\n\n");
                    declSb.append("static void ")
                            .append(envName)
                            .append("_destroy(babble::BabbleHeader*) noexcept;\n");
                    declSb.append("static void ")
                            .append(envName)
                            .append(
                                    "_trace(babble::BabbleHeader*, void (*)(babble::BabbleHeader*, void*), void*) noexcept;\n");
                    declSb.append("static void ")
                            .append(envName)
                            .append("_clear(babble::BabbleHeader*) noexcept;\n");
                } else {
                    declSb.append("extern const babble::BabbleClosure ")
                            .append(staticClosureGlobalName(fn))
                            .append(";\n");
                }
                declSb.append("static babble::BabbleAny ")
                        .append(genericTrampolineName(fn))
                        .append(
                                "(const babble::BabbleHeader*, const babble::BabbleAny*, const babble::RcStr*, int32_t, uint32_t);\n");
            }
        }
    }

    void emitClosureTrampolinesAndSingletons(StringBuilder defSb) {
        for (CppProgramLinker.ModuleEntry me : fe.linker.modules) {
            for (FunctionEntry fn : me.functions.values()) {
                if (fn.hir().ownerClassId() >= 0 || fn.hir().isInterfaceDefault()) {
                    continue;
                }
                if (fn.hasEnv()) {
                    emitEnvHooks(me, fn, defSb);
                }
                emitGenericFunctionTrampoline(me, fn, defSb);
                if (!fn.hasEnv()) {
                    String label = fn.babbleName().isEmpty() ? fn.frameSymbol() : fn.babbleName();
                    defSb.append("const babble::BabbleClosure ")
                            .append(staticClosureGlobalName(fn))
                            .append(" = {{babble::kImmortalRc, 0, babble::TypeIds::kClosure}, &")
                            .append(genericTrampolineName(fn))
                            .append(", nullptr, nullptr, nullptr, ")
                            .append(CppNameMangler.formatCStringLiteral(label))
                            .append("};\n\n");
                }
            }
        }
    }

    private void emitEnvHooks(
            CppProgramLinker.ModuleEntry me, FunctionEntry fn, StringBuilder defSb) {
        String envName = envStructName(fn);
        defSb.append("static void ")
                .append(envName)
                .append("_destroy(babble::BabbleHeader* h) noexcept {\n");
        defSb.append("    auto* e = reinterpret_cast<").append(envName).append("*>(h); (void)e;\n");
        boolean hasStaticThis = fe.linker.objects.isPerEvalStaticFn(me.index, fn.fnId());
        for (HirVar cv : fn.hir().capturedVars()) {
            String f = "e->" + envCaptureFieldName(cv);
            if (cv.cell()) {
                defSb.append("    ").append(f).append(".~mut_shared_ptr();\n");
            } else {
                CppType payload = fe.linker.objects.resolveVarPayloadType(me, cv);
                emitDestructField(defSb, f, payload);
            }
        }
        if (hasStaticThis) {
            defSb.append("    e->_static_this.~mut_shared_ptr();\n");
        }
        defSb.append("}\n\n");

        defSb.append("static void ")
                .append(envName)
                .append(
                        "_trace(babble::BabbleHeader* h, void (*visit)(babble::BabbleHeader*, void*), void* ctx) noexcept {\n");
        defSb.append("    auto* e = reinterpret_cast<")
                .append(envName)
                .append("*>(h); (void)e; (void)visit; (void)ctx;\n");
        for (HirVar cv : fn.hir().capturedVars()) {
            String f = "e->" + envCaptureFieldName(cv);
            CppType payload = fe.linker.objects.resolveVarPayloadType(me, cv);
            if (cv.cell() || isMutSharedType(payload)) {
                defSb.append("    if (!")
                        .append(f)
                        .append(".is_null()) visit(reinterpret_cast<babble::BabbleHeader*>(")
                        .append(f)
                        .append(".get()), ctx);\n");
            }
        }
        if (hasStaticThis) {
            defSb.append(
                    "    if (!e->_static_this.is_null()) visit(&e->_static_this->hdr, ctx);\n");
        }
        defSb.append("}\n\n");

        defSb.append("static void ")
                .append(envName)
                .append("_clear(babble::BabbleHeader* h) noexcept {\n");
        defSb.append("    auto* e = reinterpret_cast<").append(envName).append("*>(h); (void)e;\n");
        for (HirVar cv : fn.hir().capturedVars()) {
            String f = "e->" + envCaptureFieldName(cv);
            CppType payload = fe.linker.objects.resolveVarPayloadType(me, cv);
            if (cv.cell() || isMutSharedType(payload)) {
                defSb.append("    ").append(f).append(" = babble::kNull;\n");
            }
        }
        if (hasStaticThis) {
            defSb.append("    e->_static_this = babble::kNull;\n");
        }
        defSb.append("}\n\n");
    }

    private static boolean isMutSharedType(CppType t) {
        return t instanceof CppType.AnyRef
                || (t instanceof CppType.HeapRef hr && hr.isMutSharedPtr());
    }

    private static void emitDestructField(StringBuilder sb, String access, CppType t) {
        if (t.isTriviallyDestructible()) return;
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

    private void emitGenericFunctionTrampoline(
            CppProgramLinker.ModuleEntry me, FunctionEntry fn, StringBuilder defSb) {
        defSb.append("static babble::BabbleAny ")
                .append(genericTrampolineName(fn))
                .append(
                        "(const babble::BabbleHeader* _self, const babble::BabbleAny* _args, const babble::RcStr* _names, int32_t _nargs, uint32_t _site) {\n");
        defSb.append("    (void)_self; (void)_args; (void)_names; (void)_nargs; (void)_site;\n");
        List<String> prefixArgs = new ArrayList<>();
        if (fn.hasEnv()) {
            prefixArgs.add("reinterpret_cast<const " + envStructName(fn) + "*>(_self)");
        }
        emitDynamicParamUnpackAndInvoke(
                defSb,
                me,
                fn.frameSymbol(),
                fn.cppName(),
                prefixArgs,
                fn.hir().params(),
                fn.paramTypes(),
                fn.hir().effectiveRestIndex(),
                fn.hir().packRestIndex() >= 0,
                fn.hasOptMask(),
                fn.returnType(),
                fn.hir().line());
        defSb.append("}\n\n");
    }

    void emitBoundMethodTrampoline(
            ClassInfo ci, FunctionEntry mfn, String bmName, StringBuilder defSb) {
        defSb.append("static babble::BabbleAny ")
                .append(bmName)
                .append(
                        "(const babble::BabbleAny& _recv, const babble::BabbleAny* _args, const babble::RcStr* _names, int32_t _nargs, uint32_t _site) {\n");
        defSb.append("    (void)_args; (void)_names; (void)_nargs; (void)_site;\n");
        defSb.append(
                "    if (_recv.is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", _site);\n");
        String selfArg = CppObjectRuntimeEmitter.selfArgFromHeader(ci, "&_recv->hdr", mfn);
        emitDynamicParamUnpackAndInvoke(
                defSb,
                ci.mod,
                mfn.frameSymbol(),
                mfn.cppName(),
                List.of(selfArg),
                mfn.hir().params(),
                mfn.paramTypes(),
                mfn.hir().effectiveRestIndex(),
                mfn.hir().packRestIndex() >= 0,
                mfn.hasOptMask(),
                mfn.returnType(),
                mfn.hir().line());
        defSb.append("}\n\n");
    }

    void emitGenericConstructorDispatcher(ClassInfo ci, String fnName, StringBuilder defSb) {
        defSb.append("static babble::BabbleAny ")
                .append(fnName)
                .append(
                        "(const babble::BabbleHeader* _self, const babble::BabbleAny* _args, const babble::RcStr* _names, int32_t _nargs, uint32_t _site) {\n");
        defSb.append("    (void)_self; (void)_args; (void)_names; (void)_nargs; (void)_site;\n");
        if (ci.ctors.isEmpty()) {
            defSb.append("    babble::bb_throw_msg(\"Type has no constructors\", _site);\n}\n\n");
            return;
        }
        List<String> extraArgs =
                ci.perEval
                        ? List.of(
                                "babble::BabbleAny::retain(const_cast<babble::BabbleObj*>(reinterpret_cast<const babble::BabbleObj*>(_self)))")
                        : List.of();
        if (ci.ctors.size() == 1) {
            CtorInfo ctor = ci.ctors.get(0);
            int restIdx = ctor.hir() != null ? ctor.hir().restIndex() : -1;
            emitDynamicParamUnpackAndInvoke(
                    defSb,
                    ci.mod,
                    ci.shape.name() + ".<init>",
                    ctor.cppName(),
                    List.of(),
                    extraArgs,
                    ctor.params(),
                    ctor.paramTypes(),
                    restIdx,
                    false,
                    ctor.hasOptMask(),
                    ctor.returnType(),
                    ci.hir.line());
            defSb.append("}\n\n");
            return;
        }
        for (int pass = 2; pass >= 1; pass--) {
            for (int cIdx = 0; cIdx < ci.ctors.size(); cIdx++) {
                CtorInfo ctor = ci.ctors.get(cIdx);
                int req = ctor.hir() != null ? ctor.hir().requiredParams() : ctor.params().size();
                int restIdx = ctor.hir() != null ? ctor.hir().restIndex() : -1;
                int max = restIdx >= 0 ? Integer.MAX_VALUE : ctor.params().size();
                EmitCtx mctx = new EmitCtx(ci.mod, null, ci.shape.name() + ".<init>", CppTypes.ANY);
                mctx.indent = 2;
                List<String> pConds = new ArrayList<>();
                for (int p = 0; p < ctor.params().size(); p++) {
                    if (p == restIdx) break;
                    String desc = ctor.params().get(p).checkedType();
                    if (desc != null && !desc.isEmpty()) {
                        String chk =
                                fe.exprs.coercions.descriptors.emitRuntimeDescriptorCheck(
                                        mctx,
                                        new CppVal(
                                                "(_nargs > "
                                                        + p
                                                        + " ? _args["
                                                        + p
                                                        + "] : babble::BabbleAny())",
                                                CppTypes.ANY),
                                        desc,
                                        ci.hir.line(),
                                        pass == 1);
                        pConds.add("(_nargs <= " + p + " || (" + chk + "))");
                    }
                }
                defSb.append("    if (_nargs >= ")
                        .append(req)
                        .append(max == Integer.MAX_VALUE ? "" : " && _nargs <= " + max)
                        .append(" && (!_names || _nargs == 0 || _names[0].is_null())) {\n");
                defSb.append(mctx.out);
                String guard = pConds.isEmpty() ? "true" : String.join(" && ", pConds);
                defSb.append("        if (").append(guard).append(") {\n");
                emitDynamicParamUnpackAndInvoke(
                        defSb,
                        ci.mod,
                        ci.shape.name() + ".<init>",
                        ctor.cppName(),
                        List.of(),
                        extraArgs,
                        ctor.params(),
                        ctor.paramTypes(),
                        restIdx,
                        false,
                        ctor.hasOptMask(),
                        ctor.returnType(),
                        ci.hir.line());
                defSb.append("        }\n    }\n");
            }
        }
        CtorInfo fallback = ci.ctors.get(ci.ctors.size() - 1);
        emitDynamicParamUnpackAndInvoke(
                defSb,
                ci.mod,
                ci.shape.name() + ".<init>",
                fallback.cppName(),
                List.of(),
                extraArgs,
                fallback.params(),
                fallback.paramTypes(),
                fallback.hir() != null ? fallback.hir().restIndex() : -1,
                false,
                fallback.hasOptMask(),
                fallback.returnType(),
                ci.hir.line());
        defSb.append("}\n\n");
    }

    private void emitDynamicParamUnpackAndInvoke(
            StringBuilder sb,
            CppProgramLinker.ModuleEntry mod,
            String frameSym,
            String targetCppFn,
            List<String> prefixArgs,
            List<HirParam> params,
            List<CppType> paramTypes,
            int restIdx,
            boolean isPackRest,
            boolean hasOptMask,
            CppType returnType,
            int line) {
        emitDynamicParamUnpackAndInvoke(
                sb,
                mod,
                frameSym,
                targetCppFn,
                prefixArgs,
                List.of(),
                params,
                paramTypes,
                restIdx,
                isPackRest,
                hasOptMask,
                returnType,
                line);
    }

    private void emitDynamicParamUnpackAndInvoke(
            StringBuilder sb,
            CppProgramLinker.ModuleEntry mod,
            String frameSym,
            String targetCppFn,
            List<String> prefixArgs,
            List<String> preOptMaskSuffixArgs,
            List<HirParam> params,
            List<CppType> paramTypes,
            int restIdx,
            boolean isPackRest,
            boolean hasOptMask,
            CppType returnType,
            int line) {
        int pCount = params.size();
        boolean multiMask = pCount > 64;
        int maskWords = multiMask ? ((pCount + 63) >>> 6) : 1;
        if (multiMask) {
            sb.append("    uint64_t _masks[").append(maskWords).append("];\n");
            for (int w = 0; w < maskWords; w++) {
                int rem = pCount - w * 64;
                long init = rem >= 64 ? -1L : ((1L << rem) - 1L);
                sb.append("    _masks[")
                        .append(w)
                        .append("] = 0x")
                        .append(Long.toUnsignedString(init, 16))
                        .append("ULL;\n");
            }
            if (restIdx >= 0 && restIdx < pCount) {
                sb.append("    _masks[")
                        .append(restIdx >>> 6)
                        .append("] &= ~(1ULL << ")
                        .append(restIdx & 63)
                        .append(");\n");
            }
        } else {
            long init = pCount == 0 ? 0L : (pCount == 64 ? -1L : ((1L << pCount) - 1L));
            sb.append("    uint64_t _mask = 0x")
                    .append(Long.toUnsignedString(init, 16))
                    .append("ULL;\n");
            if (restIdx >= 0 && restIdx < pCount) {
                sb.append("    _mask &= ~(1ULL << ").append(restIdx).append(");\n");
            }
        }
        sb.append("    babble::BabbleAny _bound[").append(Math.max(1, pCount)).append("];\n");
        sb.append("    std::vector<babble::BabbleAny> _rest_items;\n");
        sb.append("    int32_t _pos = 0;\n");
        sb.append("    for (int32_t _i = 0; _i < _nargs; ++_i) {\n");
        sb.append("        if (_names && !_names[_i].is_null()) {\n");
        sb.append("            bool _matched = false;\n");
        for (int p = 0; p < pCount; p++) {
            if (p == restIdx) continue;
            String clr =
                    multiMask
                            ? "_masks[" + (p >>> 6) + "] &= ~(1ULL << " + (p & 63) + ")"
                            : "_mask &= ~(1ULL << " + p + ")";
            sb.append("            if (!_matched && _names[_i] == ")
                    .append(fe.linker.internStringExpr(params.get(p).name()))
                    .append(") { _bound[")
                    .append(p)
                    .append("] = _args[_i]; ")
                    .append(clr)
                    .append("; _matched = true; }\n");
        }
        sb.append(
                "            if (!_matched) babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"Unknown argument name: \"), _names[_i]), _site);\n");
        sb.append("        } else {\n");
        String clrPos =
                multiMask
                        ? "_masks[_pos >> 6] &= ~(1ULL << (_pos & 63))"
                        : "_mask &= ~(1ULL << _pos)";
        if (restIdx >= 0) {
            sb.append("            if (_pos < ")
                    .append(restIdx)
                    .append(") { _bound[_pos] = _args[_i]; ")
                    .append(clrPos)
                    .append("; ++_pos; }\n");
            sb.append("            else { _rest_items.push_back(_args[_i]); }\n");
        } else {
            sb.append("            if (_pos >= ")
                    .append(pCount)
                    .append(") babble::bb_throw_msg(\"Too many positional arguments\", _site);\n");
            sb.append("            _bound[_pos] = _args[_i]; ")
                    .append(clrPos)
                    .append("; ++_pos;\n");
        }
        sb.append("        }\n    }\n");

        // Validate required parameters
        for (int p = 0; p < pCount; p++) {
            if (p == restIdx || params.get(p).defaultValue() != null) continue;
            String tst =
                    multiMask
                            ? "(_masks[" + (p >>> 6) + "] & (1ULL << " + (p & 63) + ")) != 0ULL"
                            : "(_mask & (1ULL << " + p + ")) != 0ULL";
            sb.append("    if (")
                    .append(tst)
                    .append(") babble::bb_throw_msg(")
                    .append(
                            CppNameMangler.formatCStringLiteral(
                                    "Missing required argument: " + params.get(p).name()))
                    .append(", _site);\n");
        }

        EmitCtx uctx = new EmitCtx(mod, null, frameSym, CppTypes.ANY);
        uctx.indent = 1;
        List<String> callArgs = new ArrayList<>(prefixArgs);
        for (int p = 0; p < pCount; p++) {
            CppType pt = paramTypes.get(p);
            String localArg = "_ca_" + p;
            // Borrowed raw pointer params need an owning temporary alive across the call!
            CppType holderT =
                    (pt instanceof CppType.HeapRef hr && hr.isRawPointer())
                            ? hr.withCapAndBorrow(
                                    hr.cap().isConst()
                                            ? Capability.CONST_SHARED
                                            : Capability.MUT_SHARED,
                                    BorrowFlavor.NONE)
                            : pt;
            if (p == restIdx) {
                String restBuilt =
                        fe.calls.buildRestContainerFromVectorExpr(
                                uctx, "_rest_items", holderT, isPackRest, line);
                uctx.emitLine(holderT.cppName() + " " + localArg + " = " + restBuilt + ";");
            } else {
                uctx.emitLine(
                        holderT.cppName()
                                + " "
                                + localArg
                                + " = "
                                + holderT.defaultInitExpr()
                                + ";");
                String bitPresent =
                        multiMask
                                ? "(_masks[" + (p >>> 6) + "] & (1ULL << " + (p & 63) + ")) == 0ULL"
                                : "(_mask & (1ULL << " + p + ")) == 0ULL";
                uctx.emitLine("if (" + bitPresent + ") {");
                uctx.indent++;
                CppVal unb =
                        fe.exprs.coercions.emitCheckedConvertFromAny(
                                uctx,
                                "_bound[" + p + "]",
                                params.get(p).checkedType(),
                                holderT,
                                "_site",
                                line);
                uctx.emitLine(localArg + " = " + unb.expr() + ";");
                uctx.indent--;
                uctx.emitLine("}");
            }
            callArgs.add(
                    holderT.equals(pt)
                            ? (pt.isTriviallyDestructible()
                                    ? localArg
                                    : "std::move(" + localArg + ")")
                            : localArg + ".get()");
        }
        callArgs.addAll(preOptMaskSuffixArgs);
        if (hasOptMask) {
            callArgs.add(multiMask ? "_masks" : "_mask");
        }
        String rawCall = targetCppFn + "(" + String.join(", ", callArgs) + ")";
        String resVar = "_cres";
        uctx.emitLine(returnType.cppName() + " " + resVar + " = " + rawCall + ";");
        CppVal retVal =
                (returnType.isTriviallyDestructible() || returnType instanceof CppType.AnyRef)
                        ? new CppVal(resVar, returnType)
                        : new CppVal("std::move(" + resVar + ")", returnType, true);
        String boxedRet = fe.exprs.boxToAnyExpr(uctx, retVal, line);
        sb.append(uctx.prologue);
        sb.append(uctx.out);
        sb.append("    return ").append(boxedRet).append(";\n");
    }

    CppVal emitFunctionRef(EmitCtx ctx, HirExpr.FunctionRef fr) {
        FunctionEntry fn = ctx.module.functions.get(fr.functionId());
        if (fn == null) {
            fe.linker.reportUnsupported(
                    fr.meta().line(), "unresolved function ref #" + fr.functionId());
            return new CppVal("babble::BabbleAny()", CppTypes.ANY);
        }
        if (!fn.hasEnv()) {
            return new CppVal(
                    "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClosure*>(&"
                            + staticClosureGlobalName(fn)
                            + ")))",
                    CppTypes.ANY_NON_NULL);
        }
        String envName = envStructName(fn);
        String label = fn.babbleName().isEmpty() ? fn.frameSymbol() : fn.babbleName();
        String tmp = ctx.nextTemp("env");
        ctx.emitLine(
                "auto* "
                        + tmp
                        + " = babble::bb_alloc_raw<"
                        + envName
                        + ">(babble::TypeIds::kClosure);");
        ctx.emitLine(tmp + "->call_fn = &" + genericTrampolineName(fn) + ";");
        ctx.emitLine(tmp + "->env_destroy = &" + envName + "_destroy;");
        ctx.emitLine(tmp + "->env_trace_mut = &" + envName + "_trace;");
        ctx.emitLine(tmp + "->env_clear_mut = &" + envName + "_clear;");
        ctx.emitLine(tmp + "->debug_name = " + CppNameMangler.formatCStringLiteral(label) + ";");
        for (HirVar cv : fn.hir().capturedVars()) {
            CppType payload = fe.linker.objects.resolveVarPayloadType(ctx.module, cv);
            String fName = envCaptureFieldName(cv);
            if (cv.cell()) {
                String cellExpr = readCurrentCellHandleExpr(ctx, cv, payload);
                ctx.emitLine(
                        "new (&"
                                + tmp
                                + "->"
                                + fName
                                + ") babble::mut_shared_ptr<babble::BabbleCell<"
                                + payload.cppName()
                                + ">>("
                                + cellExpr
                                + ");");
            } else {
                CppVal curVal = fe.exprs.readVarOrCaptureValue(ctx, cv, fr.meta());
                CppVal coerced = fe.exprs.coerce(ctx, curVal, payload, fr.meta().line());
                ctx.emitLine(
                        "new (&"
                                + tmp
                                + "->"
                                + fName
                                + ") "
                                + payload.cppName()
                                + "("
                                + coerced.expr()
                                + ");");
            }
        }
        if (fe.linker.objects.isPerEvalStaticFn(ctx.module.index, fn.fnId())) {
            String stExpr = ctx.perEvalClassValExpr;
            if (stExpr == null
                    && ctx.function != null
                    && ctx.envExpr != null
                    && fe.linker.objects.isPerEvalStaticFn(
                            ctx.function.modIdx(), ctx.function.fnId())) {
                stExpr = ctx.envExpr + "->_static_this";
            }
            if (stExpr == null && ctx.thisExpr != null && ctx.thisType != null) {
                stExpr =
                        fe.exprs.boxToAnyExpr(
                                ctx, new CppVal(ctx.thisExpr, ctx.thisType), fr.meta().line());
            }
            ctx.emitLine(
                    "new (&"
                            + tmp
                            + "->_static_this) babble::BabbleAny("
                            + (stExpr != null ? stExpr : "")
                            + ");");
        }
        return new CppVal(
                "babble::BabbleAny::adopt(reinterpret_cast<babble::BabbleObj*>(" + tmp + "))",
                CppTypes.ANY_NON_NULL);
    }

    String readCurrentCellHandleExpr(EmitCtx ctx, HirVar cv, CppType payload) {
        LocalSlot local = ctx.locals.get(cv.id());
        if (local != null && local.isCell()) {
            return local.cppName();
        }
        if (ctx.envExpr != null && ctx.function != null) {
            for (HirVar ecv : ctx.function.hir().capturedVars()) {
                if (ecv.id() == cv.id() && ecv.cell()) {
                    return ctx.envExpr + "->" + envCaptureFieldName(ecv);
                }
            }
        }
        if (ctx.ownerClass != null && ctx.thisExpr != null) {
            CaptureFieldInfo cfi = ctx.ownerClass.captureByVarId.get(cv.id());
            if (cfi != null && cfi.isCell()) {
                return ctx.thisExpr + "->" + cfi.cppName();
            }
        }
        if (ctx.ownerIface != null) {
            CaptureFieldInfo cfi = ctx.ownerIface.captureByVarId.get(cv.id());
            if (cfi != null && cfi.isCell()) {
                return "_if_env->" + cfi.cppName();
            }
        }
        if (cv.cell()) {
            LocalSlot hoisted = fe.ensureLocal(ctx, cv, payload, true);
            return hoisted.cppName();
        }
        return "babble::BabbleCell<"
                + payload.cppName()
                + ">::create("
                + payload.defaultInitExpr()
                + ", false)";
    }

    CppVal emitRecurseRef(EmitCtx ctx, HirExpr.RecurseRef rr) {
        if (ctx.function == null) {
            return new CppVal("babble::BabbleAny()", CppTypes.ANY);
        }
        if (ctx.function.hir().ownerClassId() >= 0
                && ctx.ownerClass != null
                && ctx.thisExpr != null) {
            String bmName =
                    ctx.ownerClass.structName
                            + "_bm_"
                            + ctx.function.fnId()
                            + "_"
                            + CppNameMangler.sanitize(ctx.function.hir().memberName());
            CppVal selfVal = new CppVal(ctx.thisExpr, ctx.thisType);
            String selfAny = fe.exprs.boxToAnyExpr(ctx, selfVal, rr.meta().line());
            return new CppVal(
                    "babble::BabbleAny(babble::BabbleBoundMethod::create("
                            + selfAny
                            + ", &"
                            + bmName
                            + ", "
                            + CppNameMangler.formatCStringLiteral(ctx.function.hir().memberName())
                            + "))",
                    CppTypes.ANY_NON_NULL);
        }
        if (ctx.function.hasEnv() && ctx.envExpr != null) {
            return new CppVal(
                    "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<"
                            + envStructName(ctx.function)
                            + "*>("
                            + ctx.envExpr
                            + ")))",
                    CppTypes.ANY_NON_NULL);
        }
        return new CppVal(
                "babble::BabbleAny::retain(reinterpret_cast<babble::BabbleObj*>(const_cast<babble::BabbleClosure*>(&"
                        + staticClosureGlobalName(ctx.function)
                        + ")))",
                CppTypes.ANY_NON_NULL);
    }

    void populateOverloadAltArityFromFn(
            StringBuilder sb, CppProgramLinker.ModuleEntry mod, String altExpr, HirFunction fn) {
        int req = 0;
        String[] descs = new String[fn.params().size()];
        for (int i = 0; i < fn.params().size(); i++) {
            descs[i] = fn.params().get(i).checkedType();
            if (i != fn.effectiveRestIndex() && fn.params().get(i).defaultValue() == null) {
                req++;
            }
        }
        int max = fn.effectiveRestIndex() >= 0 ? -1 : fn.params().size();
        sb.append("        ").append(altExpr).append(".min_arity = ").append(req).append(";\n");
        sb.append("        ").append(altExpr).append(".max_arity = ").append(max).append(";\n");
        sb.append("        ")
                .append(altExpr)
                .append(".match_fn = ")
                .append(buildOverloadMatchLambda(mod, descs, fn.effectiveRestIndex(), fn.line()))
                .append(";\n");
    }

    CppVal emitMakeOverloadSet(EmitCtx ctx, HirExpr.MakeOverloadSet mos) {
        String tgtsVec = ctx.nextTemp("ov_tv");
        ctx.emitLine("std::vector<babble::BabbleAny> " + tgtsVec + ";");
        for (int i = 0; i < mos.operands().size(); i++) {
            CppVal altVal = fe.exprs.eval(ctx, mos.operands().get(i));
            String altAny = fe.exprs.boxToAnyExpr(ctx, altVal, mos.meta().line());
            String opTmp = ctx.nextTemp("ov_op");
            ctx.emitLine("babble::BabbleAny " + opTmp + " = " + altAny + ";");
            ctx.emitLine(
                    "if (!"
                            + opTmp
                            + ".is_null() && "
                            + opTmp
                            + "->hdr.type_id == babble::TypeIds::kOverloadSet) { auto* _sub = reinterpret_cast<const babble::BabbleOverloadSet*>(&"
                            + opTmp
                            + "->hdr); for (int32_t _k = 0; _k < _sub->count; ++_k) "
                            + tgtsVec
                            + ".push_back(_sub->alts[_k].target); } else { "
                            + tgtsVec
                            + ".push_back(std::move("
                            + opTmp
                            + ")); }");
        }
        String sigDisp = extractOverloadDisplay(mos);
        String ovVar = ctx.nextTemp("ov");
        ctx.emitLine(
                "auto "
                        + ovVar
                        + " = babble::BabbleOverloadSet::create(static_cast<int32_t>("
                        + tgtsVec
                        + ".size()), "
                        + CppNameMangler.formatCStringLiteral(sigDisp)
                        + ");");
        ctx.emitLine(
                "for (size_t _k = 0; _k < "
                        + tgtsVec
                        + ".size(); ++_k) { "
                        + ovVar
                        + "->alts[_k].target = std::move("
                        + tgtsVec
                        + "[_k]); "
                        + ovVar
                        + "->alts[_k].min_arity = 0; "
                        + ovVar
                        + "->alts[_k].max_arity = -1; }");
        for (int i = 0; i < mos.metas().size(); i++) {
            LoweringTargets.OverloadAltMetaInfo mi = mos.metas().get(i);
            if (mi == null) continue;
            int maxArity = mi.restIndex() >= 0 ? -1 : mi.maxArity();
            ctx.emitLine("if (" + i + " < " + ovVar + "->count) {");
            ctx.indent++;
            ctx.emitLine(ovVar + "->alts[" + i + "].min_arity = " + mi.minArity() + ";");
            ctx.emitLine(ovVar + "->alts[" + i + "].max_arity = " + maxArity + ";");
            if (mi.paramDescriptors() != null && mi.paramDescriptors().length > 0) {
                ctx.emitLine(
                        ovVar
                                + "->alts["
                                + i
                                + "].match_fn = "
                                + buildOverloadMatchLambda(
                                        ctx.module,
                                        mi.paramDescriptors(),
                                        mi.restIndex(),
                                        mos.meta().line())
                                + ";");
            }
            ctx.indent--;
            ctx.emitLine("}");
        }
        return new CppVal("babble::BabbleAny(" + ovVar + ")", CppTypes.ANY_NON_NULL);
    }

    private static String extractOverloadDisplay(HirExpr.MakeOverloadSet mos) {
        String ct = mos.meta() != null ? mos.meta().checkedType() : null;
        if (ct != null) {
            int first = ct.indexOf('|');
            int last = ct.lastIndexOf('|');
            if (first > 0 && last > first) {
                return ct.substring(first + 1, last);
            }
        }
        if (!mos.metas().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (LoweringTargets.OverloadAltMetaInfo mi : mos.metas()) {
                if (mi != null && mi.display() != null) parts.add(mi.display());
            }
            if (!parts.isEmpty()) {
                return "overload (" + String.join(", ", parts) + ")";
            }
        }
        return null;
    }

    private static boolean isTopWildcardDescriptor(String d) {
        return d == null
                || d.isEmpty()
                || "any".equals(d)
                || d.startsWith("any|")
                || "nullable_any".equals(d)
                || d.startsWith("nullable_any|");
    }

    private String buildOverloadMatchLambda(
            CppProgramLinker.ModuleEntry mod, String[] paramDescs, int restIdx, int line) {
        if (paramDescs == null || paramDescs.length == 0) {
            return "nullptr";
        }
        EmitCtx ectx = new EmitCtx(mod, null, "<overload>", CppTypes.ANY);
        ectx.indent = 3;
        EmitCtx wctx = new EmitCtx(mod, null, "<overload>", CppTypes.ANY);
        wctx.indent = 3;
        List<String> exactConds = new ArrayList<>();
        List<String> wideConds = new ArrayList<>();
        boolean hasConcreteParam = false;
        int fixedEnd = restIdx >= 0 ? Math.min(restIdx, paramDescs.length) : paramDescs.length;
        for (int p = 0; p < fixedEnd; p++) {
            String d = paramDescs[p];
            if (d == null || d.isEmpty()) continue;
            if (!isTopWildcardDescriptor(d)) {
                hasConcreteParam = true;
            }
            String ec =
                    fe.exprs.coercions.descriptors.emitRuntimeDescriptorCheck(
                            ectx,
                            new CppVal(
                                    "(_nargs > " + p + " ? _args[" + p + "] : babble::BabbleAny())",
                                    CppTypes.ANY),
                            d,
                            line,
                            false);
            String wc =
                    fe.exprs.coercions.descriptors.emitRuntimeDescriptorCheck(
                            wctx,
                            new CppVal(
                                    "(_nargs > " + p + " ? _args[" + p + "] : babble::BabbleAny())",
                                    CppTypes.ANY),
                            d,
                            line,
                            true);
            exactConds.add("(_nargs <= " + p + " || (" + ec + "))");
            wideConds.add("(_nargs <= " + p + " || (" + wc + "))");
        }
        if (exactConds.isEmpty() && restIdx < 0) {
            return "nullptr";
        }
        int exactScore = hasConcreteParam ? 3 : 1;
        int wideScore = hasConcreteParam ? 2 : 1;
        StringBuilder sb = new StringBuilder();
        sb.append("[](const babble::BabbleAny* _args, int32_t _nargs) -> int {\n");
        sb.append("            (void)_args; (void)_nargs;\n");
        sb.append("            {\n").append(ectx.out);
        String eGuard = exactConds.isEmpty() ? "true" : String.join(" && ", exactConds);
        sb.append("                if (")
                .append(eGuard)
                .append(") return ")
                .append(exactScore)
                .append(";\n            }\n");
        if (wideScore != exactScore) {
            sb.append("            {\n").append(wctx.out);
            String wGuard = wideConds.isEmpty() ? "true" : String.join(" && ", wideConds);
            sb.append("                if (")
                    .append(wGuard)
                    .append(") return ")
                    .append(wideScore)
                    .append(";\n            }\n");
        }
        sb.append("            return 0;\n        }");
        return sb.toString();
    }

    CppVal emitOverloadSelect(EmitCtx ctx, HirExpr.OverloadSelect os) {
        CppVal setVal = fe.exprs.eval(ctx, os.set());
        String anyExpr = fe.exprs.boxToAnyExpr(ctx, setVal, os.meta().line());
        String tmp = ctx.nextTemp("ovs");
        int site = fe.recordSite(ctx, os.meta());
        ctx.emitLine("babble::BabbleAny " + tmp + " = " + anyExpr + ";");
        ctx.emitLine(
                "if ("
                        + tmp
                        + ".is_null()) babble::bb_throw_msg(\"java.lang.NullPointerException\", "
                        + site
                        + "u);");
        String res = ctx.nextTemp("ov_sel");
        ctx.emitLine("babble::BabbleAny " + res + " = " + tmp + ";");
        if (os.exactSet()) {
            ctx.emitLine("if (" + tmp + "->hdr.type_id == babble::TypeIds::kOverloadSet) {");
            ctx.indent++;
            ctx.emitLine(
                    "auto* _s = reinterpret_cast<const babble::BabbleOverloadSet*>(&"
                            + tmp
                            + "->hdr);");
            ctx.emitLine(
                    "if ("
                            + os.index()
                            + " >= 0 && "
                            + os.index()
                            + " < _s->count) "
                            + res
                            + " = _s->alts["
                            + os.index()
                            + "].target;");
            ctx.indent--;
            ctx.emitLine("}");
        }
        return new CppVal(res, CppTypes.ANY_NON_NULL);
    }

    CppVal emitOverloadDispatch(EmitCtx ctx, HirExpr.OverloadDispatch od) {
        CppType resType = CppTypes.fromMeta(od.meta(), fe.linker.objects);
        String resVar = ctx.nextTemp("ovd_res");
        ctx.emitLine(resType.cppName() + " " + resVar + " = " + resType.defaultInitExpr() + ";");
        CppVal calleeVal = fe.exprs.eval(ctx, od.callee());
        String calleeAny = ctx.nextTemp("ovd_cal");
        ctx.emitLine(
                "babble::BabbleAny "
                        + calleeAny
                        + " = "
                        + fe.exprs.boxToAnyExpr(ctx, calleeVal, od.meta().line())
                        + ";");

        List<CppVal> argVals = new ArrayList<>(od.args().size());
        for (HirExpr a : od.args()) {
            CppVal av = fe.exprs.eval(ctx, a);
            String aTmp = ctx.nextTemp("ovd_a");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + aTmp
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, av, od.meta().line())
                            + ";");
            argVals.add(new CppVal(aTmp, CppTypes.ANY));
        }

        int site = fe.recordSite(ctx, od.meta());
        int openElses = 0;
        for (HirExpr.OverloadBranch br : od.branches()) {
            List<String> conds = new ArrayList<>();
            for (LoweringTargets.OverloadSplitCheck chk : br.checks()) {
                if (chk.argIndex() < 0 || chk.argIndex() >= argVals.size()) continue;
                CppVal av = argVals.get(chk.argIndex());
                if (chk.isNull()) {
                    conds.add(fe.exprs.emitIsNullExpr(av));
                } else {
                    List<String> alts = new ArrayList<>();
                    for (String desc : chk.descriptors()) {
                        alts.add(
                                "("
                                        + fe.exprs.emitDescriptorTestExpr(
                                                ctx,
                                                av,
                                                null,
                                                null,
                                                List.of(),
                                                desc,
                                                od.meta().line())
                                        + ")");
                    }
                    if (!alts.isEmpty()) {
                        conds.add("(" + String.join(" && ", alts) + ")");
                    }
                }
            }
            String guard = conds.isEmpty() ? "true" : String.join(" && ", conds);
            ctx.emitLine("if (" + guard + ") {");
            ctx.indent++;
            List<CppVal> branchArgVals =
                    adaptBranchArgs(ctx, argVals, br.binding(), site, od.meta().line());
            if (br.directFunctionId() >= 0
                    && ctx.module.functions.containsKey(br.directFunctionId())
                    && CppHirPredicates.canSynthesizeStackEnv(
                            ctx,
                            fe.linker.objects,
                            ctx.module.functions.get(br.directFunctionId()),
                            null)) {
                FunctionEntry target = ctx.module.functions.get(br.directFunctionId());
                CppCallAndCoreEmitter.BoundCall bound =
                        fe.calls.bindEvaluatedArgsWithOptMask(
                                ctx,
                                target.hir().params(),
                                target.paramTypes(),
                                target.hir().effectiveRestIndex(),
                                target.hir().packRestIndex() >= 0,
                                target.hasOptMask(),
                                branchArgVals,
                                br.binding(),
                                od.meta().line());
                CppVal callRes = fe.calls.emitFunctionInvocation(ctx, target, bound, od.meta());
                CppVal coerced = fe.exprs.coerce(ctx, callRes, resType, od.meta().line());
                ctx.emitLine(resVar + " = " + coerced.expr() + ";");
            } else {
                String targetAny = ctx.nextTemp("ov_tgt");
                ctx.emitLine("babble::BabbleAny " + targetAny + " = " + calleeAny + ";");
                if (br.exactSet() && br.altIndex() >= 0) {
                    ctx.emitLine(
                            "if (!"
                                    + calleeAny
                                    + ".is_null() && "
                                    + calleeAny
                                    + "->hdr.type_id == babble::TypeIds::kOverloadSet) {");
                    ctx.indent++;
                    ctx.emitLine(
                            "auto* _s = reinterpret_cast<const babble::BabbleOverloadSet*>(&"
                                    + calleeAny
                                    + "->hdr);");
                    ctx.emitLine(
                            "if ("
                                    + br.altIndex()
                                    + " < _s->count) "
                                    + targetAny
                                    + " = _s->alts["
                                    + br.altIndex()
                                    + "].target;");
                    ctx.indent--;
                    ctx.emitLine("}");
                }
                CppVal dynRes =
                        fe.calls.emitInvokeAnyValues(
                                ctx, targetAny, branchArgVals, br.binding(), od.meta());
                CppVal coerced = fe.exprs.coerce(ctx, dynRes, resType, od.meta().line());
                ctx.emitLine(resVar + " = " + coerced.expr() + ";");
            }
            ctx.indent--;
            ctx.emitLine("} else {");
            ctx.indent++;
            openElses++;
        }
        ctx.emitLine("babble::bb_throw_msg(\"No matching overload alternative\", " + site + "u);");
        for (int i = 0; i < openElses; i++) {
            ctx.indent--;
            ctx.emitLine("}");
        }
        return CppFunctionEmitter.rvalueTemp(resVar, resType);
    }

    private List<CppVal> adaptBranchArgs(
            EmitCtx ctx,
            List<CppVal> argVals,
            LoweringTargets.ArgumentBinding binding,
            int site,
            int line) {
        if (binding == null) return argVals;
        List<CppVal> out = null;
        for (int i = 0; i < argVals.size(); i++) {
            LoweringTargets.SpreadAdapt adapt = binding.adaptForArg(i);
            if (adapt != null
                    && adapt.kind() != LoweringTargets.SpreadKind.NONE
                    && adapt.kind() != LoweringTargets.SpreadKind.AS_IS) {
                if (out == null) out = new ArrayList<>(argVals);
                out.set(i, applySpreadAdapt(ctx, argVals.get(i), adapt, CppTypes.ANY, site, line));
            }
        }
        return out != null ? out : argVals;
    }

    CppVal emitSpreadAdapt(EmitCtx ctx, HirExpr.SpreadAdapt sa) {
        CppVal v = fe.exprs.eval(ctx, sa.value());
        int site = fe.recordSite(ctx, sa.meta());
        CppType metaTarget = CppTypes.fromMeta(sa.meta(), fe.linker.objects);
        return applySpreadAdapt(ctx, v, sa.adapt(), metaTarget, site, sa.meta().line());
    }

    private CppVal applySpreadAdapt(
            EmitCtx ctx,
            CppVal v,
            LoweringTargets.SpreadAdapt adapt,
            CppType metaTarget,
            int site,
            int line) {
        if (adapt == null
                || adapt.kind() == LoweringTargets.SpreadKind.NONE
                || adapt.kind() == LoweringTargets.SpreadKind.AS_IS) {
            return v;
        }
        String anyExpr = fe.exprs.boxToAnyExpr(ctx, v, line);
        return switch (adapt.kind()) {
            case TO_LIST_BORROWED, TO_LIST_COPY, TO_ITERABLE -> {
                String lst = ctx.nextTemp("sp_lst");
                ctx.emitLine("auto " + lst + " = babble::BabbleList::create(4);");
                ctx.emitLine(
                        "for (auto& _it : babble::bb_to_any_vec("
                                + anyExpr
                                + ", "
                                + site
                                + "u)) "
                                + lst
                                + "->add(std::move(_it));");
                yield new CppVal(
                        "babble::mut_shared_ptr<babble::BabbleList>(std::move(" + lst + "))",
                        CppType.HeapRef.coreObj(
                                22,
                                "babble::BabbleList",
                                Capability.MUT_SHARED,
                                BorrowFlavor.NONE,
                                false,
                                false,
                                false));
            }
            case TO_ARRAY -> {
                CppType targetArrT = metaTarget;
                if ((targetArrT instanceof CppType.UnitType || targetArrT instanceof CppType.AnyRef)
                        && adapt.arrayComponentType() != null
                        && adapt.arrayComponentType().isPrimitive()) {
                    Class<?> ct = adapt.arrayComponentType();
                    org.babblelang.analysis.model.PrimitiveKind pk =
                            ct == byte.class
                                    ? org.babblelang.analysis.model.PrimitiveKind.BYTE
                                    : (ct == short.class
                                            ? org.babblelang.analysis.model.PrimitiveKind.SHORT
                                            : (ct == int.class
                                                    ? org.babblelang.analysis.model.PrimitiveKind
                                                            .INT
                                                    : (ct == long.class
                                                            ? org.babblelang.analysis.model
                                                                    .PrimitiveKind.LONG
                                                            : (ct == float.class
                                                                    ? org.babblelang.analysis.model
                                                                            .PrimitiveKind.FLOAT
                                                                    : (ct == double.class
                                                                            ? org.babblelang
                                                                                    .analysis.model
                                                                                    .PrimitiveKind
                                                                                    .DOUBLE
                                                                            : (ct == boolean.class
                                                                                    ? org.babblelang
                                                                                            .analysis
                                                                                            .model
                                                                                            .PrimitiveKind
                                                                                            .BOOL
                                                                                    : org.babblelang
                                                                                            .analysis
                                                                                            .model
                                                                                            .PrimitiveKind
                                                                                            .CHAR))))));
                    targetArrT =
                            CppType.HeapRef.primArray(
                                    pk, Capability.MUT_UNIQUE, BorrowFlavor.NONE, false);
                }
                if ((targetArrT instanceof CppType.UnitType || targetArrT instanceof CppType.AnyRef)
                        && adapt.arrayComponentNominalDesc() != null) {
                    CppType parsed =
                            CppTypes.parseJvmDescriptor(
                                    "[" + adapt.arrayComponentNominalDesc(),
                                    false,
                                    fe.linker.objects,
                                    Capability.MUT_UNIQUE,
                                    BorrowFlavor.NONE);
                    if (parsed != null && !(parsed instanceof CppType.UnitType)) {
                        targetArrT = parsed;
                    }
                }
                if ((targetArrT instanceof CppType.UnitType || targetArrT instanceof CppType.AnyRef)
                        && adapt.arrayComponentType() != null) {
                    targetArrT =
                            CppType.HeapRef.refArray(
                                    Capability.MUT_UNIQUE, BorrowFlavor.NONE, false);
                }
                yield fe.members.buildArrayFromIterableAnyExpr(
                        ctx, anyExpr, targetArrT, site, line);
            }
            default -> v;
        };
    }
}
