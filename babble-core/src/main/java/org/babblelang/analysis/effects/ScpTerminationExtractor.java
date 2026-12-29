package org.babblelang.analysis.effects;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.StructuredFlow;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.runtime.jvm.Operators;

/**
 * AST-free Size-Change Termination extractor feeding {@link SizeChangeTermination} over {@link
 * TypedProgramTree} ({@code BIP027-I6}, {@code BIP053-I1}).
 */
final class ScpTerminationExtractor {
    private final TypedEffectContext ctx;

    private ScpTerminationExtractor(TypedEffectContext ctx) {
        this.ctx = ctx;
    }

    static boolean certifyComponentTermination(
            TypedEffectContext ctx, List<Integer> componentCallableIds) {
        return new ScpTerminationExtractor(ctx).certify(componentCallableIds);
    }

    private boolean certify(List<Integer> component) {
        int n = component.size();
        if (n == 0) {
            return true;
        }
        TypedProgramTree tree = ctx.tree();
        Map<Integer, Integer> compIds = new HashMap<>();
        TypedCallable[] fns = new TypedCallable[n];
        int[] arities = new int[n];
        for (int i = 0; i < n; i++) {
            TypedCallable fn = tree.callable(component.get(i));
            if (fn == null || !fn.isFunction() || fn.isInterfaceDefault() || fn.restIndex() >= 0) {
                return false;
            }
            compIds.put(fn.id(), i);
            fns[i] = fn;
            arities[i] = fn.params().size();
        }

        List<SizeChangeTermination.CallGraph> graphs = new ArrayList<>();
        for (int id = 0; id < n; id++) {
            ScpWalker walker = new ScpWalker(fns[id], id, compIds, graphs);
            if (!walker.walkFunction()) {
                return false;
            }
        }
        return SizeChangeTermination.isTerminating(arities, graphs);
    }

    private record ParamDesc(
            int paramIdx, SizeChangeTermination.Relation rel, boolean isInt, boolean isRecord) {}

    private record ScpPathEnv(Map<Integer, Long> lowerBounds, Map<BindingId, ParamDesc> locals) {
        ScpPathEnv copy() {
            return new ScpPathEnv(new HashMap<>(lowerBounds), new HashMap<>(locals));
        }

        ScpPathEnv withLowerBound(int paramIdx, long bound) {
            Long prev = lowerBounds.get(paramIdx);
            if (prev != null && prev >= bound) {
                return this;
            }
            ScpPathEnv next = copy();
            next.lowerBounds.put(paramIdx, bound);
            return next;
        }
    }

    private final class ScpWalker {
        private final TypedCallable owner;
        private final int ownerId;
        private final Map<Integer, Integer> compIds;
        private final List<SizeChangeTermination.CallGraph> outGraphs;
        private final Map<BindingId, Integer> trackedIntParams = new HashMap<>();
        private final Map<BindingId, Integer> trackedRecordParams = new HashMap<>();

        ScpWalker(
                TypedCallable owner,
                int ownerId,
                Map<Integer, Integer> compIds,
                List<SizeChangeTermination.CallGraph> outGraphs) {
            this.owner = owner;
            this.ownerId = ownerId;
            this.compIds = compIds;
            this.outGraphs = outGraphs;
            TypedProgramTree tree = ctx.tree();
            List<TypedParam> params = owner.params();
            for (int i = 0; i < params.size(); i++) {
                TypedParam p = params.get(i);
                BindingId b = p.binding();
                if (b == null) {
                    continue;
                }
                BindingInfo bi = tree.bindingInfo(b);
                if (bi != null && bi.isReassigned()) {
                    continue;
                }
                Type pt = p.type();
                if (isIntegerType(pt)) {
                    trackedIntParams.put(b, i);
                } else if (isRecordType(pt)) {
                    trackedRecordParams.put(b, i);
                }
            }
        }

        boolean walkFunction() {
            ScpPathEnv env = new ScpPathEnv(new HashMap<>(), new HashMap<>());
            for (TypedParam p : owner.params()) {
                if (p.defaultValue() != null && !walkExpr(p.defaultValue(), env)) {
                    return false;
                }
            }
            return walkBlock(owner.body(), env);
        }

        private boolean walkBlock(TypedExpr block, ScpPathEnv env) {
            if (block == null) {
                return true;
            }
            List<TypedExpr> stmts =
                    block instanceof TypedExpr.Block b ? b.statements() : List.of(block);
            ScpPathEnv cur = env.copy();
            for (TypedExpr stmt : stmts) {
                TypedExpr u = unwrapSingleBlock(stmt);
                if (u instanceof TypedExpr.LocalDecl def) {
                    if (def.init() != null && !walkExpr(def.init(), cur)) {
                        return false;
                    }
                    if (def.init() != null && def.binding() != null) {
                        BindingInfo bi = ctx.tree().bindingInfo(def.binding());
                        if (bi == null || !bi.isReassigned()) {
                            ParamDesc desc = describeArg(def.init(), cur);
                            if (desc != null) {
                                cur.locals().put(def.binding(), desc);
                            }
                        }
                    }
                    continue;
                }
                if (u instanceof TypedExpr.If ifExpr) {
                    if (!walkIf(ifExpr, cur)) {
                        return false;
                    }
                    if (ifExpr.elseBranch() == null
                            && StructuredFlow.alwaysExits(ifExpr.thenBranch())) {
                        cur = assume(ifExpr.condition(), false, cur);
                    } else if (ifExpr.elseBranch() != null
                            && !(ifExpr.elseBranch() instanceof TypedExpr.If)
                            && StructuredFlow.alwaysExits(ifExpr.elseBranch())
                            && !StructuredFlow.alwaysExits(ifExpr.thenBranch())) {
                        cur = assume(ifExpr.condition(), true, cur);
                    }
                    continue;
                }
                if (!walkExpr(u, cur)) {
                    return false;
                }
            }
            return true;
        }

        private boolean walkIf(TypedExpr.If ifExpr, ScpPathEnv env) {
            if (!walkExpr(ifExpr.condition(), env)) {
                return false;
            }
            ScpPathEnv thenEnv = assume(ifExpr.condition(), true, env);
            if (!walkBlock(ifExpr.thenBranch(), thenEnv)) {
                return false;
            }
            ScpPathEnv elseEnv = assume(ifExpr.condition(), false, env);
            if (ifExpr.elseBranch() instanceof TypedExpr.If nestedIf) {
                return walkIf(nestedIf, elseEnv);
            }
            if (ifExpr.elseBranch() != null) {
                return walkBlock(ifExpr.elseBranch(), elseEnv);
            }
            return true;
        }

        private boolean walkMatch(TypedExpr.Match m, ScpPathEnv env) {
            if (!walkExpr(m.scrutinee(), env)) {
                return false;
            }
            ParamDesc scrutDesc = describeArg(m.scrutinee(), env);
            ScpPathEnv fallthroughEnv = env;
            for (TypedExpr.TypedMatchArm arm : m.arms()) {
                if (!walkPatternExprs(arm.pattern(), fallthroughEnv)) {
                    return false;
                }
                ScpPathEnv armEnv = bindPatternScp(arm.pattern(), scrutDesc, fallthroughEnv.copy());
                if (arm.guard() != null) {
                    if (!walkExpr(arm.guard(), armEnv)) {
                        return false;
                    }
                    armEnv = assume(arm.guard(), true, armEnv);
                }
                if (!walkBlock(arm.body(), armEnv)) {
                    return false;
                }
                if (arm.guard() == null
                        && scrutDesc != null
                        && scrutDesc.isInt()
                        && scrutDesc.rel() == SizeChangeTermination.Relation.SAME) {
                    fallthroughEnv =
                            refineFallthroughFromPattern(
                                    arm.pattern(), scrutDesc.paramIdx(), fallthroughEnv);
                }
            }
            if (m.elseArm() != null) {
                ScpPathEnv elseEnv = fallthroughEnv.copy();
                if (m.elseArm().binding() != null && scrutDesc != null) {
                    elseEnv.locals().put(m.elseArm().binding(), scrutDesc);
                }
                if (!walkBlock(m.elseArm().body(), elseEnv)) {
                    return false;
                }
            }
            return true;
        }

        private boolean walkPatternExprs(TypedPattern pat, ScpPathEnv env) {
            boolean[] ok = {true};
            TypedTreeWalk.forEachPatternExpr(
                    pat,
                    e -> {
                        if (ok[0] && !isWildcardVarRef(e) && !walkExpr(e, env)) {
                            ok[0] = false;
                        }
                    });
            return ok[0];
        }

        private static boolean isWildcardVarRef(TypedExpr expr) {
            return expr instanceof TypedExpr.VarRef vr && "_".equals(vr.name());
        }

        private ScpPathEnv bindPatternScp(TypedPattern pat, ParamDesc targetDesc, ScpPathEnv env) {
            if (pat == null || pat instanceof TypedPattern.Or) {
                return env;
            }
            if (pat instanceof TypedPattern.Bind bp) {
                if (bp.binding() != null && targetDesc != null) {
                    env.locals().put(bp.binding(), targetDesc);
                }
                return env;
            }
            if (pat instanceof TypedPattern.RecordDestructure rd) {
                if (rd.wholeBinding() != null && targetDesc != null) {
                    env.locals().put(rd.wholeBinding(), targetDesc);
                }
                if (rd.typeDescriptor() != null && targetDesc != null && targetDesc.isRecord()) {
                    for (TypedPattern.FieldSubPattern f : rd.fields()) {
                        ParamDesc fieldDesc =
                                new ParamDesc(
                                        targetDesc.paramIdx(),
                                        SizeChangeTermination.Relation.DOWN,
                                        isIntegerType(f.fieldType()),
                                        isRecordType(f.fieldType()));
                        env = bindPatternScp(f.pattern(), fieldDesc, env);
                    }
                }
                return env;
            }
            if (pat instanceof TypedPattern.SeqDestructure sd) {
                if (sd.wholeBinding() != null && targetDesc != null) {
                    env.locals().put(sd.wholeBinding(), targetDesc);
                }
                return env;
            }
            if (pat instanceof TypedPattern.Relational rp
                    && targetDesc != null
                    && targetDesc.isInt()
                    && targetDesc.rel() == SizeChangeTermination.Relation.SAME) {
                Long c = evalIntConst(rp.rhs());
                if (c != null) {
                    return refineBound(env, targetDesc.paramIdx(), rp.op(), c);
                }
            }
            if (pat instanceof TypedPattern.Range rng
                    && targetDesc != null
                    && targetDesc.isInt()
                    && targetDesc.rel() == SizeChangeTermination.Relation.SAME) {
                Long lo = evalIntConst(rng.low());
                if (lo != null) {
                    return refineBound(env, targetDesc.paramIdx(), ">=", lo);
                }
            }
            if (pat instanceof TypedPattern.Value vp
                    && targetDesc != null
                    && targetDesc.isInt()
                    && targetDesc.rel() == SizeChangeTermination.Relation.SAME) {
                Long c = evalIntConst(vp.expr());
                if (c != null) {
                    return refineBound(env, targetDesc.paramIdx(), "==", c);
                }
            }
            return env;
        }

        private ScpPathEnv refineFallthroughFromPattern(
                TypedPattern pat, int paramIdx, ScpPathEnv env) {
            if (pat instanceof TypedPattern.Relational rp) {
                Long c = evalIntConst(rp.rhs());
                String neg = AlgebraicVerifier.negateComparisonOp(rp.op());
                if (c != null && neg != null) {
                    return refineBound(env, paramIdx, neg, c);
                }
            } else if (pat instanceof TypedPattern.Value vp) {
                Long c = evalIntConst(vp.expr());
                if (c != null) {
                    return refineBound(env, paramIdx, "!=", c);
                }
            }
            return env;
        }

        private boolean walkExpr(TypedExpr raw, ScpPathEnv env) {
            if (raw == null) {
                return true;
            }
            if (raw instanceof TypedExpr.Widen w) {
                return walkExpr(w.expr(), env);
            }
            TypedExpr expr = unwrapSingleBlock(raw);
            return switch (expr) {
                case TypedExpr.Block b -> walkBlock(b, env);
                case TypedExpr.Forever ignored -> false;
                case TypedExpr.Literally lit -> walkExpr(lit.body(), env);
                case TypedExpr.RecurseRef ignored -> false;
                case TypedExpr.Lambda lam -> !callableReferencesComponent(lam.callableId());
                case TypedExpr.TypeDeclExpr td -> !typeDeclReferencesComponent(td.typeDeclId());
                case TypedExpr.BabbleEnumConstRef er ->
                        er.receiver() == null || walkExpr(er.receiver(), env);
                case TypedExpr.If ifExpr -> walkIf(ifExpr, env);
                case TypedExpr.NullCoalesce nc ->
                        walkExpr(nc.left(), env) && walkExpr(nc.right(), env);
                case TypedExpr.Match m -> walkMatch(m, env);
                case TypedExpr.BooleanOp bo ->
                        walkExpr(bo.left(), env)
                                && walkExpr(bo.right(), assume(bo.left(), bo.isAnd(), env));
                case TypedExpr.CallBabble cb -> walkCallBabble(cb, env);
                case TypedExpr.CallMethod cm -> walkCallMethod(cm, env);
                case TypedExpr.InvokeValue iv ->
                        // string(x) calls x.toString, as "" + x does (BIP032).
                        !(iv.calleeExpr() instanceof TypedExpr.CoreTypeRef ctr
                                        && "string".equals(ctr.name())
                                        && iv.args().stream()
                                                .anyMatch(a ->
                                                        a.expr() != null
                                                                && typeToStringInComponent(
                                                                        a.expr().type())))
                                && walkInvokeValue(iv, env);
                case TypedExpr.CallJava cj -> walkGenericCall(cj.receiver(), cj.args(), env);
                case TypedExpr.CallCollection cc -> walkGenericCall(cc.receiver(), cc.args(), env);
                case TypedExpr.CallSuper cs -> walkGenericCall(cs.superRef(), cs.args(), env);
                case TypedExpr.NewBabble nb -> walkGenericCall(nb.classExpr(), nb.args(), env);
                case TypedExpr.VarRef vr -> !varRefTargetsComponent(vr);
                case TypedExpr.FieldRead fr ->
                        walkExpr(fr.receiver(), env) && !typeReachesComponent(fr.type());
                case TypedExpr.BoundMethod bm ->
                        walkExpr(bm.receiver(), env)
                                && !(bm.targetCallableId() > 0
                                        && compIds.containsKey(bm.targetCallableId()))
                                && !typeReachesComponent(bm.type());
                case TypedExpr.UnaryOp un -> {
                    if (!walkExpr(un.operand(), env)) {
                        yield false;
                    }
                    if (un.op() == TypedExpr.UnaryKind.NEGATE) {
                        yield !typeOperatorMethodInComponent(un.operand().type(), Operators.NEGATE);
                    }
                    if (un.op() == TypedExpr.UnaryKind.BIT_NOT) {
                        yield !typeOperatorMethodInComponent(
                                un.operand().type(), Operators.BIT_NOT);
                    }
                    yield true;
                }
                case TypedExpr.Assign assign -> {
                    if (!checkCompoundAssign(
                            assign.compoundOp(),
                            EffectCallGraph.compoundAssignLhsType(ctx, assign),
                            assign.rhs().type(),
                            assign.type())) {
                        yield false;
                    }
                    yield walkExpr(assign.rhs(), env);
                }
                case TypedExpr.FieldWrite fw -> {
                    if (!checkCompoundAssign(
                            fw.compoundOp(),
                            EffectCallGraph.compoundFieldWriteLhsType(ctx, fw),
                            fw.rhs().type(),
                            fw.type())) {
                        yield false;
                    }
                    yield walkExpr(fw.receiver(), env) && walkExpr(fw.rhs(), env);
                }
                case TypedExpr.IndexWrite iw -> {
                    if (!checkCompoundAssign(
                            iw.compoundOp(), iw.elemType(), iw.rhs().type(), iw.type())) {
                        yield false;
                    }
                    if (!walkExpr(iw.receiver(), env)) {
                        yield false;
                    }
                    for (TypedExpr idx : iw.indices()) {
                        if (!walkExpr(idx, env)) {
                            yield false;
                        }
                    }
                    yield walkExpr(iw.rhs(), env);
                }
                case TypedExpr.BinaryOp bin -> {
                    if (!walkExpr(bin.left(), env) || !walkExpr(bin.right(), env)) {
                        yield false;
                    }
                    String op = bin.op();
                    if ("+".equals(op) && bin.type() == Type.STRING) {
                        if (typeToStringInComponent(bin.left().type())
                                || typeToStringInComponent(bin.right().type())) {
                            yield false;
                        }
                    }
                    String opMethod = Operators.method(op);
                    if (opMethod != null
                            && typeOperatorMethodInComponent(bin.left().type(), opMethod)) {
                        yield false;
                    }
                    yield true;
                }
                default -> {
                    boolean[] ok = {true};
                    TypedTreeWalk.forEachChild(
                            expr,
                            child -> {
                                if (ok[0] && !walkExpr(child, env)) {
                                    ok[0] = false;
                                }
                            });
                    yield ok[0];
                }
            };
        }

        private boolean checkCompoundAssign(
                String baseOp, Type lhsType, Type rhsType, Type resType) {
            if (baseOp == null) {
                return true;
            }
            if ("+".equals(baseOp)
                    && (resType == Type.STRING || lhsType == Type.STRING || resType == Type.ANY)
                    && (typeToStringInComponent(lhsType) || typeToStringInComponent(rhsType))) {
                return false;
            }
            String opMethod = Operators.method(baseOp);
            return opMethod == null
                    || (!typeOperatorMethodInComponent(lhsType, opMethod)
                            && !typeOperatorMethodInComponent(resType, opMethod));
        }

        private boolean walkGenericCall(
                TypedExpr recv, List<TypedExpr.CallArg> args, ScpPathEnv env) {
            for (TypedExpr.CallArg ap : args) {
                if (!walkExpr(ap.expr(), env)) {
                    return false;
                }
            }
            return recv == null || walkExpr(recv, env);
        }

        private boolean walkCallBabble(TypedExpr.CallBabble cb, ScpPathEnv env) {
            for (TypedExpr.CallArg ap : cb.args()) {
                if (!walkExpr(ap.expr(), env)) {
                    return false;
                }
            }
            TypedExpr callee = unwrapCallee(cb.calleeExpr());
            if (callee instanceof TypedExpr.RecurseRef) {
                return recordDirectCall(owner, ownerId, cb.args(), env);
            }
            int targetCid = cb.targetCallableId();
            if (targetCid > 0 && compIds.containsKey(targetCid)) {
                TypedCallable targetFn = ctx.tree().callable(targetCid);
                if (targetFn != null) {
                    return recordDirectCall(targetFn, compIds.get(targetCid), cb.args(), env);
                }
            }
            if (cb.calleeExpr() != null && !walkExpr(cb.calleeExpr(), env)) {
                return false;
            }
            return cb.calleeExpr() == null || !typeReachesComponent(cb.calleeExpr().type());
        }

        private boolean walkCallMethod(TypedExpr.CallMethod cm, ScpPathEnv env) {
            for (TypedExpr.CallArg ap : cm.args()) {
                if (!walkExpr(ap.expr(), env)) {
                    return false;
                }
            }
            if (!walkExpr(cm.receiver(), env)) {
                return false;
            }
            if (unwrapSingleBlock(cm.receiver()) instanceof TypedExpr.ThisRef
                    && cm.ownerType() != null
                    && !cm.ownerType().isInterface()
                    && cm.targetCallableId() > 0
                    && compIds.containsKey(cm.targetCallableId())) {
                TypedCallable targetFn = ctx.tree().callable(cm.targetCallableId());
                if (targetFn != null) {
                    return recordDirectCall(
                            targetFn, compIds.get(cm.targetCallableId()), cm.args(), env);
                }
            }
            if (cm.targetCallableId() > 0 && compIds.containsKey(cm.targetCallableId())) {
                return false;
            }
            return true;
        }

        private boolean walkInvokeValue(TypedExpr.InvokeValue iv, ScpPathEnv env) {
            for (TypedExpr.CallArg ap : iv.args()) {
                if (!walkExpr(ap.expr(), env)) {
                    return false;
                }
            }
            TypedExpr callee = unwrapCallee(iv.calleeExpr());
            if (callee instanceof TypedExpr.RecurseRef) {
                return recordDirectCall(owner, ownerId, iv.args(), env);
            }
            if (callee instanceof TypedExpr.VarRef vr && vr.binding() != null) {
                int bound = ctx.tree().boundCallableId(vr.binding());
                if (bound > 0 && compIds.containsKey(bound)) {
                    TypedCallable targetFn = ctx.tree().callable(bound);
                    if (targetFn != null) {
                        return recordDirectCall(targetFn, compIds.get(bound), iv.args(), env);
                    }
                }
            }
            if (!walkExpr(iv.calleeExpr(), env)) {
                return false;
            }
            return !typeReachesComponent(iv.calleeExpr().type());
        }

        private TypedExpr unwrapCallee(TypedExpr expr) {
            TypedExpr u = unwrapSingleBlock(expr);
            if (u instanceof TypedExpr.TypeApplyExpr ta) {
                return unwrapSingleBlock(ta.target());
            }
            return u;
        }

        private boolean recordDirectCall(
                TypedCallable targetFn,
                int targetId,
                List<TypedExpr.CallArg> callArgs,
                ScpPathEnv env) {
            for (TypedExpr.CallArg ap : callArgs) {
                if (ap.isSpread()) {
                    return false;
                }
            }
            List<TypedParam> targetParams = targetFn.params();
            List<SizeChangeTermination.Edge> edges = new ArrayList<>();
            int positionalIdx = 0;
            for (TypedExpr.CallArg ap : callArgs) {
                int dstIdx;
                if (ap.namedParam() != null) {
                    dstIdx = -1;
                    for (int i = 0; i < targetParams.size(); i++) {
                        if (targetParams.get(i).name().equals(ap.namedParam())) {
                            dstIdx = i;
                            break;
                        }
                    }
                } else {
                    dstIdx = positionalIdx++;
                }
                if (dstIdx < 0 || dstIdx >= targetParams.size()) {
                    continue;
                }
                ParamDesc desc = describeArg(ap.expr(), env);
                if (desc != null) {
                    edges.add(new SizeChangeTermination.Edge(desc.paramIdx(), dstIdx, desc.rel()));
                }
            }
            outGraphs.add(SizeChangeTermination.CallGraph.of(ownerId, targetId, edges));
            return true;
        }

        private ParamDesc describeArg(TypedExpr raw, ScpPathEnv env) {
            if (raw == null) {
                return null;
            }
            if (raw instanceof TypedExpr.Widen w) {
                return describeArg(w.expr(), env);
            }
            TypedExpr expr = unwrapSingleBlock(raw);
            if (expr instanceof TypedExpr.VarRef vr && vr.binding() != null) {
                ParamDesc local = env.locals().get(vr.binding());
                if (local != null) {
                    return local;
                }
                Integer intIdx = trackedIntParams.get(vr.binding());
                if (intIdx != null) {
                    return new ParamDesc(intIdx, SizeChangeTermination.Relation.SAME, true, false);
                }
                Integer recIdx = trackedRecordParams.get(vr.binding());
                if (recIdx != null) {
                    return new ParamDesc(recIdx, SizeChangeTermination.Relation.SAME, false, true);
                }
                return null;
            }
            if (expr instanceof TypedExpr.FieldRead fr) {
                ParamDesc base = describeArg(fr.receiver(), env);
                if (base != null && base.isRecord() && fr.isRecordField()) {
                    return new ParamDesc(
                            base.paramIdx(),
                            SizeChangeTermination.Relation.DOWN,
                            isIntegerType(fr.type()),
                            isRecordType(fr.type()));
                }
                return null;
            }
            if (expr instanceof TypedExpr.BinaryOp bin) {
                String op = bin.op();
                if ("-".equals(op) || "+".equals(op)) {
                    ParamDesc left = describeArg(bin.left(), env);
                    if (left != null
                            && left.isInt()
                            && left.rel() == SizeChangeTermination.Relation.SAME) {
                        Long lb = env.lowerBounds().get(left.paramIdx());
                        if (lb != null && lb >= 0) {
                            Long c = evalIntConst(bin.right());
                            if (c != null) {
                                long delta = "-".equals(op) ? c : -c;
                                if (delta >= 1 && delta <= Integer.MAX_VALUE) {
                                    return new ParamDesc(
                                            left.paramIdx(),
                                            SizeChangeTermination.Relation.DOWN,
                                            true,
                                            false);
                                }
                                if (delta == 0) {
                                    return left;
                                }
                            } else if ("-".equals(op)) {
                                ParamDesc right = describeArg(bin.right(), env);
                                if (right != null
                                        && right.isInt()
                                        && right.rel() == SizeChangeTermination.Relation.SAME) {
                                    Long rlb = env.lowerBounds().get(right.paramIdx());
                                    if (rlb != null && rlb >= 1) {
                                        return new ParamDesc(
                                                left.paramIdx(),
                                                SizeChangeTermination.Relation.DOWN,
                                                true,
                                                false);
                                    }
                                }
                            }
                        }
                    }
                }
                return null;
            }
            if (expr instanceof TypedExpr.InvokeValue iv
                    && iv.calleeExpr() instanceof TypedExpr.CoreTypeRef ctr
                    && ctr.refKind() == TypedExpr.CoreRefKind.SCALAR
                    && iv.args().size() == 1
                    && (Type.unrefined(iv.type()) == Type.INT
                            || Type.unrefined(iv.type()) == Type.LONG)) {
                TypedExpr inner = unwrapSingleBlock(iv.args().get(0).expr());
                if (inner instanceof TypedExpr.BinaryOp bin && "/".equals(bin.op())) {
                    return describeDivDecrease(bin.left(), bin.right(), env, true);
                }
            }
            if (expr instanceof TypedExpr.CallJava cj) {
                Method rm = cj.member().method();
                if (rm != null && rm.getDeclaringClass() == Math.class && cj.args().size() == 2) {
                    if ("floorDiv".equals(rm.getName())) {
                        return describeDivDecrease(
                                cj.args().get(0).expr(), cj.args().get(1).expr(), env, false);
                    }
                    if ("floorMod".equals(rm.getName())) {
                        ParamDesc mod = describeArg(cj.args().get(1).expr(), env);
                        if (mod != null
                                && mod.isInt()
                                && mod.rel() == SizeChangeTermination.Relation.SAME) {
                            Long lb = env.lowerBounds().get(mod.paramIdx());
                            if (lb != null && lb >= 1) {
                                return new ParamDesc(
                                        mod.paramIdx(),
                                        SizeChangeTermination.Relation.DOWN,
                                        true,
                                        false);
                            }
                        }
                    }
                }
            }
            return null;
        }

        private ParamDesc describeDivDecrease(
                TypedExpr numExpr, TypedExpr denExpr, ScpPathEnv env, boolean floatDiv) {
            ParamDesc num = describeArg(numExpr, env);
            Long denom = evalIntConst(denExpr);
            if (num == null
                    || !num.isInt()
                    || num.rel() != SizeChangeTermination.Relation.SAME
                    || denom == null) {
                return null;
            }
            Long lb = env.lowerBounds().get(num.paramIdx());
            if (lb == null || lb < 0) {
                return null;
            }
            if (denom >= 2 && lb >= 1) {
                return new ParamDesc(
                        num.paramIdx(), SizeChangeTermination.Relation.DOWN, true, false);
            }
            if (denom >= 1 && (!floatDiv || Type.unrefined(numExpr.type()) != Type.LONG)) {
                return num;
            }
            return null;
        }

        private ScpPathEnv assume(TypedExpr raw, boolean truth, ScpPathEnv env) {
            if (raw == null) {
                return env;
            }
            TypedExpr cond = unwrapSingleBlock(raw);
            if (cond instanceof TypedExpr.UnaryOp un && un.op() == TypedExpr.UnaryKind.NOT) {
                return assume(un.operand(), !truth, env);
            }
            if (cond instanceof TypedExpr.BooleanOp bo) {
                if (bo.isAnd() && truth) {
                    return assume(bo.right(), true, assume(bo.left(), true, env));
                }
                if (!bo.isAnd() && !truth) {
                    return assume(bo.right(), false, assume(bo.left(), false, env));
                }
                return env;
            }
            if (cond instanceof TypedExpr.BinaryOp bin) {
                String op = bin.op();
                if (!truth) {
                    op = AlgebraicVerifier.negateComparisonOp(op);
                    if (op == null) {
                        return env;
                    }
                }
                ParamDesc lp = describeArg(bin.left(), env);
                ParamDesc rp = describeArg(bin.right(), env);
                Long lc = evalIntConst(bin.left());
                Long rc = evalIntConst(bin.right());
                if (lp != null
                        && lp.isInt()
                        && lp.rel() == SizeChangeTermination.Relation.SAME
                        && rc != null) {
                    return refineBound(env, lp.paramIdx(), op, rc);
                }
                if (rp != null
                        && rp.isInt()
                        && rp.rel() == SizeChangeTermination.Relation.SAME
                        && lc != null) {
                    String flipped = AlgebraicVerifier.flipComparisonOp(op);
                    if (flipped != null) {
                        return refineBound(env, rp.paramIdx(), flipped, lc);
                    }
                }
                if (lp != null
                        && lp.isInt()
                        && lp.rel() == SizeChangeTermination.Relation.SAME
                        && rp != null
                        && rp.isInt()
                        && rp.rel() == SizeChangeTermination.Relation.SAME) {
                    Long rlb = env.lowerBounds().get(rp.paramIdx());
                    if (rlb != null) {
                        if (">".equals(op) && rlb < Long.MAX_VALUE) {
                            return env.withLowerBound(lp.paramIdx(), rlb + 1);
                        }
                        if (">=".equals(op)) {
                            return env.withLowerBound(lp.paramIdx(), rlb);
                        }
                    }
                    Long llb = env.lowerBounds().get(lp.paramIdx());
                    if (llb != null) {
                        if ("<".equals(op) && llb < Long.MAX_VALUE) {
                            return env.withLowerBound(rp.paramIdx(), llb + 1);
                        }
                        if ("<=".equals(op)) {
                            return env.withLowerBound(rp.paramIdx(), llb);
                        }
                    }
                }
            }
            return env;
        }

        private ScpPathEnv refineBound(ScpPathEnv env, int paramIdx, String op, long c) {
            return switch (op) {
                case ">" -> c < Long.MAX_VALUE ? env.withLowerBound(paramIdx, c + 1) : env;
                case ">=", "==" -> env.withLowerBound(paramIdx, c);
                case "!=" -> {
                    Long cur = env.lowerBounds().get(paramIdx);
                    yield (cur != null && cur == c && c < Long.MAX_VALUE)
                            ? env.withLowerBound(paramIdx, c + 1)
                            : env;
                }
                default -> env;
            };
        }

        private boolean varRefTargetsComponent(TypedExpr.VarRef vr) {
            if (vr.binding() != null) {
                int bound = ctx.tree().boundCallableId(vr.binding());
                if (bound > 0 && compIds.containsKey(bound)) {
                    return true;
                }
            }
            return typeReachesComponent(vr.type());
        }

        private boolean typeReachesComponent(Type type) {
            if (type == null) {
                return false;
            }
            for (Type m : Type.membersOf(type)) {
                if (m instanceof FunctionType fn) {
                    int cid = ctx.callableIdOf(fn);
                    if (cid > 0 && compIds.containsKey(cid)) {
                        return true;
                    }
                } else if (m instanceof Type.Overloaded ov) {
                    for (FunctionType fn : ov.alternatives()) {
                        int cid = ctx.callableIdOf(fn);
                        if (cid > 0 && compIds.containsKey(cid)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private boolean typeOperatorMethodInComponent(Type type, String methodName) {
            Set<Integer> hit = new HashSet<>();
            EffectCallGraph.addOperatorTargets(ctx, type, methodName, compIds.keySet(), hit);
            return !hit.isEmpty();
        }

        private boolean typeToStringInComponent(Type type) {
            Set<Integer> hit = new HashSet<>();
            EffectCallGraph.addToStringTargets(ctx, type, compIds.keySet(), hit);
            return !hit.isEmpty();
        }

        private boolean callableReferencesComponent(int callableId) {
            TypedCallable c = ctx.tree().callable(callableId);
            if (c == null) {
                return false;
            }
            for (TypedParam p : c.params()) {
                if (exprReferencesComponent(p.defaultValue())) {
                    return true;
                }
            }
            return exprReferencesComponent(c.body());
        }

        private boolean typeDeclReferencesComponent(int typeDeclId) {
            TypedTypeDecl decl = ctx.tree().typeDecl(typeDeclId);
            if (decl == null) {
                return false;
            }
            for (TypedFieldDecl f : decl.fields()) {
                if (exprReferencesComponent(f.initializer())) {
                    return true;
                }
            }
            for (TypedCallable m : decl.methods()) {
                if (callableReferencesComponent(m.id())) {
                    return true;
                }
            }
            for (TypedCallable init : decl.inits()) {
                if (callableReferencesComponent(init.id())) {
                    return true;
                }
            }
            for (TypedTypeDecl.TypedEnumConstant ec : decl.enumConstants()) {
                if (exprReferencesComponent(ec.initExpr())) {
                    return true;
                }
            }
            for (TypedExpr st : decl.staticStatements()) {
                if (exprReferencesComponent(st)) {
                    return true;
                }
            }
            return false;
        }

        private boolean exprReferencesComponent(TypedExpr expr) {
            if (expr == null) {
                return false;
            }
            if (expr instanceof TypedExpr.RecurseRef) {
                return true;
            }
            if (expr instanceof TypedExpr.VarRef vr && varRefTargetsComponent(vr)) {
                return true;
            }
            if (expr instanceof TypedExpr.BoundMethod bm
                    && ((bm.targetCallableId() > 0 && compIds.containsKey(bm.targetCallableId()))
                            || typeReachesComponent(bm.type()))) {
                return true;
            }
            if (expr instanceof TypedExpr.CallBabble cb
                    && cb.targetCallableId() > 0
                    && compIds.containsKey(cb.targetCallableId())) {
                return true;
            }
            if (expr instanceof TypedExpr.CallMethod cm
                    && cm.targetCallableId() > 0
                    && compIds.containsKey(cm.targetCallableId())) {
                return true;
            }
            if (expr instanceof TypedExpr.Lambda lam
                    && callableReferencesComponent(lam.callableId())) {
                return true;
            }
            if (expr instanceof TypedExpr.TypeDeclExpr td
                    && typeDeclReferencesComponent(td.typeDeclId())) {
                return true;
            }
            boolean[] found = {false};
            TypedTreeWalk.forEachChild(
                    expr,
                    child -> {
                        if (!found[0] && exprReferencesComponent(child)) {
                            found[0] = true;
                        }
                    });
            return found[0];
        }
    }

    private static boolean isIntegerType(Type t) {
        t = Type.unrefined(t);
        return t == Type.BYTE || t == Type.SHORT || t == Type.INT || t == Type.LONG;
    }

    private static boolean isRecordType(Type t) {
        if (t == null || t == Type.ERROR || t == Type.NOTHING) {
            return false;
        }
        Type unwrapped = Type.withoutNull(t);
        if (unwrapped == Type.NOTHING) {
            return false;
        }
        boolean hasRecord = false;
        for (Type m : Type.membersOf(unwrapped)) {
            if (Type.isRecord(m)) {
                hasRecord = true;
            } else if (!Type.isCoreScalar(m) && m != Type.STRING) {
                return false;
            }
        }
        return hasRecord;
    }

    private static Long evalIntConst(TypedExpr raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof TypedExpr.Widen w) {
            return evalIntConst(w.expr());
        }
        TypedExpr e = StructuredFlow.unwrapTransparent(raw);
        if (e instanceof TypedExpr.UnaryOp un && un.op() == TypedExpr.UnaryKind.NEGATE) {
            Long sub = evalIntConst(un.operand());
            if (sub == null) {
                return null;
            }
            if (Type.unrefined(e.type()) == Type.INT) {
                return (long) (-(int) sub.longValue());
            }
            return sub != Long.MIN_VALUE ? -sub : null;
        }
        if (e instanceof TypedExpr.UnaryOp un && un.op() == TypedExpr.UnaryKind.BIT_NOT) {
            Long sub = evalIntConst(un.operand());
            return sub != null ? ~sub : null;
        }
        if (e instanceof TypedExpr.Literal lit
                && (lit.kind() == TypedExpr.LiteralKind.INT
                        || lit.kind() == TypedExpr.LiteralKind.LONG
                        || lit.kind() == TypedExpr.LiteralKind.SHORT
                        || lit.kind() == TypedExpr.LiteralKind.BYTE)
                && lit.value() instanceof Number n) {
            return n.longValue();
        }
        return null;
    }

    private static TypedExpr unwrapSingleBlock(TypedExpr expr) {
        return StructuredFlow.unwrapTransparent(expr);
    }
}
