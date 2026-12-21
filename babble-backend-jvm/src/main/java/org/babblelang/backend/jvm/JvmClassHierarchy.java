package org.babblelang.backend.jvm;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Class-hierarchy resolver and assignability oracle shared across every {@link JvmClassBuilder}
 * emitted for a single Babble module ({@code BIP018}).
 *
 * <p>Implements JDK 25 {@link ClassHierarchyResolver} over both already-loaded JVM classes ({@code
 * runtimeLoader}) and not-yet-loaded classes/interfaces currently being generated in the same
 * module ({@code generatedClassParents}, {@code generatedInterfaceParents}), and provides
 * interface-aware {@link #isJvmAssignable(String, String)} for redundant {@code CHECKCAST} elision.
 */
final class JvmClassHierarchy implements ClassHierarchyResolver {
    private static final String OBJECT = "java/lang/Object";
    private static final int MAX_SHARED_DESCS = 4096;
    private static final ConcurrentHashMap<String, ClassDesc> SHARED_CLASS_DESCS =
            new ConcurrentHashMap<>(256);
    private static final ConcurrentHashMap<String, ClassDesc> SHARED_FIELD_DESCS =
            new ConcurrentHashMap<>(256);
    private static final ConcurrentHashMap<String, MethodTypeDesc> SHARED_METHOD_DESCS =
            new ConcurrentHashMap<>(256);

    private final ClassLoader runtimeLoader;
    private final String scriptClassName;
    private final Map<String, List<String>> generatedClassParents;
    private final Map<String, List<String>> generatedInterfaceParents;
    private final ClassHierarchyResolver delegate;
    private final ClassFile classFile;
    private final Map<String, ClassDesc> classDescs = new HashMap<>(64);
    private final Map<String, ClassDesc> fieldDescs = new HashMap<>(64);
    private final Map<String, MethodTypeDesc> methodDescs = new HashMap<>(64);
    private final Map<String, Optional<Class<?>>> loadedClasses = new HashMap<>(64);

    JvmClassHierarchy(
            ClassLoader runtimeLoader,
            String scriptClassName,
            Map<String, List<String>> generatedClassParents,
            Map<String, List<String>> generatedInterfaceParents) {
        this.runtimeLoader = runtimeLoader;
        this.scriptClassName = scriptClassName;
        this.generatedClassParents = generatedClassParents;
        this.generatedInterfaceParents = generatedInterfaceParents;
        this.delegate =
                runtimeLoader != null
                        ? ClassHierarchyResolver.ofClassLoading(runtimeLoader).cached()
                        : ClassHierarchyResolver.defaultResolver();
        this.classFile =
                ClassFile.of(
                        ClassFile.ClassHierarchyResolverOption.of(this),
                        ClassFile.DeadCodeOption.PATCH_DEAD_CODE,
                        ClassFile.ShortJumpsOption.FIX_SHORT_JUMPS,
                        ClassFile.StackMapsOption.STACK_MAPS_WHEN_REQUIRED);
    }

    ClassFile classFile() {
        return classFile;
    }

    ClassDesc classDesc(String internalOrArray) {
        ClassDesc cached = classDescs.get(internalOrArray);
        if (cached != null) {
            return cached;
        }
        ClassDesc desc = classDescOf(internalOrArray);
        classDescs.put(internalOrArray, desc);
        return desc;
    }

    ClassDesc fieldDesc(String descriptor) {
        if (descriptor.length() == 1) {
            return primitiveClassDesc(descriptor.charAt(0));
        }
        ClassDesc cached = fieldDescs.get(descriptor);
        if (cached != null) {
            return cached;
        }
        ClassDesc desc = fieldDescOf(descriptor);
        fieldDescs.put(descriptor, desc);
        return desc;
    }

    MethodTypeDesc methodDesc(String descriptor) {
        MethodTypeDesc cached = methodDescs.get(descriptor);
        if (cached != null) {
            return cached;
        }
        MethodTypeDesc desc = methodDescOf(descriptor);
        methodDescs.put(descriptor, desc);
        return desc;
    }

    @Override
    public ClassHierarchyInfo getClassInfo(ClassDesc classDesc) {
        if (classDesc.isArray()) {
            return ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object);
        }
        String d = classDesc.descriptorString();
        String internal = d.substring(1, d.length() - 1);
        if (generatedInterfaceParents.containsKey(internal)) {
            return ClassHierarchyInfo.ofInterface();
        }
        List<String> parents = generatedClassParents.get(internal);
        if (parents != null) {
            String sup = parents.isEmpty() ? OBJECT : parents.get(0);
            return ClassHierarchyInfo.ofClass(classDesc(sup));
        }
        if (internal.equals(scriptClassName)) {
            return ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object);
        }
        return delegate.getClassInfo(classDesc);
    }

    /**
     * Returns whether {@code subInternal} is JVM-assignable to {@code superInternal} (reflexive
     * over both classes and interfaces, including not-yet-loaded generated types and array types).
     */
    boolean isJvmAssignable(String superInternal, String subInternal) {
        if (superInternal == null || subInternal == null) {
            return false;
        }
        if (superInternal.equals(subInternal) || OBJECT.equals(superInternal)) {
            return true;
        }
        if (OBJECT.equals(subInternal)) {
            return false;
        }
        if (superInternal.startsWith("[") || subInternal.startsWith("[")) {
            if (!superInternal.startsWith("[")) {
                return "java/lang/Cloneable".equals(superInternal)
                        || "java/io/Serializable".equals(superInternal);
            }
            if (!subInternal.startsWith("[")) {
                return false;
            }
            if (superInternal.startsWith("[L")
                    && superInternal.endsWith(";")
                    && subInternal.startsWith("[L")
                    && subInternal.endsWith(";")) {
                return isJvmAssignable(
                        superInternal.substring(2, superInternal.length() - 1),
                        subInternal.substring(2, subInternal.length() - 1));
            }
            return false;
        }
        boolean genSub = isGenerated(subInternal);
        boolean genSuper = isGenerated(superInternal);
        if (!genSub) {
            if (genSuper) {
                return false;
            }
            Class<?> c1 = tryLoadClass(superInternal);
            Class<?> c2 = tryLoadClass(subInternal);
            return c1 != null && c2 != null && c1.isAssignableFrom(c2);
        }
        return isSubTypeOf(
                subInternal, superInternal, genSuper ? null : tryLoadClass(superInternal));
    }

    private boolean isGenerated(String internalName) {
        return generatedClassParents.containsKey(internalName)
                || generatedInterfaceParents.containsKey(internalName)
                || internalName.equals(scriptClassName);
    }

    private boolean isSubTypeOf(String sub, String sup, Class<?> loadedSup) {
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(sub);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (!visited.add(cur)) {
                continue;
            }
            if (cur.equals(sup)) {
                return true;
            }
            if (loadedSup != null && !isGenerated(cur)) {
                Class<?> cCur = tryLoadClass(cur);
                if (cCur != null && loadedSup.isAssignableFrom(cCur)) {
                    return true;
                }
                continue;
            }
            for (String parent : directParents(cur)) {
                if (parent.equals(sup)) {
                    return true;
                }
                if (!OBJECT.equals(parent) && !visited.contains(parent)) {
                    queue.add(parent);
                }
            }
        }
        return false;
    }

    private List<String> directParents(String internalName) {
        List<String> gen = generatedClassParents.get(internalName);
        if (gen != null) {
            return gen;
        }
        List<String> ifaceGen = generatedInterfaceParents.get(internalName);
        if (ifaceGen != null) {
            return ifaceGen.isEmpty() ? List.of(OBJECT) : ifaceGen;
        }
        if (internalName.equals(scriptClassName)) {
            return List.of(OBJECT);
        }
        Class<?> cls = tryLoadClass(internalName);
        if (cls == null) {
            return OBJECT.equals(internalName) ? List.of() : List.of(OBJECT);
        }
        List<String> parents = new ArrayList<>();
        if (cls.getSuperclass() != null) {
            parents.add(cls.getSuperclass().getName().replace('.', '/'));
        }
        for (Class<?> iface : cls.getInterfaces()) {
            parents.add(iface.getName().replace('.', '/'));
        }
        if (parents.isEmpty() && !OBJECT.equals(internalName)) {
            parents.add(OBJECT);
        }
        return parents;
    }

    private Class<?> tryLoadClass(String internalName) {
        if (runtimeLoader == null || internalName.startsWith("[") || isGenerated(internalName)) {
            return null;
        }
        Optional<Class<?>> cached = loadedClasses.get(internalName);
        if (cached != null) {
            return cached.orElse(null);
        }
        try {
            Class<?> cls = Class.forName(internalName.replace('/', '.'), false, runtimeLoader);
            loadedClasses.put(internalName, Optional.of(cls));
            return cls;
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            loadedClasses.put(internalName, Optional.empty());
            return null;
        }
    }

    static ClassDesc classDescOf(String internalOrArray) {
        ClassDesc cached = SHARED_CLASS_DESCS.get(internalOrArray);
        if (cached != null) {
            return cached;
        }
        ClassDesc desc =
                internalOrArray.charAt(0) == '['
                        ? ClassDesc.ofDescriptor(internalOrArray)
                        : ClassDesc.ofInternalName(internalOrArray);
        if (isCacheableDescriptor(internalOrArray)
                && SHARED_CLASS_DESCS.size() < MAX_SHARED_DESCS) {
            SHARED_CLASS_DESCS.putIfAbsent(internalOrArray, desc);
        }
        return desc;
    }

    static ClassDesc fieldDescOf(String descriptor) {
        if (descriptor.length() == 1) {
            return primitiveClassDesc(descriptor.charAt(0));
        }
        ClassDesc cached = SHARED_FIELD_DESCS.get(descriptor);
        if (cached != null) {
            return cached;
        }
        ClassDesc desc = ClassDesc.ofDescriptor(descriptor);
        if (isCacheableDescriptor(descriptor) && SHARED_FIELD_DESCS.size() < MAX_SHARED_DESCS) {
            SHARED_FIELD_DESCS.putIfAbsent(descriptor, desc);
        }
        return desc;
    }

    static MethodTypeDesc methodDescOf(String descriptor) {
        MethodTypeDesc cached = SHARED_METHOD_DESCS.get(descriptor);
        if (cached != null) {
            return cached;
        }
        MethodTypeDesc desc = MethodTypeDesc.ofDescriptor(descriptor);
        if (isCacheableDescriptor(descriptor) && SHARED_METHOD_DESCS.size() < MAX_SHARED_DESCS) {
            SHARED_METHOD_DESCS.putIfAbsent(descriptor, desc);
        }
        return desc;
    }

    private static boolean isCacheableDescriptor(String s) {
        return !s.contains("org/babblelang/script/");
    }

    private static ClassDesc primitiveClassDesc(char ch) {
        return switch (ch) {
            case 'I' -> ConstantDescs.CD_int;
            case 'J' -> ConstantDescs.CD_long;
            case 'D' -> ConstantDescs.CD_double;
            case 'F' -> ConstantDescs.CD_float;
            case 'Z' -> ConstantDescs.CD_boolean;
            case 'B' -> ConstantDescs.CD_byte;
            case 'C' -> ConstantDescs.CD_char;
            case 'S' -> ConstantDescs.CD_short;
            case 'V' -> ConstantDescs.CD_void;
            default -> ClassDesc.ofDescriptor(String.valueOf(ch));
        };
    }
}
