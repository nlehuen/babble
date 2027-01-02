package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AlgebraicTermExtractor;
import org.babblelang.analysis.effects.EffectChecker;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomDisproof;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;
import org.babblelang.ast.AstWalk;
import org.babblelang.effects.Effect;

/**
 * AST syntax adapter for effect prefixes, parameter modifiers, {@code calling(...)} clauses, and
 * {@code axiom} declarations owned by {@link TypeChecker} ({@code BIP027-I3}, decoupled from {@link
 * EffectChecker} in {@code BIP053-I1}, {@code BIP015-I4}).
 */
final class EffectModifiers {
    enum ParseContext {
        FUNCTION_LITERAL,
        FUNCTION_TYPE,
        INTERFACE_METHOD,
        INIT
    }

    private final BlockScopes pass;
    private final TypeChecker checker;

    /** BIP019 structured axioms from imports, session, and this file (tier 1). */
    private AxiomData.AxiomTable localAxioms = AxiomData.AxiomTable.EMPTY;

    /** Top-level BIP019 axioms committed when this input belongs to a REPL session. */
    private AxiomData.AxiomTable committedAxioms = AxiomData.AxiomTable.EMPTY;

    /** Exported BIP019 axioms published on {@link ModuleInterface}. */
    private AxiomData.AxiomTable exportedAxioms = AxiomData.AxiomTable.EMPTY;

    private record PendingAxiomDiag(String message, AstNode at) {}

    /** Diagnostics recorded while pre-parsing {@code axiomExpressions} before inference. */
    private final List<PendingAxiomDiag> pendingAxiomDiags = new ArrayList<>();

    private final Map<AstExpr.Fn, EffectChecker.ParsedPrefix> fnPrefixes = new IdentityHashMap<>();
    private final Map<AstExpr.Init, EffectChecker.ParsedPrefix> initPrefixes =
            new IdentityHashMap<>();
    private final Map<AstNode, EffectChecker.ParamMods> paramModsMap = new IdentityHashMap<>();
    private final Set<AstNode> validatedTypeTrees =
            Collections.newSetFromMap(new IdentityHashMap<>());

    EffectModifiers(BlockScopes pass, TypeChecker checker) {
        this.pass = pass;
        this.checker = checker;
        for (ModuleInterface module : pass.modules.values()) {
            localAxioms = localAxioms.mergeOver(module.exportedAxioms());
        }
        if (pass.preludeAtoms != null) {
            localAxioms = localAxioms.mergeOver(pass.preludeAtoms.exportedAxioms());
        }
        if (pass.session != null) {
            localAxioms = localAxioms.mergeOver(pass.session.axioms);
        }
        collectAxiomExpressions();
    }

    AxiomData.AxiomTable localAxioms() {
        return localAxioms;
    }

    AxiomData.AxiomTable exportedAxioms() {
        return exportedAxioms;
    }

    AxiomData.AxiomTable committedAxioms() {
        return committedAxioms;
    }

    // ================================================================ 1. Parsing Modifiers

    boolean isCompletelyUntyped(AstExpr.Fn fn) {
        if (fn.effects() != null || fn.returnType() != null) {
            return false;
        }
        if (isExportOrInterfaceMethod(fn)) {
            return false;
        }
        List<AstExpr.Param> params = fn.params();
        for (AstExpr.Param param : params) {
            if (param.type() != null) {
                return false;
            }
        }
        // A named `def f = fn () -> (...)` has zero untyped parameters (it simply omits the
        // void/null return type); treat it as a normal typed function (pure by default per
        // BIP016-D3), while anonymous inline lambdas and functions with untyped parameters infer
        // effects.
        if (params.isEmpty() && isNamedDefRhs(fn)) {
            return false;
        }
        return true;
    }

    private AstNode climbDefValueWrappers(AstNode fn) {
        AstNode cur = fn;
        while (true) {
            AstNode p = checker.parent(cur);
            if (p instanceof AstExpr.Block blk && blk.expressions().size() == 1) {
                cur = blk;
            } else if (p instanceof AstExpr.Overload ov) {
                cur = ov;
            } else {
                return cur;
            }
        }
    }

    boolean isNamedDefRhs(AstExpr.Fn fn) {
        AstNode cur = climbDefValueWrappers(fn);
        return checker.parent(cur) instanceof AstExpr.Def def && ScopeAnalysis.isDefValue(def, cur);
    }

    boolean isInterfaceDefault(AstExpr.Fn fn) {
        AstNode cur = climbDefValueWrappers(fn);
        if (checker.parent(cur) instanceof AstExpr.Def def && ScopeAnalysis.isDefValue(def, cur)) {
            LoweringTargets.DefTarget target = pass.analysis.lowering().defTarget(def);
            return target != null && target.kind() == LoweringTargets.DefKind.DEFAULT;
        }
        return false;
    }

    boolean isExportOrInterfaceMethod(AstExpr.Fn fn) {
        if (isInterfaceDefault(fn)) {
            return true;
        }
        AstNode cur = climbDefValueWrappers(fn);
        return checker.parent(cur) instanceof AstExpr.Def def
                && ScopeAnalysis.isDefValue(def, cur)
                && checker.callableTyper.isExported(def);
    }

    EffectChecker.ParsedPrefix parseFunctionPrefix(AstExpr.Fn ctx, boolean reportErrors) {
        if (!reportErrors) {
            EffectChecker.ParsedPrefix cached = fnPrefixes.get(ctx);
            if (cached != null) {
                return cached;
            }
        }
        boolean untyped = isCompletelyUntyped(ctx);
        boolean hasThis = canReferenceThis(checker.scopeOf(ctx));
        boolean hasMutParam = false;
        boolean hasAnyParamMod = false;
        for (AstExpr.Param param : ctx.params()) {
            EffectChecker.ParamMods pm = parseParamMods(param, reportErrors);
            hasMutParam |= pm.mut();
            hasAnyParamMod |= pm.mut() || pm.shared() || pm.unique();
        }
        if (untyped) {
            if (checker.inFile(ctx)) {
                fnPrefixes.put(ctx, EffectChecker.ParsedPrefix.EMPTY);
            }
            return EffectChecker.ParsedPrefix.EMPTY;
        }
        AstType.CapPrefix retCap = ScopeAnalysis.capPrefixOf(ctx.returnType());
        EffectChecker.ParsedPrefix parsed =
                parseWords(
                        ctx.effects() != null ? effectPrefixTokens(ctx.effects()) : List.of(),
                        ParseContext.FUNCTION_LITERAL,
                        hasThis,
                        hasMutParam,
                        hasAnyParamMod,
                        retCap != null && retCap.isUnique(),
                        ctx,
                        reportErrors);
        if (reportErrors) {
            if (parsed.axiom() && !pass.hostEffects.allowAxioms()) {
                checker.effectDiagnostic("axiom declarations are disabled on this engine", ctx);
            }
        }
        if (checker.inFile(ctx)) {
            fnPrefixes.put(ctx, parsed);
        }
        return parsed;
    }

    EffectChecker.ParsedPrefix parseInitPrefix(
            AstExpr.Init ctx, boolean isValue, boolean reportErrors) {
        if (!reportErrors) {
            EffectChecker.ParsedPrefix cached = initPrefixes.get(ctx);
            if (cached != null) {
                return cached;
            }
        }
        boolean hasMutParam = false;
        boolean hasAnyParamMod = false;
        if (ctx.hasParams()) {
            for (AstExpr.Param param : ctx.params()) {
                EffectChecker.ParamMods pm = parseParamMods(param, reportErrors);
                hasMutParam |= pm.mut();
                hasAnyParamMod |= pm.mut() || pm.shared() || pm.unique();
            }
        }
        List<AstExpr.WordToken> words =
                ctx.effects() != null ? effectPrefixTokens(ctx.effects()) : List.of();
        EffectChecker.ParsedPrefix parsed =
                parseWords(
                        words,
                        ParseContext.INIT,
                        true,
                        hasMutParam,
                        hasAnyParamMod,
                        false,
                        ctx,
                        reportErrors);
        if (reportErrors) {
            if (parsed.mutThis()) {
                checker.effectDiagnostic(
                        "mut is not allowed on init: constructing this is always allowed", ctx);
            }
            if (isValue && parsed.io()) {
                checker.effectDiagnostic("Record init cannot be io", ctx);
            }
            if (isValue && parsed.explicitVolatile()) {
                checker.effectDiagnostic("Record init cannot be volatile", ctx);
            }
        }
        if (checker.inFile(ctx)) {
            initPrefixes.put(ctx, parsed);
        }
        return parsed;
    }

    static List<AstExpr.WordToken> effectPrefixTokens(AstExpr.EffectPrefix prefix) {
        if (prefix == null) {
            return List.of();
        }
        List<AstExpr.WordToken> tokens = new ArrayList<>();
        if (prefix.axiomToken() != null) {
            tokens.add(prefix.axiomToken());
        }
        if (prefix.mutability() != null) {
            tokens.add(prefix.mutability());
        }
        if (prefix.sharing() != null) {
            tokens.add(prefix.sharing());
        }
        if (prefix.purity() != null) {
            tokens.add(prefix.purity());
        }
        if (prefix.nothrowToken() != null) {
            tokens.add(prefix.nothrowToken());
        }
        if (prefix.threadsafeToken() != null) {
            tokens.add(prefix.threadsafeToken());
        }
        tokens.addAll(prefix.algebraicMods());
        return List.copyOf(tokens);
    }

    EffectChecker.ParsedPrefix parseFunctionTypePrefix(
            AstType.Function ctx, boolean interfaceMethod, boolean reportErrors) {
        boolean report = reportErrors && validatedTypeTrees.add(ctx);
        List<AstExpr.WordToken> words =
                ctx.effects() != null ? effectPrefixTokens(ctx.effects()) : List.of();
        boolean hasMutParam = false;
        boolean hasAnyParamMod = false;
        for (AstType.FnTypeParam param : ctx.params().params()) {
            EffectChecker.ParamMods pm = parseParamMods(param, report);
            hasMutParam |= pm.mut();
            hasAnyParamMod |= pm.mut() || pm.shared() || pm.unique();
        }
        AstType.CapPrefix retCap = ScopeAnalysis.capPrefixOf(ctx.returnType());
        return parseWords(
                words,
                interfaceMethod ? ParseContext.INTERFACE_METHOD : ParseContext.FUNCTION_TYPE,
                interfaceMethod,
                hasMutParam,
                hasAnyParamMod,
                retCap != null && retCap.isUnique(),
                ctx,
                report);
    }

    EffectChecker.ParamMods parseParamMods(AstNode param, boolean reportErrors) {
        if (!reportErrors) {
            EffectChecker.ParamMods cached = paramModsMap.get(param);
            if (cached != null) {
                return cached;
            }
        }
        AstType.CapPrefix cap = ScopeAnalysis.paramCapPrefix(param);
        boolean mut = cap != null && cap.isMut();
        boolean shared = cap != null && cap.isShared();
        boolean unique = cap != null && cap.isUnique();
        EffectChecker.ParamMods mods =
                (mut || shared || unique)
                        ? new EffectChecker.ParamMods(mut, shared, unique)
                        : EffectChecker.ParamMods.NONE;
        if (checker.inFile(param)) {
            paramModsMap.put(param, mods);
        }
        return mods;
    }

    private EffectChecker.ParsedPrefix parseWords(
            List<AstExpr.WordToken> tokens,
            ParseContext kind,
            boolean hasThis,
            boolean hasMutParam,
            boolean hasAnyParamMod,
            boolean hasUniqueReturnType,
            AstNode owner,
            boolean reportErrors) {
        boolean inFunctionType =
                kind == ParseContext.FUNCTION_TYPE || kind == ParseContext.INTERFACE_METHOD;
        EnumSet<Effect> explicitEffects = EnumSet.noneOf(Effect.class);
        boolean explicitPure = false;
        boolean explicitVolatile = false;
        boolean io = false;
        boolean explicitConstThis = false;
        boolean mutThis = false;
        boolean explicitBorrowedThis = false;
        boolean explicitSharedThis = false;
        boolean uniqueReturn = hasUniqueReturnType;
        boolean axiom = false;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < tokens.size(); i++) {
            String word = tokens.get(i).text();
            if (!seen.add(word) && reportErrors) {
                checker.effectDiagnostic("Duplicate effect modifier: " + word, owner);
            }
            switch (word) {
                case "axiom" -> {
                    if (inFunctionType) {
                        if (reportErrors) {
                            checker.effectDiagnostic(
                                    "axiom is not allowed in a function type", owner);
                        }
                    } else if (i > 0 && reportErrors) {
                        checker.effectDiagnostic(
                                "axiom must appear first before effect modifiers", owner);
                    }
                    axiom = true;
                }
                case "pure" -> explicitPure = true;
                case "volatile" -> explicitVolatile = true;
                case "io" -> io = true;
                case "nothrow" -> explicitEffects.add(Effect.NOTHROW);
                case "threadsafe" -> explicitEffects.add(Effect.THREADSAFE);
                case "idempotent" -> explicitEffects.add(Effect.IDEMPOTENT);
                case "commutative" -> explicitEffects.add(Effect.COMMUTATIVE);
                case "associative" -> explicitEffects.add(Effect.ASSOCIATIVE);
                case "monotone" -> explicitEffects.add(Effect.MONOTONE);
                case "injective" -> explicitEffects.add(Effect.INJECTIVE);
                case "unique" -> uniqueReturn = true;
                case "const" -> {
                    if (!hasThis && kind == ParseContext.FUNCTION_LITERAL && reportErrors) {
                        checker.effectDiagnostic(
                                "const on a function requires a receiver (this)", owner);
                    }
                    explicitConstThis = true;
                }
                case "borrowed" -> {
                    if (!hasThis && kind == ParseContext.FUNCTION_LITERAL && reportErrors) {
                        checker.effectDiagnostic(
                                "borrowed on a function requires a receiver (this)", owner);
                    }
                    explicitBorrowedThis = true;
                }
                case "mut" -> {
                    if (!hasThis && kind == ParseContext.FUNCTION_LITERAL && reportErrors) {
                        checker.effectDiagnostic(
                                "mut on a function requires a receiver (this): mark mutated parameters with mut",
                                owner);
                    }
                    mutThis = true;
                }
                case "shared" -> {
                    if (!hasThis && kind == ParseContext.FUNCTION_LITERAL && reportErrors) {
                        checker.effectDiagnostic(
                                "shared on a function requires a receiver (this): mark escaping parameters with shared",
                                owner);
                    }
                    explicitSharedThis = true;
                }
                default -> {
                    if (reportErrors) {
                        checker.effectDiagnostic("Unknown effect modifier: " + word, owner);
                    }
                }
            }
        }
        if (reportErrors) {
            if (explicitConstThis && mutThis) {
                checker.effectDiagnostic("const and mut cannot be combined", owner);
            }
            if (explicitBorrowedThis && explicitSharedThis) {
                checker.effectDiagnostic("borrowed and shared cannot be combined", owner);
            }
            if (explicitPure && !axiom) {
                checker.effectDiagnostic(
                        "pure is the default on functions: only use pure with axiom", owner);
            }
            if (axiom && io) {
                checker.effectDiagnostic("axiom and io cannot be combined", owner);
            }
            if (io && explicitVolatile) {
                checker.effectDiagnostic("io already implies volatile: use io alone", owner);
            }
            if (io && explicitPure) {
                checker.effectDiagnostic("io and pure cannot be combined", owner);
            }
            if (explicitPure && explicitVolatile) {
                checker.effectDiagnostic("pure and volatile cannot be combined", owner);
            }
            if (explicitPure && (mutThis || hasMutParam)) {
                checker.effectDiagnostic(
                        "pure and mut are mutually exclusive: use mut (or volatile mut)", owner);
            }
            if (axiom
                    && !explicitPure
                    && !explicitVolatile
                    && explicitEffects.isEmpty()
                    && !mutThis
                    && !explicitSharedThis
                    && !uniqueReturn
                    && !hasAnyParamMod) {
                checker.effectDiagnostic("axiom requires at least one effect modifier", owner);
            }
        }

        EnumSet<Effect> effects = EnumSet.copyOf(explicitEffects);
        boolean anyMut = mutThis || hasMutParam;
        boolean hasExplicitWords = !tokens.isEmpty() || hasUniqueReturnType;
        if (axiom) {
            if (explicitPure && !anyMut) {
                effects.add(Effect.PURE);
                effects.add(Effect.HERMETIC);
                effects.add(Effect.DETERMINISTIC);
            } else if (explicitVolatile) {
                effects.add(Effect.HERMETIC);
                if (!anyMut) {
                    effects.add(Effect.PURE);
                }
            } else if (anyMut) {
                effects.add(Effect.HERMETIC);
                effects.add(Effect.DETERMINISTIC);
            }
            boolean borrowThis = !explicitSharedThis;
            return new EffectChecker.ParsedPrefix(
                    effects,
                    mutThis,
                    borrowThis,
                    explicitSharedThis,
                    uniqueReturn,
                    true,
                    false,
                    explicitVolatile,
                    true);
        }

        // Typed function literal, function type, or interface method: pure & deterministic &
        // borrowed by default (BIP016-D3, D4)!
        if (io) {
            effects.remove(Effect.PURE);
            effects.remove(Effect.HERMETIC);
            effects.remove(Effect.DETERMINISTIC);
        } else if (explicitVolatile) {
            effects.add(Effect.HERMETIC);
            effects.remove(Effect.DETERMINISTIC);
            if (!anyMut) {
                effects.add(Effect.PURE);
            }
        } else {
            effects.add(Effect.HERMETIC);
            effects.add(Effect.DETERMINISTIC);
            if (!anyMut) {
                effects.add(Effect.PURE);
                if ((kind == ParseContext.INTERFACE_METHOD
                                || (kind == ParseContext.FUNCTION_LITERAL
                                        && owner instanceof AstExpr.Fn fl
                                        && isInterfaceDefault(fl)))
                        && isParallelInterfaceMethod(owner)) {
                    effects.add(Effect.THREADSAFE);
                }
            }
        }
        boolean borrowThis = !explicitSharedThis;
        return new EffectChecker.ParsedPrefix(
                effects,
                mutThis,
                borrowThis,
                explicitSharedThis,
                uniqueReturn,
                false,
                io,
                !io && explicitVolatile,
                hasExplicitWords);
    }

    private boolean isParallelInterfaceMethod(AstNode owner) {
        for (ScopeNode s = checker.scopeOf(owner); s != null; s = s.parent) {
            if (s.kind == ScopeNode.Kind.INTERFACE_BODY && s.type != null) {
                return s.type.descriptor.requiresSendTransitive()
                        || s.type.descriptor.requiresSyncTransitive();
            }
            if (s.kind == ScopeNode.Kind.CLASS_BODY) {
                return false;
            }
        }
        return false;
    }

    static boolean canReferenceThis(ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            if (s.kind == ScopeNode.Kind.FUNCTION && s.memberOf != null) {
                return !s.staticMethod;
            }
            if (s.kind == ScopeNode.Kind.CLASS_BODY
                    || s.kind == ScopeNode.Kind.INTERFACE_BODY
                    || s.kind == ScopeNode.Kind.INIT_BLOCK
                    || s.kind == ScopeNode.Kind.INIT_BODY) {
                return true;
            }
            if (s.kind == ScopeNode.Kind.STATIC_BODY) {
                return false;
            }
        }
        return false;
    }

    // ================================================================ 3. Pre-pass: Axiom & IO
    // Collection

    void collectAxiomExpressions() {
        if (pass.axiomExpressions.isEmpty()) {
            return;
        }
        AxiomData.Builder localBuilder = new AxiomData.Builder();
        AxiomData.Builder committedBuilder = new AxiomData.Builder();
        AxiomData.Builder exportedBuilder = new AxiomData.Builder();
        AxiomParser.ErrorSink sink =
                (msg, at) -> pendingAxiomDiags.add(new PendingAxiomDiag(msg, at));

        for (BlockScopes.PendingAxiomExpr pending : pass.axiomExpressions) {
            AstExpr.Axiom ctx = pending.ctx();
            ScopeNode scope = pending.scope();
            if (!pass.hostEffects.allowAxioms()) {
                sink.report("axiom declarations are disabled on this engine", ctx);
                continue;
            }
            if (AxiomParser.isWasmImportAxiom(ctx)) {
                continue;
            }
            AxiomParser.ClassResolver resolver = path -> resolveAxiomClassPath(path, scope);
            AxiomParser.ParsedAxiom parsed = AxiomParser.parse(ctx, resolver, false, sink);
            if (parsed == null || !parsed.isJava()) {
                continue;
            }
            if (parsed.classAxiom() != null) {
                if (localBuilder.hasClassAxiom(parsed.classAxiom().targetClass())) {
                    sink.report(
                            "Duplicate axiom for class: "
                                    + parsed.classAxiom().targetClass().getName(),
                            ctx);
                    continue;
                }
                boolean conflict = false;
                AxiomData.Builder selfCheck = new AxiomData.Builder();
                for (AxiomData.MemberAxiom m : parsed.classAxiom().members()) {
                    if (localBuilder.hasMemberConflict(m) || selfCheck.hasMemberConflict(m)) {
                        sink.report(
                                "Duplicate axiom for member: "
                                        + m.ownerClass().getName()
                                        + "."
                                        + m.name(),
                                ctx);
                        conflict = true;
                    } else {
                        selfCheck.addMemberAxiom(m);
                    }
                }
                if (conflict) {
                    continue;
                }
                rejectIfDisproved(parsed.classAxiom(), ctx, sink);
                for (AxiomData.MemberAxiom m : parsed.classAxiom().members()) {
                    rejectIfDisproved(m, ctx, sink);
                }
                localBuilder.addClassAxiom(parsed.classAxiom());
                if (scope.kind == ScopeNode.Kind.FILE) {
                    committedBuilder.addClassAxiom(parsed.classAxiom());
                }
                if (ctx.isExport()) {
                    exportedBuilder.addClassAxiom(parsed.classAxiom());
                }
            } else if (parsed.memberAxiom() != null) {
                AxiomData.MemberAxiom m = parsed.memberAxiom();
                if (localBuilder.hasMemberConflict(m)) {
                    sink.report(
                            "Duplicate axiom for member: "
                                    + m.ownerClass().getName()
                                    + "."
                                    + m.name(),
                            ctx);
                    continue;
                }
                rejectIfDisproved(m, ctx, sink);
                localBuilder.addMemberAxiom(m);
                if (scope.kind == ScopeNode.Kind.FILE) {
                    committedBuilder.addMemberAxiom(m);
                }
                if (ctx.isExport()) {
                    exportedBuilder.addMemberAxiom(m);
                }
            }
        }
        AxiomData.AxiomTable fileTable = localBuilder.build();
        if (!fileTable.isEmpty()) {
            localAxioms = localAxioms.mergeOver(fileTable);
        }
        committedAxioms = committedBuilder.build();
        exportedAxioms = exportedBuilder.build();
    }

    /** Reports the facts of {@code axiom} that the bytecode disproves ({@code BIP054-D5}). */
    private void rejectIfDisproved(
            AxiomData.ClassAxiom axiom, AstNode at, AxiomParser.ErrorSink sink) {
        if (pass.hostEffects.bytecodeEffectAnalysis()) {
            for (String message :
                    AxiomDisproof.checkClass(
                            axiom,
                            pass.hostEffects.axiomRegistry(),
                            pass.hostEffects.classLoader())) {
                sink.report(message, at);
            }
        }
    }

    /** Reports the facts of {@code axiom} that the bytecode disproves ({@code BIP054-D5}). */
    private void rejectIfDisproved(
            AxiomData.MemberAxiom axiom, AstNode at, AxiomParser.ErrorSink sink) {
        if (pass.hostEffects.bytecodeEffectAnalysis()) {
            for (String message :
                    AxiomDisproof.check(
                            axiom,
                            pass.hostEffects.axiomRegistry(),
                            pass.hostEffects.classLoader())) {
                sink.report(message, at);
            }
        }
    }

    private Class<?> resolveAxiomClassPath(List<String> path, ScopeNode scope) {
        ClassLoader loader = pass.hostEffects.classLoader();
        Class<?> direct = JavaTypeBridge.loadClass(String.join(".", path), loader);
        if (direct != null) {
            return direct;
        }
        Object resolved = TypeChecker.resolveName(null, path.getFirst(), scope);
        if (resolved instanceof AstExpr.Def def && def.value() != null) {
            String pkg = importedJavaPackageName(def.value());
            if (pkg != null) {
                String joined =
                        path.size() == 1
                                ? pkg
                                : pkg + "." + String.join(".", path.subList(1, path.size()));
                return JavaTypeBridge.loadClass(joined, loader);
            }
            List<String> selectorPath = staticSelectorPath(def.value());
            if (selectorPath != null) {
                List<String> full = new ArrayList<>(selectorPath);
                full.addAll(path.subList(1, path.size()));
                return JavaTypeBridge.loadClass(String.join(".", full), loader);
            }
        }
        return null;
    }

    private static String importedJavaPackageName(AstExpr expr) {
        if (expr instanceof AstExpr.Call call
                && call.callee() instanceof AstExpr.Ident id
                && ("import".equals(id.name()) || "importe".equals(id.name()))
                && call.args().size() == 1
                && call.args().getFirst().value() instanceof AstExpr.StringLit str) {
            String name = str.value();
            return org.babblelang.runtime.jvm.Module.isBabbleModulePath(name) ? null : name;
        }
        return null;
    }

    private static List<String> staticSelectorPath(AstExpr expr) {
        if (expr instanceof AstExpr.Ident id) {
            return List.of(id.name());
        }
        if (expr instanceof AstExpr.Select sel) {
            List<String> prefix = staticSelectorPath(sel.target());
            if (prefix == null) {
                return null;
            }
            List<String> out = new ArrayList<>(prefix);
            out.add(sel.member());
            return out;
        }
        return null;
    }

    void collectDeclarations(AstFile file) {
        // 0. Report any diagnostics discovered while parsing BIP019 axiomExpressions.
        for (PendingAxiomDiag diag : pendingAxiomDiags) {
            checker.effectDiagnostic(diag.message(), diag.at());
        }
        // 1. An axiom about Java cannot vouch for what a verified function it is nested in calls
        // (an axiom typing a host binding by name may: BIP019 §3.2).
        if (pass.hostEffects.allowAxioms()) {
            for (BlockScopes.PendingAxiomExpr pending : pass.axiomExpressions) {
                if (!AxiomParser.isBabbleNameAxiom(pending.ctx())) {
                    checkDeclarationPlacement(pending.scope(), pending.ctx());
                }
            }
        }
        // 2. Validate effect prefixes and parameter modifiers on all callables in file.
        validateCallablePrefixes(file);
    }

    private void validateCallablePrefixes(AstNode tree) {
        if (tree instanceof AstExpr.Fn fn) {
            parseFunctionPrefix(fn, true);
        } else if (tree instanceof AstExpr.ClassDef cls) {
            TypeNode clsNode = pass.typeNodes.get(cls);
            boolean isValue =
                    clsNode != null
                            && clsNode.kind == org.babblelang.common.ClassShape.Kind.VALUE_CLASS;
            if (clsNode != null
                    && !clsNode.constructors.isEmpty()
                    && clsNode.constructors.getFirst().isPrimary
                    && clsNode.constructors.getFirst().initBlock != null) {
                parseInitPrefix(clsNode.constructors.getFirst().initBlock, isValue, true);
            }
            for (AstExpr.ClassParam p : cls.params()) {
                parseParamMods(p, true);
            }
        } else if (tree instanceof AstExpr.Init init && init.hasParams()) {
            ScopeNode ts = BlockScopes.thisScope(checker.scopeOf(init));
            TypeNode node = ts != null ? ts.type : null;
            boolean isValue =
                    node != null && node.kind == org.babblelang.common.ClassShape.Kind.VALUE_CLASS;
            parseInitPrefix(init, isValue, true);
        }
        AstWalk.forEachChild(tree, this::validateCallablePrefixes);
    }

    private void checkDeclarationPlacement(ScopeNode scope, AstNode ctx) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            if (s.kind == ScopeNode.Kind.FUNCTION && s.owner instanceof AstExpr.Fn fn) {
                EffectChecker.ParsedPrefix p = parseFunctionPrefix(fn, false);
                if (!p.axiom()
                        && !p.io()
                        && (p.effects().contains(Effect.PURE)
                                || p.effects().contains(Effect.HERMETIC)
                                || p.effects().contains(Effect.DETERMINISTIC))) {
                    checker.effectDiagnostic(
                            "axiom declaration is not allowed inside a verified constrained function",
                            ctx);
                    return;
                }
            }
        }
    }

    void validateForVerify(AstFile file, AlgebraicTermExtractor algebraic) {
        validateAllFunctionTypes(file, algebraic);
        validateCallingClauses(file);
    }

    private void validateCallingClauses(AstNode tree) {
        if (tree instanceof AstExpr.Fn fn) {
            Type rawType = rawTypeOf(fn);
            if (rawType instanceof FunctionType tf) {
                validateCallingClause(fn.effects(), declaredBorrows(fn, tf.parameters()));
            }
        } else if (tree instanceof AstExpr.Init init && init.hasParams()) {
            ScopeNode ts = BlockScopes.thisScope(checker.scopeOf(init));
            TypeNode node = ts != null ? ts.type : null;
            if (node != null) {
                int ctorIdx = -1;
                for (int i = 0; i < node.constructors.size(); i++) {
                    if (node.constructors.get(i).initBlock == init) {
                        ctorIdx = i;
                        break;
                    }
                }
                if (ctorIdx >= 0) {
                    List<CallableParam> params =
                            checker.constructorParameters(node.descriptor, ctorIdx);
                    if (params != null) {
                        validateCallingClause(init.effects(), declaredBorrows(init, params));
                    }
                }
            }
        }
        AstWalk.forEachChild(tree, this::validateCallingClauses);
    }

    void validateAllFunctionTypes(AstNode tree, AlgebraicTermExtractor algebraic) {
        if (tree instanceof AstExpr.Axiom) {
            return;
        }
        if (tree instanceof AstType.Function ft) {
            Type t = checker.annotator.annotation(ft, checker.scopeOf(ft), false);
            if (t instanceof FunctionType fn) {
                EffectChecker.ParsedPrefix prefix =
                        parseFunctionTypePrefix(
                                ft,
                                fn.effects().borrowThis() || fn.effects().explicitSharedThis(),
                                false);
                algebraic.validateAlgebraicSignature(
                        prefix.effects(),
                        fn.parameters(),
                        fn.result(),
                        prefix.mutThis(),
                        false,
                        AstSpans.of(ft));
                validateCallingClause(ft.effects(), fn.parameters());
            }
        }
        AstWalk.forEachChild(tree, child -> validateAllFunctionTypes(child, algebraic));
    }

    void validateCallingClause(AstExpr.EffectPrefix effectPrefix, List<CallableParam> params) {
        if (effectPrefix == null || effectPrefix.callingClause() == null) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (AstExpr.WordToken id : effectPrefix.callingClause().names()) {
            String name = id.text();
            if (!seen.add(name)) {
                checker.effectDiagnostic(
                        "Duplicate parameter in calling clause: " + name,
                        effectPrefix.callingClause());
                continue;
            }
            CallableParam matched = null;
            for (CallableParam p : params) {
                if (name.equals(p.name())) {
                    matched = p;
                    break;
                }
            }
            if (matched == null) {
                // A callback of an enclosing function this one captures (BIP017-D5): no borrow
                // requirement, since capturing it is what the clause is for.
                AstNode captured =
                        TypeAnnotations.enclosingParameter(pass.analysis, effectPrefix, name);
                if (captured == null) {
                    checker.effectDiagnostic(
                            "Unknown parameter in calling clause: " + name,
                            effectPrefix.callingClause());
                } else {
                    Type capturedType = capturedParameterType(captured);
                    if (capturedType != null
                            && capturedType != Type.ERROR
                            && !(capturedType instanceof FunctionType)) {
                        checker.effectDiagnostic(
                                "Parameter in calling clause must be a function: " + name,
                                effectPrefix.callingClause());
                    } else {
                        // A shared or unique callback may be stored anywhere, so naming it does
                        // not bound where it runs (BIP032).
                        EffectChecker.ParamMods mods = parseParamMods(captured, false);
                        if (mods.shared() || mods.unique()) {
                            checker.effectDiagnostic(
                                    "Parameter in calling clause must be borrowed: " + name,
                                    effectPrefix.callingClause());
                        }
                    }
                }
                continue;
            }
            if (matched.type() != Type.ERROR && !(matched.type() instanceof FunctionType)) {
                checker.effectDiagnostic(
                        "Parameter in calling clause must be a function: " + name,
                        effectPrefix.callingClause());
                continue;
            }
            if (!matched.borrow()) {
                checker.effectDiagnostic(
                        "Parameter in calling clause must be borrowed: " + name,
                        effectPrefix.callingClause());
            }
        }
    }

    /**
     * The parameters of a function literal with {@code borrow} as declared (no {@code shared} nor
     * {@code unique}) rather than as inferred, so that a callback of a {@code calling} clause that
     * escapes is reported once, as escaping, and not also as not borrowed.
     */
    List<CallableParam> declaredBorrows(AstExpr.Fn fn, List<CallableParam> params) {
        List<AstExpr.Param> decls = fn.params();
        if (decls.size() != params.size()) {
            return params;
        }
        List<CallableParam> result = new ArrayList<>(params.size());
        for (int i = 0; i < params.size(); i++) {
            CallableParam p = params.get(i);
            EffectChecker.ParamMods declared = parseParamMods(decls.get(i), false);
            boolean borrow = !declared.shared() && !declared.unique();
            result.add(p.withModes(p.mut(), borrow, p.explicitShared(), p.unique()));
        }
        return result;
    }

    /** The declared type of a parameter of a function literal or of a function type. */
    Type capturedParameterType(AstNode param) {
        if (param instanceof AstType.FnTypeParam typeParam
                && checker.parent(typeParam) instanceof AstType.FnTypeParams list
                && checker.parent(list) instanceof AstType.Function ft
                && checker.annotator.annotation(ft, checker.scopeOf(ft), false)
                        instanceof FunctionType fn) {
            int index = -1;
            List<AstType.FnTypeParam> ps = list.params();
            for (int i = 0; i < ps.size(); i++) {
                if (ps.get(i) == typeParam) {
                    index = i;
                    break;
                }
            }
            return index >= 0 && index < fn.parameters().size()
                    ? fn.parameters().get(index).type()
                    : Type.ERROR;
        }
        return checker.typeOfDeclaration(param);
    }

    /**
     * Whether {@code fn}'s calling clause names {@code param}, a callback of an enclosing function
     * ({@code BIP017-D5}).
     */
    static boolean capturesCallback(ScopeAnalysis analysis, AstExpr.Fn fn, AstExpr.Param param) {
        if (fn.effects() == null || fn.effects().callingClause() == null || param == null) {
            return false;
        }
        String name = param.name();
        if (!inCallingClause(fn, name)) {
            return false;
        }
        for (AstExpr.Param own : fn.params()) {
            if (own == param) {
                return false;
            }
        }
        return TypeAnnotations.enclosingParameter(analysis, fn.effects(), name) == param;
    }

    /**
     * Whether {@code fn}'s calling clause names a callback of an enclosing function ({@code
     * BIP017-D5}).
     */
    static boolean capturesCallbacks(ScopeAnalysis analysis, AstExpr.Fn fn) {
        if (fn.effects() == null || fn.effects().callingClause() == null) {
            return false;
        }
        for (AstExpr.WordToken id : fn.effects().callingClause().names()) {
            String name = id.text();
            boolean own = fn.params().stream().anyMatch(p -> name.equals(p.name()));
            if (!own && TypeAnnotations.enclosingParameter(analysis, fn.effects(), name) != null) {
                return true;
            }
        }
        return false;
    }

    static boolean inCallingClause(AstExpr.Fn fn, String name) {
        return inCallingClause(fn.effects(), name);
    }

    static boolean inCallingClause(AstExpr.Init init, String name) {
        return inCallingClause(init.effects(), name);
    }

    static boolean inCallingClause(AstExpr.EffectPrefix prefix, String name) {
        if (prefix == null || prefix.callingClause() == null) {
            return false;
        }
        for (AstExpr.WordToken id : prefix.callingClause().names()) {
            if (name.equals(id.text())) {
                return true;
            }
        }
        return false;
    }

    static Set<Integer> resolveForwardedParamIndices(AstExpr.Fn fn) {
        if (fn.effects() == null || fn.effects().callingClause() == null) {
            return Set.of();
        }
        return resolveForwardedParamIndices(fn.effects(), fn.params());
    }

    static Set<Integer> resolveForwardedParamIndices(AstExpr.Init init) {
        if (init.effects() == null || init.effects().callingClause() == null || !init.hasParams()) {
            return Set.of();
        }
        return resolveForwardedParamIndices(init.effects(), init.params());
    }

    private static Set<Integer> resolveForwardedParamIndices(
            AstExpr.EffectPrefix prefix, List<AstExpr.Param> fnParams) {
        Set<Integer> indices = new LinkedHashSet<>();
        for (AstExpr.WordToken id : prefix.callingClause().names()) {
            String name = id.text();
            for (int i = 0; i < fnParams.size(); i++) {
                if (name.equals(fnParams.get(i).name())) {
                    indices.add(i);
                    break;
                }
            }
        }
        return indices.isEmpty() ? Set.of() : Set.copyOf(indices);
    }

    List<CallableParam> declaredBorrows(AstExpr.Init init, List<CallableParam> params) {
        if (!init.hasParams()) {
            return params;
        }
        List<AstExpr.Param> decls = init.params();
        if (decls.size() != params.size()) {
            return params;
        }
        List<CallableParam> result = new ArrayList<>(params.size());
        for (int i = 0; i < params.size(); i++) {
            CallableParam p = params.get(i);
            EffectChecker.ParamMods declared = parseParamMods(decls.get(i), false);
            boolean borrow = !declared.shared() && !declared.unique();
            result.add(p.withModes(p.mut(), borrow, p.explicitShared(), p.unique()));
        }
        return result;
    }

    private Type rawTypeOf(AstExpr ctx) {
        if (ctx == null) {
            return Type.ERROR;
        }
        Type t = checker.walk.typeOf(ctx);
        return t != null ? t : checker.synth(ctx);
    }
}
