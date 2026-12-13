package org.babblelang.backend.nativecpp;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.PortabilityChecker;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;

/**
 * Links a static graph of {@link HirModule}s into a single restricted-C++17 translation unit
 * ({@code BIP050-I1}).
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
            boolean nothrow,
            HirFunction hir) {}

    record GlobalEntry(
            int modIdx, String name, String cppName, CppType type, boolean definitelyDefined) {}

    static final class ModuleEntry {
        final int index;
        final ModuleInput input;
        final String initCppName;
        final Map<String, GlobalEntry> globals = new LinkedHashMap<>();
        final Map<Integer, FunctionEntry> functions = new LinkedHashMap<>();
        final Map<String, Integer> topLevelFnBindings = new HashMap<>();
        final Map<String, Integer> staticImportTargets = new HashMap<>();
        final Map<Integer, PrimitiveKind> inferredOptVars = new HashMap<>();
        final Map<Integer, Integer> localFnAliasVars = new HashMap<>();
        final Map<Integer, String> localBuiltinAliasVars = new HashMap<>();

        ModuleEntry(int index, ModuleInput input) {
            this.index = index;
            this.input = input;
            this.initCppName = CppNameMangler.moduleInitName(index);
        }
    }

    final NativeCompileOptions options;
    final CppSiteTable siteTable;
    final List<ModuleEntry> modules = new ArrayList<>();
    final Map<String, Integer> moduleIndexByKey = new HashMap<>();
    final Map<String, Integer> stringPool = new LinkedHashMap<>();
    final List<PortabilityChecker.Diagnostic> errors = new ArrayList<>();

    private CppProgramLinker(NativeCompileOptions options) {
        this.options = options;
        this.siteTable = new CppSiteTable(options.debug());
    }

    public static LinkResult link(List<ModuleInput> inputs, NativeCompileOptions options) {
        List<PortabilityChecker.ModuleInput> portInputs =
                inputs.stream()
                        .map(m ->
                                new PortabilityChecker.ModuleInput(
                                        m.hir(), m.staticImports().keySet()))
                        .toList();
        List<PortabilityChecker.Diagnostic> portErrors =
                PortabilityChecker.checkInputs(portInputs, CompilationTarget.NATIVE);
        if (!portErrors.isEmpty()) {
            return new LinkResult(false, portErrors, null);
        }
        CppProgramLinker linker = new CppProgramLinker(options);
        return linker.run(inputs);
    }

    void reportUnsupported(int line, String detail) {
        errors.add(
                new PortabilityChecker.Diagnostic(
                        Math.max(0, line), "Not yet supported in BIP050-I1: " + detail, "native"));
    }

    String internStringExpr(String value) {
        int idx = stringPool.computeIfAbsent(value, k -> stringPool.size());
        return "babble::RcStr::immortal(kStrLit_" + idx + ".as_str())";
    }

    FunctionEntry resolveExternalFunction(
            ModuleEntry caller,
            String moduleKey,
            String moduleName,
            String exportName,
            int targetFnId) {
        Integer targetModIdx = moduleKey != null ? moduleIndexByKey.get(moduleKey) : null;
        if (targetModIdx == null && moduleName != null) {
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
        ModuleEntry target = modules.get(targetModIdx);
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

    private LinkResult run(List<ModuleInput> inputs) {
        // Order modules so dependencies initialize cleanly; main module is index 0 in
        // compileProgramToHir.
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
            discoverModuleDeclarations(me);
        }
        if (!errors.isEmpty()) {
            return new LinkResult(false, List.copyOf(errors), null);
        }

        List<CppModuleModel.RenderedFunc> renderedFuncs = new ArrayList<>();
        List<CppModuleModel.RenderedInit> renderedInits = new ArrayList<>();
        CppFunctionEmitter fnEmitter = new CppFunctionEmitter(this);

        for (ModuleEntry me : modules) {
            for (FunctionEntry fe : me.functions.values()) {
                renderedFuncs.add(fnEmitter.emitFunction(me, fe));
            }
            renderedInits.add(fnEmitter.emitModuleInit(me));
        }
        if (!errors.isEmpty()) {
            return new LinkResult(false, List.copyOf(errors), null);
        }

        String canonicalBody = assembleCanonicalBody(renderedFuncs, renderedInits);
        String fullTu = assembleFullTranslationUnit(renderedFuncs, renderedInits);
        return new LinkResult(
                true,
                List.of(),
                new CppModuleModel(fullTu, canonicalBody, renderedFuncs, renderedInits));
    }

    private void discoverModuleDeclarations(ModuleEntry me) {
        HirModule hir = me.input.hir();
        if (!hir.classes().isEmpty()) {
            var cls = hir.classes().values().iterator().next();
            reportUnsupported(cls.line(), "classes/records/enums (" + cls.jvmName() + ")");
            return;
        }
        if (!hir.interfaces().isEmpty()) {
            var iface = hir.interfaces().values().iterator().next();
            reportUnsupported(iface.line(), "interfaces (" + iface.jvmName() + ")");
            return;
        }
        // Map top-level `def f = fn ...` bindings to function IDs
        Map<Integer, String> boundFnNames = new HashMap<>();
        for (HirExpr stmt : hir.topLevelStatements()) {
            if (stmt instanceof HirExpr.Def d && d.var() == null) {
                if (d.value() instanceof HirExpr.FunctionRef fr) {
                    me.topLevelFnBindings.put(d.name(), fr.functionId());
                    boundFnNames.putIfAbsent(fr.functionId(), d.name());
                }
                CppType gType =
                        d.value() != null ? CppTypes.fromMeta(d.value().meta()) : CppTypes.UNIT;
                if (gType instanceof CppType.Unsupported u) {
                    if (!(d.value() instanceof HirExpr.FunctionRef)) {
                        reportUnsupported(d.meta().line(), u.reason());
                    }
                    gType = CppTypes.UNIT;
                }
                me.globals.putIfAbsent(
                        d.name(),
                        new GlobalEntry(
                                me.index,
                                d.name(),
                                CppNameMangler.moduleGlobalName(me.index, d.name()),
                                gType,
                                false));
            }
        }

        // Pre-scan module HIR once to infer Opt<Scalar> vars and local function-ref aliases
        scanNullableScalarVars(me, hir);

        for (HirFunction fn : hir.functions().values()) {
            if (!fn.capturedVars().isEmpty()) {
                reportUnsupported(fn.line(), "closures with captured variables");
                continue;
            }
            if (fn.effectiveRestIndex() >= 0) {
                reportUnsupported(fn.line(), "variadic rest parameters");
                continue;
            }
            String bName =
                    fn.name() != null && !fn.name().isEmpty()
                            ? fn.name()
                            : boundFnNames.get(fn.id());
            String frameSym = computeFrameSymbol(me.input.displayName(), fn, bName);
            String cppName = CppNameMangler.functionCppName(me.index, fn.id(), bName);
            CppType retType = CppTypes.fromFunctionReturn(fn);
            if (retType instanceof CppType.Unsupported u) {
                reportUnsupported(fn.line(), "return " + u.reason());
                continue;
            }

            List<CppType> paramTypes = new ArrayList<>(fn.params().size());
            boolean badParam = false;
            for (HirParam p : fn.params()) {
                CppType pt = CppTypes.fromParam(p);
                if (pt instanceof CppType.UnitType
                        && p.var() != null
                        && me.inferredOptVars.containsKey(p.var().id())) {
                    pt = new CppType.OptScalar(me.inferredOptVars.get(p.var().id()));
                }
                if (pt instanceof CppType.Unsupported u) {
                    reportUnsupported(p.line(), "parameter '" + p.name() + "' " + u.reason());
                    badParam = true;
                    break;
                }
                paramTypes.add(pt);
            }
            if (badParam) {
                continue;
            }
            boolean nothrow = fn.effects().isNothrow();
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
                            nothrow,
                            fn));
        }
    }

    private static void scanNullableScalarVars(ModuleEntry me, HirModule hir) {
        for (HirExpr e : hir.topLevelStatements()) {
            scanExprForOptVars(me, hir, e);
        }
        for (HirFunction fn : hir.functions().values()) {
            for (HirExpr e : fn.body()) {
                scanExprForOptVars(me, hir, e);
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

    private static Integer resolveFnAliasExpr(ModuleEntry me, HirExpr e) {
        e = unwrapZeroCost(e);
        if (e instanceof HirExpr.FunctionRef fr) {
            return fr.functionId();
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

    private static org.babblelang.analysis.model.PrimitiveKind scalarKindOfName(String s) {
        if (s == null) return org.babblelang.analysis.model.PrimitiveKind.NONE;
        return switch (s) {
            case "byte" -> org.babblelang.analysis.model.PrimitiveKind.BYTE;
            case "short" -> org.babblelang.analysis.model.PrimitiveKind.SHORT;
            case "int" -> org.babblelang.analysis.model.PrimitiveKind.INT;
            case "long" -> org.babblelang.analysis.model.PrimitiveKind.LONG;
            case "float" -> org.babblelang.analysis.model.PrimitiveKind.FLOAT;
            case "double" -> org.babblelang.analysis.model.PrimitiveKind.DOUBLE;
            case "bool" -> org.babblelang.analysis.model.PrimitiveKind.BOOL;
            case "char" -> org.babblelang.analysis.model.PrimitiveKind.CHAR;
            default -> org.babblelang.analysis.model.PrimitiveKind.NONE;
        };
    }

    private static org.babblelang.analysis.model.PrimitiveKind boxedArgScalarKind(HirExpr arg) {
        if (arg == null) return org.babblelang.analysis.model.PrimitiveKind.NONE;
        if (arg.meta().kind() != org.babblelang.analysis.model.PrimitiveKind.NONE) {
            return arg.meta().kind();
        }
        if (arg instanceof HirExpr.Convert cv
                && cv.targetKind() == org.babblelang.analysis.model.PrimitiveKind.NONE
                && cv.operand().meta().kind() != org.babblelang.analysis.model.PrimitiveKind.NONE) {
            return cv.operand().meta().kind();
        }
        return org.babblelang.analysis.model.PrimitiveKind.NONE;
    }

    private static void scanExprForOptVars(ModuleEntry me, HirModule hir, HirExpr expr) {
        if (expr == null) return;
        switch (expr) {
            case HirExpr.Def d -> {
                if (d.var() != null && d.value() != null) {
                    Integer fnTarget = resolveFnAliasExpr(me, d.value());
                    if (fnTarget != null) {
                        me.localFnAliasVars.put(d.var().id(), fnTarget);
                    } else {
                        String builtinTarget = resolveBuiltinAliasExpr(me, d.value());
                        if (builtinTarget != null) {
                            me.localBuiltinAliasVars.put(d.var().id(), builtinTarget);
                        }
                    }
                }
                if (d.var() != null
                        && d.var().primitiveKind()
                                == org.babblelang.analysis.model.PrimitiveKind.NONE) {
                    var k = boxedArgScalarKind(d.value());
                    if (k != org.babblelang.analysis.model.PrimitiveKind.NONE) {
                        me.inferredOptVars.putIfAbsent(d.var().id(), k);
                    }
                }
                scanExprForOptVars(me, hir, d.value());
            }
            case HirExpr.NameAssign a -> scanExprForOptVars(me, hir, a.value());
            case HirExpr.VarAssign a -> {
                if (a.var().primitiveKind() == org.babblelang.analysis.model.PrimitiveKind.NONE) {
                    var k = boxedArgScalarKind(a.value());
                    if (k != org.babblelang.analysis.model.PrimitiveKind.NONE) {
                        me.inferredOptVars.putIfAbsent(a.var().id(), k);
                    }
                }
                scanExprForOptVars(me, hir, a.value());
            }
            case HirExpr.Convert cv -> {
                if (!cv.isChecked()
                        && cv.targetKind() != org.babblelang.analysis.model.PrimitiveKind.NONE) {
                    var v = unwrapReadVar(cv.operand());
                    if (v != null
                            && v.primitiveKind()
                                    == org.babblelang.analysis.model.PrimitiveKind.NONE) {
                        me.inferredOptVars.putIfAbsent(v.id(), cv.targetKind());
                    }
                }
                scanExprForOptVars(me, hir, cv.operand());
            }
            case HirExpr.Is is -> {
                var v = unwrapReadVar(is.left());
                if (v != null
                        && v.primitiveKind() == org.babblelang.analysis.model.PrimitiveKind.NONE) {
                    var k = scalarKindOfName(is.builtin());
                    if (k == org.babblelang.analysis.model.PrimitiveKind.NONE
                            && is.descriptor() != null
                            && is.descriptor().startsWith("bounded|")) {
                        int last = is.descriptor().lastIndexOf('|');
                        String payload = is.descriptor().substring(last + 1);
                        int colon = payload.indexOf(':');
                        if (colon > 0) {
                            k = scalarKindOfName(payload.substring(0, colon));
                        }
                    }
                    if (k != org.babblelang.analysis.model.PrimitiveKind.NONE) {
                        me.inferredOptVars.putIfAbsent(v.id(), k);
                    }
                }
                scanExprForOptVars(me, hir, is.left());
            }
            case HirExpr.DirectBabbleCall c -> {
                if (c.targetFunctionId() >= 0) {
                    HirFunction targetFn = hir.functions().get(c.targetFunctionId());
                    if (targetFn != null) {
                        for (int i = 0; i < c.args().size() && i < targetFn.params().size(); i++) {
                            HirParam p = targetFn.params().get(i);
                            if (p.var() != null
                                    && p.kind()
                                            == org.babblelang.analysis.model.PrimitiveKind.NONE) {
                                var k = boxedArgScalarKind(c.args().get(i));
                                if (k != org.babblelang.analysis.model.PrimitiveKind.NONE) {
                                    me.inferredOptVars.putIfAbsent(p.var().id(), k);
                                }
                            }
                        }
                    }
                }
                scanExprForOptVars(me, hir, c.callee());
                for (HirExpr a : c.args()) scanExprForOptVars(me, hir, a);
            }
            case HirExpr.Block b -> {
                for (HirExpr s : b.statements()) scanExprForOptVars(me, hir, s);
            }
            case HirExpr.If i -> {
                scanExprForOptVars(me, hir, i.cond());
                scanExprForOptVars(me, hir, i.thenBranch());
                scanExprForOptVars(me, hir, i.elseBranch());
            }
            case HirExpr.While w -> {
                scanExprForOptVars(me, hir, w.cond());
                scanExprForOptVars(me, hir, w.body());
            }
            case HirExpr.For f -> {
                for (HirExpr s : f.body()) scanExprForOptVars(me, hir, s);
            }
            case HirExpr.Try t -> {
                for (HirExpr s : t.tryBody()) scanExprForOptVars(me, hir, s);
                for (HirExpr.HirCatch hc : t.catches()) {
                    for (HirExpr s : hc.body()) scanExprForOptVars(me, hir, s);
                }
                for (HirExpr s : t.finallyBody()) scanExprForOptVars(me, hir, s);
            }
            case HirExpr.Unary u -> scanExprForOptVars(me, hir, u.operand());
            case HirExpr.Binary b -> {
                scanExprForOptVars(me, hir, b.left());
                scanExprForOptVars(me, hir, b.right());
            }
            case HirExpr.Logic l -> {
                scanExprForOptVars(me, hir, l.left());
                scanExprForOptVars(me, hir, l.right());
            }
            case HirExpr.NonNull n -> scanExprForOptVars(me, hir, n.operand());
            case HirExpr.Narrow n -> scanExprForOptVars(me, hir, n.operand());
            case HirExpr.Widen w -> scanExprForOptVars(me, hir, w.operand());
            case HirExpr.ProvenConvert pv -> scanExprForOptVars(me, hir, pv.operand());
            case HirExpr.Return r -> scanExprForOptVars(me, hir, r.value());
            case HirExpr.Break b -> scanExprForOptVars(me, hir, b.value());
            case HirExpr.Throw t -> scanExprForOptVars(me, hir, t.value());
            case HirExpr.DynamicCall dc -> {
                scanExprForOptVars(me, hir, dc.callee());
                for (var a : dc.args()) scanExprForOptVars(me, hir, a.value());
            }
            case HirExpr.Literally l -> scanExprForOptVars(me, hir, l.body());
            case HirExpr.Match m -> {
                scanExprForOptVars(me, hir, m.scrutinee());
                for (var arm : m.arms()) {
                    scanExprForOptVars(me, hir, arm.guard());
                    scanExprForOptVars(me, hir, arm.body());
                }
                if (m.elseArm() != null) scanExprForOptVars(me, hir, m.elseArm().body());
            }
            default -> {}
        }
    }

    private static String computeFrameSymbol(
            String displayName, HirFunction fn, String resolvedName) {
        if (resolvedName != null && !resolvedName.isEmpty()) {
            return resolvedName;
        }
        if (fn.jvmMethodName() != null && fn.jvmMethodName().startsWith("lambda$")) {
            String rest = fn.jvmMethodName().substring("lambda$".length());
            int lastDollar = rest.lastIndexOf('$');
            String enc = lastDollar > 0 ? rest.substring(0, lastDollar) : "";
            if (!enc.isEmpty()) {
                return enc + ".<fn>";
            }
        } else if (fn.jvmMethodName() != null && fn.jvmMethodName().contains("$fn$")) {
            return fn.jvmMethodName().substring(0, fn.jvmMethodName().indexOf("$fn$")) + ".<fn>";
        }
        if (fn.line() > 0) {
            return "<fn at " + displayName + ":" + fn.line() + ">";
        }
        return "<fn>";
    }

    private String assembleCanonicalBody(
            List<CppModuleModel.RenderedFunc> funcs, List<CppModuleModel.RenderedInit> inits) {
        StringBuilder sb = new StringBuilder(1024);
        for (ModuleEntry me : modules) {
            for (GlobalEntry ge : me.globals.values()) {
                sb.append("static ")
                        .append(ge.type().cppName())
                        .append(' ')
                        .append(ge.cppName())
                        .append(" = ")
                        .append(ge.type().defaultInitExpr())
                        .append(";\n");
            }
        }
        if (!sb.isEmpty()) {
            sb.append('\n');
        }
        for (CppModuleModel.RenderedFunc fn : funcs) {
            sb.append(fn.definition()).append("\n\n");
        }
        for (CppModuleModel.RenderedInit init : inits) {
            sb.append(init.definition()).append("\n\n");
        }
        return sb.toString().strip();
    }

    private String assembleFullTranslationUnit(
            List<CppModuleModel.RenderedFunc> funcs, List<CppModuleModel.RenderedInit> inits) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("// Generated by babblec -target native (BIP050-I1)\n");
        sb.append("#include \"babble_rt.hpp\"\n\n");

        // 1. Immortal static UTF-8 string literals
        if (!stringPool.isEmpty()) {
            for (Map.Entry<String, Integer> e : stringPool.entrySet()) {
                String text = e.getKey();
                int idx = e.getValue();
                int utf8Len = text.getBytes(StandardCharsets.UTF_8).length;
                int utf16Len = text.length();
                sb.append("static const babble::StaticBabbleString<")
                        .append(utf8Len + 1)
                        .append("> kStrLit_")
                        .append(idx)
                        .append(" = {{babble::kImmortalRc, 0, 1}, ")
                        .append(utf8Len)
                        .append("u, ")
                        .append(utf16Len)
                        .append("u, 0, ")
                        .append(CppNameMangler.formatCStringLiteral(text))
                        .append("};\n");
            }
            sb.append('\n');
        }

        // 2. BIP062 site & [inlined] frame tables
        siteTable.emitCppTables(sb);

        // 3. Module init states and top-level globals
        for (ModuleEntry me : modules) {
            sb.append("static uint8_t g_m").append(me.index).append("_state = 0;\n");
            for (GlobalEntry ge : me.globals.values()) {
                sb.append("static ")
                        .append(ge.type().cppName())
                        .append(' ')
                        .append(ge.cppName())
                        .append(" = ")
                        .append(ge.type().defaultInitExpr())
                        .append(";\n");
                sb.append("static bool ").append(ge.cppName()).append("_def = false;\n");
            }
        }
        sb.append('\n');

        // 4. Forward declarations
        for (ModuleEntry me : modules) {
            sb.append("static void ").append(me.initCppName).append("();\n");
        }
        for (CppModuleModel.RenderedFunc fn : funcs) {
            sb.append(fn.declaration()).append('\n');
        }
        sb.append('\n');

        // 5. Function & module init definitions
        for (CppModuleModel.RenderedFunc fn : funcs) {
            sb.append(fn.definition()).append("\n\n");
        }
        for (CppModuleModel.RenderedInit init : inits) {
            sb.append(init.definition()).append("\n\n");
        }

        // 6. Entry point main()
        String mainInit = modules.isEmpty() ? null : modules.get(0).initCppName;
        sb.append("int main(int argc, char** argv) {\n");
        sb.append("    (void)argc;\n");
        sb.append("    (void)argv;\n");
        if (mainInit != null) {
            sb.append("    try {\n");
            sb.append("        ").append(mainInit).append("();\n");
            sb.append("        std::fflush(stdout);\n");
            sb.append("        return 0;\n");
            sb.append("    } catch (const babble::BabbleThrown& e) {\n");
            sb.append("        std::fflush(stdout);\n");
            sb.append(
                    "        return babble::bb_report_uncaught(e, g_babble_sites, kBabbleSiteCount, g_babble_frames);\n");
            sb.append("    }\n");
        } else {
            sb.append("    return 0;\n");
        }
        sb.append("}\n");
        return sb.toString();
    }
}
