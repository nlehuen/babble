package org.babblelang.analysis.lowering;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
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
 * once per evaluation (a top-level {@code def} initializer, a static field or static statement, or
 * a projected export of a static hermetic module import) must be the same in every evaluation and
 * already initialized before the hoisted type declaration executes. Bare {@code Module} values,
 * fresh mutable allocations ({@code java.util.ArrayList()}, arrays, {@code object} literals), and
 * {@code ScriptContext}-dependent exports (such as {@code std/sys.args}) do not qualify.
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
    private final Map<BindingId, Integer> topDefOrder = new LinkedHashMap<>();
    private final Map<Integer, Integer> typeDeclOrder = new LinkedHashMap<>();
    private final Map<BindingId, ModuleDescriptor> topModuleImports = new LinkedHashMap<>();
    private final Set<BindingId> candidateTopDefs = new LinkedHashSet<>();
    private final Map<Integer, Integer> callableMaxOrder = new LinkedHashMap<>();
    private final Map<BindingId, Integer> topDefMaxOrder = new LinkedHashMap<>();
    private final Map<Integer, Integer> typeMaxOrder = new LinkedHashMap<>();
    private int nextTopOrder;

    private SingletonClassAnalyzer(TypedProgramTree tree) {
        this.tree = tree;
    }

    static void publish(TypedProgramTree tree) {
        new SingletonClassAnalyzer(tree).run();
    }

    private void run() {
        Set<BindingId> duplicateTopDefs = new LinkedHashSet<>();
        collectTopLevelStatements(tree.topLevelStatements(), duplicateTopDefs);
        for (BindingId dup : duplicateTopDefs) {
            topDefInits.remove(dup);
            topDefOrder.remove(dup);
        }
        for (Map.Entry<BindingId, TypedExpr> e : topDefInits.entrySet()) {
            ModuleDescriptor imported = directHermeticStaticImport(e.getValue());
            if (imported != null) {
                topModuleImports.put(e.getKey(), imported);
            }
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
            } else if (decl.isStaticTopLevel()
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

        boolean outerChanged = true;
        while (outerChanged) {
            outerChanged = false;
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
                    if (init == null
                            || !isExprEvalInvariant(init, -1)
                            || !isOnceValueInvariant(init)) {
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
            if (pruneForwardReferencedTypes()) {
                outerChanged = true;
            }
        }

        for (TypedTypeDecl decl : tree.types()) {
            TypeDescriptor desc = decl.typeDescriptor();
            if (decl.isEnum()) {
                desc.singletonBabbleClass = true;
                desc.enumPerEval = !candidateTypes.contains(decl.id());
                desc.enumPerEvalValues =
                        desc.enumPerEval && desc.hasEnumValue() && !areEnumInitsInvariant(decl);
            } else if (!decl.isInterface()) {
                desc.singletonBabbleClass = candidateTypes.contains(decl.id());
            }
        }

        ModuleDescriptor selfMod = tree.moduleInterface();
        if (selfMod != null) {
            if (selfMod.isInitHermetic() && !selfMod.transitivelyHasDynamicImport()) {
                Set<String> exportedNames = selfMod.exports();
                Set<String> invariantExports = new LinkedHashSet<>();
                for (BindingId bid : candidateTopDefs) {
                    if (exportedNames.contains(bid.name())) {
                        invariantExports.add(bid.name());
                    }
                }
                selfMod.setEvalInvariantExports(invariantExports);
            } else {
                selfMod.setEvalInvariantExports(Set.of());
            }
        }
    }

    private boolean pruneForwardReferencedTypes() {
        if (candidateTypes.isEmpty()) {
            return false;
        }
        callableMaxOrder.clear();
        topDefMaxOrder.clear();
        typeMaxOrder.clear();
        for (int cid : candidateCallables) {
            callableMaxOrder.put(cid, -1);
        }
        for (BindingId bid : candidateTopDefs) {
            topDefMaxOrder.put(bid, topDefOrder.getOrDefault(bid, Integer.MAX_VALUE));
        }
        for (BindingId bid : topModuleImports.keySet()) {
            topDefMaxOrder.put(bid, topDefOrder.getOrDefault(bid, Integer.MAX_VALUE));
        }
        for (int tid : candidateTypes) {
            typeMaxOrder.put(tid, typeDeclOrder.getOrDefault(tid, Integer.MAX_VALUE));
        }

        boolean ordChanged = true;
        while (ordChanged) {
            ordChanged = false;
            for (int cid : candidateCallables) {
                int next = computeCallableMaxOrder(tree.callable(cid));
                int prev = callableMaxOrder.getOrDefault(cid, -1);
                if (next > prev) {
                    callableMaxOrder.put(cid, next);
                    ordChanged = true;
                }
            }
            for (BindingId bid : candidateTopDefs) {
                int base = topDefOrder.getOrDefault(bid, Integer.MAX_VALUE);
                int next = Math.max(base, exprMaxOrder(topDefInits.get(bid), -1));
                int prev = topDefMaxOrder.getOrDefault(bid, base);
                if (next > prev) {
                    topDefMaxOrder.put(bid, next);
                    ordChanged = true;
                }
            }
            for (int tid : candidateTypes) {
                TypedTypeDecl decl = tree.typeDecl(tid);
                int base = typeDeclOrder.getOrDefault(tid, Integer.MAX_VALUE);
                int next =
                        Math.max(
                                base,
                                Math.max(
                                        typeMembersMaxOrder(decl),
                                        typeStaticInitImmediateMaxOrder(decl)));
                int prev = typeMaxOrder.getOrDefault(tid, base);
                if (next > prev) {
                    typeMaxOrder.put(tid, next);
                    ordChanged = true;
                }
            }
        }

        boolean pruned = false;
        var typeIt = candidateTypes.iterator();
        while (typeIt.hasNext()) {
            int tid = typeIt.next();
            TypedTypeDecl decl = tree.typeDecl(tid);
            Integer myOrder = typeDeclOrder.get(tid);
            if (myOrder == null
                    || typeMembersMaxOrder(decl) > myOrder
                    || typeStaticInitImmediateMaxOrder(decl) >= myOrder) {
                typeIt.remove();
                pruned = true;
            }
        }
        return pruned;
    }

    private int computeCallableMaxOrder(TypedCallable c) {
        int max = -1;
        for (BindingId cap : c.capturedBindings()) {
            BindingInfo bi = tree.bindingInfo(cap);
            if (bi != null && bi.ownerCallableId() > 0) {
                max = Math.max(max, callableMaxOrder.getOrDefault(bi.ownerCallableId(), -1));
            }
        }
        int ownerTid = c.ownerTypeDeclId();
        for (TypedParam p : c.params()) {
            if (p.defaultValue() != null) {
                max = Math.max(max, exprMaxOrder(p.defaultValue(), ownerTid));
            }
        }
        if (c.body() != null) {
            max = Math.max(max, exprMaxOrder(c.body(), ownerTid));
        }
        return max;
    }

    private int typeMembersMaxOrder(TypedTypeDecl decl) {
        int max = -1;
        for (Object parent : decl.parents()) {
            if (parent instanceof TypeDescriptor p) {
                Integer localId = localTypeNodeToId.get(p.id);
                if (localId != null) {
                    max = Math.max(max, typeMaxOrder.getOrDefault(localId, Integer.MAX_VALUE));
                }
            }
        }
        for (TypedTypeRef ref : decl.parentTypeRefs()) {
            if (ref.rootBinding() != null) {
                max =
                        Math.max(
                                max,
                                topDefMaxOrder.getOrDefault(ref.rootBinding(), Integer.MAX_VALUE));
            }
        }
        for (TypedCallable init : decl.inits()) {
            max = Math.max(max, callableMaxOrder.getOrDefault(init.id(), Integer.MAX_VALUE));
        }
        for (TypedCallable m : decl.methods()) {
            max = Math.max(max, callableMaxOrder.getOrDefault(m.id(), Integer.MAX_VALUE));
        }
        for (TypedCallable sm : decl.staticMethods()) {
            max = Math.max(max, callableMaxOrder.getOrDefault(sm.id(), Integer.MAX_VALUE));
        }
        for (TypedFieldDecl f : decl.fields()) {
            if (f.initializer() != null) {
                max = Math.max(max, exprMaxOrder(f.initializer(), decl.id()));
            }
        }
        for (TypedTypeDecl.TypedEnumConstant ec : decl.enumConstants()) {
            if (ec.initExpr() != null) {
                max = Math.max(max, exprMaxOrder(ec.initExpr(), decl.id()));
            }
        }
        for (TypedExpr s : decl.bodyStatements()) {
            max = Math.max(max, exprMaxOrder(s, decl.id()));
        }
        return max;
    }

    private int typeStaticInitImmediateMaxOrder(TypedTypeDecl decl) {
        int max = -1;
        for (TypedFieldDecl sf : decl.staticFields()) {
            if (sf.initializer() != null) {
                max = Math.max(max, staticInitExprMaxOrder(sf.initializer(), decl));
            }
        }
        for (TypedExpr s : decl.staticStatements()) {
            max = Math.max(max, staticInitExprMaxOrder(s, decl));
        }
        return max;
    }

    private int staticInitExprMaxOrder(TypedExpr expr, TypedTypeDecl decl) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.OverloadLiteral
                || expr instanceof TypedExpr.TypeDeclExpr
                || expr instanceof TypedExpr.ThisRef) {
            return -1;
        }
        if (expr instanceof TypedExpr.FieldRead fr && !fr.safeNull()) {
            TypedExpr recv = unwrapParen(fr.receiver());
            if (recv instanceof TypedExpr.VarRef vr
                    && vr.binding() != null
                    && topModuleImports.containsKey(vr.binding())) {
                return topDefMaxOrder.getOrDefault(vr.binding(), Integer.MAX_VALUE);
            }
        }
        if (expr instanceof TypedExpr.VarRef vr) {
            return varRefMaxOrder(vr, decl.id());
        }
        int[] max = {-1};
        if (expr instanceof TypedExpr.NewBabble nb) {
            if (unwrapParen(nb.classExpr()) instanceof TypedExpr.ThisRef) {
                for (TypedCallable init : decl.inits()) {
                    max[0] =
                            Math.max(
                                    max[0],
                                    callableMaxOrder.getOrDefault(init.id(), Integer.MAX_VALUE));
                }
            } else {
                max[0] = Math.max(max[0], staticInitExprMaxOrder(nb.classExpr(), decl));
            }
            for (TypedExpr.CallArg arg : nb.args()) {
                max[0] = Math.max(max[0], staticInitExprMaxOrder(arg.expr(), decl));
            }
            return max[0];
        }
        if (expr instanceof TypedExpr.CallBabble cb) {
            if (cb.targetCallableId() > 0) {
                max[0] =
                        Math.max(
                                max[0],
                                callableMaxOrder.getOrDefault(
                                        cb.targetCallableId(), Integer.MAX_VALUE));
            }
        } else if (expr instanceof TypedExpr.CallMethod cm) {
            if (cm.targetCallableId() > 0) {
                max[0] =
                        Math.max(
                                max[0],
                                callableMaxOrder.getOrDefault(
                                        cm.targetCallableId(), Integer.MAX_VALUE));
            } else {
                for (TypedCallable m : decl.methods()) {
                    max[0] =
                            Math.max(
                                    max[0],
                                    callableMaxOrder.getOrDefault(m.id(), Integer.MAX_VALUE));
                }
                for (TypedCallable sm : decl.staticMethods()) {
                    max[0] =
                            Math.max(
                                    max[0],
                                    callableMaxOrder.getOrDefault(sm.id(), Integer.MAX_VALUE));
                }
            }
        } else if (expr instanceof TypedExpr.InvokeValue iv) {
            TypedExpr callee = unwrapParen(iv.calleeExpr());
            if (callee instanceof TypedExpr.Lambda lam) {
                max[0] =
                        Math.max(
                                max[0],
                                callableMaxOrder.getOrDefault(lam.callableId(), Integer.MAX_VALUE));
            } else if (!(callee instanceof TypedExpr.FieldRead fr
                            && !fr.safeNull()
                            && resolveHermeticImportedModule(fr.receiver()) != null)
                    && !(callee instanceof TypedExpr.VarRef)) {
                return Integer.MAX_VALUE;
            }
        }
        TypedTreeWalk.forEachChild(
                expr, child -> max[0] = Math.max(max[0], staticInitExprMaxOrder(child, decl)));
        return max[0];
    }

    private int exprMaxOrder(TypedExpr expr, int ownerTid) {
        if (expr == null) {
            return -1;
        }
        if (expr instanceof TypedExpr.FieldRead fr && !fr.safeNull()) {
            TypedExpr recv = unwrapParen(fr.receiver());
            if (recv instanceof TypedExpr.VarRef vr
                    && vr.binding() != null
                    && topModuleImports.containsKey(vr.binding())) {
                return topDefMaxOrder.getOrDefault(vr.binding(), Integer.MAX_VALUE);
            }
        }
        if (expr instanceof TypedExpr.VarRef vr) {
            return varRefMaxOrder(vr, ownerTid);
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            return callableMaxOrder.getOrDefault(lam.callableId(), Integer.MAX_VALUE);
        }
        if (expr instanceof TypedExpr.OverloadLiteral ov) {
            int max = -1;
            for (int altId : ov.altCallableIds()) {
                if (altId > 0) {
                    max = Math.max(max, callableMaxOrder.getOrDefault(altId, Integer.MAX_VALUE));
                }
            }
            return max;
        }
        if (expr instanceof TypedExpr.TypeDeclExpr tde) {
            return typeMaxOrder.getOrDefault(tde.typeDeclId(), Integer.MAX_VALUE);
        }
        int[] max = {-1};
        TypedTreeWalk.forEachChild(
                expr, child -> max[0] = Math.max(max[0], exprMaxOrder(child, ownerTid)));
        return max[0];
    }

    private int varRefMaxOrder(TypedExpr.VarRef vr, int ownerTid) {
        return switch (vr.refKind()) {
            case MODULE_EXPORT, GLOBAL -> {
                if (vr.binding() == null) {
                    yield Integer.MAX_VALUE;
                }
                BindingInfo bi = tree.bindingInfo(vr.binding());
                if (bi != null
                        && (bi.isFrameVar()
                                || (bi.isMemberOrStaticDef()
                                        && bi.ownerTypeDeclId() == ownerTid))) {
                    yield -1;
                }
                yield topDefMaxOrder.getOrDefault(vr.binding(), Integer.MAX_VALUE);
            }
            case CLASS_REF -> {
                if (vr.type() instanceof Type.ClassValue cv) {
                    Integer localId = localTypeNodeToId.get(cv.descriptor().id);
                    if (localId != null) {
                        yield localId == ownerTid
                                ? typeDeclOrder.getOrDefault(localId, Integer.MAX_VALUE)
                                : typeMaxOrder.getOrDefault(localId, Integer.MAX_VALUE);
                    }
                }
                yield -1;
            }
            default -> -1;
        };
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

    private void collectTopLevelStatements(List<TypedExpr> stmts, Set<BindingId> duplicateTopDefs) {
        for (TypedExpr stmt : stmts) {
            if (stmt instanceof TypedExpr.Block blk && !blk.opensScope()) {
                collectTopLevelStatements(blk.statements(), duplicateTopDefs);
                continue;
            }
            int order = nextTopOrder++;
            recordStaticTopTypeDecls(stmt, order);
            if (stmt instanceof TypedExpr.LocalDecl d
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
                        topDefOrder.put(d.binding(), order);
                    }
                }
            }
        }
    }

    private void recordStaticTopTypeDecls(TypedExpr expr, int order) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.OverloadLiteral) {
            return;
        }
        if (expr instanceof TypedExpr.TypeDeclExpr tde) {
            typeDeclOrder.putIfAbsent(tde.typeDeclId(), order);
            return;
        }
        TypedTreeWalk.forEachChild(expr, child -> recordStaticTopTypeDecls(child, order));
    }

    private static TypedExpr unwrapParen(TypedExpr expr) {
        while (expr instanceof TypedExpr.Widen w) {
            expr = w.expr();
        }
        while (expr instanceof TypedExpr.Block b
                && !b.opensScope()
                && !b.isNamespaceScope()
                && b.statements().size() == 1) {
            expr = b.statements().get(0);
            while (expr instanceof TypedExpr.Widen w) {
                expr = w.expr();
            }
        }
        return expr;
    }

    private ModuleDescriptor directHermeticStaticImport(TypedExpr expr) {
        TypedExpr unwrapped = unwrapParen(expr);
        if (unwrapped == null) {
            return null;
        }
        org.babblelang.analysis.typed.ResolvedTarget.Call.ModuleImport modImp =
                TypedExpr.moduleImportOf(unwrapped);
        if (modImp == null || !modImp.nonCyclicStatic()) {
            return null;
        }
        ModuleDescriptor mod = modImp.module();
        return mod != null
                        && mod.isTyped()
                        && mod.isInitHermetic()
                        && !mod.transitivelyHasDynamicImport()
                ? mod
                : null;
    }

    private ModuleDescriptor resolveHermeticImportedModule(TypedExpr expr) {
        TypedExpr unwrapped = unwrapParen(expr);
        ModuleDescriptor direct = directHermeticStaticImport(unwrapped);
        if (direct != null) {
            return direct;
        }
        if (unwrapped instanceof TypedExpr.VarRef vr
                && (vr.refKind() == TypedExpr.VarRefKind.MODULE_EXPORT
                        || vr.refKind() == TypedExpr.VarRefKind.GLOBAL)
                && vr.binding() != null) {
            BindingInfo bi = tree.bindingInfo(vr.binding());
            if (bi != null && bi.inFile() && !bi.isVar() && !bi.isReassigned()) {
                return topModuleImports.get(vr.binding());
            }
        }
        return null;
    }

    private static boolean hasNoMutableStaticField(TypedTypeDecl decl) {
        for (TypedFieldDecl sf : decl.staticFields()) {
            if (sf.isVar()) {
                return false;
            }
        }
        return true;
    }

    private boolean isParentTypeRefInvariant(TypedTypeRef ref) {
        if (ref.rootBinding() == null || candidateTopDefs.contains(ref.rootBinding())) {
            return true;
        }
        if (ref.path().size() >= 2) {
            ModuleDescriptor mod = topModuleImports.get(ref.rootBinding());
            return mod != null && mod.isExportEvalInvariant(ref.path().get(1));
        }
        return false;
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
            if (!isParentTypeRefInvariant(ref)) {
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
        org.babblelang.analysis.typed.ResolvedTarget.Call.ModuleImport modImp =
                TypedExpr.moduleImportOf(expr);
        if (modImp != null && modImp.module() != null) {
            return false;
        }
        if (expr instanceof TypedExpr.FieldRead fr && !fr.safeNull()) {
            ModuleDescriptor importedMod = resolveHermeticImportedModule(fr.receiver());
            if (importedMod != null) {
                return importedMod.isExportEvalInvariant(fr.fieldName());
            }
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
                    if (!AxiomRegistry.current().builtins().containsKey(vr.name())) {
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
     * final} field. Bare module imports, arrays, and collections are fresh per-evaluation objects,
     * so never qualify, whereas selecting an evaluation-invariant export of a static hermetic
     * module import does.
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
        if (expr instanceof TypedExpr.FieldRead fr && !fr.safeNull()) {
            ModuleDescriptor importedMod = resolveHermeticImportedModule(fr.receiver());
            if (importedMod != null) {
                return importedMod.isExportEvalInvariant(fr.fieldName());
            }
        }
        if (expr instanceof TypedExpr.JavaFieldRead jf
                && (!jf.isStatic()
                        || !isFinalJavaField(jf)
                        || !tree.lowering().isExprDeeplyImmutable(jf.nodeId()))) {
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
