package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.typed.ResolvedTarget;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedLoweringData;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.JavaCallTargetResolver;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;

/**
 * Call, overload dispatch, operator-method, and direct-method lowering for {@link HirBuilder}
 * ({@code BIP053-I1}, AST-free).
 */
final class HirCallLowerer {
    private final HirBuilder builder;

    HirCallLowerer(HirBuilder builder) {
        this.builder = builder;
    }

    record SelectorView(
            TypedExpr receiver,
            String receiverText,
            String methodName,
            int line,
            boolean safeNull,
            String checkedType,
            boolean isPublicStaticDef) {}

    HirExpr lowerCall(
            TypedExpr call, List<TypedExpr.CallArg> args, String calleeText, int ctorIndex) {
        HirExpr lowered = lowerCallCore(call, args, calleeText, ctorIndex);
        org.babblelang.analysis.model.AutogradPlan agPlan =
                builder.lowering.autogradPlan(call.nodeId());
        if (agPlan != null
                && agPlan.kind()
                        == org.babblelang.analysis.model.AutogradPlan.Kind.SPECIALIZED_TREE_CALL) {
            return HirExpr.Intrinsic.autogradOp(agPlan, lowered, List.of(), lowered.meta());
        }
        return lowered;
    }

    private HirExpr lowerCallCore(
            TypedExpr call, List<TypedExpr.CallArg> args, String calleeText, int ctorIndex) {
        int nodeId = call.nodeId();
        int line = call.span().line();
        EffectSet callFx = builder.lowering.callEffects(nodeId);
        ExprMeta meta = builder.metaOf(call, callFx);
        boolean hasNamedArgs = hasNamedArgs(args);
        LoweringTargets.ArgumentBinding binding = builder.lowering.argumentBinding(nodeId);
        LoweringTargets.SpreadAdapt[] spreadAdapts = builder.lowering.spreadAdapts(nodeId);

        // 0. Self tail call: a jump back to the start of the function (BIP024)
        if (builder.lowering.isSelfTailCall(nodeId)) {
            if (builder.currentCallableId <= 0) {
                throw new IllegalStateException(
                        "Self tail call outside of a function at line " + line);
            }
            // The analysis never marks a call with spread arguments (BIP024-D4).
            return new HirExpr.SelfTailCall(
                    builder.functionIds.get(builder.currentCallableId),
                    lowerCallArgs(args, null),
                    binding,
                    meta);
        }

        // 0b. Unshadowed built-in move(x) / freeze(expr) ownership markers (BIP014-I4)
        String ownershipCall = builder.lowering.builtinOwnershipCall(nodeId);
        if (ResolvedTarget.Call.BuiltinOwnership.TAKE.equals(ownershipCall)) {
            return lowerOwnedFieldTake(nodeId, (TypedExpr.FieldRead) args.get(0).expr(), meta);
        }
        if (ownershipCall != null && args.size() == 1) {
            HirExpr arg = builder.lowerExpr(args.get(0).expr());
            if ("move".equals(ownershipCall)) {
                HirVar movedVar = arg instanceof HirExpr.VarRead vr ? vr.var() : null;
                return HirExpr.Annotation.move(movedVar, arg, meta.withUnique(true));
            }
            return HirExpr.Annotation.freeze(arg, meta.withFrozen(true));
        }

        // 0b2. Unshadowed built-in scalar conversion calls (byte..bool, BIP064-I2)
        HirExpr scalarConv =
                tryLowerBuiltinScalarConversion(
                        call, args, binding, spreadAdapts, calleeText, line, meta);
        if (scalarConv != null) {
            return scalarConv;
        }

        // 0c. Direct fast compiled record constructor call (BIP014-I4)
        LoweringTargets.RecordNewTarget recordNew = builder.lowering.recordNewTarget(nodeId);
        if (recordNew != null && binding != null) {
            Integer localClsId = builder.localClassIdsByShapeId.get(recordNew.classTypeId());
            String jvmName =
                    localClsId != null
                            ? builder.localClassJvmNamesById.get(recordNew.classTypeId())
                            : builder.allClassJvmNames.get(recordNew.classTypeId());
            if (jvmName != null) {
                return new HirExpr.DirectNew(
                        localClsId != null ? localClsId : -1,
                        recordNew.classTypeId(),
                        jvmName,
                        recordNew.ctorIndex(),
                        recordNew.plainRecord(),
                        lowerCalleeExpr(call),
                        false,
                        recordNew.paramKinds(),
                        recordNew.optionalParamBits(),
                        lowerPositionalArgs(args, spreadAdapts),
                        binding,
                        meta.withUnique(true),
                        recordNew.paramJvmDescriptors(),
                        recordNew.valueType(),
                        recordNew.directJvmInit(),
                        recordNew.singletonBabbleClass());
            }
        }

        SelectorView sel = selectorView(call);

        // 0c2. Functional autograd & static parameter-tree intrinsics (BIP107)
        org.babblelang.analysis.model.AutogradPlan agPlan = builder.lowering.autogradPlan(nodeId);
        if (agPlan != null
                && agPlan.kind()
                        != org.babblelang.analysis.model.AutogradPlan.Kind.SPECIALIZED_TREE_CALL) {
            return AutogradHirBuilder.lower(builder, call, sel, args, agPlan, meta);
        }

        // 0d. Synthetic map.getOrBuild / map.getOrFill (both . and ?.)
        if (sel != null && !hasSpread(args)) {
            HirExpr mapLookup =
                    HirMapCallLowerer.tryLowerMapLookup(
                            builder, nodeId, sel, args, callSite(line, calleeText, args), meta);
            if (mapLookup != null) {
                return mapLookup;
            }
        }

        // 1. Safe call recv?.m(args)
        if (sel != null && sel.safeNull()) {
            HirExpr safeSeq = tryLowerSafeSeqOp(call, sel, args, spreadAdapts, hasNamedArgs, meta);
            if (safeSeq != null) {
                return safeSeq;
            }
            LoweringTargets.FunctionSignature typedSig =
                    binding != null || (!hasNamedArgs && !hasTupleSpread(args))
                            ? builder.lowering.babbleCallSignature(nodeId)
                            : null;
            if (typedSig != null
                    && typedSig.returnKind().isPrimitive()
                    && FlagSetHirBuilder.metaFor(builder, Type.withoutNull(call.type())) != null) {
                // The result may be null, and a typed call gives the raw bits of a flagset.
                typedSig = null;
            }
            return HirExpr.Call.safe(
                    builder.lowerExpr(sel.receiver()),
                    sel.receiverText(),
                    sel.methodName(),
                    sel.line(),
                    sel.checkedType(),
                    lowerCallArgs(args, spreadAdapts),
                    binding,
                    typedSig,
                    callSite(line, calleeText, args),
                    meta);
        }

        // 1b. Built-in Babble enum static & instance methods (BIP056-D5) and BIP077-D6 scalar /
        // collection helpers.
        if (sel != null && !sel.safeNull() && !hasSpread(args)) {
            HirExpr scalarExt =
                    HirBulkCallLowerer.tryLowerScalarWrapOrUnsigned(
                            this, builder, sel, args, spreadAdapts, meta);
            if (scalarExt != null) {
                return scalarExt;
            }
            HirExpr colCopy = HirBulkCallLowerer.tryLowerCollectionCopy(builder, sel, args, meta);
            if (colCopy != null) {
                return colCopy;
            }
            HirExpr listSlice = HirBulkCallLowerer.tryLowerListSlice(builder, sel, args, meta);
            if (listSlice != null) {
                return listSlice;
            }
            HirExpr listRemoveAt =
                    HirBulkCallLowerer.tryLowerListRemoveAt(builder, sel, args, meta);
            if (listRemoveAt != null) {
                return listRemoveAt;
            }
            HirExpr enumCall = tryLowerBuiltinEnumCall(sel, args, meta);
            if (enumCall != null) {
                return enumCall;
            }
            if (!hasNamedArgs) {
                HirExpr tupleCall = tryLowerTupleMethodCall(sel, args, meta);
                if (tupleCall != null) {
                    return tupleCall;
                }
            }
        }

        // 2. Array creation or array protocol operation (BIP020-I3)
        LoweringTargets.ArrayCreationTarget arrCreate =
                builder.lowering.arrayCreationTarget(nodeId);
        if (arrCreate != null) {
            String compInternalName;
            boolean compIsJavaIface;
            if (arrCreate.elemKind().isPrimitive()) {
                compInternalName = null;
                compIsJavaIface = false;
            } else if (arrCreate.babbleTypeId() != null) {
                String base = builder.resolveBabbleJvmName(arrCreate.babbleTypeId());
                compInternalName =
                        arrCreate.nestedDims() > 0
                                ? "[".repeat(arrCreate.nestedDims()) + "L" + base + ";"
                                : base;
                compIsJavaIface = false;
            } else {
                Class<?> comp =
                        arrCreate.componentClass() != null
                                ? arrCreate.componentClass()
                                : Object.class;
                compInternalName = comp.getName().replace('.', '/');
                compIsJavaIface = comp.isInterface();
            }
            boolean babbleIsIface =
                    arrCreate.babbleTypeId() != null
                            && builder.allInterfaceJvmNames.containsKey(arrCreate.babbleTypeId());
            HirArrayElementType elemType =
                    HirArrayElementType.from(
                            arrCreate.elemKind(),
                            arrCreate.babbleTypeId(),
                            babbleIsIface,
                            arrCreate.nestedDims(),
                            arrCreate.componentClass());
            if (arrCreate.kind() == LoweringTargets.ArrayCreationKind.SIZE_FN) {
                return HirBulkCallLowerer.lowerArraySizeFn(
                        this,
                        builder,
                        arrCreate,
                        elemType,
                        compInternalName,
                        compIsJavaIface,
                        args,
                        callSite(line, calleeText, args),
                        meta);
            }
            List<HirExpr> createArgs =
                    arrCreate.kind() == LoweringTargets.ArrayCreationKind.FROM
                                    && args.isEmpty()
                                    && sel != null
                            ? List.of(builder.lowerExpr(sel.receiver()))
                            : lowerPositionalArgs(args, spreadAdapts);
            return HirExpr.Intrinsic.arrayCreate(
                    arrCreate.kind(),
                    arrCreate.elemKind(),
                    elemType,
                    compInternalName,
                    compIsJavaIface,
                    arrCreate.componentClass(),
                    createArgs,
                    meta);
        }
        LoweringTargets.ArrayOpTarget arrOp = builder.lowering.arrayOpTarget(nodeId);
        if (arrOp != null && sel != null) {
            return HirBulkCallLowerer.lowerArrayOp(
                    builder,
                    arrOp,
                    builder.lowerExpr(sel.receiver()),
                    sel,
                    args,
                    lowerPositionalArgs(args, spreadAdapts),
                    meta);
        }
        LoweringTargets.SliceOpTarget sliceOp = builder.lowering.sliceOpTarget(nodeId);
        if (sliceOp != null && sel != null) {
            return HirBulkCallLowerer.lowerSliceOp(
                    builder,
                    sliceOp,
                    builder.lowerExpr(sel.receiver()),
                    sel,
                    args,
                    lowerPositionalArgs(args, spreadAdapts),
                    meta);
        }

        // 3. Core collection constructor
        if (call instanceof TypedExpr.CollectionNew cn) {
            return lowerCollectionNew(
                    cn.spec(),
                    cn.initFn(),
                    args,
                    spreadAdapts,
                    callSite(line, calleeText, args),
                    meta);
        }
        if (call instanceof TypedExpr.InvokeValue iv
                && iv.resolvedTarget()
                        instanceof ResolvedTarget.Call.CollectionFactory(var spec, var initFn)) {
            HirExpr factory = lowerCalleeExpr(call);
            HirExpr collection =
                    lowerCollectionNew(
                            spec,
                            initFn,
                            args,
                            spreadAdapts,
                            callSite(line, calleeText, args),
                            meta);
            return new HirExpr.Block(
                    List.of(factory, collection), false, new String[0], List.of(), -1, meta);
        }

        // 3b. Super call super.m(args)
        if (call instanceof TypedExpr.CallSuper cs) {
            TypedExpr.SuperRef sup = cs.superRef();
            LoweringTargets.SuperTargetInfo info =
                    (binding != null || !hasNamedArgs) ? sup.superTargetInfo() : null;
            int ownerClsId = -1;
            if (info != null
                    && !info.ownerIsInterface()
                    && sup.enclosingTypeDeclId() > 0
                    && builder.compiledClassJvmNames.containsKey(sup.enclosingTypeDeclId())) {
                ownerClsId = builder.classIds.get(sup.enclosingTypeDeclId());
            }
            return HirExpr.Call.superCall(
                    builder.hirVar(cs.selectorBinding()),
                    ownerClsId,
                    cs.methodName(),
                    info,
                    builder.declLowerer.lowerTypeRef(sup.superTargetRef()),
                    lowerCallArgs(args, spreadAdapts),
                    binding,
                    callSite(line, calleeText, args),
                    meta);
        }

        // 4. Direct self-recursion via recurse(...)
        TypedExpr directCalleeExpr = rawCalleeExpr(call);
        if (directCalleeExpr instanceof TypedExpr.RecurseRef rec
                && (binding != null || !hasNamedArgs)
                && builder.currentCallableId > 0) {
            var bi = rec.binding() != null ? builder.tree.bindingInfo(rec.binding()) : null;
            if (bi != null && bi.ownerCallableId() == builder.currentCallableId) {
                TypedCallable curFn = builder.tree.callable(builder.currentCallableId);
                int count = curFn.params().size();
                boolean spread = isSpread(curFn);
                boolean arityOk =
                        binding != null ? binding.paramCount() == count : args.size() <= count;
                if (arityOk && spread) {
                    return HirExpr.Call.selfRecurse(
                            builder.functionIds.get(builder.currentCallableId),
                            lowerPositionalArgs(args, spreadAdapts),
                            binding,
                            meta);
                }
            }
        }

        // 4b. Overload set call (resolved directly or via union split, BIP021-I5/I6)
        TypedLoweringData.OverloadDispatchTarget ovDispatch =
                builder.lowering.overloadDispatch(nodeId);
        if (ovDispatch != null) {
            if (!ovDispatch.isSplit()) {
                // Overloaded Babble interface method call -> INVOKEINTERFACE bm$<member>$<k>
                // (BIP021-D13).
                LoweringTargets.InterfaceCallTarget ovIfaceCall =
                        (binding != null || !hasNamedArgs)
                                ? builder.lowering.interfaceCallTarget(nodeId)
                                : null;
                if (ovIfaceCall != null && sel != null) {
                    String ifaceJvm =
                            builder.allInterfaceJvmNames.get(ovIfaceCall.interfaceTypeId());
                    LoweringTargets.FunctionSignature ifaceSig = ovIfaceCall.signature();
                    if (ifaceJvm != null
                            && ifaceSig != null
                            && (binding != null
                                    ? binding.paramCount() == ifaceSig.parameterKinds().length
                                    : args.size() == ifaceSig.parameterKinds().length)) {
                        return HirExpr.Call.interfaceCall(
                                builder.lowerExpr(sel.receiver()),
                                sel.receiverText(),
                                sel.line(),
                                ovIfaceCall.interfaceTypeId(),
                                ovIfaceCall.memberName(),
                                ifaceSig,
                                lowerPositionalArgs(args, spreadAdapts),
                                binding,
                                meta);
                    }
                }
                TypedLoweringData.OverloadCallTarget target = ovDispatch.direct();
                int directCid = target.directCallableId();
                int directOwnerCls =
                        directCid > 0
                                ? builder.methodOwnerClassIds.getOrDefault(directCid, -1)
                                : -1;
                if (directOwnerCls >= 0 && sel != null) {
                    String recvText =
                            sel.receiver() instanceof TypedExpr.ThisRef ? null : sel.receiverText();
                    return HirExpr.Call.directThisMethod(
                            builder.lowerExpr(sel.receiver()),
                            recvText,
                            directOwnerCls,
                            sel.methodName(),
                            target.altIndex(),
                            builder.functionIds.get(directCid),
                            lowerCallArgs(args, spreadAdapts),
                            target.binding(),
                            callSite(line, calleeText, args),
                            meta);
                }
                HirExpr selectedCallee =
                        new HirExpr.OverloadSelect(
                                lowerCalleeExpr(call),
                                target.altIndex(),
                                target.signatureKey(),
                                target.exactSet(),
                                ExprMeta.of(line, PrimitiveKind.NONE));
                TypedCallable directFn = directCid > 0 ? builder.tree.callable(directCid) : null;
                boolean isStaticDirect = builder.lowering.isStaticMethodDirectCall(nodeId);
                if (directFn != null
                        && isStaticDirect
                        && directFn.isStaticMethod()
                        && sel != null
                        && target.binding() != null
                        && target.binding().paramCount() == directFn.params().size()
                        && isSpread(directFn)) {
                    return HirExpr.Call.directStaticMethod(
                            builder.lowerExpr(sel.receiver()),
                            sel.methodName(),
                            target.altIndex(),
                            builder.functionIds.get(directCid),
                            null,
                            lowerPositionalArgs(args, spreadAdapts),
                            target.binding(),
                            meta);
                }
                if (directFn != null
                        && !isMemberMethod(directFn)
                        && target.binding() != null
                        && target.binding().paramCount() == directFn.params().size()
                        && isSpread(directFn)) {
                    return HirExpr.Call.directBabble(
                            selectedCallee,
                            builder.functionIds.get(directCid),
                            lowerPositionalArgs(args, spreadAdapts),
                            target.binding(),
                            meta);
                }
                LoweringTargets.ExportedFunctionTarget ovExtFn =
                        builder.lowering.externalFunctionTarget(nodeId);
                if (ovExtFn != null
                        && target.binding() != null
                        && target.binding().paramCount()
                                == ovExtFn.signature().parameterKinds().length
                        && ovExtFn.signature().hasSpec()) {
                    ExprMeta extMeta =
                            ovExtFn.returnBounds() != null
                                            && IntBounds.isDiscreteIntegral(meta.kind())
                                            && meta.wideningRank() < 0
                                    ? meta.withBounds(ovExtFn.returnBounds())
                                    : meta;
                    if (isStaticDirect && ovExtFn.isStaticMethod() && sel != null) {
                        return HirExpr.Call.directStaticMethod(
                                builder.lowerExpr(sel.receiver()),
                                sel.methodName(),
                                target.altIndex(),
                                -1,
                                ovExtFn,
                                lowerPositionalArgs(args, spreadAdapts),
                                target.binding(),
                                extMeta);
                    }
                    if (!ovExtFn.isStaticMethod()) {
                        return HirExpr.Call.directBabble(
                                selectedCallee,
                                -1,
                                ovExtFn,
                                lowerPositionalArgs(args, spreadAdapts),
                                target.binding(),
                                extMeta);
                    }
                }
                return HirExpr.Call.dynamic(
                        selectedCallee,
                        lowerCallArgs(args, spreadAdapts),
                        target.binding(),
                        target.signature(),
                        callSite(line, calleeText, args),
                        meta);
            }
            List<HirExpr.OverloadBranch> hirBranches =
                    new ArrayList<>(ovDispatch.splitBranches().size());
            for (TypedLoweringData.OverloadSplitBranch b : ovDispatch.splitBranches()) {
                TypedLoweringData.OverloadCallTarget bt = b.target();
                int directFnId = -1;
                TypedCallable btFn =
                        bt.directCallableId() > 0
                                ? builder.tree.callable(bt.directCallableId())
                                : null;
                if (btFn != null
                        && !isMemberMethod(btFn)
                        && bt.binding() != null
                        && bt.binding().paramCount() == btFn.params().size()
                        && isSpread(btFn)) {
                    directFnId = builder.functionIds.get(bt.directCallableId());
                }
                hirBranches.add(
                        new HirExpr.OverloadBranch(
                                b.checks(),
                                directFnId,
                                bt.altIndex(),
                                bt.signatureKey(),
                                bt.exactSet(),
                                bt.signature(),
                                bt.binding(),
                                b.resultKind()));
            }
            return HirExpr.Call.overloadDispatch(
                    lowerCalleeExpr(call),
                    calleeText,
                    callSite(line, calleeText, args),
                    lowerPositionalArgs(args, null),
                    hirBranches,
                    meta);
        }

        // 5. Direct free Babble function or same-module static method call
        int targetCid = builder.lowering.babbleCallTarget(nodeId);
        if (targetCid > 0 && binding != null) {
            TypedCallable targetFn = builder.tree.callable(targetCid);
            if (targetFn != null
                    && binding.paramCount() == targetFn.params().size()
                    && isSpread(targetFn)) {
                if (builder.lowering.isStaticMethodDirectCall(nodeId) && sel != null) {
                    return HirExpr.Call.directStaticMethod(
                            builder.lowerExpr(sel.receiver()),
                            sel.methodName(),
                            -1,
                            builder.functionIds.get(targetCid),
                            null,
                            lowerPositionalArgs(args, spreadAdapts),
                            binding,
                            meta);
                }
                return HirExpr.Call.directBabble(
                        lowerCalleeExpr(call),
                        builder.functionIds.get(targetCid),
                        lowerPositionalArgs(args, spreadAdapts),
                        binding,
                        meta);
            }
        } else if (targetCid > 0
                && binding == null
                && !hasNamedArgs
                && hasTupleSpread(args)
                && !builder.lowering.isStaticMethodDirectCall(nodeId)) {
            TypedCallable targetFn = builder.tree.callable(targetCid);
            HirExpr unpacked = tryLowerDirectTupleSpreadCall(call, targetCid, targetFn, args, meta);
            if (unpacked != null) {
                return unpacked;
            }
        }

        // 5b. Direct cross-module exported Babble function or static method call
        LoweringTargets.ExportedFunctionTarget extFn =
                builder.lowering.externalFunctionTarget(nodeId);
        if (extFn != null
                && binding != null
                && binding.paramCount() == extFn.signature().parameterKinds().length
                && extFn.signature().hasSpec()) {
            ExprMeta extMeta =
                    extFn.returnBounds() != null
                                    && IntBounds.isDiscreteIntegral(meta.kind())
                                    && meta.wideningRank() < 0
                            ? meta.withBounds(extFn.returnBounds())
                            : meta;
            if (builder.lowering.isStaticMethodDirectCall(nodeId)
                    && extFn.isStaticMethod()
                    && sel != null) {
                return HirExpr.Call.directStaticMethod(
                        builder.lowerExpr(sel.receiver()),
                        sel.methodName(),
                        extFn.overloadAltIndex(),
                        -1,
                        extFn,
                        lowerPositionalArgs(args, spreadAdapts),
                        binding,
                        extMeta);
            }
            if (!extFn.isStaticMethod()) {
                return HirExpr.Call.directBabble(
                        lowerCalleeExpr(call),
                        -1,
                        extFn,
                        lowerPositionalArgs(args, spreadAdapts),
                        binding,
                        extMeta);
            }
        }

        // 6. Direct this.m(...) on compiled class
        if (sel != null && sel.receiver() instanceof TypedExpr.ThisRef thisRef) {
            TypedTypeDecl clsDecl = builder.compiledClassDeclAt(thisRef);
            if (clsDecl != null) {
                ClassShape shape = builder.lowering.shape(clsDecl.id());
                int index = shape != null ? shape.memberIndex(sel.methodName()) : -1;
                if (index >= 0 && shape.isMethod(index)) {
                    int methodCid = methodCallableIdOf(clsDecl, sel.methodName());
                    if (methodCid > 0) {
                        return HirExpr.Call.directThisMethod(
                                builder.lowerExpr(thisRef),
                                builder.classIds.get(clsDecl.id()),
                                sel.methodName(),
                                builder.functionIds.get(methodCid),
                                lowerCallArgs(args, spreadAdapts),
                                binding,
                                callSite(line, calleeText, args),
                                meta);
                    }
                }
            }
        }

        // 6b. Direct non-this method call recv.m(args) on compiled Babble class/record (BIP014-I4)
        if (sel != null && !sel.safeNull() && builder.lowering.directMethodTarget(nodeId) != null) {
            HirExpr direct =
                    tryLowerDirectMethod(
                            nodeId,
                            sel.receiver(),
                            sel.receiverText(),
                            lowerCallArgs(args, spreadAdapts),
                            binding,
                            callSite(line, calleeText, args),
                            meta);
            if (direct != null) {
                return direct;
            }
        }

        // 7. Static Babble JVM interface method call
        LoweringTargets.InterfaceCallTarget ifaceCall =
                (binding != null || !hasNamedArgs)
                        ? builder.lowering.interfaceCallTarget(nodeId)
                        : null;
        if (ifaceCall != null && sel != null) {
            String ifaceJvm = builder.allInterfaceJvmNames.get(ifaceCall.interfaceTypeId());
            LoweringTargets.FunctionSignature sig = ifaceCall.signature();
            if (ifaceJvm != null
                    && sig != null
                    && (binding != null
                            ? binding.paramCount() == sig.parameterKinds().length
                            : args.size() == sig.parameterKinds().length)) {
                return HirExpr.Call.interfaceCall(
                        builder.lowerExpr(sel.receiver()),
                        sel.receiverText(),
                        sel.line(),
                        ifaceCall.interfaceTypeId(),
                        ifaceCall.memberName(),
                        sig,
                        lowerPositionalArgs(args, spreadAdapts),
                        binding,
                        meta);
            }
        }

        // 8. Direct Java constructor call
        LoweringTargets.JavaConstructorTarget javaCtor =
                builder.lowering.javaConstructorTarget(nodeId);
        if (javaCtor != null) {
            TypedExpr calleeExpr = rawCalleeExpr(call);
            return HirExpr.Call.javaConstructor(
                    lowerCalleeExpr(call),
                    calleeText,
                    builder.isPureStaticJavaChain(calleeExpr),
                    javaCtor,
                    lowerPositionalArgs(args, spreadAdapts),
                    meta);
        }

        // 9. Direct Java method call
        LoweringTargets.JavaCallTarget javaCall = builder.lowering.javaCallTarget(nodeId);
        if (javaCall != null && sel != null) {
            IntBounds axBounds =
                    meta.wideningRank() < 0
                            ? AxiomRegistry.current().returnBounds(javaCall.method(), meta.kind())
                            : null;
            ExprMeta callMeta = axBounds != null ? meta.withBounds(axBounds) : meta;
            return HirExpr.Call.javaMethod(
                    builder.lowerExpr(sel.receiver()),
                    sel.receiverText(),
                    sel.line(),
                    javaCall.isStatic() && builder.isPureStaticJavaChain(sel.receiver()),
                    javaCall,
                    lowerPositionalArgs(args, spreadAdapts),
                    callMeta);
        }

        // 10. General dynamic call (including typedCall/typedCallOpt indy when babbleSig != null)
        HirExpr.Call dc =
                HirExpr.Call.dynamic(
                        lowerCalleeExpr(call),
                        lowerCallArgs(args, spreadAdapts),
                        binding,
                        (binding != null || (!hasNamedArgs && !hasTupleSpread(args)))
                                ? builder.lowering.babbleCallSignature(nodeId)
                                : null,
                        callSite(line, calleeText, args),
                        ctorIndex,
                        meta);
        org.babblelang.analysis.typed.ResolvedTarget.Call.ModuleImport modImp =
                TypedExpr.moduleImportOf(call);
        if (modImp != null && modImp.nonCyclicStatic()) {
            builder.nonCyclicImports.add(dc);
        }
        return dc;
    }

    private HirExpr lowerCollectionNew(
            CoreCollectionSpec spec,
            boolean initFn,
            List<TypedExpr.CallArg> args,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            CallSite site,
            ExprMeta meta) {
        if (spec == CoreCollectionSpec.LIST && args.size() == 2) {
            if ("init".equals(args.get(1).namedParam())) {
                return HirBulkCallLowerer.lowerListFilled(builder, args, meta);
            }
            if (initFn) {
                return HirBulkCallLowerer.lowerListTabulate(builder, args, site, meta);
            }
        }
        return HirExpr.Call.coreCollection(spec.kind(), lowerCallArgs(args, spreadAdapts), meta);
    }

    /**
     * {@code recv?.m(args)} where {@code m} is a built-in {@code array} or {@code slice} operation:
     * a null receiver yields null without evaluating the arguments. Null when {@code m} has no
     * static lowering.
     */
    private HirExpr tryLowerSafeSeqOp(
            TypedExpr call,
            SelectorView sel,
            List<TypedExpr.CallArg> args,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            boolean hasNamedArgs,
            ExprMeta meta) {
        Type recvType = Type.withoutNull(TypedExpr.rawType(sel.receiver()));
        boolean spread = hasSpread(args);
        String name = sel.methodName();
        int argc = args.size();
        JavaCallTargetResolver.ResolvedArrayOp arrOp =
                JavaCallTargetResolver.resolveArrayOp(
                        recvType, false, name, spread, hasNamedArgs, argc);
        JavaCallTargetResolver.ResolvedSliceOp sliceOp =
                arrOp == null
                        ? JavaCallTargetResolver.resolveSliceOp(
                                recvType, false, name, spread, hasNamedArgs, argc)
                        : null;
        if (arrOp == null && sliceOp == null) {
            return null;
        }
        Type resultType = Type.withoutNull(call.type());
        HirFlagSetMeta fsMeta = FlagSetHirBuilder.metaFor(builder, resultType);
        ExprMeta opMeta = fsMeta != null ? meta : meta.withKind(PrimitiveKind.of(resultType));
        return NdSeqHirBuilder.guardNull(
                builder,
                builder.lowerExpr(sel.receiver()),
                sel.line(),
                meta,
                recv -> {
                    List<HirExpr> posArgs = lowerPositionalArgs(args, spreadAdapts);
                    return arrOp != null
                            ? HirBulkCallLowerer.lowerArrayOp(
                                    builder, arrOp.target(), recv, sel, args, posArgs, opMeta)
                            : HirBulkCallLowerer.lowerSliceOp(
                                    builder, sliceOp.target(), recv, sel, args, posArgs, opMeta);
                });
    }

    private SelectorView selectorView(TypedExpr call) {
        if (call instanceof TypedExpr.CallMethod cm) {
            return new SelectorView(
                    cm.receiver(),
                    builder.tree.textOf(cm.receiverSpan()),
                    cm.methodName(),
                    cm.calleeLine(),
                    cm.safeNull(),
                    cm.calleeCheckedType(),
                    cm.isPublicStaticDef());
        }
        if (call instanceof TypedExpr.CallJava cj && cj.hasReceiverSelector()) {
            return new SelectorView(
                    cj.receiver(),
                    builder.tree.textOf(cj.receiverSpan()),
                    cj.member().name(),
                    cj.calleeLine(),
                    cj.safeNull(),
                    cj.calleeCheckedType(),
                    false);
        }
        if (call instanceof TypedExpr.CallCollection cc) {
            return new SelectorView(
                    cc.receiver(),
                    builder.tree.textOf(cc.receiverSpan()),
                    cc.methodName(),
                    cc.calleeLine(),
                    cc.safeNull(),
                    cc.calleeCheckedType(),
                    false);
        }
        TypedExpr callee = rawCalleeExpr(call);
        if (callee instanceof TypedExpr.FieldRead fr) {
            return new SelectorView(
                    fr.receiver(),
                    builder.tree.textOf(fr.receiverSpan()),
                    fr.fieldName(),
                    fr.span().line(),
                    fr.safeNull(),
                    builder.lowering.checkedType(fr.nodeId()),
                    fr.isPublicStaticDef());
        }
        if (callee instanceof TypedExpr.BoundMethod bm) {
            return new SelectorView(
                    bm.receiver(),
                    builder.tree.textOf(bm.receiverSpan()),
                    bm.methodName(),
                    bm.span().line(),
                    bm.safeNull(),
                    builder.lowering.checkedType(bm.nodeId()),
                    false);
        }
        if (callee instanceof TypedExpr.JavaFieldRead jfr) {
            return new SelectorView(
                    jfr.receiver(),
                    builder.tree.textOf(jfr.receiverSpan()),
                    jfr.fieldName(),
                    jfr.span().line(),
                    jfr.safeNull(),
                    builder.lowering.checkedType(jfr.nodeId()),
                    false);
        }
        return null;
    }

    private TypedExpr rawCalleeExpr(TypedExpr call) {
        return switch (call) {
            case TypedExpr.CallBabble cb -> cb.calleeExpr();
            case TypedExpr.InvokeValue iv -> iv.calleeExpr();
            case TypedExpr.NewBabble nb -> nb.classExpr();
            case TypedExpr.ArrayNew an -> an.calleeExpr();
            case TypedExpr.CallJava cj -> cj.hasReceiverSelector() ? null : cj.receiver();
            default -> null;
        };
    }

    private HirExpr lowerCalleeExpr(TypedExpr call) {
        TypedExpr raw = rawCalleeExpr(call);
        if (raw != null) {
            return builder.lowerExpr(raw);
        }
        if (call instanceof TypedExpr.CallMethod cm) {
            HirExpr.FieldGet ds =
                    HirExpr.FieldGet.dynamicSelect(
                            builder.lowerExpr(cm.receiver()),
                            builder.tree.textOf(cm.receiverSpan()),
                            cm.methodName(),
                            cm.safeNull(),
                            ExprMeta.of(cm.calleeLine(), PrimitiveKind.NONE));
            if (cm.isPublicStaticDef()) {
                builder.publicStaticDefSelects.add(ds);
            }
            return ds;
        }
        if (call instanceof TypedExpr.CallJava cj && cj.hasReceiverSelector()) {
            return HirExpr.FieldGet.dynamicSelect(
                    builder.lowerExpr(cj.receiver()),
                    builder.tree.textOf(cj.receiverSpan()),
                    cj.member().name(),
                    cj.safeNull(),
                    ExprMeta.of(cj.calleeLine(), PrimitiveKind.NONE));
        }
        if (call instanceof TypedExpr.CallCollection cc) {
            return HirExpr.FieldGet.dynamicSelect(
                    builder.lowerExpr(cc.receiver()),
                    builder.tree.textOf(cc.receiverSpan()),
                    cc.methodName(),
                    cc.safeNull(),
                    ExprMeta.of(cc.calleeLine(), PrimitiveKind.NONE));
        }
        throw new IllegalStateException(
                "No callee expression for " + call.getClass().getSimpleName());
    }

    private HirExpr wrapSpreadAdapt(
            HirExpr expr, LoweringTargets.SpreadAdapt[] adapts, int index, int line) {
        if (adapts != null
                && index < adapts.length
                && adapts[index] != null
                && adapts[index].kind() != LoweringTargets.SpreadKind.AS_IS) {
            return HirExpr.Coerce.spreadAdapt(
                    expr, adapts[index], ExprMeta.of(line, PrimitiveKind.NONE));
        }
        return expr;
    }

    List<HirCallArg> lowerCallArgs(
            List<TypedExpr.CallArg> args, LoweringTargets.SpreadAdapt[] adapts) {
        if (args.isEmpty()) {
            return List.of();
        }
        List<HirCallArg> result = new ArrayList<>(args.size());
        for (int i = 0; i < args.size(); i++) {
            TypedExpr.CallArg arg = args.get(i);
            HirExpr lowered =
                    wrapSpreadAdapt(
                            builder.lowerExpr(arg.expr()), adapts, i, arg.expr().span().line());
            boolean isTupleSpread =
                    !(lowered instanceof HirExpr.Coerce c && c.op() instanceof CoerceOp.SpreadAdapt)
                            && arg.isSpread()
                            && arg.expr().type() instanceof TupleType;
            result.add(new HirCallArg(arg.namedParam(), lowered, isTupleSpread));
        }
        return result;
    }

    private List<HirExpr> lowerPositionalArgs(
            List<TypedExpr.CallArg> args, LoweringTargets.SpreadAdapt[] adapts) {
        if (args.isEmpty()) {
            return List.of();
        }
        List<HirExpr> result = new ArrayList<>(args.size());
        for (int i = 0; i < args.size(); i++) {
            TypedExpr.CallArg arg = args.get(i);
            result.add(
                    wrapSpreadAdapt(
                            builder.lowerExpr(arg.expr()), adapts, i, arg.expr().span().line()));
        }
        return result;
    }

    HirExpr lowerOperatorOverload(
            TypedExpr expr,
            TypedExpr recvExpr,
            String recvText,
            String method,
            TypedExpr argExpr,
            String argText,
            TypedLoweringData.OverloadDispatchTarget ovDispatch) {
        int ln = expr.span().line();
        CallSite site = operatorSite(ln, recvText, method, argText);
        ExprMeta meta = builder.metaOf(expr);
        if (!ovDispatch.isSplit()) {
            TypedLoweringData.OverloadCallTarget target = ovDispatch.direct();
            int directCid = target.directCallableId();
            int directOwnerCls =
                    directCid > 0 ? builder.methodOwnerClassIds.getOrDefault(directCid, -1) : -1;
            List<HirCallArg> callArgs =
                    argExpr != null
                            ? List.of(new HirCallArg(null, builder.lowerExpr(argExpr)))
                            : List.of();
            if (directOwnerCls >= 0) {
                String rt = recvExpr instanceof TypedExpr.ThisRef ? null : recvText;
                return HirExpr.Call.directThisMethod(
                        builder.lowerExpr(recvExpr),
                        rt,
                        directOwnerCls,
                        method,
                        target.altIndex(),
                        builder.functionIds.get(directCid),
                        callArgs,
                        null,
                        site,
                        meta);
            }
            if (builder.lowering.directMethodTarget(expr.nodeId()) != null) {
                HirExpr directOp =
                        tryLowerDirectMethod(
                                expr.nodeId(), recvExpr, recvText, callArgs, null, site, meta);
                if (directOp != null) {
                    return directOp;
                }
            }
            HirExpr memberSelect =
                    HirExpr.FieldGet.dynamicSelect(
                            builder.lowerExpr(recvExpr),
                            recvText,
                            method,
                            false,
                            ExprMeta.of(ln, PrimitiveKind.NONE));
            HirExpr selected =
                    new HirExpr.OverloadSelect(
                            memberSelect,
                            target.altIndex(),
                            target.signatureKey(),
                            target.exactSet(),
                            ExprMeta.of(ln, PrimitiveKind.NONE));
            return HirExpr.Call.dynamic(selected, callArgs, null, target.signature(), site, meta);
        }
        List<HirExpr.OverloadBranch> hirBranches =
                new ArrayList<>(ovDispatch.splitBranches().size());
        for (TypedLoweringData.OverloadSplitBranch b : ovDispatch.splitBranches()) {
            TypedLoweringData.OverloadCallTarget bt = b.target();
            hirBranches.add(
                    new HirExpr.OverloadBranch(
                            b.checks(),
                            -1,
                            bt.altIndex(),
                            bt.signatureKey(),
                            bt.exactSet(),
                            bt.signature(),
                            null,
                            b.resultKind()));
        }
        HirExpr memberSelect =
                HirExpr.FieldGet.dynamicSelect(
                        builder.lowerExpr(recvExpr),
                        recvText,
                        method,
                        false,
                        ExprMeta.of(ln, PrimitiveKind.NONE));
        List<HirExpr> posArgs = argExpr != null ? List.of(builder.lowerExpr(argExpr)) : List.of();
        return HirExpr.Call.overloadDispatch(
                memberSelect, recvText + "." + method, site, posArgs, hirBranches, meta);
    }

    HirExpr tryLowerDirectMethod(
            int siteNodeId,
            TypedExpr recvExpr,
            String recvText,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            CallSite callSite,
            ExprMeta meta) {
        LoweringTargets.DirectMethodTarget target = builder.lowering.directMethodTarget(siteNodeId);
        if (target == null) {
            return null;
        }
        String rt = recvExpr instanceof TypedExpr.ThisRef ? null : recvText;
        int directCid = builder.lowering.directMethodCallableId(siteNodeId);
        Integer localClsId = builder.localClassIdsByShapeId.get(target.classTypeId());
        if (localClsId != null && directCid > 0 && builder.functionIds.containsKey(directCid)) {
            return HirExpr.Call.directThisMethod(
                    builder.lowerExpr(recvExpr),
                    rt,
                    localClsId,
                    null,
                    target.classTypeId(),
                    target.memberName(),
                    target.overloadAltIndex(),
                    builder.functionIds.get(directCid),
                    null,
                    callArgs,
                    binding,
                    callSite,
                    meta);
        }
        String extJvm = builder.allClassJvmNames.get(target.classTypeId());
        if (extJvm != null && target.signature() != null && target.signature().isSpread()) {
            return HirExpr.Call.directThisMethod(
                    builder.lowerExpr(recvExpr),
                    rt,
                    -1,
                    extJvm,
                    target.classTypeId(),
                    target.memberName(),
                    target.overloadAltIndex(),
                    -1,
                    target.signature(),
                    callArgs,
                    binding,
                    callSite,
                    meta);
        }
        return null;
    }

    // ---------------------------------------------------------------- call helpers

    CallSite operatorSite(int line, String receiver, String method, String argument) {
        String[] argTexts = argument == null ? new String[0] : new String[] {argument};
        return new CallSite(builder.sourceName, line, receiver + "." + method, argTexts);
    }

    private CallSite callSite(int line, String calleeText, List<TypedExpr.CallArg> args) {
        String[] argTexts = new String[args.size()];
        for (int i = 0; i < args.size(); i++) {
            argTexts[i] = builder.tree.textOf(args.get(i).argSpan());
        }
        return new CallSite(builder.sourceName, line, calleeText, argTexts);
    }

    private HirExpr tryLowerBuiltinScalarConversion(
            TypedExpr call,
            List<TypedExpr.CallArg> args,
            LoweringTargets.ArgumentBinding binding,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            String calleeText,
            int line,
            ExprMeta meta) {
        TypedExpr rawCallee = rawCalleeExpr(call);
        if (!(rawCallee instanceof TypedExpr.CoreTypeRef ctr)
                || ctr.refKind() != TypedExpr.CoreRefKind.SCALAR
                || !ctr.isFinalName()
                || !ctr.isDefinitelyDefinedExternal()
                || ctr.resolvesToFileScope()) {
            return null;
        }
        Type builtinType = AxiomRegistry.current().builtins().get(ctr.name());
        if (!(builtinType instanceof Type.Overloaded) || ctr.type() != builtinType) {
            return null;
        }
        PrimitiveKind to =
                switch (ctr.name()) {
                    case "byte" -> PrimitiveKind.BYTE;
                    case "short" -> PrimitiveKind.SHORT;
                    case "int" -> PrimitiveKind.INT;
                    case "long" -> PrimitiveKind.LONG;
                    case "float" -> PrimitiveKind.FLOAT;
                    case "double" -> PrimitiveKind.DOUBLE;
                    case "bool" -> PrimitiveKind.BOOL;
                    case "char" -> PrimitiveKind.CHAR;
                    default -> PrimitiveKind.NONE;
                };
        if (!to.isPrimitive()) {
            return null;
        }
        if (args.size() == 1
                && !args.get(0).isSpread()
                && spreadAdapts == null
                && (binding == null || binding.isIdentityPositional())) {
            HirExpr arg = builder.lowerExpr(args.get(0).expr());
            PrimitiveKind from = arg.meta().kind();
            if (isInfalliblePrimitiveConv(from, to)) {
                return HirExpr.Coerce.provenConvert(
                        arg, to, meta.withKind(to).withEffects(EffectSet.EMPTY));
            }
            if (isCheckedPrimitiveConv(from, to)) {
                String argText = builder.tree.textOf(args.get(0).argSpan());
                return HirExpr.Coerce.convert(arg, to, argText, meta.withKind(to));
            }
        }
        return HirExpr.Call.dynamic(
                builder.lowerExpr(ctr),
                lowerCallArgs(args, spreadAdapts),
                binding,
                null,
                callSite(line, calleeText, args),
                meta);
    }

    private static boolean isInfalliblePrimitiveConv(PrimitiveKind from, PrimitiveKind to) {
        if (!from.isPrimitive() || !to.isPrimitive()) {
            return false;
        }
        if (from == to) {
            return true;
        }
        if (from == PrimitiveKind.CHAR) {
            return to == PrimitiveKind.INT || to == PrimitiveKind.LONG;
        }
        if (from.isNumeric() && to.isFloating()) {
            return true;
        }
        return PrimitiveKind.isWidening(from, to);
    }

    private static boolean isCheckedPrimitiveConv(PrimitiveKind from, PrimitiveKind to) {
        if (from.isHalfFloat()) {
            int tr = to.numericRank();
            return tr >= 0 && tr <= 3;
        }
        int fr = from == PrimitiveKind.CHAR ? 2 : from.numericRank();
        if (fr < 0) {
            return false;
        }
        if (to == PrimitiveKind.CHAR) {
            return from != PrimitiveKind.CHAR && fr <= 3;
        }
        int tr = to.numericRank();
        return tr >= 0 && tr <= 3 && !isInfalliblePrimitiveConv(from, to);
    }

    private static boolean hasNamedArgs(List<TypedExpr.CallArg> args) {
        for (TypedExpr.CallArg a : args) {
            if (a.namedParam() != null) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSpread(List<TypedExpr.CallArg> args) {
        for (TypedExpr.CallArg a : args) {
            if (a.isSpread()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasTupleSpread(List<TypedExpr.CallArg> args) {
        for (TypedExpr.CallArg a : args) {
            if (a.isSpread() && a.expr().type() instanceof TupleType) {
                return true;
            }
        }
        return false;
    }

    private HirExpr tryLowerTupleMethodCall(
            SelectorView sel, List<TypedExpr.CallArg> args, ExprMeta meta) {
        if (!(sel.receiver().type() instanceof TupleType)) {
            return null;
        }
        String m = sel.methodName();
        int arity = args.size();
        boolean supported =
                switch (m) {
                    case "size", "iterator", "hashCode", "toString" -> arity == 0;
                    case "get", "equals", "compareTo" -> arity == 1;
                    default -> false;
                };
        if (!supported) {
            return null;
        }
        return HirExpr.Call.coreMethod(
                builder.lowerExpr(sel.receiver()),
                sel.receiverText(),
                sel.line(),
                "tuple",
                m,
                lowerPositionalArgs(args, null),
                meta);
    }

    /**
     * Unpacks concrete {@code ...tuple} spreads on a direct fixed-arity Babble call directly into
     * positional arguments ({@code BIP059-I3}), avoiding {@code Object[]} allocation and runtime
     * spread expansion (and eliding literal {@code tuple(...)} allocation altogether).
     */
    private HirExpr tryLowerDirectTupleSpreadCall(
            TypedExpr call,
            int targetCid,
            TypedCallable targetFn,
            List<TypedExpr.CallArg> args,
            ExprMeta meta) {
        if (targetFn == null
                || targetFn.restIndex() >= 0
                || targetFn.packRestIndex() >= 0
                || !isSpread(targetFn)) {
            return null;
        }
        int totalArgs = 0;
        for (TypedExpr.CallArg a : args) {
            if (a.isSpread()) {
                if (!(a.expr().type() instanceof TupleType tup) || !tup.isConcrete()) {
                    return null;
                }
                totalArgs += tup.size();
            } else {
                totalArgs++;
            }
        }
        if (totalArgs != targetFn.params().size()) {
            return null;
        }
        int line = call.span().line();
        int ownerId =
                builder.currentCallableId > 0
                        ? builder.functionIds.getOrDefault(builder.currentCallableId, 0)
                        : 0;
        List<HirVar> blockVars = new ArrayList<>();
        List<HirExpr> stmts = new ArrayList<>();
        List<HirExpr> unpacked = new ArrayList<>(totalArgs);
        int tmpIdx = 0;
        LoweringTargets.DefTarget lexicalTarget =
                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
        for (TypedExpr.CallArg a : args) {
            if (!a.isSpread()) {
                HirExpr val = builder.lowerExpr(a.expr());
                HirVar tmp = newTempVar("$arg" + tmpIdx++, ownerId, val.meta().kind());
                blockVars.add(tmp);
                stmts.add(
                        new HirExpr.Def(
                                tmp.name(),
                                lexicalTarget,
                                tmp,
                                val,
                                ExprMeta.of(line, val.meta().kind())));
                unpacked.add(new HirExpr.VarRead(tmp, ExprMeta.of(line, val.meta().kind())));
            } else {
                TupleType tup = (TupleType) a.expr().type();
                if (a.expr() instanceof TypedExpr.CollectionNew cn
                        && "tuple".equals(cn.spec().kind())
                        && !hasSpread(cn.args())
                        && cn.args().size() == tup.size()) {
                    for (TypedExpr.CallArg elemArg : cn.args()) {
                        HirExpr val = builder.lowerExpr(elemArg.expr());
                        HirVar tmp = newTempVar("$arg" + tmpIdx++, ownerId, val.meta().kind());
                        blockVars.add(tmp);
                        stmts.add(
                                new HirExpr.Def(
                                        tmp.name(),
                                        lexicalTarget,
                                        tmp,
                                        val,
                                        ExprMeta.of(line, val.meta().kind())));
                        unpacked.add(
                                new HirExpr.VarRead(tmp, ExprMeta.of(line, val.meta().kind())));
                    }
                } else {
                    HirExpr tupExpr = builder.lowerExpr(a.expr());
                    HirVar tmp = newTempVar("$tup" + tmpIdx++, ownerId, PrimitiveKind.NONE);
                    blockVars.add(tmp);
                    stmts.add(
                            new HirExpr.Def(
                                    tmp.name(),
                                    lexicalTarget,
                                    tmp,
                                    tupExpr,
                                    ExprMeta.of(line, PrimitiveKind.NONE)));
                    for (int k = 0; k < tup.size(); k++) {
                        PrimitiveKind ek = PrimitiveKind.of(tup.elements().get(k).type());
                        unpacked.add(
                                HirExpr.Call.coreMethod(
                                        new HirExpr.VarRead(
                                                tmp, ExprMeta.of(line, PrimitiveKind.NONE)),
                                        tmp.name(),
                                        line,
                                        "tuple",
                                        "get",
                                        List.of(
                                                new HirExpr.Const(
                                                        k, ExprMeta.of(line, PrimitiveKind.INT))),
                                        ExprMeta.of(line, ek)));
                    }
                }
            }
        }
        int[] map = new int[totalArgs];
        for (int i = 0; i < totalArgs; i++) {
            map[i] = i;
        }
        LoweringTargets.ArgumentBinding identity =
                new LoweringTargets.ArgumentBinding(
                        map, totalArgs, false, 0, -1, null, null, PrimitiveKind.NONE, null, false);
        stmts.add(
                HirExpr.Call.directBabble(
                        lowerCalleeExpr(call),
                        builder.functionIds.get(targetCid),
                        unpacked,
                        identity,
                        meta));
        return new HirExpr.Block(stmts, false, new String[0], blockVars, -1, meta);
    }

    /** {@code move(this.f)} of an owned field: reads the field, then leaves null in it (BIP109). */
    private HirExpr lowerOwnedFieldTake(int nodeId, TypedExpr.FieldRead read, ExprMeta meta) {
        int line = meta.line();
        HirVar tmp =
                newTempVar(
                        "$taken",
                        builder.functionIds.getOrDefault(builder.currentCallableId, 0),
                        PrimitiveKind.NONE);
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        HirExpr clear =
                builder.lowerFieldWrite(
                        new TypedExpr.FieldWrite(
                                nodeId,
                                read.receiver(),
                                true,
                                read.ownerTypeDeclId(),
                                read.fieldIndex(),
                                read.fieldName(),
                                null,
                                null,
                                new TypedExpr.Literal(
                                        nodeId,
                                        TypedExpr.LiteralKind.NULL,
                                        null,
                                        "null",
                                        false,
                                        Type.NULL,
                                        read.span(),
                                        read.astOrigin()),
                                read.receiverSpan(),
                                read.span(),
                                read.resolvedTarget(),
                                Type.NULL,
                                read.span(),
                                read.astOrigin()));
        List<HirExpr> stmts =
                List.of(
                        new HirExpr.Def(
                                tmp.name(),
                                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                                tmp,
                                builder.lowerExpr(read),
                                refMeta),
                        clear,
                        new HirExpr.VarRead(tmp, meta.withUnique(true)));
        return new HirExpr.Block(
                stmts, false, new String[0], List.of(tmp), -1, meta.withUnique(true));
    }

    private HirVar newTempVar(String name, int ownerId, PrimitiveKind kind) {
        return new HirVar(
                builder.nextVarId++,
                name,
                VariableKind.DEFINITION,
                ownerId,
                kind,
                false,
                true,
                false,
                true,
                false,
                false);
    }

    private HirExpr tryLowerBuiltinEnumCall(
            SelectorView sel, List<TypedExpr.CallArg> args, ExprMeta meta) {
        Type recvType = sel.receiver().type();
        if (recvType instanceof Type.ClassValue ct && ct.descriptor().isEnum()) {
            TypeDescriptor ed = ct.descriptor();
            String m = sel.methodName();
            if ("values".equals(m) && args.isEmpty()) {
                return HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.VALUES,
                        builder.lowerExpr(sel.receiver()),
                        null,
                        ed.id,
                        ed.name,
                        PrimitiveKind.NONE,
                        null,
                        true,
                        meta);
            }
            if ("valueOf".equals(m) && args.size() == 1) {
                return HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.VALUE_OF,
                        builder.lowerExpr(sel.receiver()),
                        builder.lowerExpr(args.get(0).expr()),
                        ed.id,
                        ed.name,
                        PrimitiveKind.NONE,
                        null,
                        true,
                        meta);
            }
            if ("fromValue".equals(m) && args.size() == 1 && ed.hasEnumValue()) {
                PrimitiveKind vk = PrimitiveKind.of(ed.enumValueType);
                String vDesc = HirDeclLowerer.jvmDescriptorForEnumValue(ed.enumValueType, vk);
                return HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.FROM_VALUE,
                        builder.lowerExpr(sel.receiver()),
                        builder.lowerExpr(args.get(0).expr()),
                        ed.id,
                        ed.name,
                        vk,
                        vDesc,
                        true,
                        meta);
            }
            return null;
        }
        if (recvType instanceof InstanceType inst && inst.descriptor().isEnum()) {
            TypeDescriptor ed = inst.descriptor();
            String m = sel.methodName();
            if ("compareTo".equals(m) && args.size() == 1) {
                return HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.COMPARE_TO,
                        builder.lowerExpr(sel.receiver()),
                        builder.lowerExpr(args.get(0).expr()),
                        ed.id,
                        ed.name,
                        PrimitiveKind.INT,
                        "I",
                        true,
                        meta);
            }
            if ("toString".equals(m) && args.isEmpty() && !ed.members.containsKey("toString")) {
                return HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.NAME,
                        builder.lowerExpr(sel.receiver()),
                        null,
                        ed.id,
                        ed.name,
                        PrimitiveKind.NONE,
                        null,
                        true,
                        meta);
            }
        }
        return null;
    }

    private boolean isSpread(TypedCallable fn) {
        int slots = 0;
        int optCount = 0;
        for (TypedParam p : fn.params()) {
            slots += builder.lowering.bindingKind(p.binding()).slots();
            if (p.defaultValue() != null) {
                optCount++;
            }
        }
        if (optCount > HirFunction.MAX_OPTIONAL_MASK_PARAMS) {
            return false;
        }
        if (optCount > 0) {
            slots += optCount <= 32 ? 1 : 2;
        }
        return slots <= HirFunction.MAX_TYPED_SLOTS;
    }

    private static int methodCallableIdOf(TypedTypeDecl clsDecl, String member) {
        for (TypedExpr stmt : clsDecl.bodyStatements()) {
            if (stmt instanceof TypedExpr.LocalDecl d
                    && d.name().equals(member)
                    && d.init() instanceof TypedExpr.Lambda lam) {
                return lam.callableId();
            }
        }
        return -1;
    }

    private static boolean isMemberMethod(TypedCallable fn) {
        return fn.ownerTypeDeclId() > 0;
    }
}
