package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.lang.reflect.TypeVariable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.ast.AstAxiom;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.ast.AstWalk;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Severity;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * The type checker (BIP008): the fourth pass of the analysis, after {@link Resolver}. It types
 * every expression of the file and reports, as errors, what contradicts the annotations, leaves a
 * declaration without a static type, or is bound to fail at runtime: a value of the wrong type
 * where a type is declared, calls that don't match a known signature, members that don't exist,
 * operators applied to values they reject.
 *
 * <p>Typing is static: an unannotated def takes the type of its value and widens along
 * reassignments via {@code join}, unannotated function literals infer their result from their body
 * and receive parameter types from context where an expected function or functional interface type
 * is known, and {@code is}, {@code == null}, {@code != null}, and truthiness checks narrow lexical
 * bindings along control-flow branches (T8). Use {@code any} or {@code any?} with {@code as} casts
 * where heterogeneity is intentional. Declared types are also recorded so the backends check them
 * at runtime where {@code any} or untyped script bindings cross into typed code (T9).
 */
final class TypeChecker {

    enum Role {
        VALUE,
        STATEMENT,
        CALLEE,
        SELECTOR_RECEIVER,
        TYPE_TEST_RIGHT;

        boolean isUsed() {
            return this != STATEMENT;
        }

        boolean isCallee() {
            return this == CALLEE;
        }

        boolean isClassSafe() {
            return this == CALLEE || this == SELECTOR_RECEIVER || this == TYPE_TEST_RIGHT;
        }
    }

    record Diagnostic(
            int line,
            int column,
            String message,
            org.babblelang.diagnostics.Diagnostic structured) {
        Diagnostic(int line, int column, String message) {
            this(line, column, message, null);
        }
    }

    record Widening(Type type, int line) {}

    final BlockScopes pass;
    FileFacts facts = FileFacts.empty();
    TypingPass walk = new TypingPass();
    final DiagnosticSink diagSink = new DiagnosticSink();
    final ExpressionTyper typer = new ExpressionTyper(this);

    record ForIterableInfo(
            LoweringTargets.ForKind kind,
            Class<?> arrayClass,
            Type elemType,
            Type.Instance babbleIterable,
            Type.Instance babbleIterator,
            Type.Function iteratorFn,
            Type.Function hasNextFn,
            Type.Function nextFn) {}

    static final class LoopContext {
        final Type expected;
        final List<AstExpr.Break> breaks = new ArrayList<>();
        final List<Type> breakTypes = new ArrayList<>();
        boolean hasBareBreak;

        LoopContext(Type expected) {
            this.expected = expected;
        }
    }

    ForIterableInfo forIterableInfo(AstExpr.For ctx) {
        return walk.forInfos.get(ctx);
    }

    final ResultInference results = new ResultInference();

    Type catchTargetType(AstExpr.CatchClause ctx) {
        return walk.catchTargetTypes.get(ctx);
    }

    /** One branch of a statically verified union-split overload call (BIP021-D11 #4). */
    record ResolvedSplitBranch(
            List<LoweringTargets.OverloadSplitCheck> checks,
            int altIndex,
            Type.Function altType,
            boolean exactSet,
            AstExpr.Fn directTarget,
            Type resultType,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            PrimitiveKind restKind) {}

    /** Resolution result for a call to an overload set (single alternative or union split). */
    record ResolvedOverloadCall(
            int altIndex,
            Type.Function altType,
            boolean exactSet,
            AstExpr.Fn directTarget,
            Type resultType,
            List<ResolvedSplitBranch> splitBranches) {
        boolean isSplit() {
            return splitBranches != null && !splitBranches.isEmpty();
        }
    }

    boolean needsReResolve;

    void recordResolvedOverloadCall(AstNode ctx, ResolvedOverloadCall call) {
        walk.resolvedOverloadCalls.put(ctx, call);
    }

    void recordConstructorCall(AstExpr.Call ctx, int ctorIndex, boolean delegating) {
        walk.resolvedConstructorIndices.put(ctx, ctorIndex);
        pass.analysis.calls().setConstructorIndex(ctx, ctorIndex, delegating);
    }

    Integer resolvedConstructorIndex(AstExpr.Call ctx) {
        return walk.resolvedConstructorIndices.get(ctx);
    }

    void recordFunction(AstExpr.Fn fn) {
        if (inFile(fn)) {
            walk.recordFunction(fn);
        }
    }

    final CallSolver callSolver = new CallSolver(this);
    final SlotInference slots = new SlotInference(this);
    final TypeAnnotations annotator = new TypeAnnotations(this);
    final MemberTypes members = new MemberTypes(this);
    final OperatorTypes operators = new OperatorTypes(this);
    final Narrowing narrowing = new Narrowing(this);
    final MatchTyper matchTyper = new MatchTyper(this);
    final ExceptionTyper exceptionTyper = new ExceptionTyper(this);
    final TypeCheckDiagnostics diag = new TypeCheckDiagnostics(this);
    final CallableTyper callableTyper = new CallableTyper(this);
    final PathDimResolver pathDims = new PathDimResolver(this);
    ImportedSummaries imported;

    EffectModifiers effectModifiers;
    final Deque<List<DimConstraint>> dimConstraintStack = new ArrayDeque<>();

    List<DimConstraint> activeDimConstraints() {
        List<DimConstraint> envDims = walk.env.dimConstraints();
        List<DimConstraint> pathDimsCons = pathDims.activePathConstraints();
        if (dimConstraintStack.isEmpty() && envDims.isEmpty() && pathDimsCons.isEmpty()) {
            return List.of();
        }
        List<DimConstraint> out = new ArrayList<>();
        for (List<DimConstraint> frame : dimConstraintStack) {
            out.addAll(frame);
        }
        if (!envDims.isEmpty()) {
            out.addAll(envDims);
        }
        if (!pathDimsCons.isEmpty()) {
            out.addAll(pathDimsCons);
        }
        return out;
    }

    EffectChecker effectChecker;
    boolean checkingEffects;
    AstFile file;
    private TypedModuleSummary builtSummary;
    private Map<AstNode, Integer> emittedCallableIds = Map.of();
    private Map<AstNode, BindingId> emittedDeclBindings = Map.of();

    final TypeVariance variance =
            new TypeVariance(
                    new TypeVariance.Lookup() {
                        @Override
                        public List<Type.TypeVar> typeParameters(TypeDescriptor node) {
                            return annotator.typeVarsOf(node);
                        }

                        @Override
                        public Type parentType(TypeDescriptor node, int index) {
                            return annotator.parentAnnotation(node, index);
                        }

                        @Override
                        public Type memberType(TypeDescriptor owner, TypeDescriptor.Member member) {
                            return varianceMemberType(owner, member);
                        }

                        @Override
                        public boolean isJavaMethodMut(Class<?> owner, Method method) {
                            return JavaEffectResolver.isJavaMethodMutForVariance(
                                    pass.hostEffects, owner, method);
                        }
                    });

    final TypeAlgebra algebra =
            new TypeAlgebra(
                    new TypeAlgebra.Env() {
                        @Override
                        public List<Type.TypeVar> typeParameters(TypeDescriptor node) {
                            return annotator.typeVarsOf(node);
                        }

                        @Override
                        public Type parentType(TypeDescriptor node, int index) {
                            return annotator.parentAnnotation(node, index);
                        }

                        @Override
                        public Type.Function samFunctionType(Type.JavaInstance java) {
                            return JavaTypeBridge.samFunctionType(java, effectChecker);
                        }

                        @Override
                        public boolean checkingEffects() {
                            return checkingEffects;
                        }

                        @Override
                        public boolean callableSatisfies(Type from, Type.Function target) {
                            return effectChecker == null
                                    || effectChecker.callableSatisfies(from, target);
                        }

                        @Override
                        public List<Type.Function> callableSignatures(Type from) {
                            return TypeChecker.this.callableSignatures(from);
                        }

                        @Override
                        public boolean isDeeplyImmutable(Type type) {
                            return TypeChecker.this.isDeeplyImmutable(type);
                        }

                        @Override
                        public boolean isSend(Type type) {
                            return modalKinds.isSend(type);
                        }

                        @Override
                        public boolean isSync(Type type) {
                            return modalKinds.isSync(type);
                        }

                        @Override
                        public List<DimConstraint> activeDimConstraints() {
                            return TypeChecker.this.activeDimConstraints();
                        }

                        @Override
                        public void derived(Type.Function from, Type.Function to) {
                            AstExpr.Fn literal = walk.functionLiterals.get(from);
                            if (literal != null) {
                                walk.functionLiterals.put(to, literal);
                            }
                        }

                        @Override
                        public boolean isBabbleParamCovariant(
                                TypeDescriptor node, int paramIndex, boolean readOnly) {
                            return variance.isBabbleParamCovariant(node, paramIndex, readOnly);
                        }

                        @Override
                        public boolean isJavaParamCovariant(
                                Class<?> raw, int paramIndex, boolean readOnly) {
                            return variance.isJavaParamCovariant(raw, paramIndex, readOnly);
                        }
                    });

    List<Type.Function> callableSignatures(Type from) {
        if (from instanceof Type.JavaMethod jm) {
            Map<TypeVariable<?>, Type> ownerEnv =
                    JavaTypeBridge.javaTypeEnv(jm.owner(), jm.typeArguments());
            Map<TypeVariable<?>, Capability> ownerCapEnv =
                    JavaCapabilityEnv.build(jm.owner(), jm.typeArgCapabilities());
            List<Method> methods = JavaTypes.methods(jm.owner(), jm.name());
            List<Type.Function> sigs = new ArrayList<>(methods.size());
            for (Method m : methods) {
                if (!JavaTypes.isAccessible(m.getDeclaringClass())
                        && JavaTypes.accessible(m) == null) {
                    continue;
                }
                TypeVariable<?>[] mTypeParams = m.getTypeParameters();
                Map<TypeVariable<?>, Type> mEnv = ownerEnv;
                List<Type.TypeVar> tvList = List.of();
                if (mTypeParams.length > 0) {
                    mEnv = new HashMap<>(ownerEnv);
                    tvList = new ArrayList<>(mTypeParams.length);
                    Type.SymbolId sym = new Type.SymbolId(m.toString());
                    for (int tIdx = 0; tIdx < mTypeParams.length; tIdx++) {
                        TypeVariable<?> tv = mTypeParams[tIdx];
                        Type.TypeVar btv = new Type.TypeVar(sym, tv.getName(), tIdx);
                        tvList.add(btv);
                        mEnv.put(tv, btv);
                    }
                }
                Type.Function raw = JavaTypeBridge.javaMethodFunctionType(m, mEnv);
                Capability retCap = JavaCapabilityEnv.capOf(m.getGenericReturnType(), ownerCapEnv);
                if (retCap == null) {
                    retCap = raw.returnCapability();
                }
                Type cappedRet =
                        JavaCapabilityEnv.applyCaps(
                                raw.result(), m.getGenericReturnType(), ownerCapEnv);
                sigs.add(
                        new Type.Function(
                                tvList,
                                raw.parameters(),
                                cappedRet,
                                retCap,
                                raw.effects(),
                                raw.forwardedEffectParams(),
                                Set.of()));
                if (m.isVarArgs() && !raw.parameters().isEmpty()) {
                    int last = raw.parameters().size() - 1;
                    List<Type.Parameter> vaParams = new ArrayList<>(raw.parameters());
                    Type elem = JavaTypeBridge.javaVarArgParamType(m, last, mEnv);
                    vaParams.set(
                            last,
                            new Type.Parameter(
                                    "p" + last,
                                    elem,
                                    false,
                                    false,
                                    true,
                                    false,
                                    false,
                                    false,
                                    false));
                    sigs.add(
                            new Type.Function(
                                    tvList,
                                    vaParams,
                                    cappedRet,
                                    retCap,
                                    raw.effects(),
                                    raw.forwardedEffectParams(),
                                    Set.of()));
                }
            }
            return sigs;
        }
        if (from instanceof Type.ClassValue cv) {
            TypeDescriptor node = cv.descriptor();
            if (node.isInterface()) {
                return List.of();
            }
            List<Type.TypeVar> classVars = annotator.typeVarsOf(node);
            int count = constructorCount(node);
            List<Type.Function> sigs = new ArrayList<>(count);
            for (int ctorIdx = 0; ctorIdx < count; ctorIdx++) {
                List<Type.Parameter> params = constructorParameters(node, ctorIdx);
                if (!cv.typeArguments().isEmpty()) {
                    Map<Type.TypeVar, Type> env = new HashMap<>();
                    for (int i = 0; i < cv.typeArguments().size() && i < classVars.size(); i++) {
                        env.put(classVars.get(i), cv.typeArguments().get(i));
                    }
                    List<Type.Parameter> subParams = new ArrayList<>(params.size());
                    for (Type.Parameter p : params) {
                        subParams.add(p.withType(algebra.substitute(p.type(), env)));
                    }
                    sigs.add(
                            new Type.Function(
                                    subParams, new Type.Instance(node, cv.typeArguments())));
                } else if (!classVars.isEmpty()) {
                    sigs.add(
                            new Type.Function(
                                    classVars,
                                    params,
                                    new Type.Instance(node, List.copyOf(classVars))));
                } else {
                    sigs.add(new Type.Function(params, new Type.Instance(node)));
                }
            }
            return sigs;
        }
        return null;
    }

    /**
     * A member's type as the variance analysis sees it: what is known so far, null for a member
     * still being typed (which it treats as invariant), never starting to type one in progress.
     */
    private Type varianceMemberType(TypeDescriptor owner, TypeDescriptor.Member member) {
        return memberType(owner, member, true);
    }

    /** Deep immutability and Send/Sync mode crossing (BIP027-I5, BIP043). */
    final ModalKindTable modalKinds =
            new ModalKindTable(
                    cls ->
                            effectChecker != null
                                    ? effectChecker.isJavaClassDeeplyImmutable(cls)
                                    : BuiltinAxioms.current().isDeeplyImmutable(cls),
                    this);

    boolean isDeeplyImmutable(Type type) {
        return modalKinds.isDeeplyImmutable(type);
    }

    boolean hasValueIdentity(Type type) {
        return modalKinds.hasValueIdentity(type);
    }

    boolean capturesEnclosing(TypeDescriptor desc) {
        TypeNode node = pass.typeNode(desc);
        Resolution res = pass.analysis.resolution();
        return res != null && node != null && node.ctx != null && !res.captured(node.ctx).isEmpty();
    }

    TypeChecker(BlockScopes pass) {
        this.pass = pass;
    }

    AstNode parent(AstNode node) {
        return pass.analysis.parent(node);
    }

    boolean hasDiagnosticIn(AstNode stmt) {
        return diagSink.hasDiagnosticIn(stmt);
    }

    Map<AstType, Type> annotations() {
        return annotator.annotations();
    }

    /**
     * Whether the walk is seeding a self-recursive function's result (operators on its provisional
     * result stay quiet).
     */
    boolean seedingRecursion() {
        return results.seedingRecursion();
    }

    /** The summaries of the session's earlier inputs and of the loaded modules. */
    ImportedSummaries imported() {
        if (imported == null) {
            imported = new ImportedSummaries(pass);
        }
        return imported;
    }

    /** The scope a name occurrence was recorded in, or null. */
    ScopeNode occurrenceScope(AstNode ctx) {
        return facts.occurrenceScope(ctx);
    }

    void setEnv(TypeEnv next) {
        this.walk.env = next;
    }

    boolean isCapturedReassigned(AstNode decl) {
        return facts.isCapturedReassigned(decl)
                || (pass.session != null && ScopeAnalysis.isVar(decl) && !inFile(decl));
    }

    TypedModuleSummary summary() {
        return builtSummary;
    }

    void run(AstFile file) {
        BuiltinAxioms.runWithCurrent(pass.hostEffects.builtinAxioms(), () -> runWithAxioms(file));
    }

    private void runWithAxioms(AstFile file) {
        this.file = file;
        this.verify = pass.hostEffects.verify();
        this.facts = FileFacts.collect(pass, file, this);
        this.diagSink.demoteDiagnostics.clear();
        this.needsReResolve = false;
        this.checkingEffects = false;
        this.effectModifiers = new EffectModifiers(pass, this);
        EffectHost effectHost = new TypeCheckerEffectHost(pass, this);
        this.effectChecker = new EffectChecker(effectHost);
        boolean captureAstOrigins = pass.loweringSink.wantsAstOrigin();
        JavaNullability.runWithContext(
                effectModifiers.localAxioms(),
                pass.hostEffects.bytecodeEffectAnalysis(),
                () -> {
                    if (callableTyper.demoteSamMemberFields()) {
                        pass.analysis.setResolution(new Resolver(pass).run());
                    }
                    slots.rank(file);
                    slots.converge(file);
                    effectModifiers.collectDeclarations(file);
                    TypedProgramTree inferredTree = emitTypedTree(file, captureAstOrigins);
                    // Fields have settled: record kinds can be cached while effects are inferred.
                    modalKinds.setCaching(true);
                    effectChecker.inferAll(inferredTree);
                    modalKinds.setCaching(false);
                    // The function types the slots hold now carry their inferred effects.
                    convergeWithEffects(file);
                    this.checkingEffects = true;
                    startNewPass();
                    diagSink.flushDemoteDiagnostics();
                    diag.walk(file);
                    diagSink.flushDemoteDiagnostics();
                    if (needsReResolve) {
                        pass.analysis.setResolution(new Resolver(pass).run());
                    }
                    publishResultType(file);
                    for (AstExpr.Fn function : walk.functions) {
                        callableTyper.checkResult(function);
                    }
                    members.checkInterfaces();
                    diag.checkMissingTypes(file);
                    reportSilentRecursiveResults();
                    TypedProgramTree finalTree = emitTypedTree(file, captureAstOrigins);
                    FieldInitAnalysis.run(finalTree, diag::warn, FieldInitAnalysis.InitSink.NOOP);
                    modalKinds.setCaching(true);
                    effectModifiers.validateForVerify(file, effectChecker.algebraic());
                    effectChecker.verify(finalTree);
                    modalKinds.setCaching(false);
                    diagSink.mergeEffectDiagnostics();
                    diag.runPostTypingAnalyzers(finalTree);
                    diagSink.publishTo(pass.analysis);
                    if (verify) {
                        verifyNoSilentErrors();
                        if (pass.analysis.typeDiagnostics().isEmpty()) {
                            CapabilityVerifier.verify(effectChecker, finalTree);
                        }
                    }
                    if (pass.analysis.typeDiagnostics().isEmpty()) {
                        LoweringAnalyzer.publish(createLoweringContext(finalTree));
                    }
                    publishTailCalls(finalTree);
                    if (pass.analysis.typeDiagnostics().isEmpty()
                            && pass.analysis.structuredErrors().isEmpty()) {
                        diagSink.publishPostTypingWarningsTo(pass.analysis);
                    }
                    this.builtSummary =
                            TypedModuleSummary.build(pass, this, new StaticRefs(pass, this));
                });
    }

    private TypedProgramTree emitTypedTree(AstFile file, boolean captureAstOrigins) {
        TypedProgramTree tree = TypedTreeEmitter.emit(pass, this, file, captureAstOrigins);
        walk.typedTree = tree;
        this.emittedCallableIds = walk.callableIds;
        this.emittedDeclBindings = walk.declBindings;
        pass.analysis.setTypedTree(tree);
        return tree;
    }

    private LoweringContext createLoweringContext(TypedProgramTree tree) {
        return new LoweringContext() {
            @Override
            public TypedProgramTree tree() {
                return tree;
            }

            @Override
            public LoweringSink sink() {
                return pass.loweringSink;
            }

            @Override
            public TypeAlgebra algebra() {
                return algebra;
            }

            @Override
            public Type memberType(TypeDescriptor owner, TypeDescriptor.Member member) {
                return TypeChecker.this.memberType(owner, member);
            }

            @Override
            public List<Type.TypeVar> typeVarsOf(TypeDescriptor node) {
                return annotator.typeVarsOf(node);
            }

            @Override
            public List<Type.Parameter> constructorParameters(TypeDescriptor node, int ctorIdx) {
                return TypeChecker.this.constructorParameters(node, ctorIdx);
            }

            @Override
            public boolean isDeeplyImmutable(Type type) {
                return TypeChecker.this.isDeeplyImmutable(type);
            }

            @Override
            public boolean hasValueIdentity(Type type) {
                return TypeChecker.this.hasValueIdentity(type);
            }

            @Override
            public Capability exprCapability(int nodeId) {
                return effectChecker != null ? effectChecker.capabilityOf(nodeId) : null;
            }

            @Override
            public boolean isNonCyclicModule(ModuleDescriptor mod) {
                return pass.analysis.isNonCyclicModule(mod);
            }

            @Override
            public boolean isNonCyclicNonDynamicTarget(ModuleDescriptor mod) {
                return pass.analysis.isNonCyclicNonDynamicTarget(mod);
            }

            @Override
            public void onTypeHierarchy(String typeId, LoweringTargets.TypeHierarchyInfo info) {
                tree.lowering().setTypeHierarchy(typeId, info);
                pass.analysis.hierarchy().setTypeHierarchy(typeId, info);
            }

            @Override
            public void finishTypeHierarchies() {
                if (pass.analysis.moduleInterface() != null) {
                    pass.analysis
                            .moduleInterface()
                            .setTypeHierarchies(pass.analysis.hierarchy().typeHierarchies());
                }
            }
        };
    }

    private void publishTailCalls(TypedProgramTree tree) {
        TailCalls.publish(
                tree,
                pass.loweringSink,
                effectChecker::inferredNothrow,
                effectChecker::loopNothrow,
                (msg, span) -> pass.analysis.typeDiagnostic(msg, span.line(), span.column()));
    }

    /**
     * A recursive function whose result failed with no diagnostic inside it has none: its result
     * only comes from its recursive calls, through a def they initialize.
     */
    private void reportSilentRecursiveResults() {
        for (AstExpr.Fn literal : walk.silentRecursiveResults) {
            if (!hasDiagnosticIn(literal)) {
                missingRecursiveType(literal);
            }
        }
    }

    /** {@code literal}'s type depends on itself: {@code Missing type: name (recursive)}. */
    void missingRecursiveType(AstExpr.Fn literal) {
        AstExpr.Def def = owningDef(literal);
        if (def != null) {
            warn("Missing type: " + def.name() + " (recursive)", def);
            walk.failedDefs.add(def);
        } else {
            warn("Missing type: function (recursive)", literal);
        }
    }

    /** How many more times effects may be re-inferred while the slots keep changing shape. */
    private static final int MAX_EFFECT_ROUNDS = 3;

    /**
     * Effects are inferred from the converged slot types, and the slots then converge again with
     * function types carrying those effects. When that second convergence changes a slot's shape (a
     * parameter inferred from a call site only once its callee's effects are known), the effects
     * were inferred from types that no longer hold: infer them again, until the shapes stop
     * changing.
     */
    private void convergeWithEffects(AstFile file) {
        Map<AstNode, Type> inferredFrom = slotShapes();
        slots.converge(file);
        for (int round = 0; ; round++) {
            Map<AstNode, Type> shapes = slotShapes();
            if (sameSlotShapes(inferredFrom, shapes)) {
                return;
            }
            inferredFrom = shapes;
            TypedProgramTree roundTree = emitTypedTree(file, pass.loweringSink.wantsAstOrigin());
            modalKinds.setCaching(true);
            effectChecker.inferAll(roundTree);
            modalKinds.setCaching(false);
            if (round == MAX_EFFECT_ROUNDS) {
                // Effects are inferred from the last shapes, whatever happens next: the final
                // walk and verify check those, never effects from shapes that no longer hold.
                return;
            }
            slots.converge(file);
        }
    }

    private static boolean sameSlotShapes(Map<AstNode, Type> a, Map<AstNode, Type> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (Map.Entry<AstNode, Type> entry : a.entrySet()) {
            if (!Objects.equals(b.get(entry.getKey()), entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private Map<AstNode, Type> slotShapes() {
        Map<AstNode, Type> shapes = new IdentityHashMap<>();
        for (int kind :
                new int[] {SlotInference.DEFS, SlotInference.MEMBERS, SlotInference.PARAMS}) {
            for (Map.Entry<AstNode, Type> e : slots.inferredSnapshot(kind).entrySet()) {
                shapes.put(e.getKey(), shape(e.getValue()));
            }
        }
        // The converged results of self-recursive functions are slots too.
        slots.results()
                .forEach(
                        (literal, result) ->
                                shapes.put(literal, result != null ? shape(result) : Type.ERROR));
        return shapes;
    }

    /** A type without effects and parameter modifiers: what the effects are inferred from. */
    private static Type shape(Type t) {
        return Type.mapTypes(
                t,
                x -> {
                    if (x instanceof Type.Function f) {
                        List<Type.Parameter> ps = new ArrayList<>();
                        for (Type.Parameter q : f.parameters()) {
                            ps.add(new Type.Parameter(q.name(), shape(q.type()), q.optional()));
                        }
                        return new Type.Function(f.typeParameters(), ps, shape(f.result()));
                    }
                    return null;
                });
    }

    /** {@code babble.verify}: also check the type checker's own invariants. */
    private boolean verify;

    /**
     * {@link Type#ERROR} relates to every type, so it is only sound next to a diagnostic: a program
     * the analysis accepts must have no expression typed {@code ERROR}, else whatever flows through
     * it goes unchecked. {@code super} is the exception: never a value, only the receiver of a
     * super call, which {@link BlockScopes} enforces.
     */
    private void verifyNoSilentErrors() {
        if (!pass.analysis.typeDiagnostics().isEmpty()) {
            return;
        }
        if (!walk.contextMismatches.isEmpty()) {
            throw new IllegalStateException(
                    "Internal error: a cached type used where it does not fit, unreported: "
                            + walk.contextMismatches.getFirst());
        }
        for (Map.Entry<AstNode, Type> e : walk.types.entrySet()) {
            AstNode ctx = e.getKey();
            if (Type.anyMatch(e.getValue(), t -> t == Type.ERROR)
                    && inFile(ctx)
                    && !(ctx instanceof AstExpr.Super)) {
                throw new IllegalStateException(
                        "Internal error: "
                                + AstText.compact(ctx)
                                + " typed "
                                + e.getValue()
                                + " without a diagnostic at line "
                                + ctx.line());
            }
        }
    }

    /**
     * The type of the file's last statement, for {@code :type} in the interactive mode (BIP004 §9).
     */
    private void publishResultType(AstFile file) {
        List<AstExpr> statements = file.expressions();
        if (!statements.isEmpty()) {
            Type last = walk.types.get(statements.getLast());
            if (last != null && last != Type.ERROR) {
                pass.analysis.setResultType(TypeDisplay.display(last));
            }
        }
    }

    private void startNewPass() {
        this.walk = new TypingPass();
        pathDims.resetForWalk();
        annotator.clear();
        results.clear();
        callSolver.reset();
        matchTyper.reset();
        diagSink.clearWalkDiagnostics();
    }

    AstExpr.Fn enclosingFunction(AstNode ctx) {
        for (AstNode p = parent(ctx); p != null; p = parent(p)) {
            if (p instanceof AstExpr.Fn function) {
                return function;
            }
        }
        return null;
    }

    void warn(String message, AstNode at) {
        diag.warn(message, at);
    }

    void analysisWarn(String message, AstNode at) {
        diag.analysisWarn(message, at);
    }

    boolean inFile(AstNode ctx) {
        return diag.inFile(ctx);
    }

    static ScopeNode callableScope(ScopeNode scope) {
        ScopeNode s = scope;
        while (s != null && s.kind == ScopeNode.Kind.BLOCK) {
            s = s.parent;
        }
        return s;
    }

    // ---------------------------------------------------------------- scopes and names

    /** Whether a construct is part of what this pass analysed, rather than of an imported file. */
    boolean isLocal(AstNode ctx) {
        return ctx != null && enclosingScope(ctx) != null;
    }

    /** The scope of a construct this pass analysed; asking for any other is an internal error. */
    ScopeNode scopeOf(AstNode ctx) {
        ScopeNode scope = enclosingScope(ctx);
        if (scope == null) {
            throw new IllegalStateException("No scope for " + AstText.compact(ctx));
        }
        return scope;
    }

    /**
     * The innermost scope enclosing {@code ctx} in this pass or the session's earlier inputs, or
     * null for a construct of an imported file.
     */
    private ScopeNode enclosingScope(AstNode ctx) {
        for (AstNode p = ctx; p != null; p = parent(p)) {
            ScopeNode scope = pass.scopeNodes.get(p);
            if (scope == null && pass.session != null) {
                scope = pass.session.scopeNodes.get(p);
            }
            if (scope != null) {
                return scope;
            }
        }
        return null;
    }

    /** Whether {@code name} is a host binding currently seeded in {@code ENGINE_SCOPE}. */
    boolean isHostBinding(String name) {
        return pass.hostEffects.hostBindings().contains(name);
    }

    /**
     * Finds the scoped Babble-name axiom ({@code axiom foo: fn ...} or {@code axiom foo: T}) in
     * {@code scope} or an enclosing scope, stopping if a closer lexical declaration shadows it.
     */
    AstExpr.Axiom resolveBabbleAxiomNode(String name, ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            AstExpr.Axiom ax = s.babbleAxioms.get(name);
            if (ax != null) {
                return ax;
            }
            if (s.names.containsKey(name)) {
                return null;
            }
        }
        return null;
    }

    /**
     * Resolves a scoped Babble-name axiom ({@code axiom foo: fn ...} or {@code axiom foo: T}) in
     * {@code scope} or an enclosing scope.
     */
    Type resolveBabbleAxiom(String name, ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            AstExpr.Axiom ax = s.babbleAxioms.get(name);
            if (ax != null) {
                return parseBabbleAxiom(ax, s, false);
            }
            if (s.names.containsKey(name)) {
                return null;
            }
        }
        return null;
    }

    Type parseBabbleAxiom(AstExpr.Axiom ctx, ScopeNode scope, boolean reportErrors) {
        boolean isWasm = AxiomParser.isWasmImportAxiom(ctx);
        if (!AxiomParser.isBabbleNameAxiom(ctx) && !isWasm) {
            return null;
        }
        if (!reportErrors && walk.babbleAxiomTypes.containsKey(ctx)) {
            return walk.babbleAxiomTypes.get(ctx);
        }
        if (AxiomParser.isBabbleValueAxiom(ctx)) {
            if (ctx.isExport() || !ctx.typeParams().isEmpty()) {
                walk.babbleAxiomTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
            AstAxiom.AxiomType.Value avt = (AstAxiom.AxiomType.Value) ctx.axiomType();
            Type valType = annotator.axiomValueAnnotation(avt, scope);
            if (valType == null) {
                valType = Type.ERROR;
            }
            Capability valCap =
                    valType == Type.ERROR || isDeeplyImmutable(valType)
                            ? Capability.CONST_SHARED
                            : annotator.resolveCapOrReport(
                                    ScopeAnalysis.capPrefixOf(avt.type()),
                                    Capability.Position.STORED,
                                    avt);
            walk.declaredCapabilities.put(ctx, valCap);
            walk.babbleAxiomTypes.put(ctx, valType);
            return valType;
        }
        AxiomParser.ErrorSink sink = reportErrors ? this::warn : (msg, at) -> {};
        Type.Function fn =
                AxiomParser.parseBabbleAxiomFunction(
                        ctx, t -> annotator.annotation(t, scope), sink);
        if (fn != null) {
            walk.babbleAxiomTypes.put(ctx, fn);
            if (isWasm) {
                AxiomBuiltinParser.recordWasmImportSpec(
                        ctx, fn, pass.analysis.lowering(), this::warn);
            }
        }
        return fn;
    }

    Type resolveWasmNamespace(ScopeNode scope) {
        return AxiomBuiltinParser.resolveWasmNamespace(
                scope, (ax, s) -> parseBabbleAxiom(ax, s, false));
    }

    /**
     * What a name refers to from a scope: a def or parameter declaration, or null for a name the
     * analysis doesn't know (the script's bindings and the implicits).
     */
    static Object resolveName(AstNode occurrence, String name, ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            AstNode declaration = s.names.get(name);
            if (declaration != null
                    && !(occurrence != null
                            && ScopeAnalysis.isParamDecl(declaration)
                            && notBoundYet(occurrence, s, declaration))) {
                return declaration;
            }
        }
        return null;
    }

    /** A parameter default doesn't see the parameters from its own onwards (as in Resolver). */
    static boolean notBoundYet(AstNode occurrence, ScopeNode scope, AstNode declaration) {
        List<? extends AstNode> parameters;
        if (scope.owner instanceof AstExpr.ClassDef cls) {
            parameters = cls.params();
        } else if (scope.owner instanceof AstExpr.Fn fn) {
            parameters = fn.params();
        } else if (scope.owner instanceof AstExpr.Init init) {
            parameters = init.params();
        } else {
            return false;
        }
        int declIndex = parameters.indexOf(declaration);
        if (declIndex < 0) {
            return false;
        }
        SourceSpan occSpan = occurrence.span();
        for (int i = 0; i <= declIndex; i++) {
            AstNode param = parameters.get(i);
            if (param == occurrence) {
                return true;
            }
            if (spanMayContain(param.span(), occSpan)
                    && containsWithoutCrossingFn(param, occurrence)) {
                return true;
            }
        }
        return false;
    }

    private static boolean spanMayContain(SourceSpan outer, SourceSpan inner) {
        if (outer == null || inner == null || !outer.hasLocation() || !inner.hasLocation()) {
            return true;
        }
        if (inner.line() < outer.line() || inner.line() > outer.endLine()) {
            return false;
        }
        if (inner.line() == outer.line() && inner.column() < outer.column()) {
            return false;
        }
        return inner.line() != outer.endLine() || inner.column() <= outer.endColumn();
    }

    private static boolean containsWithoutCrossingFn(AstNode root, AstNode target) {
        boolean[] found = new boolean[1];
        AstWalk.forEachChild(
                root,
                child -> {
                    if (found[0]) {
                        return;
                    }
                    if (child == target) {
                        found[0] = true;
                        return;
                    }
                    if (!(child instanceof AstExpr.Fn)
                            && containsWithoutCrossingFn(child, target)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }

    /** The type of a def or parameter: its annotation or its inferred type (T8). */
    Type typeOfDeclaration(AstNode declaration) {
        if (!isLocal(declaration)) {
            return Type.ERROR;
        }
        if (!inFile(declaration) && pass.session != null) {
            Type frozen = pass.session.declarationTypes.get(declaration);
            if (frozen != null) {
                return frozen;
            }
        }
        if (declaration instanceof AstExpr.Def def && def.typeAnnotation() != null) {
            Type declared = annotator.declaredType(def);
            walk.declarationTypes.put(declaration, declared);
            return declared;
        }
        if (ScopeAnalysis.isParamDecl(declaration)
                && ScopeAnalysis.paramType(declaration) != null) {
            Type declared;
            if (ScopeAnalysis.isParamRest(declaration)) {
                QualType qt =
                        annotator.qualAnnotation(
                                ScopeAnalysis.paramType(declaration),
                                scopeOf(declaration),
                                Capability.Position.PARAM);
                declared = qt.type();
                if (declared instanceof Type.TypeVar tv && tv.isVariadic()) {
                    Capability elemCap =
                            qt.capability().isMut()
                                    ? Capability.MUT_SHARED
                                    : qt.capability().isBorrowed()
                                            ? Capability.CONST_BORROWED
                                            : Capability.CONST_SHARED;
                    declared = new Type.Tuple(List.of(new Type.TupleElem(tv, elemCap, true)));
                } else if (declared != Type.ERROR) {
                    if (ScopeAnalysis.isParamRestNullable(declaration)) {
                        declared = Type.nullable(declared);
                    }
                    Capability storedElemCap =
                            qt.capability().isMut()
                                    ? Capability.MUT_SHARED
                                    : Capability.CONST_SHARED;
                    declared =
                            new Type.JavaInstance(
                                    Iterable.class, List.of(declared), List.of(storedElemCap));
                }
            } else {
                declared = annotator.declaredType(declaration);
                if (declaration instanceof AstExpr.Param
                        && ownerOfParam(declaration) instanceof AstExpr.Fn fnLit) {
                    declared = pathDims.instantiateBodyParams(fnLit, declared);
                }
            }
            walk.declarationTypes.put(declaration, declared);
            return declared;
        }
        if (declaration instanceof AstExpr.Def def) {
            AstExpr.Fn literal = CallableTyper.unwrapFunctionLiteral(def.value());
            if (literal != null && results.isInferring(literal)) {
                return recursiveSignature(literal);
            }
        }
        Type cached = walk.declarationTypes.get(declaration);
        if (cached != null) {
            return cached;
        }
        if (ScopeAnalysis.isParamDecl(declaration)) {
            slots.read(SlotInference.PARAMS, declaration);
            Type inferredParam = slots.inferredType(SlotInference.PARAMS, declaration);
            if (inferredParam != null
                    && callableTyper.isInferrableCallable(ownerOfParam(declaration))) {
                walk.declarationTypes.put(declaration, inferredParam);
                return inferredParam;
            }
        }
        slots.read(SlotInference.DEFS, declaration);
        Type inferredDef = slots.inferredType(SlotInference.DEFS, declaration);
        if (inferredDef != null
                && !(declaration instanceof AstExpr.Def def
                        && !def.isVar()
                        && (CallableTyper.unwrapFunctionLiteral(def.value()) != null
                                || def.value() instanceof AstExpr.Overload))) {
            return inferredDef;
        }
        if (!walk.inProgress.add(declaration)) {
            if (declaration instanceof AstExpr.Def def && def.typeAnnotation() == null) {
                AstExpr.Fn literal = CallableTyper.unwrapFunctionLiteral(def.value());
                if (literal != null) {
                    if (results.isInferring(literal)) {
                        return recursiveSignature(literal);
                    }
                    Type litCached = walk.types.get(literal);
                    if (litCached != null) {
                        return litCached;
                    }
                }
                if (def.value() instanceof AstExpr.Overload ov) {
                    Type ovCached = walk.types.get(ov);
                    if (ovCached != null) {
                        return ovCached;
                    }
                }
                warn("Missing type: " + def.name() + " (recursive)", def);
                walk.failedDefs.add(def);
            }
            return Type.ERROR;
        }
        try {
            Type type = Type.ERROR;
            if (declaration instanceof AstExpr.Def def) {
                if (def.value() != null) {
                    AstExpr.Fn literal = CallableTyper.unwrapFunctionLiteral(def.value());
                    if (literal != null && results.isInferring(literal)) {
                        return recursiveSignature(literal);
                    }
                    Type valueType = synth(def.value());
                    if (valueType == Type.NOTHING) {
                        // Never bound (its value never yields one): every read of it is dead
                        // code, of type nothing; not recorded, so lowering sees no slot type.
                        return Type.NOTHING;
                    }
                    type =
                            (def.isVar() || isReassigned(def))
                                    ? DimRefinementAlgebra.stripRefinementsForMutableVar(
                                            Type.unrefined(inferred(valueType)))
                                    : inferred(valueType);
                }
            } else if (ScopeAnalysis.isParamDecl(declaration)
                    && ScopeAnalysis.paramDefault(declaration) != null) {
                Type valueType = synth(ScopeAnalysis.paramDefault(declaration));
                if (valueType != Type.NULL && !isUnresolved(valueType)) {
                    type = valueType;
                }
            }
            if (type != Type.ERROR) {
                walk.declarationTypes.put(declaration, type);
            }
            return type;
        } finally {
            walk.inProgress.remove(declaration);
        }
    }

    /** An inferred result type: nothing cannot be stored as a value type. */
    Type inferred(Type type) {
        return type == Type.NOTHING ? Type.ERROR : type;
    }

    // ---------------------------------------------------------------- expressions

    Type synth(AstNode ctx) {
        return type(ctx, null, Role.VALUE);
    }

    Type synth(AstNode ctx, Role role) {
        return type(ctx, null, role);
    }

    Type check(AstNode ctx, Type expected) {
        return check(ctx, expected, false);
    }

    Type checkBorrow(AstNode ctx, Type expected) {
        return check(ctx, expected, true);
    }

    private Type check(AstNode ctx, Type expected, boolean borrowExpected) {
        return type(ctx, expected, Role.VALUE, borrowExpected);
    }

    /** Types {@code ctx} using {@code hint} only as an unverified contextual inference hint. */
    Type synthWithHint(AstNode ctx, Type hint) {
        Type cached = ctx != null && isLocal(ctx) ? walk.types.get(ctx) : null;
        return cached != null ? cached : type(ctx, hint, Role.VALUE);
    }

    Type stmt(AstNode ctx) {
        return type(ctx, null, Role.STATEMENT);
    }

    Type type(AstNode ctx, Type expected, Role role) {
        return type(ctx, expected, role, false);
    }

    Type type(AstNode ctx, Type expected, Role role, boolean borrowExpected) {
        if (ctx == null || !isLocal(ctx)) {
            return Type.ERROR;
        }
        Type cached = walk.types.get(ctx);
        if (cached != null) {
            if (verify
                    && checkingEffects
                    && ctx instanceof AstExpr.Fn
                    && expected != null
                    && expected != Type.ERROR
                    && !Objects.equals(walk.literalContexts.get(ctx), expected)
                    && !algebra.assignable(cached, expected)) {
                walk.contextMismatches.add(
                        AstText.compact(ctx)
                                + ": "
                                + cached
                                + " for "
                                + expected
                                + " at line "
                                + ctx.line());
            }
            return cached;
        }
        if (!walk.inProgress.add(ctx)) {
            if (ctx instanceof AstExpr.Fn literal) {
                if (results.isInferring(literal)) {
                    return recursiveSignature(literal);
                }
                // Typing its own defaults (this.g("s") in g's default): a literal whose result
                // and parameters are all known already has its signature; otherwise its
                // signature depends on the default being typed, a cycle.
                if (literal.returnType() != null) {
                    Type.Function declared = declaredSignature(literal);
                    if (declared.parameters().stream().noneMatch(p -> p.type() == Type.ERROR)) {
                        return declared;
                    }
                }
                missingRecursiveType(literal);
            } else if (ctx instanceof AstExpr.Overload overload) {
                // An alternative's default uses the overload set being typed: a cycle.
                AstExpr.Def def = owningDefExpr(overload);
                warn(
                        "Missing type: " + (def != null ? def.name() : "overload") + " (recursive)",
                        def != null ? def : overload);
            }
            return Type.ERROR;
        }
        try {
            if (verify && ctx instanceof AstExpr.Fn) {
                walk.literalContexts.put(ctx, expected);
            }
            Type type =
                    ctx instanceof AstExpr expr
                            ? typer.typeOf(
                                    expr,
                                    expected != Type.ERROR ? expected : null,
                                    role,
                                    borrowExpected)
                            : Type.ERROR;
            if (type == null) {
                type = Type.ERROR;
            }
            walk.types.put(ctx, type);
            return type;
        } finally {
            walk.inProgress.remove(ctx);
        }
    }

    private Type.Function recordFunctionLiteral(Type.Function fn, AstExpr.Fn literal) {
        if (inFile(literal)) {
            walk.functionLiterals.put(fn, literal);
        }
        return fn;
    }

    /** The type of a function literal: its parameters and annotated or inferred result. */
    Type.Function signature(AstExpr.Fn literal, Type expected) {
        callableTyper.applyContextualType(literal, expected);
        pathDims.pushDepFnParams();
        List<Type.Parameter> params;
        Type result;
        Capability retCap;
        try {
            params = callableTyper.functionParameters(literal);
            callableTyper.typeDefaultValues(literal);
            if (literal.returnType() != null) {
                QualType qt =
                        annotator.qualAnnotation(
                                literal.returnType(), scopeOf(literal), Capability.Position.RETURN);
                result = qt.type();
                retCap = qt.capability();
            } else if (results.isInferring(literal)) {
                Type provisional = results.frame(literal).provisional;
                if (provisional == null) {
                    return recursiveSignature(literal);
                }
                result = provisional;
                retCap = inferredReturnCapability(literal, result);
            } else {
                result = callableTyper.inferFunctionResult(literal);
                retCap = inferredReturnCapability(literal, result);
            }
        } finally {
            pathDims.popDepFnParams();
        }
        List<Type.TypeVar> tparams = effectiveTypeParams(literal);
        return recordFunctionLiteral(
                new Type.Function(
                        tparams,
                        params,
                        result,
                        retCap,
                        literalEffectSet(literal),
                        TypeAnnotations.resolveForwardedParams(literal.effects(), params),
                        annotator.resolveCapturedCallings(literal.effects(), params).keySet(),
                        annotator.dimConstraintsOf(literal)),
                literal);
    }

    private Capability inferredReturnCapability(AstExpr.Fn literal, Type result) {
        if (isDeeplyImmutable(result)) {
            return Capability.CONST_SHARED;
        }
        CallableSummary summary = visibleSummaryOf(literal);
        if (summary != null && summary.returnCapability() != null) {
            return summary.returnCapability();
        }
        return Capability.CONST_BORROWED;
    }

    /**
     * The signature of a literal with an annotated result, from its parameters and annotation
     * alone, without typing its default values or body.
     */
    private Type.Function declaredSignature(AstExpr.Fn literal) {
        pathDims.pushDepFnParams();
        List<Type.Parameter> params;
        QualType qt;
        try {
            params = callableTyper.functionParameters(literal);
            qt =
                    annotator.qualAnnotation(
                            literal.returnType(), scopeOf(literal), Capability.Position.RETURN);
        } finally {
            pathDims.popDepFnParams();
        }
        return recordFunctionLiteral(
                new Type.Function(
                        effectiveTypeParams(literal),
                        params,
                        qt.type(),
                        qt.capability(),
                        literalEffectSet(literal),
                        TypeAnnotations.resolveForwardedParams(literal.effects(), params),
                        annotator.resolveCapturedCallings(literal.effects(), params).keySet(),
                        annotator.dimConstraintsOf(literal)),
                literal);
    }

    private List<Type.TypeVar> effectiveTypeParams(AstExpr.Fn literal) {
        List<Type.TypeVar> declared = annotator.typeVarsOf(literal);
        if (!declared.isEmpty()) {
            return declared;
        }
        return walk.contextualTypeParams.getOrDefault(literal, List.of());
    }

    Type.Function recursiveSignature(AstExpr.Fn literal) {
        List<Type.TypeVar> tparams = effectiveTypeParams(literal);
        List<Type.Parameter> params = callableTyper.functionParameters(literal);
        EffectSet effs = literalEffectSet(literal);
        Set<Integer> forwarded = TypeAnnotations.resolveForwardedParams(literal.effects(), params);
        Set<String> captured =
                annotator.resolveCapturedCallings(literal.effects(), params).keySet();
        Capability retCap =
                literal.returnType() != null
                        ? annotator
                                .qualAnnotation(
                                        literal.returnType(),
                                        scopeOf(literal),
                                        Capability.Position.RETURN)
                                .capability()
                        : (effs.uniqueResult() ? Capability.MUT_UNIQUE : Capability.CONST_BORROWED);
        ResultInference.Frame frame = results.frame(literal);
        if (frame != null && frame.provisional != null) {
            return recordFunctionLiteral(
                    new Type.Function(
                            tparams, params, frame.provisional, retCap, effs, forwarded, captured),
                    literal);
        }
        if (results.isInnermost(literal)) {
            frame.recursive = true;
            Type result = slots.result(literal);
            if (result == null) {
                result = Type.NOTHING;
            }
            return recordFunctionLiteral(
                    new Type.Function(tparams, params, result, retCap, effs, forwarded, captured),
                    literal);
        }
        for (AstExpr.Fn fn : results.through(literal)) {
            AstExpr.Def def = owningDef(fn);
            if (def != null) {
                warn("Missing type: " + def.name() + " (recursive)", def);
                walk.failedDefs.add(def);
            } else {
                warn("Missing type: function (recursive)", fn);
            }
        }
        return recordFunctionLiteral(
                new Type.Function(tparams, params, Type.ERROR, retCap, effs, forwarded, captured),
                literal);
    }

    CallableSummary visibleSummaryOf(AstExpr.Fn literal) {
        if (literal == null) {
            return null;
        }
        if (effectChecker != null) {
            Integer cid = emittedCallableIds.get(literal);
            if (cid != null) {
                CallableSummary s = effectChecker.visibleSummary(cid);
                if (s != null) {
                    return s;
                }
            }
        }
        if (!inFile(literal) && pass.session != null) {
            return pass.session.callableSummaries.get(literal);
        }
        return null;
    }

    int emittedCallableIdOf(AstNode ctx) {
        return ctx == null ? -1 : emittedCallableIds.getOrDefault(ctx, -1);
    }

    TypedModuleSummary.CallableEffectTemplate buildCallableTemplate(
            AstExpr.Fn literal, Type.Function fnType) {
        if (effectChecker == null || literal == null) {
            return null;
        }
        Integer cid = emittedCallableIds.get(literal);
        return cid != null ? effectChecker.buildCallableTemplate(cid, fnType) : null;
    }

    Map<AstNode, CallableSummary> committedCallableSummaries() {
        Map<AstNode, CallableSummary> out = new IdentityHashMap<>();
        if (pass.session != null) {
            out.putAll(pass.session.callableSummaries);
        }
        if (effectChecker != null) {
            for (Map.Entry<AstNode, Integer> e : emittedCallableIds.entrySet()) {
                CallableSummary s = effectChecker.visibleSummary(e.getValue());
                if (s != null) {
                    out.put(e.getKey(), s);
                }
            }
        }
        return out;
    }

    /** The capability importers read the file-scope definition {@code decl} with, or null. */
    Capability exportCapability(AstNode decl) {
        BindingId binding = emittedDeclBindings.get(decl);
        return binding != null && effectChecker != null
                ? effectChecker.exportCapability(binding)
                : null;
    }

    Map<AstNode, Capability> committedDeclarationCapabilities() {
        Map<AstNode, Capability> out = new IdentityHashMap<>();
        if (pass.session != null) {
            out.putAll(pass.session.declarationCapabilities);
        }
        if (effectChecker != null) {
            for (Map.Entry<AstNode, BindingId> e : emittedDeclBindings.entrySet()) {
                Capability c = effectChecker.bindingCapabilities.get(e.getValue());
                if (c != null) {
                    out.put(
                            e.getKey(),
                            c.isUnique()
                                    ? (c.isConst()
                                            ? Capability.CONST_SHARED
                                            : Capability.MUT_SHARED)
                                    : c);
                }
            }
        }
        return out;
    }

    private EffectSet literalEffectSet(AstExpr.Fn literal) {
        if (effectModifiers == null) {
            return EffectSet.EMPTY;
        }
        CallableSummary summary = visibleSummaryOf(literal);
        if (summary != null) {
            return summary.effects();
        }
        return effectModifiers.parseFunctionPrefix(literal, checkingEffects).toEffectSet();
    }

    AstExpr.Def owningDef(AstExpr.Fn literal) {
        return owningDefExpr(literal);
    }

    AstExpr.Def owningDefExpr(AstNode expr) {
        AstNode child = expr;
        while (parent(child) instanceof AstExpr.Block block && block.expressions().size() == 1) {
            child = block;
        }
        return parent(child) instanceof AstExpr.Def def && ScopeAnalysis.isDefValue(def, child)
                ? def
                : null;
    }

    AstNode ownerOfParam(AstNode parameter) {
        return parent(parameter);
    }

    void subsumes(AstNode site, Type actual, Type expected) {
        callableTyper.subsumes(site, actual, expected);
    }

    void subsumes(AstNode site, AstNode target, Type actual, Type expected) {
        callableTyper.subsumes(site, target, actual, expected);
    }

    void subsumesBorrow(AstNode site, Type actual, Type expected) {
        callableTyper.subsumesBorrow(site, actual, expected);
    }

    void subsumesBorrow(AstNode site, AstNode target, Type actual, Type expected) {
        callableTyper.subsumesBorrow(site, target, actual, expected);
    }

    void coerce(AstNode site, Type actual, Type target) {
        callableTyper.coerce(site, actual, target);
    }

    void reportTypeMismatch(Type actual, Type expected, AstNode at) {
        callableTyper.reportTypeMismatch(actual, expected, at);
    }

    // ---------------------------------------------------------------- members

    /** A member's annotation, method signature, or inferred type. */
    Type memberType(TypeDescriptor owner, TypeDescriptor.Member member) {
        return memberType(owner, member, false);
    }

    Type memberType(TypeNode owner, TypeNode.Member member) {
        return memberType(owner != null ? owner.descriptor : null, member.descriptor, false);
    }

    /**
     * {@code probe} (the variance analysis, which asks while members are being typed): never
     * re-enters a member being typed, answering null for it (treated as invariant), and reads an
     * inferred member's slot without registering a dependency on it; a method or overload set not
     * typed yet is still typed, as when it is used.
     */
    Type memberType(TypeDescriptor owner, TypeDescriptor.Member memberDesc, boolean probe) {
        if (owner != null && owner.isEnum()) {
            Type builtin = EnumChecker.builtinEnumMemberType(this, owner, memberDesc);
            if (builtin != null) {
                return builtin;
            }
        }
        TypeNode ownerNode = pass.typeNode(owner);
        TypeNode.Member member = null;
        if (ownerNode != null) {
            TypeNode.Member m = ownerNode.members.get(memberDesc.name);
            if (m != null && m.descriptor == memberDesc) {
                member = m;
            } else {
                TypeNode.Member sm = ownerNode.statics.get(memberDesc.name);
                if (sm != null && sm.descriptor == memberDesc) {
                    member = sm;
                }
            }
        }
        if (member == null || !isLocal(member.declaration)) {
            Type importedType =
                    owner != null ? imported().memberType(owner, memberDesc.name) : null;
            return importedType != null ? importedType : Type.ERROR;
        }
        if (!inFile(member.declaration) && pass.session != null) {
            Type frozen = pass.session.memberTypes.get(member.declaration);
            if (frozen != null) {
                return frozen;
            }
        }
        Type declared = annotator.declaredType(member.declaration);
        if (declared != null) {
            if (member.declaration instanceof AstExpr.Def defCtx
                    && defCtx.typeAnnotation() != null
                    && member.descriptor != null) {
                QualType qt =
                        annotator.qualAnnotation(
                                defCtx.typeAnnotation(),
                                scopeOf(defCtx),
                                Capability.Position.STORED);
                member.descriptor.capability = qt.capability();
            }
            return declared;
        }
        if (ScopeAnalysis.isParamDecl(member.declaration)) {
            return typeOfDeclaration(member.declaration);
        }
        if (member.function != null) {
            Type ready = walk.types.get(member.function);
            if (ready != null) {
                return ready;
            }
            boolean inProgressNow =
                    walk.inProgress.contains(member.declaration)
                            || walk.inProgress.contains(member.function);
            return probe && inProgressNow ? null : synth(member.function);
        }
        if (member.isOverload()
                && member.declaration instanceof AstExpr.Def def
                && def.value() instanceof AstExpr.Overload ov) {
            Type ready = walk.types.get(ov);
            if (ready != null) {
                return ready;
            }
            return probe && (walk.inProgress.contains(def) || walk.inProgress.contains(ov))
                    ? null
                    : synth(ov);
        }
        if (member.declaration instanceof AstExpr.Def def) {
            if (probe) {
                return slots.inferredType(SlotInference.MEMBERS, def);
            }
            slots.read(SlotInference.MEMBERS, def);
            Type inferred = slots.inferredType(SlotInference.MEMBERS, def);
            if (inferred != null) {
                return inferred;
            }
            if (!walk.inProgress.add(def)) {
                warn("Missing type: " + def.name() + " (recursive)", def);
                walk.failedDefs.add(def);
                return Type.ERROR;
            }
            try {
                if (def.value() == null) {
                    return Type.NULL;
                }
                Type value = synth(def.value());
                return value == Type.NOTHING ? Type.ERROR : value;
            } finally {
                walk.inProgress.remove(def);
            }
        }
        return Type.ERROR;
    }

    // ---------------------------------------------------------------- calls

    List<? extends AstNode> parameterDecls(Type.Function fn) {
        AstExpr.Fn lit = walk.functionLiterals.get(fn);
        return lit != null ? lit.params() : null;
    }

    int constructorCount(TypeDescriptor node) {
        if (node == null) {
            return 0;
        }
        if (!node.constructors.isEmpty()) {
            return node.constructors.size();
        }
        List<TypedModuleSummary.ConstructorSignature> sigs = imported().constructorSignatures(node);
        if (sigs != null && !sigs.isEmpty()) {
            return sigs.size();
        }
        return 1;
    }

    boolean constructorIsPrivate(TypeDescriptor node, int ctorIndex) {
        if (node == null || ctorIndex < 0) {
            return false;
        }
        if (ctorIndex < node.constructors.size()) {
            return node.constructors.get(ctorIndex).isPrivate;
        }
        List<TypedModuleSummary.ConstructorSignature> sigs = imported().constructorSignatures(node);
        if (sigs != null && ctorIndex < sigs.size()) {
            return sigs.get(ctorIndex).isPrivate();
        }
        return false;
    }

    /** Parameters of constructor {@code ctorIndex} of {@code node} ({@code BIP040}). */
    List<Type.Parameter> constructorParameters(TypeDescriptor node, int ctorIndex) {
        return callSolver.constructors().constructorParameters(node, ctorIndex);
    }

    Type.Function constructorFunctionType(
            TypeDescriptor node,
            int ctorIndex,
            List<Type.TypeVar> classVars,
            List<Type> explicitTypeArgs) {
        return callSolver
                .constructors()
                .constructorFunctionType(node, ctorIndex, classVars, explicitTypeArgs);
    }

    void checkConstructorOverloadConflicts(TypeNode node) {
        callSolver.constructors().checkConstructorOverloadConflicts(node);
    }

    Type parameterType(AstNode parameter, ScopeNode scope) {
        AstType paramType = ScopeAnalysis.paramType(parameter);
        if (paramType != null) {
            boolean storedParam = false;
            if (parameter instanceof AstExpr.ClassParam cp) {
                storedParam =
                        cp.hasBinding()
                                || (parent(cp) instanceof AstExpr.ClassDef cls && cls.isRecord());
            }
            Capability.Position pos =
                    storedParam ? Capability.Position.STORED : Capability.Position.PARAM;
            return annotator.qualAnnotation(paramType, scope, pos).type();
        }
        if (!inFile(parameter) && pass.session != null) {
            Type frozen = pass.session.declarationTypes.get(parameter);
            if (frozen != null) {
                return frozen;
            }
        }
        if (walk.declarationTypes.containsKey(parameter)) {
            return walk.declarationTypes.get(parameter);
        }
        Type defType = null;
        AstExpr defVal = ScopeAnalysis.paramDefault(parameter);
        if (defVal != null) {
            defType = synth(defVal);
            if (defType != Type.NULL && !isUnresolved(defType)) {
                walk.declarationTypes.put(parameter, defType);
                return defType;
            }
        }
        if (defVal == null || defType == Type.NULL) {
            if (callableTyper.isInferrableCallable(ownerOfParam(parameter))) {
                walk.p7Params.add(parameter);
                if (defType == Type.NULL) {
                    slots.contribute(SlotInference.PARAMS, parameter, Type.NULL, parameter);
                }
                Type inferred = slots.inferredType(SlotInference.PARAMS, parameter);
                if (inferred != null) {
                    walk.declarationTypes.put(parameter, inferred);
                    return inferred;
                }
            }
        }
        return Type.ERROR;
    }

    static boolean isUnresolved(Type type) {
        return type == Type.ERROR || type == Type.NOTHING;
    }

    void effectDiagnostic(String message, AstNode at) {
        if (!inFile(at)) {
            return;
        }
        diagSink.addEffectDiagnostic(DiagnosticHints.effectDiagnostic(message, at, this));
    }

    void effectDiagnostic(String message, SourceSpan at) {
        effectDiagnostic(message, at, null);
    }

    void effectDiagnostic(String message, SourceSpan at, String help) {
        if (at == null || !at.hasLocation()) {
            return;
        }
        diagSink.addEffectDiagnostic(
                DiagnosticHints.spanDiagnostic(
                        message, at, Severity.ERROR, pass.analysis.sourceName(), help));
    }

    ScopeNode occurrenceScopeOf(AstNode ctx) {
        ScopeNode occ = facts.occurrenceScope(ctx);
        return occ != null ? occ : scopeOf(ctx);
    }

    boolean isReassigned(AstNode decl) {
        return ScopeAnalysis.isVar(decl);
    }

    AxiomData.AxiomTable exportedAxioms() {
        return effectModifiers != null
                ? effectModifiers.exportedAxioms()
                : AxiomData.AxiomTable.EMPTY;
    }
}
