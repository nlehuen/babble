package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleParser;

/**
 * The type checker (docs/design/bip008_static-typing.md): the fourth pass of the analysis, after
 * {@link Resolver}. It types every expression of the file and reports, as errors, what contradicts
 * the annotations, leaves a declaration without a static type, or is bound to fail at runtime: a
 * value of the wrong type where a type is declared, calls that don't match a known signature,
 * members that don't exist, operators applied to values they reject.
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

    record Diagnostic(int line, int column, String message) {}

    record Widening(Type type, int line) {}

    final BlockScopes pass;
    FileFacts facts = FileFacts.empty();
    TypingPass walk = new TypingPass();
    final DiagnosticSink diagSink = new DiagnosticSink();
    final ExpressionTyper typer = new ExpressionTyper(this);

    TypingResults typingResults() {
        return walk.output;
    }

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
        final List<BabbleParser.BreakExpressionContext> breaks = new ArrayList<>();
        final List<Type> breakTypes = new ArrayList<>();
        boolean hasBareBreak;

        LoopContext(Type expected) {
            this.expected = expected;
        }
    }

    ForIterableInfo forIterableInfo(BabbleParser.ForExpressionContext ctx) {
        return walk.output.forInfos.get(ctx);
    }

    final ResultInference results = new ResultInference();

    Type catchTargetType(BabbleParser.CatchClauseContext ctx) {
        return walk.output.catchTargetTypes.get(ctx);
    }

    /** One branch of a statically verified union-split overload call (BIP021-D11 #4). */
    record ResolvedSplitBranch(
            List<LoweringTargets.OverloadSplitCheck> checks,
            int altIndex,
            Type.Function altType,
            boolean exactSet,
            BabbleParser.FunctionLiteralContext directTarget,
            Type resultType,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            PrimitiveKind restKind) {}

    /** Resolution result for a call to an overload set (single alternative or union split). */
    record ResolvedOverloadCall(
            int altIndex,
            Type.Function altType,
            boolean exactSet,
            BabbleParser.FunctionLiteralContext directTarget,
            Type resultType,
            List<ResolvedSplitBranch> splitBranches) {
        boolean isSplit() {
            return splitBranches != null && !splitBranches.isEmpty();
        }
    }

    boolean needsReResolve;

    void recordResolvedOverloadCall(ParserRuleContext ctx, ResolvedOverloadCall call) {
        walk.output.resolvedOverloadCalls.put(ctx, call);
    }

    void recordConstructorCall(BabbleParser.CallContext ctx, int ctorIndex, boolean delegating) {
        walk.output.resolvedConstructorIndices.put(ctx, ctorIndex);
        pass.analysis.calls().setConstructorIndex(ctx, ctorIndex, delegating);
    }

    Integer resolvedConstructorIndex(BabbleParser.CallContext ctx) {
        return walk.output.resolvedConstructorIndices.get(ctx);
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
    ImportedSummaries imported;

    EffectModifiers effectModifiers;
    EffectChecker effectChecker;
    boolean checkingEffects;
    BabbleParser.FileContext file;
    private TypedModuleSummary builtSummary;
    TypedTreeBuilder.BuildResult builtTypedTree;
    final TypeVariance variance =
            new TypeVariance(
                    new TypeVariance.Lookup() {
                        @Override
                        public List<Type.TypeVar> typeParameters(TypeNode node) {
                            return annotator.typeVarsOf(node);
                        }

                        @Override
                        public Type parentType(TypeNode node, int index) {
                            return annotator.parentAnnotation(node, index);
                        }

                        @Override
                        public Type memberType(TypeNode owner, TypeNode.Member member) {
                            return varianceMemberType(owner, member);
                        }

                        @Override
                        public boolean isJavaMethodMut(
                                Class<?> owner, java.lang.reflect.Method method) {
                            return isJavaMethodMutForVariance(owner, method);
                        }
                    });
    final TypeAlgebra algebra =
            new TypeAlgebra(
                    new TypeAlgebra.Env() {
                        @Override
                        public List<Type.TypeVar> typeParameters(TypeNode node) {
                            return annotator.typeVarsOf(node);
                        }

                        @Override
                        public Type parentType(TypeNode node, int index) {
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
                        public void derived(Type.Function from, Type.Function to) {
                            BabbleParser.FunctionLiteralContext literal =
                                    walk.output.functionLiterals.get(from);
                            if (literal != null) {
                                walk.output.functionLiterals.put(to, literal);
                            }
                        }

                        @Override
                        public boolean isBabbleParamCovariant(
                                TypeNode node, int paramIndex, boolean readOnly) {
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
            Map<java.lang.reflect.TypeVariable<?>, Type> ownerEnv =
                    JavaTypeBridge.javaTypeEnv(jm.owner(), jm.typeArguments());
            List<java.lang.reflect.Method> methods =
                    org.babblelang.runtime.jvm.JavaTypes.methods(jm.owner(), jm.name());
            List<Type.Function> sigs = new ArrayList<>(methods.size());
            for (java.lang.reflect.Method m : methods) {
                if (!org.babblelang.runtime.jvm.JavaTypes.isAccessible(m.getDeclaringClass())
                        && org.babblelang.runtime.jvm.JavaTypes.accessible(m) == null) {
                    continue;
                }
                java.lang.reflect.TypeVariable<?>[] mTypeParams = m.getTypeParameters();
                Map<java.lang.reflect.TypeVariable<?>, Type> mEnv = ownerEnv;
                List<Type.TypeVar> tvList = List.of();
                if (mTypeParams.length > 0) {
                    mEnv = new HashMap<>(ownerEnv);
                    tvList = new ArrayList<>(mTypeParams.length);
                    Type.SymbolId sym = new Type.SymbolId(m.toString());
                    for (int tIdx = 0; tIdx < mTypeParams.length; tIdx++) {
                        java.lang.reflect.TypeVariable<?> tv = mTypeParams[tIdx];
                        Type.TypeVar btv = new Type.TypeVar(sym, tv.getName(), tIdx);
                        tvList.add(btv);
                        mEnv.put(tv, btv);
                    }
                }
                Type.Function raw = JavaTypeBridge.javaMethodFunctionType(m, mEnv);
                Type resultType =
                        jm.frozenReceiver() && !isDeeplyImmutable(raw.result())
                                ? Type.frozen(raw.result())
                                : raw.result();
                sigs.add(
                        tvList.isEmpty() && resultType.equals(raw.result())
                                ? raw
                                : new Type.Function(tvList, raw.parameters(), resultType));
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
                    sigs.add(new Type.Function(tvList, vaParams, raw.result()));
                }
            }
            return sigs;
        }
        if (from instanceof Type.ClassValue cv) {
            TypeNode node = cv.node();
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
    private Type varianceMemberType(TypeNode owner, TypeNode.Member member) {
        return memberType(owner, member, true);
    }

    private boolean isJavaMethodMutForVariance(Class<?> owner, java.lang.reflect.Method method) {
        if (method.isAnnotationPresent(org.babblelang.effects.Mut.class)) {
            return true;
        }
        AxiomData.MemberAxiom ax =
                pass.hostEffects.builtinAxioms().methodAxiom(owner, method.getName(), method);
        if (ax != null && !ax.inferredEffects()) {
            return ax.effects().mutThis();
        }
        if (pass.hostEffects.bytecodeEffectAnalysis()) {
            BytecodeEffectAnalyzer.Result r =
                    BytecodeEffectAnalyzer.analyze(method, pass.hostEffects.builtinAxioms());
            return !r.effects().isUnconstrained() && r.effects().mutThis();
        }
        return false;
    }

    /** Deep immutability, by mode crossing (BIP027-I5): what the effect checker also asks. */
    private final ModalKindTable modalKinds =
            new ModalKindTable(
                    cls ->
                            effectChecker != null
                                    ? effectChecker.isJavaClassDeeplyImmutable(cls)
                                    : BuiltinAxioms.current().isDeeplyImmutable(cls),
                    this);

    boolean isDeeplyImmutable(Type type) {
        return modalKinds.isDeeplyImmutable(type);
    }

    boolean capturesEnclosing(TypeNode node) {
        Resolution res = pass.analysis.resolution();
        return res != null && node != null && node.ctx != null && !res.captured(node.ctx).isEmpty();
    }

    TypeChecker(BlockScopes pass) {
        this.pass = pass;
    }

    boolean hasDiagnosticIn(ParserRuleContext stmt) {
        return diagSink.hasDiagnosticIn(stmt);
    }

    Map<BabbleParser.TypeContext, Type> annotations() {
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
    ScopeNode occurrenceScope(ParserRuleContext ctx) {
        return facts.occurrenceScope(ctx);
    }

    void setEnv(TypeEnv next) {
        this.walk.env = next;
    }

    boolean isCapturedReassigned(ParserRuleContext decl) {
        return facts.isCapturedReassigned(decl)
                || (pass.session != null && ScopeAnalysis.isVar(decl) && !inFile(decl));
    }

    TypedModuleSummary summary() {
        return builtSummary;
    }

    void run(BabbleParser.FileContext file) {
        BuiltinAxioms.runWithCurrent(pass.hostEffects.builtinAxioms(), () -> runWithAxioms(file));
    }

    private void runWithAxioms(BabbleParser.FileContext file) {
        this.file = file;
        this.verify = pass.hostEffects.verify();
        this.facts = FileFacts.collect(pass, file, this);
        this.diagSink.demoteDiagnostics.clear();
        this.needsReResolve = false;
        this.checkingEffects = false;
        this.effectModifiers = new EffectModifiers(pass, this);
        EffectHost effectHost = new TypeCheckerEffectHost(pass, this);
        this.effectChecker =
                new EffectChecker(pass, new TypedProgram(this), effectModifiers, effectHost);
        JavaNullability.runWithContext(
                effectModifiers.localAxioms(),
                pass.hostEffects.bytecodeEffectAnalysis(),
                () -> {
                    if (callableTyper.demoteSamMemberFields()) {
                        pass.analysis.setResolution(new Resolver(pass).run());
                    }
                    slots.rank(file);
                    slots.converge(file);
                    // Build Stage-1 TypedProgramTree before inferAll so ANTLR-free analyzers can
                    // read it during effect inference as well as verification.
                    this.builtTypedTree = TypedTreeBuilder.build(pass, this, file, true);
                    pass.analysis.setTypedTree(this.builtTypedTree.tree());
                    // Fields have settled: record kinds can be cached while effects are inferred.
                    modalKinds.setCaching(true);
                    effectChecker.inferAll(file);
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
                    for (BabbleParser.FunctionLiteralContext function : walk.functions) {
                        callableTyper.checkResult(function);
                    }
                    members.checkInterfaces();
                    diag.checkMissingTypes(file);
                    reportSilentRecursiveResults();
                    TypedTreeBuilder.BuildResult builtTree =
                            TypedTreeBuilder.build(pass, this, file, true);
                    this.builtTypedTree = builtTree;
                    pass.analysis.setTypedTree(builtTree.tree());
                    FieldInitAnalysis.run(
                            builtTree.tree(),
                            diag::warn,
                            new FieldInitAnalysis.InitSink() {
                                @Override
                                public void onThisFieldInit(Object astOrigin, int memberIndex) {
                                    if (astOrigin
                                            instanceof BabbleParser.AssignExpressionContext a) {
                                        pass.analysis.lowering().markThisFieldInit(a, memberIndex);
                                    }
                                }

                                @Override
                                public void onAllDefFieldsFinalSafe(Object astOrigin) {
                                    if (astOrigin instanceof BabbleParser.ClassExpressionContext c
                                            && inFile(c)) {
                                        pass.analysis.lowering().markAllDefFieldsFinalSafe(c);
                                    }
                                }
                            });
                    modalKinds.setCaching(true);
                    effectChecker.verify(file);
                    modalKinds.setCaching(false);
                    bridgeEffectsToTypedTree(builtTree);
                    diagSink.mergeEffectDiagnostics();
                    diagSink.publishTo(pass.analysis);
                    if (verify) {
                        verifyNoSilentErrors();
                    }
                    if (pass.analysis.typeDiagnostics().isEmpty()) {
                        LoweringAnalyzer.publish(createLoweringContext(builtTree.tree()));
                    }
                    publishTailCalls(builtTree);
                    this.builtSummary =
                            TypedModuleSummary.build(pass, this, new StaticRefs(pass, this));
                });
    }

    /**
     * Temporary pre-M3 bridge copying {@link EffectChecker} results from {@link ScopeAnalysis} into
     * {@link org.babblelang.analysis.typed.TypedLoweringData}; removed when M3 migrates {@link
     * EffectChecker} directly onto {@link org.babblelang.analysis.typed.TypedProgramTree}.
     */
    private void bridgeEffectsToTypedTree(TypedTreeBuilder.BuildResult builtTree) {
        var lowering = builtTree.tree().lowering();
        var effects = pass.analysis.effects();
        var astLowering = pass.analysis.lowering();
        for (Map.Entry<ParserRuleContext, Integer> e : builtTree.callableIds().entrySet()) {
            if (e.getKey() instanceof BabbleParser.FunctionLiteralContext fn) {
                EffectSet fx = effects.callableEffects(fn);
                if (fx != null && !fx.equals(EffectSet.EMPTY)) {
                    lowering.setCallableEffects(e.getValue(), fx);
                }
            }
        }
        for (Map.Entry<ParserRuleContext, org.babblelang.analysis.typed.TypedExpr> e :
                builtTree.exprByCtx().entrySet()) {
            ParserRuleContext ctx = e.getKey();
            org.babblelang.analysis.typed.TypedExpr expr = e.getValue();
            int nid =
                    expr instanceof org.babblelang.analysis.typed.TypedExpr.Widen w
                            ? w.expr().nodeId()
                            : expr.nodeId();
            if (ctx instanceof BabbleParser.CallContext call) {
                EffectSet fx = effects.callEffects(call);
                if (fx != null && !fx.equals(EffectSet.EMPTY)) {
                    lowering.setCallEffects(nid, fx);
                }
            } else if (ctx instanceof BabbleParser.ForExpressionContext f) {
                EffectSet fx = effects.forEffects(f);
                if (fx != null && !fx.equals(EffectSet.EMPTY)) {
                    lowering.setForEffects(nid, fx);
                }
            } else if (ctx instanceof BabbleParser.TryExpressionContext t
                    && effects.isTryFinallyNothrow(t)) {
                lowering.markTryFinallyNothrow(nid);
            } else if (ctx instanceof BabbleParser.BooleanOpContext bo
                    && astLowering.isLogicRightNarrowed(bo)) {
                lowering.markLogicRightNarrowed(nid);
            }
            if (astLowering.isExpressionUnique(ctx)) {
                lowering.markExprUnique(nid);
            }
        }
    }

    private LoweringContext createLoweringContext(
            org.babblelang.analysis.typed.TypedProgramTree tree) {
        return new LoweringContext() {
            @Override
            public org.babblelang.analysis.typed.TypedProgramTree tree() {
                return tree;
            }

            @Override
            public org.babblelang.analysis.typed.LoweringSink sink() {
                return pass.loweringSink;
            }

            @Override
            public TypeAlgebra algebra() {
                return algebra;
            }

            @Override
            public Type memberType(TypeNode owner, TypeNode.Member member) {
                return TypeChecker.this.memberType(owner, member);
            }

            @Override
            public List<Type.TypeVar> typeVarsOf(TypeNode node) {
                return annotator.typeVarsOf(node);
            }

            @Override
            public List<Type.Parameter> constructorParameters(TypeNode node, int ctorIdx) {
                return TypeChecker.this.constructorParameters(node, ctorIdx);
            }

            @Override
            public boolean isDeeplyImmutable(Type type) {
                return TypeChecker.this.isDeeplyImmutable(type);
            }

            @Override
            public boolean isNonCyclicModule(ModuleInterface mod) {
                return pass.analysis.isNonCyclicModule(mod);
            }

            @Override
            public boolean isNonCyclicNonDynamicTarget(ModuleInterface mod) {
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

    private void publishTailCalls(TypedTreeBuilder.BuildResult builtTree) {
        org.babblelang.analysis.typed.TypedProgramTree tree = builtTree.tree();
        Map<Integer, ParserRuleContext> idToCallableCtx = new java.util.HashMap<>();
        for (Map.Entry<ParserRuleContext, Integer> e : builtTree.callableIds().entrySet()) {
            idToCallableCtx.put(e.getValue(), e.getKey());
        }
        Map<Integer, BabbleParser.WhileExpressionContext> idToWhileCtx = new java.util.HashMap<>();
        for (Map.Entry<ParserRuleContext, org.babblelang.analysis.typed.TypedExpr> e :
                builtTree.exprByCtx().entrySet()) {
            if (e.getKey() instanceof BabbleParser.WhileExpressionContext wh) {
                idToWhileCtx.put(e.getValue().nodeId(), wh);
            }
        }
        TailCalls.publish(
                tree,
                pass.loweringSink,
                cid -> {
                    ParserRuleContext c = idToCallableCtx.get(cid);
                    return c != null && effectChecker.inferredNothrow(c);
                },
                nid -> {
                    BabbleParser.WhileExpressionContext wh = idToWhileCtx.get(nid);
                    return wh != null && effectChecker.loopNothrow(wh);
                },
                (msg, span) -> pass.analysis.typeDiagnostic(msg, span.line(), span.column()));
    }

    /**
     * A recursive function whose result failed with no diagnostic inside it has none: its result
     * only comes from its recursive calls, through a def they initialize.
     */
    private void reportSilentRecursiveResults() {
        for (BabbleParser.FunctionLiteralContext literal : walk.silentRecursiveResults) {
            if (!hasDiagnosticIn(literal)) {
                missingRecursiveType(literal);
            }
        }
    }

    /** {@code literal}'s type depends on itself: {@code Missing type: name (recursive)}. */
    void missingRecursiveType(BabbleParser.FunctionLiteralContext literal) {
        BabbleParser.DefExpressionContext def = owningDef(literal);
        if (def != null) {
            warn("Missing type: " + def.name.getText() + " (recursive)", def);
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
    private void convergeWithEffects(BabbleParser.FileContext file) {
        Map<ParserRuleContext, Type> inferredFrom = slotShapes();
        slots.converge(file);
        for (int round = 0; ; round++) {
            Map<ParserRuleContext, Type> shapes = slotShapes();
            if (shapes.equals(inferredFrom)) {
                return;
            }
            inferredFrom = shapes;
            this.builtTypedTree = TypedTreeBuilder.build(pass, this, file, true);
            pass.analysis.setTypedTree(this.builtTypedTree.tree());
            modalKinds.setCaching(true);
            effectChecker.inferAll(file);
            modalKinds.setCaching(false);
            if (round == MAX_EFFECT_ROUNDS) {
                // Effects are inferred from the last shapes, whatever happens next: the final
                // walk and verify check those, never effects from shapes that no longer hold.
                return;
            }
            slots.converge(file);
        }
    }

    private Map<ParserRuleContext, Type> slotShapes() {
        Map<ParserRuleContext, Type> shapes = new HashMap<>();
        for (int kind :
                new int[] {SlotInference.DEFS, SlotInference.MEMBERS, SlotInference.PARAMS}) {
            for (Map.Entry<ParserRuleContext, Type> e : slots.inferredSnapshot(kind).entrySet()) {
                shapes.put(e.getKey(), shape(e.getValue()));
            }
        }
        // The converged results of self-recursive functions are slots too.
        slots.results()
                .forEach((literal, result) ->
                        shapes.put(literal, result != null ? shape(result) : Type.ERROR));
        return shapes;
    }

    /** A type without effects and parameter modifiers: what the effects are inferred from. */
    private static Type shape(Type t) {
        return t.mapTypes(x -> {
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
    // Per run, from the host (its engine binding, else the system property), not once per class
    // load: one JVM compiles script after script, each engine with its own setting.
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
        for (Map.Entry<ParserRuleContext, Type> e : walk.output.types.entrySet()) {
            ParserRuleContext ctx = e.getKey();
            if (e.getValue().anyMatch(t -> t == Type.ERROR)
                    && inFile(ctx)
                    && !(ctx instanceof BabbleParser.SuperExpressionContext)) {
                throw new IllegalStateException(
                        "Internal error: "
                                + ctx.getText()
                                + " typed "
                                + e.getValue()
                                + " without a diagnostic at line "
                                + ctx.getStart().getLine());
            }
        }
    }

    /**
     * The type of the file's last statement, for {@code :type} in the interactive mode
     * (docs/design/bip004_repl.md §9).
     */
    private void publishResultType(BabbleParser.FileContext file) {
        List<BabbleParser.ExpressionContext> statements = file.expression();
        if (!statements.isEmpty()) {
            Type last = walk.output.types.get(statements.getLast());
            if (last != null && last != Type.ERROR) {
                pass.analysis.setResultType(TypeDisplay.display(last));
            }
        }
    }

    private void startNewPass() {
        this.walk = new TypingPass();
        annotator.clear();
        results.clear();
        callSolver.reset();
        matchTyper.reset();
        diagSink.clearWalkDiagnostics();
    }

    static BabbleParser.FunctionLiteralContext enclosingFunction(ParserRuleContext ctx) {
        for (ParserRuleContext p = ctx.getParent(); p != null; p = p.getParent()) {
            if (p instanceof BabbleParser.FunctionLiteralContext function) {
                return function;
            }
        }
        return null;
    }

    void warn(String message, ParserRuleContext at) {
        diag.warn(message, at);
    }

    void analysisWarn(String message, ParserRuleContext at) {
        diag.analysisWarn(message, at);
    }

    boolean inFile(ParserRuleContext ctx) {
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
    boolean isLocal(ParserRuleContext ctx) {
        return ctx != null && enclosingScope(ctx) != null;
    }

    /** The scope of a construct this pass analysed; asking for any other is an internal error. */
    ScopeNode scopeOf(ParserRuleContext ctx) {
        ScopeNode scope = enclosingScope(ctx);
        if (scope == null) {
            throw new IllegalStateException("No scope for " + ctx.getText());
        }
        return scope;
    }

    /**
     * The innermost scope enclosing {@code ctx} in this pass or the session's earlier inputs, or
     * null for a construct of an imported file.
     */
    private ScopeNode enclosingScope(ParserRuleContext ctx) {
        for (ParserRuleContext p = ctx; p != null; p = p.getParent()) {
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
    BabbleParser.AxiomExpressionContext resolveBabbleAxiomNode(String name, ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            BabbleParser.AxiomExpressionContext ax = s.babbleAxioms.get(name);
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
            BabbleParser.AxiomExpressionContext ax = s.babbleAxioms.get(name);
            if (ax != null) {
                return parseBabbleAxiom(ax, s, false);
            }
            if (s.names.containsKey(name)) {
                return null;
            }
        }
        return null;
    }

    Type parseBabbleAxiom(
            BabbleParser.AxiomExpressionContext ctx, ScopeNode scope, boolean reportErrors) {
        boolean isWasm = AxiomData.isWasmImportAxiom(ctx);
        if (!AxiomData.isBabbleNameAxiom(ctx) && !isWasm) {
            return null;
        }
        if (!reportErrors && walk.babbleAxiomTypes.containsKey(ctx)) {
            return walk.babbleAxiomTypes.get(ctx);
        }
        if (AxiomData.isBabbleValueAxiom(ctx)) {
            if (ctx.EXPORT() != null || ctx.typeParameters() != null) {
                walk.babbleAxiomTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
            Type valType = annotator.axiomValueAnnotation(ctx.axiomType().axiomValueType(), scope);
            if (valType == null) {
                valType = Type.ERROR;
            }
            walk.babbleAxiomTypes.put(ctx, valType);
            return valType;
        }
        AxiomData.ErrorSink sink = reportErrors ? this::warn : (msg, at) -> {};
        Type.Function fn =
                AxiomData.parseBabbleAxiomFunction(ctx, t -> annotator.annotation(t, scope), sink);
        if (fn != null) {
            walk.babbleAxiomTypes.put(ctx, fn);
            if (isWasm) {
                recordWasmImportSpec(ctx, fn);
            }
        }
        return fn;
    }

    private void recordWasmImportSpec(BabbleParser.AxiomExpressionContext ctx, Type.Function fn) {
        String mod = AxiomData.wasmImportModule(ctx);
        String name = AxiomData.wasmImportName(ctx);
        int n = fn.parameters().size();
        PrimitiveKind[] pKinds = new PrimitiveKind[n];
        boolean[] pStrings = new boolean[n];
        for (int i = 0; i < n; i++) {
            Type pt = fn.parameters().get(i).type();
            pKinds[i] = PrimitiveKind.of(pt);
            pStrings[i] = pt == Type.STRING || Type.withoutNull(pt) == Type.STRING;
        }
        Type rt = fn.result();
        PrimitiveKind rKind = PrimitiveKind.of(rt);
        boolean rStr = rt == Type.STRING || Type.withoutNull(rt) == Type.STRING;
        boolean rVoid = rt == Type.NULL;
        int line = ctx.getStart() != null ? ctx.getStart().getLine() : 0;
        LoweringTargets.WasmImportSpec spec =
                new LoweringTargets.WasmImportSpec(
                        mod, name, pKinds, pStrings, rKind, rStr, rVoid, line);
        LoweringTargets.WasmImportSpec existing = pass.analysis.lowering().wasmImport(mod, name);
        if (existing != null && !existing.sameSignature(spec)) {
            warn("Conflicting wasm import signature: wasm." + mod + "." + name, ctx);
            return;
        }
        pass.analysis.lowering().addWasmImport(spec);
    }

    /**
     * Resolves {@code wasm} to a synthetic typed module namespace populated from scoped {@code
     * axiom wasm.<mod>.<name>} declarations ({@code BIP025-D9}).
     */
    Type resolveWasmNamespace(ScopeNode scope) {
        Map<String, Map<String, Type>> mods = new java.util.LinkedHashMap<>();
        for (ScopeNode s = scope; s != null; s = s.parent) {
            for (var modEntry : s.wasmAxioms.entrySet()) {
                Map<String, Type> fnMap =
                        mods.computeIfAbsent(
                                modEntry.getKey(), k -> new java.util.LinkedHashMap<>());
                for (var fnEntry : modEntry.getValue().entrySet()) {
                    if (!fnMap.containsKey(fnEntry.getKey())) {
                        if (parseBabbleAxiom(fnEntry.getValue(), s, false)
                                instanceof Type.Function fn) {
                            fnMap.put(fnEntry.getKey(), fn);
                        }
                    }
                }
            }
        }
        if (mods.isEmpty()) {
            return null;
        }
        Map<String, Type> topMembers = new java.util.LinkedHashMap<>();
        for (var e : mods.entrySet()) {
            topMembers.put(
                    e.getKey(),
                    new Type.Module(ModuleInterface.synthetic("wasm." + e.getKey(), e.getValue())));
        }
        return new Type.Module(ModuleInterface.synthetic("wasm", topMembers));
    }

    /**
     * What a name refers to from a scope: a def or parameter declaration, or null for a name the
     * analysis doesn't know (the script's bindings and the implicits).
     */
    static Object resolveName(ParserRuleContext occurrence, String name, ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            ParserRuleContext declaration = s.names.get(name);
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
    static boolean notBoundYet(
            ParserRuleContext occurrence, ScopeNode scope, ParserRuleContext declaration) {
        for (ParserRuleContext p = occurrence; p != null && p != scope.owner; p = p.getParent()) {
            if (p instanceof BabbleParser.FunctionLiteralContext) {
                return false;
            }
            if (ScopeAnalysis.isParamDecl(p) && p.getParent().getParent() == scope.owner) {
                List<? extends ParserRuleContext> parameters =
                        p instanceof BabbleParser.ClassParamContext
                                ? ((BabbleParser.ClassParametersContext) p.getParent()).classParam()
                                : ((BabbleParser.FnParametersContext) p.getParent()).fnParam();
                return parameters.indexOf(p) <= parameters.indexOf(declaration);
            }
        }
        return false;
    }

    /** The type of a def or parameter: its annotation or its inferred type (T8). */
    Type typeOfDeclaration(ParserRuleContext declaration) {
        if (!isLocal(declaration)) {
            return Type.ERROR;
        }
        if (!inFile(declaration) && pass.session != null) {
            Type frozen = pass.session.declarationTypes.get(declaration);
            if (frozen != null) {
                return frozen;
            }
        }
        if (declaration instanceof BabbleParser.DefExpressionContext def && def.type() != null) {
            Type declared = annotator.declaredType(def);
            walk.output.declarationTypes.put(declaration, declared);
            return declared;
        }
        if (ScopeAnalysis.isParamDecl(declaration)
                && ScopeAnalysis.paramType(declaration) != null) {
            Type declared =
                    annotator.annotation(
                            ScopeAnalysis.paramType(declaration), scopeOf(declaration));
            if (ScopeAnalysis.isParamRest(declaration) && declared != Type.ERROR) {
                if (ScopeAnalysis.isParamRestNullable(declaration)) {
                    declared = Type.nullable(declared);
                }
                declared = new Type.JavaInstance(Iterable.class, List.of(declared));
            }
            walk.output.declarationTypes.put(declaration, declared);
            return declared;
        }
        if (declaration instanceof BabbleParser.DefExpressionContext def) {
            BabbleParser.FunctionLiteralContext literal =
                    CallableTyper.unwrapFunctionLiteral(def.value);
            if (literal != null && (results.isInferring(literal))) {
                return recursiveSignature(literal);
            }
        }
        Type cached = walk.output.declarationTypes.get(declaration);
        if (cached != null) {
            return cached;
        }
        if (ScopeAnalysis.isParamDecl(declaration)) {
            slots.read(SlotInference.PARAMS, declaration);
            Type inferredParam = slots.inferredType(SlotInference.PARAMS, declaration);
            if (inferredParam != null
                    && callableTyper.isInferrableCallable(ownerOfParam(declaration))) {
                walk.output.declarationTypes.put(declaration, inferredParam);
                return inferredParam;
            }
        }
        slots.read(SlotInference.DEFS, declaration);
        Type inferredDef = slots.inferredType(SlotInference.DEFS, declaration);
        if (inferredDef != null
                && !(declaration instanceof BabbleParser.DefExpressionContext def
                        && !ScopeAnalysis.isVar(def)
                        && (CallableTyper.unwrapFunctionLiteral(def.value) != null
                                || def.value instanceof BabbleParser.OverloadExpressionContext))) {
            return inferredDef;
        }
        if (!walk.inProgress.add(declaration)) {
            if (declaration instanceof BabbleParser.DefExpressionContext def
                    && def.type() == null) {
                BabbleParser.FunctionLiteralContext literal =
                        CallableTyper.unwrapFunctionLiteral(def.value);
                if (literal != null) {
                    if (results.isInferring(literal)) {
                        return recursiveSignature(literal);
                    }
                    Type litCached = walk.output.types.get(literal);
                    if (litCached != null) {
                        return litCached;
                    }
                }
                if (def.value instanceof BabbleParser.OverloadExpressionContext ov) {
                    Type ovCached = walk.output.types.get(ov);
                    if (ovCached != null) {
                        return ovCached;
                    }
                }
                warn("Missing type: " + def.name.getText() + " (recursive)", def);
                walk.failedDefs.add(def);
            }
            return Type.ERROR;
        }
        try {
            Type type = Type.ERROR;
            if (declaration instanceof BabbleParser.DefExpressionContext def) {
                if (def.value != null) {
                    BabbleParser.FunctionLiteralContext literal =
                            CallableTyper.unwrapFunctionLiteral(def.value);
                    if (literal != null && (results.isInferring(literal))) {
                        return recursiveSignature(literal);
                    }
                    Type valueType = synth(def.value);
                    if (valueType == Type.NOTHING) {
                        // Never bound (its value never yields one): every read of it is dead
                        // code, of type nothing; not recorded, so lowering sees no slot type.
                        return Type.NOTHING;
                    }
                    type = inferred(valueType);
                }
            } else if (ScopeAnalysis.isParamDecl(declaration)
                    && ScopeAnalysis.paramDefault(declaration) != null) {
                Type valueType = synth(ScopeAnalysis.paramDefault(declaration));
                if (valueType != Type.NULL && !isUnresolved(valueType)) {
                    type = valueType;
                }
            }
            if (type != Type.ERROR) {
                walk.output.declarationTypes.put(declaration, type);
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

    Type synth(ParserRuleContext ctx) {
        return type(ctx, null, Role.VALUE);
    }

    Type synth(ParserRuleContext ctx, Role role) {
        return type(ctx, null, role);
    }

    Type check(ParserRuleContext ctx, Type expected) {
        return type(ctx, expected, Role.VALUE);
    }

    Type stmt(ParserRuleContext ctx) {
        return type(ctx, null, Role.STATEMENT);
    }

    Type type(ParserRuleContext ctx, Type expected, Role role) {
        if (ctx == null || !isLocal(ctx)) {
            return Type.ERROR;
        }
        Type cached = walk.output.types.get(ctx);
        if (cached != null) {
            if (verify
                    && checkingEffects
                    && ctx instanceof BabbleParser.FunctionLiteralContext
                    && expected != null
                    && expected != Type.ERROR
                    && walk.literalContexts.get(ctx) != expected
                    && !algebra.assignable(cached, expected)) {
                walk.contextMismatches.add(
                        ctx.getText()
                                + ": "
                                + cached
                                + " for "
                                + expected
                                + " at line "
                                + ctx.getStart().getLine());
            }
            return cached;
        }
        if (!walk.inProgress.add(ctx)) {
            if (ctx instanceof BabbleParser.FunctionLiteralContext literal) {
                if (results.isInferring(literal)) {
                    return recursiveSignature(literal);
                }
                // Typing its own defaults (this.g("s") in g's default): a literal whose result
                // and parameters are all known already has its signature; otherwise its
                // signature depends on the default being typed, a cycle.
                if (literal.type() != null) {
                    Type.Function declared = declaredSignature(literal);
                    if (declared.parameters().stream().noneMatch(p -> p.type() == Type.ERROR)) {
                        return declared;
                    }
                }
                missingRecursiveType(literal);
            } else if (ctx instanceof BabbleParser.OverloadExpressionContext overload) {
                // An alternative's default uses the overload set being typed: a cycle.
                BabbleParser.DefExpressionContext def = owningDefExpr(overload);
                warn(
                        "Missing type: "
                                + (def != null ? def.name.getText() : "overload")
                                + " (recursive)",
                        def != null ? def : overload);
            }
            return Type.ERROR;
        }
        try {
            if (verify && ctx instanceof BabbleParser.FunctionLiteralContext) {
                walk.literalContexts.put(ctx, expected);
            }
            Type type = typer.typeOf(ctx, expected != Type.ERROR ? expected : null, role);
            if (type == null) {
                type = Type.ERROR;
            }
            walk.output.types.put(ctx, type);
            return type;
        } finally {
            walk.inProgress.remove(ctx);
        }
    }

    private Type.Function recordFunctionLiteral(
            Type.Function fn, BabbleParser.FunctionLiteralContext literal) {
        if (inFile(literal)) {
            walk.output.functionLiterals.put(fn, literal);
        }
        return fn;
    }

    /** The type of a function literal: its parameters and annotated or inferred result. */
    Type.Function signature(BabbleParser.FunctionLiteralContext literal, Type expected) {
        callableTyper.applyContextualType(literal, expected);
        List<Type.Parameter> params = callableTyper.functionParameters(literal);
        callableTyper.typeDefaultValues(literal);
        Type result;
        if (literal.type() != null) {
            result = annotator.annotation(literal.type(), scopeOf(literal));
        } else if (results.isInferring(literal)) {
            Type provisional = results.frame(literal).provisional;
            if (provisional == null) {
                return recursiveSignature(literal);
            }
            result = provisional;
        } else {
            result = callableTyper.inferFunctionResult(literal);
        }
        List<Type.TypeVar> tparams = effectiveTypeParams(literal);
        return recordFunctionLiteral(
                new Type.Function(
                        tparams,
                        params,
                        result,
                        literalEffectSet(literal),
                        TypeAnnotations.resolveForwardedParams(literal.effectPrefix(), params),
                        TypeAnnotations.resolveCapturedCallings(literal.effectPrefix(), params)
                                .keySet()),
                literal);
    }

    /**
     * The signature of a literal with an annotated result, from its parameters and annotation
     * alone, without typing its default values or body.
     */
    private Type.Function declaredSignature(BabbleParser.FunctionLiteralContext literal) {
        List<Type.Parameter> params = callableTyper.functionParameters(literal);
        return recordFunctionLiteral(
                new Type.Function(
                        effectiveTypeParams(literal),
                        params,
                        annotator.annotation(literal.type(), scopeOf(literal)),
                        literalEffectSet(literal),
                        TypeAnnotations.resolveForwardedParams(literal.effectPrefix(), params),
                        TypeAnnotations.resolveCapturedCallings(literal.effectPrefix(), params)
                                .keySet()),
                literal);
    }

    private List<Type.TypeVar> effectiveTypeParams(BabbleParser.FunctionLiteralContext literal) {
        List<Type.TypeVar> declared = annotator.typeVarsOf(literal);
        if (!declared.isEmpty()) {
            return declared;
        }
        return walk.contextualTypeParams.getOrDefault(literal, List.of());
    }

    Type.Function recursiveSignature(BabbleParser.FunctionLiteralContext literal) {
        List<Type.TypeVar> tparams = effectiveTypeParams(literal);
        List<Type.Parameter> params = callableTyper.functionParameters(literal);
        EffectSet effs = literalEffectSet(literal);
        Set<Integer> forwarded =
                TypeAnnotations.resolveForwardedParams(literal.effectPrefix(), params);
        Set<String> captured =
                TypeAnnotations.resolveCapturedCallings(literal.effectPrefix(), params).keySet();
        ResultInference.Frame frame = results.frame(literal);
        if (frame != null && frame.provisional != null) {
            return recordFunctionLiteral(
                    new Type.Function(
                            tparams, params, frame.provisional, effs, forwarded, captured),
                    literal);
        }
        if (results.isInnermost(literal)) {
            frame.recursive = true;
            Type result = slots.result(literal);
            if (result == null) {
                result = Type.NOTHING;
            }
            return recordFunctionLiteral(
                    new Type.Function(tparams, params, result, effs, forwarded, captured), literal);
        }
        for (BabbleParser.FunctionLiteralContext fn : results.through(literal)) {
            BabbleParser.DefExpressionContext def = owningDef(fn);
            if (def != null) {
                warn("Missing type: " + def.name.getText() + " (recursive)", def);
                walk.failedDefs.add(def);
            } else {
                warn("Missing type: function (recursive)", fn);
            }
        }
        return recordFunctionLiteral(
                new Type.Function(tparams, params, Type.ERROR, effs, forwarded, captured), literal);
    }

    private EffectSet literalEffectSet(BabbleParser.FunctionLiteralContext literal) {
        if (effectChecker == null) {
            return EffectSet.EMPTY;
        }
        EffectChecker.CallableSummary summary = effectChecker.visibleSummary(literal);
        if (summary != null) {
            return summary.effects();
        }
        if (!inFile(literal) && pass.session != null) {
            EffectChecker.CallableSummary remoteSummary =
                    pass.session.callableSummaries.get(literal);
            if (remoteSummary != null) {
                return remoteSummary.effects();
            }
        }
        return effectChecker.parseFunctionPrefix(literal, checkingEffects).toEffectSet();
    }

    static BabbleParser.DefExpressionContext owningDef(
            BabbleParser.FunctionLiteralContext literal) {
        return owningDefExpr(literal);
    }

    static BabbleParser.DefExpressionContext owningDefExpr(ParserRuleContext expr) {
        ParserRuleContext child = expr;
        while (child.getParent() instanceof BabbleParser.BlockExpressionContext block
                && block.block().expression().size() == 1) {
            child = block;
        }
        return child.getParent() instanceof BabbleParser.DefExpressionContext def
                        && def.value == child
                ? def
                : null;
    }

    static ParserRuleContext ownerOfParam(ParserRuleContext parameter) {
        ParserRuleContext parent = parameter.getParent();
        return parent != null ? parent.getParent() : null;
    }

    void subsumes(ParserRuleContext site, Type actual, Type expected) {
        callableTyper.subsumes(site, actual, expected);
    }

    void subsumes(ParserRuleContext site, ParserRuleContext target, Type actual, Type expected) {
        callableTyper.subsumes(site, target, actual, expected);
    }

    void coerce(ParserRuleContext site, Type actual, Type target) {
        callableTyper.coerce(site, actual, target);
    }

    void reportTypeMismatch(Type actual, Type expected, ParserRuleContext at) {
        callableTyper.reportTypeMismatch(actual, expected, at);
    }

    // ---------------------------------------------------------------- members

    /** A member's annotation, method signature, or inferred type. */
    Type memberType(TypeNode owner, TypeNode.Member member) {
        return memberType(owner, member, false);
    }

    /**
     * {@code probe} (the variance analysis, which asks while members are being typed): never
     * re-enters a member being typed, answering null for it (treated as invariant), and reads an
     * inferred member's slot without registering a dependency on it; a method or overload set not
     * typed yet is still typed, as when it is used.
     */
    private Type memberType(TypeNode owner, TypeNode.Member member, boolean probe) {
        if (!isLocal(member.declaration)) {
            Type imported = owner != null ? imported().memberType(owner, member.name) : null;
            return imported != null ? imported : Type.ERROR;
        }
        if (!inFile(member.declaration) && pass.session != null) {
            Type frozen = pass.session.memberTypes.get(member.declaration);
            if (frozen != null) {
                return frozen;
            }
        }
        Type declared = annotator.declaredType(member.declaration);
        if (declared != null) {
            return declared;
        }
        if (ScopeAnalysis.isParamDecl(member.declaration)) {
            return typeOfDeclaration(member.declaration);
        }
        if (member.function != null) {
            Type ready = walk.output.types.get(member.function);
            if (ready != null) {
                return ready;
            }
            boolean inProgressNow =
                    walk.inProgress.contains(member.declaration)
                            || walk.inProgress.contains(member.function);
            return probe && inProgressNow ? null : synth(member.function);
        }
        if (member.isOverload
                && member.declaration instanceof BabbleParser.DefExpressionContext def
                && def.value instanceof BabbleParser.OverloadExpressionContext ov) {
            Type ready = walk.output.types.get(ov);
            if (ready != null) {
                return ready;
            }
            return probe && (walk.inProgress.contains(def) || walk.inProgress.contains(ov))
                    ? null
                    : synth(ov);
        }
        if (member.declaration instanceof BabbleParser.DefExpressionContext def) {
            if (probe) {
                return slots.inferredType(SlotInference.MEMBERS, def);
            }
            slots.read(SlotInference.MEMBERS, def);
            Type inferred = slots.inferredType(SlotInference.MEMBERS, def);
            if (inferred != null) {
                return inferred;
            }
            if (!walk.inProgress.add(def)) {
                warn("Missing type: " + def.name.getText() + " (recursive)", def);
                walk.failedDefs.add(def);
                return Type.ERROR;
            }
            try {
                if (def.value == null) {
                    return Type.NULL;
                }
                Type value = synth(def.value);
                return value == Type.NOTHING ? Type.ERROR : value;
            } finally {
                walk.inProgress.remove(def);
            }
        }
        return Type.ERROR;
    }

    // ---------------------------------------------------------------- calls

    List<? extends ParserRuleContext> parameterDecls(Type.Function fn) {
        BabbleParser.FunctionLiteralContext lit = walk.output.functionLiterals.get(fn);
        return lit != null ? lit.fnParameters().fnParam() : null;
    }

    int constructorCount(TypeNode node) {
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

    boolean constructorIsPrivate(TypeNode node, int ctorIndex) {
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
    List<Type.Parameter> constructorParameters(TypeNode node, int ctorIndex) {
        if (node == null) {
            return List.of();
        }
        if (!(node.ctx instanceof BabbleParser.ClassExpressionContext cls) || !isLocal(cls)) {
            List<TypedModuleSummary.ConstructorSignature> sigs =
                    imported().constructorSignatures(node);
            if (sigs != null && ctorIndex >= 0 && ctorIndex < sigs.size()) {
                return sigs.get(ctorIndex).params();
            }
            if (ctorIndex == 0) {
                List<Type.Parameter> imported = imported().constructorParams(node);
                return imported != null ? imported : List.of();
            }
            return List.of();
        }
        TypeNode.Constructor ctor =
                ctorIndex >= 0 && ctorIndex < node.constructors.size()
                        ? node.constructors.get(ctorIndex)
                        : null;
        if (ctor == null || ctor.isPrimary) {
            if (cls.classParameters() == null) {
                return List.of();
            }
            ScopeNode scope = scopeOf(cls);
            EffectChecker.CallableSummary cs =
                    effectChecker != null
                            ? effectChecker.constructorSummary(node, Math.max(0, ctorIndex))
                            : null;
            List<BabbleParser.ClassParamContext> decls = cls.classParameters().classParam();
            int kwStart = ScopeAnalysis.keywordOnlyStart(cls.classParameters());
            List<Type.Parameter> result = new ArrayList<>(decls.size());
            for (int i = 0; i < decls.size(); i++) {
                BabbleParser.ClassParamContext parameter = decls.get(i);
                Type type = parameterType(parameter, scope);
                checkConstructorDefault(parameter.defaultValue, type);
                EffectChecker.ParamMods pm =
                        effectChecker != null
                                ? effectChecker.parseParamMods(parameter, checkingEffects)
                                : EffectChecker.ParamMods.NONE;
                // A primary-constructor parameter is stored as a field: not borrowed.
                result.add(
                        constructorParameter(
                                parameter.ID().getText(),
                                type,
                                parameter.defaultValue != null,
                                i >= kwStart,
                                false,
                                i,
                                cs,
                                pm,
                                false));
            }
            return result;
        }
        // Parameterized `init (params) -> (...)` constructor:
        BabbleParser.InitExpressionContext initCtx = ctor.initBlock;
        ScopeNode scope = scopeOf(initCtx);
        EffectChecker.CallableSummary cs =
                effectChecker != null ? effectChecker.constructorSummary(node, ctorIndex) : null;
        List<BabbleParser.FnParamContext> decls = initCtx.fnParameters().fnParam();
        int kwStart = ScopeAnalysis.keywordOnlyStart(initCtx.fnParameters());
        List<Type.Parameter> result = new ArrayList<>(decls.size());
        for (int i = 0; i < decls.size(); i++) {
            BabbleParser.FnParamContext parameter = decls.get(i);
            boolean rest = ScopeAnalysis.isParamRest(parameter);
            Type type =
                    rest
                            ? callableTyper.restElementType(parameter, scope)
                            : parameterType(parameter, scope);
            checkConstructorDefault(parameter.defaultValue, type);
            EffectChecker.ParamMods pm =
                    effectChecker != null
                            ? effectChecker.parseParamMods(
                                    parameter, checkingEffects && inFile(initCtx))
                            : EffectChecker.ParamMods.NONE;
            // An init parameter is borrowed unless declared shared or unique.
            result.add(
                    constructorParameter(
                            parameter.ID().getText(),
                            type,
                            parameter.defaultValue != null,
                            i >= kwStart,
                            rest,
                            i,
                            cs,
                            pm,
                            !pm.shared() && !pm.unique()));
        }
        return result;
    }

    /** Types a constructor parameter's default against the parameter, once. */
    private void checkConstructorDefault(BabbleParser.ExpressionContext defaultValue, Type type) {
        if (defaultValue != null && !walk.output.types.containsKey(defaultValue)) {
            Type actual = check(defaultValue, type != Type.ERROR ? type : null);
            if (type != Type.ERROR) {
                subsumes(defaultValue, null, actual, type);
                callableTyper.coerceSam(defaultValue, actual, type);
            }
        }
    }

    /**
     * Constructor parameter {@code i}: its modifiers from the constructor's inferred summary where
     * it has one, else from its declaration ({@code borrowByDefault} when undeclared).
     */
    private static Type.Parameter constructorParameter(
            String name,
            Type type,
            boolean optional,
            boolean keywordOnly,
            boolean rest,
            int i,
            EffectChecker.CallableSummary cs,
            EffectChecker.ParamMods pm,
            boolean borrowByDefault) {
        boolean mut = cs != null && i < cs.mutParams().length ? cs.mutParams()[i] : pm.mut();
        boolean borrow =
                cs != null && i < cs.borrowParams().length ? cs.borrowParams()[i] : borrowByDefault;
        boolean unique =
                cs != null && i < cs.uniqueParams().length ? cs.uniqueParams()[i] : pm.unique();
        return new Type.Parameter(
                name, type, optional, keywordOnly, rest, mut, borrow, pm.shared(), unique);
    }

    Type.Function constructorFunctionType(
            TypeNode node,
            int ctorIndex,
            List<Type.TypeVar> classVars,
            List<Type> explicitTypeArgs) {
        List<Type.Parameter> params = constructorParameters(node, ctorIndex);
        Type result;
        List<Type.TypeVar> freeVars;
        if (explicitTypeArgs != null && !explicitTypeArgs.isEmpty()) {
            Map<Type.TypeVar, Type> env = new HashMap<>();
            for (int i = 0; i < explicitTypeArgs.size() && i < classVars.size(); i++) {
                env.put(classVars.get(i), explicitTypeArgs.get(i));
            }
            List<Type.Parameter> substituted = new ArrayList<>(params.size());
            for (Type.Parameter p : params) {
                substituted.add(p.withType(algebra.substitute(p.type(), env)));
            }
            params = substituted;
            freeVars = List.of();
            result = new Type.Instance(node, explicitTypeArgs);
        } else if (classVars.isEmpty()) {
            freeVars = List.of();
            result = new Type.Instance(node);
        } else {
            freeVars = classVars;
            result = new Type.Instance(node, List.copyOf(classVars));
        }
        EffectChecker.CallableSummary cs =
                effectChecker != null ? effectChecker.constructorSummary(node, ctorIndex) : null;
        EffectSet effs = cs != null ? cs.effects() : EffectSet.EMPTY;
        Set<Integer> forwarded = Set.of();
        if (ctorIndex >= 0
                && ctorIndex < node.constructors.size()
                && node.constructors.get(ctorIndex).initBlock != null) {
            forwarded =
                    TypeAnnotations.resolveForwardedParams(
                            node.constructors.get(ctorIndex).initBlock.effectPrefix(), params);
        }
        return new Type.Function(freeVars, params, result, effs, forwarded, Set.of());
    }

    void checkConstructorOverloadConflicts(TypeNode node) {
        if (node == null || node.constructors.size() < 2) {
            return;
        }
        List<Type.TypeVar> classVars = annotator.typeVarsOf(node);
        List<Type.Function> alts = new ArrayList<>(node.constructors.size());
        for (int i = 0; i < node.constructors.size(); i++) {
            alts.add(constructorFunctionType(node, i, classVars, List.of()));
        }
        String err = OverloadSolver.checkWellFormed(algebra, node.name, alts);
        if (err != null) {
            ParserRuleContext at = node.constructors.get(1).ctx;
            warn(err, at != null ? at : node.ctx);
        }
    }

    Type parameterType(ParserRuleContext parameter, ScopeNode scope) {
        BabbleParser.TypeContext paramType = ScopeAnalysis.paramType(parameter);
        if (paramType != null) {
            return annotator.annotation(paramType, scope);
        }
        if (!inFile(parameter) && pass.session != null) {
            Type frozen = pass.session.declarationTypes.get(parameter);
            if (frozen != null) {
                return frozen;
            }
        }
        if (walk.output.declarationTypes.containsKey(parameter)) {
            return walk.output.declarationTypes.get(parameter);
        }
        Type defType = null;
        BabbleParser.ExpressionContext defVal = ScopeAnalysis.paramDefault(parameter);
        if (defVal != null) {
            defType = synth(defVal);
            if (defType != Type.NULL && !isUnresolved(defType)) {
                walk.output.declarationTypes.put(parameter, defType);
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
                    walk.output.declarationTypes.put(parameter, inferred);
                    return inferred;
                }
            }
        }
        return Type.ERROR;
    }

    static boolean isUnresolved(Type type) {
        return type == Type.ERROR || type == Type.NOTHING;
    }

    void effectDiagnostic(String message, ParserRuleContext at) {
        if (!inFile(at)) {
            return;
        }
        diagSink.addEffectDiagnostic(
                at.getStart().getLine(), at.getStart().getCharPositionInLine() + 1, message);
    }

    void effectDiagnostic(String message, org.babblelang.analysis.typed.SourceSpan at) {
        if (at == null || !at.hasLocation()) {
            return;
        }
        diagSink.addEffectDiagnostic(at.line(), at.column(), message);
    }

    ScopeNode occurrenceScopeOf(ParserRuleContext ctx) {
        ScopeNode occ = facts.occurrenceScope(ctx);
        return occ != null ? occ : scopeOf(ctx);
    }

    boolean isReassigned(ParserRuleContext decl) {
        return ScopeAnalysis.isVar(decl);
    }

    AxiomData.AxiomTable exportedAxioms() {
        return effectChecker != null ? effectChecker.exportedAxioms() : AxiomData.AxiomTable.EMPTY;
    }
}
