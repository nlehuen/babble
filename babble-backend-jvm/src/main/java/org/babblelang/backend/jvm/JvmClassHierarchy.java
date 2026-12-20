package org.babblelang.backend.jvm;

import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Class-hierarchy resolver and assignability oracle shared across every {@link JvmClassBuilder}
 * emitted for a single Babble module ({@code BIP018}).
 *
 * <p>Implements JDK 25 {@link ClassHierarchyResolver} over both already-loaded JVM classes ({@code
 * runtimeLoader}) and not-yet-loaded classes/interfaces currently being generated in the same
 * module ({@code generatedClassParents}, {@code generatedInterfaceParents}), and provides
 * interface-aware {@link #isJvmAssignable(String, String)} for redundant {@code CHECKCAST} elision
 * as well as {@link #commonSuperClass(String, String)} for graph LCA verification.
 */
final class JvmClassHierarchy implements ClassHierarchyResolver {
    private static final String OBJECT = "java/lang/Object";

    private final ClassLoader runtimeLoader;
    private final String scriptClassName;
    private final Map<String, List<String>> generatedClassParents;
    private final Map<String, List<String>> generatedInterfaceParents;
    private final ClassHierarchyResolver delegate;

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
    }

    @Override
    public ClassHierarchyInfo getClassInfo(ClassDesc classDesc) {
        if (classDesc.isArray()) {
            return ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object);
        }
        String internal = internalNameOf(classDesc);
        if (internal == null) {
            return null;
        }
        if (generatedInterfaceParents.containsKey(internal)) {
            return ClassHierarchyInfo.ofInterface();
        }
        List<String> parents = generatedClassParents.get(internal);
        if (parents != null) {
            String sup = parents.isEmpty() ? OBJECT : parents.get(0);
            return ClassHierarchyInfo.ofClass(classDescOf(sup));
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
        if (superInternal.startsWith("[") || subInternal.startsWith("[")) {
            if (!superInternal.startsWith("[") || !subInternal.startsWith("[")) {
                return "java/lang/Cloneable".equals(superInternal)
                        || "java/io/Serializable".equals(superInternal);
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
        if (isSubTypeOf(subInternal, superInternal)) {
            return true;
        }
        Class<?> c1 = tryLoadClass(superInternal);
        Class<?> c2 = tryLoadClass(subInternal);
        return c1 != null && c2 != null && c1.isAssignableFrom(c2);
    }

    /** Computes the lowest common JVM supertype of two internal names over the full type graph. */
    String commonSuperClass(String type1, String type2) {
        if (type1.equals(type2)) {
            return type1;
        }
        if (isSubTypeOf(type1, type2)) {
            return type2;
        }
        if (isSubTypeOf(type2, type1)) {
            return type1;
        }
        boolean generatedInvolved =
                isGeneratedType(type1)
                        || isGeneratedType(type2)
                        || type1.equals(scriptClassName)
                        || type2.equals(scriptClassName);
        if (!generatedInvolved) {
            Class<?> c1 = tryLoadClass(type1);
            Class<?> c2 = tryLoadClass(type2);
            if (c1 != null && c2 != null) {
                if (c1.isAssignableFrom(c2)) {
                    return type1;
                }
                if (c2.isAssignableFrom(c1)) {
                    return type2;
                }
                if (!c1.isInterface() && !c2.isInterface()) {
                    do {
                        c1 = c1.getSuperclass();
                    } while (c1 != null && !c1.isAssignableFrom(c2));
                    return c1 != null ? c1.getName().replace('.', '/') : OBJECT;
                }
                if (c1.isInterface() != c2.isInterface()) {
                    return OBJECT;
                }
            }
        }
        if (!isInterfaceType(type1) && !isInterfaceType(type2)) {
            Set<String> classAncestors1 = new LinkedHashSet<>();
            for (String cur = type1; cur != null; cur = directSuperClass(cur)) {
                classAncestors1.add(cur);
            }
            for (String cur = type2; cur != null; cur = directSuperClass(cur)) {
                if (classAncestors1.contains(cur)) {
                    return cur;
                }
            }
            return OBJECT;
        }
        Set<String> ancestors1 = allAncestors(type1);
        Set<String> ancestors2 = allAncestors(type2);
        Set<String> common = new LinkedHashSet<>();
        for (String a : ancestors1) {
            if (ancestors2.contains(a) && !OBJECT.equals(a)) {
                common.add(a);
            }
        }
        if (common.isEmpty()) {
            return OBJECT;
        }
        Map<String, Set<String>> ancestorCache = new HashMap<>();
        List<String> minimal = new ArrayList<>();
        for (String candidate : common) {
            boolean dominated = false;
            for (String other : common) {
                if (!other.equals(candidate)
                        && ancestorCache
                                .computeIfAbsent(other, this::allAncestors)
                                .contains(candidate)) {
                    dominated = true;
                    break;
                }
            }
            if (!dominated) {
                minimal.add(candidate);
            }
        }
        return minimal.size() == 1 ? minimal.get(0) : OBJECT;
    }

    private boolean isGeneratedType(String internalName) {
        return generatedClassParents.containsKey(internalName)
                || generatedInterfaceParents.containsKey(internalName);
    }

    private boolean isInterfaceType(String internalName) {
        if (generatedInterfaceParents.containsKey(internalName)) {
            return true;
        }
        if (generatedClassParents.containsKey(internalName)
                || internalName.equals(scriptClassName)) {
            return false;
        }
        Class<?> cls = tryLoadClass(internalName);
        return cls != null && cls.isInterface();
    }

    private boolean isSubTypeOf(String sub, String sup) {
        return allAncestors(sub).contains(sup);
    }

    private Set<String> allAncestors(String internalName) {
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(internalName);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (!visited.add(cur)) {
                continue;
            }
            for (String parent : directParents(cur)) {
                if (!visited.contains(parent)) {
                    queue.add(parent);
                }
            }
        }
        return visited;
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

    private String directSuperClass(String internalName) {
        if (OBJECT.equals(internalName) || generatedInterfaceParents.containsKey(internalName)) {
            return null;
        }
        List<String> gen = generatedClassParents.get(internalName);
        if (gen != null) {
            return gen.isEmpty() ? OBJECT : gen.get(0);
        }
        if (internalName.equals(scriptClassName)) {
            return OBJECT;
        }
        Class<?> cls = tryLoadClass(internalName);
        if (cls == null || cls.isInterface() || cls.getSuperclass() == null) {
            return null;
        }
        return cls.getSuperclass().getName().replace('.', '/');
    }

    private Class<?> tryLoadClass(String internalName) {
        if (runtimeLoader == null || internalName.startsWith("[")) {
            return null;
        }
        try {
            return Class.forName(internalName.replace('/', '.'), false, runtimeLoader);
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            return null;
        }
    }

    static ClassDesc classDescOf(String internalOrArray) {
        return internalOrArray.charAt(0) == '['
                ? ClassDesc.ofDescriptor(internalOrArray)
                : ClassDesc.ofInternalName(internalOrArray);
    }

    private static String internalNameOf(ClassDesc desc) {
        if (desc.isPrimitive()) {
            return null;
        }
        String d = desc.descriptorString();
        if (d.startsWith("L") && d.endsWith(";")) {
            return d.substring(1, d.length() - 1);
        }
        return d;
    }
}
