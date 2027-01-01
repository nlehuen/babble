package org.babblelang.analysis.interop;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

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
 * written. A caller whose receiver may be of a subclass must not rely on the answer unless an axiom
 * speaks for every implementation ({@code BIP054-I3}).
 *
 * <p>This is a pass of its own rather than a bit of {@link BytecodeEffectAnalyzer.Result}: that
 * analysis stops at callees with curated effects, whose axioms say nothing about {@code Error}s.
 */
public final class JavaErrorAnalyzer {
    private static final int MAX_METHODS = 256;

    private static final Map<AxiomRegistry, Map<Executable, Boolean>> CACHES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private record MethodKey(String owner, String name, String desc) {}

    private final AxiomRegistry axioms;
    private final ClassLoader loader;

    private JavaErrorAnalyzer(AxiomRegistry axioms, ClassLoader loader) {
        this.axioms = axioms;
        this.loader = loader;
    }

    /**
     * Whether calling {@code exec} may throw a {@code java.lang.Error} other than an asynchronous
     * {@code VirtualMachineError}. Open and abstract targets, and natives without a curated axiom,
     * may.
     */
    public static boolean throwsJavaError(
            Executable exec, AxiomRegistry axioms, ClassLoader loader) {
        if (exec == null || isOpenRoot(exec)) {
            return true;
        }
        AxiomRegistry key = axioms != null ? axioms : AxiomRegistry.standard();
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
        String owner = JvmDescriptors.internalName(exec.getDeclaringClass());
        if (exec instanceof Constructor<?> c) {
            return new MethodKey(owner, "<init>", JvmDescriptors.constructorDescriptor(c));
        }
        Method m = (Method) exec;
        return new MethodKey(owner, m.getName(), JvmDescriptors.methodDescriptor(m));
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
            MethodModel mm = findMethodModel(key);
            int flags = mm != null ? mm.flags().flagsMask() : 0;
            if (mm != null && (flags & ClassFile.ACC_NATIVE) != 0) {
                if (curatedAxiom(key) != null) {
                    // A curated native (System.arraycopy) throws what its axiom describes.
                    continue;
                }
                return true;
            }
            CodeModel code = mm != null ? mm.code().orElse(null) : null;
            if (mm == null || (flags & ClassFile.ACC_ABSTRACT) != 0 || code == null) {
                return true;
            }
            CodeElement[] elems = code.elementList().toArray(CodeElement[]::new);
            Map<Label, Integer> labelIndex = buildLabelIndex(elems);
            boolean[] assertionOnly = assertionOnly(elems, labelIndex);
            Set<Integer> rethrowLocals = handlerRethrowLocals(code, elems, labelIndex);
            List<ClassDesc> argTypes = JvmDescriptors.parameterTypes(key.desc());
            boolean isStatic = (flags & ClassFile.ACC_STATIC) != 0;
            for (int i = 0; i < elems.length; i++) {
                CodeElement elem = elems[i];
                if (assertionOnly[i] || !(elem instanceof Instruction insn)) {
                    continue;
                }
                if (insn instanceof ThrowInstruction) {
                    if (mayThrowError(elems, i, argTypes, isStatic, rethrowLocals)) {
                        return true;
                    }
                } else if (insn instanceof InvokeInstruction ii) {
                    String owner = ii.owner().asInternalName();
                    String name = ii.name().stringValue();
                    String desc = ii.type().stringValue();
                    if (("<init>".equals(name) && "java/lang/Object".equals(owner))
                            || owner.startsWith("[")) {
                        // Object's constructor and an array's clone() run no other code.
                        continue;
                    }
                    MethodKey callee = new MethodKey(owner, name, desc);
                    if (isScalarStringFormat(elems, i, ii, callee)) {
                        continue;
                    }
                    if (isClosedCall(ii)) {
                        if (seen.add(callee)) {
                            if (seen.size() > MAX_METHODS) {
                                return true;
                            }
                            work.add(callee);
                        }
                    } else if (!curatedNothrow(callee)) {
                        List<MethodKey> impls = sealedImplementations(owner, name, desc);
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
                } else if (insn instanceof InvokeDynamicInstruction indy
                        && indyMayThrowError(indy)) {
                    return true;
                }
                String initialized =
                        insn instanceof FieldInstruction fi
                                        && (fi.opcode() == Opcode.GETSTATIC
                                                || fi.opcode() == Opcode.PUTSTATIC)
                                ? fi.owner().asInternalName()
                                : insn instanceof NewObjectInstruction noi
                                        ? noi.className().asInternalName()
                                        : null;
                if (initialized != null && !enqueueInitializers(initialized, work, seen)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<Label, Integer> buildLabelIndex(CodeElement[] elems) {
        Map<Label, Integer> map = new HashMap<>();
        for (int i = 0; i < elems.length; i++) {
            if (elems[i] instanceof LabelTarget lt) {
                map.put(lt.label(), i);
            }
        }
        return map;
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
            MethodKey clinit = new MethodKey(JvmDescriptors.internalName(c), "<clinit>", "()V");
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
        ClassModel cm = BytecodeEffectAnalyzer.loadClassModel(owner, loader);
        if (cm == null) {
            return false;
        }
        for (MethodModel mm : cm.methods()) {
            if ("<clinit>".equals(mm.methodName().stringValue())) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code LambdaMetafactory} only captures its operands; string concatenation calls {@code
     * toString()} on its object operands, which may throw.
     */
    private static boolean indyMayThrowError(InvokeDynamicInstruction indy) {
        String bsmOwner = JvmDescriptors.internalNameOf(indy.bootstrapMethod().owner());
        if ("java/lang/invoke/LambdaMetafactory".equals(bsmOwner)) {
            return false;
        }
        if ("java/lang/invoke/StringConcatFactory".equals(bsmOwner)) {
            for (ClassDesc t : indy.typeSymbol().parameterList()) {
                if (!t.isPrimitive() && !t.isArray()) {
                    String internal = JvmDescriptors.internalNameOf(t);
                    if (!"java/lang/String".equals(internal)) {
                        return true;
                    }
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
            CodeElement[] elems, int callIdx, InvokeInstruction ii, MethodKey callee) {
        if (ii.opcode() != Opcode.INVOKESTATIC
                || !"java/lang/String".equals(callee.owner())
                || !"format".equals(callee.name())
                || !"(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;"
                        .equals(callee.desc())
                || curatedAxiom(callee) == null) {
            return false;
        }
        int j = callIdx - 1;
        while (j >= 0) {
            CodeElement prev = elems[j];
            if (!(prev instanceof Instruction insn)) {
                j--;
                continue;
            }
            if (insn instanceof ArrayStoreInstruction asi && asi.opcode() == Opcode.AASTORE) {
                Instruction val = prevReal(elems, j - 1);
                if (!isSafeFormatArgProducer(val)) {
                    return false;
                }
                int dupIdx = findPriorDup(elems, j - 1, 6);
                if (dupIdx < 0) {
                    return false;
                }
                j = dupIdx - 1;
                continue;
            }
            return insn instanceof NewReferenceArrayInstruction nrai
                    && "java/lang/Object".equals(nrai.componentType().asInternalName());
        }
        return false;
    }

    private static Instruction prevReal(CodeElement[] elems, int from) {
        for (int i = from; i >= 0; i--) {
            if (elems[i] instanceof Instruction insn) {
                return insn;
            }
        }
        return null;
    }

    private static int findPriorDup(CodeElement[] elems, int from, int budget) {
        int real = 0;
        for (int i = from; i >= 0 && real < budget; i--) {
            if (!(elems[i] instanceof Instruction insn)) {
                continue;
            }
            if (insn instanceof StackInstruction si && si.opcode() == Opcode.DUP) {
                return i;
            }
            real++;
        }
        return -1;
    }

    private static boolean isSafeFormatArgProducer(Instruction insn) {
        if (insn instanceof ConstantInstruction ci && ci.constantValue() instanceof String) {
            return true;
        }
        if (insn instanceof InvokeInstruction ii
                && ii.opcode() == Opcode.INVOKESTATIC
                && "valueOf".equals(ii.name().stringValue())) {
            String desc = ii.type().stringValue();
            if (desc.length() >= 3 && desc.charAt(1) != 'L' && desc.charAt(1) != '[') {
                return switch (ii.owner().asInternalName()) {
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

    private boolean isClosedCall(InvokeInstruction ii) {
        Opcode op = ii.opcode();
        if (op == Opcode.INVOKESTATIC || op == Opcode.INVOKESPECIAL) {
            return true;
        }
        if (op != Opcode.INVOKEVIRTUAL) {
            return false;
        }
        Class<?> cls = BytecodeEffectAnalyzer.loadClass(ii.owner().asInternalName(), loader);
        if (cls == null) {
            return false;
        }
        if (Modifier.isFinal(cls.getModifiers())) {
            return true;
        }
        Method m =
                BytecodeEffectAnalyzer.findReflectedMethod(
                        cls, ii.name().stringValue(), ii.type().stringValue());
        return m != null
                && (Modifier.isFinal(m.getModifiers()) || Modifier.isPrivate(m.getModifiers()));
    }

    /**
     * The implementations an open call on a sealed type can reach: the method as each concrete
     * class of the closed hierarchy resolves it ({@code AbstractStringBuilder} permits only {@code
     * StringBuilder} and {@code StringBuffer}). {@code null} when a {@code non-sealed} or
     * unloadable class leaves the hierarchy open.
     */
    private List<MethodKey> sealedImplementations(String ownerInternal, String name, String desc) {
        Class<?> owner = BytecodeEffectAnalyzer.loadClass(ownerInternal, loader);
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
                out.add(new MethodKey(JvmDescriptors.internalName(c), name, desc));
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

    private MethodModel findMethodModel(MethodKey key) {
        String owner = key.owner();
        while (owner != null) {
            ClassModel cm = BytecodeEffectAnalyzer.loadClassModel(owner, loader);
            if (cm == null) {
                return null;
            }
            for (MethodModel mm : cm.methods()) {
                if (mm.methodName().stringValue().equals(key.name())
                        && mm.methodType().stringValue().equals(key.desc())) {
                    return mm;
                }
            }
            owner =
                    key.name().startsWith("<")
                            ? null
                            : cm.superclass().map(c -> c.asInternalName()).orElse(null);
        }
        return null;
    }

    /**
     * Marks the instructions that run only when assertions are enabled: those between {@code
     * GETSTATIC $assertionsDisabled; IFNE L} and {@code L}.
     */
    private static boolean[] assertionOnly(CodeElement[] elems, Map<Label, Integer> labelIndex) {
        boolean[] out = new boolean[elems.length];
        for (int i = 0; i < elems.length; i++) {
            if (elems[i] instanceof FieldInstruction fi
                    && fi.opcode() == Opcode.GETSTATIC
                    && "$assertionsDisabled".equals(fi.name().stringValue())) {
                int nextIdx = nextRealIndex(elems, i + 1);
                if (nextIdx >= 0
                        && elems[nextIdx] instanceof BranchInstruction jump
                        && jump.opcode() == Opcode.IFNE) {
                    Integer targetIdx = labelIndex.get(jump.target());
                    int end = targetIdx != null ? targetIdx : elems.length;
                    for (int k = nextIdx + 1; k < end; k++) {
                        out[k] = true;
                    }
                }
            }
        }
        return out;
    }

    /**
     * The local slots that only ever hold a caught exception: every store to them is the first
     * instruction of an exception handler ({@code finally}, {@code synchronized},
     * try-with-resources).
     */
    private static Set<Integer> handlerRethrowLocals(
            CodeModel code, CodeElement[] elems, Map<Label, Integer> labelIndex) {
        List<ExceptionCatch> catches = code.exceptionHandlers();
        if (catches.isEmpty()) {
            return Set.of();
        }
        Set<Integer> handlerStoreIndices = new HashSet<>();
        Set<Integer> candidates = new HashSet<>();
        for (ExceptionCatch ec : catches) {
            Integer handlerIdx = labelIndex.get(ec.handler());
            if (handlerIdx == null) {
                continue;
            }
            int firstIdx = nextRealIndex(elems, handlerIdx);
            if (firstIdx >= 0
                    && elems[firstIdx] instanceof StoreInstruction si
                    && si.typeKind() == TypeKind.REFERENCE) {
                handlerStoreIndices.add(firstIdx);
                candidates.add(si.slot());
            }
        }
        for (int i = 0; i < elems.length; i++) {
            if (elems[i] instanceof StoreInstruction si
                    && si.typeKind() == TypeKind.REFERENCE
                    && !handlerStoreIndices.contains(i)) {
                candidates.remove(si.slot());
            }
        }
        return candidates;
    }

    private static int nextRealIndex(CodeElement[] elems, int from) {
        for (int i = from; i < elems.length; i++) {
            if (elems[i] instanceof Instruction) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Whether the {@code ATHROW} at {@code elems[i]} may throw an {@code Error}: the static type of
     * its operand, read off the straight-line instruction that produced it, is neither an {@code
     * Exception} nor a {@code VirtualMachineError} (such as the {@code OutOfMemoryError} the JDK
     * throws for an oversized array), or cannot be read.
     */
    private boolean mayThrowError(
            CodeElement[] elems,
            int i,
            List<ClassDesc> argTypes,
            boolean isStatic,
            Set<Integer> rethrowLocals) {
        Instruction prev = null;
        for (int k = i - 1; k >= 0 && !(elems[k] instanceof LabelTarget); k--) {
            if (elems[k] instanceof Instruction insn) {
                prev = insn;
                break;
            }
        }
        String thrown = null;
        if (prev instanceof InvokeInstruction ii) {
            thrown =
                    "<init>".equals(ii.name().stringValue())
                            ? ii.owner().asInternalName()
                            : JvmDescriptors.internalNameOf(ii.typeSymbol().returnType());
        } else if (prev instanceof FieldInstruction fi
                && (fi.opcode() == Opcode.GETFIELD || fi.opcode() == Opcode.GETSTATIC)) {
            thrown = JvmDescriptors.internalNameOf(fi.typeSymbol());
        } else if (prev instanceof TypeCheckInstruction tci && tci.opcode() == Opcode.CHECKCAST) {
            thrown = tci.type().asInternalName();
        } else if (prev instanceof LoadInstruction li && li.typeKind() == TypeKind.REFERENCE) {
            if (rethrowLocals.contains(li.slot())) {
                return false;
            }
            thrown = parameterTypeAt(li.slot(), elems, argTypes, isStatic);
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
            int slot, CodeElement[] elems, List<ClassDesc> argTypes, boolean isStatic) {
        int at = isStatic ? 0 : 1;
        for (ClassDesc t : argTypes) {
            if (at == slot) {
                if (t.isPrimitive() || t.isArray()) {
                    return null;
                }
                for (CodeElement elem : elems) {
                    if (elem instanceof StoreInstruction si
                            && si.typeKind() == TypeKind.REFERENCE
                            && si.slot() == slot) {
                        return null;
                    }
                }
                return JvmDescriptors.internalNameOf(t);
            }
            at += JvmDescriptors.slotSize(t);
        }
        return null;
    }
}
