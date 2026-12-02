package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;

/**
 * ANTLR syntax adapter for effect prefixes, parameter modifiers, {@code calling(...)} clauses, and
 * {@code axiom} declarations owned by {@link TypeChecker} ({@code BIP027-I3}, decoupled from {@link
 * EffectChecker} in {@code BIP053-I1}).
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

    /** Diagnostics recorded while pre-parsing {@code axiomExpressions} before inference. */
    private final List<EffectChecker.PendingAxiomDiag> pendingAxiomDiags = new ArrayList<>();

    private final Map<BabbleParser.FunctionLiteralContext, EffectChecker.ParsedPrefix> fnPrefixes =
            new IdentityHashMap<>();
    private final Map<BabbleParser.InitExpressionContext, EffectChecker.ParsedPrefix> initPrefixes =
            new IdentityHashMap<>();
    private final Map<ParserRuleContext, EffectChecker.ParamMods> paramModsMap =
            new IdentityHashMap<>();
    private final Set<ParseTree> validatedTypeTrees =
            Collections.newSetFromMap(new IdentityHashMap<>());

    EffectModifiers(BlockScopes pass, TypeChecker checker) {
        this.pass = pass;
        this.checker = checker;
        for (ModuleInterface module : pass.modules.values()) {
            localAxioms = localAxioms.mergeOver(module.exportedAxioms());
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

    boolean isCompletelyUntyped(BabbleParser.FunctionLiteralContext fn) {
        if (fn.effectPrefix() != null || fn.type() != null || fn.uniqueReturn != null) {
            return false;
        }
        if (isExportOrInterfaceMethod(fn)) {
            return false;
        }
        List<BabbleParser.FnParamContext> params = fn.fnParameters().fnParam();
        for (BabbleParser.FnParamContext param : params) {
            if (param.type() != null || !ScopeAnalysis.paramModifiers(param).isEmpty()) {
                return false;
            }
        }
        // A named `def f = fn () -> (...)` has zero untyped parameters (it simply omits the
        // void/null return type);
        // treat it as a normal typed function (pure by default per BIP016-D3), while anonymous
        // inline lambdas and
        // functions with untyped parameters infer effects.
        if (params.isEmpty() && isNamedDefRhs(fn)) {
            return false;
        }
        return true;
    }

    static boolean isNamedDefRhs(BabbleParser.FunctionLiteralContext fn) {
        ParserRuleContext cur = fn;
        while ((cur.getParent() instanceof BabbleParser.BlockExpressionContext blk
                        && blk.block().expression().size() == 1)
                || cur.getParent() instanceof BabbleParser.OverloadExpressionContext) {
            cur = cur.getParent();
        }
        return cur.getParent() instanceof BabbleParser.DefExpressionContext def && def.value == cur;
    }

    boolean isInterfaceDefault(BabbleParser.FunctionLiteralContext fn) {
        ParserRuleContext cur = fn;
        while ((cur.getParent() instanceof BabbleParser.BlockExpressionContext blk
                        && blk.block().expression().size() == 1)
                || cur.getParent() instanceof BabbleParser.OverloadExpressionContext) {
            cur = cur.getParent();
        }
        if (cur.getParent() instanceof BabbleParser.DefExpressionContext def && def.value == cur) {
            LoweringTargets.DefTarget target = pass.analysis.lowering().defTarget(def);
            return target != null && target.kind() == LoweringTargets.DefKind.DEFAULT;
        }
        return false;
    }

    boolean isExportOrInterfaceMethod(BabbleParser.FunctionLiteralContext fn) {
        if (isInterfaceDefault(fn)) {
            return true;
        }
        ParserRuleContext cur = fn;
        while ((cur.getParent() instanceof BabbleParser.BlockExpressionContext blk
                        && blk.block().expression().size() == 1)
                || cur.getParent() instanceof BabbleParser.OverloadExpressionContext) {
            cur = cur.getParent();
        }
        return cur.getParent() instanceof BabbleParser.DefExpressionContext def
                && def.value == cur
                && checker.callableTyper.isExported(def);
    }

    EffectChecker.ParsedPrefix parseFunctionPrefix(
            BabbleParser.FunctionLiteralContext ctx, boolean reportErrors) {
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
        for (BabbleParser.FnParamContext param : ctx.fnParameters().fnParam()) {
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
        EffectChecker.ParsedPrefix parsed =
                parseWords(
                        ctx.effectPrefix() != null
                                ? effectPrefixTokens(ctx.effectPrefix())
                                : List.of(),
                        ParseContext.FUNCTION_LITERAL,
                        hasThis,
                        hasMutParam,
                        hasAnyParamMod,
                        ctx.uniqueReturn != null,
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
            BabbleParser.InitExpressionContext ctx, boolean isValue, boolean reportErrors) {
        if (!reportErrors) {
            EffectChecker.ParsedPrefix cached = initPrefixes.get(ctx);
            if (cached != null) {
                return cached;
            }
        }
        boolean hasMutParam = false;
        boolean hasAnyParamMod = false;
        if (ctx.fnParameters() != null) {
            for (BabbleParser.FnParamContext param : ctx.fnParameters().fnParam()) {
                EffectChecker.ParamMods pm = parseParamMods(param, reportErrors);
                hasMutParam |= pm.mut();
                hasAnyParamMod |= pm.mut() || pm.shared() || pm.unique();
            }
        }
        List<Token> words =
                ctx.effectPrefix() != null ? effectPrefixTokens(ctx.effectPrefix()) : List.of();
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

    private static List<Token> effectPrefixTokens(BabbleParser.EffectPrefixContext prefix) {
        return prefix.effectWord().stream().map(ParserRuleContext::getStart).toList();
    }

    EffectChecker.ParsedPrefix parseFunctionTypePrefix(
            BabbleParser.FunctionTypeContext ctx, boolean interfaceMethod, boolean reportErrors) {
        boolean report = reportErrors && validatedTypeTrees.add(ctx);
        List<Token> words =
                ctx.effectPrefix() != null ? effectPrefixTokens(ctx.effectPrefix()) : List.of();
        boolean hasMutParam = false;
        boolean hasAnyParamMod = false;
        for (BabbleParser.FnTypeParamContext param : ctx.fnTypeParameters().fnTypeParam()) {
            EffectChecker.ParamMods pm = parseParamMods(param, report);
            hasMutParam |= pm.mut();
            hasAnyParamMod |= pm.mut() || pm.shared() || pm.unique();
        }
        return parseWords(
                words,
                interfaceMethod ? ParseContext.INTERFACE_METHOD : ParseContext.FUNCTION_TYPE,
                interfaceMethod,
                hasMutParam,
                hasAnyParamMod,
                ctx.uniqueReturn != null,
                ctx,
                report);
    }

    EffectChecker.ParamMods parseParamMods(ParserRuleContext param, boolean reportErrors) {
        if (!reportErrors) {
            EffectChecker.ParamMods cached = paramModsMap.get(param);
            if (cached != null) {
                return cached;
            }
        }
        boolean mut = false;
        boolean shared = false;
        boolean unique = false;
        for (BabbleParser.ParamModifierContext modCtx : ScopeAnalysis.paramModifiers(param)) {
            Token tok = modCtx.getStart();
            switch (tok.getText()) {
                case "mut" -> {
                    if (mut && reportErrors) {
                        checker.effectDiagnostic("Duplicate parameter modifier: mut", modCtx);
                    }
                    mut = true;
                }
                case "shared" -> {
                    if (shared && reportErrors) {
                        checker.effectDiagnostic("Duplicate parameter modifier: shared", modCtx);
                    }
                    shared = true;
                }
                case "unique" -> {
                    if (unique && reportErrors) {
                        checker.effectDiagnostic("Duplicate parameter modifier: unique", modCtx);
                    }
                    unique = true;
                }
                default -> {
                    if (reportErrors) {
                        checker.effectDiagnostic(
                                "Unknown parameter modifier: " + tok.getText(), modCtx);
                    }
                }
            }
        }
        if (reportErrors) {
            if (unique && shared) {
                checker.effectDiagnostic("unique and shared are mutually exclusive", param);
            }
            if (unique && mut) {
                checker.effectDiagnostic(
                        "unique and mut are mutually exclusive: consuming unique parameters already allow private mutation",
                        param);
            }
        }
        if (unique) {
            shared = false;
            mut = false;
        }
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
            List<Token> tokens,
            ParseContext kind,
            boolean hasThis,
            boolean hasMutParam,
            boolean hasAnyParamMod,
            boolean hasUniqueReturnType,
            ParserRuleContext owner,
            boolean reportErrors) {
        boolean inFunctionType =
                kind == ParseContext.FUNCTION_TYPE || kind == ParseContext.INTERFACE_METHOD;
        EnumSet<Effect> explicitEffects = EnumSet.noneOf(Effect.class);
        boolean explicitPure = false;
        boolean explicitVolatile = false;
        boolean io = false;
        boolean mutThis = false;
        boolean explicitSharedThis = false;
        boolean uniqueReturn = hasUniqueReturnType;
        boolean axiom = false;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < tokens.size(); i++) {
            Token tok = tokens.get(i);
            String word = tok.getText();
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
                case "idempotent" -> explicitEffects.add(Effect.IDEMPOTENT);
                case "commutative" -> explicitEffects.add(Effect.COMMUTATIVE);
                case "associative" -> explicitEffects.add(Effect.ASSOCIATIVE);
                case "monotone" -> explicitEffects.add(Effect.MONOTONE);
                case "injective" -> explicitEffects.add(Effect.INJECTIVE);
                case "unique" -> uniqueReturn = true;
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
        // @BORROWED by default (BIP016-D3, D4)!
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
        AxiomData.ErrorSink sink =
                (msg, at) -> pendingAxiomDiags.add(new EffectChecker.PendingAxiomDiag(msg, at));

        for (BlockScopes.PendingAxiomExpr pending : pass.axiomExpressions) {
            BabbleParser.AxiomExpressionContext ctx = pending.ctx();
            ScopeNode scope = pending.scope();
            if (!pass.hostEffects.allowAxioms()) {
                sink.report("axiom declarations are disabled on this engine", ctx);
                continue;
            }
            if (AxiomData.isWasmImportAxiom(ctx)) {
                continue;
            }
            AxiomData.ClassResolver resolver = path -> resolveAxiomClassPath(path, scope);
            AxiomData.ParsedAxiom parsed = AxiomData.parse(ctx, resolver, false, sink);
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
                localBuilder.addClassAxiom(parsed.classAxiom());
                if (scope.kind == ScopeNode.Kind.FILE) {
                    committedBuilder.addClassAxiom(parsed.classAxiom());
                }
                if (ctx.EXPORT() != null) {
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
                localBuilder.addMemberAxiom(m);
                if (scope.kind == ScopeNode.Kind.FILE) {
                    committedBuilder.addMemberAxiom(m);
                }
                if (ctx.EXPORT() != null) {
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

    private static Class<?> resolveAxiomClassPath(List<String> path, ScopeNode scope) {
        Class<?> direct = JavaTypeBridge.loadClass(String.join(".", path));
        if (direct != null) {
            return direct;
        }
        Object resolved = TypeChecker.resolveName(null, path.get(0), scope);
        if (resolved instanceof BabbleParser.DefExpressionContext def && def.value != null) {
            String pkg = importedJavaPackageName(def.value);
            if (pkg != null) {
                String joined =
                        path.size() == 1
                                ? pkg
                                : pkg + "." + String.join(".", path.subList(1, path.size()));
                return JavaTypeBridge.loadClass(joined);
            }
            List<String> selectorPath = staticSelectorPath(def.value);
            if (selectorPath != null) {
                List<String> full = new ArrayList<>(selectorPath);
                full.addAll(path.subList(1, path.size()));
                return JavaTypeBridge.loadClass(String.join(".", full));
            }
        }
        return null;
    }

    private static String importedJavaPackageName(BabbleParser.ExpressionContext expr) {
        if (expr instanceof BabbleParser.CallContext call
                && call.expression() instanceof BabbleParser.SelectorContext sel
                && sel.expression() == null
                && ("import".equals(sel.ID().getText()) || "importe".equals(sel.ID().getText()))
                && call.callParameters().callParameter().size() == 1
                && call.callParameters().callParameter(0).expression()
                        instanceof BabbleParser.StringContext str) {
            String name = org.babblelang.parser.StringLiterals.decode(str);
            return name.endsWith(".ba") ? null : name;
        }
        return null;
    }

    private static List<String> staticSelectorPath(BabbleParser.ExpressionContext expr) {
        if (expr instanceof BabbleParser.SelectorContext sel) {
            if (sel.expression() == null) {
                return List.of(sel.ID().getText());
            }
            List<String> prefix = staticSelectorPath(sel.expression());
            if (prefix == null) {
                return null;
            }
            List<String> out = new ArrayList<>(prefix);
            out.add(sel.memberName().getText());
            return out;
        }
        return null;
    }

    void collectDeclarations(BabbleParser.FileContext file) {
        // 0. Report any diagnostics discovered while parsing BIP019 axiomExpressions.
        for (EffectChecker.PendingAxiomDiag diag : pendingAxiomDiags) {
            checker.effectDiagnostic(diag.message(), diag.at());
        }
        // 1. An axiom about Java cannot vouch for what a verified function it is nested in calls
        // (an axiom typing a host binding by name may: BIP019 §3.2).
        if (pass.hostEffects.allowAxioms()) {
            for (BlockScopes.PendingAxiomExpr pending : pass.axiomExpressions) {
                if (!AxiomData.isBabbleNameAxiom(pending.ctx())) {
                    checkDeclarationPlacement(pending.scope(), pending.ctx());
                }
            }
        }
    }

    private void checkDeclarationPlacement(ScopeNode scope, ParserRuleContext ctx) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            if (s.kind == ScopeNode.Kind.FUNCTION
                    && s.owner instanceof BabbleParser.FunctionLiteralContext fn) {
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

    void validateAllFunctionTypes(ParseTree tree, AlgebraicTermExtractor algebraic) {
        if (tree instanceof BabbleParser.AxiomExpressionContext) {
            return;
        }
        if (tree instanceof BabbleParser.FunctionTypeContext ft) {
            Type t = checker.annotator.nonParenAnnotation(ft, checker.scopeOf(ft), false);
            if (t instanceof Type.Function fn) {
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
                        TypedTreeBuilder.spanOf(ft));
                validateCallingClause(ft.effectPrefix(), fn.parameters());
            }
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            validateAllFunctionTypes(tree.getChild(i), algebraic);
        }
    }

    void validateCallingClause(
            BabbleParser.EffectPrefixContext effectPrefix, List<Type.Parameter> params) {
        if (effectPrefix == null || effectPrefix.callingClause() == null) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (org.antlr.v4.runtime.tree.TerminalNode id : effectPrefix.callingClause().ID()) {
            String name = id.getText();
            if (!seen.add(name)) {
                checker.effectDiagnostic(
                        "Duplicate parameter in calling clause: " + name,
                        effectPrefix.callingClause());
                continue;
            }
            Type.Parameter matched = null;
            for (Type.Parameter p : params) {
                if (name.equals(p.name())) {
                    matched = p;
                    break;
                }
            }
            if (matched == null) {
                // A callback of an enclosing function this one captures (BIP017-D5): no borrow
                // requirement, since capturing it is what the clause is for.
                ParserRuleContext captured = TypeAnnotations.enclosingParameter(effectPrefix, name);
                if (captured == null) {
                    checker.effectDiagnostic(
                            "Unknown parameter in calling clause: " + name,
                            effectPrefix.callingClause());
                } else {
                    Type capturedType = capturedParameterType(captured);
                    if (capturedType != null
                            && capturedType != Type.ERROR
                            && !(capturedType instanceof Type.Function)) {
                        checker.effectDiagnostic(
                                "Parameter in calling clause must be a function: " + name,
                                effectPrefix.callingClause());
                    }
                }
                continue;
            }
            if (matched.type() != Type.ERROR && !(matched.type() instanceof Type.Function)) {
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
    List<Type.Parameter> declaredBorrows(
            BabbleParser.FunctionLiteralContext fn, List<Type.Parameter> params) {
        List<BabbleParser.FnParamContext> decls = fn.fnParameters().fnParam();
        if (decls.size() != params.size()) {
            return params;
        }
        List<Type.Parameter> result = new ArrayList<>(params.size());
        for (int i = 0; i < params.size(); i++) {
            Type.Parameter p = params.get(i);
            EffectChecker.ParamMods declared = parseParamMods(decls.get(i), false);
            boolean borrow = !declared.shared() && !declared.unique();
            result.add(p.withModes(p.mut(), borrow, p.explicitShared(), p.unique()));
        }
        return result;
    }

    /** The declared type of a parameter of a function literal or of a function type. */
    Type capturedParameterType(ParserRuleContext param) {
        if (param instanceof BabbleParser.FnTypeParamContext typeParam
                && typeParam.getParent() instanceof BabbleParser.FnTypeParametersContext list
                && list.getParent() instanceof BabbleParser.FunctionTypeContext ft
                && checker.annotator.nonParenAnnotation(ft, checker.scopeOf(ft), false)
                        instanceof Type.Function fn) {
            int index = list.fnTypeParam().indexOf(typeParam);
            return index >= 0 && index < fn.parameters().size()
                    ? fn.parameters().get(index).type()
                    : Type.ERROR;
        }
        return checker.typeOfDeclaration(param);
    }

    /**
     * Whether {@code fn}'s calling clause names {@code param}, a callback of an enclosing function
     * (BIP017-D5).
     */
    static boolean capturesCallback(
            BabbleParser.FunctionLiteralContext fn, BabbleParser.FnParamContext param) {
        if (fn.effectPrefix() == null
                || fn.effectPrefix().callingClause() == null
                || param.ID() == null) {
            return false;
        }
        String name = param.ID().getText();
        return inCallingClause(fn, name)
                && !fn.fnParameters().fnParam().contains(param)
                && TypeAnnotations.enclosingParameter(fn.effectPrefix(), name) == param;
    }

    /**
     * Whether {@code param} is a callback parameter declared in (or captured into) the {@code
     * calling} clause of a callable strictly enclosing {@code currentOwner}. Such a parameter may
     * carry arbitrary caller effects (including {@code io} or throws) despite its pure-looking
     * parameter type, so an inner callable that does not forward it must treat invoking it as
     * worst-case {@code io}.
     */
    static boolean isEnclosingCallingParam(
            ParserRuleContext currentOwner, BabbleParser.FnParamContext param) {
        if (currentOwner == null || param == null || param.ID() == null) {
            return false;
        }
        String name = param.ID().getText();
        ParserRuleContext declOwner =
                param.getParent() != null ? param.getParent().getParent() : null;
        if (declOwner == currentOwner) {
            return false;
        }
        if (declOwner instanceof BabbleParser.FunctionLiteralContext fnDecl
                && inCallingClause(fnDecl, name)) {
            return true;
        }
        if (declOwner instanceof BabbleParser.InitExpressionContext initDecl
                && inCallingClause(initDecl, name)) {
            return true;
        }
        for (ParserRuleContext p = currentOwner.getParent(); p != null; p = p.getParent()) {
            if (p instanceof BabbleParser.FunctionLiteralContext fnEnc
                    && capturesCallback(fnEnc, param)) {
                return true;
            }
            if (p == declOwner) {
                break;
            }
        }
        return false;
    }

    static EffectChecker.CallableSummary unforwardedEnclosingCallingSummary(
            EffectChecker ec,
            EffectBodyWalker w,
            Type.Function fn,
            BabbleParser.ExpressionContext calleeExpr) {
        BabbleParser.ExpressionContext unwrapped = EffectBodyWalker.unwrapParens(calleeExpr);
        if (!(unwrapped instanceof BabbleParser.SelectorContext s) || s.expression() != null) {
            return null;
        }
        Object resolved =
                ec.checker.resolveNameForEffects(s.ID().getText(), ec.checker.occurrenceScopeOf(s));
        if (!(resolved instanceof BabbleParser.FnParamContext param)
                || !isEnclosingCallingParam(w.owner, param)) {
            return null;
        }
        w.accum.stmtHasSideEffect = true;
        int n = fn.parameters().size();
        boolean[] mp = new boolean[n];
        boolean[] bp = new boolean[n];
        boolean[] up = new boolean[n];
        for (int i = 0; i < n; i++) {
            mp[i] = fn.parameters().get(i).mut();
            bp[i] = fn.parameters().get(i).borrow();
            up[i] = fn.parameters().get(i).unique();
        }
        return new EffectChecker.CallableSummary(EffectSet.IO_DECLARED, mp, bp, up);
    }

    /**
     * Whether {@code fn}'s calling clause names a callback of an enclosing function (BIP017-D5).
     */
    static boolean capturesCallbacks(BabbleParser.FunctionLiteralContext fn) {
        if (fn.effectPrefix() == null || fn.effectPrefix().callingClause() == null) {
            return false;
        }
        for (org.antlr.v4.runtime.tree.TerminalNode id : fn.effectPrefix().callingClause().ID()) {
            String name = id.getText();
            boolean own =
                    fn.fnParameters().fnParam().stream()
                            .anyMatch(p -> p.ID() != null && name.equals(p.ID().getText()));
            if (!own && TypeAnnotations.enclosingParameter(fn.effectPrefix(), name) != null) {
                return true;
            }
        }
        return false;
    }

    static boolean inCallingClause(BabbleParser.FunctionLiteralContext fn, String name) {
        return inCallingClause(fn.effectPrefix(), name);
    }

    static boolean inCallingClause(BabbleParser.InitExpressionContext init, String name) {
        return inCallingClause(init.effectPrefix(), name);
    }

    static boolean inCallingClause(BabbleParser.EffectPrefixContext prefix, String name) {
        if (prefix == null || prefix.callingClause() == null) {
            return false;
        }
        for (org.antlr.v4.runtime.tree.TerminalNode id : prefix.callingClause().ID()) {
            if (name.equals(id.getText())) {
                return true;
            }
        }
        return false;
    }

    static Set<Integer> resolveForwardedParamIndices(BabbleParser.FunctionLiteralContext fn) {
        if (fn.effectPrefix() == null || fn.effectPrefix().callingClause() == null) {
            return Set.of();
        }
        return resolveForwardedParamIndices(fn.effectPrefix(), fn.fnParameters().fnParam());
    }

    static Set<Integer> resolveForwardedParamIndices(BabbleParser.InitExpressionContext init) {
        if (init.effectPrefix() == null
                || init.effectPrefix().callingClause() == null
                || init.fnParameters() == null) {
            return Set.of();
        }
        return resolveForwardedParamIndices(init.effectPrefix(), init.fnParameters().fnParam());
    }

    private static Set<Integer> resolveForwardedParamIndices(
            BabbleParser.EffectPrefixContext prefix, List<BabbleParser.FnParamContext> fnParams) {
        Set<Integer> indices = new java.util.LinkedHashSet<>();
        for (org.antlr.v4.runtime.tree.TerminalNode id : prefix.callingClause().ID()) {
            String name = id.getText();
            for (int i = 0; i < fnParams.size(); i++) {
                if (name.equals(fnParams.get(i).ID().getText())) {
                    indices.add(i);
                    break;
                }
            }
        }
        return indices.isEmpty() ? Set.of() : Set.copyOf(indices);
    }

    List<Type.Parameter> declaredBorrows(
            BabbleParser.InitExpressionContext init, List<Type.Parameter> params) {
        if (init.fnParameters() == null) {
            return params;
        }
        List<BabbleParser.FnParamContext> decls = init.fnParameters().fnParam();
        if (decls.size() != params.size()) {
            return params;
        }
        List<Type.Parameter> result = new ArrayList<>(params.size());
        for (int i = 0; i < params.size(); i++) {
            Type.Parameter p = params.get(i);
            EffectChecker.ParamMods declared = parseParamMods(decls.get(i), false);
            boolean borrow = !declared.shared() && !declared.unique();
            result.add(p.withModes(p.mut(), borrow, p.explicitShared(), p.unique()));
        }
        return result;
    }

    private Type rawTypeOf(ParserRuleContext ctx) {
        if (ctx == null) {
            return Type.ERROR;
        }
        Type t = checker.typingResults().typeOf(ctx);
        return t != null ? t : checker.synth(ctx);
    }

    private static int parameterIndexForArg(
            List<Type.Parameter> parameters,
            List<BabbleParser.CallParameterContext> arguments,
            BabbleParser.CallParameterContext targetArg) {
        String argName = ScopeAnalysis.callParamName(targetArg);
        if (argName != null) {
            for (int i = 0; i < parameters.size(); i++) {
                if (parameters.get(i).name().equals(argName)) {
                    return i;
                }
            }
            return -1;
        }
        Type.Parameter[] mapped = CallSolver.mapArgumentsToParameters(parameters, arguments);
        int argPos = arguments.indexOf(targetArg);
        if (argPos < 0 || argPos >= mapped.length || mapped[argPos] == null) {
            return -1;
        }
        return parameters.indexOf(mapped[argPos]);
    }

    boolean isDirectCalleeOrBorrowArg(ParserRuleContext expr) {
        ParserRuleContext p = unwrapSingleExprBlock(expr);
        if (p.getParent() instanceof BabbleParser.CallContext call && call.expression() == p) {
            return true;
        }
        if (p.getParent() instanceof BabbleParser.CallParameterContext cp
                && cp.getParent() instanceof BabbleParser.CallParametersContext cps
                && cps.getParent() instanceof BabbleParser.CallContext call) {
            return isBorrowCallSlot(
                    call,
                    cp,
                    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
        }
        return false;
    }

    boolean isDirectCalleeOrCallingArg(ParserRuleContext expr) {
        ParserRuleContext p = unwrapSingleExprBlock(expr);
        if (p.getParent() instanceof BabbleParser.CallContext call && call.expression() == p) {
            return true;
        }
        if (p.getParent() instanceof BabbleParser.CallParameterContext cp
                && cp.getParent() instanceof BabbleParser.CallParametersContext cps
                && cps.getParent() instanceof BabbleParser.CallContext call
                && rawTypeOf(call.expression()) instanceof Type.Function fn) {
            int paramIdx =
                    parameterIndexForArg(
                            fn.parameters(), call.callParameters().callParameter(), cp);
            return paramIdx >= 0 && fn.forwardedEffectParams().contains(paramIdx);
        }
        return false;
    }

    private static ParserRuleContext unwrapSingleExprBlock(ParserRuleContext expr) {
        ParserRuleContext p = expr;
        while (p.getParent() instanceof BabbleParser.BlockExpressionContext block
                && block.block().expression().size() == 1) {
            p = block;
        }
        return p;
    }

    private boolean isBorrowCallSlot(
            BabbleParser.CallContext call,
            BabbleParser.CallParameterContext cp,
            Set<ParserRuleContext> visited) {
        Type callee = rawTypeOf(call.expression());
        if (callee instanceof Type.Function fn) {
            int paramIdx =
                    parameterIndexForArg(
                            fn.parameters(), call.callParameters().callParameter(), cp);
            if (paramIdx >= 0 && paramIdx < fn.parameters().size()) {
                if (fn.forwardedEffectParams().contains(paramIdx)) {
                    return true;
                }
                BabbleParser.FunctionLiteralContext targetLit =
                        checker.typingResults().literalOf(fn);
                if (targetLit != null && checker.inFile(targetLit)) {
                    return parameterNeverEscapesSyntactically(targetLit, paramIdx, visited);
                }
                if (fn.parameters().get(paramIdx).borrow()) {
                    Type res = Type.withoutNull(fn.result());
                    return Type.isCoreScalar(res) || res == Type.NULL || res == Type.NOTHING;
                }
            }
        }
        return false;
    }

    private boolean parameterNeverEscapesSyntactically(
            BabbleParser.FunctionLiteralContext lit, int paramIdx, Set<ParserRuleContext> visited) {
        List<BabbleParser.FnParamContext> params = lit.fnParameters().fnParam();
        if (paramIdx < 0 || paramIdx >= params.size()) {
            return false;
        }
        BabbleParser.FnParamContext targetParam = params.get(paramIdx);
        if (!visited.add(targetParam)) {
            return false;
        }
        for (BlockScopes.Occurrence occ : pass.occurrences) {
            if (TypeChecker.resolveName(null, occ.name(), occ.scope()) == targetParam) {
                ParserRuleContext parent = occ.ctx().getParent();
                if (parent instanceof BabbleParser.CallContext c && c.expression() == occ.ctx()) {
                    continue;
                }
                if (parent instanceof BabbleParser.CallParameterContext cp
                        && cp.getParent() instanceof BabbleParser.CallParametersContext cps
                        && cps.getParent() instanceof BabbleParser.CallContext c
                        && isBorrowCallSlot(c, cp, visited)) {
                    continue;
                }
                return false;
            }
        }
        return true;
    }
}
