package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;

/**
 * Call-dispatch and match-pattern emitter for {@link TypingPass} / {@link TypedTreeEmitter} ({@code
 * BIP053-I1}, {@code BIP015-I4}).
 */
final class TypedCallAndPatternEmitter {
    private final TypedTreeEmitter b;

    TypedCallAndPatternEmitter(TypedTreeEmitter b) {
        this.b = b;
    }

    TypedExpr buildCall(AstExpr.Call ctx) {
        List<TypedExpr.CallArg> args = buildCallArgs(ctx);
        LoweringTargets.ArgumentBinding argBinding = b.pass.analysis.calls().argumentBinding(ctx);
        String checkedType = b.results.callChecks.get(ctx);
        Type callType = b.typeOf(ctx);
        AstExpr calleeExpr = ctx.callee();
        SourceSpan calleeSpan = b.span(calleeExpr);
        int calleeLine = calleeExpr.line();
        String calleeCheckedType = b.results.callChecks.get(calleeExpr);

        Type calleeType = b.typeOf(calleeExpr);
        if (calleeExpr instanceof AstExpr.Select sel && sel.target() instanceof AstExpr.Super sup) {
            BindingId selBinding =
                    b.resolution != null && b.resolution.variable(sel) != null
                            ? b.bindings.resolveResolutionVar(b.resolution.variable(sel), sel)
                            : null;
            return new TypedExpr.CallSuper(
                    b.nextNodeId++,
                    (TypedExpr.SuperRef) b.buildExpr(sup),
                    sel.member(),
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
            TypedExpr recv;
            boolean hasRecvSel = false;
            boolean safe = false;
            SourceSpan recvSpan;
            if (javaMethod != null
                    && calleeExpr instanceof AstExpr.Select sel
                    && isDirectJavaMethodSelector(sel, javaMethod)) {
                recv = b.buildExpr(sel.target());
                hasRecvSel = true;
                safe = sel.safe();
                recvSpan = b.span(sel.target());
            } else {
                recv = b.buildExpr(calleeExpr);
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
                            b.origin(calleeExpr),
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
                    b.origin(calleeExpr),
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

        if (calleeExpr instanceof AstExpr.Select sel && !hasSpreadArg(args)) {
            Type recvRaw = b.typeOf(sel.target());
            Type rangeElem = Type.rangeElement(Type.withoutNull(recvRaw));
            if (rangeElem != null) {
                String mName = sel.member();
                Method rangeMethod =
                        DispatchTargetDeriver.resolveRangeJavaMethod(rangeElem, mName, args.size());
                if (rangeMethod != null) {
                    TypedExpr recv = b.buildExpr(sel.target());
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
                            sel.safe(),
                            ref,
                            false,
                            calleeType,
                            b.origin(calleeExpr),
                            calleeSpan,
                            calleeLine,
                            calleeCheckedType,
                            args,
                            checkedType,
                            b.span(sel.target()),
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
                    b.buildExpr(calleeExpr),
                    calleeType,
                    b.origin(calleeExpr),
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
        if (calleeExpr instanceof AstExpr.Select sel) {
            String memberName = sel.member();
            Type recvType = b.typeOf(sel.target());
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
                            b.buildExpr(sel.target()),
                            args,
                            sel.safe(),
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
        }
        if (calleeType instanceof Type.TensorMethod) {
            TensorCallPlan plan = b.results.tensorPlans.get(ctx);
            TypedExpr recv = null;
            AstExpr base = calleeExpr instanceof AstExpr.TypeApply ta ? ta.target() : calleeExpr;
            if (base instanceof AstExpr.Select sel) {
                Type rt = b.typeOf(sel.target());
                if (rt instanceof Type.Tensor || rt instanceof Type.TensorBuilder) {
                    recv = b.buildExpr(sel.target());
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
                        b.buildExpr(calleeExpr),
                        calleeType,
                        b.origin(calleeExpr),
                        calleeSpan,
                        b.pass.analysis.lowering().arrayCreationTarget(ctx),
                        args,
                        callType,
                        b.span(ctx),
                        b.origin(ctx));
            }
            AstExpr directCallee =
                    calleeExpr instanceof AstExpr.TypeApply ta ? ta.target() : calleeExpr;
            if (directCallee instanceof AstExpr.CoreCollection) {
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
                    b.buildExpr(calleeExpr),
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
            List<TensorShape.DimConstraint> whereChecks = List.of();
            if (rawChecks != null && !rawChecks.isEmpty()) {
                whereChecks = new ArrayList<>(rawChecks.size());
                for (DependentRecordChecker.RuntimeWhereCheck rc : rawChecks) {
                    whereChecks.add(new TensorShape.DimConstraint(rc.left(), rc.right()));
                }
            }
            return new TypedExpr.NewBabble(
                    b.nextNodeId++,
                    cv.descriptor(),
                    b.typeNodeIds.getOrDefault(cv.descriptor(), -1),
                    ctorIdx,
                    cv.descriptor().kind == ClassShape.Kind.VALUE_CLASS,
                    b.buildExpr(calleeExpr),
                    calleeSpan,
                    args,
                    argBinding,
                    cv.typeArguments(),
                    whereChecks,
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }
        if (calleeExpr instanceof AstExpr.Select sel) {
            TypedExpr recv = b.buildExpr(sel.target());
            String mName = sel.member();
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
                        sel.safe(),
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
                        b.span(sel.target()),
                        callType,
                        b.span(ctx),
                        b.origin(ctx));
            }
        }
        TypedExpr callee = b.buildExpr(calleeExpr);
        int targetCid = -1;
        if (calleeType instanceof Type.Function fn) {
            AstExpr.Fn lit = b.results.literalOf(fn);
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

    private boolean isDirectJavaMethodSelector(AstExpr.Select sel, Method javaMethod) {
        String selName = sel.member();
        if (!selName.equals(javaMethod.getName())
                && !("at".equals(selName)
                        && "get".equals(javaMethod.getName())
                        && java.util.List.class.isAssignableFrom(javaMethod.getDeclaringClass()))) {
            return false;
        }
        Type recvType = Type.withoutNull(b.typeOf(sel.target()));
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

    private List<TypedExpr.CallArg> buildCallArgs(AstExpr.Call ctx) {
        List<AstExpr.CallArg> rawArgs = ctx.args();
        LoweringTargets.SpreadAdapt[] adapts = b.checker.callSolver.resolvedSpreadAdapts(ctx);
        List<TypedExpr.CallArg> out = new ArrayList<>(rawArgs.size());
        for (int i = 0; i < rawArgs.size(); i++) {
            AstExpr.CallArg cp = rawArgs.get(i);
            AstExpr argExpr = cp.value();
            LoweringTargets.JavaSamTarget sam = b.results.samTargets.get(argExpr);
            String check = b.results.callChecks.get(argExpr);
            out.add(
                    new TypedExpr.CallArg(
                            cp.label(),
                            cp.spread(),
                            b.buildExpr(argExpr),
                            b.span(argExpr),
                            adapts != null && i < adapts.length ? adapts[i] : null,
                            sam,
                            check,
                            b.origin(cp)));
        }
        return out;
    }

    // ---------------------------------------------------------------- pattern building

    TypedPattern buildPattern(AstPattern ctx) {
        return switch (ctx) {
            case AstPattern.Or orPat -> {
                List<AstPattern> atoms = orPat.alternatives();
                if (atoms.size() == 1) {
                    yield buildPattern(atoms.getFirst());
                }
                List<TypedPattern> alts = new ArrayList<>(atoms.size());
                for (AstPattern a : atoms) {
                    alts.add(buildPattern(a));
                }
                yield new TypedPattern.Or(b.nextPatternId++, alts, b.span(orPat), b.origin(orPat));
            }
            case AstPattern.Binding bp -> {
                String name = bp.name();
                BindingId binding =
                        "_".equals(name)
                                ? null
                                : b.bindings.registerBinding(
                                        bp, name, BindingId.BindingKind.PATTERN_VAR);
                TypedPattern nested = buildDestructureIfPresent(bp, bp.args(), binding);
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
            case AstPattern.TypeOrDestructure tp -> {
                TypedPattern destruct = buildDestructureIfPresent(tp, tp.args(), null);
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
            case AstPattern.Relational rp ->
                    new TypedPattern.Relational(
                            b.nextPatternId++,
                            rp.op().symbol(),
                            b.buildExpr(rp.rhs()),
                            null,
                            b.checker.matchTyper.relationalKinds().get(rp),
                            b.span(rp),
                            b.origin(rp));
            case AstPattern.Membership mp ->
                    new TypedPattern.InCollection(
                            b.nextPatternId++,
                            b.buildExpr(mp.container()),
                            b.checker.matchTyper.membershipTargets().get(mp),
                            b.span(mp),
                            b.origin(mp));
            case AstPattern.Value vp -> {
                if (vp.expr() instanceof AstExpr.Ident id && "_".equals(id.name())) {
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
                        b.buildExpr(vp.expr()),
                        b.checker.matchTyper.patternConsts().get(vp),
                        b.span(vp),
                        b.origin(vp));
            }
        };
    }

    private TypedPattern buildDestructureIfPresent(
            AstNode owner, AstPattern.PatternArgs argsCtx, BindingId wholeBinding) {
        if (argsCtx == null) {
            return null;
        }
        String builtin = b.checker.matchTyper.patternBuiltins().get(owner);
        MatchTyper.RecordDestructureInfo rec = b.checker.matchTyper.recordDestructures().get(owner);
        if (rec != null) {
            List<AstPattern.PatternArg> argList = argsCtx.args();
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
            List<TypedPattern> prefix = new ArrayList<>(argsCtx.args().size());
            for (AstPattern.PatternArg arg : argsCtx.args()) {
                prefix.add(buildPattern(arg.pattern()));
            }
            BindingId restBinding =
                    argsCtx.rest() != null && argsCtx.rest().bindingName() != null
                            ? b.bindings.registerBinding(
                                    argsCtx.rest(),
                                    argsCtx.rest().bindingName(),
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
