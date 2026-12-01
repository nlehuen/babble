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
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * ANTLR4 parse-tree analyzer for {@code axiom} declarations ({@code BIP019}, {@code BIP053-P1}).
 *
 * <p>Decodes {@link BabbleParser.AxiomExpressionContext} nodes (produced by Babble's shared ANTLR4
 * parser from both curated {@code *.ba} files and user programs) into the ANTLR-free {@link
 * AxiomData} records and {@link Type.Function} signatures.
 */
final class AxiomAnalyzer {

    private AxiomAnalyzer() {}

    /** Diagnostic callback for axiom analysis errors. */
    @FunctionalInterface
    interface ErrorSink {
        void report(String message, ParserRuleContext at);
    }

    /** Optional class resolver (for user programs with imported Java packages). */
    @FunctionalInterface
    interface ClassResolver {
        Class<?> resolve(List<String> path);
    }

    /** Result of analyzing one {@link BabbleParser.AxiomExpressionContext}. */
    record ParsedAxiom(
            AxiomData.ClassAxiom classAxiom,
            AxiomData.MemberAxiom memberAxiom,
            String babbleName,
            Type.Function babbleType) {
        boolean isJava() {
            return classAxiom != null || memberAxiom != null;
        }
    }

    /**
     * Analyzes a single {@link BabbleParser.AxiomExpressionContext} into either a Java class axiom,
     * a Java member axiom, or a Babble name axiom.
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
            for (Token w : typeCtx.classWords) {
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
                    default -> errors.report("Unknown axiom class modifier: " + text, ctx);
                }
            }
            List<AxiomData.MemberAxiom> members = new ArrayList<>();
            List<BabbleParser.AxiomMembersContext> sections = typeCtx.axiomMembers();
            if (!sections.isEmpty()) {
                parseMemberSection(
                        sections.get(0),
                        targetClass,
                        AxiomData.MemberKind.INSTANCE,
                        exact,
                        classTypeVars,
                        classResolver,
                        curated,
                        members,
                        errors);
            }
            if (sections.size() > 1) {
                parseMemberSection(
                        sections.get(1),
                        targetClass,
                        AxiomData.MemberKind.STATIC,
                        exact,
                        classTypeVars,
                        classResolver,
                        curated,
                        members,
                        errors);
            }
            return new ParsedAxiom(
                    new AxiomData.ClassAxiom(
                            targetClass,
                            exact,
                            nullMarked,
                            immutable,
                            unordered,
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
        AxiomData.MemberKind kind =
                "new".equals(memberName) ? AxiomData.MemberKind.STATIC : AxiomData.MemberKind.ANY;
        AxiomData.MemberAxiom member =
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
            AxiomData.MemberKind kind,
            boolean exact,
            Map<String, String> classTypeVars,
            ClassResolver classResolver,
            boolean curated,
            List<AxiomData.MemberAxiom> out,
            ErrorSink errors) {
        for (BabbleParser.AxiomMemberContext mCtx : section.axiomMember()) {
            String memberName = mCtx.memberName() != null ? mCtx.memberName().getText() : "*";
            if (mCtx.axiomType().FN() == null) {
                errors.report("Axiom member must be a function type: " + memberName, mCtx);
                continue;
            }
            if ("new".equals(memberName) && kind == AxiomData.MemberKind.INSTANCE) {
                errors.report(
                        "Constructor axiom new must be declared in static (...): "
                                + ownerClass.getName(),
                        mCtx);
                continue;
            }
            AxiomData.MemberAxiom member =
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

    static AxiomData.MemberAxiom parseFnAxiom(
            BabbleParser.AxiomTypeContext typeCtx,
            Class<?> ownerClass,
            String memberName,
            AxiomData.MemberKind kind,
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
        boolean mutReceiver = false;
        boolean sharedReceiver = false;
        boolean nothrow = false;
        boolean explicitUnique = typeCtx.uniqueReturn != null;
        boolean uniqueReturn = explicitUnique;
        boolean view = false;
        boolean shallow = false;
        boolean storesCallback = false;
        boolean aliasesElements = false;
        boolean fresh = false;
        boolean foldable = false;
        AxiomData.ReturnBound returnBound = AxiomData.ReturnBound.NONE;
        EnumSet<Effect> algebraic = EnumSet.noneOf(Effect.class);

        if (prefix != null) {
            for (BabbleParser.AxiomEffectWordContext w : prefix.axiomEffectWord()) {
                String text = w.getText();
                switch (text) {
                    case "io" -> io = true;
                    case "..." -> inferredEffects = true;
                    case "volatile" -> volatileEff = true;
                    case "pure" -> explicitPure = true;
                    case "mut" -> mutReceiver = true;
                    case "shared" -> sharedReceiver = true;
                    case "nothrow" -> nothrow = true;
                    case "unique" -> {
                        explicitUnique = true;
                        uniqueReturn = true;
                    }
                    case "idempotent" -> algebraic.add(Effect.IDEMPOTENT);
                    case "commutative" -> algebraic.add(Effect.COMMUTATIVE);
                    case "associative" -> algebraic.add(Effect.ASSOCIATIVE);
                    case "monotone" -> algebraic.add(Effect.MONOTONE);
                    case "injective" -> algebraic.add(Effect.INJECTIVE);
                    case "view" -> view = true;
                    case "shallow" -> shallow = true;
                    case "storesCallback" -> storesCallback = true;
                    case "aliasesElements" -> aliasesElements = true;
                    case "fresh" -> {
                        fresh = true;
                        uniqueReturn = true;
                    }
                    case "foldable" -> foldable = true;
                    case "nonneg", "positive", "nonzero" -> {
                        AxiomData.ReturnBound rb =
                                switch (text) {
                                    case "nonneg" -> AxiomData.ReturnBound.NONNEG;
                                    case "positive" -> AxiomData.ReturnBound.POSITIVE;
                                    default -> AxiomData.ReturnBound.NONZERO;
                                };
                        if (returnBound != AxiomData.ReturnBound.NONE && returnBound != rb) {
                            errors.report("Conflicting return bound modifier: " + text, w);
                        }
                        returnBound = rb;
                    }
                    default -> errors.report("Unknown effect modifier: " + text, w);
                }
            }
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
                        || storesCallback
                        || aliasesElements
                        || fresh
                        || foldable
                        || returnBound != AxiomData.ReturnBound.NONE)) {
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
                        || explicitUnique
                        || !algebraic.isEmpty()
                        || view
                        || shallow
                        || storesCallback
                        || foldable
                        || returnBound != AxiomData.ReturnBound.NONE)) {
            errors.report(
                    "... cannot be combined with effect modifiers in axiom: "
                            + ownerClass.getName()
                            + "."
                            + memberName,
                    typeCtx);
            reportedInferredConflict = true;
        }
        if (inferredEffects
                && fnParams == null
                && retTypeCtx == null
                && !aliasesElements
                && !fresh) {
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
        String returnDescriptor = null;
        JavaNullability.Nullness returnNullness = null;
        JavaNullability.Nullness returnElementNullness = null;
        boolean anyParamMut = false;
        boolean anyParamEffectMod = false;

        if (hasSignature) {
            List<BabbleParser.FnTypeParamContext> params = fnParams.fnTypeParam();
            int n = params.size();
            List<String> descs = new ArrayList<>(n);
            paramNullness = new JavaNullability.Nullness[n];
            paramElementNullness = new JavaNullability.Nullness[n];
            mutParams = new boolean[n];
            borrowParams = new boolean[n];
            uniqueParams = new boolean[n];
            sharedParams = new boolean[n];
            for (int i = 0; i < n; i++) {
                BabbleParser.FnTypeParamContext p = params.get(i);
                boolean pMut = false;
                boolean pShared = false;
                boolean pUnique = false;
                for (BabbleParser.ParamModifierContext pm : p.paramModifier()) {
                    if (pm.MUT() != null) pMut = true;
                    else if (pm.SHARED() != null) pShared = true;
                    else if (pm.UNIQUE() != null) pUnique = true;
                }
                if (pShared && pUnique) {
                    errors.report("Parameter cannot be both shared and unique", p);
                }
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
        }

        EffectSet effectSet;
        if (inferredEffects) {
            effectSet = EffectSet.EMPTY;
        } else if (io) {
            effectSet = EffectSet.IO_DECLARED;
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
            for (TerminalNode id : prefix.callingClause().ID()) {
                for (int i = 0; i < ps.size(); i++) {
                    if (ps.get(i).ID() != null && ps.get(i).ID().getText().equals(id.getText())) {
                        idxs.add(i);
                    }
                }
            }
            callingParams = Set.copyOf(idxs);
        }
        return new AxiomData.MemberAxiom(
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
        if (target.ID() != null) {
            path.add(target.ID().getText());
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
            Class<?> resolved = resolver.resolve(path);
            if (resolved != null) {
                return resolved;
            }
        }
        return JavaTypeBridge.loadClass(String.join(".", path));
    }

    // ================================================================ Type Erasure & Nullness

    record TypeErasure(
            String descriptor,
            JavaNullability.Nullness nullness,
            boolean isTypeVar,
            JavaNullability.Nullness elementNullness,
            boolean isNull) {
        TypeErasure(String descriptor, JavaNullability.Nullness nullness, boolean isTypeVar) {
            this(descriptor, nullness, isTypeVar, null, false);
        }

        TypeErasure(
                String descriptor,
                JavaNullability.Nullness nullness,
                boolean isTypeVar,
                JavaNullability.Nullness elementNullness) {
            this(descriptor, nullness, isTypeVar, elementNullness, false);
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
        List<List<BabbleParser.NullableTypeContext>> unionMembers = new ArrayList<>();
        List<BabbleParser.NullableTypeContext> currentGroup = new ArrayList<>();
        for (int i = 0; i < typeCtx.getChildCount(); i++) {
            ParseTree child = typeCtx.getChild(i);
            if (child instanceof BabbleParser.NullableTypeContext nt) {
                currentGroup.add(nt);
            } else if (child instanceof TerminalNode tn
                    && tn.getSymbol().getType() == BabbleLexer.PIPE) {
                unionMembers.add(currentGroup);
                currentGroup = new ArrayList<>();
            }
        }
        unionMembers.add(currentGroup);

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
                        only.isNull());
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
                            inner.isNull());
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
        if (simple.OF() == null) {
            errors.report("Missing type arguments: array", simple);
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        if (simple.nonParenNullableType() != null) {
            return eraseNonParen(
                    simple.nonParenNullableType(), typeVars, classResolver, errors, false);
        }
        if (simple.type().size() != 1) {
            errors.report(
                    "Wrong number of type arguments: expected 1, got " + simple.type().size(),
                    simple);
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        return eraseType(simple.type(0), typeVars, classResolver, errors, false);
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
                return new TypeErasure(
                        primitiveDesc,
                        nullable
                                ? JavaNullability.Nullness.NULLABLE
                                : JavaNullability.Nullness.NON_NULL,
                        false);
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
        if (simple.OF() == null) {
            return;
        }
        if (simple.nonParenNullableType() != null) {
            eraseNonParen(simple.nonParenNullableType(), typeVars, classResolver, errors, false);
        } else {
            for (BabbleParser.TypeContext t : simple.type()) {
                eraseType(t, typeVars, classResolver, errors, false);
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
                && ctx.target.ID() != null
                && "wasm".equals(ctx.target.ID().getText())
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
        return ctx.target.ID() != null
                ? ctx.target.ID().getText()
                : ctx.target.coreScalarKeyword().getText();
    }

    /**
     * Analyzes a Babble-name axiom ({@code axiom foo: fn ... (params): ret}) or Wasm host-import
     * axiom ({@code axiom wasm.<mod>.<name>: fn ...}) into a {@link Type.Function} using {@code
     * typeResolver} to resolve each parameter/return {@link BabbleParser.TypeContext}.
     */
    static Type.Function parseBabbleAxiomFunction(
            BabbleParser.AxiomExpressionContext ctx,
            java.util.function.Function<BabbleParser.TypeContext, Type> typeResolver,
            ErrorSink errors) {
        String name =
                isWasmImportAxiom(ctx)
                        ? "wasm." + wasmImportModule(ctx) + "." + wasmImportName(ctx)
                        : babbleName(ctx);
        if (name == null) {
            return null;
        }
        if (ctx.EXPORT() != null) {
            errors.report("Axiom about a Babble name cannot be exported: " + name, ctx);
            return null;
        }
        BabbleParser.AxiomTypeContext typeCtx = ctx.axiomType();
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

        boolean io = false;
        boolean explicitVolatile = false;
        boolean mutThis = false;
        boolean sharedThis = false;
        boolean uniqueRet = typeCtx.uniqueReturn != null;
        EnumSet<Effect> explicit = EnumSet.noneOf(Effect.class);
        if (typeCtx.axiomEffectPrefix() != null) {
            for (BabbleParser.AxiomEffectWordContext w :
                    typeCtx.axiomEffectPrefix().axiomEffectWord()) {
                switch (w.getText()) {
                    case "io" -> io = true;
                    case "volatile" -> explicitVolatile = true;
                    case "pure" -> {}
                    case "mut" -> mutThis = true;
                    case "shared" -> sharedThis = true;
                    case "unique" -> uniqueRet = true;
                    case "nothrow" -> explicit.add(Effect.NOTHROW);
                    case "idempotent" -> explicit.add(Effect.IDEMPOTENT);
                    case "commutative" -> explicit.add(Effect.COMMUTATIVE);
                    case "associative" -> explicit.add(Effect.ASSOCIATIVE);
                    case "monotone" -> explicit.add(Effect.MONOTONE);
                    case "injective" -> explicit.add(Effect.INJECTIVE);
                    case "view",
                            "shallow",
                            "storesCallback",
                            "aliasesElements",
                            "fresh",
                            "foldable",
                            "nonneg",
                            "positive",
                            "nonzero" ->
                            errors.report(
                                    "Java member word '"
                                            + w.getText()
                                            + "' is not valid on a Babble name axiom: "
                                            + name,
                                    w);
                    default -> errors.report("Unknown effect word in axiom: " + w.getText(), w);
                }
            }
        }

        List<Type.Parameter> params = new ArrayList<>();
        boolean anyMutParam = false;
        int kwStart = ScopeAnalysis.keywordOnlyStart(typeCtx.fnTypeParameters());
        int index = 0;
        for (BabbleParser.FnTypeParamContext p : typeCtx.fnTypeParameters().fnTypeParam()) {
            Type pt = typeResolver.apply(p.type());
            if (pt == null) {
                pt = Type.ERROR;
            }
            boolean rest = p.rest != null;
            if (rest && ScopeAnalysis.isParamRestNullable(p) && pt != Type.ERROR) {
                pt = Type.nullable(pt);
            }
            boolean pMut = false;
            boolean pShared = false;
            boolean pUnique = false;
            for (BabbleParser.ParamModifierContext mod : p.paramModifier()) {
                switch (mod.getText()) {
                    case "mut" -> pMut = true;
                    case "shared" -> pShared = true;
                    case "unique" -> pUnique = true;
                    default -> {}
                }
            }
            anyMutParam |= pMut;
            boolean pBorrow = !pShared && !pUnique;
            String pName = p.ID() != null ? p.ID().getText() : "p" + index;
            boolean optional = p.optional != null;
            boolean keywordOnly = index >= kwStart;
            params.add(
                    new Type.Parameter(
                            pName,
                            pt,
                            optional,
                            keywordOnly,
                            rest,
                            pMut,
                            pBorrow,
                            pShared,
                            pUnique));
            index++;
        }

        Type retType =
                typeCtx.type() != null ? typeResolver.apply(typeCtx.type()) : Type.NULLABLE_ANY;
        if (retType == null) {
            retType = Type.ERROR;
        }

        EffectSet effectSet;
        if (io) {
            effectSet =
                    new EffectSet(
                            EnumSet.noneOf(Effect.class),
                            EnumSet.noneOf(Effect.class),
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
            }
            effectSet = EffectSet.ofInferred(effs, mutThis, false, uniqueRet, true);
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
        return new Type.Function(List.of(), params, retType, effectSet);
    }

    /** Standalone type resolver for {@code builtins.ba} (no {@link TypeChecker} required). */
    static Type resolveStandaloneType(BabbleParser.TypeContext ctx, ErrorSink errors) {
        if (ctx == null) {
            return Type.NULLABLE_ANY;
        }
        List<BabbleParser.NullableTypeContext> parts = ctx.nullableType();
        if (parts.size() == 1) {
            return resolveStandaloneNullable(parts.get(0), errors);
        }
        // Group '&' tighter than '|' (same precedence as TypeAnnotations).
        List<Type> unionMembers = new ArrayList<>();
        List<Type> currentInter = new ArrayList<>();
        currentInter.add(resolveStandaloneNullable(parts.get(0), errors));
        for (int i = 1; i < parts.size(); i++) {
            String op = ctx.getChild(2 * i - 1).getText();
            Type rhs = resolveStandaloneNullable(parts.get(i), errors);
            if ("&".equals(op)) {
                currentInter.add(rhs);
            } else {
                unionMembers.add(
                        currentInter.size() == 1
                                ? currentInter.get(0)
                                : Type.intersection(currentInter));
                currentInter = new ArrayList<>();
                currentInter.add(rhs);
            }
        }
        unionMembers.add(
                currentInter.size() == 1 ? currentInter.get(0) : Type.intersection(currentInter));
        return unionMembers.size() == 1 ? unionMembers.get(0) : Type.union(unionMembers);
    }

    private static Type resolveStandaloneNullable(
            BabbleParser.NullableTypeContext ctx, ErrorSink errors) {
        if (ctx instanceof BabbleParser.NonParenTypeContext nonParen) {
            return resolveStandaloneNonParen(nonParen.nonParenNullableType(), errors);
        }
        BabbleParser.ParenTypeContext paren = (BabbleParser.ParenTypeContext) ctx;
        Type base = resolveStandaloneType(paren.type(), errors);
        if (base == Type.ERROR) {
            return Type.ERROR;
        }
        if (paren.frozen != null) {
            base = Type.frozen(base);
        }
        return applyStandaloneNullMod(base, paren.nullMod, paren, errors);
    }

    private static Type applyStandaloneNullMod(
            Type base, Token nullMod, ParserRuleContext at, ErrorSink errors) {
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
            BabbleParser.NonParenNullableTypeContext ctx, ErrorSink errors) {
        if (ctx instanceof BabbleParser.NullTypeContext) {
            return Type.NULL;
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
                                Type elem =
                                        simple.nonParenNullableType() != null
                                                ? resolveStandaloneNonParen(
                                                        simple.nonParenNullableType(), errors)
                                                : !simple.type().isEmpty()
                                                        ? resolveStandaloneType(
                                                                simple.type(0), errors)
                                                        : Type.NULLABLE_ANY;
                                yield new Type.Array(elem);
                            }
                            default -> null;
                        };
            }
            if (base == null) {
                Class<?> cls = JavaTypeBridge.loadClass(String.join(".", path));
                if (cls != null) {
                    List<Type> args = new ArrayList<>();
                    if (simple.OF() != null) {
                        if (simple.nonParenNullableType() != null) {
                            args.add(
                                    resolveStandaloneNonParen(
                                            simple.nonParenNullableType(), errors));
                        } else {
                            for (BabbleParser.TypeContext ta : simple.type()) {
                                args.add(resolveStandaloneType(ta, errors));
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
            if (simple.frozen != null) {
                base = Type.frozen(base);
            }
            return applyStandaloneNullMod(base, simple.nullMod, simple, errors);
        }
        errors.report("Unsupported type in builtins axiom: " + ctx.getText(), ctx);
        return Type.ERROR;
    }
}
