package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.StructuredFlow;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;

/**
 * AST-free static definite-initialization, single-assignment ({@code def} fields), and acyclic
 * {@code this(...)} delegation analysis for {@code BIP040} constructors over {@link
 * TypedProgramTree} and {@link StructuredFlow} ({@code BIP053-I1}).
 */
final class FieldInitAnalysis {
    /** Optional callback mirroring {@code this}-field-init facts onto legacy AST metadata. */
    interface InitSink {
        InitSink NOOP = new InitSink() {};

        default void onThisFieldInit(Object astOrigin, int memberIndex) {}

        default void onAllDefFieldsFinalSafe(Object astOrigin) {}
    }

    private static final StructuredFlow.Domain<InitState> INIT_DOMAIN =
            new StructuredFlow.Domain<>() {
                @Override
                public InitState join(InitState a, InitState b) {
                    return InitState.join(a, b);
                }

                @Override
                public InitState copy(InitState s) {
                    return s.copy();
                }
            };

    private final TypedProgramTree tree;
    private final BiConsumer<String, SourceSpan> warn;
    private final InitSink sink;
    private final StructuredFlow<InitState> flow = new StructuredFlow<>(INIT_DOMAIN);
    private BitSet suppressedMissing;

    private FieldInitAnalysis(
            TypedProgramTree tree, BiConsumer<String, SourceSpan> warn, InitSink sink) {
        this.tree = tree;
        this.warn = warn;
        this.sink = sink != null ? sink : InitSink.NOOP;
    }

    static void run(TypedProgramTree tree, BiConsumer<String, SourceSpan> warn, InitSink sink) {
        FieldInitAnalysis analysis = new FieldInitAnalysis(tree, warn, sink);
        for (TypedTypeDecl decl : tree.types()) {
            if (decl.isInterface()) {
                continue;
            }
            if (decl.isObject()) {
                analysis.checkObject(decl);
            } else {
                analysis.checkClass(decl);
            }
        }
    }

    /**
     * Checks an {@code object}'s {@code init} block, and marks its {@code def} fields final-safe
     * under the same rule as a class's ({@link #checkClass}): no inline field initializer and no
     * {@code init} statement observes {@code this} before every field is assigned, so backends may
     * store them immutably and typed ({@code BIP071-D2}).
     */
    private void checkObject(TypedTypeDecl decl) {
        FieldMap fm = FieldMap.of(decl);
        boolean allSafe = isInlineDefFinalSafe(decl, fm);
        TypedCallable objInit = findObjectInit(decl);
        if (objInit != null && objInit.body() != null) {
            boolean[] thisUsedBeforeAll = {false};
            boolean[] defFinalSafe = {true};
            InitState end =
                    walkExpr(
                            decl,
                            fm,
                            objInit.body(),
                            new InitState(fm.initialDa(), fm.initialDu(), false),
                            0,
                            false,
                            thisUsedBeforeAll,
                            defFinalSafe);
            if (!end.unreachable) {
                checkAllAssigned(fm, end.da, objInit.span());
            }
            allSafe &= defFinalSafe[0] && !thisUsedBeforeAll[0];
        }
        if (allSafe) {
            tree.lowering().markAllDefFieldsFinalSafe(decl.id());
            sink.onAllDefFieldsFinalSafe(decl.astOrigin());
        }
    }

    private void checkClass(TypedTypeDecl decl) {
        TypeDescriptor node = decl.typeDescriptor();
        FieldMap fm = FieldMap.of(decl);
        boolean isValue = decl.isValueClass();
        boolean hasPrimaryHeader = decl.hasPrimaryHeader();
        Map<Integer, SourceSpan> delegateSpans = new LinkedHashMap<>();

        // Phase 1: classify delegation (`this(...)`) on every parameterized `init` constructor.
        for (TypedCallable init : decl.inits()) {
            int ctorIdx = init.ctorIndex();
            if (ctorIdx < 0 || ctorIdx >= node.constructors.size()) {
                continue;
            }
            TypeDescriptor.Constructor ctor = node.constructors.get(ctorIdx);
            if (ctor.isPrimary) {
                if (init.body() != null) {
                    rejectDelegatingCallInPrimaryInit(init.body());
                }
                continue;
            }
            if (init.body() == null) {
                continue;
            }
            DelegationScan scan = scanDelegation(init.body());
            if (scan.hasInvalid) {
                ctor.delegateIndex = -2;
                continue;
            }
            if (scan.hasMixedPaths) {
                warn.accept(
                        "Constructor must either delegate on all paths or initialize fields directly",
                        init.span());
                ctor.delegateIndex = -2;
                continue;
            }
            if (scan.delegates) {
                ctor.delegateStmtIndex = scan.delegateStmtIndex;
                ctor.delegateIndex = scan.delegateTargetIndex;
                delegateSpans.put(ctorIdx, scan.delegateSpan);
                if (isValue && scan.hasPostDelegateStatements) {
                    warn.accept(
                            "Record delegating init cannot have statements after this(...)",
                            scan.firstPostDelegateSpan);
                }
            } else if (hasPrimaryHeader || isValue) {
                warn.accept("Secondary init constructor must delegate to this(...)", init.span());
            }
        }

        // Phase 2: detect cycles in `this(...)` delegation graph.
        int n = node.constructors.size();
        int[] color = new int[n];
        for (int i = 0; i < n; i++) {
            if (color[i] == 0) {
                checkDelegationCycle(decl, i, color, delegateSpans);
            }
        }

        // Phase 3: definite-assignment & single-assignment check for each constructor.
        for (TypedCallable init : decl.inits()) {
            int ctorIdx = init.ctorIndex();
            if (ctorIdx < 0 || ctorIdx >= node.constructors.size()) {
                continue;
            }
            TypeDescriptor.Constructor ctor = node.constructors.get(ctorIdx);
            if (ctor.delegateIndex == -2) {
                continue;
            }
            if (ctor.delegateIndex >= 0) {
                for (TypedParam param : init.params()) {
                    if (param.defaultValue() != null) {
                        checkNoThisRef(
                                param.defaultValue(),
                                "Cannot use this before delegating constructor call");
                    }
                }
                if (init.body() != null) {
                    checkDelegatingBody(decl, ctor, fm, init.body());
                }
            } else {
                boolean[] thisUsedBeforeAll = {false};
                boolean[] defFinalSafe = {true};
                if (ctor.isPrimary) {
                    InitState headerState =
                            new InitState(new BitSet(fm.count), fm.initialDu(), false);
                    for (TypedParam param : init.params()) {
                        if (param.defaultValue() != null) {
                            walkExpr(
                                    decl,
                                    fm,
                                    param.defaultValue(),
                                    headerState,
                                    0,
                                    false,
                                    thisUsedBeforeAll,
                                    defFinalSafe);
                        }
                    }
                }
                if (init.body() != null) {
                    this.suppressedMissing = new BitSet(fm.count);
                    InitState state = new InitState(fm.initialDa(), fm.initialDu(), false);
                    if (!ctor.isPrimary) {
                        for (TypedParam param : init.params()) {
                            if (param.defaultValue() != null) {
                                InitState afterDefault =
                                        walkExpr(
                                                decl,
                                                fm,
                                                param.defaultValue(),
                                                state.copy(),
                                                0,
                                                false,
                                                thisUsedBeforeAll,
                                                defFinalSafe);
                                BitSet mergedDu = (BitSet) state.du.clone();
                                mergedDu.and(afterDefault.du);
                                state = new InitState((BitSet) state.da.clone(), mergedDu, false);
                            }
                        }
                    }
                    InitState end =
                            walkExpr(
                                    decl,
                                    fm,
                                    init.body(),
                                    state,
                                    0,
                                    false,
                                    thisUsedBeforeAll,
                                    defFinalSafe);
                    if (!end.unreachable) {
                        BitSet effectiveDa = (BitSet) end.da.clone();
                        effectiveDa.or(this.suppressedMissing);
                        checkAllAssigned(fm, effectiveDa, init.span());
                    }
                    this.suppressedMissing = null;
                    ctor.allDefFieldsFinalSafe = defFinalSafe[0] && !thisUsedBeforeAll[0];
                } else {
                    ctor.allDefFieldsFinalSafe = defFinalSafe[0] && !thisUsedBeforeAll[0];
                }
            }
        }
        if (isValue) {
            checkValueClassInlineThisEscape(decl, fm);
        }
        boolean allSafe = isInlineDefFinalSafe(decl, fm);
        for (TypeDescriptor.Constructor ctor : node.constructors) {
            if (!ctor.allDefFieldsFinalSafe) {
                allSafe = false;
                break;
            }
        }
        if (allSafe) {
            tree.lowering().markAllDefFieldsFinalSafe(decl.id());
            sink.onAllDefFieldsFinalSafe(decl.astOrigin());
        }
    }

    /**
     * Conservative AST-free check runnable during {@code EffectChecker#inferAll}: returns {@code
     * true} iff any inline class-body statement or {@code init} block can observe {@code this}
     * before all body fields are initialized (potentially triggering field TDZ).
     */
    static boolean classMayThrowFieldTdz(TypedProgramTree tree, TypedTypeDecl decl) {
        if (tree == null || decl == null || decl.isInterface() || decl.isObject()) {
            return false;
        }
        FieldMap fm = FieldMap.of(decl);
        if (fm.count == 0) {
            return false;
        }
        BitSet initialized = initialParamFields(decl, fm);
        for (TypedExpr stmt : decl.bodyStatements()) {
            if (stmt instanceof TypedExpr.NoOp) {
                continue;
            }
            if (stmt instanceof TypedExpr.LocalDecl def) {
                if (def.init() == null || isMethodInitializer(def.init())) {
                    continue;
                }
                if (exprUsesUnsafeThisStatic(tree, def.init(), fm, initialized)) {
                    return true;
                }
                Integer slot = fm.fieldBit.get(def.name());
                if (slot != null) {
                    initialized.set(slot);
                }
            } else if (exprUsesUnsafeThisStatic(tree, stmt, fm, initialized)) {
                return true;
            }
        }
        BitSet none = new BitSet(fm.count);
        for (TypedCallable init : decl.inits()) {
            if (init.isPrimaryConstructor()) {
                for (TypedParam p : init.params()) {
                    if (p.defaultValue() != null
                            && exprUsesUnsafeThisStatic(tree, p.defaultValue(), fm, none)) {
                        return true;
                    }
                }
            } else {
                for (TypedParam p : init.params()) {
                    if (p.defaultValue() != null
                            && initTreeUsesUnsafeThis(p.defaultValue(), fm, initialized)) {
                        return true;
                    }
                }
            }
            if (init.body() != null && initTreeUsesUnsafeThis(init.body(), fm, initialized)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether method {@code name} of {@code decl} may be read before its {@code def} has run: some
     * earlier body statement (or a primary constructor default) lets {@code this} escape before the
     * method's definition ({@code BIP032}).
     */
    static boolean methodMayBeUndefined(TypedProgramTree tree, TypedTypeDecl decl, String name) {
        if (tree == null || decl == null || decl.isInterface() || decl.isObject()) {
            return false;
        }
        FieldMap fm = FieldMap.of(decl);
        BitSet initialized = initialParamFields(decl, fm);
        boolean unsafe = false;
        for (TypedCallable init : decl.inits()) {
            if (init.isPrimaryConstructor()) {
                for (TypedParam p : init.params()) {
                    unsafe |=
                            p.defaultValue() != null
                                    && exprUsesUnsafeThisStatic(
                                            tree, p.defaultValue(), fm, new BitSet(fm.count));
                }
            }
        }
        for (TypedExpr stmt : decl.bodyStatements()) {
            if (stmt instanceof TypedExpr.LocalDecl def) {
                if (def.init() != null && isMethodInitializer(def.init())) {
                    if (unsafe && def.name().equals(name)) {
                        return true;
                    }
                    continue;
                }
                unsafe |= exprUsesUnsafeThisStatic(tree, def.init(), fm, initialized);
                Integer slot = fm.fieldBit.get(def.name());
                if (slot != null) {
                    initialized.set(slot);
                }
            } else if (!(stmt instanceof TypedExpr.NoOp)) {
                unsafe |= exprUsesUnsafeThisStatic(tree, stmt, fm, initialized);
            }
        }
        return false;
    }

    private static BitSet initialParamFields(TypedTypeDecl decl, FieldMap fm) {
        BitSet initialized = new BitSet(fm.count);
        for (int i = 0; i < fm.count; i++) {
            if (decl.typeDescriptor().parameterMembers.contains(fm.memberIndex[i])) {
                initialized.set(i);
            }
        }
        return initialized;
    }

    private static boolean initTreeUsesUnsafeThis(TypedExpr expr, FieldMap fm, BitSet initialized) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return false;
        }
        if (isDirectThisCall(expr)) {
            for (TypedExpr.CallArg arg : callArgsOf(expr)) {
                if (initTreeUsesUnsafeThis(arg.expr(), fm, initialized)) {
                    return true;
                }
            }
            return false;
        }
        if (expr instanceof TypedExpr.FieldWrite fw && fw.isThisReceiver()) {
            return initTreeUsesUnsafeThis(fw.rhs(), fm, initialized);
        }
        if (expr instanceof TypedExpr.FieldRead fr && fr.receiver() instanceof TypedExpr.ThisRef) {
            Integer slot = fm.fieldBit.get(fr.fieldName());
            return slot == null || !initialized.get(slot);
        }
        if (expr instanceof TypedExpr.BoundMethod bm
                && bm.receiver() instanceof TypedExpr.ThisRef) {
            return true;
        }
        if (expr instanceof TypedExpr.CallMethod cm && cm.receiver() instanceof TypedExpr.ThisRef) {
            return true;
        }
        if (expr instanceof TypedExpr.ThisRef) {
            return true;
        }
        boolean[] found = {false};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (!found[0] && initTreeUsesUnsafeThis(child, fm, initialized)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }

    private static boolean exprUsesUnsafeThisStatic(
            TypedProgramTree tree, TypedExpr expr, FieldMap fm, BitSet initialized) {
        if (expr == null || expr instanceof TypedExpr.TypeDeclExpr) {
            return false;
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            return !fm.allAssigned(initialized) && lambdaContainsThis(tree, lam.callableId());
        }
        if (expr instanceof TypedExpr.FieldRead fr && fr.receiver() instanceof TypedExpr.ThisRef) {
            Integer slot = fm.fieldBit.get(fr.fieldName());
            return slot == null || !initialized.get(slot);
        }
        if (expr instanceof TypedExpr.BoundMethod bm
                && bm.receiver() instanceof TypedExpr.ThisRef) {
            return true;
        }
        if (expr instanceof TypedExpr.CallMethod cm && cm.receiver() instanceof TypedExpr.ThisRef) {
            return true;
        }
        if (expr instanceof TypedExpr.ThisRef) {
            return true;
        }
        boolean[] found = {false};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (!found[0] && exprUsesUnsafeThisStatic(tree, child, fm, initialized)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }

    private void checkValueClassInlineThisEscape(TypedTypeDecl decl, FieldMap fm) {
        for (TypedExpr stmt : decl.bodyStatements()) {
            if (stmt instanceof TypedExpr.NoOp) {
                continue;
            }
            if (stmt instanceof TypedExpr.LocalDecl def) {
                if (def.init() == null || isMethodInitializer(def.init())) {
                    continue;
                }
                checkValueClassInlineExpr(def.init(), fm);
            } else {
                checkValueClassInlineExpr(stmt, fm);
            }
        }
    }

    private void checkValueClassInlineExpr(TypedExpr expr, FieldMap fm) {
        if (expr == null || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            TypedCallable c = tree.callable(lam.callableId());
            if (c != null) {
                for (TypedParam p : c.params()) {
                    checkValueClassInlineExpr(p.defaultValue(), fm);
                }
                checkValueClassInlineExpr(c.body(), fm);
            }
            return;
        }
        if (expr instanceof TypedExpr.FieldRead fr && fr.receiver() instanceof TypedExpr.ThisRef) {
            if (!fm.fieldBit.containsKey(fr.fieldName())) {
                warn.accept("this cannot escape a value class under construction", fr.span());
            }
            return;
        }
        if (expr instanceof TypedExpr.BoundMethod bm
                && bm.receiver() instanceof TypedExpr.ThisRef) {
            warn.accept("this cannot escape a value class under construction", bm.span());
            return;
        }
        if (expr instanceof TypedExpr.CallMethod cm && cm.receiver() instanceof TypedExpr.ThisRef) {
            warn.accept("this cannot escape a value class under construction", cm.span());
            for (TypedExpr.CallArg arg : cm.args()) {
                checkValueClassInlineExpr(arg.expr(), fm);
            }
            return;
        }
        TypedTreeWalk.forEachChild(expr, child -> checkValueClassInlineExpr(child, fm));
    }

    private boolean isInlineDefFinalSafe(TypedTypeDecl decl, FieldMap fm) {
        BitSet initialized = initialParamFields(decl, fm);
        for (TypedExpr stmt : decl.bodyStatements()) {
            if (stmt instanceof TypedExpr.NoOp) {
                continue;
            }
            if (stmt instanceof TypedExpr.LocalDecl def) {
                if (def.init() == null || isMethodInitializer(def.init())) {
                    continue;
                }
                if (exprUsesUnsafeThisStatic(tree, def.init(), fm, initialized)) {
                    return false;
                }
                Integer slot = fm.fieldBit.get(def.name());
                if (slot != null) {
                    initialized.set(slot);
                }
            } else if (exprUsesUnsafeThisStatic(tree, stmt, fm, initialized)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMethodInitializer(TypedExpr init) {
        if (init instanceof TypedExpr.Lambda) {
            return true;
        }
        if (init instanceof TypedExpr.OverloadLiteral ov) {
            for (TypedExpr alt : ov.alternatives()) {
                if (!(unwrapSingleBlock(alt) instanceof TypedExpr.Lambda)) {
                    return false;
                }
            }
            return !ov.alternatives().isEmpty();
        }
        return false;
    }

    private static TypedExpr unwrapSingleBlock(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Block blk && blk.statements().size() == 1) {
            cur = blk.statements().get(0);
        }
        return cur;
    }

    private void checkDelegationCycle(
            TypedTypeDecl decl, int idx, int[] color, Map<Integer, SourceSpan> delegateSpans) {
        color[idx] = 1;
        TypeDescriptor node = decl.typeDescriptor();
        TypeDescriptor.Constructor ctor = node.constructors.get(idx);
        int next = ctor.delegateIndex;
        if (next >= 0 && next < node.constructors.size()) {
            if (color[next] == 1) {
                SourceSpan at = delegateSpans.getOrDefault(idx, ctorSpan(decl, idx));
                warn.accept("Cyclic constructor delegation", at);
            } else if (color[next] == 0) {
                checkDelegationCycle(decl, next, color, delegateSpans);
            }
        }
        color[idx] = 2;
    }

    private SourceSpan ctorSpan(TypedTypeDecl decl, int idx) {
        for (TypedCallable init : decl.inits()) {
            if (init.ctorIndex() == idx) {
                return init.span();
            }
        }
        return decl.span();
    }

    private void rejectDelegatingCallInPrimaryInit(TypedExpr body) {
        findCallsToThis(
                body,
                call ->
                        warn.accept(
                                "Cannot call this(...) inside a parameterless init block",
                                call.span()));
    }

    private record DelegationScan(
            boolean delegates,
            boolean hasMixedPaths,
            boolean hasInvalid,
            int delegateTargetIndex,
            SourceSpan delegateSpan,
            int delegateStmtIndex,
            boolean hasPostDelegateStatements,
            SourceSpan firstPostDelegateSpan) {}

    private DelegationScan scanDelegation(TypedExpr body) {
        List<TypedExpr> stmts =
                body instanceof TypedExpr.Block blk ? blk.statements() : List.of(body);
        TypedExpr topDelegate = null;
        int topIndex = -1;
        boolean foundInvalid = false;

        for (int i = 0; i < stmts.size(); i++) {
            TypedExpr stmt = stmts.get(i);
            if (isDirectThisCall(stmt)) {
                if (topDelegate != null) {
                    warn.accept(
                            "Constructor must either delegate on all paths or initialize fields directly",
                            stmt.span());
                    foundInvalid = true;
                } else {
                    topDelegate = stmt;
                    topIndex = i;
                }
                for (TypedExpr.CallArg arg : callArgsOf(stmt)) {
                    checkNoThisRef(
                            arg.expr(), "Cannot use this before delegating constructor call");
                }
            } else {
                boolean[] nestedFound = {false};
                findNestedThisCalls(
                        stmt,
                        false,
                        (call, inLoopOrClosure) -> {
                            nestedFound[0] = true;
                            if (inLoopOrClosure) {
                                warn.accept(
                                        "Delegating constructor call cannot appear inside a loop or closure",
                                        call.span());
                            } else {
                                warn.accept(
                                        "Constructor must either delegate on all paths or initialize fields directly",
                                        call.span());
                            }
                        });
                if (nestedFound[0]) {
                    foundInvalid = true;
                }
            }
        }
        if (foundInvalid) {
            return new DelegationScan(false, false, true, -1, null, -1, false, null);
        }
        if (topDelegate != null) {
            for (int i = 0; i < topIndex; i++) {
                checkNoThisRef(stmts.get(i), "Cannot use this before delegating constructor call");
            }
            int targetIdx =
                    topDelegate instanceof TypedExpr.CallBabble cb ? cb.delegatedCtorIndex() : -1;
            boolean hasPost = topIndex + 1 < stmts.size();
            return new DelegationScan(
                    true,
                    false,
                    false,
                    targetIdx,
                    topDelegate.span(),
                    topIndex,
                    hasPost,
                    hasPost ? stmts.get(topIndex + 1).span() : null);
        }
        return new DelegationScan(false, false, false, -1, null, -1, false, null);
    }

    private void checkDelegatingBody(
            TypedTypeDecl decl, TypeDescriptor.Constructor ctor, FieldMap fm, TypedExpr body) {
        List<TypedExpr> stmts =
                body instanceof TypedExpr.Block blk ? blk.statements() : List.of(body);
        int delIdx = ctor.delegateStmtIndex;
        if (delIdx < 0 || delIdx + 1 >= stmts.size()) {
            return;
        }
        InitState state = new InitState(fm.allFields(), new BitSet(fm.count), false);
        boolean[] dummy1 = {false};
        boolean[] dummy2 = {true};
        for (int i = delIdx + 1; i < stmts.size(); i++) {
            state = walkExpr(decl, fm, stmts.get(i), state, 0, false, dummy1, dummy2);
        }
    }

    private void checkNoThisRef(TypedExpr expr, String message) {
        if (expr == null || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            TypedCallable c = tree.callable(lam.callableId());
            if (c != null) {
                for (TypedParam p : c.params()) {
                    checkNoThisRef(p.defaultValue(), message);
                }
                checkNoThisRef(c.body(), message);
            }
            return;
        }
        if (expr instanceof TypedExpr.ThisRef) {
            warn.accept(message, expr.span());
            return;
        }
        TypedTreeWalk.forEachChild(expr, child -> checkNoThisRef(child, message));
    }

    private static boolean isDirectThisCall(TypedExpr expr) {
        return (expr instanceof TypedExpr.CallBabble cb
                        && (cb.isDelegatingThis() || cb.calleeExpr() instanceof TypedExpr.ThisRef))
                || (expr instanceof TypedExpr.InvokeValue iv
                        && iv.calleeExpr() instanceof TypedExpr.ThisRef);
    }

    private static List<TypedExpr.CallArg> callArgsOf(TypedExpr expr) {
        if (expr instanceof TypedExpr.CallBabble cb) {
            return cb.args();
        }
        if (expr instanceof TypedExpr.InvokeValue iv) {
            return iv.args();
        }
        return List.of();
    }

    private interface NestedThisCallVisitor {
        void onCall(TypedExpr call, boolean inLoopOrClosure);
    }

    private void findNestedThisCalls(
            TypedExpr expr, boolean inLoopOrClosure, NestedThisCallVisitor visitor) {
        if (expr == null || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (isDirectThisCall(expr)) {
            visitor.onCall(expr, inLoopOrClosure);
            return;
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            TypedCallable c = tree.callable(lam.callableId());
            if (c != null) {
                for (TypedParam p : c.params()) {
                    findNestedThisCalls(p.defaultValue(), true, visitor);
                }
                findNestedThisCalls(c.body(), true, visitor);
            }
            return;
        }
        boolean nextInLoopOrClosure =
                inLoopOrClosure || expr instanceof TypedExpr.While || expr instanceof TypedExpr.For;
        TypedTreeWalk.forEachChild(
                expr, child -> findNestedThisCalls(child, nextInLoopOrClosure, visitor));
    }

    private static void findCallsToThis(TypedExpr expr, Consumer<TypedExpr> consumer) {
        if (expr == null
                || expr instanceof TypedExpr.TypeDeclExpr
                || expr instanceof TypedExpr.Lambda) {
            return;
        }
        if (isDirectThisCall(expr)) {
            consumer.accept(expr);
            return;
        }
        TypedTreeWalk.forEachChild(expr, child -> findCallsToThis(child, consumer));
    }

    private static TypedCallable findObjectInit(TypedTypeDecl decl) {
        for (TypedCallable init : decl.inits()) {
            if (init.kind() == TypedCallable.CallableKind.OBJECT_INIT) {
                return init;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- DA/DU dataflow

    private static final class FieldMap {
        final int count;
        final Map<String, Integer> fieldBit = new LinkedHashMap<>();
        final String[] fieldName;
        final int[] memberIndex;
        final boolean[] isDef;
        final boolean[] isInitiallyAssigned;

        private FieldMap(
                int count,
                String[] fieldName,
                int[] memberIndex,
                boolean[] isDef,
                boolean[] isInitiallyAssigned) {
            this.count = count;
            this.fieldName = fieldName;
            this.memberIndex = memberIndex;
            this.isDef = isDef;
            this.isInitiallyAssigned = isInitiallyAssigned;
            for (int i = 0; i < count; i++) {
                fieldBit.put(fieldName[i], i);
            }
        }

        static FieldMap of(TypedTypeDecl decl) {
            List<TypedFieldDecl> fields = new ArrayList<>();
            for (TypedFieldDecl f : decl.fields()) {
                if (!f.isMethod()) {
                    fields.add(f);
                }
            }
            int n = fields.size();
            String[] names = new String[n];
            int[] memIdx = new int[n];
            boolean[] isDef = new boolean[n];
            boolean[] initAssigned = new boolean[n];
            for (int i = 0; i < n; i++) {
                TypedFieldDecl f = fields.get(i);
                names[i] = f.name();
                memIdx[i] = f.index();
                isDef[i] = !f.isVar();
                initAssigned[i] = !decl.uninitializedFields().contains(f.name());
            }
            return new FieldMap(n, names, memIdx, isDef, initAssigned);
        }

        BitSet initialDa() {
            BitSet b = new BitSet(count);
            for (int i = 0; i < count; i++) {
                if (isInitiallyAssigned[i]) {
                    b.set(i);
                }
            }
            return b;
        }

        BitSet initialDu() {
            BitSet b = new BitSet(count);
            for (int i = 0; i < count; i++) {
                if (!isInitiallyAssigned[i]) {
                    b.set(i);
                }
            }
            return b;
        }

        BitSet allFields() {
            BitSet b = new BitSet(count);
            b.set(0, count);
            return b;
        }

        boolean allAssigned(BitSet da) {
            return da.cardinality() == count;
        }
    }

    private record InitState(BitSet da, BitSet du, boolean unreachable) {
        InitState copy() {
            return new InitState((BitSet) da.clone(), (BitSet) du.clone(), unreachable);
        }

        static InitState join(InitState a, InitState b) {
            if (a.unreachable) {
                return b.copy();
            }
            if (b.unreachable) {
                return a.copy();
            }
            BitSet da = (BitSet) a.da.clone();
            da.and(b.da);
            BitSet du = (BitSet) a.du.clone();
            du.and(b.du);
            return new InitState(da, du, false);
        }
    }

    private void checkAllAssigned(FieldMap fm, BitSet da, SourceSpan at) {
        for (int i = 0; i < fm.count; i++) {
            if (!da.get(i)) {
                warn.accept("Field may not be initialized by init: " + fm.fieldName[i], at);
            }
        }
    }

    private InitState walkExpr(
            TypedTypeDecl decl,
            FieldMap fm,
            TypedExpr expr,
            InitState state,
            int loopDepth,
            boolean inClosure,
            boolean[] thisUsedBeforeAll,
            boolean[] defFinalSafe) {
        if (expr == null) {
            return state;
        }
        return switch (expr) {
            case TypedExpr.TypeDeclExpr ignored -> state;
            case TypedExpr.BabbleEnumConstRef er ->
                    er.receiver() != null
                            ? walkExpr(
                                    decl,
                                    fm,
                                    er.receiver(),
                                    state,
                                    loopDepth,
                                    inClosure,
                                    thisUsedBeforeAll,
                                    defFinalSafe)
                            : state;
            case TypedExpr.Lambda lam -> {
                if (lambdaContainsThis(tree, lam.callableId())) {
                    if (decl.isValueClass()) {
                        warn.accept(
                                "this cannot escape a value class under construction", lam.span());
                    } else if (!fm.allAssigned(state.da)) {
                        thisUsedBeforeAll[0] = true;
                        warn.accept(
                                "Cannot use this before all fields are initialized", lam.span());
                    }
                }
                TypedCallable c = tree.callable(lam.callableId());
                if (c != null) {
                    for (TypedParam p : c.params()) {
                        if (p.defaultValue() != null) {
                            walkExpr(
                                    decl,
                                    fm,
                                    p.defaultValue(),
                                    state.copy(),
                                    loopDepth,
                                    true,
                                    thisUsedBeforeAll,
                                    defFinalSafe);
                        }
                    }
                    walkExpr(
                            decl,
                            fm,
                            c.body(),
                            state.copy(),
                            loopDepth,
                            true,
                            thisUsedBeforeAll,
                            defFinalSafe);
                }
                yield state;
            }
            case TypedExpr.Block blk -> {
                InitState cur = state.copy();
                for (TypedExpr stmt : blk.statements()) {
                    cur =
                            walkExpr(
                                    decl,
                                    fm,
                                    stmt,
                                    cur,
                                    loopDepth,
                                    inClosure,
                                    thisUsedBeforeAll,
                                    defFinalSafe);
                }
                yield cur;
            }
            case TypedExpr.FieldWrite fw ->
                    walkFieldWrite(
                            decl,
                            fm,
                            fw,
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            case TypedExpr.IndexWrite iw -> {
                InitState afterRecv =
                        walkExpr(
                                decl,
                                fm,
                                iw.receiver(),
                                state,
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                InitState afterIdx =
                        walkExpr(
                                decl,
                                fm,
                                iw.index(),
                                afterRecv,
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                yield walkExpr(
                        decl,
                        fm,
                        iw.rhs(),
                        afterIdx,
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
            }
            case TypedExpr.FieldRead fr -> {
                if (fr.receiver() instanceof TypedExpr.ThisRef) {
                    Integer bit = fm.fieldBit.get(fr.fieldName());
                    if (bit != null) {
                        if (!state.da.get(bit)) {
                            warn.accept(
                                    "Field used before initialization: " + fr.fieldName(),
                                    fr.span());
                        }
                        yield state;
                    }
                    checkThisEscapeOrUninit(decl, fm, state, fr.span(), thisUsedBeforeAll);
                    yield state;
                }
                yield walkExpr(
                        decl,
                        fm,
                        fr.receiver(),
                        state,
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
            }
            case TypedExpr.BoundMethod bm -> {
                if (bm.receiver() instanceof TypedExpr.ThisRef) {
                    checkThisEscapeOrUninit(decl, fm, state, bm.span(), thisUsedBeforeAll);
                    yield state;
                }
                yield walkExpr(
                        decl,
                        fm,
                        bm.receiver(),
                        state,
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
            }
            case TypedExpr.ThisRef tr -> {
                checkThisEscapeOrUninit(decl, fm, state, tr.span(), thisUsedBeforeAll);
                yield state;
            }
            case TypedExpr.CallMethod cm ->
                    walkCallWithReceiver(
                            decl,
                            fm,
                            cm.receiver(),
                            cm.safeNull(),
                            cm.args(),
                            cm.span(),
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            case TypedExpr.CallJava cj ->
                    walkCallWithReceiver(
                            decl,
                            fm,
                            cj.receiver(),
                            cj.safeNull(),
                            cj.args(),
                            cj.span(),
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            case TypedExpr.CallCollection cc ->
                    walkCallWithReceiver(
                            decl,
                            fm,
                            cc.receiver(),
                            cc.safeNull(),
                            cc.args(),
                            cc.span(),
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            case TypedExpr.If ifExpr ->
                    walkIf(
                            decl,
                            fm,
                            ifExpr,
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            case TypedExpr.NullCoalesce nc ->
                    walkNullCoalesce(
                            decl,
                            fm,
                            nc,
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            case TypedExpr.Match matchExpr ->
                    walkMatch(
                            decl,
                            fm,
                            matchExpr,
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            case TypedExpr.Try tryExpr ->
                    walkTry(
                            decl,
                            fm,
                            tryExpr,
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            case TypedExpr.Parallel par -> {
                InitState cur = state;
                for (TypedExpr.ParallelBranch b : par.branches()) {
                    walkExpr(decl, fm, b.value(), state, 0, true, thisUsedBeforeAll, defFinalSafe);
                }
                if (par.joinBlock() != null) {
                    cur =
                            walkExpr(
                                    decl,
                                    fm,
                                    par.joinBlock(),
                                    cur,
                                    loopDepth,
                                    inClosure,
                                    thisUsedBeforeAll,
                                    defFinalSafe);
                }
                yield cur;
            }
            case TypedExpr.While wh -> {
                InitState afterTest =
                        walkExpr(
                                decl,
                                fm,
                                wh.condition(),
                                state,
                                loopDepth + 1,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                InitState bodyOut =
                        walkExpr(
                                decl,
                                fm,
                                wh.body(),
                                afterTest.copy(),
                                loopDepth + 1,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                BitSet du = (BitSet) afterTest.du.clone();
                du.and(bodyOut.du);
                yield new InitState((BitSet) afterTest.da.clone(), du, false);
            }
            case TypedExpr.For fr -> {
                InitState afterIter =
                        walkExpr(
                                decl,
                                fm,
                                fr.iterable(),
                                state,
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                InitState bodyOut =
                        walkExpr(
                                decl,
                                fm,
                                fr.body(),
                                afterIter.copy(),
                                loopDepth + 1,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                BitSet du = (BitSet) afterIter.du.clone();
                du.and(bodyOut.du);
                yield new InitState((BitSet) afterIter.da.clone(), du, false);
            }
            case TypedExpr.BooleanOp boolOp -> {
                InitState afterLeft =
                        walkExpr(
                                decl,
                                fm,
                                boolOp.left(),
                                state,
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                InitState afterRight =
                        walkExpr(
                                decl,
                                fm,
                                boolOp.right(),
                                afterLeft.copy(),
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                BitSet da = (BitSet) afterLeft.da.clone();
                BitSet du = (BitSet) afterLeft.du.clone();
                du.and(afterRight.du);
                yield new InitState(da, du, afterLeft.unreachable);
            }
            case TypedExpr.Throw thr -> {
                InitState after =
                        walkExpr(
                                decl,
                                fm,
                                thr.value(),
                                state,
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                yield new InitState(after.da, after.du, true);
            }
            default -> {
                InitState[] cur = {state};
                TypedTreeWalk.forEachChild(
                        expr,
                        child ->
                                cur[0] =
                                        walkExpr(
                                                decl,
                                                fm,
                                                child,
                                                cur[0],
                                                loopDepth,
                                                inClosure,
                                                thisUsedBeforeAll,
                                                defFinalSafe));
                yield cur[0];
            }
        };
    }

    private void checkThisEscapeOrUninit(
            TypedTypeDecl decl,
            FieldMap fm,
            InitState state,
            SourceSpan span,
            boolean[] thisUsedBeforeAll) {
        if (decl.isValueClass()) {
            warn.accept("this cannot escape a value class under construction", span);
        } else if (!fm.allAssigned(state.da)) {
            thisUsedBeforeAll[0] = true;
            warn.accept("Cannot use this before all fields are initialized", span);
        }
    }

    private InitState walkFieldWrite(
            TypedTypeDecl decl,
            FieldMap fm,
            TypedExpr.FieldWrite fw,
            InitState state,
            int loopDepth,
            boolean inClosure,
            boolean[] thisUsedBeforeAll,
            boolean[] defFinalSafe) {
        if (fw.isThisReceiver()) {
            String name = fw.fieldName();
            Integer bit = fm.fieldBit.get(name);
            boolean compound = fw.compoundOp() != null;
            if (bit != null) {
                if (compound) {
                    if (!state.da.get(bit)) {
                        warn.accept("Field used before initialization: " + name, fw.span());
                    }
                    if (fm.isDef[bit]) {
                        warn.accept("Cannot assign to def field: " + name, fw.span());
                    }
                }
                InitState afterRhs =
                        walkExpr(
                                decl,
                                fm,
                                fw.rhs(),
                                state,
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                if (!compound) {
                    if (fm.isDef[bit]) {
                        if (inClosure) {
                            warn.accept("Cannot assign to def: " + name, fw.span());
                        } else if (loopDepth > 0) {
                            defFinalSafe[0] = false;
                            warn.accept("Cannot assign to def field in a loop: " + name, fw.span());
                            if (suppressedMissing != null) {
                                suppressedMissing.set(bit);
                            }
                        } else if (!afterRhs.du.get(bit)) {
                            defFinalSafe[0] = false;
                            if (decl.isValueClass() && fm.isInitiallyAssigned[bit]) {
                                warn.accept("Value members are read-only: " + name, fw.span());
                            } else {
                                warn.accept("Cannot assign to def field: " + name, fw.span());
                            }
                        } else {
                            tree.lowering()
                                    .setThisFieldInitMember(fw.nodeId(), fm.memberIndex[bit]);
                            sink.onThisFieldInit(fw.astOrigin(), fm.memberIndex[bit]);
                        }
                    } else if (!afterRhs.da.get(bit) && !inClosure) {
                        tree.lowering().setThisFieldInitMember(fw.nodeId(), fm.memberIndex[bit]);
                        sink.onThisFieldInit(fw.astOrigin(), fm.memberIndex[bit]);
                    }
                    InitState next = afterRhs.copy();
                    next.da.set(bit);
                    next.du.clear(bit);
                    return next;
                }
                return afterRhs;
            }
        }
        InitState cur =
                walkExpr(
                        decl,
                        fm,
                        fw.receiver(),
                        state,
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
        return walkExpr(
                decl, fm, fw.rhs(), cur, loopDepth, inClosure, thisUsedBeforeAll, defFinalSafe);
    }

    private InitState walkCallWithReceiver(
            TypedTypeDecl decl,
            FieldMap fm,
            TypedExpr receiver,
            boolean safeNull,
            List<TypedExpr.CallArg> args,
            SourceSpan callSpan,
            InitState state,
            int loopDepth,
            boolean inClosure,
            boolean[] thisUsedBeforeAll,
            boolean[] defFinalSafe) {
        InitState afterRecv = state;
        if (receiver instanceof TypedExpr.ThisRef) {
            checkThisEscapeOrUninit(decl, fm, state, callSpan, thisUsedBeforeAll);
        } else if (receiver != null) {
            afterRecv =
                    walkExpr(
                            decl,
                            fm,
                            receiver,
                            state,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
        }
        if (safeNull) {
            InitState afterArgs = afterRecv.copy();
            for (TypedExpr.CallArg arg : args) {
                afterArgs =
                        walkExpr(
                                decl,
                                fm,
                                arg.expr(),
                                afterArgs,
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
            }
            BitSet da = (BitSet) afterRecv.da.clone();
            BitSet du = (BitSet) afterRecv.du.clone();
            du.and(afterArgs.du);
            return new InitState(da, du, afterRecv.unreachable);
        }
        InitState cur = afterRecv;
        for (TypedExpr.CallArg arg : args) {
            cur =
                    walkExpr(
                            decl,
                            fm,
                            arg.expr(),
                            cur,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
        }
        return cur;
    }

    private InitState walkIf(
            TypedTypeDecl decl,
            FieldMap fm,
            TypedExpr.If ifExpr,
            InitState state,
            int loopDepth,
            boolean inClosure,
            boolean[] thisUsedBeforeAll,
            boolean[] defFinalSafe) {
        InitState afterTest =
                walkExpr(
                        decl,
                        fm,
                        ifExpr.condition(),
                        state,
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
        InitState thenOut =
                walkExpr(
                        decl,
                        fm,
                        ifExpr.thenBranch(),
                        afterTest.copy(),
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
        if (ifExpr.thenBranch().type() == Type.NOTHING) {
            thenOut = new InitState(thenOut.da, thenOut.du, true);
        }
        InitState elseOut;
        if (ifExpr.elseBranch() != null) {
            elseOut =
                    walkExpr(
                            decl,
                            fm,
                            ifExpr.elseBranch(),
                            afterTest.copy(),
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            if (ifExpr.elseBranch().type() == Type.NOTHING) {
                elseOut = new InitState(elseOut.da, elseOut.du, true);
            }
        } else {
            elseOut = afterTest.copy();
        }
        return flow.joinNullable(thenOut, elseOut);
    }

    private InitState walkNullCoalesce(
            TypedTypeDecl decl,
            FieldMap fm,
            TypedExpr.NullCoalesce nc,
            InitState state,
            int loopDepth,
            boolean inClosure,
            boolean[] thisUsedBeforeAll,
            boolean[] defFinalSafe) {
        InitState afterLeft =
                walkExpr(
                        decl,
                        fm,
                        nc.left(),
                        state,
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
        if (nc.left().type() == Type.NOTHING) {
            return new InitState(afterLeft.da, afterLeft.du, true);
        }
        InitState rightOut =
                walkExpr(
                        decl,
                        fm,
                        nc.right(),
                        afterLeft.copy(),
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
        if (nc.right().type() == Type.NOTHING) {
            rightOut = new InitState(rightOut.da, rightOut.du, true);
        }
        if (nc.left().type() == Type.NULL) {
            return rightOut;
        }
        return flow.joinNullable(afterLeft, rightOut);
    }

    private InitState walkMatch(
            TypedTypeDecl decl,
            FieldMap fm,
            TypedExpr.Match match,
            InitState state,
            int loopDepth,
            boolean inClosure,
            boolean[] thisUsedBeforeAll,
            boolean[] defFinalSafe) {
        InitState cur =
                walkExpr(
                        decl,
                        fm,
                        match.scrutinee(),
                        state,
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
        InitState merged = null;
        for (TypedExpr.TypedMatchArm arm : match.arms()) {
            InitState[] patOut = {cur.copy()};
            TypedTreeWalk.forEachPatternExpr(
                    arm.pattern(),
                    pe ->
                            patOut[0] =
                                    walkExpr(
                                            decl,
                                            fm,
                                            pe,
                                            patOut[0],
                                            loopDepth,
                                            inClosure,
                                            thisUsedBeforeAll,
                                            defFinalSafe));
            cur.du.and(patOut[0].du);
            InitState armIn = patOut[0];
            if (arm.guard() != null) {
                armIn =
                        walkExpr(
                                decl,
                                fm,
                                arm.guard(),
                                armIn,
                                loopDepth,
                                inClosure,
                                thisUsedBeforeAll,
                                defFinalSafe);
                cur.du.and(armIn.du);
            }
            InitState armOut =
                    walkExpr(
                            decl,
                            fm,
                            arm.body(),
                            armIn,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            if (arm.body().type() == Type.NOTHING) {
                armOut = new InitState(armOut.da, armOut.du, true);
            }
            merged = flow.joinNullable(merged, armOut);
        }
        if (match.elseArm() != null) {
            InitState elseOut =
                    walkExpr(
                            decl,
                            fm,
                            match.elseArm().body(),
                            cur.copy(),
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            if (match.elseArm().body().type() == Type.NOTHING) {
                elseOut = new InitState(elseOut.da, elseOut.du, true);
            }
            merged = flow.joinNullable(merged, elseOut);
        } else if (!match.exhaustive()) {
            merged = flow.joinNullable(merged, cur.copy());
        }
        return merged != null ? merged : cur;
    }

    private InitState walkTry(
            TypedTypeDecl decl,
            FieldMap fm,
            TypedExpr.Try tryExpr,
            InitState state,
            int loopDepth,
            boolean inClosure,
            boolean[] thisUsedBeforeAll,
            boolean[] defFinalSafe) {
        InitState tryOut =
                walkExpr(
                        decl,
                        fm,
                        tryExpr.tryBody(),
                        state.copy(),
                        loopDepth,
                        inClosure,
                        thisUsedBeforeAll,
                        defFinalSafe);
        if (tryExpr.tryBody().type() == Type.NOTHING) {
            tryOut = new InitState(tryOut.da, tryOut.du, true);
        }
        BitSet assignedInTry = (BitSet) state.du.clone();
        assignedInTry.andNot(tryOut.du);
        BitSet catchDu = (BitSet) state.du.clone();
        catchDu.andNot(assignedInTry);
        BitSet allDu = (BitSet) catchDu.clone();
        InitState merged = tryOut;
        for (TypedExpr.TypedCatch cc : tryExpr.catches()) {
            InitState catchIn =
                    new InitState((BitSet) state.da.clone(), (BitSet) catchDu.clone(), false);
            InitState catchOut =
                    walkExpr(
                            decl,
                            fm,
                            cc.body(),
                            catchIn,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            allDu.and(catchOut.du);
            if (cc.body().type() == Type.NOTHING) {
                catchOut = new InitState(catchOut.da, catchOut.du, true);
            }
            merged = flow.joinNullable(merged, catchOut);
        }
        if (tryExpr.finallyBody() != null) {
            InitState finallyIn =
                    new InitState((BitSet) state.da.clone(), (BitSet) allDu.clone(), false);
            InitState finallyOut =
                    walkExpr(
                            decl,
                            fm,
                            tryExpr.finallyBody(),
                            finallyIn,
                            loopDepth,
                            inClosure,
                            thisUsedBeforeAll,
                            defFinalSafe);
            if (tryExpr.finallyBody().type() == Type.NOTHING) {
                return new InitState(finallyOut.da, finallyOut.du, true);
            }
            BitSet postDa = (BitSet) merged.da.clone();
            postDa.or(finallyOut.da);
            BitSet postDu = (BitSet) merged.du.clone();
            postDu.and(finallyOut.du);
            merged = new InitState(postDa, postDu, merged.unreachable || finallyOut.unreachable);
        }
        return merged;
    }

    private static boolean lambdaContainsThis(TypedProgramTree tree, int callableId) {
        TypedCallable c = tree.callable(callableId);
        if (c == null) {
            return false;
        }
        for (TypedParam p : c.params()) {
            if (containsThisReference(tree, p.defaultValue())) {
                return true;
            }
        }
        return containsThisReference(tree, c.body());
    }

    private static boolean containsThisReference(TypedProgramTree tree, TypedExpr expr) {
        if (expr == null || expr instanceof TypedExpr.TypeDeclExpr) {
            return false;
        }
        if (expr instanceof TypedExpr.ThisRef) {
            return true;
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            return lambdaContainsThis(tree, lam.callableId());
        }
        boolean[] found = {false};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (!found[0] && containsThisReference(tree, child)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }
}
