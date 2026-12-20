package org.babblelang.backend.jvm;

import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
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
 * interface-aware {@link #isJvmAssignable(String, String)} for redundant {@code CHECKCAST} elision.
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
        String d = classDesc.descriptorString();
        String internal = d.substring(1, d.length() - 1);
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
}
