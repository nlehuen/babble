package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.OpenCollectionSpec;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.ArgumentBinder;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.ResolvedTarget;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.types.JavaCallTargetResolver;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;

/**
 * Call-dispatch and match-pattern emitter for {@link TypingPass} / {@link TypedTreeEmitter} ({@code
 * BIP053-I1}, {@code BIP015-I4}, {@code BIP098-D6}).
 */
final class TypedCallAndPatternEmitter {
    private final TypedTreeEmitter b;

    TypedCallAndPatternEmitter(TypedTreeEmitter b) {
        this.b = b;
    }

    TypedExpr buildCall(AstExpr.Call ctx) {
        CallSolver.CallSiteResolution site = b.checker.callSolver.resolution(ctx);
        LoweringTargets.SpreadAdapt[] spreadAdapts = site.spreadAdapts();
        PrimitiveKind restKind = site.restKind();
        List<TypedExpr.CallArg> args = buildCallArgs(ctx, spreadAdapts);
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
            int callNid = b.nextNodeId++;
            TypedExpr.SuperRef supRef = (TypedExpr.SuperRef) b.buildExpr(sup);
            LoweringTargets.ArgumentBinding supBinding = null;
            ResolvedTarget.Call supTarget = null;
            if (calleeType instanceof Type.Overloaded) {
                supTarget = overloadTarget(ctx, restKind);
            } else {
                supBinding =
                        deriveBinding(calleeType, args, restKind, spreadAdapts, false, null, -1);
                if (supBinding != null && supBinding.isPackRest()) {
                    supBinding = null;
                }
                if (calleeType instanceof FunctionType fn && hasNoValueTypeParameters(fn)) {
                    supTarget = new ResolvedTarget.Call.Babble(fn, supBinding);
                }
            }
            return new TypedExpr.CallSuper(
                    callNid,
                    supRef,
                    sel.member(),
                    selBinding,
                    calleeSpan,
                    calleeType,
                    b.origin(sel),
                    args,
                    supBinding,
                    spreadAdapts,
                    supTarget,
                    checkedType,
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }

        Method javaMethod = site.method();
        Constructor<?> javaCtor = site.constructor();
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
            boolean isVarArgs = site.varArgs();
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
                    LoweringTargets.SpreadAdapt[] colSpreads = spreadAdapts;
                    ResolvedTarget.Call colTarget = null;
                    if (!safe
                            && colKind == TypedExpr.CollectionReceiverKind.LIST
                            && "toArray".equals(javaMethod.getName())
                            && args.isEmpty()
                            && callType instanceof Type.Array resArr) {
                        colSpreads = null;
                        colTarget = new ResolvedTarget.Call.ListToArray(resArr);
                    } else if (!safe) {
                        LoweringTargets.JavaCallTarget jct =
                                resolveJavaMethodTarget(javaMethod, isVarArgs, recv, args);
                        if (jct != null) {
                            colTarget = new ResolvedTarget.Call.JavaMethod(jct);
                        }
                    }
                    return new TypedExpr.CallCollection(
                            b.nextNodeId++,
                            recv,
                            safe,
                            colKind,
                            specForReceiverKind(colKind),
                            javaMethod.getName(),
                            ref,
                            isVarArgs,
                            calleeType,
                            b.origin(calleeExpr),
                            calleeSpan,
                            calleeLine,
                            calleeCheckedType,
                            args,
                            colSpreads,
                            colTarget,
                            checkedType,
                            recvSpan,
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
            LoweringTargets.SpreadAdapt[] cjSpreads = spreadAdapts;
            ResolvedTarget.Call cjTarget = null;
            boolean shortCircuited = false;
            if (!safe && hasRecvSel && recv != null) {
                if ("toArray".equals(ref.name())
                        && args.isEmpty()
                        && callType instanceof Type.Array resArr
                        && classifyCollectionReceiver(TypedExpr.rawType(recv))
                                == TypedExpr.CollectionReceiverKind.LIST) {
                    cjSpreads = null;
                    cjTarget = new ResolvedTarget.Call.ListToArray(resArr);
                    shortCircuited = true;
                } else {
                    ResolvedTarget.Call coreOp =
                            resolveCoreArrayOrSliceTarget(recv, ref.name(), args);
                    if (coreOp != null) {
                        cjSpreads = null;
                        cjTarget = coreOp;
                        shortCircuited = true;
                    }
                }
            }
            if (!shortCircuited) {
                if (ref.method() != null && !safe && hasRecvSel) {
                    if (Type.rangeElement(TypedExpr.rawType(recv)) != null) {
                        cjTarget =
                                new ResolvedTarget.Call.JavaMethod(
                                        new LoweringTargets.JavaCallTarget(
                                                ref.method(), false, false));
                    } else {
                        LoweringTargets.JavaCallTarget jct =
                                resolveJavaMethodTarget(ref.method(), isVarArgs, recv, args);
                        if (jct != null) {
                            cjTarget = new ResolvedTarget.Call.JavaMethod(jct);
                        }
                    }
                } else if (ref.constructor() != null && !safe) {
                    LoweringTargets.JavaConstructorTarget jctor =
                            JavaCallTargetResolver.resolveConstructor(
                                    ref.constructor(), isVarArgs, rawArgTypesForJava(args));
                    if (jctor != null) {
                        cjTarget = new ResolvedTarget.Call.JavaConstructor(jctor);
                    }
                }
            }
            return new TypedExpr.CallJava(
                    b.nextNodeId++,
                    recv,
                    hasRecvSel,
                    safe,
                    ref,
                    isVarArgs,
                    calleeType,
                    b.origin(calleeExpr),
                    calleeSpan,
                    calleeLine,
                    calleeCheckedType,
                    args,
                    cjSpreads,
                    cjTarget,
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
                        JavaCallTargetResolver.resolveRangeJavaMethod(
                                rangeElem, mName, args.size());
                if (rangeMethod != null) {
                    TypedExpr recv = b.buildExpr(sel.target());
                    TypedExpr.JavaMemberRef ref =
                            new TypedExpr.JavaMemberRef(
                                    rangeMethod.getDeclaringClass(),
                                    mName,
                                    rangeMethod,
                                    null,
                                    false);
                    ResolvedTarget.Call rangeTarget =
                            !sel.safe() && Type.rangeElement(TypedExpr.rawType(recv)) != null
                                    ? new ResolvedTarget.Call.JavaMethod(
                                            new LoweringTargets.JavaCallTarget(
                                                    rangeMethod, false, false))
                                    : null;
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
                            spreadAdapts,
                            rangeTarget,
                            checkedType,
                            b.span(sel.target()),
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
            if ("removeAt".equals(sel.member())
                    && args.size() == 1
                    && (args.get(0).namedParam() == null
                            || "index".equals(args.get(0).namedParam()))) {
                Type recvBase = Type.withoutNull(recvRaw);
                if (recvBase instanceof JavaInstanceType ji
                        && java.util.List.class.isAssignableFrom(ji.type())
                        && !org.babblelang.analysis.types.JavaTypeBridge.hasJavaMethod(
                                ji.type(), "removeAt")) {
                    TypedExpr recv = b.buildExpr(sel.target());
                    Method listRem = resolveListRemoveIndexMethod();
                    TypedExpr.JavaMemberRef ref =
                            new TypedExpr.JavaMemberRef(
                                    java.util.List.class, "remove", listRem, null, false);
                    TypedExpr.CallArg a0 = args.get(0);
                    List<TypedExpr.CallArg> posArgs =
                            a0.namedParam() == null
                                    ? args
                                    : List.of(
                                            new TypedExpr.CallArg(
                                                    null,
                                                    a0.isSpread(),
                                                    a0.expr(),
                                                    a0.argSpan(),
                                                    a0.spreadAdapt(),
                                                    a0.samTarget(),
                                                    a0.checkedType(),
                                                    a0.astOrigin()));
                    ResolvedTarget.Call colTarget =
                            !sel.safe()
                                    ? new ResolvedTarget.Call.JavaMethod(
                                            new LoweringTargets.JavaCallTarget(
                                                    listRem, false, false))
                                    : null;
                    return new TypedExpr.CallCollection(
                            b.nextNodeId++,
                            recv,
                            sel.safe(),
                            TypedExpr.CollectionReceiverKind.LIST,
                            CoreCollectionSpec.LIST,
                            "removeAt",
                            ref,
                            false,
                            calleeType,
                            b.origin(calleeExpr),
                            calleeSpan,
                            calleeLine,
                            calleeCheckedType,
                            posArgs,
                            spreadAdapts,
                            colTarget,
                            checkedType,
                            b.span(sel.target()),
                            callType,
                            b.span(ctx),
                            b.origin(ctx));
                }
            }
        }

        if (b.results.seqPlans.containsKey(ctx)
                || calleeType instanceof Type.CoreArray
                || (calleeType instanceof Type.SeqMethod
                        && !(calleeExpr instanceof AstExpr.Block))) {
            org.babblelang.analysis.model.SeqCallPlan plan = b.results.seqPlans.get(ctx);
            TypedExpr recv = null;
            AstExpr base = calleeExpr instanceof AstExpr.TypeApply ta ? ta.target() : calleeExpr;
            if (base instanceof AstExpr.Select sel) {
                Type rt = Type.withoutNull(b.typeOf(sel.target()));
                if (rt instanceof Type.Array || rt instanceof Type.Slice) {
                    recv = b.buildExpr(sel.target());
                }
            }
            return new TypedExpr.SeqOp(
                    b.nextNodeId++, recv, plan, args, callType, b.span(ctx), b.origin(ctx));
        }
        if (calleeType instanceof Type.ArrayOfFactory aof) {
            int callNid = b.nextNodeId++;
            TypedExpr builtCallee = b.buildExpr(calleeExpr);
            return new TypedExpr.ArrayNew(
                    callNid,
                    aof.element(),
                    true,
                    builtCallee,
                    calleeType,
                    b.origin(calleeExpr),
                    calleeSpan,
                    ArgumentBinder.resolveArrayCreationKind(true, args),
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
                org.babblelang.analysis.model.CoreOpSpec spec =
                        org.babblelang.analysis.model.CoreMemberRegistry.lookup(cf, memberName);
                if (spec != null
                        && spec.loweringSpec()
                                instanceof
                                org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec.FlagSetOp
                                        fsOp
                        && !fsOp.isProperty()) {
                    return new TypedExpr.FlagSetOp(
                            b.nextNodeId++,
                            fsOp.kind(),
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
                org.babblelang.analysis.model.CoreOpSpec spec =
                        org.babblelang.analysis.model.CoreMemberRegistry.lookup(fs, memberName);
                if (spec != null
                        && spec.loweringSpec()
                                instanceof
                                org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec.FlagSetOp
                                        fsOp
                        && !fsOp.isProperty()) {
                    return new TypedExpr.FlagSetOp(
                            b.nextNodeId++,
                            fsOp.kind(),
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
        if (calleeType instanceof Type.CoreCollection cc && !"tensor".equals(cc.kind())) {
            if ("array".equals(cc.kind())) {
                Type elem = cc.typeArguments().isEmpty() ? Type.ANY : cc.typeArguments().get(0);
                int callNid = b.nextNodeId++;
                TypedExpr builtCallee = b.buildExpr(calleeExpr);
                return new TypedExpr.ArrayNew(
                        callNid,
                        elem,
                        false,
                        builtCallee,
                        calleeType,
                        b.origin(calleeExpr),
                        calleeSpan,
                        ArgumentBinder.resolveArrayCreationKind(false, args),
                        args,
                        callType,
                        b.span(ctx),
                        b.origin(ctx));
            }
            AstExpr directCallee = CallableTyper.unwrapSingleExprBlocks(calleeExpr);
            while (directCallee instanceof AstExpr.TypeApply ta) {
                directCallee = CallableTyper.unwrapSingleExprBlocks(ta.target());
            }
            CoreCollectionSpec spec = CoreCollectionSpec.of(cc.kind());
            boolean initFn = b.results.listInitFnCalls.contains(ctx);
            if (directCallee instanceof AstExpr.Ident id
                    && b.pass.analysis.lowering().builtinIdent(id)
                            == LoweringMetadata.BuiltinIdentKind.COLLECTION) {
                return new TypedExpr.CollectionNew(
                        b.nextNodeId++,
                        spec,
                        cc.typeArguments(),
                        calleeSpan,
                        args,
                        initFn,
                        callType,
                        b.span(ctx),
                        b.origin(ctx));
            }
            TypedExpr factory = b.buildExpr(calleeExpr);
            return new TypedExpr.InvokeValue(
                    b.nextNodeId++,
                    factory,
                    calleeSpan,
                    calleeLine,
                    calleeCheckedType,
                    args,
                    null,
                    spreadAdapts,
                    new ResolvedTarget.Call.CollectionFactory(spec, initFn),
                    checkedType,
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }
        if (b.pass.analysis.calls().isDelegatingThisCall(ctx)) {
            int ctorIdx = b.results.resolvedConstructorIndices.getOrDefault(ctx, 0);
            int ownerTid = b.typeDeclStack.isEmpty() ? -1 : b.typeDeclStack.peek();
            int callNid = b.nextNodeId++;
            TypedExpr builtCallee = b.buildExpr(calleeExpr);
            ResolvedTarget.Call.ModuleImport modImp = moduleImportTarget(ctx);
            LoweringTargets.ArgumentBinding delBinding = null;
            ResolvedTarget.Call delTarget = null;
            if (modImp != null) {
                delTarget = modImp;
            } else {
                Type rawCallee = TypedExpr.rawType(builtCallee);
                if (rawCallee instanceof Type.Overloaded) {
                    delTarget = overloadTarget(ctx, restKind);
                } else {
                    delBinding =
                            deriveBinding(
                                    rawCallee,
                                    args,
                                    restKind,
                                    spreadAdapts,
                                    true,
                                    b.typeDescById.get(ownerTid),
                                    ctorIdx);
                    if (delBinding != null && delBinding.isPackRest()) {
                        delBinding = null;
                    }
                    if (rawCallee instanceof FunctionType fn && hasNoValueTypeParameters(fn)) {
                        delTarget = new ResolvedTarget.Call.Babble(fn, delBinding);
                    }
                }
            }
            return new TypedExpr.CallBabble(
                    callNid,
                    -1,
                    builtCallee,
                    calleeSpan,
                    false,
                    true,
                    ctorIdx,
                    ownerTid,
                    args,
                    delBinding,
                    spreadAdapts,
                    delTarget,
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
            int callNid = b.nextNodeId++;
            TypedExpr classExpr = b.buildExpr(calleeExpr);
            LoweringTargets.ArgumentBinding nbBinding =
                    deriveBinding(
                            TypedExpr.rawType(classExpr),
                            args,
                            restKind,
                            spreadAdapts,
                            false,
                            null,
                            ctorIdx);
            return new TypedExpr.NewBabble(
                    callNid,
                    cv.descriptor(),
                    b.typeNodeIds.getOrDefault(cv.descriptor(), -1),
                    ctorIdx,
                    cv.descriptor().kind == ClassShape.Kind.VALUE_CLASS,
                    classExpr,
                    calleeSpan,
                    args,
                    nbBinding,
                    spreadAdapts,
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
            if (recvNonNull instanceof InstanceType inst) {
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
                boolean markPublicStaticDef = false;
                if (!sel.safe() && TypedExpr.rawType(recv) instanceof Type.ClassValue rcv) {
                    TypeDescriptor.Member rsm = rcv.descriptor().statics.get(mName);
                    markPublicStaticDef = rsm != null && !rsm.isPrivate() && !rsm.isMutable();
                }
                Type effCallee =
                        sel.safe() && calleeType != null
                                ? Type.withoutNull(calleeType)
                                : calleeType;
                if (!isStatic
                        && "add".equals(mName)
                        && !m.isOverload
                        && effCallee instanceof Type.Overloaded
                        && ownerNode.openCollectionSpec == null
                        && ownerNode.allOpenCollectionSpecs().contains(OpenCollectionSpec.LIST)) {
                    TypeChecker.ResolvedOverloadCall ov = b.results.resolvedOverloadCalls.get(ctx);
                    if (ov != null && !ov.isSplit()) {
                        if (ov.altIndex() == 0 && !sel.safe()) {
                            b.results.overloadSelections.remove(ctx);
                            Method listAdd = resolveListAddOneArgMethod();
                            TypedExpr.JavaMemberRef addRef =
                                    new TypedExpr.JavaMemberRef(
                                            java.util.List.class, "add", listAdd, null, false);
                            ResolvedTarget.Call addTarget =
                                    new ResolvedTarget.Call.JavaMethod(
                                            new LoweringTargets.JavaCallTarget(
                                                    listAdd, false, false));
                            return new TypedExpr.CallCollection(
                                    b.nextNodeId++,
                                    recv,
                                    false,
                                    TypedExpr.CollectionReceiverKind.LIST,
                                    CoreCollectionSpec.LIST,
                                    "add",
                                    addRef,
                                    false,
                                    ov.altType(),
                                    b.origin(calleeExpr),
                                    calleeSpan,
                                    calleeLine,
                                    calleeCheckedType,
                                    args,
                                    spreadAdapts,
                                    addTarget,
                                    checkedType,
                                    b.span(sel.target()),
                                    callType,
                                    b.span(ctx),
                                    b.origin(ctx));
                        }
                        if (ov.altIndex() == 1 && ov.altType() != null) {
                            b.results.overloadSelections.remove(ctx);
                            effCallee = ov.altType();
                        }
                    }
                }
                LoweringTargets.ArgumentBinding cmBinding = null;
                ResolvedTarget.Call cmTarget = null;
                if (effCallee instanceof Type.Overloaded) {
                    cmTarget = overloadTarget(ctx, restKind);
                } else {
                    cmBinding =
                            deriveBinding(effCallee, args, restKind, spreadAdapts, false, null, -1);
                    if (cmBinding != null && cmBinding.isPackRest()) {
                        cmBinding = null;
                    }
                    if (!sel.safe()
                            && effCallee instanceof FunctionType fn
                            && hasNoValueTypeParameters(fn)) {
                        cmTarget = new ResolvedTarget.Call.Babble(fn, cmBinding);
                    }
                }
                return new TypedExpr.CallMethod(
                        b.nextNodeId++,
                        recv,
                        sel.safe(),
                        mName,
                        ownerNode,
                        targetCid,
                        isStatic,
                        false,
                        markPublicStaticDef,
                        calleeType,
                        b.origin(sel),
                        calleeSpan,
                        calleeLine,
                        calleeCheckedType,
                        args,
                        cmBinding,
                        spreadAdapts,
                        cmTarget,
                        List.of(),
                        b.span(sel.target()),
                        callType,
                        b.span(ctx),
                        b.origin(ctx));
            }
        }
        TypedExpr callee = b.buildExpr(calleeExpr);
        int targetCid = -1;
        AstExpr.Fn lit = null;
        if (calleeType instanceof FunctionType fn) {
            lit = b.results.literalOf(fn);
            if (lit != null) {
                targetCid = b.callableIds.getOrDefault(lit, -1);
            }
        }
        ResolvedTarget.Call.ModuleImport modImp = moduleImportTarget(ctx);
        if (targetCid > 0) {
            LoweringTargets.ArgumentBinding cbBinding = null;
            ResolvedTarget.Call cbTarget = null;
            if (modImp != null) {
                cbTarget = modImp;
            } else {
                Type rawCallee = TypedExpr.rawType(callee);
                if (rawCallee instanceof Type.Overloaded) {
                    cbTarget = overloadTarget(ctx, restKind);
                } else {
                    cbBinding =
                            deriveBinding(rawCallee, args, restKind, spreadAdapts, false, null, -1);
                    boolean hasPackRest =
                            lit != null
                                    && b.typeOf(lit) instanceof FunctionType litSig
                                    && litSig.packRestIndex() >= 0;
                    if (cbBinding != null && cbBinding.isPackRest() && !hasPackRest) {
                        cbBinding = null;
                    }
                    if (rawCallee instanceof FunctionType fn && hasNoValueTypeParameters(fn)) {
                        cbTarget = new ResolvedTarget.Call.Babble(fn, cbBinding);
                    }
                }
            }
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
                    cbBinding,
                    spreadAdapts,
                    cbTarget,
                    List.of(),
                    callType,
                    b.span(ctx),
                    b.origin(ctx));
        }

        TypedExpr unwrappedCallee = TypedExpr.unwrapWiden(callee);
        boolean safe = false;
        TypedExpr selRecv = null;
        String selName = null;
        if (unwrappedCallee instanceof TypedExpr.FieldRead fr) {
            safe = fr.safeNull();
            selRecv = fr.receiver();
            selName = fr.fieldName();
        } else if (unwrappedCallee instanceof TypedExpr.BoundMethod bm) {
            safe = bm.safeNull();
            selRecv = bm.receiver();
            selName = bm.methodName();
        } else if (unwrappedCallee instanceof TypedExpr.JavaFieldRead jfr) {
            safe = jfr.safeNull();
            selRecv = jfr.receiver();
            selName = jfr.fieldName();
        }

        LoweringTargets.SpreadAdapt[] ivSpreads = spreadAdapts;
        LoweringTargets.ArgumentBinding ivBinding = null;
        ResolvedTarget.Call ivTarget = null;
        if (!safe
                && args.size() == 1
                && args.get(0).namedParam() == null
                && checkedType == null
                && unwrappedCallee instanceof TypedExpr.VarRef vr
                && vr.binding() == null
                && vr.refKind() == TypedExpr.VarRefKind.IMPLICIT
                && ("move".equals(vr.name()) || "freeze".equals(vr.name()))) {
            ivSpreads = null;
            ivTarget =
                    new ResolvedTarget.Call.BuiltinOwnership(
                            "move".equals(vr.name())
                                            && args.get(0).expr() instanceof TypedExpr.FieldRead fr
                                            && fr.receiver() instanceof TypedExpr.ThisRef
                                            && UniqueFields.isTakeable(
                                                    fr.ownerType() != null
                                                            ? fr.ownerType()
                                                                    .findMember(fr.fieldName())
                                                            : null)
                                    ? ResolvedTarget.Call.BuiltinOwnership.TAKE
                                    : vr.name());
        } else {
            ResolvedTarget.Call coreOp =
                    !safe && selRecv != null
                            ? resolveCoreArrayOrSliceTarget(selRecv, selName, args)
                            : null;
            if (coreOp != null) {
                ivSpreads = null;
                ivTarget = coreOp;
            } else if (modImp != null) {
                ivTarget = modImp;
            } else {
                Type rawCallee = TypedExpr.rawType(callee);
                Type effCallee =
                        safe && rawCallee != null ? Type.withoutNull(rawCallee) : rawCallee;
                if (effCallee instanceof Type.Overloaded) {
                    ivTarget = overloadTarget(ctx, restKind);
                } else {
                    ivBinding =
                            deriveBinding(effCallee, args, restKind, spreadAdapts, false, null, -1);
                    if (ivBinding != null && ivBinding.isPackRest()) {
                        ivBinding = null;
                    }
                    if (!safe
                            && effCallee instanceof FunctionType fn
                            && hasNoValueTypeParameters(fn)) {
                        ivTarget = new ResolvedTarget.Call.Babble(fn, ivBinding);
                    }
                }
            }
        }
        return new TypedExpr.InvokeValue(
                b.nextNodeId++,
                callee,
                calleeSpan,
                calleeLine,
                calleeCheckedType,
                args,
                ivBinding,
                ivSpreads,
                ivTarget,
                checkedType,
                callType,
                b.span(ctx),
                b.origin(ctx));
    }

    private ResolvedTarget.Call.ModuleImport moduleImportTarget(AstExpr.Call ctx) {
        ModuleInterface importedMod = b.pass.modules.get(ctx);
        boolean nonCyclic = b.pass.analysis.isNonCyclicStaticImport(ctx);
        if (importedMod == null && !nonCyclic) {
            return null;
        }
        return new ResolvedTarget.Call.ModuleImport(
                importedMod != null ? importedMod.descriptor() : null, nonCyclic);
    }

    private LoweringTargets.ArgumentBinding deriveBinding(
            Type callee,
            List<TypedExpr.CallArg> args,
            PrimitiveKind restKind,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            boolean isDelegatingThis,
            TypeDescriptor delegatingOwner,
            int ctorIdx) {
        return ArgumentBinder.deriveCalleeBinding(
                callee,
                args,
                restKind,
                spreadAdapts,
                isDelegatingThis,
                delegatingOwner,
                ctorIdx,
                b.checker::constructorParameters);
    }

    private ResolvedTarget.Call.Overload overloadTarget(AstExpr.Call ctx, PrimitiveKind restKind) {
        TypeChecker.ResolvedOverloadCall ov = b.results.resolvedOverloadCalls.get(ctx);
        TypedOverloadResolution typed = ov != null ? b.decls.toTypedOverloadResolution(ov) : null;
        return new ResolvedTarget.Call.Overload(typed, restKind);
    }

    private static boolean hasNoValueTypeParameters(FunctionType fn) {
        for (TypeVar tp : fn.typeParameters()) {
            if (tp.kind() != TypeVar.Kind.DIM) {
                return false;
            }
        }
        return true;
    }

    private static List<Type> rawArgTypesForJava(List<TypedExpr.CallArg> args) {
        if (args.isEmpty()) {
            return List.of();
        }
        List<Type> out = new ArrayList<>(args.size());
        for (TypedExpr.CallArg arg : args) {
            if (arg.namedParam() != null) {
                return null;
            }
            out.add(TypedExpr.rawType(arg.expr()));
        }
        return out;
    }

    private static LoweringTargets.JavaCallTarget resolveJavaMethodTarget(
            Method best, boolean varArgs, TypedExpr receiver, List<TypedExpr.CallArg> args) {
        if (receiver == null) {
            return null;
        }
        boolean isSuper = TypedExpr.unwrapWiden(receiver) instanceof TypedExpr.SuperRef;
        return JavaCallTargetResolver.resolveMethod(
                best, varArgs, TypedExpr.rawType(receiver), isSuper, rawArgTypesForJava(args));
    }

    private static ResolvedTarget.Call resolveCoreArrayOrSliceTarget(
            TypedExpr receiver, String name, List<TypedExpr.CallArg> args) {
        if (receiver == null) {
            return null;
        }
        boolean isSuper = TypedExpr.unwrapWiden(receiver) instanceof TypedExpr.SuperRef;
        Type rawRecv = TypedExpr.rawType(receiver);
        if (!(rawRecv instanceof Type.Array) && !(rawRecv instanceof Type.Slice)) {
            return null;
        }
        boolean hasSpread = false;
        boolean hasNamed = false;
        for (TypedExpr.CallArg arg : args) {
            if (arg.isSpread()) {
                hasSpread = true;
                break;
            }
            if (arg.namedParam() != null) {
                hasNamed = true;
            }
        }
        if (rawRecv instanceof Type.Array) {
            JavaCallTargetResolver.ResolvedArrayOp arrOp =
                    JavaCallTargetResolver.resolveArrayOp(
                            rawRecv, isSuper, name, hasSpread, hasNamed, args.size());
            if (arrOp != null) {
                return new ResolvedTarget.Call.ArrayOp(arrOp.opId(), arrOp.target());
            }
        }
        JavaCallTargetResolver.ResolvedSliceOp sliceOp =
                JavaCallTargetResolver.resolveSliceOp(
                        rawRecv, isSuper, name, hasSpread, hasNamed, args.size());
        return sliceOp != null
                ? new ResolvedTarget.Call.SliceOp(sliceOp.opId(), sliceOp.target())
                : null;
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
        if (recvType instanceof InstanceType inst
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

    private static Method resolveListAddOneArgMethod() {
        try {
            return java.util.List.class.getMethod("add", Object.class);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    private static Method resolveListRemoveIndexMethod() {
        try {
            return java.util.List.class.getMethod("remove", int.class);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    private static TypedExpr.CollectionReceiverKind classifyCollectionReceiver(Type recvType) {
        if (recvType == null) {
            return null;
        }
        Type base = Type.withoutNull(recvType);
        if (base instanceof InstanceType inst) {
            java.util.Set<OpenCollectionSpec> specs = inst.descriptor().allOpenCollectionSpecs();
            if (specs.contains(OpenCollectionSpec.SORTEDSET)) {
                return TypedExpr.CollectionReceiverKind.SORTEDSET;
            }
            if (specs.contains(OpenCollectionSpec.SET)) {
                return TypedExpr.CollectionReceiverKind.SET;
            }
            if (specs.contains(OpenCollectionSpec.LIST)) {
                return TypedExpr.CollectionReceiverKind.LIST;
            }
            if (specs.contains(OpenCollectionSpec.SORTEDMAP)) {
                return TypedExpr.CollectionReceiverKind.SORTEDMAP;
            }
            if (specs.contains(OpenCollectionSpec.MAP)) {
                return TypedExpr.CollectionReceiverKind.MAP;
            }
            if (specs.contains(OpenCollectionSpec.ENTRY)) {
                return TypedExpr.CollectionReceiverKind.ENTRY;
            }
        }
        if (base instanceof JavaInstanceType ji) {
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

    private List<TypedExpr.CallArg> buildCallArgs(
            AstExpr.Call ctx, LoweringTargets.SpreadAdapt[] adapts) {
        List<AstExpr.CallArg> rawArgs = ctx.args();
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
