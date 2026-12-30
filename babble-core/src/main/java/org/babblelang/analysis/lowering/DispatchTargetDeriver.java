package org.babblelang.analysis.lowering;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.ArgumentBinder;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.ResolvedTarget;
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
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OverloadSolver;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.Operators;

/**
 * AST-free, reflection-free post-typecheck lowering publisher translating pre-resolved {@link
 * ResolvedTarget} metadata on {@link TypedExpr} nodes (combined with post-{@code FieldInitAnalysis}
 * and {@link TypeHierarchyIndex} class/interface descriptors) into {@link TypedLoweringData} and
 * {@link LoweringSink} ({@code RM001}, {@code RM003}, {@code BIP021}, {@code BIP053-I1}, {@code
 * BIP098-D6}).
 */
final class DispatchTargetDeriver {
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
     * Publishes the lowering target of every selection, field write, operator method, and call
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
                    publishMemberRead(
                            fr.nodeId(), fr.astOrigin(), fr.safeNull(), fr.resolvedTarget());
            case TypedExpr.BoundMethod bm ->
                    publishMemberRead(
                            bm.nodeId(), bm.astOrigin(), bm.safeNull(), bm.resolvedTarget());
            case TypedExpr.JavaFieldRead jfr ->
                    publishMemberRead(
                            jfr.nodeId(), jfr.astOrigin(), jfr.safeNull(), jfr.resolvedTarget());
            case TypedExpr.JavaFieldWrite jfw ->
                    publishFieldWrite(jfw.nodeId(), jfw.astOrigin(), jfw.resolvedTarget());
            case TypedExpr.FieldWrite fw -> {
                publishFieldWrite(fw.nodeId(), fw.astOrigin(), fw.resolvedTarget());
                if (fw.isThisReceiver()
                        && fw.receiver().type() instanceof InstanceType inst
                        && isOwnedField(inst, fw.fieldName())) {
                    lowering.setBuiltinOwnershipCall(
                            fw.nodeId(), ResolvedTarget.Call.BuiltinOwnership.PUT);
                    sink.onBuiltinOwnershipCall(
                            fw.astOrigin(), ResolvedTarget.Call.BuiltinOwnership.PUT);
                }
            }
            case TypedExpr.ArrayNew an -> publishArrayNew(an);
            case TypedExpr.SeqOp so -> publishSeqOp(so);
            case TypedExpr.NewBabble nb -> publishNewBabble(nb);
            case TypedExpr.CallBabble cb -> publishCallBabble(cb);
            case TypedExpr.CallMethod cm -> publishCallMethod(cm);
            case TypedExpr.CallJava cj -> publishCallJava(cj);
            case TypedExpr.CallCollection cc -> publishCallCollection(cc);
            case TypedExpr.CallSuper cs -> publishCallSuper(cs);
            case TypedExpr.InvokeValue iv -> publishInvokeValue(iv);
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

    private void publishMemberRead(
            int nodeId, Object astOrigin, boolean safe, ResolvedTarget.Member memberTarget) {
        if (safe || memberTarget == null) {
            return;
        }
        switch (memberTarget) {
            case ResolvedTarget.Member.ModuleExport me -> {
                ModuleDescriptor targetMod = me.module();
                boolean defInit = ctx.isNonCyclicNonDynamicTarget(targetMod);
                Object rawConst = defInit ? targetMod.exportedConstant(me.exportName()) : null;
                Object constVal =
                        isEligibleExportedConstant(me.exportType(), rawConst) ? rawConst : null;
                boolean nonNullExport = isStrictlyNonNullType(me.exportType());
                LoweringTargets.ModuleExportTarget target =
                        new LoweringTargets.ModuleExportTarget(
                                me.exportIndex(),
                                me.exportName(),
                                targetMod.name(),
                                targetMod.moduleKey(),
                                defInit,
                                constVal,
                                nonNullExport);
                lowering.setModuleExportTarget(nodeId, target);
                sink.onModuleExportTarget(astOrigin, target);
            }
            case ResolvedTarget.Member.PublicStaticDef ignored -> {
                lowering.markPublicStaticDefSelect(nodeId);
                sink.onPublicStaticDefSelect(astOrigin);
            }
            case ResolvedTarget.Member.JavaField jf -> {
                lowering.setJavaFieldTarget(nodeId, jf.target());
                sink.onJavaFieldTarget(astOrigin, jf.target());
            }
            case ResolvedTarget.Member.ClassField cf ->
                    publishClassFieldTarget(
                            nodeId,
                            astOrigin,
                            cf,
                            cf.owner().kind == ClassShape.Kind.VALUE_CLASS || !cf.mutable());
        }
    }

    private static boolean isOwnedField(InstanceType inst, String name) {
        TypeDescriptor.Member member = inst.descriptor().findMember(name);
        return member != null && member.capability != null && member.capability.isUnique();
    }

    static boolean isStrictlyNonNullType(Type type) {
        Type cur = type;
        int guard = 0;
        while (cur instanceof Type.TypeAlias ta && guard++ < 16) {
            cur = ta.aliased();
        }
        return cur != null && cur != Type.ERROR && cur != Type.NOTHING && !Type.admitsNull(cur);
    }

    private void publishFieldWrite(
            int nodeId, Object astOrigin, ResolvedTarget.Member memberTarget) {
        if (memberTarget == null) {
            return;
        }
        switch (memberTarget) {
            case ResolvedTarget.Member.JavaField jf -> {
                lowering.setJavaFieldTarget(nodeId, jf.target());
                sink.onJavaFieldTarget(astOrigin, jf.target());
            }
            case ResolvedTarget.Member.ClassField cf ->
                    publishClassFieldTarget(nodeId, astOrigin, cf, false);
            default -> {}
        }
    }

    private void publishClassFieldTarget(
            int nodeId,
            Object astOrigin,
            ResolvedTarget.Member.ClassField cf,
            boolean immutableField) {
        TypeDescriptor owner = cf.owner();
        String name = cf.fieldName();
        PrimitiveKind fk = owner.memberKinds.getOrDefault(name, PrimitiveKind.NONE);
        boolean defDefined = owner.definiteFields.contains(name);
        String fieldDesc =
                owner.memberNominalDescriptors.getOrDefault(
                        name, NominalRefTypes.primitiveDesc(fk));
        boolean nonNullField = fk.isPrimitive() || owner.nonNullFields.contains(name);
        TypeDescriptor.Member member = owner.findMember(name);
        org.babblelang.analysis.model.CoreCollectionSpec defaultColKind =
                member != null ? member.defaultCollectionKind : null;
        LoweringTargets.ClassFieldTarget cft =
                new LoweringTargets.ClassFieldTarget(
                        owner.id,
                        name,
                        cf.memberIndex(),
                        fk,
                        immutableField,
                        defDefined,
                        fieldDesc,
                        nonNullField,
                        defaultColKind);
        lowering.setClassFieldTarget(nodeId, cft);
        sink.onClassFieldTarget(astOrigin, cft);
    }

    private void publishArrayNew(TypedExpr.ArrayNew an) {
        if (an.creationKind() == null || !(an.type() instanceof Type.Array resultArr)) {
            return;
        }
        LoweringTargets.ArrayCreationTarget target =
                buildArrayCreationTarget(an.creationKind(), resultArr);
        lowering.setArrayCreationTarget(an.nodeId(), target);
        sink.onArrayCreationTarget(an.astOrigin(), target);
    }

    private void publishSeqOp(TypedExpr.SeqOp so) {
        if (so.plan() == null || !so.plan().isFactory() || so.plan().elemType() == null) {
            return;
        }
        LoweringTargets.ArrayCreationTarget target =
                buildArrayCreationTarget(
                        LoweringTargets.ArrayCreationKind.SIZE,
                        new Type.Array(so.plan().elemType()));
        lowering.setArrayCreationTarget(so.nodeId(), target);
        sink.onArrayCreationTarget(so.astOrigin(), target);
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
            while (cur instanceof Type.Array nestedArr && nestedArr.isRank1()) {
                dims++;
                cur = Type.withoutNull(nestedArr.element());
            }
            if (cur instanceof InstanceType inst) {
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

    private void publishNewBabble(TypedExpr.NewBabble nb) {
        publishSpreadAdapts(nb.nodeId(), nb.astOrigin(), nb.spreadAdapts());
        LoweringTargets.ArgumentBinding binding = nb.argBinding();
        publishArgumentBinding(nb.nodeId(), nb.astOrigin(), binding);
        Type callee = TypedExpr.rawType(nb.classExpr());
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

    private void publishCallBabble(TypedExpr.CallBabble cb) {
        publishSpreadAdapts(cb.nodeId(), cb.astOrigin(), cb.spreadAdapts());
        switch (cb.resolvedTarget()) {
            case ResolvedTarget.Call.ModuleImport ignored -> {}
            case ResolvedTarget.Call.Overload ov ->
                    publishOverloadCall(
                            cb.nodeId(),
                            cb.astOrigin(),
                            null,
                            null,
                            cb.args(),
                            cb.spreadAdapts(),
                            ov);
            case ResolvedTarget.Call.Babble babble -> {
                publishArgumentBinding(cb.nodeId(), cb.astOrigin(), cb.argBinding());
                deriveBabbleCall(
                        babble.function(),
                        cb.argBinding(),
                        cb.nodeId(),
                        cb.astOrigin(),
                        cb.calleeExpr());
            }
            case null, default ->
                    publishArgumentBinding(cb.nodeId(), cb.astOrigin(), cb.argBinding());
        }
    }

    private void publishCallMethod(TypedExpr.CallMethod cm) {
        if (cm.markPublicStaticDefSelect()) {
            lowering.markPublicStaticDefSelect(cm.nodeId());
            sink.onPublicStaticDefSelect(cm.calleeAstOrigin());
        }
        publishSpreadAdapts(cm.nodeId(), cm.astOrigin(), cm.spreadAdapts());
        if (!cm.safeNull() && cm.resolvedTarget() instanceof ResolvedTarget.Call.Overload ov) {
            publishOverloadCall(
                    cm.nodeId(),
                    cm.astOrigin(),
                    cm.receiver(),
                    cm.methodName(),
                    cm.args(),
                    cm.spreadAdapts(),
                    ov);
            return;
        }
        LoweringTargets.ArgumentBinding binding = cm.argBinding();
        publishArgumentBinding(cm.nodeId(), cm.astOrigin(), binding);
        if (cm.safeNull()) {
            return;
        }
        if (cm.resolvedTarget() instanceof ResolvedTarget.Call.Babble babble) {
            FunctionType function = babble.function();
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
        } else if (cm.type() != Type.ERROR
                && !cm.isStatic()
                && cm.calleeType() instanceof FunctionType) {
            deriveInterfaceCall(
                    cm.nodeId(), cm.astOrigin(), cm.receiver(), cm.methodName(), binding);
        }
    }

    private void publishCallCollection(TypedExpr.CallCollection cc) {
        if (cc.resolvedTarget() instanceof ResolvedTarget.Call.ListToArray lta) {
            LoweringTargets.ArrayCreationTarget target =
                    buildArrayCreationTarget(
                            LoweringTargets.ArrayCreationKind.FROM, lta.resultArray());
            lowering.setArrayCreationTarget(cc.nodeId(), target);
            sink.onArrayCreationTarget(cc.astOrigin(), target);
            return;
        }
        publishSpreadAdapts(cc.nodeId(), cc.astOrigin(), cc.spreadAdapts());
        if (cc.resolvedTarget() instanceof ResolvedTarget.Call.JavaMethod jm) {
            lowering.setJavaCallTarget(cc.nodeId(), jm.target());
            sink.onJavaCallTarget(cc.astOrigin(), jm.target());
        }
    }

    private void publishCallJava(TypedExpr.CallJava cj) {
        switch (cj.resolvedTarget()) {
            case ResolvedTarget.Call.ListToArray lta -> {
                LoweringTargets.ArrayCreationTarget target =
                        buildArrayCreationTarget(
                                LoweringTargets.ArrayCreationKind.FROM, lta.resultArray());
                lowering.setArrayCreationTarget(cj.nodeId(), target);
                sink.onArrayCreationTarget(cj.astOrigin(), target);
            }
            case ResolvedTarget.Call.ArrayOp aop -> {
                lowering.setArrayOpTarget(cj.nodeId(), aop.target());
                sink.onArrayOpTarget(cj.astOrigin(), aop.target());
            }
            case ResolvedTarget.Call.SliceOp sop -> {
                lowering.setSliceOpTarget(cj.nodeId(), sop.target());
                sink.onSliceOpTarget(cj.astOrigin(), sop.target());
            }
            case ResolvedTarget.Call.JavaMethod jm -> {
                publishSpreadAdapts(cj.nodeId(), cj.astOrigin(), cj.spreadAdapts());
                lowering.setJavaCallTarget(cj.nodeId(), jm.target());
                sink.onJavaCallTarget(cj.astOrigin(), jm.target());
            }
            case ResolvedTarget.Call.JavaConstructor jc -> {
                publishSpreadAdapts(cj.nodeId(), cj.astOrigin(), cj.spreadAdapts());
                lowering.setJavaConstructorTarget(cj.nodeId(), jc.target());
                sink.onJavaConstructorTarget(cj.astOrigin(), jc.target());
            }
            case null, default ->
                    publishSpreadAdapts(cj.nodeId(), cj.astOrigin(), cj.spreadAdapts());
        }
    }

    private void publishCallSuper(TypedExpr.CallSuper cs) {
        publishSpreadAdapts(cs.nodeId(), cs.astOrigin(), cs.spreadAdapts());
        if (cs.resolvedTarget() instanceof ResolvedTarget.Call.Overload ov) {
            publishOverloadCall(
                    cs.nodeId(), cs.astOrigin(), null, null, cs.args(), cs.spreadAdapts(), ov);
            return;
        }
        publishArgumentBinding(cs.nodeId(), cs.astOrigin(), cs.argBinding());
        if (cs.resolvedTarget() instanceof ResolvedTarget.Call.Babble babble) {
            deriveBabbleCall(babble.function(), cs.argBinding(), cs.nodeId(), cs.astOrigin(), null);
        }
    }

    private void publishInvokeValue(TypedExpr.InvokeValue iv) {
        switch (iv.resolvedTarget()) {
            case ResolvedTarget.Call.BuiltinOwnership bo -> {
                lowering.setBuiltinOwnershipCall(iv.nodeId(), bo.name());
                sink.onBuiltinOwnershipCall(iv.astOrigin(), bo.name());
                return;
            }
            case ResolvedTarget.Call.ArrayOp aop -> {
                lowering.setArrayOpTarget(iv.nodeId(), aop.target());
                sink.onArrayOpTarget(iv.astOrigin(), aop.target());
                return;
            }
            case ResolvedTarget.Call.SliceOp sop -> {
                lowering.setSliceOpTarget(iv.nodeId(), sop.target());
                sink.onSliceOpTarget(iv.astOrigin(), sop.target());
                return;
            }
            case null, default -> {}
        }
        publishSpreadAdapts(iv.nodeId(), iv.astOrigin(), iv.spreadAdapts());
        if (iv.resolvedTarget() instanceof ResolvedTarget.Call.ModuleImport) {
            return;
        }
        TypedExpr calleeExpr = TypedExpr.unwrapWiden(iv.calleeExpr());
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
        if (!safe && iv.resolvedTarget() instanceof ResolvedTarget.Call.Overload ov) {
            publishOverloadCall(
                    iv.nodeId(),
                    iv.astOrigin(),
                    selRecv,
                    selName,
                    iv.args(),
                    iv.spreadAdapts(),
                    ov);
            return;
        }
        LoweringTargets.ArgumentBinding binding = iv.argBinding();
        publishArgumentBinding(iv.nodeId(), iv.astOrigin(), binding);
        if (safe) {
            return;
        }
        if (iv.resolvedTarget() instanceof ResolvedTarget.Call.Babble babble) {
            deriveBabbleCall(
                    babble.function(), binding, iv.nodeId(), iv.astOrigin(), iv.calleeExpr());
            if (selRecv != null) {
                deriveDirectClassMethodCall(iv.nodeId(), iv.astOrigin(), selRecv, selName, binding);
                deriveInterfaceCall(iv.nodeId(), iv.astOrigin(), selRecv, selName, binding);
            }
        } else if (iv.type() != Type.ERROR
                && selRecv != null
                && TypedExpr.rawType(iv.calleeExpr()) instanceof FunctionType) {
            deriveInterfaceCall(iv.nodeId(), iv.astOrigin(), selRecv, selName, binding);
        }
    }

    private void publishSpreadAdapts(
            int nodeId, Object astOrigin, LoweringTargets.SpreadAdapt[] adapts) {
        if (adapts != null) {
            lowering.setSpreadAdapts(nodeId, adapts);
            sink.onCallSpreadAdapts(astOrigin, adapts);
        }
    }

    private void publishArgumentBinding(
            int nodeId, Object astOrigin, LoweringTargets.ArgumentBinding binding) {
        if (binding != null) {
            lowering.setArgumentBinding(nodeId, binding);
            sink.onArgumentBinding(astOrigin, binding);
        }
    }

    private boolean deriveStaticMethodCall(
            TypedExpr.CallMethod cm,
            FunctionType function,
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
        Type left = TypedExpr.rawType(recvExpr);
        if (!(left instanceof InstanceType inst) || inst.descriptor().isInterface()) {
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

    private void deriveDirectClassMethodCall(
            int siteNodeId,
            Object siteOrigin,
            TypedExpr receiver,
            String methodName,
            LoweringTargets.ArgumentBinding binding) {
        if (binding == null || receiver == null || methodName == null) {
            return;
        }
        TypedExpr unwrapped = TypedExpr.unwrapWiden(receiver);
        if (unwrapped instanceof TypedExpr.SuperRef || unwrapped instanceof TypedExpr.ThisRef) {
            return;
        }
        recordDirectClassMethod(
                siteNodeId, siteOrigin, receiver, methodName, binding.paramCount(), false);
    }

    private void publishOverloadCall(
            int nodeId,
            Object astOrigin,
            TypedExpr receiver,
            String memberName,
            List<TypedExpr.CallArg> arguments,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            ResolvedTarget.Call.Overload overload) {
        TypedOverloadResolution resolved = overload.resolution();
        if (resolved == null) {
            return;
        }
        PrimitiveKind callResultKind = PrimitiveKind.storageOf(resolved.resultType());
        if (!resolved.isSplit()) {
            FunctionType alt = resolved.altType();
            LoweringTargets.ArgumentBinding binding =
                    ArgumentBinder.computeArgumentBinding(
                            alt.parameters(), arguments, overload.restKind(), spreadAdapts);
            publishArgumentBinding(nodeId, astOrigin, binding);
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
                            && TypedExpr.rawType(receiver) instanceof Type.ClassValue cv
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
                    Type recvType = TypedExpr.rawType(receiver);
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
            if (binding != null
                    && receiver != null
                    && memberName != null
                    && !(TypedExpr.unwrapWiden(receiver) instanceof TypedExpr.SuperRef)) {
                LoweringTargets.InterfaceCallTarget ifaceTarget =
                        hierarchy.resolveOverloadedInterfaceCallTarget(
                                TypedExpr.rawType(receiver),
                                memberName,
                                resolved.altIndex(),
                                alt,
                                binding.paramCount());
                if (ifaceTarget != null) {
                    lowering.setInterfaceCallTarget(nodeId, ifaceTarget);
                    sink.onInterfaceCallTarget(astOrigin, ifaceTarget);
                }
            }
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
                Type left = TypedExpr.rawType(bin.left());
                if (method != null
                        && left instanceof InstanceType inst
                        && !inst.descriptor().isInterface()) {
                    String ovKey = method + "$" + resolved.altIndex();
                    LoweringTargets.FunctionSignature ovSig =
                            inst.descriptor().overloadMethodSignatures.get(ovKey);
                    if (ovSig != null
                            && ovSig.parameterKinds().length == 1
                            && !ovSig.hasOptionalMask()
                            && ovSig.restIndex() < 0) {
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
            FunctionType alt,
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
            FunctionType alt = rb.altType();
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

    private static boolean hasNoValueTypeParameters(FunctionType fn) {
        for (TypeVar tp : fn.typeParameters()) {
            if (tp.kind() != TypeVar.Kind.DIM) {
                return false;
            }
        }
        return true;
    }

    private int resolveLocalBabbleTarget(FunctionType function, TypedExpr rawCalleeExpr) {
        TypedExpr calleeExpr = TypedExpr.unwrapSingleExprBlock(rawCalleeExpr);
        int litCid = facts.functionLiteralId(function);
        if (calleeExpr instanceof TypedExpr.TypeApplyExpr ta) {
            TypedExpr inner = TypedExpr.unwrapSingleExprBlock(ta.target());
            Type orig = inner != null ? TypedExpr.rawType(inner) : null;
            if (orig instanceof FunctionType origFn && hasNoValueTypeParameters(origFn)) {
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
            FunctionType function,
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
        List<CallableParam> params = function.parameters();
        int paramCount = params.size();
        PrimitiveKind[] paramKinds = new PrimitiveKind[paramCount];
        boolean hasPrimitive = false;
        int slots = 0;
        int optionalParamBits = 0;
        int optionalCount = 0;
        long constBorrowedBits = 0L;
        for (int i = 0; i < paramCount; i++) {
            CallableParam p = params.get(i);
            if (!p.rest()
                    && i < 64
                    && p.capability() == org.babblelang.analysis.model.Capability.CONST_BORROWED) {
                constBorrowedBits |= (1L << i);
            }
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
            TypedExpr calleeExpr = TypedExpr.unwrapSingleExprBlock(rawCalleeExpr);
            int targetCallableId = resolveLocalBabbleTarget(function, rawCalleeExpr);
            if (targetCallableId < 0
                    && calleeExpr instanceof TypedExpr.FieldRead fr
                    && !fr.safeNull()
                    && fr.receiver() != null
                    && TypedExpr.rawType(fr.receiver()) instanceof Type.Module modType) {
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
                                    .withFlagSets(
                                            params.stream()
                                                    .map(CallableParam::type)
                                                    .toArray(Type[]::new),
                                            function.result())
                                    .withConstBorrowedParamBits(constBorrowedBits)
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
                || TypedExpr.unwrapWiden(receiver) instanceof TypedExpr.SuperRef) {
            return;
        }
        LoweringTargets.InterfaceCallTarget target =
                hierarchy.resolveInterfaceCallTarget(
                        TypedExpr.rawType(receiver), memberName, binding.paramCount());
        if (target != null) {
            lowering.setInterfaceCallTarget(nodeId, target);
            sink.onInterfaceCallTarget(astOrigin, target);
        }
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
        if (t instanceof InstanceType inst && inst.descriptor().isEnum()) {
            return rawConst instanceof ModuleDescriptor.ExportedEnumConstant eec
                    && eec.jvmName() != null
                    && inst.descriptor().id.equals(eec.typeId());
        }
        return false;
    }
}
