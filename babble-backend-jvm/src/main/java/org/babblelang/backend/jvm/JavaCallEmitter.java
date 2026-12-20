package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;

/**
 * Bytecode emission for direct Java constructor and method calls ({@link
 * HirExpr.JavaConstructorCall}, {@link HirExpr.JavaMethodCall}), including varargs array packing
 * and receiver unwrapping.
 */
final class JavaCallEmitter {
    private final HirEmitter emitter;
    private final CallEmitter calls;

    JavaCallEmitter(HirEmitter emitter, CallEmitter calls) {
        this.emitter = emitter;
        this.calls = calls;
    }

    private MethodEmitContext ctx() {
        return emitter.ctx;
    }

    private int[] emitJavaArgsToLocals(
            List<HirExpr> args, Class<?>[] paramTypes, boolean varArgs, int ln) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int[] argLocals = new int[paramTypes.length];
        if (!varArgs) {
            for (int i = 0; i < paramTypes.length; i++) {
                argLocals[i] = emitter.emitJavaArgToLocal(args.get(i), paramTypes[i], ln);
            }
            return argLocals;
        }
        int fixed = paramTypes.length - 1;
        for (int i = 0; i < fixed; i++) {
            argLocals[i] = emitter.emitJavaArgToLocal(args.get(i), paramTypes[i], ln);
        }
        Class<?> comp = paramTypes[fixed].getComponentType();
        int varCount = args.size() - fixed;
        int[] varLocals = new int[varCount];
        for (int j = 0; j < varCount; j++) {
            varLocals[j] = emitter.emitJavaArgToLocal(args.get(fixed + j), comp, ln);
        }
        ConstantPool.pushInt(mv, varCount);
        PrimitiveKind compKind = javaPrimitiveKind(comp);
        if (compKind.isPrimitive()) {
            mv.newarray(CallEmitter.primArrayNewArrayType(compKind));
        } else {
            mv.anewarray(internalName(comp));
        }
        Opcode storeOp =
                compKind.isPrimitive() ? CallEmitter.primArrayStoreInsn(compKind) : Opcode.AASTORE;
        for (int j = 0; j < varCount; j++) {
            mv.dup();
            ConstantPool.pushInt(mv, j);
            emitter.loadJavaLocal(comp, varLocals[j]);
            mv.insn(storeOp);
        }
        int arrLocal = mc.newLocal();
        mv.astore(arrLocal);
        argLocals[fixed] = arrLocal;
        return argLocals;
    }

    void emitJavaConstructorCall(HirExpr.JavaConstructorCall c) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int ln = c.meta().line();
        if (!c.pureStaticCallee()) {
            emitter.emitCheckedJavaReceiver(
                    c.callee(), c.calleeText(), ln, false, OBJECT, "notAScope", null);
            mv.pop();
        }
        Constructor<?> ctor = c.target().constructor();
        Class<?>[] paramTypes = ctor.getParameterTypes();
        int[] argLocals = emitJavaArgsToLocals(c.args(), paramTypes, c.target().varArgs(), ln);
        String internalClass = internalName(ctor.getDeclaringClass());
        mc.line(ln);
        mv.new_(internalClass);
        mv.dup();
        for (int i = 0; i < paramTypes.length; i++) {
            emitter.loadJavaLocal(paramTypes[i], argLocals[i]);
        }
        mv.invokespecial(internalClass, "<init>", constructorDescriptor(ctor));
        mv.invokestatic(JAVA_OBJECT, "of", "(Ljava/lang/Object;)L" + JAVA_OBJECT + ";");
        mc.stackKind = PrimitiveKind.NONE;
        calls.finishCallCheck(c.meta());
    }

    void emitJavaMethodCall(HirExpr.JavaMethodCall c) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int ln = c.meta().line();
        LoweringTargets.JavaCallTarget target = c.target();
        Method method = target.method();
        String owner = internalName(method.getDeclaringClass());
        Class<?>[] paramTypes = method.getParameterTypes();
        boolean itf = method.getDeclaringClass().isInterface();
        if (!target.varArgs()) {
            if (target.isStatic()) {
                if (!c.pureStaticReceiver()) {
                    emitter.emitCheckedJavaReceiver(
                            c.receiver(),
                            c.receiverText(),
                            c.selectorLine(),
                            false,
                            OBJECT,
                            "notAScope",
                            null);
                    mv.pop();
                }
            } else {
                emitter.emitCheckedJavaReceiver(
                        c.receiver(),
                        c.receiverText(),
                        c.selectorLine(),
                        target.unwrapReceiver(),
                        owner,
                        "notAScope",
                        method.getDeclaringClass());
            }
            for (int i = 0; i < paramTypes.length; i++) {
                emitter.emitJavaArgOnStack(c.args().get(i), paramTypes[i], ln);
            }
            mc.line(ln);
            mv.invoke(
                    target.isStatic()
                            ? Opcode.INVOKESTATIC
                            : (itf ? Opcode.INVOKEINTERFACE : Opcode.INVOKEVIRTUAL),
                    owner,
                    method.getName(),
                    methodDescriptor(method),
                    itf);
            emitter.emitJavaValueToBabbleStack(method.getReturnType());
            calls.finishCallCheck(c.meta());
            return;
        }
        int recvLocal = -1;
        if (target.isStatic()) {
            if (!c.pureStaticReceiver()) {
                emitter.emitCheckedJavaReceiver(
                        c.receiver(),
                        c.receiverText(),
                        c.selectorLine(),
                        false,
                        OBJECT,
                        "notAScope",
                        null);
                mv.pop();
            }
        } else {
            emitter.emitCheckedJavaReceiver(
                    c.receiver(),
                    c.receiverText(),
                    c.selectorLine(),
                    target.unwrapReceiver(),
                    owner,
                    "notAScope",
                    method.getDeclaringClass());
            recvLocal = mc.newLocal();
            mv.astore(recvLocal);
        }
        int[] argLocals = emitJavaArgsToLocals(c.args(), paramTypes, true, ln);
        mc.line(ln);
        if (!target.isStatic()) {
            mv.aload(recvLocal);
        }
        for (int i = 0; i < paramTypes.length; i++) {
            emitter.loadJavaLocal(paramTypes[i], argLocals[i]);
        }
        mv.invoke(
                target.isStatic()
                        ? Opcode.INVOKESTATIC
                        : (itf ? Opcode.INVOKEINTERFACE : Opcode.INVOKEVIRTUAL),
                owner,
                method.getName(),
                methodDescriptor(method),
                itf);
        emitter.emitJavaValueToBabbleStack(method.getReturnType());
        calls.finishCallCheck(c.meta());
    }
}
