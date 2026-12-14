package org.babblelang.engine.impl;

import java.util.ArrayList;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Arguments;
import org.babblelang.runtime.jvm.BabbleClass;
import org.babblelang.runtime.jvm.ClassBody;
import org.babblelang.runtime.jvm.Classes;
import org.babblelang.runtime.jvm.Faces;
import org.babblelang.runtime.jvm.InterpretedInstance;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Types;

/**
 * Interpreter constructor and object-literal body evaluator ({@code BIP040}, {@code BIP043-I1}),
 * extracted from {@link Interpreter} to keep {@code Interpreter.java} compact and thread-safe.
 */
final class InterpretedClassBody implements ClassBody {
    private final Interpreter interpreter;
    private final ParserRuleContext ctx;
    private final BabbleParser.InitExpressionContext primaryInit;
    private final List<BabbleParser.InitExpressionContext> explicitInits;

    InterpretedClassBody(Interpreter interpreter, ParserRuleContext ctx) {
        this.interpreter = interpreter;
        this.ctx = ctx;
        BabbleParser.InitExpressionContext pInit = null;
        List<BabbleParser.InitExpressionContext> eInits = new ArrayList<>();
        BabbleParser.BlockContext bodyBlock =
                ctx instanceof BabbleParser.ClassExpressionContext c
                        ? c.classBlock
                        : ((BabbleParser.ObjectExpressionContext) ctx).createBlock;
        if (bodyBlock != null) {
            for (BabbleParser.ExpressionContext stmt : bodyBlock.expression()) {
                if (stmt instanceof BabbleParser.InitExpressionContext initCtx) {
                    if (initCtx.fnParameters() == null) {
                        pInit = initCtx;
                    } else {
                        eInits.add(initCtx);
                    }
                }
            }
        }
        this.primaryInit = pInit;
        this.explicitInits = List.copyOf(eInits);
    }

    @Override
    public Object construct(
            BabbleClass babbleClass,
            Object instance,
            Object[] args,
            String[] names,
            CallSite site) {
        return constructAt(
                babbleClass,
                (InterpretedInstance) instance,
                0,
                ScriptRuntime.current(),
                args,
                names,
                site,
                true);
    }

    Object constructAt(
            BabbleClass babbleClass,
            InterpretedInstance inst,
            int ctorIndex,
            ScriptRuntime rt,
            Object[] args,
            String[] names,
            CallSite site,
            boolean outermost) {
        InterpreterState prevState = interpreter.pushState(interpreter.runtime.root());
        InterpreterState st = interpreter.state();
        BabbleClass prevClass = st.activeCtorClass;
        InterpretedClassBody prevBody = st.activeCtorBody;
        InterpretedInstance prevInst = st.activeCtorInstance;
        st.activeCtorClass = babbleClass;
        st.activeCtorBody = this;
        st.activeCtorInstance = inst;
        String ownerSym =
                ctx instanceof BabbleParser.ObjectExpressionContext
                        ? java.util.Objects.requireNonNullElse(
                                org.babblelang.analysis.ScopeAnalysis.definedName(ctx),
                                babbleClass.shape().name())
                        : babbleClass.shape().name();
        InterpreterFrames.push(interpreter, ownerSym + ".init");
        try {
            if (ctx instanceof BabbleParser.ObjectExpressionContext obj) {
                Namespace scope = Classes.constructorScope(babbleClass, inst);
                runClassFieldAndMethodDefs(scope, obj.createBlock);
                if (primaryInit != null) {
                    Namespace initScope =
                            scope.child(
                                    interpreter.scopes.declared(primaryInit),
                                    interpreter.scopes.declaredFinals(primaryInit));
                    interpreter.runIn(initScope, primaryInit.initBlock.expression());
                }
                return inst;
            }
            BabbleParser.ClassExpressionContext cls = (BabbleParser.ClassExpressionContext) ctx;
            ClassShape shape = babbleClass.shape();
            ClassShape.ConstructorShape cs = shape.constructor(ctorIndex);
            Namespace scope = Classes.constructorScope(babbleClass, inst);
            BabbleParser.InitExpressionContext initCtx = initContextFor(cs, ctorIndex);
            if (!cs.isPrimary()) {
                scope.declare(
                        interpreter.scopes.declared(initCtx),
                        interpreter.scopes.declaredFinals(initCtx));
            }
            String[] parameters = cs.parameters();
            Arguments.Binder binder =
                    cs.restIndex() >= 0
                            ? Arguments.binder(
                                    parameters, cs.keywordOnlyStart(), cs.restIndex(), args, names)
                            : Arguments.binder(parameters, cs.keywordOnlyStart(), args, names);
            for (int i = 0; i < parameters.length; i++) {
                Object value = binder.take(i);
                ParserRuleContext paramDecl =
                        cs.isPrimary()
                                ? cls.classParameters().classParam(i)
                                : initCtx.fnParameters().fnParam(i);
                if (value == Arguments.MISSING) {
                    BabbleParser.ExpressionContext defaultValue =
                            ScopeAnalysis.paramDefault(paramDecl);
                    if (defaultValue == null) {
                        throw binder.missing(i);
                    }
                    value = interpreter.evaluateDefault(scope, defaultValue);
                }
                value = interpreter.widen(paramDecl, value);
                LoweringTargets.JavaSamTarget paramSam =
                        interpreter.scopes.lowering().javaSamTarget(paramDecl);
                if (paramSam != null) {
                    value = Faces.toJavaSam(value, paramSam.samInterface(), paramSam.markers(), rt);
                }
                value = Types.check(value, interpreter.scopes.lowering().checkedType(paramDecl));
                int member =
                        cs.isPrimary() && i < cs.parameterMembers().length
                                ? cs.parameterMembers()[i]
                                : -1;
                if (member >= 0) {
                    inst.initMember(member, value);
                } else if (!"_".equals(parameters[i])) {
                    scope.defineParameter(parameters[i], value, !ScopeAnalysis.isVar(paramDecl));
                }
            }
            binder.rejectLeftovers();
            boolean delegating = initCtx != null && containsDelegatingCall(initCtx.initBlock);
            if (!delegating) {
                runClassFieldAndMethodDefs(scope, cls.classBlock);
            }
            if (initCtx != null) {
                Namespace initScope =
                        cs.isPrimary()
                                ? scope.child(
                                        interpreter.scopes.declared(initCtx),
                                        interpreter.scopes.declaredFinals(initCtx))
                                : scope;
                interpreter.runIn(initScope, initCtx.initBlock.expression());
            }
            return inst;
        } catch (Throwable t) {
            InterpreterFrames.recordFailure(t);
            throw t;
        } finally {
            InterpreterFrames.pop();
            if (outermost) {
                inst.finishInit();
            }
            st.activeCtorClass = prevClass;
            st.activeCtorBody = prevBody;
            st.activeCtorInstance = prevInst;
            interpreter.popState(prevState);
        }
    }

    private BabbleParser.InitExpressionContext initContextFor(
            ClassShape.ConstructorShape cs, int ctorIndex) {
        if (cs.isPrimary()) {
            return primaryInit;
        }
        boolean hasParameterList =
                !((BabbleParser.ClassExpressionContext) ctx)
                        .classParameters()
                        .classParam()
                        .isEmpty();
        return explicitInits.get(hasParameterList ? ctorIndex - 1 : ctorIndex);
    }

    private boolean containsDelegatingCall(BabbleParser.BlockContext block) {
        for (BabbleParser.ExpressionContext stmt : block.expression()) {
            if (ScopeAnalysis.unwrap(stmt) instanceof BabbleParser.CallContext cc
                    && interpreter.scopes.calls().isDelegatingThisCall(cc)) {
                return true;
            }
        }
        return false;
    }

    private void runClassFieldAndMethodDefs(Namespace scope, BabbleParser.BlockContext block) {
        if (block == null) {
            return;
        }
        Namespace before = interpreter.namespace();
        interpreter.setNamespace(scope);
        try {
            for (BabbleParser.ExpressionContext stmt : block.expression()) {
                if (stmt instanceof BabbleParser.InitExpressionContext) {
                    continue;
                }
                interpreter.visit(stmt);
            }
        } finally {
            interpreter.setNamespace(before);
        }
    }
}
