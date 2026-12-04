package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;
import org.babblelang.effects.Effect;

/**
 * AST-free effect analysis and verification for class/record/object {@code init} blocks,
 * parameterized constructors, closures, and delegating {@code this(...)} calls ({@code BIP040-D9},
 * {@code BIP053-I1}).
 */
final class InitEffectAnalyzer {
    private InitEffectAnalyzer() {}

    static boolean isInitOwnedLocal(
            CoreEffectAnalyzer.OwnerKind ownerKind, SourceSpan ownerSpan, BindingInfo info) {
        if ((ownerKind != CoreEffectAnalyzer.OwnerKind.PRIMARY_CTOR
                        && ownerKind != CoreEffectAnalyzer.OwnerKind.SECONDARY_CTOR)
                || info == null
                || info.enclosingFunctionCallableId() != 0) {
            return false;
        }
        return ownerSpan != null && ownerSpan.contains(info.span());
    }

    static Reachability.Origin recordConstructingFieldStore(
            CoreEffectAnalyzer w,
            Reachability.Origin rhs,
            Type valueType,
            String fieldName,
            Object siteKey) {
        w.markStoredIntoTarget(
                Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                rhs,
                valueType,
                fieldName,
                siteKey);
        return rhs;
    }

    static EffectChecker.CallableSummary initialInitSummary(
            EffectChecker ec, TypedProgramTree tree, TypedCallable init) {
        TypedTypeDecl ownerTd = tree.typeDecl(init.ownerTypeDeclId());
        boolean isValue = ownerTd != null && ownerTd.isValueClass();
        List<TypedParam> params = init.params();
        int n = params.size();
        boolean[] mutParams = new boolean[n];
        boolean[] borrowParams = new boolean[n];
        boolean[] uniqueParams = new boolean[n];
        for (int i = 0; i < n; i++) {
            TypedParam p = params.get(i);
            if (isValue && p.isMut()) {
                ec.host.effectDiagnostic(
                        "value class constructor parameter cannot be mut: " + p.name(), p.span());
            }
            mutParams[i] = !isValue && p.isMut();
            uniqueParams[i] = p.isUnique();
            borrowParams[i] = !p.isShared() && !uniqueParams[i];
        }
        EnumSet<Effect> opt = EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW);
        return new EffectChecker.CallableSummary(
                EffectSet.ofInferred(opt, false, true, true, true),
                mutParams,
                borrowParams,
                uniqueParams);
    }

    static EffectChecker.CallableSummary analyzeInitBody(
            EffectChecker ec,
            TypedProgramTree tree,
            TypedCallable init,
            EffectChecker.CallableSummary current,
            boolean emitDiagnostics) {
        TypedTypeDecl ownerTd = tree.typeDecl(init.ownerTypeDeclId());
        TypeDescriptor node = ownerTd != null ? ownerTd.typeDescriptor() : null;
        TypeDescriptor.Constructor ctor =
                node != null && init.ctorIndex() >= 0 && init.ctorIndex() < node.constructors.size()
                        ? node.constructors.get(init.ctorIndex())
                        : null;
        List<TypedParam> params = init.params();
        boolean[] mutParams = current.mutParams().clone();
        boolean[] borrowParams = current.borrowParams().clone();
        CoreEffectAnalyzer analyzer =
                new CoreEffectAnalyzer(
                        ec,
                        tree,
                        CoreEffectAnalyzer.OwnerKind.SECONDARY_CTOR,
                        init,
                        ownerTd,
                        init.span(),
                        true,
                        params,
                        false,
                        mutParams,
                        borrowParams,
                        current.uniqueParams(),
                        true,
                        true,
                        init.declaredEffects(),
                        Set.of(),
                        emitDiagnostics);
        analyzer.flow.constructingSelf = true;
        for (int i = 0; i < params.size(); i++) {
            TypedParam p = params.get(i);
            if (p.defaultValue() != null) {
                bindDefaultParam(analyzer, p, i, p.defaultValue(), p.name());
            }
        }
        if (ctor != null && ctor.delegateIndex < 0 && ownerTd != null) {
            analyzer.evalClassBody(ownerTd.bodyStatements());
        }
        analyzer.evalBlockExpr(init.body(), true);

        EnumSet<Effect> nextEffects = EnumSet.noneOf(Effect.class);
        if (analyzer.accum.hermetic) {
            nextEffects.add(Effect.HERMETIC);
        }
        if (analyzer.accum.deterministic) {
            nextEffects.add(Effect.DETERMINISTIC);
        }
        if (analyzer.accum.nothrow) {
            nextEffects.add(Effect.NOTHROW);
        }
        boolean ctorUnique =
                analyzer.accum.hermetic
                        && analyzer.accum.borrowThis
                        && analyzer.accum.ctorStoredParams.isEmpty();
        EffectSet nextSet =
                EffectSet.ofInferred(
                        nextEffects,
                        false,
                        analyzer.accum.borrowThis,
                        ctorUnique,
                        analyzer.accum.terminating);
        return new EffectChecker.CallableSummary(
                nextSet,
                analyzer.accum.mutParams,
                analyzer.accum.borrowParams,
                current.uniqueParams(),
                Set.of(),
                Set.of(),
                false,
                EffectChecker.EMPTY_SUMMARY_BITS,
                false,
                false,
                false,
                (BitSet) analyzer.accum.ctorStoredParams.clone(),
                analyzer.accum.readParams,
                false,
                analyzer.accum.throwsJavaError);
    }

    static void verifyInit(EffectChecker ec, TypedProgramTree tree, TypedCallable init) {
        TypedTypeDecl ownerTd = tree.typeDecl(init.ownerTypeDeclId());
        TypeDescriptor node = ownerTd != null ? ownerTd.typeDescriptor() : null;
        boolean isValue = ownerTd != null && ownerTd.isValueClass();
        EffectChecker.CallableSummary converged = ec.summaries.get(init.id());
        EffectChecker.CallableSummary verified =
                ec.finalizeSummary(tree, init, ec.recomputeSummary(tree, init, converged, true));
        verifyInitContract(ec, init.initSpan(), node, isValue, init.declaredEffects(), verified);
    }

    static void verifyInitContract(
            EffectChecker ec,
            SourceSpan reportAt,
            TypeDescriptor node,
            boolean isValue,
            ParsedEffectPrefix prefix,
            EffectChecker.CallableSummary verified) {
        EffectSet actual = verified.effects();
        if (isValue) {
            if (!actual.isPure()) {
                ec.host.effectDiagnostic(
                        "value class " + node.name + " constructor must be pure", reportAt);
            } else if (!actual.isDeterministic()) {
                ec.host.effectDiagnostic(
                        "value class " + node.name + " constructor must be deterministic",
                        reportAt);
            }
            if (!actual.borrowThis()) {
                ec.host.effectDiagnostic("Record init cannot leak this", reportAt);
            }
        } else if (!prefix.io()) {
            if (!actual.isHermetic()) {
                if (prefix.explicitVolatile()) {
                    ec.host.effectDiagnostic(
                            "Constructor declared volatile violates hermetic guarantee: mark init as io",
                            reportAt);
                } else {
                    ec.host.effectDiagnostic(
                            "Constructor violates pure guarantee (performs I/O or external mutation): mark init as io",
                            reportAt);
                }
            } else if (!prefix.explicitVolatile() && !actual.isDeterministic()) {
                ec.host.effectDiagnostic(
                        "Constructor violates deterministic guarantee: mark init as volatile (or io)",
                        reportAt);
            }
        }
        if (prefix.effects().contains(Effect.NOTHROW) && !actual.isNothrow()) {
            ec.host.effectDiagnostic(
                    "Constructor declared nothrow violates nothrow guarantee", reportAt);
        }
    }

    static Reachability.Origin evalObjectExpression(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.TypeDeclExpr objExpr,
            TypedTypeDecl objDecl) {
        boolean prevConstructing = w.flow.constructingSelf;
        BitSet prevCtorStored = (BitSet) w.accum.ctorStoredParams.clone();
        w.flow.constructingSelf = true;
        w.accum.ctorStoredParams.clear();
        boolean objUnique = true;
        Reachability.Origin capturedOrigin = Reachability.Origin.IMMUTABLE;
        try {
            for (TypedExpr s : objDecl.bodyStatements()) {
                if (s instanceof TypedExpr.LocalDecl def) {
                    if (def.init() instanceof TypedExpr.Lambda methodLam) {
                        TypedCallable mc = w.tree.callable(methodLam.callableId());
                        capturedOrigin =
                                joinOrigins(
                                        capturedOrigin,
                                        collectCapturedOrigin(
                                                ec,
                                                w,
                                                mc != null ? mc.capturedBindings() : List.of(),
                                                methodLam.callableId(),
                                                null,
                                                "object method " + def.name(),
                                                methodLam));
                    } else if (def.init() instanceof TypedExpr.OverloadLiteral ov) {
                        capturedOrigin =
                                joinOrigins(
                                        capturedOrigin,
                                        collectOverloadCaptures(
                                                ec, w, ov, "object method " + def.name()));
                    } else if (def.init() != null) {
                        Reachability.Origin init = w.eval(def.init());
                        if (!w.isUnattachedUniqueOrImmutable(init, w.effectiveType(def.init()))) {
                            capturedOrigin = joinOrigins(capturedOrigin, init);
                            if (init.unique && init.uniqueOwner != null) {
                                w.demoteUniqueOwner(
                                        init.uniqueOwner, Reachability.Origin.IMMUTABLE);
                            }
                        }
                        w.markStoredOrigin(init, "field " + def.name(), def);
                    }
                } else if (s instanceof TypedExpr.NoOp noOp && noOp.initCallableId() > 0) {
                    TypedCallable objInit = w.tree.callable(noOp.initCallableId());
                    if (objInit != null) {
                        ParsedEffectPrefix initPrefix = objInit.declaredEffects();
                        boolean prevHerm = w.accum.hermetic;
                        boolean prevDet = w.accum.deterministic;
                        boolean prevNothrow = w.accum.nothrow;
                        boolean prevBorrowThis = w.accum.borrowThis;
                        w.accum.hermetic = true;
                        w.accum.deterministic = true;
                        w.accum.nothrow = true;
                        w.accum.borrowThis = true;
                        w.evalBlockExpr(objInit.body(), true);
                        boolean initHerm = w.accum.hermetic;
                        boolean initDet = w.accum.deterministic;
                        boolean initNothrow = w.accum.nothrow;
                        boolean initBorrowThis = w.accum.borrowThis;
                        w.accum.hermetic = prevHerm && initHerm;
                        w.accum.deterministic = prevDet && initDet;
                        w.accum.nothrow = prevNothrow && initNothrow;
                        w.accum.borrowThis = prevBorrowThis;
                        if (!initHerm || !initBorrowThis) {
                            objUnique = false;
                        }
                        if (w.config.emitDiagnostics() && !initPrefix.io()) {
                            if (!initHerm) {
                                if (initPrefix.explicitVolatile()) {
                                    w.reportOnce(
                                            "Constructor declared volatile violates hermetic guarantee: mark init as io",
                                            objInit.initSpan());
                                } else {
                                    w.reportOnce(
                                            "Constructor violates pure guarantee (performs I/O or external mutation): mark init as io",
                                            objInit.initSpan());
                                }
                            } else if (!initPrefix.explicitVolatile() && !initDet) {
                                w.reportOnce(
                                        "Constructor violates deterministic guarantee: mark init as volatile (or io)",
                                        objInit.initSpan());
                            }
                        }
                        if (w.config.emitDiagnostics()
                                && initPrefix.effects().contains(Effect.NOTHROW)
                                && !initNothrow) {
                            w.reportOnce(
                                    "Constructor declared nothrow violates nothrow guarantee",
                                    objInit.initSpan());
                        }
                    }
                } else {
                    w.evalDiscarded(s);
                }
            }
            for (int p = w.accum.ctorStoredParams.nextSetBit(0);
                    p >= 0;
                    p = w.accum.ctorStoredParams.nextSetBit(p + 1)) {
                capturedOrigin =
                        joinOrigins(capturedOrigin, Reachability.Origin.ofParam(p, objExpr, false));
            }
        } finally {
            w.flow.constructingSelf = prevConstructing;
            w.accum.ctorStoredParams.clear();
            w.accum.ctorStoredParams.or(prevCtorStored);
        }
        boolean imm = ec.javaResolver.isDeeplyImmutable(objExpr.type());
        if (capturedOrigin != Reachability.Origin.IMMUTABLE) {
            Reachability.Origin base =
                    objUnique
                            ? Reachability.Origin.ofUnique(objExpr, null, false)
                            : Reachability.Origin.ofExternal(objExpr, false);
            return base.absorbElement(capturedOrigin);
        }
        return objUnique
                ? Reachability.Origin.ofUnique(objExpr, null, imm)
                : Reachability.Origin.ofExternal(objExpr, imm);
    }

    static Reachability.Origin evalClassExpression(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.TypeDeclExpr clsExpr,
            TypedTypeDecl clsDecl) {
        return collectCapturedOrigin(
                ec, w, clsDecl.capturedBindings(), 0, clsDecl, "captured class", clsExpr);
    }

    static Reachability.Origin evalInterfaceExpression(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.TypeDeclExpr ifaceExpr,
            TypedTypeDecl ifaceDecl) {
        for (TypedExpr stmt : ifaceDecl.bodyStatements()) {
            if (stmt instanceof TypedExpr.LocalDecl def) {
                if (def.init() instanceof TypedExpr.Lambda methodLam) {
                    TypedCallable mc = w.tree.callable(methodLam.callableId());
                    Reachability.Origin cap =
                            collectCapturedOrigin(
                                    ec,
                                    w,
                                    mc != null ? mc.capturedBindings() : List.of(),
                                    methodLam.callableId(),
                                    null,
                                    "interface method " + def.name(),
                                    methodLam);
                    w.markStoredOrigin(cap, "interface method " + def.name(), def);
                } else if (def.init() instanceof TypedExpr.OverloadLiteral ov) {
                    Reachability.Origin cap =
                            collectOverloadCaptures(ec, w, ov, "interface method " + def.name());
                    w.markStoredOrigin(cap, "interface method " + def.name(), def);
                }
            }
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private static Reachability.Origin collectOverloadCaptures(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.OverloadLiteral ov,
            String destination) {
        Reachability.Origin acc = Reachability.Origin.IMMUTABLE;
        for (TypedExpr arm : ov.alternatives()) {
            Reachability.Origin armOrig;
            if (arm instanceof TypedExpr.Lambda lam) {
                TypedCallable mc = w.tree.callable(lam.callableId());
                armOrig =
                        collectCapturedOrigin(
                                ec,
                                w,
                                mc != null ? mc.capturedBindings() : List.of(),
                                lam.callableId(),
                                null,
                                destination,
                                lam);
            } else {
                armOrig = w.eval(arm);
            }
            acc = joinOrigins(acc, armOrig);
        }
        return acc;
    }

    static Reachability.Origin collectCapturedOrigin(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            List<BindingId> capturedBindings,
            int fnCid,
            TypedTypeDecl typeDecl,
            String destination,
            TypedExpr site) {
        if (capturedBindings == null || capturedBindings.isEmpty()) {
            return Reachability.Origin.IMMUTABLE;
        }
        Set<Object> scopeEscaped = collectMethodEscapedDecls(ec, fnCid, typeDecl);
        Map<Object, Boolean> scopeMutated = collectMethodMutatedDecls(ec, fnCid, typeDecl);
        Reachability.Origin captured = Reachability.Origin.IMMUTABLE;
        for (BindingId decl : capturedBindings) {
            if (decl == null) {
                continue;
            }
            BindingInfo info = w.tree.bindingInfo(decl);
            Reachability.Origin orig = w.flow.env.get(decl);
            if (orig == null && w.config.paramIndex().containsKey(decl)) {
                orig =
                        Reachability.Origin.ofParam(
                                w.config.paramIndex().get(decl),
                                decl,
                                ec.javaResolver.isDeeplyImmutable(
                                        info != null ? info.type() : Type.ANY));
            } else if (orig == null && w.config.pseudoForwarded().containsKey(decl)) {
                orig =
                        Reachability.Origin.ofParam(
                                w.config.pseudoForwarded().get(decl), decl, false);
            }
            if (orig == null) {
                if (scopeEscaped.contains(decl)) {
                    w.accum.escapedOuterDecls.add(decl);
                }
                Boolean innerShallow = scopeMutated.get(decl);
                if (innerShallow != null) {
                    w.accum.mutatedOuterDecls.merge(decl, innerShallow, (a, b) -> a && b);
                }
                continue;
            }
            if (orig.moved) {
                w.reportOnce("Use of moved variable " + decl.name(), site);
                continue;
            }
            if (orig.unique && orig.uniqueOwner != null) {
                w.demoteUniqueOwner(orig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                orig = w.flow.env.getOrDefault(decl, orig.withoutUnique());
            }
            if (scopeEscaped.contains(decl)) {
                w.markStoredOrigin(orig, destination, site);
            }
            Boolean innerShallow = scopeMutated.get(decl);
            if (innerShallow != null) {
                w.recordTargetMutation(orig, site, destination, site, innerShallow);
            }
            if (w.config.paramIndex().containsKey(decl)
                    || w.config.pseudoForwarded().containsKey(decl)) {
                Reachability.Origin flat = orig.flattenElements();
                Reachability.Origin alias = flat.stripDirectIdentity(false);
                captured = joinOrigins(captured, alias);
            } else {
                w.markStoredOrigin(orig, destination, site);
            }
        }
        return captured;
    }

    private static Set<Object> collectMethodEscapedDecls(
            EffectChecker ec, int fnCid, TypedTypeDecl typeDecl) {
        if (fnCid > 0) {
            return ec.closureEscapedDecls.getOrDefault(fnCid, Set.of());
        }
        if (typeDecl == null) {
            return Set.of();
        }
        Set<Object> out = new HashSet<>();
        for (TypedCallable m : typeDecl.methods()) {
            Set<Object> esc = ec.closureEscapedDecls.get(m.id());
            if (esc != null) {
                out.addAll(esc);
            }
        }
        return out;
    }

    private static Map<Object, Boolean> collectMethodMutatedDecls(
            EffectChecker ec, int fnCid, TypedTypeDecl typeDecl) {
        if (fnCid > 0) {
            return ec.closureMutatedDecls.getOrDefault(fnCid, Map.of());
        }
        if (typeDecl == null) {
            return Map.of();
        }
        Map<Object, Boolean> out = new HashMap<>();
        for (TypedCallable m : typeDecl.methods()) {
            Map<Object, Boolean> mut = ec.closureMutatedDecls.get(m.id());
            if (mut != null) {
                for (Map.Entry<Object, Boolean> e : mut.entrySet()) {
                    out.merge(e.getKey(), e.getValue(), (a, b) -> a && b);
                }
            }
        }
        return out;
    }

    static Reachability.Origin checkClosureCaptureEscape(
            EffectChecker ec, CoreEffectAnalyzer w, TypedExpr.Lambda lam) {
        int innerCid = lam.callableId();
        TypedCallable inner = w.tree.callable(innerCid);
        if (inner == null) {
            return Reachability.Origin.IMMUTABLE;
        }
        boolean frameLocal =
                w.ownerCallableId > 0
                        && Integer.valueOf(w.ownerCallableId)
                                .equals(ec.frameLocalOwner.get(innerCid));
        EffectChecker.CallableSummary innerSum = ec.summaries.get(innerCid);
        Reachability.Origin closure = Reachability.Origin.IMMUTABLE;
        Set<Reachability.PathKey> capturedPaths = new HashSet<>();
        List<Reachability.CapturedSlot> capturedSlots = new ArrayList<>();
        Map<Object, Boolean> mutatedOuter = ec.closureMutatedDecls.getOrDefault(innerCid, Map.of());
        if (w.callableContainsThis(inner)) {
            capturedPaths.add(new Reachability.PathKey(Reachability.THIS_KEY, List.of(), true));
            boolean mutThis = innerSum != null && innerSum.effects().mutThis();
            boolean shallowThis = mutThis && !innerSum.deepMutThis();
            capturedSlots.add(
                    new Reachability.CapturedSlot(
                            Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                            mutThis,
                            shallowThis,
                            false,
                            "this"));
            if (!frameLocal) {
                closure =
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false)
                                .stripDirectIdentity(false);
            }
            if (innerSum != null && innerSum.effects().mutThis() && !w.accum.mutThis) {
                if (w.config.inferMut()) {
                    w.accum.mutThis = true;
                } else {
                    w.reportOnce(
                            "Inner closure mutates this: enclosing function is not declared mut",
                            lam);
                }
            }
            if (innerSum != null && !innerSum.effects().borrowThis()) {
                w.markStoredOrigin(
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        "captured closure",
                        lam);
            }
        }
        Set<Object> innerEscaped = ec.closureEscapedDecls.get(innerCid);
        for (BindingId decl : inner.capturedBindings()) {
            if (decl == null) {
                continue;
            }
            BindingInfo info = w.tree.bindingInfo(decl);
            Type declType = info != null ? info.type() : Type.ANY;
            Reachability.Origin orig = w.flow.env.get(decl);
            if (orig == null && w.config.paramIndex().containsKey(decl)) {
                orig =
                        Reachability.Origin.ofParam(
                                w.config.paramIndex().get(decl),
                                decl,
                                ec.javaResolver.isDeeplyImmutable(declType));
            } else if (orig == null && w.config.pseudoForwarded().containsKey(decl)) {
                orig =
                        Reachability.Origin.ofParam(
                                w.config.pseudoForwarded().get(decl), decl, false);
            }
            if (orig == null) {
                if (innerEscaped != null && innerEscaped.contains(decl)) {
                    w.accum.escapedOuterDecls.add(decl);
                }
                Boolean innerShallow = mutatedOuter.get(decl);
                if (innerShallow != null) {
                    w.accum.mutatedOuterDecls.merge(decl, innerShallow, (a, b) -> a && b);
                }
                continue;
            }
            if (orig.moved) {
                w.reportOnce("Use of moved variable " + decl.name(), lam);
                continue;
            }
            if (orig.unique && orig.uniqueOwner != null) {
                if (frameLocal) {
                    w.dropUniqueKeepFresh(orig.uniqueOwner);
                } else {
                    w.demoteUniqueOwner(orig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
                orig = w.flow.env.getOrDefault(decl, orig.withoutUnique());
            }
            if (orig != Reachability.Origin.IMMUTABLE) {
                Set<Reachability.PathKey> capPaths = orig.allReachablePaths();
                if (capPaths.isEmpty()) {
                    capturedPaths.add(new Reachability.PathKey(decl, List.of(), true));
                } else {
                    capturedPaths.addAll(capPaths);
                }
                Boolean shallowFlag = mutatedOuter.get(decl);
                boolean capMut = shallowFlag != null;
                boolean capShallow = Boolean.TRUE.equals(shallowFlag);
                boolean capFrozen = CoreEffectAnalyzer.containsFrozen(declType);
                capturedSlots.add(
                        new Reachability.CapturedSlot(
                                orig, capMut, capShallow, capFrozen, decl.name()));
            }
            if (w.config.paramIndex().containsKey(decl)
                    || w.config.pseudoForwarded().containsKey(decl)) {
                boolean isCallingParam =
                        w.config.pseudoForwarded().containsKey(decl)
                                || (w.config.paramIndex().containsKey(decl)
                                        && w.config
                                                .forwardedParams()
                                                .contains(w.config.paramIndex().get(decl)));
                if (!isCallingParam && innerEscaped != null && innerEscaped.contains(decl)) {
                    w.markStoredOrigin(orig, "captured closure", lam);
                }
                Boolean innerShallow = mutatedOuter.get(decl);
                if (innerShallow != null) {
                    w.recordTargetMutation(orig, lam, "captured closure", lam, innerShallow);
                }
                Reachability.Origin flat = orig.flattenElements();
                Reachability.Origin alias = flat.stripDirectIdentity(false);
                closure = closure == Reachability.Origin.IMMUTABLE ? alias : closure.join(alias);
            } else if (!frameLocal) {
                w.markStoredOrigin(orig, "captured closure", lam);
            } else {
                if (innerEscaped != null && innerEscaped.contains(decl)) {
                    w.markStoredOrigin(orig, "captured closure", lam);
                }
                Boolean innerShallow = mutatedOuter.get(decl);
                if (innerShallow != null) {
                    w.recordTargetMutation(orig, lam, "captured closure", lam, innerShallow);
                }
            }
        }
        collectOuterRefPathsForCallable(ec, w, inner, inner.span(), capturedPaths);
        Reachability.Origin out =
                capturedPaths.isEmpty()
                        ? closure
                        : closure.withAddedPaths(Set.copyOf(capturedPaths));
        Reachability.CaptureInfo capInfo =
                Reachability.CaptureInfo.of(
                        capturedSlots,
                        innerSum != null ? innerSum.frameReadOwners() : Set.of(),
                        innerSum != null ? innerSum.frameWriteOwners() : Set.of());
        return capInfo != null ? out.withCapture(capInfo) : out;
    }

    private static void collectOuterRefPathsForCallable(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedCallable inner,
            SourceSpan rootSpan,
            Set<Reachability.PathKey> out) {
        if (inner == null) {
            return;
        }
        for (TypedParam p : inner.params()) {
            if (p.defaultValue() != null) {
                collectOuterRefPaths(ec, w, rootSpan, p.defaultValue(), out);
            }
        }
        if (inner.body() != null) {
            collectOuterRefPaths(ec, w, rootSpan, inner.body(), out);
        }
    }

    private static void collectOuterRefPaths(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            SourceSpan rootSpan,
            TypedExpr expr,
            Set<Reachability.PathKey> out) {
        if (expr == null) {
            return;
        }
        BindingId refDecl = null;
        if (expr instanceof TypedExpr.VarRef ref) {
            refDecl = ref.binding();
        } else if (expr instanceof TypedExpr.Assign assign) {
            refDecl = assign.binding();
        } else if (expr instanceof TypedExpr.Lambda nestedLam) {
            collectOuterRefPathsForCallable(
                    ec, w, w.tree.callable(nestedLam.callableId()), rootSpan, out);
            return;
        } else if (expr instanceof TypedExpr.TypeDeclExpr tdExpr) {
            TypedTypeDecl td = w.tree.typeDecl(tdExpr.typeDeclId());
            if (td != null) {
                for (TypedExpr s : td.bodyStatements()) {
                    collectOuterRefPaths(ec, w, rootSpan, s, out);
                }
                for (TypedCallable m : td.methods()) {
                    collectOuterRefPathsForCallable(ec, w, m, rootSpan, out);
                }
                for (TypedCallable c : td.inits()) {
                    collectOuterRefPathsForCallable(ec, w, c, rootSpan, out);
                }
            }
            return;
        }
        if (refDecl != null) {
            BindingInfo info = w.tree.bindingInfo(refDecl);
            if (info != null && !rootSpan.contains(info.span())) {
                Reachability.Origin orig = w.flow.env.get(refDecl);
                if (orig != null) {
                    if (orig != Reachability.Origin.IMMUTABLE && !orig.moved) {
                        Set<Reachability.PathKey> paths = orig.allReachablePaths();
                        if (paths.isEmpty()) {
                            out.add(new Reachability.PathKey(refDecl, List.of(), true));
                        } else {
                            out.addAll(paths);
                        }
                    }
                } else {
                    Type declType = info.type();
                    if (declType != null
                            && declType != Type.ERROR
                            && !ec.javaResolver.isDeeplyImmutable(declType)
                            && !(declType instanceof Type.ClassValue)
                            && !(declType instanceof Type.JavaClassValue)
                            && !(declType instanceof Type.JavaPackage)
                            && !(declType instanceof Type.Module)) {
                        out.add(new Reachability.PathKey(refDecl, List.of(), true));
                    }
                }
            }
        }
        TypedTreeWalk.forEachChild(
                expr, child -> collectOuterRefPaths(ec, w, rootSpan, child, out));
    }

    static String literalIndexSegment(TypedExpr[] argExprs) {
        if (argExprs == null || argExprs.length == 0 || argExprs[0] == null) {
            return null;
        }
        TypedExpr expr = CoreEffectAnalyzer.unwrapParens(argExprs[0]);
        Long iv = CoreEffectAnalyzer.tryEvalIntegerConstant(expr);
        if (iv != null) {
            return "[lit:i:" + iv + "]";
        }
        if (expr instanceof TypedExpr.Literal lit) {
            if (lit.kind() == TypedExpr.LiteralKind.STRING
                    || lit.kind() == TypedExpr.LiteralKind.CHAR
                    || lit.kind() == TypedExpr.LiteralKind.BOOL
                    || lit.kind() == TypedExpr.LiteralKind.NULL) {
                String text = lit.rawText() != null ? lit.rawText() : String.valueOf(lit.value());
                return "[lit:" + text + "]";
            }
        }
        return null;
    }

    private static Reachability.Origin joinOrigins(Reachability.Origin a, Reachability.Origin b) {
        if (a == Reachability.Origin.IMMUTABLE) {
            return b;
        }
        if (b == Reachability.Origin.IMMUTABLE) {
            return a;
        }
        return a.join(b);
    }

    static boolean isDirectPrimaryFieldConstructor(
            TypedProgramTree tree, TypeDescriptor node, int ctorIdx) {
        if (tree == null || node == null || ctorIdx != 0) {
            return false;
        }
        TypedTypeDecl td = tree.typeDeclByNodeId(node.id);
        if (td == null
                || (td.kind() != ClassShape.Kind.CLASS
                        && td.kind() != ClassShape.Kind.VALUE_CLASS)) {
            return false;
        }
        for (TypedExpr stmt : td.bodyStatements()) {
            if (stmt instanceof TypedExpr.LocalDecl def
                    && (def.init() instanceof TypedExpr.Lambda
                            || def.init() instanceof TypedExpr.OverloadLiteral)) {
                continue;
            }
            return false;
        }
        return true;
    }

    static void bindDefaultParam(
            CoreEffectAnalyzer w,
            TypedParam param,
            int index,
            TypedExpr defaultExpr,
            String paramName) {
        Reachability.Origin defOrig = w.eval(defaultExpr);
        Type pType = param.type();
        boolean imm = w.ec.javaResolver.isDeeplyImmutable(pType);
        if (w.accum.uniqueParams[index] && !imm) {
            if (CoreEffectAnalyzer.containsFrozen(w.effectiveType(defaultExpr))) {
                w.reportOnce(
                        "Default value for unique parameter " + paramName + " cannot be frozen",
                        defaultExpr);
            } else if ((!defOrig.unique && defOrig != Reachability.Origin.IMMUTABLE)
                    || (defOrig.unique && defOrig.uniqueOwner != null)) {
                w.reportOnce(
                        "Default value for unique parameter " + paramName + " must be unique",
                        defaultExpr);
            }
        }
        if (w.accum.mutParams[index] && !imm) {
            if (CoreEffectAnalyzer.containsFrozen(w.effectiveType(defaultExpr))) {
                w.reportOnce(
                        "Default value for mut parameter " + paramName + " cannot be frozen",
                        defaultExpr);
            }
            w.recordTargetMutation(
                    defOrig,
                    defaultExpr,
                    "default value for mut parameter " + paramName,
                    defaultExpr,
                    false);
            if (!defOrig.params.isEmpty()
                    || defOrig.aliasesThis
                    || defOrig.external
                    || (!defOrig.unique && defOrig != Reachability.Origin.IMMUTABLE)
                    || (defOrig.unique && defOrig.uniqueOwner != null)) {
                w.reportOnce(
                        "Exclusivity error: default value for mut parameter "
                                + paramName
                                + " must be a fresh unique value",
                        defaultExpr);
            }
        }
        if (!w.accum.borrowParams[index] && !imm) {
            w.markStoredOrigin(
                    defOrig, "default value for shared parameter " + paramName, defaultExpr);
        }
        if (!imm
                && defOrig != Reachability.Origin.IMMUTABLE
                && !w.accum.uniqueParams[index]
                && param.binding() != null) {
            Reachability.Origin cur = w.flow.env.get(param.binding());
            if (cur != null) {
                w.flow.env.put(param.binding(), cur.join(defOrig));
            }
        }
    }

    static boolean isDirectThisExpr(TypedExpr expr) {
        return CoreEffectAnalyzer.unwrapParens(expr) instanceof TypedExpr.ThisRef;
    }

    /**
     * Whether {@code paramBinding} is a callback parameter declared in (or captured into) the
     * {@code calling} clause of a callable strictly enclosing {@code currentOwnerCid}.
     */
    static boolean isEnclosingCallingParam(
            TypedProgramTree tree, int currentOwnerCid, BindingId paramBinding) {
        if (tree == null
                || currentOwnerCid <= 0
                || paramBinding == null
                || paramBinding.kind() != BindingId.BindingKind.PARAM) {
            return false;
        }
        BindingInfo info = tree.bindingInfo(paramBinding);
        if (info == null) {
            return false;
        }
        int declOwnerCid = info.ownerCallableId();
        if (declOwnerCid <= 0 || declOwnerCid == currentOwnerCid) {
            return false;
        }
        TypedCallable declOwner = tree.callable(declOwnerCid);
        if (declOwner != null) {
            for (TypedParam tp : declOwner.params()) {
                if (paramBinding.equals(tp.binding()) && tp.inCallingClause()) {
                    return true;
                }
            }
        }
        TypedCallable cur = tree.callable(currentOwnerCid);
        Set<Integer> visited = new HashSet<>();
        while (cur != null && cur.enclosingCallableId() > 0) {
            int encId = cur.enclosingCallableId();
            if (!visited.add(encId)) {
                break;
            }
            TypedCallable enc = tree.callable(encId);
            if (enc != null && enc.pseudoForwarded().containsKey(paramBinding)) {
                return true;
            }
            if (encId == declOwnerCid) {
                break;
            }
            cur = enc;
        }
        return false;
    }

    static void verifyTopLevelAndStatics(EffectChecker ec, TypedProgramTree tree) {
        boolean requireHermeticInit = !ec.host.hostEffects().allowTopLevelIO();
        CoreEffectAnalyzer top =
                new CoreEffectAnalyzer(
                        ec,
                        tree,
                        CoreEffectAnalyzer.OwnerKind.TOP_LEVEL,
                        null,
                        null,
                        SourceSpan.UNKNOWN,
                        false,
                        List.of(),
                        false,
                        new boolean[0],
                        new boolean[0],
                        new boolean[0],
                        false,
                        false,
                        ParsedEffectPrefix.EMPTY,
                        Set.of(),
                        true);
        boolean allTopHermetic = true;
        for (TypedExpr expr : tree.topLevelStatements()) {
            top.accum.hermetic = true;
            top.eval(expr);
            if (!top.accum.hermetic) {
                allTopHermetic = false;
                if (requireHermeticInit) {
                    ec.host.effectDiagnostic(
                            "Top-level io is disabled on this engine", expr.span());
                }
            }
        }
        Set<Integer> checkedTypes = new HashSet<>();
        Set<Integer> visitedCallables = new HashSet<>();
        boolean allStaticsHermetic = true;
        for (TypedExpr expr : tree.topLevelStatements()) {
            if (!verifyStaticBlocksInExpr(
                    ec,
                    tree,
                    expr,
                    Set.of(),
                    requireHermeticInit,
                    checkedTypes,
                    visitedCallables)) {
                allStaticsHermetic = false;
            }
        }
        if (ec.host.moduleInterface() != null) {
            ec.host.moduleInterface().setInitHermetic(allTopHermetic && allStaticsHermetic);
        }
    }

    private static boolean verifyStaticBlocksInCallable(
            EffectChecker ec,
            TypedProgramTree tree,
            TypedCallable fn,
            Set<Effect> activeEnclosingConstraints,
            boolean requireHermeticTop,
            Set<Integer> checkedTypes,
            Set<Integer> visitedCallables) {
        if (fn == null || !visitedCallables.add(fn.id())) {
            return true;
        }
        Set<Effect> nextConstraints = activeEnclosingConstraints;
        boolean childRequireTop = requireHermeticTop;
        if (fn.isFunction()) {
            if (fn.declaredEffects().axiom()) {
                return true;
            }
            nextConstraints = fn.declaredEffects().effects();
            childRequireTop = false;
        }
        boolean ok = true;
        for (TypedParam p : fn.params()) {
            if (p.defaultValue() != null
                    && !verifyStaticBlocksInExpr(
                            ec,
                            tree,
                            p.defaultValue(),
                            nextConstraints,
                            childRequireTop,
                            checkedTypes,
                            visitedCallables)) {
                ok = false;
            }
        }
        if (fn.body() != null
                && !verifyStaticBlocksInExpr(
                        ec,
                        tree,
                        fn.body(),
                        nextConstraints,
                        childRequireTop,
                        checkedTypes,
                        visitedCallables)) {
            ok = false;
        }
        return ok;
    }

    private static boolean verifyStaticBlocksInExpr(
            EffectChecker ec,
            TypedProgramTree tree,
            TypedExpr expr,
            Set<Effect> activeEnclosingConstraints,
            boolean requireHermeticTop,
            Set<Integer> checkedTypes,
            Set<Integer> visitedCallables) {
        if (expr == null) {
            return true;
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            return verifyStaticBlocksInCallable(
                    ec,
                    tree,
                    tree.callable(lam.callableId()),
                    activeEnclosingConstraints,
                    requireHermeticTop,
                    checkedTypes,
                    visitedCallables);
        }
        boolean ok = true;
        if (expr instanceof TypedExpr.TypeDeclExpr tdExpr) {
            TypedTypeDecl td = tree.typeDecl(tdExpr.typeDeclId());
            if (td != null && checkedTypes.add(td.id())) {
                if (td.hasStaticBlock()
                        && (td.kind() == ClassShape.Kind.CLASS
                                || td.kind() == ClassShape.Kind.VALUE_CLASS
                                || td.kind() == ClassShape.Kind.INTERFACE)) {
                    if (!checkConstrainedBlock(
                            ec,
                            tree,
                            td.staticStatements(),
                            td.staticBlockSpan(),
                            activeEnclosingConstraints,
                            requireHermeticTop)) {
                        ok = false;
                    }
                }
                for (TypedExpr s : td.bodyStatements()) {
                    if (!verifyStaticBlocksInExpr(
                            ec,
                            tree,
                            s,
                            activeEnclosingConstraints,
                            requireHermeticTop,
                            checkedTypes,
                            visitedCallables)) {
                        ok = false;
                    }
                }
                for (TypedExpr s : td.staticStatements()) {
                    if (!verifyStaticBlocksInExpr(
                            ec,
                            tree,
                            s,
                            activeEnclosingConstraints,
                            requireHermeticTop,
                            checkedTypes,
                            visitedCallables)) {
                        ok = false;
                    }
                }
                for (TypedCallable c : td.inits()) {
                    if (!verifyStaticBlocksInCallable(
                            ec,
                            tree,
                            c,
                            activeEnclosingConstraints,
                            requireHermeticTop,
                            checkedTypes,
                            visitedCallables)) {
                        ok = false;
                    }
                }
                for (TypedCallable m : td.methods()) {
                    if (!verifyStaticBlocksInCallable(
                            ec,
                            tree,
                            m,
                            activeEnclosingConstraints,
                            requireHermeticTop,
                            checkedTypes,
                            visitedCallables)) {
                        ok = false;
                    }
                }
                for (TypedCallable m : td.staticMethods()) {
                    if (!verifyStaticBlocksInCallable(
                            ec,
                            tree,
                            m,
                            activeEnclosingConstraints,
                            requireHermeticTop,
                            checkedTypes,
                            visitedCallables)) {
                        ok = false;
                    }
                }
            }
            return ok;
        }
        boolean[] childOk = {true};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (!verifyStaticBlocksInExpr(
                            ec,
                            tree,
                            child,
                            activeEnclosingConstraints,
                            requireHermeticTop,
                            checkedTypes,
                            visitedCallables)) {
                        childOk[0] = false;
                    }
                });
        return ok && childOk[0];
    }

    private static boolean checkConstrainedBlock(
            EffectChecker ec,
            TypedProgramTree tree,
            List<TypedExpr> stmts,
            SourceSpan blockSpan,
            Set<Effect> constraints,
            boolean requireHermeticTop) {
        ParsedEffectPrefix req =
                new ParsedEffectPrefix(
                        constraints.isEmpty()
                                ? EnumSet.noneOf(Effect.class)
                                : EnumSet.copyOf(constraints),
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        !constraints.isEmpty(),
                        Set.of(),
                        Set.of());
        CoreEffectAnalyzer ba =
                new CoreEffectAnalyzer(
                        ec,
                        tree,
                        CoreEffectAnalyzer.OwnerKind.STATIC_BLOCK,
                        null,
                        null,
                        blockSpan,
                        false,
                        List.of(),
                        false,
                        new boolean[0],
                        new boolean[0],
                        new boolean[0],
                        false,
                        false,
                        req,
                        Set.of(),
                        true);
        ba.evalStatements(stmts, true);
        if (constraints.contains(Effect.PURE) && !ba.accum.hermetic) {
            ec.host.effectDiagnostic(
                    "static block inside pure function violates pure guarantee", blockSpan);
        } else if (constraints.contains(Effect.HERMETIC) && !ba.accum.hermetic) {
            ec.host.effectDiagnostic(
                    "static block inside hermetic function violates hermetic guarantee", blockSpan);
        } else if (constraints.contains(Effect.DETERMINISTIC) && !ba.accum.deterministic) {
            ec.host.effectDiagnostic(
                    "static block inside deterministic function violates deterministic guarantee",
                    blockSpan);
        } else if (requireHermeticTop && !ba.accum.hermetic) {
            ec.host.effectDiagnostic(
                    "Top-level static block io is disabled on this engine", blockSpan);
        }
        return ba.accum.hermetic;
    }
}
