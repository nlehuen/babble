package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.constant.DynamicConstantDesc;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirCaptureFreeAnalysis;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirStaticBlock;
import org.babblelang.ir.hir.HirTypeRef;
import org.babblelang.ir.hir.HirVar;

/**
 * AST-free JVM bytecode emitter consuming a {@link HirModule} (BIP014-I1, BIP014-D8).
 *
 * <p>Coordinates module-level code generation and expression dispatch, delegating entry points to
 * {@link MethodEntryEmitter}, frame variables and cells to {@link FrameVarEmitter}, and expression
 * families to {@link AssignAndMemberEmitter}, {@link ControlAndOpEmitter}, {@link MatchEmitter},
 * {@link CallEmitter}, {@link BridgeHelpers}, {@link ClassGen}, {@link InterfaceGen}, and {@link
 * ConstantPool} using per-method state in {@link MethodEmitContext} (BIP027-I2).
 */
final class HirEmitter {
    static final int SELF = 0;
    static final int INSTANCE = 1;
    static final int ARGS = 2;
    static final int NAMES = 3;
    static final int FN_NS = 5;

    final HirModule module;
    final String className;
    final String sourceName;
    final String sourceFile;
    final ClassLoader runtimeLoader;
    final ConstantPool constantPool;
    final Map<String, String> allInterfaceJvmNames;
    final Map<String, String> allClassJvmNames;
    final Map<String, List<String>> generatedClassParents = new HashMap<>();
    final Map<String, List<String>> generatedInterfaceParents = new HashMap<>();

    final MethodEmitContext ctx = new MethodEmitContext();
    final JvmClassHierarchy classHierarchy;
    final JvmClassBuilder classWriter;
    final JvmDebugEmitter debugEmitter;
    final JvmLocalVarEmitter localVars;
    final JvmNominalTypes nominalTypes;
    final MethodEntryEmitter entries;
    final FrameVarEmitter frameVars;
    final BridgeHelpers bridges;
    final AssignAndMemberEmitter assigns;
    final ControlAndOpEmitter controlOps;
    final MatchEmitter matchEmitter;
    final CallEmitter calls;
    final ParallelEmitter parallelEmitter;
    final RunChunkEmitter runChunkEmitter;
    final JvmTensorEmitter tensors;
    final Set<Integer> captureFreeFunctions;
    final Set<Integer> elidedPrivateFunctions;
    final Set<String> elidedPrivateDefNames;
    final Set<HirExpr> elidedPrivateTopDefs;

    record InlineDefaultTarget(InterfaceGen ifaceGen, String jvmMethodName, String descriptor) {}

    final Map<Integer, InlineDefaultTarget> inlineInterfaceDefaults = new LinkedHashMap<>();

    private final Map<Integer, InterfaceGen> interfaceGens = new LinkedHashMap<>();
    private final Map<String, InterfaceGen> interfaceGensByTypeId = new LinkedHashMap<>();
    private final Map<Integer, ClassGen> classGens = new LinkedHashMap<>();
    private final Map<String, JvmClassBuilder> writersByJvmName = new LinkedHashMap<>();

    /**
     * Whether the bodies of functions and methods read names through caching {@code Bootstrap.name}
     * sites (from {@code -O1}): their namespace is the same closure from call to call, unlike
     * {@code run}'s, a static block's or a namespace-scoped function's.
     */
    boolean cacheNameReadsInBodies;

    HirEmitter(HirModule module, ClassLoader runtimeLoader) {
        this(module, runtimeLoader, null, true);
    }

    HirEmitter(HirModule module, ClassLoader runtimeLoader, String sourceFileOverride) {
        this(module, runtimeLoader, sourceFileOverride, true);
    }

    HirEmitter(
            HirModule module, ClassLoader runtimeLoader, String sourceFileOverride, boolean debug) {
        this.module = module;
        this.className = module.className();
        this.sourceName = module.sourceName();
        this.sourceFile =
                sourceFileName(sourceFileOverride != null ? sourceFileOverride : sourceName);
        this.runtimeLoader = runtimeLoader;
        this.constantPool = new ConstantPool(className, sourceName, this::resolveEnumJvmName);
        this.allInterfaceJvmNames = module.allInterfaceJvmNames();
        this.allClassJvmNames = module.allClassJvmNames();
        this.classHierarchy =
                new JvmClassHierarchy(
                        runtimeLoader, className, generatedClassParents, generatedInterfaceParents);
        this.classWriter = new JvmClassBuilder(classHierarchy);
        this.writersByJvmName.put(className, classWriter);
        this.debugEmitter = new JvmDebugEmitter(module, sourceFile, debug);
        this.localVars = new JvmLocalVarEmitter(debug);
        this.nominalTypes =
                new JvmNominalTypes(
                        this.allClassJvmNames, this.allInterfaceJvmNames, this::resolveEnumJvmName);
        this.entries = new MethodEntryEmitter(this);
        this.frameVars = new FrameVarEmitter(this);
        this.bridges = new BridgeHelpers(this);
        this.assigns = new AssignAndMemberEmitter(this);
        this.controlOps = new ControlAndOpEmitter(this);
        this.matchEmitter = new MatchEmitter(this);
        this.calls = new CallEmitter(this);
        this.parallelEmitter = new ParallelEmitter(this);
        this.runChunkEmitter = new RunChunkEmitter(this);
        this.tensors = new JvmTensorEmitter(this);
        this.captureFreeFunctions = HirCaptureFreeAnalysis.compute(module);
        ElidedPrivateDefs elided =
                computeElidedPrivateDefs(module, className, captureFreeFunctions);
        this.elidedPrivateFunctions = elided.functionIds();
        this.elidedPrivateDefNames = elided.defNames();
        this.elidedPrivateTopDefs = elided.topDefs();
    }

    org.babblelang.common.DebugIndex debugIndex() {
        return debugEmitter.buildDebugIndex();
    }

    void ensureRefDescriptor(String resolvedDesc) {
        String targetInternal = JvmNominalTypes.internalNameOfDescriptor(resolvedDesc);
        if (targetInternal != null) {
            ensureRefInternalName(targetInternal);
        }
    }

    void ensureRefInternalName(String targetInternal) {
        if (targetInternal == null || OBJECT.equals(targetInternal)) {
            return;
        }
        String known = ctx.stackRefInternalName;
        if (MethodEmitContext.NULL_REF.equals(known)) {
            return;
        }
        if (known != null && classHierarchy.isJvmAssignable(targetInternal, known)) {
            return;
        }
        ctx.mv.checkcast(targetInternal);
    }

    ClassGen classGen(int classId) {
        return classGens.get(classId);
    }

    InterfaceGen interfaceGenByTypeId(String typeId) {
        return interfaceGensByTypeId.get(typeId);
    }

    String currentOwnerJvmName() {
        return ctx.currentWriter != null && ctx.currentWriter.internalName() != null
                ? ctx.currentWriter.internalName()
                : className;
    }

    String functionOwnerJvmName(HirFunction fn) {
        String owner = fn.lambdaOwnerJvmName();
        return owner != null && writersByJvmName.containsKey(owner) ? owner : className;
    }

    boolean functionOwnerIsInterface(HirFunction fn) {
        String owner = fn.lambdaOwnerJvmName();
        return owner != null && fn.lambdaOwnerIsInterface() && writersByJvmName.containsKey(owner);
    }

    JvmClassBuilder functionOwnerWriter(HirFunction fn) {
        String owner = fn.lambdaOwnerJvmName();
        if (owner != null) {
            JvmClassBuilder w = writersByJvmName.get(owner);
            if (w != null) {
                return w;
            }
        }
        return classWriter;
    }

    void line(int lineNumber) {
        ctx.line(lineNumber);
    }

    private record LocalInnerEntry(String internalName, String innerSimple, int access) {}

    private final List<LocalInnerEntry> localInnerClasses = new ArrayList<>();

    void registerLocalInnerClassIfNeeded(JvmClassBuilder writer, String internalName, int access) {
        int slash = internalName.lastIndexOf('/');
        String simple = slash >= 0 ? internalName.substring(slash + 1) : internalName;
        int dollar = simple.lastIndexOf('$');
        if (dollar <= 0 || dollar + 1 >= simple.length()) {
            return;
        }
        for (int i = dollar + 1; i < simple.length(); i++) {
            if (!Character.isDigit(simple.charAt(i))) {
                return;
            }
        }
        String raw = simple.substring(0, dollar);
        String innerSimple =
                ("class".equals(raw)
                                || "record".equals(raw)
                                || "interface".equals(raw)
                                || "enum".equals(raw))
                        ? null
                        : raw;
        writer.outerClass(className);
        writer.innerClass(internalName, null, innerSimple, access);
        localInnerClasses.add(new LocalInnerEntry(internalName, innerSimple, access));
    }

    /**
     * Generates the script class, JVM interfaces, and compiled Babble classes from {@link #module}.
     */
    Map<String, byte[]> generate() {
        prepareTypes();
        classWriter.header(
                JAVA_25_VERSION, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, className, OBJECT, null);
        classWriter.source(sourceFile, debugEmitter.smap());
        for (InterfaceGen iface : interfaceGens.values()) {
            classWriter.nestMember(iface.name);
        }
        for (ClassGen gen : classGens.values()) {
            classWriter.nestMember(gen.name);
        }
        for (LocalInnerEntry inner : localInnerClasses) {
            classWriter.innerClass(inner.internalName(), null, inner.innerSimple(), inner.access());
        }

        generateRun();
        entries.drainPendingMethods();
        for (InterfaceGen iface : interfaceGens.values()) {
            iface.emitBody();
        }
        for (ClassGen gen : classGens.values()) {
            gen.emitInterfaceBridges();
            gen.emitToStringIfNeeded();
            gen.emitFastRecordConstructors();
        }
        entries.drainPendingMethods();
        constantPool.emitClinit(classWriter);
        Map<String, byte[]> classes = new LinkedHashMap<>();
        classes.put(className, classWriter.toByteArray());
        for (InterfaceGen iface : interfaceGens.values()) {
            classes.put(iface.name, iface.writer.toByteArray());
        }
        for (ClassGen gen : classGens.values()) {
            classes.put(gen.name, gen.writer.toByteArray());
        }
        return classes;
    }

    private void prepareTypes() {
        Set<Integer> inlineCandidates =
                HirCaptureFreeAnalysis.computeInlineInterfaceDefaults(module, captureFreeFunctions);
        for (HirInterface iface : module.interfaces().values()) {
            generatedInterfaceParents.put(iface.jvmName(), iface.extendedJvmInterfaces());
            InterfaceGen gen = new InterfaceGen(this, iface);
            interfaceGens.put(iface.id(), gen);
            interfaceGensByTypeId.put(iface.shape().id(), gen);
            writersByJvmName.put(gen.name, gen.writer);
            gen.registerInlineDefaults(inlineCandidates, inlineInterfaceDefaults);
        }
        java.util.Set<Integer> fbipReusedClassIds = collectFbipReusedClassIds(module);
        for (HirClass cls : module.classes().values()) {
            if (!cls.hasCompiledClass()) {
                continue;
            }
            List<String> parents = new ArrayList<>(3 + cls.implementedJvmInterfaces().size());
            if (cls.isEnum()) {
                parents.add("java/lang/Enum");
                parents.add(RUNTIME + "BabbleEnumConstant");
            } else {
                parents.add(OBJECT);
            }
            parents.add(BABBLE_COMPILED_OBJECT);
            parents.addAll(cls.implementedJvmInterfaces());
            generatedClassParents.put(cls.jvmName(), List.copyOf(parents));
            ClassGen gen = new ClassGen(this, cls, fbipReusedClassIds.contains(cls.id()));
            classGens.put(cls.id(), gen);
            writersByJvmName.put(gen.name, gen.writer);
            gen.begin();
        }
    }

    private static java.util.Set<Integer> collectFbipReusedClassIds(HirModule module) {
        java.util.Set<Integer> reused = new java.util.HashSet<>();
        for (HirExpr e : module.topLevelStatements()) {
            scanRecordReuse(e, reused);
        }
        for (HirFunction fn : module.functions().values()) {
            for (HirParam p : fn.params()) {
                scanRecordReuse(p.defaultValue(), reused);
            }
            for (HirExpr e : fn.body()) {
                scanRecordReuse(e, reused);
            }
        }
        for (HirClass cls : module.classes().values()) {
            for (HirParam p : cls.params()) {
                scanRecordReuse(p.defaultValue(), reused);
            }
            for (HirExpr e : cls.body()) {
                scanRecordReuse(e, reused);
            }
            for (org.babblelang.ir.hir.HirConstructor ctor : cls.constructors()) {
                for (HirParam p : ctor.params()) {
                    scanRecordReuse(p.defaultValue(), reused);
                }
                for (HirExpr e : ctor.preDelegateBody()) {
                    scanRecordReuse(e, reused);
                }
                for (org.babblelang.ir.hir.HirCallArg a : ctor.delegateArgs()) {
                    scanRecordReuse(a.value(), reused);
                }
                for (HirExpr e : ctor.body()) {
                    scanRecordReuse(e, reused);
                }
            }
            if (cls.staticBlock() != null) {
                for (HirExpr e : cls.staticBlock().body()) {
                    scanRecordReuse(e, reused);
                }
            }
        }
        return reused;
    }

    private static void scanRecordReuse(HirExpr expr, java.util.Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.RecordReuse rr && rr.classId() >= 0) {
            out.add(rr.classId());
        }
        expr.forEachChild(child -> scanRecordReuse(child, out));
    }

    // ---------------------------------------------------------------- run / chunking

    private void generateRun() {
        runChunkEmitter.generateRun();
    }

    // ---------------------------------------------------------------- method lifecycle

    void beginMethod(
            JvmClassBuilder writer,
            int ownerId,
            int access,
            String name,
            String descriptor,
            int firstFreeLocal,
            int ns,
            List<HirVar> captured) {
        JvmCodeWriter mv = writer.beginMethod(access, name, descriptor);
        ctx.reset(mv, ownerId, firstFreeLocal, ns, captured);
        ctx.currentWriter = writer;
        ctx.currentMethodName = name;
        String ownerClass = writer.internalName() != null ? writer.internalName() : className;
        debugEmitter.beginMethod(ownerClass, name);
        localVars.beginMethod(ctx);
        if ((access & ACC_STATIC) == 0 && ownerClass != null) {
            localVars.recordParam("this", "L" + ownerClass + ";", 0, ctx);
        }
        ctx.onFinishDebug =
                () -> {
                    localVars.finishMethod(ctx);
                    debugEmitter.endMethod();
                };
    }

    void getStringArray(String[] values) {
        constantPool.emitStringArray(ctx.mv, values);
    }

    void loadCurrentNamespace() {
        if (ctx.nsLocal >= 0) {
            ctx.mv.aload(ctx.nsLocal);
        } else if (ctx.lazyFrameNs) {
            entries.loadClosure();
        } else {
            throw new IllegalStateException("No active namespace in current method context");
        }
    }

    // ---------------------------------------------------------------- entry-point & frame
    // forwarders

    void ensureFunctionScheduled(HirFunction fn) {
        entries.ensureFunctionScheduled(fn);
    }

    void emitCompiledMethodConstant(JvmCodeWriter mv, HirFunction fn, ClassGen gen) {
        ensureFunctionScheduled(fn);
        String targetDesc =
                fn.hasSpec() ? nominalTypes.methodSpecDescriptor(fn) : METHOD_DESCRIPTOR;
        constantPool.emitCompiledMethod(mv, fn, gen.name, targetDesc);
    }

    void emitMethodOverloadSetConstant(
            JvmCodeWriter mv, HirExpr.MakeOverloadSet mos, ClassGen gen) {
        List<HirExpr> ops = mos.operands();
        DynamicConstantDesc<?>[] condies = new DynamicConstantDesc<?>[ops.size()];
        for (int i = 0; i < ops.size(); i++) {
            HirExpr.FunctionRef ref = (HirExpr.FunctionRef) ops.get(i);
            HirFunction fn = module.function(ref.functionId());
            ensureFunctionScheduled(fn);
            ClassGen owner = gen != null ? gen : classGens.get(fn.ownerClassId());
            String targetDesc =
                    fn.hasSpec() ? nominalTypes.methodSpecDescriptor(fn) : METHOD_DESCRIPTOR;
            condies[i] = constantPool.compiledMethodCondy(fn, owner.name, targetDesc);
        }
        constantPool.emitMethodOverloadSet(mv, mos.metas(), condies);
    }

    List<HirVar> declareVariables(List<HirVar> variables) {
        return frameVars.declareVariables(variables);
    }

    void initVariable(HirVar variable, PrimitiveKind vk) {
        frameVars.initVariable(variable, vk);
    }

    void loadVariable(HirVar variable, int lineNumber) {
        frameVars.loadVariable(variable, lineNumber);
    }

    void storeVariable(HirVar variable, boolean definition, PrimitiveKind vk, int lineNumber) {
        frameVars.storeVariable(variable, definition, vk, lineNumber, true);
    }

    void storeVariable(
            HirVar variable,
            boolean definition,
            PrimitiveKind vk,
            int lineNumber,
            boolean valueNeeded) {
        frameVars.storeVariable(variable, definition, vk, lineNumber, valueNeeded);
    }

    void loadName(String name, boolean finalAndDefined, int lineNumber) {
        frameVars.loadName(name, finalAndDefined, lineNumber);
    }

    void loadVarOrName(HirVar var, String name, int lineNumber) {
        frameVars.loadVarOrName(var, name, lineNumber);
    }

    void inFrameScope(Runnable body) {
        frameVars.inFrameScope(body);
    }

    void withNamespace(int namespace, Runnable body) {
        frameVars.withNamespace(namespace, body);
    }

    // ---------------------------------------------------------------- statements & expression
    // dispatch

    void statements(List<HirExpr> statements) {
        if (statements.isEmpty()) {
            ctx.mv.aconst_null();
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        int last = statements.size() - 1;
        for (int i = 0; i < last; i++) {
            emitStmt(statements.get(i));
        }
        emitAndWiden(statements.get(last));
    }

    /** Emits every statement in {@code statements} in void position (no value left on stack). */
    void statementsVoid(List<HirExpr> statements) {
        for (HirExpr stmt : statements) {
            emitStmt(stmt);
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /**
     * Emits {@code expr} in statement (void) position, omitting unused DUP/POP and loop result
     * slots.
     */
    void emitStmt(HirExpr expr) {
        ctx.stackKind = PrimitiveKind.NONE;
        switch (expr) {
            case HirExpr.Const ignored -> {}
            case HirExpr.Def d -> {
                debugEmitter.emitExprLocation(d, ctx);
                assigns.emitDef(d, false);
            }
            case HirExpr.VarAssign a -> {
                debugEmitter.emitExprLocation(a, ctx);
                assigns.emitVarAssign(a, false);
            }
            case HirExpr.FieldSet fs
                    when !(fs.target() instanceof HirFieldTarget.DynamicMember) -> {
                debugEmitter.emitExprLocation(fs, ctx);
                int[] saved = JvmDeadTensorDonator.saveDyingBeforeStmt(ctx, fs, null);
                if (saved != null) {
                    assigns.emitFieldSet(fs, true);
                    JvmDeadTensorDonator.donateAfterExprOnStack(ctx, saved);
                    popOn(ctx.mv, ctx.stackKind);
                } else {
                    assigns.emitFieldSet(fs, false);
                }
            }
            case HirExpr.Intrinsic in
                    when in.op() instanceof HirIntrinsic.ArrayOp op
                            && op.kind().isVoidWrite()
                            && in.meta().checkedType() == null
                            && in.meta().wideningRank() < 0 -> {
                debugEmitter.emitExprLocation(in, ctx);
                assigns.emitArrayOp(in, op, false);
            }
            case HirExpr.Intrinsic in
                    when in.op() instanceof HirIntrinsic.SliceOp op
                            && op.kind().isVoidWrite()
                            && in.meta().checkedType() == null
                            && in.meta().wideningRank() < 0 -> {
                debugEmitter.emitExprLocation(in, ctx);
                JvmSliceEmitter.emit(this, in, op, false);
            }
            case HirExpr.Intrinsic in
                    when in.op() instanceof HirIntrinsic.NdSeqOp ns
                            && ns.plan() != null
                            && (ns.plan().mutatesReceiver()
                                    || ns.plan().kind()
                                            == org.babblelang.analysis.model.SeqCallPlan.OpKind
                                                    .OP_COPY_TO)
                            && in.meta().checkedType() == null
                            && in.meta().wideningRank() < 0 -> {
                debugEmitter.emitExprLocation(in, ctx);
                JvmNdSeqEmitter.emit(this, in, ns, false);
            }
            case HirExpr.While w -> {
                int[] saved = JvmDeadTensorDonator.saveDyingBeforeStmt(ctx, w, null);
                controlOps.loops.emitWhile(w, false);
                JvmDeadTensorDonator.donateAfterVoidStmt(ctx, saved);
            }
            case HirExpr.For f -> {
                int[] saved = JvmDeadTensorDonator.saveDyingBeforeStmt(ctx, f, null);
                controlOps.loops.emitFor(f, false);
                JvmDeadTensorDonator.donateAfterVoidStmt(ctx, saved);
            }
            case HirExpr.Block b -> controlOps.emitBlock(b, false);
            case HirExpr.If i -> controlOps.emitIf(i, false);
            case HirExpr.Return r -> controlOps.tryCatch.emitReturn(r, false);
            case HirExpr.Throw th -> controlOps.tryCatch.emitThrow(th, false);
            case HirExpr.Break b -> controlOps.loops.emitBreak(b, false);
            case HirExpr.Continue c -> controlOps.loops.emitContinue(c, false);
            case HirExpr.Annotation a when !(a.op() instanceof AnnotationOp.TypeApply) ->
                    emitStmt(a.operand());
            case HirExpr.Literally l -> {
                if (mayUseTensorBackend(l.body())) {
                    controlOps.tryCatch.emitForceCpuLiterally(l, false);
                } else {
                    emitStmt(l.body());
                }
            }
            case HirExpr.Coerce c
                    when c.meta().checkedType() == null && c.isDroppableStmtCoerce() ->
                    emitStmt(c.operand());
            default -> {
                emitExpr(expr);
                popOn(ctx.mv, ctx.stackKind);
            }
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitExpr(HirExpr expr) {
        ctx.stackKind = PrimitiveKind.NONE;
        int prevOverride = ctx.activeLineOverride;
        if (!(expr instanceof HirExpr.Block
                || expr instanceof HirExpr.Annotation
                || expr instanceof HirExpr.Literally
                || (expr instanceof HirExpr.Coerce c
                        && ((c.op() instanceof CoerceOp.Convert cv && !cv.isChecked())
                                || c.op() instanceof CoerceOp.ProvenConvert
                                || c.op() instanceof CoerceOp.Widen)))) {
            ctx.activeLineOverride = debugEmitter.emitExprLocation(expr, ctx);
        } else if (expr.meta().inlineSite() == null) {
            ctx.activeLineOverride = 0;
        }
        try {
            boolean hookDeadTensors =
                    ctx.deadTensorPlan != null
                            && !(expr instanceof HirExpr.Def)
                            && !(expr instanceof HirExpr.VarAssign)
                            && !(expr instanceof HirExpr.Return);
            int[] savedDead =
                    hookDeadTensors
                            ? JvmDeadTensorDonator.saveDyingBeforeStmt(ctx, expr, null)
                            : null;
            emitExprSwitch(expr);
            ctx.stackFlagSet = ctx.stackKind.isPrimitive() ? expr.meta().flagSet() : null;
            if (savedDead != null) {
                JvmDeadTensorDonator.donateAfterExprOnStack(ctx, savedDead);
            }
        } finally {
            ctx.activeLineOverride = prevOverride;
        }
    }

    private void emitExprSwitch(HirExpr expr) {
        switch (expr) {
            case HirExpr.Const c -> emitConst(c);
            case HirExpr.CoreCollectionRef r -> emitCoreCollectionRef(r);
            case HirExpr.CoreExceptionRef r -> emitCoreExceptionRef(r);
            case HirExpr.VarRead v -> loadVariable(v.var(), v.meta().line());
            case HirExpr.NameRead n -> {
                loadName(n.name(), n.finalBinding() && n.definitelyDefined(), n.meta().line());
                if (n.meta().checkedType() != null) {
                    controlOps.checkType(n.meta().checkedType());
                }
            }
            case HirExpr.ThisRef t -> loadVarOrName(t.var(), "this", t.meta().line());
            case HirExpr.RecurseRef r -> loadVarOrName(r.var(), "$recurse", r.meta().line());
            case HirExpr.Def d -> assigns.emitDef(d);
            case HirExpr.VarAssign a -> assigns.emitVarAssign(a);
            case HirExpr.NameAssign a -> assigns.emitNameAssign(a);
            case HirExpr.FieldSet fs -> assigns.emitFieldSet(fs, true);
            case HirExpr.FieldGet fg -> assigns.emitFieldGet(fg);
            case HirExpr.Intrinsic in -> emitIntrinsic(in);
            case HirExpr.TensorFusedKernel fk -> tensors.emitTensorFusedKernel(fk);
            case HirExpr.Unary u -> controlOps.emitUnary(u);
            case HirExpr.Binary b -> controlOps.emitBinary(b);
            case HirExpr.Logic l -> controlOps.emitLogic(l);
            case HirExpr.Is i -> controlOps.emitIs(i);
            case HirExpr.As a -> controlOps.emitAsExpr(a);
            case HirExpr.Coerce c -> emitCoerce(c);
            case HirExpr.Annotation a -> {
                if (a.op() instanceof AnnotationOp.TypeApply) {
                    emitBoxed(a.operand());
                } else {
                    emitAndWiden(a.operand());
                }
            }
            case HirExpr.Block b -> controlOps.emitBlock(b);
            case HirExpr.If i -> controlOps.emitIf(i);
            case HirExpr.Match m -> matchEmitter.emitMatch(m);
            case HirExpr.While w -> controlOps.loops.emitWhile(w);
            case HirExpr.For f -> controlOps.loops.emitFor(f);
            case HirExpr.Try t -> controlOps.tryCatch.emitTry(t);
            case HirExpr.Parallel p -> parallelEmitter.emitParallel(p);
            case HirExpr.Break b -> controlOps.loops.emitBreak(b, true);
            case HirExpr.Continue c -> controlOps.loops.emitContinue(c, true);
            case HirExpr.Return r -> controlOps.tryCatch.emitReturn(r, true);
            case HirExpr.Throw th -> controlOps.tryCatch.emitThrow(th, true);
            case HirExpr.Call c -> calls.emitCall(c);
            case HirExpr.SelfTailCall c -> calls.emitSelfTailCall(c);
            case HirExpr.MakeOverloadSet m -> calls.emitMakeOverloadSet(m);
            case HirExpr.OverloadSelect s -> calls.emitOverloadSelect(s);
            case HirExpr.FunctionRef f -> emitFunctionRef(f);
            case HirExpr.ClassExpr c -> emitClassExpr(c);
            case HirExpr.InterfaceExpr i -> emitInterfaceExpr(i);
            case HirExpr.EnumConstRef e -> emitEnumConstRef(e);
            case HirExpr.DirectNew r -> calls.emitDirectNew(r);
            case HirExpr.RecordReuse r -> calls.emitRecordReuse(r);
            case HirExpr.Literally l -> {
                if (mayUseTensorBackend(l.body())) {
                    controlOps.tryCatch.emitForceCpuLiterally(l, true);
                } else {
                    emitAndWiden(l.body());
                }
            }
        }
    }

    private static boolean mayUseTensorBackend(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        boolean[] found = {false};
        scanTensorBackendUse(expr, found);
        return found[0];
    }

    private static void scanTensorBackendUse(HirExpr expr, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.TensorFusedKernel
                || expr instanceof HirExpr.Call
                || expr instanceof HirExpr.SelfTailCall
                || (expr instanceof HirExpr.Intrinsic in
                        && in.op() instanceof HirIntrinsic.TensorOp)) {
            found[0] = true;
            return;
        }
        expr.forEachChild(child -> scanTensorBackendUse(child, found));
    }

    private void emitIntrinsic(HirExpr.Intrinsic in) {
        switch (in.op()) {
            case HirIntrinsic.IntParseFallback f -> emitIntParseFallback(in, f);
            case HirIntrinsic.ArrayCreate c -> assigns.emitArrayCreate(in, c);
            case HirIntrinsic.ArrayOp op -> assigns.emitArrayOp(in, op);
            case HirIntrinsic.SliceOp op -> JvmSliceEmitter.emit(this, in, op, true);
            case HirIntrinsic.TensorOp to -> tensors.emitTensorOp(in, to);
            case HirIntrinsic.NdSeqOp ns -> JvmNdSeqEmitter.emit(this, in, ns, true);
            case HirIntrinsic.AutogradOp ao ->
                    throw new IllegalStateException(
                            "Unlowered HirIntrinsic.AutogradOp reached HirEmitter: "
                                    + ao.plan().kind());
            case HirIntrinsic.EnumOp e -> emitEnumOp(in, e);
            case HirIntrinsic.FlagSetOp fo -> JvmFlagSetEmitter.emitFlagSetOp(this, in, fo);
            case HirIntrinsic.Range r -> controlOps.emitRange(in, r);
        }
    }

    private void emitCoerce(HirExpr.Coerce c) {
        switch (c.op()) {
            case CoerceOp.NonNull n -> controlOps.emitNonNull(c, n);
            case CoerceOp.SpreadAdapt s -> calls.emitSpreadAdapt(c, s);
            case CoerceOp.JavaSamAdapt j -> controlOps.emitJavaSamAdapt(c, j);
            case CoerceOp.Convert cv -> emitConvert(c, cv);
            case CoerceOp.ProvenConvert pv -> emitProvenConvert(c, pv);
            case CoerceOp.BoxFlagSet bf -> JvmFlagSetEmitter.emitBoxFlagSet(this, c, bf);
            case CoerceOp.UnboxFlagSet uf -> JvmFlagSetEmitter.emitUnboxFlagSet(this, c, uf);
            case CoerceOp.Widen w -> {
                emitAndWiden(c.operand());
                widenStackRank(w.wideningRank());
            }
        }
    }

    void emitAndWiden(HirExpr expr) {
        emitExpr(expr);
        widenStackRank(expr.meta().wideningRank());
    }

    void emitAs(HirExpr expr, PrimitiveKind desired) {
        emitAndWiden(expr);
        org.babblelang.ir.hir.HirFlagSetMeta fs = expr.meta().flagSet();
        if (ctx.stackKind == PrimitiveKind.NONE && desired.isPrimitive()) {
            if (fs != null && desired == fs.storageKind()) {
                JvmFlagSetEmitter.emitUnboxOnStack(ctx.mv, fs);
                ctx.stackKind = desired;
                ctx.stackFlagSet = fs;
                return;
            }
            PrimitiveKind exprKind = expr.meta().kind();
            if (exprKind.isPrimitive() && expr.meta().wideningRank() < 0 && exprKind != desired) {
                unboxOn(ctx.mv, exprKind);
                ctx.stackKind = exprKind;
                convertStack(ctx.stackKind, desired);
                return;
            }
        }
        convertStack(ctx.stackKind, desired, desired.isPrimitive() ? fs : null);
    }

    void emitBoxed(HirExpr expr) {
        emitAs(expr, PrimitiveKind.NONE);
    }

    private void emitProvenConvert(HirExpr.Coerce c, CoerceOp.ProvenConvert pv) {
        PrimitiveKind from = c.operand().meta().kind();
        PrimitiveKind to = pv.targetKind();
        if (!from.isPrimitive()) {
            // The operand always throws, such as 0 % 0 once it is folded.
            emitAs(c.operand(), to);
            return;
        }
        emitAs(c.operand(), from);
        emitRawPrimitiveConvert(ctx.mv, from, to);
        ctx.stackKind = to;
        if (c.meta().checkedType() != null) {
            controlOps.checkType(c.meta().checkedType());
        }
    }

    private void emitConvert(HirExpr.Coerce c, CoerceOp.Convert cv) {
        if (!cv.isChecked() || !c.operand().meta().kind().isPrimitive()) {
            emitAs(c.operand(), cv.targetKind());
            return;
        }
        PrimitiveKind from = c.operand().meta().kind();
        PrimitiveKind to = cv.targetKind();
        emitAs(c.operand(), from);
        if (from.isHalfFloat()) {
            emitPrimitiveWidening(ctx.mv, from, PrimitiveKind.FLOAT);
            from = PrimitiveKind.FLOAT;
        }
        ConstantPool.pushString(ctx.mv, cv.checkedArgText());
        ctx.line(c.meta().line());
        String methodName = "check" + convSuffix(from) + "To" + convSuffix(to);
        String methodDesc = "(" + jvmDescriptor(from) + "Ljava/lang/String;)" + jvmDescriptor(to);
        ctx.mv.invokestatic(
                "org/babblelang/runtime/jvm/natives/ConvertFunction", methodName, methodDesc);
        ctx.stackKind = to;
        if (c.meta().checkedType() != null) {
            controlOps.checkType(c.meta().checkedType());
        }
    }

    private static String convSuffix(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "Byte";
            case SHORT -> "Short";
            case INT -> "Int";
            case LONG -> "Long";
            case FLOAT -> "Float";
            case DOUBLE -> "Double";
            case CHAR -> "Char";
            default -> throw new IllegalArgumentException("Expected convertible kind: " + kind);
        };
    }

    private static void emitRawPrimitiveConvert(
            JvmCodeWriter mv, PrimitiveKind from, PrimitiveKind to) {
        if (from == to) {
            return;
        }
        if (to == PrimitiveKind.FLOAT16 || to == PrimitiveKind.BFLOAT16) {
            String owner = to == PrimitiveKind.FLOAT16 ? FLOAT16 : BFLOAT16;
            if (from == PrimitiveKind.DOUBLE) {
                mv.invokestatic(owner, "fromDoubleBits", "(D)S");
            } else if (from == PrimitiveKind.LONG) {
                mv.insn(Opcode.L2D);
                mv.invokestatic(owner, "fromDoubleBits", "(D)S");
            } else if (from == PrimitiveKind.INT) {
                mv.insn(Opcode.I2D);
                mv.invokestatic(owner, "fromDoubleBits", "(D)S");
            } else if (from == PrimitiveKind.FLOAT) {
                mv.invokestatic(owner, "fromFloatBits", "(F)S");
            } else if (from.isHalfFloat()) {
                emitPrimitiveWidening(mv, from, PrimitiveKind.FLOAT);
                mv.invokestatic(owner, "fromFloatBits", "(F)S");
            } else {
                // BYTE, SHORT, CHAR -> exact in float
                mv.insn(Opcode.I2F);
                mv.invokestatic(owner, "fromFloatBits", "(F)S");
            }
            return;
        }
        if (from.isHalfFloat()) {
            emitPrimitiveWidening(mv, from, PrimitiveKind.FLOAT);
            from = PrimitiveKind.FLOAT;
            if (to == PrimitiveKind.FLOAT) {
                return;
            }
        }
        if (from == PrimitiveKind.FLOAT) {
            if (to == PrimitiveKind.DOUBLE) {
                mv.insn(Opcode.F2D);
                return;
            }
            if (to == PrimitiveKind.LONG) {
                mv.insn(Opcode.F2L);
                return;
            }
            mv.insn(Opcode.F2I);
            from = PrimitiveKind.INT;
        }
        if (from == PrimitiveKind.DOUBLE) {
            if (to == PrimitiveKind.FLOAT) {
                mv.insn(Opcode.D2F);
                return;
            }
            if (to == PrimitiveKind.LONG) {
                mv.insn(Opcode.D2L);
                return;
            }
            mv.insn(Opcode.D2I);
            from = PrimitiveKind.INT;
        }
        if (from == PrimitiveKind.LONG) {
            if (to == PrimitiveKind.FLOAT) {
                mv.insn(Opcode.L2F);
                return;
            }
            if (to == PrimitiveKind.DOUBLE) {
                mv.insn(Opcode.L2D);
                return;
            }
            mv.insn(Opcode.L2I);
        }
        switch (to) {
            case BYTE -> mv.insn(Opcode.I2B);
            case SHORT -> {
                if (from != PrimitiveKind.BYTE) {
                    mv.insn(Opcode.I2S);
                }
            }
            case CHAR -> mv.insn(Opcode.I2C);
            case LONG -> mv.insn(Opcode.I2L);
            case FLOAT -> mv.insn(Opcode.I2F);
            case DOUBLE -> mv.insn(Opcode.I2D);
            default -> {}
        }
    }

    void convertStack(PrimitiveKind from, PrimitiveKind to) {
        convertStack(from, to, null);
    }

    void convertStack(
            PrimitiveKind from, PrimitiveKind to, org.babblelang.ir.hir.HirFlagSetMeta targetFs) {
        if (from == to) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        if (to == PrimitiveKind.NONE) {
            if (ctx.stackFlagSet != null) {
                JvmFlagSetEmitter.emitBoxOnStack(this, ctx.stackFlagSet);
                return;
            }
            boxOn(mv, from);
        } else if (from == PrimitiveKind.NONE) {
            if (targetFs != null && to == targetFs.storageKind()) {
                JvmFlagSetEmitter.emitUnboxOnStack(mv, targetFs);
                ctx.stackKind = to;
                ctx.stackFlagSet = targetFs;
                return;
            }
            unboxOn(mv, to);
        } else if (!emitPrimitiveWidening(mv, from, to)) {
            boxOn(mv, from);
            unboxOn(mv, to);
        }
        ctx.stackKind = to;
        ctx.stackFlagSet = null;
    }

    void widenStackRank(int rank) {
        if (rank < 0) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        PrimitiveKind target = targetKindForRank(rank);
        if (ctx.stackKind.isPrimitive() && target != PrimitiveKind.NONE) {
            convertStack(ctx.stackKind, target);
            return;
        }
        if (rank == 5) {
            if (emitPrimitiveWidening(mv, ctx.stackKind, PrimitiveKind.DOUBLE)) {
                ctx.stackKind = PrimitiveKind.DOUBLE;
            } else if (ctx.stackKind == PrimitiveKind.NONE) {
                mv.invokestatic(VALUES, "toDouble", "(Ljava/lang/Object;)Ljava/lang/Object;");
            }
        } else {
            boxOn(mv, ctx.stackKind);
            ConstantPool.pushInt(mv, rank);
            mv.invokestatic(VALUES, "widenNumeric", "(Ljava/lang/Object;I)Ljava/lang/Object;");
            ctx.stackKind = PrimitiveKind.NONE;
        }
    }

    // ---------------------------------------------------------------- literals

    private void emitConst(HirExpr.Const c) {
        ctx.stackKind = JvmOpEmitter.pushConstant(ctx.mv, c.value());
    }

    private void emitIntParseFallback(HirExpr.Intrinsic in, HirIntrinsic.IntParseFallback f) {
        ctx.line(in.meta().line());
        ctx.mv.ldc(f.text());
        ctx.mv.invokestatic("java/lang/Integer", "parseInt", "(Ljava/lang/String;)I");
        ctx.stackKind = PrimitiveKind.INT;
    }

    private void emitCoreCollectionRef(HirExpr.CoreCollectionRef r) {
        ctx.line(r.meta().line());
        if ("flagset".equals(r.collectionKind())) {
            ctx.mv.getstatic(
                    JvmFlagSetEmitter.BABBLE_FLAG_SET,
                    "BARE_FACTORY",
                    "L" + JvmFlagSetEmitter.BABBLE_FLAG_SET + "$Factory;");
            ctx.stackKind = PrimitiveKind.NONE;
            ctx.stackFlagSet = null;
            return;
        }
        ctx.mv.ldc(r.collectionKind());
        ctx.mv.invokestatic(
                RUNTIME + "CoreCollections",
                "constructor",
                "(Ljava/lang/String;)L" + RUNTIME + "Callable;");
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitCoreExceptionRef(HirExpr.CoreExceptionRef r) {
        ctx.line(r.meta().line());
        ctx.mv.ldc(classDesc(org.babblelang.runtime.jvm.BabbleException.class));
        ctx.mv.invokestatic(
                "org/babblelang/runtime/jvm/natives/java/JavaClass",
                "of",
                "(Ljava/lang/Class;)Lorg/babblelang/runtime/jvm/natives/java/JavaClass;");
        ctx.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- function / class / interface
    // values

    private void emitFunctionRef(HirExpr.FunctionRef ref) {
        JvmCodeWriter mv = ctx.mv;
        HirFunction fn = module.function(ref.functionId());
        if (fn.isCompiledClassMethod()) {
            ClassGen owner = classGens.get(fn.ownerClassId());
            emitCompiledMethodConstant(mv, fn, owner);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        InlineDefaultTarget inlineDef = inlineInterfaceDefaults.get(fn.id());
        if (inlineDef != null) {
            constantPool.emitInterfaceDefaultMethod(
                    mv,
                    fn,
                    inlineDef.ifaceGen().name,
                    inlineDef.jvmMethodName(),
                    inlineDef.descriptor());
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        ensureFunctionScheduled(fn);
        boolean cf = captureFreeFunctions.contains(fn.id());
        String ownerJvm = functionOwnerJvmName(fn);
        boolean ownerIsIface = functionOwnerIsInterface(fn);
        String targetDesc =
                fn.hasSpec() ? nominalTypes.functionSpecDescriptor(fn, cf) : BODY_DESCRIPTOR;
        if (cf) {
            constantPool.emitFunctionMeta(mv, fn, ownerJvm, ownerIsIface, targetDesc, true);
            mv.invokestatic(
                    COMPILED_FUNCTION,
                    "create",
                    "(L" + CALLABLE_HANDLES_META + ";)L" + COMPILED_FUNCTION + ";");
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        constantPool.emitFunctionMeta(mv, fn, ownerJvm, ownerIsIface, targetDesc, false);
        if (ctx.nsLocal < 0 && !ctx.lazyFrameNs) {
            mv.aconst_null();
        } else {
            loadCurrentNamespace();
        }
        if (fn.capturedVars().isEmpty()) {
            mv.invokestatic(
                    COMPILED_FUNCTION,
                    "create",
                    "(L"
                            + CALLABLE_HANDLES_META
                            + ";L"
                            + NAMESPACE
                            + ";)L"
                            + COMPILED_FUNCTION
                            + ";");
        } else {
            frameVars.capturedCells(fn.capturedVars());
            mv.invokestatic(
                    COMPILED_FUNCTION,
                    "create",
                    "(L"
                            + CALLABLE_HANDLES_META
                            + ";L"
                            + NAMESPACE
                            + ";[Ljava/lang/Object;)L"
                            + COMPILED_FUNCTION
                            + ";");
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private record ElidedPrivateDefs(
            Set<Integer> functionIds, Set<String> defNames, Set<HirExpr> topDefs) {
        static final ElidedPrivateDefs EMPTY = new ElidedPrivateDefs(Set.of(), Set.of(), Set.of());
    }

    private static ElidedPrivateDefs computeElidedPrivateDefs(
            HirModule module, String className, Set<Integer> captureFreeFunctions) {
        if (className == null
                || !className.startsWith("babble/")
                || captureFreeFunctions.isEmpty()) {
            return ElidedPrivateDefs.EMPTY;
        }
        for (HirFunction fn : module.functions().values()) {
            if (fn.namespaceScope()) {
                return ElidedPrivateDefs.EMPTY;
            }
        }
        List<HirExpr> flatTop = new ArrayList<>();
        List<HirVar> ignoredVars = new ArrayList<>();
        RunChunkEmitter.flattenTopLevelStatements(
                module.topLevelStatements(), flatTop, ignoredVars);
        if (flatTop.size() <= 1) {
            return ElidedPrivateDefs.EMPTY;
        }

        boolean[] hasNamespaceBlock = {false};
        Map<Integer, Integer> fnRefCounts = new HashMap<>();
        Set<String> usedNames = new HashSet<>();
        java.util.function.Consumer<HirExpr> scan =
                new java.util.function.Consumer<>() {
                    @Override
                    public void accept(HirExpr expr) {
                        if (expr == null || hasNamespaceBlock[0]) {
                            return;
                        }
                        switch (expr) {
                            case HirExpr.Block b -> {
                                if (b.opensNamespaceScope()) {
                                    hasNamespaceBlock[0] = true;
                                    return;
                                }
                            }
                            case HirExpr.Try t -> {
                                if (t.tryOpensNamespaceScope() || t.finallyOpensNamespaceScope()) {
                                    hasNamespaceBlock[0] = true;
                                    return;
                                }
                                for (HirExpr.HirCatch cc : t.catches()) {
                                    if (cc.opensNamespaceScope()) {
                                        hasNamespaceBlock[0] = true;
                                        return;
                                    }
                                }
                            }
                            case HirExpr.FunctionRef fr ->
                                    fnRefCounts.merge(fr.functionId(), 1, Integer::sum);
                            case HirExpr.NameRead nr -> usedNames.add(nr.name());
                            case HirExpr.NameAssign na -> usedNames.add(na.name());
                            case HirExpr.Call call
                                    when call.target() instanceof HirCallTarget.DirectBabble dc -> {
                                boolean pureStaticCallee =
                                        HirCaptureFreeAnalysis.isPureDefinedStaticCallee(
                                                        call.receiver())
                                                && (dc.externalTarget() != null
                                                        ? dc.externalTarget().captureFreeStatic()
                                                        : captureFreeFunctions.contains(
                                                                dc.targetFunctionId()));
                                if (!pureStaticCallee) {
                                    accept(call.receiver());
                                }
                                for (HirExpr arg : call.argExprs()) {
                                    accept(arg);
                                }
                                return;
                            }
                            case HirExpr.Call call
                                    when call.target()
                                            instanceof HirCallTarget.DirectStaticMethod sc -> {
                                boolean pureStaticCallee =
                                        HirCaptureFreeAnalysis.isPureDefinedStaticCallee(
                                                        call.receiver())
                                                && (sc.externalTarget() != null
                                                        ? sc.externalTarget().captureFreeStatic()
                                                        : captureFreeFunctions.contains(
                                                                sc.targetFunctionId()));
                                if (!pureStaticCallee) {
                                    accept(call.receiver());
                                }
                                for (HirExpr arg : call.argExprs()) {
                                    accept(arg);
                                }
                                return;
                            }
                            default -> {}
                        }
                        expr.forEachChild(child -> accept(child));
                    }
                };
        for (HirExpr s : module.topLevelStatements()) {
            scan.accept(s);
        }
        for (HirFunction fn : module.functions().values()) {
            for (HirParam p : fn.params()) {
                scan.accept(p.defaultValue());
            }
            for (HirExpr s : fn.body()) {
                scan.accept(s);
            }
        }
        for (HirClass cls : module.classes().values()) {
            for (HirParam p : cls.params()) {
                scan.accept(p.defaultValue());
            }
            for (HirExpr s : cls.body()) {
                scan.accept(s);
            }
            for (org.babblelang.ir.hir.HirConstructor ctor : cls.constructors()) {
                for (HirParam p : ctor.params()) {
                    scan.accept(p.defaultValue());
                }
                for (HirExpr s : ctor.preDelegateBody()) {
                    scan.accept(s);
                }
                for (org.babblelang.ir.hir.HirCallArg a : ctor.delegateArgs()) {
                    scan.accept(a.value());
                }
                for (HirExpr s : ctor.body()) {
                    scan.accept(s);
                }
            }
            if (cls.staticBlock() != null) {
                for (HirExpr s : cls.staticBlock().body()) {
                    scan.accept(s);
                }
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            for (HirExpr s : iface.body()) {
                scan.accept(s);
            }
            if (iface.staticBlock() != null) {
                for (HirExpr s : iface.staticBlock().body()) {
                    scan.accept(s);
                }
            }
        }
        if (hasNamespaceBlock[0]) {
            return ElidedPrivateDefs.EMPTY;
        }

        Set<String> exported = Set.of(module.exports());
        Map<String, Integer> topDefCounts = new HashMap<>();
        for (HirExpr stmt : flatTop) {
            if (stmt instanceof HirExpr.Def d
                    && d.var() == null
                    && d.target().kind() == LoweringTargets.DefKind.LEXICAL) {
                topDefCounts.merge(d.name(), 1, Integer::sum);
            }
        }
        Set<Integer> fnIds = new HashSet<>();
        Set<String> defNames = new HashSet<>();
        Set<HirExpr> topDefs = Collections.newSetFromMap(new IdentityHashMap<>());
        // Never elide the final top-level statement, since run() returns its evaluated value.
        for (int i = 0; i < flatTop.size() - 1; i++) {
            HirExpr stmt = flatTop.get(i);
            if (stmt instanceof HirExpr.Def d
                    && d.var() == null
                    && d.target().kind() == LoweringTargets.DefKind.LEXICAL
                    && d.meta().checkedType() == null
                    && d.meta().wideningRank() < 0
                    && !exported.contains(d.name())
                    && topDefCounts.getOrDefault(d.name(), 0) == 1
                    && !usedNames.contains(d.name())
                    && d.value() instanceof HirExpr.FunctionRef fr
                    && captureFreeFunctions.contains(fr.functionId())
                    && fnRefCounts.getOrDefault(fr.functionId(), 0) == 1) {
                fnIds.add(fr.functionId());
                defNames.add(d.name());
                topDefs.add(d);
            }
        }
        if (fnIds.isEmpty()) {
            return ElidedPrivateDefs.EMPTY;
        }
        return new ElidedPrivateDefs(Set.copyOf(fnIds), Set.copyOf(defNames), topDefs);
    }

    /**
     * The checked type descriptor of each parameter of {@code fn} ("" for none, and for the rest
     * parameter, whose descriptor is the whole sequence's), or null when none is checked: what a
     * Java functional interface built from the function as an {@code any} checks its arguments
     * against ({@code CompiledFunction.paramChecks}).
     */
    static String[] paramChecks(HirFunction fn) {
        String[] checks = new String[fn.params().size()];
        boolean any = false;
        for (int i = 0; i < checks.length; i++) {
            String checked = i == fn.effectiveRestIndex() ? null : fn.params().get(i).checkedType();
            checks[i] = checked != null ? checked : "";
            any |= checked != null;
        }
        return any ? checks : null;
    }

    private void emitClassExpr(HirExpr.ClassExpr expr) {
        JvmCodeWriter mv = ctx.mv;
        HirClass cls = module.clazz(expr.classId());
        ClassGen gen = classGens.get(cls.id());
        if (cls.isEnum() && gen != null) {
            emitEnumClassExpr(expr, cls, gen);
            return;
        }
        boolean multiCtor = cls.constructors().size() > 1;
        if (multiCtor) {
            classValueMultiCtorArguments(cls);
        } else {
            classValueArguments(cls);
        }
        emitTypeRefs(cls.implementedTypes());
        if (multiCtor) {
            if (gen != null && !gen.usesDirectCtorInit() && !gen.hasHeaderInitFields()) {
                emitInstanceFactory(gen);
            } else {
                mv.aconst_null();
            }
            mv.invokestatic(
                    CLASSES,
                    "newClass",
                    "(L"
                            + CLASS_SHAPE
                            + ";L"
                            + NAMESPACE
                            + ";[Ljava/lang/Object;[L"
                            + CLASS_BODY
                            + ";[Ljava/lang/Object;L"
                            + INSTANCE_FACTORY
                            + ";)L"
                            + BABBLE_CLASS
                            + ";");
            storeCompiledClassStatic(gen);
            emitStaticBlock(cls.staticBlock());
            finishCompiledClassRegistration(gen);
        } else {
            if (gen != null) {
                if (gen.usesDirectCtorInit()
                        || gen.hasHeaderInitFields()
                        || cls.isFastConstructor(0)) {
                    mv.aconst_null();
                } else {
                    emitInstanceFactory(gen);
                }
            } else {
                emitInterpretedInstanceFactory();
            }
            mv.invokestatic(
                    CLASSES,
                    "newClass",
                    "(L"
                            + CLASS_SHAPE
                            + ";L"
                            + NAMESPACE
                            + ";[Ljava/lang/Object;L"
                            + CLASS_BODY
                            + ";[Ljava/lang/Object;L"
                            + INSTANCE_FACTORY
                            + ";)L"
                            + BABBLE_CLASS
                            + ";");
            storeCompiledClassStatic(gen);
            emitStaticBlock(cls.staticBlock());
            finishCompiledClassRegistration(gen);
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void storeCompiledClassStatic(ClassGen gen) {
        if (gen == null) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        mv.dup();
        if (gen.singletonBabbleClass) {
            mv.getstatic(gen.name, "$babble$class$static", "L" + BABBLE_CLASS + ";");
            mv.invokestatic(
                    CLASSES,
                    "chooseSingleton",
                    "(L" + BABBLE_CLASS + ";L" + BABBLE_CLASS + ";)L" + BABBLE_CLASS + ";");
        }
        mv.putstatic(gen.name, "$babble$class$static", "L" + BABBLE_CLASS + ";");
    }

    private void finishCompiledClassRegistration(ClassGen gen) {
        if (gen == null) {
            return;
        }
        if (!gen.singletonBabbleClass) {
            registerCompiledClassInRuntime(gen);
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        mv.getstatic(gen.name, "$babble$class$static", "L" + BABBLE_CLASS + ";");
        mv.ldc(JvmClassHierarchy.classDescOf(gen.name));
        mv.invokestatic(
                CLASSES,
                "publishSingleton",
                "(L"
                        + BABBLE_CLASS
                        + ";L"
                        + BABBLE_CLASS
                        + ";Ljava/lang/Class;)L"
                        + BABBLE_CLASS
                        + ";");
    }

    void registerCompiledClassInRuntime(ClassGen gen) {
        if (gen == null) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        mv.dup();
        mv.ldc(JvmClassHierarchy.classDescOf(gen.name));
        mv.swap();
        mv.invokestatic(
                SCRIPT_RUNTIME,
                "registerCompiledClass",
                "(Ljava/lang/Class;L" + BABBLE_CLASS + ";)V");
    }

    private void emitEnumClassExpr(HirExpr.ClassExpr expr, HirClass cls, ClassGen gen) {
        if (gen.perEvalEnum) {
            EnumClassGen.emitPerEvalClassExpr(this, expr, cls, gen);
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        String enumJvm = gen.name;
        org.babblelang.ir.hir.HirEnumInfo info = cls.enumInfo();
        JvmLabel alreadyInit = new JvmLabel();
        mv.getstatic(enumJvm, "$babble$enum$ready", "L" + BABBLE_CLASS + ";");
        mv.dup();
        mv.ifnonnull(alreadyInit);
        mv.pop();

        // 1. Create BabbleClass for this enum (singleton per declaration site).
        constantPool.emitClassShape(mv, cls.shape());
        loadCurrentNamespace();
        mv.getstatic(ARGUMENTS, "NONE", "[Ljava/lang/Object;");
        mv.getstatic(RUNTIME + "EnumRuntime", "CANNOT_INSTANTIATE", "L" + CLASS_BODY + ";");
        emitTypeRefs(cls.implementedTypes());
        mv.aconst_null();
        mv.invokestatic(
                CLASSES,
                "newClass",
                "(L"
                        + CLASS_SHAPE
                        + ";L"
                        + NAMESPACE
                        + ";[Ljava/lang/Object;L"
                        + CLASS_BODY
                        + ";[Ljava/lang/Object;L"
                        + INSTANCE_FACTORY
                        + ";)L"
                        + BABBLE_CLASS
                        + ";");

        // 2. Bind $babble$class/$babble$rt on all constants and register static members.
        mv.dup();
        mv.invokestatic(enumJvm, "$bindRuntime", "(L" + BABBLE_CLASS + ";)V");

        // 3. Evaluate runtime constant initializers (when not all compile-time scalar literals).
        EnumClassGen.emitSharedValueInits(this, expr, info, enumJvm);

        // 4. Bind $babble$class$static so enum constant methods work inside static (...), run
        // optional static block, then mark $babble$enum$ready only after static (...) completes.
        mv.dup();
        mv.putstatic(enumJvm, "$babble$class$static", "L" + BABBLE_CLASS + ";");
        emitStaticBlock(cls.staticBlock());
        mv.dup();
        mv.putstatic(enumJvm, "$babble$enum$ready", "L" + BABBLE_CLASS + ";");
        mv.labelBinding(alreadyInit);
        registerCompiledClassInRuntime(gen);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private HirEnumInfo localEnumInfo(String typeId) {
        for (HirClass c : module.classes().values()) {
            if (typeId != null && typeId.equals(c.typeId()) && c.enumInfo() != null) {
                return c.enumInfo();
            }
        }
        return null;
    }

    String resolveEnumJvmName(String typeId) {
        if (typeId == null) {
            return null;
        }
        String jvm = allClassJvmNames.get(typeId);
        if (jvm != null) {
            return jvm;
        }
        for (HirClass c : module.classes().values()) {
            if (typeId.equals(c.typeId())) {
                return c.jvmName();
            }
        }
        return null;
    }

    private static boolean isPureEnumTypeReceiver(HirExpr recv) {
        return recv == null
                || (recv instanceof HirExpr.NameRead nr && nr.definitelyDefined())
                || recv instanceof HirExpr.VarRead
                || (recv instanceof HirExpr.FieldGet fg
                        && fg.target() instanceof HirFieldTarget.ModuleExport);
    }

    private void emitEnumConstRef(HirExpr.EnumConstRef e) {
        JvmCodeWriter mv = ctx.mv;
        if (e.receiver() != null && !isPureEnumTypeReceiver(e.receiver())) {
            emitExpr(e.receiver());
            popOn(mv, ctx.stackKind);
        }
        String enumJvm =
                e.externalEnumJvmName() != null
                        ? e.externalEnumJvmName()
                        : (e.classId() >= 0 && classGens.containsKey(e.classId())
                                ? classGens.get(e.classId()).name
                                : resolveEnumJvmName(e.typeId()));
        mv.getstatic(enumJvm, e.constantName(), "L" + enumJvm + ";");
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitEnumOp(HirExpr.Intrinsic in, HirIntrinsic.EnumOp e) {
        JvmCodeWriter mv = ctx.mv;
        HirExpr receiver = in.receiver();
        HirExpr arg = e.arg(in.args());
        String enumJvm = resolveEnumJvmName(e.typeId());
        switch (e.op()) {
            case NAME -> {
                emitBoxed(receiver);
                mv.checkcast("java/lang/Enum");
                mv.invokevirtual("java/lang/Enum", "name", "()Ljava/lang/String;");
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case ORDINAL -> {
                emitBoxed(receiver);
                mv.checkcast("java/lang/Enum");
                mv.invokevirtual("java/lang/Enum", "ordinal", "()I");
                ctx.stackKind = PrimitiveKind.INT;
            }
            case VALUE -> {
                emitBoxed(receiver);
                mv.checkcast(enumJvm);
                // An enum of another module may have per-evaluation values: read through $value().
                HirEnumInfo local = localEnumInfo(e.typeId());
                EnumClassGen.emitReadValue(
                        mv,
                        enumJvm,
                        jvmDescriptor(e.valueKind()),
                        local == null || local.perEvalValues());
                ctx.stackKind = e.valueKind();
            }
            case VALUES -> {
                if (receiver != null && !isPureEnumTypeReceiver(receiver)) {
                    emitExpr(receiver);
                    popOn(mv, ctx.stackKind);
                }
                mv.invokestatic(enumJvm, "m$values", "()Ljava/util/List;");
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VALUE_OF -> {
                if (receiver != null && !isPureEnumTypeReceiver(receiver)) {
                    emitExpr(receiver);
                    popOn(mv, ctx.stackKind);
                }
                emitBoxed(arg);
                mv.checkcast("java/lang/String");
                mv.invokestatic(enumJvm, "m$valueOf", "(Ljava/lang/String;)L" + enumJvm + ";");
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FROM_VALUE -> {
                if (receiver != null && !isPureEnumTypeReceiver(receiver)) {
                    emitExpr(receiver);
                    popOn(mv, ctx.stackKind);
                }
                emitAs(arg, e.valueKind());
                mv.invokestatic(
                        enumJvm,
                        "m$fromValue",
                        "(" + jvmDescriptor(e.valueKind()) + ")L" + enumJvm + ";");
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COMPARE_TO -> {
                emitBoxed(receiver);
                mv.checkcast("java/lang/Enum");
                emitBoxed(arg);
                mv.checkcast("java/lang/Enum");
                mv.invokevirtual("java/lang/Enum", "compareTo", "(Ljava/lang/Enum;)I");
                ctx.stackKind = PrimitiveKind.INT;
            }
        }
    }

    private void classValueArguments(HirClass cls) {
        JvmCodeWriter mv = ctx.mv;
        ClassShape shape = cls.shape();
        String[] methods = entries.scheduleClassConstructors(cls);

        constantPool.emitClassShape(mv, shape);
        loadCurrentNamespace();
        frameVars.capturedCells(cls.capturedVars());
        emitConstructorClassBody(mv, cls, 0, methods[0]);
    }

    private void classValueMultiCtorArguments(HirClass cls) {
        JvmCodeWriter mv = ctx.mv;
        ClassShape shape = cls.shape();
        String[] methods = entries.scheduleClassConstructors(cls);

        constantPool.emitClassShape(mv, shape);
        loadCurrentNamespace();
        frameVars.capturedCells(cls.capturedVars());
        ConstantPool.pushInt(mv, methods.length);
        mv.anewarray(CLASS_BODY);
        for (int k = 0; k < methods.length; k++) {
            mv.dup();
            ConstantPool.pushInt(mv, k);
            emitConstructorClassBody(mv, cls, k, methods[k]);
            mv.aastore();
        }
    }

    private void emitConstructorClassBody(
            JvmCodeWriter mv, HirClass cls, int ctorIndex, String clsMethod) {
        ClassGen gen = classGens.get(cls.id());
        if (clsMethod == null && gen != null) {
            List<HirParam> params =
                    ctorIndex < cls.constructors().size()
                            ? cls.constructors().get(ctorIndex).params()
                            : cls.params();
            int kwStart =
                    ctorIndex < cls.constructors().size()
                            ? cls.constructors().get(ctorIndex).keywordOnlyStart()
                            : cls.shape().keywordOnlyStart();
            int restIdx =
                    ctorIndex < cls.constructors().size()
                            ? cls.constructors().get(ctorIndex).restIndex()
                            : -1;
            int required = 0;
            for (int i = 0; i < params.size(); i++) {
                if (i != restIdx && params.get(i).defaultValue() == null) {
                    required++;
                }
            }
            constantPool.emitConstructorBody(
                    mv,
                    cls.shape().name(),
                    params,
                    required,
                    kwStart,
                    restIdx,
                    gen.fastConstructorHandle(ctorIndex),
                    gen.singletonBabbleClass);
        } else {
            constantPool.emitClassBody(
                    mv, staticHandle(className, clsMethod, CLASS_BODY_DESCRIPTOR));
        }
    }

    private void emitInstanceFactory(ClassGen gen) {
        emitInstanceFactoryFor(gen.name, gen.singletonBabbleClass);
    }

    private void emitInterpretedInstanceFactory() {
        emitInstanceFactoryFor(RUNTIME + "InterpretedInstance", false);
    }

    private void emitInstanceFactoryFor(String instanceJvmName, boolean singletonBabbleClass) {
        String initDesc = singletonBabbleClass ? "()V" : "(L" + BABBLE_CLASS + ";)V";
        constantPool.emitInstanceFactory(ctx.mv, constructorHandle(instanceJvmName, initDesc));
    }

    private void emitInterfaceExpr(HirExpr.InterfaceExpr expr) {
        JvmCodeWriter mv = ctx.mv;
        HirInterface iface = module.iface(expr.interfaceId());
        constantPool.emitClassShape(mv, iface.shape());
        emitTypeRefs(iface.extendedTypes());
        mv.invokestatic(
                CLASSES,
                "newInterface",
                "(L" + CLASS_SHAPE + ";[Ljava/lang/Object;)L" + BABBLE_INTERFACE + ";");
        mv.dup();
        int ifaceLocal = ctx.newLocal();
        mv.astore(ifaceLocal);
        loadCurrentNamespace();
        mv.aload(ifaceLocal);
        mv.invokestatic(
                CLASSES,
                "interfaceScope",
                "(L" + NAMESPACE + ";L" + BABBLE_INTERFACE + ";)L" + NAMESPACE + ";");
        int namespace = ctx.newLocal();
        mv.astore(namespace);
        withNamespace(namespace, () -> statements(iface.body()));
        popOn(mv, ctx.stackKind);
        emitStaticBlock(iface.staticBlock());
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitStaticBlock(HirStaticBlock block) {
        if (block == null) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        mv.dup();
        int type = ctx.newLocal();
        mv.astore(type);
        int outerTarget = ctx.staticTarget;
        ctx.staticTarget = type;
        if (block.namespaceScope()) {
            loadCurrentNamespace();
            mv.aload(type);
            mv.invokestatic(
                    CLASSES,
                    "staticScope",
                    "(L" + NAMESPACE + ";L" + RUNTIME + "BabbleType;)L" + NAMESPACE + ";");
            int namespace = ctx.newLocal();
            mv.astore(namespace);
            withNamespace(namespace, () -> statements(block.body()));
        } else {
            inFrameScope(() -> {
                for (HirVar variable : declareVariables(block.declaredVars())) {
                    if (variable.kind() == VariableKind.THIS && variable.used()) {
                        mv.aload(type);
                        initVariable(variable, PrimitiveKind.NONE);
                    }
                }
                statements(block.body());
            });
        }
        ctx.staticTarget = outerTarget;
        popOn(mv, ctx.stackKind);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitTypeRefs(List<HirTypeRef> types) {
        JvmCodeWriter mv = ctx.mv;
        ConstantPool.pushInt(mv, types.size());
        mv.anewarray(OBJECT);
        for (int i = 0; i < types.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            emitTypeRef(types.get(i));
            mv.aastore();
        }
    }

    void emitTypeRef(HirTypeRef typeRef) {
        JvmCodeWriter mv = ctx.mv;
        List<String> ids = typeRef.path();
        ctx.line(typeRef.line());
        if (typeRef.rootVar() == null && ids.size() == 1) {
            if ("Closer".equals(ids.get(0))
                    || "MemoryBuffer".equals(ids.get(0))
                    || "Allocator".equals(ids.get(0))) {
                ConstantPool.pushString(mv, ids.get(0));
                ConstantPool.pushString(mv, sourceName);
                mv.invokestatic(
                        CLASSES,
                        "preludeAtomType",
                        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;");
                ctx.stackKind = PrimitiveKind.NONE;
                return;
            }
            if (org.babblelang.analysis.model.OpenCollectionSpec.byKeyword(ids.get(0)) != null) {
                ConstantPool.pushString(mv, ids.get(0));
                ConstantPool.pushString(mv, sourceName);
                mv.invokestatic(
                        CLASSES,
                        "openCollectionType",
                        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;");
                ctx.stackKind = PrimitiveKind.NONE;
                return;
            }
        }
        loadVarOrName(typeRef.rootVar(), ids.get(0), typeRef.line());
        convertStack(ctx.stackKind, PrimitiveKind.NONE);
        StringBuilder text = new StringBuilder(ids.get(0));
        for (int i = 1; i < ids.size(); i++) {
            mv.ldc(ids.get(i));
            ConstantPool.pushString(mv, text.toString());
            mv.invokestatic(
                    RUNTIME + "Members",
                    "select",
                    "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;");
            text.append('.').append(ids.get(i));
        }
        ConstantPool.pushString(mv, typeRef.text());
        mv.invokestatic(
                CLASSES, "type", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        ctx.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- Java interop helpers

    /**
     * Emits a branchless non-null receiver check ({@code Members.requireScope} or {@code
     * Members.requireAssignable}), eliding the check when {@code recvExpr} is trivially non-null
     * ({@code this} in a compiled class, fresh allocation, or a local already checked in the
     * current basic block).
     */
    void emitRequireNonNullOnStack(
            HirExpr recvExpr, String recvText, int lineAt, String nullErrorFactory) {
        if (isTriviallyNonNull(recvExpr)) {
            return;
        }
        Integer trackableVarId = trackableLocalVarId(recvExpr);
        if (trackableVarId != null && ctx.checkedNonNullVars.contains(trackableVarId)) {
            return;
        }
        String helper =
                "notAssignable".equals(nullErrorFactory) ? "requireAssignable" : "requireScope";
        ctx.line(lineAt);
        ConstantPool.pushString(ctx.mv, recvText);
        ctx.mv.invokestatic(
                RUNTIME + "Receivers",
                helper,
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        if (trackableVarId != null) {
            ctx.checkedNonNullVars.add(trackableVarId);
        }
    }

    private boolean isTriviallyNonNull(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr.meta().nonNull()) {
            return true;
        }
        if (expr instanceof HirExpr.Annotation a && a.op() instanceof AnnotationOp.Narrow) {
            return isTriviallyNonNull(a.operand());
        }
        if (expr instanceof HirExpr.ThisRef) {
            return ctx.methodClass != null || ctx.constructorClass != null;
        }
        if (expr instanceof HirExpr.Const c) {
            return c.value() != null;
        }
        if (expr instanceof HirExpr.Intrinsic in) {
            return in.op() instanceof HirIntrinsic.ArrayCreate
                    || in.op() instanceof HirIntrinsic.Range;
        }
        return expr instanceof HirExpr.DirectNew
                || expr instanceof HirExpr.RecordReuse
                || expr instanceof HirExpr.FunctionRef
                || expr instanceof HirExpr.ClassExpr
                || expr instanceof HirExpr.InterfaceExpr;
    }

    private Integer trackableLocalVarId(HirExpr expr) {
        while (expr instanceof HirExpr.Annotation a && a.op() instanceof AnnotationOp.Narrow) {
            expr = a.operand();
        }
        if (expr instanceof HirExpr.VarRead vr) {
            HirVar v = vr.var();
            if (v != null
                    && !v.cell()
                    && !v.isCaptured()
                    && v.ownerMethodId() == ctx.methodOwnerId
                    && ctx.slots.containsKey(v.id())) {
                return v.id();
            }
        }
        return null;
    }

    void emitCheckedJavaReceiver(
            HirExpr recvExpr,
            String recvText,
            int lineAt,
            boolean unwrap,
            String internalTargetClass,
            String nullErrorFactory,
            Class<?> unwrapTargetClass) {
        JvmCodeWriter mv = ctx.mv;
        emitBoxed(recvExpr);
        if (unwrap) {
            if (unwrapTargetClass != null && unwrapTargetClass.isInterface()) {
                mv.ldc(classDesc(unwrapTargetClass));
                ctx.line(lineAt);
                mv.invokestatic(
                        RUNTIME + "Faces",
                        "toJava",
                        "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
            } else {
                mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
            }
        }
        HirExpr nullCheckExpr =
                (unwrap && unwrapTargetClass != null && unwrapTargetClass.isInterface())
                        ? null
                        : recvExpr;
        emitRequireNonNullOnStack(nullCheckExpr, recvText, lineAt, nullErrorFactory);
        if (!OBJECT.equals(internalTargetClass)) {
            ensureRefInternalName(internalTargetClass);
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitJavaArgOnStack(HirExpr argExpr, Class<?> paramType, int lineAt) {
        JvmCodeWriter mv = ctx.mv;
        PrimitiveKind pk = javaPrimitiveKind(paramType);
        if (pk != PrimitiveKind.NONE) {
            emitAs(argExpr, pk);
            return;
        }
        PrimitiveKind argKind = argExpr.meta().kind();
        emitBoxed(argExpr);
        if (!argKind.isPrimitive()) {
            mv.ldc(classDesc(paramType));
            ctx.line(lineAt);
            mv.invokestatic(
                    RUNTIME + "Faces",
                    "toJava",
                    "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
        }
        if (paramType != Object.class) {
            mv.checkcast(internalName(paramType));
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    int emitJavaArgToLocal(HirExpr argExpr, Class<?> paramType, int lineAt) {
        JvmCodeWriter mv = ctx.mv;
        emitJavaArgOnStack(argExpr, paramType, lineAt);
        PrimitiveKind pk = javaPrimitiveKind(paramType);
        if (pk == PrimitiveKind.INT
                || pk == PrimitiveKind.BOOL
                || pk == PrimitiveKind.BYTE
                || pk == PrimitiveKind.SHORT
                || pk == PrimitiveKind.CHAR) {
            int slot = ctx.newLocal(pk);
            mv.istore(slot);
            return slot;
        }
        if (pk == PrimitiveKind.DOUBLE) {
            int slot = ctx.newLocal(PrimitiveKind.DOUBLE);
            mv.dstore(slot);
            return slot;
        }
        if (pk == PrimitiveKind.LONG) {
            int slot = ctx.newLocal(PrimitiveKind.LONG);
            mv.lstore(slot);
            return slot;
        }
        if (pk == PrimitiveKind.FLOAT) {
            int slot = ctx.newLocal(PrimitiveKind.FLOAT);
            mv.fstore(slot);
            return slot;
        }
        int slot = ctx.newLocal();
        mv.astore(slot);
        return slot;
    }

    void loadJavaLocal(Class<?> paramType, int slot) {
        JvmCodeWriter mv = ctx.mv;
        if (paramType == int.class
                || paramType == boolean.class
                || paramType == byte.class
                || paramType == short.class
                || paramType == char.class) {
            mv.iload(slot);
        } else if (paramType == double.class) {
            mv.dload(slot);
        } else if (paramType == long.class) {
            mv.lload(slot);
        } else if (paramType == float.class) {
            mv.fload(slot);
        } else {
            mv.aload(slot);
        }
    }

    void emitJavaValueToBabbleStack(Class<?> type) {
        JvmCodeWriter mv = ctx.mv;
        if (type == void.class) {
            mv.aconst_null();
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        PrimitiveKind pk = javaPrimitiveKind(type);
        if (pk != PrimitiveKind.NONE) {
            ctx.stackKind = pk;
            return;
        }
        if (type == Object.class || type.isInterface()) {
            mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }
}
