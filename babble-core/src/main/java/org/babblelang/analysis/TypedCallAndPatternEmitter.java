package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;
import org.babblelang.parser.BabbleParser;

/**
 * Call-dispatch and match-pattern emitter for {@link TypingPass} / {@link TypedTreeEmitter} ({@code
 * BIP053-I1}).
 */
final class TypedCallAndPatternEmitter {
    private final TypedTreeEmitter b;

    TypedCallAndPatternEmitter(TypedTreeEmitter b) {
        this.b = b;
    }

    TypedExpr buildCall(BabbleParser.CallContext ctx) {
        List<TypedExpr.CallArg> args = buildCallArgs(ctx);
        LoweringTargets.ArgumentBinding argBinding = b.pass.analysis.calls().argumentBinding(ctx);
        String checkedType = b.results.callChecks.get(ctx);
        Type callType = b.typeOf(ctx);
        SourceSpan calleeSpan = b.span(ctx.nonOrExpr());
        int calleeLine = ctx.nonOrExpr().getStart().getLine();
        String calleeCheckedType = b.results.callChecks.get(ctx.nonOrExpr());

        Type calleeType = b.typeOf(ctx.nonOrExpr());
        if (ctx.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() instanceof BabbleParser.SuperExpressionContext sup) {
            BindingId selBinding =
                    b.resolution != null && b.resolution.variable(sel) != null
                            ? b.bindings.resolveResolutionVar(b.resolution.variable(sel), sel)
                            : null;
            return new TypedExpr.CallSuper(
                    b.nextNodeId++,
                    (TypedExpr.SuperRef) b.buildExpr(sup),
                    ScopeAnalysis.selectorName(sel),
                    selBinding,
                    calleeSpan,
                    calleeType,
                    b.origin(sel),
                    args,
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }

        Method javaMethod = b.checker.callSolver.resolvedMethod(ctx);
        Constructor<?> javaCtor = b.checker.callSolver.resolvedConstructor(ctx);
        if (javaMethod != null || javaCtor != null) {
            TypedExpr recv = null;
            boolean hasRecvSel = false;
            boolean safe = false;
            SourceSpan recvSpan = null;
            if (javaMethod != null
                    && ctx.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                    && sel.nonOrExpr() != null
                    && isDirectJavaMethodSelector(sel, javaMethod)) {
                recv = b.buildExpr(sel.nonOrExpr());
                hasRecvSel = true;
                safe = sel.safe != null;
                recvSpan = b.span(sel.nonOrExpr());
            } else {
                recv = b.buildExpr(ctx.nonOrExpr());
                recvSpan = calleeSpan;
            }
            TypedExpr.JavaMemberRef ref =
                    javaMethod != null
                            ? new TypedExpr.JavaMemberRef(
                                    javaMethod.getDeclaringClass(),
                                    javaMethod.getName(),
                                    javaMethod,
                                    null,
                                    Modifier.isStatic(javaMethod.getModifiers()))
                            : new TypedExpr.JavaMemberRef(
                                    javaCtor.getDeclaringClass(), "<init>", null, javaCtor, false);
            if (javaMethod != null && !Modifier.isStatic(javaMethod.getModifiers()) && hasRecvSel) {
                TypedExpr.CollectionReceiverKind colKind = classifyCollectionReceiver(recv.type());
                if (colKind != null) {
                    return new TypedExpr.CallCollection(
                            b.nextNodeId++,
                            recv,
                            safe,
                            colKind,
                            specForReceiverKind(colKind),
                            javaMethod.getName(),
                            ref,
                            b.checker.callSolver.isResolvedVarArgs(ctx),
                            calleeType,
                            b.origin(ctx.nonOrExpr()),
                            calleeSpan,
                            calleeLine,
                            calleeCheckedType,
                            args,
                            checkedType,
                            recvSpan,
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
            return new TypedExpr.CallJava(
                    b.nextNodeId++,
                    recv,
                    hasRecvSel,
                    safe,
                    ref,
                    b.checker.callSolver.isResolvedVarArgs(ctx),
                    calleeType,
                    b.origin(ctx.nonOrExpr()),
                    calleeSpan,
                    calleeLine,
                    calleeCheckedType,
                    args,
                    checkedType,
                    recvSpan,
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }

        if (ctx.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() != null
                && !hasSpreadArg(args)) {
            Type recvRaw = b.typeOf(sel.nonOrExpr());
            Type rangeElem = Type.rangeElement(Type.withoutNull(recvRaw));
            if (rangeElem != null) {
                String mName = ScopeAnalysis.selectorName(sel);
                Method rangeMethod =
                        DispatchTargetDeriver.resolveRangeJavaMethod(rangeElem, mName, args.size());
                if (rangeMethod != null) {
                    TypedExpr recv = b.buildExpr(sel.nonOrExpr());
                    TypedExpr.JavaMemberRef ref =
                            new TypedExpr.JavaMemberRef(
                                    rangeMethod.getDeclaringClass(),
                                    mName,
                                    rangeMethod,
                                    null,
                                    false);
                    return new TypedExpr.CallJava(
                            b.nextNodeId++,
                            recv,
                            true,
                            sel.safe != null,
                            ref,
                            false,
                            calleeType,
                            b.origin(ctx.nonOrExpr()),
                            calleeSpan,
                            calleeLine,
                            calleeCheckedType,
                            args,
                            checkedType,
                            b.span(sel.nonOrExpr()),
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
        }

        if (calleeType instanceof Type.ArrayOfFactory aof) {
            return new TypedExpr.ArrayNew(
                    b.nextNodeId++,
                    aof.element(),
                    true,
                    b.buildExpr(ctx.nonOrExpr()),
                    calleeType,
                    b.origin(ctx.nonOrExpr()),
                    calleeSpan,
                    b.pass.analysis.lowering().arrayCreationTarget(ctx),
                    args,
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }
        if (calleeType instanceof Type.CoreFlagSet && callType instanceof Type.FlagSet fs) {
            return new TypedExpr.FlagSetOp(
                    b.nextNodeId++,
                    LoweringTargets.FlagSetOpKind.OF,
                    fs,
                    null,
                    args,
                    false,
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }
        if (ctx.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() != null) {
            String memberName = ScopeAnalysis.selectorName(sel);
            Type recvType = b.typeOf(sel.nonOrExpr());
            if (recvType instanceof Type.CoreFlagSet cf && cf.enumType() != null) {
                LoweringTargets.FlagSetOpKind fsKind =
                        switch (memberName) {
                            case "of" -> LoweringTargets.FlagSetOpKind.OF;
                            case "fromBits" -> LoweringTargets.FlagSetOpKind.FROM_BITS;
                            case "fromBitsTruncating" ->
                                    LoweringTargets.FlagSetOpKind.FROM_BITS_TRUNCATING;
                            default -> null;
                        };
                if (fsKind != null) {
                    return new TypedExpr.FlagSetOp(
                            b.nextNodeId++,
                            fsKind,
                            new Type.FlagSet(cf.enumType()),
                            null,
                            args,
                            false,
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
            if (Type.withoutNull(recvType) instanceof Type.FlagSet fs) {
                LoweringTargets.FlagSetOpKind fsKind =
                        switch (memberName) {
                            case "has" -> LoweringTargets.FlagSetOpKind.HAS;
                            case "hasAll" -> LoweringTargets.FlagSetOpKind.HAS_ALL;
                            case "hasAny" -> LoweringTargets.FlagSetOpKind.HAS_ANY;
                            case "with" -> LoweringTargets.FlagSetOpKind.WITH;
                            case "without" -> LoweringTargets.FlagSetOpKind.WITHOUT;
                            case "isEmpty" -> LoweringTargets.FlagSetOpKind.IS_EMPTY;
                            case "size" -> LoweringTargets.FlagSetOpKind.SIZE;
                            case "toString" -> LoweringTargets.FlagSetOpKind.TO_STRING;
                            case "hashCode" -> LoweringTargets.FlagSetOpKind.HASH_CODE;
                            case "equals" -> LoweringTargets.FlagSetOpKind.EQUALS;
                            default -> null;
                        };
                if (fsKind != null) {
                    return new TypedExpr.FlagSetOp(
                            b.nextNodeId++,
                            fsKind,
                            fs,
                            b.buildExpr(sel.nonOrExpr()),
                            args,
                            sel.safe != null,
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
        }
        if (calleeType instanceof Type.TensorMethod) {
            org.babblelang.analysis.model.TensorCallPlan plan = b.results.tensorPlans.get(ctx);
            TypedExpr recv = null;
            BabbleParser.NonOrExprContext base = ctx.nonOrExpr();
            if (base instanceof BabbleParser.TypeApplyContext ta) {
                base = ta.nonOrExpr();
            }
            if (base instanceof BabbleParser.SelectorContext sel && sel.nonOrExpr() != null) {
                Type rt = b.typeOf(sel.nonOrExpr());
                if (rt instanceof Type.Tensor || rt instanceof Type.TensorBuilder) {
                    recv = b.buildExpr(sel.nonOrExpr());
                }
            }
            return new TypedExpr.TensorOp(
                    b.nextNodeId++, recv, plan, args, callType, b.span(ctx), b.origin(ctx));
        }
        if (calleeType instanceof Type.CoreCollection cc) {
            if ("array".equals(cc.kind())) {
                Type elem = cc.typeArguments().isEmpty() ? Type.ANY : cc.typeArguments().get(0);
                return new TypedExpr.ArrayNew(
                        b.nextNodeId++,
                        elem,
                        false,
                        b.buildExpr(ctx.nonOrExpr()),
                        calleeType,
                        b.origin(ctx.nonOrExpr()),
                        calleeSpan,
                        b.pass.analysis.lowering().arrayCreationTarget(ctx),
                        args,
                        callType,
                        b.span(ctx),
                        b.origin(ctx));
            }
            BabbleParser.NonOrExprContext directCallee =
                    ctx.nonOrExpr() instanceof BabbleParser.TypeApplyContext ta
                            ? ta.nonOrExpr()
                            : ctx.nonOrExpr();
            if (directCallee instanceof BabbleParser.CoreCollectionContext) {
                CoreCollectionSpec spec = CoreCollectionSpec.of(cc.kind());
                if (spec != null) {
                    return new TypedExpr.CollectionNew(
                            b.nextNodeId++,
                            spec,
                            cc.typeArguments(),
                            calleeSpan,
                            args,
                            b.results.listInitFnCalls.contains(ctx),
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
        }
        if (b.pass.analysis.calls().isDelegatingThisCall(ctx)) {
            int ctorIdx = b.results.resolvedConstructorIndices.getOrDefault(ctx, 0);
            int ownerTid = b.typeDeclStack.isEmpty() ? -1 : b.typeDeclStack.peek();
            return new TypedExpr.CallBabble(
                    b.nextNodeId++,
                    -1,
                    b.buildExpr(ctx.nonOrExpr()),
                    calleeSpan,
                    false,
                    true,
                    ctorIdx,
                    ownerTid,
                    args,
                    argBinding,
                    List.of(),
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }
        if (calleeType instanceof Type.ClassValue cv) {
            int ctorIdx = b.results.resolvedConstructorIndices.getOrDefault(ctx, 0);
            List<DependentRecordChecker.RuntimeWhereCheck> rawChecks =
                    b.results.ctorWhereChecks.get(ctx);
            List<org.babblelang.analysis.model.TensorShape.DimConstraint> whereChecks = List.of();
            if (rawChecks != null && !rawChecks.isEmpty()) {
                whereChecks = new ArrayList<>(rawChecks.size());
                for (DependentRecordChecker.RuntimeWhereCheck rc : rawChecks) {
                    whereChecks.add(
                            new org.babblelang.analysis.model.TensorShape.DimConstraint(
                                    rc.left(), rc.right()));
                }
            }
            return new TypedExpr.NewBabble(
                    b.nextNodeId++,
                    cv.descriptor(),
                    b.typeNodeIds.getOrDefault(cv.descriptor(), -1),
                    ctorIdx,
                    cv.descriptor().kind == ClassShape.Kind.VALUE_CLASS,
                    b.buildExpr(ctx.nonOrExpr()),
                    calleeSpan,
                    args,
                    argBinding,
                    cv.typeArguments(),
                    whereChecks,
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }
        if (ctx.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() != null) {
            TypedExpr recv = b.buildExpr(sel.nonOrExpr());
            String mName = ScopeAnalysis.selectorName(sel);
            Type recvNonNull = Type.withoutNull(recv.type());
            TypeDescriptor ownerNode = null;
            TypeDescriptor.Member m = null;
            boolean isStatic = false;
            if (recvNonNull instanceof Type.Instance inst) {
                ownerNode = inst.descriptor();
                m = MemberTypes.findMember(ownerNode, mName);
            } else if (recvNonNull instanceof Type.ClassValue cv) {
                ownerNode = cv.descriptor();
                isStatic = true;
                m = ownerNode.statics.get(mName);
            }
            if (m != null && m.isMethod()) {
                TypeNode.Member astMem = b.pass.memberNode(m);
                int targetCid =
                        astMem != null && astMem.function != null
                                ? b.callableIds.getOrDefault(astMem.function, -1)
                                : -1;
                return new TypedExpr.CallMethod(
                        b.nextNodeId++,
                        recv,
                        sel.safe != null,
                        mName,
                        ownerNode,
                        targetCid,
                        isStatic,
                        false,
                        calleeType,
                        b.origin(sel),
                        calleeSpan,
                        calleeLine,
                        calleeCheckedType,
                        args,
                        argBinding,
                        List.of(),
                        b.span(sel.nonOrExpr()),
                        callType,
                        b.span(ctx),
                        b.origin(ctx));
            }
        }
        TypedExpr callee = b.buildExpr(ctx.nonOrExpr());
        int targetCid = -1;
        if (calleeType instanceof Type.Function fn) {
            BabbleParser.FunctionLiteralContext lit = b.results.literalOf(fn);
            if (lit != null) {
                targetCid = b.callableIds.getOrDefault(lit, -1);
            }
        }
        if (targetCid > 0) {
            return new TypedExpr.CallBabble(
                    b.nextNodeId++,
                    targetCid,
                    callee,
                    calleeSpan,
                    targetCid == b.currentCallableId(),
                    false,
                    -1,
                    -1,
                    args,
                    argBinding,
                    List.of(),
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }
        return new TypedExpr.InvokeValue(
                b.nextNodeId++,
                callee,
                calleeSpan,
                calleeLine,
                calleeCheckedType,
                args,
                argBinding,
                checkedType,
                callType,
                b.span(ctx),
                b.origin(ctx));
    }

    private boolean isDirectJavaMethodSelector(
            BabbleParser.SelectorContext sel, Method javaMethod) {
        String selName = ScopeAnalysis.selectorName(sel);
        if (!selName.equals(javaMethod.getName())
                && !("at".equals(selName)
                        && "get".equals(javaMethod.getName())
                        && java.util.List.class.isAssignableFrom(javaMethod.getDeclaringClass()))) {
            return false;
        }
        Type recvType = Type.withoutNull(b.typeOf(sel.nonOrExpr()));
        if (recvType instanceof Type.Module) {
            return false;
        }
        if (recvType instanceof Type.Instance inst
                && MemberTypes.findMember(inst.descriptor(), selName) != null) {
            return false;
        }
        if (recvType instanceof Type.ClassValue cv
                && cv.descriptor().statics.containsKey(selName)) {
            return false;
        }
        return true;
    }

    private static boolean hasSpreadArg(List<TypedExpr.CallArg> args) {
        for (TypedExpr.CallArg arg : args) {
            if (arg.isSpread()) {
                return true;
            }
        }
        return false;
    }

    private static TypedExpr.CollectionReceiverKind classifyCollectionReceiver(Type recvType) {
        if (recvType == null) {
            return null;
        }
        Type base = Type.withoutNull(recvType);
        if (base instanceof Type.JavaInstance ji) {
            Class<?> c = ji.type();
            if (java.util.List.class.isAssignableFrom(c)) {
                return TypedExpr.CollectionReceiverKind.LIST;
            }
            if (java.util.SortedSet.class.isAssignableFrom(c)) {
                return TypedExpr.CollectionReceiverKind.SORTEDSET;
            }
            if (java.util.Set.class.isAssignableFrom(c)) {
                return TypedExpr.CollectionReceiverKind.SET;
            }
            if (java.util.SortedMap.class.isAssignableFrom(c)) {
                return TypedExpr.CollectionReceiverKind.SORTEDMAP;
            }
            if (java.util.Map.class.isAssignableFrom(c)) {
                return TypedExpr.CollectionReceiverKind.MAP;
            }
            if (java.util.Map.Entry.class.isAssignableFrom(c)) {
                return TypedExpr.CollectionReceiverKind.ENTRY;
            }
            if (java.util.Collection.class.isAssignableFrom(c)) {
                return TypedExpr.CollectionReceiverKind.COLLECTION;
            }
        }
        return null;
    }

    private static CoreCollectionSpec specForReceiverKind(TypedExpr.CollectionReceiverKind kind) {
        return switch (kind) {
            case LIST -> CoreCollectionSpec.LIST;
            case SET -> CoreCollectionSpec.SET;
            case SORTEDSET -> CoreCollectionSpec.SORTEDSET;
            case MAP -> CoreCollectionSpec.MAP;
            case SORTEDMAP -> CoreCollectionSpec.SORTEDMAP;
            case ENTRY -> CoreCollectionSpec.ENTRY;
            case COLLECTION -> null;
        };
    }

    private List<TypedExpr.CallArg> buildCallArgs(BabbleParser.CallContext ctx) {
        List<BabbleParser.CallParameterContext> rawArgs = ctx.callParameters().callParameter();
        LoweringTargets.SpreadAdapt[] adapts = b.checker.callSolver.resolvedSpreadAdapts(ctx);
        List<TypedExpr.CallArg> out = new ArrayList<>(rawArgs.size());
        for (int i = 0; i < rawArgs.size(); i++) {
            BabbleParser.CallParameterContext cp = rawArgs.get(i);
            ParserRuleContext rawExpr = cp.expression();
            ParserRuleContext unwrapped = ScopeAnalysis.unwrap(rawExpr);
            LoweringTargets.JavaSamTarget sam = b.results.samTargets.get(rawExpr);
            if (sam == null && unwrapped != rawExpr) {
                sam = b.results.samTargets.get(unwrapped);
            }
            String check = b.results.callChecks.get(rawExpr);
            if (check == null && unwrapped != rawExpr) {
                check = b.results.callChecks.get(unwrapped);
            }
            out.add(
                    new TypedExpr.CallArg(
                            ScopeAnalysis.callParamName(cp),
                            cp.spread != null,
                            b.buildExpr(rawExpr),
                            b.span(rawExpr),
                            adapts != null && i < adapts.length ? adapts[i] : null,
                            sam,
                            check,
                            b.origin(cp)));
        }
        return out;
    }

    // ---------------------------------------------------------------- pattern building

    TypedPattern buildPattern(BabbleParser.PatternContext ctx) {
        List<BabbleParser.AtomicPatternContext> atoms = ctx.atomicPattern();
        if (atoms.size() == 1) {
            return buildAtomicPattern(atoms.get(0));
        }
        List<TypedPattern> alts = new ArrayList<>(atoms.size());
        for (BabbleParser.AtomicPatternContext a : atoms) {
            alts.add(buildAtomicPattern(a));
        }
        return new TypedPattern.Or(b.nextPatternId++, alts, b.span(ctx), b.origin(ctx));
    }

    private TypedPattern buildAtomicPattern(BabbleParser.AtomicPatternContext ctx) {
        return switch (ctx) {
            case BabbleParser.BindingPatternContext bp -> {
                String name = bp.name.getText();
                BindingId binding =
                        "_".equals(name)
                                ? null
                                : b.bindings.registerBinding(
                                        bp, name, BindingId.BindingKind.PATTERN_VAR);
                TypedPattern nested = buildDestructureIfPresent(bp, bp.patternArgs(), binding);
                if (nested != null) {
                    yield nested;
                }
                Type explicitTarget = b.checker.matchTyper.patternTargetTypes().get(bp);
                Type target = explicitTarget != null ? explicitTarget : b.declTypeOf(bp);
                yield new TypedPattern.Bind(
                        b.nextPatternId++,
                        binding,
                        name,
                        target,
                        explicitTarget != null && explicitTarget != Type.ERROR,
                        b.checker.matchTyper.patternBuiltins().get(bp),
                        null,
                        b.span(bp),
                        b.origin(bp));
            }
            case BabbleParser.TypeOrDestructurePatternContext tp -> {
                TypedPattern destruct = buildDestructureIfPresent(tp, tp.patternArgs(), null);
                if (destruct != null) {
                    yield destruct;
                }
                Type target = b.checker.matchTyper.patternTargetTypes().get(tp);
                yield new TypedPattern.TypeTest(
                        b.nextPatternId++,
                        target,
                        b.checker.matchTyper.patternBuiltins().get(tp),
                        null,
                        b.span(tp),
                        b.origin(tp));
            }
            case BabbleParser.RelationalPatternContext rp ->
                    new TypedPattern.Relational(
                            b.nextPatternId++,
                            rp.op.getText(),
                            b.buildExpr(rp.rhs),
                            null,
                            b.checker.matchTyper.relationalKinds().get(rp),
                            b.span(rp),
                            b.origin(rp));
            case BabbleParser.MembershipPatternContext mp ->
                    new TypedPattern.InCollection(
                            b.nextPatternId++,
                            b.buildExpr(mp.container),
                            b.checker.matchTyper.membershipTargets().get(mp),
                            b.span(mp),
                            b.origin(mp));
            case BabbleParser.ValuePatternContext vp -> {
                if (BlockScopes.isWildcardExpr(vp.expr)) {
                    yield new TypedPattern.Bind(
                            b.nextPatternId++,
                            null,
                            "_",
                            Type.ANY,
                            false,
                            null,
                            null,
                            b.span(vp),
                            b.origin(vp));
                }
                LoweringMetadata.RangePatternSource rps =
                        b.checker.matchTyper.rangePatterns().get(vp);
                if (rps != null) {
                    yield new TypedPattern.Range(
                            b.nextPatternId++,
                            b.buildExpr(rps.lo()),
                            b.buildExpr(rps.hi()),
                            rps.step() != null ? b.buildExpr(rps.step()) : null,
                            rps.inclusive(),
                            rps.elemKind(),
                            rps.stringElement(),
                            rps.enumTypeId(),
                            b.span(vp),
                            b.origin(vp));
                }
                yield new TypedPattern.Value(
                        b.nextPatternId++,
                        b.buildExpr(vp.expr),
                        b.checker.matchTyper.patternConsts().get(vp),
                        b.span(vp),
                        b.origin(vp));
            }
            default ->
                    new TypedPattern.Bind(
                            b.nextPatternId++,
                            null,
                            "_",
                            Type.ANY,
                            false,
                            null,
                            null,
                            b.span(ctx),
                            b.origin(ctx));
        };
    }

    private TypedPattern buildDestructureIfPresent(
            ParserRuleContext owner,
            BabbleParser.PatternArgsContext argsCtx,
            BindingId wholeBinding) {
        if (argsCtx == null) {
            return null;
        }
        String builtin = b.checker.matchTyper.patternBuiltins().get(owner);
        MatchTyper.RecordDestructureInfo rec = b.checker.matchTyper.recordDestructures().get(owner);
        if (rec != null) {
            List<BabbleParser.PatternArgContext> argList = argsCtx.patternArg();
            List<TypedPattern.FieldSubPattern> fields = new ArrayList<>(argList.size());
            for (int i = 0; i < argList.size(); i++) {
                String fname = i < rec.fieldNames().size() ? rec.fieldNames().get(i) : "";
                int fidx =
                        rec.babbleMemberIndices() != null && i < rec.babbleMemberIndices().length
                                ? rec.babbleMemberIndices()[i]
                                : i;
                Type ftype = i < rec.fieldTypes().size() ? rec.fieldTypes().get(i) : Type.ANY;
                fields.add(
                        new TypedPattern.FieldSubPattern(
                                fname, fidx, ftype, buildPattern(argList.get(i).pattern())));
            }
            return new TypedPattern.RecordDestructure(
                    b.nextPatternId++,
                    rec.babbleNode(),
                    rec.isJavaRecord(),
                    rec.javaRecordClass(),
                    rec.javaAccessors(),
                    rec.targetType(),
                    builtin,
                    wholeBinding,
                    fields,
                    b.span(owner),
                    b.origin(owner));
        }
        MatchTyper.SequenceDestructureInfo seq =
                b.checker.matchTyper.sequenceDestructures().get(owner);
        if (seq != null) {
            List<TypedPattern> prefix = new ArrayList<>(argsCtx.patternArg().size());
            for (BabbleParser.PatternArgContext arg : argsCtx.patternArg()) {
                prefix.add(buildPattern(arg.pattern()));
            }
            BindingId restBinding =
                    argsCtx.restPattern() != null && argsCtx.restPattern().name != null
                            ? b.bindings.registerBinding(
                                    argsCtx.restPattern(),
                                    argsCtx.restPattern().name.getText(),
                                    BindingId.BindingKind.PATTERN_VAR)
                            : null;
            return new TypedPattern.SeqDestructure(
                    b.nextPatternId++,
                    seq.isArray(),
                    seq.isTuple(),
                    seq.arrayClass(),
                    seq.targetType(),
                    builtin,
                    seq.elemType(),
                    seq.elemTypes(),
                    wholeBinding,
                    prefix,
                    seq.hasRest(),
                    restBinding,
                    b.span(owner),
                    b.origin(owner));
        }
        return null;
    }
}
