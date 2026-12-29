package org.babblelang.analysis;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.lowering.CallArgumentBugAnalyzer;
import org.babblelang.analysis.lowering.GenericTypeParamAnalyzer;
import org.babblelang.analysis.lowering.LoweringAnalyzer;
import org.babblelang.analysis.lowering.TypedBugPatternAnalyzer;
import org.babblelang.analysis.lowering.UnusedDeclarationAnalyzer;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstType;
import org.babblelang.ast.AstWalk;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;

/**
 * Diagnostics, widening provenance notes, missing-type verification, and {@code is}-target /
 * erased-array checks for {@link TypeChecker}.
 */
final class TypeCheckDiagnostics {
    private final TypeChecker checker;

    TypeCheckDiagnostics(TypeChecker checker) {
        this.checker = checker;
    }

    void warn(String message, AstNode at) {
        if (!inFile(at)) {
            // In a session, typing a name can lead into an earlier input, reported when it was one.
            return;
        }
        if (!message.startsWith("Missing type")
                && !message.startsWith("Unknown type")
                && !message.startsWith("Integer out of range")) {
            String note = wideningNote(at);
            if (note != null) {
                message += note;
            }
        }
        checker.diagSink.addDiagnostic(DiagnosticHints.typeDiagnostic(message, at, checker));
    }

    void warn(String message, org.babblelang.common.SourceSpan span) {
        if (span == null || !span.hasLocation()) {
            return;
        }
        checker.diagSink.addDiagnostic(
                DiagnosticHints.spanDiagnostic(
                        message,
                        span,
                        org.babblelang.diagnostics.Severity.ERROR,
                        checker.pass.analysis.sourceName()));
    }

    private String wideningNote(AstNode at) {
        int line = at.line();
        String note = findWideningNote(at, line);
        if (note != null) {
            return note;
        }
        if (checker.parent(at) instanceof AstExpr.Assign assign && at == assign.value()) {
            return assignmentWideningNote(assign, line);
        }
        if (at instanceof AstExpr.Assign assign) {
            return assignmentWideningNote(assign, line);
        }
        return null;
    }

    /**
     * The first note found in {@code tree}, innermost names first, then the parameters of a call's
     * function.
     */
    private String findWideningNote(AstNode tree, int diagnosticLine) {
        if (tree instanceof AstExpr.Ident id) {
            String note = noteForName(id, id.name(), null, diagnosticLine);
            if (note != null) {
                return note;
            }
        } else if (tree instanceof AstExpr.Select sel) {
            String note = noteForName(sel, sel.member(), sel.target(), diagnosticLine);
            if (note != null) {
                return note;
            }
        } else if (tree instanceof AstExpr.Assign assign) {
            String note = assignmentWideningNote(assign, diagnosticLine);
            if (note != null) {
                return note;
            }
        }
        String[] found = {null};
        AstWalk.forEachChild(
                tree,
                child -> {
                    if (found[0] == null) {
                        found[0] = findWideningNote(child, diagnosticLine);
                    }
                });
        if (found[0] != null) {
            return found[0];
        }
        if (tree instanceof AstExpr.Call call
                && checker.walk.types.get(call.callee()) instanceof FunctionType fn) {
            AstExpr.Fn lit = checker.walk.functionLiterals.get(fn);
            if (lit != null) {
                for (AstExpr.Param param : lit.params()) {
                    String note =
                            wideningNote(
                                    param.name(),
                                    checker.slots.widening(SlotInference.PARAMS, param),
                                    null,
                                    diagnosticLine);
                    if (note != null) {
                        return note;
                    }
                }
            }
        }
        return null;
    }

    private String assignmentWideningNote(AstExpr.Assign assign, int diagnosticLine) {
        if (ScopeAnalysis.assignIndexTarget(assign) != null) {
            return null;
        }
        return noteForName(
                assign,
                ScopeAnalysis.assignName(assign),
                ScopeAnalysis.assignReceiver(assign),
                diagnosticLine);
    }

    /**
     * Why {@code name} (a local, or a member of {@code receiver}) has a type wider than at the line
     * of the diagnostic: a later call widened the parameter, or a later assignment the slot.
     */
    private String noteForName(
            AstNode occurrence, String name, AstNode receiver, int diagnosticLine) {
        AstNode declaration;
        int slotKind;
        if (receiver == null) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(occurrence);
            declaration =
                    scope != null
                                    && TypeChecker.resolveName(occurrence, name, scope)
                                            instanceof AstNode decl
                            ? decl
                            : null;
            slotKind = SlotInference.DEFS;
        } else {
            org.babblelang.analysis.model.TypeDescriptor.Member member =
                    MemberTypes.targetMember(checker.walk.types.get(receiver), name);
            TypeNode.Member astMember = checker.pass.memberNode(member);
            declaration = astMember != null ? astMember.declaration : null;
            slotKind = SlotInference.MEMBERS;
        }
        return declaration == null
                ? null
                : wideningNote(
                        name,
                        checker.slots.widening(SlotInference.PARAMS, declaration),
                        checker.slots.widening(slotKind, declaration),
                        diagnosticLine);
    }

    private static String wideningNote(
            String name,
            TypeChecker.Widening call,
            TypeChecker.Widening assignment,
            int diagnosticLine) {
        if (call != null && call.line() > diagnosticLine) {
            return " ("
                    + name
                    + " is "
                    + call.type()
                    + " because of the call at line "
                    + call.line()
                    + ")";
        }
        if (assignment != null && assignment.line() > diagnosticLine) {
            return " ("
                    + name
                    + " is "
                    + assignment.type()
                    + " because of the assignment at line "
                    + assignment.line()
                    + ")";
        }
        return null;
    }

    void analysisWarn(String message, AstNode at) {
        if (!inFile(at)) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        checker.diagSink.addWarning(
                DiagnosticHints.spanDiagnostic(
                        message,
                        AstSpans.of(src, at),
                        org.babblelang.diagnostics.Severity.WARNING,
                        src));
    }

    boolean inFile(AstNode ctx) {
        if (ctx == null) {
            return false;
        }
        AstNode root = ctx;
        AstNode p;
        while ((p = checker.parent(root)) != null) {
            root = p;
        }
        return root == checker.file;
    }

    /** Types every expression and block, and resolves every annotation, in source order. */
    void walk(AstNode tree) {
        if (tree instanceof AstExpr.Axiom axiom) {
            checker.synth(axiom);
            return;
        }
        if (tree instanceof AstPattern.Value vp) {
            if (vp.expr() instanceof AstExpr.Ident id && "_".equals(id.name())) {
                return;
            }
            MatchTyper.SteppedRange sr = MatchTyper.extractRangePattern(vp.expr());
            if (sr != null) {
                walk(sr.range().left());
                walk(sr.range().right());
                if (sr.step() != null) {
                    walk(sr.step());
                }
                return;
            }
        }
        if (tree instanceof AstExpr.TypeApply ta) {
            checker.synth(ta);
            if (ta.target() instanceof AstExpr.Select sel
                    && !sel.safe()
                    && checker.walk.types.get(sel.target())
                            instanceof org.babblelang.analysis.model.Type.Tensor) {
                walk(sel.target());
            } else {
                walk(ta.target());
            }
            return;
        }
        AstNode parent = checker.parent(tree);
        if (tree instanceof AstType type) {
            // Only annotations are walked to: super qualifiers and is/as/pattern/type-param
            // targets are handled elsewhere.
            if ((parent instanceof AstExpr.As asCtx && asCtx.targetType() == type)
                    || (parent instanceof AstExpr.Is isCtx && isCtx.targetType() == type)
                    || parent instanceof AstPattern.Binding
                    || parent instanceof AstPattern.DefTupleElem.Bind
                    || parent instanceof AstPattern.TypeOrDestructure
                    || parent instanceof AstType.TypeParam.Named
                    || parent instanceof AstType.TypeArg.TypeOrDimRef) {
                return;
            }
            checker.annotator.annotation(type, checker.scopeOf(type));
            return;
        }
        if (tree instanceof AstExpr.Super sup) {
            if (sup.qualifier() != null) {
                checker.annotator.annotation(sup.qualifier(), checker.scopeOf(sup), true);
            }
            return;
        }
        if (tree instanceof AstExpr.Block block
                && parent instanceof AstExpr.Fn fn
                && fn.body() == block) {
            TypeEnv saved = checker.walk.env;
            checker.walk.env = saved.enterCallable();
            List<org.babblelang.analysis.model.TensorShape.DimConstraint> dimCons =
                    checker.annotator.dimConstraintsOf(fn);
            if (!dimCons.isEmpty()) {
                checker.dimConstraintStack.push(dimCons);
            }
            try {
                if (checker.callableTyper.expectedReturnIsBorrow(fn)) {
                    checker.checkBorrow(block, checker.callableTyper.expectedReturnType(fn));
                } else {
                    checker.check(block, checker.callableTyper.expectedReturnType(fn));
                }
            } finally {
                if (!dimCons.isEmpty()) {
                    checker.dimConstraintStack.pop();
                }
                checker.walk.env = saved;
            }
        } else if (tree instanceof AstExpr.Block block
                && parent instanceof AstExpr.Init initCtx
                && initCtx.body() == block) {
            TypeEnv saved = checker.walk.env;
            checker.walk.env = saved.enterCallable();
            try {
                checker.stmt(block);
            } finally {
                checker.walk.env = saved;
            }
        } else if (tree instanceof AstExpr expr && parent instanceof AstFile) {
            checker.stmt(expr);
        } else if (tree instanceof AstExpr.EnumDef enumCtx) {
            checker.synth(enumCtx);
            for (AstType implType : enumCtx.implementsList()) {
                walk(implType);
            }
            for (AstExpr stmt : enumCtx.body().expressions()) {
                if (stmt instanceof AstExpr.Def def
                        && checker.pass.enumConstantDefs.containsKey(def)) {
                    if (def.value() != null && !checker.pass.enumConstantDefs.get(def).isAlias()) {
                        walk(def.value());
                    }
                } else {
                    walk(stmt);
                }
            }
            if (enumCtx.staticBody() != null) {
                checker.stmt(enumCtx.staticBody());
                walk(enumCtx.staticBody());
            }
            return;
        } else if (tree instanceof AstExpr.Block block
                && (parent instanceof AstExpr.ClassDef || parent instanceof AstExpr.InterfaceDef)) {
            TypeNode tn = checker.pass.typeNodes.get(parent);
            if (tn != null) {
                if (parent instanceof AstExpr.ClassDef cls && !cls.whereConstraints().isEmpty()) {
                    DependentRecordChecker.resolveWhereConstraints(
                            checker, tn.descriptor, cls.whereConstraints(), checker.scopeOf(cls));
                } else if (parent instanceof AstExpr.InterfaceDef iface
                        && !iface.whereConstraints().isEmpty()) {
                    DependentRecordChecker.resolveWhereConstraints(
                            checker,
                            tn.descriptor,
                            iface.whereConstraints(),
                            checker.scopeOf(iface));
                }
            }
            List<org.babblelang.analysis.model.TensorShape.DimConstraint> typeCons =
                    tn != null
                            ? PathDimResolver.collectAllDescriptorConstraints(tn.descriptor)
                            : List.of();
            if (!typeCons.isEmpty()) {
                checker.dimConstraintStack.push(typeCons);
            }
            try {
                checker.stmt(block);
                AstWalk.forEachChild(block, this::walk);
            } finally {
                if (!typeCons.isEmpty()) {
                    checker.dimConstraintStack.pop();
                }
            }
            return;
        } else if (tree instanceof AstExpr) {
            checker.synth(tree);
        }
        if (ScopeAnalysis.isParamDecl(tree)
                && ScopeAnalysis.paramDefault(tree) != null
                && ScopeAnalysis.paramType(tree) != null) {
            Type declared =
                    checker.annotator.annotation(
                            ScopeAnalysis.paramType(tree), checker.scopeOf(tree));
            AstExpr defVal = ScopeAnalysis.paramDefault(tree);
            Type actual = checker.check(defVal, declared);
            checker.subsumes(defVal, null, actual, declared);
            checker.callableTyper.coerceSam(defVal, actual, declared);
        }
        if (tree instanceof AstExpr.Assign assign) {
            ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(assign);
            if (idxTarget != null) {
                walk(idxTarget.receiver());
                for (AstExpr ix : idxTarget.indices()) {
                    walk(ix);
                }
            } else {
                AstExpr receiver = ScopeAnalysis.assignReceiver(assign);
                if (receiver != null) {
                    walk(receiver);
                }
            }
            if (assign.value() != null) {
                walk(assign.value());
            }
            return;
        }
        AstWalk.forEachChild(tree, this::walk);
    }

    void checkMissingTypes(AstFile file) {
        checkMissingTypesNode(file);
    }

    private void checkMissingTypesNode(AstNode node) {
        if (node == null || node instanceof AstType) {
            return;
        }
        if (node instanceof AstExpr.Def def) {
            if (!checker.pass.enumConstantDefs.containsKey(def)
                    && def.typeAnnotation() == null
                    && !checker.walk.failedDefs.contains(def)) {
                LoweringTargets.DefKind kind =
                        checker.pass.analysis.lowering().defTarget(def).kind();
                Type inferred =
                        (kind == LoweringTargets.DefKind.MEMBER
                                        || kind == LoweringTargets.DefKind.STATIC)
                                ? checker.slots.inferredType(SlotInference.MEMBERS, def)
                                : checker.slots.inferredType(SlotInference.DEFS, def);
                if (inferred == null || Type.isUnresolved(inferred) || inferred == Type.NULL) {
                    warn("Missing type: " + def.name(), def);
                }
            }
        } else if (ScopeAnalysis.isParamDecl(node)) {
            Type type = checker.walk.declarationTypes.get(node);
            if (ScopeAnalysis.paramType(node) == null
                    && (type == null || Type.isUnresolved(type))
                    && !checker.walk.failedDefs.contains(node)) {
                warn("Missing type: " + ScopeAnalysis.paramName(node), node);
            }
        }
        AstWalk.forEachChild(node, this::checkMissingTypesNode);
    }

    Type isTargetType(AstExpr.Is ctx) {
        return checker.walk.isTargetTypes.get(ctx);
    }

    Type resolveIsTarget(AstExpr.Is ctx) {
        if (checker.walk.isTargetTypes.containsKey(ctx)) {
            return checker.walk.isTargetTypes.get(ctx);
        }
        AstType targetAst = ctx.targetType();
        if (targetAst instanceof AstType.Qualified) {
            warn("Cannot test capability with 'is'", targetAst);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        AstType.Simple singleSimple = targetAst instanceof AstType.Simple s ? s : null;
        if (singleSimple != null) {
            String simpleName = singleSimple.name();
            if ("void".equals(simpleName)) {
                warn("Type error: cannot test 'is void'", singleSimple);
                checker.walk.isTargetTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
            if (singleSimple.typeArgs() != null
                    && !"array".equals(simpleName)
                    && !"slice".equals(simpleName)
                    && !"flagset".equals(simpleName)
                    && !"tuple".equals(simpleName)
                    && !"tensor".equals(simpleName)
                    && !DimRefinementAlgebra.isPureDimRefinement(singleSimple)
                    && !checker.annotator.resolvesToArrayAlias(
                            singleSimple, checker.scopeOf(ctx))) {
                warn(
                        "Cannot test erased type arguments with 'is': use 'is " + simpleName + "'",
                        singleSimple);
                checker.walk.isTargetTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
            if (checker.annotator.resolvesToCapabilityAlias(singleSimple, checker.scopeOf(ctx))) {
                warn("Cannot test capability with 'is'", targetAst);
                checker.walk.isTargetTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
        }
        Type target = checker.annotator.annotation(targetAst, checker.scopeOf(ctx), true);
        if (target == Type.ERROR) {
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        if (Type.anyMatch(target, t -> t instanceof TypeVar tv && tv.kind() == TypeVar.Kind.TYPE)) {
            warn("Cannot test type parameter with 'is': " + target, targetAst);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        if (Type.containsParallelMarker(target)) {
            warn("Cannot test erased parallelism marker with 'is': " + target, targetAst);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        if (TypeAlgebra.containsFunction(target)) {
            warn("Cannot test a function type with 'is'", targetAst);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        String erasedGeneric = findErasedGenericName(target);
        if (erasedGeneric != null) {
            warn(
                    "Cannot test erased type arguments with 'is': use 'is " + erasedGeneric + "'",
                    targetAst);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        if (singleSimple != null
                && ScopeAnalysis.isCoreTypeKeyword(singleSimple)
                && singleSimple.bounds() == null
                && singleSimple.nullMod() != AstType.NullMod.NULLABLE
                && singleSimple.typeArgs() == null) {
            checker.pass.analysis.lowering().setIsBuiltin(ctx, singleSimple.name());
        }
        checker.pass.analysis.lowering().setCheckedType(ctx, LoweringAnalyzer.descriptor(target));
        Type targetBase = Type.withoutNull(target);
        if (targetBase instanceof InstanceType inst && !inst.dimRefinements().isEmpty()) {
            checker.pass.analysis.lowering().setDimRefinements(ctx, inst.dimRefinements());
        } else if (targetBase instanceof Type.Tensor ten
                && PathDimTransforms.shapeHasPath(ten.shape())) {
            checker.pass.analysis.lowering().setTensorCheckShape(ctx, ten.shape());
        } else if (targetBase instanceof Type.Array arr
                && PathDimTransforms.shapeHasPath(arr.shape())) {
            checker.pass.analysis.lowering().setTensorCheckShape(ctx, arr.shape());
        } else if (targetBase instanceof Type.Slice sl
                && PathDimTransforms.shapeHasPath(sl.shape())) {
            checker.pass.analysis.lowering().setTensorCheckShape(ctx, sl.shape());
        }
        checker.walk.isTargetTypes.put(ctx, target);
        return target;
    }

    /**
     * Returns the raw type name of any parameterized generic class/interface/Java type contained in
     * {@code target} whose type arguments are erased at runtime, or {@code null} if {@code target}
     * is reifiable (arrays are reifiable unless their element type itself contains erased type
     * arguments).
     */
    static String findErasedGenericName(Type target) {
        if (target == null || target == Type.ERROR) {
            return null;
        }
        if (target instanceof TupleType tup) {
            for (TupleElem elem : tup.elements()) {
                String name = findErasedGenericName(elem.type());
                if (name != null) {
                    return name;
                }
            }
            return null;
        }
        if (target instanceof Type.Union u) {
            for (Type m : u.members()) {
                String name = findErasedGenericName(m);
                if (name != null) {
                    return name;
                }
            }
            return null;
        }
        if (target instanceof IntersectionType inter) {
            for (Type m : inter.members()) {
                String name = findErasedGenericName(m);
                if (name != null) {
                    return name;
                }
            }
            return null;
        }
        if (target instanceof Type.Array || target instanceof Type.Slice) {
            // Arrays and slices are handled separately by isArrayTypeErasedAtRuntime / unchecked
            // cast warnings.
            return null;
        }
        if (target instanceof InstanceType inst && hasNonWildcardTypeArgs(inst.typeArguments())) {
            return inst.descriptor().name != null ? inst.descriptor().name : inst.toString();
        }
        if (target instanceof JavaInstanceType ji && hasNonWildcardTypeArgs(ji.typeArguments())) {
            if (ji.type() == java.util.List.class) {
                return "list";
            }
            if (ji.type() == java.util.Set.class) {
                return "set";
            }
            if (ji.type() == java.util.Map.class) {
                return "map";
            }
            if (ji.type() == org.babblelang.runtime.jvm.Range.class) {
                return "range";
            }
            return ji.type().getCanonicalName();
        }
        return null;
    }

    private static boolean hasNonWildcardTypeArgs(java.util.List<Type> args) {
        for (Type arg : args) {
            if (!Type.NULLABLE_ANY.equals(arg)) {
                return true;
            }
        }
        return false;
    }

    static boolean isArrayTypeErasedAtRuntime(Type.Array array) {
        return org.babblelang.analysis.types.RuntimeTypeOps.isArrayTypeErasedAtRuntime(array);
    }

    private static boolean containsErasedArray(Type target) {
        if (target == null
                || target == Type.ERROR
                || target == Type.NOTHING
                || target == Type.NULL) {
            return false;
        }
        return switch (target) {
            // Arrays do not record element bounds at runtime (BIP047-I7): `is array of int(> 0)`
            // can only check `array of int`, like any element-erased array.
            case Type.Array a ->
                    isArrayTypeErasedAtRuntime(a) || Type.containsBoundedScalar(a.element());
            case Type.Slice s ->
                    isArrayTypeErasedAtRuntime(new Type.Array(s.element()))
                            || Type.containsBoundedScalar(s.element());
            case Type.Union u ->
                    u.members().stream().anyMatch(TypeCheckDiagnostics::containsErasedArray);
            case IntersectionType i ->
                    i.members().stream().anyMatch(TypeCheckDiagnostics::containsErasedArray);
            case TupleType t -> t.elements().stream().anyMatch(e -> containsErasedArray(e.type()));
            default -> false;
        };
    }

    boolean isUncheckedArrayCheck(Type source, Type target) {
        if (target instanceof Type.Tensor tensor
                && TensorTypeAlgebra.hasErasedTargetLabels(source, tensor)) {
            return true;
        }
        if (!containsErasedArray(target)) {
            return false;
        }
        for (Type m : TypeAlgebra.alternatives(source)) {
            if (m != Type.NULL
                    && checker.algebra.overlapsErased(m, target)
                    && !checker.algebra.assignable(m, target)) {
                return true;
            }
        }
        return false;
    }

    void runPostTypingAnalyzers(TypedProgramTree finalTree) {
        String sourceName = checker.pass.analysis.sourceName();
        boolean hasErrors =
                !checker.diagSink.diagnostics.isEmpty()
                        || !checker.pass.analysis.structuredErrors().isEmpty()
                        || !checker.pass.analysis.typeDiagnostics().isEmpty();
        TypedBugPatternAnalyzer.analyze(
                finalTree,
                checker.algebra,
                sourceName,
                checker.diagSink::hasDiagnosticIn,
                checker.diagSink::addDiagnostic,
                hasErrors ? w -> {} : checker.diagSink::addPostTypingWarning);
        DeclarationHygieneChecks.analyze(checker, finalTree, !hasErrors);
        if (hasErrors || !checker.diagSink.diagnostics.isEmpty()) {
            return;
        }
        Set<BindingId> ignoredChainingParams =
                CallArgumentBugAnalyzer.analyze(
                        finalTree, sourceName, checker.diagSink::addPostTypingWarning);
        Set<BindingId> typeRefs = new HashSet<>();
        for (AstExpr.Def def : checker.annotator.referencedTypeDefs()) {
            BindingId bid = checker.walk.declBindings.get(def);
            if (bid != null) {
                typeRefs.add(bid);
            }
        }
        for (AstNode dimDecl : checker.pathDims.referencedDimDecls()) {
            BindingId bid = checker.walk.declBindings.get(dimDecl);
            if (bid != null) {
                typeRefs.add(bid);
            }
        }
        UnusedDeclarationAnalyzer.analyze(
                finalTree,
                typeRefs,
                ignoredChainingParams,
                checker.pass.session != null,
                checker.annotator::parentAnnotation,
                sourceName,
                checker.diagSink::addPostTypingWarning);
        GenericTypeParamAnalyzer.analyze(
                finalTree,
                checker.annotator::typeVarsOf,
                checker.annotator::parentAnnotation,
                sourceName,
                checker.diagSink::addPostTypingWarning);
        checkTypeAliasTypeParameters(checker.file, sourceName);
    }

    private void checkTypeAliasTypeParameters(AstNode node, String sourceName) {
        if (node == null) {
            return;
        }
        if (node instanceof AstExpr.Def def
                && inFile(def)
                && def.value() instanceof AstExpr.TypeAlias) {
            List<TypeVar> vars = checker.annotator.typeVarsOf(def);
            if (!vars.isEmpty()) {
                Type resolved = checker.annotator.aliasOf(def);
                if (resolved instanceof Type.TypeAlias alias && alias.aliased() != Type.ERROR) {
                    for (TypeVar tv : vars) {
                        String n = tv.name();
                        if (n == null || n.isEmpty() || n.startsWith("_")) {
                            continue;
                        }
                        boolean used =
                                Type.anyMatch(alias.aliased(), tv::equals)
                                        || vars.stream()
                                                .anyMatch(other ->
                                                        other.bound() != null
                                                                && Type.anyMatch(
                                                                        other.bound(), tv::equals));
                        if (!used) {
                            checker.diagSink.addPostTypingWarning(
                                    Diagnostic.warning(
                                                    DiagnosticCode.W0020,
                                                    "Unused type parameter '"
                                                            + n
                                                            + "' on type alias '"
                                                            + def.name()
                                                            + "'",
                                                    AstSpans.of(sourceName, def))
                                            .primaryLabel(
                                                    "type parameter '"
                                                            + n
                                                            + "' is never referenced")
                                            .build());
                        }
                    }
                }
            }
        }
        AstWalk.forEachChild(node, child -> checkTypeAliasTypeParameters(child, sourceName));
    }
}
