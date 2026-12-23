package org.babblelang.backend.jvm;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.Map;

/**
 * Loads the classes of one compiled script: the script class, and the class of each class or object
 * expression. There is one loader per compilation, so they can be unloaded once their
 * CompiledScript is unreachable. Classes are defined on first use, when the JVM resolves a
 * reference to them.
 */
final class ScriptClassLoader extends ClassLoader {
    private static final ProtectionDomain PROTECTION_DOMAIN = createProtectionDomain();

    static {
        registerAsParallelCapable();
    }

    private static ProtectionDomain createProtectionDomain() {
        try {
            URL location = URI.create("file:///babble/").toURL();
            return new ProtectionDomain(new CodeSource(location, (Certificate[]) null), null);
        } catch (MalformedURLException e) {
            throw new AssertionError(e);
        }
    }

    private final Map<String, byte[]> classes;
    private final Map<String, byte[]> resources;

    /**
     * @param classes the class files, by binary name
     */
    ScriptClassLoader(ClassLoader parent, Map<String, byte[]> classes) {
        this(parent, classes, Map.of());
    }

    ScriptClassLoader(
            ClassLoader parent, Map<String, byte[]> classes, Map<String, byte[]> resources) {
        super(parent);
        this.classes = classes;
        this.resources = resources != null ? resources : Map.of();
    }

    boolean ownsClass(String name) {
        return classes.containsKey(name);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (classes.containsKey(name)) {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    loaded = findClass(name);
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }
        return super.loadClass(name, resolve);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        byte[] bytes = classes.get(name);
        if (bytes == null) {
            throw new ClassNotFoundException(name);
        }
        return defineClass(name, bytes, 0, bytes.length, PROTECTION_DOMAIN);
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        byte[] data = resources.get(name);
        if (data != null) {
            return new ByteArrayInputStream(data);
        }
        return super.getResourceAsStream(name);
    }
}
