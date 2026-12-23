package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;

/**
 * AST-free syntactic escape classifier for local closures over {@link TypedProgramTree} ({@code
 * BIP053-I1}). Identifies frame-local closures (which never outlive their enclosing frame),
 * calling-frame-local closures (which are invoked only synchronously or via {@code calling}
 * parameters), and local bindings captured by escaping closures.
 */
final class ClosureEscapeClassifier {
    private ClosureEscapeClassifier() {}

    private record ExprUse(
            boolean isDirectCallee,
            List<Type.Function> enclosingCallFns,
            List<TypedExpr.CallArg> enclosingCallArgs,
            int argIndex) {
        static final ExprUse ESCAPING = new ExprUse(false, List.of(), null, -1);
        static final ExprUse DIRECT_CALLEE = new ExprUse(true, List.of(), null, -1);
    }

    static void classify(
            TypedProgramTree tree,
            Map<Integer, Integer> frameLocalOwner,
            Map<Integer, Integer> callingFrameLocalOwner,
            Set<Integer> scopedParallelCallbacks,
            Set<BindingId> escapedCapturedLocals,
            Map<BindingId, Integer> privateLocalClassVars) {
        Map<BindingId, Integer> localFnDefs = new HashMap<>();
        Map<Integer, ExprUse> lambdaUses = new HashMap<>();
        Map<BindingId, List<ExprUse>> bindingUses = new HashMap<>();

        for (TypedExpr stmt : tree.topLevelStatements()) {
            scanClosureUses(tree, stmt, ExprUse.ESCAPING, localFnDefs, lambdaUses, bindingUses);
        }
        for (TypedTypeDecl td : tree.types()) {
            for (TypedExpr stmt : td.bodyStatements()) {
                scanClosureUses(tree, stmt, ExprUse.ESCAPING, localFnDefs, lambdaUses, bindingUses);
            }
            for (TypedExpr stmt : td.staticStatements()) {
                scanClosureUses(tree, stmt, ExprUse.ESCAPING, localFnDefs, lambdaUses, bindingUses);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            for (TypedParam p : c.params()) {
                if (p.defaultValue() != null) {
                    scanClosureUses(
                            tree,
                            p.defaultValue(),
                            ExprUse.ESCAPING,
                            localFnDefs,
                            lambdaUses,
                            bindingUses);
                }
            }
            if (c.body() != null) {
                scanClosureUses(
                        tree, c.body(), ExprUse.ESCAPING, localFnDefs, lambdaUses, bindingUses);
            }
        }

        // Anonymous inline closures passed directly as callees or borrow-slot args:
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile() || !c.isFunction() || c.ownerTypeDeclId() > 0) {
                continue;
            }
            if (localFnDefs.containsValue(c.id())) {
                continue;
            }
            ExprUse use = lambdaUses.get(c.id());
            if (use != null && isBorrowUse(tree, use, bindingUses, new HashSet<>())) {
                if (c.enclosingCallableId() > 0) {
                    frameLocalOwner.put(c.id(), c.enclosingCallableId());
                    if (isCallingUse(use)) {
                        callingFrameLocalOwner.put(c.id(), c.enclosingCallableId());
                    }
                }
                if (c.declaredEffects() != null
                        && c.declaredEffects()
                                .effects()
                                .contains(org.babblelang.effects.Effect.THREADSAFE)
                        && isThreadsafeBorrowUse(tree, use, bindingUses, new HashSet<>())) {
                    scopedParallelCallbacks.add(c.id());
                }
            }
        }

        // Named local closures `def h = fn ...`: check every VarRef use of `h`.
        for (Map.Entry<BindingId, Integer> entry : localFnDefs.entrySet()) {
            BindingId defBinding = entry.getKey();
            int fnCid = entry.getValue();
            TypedCallable fn = tree.callable(fnCid);
            if (fn == null || fn.ownerTypeDeclId() > 0) {
                continue;
            }
            BindingInfo bi = tree.bindingInfo(defBinding);
            if (bi != null && bi.isExported()) {
                continue;
            }
            boolean allBorrow = true;
            boolean allCalling = true;
            boolean allThreadsafeBorrow = true;
            for (ExprUse use : bindingUses.getOrDefault(defBinding, List.of())) {
                if (!isBorrowUse(tree, use, bindingUses, new HashSet<>())) {
                    allBorrow = false;
                    allCalling = false;
                    allThreadsafeBorrow = false;
                    break;
                }
                if (!isCallingUse(use)) {
                    allCalling = false;
                }
                if (!isThreadsafeBorrowUse(tree, use, bindingUses, new HashSet<>())) {
                    allThreadsafeBorrow = false;
                }
            }
            if (allBorrow) {
                if (fn.enclosingCallableId() > 0) {
                    frameLocalOwner.put(fnCid, fn.enclosingCallableId());
                    if (allCalling) {
                        callingFrameLocalOwner.put(fnCid, fn.enclosingCallableId());
                    }
                }
                if (allThreadsafeBorrow
                        && fn.declaredEffects() != null
                        && fn.declaredEffects()
                                .effects()
                                .contains(org.babblelang.effects.Effect.THREADSAFE)) {
                    scopedParallelCallbacks.add(fnCid);
                }
            }
        }

        // Identify local `var`s owned privately by a single-instance local class (BIP053-D12).
        classifyPrivateLocalClassVars(tree, privateLocalClassVars);

        // Mark local defs captured by any escaping closure so they are not treated as private
        // frame locals. Non-reassigned defs and private single-instance vars captured by a local
        // class stay owned scope locals so BIP053-D12 local-class borrowed captures track
        // borrow/escape at construction time.
        for (TypedCallable c : tree.callables()) {
            if (c.inFile() && c.isFunction() && !frameLocalOwner.containsKey(c.id())) {
                if (c.ownerTypeDeclId() > 0) {
                    for (BindingId b : c.capturedBindings()) {
                        BindingInfo bi = tree.bindingInfo(b);
                        if (bi != null
                                && bi.isReassigned()
                                && !Integer.valueOf(c.ownerTypeDeclId())
                                        .equals(privateLocalClassVars.get(b))) {
                            escapedCapturedLocals.add(b);
                        }
                    }
                } else {
                    escapedCapturedLocals.addAll(c.capturedBindings());
                }
            }
        }
    }

    private static void classifyPrivateLocalClassVars(
            TypedProgramTree tree, Map<BindingId, Integer> privateLocalClassVars) {
        Map<Integer, BindingId> classDefBinding = new HashMap<>();
        Map<BindingId, Integer> classDefCount = new HashMap<>();
        Map<BindingId, Boolean> classSingleCallOk = new HashMap<>();
        Map<BindingId, Set<Integer>> varUseOwners = new HashMap<>();
        for (TypedExpr stmt : tree.topLevelStatements()) {
            scanVarAndClassUses(
                    tree,
                    stmt,
                    0,
                    false,
                    classDefBinding,
                    classDefCount,
                    classSingleCallOk,
                    varUseOwners);
        }
        for (TypedTypeDecl td : tree.types()) {
            for (TypedExpr stmt : td.bodyStatements()) {
                scanVarAndClassUses(
                        tree,
                        stmt,
                        td.id(),
                        false,
                        classDefBinding,
                        classDefCount,
                        classSingleCallOk,
                        varUseOwners);
            }
            for (TypedExpr stmt : td.staticStatements()) {
                scanVarAndClassUses(
                        tree,
                        stmt,
                        0,
                        false,
                        classDefBinding,
                        classDefCount,
                        classSingleCallOk,
                        varUseOwners);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            int tdOwner = c.ownerTypeDeclId() > 0 ? c.ownerTypeDeclId() : 0;
            for (TypedParam p : c.params()) {
                if (p.defaultValue() != null) {
                    scanVarAndClassUses(
                            tree,
                            p.defaultValue(),
                            tdOwner,
                            false,
                            classDefBinding,
                            classDefCount,
                            classSingleCallOk,
                            varUseOwners);
                }
            }
            if (c.body() != null) {
                scanVarAndClassUses(
                        tree,
                        c.body(),
                        tdOwner,
                        false,
                        classDefBinding,
                        classDefCount,
                        classSingleCallOk,
                        varUseOwners);
            }
        }
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile() || td.isStaticTopLevel() || td.capturedBindings().isEmpty()) {
                continue;
            }
            BindingId clsBind = classDefBinding.get(td.id());
            if (clsBind == null
                    || classDefCount.getOrDefault(clsBind, 0) != 1
                    || !Boolean.TRUE.equals(classSingleCallOk.get(clsBind))) {
                continue;
            }
            for (BindingId b : td.capturedBindings()) {
                BindingInfo bi = tree.bindingInfo(b);
                if (bi == null
                        || !bi.isReassigned()
                        || bi.isFileScope()
                        || bi.isClassOrInterfaceBodyScope()
                        || bi.isStaticBodyScope()
                        || bi.isMemberOrStaticDef()
                        || b.kind() == BindingId.BindingKind.PARAM) {
                    continue;
                }
                Set<Integer> owners = varUseOwners.get(b);
                if (owners != null && owners.size() == 1 && owners.contains(td.id())) {
                    privateLocalClassVars.put(b, td.id());
                }
            }
        }
    }

    private static void scanVarAndClassUses(
            TypedProgramTree tree,
            TypedExpr expr,
            int currentTdOwner,
            boolean inLoop,
            Map<Integer, BindingId> classDefBinding,
            Map<BindingId, Integer> classDefCount,
            Map<BindingId, Boolean> classSingleCallOk,
            Map<BindingId, Set<Integer>> varUseOwners) {
        if (expr == null) {
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl def) {
            if (def.binding() != null && def.init() instanceof TypedExpr.TypeDeclExpr tde) {
                classDefBinding.put(tde.typeDeclId(), def.binding());
                return;
            }
            if (def.init() != null) {
                scanVarAndClassUses(
                        tree,
                        def.init(),
                        currentTdOwner,
                        inLoop,
                        classDefBinding,
                        classDefCount,
                        classSingleCallOk,
                        varUseOwners);
            }
            return;
        }
        if (expr instanceof TypedExpr.VarRef ref && ref.binding() != null) {
            varUseOwners.computeIfAbsent(ref.binding(), k -> new HashSet<>()).add(currentTdOwner);
            classDefCount.merge(ref.binding(), 1, Integer::sum);
            classSingleCallOk.put(ref.binding(), Boolean.FALSE);
            return;
        }
        if (expr instanceof TypedExpr.Assign a) {
            if (a.binding() != null) {
                varUseOwners.computeIfAbsent(a.binding(), k -> new HashSet<>()).add(currentTdOwner);
            }
            scanVarAndClassUses(
                    tree,
                    a.rhs(),
                    currentTdOwner,
                    inLoop,
                    classDefBinding,
                    classDefCount,
                    classSingleCallOk,
                    varUseOwners);
            return;
        }
        if (expr instanceof TypedExpr.NewBabble nb) {
            if (nb.classExpr() instanceof TypedExpr.VarRef ref && ref.binding() != null) {
                int nextCount = classDefCount.merge(ref.binding(), 1, Integer::sum);
                if (nextCount == 1 && !inLoop) {
                    classSingleCallOk.putIfAbsent(ref.binding(), Boolean.TRUE);
                } else {
                    classSingleCallOk.put(ref.binding(), Boolean.FALSE);
                }
            } else if (nb.classExpr() != null) {
                scanVarAndClassUses(
                        tree,
                        nb.classExpr(),
                        currentTdOwner,
                        inLoop,
                        classDefBinding,
                        classDefCount,
                        classSingleCallOk,
                        varUseOwners);
            }
            for (TypedExpr.CallArg arg : nb.args()) {
                scanVarAndClassUses(
                        tree,
                        arg.expr(),
                        currentTdOwner,
                        inLoop,
                        classDefBinding,
                        classDefCount,
                        classSingleCallOk,
                        varUseOwners);
            }
            return;
        }
        if (expr instanceof TypedExpr.While wl) {
            scanVarAndClassUses(
                    tree,
                    wl.condition(),
                    currentTdOwner,
                    true,
                    classDefBinding,
                    classDefCount,
                    classSingleCallOk,
                    varUseOwners);
            scanVarAndClassUses(
                    tree,
                    wl.body(),
                    currentTdOwner,
                    true,
                    classDefBinding,
                    classDefCount,
                    classSingleCallOk,
                    varUseOwners);
            return;
        }
        if (expr instanceof TypedExpr.Forever fr) {
            scanVarAndClassUses(
                    tree,
                    fr.body(),
                    currentTdOwner,
                    true,
                    classDefBinding,
                    classDefCount,
                    classSingleCallOk,
                    varUseOwners);
            return;
        }
        if (expr instanceof TypedExpr.For fl) {
            scanVarAndClassUses(
                    tree,
                    fl.iterable(),
                    currentTdOwner,
                    inLoop,
                    classDefBinding,
                    classDefCount,
                    classSingleCallOk,
                    varUseOwners);
            scanVarAndClassUses(
                    tree,
                    fl.body(),
                    currentTdOwner,
                    true,
                    classDefBinding,
                    classDefCount,
                    classSingleCallOk,
                    varUseOwners);
            return;
        }
        if (expr instanceof TypedExpr.Lambda || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        TypedTreeWalk.forEachChild(
                expr,
                child ->
                        scanVarAndClassUses(
                                tree,
                                child,
                                currentTdOwner,
                                inLoop,
                                classDefBinding,
                                classDefCount,
                                classSingleCallOk,
                                varUseOwners));
    }

    private static void scanClosureUses(
            TypedProgramTree tree,
            TypedExpr expr,
            ExprUse use,
            Map<BindingId, Integer> localFnDefs,
            Map<Integer, ExprUse> lambdaUses,
            Map<BindingId, List<ExprUse>> bindingUses) {
        if (expr == null) {
            return;
        }
        if (expr instanceof TypedExpr.Block b && b.statements().size() == 1) {
            scanClosureUses(tree, b.statements().get(0), use, localFnDefs, lambdaUses, bindingUses);
            return;
        }
        if (expr instanceof TypedExpr.Widen w) {
            scanClosureUses(tree, w.expr(), use, localFnDefs, lambdaUses, bindingUses);
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl def) {
            BindingId b = def.binding();
            BindingInfo info = b != null ? tree.bindingInfo(b) : null;
            if (b != null
                    && info != null
                    && !info.isFileScope()
                    && !info.isClassOrInterfaceBodyScope()
                    && !info.isStaticBodyScope()
                    && !info.isMemberOrStaticDef()
                    && !info.isReassigned()
                    && def.init() instanceof TypedExpr.Lambda lam) {
                TypedCallable fn = tree.callable(lam.callableId());
                if (fn != null && fn.ownerTypeDeclId() <= 0 && fn.enclosingCallableId() > 0) {
                    localFnDefs.put(b, lam.callableId());
                    return;
                }
            }
            if (def.init() != null) {
                scanClosureUses(
                        tree, def.init(), ExprUse.ESCAPING, localFnDefs, lambdaUses, bindingUses);
            }
            return;
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            lambdaUses.put(lam.callableId(), use);
            return;
        }
        if (expr instanceof TypedExpr.VarRef ref && ref.binding() != null) {
            bindingUses.computeIfAbsent(ref.binding(), k -> new ArrayList<>()).add(use);
            return;
        }
        if (expr instanceof TypedExpr.CallBabble cb) {
            scanCallParts(
                    tree,
                    cb.nodeId(),
                    cb.calleeExpr(),
                    cb.calleeExpr() != null ? cb.calleeExpr().type() : null,
                    cb.args(),
                    localFnDefs,
                    lambdaUses,
                    bindingUses);
            return;
        }
        if (expr instanceof TypedExpr.InvokeValue iv) {
            scanCallParts(
                    tree,
                    iv.nodeId(),
                    iv.calleeExpr(),
                    iv.calleeExpr() != null ? iv.calleeExpr().type() : null,
                    iv.args(),
                    localFnDefs,
                    lambdaUses,
                    bindingUses);
            return;
        }
        if (expr instanceof TypedExpr.CallMethod cm) {
            if (cm.receiver() != null) {
                scanClosureUses(
                        tree,
                        cm.receiver(),
                        ExprUse.ESCAPING,
                        localFnDefs,
                        lambdaUses,
                        bindingUses);
            }
            scanCallArgs(
                    tree,
                    cm.nodeId(),
                    cm.calleeType(),
                    cm.args(),
                    localFnDefs,
                    lambdaUses,
                    bindingUses);
            return;
        }
        if (expr instanceof TypedExpr.CallSuper cs) {
            scanCallArgs(
                    tree,
                    cs.nodeId(),
                    cs.calleeType(),
                    cs.args(),
                    localFnDefs,
                    lambdaUses,
                    bindingUses);
            return;
        }
        if (expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        TypedTreeWalk.forEachChild(
                expr,
                child ->
                        scanClosureUses(
                                tree,
                                child,
                                ExprUse.ESCAPING,
                                localFnDefs,
                                lambdaUses,
                                bindingUses));
    }

    private static void scanCallParts(
            TypedProgramTree tree,
            int callNodeId,
            TypedExpr calleeExpr,
            Type calleeType,
            List<TypedExpr.CallArg> args,
            Map<BindingId, Integer> localFnDefs,
            Map<Integer, ExprUse> lambdaUses,
            Map<BindingId, List<ExprUse>> bindingUses) {
        if (calleeExpr != null) {
            scanClosureUses(
                    tree, calleeExpr, ExprUse.DIRECT_CALLEE, localFnDefs, lambdaUses, bindingUses);
        }
        scanCallArgs(tree, callNodeId, calleeType, args, localFnDefs, lambdaUses, bindingUses);
    }

    private static List<Type.Function> resolveCalleeFns(
            TypedProgramTree tree, int callNodeId, Type calleeType) {
        if (calleeType instanceof Type.Function f) {
            return List.of(f);
        }
        if (calleeType instanceof Type.Overloaded ov) {
            TypedOverloadResolution resolved = tree.typingFacts().resolvedOverloadCall(callNodeId);
            if (resolved != null) {
                if (!resolved.isSplit() && resolved.altType() != null) {
                    return List.of(resolved.altType());
                }
                if (resolved.isSplit()) {
                    List<Type.Function> fns = new ArrayList<>(resolved.splitBranches().size());
                    for (TypedOverloadResolution.SplitBranch sb : resolved.splitBranches()) {
                        if (sb.altType() != null) {
                            fns.add(sb.altType());
                        }
                    }
                    return fns;
                }
            }
            return ov.alternatives();
        }
        return List.of();
    }

    private static void scanCallArgs(
            TypedProgramTree tree,
            int callNodeId,
            Type calleeType,
            List<TypedExpr.CallArg> args,
            Map<BindingId, Integer> localFnDefs,
            Map<Integer, ExprUse> lambdaUses,
            Map<BindingId, List<ExprUse>> bindingUses) {
        List<Type.Function> fns = resolveCalleeFns(tree, callNodeId, calleeType);
        for (int i = 0; i < args.size(); i++) {
            ExprUse argUse = !fns.isEmpty() ? new ExprUse(false, fns, args, i) : ExprUse.ESCAPING;
            scanClosureUses(tree, args.get(i).expr(), argUse, localFnDefs, lambdaUses, bindingUses);
        }
    }

    private static boolean isCallingUse(ExprUse use) {
        if (use.isDirectCallee()) {
            return true;
        }
        if (use.enclosingCallFns().isEmpty()) {
            return false;
        }
        for (Type.Function fn : use.enclosingCallFns()) {
            int pIdx =
                    ArgumentBinder.parameterIndexForArg(
                            fn.parameters(), use.enclosingCallArgs(), use.argIndex());
            if (pIdx < 0 || !fn.forwardedEffectParams().contains(pIdx)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isThreadsafeBorrowUse(
            TypedProgramTree tree,
            ExprUse use,
            Map<BindingId, List<ExprUse>> bindingUses,
            Set<BindingId> visited) {
        if (use.isDirectCallee()) {
            return true;
        }
        if (use.enclosingCallFns().isEmpty()) {
            return false;
        }
        for (Type.Function fn : use.enclosingCallFns()) {
            if (!isThreadsafeBorrowUseForFn(tree, fn, use, bindingUses, visited)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isThreadsafeBorrowUseForFn(
            TypedProgramTree tree,
            Type.Function fn,
            ExprUse use,
            Map<BindingId, List<ExprUse>> bindingUses,
            Set<BindingId> visited) {
        int pIdx =
                ArgumentBinder.parameterIndexForArg(
                        fn.parameters(), use.enclosingCallArgs(), use.argIndex());
        if (pIdx < 0 || pIdx >= fn.parameters().size()) {
            return false;
        }
        int targetCid = tree.typingFacts().functionLiteralId(fn);
        TypedCallable target = targetCid > 0 ? tree.callable(targetCid) : null;
        boolean calleeThreadsafe =
                fn.effects().isThreadsafe()
                        || (target != null
                                && target.declaredEffects() != null
                                && target.declaredEffects()
                                        .effects()
                                        .contains(org.babblelang.effects.Effect.THREADSAFE));
        if (!calleeThreadsafe) {
            return false;
        }
        if (fn.forwardedEffectParams().contains(pIdx)) {
            return true;
        }
        if (target != null && target.inFile()) {
            return parameterNeverEscapesSyntactically(tree, target, pIdx, bindingUses, visited);
        }
        Type.Parameter param = fn.parameters().get(pIdx);
        return param.borrow() && Type.withoutNull(param.type()) instanceof Type.Function;
    }

    private static boolean isBorrowUse(
            TypedProgramTree tree,
            ExprUse use,
            Map<BindingId, List<ExprUse>> bindingUses,
            Set<BindingId> visited) {
        if (use.isDirectCallee()) {
            return true;
        }
        if (use.enclosingCallFns().isEmpty()) {
            return false;
        }
        for (Type.Function fn : use.enclosingCallFns()) {
            if (!isBorrowUseForFn(tree, fn, use, bindingUses, visited)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBorrowUseForFn(
            TypedProgramTree tree,
            Type.Function fn,
            ExprUse use,
            Map<BindingId, List<ExprUse>> bindingUses,
            Set<BindingId> visited) {
        int pIdx =
                ArgumentBinder.parameterIndexForArg(
                        fn.parameters(), use.enclosingCallArgs(), use.argIndex());
        if (pIdx < 0 || pIdx >= fn.parameters().size()) {
            return false;
        }
        if (fn.forwardedEffectParams().contains(pIdx)) {
            return true;
        }
        int targetCid = tree.typingFacts().functionLiteralId(fn);
        TypedCallable target = targetCid > 0 ? tree.callable(targetCid) : null;
        if (target != null && target.inFile()) {
            return parameterNeverEscapesSyntactically(tree, target, pIdx, bindingUses, visited);
        }
        Type.Parameter param = fn.parameters().get(pIdx);
        if (param.borrow()) {
            Type res = Type.withoutNull(fn.result());
            if (fn.effects().isThreadsafe()
                    && Type.withoutNull(param.type()) instanceof Type.Function pf
                    && pf.effects().isThreadsafe()
                    && !(res instanceof Type.Function)
                    && res != Type.ANY) {
                return true;
            }
            return Type.isCoreScalar(res) || res == Type.NULL || res == Type.NOTHING;
        }
        return false;
    }

    private static boolean parameterNeverEscapesSyntactically(
            TypedProgramTree tree,
            TypedCallable target,
            int paramIdx,
            Map<BindingId, List<ExprUse>> bindingUses,
            Set<BindingId> visited) {
        if (paramIdx < 0 || paramIdx >= target.params().size()) {
            return false;
        }
        BindingId targetBinding = target.params().get(paramIdx).binding();
        if (targetBinding == null || !visited.add(targetBinding)) {
            return false;
        }
        for (ExprUse use : bindingUses.getOrDefault(targetBinding, List.of())) {
            if (!isBorrowUse(tree, use, bindingUses, visited)) {
                return false;
            }
        }
        return true;
    }
}
