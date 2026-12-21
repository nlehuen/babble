package org.babblelang.analysis;

import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.babblelang.analysis.AxiomData.ClassAxiom;
import org.babblelang.analysis.AxiomData.MemberAxiom;
import org.babblelang.analysis.AxiomData.MemberKind;
import org.babblelang.analysis.AxiomData.ReturnBound;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Parser and canonical-order checker turning ANTLR {@code .ba} axiom expressions into {@link
 * AxiomData} records ({@code BIP019} §3, split from {@link AxiomData} by BIP036 and BIP054).
 */
final class AxiomParser {
    private AxiomParser() {}

    // ================================================================ Parsing

    /** Diagnostic callback for axiom parsing errors. */
    @FunctionalInterface
    interface ErrorSink {
        void report(String message, ParserRuleContext at);
    }

    /** Optional class resolver (for user programs with imported Java packages). */
    @FunctionalInterface
    interface ClassResolver {
        Class<?> resolve(List<String> path);
    }

    /** Result of parsing one {@link BabbleParser.AxiomExpressionContext}. */
    record ParsedAxiom(
            ClassAxiom classAxiom,
            MemberAxiom memberAxiom,
            String babbleName,
            Type.Function babbleType) {
        boolean isJava() {
            return classAxiom != null || memberAxiom != null;
        }
    }

    /**
     * Parses a single {@link BabbleParser.AxiomExpressionContext} into either a Java class axiom, a
     * Java member axiom, or a Babble name axiom.
     */
    static ParsedAxiom parse(
            BabbleParser.AxiomExpressionContext ctx,
            ClassResolver classResolver,
            boolean curated,
            ErrorSink errors) {
        List<String> targetPath = targetPathOf(ctx.target);
        BabbleParser.AxiomTypeContext typeCtx = ctx.axiomType();
        if (typeCtx.CLASS() != null) {
            Class<?> targetClass = resolveClass(targetPath, classResolver);
            if (targetClass == null) {
                errors.report(
                        "Unknown class in axiom: " + String.join(".", targetPath), ctx.target);
                return null;
            }
            Map<String, String> classTypeVars =
                    buildClassTypeVars(ctx.typeParameters(), targetClass, errors);
            boolean exact = false;
            boolean nullMarked = false;
            boolean immutable = false;
            boolean unordered = false;
            boolean send = false;
            boolean sync = false;
            for (org.antlr.v4.runtime.Token w : typeCtx.classWords) {
                String text = w.getText();
                switch (text) {
                    case "exact" -> {
                        if (exact) errors.report("Duplicate axiom class modifier: exact", ctx);
                        exact = true;
                    }
                    case "notnull" -> {
                        if (nullMarked)
                            errors.report("Duplicate axiom class modifier: notnull", ctx);
                        nullMarked = true;
                    }
                    case "immutable" -> {
                        if (immutable)
                            errors.report("Duplicate axiom class modifier: immutable", ctx);
                        immutable = true;
                    }
                    case "unordered" -> {
                        if (unordered)
                            errors.report("Duplicate axiom class modifier: unordered", ctx);
                        unordered = true;
                    }
                    case "send" -> {
                        if (send) errors.report("Duplicate axiom class modifier: send", ctx);
                        send = true;
                    }
                    case "sync" -> {
                        if (sync) errors.report("Duplicate axiom class modifier: sync", ctx);
                        sync = true;
                    }
                    default -> errors.report("Unknown axiom class modifier: " + text, ctx);
                }
            }
            List<MemberAxiom> members = new ArrayList<>();
            if (typeCtx.instanceMembers != null) {
                parseMemberSection(
                        typeCtx.instanceMembers,
                        targetClass,
                        MemberKind.INSTANCE,
                        exact,
                        classTypeVars,
                        classResolver,
                        curated,
                        members,
                        errors);
            }
            if (typeCtx.staticMembers != null) {
                parseMemberSection(
                        typeCtx.staticMembers,
                        targetClass,
                        MemberKind.STATIC,
                        exact,
                        classTypeVars,
                        classResolver,
                        curated,
                        members,
                        errors);
            }
            return new ParsedAxiom(
                    new ClassAxiom(
                            targetClass,
                            exact,
                            nullMarked,
                            immutable,
                            unordered,
                            send || sync || immutable,
                            sync || immutable,
                            List.copyOf(members)),
                    null,
                    null,
                    null);
        }

        if (typeCtx.axiomValueType() != null) {
            if (targetPath.size() != 1) {
                errors.report(
                        "Value axiom must target a Babble name: " + String.join(".", targetPath),
                        ctx.target);
                return null;
            }
            if (ctx.EXPORT() != null) {
                errors.report(
                        "Axiom about a Babble name cannot be exported: " + targetPath.get(0), ctx);
                return null;
            }
            if (ctx.typeParameters() != null) {
                errors.report(
                        "Value axiom cannot declare type parameters: " + targetPath.get(0),
                        ctx.typeParameters());
                return null;
            }
            return new ParsedAxiom(null, null, targetPath.get(0), null);
        }

        // Function axiom: either `axiom java.pkg.Class.member: fn ...` or `axiom babbleName: fn
        // ...`
        if (targetPath.size() == 1) {
            // Babble name axiom (BIP019 §2.3 / P7)
            if (ctx.EXPORT() != null) {
                errors.report(
                        "Axiom about a Babble name cannot be exported: " + targetPath.get(0), ctx);
                return null;
            }
            if (typeCtx.axiomEffectPrefix() != null) {
                for (BabbleParser.AxiomEffectWordContext w :
                        typeCtx.axiomEffectPrefix().axiomEffectWord()) {
                    if ("...".equals(w.getText())) {
                        errors.report("... is only valid on Java axioms: " + targetPath.get(0), w);
                        return null;
                    }
                }
            }
            if (typeCtx.fnTypeParameters() == null) {
                errors.report(
                        "Axiom about a Babble name requires a signature: " + targetPath.get(0),
                        ctx);
                return null;
            }
            return new ParsedAxiom(null, null, targetPath.get(0), null);
        }

        List<String> ownerPath = targetPath.subList(0, targetPath.size() - 1);
        String memberName = targetPath.get(targetPath.size() - 1);
        Class<?> ownerClass = resolveClass(ownerPath, classResolver);
        if (ownerClass == null) {
            errors.report("Unknown class in axiom: " + String.join(".", ownerPath), ctx.target);
            return null;
        }
        Map<String, String> classTypeVars =
                buildClassTypeVars(ctx.typeParameters(), ownerClass, errors);
        MemberKind kind = "new".equals(memberName) ? MemberKind.STATIC : MemberKind.ANY;
        MemberAxiom member =
                parseFnAxiom(
                        typeCtx,
                        ownerClass,
                        memberName,
                        kind,
                        false,
                        classTypeVars,
                        classResolver,
                        curated,
                        errors);
        if (member == null) {
            return null;
        }
        return new ParsedAxiom(null, member, null, null);
    }

    private static void parseMemberSection(
            BabbleParser.AxiomMembersContext section,
            Class<?> ownerClass,
            MemberKind kind,
            boolean exact,
            Map<String, String> classTypeVars,
            ClassResolver classResolver,
            boolean curated,
            List<MemberAxiom> out,
            ErrorSink errors) {
        for (BabbleParser.AxiomMemberContext mCtx : section.axiomMember()) {
            String memberName = mCtx.memberName() != null ? mCtx.memberName().getText() : "*";
            if (mCtx.axiomType().FN() == null) {
                errors.report("Axiom member must be a function type: " + memberName, mCtx);
                continue;
            }
            if ("new".equals(memberName) && kind == MemberKind.INSTANCE) {
                errors.report(
                        "Constructor axiom new must be declared in static (...): "
                                + ownerClass.getName(),
                        mCtx);
                continue;
            }
            MemberAxiom member =
                    parseFnAxiom(
                            mCtx.axiomType(),
                            ownerClass,
                            memberName,
                            kind,
                            exact,
                            classTypeVars,
                            classResolver,
                            curated,
                            errors);
            if (member != null) {
                out.add(member);
            }
        }
    }

    static MemberAxiom parseFnAxiom(
            BabbleParser.AxiomTypeContext typeCtx,
            Class<?> ownerClass,
            String memberName,
            MemberKind kind,
            boolean exact,
            Map<String, String> classTypeVars,
            ClassResolver classResolver,
            boolean curated,
            ErrorSink errors) {
        BabbleParser.AxiomEffectPrefixContext prefix = typeCtx.axiomEffectPrefix();
        BabbleParser.FnTypeParametersContext fnParams = typeCtx.fnTypeParameters();
        BabbleParser.TypeContext retTypeCtx = typeCtx.type();
        if (prefix == null && fnParams == null && retTypeCtx == null) {
            errors.report("Empty axiom: " + ownerClass.getName() + "." + memberName, typeCtx);
            return null;
        }

        boolean io = false;
        boolean inferredEffects = false;
        boolean volatileEff = false;
        boolean explicitPure = false;
        boolean explicitConstReceiver = false;
        boolean mutReceiver = false;
        boolean explicitBorrowedReceiver = false;
        boolean sharedReceiver = false;
        boolean nothrow = false;
        boolean threadsafe = false;
        boolean uniqueReturn =
                retTypeCtx != null
                        && retTypeCtx.capPrefix() != null
                        && retTypeCtx.capPrefix().UNIQUE() != null;
        boolean view = false;
        boolean shallow = false;
        boolean storesCallback = false;
        boolean aliasesElements = false;
        boolean fresh = false;
        boolean foldable = false;
        ReturnBound returnBound = ReturnBound.NONE;
        EnumSet<Effect> algebraic = EnumSet.noneOf(Effect.class);

        if (prefix != null) {
            for (BabbleParser.AxiomEffectWordContext w : prefix.axiomEffectWord()) {
                String text = w.getText();
                switch (text) {
                    case "io" -> io = true;
                    case "..." -> inferredEffects = true;
                    case "volatile" -> volatileEff = true;
                    case "pure" -> explicitPure = true;
                    case "const" -> explicitConstReceiver = true;
                    case "borrowed" -> explicitBorrowedReceiver = true;
                    case "mut" -> mutReceiver = true;
                    case "shared" -> sharedReceiver = true;
                    case "nothrow" -> nothrow = true;
                    case "threadsafe" -> threadsafe = true;
                    case "unique" -> uniqueReturn = true;
                    case "idempotent" -> algebraic.add(Effect.IDEMPOTENT);
                    case "commutative" -> algebraic.add(Effect.COMMUTATIVE);
                    case "associative" -> algebraic.add(Effect.ASSOCIATIVE);
                    case "monotone" -> algebraic.add(Effect.MONOTONE);
                    case "injective" -> algebraic.add(Effect.INJECTIVE);
                    case "view" -> view = true;
                    case "shallow" -> shallow = true;
                    case "storesCallback" -> storesCallback = true;
                    case "fresh" -> {
                        fresh = true;
                        uniqueReturn = true;
                    }
                    case "aliasesElements" -> aliasesElements = true;
                    case "foldable" -> foldable = true;
                    case "nonneg", "positive", "nonzero" -> {
                        ReturnBound rb =
                                switch (text) {
                                    case "nonneg" -> ReturnBound.NONNEG;
                                    case "positive" -> ReturnBound.POSITIVE;
                                    default -> ReturnBound.NONZERO;
                                };
                        if (returnBound != ReturnBound.NONE && returnBound != rb) {
                            errors.report("Conflicting return bound modifier: " + text, w);
                        }
                        returnBound = rb;
                    }
                    default -> errors.report("Unknown effect modifier: " + text, w);
                }
            }
        }

        if (explicitConstReceiver && mutReceiver) {
            errors.report("const and mut cannot be combined", prefix);
        }
        if (explicitBorrowedReceiver && sharedReceiver) {
            errors.report("borrowed and shared cannot be combined", prefix);
        }
        if (io
                && (inferredEffects
                        || explicitPure
                        || volatileEff
                        || mutReceiver
                        || sharedReceiver
                        || nothrow
                        || !algebraic.isEmpty()
                        || view
                        || shallow
                        || fresh
                        || foldable
                        || returnBound != ReturnBound.NONE)) {
            errors.report(
                    "io cannot be combined with other effect modifiers in axiom: "
                            + ownerClass.getName()
                            + "."
                            + memberName,
                    typeCtx);
        }
        boolean reportedInferredConflict = false;
        if (inferredEffects
                && (io
                        || explicitPure
                        || volatileEff
                        || mutReceiver
                        || sharedReceiver
                        || nothrow
                        || threadsafe
                        || uniqueReturn
                        || !algebraic.isEmpty()
                        || view
                        || shallow
                        || fresh
                        || foldable
                        || returnBound != ReturnBound.NONE)) {
            errors.report(
                    "... cannot be combined with effect modifiers in axiom: "
                            + ownerClass.getName()
                            + "."
                            + memberName,
                    typeCtx);
            reportedInferredConflict = true;
        }
        if (inferredEffects && fnParams == null && retTypeCtx == null) {
            errors.report(
                    "... requires a signature or return type in axiom: "
                            + ownerClass.getName()
                            + "."
                            + memberName,
                    typeCtx);
        }
        if ("new".equals(memberName) && retTypeCtx != null) {
            errors.report(
                    "Constructor axiom new cannot declare a return type: " + ownerClass.getName(),
                    typeCtx);
        }
        if (explicitPure && (mutReceiver || volatileEff)) {
            errors.report(
                    "pure cannot be combined with mut or volatile in axiom: "
                            + ownerClass.getName()
                            + "."
                            + memberName,
                    typeCtx);
        }

        Map<String, String> allTypeVars = new LinkedHashMap<>(classTypeVars);
        if (typeCtx.typeParameters() != null) {
            for (TerminalNode id : ScopeAnalysis.typeParamIds(typeCtx.typeParameters())) {
                allTypeVars.put(id.getText(), "Ljava/lang/Object;");
            }
        }

        boolean hasSignature = fnParams != null;
        List<String> paramDescriptors = List.of();
        JavaNullability.Nullness[] paramNullness = new JavaNullability.Nullness[0];
        JavaNullability.Nullness[] paramElementNullness = new JavaNullability.Nullness[0];
        boolean[] mutParams = new boolean[0];
        boolean[] borrowParams = new boolean[0];
        boolean[] uniqueParams = new boolean[0];
        boolean[] sharedParams = new boolean[0];
        IntBounds[] paramScalarBounds = new IntBounds[0];
        String returnDescriptor = null;
        JavaNullability.Nullness returnNullness = null;
        JavaNullability.Nullness returnElementNullness = null;
        IntBounds returnScalarBounds = null;
        boolean anyParamMut = false;
        boolean anyParamEffectMod = false;

        if (hasSignature) {
            List<BabbleParser.FnTypeParamContext> params = fnParams.fnTypeParam();
            int n = params.size();
            List<String> descs = new ArrayList<>(n);
            paramNullness = new JavaNullability.Nullness[n];
            paramElementNullness = new JavaNullability.Nullness[n];
            paramScalarBounds = new IntBounds[n];
            mutParams = new boolean[n];
            borrowParams = new boolean[n];
            uniqueParams = new boolean[n];
            sharedParams = new boolean[n];
            for (int i = 0; i < n; i++) {
                BabbleParser.FnTypeParamContext p = params.get(i);
                BabbleParser.CapPrefixContext cap = p.type() != null ? p.type().capPrefix() : null;
                boolean pMut = cap != null && cap.MUT() != null;
                boolean pShared = cap != null && cap.SHARED() != null;
                boolean pUnique = cap != null && cap.UNIQUE() != null;
                mutParams[i] = pMut;
                sharedParams[i] = pShared;
                uniqueParams[i] = pUnique;
                borrowParams[i] = !pShared && !pUnique;
                anyParamMut |= pMut;
                anyParamEffectMod |= (pMut || pShared || pUnique);
                TypeErasure te = eraseType(p.type(), allTypeVars, classResolver, errors);
                descs.add(te.descriptor());
                paramNullness[i] = te.nullness();
                paramElementNullness[i] = te.elementNullness();
                paramScalarBounds[i] = te.scalarBounds();
            }
            paramDescriptors = List.copyOf(descs);
        }
        if (inferredEffects && anyParamEffectMod && !reportedInferredConflict) {
            errors.report(
                    "... cannot be combined with effect modifiers in axiom: "
                            + ownerClass.getName()
                            + "."
                            + memberName,
                    typeCtx);
        }
        if (retTypeCtx != null && !"new".equals(memberName)) {
            TypeErasure ret = eraseType(retTypeCtx, allTypeVars, classResolver, errors);
            returnDescriptor = ret.descriptor();
            returnNullness = ret.nullness();
            returnElementNullness = ret.elementNullness();
            returnScalarBounds = ret.scalarBounds();
        }

        EffectSet effectSet;
        if (inferredEffects) {
            effectSet = EffectSet.EMPTY;
        } else if (io) {
            if (threadsafe) {
                EnumSet<Effect> ts = EnumSet.of(Effect.THREADSAFE);
                effectSet =
                        new EffectSet(
                                ts, ts, false, false, false, false, false, false, true, false,
                                true);
            } else {
                effectSet = EffectSet.IO_DECLARED;
            }
        } else {
            EnumSet<Effect> effs = EnumSet.copyOf(algebraic);
            effs.add(Effect.HERMETIC);
            if (!volatileEff) {
                effs.add(Effect.DETERMINISTIC);
            }
            if (!mutReceiver && !anyParamMut) {
                effs.add(Effect.PURE);
            }
            if (nothrow) {
                effs.add(Effect.NOTHROW);
            }
            if (threadsafe || (curated && !volatileEff && !mutReceiver && !anyParamMut)) {
                effs.add(Effect.THREADSAFE);
            }
            boolean isCtor = "new".equals(memberName);
            boolean borrowThis = !sharedReceiver;
            boolean terminating = curated && !isCtor;
            effectSet =
                    new EffectSet(
                            effs,
                            effs,
                            mutReceiver && !isCtor,
                            borrowThis,
                            sharedReceiver,
                            uniqueReturn,
                            uniqueReturn,
                            terminating,
                            false,
                            volatileEff,
                            true);
        }

        boolean[] readParams = new boolean[paramDescriptors.size()];
        Arrays.fill(readParams, true);
        Set<Integer> callingParams = Set.of();
        if (prefix != null && prefix.callingClause() != null && hasSignature) {
            List<BabbleParser.FnTypeParamContext> ps = fnParams.fnTypeParam();
            Set<Integer> idxs = new HashSet<>();
            for (BabbleParser.IdentContext id : prefix.callingClause().ident()) {
                for (int i = 0; i < ps.size(); i++) {
                    if (ps.get(i).ident() != null
                            && ps.get(i).ident().getText().equals(id.getText())) {
                        idxs.add(i);
                    }
                }
            }
            callingParams = Set.copyOf(idxs);
        }
        return new MemberAxiom(
                ownerClass,
                memberName,
                kind,
                exact,
                hasSignature,
                inferredEffects,
                paramDescriptors,
                returnDescriptor,
                paramNullness,
                paramElementNullness,
                returnNullness,
                returnElementNullness,
                effectSet,
                mutReceiver,
                !sharedReceiver,
                sharedReceiver,
                mutParams,
                borrowParams,
                uniqueParams,
                sharedParams,
                view,
                shallow,
                fresh,
                foldable,
                returnBound,
                paramScalarBounds,
                returnScalarBounds,
                nothrow,
                true,
                readParams,
                curated,
                callingParams,
                storesCallback,
                aliasesElements);
    }

    static Map<String, String> buildClassTypeVars(
            BabbleParser.TypeParametersContext tpCtx, Class<?> targetClass, ErrorSink errors) {
        if (tpCtx == null) {
            return Map.of();
        }
        Map<String, String> vars = new LinkedHashMap<>();
        TypeVariable<?>[] reflected = targetClass.getTypeParameters();
        List<TerminalNode> ids = ScopeAnalysis.typeParamIds(tpCtx);
        for (int i = 0; i < ids.size(); i++) {
            String name = ids.get(i).getText();
            String boundDesc = "Ljava/lang/Object;";
            if (i < reflected.length) {
                java.lang.reflect.Type[] bounds = reflected[i].getBounds();
                if (bounds.length > 0 && bounds[0] instanceof Class<?> bCls) {
                    boundDesc = AxiomData.jvmDescriptor(bCls);
                } else if (bounds.length > 0
                        && bounds[0] instanceof java.lang.reflect.ParameterizedType pt
                        && pt.getRawType() instanceof Class<?> raw) {
                    boundDesc = AxiomData.jvmDescriptor(raw);
                }
            }
            if (vars.put(name, boundDesc) != null) {
                errors.report("Duplicate type parameter in axiom: " + name, tpCtx);
            }
        }
        return vars;
    }

    static List<String> targetPathOf(BabbleParser.AxiomTargetContext target) {
        List<String> path = new ArrayList<>();
        if (target.ident() != null) {
            path.add(target.ident().getText());
        } else if (target.coreScalarKeyword() != null) {
            path.add(target.coreScalarKeyword().getText());
        }
        for (BabbleParser.MemberNameContext m : target.memberName()) {
            path.add(m.getText());
        }
        return path;
    }

    private static Class<?> resolveClass(List<String> path, ClassResolver resolver) {
        if (path.isEmpty()) {
            return null;
        }
        if (resolver != null) {
            return resolver.resolve(path);
        }
        return JavaTypeBridge.loadClass(String.join(".", path));
    }

    // ================================================================ Type Erasure & Nullness

    record TypeErasure(
            String descriptor,
            JavaNullability.Nullness nullness,
            boolean isTypeVar,
            JavaNullability.Nullness elementNullness,
            boolean isNull,
            IntBounds scalarBounds) {
        TypeErasure(String descriptor, JavaNullability.Nullness nullness, boolean isTypeVar) {
            this(descriptor, nullness, isTypeVar, null, false, null);
        }

        TypeErasure(
                String descriptor,
                JavaNullability.Nullness nullness,
                boolean isTypeVar,
                JavaNullability.Nullness elementNullness) {
            this(descriptor, nullness, isTypeVar, elementNullness, false, null);
        }

        TypeErasure(
                String descriptor,
                JavaNullability.Nullness nullness,
                boolean isTypeVar,
                JavaNullability.Nullness elementNullness,
                boolean isNull) {
            this(descriptor, nullness, isTypeVar, elementNullness, isNull, null);
        }
    }

    static TypeErasure eraseType(
            BabbleParser.TypeContext typeCtx,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors) {
        return eraseType(typeCtx, typeVars, classResolver, errors, false);
    }

    private static TypeErasure eraseType(
            BabbleParser.TypeContext typeCtx,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors,
            boolean outerNullSpecified) {
        // Group operands split by '|' (union) vs '&' (intersection).
        BabbleParser.UnionTypeContext union = typeCtx.unionType();
        List<List<BabbleParser.NullableTypeContext>> unionMembers =
                new ArrayList<>(union.intersectionType().size());
        for (BabbleParser.IntersectionTypeContext inter : union.intersectionType()) {
            unionMembers.add(inter.nullableType());
        }

        boolean hasNull = false;
        for (List<BabbleParser.NullableTypeContext> group : unionMembers) {
            if (group.size() == 1
                    && group.get(0) instanceof BabbleParser.NonParenTypeContext npt
                    && npt.nonParenNullableType() instanceof BabbleParser.NullTypeContext) {
                hasNull = true;
            }
        }
        boolean memberNullSpecified = outerNullSpecified || hasNull;

        List<TypeErasure> nonNullMembers = new ArrayList<>();
        for (List<BabbleParser.NullableTypeContext> group : unionMembers) {
            if (group.size() == 1) {
                BabbleParser.NullableTypeContext single = group.get(0);
                if (single instanceof BabbleParser.NonParenTypeContext npt
                        && npt.nonParenNullableType() instanceof BabbleParser.NullTypeContext) {
                    continue;
                }
                nonNullMembers.add(
                        eraseNullable(
                                single, typeVars, classResolver, errors, memberNullSpecified));
            } else {
                // Intersection A & B erases to its first operand (BIP022).
                TypeErasure first =
                        eraseNullable(
                                group.get(0), typeVars, classResolver, errors, memberNullSpecified);
                for (int i = 1; i < group.size(); i++) {
                    eraseNullable(
                            group.get(i), typeVars, classResolver, errors, memberNullSpecified);
                }
                nonNullMembers.add(first);
            }
        }
        if (nonNullMembers.isEmpty()) {
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.NULLABLE, false, null, true);
        }
        if (nonNullMembers.size() == 1) {
            TypeErasure only = nonNullMembers.get(0);
            if (hasNull) {
                return new TypeErasure(
                        boxDescriptor(only.descriptor()),
                        JavaNullability.Nullness.NULLABLE,
                        false,
                        only.elementNullness(),
                        only.isNull(),
                        only.scalarBounds());
            }
            return only;
        }
        // Multi-member union erases to Object.
        boolean allNull = nonNullMembers.stream().allMatch(TypeErasure::isNull);
        boolean anyNullable =
                hasNull
                        || nonNullMembers.stream()
                                .anyMatch(m -> m.nullness() == JavaNullability.Nullness.NULLABLE);
        return new TypeErasure(
                "Ljava/lang/Object;",
                anyNullable ? JavaNullability.Nullness.NULLABLE : JavaNullability.Nullness.NON_NULL,
                false,
                null,
                allNull);
    }

    private static TypeErasure eraseNullable(
            BabbleParser.NullableTypeContext ctx,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors,
            boolean outerNullSpecified) {
        if (ctx instanceof BabbleParser.ParenTypeContext paren) {
            boolean hasMod = paren.nullMod != null;
            TypeErasure inner =
                    eraseType(
                            paren.type(),
                            typeVars,
                            classResolver,
                            errors,
                            outerNullSpecified || hasMod);
            if (hasMod) {
                if (paren.nullMod.getType() == BabbleLexer.QUESTION) {
                    return new TypeErasure(
                            boxDescriptor(inner.descriptor()),
                            JavaNullability.Nullness.NULLABLE,
                            false,
                            inner.elementNullness(),
                            inner.isNull(),
                            inner.scalarBounds());
                }
                if (inner.isNull()) {
                    errors.report("Cannot make null non-nullable: null", paren);
                    return new TypeErasure(
                            "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
                }
                if (isPrimitiveDescriptor(inner.descriptor())) {
                    errors.report(
                            "Primitive type does not take ! in axiom: " + paren.getText(), paren);
                    return new TypeErasure(
                            inner.descriptor(), JavaNullability.Nullness.NON_NULL, false);
                }
                return new TypeErasure(
                        inner.descriptor(),
                        JavaNullability.Nullness.NON_NULL,
                        false,
                        inner.elementNullness());
            }
            return inner;
        }
        return eraseNonParen(
                ((BabbleParser.NonParenTypeContext) ctx).nonParenNullableType(),
                typeVars,
                classResolver,
                errors,
                outerNullSpecified);
    }

    private static TypeErasure eraseArrayElement(
            BabbleParser.SimpleTypeContext simple,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors) {
        BabbleParser.TypeArgumentsContext ta = simple.typeArguments();
        if (ta == null) {
            errors.report("Missing type arguments: array", simple);
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        if (ta.nonParenNullableType() != null) {
            // Wrap in a synthetic evaluation of the single non-paren type.
            return eraseNonParen(ta.nonParenNullableType(), typeVars, classResolver, errors, false);
        }
        if (ta.typeArg().size() != 1) {
            errors.report(
                    "Wrong number of type arguments: expected 1, got " + ta.typeArg().size(),
                    simple);
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        BabbleParser.TypeContext arg0 = ScopeAnalysis.typeArgType(ta.typeArg(0));
        if (arg0 == null) {
            errors.report("Expected type argument for array", ta.typeArg(0));
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        return eraseType(arg0, typeVars, classResolver, errors, false);
    }

    private static TypeErasure eraseNonParen(
            BabbleParser.NonParenNullableTypeContext primary,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors,
            boolean outerNullSpecified) {
        if (primary instanceof BabbleParser.NullTypeContext) {
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.NULLABLE, false, null, true);
        }
        if (primary instanceof BabbleParser.FunctionTypeContext) {
            if (!outerNullSpecified) {
                errors.report(
                        "Reference type in axiom must specify nullability with ! or ?: "
                                + primary.getText(),
                        primary);
            }
            return new TypeErasure(
                    "Lorg/babblelang/runtime/jvm/Callable;",
                    JavaNullability.Nullness.NON_NULL,
                    false);
        }
        BabbleParser.SimpleTypeContext simple =
                ((BabbleParser.NonParenSimpleContext) primary).simpleType();
        boolean nullable =
                simple.nullMod != null && simple.nullMod.getType() == BabbleLexer.QUESTION;
        boolean nonNull = simple.nullMod != null && simple.nullMod.getType() == BabbleLexer.BANG;
        boolean nullSpecified = nullable || nonNull || outerNullSpecified;
        List<String> path = ScopeAnalysis.simpleTypePath(simple);
        if (path.size() == 1) {
            String single = path.get(0);
            if (typeVars.containsKey(single)) {
                JavaNullability.Nullness tvNullness =
                        nullable
                                ? JavaNullability.Nullness.NULLABLE
                                : nonNull
                                        ? JavaNullability.Nullness.NON_NULL
                                        : JavaNullability.Nullness.PARAMETRIC;
                return new TypeErasure(
                        typeVars.get(single),
                        tvNullness,
                        tvNullness == JavaNullability.Nullness.PARAMETRIC);
            }
            if ("array".equals(single)) {
                if (!nullSpecified) {
                    errors.report(
                            "Reference type in axiom must specify nullability with ! or ?: array",
                            simple);
                }
                TypeErasure elem = eraseArrayElement(simple, typeVars, classResolver, errors);
                return new TypeErasure(
                        "[" + elem.descriptor(),
                        nullable
                                ? JavaNullability.Nullness.NULLABLE
                                : JavaNullability.Nullness.NON_NULL,
                        false,
                        elem.nullness());
            }
            String primitiveDesc =
                    switch (single) {
                        case "byte" -> nullable ? "Ljava/lang/Byte;" : "B";
                        case "short" -> nullable ? "Ljava/lang/Short;" : "S";
                        case "int" -> nullable ? "Ljava/lang/Integer;" : "I";
                        case "long" -> nullable ? "Ljava/lang/Long;" : "J";
                        case "float" -> nullable ? "Ljava/lang/Float;" : "F";
                        case "double" -> nullable ? "Ljava/lang/Double;" : "D";
                        case "bool" -> nullable ? "Ljava/lang/Boolean;" : "Z";
                        case "char" -> nullable ? "Ljava/lang/Character;" : "C";
                        case "void" -> "V";
                        default -> null;
                    };
            if (primitiveDesc != null) {
                if (nonNull) {
                    errors.report(
                            "Primitive type does not take ! in axiom: " + single + "!", simple);
                }
                IntBounds parsedBounds = null;
                if (simple.scalarBounds() != null) {
                    PrimitiveKind pk =
                            switch (single) {
                                case "byte" -> PrimitiveKind.BYTE;
                                case "short" -> PrimitiveKind.SHORT;
                                case "int" -> PrimitiveKind.INT;
                                case "long" -> PrimitiveKind.LONG;
                                case "char" -> PrimitiveKind.CHAR;
                                default -> PrimitiveKind.NONE;
                            };
                    IntBounds raw =
                            ScalarBoundParser.parseBounds(
                                    pk, simple.scalarBounds(), simple, errors::report);
                    if (raw != null && !raw.isFull(pk)) {
                        parsedBounds = raw;
                    }
                }
                return new TypeErasure(
                        primitiveDesc,
                        nullable
                                ? JavaNullability.Nullness.NULLABLE
                                : JavaNullability.Nullness.NON_NULL,
                        false,
                        null,
                        false,
                        parsedBounds);
            }
            if (simple.scalarBounds() != null) {
                errors.report(
                        "Scalar bounds require a discrete scalar type (byte, short, char, int, long), got "
                                + single,
                        simple);
            }
            String refBuiltinDesc =
                    switch (single) {
                        case "string" -> "Ljava/lang/String;";
                        case "any" -> "Ljava/lang/Object;";
                        case "list" -> "Ljava/util/List;";
                        case "set" -> "Ljava/util/Set;";
                        case "sortedset" -> "Ljava/util/SortedSet;";
                        case "map" -> "Ljava/util/Map;";
                        case "sortedmap" -> "Ljava/util/SortedMap;";
                        case "entry" -> "Ljava/util/Map$Entry;";
                        case "range" -> "Lorg/babblelang/runtime/jvm/Range;";
                        case "tensor" -> "Lorg/babblelang/runtime/tensor/Tensor;";
                        case "exception" -> "Lorg/babblelang/runtime/jvm/BabbleException;";
                        default -> null;
                    };
            if (refBuiltinDesc != null) {
                if (!nullSpecified) {
                    errors.report(
                            "Reference type in axiom must specify nullability with ! or ?: "
                                    + single,
                            simple);
                }
                validateNestedTypeArgs(simple, typeVars, classResolver, errors);
                return new TypeErasure(
                        refBuiltinDesc,
                        nullable
                                ? JavaNullability.Nullness.NULLABLE
                                : JavaNullability.Nullness.NON_NULL,
                        false);
            }
        }
        Class<?> cls = resolveClass(path, classResolver);
        if (cls == null) {
            errors.report("Unknown type: " + String.join(".", path), simple);
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        if (!nullSpecified) {
            errors.report(
                    "Reference type in axiom must specify nullability with ! or ?: "
                            + String.join(".", path),
                    simple);
        }
        validateNestedTypeArgs(simple, typeVars, classResolver, errors);
        return new TypeErasure(
                AxiomData.jvmDescriptor(cls),
                nullable ? JavaNullability.Nullness.NULLABLE : JavaNullability.Nullness.NON_NULL,
                false);
    }

    private static void validateNestedTypeArgs(
            BabbleParser.SimpleTypeContext simple,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors) {
        BabbleParser.TypeArgumentsContext ta = simple.typeArguments();
        if (ta == null) {
            return;
        }
        if (ta.nonParenNullableType() != null) {
            eraseNonParen(ta.nonParenNullableType(), typeVars, classResolver, errors, false);
        } else {
            for (BabbleParser.TypeArgContext arg : ta.typeArg()) {
                BabbleParser.TypeContext at = ScopeAnalysis.typeArgType(arg);
                if (at != null) {
                    eraseType(at, typeVars, classResolver, errors, false);
                }
            }
        }
    }

    private static boolean isPrimitiveDescriptor(String desc) {
        return desc != null && desc.length() == 1 && "BSIJFDZCV".indexOf(desc.charAt(0)) >= 0;
    }

    private static String boxDescriptor(String desc) {
        return switch (desc) {
            case "B" -> "Ljava/lang/Byte;";
            case "S" -> "Ljava/lang/Short;";
            case "I" -> "Ljava/lang/Integer;";
            case "J" -> "Ljava/lang/Long;";
            case "F" -> "Ljava/lang/Float;";
            case "D" -> "Ljava/lang/Double;";
            case "Z" -> "Ljava/lang/Boolean;";
            case "C" -> "Ljava/lang/Character;";
            default -> desc;
        };
    }

    // ================================================================ Babble-Name Axioms (§2.3,
    // BIP019-I7)

    /**
     * Whether {@code ctx} is an axiom about a single Babble name ({@code axiom foo: fn ...} or
     * {@code axiom foo: T}).
     */
    static boolean isBabbleNameAxiom(BabbleParser.AxiomExpressionContext ctx) {
        return isBabbleFunctionAxiom(ctx) || isBabbleValueAxiom(ctx);
    }

    /**
     * Whether {@code ctx} is a function axiom about a single Babble name ({@code axiom foo: fn
     * ...}).
     */
    static boolean isBabbleFunctionAxiom(BabbleParser.AxiomExpressionContext ctx) {
        return ctx != null
                && ctx.axiomType() != null
                && ctx.axiomType().FN() != null
                && ctx.target != null
                && ctx.target.memberName().isEmpty();
    }

    /** Whether {@code ctx} is a value axiom about a single Babble name ({@code axiom foo: T}). */
    static boolean isBabbleValueAxiom(BabbleParser.AxiomExpressionContext ctx) {
        return ctx != null
                && ctx.axiomType() != null
                && ctx.axiomType().axiomValueType() != null
                && ctx.target != null
                && ctx.target.memberName().isEmpty();
    }

    /**
     * Whether {@code ctx} is a WebAssembly host-import axiom ({@code axiom wasm.<mod>.<name>: fn
     * ...}, {@code BIP025-D9}).
     */
    static boolean isWasmImportAxiom(BabbleParser.AxiomExpressionContext ctx) {
        return ctx != null
                && ctx.axiomType() != null
                && ctx.axiomType().FN() != null
                && ctx.target != null
                && ctx.target.ident() != null
                && "wasm".equals(ctx.target.ident().getText())
                && ctx.target.memberName().size() == 2;
    }

    static String wasmImportModule(BabbleParser.AxiomExpressionContext ctx) {
        return isWasmImportAxiom(ctx) ? ctx.target.memberName(0).getText() : null;
    }

    static String wasmImportName(BabbleParser.AxiomExpressionContext ctx) {
        return isWasmImportAxiom(ctx) ? ctx.target.memberName(1).getText() : null;
    }

    /**
     * Returns the Babble name of a single-segment axiom target (identifier or core scalar keyword).
     */
    static String babbleName(BabbleParser.AxiomExpressionContext ctx) {
        if (!isBabbleNameAxiom(ctx)) {
            return null;
        }
        return ctx.target.ident() != null
                ? ctx.target.ident().getText()
                : ctx.target.coreScalarKeyword().getText();
    }

    /**
     * Parses a Babble-name axiom ({@code axiom foo: fn ... (params): ret}) or Wasm host-import
     * axiom ({@code axiom wasm.<mod>.<name>: fn ...}) into a {@link Type.Function} using {@code
     * typeResolver} to resolve each parameter/return {@link BabbleParser.TypeContext}.
     */
    static Type.Function parseBabbleAxiomFunction(
            BabbleParser.AxiomExpressionContext ctx,
            java.util.function.Function<BabbleParser.TypeContext, Type> typeResolver,
            ErrorSink errors) {
        return AxiomBuiltinParser.parseBabbleAxiomFunction(ctx, typeResolver, errors);
    }

    /** Standalone type resolver for {@code builtins.ba} (no {@link TypeChecker} required). */
    static Type resolveStandaloneType(BabbleParser.TypeContext ctx, ErrorSink errors) {
        return AxiomBuiltinParser.resolveStandaloneType(ctx, errors);
    }

    /**
     * Parses a {@code builtins.ba} Babble-name axiom ({@code fn ...} or {@code overload (fn ..., fn
     * ...)}) into a {@link Type.Function} or {@link Type.Overloaded}.
     */
    static Type parseBabbleBuiltinAxiom(BabbleParser.AxiomExpressionContext ctx, ErrorSink errors) {
        return AxiomBuiltinParser.parseBabbleBuiltinAxiom(ctx, errors);
    }
}
