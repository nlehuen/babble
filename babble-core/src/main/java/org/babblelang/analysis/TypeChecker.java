package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.parser.BabbleParser;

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
        final List<BabbleParser.BreakExpressionContext> breaks = new ArrayList<>();
        final List<Type> breakTypes = new ArrayList<>();
        boolean hasBareBreak;

        LoopContext(Type expected) {
            this.expected = expected;
        }
    }

    ForIterableInfo forIterableInfo(BabbleParser.ForExpressionContext ctx) {
        return walk.forInfos.get(ctx);
    }

    final ResultInference results = new ResultInference();

    Type catchTargetType(BabbleParser.CatchClauseContext ctx) {
        return walk.catchTargetTypes.get(ctx);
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
        walk.resolvedOverloadCalls.put(ctx, call);
    }

    void recordConstructorCall(BabbleParser.CallContext ctx, int ctorIndex, boolean delegating) {
        walk.resolvedConstructorIndices.put(ctx, ctorIndex);
        pass.analysis.calls().setConstructorIndex(ctx, ctorIndex, delegating);
    }

    Integer resolvedConstructorIndex(BabbleParser.CallContext ctx) {
        return walk.resolvedConstructorIndices.get(ctx);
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
    final java.util.Deque<List<org.babblelang.analysis.model.TensorShape.DimConstraint>>
            dimConstraintStack = new java.util.ArrayDeque<>();

    List<org.babblelang.analysis.model.TensorShape.DimConstraint> activeDimConstraints() {
        List<org.babblelang.analysis.model.TensorShape.DimConstraint> envDims =
                walk.env.dimConstraints();
        List<org.babblelang.analysis.model.TensorShape.DimConstraint> pathDimsCons =
                pathDims.activePathConstraints();
        if (dimConstraintStack.isEmpty() && envDims.isEmpty() && pathDimsCons.isEmpty()) {
            return List.of();
        }
        List<org.babblelang.analysis.model.TensorShape.DimConstraint> out = new ArrayList<>();
        for (List<org.babblelang.analysis.model.TensorShape.DimConstraint> frame :
                dimConstraintStack) {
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
    BabbleParser.FileContext file;
    private TypedModuleSummary builtSummary;
    private Map<ParserRuleContext, Integer> emittedCallableIds = Map.of();
    private Map<ParserRuleContext, org.babblelang.analysis.typed.BindingId> emittedDeclBindings =
            Map.of();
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
                        public boolean isJavaMethodMut(
                                Class<?> owner, java.lang.reflect.Method method) {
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
                        public List<org.babblelang.analysis.model.TensorShape.DimConstraint>
                                activeDimConstraints() {
                            return TypeChecker.this.activeDimConstraints();
                        }

                        @Override
                        public void derived(Type.Function from, Type.Function to) {
                            BabbleParser.FunctionLiteralContext literal =
                                    walk.functionLiterals.get(from);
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
            Map<java.lang.reflect.TypeVariable<?>, Type> ownerEnv =
                    JavaTypeBridge.javaTypeEnv(jm.owner(), jm.typeArguments());
            Map<java.lang.reflect.TypeVariable<?>, org.babblelang.analysis.model.Capability>
                    ownerCapEnv = JavaCapabilityEnv.build(jm.owner(), jm.typeArgCapabilities());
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
                org.babblelang.analysis.model.Capability retCap =
                        JavaCapabilityEnv.capOf(m.getGenericReturnType(), ownerCapEnv);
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
                    org.babblelang.analysis.typed.TypedProgramTree inferredTree =
                            emitTypedTree(file, captureAstOrigins);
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
                    for (BabbleParser.FunctionLiteralContext function : walk.functions) {
                        callableTyper.checkResult(function);
                    }
                    members.checkInterfaces();
                    diag.checkMissingTypes(file);
                    reportSilentRecursiveResults();
                    org.babblelang.analysis.typed.TypedProgramTree finalTree =
                            emitTypedTree(file, captureAstOrigins);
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

    private org.babblelang.analysis.typed.TypedProgramTree emitTypedTree(
            BabbleParser.FileContext file, boolean captureAstOrigins) {
        org.babblelang.analysis.typed.TypedProgramTree tree =
                walk.emitTree(pass, this, file, captureAstOrigins);
        this.emittedCallableIds = walk.callableIds;
        this.emittedDeclBindings = walk.declBindings;
        pass.analysis.setTypedTree(tree);
        return tree;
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
            public org.babblelang.analysis.model.Capability exprCapability(int nodeId) {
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

    private void publishTailCalls(org.babblelang.analysis.typed.TypedProgramTree tree) {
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
            org.babblelang.analysis.typed.TypedProgramTree roundTree =
                    emitTypedTree(file, pass.loweringSink.wantsAstOrigin());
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
        for (Map.Entry<ParserRuleContext, Type> e : walk.types.entrySet()) {
            ParserRuleContext ctx = e.getKey();
            if (Type.anyMatch(e.getValue(), t -> t == Type.ERROR)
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
     * The type of the file's last statement, for {@code :type} in the interactive mode (BIP004 §9).
     */
    private void publishResultType(BabbleParser.FileContext file) {
        List<BabbleParser.ExpressionContext> statements = file.expression();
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
        boolean isWasm = AxiomParser.isWasmImportAxiom(ctx);
        if (!AxiomParser.isBabbleNameAxiom(ctx) && !isWasm) {
            return null;
        }
        if (!reportErrors && walk.babbleAxiomTypes.containsKey(ctx)) {
            return walk.babbleAxiomTypes.get(ctx);
        }
        if (AxiomParser.isBabbleValueAxiom(ctx)) {
            if (ctx.EXPORT() != null || ctx.typeParameters() != null) {
                walk.babbleAxiomTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
            BabbleParser.AxiomValueTypeContext avt = ctx.axiomType().axiomValueType();
            Type valType = annotator.axiomValueAnnotation(avt, scope);
            if (valType == null) {
                valType = Type.ERROR;
            }
            org.babblelang.analysis.model.Capability valCap =
                    valType == Type.ERROR || isDeeplyImmutable(valType)
                            ? org.babblelang.analysis.model.Capability.CONST_SHARED
                            : annotator.resolveCapOrReport(
                                    avt.capPrefix().isEmpty() ? null : avt.capPrefix(0),
                                    org.babblelang.analysis.model.Capability.Position.STORED,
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
            walk.declarationTypes.put(declaration, declared);
            return declared;
        }
        if (ScopeAnalysis.isParamDecl(declaration)
                && ScopeAnalysis.paramType(declaration) != null) {
            Type declared;
            if (ScopeAnalysis.isParamRest(declaration)) {
                org.babblelang.analysis.model.QualType qt =
                        annotator.qualAnnotation(
                                ScopeAnalysis.paramType(declaration),
                                scopeOf(declaration),
                                org.babblelang.analysis.model.Capability.Position.PARAM);
                declared = qt.type();
                if (declared instanceof Type.TypeVar tv && tv.isVariadic()) {
                    org.babblelang.analysis.model.Capability elemCap =
                            qt.capability().isMut()
                                    ? org.babblelang.analysis.model.Capability.MUT_SHARED
                                    : qt.capability().isBorrowed()
                                            ? org.babblelang.analysis.model.Capability
                                                    .CONST_BORROWED
                                            : org.babblelang.analysis.model.Capability.CONST_SHARED;
                    declared = new Type.Tuple(List.of(new Type.TupleElem(tv, elemCap, true)));
                } else if (declared != Type.ERROR) {
                    if (ScopeAnalysis.isParamRestNullable(declaration)) {
                        declared = Type.nullable(declared);
                    }
                    org.babblelang.analysis.model.Capability storedElemCap =
                            qt.capability().isMut()
                                    ? org.babblelang.analysis.model.Capability.MUT_SHARED
                                    : org.babblelang.analysis.model.Capability.CONST_SHARED;
                    declared =
                            new Type.JavaInstance(
                                    Iterable.class, List.of(declared), List.of(storedElemCap));
                }
            } else {
                declared = annotator.declaredType(declaration);
                if (declaration instanceof BabbleParser.FnParamContext
                        && ownerOfParam(declaration)
                                instanceof BabbleParser.FunctionLiteralContext fnLit) {
                    declared = pathDims.instantiateBodyParams(fnLit, declared);
                }
            }
            walk.declarationTypes.put(declaration, declared);
            return declared;
        }
        if (declaration instanceof BabbleParser.DefExpressionContext def) {
            BabbleParser.FunctionLiteralContext literal =
                    CallableTyper.unwrapFunctionLiteral(def.value);
            if (literal != null && (results.isInferring(literal))) {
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
                && !(declaration instanceof BabbleParser.DefExpressionContext def
                        && !ScopeAnalysis.isVar(def)
                        && (CallableTyper.unwrapFunctionLiteral(def.value) != null
                                || ScopeAnalysis.unwrap(def.value)
                                        instanceof BabbleParser.OverloadExpressionContext))) {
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
                    Type litCached = walk.types.get(literal);
                    if (litCached != null) {
                        return litCached;
                    }
                }
                if (ScopeAnalysis.unwrap(def.value)
                        instanceof BabbleParser.OverloadExpressionContext ov) {
                    Type ovCached = walk.types.get(ov);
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
                    type =
                            (ScopeAnalysis.isVar(def) || isReassigned(def))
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
        Type cached = walk.types.get(ctx);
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
            walk.types.put(ctx, type);
            return type;
        } finally {
            walk.inProgress.remove(ctx);
        }
    }

    private Type.Function recordFunctionLiteral(
            Type.Function fn, BabbleParser.FunctionLiteralContext literal) {
        if (inFile(literal)) {
            walk.functionLiterals.put(fn, literal);
        }
        return fn;
    }

    /** The type of a function literal: its parameters and annotated or inferred result. */
    Type.Function signature(BabbleParser.FunctionLiteralContext literal, Type expected) {
        callableTyper.applyContextualType(literal, expected);
        pathDims.pushDepFnParams();
        List<Type.Parameter> params;
        Type result;
        org.babblelang.analysis.model.Capability retCap;
        try {
            params = callableTyper.functionParameters(literal);
            callableTyper.typeDefaultValues(literal);
            if (literal.type() != null) {
                org.babblelang.analysis.model.QualType qt =
                        annotator.qualAnnotation(
                                literal.type(),
                                scopeOf(literal),
                                org.babblelang.analysis.model.Capability.Position.RETURN);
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
                        TypeAnnotations.resolveForwardedParams(literal.effectPrefix(), params),
                        TypeAnnotations.resolveCapturedCallings(literal.effectPrefix(), params)
                                .keySet(),
                        annotator.dimConstraintsOf(literal)),
                literal);
    }

    private org.babblelang.analysis.model.Capability inferredReturnCapability(
            BabbleParser.FunctionLiteralContext literal, Type result) {
        if (isDeeplyImmutable(result)) {
            return org.babblelang.analysis.model.Capability.CONST_SHARED;
        }
        CallableSummary summary = visibleSummaryOf(literal);
        if (summary != null && summary.returnCapability() != null) {
            return summary.returnCapability();
        }
        return org.babblelang.analysis.model.Capability.CONST_BORROWED;
    }

    /**
     * The signature of a literal with an annotated result, from its parameters and annotation
     * alone, without typing its default values or body.
     */
    private Type.Function declaredSignature(BabbleParser.FunctionLiteralContext literal) {
        pathDims.pushDepFnParams();
        List<Type.Parameter> params;
        org.babblelang.analysis.model.QualType qt;
        try {
            params = callableTyper.functionParameters(literal);
            qt =
                    annotator.qualAnnotation(
                            literal.type(),
                            scopeOf(literal),
                            org.babblelang.analysis.model.Capability.Position.RETURN);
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
                        TypeAnnotations.resolveForwardedParams(literal.effectPrefix(), params),
                        TypeAnnotations.resolveCapturedCallings(literal.effectPrefix(), params)
                                .keySet(),
                        annotator.dimConstraintsOf(literal)),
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
        org.babblelang.analysis.model.Capability retCap =
                literal.type() != null
                        ? annotator
                                .qualAnnotation(
                                        literal.type(),
                                        scopeOf(literal),
                                        org.babblelang.analysis.model.Capability.Position.RETURN)
                                .capability()
                        : (effs.uniqueResult()
                                ? org.babblelang.analysis.model.Capability.MUT_UNIQUE
                                : org.babblelang.analysis.model.Capability.CONST_BORROWED);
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
                new Type.Function(tparams, params, Type.ERROR, retCap, effs, forwarded, captured),
                literal);
    }

    CallableSummary visibleSummaryOf(BabbleParser.FunctionLiteralContext literal) {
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

    int emittedCallableIdOf(ParserRuleContext ctx) {
        if (ctx == null) {
            return -1;
        }
        return emittedCallableIds.getOrDefault(ctx, -1);
    }

    TypedModuleSummary.CallableEffectTemplate buildCallableTemplate(
            BabbleParser.FunctionLiteralContext literal, Type.Function fnType) {
        if (effectChecker == null || literal == null) {
            return null;
        }
        Integer cid = emittedCallableIds.get(literal);
        return cid != null ? effectChecker.buildCallableTemplate(cid, fnType) : null;
    }

    Map<ParserRuleContext, CallableSummary> committedCallableSummaries() {
        Map<ParserRuleContext, CallableSummary> out = new java.util.IdentityHashMap<>();
        if (pass.session != null) {
            out.putAll(pass.session.callableSummaries);
        }
        if (effectChecker != null) {
            for (Map.Entry<ParserRuleContext, Integer> e : emittedCallableIds.entrySet()) {
                CallableSummary s = effectChecker.visibleSummary(e.getValue());
                if (s != null) {
                    out.put(e.getKey(), s);
                }
            }
        }
        return out;
    }

    Map<ParserRuleContext, org.babblelang.analysis.model.Capability>
            committedDeclarationCapabilities() {
        Map<ParserRuleContext, org.babblelang.analysis.model.Capability> out = new HashMap<>();
        if (pass.session != null) {
            out.putAll(pass.session.declarationCapabilities);
        }
        if (effectChecker != null) {
            for (Map.Entry<ParserRuleContext, org.babblelang.analysis.typed.BindingId> e :
                    emittedDeclBindings.entrySet()) {
                org.babblelang.analysis.model.Capability c =
                        effectChecker.bindingCapabilities.get(e.getValue());
                if (c != null) {
                    out.put(
                            e.getKey(),
                            c.isUnique()
                                    ? (c.isConst()
                                            ? org.babblelang.analysis.model.Capability.CONST_SHARED
                                            : org.babblelang.analysis.model.Capability.MUT_SHARED)
                                    : c);
                }
            }
        }
        return out;
    }

    private EffectSet literalEffectSet(BabbleParser.FunctionLiteralContext literal) {
        if (effectModifiers == null) {
            return EffectSet.EMPTY;
        }
        CallableSummary summary = visibleSummaryOf(literal);
        if (summary != null) {
            return summary.effects();
        }
        return effectModifiers.parseFunctionPrefix(literal, checkingEffects).toEffectSet();
    }

    static BabbleParser.DefExpressionContext owningDef(
            BabbleParser.FunctionLiteralContext literal) {
        return owningDefExpr(literal);
    }

    static BabbleParser.DefExpressionContext owningDefExpr(ParserRuleContext expr) {
        ParserRuleContext child = expr;
        while (ScopeAnalysis.parent(child) instanceof BabbleParser.BlockContext block
                && block.expression().size() == 1
                && block.getParent() instanceof BabbleParser.BlockExpressionContext blockExpr) {
            child = blockExpr;
        }
        return ScopeAnalysis.parent(child) instanceof BabbleParser.DefExpressionContext def
                        && ScopeAnalysis.isDefValue(def, child)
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

    void subsumesBorrow(ParserRuleContext site, Type actual, Type expected) {
        callableTyper.subsumesBorrow(site, actual, expected);
    }

    void subsumesBorrow(
            ParserRuleContext site, ParserRuleContext target, Type actual, Type expected) {
        callableTyper.subsumesBorrow(site, target, actual, expected);
    }

    void coerce(ParserRuleContext site, Type actual, Type target) {
        callableTyper.coerce(site, actual, target);
    }

    void reportTypeMismatch(Type actual, Type expected, ParserRuleContext at) {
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
            Type imported = owner != null ? imported().memberType(owner, memberDesc.name) : null;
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
            if (member.declaration instanceof BabbleParser.DefExpressionContext defCtx
                    && defCtx.type() != null
                    && member.descriptor != null) {
                org.babblelang.analysis.model.QualType qt =
                        annotator.qualAnnotation(
                                defCtx.type(),
                                scopeOf(defCtx),
                                org.babblelang.analysis.model.Capability.Position.STORED);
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
                && member.declaration instanceof BabbleParser.DefExpressionContext def
                && ScopeAnalysis.unwrap(def.value)
                        instanceof BabbleParser.OverloadExpressionContext ov) {
            Type ready = walk.types.get(ov);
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
        BabbleParser.FunctionLiteralContext lit = walk.functionLiterals.get(fn);
        return lit != null ? lit.fnParameters().fnParam() : null;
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
        if (node == null) {
            return List.of();
        }
        TypeNode tn = pass.typeNode(node);
        if (tn == null
                || !(tn.ctx instanceof BabbleParser.ClassExpressionContext cls)
                || !isLocal(cls)) {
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
                ctorIndex >= 0 && ctorIndex < tn.constructors.size()
                        ? tn.constructors.get(ctorIndex)
                        : null;
        if (ctor == null || ctor.isPrimary) {
            if (cls.classParameters() == null) {
                return List.of();
            }
            ScopeNode scope = scopeOf(cls);

            List<BabbleParser.ClassParamContext> decls = cls.classParameters().classParam();
            int kwStart = ScopeAnalysis.keywordOnlyStart(cls.classParameters());
            List<Type.Parameter> result = new ArrayList<>(decls.size());
            pathDims.pushDepHeader(node);
            try {
                for (int i = 0; i < decls.size(); i++) {
                    BabbleParser.ClassParamContext parameter = decls.get(i);
                    Type type;
                    org.babblelang.analysis.model.Capability cap;
                    boolean isFieldParam;
                    if (parameter.type() != null) {
                        isFieldParam =
                                cls.RECORD() != null
                                        || parameter.DEF() != null
                                        || parameter.VAR() != null;
                        org.babblelang.analysis.model.QualType qt =
                                annotator.qualAnnotation(
                                        parameter.type(),
                                        scope,
                                        isFieldParam
                                                ? org.babblelang.analysis.model.Capability.Position
                                                        .STORED
                                                : org.babblelang.analysis.model.Capability.Position
                                                        .PARAM);
                        type = qt.type();
                        cap = qt.capability();
                    } else {
                        type = parameterType(parameter, scope);
                        isFieldParam =
                                cls.RECORD() != null
                                        || parameter.DEF() != null
                                        || parameter.VAR() != null;
                        cap =
                                isFieldParam
                                        ? org.babblelang.analysis.model.Capability.CONST_SHARED
                                        : org.babblelang.analysis.model.Capability.CONST_BORROWED;
                    }
                    walk.declaredCapabilities.put(parameter, cap);
                    String paramName = parameter.ident().getText();
                    TypeDescriptor.Member memberDesc = node.members.get(paramName);
                    if (isFieldParam && memberDesc != null) {
                        memberDesc.capability = cap;
                    }
                    if (isFieldParam && parameter.VAR() == null) {
                        pathDims.bindDepHeaderField(paramName, type);
                    }
                    checkConstructorDefault(parameter.defaultValue, type);
                    result.add(
                            new Type.Parameter(
                                    paramName,
                                    type,
                                    parameter.defaultValue != null,
                                    i >= kwStart,
                                    false,
                                    cap));
                }
            } finally {
                pathDims.popDepHeader();
            }
            return result;
        }
        // Parameterized `init (params) -> (...)` constructor:
        BabbleParser.InitExpressionContext initCtx = ctor.initBlock;
        ScopeNode scope = scopeOf(initCtx);
        CallableSummary cs =
                effectChecker != null ? effectChecker.constructorSummary(node, ctorIndex) : null;
        List<BabbleParser.FnParamContext> decls = initCtx.fnParameters().fnParam();
        int kwStart = ScopeAnalysis.keywordOnlyStart(initCtx.fnParameters());
        List<Type.Parameter> result = new ArrayList<>(decls.size());
        for (int i = 0; i < decls.size(); i++) {
            BabbleParser.FnParamContext parameter = decls.get(i);
            boolean rest = ScopeAnalysis.isParamRest(parameter);
            Type type;
            org.babblelang.analysis.model.Capability cap;
            if (!rest && parameter.type() != null) {
                org.babblelang.analysis.model.QualType qt =
                        annotator.qualAnnotation(
                                parameter.type(),
                                scope,
                                org.babblelang.analysis.model.Capability.Position.PARAM);
                type = qt.type();
                cap = qt.capability();
                walk.declaredCapabilities.put(parameter, cap);
            } else {
                type =
                        rest
                                ? callableTyper.restElementType(parameter, scope)
                                : parameterType(parameter, scope);
                EffectChecker.ParamMods pm =
                        effectModifiers != null
                                ? effectModifiers.parseParamMods(
                                        parameter, checkingEffects && inFile(initCtx))
                                : EffectChecker.ParamMods.NONE;
                Type.Parameter p =
                        constructorParameter(
                                parameter.ident().getText(),
                                type,
                                parameter.defaultValue != null,
                                i >= kwStart,
                                rest,
                                i,
                                cs,
                                pm,
                                !pm.shared() && !pm.unique());
                cap = p.capability();
            }
            checkConstructorDefault(parameter.defaultValue, type);
            result.add(
                    new Type.Parameter(
                            parameter.ident().getText(),
                            type,
                            parameter.defaultValue != null,
                            i >= kwStart,
                            rest,
                            cap));
        }
        return result;
    }

    /** Types a constructor parameter's default against the parameter, once. */
    private void checkConstructorDefault(BabbleParser.ExpressionContext defaultValue, Type type) {
        if (defaultValue != null && !walk.types.containsKey(defaultValue)) {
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
            CallableSummary cs,
            EffectChecker.ParamMods pm,
            boolean borrowByDefault) {
        boolean mut = (cs != null && i < cs.mutParams().length) ? cs.mutParams()[i] : pm.mut();
        boolean borrow =
                (cs != null && i < cs.borrowParams().length)
                        ? cs.borrowParams()[i]
                        : borrowByDefault;
        boolean unique =
                (cs != null && i < cs.uniqueParams().length) ? cs.uniqueParams()[i] : pm.unique();
        return new Type.Parameter(
                name, type, optional, keywordOnly, rest, mut, borrow, pm.shared(), unique);
    }

    Type.Function constructorFunctionType(
            TypeDescriptor node,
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
            List<Type.Parameter> substituted =
                    TuplePackAlgebra.substituteFunctionParams(
                            algebra, new Type.Function(params, Type.ANY), env);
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
        CallableSummary cs =
                effectChecker != null ? effectChecker.constructorSummary(node, ctorIndex) : null;
        EffectSet effs = cs != null ? cs.effects() : EffectSet.EMPTY;
        Set<Integer> forwarded = Set.of();
        TypeNode tn = pass.typeNode(node);
        if (tn != null
                && ctorIndex >= 0
                && ctorIndex < tn.constructors.size()
                && tn.constructors.get(ctorIndex).initBlock != null) {
            forwarded =
                    TypeAnnotations.resolveForwardedParams(
                            tn.constructors.get(ctorIndex).initBlock.effectPrefix(), params);
        }
        org.babblelang.analysis.model.Capability retCap =
                isDeeplyImmutable(result)
                        ? org.babblelang.analysis.model.Capability.CONST_SHARED
                        : org.babblelang.analysis.model.Capability.MUT_UNIQUE;
        return new Type.Function(freeVars, params, result, retCap, effs, forwarded, Set.of());
    }

    void checkConstructorOverloadConflicts(TypeNode node) {
        if (node == null || node.constructors.size() < 2) {
            return;
        }
        List<Type.TypeVar> classVars = annotator.typeVarsOf(node.descriptor);
        List<Type.Function> alts = new ArrayList<>(node.constructors.size());
        for (int i = 0; i < node.constructors.size(); i++) {
            alts.add(constructorFunctionType(node.descriptor, i, classVars, List.of()));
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
            boolean storedParam = false;
            if (parameter instanceof BabbleParser.ClassParamContext cp) {
                storedParam =
                        cp.DEF() != null
                                || cp.VAR() != null
                                || (cp.getParent() != null
                                        && cp.getParent().getParent()
                                                instanceof BabbleParser.ClassExpressionContext cls
                                        && cls.RECORD() != null);
            }
            org.babblelang.analysis.model.Capability.Position pos =
                    storedParam
                            ? org.babblelang.analysis.model.Capability.Position.STORED
                            : org.babblelang.analysis.model.Capability.Position.PARAM;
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
        BabbleParser.ExpressionContext defVal = ScopeAnalysis.paramDefault(parameter);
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

    void effectDiagnostic(String message, ParserRuleContext at) {
        if (!inFile(at)) {
            return;
        }
        diagSink.addEffectDiagnostic(DiagnosticHints.effectDiagnostic(message, at, this));
    }

    void effectDiagnostic(String message, org.babblelang.common.SourceSpan at) {
        if (at == null || !at.hasLocation()) {
            return;
        }
        diagSink.addEffectDiagnostic(
                DiagnosticHints.spanDiagnostic(
                        message,
                        at,
                        org.babblelang.diagnostics.Severity.ERROR,
                        pass.analysis.sourceName()));
    }

    ScopeNode occurrenceScopeOf(ParserRuleContext ctx) {
        ScopeNode occ = facts.occurrenceScope(ctx);
        return occ != null ? occ : scopeOf(ctx);
    }

    boolean isReassigned(ParserRuleContext decl) {
        return ScopeAnalysis.isVar(decl);
    }

    AxiomData.AxiomTable exportedAxioms() {
        return effectModifiers != null
                ? effectModifiers.exportedAxioms()
                : AxiomData.AxiomTable.EMPTY;
    }
}
