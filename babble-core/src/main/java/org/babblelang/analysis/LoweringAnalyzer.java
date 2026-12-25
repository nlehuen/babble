package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedLoweringData;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypingFacts;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;

/**
 * AST-free post-convergence lowering pass ({@code BIP010-D5}, {@code BIP053-I1}) publishing {@code
 * RM001} primitive kinds, definite-initialization flags, and static dispatch targets, {@code RM003}
 * JVM interface hierarchies, interface call targets, and {@code is} singleton targets, and {@code
 * T9} runtime check descriptors into {@link TypedLoweringData} and {@link LoweringSink}.
 */
final class LoweringAnalyzer {
    private final LoweringContext ctx;
    private final TypedProgramTree tree;
    private final TypedLoweringData lowering;
    private final TypedTypingFacts facts;
    private final LoweringSink sink;
    private final TypeHierarchyIndex hierarchy;
    private final DispatchTargetDeriver dispatch;

    private LoweringAnalyzer(LoweringContext ctx) {
        this.ctx = ctx;
        this.tree = ctx.tree();
        this.lowering = tree.lowering();
        this.facts = tree.typingFacts();
        this.sink = ctx.sink();
        this.hierarchy =
                new TypeHierarchyIndex(
                        tree,
                        ctx.algebra(),
                        ctx::memberType,
                        ctx::typeVarsOf,
                        ctx::onTypeHierarchy);
        this.dispatch = new DispatchTargetDeriver(ctx, hierarchy);
    }

    /** Publishes the lowering facts of a cleanly typed {@link TypedProgramTree}. */
    static void publish(LoweringContext ctx) {
        new LoweringAnalyzer(ctx).run();
    }

    private void run() {
        for (TypedTypeDecl decl : tree.types()) {
            if (decl.typeDescriptor() != null) {
                lowering.setShape(decl.id(), decl.typeDescriptor().shape());
            }
        }
        publishDeclarationKinds();
        recordChecksAndExpressions();
        publishOperatorOverloads();
        publishFunctionMetadata();
        publishDefinitelyDefined();
        hierarchy.publishClassLoweringFacts();
        dispatch.deriveTargets();
        hierarchy.publishTypeHierarchies();
        ctx.finishTypeHierarchies();
    }

    private void publishDeclarationKinds() {
        for (BindingInfo bi : tree.bindings().values()) {
            if (!bi.inFile() || bi.type() == null || bi.type() == Type.ERROR) {
                continue;
            }
            PrimitiveKind pk = PrimitiveKind.storageOf(bi.type());
            if (pk != PrimitiveKind.NONE) {
                lowering.setBindingKind(bi.id(), pk);
                sink.onDeclarationKind(bi.astOrigin(), pk);
            }
        }
    }

    private void recordChecksAndExpressions() {
        for (TypedCallable callable : tree.callables()) {
            if (!callable.inFile()) {
                continue;
            }
            for (TypedParam p : callable.params()) {
                recordParamCheck(callable, p);
            }
            if (callable.isFunction() && callable.declaredReturnType() != null) {
                String desc = descriptor(callable.declaredReturnType());
                if (desc != null) {
                    lowering.setCallableCheckedType(callable.id(), desc);
                    sink.onCheckedType(callable.astOrigin(), desc);
                }
            }
        }

        Set<Integer> visited = new HashSet<>();
        for (TypedExpr stmt : tree.topLevelStatements()) {
            visitExpr(stmt, visited);
        }
        for (TypedTypeDecl decl : tree.types()) {
            if (!decl.inFile()) {
                continue;
            }
            for (TypedExpr stmt : decl.bodyStatements()) {
                visitExpr(stmt, visited);
            }
            for (TypedExpr stmt : decl.staticStatements()) {
                visitExpr(stmt, visited);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            for (TypedParam p : c.params()) {
                visitExpr(p.defaultValue(), visited);
            }
            visitExpr(c.body(), visited);
        }
    }

    private void recordParamCheck(TypedCallable callable, TypedParam param) {
        if (param.widenRank() > 0) {
            lowering.setBindingWidenRank(param.binding(), param.widenRank());
            sink.onNumericWidening(param.astOrigin(), param.widenRank());
        }
        if (param.samTarget() != null) {
            lowering.setBindingSamTarget(param.binding(), param.samTarget());
            sink.onJavaSamTarget(param.astOrigin(), param.samTarget());
        }
        if (param.checkedType() != null) {
            lowering.setBindingCheckedType(param.binding(), param.checkedType());
            sink.onCheckedType(param.astOrigin(), param.checkedType());
        }
        if (param.isRest()) {
            if (param.type() != null && param.type() != Type.ERROR) {
                String desc = descriptor(param.type());
                if (desc != null) {
                    lowering.setBindingCheckedType(param.binding(), desc);
                    sink.onCheckedType(param.astOrigin(), desc);
                }
            }
            return;
        }
        Type type = param.hasExplicitType() ? param.declaredType() : param.type();
        int targetRank = type != null ? TypeAlgebra.singleNumericRank(type) : -1;
        if (targetRank > 0) {
            lowering.setBindingWidenRank(param.binding(), targetRank);
            sink.onNumericWidening(param.astOrigin(), targetRank);
        }
        if (param.hasExplicitType() || targetRank > 0) {
            String desc = descriptor(type);
            if (desc != null) {
                lowering.setBindingCheckedType(param.binding(), desc);
                sink.onCheckedType(param.astOrigin(), desc);
            }
            if (callable.isPrimaryConstructor()) {
                TypedTypeDecl clsDecl = tree.typeDecl(callable.ownerTypeDeclId());
                if (clsDecl != null) {
                    TypeDescriptor clsNode = clsDecl.typeDescriptor();
                    if (param.isFieldParam() || clsNode.kind == ClassShape.Kind.VALUE_CLASS) {
                        putType(clsNode.memberTypes, param.name(), desc);
                    }
                    if (!clsNode.constructors.isEmpty() && clsNode.constructors.get(0).isPrimary) {
                        TypeDescriptor.Constructor primary = clsNode.constructors.get(0);
                        if (param.index() >= 0 && param.index() < primary.paramTypes.length) {
                            primary.paramTypes[param.index()] = desc;
                        }
                    }
                }
            } else if (callable.kind() == TypedCallable.CallableKind.SECONDARY_CTOR) {
                TypedTypeDecl clsDecl = tree.typeDecl(callable.ownerTypeDeclId());
                if (clsDecl != null) {
                    TypeDescriptor clsNode = clsDecl.typeDescriptor();
                    for (TypeDescriptor.Constructor ctor : clsNode.constructors) {
                        if (ctor.index == callable.ctorIndex()
                                && param.index() >= 0
                                && param.index() < ctor.paramTypes.length) {
                            ctor.paramTypes[param.index()] = desc;
                            break;
                        }
                    }
                }
            }
        }
        if (type != null && lowering.bindingSamTarget(param.binding()) == null) {
            LoweringTargets.JavaSamTarget samTarget = uniqueSamTargetForParam(type);
            if (samTarget != null) {
                lowering.setBindingSamTarget(param.binding(), samTarget);
                sink.onJavaSamTarget(param.astOrigin(), samTarget);
            }
        }
    }

    private void visitExpr(TypedExpr expr, Set<Integer> visited) {
        if (expr == null || !visited.add(expr.nodeId())) {
            return;
        }
        int nid = expr.nodeId();
        Object origin = expr.astOrigin();

        if (expr instanceof TypedExpr.Widen w) {
            lowering.setExprKind(nid, PrimitiveKind.of(w.type()));
            lowering.setNumericWidening(nid, w.targetRank());
            if (!(w.expr() instanceof TypedExpr.Widen)) {
                lowering.setNumericWidening(w.expr().nodeId(), w.targetRank());
            }
            sink.onNumericWidening(origin, w.targetRank());
            visitExpr(w.expr(), visited);
            return;
        }

        Type type = expr.type();
        if (type != null && type != Type.ERROR) {
            PrimitiveKind pk = PrimitiveKind.storageOf(type);
            lowering.setExprKind(nid, pk);
            sink.onExpressionKind(origin, pk);
            if (ctx.isDeeplyImmutable(type)) {
                lowering.markExprDeeplyImmutable(nid);
                sink.onExpressionDeeplyImmutable(origin);
            }
            if (ctx.hasValueIdentity(type)) {
                lowering.markExprValueIdentity(nid);
            }
            boolean unverifiedJavaRef =
                    !pk.isPrimitive()
                            && ((expr instanceof TypedExpr.CallJava cj
                                            && (cj.member() == null
                                                    || cj.member().constructor() == null))
                                    || expr instanceof TypedExpr.JavaFieldRead);
            if (!unverifiedJavaRef
                    && type != Type.NOTHING
                    && type != Type.ANY
                    && !TypeAlgebra.canBeNull(type)) {
                lowering.markExprNonNull(nid);
            }
            if (type == Type.STRING) {
                lowering.markExprString(nid);
                sink.onExpressionString(origin);
            }
            if (isBabbleEnumOrNullableEnum(type)) {
                lowering.markExprEnum(nid);
            }
            org.babblelang.analysis.model.Capability cap = ctx.exprCapability(nid);
            if (cap != null && cap.guaranteesDeepImmutability()) {
                lowering.markExprFrozen(nid);
                sink.onExpressionFrozen(origin);
            }
        }

        Object resolvedLit = facts.resolvedLiterals().get(nid);
        if (resolvedLit != null) {
            lowering.setResolvedLiteral(nid, resolvedLit);
            sink.onResolvedLiteral(origin, resolvedLit);
        }
        String callCheck = facts.exprCallChecks().get(nid);
        if (callCheck != null) {
            lowering.setCheckedType(nid, callCheck);
            sink.onCheckedType(origin, callCheck);
        }
        LoweringTargets.JavaSamTarget sam = facts.exprSamTargets().get(nid);
        if (sam != null) {
            lowering.setSamTarget(nid, sam);
            sink.onJavaSamTarget(origin, sam);
        }
        LoweringTargets.OverloadSelection ovSel = facts.exprOverloadSelections().get(nid);
        if (ovSel != null) {
            lowering.setOverloadSelection(nid, ovSel);
            sink.onOverloadSelection(origin, ovSel);
        }

        switch (expr) {
            case TypedExpr.LocalDecl def -> recordDefCheck(def);
            case TypedExpr.Assign ignored -> {}
            case TypedExpr.TypeTest tt -> {
                Type isTarget = tt.targetType();
                String desc = descriptor(isTarget);
                if (desc != null) {
                    lowering.setCheckedType(nid, desc);
                    sink.onCheckedType(origin, desc);
                }
                LoweringTargets.IsTarget single = staticIsTarget(isTarget, false);
                if (single != null) {
                    lowering.setIsTarget(nid, single);
                    sink.onIsTarget(origin, single);
                } else if (isTarget instanceof Type.Intersection inter) {
                    List<LoweringTargets.IsTarget> targets = intersectionIsTargets(inter);
                    if (!targets.isEmpty()) {
                        lowering.setIsIntersectionTargets(nid, targets);
                        sink.onIsIntersectionTargets(origin, targets);
                    }
                }
            }
            case TypedExpr.TypeCast tc -> {
                String desc = descriptor(tc.targetType());
                if (desc != null) {
                    lowering.setCheckedType(nid, desc);
                    sink.onCheckedType(origin, desc);
                }
                LoweringTargets.IsTarget asTarget = staticIsTarget(type, false);
                if (asTarget != null) {
                    lowering.setAsTarget(nid, asTarget);
                    sink.onAsTarget(origin, asTarget);
                }
                if (tc.samTarget() != null) {
                    lowering.setAsSamTarget(nid, tc.samTarget());
                    sink.onAsSamTarget(origin, tc.samTarget());
                }
            }
            case TypedExpr.TypeApplyExpr ta -> {
                if (type instanceof Type.CoreFlagSet cf && cf.enumType() != null) {
                    LoweringTargets.FlagSetTarget ft =
                            buildFlagSetTarget(new Type.FlagSet(cf.enumType()));
                    if (ft != null) {
                        sink.onFlagSetTarget(origin, ft);
                    }
                }
            }
            case TypedExpr.FlagSetOp fso -> {
                LoweringTargets.FlagSetTarget ft = buildFlagSetTarget(fso.flagSetType());
                if (ft != null) {
                    sink.onFlagSetTarget(origin, ft);
                }
            }
            case TypedExpr.RangeExpr re -> {
                Type elem = Type.rangeElement(type);
                if (elem != null) {
                    String enumTypeId =
                            elem instanceof Type.Instance ei && ei.descriptor().isEnum()
                                    ? ei.descriptor().id
                                    : null;
                    LoweringTargets.RangeTarget rt =
                            new LoweringTargets.RangeTarget(
                                    PrimitiveKind.of(elem), elem == Type.STRING, enumTypeId);
                    lowering.setRangeTarget(nid, rt);
                    sink.onRangeTarget(origin, rt);
                }
            }
            case TypedExpr.For fe -> {
                if (fe.elemWidenRank() > 0) {
                    lowering.setNumericWidening(nid, fe.elemWidenRank());
                    sink.onNumericWidening(origin, fe.elemWidenRank());
                }
                if (fe.elemSamTarget() != null) {
                    lowering.setForElemSamTarget(nid, fe.elemSamTarget());
                    sink.onForElemSamTarget(origin, fe.elemSamTarget());
                }
                publishForLoopTarget(fe);
            }
            case TypedExpr.Throw th -> {
                Type thrownType = DispatchTargetDeriver.rawType(th.value());
                LoweringTargets.ThrowTarget tt =
                        new LoweringTargets.ThrowTarget(isGuaranteedJavaThrowable(thrownType));
                lowering.setThrowTarget(nid, tt);
                sink.onThrowTarget(origin, tt);
            }
            case TypedExpr.Try tr -> {
                for (TypedExpr.TypedCatch cc : tr.catches()) {
                    LoweringTargets.CatchTarget ct = buildCatchTarget(cc);
                    lowering.setCatchTarget(cc.catchId(), ct);
                    sink.onCatchTarget(cc.astOrigin(), ct);
                }
            }
            case TypedExpr.Lambda lam -> {
                String desc = lowering.callableCheckedType(lam.callableId());
                if (desc != null) {
                    lowering.setCheckedType(nid, desc);
                }
            }
            case TypedExpr.OverloadLiteral ov -> {
                if (type instanceof Type.Overloaded overloaded) {
                    List<LoweringTargets.OverloadAltMetaInfo> metas =
                            new ArrayList<>(overloaded.alternatives().size());
                    for (Type.Function alt : overloaded.alternatives()) {
                        metas.add(buildOverloadAltMeta(alt));
                    }
                    lowering.setOverloadMetas(nid, metas);
                    sink.onOverloadMetas(origin, metas);
                }
            }
            case TypedExpr.Match m -> publishMatchTargets(m);
            case TypedExpr.In in -> {
                if (in.membershipTarget() != null) {
                    lowering.setExprMembershipTarget(nid, in.membershipTarget());
                    sink.onMembershipTarget(origin, in.membershipTarget());
                }
            }
            default -> {}
        }

        TypedTreeWalk.forEachChild(expr, child -> visitExpr(child, visited));
    }

    private static boolean isBabbleEnumOrNullableEnum(Type type) {
        if (type == null || type == Type.NOTHING || type == Type.NULL) {
            return false;
        }
        if (type instanceof Type.Instance ei) {
            return ei.descriptor().isEnum();
        }
        if (type instanceof Type.Union u) {
            boolean sawEnum = false;
            for (Type member : u.members()) {
                if (member == Type.NULL) {
                    continue;
                }
                if (!(member instanceof Type.Instance ei && ei.descriptor().isEnum())) {
                    return false;
                }
                sawEnum = true;
            }
            return sawEnum;
        }
        return false;
    }

    private void recordDefCheck(TypedExpr.LocalDecl def) {
        LoweringTargets.DefKind kind = def.defKind();
        lowering.setDefTarget(def.nodeId(), new LoweringTargets.DefTarget(kind, def.memberIndex()));
        if (kind != LoweringTargets.DefKind.MEMBER && kind != LoweringTargets.DefKind.STATIC) {
            return;
        }
        String desc = null;
        if (def.declaredType() != null) {
            desc = descriptor(def.declaredType());
        } else {
            BindingInfo bi = tree.bindingInfo(def.binding());
            Type inferred = bi != null ? bi.type() : null;
            if (inferred != null && TypeAlgebra.singleNumericRank(inferred) > 0) {
                desc = descriptor(inferred);
            }
        }
        if (desc != null) {
            TypedTypeDecl owner = tree.typeDecl(def.ownerTypeDeclId());
            if (owner != null) {
                if (kind == LoweringTargets.DefKind.MEMBER) {
                    putType(owner.typeDescriptor().memberTypes, def.name(), desc);
                } else {
                    putType(owner.typeDescriptor().staticTypes, def.name(), desc);
                }
            }
        }
    }

    private void publishOperatorOverloads() {
        for (Map.Entry<Integer, TypedOverloadResolution> entry :
                facts.resolvedOverloadCalls().entrySet()) {
            TypedExpr site = facts.exprByNodeId(entry.getKey());
            if (site == null || isCallExpr(site)) {
                continue;
            }
            dispatch.publishOperatorOverloadDispatch(site, entry.getValue());
        }
    }

    private static boolean isCallExpr(TypedExpr expr) {
        return expr instanceof TypedExpr.CallBabble
                || expr instanceof TypedExpr.CallMethod
                || expr instanceof TypedExpr.CallJava
                || expr instanceof TypedExpr.CallCollection
                || expr instanceof TypedExpr.CallSuper
                || expr instanceof TypedExpr.InvokeValue
                || expr instanceof TypedExpr.NewBabble
                || expr instanceof TypedExpr.ArrayNew
                || expr instanceof TypedExpr.CollectionNew;
    }

    private void publishFunctionMetadata() {
        for (TypedCallable callable : tree.callables()) {
            if (!callable.isFunction() || callable.signature() == null) {
                continue;
            }
            Type.Function tf = callable.signature();
            PrimitiveKind retKind = PrimitiveKind.storageOf(tf.result());
            lowering.setCallableReturnKind(callable.id(), retKind);
            sink.onFunctionReturnKind(callable.astOrigin(), retKind);
            if (!callable.inFile()) {
                continue;
            }
            List<TypedParam> params = callable.params();
            List<Type.Parameter> tParams = tf.parameters();
            int n = Math.min(params.size(), tParams.size());
            for (int i = 0; i < n; i++) {
                TypedParam p = params.get(i);
                Type.Parameter tp = tParams.get(i);
                String recTypeId = null;
                Type unwrapped = tp.type();
                if (unwrapped instanceof Type.Instance inst
                        && inst.descriptor().kind == ClassShape.Kind.VALUE_CLASS
                        && (inst.descriptor().isStaticTopLevel()
                                || isTypeInFile(inst.descriptor().id))) {
                    recTypeId = inst.descriptor().id;
                }
                boolean borrow = tp.borrow() || (!tp.explicitShared() && !tp.unique());
                LoweringTargets.ParamOwnership ownership =
                        new LoweringTargets.ParamOwnership(
                                tp.mut(), borrow, tp.unique(), recTypeId);
                lowering.setParamOwnership(p.binding(), ownership);
                sink.onParamOwnership(p.astOrigin(), ownership);
            }
        }
    }

    private boolean isTypeInFile(String typeNodeId) {
        TypedTypeDecl decl = tree.typeDeclByNodeId(typeNodeId);
        return decl != null && decl.inFile();
    }

    private static LoweringTargets.IsTarget staticIsTarget(
            Type target, boolean includeJavaInstance) {
        if (target instanceof Type.Instance inst && inst.descriptor().isStaticTopLevel()) {
            return new LoweringTargets.IsTarget(inst.descriptor().id, inst.descriptor().kind);
        }
        if (includeJavaInstance
                && target instanceof Type.JavaInstance ji
                && JavaTypeBridge.isBytecodeAccessible(ji.type())) {
            return new LoweringTargets.IsTarget(null, null, ji.type().getName().replace('.', '/'));
        }
        if (target instanceof Type.Array array && !Type.containsBoundedScalar(array)) {
            BabbleArrayTarget babbleArr = babbleArrayTarget(array);
            if (babbleArr != null) {
                if (babbleArr.inst().descriptor().isStaticTopLevel()) {
                    return new LoweringTargets.IsTarget(
                            babbleArr.inst().descriptor().id,
                            babbleArr.inst().descriptor().kind,
                            null,
                            babbleArr.dims());
                }
                return null;
            }
            Class<?> checked = JavaTypeBridge.checkedArrayClass(array);
            if (JavaTypeBridge.isBytecodeAccessible(checked)) {
                return new LoweringTargets.IsTarget(
                        null, null, checked.getName().replace('.', '/'));
            }
        }
        return null;
    }

    private record BabbleArrayTarget(Type.Instance inst, int dims) {}

    private static BabbleArrayTarget babbleArrayTarget(Type.Array array) {
        int dims = 0;
        Type cur = array;
        while (cur instanceof Type.Array a) {
            dims++;
            cur = Type.withoutNull(a.element());
        }
        return cur instanceof Type.Instance inst ? new BabbleArrayTarget(inst, dims) : null;
    }

    private static List<LoweringTargets.IsTarget> intersectionIsTargets(Type.Intersection inter) {
        List<LoweringTargets.IsTarget> targets = new ArrayList<>(inter.members().size());
        for (Type member : inter.members()) {
            if (member instanceof Type.Instance inst
                    && inst.descriptor().isInterface()
                    && inst.descriptor().isStaticTopLevel()) {
                targets.add(
                        new LoweringTargets.IsTarget(inst.descriptor().id, inst.descriptor().kind));
            } else if (member instanceof Type.JavaInstance ji
                    && ji.type().isInterface()
                    && JavaTypeBridge.isBytecodeAccessible(ji.type())) {
                targets.add(
                        new LoweringTargets.IsTarget(
                                null, null, ji.type().getName().replace('.', '/')));
            } else {
                return List.of();
            }
        }
        return targets;
    }

    private static LoweringTargets.OverloadAltMetaInfo buildOverloadAltMeta(Type.Function alt) {
        int minArity = 0;
        for (Type.Parameter p : alt.parameters()) {
            if (!p.optional() && !p.rest()) {
                minArity++;
            }
        }
        int restIdx = alt.restIndex();
        int maxArity = restIdx >= 0 ? Integer.MAX_VALUE : alt.parameters().size();
        return new LoweringTargets.OverloadAltMetaInfo(
                OverloadSolver.signatureKey(alt),
                OverloadSolver.formatAlternative(alt),
                minArity,
                maxArity,
                restIdx,
                OverloadSolver.paramDescriptors(alt));
    }

    /**
     * The static target of reading the Java field {@code receiver.name}, or null when it isn't one.
     */
    static LoweringTargets.JavaFieldTarget fieldReadTarget(
            Type receiver, String name, TypeAlgebra algebra) {
        return DispatchTargetDeriver.fieldReadTarget(receiver, name, algebra);
    }

    private void publishForLoopTarget(TypedExpr.For forExpr) {
        TypedExpr.ForInfo info = forExpr.forInfo();
        if (info == null) {
            return;
        }
        Type loopVarType = forExpr.varType();
        PrimitiveKind elemKind =
                loopVarType != null ? PrimitiveKind.storageOf(loopVarType) : PrimitiveKind.NONE;
        int elemWidenRank = forExpr.elemWidenRank();
        TypedExpr.TypedCountedRange counted =
                info.kind() == LoweringTargets.ForKind.JAVA_ITERABLE
                        ? matchCountedRange(forExpr.iterable())
                        : null;
        if (counted != null) {
            lowering.setCountedRangeSource(forExpr.nodeId(), counted);
            sink.onCountedRangeSource(forExpr.astOrigin(), counted);
            LoweringTargets.ForLoopTarget target =
                    new LoweringTargets.ForLoopTarget(
                            LoweringTargets.ForKind.COUNTED_RANGE,
                            null,
                            elemKind,
                            null,
                            elemWidenRank,
                            null,
                            null,
                            null,
                            null,
                            null);
            lowering.setForLoopTarget(forExpr.nodeId(), target);
            sink.onForLoopTarget(forExpr.astOrigin(), target);
            return;
        }
        boolean indexedList =
                info.kind() == LoweringTargets.ForKind.JAVA_ITERABLE
                        && lowering.isIndexedListFor(forExpr.nodeId());
        String elemCheck = null;
        boolean pureBabbleListLiteral =
                indexedList
                        && DispatchTargetDeriver.unwrapSingleExprBlock(forExpr.iterable())
                                instanceof TypedExpr.CollectionNew cn
                        && cn.spec() == org.babblelang.analysis.model.CoreCollectionSpec.LIST
                        && cn.args().stream().noneMatch(TypedExpr.CallArg::isSpread);
        if (!pureBabbleListLiteral
                && (info.kind() == LoweringTargets.ForKind.JAVA_ITERABLE
                        || info.kind() == LoweringTargets.ForKind.JAVA_ITERATOR
                        || info.kind() == LoweringTargets.ForKind.BABBLE_TO_JAVA_ITERABLE
                        || info.kind() == LoweringTargets.ForKind.DYNAMIC_UNION
                        || ((info.kind() == LoweringTargets.ForKind.ARRAY
                                        || info.kind() == LoweringTargets.ForKind.SLICE)
                                && info.arrayClass() != null
                                && !info.arrayClass().getComponentType().isPrimitive()))) {
            Type rawElem = info.elemType();
            if (rawElem != null && rawElem != Type.NULLABLE_ANY && rawElem != Type.ERROR) {
                elemCheck = descriptor(rawElem);
            }
        }
        LoweringTargets.InterfaceCallTarget iterIface =
                dispatch.deriveZeroArgInterfaceTarget(info.babbleIterable(), "iterator");
        LoweringTargets.InterfaceCallTarget hasNextIface =
                dispatch.deriveZeroArgInterfaceTarget(info.babbleIterator(), "hasNext");
        LoweringTargets.InterfaceCallTarget nextIface =
                dispatch.deriveZeroArgInterfaceTarget(info.babbleIterator(), "next");
        LoweringTargets.FunctionSignature hasNextSig =
                info.hasNextFn() != null
                        ? new LoweringTargets.FunctionSignature(
                                new PrimitiveKind[0], PrimitiveKind.BOOL)
                        : null;
        LoweringTargets.FunctionSignature nextSig =
                info.nextFn() != null
                        ? new LoweringTargets.FunctionSignature(
                                new PrimitiveKind[0],
                                PrimitiveKind.storageOf(info.nextFn().result()))
                        : null;
        LoweringTargets.ForLoopTarget target =
                new LoweringTargets.ForLoopTarget(
                        info.kind(),
                        info.arrayClass(),
                        elemKind,
                        elemCheck,
                        elemWidenRank,
                        iterIface,
                        hasNextSig,
                        hasNextIface,
                        nextSig,
                        nextIface,
                        indexedList);
        lowering.setForLoopTarget(forExpr.nodeId(), target);
        sink.onForLoopTarget(forExpr.astOrigin(), target);
    }

    private static TypedExpr.TypedCountedRange matchCountedRange(TypedExpr expr) {
        boolean descending = false;
        TypedExpr stepExpr = null;
        TypedExpr cur = expr;
        while (true) {
            cur = DispatchTargetDeriver.unwrapSingleExprBlock(cur);
            if (cur instanceof TypedExpr.CallJava cj
                    && cj.hasReceiverSelector()
                    && !cj.safeNull()
                    && cj.receiver() != null
                    && Type.rangeElement(Type.withoutNull(cj.receiver().type())) != null) {
                String name = cj.member().name();
                List<TypedExpr.CallArg> args = cj.args();
                if ("reversed".equals(name) && args.isEmpty()) {
                    descending = !descending;
                    cur = cj.receiver();
                    continue;
                }
                if ("step".equals(name)
                        && stepExpr == null
                        && args.size() == 1
                        && !args.get(0).isSpread()) {
                    stepExpr = args.get(0).expr();
                    cur = cj.receiver();
                    continue;
                }
            }
            break;
        }
        if (!(cur instanceof TypedExpr.RangeExpr range)) {
            return null;
        }
        Type elem = Type.rangeElement(range.type());
        if (elem == null
                || PrimitiveKind.of(elem) == PrimitiveKind.NONE
                || !Type.isDiscreteRangeElement(elem)) {
            return null;
        }
        return new TypedExpr.TypedCountedRange(
                range.start(),
                range.end(),
                stepExpr,
                !range.exclusive(),
                descending,
                PrimitiveKind.of(elem));
    }

    private void publishDefinitelyDefined() {
        Map<BindingId, SourceSpan> defSpans = new HashMap<>();
        List<TypedExpr.LocalDecl> allDefs = new ArrayList<>();
        Set<Integer> collectVisited = new HashSet<>();
        for (TypedExpr stmt : tree.topLevelStatements()) {
            collectDefs(stmt, defSpans, allDefs, collectVisited);
        }
        for (TypedTypeDecl decl : tree.types()) {
            if (!decl.inFile()) {
                continue;
            }
            for (TypedExpr stmt : decl.bodyStatements()) {
                collectDefs(stmt, defSpans, allDefs, collectVisited);
            }
            for (TypedExpr stmt : decl.staticStatements()) {
                collectDefs(stmt, defSpans, allDefs, collectVisited);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            for (TypedParam p : c.params()) {
                collectDefs(p.defaultValue(), defSpans, allDefs, collectVisited);
            }
            collectDefs(c.body(), defSpans, allDefs, collectVisited);
        }

        Set<BindingId> unsafe = new HashSet<>();
        Set<Integer> occVisited = new HashSet<>();
        for (TypedExpr stmt : tree.topLevelStatements()) {
            collectUnsafeUses(stmt, defSpans, unsafe, occVisited);
        }
        for (TypedTypeDecl decl : tree.types()) {
            if (!decl.inFile()) {
                continue;
            }
            if ((decl.kind() == ClassShape.Kind.CLASS || decl.kind() == ClassShape.Kind.VALUE_CLASS)
                    && decl.span().hasOffsets()) {
                for (BindingId cap : decl.capturedBindings()) {
                    SourceSpan defSpan = defSpans.get(cap);
                    if (defSpan != null && decl.span().startIndex() <= defSpan.stopIndex()) {
                        unsafe.add(cap);
                    }
                }
            }
            for (TypedExpr stmt : decl.bodyStatements()) {
                collectUnsafeUses(stmt, defSpans, unsafe, occVisited);
            }
            for (TypedExpr stmt : decl.staticStatements()) {
                collectUnsafeUses(stmt, defSpans, unsafe, occVisited);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            if (c.isFunction() && c.span().hasOffsets()) {
                for (BindingId cap : c.capturedBindings()) {
                    SourceSpan defSpan = defSpans.get(cap);
                    if (defSpan != null && c.span().startIndex() <= defSpan.stopIndex()) {
                        unsafe.add(cap);
                    }
                }
            }
            for (TypedParam p : c.params()) {
                collectUnsafeUses(p.defaultValue(), defSpans, unsafe, occVisited);
            }
            collectUnsafeUses(c.body(), defSpans, unsafe, occVisited);
        }

        for (TypedExpr.LocalDecl def : allDefs) {
            if (def.binding() == null) {
                continue;
            }
            BindingInfo bi = tree.bindingInfo(def.binding());
            if (bi != null && bi.inFile() && bi.isFrameVar() && !unsafe.contains(def.binding())) {
                lowering.markDefinitelyDefined(def.nodeId());
                lowering.markDefinitelyDefinedBinding(def.binding());
                sink.onDefinitelyDefined(def.astOrigin());
            }
        }
    }

    private void collectDefs(
            TypedExpr expr,
            Map<BindingId, SourceSpan> defSpans,
            List<TypedExpr.LocalDecl> allDefs,
            Set<Integer> visited) {
        if (expr == null || !visited.add(expr.nodeId())) {
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl def && def.binding() != null) {
            allDefs.add(def);
            BindingInfo bi = tree.bindingInfo(def.binding());
            if (bi != null
                    && bi.resolutionKind() == VariableKind.DEFINITION
                    && def.span().hasOffsets()) {
                defSpans.put(def.binding(), def.span());
            }
        }
        TypedTreeWalk.forEachChild(expr, child -> collectDefs(child, defSpans, allDefs, visited));
    }

    private static void collectUnsafeUses(
            TypedExpr expr,
            Map<BindingId, SourceSpan> defSpans,
            Set<BindingId> unsafe,
            Set<Integer> visited) {
        if (expr == null || !visited.add(expr.nodeId())) {
            return;
        }
        if (expr instanceof TypedExpr.VarRef vr && vr.binding() != null && vr.span().hasOffsets()) {
            SourceSpan defSpan = defSpans.get(vr.binding());
            if (defSpan != null && vr.span().startIndex() <= defSpan.stopIndex()) {
                unsafe.add(vr.binding());
            }
        } else if (expr instanceof TypedExpr.Assign a
                && a.binding() != null
                && a.span().hasOffsets()) {
            SourceSpan defSpan = defSpans.get(a.binding());
            if (defSpan != null && a.span().startIndex() <= defSpan.stopIndex()) {
                unsafe.add(a.binding());
            }
        }
        TypedTreeWalk.forEachChild(
                expr, child -> collectUnsafeUses(child, defSpans, unsafe, visited));
    }

    private static LoweringTargets.JavaSamTarget uniqueSamTargetForParam(Type type) {
        if (JavaTypeBridge.resolveJavaSam(type)
                instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            return valid.toTarget();
        }
        if (Type.withoutNull(type) instanceof Type.Union u) {
            JavaTypeBridge.JavaSamResolution.Valid match = null;
            for (Type member : u.members()) {
                Type mb = Type.withoutNull(member);
                if (mb instanceof Type.Function
                        || mb instanceof Type.Overloaded
                        || mb == Type.ANY) {
                    return null;
                }
                if (JavaTypeBridge.resolveJavaSam(member)
                        instanceof JavaTypeBridge.JavaSamResolution.Valid v) {
                    if (match != null && !match.equals(v)) {
                        return null;
                    }
                    match = v;
                }
            }
            return match != null ? match.toTarget() : null;
        }
        return null;
    }

    private static void putType(Map<String, String> types, String name, String descriptor) {
        if (descriptor != null) {
            types.put(name, descriptor);
        }
    }

    /** How the runtime checks a type ({@code Types}), or null when it needs no check. */
    static String descriptor(Type type) {
        if (type instanceof Type.BoundedScalar bs) {
            // bounded|int(> 0, != 5)|int:1..4;6..2147483647 (BIP047-I7): the payload keeps `,`
            // and `|` out so composite descriptors need no extra escaping.
            StringBuilder payload = new StringBuilder().append(bs.base()).append(':');
            org.babblelang.analysis.model.IntBounds b = bs.bounds();
            for (int i = 0; i < b.intervalCount(); i++) {
                if (i > 0) {
                    payload.append(';');
                }
                payload.append(b.intervalMin(i)).append("..").append(b.intervalMax(i));
            }
            return "bounded|" + bs + "|" + payload;
        }
        if (Type.isCoreScalar(type) || type == Type.NULL || type == Type.ANY) {
            return type + "|" + type + "|";
        }
        if (type == Type.NULLABLE_ANY || type instanceof Type.TypeVar) {
            return null;
        }
        if (type instanceof Type.Union union) {
            return encodeCompositeDescriptor("union", union, union.members());
        }
        if (type instanceof Type.Intersection intersection) {
            return encodeCompositeDescriptor("inter", intersection, intersection.members());
        }
        if (type instanceof Type.Function || type instanceof Type.Overloaded) {
            return "fn|" + type + "|";
        }
        if (type instanceof Type.Instance instance) {
            return "babble|" + instance.descriptor().name + "|" + instance.descriptor().id;
        }
        if (type instanceof Type.JavaInstance java) {
            return "java|" + java.type().getName() + "|" + java.type().getName();
        }
        if (type instanceof Type.Tuple tup && tup.isConcrete()) {
            StringBuilder payload = new StringBuilder();
            for (Type.TupleElem elem : tup.elements()) {
                String sub = descriptor(elem.type());
                if (sub == null) {
                    sub = "nullable_any|any?|";
                }
                if (!payload.isEmpty()) {
                    payload.append(',');
                }
                payload.append(org.babblelang.runtime.jvm.Types.encodeComponent(sub));
            }
            return "tuple|" + tup + "|" + payload;
        }
        if (type instanceof Type.Array array) {
            BabbleArrayTarget babbleArr = babbleArrayTarget(array);
            if (babbleArr != null) {
                return "babble_array|"
                        + array
                        + "|"
                        + babbleArr.dims()
                        + ":"
                        + babbleArr.inst().descriptor().id;
            }
            return "java|" + array + "|" + JavaTypeBridge.checkedArrayClass(array).getName();
        }
        if (type instanceof Type.Slice sl) {
            String arrDesc = descriptor(new Type.Array(sl.element()));
            return "slice|"
                    + sl
                    + "|"
                    + (arrDesc == null
                            ? ""
                            : org.babblelang.runtime.jvm.Types.encodeComponent(arrDesc));
        }
        if (type instanceof Type.Tensor tensor) {
            String dt = TensorTypes.dtypeNameOf(tensor.element());
            String dtStr = dt != null ? dt : "*";
            if (!tensor.shape().isFixedRank()) {
                return "tensor|" + tensor + "|" + dtStr + ":-1:";
            }
            StringBuilder dims = new StringBuilder();
            int rank = tensor.shape().fixedRank();
            for (int i = 0; i < rank; i++) {
                if (i > 0) dims.append(',');
                var ax =
                        (org.babblelang.analysis.model.TensorShape.ShapeItem.Axis)
                                tensor.shape().items().get(i);
                var c = DimAlgebra.tryConstEval(ax.dim());
                dims.append(c.isPresent() ? c.getAsLong() : -1);
            }
            return "tensor|" + tensor + "|" + dtStr + ":" + rank + ":" + dims;
        }
        if (type instanceof Type.FlagSet fs) {
            return "flagset|" + fs + "|" + fs.enumDescriptor().id;
        }
        return null;
    }

    private static String encodeCompositeDescriptor(
            String tag, Type composite, List<Type> members) {
        StringBuilder payload = new StringBuilder();
        for (Type member : members) {
            String sub = descriptor(member);
            if (sub == null) {
                return null;
            }
            if (!payload.isEmpty()) {
                payload.append(',');
            }
            payload.append(org.babblelang.runtime.jvm.Types.encodeComponent(sub));
        }
        return tag + "|" + composite + "|" + payload;
    }

    static PrimitiveKind primitiveKind(Type type) {
        return PrimitiveKind.storageOf(type);
    }

    static LoweringTargets.FlagSetTarget buildFlagSetTarget(Type.FlagSet fs) {
        if (fs == null) {
            return null;
        }
        org.babblelang.analysis.model.FlagSetLayout layout = fs.layout();
        if (layout == null) {
            return null;
        }
        TypeDescriptor desc = layout.enumDescriptor();
        String[] names = new String[desc.enumConstants.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = desc.enumConstants.get(i).name();
        }
        return new LoweringTargets.FlagSetTarget(
                desc.id,
                desc.name,
                layout.isWide(),
                layout.isSparse(),
                layout.allMask(),
                layout.ordinalBitsCopy(),
                names);
    }

    private static boolean isGuaranteedJavaThrowable(Type type) {
        if (type == null || type == Type.ERROR || type == Type.NOTHING) {
            return false;
        }
        if (type instanceof Type.TypeVar tv) {
            return tv.bound() != null && isGuaranteedJavaThrowable(tv.bound());
        }
        if (type instanceof Type.JavaInstance ji) {
            return Throwable.class.isAssignableFrom(ji.type());
        }
        if (type instanceof Type.Union u) {
            if (u.members().isEmpty()) {
                return false;
            }
            for (Type m : u.members()) {
                if (!isGuaranteedJavaThrowable(m)) {
                    return false;
                }
            }
            return true;
        }
        if (type instanceof Type.Intersection inter) {
            for (Type m : inter.members()) {
                if (isGuaranteedJavaThrowable(m)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    private void publishMatchTargets(TypedExpr.Match match) {
        if (match.exhaustive()) {
            lowering.markMatchExhaustive(match.nodeId());
            sink.onMatchExhaustive(match.astOrigin());
        }
        for (TypedExpr.TypedMatchArm arm : match.arms()) {
            publishPatternTargets(arm.pattern());
        }
    }

    private void publishPatternTargets(TypedPattern pattern) {
        if (pattern == null) {
            return;
        }
        int pid = pattern.patternId();
        Object origin = pattern.astOrigin();
        switch (pattern) {
            case TypedPattern.Bind b -> {
                if (b.hasExplicitTypeTest()
                        && b.targetType() != null
                        && b.targetType() != Type.ERROR) {
                    LoweringTargets.PatternTypeTarget ptt =
                            buildPatternTypeTarget(b.targetType(), b.builtinName());
                    lowering.setPatternTypeTarget(pid, ptt);
                    sink.onPatternTypeTarget(origin, ptt);
                }
                publishPatternTargets(b.nested());
            }
            case TypedPattern.Value v -> {
                if (v.patternConst() != null) {
                    lowering.setPatternConst(pid, v.patternConst());
                    sink.onPatternConst(origin, v.patternConst());
                }
            }
            case TypedPattern.Range r -> sink.onRangePatternSource(origin, r);
            case TypedPattern.Relational rel -> {
                if (rel.scrutineeKind() != null && rel.scrutineeKind() != PrimitiveKind.NONE) {
                    lowering.setRelationalScrutineeKind(pid, rel.scrutineeKind());
                    sink.onRelationalScrutineeKind(origin, rel.scrutineeKind());
                }
            }
            case TypedPattern.InCollection ic -> {
                if (ic.membershipTarget() != null) {
                    lowering.setPatternMembershipTarget(pid, ic.membershipTarget());
                    sink.onMembershipTarget(origin, ic.membershipTarget());
                }
            }
            case TypedPattern.TypeTest tt -> {
                if (tt.targetType() != null && tt.targetType() != Type.ERROR) {
                    LoweringTargets.PatternTypeTarget ptt =
                            buildPatternTypeTarget(tt.targetType(), tt.builtinName());
                    lowering.setPatternTypeTarget(pid, ptt);
                    sink.onPatternTypeTarget(origin, ptt);
                }
                publishPatternTargets(tt.nested());
            }
            case TypedPattern.RecordDestructure rd -> {
                LoweringTargets.PatternTypeTarget typeTest =
                        buildPatternTypeTarget(rd.targetType(), rd.builtinName());
                if (rd.targetType() != null && rd.targetType() != Type.ERROR) {
                    lowering.setPatternTypeTarget(pid, typeTest);
                    sink.onPatternTypeTarget(origin, typeTest);
                }
                int fieldCount = rd.fields().size();
                String[] fieldNames = new String[fieldCount];
                int[] memberIndices = new int[fieldCount];
                PrimitiveKind[] fieldKinds = new PrimitiveKind[fieldCount];
                String[] fieldNominalDescs = new String[fieldCount];
                if (!rd.isJavaRecord()) {
                    TypeDescriptor node = rd.typeDescriptor();
                    TypedTypeDecl ownerDecl = node != null ? tree.typeDeclByNodeId(node.id) : null;
                    for (int i = 0; i < fieldCount; i++) {
                        TypedPattern.FieldSubPattern f = rd.fields().get(i);
                        String fn = f.fieldName();
                        fieldNames[i] = fn;
                        memberIndices[i] = f.fieldIndex();
                        PrimitiveKind mk = node != null ? node.memberKinds.get(fn) : null;
                        if (mk == null && ownerDecl != null) {
                            for (TypedFieldDecl fd : ownerDecl.fields()) {
                                if (fn.equals(fd.name()) && fd.binding() != null) {
                                    mk = lowering.bindingKind(fd.binding());
                                    break;
                                }
                            }
                        }
                        fieldKinds[i] = mk != null ? mk : PrimitiveKind.NONE;
                        String nom = node != null ? node.memberNominalDescriptors.get(fn) : null;
                        fieldNominalDescs[i] =
                                nom != null
                                        ? nom
                                        : org.babblelang.analysis.model.NominalRefTypes
                                                .primitiveDesc(fieldKinds[i]);
                    }
                } else {
                    List<Method> accessors = rd.javaAccessors();
                    for (int i = 0; i < fieldCount; i++) {
                        TypedPattern.FieldSubPattern f = rd.fields().get(i);
                        fieldNames[i] = f.fieldName();
                        memberIndices[i] = f.fieldIndex();
                        fieldKinds[i] =
                                PrimitiveKind.of(
                                        JavaTypeBridge.fromJava(accessors.get(i).getReturnType()));
                        fieldNominalDescs[i] =
                                org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(
                                        fieldKinds[i]);
                    }
                }
                LoweringTargets.RecordDestructureTarget rdt =
                        new LoweringTargets.RecordDestructureTarget(
                                rd.isJavaRecord(),
                                rd.typeDescriptor() != null ? rd.typeDescriptor().id : null,
                                rd.javaRecordClass(),
                                fieldNames,
                                rd.isJavaRecord() ? null : memberIndices,
                                fieldKinds,
                                rd.javaAccessors().toArray(new Method[0]),
                                typeTest,
                                fieldNominalDescs);
                lowering.setRecordDestructure(pid, rdt);
                sink.onRecordDestructureTarget(origin, rdt);
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    publishPatternTargets(f.pattern());
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                LoweringTargets.PatternTypeTarget typeTest =
                        sd.targetType() != null && sd.targetType() != Type.ERROR
                                ? buildPatternTypeTarget(sd.targetType(), sd.builtinName())
                                : null;
                if (typeTest != null) {
                    lowering.setPatternTypeTarget(pid, typeTest);
                    sink.onPatternTypeTarget(origin, typeTest);
                }
                PrimitiveKind elemKind =
                        (sd.isArray()
                                        && sd.arrayClass() != null
                                        && sd.arrayClass().getComponentType().isPrimitive())
                                ? PrimitiveKind.of(
                                        JavaTypeBridge.fromJava(sd.arrayClass().getComponentType()))
                                : PrimitiveKind.NONE;
                LoweringTargets.SequenceDestructureTarget sdt =
                        new LoweringTargets.SequenceDestructureTarget(
                                sd.isArray(),
                                sd.isTuple(),
                                sd.arrayClass(),
                                elemKind,
                                sd.prefix().size(),
                                sd.hasRest(),
                                typeTest);
                lowering.setSeqDestructure(pid, sdt);
                sink.onSequenceDestructureTarget(origin, sdt);
                for (TypedPattern p : sd.prefix()) {
                    publishPatternTargets(p);
                }
            }
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    publishPatternTargets(alt);
                }
            }
        }
    }

    private static LoweringTargets.PatternTypeTarget buildPatternTypeTarget(
            Type target, String builtin) {
        LoweringTargets.IsTarget isTarget = staticIsTarget(target, true);
        List<LoweringTargets.IsTarget> intersectionTargets =
                (isTarget == null && target instanceof Type.Intersection inter)
                        ? intersectionIsTargets(inter)
                        : List.of();
        return new LoweringTargets.PatternTypeTarget(
                builtin, isTarget, intersectionTargets, descriptor(target));
    }

    private static LoweringTargets.CatchTarget buildCatchTarget(TypedExpr.TypedCatch cc) {
        if (!cc.hasExplicitType()) {
            return new LoweringTargets.CatchTarget(
                    null, List.of("java/lang/Exception"), true, true, false, false, List.of());
        }
        Type target = cc.targetType();
        if (target == null || target == Type.ERROR) {
            return new LoweringTargets.CatchTarget(
                    null, List.of(), false, false, false, false, List.of());
        }
        String desc = descriptor(target);
        List<String> jvmCatchTypes = new ArrayList<>();
        List<LoweringTargets.IsTarget> babbleTargets = new ArrayList<>();
        boolean catchesBabble = false;
        boolean catchesJavaThrowable = false;
        boolean skipsThrownException = false;
        boolean allBabbleStatic = true;
        for (Type m : flattenCatchUnion(target)) {
            if (m instanceof Type.JavaInstance ji) {
                Class<?> cls = ji.type();
                if (JavaTypeBridge.isBytecodeAccessible(cls)) {
                    jvmCatchTypes.add(cls.getName().replace('.', '/'));
                } else {
                    jvmCatchTypes.add("java/lang/Throwable");
                }
                if (cls == Throwable.class
                        || cls == org.babblelang.runtime.jvm.ThrownException.class) {
                    catchesJavaThrowable = true;
                } else if (cls.isAssignableFrom(org.babblelang.runtime.jvm.ThrownException.class)) {
                    skipsThrownException = true;
                }
            } else if (m instanceof Type.Instance inst) {
                catchesBabble = true;
                if (inst.descriptor().isStaticTopLevel()) {
                    babbleTargets.add(
                            new LoweringTargets.IsTarget(
                                    inst.descriptor().id, inst.descriptor().kind));
                } else {
                    allBabbleStatic = false;
                }
            } else if (m instanceof Type.Intersection inter) {
                catchesBabble = true;
                allBabbleStatic = false;
                for (Type im : inter.members()) {
                    if (im instanceof Type.JavaInstance ji
                            && Throwable.class.isAssignableFrom(ji.type())
                            && JavaTypeBridge.isBytecodeAccessible(ji.type())) {
                        jvmCatchTypes.add(ji.type().getName().replace('.', '/'));
                    }
                }
            }
        }
        if (!allBabbleStatic) {
            babbleTargets.clear();
        }
        return new LoweringTargets.CatchTarget(
                desc,
                List.copyOf(jvmCatchTypes),
                catchesBabble,
                false,
                catchesJavaThrowable,
                skipsThrownException,
                List.copyOf(babbleTargets));
    }

    private static List<Type> flattenCatchUnion(Type target) {
        if (target instanceof Type.Union u) {
            List<Type> out = new ArrayList<>();
            for (Type m : u.members()) {
                out.addAll(flattenCatchUnion(m));
            }
            return out;
        }
        return List.of(target);
    }
}
