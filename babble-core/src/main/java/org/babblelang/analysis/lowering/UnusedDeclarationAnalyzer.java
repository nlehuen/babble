package org.babblelang.analysis.lowering;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypeRef;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;

/**
 * AST-free static declaration-usage analyzer over {@link TypedProgramTree} ({@code BIP066-I4}):
 * {@code W0016} ({@code UnusedVariable}), {@code W0017} ({@code ModifiedButNotUsed}), {@code W0018}
 * ({@code VarCanBeDef} / {@code FieldCanBeFinal}), and {@code W0019} ({@code UnusedMethod}, {@code
 * UnusedNestedClass}, {@code RemoveUnusedImports}).
 */
public final class UnusedDeclarationAnalyzer {
    private static final Set<String> MUTATING_COLLECTION_METHODS =
            Set.of(
                    "add",
                    "addAll",
                    "addFirst",
                    "addLast",
                    "clear",
                    "getOrFill",
                    "offer",
                    "offerFirst",
                    "offerLast",
                    "push",
                    "put",
                    "putAll",
                    "putIfAbsent",
                    "remove",
                    "removeAll",
                    "removeFirst",
                    "removeIf",
                    "removeLast",
                    "replace",
                    "replaceAll",
                    "retainAll",
                    "reverse",
                    "set",
                    "sort");

    private static final Set<String> MUTATING_BUILDER_METHODS =
            Set.of(
                    "append",
                    "appendCodePoint",
                    "delete",
                    "deleteCharAt",
                    "ensureCapacity",
                    "insert",
                    "replace",
                    "reverse",
                    "setCharAt",
                    "setLength",
                    "trimToSize");

    private static final Set<String> MUTATING_ARRAY_METHODS = Set.of("set", "fill", "sort");

    private enum DeclCategory {
        LOCAL_VAR_OR_DEF,
        FOR_VAR,
        CATCH_VAR,
        PATTERN_VAR,
        PARALLEL_BRANCH,
        PARAM_CHECKED,
        PARAM_VAR_ONLY,
        IMPORT_BINDING,
        FUNCTION_BINDING,
        TYPE_DECL_BINDING,
        TYPE_ALIAS_BINDING
    }

    private static final class TrackedBinding {
        final BindingId id;
        final String name;
        final DeclCategory category;
        final boolean isVar;
        final String freshContainerKind;
        final SourceSpan span;
        int reads;
        int writes;
        int inPlaceMutations;
        boolean escapedAsValue;

        TrackedBinding(
                BindingId id,
                String name,
                DeclCategory category,
                boolean isVar,
                String freshContainerKind,
                SourceSpan span) {
            this.id = id;
            this.name = name;
            this.category = category;
            this.isVar = isVar;
            this.freshContainerKind = freshContainerKind;
            this.span = span;
        }
    }

    private record PrivateMemberKey(int typeDeclId, String name, boolean isStatic) {}

    private static final class TrackedPrivateMember {
        final TypedTypeDecl owner;
        final TypedFieldDecl field;
        final boolean isMethod;
        final SourceSpan span;
        int reads;
        int ctorInits;
        int modifications;

        TrackedPrivateMember(TypedTypeDecl owner, TypedFieldDecl field, SourceSpan span) {
            this.owner = owner;
            this.field = field;
            this.isMethod = field.isMethod() || field.isOverload();
            this.span = span;
        }
    }

    private final TypedProgramTree tree;
    private final Set<BindingId> typeReferencedBindings;
    private final Set<BindingId> suppressedBindings;
    private final boolean interactiveSession;
    private final BiFunction<TypeDescriptor, Integer, Type> parentTypeOf;
    private final String sourceName;
    private final Consumer<Diagnostic> emitWarning;
    private final boolean isExportingModule;

    private final Map<BindingId, TrackedBinding> trackedBindings = new LinkedHashMap<>();
    private final Map<Integer, BindingId> callableToDeclBinding = new HashMap<>();
    private final Map<Integer, BindingId> typeDeclIdToBinding = new HashMap<>();
    private final Map<TypeDescriptor, BindingId> descriptorToBinding = new HashMap<>();
    private final Map<TypeDescriptor, Integer> descriptorToTypeDeclId = new HashMap<>();

    private final Map<PrivateMemberKey, TrackedPrivateMember> privateMembers =
            new LinkedHashMap<>();
    private final Map<BindingId, TrackedPrivateMember> bindingToPrivateMember = new HashMap<>();
    private final Map<Integer, TrackedPrivateMember> callableToPrivateMethod = new HashMap<>();
    private final Set<Integer> privateMethodCallableIds = new HashSet<>();
    private final Map<Integer, BindingId> nonEscapingFnOwner = new HashMap<>();

    private final Set<Integer> visitedNodes = new HashSet<>();
    private final Deque<BindingId> activeSelfDeclarations = new ArrayDeque<>();
    private final Deque<TrackedPrivateMember> activePrivateMethods = new ArrayDeque<>();
    private final Deque<TypedCallable> activeCallables = new ArrayDeque<>();
    private int tryWithCatchDepth;
    private BindingId activeSelfUpdateTarget;

    private UnusedDeclarationAnalyzer(
            TypedProgramTree tree,
            Set<BindingId> typeReferencedBindings,
            Set<BindingId> suppressedBindings,
            boolean interactiveSession,
            BiFunction<TypeDescriptor, Integer, Type> parentTypeOf,
            String sourceName,
            Consumer<Diagnostic> emitWarning) {
        this.tree = tree;
        this.typeReferencedBindings =
                typeReferencedBindings != null ? typeReferencedBindings : Set.of();
        this.suppressedBindings = suppressedBindings != null ? suppressedBindings : Set.of();
        this.interactiveSession = interactiveSession;
        this.parentTypeOf = parentTypeOf;
        this.sourceName = sourceName;
        this.emitWarning = emitWarning;
        this.isExportingModule = !tree.exports().isEmpty();
    }

    public static void analyze(
            TypedProgramTree tree,
            Set<BindingId> typeReferencedBindings,
            boolean interactiveSession,
            BiFunction<TypeDescriptor, Integer, Type> parentTypeOf,
            String sourceName,
            Consumer<Diagnostic> emitWarning) {
        analyze(
                tree,
                typeReferencedBindings,
                Set.of(),
                interactiveSession,
                parentTypeOf,
                sourceName,
                emitWarning);
    }

    public static void analyze(
            TypedProgramTree tree,
            Set<BindingId> typeReferencedBindings,
            Set<BindingId> suppressedBindings,
            boolean interactiveSession,
            BiFunction<TypeDescriptor, Integer, Type> parentTypeOf,
            String sourceName,
            Consumer<Diagnostic> emitWarning) {
        if (tree == null) {
            return;
        }
        new UnusedDeclarationAnalyzer(
                        tree,
                        typeReferencedBindings,
                        suppressedBindings,
                        interactiveSession,
                        parentTypeOf,
                        sourceName,
                        emitWarning)
                .run();
    }

    private void run() {
        indexTypeDeclarations();
        discoverStatements(tree.topLevelStatements(), false, true);
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile()) {
                continue;
            }
            discoverTypeBodyStatements(td.bodyStatements());
            discoverTypeBodyStatements(td.staticStatements());
            for (TypedFieldDecl f : td.fields()) {
                discoverExpr(f.initializer(), false, false);
            }
            for (TypedFieldDecl sf : td.staticFields()) {
                discoverExpr(sf.initializer(), false, false);
            }
            for (TypedTypeDecl.TypedEnumConstant ec : td.enumConstants()) {
                discoverExpr(ec.initExpr(), false, false);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            registerCallableParameters(c);
            for (TypedParam p : c.params()) {
                discoverExpr(p.defaultValue(), false, false);
            }
            if (c.body() != null) {
                boolean discardBody =
                        c.kind() != TypedCallable.CallableKind.FUNCTION
                                || (c.signature() != null && c.signature().result() == Type.NULL);
                discoverExpr(c.body(), discardBody, false);
            }
        }

        for (BindingId ref : typeReferencedBindings) {
            TrackedBinding tb = trackedBindings.get(ref);
            if (tb != null) {
                tb.reads++;
            }
        }

        visitedNodes.clear();
        walkStatementList(tree.topLevelStatements(), false);
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile()) {
                continue;
            }
            BindingId selfTypeBinding = typeDeclIdToBinding.get(td.id());
            if (selfTypeBinding != null) {
                activeSelfDeclarations.push(selfTypeBinding);
            }
            try {
                for (TypedTypeRef pref : td.parentTypeRefs()) {
                    if (pref != null && pref.rootBinding() != null) {
                        recordBindingRead(pref.rootBinding(), true);
                    }
                }
                if (parentTypeOf != null && td.typeDescriptor() != null) {
                    for (int i = 0; i < td.parents().size(); i++) {
                        recordTypeMentions(parentTypeOf.apply(td.typeDescriptor(), i));
                    }
                }
                walkStatementList(td.bodyStatements(), true);
                walkStatementList(td.staticStatements(), true);
                for (TypedTypeDecl.TypedEnumConstant ec : td.enumConstants()) {
                    walkExpr(ec.initExpr(), false, null);
                }
                for (TypedFieldDecl f : td.fields()) {
                    recordTypeMentions(f.type());
                    if (f.initializer() != null && !f.isMethod() && !f.isOverload()) {
                        walkExpr(f.initializer(), false, null);
                    }
                }
                for (TypedFieldDecl sf : td.staticFields()) {
                    recordTypeMentions(sf.type());
                    if (sf.initializer() != null && !sf.isMethod() && !sf.isOverload()) {
                        walkExpr(sf.initializer(), false, null);
                    }
                }
            } finally {
                if (selfTypeBinding != null) {
                    activeSelfDeclarations.pop();
                }
            }
        }

        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            BindingId selfFnBinding = callableToDeclBinding.get(c.id());
            BindingId selfOwnerType =
                    c.ownerTypeDeclId() > 0 ? typeDeclIdToBinding.get(c.ownerTypeDeclId()) : null;
            TrackedPrivateMember selfPrivMethod = callableToPrivateMethod.get(c.id());
            if (selfOwnerType != null) {
                activeSelfDeclarations.push(selfOwnerType);
            }
            if (selfFnBinding != null) {
                activeSelfDeclarations.push(selfFnBinding);
            }
            if (selfPrivMethod != null) {
                activePrivateMethods.push(selfPrivMethod);
            }
            activeCallables.push(c);
            try {
                if (c.signature() != null) {
                    recordTypeMentions(c.signature());
                }
                for (TypedParam p : c.params()) {
                    recordTypeMentions(p.type());
                    recordTypeMentions(p.declaredType());
                    walkExpr(p.defaultValue(), false, null);
                }
                if (c.body() != null) {
                    boolean discardBody =
                            c.kind() != TypedCallable.CallableKind.FUNCTION
                                    || (c.signature() != null
                                            && c.signature().result() == Type.NULL);
                    walkExpr(c.body(), discardBody, null);
                }
            } finally {
                activeCallables.pop();
                if (selfPrivMethod != null) {
                    activePrivateMethods.pop();
                }
                if (selfFnBinding != null) {
                    activeSelfDeclarations.pop();
                }
                if (selfOwnerType != null) {
                    activeSelfDeclarations.pop();
                }
            }
        }

        emitBindingWarnings();
        emitPrivateMemberWarnings();
    }

    // ---------------------------------------------------------------- phase 1: indexing

    private void indexTypeDeclarations() {
        for (TypedTypeDecl td : tree.types()) {
            if (td.typeDescriptor() != null) {
                descriptorToTypeDeclId.put(td.typeDescriptor(), td.id());
            }
            if (!td.inFile() || td.isInterface()) {
                continue;
            }
            for (TypedFieldDecl f : td.fields()) {
                indexMember(td, f);
            }
            for (TypedFieldDecl sf : td.staticFields()) {
                indexMember(td, sf);
            }
        }
    }

    private void indexMember(TypedTypeDecl td, TypedFieldDecl f) {
        boolean isMethod = f.isMethod() || f.isOverload();
        if (f.isPrivate()) {
            if (f.methodCallableId() > 0) {
                privateMethodCallableIds.add(f.methodCallableId());
            }
            for (int cid : f.overloadCallableIds()) {
                if (cid > 0) {
                    privateMethodCallableIds.add(cid);
                }
            }
        }
        if (!f.isPrivate() || isOptedOut(f.name()) || f.type() == Type.ERROR) {
            return;
        }
        TrackedPrivateMember tracked = new TrackedPrivateMember(td, f, resolveSpan(f.span()));
        privateMembers.put(new PrivateMemberKey(td.id(), f.name(), f.isStatic()), tracked);
        if (f.binding() != null) {
            bindingToPrivateMember.put(f.binding(), tracked);
        }
        if (isMethod) {
            if (f.methodCallableId() > 0) {
                callableToPrivateMethod.put(f.methodCallableId(), tracked);
            }
            for (int cid : f.overloadCallableIds()) {
                if (cid > 0) {
                    callableToPrivateMethod.put(cid, tracked);
                }
            }
        }
    }

    private void discoverTypeBodyStatements(List<TypedExpr> stmts) {
        if (stmts == null) {
            return;
        }
        for (TypedExpr stmt : stmts) {
            if (stmt == null) {
                continue;
            }
            if (stmt instanceof TypedExpr.LocalDecl ld) {
                visitedNodes.add(ld.nodeId());
                discoverExpr(ld.init(), false, false);
            } else {
                discoverExpr(stmt, true, false);
            }
        }
    }

    private void discoverStatements(
            List<TypedExpr> stmts, boolean discardLast, boolean topLevelFileList) {
        if (stmts == null) {
            return;
        }
        for (int i = 0; i < stmts.size(); i++) {
            boolean discard = (i < stmts.size() - 1) || discardLast;
            discoverExpr(stmts.get(i), discard, topLevelFileList);
        }
    }

    private void discoverExpr(TypedExpr expr, boolean discarded, boolean topLevelFileList) {
        if (expr == null || !visitedNodes.add(expr.nodeId())) {
            return;
        }
        switch (expr) {
            case TypedExpr.LocalDecl ld -> {
                registerLocalDecl(ld, discarded, topLevelFileList);
                discoverExpr(ld.init(), false, false);
                return;
            }
            case TypedExpr.Block blk -> {
                discoverStatements(
                        blk.statements(), discarded, topLevelFileList && !blk.opensScope());
                return;
            }
            case TypedExpr.Literally lit -> {
                discoverExpr(lit.body(), discarded, false);
                return;
            }
            case TypedExpr.Forever f -> {
                discoverExpr(f.body(), discarded, false);
                return;
            }
            case TypedExpr.If ie -> {
                discoverExpr(ie.condition(), false, false);
                discoverExpr(ie.thenBranch(), discarded, false);
                discoverExpr(ie.elseBranch(), discarded, false);
                return;
            }
            case TypedExpr.NullCoalesce nc -> {
                discoverExpr(nc.left(), false, false);
                discoverExpr(nc.right(), discarded, false);
                return;
            }
            case TypedExpr.Match me -> {
                discoverExpr(me.scrutinee(), false, false);
                for (TypedExpr.TypedMatchArm arm : me.arms()) {
                    discoverPatternBindings(arm.pattern());
                    discoverExpr(arm.guard(), false, false);
                    discoverExpr(arm.body(), discarded, false);
                }
                if (me.elseArm() != null) {
                    if (me.elseArm().binding() != null) {
                        registerSimpleBinding(
                                me.elseArm().binding(),
                                me.elseArm().binding().name(),
                                DeclCategory.PATTERN_VAR,
                                me.elseArm().span());
                    }
                    discoverExpr(me.elseArm().body(), discarded, false);
                }
                return;
            }
            case TypedExpr.While we -> {
                discoverExpr(we.condition(), false, false);
                discoverExpr(we.body(), true, false);
                return;
            }
            case TypedExpr.For fe -> {
                discoverExpr(fe.iterable(), false, false);
                registerSimpleBinding(fe.binding(), fe.varName(), DeclCategory.FOR_VAR, fe.span());
                discoverExpr(fe.body(), true, false);
                return;
            }
            case TypedExpr.Try te -> {
                discoverExpr(te.tryBody(), discarded, false);
                for (TypedExpr.TypedCatch c : te.catches()) {
                    if (c.binding() != null && c.varName() != null) {
                        registerSimpleBinding(
                                c.binding(), c.varName(), DeclCategory.CATCH_VAR, c.span());
                    }
                    discoverExpr(c.body(), discarded, false);
                }
                discoverExpr(te.finallyBody(), true, false);
                return;
            }
            case TypedExpr.Parallel pe -> {
                for (TypedExpr.ParallelBranch b : pe.branches()) {
                    if (b.target() != null && b.name() != null) {
                        registerSimpleBinding(
                                b.target(), b.name(), DeclCategory.PARALLEL_BRANCH, b.span());
                    }
                    discoverExpr(b.value(), b.target() == null, false);
                }
                discoverExpr(pe.joinBlock(), discarded, false);
                return;
            }
            case TypedExpr.Widen w -> {
                discoverExpr(w.expr(), discarded, topLevelFileList);
                return;
            }
            default -> {}
        }
        TypedTreeWalk.forEachChild(expr, child -> discoverExpr(child, false, false));
    }

    private void discoverPatternBindings(TypedPattern pat) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.Bind b -> {
                if (b.binding() != null) {
                    registerSimpleBinding(
                            b.binding(), b.name(), DeclCategory.PATTERN_VAR, b.span());
                }
                discoverPatternBindings(b.nested());
            }
            case TypedPattern.TypeTest tt -> discoverPatternBindings(tt.nested());
            case TypedPattern.RecordDestructure rd -> {
                if (rd.wholeBinding() != null) {
                    registerSimpleBinding(
                            rd.wholeBinding(),
                            rd.wholeBinding().name(),
                            DeclCategory.PATTERN_VAR,
                            rd.span());
                }
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    discoverPatternBindings(f.pattern());
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                if (sd.wholeBinding() != null) {
                    registerSimpleBinding(
                            sd.wholeBinding(),
                            sd.wholeBinding().name(),
                            DeclCategory.PATTERN_VAR,
                            sd.span());
                }
                for (TypedPattern sub : sd.prefix()) {
                    discoverPatternBindings(sub);
                }
                if (sd.restBinding() != null) {
                    registerSimpleBinding(
                            sd.restBinding(),
                            sd.restBinding().name(),
                            DeclCategory.PATTERN_VAR,
                            sd.span());
                }
            }
            case TypedPattern.Or orPat -> {
                for (TypedPattern alt : orPat.alternatives()) {
                    discoverPatternBindings(alt);
                }
            }
            default -> TypedTreeWalk.forEachPatternExpr(pat, e -> discoverExpr(e, false, false));
        }
    }

    private void registerSimpleBinding(
            BindingId id, String name, DeclCategory category, SourceSpan fallbackSpan) {
        if (id == null || isOptedOut(name) || trackedBindings.containsKey(id)) {
            return;
        }
        BindingInfo info = tree.bindingInfo(id);
        if (info != null && (!info.inFile() || info.type() == Type.ERROR)) {
            return;
        }
        SourceSpan sp = info != null && info.span().hasLocation() ? info.span() : fallbackSpan;
        trackedBindings.put(
                id, new TrackedBinding(id, name, category, false, null, resolveSpan(sp)));
    }

    private void registerLocalDecl(
            TypedExpr.LocalDecl ld, boolean discarded, boolean topLevelFileList) {
        if (ld.binding() == null
                || ld.isExport()
                || isOptedOut(ld.name())
                || ld.type() == Type.ERROR
                || ld.defKind() == LoweringTargets.DefKind.MEMBER
                || ld.defKind() == LoweringTargets.DefKind.STATIC) {
            return;
        }
        BindingInfo info = tree.bindingInfo(ld.binding());
        if (info != null && (!info.inFile() || info.isClassOrInterfaceBodyScope())) {
            return;
        }
        boolean isFileScope = topLevelFileList || (info != null && info.isFileScope());
        TypedExpr unwrappedInit = unwrapBlocksAndWidens(ld.init());
        DeclCategory category;
        if (!ld.isVar() && isImportInit(unwrappedInit, ld.type())) {
            category = DeclCategory.IMPORT_BINDING;
        } else if (!ld.isVar() && unwrappedInit instanceof TypedExpr.Lambda lam) {
            category = DeclCategory.FUNCTION_BINDING;
            callableToDeclBinding.put(lam.callableId(), ld.binding());
            if (!isFileScope || isExportingModule) {
                nonEscapingFnOwner.put(lam.callableId(), ld.binding());
            }
        } else if (!ld.isVar() && unwrappedInit instanceof TypedExpr.OverloadLiteral ol) {
            category = DeclCategory.FUNCTION_BINDING;
            for (int altCid : ol.altCallableIds()) {
                callableToDeclBinding.put(altCid, ld.binding());
            }
        } else if (!ld.isVar() && unwrappedInit instanceof TypedExpr.TypeDeclExpr tde) {
            category = DeclCategory.TYPE_DECL_BINDING;
            typeDeclIdToBinding.put(tde.typeDeclId(), ld.binding());
            TypedTypeDecl td = tree.typeDecl(tde.typeDeclId());
            if (td != null && td.typeDescriptor() != null) {
                descriptorToBinding.put(td.typeDescriptor(), ld.binding());
            }
        } else if (!ld.isVar()
                && unwrappedInit instanceof TypedExpr.NoOp noOp
                && noOp.kind() == TypedExpr.NoOpKind.TYPE_ALIAS) {
            category = DeclCategory.TYPE_ALIAS_BINDING;
        } else {
            category = DeclCategory.LOCAL_VAR_OR_DEF;
        }

        if (isFileScope && (interactiveSession || !isExportingModule)) {
            return;
        }

        String freshContainer =
                !isFileScope && category == DeclCategory.LOCAL_VAR_OR_DEF
                        ? classifyFreshContainer(unwrappedInit)
                        : null;
        TrackedBinding tb =
                new TrackedBinding(
                        ld.binding(),
                        ld.name(),
                        category,
                        ld.isVar(),
                        freshContainer,
                        resolveSpan(ld.span()));
        if (!discarded) {
            tb.reads++;
            tb.escapedAsValue = true;
        }
        trackedBindings.put(ld.binding(), tb);
    }

    private void registerCallableParameters(TypedCallable c) {
        if (c.declaredEffects().axiom() || c.isInterfaceMember()) {
            return;
        }
        boolean checkUnused =
                c.isConstructor()
                        || privateMethodCallableIds.contains(c.id())
                        || nonEscapingFnOwner.containsKey(c.id());
        for (TypedParam p : c.params()) {
            if (p.binding() == null
                    || suppressedBindings.contains(p.binding())
                    || p.isFieldParam()
                    || isOptedOut(p.name())
                    || p.type() == Type.ERROR
                    || (!checkUnused && !p.isVar())) {
                continue;
            }
            DeclCategory cat =
                    checkUnused ? DeclCategory.PARAM_CHECKED : DeclCategory.PARAM_VAR_ONLY;
            trackedBindings.putIfAbsent(
                    p.binding(),
                    new TrackedBinding(
                            p.binding(), p.name(), cat, p.isVar(), null, resolveSpan(p.span())));
        }
    }

    private boolean isImportInit(TypedExpr init, Type declType) {
        if (init == null) {
            return false;
        }
        org.babblelang.analysis.typed.ResolvedTarget.Call.ModuleImport modImp =
                TypedExpr.moduleImportOf(init);
        if (modImp != null && modImp.module() != null) {
            return true;
        }
        if (init instanceof TypedExpr.InvokeValue iv
                && iv.calleeExpr() instanceof TypedExpr.VarRef vr
                && vr.binding() == null
                && "import".equals(vr.name())) {
            return true;
        }
        if (init instanceof TypedExpr.FieldRead fr && fr.receiver() != null) {
            return isImportInit(unwrapBlocksAndWidens(fr.receiver()), null);
        }
        if (init instanceof TypedExpr.JavaFieldRead jfr && jfr.receiver() != null) {
            return isImportInit(unwrapBlocksAndWidens(jfr.receiver()), null);
        }
        return declType instanceof Type.Module || declType instanceof Type.JavaPackage;
    }

    private static String classifyFreshContainer(TypedExpr init) {
        if (init == null) {
            return null;
        }
        if (init instanceof TypedExpr.CollectionNew cn && cn.spec() != null) {
            return cn.spec().kind();
        }
        if (init instanceof TypedExpr.ArrayNew) {
            return "array";
        }
        if (init instanceof TypedExpr.CallJava cj
                && cj.member() != null
                && cj.member().isConstructor()
                && cj.member().owner() != null) {
            Class<?> owner = cj.member().owner();
            if (owner == StringBuilder.class
                    || owner == StringBuffer.class
                    || owner == java.util.ArrayList.class
                    || owner == java.util.LinkedList.class
                    || owner == java.util.HashSet.class
                    || owner == java.util.LinkedHashSet.class
                    || owner == java.util.TreeSet.class
                    || owner == java.util.HashMap.class
                    || owner == java.util.LinkedHashMap.class
                    || owner == java.util.TreeMap.class
                    || owner == java.util.ArrayDeque.class) {
                return owner.getSimpleName();
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- phase 2: usage walk

    private void walkStatementList(List<TypedExpr> stmts, boolean discardLast) {
        if (stmts == null) {
            return;
        }
        for (int i = 0; i < stmts.size(); i++) {
            boolean discard = (i < stmts.size() - 1) || discardLast;
            walkExpr(stmts.get(i), discard, null);
        }
    }

    private void walkExpr(TypedExpr expr, boolean discarded, BindingId directCalleeAllowed) {
        if (expr == null || !visitedNodes.add(expr.nodeId())) {
            return;
        }
        recordTypeMentions(expr.type());
        switch (expr) {
            case TypedExpr.VarRef vr -> {
                if (vr.binding() != null && !Objects.equals(activeSelfUpdateTarget, vr.binding())) {
                    recordBindingRead(
                            vr.binding(), !Objects.equals(directCalleeAllowed, vr.binding()));
                }
                return;
            }
            case TypedExpr.LocalDecl ld -> {
                recordTypeMentions(ld.declaredType());
                if (ld.init() != null) {
                    TrackedBinding tb =
                            ld.binding() != null ? trackedBindings.get(ld.binding()) : null;
                    boolean pushSelf = tb != null && isSelfReferentialDecl(tb);
                    if (pushSelf) {
                        activeSelfDeclarations.push(ld.binding());
                    }
                    try {
                        walkExpr(ld.init(), false, null);
                    } finally {
                        if (pushSelf) {
                            activeSelfDeclarations.pop();
                        }
                    }
                }
                return;
            }
            case TypedExpr.Assign as -> {
                recordOperatorTargets(as.compoundMethod());
                boolean pureSelf =
                        discarded
                                && as.compoundOp() == null
                                && as.binding() != null
                                && isPureOperatorTree(as.rhs());
                BindingId prev = activeSelfUpdateTarget;
                if (pureSelf) {
                    activeSelfUpdateTarget = as.binding();
                }
                try {
                    walkExpr(as.rhs(), false, null);
                } finally {
                    activeSelfUpdateTarget = prev;
                }
                if (as.binding() != null) {
                    recordBindingWrite(as.binding(), !discarded || as.compoundMethod() != null);
                }
                return;
            }
            case TypedExpr.FieldWrite fw -> {
                recordOperatorTargets(fw.compoundMethod());
                walkExpr(fw.receiver(), false, null);
                walkExpr(fw.rhs(), false, null);
                recordPrivateFieldWrite(fw, !discarded || fw.compoundMethod() != null);
                return;
            }
            case TypedExpr.IndexWrite iw -> {
                recordOperatorTargets(iw.compoundMethod());
                walkExpr(iw.receiver(), false, null);
                for (TypedExpr idx : iw.indices()) {
                    walkExpr(idx, false, null);
                }
                walkExpr(iw.rhs(), false, null);
                return;
            }
            case TypedExpr.FieldRead fr -> {
                walkExpr(fr.receiver(), false, null);
                recordPrivateFieldRead(fr.ownerType(), fr.fieldName(), fr.isStatic());
                return;
            }
            case TypedExpr.BabbleEnumConstRef ecr -> {
                walkExpr(ecr.receiver(), false, null);
                if (ecr.enumDescriptor() != null) {
                    recordDescriptorUsed(ecr.enumDescriptor());
                }
                return;
            }
            case TypedExpr.BoundMethod bm -> {
                walkExpr(bm.receiver(), false, null);
                recordPrivateMethodUsed(
                        bm.ownerType(), bm.methodName(), bm.isStatic(), bm.targetCallableId());
                return;
            }
            case TypedExpr.CallBabble cb -> {
                BindingId directFn = callableToDeclBinding.get(cb.targetCallableId());
                if (directFn != null) {
                    recordBindingRead(directFn, false);
                }
                TrackedPrivateMember privMethod =
                        callableToPrivateMethod.get(cb.targetCallableId());
                if (privMethod != null && !activePrivateMethods.contains(privMethod)) {
                    privMethod.reads++;
                }
                walkExpr(cb.calleeExpr(), false, directFn);
                recordTypeList(cb.typeArgs());
                walkArgs(cb.args());
                return;
            }
            case TypedExpr.CallMethod cm -> {
                walkExpr(cm.receiver(), false, null);
                recordPrivateMethodUsed(
                        cm.ownerType(), cm.methodName(), cm.isStatic(), cm.targetCallableId());
                recordTypeList(cm.typeArgs());
                walkArgs(cm.args());
                return;
            }
            case TypedExpr.CallCollection cc -> {
                if (discarded
                        && tryWithCatchDepth == 0
                        && !cc.safeNull()
                        && MUTATING_COLLECTION_METHODS.contains(cc.methodName())
                        && tryRecordFreshContainerMutation(cc.receiver())) {
                    visitedNodes.add(cc.receiver().nodeId());
                } else {
                    walkExpr(cc.receiver(), false, null);
                }
                walkArgs(cc.args());
                return;
            }
            case TypedExpr.CallJava cj -> {
                boolean mutated =
                        discarded
                                && tryWithCatchDepth == 0
                                && cj.hasReceiverSelector()
                                && !cj.safeNull()
                                && cj.member() != null
                                && !cj.member().isStatic()
                                && (MUTATING_BUILDER_METHODS.contains(cj.member().name())
                                        || MUTATING_COLLECTION_METHODS.contains(cj.member().name()))
                                && tryRecordFreshContainerMutation(cj.receiver());
                if (mutated) {
                    visitedNodes.add(cj.receiver().nodeId());
                } else {
                    walkExpr(cj.receiver(), false, null);
                }
                walkArgs(cj.args());
                return;
            }
            case TypedExpr.InvokeValue iv -> {
                if (discarded
                        && tryWithCatchDepth == 0
                        && iv.calleeExpr() instanceof TypedExpr.FieldRead fr
                        && !fr.safeNull()
                        && fr.receiver() != null
                        && Type.withoutNull(fr.receiver().type()) instanceof Type.Array
                        && MUTATING_ARRAY_METHODS.contains(fr.fieldName())
                        && tryRecordFreshContainerMutation(fr.receiver())) {
                    visitedNodes.add(fr.nodeId());
                    visitedNodes.add(fr.receiver().nodeId());
                } else {
                    walkExpr(iv.calleeExpr(), false, null);
                }
                walkArgs(iv.args());
                return;
            }
            case TypedExpr.NewBabble nb -> {
                if (nb.typeDescriptor() != null) {
                    recordDescriptorUsed(nb.typeDescriptor());
                }
                walkExpr(nb.classExpr(), false, null);
                recordTypeList(nb.typeArgs());
                walkArgs(nb.args());
                return;
            }
            case TypedExpr.ArrayNew an -> recordTypeMentions(an.elementType());
            case TypedExpr.CollectionNew cn -> recordTypeList(cn.typeArgs());
            case TypedExpr.TensorOp to -> recordTypeMentions(to.type());
            case TypedExpr.SeqOp so -> {
                if (so.receiver() != null) {
                    boolean mutOnly =
                            discarded
                                    && tryWithCatchDepth == 0
                                    && so.plan() != null
                                    && so.plan().mutatesReceiver()
                                    && tryRecordFreshContainerMutation(so.receiver());
                    if (mutOnly) {
                        visitedNodes.add(so.receiver().nodeId());
                    } else {
                        walkExpr(so.receiver(), false, null);
                    }
                }
                recordTypeMentions(so.type());
                walkArgs(so.args());
                return;
            }
            case TypedExpr.FlagSetOp fs -> {
                recordTypeMentions(fs.flagSetType());
                recordTypeMentions(fs.type());
            }
            case TypedExpr.Block blk -> {
                walkStatementList(blk.statements(), discarded);
                return;
            }
            case TypedExpr.Literally lit -> {
                walkExpr(lit.body(), discarded, null);
                return;
            }
            case TypedExpr.Forever f -> {
                walkExpr(f.body(), discarded, null);
                return;
            }
            case TypedExpr.If ie -> {
                walkExpr(ie.condition(), false, null);
                walkExpr(ie.thenBranch(), discarded, null);
                walkExpr(ie.elseBranch(), discarded, null);
                return;
            }
            case TypedExpr.NullCoalesce nc -> {
                walkExpr(nc.left(), false, null);
                walkExpr(nc.right(), discarded, null);
                return;
            }
            case TypedExpr.Match me -> {
                walkExpr(me.scrutinee(), false, null);
                for (TypedExpr.TypedMatchArm arm : me.arms()) {
                    walkPattern(arm.pattern());
                    walkExpr(arm.guard(), false, null);
                    walkExpr(arm.body(), discarded, null);
                }
                if (me.elseArm() != null) {
                    walkExpr(me.elseArm().body(), discarded, null);
                }
                return;
            }
            case TypedExpr.While we -> {
                walkExpr(we.condition(), false, null);
                walkExpr(we.body(), true, null);
                return;
            }
            case TypedExpr.For fe -> {
                recordTypeMentions(fe.varType());
                walkExpr(fe.iterable(), false, null);
                if (fe.countedRange() != null) {
                    walkExpr(fe.countedRange().start(), false, null);
                    walkExpr(fe.countedRange().end(), false, null);
                    walkExpr(fe.countedRange().step(), false, null);
                }
                walkExpr(fe.body(), true, null);
                return;
            }
            case TypedExpr.Try te -> {
                boolean hasCatches = !te.catches().isEmpty();
                if (hasCatches) {
                    tryWithCatchDepth++;
                }
                try {
                    walkExpr(te.tryBody(), discarded, null);
                } finally {
                    if (hasCatches) {
                        tryWithCatchDepth--;
                    }
                }
                for (TypedExpr.TypedCatch c : te.catches()) {
                    recordTypeMentions(c.targetType());
                    walkExpr(c.body(), discarded, null);
                }
                walkExpr(te.finallyBody(), true, null);
                return;
            }
            case TypedExpr.Parallel pe -> {
                for (TypedExpr.ParallelBranch b : pe.branches()) {
                    recordTypeMentions(b.declaredType());
                    walkExpr(b.value(), b.target() == null, null);
                }
                walkExpr(pe.joinBlock(), discarded, null);
                return;
            }
            case TypedExpr.UnaryOp u -> recordOperatorTargets(u.methodDispatch());
            case TypedExpr.BinaryOp bin -> recordOperatorTargets(bin.methodDispatch());
            case TypedExpr.TypeApplyExpr ta -> {
                recordTypeList(ta.typeArgs());
                walkExpr(ta.target(), false, directCalleeAllowed);
                return;
            }
            case TypedExpr.Widen w -> {
                walkExpr(w.expr(), discarded, directCalleeAllowed);
                return;
            }
            case TypedExpr.TypeTest tt -> recordTypeMentions(tt.targetType());
            case TypedExpr.TypeCast tc -> recordTypeMentions(tc.targetType());
            default -> {}
        }
        TypedTreeWalk.forEachChild(expr, child -> walkExpr(child, false, null));
    }

    private void walkArgs(List<TypedExpr.CallArg> args) {
        for (TypedExpr.CallArg arg : args) {
            walkExpr(arg.expr(), false, null);
        }
    }

    private void walkPattern(TypedPattern pat) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.Bind b -> {
                recordTypeMentions(b.targetType());
                walkPattern(b.nested());
            }
            case TypedPattern.TypeTest tt -> {
                recordTypeMentions(tt.targetType());
                walkPattern(tt.nested());
            }
            case TypedPattern.RecordDestructure rd -> {
                recordTypeMentions(rd.targetType());
                if (rd.typeDescriptor() != null) {
                    recordDescriptorUsed(rd.typeDescriptor());
                }
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    recordTypeMentions(f.fieldType());
                    walkPattern(f.pattern());
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                recordTypeMentions(sd.targetType());
                recordTypeMentions(sd.elementType());
                recordTypeList(sd.elementTypes());
                for (TypedPattern sub : sd.prefix()) {
                    walkPattern(sub);
                }
            }
            case TypedPattern.Or orPat -> {
                for (TypedPattern alt : orPat.alternatives()) {
                    walkPattern(alt);
                }
            }
            case TypedPattern.Relational rel -> {
                recordOperatorTargets(rel.resolvedOp());
                walkExpr(rel.rhs(), false, null);
            }
            default -> TypedTreeWalk.forEachPatternExpr(pat, e -> walkExpr(e, false, null));
        }
    }

    private static boolean isSelfReferentialDecl(TrackedBinding tb) {
        return tb.category == DeclCategory.FUNCTION_BINDING
                || tb.category == DeclCategory.TYPE_DECL_BINDING;
    }

    private static boolean isPureOperatorTree(TypedExpr expr) {
        if (expr == null) {
            return true;
        }
        return switch (expr) {
            case TypedExpr.Literal ignored -> true;
            case TypedExpr.VarRef ignored -> true;
            case TypedExpr.Widen w -> isPureOperatorTree(w.expr());
            case TypedExpr.UnaryOp u ->
                    u.methodDispatch() == null && isPureOperatorTree(u.operand());
            case TypedExpr.BinaryOp bin ->
                    bin.methodDispatch() == null
                            && isPureOperatorTree(bin.left())
                            && isPureOperatorTree(bin.right());
            case TypedExpr.BooleanOp bop ->
                    isPureOperatorTree(bop.left()) && isPureOperatorTree(bop.right());
            default -> false;
        };
    }

    private boolean tryRecordFreshContainerMutation(TypedExpr recv) {
        TypedExpr unwrapped = unwrapBlocksAndWidens(recv);
        if (!(unwrapped instanceof TypedExpr.VarRef vr) || vr.binding() == null) {
            return false;
        }
        TrackedBinding tb = trackedBindings.get(vr.binding());
        if (tb == null || tb.freshContainerKind == null) {
            return false;
        }
        tb.inPlaceMutations++;
        return true;
    }

    private void recordBindingRead(BindingId id, boolean escapesAsValue) {
        TrackedBinding tb = trackedBindings.get(id);
        if (tb != null && !(isSelfReferentialDecl(tb) && activeSelfDeclarations.contains(id))) {
            tb.reads++;
            if (escapesAsValue) {
                tb.escapedAsValue = true;
            }
        }
        TrackedPrivateMember pm = bindingToPrivateMember.get(id);
        if (pm != null && (!pm.isMethod || !activePrivateMethods.contains(pm))) {
            pm.reads++;
        }
    }

    private void recordBindingWrite(BindingId id, boolean valueConsumed) {
        TrackedBinding tb = trackedBindings.get(id);
        if (tb != null) {
            tb.writes++;
            if (valueConsumed) {
                tb.reads++;
            }
        }
        TrackedPrivateMember pm = bindingToPrivateMember.get(id);
        if (pm != null && !pm.isMethod) {
            recordMemberWrite(pm, valueConsumed);
        }
    }

    private void recordPrivateFieldRead(
            TypeDescriptor ownerDesc, String fieldName, boolean isStatic) {
        Integer tid = ownerDesc != null ? descriptorToTypeDeclId.get(ownerDesc) : null;
        if (tid == null) {
            return;
        }
        TrackedPrivateMember pm =
                privateMembers.get(new PrivateMemberKey(tid, fieldName, isStatic));
        if (pm != null && (!pm.isMethod || !activePrivateMethods.contains(pm))) {
            pm.reads++;
        }
    }

    private void recordPrivateFieldWrite(TypedExpr.FieldWrite fw, boolean valueConsumed) {
        if (fw.ownerTypeDeclId() > 0) {
            TrackedPrivateMember pm =
                    privateMembers.get(
                            new PrivateMemberKey(fw.ownerTypeDeclId(), fw.fieldName(), false));
            if (pm != null && !pm.isMethod) {
                recordMemberWrite(pm, valueConsumed);
                return;
            }
        }
        if (fw.receiver() == null || fw.receiver().type() == null) {
            return;
        }
        for (Type member : Type.membersOf(fw.receiver().type())) {
            TypeDescriptor desc =
                    member instanceof InstanceType inst
                            ? inst.descriptor()
                            : (member instanceof Type.ClassValue cv ? cv.descriptor() : null);
            boolean isStatic = member instanceof Type.ClassValue;
            Integer candTid = desc != null ? descriptorToTypeDeclId.get(desc) : null;
            if (candTid != null) {
                TrackedPrivateMember pm =
                        privateMembers.get(new PrivateMemberKey(candTid, fw.fieldName(), isStatic));
                if (pm != null && !pm.isMethod) {
                    recordMemberWrite(pm, valueConsumed);
                }
            }
        }
    }

    private void recordMemberWrite(TrackedPrivateMember pm, boolean valueConsumed) {
        TypedCallable curCallable = activeCallables.peek();
        boolean isCtorInit =
                !pm.field.hasInitializer()
                        && !pm.field.isParamField()
                        && curCallable != null
                        && curCallable.ownerTypeDeclId() == pm.owner.id()
                        && curCallable.isConstructor();
        if (isCtorInit && pm.ctorInits == 0 && pm.modifications == 0) {
            pm.ctorInits++;
        } else {
            pm.modifications++;
        }
        if (valueConsumed) {
            pm.reads++;
        }
    }

    private void recordPrivateMethodUsed(
            TypeDescriptor ownerDesc, String methodName, boolean isStatic, int targetCallableId) {
        if (targetCallableId > 0) {
            TrackedPrivateMember byCid = callableToPrivateMethod.get(targetCallableId);
            if (byCid != null && !activePrivateMethods.contains(byCid)) {
                byCid.reads++;
                return;
            }
        }
        Integer tid = ownerDesc != null ? descriptorToTypeDeclId.get(ownerDesc) : null;
        if (tid != null) {
            TrackedPrivateMember pm =
                    privateMembers.get(new PrivateMemberKey(tid, methodName, isStatic));
            if (pm != null && !activePrivateMethods.contains(pm)) {
                pm.reads++;
            }
        }
    }

    private void recordOperatorTargets(TypedExpr.ResolvedOperator op) {
        if (op == null) {
            return;
        }
        if (op.targetCallableId() > 0) {
            recordCallableIdUsed(op.targetCallableId());
        }
        for (int cid : op.targetCallableIds()) {
            if (cid > 0) {
                recordCallableIdUsed(cid);
            }
        }
    }

    private void recordCallableIdUsed(int cid) {
        BindingId fnBinding = callableToDeclBinding.get(cid);
        if (fnBinding != null) {
            recordBindingRead(fnBinding, false);
        }
        TrackedPrivateMember pm = callableToPrivateMethod.get(cid);
        if (pm != null && !activePrivateMethods.contains(pm)) {
            pm.reads++;
        }
    }

    private void recordTypeList(List<Type> types) {
        for (Type t : types) {
            recordTypeMentions(t);
        }
    }

    private void recordTypeMentions(Type type) {
        if (type == null || descriptorToBinding.isEmpty()) {
            return;
        }
        Type.anyMatch(
                type,
                t -> {
                    if (t instanceof InstanceType inst) {
                        recordDescriptorUsed(inst.descriptor());
                    } else if (t instanceof Type.ClassValue cv) {
                        recordDescriptorUsed(cv.descriptor());
                        recordTypeList(cv.typeArguments());
                    }
                    return false;
                });
    }

    private void recordDescriptorUsed(TypeDescriptor desc) {
        BindingId binding = descriptorToBinding.get(desc);
        if (binding != null) {
            recordBindingRead(binding, false);
        }
    }

    // ---------------------------------------------------------------- phase 3: emit W0016-W0019

    private void emitBindingWarnings() {
        Set<BindingId> escapedFnOwners = new HashSet<>();
        for (TrackedBinding tb : trackedBindings.values()) {
            if (tb.category == DeclCategory.FUNCTION_BINDING && tb.escapedAsValue) {
                escapedFnOwners.add(tb.id);
            }
        }
        for (TrackedBinding tb : trackedBindings.values()) {
            if (!tb.span.hasLocation()) {
                continue;
            }
            switch (tb.category) {
                case IMPORT_BINDING -> {
                    if (tb.reads == 0) {
                        emitWarn(
                                DiagnosticCode.W0019,
                                "Unused import '" + tb.name + "'",
                                tb.span,
                                "imported module or package is never used",
                                "remove the unused import or bind to '_' if imported for side effects");
                    }
                }
                case FUNCTION_BINDING -> {
                    if (tb.reads == 0) {
                        emitWarn(
                                DiagnosticCode.W0019,
                                "Unused function '" + tb.name + "'",
                                tb.span,
                                "function is never called or referenced",
                                "remove the unused function or prefix its name with '_'");
                    }
                }
                case TYPE_DECL_BINDING -> {
                    if (tb.reads == 0) {
                        emitWarn(
                                DiagnosticCode.W0019,
                                "Unused type declaration '" + tb.name + "'",
                                tb.span,
                                "type is never instantiated or referenced",
                                "remove the unused type declaration or prefix its name with '_'");
                    }
                }
                case TYPE_ALIAS_BINDING -> {
                    if (tb.reads == 0) {
                        emitWarn(
                                DiagnosticCode.W0019,
                                "Unused type alias '" + tb.name + "'",
                                tb.span,
                                "type alias is never referenced",
                                "remove the unused type alias or prefix its name with '_'");
                    }
                }
                case FOR_VAR -> {
                    if (tb.reads == 0) {
                        emitWarn(
                                DiagnosticCode.W0016,
                                "Unused loop variable '" + tb.name + "'",
                                tb.span,
                                "loop variable is never read",
                                "replace '" + tb.name + "' with '_' in 'for _ in ...'");
                    }
                }
                case CATCH_VAR -> {
                    if (tb.reads == 0) {
                        emitWarn(
                                DiagnosticCode.W0016,
                                "Unused catch variable '" + tb.name + "'",
                                tb.span,
                                "caught exception binding is never read",
                                "replace 'catch "
                                        + tb.name
                                        + "' with 'catch _' or omit the binding name");
                    }
                }
                case PATTERN_VAR -> {
                    if (tb.reads == 0) {
                        emitWarn(
                                DiagnosticCode.W0016,
                                "Unused pattern binding '" + tb.name + "'",
                                tb.span,
                                "matched binding is never read",
                                "replace 'def "
                                        + tb.name
                                        + "' with '_' if the matched value is not needed");
                    }
                }
                case PARALLEL_BRANCH -> {
                    if (tb.reads == 0) {
                        emitWarn(
                                DiagnosticCode.W0016,
                                "Unused parallel branch binding '" + tb.name + "'",
                                tb.span,
                                "parallel branch result is never read",
                                "omit 'def "
                                        + tb.name
                                        + " = ' if running for effects, or prefix with '_'");
                    }
                }
                case PARAM_CHECKED, PARAM_VAR_ONLY -> emitParamWarning(tb, escapedFnOwners);
                case LOCAL_VAR_OR_DEF -> emitLocalWarning(tb);
            }
        }
    }

    private void emitParamWarning(TrackedBinding tb, Set<BindingId> escapedFnOwners) {
        boolean checkUnused = tb.category == DeclCategory.PARAM_CHECKED;
        if (checkUnused) {
            BindingInfo bi = tree.bindingInfo(tb.id);
            if (bi != null && bi.ownerCallableId() > 0) {
                BindingId fnOwner = nonEscapingFnOwner.get(bi.ownerCallableId());
                if (fnOwner != null && escapedFnOwners.contains(fnOwner)) {
                    checkUnused = false;
                }
                TrackedBinding ownerTb = fnOwner != null ? trackedBindings.get(fnOwner) : null;
                if (ownerTb != null && ownerTb.reads == 0) {
                    checkUnused = false;
                }
            }
        }
        if (tb.reads == 0 && tb.writes > 0) {
            emitWarn(
                    DiagnosticCode.W0017,
                    "Parameter '" + tb.name + "' is modified, but its updated value is never read",
                    tb.span,
                    "updated parameter value is never read",
                    null);
        } else if (checkUnused && tb.reads == 0 && tb.writes == 0) {
            emitWarn(
                    DiagnosticCode.W0016,
                    "Unused parameter '" + tb.name + "'",
                    tb.span,
                    "parameter is never read",
                    "rename to '_' or '_" + tb.name + "' if the parameter slot is required");
        } else if (tb.isVar && tb.reads > 0 && tb.writes == 0) {
            emitWarn(
                    DiagnosticCode.W0018,
                    "Mutable parameter '" + tb.name + "' is never reassigned; remove 'var'",
                    tb.span,
                    "never reassigned",
                    "remove the 'var' modifier on parameter '" + tb.name + "'");
        }
    }

    private void emitLocalWarning(TrackedBinding tb) {
        if (tb.reads == 0) {
            if (tb.writes > 0) {
                emitWarn(
                        DiagnosticCode.W0017,
                        "Variable '"
                                + tb.name
                                + "' is assigned or updated, but its value is never read",
                        tb.span,
                        "modified but never read",
                        null);
            } else if (tb.inPlaceMutations > 0 && tb.freshContainerKind != null) {
                emitWarn(
                        DiagnosticCode.W0017,
                        "Local "
                                + tb.freshContainerKind
                                + " '"
                                + tb.name
                                + "' is modified, but its contents are never read",
                        tb.span,
                        "populated or mutated locally and never read",
                        null);
            } else {
                emitWarn(
                        DiagnosticCode.W0016,
                        "Unused local variable '" + tb.name + "'",
                        tb.span,
                        "local variable is never read",
                        "remove the unused declaration or bind to '_' / '_" + tb.name + "'");
            }
        } else if (tb.isVar && tb.writes == 0) {
            emitWarn(
                    DiagnosticCode.W0018,
                    "Mutable variable '" + tb.name + "' is never reassigned; declare it with 'def'",
                    tb.span,
                    "never reassigned after initialization",
                    "replace 'var " + tb.name + "' with 'def " + tb.name + "'");
        }
    }

    private void emitPrivateMemberWarnings() {
        for (TrackedPrivateMember pm : privateMembers.values()) {
            if (!pm.span.hasLocation()) {
                continue;
            }
            BindingId ownerBinding = typeDeclIdToBinding.get(pm.owner.id());
            TrackedBinding ownerTb =
                    ownerBinding != null ? trackedBindings.get(ownerBinding) : null;
            if (ownerTb != null && ownerTb.reads == 0) {
                continue;
            }
            if (pm.isMethod) {
                if (pm.reads == 0) {
                    emitWarn(
                            DiagnosticCode.W0019,
                            "Unused private method '" + pm.field.name() + "'",
                            pm.span,
                            "private method is never called or referenced",
                            "remove the unused private method or prefix its name with '_'");
                }
            } else if (pm.reads == 0) {
                if (pm.modifications > 0) {
                    emitWarn(
                            DiagnosticCode.W0017,
                            "Private field '"
                                    + pm.field.name()
                                    + "' is modified, but its value is never read",
                            pm.span,
                            "modified but never read",
                            null);
                } else {
                    emitWarn(
                            DiagnosticCode.W0016,
                            "Unused private field '" + pm.field.name() + "'",
                            pm.span,
                            "private field is never read",
                            "remove the unused private field or prefix its name with '_'");
                }
            } else if (pm.field.isVar()
                    && pm.modifications == 0
                    && pm.ctorInits == 0
                    && !pm.field.capability().isUnique()
                    && (pm.field.hasInitializer() || pm.field.isParamField())) {
                emitWarn(
                        DiagnosticCode.W0018,
                        "Private 'var' field '"
                                + pm.field.name()
                                + "' is never reassigned; declare it as 'private def'",
                        pm.span,
                        "never reassigned after initialization",
                        "declare '" + pm.field.name() + "' as 'private def'");
            }
        }
    }

    private void emitWarn(
            DiagnosticCode code, String msg, SourceSpan span, String label, String help) {
        Diagnostic.Builder b = Diagnostic.warning(code, msg, span).primaryLabel(label);
        if (help != null) {
            b.help(help);
        }
        emitWarning.accept(b.build());
    }

    private static boolean isOptedOut(String name) {
        return name == null || name.isEmpty() || name.startsWith("_");
    }

    private static TypedExpr unwrapBlocksAndWidens(TypedExpr expr) {
        TypedExpr cur = expr;
        while (true) {
            if (cur instanceof TypedExpr.Widen w) {
                cur = w.expr();
            } else if (cur instanceof TypedExpr.Block b && b.statements().size() == 1) {
                cur = b.statements().get(0);
            } else {
                return cur;
            }
        }
    }

    private SourceSpan resolveSpan(SourceSpan span) {
        if (span == null || !span.hasLocation()) {
            return SourceSpan.UNKNOWN;
        }
        return span.sourceName() == null && sourceName != null
                ? span.withSourceName(sourceName)
                : span;
    }
}
