package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedLoweringData;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypingFacts;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.CharRange;
import org.babblelang.runtime.jvm.DoubleRange;
import org.babblelang.runtime.jvm.EnumRange;
import org.babblelang.runtime.jvm.IntRange;
import org.babblelang.runtime.jvm.JavaTypes;
import org.babblelang.runtime.jvm.LongRange;
import org.babblelang.runtime.jvm.Operators;
import org.babblelang.runtime.jvm.Range;

/**
 * AST-free static dispatch target derivation ({@code RM001}, {@code RM003}, {@code BIP021}, {@code
 * BIP026}, {@code BIP053-I1}) for {@link LoweringAnalyzer}.
 *
 * <p>Uses {@link TypeHierarchyIndex} for O(1) cached interface hierarchy queries and a pre-resolved
 * static {@link RangeOps} table to avoid per-call reflection on range methods.
 */
final class DispatchTargetDeriver {
    private static final Method RANGE_INCLUSIVE = lookupMethod(Range.class, "inclusive");
    private static final Method RANGE_IS_EMPTY = lookupMethod(Range.class, "isEmpty");
    private static final Method OBJECT_EQUALS = lookupMethod(Object.class, "equals", Object.class);
    private static final Method OBJECT_HASH_CODE = lookupMethod(Object.class, "hashCode");
    private static final Method OBJECT_TO_STRING = lookupMethod(Object.class, "toString");

    private enum RangeOps {
        INT(IntRange.class, "Int", int.class, int.class, true),
        SUB_INT(IntRange.class, "Int", int.class, int.class, false),
        LONG(LongRange.class, "Long", long.class, long.class, true),
        CHAR(CharRange.class, "Char", char.class, int.class, true),
        DOUBLE(DoubleRange.class, "Double", double.class, null, true),
        FLOAT(DoubleRange.class, "Double", double.class, null, false),
        ENUM(EnumRange.class, "", Object.class, int.class, false),
        GENERIC(Range.class, "", Object.class, null, false);

        final Method start;
        final Method end;
        final Method contains;
        final Method step;
        final Method reversed;
        final Method iterator;

        RangeOps(
                Class<?> cls,
                String suffix,
                Class<?> containsParam,
                Class<?> stepParam,
                boolean exactBounds) {
            this.start =
                    exactBounds
                            ? lookupMethod(cls, "start" + suffix)
                            : lookupMethod(Range.class, "start");
            this.end =
                    exactBounds
                            ? lookupMethod(cls, "end" + suffix)
                            : lookupMethod(Range.class, "end");
            this.contains = lookupMethod(cls, "contains" + suffix, containsParam);
            this.step = stepParam != null ? lookupMethod(cls, "step", stepParam) : null;
            this.reversed = stepParam != null ? lookupMethod(cls, "reversed") : null;
            this.iterator = stepParam != null ? lookupMethod(cls, "iterator") : null;
        }

        static RangeOps of(Type elem) {
            elem = Type.unrefined(elem);
            if (elem == Type.INT) {
                return INT;
            }
            if (elem == Type.BYTE || elem == Type.SHORT) {
                return SUB_INT;
            }
            if (elem == Type.LONG) {
                return LONG;
            }
            if (elem == Type.CHAR) {
                return CHAR;
            }
            if (elem == Type.DOUBLE) {
                return DOUBLE;
            }
            if (elem == Type.FLOAT) {
                return FLOAT;
            }
            if (elem instanceof Type.Instance inst && inst.descriptor().isEnum()) {
                return ENUM;
            }
            return GENERIC;
        }
    }

    private static Method lookupMethod(Class<?> owner, String name, Class<?>... params) {
        try {
            return owner.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final LoweringContext ctx;
    private final TypedProgramTree tree;
    private final TypedLoweringData lowering;
    private final TypedTypingFacts facts;
    private final LoweringSink sink;
    private final TypeHierarchyIndex hierarchy;

    DispatchTargetDeriver(LoweringContext ctx, TypeHierarchyIndex hierarchy) {
        this.ctx = ctx;
        this.tree = ctx.tree();
        this.lowering = tree.lowering();
        this.facts = tree.typingFacts();
        this.sink = ctx.sink();
        this.hierarchy = hierarchy;
    }

    /**
     * Derives the static target of every selection, Java field write, operator method, and call
     * across {@link TypedProgramTree}.
     */
    void deriveTargets() {
        Set<Integer> visited = new HashSet<>();
        for (TypedExpr stmt : tree.topLevelStatements()) {
            walkExpr(stmt, visited);
        }
        for (TypedTypeDecl decl : tree.types()) {
            if (!decl.inFile()) {
                continue;
            }
            for (TypedExpr stmt : decl.bodyStatements()) {
                walkExpr(stmt, visited);
            }
            for (TypedExpr stmt : decl.staticStatements()) {
                walkExpr(stmt, visited);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            for (TypedParam p : c.params()) {
                walkExpr(p.defaultValue(), visited);
            }
            walkExpr(c.body(), visited);
        }
    }

    private void walkExpr(TypedExpr expr, Set<Integer> visited) {
        if (expr == null || !visited.add(expr.nodeId())) {
            return;
        }
        switch (expr) {
            case TypedExpr.FieldRead fr ->
                    deriveSelection(
                            fr.nodeId(),
                            fr.astOrigin(),
                            fr.receiver(),
                            fr.fieldName(),
                            fr.safeNull());
            case TypedExpr.BoundMethod bm ->
                    deriveSelection(
                            bm.nodeId(),
                            bm.astOrigin(),
                            bm.receiver(),
                            bm.methodName(),
                            bm.safeNull());
            case TypedExpr.JavaFieldRead jfr ->
                    deriveSelection(
                            jfr.nodeId(),
                            jfr.astOrigin(),
                            jfr.receiver(),
                            jfr.fieldName(),
                            jfr.safeNull());
            case TypedExpr.JavaFieldWrite jfw ->
                    deriveFieldWrite(
                            jfw.nodeId(),
                            jfw.astOrigin(),
                            jfw.receiver(),
                            jfw.fieldName(),
                            jfw.type());
            case TypedExpr.FieldWrite fw ->
                    deriveFieldWrite(
                            fw.nodeId(), fw.astOrigin(), fw.receiver(), fw.fieldName(), fw.type());
            case TypedExpr.ArrayNew an -> deriveArrayNew(an);
            case TypedExpr.NewBabble nb -> deriveNewBabble(nb);
            case TypedExpr.CallBabble cb -> deriveCallBabble(cb);
            case TypedExpr.CallMethod cm -> deriveCallMethod(cm);
            case TypedExpr.CallJava cj -> deriveCallJava(cj);
            case TypedExpr.CallCollection cc -> deriveCallCollection(cc);
            case TypedExpr.CallSuper cs -> deriveCallSuper(cs);
            case TypedExpr.InvokeValue iv -> deriveInvokeValue(iv);
            case TypedExpr.BinaryOp bin -> {
                if (lowering.overloadDispatch(bin.nodeId()) == null) {
                    recordDirectClassMethod(
                            bin.nodeId(),
                            bin.astOrigin(),
                            bin.left(),
                            Operators.method(bin.op()),
                            1,
                            true);
                }
            }
            case TypedExpr.UnaryOp u -> {
                if ((u.op() == TypedExpr.UnaryKind.NEGATE || u.op() == TypedExpr.UnaryKind.BIT_NOT)
                        && lowering.overloadDispatch(u.nodeId()) == null) {
                    String opMethod =
                            u.op() == TypedExpr.UnaryKind.BIT_NOT
                                    ? Operators.BIT_NOT
                                    : Operators.NEGATE;
                    recordDirectClassMethod(
                            u.nodeId(), u.astOrigin(), u.operand(), opMethod, 0, true);
                }
            }
            default -> {}
        }
        TypedTreeWalk.forEachChild(expr, child -> walkExpr(child, visited));
    }

    private void deriveFieldWrite(
            int nodeId, Object astOrigin, TypedExpr receiver, String fieldName, Type assignType) {
        if (receiver == null) {
            return;
        }
        Type recvType = rawType(receiver);
        if (JavaTypeBridge.assignedField(recvType, fieldName)
                instanceof JavaTypeBridge.AssignedField field) {
            LoweringTargets.JavaFieldTarget target = field.target(assignType);
            if (target != null) {
                lowering.setJavaFieldTarget(nodeId, target);
                sink.onJavaFieldTarget(astOrigin, target);
                return;
            }
        }
        if (!(unwrapWiden(receiver) instanceof TypedExpr.ThisRef)
                && recvType instanceof Type.Instance inst
                && !inst.descriptor().isInterface()
                && inst.descriptor().kind == ClassShape.Kind.CLASS) {
            TypeDescriptor.Member member = inst.descriptor().members.get(fieldName);
            if (member != null && !member.isMethod() && member.isMutable()) {
                PrimitiveKind fk =
                        inst.descriptor().memberKinds.getOrDefault(fieldName, PrimitiveKind.NONE);
                boolean defDefined = inst.descriptor().definiteFields.contains(fieldName);
                String fieldDesc =
                        inst.descriptor()
                                .memberNominalDescriptors
                                .getOrDefault(
                                        fieldName,
                                        org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(
                                                fk));
                LoweringTargets.ClassFieldTarget cft =
                        new LoweringTargets.ClassFieldTarget(
                                inst.descriptor().id,
                                fieldName,
                                member.index,
                                fk,
                                false,
                                defDefined,
                                fieldDesc);
                lowering.setClassFieldTarget(nodeId, cft);
                sink.onClassFieldTarget(astOrigin, cft);
            }
        }
    }

    private void recordDirectClassMethod(
            int siteNodeId,
            Object siteOrigin,
            TypedExpr recvExpr,
            String method,
            int expectedArity,
            boolean requireFixedPositional) {
        if (method == null || recvExpr == null) {
            return;
        }
        Type left = rawType(recvExpr);
        if (!(left instanceof Type.Instance inst) || inst.descriptor().isInterface()) {
            return;
        }
        TypeDescriptor.Member member = inst.descriptor().members.get(method);
        if (member == null || !member.isMethod() || member.isOverload) {
            return;
        }
        LoweringTargets.FunctionSignature sig = inst.descriptor().methodSignatures.get(method);
        if (sig == null
                || sig.parameterKinds().length != expectedArity
                || (requireFixedPositional && (sig.hasOptionalMask() || sig.restIndex() >= 0))) {
            return;
        }
        LoweringTargets.DirectMethodTarget target =
                new LoweringTargets.DirectMethodTarget(
                        inst.descriptor().id,
                        method,
                        -1,
                        sig,
                        inst.descriptor().kind == ClassShape.Kind.VALUE_CLASS,
                        inst.descriptor().methodJvmNames.get(method));
        int directCid = findInFileMethodCallableId(inst.descriptor().id, method);
        lowering.setDirectMethodTarget(siteNodeId, target);
        if (directCid > 0) {
            lowering.setDirectMethodCallableId(siteNodeId, directCid);
        }
        sink.onDirectMethodTarget(siteOrigin, target, directCid, tree);
    }

    private int findInFileMethodCallableId(String typeNodeId, String methodName) {
        TypedTypeDecl decl = tree.typeDeclByNodeId(typeNodeId);
        if (decl == null || !decl.inFile()) {
            return -1;
        }
        for (TypedFieldDecl f : decl.fields()) {
            if (f.isMethod()
                    && !f.isOverload()
                    && methodName.equals(f.name())
                    && f.methodCallableId() > 0) {
                TypedCallable c = tree.callable(f.methodCallableId());
                if (c != null && c.inFile()) {
                    return f.methodCallableId();
                }
            }
        }
        return -1;
    }

    /**
     * {@code receiver.name}: an indexed module export, a compiled Babble class/record field, or a
     * Java field.
     */
    private void deriveSelection(
            int nodeId, Object astOrigin, TypedExpr receiverExpr, String name, boolean safe) {
        if (receiverExpr == null || safe) {
            return;
        }
        Type receiver = rawType(receiverExpr);
        if (receiver == null || receiver == Type.ERROR) {
            return;
        }
        if (receiver instanceof Type.Module module) {
            ModuleDescriptor targetMod = module.module();
            int index = targetMod.exportIndex(name);
            if (targetMod.isTyped() && targetMod.exports().contains(name) && index >= 0) {
                boolean defInit = ctx.isNonCyclicNonDynamicTarget(targetMod);
                Type exportType = targetMod.exportedType(name);
                Object rawConst = defInit ? targetMod.exportedConstant(name) : null;
                Object constVal =
                        isEligibleExportedConstant(exportType, rawConst) ? rawConst : null;
                LoweringTargets.ModuleExportTarget target =
                        new LoweringTargets.ModuleExportTarget(
                                index,
                                name,
                                targetMod.name(),
                                targetMod.moduleKey(),
                                defInit,
                                constVal);
                lowering.setModuleExportTarget(nodeId, target);
                sink.onModuleExportTarget(astOrigin, target);
            }
        } else if (receiver instanceof Type.ClassValue cv) {
            TypeDescriptor.Member sm = cv.descriptor().statics.get(name);
            if (sm != null && !sm.isPrivate() && !sm.isMutable()) {
                lowering.markPublicStaticDefSelect(nodeId);
                sink.onPublicStaticDefSelect(astOrigin);
            }
        } else {
            LoweringTargets.JavaFieldTarget target = fieldReadTarget(receiver, name, ctx.algebra());
            if (target != null) {
                lowering.setJavaFieldTarget(nodeId, target);
                sink.onJavaFieldTarget(astOrigin, target);
                return;
            }
            if (!(unwrapWiden(receiverExpr) instanceof TypedExpr.ThisRef)) {
                if (receiver instanceof Type.Instance inst && !inst.descriptor().isInterface()) {
                    TypeDescriptor.Member member = inst.descriptor().members.get(name);
                    if (member != null && !member.isMethod()) {
                        PrimitiveKind fk =
                                inst.descriptor()
                                        .memberKinds
                                        .getOrDefault(name, PrimitiveKind.NONE);
                        boolean immutableField =
                                inst.descriptor().kind == ClassShape.Kind.VALUE_CLASS
                                        || !member.isMutable();
                        boolean defDefined = inst.descriptor().definiteFields.contains(name);
                        String fieldDesc =
                                inst.descriptor()
                                        .memberNominalDescriptors
                                        .getOrDefault(
                                                name,
                                                org.babblelang.analysis.model.NominalRefTypes
                                                        .primitiveDesc(fk));
                        LoweringTargets.ClassFieldTarget cft =
                                new LoweringTargets.ClassFieldTarget(
                                        inst.descriptor().id,
                                        name,
                                        member.index,
                                        fk,
                                        immutableField,
                                        defDefined,
                                        fieldDesc);
                        lowering.setClassFieldTarget(nodeId, cft);
                        sink.onClassFieldTarget(astOrigin, cft);
                    }
                }
            }
        }
    }

    /**
     * The static target of reading the Java field {@code receiver.name}, or null when it isn't one.
     */
    static LoweringTargets.JavaFieldTarget fieldReadTarget(
            Type receiver, String name, TypeAlgebra algebra) {
        JavaTypeBridge.JavaMember member;
        if (receiver instanceof Type.JavaClassValue value) {
            if (JavaTypeBridge.publicMemberClass(value.type(), name) != null) {
                return null;
            }
            member = JavaTypeBridge.javaMember(value.type(), List.of(), name, true, algebra);
        } else if (receiver instanceof Type.JavaInstance instance) {
            member =
                    JavaTypeBridge.javaMember(
                            instance.type(), instance.typeArguments(), name, false, algebra);
        } else if (receiver instanceof Type.Array array) {
            member =
                    JavaTypeBridge.javaMember(
                            JavaTypeBridge.checkedArrayClass(array),
                            List.of(),
                            name,
                            false,
                            algebra);
        } else if (receiver instanceof Type.Intersection inter) {
            for (Type m : inter.members()) {
                if (m instanceof Type.JavaInstance ji) {
                    JavaTypeBridge.JavaMember jm =
                            JavaTypeBridge.javaMember(
                                    ji.type(), ji.typeArguments(), name, false, algebra);
                    if (jm.error() == null && jm.fieldTarget() != null) {
                        return jm.fieldTarget();
                    }
                }
            }
            return null;
        } else {
            return null;
        }
        return member.error() == null ? member.fieldTarget() : null;
    }

    private void deriveArrayNew(TypedExpr.ArrayNew an) {
        if (!(an.type() instanceof Type.Array resultArr)) {
            return;
        }
        List<TypedExpr.CallArg> arguments = an.args();
        LoweringTargets.ArrayCreationKind kind;
        if (!an.isArrayOfFactory()) {
            if (arguments.size() == 1) {
                String name0 = arguments.get(0).namedParam();
                if ("from".equals(name0)) {
                    kind = LoweringTargets.ArrayCreationKind.FROM;
                } else if (name0 == null) {
                    kind = LoweringTargets.ArrayCreationKind.SIZE;
                } else {
                    return;
                }
            } else if (arguments.size() == 2 && arguments.get(0).namedParam() == null) {
                String name1 = arguments.get(1).namedParam();
                if ("init".equals(name1)) {
                    kind = LoweringTargets.ArrayCreationKind.SIZE_INIT;
                } else if (name1 == null) {
                    kind = LoweringTargets.ArrayCreationKind.SIZE_FN;
                } else {
                    return;
                }
            } else {
                return;
            }
        } else {
            for (TypedExpr.CallArg arg : arguments) {
                if (arg.namedParam() != null) {
                    return;
                }
            }
            kind = LoweringTargets.ArrayCreationKind.OF;
        }
        LoweringTargets.ArrayCreationTarget target = buildArrayCreationTarget(kind, resultArr);
        lowering.setArrayCreationTarget(an.nodeId(), target);
        sink.onArrayCreationTarget(an.astOrigin(), target);
    }

    private LoweringTargets.ArrayCreationTarget buildArrayCreationTarget(
            LoweringTargets.ArrayCreationKind kind, Type.Array resultArr) {
        PrimitiveKind elemKind = PrimitiveKind.of(resultArr.element());
        Class<?> componentClass = null;
        String babbleTypeId = null;
        String babbleDisplayName = null;
        Set<String> babbleConformIds = null;
        int nestedDims = 0;

        if (elemKind.isPrimitive()) {
            componentClass = JavaTypeBridge.checkedArrayClass(resultArr).getComponentType();
        } else {
            Type cur = Type.withoutNull(resultArr.element());
            int dims = 0;
            while (cur instanceof Type.Array nestedArr) {
                dims++;
                cur = Type.withoutNull(nestedArr.element());
            }
            if (cur instanceof Type.Instance inst) {
                babbleTypeId = inst.descriptor().id;
                babbleDisplayName = inst.descriptor().name;
                babbleConformIds = hierarchy.conformIds(inst.descriptor());
                nestedDims = dims;
            } else {
                componentClass = JavaTypeBridge.checkedArrayClass(resultArr).getComponentType();
            }
        }

        return new LoweringTargets.ArrayCreationTarget(
                kind,
                elemKind,
                componentClass,
                babbleTypeId,
                babbleDisplayName,
                babbleConformIds,
                nestedDims);
    }

    private void deriveNewBabble(TypedExpr.NewBabble nb) {
        LoweringTargets.SpreadAdapt[] spreadAdapts =
                recordSpreadAdapts(nb.nodeId(), nb.astOrigin());
        Type callee = rawType(nb.classExpr());
        LoweringTargets.ArgumentBinding binding =
                deriveArgumentBinding(
                        callee, nb.args(), nb.nodeId(), false, -1, nb.ctorIndex(), spreadAdapts);
        if (binding != null) {
            lowering.setArgumentBinding(nb.nodeId(), binding);
            sink.onArgumentBinding(nb.astOrigin(), binding);
        }
        if (callee instanceof Type.ClassValue cv
                && binding != null
                && !binding.hasRest()
                && !binding.hasSpreads()) {
            TypeDescriptor.FastCtor fc = cv.descriptor().fastCtor(nb.ctorIndex());
            if (fc != null && binding.paramCount() == fc.paramKinds().length) {
                LoweringTargets.RecordNewTarget rnt =
                        new LoweringTargets.RecordNewTarget(
                                cv.descriptor().id,
                                fc.index(),
                                fc.paramKinds(),
                                fc.optionalBits(),
                                fc.plain(),
                                fc.paramJvmDescriptors(),
                                fc.valueType(),
                                fc.directJvmInit(),
                                fc.singletonBabbleClass());
                lowering.setRecordNewTarget(nb.nodeId(), rnt);
                sink.onRecordNewTarget(nb.astOrigin(), rnt);
            }
        }
    }

    private void deriveCallBabble(TypedExpr.CallBabble cb) {
        LoweringTargets.SpreadAdapt[] spreadAdapts =
                recordSpreadAdapts(cb.nodeId(), cb.astOrigin());
        if (facts.isModuleImportCall(cb.nodeId())) {
            return;
        }
        Type callee = rawType(cb.calleeExpr());
        if (callee instanceof Type.Overloaded) {
            deriveOverloadCall(cb.nodeId(), cb.astOrigin(), null, null, cb.args(), spreadAdapts);
            return;
        }
        LoweringTargets.ArgumentBinding binding =
                deriveArgumentBinding(
                        callee,
                        cb.args(),
                        cb.nodeId(),
                        cb.isDelegatingThis(),
                        cb.ownerTypeDeclId(),
                        cb.delegatedCtorIndex(),
                        spreadAdapts);
        if (binding != null
                && binding.isPackRest()
                && !(cb.targetCallableId() > 0
                        && tree.callable(cb.targetCallableId()).packRestIndex() >= 0)) {
            binding = null;
        }
        if (binding != null) {
            lowering.setArgumentBinding(cb.nodeId(), binding);
            sink.onArgumentBinding(cb.astOrigin(), binding);
        }
        if (callee instanceof Type.Function fn && hasNoValueTypeParameters(fn)) {
            deriveBabbleCall(fn, binding, cb.nodeId(), cb.astOrigin(), cb.calleeExpr());
        }
    }

    private void deriveCallMethod(TypedExpr.CallMethod cm) {
        if (!cm.safeNull() && rawType(cm.receiver()) instanceof Type.ClassValue cv) {
            TypeDescriptor.Member sm = cv.descriptor().statics.get(cm.methodName());
            if (sm != null && !sm.isPrivate() && !sm.isMutable()) {
                lowering.markPublicStaticDefSelect(cm.nodeId());
                sink.onPublicStaticDefSelect(cm.calleeAstOrigin());
            }
        }
        LoweringTargets.SpreadAdapt[] spreadAdapts =
                recordSpreadAdapts(cm.nodeId(), cm.astOrigin());
        Type rawCallee = cm.calleeType();
        Type callee = cm.safeNull() && rawCallee != null ? Type.withoutNull(rawCallee) : rawCallee;
        if (!cm.safeNull() && callee instanceof Type.Overloaded) {
            deriveOverloadCall(
                    cm.nodeId(),
                    cm.astOrigin(),
                    cm.receiver(),
                    cm.methodName(),
                    cm.args(),
                    spreadAdapts);
            return;
        }
        LoweringTargets.ArgumentBinding binding =
                deriveArgumentBinding(callee, cm.args(), cm.nodeId(), false, -1, -1, spreadAdapts);
        if (binding != null && binding.isPackRest()) {
            binding = null;
        }
        if (binding != null) {
            lowering.setArgumentBinding(cm.nodeId(), binding);
            sink.onArgumentBinding(cm.astOrigin(), binding);
        }
        if (cm.safeNull() || !(callee instanceof Type.Function function)) {
            return;
        }
        if (hasNoValueTypeParameters(function)) {
            if (cm.isStatic()) {
                if (!deriveStaticMethodCall(cm, function, binding)) {
                    deriveBabbleCall(function, binding, cm.nodeId(), cm.astOrigin(), null);
                }
            } else {
                deriveBabbleCall(function, binding, cm.nodeId(), cm.astOrigin(), null);
                deriveDirectClassMethodCall(
                        cm.nodeId(), cm.astOrigin(), cm.receiver(), cm.methodName(), binding);
                deriveInterfaceCall(
                        cm.nodeId(), cm.astOrigin(), cm.receiver(), cm.methodName(), binding);
            }
        } else if (cm.type() != Type.ERROR && !cm.isStatic()) {
            deriveInterfaceCall(
                    cm.nodeId(), cm.astOrigin(), cm.receiver(), cm.methodName(), binding);
        }
    }

    private boolean deriveStaticMethodCall(
            TypedExpr.CallMethod cm,
            Type.Function function,
            LoweringTargets.ArgumentBinding binding) {
        if (binding == null || cm.ownerType() == null || !cm.ownerType().staticTopLevel) {
            return false;
        }
        TypeDescriptor.Member sm = cm.ownerType().statics.get(cm.methodName());
        if (sm == null || !sm.isMethod() || sm.isMutable()) {
            return false;
        }
        if (cm.targetCallableId() > 0) {
            TypedCallable tc = tree.callable(cm.targetCallableId());
            if (tc != null
                    && tc.inFile()
                    && tc.isStaticMethod()
                    && tc.params().size() == binding.paramCount()) {
                LoweringTargets.FunctionSignature sig =
                        TypeHierarchyIndex.uninstantiatedSignature(function);
                lowering.setBabbleCallTarget(cm.nodeId(), cm.targetCallableId(), sig);
                lowering.markStaticMethodDirectCall(cm.nodeId());
                sink.onBabbleCallTarget(cm.astOrigin(), cm.targetCallableId(), sig, tree);
                return true;
            }
        }
        LoweringTargets.ExportedFunctionTarget ext =
                findExportedStaticMethod(cm.ownerType().id, cm.methodName(), -1);
        if (ext != null
                && binding.paramCount() == ext.signature().parameterKinds().length
                && (ext.signature().hasSpec() || ext.signature().isSpread())) {
            lowering.setExternalFunctionTarget(cm.nodeId(), ext);
            lowering.markStaticMethodDirectCall(cm.nodeId());
            sink.onExternalFunctionTarget(cm.astOrigin(), ext);
            return true;
        }
        return false;
    }

    private LoweringTargets.ExportedFunctionTarget findExportedStaticMethod(
            String typeId, String memberName, int overloadAltIndex) {
        if (typeId == null || memberName == null || tree.importedModules().isEmpty()) {
            return null;
        }
        Queue<ModuleDescriptor> queue = new ArrayDeque<>();
        Set<ModuleDescriptor> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ModuleDescriptor mod : tree.importedModules()) {
            if (mod != null && visited.add(mod)) {
                queue.add(mod);
            }
        }
        while (!queue.isEmpty()) {
            ModuleDescriptor mod = queue.poll();
            LoweringTargets.ExportedFunctionTarget found =
                    overloadAltIndex >= 0
                            ? mod.exportedStaticMethodOverload(typeId, memberName, overloadAltIndex)
                            : mod.exportedStaticMethod(typeId, memberName);
            if (found != null) {
                return ctx.isNonCyclicModule(mod) ? found : null;
            }
            for (ModuleDescriptor dep : mod.dependencies()) {
                if (dep != null && visited.add(dep)) {
                    queue.add(dep);
                }
            }
        }
        return null;
    }

    private void deriveCallCollection(TypedExpr.CallCollection cc) {
        if (!cc.safeNull()
                && cc.receiverKind() == TypedExpr.CollectionReceiverKind.LIST
                && "toArray".equals(cc.methodName())
                && cc.args().isEmpty()
                && cc.type() instanceof Type.Array resArr) {
            LoweringTargets.ArrayCreationTarget target =
                    buildArrayCreationTarget(LoweringTargets.ArrayCreationKind.FROM, resArr);
            lowering.setArrayCreationTarget(cc.nodeId(), target);
            sink.onArrayCreationTarget(cc.astOrigin(), target);
            return;
        }
        recordSpreadAdapts(cc.nodeId(), cc.astOrigin());
        if (cc.backingMethod() != null && cc.backingMethod().method() != null && !cc.safeNull()) {
            deriveJavaMethodCall(
                    cc.backingMethod().method(),
                    cc.isVarArgs(),
                    cc.receiver(),
                    cc.args(),
                    cc.nodeId(),
                    cc.astOrigin());
        }
    }

    private void deriveCallJava(TypedExpr.CallJava cj) {
        if (!cj.safeNull() && cj.hasReceiverSelector() && cj.receiver() != null) {
            if ("toArray".equals(cj.member().name())
                    && cj.args().isEmpty()
                    && cj.type() instanceof Type.Array resArr
                    && rawType(cj.receiver()) instanceof Type.JavaInstance ji
                    && java.util.List.class.isAssignableFrom(ji.type())) {
                LoweringTargets.ArrayCreationTarget target =
                        buildArrayCreationTarget(LoweringTargets.ArrayCreationKind.FROM, resArr);
                lowering.setArrayCreationTarget(cj.nodeId(), target);
                sink.onArrayCreationTarget(cj.astOrigin(), target);
                return;
            }
            if (deriveArrayOp(
                            cj.nodeId(),
                            cj.astOrigin(),
                            cj.receiver(),
                            cj.member().name(),
                            cj.args())
                    || SliceDispatchDeriver.derive(
                            cj.nodeId(),
                            cj.astOrigin(),
                            cj.receiver(),
                            cj.member().name(),
                            cj.args(),
                            lowering,
                            sink)) {
                return;
            }
        }
        recordSpreadAdapts(cj.nodeId(), cj.astOrigin());
        if (cj.member().method() != null && !cj.safeNull() && cj.hasReceiverSelector()) {
            if (Type.rangeElement(rawType(cj.receiver())) != null) {
                LoweringTargets.JavaCallTarget jct =
                        new LoweringTargets.JavaCallTarget(cj.member().method(), false, false);
                lowering.setJavaCallTarget(cj.nodeId(), jct);
                sink.onJavaCallTarget(cj.astOrigin(), jct);
                return;
            }
            deriveJavaMethodCall(
                    cj.member().method(),
                    cj.isVarArgs(),
                    cj.receiver(),
                    cj.args(),
                    cj.nodeId(),
                    cj.astOrigin());
        }
        if (cj.member().constructor() != null && !cj.safeNull()) {
            deriveJavaConstructor(
                    cj.member().constructor(),
                    cj.isVarArgs(),
                    cj.args(),
                    cj.nodeId(),
                    cj.astOrigin());
        }
    }

    private void deriveCallSuper(TypedExpr.CallSuper cs) {
        LoweringTargets.SpreadAdapt[] spreadAdapts =
                recordSpreadAdapts(cs.nodeId(), cs.astOrigin());
        Type callee = cs.calleeType();
        if (callee instanceof Type.Overloaded) {
            deriveOverloadCall(cs.nodeId(), cs.astOrigin(), null, null, cs.args(), spreadAdapts);
            return;
        }
        LoweringTargets.ArgumentBinding binding =
                deriveArgumentBinding(callee, cs.args(), cs.nodeId(), false, -1, -1, spreadAdapts);
        if (binding != null && binding.isPackRest()) {
            binding = null;
        }
        if (binding != null) {
            lowering.setArgumentBinding(cs.nodeId(), binding);
            sink.onArgumentBinding(cs.astOrigin(), binding);
        }
        if (callee instanceof Type.Function fn && hasNoValueTypeParameters(fn)) {
            deriveBabbleCall(fn, binding, cs.nodeId(), cs.astOrigin(), null);
        }
    }

    private void deriveInvokeValue(TypedExpr.InvokeValue iv) {
        TypedExpr calleeExpr = unwrapWiden(iv.calleeExpr());
        boolean safe = false;
        TypedExpr selRecv = null;
        String selName = null;
        if (calleeExpr instanceof TypedExpr.FieldRead fr) {
            safe = fr.safeNull();
            selRecv = fr.receiver();
            selName = fr.fieldName();
        } else if (calleeExpr instanceof TypedExpr.BoundMethod bm) {
            safe = bm.safeNull();
            selRecv = bm.receiver();
            selName = bm.methodName();
        } else if (calleeExpr instanceof TypedExpr.JavaFieldRead jfr) {
            safe = jfr.safeNull();
            selRecv = jfr.receiver();
            selName = jfr.fieldName();
        }
        if (!safe
                && iv.args().size() == 1
                && iv.args().get(0).namedParam() == null
                && iv.checkedType() == null
                && lowering.checkedType(iv.nodeId()) == null
                && calleeExpr instanceof TypedExpr.VarRef vr
                && vr.binding() == null
                && vr.refKind() == TypedExpr.VarRefKind.IMPLICIT
                && ("move".equals(vr.name()) || "freeze".equals(vr.name()))) {
            lowering.setBuiltinOwnershipCall(iv.nodeId(), vr.name());
            sink.onBuiltinOwnershipCall(iv.astOrigin(), vr.name());
            return;
        }
        if (!safe && selRecv != null) {
            if (deriveArrayOp(iv.nodeId(), iv.astOrigin(), selRecv, selName, iv.args())
                    || SliceDispatchDeriver.derive(
                            iv.nodeId(),
                            iv.astOrigin(),
                            selRecv,
                            selName,
                            iv.args(),
                            lowering,
                            sink)) {
                return;
            }
        }
        LoweringTargets.SpreadAdapt[] spreadAdapts =
                recordSpreadAdapts(iv.nodeId(), iv.astOrigin());
        if (facts.isModuleImportCall(iv.nodeId())) {
            return;
        }
        Type rawCallee = rawType(iv.calleeExpr());
        Type callee = safe && rawCallee != null ? Type.withoutNull(rawCallee) : rawCallee;
        if (!safe && callee instanceof Type.Overloaded) {
            deriveOverloadCall(
                    iv.nodeId(), iv.astOrigin(), selRecv, selName, iv.args(), spreadAdapts);
            return;
        }
        LoweringTargets.ArgumentBinding binding =
                deriveArgumentBinding(callee, iv.args(), iv.nodeId(), false, -1, -1, spreadAdapts);
        if (binding != null && binding.isPackRest()) {
            binding = null;
        }
        if (binding != null) {
            lowering.setArgumentBinding(iv.nodeId(), binding);
            sink.onArgumentBinding(iv.astOrigin(), binding);
        }
        if (safe || !(callee instanceof Type.Function function)) {
            return;
        }
        if (hasNoValueTypeParameters(function)) {
            deriveBabbleCall(function, binding, iv.nodeId(), iv.astOrigin(), iv.calleeExpr());
            if (selRecv != null) {
                deriveDirectClassMethodCall(iv.nodeId(), iv.astOrigin(), selRecv, selName, binding);
                deriveInterfaceCall(iv.nodeId(), iv.astOrigin(), selRecv, selName, binding);
            }
        } else if (iv.type() != Type.ERROR && selRecv != null) {
            deriveInterfaceCall(iv.nodeId(), iv.astOrigin(), selRecv, selName, binding);
        }
    }

    private LoweringTargets.SpreadAdapt[] recordSpreadAdapts(int nodeId, Object astOrigin) {
        LoweringTargets.SpreadAdapt[] adapts = facts.resolvedSpreadAdapts(nodeId);
        if (adapts != null) {
            lowering.setSpreadAdapts(nodeId, adapts);
            sink.onCallSpreadAdapts(astOrigin, adapts);
        }
        return adapts;
    }

    private void deriveDirectClassMethodCall(
            int siteNodeId,
            Object siteOrigin,
            TypedExpr receiver,
            String methodName,
            LoweringTargets.ArgumentBinding binding) {
        if (binding == null || receiver == null || methodName == null) {
            return;
        }
        TypedExpr unwrapped = unwrapWiden(receiver);
        if (unwrapped instanceof TypedExpr.SuperRef || unwrapped instanceof TypedExpr.ThisRef) {
            return;
        }
        recordDirectClassMethod(
                siteNodeId, siteOrigin, receiver, methodName, binding.paramCount(), false);
    }

    private void deriveOverloadCall(
            int nodeId,
            Object astOrigin,
            TypedExpr receiver,
            String memberName,
            List<TypedExpr.CallArg> arguments,
            LoweringTargets.SpreadAdapt[] spreadAdapts) {
        TypedOverloadResolution resolved = facts.resolvedOverloadCall(nodeId);
        if (resolved == null) {
            return;
        }
        PrimitiveKind callResultKind = PrimitiveKind.storageOf(resolved.resultType());
        if (!resolved.isSplit()) {
            Type.Function alt = resolved.altType();
            PrimitiveKind restKind = facts.resolvedRestKind(nodeId);
            LoweringTargets.ArgumentBinding binding =
                    ArgumentBinder.computeArgumentBinding(
                            alt.parameters(), arguments, restKind, spreadAdapts);
            if (binding != null) {
                lowering.setArgumentBinding(nodeId, binding);
                sink.onArgumentBinding(astOrigin, binding);
            }
            TypedLoweringData.OverloadCallTarget target =
                    buildOverloadTarget(
                            resolved.altIndex(),
                            alt,
                            resolved.exactSet(),
                            resolved.directCallableId(),
                            resolved.directTargetInFile(),
                            binding);
            if (target.exactSet() && hasNoValueTypeParameters(alt) && binding != null) {
                if (target.directCallableId() > 0) {
                    TypedCallable tc = tree.callable(target.directCallableId());
                    if (tc != null && tc.ownerTypeDeclId() < 0) {
                        lowering.setBabbleCallTarget(
                                nodeId, target.directCallableId(), target.signature());
                        sink.onBabbleCallTarget(
                                astOrigin, target.directCallableId(), target.signature(), tree);
                    } else if (tc != null
                            && tc.inFile()
                            && tc.isStaticMethod()
                            && receiver != null
                            && memberName != null
                            && rawType(receiver) instanceof Type.ClassValue cv
                            && cv.descriptor().staticTopLevel) {
                        TypeDescriptor.Member sm = cv.descriptor().statics.get(memberName);
                        if (sm != null && sm.isMethod() && !sm.isMutable()) {
                            lowering.setBabbleCallTarget(
                                    nodeId, target.directCallableId(), target.signature());
                            lowering.markStaticMethodDirectCall(nodeId);
                            sink.onBabbleCallTarget(
                                    astOrigin, target.directCallableId(), target.signature(), tree);
                        }
                    }
                } else if (receiver != null && memberName != null) {
                    Type recvType = rawType(receiver);
                    if (recvType instanceof Type.Module modType
                            && ctx.isNonCyclicModule(modType.module())) {
                        LoweringTargets.ExportedFunctionTarget ext =
                                modType.module()
                                        .exportedFunctionOverload(memberName, resolved.altIndex());
                        if (ext != null
                                && binding.paramCount() == ext.signature().parameterKinds().length
                                && (ext.signature().hasSpec() || ext.signature().isSpread())) {
                            lowering.setExternalFunctionTarget(nodeId, ext);
                            sink.onExternalFunctionTarget(astOrigin, ext);
                        }
                    } else if (recvType instanceof Type.ClassValue cv
                            && cv.descriptor().staticTopLevel) {
                        TypeDescriptor.Member sm = cv.descriptor().statics.get(memberName);
                        if (sm != null && sm.isMethod() && !sm.isMutable()) {
                            LoweringTargets.ExportedFunctionTarget ext =
                                    findExportedStaticMethod(
                                            cv.descriptor().id, memberName, resolved.altIndex());
                            if (ext != null
                                    && binding.paramCount()
                                            == ext.signature().parameterKinds().length
                                    && (ext.signature().hasSpec() || ext.signature().isSpread())) {
                                lowering.setExternalFunctionTarget(nodeId, ext);
                                lowering.markStaticMethodDirectCall(nodeId);
                                sink.onExternalFunctionTarget(astOrigin, ext);
                            }
                        }
                    }
                }
            }
            deriveOverloadedInterfaceCallTarget(
                    nodeId, astOrigin, receiver, memberName, resolved, alt, binding);
            TypedLoweringData.OverloadDispatchTarget dispatch =
                    new TypedLoweringData.OverloadDispatchTarget(target, null, callResultKind);
            lowering.setOverloadDispatch(nodeId, dispatch);
            sink.onOverloadDispatch(astOrigin, dispatch, tree);
            return;
        }
        List<TypedLoweringData.OverloadSplitBranch> branches =
                buildSplitBranches(resolved, arguments);
        TypedLoweringData.OverloadDispatchTarget dispatch =
                new TypedLoweringData.OverloadDispatchTarget(null, branches, callResultKind);
        lowering.setOverloadDispatch(nodeId, dispatch);
        sink.onOverloadDispatch(astOrigin, dispatch, tree);
    }

    private void deriveOverloadedInterfaceCallTarget(
            int nodeId,
            Object astOrigin,
            TypedExpr receiver,
            String memberName,
            TypedOverloadResolution resolved,
            Type.Function alt,
            LoweringTargets.ArgumentBinding binding) {
        if (binding == null
                || receiver == null
                || memberName == null
                || unwrapWiden(receiver) instanceof TypedExpr.SuperRef) {
            return;
        }
        Type recvType = rawType(receiver);
        TypeHierarchyIndex.OwnerMember found = findDeclaringInterfaceOnType(recvType, memberName);
        if (found == null) {
            return;
        }
        Type mt = ctx.memberType(found.owner(), found.member());
        if (!(mt instanceof Type.Overloaded ifaceOv)) {
            return;
        }
        int ifaceAltIdx =
                (recvType instanceof Type.Instance ri && ri.descriptor() == found.owner())
                        ? resolved.altIndex()
                        : OverloadSolver.selectAlternativeForFunction(
                                ctx.algebra(), ifaceOv, alt, false);
        if (ifaceAltIdx < 0 || ifaceAltIdx >= ifaceOv.alternatives().size()) {
            return;
        }
        LoweringTargets.FunctionSignature ifaceSig =
                TypeHierarchyIndex.uninstantiatedSignature(ifaceOv.alternatives().get(ifaceAltIdx));
        if (ifaceSig != null && binding.paramCount() == ifaceSig.parameterKinds().length) {
            LoweringTargets.InterfaceCallTarget target =
                    new LoweringTargets.InterfaceCallTarget(
                            found.owner().id,
                            found.member().name + "$" + ifaceAltIdx,
                            ifaceSig,
                            true);
            lowering.setInterfaceCallTarget(nodeId, target);
            sink.onInterfaceCallTarget(astOrigin, target);
        }
    }

    void publishOperatorOverloadDispatch(TypedExpr site, TypedOverloadResolution resolved) {
        PrimitiveKind callResultKind = PrimitiveKind.storageOf(resolved.resultType());
        if (!resolved.isSplit()) {
            TypedLoweringData.OverloadCallTarget target =
                    buildOverloadTarget(
                            resolved.altIndex(),
                            resolved.altType(),
                            resolved.exactSet(),
                            resolved.directCallableId(),
                            resolved.directTargetInFile(),
                            null);
            TypedLoweringData.OverloadDispatchTarget dispatch =
                    new TypedLoweringData.OverloadDispatchTarget(target, null, callResultKind);
            lowering.setOverloadDispatch(site.nodeId(), dispatch);
            sink.onOverloadDispatch(site.astOrigin(), dispatch, tree);
            if (target.directCallableId() <= 0 && site instanceof TypedExpr.BinaryOp bin) {
                String method = Operators.method(bin.op());
                Type left = rawType(bin.left());
                if (method != null
                        && left instanceof Type.Instance inst
                        && !inst.descriptor().isInterface()) {
                    LoweringTargets.FunctionSignature ovSig =
                            inst.descriptor()
                                    .overloadMethodSignatures
                                    .get(method + "$" + resolved.altIndex());
                    if (ovSig != null
                            && ovSig.parameterKinds().length == 1
                            && !ovSig.hasOptionalMask()
                            && ovSig.restIndex() < 0) {
                        String ovKey = method + "$" + resolved.altIndex();
                        LoweringTargets.DirectMethodTarget dmt =
                                new LoweringTargets.DirectMethodTarget(
                                        inst.descriptor().id,
                                        method,
                                        resolved.altIndex(),
                                        ovSig,
                                        inst.descriptor().kind == ClassShape.Kind.VALUE_CLASS,
                                        inst.descriptor().methodJvmNames.get(ovKey));
                        lowering.setDirectMethodTarget(site.nodeId(), dmt);
                        sink.onDirectMethodTarget(site.astOrigin(), dmt, -1, tree);
                    }
                }
            }
            return;
        }
        List<TypedLoweringData.OverloadSplitBranch> branches = buildSplitBranches(resolved, null);
        TypedLoweringData.OverloadDispatchTarget dispatch =
                new TypedLoweringData.OverloadDispatchTarget(null, branches, callResultKind);
        lowering.setOverloadDispatch(site.nodeId(), dispatch);
        sink.onOverloadDispatch(site.astOrigin(), dispatch, tree);
    }

    private TypedLoweringData.OverloadCallTarget buildOverloadTarget(
            int altIndex,
            Type.Function alt,
            boolean exactSet,
            int rawDirectCid,
            boolean directInFile,
            LoweringTargets.ArgumentBinding binding) {
        int directCid = directInFile && rawDirectCid > 0 ? rawDirectCid : -1;
        return new TypedLoweringData.OverloadCallTarget(
                altIndex,
                OverloadSolver.signatureKey(alt),
                exactSet,
                directCid,
                TypeHierarchyIndex.uninstantiatedSignature(alt),
                binding);
    }

    private List<TypedLoweringData.OverloadSplitBranch> buildSplitBranches(
            TypedOverloadResolution resolved, List<TypedExpr.CallArg> arguments) {
        List<TypedLoweringData.OverloadSplitBranch> branches =
                new ArrayList<>(resolved.splitBranches().size());
        for (TypedOverloadResolution.SplitBranch rb : resolved.splitBranches()) {
            Type.Function alt = rb.altType();
            LoweringTargets.ArgumentBinding binding =
                    arguments != null
                            ? ArgumentBinder.computeArgumentBinding(
                                    alt.parameters(), arguments, rb.restKind(), rb.spreadAdapts())
                            : null;
            TypedLoweringData.OverloadCallTarget target =
                    buildOverloadTarget(
                            rb.altIndex(),
                            alt,
                            rb.exactSet(),
                            rb.directCallableId(),
                            rb.directTargetInFile(),
                            binding);
            branches.add(
                    new TypedLoweringData.OverloadSplitBranch(
                            rb.checks(), target, PrimitiveKind.storageOf(rb.resultType())));
        }
        return List.copyOf(branches);
    }

    private LoweringTargets.ArgumentBinding deriveArgumentBinding(
            Type callee,
            List<TypedExpr.CallArg> arguments,
            int nodeId,
            boolean isDelegatingThis,
            int ownerTypeDeclId,
            int ctorIndex,
            LoweringTargets.SpreadAdapt[] spreadAdapts) {
        PrimitiveKind restKind = facts.resolvedRestKind(nodeId);
        if (callee instanceof Type.Function fn) {
            return ArgumentBinder.computeArgumentBinding(
                    fn.parameters(), arguments, restKind, spreadAdapts);
        }
        if (isDelegatingThis) {
            TypedTypeDecl ownerDecl = tree.typeDecl(ownerTypeDeclId);
            if (ownerDecl != null) {
                List<Type.Parameter> params =
                        ctx.constructorParameters(ownerDecl.typeDescriptor(), ctorIndex);
                return params != null
                        ? ArgumentBinder.computeArgumentBinding(
                                params, arguments, restKind, spreadAdapts)
                        : null;
            }
        }
        if (callee instanceof Type.ClassValue cv && !cv.descriptor().isInterface()) {
            int cIdx = Math.max(0, ctorIndex);
            List<Type.Parameter> params = ctx.constructorParameters(cv.descriptor(), cIdx);
            return params != null
                    ? ArgumentBinder.computeArgumentBinding(
                            params, arguments, restKind, spreadAdapts)
                    : null;
        }
        if (callee instanceof Type.Union union) {
            LoweringTargets.ArgumentBinding agreed = null;
            for (Type member : union.members()) {
                LoweringTargets.ArgumentBinding b =
                        deriveArgumentBinding(
                                member,
                                arguments,
                                nodeId,
                                isDelegatingThis,
                                ownerTypeDeclId,
                                ctorIndex,
                                spreadAdapts);
                if (b == null) {
                    return null;
                }
                if (agreed == null) {
                    agreed = b;
                } else if (!java.util.Arrays.equals(agreed.paramToArg(), b.paramToArg())
                        || agreed.restParam() != b.restParam()) {
                    return null;
                }
            }
            return agreed;
        }
        return null;
    }

    private record FixedArrayOp(LoweringTargets.ArrayOpKind kind, int arity) {}

    private static final Map<String, FixedArrayOp> ARRAY_BYTE_OPS =
            Map.ofEntries(
                    Map.entry("getU8", new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_U8, 1)),
                    Map.entry(
                            "getI16LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_I16_LE, 1)),
                    Map.entry(
                            "getI16BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_I16_BE, 1)),
                    Map.entry(
                            "getU16LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_U16_LE, 1)),
                    Map.entry(
                            "getU16BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_U16_BE, 1)),
                    Map.entry(
                            "getI32LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_I32_LE, 1)),
                    Map.entry(
                            "getI32BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_I32_BE, 1)),
                    Map.entry(
                            "getI64LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_I64_LE, 1)),
                    Map.entry(
                            "getI64BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_I64_BE, 1)),
                    Map.entry(
                            "getF32LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_F32_LE, 1)),
                    Map.entry(
                            "getF32BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_F32_BE, 1)),
                    Map.entry(
                            "getF64LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_F64_LE, 1)),
                    Map.entry(
                            "getF64BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.GET_F64_BE, 1)),
                    Map.entry(
                            "setI16LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_I16_LE, 2)),
                    Map.entry(
                            "setI16BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_I16_BE, 2)),
                    Map.entry(
                            "setI32LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_I32_LE, 2)),
                    Map.entry(
                            "setI32BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_I32_BE, 2)),
                    Map.entry(
                            "setI64LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_I64_LE, 2)),
                    Map.entry(
                            "setI64BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_I64_BE, 2)),
                    Map.entry(
                            "setF32LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_F32_LE, 2)),
                    Map.entry(
                            "setF32BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_F32_BE, 2)),
                    Map.entry(
                            "setF64LE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_F64_LE, 2)),
                    Map.entry(
                            "setF64BE",
                            new FixedArrayOp(LoweringTargets.ArrayOpKind.SET_F64_BE, 2)));

    private boolean deriveArrayOp(
            int nodeId,
            Object astOrigin,
            TypedExpr receiver,
            String name,
            List<TypedExpr.CallArg> arguments) {
        if (receiver == null || unwrapWiden(receiver) instanceof TypedExpr.SuperRef) {
            return false;
        }
        Type rawRecv = rawType(receiver);
        if (!(rawRecv instanceof Type.Array arr)) {
            return false;
        }
        boolean hasNamed = false;
        for (TypedExpr.CallArg arg : arguments) {
            if (arg.isSpread()) {
                return false;
            }
            if (arg.namedParam() != null) {
                hasNamed = true;
            }
        }
        int argc = arguments.size();
        LoweringTargets.ArrayOpKind kind =
                switch (name) {
                    case "size" -> !hasNamed && argc == 0 ? LoweringTargets.ArrayOpKind.SIZE : null;
                    case "get", "at" ->
                            !hasNamed && argc == 1 ? LoweringTargets.ArrayOpKind.GET : null;
                    case "set" -> !hasNamed && argc == 2 ? LoweringTargets.ArrayOpKind.SET : null;
                    case "fill" ->
                            !hasNamed && argc == 1
                                    ? LoweringTargets.ArrayOpKind.FILL_ALL
                                    : (argc >= 1 && argc <= 3
                                            ? LoweringTargets.ArrayOpKind.FILL_RANGE
                                            : null);
                    case "copyOf" ->
                            argc <= 1
                                    ? (CollectionCallChecker.hasDefaultElement(arr.element())
                                            ? LoweringTargets.ArrayOpKind.COPY_OF
                                            : LoweringTargets.ArrayOpKind.COPY_OF_STRICT)
                                    : null;
                    case "copyTo" ->
                            argc >= 1 && argc <= 4 ? LoweringTargets.ArrayOpKind.COPY_TO : null;
                    case "equals" ->
                            !hasNamed && argc == 1 ? LoweringTargets.ArrayOpKind.EQUALS : null;
                    case "mismatch" ->
                            !hasNamed && argc == 1 ? LoweringTargets.ArrayOpKind.MISMATCH : null;
                    case "hashCode" ->
                            !hasNamed && argc == 0 ? LoweringTargets.ArrayOpKind.HASH_CODE : null;
                    case "toString" ->
                            !hasNamed && argc == 0 ? LoweringTargets.ArrayOpKind.TO_STRING : null;
                    default -> {
                        FixedArrayOp byteOp =
                                Type.unrefined(arr.element()) == Type.BYTE
                                        ? ARRAY_BYTE_OPS.get(name)
                                        : null;
                        yield byteOp != null && !hasNamed && argc == byteOp.arity()
                                ? byteOp.kind()
                                : null;
                    }
                };
        if (kind == null) {
            return false;
        }
        Class<?> arrCls = JavaTypeBridge.checkedArrayClass(arr);
        LoweringTargets.ArrayOpTarget target =
                new LoweringTargets.ArrayOpTarget(
                        kind, PrimitiveKind.of(arr.element()), arrCls, arrCls.getComponentType());
        lowering.setArrayOpTarget(nodeId, target);
        sink.onArrayOpTarget(astOrigin, target);
        return true;
    }

    private boolean isApplicableJavaArg(Class<?> paramType, TypedExpr.CallArg arg) {
        Type argType = rawType(arg.expr());
        return arg.namedParam() == null
                && JavaApplicability.guaranteedApplicable(paramType, argType)
                && JavaTypeBridge.supportedStaticJavaArg(paramType, argType);
    }

    private boolean staticallyApplicable(
            Class<?>[] paramTypes, boolean varArgs, List<TypedExpr.CallArg> arguments) {
        if (!varArgs) {
            if (paramTypes.length != arguments.size()) {
                return false;
            }
            for (int i = 0; i < paramTypes.length; i++) {
                if (!isApplicableJavaArg(paramTypes[i], arguments.get(i))) {
                    return false;
                }
            }
            return true;
        }
        int fixed = paramTypes.length - 1;
        if (fixed < 0 || arguments.size() < fixed || !paramTypes[fixed].isArray()) {
            return false;
        }
        Class<?> comp = paramTypes[fixed].getComponentType();
        if (!JavaTypeBridge.isBytecodeAccessible(comp)) {
            return false;
        }
        for (int i = 0; i < fixed; i++) {
            if (!isApplicableJavaArg(paramTypes[i], arguments.get(i))) {
                return false;
            }
        }
        for (int i = fixed; i < arguments.size(); i++) {
            if (!isApplicableJavaArg(comp, arguments.get(i))) {
                return false;
            }
        }
        return true;
    }

    private void deriveJavaConstructor(
            Constructor<?> ctor,
            boolean varArgs,
            List<TypedExpr.CallArg> arguments,
            int nodeId,
            Object astOrigin) {
        Class<?> java = ctor.getDeclaringClass();
        if (Modifier.isPublic(ctor.getModifiers())
                && Modifier.isPublic(java.getModifiers())
                && JavaTypes.isAccessible(java)
                && staticallyApplicable(ctor.getParameterTypes(), varArgs, arguments)) {
            LoweringTargets.JavaConstructorTarget target =
                    new LoweringTargets.JavaConstructorTarget(ctor, varArgs);
            lowering.setJavaConstructorTarget(nodeId, target);
            sink.onJavaConstructorTarget(astOrigin, target);
        }
    }

    private void deriveJavaMethodCall(
            Method best,
            boolean varArgs,
            TypedExpr receiver,
            List<TypedExpr.CallArg> arguments,
            int nodeId,
            Object astOrigin) {
        if (receiver == null || unwrapWiden(receiver) instanceof TypedExpr.SuperRef) {
            return;
        }
        Type receiverType = rawType(receiver);
        while (receiverType instanceof Type.TypeVar tv
                && tv.bound() != null
                && tv.bound() != Type.ERROR) {
            receiverType = tv.bound();
        }
        boolean isJavaLike =
                receiverType instanceof Type.JavaClassValue
                        || receiverType instanceof Type.JavaInstance
                        || receiverType instanceof Type.Array
                        || receiverType == Type.STRING;
        if (!isJavaLike && receiverType instanceof Type.Intersection inter) {
            isJavaLike =
                    inter.members().stream()
                            .anyMatch(m ->
                                    m instanceof Type.JavaInstance
                                            || (m instanceof Type.Instance inst
                                                    && TypeAlgebra.implementsJava(
                                                            inst.descriptor(),
                                                            best.getDeclaringClass())));
        } else if (!isJavaLike && receiverType instanceof Type.Instance inst) {
            isJavaLike = TypeAlgebra.implementsJava(inst.descriptor(), best.getDeclaringClass());
        }
        if (!isJavaLike) {
            return;
        }
        Method accessible = JavaTypes.accessible(best);
        if (accessible == null
                || !Modifier.isPublic(accessible.getModifiers())
                || !Modifier.isPublic(accessible.getDeclaringClass().getModifiers())
                || !JavaTypes.isAccessible(accessible.getDeclaringClass())
                || !JavaTypeBridge.isBytecodeAccessible(accessible.getReturnType())) {
            return;
        }
        boolean isStatic = Modifier.isStatic(accessible.getModifiers());
        if ((receiverType instanceof Type.JavaClassValue && !isStatic)
                || !staticallyApplicable(accessible.getParameterTypes(), varArgs, arguments)) {
            return;
        }
        boolean unwrapReceiver = !isStatic && receiverType != Type.STRING;
        LoweringTargets.JavaCallTarget target =
                new LoweringTargets.JavaCallTarget(accessible, isStatic, unwrapReceiver, varArgs);
        lowering.setJavaCallTarget(nodeId, target);
        sink.onJavaCallTarget(astOrigin, target);
    }

    private static boolean hasNoValueTypeParameters(Type.Function fn) {
        for (Type.TypeVar tp : fn.typeParameters()) {
            if (tp.kind() != Type.TypeVar.Kind.DIM) {
                return false;
            }
        }
        return true;
    }

    private int resolveLocalBabbleTarget(Type.Function function, TypedExpr rawCalleeExpr) {
        TypedExpr calleeExpr = unwrapSingleExprBlock(rawCalleeExpr);
        int litCid = facts.functionLiteralId(function);
        if (calleeExpr instanceof TypedExpr.TypeApplyExpr ta) {
            TypedExpr inner = unwrapSingleExprBlock(ta.target());
            Type orig = inner != null ? rawType(inner) : null;
            if (orig instanceof Type.Function origFn && hasNoValueTypeParameters(origFn)) {
                calleeExpr = inner;
                if (litCid <= 0) {
                    litCid = facts.functionLiteralId(origFn);
                }
            }
        }
        TypedCallable litCallable = litCid > 0 ? tree.callable(litCid) : null;
        if (litCallable != null && litCallable.inFile() && litCallable.ownerTypeDeclId() < 0) {
            if (calleeExpr instanceof TypedExpr.Lambda lam && lam.callableId() == litCid) {
                return litCid;
            }
            if (calleeExpr instanceof TypedExpr.VarRef vr && vr.binding() != null) {
                BindingInfo bi = tree.bindingInfo(vr.binding());
                if (bi != null
                        && bi.inFile()
                        && !bi.isReassigned()
                        && tree.boundCallableId(vr.binding()) == litCid) {
                    return litCid;
                }
            }
        }
        return -1;
    }

    private void deriveBabbleCall(
            Type.Function function,
            LoweringTargets.ArgumentBinding binding,
            int nodeId,
            Object astOrigin,
            TypedExpr rawCalleeExpr) {
        if (binding == null) {
            int targetCallableId = resolveLocalBabbleTarget(function, rawCalleeExpr);
            if (targetCallableId > 0) {
                lowering.setBabbleCallTarget(nodeId, targetCallableId, null);
                sink.onBabbleCallTarget(astOrigin, targetCallableId, null, tree);
            }
            return;
        }
        List<Type.Parameter> params = function.parameters();
        int paramCount = params.size();
        PrimitiveKind[] paramKinds = new PrimitiveKind[paramCount];
        boolean hasPrimitive = false;
        int slots = 0;
        int optionalParamBits = 0;
        int optionalCount = 0;
        for (int i = 0; i < paramCount; i++) {
            Type.Parameter p = params.get(i);
            PrimitiveKind kind = p.rest() ? PrimitiveKind.NONE : PrimitiveKind.storageOf(p.type());
            paramKinds[i] = kind;
            slots += kind.slots();
            if (kind.isPrimitive()) {
                hasPrimitive = true;
            }
            if (p.optional()) {
                optionalCount++;
                if (i < 32) {
                    optionalParamBits |= (1 << i);
                }
            }
        }
        PrimitiveKind returnKind = PrimitiveKind.storageOf(function.result());
        if (returnKind.isPrimitive()) {
            hasPrimitive = true;
        }
        if (slots <= 200) {
            TypedExpr calleeExpr = unwrapSingleExprBlock(rawCalleeExpr);
            int targetCallableId = resolveLocalBabbleTarget(function, rawCalleeExpr);
            if (targetCallableId < 0
                    && calleeExpr instanceof TypedExpr.FieldRead fr
                    && !fr.safeNull()
                    && fr.receiver() != null
                    && rawType(fr.receiver()) instanceof Type.Module modType) {
                ModuleDescriptor targetMod = modType.module();
                if (ctx.isNonCyclicModule(targetMod)) {
                    LoweringTargets.ExportedFunctionTarget ext =
                            targetMod.exportedFunction(fr.fieldName());
                    if (ext != null
                            && binding.paramCount() == ext.signature().parameterKinds().length
                            && (ext.signature().hasSpec() || ext.signature().isSpread())) {
                        lowering.setExternalFunctionTarget(nodeId, ext);
                        sink.onExternalFunctionTarget(astOrigin, ext);
                    }
                }
            }
            boolean canUseTypedIndy =
                    hasPrimitive
                            && !binding.hasRest()
                            && optionalCount <= 32
                            && (!binding.hasOmitted() || paramCount <= 32);
            LoweringTargets.FunctionSignature sig =
                    canUseTypedIndy
                            ? new LoweringTargets.FunctionSignature(
                                    paramKinds, returnKind, optionalParamBits)
                            : null;
            if (targetCallableId > 0 || sig != null) {
                lowering.setBabbleCallTarget(nodeId, targetCallableId, sig);
                sink.onBabbleCallTarget(astOrigin, targetCallableId, sig, tree);
            }
        }
    }

    private void deriveInterfaceCall(
            int nodeId,
            Object astOrigin,
            TypedExpr receiver,
            String memberName,
            LoweringTargets.ArgumentBinding binding) {
        if (binding == null
                || receiver == null
                || memberName == null
                || unwrapWiden(receiver) instanceof TypedExpr.SuperRef) {
            return;
        }
        TypeHierarchyIndex.OwnerMember found =
                findDeclaringInterfaceOnType(rawType(receiver), memberName);
        LoweringTargets.InterfaceCallTarget target =
                buildInterfaceCallTarget(found, binding.paramCount());
        if (target != null) {
            lowering.setInterfaceCallTarget(nodeId, target);
            sink.onInterfaceCallTarget(astOrigin, target);
        }
    }

    private record FoundInterfaceWithType(
            TypeHierarchyIndex.OwnerMember found, Type substitutedType) {}

    private TypeHierarchyIndex.OwnerMember findDeclaringInterfaceOnType(
            Type recv, String memberName) {
        FoundInterfaceWithType best = findBestInterfaceMember(recv, memberName);
        return best != null ? best.found() : null;
    }

    private FoundInterfaceWithType findBestInterfaceMember(Type recv, String memberName) {
        while (recv instanceof Type.TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            recv = tv.bound();
        }
        if (recv instanceof Type.Instance recvInst && recvInst.descriptor().isInterface()) {
            TypeHierarchyIndex.OwnerMember found =
                    hierarchy.findDeclaringInterfaceMember(recvInst.descriptor(), memberName);
            if (found == null) {
                return null;
            }
            Type subType = hierarchy.substitutedMemberType(recvInst, found.owner(), found.member());
            return new FoundInterfaceWithType(found, subType);
        }
        if (recv instanceof Type.Intersection inter) {
            FoundInterfaceWithType best = null;
            for (Type member : inter.members()) {
                FoundInterfaceWithType cand = findBestInterfaceMember(member, memberName);
                if (cand == null) {
                    continue;
                }
                if (best == null) {
                    best = cand;
                } else if (!cand.substitutedType().equals(best.substitutedType())
                        && ctx.algebra().assignable(cand.substitutedType(), best.substitutedType())
                        && !ctx.algebra()
                                .assignable(best.substitutedType(), cand.substitutedType())) {
                    best = cand;
                }
            }
            return best;
        }
        return null;
    }

    static Method resolveRangeJavaMethod(Type elem, String name, int argCount) {
        RangeOps ops = RangeOps.of(elem);
        Method m =
                switch (name) {
                    case "start" -> ops.start;
                    case "end" -> ops.end;
                    case "inclusive" -> RANGE_INCLUSIVE;
                    case "isEmpty" -> RANGE_IS_EMPTY;
                    case "contains" -> ops.contains;
                    case "step" -> ops.step;
                    case "reversed" -> ops.reversed;
                    case "iterator" -> ops.iterator;
                    case "equals" -> OBJECT_EQUALS;
                    case "hashCode" -> OBJECT_HASH_CODE;
                    case "toString" -> OBJECT_TO_STRING;
                    default -> null;
                };
        return m != null && m.getParameterCount() == argCount ? m : null;
    }

    LoweringTargets.InterfaceCallTarget deriveZeroArgInterfaceTarget(
            Type.Instance inst, String memberName) {
        if (inst == null || !inst.descriptor().isInterface()) {
            return null;
        }
        return buildInterfaceCallTarget(
                hierarchy.findDeclaringInterfaceMember(inst.descriptor(), memberName), 0);
    }

    private LoweringTargets.InterfaceCallTarget buildInterfaceCallTarget(
            TypeHierarchyIndex.OwnerMember found, int expectedArity) {
        if (found == null) {
            return null;
        }
        Type mt = ctx.memberType(found.owner(), found.member());
        if (!(mt instanceof Type.Function uninstFn)
                || uninstFn.parameters().size() != expectedArity) {
            return null;
        }
        LoweringTargets.FunctionSignature sig =
                TypeHierarchyIndex.uninstantiatedSignature(uninstFn);
        if (sig == null) {
            return null;
        }
        return new LoweringTargets.InterfaceCallTarget(
                found.owner().id, found.member().name, sig, true);
    }

    static TypedExpr unwrapWiden(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Widen w) {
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
        while (cur instanceof TypedExpr.Block b && b.statements().size() == 1) {
            cur = unwrapWiden(b.statements().get(0));
        }
        return cur;
    }

    private static boolean isEligibleExportedConstant(Type exportType, Object rawConst) {
        if (exportType == null || rawConst == null) {
            return false;
        }
        Type t = Type.unrefined(exportType);
        if (PrimitiveKind.storageOf(t).isPrimitive()) {
            return rawConst instanceof Number
                    || rawConst instanceof Boolean
                    || rawConst instanceof Character;
        }
        if (t == Type.STRING) {
            return rawConst instanceof String;
        }
        if (t == Type.NULL) {
            return rawConst == ModuleDescriptor.ExportedNullConstant.INSTANCE;
        }
        if (t instanceof Type.Instance inst && inst.descriptor().isEnum()) {
            return rawConst instanceof ModuleDescriptor.ExportedEnumConstant eec
                    && eec.jvmName() != null
                    && inst.descriptor().id.equals(eec.typeId());
        }
        return false;
    }
}
