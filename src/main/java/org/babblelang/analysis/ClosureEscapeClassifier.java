package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;

/**
 * ANTLR-free syntactic escape classifier for local closures over {@link TypedProgramTree} ({@code
 * BIP053-I1}). Identifies frame-local closures (which never outlive their enclosing frame),
 * calling-frame-local closures (which are invoked only synchronously or via {@code calling}
 * parameters), and local bindings captured by escaping closures.
 */
final class ClosureEscapeClassifier {
    private ClosureEscapeClassifier() {}

    private record ExprUse(
            boolean isDirectCallee,
            Type.Function enclosingCallFn,
            List<TypedExpr.CallArg> enclosingCallArgs,
            int argIndex) {
        static final ExprUse ESCAPING = new ExprUse(false, null, null, -1);
        static final ExprUse DIRECT_CALLEE = new ExprUse(true, null, null, -1);
    }

    static void classify(
            TypedProgramTree tree,
            Map<Integer, Integer> frameLocalOwner,
            Map<Integer, Integer> callingFrameLocalOwner,
            Set<BindingId> escapedCapturedLocals) {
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
            if (!c.inFile()
                    || !c.isFunction()
                    || c.ownerTypeDeclId() > 0
                    || c.enclosingCallableId() <= 0) {
                continue;
            }
            if (localFnDefs.containsValue(c.id())) {
                continue;
            }
            ExprUse use = lambdaUses.get(c.id());
            if (use != null && isBorrowUse(tree, use, bindingUses, new HashSet<>())) {
                frameLocalOwner.put(c.id(), c.enclosingCallableId());
                if (isCallingUse(use)) {
                    callingFrameLocalOwner.put(c.id(), c.enclosingCallableId());
                }
            }
        }

        // Named local closures `def h = fn ...`: check every VarRef use of `h`.
        for (Map.Entry<BindingId, Integer> entry : localFnDefs.entrySet()) {
            BindingId defBinding = entry.getKey();
            int fnCid = entry.getValue();
            TypedCallable fn = tree.callable(fnCid);
            if (fn == null || fn.ownerTypeDeclId() > 0 || fn.enclosingCallableId() <= 0) {
                continue;
            }
            boolean allBorrow = true;
            boolean allCalling = true;
            for (ExprUse use : bindingUses.getOrDefault(defBinding, List.of())) {
                if (!isBorrowUse(tree, use, bindingUses, new HashSet<>())) {
                    allBorrow = false;
                    allCalling = false;
                    break;
                }
                if (!isCallingUse(use)) {
                    allCalling = false;
                }
            }
            if (allBorrow) {
                frameLocalOwner.put(fnCid, fn.enclosingCallableId());
                if (allCalling) {
                    callingFrameLocalOwner.put(fnCid, fn.enclosingCallableId());
                }
            }
        }

        // Mark local defs captured by any escaping closure so they are not treated as private
        // frame locals.
        for (TypedCallable c : tree.callables()) {
            if (c.inFile() && c.isFunction() && !frameLocalOwner.containsKey(c.id())) {
                escapedCapturedLocals.addAll(c.capturedBindings());
            }
        }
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
        if (expr instanceof TypedExpr.Narrow n) {
            scanClosureUses(tree, n.expr(), use, localFnDefs, lambdaUses, bindingUses);
            return;
        }
        if (expr instanceof TypedExpr.SamWrap s) {
            scanClosureUses(tree, s.expr(), use, localFnDefs, lambdaUses, bindingUses);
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
            scanCallArgs(tree, cm.calleeType(), cm.args(), localFnDefs, lambdaUses, bindingUses);
            return;
        }
        if (expr instanceof TypedExpr.CallSuper cs) {
            scanCallArgs(tree, cs.calleeType(), cs.args(), localFnDefs, lambdaUses, bindingUses);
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
        scanCallArgs(tree, calleeType, args, localFnDefs, lambdaUses, bindingUses);
    }

    private static void scanCallArgs(
            TypedProgramTree tree,
            Type calleeType,
            List<TypedExpr.CallArg> args,
            Map<BindingId, Integer> localFnDefs,
            Map<Integer, ExprUse> lambdaUses,
            Map<BindingId, List<ExprUse>> bindingUses) {
        Type.Function fn = calleeType instanceof Type.Function f ? f : null;
        for (int i = 0; i < args.size(); i++) {
            ExprUse argUse = fn != null ? new ExprUse(false, fn, args, i) : ExprUse.ESCAPING;
            scanClosureUses(tree, args.get(i).expr(), argUse, localFnDefs, lambdaUses, bindingUses);
        }
    }

    private static boolean isCallingUse(ExprUse use) {
        if (use.isDirectCallee()) {
            return true;
        }
        if (use.enclosingCallFn() != null) {
            int pIdx =
                    ArgumentBinder.parameterIndexForArg(
                            use.enclosingCallFn().parameters(),
                            use.enclosingCallArgs(),
                            use.argIndex());
            return pIdx >= 0 && use.enclosingCallFn().forwardedEffectParams().contains(pIdx);
        }
        return false;
    }

    private static boolean isBorrowUse(
            TypedProgramTree tree,
            ExprUse use,
            Map<BindingId, List<ExprUse>> bindingUses,
            Set<BindingId> visited) {
        if (use.isDirectCallee()) {
            return true;
        }
        Type.Function fn = use.enclosingCallFn();
        if (fn == null) {
            return false;
        }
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
        if (fn.parameters().get(pIdx).borrow()) {
            Type res = Type.withoutNull(fn.result());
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
