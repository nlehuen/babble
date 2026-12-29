package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.Coercion;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OpenCollectionCapRules;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;

/**
 * L-value resolution, direct assignment, and compound-assignment typing extracted from {@link
 * ExpressionTyper} ({@code BIP098-D4}).
 */
final class AssignTyper {
    private AssignTyper() {}

    private sealed interface LValue {
        record Local(AstNode declaration, Type declaredType, Type currentType, boolean inferred)
                implements LValue {}

        record Member(
                AstExpr.Def declaration, Type declaredType, Type currentType, boolean inferred)
                implements LValue {}

        record JavaField(JavaTypeBridge.AssignedField field, Type declaredType, Type currentType)
                implements LValue {}

        record Indexed(Type elemType) implements LValue {}

        record Implicit(Type currentType) implements LValue {}
    }

    private static LValue resolveLValue(
            TypeChecker checker, AstExpr.Assign ctx, boolean readCurrent) {
        ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(ctx);
        if (idxTarget != null) {
            Type receiver = checker.synth(idxTarget.receiver(), TypeChecker.Role.SELECTOR_RECEIVER);
            if (Type.isUnresolved(receiver)) {
                for (AstExpr ix : idxTarget.indices()) {
                    checker.check(ix, Type.INT);
                }
                return new LValue.Implicit(Type.ERROR);
            }
            OpenCollectionCapRules.MissingMutConversion roSet =
                    OpenCollectionCapRules.checkDirectChangingCall(receiver, "set");
            if (roSet != null) {
                for (AstExpr ix : idxTarget.indices()) {
                    checker.check(ix, Type.INT);
                }
                checker.warn(roSet.formatMethodCallError("set"), ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            if (receiver instanceof Type.Array arr) {
                if (!ArraySliceCallTyping.checkIndexedLValue(
                        checker, true, arr.shape(), idxTarget.indices(), ctx.lhs())) {
                    return new LValue.Implicit(Type.ERROR);
                }
                return new LValue.Indexed(arr.element());
            }
            if (receiver instanceof Type.Slice sl) {
                if (!ArraySliceCallTyping.checkIndexedLValue(
                        checker, false, sl.shape(), idxTarget.indices(), ctx.lhs())) {
                    return new LValue.Implicit(Type.ERROR);
                }
                return new LValue.Indexed(sl.element());
            }
            if (receiver instanceof Type.Tensor) {
                for (AstExpr ix : idxTarget.indices()) {
                    checker.check(ix, Type.INT);
                }
                checker.warn(
                        "Cannot assign to .at() on immutable "
                                + receiver
                                + " (use mut array or mut slice)",
                        ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            for (AstExpr ix : idxTarget.indices()) {
                Type idxType = checker.check(ix, Type.INT);
                checker.subsumes(ix, idxType, Type.INT);
            }
            if (idxTarget.indices().size() == 1) {
                if (receiver instanceof JavaInstanceType ji
                        && List.class.isAssignableFrom(ji.type())) {
                    Type elem =
                            ji.typeArguments().isEmpty()
                                    ? Type.NULLABLE_ANY
                                    : ji.typeArguments().get(0);
                    return new LValue.Indexed(elem);
                }
                if (receiver instanceof InstanceType
                        && checker.algebra.projectToJava(receiver, List.class)
                                instanceof JavaInstanceType projList) {
                    Type elem =
                            projList.typeArguments().isEmpty()
                                    ? Type.NULLABLE_ANY
                                    : projList.typeArguments().get(0);
                    return new LValue.Indexed(elem);
                }
            }
            checker.warn("Cannot assign to .at() on " + receiver, ctx.lhs());
            return new LValue.Implicit(Type.ERROR);
        }
        String name = ScopeAnalysis.assignName(ctx);
        AstExpr receiverExpr = ScopeAnalysis.assignReceiver(ctx);
        if (receiverExpr == null) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(ctx);
            Object resolved = TypeChecker.resolveName(ctx, name, scope);
            if (resolved instanceof AstNode declaration) {
                Type current = Type.ERROR;
                if (readCurrent) {
                    Type narrowed = checker.narrowing.narrowedType(declaration);
                    current = narrowed != null ? narrowed : checker.typeOfDeclaration(declaration);
                }
                Type declared =
                        ScopeAnalysis.isParamDecl(declaration)
                                ? checker.typeOfDeclaration(declaration)
                                : checker.annotator.declaredType(declaration);
                return new LValue.Local(declaration, declared, current, declared == null);
            }
            if (checker.resolveBabbleAxiomNode(name, scope) != null) {
                checker.warn("Cannot assign to axiom: " + name, ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            if (("wasm".equals(name) && checker.resolveWasmNamespace(scope) != null)
                    || checker.operators.implicitType(name) != null) {
                checker.warn("Cannot assign to def: " + name, ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            if (checker.isHostBinding(name)) {
                checker.warn("Cannot assign to host binding: " + name, ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            TypeVar dimVar = checker.annotator.resolveTypeVar(name, ctx.lhs(), scope);
            if (dimVar != null && dimVar.isDim()) {
                checker.warn("Cannot reassign dim parameter: " + name, ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            checker.warn("No such name: " + name, ctx.lhs());
            return new LValue.Implicit(Type.ERROR);
        }
        Type receiver = checker.synth(receiverExpr, TypeChecker.Role.SELECTOR_RECEIVER);
        Object field = JavaTypeBridge.assignedField(receiver, name);
        if (field instanceof String error) {
            checker.warn(error, ctx);
        } else if (field instanceof JavaTypeBridge.AssignedField assigned) {
            Type declared = assigned.type(receiver, false, checker.algebra);
            Type current = readCurrent ? assigned.type(receiver, true, checker.algebra) : declared;
            return new LValue.JavaField(assigned, declared, current);
        }
        boolean own = receiverExpr instanceof AstExpr.This;
        Type declared = checker.members.assignedMemberType(receiver, name, own, ctx);
        TypeDescriptor.Member member = MemberTypes.assignedBabbleMember(receiver, name, own);
        TypeNode.Member astMember = checker.pass.memberNode(member);
        if (astMember != null && astMember.function != null && checker.inFile(astMember.function)) {
            checker.walk.nextEscapingTargets.add(astMember.function);
        }
        TypeDescriptor ownerDesc =
                receiver instanceof InstanceType inst
                        ? inst.descriptor()
                        : (receiver instanceof Type.ClassValue cv ? cv.descriptor() : null);
        Type current = Type.ERROR;
        if (readCurrent) {
            if (declared != null) {
                current = declared;
            } else if (member != null) {
                current =
                        receiver instanceof InstanceType inst
                                ? checker.algebra.substitute(
                                        checker.memberType(ownerDesc, member),
                                        checker.algebra.instanceEnv(inst))
                                : checker.memberType(ownerDesc, member);
            }
        }
        if (declared == null
                && member != null
                && !member.hasFunction
                && astMember != null
                && astMember.declaration instanceof AstExpr.Def def
                && checker.isLocal(def)
                && checker.inFile(def)) {
            return new LValue.Member(def, null, current, true);
        }
        return new LValue.Member(null, declared, current, false);
    }

    private static void writeLValue(
            TypeChecker checker, AstExpr.Assign ctx, LValue target, Type value, AstNode errorSite) {
        switch (target) {
            case LValue.JavaField jf -> {
                checker.walk.env = checker.walk.env.evictVarField(ScopeAnalysis.assignName(ctx));
                String error = jf.field().functionError(value, ScopeAnalysis.assignName(ctx));
                if (error != null) {
                    checker.warn(error, errorSite);
                } else {
                    checker.subsumes(errorSite, ctx, value, jf.declaredType());
                }
            }
            case LValue.Local local -> {
                if (local.declaredType() != null) {
                    Capability localCap =
                            checker.walk.declaredCapabilities.get(local.declaration());
                    if (localCap != null && localCap.isConst()) {
                        checker.subsumesBorrow(errorSite, ctx, value, local.declaredType());
                    } else {
                        checker.subsumes(errorSite, ctx, value, local.declaredType());
                    }
                } else if (local.inferred()) {
                    checker.callableTyper.flowInto(
                            local.declaration(), false, value, errorSite, ctx);
                }
                checker.walk.env = checker.walk.env.evict(local.declaration());
            }
            case LValue.Member member -> {
                checker.walk.env = checker.walk.env.evictVarField(ScopeAnalysis.assignName(ctx));
                if (member.declaredType() != null) {
                    checker.subsumes(errorSite, ctx, value, member.declaredType());
                } else if (member.inferred() && member.declaration() != null) {
                    checker.callableTyper.flowInto(
                            member.declaration(), true, value, errorSite, ctx);
                }
            }
            case LValue.Indexed indexed ->
                    checker.subsumes(errorSite, ctx, value, indexed.elemType());
            case LValue.Implicit ignored -> {}
        }
    }

    static Type visitAssignExpression(TypeChecker checker, AstExpr.Assign ctx) {
        if (ctx.op().isCompound()) {
            return compoundAssignment(checker, ctx);
        }
        LValue target = resolveLValue(checker, ctx, false);
        Type declared =
                switch (target) {
                    case LValue.JavaField jf -> jf.declaredType();
                    case LValue.Local local -> local.declaredType();
                    case LValue.Member member -> member.declaredType();
                    case LValue.Indexed indexed -> indexed.elemType();
                    case LValue.Implicit ignored -> null;
                };
        Type value = checker.check(ctx.value(), declared);
        writeLValue(checker, ctx, target, value, ctx.value());
        if (UniqueFields.isAssignedField(checker, ctx)) {
            // The value now has its only reference in the field, so the assignment yields null.
            return Type.NULL;
        }
        // The assignment evaluates to what it stored, widened to the target's numeric type
        Coercion coercion = declared == null ? null : checker.algebra.coercion(value, declared);
        return coercion == null ? value : Coercion.resultType(value, coercion);
    }

    /**
     * {@code x op= v}: typed as {@code x = x op v}, the operator's result checked against what the
     * target declares.
     */
    private static Type compoundAssignment(TypeChecker checker, AstExpr.Assign ctx) {
        LValue target = resolveLValue(checker, ctx, true);
        Type current =
                switch (target) {
                    case LValue.JavaField jf -> jf.currentType();
                    case LValue.Local local -> local.currentType();
                    case LValue.Member member -> member.currentType();
                    case LValue.Indexed indexed -> indexed.elemType();
                    case LValue.Implicit imp -> imp.currentType();
                };
        Type value = checker.synth(ctx.value());
        AstExpr.BinaryOp baseOp = ctx.op().baseOp();
        Type result =
                checker.operators.binaryOp(
                        baseOp,
                        baseOp.symbol(),
                        ctx,
                        SyntaxText.targetText(ctx),
                        ctx,
                        current,
                        AstText.compact(ctx.value()),
                        ctx.value(),
                        value);
        if (target instanceof LValue.JavaField jf) {
            checker.subsumes(ctx, result, jf.declaredType());
        } else {
            writeLValue(checker, ctx, target, result, ctx);
        }
        return result;
    }
}
