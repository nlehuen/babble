package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Infers from bytecode whether a Java call may throw a {@code java.lang.Error}, which Babble's
 * {@code catch (e: exception)} does not intercept ({@code BIP028}, {@code BIP054-D2}).
 *
 * <p>The answer is a reachability question over the callee's closed call graph: an Error may escape
 * if any reachable instruction throws a value whose static type is not a {@code
 * java.lang.Exception}, dispatches to an open (interface, abstract or overridable) target outside a
 * sealed hierarchy (whose implementations it walks instead), runs native code without a curated
 * axiom or an unknown {@code invokedynamic}, or if the graph exceeds the analysis budget. A callee
 * a curated axiom declares {@code nothrow} stops the search, and a curated native ({@code
 * System.arraycopy}) is trusted to throw only what its axiom describes.
 *
 * <p>Four things are left out by design: the asynchronous {@code VirtualMachineError}s any call can
 * raise ({@code StackOverflowError}, {@code OutOfMemoryError}, {@code InternalError}), as {@code
 * nothrow} leaves them out ({@code BIP032}), even where the JDK throws one explicitly; the static
 * initializers of JDK classes, which the JVM runs before any Babble code for most of them, and
 * linkage failures such as a {@code NoClassDefFoundError} for a class missing at run time, which
 * are as environmental (a classpath class's static initializer is walked like any other callee);
 * rethrowing a caught exception, which raises nothing the protected code could not already raise;
 * and code guarded by {@code $assertionsDisabled}, since the JDK runs with system assertions off.
 * Like {@link BytecodeEffectAnalyzer}, it analyzes a concrete class's overridable method as
 * written, trusting that the receiver is not a subclass that overrides it ({@code BIP054-P3} drops
 * that trust).
 *
 * <p>This is a pass of its own rather than a bit of {@link BytecodeEffectAnalyzer.Result}: that
 * analysis stops at callees with curated effects, whose axioms say nothing about {@code Error}s.
 */
final class JavaErrorAnalyzer {
    private static final int MAX_METHODS = 256;

    private static final Map<BuiltinAxioms, Map<Executable, Boolean>> CACHES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private record MethodKey(String owner, String name, String desc) {}

    private final BuiltinAxioms axioms;
    private final ClassLoader loader;

    private JavaErrorAnalyzer(BuiltinAxioms axioms, ClassLoader loader) {
        this.axioms = axioms;
        this.loader = loader;
    }

    /**
     * Whether calling {@code exec} may throw a {@code java.lang.Error} other than an asynchronous
     * {@code VirtualMachineError}. Open and abstract targets, and natives without a curated axiom,
     * may.
     */
    static boolean throwsJavaError(Executable exec, BuiltinAxioms axioms, ClassLoader loader) {
        if (exec == null || isOpenRoot(exec)) {
            return true;
        }
        BuiltinAxioms key = axioms != null ? axioms : BuiltinAxioms.standard();
        Map<Executable, Boolean> cache;
        synchronized (CACHES) {
            cache = CACHES.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
        }
        Boolean cached = cache.get(exec);
        if (cached != null) {
            return cached;
        }
        ClassLoader effectiveLoader =
                loader != null ? loader : exec.getDeclaringClass().getClassLoader();
        boolean result = new JavaErrorAnalyzer(key, effectiveLoader).reachesError(rootKey(exec));
        cache.put(exec, result);
        return result;
    }

    /**
     * Whether {@code exec} is a dispatch target that another implementation may override. A
     * concrete class's own overridable method is analyzed as written, as {@link
     * BytecodeEffectAnalyzer} does.
     */
    private static boolean isOpenRoot(Executable exec) {
        int mods = exec.getModifiers();
        if (Modifier.isAbstract(mods)) {
            return true;
        }
        if (exec instanceof Constructor<?>
                || Modifier.isStatic(mods)
                || Modifier.isPrivate(mods)
                || Modifier.isFinal(mods)) {
            return false;
        }
        Class<?> owner = exec.getDeclaringClass();
        return owner.isInterface() || Modifier.isAbstract(owner.getModifiers());
    }

    private static MethodKey rootKey(Executable exec) {
        String owner = Type.getInternalName(exec.getDeclaringClass());
        if (exec instanceof Constructor<?> c) {
            return new MethodKey(owner, "<init>", Type.getConstructorDescriptor(c));
        }
        Method m = (Method) exec;
        return new MethodKey(owner, m.getName(), Type.getMethodDescriptor(m));
    }

    private boolean reachesError(MethodKey root) {
        Deque<MethodKey> work = new ArrayDeque<>();
        Set<MethodKey> seen = new HashSet<>();
        work.add(root);
        seen.add(root);
        while (!work.isEmpty()) {
            MethodKey key = work.poll();
            if (!key.equals(root) && curatedNothrow(key)) {
                continue;
            }
            if (!enqueueInitializers(key.owner(), work, seen)) {
                return true;
            }
            MethodNode mn = findMethodNode(key);
            if (mn != null && (mn.access & Opcodes.ACC_NATIVE) != 0) {
                if (curatedAxiom(key) != null) {
                    // A curated native (System.arraycopy) throws what its axiom describes.
                    continue;
                }
                return true;
            }
            if (mn == null || (mn.access & Opcodes.ACC_ABSTRACT) != 0 || mn.instructions == null) {
                return true;
            }
            AbstractInsnNode[] insns = mn.instructions.toArray();
            boolean[] assertionOnly = assertionOnly(insns);
            Set<Integer> rethrowLocals = handlerRethrowLocals(mn);
            Type[] argTypes = Type.getArgumentTypes(key.desc());
            boolean isStatic = (mn.access & Opcodes.ACC_STATIC) != 0;
            for (int i = 0; i < insns.length; i++) {
                AbstractInsnNode insn = insns[i];
                if (assertionOnly[i]) {
                    continue;
                }
                if (insn.getOpcode() == Opcodes.ATHROW) {
                    if (mayThrowError(insns, i, mn, argTypes, isStatic, rethrowLocals)) {
                        return true;
                    }
                } else if (insn instanceof MethodInsnNode mi) {
                    if (("<init>".equals(mi.name) && "java/lang/Object".equals(mi.owner))
                            || mi.owner.startsWith("[")) {
                        // Object's constructor and an array's clone() run no other code.
                        continue;
                    }
                    MethodKey callee = new MethodKey(mi.owner, mi.name, mi.desc);
                    if (isScalarStringFormat(insns, i, mi, callee)) {
                        continue;
                    }
                    if (isClosedCall(mi)) {
                        if (seen.add(callee)) {
                            if (seen.size() > MAX_METHODS) {
                                return true;
                            }
                            work.add(callee);
                        }
                    } else if (!curatedNothrow(callee)) {
                        List<MethodKey> impls = sealedImplementations(mi);
                        if (impls == null) {
                            return true;
                        }
                        for (MethodKey impl : impls) {
                            if (seen.add(impl)) {
                                if (seen.size() > MAX_METHODS) {
                                    return true;
                                }
                                work.add(impl);
                            }
                        }
                    }
                } else if (insn instanceof InvokeDynamicInsnNode indy && indyMayThrowError(indy)) {
                    return true;
                }
                String initialized =
                        insn instanceof FieldInsnNode fi
                                        && (fi.getOpcode() == Opcodes.GETSTATIC
                                                || fi.getOpcode() == Opcodes.PUTSTATIC)
                                ? fi.owner
                                : insn instanceof TypeInsnNode ti && ti.getOpcode() == Opcodes.NEW
                                        ? ti.desc
                                        : null;
                if (initialized != null && !enqueueInitializers(initialized, work, seen)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Queues the static initializers that touching {@code owner} may run: its own and its
     * superclasses', up to the first class the JDK defines. A JDK class's initializer is assumed to
     * succeed, as the JVM runs most of them before any Babble code; a classpath class's may throw
     * an {@code ExceptionInInitializerError}. Returns {@code false} once over budget.
     */
    private boolean enqueueInitializers(String owner, Deque<MethodKey> work, Set<MethodKey> seen) {
        for (Class<?> c = BytecodeEffectAnalyzer.loadClass(owner, loader);
                c != null && !isJdkClass(c);
                c = c.getSuperclass()) {
            MethodKey clinit = new MethodKey(Type.getInternalName(c), "<clinit>", "()V");
            if (seen.contains(clinit) || !hasStaticInitializer(clinit.owner())) {
                continue;
            }
            seen.add(clinit);
            if (seen.size() > MAX_METHODS) {
                return false;
            }
            work.add(clinit);
        }
        return true;
    }

    private static boolean isJdkClass(Class<?> c) {
        ClassLoader l = c.getClassLoader();
        return l == null || l == ClassLoader.getPlatformClassLoader();
    }

    private boolean hasStaticInitializer(String owner) {
        ClassNode cn = BytecodeEffectAnalyzer.loadClassNode(owner, loader);
        if (cn == null) {
            return false;
        }
        for (MethodNode mn : cn.methods) {
            if ("<clinit>".equals(mn.name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code LambdaMetafactory} only captures its operands; string concatenation calls {@code
     * toString()} on its object operands, which may throw.
     */
    private static boolean indyMayThrowError(InvokeDynamicInsnNode indy) {
        String bsmOwner = indy.bsm != null ? indy.bsm.getOwner() : "";
        if ("java/lang/invoke/LambdaMetafactory".equals(bsmOwner)) {
            return false;
        }
        if ("java/lang/invoke/StringConcatFactory".equals(bsmOwner)) {
            for (Type t : Type.getArgumentTypes(indy.desc)) {
                if (t.getSort() == Type.OBJECT && !"java/lang/String".equals(t.getInternalName())) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    /**
     * Recognizes {@code String.format(fmt, new Object[]{scalar...})} (as emitted by JDK 25+ {@code
     * Integer.parseInt} / {@code Long.parseLong} on invalid-radix messages): when {@code
     * String.format} is curated and every element stored into the freshly allocated varargs array
     * is a {@code String} literal or a primitive wrapper {@code valueOf}, {@code Formatter} cannot
     * invoke arbitrary user {@code toString()} / {@code Formattable} code and throws at most {@code
     * IllegalFormatException}.
     */
    private boolean isScalarStringFormat(
            AbstractInsnNode[] insns, int callIdx, MethodInsnNode mi, MethodKey callee) {
        if (mi.getOpcode() != Opcodes.INVOKESTATIC
                || !"java/lang/String".equals(mi.owner)
                || !"format".equals(mi.name)
                || !"(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;".equals(mi.desc)
                || curatedAxiom(callee) == null) {
            return false;
        }
        int j = callIdx - 1;
        while (j >= 0) {
            AbstractInsnNode prev = insns[j];
            if (prev.getOpcode() < 0) {
                j--;
                continue;
            }
            if (prev.getOpcode() == Opcodes.AASTORE) {
                AbstractInsnNode val = prevReal(insns, j - 1);
                if (!isSafeFormatArgProducer(val)) {
                    return false;
                }
                int dupIdx = findPriorOpcode(insns, j - 1, Opcodes.DUP, 6);
                if (dupIdx < 0) {
                    return false;
                }
                j = dupIdx - 1;
                continue;
            }
            return prev instanceof TypeInsnNode ti
                    && ti.getOpcode() == Opcodes.ANEWARRAY
                    && "java/lang/Object".equals(ti.desc);
        }
        return false;
    }

    private static AbstractInsnNode prevReal(AbstractInsnNode[] insns, int from) {
        for (int i = from; i >= 0; i--) {
            if (insns[i].getOpcode() >= 0) {
                return insns[i];
            }
        }
        return null;
    }

    private static int findPriorOpcode(AbstractInsnNode[] insns, int from, int opcode, int budget) {
        int real = 0;
        for (int i = from; i >= 0 && real < budget; i--) {
            int op = insns[i].getOpcode();
            if (op < 0) {
                continue;
            }
            if (op == opcode) {
                return i;
            }
            real++;
        }
        return -1;
    }

    private static boolean isSafeFormatArgProducer(AbstractInsnNode insn) {
        if (insn instanceof org.objectweb.asm.tree.LdcInsnNode ldc && ldc.cst instanceof String) {
            return true;
        }
        if (insn instanceof MethodInsnNode mi
                && mi.getOpcode() == Opcodes.INVOKESTATIC
                && "valueOf".equals(mi.name)
                && mi.desc.length() >= 3
                && mi.desc.charAt(1) != 'L'
                && mi.desc.charAt(1) != '[') {
            return switch (mi.owner) {
                case "java/lang/Boolean",
                        "java/lang/Byte",
                        "java/lang/Short",
                        "java/lang/Character",
                        "java/lang/Integer",
                        "java/lang/Long",
                        "java/lang/Float",
                        "java/lang/Double" ->
                        true;
                default -> false;
            };
        }
        return false;
    }

    private boolean curatedNothrow(MethodKey key) {
        AxiomData.MemberAxiom ax = curatedAxiom(key);
        return ax != null && ax.effects().isNothrow();
    }

    /** The curated axiom stating {@code key}'s effects, if any ({@code ...} axioms do not). */
    private AxiomData.MemberAxiom curatedAxiom(MethodKey key) {
        if (axioms.isEmpty()) {
            return null;
        }
        Class<?> cls = BytecodeEffectAnalyzer.loadClass(key.owner(), loader);
        if (cls == null) {
            return null;
        }
        AxiomData.MemberAxiom ax;
        if ("<init>".equals(key.name())) {
            ax =
                    axioms.constructorAxiom(
                            cls, BytecodeEffectAnalyzer.findReflectedConstructor(cls, key.desc()));
        } else {
            ax =
                    axioms.methodAxiom(
                            cls,
                            key.name(),
                            BytecodeEffectAnalyzer.findReflectedMethod(
                                    cls, key.name(), key.desc()));
        }
        return ax != null && !ax.inferredEffects() ? ax : null;
    }

    private boolean isClosedCall(MethodInsnNode mi) {
        int op = mi.getOpcode();
        if (op == Opcodes.INVOKESTATIC || op == Opcodes.INVOKESPECIAL) {
            return true;
        }
        if (op != Opcodes.INVOKEVIRTUAL) {
            return false;
        }
        Class<?> cls = BytecodeEffectAnalyzer.loadClass(mi.owner, loader);
        if (cls == null) {
            return false;
        }
        if (Modifier.isFinal(cls.getModifiers())) {
            return true;
        }
        Method m = BytecodeEffectAnalyzer.findReflectedMethod(cls, mi.name, mi.desc);
        return m != null
                && (Modifier.isFinal(m.getModifiers()) || Modifier.isPrivate(m.getModifiers()));
    }

    /**
     * The implementations an open call on a sealed type can reach: the method as each concrete
     * class of the closed hierarchy resolves it ({@code AbstractStringBuilder} permits only {@code
     * StringBuilder} and {@code StringBuffer}). {@code null} when a {@code non-sealed} or
     * unloadable class leaves the hierarchy open.
     */
    private List<MethodKey> sealedImplementations(MethodInsnNode mi) {
        Class<?> owner = BytecodeEffectAnalyzer.loadClass(mi.owner, loader);
        if (owner == null || !owner.isSealed()) {
            return null;
        }
        List<MethodKey> out = new ArrayList<>();
        Deque<Class<?>> work = new ArrayDeque<>();
        Set<Class<?>> seen = new HashSet<>();
        work.add(owner);
        while (!work.isEmpty()) {
            Class<?> c = work.poll();
            if (!seen.add(c)) {
                continue;
            }
            if (!c.isInterface() && !Modifier.isAbstract(c.getModifiers())) {
                out.add(new MethodKey(Type.getInternalName(c), mi.name, mi.desc));
            }
            if (c.isSealed()) {
                Class<?>[] permitted = c.getPermittedSubclasses();
                if (permitted == null) {
                    return null;
                }
                work.addAll(Arrays.asList(permitted));
            } else if (!Modifier.isFinal(c.getModifiers())) {
                return null;
            }
        }
        return out;
    }

    private MethodNode findMethodNode(MethodKey key) {
        String owner = key.owner();
        while (owner != null) {
            ClassNode cn = BytecodeEffectAnalyzer.loadClassNode(owner, loader);
            if (cn == null) {
                return null;
            }
            for (MethodNode mn : cn.methods) {
                if (mn.name.equals(key.name()) && mn.desc.equals(key.desc())) {
                    return mn;
                }
            }
            owner = key.name().startsWith("<") ? null : cn.superName;
        }
        return null;
    }

    /**
     * Marks the instructions that run only when assertions are enabled: those between {@code
     * GETSTATIC $assertionsDisabled; IFNE L} and {@code L}.
     */
    private static boolean[] assertionOnly(AbstractInsnNode[] insns) {
        boolean[] out = new boolean[insns.length];
        for (int i = 0; i < insns.length; i++) {
            if (insns[i] instanceof FieldInsnNode fi
                    && fi.getOpcode() == Opcodes.GETSTATIC
                    && "$assertionsDisabled".equals(fi.name)
                    && nextReal(insns[i].getNext()) instanceof JumpInsnNode jump
                    && jump.getOpcode() == Opcodes.IFNE) {
                int k = indexOf(insns, jump) + 1;
                while (k < insns.length && insns[k] != jump.label) {
                    out[k++] = true;
                }
            }
        }
        return out;
    }

    private static int indexOf(AbstractInsnNode[] insns, AbstractInsnNode insn) {
        for (int i = 0; i < insns.length; i++) {
            if (insns[i] == insn) {
                return i;
            }
        }
        return insns.length;
    }

    /**
     * The local slots that only ever hold a caught exception: every store to them is the first
     * instruction of an exception handler ({@code finally}, {@code synchronized},
     * try-with-resources).
     */
    private static Set<Integer> handlerRethrowLocals(MethodNode mn) {
        if (mn.tryCatchBlocks == null || mn.tryCatchBlocks.isEmpty()) {
            return Set.of();
        }
        Set<AbstractInsnNode> handlerStores = new HashSet<>();
        Set<Integer> candidates = new HashSet<>();
        for (TryCatchBlockNode tcb : mn.tryCatchBlocks) {
            AbstractInsnNode first = nextReal(tcb.handler);
            if (first instanceof VarInsnNode v && v.getOpcode() == Opcodes.ASTORE) {
                handlerStores.add(first);
                candidates.add(v.var);
            }
        }
        for (AbstractInsnNode insn = mn.instructions.getFirst();
                insn != null;
                insn = insn.getNext()) {
            if (insn instanceof VarInsnNode v
                    && v.getOpcode() == Opcodes.ASTORE
                    && !handlerStores.contains(insn)) {
                candidates.remove(v.var);
            }
        }
        return candidates;
    }

    private static AbstractInsnNode nextReal(AbstractInsnNode insn) {
        AbstractInsnNode cur = insn;
        while (cur != null && cur.getOpcode() < 0) {
            cur = cur.getNext();
        }
        return cur;
    }

    /**
     * Whether the {@code ATHROW} at {@code insns[i]} may throw an {@code Error}: the static type of
     * its operand, read off the straight-line instruction that produced it, is neither an {@code
     * Exception} nor a {@code VirtualMachineError} (such as the {@code OutOfMemoryError} the JDK
     * throws for an oversized array), or cannot be read.
     */
    private boolean mayThrowError(
            AbstractInsnNode[] insns,
            int i,
            MethodNode mn,
            Type[] argTypes,
            boolean isStatic,
            Set<Integer> rethrowLocals) {
        AbstractInsnNode prev = null;
        for (int k = i - 1; k >= 0 && !(insns[k] instanceof LabelNode); k--) {
            if (insns[k].getOpcode() >= 0) {
                prev = insns[k];
                break;
            }
        }
        String thrown = null;
        if (prev instanceof MethodInsnNode mi) {
            thrown =
                    "<init>".equals(mi.name)
                            ? mi.owner
                            : Type.getReturnType(mi.desc).getInternalName();
        } else if (prev instanceof FieldInsnNode fi
                && (fi.getOpcode() == Opcodes.GETFIELD || fi.getOpcode() == Opcodes.GETSTATIC)) {
            thrown = Type.getType(fi.desc).getInternalName();
        } else if (prev instanceof TypeInsnNode ti && ti.getOpcode() == Opcodes.CHECKCAST) {
            thrown = ti.desc;
        } else if (prev instanceof VarInsnNode v && v.getOpcode() == Opcodes.ALOAD) {
            if (rethrowLocals.contains(v.var)) {
                return false;
            }
            thrown = parameterTypeAt(v.var, mn, argTypes, isStatic);
        }
        if (thrown == null) {
            return true;
        }
        Class<?> cls = BytecodeEffectAnalyzer.loadClass(thrown, loader);
        return cls == null
                || !(Exception.class.isAssignableFrom(cls)
                        || VirtualMachineError.class.isAssignableFrom(cls));
    }

    /** The internal name of the never-reassigned reference parameter held in {@code slot}. */
    private static String parameterTypeAt(
            int slot, MethodNode mn, Type[] argTypes, boolean isStatic) {
        int at = isStatic ? 0 : 1;
        for (Type t : argTypes) {
            if (at == slot) {
                if (t.getSort() != Type.OBJECT) {
                    return null;
                }
                for (AbstractInsnNode insn = mn.instructions.getFirst();
                        insn != null;
                        insn = insn.getNext()) {
                    if (insn instanceof VarInsnNode v
                            && v.getOpcode() == Opcodes.ASTORE
                            && v.var == slot) {
                        return null;
                    }
                }
                return t.getInternalName();
            }
            at += t.getSize();
        }
        return null;
    }
}
