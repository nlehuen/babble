package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.PortabilityChecker;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;

/**
 * Links a static graph of {@link HirModule}s into a single restricted-C++17 translation unit
 * ({@code BIP050-I1}, {@code BIP050-I2}).
 */
public final class CppProgramLinker {

    public record ModuleInput(
            String key,
            String displayName,
            HirModule hir,
            Map<String, String> staticImports,
            String sourceText) {
        public ModuleInput {
            staticImports = staticImports != null ? Map.copyOf(staticImports) : Map.of();
        }
    }

    public record LinkResult(
            boolean ok, List<PortabilityChecker.Diagnostic> errors, CppModuleModel model) {}

    record FunctionEntry(
            int modIdx,
            String modDisplayName,
            int fnId,
            String babbleName,
            String frameSymbol,
            String cppName,
            CppType returnType,
            List<CppType> paramTypes,
            boolean hasEnv,
            boolean hasOptMask,
            boolean nothrow,
            HirFunction hir) {
        FunctionEntry withNothrow(boolean nextNothrow) {
            return nothrow == nextNothrow
                    ? this
                    : new FunctionEntry(
                            modIdx,
                            modDisplayName,
                            fnId,
                            babbleName,
                            frameSymbol,
                            cppName,
                            returnType,
                            paramTypes,
                            hasEnv,
                            hasOptMask,
                            nextNothrow,
                            hir);
        }
    }

    record GlobalEntry(
            int modIdx, String name, String cppName, CppType type, boolean definitelyDefined) {}

    static final class ModuleEntry {
        final int index;
        final ModuleInput input;
        final String initCppName;
        final String moduleValName;
        final Map<String, GlobalEntry> globals = new LinkedHashMap<>();
        final Map<Integer, FunctionEntry> functions = new LinkedHashMap<>();
        final Map<String, Integer> topLevelFnBindings = new HashMap<>();
        final Map<String, ClassInfo> topLevelClassBindings = new HashMap<>();
        final Map<String, IfaceInfo> topLevelIfaceBindings = new HashMap<>();
        final Map<String, Integer> staticImportTargets = new HashMap<>();
        final Map<Integer, PrimitiveKind> inferredOptVars = new HashMap<>();
        final Map<Integer, CppType> inferredVarTypes = new HashMap<>();
        final Set<Integer> nullableVarIds = new HashSet<>();
        final Map<Integer, Integer> localFnAliasVars = new HashMap<>();
        final Map<Integer, ClassInfo> localClassAliasVars = new HashMap<>();
        final Map<Integer, String> localBuiltinAliasVars = new HashMap<>();
        final Set<String> reassignedGlobalNames = new HashSet<>();
        final Set<String> innerNamespaceDefNames = new HashSet<>();
        Capability activeThisCap;

        ModuleEntry(int index, ModuleInput input) {
            this.index = index;
            this.input = input;
            this.initCppName = CppNameMangler.moduleInitName(index);
            this.moduleValName = "g_modval_m" + index;
        }
    }

    final NativeCompileOptions options;
    final CppSiteTable siteTable;
    final CppObjectModel objects;
    final CppFfiEmitter ffi = new CppFfiEmitter();
    final List<ModuleEntry> modules = new ArrayList<>();
    final Map<String, Integer> moduleIndexByKey = new HashMap<>();
    final Map<String, Integer> stringPool = new LinkedHashMap<>();
    final List<PortabilityChecker.Diagnostic> errors = new ArrayList<>();

    private CppProgramLinker(NativeCompileOptions options) {
        this.options = options;
        this.siteTable = new CppSiteTable(options.debug());
        this.objects = new CppObjectModel("rc".equals(options.gc()));
    }

    public static LinkResult link(List<ModuleInput> inputs, NativeCompileOptions options) {
        List<PortabilityChecker.ModuleInput> portInputs =
                inputs.stream()
                        .map(m ->
                                new PortabilityChecker.ModuleInput(
                                        m.hir(), m.staticImports().keySet()))
                        .toList();
        List<PortabilityChecker.Diagnostic> portErrors =
                PortabilityChecker.checkInputs(portInputs, options.target());
        if (!portErrors.isEmpty()) {
            return new LinkResult(false, portErrors, null);
        }
        CppProgramLinker linker = new CppProgramLinker(options);
        return linker.run(inputs);
    }

    void reportUnsupported(int line, String detail) {
        errors.add(
                new PortabilityChecker.Diagnostic(
                        Math.max(0, line), "Not yet supported in BIP050-I2: " + detail, "native"));
    }

    String internStringExpr(String value) {
        int idx = stringPool.computeIfAbsent(value, k -> stringPool.size());
        return "babble::RcStr::immortal(kStrLit_" + idx + ".as_str())";
    }

    ModuleEntry findExternalModule(ModuleEntry caller, String moduleKey, String moduleName) {
        Integer targetModIdx = moduleKey != null ? moduleIndexByKey.get(moduleKey) : null;
        if (targetModIdx == null && moduleName != null && caller != null) {
            targetModIdx = caller.staticImportTargets.get(moduleName);
        }
        if (targetModIdx == null) {
            for (ModuleEntry me : modules) {
                if ((moduleKey != null && moduleKey.equals(me.input.key()))
                        || (moduleName != null && moduleName.equals(me.input.displayName()))) {
                    targetModIdx = me.index;
                    break;
                }
            }
        }
        if (targetModIdx == null || targetModIdx < 0 || targetModIdx >= modules.size()) {
            return null;
        }
        return modules.get(targetModIdx);
    }

    FunctionEntry resolveExternalFunction(
            ModuleEntry caller,
            String moduleKey,
            String moduleName,
            String exportName,
            int targetFnId) {
        ModuleEntry target = findExternalModule(caller, moduleKey, moduleName);
        if (target == null) {
            return null;
        }
        if (targetFnId >= 0 && target.functions.containsKey(targetFnId)) {
            return target.functions.get(targetFnId);
        }
        Integer fnId = target.topLevelFnBindings.get(exportName);
        if (fnId != null) {
            return target.functions.get(fnId);
        }
        for (FunctionEntry fe : target.functions.values()) {
            if (exportName.equals(fe.babbleName())) {
                return fe;
            }
        }
        return null;
    }

    FunctionEntry resolveExternalStaticOrTopFunction(
            ModuleEntry caller, LoweringTargets.ExportedFunctionTarget ext) {
        if (ext == null) return null;
        if (ext.isStaticMethod() && ext.staticOwnerTypeId() != null) {
            ClassInfo ci = objects.classByTypeId(ext.staticOwnerTypeId());
            if (ci != null) {
                if (ext.targetFunctionId() >= 0
                        && ci.mod.functions.containsKey(ext.targetFunctionId())) {
                    return ci.mod.functions.get(ext.targetFunctionId());
                }
                for (FunctionEntry fe : ci.mod.functions.values()) {
                    if (ext.staticMemberName() != null
                            && ext.staticMemberName().equals(fe.babbleName())) {
                        return fe;
                    }
                }
            }
            IfaceInfo ii = objects.ifaceByTypeId(ext.staticOwnerTypeId());
            if (ii != null) {
                if (ext.targetFunctionId() >= 0
                        && ii.mod.functions.containsKey(ext.targetFunctionId())) {
                    return ii.mod.functions.get(ext.targetFunctionId());
                }
                for (FunctionEntry fe : ii.mod.functions.values()) {
                    if (ext.staticMemberName() != null
                            && ext.staticMemberName().equals(fe.babbleName())) {
                        return fe;
                    }
                }
            }
        }
        return resolveExternalFunction(
                caller,
                ext.moduleKey(),
                ext.moduleName(),
                ext.exportName(),
                ext.targetFunctionId());
    }

    private LinkResult run(List<ModuleInput> inputs) {
        for (int i = 0; i < inputs.size(); i++) {
            ModuleInput mi = inputs.get(i);
            ModuleEntry me = new ModuleEntry(i, mi);
            modules.add(me);
            moduleIndexByKey.put(mi.key(), i);
        }
        for (ModuleEntry me : modules) {
            for (Map.Entry<String, String> imp : me.input.staticImports().entrySet()) {
                Integer targetIdx = moduleIndexByKey.get(imp.getValue());
                if (targetIdx != null) {
                    me.staticImportTargets.put(imp.getKey(), targetIdx);
                }
            }
        }

        // Phase 1: Closed-world class/record/interface/enum ID discovery & field/$ITable slot types
        objects.discoverAll(modules);
        objects.preResolveFieldAndSlotTypes();

        // Phase 2a: Pre-scan namespace/reassignments, cross-module type aliases, and static defs
        for (ModuleEntry me : modules) {
            CppModuleTypeResolver.preScanNamespaceAndReassignments(me);
        }
        CppModuleTypeResolver.discoverAllTopLevelBindings(this);
        objects.refineImmutableStaticFieldTypes();

        // Phase 2b: Pre-scan module variables, globals, and functions using closed-world resolver
        for (ModuleEntry me : modules) {
            discoverModuleGlobalsAndVars(me);
        }
        for (ModuleEntry me : modules) {
            discoverModuleFunctions(me);
        }
        // Phase 3: Finalize closure/class captures, constructors, and cross-module C++ noexcept
        objects.resolveCapturesAndConstructors();
        CppPodRecordPlanner.refineCrossModuleNothrowFunctions(this);
        CppNoGcChecker.check(this);

        if (!errors.isEmpty()) {
            return new LinkResult(false, List.copyOf(errors), null);
        }

        CppFunctionEmitter fnEmitter = new CppFunctionEmitter(this);

        // Emit all structs, closure envs, forward decls, object runtime hooks, functions & inits
        StringBuilder structSb = new StringBuilder(2048);
        StringBuilder declSb = new StringBuilder(2048);
        StringBuilder runtimeDefSb = new StringBuilder(4096);
        StringBuilder typeTableSb = new StringBuilder(1024);

        objects.emitStructsAndGlobals(structSb);
        ffi.registerModules(modules);
        ffi.emitExternCDeclarations(declSb);
        fnEmitter.closures.emitClosureEnvStructsAndForwardDecls(structSb, declSb);
        fnEmitter.objectRuntime.emitForwardDeclarations(declSb);

        List<CppModuleModel.RenderedFunc> renderedFuncs = new ArrayList<>();
        List<CppModuleModel.RenderedInit> renderedInits = new ArrayList<>();
        for (ModuleEntry me : modules) {
            for (FunctionEntry fe : me.functions.values()) {
                renderedFuncs.add(fnEmitter.emitFunction(me, fe));
            }
            renderedInits.add(fnEmitter.emitModuleInit(me));
        }
        fnEmitter.closures.emitClosureTrampolinesAndSingletons(runtimeDefSb);
        fnEmitter.objectRuntime.emitAllDefinitions(declSb, runtimeDefSb, typeTableSb);
        emitModuleValSingletons(declSb, runtimeDefSb);

        if (!errors.isEmpty()) {
            return new LinkResult(false, List.copyOf(errors), null);
        }

        String canonicalBody =
                CppTranslationUnitAssembler.assembleCanonicalBody(
                        this, structSb, renderedFuncs, renderedInits);
        String fullTu =
                CppTranslationUnitAssembler.assembleFullTranslationUnit(
                        this,
                        structSb,
                        declSb,
                        runtimeDefSb,
                        typeTableSb,
                        renderedFuncs,
                        renderedInits);
        return new LinkResult(
                true,
                List.of(),
                new CppModuleModel(fullTu, canonicalBody, renderedFuncs, renderedInits));
    }

    private void discoverModuleGlobalsAndVars(ModuleEntry me) {
        HirModule hir = me.input.hir();
        for (HirExpr stmt : hir.topLevelStatements()) {
            discoverTopLevelDefs(me, hir, stmt);
        }
        for (String name : hir.topLevelDeclaredNames()) {
            me.globals.putIfAbsent(
                    name,
                    new GlobalEntry(
                            me.index,
                            name,
                            CppNameMangler.moduleGlobalName(me.index, name),
                            CppTypes.ANY,
                            false));
        }
        for (String exp : hir.exports()) {
            me.globals.putIfAbsent(
                    exp,
                    new GlobalEntry(
                            me.index,
                            exp,
                            CppNameMangler.moduleGlobalName(me.index, exp),
                            CppTypes.ANY,
                            false));
        }
        scanModuleVars(me, hir);
    }

    private void discoverTopLevelDefs(ModuleEntry me, HirModule hir, HirExpr stmt) {
        if (stmt == null) return;
        if (stmt instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
            for (HirExpr s : b.statements()) {
                discoverTopLevelDefs(me, hir, s);
            }
            return;
        }
        if (stmt instanceof HirExpr.Literally l) {
            discoverTopLevelDefs(me, hir, l.body());
            return;
        }
        if (stmt instanceof HirExpr.Def d && d.var() == null) {
            HirExpr rawVal = d.value() != null ? unwrapZeroCost(d.value()) : null;
            CppType gType;
            if (d.value() instanceof HirExpr.FunctionRef
                    || (rawVal instanceof HirExpr.ClassExpr ce
                            && !objects.classInModule(me.index, ce.classId()).hir.isObject())
                    || rawVal instanceof HirExpr.InterfaceExpr
                    || me.topLevelFnBindings.containsKey(d.name())
                    || me.topLevelClassBindings.containsKey(d.name())
                    || me.topLevelIfaceBindings.containsKey(d.name())) {
                gType = CppTypes.ANY;
            } else {
                gType =
                        d.value() != null
                                ? CppTypes.fromExpr(d.value(), objects.forModule(me))
                                : CppTypes.ANY;
                if (gType instanceof CppType.UnitType) {
                    gType = CppTypes.ANY;
                }
                if (gType instanceof CppType.HeapRef hr) {
                    if (hr.isUniquePtr()
                            || (!hr.cap().isBorrowed() && hr.isRawPointer())
                            || (hr.cap().isBorrowed() && hr.copyableValue())) {
                        gType =
                                hr.withCapAndBorrow(
                                        hr.cap().isConst()
                                                ? Capability.CONST_SHARED
                                                : Capability.MUT_SHARED,
                                        BorrowFlavor.NONE);
                    } else if (hr.isRawPointer()) {
                        gType = hr.withCapAndBorrow(hr.cap(), BorrowFlavor.LOAN);
                    }
                }
            }
            // If `d.name()` is re-defined or conditionally defined across multiple top-level defs,
            // widen mismatched types to `BabbleAny`.
            GlobalEntry existing = me.globals.get(d.name());
            if (existing != null && !existing.type().equals(gType)) {
                gType = CppTypes.ANY;
            }
            me.globals.put(
                    d.name(),
                    new GlobalEntry(
                            me.index,
                            d.name(),
                            CppNameMangler.moduleGlobalName(me.index, d.name()),
                            gType,
                            false));
        }
    }

    private void discoverModuleFunctions(ModuleEntry me) {
        HirModule hir = me.input.hir();
        Map<Integer, String> boundFnNames = new HashMap<>();
        for (HirExpr stmt : hir.topLevelStatements()) {
            if (stmt instanceof HirExpr.Def d
                    && d.var() == null
                    && d.value() instanceof HirExpr.FunctionRef fr) {
                boundFnNames.putIfAbsent(fr.functionId(), d.name());
            }
        }

        Map<Integer, String> staticOwnerNames = new HashMap<>();
        for (HirClass hc : hir.classes().values()) {
            if (hc.staticBlock() != null) {
                java.util.Set<Integer> fnIds = new java.util.HashSet<>();
                CppHirPredicates.collectStaticFnIds(hc.staticBlock().body(), fnIds);
                for (int fnId : fnIds) staticOwnerNames.put(fnId, hc.displayName());
            }
        }
        for (HirInterface hi : hir.interfaces().values()) {
            if (hi.staticBlock() != null) {
                java.util.Set<Integer> fnIds = new java.util.HashSet<>();
                CppHirPredicates.collectStaticFnIds(hi.staticBlock().body(), fnIds);
                for (int fnId : fnIds) staticOwnerNames.put(fnId, hi.displayName());
            }
        }
        Map<Integer, String> defaultIfaceOwnerNames = new HashMap<>();
        for (HirInterface hi : hir.interfaces().values()) {
            for (int fnId : hi.defaultFunctionIds().values()) {
                defaultIfaceOwnerNames.put(fnId, hi.displayName());
            }
            for (List<Integer> fnIds : hi.defaultOverloadFunctionIds().values()) {
                for (int fnId : fnIds) defaultIfaceOwnerNames.put(fnId, hi.displayName());
            }
        }

        java.util.Set<Integer> cxxNothrowIds =
                CppHirPredicates.computeCxxNothrowFunctionIds(hir, me.globals.keySet());
        for (HirFunction fn : hir.functions().values()) {
            String bName =
                    fn.name() != null && !fn.name().isEmpty()
                            ? fn.name()
                            : (fn.memberName() != null && !fn.memberName().isEmpty()
                                    ? fn.memberName()
                                    : boundFnNames.get(fn.id()));
            String ownerDisp = null;
            if (fn.ownerClassId() >= 0) {
                HirClass oc = hir.classes().get(fn.ownerClassId());
                if (oc != null) ownerDisp = oc.displayName();
            } else if (fn.isInterfaceDefault()) {
                ownerDisp = defaultIfaceOwnerNames.get(fn.id());
            }
            String frameSym =
                    CppHirPredicates.computeFrameSymbol(
                            me.input.displayName(),
                            fn,
                            bName,
                            ownerDisp,
                            staticOwnerNames.get(fn.id()));
            String cppName = CppNameMangler.functionCppName(me.index, fn.id(), bName);
            CppType retType = CppTypes.fromFunctionReturn(fn, objects.forModule(me));
            if (retType instanceof CppType.Unsupported u) {
                reportUnsupported(fn.line(), "return " + u.reason());
                continue;
            }

            boolean hasSelfTail = CppHirPredicates.containsSelfTailCall(fn.body());
            List<CppType> paramTypes = new ArrayList<>(fn.params().size());
            int restIdx = fn.effectiveRestIndex();
            for (int i = 0; i < fn.params().size(); i++) {
                HirParam p = fn.params().get(i);
                boolean allowNull =
                        (p.defaultValue() != null
                                        && !CppTypes.exprGuaranteesNonNull(
                                                p.defaultValue(), objects.forModule(me)))
                                || (p.var() != null && me.nullableVarIds.contains(p.var().id()));
                CppType pt;
                if (i == restIdx && fn.packRestIndex() >= 0) {
                    pt =
                            CppType.HeapRef.coreObj(
                                    20,
                                    "babble::BabbleTuple",
                                    Capability.CONST_SHARED,
                                    BorrowFlavor.NONE,
                                    false,
                                    true,
                                    true);
                } else {
                    pt = CppTypes.fromParam(p, objects, allowNull);
                }
                if ((pt instanceof CppType.UnitType || pt instanceof CppType.AnyRef)
                        && p.var() != null
                        && me.inferredOptVars.containsKey(p.var().id())
                        && p.checkedType() == null) {
                    pt = new CppType.OptScalar(me.inferredOptVars.get(p.var().id()));
                }
                // Self-tail-call loops jump backward across loop-local smart pointers before the
                // next iteration starts (`goto _bb_tail_entry;`), so borrowed heap parameters use
                // `loan_ptr` (`0` RC ops on initial borrow entry, ownership-retaining on `recurse`
                // of a loop-local allocation).
                if (hasSelfTail && pt instanceof CppType.HeapRef hr && hr.isRawPointer()) {
                    pt = hr.withCapAndBorrow(hr.cap(), BorrowFlavor.LOAN);
                }
                if (p.var() != null) {
                    if (hasSelfTail && pt instanceof CppType.HeapRef hr && hr.isLoanPtr()) {
                        me.inferredVarTypes.put(
                                p.var().id(), allowNull ? CppTypes.makeNullable(pt, objects) : pt);
                    } else if (allowNull) {
                        final CppType finalPt = pt;
                        me.inferredVarTypes.compute(
                                p.var().id(),
                                (id, cur) ->
                                        cur != null
                                                ? CppTypes.makeNullable(cur, objects)
                                                : finalPt);
                    } else {
                        me.inferredVarTypes.putIfAbsent(p.var().id(), pt);
                    }
                }
                paramTypes.add(pt);
            }
            boolean hasEnv =
                    (!fn.capturedVars().isEmpty() || objects.isPerEvalStaticFn(me.index, fn.id()))
                            && fn.ownerClassId() < 0
                            && !fn.isInterfaceDefault();
            boolean hasOptMask = fn.params().stream().anyMatch(p -> p.defaultValue() != null);
            boolean nothrow = cxxNothrowIds.contains(fn.id());
            me.functions.put(
                    fn.id(),
                    new FunctionEntry(
                            me.index,
                            me.input.displayName(),
                            fn.id(),
                            bName != null ? bName : "",
                            frameSym,
                            cppName,
                            retType,
                            List.copyOf(paramTypes),
                            hasEnv,
                            hasOptMask,
                            nothrow,
                            fn));
        }
    }

    private void emitModuleValSingletons(StringBuilder declSb, StringBuilder defSb) {
        for (ModuleEntry me : modules) {
            String expGetFn = "m" + me.index + "_export_get";
            declSb.append("extern const babble::BabbleModuleVal ")
                    .append(me.moduleValName)
                    .append(";\n");
            defSb.append("static babble::BabbleAny ")
                    .append(expGetFn)
                    .append("(const char* member, uint32_t site) {\n");
            defSb.append("    ").append(me.initCppName).append("();\n");
            for (String exp : me.input.hir().exports()) {
                GlobalEntry ge = me.globals.get(exp);
                if (ge == null) continue;
                defSb.append("    if (std::strcmp(member, ")
                        .append(CppNameMangler.formatCStringLiteral(exp))
                        .append(") == 0) {\n");
                CppFunctionEmitter.EmitCtx dummy =
                        new CppFunctionEmitter.EmitCtx(
                                me, null, me.input.displayName(), CppTypes.ANY);
                CppFunctionEmitter tmpFe = new CppFunctionEmitter(this);
                String boxed =
                        tmpFe.exprs.boxToAnyExpr(
                                dummy, new CppFunctionEmitter.CppVal(ge.cppName(), ge.type()), 0);
                defSb.append(dummy.out);
                defSb.append("        return ").append(boxed).append(";\n    }\n");
            }
            defSb.append(
                            "    babble::bb_throw_str(babble::bb_concat(babble::RcStr::from_cstr(\"No such export: \"), babble::bb_concat(babble::RcStr::from_cstr(member), babble::RcStr::from_cstr(")
                    .append(CppNameMangler.formatCStringLiteral(" in " + me.input.displayName()))
                    .append("))), site);\n}\n\n");

            defSb.append("const babble::BabbleModuleVal ")
                    .append(me.moduleValName)
                    .append(" = {{babble::kImmortalRc, 0, babble::TypeIds::kModuleVal}, ")
                    .append(CppNameMangler.formatCStringLiteral(me.input.displayName()))
                    .append(", &")
                    .append(expGetFn)
                    .append("};\n\n");
        }
    }

    private void scanModuleVars(ModuleEntry me, HirModule hir) {
        for (HirExpr e : hir.topLevelStatements()) {
            scanExprVars(me, hir, e);
        }
        for (HirFunction fn : hir.functions().values()) {
            int restIdx = fn.effectiveRestIndex();
            for (int i = 0; i < fn.params().size(); i++) {
                HirParam p = fn.params().get(i);
                if (p.defaultValue() != null) scanExprVars(me, hir, p.defaultValue());
                if (p.var() != null) {
                    boolean allowNull =
                            (p.defaultValue() != null
                                            && !CppTypes.exprGuaranteesNonNull(
                                                    p.defaultValue(), objects.forModule(me)))
                                    || me.nullableVarIds.contains(p.var().id());
                    CppType pt =
                            (i == restIdx && fn.packRestIndex() >= 0)
                                    ? CppType.HeapRef.coreObj(
                                            20,
                                            "babble::BabbleTuple",
                                            Capability.CONST_SHARED,
                                            BorrowFlavor.NONE,
                                            false,
                                            true,
                                            true)
                                    : CppTypes.fromParam(p, objects, allowNull);
                    if (CppExprTypeResolver.isConcreteType(pt)) {
                        me.inferredVarTypes.putIfAbsent(p.var().id(), pt);
                    }
                }
            }
            Capability prevThisCap = me.activeThisCap;
            if (fn.ownerClassId() >= 0) {
                Capability rc = fn.receiverCapability();
                me.activeThisCap =
                        rc.isUnique()
                                ? (rc.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED)
                                : rc;
            }
            try {
                for (HirExpr e : fn.body()) {
                    scanExprVars(me, hir, e);
                }
            } finally {
                me.activeThisCap = prevThisCap;
            }
        }
        for (HirClass hc : hir.classes().values()) {
            for (HirParam p : hc.params()) {
                if (p.var() != null) {
                    me.inferredVarTypes.putIfAbsent(
                            p.var().id(), CppTypes.fromParam(p, objects, true));
                }
                if (p.defaultValue() != null) scanExprVars(me, hir, p.defaultValue());
            }
            for (HirExpr e : hc.body()) scanExprVars(me, hir, e);
            for (HirConstructor ctor : hc.constructors()) {
                for (HirParam p : ctor.params()) {
                    if (p.var() != null) {
                        me.inferredVarTypes.putIfAbsent(
                                p.var().id(), CppTypes.fromParam(p, objects, true));
                    }
                    if (p.defaultValue() != null) scanExprVars(me, hir, p.defaultValue());
                }
                for (HirExpr e : ctor.preDelegateBody()) scanExprVars(me, hir, e);
                for (var a : ctor.delegateArgs()) scanExprVars(me, hir, a.value());
                for (HirExpr e : ctor.body()) scanExprVars(me, hir, e);
            }
            if (hc.staticBlock() != null) {
                for (HirExpr e : hc.staticBlock().body()) scanExprVars(me, hir, e);
            }
        }
        for (HirInterface hi : hir.interfaces().values()) {
            for (HirExpr e : hi.body()) scanExprVars(me, hir, e);
            if (hi.staticBlock() != null) {
                for (HirExpr e : hi.staticBlock().body()) scanExprVars(me, hir, e);
            }
        }
    }

    private static HirExpr unwrapZeroCost(HirExpr e) {
        while (true) {
            if (e instanceof HirExpr.Narrow n) e = n.operand();
            else if (e instanceof HirExpr.Move m) e = m.operand();
            else if (e instanceof HirExpr.Freeze f) e = f.operand();
            else if (e instanceof HirExpr.TypeApply t) e = t.inner();
            else if (e instanceof HirExpr.Literally l) e = l.body();
            else if (e instanceof HirExpr.Convert cv
                    && !cv.isChecked()
                    && cv.targetKind() == PrimitiveKind.NONE) e = cv.operand();
            else if (e instanceof HirExpr.Block b && b.statements().size() == 1)
                e = b.statements().get(0);
            else return e;
        }
    }

    private Integer resolveCaptureFreeFnAlias(ModuleEntry me, HirModule hir, HirExpr e) {
        e = unwrapZeroCost(e);
        if (e instanceof HirExpr.FunctionRef fr) {
            HirFunction target = hir.functions().get(fr.functionId());
            if (target != null
                    && target.capturedVars().isEmpty()
                    && !objects.isPerEvalStaticFn(me.index, fr.functionId())) {
                return fr.functionId();
            }
            return null;
        }
        if (e instanceof HirExpr.NameRead nr) {
            return me.topLevelFnBindings.get(nr.name());
        }
        if (e instanceof HirExpr.VarRead vr) {
            return me.localFnAliasVars.get(vr.var().id());
        }
        return null;
    }

    private static String resolveBuiltinAliasExpr(ModuleEntry me, HirExpr e) {
        e = unwrapZeroCost(e);
        if (e instanceof HirExpr.NameRead nr && !me.globals.containsKey(nr.name())) {
            return nr.name();
        }
        if (e instanceof HirExpr.VarRead vr) {
            return me.localBuiltinAliasVars.get(vr.var().id());
        }
        return null;
    }

    private static org.babblelang.ir.hir.HirVar unwrapReadVar(HirExpr e) {
        while (e instanceof HirExpr.Narrow n) {
            e = n.operand();
        }
        return e instanceof HirExpr.VarRead vr ? vr.var() : null;
    }

    private static PrimitiveKind scalarKindOfName(String s) {
        if (s == null) return PrimitiveKind.NONE;
        return switch (s) {
            case "byte" -> PrimitiveKind.BYTE;
            case "short" -> PrimitiveKind.SHORT;
            case "int" -> PrimitiveKind.INT;
            case "long" -> PrimitiveKind.LONG;
            case "float" -> PrimitiveKind.FLOAT;
            case "double" -> PrimitiveKind.DOUBLE;
            case "bool" -> PrimitiveKind.BOOL;
            case "char" -> PrimitiveKind.CHAR;
            default -> PrimitiveKind.NONE;
        };
    }

    private static PrimitiveKind boxedArgScalarKind(HirExpr arg) {
        if (arg == null) return PrimitiveKind.NONE;
        if (arg.meta().kind() != PrimitiveKind.NONE) {
            return arg.meta().kind();
        }
        if (arg instanceof HirExpr.Convert cv
                && cv.targetKind() == PrimitiveKind.NONE
                && cv.operand().meta().kind() != PrimitiveKind.NONE) {
            return cv.operand().meta().kind();
        }
        return PrimitiveKind.NONE;
    }

    private void joinInferredVarType(
            ModuleEntry me, org.babblelang.ir.hir.HirVar v, CppType candidate) {
        CppType effective =
                me.nullableVarIds.contains(v.id())
                        ? CppTypes.makeNullable(candidate, objects)
                        : candidate;
        CppType existing = me.inferredVarTypes.get(v.id());
        if (existing == null) {
            me.inferredVarTypes.put(v.id(), effective);
            if (effective instanceof CppType.AnyRef) {
                me.inferredOptVars.remove(v.id());
            }
            return;
        }
        CppType unified = unifyVarRepresentations(existing, effective);
        me.inferredVarTypes.put(v.id(), unified);
        if (unified instanceof CppType.AnyRef) {
            me.inferredOptVars.remove(v.id());
        }
    }

    private CppType unifyVarRepresentations(CppType a, CppType b) {
        return CppHirPredicates.unifyVarRepresentations(a, b, objects);
    }

    private void scanExprVars(ModuleEntry me, HirModule hir, HirExpr expr) {
        if (expr == null) return;
        switch (expr) {
            case HirExpr.Def d -> {
                scanExprVars(me, hir, d.value());
                if (d.var() != null && d.value() != null) {
                    if (!d.var().mutable() && !d.var().cell() && !d.var().capturedByValue()) {
                        Integer fnTarget = resolveCaptureFreeFnAlias(me, hir, d.value());
                        if (fnTarget != null) {
                            me.localFnAliasVars.put(d.var().id(), fnTarget);
                        } else {
                            String builtinTarget = resolveBuiltinAliasExpr(me, d.value());
                            if (builtinTarget != null) {
                                me.localBuiltinAliasVars.put(d.var().id(), builtinTarget);
                            }
                        }
                    }
                    if (!CppTypes.exprGuaranteesNonNull(d.value(), objects.forModule(me))) {
                        me.nullableVarIds.add(d.var().id());
                    }
                    HirExpr rawInit = unwrapZeroCost(d.value());
                    if (!d.var().mutable() && !d.var().cell()) {
                        ClassInfo aliasCi = objects.forModule(me).resolveStaticClassExpr(d.value());
                        if (aliasCi != null && !aliasCi.hir.isObject() && !aliasCi.perEval) {
                            me.localClassAliasVars.put(d.var().id(), aliasCi);
                        }
                    }
                    if (!(rawInit instanceof HirExpr.Const cst && cst.value() == null)) {
                        CppType vt =
                                CppTypes.fromVar(
                                        d.var(),
                                        CppTypes.fromExpr(d.value(), objects.forModule(me)),
                                        objects);
                        if (!(vt instanceof CppType.UnitType)) {
                            joinInferredVarType(me, d.var(), vt);
                        }
                    }
                }
                if (d.var() != null && d.var().primitiveKind() == PrimitiveKind.NONE) {
                    var k = boxedArgScalarKind(d.value());
                    if (k != PrimitiveKind.NONE
                            && (d.var().mayBeUndefined()
                                    || (d.value() != null && !d.value().meta().nonNull()))) {
                        if (!me.inferredVarTypes.containsKey(d.var().id())
                                || !(me.inferredVarTypes.get(d.var().id())
                                        instanceof CppType.AnyRef)) {
                            me.inferredOptVars.putIfAbsent(d.var().id(), k);
                        }
                    }
                }
            }
            case HirExpr.NameAssign a -> {
                me.topLevelFnBindings.remove(a.name());
                me.topLevelClassBindings.remove(a.name());
                me.topLevelIfaceBindings.remove(a.name());
                GlobalEntry ge = me.globals.get(a.name());
                if (ge != null && a.value() != null) {
                    HirExpr rawVal = unwrapZeroCost(a.value());
                    if (rawVal instanceof HirExpr.Const cst && cst.value() == null) {
                        CppType nul = CppTypes.makeNullable(ge.type(), objects);
                        if (!nul.equals(ge.type())) {
                            me.globals.put(
                                    a.name(),
                                    new GlobalEntry(
                                            ge.modIdx(),
                                            ge.name(),
                                            ge.cppName(),
                                            nul,
                                            ge.definitelyDefined()));
                        }
                    } else {
                        HirExpr.BinaryOp compOp =
                                CppExprTypeResolver.compoundBinaryOp(a.operator());
                        CppType rhsT =
                                compOp != null
                                        ? inferCompoundAssignType(
                                                me, ge.type(), compOp, a.value(), a.meta())
                                        : CppTypes.fromExpr(a.value(), objects.forModule(me));
                        CppType joined = unifyVarRepresentations(ge.type(), rhsT);
                        if (!joined.equals(ge.type())) {
                            me.globals.put(
                                    a.name(),
                                    new GlobalEntry(
                                            ge.modIdx(),
                                            ge.name(),
                                            ge.cppName(),
                                            joined,
                                            ge.definitelyDefined()));
                        }
                    }
                }
                scanExprVars(me, hir, a.value());
            }
            case HirExpr.VarAssign a -> {
                CppModuleTypeResolver modResolver = objects.forModule(me);
                HirExpr.BinaryOp compOp = CppExprTypeResolver.compoundBinaryOp(a.operator());
                if (compOp != null) {
                    CppType curT = me.inferredVarTypes.getOrDefault(a.var().id(), CppTypes.ANY);
                    CppType baseRhs =
                            inferCompoundAssignType(me, curT, compOp, a.value(), a.meta());
                    if (!CppExprTypeResolver.isTypeGuaranteedNonNull(baseRhs)
                            && !CppTypes.exprGuaranteesNonNull(a.value(), modResolver)) {
                        me.nullableVarIds.add(a.var().id());
                        me.inferredVarTypes.computeIfPresent(
                                a.var().id(), (id, cur) -> CppTypes.makeNullable(cur, objects));
                    }
                    CppType rhsT = CppTypes.fromVar(a.var(), baseRhs, objects);
                    if (!(rhsT instanceof CppType.UnitType)) {
                        joinInferredVarType(me, a.var(), rhsT);
                    }
                } else {
                    if (!CppTypes.exprGuaranteesNonNull(a.value(), modResolver)) {
                        me.nullableVarIds.add(a.var().id());
                        me.inferredVarTypes.computeIfPresent(
                                a.var().id(), (id, cur) -> CppTypes.makeNullable(cur, objects));
                    }
                    if (a.value() != null) {
                        HirExpr rawVal = unwrapZeroCost(a.value());
                        if (!(rawVal instanceof HirExpr.Const cst && cst.value() == null)) {
                            CppType baseRhs = CppTypes.fromExpr(a.value(), modResolver);
                            CppType rhsT = CppTypes.fromVar(a.var(), baseRhs, objects);
                            if (!(rhsT instanceof CppType.UnitType)) {
                                joinInferredVarType(me, a.var(), rhsT);
                            }
                        }
                    }
                }
                if (a.var().primitiveKind() == PrimitiveKind.NONE) {
                    var k = boxedArgScalarKind(a.value());
                    if (k != PrimitiveKind.NONE
                            && me.nullableVarIds.contains(a.var().id())
                            && !(me.inferredVarTypes.get(a.var().id()) instanceof CppType.AnyRef)) {
                        me.inferredOptVars.putIfAbsent(a.var().id(), k);
                    }
                }
                scanExprVars(me, hir, a.value());
            }
            case HirExpr.Convert cv -> {
                if (!cv.isChecked() && cv.targetKind() != PrimitiveKind.NONE) {
                    var v = unwrapReadVar(cv.operand());
                    if (v != null
                            && v.primitiveKind() == PrimitiveKind.NONE
                            && !(me.inferredVarTypes.get(v.id()) instanceof CppType.AnyRef)) {
                        me.inferredOptVars.putIfAbsent(v.id(), cv.targetKind());
                    }
                }
                scanExprVars(me, hir, cv.operand());
            }
            case HirExpr.NonNull n -> {
                var v = unwrapReadVar(n.operand());
                if (v != null) {
                    me.nullableVarIds.add(v.id());
                }
                scanExprVars(me, hir, n.operand());
            }
            case HirExpr.Is is -> {
                var v = unwrapReadVar(is.left());
                if (v != null && v.primitiveKind() == PrimitiveKind.NONE) {
                    if ("null".equals(is.builtin())
                            || (is.descriptor() != null && is.descriptor().startsWith("null|"))) {
                        me.nullableVarIds.add(v.id());
                    }
                    var k = scalarKindOfName(is.builtin());
                    if (k == PrimitiveKind.NONE
                            && is.descriptor() != null
                            && is.descriptor().startsWith("bounded|")) {
                        int last = is.descriptor().lastIndexOf('|');
                        String payload = is.descriptor().substring(last + 1);
                        int colon = payload.indexOf(':');
                        if (colon > 0) {
                            k = scalarKindOfName(payload.substring(0, colon));
                        }
                    }
                    if (k != PrimitiveKind.NONE
                            && me.nullableVarIds.contains(v.id())
                            && !(me.inferredVarTypes.get(v.id()) instanceof CppType.AnyRef)) {
                        me.inferredOptVars.putIfAbsent(v.id(), k);
                    }
                }
                scanExprVars(me, hir, is.left());
            }
            case HirExpr.Binary b -> {
                if (b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ) {
                    if (b.right() instanceof HirExpr.Const c && c.value() == null) {
                        var v = unwrapReadVar(b.left());
                        if (v != null) me.nullableVarIds.add(v.id());
                    }
                    if (b.left() instanceof HirExpr.Const c && c.value() == null) {
                        var v = unwrapReadVar(b.right());
                        if (v != null) me.nullableVarIds.add(v.id());
                    }
                }
                scanExprVars(me, hir, b.left());
                scanExprVars(me, hir, b.right());
            }
            case HirExpr.DirectBabbleCall c -> {
                markNullableCallArgs(me, hir, c.targetFunctionId(), c.args());
                scanExprVars(me, hir, c.callee());
                for (HirExpr a : c.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.SelfRecurseCall src -> {
                markNullableCallArgs(me, hir, src.functionId(), src.args());
                for (HirExpr a : src.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.SelfTailCall stc -> {
                markNullableCallArgs(
                        me,
                        hir,
                        stc.functionId(),
                        stc.args().stream().map(org.babblelang.ir.hir.HirCallArg::value).toList());
                for (var a : stc.args()) scanExprVars(me, hir, a.value());
            }
            case HirExpr.SuperCall sc -> {
                for (var a : sc.args()) scanExprVars(me, hir, a.value());
            }
            case HirExpr.DirectThisMethodCall mc -> {
                scanExprVars(me, hir, mc.receiver());
                for (var a : mc.args()) scanExprVars(me, hir, a.value());
            }
            case HirExpr.DirectStaticMethodCall sc -> {
                scanExprVars(me, hir, sc.receiver());
                for (HirExpr a : sc.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.InterfaceCall ic -> {
                scanExprVars(me, hir, ic.receiver());
                for (HirExpr a : ic.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.DirectNew dn -> {
                scanExprVars(me, hir, dn.classRef());
                for (HirExpr a : dn.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.RecordReuse rr -> {
                scanExprVars(me, hir, rr.target());
                for (HirExpr a : rr.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.ThisFieldInit fi -> scanExprVars(me, hir, fi.value());
            case HirExpr.ThisFieldGet fg -> scanExprVars(me, hir, fg.receiver());
            case HirExpr.ThisFieldAssign fa -> {
                scanExprVars(me, hir, fa.receiver());
                scanExprVars(me, hir, fa.value());
            }
            case HirExpr.DynamicSelect ds -> scanExprVars(me, hir, ds.receiver());
            case HirExpr.DynamicFieldAssign da -> {
                scanExprVars(me, hir, da.receiver());
                scanExprVars(me, hir, da.value());
            }
            case HirExpr.ArrayCreate ac -> {
                for (HirExpr a : ac.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.ArrayOp ao -> {
                scanExprVars(me, hir, ao.receiver());
                for (HirExpr a : ao.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.CoreCollectionCall cc -> {
                for (var a : cc.args()) scanExprVars(me, hir, a.value());
            }
            case HirExpr.CoreMethodCall cm -> {
                scanExprVars(me, hir, cm.receiver());
                for (HirExpr a : cm.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.Range r -> {
                scanExprVars(me, hir, r.start());
                scanExprVars(me, hir, r.end());
            }
            case HirExpr.Block b -> {
                for (HirExpr s : b.statements()) scanExprVars(me, hir, s);
            }
            case HirExpr.If i -> {
                scanExprVars(me, hir, i.cond());
                scanExprVars(me, hir, i.thenBranch());
                scanExprVars(me, hir, i.elseBranch());
            }
            case HirExpr.While w -> {
                scanExprVars(me, hir, w.cond());
                scanExprVars(me, hir, w.body());
            }
            case HirExpr.For f -> {
                scanExprVars(me, hir, f.iterable());
                for (HirExpr s : f.body()) scanExprVars(me, hir, s);
            }
            case HirExpr.Parallel p -> {
                for (var br : p.branches()) scanExprVars(me, hir, br.value());
                for (HirExpr s : p.joinBody()) scanExprVars(me, hir, s);
            }
            case HirExpr.Try t -> {
                for (HirExpr s : t.tryBody()) scanExprVars(me, hir, s);
                for (HirExpr.HirCatch hc : t.catches()) {
                    for (HirExpr s : hc.body()) scanExprVars(me, hir, s);
                }
                for (HirExpr s : t.finallyBody()) scanExprVars(me, hir, s);
            }
            case HirExpr.Unary u -> scanExprVars(me, hir, u.operand());
            case HirExpr.Logic l -> {
                scanExprVars(me, hir, l.left());
                scanExprVars(me, hir, l.right());
            }
            case HirExpr.Narrow n -> {
                if (n.narrowKind() == HirExpr.NarrowKind.NON_NULL) {
                    var nv = unwrapReadVar(n.operand());
                    if (nv != null
                            && nv.primitiveKind() == PrimitiveKind.NONE
                            && n.meta() != null
                            && !me.inferredVarTypes.containsKey(nv.id())) {
                        CppType nt = CppTypes.fromMeta(n.meta(), objects);
                        if (!(nt instanceof CppType.UnitType)
                                && !(nt instanceof CppType.Unsupported)) {
                            joinInferredVarType(me, nv, CppTypes.makeNullable(nt, objects));
                        }
                    }
                }
                scanExprVars(me, hir, n.operand());
            }
            case HirExpr.Move m -> scanExprVars(me, hir, m.operand());
            case HirExpr.Freeze f -> scanExprVars(me, hir, f.operand());
            case HirExpr.Widen w -> scanExprVars(me, hir, w.operand());
            case HirExpr.ProvenConvert pv -> scanExprVars(me, hir, pv.operand());
            case HirExpr.Return r -> scanExprVars(me, hir, r.value());
            case HirExpr.Break b -> scanExprVars(me, hir, b.value());
            case HirExpr.Throw t -> scanExprVars(me, hir, t.value());
            case HirExpr.DynamicCall dc -> {
                scanExprVars(me, hir, dc.callee());
                for (var a : dc.args()) scanExprVars(me, hir, a.value());
            }
            case HirExpr.SafeCall sc -> {
                scanExprVars(me, hir, sc.receiver());
                for (var a : sc.args()) scanExprVars(me, hir, a.value());
            }
            case HirExpr.MakeOverloadSet mos -> {
                for (HirExpr o : mos.operands()) scanExprVars(me, hir, o);
            }
            case HirExpr.OverloadSelect os -> scanExprVars(me, hir, os.set());
            case HirExpr.OverloadDispatch od -> {
                scanExprVars(me, hir, od.callee());
                for (HirExpr a : od.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.SpreadAdapt sa -> scanExprVars(me, hir, sa.value());
            case HirExpr.As as -> scanExprVars(me, hir, as.left());
            case HirExpr.TypeApply ta -> scanExprVars(me, hir, ta.inner());
            case HirExpr.ModuleExportGet meg -> scanExprVars(me, hir, meg.receiver());
            case HirExpr.EnumOp eo -> {
                scanExprVars(me, hir, eo.receiver());
                scanExprVars(me, hir, eo.arg());
            }
            case HirExpr.JavaMethodCall jmc -> {
                scanExprVars(me, hir, jmc.receiver());
                for (HirExpr a : jmc.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.JavaConstructorCall jcc -> {
                for (HirExpr a : jcc.args()) scanExprVars(me, hir, a);
            }
            case HirExpr.Literally l -> scanExprVars(me, hir, l.body());
            case HirExpr.Match m -> {
                scanExprVars(me, hir, m.scrutinee());
                for (var arm : m.arms()) {
                    scanExprVars(me, hir, arm.guard());
                    scanExprVars(me, hir, arm.body());
                }
                if (m.elseArm() != null) scanExprVars(me, hir, m.elseArm().body());
            }
            default -> {}
        }
    }

    private CppType inferCompoundAssignType(
            ModuleEntry me,
            CppType lhsType,
            HirExpr.BinaryOp binOp,
            HirExpr rhsExpr,
            org.babblelang.ir.hir.ExprMeta meta) {
        CppModuleTypeResolver resolver = objects.forModule(me);
        CppType byMeta = CppTypes.fromMeta(meta, resolver);
        if (CppExprTypeResolver.isConcreteType(byMeta)) {
            return byMeta;
        }
        CppType rhsType = CppTypes.fromExpr(rhsExpr, resolver);
        return CppExprTypeResolver.resolveBinaryType(binOp, lhsType, rhsType, meta, resolver);
    }

    private void markNullableCallArgs(
            ModuleEntry me, HirModule hir, int targetFnId, List<HirExpr> args) {
        if (targetFnId < 0) return;
        HirFunction targetFn = hir.functions().get(targetFnId);
        if (targetFn == null) return;
        CppModuleTypeResolver resolver = objects.forModule(me);
        for (int i = 0; i < args.size() && i < targetFn.params().size(); i++) {
            HirParam p = targetFn.params().get(i);
            if (p.var() != null && !CppTypes.exprGuaranteesNonNull(args.get(i), resolver)) {
                me.nullableVarIds.add(p.var().id());
                me.inferredVarTypes.computeIfPresent(
                        p.var().id(), (id, cur) -> CppTypes.makeNullable(cur, objects));
            }
        }
    }
}
