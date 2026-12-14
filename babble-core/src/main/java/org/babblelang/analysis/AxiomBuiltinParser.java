package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Parsing and standalone type resolution for Babble-name axioms ({@code builtins.ba} and user
 * {@code axiom foo: fn ...}) and WebAssembly host-import axioms ({@code axiom wasm.<mod>.<name>: fn
 * ...}). Extracted from {@link AxiomData} for file-size headroom ahead of {@code BIP053-I3}.
 */
final class AxiomBuiltinParser {
    private static final TypeAlgebra STANDALONE_ALGEBRA =
            new TypeAlgebra(
                    new TypeAlgebra.Env() {
                        @Override
                        public List<Type.TypeVar> typeParameters(TypeDescriptor node) {
                            return List.of();
                        }

                        @Override
                        public Type parentType(TypeDescriptor node, int index) {
                            return Type.ERROR;
                        }

                        @Override
                        public Type.Function samFunctionType(Type.JavaInstance java) {
                            return null;
                        }

                        @Override
                        public boolean checkingEffects() {
                            return false;
                        }

                        @Override
                        public boolean callableSatisfies(Type from, Type.Function target) {
                            return false;
                        }

                        @Override
                        public boolean isDeeplyImmutable(Type type) {
                            return Type.isCoreScalar(type) || type == Type.NULL;
                        }
                    });

    private AxiomBuiltinParser() {}

    /**
     * Parses a {@code builtins.ba} Babble-name axiom ({@code axiom foo: fn ...} or {@code axiom
     * foo: overload (fn ..., fn ...)}) into a {@link Type.Function} or {@link Type.Overloaded}.
     */
    static Type parseBabbleBuiltinAxiom(
            BabbleParser.AxiomExpressionContext ctx, AxiomData.ErrorSink errors) {
        if (AxiomData.isBabbleFunctionAxiom(ctx)) {
            return parseBabbleAxiomFunction(ctx, t -> resolveStandaloneType(t, errors), errors);
        }
        String name = AxiomData.babbleName(ctx);
        if (name == null || !AxiomData.isBabbleValueAxiom(ctx)) {
            return null;
        }
        if (ctx.EXPORT() != null) {
            errors.report("Axiom about a Babble name cannot be exported: " + name, ctx);
            return null;
        }
        BabbleParser.AxiomValueTypeContext avt = ctx.axiomType().axiomValueType();
        BabbleParser.AxiomIntersectionTypeContext firstInter =
                avt != null ? avt.axiomIntersectionType() : null;
        BabbleParser.AxiomValueHeadContext head =
                firstInter != null ? firstInter.axiomValueHead() : null;
        if (head == null
                || head.OVERLOAD() == null
                || avt.capPrefix(0) != null
                || !firstInter.nullableType().isEmpty()
                || !avt.intersectionType().isEmpty()) {
            errors.report("Built-in prelude axiom must be a function: " + name, ctx);
            return null;
        }
        return parseStandaloneOverload(name, head.type(), head, errors);
    }

    private static Type parseStandaloneOverload(
            String setName,
            List<BabbleParser.TypeContext> typeList,
            ParserRuleContext at,
            AxiomData.ErrorSink errors) {
        List<Type.Function> alts = new ArrayList<>();
        boolean failed = false;
        for (BabbleParser.TypeContext operand : typeList) {
            Type t = resolveStandaloneType(operand, errors);
            if (t == Type.ERROR) {
                failed = true;
            } else if (t instanceof Type.Function fn) {
                alts.add(fn);
            } else if (t instanceof Type.Overloaded nested) {
                alts.addAll(nested.alternatives());
            } else {
                errors.report("Type error: expected function type, got " + t, operand);
                failed = true;
            }
        }
        if (failed) {
            return null;
        }
        String ambig = OverloadSolver.checkWellFormed(STANDALONE_ALGEBRA, setName, alts);
        if (ambig != null) {
            errors.report(ambig, at);
            return null;
        }
        return new Type.Overloaded(List.copyOf(alts));
    }

    /**
     * Parses a Babble-name axiom ({@code axiom foo: fn ... (params): ret}) or Wasm host-import
     * axiom ({@code axiom wasm.<mod>.<name>: fn ...}) into a {@link Type.Function} using {@code
     * typeResolver} to resolve each parameter/return {@link BabbleParser.TypeContext}.
     */
    static Type.Function parseBabbleAxiomFunction(
            BabbleParser.AxiomExpressionContext ctx,
            java.util.function.Function<BabbleParser.TypeContext, Type> typeResolver,
            AxiomData.ErrorSink errors) {
        return parseBabbleAxiomFunction(ctx, List.of(), typeResolver, errors);
    }

    static Type.Function parseBabbleAxiomFunction(
            BabbleParser.AxiomExpressionContext ctx,
            List<Type.TypeVar> typeVars,
            java.util.function.Function<BabbleParser.TypeContext, Type> typeResolver,
            AxiomData.ErrorSink errors) {
        String name =
                AxiomData.isWasmImportAxiom(ctx)
                        ? "wasm."
                                + AxiomData.wasmImportModule(ctx)
                                + "."
                                + AxiomData.wasmImportName(ctx)
                        : AxiomData.isNativeImportAxiom(ctx)
                                ? "native."
                                        + AxiomData.nativeImportNamespace(ctx)
                                        + "."
                                        + AxiomData.nativeImportSymbol(ctx)
                                : AxiomData.babbleName(ctx);
        if (name == null) {
            return null;
        }
        if (ctx.EXPORT() != null) {
            errors.report("Axiom about a Babble name cannot be exported: " + name, ctx);
            return null;
        }
        BabbleParser.AxiomTypeContext typeCtx = ctx.axiomType();
        if (ctx.typeParameters() != null && typeCtx.typeParameters() != null) {
            errors.report("Type parameters declared twice: " + name, typeCtx);
            return null;
        }
        if (typeCtx.axiomEffectPrefix() != null) {
            for (BabbleParser.AxiomEffectWordContext w :
                    typeCtx.axiomEffectPrefix().axiomEffectWord()) {
                if ("...".equals(w.getText())) {
                    errors.report("... is only valid on Java axioms: " + name, w);
                    return null;
                }
            }
        }
        if (typeCtx.fnTypeParameters() == null) {
            errors.report("Axiom about a Babble name requires a signature: " + name, ctx);
            return null;
        }

        return buildFunctionType(
                typeVars,
                typeCtx.axiomEffectPrefix() != null
                        ? typeCtx.axiomEffectPrefix().axiomEffectWord().stream()
                                .map(ParserRuleContext::getStart)
                                .toList()
                        : List.of(),
                typeCtx.axiomEffectPrefix() != null
                        ? typeCtx.axiomEffectPrefix().callingClause()
                        : null,
                name,
                typeCtx.fnTypeParameters(),
                typeCtx.type(),
                ctx,
                typeResolver,
                errors);
    }

    private static Type.Function buildFunctionType(
            List<Type.TypeVar> typeVars,
            List<Token> effectWords,
            BabbleParser.CallingClauseContext callingClause,
            String babbleAxiomName,
            BabbleParser.FnTypeParametersContext fnParams,
            BabbleParser.TypeContext retTypeCtx,
            ParserRuleContext ownerCtx,
            java.util.function.Function<BabbleParser.TypeContext, Type> typeResolver,
            AxiomData.ErrorSink errors) {
        boolean io = false;
        boolean explicitVolatile = false;
        boolean mutThis = false;
        boolean sharedThis = false;
        BabbleParser.CapPrefixContext retCapCtx =
                retTypeCtx != null ? retTypeCtx.capPrefix() : null;
        Capability returnCap =
                ScopeAnalysis.resolveCapPrefix(retCapCtx, Capability.Position.RETURN);
        boolean uniqueRet = returnCap.isUnique();
        EnumSet<Effect> explicit = EnumSet.noneOf(Effect.class);
        for (Token w : effectWords) {
            switch (w.getText()) {
                case "io" -> io = true;
                case "volatile" -> explicitVolatile = true;
                case "pure", "axiom", "const", "borrowed" -> {}
                case "mut" -> mutThis = true;
                case "shared" -> sharedThis = true;
                case "unique" -> {
                    uniqueRet = true;
                    if (!returnCap.isUnique()) {
                        returnCap = Capability.CONST_UNIQUE;
                    }
                }
                case "nothrow" -> explicit.add(Effect.NOTHROW);
                case "threadsafe" -> explicit.add(Effect.THREADSAFE);
                case "idempotent" -> explicit.add(Effect.IDEMPOTENT);
                case "commutative" -> explicit.add(Effect.COMMUTATIVE);
                case "associative" -> explicit.add(Effect.ASSOCIATIVE);
                case "monotone" -> explicit.add(Effect.MONOTONE);
                case "injective" -> explicit.add(Effect.INJECTIVE);
                case "view", "shallow", "fresh", "foldable", "nonneg", "positive", "nonzero" ->
                        errors.report(
                                "Java member word '"
                                        + w.getText()
                                        + "' is not valid on a Babble name axiom: "
                                        + babbleAxiomName,
                                ownerCtx);
                default -> errors.report("Unknown effect word in axiom: " + w.getText(), ownerCtx);
            }
        }

        List<Type.Parameter> params = new ArrayList<>();
        boolean anyMutParam = false;
        int kwStart = ScopeAnalysis.keywordOnlyStart(fnParams);
        int index = 0;
        for (BabbleParser.FnTypeParamContext p : fnParams.fnTypeParam()) {
            Type pt = typeResolver.apply(p.type());
            if (pt == null) {
                pt = Type.ERROR;
            }
            boolean rest = p.rest != null;
            if (rest && ScopeAnalysis.isParamRestNullable(p) && pt != Type.ERROR) {
                pt = Type.nullable(pt);
            }
            Capability pCap =
                    ScopeAnalysis.resolveCapPrefix(
                            p.type() != null ? p.type().capPrefix() : null,
                            Capability.Position.PARAM);
            anyMutParam |= pCap.isMut();
            String pName = p.ident() != null ? p.ident().getText() : "p" + index;
            boolean optional = p.optional != null;
            boolean keywordOnly = index >= kwStart;
            params.add(new Type.Parameter(pName, pt, optional, keywordOnly, rest, pCap));
            index++;
        }

        Type retType = retTypeCtx != null ? typeResolver.apply(retTypeCtx) : Type.NULLABLE_ANY;
        if (retType == null) {
            retType = Type.ERROR;
        }

        EffectSet effectSet;
        if (io) {
            EnumSet<Effect> ioEffs =
                    explicit.contains(Effect.THREADSAFE)
                            ? EnumSet.of(Effect.THREADSAFE)
                            : EnumSet.noneOf(Effect.class);
            effectSet =
                    new EffectSet(
                            ioEffs,
                            ioEffs,
                            mutThis,
                            !sharedThis,
                            sharedThis,
                            uniqueRet,
                            uniqueRet,
                            false,
                            true,
                            false,
                            true);
        } else {
            EnumSet<Effect> effs = EnumSet.copyOf(explicit);
            effs.add(Effect.HERMETIC);
            if (!explicitVolatile) {
                effs.add(Effect.DETERMINISTIC);
            }
            if (!mutThis && !anyMutParam) {
                effs.add(Effect.PURE);
                if (!explicitVolatile) {
                    effs.add(Effect.THREADSAFE);
                }
            }
            effectSet = EffectSet.ofInferred(effs, mutThis, !sharedThis, uniqueRet, true);
            if (sharedThis) {
                effectSet =
                        new EffectSet(
                                effectSet.effects(),
                                effectSet.declared(),
                                mutThis,
                                false,
                                true,
                                uniqueRet,
                                uniqueRet,
                                true,
                                false,
                                explicitVolatile,
                                false);
            }
        }
        java.util.Set<Integer> callingParams = java.util.Set.of();
        if (callingClause != null) {
            List<BabbleParser.FnTypeParamContext> ps = fnParams.fnTypeParam();
            java.util.Set<Integer> idxs = new java.util.HashSet<>();
            for (BabbleParser.IdentContext id : callingClause.ident()) {
                boolean matched = false;
                for (int i = 0; i < ps.size(); i++) {
                    if (ps.get(i).ident() != null
                            && ps.get(i).ident().getText().equals(id.getText())) {
                        idxs.add(i);
                        matched = true;
                    }
                }
                if (!matched) {
                    errors.report(
                            "Unknown parameter in calling clause: "
                                    + id.getText()
                                    + " on "
                                    + babbleAxiomName,
                            id);
                }
            }
            callingParams = java.util.Set.copyOf(idxs);
        }
        return new Type.Function(
                typeVars, params, retType, returnCap, effectSet, callingParams, java.util.Set.of());
    }

    /** Standalone type resolver for {@code builtins.ba} (no {@link TypeChecker} required). */
    static Type resolveStandaloneType(BabbleParser.TypeContext ctx, AxiomData.ErrorSink errors) {
        if (ctx == null || ctx.unionType() == null) {
            return Type.NULLABLE_ANY;
        }
        BabbleParser.UnionTypeContext union = ctx.unionType();
        List<Type> unionMembers = new ArrayList<>(union.intersectionType().size());
        for (BabbleParser.IntersectionTypeContext inter : union.intersectionType()) {
            List<BabbleParser.NullableTypeContext> parts = inter.nullableType();
            if (parts.size() == 1) {
                unionMembers.add(resolveStandaloneNullable(parts.get(0), errors));
            } else {
                List<Type> currentInter = new ArrayList<>(parts.size());
                for (BabbleParser.NullableTypeContext nt : parts) {
                    currentInter.add(resolveStandaloneNullable(nt, errors));
                }
                unionMembers.add(Type.intersection(currentInter));
            }
        }
        return unionMembers.size() == 1 ? unionMembers.get(0) : Type.union(unionMembers);
    }

    private static Type resolveStandaloneNullable(
            BabbleParser.NullableTypeContext ctx, AxiomData.ErrorSink errors) {
        if (ctx instanceof BabbleParser.NonParenTypeContext nonParen) {
            return resolveStandaloneNonParen(nonParen.nonParenNullableType(), errors);
        }
        BabbleParser.ParenTypeContext paren = (BabbleParser.ParenTypeContext) ctx;
        Type base = resolveStandaloneType(paren.type(), errors);
        if (base == Type.ERROR) {
            return Type.ERROR;
        }
        return applyStandaloneNullMod(base, paren.nullMod, paren, errors);
    }

    private static Type applyStandaloneNullMod(
            Type base, Token nullMod, ParserRuleContext at, AxiomData.ErrorSink errors) {
        if (base == Type.ERROR || nullMod == null) {
            return base;
        }
        if (nullMod.getType() == BabbleLexer.QUESTION) {
            return Type.nullable(base);
        }
        Type nonNull = Type.withoutNull(base);
        if (nonNull == Type.NOTHING && base != Type.NOTHING) {
            errors.report("Cannot make null non-nullable: null", at);
            return Type.ERROR;
        }
        return nonNull;
    }

    private static Type resolveStandaloneNonParen(
            BabbleParser.NonParenNullableTypeContext ctx, AxiomData.ErrorSink errors) {
        if (ctx instanceof BabbleParser.NullTypeContext) {
            return Type.NULL;
        }
        if (ctx instanceof BabbleParser.FunctionTypeContext fnCtx) {
            return parseStandaloneFunctionType(fnCtx, errors);
        }
        if (ctx instanceof BabbleParser.OverloadTypeContext ovCtx) {
            Type ov = parseStandaloneOverload("overload", ovCtx.type(), ovCtx, errors);
            return ov != null ? ov : Type.ERROR;
        }
        if (ctx instanceof BabbleParser.NonParenSimpleContext nonParenSimple) {
            BabbleParser.SimpleTypeContext simple = nonParenSimple.simpleType();
            List<String> path = ScopeAnalysis.simpleTypePath(simple);
            Type base = null;
            if (path.size() == 1) {
                String name = path.get(0);
                base =
                        switch (name) {
                            case "byte" -> Type.BYTE;
                            case "short" -> Type.SHORT;
                            case "int" -> Type.INT;
                            case "long" -> Type.LONG;
                            case "float" -> Type.FLOAT;
                            case "double" -> Type.DOUBLE;
                            case "bool" -> Type.BOOL;
                            case "char" -> Type.CHAR;
                            case "string" -> Type.STRING;
                            case "exception" ->
                                    new Type.JavaInstance(
                                            org.babblelang.runtime.jvm.BabbleException.class);
                            case "any" -> Type.ANY;
                            case "void" -> Type.NULL;
                            case "array" -> {
                                BabbleParser.TypeArgumentsContext ta = simple.typeArguments();
                                Type elem =
                                        ta == null
                                                ? Type.NULLABLE_ANY
                                                : ta.nonParenNullableType() != null
                                                        ? resolveStandaloneNonParen(
                                                                ta.nonParenNullableType(), errors)
                                                        : !ta.typeArg().isEmpty()
                                                                ? resolveStandaloneType(
                                                                        ta.typeArg(0).type(),
                                                                        errors)
                                                                : Type.NULLABLE_ANY;
                                yield new Type.Array(elem);
                            }
                            default -> null;
                        };
                if (base != null && simple.scalarBounds() != null) {
                    base =
                            ScalarBoundParser.parseType(
                                    base, simple.scalarBounds(), simple, errors::report);
                }
            }
            if (base == null) {
                Class<?> cls = JavaTypeBridge.loadClass(String.join(".", path));
                if (cls != null) {
                    List<Type> args = new ArrayList<>();
                    BabbleParser.TypeArgumentsContext ta = simple.typeArguments();
                    if (ta != null) {
                        if (ta.nonParenNullableType() != null) {
                            args.add(resolveStandaloneNonParen(ta.nonParenNullableType(), errors));
                        } else {
                            for (BabbleParser.TypeArgContext arg : ta.typeArg()) {
                                args.add(resolveStandaloneType(arg.type(), errors));
                            }
                        }
                    }
                    base =
                            args.isEmpty()
                                    ? new Type.JavaInstance(cls)
                                    : new Type.JavaInstance(cls, args);
                }
            }
            if (base == null) {
                errors.report("Unknown type in axiom: " + String.join(".", path), simple);
                return Type.ERROR;
            }
            return applyStandaloneNullMod(base, simple.nullMod, simple, errors);
        }
        errors.report("Unsupported type in builtins axiom: " + ctx.getText(), ctx);
        return Type.ERROR;
    }

    private static Type.Function parseStandaloneFunctionType(
            BabbleParser.FunctionTypeContext fnCtx, AxiomData.ErrorSink errors) {
        return buildFunctionType(
                List.of(),
                EffectModifiers.effectPrefixTokens(fnCtx.effectPrefix()),
                fnCtx.effectPrefix() != null ? fnCtx.effectPrefix().callingClause() : null,
                "<builtin>",
                fnCtx.fnTypeParameters(),
                fnCtx.type(),
                fnCtx,
                t -> resolveStandaloneType(t, errors),
                errors);
    }

    static void recordWasmImportSpec(
            BabbleParser.AxiomExpressionContext ctx,
            Type.Function fn,
            LoweringMetadata lowering,
            AxiomData.ErrorSink errors) {
        String mod = AxiomData.wasmImportModule(ctx);
        String name = AxiomData.wasmImportName(ctx);
        int n = fn.parameters().size();
        PrimitiveKind[] pKinds = new PrimitiveKind[n];
        boolean[] pStrings = new boolean[n];
        for (int i = 0; i < n; i++) {
            Type pt = fn.parameters().get(i).type();
            pKinds[i] = PrimitiveKind.of(pt);
            pStrings[i] = pt == Type.STRING || Type.withoutNull(pt) == Type.STRING;
        }
        Type rt = fn.result();
        PrimitiveKind rKind = PrimitiveKind.of(rt);
        boolean rStr = rt == Type.STRING || Type.withoutNull(rt) == Type.STRING;
        boolean rVoid = rt == Type.NULL;
        int line = ctx.getStart() != null ? ctx.getStart().getLine() : 0;
        LoweringTargets.WasmImportSpec spec =
                new LoweringTargets.WasmImportSpec(
                        mod, name, pKinds, pStrings, rKind, rStr, rVoid, line);
        LoweringTargets.WasmImportSpec existing = lowering.wasmImport(mod, name);
        if (existing != null && !existing.sameSignature(spec)) {
            errors.report("Conflicting wasm import signature: wasm." + mod + "." + name, ctx);
            return;
        }
        lowering.addWasmImport(spec);
    }

    static void recordNativeImportSpec(
            BabbleParser.AxiomExpressionContext ctx,
            Type.Function fn,
            LoweringMetadata lowering,
            AxiomData.ErrorSink errors) {
        String ns = AxiomData.nativeImportNamespace(ctx);
        String sym = AxiomData.nativeImportSymbol(ctx);
        int n = fn.parameters().size();
        PrimitiveKind[] pKinds = new PrimitiveKind[n];
        boolean[] pStrings = new boolean[n];
        for (int i = 0; i < n; i++) {
            Type pt = fn.parameters().get(i).type();
            pKinds[i] = PrimitiveKind.of(pt);
            pStrings[i] = pt == Type.STRING || Type.withoutNull(pt) == Type.STRING;
        }
        Type rt = fn.result();
        PrimitiveKind rKind = PrimitiveKind.of(rt);
        boolean rStr = rt == Type.STRING || Type.withoutNull(rt) == Type.STRING;
        boolean rVoid = rt == Type.NULL;
        boolean nothrow = fn.effects() != null && fn.effects().isNothrow();
        int line = ctx.getStart() != null ? ctx.getStart().getLine() : 0;
        LoweringTargets.NativeImportSpec spec =
                new LoweringTargets.NativeImportSpec(
                        ns, sym, pKinds, pStrings, rKind, rStr, rVoid, nothrow, line);
        LoweringTargets.NativeImportSpec existing = lowering.nativeImport(ns, sym);
        if (existing != null && !existing.sameSignature(spec)) {
            errors.report("Conflicting native import signature: native." + ns + "." + sym, ctx);
            return;
        }
        lowering.addNativeImport(spec);
    }

    static Type resolveHostAxiomNamespace(
            String rootName,
            ScopeNode scope,
            boolean nativeNs,
            java.util.function.BiFunction<BabbleParser.AxiomExpressionContext, ScopeNode, Type>
                    parser) {
        Map<String, Map<String, Type>> mods = new LinkedHashMap<>();
        for (ScopeNode s = scope; s != null; s = s.parent) {
            Map<String, Map<String, BabbleParser.AxiomExpressionContext>> table =
                    nativeNs ? s.nativeAxioms : s.wasmAxioms;
            for (var modEntry : table.entrySet()) {
                Map<String, Type> fnMap =
                        mods.computeIfAbsent(modEntry.getKey(), k -> new LinkedHashMap<>());
                for (var fnEntry : modEntry.getValue().entrySet()) {
                    if (!fnMap.containsKey(fnEntry.getKey())) {
                        if (parser.apply(fnEntry.getValue(), s) instanceof Type.Function fn) {
                            fnMap.put(fnEntry.getKey(), fn);
                        }
                    }
                }
            }
        }
        if (mods.isEmpty()) {
            return null;
        }
        Map<String, Type> topMembers = new LinkedHashMap<>();
        for (var e : mods.entrySet()) {
            topMembers.put(
                    e.getKey(),
                    new Type.Module(
                            ModuleDescriptor.synthetic(rootName + "." + e.getKey(), e.getValue())));
        }
        return new Type.Module(ModuleDescriptor.synthetic(rootName, topMembers));
    }
}
