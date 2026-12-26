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
import org.babblelang.analysis.AxiomData.ClassAxiom;
import org.babblelang.analysis.AxiomData.MemberAxiom;
import org.babblelang.analysis.AxiomData.MemberKind;
import org.babblelang.analysis.AxiomData.ReturnBound;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstAxiom;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.effects.Effect;

/**
 * Parser and canonical-order checker turning {@link AstExpr.Axiom} AST nodes into {@link AxiomData}
 * records ({@code BIP019} §3, split from {@link AxiomData} by BIP036 and BIP054, migrated to
 * pure-Java AST by {@code BIP015-I4}).
 */
final class AxiomParser {
    private AxiomParser() {}

    // ================================================================ Parsing

    /** Diagnostic callback for axiom parsing errors. */
    @FunctionalInterface
    interface ErrorSink {
        void report(String message, AstNode at);
    }

    /** Optional class resolver (for user programs with imported Java packages). */
    @FunctionalInterface
    interface ClassResolver {
        Class<?> resolve(List<String> path);
    }

    /** Result of parsing one {@link AstExpr.Axiom}. */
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
     * Parses a single {@link AstExpr.Axiom} into either a Java class axiom, a Java member axiom, or
     * a Babble name axiom.
     */
    static ParsedAxiom parse(
            AstExpr.Axiom ctx, ClassResolver classResolver, boolean curated, ErrorSink errors) {
        List<String> targetPath = ctx.target().segments();
        AstAxiom.AxiomType axiomType = ctx.axiomType();
        if (axiomType instanceof AstAxiom.AxiomType.Class clsType) {
            Class<?> targetClass = resolveClass(targetPath, classResolver);
            if (targetClass == null) {
                errors.report(
                        "Unknown class in axiom: " + String.join(".", targetPath), ctx.target());
                return null;
            }
            Map<String, String> classTypeVars =
                    buildClassTypeVars(ctx.typeParams(), targetClass, errors);
            boolean exact = false;
            boolean nullMarked = false;
            boolean immutable = false;
            boolean unordered = false;
            boolean send = false;
            boolean sync = false;
            for (AstExpr.WordToken w : clsType.classWords()) {
                String text = w.text();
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
            if (clsType.instanceMembers() != null) {
                parseMemberSection(
                        clsType.instanceMembers(),
                        targetClass,
                        MemberKind.INSTANCE,
                        exact,
                        classTypeVars,
                        classResolver,
                        curated,
                        members,
                        errors);
            }
            if (clsType.staticMembers() != null) {
                parseMemberSection(
                        clsType.staticMembers(),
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

        if (axiomType instanceof AstAxiom.AxiomType.Value) {
            if (targetPath.size() != 1) {
                errors.report(
                        "Value axiom must target a Babble name: " + String.join(".", targetPath),
                        ctx.target());
                return null;
            }
            if (ctx.isExport()) {
                errors.report(
                        "Axiom about a Babble name cannot be exported: " + targetPath.getFirst(),
                        ctx);
                return null;
            }
            if (!ctx.typeParams().isEmpty()) {
                errors.report(
                        "Value axiom cannot declare type parameters: " + targetPath.getFirst(),
                        ctx.typeParams().getFirst());
                return null;
            }
            return new ParsedAxiom(null, null, targetPath.getFirst(), null);
        }

        // Function axiom: either `axiom java.pkg.Class.member: fn ...` or `axiom babbleName: fn
        // ...`
        AstAxiom.AxiomType.Fn fnType = (AstAxiom.AxiomType.Fn) axiomType;
        if (targetPath.size() == 1) {
            // Babble name axiom (BIP019 §2.3 / P7)
            if (ctx.isExport()) {
                errors.report(
                        "Axiom about a Babble name cannot be exported: " + targetPath.getFirst(),
                        ctx);
                return null;
            }
            if (fnType.effectPrefix() != null) {
                for (AstExpr.WordToken w : fnType.effectPrefix().words()) {
                    if ("...".equals(w.text())) {
                        errors.report(
                                "... is only valid on Java axioms: " + targetPath.getFirst(), w);
                        return null;
                    }
                }
            }
            if (fnType.params() == null) {
                errors.report(
                        "Axiom about a Babble name requires a signature: " + targetPath.getFirst(),
                        ctx);
                return null;
            }
            return new ParsedAxiom(null, null, targetPath.getFirst(), null);
        }

        List<String> ownerPath = targetPath.subList(0, targetPath.size() - 1);
        String memberName = targetPath.getLast();
        Class<?> ownerClass = resolveClass(ownerPath, classResolver);
        if (ownerClass == null) {
            errors.report("Unknown class in axiom: " + String.join(".", ownerPath), ctx.target());
            return null;
        }
        Map<String, String> classTypeVars =
                buildClassTypeVars(ctx.typeParams(), ownerClass, errors);
        MemberKind kind = "new".equals(memberName) ? MemberKind.STATIC : MemberKind.ANY;
        MemberAxiom member =
                parseFnAxiom(
                        fnType,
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
            List<AstAxiom.AxiomMember> section,
            Class<?> ownerClass,
            MemberKind kind,
            boolean exact,
            Map<String, String> classTypeVars,
            ClassResolver classResolver,
            boolean curated,
            List<MemberAxiom> out,
            ErrorSink errors) {
        for (AstAxiom.AxiomMember mCtx : section) {
            String memberName = mCtx.name();
            if (!(mCtx.type() instanceof AstAxiom.AxiomType.Fn fnType)) {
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
                            fnType,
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
            AstAxiom.AxiomType.Fn typeCtx,
            Class<?> ownerClass,
            String memberName,
            MemberKind kind,
            boolean exact,
            Map<String, String> classTypeVars,
            ClassResolver classResolver,
            boolean curated,
            ErrorSink errors) {
        AstAxiom.AxiomEffectPrefix prefix = typeCtx.effectPrefix();
        AstType.FnTypeParams fnParams = typeCtx.params();
        AstType retTypeCtx = typeCtx.returnType();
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
        AstType.CapPrefix retCap = ScopeAnalysis.capPrefixOf(retTypeCtx);
        boolean uniqueReturn = retCap != null && retCap.isUnique();
        boolean view = false;
        boolean shallow = false;
        boolean storesCallback = false;
        boolean aliasesElements = false;
        boolean fresh = false;
        boolean foldable = false;
        ReturnBound returnBound = ReturnBound.NONE;
        EnumSet<Effect> algebraic = EnumSet.noneOf(Effect.class);

        if (prefix != null) {
            for (AstExpr.WordToken w : prefix.words()) {
                String text = w.text();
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
        for (String tvName : ScopeAnalysis.typeParamNames(typeCtx.typeParams())) {
            allTypeVars.put(tvName, "Ljava/lang/Object;");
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
            List<AstType.FnTypeParam> params = fnParams.params();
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
                AstType.FnTypeParam p = params.get(i);
                AstType.CapPrefix cap = ScopeAnalysis.capPrefixOf(p.type());
                boolean pMut = cap != null && cap.isMut();
                boolean pShared = cap != null && cap.isShared();
                boolean pUnique = cap != null && cap.isUnique();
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
            List<AstType.FnTypeParam> ps = fnParams.params();
            Set<Integer> idxs = new HashSet<>();
            for (AstExpr.WordToken id : prefix.callingClause().names()) {
                for (int i = 0; i < ps.size(); i++) {
                    if (ps.get(i).name() != null && ps.get(i).name().equals(id.text())) {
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
            List<AstType.TypeParam> typeParams, Class<?> targetClass, ErrorSink errors) {
        if (typeParams == null || typeParams.isEmpty()) {
            return Map.of();
        }
        Map<String, String> vars = new LinkedHashMap<>();
        TypeVariable<?>[] reflected = targetClass.getTypeParameters();
        List<AstType.TypeParam.Named> named = ScopeAnalysis.namedTypeParams(typeParams);
        for (int i = 0; i < named.size(); i++) {
            String name = named.get(i).name();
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
                errors.report("Duplicate type parameter in axiom: " + name, named.get(i));
            }
        }
        return vars;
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
            AstType typeCtx,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors) {
        return eraseType(typeCtx, typeVars, classResolver, errors, false);
    }

    private static TypeErasure eraseType(
            AstType typeCtx,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors,
            boolean outerNullSpecified) {
        AstType unwrapped = ScopeAnalysis.stripCapPrefix(typeCtx);
        if (unwrapped instanceof AstType.Union union) {
            boolean hasNull = false;
            for (AstType m : union.members()) {
                if (ScopeAnalysis.stripCapPrefix(m) instanceof AstType.Null) {
                    hasNull = true;
                }
            }
            boolean memberNullSpecified = outerNullSpecified || hasNull;
            List<TypeErasure> nonNullMembers = new ArrayList<>();
            for (AstType m : union.members()) {
                if (ScopeAnalysis.stripCapPrefix(m) instanceof AstType.Null) {
                    continue;
                }
                nonNullMembers.add(
                        eraseType(m, typeVars, classResolver, errors, memberNullSpecified));
            }
            if (nonNullMembers.isEmpty()) {
                return new TypeErasure(
                        "Ljava/lang/Object;", JavaNullability.Nullness.NULLABLE, false, null, true);
            }
            if (nonNullMembers.size() == 1) {
                TypeErasure only = nonNullMembers.getFirst();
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
            boolean allNull = nonNullMembers.stream().allMatch(TypeErasure::isNull);
            boolean anyNullable =
                    hasNull
                            || nonNullMembers.stream()
                                    .anyMatch(
                                            m -> m.nullness() == JavaNullability.Nullness.NULLABLE);
            return new TypeErasure(
                    "Ljava/lang/Object;",
                    anyNullable
                            ? JavaNullability.Nullness.NULLABLE
                            : JavaNullability.Nullness.NON_NULL,
                    false,
                    null,
                    allNull);
        }
        if (unwrapped instanceof AstType.Intersection inter) {
            // Intersection A & B erases to its first operand (BIP022).
            TypeErasure first =
                    eraseType(
                            inter.members().getFirst(),
                            typeVars,
                            classResolver,
                            errors,
                            outerNullSpecified);
            for (int i = 1; i < inter.members().size(); i++) {
                eraseType(
                        inter.members().get(i),
                        typeVars,
                        classResolver,
                        errors,
                        outerNullSpecified);
            }
            return first;
        }
        if (unwrapped instanceof AstType.Paren paren) {
            boolean hasMod = paren.nullMod() != AstType.NullMod.NONE;
            TypeErasure inner =
                    eraseType(
                            paren.inner(),
                            typeVars,
                            classResolver,
                            errors,
                            outerNullSpecified || hasMod);
            if (hasMod) {
                if (paren.nullMod() == AstType.NullMod.NULLABLE) {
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
                            "Primitive type does not take ! in axiom: " + AstText.compact(paren),
                            paren);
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
        if (unwrapped instanceof AstType.Null) {
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.NULLABLE, false, null, true);
        }
        if (unwrapped instanceof AstType.Function || unwrapped instanceof AstType.Overload) {
            if (!outerNullSpecified) {
                errors.report(
                        "Reference type in axiom must specify nullability with ! or ?: "
                                + AstText.compact(unwrapped),
                        unwrapped);
            }
            return new TypeErasure(
                    "Lorg/babblelang/runtime/jvm/Callable;",
                    JavaNullability.Nullness.NON_NULL,
                    false);
        }
        AstType.Simple simple = (AstType.Simple) unwrapped;
        return eraseSimple(simple, typeVars, classResolver, errors, outerNullSpecified);
    }

    private static TypeErasure eraseArrayElement(
            AstType.Simple simple,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors) {
        AstType.TypeArgs ta = simple.typeArgs();
        if (ta == null) {
            errors.report("Missing type arguments: array", simple);
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        if (ta.args().size() != 1) {
            errors.report(
                    "Wrong number of type arguments: expected 1, got " + ta.args().size(), simple);
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        AstType arg0 = ScopeAnalysis.typeArgType(ta.args().getFirst());
        if (arg0 == null) {
            errors.report("Expected type argument for array", ta.args().getFirst());
            return new TypeErasure(
                    "Ljava/lang/Object;", JavaNullability.Nullness.UNSPECIFIED, false);
        }
        return eraseType(arg0, typeVars, classResolver, errors, false);
    }

    private static TypeErasure eraseSimple(
            AstType.Simple simple,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors,
            boolean outerNullSpecified) {
        boolean nullable = simple.nullMod() == AstType.NullMod.NULLABLE;
        boolean nonNull = simple.nullMod() == AstType.NullMod.NONNULL;
        boolean nullSpecified = nullable || nonNull || outerNullSpecified;
        List<String> path = simple.path();
        if (path.size() == 1) {
            String single = path.getFirst();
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
                if (simple.bounds() != null) {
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
                                    pk, simple.bounds(), simple, errors::report);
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
            if (simple.bounds() != null) {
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
            AstType.Simple simple,
            Map<String, String> typeVars,
            ClassResolver classResolver,
            ErrorSink errors) {
        AstType.TypeArgs ta = simple.typeArgs();
        if (ta == null) {
            return;
        }
        for (AstType.TypeArg arg : ta.args()) {
            AstType at = ScopeAnalysis.typeArgType(arg);
            if (at != null) {
                eraseType(at, typeVars, classResolver, errors, false);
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
    static boolean isBabbleNameAxiom(AstExpr.Axiom ctx) {
        return isBabbleFunctionAxiom(ctx) || isBabbleValueAxiom(ctx);
    }

    /**
     * Whether {@code ctx} is a function axiom about a single Babble name ({@code axiom foo: fn
     * ...}).
     */
    static boolean isBabbleFunctionAxiom(AstExpr.Axiom ctx) {
        return ctx != null
                && ctx.axiomType() instanceof AstAxiom.AxiomType.Fn
                && ctx.target() != null
                && ctx.target().segments().size() == 1;
    }

    /** Whether {@code ctx} is a value axiom about a single Babble name ({@code axiom foo: T}). */
    static boolean isBabbleValueAxiom(AstExpr.Axiom ctx) {
        return ctx != null
                && ctx.axiomType() instanceof AstAxiom.AxiomType.Value
                && ctx.target() != null
                && ctx.target().segments().size() == 1;
    }

    /**
     * Whether {@code ctx} is a WebAssembly host-import axiom ({@code axiom wasm.<mod>.<name>: fn
     * ...}, {@code BIP025-D9}).
     */
    static boolean isWasmImportAxiom(AstExpr.Axiom ctx) {
        return ctx != null
                && ctx.axiomType() instanceof AstAxiom.AxiomType.Fn
                && ctx.target() != null
                && ctx.target().segments().size() == 3
                && "wasm".equals(ctx.target().segments().getFirst());
    }

    static String wasmImportModule(AstExpr.Axiom ctx) {
        return isWasmImportAxiom(ctx) ? ctx.target().segments().get(1) : null;
    }

    static String wasmImportName(AstExpr.Axiom ctx) {
        return isWasmImportAxiom(ctx) ? ctx.target().segments().get(2) : null;
    }

    /**
     * Returns the Babble name of a single-segment axiom target (identifier or core scalar keyword).
     */
    static String babbleName(AstExpr.Axiom ctx) {
        return isBabbleNameAxiom(ctx) ? ctx.target().segments().getFirst() : null;
    }

    /**
     * Parses a Babble-name axiom ({@code axiom foo: fn ... (params): ret}) or Wasm host-import
     * axiom ({@code axiom wasm.<mod>.<name>: fn ...}) into a {@link Type.Function} using {@code
     * typeResolver} to resolve each parameter/return {@link AstType}.
     */
    static Type.Function parseBabbleAxiomFunction(
            AstExpr.Axiom ctx,
            java.util.function.Function<AstType, Type> typeResolver,
            ErrorSink errors) {
        return AxiomBuiltinParser.parseBabbleAxiomFunction(ctx, typeResolver, errors);
    }

    /** Standalone type resolver for {@code builtins.ba} (no {@link TypeChecker} required). */
    static Type resolveStandaloneType(AstType ctx, ErrorSink errors) {
        return AxiomBuiltinParser.resolveStandaloneType(ctx, errors);
    }

    /**
     * Parses a {@code builtins.ba} Babble-name axiom ({@code fn ...} or {@code overload (fn ..., fn
     * ...)}) into a {@link Type.Function} or {@link Type.Overloaded}.
     */
    static Type parseBabbleBuiltinAxiom(AstExpr.Axiom ctx, ErrorSink errors) {
        return AxiomBuiltinParser.parseBabbleBuiltinAxiom(ctx, errors);
    }
}
