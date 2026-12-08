package org.babblelang.analysis;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypeRef;

/**
 * Computes {@link TypeDescriptor#singletonBabbleClass} across {@link TypedProgramTree} via monotone
 * fixed-point pruning ({@code BIP065-D5}): identifies static top-level capture-free {@code record},
 * {@code class}, and {@code enum} declarations whose runtime {@code BabbleClass} has zero mutable
 * {@code static var} state and zero reads/writes of mutable or {@code ScriptContext}-bound {@code
 * Namespace} slots, enabling {@code $babble$class$static} hoisting without per-instance {@code
 * $babble$class} fields or {@code <init>(BabbleClass, ...)} parameters.
 *
 * <p>A hoisted {@code BabbleClass} is shared by every evaluation of a compiled script, and keeps
 * the namespace of the evaluation that created it. So every value it can observe that is computed
 * once per evaluation (a top-level {@code def} initializer, a static field or static statement)
 * must be the same in every evaluation: a call or allocation qualifies only when it is hermetic,
 * deterministic, and yields a value with value identity ({@link #isOnceValueInvariant}). A fresh
 * {@code java.util.ArrayList()} or {@code System.getProperty(...)} does not.
 *
 * <p>Enums always compile to shared JVM enum constants. An enum that fails the same checks is
 * marked {@link TypeDescriptor#enumPerEval}: each evaluation then builds its own {@code
 * BabbleClass} (static members, static block, method closures) and, when a backing value
 * initializer is not invariant ({@link TypeDescriptor#enumPerEvalValues}), its own backing values.
 */
final class SingletonClassAnalyzer {
    private final TypedProgramTree tree;
    private final Set<Integer> localTypeIds = new LinkedHashSet<>();
    private final Map<String, Integer> localTypeNodeToId = new LinkedHashMap<>();
    private final Map<BindingId, Integer> typeBodyBindingOwner = new LinkedHashMap<>();
    private final Set<Integer> candidateTypes = new LinkedHashSet<>();
    private final Set<Integer> candidateCallables = new LinkedHashSet<>();
    private final Map<BindingId, TypedExpr> topDefInits = new LinkedHashMap<>();
    private final Set<BindingId> candidateTopDefs = new LinkedHashSet<>();

    private SingletonClassAnalyzer(TypedProgramTree tree) {
        this.tree = tree;
    }

    static void publish(TypedProgramTree tree) {
        new SingletonClassAnalyzer(tree).run();
    }

    private void run() {
        Set<BindingId> duplicateTopDefs = new LinkedHashSet<>();
        collectTopLevelFinalDefs(tree.topLevelStatements(), duplicateTopDefs);
        for (BindingId dup : duplicateTopDefs) {
            topDefInits.remove(dup);
        }
        for (TypedTypeDecl decl : tree.types()) {
            localTypeIds.add(decl.id());
            if (decl.typeNodeId() != null) {
                localTypeNodeToId.put(decl.typeNodeId(), decl.id());
            }
            if (decl.isEnum()) {
                if (hasNoMutableStaticField(decl)) {
                    candidateTypes.add(decl.id());
                }
            } else if (decl.isInterface()) {
                if (decl.isStaticTopLevel() && decl.capturedBindings().isEmpty()) {
                    candidateTypes.add(decl.id());
                }
            } else if (!decl.isObject()
                    && decl.isStaticTopLevel()
                    && decl.capturedBindings().isEmpty()
                    && hasNoMutableStaticField(decl)) {
                candidateTypes.add(decl.id());
                for (BindingId b : decl.declaredFrameBindings()) {
                    typeBodyBindingOwner.put(b, decl.id());
                }
                for (BindingId b : decl.staticBlockDeclaredBindings()) {
                    BindingInfo bi = tree.bindingInfo(b);
                    if (bi != null && !bi.isVar() && !bi.isReassigned()) {
                        typeBodyBindingOwner.put(b, decl.id());
                    }
                }
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.isNamespaceScope()) {
                candidateCallables.add(c.id());
            }
        }
        candidateTopDefs.addAll(topDefInits.keySet());

        boolean changed = true;
        while (changed) {
            changed = false;
            var callIt = candidateCallables.iterator();
            while (callIt.hasNext()) {
                int cid = callIt.next();
                TypedCallable c = tree.callable(cid);
                if (c == null || !isCallableEvalInvariant(c)) {
                    callIt.remove();
                    changed = true;
                }
            }
            var defIt = candidateTopDefs.iterator();
            while (defIt.hasNext()) {
                BindingId bid = defIt.next();
                TypedExpr init = topDefInits.get(bid);
                if (init == null || !isExprEvalInvariant(init, -1) || !isOnceValueInvariant(init)) {
                    defIt.remove();
                    changed = true;
                }
            }
            var typeIt = candidateTypes.iterator();
            while (typeIt.hasNext()) {
                int tid = typeIt.next();
                TypedTypeDecl decl = tree.typeDecl(tid);
                if (decl == null || !isTypeDeclEvalInvariant(decl)) {
                    typeIt.remove();
                    changed = true;
                }
            }
        }

        for (TypedTypeDecl decl : tree.types()) {
            TypeDescriptor desc = decl.typeDescriptor();
            if (decl.isEnum()) {
                desc.singletonBabbleClass = true;
                desc.enumPerEval = !candidateTypes.contains(decl.id());
                desc.enumPerEvalValues =
                        desc.enumPerEval && desc.hasEnumValue() && !areEnumInitsInvariant(decl);
            } else if (!decl.isInterface() && !decl.isObject()) {
                desc.singletonBabbleClass = candidateTypes.contains(decl.id());
            }
        }
    }

    private boolean areEnumInitsInvariant(TypedTypeDecl decl) {
        for (TypedTypeDecl.TypedEnumConstant c : decl.enumConstants()) {
            if (c.initExpr() != null
                    && (!isExprEvalInvariant(c.initExpr(), decl.id())
                            || !isOnceValueInvariant(c.initExpr()))) {
                return false;
            }
        }
        return true;
    }

    private void collectTopLevelFinalDefs(List<TypedExpr> stmts, Set<BindingId> duplicateTopDefs) {
        for (TypedExpr stmt : stmts) {
            if (stmt instanceof TypedExpr.Block blk && !blk.opensScope()) {
                collectTopLevelFinalDefs(blk.statements(), duplicateTopDefs);
            } else if (stmt instanceof TypedExpr.LocalDecl d
                    && !d.isVar()
                    && d.binding() != null
                    && d.defKind() == LoweringTargets.DefKind.LEXICAL) {
                BindingInfo bi = tree.bindingInfo(d.binding());
                if (bi != null
                        && !bi.isVar()
                        && !bi.isReassigned()
                        && bi.inFile()
                        && bi.isFileScope()) {
                    if (topDefInits.containsKey(d.binding())) {
                        duplicateTopDefs.add(d.binding());
                    } else {
                        topDefInits.put(d.binding(), d.init());
                    }
                }
            }
        }
    }

    private static boolean hasNoMutableStaticField(TypedTypeDecl decl) {
        for (TypedFieldDecl sf : decl.staticFields()) {
            if (sf.isVar()) {
                return false;
            }
        }
        return true;
    }

    private boolean isTypeDeclEvalInvariant(TypedTypeDecl decl) {
        for (Object parent : decl.parents()) {
            if (parent instanceof TypeDescriptor p) {
                Integer localId = localTypeNodeToId.get(p.id);
                if (localId != null) {
                    if (!candidateTypes.contains(localId)) {
                        return false;
                    }
                } else if (!p.staticTopLevel) {
                    return false;
                }
            }
        }
        for (TypedTypeRef ref : decl.parentTypeRefs()) {
            if (ref.rootBinding() != null && !candidateTopDefs.contains(ref.rootBinding())) {
                return false;
            }
        }
        for (TypedCallable init : decl.inits()) {
            if (!candidateCallables.contains(init.id())) {
                return false;
            }
        }
        for (TypedCallable m : decl.methods()) {
            if (!candidateCallables.contains(m.id())) {
                return false;
            }
        }
        for (TypedCallable sm : decl.staticMethods()) {
            if (!candidateCallables.contains(sm.id())) {
                return false;
            }
        }
        for (TypedFieldDecl f : decl.fields()) {
            if (f.initializer() != null && !isExprEvalInvariant(f.initializer(), decl.id())) {
                return false;
            }
        }
        for (TypedFieldDecl sf : decl.staticFields()) {
            if (sf.initializer() != null
                    && (!isExprEvalInvariant(sf.initializer(), decl.id())
                            || !isStaticInitPure(sf.initializer())
                            || !isOnceValueInvariant(sf.initializer()))) {
                return false;
            }
        }
        if (decl.isEnum() && !areEnumInitsInvariant(decl)) {
            return false;
        }
        for (TypedExpr s : decl.bodyStatements()) {
            if (!isExprEvalInvariant(s, decl.id())) {
                return false;
            }
        }
        for (TypedExpr s : decl.staticStatements()) {
            if (!isExprEvalInvariant(s, decl.id())
                    || !isStaticInitPure(s)
                    || !isOnceValueInvariant(s)) {
                return false;
            }
        }
        return true;
    }

    private boolean isCallableEvalInvariant(TypedCallable c) {
        for (BindingId cap : c.capturedBindings()) {
            if (!isCapturedBindingInvariant(cap)) {
                return false;
            }
        }
        int ownerTid = c.ownerTypeDeclId();
        for (TypedParam p : c.params()) {
            if (p.defaultValue() != null && !isExprEvalInvariant(p.defaultValue(), ownerTid)) {
                return false;
            }
        }
        return c.body() == null || isExprEvalInvariant(c.body(), ownerTid);
    }

    private boolean isCapturedBindingInvariant(BindingId cap) {
        BindingInfo bi = tree.bindingInfo(cap);
        if (bi == null || !bi.isFrameVar()) {
            return false;
        }
        if (bi.ownerCallableId() > 0 && candidateCallables.contains(bi.ownerCallableId())) {
            return true;
        }
        Integer ownerTid = typeBodyBindingOwner.get(cap);
        return ownerTid != null && candidateTypes.contains(ownerTid);
    }

    private boolean isStaticInitPure(TypedExpr expr) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.OverloadLiteral
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return true;
        }
        if (expr instanceof TypedExpr.Throw
                || expr instanceof TypedExpr.TypeCast
                || expr instanceof TypedExpr.NonNullAssert) {
            return false;
        }
        if (expr instanceof TypedExpr.CallBabble
                || expr instanceof TypedExpr.CallMethod
                || expr instanceof TypedExpr.CallJava
                || expr instanceof TypedExpr.CallCollection
                || expr instanceof TypedExpr.CallSuper
                || expr instanceof TypedExpr.InvokeValue
                || expr instanceof TypedExpr.NewBabble) {
            EffectSet eff = tree.lowering().callEffects(expr.nodeId());
            if (!eff.isHermetic() || !eff.isDeterministic() || !eff.isNothrow()) {
                return false;
            }
        }
        boolean[] ok = {true};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (ok[0] && !isStaticInitPure(child)) {
                        ok[0] = false;
                    }
                });
        return ok[0];
    }

    private boolean isExprEvalInvariant(TypedExpr expr, int ownerTid) {
        if (expr == null) {
            return true;
        }
        if (expr instanceof TypedExpr.Block blk && blk.isNamespaceScope()) {
            return false;
        }
        if (expr instanceof TypedExpr.Assign a) {
            BindingInfo bi = a.binding() != null ? tree.bindingInfo(a.binding()) : null;
            if (bi == null || !bi.isFrameVar()) {
                return false;
            }
        } else if (expr instanceof TypedExpr.VarRef vr) {
            switch (vr.refKind()) {
                case LOCAL, PARAM -> {
                    BindingInfo bi = vr.binding() != null ? tree.bindingInfo(vr.binding()) : null;
                    if (bi == null || !bi.isFrameVar()) {
                        return false;
                    }
                }
                case JAVA_CLASS -> {}
                case CLASS_REF -> {
                    if (!(vr.type() instanceof Type.ClassValue cv)
                            || !isTypeDescriptorInvariant(cv.descriptor())) {
                        return false;
                    }
                }
                case BABBLE_AXIOM -> {
                    return false;
                }
                case IMPLICIT -> {
                    if (!BuiltinAxioms.current().builtins().containsKey(vr.name())) {
                        return false;
                    }
                }
                case MODULE_EXPORT, GLOBAL -> {
                    if (vr.binding() == null) {
                        return false;
                    }
                    BindingInfo bi = tree.bindingInfo(vr.binding());
                    if (bi == null || !bi.inFile() || bi.isVar() || bi.isReassigned()) {
                        return false;
                    }
                    if (!bi.isFrameVar()
                            && !(bi.isMemberOrStaticDef() && bi.ownerTypeDeclId() == ownerTid)
                            && !candidateTopDefs.contains(vr.binding())) {
                        return false;
                    }
                }
            }
        } else if (expr instanceof TypedExpr.Lambda lam) {
            if (!candidateCallables.contains(lam.callableId())) {
                return false;
            }
        } else if (expr instanceof TypedExpr.OverloadLiteral ov) {
            for (int altId : ov.altCallableIds()) {
                if (altId > 0 && !candidateCallables.contains(altId)) {
                    return false;
                }
            }
        } else if (expr instanceof TypedExpr.TypeDeclExpr tde) {
            if (!localTypeIds.contains(tde.typeDeclId())
                    || !candidateTypes.contains(tde.typeDeclId())) {
                return false;
            }
        } else if (expr instanceof TypedExpr.CallBabble cb
                && tree.typingFacts().isModuleImportCall(cb.nodeId())) {
            return cb.type() instanceof Type.Module mod
                    && mod.module() != null
                    && mod.module().isInitHermetic();
        }
        boolean[] ok = {true};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (ok[0] && !isExprEvalInvariant(child, ownerTid)) {
                        ok[0] = false;
                    }
                });
        return ok[0];
    }

    /**
     * Whether {@code expr}, evaluated once per evaluation, yields the same value in every
     * evaluation: each call or allocation in it (outside nested callables and type declarations,
     * which run later and are checked as candidates) must be hermetic and deterministic and yield a
     * value with value identity, and each Java field read must be a deeply immutable {@code static
     * final} field. Arrays and collections are fresh mutable objects, so never qualify.
     */
    private boolean isOnceValueInvariant(TypedExpr expr) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.OverloadLiteral
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return true;
        }
        if (expr instanceof TypedExpr.ArrayNew || expr instanceof TypedExpr.CollectionNew) {
            return false;
        }
        if (expr instanceof TypedExpr.JavaFieldRead jf
                && (!jf.isStatic()
                        || !isFinalJavaField(jf)
                        || !tree.lowering().isExprDeeplyImmutable(jf.nodeId()))) {
            return false;
        }
        boolean moduleImport =
                expr instanceof TypedExpr.CallBabble cb
                        && tree.typingFacts().isModuleImportCall(cb.nodeId());
        if (!moduleImport
                && (expr instanceof TypedExpr.CallBabble
                        || expr instanceof TypedExpr.CallMethod
                        || expr instanceof TypedExpr.CallJava
                        || expr instanceof TypedExpr.CallCollection
                        || expr instanceof TypedExpr.CallSuper
                        || expr instanceof TypedExpr.InvokeValue
                        || expr instanceof TypedExpr.NewBabble)) {
            EffectSet eff = tree.lowering().callEffects(expr.nodeId());
            if (!eff.isHermetic()
                    || !eff.isDeterministic()
                    || !tree.lowering().isExprValueIdentity(expr.nodeId())) {
                return false;
            }
        }
        boolean[] ok = {true};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (ok[0] && !isOnceValueInvariant(child)) {
                        ok[0] = false;
                    }
                });
        return ok[0];
    }

    private static boolean isFinalJavaField(TypedExpr.JavaFieldRead jf) {
        if (jf.ownerClass() == null) {
            return false;
        }
        try {
            return java.lang.reflect.Modifier.isFinal(
                    jf.ownerClass().getField(jf.fieldName()).getModifiers());
        } catch (NoSuchFieldException | SecurityException e) {
            return false;
        }
    }

    private boolean isTypeDescriptorInvariant(TypeDescriptor desc) {
        if (desc == null) {
            return false;
        }
        Integer localId = localTypeNodeToId.get(desc.id);
        if (localId != null) {
            return candidateTypes.contains(localId);
        }
        return desc.singletonBabbleClass || (desc.isInterface() && desc.staticTopLevel);
    }
}
