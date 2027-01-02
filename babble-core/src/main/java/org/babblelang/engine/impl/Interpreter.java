package org.babblelang.engine.impl;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.BlockScopes;
import org.babblelang.analysis.CallMetadata;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.ast.IdentityKey;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.common.OpSite;
import org.babblelang.runtime.jvm.Arguments;
import org.babblelang.runtime.jvm.ArraySupport;
import org.babblelang.runtime.jvm.BabbleClass;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.BabbleInterface;
import org.babblelang.runtime.jvm.BabbleObjects;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Calls;
import org.babblelang.runtime.jvm.ClassBody;
import org.babblelang.runtime.jvm.Classes;
import org.babblelang.runtime.jvm.Faces;
import org.babblelang.runtime.jvm.InterpretedInstance;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.jvm.Operators;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Supers;
import org.babblelang.runtime.jvm.Truth;
import org.babblelang.runtime.jvm.Types;
import org.babblelang.runtime.jvm.Values;

public class Interpreter {
    static {
        org.babblelang.runtime.jvm.PlatformRuntime.setInterruptErrorFactory(
                org.babblelang.engine.ExecutionInterruptedError::new);
    }

    private record CachedCallSite(CallSite site, String[] names) {}

    private record BranchFailure(AstNode lastNode, InterpreterFrames.FailureSnapshot workerSnap) {}

    final ScriptRuntime runtime;
    final String sourceName;
    ScopeAnalysis scopes;
    private static final ThreadLocal<InterpreterState> CURRENT = new ThreadLocal<>();
    private final java.util.Map<String, BabbleClass> enumCache = new ConcurrentHashMap<>();

    // Static descriptions of the sites, built the first time each one runs (BIP015-D6).
    private final java.util.Map<IdentityKey<AstNode>, OpSite> opSites = new ConcurrentHashMap<>();
    private final java.util.Map<IdentityKey<AstNode>, CachedCallSite> callSites =
            new ConcurrentHashMap<>();

    /**
     * An interpreter on its own, outside of the engine, for tests of its own state: only the block
     * scope analysis runs when a file is evaluated (no type checking, so no lowering metadata), and
     * output goes to a default ScriptContext.
     */
    @org.babblelang.common.TestOnly
    public Interpreter(Namespace root) {
        this(new ScriptRuntime(root, new SimpleScriptContext().getWriter(), null), null, "<input>");
    }

    public Interpreter(ScriptRuntime runtime, ScopeAnalysis scopes, String sourceName) {
        this.runtime = runtime;
        this.scopes = scopes;
        this.sourceName = sourceName;
    }

    InterpreterState pushState(Namespace scope) {
        InterpreterState prev = CURRENT.get();
        if (prev != null && prev.owner == this) {
            return prev;
        }
        CURRENT.set(new InterpreterState(this, prev, scope));
        return prev;
    }

    void popState(InterpreterState prev) {
        if (prev != null && prev.owner == this) {
            return;
        }
        if (prev == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(prev);
        }
    }

    InterpreterState state() {
        return CURRENT.get();
    }

    Namespace namespace() {
        return CURRENT.get().namespace;
    }

    void setNamespace(Namespace scope) {
        CURRENT.get().namespace = scope;
    }

    void setLast(AstNode ctx) {
        CURRENT.get().last = ctx;
    }

    /** The line that the current thread is running. */
    static int currentLine() {
        return CURRENT.get().last.line();
    }

    public AstNode getLast() {
        for (InterpreterState s = CURRENT.get(); s != null; s = s.parent) {
            if (s.owner == this) {
                return s.last;
            }
        }
        return null;
    }

    ScopeAnalysis scopes() {
        return scopes;
    }

    /**
     * Evaluates an expression with the interpreter temporarily positioned in the given namespace,
     * restoring the current one afterwards. Used to run a function body in the namespace of its
     * call.
     */
    Object evaluateIn(Namespace scope, AstExpr expression) {
        InterpreterState prev = pushState(scope);
        InterpreterState st = CURRENT.get();
        Namespace before = st.namespace;
        st.namespace = scope;
        try {
            return eval(expression);
        } finally {
            st.namespace = before;
            popState(prev);
        }
    }

    /**
     * Evaluates a parameter default value in the namespace of the call. An error later in the
     * binding is about the call, so it is still reported at the call's line.
     */
    Object evaluateDefault(Namespace scope, AstExpr expression) {
        InterpreterState prev = pushState(scope);
        InterpreterState st = CURRENT.get();
        AstNode call = st.last;
        try {
            Object value = widen(expression, evaluateIn(scope, expression));
            st.last = call;
            return value;
        } finally {
            popState(prev);
        }
    }

    public Object evalFile(AstFile ctx) {
        InterpreterState prev = pushState(runtime.root());
        try {
            setLast(ctx);
            if (scopes == null) {
                scopes = BlockScopes.analyze(ctx);
            }
            namespace().declare(scopes.declared(ctx), scopes.declaredFinals(ctx));
            // The analysis rejects a return outside of a function body before anything runs.
            Object result = null;
            for (AstExpr statement : ctx.expressions()) {
                result = eval(statement);
            }
            return result;
        } finally {
            popState(prev);
        }
    }

    public Object eval(AstExpr expr) {
        Object value =
                switch (expr) {
                    case AstExpr.Def e -> evalDef(e);
                    case AstExpr.DefDestructure e -> {
                        setLast(e);
                        yield InterpreterDestructure.execute(this, e);
                    }
                    case AstExpr.Init _, AstExpr.Super _ ->
                            throw new IllegalStateException("unexpected direct eval: " + expr);
                    case AstExpr.Axiom e -> {
                        setLast(e);
                        yield null;
                    }
                    case AstExpr.TypeAlias e -> {
                        setLast(e);
                        yield null;
                    }
                    case AstExpr.Return e -> throw evalReturn(e);
                    case AstExpr.Break e -> throw evalBreak(e);
                    case AstExpr.Continue e -> {
                        setLast(e);
                        throw ContinueException.INSTANCE;
                    }
                    case AstExpr.Throw e -> {
                        setLast(e);
                        Object thrown = eval(e.value());
                        setLast(e);
                        throw org.babblelang.runtime.jvm.Throwables.sneakyThrow(
                                org.babblelang.runtime.jvm.Throwables.toThrowable(thrown));
                    }
                    case AstExpr.Assign e -> evalAssign(e);
                    case AstExpr.BoolOpExpr e -> evalBoolOp(e);
                    case AstExpr.If e -> evalIf(e);
                    case AstExpr.Match e -> evalMatch(e);
                    case AstExpr.While e -> evalWhile(e);
                    case AstExpr.For e -> evalFor(e);
                    case AstExpr.Forever e -> {
                        setLast(e);
                        yield eval(e.body());
                    }
                    case AstExpr.Literally e -> {
                        setLast(e);
                        org.babblelang.runtime.tensor.TensorBackend.enterForceCpu();
                        try {
                            yield eval(e.body());
                        } finally {
                            org.babblelang.runtime.tensor.TensorBackend.leaveForceCpu();
                        }
                    }
                    case AstExpr.Parallel e -> evalParallel(e);
                    case AstExpr.Try e -> evalTry(e);
                    case AstExpr.ClassDef e -> evalClassDef(e);
                    case AstExpr.InterfaceDef e -> evalInterfaceDef(e);
                    case AstExpr.EnumDef e -> evalEnumDef(e);
                    case AstExpr.Fn e -> {
                        setLast(e);
                        yield new Function(e, namespace(), this);
                    }
                    case AstExpr.Overload e -> evalOverload(e);
                    case AstExpr.This e -> {
                        setLast(e);
                        yield namespace().lookup("this");
                    }
                    case AstExpr.Ident e -> evalIdent(e);
                    case AstExpr.Select e -> evalSelect(e);
                    case AstExpr.NonNull e -> evalNonNull(e);
                    case AstExpr.CoreScalar e -> {
                        setLast(e);
                        yield namespace().lookup(e.kind().keyword());
                    }
                    case AstExpr.TypeApply e -> {
                        setLast(e);
                        yield InterpreterFlagSetOps.applyType(this, e, eval(e.target()));
                    }
                    case AstExpr.Call e -> evalCall(e);
                    case AstExpr.Block e -> evalBlock(e);
                    case AstExpr.Negate e -> evalNegate(e);
                    case AstExpr.BitNot e -> evalBitNot(e);
                    case AstExpr.Not e -> {
                        setLast(e);
                        yield !Truth.test(eval(e.operand()));
                    }
                    case AstExpr.As e -> evalAs(e);
                    case AstExpr.Binary e -> evalBinary(e);
                    case AstExpr.NullCoalesce e -> evalNullCoalesce(e);
                    case AstExpr.Range e -> evalRange(e);
                    case AstExpr.Is e -> evalIs(e);
                    case AstExpr.In e -> evalIn(e);
                    case AstExpr.NullLit e -> {
                        setLast(e);
                        yield null;
                    }
                    case AstExpr.BoolLit e -> {
                        setLast(e);
                        yield e.value();
                    }
                    case AstExpr.Recurse e -> {
                        setLast(e);
                        yield namespace().lookup("$recurse");
                    }
                    case AstExpr.IntLit e -> evalIntLit(e);
                    case AstExpr.LongLit e -> evalLongLit(e);
                    case AstExpr.Float16Lit e -> {
                        setLast(e);
                        yield org.babblelang.runtime.jvm.Float16.fromBits(e.bits());
                    }
                    case AstExpr.BFloat16Lit e -> {
                        setLast(e);
                        yield org.babblelang.runtime.jvm.BFloat16.fromBits(e.bits());
                    }
                    case AstExpr.FloatLit e -> {
                        setLast(e);
                        yield e.parsed();
                    }
                    case AstExpr.DoubleLit e -> evalDoubleLit(e);
                    case AstExpr.CharLit e -> {
                        setLast(e);
                        yield e.value();
                    }
                    case AstExpr.StringLit e -> {
                        setLast(e);
                        yield e.value();
                    }
                };
        LoweringTargets.OverloadSelection sel = scopes.calls().overloadSelection(expr);
        if (sel != null) {
            value =
                    sel.exactSet()
                            ? org.babblelang.runtime.jvm.OverloadSet.memberOf(value, sel.index())
                            : org.babblelang.runtime.jvm.OverloadSet.selectFrom(
                                    value, sel.signatureKey());
        }
        org.babblelang.analysis.model.Type.Tensor coerced = scopes.lowering().tensorCoercion(expr);
        if (coerced != null) {
            value = InterpreterNdSeqOps.coerceToTensor(coerced, value);
        }
        return value;
    }

    // ---------------------------------------------------------------- classes

    /**
     * A class expression evaluates to a new class value, then runs its static block, if any, with
     * {@code this} as the class value.
     */
    private Object evalClassDef(AstExpr.ClassDef ctx) {
        setLast(ctx);
        Object[] interfaces = types(ctx.implementsList());
        ClassShape shape = scopes.hierarchy().shape(ctx);
        InterpretedClassBody body = new InterpretedClassBody(this, ctx);
        BabbleClass babbleClass;
        int ctorCount = shape.constructorCount();
        if (ctorCount > 1) {
            ClassBody[] ctors = new ClassBody[ctorCount];
            for (int k = 0; k < ctorCount; k++) {
                final int idx = k;
                ctors[k] =
                        (bc, inst, args, names, site) ->
                                body.constructAt(
                                        bc,
                                        (InterpretedInstance) inst,
                                        idx,
                                        runtime,
                                        args,
                                        names,
                                        site,
                                        true);
            }
            babbleClass =
                    Classes.newClass(
                            shape,
                            namespace(),
                            Arguments.NONE,
                            ctors,
                            interfaces,
                            InterpretedInstance::new);
        } else {
            babbleClass =
                    Classes.newClass(
                            shape,
                            namespace(),
                            Arguments.NONE,
                            body,
                            interfaces,
                            InterpretedInstance::new);
        }
        if (ctx.staticBody() != null) {
            runIn(Classes.staticScope(namespace(), babbleClass), ctx.staticBody().expressions());
        }
        setLast(ctx);
        return babbleClass;
    }

    private Object evalEnumDef(AstExpr.EnumDef ctx) {
        setLast(ctx);
        BabbleClass result = EnumInterpreter.evaluateEnum(this, ctx, enumCache);
        setLast(ctx);
        return result;
    }

    private Object evalInterfaceDef(AstExpr.InterfaceDef ctx) {
        setLast(ctx);
        BabbleInterface babbleInterface =
                Classes.newInterface(scopes.hierarchy().shape(ctx), types(ctx.extendsList()));
        runIn(Classes.interfaceScope(namespace(), babbleInterface), ctx.body().expressions());
        if (ctx.staticBody() != null) {
            runIn(
                    Classes.staticScope(namespace(), babbleInterface),
                    ctx.staticBody().expressions());
        }
        setLast(ctx);
        return babbleInterface;
    }

    void runIn(Namespace scope, List<AstExpr> statements) {
        InterpreterState st = state();
        Namespace before = st.namespace;
        st.namespace = scope;
        try {
            evalStatements(statements);
        } finally {
            st.namespace = before;
        }
    }

    Object[] types(List<AstType> typeList) {
        if (typeList.isEmpty()) {
            return new Object[0];
        }
        java.util.List<Object> result = new java.util.ArrayList<>(typeList.size());
        for (AstType type : typeList) {
            List<String> ids = ScopeAnalysis.simpleType(type).path();
            if (ids.size() == 1
                    && ("Send".equals(ids.get(0)) || "Sync".equals(ids.get(0)))
                    && !namespace().isDeclared(ids.get(0))) {
                continue;
            }
            result.add(Classes.type(type(type), AstText.compact(type)));
        }
        return result.toArray();
    }

    /**
     * The value of a type the analysis resolved statically: a name, then members. It is evaluated
     * like the equivalent expression.
     */
    private static final java.util.Map<String, Class<?>> PRELUDE_JAVA_INTERFACES =
            java.util.Map.of(
                    "Iterable", java.lang.Iterable.class,
                    "Iterator", java.util.Iterator.class,
                    "Comparable", java.lang.Comparable.class,
                    "Comparator", java.util.Comparator.class,
                    "Appendable", java.lang.Appendable.class);

    private static final java.util.Set<String> PRELUDE_BABBLE_INTERFACES =
            java.util.Set.of("Closer", "MemoryBuffer", "Allocator");

    private Object type(AstType type) {
        List<String> ids = ScopeAnalysis.simpleType(type).path();
        if (ids.size() == 1 && !namespace().isDeclared(ids.get(0))) {
            String first = ids.get(0);
            Class<?> proto = PRELUDE_JAVA_INTERFACES.get(first);
            if (proto != null) {
                return org.babblelang.runtime.jvm.natives.java.JavaClass.of(proto);
            }
            if (PRELUDE_BABBLE_INTERFACES.contains(first)) {
                return Classes.preludeAtomType(runtime, first, sourceName);
            }
            if (org.babblelang.analysis.model.OpenCollectionSpec.byKeyword(first) != null) {
                return Classes.openCollectionType(runtime, first, sourceName);
            }
        }
        Object value = namespace().lookup(ids.get(0));
        StringBuilder text = new StringBuilder(ids.get(0));
        for (int i = 1; i < ids.size(); i++) {
            value = Members.select(value, ids.get(i), text.toString());
            text.append('.').append(ids.get(i));
        }
        return value;
    }

    private Object evalIn(AstExpr.In ctx) {
        Object value = eval(ctx.left());
        Object container = eval(ctx.right());
        setLast(ctx);
        return org.babblelang.runtime.jvm.MatchSupport.inContainer(value, container)
                != ctx.negated();
    }

    private Object evalIs(AstExpr.Is ctx) {
        setLast(ctx);
        Object value = eval(ctx.expr());
        String builtin = scopes.lowering().isBuiltin(ctx);
        if (builtin != null) {
            setLast(ctx);
            return Values.isBuiltin(value, builtin);
        }
        setLast(ctx);
        return InterpreterTensorOps.matchesDependentChecks(
                namespace(), value, scopes.lowering(), ctx);
    }

    private Object evalAs(AstExpr.As ctx) {
        setLast(ctx);
        Object value = eval(ctx.expr());
        setLast(ctx);
        LoweringTargets.JavaSamTarget sam = scopes.lowering().asSamTarget(ctx);
        if (sam != null) {
            value = Faces.toJavaSam(value, sam.samInterface(), sam.markers(), runtime);
        }
        return InterpreterTensorOps.checkDependentChecks(
                namespace(), value, scopes.lowering(), ctx);
    }

    Object widenBind(AstNode ctx, Object value) {
        return widen(ctx, value);
    }

    void defineLocal(String name, Object value) {
        namespace().initialize(name, value);
    }

    LoweringTargets.RecordDestructureTarget recordDestructureTarget(AstNode ctx) {
        return scopes.lowering().recordDestructureTarget(ctx);
    }

    private Object evalDef(AstExpr.Def ctx) {
        setLast(ctx);
        String id = ctx.name();
        LoweringTargets.DefTarget target = scopes.lowering().defTarget(ctx);
        if (target.kind() == LoweringTargets.DefKind.MEMBER && ctx.value() == null) {
            // Uninitialized field declaration (`def x: T` / `var y: T`): leave UNDEFINED for init.
            return null;
        }
        Object value = null;
        if (ctx.value() != null) {
            value = eval(ctx.value());
        }
        setLast(ctx);
        value = widen(ctx, value);
        return switch (target.kind()) {
            case LEXICAL -> "_".equals(id) ? value : namespace().initialize(id, value);
            case MEMBER -> Classes.initMember(namespace(), target.index(), value);
            case STATIC -> Classes.initStatic(namespace(), target.index(), value);
            case DEFAULT -> Classes.setDefault(namespace(), target.index(), value);
            case REQUIRED -> null;
        };
    }

    private static final class BreakException extends ControlFlowSignal {
        final Object value;

        BreakException(Object value) {
            this.value = value;
        }
    }

    private static final class ContinueException extends ControlFlowSignal {
        static final ContinueException INSTANCE = new ContinueException();

        private ContinueException() {}
    }

    private ReturnException evalReturn(AstExpr.Return ctx) {
        setLast(ctx);
        Object value = ctx.value() != null ? eval(ctx.value()) : null;
        setLast(ctx);
        value = widen(ctx, value);
        return new ReturnException(value);
    }

    private BreakException evalBreak(AstExpr.Break ctx) {
        setLast(ctx);
        Object value = ctx.value() != null ? widen(ctx.value(), eval(ctx.value())) : null;
        return new BreakException(value);
    }

    private Object evalParallel(AstExpr.Parallel ctx) {
        setLast(ctx);
        List<AstExpr> stmts = ctx.parallelBlock().expressions();
        int n = stmts.size();
        AstExpr.Def[] defs = new AstExpr.Def[n];
        AstExpr[] branchExprs = new AstExpr[n];
        for (int i = 0; i < n; i++) {
            AstExpr stmt = stmts.get(i);
            if (stmt instanceof AstExpr.Def def) {
                defs[i] = def;
                branchExprs[i] = def.value();
            } else {
                branchExprs[i] = stmt;
            }
        }
        Namespace outerNs = namespace();
        Thread callerThread = Thread.currentThread();
        java.util.Map<Throwable, BranchFailure> failures = new ConcurrentHashMap<>();
        @SuppressWarnings("unchecked")
        java.util.concurrent.Callable<Object>[] tasks = new java.util.concurrent.Callable[n];
        for (int i = 0; i < n; i++) {
            final AstExpr expr = branchExprs[i];
            final AstExpr.Def def = defs[i];
            tasks[i] =
                    () -> {
                        boolean onWorker = Thread.currentThread() != callerThread;
                        Namespace branchNs = outerNs.child(new String[0], new boolean[0]);
                        InterpreterState prev = pushState(branchNs);
                        InterpreterState st = CURRENT.get();
                        Namespace prevNs = st.namespace;
                        AstNode prevLast = st.last;
                        st.namespace = branchNs;
                        InterpreterFrames prevFrames = InterpreterFrames.enter(onWorker);
                        InterpreterFrames.push(this, "<parallel>");
                        boolean failed = false;
                        try {
                            return widen(def != null ? def : expr, eval(expr));
                        } catch (Throwable t) {
                            failed = true;
                            InterpreterFrames.recordFailure(t);
                            InterpreterFrames.FailureSnapshot workerSnap =
                                    onWorker ? InterpreterFrames.consumeFailure(t, this) : null;
                            failures.put(t, new BranchFailure(st.last, workerSnap));
                            throw t;
                        } finally {
                            InterpreterFrames.pop();
                            InterpreterFrames.leave(prevFrames);
                            st.namespace = prevNs;
                            if (!failed) {
                                st.last = prevLast;
                            }
                            popState(prev);
                        }
                    };
        }
        Object[] results;
        try {
            results = org.babblelang.runtime.jvm.ParallelSupport.forkJoinCallables(tasks);
        } catch (Throwable t) {
            BranchFailure bf = failures.get(t);
            if (bf != null) {
                if (bf.workerSnap() != null) {
                    InterpreterFrames.recordWorkerFailure(t, bf.workerSnap());
                }
                setLast(bf.lastNode());
            }
            throw t;
        }
        if (ctx.joinBlock() == null) {
            return null;
        }
        Namespace before = namespace();
        String[] joinDeclared = scopes.declared(ctx.joinBlock());
        setNamespace(outerNs.child(joinDeclared, scopes.declaredFinals(ctx.joinBlock())));
        for (int i = 0; i < n; i++) {
            if (defs[i] != null) {
                namespace().initialize(defs[i].name(), results[i]);
            }
        }
        try {
            return widen(ctx.joinBlock(), evalStatements(ctx.joinBlock().expressions()));
        } finally {
            setNamespace(before);
        }
    }

    private Object evalTry(AstExpr.Try ctx) {
        setLast(ctx);
        AstNode failingAt = null;
        Throwable primary = null;
        Object result = null;
        try {
            try {
                result = widen(ctx.tryBlock(), evalBlock(ctx.tryBlock()));
            } catch (ControlFlowSignal | org.babblelang.engine.ExecutionInterruptedError control) {
                throw control;
            } catch (Throwable t) {
                failingAt = getLast();
                boolean matched = false;
                for (AstExpr.CatchClause cc : ctx.catches()) {
                    LoweringTargets.CatchTarget target = scopes.lowering().catchTarget(cc);
                    boolean catchesJavaThrowable = target.catchesJavaThrowable();
                    if (org.babblelang.runtime.jvm.Throwables.matchesCatch(
                            t,
                            target.typeDescriptor(),
                            target.catchesNonErrorAny(),
                            catchesJavaThrowable)) {
                        failingAt = null;
                        Object bound =
                                catchesJavaThrowable
                                        ? Values.fromJava(t)
                                        : org.babblelang.runtime.jvm.Throwables.unwrapForCatch(t);
                        result = widen(cc.body(), runCatchBlock(cc, bound));
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    primary = t;
                    throw org.babblelang.runtime.jvm.Throwables.sneakyThrow(t);
                }
            }
        } catch (ControlFlowSignal | org.babblelang.engine.ExecutionInterruptedError control) {
            throw control;
        } catch (Throwable t) {
            if (primary == null) {
                failingAt = getLast();
                primary = t;
            }
            throw org.babblelang.runtime.jvm.Throwables.sneakyThrow(t);
        } finally {
            if (ctx.finallyBlock() != null) {
                if (primary != null) {
                    try {
                        evalBlock(ctx.finallyBlock());
                    } catch (Throwable secondary) {
                        org.babblelang.runtime.jvm.Throwables.addSuppressed(primary, secondary);
                    }
                    setLast(failingAt);
                } else {
                    evalBlock(ctx.finallyBlock());
                }
            }
        }
        return result;
    }

    private Object evalMatch(AstExpr.Match ctx) {
        setLast(ctx);
        Object scrutinee = eval(ctx.scrutinee());
        for (AstExpr.CaseClause cc : ctx.cases()) {
            setLast(cc);
            java.util.LinkedHashMap<String, Object> bindings = new java.util.LinkedHashMap<>();
            if (!matchPattern(scrutinee, cc.pattern(), bindings)) {
                continue;
            }
            Namespace before = namespace();
            if (!bindings.isEmpty()) {
                setNamespace(namespace().child(new String[0], new boolean[0]));
                for (java.util.Map.Entry<String, Object> entry : bindings.entrySet()) {
                    namespace().define(entry.getKey(), true).set(entry.getValue());
                }
            }
            try {
                if (cc.guard() != null && !Truth.test(eval(cc.guard()))) {
                    continue;
                }
                Object value = eval(cc.body());
                return widen(cc.body(), value);
            } finally {
                setNamespace(before);
            }
        }
        if (ctx.elseClause() != null) {
            AstExpr.ElseClause ec = ctx.elseClause();
            setLast(ec);
            Namespace before = namespace();
            if (ec.bindingName() != null && !"_".equals(ec.bindingName())) {
                setNamespace(namespace().child(new String[0], new boolean[0]));
                namespace().define(ec.bindingName(), true).set(scrutinee);
            }
            try {
                Object value = eval(ec.body());
                return widen(ec.body(), value);
            } finally {
                setNamespace(before);
            }
        }
        throw org.babblelang.runtime.jvm.MatchSupport.noMatchingCase(scrutinee);
    }

    private boolean matchPattern(
            Object value, AstPattern pat, java.util.LinkedHashMap<String, Object> bindings) {
        return switch (pat) {
            case AstPattern.Or or -> {
                for (AstPattern alt : or.alternatives()) {
                    if (matchPattern(value, alt, bindings)) {
                        yield true;
                    }
                }
                yield false;
            }
            case AstPattern.Value vp -> {
                if (vp.expr() instanceof AstExpr.Ident id && "_".equals(id.name())) {
                    yield true;
                }
                var rangeSrc = scopes.lowering().rangePatternSource(vp);
                if (rangeSrc != null) {
                    Object lo = eval(rangeSrc.lo());
                    Object hi = eval(rangeSrc.hi());
                    Object step = rangeSrc.step() != null ? eval(rangeSrc.step()) : null;
                    yield org.babblelang.runtime.jvm.MatchSupport.rangeMatch(
                            value, lo, hi, rangeSrc.inclusive(), step);
                }
                Object target = eval(vp.expr());
                yield Operators.structuralEqual(value, target);
            }
            case AstPattern.Relational rp -> {
                Object rhs = eval(rp.rhs());
                yield switch (rp.op()) {
                    case EQ -> Operators.structuralEqual(value, rhs);
                    case NEQ -> !Operators.structuralEqual(value, rhs);
                    case LT ->
                            org.babblelang.runtime.jvm.MatchSupport.relational(
                                    value, rhs, org.babblelang.runtime.jvm.MatchSupport.OP_LT);
                    case LTE ->
                            org.babblelang.runtime.jvm.MatchSupport.relational(
                                    value, rhs, org.babblelang.runtime.jvm.MatchSupport.OP_LTE);
                    case GT ->
                            org.babblelang.runtime.jvm.MatchSupport.relational(
                                    value, rhs, org.babblelang.runtime.jvm.MatchSupport.OP_GT);
                    case GTE ->
                            org.babblelang.runtime.jvm.MatchSupport.relational(
                                    value, rhs, org.babblelang.runtime.jvm.MatchSupport.OP_GTE);
                };
            }
            case AstPattern.Membership mp -> {
                Object container = eval(mp.container());
                yield org.babblelang.runtime.jvm.MatchSupport.inContainer(value, container);
            }
            case AstPattern.TypeOrDestructure tp -> {
                if (tp.args() != null) {
                    yield matchDestructure(value, tp, tp.args(), bindings);
                }
                LoweringTargets.PatternTypeTarget target = scopes.lowering().patternTypeTarget(tp);
                yield matchesPatternType(value, target);
            }
            case AstPattern.Binding bp -> {
                if (bp.args() != null) {
                    if (!matchDestructure(value, bp, bp.args(), bindings)) {
                        yield false;
                    }
                } else if (bp.type() != null) {
                    LoweringTargets.PatternTypeTarget target =
                            scopes.lowering().patternTypeTarget(bp);
                    if (!matchesPatternType(value, target)) {
                        yield false;
                    }
                }
                if (!"_".equals(bp.name())) {
                    bindings.put(bp.name(), value);
                }
                yield true;
            }
        };
    }

    private boolean matchDestructure(
            Object value,
            AstPattern owner,
            AstPattern.PatternArgs args,
            java.util.LinkedHashMap<String, Object> bindings) {
        LoweringTargets.RecordDestructureTarget rd =
                scopes.lowering().recordDestructureTarget(owner);
        if (rd != null) {
            if (!matchesPatternType(value, rd.typeTest())) {
                return false;
            }
            List<AstPattern.PatternArg> argList = args.args();
            if (!rd.isJavaRecord()) {
                for (int i = 0; i < argList.size(); i++) {
                    String fn = rd.fieldNames()[i];
                    // The checker lets a pattern skip a private field with _, but not read it.
                    Object fv = Members.selectOwn(value, fn);
                    if (!matchPattern(fv, argList.get(i).pattern(), bindings)) {
                        return false;
                    }
                }
                return true;
            }
            Object raw = Values.unwrap(value);
            for (int i = 0; i < argList.size(); i++) {
                Object fv;
                try {
                    fv = Values.fromJava(rd.javaAccessors()[i].invoke(raw));
                } catch (java.lang.reflect.InvocationTargetException ite) {
                    throw org.babblelang.runtime.jvm.Throwables.sneakyThrow(ite.getCause());
                } catch (IllegalAccessException iae) {
                    // Record accessors are public methods of the public records patterns name.
                    throw new IllegalStateException(iae);
                }
                if (!matchPattern(fv, argList.get(i).pattern(), bindings)) {
                    return false;
                }
            }
            return true;
        }
        // Not a record pattern, so a list or array pattern.
        LoweringTargets.SequenceDestructureTarget sd =
                scopes.lowering().sequenceDestructureTarget(owner);
        if (sd.typeTest() != null) {
            if (!matchesPatternType(value, sd.typeTest())) {
                return false;
            }
        } else if (sd.isArray()) {
            if (!ArraySupport.isArray(value)) {
                return false;
            }
        } else {
            if (!(value instanceof org.babblelang.runtime.jvm.Tuple)) {
                return false;
            }
        }
        List<AstPattern.PatternArg> argList = args.args();
        int fixed = sd.fixedCount();
        if (sd.isTuple()) {
            org.babblelang.runtime.jvm.Tuple tup = (org.babblelang.runtime.jvm.Tuple) value;
            int len = tup.size();
            if (sd.hasRest() ? len < fixed : len != fixed) {
                return false;
            }
            for (int i = 0; i < fixed; i++) {
                if (!matchPattern(tup.get(i), argList.get(i).pattern(), bindings)) {
                    return false;
                }
            }
            if (args.rest() != null
                    && args.rest().bindingName() != null
                    && !"_".equals(args.rest().bindingName())) {
                bindings.put(args.rest().bindingName(), tup.slice(fixed));
            }
            return true;
        }
        if (!sd.isArray()) {
            List<?> list = (List<?>) Faces.face(Values.unwrap(value));
            int len = list.size();
            if (sd.hasRest() ? len < fixed : len != fixed) {
                return false;
            }
            for (int i = 0; i < fixed; i++) {
                if (!matchPattern(
                        Values.fromJava(list.get(i)), argList.get(i).pattern(), bindings)) {
                    return false;
                }
            }
            if (args.rest() != null
                    && args.rest().bindingName() != null
                    && !"_".equals(args.rest().bindingName())) {
                bindings.put(
                        args.rest().bindingName(),
                        org.babblelang.runtime.jvm.CoreCollections.listSlice(list, fixed));
            }
            return true;
        }
        Object rawArr = Values.unwrap(value);
        int len = ArraySupport.size(rawArr);
        if (sd.hasRest() ? len < fixed : len != fixed) {
            return false;
        }
        for (int i = 0; i < fixed; i++) {
            if (!matchPattern(
                    InterpreterAdTape.arrayGet(rawArr, i), argList.get(i).pattern(), bindings)) {
                return false;
            }
        }
        if (args.rest() != null
                && args.rest().bindingName() != null
                && !"_".equals(args.rest().bindingName())) {
            bindings.put(args.rest().bindingName(), InterpreterAdTape.arraySlice(rawArr, fixed));
        }
        return true;
    }

    private static boolean matchesPatternType(
            Object value, LoweringTargets.PatternTypeTarget target) {
        // Only types that hold every value (any?) have no descriptor.
        return target.descriptor() == null || Types.matches(value, target.descriptor());
    }

    private Object runCatchBlock(AstExpr.CatchClause cc, Object bound) {
        Namespace before = namespace();
        String[] declared = scopes.declared(cc.body());
        boolean bindCatchVar = cc.name() != null && !"_".equals(cc.name());
        if (bindCatchVar || declared.length > 0) {
            setNamespace(namespace().child(declared, scopes.declaredFinals(cc.body())));
            if (bindCatchVar) {
                namespace().define(cc.name(), true).set(bound);
            }
        }
        try {
            return evalStatements(cc.body().expressions());
        } finally {
            setNamespace(before);
        }
    }

    /**
     * A block that defines names gets a namespace of its own. Function and object bodies never do:
     * their owner already provides it.
     */
    private Object evalBlock(AstExpr.Block ctx) {
        setLast(ctx);
        if (!scopes.opensScope(ctx)) {
            return evalStatements(ctx.expressions());
        }
        Namespace before = namespace();
        setNamespace(namespace().child(scopes.declared(ctx), scopes.declaredFinals(ctx)));
        try {
            return evalStatements(ctx.expressions());
        } finally {
            setNamespace(before);
        }
    }

    private Object evalStatements(List<AstExpr> statements) {
        Object result = null;
        for (AstExpr statement : statements) {
            result = eval(statement);
        }
        return result;
    }

    private Object evalIdent(AstExpr.Ident ctx) {
        setLast(ctx);
        String name = ctx.name();
        org.babblelang.analysis.LoweringMetadata.BuiltinIdentKind builtinKind =
                scopes.lowering().builtinIdent(ctx);
        if (builtinKind != null) {
            return switch (builtinKind) {
                case COLLECTION -> org.babblelang.runtime.jvm.CoreCollections.constructor(name);
                case EXCEPTION ->
                        org.babblelang.runtime.jvm.natives.java.JavaClass.of(BabbleException.class);
                case FLAGSET -> org.babblelang.runtime.jvm.BabbleFlagSet.BARE_FACTORY;
            };
        }
        return Types.check(namespace().lookup(name), scopes.lowering().checkedType(ctx));
    }

    private Object evalSelect(AstExpr.Select ctx) {
        setLast(ctx);
        String name = ctx.member();
        AstExpr target = ctx.target();
        if (ctx.safe()) {
            Object value = eval(target);
            setLast(ctx);
            if (value == null) {
                return null;
            }
            Object result = Members.select(value, name, AstText.compact(target));
            setLast(ctx);
            return Types.check(result, scopes.lowering().checkedType(ctx));
        }
        Object result;
        if (target instanceof AstExpr.This) {
            result = Members.selectOwn(namespace().lookup("this"), name);
        } else {
            Object value = eval(target);
            setLast(ctx);
            result = Members.select(value, name, AstText.compact(target));
        }
        setLast(ctx);
        return Types.check(result, scopes.lowering().checkedType(ctx));
    }

    private Object evalBinary(AstExpr.Binary ctx) {
        setLast(ctx);
        Object a = eval(ctx.left());
        Object b = eval(ctx.right());
        setLast(ctx);
        org.babblelang.analysis.model.TensorCallPlan tPlan = scopes.lowering().tensorPlan(ctx);
        if (tPlan != null) {
            return InterpreterTensorOps.executeBinary(tPlan, a, b);
        }

        String method = Operators.method(ctx.op().symbol());
        if (method != null
                && BabbleObjects.isInstance(a)
                && !(b instanceof org.babblelang.runtime.jvm.BabbleFlagSet)) {
            // An operator method: a + b is a.plus(b).
            b = widen(ctx.right(), b);
            return operatorCall(
                    a, method, AstText.compact(ctx.left()), AstText.compact(ctx.right()), b, ctx);
        }

        IdentityKey<AstNode> key = IdentityKey.of(ctx);
        OpSite site = opSites.get(key);
        if (site == null) {
            site = new OpSite(AstText.compact(ctx.left()), AstText.compact(ctx.right()));
            opSites.put(key, site);
        }

        Object result =
                switch (ctx.op()) {
                    case MUL -> Operators.mul(a, b, site);
                    case DIV -> Operators.div(a, b, site);
                    case FLOOR_DIV -> Operators.floorDiv(a, b, site);
                    case REM -> Operators.mod(a, b, site);
                    case ADD -> Operators.add(a, b, site);
                    case SUB -> Operators.sub(a, b, site);
                    case SHL -> Operators.shl(a, b, site);
                    case SHR -> Operators.shr(a, b, site);
                    case USHR -> Operators.ushr(a, b, site);
                    case BIT_AND -> Operators.bitAnd(a, b, site);
                    case BIT_OR -> Operators.bitOr(a, b, site);
                    case BIT_XOR -> Operators.bitXor(a, b, site);
                    case LT -> Operators.lt(a, b, site);
                    case LTE -> Operators.le(a, b, site);
                    case EQ -> Operators.eq(a, b, site);
                    case NEQ -> Operators.ne(a, b, site);
                    case GTE -> Operators.ge(a, b, site);
                    case GT -> Operators.gt(a, b, site);
                };
        return InterpreterAutogradOps.binary(ctx.op().name(), a, b, result);
    }

    private Object evalNullCoalesce(AstExpr.NullCoalesce ctx) {
        setLast(ctx);
        Object left = eval(ctx.left());
        setLast(ctx);
        if (left != null) {
            return widen(ctx.left(), left);
        }
        Object right = eval(ctx.right());
        setLast(ctx);
        return widen(ctx.right(), right);
    }

    private Object evalRange(AstExpr.Range ctx) {
        setLast(ctx);
        Object left = widen(ctx.left(), eval(ctx.left()));
        Object right = widen(ctx.right(), eval(ctx.right()));
        setLast(ctx);
        return InterpreterSpreadSupport.buildRange(
                left, right, ctx.inclusive(), scopes.lowering().rangeTarget(ctx), runtime);
    }

    private Object evalBoolOp(AstExpr.BoolOpExpr ctx) {
        setLast(ctx);
        return ctx.op() == AstExpr.BoolOp.OR
                ? Truth.test(eval(ctx.left())) || Truth.test(eval(ctx.right()))
                : Truth.test(eval(ctx.left())) && Truth.test(eval(ctx.right()));
    }

    private Object evalNegate(AstExpr.Negate ctx) {
        Object resolved = scopes.lowering().resolvedLiteral(ctx);
        if (resolved != null) {
            setLast(ctx);
            return resolved;
        }
        Object value = eval(ctx.operand());
        setLast(ctx);
        org.babblelang.analysis.model.TensorCallPlan tPlan = scopes.lowering().tensorPlan(ctx);
        if (tPlan != null) {
            return InterpreterTensorOps.executeUnary(tPlan, value);
        }
        if (BabbleObjects.isInstance(value)) {
            return operatorCall(
                    value, Operators.NEGATE, AstText.compact(ctx.operand()), null, null, ctx);
        }
        return InterpreterAutogradOps.negate(
                value, Operators.negate(value, AstText.compact(ctx.operand())));
    }

    private Object evalBitNot(AstExpr.BitNot ctx) {
        Object value = eval(ctx.operand());
        setLast(ctx);
        if (BabbleObjects.isInstance(value)) {
            return operatorCall(
                    value, Operators.BIT_NOT, AstText.compact(ctx.operand()), null, null, ctx);
        }
        return Operators.bitNot(value, AstText.compact(ctx.operand()));
    }

    /** {@code a.method(b)}, or {@code a.method()} without an argument, for an operator. */
    private Object operatorCall(
            Object a, String method, String receiver, String argument, Object b, AstNode ctx) {
        CallSite site =
                org.babblelang.analysis.SyntaxText.operatorSite(
                        ctx, receiver, method, argument, sourceName);
        Object member = Members.select(a, method, receiver);
        Object[] rawArgs = argument == null ? Arguments.NONE : new Object[] {b};
        CallMetadata.OverloadDispatchTarget ovDispatch = scopes.calls().overloadDispatch(ctx);
        if (ovDispatch != null) {
            if (!ovDispatch.isSplit()) {
                CallMetadata.OverloadCallTarget target = ovDispatch.direct();
                Callable chosen =
                        target.exactSet()
                                ? org.babblelang.runtime.jvm.OverloadSet.memberOf(
                                        member, target.altIndex())
                                : org.babblelang.runtime.jvm.OverloadSet.selectFrom(
                                        member, target.signatureKey());
                setLast(ctx);
                return chosen.call(runtime, rawArgs, null, site);
            }
            for (CallMetadata.OverloadSplitBranch branch : ovDispatch.splitBranches()) {
                if (matchesSplitChecks(branch.checks(), rawArgs)) {
                    CallMetadata.OverloadCallTarget target = branch.target();
                    Callable chosen =
                            target.exactSet()
                                    ? org.babblelang.runtime.jvm.OverloadSet.memberOf(
                                            member, target.altIndex())
                                    : org.babblelang.runtime.jvm.OverloadSet.selectFrom(
                                            member, target.signatureKey());
                    setLast(ctx);
                    return chosen.call(runtime, rawArgs, null, site);
                }
            }
            throw new BabbleException("No applicable overload of " + receiver + "." + method);
        }
        Callable callable = Calls.callable(member, site);
        setLast(ctx);
        return callable.call(runtime, rawArgs, null, site);
    }

    /**
     * {@code x op= v}: {@code x op v}, given the target's current value. An operator method on a
     * Babble instance, as for {@code a + b}.
     */
    private Object compound(AstExpr.Assign ctx, String operator, Object current, Object value) {
        setLast(ctx);
        String target = org.babblelang.analysis.SyntaxText.targetText(ctx);
        String method = Operators.method(operator);
        if (BabbleObjects.isInstance(current)) {
            return operatorCall(current, method, target, AstText.compact(ctx.value()), value, ctx);
        }
        IdentityKey<AstNode> key = IdentityKey.of(ctx);
        OpSite site = opSites.get(key);
        if (site == null) {
            site = new OpSite(target, AstText.compact(ctx.value()));
            opSites.put(key, site);
        }
        return InterpreterAutogradOps.binary(
                ctx.op().baseOp().name(),
                current,
                value,
                Operators.arithmetic(operator, current, value, site));
    }

    private Object evalIf(AstExpr.If ctx) {
        setLast(ctx);
        if (Truth.test(eval(ctx.test()))) {
            setLast(ctx);
            Object value = eval(ctx.thenBlock());
            return widen(ctx.thenBlock(), value);
        } else {
            setLast(ctx);
            if (ctx.elseBranch() != null) {
                Object value = eval(ctx.elseBranch());
                return widen(ctx.elseBranch(), value);
            }
            return null;
        }
    }

    /** Cooperative cancellation point for loop back-edges and tail calls ({@code BIP041-D7}). */
    static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new org.babblelang.engine.ExecutionInterruptedError();
        }
    }

    private Object evalWhile(AstExpr.While ctx) {
        setLast(ctx);
        Object result = null;
        // The body block opens a fresh scope on every iteration.
        while (Truth.test(eval(ctx.test()))) {
            checkInterrupted();
            try {
                result = widen(ctx.body(), eval(ctx.body()));
            } catch (ContinueException ignored) {
                // next iteration
            } catch (BreakException brk) {
                return brk.value;
            }
        }
        return result;
    }

    private Object evalFor(AstExpr.For ctx) {
        setLast(ctx);
        Object iterable = eval(ctx.iterable());
        Object rawIter = Values.unwrap(iterable);
        LoweringTargets.ForLoopTarget target = scopes.lowering().forLoopTarget(ctx);
        if (BabbleObjects.isInstance(rawIter)
                && (target.kind() == LoweringTargets.ForKind.JAVA_ITERABLE
                        || target.kind() == LoweringTargets.ForKind.JAVA_ITERATOR
                        || target.kind() == LoweringTargets.ForKind.DYNAMIC_UNION)) {
            Object face = Faces.face(rawIter);
            if (face instanceof java.lang.Iterable<?> || face instanceof java.util.Iterator<?>) {
                rawIter = face;
            }
        }
        String loopVar = ctx.name();
        String[] blockDeclared = scopes.declared(ctx.body());

        Object result = null;
        if (rawIter.getClass().isArray() || rawIter instanceof org.babblelang.runtime.jvm.Slice) {
            org.babblelang.runtime.jvm.Slice sl =
                    rawIter instanceof org.babblelang.runtime.jvm.Slice s ? s : null;
            int len = sl != null ? sl.length : java.lang.reflect.Array.getLength(rawIter);
            for (int i = 0; i < len; i++) {
                checkInterrupted();
                Object elem =
                        sl != null
                                ? InterpreterSliceOps.getSliceElem(sl, i)
                                : InterpreterAdTape.arrayGet(rawIter, i);
                try {
                    result = runForIteration(ctx, target, loopVar, blockDeclared, elem);
                } catch (ContinueException ignored) {
                    // next iteration
                } catch (BreakException brk) {
                    return brk.value;
                }
            }
            return result;
        }
        if (rawIter instanceof java.lang.Iterable<?> || rawIter instanceof java.util.Iterator<?>) {
            java.util.Iterator<?> it =
                    rawIter instanceof java.util.Iterator<?> i
                            ? i
                            : ((java.lang.Iterable<?>) rawIter).iterator();
            while (it.hasNext()) {
                checkInterrupted();
                Object elem = Values.fromJava(it.next());
                try {
                    result = runForIteration(ctx, target, loopVar, blockDeclared, elem);
                } catch (ContinueException ignored) {
                    // next iteration
                } catch (BreakException brk) {
                    return brk.value;
                }
            }
            return result;
        }
        // Babble custom iterable or iterator (Tier 3)
        boolean isIterable =
                target.kind() == LoweringTargets.ForKind.BABBLE_ITERABLE
                        || target.kind() == LoweringTargets.ForKind.BABBLE_TO_JAVA_ITERABLE
                        || (target.kind() == LoweringTargets.ForKind.DYNAMIC_UNION
                                && Members.hasMember(iterable, "iterator"));
        Object iterObj = iterable;
        if (isIterable) {
            Callable iterFn = (Callable) Members.select(iterable, "iterator", "iterator");
            iterObj =
                    iterFn.call(
                            runtime,
                            new Object[0],
                            null,
                            new CallSite(sourceName, ctx.line(), "iterator", new String[0]));
        }
        Object unwrappedIter = Values.unwrap(iterObj);
        if (BabbleObjects.isInstance(unwrappedIter)
                && target.kind() == LoweringTargets.ForKind.BABBLE_TO_JAVA_ITERABLE) {
            unwrappedIter = Faces.face(unwrappedIter);
        }
        if (unwrappedIter instanceof java.util.Iterator<?> it) {
            while (it.hasNext()) {
                checkInterrupted();
                Object elem = Values.fromJava(it.next());
                try {
                    result = runForIteration(ctx, target, loopVar, blockDeclared, elem);
                } catch (ContinueException ignored) {
                    // next iteration
                } catch (BreakException brk) {
                    return brk.value;
                }
            }
            return result;
        }
        Callable hasNextFn = (Callable) Members.select(iterObj, "hasNext", "hasNext");
        Callable nextFn = (Callable) Members.select(iterObj, "next", "next");
        CallSite hasNextSite = new CallSite(sourceName, ctx.line(), "hasNext", new String[0]);
        CallSite nextSite = new CallSite(sourceName, ctx.line(), "next", new String[0]);
        while (Truth.test(hasNextFn.call(runtime, new Object[0], null, hasNextSite))) {
            checkInterrupted();
            Object elem = nextFn.call(runtime, new Object[0], null, nextSite);
            try {
                result = runForIteration(ctx, target, loopVar, blockDeclared, elem);
            } catch (ContinueException ignored) {
                // next iteration
            } catch (BreakException brk) {
                return brk.value;
            }
        }
        return result;
    }

    private Object runForIteration(
            AstExpr.For ctx,
            LoweringTargets.ForLoopTarget target,
            String loopVar,
            String[] blockDeclared,
            Object elem) {
        if (target.elemCheck() != null) {
            Types.check(elem, target.elemCheck());
        }
        LoweringTargets.JavaSamTarget elemSam = scopes.lowering().forElemSamTarget(ctx);
        if (elemSam != null) {
            elem = Faces.toJavaSam(elem, elemSam.samInterface(), elemSam.markers(), runtime);
        }
        int elemRank = scopes.lowering().numericWideningRank(ctx);
        if (elemRank >= 0) {
            elem = InterpreterAutogradOps.cast(elem, Values.widenNumeric(elem, elemRank));
        }
        org.babblelang.analysis.model.Type.Tensor elemCoerce =
                scopes.lowering().forElemTensorCoercion(ctx);
        if (elemCoerce != null) {
            elem = InterpreterNdSeqOps.coerceToTensor(elemCoerce, elem);
        }
        Namespace before = namespace();
        setNamespace(namespace().child(blockDeclared, scopes.declaredFinals(ctx.body())));
        if (!"_".equals(loopVar)) {
            namespace().define(loopVar, true).set(elem);
        }
        try {
            return widen(ctx.body(), evalStatements(ctx.body().expressions()));
        } finally {
            setNamespace(before);
        }
    }

    private Object evalAssign(AstExpr.Assign ctx) {
        setLast(ctx);
        String operator = Operators.compound(ctx.op().symbol());
        ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(ctx);
        if (idxTarget != null) {
            Object target = eval(idxTarget.receiver());
            List<AstExpr> idxExprs = idxTarget.indices();
            int[] indices = new int[idxExprs.size()];
            for (int i = 0; i < indices.length; i++) {
                indices[i] = ((Number) eval(idxExprs.get(i))).intValue();
            }
            Object current =
                    operator == null
                            ? null
                            : InterpreterArrayOps.atGetMulti(target, indices, runtime);
            Object value = eval(ctx.value());
            if (operator != null) {
                org.babblelang.analysis.model.TensorCallPlan tp = scopes.lowering().tensorPlan(ctx);
                value =
                        tp != null
                                ? InterpreterTensorOps.executeBinary(tp, current, value)
                                : compound(ctx, operator, current, value);
            }
            setLast(ctx);
            value = widen(ctx, value);
            return InterpreterArrayOps.atSetMulti(target, indices, value, runtime);
        }
        String name = ScopeAnalysis.assignName(ctx);
        AstExpr receiver = ScopeAnalysis.assignReceiver(ctx);
        // For x op= v, the target's value is read before v is evaluated, as in x = x op v.
        if (receiver == null) {
            Object current = operator == null ? null : namespace().lookup(name);
            Object value = eval(ctx.value());
            if (operator != null) {
                org.babblelang.analysis.model.TensorCallPlan tp = scopes.lowering().tensorPlan(ctx);
                value =
                        tp != null
                                ? InterpreterTensorOps.executeBinary(tp, current, value)
                                : compound(ctx, operator, current, value);
            }
            setLast(ctx);
            value = widen(ctx, value);
            return namespace().assign(name, value);
        }
        if (receiver instanceof AstExpr.This) {
            Object thiz = namespace().lookup("this");
            Object current = operator == null ? null : Members.selectOwn(thiz, name);
            Object value = eval(ctx.value());
            if (operator != null) {
                value = compound(ctx, operator, current, value);
            }
            setLast(ctx);
            value = widen(ctx, value);
            Object stored = Members.assignOwn(thiz, value, name);
            return scopes.lowering().isOwnedFieldOp(ctx) ? null : stored;
        }
        // The target is checked before the value is evaluated.
        Object target = eval(receiver);
        setLast(ctx);
        String receiverText = AstText.compact(receiver);
        Object scope = Members.assignable(target, receiverText);
        Object current = operator == null ? null : Members.select(scope, name, receiverText);
        Object value = eval(ctx.value());
        if (operator != null) {
            value = compound(ctx, operator, current, value);
        }
        setLast(ctx);
        value = widen(ctx, value);
        return Members.assign(scope, value, name);
    }

    private Object evalLongLit(AstExpr.LongLit ctx) {
        setLast(ctx);
        return ctx.parsed();
    }

    private Object evalIntLit(AstExpr.IntLit ctx) {
        setLast(ctx);
        Object resolved = scopes.lowering().resolvedLiteral(ctx);
        if (resolved != null) {
            return resolved;
        }
        return ctx.parsed();
    }

    private Object evalDoubleLit(AstExpr.DoubleLit ctx) {
        setLast(ctx);
        Object resolved = scopes.lowering().resolvedLiteral(ctx);
        if (resolved != null) {
            return resolved;
        }
        return ctx.parsed();
    }

    private Object evalNonNull(AstExpr.NonNull ctx) {
        setLast(ctx);
        Object value = eval(ctx.target());
        setLast(ctx);
        String expected = scopes.lowering().nonNullAssertionTarget(ctx);
        if (expected != null) {
            return org.babblelang.runtime.jvm.JavaTypes.checkNotNull(value, expected);
        }
        return value;
    }

    private Object evalOverload(AstExpr.Overload ctx) {
        setLast(ctx);
        List<AstExpr> exprs = ctx.alternatives();
        Object[] operands = new Object[exprs.size()];
        for (int i = 0; i < exprs.size(); i++) {
            operands[i] = eval(exprs.get(i));
        }
        List<LoweringTargets.OverloadAltMetaInfo> metaInfos = scopes.calls().overloadMetas(ctx);
        org.babblelang.common.OverloadAltMeta[] metas =
                new org.babblelang.common.OverloadAltMeta[metaInfos.size()];
        for (int i = 0; i < metaInfos.size(); i++) {
            LoweringTargets.OverloadAltMetaInfo info = metaInfos.get(i);
            metas[i] =
                    new org.babblelang.common.OverloadAltMeta(
                            info.signatureKey(),
                            info.display(),
                            info.minArity(),
                            info.maxArity(),
                            info.restIndex(),
                            info.paramDescriptors());
        }
        setLast(ctx);
        return org.babblelang.runtime.jvm.OverloadSet.of(operands, metas);
    }

    private Object evalCall(AstExpr.Call ctx) {
        setLast(ctx);
        if (scopes.lowering().isOwnedFieldOp(ctx)) {
            // move(this.f) of an owned field takes the value and leaves null (BIP109)
            Object thiz = namespace().lookup("this");
            String field = ((AstExpr.Select) ctx.args().getFirst().value()).member();
            Object taken = Members.selectOwn(thiz, field);
            Members.assignOwn(thiz, null, field);
            return taken;
        }
        org.babblelang.analysis.model.AutogradPlan agPlan = scopes.lowering().autogradPlan(ctx);
        if (agPlan != null
                && agPlan.kind()
                        != org.babblelang.analysis.model.AutogradPlan.Kind.SPECIALIZED_TREE_CALL) {
            Object res = InterpreterAutogradOps.executeCall(this, ctx, agPlan);
            return Types.check(res, scopes.lowering().checkedType(ctx));
        }
        org.babblelang.analysis.model.TensorCallPlan tPlan = scopes.lowering().tensorPlan(ctx);
        if (tPlan != null) {
            Object res = InterpreterTensorOps.executeCall(this, ctx, tPlan);
            return Types.check(res, scopes.lowering().checkedType(ctx));
        }
        org.babblelang.analysis.model.SeqCallPlan sPlan = scopes.lowering().seqPlan(ctx);
        if (sPlan != null) {
            Object res = InterpreterNdSeqOps.executeCall(this, ctx, sPlan);
            return Types.check(res, scopes.lowering().checkedType(ctx));
        }
        if (InterpreterAdTape.isTracing()) {
            Object res = InterpreterArrayOps.traceCall(this, ctx, scopes, runtime);
            if (res != InterpreterArrayOps.NOT_HANDLED) {
                return res;
            }
        }
        Object special = InterpreterArrayOps.tryExecuteSpecialCall(this, ctx, scopes, runtime);
        if (special != InterpreterArrayOps.NOT_HANDLED) {
            return Types.check(special, scopes.lowering().checkedType(ctx));
        }
        LoweringTargets.SliceOpTarget sliceOpTarget = scopes.lowering().sliceOpTarget(ctx);
        LoweringTargets.ArrayOpTarget arrOpTarget = scopes.lowering().arrayOpTarget(ctx);
        if ((sliceOpTarget != null
                        || (arrOpTarget != null
                                && arrOpTarget.kind()
                                        == LoweringTargets.ArrayOpKind.COPY_OF_STRICT))
                && ctx.callee() instanceof AstExpr.Select selector) {
            Object receiver = eval(selector.target());
            setLast(selector);
            Object[] args = arguments(ctx);
            setLast(ctx);
            Object res =
                    sliceOpTarget != null
                            ? InterpreterSliceOps.execute(
                                    sliceOpTarget, receiver, args, callNamesFor(ctx), runtime)
                            : ArraySupport.copyOfAny(
                                    receiver,
                                    args.length == 0
                                            ? ArraySupport.size(receiver)
                                            : ((Number) args[0]).intValue(),
                                    false);
            return Types.check(res, scopes.lowering().checkedType(ctx));
        }
        if (ctx.callee() instanceof AstExpr.Select selector
                && selector.target() instanceof AstExpr.Super superExpression) {
            return Types.check(
                    superCall(ctx, selector, superExpression), scopes.lowering().checkedType(ctx));
        }
        CallMetadata.OverloadDispatchTarget ovDispatch = scopes.calls().overloadDispatch(ctx);
        if (ovDispatch != null) {
            return invokeOverloadDispatch(ctx, ovDispatch);
        }
        if (ctx.callee() instanceof AstExpr.Select selector && selector.safe()) {
            AstExpr receiverExpr = selector.target();
            Object receiver = eval(receiverExpr);
            setLast(selector);
            if (receiver == null) {
                return null;
            }
            Object callee =
                    Types.check(
                            Members.select(
                                    receiver, selector.member(), AstText.compact(receiverExpr)),
                            scopes.lowering().checkedType(selector));
            setLast(ctx);
            CallSite site = callSite(ctx);
            var callable = Calls.callable(callee, site);
            Object[] raw = arguments(ctx);
            Object[] args = bindStaticArguments(ctx, raw);
            setLast(ctx);
            Object traced =
                    InterpreterArrayOps.traceSafeCall(ctx, selector.member(), receiver, args);
            if (traced != InterpreterArrayOps.NOT_HANDLED) {
                return traced;
            }
            return Types.check(
                    callable.call(runtime, args, effectiveCallNames(ctx, raw), site),
                    scopes.lowering().checkedType(ctx));
        }
        LoweringTargets.JavaCallTarget javaCall = scopes.lowering().javaCallTarget(ctx);
        if (javaCall != null && javaCall.isStatic()) {
            // The overload the type checker chose, as compiled code calls it: a null argument
            // must not pick another one at run time (BIP032 round 29).
            eval(ctx.callee());
            Object[] args = arguments(ctx);
            setLast(ctx);
            java.lang.reflect.Method m = javaCall.method();
            Object[] java =
                    org.babblelang.runtime.jvm.Overloads.toJavaArguments(
                            m, javaCall.varArgs(), args, runtime);
            Object result;
            try {
                result = m.invoke(null, java);
            } catch (Throwable t) {
                throw org.babblelang.runtime.jvm.Throwables.unwrapReflection(t);
            }
            result = InterpreterAutogradOps.javaCall(m, args, Values.fromJava(result));
            return Types.check(result, scopes.lowering().checkedType(ctx));
        }
        if (javaCall != null) {
            AstExpr.Select selector = (AstExpr.Select) ctx.callee();
            AstExpr receiverExpr = selector.target();
            Object receiver = eval(receiverExpr);
            setLast(selector);
            java.lang.reflect.Method m = javaCall.method();
            Object target =
                    m.getDeclaringClass().isInterface()
                            ? Faces.toJava(receiver, m.getDeclaringClass(), runtime)
                            : Values.unwrap(receiver);
            org.babblelang.runtime.jvm.Receivers.requireScope(
                    target, AstText.compact(receiverExpr));
            Object[] args = arguments(ctx);
            setLast(ctx);
            Object[] java =
                    org.babblelang.runtime.jvm.Overloads.toJavaArguments(
                            m, javaCall.varArgs(), args, runtime);
            Object result;
            try {
                result = m.invoke(target, java);
            } catch (Throwable t) {
                throw org.babblelang.runtime.jvm.Throwables.unwrapReflection(t);
            }
            return Types.check(Values.fromJava(result), scopes.lowering().checkedType(ctx));
        }
        if (scopes.calls().isDelegatingThisCall(ctx)) {
            int targetIdx = scopes.calls().constructorIndex(ctx);
            CallSite site = callSite(ctx);
            Object[] raw = arguments(ctx);
            Object[] args = bindStaticArguments(ctx, raw);
            setLast(ctx);
            InterpreterState st = state();
            st.activeCtorBody.constructAt(
                    st.activeCtorClass,
                    st.activeCtorInstance,
                    targetIdx,
                    runtime,
                    args,
                    effectiveCallNames(ctx, raw),
                    site,
                    false);
            return null;
        }
        if (scopes.calls().isSelfTailCall(ctx)) {
            // The callee is the running function itself (recurse, its own def, or this.m): BIP024.
            Object[] raw = arguments(ctx);
            Object[] args = bindStaticArguments(ctx, raw);
            setLast(ctx);
            return new TailCall(args, effectiveCallNames(ctx, raw));
        }
        Object callee = eval(ctx.callee());
        setLast(ctx);
        CallSite site = callSite(ctx);
        if (callee == org.babblelang.runtime.jvm.BabbleFlagSet.BARE_FACTORY) {
            return InterpreterFlagSetOps.executeBareFactoryCall(this, ctx, arguments(ctx));
        }
        if (callee instanceof BabbleClass bc && scopes.calls().constructorIndex(ctx) >= 0) {
            int ctorIdx = scopes.calls().constructorIndex(ctx);
            Object[] raw = arguments(ctx);
            Object[] args = bindStaticArguments(ctx, raw);
            setLast(ctx);
            Object constructed =
                    bc.constructWithIndex(
                            ctorIdx, runtime, args, effectiveCallNames(ctx, raw), site);
            var whereChecks = scopes.lowering().ctorWhereChecks(ctx);
            if (!whereChecks.isEmpty()) {
                InterpreterTensorOps.checkWhereConstraints(namespace(), constructed, whereChecks);
            }
            return Types.check(constructed, scopes.lowering().checkedType(ctx));
        }
        var callable = Calls.callable(callee, site);
        Object[] raw = arguments(ctx);
        Object[] args = bindStaticArguments(ctx, raw);
        setLast(ctx);
        return Types.check(
                callable.call(runtime, args, effectiveCallNames(ctx, raw), site),
                scopes.lowering().checkedType(ctx));
    }

    private Object invokeOverloadDispatch(
            AstExpr.Call ctx, CallMetadata.OverloadDispatchTarget dispatch) {
        Object callee = eval(ctx.callee());
        Object[] rawArgs = arguments(ctx);
        setLast(ctx);
        CallSite site = callSite(ctx);
        if (!dispatch.isSplit()) {
            CallMetadata.OverloadCallTarget target = dispatch.direct();
            org.babblelang.runtime.jvm.Callable chosen =
                    target.exactSet()
                            ? org.babblelang.runtime.jvm.OverloadSet.memberOf(
                                    callee, target.altIndex())
                            : org.babblelang.runtime.jvm.OverloadSet.selectFrom(
                                    callee, target.signatureKey());
            Object[] args = bindArgumentsWith(target.binding(), rawArgs);
            return callOverload(ctx, chosen, args, site);
        }
        for (CallMetadata.OverloadSplitBranch branch : dispatch.splitBranches()) {
            if (matchesSplitChecks(branch.checks(), rawArgs)) {
                CallMetadata.OverloadCallTarget target = branch.target();
                org.babblelang.runtime.jvm.Callable chosen =
                        target.exactSet()
                                ? org.babblelang.runtime.jvm.OverloadSet.memberOf(
                                        callee, target.altIndex())
                                : org.babblelang.runtime.jvm.OverloadSet.selectFrom(
                                        callee, target.signatureKey());
                Object[] adapted = rawArgs;
                if (target.binding() != null && target.binding().argAdapts() != null) {
                    adapted = rawArgs.clone();
                    for (int i = 0; i < adapted.length; i++) {
                        LoweringTargets.SpreadAdapt a = target.binding().adaptForArg(i);
                        if (a.kind() != LoweringTargets.SpreadKind.NONE) {
                            adapted[i] = adaptSpread(adapted[i], a);
                        }
                    }
                }
                Object[] args = bindArgumentsWith(target.binding(), adapted);
                return callOverload(ctx, chosen, args, site);
            }
        }
        throw new BabbleException("No applicable overload of " + AstText.compact(ctx.callee()));
    }

    private Object callOverload(AstExpr.Call ctx, Callable chosen, Object[] args, CallSite site) {
        setLast(ctx);
        Object result = chosen.call(runtime, args, null, site);
        if (ctx.callee() instanceof AstExpr.CoreScalar) {
            // float(x), double(x), int(x)...
            result = InterpreterAutogradOps.cast(args[0], result);
        }
        return Types.check(result, scopes.lowering().checkedType(ctx));
    }

    private static boolean matchesSplitChecks(
            List<LoweringTargets.OverloadSplitCheck> checks, Object[] rawArgs) {
        for (LoweringTargets.OverloadSplitCheck chk : checks) {
            Object v = rawArgs[chk.argIndex()];
            if (chk.isNull()) {
                if (v != null) {
                    return false;
                }
            } else {
                if (v == null) {
                    return false;
                }
                for (String desc : chk.descriptors()) {
                    if (!Types.matches(v, desc)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** {@code super.m(args)}: the default method the analysis resolved, called on {@code this}. */
    private Object superCall(
            AstExpr.Call ctx, AstExpr.Select selector, AstExpr.Super superExpression) {
        Object thiz = namespace().lookup("this");
        Object type =
                Classes.type(
                        type(scopes.hierarchy().superTarget(superExpression)),
                        AstText.compact(superExpression));
        CallSite site = callSite(ctx);
        Object[] raw = arguments(ctx);
        Object[] args = bindStaticArguments(ctx, raw);
        setLast(ctx);
        return Supers.call(
                thiz, type, selector.member(), runtime, args, effectiveCallNames(ctx, raw), site);
    }

    private Object[] bindStaticArguments(AstExpr.Call ctx, Object[] rawArgs) {
        LoweringTargets.ArgumentBinding binding = scopes.calls().argumentBinding(ctx);
        if (binding != null) {
            return bindArgumentsWith(binding, rawArgs);
        }
        boolean[] spreads = tupleSpreadMask(ctx, rawArgs);
        return spreads != null
                ? org.babblelang.runtime.jvm.Spreads.expandArgs(rawArgs, spreads)
                : rawArgs;
    }

    private boolean[] tupleSpreadMask(AstExpr.Call ctx, Object[] rawArgs) {
        List<AstExpr.CallArg> params = ctx.args();
        boolean[] mask = null;
        for (int i = 0; i < rawArgs.length; i++) {
            if (params.get(i).spread() && rawArgs[i] instanceof org.babblelang.runtime.jvm.Tuple) {
                if (mask == null) {
                    mask = new boolean[rawArgs.length];
                }
                mask[i] = true;
            }
        }
        return mask;
    }

    private Object[] bindArgumentsWith(LoweringTargets.ArgumentBinding binding, Object[] rawArgs) {
        if (binding == null) {
            return rawArgs;
        }
        int[] map = binding.paramToArg();
        int restParam = binding.restParam();
        int effective = map.length;
        while (effective > 0 && effective - 1 != restParam && map[effective - 1] < 0) {
            effective--;
        }
        if (effective == 0) {
            return Arguments.NONE;
        }
        Object[] pos = new Object[effective];
        for (int p = 0; p < effective; p++) {
            if (p == restParam) {
                int[] restArgs = binding.restArgs();
                Object[] parts = new Object[restArgs.length];
                for (int k = 0; k < restArgs.length; k++) {
                    parts[k] = rawArgs[restArgs[k]];
                }
                pos[p] =
                        binding.isPackRest()
                                ? org.babblelang.runtime.jvm.Spreads.packTupleRest(
                                        parts, binding.restArgIsSpread())
                                : org.babblelang.runtime.jvm.Spreads.packedRest(
                                        org.babblelang.runtime.jvm.Spreads.packRest(
                                                parts, binding.restArgIsSpread()));
            } else {
                int a = map[p];
                pos[p] = a >= 0 ? rawArgs[a] : Arguments.MISSING;
            }
        }
        return pos;
    }

    private String[] effectiveCallNames(AstExpr.Call ctx, Object[] rawArgs) {
        if (scopes.calls().argumentBinding(ctx) != null) return null;
        String[] raw = callNamesFor(ctx);
        if (raw == null) return null;
        boolean[] spreads = tupleSpreadMask(ctx, rawArgs);
        return spreads != null
                ? org.babblelang.runtime.jvm.Spreads.expandNames(raw, rawArgs, spreads)
                : raw;
    }

    Object widen(AstNode ctx, Object value) {
        int rank = scopes.lowering().numericWideningRank(ctx);
        if (rank >= 0) {
            value = InterpreterAutogradOps.cast(value, Values.widenNumeric(value, rank));
        }
        org.babblelang.analysis.model.Type.Tensor coerced = scopes.lowering().tensorCoercion(ctx);
        if (coerced != null) {
            value = InterpreterNdSeqOps.coerceToTensor(coerced, value);
        }
        return adaptJavaSam(ctx, value);
    }

    private Object adaptJavaSam(AstNode ctx, Object value) {
        LoweringTargets.JavaSamTarget sam = scopes.lowering().javaSamTarget(ctx);
        return sam != null
                ? Faces.toJavaSam(value, sam.samInterface(), sam.markers(), runtime)
                : value;
    }

    Object[] arguments(AstExpr.Call ctx) {
        List<AstExpr.CallArg> parameters = ctx.args();
        LoweringTargets.SpreadAdapt[] adapts = scopes.calls().callSpreadAdapts(ctx);
        Object[] args = parameters.isEmpty() ? Arguments.NONE : new Object[parameters.size()];
        for (int i = 0; i < args.length; i++) {
            AstExpr expression = parameters.get(i).value();
            Object value = widen(expression, eval(expression));
            if (adapts != null && adapts[i] != null) {
                value = adaptSpread(value, adapts[i]);
            }
            args[i] = value;
        }
        return args;
    }

    private Object adaptSpread(Object value, LoweringTargets.SpreadAdapt adapt) {
        return InterpreterSpreadSupport.adaptSpread(value, adapt, scopes, runtime);
    }

    private CachedCallSite cachedCallSite(AstExpr.Call ctx) {
        return callSites.computeIfAbsent(
                IdentityKey.of(ctx),
                k ->
                        new CachedCallSite(
                                org.babblelang.analysis.SyntaxText.callSite(ctx, sourceName),
                                org.babblelang.analysis.SyntaxText.callNames(ctx)));
    }

    private String[] callNamesFor(AstExpr.Call ctx) {
        return cachedCallSite(ctx).names();
    }

    CallSite callSite(AstExpr.Call ctx) {
        return cachedCallSite(ctx).site();
    }
}
