package org.babblelang.opt.hir.ad;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.CallSite;
import org.babblelang.effects.Effect;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Float16;

/**
 * Shared module-level builder, variable/function allocator, callable resolver, and portable {@link
 * HirExpr} factory for {@link HirAdPass} ({@code BIP107}).
 */
final class HirAdContext {

    static final EffectSet PURE_FX =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

    static final LoweringTargets.JavaCallTarget LIST_SIZE =
            reflectJavaTarget(List.class, "size", false);
    static final LoweringTargets.JavaCallTarget LIST_GET =
            reflectJavaTarget(List.class, "get", false, int.class);
    static final LoweringTargets.JavaCallTarget LIST_ADD =
            reflectJavaTarget(List.class, "add", false, Object.class);
    static final LoweringTargets.JavaCallTarget LIST_SET =
            reflectJavaTarget(List.class, "set", false, int.class, Object.class);
    private static final LoweringTargets.JavaCallTarget MATH_SQRT =
            reflectJavaTarget(Math.class, "sqrt", true, double.class);
    private static final LoweringTargets.JavaCallTarget MATH_ABS =
            reflectJavaTarget(Math.class, "abs", true, double.class);
    private static final LoweringTargets.JavaCallTarget MATH_MAX =
            reflectJavaTarget(Math.class, "max", true, double.class, double.class);
    private static final LoweringTargets.JavaCallTarget MATH_MIN =
            reflectJavaTarget(Math.class, "min", true, double.class, double.class);
    private static final LoweringTargets.JavaCallTarget MATH_COPYSIGN =
            reflectJavaTarget(Math.class, "copySign", true, double.class, double.class);
    private static final LoweringTargets.JavaConstructorTarget BABBLE_EX_CTOR = reflectExCtor();

    final HirModule baseModule;
    final Map<String, HirModule> importedRawHirs;
    final LinkedHashMap<Integer, HirFunction> functions;
    final Map<String, HirClass> localClassesByShapeId;
    private final Map<String, HirClass> importedClassesByShapeId = new HashMap<>();
    final Map<String, String> allClassJvmNames;
    private final Map<String, HirExpr> topLevelDefs = new HashMap<>();
    private final Map<Integer, HirExpr> localDefs = new HashMap<>();

    int nextVarId;
    int nextOwnerId;
    int synthCounter = 0;

    final Map<String, Integer> importedFnCache = new HashMap<>();
    final Map<String, Integer> specFnCache = new HashMap<>();
    final Map<String, Integer> jvpFnCache = new HashMap<>();
    final Map<String, Integer> vjpFnCache = new HashMap<>();
    final Map<Integer, Integer> ckptPrimalFnCache = new HashMap<>();
    final Map<Integer, HirAdLoopDesugarer.PreparedFunction> liftedFunctions = new HashMap<>();

    HirAdContext(HirModule module, Map<String, HirModule> importedRawHirs) {
        this.baseModule = module;
        this.importedRawHirs = importedRawHirs;
        this.functions = new LinkedHashMap<>(module.functions());
        this.localClassesByShapeId = new HashMap<>();
        for (HirClass cls : module.classes().values()) {
            localClassesByShapeId.put(cls.shape().id(), cls);
        }
        this.allClassJvmNames = new LinkedHashMap<>(module.allClassJvmNames());
        for (HirModule imp : this.importedRawHirs.values()) {
            this.allClassJvmNames.putAll(imp.allClassJvmNames());
            this.allClassJvmNames.putAll(imp.ownClassJvmNames());
            for (HirClass cls : imp.classes().values()) {
                importedClassesByShapeId.put(cls.shape().id(), cls);
            }
        }
        this.nextVarId = module.nextVarId();
        this.nextOwnerId = module.nextOwnerId();
        indexDefs(module);
    }

    /** The class that {@code dn} creates an instance of. */
    HirClass classOf(HirExpr.DirectNew dn) {
        if (dn.classId() >= 0) {
            return baseModule.clazz(dn.classId());
        }
        HirClass local = localClassesByShapeId.get(dn.classTypeId());
        return local != null ? local : importedClassesByShapeId.get(dn.classTypeId());
    }

    /** Records that {@code copy} always has the same value as {@code v}. */
    void aliasVar(HirVar v, HirVar copy) {
        if (localDefs.containsKey(v.id())) {
            localDefs.put(copy.id(), localDefs.get(v.id()));
        }
    }

    /** The definition of {@code v}, which never changes. */
    HirExpr constant(HirVar v, HirExpr value, int line) {
        localDefs.put(v.id(), unwrapAnnotations(value));
        return def(v, value, line);
    }

    /** The function of this module that {@code v} holds, or null. */
    HirFunction functionOf(HirVar v) {
        return localDefs.get(v.id()) instanceof HirExpr.FunctionRef fr
                ? functions.get(fr.functionId())
                : null;
    }

    private void indexDefs(HirModule module) {
        Set<String> finalTops = HirAdModuleImporter.collectFinalTopNames(module);
        scanDefs(module.topLevelStatements(), finalTops, true);
        for (HirFunction fn : module.functions().values()) {
            scanDefs(fn.body(), finalTops, false);
        }
        for (HirClass cls : module.classes().values()) {
            scanDefs(cls.body(), finalTops, false);
        }
    }

    private void scanDefs(List<HirExpr> stmts, Set<String> finalTops, boolean top) {
        for (HirExpr s : stmts) {
            if (s instanceof HirExpr.Block b) {
                scanDefs(b.statements(), finalTops, top && !b.opensNamespaceScope());
                continue;
            }
            if (s instanceof HirExpr.Def d) {
                if (d.var() != null && !d.var().mutable()) {
                    localDefs.put(d.var().id(), unwrapAnnotations(d.value()));
                } else if (top && d.var() == null && finalTops.contains(d.name())) {
                    topLevelDefs.put(d.name(), unwrapAnnotations(d.value()));
                }
            }
            s.forEachChild(c -> scanDefs(List.of(c), finalTops, false));
        }
    }

    HirModule finishModule(HirModule rewritten) {
        return new HirModule(
                baseModule.className(),
                baseModule.sourceName(),
                baseModule.startLine(),
                baseModule.exports(),
                baseModule.topLevelDeclaredNames(),
                baseModule.topLevelDeclaredFinals(),
                baseModule.topLevelDeclaredKinds(),
                baseModule.topLevelDeclaredDescriptors(),
                baseModule.topLevelDeclaredFlagSets(),
                rewritten.topLevelStatements(),
                functions,
                rewritten.classes(),
                rewritten.interfaces(),
                baseModule.typeHierarchies(),
                baseModule.allInterfaceJvmNames(),
                allClassJvmNames,
                baseModule.ownInterfaceJvmNames(),
                baseModule.ownClassJvmNames(),
                baseModule.ownExportedFunctions(),
                nextVarId,
                nextOwnerId,
                baseModule.wasmImports(),
                baseModule.tensorSymMeta());
    }

    HirVar freshVar(
            int ownerId,
            String stem,
            PrimitiveKind kind,
            boolean mutable,
            List<HirVar> declaredOut) {
        HirVar v =
                new HirVar(
                        nextVarId++,
                        stem + (synthCounter++),
                        VariableKind.DEFINITION,
                        ownerId,
                        kind,
                        false,
                        true,
                        false,
                        true,
                        mutable,
                        false);
        declaredOut.add(v);
        return v;
    }

    HirParam freshParam(
            int ownerId, String name, PrimitiveKind kind, boolean capturedByValue, int line) {
        HirVar v =
                new HirVar(
                        nextVarId++,
                        name,
                        VariableKind.PARAMETER,
                        ownerId,
                        kind,
                        false,
                        true,
                        false,
                        true,
                        false,
                        capturedByValue);
        return new HirParam(name, v, v.primitiveKind(), -1, null, -1, null, null, line);
    }

    HirFunction registerFunctionWithId(
            int fnId,
            String name,
            List<HirParam> params,
            List<HirVar> declaredVars,
            List<HirVar> capturedVars,
            PrimitiveKind returnKind,
            String returnNominalDesc,
            List<HirExpr> body,
            int line) {
        String jvmMethod = "fn$" + fnId + "$" + sanitizeIdent(name);
        List<HirVar> allDeclared = new ArrayList<>(params.size() + declaredVars.size());
        Set<Integer> seenVarIds = new java.util.HashSet<>();
        for (HirParam p : params) {
            if (seenVarIds.add(p.var().id())) {
                allDeclared.add(p.var());
            }
        }
        for (HirVar dv : declaredVars) {
            if (seenVarIds.add(dv.id())) {
                allDeclared.add(dv);
            }
        }
        HirFunction fn =
                new HirFunction(
                        fnId,
                        name,
                        jvmMethod,
                        -1,
                        null,
                        false,
                        new String[0],
                        allDeclared,
                        capturedVars,
                        params,
                        params.size(),
                        params.size(),
                        -1,
                        -1,
                        returnKind,
                        -1,
                        PURE_FX,
                        body,
                        line,
                        baseModule.sourceName(),
                        returnNominalDesc != null
                                ? returnNominalDesc
                                : NominalRefTypes.primitiveDesc(returnKind),
                        false);
        functions.put(fnId, fn);
        return fn;
    }

    static String sanitizeIdent(String s) {
        return s == null ? "fn" : s.replaceAll("[^A-Za-z0-9_$]", "_");
    }

    /** The function that {@code expr} always is, or null when that is only known at run time. */
    HirFunction resolveCallableExpr(HirExpr expr) {
        return switch (definitionOf(expr)) {
            case HirExpr.FunctionRef fr -> functions.get(fr.functionId());
            case HirExpr.FieldGet fg when fg.target() instanceof HirFieldTarget.ModuleExport me ->
                    resolveExport(me.target(), -1);
            case HirExpr.OverloadSelect os ->
                    switch (definitionOf(os.set())) {
                        case HirExpr.MakeOverloadSet set ->
                                resolveCallableExpr(set.operands().get(os.index()));
                        case HirExpr.FieldGet fg
                                when fg.target() instanceof HirFieldTarget.ModuleExport me ->
                                resolveExport(me.target(), os.index());
                        default -> null;
                    };
            default -> null;
        };
    }

    /** What a read of a constant variable was defined as, or else {@code expr} itself. */
    private HirExpr definitionOf(HirExpr expr) {
        HirExpr e = unwrapAnnotations(expr);
        HirExpr def =
                switch (e) {
                    case HirExpr.VarRead r -> localDefs.get(r.var().id());
                    case HirExpr.NameRead r when r.finalBinding() -> topLevelDefs.get(r.name());
                    default -> null;
                };
        return def != null ? definitionOf(def) : e;
    }

    private HirFunction resolveExport(LoweringTargets.ModuleExportTarget target, int overload) {
        return HirAdModuleImporter.importCrossModuleFunction(
                this, target.moduleKey(), target.moduleName(), target.name(), overload);
    }

    HirFunction resolveDirectCallee(HirExpr.Call call) {
        return switch (call.target()) {
            case HirCallTarget.DirectBabble db when db.externalTarget() == null ->
                    functions.get(db.targetFunctionId());
            case HirCallTarget.DirectBabble db -> {
                LoweringTargets.ExportedFunctionTarget ext = db.externalTarget();
                yield HirAdModuleImporter.importCrossModuleFunction(
                        this,
                        ext.moduleKey(),
                        ext.moduleName(),
                        ext.exportName(),
                        ext.overloadAltIndex());
            }
            case HirCallTarget.SelfRecurse sr -> functions.get(sr.functionId());
            case HirCallTarget.Dynamic _ -> resolveCallableExpr(call.receiver());
            default -> null;
        };
    }

    static boolean isCheckpoint(HirFunction fn) {
        return fn.name() != null && fn.name().startsWith("$ad_ckpt$");
    }

    /** Ensures a dedicated non-inlined {@code $ad_ckpt$} copy of {@code fn} exists. */
    HirFunction ensureCheckpointPrimalFn(HirFunction fn) {
        Integer cached = ckptPrimalFnCache.get(fn.id());
        if (cached != null) {
            return functions.get(cached);
        }
        String name = "$ad_ckpt$" + (fn.name() != null ? fn.name() : ("fn" + fn.id()));
        HirFunction cloned = HirAdModuleImporter.cloneLocalFunction(this, fn, name);
        ckptPrimalFnCache.put(fn.id(), cloned.id());
        return cloned;
    }

    static HirExpr unwrapAnnotations(HirExpr e) {
        HirExpr cur = HirRewriter.unwrapTransparent(e);
        while (cur instanceof HirExpr.Annotation a) {
            cur = HirRewriter.unwrapTransparent(a.operand());
        }
        return cur;
    }

    // ---------------------------------------------------------------- Portable HIR builders

    static ExprMeta meta(int line, PrimitiveKind kind) {
        return ExprMeta.of(line, kind);
    }

    /** The standard library module {@code name}, which every module can import. */
    static HirExpr importStd(String name, int line) {
        var meta = meta(line, PrimitiveKind.NONE);
        return HirExpr.Call.dynamic(
                new HirExpr.NameRead("import", true, true, meta),
                List.of(HirCallArg.positional(new HirExpr.Const(name, meta))),
                null,
                null,
                new CallSite(null, line, "import", new String[] {""}),
                meta);
    }

    static HirExpr constNull(int line) {
        return new HirExpr.Const(null, meta(line, PrimitiveKind.NONE));
    }

    static HirExpr constBool(boolean v, int line) {
        return new HirExpr.Const(v, meta(line, PrimitiveKind.BOOL));
    }

    static HirExpr constInt(int v, int line) {
        return new HirExpr.Const(v, meta(line, PrimitiveKind.INT));
    }

    static HirExpr constDouble(double v, int line) {
        return new HirExpr.Const(v, meta(line, PrimitiveKind.DOUBLE));
    }

    static HirExpr constFloatScalar(double v, PrimitiveKind kind, int line) {
        return switch (kind) {
            case DOUBLE -> new HirExpr.Const(v, meta(line, PrimitiveKind.DOUBLE));
            case FLOAT -> new HirExpr.Const((float) v, meta(line, PrimitiveKind.FLOAT));
            case FLOAT16 ->
                    new HirExpr.Const(
                            Float16.fromFloat((float) v), meta(line, PrimitiveKind.FLOAT16));
            case BFLOAT16 ->
                    new HirExpr.Const(
                            BFloat16.fromFloat((float) v), meta(line, PrimitiveKind.BFLOAT16));
            default -> new HirExpr.Const(v, meta(line, PrimitiveKind.DOUBLE));
        };
    }

    static HirExpr varRead(HirVar v, int line) {
        return new HirExpr.VarRead(v, meta(line, v.primitiveKind()));
    }

    static HirExpr def(HirVar v, HirExpr val, int line) {
        return new HirExpr.Def(
                v.name(),
                LEXICAL_DEF,
                v,
                coerceToKind(val, v.primitiveKind(), line),
                meta(line, v.primitiveKind()));
    }

    static HirExpr assign(HirVar v, HirExpr val, int line) {
        return new HirExpr.VarAssign(
                v,
                null,
                coerceToKind(val, v.primitiveKind(), line),
                v.name(),
                null,
                meta(line, v.primitiveKind()));
    }

    static HirExpr block(
            List<HirExpr> stmts, List<HirVar> vars, PrimitiveKind resultKind, int line) {
        if (stmts.isEmpty()) {
            return constNull(line);
        }
        if (stmts.size() == 1 && (vars.isEmpty())) {
            return coerceToKind(stmts.get(0), resultKind, line);
        }
        List<HirExpr> copy = new ArrayList<>(stmts);
        int last = copy.size() - 1;
        copy.set(last, coerceToKind(copy.get(last), resultKind, line));
        return new HirExpr.Block(copy, false, new String[0], vars, -1, meta(line, resultKind));
    }

    static HirExpr coerceToKind(HirExpr expr, PrimitiveKind target, int line) {
        PrimitiveKind actual = expr.meta().kind();
        PrimitiveKind want = target;
        if (actual == want) {
            return expr;
        }
        if (want == PrimitiveKind.NONE || actual == PrimitiveKind.NONE) {
            return HirExpr.Coerce.convert(expr, want, meta(line, want));
        }
        return HirExpr.Coerce.provenConvert(expr, want, meta(line, want));
    }

    static PrimitiveKind arithKind(PrimitiveKind floatKind) {
        return floatKind == PrimitiveKind.DOUBLE ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
    }

    static HirExpr scalarNeg(HirExpr a, PrimitiveKind kind, int line) {
        PrimitiveKind ak = arithKind(kind);
        return coerceToKind(
                new HirExpr.Unary(
                        HirExpr.UnaryOp.NEGATE, coerceToKind(a, ak, line), null, meta(line, ak)),
                kind,
                line);
    }

    static HirExpr scalarBin(
            HirExpr.BinaryOp op, HirExpr a, HirExpr b, PrimitiveKind kind, int line) {
        PrimitiveKind ak = arithKind(kind);
        return coerceToKind(
                new HirExpr.Binary(
                        op,
                        coerceToKind(a, ak, line),
                        coerceToKind(b, ak, line),
                        null,
                        null,
                        meta(line, ak)),
                kind,
                line);
    }

    static HirExpr scalarCmp(
            HirExpr.BinaryOp op, HirExpr a, HirExpr b, PrimitiveKind kind, int line) {
        PrimitiveKind ak = kind == PrimitiveKind.INT ? PrimitiveKind.INT : arithKind(kind);
        return new HirExpr.Binary(
                op,
                coerceToKind(a, ak, line),
                coerceToKind(b, ak, line),
                null,
                null,
                meta(line, PrimitiveKind.BOOL));
    }

    static HirExpr intBin(HirExpr.BinaryOp op, HirExpr a, HirExpr b, int line) {
        PrimitiveKind out = op.isComparison() ? PrimitiveKind.BOOL : PrimitiveKind.INT;
        return new HirExpr.Binary(
                op,
                coerceToKind(a, PrimitiveKind.INT, line),
                coerceToKind(b, PrimitiveKind.INT, line),
                null,
                null,
                meta(line, out));
    }

    static HirExpr refNeqNull(HirExpr expr, int line) {
        return new HirExpr.Binary(
                HirExpr.BinaryOp.NEQ,
                coerceToKind(expr, PrimitiveKind.NONE, line),
                constNull(line),
                null,
                null,
                meta(line, PrimitiveKind.BOOL));
    }

    static HirExpr refEqNull(HirExpr expr, int line) {
        return new HirExpr.Binary(
                HirExpr.BinaryOp.EQ,
                coerceToKind(expr, PrimitiveKind.NONE, line),
                constNull(line),
                null,
                null,
                meta(line, PrimitiveKind.BOOL));
    }

    static HirExpr mathSqrt(HirExpr x, int line) {
        return HirExpr.Call.javaMethod(
                constNull(line),
                "Math",
                line,
                true,
                MATH_SQRT,
                List.of(coerceToKind(x, PrimitiveKind.DOUBLE, line)),
                meta(line, PrimitiveKind.DOUBLE));
    }

    static HirExpr mathAbs(HirExpr x, int line) {
        return HirExpr.Call.javaMethod(
                constNull(line),
                "Math",
                line,
                true,
                MATH_ABS,
                List.of(coerceToKind(x, PrimitiveKind.DOUBLE, line)),
                meta(line, PrimitiveKind.DOUBLE));
    }

    static HirExpr mathMax(HirExpr a, HirExpr b, int line) {
        return HirExpr.Call.javaMethod(
                constNull(line),
                "Math",
                line,
                true,
                MATH_MAX,
                List.of(
                        coerceToKind(a, PrimitiveKind.DOUBLE, line),
                        coerceToKind(b, PrimitiveKind.DOUBLE, line)),
                meta(line, PrimitiveKind.DOUBLE));
    }

    static HirExpr mathMin(HirExpr a, HirExpr b, int line) {
        return HirExpr.Call.javaMethod(
                constNull(line),
                "Math",
                line,
                true,
                MATH_MIN,
                List.of(
                        coerceToKind(a, PrimitiveKind.DOUBLE, line),
                        coerceToKind(b, PrimitiveKind.DOUBLE, line)),
                meta(line, PrimitiveKind.DOUBLE));
    }

    static HirExpr mathCopySign(HirExpr a, HirExpr b, int line) {
        return HirExpr.Call.javaMethod(
                constNull(line),
                "Math",
                line,
                true,
                MATH_COPYSIGN,
                List.of(
                        coerceToKind(a, PrimitiveKind.DOUBLE, line),
                        coerceToKind(b, PrimitiveKind.DOUBLE, line)),
                meta(line, PrimitiveKind.DOUBLE));
    }

    static HirExpr throwMsg(String message, PrimitiveKind expectedKind, int line) {
        HirExpr ex =
                HirExpr.Call.javaConstructor(
                        null,
                        "exception",
                        true,
                        BABBLE_EX_CTOR,
                        List.of(new HirExpr.Const(message, meta(line, PrimitiveKind.NONE))),
                        meta(line, PrimitiveKind.NONE));
        return new HirExpr.Throw(ex, true, meta(line, expectedKind));
    }

    static HirExpr tupleCreate(List<HirExpr> elems, int line) {
        List<HirCallArg> args = new ArrayList<>(elems.size());
        for (HirExpr e : elems) {
            args.add(HirCallArg.positional(coerceToKind(e, PrimitiveKind.NONE, line)));
        }
        return HirExpr.Call.coreCollection("tuple", args, meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tupleGet(HirExpr tup, int idx, PrimitiveKind elemKind, int line) {
        HirExpr raw =
                HirExpr.Call.coreMethod(
                        coerceToKind(tup, PrimitiveKind.NONE, line),
                        null,
                        line,
                        "tuple",
                        "get",
                        List.of(constInt(idx, line)),
                        meta(line, PrimitiveKind.NONE));
        return coerceToKind(raw, elemKind, line);
    }

    static HirExpr listNewEmpty(int line) {
        return HirExpr.Call.coreCollection("list", List.of(), meta(line, PrimitiveKind.NONE));
    }

    static HirExpr listSize(HirExpr list, int line) {
        return HirExpr.Call.javaMethod(
                coerceToKind(list, PrimitiveKind.NONE, line),
                "list",
                line,
                false,
                LIST_SIZE,
                List.of(),
                meta(line, PrimitiveKind.INT));
    }

    static HirExpr listGet(HirExpr list, HirExpr idx, PrimitiveKind elemKind, int line) {
        HirExpr raw =
                HirExpr.Call.javaMethod(
                        coerceToKind(list, PrimitiveKind.NONE, line),
                        "list",
                        line,
                        false,
                        LIST_GET,
                        List.of(coerceToKind(idx, PrimitiveKind.INT, line)),
                        meta(line, PrimitiveKind.NONE));
        return coerceToKind(raw, elemKind, line);
    }

    static HirExpr listAdd(HirExpr list, HirExpr elem, int line) {
        return HirExpr.Call.javaMethod(
                coerceToKind(list, PrimitiveKind.NONE, line),
                "list",
                line,
                false,
                LIST_ADD,
                List.of(coerceToKind(elem, PrimitiveKind.NONE, line)),
                meta(line, PrimitiveKind.BOOL));
    }

    static HirExpr listSet(HirExpr list, HirExpr idx, HirExpr elem, int line) {
        return HirExpr.Call.javaMethod(
                coerceToKind(list, PrimitiveKind.NONE, line),
                "list",
                line,
                false,
                LIST_SET,
                List.of(
                        coerceToKind(idx, PrimitiveKind.INT, line),
                        coerceToKind(elem, PrimitiveKind.NONE, line)),
                meta(line, PrimitiveKind.NONE));
    }

    HirExpr arrayNewOfSize(Type.Array arrayType, HirExpr sizeExpr, int line) {
        Type elemT = arrayType.element();
        PrimitiveKind ek = PrimitiveKind.storageOf(elemT);
        String babbleTypeId = elemT instanceof InstanceType it ? it.descriptor().id : null;
        boolean isIface =
                babbleTypeId != null && baseModule.allInterfaceJvmNames().containsKey(babbleTypeId);
        Class<?> compCls = ek.isPrimitive() ? null : Object.class;
        HirArrayElementType elemType =
                HirArrayElementType.from(ek, babbleTypeId, isIface, 0, compCls);
        return HirExpr.Intrinsic.arrayCreate(
                LoweringTargets.ArrayCreationKind.SIZE,
                ek,
                elemType,
                babbleTypeId != null ? resolveRecordJvmName(babbleTypeId) : "java/lang/Object",
                false,
                compCls,
                List.of(coerceToKind(sizeExpr, PrimitiveKind.INT, line)),
                meta(line, PrimitiveKind.NONE));
    }

    HirExpr arraySize(Type.Array arrayType, HirExpr arrExpr, int line) {
        PrimitiveKind ek = PrimitiveKind.storageOf(arrayType.element());
        return HirExpr.Intrinsic.arrayOp(
                LoweringTargets.ArrayOpKind.SIZE,
                coerceToKind(arrExpr, PrimitiveKind.NONE, line),
                "arr",
                ek,
                primArrayJavaClass(ek),
                primJavaClass(ek),
                List.of(),
                meta(line, PrimitiveKind.INT));
    }

    HirExpr arrayGet(Type.Array arrayType, HirExpr arrExpr, HirExpr idxExpr, int line) {
        PrimitiveKind ek = PrimitiveKind.storageOf(arrayType.element());
        return HirExpr.Intrinsic.arrayOp(
                LoweringTargets.ArrayOpKind.GET,
                coerceToKind(arrExpr, PrimitiveKind.NONE, line),
                "arr",
                ek,
                primArrayJavaClass(ek),
                primJavaClass(ek),
                List.of(coerceToKind(idxExpr, PrimitiveKind.INT, line)),
                meta(line, ek));
    }

    HirExpr arraySet(
            Type.Array arrayType, HirExpr arrExpr, HirExpr idxExpr, HirExpr valExpr, int line) {
        PrimitiveKind ek = PrimitiveKind.storageOf(arrayType.element());
        return HirExpr.Intrinsic.arrayOp(
                LoweringTargets.ArrayOpKind.SET,
                coerceToKind(arrExpr, PrimitiveKind.NONE, line),
                "arr",
                ek,
                primArrayJavaClass(ek),
                primJavaClass(ek),
                List.of(
                        coerceToKind(idxExpr, PrimitiveKind.INT, line),
                        coerceToKind(valExpr, ek, line)),
                meta(line, ek));
    }

    HirExpr recordFieldGet(
            ParamTreeNode.RecordNode rec, HirExpr instanceExpr, int fieldPos, int line) {
        PrimitiveKind kind = rec.fields().get(fieldPos).storageKind();
        HirClass local = localClassesByShapeId.get(rec.shapeId());
        return HirExpr.FieldGet.thisField(
                coerceToKind(instanceExpr, PrimitiveKind.NONE, line),
                null,
                local != null ? local.id() : -1,
                local != null ? null : recordJvmName(rec),
                rec.memberIndices()[fieldPos],
                rec.fieldNames().get(fieldPos),
                kind,
                true,
                true,
                meta(line, kind),
                rec.constructor().paramJvmDescriptors()[fieldPos]);
    }

    HirExpr recordConstruct(
            ParamTreeNode.RecordNode rec,
            HirExpr templateInstance,
            List<HirExpr> fieldValues,
            int line) {
        TypeDescriptor.FastCtor ctor = rec.constructor();
        HirClass local = localClassesByShapeId.get(rec.shapeId());
        PrimitiveKind[] kinds = ctor.paramKinds();
        List<HirExpr> args = new ArrayList<>(kinds.length);
        for (int i = 0; i < kinds.length; i++) {
            args.add(coerceToKind(fieldValues.get(i), kinds[i], line));
        }
        return new HirExpr.DirectNew(
                local != null ? local.id() : -1,
                rec.shapeId(),
                recordJvmName(rec),
                0,
                ctor.plain(),
                coerceToKind(templateInstance, PrimitiveKind.NONE, line),
                true,
                kinds,
                ctor.optionalBits(),
                args,
                identityBinding(kinds.length),
                meta(line, PrimitiveKind.NONE).withUnique(true),
                ctor.paramJvmDescriptors(),
                ctor.valueType(),
                ctor.directJvmInit(),
                ctor.singletonBabbleClass());
    }

    private String recordJvmName(ParamTreeNode.RecordNode rec) {
        return rec.descriptor() != null
                ? resolveRecordJvmName(rec.shapeId())
                : rec.seen().jvmName();
    }

    private String resolveRecordJvmName(String shapeId) {
        HirClass local = localClassesByShapeId.get(shapeId);
        return local != null ? local.jvmName() : allClassJvmNames.get(shapeId);
    }

    static LoweringTargets.ArgumentBinding identityBinding(int arity) {
        int[] map = new int[arity];
        for (int i = 0; i < arity; i++) {
            map[i] = i;
        }
        return new LoweringTargets.ArgumentBinding(
                map, arity, false, 0, -1, null, null, PrimitiveKind.NONE, null, false);
    }

    /**
     * The position in {@code call} of the argument for each parameter of {@code callee}, or -1
     * where the call leaves it out. Null when an argument stands for several parameters or the
     * other way round.
     */
    static int[] argumentsOf(HirExpr.Call call, HirFunction callee) {
        LoweringTargets.ArgumentBinding binding =
                switch (call.target()) {
                    case HirCallTarget.DirectBabble db -> db.binding();
                    case HirCallTarget.Dynamic dyn -> dyn.binding();
                    case HirCallTarget.SelfRecurse sr -> sr.binding();
                    default -> null;
                };
        if (callee.restIndex() >= 0) {
            return null;
        }
        if (binding == null
                && call.args().size() == callee.params().size()
                && call.args().stream().allMatch(a -> a.name() == null && !a.spread())) {
            binding = identityBinding(call.args().size());
        }
        if (binding == null || binding.paramToArg() == null) {
            return null;
        }
        int[] map = Arrays.copyOf(binding.paramToArg(), callee.params().size());
        for (int p = binding.paramToArg().length; p < map.length; p++) {
            map[p] = -1;
        }
        return map;
    }

    /** A function that {@code expr} stands for and that is called with {@code arity} arguments. */
    HirFunction resolveCallback(HirExpr expr, int arity) {
        HirFunction fn = resolveCallableExpr(expr);
        return fn != null ? withDefaults(fn, p -> p < arity) : null;
    }

    /** As {@link #resolveCallback}, for a function that has to be known. */
    HirFunction requireCallback(HirExpr expr, int arity) {
        HirFunction fn = resolveCallback(expr, arity);
        if (fn == null) {
            throw new BabbleException(
                    "Cannot tell which function is differentiated at line " + expr.meta().line());
        }
        return fn;
    }

    /** {@code fn} without the parameters that are not {@code supplied}: they get their default. */
    HirFunction withDefaults(HirFunction fn, IntPredicate supplied) {
        BitSet left = new BitSet();
        for (int p = 0; p < fn.params().size(); p++) {
            left.set(p, !supplied.test(p));
        }
        if (left.isEmpty()) {
            return fn;
        }
        String key = fn.id() + "::defaults::" + left;
        Integer known = specFnCache.get(key);
        if (known != null) {
            return functions.get(known);
        }
        HirFunction copy = HirAdModuleImporter.cloneLocalFunction(this, fn, fn.name());
        List<HirParam> params = new ArrayList<>();
        List<HirVar> declared = new ArrayList<>(copy.declaredVars());
        List<HirExpr> body = new ArrayList<>();
        for (int p = 0; p < copy.params().size(); p++) {
            HirParam param = copy.params().get(p);
            if (left.get(p)) {
                declared.add(param.var());
                body.add(def(param.var(), param.defaultValue(), fn.line()));
            } else {
                params.add(param);
            }
        }
        body.addAll(copy.body());
        HirFunction out =
                registerFunctionWithId(
                        copy.id(),
                        copy.name(),
                        params,
                        declared,
                        copy.capturedVars(),
                        copy.returnKind(),
                        copy.returnNominalDescriptor(),
                        body,
                        copy.line());
        specFnCache.put(key, out.id());
        return out;
    }

    /** {@code fn}, which {@code expr} stands for if it is known, called with {@code args}. */
    static HirExpr callFunction(
            HirFunction fn, HirExpr expr, List<HirExpr> args, PrimitiveKind kind, int line) {
        return fn != null && fn.capturedVars().isEmpty()
                ? callDirectFn(fn, args, line)
                : callDynamicFn(expr, args, kind, line);
    }

    /** A write of {@code callee} to a list or an array of its caller has no derivative. */
    static void requireNoWrites(HirFunction callee, int line) {
        if (callee.params().stream().anyMatch(HirParam::isMut)) {
            throw new BabbleException(
                    "Cannot differentiate a call of a function that changes its parameters at line "
                            + line);
        }
    }

    /** The error for an active expression that has no derivative rule. */
    static BabbleException unsupported(HirExpr e) {
        String what =
                switch (e) {
                    case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayCreate ->
                            "the creation of an array";
                    case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayOp ao ->
                            "array operation " + ao.kind().name().toLowerCase(Locale.ROOT);
                    case HirExpr.Intrinsic _ -> "an operation on arrays or slices";
                    case HirExpr.Try _ -> "try/catch";
                    case HirExpr.Call c when c.target() instanceof HirCallTarget.JavaMethod jm -> {
                        Method m = jm.target().method();
                        yield m.getDeclaringClass().getSimpleName() + "." + m.getName();
                    }
                    case HirExpr.Call _ -> "a call of an unknown function";
                    default -> e.getClass().getSimpleName();
                };
        return new BabbleException("Cannot differentiate " + what + " at line " + e.meta().line());
    }

    static HirExpr callDirectFn(HirFunction fn, List<HirExpr> args, int line) {
        return callDirectFnWithMeta(fn, args, meta(line, fn.returnKind()));
    }

    static HirExpr callDirectFnWithMeta(HirFunction fn, List<HirExpr> args, ExprMeta callMeta) {
        int line = callMeta.line();
        List<HirExpr> coerced = new ArrayList<>(args.size());
        for (int i = 0; i < args.size(); i++) {
            PrimitiveKind pk =
                    i < fn.params().size() ? fn.params().get(i).kind() : PrimitiveKind.NONE;
            coerced.add(coerceToKind(args.get(i), pk, line));
        }
        HirExpr raw =
                HirExpr.Call.directBabble(
                        new HirExpr.FunctionRef(fn.id(), meta(line, PrimitiveKind.NONE)),
                        fn.id(),
                        coerced,
                        identityBinding(coerced.size()),
                        callMeta.withKind(fn.returnKind()));
        return coerceToKind(raw, callMeta.kind(), line);
    }

    static HirExpr callDynamicFn(
            HirExpr callee, List<HirExpr> args, PrimitiveKind retKind, int line) {
        List<HirCallArg> callArgs = new ArrayList<>(args.size());
        for (HirExpr a : args) {
            callArgs.add(HirCallArg.positional(a));
        }
        String[] argTexts = new String[args.size()];
        Arrays.fill(argTexts, "");
        return HirExpr.Call.dynamic(
                coerceToKind(callee, PrimitiveKind.NONE, line),
                callArgs,
                null,
                null,
                new CallSite(null, line, "fn", argTexts),
                meta(line, retKind));
    }

    // Compact delegations to HirAdTensorOps
    static String dtypeNameOf(PrimitiveKind k) {
        return HirAdTensorOps.dtypeNameOf(k);
    }

    static PrimitiveKind primKindOfDtype(String dt) {
        return HirAdTensorOps.primKindOfDtype(dt);
    }

    static HirExpr tensorDim(HirExpr t, int ax, int l) {
        return HirAdTensorOps.tensorDim(t, ax, l);
    }

    static HirExpr tensorDimDynamic(HirExpr t, HirExpr ax, int l) {
        return HirAdTensorOps.tensorDimDynamic(t, ax, l);
    }

    static HirExpr tensorRank(HirExpr t, int l) {
        return HirAdTensorOps.tensorRank(t, l);
    }

    static HirExpr tensorSize(HirExpr t, int l) {
        return HirAdTensorOps.tensorSize(t, l);
    }

    static List<HirExpr> extractRuntimeDims(HirExpr t, TensorShape s, int l) {
        return HirAdTensorOps.extractRuntimeDims(t, s, l);
    }

    static HirExpr tensorZerosLike(HirExpr t, PrimitiveKind ek, TensorShape s, int l) {
        return HirAdTensorOps.tensorZerosLike(t, ek, s, l);
    }

    static HirExpr tensorOnesLike(HirExpr t, PrimitiveKind ek, TensorShape s, int l) {
        return HirAdTensorOps.tensorOnesLike(t, ek, s, l);
    }

    static HirExpr tensorZeros(String dt, List<HirExpr> d, int l) {
        return HirAdTensorOps.tensorZeros(dt, d, l);
    }

    static HirExpr tensorFull(String dt, HirExpr v, List<HirExpr> d, int l) {
        return HirAdTensorOps.tensorFull(dt, v, d, l);
    }

    static HirExpr tensorOf(String dt, List<HirExpr> d, List<HirExpr> e, int l) {
        return HirAdTensorOps.tensorOf(dt, d, e, l);
    }

    static HirExpr tensorCast(HirExpr t, String dt, int l) {
        return HirAdTensorOps.tensorCast(t, dt, l);
    }

    static HirExpr tensorUnary(String op, HirExpr t, String dt, int l) {
        return HirAdTensorOps.tensorUnary(op, t, dt, l);
    }

    static HirExpr tensorBinary(
            String op, HirExpr a, HirExpr b, String dt, TensorShape s, int[] lb, int[] rb, int l) {
        return HirAdTensorOps.tensorBinary(op, a, b, dt, s, lb, rb, l);
    }

    static HirExpr tensorBinaryScalar(
            String op, HirExpr t, HirExpr s, String dt, boolean left, int l) {
        return HirAdTensorOps.tensorBinaryScalar(op, t, s, dt, left, l);
    }

    static HirExpr tensorWhere(HirExpr c, HirExpr a, HirExpr b, String dt, int l) {
        return HirAdTensorOps.tensorWhere(c, a, b, dt, l);
    }

    static HirExpr tensorClamp(HirExpr t, HirExpr lo, HirExpr hi, String dt, int l) {
        return HirAdTensorOps.tensorClamp(t, lo, hi, dt, l);
    }

    static HirExpr tensorReduce(String op, HirExpr t, int[] ax, boolean kd, String dt, int l) {
        return HirAdTensorOps.tensorReduce(op, t, ax, kd, dt, l);
    }

    static HirExpr tensorReshape(HirExpr t, List<HirExpr> d, String dt, int l) {
        return HirAdTensorOps.tensorReshape(t, d, dt, l);
    }

    static HirExpr tensorTranspose(HirExpr t, int a0, int a1, String dt, int l) {
        return HirAdTensorOps.tensorTranspose(t, a0, a1, dt, l);
    }

    static HirExpr tensorPermute(HirExpr t, int[] p, String dt, int l) {
        return HirAdTensorOps.tensorPermute(t, p, dt, l);
    }

    static HirExpr tensorUnsqueeze(HirExpr t, int ax, String dt, int l) {
        return HirAdTensorOps.tensorUnsqueeze(t, ax, dt, l);
    }

    static HirExpr tensorSqueeze(HirExpr t, int ax, String dt, int l) {
        return HirAdTensorOps.tensorSqueeze(t, ax, dt, l);
    }

    static HirExpr tensorSlice(
            HirExpr t, int ax, HirExpr st, HirExpr en, HirExpr sp, String dt, int l) {
        return HirAdTensorOps.tensorSlice(t, ax, st, en, sp, dt, l);
    }

    static HirExpr tensorIndex(HirExpr t, int ax, HirExpr idx, String dt, int l) {
        return HirAdTensorOps.tensorIndex(t, ax, idx, dt, l);
    }

    static HirExpr tensorUnfold(HirExpr t, int ax, HirExpr sz, HirExpr st, String dt, int l) {
        return HirAdTensorOps.tensorUnfold(t, ax, sz, st, dt, l);
    }

    static HirExpr tensorSliceUpdate(HirExpr b, int ax, HirExpr st, HirExpr s, String dt, int l) {
        return HirAdTensorOps.tensorSliceUpdate(b, ax, st, s, dt, l);
    }

    static HirExpr tensorGather(HirExpr t, int ax, HirExpr idx, String dt, int l) {
        return HirAdTensorOps.tensorGather(t, ax, idx, dt, l);
    }

    static HirExpr tensorScatterAdd(HirExpr b, int ax, HirExpr idx, HirExpr s, String dt, int l) {
        return HirAdTensorOps.tensorScatterAdd(b, ax, idx, s, dt, l);
    }

    static HirExpr tensorMatmul(HirExpr a, HirExpr b, String dt, String acc, int l) {
        return HirAdTensorOps.tensorMatmul(a, b, dt, acc, l);
    }

    static HirExpr tensorEinsum(String sp, List<HirExpr> ops, String dt, int l) {
        return HirAdTensorOps.tensorEinsum(sp, ops, dt, l);
    }

    static HirExpr tensorItem(HirExpr t, PrimitiveKind ek, int l) {
        return HirAdTensorOps.tensorItem(t, ek, l);
    }

    static HirExpr tensorGet(HirExpr t, List<HirExpr> c, PrimitiveKind ek, int l) {
        return HirAdTensorOps.tensorGet(t, c, ek, l);
    }

    static Class<?> primJavaClass(PrimitiveKind k) {
        return switch (k) {
            case BYTE -> byte.class;
            case SHORT, FLOAT16, BFLOAT16 -> short.class;
            case INT -> int.class;
            case LONG -> long.class;
            case FLOAT -> float.class;
            case DOUBLE -> double.class;
            case BOOL -> boolean.class;
            case CHAR -> char.class;
            case NONE -> Object.class;
        };
    }

    static Class<?> primArrayJavaClass(PrimitiveKind k) {
        return primJavaClass(k).arrayType();
    }

    private static LoweringTargets.JavaCallTarget reflectJavaTarget(
            Class<?> cls, String name, boolean isStatic, Class<?>... params) {
        try {
            Method m = cls.getMethod(name, params);
            return new LoweringTargets.JavaCallTarget(m, isStatic, false, false);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static LoweringTargets.JavaConstructorTarget reflectExCtor() {
        try {
            return new LoweringTargets.JavaConstructorTarget(
                    BabbleException.class.getConstructor(String.class), false);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The name of the {@code mode} derivative of {@code fn}; checkpoints stay recognizable. */
    static String derivativeName(HirFunction fn, String mode) {
        String name = fn.name() != null ? fn.name() : "fn";
        String checkpoint = "$ad_ckpt$";
        return name.startsWith(checkpoint)
                ? checkpoint + mode + "$" + name.substring(checkpoint.length())
                : "$ad_" + mode + "$" + name;
    }
}
