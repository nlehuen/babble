package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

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
import org.babblelang.ir.hir.HirCaptureFreeAnalysis;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirStaticBlock;
import org.babblelang.ir.hir.HirTypeRef;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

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
    final ClassWriter classWriter;
    final JvmDebugEmitter debugEmitter;
    final JvmLocalVarEmitter localVars;
    final Map<ClassWriter, String> writerClassNames = new java.util.IdentityHashMap<>();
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
    final Set<Integer> captureFreeFunctions;
    final Set<Integer> elidedPrivateFunctions;
    final Set<String> elidedPrivateDefNames;
    final Set<HirExpr> elidedPrivateTopDefs;

    record InlineDefaultTarget(InterfaceGen ifaceGen, String jvmMethodName, String descriptor) {}

    final Map<Integer, InlineDefaultTarget> inlineInterfaceDefaults = new LinkedHashMap<>();

    private final Map<Integer, InterfaceGen> interfaceGens = new LinkedHashMap<>();
    private final Map<String, InterfaceGen> interfaceGensByTypeId = new LinkedHashMap<>();
    private final Map<Integer, ClassGen> classGens = new LinkedHashMap<>();
    private final Map<String, ClassWriter> writersByJvmName = new LinkedHashMap<>();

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
        this.constantPool = new ConstantPool(className, sourceName);
        this.allInterfaceJvmNames = module.allInterfaceJvmNames();
        this.allClassJvmNames = module.allClassJvmNames();
        this.classWriter =
                new ScriptClassWriter(
                        runtimeLoader, className, generatedClassParents, generatedInterfaceParents);
        this.writerClassNames.put(classWriter, className);
        this.writersByJvmName.put(className, classWriter);
        this.debugEmitter = new JvmDebugEmitter(module, sourceFile, debug);
        this.localVars = new JvmLocalVarEmitter(debug);
        this.nominalTypes = new JvmNominalTypes(this.allClassJvmNames, this.allInterfaceJvmNames);
        this.entries = new MethodEntryEmitter(this);
        this.frameVars = new FrameVarEmitter(this);
        this.bridges = new BridgeHelpers(this);
        this.assigns = new AssignAndMemberEmitter(this);
        this.controlOps = new ControlAndOpEmitter(this);
        this.matchEmitter = new MatchEmitter(this);
        this.calls = new CallEmitter(this);
        this.parallelEmitter = new ParallelEmitter(this);
        this.runChunkEmitter = new RunChunkEmitter(this);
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
        if (known != null
                && ((ScriptClassWriter) classWriter).isJvmAssignable(targetInternal, known)) {
            return;
        }
        ctx.mv.visitTypeInsn(CHECKCAST, targetInternal);
    }

    ClassGen classGen(int classId) {
        return classGens.get(classId);
    }

    InterfaceGen interfaceGenByTypeId(String typeId) {
        return interfaceGensByTypeId.get(typeId);
    }

    String currentOwnerJvmName() {
        return ctx.currentWriter != null
                ? writerClassNames.getOrDefault(ctx.currentWriter, className)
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

    ClassWriter functionOwnerWriter(HirFunction fn) {
        String owner = fn.lambdaOwnerJvmName();
        if (owner != null) {
            ClassWriter w = writersByJvmName.get(owner);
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

    void registerLocalInnerClassIfNeeded(ClassWriter writer, String internalName, int access) {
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
                ("object".equals(raw)
                                || "class".equals(raw)
                                || "record".equals(raw)
                                || "interface".equals(raw))
                        ? null
                        : raw;
        writer.visitOuterClass(className, null, null);
        writer.visitInnerClass(internalName, null, innerSimple, access);
        localInnerClasses.add(new LocalInnerEntry(internalName, innerSimple, access));
    }

    /**
     * Generates the script class, JVM interfaces, and compiled Babble classes from {@link #module}.
     */
    Map<String, byte[]> generate() {
        prepareTypes();
        classWriter.visit(V21, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, className, null, OBJECT, null);
        classWriter.visitSource(sourceFile, debugEmitter.smap());
        for (InterfaceGen iface : interfaceGens.values()) {
            classWriter.visitNestMember(iface.name);
        }
        for (ClassGen gen : classGens.values()) {
            classWriter.visitNestMember(gen.name);
        }
        for (LocalInnerEntry inner : localInnerClasses) {
            classWriter.visitInnerClass(
                    inner.internalName(), null, inner.innerSimple(), inner.access());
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

        classWriter.visitEnd();
        Map<String, byte[]> classes = new LinkedHashMap<>();
        classes.put(className, classWriter.toByteArray());
        for (InterfaceGen iface : interfaceGens.values()) {
            iface.writer.visitEnd();
            classes.put(iface.name, iface.writer.toByteArray());
        }
        for (ClassGen gen : classGens.values()) {
            gen.writer.visitEnd();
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
        org.babblelang.opt.HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanRecordReuse(child, out);
                    return child;
                });
    }

    // ---------------------------------------------------------------- run / chunking

    private void generateRun() {
        runChunkEmitter.generateRun();
    }

    // ---------------------------------------------------------------- method lifecycle

    void beginMethod(
            ClassWriter writer,
            int ownerId,
            int access,
            String name,
            String descriptor,
            int firstFreeLocal,
            int ns,
            List<HirVar> captured) {
        MethodVisitor mv = writer.visitMethod(access, name, descriptor, null, null);
        mv.visitCode();
        ctx.reset(mv, ownerId, firstFreeLocal, ns, captured);
        ctx.currentWriter = writer;
        ctx.currentMethodName = name;
        String ownerClass = writerClassNames.getOrDefault(writer, className);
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
            ctx.mv.visitVarInsn(ALOAD, ctx.nsLocal);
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

    void emitCompiledMethodConstant(MethodVisitor mv, HirFunction fn, ClassGen gen) {
        ensureFunctionScheduled(fn);
        String targetDesc =
                fn.hasSpec() ? nominalTypes.methodSpecDescriptor(fn) : METHOD_DESCRIPTOR;
        constantPool.emitCompiledMethod(mv, fn, gen.name, targetDesc);
    }

    void emitMethodOverloadSetConstant(
            MethodVisitor mv, HirExpr.MakeOverloadSet mos, ClassGen gen) {
        List<HirExpr> ops = mos.operands();
        ConstantDynamic[] condies = new ConstantDynamic[ops.size()];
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
            ctx.mv.visitInsn(ACONST_NULL);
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
            case HirExpr.ThisFieldInit a -> {
                debugEmitter.emitExprLocation(a, ctx);
                assigns.emitThisFieldInit(a, false);
            }
            case HirExpr.ThisFieldAssign a -> {
                debugEmitter.emitExprLocation(a, ctx);
                assigns.emitThisFieldAssign(a, false);
            }
            case HirExpr.JavaFieldAssign a -> {
                debugEmitter.emitExprLocation(a, ctx);
                assigns.emitJavaFieldAssignExpr(a, false);
            }
            case HirExpr.ArrayOp op
                    when op.kind() == org.babblelang.analysis.model.LoweringTargets.ArrayOpKind.SET
                            && op.meta().checkedType() == null
                            && op.meta().wideningRank() < 0 -> {
                debugEmitter.emitExprLocation(op, ctx);
                assigns.emitArrayOp(op, false);
            }
            case HirExpr.While w -> controlOps.loops.emitWhile(w, false);
            case HirExpr.For f -> controlOps.loops.emitFor(f, false);
            case HirExpr.Block b -> controlOps.emitBlock(b, false);
            case HirExpr.If i -> controlOps.emitIf(i, false);
            case HirExpr.Return r -> controlOps.tryCatch.emitReturn(r, false);
            case HirExpr.Throw th -> controlOps.tryCatch.emitThrow(th, false);
            case HirExpr.Break b -> controlOps.loops.emitBreak(b, false);
            case HirExpr.Continue c -> controlOps.loops.emitContinue(c, false);
            case HirExpr.Move m -> emitStmt(m.operand());
            case HirExpr.Freeze f -> emitStmt(f.operand());
            case HirExpr.Literally l -> emitStmt(l.body());
            case HirExpr.Narrow n -> emitStmt(n.operand());
            case HirExpr.Convert cv
                    when !cv.isChecked()
                            && cv.targetKind() == PrimitiveKind.NONE
                            && cv.meta().checkedType() == null ->
                    emitStmt(cv.operand());
            case HirExpr.ProvenConvert pv when pv.meta().checkedType() == null ->
                    emitStmt(pv.operand());
            case HirExpr.Widen w
                    when w.operand().meta().kind().isPrimitive()
                            && w.meta().checkedType() == null ->
                    emitStmt(w.operand());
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
                || expr instanceof HirExpr.Move
                || expr instanceof HirExpr.Freeze
                || expr instanceof HirExpr.Literally
                || expr instanceof HirExpr.Narrow
                || (expr instanceof HirExpr.Convert cv && !cv.isChecked())
                || expr instanceof HirExpr.ProvenConvert
                || expr instanceof HirExpr.Widen
                || expr instanceof HirExpr.TypeApply)) {
            ctx.activeLineOverride = debugEmitter.emitExprLocation(expr, ctx);
        } else if (expr.meta().inlineSite() == null) {
            ctx.activeLineOverride = 0;
        }
        try {
            emitExprSwitch(expr);
        } finally {
            ctx.activeLineOverride = prevOverride;
        }
    }

    private void emitExprSwitch(HirExpr expr) {
        switch (expr) {
            case HirExpr.Const c -> emitConst(c);
            case HirExpr.IntParseFallback f -> emitIntParseFallback(f);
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
            case HirExpr.ThisFieldInit a -> assigns.emitThisFieldInit(a);
            case HirExpr.ThisFieldAssign a -> assigns.emitThisFieldAssign(a);
            case HirExpr.JavaFieldAssign a -> assigns.emitJavaFieldAssignExpr(a);
            case HirExpr.DynamicFieldAssign a -> assigns.emitDynamicFieldAssign(a);
            case HirExpr.ThisFieldGet g -> assigns.emitThisFieldGet(g);
            case HirExpr.JavaFieldGet g -> assigns.emitJavaFieldGet(g);
            case HirExpr.ArrayCreate c -> assigns.emitArrayCreate(c);
            case HirExpr.ArrayOp op -> assigns.emitArrayOp(op);
            case HirExpr.ModuleExportGet g -> assigns.emitModuleExportGet(g);
            case HirExpr.DynamicSelect s -> assigns.emitDynamicSelect(s);
            case HirExpr.Unary u -> controlOps.emitUnary(u);
            case HirExpr.Binary b -> controlOps.emitBinary(b);
            case HirExpr.Range r -> controlOps.emitRange(r);
            case HirExpr.Logic l -> controlOps.emitLogic(l);
            case HirExpr.Is i -> controlOps.emitIs(i);
            case HirExpr.As a -> controlOps.emitAsExpr(a);
            case HirExpr.NonNull n -> controlOps.emitNonNull(n);
            case HirExpr.SpreadAdapt s -> calls.emitSpreadAdapt(s);
            case HirExpr.JavaSamAdapt j -> controlOps.emitJavaSamAdapt(j);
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
            case HirExpr.CoreCollectionCall c -> calls.emitCoreCollectionCall(c);
            case HirExpr.SuperCall c -> calls.emitSuperCall(c);
            case HirExpr.SelfRecurseCall c -> calls.emitSelfRecurseCall(c);
            case HirExpr.SelfTailCall c -> calls.emitSelfTailCall(c);
            case HirExpr.DirectBabbleCall c -> calls.emitDirectBabbleCall(c);
            case HirExpr.DirectStaticMethodCall c -> calls.emitDirectStaticMethodCall(c);
            case HirExpr.DirectThisMethodCall c -> calls.emitDirectThisMethodCall(c);
            case HirExpr.InterfaceCall c -> calls.emitInterfaceCall(c);
            case HirExpr.JavaConstructorCall c -> calls.emitJavaConstructorCall(c);
            case HirExpr.JavaMethodCall c -> calls.emitJavaMethodCall(c);
            case HirExpr.CoreMethodCall c -> calls.emitCoreMethodCall(c);
            case HirExpr.SafeCall c -> calls.emitSafeCall(c);
            case HirExpr.DynamicCall c -> calls.emitDynamicCall(c);
            case HirExpr.MakeOverloadSet m -> calls.emitMakeOverloadSet(m);
            case HirExpr.OverloadSelect s -> calls.emitOverloadSelect(s);
            case HirExpr.OverloadDispatch d -> calls.emitOverloadDispatch(d);
            case HirExpr.FunctionRef f -> emitFunctionRef(f);
            case HirExpr.ClassExpr c -> emitClassExpr(c);
            case HirExpr.InterfaceExpr i -> emitInterfaceExpr(i);
            case HirExpr.EnumConstRef e -> emitEnumConstRef(e);
            case HirExpr.EnumOp e -> emitEnumOp(e);
            case HirExpr.TypeApply t -> emitBoxed(t.inner());
            case HirExpr.DirectNew r -> calls.emitDirectNew(r);
            case HirExpr.RecordReuse r -> calls.emitRecordReuse(r);
            case HirExpr.Move m -> emitAndWiden(m.operand());
            case HirExpr.Freeze f -> emitAndWiden(f.operand());
            case HirExpr.Literally l -> emitAndWiden(l.body());
            case HirExpr.Narrow n -> emitAndWiden(n.operand());
            case HirExpr.Convert cv -> emitConvert(cv);
            case HirExpr.ProvenConvert pv -> emitProvenConvert(pv);
            case HirExpr.Widen w -> {
                emitAndWiden(w.operand());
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
        if (ctx.stackKind == PrimitiveKind.NONE && desired.isPrimitive()) {
            PrimitiveKind exprKind = expr.meta().kind();
            if (exprKind.isPrimitive() && expr.meta().wideningRank() < 0 && exprKind != desired) {
                unboxOn(ctx.mv, exprKind);
                ctx.stackKind = exprKind;
                convertStack(ctx.stackKind, desired);
                return;
            }
        }
        convertStack(ctx.stackKind, desired);
    }

    void emitBoxed(HirExpr expr) {
        emitAs(expr, PrimitiveKind.NONE);
    }

    private void emitProvenConvert(HirExpr.ProvenConvert pv) {
        PrimitiveKind from = pv.operand().meta().kind();
        PrimitiveKind to = pv.targetKind();
        emitAs(pv.operand(), from);
        emitRawPrimitiveConvert(ctx.mv, from, to);
        ctx.stackKind = to;
        if (pv.meta().checkedType() != null) {
            controlOps.checkType(pv.meta().checkedType());
        }
    }

    private void emitConvert(HirExpr.Convert cv) {
        if (!cv.isChecked()) {
            emitAs(cv.operand(), cv.targetKind());
            return;
        }
        PrimitiveKind from = cv.operand().meta().kind();
        PrimitiveKind to = cv.targetKind();
        emitAs(cv.operand(), from);
        ConstantPool.pushString(ctx.mv, cv.checkedArgText());
        ctx.line(cv.meta().line());
        String methodName = "check" + convSuffix(from) + "To" + convSuffix(to);
        String methodDesc = "(" + jvmDescriptor(from) + "Ljava/lang/String;)" + jvmDescriptor(to);
        ctx.mv.visitMethodInsn(
                INVOKESTATIC,
                "org/babblelang/runtime/jvm/natives/ConvertFunction",
                methodName,
                methodDesc,
                false);
        ctx.stackKind = to;
        if (cv.meta().checkedType() != null) {
            controlOps.checkType(cv.meta().checkedType());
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
            MethodVisitor mv, PrimitiveKind from, PrimitiveKind to) {
        if (from == to) {
            return;
        }
        if (from == PrimitiveKind.FLOAT) {
            mv.visitInsn(F2D);
            return;
        }
        if (from == PrimitiveKind.LONG) {
            if (to == PrimitiveKind.FLOAT) {
                mv.visitInsn(L2F);
                return;
            }
            if (to == PrimitiveKind.DOUBLE) {
                mv.visitInsn(L2D);
                return;
            }
            mv.visitInsn(L2I);
        }
        switch (to) {
            case BYTE -> mv.visitInsn(I2B);
            case SHORT -> {
                if (from != PrimitiveKind.BYTE) {
                    mv.visitInsn(I2S);
                }
            }
            case CHAR -> mv.visitInsn(I2C);
            case LONG -> mv.visitInsn(I2L);
            case FLOAT -> mv.visitInsn(I2F);
            case DOUBLE -> mv.visitInsn(I2D);
            default -> {}
        }
    }

    void convertStack(PrimitiveKind from, PrimitiveKind to) {
        if (from == to) {
            return;
        }
        MethodVisitor mv = ctx.mv;
        if (to == PrimitiveKind.NONE) {
            boxOn(mv, from);
        } else if (from == PrimitiveKind.NONE) {
            unboxOn(mv, to);
        } else if (!emitPrimitiveWidening(mv, from, to)) {
            boxOn(mv, from);
            unboxOn(mv, to);
        }
        ctx.stackKind = to;
    }

    void widenStackRank(int rank) {
        if (rank < 0) {
            return;
        }
        MethodVisitor mv = ctx.mv;
        PrimitiveKind target = targetKindForRank(rank);
        if (ctx.stackKind.isPrimitive() && target != PrimitiveKind.NONE) {
            convertStack(ctx.stackKind, target);
            return;
        }
        if (rank == 5) {
            if (emitPrimitiveWidening(mv, ctx.stackKind, PrimitiveKind.DOUBLE)) {
                ctx.stackKind = PrimitiveKind.DOUBLE;
            } else if (ctx.stackKind == PrimitiveKind.NONE) {
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        VALUES,
                        "toDouble",
                        "(Ljava/lang/Object;)Ljava/lang/Object;",
                        false);
            }
        } else {
            boxOn(mv, ctx.stackKind);
            ConstantPool.pushInt(mv, rank);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    VALUES,
                    "widenNumeric",
                    "(Ljava/lang/Object;I)Ljava/lang/Object;",
                    false);
            ctx.stackKind = PrimitiveKind.NONE;
        }
    }

    // ---------------------------------------------------------------- literals

    private void emitConst(HirExpr.Const c) {
        ctx.stackKind = JvmOpEmitter.pushConstant(ctx.mv, c.value());
    }

    private void emitIntParseFallback(HirExpr.IntParseFallback f) {
        ctx.line(f.meta().line());
        ctx.mv.visitLdcInsn(f.text());
        ctx.mv.visitMethodInsn(
                INVOKESTATIC, "java/lang/Integer", "parseInt", "(Ljava/lang/String;)I", false);
        ctx.stackKind = PrimitiveKind.INT;
    }

    private void emitCoreCollectionRef(HirExpr.CoreCollectionRef r) {
        ctx.line(r.meta().line());
        ctx.mv.visitLdcInsn(r.collectionKind());
        ctx.mv.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "CoreCollections",
                "constructor",
                "(Ljava/lang/String;)L" + RUNTIME + "Callable;",
                false);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitCoreExceptionRef(HirExpr.CoreExceptionRef r) {
        ctx.line(r.meta().line());
        ctx.mv.visitLdcInsn(Type.getType(org.babblelang.runtime.jvm.BabbleException.class));
        ctx.mv.visitMethodInsn(
                INVOKESTATIC,
                "org/babblelang/runtime/jvm/natives/java/JavaClass",
                "of",
                "(Ljava/lang/Class;)Lorg/babblelang/runtime/jvm/natives/java/JavaClass;",
                false);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- function / class / interface
    // values

    private void emitFunctionRef(HirExpr.FunctionRef ref) {
        MethodVisitor mv = ctx.mv;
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
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    COMPILED_FUNCTION,
                    "create",
                    "(L" + CALLABLE_HANDLES_META + ";)L" + COMPILED_FUNCTION + ";",
                    false);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        constantPool.emitFunctionMeta(mv, fn, ownerJvm, ownerIsIface, targetDesc, false);
        if (ctx.nsLocal < 0 && !ctx.lazyFrameNs) {
            mv.visitInsn(ACONST_NULL);
        } else {
            loadCurrentNamespace();
        }
        if (fn.capturedVars().isEmpty()) {
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    COMPILED_FUNCTION,
                    "create",
                    "(L"
                            + CALLABLE_HANDLES_META
                            + ";L"
                            + NAMESPACE
                            + ";)L"
                            + COMPILED_FUNCTION
                            + ";",
                    false);
        } else {
            frameVars.capturedCells(fn.capturedVars());
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    COMPILED_FUNCTION,
                    "create",
                    "(L"
                            + CALLABLE_HANDLES_META
                            + ";L"
                            + NAMESPACE
                            + ";[Ljava/lang/Object;)L"
                            + COMPILED_FUNCTION
                            + ";",
                    false);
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
                            case HirExpr.DirectBabbleCall dc -> {
                                boolean pureStaticCallee =
                                        HirCaptureFreeAnalysis.isPureDefinedStaticCallee(
                                                        dc.callee())
                                                && (dc.externalTarget() != null
                                                        ? (!dc.externalTarget().isStaticMethod()
                                                                && dc.externalTarget()
                                                                        .captureFreeStatic())
                                                        : captureFreeFunctions.contains(
                                                                dc.targetFunctionId()));
                                if (!pureStaticCallee) {
                                    accept(dc.callee());
                                }
                                for (HirExpr arg : dc.args()) {
                                    accept(arg);
                                }
                                return;
                            }
                            default -> {}
                        }
                        HirRewriter.rewriteChildren(
                                expr,
                                child -> {
                                    accept(child);
                                    return child;
                                });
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
        MethodVisitor mv = ctx.mv;
        HirClass cls = module.clazz(expr.classId());
        ClassGen gen = classGens.get(cls.id());
        if (cls.isEnum() && gen != null) {
            emitEnumClassExpr(expr, cls, gen);
            return;
        }
        boolean multiCtor = !cls.isObject() && cls.constructors().size() > 1;
        if (multiCtor) {
            classValueMultiCtorArguments(cls);
        } else {
            classValueArguments(cls);
        }
        emitTypeRefs(cls.implementedTypes());
        if (cls.isObject()) {
            if (gen != null) {
                emitInstanceFactory(gen);
            } else {
                emitInterpretedInstanceFactory();
            }
            ctx.line(expr.meta().line());
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    BABBLE_CLASS,
                    "object",
                    "(L"
                            + CLASS_SHAPE
                            + ";L"
                            + NAMESPACE
                            + ";[Ljava/lang/Object;L"
                            + CLASS_BODY
                            + ";[Ljava/lang/Object;L"
                            + INSTANCE_FACTORY
                            + ";)Ljava/lang/Object;",
                    false);
        } else if (multiCtor) {
            if (gen != null && !gen.usesDirectCtorInit() && !gen.hasHeaderInitFields()) {
                emitInstanceFactory(gen);
            } else {
                mv.visitInsn(ACONST_NULL);
            }
            mv.visitMethodInsn(
                    INVOKESTATIC,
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
                            + ";",
                    false);
            storeCompiledClassStatic(gen);
            emitStaticBlock(cls.staticBlock());
            finishCompiledClassRegistration(gen);
        } else {
            if (gen != null) {
                if (gen.usesDirectCtorInit()
                        || gen.hasHeaderInitFields()
                        || cls.isFastConstructor(0)) {
                    mv.visitInsn(ACONST_NULL);
                } else {
                    emitInstanceFactory(gen);
                }
            } else {
                emitInterpretedInstanceFactory();
            }
            mv.visitMethodInsn(
                    INVOKESTATIC,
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
                            + ";",
                    false);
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
        MethodVisitor mv = ctx.mv;
        mv.visitInsn(DUP);
        if (gen.singletonBabbleClass) {
            mv.visitFieldInsn(
                    GETSTATIC, gen.name, "$babble$class$static", "L" + BABBLE_CLASS + ";");
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    CLASSES,
                    "chooseSingleton",
                    "(L" + BABBLE_CLASS + ";L" + BABBLE_CLASS + ";)L" + BABBLE_CLASS + ";",
                    false);
        }
        mv.visitFieldInsn(PUTSTATIC, gen.name, "$babble$class$static", "L" + BABBLE_CLASS + ";");
    }

    private void finishCompiledClassRegistration(ClassGen gen) {
        if (gen == null) {
            return;
        }
        if (!gen.singletonBabbleClass) {
            registerCompiledClassInRuntime(gen);
            return;
        }
        MethodVisitor mv = ctx.mv;
        mv.visitFieldInsn(GETSTATIC, gen.name, "$babble$class$static", "L" + BABBLE_CLASS + ";");
        mv.visitLdcInsn(org.objectweb.asm.Type.getObjectType(gen.name));
        mv.visitMethodInsn(
                INVOKESTATIC,
                CLASSES,
                "publishSingleton",
                "(L"
                        + BABBLE_CLASS
                        + ";L"
                        + BABBLE_CLASS
                        + ";Ljava/lang/Class;)L"
                        + BABBLE_CLASS
                        + ";",
                false);
    }

    private void registerCompiledClassInRuntime(ClassGen gen) {
        if (gen == null) {
            return;
        }
        MethodVisitor mv = ctx.mv;
        mv.visitInsn(DUP);
        mv.visitLdcInsn(org.objectweb.asm.Type.getObjectType(gen.name));
        mv.visitInsn(SWAP);
        mv.visitMethodInsn(
                INVOKESTATIC,
                SCRIPT_RUNTIME,
                "registerCompiledClass",
                "(Ljava/lang/Class;L" + BABBLE_CLASS + ";)V",
                false);
    }

    private void emitEnumClassExpr(HirExpr.ClassExpr expr, HirClass cls, ClassGen gen) {
        MethodVisitor mv = ctx.mv;
        String enumJvm = gen.name;
        org.babblelang.ir.hir.HirEnumInfo info = cls.enumInfo();
        Label alreadyInit = new Label();
        mv.visitFieldInsn(GETSTATIC, enumJvm, "$babble$enum$ready", "L" + BABBLE_CLASS + ";");
        mv.visitInsn(DUP);
        mv.visitJumpInsn(IFNONNULL, alreadyInit);
        mv.visitInsn(POP);

        // 1. Create BabbleClass for this enum (singleton per declaration site).
        constantPool.emitClassShape(mv, cls.shape());
        loadCurrentNamespace();
        mv.visitFieldInsn(GETSTATIC, ARGUMENTS, "NONE", "[Ljava/lang/Object;");
        mv.visitFieldInsn(
                GETSTATIC, RUNTIME + "EnumRuntime", "CANNOT_INSTANTIATE", "L" + CLASS_BODY + ";");
        emitTypeRefs(cls.implementedTypes());
        mv.visitInsn(ACONST_NULL);
        mv.visitMethodInsn(
                INVOKESTATIC,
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
                        + ";",
                false);

        // 2. Bind $babble$class/$babble$rt on all constants and register static members.
        mv.visitInsn(DUP);
        mv.visitMethodInsn(
                INVOKESTATIC, enumJvm, "$bindRuntime", "(L" + BABBLE_CLASS + ";)V", false);

        // 3. Evaluate runtime constant initializers (when not all compile-time scalar literals).
        if (info != null && info.hasValue() && !EnumClassGen.allConstInit(info)) {
            PrimitiveKind valKind = info.valueKind();
            String valDesc = jvmDescriptor(valKind);
            String selfDesc = "L" + enumJvm + ";";
            List<org.babblelang.ir.hir.HirEnumInfo.HirEnumConstant> consts = info.constants();
            for (org.babblelang.ir.hir.HirEnumInfo.HirEnumConstant c : consts) {
                if (c.initExpr() != null) {
                    mv.visitFieldInsn(GETSTATIC, enumJvm, c.name(), selfDesc);
                    emitAs(c.initExpr(), valKind);
                    mv.visitFieldInsn(PUTFIELD, enumJvm, "f$value", valDesc);
                }
            }
            if (info.needsRuntimeDuplicateCheck()) {
                ConstantPool.pushInt(mv, consts.size());
                mv.visitTypeInsn(ANEWARRAY, "java/lang/Object");
                for (int i = 0; i < consts.size(); i++) {
                    mv.visitInsn(DUP);
                    ConstantPool.pushInt(mv, i);
                    mv.visitFieldInsn(GETSTATIC, enumJvm, consts.get(i).name(), selfDesc);
                    mv.visitFieldInsn(GETFIELD, enumJvm, "f$value", valDesc);
                    if (valKind.isPrimitive()) {
                        boxOn(mv, valKind);
                    }
                    mv.visitInsn(AASTORE);
                }
                ctx.line(expr.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "EnumRuntime",
                        "checkUniqueValues",
                        "([Ljava/lang/Object;)V",
                        false);
            }
        }

        // 4. Bind $babble$class$static so enum constant methods work inside static (...), run
        // optional static block, then mark $babble$enum$ready only after static (...) completes.
        mv.visitInsn(DUP);
        mv.visitFieldInsn(PUTSTATIC, enumJvm, "$babble$class$static", "L" + BABBLE_CLASS + ";");
        emitStaticBlock(cls.staticBlock());
        mv.visitInsn(DUP);
        mv.visitFieldInsn(PUTSTATIC, enumJvm, "$babble$enum$ready", "L" + BABBLE_CLASS + ";");
        mv.visitLabel(alreadyInit);
        registerCompiledClassInRuntime(gen);
        ctx.stackKind = PrimitiveKind.NONE;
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
                || recv instanceof HirExpr.ModuleExportGet;
    }

    private void emitEnumConstRef(HirExpr.EnumConstRef e) {
        MethodVisitor mv = ctx.mv;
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
        mv.visitFieldInsn(GETSTATIC, enumJvm, e.constantName(), "L" + enumJvm + ";");
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitEnumOp(HirExpr.EnumOp e) {
        MethodVisitor mv = ctx.mv;
        String enumJvm = resolveEnumJvmName(e.typeId());
        switch (e.op()) {
            case NAME -> {
                emitBoxed(e.receiver());
                mv.visitTypeInsn(CHECKCAST, "java/lang/Enum");
                mv.visitMethodInsn(
                        INVOKEVIRTUAL, "java/lang/Enum", "name", "()Ljava/lang/String;", false);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case ORDINAL -> {
                emitBoxed(e.receiver());
                mv.visitTypeInsn(CHECKCAST, "java/lang/Enum");
                mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Enum", "ordinal", "()I", false);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case VALUE -> {
                emitBoxed(e.receiver());
                mv.visitTypeInsn(CHECKCAST, enumJvm);
                mv.visitFieldInsn(GETFIELD, enumJvm, "f$value", jvmDescriptor(e.valueKind()));
                ctx.stackKind = e.valueKind();
            }
            case VALUES -> {
                if (e.receiver() != null && !isPureEnumTypeReceiver(e.receiver())) {
                    emitExpr(e.receiver());
                    popOn(mv, ctx.stackKind);
                }
                mv.visitMethodInsn(INVOKESTATIC, enumJvm, "m$values", "()Ljava/util/List;", false);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VALUE_OF -> {
                if (e.receiver() != null && !isPureEnumTypeReceiver(e.receiver())) {
                    emitExpr(e.receiver());
                    popOn(mv, ctx.stackKind);
                }
                emitBoxed(e.arg());
                mv.visitTypeInsn(CHECKCAST, "java/lang/String");
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        enumJvm,
                        "m$valueOf",
                        "(Ljava/lang/String;)L" + enumJvm + ";",
                        false);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FROM_VALUE -> {
                if (e.receiver() != null && !isPureEnumTypeReceiver(e.receiver())) {
                    emitExpr(e.receiver());
                    popOn(mv, ctx.stackKind);
                }
                emitAs(e.arg(), e.valueKind());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        enumJvm,
                        "m$fromValue",
                        "(" + jvmDescriptor(e.valueKind()) + ")L" + enumJvm + ";",
                        false);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COMPARE_TO -> {
                emitBoxed(e.receiver());
                mv.visitTypeInsn(CHECKCAST, "java/lang/Enum");
                emitBoxed(e.arg());
                mv.visitTypeInsn(CHECKCAST, "java/lang/Enum");
                mv.visitMethodInsn(
                        INVOKEVIRTUAL, "java/lang/Enum", "compareTo", "(Ljava/lang/Enum;)I", false);
                ctx.stackKind = PrimitiveKind.INT;
            }
        }
    }

    private void classValueArguments(HirClass cls) {
        MethodVisitor mv = ctx.mv;
        ClassShape shape = cls.shape();
        String[] methods = entries.scheduleClassConstructors(cls);

        constantPool.emitClassShape(mv, shape);
        loadCurrentNamespace();
        frameVars.capturedCells(cls.capturedVars());
        emitConstructorClassBody(mv, cls, 0, methods[0]);
    }

    private void classValueMultiCtorArguments(HirClass cls) {
        MethodVisitor mv = ctx.mv;
        ClassShape shape = cls.shape();
        String[] methods = entries.scheduleClassConstructors(cls);

        constantPool.emitClassShape(mv, shape);
        loadCurrentNamespace();
        frameVars.capturedCells(cls.capturedVars());
        ConstantPool.pushInt(mv, methods.length);
        mv.visitTypeInsn(ANEWARRAY, CLASS_BODY);
        for (int k = 0; k < methods.length; k++) {
            mv.visitInsn(DUP);
            ConstantPool.pushInt(mv, k);
            emitConstructorClassBody(mv, cls, k, methods[k]);
            mv.visitInsn(AASTORE);
        }
    }

    private void emitConstructorClassBody(
            MethodVisitor mv, HirClass cls, int ctorIndex, String clsMethod) {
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
                    mv,
                    new Handle(H_INVOKESTATIC, className, clsMethod, CLASS_BODY_DESCRIPTOR, false));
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
        constantPool.emitInstanceFactory(
                ctx.mv, new Handle(H_NEWINVOKESPECIAL, instanceJvmName, "<init>", initDesc, false));
    }

    private void emitInterfaceExpr(HirExpr.InterfaceExpr expr) {
        MethodVisitor mv = ctx.mv;
        HirInterface iface = module.iface(expr.interfaceId());
        constantPool.emitClassShape(mv, iface.shape());
        emitTypeRefs(iface.extendedTypes());
        mv.visitMethodInsn(
                INVOKESTATIC,
                CLASSES,
                "newInterface",
                "(L" + CLASS_SHAPE + ";[Ljava/lang/Object;)L" + BABBLE_INTERFACE + ";",
                false);
        mv.visitInsn(DUP);
        int ifaceLocal = ctx.newLocal();
        mv.visitVarInsn(ASTORE, ifaceLocal);
        loadCurrentNamespace();
        mv.visitVarInsn(ALOAD, ifaceLocal);
        mv.visitMethodInsn(
                INVOKESTATIC,
                CLASSES,
                "interfaceScope",
                "(L" + NAMESPACE + ";L" + BABBLE_INTERFACE + ";)L" + NAMESPACE + ";",
                false);
        int namespace = ctx.newLocal();
        mv.visitVarInsn(ASTORE, namespace);
        withNamespace(namespace, () -> statements(iface.body()));
        popOn(mv, ctx.stackKind);
        emitStaticBlock(iface.staticBlock());
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitStaticBlock(HirStaticBlock block) {
        if (block == null) {
            return;
        }
        MethodVisitor mv = ctx.mv;
        mv.visitInsn(DUP);
        int type = ctx.newLocal();
        mv.visitVarInsn(ASTORE, type);
        int outerTarget = ctx.staticTarget;
        ctx.staticTarget = type;
        if (block.namespaceScope()) {
            loadCurrentNamespace();
            mv.visitVarInsn(ALOAD, type);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    CLASSES,
                    "staticScope",
                    "(L" + NAMESPACE + ";L" + RUNTIME + "BabbleType;)L" + NAMESPACE + ";",
                    false);
            int namespace = ctx.newLocal();
            mv.visitVarInsn(ASTORE, namespace);
            withNamespace(namespace, () -> statements(block.body()));
        } else {
            inFrameScope(() -> {
                for (HirVar variable : declareVariables(block.declaredVars())) {
                    if (variable.kind() == VariableKind.THIS && variable.used()) {
                        mv.visitVarInsn(ALOAD, type);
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

    private void emitTypeRefs(List<HirTypeRef> types) {
        MethodVisitor mv = ctx.mv;
        ConstantPool.pushInt(mv, types.size());
        mv.visitTypeInsn(ANEWARRAY, OBJECT);
        for (int i = 0; i < types.size(); i++) {
            mv.visitInsn(DUP);
            ConstantPool.pushInt(mv, i);
            emitTypeRef(types.get(i));
            mv.visitInsn(AASTORE);
        }
    }

    void emitTypeRef(HirTypeRef typeRef) {
        MethodVisitor mv = ctx.mv;
        List<String> ids = typeRef.path();
        ctx.line(typeRef.line());
        if (typeRef.rootVar() == null
                && ids.size() == 1
                && ("Closer".equals(ids.get(0))
                        || "MemoryBuffer".equals(ids.get(0))
                        || "Allocator".equals(ids.get(0)))) {
            ConstantPool.pushString(mv, ids.get(0));
            ConstantPool.pushString(mv, sourceName);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    CLASSES,
                    "preludeAtomType",
                    "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;",
                    false);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        loadVarOrName(typeRef.rootVar(), ids.get(0), typeRef.line());
        convertStack(ctx.stackKind, PrimitiveKind.NONE);
        StringBuilder text = new StringBuilder(ids.get(0));
        for (int i = 1; i < ids.size(); i++) {
            mv.visitLdcInsn(ids.get(i));
            ConstantPool.pushString(mv, text.toString());
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    RUNTIME + "Members",
                    "select",
                    "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;",
                    false);
            text.append('.').append(ids.get(i));
        }
        ConstantPool.pushString(mv, typeRef.text());
        mv.visitMethodInsn(
                INVOKESTATIC,
                CLASSES,
                "type",
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                false);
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
        ctx.mv.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Receivers",
                helper,
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                false);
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
        if (expr instanceof HirExpr.Narrow n) {
            return isTriviallyNonNull(n.operand());
        }
        if (expr instanceof HirExpr.ThisRef) {
            return ctx.methodClass != null || ctx.constructorClass != null;
        }
        if (expr instanceof HirExpr.Const c) {
            return c.value() != null;
        }
        return expr instanceof HirExpr.DirectNew
                || expr instanceof HirExpr.RecordReuse
                || expr instanceof HirExpr.ArrayCreate
                || expr instanceof HirExpr.Range
                || expr instanceof HirExpr.FunctionRef
                || expr instanceof HirExpr.ClassExpr
                || expr instanceof HirExpr.InterfaceExpr;
    }

    private Integer trackableLocalVarId(HirExpr expr) {
        while (expr instanceof HirExpr.Narrow n) {
            expr = n.operand();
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
        MethodVisitor mv = ctx.mv;
        emitBoxed(recvExpr);
        if (unwrap) {
            if (unwrapTargetClass != null && unwrapTargetClass.isInterface()) {
                mv.visitLdcInsn(Type.getType(unwrapTargetClass));
                ctx.line(lineAt);
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "Faces",
                        "toJava",
                        "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;",
                        false);
            } else {
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        VALUES,
                        "unwrap",
                        "(Ljava/lang/Object;)Ljava/lang/Object;",
                        false);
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
        MethodVisitor mv = ctx.mv;
        PrimitiveKind pk = javaPrimitiveKind(paramType);
        if (pk != PrimitiveKind.NONE) {
            emitAs(argExpr, pk);
            return;
        }
        PrimitiveKind argKind = argExpr.meta().kind();
        emitBoxed(argExpr);
        if (!argKind.isPrimitive()) {
            mv.visitLdcInsn(Type.getType(paramType));
            ctx.line(lineAt);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    RUNTIME + "Faces",
                    "toJava",
                    "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;",
                    false);
        }
        if (paramType != Object.class) {
            mv.visitTypeInsn(CHECKCAST, Type.getInternalName(paramType));
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    int emitJavaArgToLocal(HirExpr argExpr, Class<?> paramType, int lineAt) {
        MethodVisitor mv = ctx.mv;
        emitJavaArgOnStack(argExpr, paramType, lineAt);
        PrimitiveKind pk = javaPrimitiveKind(paramType);
        if (pk == PrimitiveKind.INT
                || pk == PrimitiveKind.BOOL
                || pk == PrimitiveKind.BYTE
                || pk == PrimitiveKind.SHORT
                || pk == PrimitiveKind.CHAR) {
            int slot = ctx.newLocal(pk);
            mv.visitVarInsn(ISTORE, slot);
            return slot;
        }
        if (pk == PrimitiveKind.DOUBLE) {
            int slot = ctx.newLocal(PrimitiveKind.DOUBLE);
            mv.visitVarInsn(DSTORE, slot);
            return slot;
        }
        if (pk == PrimitiveKind.LONG) {
            int slot = ctx.newLocal(PrimitiveKind.LONG);
            mv.visitVarInsn(LSTORE, slot);
            return slot;
        }
        if (pk == PrimitiveKind.FLOAT) {
            int slot = ctx.newLocal(PrimitiveKind.FLOAT);
            mv.visitVarInsn(FSTORE, slot);
            return slot;
        }
        int slot = ctx.newLocal();
        mv.visitVarInsn(ASTORE, slot);
        return slot;
    }

    void loadJavaLocal(Class<?> paramType, int slot) {
        MethodVisitor mv = ctx.mv;
        if (paramType == int.class
                || paramType == boolean.class
                || paramType == byte.class
                || paramType == short.class
                || paramType == char.class) {
            mv.visitVarInsn(ILOAD, slot);
        } else if (paramType == double.class) {
            mv.visitVarInsn(DLOAD, slot);
        } else if (paramType == long.class) {
            mv.visitVarInsn(LLOAD, slot);
        } else if (paramType == float.class) {
            mv.visitVarInsn(FLOAD, slot);
        } else {
            mv.visitVarInsn(ALOAD, slot);
        }
    }

    void emitJavaValueToBabbleStack(Class<?> type) {
        MethodVisitor mv = ctx.mv;
        if (type == void.class) {
            mv.visitInsn(ACONST_NULL);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        PrimitiveKind pk = javaPrimitiveKind(type);
        if (pk != PrimitiveKind.NONE) {
            ctx.stackKind = pk;
            return;
        }
        if (type == Object.class || type.isInterface()) {
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    VALUES,
                    "fromJava",
                    "(Ljava/lang/Object;)Ljava/lang/Object;",
                    false);
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }
}
