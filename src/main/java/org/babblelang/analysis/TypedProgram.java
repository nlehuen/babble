package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleParser;

/**
 * The typed program {@link EffectChecker} reads ({@code BIP010-D6}): the type of every expression
 * where it occurs (narrowed by the tests that guard it), the declarations names resolve to and
 * their converged types, members, the Babble and Java callables each call resolved to, and the
 * summaries of other files. Queries only: effects never change types.
 */
final class TypedProgram {
    private final TypeChecker checker;

    TypedProgram(TypeChecker checker) {
        this.checker = checker;
    }

    TypingResults results() {
        return checker.typingResults();
    }

    java.util.Map<ParserRuleContext, TypeChecker.ResolvedOverloadCall> resolvedOverloadCalls() {
        return results().resolvedOverloadCalls;
    }

    // ---------------------------------------------------------------- names and scopes

    ScopeNode scopeOf(ParserRuleContext ctx) {
        return checker.scopeOf(ctx);
    }

    ScopeNode occurrenceScopeOf(ParserRuleContext ctx) {
        return checker.occurrenceScopeOf(ctx);
    }

    boolean inFile(ParserRuleContext ctx) {
        return checker.inFile(ctx);
    }

    boolean isExportedDef(BabbleParser.DefExpressionContext def) {
        return checker.callableTyper.isExported(def);
    }

    boolean isReassigned(ParserRuleContext decl) {
        return checker.isReassigned(decl);
    }

    /** The function literal {@code ctx} is in, or null. */
    BabbleParser.FunctionLiteralContext enclosingFunctionOf(ParserRuleContext ctx) {
        for (ParserRuleContext p = ctx.getParent(); p != null; p = p.getParent()) {
            if (p instanceof BabbleParser.FunctionLiteralContext function) {
                return function;
            }
        }
        return null;
    }

    /** What a name refers to from a scope: a declaration, or null. */
    Object resolveNameForEffects(String name, ScopeNode scope) {
        return TypeChecker.resolveName(null, name, scope);
    }

    /**
     * Whether {@code name} resolves in {@code scope} to a Babble value axiom ({@code axiom name:
     * T}).
     */
    boolean isBabbleValueAxiomForEffects(String name, ScopeNode scope) {
        return AxiomData.isBabbleValueAxiom(checker.resolveBabbleAxiomNode(name, scope));
    }

    // ---------------------------------------------------------------- types

    /** The type of an expression where it occurs. */
    Type rawTypeOf(ParserRuleContext ctx) {
        if (ctx == null) {
            return Type.ERROR;
        }
        Type t = results().typeOf(ctx);
        return t != null ? t : checker.synth(ctx);
    }

    Type typeOfDeclarationForEffects(ParserRuleContext decl) {
        return checker.typeOfDeclaration(decl);
    }

    Type annotationTypeOf(BabbleParser.FunctionTypeContext ft) {
        return checker.annotator.nonParenAnnotation(ft, checker.scopeOf(ft), false);
    }

    boolean isUnsoundMutableNarrow(Type current, Type target) {
        return checker.algebra.isUnsoundMutableNarrow(current, target);
    }

    Type projectToJava(Type type, Class<?> target) {
        return checker.algebra.projectToJava(type, target);
    }

    Type memberTypeForEffects(TypeNode owner, TypeNode.Member member) {
        return checker.memberType(owner, member);
    }

    /** A member's type as seen through an instance, with its type arguments. */
    /** Deep immutability by mode crossing ({@link ModalKindTable}, BIP027-I5). */
    boolean isDeeplyImmutable(Type type) {
        return checker.isDeeplyImmutable(type);
    }

    Type instanceMemberTypeForEffects(Type.Instance inst, TypeNode.Member member) {
        return checker.algebra.substitute(
                checker.memberType(inst.node(), member), checker.algebra.instanceEnv(inst));
    }

    TypeNode.Member findMemberOnNode(TypeNode node, String name) {
        return MemberTypes.findMember(node, name);
    }

    List<Type.Parameter> constructorParamsForEffects(TypeNode node, int ctorIndex) {
        List<Type.Parameter> params = checker.constructorParameters(node, ctorIndex);
        return params != null ? params : List.of();
    }

    int resolvedConstructorIndexForEffects(BabbleParser.CallContext call) {
        Integer idx = checker.resolvedConstructorIndex(call);
        return idx != null ? idx : 0;
    }

    TypeChecker.ForIterableInfo forIterableInfo(BabbleParser.ForExpressionContext ctx) {
        return checker.forIterableInfo(ctx);
    }

    TypeChecker.ForIterableInfo resolveForIterableInfoForEffects(Type iterType) {
        if (iterType == null || iterType == Type.ERROR || iterType == Type.NOTHING) {
            return null;
        }
        return checker.members.resolveNonNullIterable(Type.withoutNull(iterType));
    }

    MatchTyper.RecordDestructureInfo matchRecordDestructure(ParserRuleContext owner) {
        return checker.matchTyper.recordDestructures().get(owner);
    }

    MatchTyper.SequenceDestructureInfo matchSequenceDestructure(ParserRuleContext owner) {
        return checker.matchTyper.sequenceDestructures().get(owner);
    }

    LoweringMetadata.RangePatternSource matchRangePattern(BabbleParser.ValuePatternContext vp) {
        return checker.matchTyper.rangePatterns().get(vp);
    }

    LoweringTargets.MembershipTarget matchMembershipTarget(ParserRuleContext mp) {
        return checker.matchTyper.membershipTargets().get(mp);
    }

    boolean isModuleExportImmutable(ModuleInterface mod, String name, Type resType) {
        return checker.effectChecker != null
                && checker.effectChecker.isImmutableConstantValue(resType);
    }

    boolean isBuiltinFunction(Type.Function fn) {
        return OperatorTypes.isBuiltinFunction(fn);
    }

    boolean assignable(Type from, Type to) {
        return checker.algebra.assignable(from, to);
    }

    boolean assignableNoWidening(Type from, Type to) {
        return checker.algebra.subtype(from, to);
    }

    Type catchTargetType(BabbleParser.CatchClauseContext ctx) {
        return checker.catchTargetType(ctx);
    }

    boolean isCatchSubtype(Type a, Type b) {
        return checker.exceptionTyper.isCatchSubtype(a, b);
    }

    // ---------------------------------------------------------------- calls and Java

    Method resolvedJavaMethodOf(ParserRuleContext call) {
        return checker.callSolver.resolvedMethod(call);
    }

    Constructor<?> resolvedJavaConstructorOf(ParserRuleContext call) {
        return checker.callSolver.resolvedConstructor(call);
    }

    boolean isResolvedJavaVarArgs(ParserRuleContext call) {
        return checker.callSolver.isResolvedVarArgs(call);
    }

    /** The Java field a selection reads, when it has a static target. */
    LoweringTargets.JavaFieldTarget javaFieldTargetOf(BabbleParser.SelectorContext sel) {
        return sel.expression() == null || sel.safe != null
                ? null
                : LoweringAnalyzer.fieldReadTarget(
                        results().typeOf(sel.expression()),
                        ScopeAnalysis.selectorName(sel),
                        checker.algebra);
    }

    /** Whether the value of {@code ctx} is checked at runtime (a Java generic result, T9). */
    boolean hasCallCheck(ParserRuleContext ctx) {
        return results().hasCallCheck(ctx);
    }

    /** The function literal a function type was typed from, or null. */
    BabbleParser.FunctionLiteralContext literalOf(Type.Function fn) {
        return results().literalOf(fn);
    }

    /** The index of the parameter an argument binds to, or -1. */
    int parameterIndexForArg(
            List<Type.Parameter> parameters,
            List<BabbleParser.CallParameterContext> arguments,
            BabbleParser.CallParameterContext targetArg) {
        String argName = ScopeAnalysis.callParamName(targetArg);
        if (argName != null) {
            for (int i = 0; i < parameters.size(); i++) {
                if (parameters.get(i).name().equals(argName)) {
                    return i;
                }
            }
            return -1;
        }
        Type.Parameter[] mapped = CallSolver.mapArgumentsToParameters(parameters, arguments);
        int argPos = arguments.indexOf(targetArg);
        if (argPos < 0 || argPos >= mapped.length || mapped[argPos] == null) {
            return -1;
        }
        return parameters.indexOf(mapped[argPos]);
    }

    LoweringTargets.SpreadAdapt spreadAdapt(ParserRuleContext call, int argIndex) {
        LoweringTargets.SpreadAdapt[] adapts = checker.callSolver.resolvedSpreadAdapts(call);
        return adapts != null && argIndex >= 0 && argIndex < adapts.length
                ? adapts[argIndex]
                : null;
    }

    Type extractSequenceElement(Type type) {
        return checker.callSolver.extractSequenceElement(type);
    }

    Type matchPatternTargetType(ParserRuleContext ctx) {
        return checker.matchTyper.patternTargetTypes().get(ctx);
    }

    // ---------------------------------------------------------------- other files

    EffectChecker.CallableSummary remoteConstructorSummary(TypeNode node, int ctorIndex) {
        List<TypedModuleSummary.ConstructorSignature> sigs =
                checker.imported().constructorSignatures(node);
        if (sigs != null && ctorIndex >= 0 && ctorIndex < sigs.size()) {
            return sigs.get(ctorIndex).summary();
        }
        return ctorIndex == 0 ? checker.imported().constructorSummary(node) : null;
    }

    TypedModuleSummary.CallableEffectTemplate remoteCallableTemplate(Type.Function fn) {
        return checker.imported().callableTemplate(fn);
    }

    boolean hasTypeDiagnosticIn(ParserRuleContext ctx) {
        return checker.hasDiagnosticIn(ctx);
    }

    void effectDiagnostic(String message, ParserRuleContext at) {
        checker.effectDiagnostic(message, at);
    }

    void effectDiagnostic(String message, org.babblelang.analysis.typed.SourceSpan at) {
        checker.effectDiagnostic(message, at);
    }

    TypedTreeBuilder.BuildResult builtTypedTree() {
        return checker.builtTypedTree;
    }

    void effectWarning(String message, ParserRuleContext at) {
        checker.analysisWarn(message, at);
    }
}
