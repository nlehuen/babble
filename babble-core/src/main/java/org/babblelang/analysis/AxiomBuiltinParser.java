package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OverloadSolver;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstAxiom;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;
import org.babblelang.effects.Effect;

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
                        public List<TypeVar> typeParameters(TypeDescriptor node) {
                            return List.of();
                        }

                        @Override
                        public Type parentType(TypeDescriptor node, int index) {
                            return Type.ERROR;
                        }

                        @Override
                        public FunctionType samFunctionType(JavaInstanceType java) {
                            return null;
                        }

                        @Override
                        public boolean checkingEffects() {
                            return false;
                        }

                        @Override
                        public boolean callableSatisfies(Type from, FunctionType target) {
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
     * foo: overload (fn ..., fn ...)}) into a {@link FunctionType} or {@link Type.Overloaded}.
     */
    static Type parseBabbleBuiltinAxiom(AstExpr.Axiom ctx, AxiomParser.ErrorSink errors) {
        if (AxiomParser.isBabbleFunctionAxiom(ctx)) {
            return parseBabbleAxiomFunction(ctx, t -> resolveStandaloneType(t, errors), errors);
        }
        String name = AxiomParser.babbleName(ctx);
        if (name == null || !AxiomParser.isBabbleValueAxiom(ctx)) {
            return null;
        }
        if (ctx.isExport()) {
            errors.report("Axiom about a Babble name cannot be exported: " + name, ctx);
            return null;
        }
        AstType valType = ((AstAxiom.AxiomType.Value) ctx.axiomType()).type();
        if (!(valType instanceof AstType.Overload ov)) {
            errors.report("Built-in prelude axiom must be a function: " + name, ctx);
            return null;
        }
        return parseStandaloneOverload(name, ov.alternatives(), ov, errors);
    }

    private static Type parseStandaloneOverload(
            String setName, List<AstType> typeList, AstNode at, AxiomParser.ErrorSink errors) {
        List<FunctionType> alts = new ArrayList<>();
        boolean failed = false;
        for (AstType operand : typeList) {
            Type t = resolveStandaloneType(operand, errors);
            if (t == Type.ERROR) {
                failed = true;
            } else if (t instanceof FunctionType fn) {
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
     * axiom ({@code axiom wasm.<mod>.<name>: fn ...}) into a {@link FunctionType} using {@code
     * typeResolver} to resolve each parameter/return {@link AstType}.
     */
    static FunctionType parseBabbleAxiomFunction(
            AstExpr.Axiom ctx,
            java.util.function.Function<AstType, Type> typeResolver,
            AxiomParser.ErrorSink errors) {
        String name =
                AxiomParser.isWasmImportAxiom(ctx)
                        ? "wasm."
                                + AxiomParser.wasmImportModule(ctx)
                                + "."
                                + AxiomParser.wasmImportName(ctx)
                        : AxiomParser.babbleName(ctx);
        if (name == null || !(ctx.axiomType() instanceof AstAxiom.AxiomType.Fn fnType)) {
            return null;
        }
        if (ctx.isExport()) {
            errors.report("Axiom about a Babble name cannot be exported: " + name, ctx);
            return null;
        }
        if (fnType.effectPrefix() != null) {
            for (AstExpr.WordToken w : fnType.effectPrefix().words()) {
                if ("...".equals(w.text())) {
                    errors.report("... is only valid on Java axioms: " + name, w);
                    return null;
                }
            }
        }
        if (fnType.params() == null) {
            errors.report("Axiom about a Babble name requires a signature: " + name, ctx);
            return null;
        }

        return buildFunctionType(
                fnType.effectPrefix() != null ? fnType.effectPrefix().words() : List.of(),
                name,
                fnType.params(),
                fnType.returnType(),
                ctx,
                typeResolver,
                errors);
    }

    private static FunctionType buildFunctionType(
            List<AstExpr.WordToken> effectWords,
            String babbleAxiomName,
            AstType.FnTypeParams fnParams,
            AstType retTypeCtx,
            AstNode ownerCtx,
            java.util.function.Function<AstType, Type> typeResolver,
            AxiomParser.ErrorSink errors) {
        boolean io = false;
        boolean explicitVolatile = false;
        boolean mutThis = false;
        boolean sharedThis = false;
        AstType.CapPrefix retCapCtx = ScopeAnalysis.capPrefixOf(retTypeCtx);
        Capability returnCap =
                ScopeAnalysis.resolveCapPrefix(retCapCtx, Capability.Position.RETURN);
        boolean uniqueRet = returnCap.isUnique();
        EnumSet<Effect> explicit = EnumSet.noneOf(Effect.class);
        for (AstExpr.WordToken w : effectWords) {
            switch (w.text()) {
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
                case "view",
                        "shallow",
                        "fresh",
                        "aliasesElements",
                        "foldable",
                        "nonneg",
                        "positive",
                        "nonzero" ->
                        errors.report(
                                "Java member word '"
                                        + w.text()
                                        + "' is not valid on a Babble name axiom: "
                                        + babbleAxiomName,
                                ownerCtx);
                default -> errors.report("Unknown effect word in axiom: " + w.text(), ownerCtx);
            }
        }

        List<CallableParam> params = new ArrayList<>();
        boolean anyMutParam = false;
        int kwStart = ScopeAnalysis.keywordOnlyStart(fnParams);
        int index = 0;
        for (AstType.FnTypeParam p : fnParams.params()) {
            Type pt = typeResolver.apply(p.type());
            if (pt == null) {
                pt = Type.ERROR;
            }
            boolean rest = p.restKind() != AstType.RestKind.NONE;
            if (rest && ScopeAnalysis.isParamRestNullable(p) && pt != Type.ERROR) {
                pt = Type.nullable(pt);
            }
            Capability pCap =
                    ScopeAnalysis.resolveCapPrefix(
                            ScopeAnalysis.capPrefixOf(p.type()), Capability.Position.PARAM);
            anyMutParam |= pCap.isMut();
            String pName = p.name() != null ? p.name() : "p" + index;
            boolean optional = p.optional();
            boolean keywordOnly = index >= kwStart;
            params.add(new CallableParam(pName, pt, optional, keywordOnly, rest, pCap));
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
        return new FunctionType(
                List.of(),
                params,
                retType,
                returnCap,
                effectSet,
                java.util.Set.of(),
                java.util.Set.of());
    }

    /** Standalone type resolver for {@code builtins.ba} (no {@link TypeChecker} required). */
    static Type resolveStandaloneType(AstType ctx, AxiomParser.ErrorSink errors) {
        if (ctx == null) {
            return Type.NULLABLE_ANY;
        }
        return switch (ctx) {
            case AstType.Qualified q -> resolveStandaloneType(q.inner(), errors);
            case AstType.Union u -> {
                List<Type> members = new ArrayList<>(u.members().size());
                for (AstType m : u.members()) {
                    members.add(resolveStandaloneType(m, errors));
                }
                yield members.size() == 1 ? members.getFirst() : Type.union(members);
            }
            case AstType.Intersection i -> {
                List<Type> members = new ArrayList<>(i.members().size());
                for (AstType m : i.members()) {
                    members.add(resolveStandaloneType(m, errors));
                }
                yield members.size() == 1 ? members.getFirst() : Type.intersection(members);
            }
            case AstType.Paren paren -> {
                Type base = resolveStandaloneType(paren.inner(), errors);
                yield base == Type.ERROR
                        ? Type.ERROR
                        : applyStandaloneNullMod(base, paren.nullMod(), paren, errors);
            }
            case AstType.Null ignored -> Type.NULL;
            case AstType.Function fnCtx -> parseStandaloneFunctionType(fnCtx, errors);
            case AstType.Overload ovCtx -> {
                Type ov = parseStandaloneOverload("overload", ovCtx.alternatives(), ovCtx, errors);
                yield ov != null ? ov : Type.ERROR;
            }
            case AstType.Simple simple -> resolveStandaloneSimple(simple, errors);
        };
    }

    private static Type applyStandaloneNullMod(
            Type base, AstType.NullMod nullMod, AstNode at, AxiomParser.ErrorSink errors) {
        if (base == Type.ERROR || nullMod == AstType.NullMod.NONE) {
            return base;
        }
        if (nullMod == AstType.NullMod.NULLABLE) {
            return Type.nullable(base);
        }
        Type nonNull = Type.withoutNull(base);
        if (nonNull == Type.NOTHING && base != Type.NOTHING) {
            errors.report("Cannot make null non-nullable: null", at);
            return Type.ERROR;
        }
        return nonNull;
    }

    private static Type resolveStandaloneSimple(
            AstType.Simple simple, AxiomParser.ErrorSink errors) {
        List<String> path = simple.path();
        Type base = null;
        if (path.size() == 1) {
            String name = path.getFirst();
            base =
                    switch (name) {
                        case "byte" -> Type.BYTE;
                        case "short" -> Type.SHORT;
                        case "int" -> Type.INT;
                        case "long" -> Type.LONG;
                        case "float16" -> Type.FLOAT16;
                        case "bfloat16" -> Type.BFLOAT16;
                        case "float" -> Type.FLOAT;
                        case "double" -> Type.DOUBLE;
                        case "bool" -> Type.BOOL;
                        case "char" -> Type.CHAR;
                        case "string" -> Type.STRING;
                        case "exception" ->
                                new JavaInstanceType(
                                        org.babblelang.runtime.jvm.BabbleException.class);
                        case "any" -> Type.ANY;
                        case "void" -> Type.NULL;
                        case "array", "slice" -> {
                            AstType.TypeArgs ta = simple.typeArgs();
                            Type elem = Type.NULLABLE_ANY;
                            if (ta != null && !ta.args().isEmpty()) {
                                AstType argType = ScopeAnalysis.typeArgType(ta.args().getFirst());
                                if (argType != null) {
                                    elem = resolveStandaloneType(argType, errors);
                                }
                            }
                            yield "slice".equals(name)
                                    ? new Type.Slice(elem)
                                    : new Type.Array(elem);
                        }
                        default -> null;
                    };
            if (base != null && simple.bounds() != null) {
                base = ScalarBoundParser.parseType(base, simple.bounds(), simple, errors::report);
            }
        }
        if (base == null) {
            Class<?> cls = JavaTypeBridge.loadClass(String.join(".", path));
            if (cls != null) {
                List<Type> args = new ArrayList<>();
                AstType.TypeArgs ta = simple.typeArgs();
                if (ta != null) {
                    for (AstType.TypeArg arg : ta.args()) {
                        AstType at = ScopeAnalysis.typeArgType(arg);
                        if (at != null) {
                            args.add(resolveStandaloneType(at, errors));
                        }
                    }
                }
                base = args.isEmpty() ? new JavaInstanceType(cls) : new JavaInstanceType(cls, args);
            }
        }
        if (base == null) {
            errors.report("Unknown type in axiom: " + String.join(".", path), simple);
            return Type.ERROR;
        }
        return applyStandaloneNullMod(base, simple.nullMod(), simple, errors);
    }

    private static FunctionType parseStandaloneFunctionType(
            AstType.Function fnCtx, AxiomParser.ErrorSink errors) {
        return buildFunctionType(
                effectPrefixWords(fnCtx.effects()),
                "<builtin>",
                fnCtx.params(),
                fnCtx.returnType(),
                fnCtx,
                t -> resolveStandaloneType(t, errors),
                errors);
    }

    private static List<AstExpr.WordToken> effectPrefixWords(AstExpr.EffectPrefix prefix) {
        if (prefix == null) {
            return List.of();
        }
        List<AstExpr.WordToken> words = new ArrayList<>();
        if (prefix.axiomToken() != null) {
            words.add(prefix.axiomToken());
        }
        if (prefix.mutability() != null) {
            words.add(prefix.mutability());
        }
        if (prefix.sharing() != null) {
            words.add(prefix.sharing());
        }
        if (prefix.purity() != null) {
            words.add(prefix.purity());
        }
        if (prefix.nothrowToken() != null) {
            words.add(prefix.nothrowToken());
        }
        if (prefix.threadsafeToken() != null) {
            words.add(prefix.threadsafeToken());
        }
        words.addAll(prefix.algebraicMods());
        return List.copyOf(words);
    }

    static void recordWasmImportSpec(
            AstExpr.Axiom ctx,
            FunctionType fn,
            LoweringMetadata lowering,
            AxiomParser.ErrorSink errors) {
        String mod = AxiomParser.wasmImportModule(ctx);
        String name = AxiomParser.wasmImportName(ctx);
        int n = fn.parameters().size();
        PrimitiveKind[] pKinds = new PrimitiveKind[n];
        boolean[] pStrings = new boolean[n];
        boolean[] pByteArrays = new boolean[n];
        for (int i = 0; i < n; i++) {
            Type pt = fn.parameters().get(i).type();
            pKinds[i] = PrimitiveKind.of(pt);
            pStrings[i] = pt == Type.STRING || Type.withoutNull(pt) == Type.STRING;
            pByteArrays[i] = isByteArrayType(pt);
        }
        Type rt = fn.result();
        PrimitiveKind rKind = PrimitiveKind.of(rt);
        boolean rStr = rt == Type.STRING || Type.withoutNull(rt) == Type.STRING;
        boolean rBytes = isByteArrayType(rt);
        boolean rVoid = rt == Type.NULL;
        int line = ctx.line();
        LoweringTargets.WasmImportSpec spec =
                new LoweringTargets.WasmImportSpec(
                        mod, name, pKinds, pStrings, pByteArrays, rKind, rStr, rBytes, rVoid, line);
        LoweringTargets.WasmImportSpec existing = lowering.wasmImport(mod, name);
        if (existing != null && !existing.sameSignature(spec)) {
            errors.report("Conflicting wasm import signature: wasm." + mod + "." + name, ctx);
            return;
        }
        lowering.addWasmImport(spec);
    }

    private static boolean isByteArrayType(Type t) {
        return Type.withoutNull(t) instanceof Type.Array arr && arr.element() == Type.BYTE;
    }

    static Type resolveWasmNamespace(
            ScopeNode scope, java.util.function.BiFunction<AstExpr.Axiom, ScopeNode, Type> parser) {
        Map<String, Map<String, Type>> mods = new LinkedHashMap<>();
        for (ScopeNode s = scope; s != null; s = s.parent) {
            for (var modEntry : s.wasmAxioms.entrySet()) {
                Map<String, Type> fnMap =
                        mods.computeIfAbsent(modEntry.getKey(), k -> new LinkedHashMap<>());
                for (var fnEntry : modEntry.getValue().entrySet()) {
                    if (!fnMap.containsKey(fnEntry.getKey())) {
                        if (parser.apply(fnEntry.getValue(), s) instanceof FunctionType fn) {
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
                            ModuleDescriptor.synthetic("wasm." + e.getKey(), e.getValue())));
        }
        return new Type.Module(ModuleDescriptor.synthetic("wasm", topMembers));
    }
}
