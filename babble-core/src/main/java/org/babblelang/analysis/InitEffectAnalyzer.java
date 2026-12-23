package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.AliasHeap.NodeId;
import org.babblelang.analysis.AliasHeap.Ownership;
import org.babblelang.analysis.AliasHeap.RootSummary;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;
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

    static ValueRef recordConstructingFieldStore(
            CoreEffectAnalyzer w, ValueRef rhs, Type valueType, String fieldName, Object siteKey) {
        w.markStoredIntoField(
                ValueRef.THIS,
                rhs,
                valueType,
                fieldName,
                w.isEncapsulatedPrivateField(fieldName),
                siteKey);
        return rhs;
    }

    static CallableSummary initialInitSummary(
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
        EnumSet<Effect> opt =
                EnumSet.of(
                        Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW, Effect.THREADSAFE);
        return new CallableSummary(
                EffectSet.ofInferred(opt, false, true, true, true),
                mutParams,
                borrowParams,
                uniqueParams);
    }

    static CallableSummary analyzeInitBody(
            EffectChecker ec,
            TypedProgramTree tree,
            TypedCallable init,
            CallableSummary current,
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
        var unusedInitBody = analyzer.evalBlockExpr(init.body(), true);
        if (emitDiagnostics) {
            ec.nodeCapabilities.putAll(analyzer.exprCaps);
        }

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
        if (analyzer.accum.threadsafe) {
            nextEffects.add(Effect.THREADSAFE);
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
        return new CallableSummary(
                nextSet,
                analyzer.accum.mutParams,
                analyzer.accum.borrowParams,
                current.uniqueParams(),
                Set.of(),
                Set.of(),
                false,
                CallableSummary.EMPTY_BITS,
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
        CallableSummary converged = ec.summaries.get(init.id());
        CallableSummary verified =
                ec.finalizeSummary(tree, init, ec.recomputeSummary(tree, init, converged, true));
        verifyInitContract(ec, init.initSpan(), node, isValue, init.declaredEffects(), verified);
    }

    static void verifyInitContract(
            EffectChecker ec,
            SourceSpan reportAt,
            TypeDescriptor node,
            boolean isValue,
            ParsedEffectPrefix prefix,
            CallableSummary verified) {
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

    static EvalResult evalObjectExpression(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.TypeDeclExpr objExpr,
            TypedTypeDecl objDecl) {
        boolean prevConstructing = w.flow.constructingSelf;
        BitSet prevCtorStored = (BitSet) w.accum.ctorStoredParams.clone();
        w.flow.constructingSelf = true;
        w.accum.ctorStoredParams.clear();
        boolean objUnique = true;
        ValueRef capturedRef = ValueRef.EMPTY;
        try {
            for (TypedExpr s : objDecl.bodyStatements()) {
                if (s instanceof TypedExpr.LocalDecl def) {
                    if (def.init() instanceof TypedExpr.Lambda methodLam) {
                        TypedCallable mc = w.tree.callable(methodLam.callableId());
                        capturedRef =
                                ValueRef.join(
                                        capturedRef,
                                        collectCapturedRef(
                                                ec,
                                                w,
                                                mc != null ? mc.capturedBindings() : List.of(),
                                                methodLam.callableId(),
                                                null,
                                                "object method " + def.name(),
                                                methodLam));
                    } else if (def.init() instanceof TypedExpr.OverloadLiteral ov) {
                        capturedRef =
                                ValueRef.join(
                                        capturedRef,
                                        collectOverloadCaptures(
                                                ec, w, ov, "object method " + def.name()));
                    } else if (def.init() != null) {
                        EvalResult initRes = w.eval(def.init());
                        ValueRef init = initRes.ref();
                        BindingInfo defInfo =
                                def.binding() != null ? w.tree.bindingInfo(def.binding()) : null;
                        Type defType = defInfo != null ? defInfo.type() : def.type();
                        if (def.declaredCapability() != null) {
                            w.checkTransfer(
                                    init,
                                    initRes.cap(),
                                    def.declaredCapability(),
                                    w.effectiveType(def.init()),
                                    defType,
                                    "field " + def.name(),
                                    def);
                        }
                        if (!w.isUnattachedUniqueOrImmutable(
                                init, w.effectiveType(def.init()), def.init())) {
                            capturedRef = ValueRef.join(capturedRef, init);
                            if (init.sourceBinding() != null && w.flow.heap.isOwnedShell(init)) {
                                EffectEscapeRules.demoteToShared(w.state, init);
                            }
                        }
                        w.markStoredRef(init, "field " + def.name(), def);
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
                        var unusedObjInit = w.evalBlockExpr(objInit.body(), true);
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
                capturedRef = ValueRef.join(capturedRef, ValueRef.of(new NodeId.Param(p)));
            }
        } finally {
            w.flow.constructingSelf = prevConstructing;
            w.accum.ctorStoredParams.clear();
            w.accum.ctorStoredParams.or(prevCtorStored);
        }
        boolean imm = ec.javaResolver.isDeeplyImmutable(objExpr.type());
        boolean capturesBorrowed = false;
        boolean capturesMutOrVar = false;
        if (objDecl != null) {
            List<BindingId> allCaps = new ArrayList<>(objDecl.capturedBindings());
            for (TypedCallable m : objDecl.methods()) {
                allCaps.addAll(m.capturedBindings());
            }
            for (BindingId bid : allCaps) {
                BindingInfo bi = w.tree.bindingInfo(bid);
                if (bi != null && bi.isVar()) {
                    capturesMutOrVar = true;
                }
                Capability cap = resolveBindingCap(w, bid);
                if (cap != null) {
                    if (cap.isBorrowed()) {
                        capturesBorrowed = true;
                    }
                    if (cap.isMut()) {
                        capturesMutOrVar = true;
                    }
                }
            }
        }
        boolean hasMutField = false;
        if (objDecl != null && objDecl.typeDescriptor() != null) {
            for (TypeDescriptor.Member mem : objDecl.typeDescriptor().members.values()) {
                if (!mem.isMethod() && (mem.isMutable() || mem.capability.isMut())) {
                    hasMutField = true;
                    break;
                }
            }
        }
        Capability objCap;
        if (imm && !capturesBorrowed && !capturesMutOrVar) {
            objCap = Capability.CONST_SHARED;
        } else {
            Capability.Mutability objMut =
                    (hasMutField || capturesMutOrVar)
                            ? Capability.Mutability.MUT
                            : Capability.Mutability.CONST;
            Capability.Ownership objOwn =
                    capturesBorrowed
                            ? Capability.Ownership.BORROWED
                            : ((objUnique && !capturesMutOrVar)
                                    ? Capability.Ownership.UNIQUE
                                    : Capability.Ownership.SHARED);
            objCap = Capability.of(objMut, objOwn);
        }
        if (imm && !capturesBorrowed && !capturesMutOrVar && capturedRef.isEmpty()) {
            return EvalResult.of(ValueRef.EMPTY, objCap);
        }
        if (!objUnique || capturesMutOrVar) {
            ValueRef ref =
                    capturedRef.isEmpty()
                            ? ValueRef.EXTERNAL
                            : ValueRef.join(ValueRef.EXTERNAL, capturedRef).withoutSourceBinding();
            return EvalResult.of(ref, objCap);
        }
        ValueRef objRef =
                w.flow.allocate(
                        objExpr.nodeId(),
                        capturedRef.isEmpty() ? Ownership.UNIQUE : Ownership.LOCAL_FRESH,
                        null);
        if (!capturedRef.isEmpty()) {
            w.flow.heap =
                    w.flow.heap.writeElement(
                            objRef, null, capturedRef, false, w.pinnedNodesAt(objExpr));
        }
        return EvalResult.of(objRef, objCap);
    }

    static EvalResult evalClassExpression(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.TypeDeclExpr clsExpr,
            TypedTypeDecl clsDecl) {
        propagateIsolatedStaticBlockEffects(ec, w, clsDecl);
        return EvalResult.constShared(
                collectCapturedRef(
                        ec, w, clsDecl.capturedBindings(), 0, clsDecl, "captured class", clsExpr));
    }

    private static void propagateIsolatedStaticBlockEffects(
            EffectChecker ec, CoreEffectAnalyzer w, TypedTypeDecl decl) {
        if (!decl.hasStaticBlock() || decl.staticStatements().isEmpty()) {
            return;
        }
        ParsedEffectPrefix emptyReq =
                new ParsedEffectPrefix(
                        EnumSet.noneOf(Effect.class),
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of());
        CoreEffectAnalyzer ba =
                new CoreEffectAnalyzer(
                        ec,
                        w.tree,
                        CoreEffectAnalyzer.OwnerKind.STATIC_BLOCK,
                        null,
                        decl,
                        decl.staticBlockSpan(),
                        false,
                        List.of(),
                        false,
                        new boolean[0],
                        new boolean[0],
                        new boolean[0],
                        false,
                        false,
                        emptyReq,
                        Set.of(),
                        true);
        var unusedStmts = ba.evalStatements(decl.staticStatements(), true);
        w.accum.nothrow = w.accum.nothrow && ba.accum.nothrow;
        w.accum.terminating = w.accum.terminating && ba.accum.terminating;
        w.accum.throwsJavaError = w.accum.throwsJavaError || ba.accum.throwsJavaError;
        // For top-level or callables with declared purity/hermetic/deterministic constraints,
        // verifyStaticBlocksInCallable emits the canonical "static block inside ..." diagnostic;
        // for unconstrained helpers (e.g. untyped fns), propagate hermetic/deterministic into the
        // helper's inferred summary so pure callers cannot smuggle io/volatile (BIP032).
        if (w.config.isFunctionOrInit() && !w.config.constrainedPureOrHermetic()) {
            w.accum.hermetic = w.accum.hermetic && ba.accum.hermetic;
            w.accum.deterministic = w.accum.deterministic && ba.accum.deterministic;
        }
    }

    static EvalResult evalEnumExpression(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.TypeDeclExpr enumExpr,
            TypedTypeDecl enumDecl) {
        ValueRef captured =
                collectCapturedRef(
                        ec, w, enumDecl.capturedBindings(), 0, enumDecl, "captured enum", enumExpr);
        for (TypedTypeDecl.TypedEnumConstant c : enumDecl.enumConstants()) {
            if (c.initExpr() == null) {
                continue;
            }
            boolean prevHerm = w.accum.hermetic;
            boolean prevDet = w.accum.deterministic;
            boolean prevMutThis = w.accum.mutThis;
            w.accum.hermetic = true;
            w.accum.deterministic = true;
            w.accum.mutThis = false;
            EvalResult initEval = w.eval(c.initExpr());
            boolean initHerm = w.accum.hermetic;
            boolean initDet = w.accum.deterministic;
            boolean initMutThis = w.accum.mutThis;
            w.accum.hermetic = prevHerm && initHerm;
            w.accum.deterministic = prevDet && initDet;
            w.accum.mutThis = prevMutThis || initMutThis;
            if (!initHerm || !initDet || initMutThis) {
                w.report("Enum constant initializer must be pure: " + c.name(), c.initExpr());
            } else if (enumDecl.typeDescriptor() != null
                    && enumDecl.typeDescriptor().enumValueType != null
                    && !ec.javaResolver.isDeeplyImmutable(w.effectiveType(c.initExpr()))) {
                w.checkTransfer(
                        initEval.ref(),
                        initEval.cap(),
                        org.babblelang.analysis.model.Capability.CONST_SHARED,
                        w.effectiveType(c.initExpr()),
                        enumDecl.typeDescriptor().enumValueType,
                        "enum constant " + c.name(),
                        c.initExpr());
            }
        }
        if (enumDecl.typeDescriptor() != null
                && enumDecl.typeDescriptor().enumNeedsRuntimeDuplicateCheck) {
            w.accum.nothrow = false;
        }
        if (enumDecl.hasStaticBlock() && !enumDecl.staticStatements().isEmpty()) {
            boolean prevHerm = w.accum.hermetic;
            boolean prevDet = w.accum.deterministic;
            boolean prevMutThis = w.accum.mutThis;
            boolean prevNothrow = w.accum.nothrow;
            boolean prevTerm = w.accum.terminating;
            w.accum.hermetic = true;
            w.accum.deterministic = true;
            w.accum.mutThis = false;
            w.accum.nothrow = true;
            w.accum.terminating = true;
            w.evalStatements(enumDecl.staticStatements(), true);
            w.accum.hermetic = prevHerm && w.accum.hermetic;
            w.accum.deterministic = prevDet && w.accum.deterministic;
            w.accum.mutThis = prevMutThis || w.accum.mutThis;
            w.accum.nothrow = prevNothrow && w.accum.nothrow;
            w.accum.terminating = prevTerm && w.accum.terminating;
        }
        return EvalResult.constShared(captured);
    }

    static EvalResult evalInterfaceExpression(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.TypeDeclExpr ifaceExpr,
            TypedTypeDecl ifaceDecl) {
        propagateIsolatedStaticBlockEffects(ec, w, ifaceDecl);
        for (TypedExpr stmt : ifaceDecl.bodyStatements()) {
            if (stmt instanceof TypedExpr.LocalDecl def) {
                if (def.init() instanceof TypedExpr.Lambda methodLam) {
                    TypedCallable mc = w.tree.callable(methodLam.callableId());
                    ValueRef cap =
                            collectCapturedRef(
                                    ec,
                                    w,
                                    mc != null ? mc.capturedBindings() : List.of(),
                                    methodLam.callableId(),
                                    null,
                                    "interface method " + def.name(),
                                    methodLam);
                    w.markStoredRef(cap, "interface method " + def.name(), def);
                } else if (def.init() instanceof TypedExpr.OverloadLiteral ov) {
                    ValueRef cap =
                            collectOverloadCaptures(ec, w, ov, "interface method " + def.name());
                    w.markStoredRef(cap, "interface method " + def.name(), def);
                }
            }
        }
        return EvalResult.EMPTY_CONST_SHARED;
    }

    private static ValueRef collectOverloadCaptures(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.OverloadLiteral ov,
            String destination) {
        ValueRef acc = ValueRef.EMPTY;
        for (TypedExpr arm : ov.alternatives()) {
            ValueRef armRef;
            if (arm instanceof TypedExpr.Lambda lam) {
                TypedCallable mc = w.tree.callable(lam.callableId());
                armRef =
                        collectCapturedRef(
                                ec,
                                w,
                                mc != null ? mc.capturedBindings() : List.of(),
                                lam.callableId(),
                                null,
                                destination,
                                lam);
            } else {
                armRef = w.eval(arm).ref();
            }
            acc = ValueRef.join(acc, armRef);
        }
        return acc;
    }

    static ValueRef collectCapturedRef(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            List<BindingId> capturedBindings,
            int fnCid,
            TypedTypeDecl typeDecl,
            String destination,
            TypedExpr site) {
        shareNamedModuleDefs(
                w,
                typeDecl != null
                        ? ModuleDefCaptures.ofType(w.tree, typeDecl.id())
                        : ModuleDefCaptures.ofCallable(w.tree, fnCid),
                typeDecl != null,
                site);
        if (capturedBindings == null || capturedBindings.isEmpty()) {
            return ValueRef.EMPTY;
        }
        Set<Object> scopeEscaped = collectMethodEscapedDecls(ec, fnCid, typeDecl);
        Map<Object, Boolean> scopeMutated = collectMethodMutatedDecls(ec, fnCid, typeDecl);
        ValueRef captured = ValueRef.EMPTY;
        for (BindingId decl : capturedBindings) {
            if (decl == null) {
                continue;
            }
            BindingInfo info = w.tree.bindingInfo(decl);
            ValueRef ref = w.flow.env.get(decl);
            if (ref == null && w.config.paramIndex().containsKey(decl)) {
                int idx = w.config.paramIndex().get(decl);
                ref =
                        ec.javaResolver.isDeeplyImmutable(info != null ? info.type() : Type.ANY)
                                ? ValueRef.EMPTY
                                : ValueRef.of(new NodeId.Param(idx));
            } else if (ref == null && w.config.pseudoForwarded().containsKey(decl)) {
                ref = ValueRef.of(new NodeId.Param(w.config.pseudoForwarded().get(decl)));
            }
            if (ref == null) {
                if (scopeEscaped.contains(decl)) {
                    w.accum.escapedOuterDecls.add(decl);
                }
                Boolean innerShallow = scopeMutated.get(decl);
                if (innerShallow != null) {
                    w.accum.mutatedOuterDecls.merge(decl, innerShallow, (a, b) -> a && b);
                }
                continue;
            }
            if (ref.moved()) {
                w.reportOnce("Use of moved variable " + decl.name(), site);
                continue;
            }
            Boolean innerShallow = scopeMutated.get(decl);
            if (innerShallow != null) {
                w.recordTargetMutation(ref, site, destination, site, innerShallow);
            }
            if (w.flow.heap.isOwnedShell(ref)) {
                if (typeDecl != null) {
                    EffectEscapeRules.demoteKeepLocalFresh(w.state, ref);
                } else {
                    EffectEscapeRules.demoteToShared(w.state, ref);
                }
            }
            if (scopeEscaped.contains(decl)) {
                w.markStoredRef(ref, destination, site);
            }
            if (w.config.paramIndex().containsKey(decl)
                    || w.config.pseudoForwarded().containsKey(decl)
                    || typeDecl != null) {
                captured = ValueRef.join(captured, ref.withoutSourceBinding());
                if (typeDecl != null && info != null && info.isVar()) {
                    captured = ValueRef.join(captured, ValueRef.EXTERNAL);
                }
            } else {
                w.markStoredRef(ref, destination, site);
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

    static EvalResult checkClosureCaptureEscape(
            EffectChecker ec, CoreEffectAnalyzer w, TypedExpr.Lambda lam) {
        int innerCid = lam.callableId();
        TypedCallable inner = w.tree.callable(innerCid);
        if (inner == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        boolean frameLocal =
                (w.ownerCallableId > 0
                                && Integer.valueOf(w.ownerCallableId)
                                        .equals(ec.frameLocalOwner.get(innerCid)))
                        || ec.scopedParallelCallbacks.contains(innerCid);
        boolean scopedParallel = ec.scopedParallelCallbacks.contains(innerCid);
        CallableSummary innerSum = ec.summaries.get(innerCid);
        List<CaptureInfo.CapturedSlot> capturedSlots = new ArrayList<>();
        Set<NodeId> capturedElements = new HashSet<>();
        Map<Object, Boolean> mutatedOuter = ec.closureMutatedDecls.getOrDefault(innerCid, Map.of());
        if (w.callableContainsThis(inner)) {
            boolean mutThis = innerSum != null && innerSum.effects().mutThis();
            boolean shallowThis = mutThis && !innerSum.deepMutThis();
            Capability thisSlotCap =
                    (scopedParallel && !mutThis && w.thisCap != null && w.thisCap.isMut())
                            ? Capability.CONST_BORROWED
                            : w.thisCap;
            capturedSlots.add(
                    new CaptureInfo.CapturedSlot(
                            Set.of(NodeId.This.INSTANCE),
                            mutThis,
                            shallowThis,
                            thisSlotCap,
                            "this"));
            if (!frameLocal) {
                capturedElements.add(NodeId.This.INSTANCE);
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
                w.markStoredRef(ValueRef.THIS, "captured closure", lam);
            }
        }
        Set<Object> innerEscaped = ec.closureEscapedDecls.get(innerCid);
        boolean outerVarCaptured = false;
        boolean outerMutCaptured = false;
        boolean outerBorrowedCaptured = false;
        shareNamedModuleDefs(w, ModuleDefCaptures.ofCallable(w.tree, innerCid), false, lam);
        for (BindingId decl : inner.capturedBindings()) {
            if (decl == null) {
                continue;
            }
            BindingInfo info = w.tree.bindingInfo(decl);
            Type declType = info != null ? info.type() : Type.ANY;
            boolean isVar = info != null && info.isVar();
            ValueRef ref = w.flow.env.get(decl);
            if (ref == null && w.config.paramIndex().containsKey(decl)) {
                int idx = w.config.paramIndex().get(decl);
                ref =
                        ec.javaResolver.isDeeplyImmutable(declType)
                                ? ValueRef.EMPTY
                                : ValueRef.of(new NodeId.Param(idx));
            } else if (ref == null && w.config.pseudoForwarded().containsKey(decl)) {
                ref = ValueRef.of(new NodeId.Param(w.config.pseudoForwarded().get(decl)));
            }
            if (ref == null) {
                if (isVar) {
                    outerVarCaptured = true;
                }
                Capability outerCap = resolveBindingCap(w, decl);
                if (outerCap != null) {
                    if (outerCap.isMut()) {
                        outerMutCaptured = true;
                    }
                    if (outerCap.isBorrowed()) {
                        outerBorrowedCaptured = true;
                    }
                }
                if (innerEscaped != null && innerEscaped.contains(decl)) {
                    w.accum.escapedOuterDecls.add(decl);
                }
                Boolean innerShallow = mutatedOuter.get(decl);
                if (innerShallow != null) {
                    w.accum.mutatedOuterDecls.merge(decl, innerShallow, (a, b) -> a && b);
                }
                continue;
            }
            if (ref.moved()) {
                w.reportOnce("Use of moved variable " + decl.name(), lam);
                continue;
            }
            // Escaping closures demote captured UNIQUE locals immediately; frame-local closures
            // pin them via Liveness + AliasHeap.pinnedNodes until dead (§5.3 rule 9, Law 14).
            if (!frameLocal && w.flow.heap.isOwnedShell(ref)) {
                EffectEscapeRules.demoteToShared(w.state, ref);
            }
            if (!ref.isEmpty() || isVar) {
                Boolean shallowFlag = mutatedOuter.get(decl);
                boolean capMut = shallowFlag != null;
                boolean capShallow = Boolean.TRUE.equals(shallowFlag);
                Capability declCap = w.flow.bindingCap(decl);
                if (declCap == null) {
                    declCap = ec.bindingCapabilities.get(decl);
                }
                if (declCap == null) {
                    declCap =
                            ec.javaResolver.isDeeplyImmutable(declType)
                                    ? Capability.CONST_SHARED
                                    : Capability.CONST_BORROWED;
                }
                if (scopedParallel
                        && !isVar
                        && !capMut
                        && (declCap.isMut() || declCap == Capability.CONST_BORROWED)
                        && !ec.host.isQualSync(declType, declCap)) {
                    // BIP078-D1 soundness guard: reject scoped const borrow of any local that
                    // aliases an external/global mutable object (`NodeId.External` or file/static
                    // scope `OuterBinding`), because external aliases are invisible to call-site
                    // exclusivity.
                    AliasHeap.RootSummary own = w.flow.heap.owners(ref.nodes(), true);
                    boolean aliasesGlobal = own.hasExternal();
                    if (!aliasesGlobal && w.ownerCallableId > 0) {
                        for (Object ob : own.outerBindings()) {
                            if (ob instanceof BindingId obi) {
                                BindingInfo obiInfo = w.tree.bindingInfo(obi);
                                if (obiInfo == null
                                        || obiInfo.isFileScope()
                                        || obiInfo.isStaticBodyScope()
                                        || obiInfo.enclosingFunctionCallableId() == 0) {
                                    aliasesGlobal = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (aliasesGlobal) {
                        w.reportOnce(
                                "Scoped threadsafe callback cannot borrow external/global variable '"
                                        + decl.name()
                                        + "'",
                                lam);
                    }
                    declCap = Capability.CONST_BORROWED;
                }
                if (w.state.activeParallelBranch != null) {
                    ParallelEffectAnalyzer.onBranchOuterCapture(
                            w,
                            w.state.activeParallelBranch,
                            decl,
                            info,
                            declType,
                            declCap,
                            decl.name());
                }
                capturedSlots.add(
                        new CaptureInfo.CapturedSlot(
                                ref.nodes(),
                                isVar ? decl : null,
                                capMut,
                                capShallow,
                                declCap,
                                decl.name()));
                CaptureInfo nestedCap = w.flow.heap.captureOf(ref);
                if (nestedCap != null) {
                    for (CaptureInfo.CapturedSlot ns : nestedCap.slots()) {
                        capturedSlots.add(ns);
                    }
                }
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
                    w.markStoredRef(ref, "captured closure", lam);
                }
                Boolean innerShallow = mutatedOuter.get(decl);
                if (innerShallow != null) {
                    w.recordTargetMutation(ref, lam, "captured closure", lam, innerShallow);
                }
                capturedElements.addAll(ref.nodes());
            } else if (!frameLocal) {
                w.markStoredRef(ref, "captured closure", lam);
                capturedElements.addAll(ref.nodes());
            } else {
                if (innerEscaped != null && innerEscaped.contains(decl)) {
                    w.markStoredRef(ref, "captured closure", lam);
                }
                Boolean innerShallow = mutatedOuter.get(decl);
                if (innerShallow != null) {
                    w.recordTargetMutation(ref, lam, "captured closure", lam, innerShallow);
                }
            }
        }
        collectOuterRefNodesForCallable(ec, w, inner, inner.span(), capturedElements);
        Map<Object, CaptureInfo.AssignedVarEffect> assignedVars =
                ec.closureAssignedVars.getOrDefault(innerCid, Map.of());
        CaptureInfo capInfo =
                CaptureInfo.of(
                        capturedSlots,
                        innerSum != null ? innerSum.frameReadOwners() : Set.of(),
                        innerSum != null ? innerSum.frameWriteOwners() : Set.of(),
                        assignedVars);
        boolean capturesBorrowed = outerBorrowedCaptured;
        boolean capturesMutOrVar = outerVarCaptured || outerMutCaptured;
        for (CaptureInfo.CapturedSlot slot : capturedSlots) {
            if (slot.varBinding() != null || slot.capability().isMut()) {
                capturesMutOrVar = true;
            }
            if (slot.capability().isBorrowed()) {
                capturesBorrowed = true;
            }
        }
        Capability closureCap;
        if (capturesMutOrVar) {
            closureCap =
                    capturesBorrowed
                            ? Capability.MUT_BORROWED
                            : (frameLocal ? Capability.MUT_UNIQUE : Capability.MUT_SHARED);
        } else if (capturesBorrowed) {
            closureCap = Capability.CONST_BORROWED;
        } else {
            closureCap = Capability.CONST_SHARED;
        }
        if (capInfo == null && capturedElements.isEmpty()) {
            return EvalResult.of(ValueRef.EMPTY, closureCap);
        }
        ValueRef closRef =
                w.flow.allocate(
                        lam.nodeId(),
                        frameLocal ? Ownership.LOCAL_FRESH : Ownership.SHARED,
                        capInfo);
        if (!capturedElements.isEmpty()) {
            w.flow.heap =
                    w.flow.heap.writeElement(
                            closRef, null, ValueRef.of(capturedElements), false, Set.of());
        }
        return EvalResult.of(closRef, closureCap);
    }

    private static void collectOuterRefNodesForCallable(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedCallable inner,
            SourceSpan rootSpan,
            Set<NodeId> out) {
        if (inner == null) {
            return;
        }
        for (TypedParam p : inner.params()) {
            if (p.defaultValue() != null) {
                collectOuterRefNodes(ec, w, rootSpan, p.defaultValue(), out);
            }
        }
        if (inner.body() != null) {
            collectOuterRefNodes(ec, w, rootSpan, inner.body(), out);
        }
    }

    private static void collectOuterRefNodes(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            SourceSpan rootSpan,
            TypedExpr expr,
            Set<NodeId> out) {
        if (expr == null) {
            return;
        }
        BindingId refDecl = null;
        if (expr instanceof TypedExpr.VarRef ref) {
            refDecl = ref.binding();
        } else if (expr instanceof TypedExpr.Assign assign) {
            refDecl = assign.binding();
        } else if (expr instanceof TypedExpr.Lambda nestedLam) {
            collectOuterRefNodesForCallable(
                    ec, w, w.tree.callable(nestedLam.callableId()), rootSpan, out);
            return;
        } else if (expr instanceof TypedExpr.TypeDeclExpr tdExpr) {
            TypedTypeDecl td = w.tree.typeDecl(tdExpr.typeDeclId());
            if (td != null) {
                for (TypedExpr s : td.bodyStatements()) {
                    collectOuterRefNodes(ec, w, rootSpan, s, out);
                }
                for (TypedCallable m : td.methods()) {
                    collectOuterRefNodesForCallable(ec, w, m, rootSpan, out);
                }
                for (TypedCallable c : td.inits()) {
                    collectOuterRefNodesForCallable(ec, w, c, rootSpan, out);
                }
            }
            return;
        }
        if (refDecl != null) {
            BindingInfo info = w.tree.bindingInfo(refDecl);
            if (info != null && !rootSpan.contains(info.span())) {
                ValueRef bound = w.flow.env.get(refDecl);
                if (bound != null) {
                    if (!bound.isEmpty() && !bound.moved()) {
                        out.addAll(bound.nodes());
                    }
                } else {
                    Type declType = info.type();
                    if (declType != null
                            && declType != Type.ERROR
                            && !ec.javaResolver.isDeeplyImmutable(declType)
                            && !(declType instanceof Type.Function)
                            && !(declType instanceof Type.Overloaded)
                            && !(declType instanceof Type.ClassValue)
                            && !(declType instanceof Type.JavaClassValue)
                            && !(declType instanceof Type.JavaPackage)
                            && !(declType instanceof Type.Module)) {
                        w.flow.heap = w.flow.heap.ensureOuterBinding(refDecl);
                        out.add(new NodeId.OuterBinding(refDecl));
                    }
                }
            }
        }
        TypedTreeWalk.forEachChild(
                expr, child -> collectOuterRefNodes(ec, w, rootSpan, child, out));
    }

    static String literalIndexSegment(TypedExpr[] argExprs) {
        if (argExprs == null || argExprs.length == 0 || argExprs[0] == null) {
            return null;
        }
        TypedExpr expr = CoreEffectAnalyzer.unwrapParens(argExprs[0]);
        Long iv = EffectEscapeRules.tryEvalIntegerConstant(expr);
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
        EvalResult defEval = w.eval(defaultExpr);
        ValueRef defRef = defEval.ref();
        Capability defCap = defEval.cap();
        Type pType = param.type();
        boolean imm = w.ec.javaResolver.isDeeplyImmutable(pType);
        boolean unattachedUnique =
                w.isUnattachedUniqueOrImmutable(defRef, w.effectiveType(defaultExpr), defaultExpr);
        boolean reportedDefaultErr = false;
        if (w.accum.uniqueParams[index] && !imm) {
            if (w.isFrozenCap(defaultExpr) && param.isMut()) {
                reportedDefaultErr = true;
                w.reportOnce(
                        "Default value for mut unique parameter " + paramName + " cannot be const",
                        defaultExpr);
            } else if (!unattachedUnique) {
                reportedDefaultErr = true;
                w.reportOnce(
                        "Default value for unique parameter " + paramName + " must be unique",
                        defaultExpr);
            }
        }
        if (w.accum.mutParams[index] && !imm) {
            Type defExprType = w.effectiveType(defaultExpr);
            boolean samAdapt = EffectEscapeRules.isImplicitSamAdaptation(defExprType, pType);
            if (!defCap.isMut() && !w.ec.javaResolver.isDeeplyImmutable(defExprType) && !samAdapt) {
                reportedDefaultErr = true;
                w.reportOnce(
                        "Default value for mut parameter "
                                + paramName
                                + " cannot be "
                                + defCap.display(),
                        defaultExpr);
            }
            if (w.accum.borrowParams[index]) {
                w.recordTargetMutation(
                        defRef,
                        defaultExpr,
                        "default value for mut parameter " + paramName,
                        defaultExpr,
                        false);
                RootSummary exp = w.flow.heap.exposes(defRef);
                if (!exp.isEmpty() || !unattachedUnique) {
                    reportedDefaultErr = true;
                    w.reportOnce(
                            "Exclusivity error: default value for mut parameter "
                                    + paramName
                                    + " must be a fresh unique value",
                            defaultExpr);
                }
            }
        }
        if (!w.accum.borrowParams[index] && !imm) {
            int beforeDiags = w.reportedMessages.size();
            EffectEscapeRules.markStoredRef(
                    w.state,
                    defRef,
                    "default value for shared parameter " + paramName,
                    defaultExpr,
                    false,
                    true,
                    false,
                    w);
            if (!reportedDefaultErr
                    && w.reportedMessages.size() == beforeDiags
                    && param.capability() != null
                    && !w.accum.mutParams[index]
                    && !w.accum.uniqueParams[index]) {
                w.checkTransfer(
                        defRef,
                        w.capOf(defaultExpr),
                        param.capability(),
                        w.effectiveType(defaultExpr),
                        pType,
                        "default value for parameter " + paramName,
                        defaultExpr);
            }
        }
        if (!imm && !defRef.isEmpty() && !w.accum.uniqueParams[index] && param.binding() != null) {
            ValueRef cur = w.flow.env.get(param.binding());
            if (cur != null) {
                w.flow.env.put(param.binding(), ValueRef.join(cur, defRef).withoutSourceBinding());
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
        // The embedded standard library's initialization is vouched for (it binds Java classes).
        boolean trustedInit = ec.host.hostEffects().trustedInit();
        boolean requireHermeticInit = !trustedInit && !ec.host.hostEffects().allowTopLevelIO();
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
        Set<BindingId> namedEarlier = new HashSet<>();
        for (TypedExpr expr : tree.topLevelStatements()) {
            top.accum.hermetic = true;
            top.evalIgnored(expr);
            // Its own initializer counts: `def b = make(fn () -> b.n)` must not move b out either.
            namedEarlier.addAll(ModuleDefCaptures.namedByClosuresIn(tree, expr));
            if (expr instanceof TypedExpr.LocalDecl def && namedEarlier.contains(def.binding())) {
                shareForwardNamedDef(top, def.binding());
            }
            if (!top.accum.hermetic) {
                allTopHermetic = false;
                if (requireHermeticInit) {
                    ec.host.effectDiagnostic(
                            "Top-level io is disabled on this engine", expr.span());
                }
            }
        }
        ec.nodeCapabilities.putAll(top.exprCaps);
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
            ec.host
                    .moduleInterface()
                    .setInitHermetic(trustedInit || (allTopHermetic && allStaticsHermetic));
        }
    }

    /**
     * The module defs a closure or type names are globals it reads, not captures: they add nothing
     * to its capability or to the references it holds, whose mutable state the effect axis already
     * tracks. They only lose their uniqueness, as a lexical capture does, so none can be moved out
     * while the closure or type can still reach it, and naming one that has been moved is an error
     * ({@code BIP032} round 30).
     */
    private static void shareNamedModuleDefs(
            CoreEffectAnalyzer w, Set<BindingId> defs, boolean byType, TypedExpr site) {
        for (BindingId def : defs) {
            ValueRef ref = w.flow.env.get(def);
            if (ref == null) {
                continue;
            }
            if (ref.moved()) {
                w.reportOnce("Use of moved variable " + def.name(), site);
            } else if (w.flow.heap.isOwnedShell(ref)) {
                if (byType) {
                    EffectEscapeRules.demoteKeepLocalFresh(w.state, ref);
                } else {
                    EffectEscapeRules.demoteToShared(w.state, ref);
                }
            }
        }
    }

    /**
     * A closure or type created before a module def names it, and keeps it reachable: the def is
     * then shared from the start, as if the closure or type had been created after it ({@code
     * BIP032} round 30).
     */
    private static void shareForwardNamedDef(CoreEffectAnalyzer top, BindingId def) {
        ValueRef ref = top.flow.env.get(def);
        if (ref == null || !top.flow.heap.isOwnedShell(ref)) {
            return;
        }
        EffectEscapeRules.demoteToShared(top.state, ref);
        Capability cap = top.flow.bindingCap(def);
        if (cap != null && cap.isUnique()) {
            top.flow.setBindingCap(
                    def, cap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED);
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
                                || td.kind() == ClassShape.Kind.INTERFACE
                                || td.kind() == ClassShape.Kind.ENUM)) {
                    if (!checkConstrainedBlock(
                            ec,
                            tree,
                            td,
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
            TypedTypeDecl ownerTd,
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
                        ownerTd,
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
        var unusedStaticStmts = ba.evalStatements(stmts, true);
        ec.nodeCapabilities.putAll(ba.exprCaps);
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
        } else if (constraints.contains(Effect.NOTHROW) && !ba.accum.nothrow) {
            ec.host.effectDiagnostic(
                    "static block inside nothrow function violates nothrow guarantee", blockSpan);
        } else if (requireHermeticTop && !ba.accum.hermetic) {
            ec.host.effectDiagnostic(
                    "Top-level static block io is disabled on this engine", blockSpan);
        }
        return ba.accum.hermetic;
    }

    static boolean endsWithReturn(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur != null) {
            if (cur instanceof TypedExpr.Return) {
                return true;
            }
            if (cur instanceof TypedExpr.Block blk) {
                List<TypedExpr> stmts = blk.statements();
                if (stmts.isEmpty()) {
                    return false;
                }
                cur = stmts.get(stmts.size() - 1);
            } else if (cur instanceof TypedExpr.Literally lit) {
                cur = lit.body();
            } else {
                return false;
            }
        }
        return false;
    }

    static void applyErasedNarrowCaps(CoreEffectAnalyzer w, TypedExpr expr) {
        applyErasedNarrowCapsInto(w, expr, false);
    }

    static void applyErasedNarrowCapsNegated(CoreEffectAnalyzer w, TypedExpr expr) {
        applyErasedNarrowCapsInto(w, expr, true);
    }

    static boolean hasBorrowedCaptureOrOwner(CoreEffectAnalyzer w, ValueRef ref) {
        if (ref.isEmpty()) {
            return false;
        }
        CaptureInfo ci = w.flow.heap.captureOf(ref);
        if (ci != null) {
            for (CaptureInfo.CapturedSlot slot : ci.slots()) {
                if (slot.capability().isBorrowed()) {
                    return true;
                }
            }
        }
        RootSummary own = w.flow.heap.owners(ref.nodes(), true);
        return own.hasThis() || !own.params().isEmpty();
    }

    static Capability resolveBindingCap(CoreEffectAnalyzer w, BindingId decl) {
        Capability cap = w.flow.bindingCap(decl);
        return cap != null ? cap : w.ec.bindingCapabilities.get(decl);
    }

    static void evalOuterDef(
            CoreEffectAnalyzer w,
            TypedExpr.LocalDecl def,
            ValueRef init,
            BindingId binding,
            BindingInfo info,
            Type defType,
            org.babblelang.analysis.model.LoweringTargets.DefKind kind) {
        Capability initCap = def.init() != null ? w.capOf(def.init()) : Capability.CONST_SHARED;
        boolean mustShare =
                kind == org.babblelang.analysis.model.LoweringTargets.DefKind.STATIC
                        || (info != null && (info.isFileScope() || info.isStaticBodyScope()));
        if (def.init() != null) {
            Capability targetCap =
                    def.declaredCapability() != null
                            ? def.declaredCapability()
                            : (mustShare && initCap.isBorrowed() && !w.isDeeplyImmutable(defType)
                                    ? (initCap.isMut()
                                            ? Capability.MUT_SHARED
                                            : Capability.CONST_SHARED)
                                    : null);
            if (targetCap != null) {
                w.checkTransfer(
                        init,
                        initCap,
                        targetCap,
                        w.effectiveType(def.init()),
                        defType,
                        def.name(),
                        def);
            }
        }
        Capability globalCap =
                def.declaredCapability() != null
                        ? def.declaredCapability()
                        : (w.isDeeplyImmutable(defType)
                                ? Capability.CONST_SHARED
                                : (initCap.isBorrowed() && !mustShare
                                        ? initCap
                                        : (initCap.isMut()
                                                ? Capability.MUT_SHARED
                                                : Capability.CONST_SHARED)));
        if (binding != null) {
            w.flow.setBindingCap(binding, globalCap);
            w.ec.recordBindingCap(binding, globalCap);
        }
        if (kind == org.babblelang.analysis.model.LoweringTargets.DefKind.STATIC
                && w.ownerTypeDecl != null) {
            w.ec.recordStaticFieldCap(w.ownerTypeDecl.typeDescriptor().id, def.name(), globalCap);
        }
        if (init.sourceBinding() != null && w.flow.heap.isOwnedShell(init)) {
            EffectEscapeRules.demoteToShared(w.state, init);
            if (initCap.isUnique()) {
                w.flow.setBindingCap(
                        init.sourceBinding(),
                        initCap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED);
            }
        }
        w.markStoredRef(init, "outer binding " + def.name(), def);
    }

    static void checkOuterVarAssign(
            CoreEffectAnalyzer w,
            BindingId decl,
            BindingInfo info,
            ValueRef assignedVal,
            Capability rhsCap,
            Type rhsType,
            Type dType,
            String assignedName,
            TypedExpr assign) {
        if (w.isDeeplyImmutable(dType)) {
            return;
        }
        Capability targetCap = resolveBindingCap(w, decl);
        if (info != null && info.declaredType() != null) {
            if (targetCap != null) {
                w.checkTransfer(
                        assignedVal,
                        rhsCap,
                        targetCap,
                        rhsType,
                        dType,
                        "variable " + assignedName,
                        assign);
            }
            return;
        }
        boolean mustShare =
                info != null
                        && (info.isFileScope()
                                || info.isStaticBodyScope()
                                || info.enclosingFunctionCallableId() == 0);
        if (mustShare && rhsCap.isBorrowed()) {
            w.checkTransfer(
                    assignedVal,
                    rhsCap,
                    rhsCap.isMut() ? Capability.MUT_SHARED : Capability.CONST_SHARED,
                    rhsType,
                    dType,
                    "variable " + assignedName,
                    assign);
        } else {
            w.ec.recordBindingCap(decl, rhsCap);
        }
    }

    static void seedTopLevelBindingCapabilities(EffectChecker ec, TypedProgramTree tree) {
        if (!tree.sessionBindingCapabilities().isEmpty()) {
            ec.bindingCapabilities.putAll(tree.sessionBindingCapabilities());
        }
        for (TypedExpr stmt : tree.topLevelStatements()) {
            seedTopLevelBindingCapExpr(ec, stmt, null);
        }
        for (TypedTypeDecl td : tree.types()) {
            String typeId = td.typeDescriptor() != null ? td.typeDescriptor().id : null;
            for (TypedExpr stmt : td.staticStatements()) {
                seedTopLevelBindingCapExpr(ec, stmt, typeId);
            }
        }
    }

    private static void seedTopLevelBindingCapExpr(
            EffectChecker ec, TypedExpr expr, String staticOwnerTypeId) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl def && def.binding() != null) {
            Capability cap;
            if (def.declaredCapability() != null) {
                cap = def.declaredCapability();
            } else if (ec.javaResolver.isDeeplyImmutable(def.type())) {
                cap = Capability.CONST_SHARED;
            } else if (def.init() instanceof TypedExpr.VarRef vr && vr.binding() != null) {
                Capability refCap = ec.bindingCapabilities.get(vr.binding());
                cap = refCap != null ? refCap : Capability.CONST_SHARED;
            } else if (def.init() instanceof TypedExpr.CallJava
                    || def.init() instanceof TypedExpr.NewBabble
                    || def.init() instanceof TypedExpr.CollectionNew
                    || def.init() instanceof TypedExpr.ArrayNew
                    || def.init() instanceof TypedExpr.TypeDeclExpr) {
                cap = Capability.MUT_SHARED;
            } else if (def.init() instanceof TypedExpr.CallCollection cc) {
                cap =
                        "iterator".equals(cc.methodName()) || "listIterator".equals(cc.methodName())
                                ? Capability.MUT_BORROWED
                                : Capability.MUT_SHARED;
            } else if (def.init() instanceof TypedExpr.CallMethod cm) {
                cap = topLevelCallReturnCap(cm.calleeType(), cm.methodName());
            } else if (def.init() instanceof TypedExpr.CallBabble cb) {
                Type ct = cb.calleeExpr() != null ? cb.calleeExpr().type() : null;
                cap = topLevelCallReturnCap(ct, null);
            } else if (def.init() instanceof TypedExpr.InvokeValue iv) {
                Type ct = iv.calleeExpr() != null ? iv.calleeExpr().type() : null;
                cap = topLevelCallReturnCap(ct, null);
            } else {
                cap = Capability.CONST_SHARED;
            }
            ec.bindingCapabilities.put(def.binding(), cap);
            if (staticOwnerTypeId != null) {
                ec.staticFieldCapabilities.put(staticOwnerTypeId + "#" + def.name(), cap);
            }
        }
        TypedTreeWalk.forEachChild(
                expr, child -> seedTopLevelBindingCapExpr(ec, child, staticOwnerTypeId));
    }

    private static Capability topLevelCallReturnCap(Type calleeType, String methodName) {
        if (calleeType instanceof Type.Function tf && tf.returnCapability() != null) {
            Capability rc = tf.returnCapability();
            return rc.isUnique()
                    ? (rc.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED)
                    : rc;
        }
        if (calleeType instanceof Type.Overloaded ov && !ov.alternatives().isEmpty()) {
            Capability joined = null;
            for (Type.Function tf : ov.alternatives()) {
                Capability c = topLevelCallReturnCap(tf, methodName);
                joined = joined == null ? c : Capability.join(joined, c);
            }
            if (joined != null) {
                return joined;
            }
        }
        if ("iterator".equals(methodName) || "listIterator".equals(methodName)) {
            return Capability.MUT_BORROWED;
        }
        return Capability.CONST_SHARED;
    }

    private static void applyErasedNarrowCapsInto(
            CoreEffectAnalyzer w, TypedExpr raw, boolean negated) {
        if (raw == null) {
            return;
        }
        TypedExpr u = CoreEffectAnalyzer.unwrapParens(raw);
        if (u instanceof TypedExpr.UnaryOp uo && uo.op() == TypedExpr.UnaryKind.NOT) {
            applyErasedNarrowCapsInto(w, uo.operand(), !negated);
            return;
        }
        if (u instanceof TypedExpr.BooleanOp bo) {
            if (!negated && bo.isAnd()) {
                applyErasedNarrowCapsInto(w, bo.left(), false);
                applyErasedNarrowCapsInto(w, bo.right(), false);
            } else if (negated && !bo.isAnd()) {
                applyErasedNarrowCapsInto(w, bo.left(), true);
                applyErasedNarrowCapsInto(w, bo.right(), true);
            }
            return;
        }
        if (!negated && u instanceof TypedExpr.TypeTest isExpr) {
            Type target = isExpr.targetType();
            Type before = w.effectiveType(isExpr.expr());
            if (target != null
                    && before != null
                    && w.ec.host.isErasedOrCovariantNarrow(before, target)) {
                TypedExpr lhs = CoreEffectAnalyzer.unwrapParens(isExpr.expr());
                if (lhs instanceof TypedExpr.VarRef ref && ref.binding() != null) {
                    w.flow.putNarrowCap(ref.binding(), Capability.CONST_BORROWED);
                }
            }
        }
    }
}
