package org.babblelang.analysis.typed;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.SourceSpan;

/**
 * Canonical, AST-free structured typed expression hierarchy ({@code BIP053-I1}, {@code BIP053-D8}).
 *
 * <p>Every node carries its unique {@link #nodeId()}, resolved static {@link #type()}, {@link
 * #span()}, and an opaque {@link #astOrigin()} handle (populated only when an AST-based {@link
 * LoweringSink} such as the interpreter oracle is attached; {@code null} in compile mode).
 */
public sealed interface TypedExpr {
    int nodeId();

    Type type();

    SourceSpan span();

    Object astOrigin();

    static TypedExpr unwrapWiden(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof Widen w) {
            cur = w.expr();
        }
        return cur;
    }

    static Type rawType(TypedExpr expr) {
        TypedExpr inner = unwrapWiden(expr);
        return inner != null ? inner.type() : null;
    }

    static TypedExpr unwrapSingleExprBlock(TypedExpr expr) {
        TypedExpr cur = unwrapWiden(expr);
        while (cur instanceof Block b && b.statements().size() == 1) {
            cur = unwrapWiden(b.statements().get(0));
        }
        return cur;
    }

    static TypedOverloadResolution overloadResolutionOf(TypedExpr expr) {
        return switch (expr) {
            case CallBabble cb
                    when cb.resolvedTarget() instanceof ResolvedTarget.Call.Overload ov ->
                    ov.resolution();
            case CallMethod cm
                    when cm.resolvedTarget() instanceof ResolvedTarget.Call.Overload ov ->
                    ov.resolution();
            case CallSuper cs when cs.resolvedTarget() instanceof ResolvedTarget.Call.Overload ov ->
                    ov.resolution();
            case InvokeValue iv
                    when iv.resolvedTarget() instanceof ResolvedTarget.Call.Overload ov ->
                    ov.resolution();
            case UnaryOp u when u.methodDispatch() != null ->
                    u.methodDispatch().overloadResolution();
            case BinaryOp b when b.methodDispatch() != null ->
                    b.methodDispatch().overloadResolution();
            case Assign a when a.compoundMethod() != null ->
                    a.compoundMethod().overloadResolution();
            case FieldWrite fw when fw.compoundMethod() != null ->
                    fw.compoundMethod().overloadResolution();
            case IndexWrite iw when iw.compoundMethod() != null ->
                    iw.compoundMethod().overloadResolution();
            case null, default -> null;
        };
    }

    static LoweringTargets.SpreadAdapt[] spreadAdaptsOf(TypedExpr expr) {
        return switch (expr) {
            case CallBabble cb -> cb.spreadAdapts();
            case CallMethod cm -> cm.spreadAdapts();
            case CallJava cj -> cj.spreadAdapts();
            case CallCollection cc -> cc.spreadAdapts();
            case CallSuper cs -> cs.spreadAdapts();
            case InvokeValue iv -> iv.spreadAdapts();
            case NewBabble nb -> nb.spreadAdapts();
            case null, default -> null;
        };
    }

    static ResolvedTarget.Call.ModuleImport moduleImportOf(TypedExpr expr) {
        return switch (expr) {
            case CallBabble cb
                    when cb.resolvedTarget() instanceof ResolvedTarget.Call.ModuleImport mi ->
                    mi;
            case InvokeValue iv
                    when iv.resolvedTarget() instanceof ResolvedTarget.Call.ModuleImport mi ->
                    mi;
            case null, default -> null;
        };
    }

    static LoweringTargets.JavaFieldTarget javaFieldTargetOf(TypedExpr expr) {
        return switch (expr) {
            case JavaFieldRead jfr when jfr.resolvedTarget() != null ->
                    jfr.resolvedTarget().target();
            case FieldRead fr
                    when fr.resolvedTarget() instanceof ResolvedTarget.Member.JavaField jf ->
                    jf.target();
            case BoundMethod bm
                    when bm.resolvedTarget() instanceof ResolvedTarget.Member.JavaField jf ->
                    jf.target();
            case null, default -> null;
        };
    }

    static String checkedTypeOf(TypedExpr expr) {
        return switch (expr) {
            case VarRef vr -> vr.checkedType();
            case FieldRead fr -> fr.checkedType();
            case JavaFieldRead jfr -> jfr.checkedType();
            case BoundMethod bm -> bm.checkedType();
            case CallJava cj -> cj.checkedType();
            case CallCollection cc -> cc.checkedType();
            case CallSuper cs -> cs.checkedType();
            case InvokeValue iv -> iv.checkedType();
            case null, default -> null;
        };
    }

    enum LiteralKind {
        NULL,
        BOOL,
        BYTE,
        SHORT,
        INT,
        LONG,
        FLOAT16,
        BFLOAT16,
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
        FLAGSET,
        EXCEPTION
    }

    enum UnaryKind {
        NEGATE,
        NOT,
        BIT_NOT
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

    enum CollectionReceiverKind {
        LIST,
        SET,
        SORTEDSET,
        MAP,
        SORTEDMAP,
        ENTRY,
        COLLECTION
    }

    /** Resolved operator method dispatch (when an operator like {@code a + b} invokes a method). */
    record ResolvedOperator(
            String methodName,
            int targetCallableId,
            List<Integer> targetCallableIds,
            boolean isOverload,
            int overloadAltIndex,
            TypeDescriptor ownerType,
            Method javaMethod,
            TypedOverloadResolution overloadResolution) {
        public ResolvedOperator {
            targetCallableIds = TypedTreeWalk.copyList(targetCallableIds);
        }

        public ResolvedOperator(
                String methodName,
                int targetCallableId,
                List<Integer> targetCallableIds,
                boolean isOverload,
                int overloadAltIndex,
                TypeDescriptor ownerType,
                Method javaMethod) {
            this(
                    methodName,
                    targetCallableId,
                    targetCallableIds,
                    isOverload,
                    overloadAltIndex,
                    ownerType,
                    javaMethod,
                    null);
        }
    }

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

    /** One argument at a call site with resolved name, spread adaptation, and SAM wrap. */
    record CallArg(
            String namedParam,
            boolean isSpread,
            TypedExpr expr,
            SourceSpan argSpan,
            LoweringTargets.SpreadAdapt spreadAdapt,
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

    /** AST-free iterable resolution metadata for a {@code for} loop. */
    record ForInfo(
            LoweringTargets.ForKind kind,
            Class<?> arrayClass,
            Type elemType,
            InstanceType babbleIterable,
            InstanceType babbleIterator,
            FunctionType iteratorFn,
            FunctionType hasNextFn,
            FunctionType nextFn) {}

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
            SourceSpan span,
            Object astOrigin) {
        public TypedMatchArm {
            boundVars = TypedTreeWalk.copyList(boundVars);
        }
    }

    /** One concurrent branch in a {@link Parallel} fork-join expression ({@code BIP043-I4}). */
    record ParallelBranch(
            BindingId target,
            String name,
            Type declaredType,
            Capability declaredCap,
            TypedExpr value,
            SourceSpan span,
            Object astOrigin) {}

    /** Structured fork-join {@code parallel (...) [then (...)]} expression ({@code BIP043-I4}). */
    record Parallel(
            int nodeId,
            List<ParallelBranch> branches,
            TypedExpr joinBlock,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Parallel {
            branches = TypedTreeWalk.copyList(branches);
        }
    }

    /** Optional {@code else} arm in a {@link Match} expression. */
    record TypedMatchElse(BindingId binding, TypedExpr body, SourceSpan span, Object astOrigin) {}

    // ---------------------------------------------------------------- atoms & literals

    record Literal(
            int nodeId,
            LiteralKind kind,
            Object value,
            String rawText,
            boolean contextResolved,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Literal(
                int nodeId,
                LiteralKind kind,
                Object value,
                String rawText,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(nodeId, kind, value, rawText, false, type, span, astOrigin);
        }

        public Literal(
                int nodeId,
                LiteralKind kind,
                Object value,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(nodeId, kind, value, null, false, type, span, astOrigin);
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
            Capability axiomCapability,
            String checkedType,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public VarRef(
                int nodeId,
                BindingId binding,
                String name,
                VarRefKind refKind,
                boolean isFinalName,
                boolean isDefinitelyDefinedExternal,
                boolean resolvesToFileScope,
                Capability axiomCapability,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    binding,
                    name,
                    refKind,
                    isFinalName,
                    isDefinitelyDefinedExternal,
                    resolvesToFileScope,
                    axiomCapability,
                    null,
                    type,
                    span,
                    astOrigin);
        }

        public VarRef(
                int nodeId,
                BindingId binding,
                String name,
                VarRefKind refKind,
                boolean isFinalName,
                boolean isDefinitelyDefinedExternal,
                boolean resolvesToFileScope,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    binding,
                    name,
                    refKind,
                    isFinalName,
                    isDefinitelyDefinedExternal,
                    resolvesToFileScope,
                    null,
                    null,
                    type,
                    span,
                    astOrigin);
        }
    }

    record ThisRef(
            int nodeId,
            int ownerTypeDeclId,
            BindingId binding,
            boolean insideMethod,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record SuperRef(
            int nodeId,
            Type qualifierType,
            TypeDescriptor targetInterface,
            Class<?> targetJavaInterface,
            int enclosingTypeDeclId,
            LoweringTargets.SuperTargetInfo superTargetInfo,
            TypedTypeRef superTargetRef,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record RecurseRef(
            int nodeId,
            int ownerCallableId,
            BindingId binding,
            Type type,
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
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record NoOp(
            int nodeId,
            NoOpKind kind,
            int initCallableId,
            Type type,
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
            org.babblelang.analysis.model.Capability declaredCapability,
            boolean isVar,
            boolean isExport,
            boolean isPrivate,
            TypedExpr init,
            SourceSpan sourceSpan,
            Type type,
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
            SourceSpan valueSpan,
            Type type,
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
            SourceSpan receiverSpan,
            SourceSpan valueSpan,
            ResolvedTarget.Member resolvedTarget,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public FieldWrite(
                int nodeId,
                TypedExpr receiver,
                boolean isThisReceiver,
                int ownerTypeDeclId,
                int fieldIndex,
                String fieldName,
                String compoundOp,
                ResolvedOperator compoundMethod,
                TypedExpr rhs,
                SourceSpan receiverSpan,
                SourceSpan valueSpan,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    receiver,
                    isThisReceiver,
                    ownerTypeDeclId,
                    fieldIndex,
                    fieldName,
                    compoundOp,
                    compoundMethod,
                    rhs,
                    receiverSpan,
                    valueSpan,
                    null,
                    type,
                    span,
                    astOrigin);
        }
    }

    /**
     * Indexed assignment {@code recv.at(i0, ...) = rhs} or {@code op= rhs} ({@code BIP077-D4},
     * {@code BIP108-D6}).
     */
    record IndexWrite(
            int nodeId,
            TypedExpr receiver,
            List<TypedExpr> indices,
            Type elemType,
            String compoundOp,
            ResolvedOperator compoundMethod,
            TypedExpr rhs,
            SourceSpan receiverSpan,
            SourceSpan indexSpan,
            SourceSpan valueSpan,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public IndexWrite {
            indices = TypedTreeWalk.copyList(indices);
        }

        public IndexWrite(
                int nodeId,
                TypedExpr receiver,
                TypedExpr index,
                Type elemType,
                String compoundOp,
                ResolvedOperator compoundMethod,
                TypedExpr rhs,
                SourceSpan receiverSpan,
                SourceSpan indexSpan,
                SourceSpan valueSpan,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    receiver,
                    List.of(index),
                    elemType,
                    compoundOp,
                    compoundMethod,
                    rhs,
                    receiverSpan,
                    indexSpan,
                    valueSpan,
                    type,
                    span,
                    astOrigin);
        }

        public TypedExpr index() {
            return indices.getFirst();
        }
    }

    record JavaFieldWrite(
            int nodeId,
            TypedExpr receiver,
            Class<?> ownerClass,
            String fieldName,
            boolean isStatic,
            String compoundOp,
            TypedExpr rhs,
            SourceSpan receiverSpan,
            SourceSpan valueSpan,
            ResolvedTarget.Member resolvedTarget,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- control flow

    record Block(
            int nodeId,
            List<TypedExpr> statements,
            boolean isExprBlock,
            boolean opensScope,
            List<BindingId> declaredFrameBindings,
            List<String> declaredNames,
            boolean[] declaredFinals,
            boolean isNamespaceScope,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Block {
            statements = TypedTreeWalk.copyList(statements);
            declaredFrameBindings = TypedTreeWalk.copyList(declaredFrameBindings);
            declaredNames = TypedTreeWalk.copyList(declaredNames);
            declaredFinals = TypedTreeWalk.copyBools(declaredFinals);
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
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    statements,
                    false,
                    opensScope,
                    declaredFrameBindings,
                    declaredNames,
                    declaredFinals,
                    isNamespaceScope,
                    type,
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
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record NullCoalesce(
            int nodeId,
            TypedExpr left,
            TypedExpr right,
            int leftWidenRank,
            Type type,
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
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Break(
            int nodeId,
            LoopId targetLoop,
            TypedExpr value,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Continue(int nodeId, LoopId targetLoop, Type type, SourceSpan span, Object astOrigin)
            implements TypedExpr {}

    record Return(
            int nodeId,
            int ownerCallableId,
            TypedExpr value,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Forever(int nodeId, TypedExpr body, Type type, SourceSpan span, Object astOrigin)
            implements TypedExpr {}

    /**
     * {@code literally ( body )}: an optimization barrier transparent to the front end, whose body
     * keeps its {@code -O0} HIR under {@code -O1}/{@code -O2} ({@code BIP048-D3}, {@code D5}).
     */
    record Literally(int nodeId, TypedExpr body, Type type, SourceSpan span, Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- exceptions

    record Try(
            int nodeId,
            TypedExpr tryBody,
            List<TypedCatch> catches,
            TypedExpr finallyBody,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Try {
            catches = TypedTreeWalk.copyList(catches);
        }
    }

    record Throw(int nodeId, TypedExpr value, Type type, SourceSpan span, Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- pattern matching

    record Match(
            int nodeId,
            TypedExpr scrutinee,
            List<TypedMatchArm> arms,
            TypedMatchElse elseArm,
            boolean exhaustive,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public Match {
            arms = TypedTreeWalk.copyList(arms);
        }
    }

    record In(
            int nodeId,
            TypedExpr left,
            TypedExpr right,
            boolean negated,
            LoweringTargets.MembershipTarget membershipTarget,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- calls & operators

    record CallBabble(
            int nodeId,
            int targetCallableId,
            TypedExpr calleeExpr,
            SourceSpan calleeSpan,
            boolean isSelfTailCandidate,
            boolean isDelegatingThis,
            int delegatedCtorIndex,
            int ownerTypeDeclId,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            ResolvedTarget.Call resolvedTarget,
            List<Type> typeArgs,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallBabble {
            args = TypedTreeWalk.copyList(args);
            typeArgs = TypedTreeWalk.copyList(typeArgs);
        }

        public CallBabble(
                int nodeId,
                int targetCallableId,
                TypedExpr calleeExpr,
                SourceSpan calleeSpan,
                boolean isSelfTailCandidate,
                boolean isDelegatingThis,
                int delegatedCtorIndex,
                int ownerTypeDeclId,
                List<CallArg> args,
                LoweringTargets.ArgumentBinding argBinding,
                List<Type> typeArgs,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    targetCallableId,
                    calleeExpr,
                    calleeSpan,
                    isSelfTailCandidate,
                    isDelegatingThis,
                    delegatedCtorIndex,
                    ownerTypeDeclId,
                    args,
                    argBinding,
                    null,
                    null,
                    typeArgs,
                    type,
                    span,
                    astOrigin);
        }
    }

    record CallMethod(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            String methodName,
            TypeDescriptor ownerType,
            int targetCallableId,
            boolean isStatic,
            boolean isPublicStaticDef,
            boolean markPublicStaticDefSelect,
            Type calleeType,
            Object calleeAstOrigin,
            SourceSpan calleeSpan,
            int calleeLine,
            String calleeCheckedType,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            ResolvedTarget.Call resolvedTarget,
            List<Type> typeArgs,
            SourceSpan receiverSpan,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallMethod {
            args = TypedTreeWalk.copyList(args);
            typeArgs = TypedTreeWalk.copyList(typeArgs);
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
            SourceSpan calleeSpan,
            int calleeLine,
            String calleeCheckedType,
            List<CallArg> args,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            ResolvedTarget.Call resolvedTarget,
            String checkedType,
            SourceSpan receiverSpan,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallJava {
            args = TypedTreeWalk.copyList(args);
        }
    }

    /**
     * Core collection instance method call ({@code list}, {@code set}, {@code sortedset}, {@code
     * map}, {@code sortedmap}, {@code entry}, or {@code java.util.Collection}, including safe-null
     * {@code ?.}, {@code BIP053} §3 & §6.4 item 3c).
     */
    record CallCollection(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            CollectionReceiverKind receiverKind,
            CoreCollectionSpec spec,
            String methodName,
            JavaMemberRef backingMethod,
            boolean isVarArgs,
            Type calleeType,
            Object calleeAstOrigin,
            SourceSpan calleeSpan,
            int calleeLine,
            String calleeCheckedType,
            List<CallArg> args,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            ResolvedTarget.Call resolvedTarget,
            String checkedType,
            SourceSpan receiverSpan,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallCollection {
            args = TypedTreeWalk.copyList(args);
        }
    }

    record CallSuper(
            int nodeId,
            SuperRef superRef,
            String methodName,
            BindingId selectorBinding,
            SourceSpan calleeSpan,
            Type calleeType,
            Object calleeAstOrigin,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            ResolvedTarget.Call resolvedTarget,
            String checkedType,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CallSuper {
            args = TypedTreeWalk.copyList(args);
        }
    }

    record InvokeValue(
            int nodeId,
            TypedExpr calleeExpr,
            SourceSpan calleeSpan,
            int calleeLine,
            String calleeCheckedType,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            ResolvedTarget.Call resolvedTarget,
            String checkedType,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public InvokeValue {
            args = TypedTreeWalk.copyList(args);
        }
    }

    record NewBabble(
            int nodeId,
            TypeDescriptor typeDescriptor,
            int typeDeclId,
            int ctorIndex,
            boolean isRecord,
            TypedExpr classExpr,
            SourceSpan calleeSpan,
            List<CallArg> args,
            LoweringTargets.ArgumentBinding argBinding,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            List<Type> typeArgs,
            List<org.babblelang.analysis.model.TensorShape.DimConstraint> runtimeWhereChecks,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public NewBabble {
            args = TypedTreeWalk.copyList(args);
            typeArgs = TypedTreeWalk.copyList(typeArgs);
            runtimeWhereChecks = TypedTreeWalk.copyList(runtimeWhereChecks);
        }

        public NewBabble(
                int nodeId,
                TypeDescriptor typeDescriptor,
                int typeDeclId,
                int ctorIndex,
                boolean isRecord,
                TypedExpr classExpr,
                SourceSpan calleeSpan,
                List<CallArg> args,
                LoweringTargets.ArgumentBinding argBinding,
                List<Type> typeArgs,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    typeDescriptor,
                    typeDeclId,
                    ctorIndex,
                    isRecord,
                    classExpr,
                    calleeSpan,
                    args,
                    argBinding,
                    null,
                    typeArgs,
                    List.of(),
                    type,
                    span,
                    astOrigin);
        }
    }

    record ArrayNew(
            int nodeId,
            Type elementType,
            boolean isArrayOfFactory,
            TypedExpr calleeExpr,
            Type calleeType,
            Object calleeAstOrigin,
            SourceSpan calleeSpan,
            LoweringTargets.ArrayCreationKind creationKind,
            List<CallArg> args,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public ArrayNew {
            args = TypedTreeWalk.copyList(args);
        }
    }

    record CollectionNew(
            int nodeId,
            CoreCollectionSpec spec,
            List<Type> typeArgs,
            SourceSpan calleeSpan,
            List<CallArg> args,
            boolean initFn,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public CollectionNew {
            typeArgs = TypedTreeWalk.copyList(typeArgs);
            args = TypedTreeWalk.copyList(args);
        }
    }

    record UnaryOp(
            int nodeId,
            UnaryKind op,
            TypedExpr operand,
            ResolvedOperator methodDispatch,
            SourceSpan operandSpan,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record BinaryOp(
            int nodeId,
            String op,
            TypedExpr left,
            TypedExpr right,
            ResolvedOperator methodDispatch,
            SourceSpan leftSpan,
            SourceSpan rightSpan,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record BooleanOp(
            int nodeId,
            boolean isAnd,
            TypedExpr left,
            TypedExpr right,
            Type type,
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
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    // ---------------------------------------------------------------- members, lambdas, decls

    record FieldRead(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            String fieldName,
            TypeDescriptor ownerType,
            int ownerTypeDeclId,
            int fieldIndex,
            boolean isStatic,
            boolean isPublicStaticDef,
            boolean isRecordField,
            boolean isMutable,
            boolean isPrivate,
            SourceSpan receiverSpan,
            ResolvedTarget.Member resolvedTarget,
            String checkedType,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public FieldRead(
                int nodeId,
                TypedExpr receiver,
                boolean safeNull,
                String fieldName,
                TypeDescriptor ownerType,
                int ownerTypeDeclId,
                int fieldIndex,
                boolean isStatic,
                boolean isPublicStaticDef,
                boolean isRecordField,
                boolean isMutable,
                boolean isPrivate,
                SourceSpan receiverSpan,
                ResolvedTarget.Member resolvedTarget,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    receiver,
                    safeNull,
                    fieldName,
                    ownerType,
                    ownerTypeDeclId,
                    fieldIndex,
                    isStatic,
                    isPublicStaticDef,
                    isRecordField,
                    isMutable,
                    isPrivate,
                    receiverSpan,
                    resolvedTarget,
                    null,
                    type,
                    span,
                    astOrigin);
        }

        public FieldRead(
                int nodeId,
                TypedExpr receiver,
                boolean safeNull,
                String fieldName,
                TypeDescriptor ownerType,
                int ownerTypeDeclId,
                int fieldIndex,
                boolean isStatic,
                boolean isPublicStaticDef,
                boolean isRecordField,
                boolean isMutable,
                boolean isPrivate,
                SourceSpan receiverSpan,
                Type type,
                SourceSpan span,
                Object astOrigin) {
            this(
                    nodeId,
                    receiver,
                    safeNull,
                    fieldName,
                    ownerType,
                    ownerTypeDeclId,
                    fieldIndex,
                    isStatic,
                    isPublicStaticDef,
                    isRecordField,
                    isMutable,
                    isPrivate,
                    receiverSpan,
                    null,
                    null,
                    type,
                    span,
                    astOrigin);
        }
    }

    record JavaFieldRead(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            Class<?> ownerClass,
            String fieldName,
            boolean isStatic,
            SourceSpan receiverSpan,
            ResolvedTarget.Member.JavaField resolvedTarget,
            String checkedType,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    /**
     * Static reference to a Babble {@code enum} constant (or resolved alias), e.g., {@code
     * state.CANCELLED} or bare {@code DRAFT} inside a sibling constant initializer ({@code
     * BIP056-D11}).
     */
    record BabbleEnumConstRef(
            int nodeId,
            TypedExpr receiver,
            TypeDescriptor enumDescriptor,
            String constantName,
            int ordinal,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record BoundMethod(
            int nodeId,
            TypedExpr receiver,
            boolean safeNull,
            String methodName,
            TypeDescriptor ownerType,
            int targetCallableId,
            boolean isStatic,
            SourceSpan receiverSpan,
            ResolvedTarget.Member resolvedTarget,
            String checkedType,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record Lambda(int nodeId, int callableId, Type type, SourceSpan span, Object astOrigin)
            implements TypedExpr {}

    record OverloadLiteral(
            int nodeId,
            List<TypedExpr> alternatives,
            List<Integer> altCallableIds,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public OverloadLiteral {
            alternatives = TypedTreeWalk.copyList(alternatives);
            altCallableIds = TypedTreeWalk.copyList(altCallableIds);
        }
    }

    record TypeDeclExpr(int nodeId, int typeDeclId, Type type, SourceSpan span, Object astOrigin)
            implements TypedExpr {}

    record TypeApplyExpr(
            int nodeId,
            TypedExpr target,
            List<Type> typeArgs,
            LoweringTargets.OverloadSelection overloadSelection,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public TypeApplyExpr {
            typeArgs = TypedTreeWalk.copyList(typeArgs);
        }
    }

    // ---------------------------------------------------------------- coercions & runtime tests

    record Widen(
            int nodeId,
            TypedExpr expr,
            int targetRank,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record NonNullAssert(
            int nodeId,
            TypedExpr expr,
            String expectedDescriptor,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record TypeTest(
            int nodeId,
            TypedExpr expr,
            Type targetType,
            String isBuiltin,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    record TypeCast(
            int nodeId,
            TypedExpr expr,
            Type targetType,
            org.babblelang.analysis.model.Capability explicitTargetCapability,
            LoweringTargets.JavaSamTarget samTarget,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {}

    /**
     * Structured tensor factory, view, reduction, contraction, or builder call ({@code BIP033}).
     */
    record TensorOp(
            int nodeId,
            TypedExpr receiver,
            org.babblelang.analysis.model.TensorCallPlan plan,
            List<CallArg> args,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public TensorOp {
            args = TypedTreeWalk.copyList(args);
        }
    }

    /**
     * Structured N-D {@code array} / strided {@code slice} factory, view, readout, mutation, BLAS
     * call, or zero-copy {@code -> tensor} slot coercion ({@code BIP108}).
     */
    record SeqOp(
            int nodeId,
            TypedExpr receiver,
            org.babblelang.analysis.model.SeqCallPlan plan,
            List<CallArg> args,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public SeqOp {
            args = TypedTreeWalk.copyList(args);
        }
    }

    /** Structured {@code flagset of E} factory, property, or method operation ({@code BIP082}). */
    record FlagSetOp(
            int nodeId,
            LoweringTargets.FlagSetOpKind kind,
            Type.FlagSet flagSetType,
            TypedExpr receiver,
            List<CallArg> args,
            boolean safeNull,
            Type type,
            SourceSpan span,
            Object astOrigin)
            implements TypedExpr {
        public FlagSetOp {
            args = TypedTreeWalk.copyList(args);
        }
    }
}
