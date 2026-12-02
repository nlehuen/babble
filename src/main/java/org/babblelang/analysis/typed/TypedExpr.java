package org.babblelang.analysis.typed;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.Capability;
import org.babblelang.analysis.CoreCollectionSpec;
import org.babblelang.analysis.LoweringTargets;
import org.babblelang.analysis.PrimitiveKind;
import org.babblelang.analysis.Type;
import org.babblelang.analysis.TypeNode;

/**
 * Canonical, ANTLR-free structured typed expression hierarchy ({@code BIP053-I1}, {@code
 * BIP053-D10}).
 *
 * <p>Every node carries its unique {@link #nodeId()}, resolved static {@link #type()}, passive
 * {@link #capability()} (for {@code BIP053-P3}), {@link #span()}, and an opaque {@link
 * #astOrigin()} handle (populated only when an AST-based {@link LoweringSink} such as the
 * interpreter oracle is attached; {@code null} in compile mode).
 */
public sealed interface TypedExpr {
    int nodeId();

    Type type();

    Capability capability();

    SourceSpan span();

    Object astOrigin();

    enum LiteralKind {
        NULL,
        BOOL,
        BYTE,
        SHORT,
        INT,
        LONG,
        FLOAT,
        DOUBLE,
        CHAR,
        STRING
    }

    enum VarRefKind {
        LOCAL,
        PARAM,
        GLOBAL,
        IMPLICIT,
        MODULE_EXPORT,
        CLASS_REF,
        JAVA_CLASS,
        BABBLE_AXIOM
    }

    enum CoreRefKind {
        SCALAR,
        COLLECTION,
        EXCEPTION
    }

    enum UnaryKind {
        NEGATE,
        NOT
    }

    enum ForProtocol {
        RANGE,
        ARRAY,
        LIST,
        ITERABLE,
        ITERATOR,
        STRING,
        DYNAMIC
    }

    enum NoOpKind {
        TYPE_ALIAS,
        AXIOM
    }

    /** Resolved operator method dispatch (when an operator like {@code a + b} invokes a method). */
    record ResolvedOperator(
            String methodName,
            int targetCallableId,
            boolean isOverload,
            int overloadAltIndex,
            TypeNode ownerType,
            Method javaMethod) {}

    /** Resolved Java method or constructor reference. */
    record JavaMemberRef(
            Class<?> owner,
            String name,
            Method method,
            Constructor<?> constructor,
            boolean isStatic) {
        public boolean isConstructor() {
            return constructor != null;
        }
    }

    /**
     * One argument at a call site with resolved name, spread adaptation, widening, and SAM wrap.
     */
    record CallArg(
            String namedParam,
            boolean isSpread,
            TypedExpr expr,
            String argText,
            LoweringTargets.SpreadAdapt spreadAdapt,
            int widenRank,
            LoweringTargets.JavaSamTarget samTarget,
            String checkedType,
            Object astOrigin) {}

    /** Counted-range decomposition for a {@code for} loop over a range literal/expression. */
    record TypedCountedRange(
            TypedExpr start,
            TypedExpr end,
            TypedExpr step,
            boolean inclusive,
            boolean descending,
            PrimitiveKind elemKind) {}

    /** ANTLR-free iterable resolution metadata for a {@code for} loop. */
    record ForInfo(
            LoweringTargets.ForKind kind,
            Class<?> arrayClass,
            Type elemType,
            Type.Instance babbleIterable,
            Type.Instance babbleIterator,
            Type.Function iteratorFn,
            Type.Function hasNextFn,
            Type.Function nextFn) {}

    /** A single {@code catch} clause in a {@link Try} expression. */
    record TypedCatch(
            int catchId,
            BindingId binding,
            String varName,
            boolean hasExplicitType,
            Type targetType,
            TypedExpr body,
            SourceSpan span,
            Object astOrigin) {}

    /** A single {@code case} arm in a {@link Match} expression. */
    record TypedMatchArm(
            TypedPattern pattern,
            List<BindingId> boundVars,
            TypedExpr guard,
            TypedExpr body,
            int bodyWidenRank,
            SourceSpan span,
            Object astOrigin) {
        public TypedMatchArm {
            boundVars = boundVars != null ? List.copyOf(boundVars) : List.of();
        }
    }

    /** Optional {@code else} arm in a {@link Match} expression. */
    record TypedMatchElse(
            BindingId binding,
            TypedExpr body,
            int bodyWidenRank,
            SourceSpan span,
            Object astOrigin) {}

    // ---------------------------------------------------------------- atoms & literals

    record Literal(
            int nodeId,
            LiteralKind kind,
            Object value,
            String rawText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Literal(
                int nodeId,
                LiteralKind kind,
                Object value,
                Type type,
                Capability capability,
                SourceSpan span,
                Object astOrigin) {
            this(nodeId, kind, value, null, type, capability, span, astOrigin);
        }
    }

    record VarRef(
            int nodeId,
            BindingId binding,
            String name,
            VarRefKind refKind,
            boolean isFinalName,
            boolean isDefinitelyDefinedExternal,
            boolean resolvesToFileScope,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record ThisRef(
            int nodeId,
            int ownerTypeDeclId,
            BindingId binding,
            boolean insideMethod,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record SuperRef(
            int nodeId,
            Type qualifierType,
            TypeNode targetInterface,
            Class<?> targetJavaInterface,
            int enclosingTypeDeclId,
            LoweringTargets.SuperTargetInfo superTargetInfo,
            TypedTypeRef superTargetRef,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record RecurseRef(
            int nodeId,
            int ownerCallableId,
            BindingId binding,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record CoreTypeRef(
            int nodeId,
            CoreRefKind refKind,
            String name,
            boolean isFinalName,
            boolean isDefinitelyDefinedExternal,
            boolean resolvesToFileScope,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record NoOp(
            int nodeId,
            NoOpKind kind,
            int initCallableId,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- bindings & assignments

    record LocalDecl(
            int nodeId,
            BindingId binding,
            String name,
            LoweringTargets.DefKind defKind,
            int memberIndex,
            int ownerTypeDeclId,
            Type declaredType,
            boolean isVar,
            boolean isExport,
            boolean isPrivate,
            TypedExpr init,
            String sourceText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Assign(
            int nodeId,
            BindingId binding,
            String name,
            String compoundOp,
            ResolvedOperator compoundMethod,
            TypedExpr rhs,
            String targetText,
            String valueText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record FieldWrite(
            int nodeId,
            TypedExpr receiver,
            boolean isThisReceiver,
            int ownerTypeDeclId,
            int fieldIndex,
            String fieldName,
            String compoundOp,
            ResolvedOperator compoundMethod,
            TypedExpr rhs,
            String targetText,
            String valueText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record JavaFieldWrite(
            int nodeId,
            TypedExpr receiver,
            Class<?> ownerClass,
            String fieldName,
            boolean isStatic,
            String compoundOp,
            TypedExpr rhs,
            String targetText,
            String valueText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- control flow

    record Block(
            int nodeId,
            List<TypedExpr> statements,
            boolean isExprBlock,
            int innerBlockWidenRank,
            boolean opensScope,
            List<BindingId> declaredFrameBindings,
            List<String> declaredNames,
            boolean[] declaredFinals,
            boolean isNamespaceScope,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Block {
            statements = statements != null ? List.copyOf(statements) : List.of();
            declaredFrameBindings =
                    declaredFrameBindings != null ? List.copyOf(declaredFrameBindings) : List.of();
            declaredNames = declaredNames != null ? List.copyOf(declaredNames) : List.of();
            declaredFinals = declaredFinals != null ? declaredFinals.clone() : new boolean[0];
        }

        public Block(
                int nodeId,
                List<TypedExpr> statements,
                boolean opensScope,
                List<BindingId> declaredFrameBindings,
                List<String> declaredNames,
                boolean[] declaredFinals,
                boolean isNamespaceScope,
                Type type,
                Capability capability,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    statements,
                    false,
                    0,
                    opensScope,
                    declaredFrameBindings,
                    declaredNames,
                    declaredFinals,
                    isNamespaceScope,
                    type,
                    capability,
                    span,
                    astOrigin);
        }
    }

    record If(
            int nodeId,
            TypedExpr condition,
            TypedExpr thenBranch,
            TypedExpr elseBranch,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record While(
            int nodeId,
            LoopId loopId,
            TypedExpr condition,
            TypedExpr body,
            boolean foreverAcknowledged,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record For(
            int nodeId,
            LoopId loopId,
            BindingId binding,
            String varName,
            Type varType,
            TypedExpr iterable,
            ForProtocol protocol,
            ForInfo forInfo,
            Type elemType,
            int elemWidenRank,
            LoweringTargets.JavaSamTarget elemSamTarget,
            TypedCountedRange countedRange,
            TypedExpr body,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Break(
            int nodeId,
            LoopId targetLoop,
            TypedExpr value,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Continue(
            int nodeId,
            LoopId targetLoop,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Return(
            int nodeId,
            int ownerCallableId,
            TypedExpr value,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Forever(
            int nodeId,
            TypedExpr body,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- exceptions

    record Try(
            int nodeId,
            TypedExpr tryBody,
            List<TypedCatch> catches,
            TypedExpr finallyBody,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Try {
            catches = catches != null ? List.copyOf(catches) : List.of();
        }
    }

    record Throw(
            int nodeId,
            TypedExpr value,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- pattern matching

    record Match(
            int nodeId,
            TypedExpr scrutinee,
            List<TypedMatchArm> arms,
            TypedMatchElse elseArm,
            boolean exhaustive,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Match {
            arms = arms != null ? List.copyOf(arms) : List.of();
        }
    }

    record In(
            int nodeId,
            TypedExpr left,
            TypedExpr right,
            boolean negated,
            LoweringTargets.MembershipTarget membershipTarget,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- calls & operators

    record CallBabble(
            int nodeId,
            int targetCallableId,
            TypedExpr calleeExpr,
            String calleeText,
            boolean isSelfTailCandidate,
            boolean isDelegatingThis,
            int delegatedCtorIndex,
            int ownerTypeDeclId,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            List<Type> typeArgs,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallBabble {
            args = args != null ? List.copyOf(args) : List.of();
            typeArgs = typeArgs != null ? List.copyOf(typeArgs) : List.of();
        }
    }

    record CallMethod(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            String methodName,
            TypeNode ownerType,
            int targetCallableId,
            boolean isStatic,
            boolean isPublicStaticDef,
            Type calleeType,
            Object calleeAstOrigin,
            String calleeText,
            int calleeLine,
            String calleeCheckedType,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            List<Type> typeArgs,
            String receiverText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallMethod {
            args = args != null ? List.copyOf(args) : List.of();
            typeArgs = typeArgs != null ? List.copyOf(typeArgs) : List.of();
        }
    }

    record CallJava(
            int nodeId,
            TypedExpr receiver,
            boolean hasReceiverSelector,
            boolean safeNull,
            JavaMemberRef member,
            boolean isVarArgs,
            Type calleeType,
            Object calleeAstOrigin,
            String calleeText,
            int calleeLine,
            String calleeCheckedType,
            List<CallArg> args,
            String checkedType,
            String receiverText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallJava {
            args = args != null ? List.copyOf(args) : List.of();
        }
    }

    record CallCollection(
            int nodeId,
            CoreCollectionSpec spec,
            TypedExpr receiver,
            boolean safeNull,
            String methodName,
            String calleeText,
            List<CallArg> args,
            String receiverText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallCollection {
            args = args != null ? List.copyOf(args) : List.of();
        }
    }

    record CallSuper(
            int nodeId,
            SuperRef superRef,
            String methodName,
            BindingId selectorBinding,
            String calleeText,
            Type calleeType,
            Object calleeAstOrigin,
            List<CallArg> args,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallSuper {
            args = args != null ? List.copyOf(args) : List.of();
        }
    }

    record InvokeValue(
            int nodeId,
            TypedExpr calleeExpr,
            String calleeText,
            int calleeLine,
            String calleeCheckedType,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            String checkedType,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public InvokeValue {
            args = args != null ? List.copyOf(args) : List.of();
        }
    }

    record NewBabble(
            int nodeId,
            TypeNode typeNode,
            int typeDeclId,
            int ctorIndex,
            boolean isRecord,
            TypedExpr classExpr,
            String calleeText,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            List<Type> typeArgs,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public NewBabble {
            args = args != null ? List.copyOf(args) : List.of();
            typeArgs = typeArgs != null ? List.copyOf(typeArgs) : List.of();
        }
    }

    record ArrayNew(
            int nodeId,
            Type elementType,
            boolean isArrayOfFactory,
            TypedExpr calleeExpr,
            Type calleeType,
            Object calleeAstOrigin,
            String calleeText,
            LoweringTargets.ArrayCreationTarget arrayTarget,
            List<CallArg> args,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public ArrayNew {
            args = args != null ? List.copyOf(args) : List.of();
        }
    }

    record CollectionNew(
            int nodeId,
            CoreCollectionSpec spec,
            List<Type> typeArgs,
            String calleeText,
            List<CallArg> args,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CollectionNew {
            typeArgs = typeArgs != null ? List.copyOf(typeArgs) : List.of();
            args = args != null ? List.copyOf(args) : List.of();
        }
    }

    record UnaryOp(
            int nodeId,
            UnaryKind op,
            TypedExpr operand,
            ResolvedOperator methodDispatch,
            String operandText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record BinaryOp(
            int nodeId,
            String op,
            TypedExpr left,
            TypedExpr right,
            ResolvedOperator methodDispatch,
            String leftText,
            String rightText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record BooleanOp(
            int nodeId,
            boolean isAnd,
            TypedExpr left,
            TypedExpr right,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record RangeExpr(
            int nodeId,
            TypedExpr start,
            TypedExpr end,
            boolean exclusive,
            Type elemType,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- members, lambdas, decls

    record FieldRead(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            String fieldName,
            TypeNode ownerType,
            int fieldIndex,
            boolean isStatic,
            boolean isPublicStaticDef,
            String receiverText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record JavaFieldRead(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            Class<?> ownerClass,
            String fieldName,
            boolean isStatic,
            String receiverText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record BoundMethod(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            String methodName,
            TypeNode ownerType,
            int targetCallableId,
            boolean isStatic,
            String receiverText,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Lambda(
            int nodeId,
            int callableId,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record OverloadLiteral(
            int nodeId,
            List<TypedExpr> alternatives,
            List<Integer> altCallableIds,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public OverloadLiteral {
            alternatives = alternatives != null ? List.copyOf(alternatives) : List.of();
            altCallableIds = altCallableIds != null ? List.copyOf(altCallableIds) : List.of();
        }
    }

    record TypeDeclExpr(
            int nodeId,
            int typeDeclId,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record TypeApplyExpr(
            int nodeId,
            TypedExpr target,
            List<Type> typeArgs,
            LoweringTargets.OverloadSelection overloadSelection,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public TypeApplyExpr {
            typeArgs = typeArgs != null ? List.copyOf(typeArgs) : List.of();
        }
    }

    // ---------------------------------------------------------------- coercions & runtime tests

    record Widen(
            int nodeId,
            TypedExpr expr,
            int targetRank,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Narrow(
            int nodeId,
            TypedExpr expr,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record NonNullAssert(
            int nodeId,
            TypedExpr expr,
            String expectedDescriptor,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record TypeTest(
            int nodeId,
            TypedExpr expr,
            Type targetType,
            String isBuiltin,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record TypeCast(
            int nodeId,
            TypedExpr expr,
            Type targetType,
            LoweringTargets.JavaSamTarget samTarget,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record SamWrap(
            int nodeId,
            TypedExpr expr,
            LoweringTargets.JavaSamTarget samTarget,
            Type type,
            Capability capability,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}
}
