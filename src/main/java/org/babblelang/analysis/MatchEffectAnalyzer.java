package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleParser;

/**
 * Effect, ownership, and case-expression purity analysis for {@code match} expressions ({@code
 * BIP038}). Extracted from {@link EffectBodyWalker} alongside {@link InitEffectAnalyzer}.
 *
 * <p>Every {@code case} pattern expression and {@code if} guard must be side-effect-free (pure): no
 * I/O, no mutation of enclosing variables, fields, parameters, {@code this}, collections, or
 * external state, no moving/freezing/consuming outer {@code unique} variables, no invoking {@code
 * calling}-forwarded callbacks, and no non-local {@code return}/{@code break}/{@code continue}.
 */
final class MatchEffectAnalyzer {

    static final class CasePureFrame {
        final ParserRuleContext root;
        boolean reportedViolation;

        CasePureFrame(ParserRuleContext root) {
            this.root = root;
        }
    }

    private MatchEffectAnalyzer() {}

    static Reachability.Origin evalMatch(
            EffectBodyWalker w, BabbleParser.MatchExpressionContext ctx) {
        Reachability.Origin scrutOrig = w.eval(ctx.scrutinee);
        Type scrutType = w.effectiveType(ctx.scrutinee);
        if (ctx.elseClause() == null
                && MatchExhaustiveness.containsExternalClosedJavaType(scrutType)) {
            // Runtime defense-in-depth throw if external Java enum/sealed adds a variant (BIP038
            // §5.3).
            w.accum.nothrow = false;
        }
        Reachability.Origin activeScrutOrig = scrutOrig;
        Map<Object, Reachability.Origin> fallthroughEnv = new IdentityHashMap<>(w.flow.env);
        List<Map<Object, Reachability.Origin>> armEnvs = new ArrayList<>();
        Reachability.Origin resultOrig = null;
        List<Reachability.Origin> armOrigins = new ArrayList<>();

        Object scrutKey = resolveSimpleScrutineeKey(w, ctx.scrutinee);
        for (BabbleParser.CaseClauseContext cc : ctx.caseClause()) {
            w.flow.env = new IdentityHashMap<>(fallthroughEnv);
            List<Object> addedReadOnly = new ArrayList<>();
            runCasePure(
                    w,
                    cc.pattern(),
                    () -> {
                        evalPatternEffects(
                                w,
                                cc.pattern(),
                                activeScrutOrig,
                                scrutType,
                                true,
                                scrutKey,
                                addedReadOnly);
                        return null;
                    });
            if (cc.guard != null) {
                Map<Object, Reachability.Origin> postPatternEnv = new IdentityHashMap<>(w.flow.env);
                runCasePure(
                        w,
                        cc.guard,
                        () -> {
                            w.eval(cc.guard);
                            return null;
                        });
                // Guard cannot mutate or move outer/pattern state; restore pre-guard ownership so
                // confined guard-local aliases do not spuriously demote outer unique bindings.
                w.flow.env = postPatternEnv;
            }
            Reachability.Origin armOrig;
            try {
                armOrig = w.eval(cc.armBlock);
                if (!addedReadOnly.isEmpty()
                        && EffectEscapeRules.touchesReadOnlyNarrowed(w.state, armOrig)
                        && w.flow.discardedExprKey != EffectBodyWalker.unwrapParens(ctx)
                        && w.flow.discardedExprKey != ctx.getParent()) {
                    w.reportOnce(
                            "Type error: cannot escape erased narrowed value from match arm", cc);
                }
            } finally {
                for (Object k : addedReadOnly) {
                    w.flow.readOnlyNarrowedKeys.remove(k);
                }
            }
            armEnvs.add(w.flow.env);
            armOrigins.add(armOrig);
            resultOrig = resultOrig == null ? armOrig : resultOrig.join(armOrig);
        }
        if (ctx.elseClause() != null) {
            w.flow.env = new IdentityHashMap<>(fallthroughEnv);
            BabbleParser.ElseClauseContext ecNode = ctx.elseClause();
            if (ecNode.name != null) {
                w.flow.env.put(ecNode, bindPatternOrigin(w, ecNode, activeScrutOrig, true, true));
            }
            Reachability.Origin elseOrig = w.eval(ecNode.elseBlock);
            armEnvs.add(w.flow.env);
            armOrigins.add(elseOrig);
            resultOrig = resultOrig == null ? elseOrig : resultOrig.join(elseOrig);
        } else {
            armEnvs.add(fallthroughEnv);
        }
        Map<Object, Reachability.Origin> merged = armEnvs.get(0);
        for (int i = 1; i < armEnvs.size(); i++) {
            merged = w.mergeEnvs(merged, armEnvs.get(i));
        }
        w.flow.env = merged;
        return resultOrig != null
                ? EffectEscapeRules.settleBranchValues(w.state, armOrigins, resultOrig)
                : Reachability.Origin.IMMUTABLE;
    }

    private static <T> T runCasePure(
            EffectBodyWalker w, ParserRuleContext root, Supplier<T> action) {
        boolean prevHermetic = w.accum.hermetic;
        w.accum.hermetic = true;
        CasePureFrame frame = new CasePureFrame(root);
        w.casePureStack.push(frame);
        T res;
        try {
            res = action.get();
        } finally {
            w.casePureStack.pop();
        }
        boolean innerHermetic = w.accum.hermetic;
        w.accum.hermetic = prevHermetic && innerHermetic;
        if (!innerHermetic && !frame.reportedViolation) {
            reportCaseViolation(
                    w, "Case expression must be pure: performs I/O or external mutation", root);
        }
        return res;
    }

    private static Reachability.Origin bindPatternOrigin(
            EffectBodyWalker w,
            ParserRuleContext decl,
            Reachability.Origin sourceOrig,
            boolean isTopLevel,
            boolean allowUnique) {
        Type boundType = w.ec.checker.typeOfDeclarationForEffects(decl);
        if (boundType == null || w.ec.javaResolver.isDeeplyImmutable(boundType)) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (sourceOrig.moved) {
            return Reachability.Origin.MOVED;
        }
        // Consuming scrutinee (`match move(x)` or fresh construction): uniqueOwner == null
        // transfers @UNIQUE to top-level bindings unless sub-bindings alias components of it.
        if (allowUnique && isTopLevel && sourceOrig.unique && sourceOrig.uniqueOwner == null) {
            return new Reachability.Origin(
                    (BitSet) sourceOrig.params.clone(),
                    sourceOrig.aliasesThis,
                    sourceOrig.external,
                    true,
                    sourceOrig.elements(),
                    false,
                    decl,
                    Set.of(decl),
                    new Reachability.PathKey(decl, List.of()));
        }
        // Borrowing scrutinee (`match x`) or nested destructured field (`is R(def f)`):
        // inherit @BORROWED provenance pointing back to scrutinee without stealing uniqueness or
        // demoting `x` (BIP038-D9).
        Reachability.Origin flat = sourceOrig.flattenElements();
        Set<Object> keys = new HashSet<>(flat.directKeys);
        keys.add(decl);
        Set<Reachability.PathKey> paths = new HashSet<>(sourceOrig.paths);
        paths.add(new Reachability.PathKey(decl, List.of()));
        Reachability.Origin bound =
                new Reachability.Origin(
                        (BitSet) flat.params.clone(),
                        flat.aliasesThis,
                        flat.external,
                        false,
                        sourceOrig.elements(),
                        false,
                        null,
                        Set.copyOf(keys),
                        Set.copyOf(paths),
                        sourceOrig.elementPaths);
        if (isTopLevel) {
            return bound;
        }
        // A destructured binding (is list(def y), is R(def f)) is one of the scrutinee's
        // elements or fields: it aliases whatever they do, as an indexed read would.
        Reachability.Origin element = sourceOrig.deriveProjection(false);
        return bound.join(element.owned() ? element.withoutUnique() : element);
    }

    private static boolean hasPatternBindings(BabbleParser.PatternArgsContext args) {
        if (args == null) {
            return false;
        }
        if (args.restPattern() != null && args.restPattern().name != null) {
            return true;
        }
        for (BabbleParser.PatternArgContext arg : args.patternArg()) {
            if (hasPatternBindings(arg.pattern())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPatternBindings(BabbleParser.PatternContext pat) {
        if (pat == null) {
            return false;
        }
        for (BabbleParser.AtomicPatternContext atom : pat.atomicPattern()) {
            if (atom instanceof BabbleParser.BindingPatternContext) {
                return true;
            }
            if (atom instanceof BabbleParser.TypeOrDestructurePatternContext tp
                    && hasPatternBindings(tp.patternArgs())) {
                return true;
            }
        }
        return false;
    }

    private static Object resolveSimpleScrutineeKey(
            EffectBodyWalker w, BabbleParser.ExpressionContext scrutinee) {
        BabbleParser.ExpressionContext u = EffectBodyWalker.unwrapParens(scrutinee);
        if (u instanceof BabbleParser.SelectorContext sel && sel.expression() == null) {
            return w.ec.checker.resolveNameForEffects(
                    ScopeAnalysis.selectorName(sel), w.ec.checker.occurrenceScopeOf(sel));
        }
        return null;
    }

    private static void markReadOnlyNarrowedIfUnsound(
            EffectBodyWalker w, Type before, Type target, Object key, List<Object> addedReadOnly) {
        if (key != null
                && before != null
                && target != null
                && w.ec.checker.isUnsoundMutableNarrow(before, target)
                && !w.flow.readOnlyNarrowedKeys.contains(key)) {
            w.flow.readOnlyNarrowedKeys.add(key);
            if (addedReadOnly != null) {
                addedReadOnly.add(key);
            }
        }
    }

    private static void evalPatternEffects(
            EffectBodyWalker w,
            BabbleParser.PatternContext pat,
            Reachability.Origin scrutOrig,
            Type scrutType,
            boolean isTopLevel) {
        evalPatternEffects(w, pat, scrutOrig, scrutType, isTopLevel, null, null);
    }

    private static void evalPatternEffects(
            EffectBodyWalker w,
            BabbleParser.PatternContext pat,
            Reachability.Origin scrutOrig,
            Type scrutType,
            boolean isTopLevel,
            Object scrutKey,
            List<Object> addedReadOnly) {
        for (BabbleParser.AtomicPatternContext atom : pat.atomicPattern()) {
            switch (atom) {
                case BabbleParser.ValuePatternContext vp -> {
                    if (BlockScopes.isWildcardExpr(vp.expr)) {
                        continue;
                    }
                    LoweringMetadata.RangePatternSource rps = w.ec.checker.matchRangePattern(vp);
                    if (rps != null) {
                        w.eval(rps.lo());
                        w.eval(rps.hi());
                        if (rps.step() != null) {
                            w.eval(rps.step());
                            if (!EffectBodyWalker.isPositiveIntegerConstant(rps.step())) {
                                w.accum.nothrow = false;
                            }
                        }
                        if (rps.elemKind() == PrimitiveKind.NONE && !rps.stringElement()) {
                            Type elem = Type.withoutNull(scrutType);
                            w.applyEffects(w.ec.javaResolver.comparisonProfile(elem, elem));
                        }
                    } else {
                        w.eval(vp.expr);
                        w.applyEffects(
                                w.ec.javaResolver.equalityProfile(
                                        scrutType, w.effectiveType(vp.expr)));
                    }
                }
                case BabbleParser.RelationalPatternContext rp -> {
                    w.eval(rp.rhs);
                    Type rhsType = w.effectiveType(rp.rhs);
                    String op = rp.op.getText();
                    if ("==".equals(op) || "!=".equals(op) || "<>".equals(op)) {
                        w.applyEffects(w.ec.javaResolver.equalityProfile(scrutType, rhsType));
                    } else {
                        w.applyEffects(
                                w.ec.javaResolver.comparisonProfile(
                                        Type.withoutNull(scrutType), rhsType));
                    }
                }
                case BabbleParser.MembershipPatternContext mp ->
                        applyMembershipEffects(
                                w, mp, mp.container, w.eval(mp.container), null, scrutOrig);
                case BabbleParser.BindingPatternContext bp -> {
                    boolean subBindings = hasPatternBindings(bp.patternArgs());
                    Reachability.Origin bound =
                            bindPatternOrigin(w, bp, scrutOrig, isTopLevel, !subBindings);
                    w.flow.env.put(bp, bound);
                    Type target = w.ec.checker.matchPatternTargetType(bp);
                    if (target != null) {
                        markReadOnlyNarrowedIfUnsound(w, scrutType, target, bp, addedReadOnly);
                        if (isTopLevel) {
                            markReadOnlyNarrowedIfUnsound(
                                    w, scrutType, target, scrutKey, addedReadOnly);
                        }
                    }
                    if (bp.patternArgs() != null) {
                        Reachability.Origin subScrut =
                                bound != Reachability.Origin.IMMUTABLE ? bound : scrutOrig;
                        evalPatternArgsEffects(w, bp, bp.patternArgs(), subScrut, scrutType);
                    }
                }
                case BabbleParser.TypeOrDestructurePatternContext tp -> {
                    Type target = w.ec.checker.matchPatternTargetType(tp);
                    if (target != null && isTopLevel) {
                        markReadOnlyNarrowedIfUnsound(
                                w, scrutType, target, scrutKey, addedReadOnly);
                    }
                    if (tp.patternArgs() != null) {
                        evalPatternArgsEffects(w, tp, tp.patternArgs(), scrutOrig, scrutType);
                    }
                }
                default -> {}
            }
        }
    }

    /** Effects of {@code x in c} and {@code x not in c}, the same as {@code case in c}. */
    static Reachability.Origin evalIn(EffectBodyWalker w, BabbleParser.InExpressionContext in) {
        Reachability.Origin valueOrig = w.eval(in.left);
        applyMembershipEffects(w, in, in.right, w.eval(in.right), in.left, valueOrig);
        return Reachability.Origin.IMMUTABLE;
    }

    /**
     * Effects of the {@code contains} / {@code containsKey} call a membership test makes on {@code
     * container} with the tested value ({@code value}, or {@code null} for the scrutinee of a
     * pattern): a Babble class's own method, like an operator method, else the Java method's
     * profile. An {@code any} container may hold any collection or map, each of which keeps the
     * {@code Collection.contains} and {@code Map.containsKey} contracts.
     */
    private static void applyMembershipEffects(
            EffectBodyWalker w,
            ParserRuleContext site,
            BabbleParser.ExpressionContext container,
            Reachability.Origin contOrig,
            BabbleParser.ExpressionContext value,
            Reachability.Origin valueOrig) {
        LoweringTargets.MembershipTarget mt = w.ec.checker.matchMembershipTarget(site);
        if (mt == null) {
            return;
        }
        Type contType = w.effectiveType(container);
        w.recordTargetRead(contOrig, contType);
        switch (mt.kind()) {
            case DYNAMIC -> {
                w.accum.deterministic = false;
                w.accum.nothrow = false;
                applyJavaMembership(w, java.util.Collection.class, "contains");
                applyJavaMembership(w, java.util.Map.class, "containsKey");
            }
            case COLLECTION, MAP -> {
                boolean map = mt.kind() == LoweringTargets.MembershipKind.MAP;
                String method = map ? "containsKey" : "contains";
                if (OperatorAndLoopEffectAnalyzer.applyOperatorMethodEffects(
                                w, site, method, container, contOrig, contType, value, valueOrig)
                        == null) {
                    Type unwrapped = TypeAlgebra.unwrapFrozen(contType);
                    applyJavaMembership(
                            w,
                            unwrapped instanceof Type.JavaInstance ji
                                    ? ji.type()
                                    : (map ? java.util.Map.class : java.util.Collection.class),
                            method);
                }
            }
            case ARRAY -> {
                Type valType = value != null ? w.effectiveType(value) : Type.NULLABLE_ANY;
                Type unwrapped = TypeAlgebra.unwrapFrozen(contType);
                Type elemType =
                        unwrapped instanceof Type.Array arr ? arr.element() : Type.NULLABLE_ANY;
                w.applyEffects(w.ec.javaResolver.equalityProfile(valType, elemType));
            }
            case RANGE -> {
                Type unwrapped = TypeAlgebra.unwrapFrozen(contType);
                if (unwrapped instanceof Type.JavaInstance ji
                        && org.babblelang.runtime.jvm.Range.class.isAssignableFrom(ji.type())
                        && !ji.typeArguments().isEmpty()) {
                    Type elem = Type.withoutNull(ji.typeArguments().get(0));
                    if (!Type.isNumericScalar(elem) && elem != Type.CHAR && elem != Type.STRING) {
                        w.applyEffects(w.ec.javaResolver.comparisonProfile(elem, elem));
                    }
                }
            }
        }
    }

    private static void applyJavaMembership(EffectBodyWalker w, Class<?> cls, String method) {
        w.applyEffects(
                w.ec.javaResolver
                        .resolveJavaMethodProfile(
                                cls,
                                method,
                                JavaEffectResolver.lookupPublicMethod(cls, method, Object.class))
                        .effects());
    }

    private static void evalPatternArgsEffects(
            EffectBodyWalker w,
            ParserRuleContext owner,
            BabbleParser.PatternArgsContext args,
            Reachability.Origin scrutOrig,
            Type scrutType) {
        MatchTyper.RecordDestructureInfo recInfo = w.ec.checker.matchRecordDestructure(owner);
        MatchTyper.SequenceDestructureInfo seqInfo = w.ec.checker.matchSequenceDestructure(owner);
        if (recInfo != null && recInfo.isJavaRecord()) {
            for (java.lang.reflect.Method acc : recInfo.javaAccessors()) {
                w.applyEffects(
                        w.ec.javaResolver
                                .resolveJavaMethodProfile(
                                        acc.getDeclaringClass(), acc.getName(), acc)
                                .effects());
            }
        }
        if (seqInfo != null) {
            w.recordTargetRead(scrutOrig, scrutType);
            if (!seqInfo.isArray()) {
                Class<?> listCls =
                        TypeAlgebra.unwrapFrozen(scrutType) instanceof Type.JavaInstance ji
                                        && java.util.List.class.isAssignableFrom(ji.type())
                                ? ji.type()
                                : java.util.List.class;
                w.applyEffects(
                        w.ec.javaResolver
                                .resolveJavaMethodProfile(
                                        listCls,
                                        "size",
                                        JavaEffectResolver.lookupPublicMethod(listCls, "size"))
                                .effects());
                if (seqInfo.fixedCount() > 0 || seqInfo.hasRest()) {
                    w.applyEffects(
                            w.ec.javaResolver
                                    .resolveJavaMethodProfile(
                                            listCls,
                                            "get",
                                            JavaEffectResolver.lookupPublicMethod(
                                                    listCls, "get", int.class))
                                    .effects());
                }
            }
        }
        List<BabbleParser.PatternArgContext> argList = args.patternArg();
        for (int i = 0; i < argList.size(); i++) {
            Type subType = Type.NULLABLE_ANY;
            if (recInfo != null && i < recInfo.fieldTypes().size()) {
                subType = recInfo.fieldTypes().get(i);
            } else if (seqInfo != null) {
                subType = seqInfo.elemType();
            }
            evalPatternEffects(w, argList.get(i).pattern(), scrutOrig, subType, false);
        }
        if (args.restPattern() != null && args.restPattern().name != null) {
            BabbleParser.RestPatternContext rp = args.restPattern();
            Reachability.Provenance elemProv = Reachability.Provenance.EMPTY;
            Set<Reachability.PathKey> restElemPaths = Set.of();
            boolean restUnique = true;
            if (seqInfo != null && !w.ec.javaResolver.isDeeplyImmutable(seqInfo.elemType())) {
                Reachability.Origin flat = scrutOrig.flattenElements();
                elemProv =
                        new Reachability.Provenance(flat.params, flat.aliasesThis, flat.external);
                restElemPaths =
                        Reachability.unionPaths(
                                Reachability.truncatePaths(scrutOrig.paths, scrutOrig.directKeys),
                                scrutOrig.elementPaths);
                restUnique = scrutOrig.unique && scrutOrig.uniqueOwner == null;
            }
            w.flow.env.put(
                    rp,
                    new Reachability.Origin(
                            Reachability.Origin.EMPTY_BITS,
                            false,
                            false,
                            restUnique,
                            elemProv,
                            false,
                            rp,
                            Set.of(rp),
                            Set.of(new Reachability.PathKey(rp, List.of())),
                            restElemPaths));
        }
    }

    // ---------------------------------------------------------------- case-expression purity

    static void reportCaseViolation(EffectBodyWalker w, String msg, ParserRuleContext at) {
        for (CasePureFrame f : w.casePureStack) {
            f.reportedViolation = true;
        }
        w.reportCasePureOnce(msg, at);
    }

    static boolean isInsideSubtree(ParserRuleContext node, ParserRuleContext root) {
        for (ParserRuleContext cur = node; cur != null; cur = cur.getParent()) {
            if (cur == root) {
                return true;
            }
        }
        return false;
    }

    static boolean isOwnedInsideCaseExpr(
            Reachability.Origin target, ParserRuleContext root, boolean shallow) {
        if (!(target.unique || (target.localFresh() && shallow))
                || target.external
                || !target.params.isEmpty()
                || target.aliasesThis) {
            return false;
        }
        if (!shallow && target.hasElementTaint()) {
            return false;
        }
        if (target.uniqueOwner != null) {
            return target.uniqueOwner instanceof ParserRuleContext ctx
                    && isInsideSubtree(ctx, root);
        }
        if (target.directKeys.isEmpty()) {
            return false;
        }
        for (Object k : target.directKeys) {
            if (!(k instanceof ParserRuleContext ctx) || !isInsideSubtree(ctx, root)) {
                return false;
            }
        }
        return true;
    }

    static void checkCaseVarAssign(
            EffectBodyWalker w, Object resolved, String name, ParserRuleContext at) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        ParserRuleContext decl = resolved instanceof ParserRuleContext p ? p : null;
        if (decl == null || !isInsideSubtree(decl, w.casePureStack.peek().root)) {
            reportCaseViolation(
                    w, "Case expression must be pure: cannot assign to variable " + name, at);
        }
    }

    static void checkCaseConstructingFieldAssign(
            EffectBodyWalker w,
            BabbleParser.ExpressionContext recv,
            String fieldName,
            ParserRuleContext at) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        ScopeNode ts = BlockScopes.thisScope(w.ec.checker.occurrenceScopeOf(recv));
        if (ts == null
                || !(ts.owner instanceof ParserRuleContext ownerCtx)
                || !isInsideSubtree(ownerCtx, w.casePureStack.peek().root)) {
            reportCaseViolation(
                    w,
                    "Case expression must be pure: cannot perform field assignment ." + fieldName,
                    at);
        }
    }

    static void checkCaseFieldAssign(EffectBodyWalker w, String fieldName, ParserRuleContext at) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        reportCaseViolation(
                w,
                "Case expression must be pure: cannot perform field assignment ." + fieldName,
                at);
    }

    static void checkCaseTargetMutation(
            EffectBodyWalker w,
            Reachability.Origin target,
            String reason,
            ParserRuleContext at,
            boolean shallow) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        if (!isOwnedInsideCaseExpr(target, w.casePureStack.peek().root, shallow)) {
            reportCaseViolation(w, "Case expression must be pure: cannot perform " + reason, at);
        }
    }

    static void checkCaseConsume(
            EffectBodyWalker w, ParserRuleContext decl, String verb, ParserRuleContext at) {
        if (w.casePureStack.isEmpty() || decl == null) {
            return;
        }
        if (!isInsideSubtree(decl, w.casePureStack.peek().root)) {
            reportCaseViolation(
                    w,
                    "Case expression must be pure: cannot " + verb + " variable " + at.getText(),
                    at);
        }
    }

    static void checkCaseForwardedCallback(
            EffectBodyWalker w, BabbleParser.ExpressionContext expr) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        reportCaseViolation(
                w,
                "Case expression must be pure: cannot invoke calling parameter " + expr.getText(),
                expr);
    }

    static void checkCaseFrameWrite(EffectBodyWalker w, ParserRuleContext at) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        ParserRuleContext reportAt = at != null ? at : w.casePureStack.peek().root;
        reportCaseViolation(
                w,
                "Case expression must be pure: cannot mutate outer variable via closure",
                reportAt);
    }

    static void checkCaseControlFlow(EffectBodyWalker w, ParserRuleContext at, String kind) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        if ("return".equals(kind)) {
            reportCaseViolation(
                    w, "Case expression must be pure: cannot return from case expression", at);
            return;
        }
        ParserRuleContext root = w.casePureStack.peek().root;
        ParserRuleContext loop = null;
        for (ParserRuleContext cur = at.getParent(); cur != null; cur = cur.getParent()) {
            if (cur instanceof BabbleParser.FunctionLiteralContext) {
                break;
            }
            if (cur instanceof BabbleParser.WhileExpressionContext
                    || cur instanceof BabbleParser.ForExpressionContext) {
                loop = cur;
                break;
            }
        }
        if (loop == null || !isInsideSubtree(loop, root)) {
            reportCaseViolation(
                    w,
                    "Case expression must be pure: cannot " + kind + " out of case expression",
                    at);
        }
    }
}
