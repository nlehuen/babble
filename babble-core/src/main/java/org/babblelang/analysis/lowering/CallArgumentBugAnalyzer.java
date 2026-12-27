package org.babblelang.analysis.lowering;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;

/**
 * AST-free call-argument permutation and constructor-chaining bug analyzer over {@link
 * TypedProgramTree} ({@code BIP066-I5}):
 *
 * <ul>
 *   <li>{@code W0023} ({@code ArgumentSelectionDefectChecker}): positional arguments at a Babble
 *       call or constructor invocation permute the target formal parameter names (for example
 *       passing {@code (height, width)} to {@code (width, height)}).
 *   <li>{@code W0023} ({@code ChainingConstructorIgnoresParameter}): a secondary {@code init}
 *       constructor delegating via {@code this(...)} declares a parameter matching a target
 *       parameter or class field name and silently ignores it.
 * </ul>
 */
public final class CallArgumentBugAnalyzer {
    private static final Set<String> SYMMETRIC_PAIR_NAMES =
            Set.of("lhs", "rhs", "left", "right", "first", "second", "other", "that");

    private record FormalSlot(String name, boolean keywordOnly, boolean rest) {}

    private final TypedProgramTree tree;
    private final String sourceName;
    private final Consumer<Diagnostic> emitWarning;
    private final Set<Integer> visitedNodes = new HashSet<>();
    private final Set<BindingId> ignoredChainingParams = new HashSet<>();
    private int currentCallableId = -1;
    private int literallyDepth;

    private CallArgumentBugAnalyzer(
            TypedProgramTree tree, String sourceName, Consumer<Diagnostic> emitWarning) {
        this.tree = tree;
        this.sourceName = sourceName;
        this.emitWarning = emitWarning;
    }

    /**
     * Runs {@code W0023} checks over {@code tree} and returns the set of chaining-constructor
     * parameter {@link BindingId}s already diagnosed so {@link UnusedDeclarationAnalyzer} does not
     * emit duplicate {@code W0016} warnings on the same parameter.
     */
    public static Set<BindingId> analyze(
            TypedProgramTree tree, String sourceName, Consumer<Diagnostic> emitWarning) {
        if (tree == null) {
            return Set.of();
        }
        CallArgumentBugAnalyzer analyzer =
                new CallArgumentBugAnalyzer(tree, sourceName, emitWarning);
        analyzer.run();
        return analyzer.ignoredChainingParams;
    }

    private void run() {
        checkChainingConstructors();
        for (TypedExpr stmt : tree.topLevelStatements()) {
            walkExpr(stmt);
        }
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile()) {
                continue;
            }
            for (TypedExpr s : td.bodyStatements()) {
                walkExpr(s);
            }
            for (TypedExpr s : td.staticStatements()) {
                walkExpr(s);
            }
            for (TypedFieldDecl f : td.fields()) {
                if (!f.isMethod() && !f.isOverload()) {
                    walkExpr(f.initializer());
                }
            }
            for (TypedFieldDecl sf : td.staticFields()) {
                if (!sf.isMethod() && !sf.isOverload()) {
                    walkExpr(sf.initializer());
                }
            }
            for (TypedTypeDecl.TypedEnumConstant ec : td.enumConstants()) {
                walkExpr(ec.initExpr());
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            int prevCid = currentCallableId;
            currentCallableId = c.id();
            try {
                for (TypedParam p : c.params()) {
                    walkExpr(p.defaultValue());
                }
                walkExpr(c.body());
            } finally {
                currentCallableId = prevCid;
            }
        }
    }

    // ----------------------------------------------------------------
    // ChainingConstructorIgnoresParameter

    private void checkChainingConstructors() {
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile() || td.isInterface()) {
                continue;
            }
            Set<String> fieldNames = new HashSet<>();
            for (TypedFieldDecl f : td.fields()) {
                if (!f.isMethod() && !f.isOverload()) {
                    fieldNames.add(f.name());
                }
            }
            for (TypedCallable ctor : td.inits()) {
                if (!ctor.inFile()
                        || ctor.kind() != TypedCallable.CallableKind.SECONDARY_CTOR
                        || ctor.body() == null
                        || ctor.params().isEmpty()) {
                    continue;
                }
                TypedExpr.CallBabble delegateCall = findDelegatingThisCall(ctor.body());
                if (delegateCall == null) {
                    continue;
                }
                TypedCallable targetCtor = findCtorByIndex(td, delegateCall.delegatedCtorIndex());
                Set<String> targetParamNames = new HashSet<>();
                if (targetCtor != null) {
                    for (TypedParam tp : targetCtor.params()) {
                        targetParamNames.add(tp.name());
                    }
                }
                Set<BindingId> referenced = new HashSet<>();
                collectReferencedBindings(ctor.body(), referenced, new HashSet<>());
                for (TypedParam p : ctor.params()) {
                    collectReferencedBindings(p.defaultValue(), referenced, new HashSet<>());
                }
                for (TypedParam p : ctor.params()) {
                    if (p.binding() == null
                            || isOptedOut(p.name())
                            || referenced.contains(p.binding())) {
                        continue;
                    }
                    if (!targetParamNames.contains(p.name()) && !fieldNames.contains(p.name())) {
                        continue;
                    }
                    SourceSpan sp = resolveSpan(p.span());
                    if (!sp.hasLocation()) {
                        continue;
                    }
                    ignoredChainingParams.add(p.binding());
                    emitWarning.accept(
                            Diagnostic.warning(
                                            DiagnosticCode.W0023,
                                            "Chaining constructor parameter '"
                                                    + p.name()
                                                    + "' matches target '"
                                                    + p.name()
                                                    + "' but is ignored by 'this(...)'",
                                            sp)
                                    .primaryLabel("parameter is never forwarded to 'this(...)'")
                                    .help(
                                            "forward '"
                                                    + p.name()
                                                    + "' to 'this(...)' or rename it to '_"
                                                    + p.name()
                                                    + "' if intentionally ignored")
                                    .build());
                }
            }
        }
    }

    private static TypedExpr.CallBabble findDelegatingThisCall(TypedExpr body) {
        if (body instanceof TypedExpr.CallBabble cb && cb.isDelegatingThis()) {
            return cb;
        }
        if (body instanceof TypedExpr.Block blk && !blk.statements().isEmpty()) {
            TypedExpr first = blk.statements().get(0);
            if (first instanceof TypedExpr.CallBabble cb && cb.isDelegatingThis()) {
                return cb;
            }
        }
        return null;
    }

    private static TypedCallable findCtorByIndex(TypedTypeDecl td, int ctorIndex) {
        for (TypedCallable c : td.inits()) {
            if (c.ctorIndex() == ctorIndex) {
                return c;
            }
        }
        return null;
    }

    private static void collectReferencedBindings(
            TypedExpr expr, Set<BindingId> out, Set<Integer> seen) {
        if (expr == null || !seen.add(expr.nodeId())) {
            return;
        }
        if (expr instanceof TypedExpr.VarRef vr && vr.binding() != null) {
            out.add(vr.binding());
        } else if (expr instanceof TypedExpr.Assign as && as.binding() != null) {
            out.add(as.binding());
        }
        TypedTreeWalk.forEachChild(expr, child -> collectReferencedBindings(child, out, seen));
    }

    // ----------------------------------------------------------------
    // ArgumentSelectionDefectChecker

    private void walkExpr(TypedExpr expr) {
        if (expr == null || !visitedNodes.add(expr.nodeId())) {
            return;
        }
        if (expr instanceof TypedExpr.Literally lit) {
            literallyDepth++;
            try {
                walkExpr(lit.body());
            } finally {
                literallyDepth--;
            }
            return;
        }
        if (literallyDepth == 0) {
            switch (expr) {
                case TypedExpr.CallBabble cb -> {
                    if (cb.targetCallableId() != currentCallableId && !cb.isSelfTailCandidate()) {
                        checkCallSite(resolveBabbleCallFormals(cb), cb.args(), cb.span());
                    }
                }
                case TypedExpr.CallMethod cm -> {
                    if (cm.targetCallableId() != currentCallableId) {
                        checkCallSite(resolveMethodCallFormals(cm), cm.args(), cm.span());
                    }
                }
                case TypedExpr.NewBabble nb ->
                        checkCallSite(resolveNewBabbleFormals(nb), nb.args(), nb.span());
                case TypedExpr.InvokeValue iv -> {
                    if (!(iv.calleeExpr() instanceof TypedExpr.RecurseRef)) {
                        Type calleeType = iv.calleeExpr() != null ? iv.calleeExpr().type() : null;
                        if (calleeType instanceof FunctionType fn) {
                            checkCallSite(fromFunctionType(fn), iv.args(), iv.span());
                        }
                    }
                }
                default -> {}
            }
        }
        TypedTreeWalk.forEachChild(expr, this::walkExpr);
    }

    private List<FormalSlot> resolveBabbleCallFormals(TypedExpr.CallBabble cb) {
        if (cb.isDelegatingThis() && cb.ownerTypeDeclId() > 0) {
            TypedTypeDecl owner = tree.typeDecl(cb.ownerTypeDeclId());
            if (owner != null) {
                TypedCallable target = findCtorByIndex(owner, cb.delegatedCtorIndex());
                if (target != null) {
                    return fromTypedParams(target.params());
                }
            }
        }
        if (cb.targetCallableId() > 0) {
            TypedCallable target = tree.callable(cb.targetCallableId());
            if (target != null) {
                return fromTypedParams(target.params());
            }
        }
        if (cb.calleeExpr() != null && cb.calleeExpr().type() instanceof FunctionType fn) {
            return fromFunctionType(fn);
        }
        return List.of();
    }

    private List<FormalSlot> resolveMethodCallFormals(TypedExpr.CallMethod cm) {
        if (cm.targetCallableId() > 0) {
            TypedCallable target = tree.callable(cm.targetCallableId());
            if (target != null) {
                return fromTypedParams(target.params());
            }
        }
        if (cm.calleeType() instanceof FunctionType fn) {
            return fromFunctionType(fn);
        }
        return List.of();
    }

    private List<FormalSlot> resolveNewBabbleFormals(TypedExpr.NewBabble nb) {
        if (nb.typeDeclId() > 0) {
            TypedTypeDecl td = tree.typeDecl(nb.typeDeclId());
            if (td != null) {
                TypedCallable ctor = findCtorByIndex(td, nb.ctorIndex());
                if (ctor != null) {
                    return fromTypedParams(ctor.params());
                }
            }
        }
        TypeDescriptor desc = nb.typeDescriptor();
        if (desc != null && nb.ctorIndex() < desc.constructors.size()) {
            TypeDescriptor.Constructor c = desc.constructors.get(nb.ctorIndex());
            List<FormalSlot> out = new ArrayList<>(c.parameters.size());
            for (int i = 0; i < c.parameters.size(); i++) {
                out.add(
                        new FormalSlot(
                                c.parameters.get(i),
                                c.keywordOnlyStart >= 0 && i >= c.keywordOnlyStart,
                                i == c.restIndex));
            }
            return out;
        }
        return List.of();
    }

    private static List<FormalSlot> fromTypedParams(List<TypedParam> params) {
        List<FormalSlot> out = new ArrayList<>(params.size());
        for (TypedParam p : params) {
            out.add(new FormalSlot(p.name(), p.isKeywordOnly(), p.isRest()));
        }
        return out;
    }

    private static List<FormalSlot> fromFunctionType(FunctionType fn) {
        List<FormalSlot> out = new ArrayList<>(fn.parameters().size());
        for (CallableParam p : fn.parameters()) {
            if (isSyntheticParamName(p.name())) {
                return List.of();
            }
            out.add(new FormalSlot(p.name(), p.keywordOnly(), p.isAnyRest()));
        }
        return out;
    }

    private static boolean isSyntheticParamName(String name) {
        if (name == null || name.length() < 2 || name.charAt(0) != 'p') {
            return false;
        }
        for (int i = 1; i < name.length(); i++) {
            if (!Character.isDigit(name.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private void checkCallSite(
            List<FormalSlot> formals, List<TypedExpr.CallArg> args, SourceSpan callSpan) {
        if (formals.size() < 2 || args.size() < 2) {
            return;
        }
        List<String> paramNames = new ArrayList<>();
        List<String> argNames = new ArrayList<>();
        for (int i = 0; i < args.size() && i < formals.size(); i++) {
            TypedExpr.CallArg arg = args.get(i);
            FormalSlot formal = formals.get(i);
            if (arg.namedParam() != null
                    || arg.isSpread()
                    || formal.keywordOnly()
                    || formal.rest()) {
                break;
            }
            paramNames.add(cleanLeadingUnderscore(formal.name()));
            argNames.add(extractArgumentLabel(arg.expr()));
        }
        int n = paramNames.size();
        if (n < 2) {
            return;
        }
        for (int i = 0; i < n; i++) {
            String pI = paramNames.get(i);
            String aI = argNames.get(i);
            if (!isEligibleIdentifier(pI) || !isEligibleIdentifier(aI)) {
                continue;
            }
            for (int j = i + 1; j < n; j++) {
                String pJ = paramNames.get(j);
                String aJ = argNames.get(j);
                if (!isEligibleIdentifier(pJ)
                        || !isEligibleIdentifier(aJ)
                        || pI.equalsIgnoreCase(pJ)
                        || aI.equalsIgnoreCase(aJ)) {
                    continue;
                }
                if (matchesIdentifier(aI, pJ)
                        && matchesIdentifier(aJ, pI)
                        && !matchesIdentifier(aI, pI)
                        && !matchesIdentifier(aJ, pJ)) {
                    SourceSpan sp = resolveSpan(callSpan);
                    if (sp.hasLocation()) {
                        emitWarning.accept(
                                Diagnostic.warning(
                                                DiagnosticCode.W0023,
                                                "Arguments '"
                                                        + aI
                                                        + "' and '"
                                                        + aJ
                                                        + "' appear swapped for parameters '"
                                                        + pI
                                                        + "' and '"
                                                        + pJ
                                                        + "'",
                                                sp)
                                        .primaryLabel(
                                                "'"
                                                        + aI
                                                        + "' passed to '"
                                                        + pI
                                                        + "' and '"
                                                        + aJ
                                                        + "' passed to '"
                                                        + pJ
                                                        + "'")
                                        .help(
                                                "reorder the arguments or pass them by name ('"
                                                        + pI
                                                        + ": ..., "
                                                        + pJ
                                                        + ": ...')")
                                        .build());
                    }
                    return;
                }
            }
        }
    }

    private static boolean isEligibleIdentifier(String name) {
        if (name == null || name.length() < 3) {
            return false;
        }
        return !SYMMETRIC_PAIR_NAMES.contains(name.toLowerCase(Locale.ROOT));
    }

    private static boolean matchesIdentifier(String arg, String param) {
        if (arg.equalsIgnoreCase(param)) {
            return true;
        }
        String aLow = arg.toLowerCase(Locale.ROOT);
        String pLow = param.toLowerCase(Locale.ROOT);
        int minLen = Math.min(aLow.length(), pLow.length());
        if (minLen < 4) {
            return false;
        }
        return aLow.endsWith(pLow) || pLow.endsWith(aLow);
    }

    private static String extractArgumentLabel(TypedExpr expr) {
        TypedExpr cur = expr;
        while (true) {
            if (cur instanceof TypedExpr.Widen w) {
                cur = w.expr();
            } else if (cur instanceof TypedExpr.NonNullAssert nna) {
                cur = nna.expr();
            } else if (cur instanceof TypedExpr.Block b && b.statements().size() == 1) {
                cur = b.statements().get(0);
            } else {
                break;
            }
        }
        if (cur == null) {
            return null;
        }
        return switch (cur) {
            case TypedExpr.VarRef vr -> cleanLeadingUnderscore(vr.name());
            case TypedExpr.FieldRead fr -> cleanLeadingUnderscore(fr.fieldName());
            case TypedExpr.JavaFieldRead jfr -> cleanLeadingUnderscore(jfr.fieldName());
            case TypedExpr.CallMethod cm ->
                    cm.args().isEmpty() ? stripGetterPrefix(cm.methodName()) : null;
            case TypedExpr.CallJava cj ->
                    cj.hasReceiverSelector() && cj.args().isEmpty() && cj.member() != null
                            ? stripGetterPrefix(cj.member().name())
                            : null;
            default -> null;
        };
    }

    private static String stripGetterPrefix(String methodName) {
        if (methodName != null
                && methodName.length() > 3
                && methodName.startsWith("get")
                && Character.isUpperCase(methodName.charAt(3))) {
            return methodName.substring(3);
        }
        return cleanLeadingUnderscore(methodName);
    }

    private static String cleanLeadingUnderscore(String name) {
        if (name == null) {
            return null;
        }
        int idx = 0;
        while (idx < name.length() && name.charAt(idx) == '_') {
            idx++;
        }
        return idx < name.length() ? name.substring(idx) : null;
    }

    private static boolean isOptedOut(String name) {
        return name == null || name.isEmpty() || name.startsWith("_");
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
