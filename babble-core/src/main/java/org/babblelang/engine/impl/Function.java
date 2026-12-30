package org.babblelang.engine.impl;

import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ast.AstExpr;
import org.babblelang.common.CallSite;
import org.babblelang.opt.hir.ad.HirAdScalarRules;
import org.babblelang.runtime.jvm.Arguments;
import org.babblelang.runtime.jvm.BabbleFunction;
import org.babblelang.runtime.jvm.Faces;
import org.babblelang.runtime.jvm.Frames;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Values;

/** An interpreted function: a function literal and the namespace it closes over. */
public class Function implements BabbleFunction {
    private final AstExpr.Fn definition;
    private final Namespace closure;
    private final Interpreter interpreter;

    Function(AstExpr.Fn definition, Namespace namespace, Interpreter interpreter) {
        this.definition = definition;
        this.closure = namespace;
        this.interpreter = interpreter;
    }

    @Override
    public Object invoke(
            Object thiz, ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (InterpreterAdTape.isTracing()
                && HirAdScalarRules.isElementary(
                        interpreter.sourceName, interpreter.scopes().functionName(definition))) {
            // std/math functions have derivative rules of their own
            return InterpreterAdRules.mathCall(
                    interpreter.scopes().functionName(definition),
                    args,
                    InterpreterAdTape.untraced(() -> run(thiz, rt, args, names)));
        }
        return run(thiz, rt, args, names);
    }

    private Object run(Object thiz, ScriptRuntime rt, Object[] args, String[] names) {
        InterpreterState prev = interpreter.pushState(closure);
        try {
            return InterpreterFrames.inFrame(
                    interpreter,
                    InterpreterFrames.symbolFor(
                            definition, thiz, interpreter.scopes(), interpreter.sourceName),
                    () -> {
                        Object[] curArgs = args;
                        String[] curNames = names;
                        // A self tail call (BIP024) ends an activation with the next arguments.
                        while (true) {
                            Interpreter.checkInterrupted();
                            Object result = activate(thiz, rt, curArgs, curNames);
                            if (!(result instanceof TailCall next)) {
                                return result;
                            }
                            curArgs = next.args();
                            curNames = next.names();
                        }
                    });
        } finally {
            interpreter.popState(prev);
        }
    }

    /** One activation of the function: a fresh frame, its parameters bound, and its body run. */
    private Object activate(Object thiz, ScriptRuntime rt, Object[] args, String[] names) {
        Namespace namespace =
                Frames.enter(
                        closure,
                        recurseTarget(thiz),
                        thiz,
                        interpreter.scopes().declared(definition),
                        interpreter.scopes().declaredFinals(definition));
        String[] parameters = interpreter.scopes().calls().parameters(definition);
        int restIdx = interpreter.scopes().calls().restIndex(definition);
        int packRestIdx = interpreter.scopes().calls().packRestIndex(definition);
        Arguments.Binder binder =
                packRestIdx >= 0
                        ? Arguments.binderPackRest(
                                parameters,
                                interpreter.scopes().calls().keywordOnlyStart(definition),
                                packRestIdx,
                                args,
                                names)
                        : Arguments.binder(
                                parameters,
                                interpreter.scopes().calls().keywordOnlyStart(definition),
                                restIdx,
                                args,
                                names);
        Object[] boundValues = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            Object value = binder.take(i);
            AstExpr.Param paramDecl = definition.params().get(i);
            if (value == Arguments.MISSING) {
                AstExpr defaultValue = paramDecl.defaultValue();
                if (defaultValue == null) {
                    throw binder.missing(i);
                }
                // A default value belongs to the function's scope, not to the call site.
                value = interpreter.evaluateDefault(namespace, defaultValue);
            }
            int paramRank = interpreter.scopes().lowering().numericWideningRank(paramDecl);
            if (paramRank >= 0) {
                value = InterpreterAutogradOps.cast(value, Values.widenNumeric(value, paramRank));
            }
            LoweringTargets.JavaSamTarget paramSam =
                    interpreter.scopes().lowering().javaSamTarget(paramDecl);
            if (paramSam != null) {
                value = Faces.toJavaSam(value, paramSam.samInterface(), paramSam.markers(), rt);
            }
            value =
                    org.babblelang.runtime.jvm.Types.check(
                            value, interpreter.scopes().lowering().checkedType(paramDecl));
            if (!"_".equals(parameters[i])) {
                namespace.defineParameter(parameters[i], value, !ScopeAnalysis.isVar(paramDecl));
            }
            boundValues[i] = value;
        }
        binder.rejectLeftovers();
        InterpreterTensorOps.bindDerivedDims(
                namespace, interpreter.scopes(), definition, boundValues);
        Object result;
        try {
            result = interpreter.evaluateIn(namespace, definition.body());
        } catch (ReturnException re) {
            return re.getValue();
        }
        if (result instanceof TailCall) {
            return result;
        }
        if (ScopeAnalysis.isExplicitVoidReturn(definition)) {
            return null;
        }
        int blockRank = interpreter.scopes().lowering().numericWideningRank(definition.body());
        if (blockRank >= 0) {
            result = InterpreterAutogradOps.cast(result, Values.widenNumeric(result, blockRank));
        }
        LoweringTargets.JavaSamTarget blockSam =
                interpreter.scopes().lowering().javaSamTarget(definition.body());
        if (blockSam != null) {
            result = Faces.toJavaSam(result, blockSam.samInterface(), blockSam.markers(), rt);
        }
        org.babblelang.analysis.model.Type.Tensor blockCoerce =
                interpreter.scopes().lowering().tensorCoercion(definition.body());
        if (blockCoerce != null) {
            result = InterpreterNdSeqOps.coerceToTensor(blockCoerce, result);
        }
        return result;
    }

    @Override
    public int minArity() {
        return interpreter.scopes().calls().requiredParameters(definition);
    }

    @Override
    public int maxArity() {
        return restIndex() >= 0
                ? Integer.MAX_VALUE
                : interpreter.scopes().calls().parameters(definition).length;
    }

    @Override
    public int restIndex() {
        int rest = interpreter.scopes().calls().restIndex(definition);
        return rest >= 0 ? rest : interpreter.scopes().calls().packRestIndex(definition);
    }

    @Override
    public boolean acceptsJavaDefaultOverload(Class<?>[] javaParams) {
        if (!BabbleFunction.super.acceptsJavaDefaultOverload(javaParams)) {
            return false;
        }
        int restIdx = restIndex();
        int limit = restIdx >= 0 ? Math.min(javaParams.length, restIdx) : javaParams.length;
        for (int i = 0; i < limit; i++) {
            String desc = interpreter.scopes().lowering().checkedType(definition.params().get(i));
            if (!org.babblelang.runtime.jvm.Types.canAcceptJavaParamClass(desc, javaParams[i])) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        String name = interpreter.scopes().functionName(definition);
        return name != null ? "function " + name : "function";
    }
}
