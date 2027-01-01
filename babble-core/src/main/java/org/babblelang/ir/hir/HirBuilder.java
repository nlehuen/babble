package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.ResolvedTarget;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedLoweringData;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypeRef;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;
import org.babblelang.runtime.jvm.Operators;

/**
 * Translates an AST-free {@link TypedProgramTree} and its {@link TypedLoweringData} into an {@link
 * HirModule} ({@code BIP014-I1}, {@code BIP053-I1}).
 *
 * <p>Coordinates {@link HirDeclLowerer}, {@link HirCallLowerer}, and {@link HirMatchLowerer}; all
 * HIR lowering, optimization passes, and bytecode/Wasm emitters are completely AST-free and {@code
 * ScopeAnalysis}-free.
 */
public final class HirBuilder {
    final String className;
    final String sourceName;
    final TypedProgramTree tree;
    final TypedLoweringData lowering;
    final HirDeclLowerer declLowerer;
    final HirCallLowerer callLowerer;
    final HirMatchLowerer matchLowerer;

    final Map<String, String> allInterfaceJvmNames = new LinkedHashMap<>();
    final Map<String, String> allClassJvmNames = new LinkedHashMap<>();
    final Map<String, String> ownInterfaceJvmNames = new LinkedHashMap<>();
    final Map<String, String> ownClassJvmNames = new LinkedHashMap<>();
    final Map<String, String> localClassJvmNamesById = new LinkedHashMap<>();
    final Map<String, Integer> localClassIdsByShapeId = new LinkedHashMap<>();

    final Map<Integer, Integer> interfaceIds = new HashMap<>();
    final Map<Integer, Integer> classIds = new HashMap<>();
    final Map<Integer, Integer> functionIds = new HashMap<>();
    final Map<Integer, String> compiledClassJvmNames = new HashMap<>();
    final Map<Integer, List<Class<?>>> classJavaInterfaces = new HashMap<>();
    final Map<Integer, List<String>> classImplementedJvm = new HashMap<>();
    final Map<Integer, Integer> methodOwnerClassIds = new HashMap<>();
    final Map<Integer, Integer> initIds = new HashMap<>();
    final Map<Integer, String> methodMemberNames = new HashMap<>();
    final Map<Integer, String> functionJvmNames = new HashMap<>();
    private final Map<BindingId, HirVar> vars = new HashMap<>();

    final List<Integer> orderedInterfaces = new ArrayList<>();
    final List<Integer> orderedClasses = new ArrayList<>();
    final List<Integer> orderedFunctions = new ArrayList<>();
    final Set<HirExpr> fileScopeNameReads = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<HirExpr> nonCyclicImports = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<HirExpr> publicStaticDefSelects = Collections.newSetFromMap(new IdentityHashMap<>());

    int nextOwnerId = 1;
    int nextVarId = 1;
    int functionCount = 0;

    int currentCallableId = -1;

    /**
     * Parameters that closures capture only to read a {@code dim} from their shape, by callable.
     */
    final Map<Integer, Set<HirVar>> dimCaptures = new HashMap<>();

    private final java.util.Deque<Map<String, HirVar>> activeNamedVars =
            new java.util.ArrayDeque<>();

    void pushVarScope() {
        activeNamedVars.push(new HashMap<>());
    }

    void popVarScope() {
        if (!activeNamedVars.isEmpty()) {
            activeNamedVars.pop();
        }
    }

    void bindActiveVar(String name, HirVar var) {
        if (name != null && var != null && !activeNamedVars.isEmpty()) {
            activeNamedVars.peek().put(name, var);
        }
    }

    HirVar lookupActiveVar(String name) {
        for (Map<String, HirVar> frame : activeNamedVars) {
            HirVar v = frame.get(name);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    int currentEnclosingClassId() {
        return currentCallableId > 0 ? methodOwnerClassIds.getOrDefault(currentCallableId, -1) : -1;
    }

    HirVar freshTempVar(String name, PrimitiveKind kind) {
        int ownerId = currentCallableId > 0 ? functionIds.getOrDefault(currentCallableId, 0) : 0;
        return new HirVar(
                nextVarId++,
                name,
                org.babblelang.analysis.model.VariableKind.DEFINITION,
                ownerId,
                kind,
                false,
                true,
                false,
                true,
                false,
                false);
    }

    private HirBuilder(
            String className,
            String sourceName,
            TypedProgramTree tree,
            Map<String, String> knownInterfaceJvmNames,
            Map<String, String> knownClassJvmNames) {
        this.className = className;
        this.sourceName = sourceName;
        this.tree = tree;
        this.lowering = tree.lowering();
        this.declLowerer = new HirDeclLowerer(this);
        this.callLowerer = new HirCallLowerer(this);
        this.matchLowerer = new HirMatchLowerer(this);
        if (knownInterfaceJvmNames != null) {
            this.allInterfaceJvmNames.putAll(knownInterfaceJvmNames);
        }
        if (knownClassJvmNames != null) {
            this.allClassJvmNames.putAll(knownClassJvmNames);
        }
    }

    public static HirModule build(
            String className,
            String sourceName,
            TypedProgramTree tree,
            Map<String, String> knownInterfaceJvmNames,
            Map<String, String> knownClassJvmNames) {
        return new HirBuilder(
                        className, sourceName, tree, knownInterfaceJvmNames, knownClassJvmNames)
                .run();
    }

    private HirModule run() {
        // Pass 1: discover all interfaces, classes/objects, and function literals and assign stable
        // IDs & JVM names.
        declLowerer.discoverAll();

        // Pass 2: lower top-level statements, functions, classes, and interfaces to HIR.
        List<HirExpr> topLevel = new ArrayList<>(tree.topLevelStatements().size());
        for (TypedExpr expr : tree.topLevelStatements()) {
            topLevel.add(lowerExpr(expr));
        }

        Map<Integer, HirFunction> hirFunctions = new LinkedHashMap<>();
        for (int cid : orderedFunctions) {
            HirFunction fn = declLowerer.lowerFunction(cid);
            hirFunctions.put(fn.id(), fn);
        }
        dimCaptures.forEach((cid, vars) ->
                hirFunctions.computeIfPresent(
                        functionIds.get(cid), (_, fn) -> fn.withMoreCaptures(vars)));

        Map<Integer, HirClass> hirClasses = new LinkedHashMap<>();
        for (int tid : orderedClasses) {
            HirClass cls = declLowerer.lowerClass(tid);
            hirClasses.put(cls.id(), cls);
        }

        Map<Integer, HirInterface> hirInterfaces = new LinkedHashMap<>();
        for (int tid : orderedInterfaces) {
            HirInterface iface = declLowerer.lowerInterface(tid);
            hirInterfaces.put(iface.id(), iface);
        }

        // Pass 3: BIP034-D6 inductive non-escaping header & self-class definite-init analysis.
        HirNameInitAnalysis.annotate(
                topLevel,
                hirFunctions,
                hirClasses,
                hirInterfaces,
                fileScopeNameReads,
                nonCyclicImports,
                publicStaticDefSelects);

        // Pass 4: BIP039-D3 zero-cost guard narrowing anchors.
        HirNarrowAnnotator.annotate(topLevel, hirFunctions, hirClasses, hirInterfaces);

        // Pass 5: BIP039-D4 explicit Widen and Convert materialization.
        HirConvertMaterializer.materialize(topLevel, hirFunctions, hirClasses, hirInterfaces);

        String[] exports = tree.exports().toArray(new String[0]);
        String[] topDeclared = tree.topLevelDeclaredNames().toArray(new String[0]);
        boolean[] topFinals = tree.topLevelDeclaredFinals();
        Map<String, BindingInfo> fileBindingsByName = new HashMap<>();
        Set<String> duplicateFileNames = new java.util.HashSet<>();
        for (BindingInfo bi : tree.bindings().values()) {
            if (bi.inFile()
                    && bi.isFileScope()
                    && !bi.isMemberOrStaticDef()
                    && !bi.isValueAxiom()) {
                String nm = bi.id().name();
                if (fileBindingsByName.put(nm, bi) != null) {
                    duplicateFileNames.add(nm);
                }
            }
        }
        for (String dup : duplicateFileNames) {
            fileBindingsByName.remove(dup);
        }
        PrimitiveKind[] topKinds = new PrimitiveKind[topDeclared.length];
        String[] topDescs = new String[topDeclared.length];
        HirFlagSetMeta[] topFlagSets = new HirFlagSetMeta[topDeclared.length];
        for (int i = 0; i < topDeclared.length; i++) {
            BindingInfo bi = fileBindingsByName.get(topDeclared[i]);
            if (bi != null && bi.type() != null && bi.type() != Type.ERROR) {
                PrimitiveKind pk = lowering.bindingKind(bi.id());
                if (pk == PrimitiveKind.NONE) {
                    pk = PrimitiveKind.storageOf(bi.type());
                }
                topKinds[i] = pk;
                topDescs[i] =
                        org.babblelang.analysis.model.NominalRefTypes.encodeParamOrReturn(
                                bi.type(), pk);
                topFlagSets[i] = FlagSetHirBuilder.metaFor(this, bi.type());
            } else {
                topKinds[i] = PrimitiveKind.NONE;
                topDescs[i] = org.babblelang.analysis.model.NominalRefTypes.OBJECT_DESC;
            }
        }
        Map<String, LoweringTargets.ExportedFunctionTarget> ownExportedFunctions =
                declLowerer.collectOwnExportedFunctions(
                        topLevel,
                        hirFunctions,
                        hirClasses,
                        hirInterfaces,
                        exports,
                        topDeclared,
                        topFinals);

        return new HirModule(
                className,
                sourceName,
                tree.fileStartLine(),
                exports,
                topDeclared,
                topFinals,
                topKinds,
                topDescs,
                topFlagSets,
                topLevel,
                hirFunctions,
                hirClasses,
                hirInterfaces,
                declLowerer.collectAllTypeHierarchies(),
                allInterfaceJvmNames,
                allClassJvmNames,
                ownInterfaceJvmNames,
                ownClassJvmNames,
                ownExportedFunctions,
                nextVarId,
                nextOwnerId,
                lowering.wasmImports(),
                HirTensorSymMeta.collect(this));
    }

    int ownerIdOf(BindingInfo bi) {
        if (bi == null) {
            return 0;
        }
        int tid = bi.ownerTypeDeclId();
        if (tid > 0) {
            Integer clsId = classIds.get(tid);
            if (clsId != null) {
                return clsId;
            }
            Integer ifaceId = interfaceIds.get(tid);
            if (ifaceId != null) {
                return ifaceId;
            }
            return 0;
        }
        int cid = bi.ownerCallableId();
        if (cid > 0) {
            Integer fnId = functionIds.get(cid);
            if (fnId != null) {
                return fnId;
            }
            Integer initId = initIds.get(cid);
            if (initId != null) {
                return initId;
            }
        }
        return 0;
    }

    private List<HirVar> typeRefVars(List<TypedTypeRef> typeRefs) {
        if (typeRefs == null || typeRefs.isEmpty()) {
            return List.of();
        }
        List<HirVar> out = new ArrayList<>();
        for (TypedTypeRef ref : typeRefs) {
            HirVar v = hirVar(ref.rootBinding());
            if (v != null && !out.contains(v)) {
                out.add(v);
            }
        }
        return out;
    }

    HirVar hirVar(BindingId id) {
        if (id == null) {
            return null;
        }
        BindingInfo bi = tree.bindingInfo(id);
        if (bi == null || !bi.isFrameVar()) {
            return null;
        }
        return vars.computeIfAbsent(
                id,
                bid -> {
                    PrimitiveKind pk = lowering.bindingKind(bid);
                    boolean defDef = lowering.isDefinitelyDefinedBinding(bid);
                    String refInternal = jvmRefInternalName(bi.type(), pk);
                    HirFlagSetMeta fsMeta = FlagSetHirBuilder.metaFor(this, bi.type());
                    Type slotType = bi.type();
                    int aliasGuard = 0;
                    while (slotType instanceof Type.TypeAlias ta && aliasGuard++ < 16) {
                        slotType = ta.aliased();
                    }
                    boolean nonNullSlot =
                            pk.isPrimitive()
                                    || (slotType != null
                                            && slotType != Type.ERROR
                                            && slotType != Type.NOTHING
                                            && !Type.admitsNull(slotType));
                    return new HirVar(
                            nextVarId++,
                            bid.name(),
                            bi.resolutionKind(),
                            ownerIdOf(bi),
                            pk,
                            bi.isCell(),
                            bi.isUsed(),
                            bi.mayBeUndefined(),
                            defDef,
                            bi.isVar(),
                            bi.isCapturedByValue(),
                            refInternal,
                            fsMeta,
                            nonNullSlot);
                });
    }

    /**
     * Exact JVM internal name for concrete reference/array local variables ({@code BIP077-D1}), so
     * {@code FrameVarEmitter} emits a single {@code checkcast} on {@code def} initialization rather
     * than per-access casts inside hot loops.
     */
    static String jvmRefInternalName(Type type, PrimitiveKind pk) {
        if (pk != PrimitiveKind.NONE || type == null) {
            return null;
        }
        Type t = Type.unrefined(Type.withoutNull(type));
        if (t instanceof Type.Array arr) {
            if (!arr.isRank1()) {
                return arr.shape().isFixedRank() ? "org/babblelang/runtime/jvm/NdArray" : null;
            }
            PrimitiveKind ek = PrimitiveKind.of(arr.element());
            return switch (ek) {
                case BYTE -> "[B";
                case SHORT -> "[S";
                case INT -> "[I";
                case LONG -> "[J";
                case FLOAT -> "[F";
                case DOUBLE -> "[D";
                case BOOL -> "[Z";
                case CHAR -> "[C";
                default -> null;
            };
        }
        if (t instanceof Type.Slice sl) {
            if (sl.isRank1()) {
                return "org/babblelang/runtime/jvm/Slice";
            }
            return sl.shape().isFixedRank() ? "org/babblelang/runtime/jvm/NdSlice" : null;
        }
        if (t == Type.STRING) {
            return "java/lang/String";
        }
        if (t instanceof Type.Tensor) {
            return "org/babblelang/runtime/tensor/Tensor";
        }
        return null;
    }

    List<HirVar> hirVars(List<BindingId> list) {
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        List<HirVar> result = new ArrayList<>(list.size());
        for (BindingId id : list) {
            HirVar v = hirVar(id);
            if (v != null) {
                result.add(v);
            }
        }
        return result;
    }

    int widenRank(int nodeId) {
        return normalizeWidenRank(lowering.numericWidening(nodeId));
    }

    int normalizeWidenRank(int rank) {
        return rank > 0 ? rank : -1;
    }

    static TypedExpr.Block unwrapBlock(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Widen w) {
            cur = w.expr();
        }
        return (TypedExpr.Block) cur;
    }

    static int outerWidenRank(TypedExpr expr) {
        return expr instanceof TypedExpr.Widen w ? w.targetRank() : -1;
    }

    // ---------------------------------------------------------------- Pass 2: expressions

    ExprMeta metaOf(TypedExpr expr) {
        return metaOf(expr, EffectSet.EMPTY);
    }

    ExprMeta metaOf(TypedExpr expr, EffectSet effects) {
        int nodeId = expr.nodeId();
        PrimitiveKind kind = lowering.exprKind(nodeId);
        boolean imm = kind.isPrimitive() || lowering.isExprDeeplyImmutable(nodeId);
        boolean str = lowering.isExprString(nodeId);
        boolean frozen = lowering.isExprFrozen(nodeId);
        boolean unique = lowering.isExprUnique(nodeId);
        boolean valId = kind.isPrimitive() || str || lowering.isExprValueIdentity(nodeId);
        SourceSpan sp = expr.span();
        if (sp.sourceName() == null && sourceName != null) {
            sp = sp.withSourceName(sourceName);
        }
        boolean nonNull = kind.isPrimitive() || str || lowering.isExprNonNull(nodeId);
        boolean enumType = !kind.isPrimitive() && lowering.isExprEnum(nodeId);
        HirFlagSetMeta fsMeta =
                kind.isPrimitive() ? FlagSetHirBuilder.metaFor(this, expr.type()) : null;
        return new ExprMeta(
                sp,
                null,
                kind,
                widenRank(nodeId),
                lowering.checkedType(nodeId),
                effects,
                imm,
                str,
                frozen,
                unique,
                null,
                valId,
                nonNull,
                enumType,
                fsMeta);
    }

    HirExpr lowerExpr(TypedExpr expr) {
        if (expr instanceof TypedExpr.Widen w) {
            if (w.expr() instanceof TypedExpr.Widen innerW
                    && innerW.expr() instanceof TypedExpr.Block blk
                    && blk.isExprBlock()) {
                return lowerExprBlock(blk, innerW.targetRank(), w.targetRank());
            }
            return lowerExpr(w.expr());
        }
        HirExpr lowered = lowerExprCore(expr);
        LoweringTargets.OverloadSelection sel = lowering.overloadSelection(expr.nodeId());
        if (sel != null) {
            lowered =
                    new HirExpr.OverloadSelect(
                            lowered,
                            sel.index(),
                            sel.signatureKey(),
                            sel.exactSet(),
                            ExprMeta.of(expr.span().line(), PrimitiveKind.NONE));
        }
        if (expr instanceof TypedExpr.LocalDecl
                || expr instanceof TypedExpr.Assign
                || expr instanceof TypedExpr.FieldWrite
                || expr instanceof TypedExpr.IndexWrite
                || expr instanceof TypedExpr.JavaFieldWrite
                || expr instanceof TypedExpr.Return) {
            return lowered;
        }
        return wrapJavaSam(lowered, expr.nodeId());
    }

    HirExpr wrapJavaSam(HirExpr expr, int nodeId) {
        if (expr == null) {
            return null;
        }
        LoweringTargets.JavaSamTarget sam = lowering.samTarget(nodeId);
        if (sam == null) {
            return expr;
        }
        int ln = expr.meta().line() > 0 ? expr.meta().line() : 1;
        return HirExpr.Coerce.javaSamAdapt(expr, sam, ExprMeta.of(ln, PrimitiveKind.NONE));
    }

    private HirExpr lowerExprCore(TypedExpr expr) {
        return switch (expr) {
            case TypedExpr.Literal lit -> lowerLiteral(lit);
            case TypedExpr.VarRef vr -> {
                HirVar v = hirVar(vr.binding());
                if (v != null) {
                    yield new HirExpr.VarRead(v, metaOf(vr));
                }
                if (vr.binding() == null) {
                    HirExpr dimExpr = TensorHirBuilder.lowerDimParamReadByName(this, vr);
                    if (dimExpr != null) {
                        yield dimExpr;
                    }
                }
                yield makeNameRead(
                        vr,
                        vr.name(),
                        vr.isFinalName(),
                        vr.isDefinitelyDefinedExternal(),
                        vr.resolvesToFileScope());
            }
            case TypedExpr.ThisRef tr ->
                    new HirExpr.ThisRef(
                            hirVar(tr.binding()), thisCompiledClassIdAt(tr), metaOf(tr));
            case TypedExpr.RecurseRef rec ->
                    new HirExpr.RecurseRef(hirVar(rec.binding()), metaOf(rec));
            case TypedExpr.CoreTypeRef ctr ->
                    switch (ctr.refKind()) {
                        case SCALAR ->
                                makeNameRead(
                                        ctr,
                                        ctr.name(),
                                        ctr.isFinalName(),
                                        ctr.isDefinitelyDefinedExternal(),
                                        ctr.resolvesToFileScope());
                        case COLLECTION -> new HirExpr.CoreCollectionRef(ctr.name(), metaOf(ctr));
                        case EXCEPTION -> new HirExpr.CoreExceptionRef(metaOf(ctr));
                        case FLAGSET -> new HirExpr.CoreCollectionRef("flagset", metaOf(ctr));
                    };
            case TypedExpr.NoOp noOp ->
                    new HirExpr.Const(null, metaOf(noOp).withKind(PrimitiveKind.NONE));
            case TypedExpr.SuperRef sup ->
                    throw new IllegalStateException("super must be called directly");
            case TypedExpr.TypeApplyExpr ta ->
                    HirExpr.Annotation.typeApply(lowerExpr(ta.target()), metaOf(ta));
            case TypedExpr.NonNullAssert nna -> {
                ExprMeta nnaMeta = metaOf(nna);
                if (nnaMeta.flagSet() != null) {
                    HirExpr checked =
                            HirExpr.Coerce.nonNull(
                                    lowerExpr(nna.expr()),
                                    nna.expectedDescriptor(),
                                    nnaMeta.withKind(PrimitiveKind.NONE).withFlagSet(null));
                    yield HirExpr.Coerce.unboxFlagSet(checked, nnaMeta.flagSet(), nnaMeta);
                }
                yield HirExpr.Coerce.nonNull(
                        lowerExpr(nna.expr()), nna.expectedDescriptor(), nnaMeta);
            }
            case TypedExpr.In in -> matchLowerer.lowerIn(in);
            case TypedExpr.TypeTest tt -> {
                HirExpr refined = DependentDimLowering.lowerRefinedIs(this, tt);
                yield refined != null
                        ? refined
                        : new HirExpr.Is(
                                lowerExpr(tt.expr()),
                                tt.isBuiltin(),
                                lowering.isTarget(tt.nodeId()),
                                lowering.isIntersectionTargets(tt.nodeId()),
                                lowering.checkedType(tt.nodeId()),
                                metaOf(tt));
            }
            case TypedExpr.TypeCast tc -> {
                HirExpr refined = DependentDimLowering.lowerRefinedAs(this, tc);
                if (refined != null) {
                    yield refined;
                }
                ExprMeta tcMeta = metaOf(tc);
                if (tcMeta.flagSet() != null) {
                    HirExpr castBoxed =
                            new HirExpr.As(
                                    lowerExpr(tc.expr()),
                                    lowering.asTarget(tc.nodeId()),
                                    lowering.asSamTarget(tc.nodeId()),
                                    lowering.checkedType(tc.nodeId()),
                                    tcMeta.withKind(PrimitiveKind.NONE).withFlagSet(null));
                    yield HirExpr.Coerce.unboxFlagSet(castBoxed, tcMeta.flagSet(), tcMeta);
                }
                yield new HirExpr.As(
                        lowerExpr(tc.expr()),
                        lowering.asTarget(tc.nodeId()),
                        lowering.asSamTarget(tc.nodeId()),
                        lowering.checkedType(tc.nodeId()),
                        tcMeta);
            }
            case TypedExpr.Block blk -> lowerBlock(blk);
            case TypedExpr.If ifExpr -> lowerIfExpr(ifExpr);
            case TypedExpr.NullCoalesce nc -> lowerNullCoalesce(nc);
            case TypedExpr.Match m -> matchLowerer.lowerMatch(m);
            case TypedExpr.While w ->
                    new HirExpr.While(lowerExpr(w.condition()), lowerExpr(w.body()), metaOf(w));
            case TypedExpr.For f -> lowerFor(f);
            case TypedExpr.Try t -> lowerTryExpr(t);
            case TypedExpr.Parallel p -> lowerParallelExpr(p);
            case TypedExpr.Break b ->
                    new HirExpr.Break(b.value() != null ? lowerExpr(b.value()) : null, metaOf(b));
            case TypedExpr.Continue c -> new HirExpr.Continue(metaOf(c));
            case TypedExpr.Return r ->
                    new HirExpr.Return(wrapJavaSam(lowerExpr(r.value()), r.nodeId()), metaOf(r));
            case TypedExpr.Throw th -> {
                LoweringTargets.ThrowTarget target = lowering.throwTarget(th.nodeId());
                yield new HirExpr.Throw(
                        lowerExpr(th.value()),
                        target != null && target.isJavaThrowable(),
                        metaOf(th));
            }
            case TypedExpr.Forever f -> lowerExpr(f.body());
            case TypedExpr.Literally lit ->
                    new HirExpr.Literally(lowerExpr(lit.body()), metaOf(lit).withoutBounds());
            case TypedExpr.LocalDecl def -> {
                HirVar hv = hirVar(def.binding());
                HirExpr initExpr =
                        def.init() != null
                                ? wrapJavaSam(lowerExpr(def.init()), def.nodeId())
                                : null;
                if (hv != null && def.defKind() == LoweringTargets.DefKind.LEXICAL) {
                    bindActiveVar(def.name(), hv);
                }
                if ("_".equals(def.name())
                        && def.defKind() == LoweringTargets.DefKind.LEXICAL
                        && hv == null) {
                    yield initExpr != null
                            ? initExpr
                            : new HirExpr.Const(null, metaOf(def).withKind(PrimitiveKind.NONE));
                }
                yield new HirExpr.Def(
                        def.name(),
                        new LoweringTargets.DefTarget(def.defKind(), def.memberIndex()),
                        hv,
                        initExpr,
                        metaOf(def));
            }
            case TypedExpr.FieldRead fr -> lowerFieldRead(fr);
            case TypedExpr.JavaFieldRead jfr -> lowerJavaFieldRead(jfr);
            case TypedExpr.BoundMethod bm -> lowerBoundMethod(bm);
            case TypedExpr.Assign a -> lowerVarAssign(a);
            case TypedExpr.FieldWrite fw -> lowerFieldWrite(fw);
            case TypedExpr.IndexWrite iw -> HirBulkCallLowerer.lowerIndexWrite(this, iw);
            case TypedExpr.JavaFieldWrite jfw -> lowerJavaFieldWrite(jfw);
            case TypedExpr.UnaryOp u -> lowerUnary(u);
            case TypedExpr.BinaryOp b -> lowerBinary(b);
            case TypedExpr.BooleanOp bo ->
                    new HirExpr.Logic(
                            bo.isAnd() ? HirExpr.LogicOp.AND : HirExpr.LogicOp.OR,
                            lowerExpr(bo.left()),
                            lowerExpr(bo.right()),
                            lowering.isLogicRightNarrowed(bo.nodeId()),
                            new ExprMeta(
                                    bo.span().line(),
                                    PrimitiveKind.BOOL,
                                    widenRank(bo.nodeId()),
                                    lowering.checkedType(bo.nodeId()),
                                    EffectSet.EMPTY,
                                    true,
                                    false));
            case TypedExpr.RangeExpr range -> {
                LoweringTargets.RangeTarget rt = lowering.rangeTarget(range.nodeId());
                PrimitiveKind elemKind = rt != null ? rt.elemKind() : PrimitiveKind.NONE;
                boolean stringElem = rt != null && rt.stringElement();
                String enumTypeId = rt != null ? rt.enumTypeId() : null;
                yield HirExpr.Intrinsic.range(
                        lowerExpr(range.start()),
                        lowerExpr(range.end()),
                        !range.exclusive(),
                        elemKind,
                        stringElem,
                        enumTypeId,
                        metaOf(range));
            }
            case TypedExpr.CallBabble cb ->
                    callLowerer.lowerCall(
                            cb, cb.args(), tree.textOf(cb.calleeSpan()), cb.delegatedCtorIndex());
            case TypedExpr.CallMethod cm ->
                    callLowerer.lowerCall(cm, cm.args(), tree.textOf(cm.calleeSpan()), -1);
            case TypedExpr.CallJava cj ->
                    callLowerer.lowerCall(cj, cj.args(), tree.textOf(cj.calleeSpan()), -1);
            case TypedExpr.CallCollection cc ->
                    callLowerer.lowerCall(cc, cc.args(), tree.textOf(cc.calleeSpan()), -1);
            case TypedExpr.CallSuper cs ->
                    callLowerer.lowerCall(cs, cs.args(), tree.textOf(cs.calleeSpan()), -1);
            case TypedExpr.InvokeValue iv ->
                    callLowerer.lowerCall(iv, iv.args(), tree.textOf(iv.calleeSpan()), -1);
            case TypedExpr.NewBabble nb ->
                    DependentDimLowering.wrapWithWhereChecks(
                            this,
                            callLowerer.lowerCall(
                                    nb, nb.args(), tree.textOf(nb.calleeSpan()), nb.ctorIndex()),
                            nb);
            case TypedExpr.ArrayNew an ->
                    callLowerer.lowerCall(an, an.args(), tree.textOf(an.calleeSpan()), -1);
            case TypedExpr.CollectionNew cn ->
                    callLowerer.lowerCall(cn, cn.args(), tree.textOf(cn.calleeSpan()), -1);
            case TypedExpr.TensorOp to -> TensorHirBuilder.lowerTensorOp(this, to);
            case TypedExpr.SeqOp so -> NdSeqHirBuilder.lowerSeqOp(this, so);
            case TypedExpr.FlagSetOp fso -> FlagSetHirBuilder.lowerFlagSetOp(this, fso);
            case TypedExpr.Lambda lam ->
                    new HirExpr.FunctionRef(
                            functionIds.get(lam.callableId()),
                            metaOf(lam, lowering.callableEffects(lam.callableId())));
            case TypedExpr.OverloadLiteral ov -> {
                List<HirExpr> operands = new ArrayList<>(ov.alternatives().size());
                for (TypedExpr op : ov.alternatives()) {
                    operands.add(lowerExpr(op));
                }
                List<LoweringTargets.OverloadAltMetaInfo> metas =
                        lowering.overloadMetas(ov.nodeId());
                yield new HirExpr.MakeOverloadSet(
                        operands, metas != null ? metas : List.of(), metaOf(ov));
            }
            case TypedExpr.TypeDeclExpr tde -> {
                TypedTypeDecl decl = tree.typeDecl(tde.typeDeclId());
                List<HirVar> refs = typeRefVars(decl.parentTypeRefs());
                if (decl.isInterface()) {
                    yield new HirExpr.InterfaceExpr(
                            interfaceIds.get(tde.typeDeclId()), refs, metaOf(tde));
                }
                yield new HirExpr.ClassExpr(classIds.get(tde.typeDeclId()), refs, metaOf(tde));
            }
            case TypedExpr.BabbleEnumConstRef er -> {
                var ed = er.enumDescriptor();
                Integer localCid = localClassIdsByShapeId.get(ed.id);
                HirExpr recv = er.receiver() != null ? lowerExpr(er.receiver()) : null;
                yield new HirExpr.EnumConstRef(
                        recv,
                        localCid != null ? localCid : -1,
                        ed.id,
                        ed.name,
                        er.constantName(),
                        er.ordinal(),
                        metaOf(er));
            }
            case TypedExpr.Widen w -> lowerExprCore(w.expr());
        };
    }

    private HirExpr lowerLiteral(TypedExpr.Literal lit) {
        int nodeId = lit.nodeId();
        int line = lit.span().line();
        if (lit.kind() == TypedExpr.LiteralKind.NULL) {
            return new HirExpr.Const(null, metaOf(lit).withKind(PrimitiveKind.NONE));
        }
        if (lit.kind() == TypedExpr.LiteralKind.BOOL) {
            return new HirExpr.Const(
                    lit.value(),
                    new ExprMeta(
                            line,
                            PrimitiveKind.BOOL,
                            widenRank(nodeId),
                            lowering.checkedType(nodeId),
                            EffectSet.EMPTY,
                            true,
                            false));
        }
        if (lit.kind() == TypedExpr.LiteralKind.CHAR) {
            return new HirExpr.Const(
                    lit.value(),
                    new ExprMeta(
                            line,
                            PrimitiveKind.CHAR,
                            widenRank(nodeId),
                            lowering.checkedType(nodeId),
                            EffectSet.EMPTY,
                            true,
                            false));
        }
        if (lit.kind() == TypedExpr.LiteralKind.STRING) {
            return new HirExpr.Const(
                    lit.value(),
                    new ExprMeta(
                            line,
                            PrimitiveKind.NONE,
                            widenRank(nodeId),
                            lowering.checkedType(nodeId),
                            EffectSet.EMPTY,
                            true,
                            true));
        }
        Object resolved = lowering.resolvedLiteral(nodeId);
        if (resolved != null) {
            PrimitiveKind pk = primitiveKindOfNumber(resolved);
            if (pk != null) {
                return new HirExpr.Const(
                        resolved,
                        new ExprMeta(
                                line,
                                pk,
                                widenRank(nodeId),
                                lowering.checkedType(nodeId),
                                EffectSet.EMPTY,
                                true,
                                false));
            }
        }
        if (lit.value() == null && lit.rawText() != null) {
            ExprMeta meta =
                    new ExprMeta(
                            line,
                            PrimitiveKind.INT,
                            widenRank(nodeId),
                            lowering.checkedType(nodeId),
                            EffectSet.EMPTY,
                            true,
                            false);
            return HirExpr.Intrinsic.intParseFallback(lit.rawText(), meta);
        }
        PrimitiveKind pk =
                switch (lit.kind()) {
                    case BYTE -> PrimitiveKind.BYTE;
                    case SHORT -> PrimitiveKind.SHORT;
                    case INT -> PrimitiveKind.INT;
                    case LONG -> PrimitiveKind.LONG;
                    case FLOAT16 -> PrimitiveKind.FLOAT16;
                    case BFLOAT16 -> PrimitiveKind.BFLOAT16;
                    case FLOAT -> PrimitiveKind.FLOAT;
                    case DOUBLE -> PrimitiveKind.DOUBLE;
                    default -> PrimitiveKind.NONE;
                };
        return new HirExpr.Const(
                lit.value(),
                new ExprMeta(
                        line,
                        pk,
                        widenRank(nodeId),
                        lowering.checkedType(nodeId),
                        EffectSet.EMPTY,
                        true,
                        false));
    }

    private static PrimitiveKind primitiveKindOfNumber(Object v) {
        if (v instanceof Byte) return PrimitiveKind.BYTE;
        if (v instanceof Short) return PrimitiveKind.SHORT;
        if (v instanceof Integer) return PrimitiveKind.INT;
        if (v instanceof Long) return PrimitiveKind.LONG;
        if (v instanceof org.babblelang.runtime.jvm.Float16) return PrimitiveKind.FLOAT16;
        if (v instanceof org.babblelang.runtime.jvm.BFloat16) return PrimitiveKind.BFLOAT16;
        if (v instanceof Float) return PrimitiveKind.FLOAT;
        if (v instanceof Double) return PrimitiveKind.DOUBLE;
        return null;
    }

    private HirExpr lowerUnary(TypedExpr.UnaryOp u) {
        if (u.op() == TypedExpr.UnaryKind.NOT) {
            return new HirExpr.Unary(
                    HirExpr.UnaryOp.NOT,
                    lowerExpr(u.operand()),
                    tree.textOf(u.operandSpan()),
                    new ExprMeta(
                            u.span().line(),
                            PrimitiveKind.BOOL,
                            widenRank(u.nodeId()),
                            lowering.checkedType(u.nodeId()),
                            EffectSet.EMPTY,
                            true,
                            false));
        }
        String opMethod =
                u.op() == TypedExpr.UnaryKind.BIT_NOT ? Operators.BIT_NOT : Operators.NEGATE;
        HirExpr.UnaryOp hirOp =
                u.op() == TypedExpr.UnaryKind.BIT_NOT
                        ? HirExpr.UnaryOp.BIT_NOT
                        : HirExpr.UnaryOp.NEGATE;
        TypedLoweringData.OverloadDispatchTarget ovDispatch = lowering.overloadDispatch(u.nodeId());
        if (ovDispatch != null) {
            return callLowerer.lowerOperatorOverload(
                    u, u.operand(), tree.textOf(u.operandSpan()), opMethod, null, null, ovDispatch);
        }
        if (lowering.directMethodTarget(u.nodeId()) != null) {
            HirExpr directOp =
                    callLowerer.tryLowerDirectMethod(
                            u.nodeId(),
                            u.operand(),
                            tree.textOf(u.operandSpan()),
                            List.of(),
                            null,
                            callLowerer.operatorSite(
                                    u.span().line(), tree.textOf(u.operandSpan()), opMethod, null),
                            metaOf(u));
            if (directOp != null) {
                return directOp;
            }
        }
        if (lowering.tensorPlan(u.nodeId()) != null) {
            return TensorHirBuilder.lowerTensorUnary(this, u, lowering.tensorPlan(u.nodeId()));
        }
        if (u.op() == TypedExpr.UnaryKind.BIT_NOT) {
            HirExpr fsNot = FlagSetHirBuilder.lowerUnaryBitNot(this, u);
            if (fsNot != null) {
                return fsNot;
            }
        }
        return new HirExpr.Unary(
                hirOp, lowerExpr(u.operand()), tree.textOf(u.operandSpan()), metaOf(u));
    }

    private HirExpr lowerBinary(TypedExpr.BinaryOp bin) {
        if (lowering.tensorPlan(bin.nodeId()) != null) {
            return TensorHirBuilder.lowerTensorBinary(this, bin, lowering.tensorPlan(bin.nodeId()));
        }
        TypedLoweringData.OverloadDispatchTarget ovDispatch =
                lowering.overloadDispatch(bin.nodeId());
        if (ovDispatch != null) {
            return callLowerer.lowerOperatorOverload(
                    bin,
                    bin.left(),
                    tree.textOf(bin.leftSpan()),
                    Operators.method(bin.op()),
                    bin.right(),
                    tree.textOf(bin.rightSpan()),
                    ovDispatch);
        }
        if (lowering.directMethodTarget(bin.nodeId()) != null) {
            String opMethod = Operators.method(bin.op());
            if (opMethod != null) {
                HirExpr directOp =
                        callLowerer.tryLowerDirectMethod(
                                bin.nodeId(),
                                bin.left(),
                                tree.textOf(bin.leftSpan()),
                                List.of(new HirCallArg(null, lowerExpr(bin.right()))),
                                null,
                                callLowerer.operatorSite(
                                        bin.span().line(),
                                        tree.textOf(bin.leftSpan()),
                                        opMethod,
                                        tree.textOf(bin.rightSpan())),
                                metaOf(bin));
                if (directOp != null) {
                    return directOp;
                }
            }
        }
        HirExpr.BinaryOp op =
                switch (bin.op()) {
                    case "+" -> HirExpr.BinaryOp.ADD;
                    case "-" -> HirExpr.BinaryOp.SUB;
                    case "*" -> HirExpr.BinaryOp.MUL;
                    case "/" -> HirExpr.BinaryOp.DIV;
                    case "//" -> HirExpr.BinaryOp.FLOOR_DIV;
                    case "%" -> HirExpr.BinaryOp.MOD;
                    case "<<" -> HirExpr.BinaryOp.SHL;
                    case ">>" -> HirExpr.BinaryOp.SHR;
                    case ">>>" -> HirExpr.BinaryOp.USHR;
                    case "&" -> HirExpr.BinaryOp.BIT_AND;
                    case "^" -> HirExpr.BinaryOp.BIT_XOR;
                    case "|" -> HirExpr.BinaryOp.BIT_OR;
                    case "<" -> HirExpr.BinaryOp.LT;
                    case "<=" -> HirExpr.BinaryOp.LTE;
                    case "==" -> HirExpr.BinaryOp.EQ;
                    case "!=" -> HirExpr.BinaryOp.NEQ;
                    case ">=" -> HirExpr.BinaryOp.GTE;
                    case ">" -> HirExpr.BinaryOp.GT;
                    default -> throw new IllegalStateException("Bad op: " + bin.op());
                };
        HirExpr fsBin = FlagSetHirBuilder.lowerBinary(this, bin, op);
        if (fsBin != null) {
            return fsBin;
        }
        if ((op == HirExpr.BinaryOp.LT
                        || op == HirExpr.BinaryOp.LTE
                        || op == HirExpr.BinaryOp.GT
                        || op == HirExpr.BinaryOp.GTE)
                && bin.left().type() instanceof org.babblelang.analysis.model.InstanceType li
                && bin.right().type() instanceof org.babblelang.analysis.model.InstanceType ri
                && li.descriptor().isEnum()
                && li.descriptor() == ri.descriptor()) {
            var ed = li.descriptor();
            ExprMeta ordMeta =
                    new ExprMeta(
                            bin.span().line(),
                            PrimitiveKind.INT,
                            0,
                            null,
                            EffectSet.EMPTY,
                            true,
                            false);
            HirExpr leftOrd =
                    HirExpr.Intrinsic.enumOp(
                            HirExpr.EnumOpKind.ORDINAL,
                            lowerExpr(bin.left()),
                            null,
                            ed.id,
                            ed.name,
                            PrimitiveKind.INT,
                            "I",
                            true,
                            ordMeta);
            HirExpr rightOrd =
                    HirExpr.Intrinsic.enumOp(
                            HirExpr.EnumOpKind.ORDINAL,
                            lowerExpr(bin.right()),
                            null,
                            ed.id,
                            ed.name,
                            PrimitiveKind.INT,
                            "I",
                            true,
                            ordMeta);
            return new HirExpr.Binary(
                    op,
                    leftOrd,
                    rightOrd,
                    tree.textOf(bin.leftSpan()),
                    tree.textOf(bin.rightSpan()),
                    metaOf(bin));
        }
        return new HirExpr.Binary(
                op,
                lowerExpr(bin.left()),
                lowerExpr(bin.right()),
                tree.textOf(bin.leftSpan()),
                tree.textOf(bin.rightSpan()),
                metaOf(bin));
    }

    HirExpr lowerBlock(TypedExpr.Block block) {
        return lowerExprBlock(block, -1, widenRank(block.nodeId()));
    }

    private HirExpr lowerExprBlock(TypedExpr.Block block, int innerWiden, int outerWiden) {
        List<HirExpr> stmts = new ArrayList<>(block.statements().size());
        List<HirVar> declVars = hirVars(block.declaredFrameBindings());
        pushVarScope();
        try {
            for (HirVar dv : declVars) {
                bindActiveVar(dv.name(), dv);
            }
            for (TypedExpr e : block.statements()) {
                stmts.add(lowerExpr(e));
            }
        } finally {
            popVarScope();
        }
        boolean opensNs = declVars.isEmpty() && block.opensScope();
        String[] declNames = opensNs ? block.declaredNames().toArray(new String[0]) : new String[0];
        if (block.isExprBlock()) {
            ExprMeta meta = metaOf(block);
            if (outerWiden != meta.wideningRank()) {
                meta = meta.withWideningRank(outerWiden);
            }
            return new HirExpr.Block(
                    stmts, opensNs, declNames, declVars, normalizeWidenRank(innerWiden), meta);
        }
        return wrapJavaSam(
                new HirExpr.Block(stmts, opensNs, declNames, declVars, -1, metaOf(block)),
                block.nodeId());
    }

    private HirExpr lowerFor(TypedExpr.For f) {
        TypedExpr.Block bodyBlock = unwrapBlock(f.body());
        List<HirExpr> body = new ArrayList<>(bodyBlock.statements().size());
        for (TypedExpr e : bodyBlock.statements()) {
            body.add(lowerExpr(e));
        }
        if (!body.isEmpty()) {
            int last = body.size() - 1;
            body.set(last, wrapJavaSam(body.get(last), bodyBlock.nodeId()));
        }
        LoweringTargets.ForLoopTarget target = lowering.forLoopTarget(f.nodeId());
        TypedExpr.TypedCountedRange crs = lowering.countedRangeSource(f.nodeId());
        int bodyWiden = normalizeWidenRank(outerWidenRank(f.body()));
        HirVar loopVar = hirVar(f.binding());
        List<HirVar> bodyDeclVars = hirVars(bodyBlock.declaredFrameBindings());
        Type.Tensor elemTensorCoerce = lowering.forElemTensorCoerce(f.nodeId());
        if (elemTensorCoerce != null && loopVar != null) {
            int line = f.span().line();
            HirVar rawElemVar = freshTempVar("$forSeq", PrimitiveKind.NONE);
            ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
            SeqCallPlan cPlan =
                    SeqCallPlan.coerceToTensor(
                            elemTensorCoerce.element(), elemTensorCoerce.shape());
            PrimitiveKind cKind = PrimitiveKind.of(elemTensorCoerce.element());
            UnaryOperator<HirExpr> coerce =
                    elem ->
                            HirExpr.Intrinsic.ndSeqOp(
                                    cPlan,
                                    cKind,
                                    NdSeqHirBuilder.buildHirElementType(
                                            elemTensorCoerce.element(), cKind, null),
                                    null,
                                    elem,
                                    List.of(),
                                    List.of(),
                                    false,
                                    objMeta);
            HirExpr rawElem = new HirExpr.VarRead(rawElemVar, objMeta);
            HirExpr coerceExpr =
                    Type.containsNull(f.elemType())
                            ? NdSeqHirBuilder.guardNull(this, rawElem, line, objMeta, coerce)
                            : coerce.apply(rawElem);
            List<HirExpr> extBody = new ArrayList<>(body.size() + 1);
            extBody.add(
                    new HirExpr.Def(
                            loopVar.name(),
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            loopVar,
                            coerceExpr,
                            objMeta));
            extBody.addAll(body);
            body = extBody;
            List<HirVar> extDecls = new ArrayList<>(bodyDeclVars.size() + 1);
            extDecls.add(rawElemVar);
            extDecls.addAll(bodyDeclVars);
            bodyDeclVars = extDecls;
            loopVar = rawElemVar;
        }
        if (target != null
                && target.kind() == LoweringTargets.ForKind.COUNTED_RANGE
                && crs != null) {
            HirExpr.CountedRangeLoop cr =
                    new HirExpr.CountedRangeLoop(
                            lowerExpr(crs.start()),
                            lowerExpr(crs.end()),
                            crs.step() != null ? lowerExpr(crs.step()) : null,
                            crs.inclusive(),
                            crs.descending(),
                            crs.elemKind());
            return new HirExpr.For(
                    null,
                    target,
                    loopVar,
                    bodyDeclVars,
                    body,
                    bodyWiden,
                    lowering.forElemSamTarget(f.nodeId()),
                    cr,
                    metaOf(f, lowering.forEffects(f.nodeId())));
        }
        return new HirExpr.For(
                lowerExpr(f.iterable()),
                target,
                loopVar,
                bodyDeclVars,
                body,
                bodyWiden,
                lowering.forElemSamTarget(f.nodeId()),
                metaOf(f, lowering.forEffects(f.nodeId())));
    }

    private HirExpr lowerParallelExpr(TypedExpr.Parallel p) {
        List<HirExpr.ParallelBranch> branches = new ArrayList<>(p.branches().size());
        for (TypedExpr.ParallelBranch b : p.branches()) {
            HirVar target = b.target() != null ? hirVar(b.target()) : null;
            HirExpr val = lowerExpr(b.value());
            branches.add(new HirExpr.ParallelBranch(b.name(), target, val));
        }
        List<HirExpr> joinBody = List.of();
        List<HirVar> joinDeclVars = List.of();
        boolean hasJoin = p.joinBlock() != null;
        if (hasJoin) {
            TypedExpr.Block joinBlk = unwrapBlock(p.joinBlock());
            List<HirExpr> stmts = new ArrayList<>(joinBlk.statements().size());
            for (TypedExpr e : joinBlk.statements()) {
                stmts.add(lowerExpr(e));
            }
            if (!stmts.isEmpty()) {
                int last = stmts.size() - 1;
                stmts.set(last, wrapJavaSam(stmts.get(last), joinBlk.nodeId()));
            }
            joinBody = stmts;
            joinDeclVars = hirVars(joinBlk.declaredFrameBindings());
        }
        return new HirExpr.Parallel(
                branches, joinBody, joinDeclVars, false, new String[0], hasJoin, metaOf(p));
    }

    private HirExpr lowerTryExpr(TypedExpr.Try t) {
        TypedExpr.Block tryBlk = unwrapBlock(t.tryBody());
        List<HirExpr> tryBody = new ArrayList<>(tryBlk.statements().size());
        for (TypedExpr e : tryBlk.statements()) {
            tryBody.add(lowerExpr(e));
        }
        if (!tryBody.isEmpty()) {
            int last = tryBody.size() - 1;
            tryBody.set(last, wrapJavaSam(tryBody.get(last), tryBlk.nodeId()));
        }
        List<HirVar> tryDeclVars = hirVars(tryBlk.declaredFrameBindings());
        boolean tryOpensNs = tryDeclVars.isEmpty() && tryBlk.opensScope();
        String[] tryDeclNames =
                tryOpensNs ? tryBlk.declaredNames().toArray(new String[0]) : new String[0];
        int tryWiden = normalizeWidenRank(outerWidenRank(t.tryBody()));

        List<HirExpr.HirCatch> catches = new ArrayList<>(t.catches().size());
        for (TypedExpr.TypedCatch cc : t.catches()) {
            TypedExpr.Block catchBlk = unwrapBlock(cc.body());
            List<HirExpr> catchBody = new ArrayList<>(catchBlk.statements().size());
            for (TypedExpr e : catchBlk.statements()) {
                catchBody.add(lowerExpr(e));
            }
            if (!catchBody.isEmpty()) {
                int last = catchBody.size() - 1;
                catchBody.set(last, wrapJavaSam(catchBody.get(last), catchBlk.nodeId()));
            }
            List<HirVar> catchDeclVars = hirVars(catchBlk.declaredFrameBindings());
            boolean catchOpensNs = catchDeclVars.isEmpty() && catchBlk.opensScope();
            String[] catchDeclNames =
                    catchOpensNs ? catchBlk.declaredNames().toArray(new String[0]) : new String[0];
            HirVar catchVar = cc.binding() != null ? hirVar(cc.binding()) : null;
            LoweringTargets.CatchTarget target = lowering.catchTarget(cc.catchId());
            int catchWiden = normalizeWidenRank(outerWidenRank(cc.body()));
            catches.add(
                    new HirExpr.HirCatch(
                            catchVar,
                            target,
                            catchBody,
                            catchDeclVars,
                            catchOpensNs,
                            catchDeclNames,
                            catchWiden,
                            cc.span().line()));
        }

        boolean hasFinally = t.finallyBody() != null;
        List<HirExpr> finallyBody = List.of();
        List<HirVar> finallyDeclVars = List.of();
        boolean finallyOpensNs = false;
        String[] finallyDeclNames = new String[0];
        boolean finallyNothrow = true;
        if (hasFinally) {
            TypedExpr.Block finBlk = unwrapBlock(t.finallyBody());
            finallyBody = new ArrayList<>(finBlk.statements().size());
            for (TypedExpr e : finBlk.statements()) {
                finallyBody.add(lowerExpr(e));
            }
            finallyDeclVars = hirVars(finBlk.declaredFrameBindings());
            finallyOpensNs = finallyDeclVars.isEmpty() && finBlk.opensScope();
            finallyDeclNames =
                    finallyOpensNs ? finBlk.declaredNames().toArray(new String[0]) : new String[0];
            finallyNothrow = lowering.isTryFinallyNothrow(t.nodeId());
        }

        return new HirExpr.Try(
                tryBody,
                tryDeclVars,
                tryOpensNs,
                tryDeclNames,
                tryWiden,
                catches,
                finallyBody,
                finallyDeclVars,
                finallyOpensNs,
                finallyDeclNames,
                finallyNothrow,
                hasFinally,
                metaOf(t));
    }

    private HirExpr lowerIfExpr(TypedExpr.If ifExpr) {
        HirExpr cond = lowerExpr(ifExpr.condition());
        HirExpr thenBr = lowerExpr(ifExpr.thenBranch());
        HirExpr elseBr = ifExpr.elseBranch() != null ? lowerExpr(ifExpr.elseBranch()) : null;
        return new HirExpr.If(cond, thenBr, elseBr, metaOf(ifExpr));
    }

    private HirExpr lowerNullCoalesce(TypedExpr.NullCoalesce nc) {
        if (nc.left().type() == org.babblelang.analysis.model.Type.NOTHING) {
            return lowerExpr(nc.left());
        }
        int line = nc.span().line();
        int ownerId = currentCallableId > 0 ? functionIds.getOrDefault(currentCallableId, 0) : 0;
        HirExpr leftHir = lowerExprCore(nc.left());
        int leftWiden = nc.leftWidenRank() > 0 ? nc.leftWidenRank() : -1;
        if (leftHir.meta().wideningRank() >= 0) {
            leftWiden = Math.max(leftWiden, leftHir.meta().wideningRank());
            leftHir = leftHir.withMeta(leftHir.meta().withWideningRank(-1));
        }
        HirVar tmp =
                new HirVar(
                        nextVarId++,
                        "$otherwise",
                        org.babblelang.analysis.model.VariableKind.DEFINITION,
                        ownerId,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true,
                        false,
                        false);
        LoweringTargets.DefTarget lexicalTarget =
                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
        HirExpr defStmt =
                new HirExpr.Def(
                        tmp.name(),
                        lexicalTarget,
                        tmp,
                        leftHir,
                        ExprMeta.of(line, PrimitiveKind.NONE));
        HirExpr cond =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.NEQ,
                        new HirExpr.VarRead(tmp, ExprMeta.of(line, PrimitiveKind.NONE)),
                        new HirExpr.Const(null, ExprMeta.of(line, PrimitiveKind.NONE)),
                        tmp.name(),
                        "null",
                        ExprMeta.of(line, PrimitiveKind.BOOL));
        HirExpr thenBr =
                wrapJavaSam(
                        new HirExpr.VarRead(
                                tmp,
                                ExprMeta.of(line, PrimitiveKind.NONE).withWideningRank(leftWiden)),
                        nc.left().nodeId());
        HirExpr elseBr = lowerExpr(nc.right());
        ExprMeta meta = metaOf(nc);
        ExprMeta ifMeta = meta.withWideningRank(-1).withCheckedType(null);
        HirExpr ifNode = new HirExpr.If(cond, thenBr, elseBr, ifMeta);
        return new HirExpr.Block(
                List.of(defStmt, ifNode), false, new String[0], List.of(tmp), -1, meta);
    }

    private HirExpr.NameRead makeNameRead(
            TypedExpr expr,
            String name,
            boolean isFinal,
            boolean defDefined,
            boolean resolvesToFileScope) {
        HirExpr.NameRead nr = new HirExpr.NameRead(name, isFinal, defDefined, metaOf(expr));
        if (!defDefined && resolvesToFileScope) {
            fileScopeNameReads.add(nr);
        }
        return nr;
    }

    private HirExpr lowerJavaFieldRead(TypedExpr.JavaFieldRead jfr) {
        if (jfr.safeNull()) {
            return HirExpr.FieldGet.dynamicSelect(
                    lowerExpr(jfr.receiver()),
                    tree.textOf(jfr.receiverSpan()),
                    jfr.fieldName(),
                    true,
                    metaOf(jfr));
        }
        LoweringTargets.JavaFieldTarget javaField = lowering.javaFieldTarget(jfr.nodeId());
        if (javaField != null) {
            return HirExpr.FieldGet.javaField(
                    lowerExpr(jfr.receiver()),
                    tree.textOf(jfr.receiverSpan()),
                    javaField.isStatic() && isPureStaticJavaChain(jfr.receiver()),
                    javaField,
                    metaOf(jfr));
        }
        return HirExpr.FieldGet.dynamicSelect(
                lowerExpr(jfr.receiver()),
                tree.textOf(jfr.receiverSpan()),
                jfr.fieldName(),
                false,
                metaOf(jfr));
    }

    private HirExpr lowerBoundMethod(TypedExpr.BoundMethod bm) {
        if (bm.safeNull()) {
            return HirExpr.FieldGet.dynamicSelect(
                    lowerExpr(bm.receiver()),
                    tree.textOf(bm.receiverSpan()),
                    bm.methodName(),
                    true,
                    metaOf(bm));
        }
        LoweringTargets.ModuleExportTarget exportTarget = lowering.moduleExportTarget(bm.nodeId());
        if (exportTarget != null) {
            return HirExpr.FieldGet.moduleExport(
                    lowerExpr(bm.receiver()), exportTarget, metaOf(bm));
        }
        if (bm.receiver() instanceof TypedExpr.ThisRef thisRef) {
            return lowerThisFieldGet(bm, thisRef, bm.methodName());
        }
        return HirExpr.FieldGet.dynamicSelect(
                lowerExpr(bm.receiver()),
                tree.textOf(bm.receiverSpan()),
                bm.methodName(),
                false,
                metaOf(bm));
    }

    private HirExpr lowerFieldRead(TypedExpr.FieldRead fr) {
        if (fr.safeNull()) {
            return HirExpr.FieldGet.dynamicSelect(
                    lowerExpr(fr.receiver()),
                    tree.textOf(fr.receiverSpan()),
                    fr.fieldName(),
                    true,
                    -1,
                    interfaceFieldOwner(fr),
                    metaOf(fr));
        }
        LoweringTargets.JavaFieldTarget javaField = lowering.javaFieldTarget(fr.nodeId());
        if (javaField != null) {
            return HirExpr.FieldGet.javaField(
                    lowerExpr(fr.receiver()),
                    tree.textOf(fr.receiverSpan()),
                    javaField.isStatic() && isPureStaticJavaChain(fr.receiver()),
                    javaField,
                    metaOf(fr));
        }
        LoweringTargets.ModuleExportTarget exportTarget = lowering.moduleExportTarget(fr.nodeId());
        if (exportTarget != null) {
            return HirExpr.FieldGet.moduleExport(
                    lowerExpr(fr.receiver()), exportTarget, metaOf(fr));
        }
        if (fr.receiver().type() instanceof org.babblelang.analysis.model.InstanceType inst
                && inst.descriptor().isEnum()) {
            var ed = inst.descriptor();
            if ("name".equals(fr.fieldName())) {
                return HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.NAME,
                        lowerExpr(fr.receiver()),
                        null,
                        ed.id,
                        ed.name,
                        PrimitiveKind.NONE,
                        "Ljava/lang/String;",
                        true,
                        metaOf(fr));
            }
            if ("ordinal".equals(fr.fieldName())) {
                return HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.ORDINAL,
                        lowerExpr(fr.receiver()),
                        null,
                        ed.id,
                        ed.name,
                        PrimitiveKind.INT,
                        "I",
                        true,
                        metaOf(fr));
            }
            if ("value".equals(fr.fieldName()) && ed.hasEnumValue()) {
                PrimitiveKind vk = PrimitiveKind.of(ed.enumValueType);
                String vDesc = HirDeclLowerer.jvmDescriptorForEnumValue(ed.enumValueType, vk);
                return HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.VALUE,
                        lowerExpr(fr.receiver()),
                        null,
                        ed.id,
                        ed.name,
                        vk,
                        vDesc,
                        true,
                        metaOf(fr));
            }
        }
        if (fr.receiver() instanceof TypedExpr.ThisRef thisRef) {
            return lowerThisFieldGet(fr, thisRef, fr.fieldName());
        }
        LoweringTargets.ClassFieldTarget classField = lowering.classFieldTarget(fr.nodeId());
        if (classField != null) {
            Integer localClsId = localClassIdsByShapeId.get(classField.classTypeId());
            if (localClsId != null) {
                return HirExpr.FieldGet.thisField(
                        lowerExpr(fr.receiver()),
                        tree.textOf(fr.receiverSpan()),
                        localClsId,
                        null,
                        classField.memberIndex(),
                        classField.memberName(),
                        classField.fieldKind(),
                        classField.immutableField(),
                        classField.definitelyDefined(),
                        metaOf(fr),
                        classField.fieldJvmDescriptor(),
                        classField.nonNullField(),
                        classField.defaultCollectionKind());
            }
            String extJvm = allClassJvmNames.get(classField.classTypeId());
            if (extJvm != null && classField.definitelyDefined()) {
                return HirExpr.FieldGet.thisField(
                        lowerExpr(fr.receiver()),
                        tree.textOf(fr.receiverSpan()),
                        -1,
                        extJvm,
                        classField.memberIndex(),
                        classField.memberName(),
                        classField.fieldKind(),
                        classField.immutableField(),
                        true,
                        metaOf(fr),
                        classField.fieldJvmDescriptor(),
                        classField.nonNullField(),
                        classField.defaultCollectionKind());
            }
        }
        int staticFieldSlot =
                (!fr.safeNull()
                                && fr.isStatic()
                                && fr.ownerType() != null
                                && !fr.ownerType().isEnum()
                                && fr.fieldIndex() >= 0
                                && !fr.isPrivate()
                                && !fr.isMutable()
                                && fr.receiver().type()
                                        instanceof org.babblelang.analysis.model.Type.ClassValue)
                        ? fr.fieldIndex()
                        : -1;
        HirExpr.FieldGet ds =
                HirExpr.FieldGet.dynamicSelect(
                        lowerExpr(fr.receiver()),
                        tree.textOf(fr.receiverSpan()),
                        fr.fieldName(),
                        false,
                        staticFieldSlot,
                        staticFieldSlot < 0 ? interfaceFieldOwner(fr) : null,
                        metaOf(fr));
        if (fr.isPublicStaticDef()) {
            publicStaticDefSelects.add(ds);
        }
        return ds;
    }

    /**
     * The type id of the static top-level interface that declares the instance field {@code fr}
     * reads, or null (BIP025-D16).
     */
    private String interfaceFieldOwner(TypedExpr.FieldRead fr) {
        TypeDescriptor owner = fr.ownerType();
        if (fr.isStatic()
                || owner == null
                || !owner.isInterface()
                || !owner.isStaticTopLevel()
                || !allInterfaceJvmNames.containsKey(owner.id)) {
            return null;
        }
        return owner.id;
    }

    private HirExpr lowerThisFieldGet(TypedExpr expr, TypedExpr.ThisRef thisRef, String name) {
        int clsId = thisCompiledClassIdAt(thisRef);
        int fieldIdx = compiledFieldIndex(thisRef, name);
        boolean immutableField = false;
        boolean defDefined = false;
        boolean nonNullField = false;
        org.babblelang.analysis.model.CoreCollectionSpec defaultColKind = null;
        String nominalDesc = org.babblelang.analysis.model.NominalRefTypes.OBJECT_DESC;
        if (clsId >= 0 && fieldIdx >= 0) {
            TypedTypeDecl clsDecl = compiledClassDeclAt(thisRef);
            ClassShape shape = clsDecl != null ? lowering.shape(clsDecl.id()) : null;
            if (shape != null) {
                immutableField = shape.isValue() || !shape.isMutable(fieldIdx);
                defDefined =
                        shape.isHeaderParameterMember(fieldIdx)
                                || (thisRef.insideMethod()
                                        && lowering.isAllDefFieldsFinalSafe(clsDecl.id()));
            }
            if (clsDecl != null && clsDecl.typeDescriptor() != null) {
                TypeDescriptor td = clsDecl.typeDescriptor();
                String nom = td.memberNominalDescriptors.get(name);
                if (nom != null) {
                    nominalDesc = nom;
                }
                nonNullField = td.nonNullFields.contains(name);
                TypeDescriptor.Member mem = td.findMember(name);
                if (mem != null) {
                    defaultColKind = mem.defaultCollectionKind;
                }
            }
        }
        return HirExpr.FieldGet.thisField(
                lowerExpr(thisRef),
                null,
                clsId,
                null,
                fieldIdx,
                name,
                PrimitiveKind.NONE,
                immutableField,
                defDefined,
                metaOf(expr),
                nominalDesc,
                nonNullField,
                defaultColKind);
    }

    private HirExpr lowerVarAssign(TypedExpr.Assign assign) {
        HirExpr value = wrapJavaSam(lowerExpr(assign.rhs()), assign.nodeId());
        if (assign.compoundOp() != null) {
            value =
                    FlagSetHirBuilder.adaptCompoundRhs(
                            this, assign.type(), assign.rhs(), value, assign.span().line());
        }
        ExprMeta meta = metaOf(assign);
        HirVar v = hirVar(assign.binding());
        org.babblelang.analysis.model.TensorCallPlan tPlan =
                assign.compoundOp() != null ? lowering.tensorPlan(assign.nodeId()) : null;
        if (tPlan != null) {
            HirExpr cur =
                    v != null
                            ? new HirExpr.VarRead(v, meta)
                            : new HirExpr.NameRead(assign.name(), false, false, meta);
            HirExpr combined =
                    HirExpr.Intrinsic.tensorOp(tPlan, cur, List.of(), List.of(value), false, meta);
            if (v != null) {
                return new HirExpr.VarAssign(
                        v, null, combined, assign.name(), tree.textOf(assign.valueSpan()), meta);
            }
            return new HirExpr.NameAssign(
                    assign.name(),
                    null,
                    combined,
                    assign.name(),
                    tree.textOf(assign.valueSpan()),
                    meta);
        }
        if (v != null) {
            return new HirExpr.VarAssign(
                    v,
                    assign.compoundOp(),
                    value,
                    assign.name(),
                    tree.textOf(assign.valueSpan()),
                    meta);
        }
        return new HirExpr.NameAssign(
                assign.name(),
                assign.compoundOp(),
                value,
                assign.name(),
                tree.textOf(assign.valueSpan()),
                meta);
    }

    HirExpr lowerFieldWrite(TypedExpr.FieldWrite fw) {
        HirExpr write = lowerFieldStore(fw);
        if (!ResolvedTarget.Call.BuiltinOwnership.PUT.equals(
                lowering.builtinOwnershipCall(fw.nodeId()))) {
            return write;
        }
        // Filling an owned field yields null, never a second reference to the value (BIP109).
        ExprMeta meta = metaOf(fw);
        return new HirExpr.Block(
                List.of(write, new HirExpr.Const(null, meta)),
                false,
                new String[0],
                List.of(),
                -1,
                meta);
    }

    private HirExpr lowerFieldStore(TypedExpr.FieldWrite fw) {
        HirExpr value = wrapJavaSam(lowerExpr(fw.rhs()), fw.nodeId());
        if (fw.compoundOp() != null) {
            value =
                    FlagSetHirBuilder.adaptCompoundRhs(
                            this, fw.type(), fw.rhs(), value, fw.span().line());
        }
        ExprMeta meta = metaOf(fw);
        if (fw.receiver() instanceof TypedExpr.ThisRef thisRef) {
            int clsId = thisCompiledClassIdAt(thisRef);
            int initMember = lowering.thisFieldInitMember(fw.nodeId());
            if (initMember >= 0 && fw.compoundOp() == null && clsId >= 0) {
                return HirExpr.FieldSet.thisFieldInit(
                        clsId, initMember, fw.fieldName(), value, meta);
            }
            int fieldIdx = compiledFieldIndex(thisRef, fw.fieldName());
            boolean defDefined = false;
            PrimitiveKind fk = PrimitiveKind.NONE;
            String nominalDesc = null;
            if (clsId >= 0) {
                TypedTypeDecl clsDecl = compiledClassDeclAt(thisRef);
                ClassShape shape = clsDecl != null ? lowering.shape(clsDecl.id()) : null;
                if (shape != null && shape.isValue()) {
                    fieldIdx = -1;
                } else if (shape != null && fieldIdx >= 0) {
                    defDefined =
                            shape.isHeaderParameterMember(fieldIdx)
                                    || (thisRef.insideMethod()
                                            && lowering.isAllDefFieldsFinalSafe(clsDecl.id()));
                    if (clsDecl.typeDescriptor() != null) {
                        fk =
                                clsDecl.typeDescriptor()
                                        .memberKinds
                                        .getOrDefault(fw.fieldName(), PrimitiveKind.NONE);
                        nominalDesc =
                                clsDecl.typeDescriptor()
                                        .memberNominalDescriptors
                                        .get(fw.fieldName());
                    }
                }
            }
            return HirExpr.FieldSet.thisField(
                    lowerExpr(fw.receiver()),
                    null,
                    clsId,
                    null,
                    fieldIdx,
                    fw.fieldName(),
                    fw.compoundOp(),
                    value,
                    fieldTargetLabel(fw.receiverSpan(), fw.fieldName()),
                    tree.textOf(fw.valueSpan()),
                    fk,
                    nominalDesc,
                    defDefined,
                    meta);
        }
        LoweringTargets.ClassFieldTarget classField = lowering.classFieldTarget(fw.nodeId());
        if (classField != null) {
            String recvText = receiverLabel(fw.receiverSpan());
            Integer localClsId = localClassIdsByShapeId.get(classField.classTypeId());
            if (localClsId != null) {
                return HirExpr.FieldSet.thisField(
                        lowerExpr(fw.receiver()),
                        recvText,
                        localClsId,
                        null,
                        classField.memberIndex(),
                        classField.memberName(),
                        fw.compoundOp(),
                        value,
                        fieldTargetLabel(fw.receiverSpan(), fw.fieldName()),
                        tree.textOf(fw.valueSpan()),
                        classField.fieldKind(),
                        classField.fieldJvmDescriptor(),
                        classField.definitelyDefined(),
                        meta);
            }
            String extJvm = allClassJvmNames.get(classField.classTypeId());
            if (extJvm != null && classField.definitelyDefined()) {
                return HirExpr.FieldSet.thisField(
                        lowerExpr(fw.receiver()),
                        recvText,
                        -1,
                        extJvm,
                        classField.memberIndex(),
                        classField.memberName(),
                        fw.compoundOp(),
                        value,
                        fieldTargetLabel(fw.receiverSpan(), fw.fieldName()),
                        tree.textOf(fw.valueSpan()),
                        classField.fieldKind(),
                        classField.fieldJvmDescriptor(),
                        true,
                        meta);
            }
        }
        LoweringTargets.JavaFieldTarget javaField = lowering.javaFieldTarget(fw.nodeId());
        if (javaField != null) {
            String recvText = receiverLabel(fw.receiverSpan());
            return HirExpr.FieldSet.javaField(
                    lowerExpr(fw.receiver()),
                    recvText,
                    javaField.isStatic() && isPureStaticJavaChain(fw.receiver()),
                    javaField,
                    fw.compoundOp(),
                    value,
                    fieldTargetLabel(fw.receiverSpan(), fw.fieldName()),
                    tree.textOf(fw.valueSpan()),
                    meta);
        }
        String recvText = receiverLabel(fw.receiverSpan());
        return HirExpr.FieldSet.dynamic(
                lowerExpr(fw.receiver()),
                recvText,
                fw.fieldName(),
                fw.compoundOp(),
                value,
                fieldTargetLabel(fw.receiverSpan(), fw.fieldName()),
                tree.textOf(fw.valueSpan()),
                meta);
    }

    private HirExpr lowerJavaFieldWrite(TypedExpr.JavaFieldWrite jfw) {
        HirExpr value = wrapJavaSam(lowerExpr(jfw.rhs()), jfw.nodeId());
        ExprMeta meta = metaOf(jfw);
        String recvText = receiverLabel(jfw.receiverSpan());
        LoweringTargets.JavaFieldTarget javaField = lowering.javaFieldTarget(jfw.nodeId());
        if (javaField != null) {
            return HirExpr.FieldSet.javaField(
                    lowerExpr(jfw.receiver()),
                    recvText,
                    javaField.isStatic() && isPureStaticJavaChain(jfw.receiver()),
                    javaField,
                    jfw.compoundOp(),
                    value,
                    fieldTargetLabel(jfw.receiverSpan(), jfw.fieldName()),
                    tree.textOf(jfw.valueSpan()),
                    meta);
        }
        return HirExpr.FieldSet.dynamic(
                lowerExpr(jfw.receiver()),
                recvText,
                jfw.fieldName(),
                jfw.compoundOp(),
                value,
                fieldTargetLabel(jfw.receiverSpan(), jfw.fieldName()),
                tree.textOf(jfw.valueSpan()),
                meta);
    }

    /** The receiver of a field assignment as written, for runtime messages. */
    private String receiverLabel(SourceSpan receiverSpan) {
        String text = tree.textOf(receiverSpan);
        return text != null ? text : "";
    }

    /** A field assignment's target as written ({@code obj.x}), for runtime messages. */
    private String fieldTargetLabel(SourceSpan receiverSpan, String fieldName) {
        return receiverLabel(receiverSpan) + "." + fieldName;
    }

    // ---------------------------------------------------------------- helpers

    TypedTypeDecl compiledClassDeclAt(TypedExpr.ThisRef thisRef) {
        int tid = thisRef.ownerTypeDeclId();
        if (tid > 0 && compiledClassJvmNames.containsKey(tid)) {
            return tree.typeDecl(tid);
        }
        return null;
    }

    private int thisCompiledClassIdAt(TypedExpr.ThisRef thisRef) {
        int tid = thisRef.ownerTypeDeclId();
        return tid > 0 && compiledClassJvmNames.containsKey(tid) ? classIds.get(tid) : -1;
    }

    private int compiledFieldIndex(TypedExpr.ThisRef thisRef, String member) {
        TypedTypeDecl clsDecl = compiledClassDeclAt(thisRef);
        if (clsDecl == null) {
            return -1;
        }
        ClassShape shape = lowering.shape(clsDecl.id());
        if (shape == null) {
            return -1;
        }
        int index = shape.memberIndex(member);
        return index >= 0 && !shape.isMethod(index) ? index : -1;
    }

    boolean isPureStaticJavaChain(TypedExpr expr) {
        while (expr instanceof TypedExpr.Widen w) {
            expr = w.expr();
        }
        while (expr instanceof TypedExpr.Block b
                && b.isExprBlock()
                && b.statements().size() == 1
                && b.declaredFrameBindings().isEmpty()
                && !b.opensScope()) {
            expr = b.statements().get(0);
        }
        if (expr instanceof TypedExpr.CoreTypeRef ctr
                && ctr.refKind() == TypedExpr.CoreRefKind.EXCEPTION) {
            return true;
        }
        if (expr instanceof TypedExpr.FieldRead fr) {
            return !fr.safeNull() && isPureStaticJavaChain(fr.receiver());
        }
        if (expr instanceof TypedExpr.JavaFieldRead jfr) {
            return !jfr.safeNull() && isPureStaticJavaChain(jfr.receiver());
        }
        if (expr instanceof TypedExpr.BoundMethod bm) {
            return !bm.safeNull() && isPureStaticJavaChain(bm.receiver());
        }
        if (expr instanceof TypedExpr.VarRef vr) {
            BindingInfo bi = vr.binding() != null ? tree.bindingInfo(vr.binding()) : null;
            boolean isFrame = bi != null && bi.isFrameVar();
            if (("java".equals(vr.name()) || "javax".equals(vr.name())) && !isFrame) {
                return true;
            }
            return isFrame && lowering.isDefinitelyDefinedBinding(vr.binding());
        }
        return false;
    }

    String resolveBabbleJvmName(String typeId) {
        String iface = allInterfaceJvmNames.get(typeId);
        if (iface != null) {
            return iface;
        }
        String cls = allClassJvmNames.get(typeId);
        if (cls != null) {
            return cls;
        }
        String local = localClassJvmNamesById.get(typeId);
        if (local != null) {
            return local;
        }
        return "java/lang/Object";
    }
}
