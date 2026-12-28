package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.MatchExhaustiveness;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.analysis.types.ValueEqualityOverlap;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.common.ClassShape;

/**
 * Type-checking, narrowing, and lowering fact collection for {@code match} expressions ({@code
 * BIP038}). Collaborator of {@link TypeChecker}.
 */
final class MatchTyper {
    record RecordDestructureInfo(
            boolean isJavaRecord,
            TypeDescriptor babbleNode,
            Class<?> javaRecordClass,
            List<String> fieldNames,
            int[] babbleMemberIndices,
            List<Type> fieldTypes,
            List<Method> javaAccessors,
            Type targetType) {}

    record SequenceDestructureInfo(
            boolean isArray,
            boolean isTuple,
            Class<?> arrayClass,
            Type elemType,
            List<Type> elemTypes,
            int fixedCount,
            boolean hasRest,
            Type targetType) {
        SequenceDestructureInfo(
                boolean isArray,
                Class<?> arrayClass,
                Type elemType,
                int fixedCount,
                boolean hasRest,
                Type targetType) {
            this(isArray, false, arrayClass, elemType, List.of(), fixedCount, hasRest, targetType);
        }
    }

    private final TypeChecker checker;
    private final MatchDestructureTyper destructurer;
    private final Map<AstNode, Type> patternTargetTypes = new IdentityHashMap<>();
    private final Map<AstNode, String> patternBuiltins = new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.PatternConst> patternConsts =
            new IdentityHashMap<>();
    private final Map<AstPattern.Value, LoweringMetadata.RangePatternSource> rangePatterns =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.MembershipTarget> membershipTargets =
            new IdentityHashMap<>();
    private final Map<AstPattern.Relational, PrimitiveKind> relationalKinds =
            new IdentityHashMap<>();
    private final Map<AstExpr.Match, Boolean> matchExhaustive = new IdentityHashMap<>();
    private final Map<AstNode, RecordDestructureInfo> recordDestructures = new IdentityHashMap<>();
    private final Map<AstNode, SequenceDestructureInfo> sequenceDestructures =
            new IdentityHashMap<>();

    MatchTyper(TypeChecker checker) {
        this.checker = checker;
        this.destructurer = new MatchDestructureTyper(checker, this);
    }

    void reset() {
        patternTargetTypes.clear();
        patternBuiltins.clear();
        patternConsts.clear();
        rangePatterns.clear();
        membershipTargets.clear();
        relationalKinds.clear();
        matchExhaustive.clear();
        recordDestructures.clear();
        sequenceDestructures.clear();
    }

    void clearSubtree(AstNode ctx) {
        patternTargetTypes.remove(ctx);
        patternBuiltins.remove(ctx);
        patternConsts.remove(ctx);
        recordDestructures.remove(ctx);
        sequenceDestructures.remove(ctx);
        if (ctx instanceof AstPattern.Value vp) {
            rangePatterns.remove(vp);
        }
        membershipTargets.remove(ctx);
        if (ctx instanceof AstPattern.Relational rp) {
            relationalKinds.remove(rp);
        }
        if (ctx instanceof AstExpr.Match m) {
            matchExhaustive.remove(m);
        }
    }

    Map<AstNode, Type> patternTargetTypes() {
        return patternTargetTypes;
    }

    Map<AstNode, String> patternBuiltins() {
        return patternBuiltins;
    }

    Map<AstNode, LoweringTargets.PatternConst> patternConsts() {
        return patternConsts;
    }

    Map<AstPattern.Value, LoweringMetadata.RangePatternSource> rangePatterns() {
        return rangePatterns;
    }

    Map<AstNode, LoweringTargets.MembershipTarget> membershipTargets() {
        return membershipTargets;
    }

    Map<AstPattern.Relational, PrimitiveKind> relationalKinds() {
        return relationalKinds;
    }

    Map<AstExpr.Match, Boolean> matchExhaustive() {
        return matchExhaustive;
    }

    Map<AstNode, RecordDestructureInfo> recordDestructures() {
        return recordDestructures;
    }

    Map<AstNode, SequenceDestructureInfo> sequenceDestructures() {
        return sequenceDestructures;
    }

    record PatternTyping(Type matchedType, Type subtractedType) {}

    Type typeMatch(
            AstExpr.Match ctx, Type expected, TypeChecker.Role role, boolean borrowExpected) {
        Type scrutineeType = checker.synth(ctx.scrutinee());
        TypeEnv.PathKey scrutineePath = checker.narrowing.narrowablePath(ctx.scrutinee());
        TypeEnv baseEnv = checker.walk.env;
        TypeEnv fallthroughEnv = baseEnv;
        Type remaining = scrutineeType;

        List<Type> branchTypes = new ArrayList<>();
        List<AstNode> branchNodes = new ArrayList<>();
        List<TypeEnv> branchEnvs = new ArrayList<>();
        List<AstExpr.CaseClause> clauses = ctx.cases();
        boolean[] armHadError = new boolean[clauses.size()];
        boolean anyPatternError = false;
        Map<TypeDescriptor, java.util.BitSet> coveredEnumOrdinals = new IdentityHashMap<>();

        for (int ci = 0; ci < clauses.size(); ci++) {
            AstExpr.CaseClause clause = clauses.get(ci);
            checker.setEnv(fallthroughEnv);
            PatternTyping pt = typePattern(clause.pattern(), scrutineeType, remaining);
            if (pt.matchedType() == Type.ERROR) {
                armHadError[ci] = true;
                anyPatternError = true;
            }

            TypeEnv armEnv = fallthroughEnv;
            if (scrutineePath != null
                    && pt.matchedType() != Type.ERROR
                    && pt.matchedType() != Type.NOTHING
                    && !pt.matchedType().equals(remaining)) {
                armEnv = armEnv.apply(Map.of(scrutineePath, pt.matchedType()));
            }
            checker.setEnv(armEnv);
            if (clause.guard() != null) {
                checker.synth(clause.guard());
                TypeEnv.Refinement guardRef = checker.narrowing.extractRefinement(clause.guard());
                armEnv = checker.walk.env.apply(guardRef.whenTrue());
                checker.setEnv(armEnv);
            }
            Type armType = checker.type(clause.body(), expected, role, borrowExpected);
            branchTypes.add(armType);
            branchNodes.add(clause.body());
            branchEnvs.add(checker.walk.env);

            if (clause.guard() == null && pt.subtractedType() != null) {
                Type nextRemaining = pt.subtractedType();
                if (!armHadError[ci]) {
                    MatchExhaustiveness.Pat armPat = toExhaustivenessPat(clause.pattern());
                    nextRemaining =
                            recordCoveredEnumOrdinalsAndSubtract(
                                    armPat, nextRemaining, coveredEnumOrdinals);
                }
                if (scrutineePath != null
                        && nextRemaining != Type.NOTHING
                        && nextRemaining != Type.ERROR
                        && !nextRemaining.equals(remaining)) {
                    fallthroughEnv = fallthroughEnv.apply(Map.of(scrutineePath, nextRemaining));
                }
                remaining = nextRemaining;
            }
        }

        boolean hasElse = ctx.elseClause() != null;
        if (hasElse) {
            AstExpr.ElseClause ec = ctx.elseClause();
            if (ec.bindingName() != null) {
                Type elseBindingType =
                        (remaining == Type.NOTHING || remaining == Type.ERROR)
                                ? scrutineeType
                                : remaining;
                checker.walk.declarationTypes.put(ec, elseBindingType);
            }
            checker.setEnv(fallthroughEnv);
            Type elseType = checker.type(ec.body(), expected, role, borrowExpected);
            branchTypes.add(elseType);
            branchNodes.add(ec.body());
            branchEnvs.add(checker.walk.env);
        }

        // Exhaustiveness, reachability, and redundant-else checks (BIP038-I4)
        boolean exhaustive = hasElse;
        if (scrutineeType != Type.ERROR && !Type.isUnresolved(scrutineeType)) {
            List<MatchExhaustiveness.Arm> exArms = new ArrayList<>(clauses.size());
            for (int ci = 0; ci < clauses.size(); ci++) {
                AstExpr.CaseClause clause = clauses.get(ci);
                MatchExhaustiveness.Pat pat =
                        armHadError[ci]
                                ? MatchExhaustiveness.Pat.Opaque.INSTANCE
                                : toExhaustivenessPat(clause.pattern());
                exArms.add(new MatchExhaustiveness.Arm(pat, clause.guard() != null));
            }
            MatchExhaustiveness.Result res =
                    MatchExhaustiveness.check(
                            scrutineeType,
                            exArms,
                            hasElse,
                            checker.algebra,
                            this::recordFieldTypesForExhaustiveness);
            // Inferred scalar bounds (loop variables, narrowing) are not written by the user, so
            // arms or an else made dead only by those bounds stay silent (BIP047-D4); -O2 CVRP
            // prunes them instead.
            // Interval reasoning over relational/range patterns is new too, so it only ever
            // relaxes the else requirement; it never makes an else or an arm "redundant".
            boolean intervalArms =
                    exArms.stream()
                            .anyMatch(a ->
                                    a.pattern() instanceof MatchExhaustiveness.Pat.DiscreteBounds);
            MatchExhaustiveness.Result rawRes =
                    Type.containsBoundedScalar(scrutineeType) || intervalArms
                            ? MatchExhaustiveness.check(
                                    unrefinedMembers(scrutineeType),
                                    withoutIntervalArms(exArms),
                                    hasElse,
                                    checker.algebra,
                                    this::recordFieldTypesForExhaustiveness)
                            : res;
            for (int idx : res.unreachableArms()) {
                if (!armHadError[idx] && rawRes.unreachableArms().contains(idx)) {
                    checker.warn(
                            "Unreachable case: already matched by earlier case", clauses.get(idx));
                }
            }
            if (!anyPatternError) {
                if (!res.exhaustive() && !hasElse) {
                    String msg =
                            res.missingWitness() != null
                                    ? "Non-exhaustive match: missing " + res.missingWitness()
                                    : "Non-exhaustive match: add an else branch";
                    checker.warn(msg, ctx);
                } else if (res.redundantElse() && rawRes.redundantElse()) {
                    checker.analysisWarn(
                            "Redundant else: match is already exhaustive", ctx.elseClause());
                }
            }
            exhaustive = res.exhaustive() || hasElse;
        }
        matchExhaustive.put(ctx, exhaustive);

        TypeEnv joinedEnv = null;
        for (int i = 0; i < branchTypes.size(); i++) {
            if (branchTypes.get(i) != Type.NOTHING) {
                joinedEnv =
                        joinedEnv == null
                                ? branchEnvs.get(i)
                                : TypeEnv.joinBranches(
                                        baseEnv, joinedEnv, branchEnvs.get(i), checker.algebra);
            }
        }
        checker.setEnv(joinedEnv != null ? joinedEnv : baseEnv);

        boolean used = role.isUsed();
        boolean allNothing = true;
        for (Type bt : branchTypes) {
            if (bt != Type.NOTHING) {
                allNothing = false;
                break;
            }
        }
        if (allNothing) {
            return Type.NOTHING;
        }
        if (expected != null && expected != Type.ERROR && used) {
            for (int i = 0; i < branchTypes.size(); i++) {
                if (branchTypes.get(i) != Type.NOTHING) {
                    if (borrowExpected) {
                        checker.subsumesBorrow(branchNodes.get(i), branchTypes.get(i), expected);
                    } else {
                        checker.subsumes(branchNodes.get(i), branchTypes.get(i), expected);
                    }
                }
            }
            return expected;
        }
        Type boundedRef = null;
        for (Type bt : branchTypes) {
            if (bt instanceof BoundedScalarType) {
                boundedRef = bt;
                break;
            }
        }
        Type joined = null;
        for (int i = 0; i < branchTypes.size(); i++) {
            Type bt = branchTypes.get(i);
            if (bt == Type.NOTHING) {
                continue;
            }
            if (boundedRef != null) {
                bt =
                        StaticScalarBounds.refineForBranchJoin(
                                checker, branchNodes.get(i), bt, boundedRef, branchEnvs.get(i));
            }
            if (joined == null) {
                joined = bt;
            } else {
                joined = checker.algebra.join(joined, bt);
                if (joined == null) {
                    if (!used) {
                        return Type.NULL;
                    }
                    return Type.ERROR;
                }
            }
        }
        if (joined == null) {
            return Type.NULL;
        }
        for (int i = 0; i < branchTypes.size(); i++) {
            if (branchTypes.get(i) != Type.NOTHING) {
                checker.coerce(branchNodes.get(i), branchTypes.get(i), joined);
            }
        }
        return joined;
    }

    PatternTyping typePattern(AstPattern pat, Type domain, Type remaining) {
        return switch (pat) {
            case AstPattern.Or orPat -> {
                List<AstPattern> atoms = orPat.alternatives();
                List<Type> matched = new ArrayList<>(atoms.size());
                Type curRem = remaining;
                boolean hadError = false;
                for (AstPattern atom : atoms) {
                    PatternTyping pt = typePattern(atom, domain, curRem);
                    if (pt.matchedType() == Type.ERROR) {
                        hadError = true;
                    } else if (pt.matchedType() != Type.NOTHING) {
                        matched.add(pt.matchedType());
                    }
                    if (pt.subtractedType() != null) {
                        curRem = pt.subtractedType();
                    }
                }
                if (hadError) {
                    yield new PatternTyping(Type.ERROR, curRem);
                }
                Type unionMatched = matched.isEmpty() ? remaining : Type.union(matched);
                yield new PatternTyping(unionMatched, curRem);
            }
            case AstPattern.Value vp -> typeValuePattern(vp, domain, remaining);
            case AstPattern.Relational rp -> typeRelationalPattern(rp, domain, remaining);
            case AstPattern.Membership mp -> typeMembershipPattern(mp, domain, remaining);
            case AstPattern.TypeOrDestructure tp -> typeIsPattern(tp, domain, remaining);
            case AstPattern.Binding bp -> typeBindingPattern(bp, domain, remaining);
        };
    }

    // ---------------------------------------------------------------- value & range patterns

    private PatternTyping typeValuePattern(AstPattern.Value vp, Type domain, Type remaining) {
        if (isWildcardExpr(vp.expr())) {
            return new PatternTyping(remaining, Type.NOTHING);
        }
        SteppedRange extracted = extractRangePattern(vp.expr());
        if (extracted != null) {
            return typeRangeOrRangeEqPattern(vp, extracted, domain, remaining);
        }
        Type valueExpected =
                expectedForValuePattern(remaining != Type.NOTHING ? remaining : domain);
        Type patType =
                valueExpected != null
                        ? checker.check(vp.expr(), valueExpected)
                        : checker.synth(vp.expr());
        if (patType == Type.ERROR || Type.isUnresolved(domain) || domain == Type.ERROR) {
            return new PatternTyping(remaining, remaining);
        }
        if (!overlapsValue(domain, patType)) {
            checker.warn(
                    "Impossible pattern: " + domain + " cannot match " + AstText.compact(vp.expr()),
                    vp);
            return new PatternTyping(Type.ERROR, remaining);
        }
        LoweringTargets.PatternConst constant = resolvePatternConst(vp.expr(), patType);
        if (constant != null) {
            patternConsts.put(vp, constant);
            if (constant.isNull()) {
                Type subtracted = Type.withoutNull(remaining);
                return new PatternTyping(Type.NULL, subtracted);
            }
            PatternTyping scalarNarrowed = narrowDiscreteConstPattern(domain, remaining, constant);
            if (scalarNarrowed != null) {
                return scalarNarrowed;
            }
        }
        Type narrowBase = remaining != Type.NOTHING ? remaining : domain;
        Type matched =
                patType == Type.NULL
                        ? Type.NULL
                        : (isExactRuntimeEqualityType(patType)
                                ? checker.algebra.narrowTarget(narrowBase, patType)
                                : narrowBase);
        return new PatternTyping(matched, remaining);
    }

    /** Whether {@code pattern} is {@code _} or {@code def _}, which never looks at the value. */
    static boolean skipsValue(AstPattern pattern) {
        return switch (pattern) {
            case AstPattern.Value v -> isWildcardExpr(v.expr());
            case AstPattern.Binding b ->
                    "_".equals(b.name()) && b.type() == null && b.args() == null;
            default -> false;
        };
    }

    private static boolean isWildcardExpr(AstExpr expr) {
        return expr instanceof AstExpr.Ident id && "_".equals(id.name());
    }

    /**
     * Value patterns test {@code Operators.equal} ({@code .equals()}), not {@code instanceof}.
     * Narrowing the scrutinee to {@code patType} is only sound when {@code .equals()} implies exact
     * runtime class membership (not numeric widening like {@code 1 == 1L}, and not open Java types
     * like {@code ArrayList.equals(LinkedList)}).
     */
    private static boolean isExactRuntimeEqualityType(Type patType) {
        patType = Type.unrefined(patType);
        return patType == Type.BOOL
                || patType == Type.STRING
                || patType == Type.CHAR
                || (patType instanceof InstanceType inst
                        && !inst.descriptor().isInterface()
                        && inst.typeArguments().isEmpty());
    }

    record SteppedRange(AstExpr.Range range, AstExpr step) {}

    static SteppedRange extractRangePattern(AstExpr expr) {
        AstExpr cur = unwrapSingleParen(expr);
        if (cur instanceof AstExpr.Range r) {
            return new SteppedRange(r, null);
        }
        if (cur instanceof AstExpr.Call call
                && call.callee() instanceof AstExpr.Select sel
                && !sel.safe()
                && "step".equals(sel.member())
                && call.args().size() == 1
                && !call.args().getFirst().spread()) {
            AstExpr recv = unwrapSingleParen(sel.target());
            if (recv instanceof AstExpr.Range r) {
                return new SteppedRange(r, call.args().getFirst().value());
            }
        }
        return null;
    }

    private static AstExpr unwrapSingleParen(AstExpr expr) {
        while (expr instanceof AstExpr.Block b && b.expressions().size() == 1) {
            expr = b.expressions().getFirst();
        }
        return expr;
    }

    private PatternTyping typeRangeOrRangeEqPattern(
            AstPattern.Value vp, SteppedRange extracted, Type domain, Type remaining) {
        Type active = remaining != Type.NOTHING ? remaining : domain;
        if (active == Type.ERROR || active == Type.NOTHING) {
            checker.synth(vp.expr());
            return new PatternTyping(remaining, remaining);
        }
        Type nonNullRem = Type.withoutNull(active);
        boolean isAnyOrVar = nonNullRem == Type.ANY || nonNullRem instanceof TypeVar;
        boolean hasRange = false;
        boolean hasNonRange = false;
        for (Type m : Type.membersOf(nonNullRem)) {
            if (Type.rangeElement(m) != null) {
                hasRange = true;
            } else if (m != Type.NULL) {
                hasNonRange = true;
            }
        }
        if (isAnyOrVar || (hasRange && hasNonRange)) {
            checker.warn(
                    "Ambiguous range pattern: "
                            + active
                            + ". Use case in lo..hi or case == (lo..hi)",
                    vp);
            checker.synth(vp.expr());
            return new PatternTyping(Type.ERROR, remaining);
        }
        if (hasRange) {
            // Pure range scrutinee: bare range pattern is range equality `v == (lo..hi)`.
            Type patType = checker.synth(vp.expr());
            if (!overlapsValue(domain, patType)) {
                checker.warn(
                        "Impossible pattern: "
                                + domain
                                + " cannot match "
                                + AstText.compact(vp.expr()),
                        vp);
            }
            return new PatternTyping(nonNullRem, remaining);
        }
        // Ordered element scrutinee: zero-allocation range-membership pattern!
        AstExpr.Range r = extracted.range();
        Type expectedBound = expectedForValuePattern(nonNullRem);
        Type loType =
                expectedBound != null
                        ? checker.check(r.left(), expectedBound)
                        : checker.synth(r.left());
        Type hiType =
                expectedBound != null
                        ? checker.check(r.right(), expectedBound)
                        : checker.synth(r.right());
        Type stepType = extracted.step() != null ? checker.synth(extracted.step()) : null;

        if (loType == Type.ERROR || hiType == Type.ERROR || stepType == Type.ERROR) {
            return new PatternTyping(Type.ERROR, remaining);
        }
        if (Type.containsNull(loType)) {
            checker.warn("Range bound cannot be null: " + loType, r.left());
            return new PatternTyping(Type.ERROR, remaining);
        }
        if (Type.containsNull(hiType)) {
            checker.warn("Range bound cannot be null: " + hiType, r.right());
            return new PatternTyping(Type.ERROR, remaining);
        }
        if (nonNullRem == Type.NOTHING
                || !OperatorTypes.comparable(nonNullRem, loType, checker.algebra)
                || !OperatorTypes.comparable(nonNullRem, hiType, checker.algebra)) {
            checker.warn(
                    "Impossible pattern: " + active + " cannot match " + AstText.compact(vp.expr()),
                    vp);
            return new PatternTyping(Type.ERROR, remaining);
        }
        boolean inclusive = r.inclusive();
        PrimitiveKind elemKind = PrimitiveKind.NONE;
        boolean stringElem = false;
        Type effectiveElem = nonNullRem;
        if (Type.isNumericScalar(nonNullRem)
                && Type.isNumericScalar(loType)
                && Type.isNumericScalar(hiType)) {
            Type promoted =
                    HalfFloatTypes.commonRangeNumeric(
                            nonNullRem, HalfFloatTypes.commonRangeNumeric(loType, hiType));
            effectiveElem = promoted;
            checker.coerce(r.left(), loType, promoted);
            checker.coerce(r.right(), hiType, promoted);
            elemKind = PrimitiveKind.of(promoted);
        } else if (Type.unrefined(nonNullRem) == Type.CHAR
                && Type.unrefined(loType) == Type.CHAR
                && Type.unrefined(hiType) == Type.CHAR) {
            elemKind = PrimitiveKind.CHAR;
        } else if (nonNullRem == Type.STRING) {
            stringElem = true;
        }
        String enumTypeId = null;
        if (nonNullRem instanceof InstanceType ei && ei.descriptor().isEnum()) {
            enumTypeId = ei.descriptor().id;
        }
        if (extracted.step() != null) {
            if (!OperatorTypes.isIntegral(stepType)) {
                checker.warn(
                        "Not an integer: " + AstText.compact(extracted.step()), extracted.step());
                return new PatternTyping(Type.ERROR, remaining);
            }
            if (enumTypeId != null && Type.unrefined(stepType) == Type.LONG) {
                checker.warn("Enum range step must be int, got long", extracted.step());
                return new PatternTyping(Type.ERROR, remaining);
            }
            if (!Type.isDiscreteRangeElement(effectiveElem)) {
                checker.warn("Cannot step non-discrete range pattern: " + effectiveElem, vp);
                return new PatternTyping(Type.ERROR, remaining);
            }
        }
        LoweringMetadata.RangePatternSource rps =
                new LoweringMetadata.RangePatternSource(
                        r.left(),
                        r.right(),
                        extracted.step(),
                        inclusive,
                        elemKind,
                        stringElem,
                        enumTypeId);
        if (enumTypeId != null) {
            List<Integer> enumOrds = resolveEnumRangeOrdinals(rps);
            if (enumOrds != null && enumOrds.isEmpty()) {
                checker.warn(
                        "Impossible pattern: "
                                + active
                                + " cannot match "
                                + AstText.compact(vp.expr()),
                        vp);
                return new PatternTyping(Type.ERROR, remaining);
            }
        }
        rangePatterns.put(vp, rps);
        PatternTyping rangeScalar =
                narrowDiscreteRangePattern(vp, domain, remaining, nonNullRem, rps);
        if (rangeScalar != null) {
            return rangeScalar;
        }
        return new PatternTyping(nonNullRem, remaining);
    }

    // ---------------------------------------------------------------- relational patterns

    private PatternTyping typeRelationalPattern(
            AstPattern.Relational rp, Type domain, Type remaining) {
        Type active = remaining != Type.NOTHING ? remaining : domain;
        AstType.RelOp op = rp.op();
        Type expectedRhs = expectedForValuePattern(active);
        Type rhsType =
                expectedRhs != null
                        ? checker.check(rp.rhs(), expectedRhs)
                        : checker.synth(rp.rhs());
        if (rhsType == Type.ERROR || Type.isUnresolved(domain) || domain == Type.ERROR) {
            return new PatternTyping(remaining, remaining);
        }
        String patText = op.symbol() + AstText.compact(rp.rhs());
        if (op == AstType.RelOp.EQ || op == AstType.RelOp.NEQ) {
            if (!overlapsValue(domain, rhsType)) {
                checker.warn("Impossible pattern: " + domain + " cannot match " + patText, rp);
                return new PatternTyping(Type.ERROR, remaining);
            }
            relationalKinds.put(rp, PrimitiveKind.of(active));
            PatternTyping relScalar =
                    narrowDiscreteRelationalPattern(rp, op, domain, remaining, active);
            return relScalar != null ? relScalar : new PatternTyping(active, remaining);
        }
        Type nonNullActive = Type.withoutNull(active);
        if (nonNullActive == Type.NOTHING
                || Type.containsNull(rhsType)
                || !OperatorTypes.comparable(nonNullActive, rhsType, checker.algebra)) {
            checker.warn("Impossible pattern: " + active + " cannot match " + patText, rp);
            return new PatternTyping(Type.ERROR, remaining);
        }
        if (nonNullActive instanceof InstanceType ei && ei.descriptor().isEnum()) {
            LoweringTargets.PatternConst rhsConst = resolvePatternConst(rp.rhs(), rhsType);
            if (rhsConst != null
                    && rhsConst.isBabbleEnum()
                    && ei.descriptor().id.equals(rhsConst.babbleEnumTypeId())) {
                List<Integer> ords =
                        enumRelationalOrdinals(
                                op,
                                rhsConst.babbleEnumOrdinal(),
                                ei.descriptor().enumConstants.size());
                if (ords.isEmpty()) {
                    checker.warn("Impossible pattern: " + active + " cannot match " + patText, rp);
                    return new PatternTyping(Type.ERROR, remaining);
                }
            }
        }
        relationalKinds.put(rp, PrimitiveKind.of(active));
        PatternTyping relScalar =
                narrowDiscreteRelationalPattern(rp, op, domain, remaining, nonNullActive);
        return relScalar != null ? relScalar : new PatternTyping(nonNullActive, remaining);
    }

    // ---------------------------------------------------------------- membership (`in`) patterns

    private PatternTyping typeMembershipPattern(
            AstPattern.Membership mp, Type domain, Type remaining) {
        Boolean ok =
                typeMembership(
                        mp,
                        mp.container(),
                        domain,
                        "Impossible pattern: %s cannot match in %s of %s");
        if (ok == null) {
            return new PatternTyping(remaining, remaining);
        }
        if (!ok) {
            return new PatternTyping(Type.ERROR, remaining);
        }
        PatternTyping memScalar = narrowDiscreteMembershipPattern(mp, remaining, domain);
        return memScalar != null
                ? memScalar
                : new PatternTyping(remaining != Type.NOTHING ? remaining : domain, remaining);
    }

    /**
     * Types {@code x in c} and {@code x not in c} as {@code match x case in c}: the same
     * containers, membership target and impossible-test diagnostic ({@code BIP038}).
     */
    Type typeInExpression(AstExpr.In ctx) {
        Type domain = checker.synth(ctx.left());
        typeMembership(ctx, ctx.right(), domain, "Impossible membership: %s is never in %s of %s");
        return Type.BOOL;
    }

    /**
     * Types the container of a membership test against the tested value's type {@code domain},
     * recording its {@link LoweringTargets.MembershipTarget} under {@code site}. Returns {@code
     * null} when the container's type is unresolved, {@code false} after reporting an error.
     */
    private Boolean typeMembership(
            AstNode site, AstExpr container, Type domain, String impossible) {
        Type containerType = checker.synth(container);
        if (Type.isUnresolved(containerType)) {
            return null;
        }
        Type unwrapped = containerType;
        if (Type.containsNull(unwrapped)) {
            checker.warn(
                    "Type error: expected range, collection, map, or array, got " + containerType,
                    container);
            return false;
        }
        LoweringTargets.MembershipKind kind;
        Type elemType;
        PrimitiveKind elemKind = PrimitiveKind.NONE;
        Type rangeElem = Type.rangeElement(unwrapped);
        if (rangeElem != null) {
            kind = LoweringTargets.MembershipKind.RANGE;
            elemType = rangeElem;
            elemKind = PrimitiveKind.of(rangeElem);
        } else if (unwrapped instanceof Type.Array arr) {
            kind = LoweringTargets.MembershipKind.ARRAY;
            elemType = arr.element();
            elemKind = PrimitiveKind.of(arr.element());
        } else if (checker.algebra.projectToJava(unwrapped, Collection.class)
                instanceof JavaInstanceType col) {
            kind = LoweringTargets.MembershipKind.COLLECTION;
            elemType =
                    col.typeArguments().isEmpty() ? Type.NULLABLE_ANY : col.typeArguments().get(0);
        } else if (checker.algebra.projectToJava(unwrapped, Map.class)
                instanceof JavaInstanceType map) {
            kind = LoweringTargets.MembershipKind.MAP;
            elemType =
                    map.typeArguments().isEmpty() ? Type.NULLABLE_ANY : map.typeArguments().get(0);
        } else if (unwrapped instanceof Type.FlagSet fs) {
            kind = LoweringTargets.MembershipKind.FLAGSET;
            elemType = fs.enumType();
        } else if (unwrapped == Type.ANY) {
            kind = LoweringTargets.MembershipKind.DYNAMIC;
            elemType = Type.NULLABLE_ANY;
        } else {
            checker.warn(
                    "Type error: expected range, collection, map, or array, got " + containerType,
                    container);
            return false;
        }
        membershipTargets.put(site, new LoweringTargets.MembershipTarget(kind, elemKind));
        // Arrays compare elements with Babble `==` (numeric widening); ranges, collections,
        // maps, and flagsets use exact equality.
        boolean javaEquality =
                kind == LoweringTargets.MembershipKind.RANGE
                        || kind == LoweringTargets.MembershipKind.COLLECTION
                        || kind == LoweringTargets.MembershipKind.MAP
                        || kind == LoweringTargets.MembershipKind.FLAGSET;
        if (!Type.isUnresolved(domain)
                && !(javaEquality
                        ? overlapsByJavaEquality(domain, elemType)
                        : overlapsValue(domain, elemType))) {
            checker.warn(
                    String.format(impossible, domain, AstText.compact(container), elemType), site);
            return false;
        }
        return true;
    }

    // ---------------------------------------------------------------- type & binding patterns

    private PatternTyping typeIsPattern(
            AstPattern.TypeOrDestructure tp, Type domain, Type remaining) {
        ScopeNode scope = checker.scopeOf(tp);
        if (tp.args() != null && isRawArrayPatternType(tp.type(), scope)) {
            return destructurer.typeArrayDestructure(tp, null, tp.args(), domain, remaining, null);
        }
        if (tp.args() != null && isRawTuplePatternType(tp.type(), scope)) {
            return destructurer.typeTupleDestructure(tp, null, tp.args(), domain, remaining, null);
        }
        Type target = resolveBindingType(tp.type(), scope, tp);
        if (target == Type.ERROR) {
            return new PatternTyping(Type.ERROR, remaining);
        }
        if (tp.args() != null) {
            return destructurer.typeDestructurePattern(
                    tp, target, tp.args(), domain, remaining, null);
        }
        if (!Type.isUnresolved(domain)
                && domain != Type.ERROR
                && !checker.algebra.overlapsErased(domain, target)) {
            checker.warn("Impossible pattern: " + domain + " cannot match is " + target, tp);
            return new PatternTyping(Type.ERROR, remaining);
        }
        Type narrowBase =
                (remaining != Type.NOTHING && checker.algebra.overlapsErased(remaining, target))
                        ? remaining
                        : domain;
        Type matched =
                !Type.isUnresolved(narrowBase) && narrowBase != Type.ERROR
                        ? checker.algebra.narrowTarget(narrowBase, target)
                        : target;
        Type subtracted =
                !Type.isUnresolved(remaining) && remaining != Type.ERROR
                        ? checker.algebra.subtractType(remaining, target)
                        : remaining;
        warnUncheckedArrayPattern(narrowBase, target, tp);
        patternTargetTypes.put(tp, target);
        return new PatternTyping(matched, subtracted);
    }

    private PatternTyping typeBindingPattern(AstPattern.Binding bp, Type domain, Type remaining) {
        if (bp.type() == null) {
            Type bindType = remaining != Type.NOTHING ? remaining : domain;
            checker.walk.declarationTypes.put(bp, bindType);
            return new PatternTyping(bindType, Type.NOTHING);
        }
        ScopeNode scope = checker.scopeOf(bp);
        AstType typeCtx = bp.type();
        if (bp.args() != null && isRawArrayPatternType(typeCtx, scope)) {
            return destructurer.typeArrayDestructure(bp, null, bp.args(), domain, remaining, bp);
        }
        if (bp.args() != null && isRawTuplePatternType(typeCtx, scope)) {
            return destructurer.typeTupleDestructure(bp, null, bp.args(), domain, remaining, bp);
        }
        Type target = resolveBindingType(typeCtx, scope, bp);
        if (target == Type.ERROR) {
            checker.walk.declarationTypes.put(bp, Type.ERROR);
            return new PatternTyping(Type.ERROR, remaining);
        }
        if (bp.args() != null) {
            return destructurer.typeDestructurePattern(
                    bp, target, bp.args(), domain, remaining, bp);
        }
        if (!Type.isUnresolved(domain)
                && domain != Type.ERROR
                && !checker.algebra.overlapsErased(domain, target)) {
            checker.warn(
                    "Impossible pattern: "
                            + domain
                            + " cannot match def "
                            + bp.name()
                            + ": "
                            + target,
                    bp);
            checker.walk.declarationTypes.put(bp, Type.ERROR);
            return new PatternTyping(Type.ERROR, remaining);
        }
        Type narrowBase =
                (remaining != Type.NOTHING && checker.algebra.overlapsErased(remaining, target))
                        ? remaining
                        : domain;
        Type matched =
                !Type.isUnresolved(narrowBase) && narrowBase != Type.ERROR
                        ? checker.algebra.narrowTarget(narrowBase, target)
                        : target;
        Type subtracted =
                !Type.isUnresolved(remaining) && remaining != Type.ERROR
                        ? checker.algebra.subtractType(remaining, target)
                        : remaining;
        warnUncheckedArrayPattern(narrowBase, target, bp);
        checker.walk.declarationTypes.put(bp, matched);
        patternTargetTypes.put(bp, target);
        return new PatternTyping(matched, subtracted);
    }

    /** A type pattern narrowing to an element-erased array is unchecked, as {@code is} (BIP032). */
    private void warnUncheckedArrayPattern(Type source, Type target, AstNode at) {
        if (!Type.isUnresolved(source)
                && source != Type.ERROR
                && checker.diag.isUncheckedArrayCheck(source, target)) {
            checker.analysisWarn("Unchecked cast: " + target, at);
        }
    }

    // ---------------------------------------------------------------- record & sequence
    // destructuring (BIP038-I3)

    private static boolean isRawArrayPatternType(AstType typeCtx, ScopeNode scope) {
        return isRawCorePatternType(typeCtx, scope, "array");
    }

    private static boolean isRawTuplePatternType(AstType typeCtx, ScopeNode scope) {
        return isRawCorePatternType(typeCtx, scope, "tuple");
    }

    private static boolean isRawCorePatternType(AstType typeCtx, ScopeNode scope, String keyword) {
        if (!(typeCtx instanceof AstType.Simple simple)
                || simple.typeArgs() != null
                || simple.nullMod() != AstType.NullMod.NONE) {
            return false;
        }
        List<String> path = simple.path();
        return path.size() == 1
                && keyword.equals(path.getFirst())
                && TypeChecker.resolveName(null, keyword, scope) == null;
    }

    private static boolean hasAnyCapPrefix(AstType typeCtx) {
        return switch (typeCtx) {
            case null -> false;
            case AstType.Qualified ignored -> true;
            case AstType.Union u -> u.members().stream().anyMatch(MatchTyper::hasAnyCapPrefix);
            case AstType.Intersection inter ->
                    inter.members().stream().anyMatch(MatchTyper::hasAnyCapPrefix);
            default -> false;
        };
    }

    private Type resolveBindingType(AstType typeCtx, ScopeNode scope, AstNode owner) {
        if (hasAnyCapPrefix(typeCtx)) {
            checker.warn("Cannot test capability with 'is'", typeCtx);
            return Type.ERROR;
        }
        AstType.Simple singleSimple = typeCtx instanceof AstType.Simple s ? s : null;
        if (singleSimple != null && !checkSingleSimpleType(singleSimple, scope)) {
            return Type.ERROR;
        }
        Type target = checker.annotator.annotation(typeCtx, scope, true);
        if (!validateIsTargetType(target, typeCtx)) {
            return Type.ERROR;
        }
        recordBuiltinIfSimple(owner, singleSimple);
        return target;
    }

    private boolean checkSingleSimpleType(AstType.Simple simple, ScopeNode scope) {
        String name = simple.name();
        if ("void".equals(name)) {
            checker.warn("Type error: cannot test 'is void'", simple);
            return false;
        }
        if (simple.typeArgs() != null
                && !"array".equals(name)
                && !"slice".equals(name)
                && !"flagset".equals(name)
                && !"tuple".equals(name)
                && !checker.annotator.resolvesToArrayAlias(simple, scope)) {
            checker.warn(
                    "Cannot test erased type arguments with 'is': use 'is " + name + "'", simple);
            return false;
        }
        return true;
    }

    private boolean validateIsTargetType(Type target, AstNode at) {
        if (target == Type.ERROR) {
            return false;
        }
        if (Type.hasTypeVar(target)) {
            checker.warn("Cannot test type parameter with 'is': " + target, at);
            return false;
        }
        if (Type.containsParallelMarker(target)) {
            checker.warn("Cannot test erased parallelism marker with 'is': " + target, at);
            return false;
        }
        if (TypeAlgebra.containsFunction(target)) {
            checker.warn("Cannot test a function type with 'is'", at);
            return false;
        }
        String erasedGeneric = TypeCheckDiagnostics.findErasedGenericName(target);
        if (erasedGeneric != null) {
            checker.warn(
                    "Cannot test erased type arguments with 'is': use 'is " + erasedGeneric + "'",
                    at);
            return false;
        }
        return true;
    }

    private void recordBuiltinIfSimple(AstNode owner, AstType.Simple simple) {
        if (simple != null
                && ScopeAnalysis.isCoreTypeKeyword(simple)
                && simple.bounds() == null
                && simple.nullMod() != AstType.NullMod.NULLABLE
                && simple.typeArgs() == null) {
            patternBuiltins.put(owner, simple.name());
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Type expectedForValuePattern(Type remaining) {
        if (remaining == null || remaining == Type.ERROR || remaining == Type.NOTHING) {
            return null;
        }
        Type base = Type.unrefined(Type.withoutNull(remaining));
        return Type.isNumericScalar(base) ? base : null;
    }

    private boolean overlapsValue(Type remaining, Type patType) {
        return ValueEqualityOverlap.overlapsValue(checker.algebra, remaining, patType);
    }

    /**
     * Like {@link #overlapsValue}, but for containers that test membership with Java equality
     * ({@code Range.contains}, {@code Collection.contains}, {@code Map.containsKey}): two distinct
     * numeric scalar types (a {@code long} scrutinee against a {@code range of int}) never hold an
     * equal boxed value, so they do not overlap.
     */
    private boolean overlapsByJavaEquality(Type remaining, Type elemType) {
        return ValueEqualityOverlap.overlapsJavaEquality(checker.algebra, remaining, elemType);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private LoweringTargets.PatternConst resolvePatternConst(AstExpr expr, Type patType) {
        AstExpr cur = unwrapSingleParen(expr);
        Object resolved = checker.walk.resolvedLiterals.get(cur);
        if (resolved != null) {
            return new LoweringTargets.PatternConst(
                    resolved, null, null, PrimitiveKind.of(patType));
        }
        if (cur instanceof AstExpr.NullLit) {
            return new LoweringTargets.PatternConst(null, null, null, PrimitiveKind.NONE);
        }
        if (cur instanceof AstExpr.BoolLit b) {
            return new LoweringTargets.PatternConst(b.value(), null, null, PrimitiveKind.BOOL);
        }
        if (cur instanceof AstExpr.IntLit lit) {
            return lit.valid()
                    ? new LoweringTargets.PatternConst(lit.parsed(), null, null, PrimitiveKind.INT)
                    : null;
        }
        if (cur instanceof AstExpr.LongLit lit) {
            return lit.valid()
                    ? new LoweringTargets.PatternConst(lit.parsed(), null, null, PrimitiveKind.LONG)
                    : null;
        }
        if (cur instanceof AstExpr.Float16Lit lit) {
            return new LoweringTargets.PatternConst(
                    org.babblelang.runtime.jvm.Float16.fromBits(lit.bits()),
                    null,
                    null,
                    PrimitiveKind.FLOAT16);
        }
        if (cur instanceof AstExpr.BFloat16Lit lit) {
            return new LoweringTargets.PatternConst(
                    org.babblelang.runtime.jvm.BFloat16.fromBits(lit.bits()),
                    null,
                    null,
                    PrimitiveKind.BFLOAT16);
        }
        if (cur instanceof AstExpr.FloatLit lit) {
            return new LoweringTargets.PatternConst(lit.parsed(), null, null, PrimitiveKind.FLOAT);
        }
        if (cur instanceof AstExpr.DoubleLit lit) {
            return new LoweringTargets.PatternConst(lit.parsed(), null, null, PrimitiveKind.DOUBLE);
        }
        if (cur instanceof AstExpr.CharLit lit) {
            return new LoweringTargets.PatternConst(lit.value(), null, null, PrimitiveKind.CHAR);
        }
        if (cur instanceof AstExpr.StringLit lit) {
            return new LoweringTargets.PatternConst(lit.value(), null, null, PrimitiveKind.NONE);
        }
        if (cur instanceof AstExpr.Negate neg) {
            Object negResolved = checker.walk.resolvedLiterals.get(neg);
            if (negResolved != null) {
                return new LoweringTargets.PatternConst(
                        negResolved, null, null, PrimitiveKind.of(patType));
            }
            LoweringTargets.PatternConst inner = resolvePatternConst(neg.operand(), patType);
            if (inner != null && inner.value() instanceof Number n) {
                Object negated =
                        switch (n) {
                            case Byte b -> (byte) -b;
                            case Short s -> (short) -s;
                            case Integer i -> -i;
                            case Long l -> -l;
                            case Float f -> -f;
                            case Double d -> -d;
                            default -> null;
                        };
                if (negated != null) {
                    return new LoweringTargets.PatternConst(negated, null, null, inner.kind());
                }
            }
            return null;
        }
        if (cur instanceof AstExpr.BitNot bn) {
            LoweringTargets.PatternConst inner = resolvePatternConst(bn.operand(), patType);
            if (inner != null && inner.value() instanceof Number n) {
                Object inverted =
                        switch (n) {
                            case Byte b -> ~b.intValue();
                            case Short s -> ~s.intValue();
                            case Integer i -> ~i;
                            case Long l -> ~l;
                            default -> null;
                        };
                if (inverted != null) {
                    PrimitiveKind outK =
                            inverted instanceof Long ? PrimitiveKind.LONG : PrimitiveKind.INT;
                    return new LoweringTargets.PatternConst(inverted, null, null, outK);
                }
            }
            return null;
        }
        if (cur instanceof AstExpr.Select sel && !sel.safe()) {
            Type recvType = checker.walk.types.get(sel.target());
            if (recvType instanceof Type.JavaClassValue jcv && jcv.type().isEnum()) {
                String constName = sel.member();
                try {
                    Enum<?> enumVal = Enum.valueOf((Class<Enum>) jcv.type(), constName);
                    return new LoweringTargets.PatternConst(
                            enumVal, jcv.type(), constName, PrimitiveKind.NONE);
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }
            if (recvType instanceof Type.ClassValue cv && cv.descriptor().isEnum()) {
                String constName = sel.member();
                TypeDescriptor.EnumConstant ec = cv.descriptor().enumConstantByName(constName);
                if (ec != null) {
                    return LoweringTargets.PatternConst.babbleEnum(
                            cv.descriptor().id, cv.descriptor().name, ec.name(), ec.ordinal());
                }
            }
        }
        if (cur instanceof AstExpr.Ident sel) {
            ScopeNode scope = checker.occurrenceScopeOf(sel);
            if (scope != null
                    && TypeChecker.resolveName(sel, sel.name(), scope) instanceof AstExpr.Def def) {
                EnumScopes.EnumConstBinding ecb = checker.pass.enumConstantDefs.get(def);
                if (ecb != null) {
                    TypeDescriptor ed = ecb.owner().descriptor;
                    return LoweringTargets.PatternConst.babbleEnum(
                            ed.id, ed.name, ecb.canonicalName(), ecb.ordinal());
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- exhaustiveness pattern
    // translation (BIP038-I4)

    private List<Type> recordFieldTypesForExhaustiveness(Type recordType) {
        if (recordType instanceof TupleType tup && tup.isConcrete()) {
            List<Type> out = new ArrayList<>(tup.size());
            for (TupleElem e : tup.elements()) {
                out.add(e.type());
            }
            return out;
        }
        if (recordType instanceof InstanceType inst
                && inst.descriptor().kind == ClassShape.Kind.VALUE_CLASS) {
            TypeDescriptor node = inst.descriptor();
            Map<TypeVar, Type> subst = destructurer.inferBabbleRecordSubst(node, inst, recordType);
            List<Type> out = new ArrayList<>(node.parameters.size());
            for (String p : node.parameters) {
                TypeDescriptor.Member m = node.members.get(p);
                Type raw = m != null ? checker.memberType(node, m) : Type.NULLABLE_ANY;
                if (raw == Type.ERROR) {
                    raw = Type.NULLABLE_ANY;
                }
                Type ft = subst.isEmpty() ? raw : checker.algebra.substitute(raw, subst);
                out.add(ft);
            }
            return out;
        }
        if (recordType instanceof JavaInstanceType ji && ji.type().isRecord()) {
            Map<TypeVariable<?>, Type> jenv =
                    destructurer.inferJavaRecordEnv(ji.type(), ji, recordType);
            RecordComponent[] comps = ji.type().getRecordComponents();
            List<Type> out = new ArrayList<>(comps.length);
            for (RecordComponent rc : comps) {
                Type ft =
                        JavaTypeBridge.fromJavaType(
                                rc.getGenericType(),
                                rc.getAnnotatedType(),
                                jenv,
                                true,
                                false,
                                Nullness.UNSPECIFIED,
                                false);
                out.add(ft);
            }
            return out;
        }
        return List.of();
    }

    private MatchExhaustiveness.Pat toExhaustivenessPat(AstPattern pat) {
        return switch (pat) {
            case AstPattern.Or orPat -> {
                List<AstPattern> atoms = orPat.alternatives();
                List<MatchExhaustiveness.Pat> alts = new ArrayList<>(atoms.size());
                for (AstPattern a : atoms) {
                    alts.add(toExhaustivenessPat(a));
                }
                yield new MatchExhaustiveness.Pat.Or(List.copyOf(alts));
            }
            case AstPattern.Value vp -> {
                if (isWildcardExpr(vp.expr())) {
                    yield MatchExhaustiveness.Pat.Wildcard.INSTANCE;
                }
                LoweringMetadata.RangePatternSource rps = rangePatterns.get(vp);
                if (rps != null) {
                    yield toExhaustivenessRange(rps);
                }
                LoweringTargets.PatternConst c = patternConsts.get(vp);
                if (c != null) {
                    if (c.isNull()) {
                        yield MatchExhaustiveness.Pat.NullConst.INSTANCE;
                    }
                    if (c.isEnum()) {
                        yield new MatchExhaustiveness.Pat.EnumConst(
                                c.enumClass(), c.enumConstantName());
                    }
                    if (c.isBabbleEnum()) {
                        TypeDescriptor ed =
                                resolveBabbleEnumDescriptor(vp.expr(), c.babbleEnumTypeId());
                        if (ed != null) {
                            yield new MatchExhaustiveness.Pat.BabbleEnumConst(
                                    ed, c.enumConstantName(), c.babbleEnumOrdinal());
                        }
                    }
                    if (c.value() instanceof Boolean b) {
                        yield b
                                ? MatchExhaustiveness.Pat.BoolConst.TRUE
                                : MatchExhaustiveness.Pat.BoolConst.FALSE;
                    }
                    yield new MatchExhaustiveness.Pat.ScalarConst(c.value(), c.kind());
                }
                yield MatchExhaustiveness.Pat.Opaque.INSTANCE;
            }
            case AstPattern.Relational rp -> toExhaustivenessRelational(rp);
            case AstPattern.Membership mp -> toExhaustivenessMembership(mp);
            case AstPattern.TypeOrDestructure tp ->
                    toExhaustivenessTypedOrDestructure(tp, tp.args());
            case AstPattern.Binding bp -> {
                if (bp.type() == null) {
                    yield MatchExhaustiveness.Pat.Wildcard.INSTANCE;
                }
                yield toExhaustivenessTypedOrDestructure(bp, bp.args());
            }
        };
    }

    private MatchExhaustiveness.Pat toExhaustivenessTypedOrDestructure(
            AstNode owner, AstPattern.PatternArgs args) {
        RecordDestructureInfo rec = recordDestructures.get(owner);
        if (rec != null && args != null) {
            int arity =
                    rec.isJavaRecord()
                            ? rec.javaRecordClass().getRecordComponents().length
                            : rec.babbleNode().parameters.size();
            MatchExhaustiveness.Pat[] canonical = new MatchExhaustiveness.Pat[arity];
            java.util.Arrays.fill(canonical, MatchExhaustiveness.Pat.Wildcard.INSTANCE);
            List<AstPattern.PatternArg> argList = args.args();
            if (argList.size() == rec.fieldNames().size()) {
                for (int i = 0; i < argList.size(); i++) {
                    String fn = rec.fieldNames().get(i);
                    int canonicalIdx = -1;
                    if (rec.isJavaRecord()) {
                        RecordComponent[] comps = rec.javaRecordClass().getRecordComponents();
                        for (int k = 0; k < comps.length; k++) {
                            if (comps[k].getName().equals(fn)) {
                                canonicalIdx = k;
                                break;
                            }
                        }
                    } else {
                        canonicalIdx = rec.babbleNode().parameters.indexOf(fn);
                    }
                    if (canonicalIdx >= 0 && canonicalIdx < arity) {
                        canonical[canonicalIdx] = toExhaustivenessPat(argList.get(i).pattern());
                    }
                }
            }
            return new MatchExhaustiveness.Pat.RecordPat(
                    rec.targetType(),
                    rec.isJavaRecord(),
                    rec.babbleNode(),
                    rec.javaRecordClass(),
                    List.of(canonical));
        }
        SequenceDestructureInfo seq = sequenceDestructures.get(owner);
        if (seq != null && args != null) {
            List<MatchExhaustiveness.Pat> elems = new ArrayList<>(args.args().size());
            for (AstPattern.PatternArg arg : args.args()) {
                elems.add(toExhaustivenessPat(arg.pattern()));
            }
            if (seq.isTuple()
                    && seq.targetType() instanceof TupleType tup
                    && tup.isConcrete()
                    && (seq.hasRest() ? elems.size() <= tup.size() : elems.size() == tup.size())) {
                MatchExhaustiveness.Pat[] canonical = new MatchExhaustiveness.Pat[tup.size()];
                java.util.Arrays.fill(canonical, MatchExhaustiveness.Pat.Wildcard.INSTANCE);
                for (int i = 0; i < elems.size(); i++) {
                    canonical[i] = elems.get(i);
                }
                return new MatchExhaustiveness.Pat.RecordPat(
                        tup, false, null, null, List.of(canonical));
            }
            return new MatchExhaustiveness.Pat.SeqPat(
                    seq.isArray(), seq.targetType(), List.copyOf(elems), seq.hasRest());
        }
        Type target = patternTargetTypes.get(owner);
        return target != null
                ? new MatchExhaustiveness.Pat.TypePat(target)
                : MatchExhaustiveness.Pat.Opaque.INSTANCE;
    }

    private MatchExhaustiveness.Pat toExhaustivenessRange(LoweringMetadata.RangePatternSource rps) {
        if (rps.stringElement()) {
            return MatchExhaustiveness.Pat.Opaque.INSTANCE;
        }
        Type loType = checker.walk.types.get(rps.lo());
        Type hiType = checker.walk.types.get(rps.hi());
        LoweringTargets.PatternConst loC =
                loType != null ? resolvePatternConst(rps.lo(), loType) : null;
        LoweringTargets.PatternConst hiC =
                hiType != null ? resolvePatternConst(rps.hi(), hiType) : null;
        if (loC == null || hiC == null) {
            return MatchExhaustiveness.Pat.Opaque.INSTANCE;
        }
        if (loC.isBabbleEnum()
                && hiC.isBabbleEnum()
                && loC.babbleEnumTypeId().equals(hiC.babbleEnumTypeId())) {
            TypeDescriptor ed = resolveBabbleEnumDescriptor(rps.lo(), loC.babbleEnumTypeId());
            List<Integer> ords = resolveEnumRangeOrdinals(rps);
            if (ed != null && ords != null && !ords.isEmpty()) {
                return enumOrdinalsToPat(ed, ords);
            }
            return MatchExhaustiveness.Pat.Opaque.INSTANCE;
        }
        if (loC.value() == null || hiC.value() == null) {
            return MatchExhaustiveness.Pat.Opaque.INSTANCE;
        }
        long step = 1L;
        if (rps.step() != null) {
            Type st = checker.walk.types.get(rps.step());
            LoweringTargets.PatternConst stC =
                    st != null ? resolvePatternConst(rps.step(), st) : null;
            if (stC == null || !(stC.value() instanceof Number sn)) {
                return MatchExhaustiveness.Pat.Opaque.INSTANCE;
            }
            step = sn.longValue();
        }
        if (loC.value() instanceof Character lc && hiC.value() instanceof Character hc) {
            return new MatchExhaustiveness.Pat.ConstRange(
                    lc, hc, rps.inclusive(), step, true, false, 0, 0);
        }
        if (loC.value() instanceof Number ln && hiC.value() instanceof Number hn) {
            if (rps.elemKind() == PrimitiveKind.FLOAT
                    || rps.elemKind() == PrimitiveKind.DOUBLE
                    || ln instanceof Float
                    || ln instanceof Double
                    || hn instanceof Float
                    || hn instanceof Double) {
                return new MatchExhaustiveness.Pat.ConstRange(
                        0, 0, rps.inclusive(), 1L, false, true, ln.doubleValue(), hn.doubleValue());
            }
            return new MatchExhaustiveness.Pat.ConstRange(
                    ln.longValue(), hn.longValue(), rps.inclusive(), step, false, false, 0, 0);
        }
        return MatchExhaustiveness.Pat.Opaque.INSTANCE;
    }

    private MatchExhaustiveness.Pat toExhaustivenessRelational(AstPattern.Relational rp) {
        Type rhsType = checker.walk.types.get(rp.rhs());
        if (rhsType == null) {
            return MatchExhaustiveness.Pat.Opaque.INSTANCE;
        }
        LoweringTargets.PatternConst rhsConst = resolvePatternConst(rp.rhs(), rhsType);
        if (rhsConst != null && rhsConst.isBabbleEnum()) {
            TypeDescriptor ed = resolveBabbleEnumDescriptor(rp.rhs(), rhsConst.babbleEnumTypeId());
            if (ed == null || ed.enumConstants.isEmpty()) {
                return MatchExhaustiveness.Pat.Opaque.INSTANCE;
            }
            List<Integer> ords =
                    enumRelationalOrdinals(
                            rp.op(), rhsConst.babbleEnumOrdinal(), ed.enumConstants.size());
            return ords.isEmpty()
                    ? MatchExhaustiveness.Pat.Opaque.INSTANCE
                    : enumOrdinalsToPat(ed, ords);
        }
        MatchExhaustiveness.Pat discrete = discreteRelationalPat(rp);
        return discrete != null ? discrete : MatchExhaustiveness.Pat.Opaque.INSTANCE;
    }

    private MatchExhaustiveness.Pat discreteRelationalPat(AstPattern.Relational rp) {
        PrimitiveKind sk = relationalKinds.get(rp);
        Type rhsType = checker.walk.types.get(rp.rhs());
        PrimitiveKind kind =
                org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(sk)
                        ? sk
                        : (rhsType != null ? PrimitiveKind.of(rhsType) : PrimitiveKind.NONE);
        if (!org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(kind)) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds rhsB =
                StaticScalarBounds.evalBounds(checker, rp.rhs(), kind);
        if (!rhsB.isConstant()) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds.CmpOp cmpOp = relationalCmpOp(rp.op());
        org.babblelang.analysis.model.IntBounds matched =
                org.babblelang.analysis.model.IntBounds.refineLeft(
                        cmpOp,
                        org.babblelang.analysis.model.IntBounds.full(kind),
                        rhsB,
                        true,
                        kind);
        if (matched == null) {
            // Empty relational pattern (e.g. `< -2147483648` on int): match nothing via empty
            // range.
            return new MatchExhaustiveness.Pat.ConstRange(
                    1L, 0L, true, 1L, kind == PrimitiveKind.CHAR, false, 0, 0);
        }
        return new MatchExhaustiveness.Pat.DiscreteBounds(kind, matched);
    }

    private MatchExhaustiveness.Pat toExhaustivenessMembership(AstPattern.Membership mp) {
        Type ct = checker.walk.types.get(mp.container());
        Type rangeElem = ct != null ? Type.rangeElement(ct) : null;
        if (rangeElem == null) {
            return MatchExhaustiveness.Pat.Opaque.INSTANCE;
        }
        PrimitiveKind kind = PrimitiveKind.of(rangeElem);
        if (!org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(kind)) {
            return MatchExhaustiveness.Pat.Opaque.INSTANCE;
        }
        long[] exact = StaticScalarBounds.exactUnsteppedRange(checker, mp.container(), kind);
        if (exact != null) {
            return new MatchExhaustiveness.Pat.ConstRange(
                    exact[0], exact[1], true, 1L, kind == PrimitiveKind.CHAR, false, 0, 0);
        }
        return MatchExhaustiveness.Pat.Opaque.INSTANCE;
    }

    private static org.babblelang.analysis.model.IntBounds.CmpOp relationalCmpOp(AstType.RelOp op) {
        return switch (op) {
            case LT -> org.babblelang.analysis.model.IntBounds.CmpOp.LT;
            case LTE -> org.babblelang.analysis.model.IntBounds.CmpOp.LTE;
            case GT -> org.babblelang.analysis.model.IntBounds.CmpOp.GT;
            case GTE -> org.babblelang.analysis.model.IntBounds.CmpOp.GTE;
            case EQ -> org.babblelang.analysis.model.IntBounds.CmpOp.EQ;
            case NEQ -> org.babblelang.analysis.model.IntBounds.CmpOp.NEQ;
        };
    }

    private static List<MatchExhaustiveness.Arm> withoutIntervalArms(
            List<MatchExhaustiveness.Arm> arms) {
        List<MatchExhaustiveness.Arm> out = new ArrayList<>(arms.size());
        for (MatchExhaustiveness.Arm a : arms) {
            out.add(
                    a.pattern() instanceof MatchExhaustiveness.Pat.DiscreteBounds
                            ? new MatchExhaustiveness.Arm(
                                    MatchExhaustiveness.Pat.Opaque.INSTANCE, a.guarded())
                            : a);
        }
        return out;
    }

    private static Type unrefinedMembers(Type type) {
        List<Type> members = new ArrayList<>();
        for (Type m : Type.membersOf(type)) {
            members.add(Type.unrefined(m));
        }
        return Type.union(members);
    }

    private PatternTyping narrowDiscreteConstPattern(
            Type domain, Type remaining, LoweringTargets.PatternConst constant) {
        Object val = constant.value();
        boolean isChar = val instanceof Character;
        boolean isIntNum =
                val instanceof Byte
                        || val instanceof Short
                        || val instanceof Integer
                        || val instanceof Long;
        if (!isChar && !isIntNum) {
            return null;
        }
        long cVal = isChar ? ((Character) val) : ((Number) val).longValue();
        org.babblelang.analysis.model.IntBounds domB = Type.effectiveIntBounds(domain);
        PrimitiveKind domKind = PrimitiveKind.of(domain);
        if (domB != null
                && org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(domKind)
                && (isChar == (domKind == PrimitiveKind.CHAR))
                && !domB.contains(cVal)) {
            // Bound-only impossibility is legal (loop and narrowed bounds are inferred, not
            // written): fall back to the unrefined typing and let -O2 CVRP prune the arm
            // (BIP047-I2).
            return null;
        }
        Type active = remaining != Type.NOTHING ? remaining : domain;
        Type base = Type.unrefined(active);
        PrimitiveKind kind = PrimitiveKind.of(base);
        org.babblelang.analysis.model.IntBounds remB = Type.effectiveIntBounds(active);
        if (!(base instanceof Type.Simple simpleBase)
                || remB == null
                || !org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(kind)
                || (isChar != (kind == PrimitiveKind.CHAR))) {
            return null;
        }
        Type matched =
                remB.contains(cVal)
                        ? Type.bounded(
                                simpleBase, org.babblelang.analysis.model.IntBounds.exact(cVal))
                        : active;
        org.babblelang.analysis.model.IntBounds subB =
                remaining != Type.NOTHING ? Type.effectiveIntBounds(remaining) : null;
        Type subtracted = subB != null ? Type.bounded(simpleBase, subB.excluding(cVal)) : remaining;
        return new PatternTyping(matched, subtracted);
    }

    private PatternTyping narrowDiscreteRangePattern(
            AstPattern.Value patSite,
            Type domain,
            Type remaining,
            Type nonNullRem,
            LoweringMetadata.RangePatternSource rps) {
        PrimitiveKind kind = rps.elemKind();
        if (!org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(kind)) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds loB =
                StaticScalarBounds.evalBounds(checker, rps.lo(), kind);
        org.babblelang.analysis.model.IntBounds hiB =
                StaticScalarBounds.evalBounds(checker, rps.hi(), kind);
        org.babblelang.analysis.model.IntBounds stepB =
                rps.step() != null
                        ? StaticScalarBounds.evalBounds(
                                checker,
                                rps.step(),
                                kind == PrimitiveKind.LONG ? PrimitiveKind.LONG : PrimitiveKind.INT)
                        : org.babblelang.analysis.model.IntBounds.exact(1L);
        if (loB == null || hiB == null || stepB == null || !stepB.isPositive()) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds rangeB =
                org.babblelang.analysis.model.IntBounds.forDiscreteRange(
                        loB, hiB, rps.inclusive(), stepB, kind);
        if (rangeB == null) {
            checker.warn("Empty discrete range: " + AstText.compact(patSite.expr()), patSite);
            return new PatternTyping(Type.ERROR, remaining);
        }
        org.babblelang.analysis.model.IntBounds domB = Type.effectiveIntBounds(domain);
        if (domB != null
                && PrimitiveKind.of(domain) == kind
                && org.babblelang.analysis.model.IntBounds.meet(domB, rangeB) == null) {
            // Bound-only impossibility is legal (loop and narrowed bounds are inferred, not
            // written): fall back to the unrefined typing and let -O2 CVRP prune the arm
            // (BIP047-I2).
            return null;
        }
        Type base = Type.unrefined(nonNullRem);
        org.babblelang.analysis.model.IntBounds remB = Type.effectiveIntBounds(nonNullRem);
        if (!(base instanceof Type.Simple simpleBase)
                || remB == null
                || PrimitiveKind.of(simpleBase) != kind) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds met =
                org.babblelang.analysis.model.IntBounds.meet(remB, rangeB);
        Type matched = met != null ? Type.bounded(simpleBase, met) : nonNullRem;
        Type subtracted = remaining;
        if (rps.step() == null
                && loB.isConstant()
                && hiB.isConstant()
                && !Type.containsNull(remaining)) {
            org.babblelang.analysis.model.IntBounds subB = Type.effectiveIntBounds(remaining);
            if (subB != null) {
                long effHi = rps.inclusive() ? hiB.min() : hiB.min() - 1L;
                org.babblelang.analysis.model.IntBounds exc = subB.excludingRange(loB.min(), effHi);
                subtracted = exc != null ? Type.bounded(simpleBase, exc) : Type.NOTHING;
            }
        }
        return new PatternTyping(matched, subtracted);
    }

    private PatternTyping narrowDiscreteRelationalPattern(
            AstPattern.Relational rp, AstType.RelOp op, Type domain, Type remaining, Type active) {
        org.babblelang.analysis.model.IntBounds.CmpOp cmpOp = relationalCmpOp(op);
        Type nonNullActive = Type.withoutNull(active);
        Type base = Type.unrefined(nonNullActive);
        PrimitiveKind kind = PrimitiveKind.of(base);
        if (!(base instanceof Type.Simple simpleBase)
                || !org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(kind)) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds rhsB =
                StaticScalarBounds.evalBounds(checker, rp.rhs(), kind);
        org.babblelang.analysis.model.IntBounds domB = Type.effectiveIntBounds(domain);
        if (domB != null
                && PrimitiveKind.of(domain) == kind
                && !(op == AstType.RelOp.NEQ && Type.containsNull(domain))) {
            org.babblelang.analysis.model.IntBounds domMatch =
                    org.babblelang.analysis.model.IntBounds.refineLeft(
                            cmpOp, domB, rhsB, true, kind);
            if (domMatch == null) {
                // Bound-only impossibility is legal; see narrowDiscreteConstPattern.
                return null;
            }
        }
        org.babblelang.analysis.model.IntBounds actB = Type.effectiveIntBounds(nonNullActive);
        if (actB == null) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds trueB =
                org.babblelang.analysis.model.IntBounds.refineLeft(cmpOp, actB, rhsB, true, kind);
        Type matched = trueB != null ? Type.bounded(simpleBase, trueB) : nonNullActive;
        if (op == AstType.RelOp.NEQ && Type.containsNull(active)) {
            matched = Type.nullable(matched);
        }
        Type subtracted = remaining;
        if (!Type.containsNull(remaining) && rhsB.isConstant()) {
            org.babblelang.analysis.model.IntBounds remB = Type.effectiveIntBounds(remaining);
            if (remB != null) {
                org.babblelang.analysis.model.IntBounds falseB =
                        org.babblelang.analysis.model.IntBounds.refineLeft(
                                cmpOp, remB, rhsB, false, kind);
                subtracted = falseB != null ? Type.bounded(simpleBase, falseB) : Type.NOTHING;
            }
        }
        return new PatternTyping(matched, subtracted);
    }

    private PatternTyping narrowDiscreteMembershipPattern(
            AstPattern.Membership mp, Type remaining, Type domain) {
        Type ct = checker.walk.types.get(mp.container());
        Type rangeElem = ct != null ? Type.rangeElement(ct) : null;
        if (rangeElem == null) {
            return null;
        }
        Type active = remaining != Type.NOTHING ? remaining : domain;
        Type nonNullActive = Type.withoutNull(active);
        Type base = Type.unrefined(nonNullActive);
        PrimitiveKind kind = PrimitiveKind.of(base);
        if (!(base instanceof Type.Simple simpleBase)
                || !org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(kind)
                || Type.unrefined(rangeElem) != base) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds actB = Type.effectiveIntBounds(nonNullActive);
        org.babblelang.analysis.model.IntBounds elemB = Type.effectiveIntBounds(rangeElem);
        if (actB == null || elemB == null) {
            return null;
        }
        org.babblelang.analysis.model.IntBounds met =
                org.babblelang.analysis.model.IntBounds.meet(actB, elemB);
        Type matched = met != null ? Type.bounded(simpleBase, met) : nonNullActive;
        Type subtracted = remaining;
        long[] exact = StaticScalarBounds.exactUnsteppedRange(checker, mp.container(), kind);
        if (exact != null && !Type.containsNull(remaining)) {
            org.babblelang.analysis.model.IntBounds remB = Type.effectiveIntBounds(remaining);
            if (remB != null) {
                org.babblelang.analysis.model.IntBounds exc =
                        remB.excludingRange(exact[0], exact[1]);
                subtracted = exc != null ? Type.bounded(simpleBase, exc) : Type.NOTHING;
            }
        }
        return new PatternTyping(matched, subtracted);
    }

    private TypeDescriptor resolveBabbleEnumDescriptor(AstExpr expr, String typeId) {
        Type t = checker.walk.types.get(expr);
        if (t instanceof InstanceType inst && inst.descriptor().id.equals(typeId)) {
            return inst.descriptor();
        }
        for (TypeNode tn : checker.pass.types) {
            if (tn.id.equals(typeId)) {
                return tn.descriptor;
            }
        }
        return null;
    }

    private static List<Integer> enumRelationalOrdinals(AstType.RelOp op, int k, int count) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            boolean ok =
                    switch (op) {
                        case LT -> i < k;
                        case LTE -> i <= k;
                        case GT -> i > k;
                        case GTE -> i >= k;
                        case EQ -> i == k;
                        case NEQ -> i != k;
                    };
            if (ok) {
                out.add(i);
            }
        }
        return out;
    }

    private List<Integer> resolveEnumRangeOrdinals(LoweringMetadata.RangePatternSource rps) {
        Type loType = checker.walk.types.get(rps.lo());
        Type hiType = checker.walk.types.get(rps.hi());
        LoweringTargets.PatternConst loC =
                loType != null ? resolvePatternConst(rps.lo(), loType) : null;
        LoweringTargets.PatternConst hiC =
                hiType != null ? resolvePatternConst(rps.hi(), hiType) : null;
        if (loC == null
                || hiC == null
                || !loC.isBabbleEnum()
                || !hiC.isBabbleEnum()
                || !loC.babbleEnumTypeId().equals(hiC.babbleEnumTypeId())) {
            return null;
        }
        long step = 1L;
        if (rps.step() != null) {
            Type st = checker.walk.types.get(rps.step());
            LoweringTargets.PatternConst stC =
                    st != null ? resolvePatternConst(rps.step(), st) : null;
            if (stC == null || !(stC.value() instanceof Number sn)) {
                return null;
            }
            step = sn.longValue();
            if (step <= 0L) {
                return null;
            }
        }
        int lo = loC.babbleEnumOrdinal();
        int hi = hiC.babbleEnumOrdinal();
        List<Integer> out = new ArrayList<>();
        if (rps.inclusive() ? lo <= hi : lo < hi) {
            long limit = rps.inclusive() ? hi : hi - 1;
            for (long ord = lo; ord <= limit; ord += step) {
                out.add((int) ord);
            }
        }
        return out;
    }

    private static MatchExhaustiveness.Pat enumOrdinalsToPat(
            TypeDescriptor ed, List<Integer> ordinals) {
        if (ordinals.size() == 1) {
            int ord = ordinals.get(0);
            return new MatchExhaustiveness.Pat.BabbleEnumConst(
                    ed, ed.enumConstants.get(ord).name(), ord);
        }
        List<MatchExhaustiveness.Pat> alts = new ArrayList<>(ordinals.size());
        for (int ord : ordinals) {
            alts.add(
                    new MatchExhaustiveness.Pat.BabbleEnumConst(
                            ed, ed.enumConstants.get(ord).name(), ord));
        }
        return new MatchExhaustiveness.Pat.Or(List.copyOf(alts));
    }

    private Type recordCoveredEnumOrdinalsAndSubtract(
            MatchExhaustiveness.Pat pat,
            Type remaining,
            Map<TypeDescriptor, java.util.BitSet> covered) {
        if (pat instanceof MatchExhaustiveness.Pat.BabbleEnumConst bc) {
            TypeDescriptor ed = bc.enumDescriptor();
            java.util.BitSet bs = covered.computeIfAbsent(ed, k -> new java.util.BitSet());
            bs.set(bc.ordinal());
            if (bs.cardinality() >= ed.enumConstants.size() && !ed.enumConstants.isEmpty()) {
                return checker.algebra.subtractType(remaining, new InstanceType(ed));
            }
            return remaining;
        }
        if (pat instanceof MatchExhaustiveness.Pat.Or or) {
            Type cur = remaining;
            for (MatchExhaustiveness.Pat alt : or.alts()) {
                cur = recordCoveredEnumOrdinalsAndSubtract(alt, cur, covered);
            }
            return cur;
        }
        return remaining;
    }
}
