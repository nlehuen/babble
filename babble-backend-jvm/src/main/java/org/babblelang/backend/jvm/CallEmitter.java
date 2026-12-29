package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.babblelang.backend.jvm.MethodEntryEmitter.callArgNames;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirCaptureFreeAnalysis;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirStaticBlock;
import org.babblelang.opt.HirRewriter;

/**
 * Bytecode emission for call forms (super calls, self tail/recursive calls, direct Babble and
 * this-method calls, record construction/reuse, JVM interface calls, Java constructor/method calls,
 * safe/dynamic calls, and unified bound-argument marshaling), delegating core collection calls to
 * {@link CoreCollectionEmitter} and spreads/overloads to {@link OverloadAndSpreadEmitter}.
 */
final class CallEmitter {
    static final String CALLABLE_CALL_DESC =
            "([Ljava/lang/Object;[Ljava/lang/String;L" + CALL_SITE + ";)Ljava/lang/Object;";

    private final HirEmitter emitter;
    private final CoreCollectionEmitter coreCollections;
    private final OverloadAndSpreadEmitter overloads;
    private final JavaCallEmitter javaCalls;
    private Map<Integer, Integer> localStaticSlotIndex;

    CallEmitter(HirEmitter emitter) {
        this.emitter = emitter;
        this.coreCollections = new CoreCollectionEmitter(emitter, this);
        this.overloads = new OverloadAndSpreadEmitter(emitter, this);
        this.javaCalls = new JavaCallEmitter(emitter, this);
    }

    private MethodEmitContext ctx() {
        return emitter.ctx;
    }

    void finishCallCheck(ExprMeta meta) {
        MethodEmitContext c = ctx();
        String checked = meta.checkedType();
        if (checked != null) {
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            c.line(meta.line());
            emitter.controlOps.checkType(checked);
        }
    }

    // ---------------------------------------------------------------- Unified call dispatch &
    // delegated emitters

    void emitCall(HirExpr.Call c) {
        switch (c.target()) {
            case HirCallTarget.CoreCollection t -> coreCollections.emitCoreCollectionCall(c, t);
            case HirCallTarget.Super t -> emitSuperCall(c, t);
            case HirCallTarget.SelfRecurse t -> emitSelfRecurseCall(c, t);
            case HirCallTarget.DirectBabble t -> emitDirectBabbleCall(c, t);
            case HirCallTarget.DirectStaticMethod t -> emitDirectStaticMethodCall(c, t);
            case HirCallTarget.DirectThisMethod t -> emitDirectThisMethodCall(c, t);
            case HirCallTarget.Interface t -> emitInterfaceCall(c, t);
            case HirCallTarget.JavaConstructor t -> javaCalls.emitJavaConstructorCall(c, t);
            case HirCallTarget.JavaMethod t -> javaCalls.emitJavaMethodCall(c, t);
            case HirCallTarget.CoreMethod t -> coreCollections.emitCoreMethodCall(c, t);
            case HirCallTarget.Safe t -> emitSafeCall(c, t);
            case HirCallTarget.Dynamic t -> emitDynamicCall(c, t);
            case HirCallTarget.OverloadDispatch t -> overloads.emitOverloadDispatch(c, t);
        }
    }

    void emitSpreadAdapt(HirExpr.Coerce expr, org.babblelang.ir.hir.CoerceOp.SpreadAdapt adapt) {
        overloads.emitSpreadAdapt(expr, adapt);
    }

    void emitMakeOverloadSet(HirExpr.MakeOverloadSet m) {
        overloads.emitMakeOverloadSet(m);
    }

    void emitOverloadSelect(HirExpr.OverloadSelect s) {
        overloads.emitOverloadSelect(s);
    }

    // ---------------------------------------------------------------- super, tail & direct Babble
    // calls

    private void emitSuperCall(HirExpr.Call c, HirCallTarget.Super t) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int ln = c.meta().line();
        List<HirCallArg> args = c.args();
        LoweringTargets.ArgumentBinding binding = t.binding();
        String[] names = binding != null ? null : callArgNames(args);
        LoweringTargets.SuperTargetInfo info = names == null ? t.targetInfo() : null;
        if (info != null
                && info.directBabbleTypeId() != null
                && info.providerBabbleTypeId() != null) {
            String directJvm = emitter.allInterfaceJvmNames.get(info.directBabbleTypeId());
            LoweringTargets.TypeHierarchyInfo provHierarchy =
                    emitter.module.typeHierarchy(info.providerBabbleTypeId());
            LoweringTargets.MemberSpec provSpec =
                    provHierarchy != null
                            ? provHierarchy.interfaceMembers().get(info.memberName())
                            : null;
            LoweringTargets.FunctionSignature sig =
                    provSpec != null && provSpec.callable() ? provSpec.declaredSignature() : null;
            int expectedParams = sig != null ? sig.parameterKinds().length : -1;
            boolean arityOk =
                    sig != null
                            && (binding != null
                                    ? binding.paramCount() == expectedParams
                                    : args.size() == expectedParams);
            if (directJvm != null && arityOk) {
                String desc = emitter.nominalTypes.bridgeDescriptor(sig);
                if (emitter.bridges.interfaceHasMethod(
                        info.directBabbleTypeId(), info.memberName(), desc)) {
                    String targetMethod =
                            emitter.bridges.resolveInterfaceJvmMethodName(
                                    info.directBabbleTypeId(), info.memberName(), sig);
                    List<HirExpr> argExprs = c.argExprs();
                    String currentOwnerJvm = emitter.currentOwnerJvmName();
                    String expectedOwnerJvm = null;
                    if (info.ownerIsInterface()) {
                        InterfaceGen ownerIface = emitter.interfaceGenByTypeId(info.ownerTypeId());
                        if (ownerIface != null) {
                            expectedOwnerJvm = ownerIface.name;
                        }
                    } else if (t.ownerClassId() >= 0) {
                        ClassGen ownerCls = emitter.classGen(t.ownerClassId());
                        if (ownerCls != null) {
                            expectedOwnerJvm = ownerCls.name;
                        }
                    }
                    if (expectedOwnerJvm != null && expectedOwnerJvm.equals(currentOwnerJvm)) {
                        if (mc.methodClass != null || mc.methodInterface != null) {
                            mv.aload(0);
                        } else {
                            emitter.loadVarOrName(t.thisVar(), "this", ln);
                            emitter.convertStack(mc.stackKind, PrimitiveKind.NONE);
                            emitter.ensureRefInternalName(expectedOwnerJvm);
                        }
                        emitDirectSuperInvoke(
                                Opcode.INVOKESPECIAL,
                                directJvm,
                                targetMethod,
                                desc,
                                true,
                                argExprs,
                                binding,
                                sig,
                                c.meta());
                        return;
                    }
                }
            }
        }

        emitter.loadVarOrName(t.thisVar(), "this", ln);
        emitter.convertStack(mc.stackKind, PrimitiveKind.NONE);
        emitter.emitTypeRef(t.superTypeRef());
        mv.ldc(t.memberName());
        emitArgsAndNames(args, binding, names);
        emitter.constantPool.emitCallSite(mv, t.callSite(), false);
        mc.line(ln);
        mv.invokestatic(
                RUNTIME + "Supers",
                "call",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;[Ljava/lang/Object;[Ljava/lang/String;L"
                        + CALL_SITE
                        + ";)Ljava/lang/Object;");
        mc.stackKind = PrimitiveKind.NONE;
        finishCallCheck(c.meta());
    }

    private void emitDirectSuperInvoke(
            Opcode opcode,
            String owner,
            String methodName,
            String desc,
            boolean isInterface,
            List<HirExpr> argExprs,
            LoweringTargets.ArgumentBinding binding,
            LoweringTargets.FunctionSignature sig,
            ExprMeta meta) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        emitBoundTypedArgs(
                argExprs,
                binding,
                sig.parameterKinds(),
                emitter.nominalTypes.resolvedParamDescs(sig));
        if (sig.hasOptionalMask()) {
            pushSpecMask(mv, binding, sig.optionalParams());
        }
        mc.line(meta.line());
        mv.invoke(opcode, owner, methodName, desc, isInterface);
        mc.stackKind = sig.returnKind();
        finishCallCheck(meta);
    }

    static void pushSpecMask(
            JvmCodeWriter mv, LoweringTargets.ArgumentBinding binding, boolean[] optionalFlags) {
        if (optionalFlags == null || optionalFlags.length == 0) {
            return;
        }
        int optCount = 0;
        for (boolean b : optionalFlags) {
            if (b) {
                optCount++;
            }
        }
        if (optCount == 0) {
            return;
        }
        long mask = binding != null ? binding.specMaskFor(optionalFlags) : 0L;
        if (optCount > 32) {
            ConstantPool.pushLong(mv, mask);
        } else {
            ConstantPool.pushInt(mv, (int) mask);
        }
    }

    void emitSelfTailCall(HirExpr.SelfTailCall c) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        HirFunction fn = emitter.module.function(c.functionId());
        MethodEmitContext.TailLoop loop = mc.tailLoop;
        if (loop == null || mc.methodOwnerId != fn.id()) {
            throw new IllegalStateException(
                    "Self tail call of function #"
                            + fn.id()
                            + " outside of its body at line "
                            + c.meta().line());
        }
        List<HirExpr> args = callArgExprs(c.args());
        LoweringTargets.ArgumentBinding binding = c.binding();
        int count = fn.params().size();
        if (loop.paramSlots() != null) {
            PrimitiveKind[] kinds = paramKindsOf(fn);
            emitBoundTypedArgs(args, binding, kinds, emitter.nominalTypes.resolvedParamDescs(fn));
            HirFunction.OptionalMaskKind maskKind = fn.optionalMaskKind();
            if (maskKind == HirFunction.OptionalMaskKind.INT) {
                ConstantPool.pushInt(
                        mv, binding != null ? (int) binding.specMaskFor(fn.optionalFlags()) : 0);
                mv.istore(loop.maskSlot());
            } else if (maskKind == HirFunction.OptionalMaskKind.LONG) {
                ConstantPool.pushLong(
                        mv, binding != null ? binding.specMaskFor(fn.optionalFlags()) : 0L);
                mv.lstore(loop.maskSlot());
            }
            for (int i = count - 1; i >= 0; i--) {
                storeKindOn(mv, kinds[i], loop.paramSlots()[i]);
            }
        } else {
            if (binding != null) {
                emitBoundArgumentsArray(args, binding);
            } else {
                emitArgumentsArray(c.args());
            }
            int argsSlot =
                    mc.methodClass != null ? MethodEntryEmitter.METHOD_ARRAY_ARGS : HirEmitter.ARGS;
            int namesSlot =
                    mc.methodClass != null
                            ? MethodEntryEmitter.METHOD_ARRAY_NAMES
                            : HirEmitter.NAMES;
            mv.astore(argsSlot);
            mv.aconst_null();
            mv.astore(namesSlot);
        }
        mc.line(c.meta().line());
        mv.goto_(loop.head());
        mv.aconst_null();
        mc.stackKind = PrimitiveKind.NONE;
    }

    private void emitSelfRecurseCall(HirExpr.Call c, HirCallTarget.SelfRecurse t) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        HirFunction fn = emitter.module.function(t.functionId());
        emitter.ensureFunctionScheduled(fn);
        int ln = c.meta().line();
        LoweringTargets.ArgumentBinding binding = t.binding();
        boolean isMethod = mc.methodClass != null;
        boolean isIfaceDefault = mc.methodInterface != null;
        boolean captureFree =
                !isMethod && !isIfaceDefault && emitter.captureFreeFunctions.contains(fn.id());
        if (isMethod || isIfaceDefault) {
            mv.aload(0);
        } else if (!captureFree) {
            mv.aload(mc.selfLocal);
            mv.aload(mc.thizLocal);
        }
        Opcode opcode =
                isMethod
                        ? Opcode.INVOKEVIRTUAL
                        : (isIfaceDefault ? Opcode.INVOKESPECIAL : Opcode.INVOKESTATIC);
        String owner =
                isMethod
                        ? mc.methodClass.name
                        : (isIfaceDefault
                                ? mc.methodInterface.name
                                : emitter.functionOwnerJvmName(fn));
        String baseName = isIfaceDefault ? mc.currentMethodName : fn.jvmMethodName();
        boolean itf = isIfaceDefault || (!isMethod && emitter.functionOwnerIsInterface(fn));
        emitBoundTypedArgs(
                c.argExprs(),
                binding,
                paramKindsOf(fn),
                emitter.nominalTypes.resolvedParamDescs(fn));
        if (fn.hasOptionalMask()) {
            pushSpecMask(mv, binding, fn.optionalFlags());
        }
        mc.line(ln);
        mv.invoke(
                opcode,
                owner,
                baseName,
                (isMethod || isIfaceDefault)
                        ? emitter.nominalTypes.methodSpecDescriptor(fn)
                        : emitter.nominalTypes.functionSpecDescriptor(fn, captureFree),
                itf);
        mc.stackKind = fn.returnKind();
        finishCallCheck(c.meta());
    }

    private void emitDirectBabbleCall(HirExpr.Call c, HirCallTarget.DirectBabble t) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int ln = c.meta().line();
        LoweringTargets.ArgumentBinding binding = t.binding();

        String ownerJvm;
        String methodName;
        boolean ownerIsIface;
        boolean hasOptionalMask;
        boolean[] optionalFlags;
        boolean captureFreeStatic;
        PrimitiveKind[] paramKinds;
        String[] paramNominalDescs;
        String specDesc;
        PrimitiveKind returnKind;
        if (t.externalTarget() != null) {
            LoweringTargets.ExportedFunctionTarget ext = t.externalTarget();
            LoweringTargets.FunctionSignature sig = ext.signature();
            ownerJvm = ext.ownerJvmName();
            methodName = ext.jvmMethodName();
            ownerIsIface = ext.ownerIsInterface();
            hasOptionalMask = sig.hasOptionalMask();
            optionalFlags = sig.optionalParams();
            captureFreeStatic = ext.captureFreeStatic();
            paramKinds = sig.parameterKinds();
            paramNominalDescs = emitter.nominalTypes.resolvedParamDescs(sig);
            specDesc = emitter.nominalTypes.functionSpecDescriptor(sig, captureFreeStatic);
            returnKind = sig.returnKind();
        } else {
            HirFunction fn = emitter.module.function(t.targetFunctionId());
            emitter.ensureFunctionScheduled(fn);
            ownerJvm = emitter.functionOwnerJvmName(fn);
            methodName = fn.jvmMethodName();
            ownerIsIface = emitter.functionOwnerIsInterface(fn);
            hasOptionalMask = fn.hasOptionalMask();
            optionalFlags = fn.optionalFlags();
            captureFreeStatic = emitter.captureFreeFunctions.contains(fn.id());
            paramKinds = paramKindsOf(fn);
            paramNominalDescs = emitter.nominalTypes.resolvedParamDescs(fn);
            specDesc = emitter.nominalTypes.functionSpecDescriptor(fn, captureFreeStatic);
            returnKind = fn.returnKind();
        }

        if (captureFreeStatic) {
            if (!HirCaptureFreeAnalysis.isPureDefinedStaticCallee(c.receiver())) {
                emitter.emitBoxed(c.receiver());
                mv.pop();
            }
        } else {
            emitter.emitBoxed(c.receiver());
            mv.checkcast(COMPILED_FUNCTION);
            mv.getstatic(RUNTIME + "Undefined", "UNBOUND", "L" + RUNTIME + "Undefined;");
        }
        emitBoundTypedArgs(c.argExprs(), binding, paramKinds, paramNominalDescs);
        if (hasOptionalMask) {
            pushSpecMask(mv, binding, optionalFlags);
        }
        mc.line(ln);
        mv.invokestatic(ownerJvm, methodName, specDesc, ownerIsIface);
        mc.stackKind = returnKind;
        finishCallCheck(c.meta());
    }

    private void emitDirectStaticMethodCall(HirExpr.Call c, HirCallTarget.DirectStaticMethod t) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int ln = c.meta().line();
        LoweringTargets.ArgumentBinding binding = t.binding();

        String ownerJvm;
        String methodName;
        boolean ownerIsIface;
        boolean hasOptionalMask;
        boolean[] optionalFlags;
        boolean captureFreeStatic;
        PrimitiveKind[] paramKinds;
        String specDesc;
        PrimitiveKind returnKind;
        int staticSlotIndex;
        String[] paramNominalDescs;
        if (t.externalTarget() != null) {
            LoweringTargets.ExportedFunctionTarget ext = t.externalTarget();
            LoweringTargets.FunctionSignature sig = ext.signature();
            ownerJvm = ext.ownerJvmName();
            methodName = ext.jvmMethodName();
            ownerIsIface = ext.ownerIsInterface();
            hasOptionalMask = sig.hasOptionalMask();
            optionalFlags = sig.optionalParams();
            captureFreeStatic = ext.captureFreeStatic();
            paramKinds = sig.parameterKinds();
            paramNominalDescs = emitter.nominalTypes.resolvedParamDescs(sig);
            specDesc = emitter.nominalTypes.functionSpecDescriptor(sig, captureFreeStatic);
            returnKind = sig.returnKind();
            staticSlotIndex = ext.staticSlotIndex();
        } else {
            HirFunction fn = emitter.module.function(t.targetFunctionId());
            emitter.ensureFunctionScheduled(fn);
            ownerJvm = emitter.functionOwnerJvmName(fn);
            methodName = fn.jvmMethodName();
            ownerIsIface = emitter.functionOwnerIsInterface(fn);
            hasOptionalMask = fn.hasOptionalMask();
            optionalFlags = fn.optionalFlags();
            captureFreeStatic = emitter.captureFreeFunctions.contains(fn.id());
            paramKinds = paramKindsOf(fn);
            paramNominalDescs = emitter.nominalTypes.resolvedParamDescs(fn);
            specDesc = emitter.nominalTypes.functionSpecDescriptor(fn, captureFreeStatic);
            returnKind = fn.returnKind();
            staticSlotIndex =
                    captureFreeStatic
                                    && HirCaptureFreeAnalysis.isPureDefinedStaticCallee(
                                            c.receiver())
                            ? -1
                            : resolveLocalStaticSlotIndex(t.targetFunctionId());
        }

        if (captureFreeStatic) {
            if (!HirCaptureFreeAnalysis.isPureDefinedStaticCallee(c.receiver())) {
                if (t.externalTarget() != null) {
                    emitter.emitBoxed(c.receiver());
                    mv.pop();
                } else {
                    emitter.emitBoxed(c.receiver());
                    mv.checkcast(RUNTIME + "BabbleType");
                    ConstantPool.pushInt(mv, staticSlotIndex);
                    mc.line(ln);
                    mv.invokevirtual(
                            RUNTIME + "BabbleType", "staticMethodRaw", "(I)Ljava/lang/Object;");
                    mv.pop();
                }
            }
        } else {
            emitter.emitBoxed(c.receiver());
            mv.checkcast(RUNTIME + "BabbleType");
            mv.dup();
            ConstantPool.pushInt(mv, staticSlotIndex);
            mc.line(ln);
            mv.invokevirtual(RUNTIME + "BabbleType", "staticMethodRaw", "(I)Ljava/lang/Object;");
            if (t.overloadAltIndex() >= 0) {
                ConstantPool.pushInt(mv, t.overloadAltIndex());
                mv.invokestatic(
                        RUNTIME + "OverloadSet",
                        "memberOf",
                        "(Ljava/lang/Object;I)L" + RUNTIME + "Callable;");
            }
            mv.checkcast(COMPILED_FUNCTION);
            mv.swap();
        }
        emitBoundTypedArgs(c.argExprs(), binding, paramKinds, paramNominalDescs);
        if (hasOptionalMask) {
            pushSpecMask(mv, binding, optionalFlags);
        }
        mc.line(ln);
        mv.invokestatic(ownerJvm, methodName, specDesc, ownerIsIface);
        mc.stackKind = returnKind;
        finishCallCheck(c.meta());
    }

    private int resolveLocalStaticSlotIndex(int fnId) {
        if (localStaticSlotIndex == null) {
            localStaticSlotIndex = new HashMap<>();
            for (HirClass cls : emitter.module.classes().values()) {
                indexStaticBlockSlots(cls.shape(), cls.staticBlock(), localStaticSlotIndex);
            }
            for (HirInterface iface : emitter.module.interfaces().values()) {
                indexStaticBlockSlots(iface.shape(), iface.staticBlock(), localStaticSlotIndex);
            }
        }
        return localStaticSlotIndex.get(fnId);
    }

    private static void indexStaticBlockSlots(
            ClassShape shape, HirStaticBlock block, Map<Integer, Integer> out) {
        if (shape == null || block == null) {
            return;
        }
        for (HirExpr stmt : block.body()) {
            HirExpr u = HirRewriter.unwrapTransparent(stmt);
            if (!(u instanceof HirExpr.Def sd)
                    || sd.target().kind() != LoweringTargets.DefKind.STATIC) {
                continue;
            }
            int sIdx = shape.staticIndex(sd.name());
            if (sIdx < 0) {
                continue;
            }
            HirExpr sv = HirRewriter.unwrapTransparent(sd.value());
            if (sv instanceof HirExpr.FunctionRef ref) {
                out.put(ref.functionId(), sIdx);
            } else if (sv instanceof HirExpr.MakeOverloadSet mos) {
                for (HirExpr op : mos.operands()) {
                    if (HirRewriter.unwrapTransparent(op) instanceof HirExpr.FunctionRef ref) {
                        out.put(ref.functionId(), sIdx);
                    }
                }
            }
        }
    }

    private void emitDirectThisMethodCall(HirExpr.Call c, HirCallTarget.DirectThisMethod t) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int ln = c.meta().line();
        List<HirCallArg> args = c.args();
        LoweringTargets.ArgumentBinding binding = t.binding();
        String[] names = binding != null ? null : callArgNames(args);

        if (t.externalClassJvmName() != null) {
            emitExternalDirectMethodCall(c, t, ln, args, binding, names);
            return;
        }

        ClassGen gen = emitter.classGen(t.classId());
        HirFunction fn = emitter.module.function(t.targetFunctionId());
        emitter.ensureFunctionScheduled(fn);
        if (t.receiverText() != null) {
            emitter.emitBoxed(c.receiver());
            emitter.emitRequireNonNullOnStack(c.receiver(), t.receiverText(), ln, "notAScope");
            emitter.ensureRefInternalName(gen.name);
        } else {
            emitter.assigns.loadThisAs(c.receiver(), gen);
        }
        int memberIdx = gen.shape.memberIndex(t.memberName());
        if (memberIdx >= 0 && !gen.isStaticMethodMember(memberIdx)) {
            mv.dup();
            mv.getfield(gen.name, t.memberName(), "Ljava/lang/Object;");
            mv.ldc(t.memberName());
            mc.line(ln);
            mv.invokestatic(
                    CLASSES, "member", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
            mv.pop();
        }
        String jvmMethod = fn.jvmMethodName();
        int count = fn.params().size();
        if (fn.hasSpec()
                && (binding != null
                        ? binding.paramCount() == count
                        : (names == null && args.size() == count))) {
            emitBoundTypedArgs(
                    c.argExprs(),
                    binding,
                    paramKindsOf(fn),
                    emitter.nominalTypes.resolvedParamDescs(fn));
            if (fn.hasOptionalMask()) {
                pushSpecMask(mv, binding, fn.optionalFlags());
            }
            mc.line(ln);
            mv.invokevirtual(gen.name, jvmMethod, emitter.nominalTypes.methodSpecDescriptor(fn));
            mc.stackKind = fn.returnKind();
            finishCallCheck(c.meta());
            return;
        }
        if (!fn.hasSpec()) {
            emitArgsAndNames(args, binding, names);
            emitter.constantPool.emitCallSite(mv, t.callSite(), false);
            mc.line(ln);
            mv.invokevirtual(gen.name, jvmMethod, METHOD_DESCRIPTOR);
            mc.stackKind = PrimitiveKind.NONE;
            finishCallCheck(c.meta());
            return;
        }
        int recvTmp = mc.acquireTemp();
        mv.astore(recvTmp);
        emitter.emitCompiledMethodConstant(mv, fn, gen);
        mv.aload(recvTmp);
        mc.releaseTemp(recvTmp);
        emitArgsAndNames(args, binding, names);
        emitter.constantPool.emitCallSite(mv, t.callSite(), false);
        mc.line(ln);
        mv.invokevirtual(
                COMPILED_METHOD,
                "invoke",
                "(Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                        + CALL_SITE
                        + ";)Ljava/lang/Object;");
        mc.stackKind = PrimitiveKind.NONE;
        finishCallCheck(c.meta());
    }

    private void emitExternalDirectMethodCall(
            HirExpr.Call c,
            HirCallTarget.DirectThisMethod t,
            int ln,
            List<HirCallArg> args,
            LoweringTargets.ArgumentBinding binding,
            String[] names) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        String ownerJvm = t.externalClassJvmName();
        LoweringTargets.FunctionSignature sig = t.externalSignature();
        String jvmMethod =
                sig.jvmMethodName() != null
                        ? sig.jvmMethodName()
                        : (t.overloadAltIndex() >= 0
                                ? "m$" + t.memberName() + "$" + t.overloadAltIndex()
                                : "m$" + t.memberName());
        emitter.emitBoxed(c.receiver());
        emitter.emitRequireNonNullOnStack(
                c.receiver(),
                t.receiverText() != null ? t.receiverText() : "this",
                ln,
                "notAScope");
        emitter.ensureRefInternalName(ownerJvm);
        int count = sig.parameterKinds().length;
        if (sig.hasSpec()
                && (binding != null
                        ? binding.paramCount() == count
                        : (names == null && args.size() == count))) {
            emitBoundTypedArgs(
                    c.argExprs(),
                    binding,
                    sig.parameterKinds(),
                    emitter.nominalTypes.resolvedParamDescs(sig));
            if (sig.hasOptionalMask()) {
                pushSpecMask(mv, binding, sig.optionalParams());
            }
            mc.line(ln);
            mv.invokevirtual(ownerJvm, jvmMethod, emitter.nominalTypes.methodSpecDescriptor(sig));
            mc.stackKind = sig.returnKind();
            finishCallCheck(c.meta());
            return;
        }
        mv.ldc(t.memberName());
        mv.iconst_0();
        mc.line(ln);
        mv.invokestatic(
                BABBLE_OBJECTS,
                "getMember",
                "(Ljava/lang/Object;Ljava/lang/String;Z)Ljava/lang/Object;");
        if (t.overloadAltIndex() >= 0) {
            ConstantPool.pushInt(mv, t.overloadAltIndex());
            mv.invokestatic(OVERLOAD_SET, "memberOf", "(Ljava/lang/Object;I)L" + CALLABLE + ";");
        } else {
            emitter.constantPool.emitCallSite(mv, t.callSite(), false);
            mv.invokestatic(
                    RUNTIME + "Calls",
                    "callable",
                    "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";");
        }
        emitArgsAndNames(args, binding, names);
        emitter.constantPool.emitCallSite(mv, t.callSite(), false);
        mc.line(ln);
        mv.invokeinterface(CALLABLE, "call", CALLABLE_CALL_DESC);
        mc.stackKind = PrimitiveKind.NONE;
        finishCallCheck(c.meta());
    }

    boolean canUseStaticRecordClass(
            HirExpr.DirectNew r, java.util.Map<String, Integer> topLevelCaptureFreeClasses) {
        if (r.classJvmName() == null || r.classRefIsInstance()) {
            return false;
        }
        if (r.classRef() == null
                || (r.classRef() instanceof HirExpr.Const c && c.value() == null)) {
            return true;
        }
        return r.classId() >= 0
                && r.classRef() instanceof HirExpr.NameRead nr
                && nr.finalBinding()
                && nr.definitelyDefined()
                && nr.meta().checkedType() == null
                && Integer.valueOf(r.classId()).equals(topLevelCaptureFreeClasses.get(nr.name()));
    }

    void emitDirectNew(HirExpr.DirectNew r) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int ln = r.meta().line();
        if (r.directJvmInit()) {
            if (r.singletonBabbleClass()) {
                if (!org.babblelang.ir.hir.HirCaptureFreeAnalysis.canElideSingletonClassRef(r)) {
                    emitter.emitBoxed(r.classRef());
                    mv.pop();
                }
                mv.new_(r.classJvmName());
                mv.dup();
                emitBoundTypedArgs(
                        r.args(),
                        r.binding(),
                        r.paramKinds(),
                        emitter.nominalTypes.resolvedParamDescs(r));
                mc.line(ln);
                mv.invokespecial(
                        r.classJvmName(),
                        "<init>",
                        emitter.nominalTypes.directJvmInitDescriptor(
                                r.paramKinds(), r.paramNominalDescriptors(), true));
            } else {
                mv.new_(r.classJvmName());
                mv.dup();
                emitDirectNewBabbleClass(r, mv);
                emitBoundTypedArgs(
                        r.args(),
                        r.binding(),
                        r.paramKinds(),
                        emitter.nominalTypes.resolvedParamDescs(r));
                mc.line(ln);
                mv.invokespecial(
                        r.classJvmName(),
                        "<init>",
                        emitter.nominalTypes.directJvmInitDescriptor(
                                r.paramKinds(), r.paramNominalDescriptors(), false));
            }
            mc.stackRefInternalName = r.classJvmName();
            emitter.ensureRefInternalName(r.classJvmName());
            mc.stackKind = PrimitiveKind.NONE;
            finishCallCheck(r.meta());
            return;
        }
        if (r.singletonBabbleClass()) {
            if (!org.babblelang.ir.hir.HirCaptureFreeAnalysis.canElideSingletonClassRef(r)) {
                emitter.emitBoxed(r.classRef());
                mv.pop();
            }
        } else {
            emitDirectNewBabbleClass(r, mv);
        }
        emitBoundTypedArgs(
                r.args(), r.binding(), r.paramKinds(), emitter.nominalTypes.resolvedParamDescs(r));
        if (r.hasOptionalMask()) {
            ConstantPool.pushInt(
                    mv,
                    r.binding() != null
                            ? r.binding().specMaskFor(r.optionalParamBits(), r.paramKinds().length)
                            : 0);
        }
        mc.line(ln);
        mv.invokestatic(
                r.classJvmName(),
                ClassGen.fastRecordFactoryName(r.ctorIndex()),
                emitter.nominalTypes.fastRecordFactoryDescriptor(
                        r.classJvmName(),
                        r.paramKinds(),
                        r.paramNominalDescriptors(),
                        r.hasOptionalMask(),
                        r.singletonBabbleClass()));
        emitter.ensureRefInternalName(r.classJvmName());
        mc.stackKind = PrimitiveKind.NONE;
        finishCallCheck(r.meta());
    }

    private void emitDirectNewBabbleClass(HirExpr.DirectNew r, JvmCodeWriter mv) {
        if (canUseStaticRecordClass(r, emitter.frameVars.topLevelCaptureFreeClasses())) {
            mv.ldc(JvmClassHierarchy.classDescOf(r.classJvmName()));
            mv.getstatic(r.classJvmName(), "$babble$class$static", "L" + BABBLE_CLASS + ";");
            mv.invokestatic(
                    SCRIPT_RUNTIME,
                    "compiledClass",
                    "(Ljava/lang/Class;L" + BABBLE_CLASS + ";)L" + BABBLE_CLASS + ";");
        } else {
            emitter.emitBoxed(r.classRef());
            if (r.classRefIsInstance()) {
                emitter.ensureRefInternalName(r.classJvmName());
                mv.invokevirtual(r.classJvmName(), "$babble$class", "()L" + BABBLE_CLASS + ";");
            } else {
                mv.checkcast(BABBLE_CLASS);
            }
        }
    }

    void emitRecordReuse(HirExpr.RecordReuse r) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        org.babblelang.ir.hir.HirClass cls =
                r.classId() >= 0 ? emitter.module.clazz(r.classId()) : null;
        if (cls == null) {
            throw new IllegalStateException("RecordReuse requires local HirClass #" + r.classId());
        }
        ClassGen gen = emitter.classGen(r.classId());
        int targetLocal = mc.acquireTemp();
        emitter.emitBoxed(r.target());
        emitter.ensureRefInternalName(r.classJvmName());
        mv.astore(targetLocal);
        PrimitiveKind[] kinds = r.paramKinds();
        int[] argLocals = new int[r.args().size()];
        for (int i = 0; i < r.args().size(); i++) {
            emitter.emitAs(r.args().get(i), kinds[i]);
            argLocals[i] = mc.acquireTemp(kinds[i]);
            storeKindOn(mv, kinds[i], argLocals[i]);
        }
        for (int i = 0; i < r.args().size(); i++) {
            int memberIdx = cls.params().get(i).memberIndex();
            PrimitiveKind mk = cls.memberKinds()[memberIdx];
            mv.aload(targetLocal);
            loadKindOn(mv, kinds[i], argLocals[i]);
            mc.releaseTemp(argLocals[i], kinds[i]);
            if (kinds[i] != mk) {
                if (kinds[i].isPrimitive() && !mk.isPrimitive()) {
                    boxOn(mv, kinds[i]);
                } else if (!kinds[i].isPrimitive() && mk.isPrimitive()) {
                    unboxOn(mv, mk);
                }
            }
            String fDesc = gen != null ? gen.fieldDescriptor(memberIdx) : jvmDescriptor(mk);
            if (!mk.isPrimitive()) {
                emitter.ensureRefDescriptor(fDesc);
            }
            mv.putfield(r.classJvmName(), cls.shape().member(memberIdx), fDesc);
        }
        mv.aload(targetLocal);
        emitter.ensureRefInternalName(r.classJvmName());
        mc.releaseTemp(targetLocal);
        mc.stackKind = PrimitiveKind.NONE;
        finishCallCheck(r.meta());
    }

    private void emitInterfaceCall(HirExpr.Call c, HirCallTarget.Interface t) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        String ifaceJvm = emitter.allInterfaceJvmNames.get(t.interfaceTypeId());
        LoweringTargets.FunctionSignature sig = t.signature();
        LoweringTargets.ArgumentBinding binding = t.binding();
        emitter.emitBoxed(c.receiver());
        emitter.emitRequireNonNullOnStack(
                c.receiver(), t.receiverText(), t.selectorLine(), "notAScope");
        emitter.ensureRefInternalName(ifaceJvm);
        emitBoundTypedArgs(
                c.argExprs(),
                binding,
                sig.parameterKinds(),
                emitter.nominalTypes.resolvedParamDescs(sig));
        if (sig.hasOptionalMask()) {
            pushSpecMask(mv, binding, sig.optionalParams());
        }
        mc.line(c.meta().line());
        mv.invokeinterface(
                ifaceJvm,
                emitter.bridges.resolveInterfaceJvmMethodName(
                        t.interfaceTypeId(), t.memberName(), sig),
                emitter.nominalTypes.bridgeDescriptor(sig));
        mc.stackKind = sig.returnKind();
        finishCallCheck(c.meta());
    }

    // ---------------------------------------------------------------- safe & dynamic calls

    private void emitSafeCall(HirExpr.Call c, HirCallTarget.Safe t) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        JvmLabel nonNull = new JvmLabel();
        JvmLabel end = new JvmLabel();
        emitter.emitBoxed(c.receiver());
        mv.dup();
        mv.ifnonnull(nonNull);
        mv.pop();
        mv.aconst_null();
        mv.goto_(end);
        mv.labelBinding(nonNull);
        emitter.assigns.selectReceiverMember(t.selectorLine(), t.receiverText(), t.memberName());
        if (t.selectorCheckedType() != null) {
            mc.line(t.selectorLine());
            emitter.controlOps.checkType(t.selectorCheckedType());
        }
        emitCallWithCallee(
                c.meta().line(),
                t.callSite(),
                false,
                t.binding() != null ? null : callArgNames(c.args()),
                c.args(),
                t.binding(),
                t.babbleSig());
        emitter.convertStack(mc.stackKind, PrimitiveKind.NONE);
        if (c.meta().checkedType() != null) {
            mc.line(c.meta().line());
            emitter.controlOps.checkType(c.meta().checkedType());
        }
        mv.labelBinding(end);
        mc.line(c.meta().line());
        mc.stackKind = PrimitiveKind.NONE;
    }

    private static boolean mayReadArgTexts(HirExpr callee) {
        if (callee instanceof HirExpr.NameRead nr) {
            return switch (nr.name()) {
                case "import",
                        "importe",
                        "print",
                        "println",
                        "affiche",
                        "afficherc",
                        "same",
                        "classof",
                        "move",
                        "freeze",
                        "discard" ->
                        false;
                default -> true;
            };
        }
        return true;
    }

    private void emitDynamicCall(HirExpr.Call c, HirCallTarget.Dynamic t) {
        if (t.constructorIndex() >= 0) {
            emitter.entries.emitBabbleConstructorCall(c, t);
            return;
        }
        emitter.emitBoxed(c.receiver());
        emitCallWithCallee(
                c.meta().line(),
                t.callSite(),
                mayReadArgTexts(c.receiver()),
                t.binding() != null ? null : callArgNames(c.args()),
                c.args(),
                t.binding(),
                t.babbleSig());
        finishCallCheck(c.meta());
    }

    private void emitCallWithCallee(
            int lineNumber,
            org.babblelang.common.CallSite site,
            boolean keepArgTexts,
            String[] names,
            List<HirCallArg> parameters,
            LoweringTargets.ArgumentBinding binding,
            LoweringTargets.FunctionSignature sig) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        mc.line(lineNumber);
        emitter.constantPool.emitCallSite(mv, site, keepArgTexts);
        mv.invokestatic(
                RUNTIME + "Calls",
                "callable",
                "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";");

        boolean hasTupleSpread = binding == null && hasTupleSpread(parameters);
        if (!hasTupleSpread
                && sig != null
                && sig.parameterKinds().length <= 32
                && names == null
                && (binding != null
                        ? binding.paramCount() == sig.parameterKinds().length
                        : parameters.size() == sig.parameterKinds().length)) {
            int missingBits = binding != null ? binding.missingParamBits() : 0;
            emitter.constantPool.emitCallSite(mv, site, keepArgTexts);
            StringBuilder desc =
                    new StringBuilder("(L")
                            .append(CALLABLE)
                            .append(";L")
                            .append(CALL_SITE)
                            .append(';');
            for (PrimitiveKind pk : sig.parameterKinds()) {
                desc.append(jvmDescriptor(pk));
            }
            desc.append(')').append(jvmDescriptor(sig.returnKind()));
            emitBoundTypedArgs(callArgExprs(parameters), binding, sig.parameterKinds());
            mc.line(lineNumber);
            String halfTags = halfCallTags(sig.parameterKinds(), sig.returnKind());
            String flagSets = emitter.constantPool.packFlagSets(sig);
            if (!flagSets.isEmpty()) {
                mv.invokedynamic(
                        "typedCallFlagSets",
                        desc.toString(),
                        TYPED_CALL_FLAG_SETS_BOOTSTRAP,
                        missingBits,
                        halfTags != null ? halfTags : "",
                        flagSets);
            } else if (halfTags != null) {
                mv.invokedynamic(
                        "typedCallTagged",
                        desc.toString(),
                        TYPED_CALL_TAGGED_BOOTSTRAP,
                        missingBits,
                        halfTags);
            } else if (missingBits != 0) {
                mv.invokedynamic(
                        "typedCallOpt", desc.toString(), TYPED_CALL_OPT_BOOTSTRAP, missingBits);
            } else {
                mv.invokedynamic("typedCall", desc.toString(), TYPED_CALL_BOOTSTRAP);
            }
            mc.stackKind = sig.returnKind();
            return;
        }
        if (binding != null) {
            int effective = effectiveParamCount(binding);
            if (effective <= HirFunction.MAX_SPREAD) {
                mv.aconst_null();
                emitter.constantPool.emitCallSite(mv, site, keepArgTexts);
                emitBoundBoxedArgs(callArgExprs(parameters), binding, effective, true);
                emitInvokeDynamicCall(mv, mc, effective, lineNumber);
                return;
            }
        } else if (!hasTupleSpread && parameters.size() <= HirFunction.MAX_SPREAD) {
            if (names != null) {
                emitter.getStringArray(names);
            } else {
                mv.aconst_null();
            }
            emitter.constantPool.emitCallSite(mv, site, keepArgTexts);
            for (HirCallArg parameter : parameters) {
                emitter.emitBoxed(parameter.value());
            }
            emitInvokeDynamicCall(mv, mc, parameters.size(), lineNumber);
            return;
        }
        emitArgsAndNames(parameters, binding, names);
        emitter.constantPool.emitCallSite(mv, site, keepArgTexts);
        mc.line(lineNumber);
        mv.invokeinterface(CALLABLE, "call", CALLABLE_CALL_DESC);
        mc.stackKind = PrimitiveKind.NONE;
    }

    private static void emitInvokeDynamicCall(
            JvmCodeWriter mv, MethodEmitContext mc, int arity, int lineNumber) {
        mc.line(lineNumber);
        mv.invokedynamic(
                "call",
                "(L"
                        + CALLABLE
                        + ";[Ljava/lang/String;L"
                        + CALL_SITE
                        + ";"
                        + "Ljava/lang/Object;".repeat(arity)
                        + ")Ljava/lang/Object;",
                CALL_BOOTSTRAP);
        mc.stackKind = PrimitiveKind.NONE;
    }

    private void emitArgsAndNames(
            List<HirCallArg> args, LoweringTargets.ArgumentBinding binding, String[] names) {
        JvmCodeWriter mv = ctx().mv;
        if (binding != null) {
            emitBoundArgumentsArray(callArgExprs(args), binding);
            mv.aconst_null();
        } else if (hasTupleSpread(args)) {
            MethodEmitContext mc = ctx();
            int rawSlot = mc.newLocal();
            emitArgumentsArray(args);
            mv.astore(rawSlot);
            mv.aload(rawSlot);
            emitSpreadMask(mv, args);
            mv.invokestatic(SPREADS, "expandArgs", "([Ljava/lang/Object;[Z)[Ljava/lang/Object;");
            if (names != null) {
                emitter.getStringArray(names);
                mv.aload(rawSlot);
                emitSpreadMask(mv, args);
                mv.invokestatic(
                        SPREADS,
                        "expandNames",
                        "([Ljava/lang/String;[Ljava/lang/Object;[Z)[Ljava/lang/String;");
            } else {
                mv.aconst_null();
            }
        } else {
            emitArgumentsArray(args);
            if (names != null) {
                emitter.getStringArray(names);
            } else {
                mv.aconst_null();
            }
        }
    }

    private static boolean hasTupleSpread(List<HirCallArg> args) {
        for (HirCallArg a : args) {
            if (a.spread()) {
                return true;
            }
        }
        return false;
    }

    private static void emitSpreadMask(JvmCodeWriter mv, List<HirCallArg> args) {
        ConstantPool.pushInt(mv, args.size());
        mv.newarray(TypeKind.BOOLEAN);
        for (int i = 0; i < args.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            mv.insn(args.get(i).spread() ? Opcode.ICONST_1 : Opcode.ICONST_0);
            mv.bastore();
        }
    }

    // ---------------------------------------------------------------- unified bound-argument
    // marshaling

    private record BoundArgTemps(int[] locals, PrimitiveKind[] kinds) {}

    /**
     * Evaluates reordered or rest-bearing call arguments left-to-right into fresh temporary locals
     * of their target {@link PrimitiveKind}. Shared by typed, boxed, and array-packed
     * bound-argument emitters.
     */
    private BoundArgTemps evaluateBoundArgsToTemps(
            List<HirExpr> sourceArgs,
            LoweringTargets.ArgumentBinding binding,
            PrimitiveKind[] targetKinds) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int[] map = binding.paramToArg();
        int restParam = binding.restParam();
        PrimitiveKind[] argKinds = new PrimitiveKind[sourceArgs.size()];
        Arrays.fill(argKinds, PrimitiveKind.NONE);
        if (targetKinds != null) {
            for (int p = 0; p < targetKinds.length && p < map.length; p++) {
                if (p != restParam && map[p] >= 0 && map[p] < argKinds.length) {
                    argKinds[map[p]] = targetKinds[p];
                }
            }
        }
        if (restParam >= 0
                && !anyTrue(binding.restArgIsSpread())
                && binding.restElementKind().isPrimitive()) {
            for (int a : binding.restArgs()) {
                argKinds[a] = binding.restElementKind();
            }
        }
        int[] tempLocals = new int[sourceArgs.size()];
        for (int a = 0; a < sourceArgs.size(); a++) {
            emitter.emitAs(sourceArgs.get(a), argKinds[a]);
            tempLocals[a] = mc.newLocal(argKinds[a]);
            storeKindOn(mv, argKinds[a], tempLocals[a]);
        }
        return new BoundArgTemps(tempLocals, argKinds);
    }

    void emitBoundTypedArgs(
            List<HirExpr> sourceArgs,
            LoweringTargets.ArgumentBinding binding,
            PrimitiveKind[] targetKinds) {
        emitBoundTypedArgs(sourceArgs, binding, targetKinds, null);
    }

    void emitBoundTypedArgs(
            List<HirExpr> sourceArgs,
            LoweringTargets.ArgumentBinding binding,
            PrimitiveKind[] targetKinds,
            String[] targetNominalDescs) {
        JvmCodeWriter mv = ctx().mv;
        if (binding == null || (!binding.reordered() && !binding.hasRest())) {
            for (int p = 0; p < targetKinds.length; p++) {
                boolean supplied =
                        binding != null
                                ? (p < binding.paramToArg().length && binding.paramToArg()[p] >= 0)
                                : (p < sourceArgs.size());
                if (supplied) {
                    emitter.emitAs(sourceArgs.get(p), targetKinds[p]);
                    if (targetNominalDescs != null
                            && p < targetNominalDescs.length
                            && !targetKinds[p].isPrimitive()) {
                        emitter.ensureRefDescriptor(targetNominalDescs[p]);
                    }
                } else {
                    emitDefaultValueOn(mv, targetKinds[p]);
                }
            }
            return;
        }
        BoundArgTemps temps = evaluateBoundArgsToTemps(sourceArgs, binding, targetKinds);
        int[] map = binding.paramToArg();
        int restParam = binding.restParam();
        for (int p = 0; p < targetKinds.length; p++) {
            if (p == restParam) {
                emitPackedRestFromTemps(binding, temps.locals(), temps.kinds(), false, false);
                continue;
            }
            int a = p < map.length ? map[p] : -1;
            if (a >= 0) {
                loadKindOn(mv, targetKinds[p], temps.locals()[a]);
                if (targetNominalDescs != null
                        && p < targetNominalDescs.length
                        && !targetKinds[p].isPrimitive()) {
                    emitter.ensureRefDescriptor(targetNominalDescs[p]);
                }
            } else {
                emitDefaultValueOn(mv, targetKinds[p]);
            }
        }
    }

    private void emitBoundBoxedArgs(
            List<HirExpr> sourceArgs,
            LoweringTargets.ArgumentBinding binding,
            int count,
            boolean wrapPackedRest) {
        JvmCodeWriter mv = ctx().mv;
        if (binding == null || (!binding.reordered() && !binding.hasRest())) {
            for (int p = 0; p < count; p++) {
                boolean supplied =
                        binding != null
                                ? (p < binding.paramToArg().length && binding.paramToArg()[p] >= 0)
                                : (p < sourceArgs.size());
                if (supplied) {
                    emitter.emitBoxed(sourceArgs.get(p));
                } else {
                    mv.getstatic(ARGUMENTS, "MISSING", "Ljava/lang/Object;");
                }
            }
            return;
        }
        BoundArgTemps temps = evaluateBoundArgsToTemps(sourceArgs, binding, null);
        int[] map = binding.paramToArg();
        int restParam = binding.restParam();
        for (int p = 0; p < count; p++) {
            if (p == restParam) {
                emitPackedRestFromTemps(
                        binding, temps.locals(), temps.kinds(), wrapPackedRest, false);
                continue;
            }
            int a = p < map.length ? map[p] : -1;
            if (a >= 0) {
                mv.aload(temps.locals()[a]);
            } else {
                mv.getstatic(ARGUMENTS, "MISSING", "Ljava/lang/Object;");
            }
        }
    }

    void emitBoundArgumentsArray(
            List<HirExpr> sourceArgs, LoweringTargets.ArgumentBinding binding) {
        JvmCodeWriter mv = ctx().mv;
        int effective = effectiveParamCount(binding);
        if (effective == 0) {
            mv.getstatic(ARGUMENTS, "NONE", "[Ljava/lang/Object;");
            return;
        }
        if (!binding.reordered() && !binding.hasRest()) {
            ConstantPool.pushInt(mv, effective);
            mv.anewarray(OBJECT);
            for (int p = 0; p < effective; p++) {
                mv.dup();
                ConstantPool.pushInt(mv, p);
                emitter.emitBoxed(sourceArgs.get(p));
                mv.aastore();
            }
            return;
        }
        BoundArgTemps temps = evaluateBoundArgsToTemps(sourceArgs, binding, null);
        emitBoundArgsArrayFromTemps(binding, temps.locals(), temps.kinds(), false);
    }

    void emitBoundArgsArrayFromTemps(
            LoweringTargets.ArgumentBinding binding,
            int[] argLocals,
            PrimitiveKind[] argKinds,
            boolean applyArgAdapts) {
        JvmCodeWriter mv = ctx().mv;
        if (binding == null) {
            ConstantPool.pushInt(mv, argLocals.length);
            mv.anewarray(OBJECT);
            for (int i = 0; i < argLocals.length; i++) {
                mv.dup();
                ConstantPool.pushInt(mv, i);
                mv.aload(argLocals[i]);
                mv.aastore();
            }
            return;
        }
        int[] map = binding.paramToArg();
        int restParam = binding.restParam();
        int effective = effectiveParamCount(binding);
        if (effective == 0) {
            mv.getstatic(ARGUMENTS, "NONE", "[Ljava/lang/Object;");
            return;
        }
        ConstantPool.pushInt(mv, effective);
        mv.anewarray(OBJECT);
        for (int p = 0; p < effective; p++) {
            mv.dup();
            ConstantPool.pushInt(mv, p);
            if (p == restParam) {
                emitPackedRestFromTemps(binding, argLocals, argKinds, true, applyArgAdapts);
            } else {
                int a = map[p];
                if (a >= 0) {
                    mv.aload(argLocals[a]);
                    if (applyArgAdapts) {
                        overloads.emitSpreadAdaptOnStack(binding.adaptForArg(a));
                    }
                } else {
                    mv.getstatic(ARGUMENTS, "MISSING", "Ljava/lang/Object;");
                }
            }
            mv.aastore();
        }
    }

    void emitPackedRestFromTemps(
            LoweringTargets.ArgumentBinding binding,
            int[] tempLocals,
            PrimitiveKind[] argKinds,
            boolean wrapPackedRest,
            boolean applyArgAdapts) {
        JvmCodeWriter mv = ctx().mv;
        int[] restArgs = binding.restArgs();
        boolean[] isSpread = binding.restArgIsSpread();
        int n = restArgs.length;
        if (binding.isPackRest()) {
            String tupleCls = RUNTIME + "Tuple";
            if (n == 0) {
                mv.getstatic(tupleCls, "EMPTY", "L" + tupleCls + ";");
            } else if (n == 1 && isSpread[0]) {
                mv.aload(tempLocals[restArgs[0]]);
                mv.checkcast(tupleCls);
            } else {
                ConstantPool.pushInt(mv, n);
                mv.anewarray(OBJECT);
                for (int k = 0; k < n; k++) {
                    mv.dup();
                    ConstantPool.pushInt(mv, k);
                    loadKindOn(mv, argKinds[restArgs[k]], tempLocals[restArgs[k]]);
                    boxOn(mv, argKinds[restArgs[k]]);
                    mv.aastore();
                }
                if (!anyTrue(isSpread)) {
                    mv.invokestatic(
                            tupleCls, "ofTrusted", "([Ljava/lang/Object;)L" + tupleCls + ";");
                } else {
                    ConstantPool.pushInt(mv, n);
                    mv.newarray(TypeKind.BOOLEAN);
                    for (int k = 0; k < n; k++) {
                        mv.dup();
                        ConstantPool.pushInt(mv, k);
                        mv.insn(isSpread[k] ? Opcode.ICONST_1 : Opcode.ICONST_0);
                        mv.bastore();
                    }
                    mv.invokestatic(
                            tupleCls, "ofParts", "([Ljava/lang/Object;[Z)L" + tupleCls + ";");
                }
            }
            if (wrapPackedRest) {
                mv.invokestatic(SPREADS, "packedRest", "(Ljava/lang/Iterable;)Ljava/lang/Object;");
            }
            return;
        }
        if (n == 0) {
            mv.getstatic(ARGUMENTS_VIEW, "EMPTY", "L" + ARGUMENTS_VIEW + ";");
        } else if (n == 1 && isSpread[0]) {
            mv.aload(tempLocals[restArgs[0]]);
            if (applyArgAdapts) {
                overloads.emitSpreadAdaptOnStack(binding.adaptForArg(restArgs[0]));
            }
            mv.invokestatic(SPREADS, "asIterable", "(Ljava/lang/Object;)Ljava/lang/Iterable;");
        } else if (!anyTrue(isSpread) && binding.restElementKind().isPrimitive()) {
            PrimitiveKind rk = binding.restElementKind();
            ConstantPool.pushInt(mv, n);
            mv.newarray(primArrayNewArrayType(rk));
            for (int k = 0; k < n; k++) {
                mv.dup();
                ConstantPool.pushInt(mv, k);
                loadKindOn(mv, rk, tempLocals[restArgs[k]]);
                mv.insn(primArrayStoreInsn(rk));
            }
            mv.invokestatic(
                    ARGUMENTS_VIEW,
                    primViewFactory(rk),
                    "(" + primArrayDesc(rk) + ")L" + ARGUMENTS_VIEW + ";");
        } else {
            ConstantPool.pushInt(mv, n);
            mv.anewarray(OBJECT);
            for (int k = 0; k < n; k++) {
                mv.dup();
                ConstantPool.pushInt(mv, k);
                loadKindOn(mv, argKinds[restArgs[k]], tempLocals[restArgs[k]]);
                boxOn(mv, argKinds[restArgs[k]]);
                if (applyArgAdapts) {
                    overloads.emitSpreadAdaptOnStack(binding.adaptForArg(restArgs[k]));
                }
                mv.aastore();
            }
            if (!anyTrue(isSpread)) {
                mv.invokestatic(
                        ARGUMENTS_VIEW, "of", "([Ljava/lang/Object;)L" + ARGUMENTS_VIEW + ";");
            } else {
                ConstantPool.pushInt(mv, n);
                mv.newarray(TypeKind.BOOLEAN);
                for (int k = 0; k < n; k++) {
                    mv.dup();
                    ConstantPool.pushInt(mv, k);
                    mv.insn(isSpread[k] ? Opcode.ICONST_1 : Opcode.ICONST_0);
                    mv.bastore();
                }
                mv.invokestatic(SPREADS, "packRest", "([Ljava/lang/Object;[Z)Ljava/lang/Iterable;");
            }
        }
        if (wrapPackedRest) {
            mv.invokestatic(SPREADS, "packedRest", "(Ljava/lang/Iterable;)Ljava/lang/Object;");
        }
    }

    // ---------------------------------------------------------------- small helpers

    void emitArgumentsArray(List<HirCallArg> parameters) {
        JvmCodeWriter mv = ctx().mv;
        if (parameters.isEmpty()) {
            mv.getstatic(ARGUMENTS, "NONE", "[Ljava/lang/Object;");
            return;
        }
        ConstantPool.pushInt(mv, parameters.size());
        mv.anewarray(OBJECT);
        for (int i = 0; i < parameters.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            emitter.emitBoxed(parameters.get(i).value());
            mv.aastore();
        }
    }

    static List<HirExpr> callArgExprs(List<HirCallArg> args) {
        if (args.isEmpty()) {
            return List.of();
        }
        List<HirExpr> out = new ArrayList<>(args.size());
        for (HirCallArg a : args) {
            out.add(a.value());
        }
        return out;
    }

    static PrimitiveKind[] paramKindsOf(HirFunction fn) {
        List<HirParam> params = fn.params();
        PrimitiveKind[] kinds = new PrimitiveKind[params.size()];
        for (int i = 0; i < params.size(); i++) {
            kinds[i] = params.get(i).kind();
        }
        return kinds;
    }

    private static int effectiveParamCount(LoweringTargets.ArgumentBinding binding) {
        int[] map = binding.paramToArg();
        int restParam = binding.restParam();
        int eff = map.length;
        while (eff > 0 && eff - 1 != restParam && map[eff - 1] < 0) {
            eff--;
        }
        return eff;
    }

    private static boolean anyTrue(boolean[] flags) {
        if (flags == null) {
            return false;
        }
        for (boolean f : flags) {
            if (f) {
                return true;
            }
        }
        return false;
    }

    static TypeKind primArrayNewArrayType(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> TypeKind.BYTE;
            case SHORT -> TypeKind.SHORT;
            case INT -> TypeKind.INT;
            case LONG -> TypeKind.LONG;
            case FLOAT -> TypeKind.FLOAT;
            case DOUBLE -> TypeKind.DOUBLE;
            case BOOL -> TypeKind.BOOLEAN;
            case CHAR -> TypeKind.CHAR;
            default -> throw new IllegalArgumentException(kind.toString());
        };
    }

    static Opcode primArrayStoreInsn(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE, BOOL -> Opcode.BASTORE;
            case SHORT -> Opcode.SASTORE;
            case INT -> Opcode.IASTORE;
            case LONG -> Opcode.LASTORE;
            case FLOAT -> Opcode.FASTORE;
            case DOUBLE -> Opcode.DASTORE;
            case CHAR -> Opcode.CASTORE;
            default -> throw new IllegalArgumentException(kind.toString());
        };
    }

    private static String primArrayDesc(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "[B";
            case SHORT -> "[S";
            case INT -> "[I";
            case LONG -> "[J";
            case FLOAT -> "[F";
            case DOUBLE -> "[D";
            case BOOL -> "[Z";
            case CHAR -> "[C";
            default -> throw new IllegalArgumentException(kind.toString());
        };
    }

    private static String primViewFactory(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "ofBytes";
            case SHORT -> "ofShorts";
            case INT -> "ofInts";
            case LONG -> "ofLongs";
            case FLOAT -> "ofFloats";
            case DOUBLE -> "ofDoubles";
            case BOOL -> "ofBooleans";
            case CHAR -> "ofChars";
            default -> throw new IllegalArgumentException(kind.toString());
        };
    }
}
