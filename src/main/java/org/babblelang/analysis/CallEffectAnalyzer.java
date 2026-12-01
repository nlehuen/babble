package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.JavaTypes;

/**
 * Call-site effect propagation, static {@code mut} exclusivity checking, and bounded higher-order
 * specialization extracted from {@link EffectChecker} ({@code BIP027-I3}).
 */
final class CallEffectAnalyzer {
    private final EffectChecker ec;
    private final EffectBodyWalker w;
    private final CallTargetResolver resolver;

    CallEffectAnalyzer(EffectChecker ec, EffectBodyWalker w) {
        this.ec = ec;
        this.w = w;
        this.resolver = new CallTargetResolver(ec, w);
    }

    Reachability.Origin evalCall(BabbleParser.CallContext call) {
        return evalCallLike(call, call.expression(), call.callParameters().callParameter());
    }

    private Reachability.Origin evalCallLike(
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            List<BabbleParser.CallParameterContext> args) {
        if (w.effectiveType(calleeExpr) instanceof Type.CoreCollection cc) {
            return CollectionEffectAnalyzer.evalCoreCollectionCall(
                    this, ec, w, cc.kind(), call, args);
        }
        if (w.effectiveType(calleeExpr) instanceof Type.ArrayOfFactory) {
            return CollectionEffectAnalyzer.evalArrayOfCall(ec, w, call, args);
        }
        BabbleParser.ExpressionContext unwrappedCallee = EffectBodyWalker.unwrapParens(calleeExpr);
        if (unwrappedCallee instanceof BabbleParser.TypeApplyContext ta) {
            unwrappedCallee = EffectBodyWalker.unwrapParens(ta.expression());
        }
        // Evaluate receiver / callee expression and arguments!
        Reachability.Origin recvOrig = Reachability.Origin.IMMUTABLE;
        Reachability.Origin calleeOrig = Reachability.Origin.IMMUTABLE;
        BabbleParser.ExpressionContext receiverExpr = null;
        Type arrayRecvType = null;
        Type.Array arrayRecv = null;
        String arrayMethodName = null;
        Type rangeElemType = null;
        String rangeMethodName = null;
        if (unwrappedCallee instanceof BabbleParser.SelectorContext sel
                && sel.expression() != null) {
            receiverExpr = sel.expression();
            Type recvType = w.effectiveType(receiverExpr);
            Type unwrappedRecv = TypeAlgebra.unwrapFrozen(recvType);
            if (unwrappedRecv instanceof Type.Array arr) {
                String mName = ScopeAnalysis.selectorName(sel);
                if (CollectionEffectAnalyzer.isArrayProtocolMethod(mName)) {
                    arrayRecvType = recvType;
                    arrayRecv = arr;
                    arrayMethodName = mName;
                }
            } else if (Type.rangeElement(unwrappedRecv) != null) {
                rangeElemType = Type.rangeElement(unwrappedRecv);
                rangeMethodName = ScopeAnalysis.selectorName(sel);
            }
            if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                boolean preserveSizeDet =
                        "size".equals(arrayMethodName)
                                && CollectionEffectAnalyzer.isNonReassignedBareBinding(
                                        ec, receiverExpr);
                boolean detBefore = w.accum.deterministic;
                recvOrig = w.eval(receiverExpr);
                if (preserveSizeDet) {
                    w.accum.deterministic = detBefore;
                }
            }
        } else {
            calleeOrig = w.eval(calleeExpr);
        }

        Reachability.Origin[] argOrigins = new Reachability.Origin[args.size()];
        BabbleParser.ExpressionContext[] argExprs = new BabbleParser.ExpressionContext[args.size()];
        for (int i = 0; i < args.size(); i++) {
            argExprs[i] = args.get(i).expression();
            argOrigins[i] = w.eval(argExprs[i]);
            Type argType = w.effectiveType(argExprs[i]);
            for (Type m : Type.membersOf(argType)) {
                if (m instanceof Type.Function fn) {
                    BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
                    EffectChecker.CallableSummary innerSum =
                            lit != null ? ec.summaries.get(lit) : null;
                    if (innerSum != null && !innerSum.frameWriteOwners().isEmpty()) {
                        w.accum.stmtHasSideEffect = true;
                        MatchEffectAnalyzer.checkCaseFrameWrite(w, argExprs[i]);
                    }
                }
            }
        }

        Type resType = ec.checker.rawTypeOf(call);
        if (arrayMethodName != null) {
            return CollectionEffectAnalyzer.evalArrayMethodCall(
                    ec,
                    w,
                    call,
                    receiverExpr,
                    recvOrig,
                    arrayRecvType,
                    arrayRecv,
                    arrayMethodName,
                    args,
                    argExprs,
                    argOrigins,
                    resType);
        }
        if (rangeMethodName != null) {
            return CollectionEffectAnalyzer.evalRangeMethodCall(
                    ec, w, call, rangeElemType, rangeMethodName, argExprs, resType);
        }
        Type calleeType = resolveCalleeType(calleeExpr);

        // 1. Built-in `import` / scalar conversions
        if (calleeExpr instanceof BabbleParser.CoreScalarRefContext) {
            return evalCoreConversionCall(resType, argExprs);
        }
        if (isImportCall(calleeExpr)) {
            boolean staticTopLevelHermeticImport = false;
            if (w.owner instanceof BabbleParser.FileContext) {
                ModuleInterface imported = ec.pass.modules.get(call);
                if (imported != null && imported.isInitHermetic()) {
                    staticTopLevelHermeticImport = true;
                }
            }
            if (!staticTopLevelHermeticImport) {
                w.accum.hermetic = false;
            }
            w.accum.deterministic = false;
            w.accum.nothrow = false;
            w.accum.terminating = false;
            return Reachability.Origin.ofExternal(call, ec.javaResolver.isDeeplyImmutable(resType));
        }
        if (calleeType == OperatorTypes.DISCARD_FUNCTION) {
            if (w.flow.constructingSelf
                    && argExprs.length == 1
                    && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
                w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
            }
            w.accum.stmtHasSideEffect = true;
            return Reachability.Origin.IMMUTABLE;
        }
        if (calleeType == OperatorTypes.MOVE_FUNCTION) {
            if (argExprs.length != 1) {
                return Reachability.Origin.IMMUTABLE;
            }
            if (w.flow.constructingSelf && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
                w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
                return Reachability.Origin.IMMUTABLE;
            }
            ParserRuleContext decl = w.resolveOwnedLocalDecl(argExprs[0]);
            Reachability.Origin orig = argOrigins[0];
            if (decl == null) {
                w.reportOnce(
                        "Cannot move expression: target must be a unique local variable",
                        argExprs[0]);
                return Reachability.Origin.ofExternal(
                        call, ec.javaResolver.isDeeplyImmutable(resType));
            }
            MatchEffectAnalyzer.checkCaseConsume(w, decl, "move", argExprs[0]);
            if (orig.moved) {
                return Reachability.Origin.ofUnique(
                        call, null, ec.javaResolver.isDeeplyImmutable(resType));
            }
            if (w.config.paramIndex().containsKey(decl)
                    && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                w.reportOnce(
                        "Cannot move borrowed parameter " + argExprs[0].getText(), argExprs[0]);
                return Reachability.Origin.ofExternal(
                        call, ec.javaResolver.isDeeplyImmutable(resType));
            }
            if (!orig.unique) {
                w.reportOnce(
                        "Cannot move " + argExprs[0].getText() + ": variable is not unique",
                        argExprs[0]);
                return Reachability.Origin.ofExternal(
                        call, ec.javaResolver.isDeeplyImmutable(resType));
            }
            w.flow.env.put(decl, Reachability.Origin.MOVED);
            return Reachability.Origin.ofUnique(
                    call, null, ec.javaResolver.isDeeplyImmutable(resType));
        }
        if (calleeType == OperatorTypes.FREEZE_FUNCTION) {
            if (argExprs.length != 1) {
                return Reachability.Origin.IMMUTABLE;
            }
            if (w.flow.constructingSelf && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
                w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
                return Reachability.Origin.IMMUTABLE;
            }
            Reachability.Origin orig = argOrigins[0];
            Type argType = w.effectiveType(argExprs[0]);
            if (!orig.moved) {
                if (orig.unique) {
                    if (orig.uniqueOwner instanceof ParserRuleContext decl) {
                        MatchEffectAnalyzer.checkCaseConsume(w, decl, "freeze", argExprs[0]);
                        if (w.config.paramIndex().containsKey(decl)
                                && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                            w.reportOnce(
                                    "Cannot freeze borrowed parameter " + argExprs[0].getText(),
                                    argExprs[0]);
                        } else {
                            w.flow.env.put(decl, Reachability.Origin.MOVED);
                        }
                    }
                } else if (!ec.javaResolver.isDeeplyImmutable(argType)
                        && orig != Reachability.Origin.IMMUTABLE
                        && argType != Type.ERROR) {
                    w.reportOnce(
                            "Cannot freeze expression: value is not unique or deeply immutable",
                            argExprs[0]);
                }
            }
            return Reachability.Origin.IMMUTABLE;
        }

        // 2. Java method call (fast-path or dynamic reflective overload set)
        Method rm = ec.checker.resolvedJavaMethodOf(call);
        if (rm != null) {
            EffectChecker.JavaCallProfile profile =
                    ec.javaResolver.resolveJavaMethodProfile(
                            rm.getDeclaringClass(), rm.getName(), rm);
            BabbleParser.ExpressionContext instanceRecv =
                    Modifier.isStatic(rm.getModifiers()) ? null : receiverExpr;
            return applyJavaCall(
                    call,
                    calleeExpr,
                    profile,
                    rm.getDeclaringClass(),
                    rm.getName(),
                    rm.getParameterTypes(),
                    rm.getGenericParameterTypes(),
                    ec.checker.isResolvedJavaVarArgs(call),
                    instanceRecv,
                    recvOrig,
                    argExprs,
                    argOrigins,
                    resType);
        }
        if (calleeType instanceof Type.JavaMethod jm) {
            EffectChecker.JavaCallProfile profile =
                    ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name(), null);
            Class<?>[] samTypes = findOverloadSamTypes(jm.owner(), jm.name(), args.size());
            boolean isClassRecv =
                    receiverExpr != null
                            && ec.checker.rawTypeOf(receiverExpr) instanceof Type.JavaClassValue;
            return applyJavaCall(
                    call,
                    calleeExpr,
                    profile,
                    jm.owner(),
                    jm.name(),
                    samTypes,
                    samTypes,
                    false,
                    isClassRecv ? null : receiverExpr,
                    recvOrig,
                    argExprs,
                    argOrigins,
                    resType);
        }

        // 3. Java constructor call or Java functional interface SAM conversion `Predicate(fn)`
        Constructor<?> rc = ec.checker.resolvedJavaConstructorOf(call);
        if (rc != null) {
            EffectChecker.JavaCallProfile profile =
                    ec.javaResolver.resolveJavaConstructorProfile(rc.getDeclaringClass(), rc);
            return applyJavaCall(
                    call,
                    calleeExpr,
                    profile,
                    rc.getDeclaringClass(),
                    "<init>",
                    rc.getParameterTypes(),
                    rc.getGenericParameterTypes(),
                    ec.checker.isResolvedJavaVarArgs(call),
                    null,
                    Reachability.Origin.IMMUTABLE,
                    argExprs,
                    argOrigins,
                    resType);
        }
        if (calleeType instanceof Type.JavaClassValue jcv) {
            if (jcv.type().isInterface()
                    && args.size() == 1
                    && JavaTypes.isFunctionalInterface(jcv.type())) {
                // Explicit SAM wrapper `Comparator(fn)`: pure to construct, but if the interface
                // carries a curated protocol contract (Comparator.compare, Iterable.iterator, ...),
                // the wrapped callback must keep that contract (BIP032 round 20).
                checkRetainedCallback(
                        w.effectiveType(argExprs[0]),
                        jcv.type(),
                        argExprs[0],
                        jcv.type(),
                        "<init>",
                        resType);
                return argOrigins[0];
            }
            EffectChecker.JavaCallProfile profile =
                    ec.javaResolver.resolveJavaConstructorProfile(jcv.type(), null);
            return applyJavaCall(
                    call,
                    calleeExpr,
                    profile,
                    jcv.type(),
                    "<init>",
                    null,
                    null,
                    false,
                    null,
                    Reachability.Origin.IMMUTABLE,
                    argExprs,
                    argOrigins,
                    resType);
        }

        // 4a. Delegating constructor call `this(...)` inside `init` (BIP040-D5)
        if (call instanceof BabbleParser.CallContext cc
                && ec.pass.analysis.calls().isDelegatingThisCall(cc)) {
            return resolver.evalDelegatingThisCall(cc, calleeExpr, args, argExprs, argOrigins);
        }

        // 4. Babble class constructor call `Point(1, 2)`
        if (calleeType instanceof Type.ClassValue cv && !cv.node().isInterface()) {
            return resolver.evalClassConstructorCall(
                    cv, call, calleeExpr, args, argExprs, argOrigins, resType);
        }

        // 5. Babble `recurse(...)`
        if (calleeExpr instanceof BabbleParser.RecurseContext
                && w.owner instanceof BabbleParser.FunctionLiteralContext selfFn) {
            return resolver.evalBabbleRecurse(
                    call, calleeExpr, selfFn, args, argExprs, argOrigins, resType);
        }

        // 6. Babble function / method / overload set / union of functions
        if (calleeType instanceof Type.Overloaded) {
            TypeChecker.ResolvedOverloadCall resolved =
                    call instanceof BabbleParser.CallContext cc
                            ? ec.checker.resolvedOverloadCalls().get(cc)
                            : null;
            if (resolved != null) {
                return resolver.evalBabbleOverload(
                        call,
                        calleeExpr,
                        calleeOrig,
                        resolved,
                        receiverExpr,
                        recvOrig,
                        args,
                        argExprs,
                        argOrigins,
                        resType);
            }
        }
        if (calleeType instanceof Type.Function || calleeType instanceof Type.Union) {
            return resolver.evalBabbleCallableType(
                    call,
                    calleeExpr,
                    calleeOrig,
                    calleeType,
                    receiverExpr,
                    recvOrig,
                    args,
                    argExprs,
                    argOrigins,
                    resType);
        }

        // Fallback (unresolved error type)
        return Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalCoreConversionCall(
            Type target, BabbleParser.ExpressionContext[] argExprs) {
        if (argExprs.length != 1) {
            return Reachability.Origin.IMMUTABLE;
        }
        Type src = w.effectiveType(argExprs[0]);
        if (target == Type.STRING) {
            w.applyEffects(ec.javaResolver.toStringProfile(src));
            return Reachability.Origin.IMMUTABLE;
        }
        boolean isTotalNumericWidening =
                Type.isNumericScalar(src)
                        && Type.isNumericScalar(target)
                        && Type.numericRank(src) <= Type.numericRank(target);
        boolean isTotalCharWidening =
                src == Type.CHAR
                        && (target == Type.INT
                                || target == Type.LONG
                                || target == Type.FLOAT
                                || target == Type.DOUBLE);
        if (target != src && !isTotalNumericWidening && !isTotalCharWidening) {
            w.accum.nothrow = false;
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private Type resolveCalleeType(BabbleParser.ExpressionContext calleeExpr) {
        return ec.checker.rawTypeOf(calleeExpr);
    }

    private boolean isImportCall(BabbleParser.ExpressionContext calleeExpr) {
        if (calleeExpr.getParent() instanceof BabbleParser.CallContext cc
                && BlockScopes.staticImport(cc) != null) {
            // Even static import("...ba") executes module initialization at runtime unless
            // top-level!
            return true;
        }
        if (calleeExpr instanceof BabbleParser.SelectorContext sel && sel.expression() == null) {
            String name = sel.ID().getText();
            if (("import".equals(name) || "importe".equals(name))
                    && ec.checker.resolveNameForEffects(name, ec.checker.occurrenceScopeOf(sel))
                            == null) {
                return true;
            }
        }
        return false;
    }

    private Class<?>[] findOverloadSamTypes(Class<?> cls, String name, int arity) {
        Class<?>[] res = new Class<?>[arity];
        for (Method m : cls.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == arity) {
                java.lang.reflect.Type[] pts = m.getGenericParameterTypes();
                for (int i = 0; i < arity; i++) {
                    Class<?> sam = samInterfaceForJavaType(pts[i]);
                    if (sam != null) {
                        res[i] = sam;
                    }
                }
            }
        }
        return res;
    }

    private static Class<?> samInterfaceForJavaType(java.lang.reflect.Type genericType) {
        if (genericType instanceof Class<?> cls) {
            return JavaTypes.isFunctionalInterface(cls) ? cls : null;
        }
        if (genericType instanceof java.lang.reflect.ParameterizedType pt
                && pt.getRawType() instanceof Class<?> raw) {
            return JavaTypes.isFunctionalInterface(raw) ? raw : null;
        }
        if (genericType instanceof java.lang.reflect.TypeVariable<?> tv) {
            Class<?> sam = null;
            Method samMethod = null;
            for (java.lang.reflect.Type bound : tv.getBounds()) {
                if (bound == Object.class) {
                    continue;
                }
                Class<?> bClass = null;
                if (bound instanceof Class<?> c) {
                    bClass = c;
                } else if (bound instanceof java.lang.reflect.ParameterizedType pt
                        && pt.getRawType() instanceof Class<?> raw) {
                    bClass = raw;
                }
                if (bClass == null || !bClass.isInterface()) {
                    return null;
                }
                if (JavaTypes.abstractMethods(bClass).isEmpty()) {
                    continue;
                }
                Method m = JavaTypes.functionalMethod(bClass);
                if (m == null) {
                    return null;
                }
                if (sam == null) {
                    sam = bClass;
                    samMethod = m;
                } else if (!JavaTypeBridge.sameSamSignature(samMethod, m)) {
                    return null;
                }
            }
            return sam;
        }
        return null;
    }

    private Reachability.Origin applyJavaCall(
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            EffectChecker.JavaCallProfile profile,
            Class<?> owner,
            String methodName,
            Class<?>[] javaParamTypes,
            java.lang.reflect.Type[] genericParamTypes,
            boolean varArgs,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (resType == Type.ERROR) {
            return Reachability.Origin.IMMUTABLE;
        }
        w.applyEffects(profile.effects());
        if (ec.checker.hasCallCheck(call) && !profile.explicitNothrow()) {
            w.accum.nothrow = false;
        }
        if (!profile.effects().isNothrow()
                && owner != null
                && (owner.isInterface()
                        || java.lang.reflect.Modifier.isAbstract(owner.getModifiers()))) {
            // An interface or abstract-class method may be implemented by a Babble class that
            // throws java.lang.Error, which untyped `catch e` does not intercept (BIP032 E1).
            w.accum.throwsJavaError = true;
        }

        // Receiver mut / borrow / frozen / read check:
        Type recvType = receiverExpr != null ? w.effectiveType(receiverExpr) : null;
        if (recvType != null
                && argExprs.length == 0
                && ("hashCode".equals(methodName) || "toString".equals(methodName))) {
            // A container's toString / hashCode runs its elements' (BIP032 J2).
            w.applyEffects(ec.javaResolver.containerElementsProfile(recvType, methodName));
        }
        if (receiverExpr != null && profile.readsReceiver()) {
            w.recordTargetRead(recvOrig, recvType);
        }
        boolean effectiveMutRecv =
                profile.mutReceiver() && receiverExpr != null && recvType != Type.STRING;
        if (profile.mutReceiver() && receiverExpr == null) {
            // Calling a first-class bound mut Java method (e.g. `adder()("y")`) mutates its
            // captured receiver.
            w.accum.hermetic = false;
            w.accum.stmtHasSideEffect = true;
        }
        if (receiverExpr != null && w.containsFrozen(recvType)) {
            if (effectiveMutRecv) {
                w.reportOnce("Cannot call mut method " + methodName + " on frozen value", call);
            } else if (!profile.borrowReceiver() && !profile.effects().isPure()) {
                w.reportOnce(
                        "Cannot call non-borrow method " + methodName + " on frozen value", call);
            }
        }
        if (effectiveMutRecv) {
            w.recordTargetMutation(
                    recvOrig,
                    receiverExpr,
                    "mut Java method " + calleeExpr.getText(),
                    call,
                    profile.shallow());
        }
        boolean recvCanEscape =
                !profile.borrowReceiver()
                        && !profile.effects().isPure()
                        && !(profile.purity().mutatesNothing()
                                && ec.javaResolver.isDeeplyImmutable(resType)
                                && (owner == null || !Throwable.class.isAssignableFrom(owner)));
        if (receiverExpr != null && recvCanEscape) {
            if (recvOrig.owned() && recvOrig.uniqueOwner != null) {
                w.demoteUniqueOwner(recvOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            w.markStoredOrigin(recvOrig, "Java method call", call);
        }

        // Parameter mut / borrow / unique / frozen / read / SAM callback checks:
        boolean[] argIsMut = new boolean[argExprs.length];
        int fixed = varArgs && javaParamTypes != null ? javaParamTypes.length - 1 : -1;
        for (int i = 0; i < argExprs.length; i++) {
            Type argType = w.effectiveType(argExprs[i]);
            int pIdx = varArgs && fixed >= 0 ? Math.min(i, fixed) : i;
            boolean mutP =
                    pIdx < profile.mutParams().length
                            && profile.mutParams()[pIdx]
                            && argType != Type.STRING;
            boolean borrowP = pIdx < profile.borrowParams().length && profile.borrowParams()[pIdx];
            boolean uniqueP = pIdx < profile.uniqueParams().length && profile.uniqueParams()[pIdx];
            boolean readP = pIdx < profile.readParams().length ? profile.readParams()[pIdx] : true;
            if (readP) {
                w.recordTargetRead(argOrigins[i], argType);
            }
            argIsMut[i] = mutP || uniqueP;
            if (w.containsFrozen(argType)) {
                if (mutP) {
                    w.reportOnce("Cannot pass frozen value to mut parameter", argExprs[i]);
                } else if (uniqueP) {
                    w.reportOnce("Argument for unique parameter cannot be frozen", argExprs[i]);
                } else if (!borrowP) {
                    w.reportOnce(
                            "Cannot pass frozen value to non-borrow Java parameter", argExprs[i]);
                }
            }
            if (uniqueP && !argOrigins[i].moved) {
                if (w.containsFrozen(argType)) {
                    // Already reported above.
                } else if (argOrigins[i].unique
                        && argOrigins[i].uniqueOwner instanceof ParserRuleContext decl0
                        && w.flow.env.get(decl0) == Reachability.Origin.MOVED) {
                    w.reportOnce("Use of moved variable " + argExprs[i].getText(), argExprs[i]);
                } else if (!argOrigins[i].unique
                        && argOrigins[i] != Reachability.Origin.IMMUTABLE
                        && !ec.javaResolver.isDeeplyImmutable(argType)
                        && argType != Type.ERROR) {
                    w.reportOnce("Argument for unique parameter must be unique", argExprs[i]);
                } else if (!borrowP
                        && argOrigins[i].unique
                        && argOrigins[i].uniqueOwner instanceof ParserRuleContext decl) {
                    MatchEffectAnalyzer.checkCaseConsume(w, decl, "consume", argExprs[i]);
                    if (w.config.paramIndex().containsKey(decl)
                            && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                        w.reportOnce(
                                "Cannot move borrowed parameter " + argExprs[i].getText(),
                                argExprs[i]);
                    } else {
                        w.flow.env.put(decl, Reachability.Origin.MOVED);
                    }
                }
            }
            if (mutP) {
                w.recordTargetMutation(
                        argOrigins[i], argExprs[i], "mut Java parameter", argExprs[i], false);
            }
            if (!borrowP) {
                // Storing a non-unique, non-immutable arg into a unique/localFresh receiver keeps
                // container localFresh while dropping unique (BIP016-D9)!
                if (recvOrig.owned()
                        && effectiveMutRecv
                        && !w.isUnattachedUniqueOrImmutable(argOrigins[i], argType)) {
                    w.absorbElementIntoLocalContainer(recvOrig.uniqueOwner, argOrigins[i]);
                }
                if (!uniqueP && argOrigins[i].owned() && argOrigins[i].uniqueOwner != null) {
                    // A mut receiver that may keep the argument passes its provenance on to it.
                    w.demoteUniqueOwner(
                            argOrigins[i].uniqueOwner,
                            effectiveMutRecv ? recvOrig : Reachability.Origin.IMMUTABLE);
                }
                if (effectiveMutRecv) {
                    EffectEscapeRules.taintReachableLocals(w.state, argOrigins[i], recvOrig);
                }
                w.markStoredOrigin(argOrigins[i], "Java call argument", argExprs[i]);
            }
            // Java SAM callback static effect propagation (§6.3):
            Class<?> javaParamClass = null;
            if (genericParamTypes != null && pIdx < genericParamTypes.length) {
                java.lang.reflect.Type gp = genericParamTypes[pIdx];
                if (varArgs && i >= fixed) {
                    if (gp instanceof java.lang.reflect.GenericArrayType gat) {
                        gp = gat.getGenericComponentType();
                    } else if (gp instanceof Class<?> c && c.isArray()) {
                        gp = c.getComponentType();
                    }
                }
                javaParamClass = samInterfaceForJavaType(gp);
            } else if (javaParamTypes != null && pIdx < javaParamTypes.length) {
                javaParamClass =
                        (varArgs
                                        && i >= fixed
                                        && javaParamTypes[fixed] != null
                                        && javaParamTypes[fixed].isArray())
                                ? javaParamTypes[fixed].getComponentType()
                                : javaParamTypes[pIdx];
            }
            if (javaParamClass != null && JavaTypes.isFunctionalInterface(javaParamClass)) {
                propagateSamCallbackEffects(
                        argType, javaParamClass, argExprs[i], argOrigins[i], call);
                if (!borrowP) {
                    checkRetainedCallback(
                            argType, javaParamClass, argExprs[i], owner, methodName, resType);
                }
            }
        }

        // Static call-site mut exclusivity:
        checkCallExclusivity(
                receiverExpr,
                recvOrig,
                effectiveMutRecv,
                profile.shallow(),
                argExprs,
                argOrigins,
                argIsMut,
                call);

        return JavaCallResultOrigins.of(
                ec,
                w,
                call,
                profile,
                owner,
                methodName,
                receiverExpr,
                recvOrig,
                argExprs,
                argOrigins,
                resType);
    }

    /**
     * A Babble callback that a Java call may keep (a non-borrow parameter) can run later from any
     * method of the object the call returns, or of the objects that object yields. Curated axioms
     * trust every implementation of some of them ({@code Comparator.compare}, {@code
     * Iterator.hasNext}) to be hermetic, so a pure caller would not be charged the callback's
     * effects: the callback must keep that contract itself ({@code BIP032} round 16, {@code
     * Comparator.comparing(key)}, {@code stream.map(f).iterator()}).
     */
    void checkRetainedCallback(
            Type argType,
            Class<?> samClass,
            BabbleParser.ExpressionContext argExpr,
            Class<?> owner,
            String methodName,
            Type resType) {
        JavaCallResultOrigins.checkRetainedCallback(
                ec, w, argType, samClass, argExpr, owner, methodName, resType);
    }

    void propagateSamCallbackEffects(
            Type argType,
            Class<?> samClass,
            BabbleParser.ExpressionContext argExpr,
            Reachability.Origin argOrig,
            ParserRuleContext call) {
        if (argExpr != null && !resolver.isForwardedParamExpr(argExpr)) {
            BabbleParser.ExpressionContext unwrappedArg = EffectBodyWalker.unwrapParens(argExpr);
            if (unwrappedArg instanceof BabbleParser.SelectorContext s && s.expression() == null) {
                Object resolved =
                        ec.checker.resolveNameForEffects(
                                s.ID().getText(), ec.checker.occurrenceScopeOf(s));
                if (resolved instanceof BabbleParser.FnParamContext param
                        && EffectModifiers.isEnclosingCallingParam(w.owner, param)) {
                    w.applyEffects(EffectSet.IO_DECLARED);
                    return;
                }
            }
        }
        for (Type m : Type.membersOf(argType)) {
            Type unwrapped = TypeAlgebra.unwrapFrozen(m);
            if (unwrapped instanceof Type.Function fn) {
                BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
                if (lit != null && ec.summaries.containsKey(lit)) {
                    w.applyCallableSummaryEffects(ec.summaries.get(lit));
                } else {
                    w.applyEffects(fn.effects());
                }
            } else if (unwrapped instanceof Type.Instance inst) {
                Method sam = JavaTypes.functionalMethod(samClass);
                if (sam != null) {
                    TypeNode.Member impl = ec.checker.findMemberOnNode(inst.node(), sam.getName());
                    EffectSet implEff = null;
                    if (impl != null
                            && impl.function != null
                            && ec.summaries.containsKey(impl.function)) {
                        EffectChecker.CallableSummary implSum = ec.summaries.get(impl.function);
                        w.applyCallableSummaryEffects(implSum);
                        implEff = implSum.effects();
                    } else if (impl != null
                            && ec.checker.memberTypeForEffects(inst.node(), impl)
                                    instanceof Type.Function tf) {
                        w.applyEffects(tf.effects());
                        implEff = tf.effects();
                    } else {
                        w.accum.hermetic = false;
                        w.accum.deterministic = false;
                        w.accum.nothrow = false;
                    }
                    if (implEff != null) {
                        if (implEff.mutThis()) {
                            if (w.containsFrozen(argType)) {
                                w.reportOnce("Cannot call mut method on frozen value", call);
                            }
                            w.recordTargetMutation(
                                    argOrig,
                                    argExpr != null ? argExpr : call,
                                    "SAM callback " + sam.getName(),
                                    call,
                                    false);
                        }
                        if (!implEff.borrowThis()) {
                            w.markStoredOrigin(argOrig, "SAM callback " + sam.getName(), call);
                        }
                    }
                }
            } else if (m != Type.ERROR) {
                w.accum.hermetic = false;
                w.accum.deterministic = false;
                w.accum.nothrow = false;
            }
        }
    }

    private void checkCallExclusivity(
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            boolean mutRecv,
            boolean mutRecvShallow,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            boolean[] argIsMut,
            ParserRuleContext call) {
        boolean hasImplicitThis = receiverExpr == null && recvOrig != null && recvOrig.aliasesThis;
        int total = (receiverExpr != null || hasImplicitThis ? 1 : 0) + argExprs.length;
        if (total < 2) {
            return;
        }
        Reachability.Origin[] origins = new Reachability.Origin[total];
        boolean[] muts = new boolean[total];
        boolean[] shallows = new boolean[total];
        ParserRuleContext[] sites = new ParserRuleContext[total];
        String[] labels = new String[total];
        int offset = 0;
        if (receiverExpr != null) {
            origins[0] =
                    w.effectiveType(receiverExpr) == Type.STRING
                            ? Reachability.Origin.IMMUTABLE
                            : recvOrig;
            muts[0] = mutRecv;
            shallows[0] = mutRecvShallow;
            sites[0] = receiverExpr;
            labels[0] = receiverExpr.getText();
            offset = 1;
        } else if (hasImplicitThis) {
            origins[0] = recvOrig;
            muts[0] = mutRecv;
            shallows[0] = mutRecvShallow;
            sites[0] = call;
            labels[0] = "this";
            offset = 1;
        }
        for (int i = 0; i < argExprs.length; i++) {
            origins[offset + i] =
                    w.effectiveType(argExprs[i]) == Type.STRING
                            ? Reachability.Origin.IMMUTABLE
                            : argOrigins[i];
            muts[offset + i] = argIsMut[i];
            shallows[offset + i] = false;
            sites[offset + i] = argExprs[i];
            labels[offset + i] = argExprs[i].getText();
        }
        for (int i = 0; i < total; i++) {
            if (!muts[i]) {
                continue;
            }
            for (int j = 0; j < total; j++) {
                if (i == j) {
                    continue;
                }
                if (Reachability.staticallyAliases(origins[i], shallows[i], origins[j], false)) {
                    w.reportOnce(
                            "Exclusivity error: mut target "
                                    + labels[i]
                                    + " aliases argument "
                                    + labels[j],
                            sites[Math.max(i, j)]);
                    return;
                }
            }
        }
    }
}
