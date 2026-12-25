package org.babblelang.analysis;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.parser.BabbleBaseVisitor;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Diagnostics, widening provenance notes, missing-type verification, and {@code is}-target /
 * erased-array checks for {@link TypeChecker}.
 */
final class TypeCheckDiagnostics {
    private final TypeChecker checker;

    TypeCheckDiagnostics(TypeChecker checker) {
        this.checker = checker;
    }

    void warn(String message, ParserRuleContext at) {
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

    private String wideningNote(ParserRuleContext at) {
        int line = at.getStart().getLine();
        String note = findWideningNote(at, line);
        if (note != null) {
            return note;
        }
        if (ScopeAnalysis.parent(at) instanceof BabbleParser.AssignExpressionContext assign
                && ScopeAnalysis.unwrap(at) == ScopeAnalysis.unwrap(assign.value)) {
            return assignmentWideningNote(assign, line);
        }
        if (at instanceof BabbleParser.AssignExpressionContext assign) {
            return assignmentWideningNote(assign, line);
        }
        return null;
    }

    /**
     * The first note found in {@code tree}, innermost names first, then the parameters of a call's
     * function.
     */
    private String findWideningNote(ParseTree tree, int diagnosticLine) {
        if (tree instanceof BabbleParser.SelectorContext selector) {
            String note =
                    noteForName(
                            selector,
                            ScopeAnalysis.selectorName(selector),
                            selector.nonOrExpr(),
                            diagnosticLine);
            if (note != null) {
                return note;
            }
        } else if (tree instanceof BabbleParser.AssignExpressionContext assign) {
            String note = assignmentWideningNote(assign, diagnosticLine);
            if (note != null) {
                return note;
            }
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            String found = findWideningNote(tree.getChild(i), diagnosticLine);
            if (found != null) {
                return found;
            }
        }
        if (tree instanceof BabbleParser.CallContext call
                && checker.walk.types.get(call.nonOrExpr()) instanceof Type.Function fn) {
            BabbleParser.FunctionLiteralContext lit = checker.walk.functionLiterals.get(fn);
            if (lit != null) {
                for (BabbleParser.FnParamContext param : lit.fnParameters().fnParam()) {
                    String note =
                            wideningNote(
                                    param.ident().getText(),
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

    private String assignmentWideningNote(
            BabbleParser.AssignExpressionContext assign, int diagnosticLine) {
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
            ParserRuleContext occurrence,
            String name,
            ParserRuleContext receiver,
            int diagnosticLine) {
        ParserRuleContext declaration;
        int slotKind;
        if (receiver == null) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(occurrence);
            declaration =
                    scope != null
                                    && TypeChecker.resolveName(occurrence, name, scope)
                                            instanceof ParserRuleContext decl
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

    void analysisWarn(String message, ParserRuleContext at) {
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

    boolean inFile(ParserRuleContext ctx) {
        ParserRuleContext root = ctx;
        while (root.getParent() != null) {
            root = root.getParent();
        }
        return root == checker.file;
    }

    /** Types every expression and block, and resolves every annotation, in source order. */
    void walk(ParseTree tree) {
        if (tree instanceof BabbleParser.AxiomExpressionContext axiom) {
            checker.synth(axiom);
            return;
        }
        if (tree instanceof BabbleParser.ValuePatternContext vp
                && BlockScopes.isWildcardExpr(vp.expr)) {
            return;
        }
        if (tree instanceof BabbleParser.TypeContext type) {
            // Only annotations are walked to: implements lists, super qualifiers, and is/as
            // targets are handled elsewhere.
            if ((type.getParent() instanceof BabbleParser.AsExpressionContext asCtx
                            && asCtx.right == type)
                    || (type.getParent() instanceof BabbleParser.IsExpressionContext isCtx
                            && isCtx.right == type)
                    || type.getParent() instanceof BabbleParser.BindingPatternContext
                    || type.getParent() instanceof BabbleParser.DefTupleBindContext
                    || type.getParent() instanceof BabbleParser.TypeOrDestructurePatternContext
                    || type.getParent() instanceof BabbleParser.NamedTypeParamContext
                    || type.getParent() instanceof BabbleParser.TypeOrDimRefArgContext) {
                return;
            }
            checker.annotator.annotation(type, checker.scopeOf(type));
            return;
        }
        if (tree instanceof BabbleParser.TypeListContext list) {
            for (BabbleParser.TypeContext parentType : list.type()) {
                checker.annotator.annotation(parentType, checker.scopeOf(parentType));
            }
            return;
        }
        if (tree instanceof BabbleParser.SuperExpressionContext sup) {
            if (sup.qualifier != null) {
                checker.annotator.annotation(sup.qualifier, checker.scopeOf(sup), true);
            }
            return;
        }
        if (tree instanceof BabbleParser.BlockContext block
                && block.getParent() instanceof BabbleParser.FunctionLiteralContext fn
                && fn.functionBlock == block) {
            TypeEnv saved = checker.walk.env;
            checker.walk.env = saved.enterCallable();
            List<org.babblelang.analysis.model.TensorShape.DimConstraint> dimCons =
                    checker.annotator.dimConstraintsOf(fn);
            if (!dimCons.isEmpty()) {
                checker.dimConstraintStack.push(dimCons);
            }
            try {
                checker.check(block, checker.callableTyper.expectedReturnType(fn));
            } finally {
                if (!dimCons.isEmpty()) {
                    checker.dimConstraintStack.pop();
                }
                checker.walk.env = saved;
            }
        } else if (tree instanceof BabbleParser.BlockContext block
                && block.getParent() instanceof BabbleParser.InitExpressionContext initCtx
                && initCtx.initBlock == block) {
            TypeEnv saved = checker.walk.env;
            checker.walk.env = saved.enterCallable();
            try {
                checker.stmt(block);
            } finally {
                checker.walk.env = saved;
            }
        } else if (tree instanceof BabbleParser.ExpressionContext expr
                && expr.getParent() instanceof BabbleParser.FileContext) {
            checker.stmt(expr);
        } else if (tree instanceof BabbleParser.EnumExpressionContext enumCtx) {
            checker.synth(enumCtx);
            if (enumCtx.typeList() != null) {
                walk(enumCtx.typeList());
            }
            for (BabbleParser.ExpressionContext stmt : enumCtx.enumBlock.expression()) {
                if (stmt instanceof BabbleParser.DefExpressionContext def
                        && checker.pass.enumConstantDefs.containsKey(def)) {
                    if (def.value != null && !checker.pass.enumConstantDefs.get(def).isAlias()) {
                        walk(def.value);
                    }
                } else {
                    walk(stmt);
                }
            }
            if (enumCtx.staticBlock != null) {
                checker.stmt(enumCtx.staticBlock);
                walk(enumCtx.staticBlock);
            }
            return;
        } else if (tree instanceof BabbleParser.BlockContext block
                && (block.getParent() instanceof BabbleParser.ClassExpressionContext
                        || block.getParent() instanceof BabbleParser.InterfaceExpressionContext)) {
            ParserRuleContext parent = (ParserRuleContext) block.getParent();
            TypeNode tn = checker.pass.typeNodes.get(parent);
            if (tn != null) {
                if (parent instanceof BabbleParser.ClassExpressionContext cls
                        && cls.whereClause() != null) {
                    DependentRecordChecker.resolveWhereConstraints(
                            checker, tn.descriptor, cls.whereClause(), checker.scopeOf(cls));
                } else if (parent instanceof BabbleParser.InterfaceExpressionContext iface
                        && iface.whereClause() != null) {
                    DependentRecordChecker.resolveWhereConstraints(
                            checker, tn.descriptor, iface.whereClause(), checker.scopeOf(iface));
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
                for (int i = 0; i < tree.getChildCount(); i++) {
                    walk(tree.getChild(i));
                }
            } finally {
                if (!typeCons.isEmpty()) {
                    checker.dimConstraintStack.pop();
                }
            }
            return;
        } else if (tree instanceof BabbleParser.ExpressionContext
                || tree instanceof BabbleParser.BlockContext) {
            checker.synth((ParserRuleContext) tree);
        }
        if (tree instanceof ParserRuleContext parameter
                && ScopeAnalysis.isParamDecl(parameter)
                && ScopeAnalysis.paramDefault(parameter) != null
                && ScopeAnalysis.paramType(parameter) != null) {
            Type declared =
                    checker.annotator.annotation(
                            ScopeAnalysis.paramType(parameter), checker.scopeOf(parameter));
            BabbleParser.ExpressionContext defVal = ScopeAnalysis.paramDefault(parameter);
            Type actual = checker.check(defVal, declared);
            checker.subsumes(defVal, null, actual, declared);
            checker.callableTyper.coerceSam(defVal, actual, declared);
        }
        if (tree instanceof BabbleParser.AssignExpressionContext assign) {
            ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(assign);
            if (idxTarget != null) {
                walk(idxTarget.receiver());
                walk(idxTarget.index());
            } else {
                ParserRuleContext receiver = ScopeAnalysis.assignReceiver(assign);
                if (receiver != null) {
                    walk(receiver);
                }
            }
            if (assign.value != null) {
                walk(assign.value);
            }
            return;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            walk(tree.getChild(i));
        }
    }

    void checkMissingTypes(BabbleParser.FileContext file) {
        new BabbleBaseVisitor<Void>() {
            @Override
            public Void visitType(BabbleParser.TypeContext ctx) {
                return null;
            }

            @Override
            public Void visitDefExpression(BabbleParser.DefExpressionContext def) {
                if (checker.pass.enumConstantDefs.containsKey(def)) {
                    return super.visitDefExpression(def);
                }
                if (def.type() == null && !checker.walk.failedDefs.contains(def)) {
                    LoweringTargets.DefKind kind =
                            checker.pass.analysis.lowering().defTarget(def).kind();
                    Type inferred =
                            (kind == LoweringTargets.DefKind.MEMBER
                                            || kind == LoweringTargets.DefKind.STATIC)
                                    ? checker.slots.inferredType(SlotInference.MEMBERS, def)
                                    : checker.slots.inferredType(SlotInference.DEFS, def);
                    if (inferred == null
                            || TypeChecker.isUnresolved(inferred)
                            || inferred == Type.NULL) {
                        warn("Missing type: " + def.name.getText(), def);
                    }
                }
                return super.visitDefExpression(def);
            }

            private void checkParam(ParserRuleContext parameter) {
                Type type = checker.walk.declarationTypes.get(parameter);
                if (ScopeAnalysis.paramType(parameter) == null
                        && (type == null || TypeChecker.isUnresolved(type))
                        && !checker.walk.failedDefs.contains(parameter)) {
                    warn("Missing type: " + ScopeAnalysis.paramId(parameter).getText(), parameter);
                }
            }

            @Override
            public Void visitClassParam(BabbleParser.ClassParamContext parameter) {
                checkParam(parameter);
                return super.visitClassParam(parameter);
            }

            @Override
            public Void visitFnParam(BabbleParser.FnParamContext parameter) {
                checkParam(parameter);
                return super.visitFnParam(parameter);
            }
        }.visit(file);
    }

    Type isTargetType(BabbleParser.IsExpressionContext ctx) {
        return checker.walk.isTargetTypes.get(ctx);
    }

    Type resolveIsTarget(BabbleParser.IsExpressionContext ctx) {
        if (checker.walk.isTargetTypes.containsKey(ctx)) {
            return checker.walk.isTargetTypes.get(ctx);
        }
        if (ctx.right.capPrefix() != null) {
            warn("Cannot test capability with 'is'", ctx.right);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        BabbleParser.SimpleTypeContext singleSimple = null;
        if (ctx.right.unionType().intersectionType().size() == 1
                && ctx.right.unionType().intersectionType(0).nullableType().size() == 1
                && ctx.right.unionType().intersectionType(0).nullableType(0)
                        instanceof BabbleParser.NonParenTypeContext nonParen
                && nonParen.nonParenNullableType()
                        instanceof BabbleParser.NonParenSimpleContext nonParenSimple) {
            BabbleParser.SimpleTypeContext simple = nonParenSimple.simpleType();
            singleSimple = simple;
            String simpleName = ScopeAnalysis.simpleTypeNameText(simple);
            if ("void".equals(simpleName)) {
                warn("Type error: cannot test 'is void'", simple);
                checker.walk.isTargetTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
            if (simple.OF() != null
                    && !"array".equals(simpleName)
                    && !"slice".equals(simpleName)
                    && !"flagset".equals(simpleName)
                    && !"tuple".equals(simpleName)
                    && !"tensor".equals(simpleName)
                    && !DimRefinementAlgebra.isPureDimRefinement(simple)
                    && !checker.annotator.resolvesToArrayAlias(simple, checker.scopeOf(ctx))) {
                warn(
                        "Cannot test erased type arguments with 'is': use 'is " + simpleName + "'",
                        simple);
                checker.walk.isTargetTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
            if (checker.annotator.resolvesToCapabilityAlias(simple, checker.scopeOf(ctx))) {
                warn("Cannot test capability with 'is'", ctx.right);
                checker.walk.isTargetTypes.put(ctx, Type.ERROR);
                return Type.ERROR;
            }
        }
        Type target = checker.annotator.annotation(ctx.right, checker.scopeOf(ctx), true);
        if (target == Type.ERROR) {
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        if (Type.anyMatch(
                target, t -> t instanceof Type.TypeVar tv && tv.kind() == Type.TypeVar.Kind.TYPE)) {
            warn("Cannot test type parameter with 'is': " + target, ctx.right);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        if (Type.containsParallelMarker(target)) {
            warn("Cannot test erased parallelism marker with 'is': " + target, ctx.right);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        if (TypeAlgebra.containsFunction(target)) {
            warn("Cannot test a function type with 'is'", ctx.right);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        String erasedGeneric = findErasedGenericName(target);
        if (erasedGeneric != null) {
            warn(
                    "Cannot test erased type arguments with 'is': use 'is " + erasedGeneric + "'",
                    ctx.right);
            checker.walk.isTargetTypes.put(ctx, Type.ERROR);
            return Type.ERROR;
        }
        if (singleSimple != null
                && ScopeAnalysis.isCoreTypeKeyword(singleSimple)
                && singleSimple.scalarBounds() == null
                && (singleSimple.nullMod == null
                        || singleSimple.nullMod.getType() != BabbleLexer.QUESTION)
                && singleSimple.OF() == null) {
            checker.pass
                    .analysis
                    .lowering()
                    .setIsBuiltin(ctx, ScopeAnalysis.simpleTypeNameText(singleSimple));
        }
        checker.pass.analysis.lowering().setCheckedType(ctx, LoweringAnalyzer.descriptor(target));
        Type targetBase = Type.withoutNull(target);
        if (targetBase instanceof Type.Instance inst && !inst.dimRefinements().isEmpty()) {
            checker.pass.analysis.lowering().setDimRefinements(ctx, inst.dimRefinements());
        } else if (targetBase instanceof Type.Tensor ten
                && PathDimTransforms.shapeHasPath(ten.shape())) {
            checker.pass.analysis.lowering().setTensorCheckShape(ctx, ten.shape());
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
        if (target instanceof Type.Tuple tup) {
            for (Type.TupleElem elem : tup.elements()) {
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
        if (target instanceof Type.Intersection inter) {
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
        if (target instanceof Type.Instance inst && hasNonWildcardTypeArgs(inst.typeArguments())) {
            return inst.descriptor().name != null ? inst.descriptor().name : inst.toString();
        }
        if (target instanceof Type.JavaInstance ji && hasNonWildcardTypeArgs(ji.typeArguments())) {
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
        Type elem = array.element();
        if (Type.isPrimitiveScalar(elem)) {
            return false;
        }
        Type base = Type.withoutNull(elem);
        if (Type.containsNull(elem) && Type.isPrimitiveScalar(base)) {
            return false;
        }
        if (!Type.containsNull(elem)) {
            return true;
        }
        if (base instanceof Type.JavaInstance ji) {
            for (Type arg : ji.typeArguments()) {
                if (!Type.NULLABLE_ANY.equals(arg)) {
                    return true;
                }
            }
            return false;
        }
        if (base instanceof Type.Array inner) {
            return isArrayTypeErasedAtRuntime(inner);
        }
        return base != Type.STRING && base != Type.ANY;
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
            case Type.Intersection i ->
                    i.members().stream().anyMatch(TypeCheckDiagnostics::containsErasedArray);
            case Type.Tuple t -> t.elements().stream().anyMatch(e -> containsErasedArray(e.type()));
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
        for (BabbleParser.DefExpressionContext def : checker.annotator.referencedTypeDefs()) {
            BindingId bid = checker.walk.declBindings.get(def);
            if (bid != null) {
                typeRefs.add(bid);
            }
        }
        for (ParserRuleContext dimDecl : checker.pathDims.referencedDimDecls()) {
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

    private void checkTypeAliasTypeParameters(ParseTree node, String sourceName) {
        if (node == null) {
            return;
        }
        if (node instanceof BabbleParser.DefExpressionContext def
                && inFile(def)
                && def.value instanceof BabbleParser.TypeAliasExpressionContext) {
            List<Type.TypeVar> vars = checker.annotator.typeVarsOf(def);
            if (!vars.isEmpty()) {
                Type resolved = checker.annotator.aliasOf(def);
                if (resolved instanceof Type.TypeAlias alias && alias.aliased() != Type.ERROR) {
                    for (Type.TypeVar tv : vars) {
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
                                                            + def.name.getText()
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
        for (int i = 0; i < node.getChildCount(); i++) {
            checkTypeAliasTypeParameters(node.getChild(i), sourceName);
        }
    }
}
