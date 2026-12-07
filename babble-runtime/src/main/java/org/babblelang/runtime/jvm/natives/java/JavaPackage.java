package org.babblelang.runtime.jvm.natives.java;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Scope;
import org.babblelang.runtime.jvm.Slot;

public class JavaPackage implements Scope<Scope> {
    private final ImportFunction importer;
    private final String name;
    private final Map<String, Slot<Scope>> locals = new ConcurrentHashMap<>();

    JavaPackage(ImportFunction importer, String name) {
        this.importer = importer;
        this.name = name;
    }

    /**
     * Whether {@code key} names a class or a package that exists, without loading or initialising
     * anything. Unlike {@link #get}, which takes any other name for a package (it can't tell one
     * that has no classes yet from one that doesn't exist), this answers false for a name that is
     * neither: the JDK's packages come from the boot layer's modules, the others from the class
     * path, where a package is a directory (a jar built without directory entries has packages this
     * can't see).
     */
    @Override
    public boolean isDeclared(String key) {
        Slot<Scope> cached = locals.get(key);
        if (cached != null && cached.get() instanceof JavaClass) {
            return true;
        }
        String qualified = name + '.' + key;
        if (findClass(qualified, false) != null) {
            return true;
        }
        String prefix = qualified + '.';
        for (Module module : ModuleLayer.boot().modules()) {
            for (String p : module.getPackages()) {
                if (p.equals(qualified) || p.startsWith(prefix)) {
                    return true;
                }
            }
        }
        String dir = qualified.replace('.', '/') + '/';
        ClassLoader loader = JavaPackage.class.getClassLoader();
        if (loader != null && loader.getResource(dir) != null) {
            return true;
        }
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        return tccl != null && tccl != loader && tccl.getResource(dir) != null;
    }

    private static Class<?> findClass(String className, boolean initialize) {
        ClassLoader own = JavaPackage.class.getClassLoader();
        try {
            return Class.forName(className, initialize, own);
        } catch (ClassNotFoundException | LinkageError e) {
            ClassLoader tccl = Thread.currentThread().getContextClassLoader();
            if (tccl != null && tccl != own) {
                try {
                    return Class.forName(className, initialize, tccl);
                } catch (ClassNotFoundException | LinkageError ignored) {
                    return null;
                }
            }
            return null;
        }
    }

    @Override
    public Slot<Scope> define(String key, boolean isFinal) {
        throw new BabbleException("Cannot define anything in a Java package");
    }

    @Override
    public String toString() {
        return "package " + name;
    }

    @Override
    public Slot<Scope> get(String key) {
        return locals.computeIfAbsent(
                key,
                k -> {
                    Slot<Scope> result = new Slot<>(k, true);
                    String name2 = name + '.' + k;
                    Class<?> found = findClass(name2, true);
                    Scope value = found != null ? JavaClass.of(found) : importer.getPackage(name2);
                    result.set(value);
                    return result;
                });
    }
}
