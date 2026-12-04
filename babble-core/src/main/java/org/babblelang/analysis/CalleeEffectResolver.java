package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.effects.Effect;

/**
 * AST-free caller-visible callee effect resolver shared by {@link AlgebraicTermExtractor} and
 * {@link EffectChecker} ({@code BIP053} §6.4 item 7).
 *
 * <p>Delegates Babble target lookup, interface-dispatch masking, {@code io}/{@code volatile}
 * visibility masking, cross-module templates, and symbolic HOF instantiation to {@link
 * BabbleCallContracts} and {@link SymbolicEffectSummary} so algebraic inference and HIR call-effect
 * stamping never read raw internal summaries.
 */
final class CalleeEffectResolver {
    private CalleeEffectResolver() {}

    static EffectSet resolve(EffectChecker ec, TypedProgramTree tree, TypedExpr call) {
        return switch (call) {
            case TypedExpr.CallJava cj -> resolveJavaCall(ec, cj);
            case TypedExpr.CallCollection cc -> resolveJavaMember(ec, cc.backingMethod());
            case TypedExpr.CallSuper cs ->
                    resolveCalleeType(
                            ec,
                            tree,
                            cs.nodeId(),
                            cs.calleeType(),
                            null,
                            -1,
                            true,
                            false,
                            cs.args());
            case TypedExpr.CallMethod cm -> {
                boolean interfaceDispatch =
                        !cm.isStatic()
                                && (cm.ownerType().isInterface()
                                        || BabbleCallContracts.isInterfaceReceiverType(
                                                cm.receiver().type()));
                boolean hasConcreteReceiver = !cm.isStatic() && !interfaceDispatch;
                int hint = interfaceDispatch ? -1 : cm.targetCallableId();
                yield resolveCalleeType(
                        ec,
                        tree,
                        cm.nodeId(),
                        cm.calleeType(),
                        null,
                        hint,
                        interfaceDispatch,
                        hasConcreteReceiver,
                        cm.args());
            }
            case TypedExpr.CallBabble cb ->
                    cb.isDelegatingThis()
                            ? null
                            : resolveCalleeType(
                                    ec,
                                    tree,
                                    cb.nodeId(),
                                    cb.calleeExpr().type(),
                                    cb.calleeExpr(),
                                    cb.targetCallableId(),
                                    false,
                                    false,
                                    cb.args());
            case TypedExpr.InvokeValue iv ->
                    resolveCalleeType(
                            ec,
                            tree,
                            iv.nodeId(),
                            iv.calleeExpr().type(),
                            iv.calleeExpr(),
                            -1,
                            false,
                            false,
                            iv.args());
            default -> null;
        };
    }

    private static EffectSet resolveJavaCall(EffectChecker ec, TypedExpr.CallJava cj) {
        return resolveJavaMember(ec, cj.member());
    }

    private static EffectSet resolveJavaMember(EffectChecker ec, TypedExpr.JavaMemberRef member) {
        if (member == null) {
            return null;
        }
        Method rm = member.method();
        if (rm != null) {
            return ec.javaResolver
                    .resolveJavaMethodProfile(rm.getDeclaringClass(), rm.getName(), rm)
                    .effects();
        }
        Constructor<?> rc = member.constructor();
        if (rc != null) {
            return ec.javaResolver
                    .resolveJavaConstructorProfile(rc.getDeclaringClass(), rc)
                    .effects();
        }
        return ec.javaResolver
                .resolveJavaMethodProfile(member.owner(), member.name(), null)
                .effects();
    }

    private static EffectSet resolveCalleeType(
            EffectChecker ec,
            TypedProgramTree tree,
            int callNodeId,
            Type calleeType,
            TypedExpr calleeExpr,
            int targetCidHint,
            boolean interfaceDispatch,
            boolean hasConcreteReceiver,
            List<TypedExpr.CallArg> args) {
        if (calleeExpr != null
                && CoreEffectAnalyzer.unwrapParens(calleeExpr) instanceof TypedExpr.VarRef vr
                && isForwardedCallingBinding(tree, vr.binding())) {
            return EffectSet.IO_DECLARED;
        }
        if (calleeType instanceof Type.JavaMethod jm) {
            return ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name(), null).effects();
        }
        if (calleeType instanceof Type.JavaClassValue jcv) {
            return ec.javaResolver.resolveJavaConstructorProfile(jcv.type(), null).effects();
        }
        if (calleeType instanceof Type.Overloaded) {
            return resolveOverloadCall(
                    ec,
                    tree,
                    callNodeId,
                    targetCidHint,
                    interfaceDispatch,
                    hasConcreteReceiver,
                    args);
        }
        if (calleeType instanceof Type.Function fn) {
            return resolveBabbleFunctionCall(
                    ec, tree, fn, targetCidHint, interfaceDispatch, hasConcreteReceiver, args);
        }
        if (calleeType instanceof Type.Union u) {
            EffectSet acc = null;
            for (Type member : u.members()) {
                if (member == Type.NULL) {
                    continue;
                }
                EffectSet memberFx =
                        resolveCalleeType(
                                ec,
                                tree,
                                callNodeId,
                                member,
                                null,
                                -1,
                                interfaceDispatch,
                                hasConcreteReceiver,
                                args);
                if (memberFx == null) {
                    return null;
                }
                acc = acc == null ? memberFx : acc.intersect(memberFx);
            }
            return acc;
        }
        return null;
    }

    private static EffectSet resolveOverloadCall(
            EffectChecker ec,
            TypedProgramTree tree,
            int callNodeId,
            int targetCidHint,
            boolean interfaceDispatch,
            boolean hasConcreteReceiver,
            List<TypedExpr.CallArg> args) {
        TypedOverloadResolution ov = tree.typingFacts().resolvedOverloadCall(callNodeId);
        if (ov == null) {
            return null;
        }
        if (ov.isSplit()) {
            EffectSet acc = null;
            for (TypedOverloadResolution.SplitBranch br : ov.splitBranches()) {
                int brCid = interfaceDispatch ? -1 : br.directCallableId();
                EffectSet brFx =
                        resolveBabbleFunctionCall(
                                ec,
                                tree,
                                br.altType(),
                                brCid,
                                interfaceDispatch,
                                hasConcreteReceiver,
                                args);
                acc = acc == null ? brFx : acc.intersect(brFx);
            }
            return acc;
        }
        int ovCid =
                interfaceDispatch
                        ? -1
                        : (ov.directCallableId() > 0 ? ov.directCallableId() : targetCidHint);
        return resolveBabbleFunctionCall(
                ec, tree, ov.altType(), ovCid, interfaceDispatch, hasConcreteReceiver, args);
    }

    private static EffectSet resolveBabbleFunctionCall(
            EffectChecker ec,
            TypedProgramTree tree,
            Type.Function fn,
            int targetCidHint,
            boolean interfaceDispatch,
            boolean hasConcreteReceiver,
            List<TypedExpr.CallArg> args) {
        if (OperatorTypes.isBuiltinFunction(fn)) {
            return fn.effects();
        }
        BabbleCallContracts.ResolvedBabbleTarget known =
                BabbleCallContracts.resolveKnownBabbleTarget(
                        ec,
                        tree,
                        fn,
                        targetCidHint,
                        interfaceDispatch,
                        hasConcreteReceiver,
                        false,
                        -1);
        EffectSet baseFx;
        if (known != null) {
            SymbolicEffectSummary sym = known.symbolic();
            boolean useParametric =
                    sym != null && sym.isParametric() && fn.forwardedEffectParams().isEmpty();
            baseFx =
                    useParametric
                            ? instantiateSymbolic(ec, tree, sym, fn, args)
                            : known.summary().effects();
        } else {
            baseFx = fn.effects();
        }
        if (!fn.forwardedEffectParams().isEmpty()) {
            baseFx = combineForwardedArgs(ec, tree, baseFx, fn, args);
        }
        if (!fn.capturedCallings().isEmpty()) {
            baseFx = clearAlgebraic(baseFx.combineForwarded(EffectSet.IO_DECLARED));
        }
        return baseFx;
    }

    private record CallbackArgInfo(EffectSet effects, Type.Function fnType) {}

    private static EffectSet instantiateSymbolic(
            EffectChecker ec,
            TypedProgramTree tree,
            SymbolicEffectSummary sym,
            Type.Function fn,
            List<TypedExpr.CallArg> args) {
        if (hasSpreadArg(args)) {
            return clearAlgebraic(sym.residualEffects.combineForwarded(EffectSet.IO_DECLARED));
        }
        List<Type.Parameter> params = fn.parameters();
        int n = Math.max(params.size(), sym.calledCallbacks.length());
        EffectSet[] cbEffects = new EffectSet[n];
        Type.Function[] cbTypes = new Type.Function[n];
        for (int cbIdx = sym.calledCallbacks.nextSetBit(0);
                cbIdx >= 0;
                cbIdx = sym.calledCallbacks.nextSetBit(cbIdx + 1)) {
            TypedExpr argExpr = findArgForParam(params, args, cbIdx);
            if (argExpr != null) {
                CallbackArgInfo info = resolveCallbackArg(ec, tree, argExpr);
                cbEffects[cbIdx] = info.effects();
                cbTypes[cbIdx] = info.fnType();
            } else {
                cbEffects[cbIdx] =
                        cbIdx < sym.defaultCallbackEffects.length
                                        && sym.defaultCallbackEffects[cbIdx] != null
                                ? sym.defaultCallbackEffects[cbIdx]
                                : EffectSet.EMPTY;
                if (cbIdx < params.size() && params.get(cbIdx).type() instanceof Type.Function tf) {
                    cbTypes[cbIdx] = tf;
                }
            }
        }
        return sym.instantiate(cbEffects, cbTypes).effects();
    }

    private static EffectSet combineForwardedArgs(
            EffectChecker ec,
            TypedProgramTree tree,
            EffectSet baseFx,
            Type.Function fn,
            List<TypedExpr.CallArg> args) {
        if (hasSpreadArg(args)) {
            return clearAlgebraic(baseFx.combineForwarded(EffectSet.IO_DECLARED));
        }
        EffectSet eff = baseFx;
        List<Type.Parameter> params = fn.parameters();
        for (int pIdx : fn.forwardedEffectParams()) {
            TypedExpr argExpr = findArgForParam(params, args, pIdx);
            EffectSet cbFx =
                    argExpr != null
                            ? resolveCallbackArg(ec, tree, argExpr).effects()
                            : (pIdx < params.size()
                                            && params.get(pIdx).type() instanceof Type.Function tf
                                    ? tf.effects()
                                    : EffectSet.IO_DECLARED);
            eff = eff.combineForwarded(cbFx);
        }
        return eff.isHermetic() && eff.isDeterministic() ? eff : clearAlgebraic(eff);
    }

    private static boolean hasSpreadArg(List<TypedExpr.CallArg> args) {
        for (TypedExpr.CallArg arg : args) {
            if (arg.isSpread()) {
                return true;
            }
        }
        return false;
    }

    private static EffectSet clearAlgebraic(EffectSet eff) {
        EnumSet<Effect> stripped = EffectSet.copySet(eff.effects());
        for (Effect alg : EffectSet.ALGEBRAIC_ORDER) {
            stripped.remove(alg);
        }
        return withEffectSet(eff, stripped);
    }

    private static EffectSet withEffectSet(EffectSet eff, EnumSet<Effect> next) {
        return new EffectSet(
                next,
                eff.declared(),
                eff.mutThis(),
                eff.borrowThis(),
                eff.explicitSharedThis(),
                eff.uniqueResult(),
                eff.explicitUniqueResult(),
                eff.terminating(),
                eff.isIO(),
                eff.explicitVolatile(),
                eff.axiomatic());
    }

    private static TypedExpr findArgForParam(
            List<Type.Parameter> params, List<TypedExpr.CallArg> args, int paramIdx) {
        for (int i = 0; i < args.size(); i++) {
            if (ArgumentBinder.parameterIndexForArg(params, args, i) == paramIdx) {
                return args.get(i).expr();
            }
        }
        return null;
    }

    private static CallbackArgInfo resolveCallbackArg(
            EffectChecker ec, TypedProgramTree tree, TypedExpr argExpr) {
        TypedExpr unwrapped = CoreEffectAnalyzer.unwrapParens(argExpr);
        if (unwrapped instanceof TypedExpr.VarRef vr
                && isForwardedCallingBinding(tree, vr.binding())) {
            return new CallbackArgInfo(EffectSet.IO_DECLARED, null);
        }
        EffectSet acc = null;
        Type.Function singleFn = null;
        int memberCount = 0;
        for (Type m : Type.membersOf(unwrapped.type())) {
            if (m == Type.NULL) {
                continue;
            }
            memberCount++;
            EffectSet mFx;
            if (m instanceof Type.Function f) {
                singleFn = f;
                mFx = resolveCallbackFunction(ec, tree, f);
            } else if (m instanceof Type.JavaMethod jm) {
                mFx =
                        ec.javaResolver
                                .resolveJavaMethodProfile(jm.owner(), jm.name(), null)
                                .effects();
            } else {
                mFx = EffectSet.IO_DECLARED;
            }
            acc = acc == null ? mFx : acc.intersect(mFx);
        }
        return new CallbackArgInfo(
                acc != null ? acc : EffectSet.IO_DECLARED, memberCount == 1 ? singleFn : null);
    }

    private static EffectSet resolveCallbackFunction(
            EffectChecker ec, TypedProgramTree tree, Type.Function f) {
        BabbleCallContracts.ResolvedBabbleTarget known =
                BabbleCallContracts.resolveKnownBabbleTarget(
                        ec, tree, f, -1, false, false, false, -1);
        EffectSet fx;
        if (known != null) {
            fx =
                    known.symbolic() != null && known.symbolic().isParametric()
                            ? known.symbolic().base.effects()
                            : known.summary().effects();
        } else {
            fx = f.effects();
        }
        if (!f.capturedCallings().isEmpty() || !f.forwardedEffectParams().isEmpty()) {
            fx = fx.combineForwarded(EffectSet.IO_DECLARED);
        }
        return fx;
    }

    private static boolean isForwardedCallingBinding(TypedProgramTree tree, BindingId binding) {
        if (binding == null || binding.kind() != BindingId.BindingKind.PARAM) {
            return false;
        }
        BindingInfo info = tree.bindingInfo(binding);
        if (info == null) {
            return false;
        }
        TypedCallable owner = tree.callable(info.ownerCallableId());
        if (owner == null || owner.forwardedParams().isEmpty()) {
            return false;
        }
        return owner.params().stream()
                .anyMatch(p ->
                        binding.equals(p.binding()) && owner.forwardedParams().contains(p.index()));
    }
}
