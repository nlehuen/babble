package org.babblelang.backend.jvm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.babblelang.common.TestOnly;

/**
 * Parent-first class loader delegating unknown classes to an ordered list of dependency loaders
 * (such as the thread context class loader and dependency modules' {@link ScriptClassLoader}s).
 * Nested {@code CompositeClassLoader}s are flattened on construction while preserving delegation
 * order and deduplicating by identity.
 */
final class CompositeClassLoader extends ClassLoader {
    static {
        registerAsParallelCapable();
    }

    private final List<ClassLoader> delegates;

    CompositeClassLoader(ClassLoader parent, List<ClassLoader> delegates) {
        super(parent);
        List<ClassLoader> flat = new ArrayList<>();
        Set<ClassLoader> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(this);
        if (parent != null) {
            seen.add(parent);
        }
        if (delegates != null) {
            for (ClassLoader delegate : delegates) {
                addFlattened(delegate, seen, flat);
            }
        }
        this.delegates = List.copyOf(flat);
    }

    private static void addFlattened(
            ClassLoader loader, Set<ClassLoader> seen, List<ClassLoader> flat) {
        if (loader == null) {
            return;
        }
        if (loader instanceof CompositeClassLoader composite) {
            for (ClassLoader nested : composite.delegates) {
                addFlattened(nested, seen, flat);
            }
            addFlattened(composite.getParent(), seen, flat);
            return;
        }
        if (seen.add(loader)) {
            flat.add(loader);
        }
    }

    @TestOnly
    List<ClassLoader> delegates() {
        return delegates;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        for (ClassLoader delegate : delegates) {
            if (delegate instanceof ScriptClassLoader scl && scl.ownsClass(name)) {
                Class<?> c = scl.loadClass(name);
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
        }
        return super.loadClass(name, resolve);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        for (ClassLoader delegate : delegates) {
            try {
                return delegate.loadClass(name);
            } catch (ClassNotFoundException ignored) {
                // Expected/best-effort fallback; ignore.
            }
        }
        throw new ClassNotFoundException(name);
    }

    @Override
    public java.io.InputStream getResourceAsStream(String name) {
        java.io.InputStream parentStream = super.getResourceAsStream(name);
        if (parentStream != null) {
            return parentStream;
        }
        for (ClassLoader delegate : delegates) {
            java.io.InputStream in = delegate.getResourceAsStream(name);
            if (in != null) {
                return in;
            }
        }
        return null;
    }
}
