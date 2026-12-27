package org.babblelang.crib;

import java.io.File;
import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import javax.script.ScriptException;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.engine.StdModuleSource;

/**
 * Lazily compiles and indexes the embedded JVM-compilable Babble standard library (<code>
 * org/babblelang/std/**&#47;*.ba</code>) at {@code -O1} so {@link CribProbeResolver} can validate
 * {@code babble.std.*} and {@code *.ba} coverage probes without requiring static {@code .class}
 * files on the classpath ({@code BIP041} §9, {@code BIP051}).
 */
final class CribStdlibCatalog {

    private static final String RESOURCE_PREFIX = StdModuleSource.STD_RESOURCE_PREFIX + "/";
    private static final List<String> NON_JVM_OVERLAY_SUFFIXES =
            List.of(".wasm-js.ba", ".wasm-bare.ba");
    private static final String JVM_OVERLAY_SUFFIX = ".jvm.ba";
    private static final String BASE_SUFFIX = ".ba";

    /** All compiled {@code -O1} classes belonging to one stdlib {@code .ba} source file. */
    record Entry(
            String displayName,
            String relPath,
            List<byte[]> classBytes,
            List<String> binaryClassNames) {
        /**
         * Returns fresh {@link ClassModel} views over the cached class bytes (JDK 25 {@link
         * ClassModel} lazily decodes constant-pool entries into non-volatile fields and is not safe
         * to share across threads).
         */
        List<ClassModel> classes() {
            ClassFile cf = ClassFile.of();
            List<ClassModel> out = new ArrayList<>(classBytes.size());
            for (byte[] bytes : classBytes) {
                out.add(cf.parse(bytes));
            }
            return out;
        }
    }

    private static volatile CribStdlibCatalog instance;

    private final Map<String, Entry> byDisplayName;
    private final Map<String, Entry> byRelPath;
    private final Map<String, List<Entry>> byBaseName;
    private final Map<String, byte[]> byBinaryClass;
    private final Map<String, String> binaryToDisplayName;

    private CribStdlibCatalog(
            Map<String, Entry> byDisplayName,
            Map<String, Entry> byRelPath,
            Map<String, List<Entry>> byBaseName,
            Map<String, byte[]> byBinaryClass,
            Map<String, String> binaryToDisplayName) {
        this.byDisplayName = byDisplayName;
        this.byRelPath = byRelPath;
        this.byBaseName = byBaseName;
        this.byBinaryClass = byBinaryClass;
        this.binaryToDisplayName = binaryToDisplayName;
    }

    /** Returns the lazily built singleton stdlib catalog for this JVM's classpath. */
    static CribStdlibCatalog get() {
        CribStdlibCatalog cat = instance;
        if (cat == null) {
            synchronized (CribStdlibCatalog.class) {
                cat = instance;
                if (cat == null) {
                    cat = build(System.getProperty("java.class.path", ""));
                    instance = cat;
                }
            }
        }
        return cat;
    }

    /** Resolves a dotted {@code babble.std.*} display name or compiled binary class name. */
    Entry findByClassOrDisplay(String name) {
        Entry entry = byDisplayName.get(name);
        if (entry != null) {
            return entry;
        }
        byte[] single = byBinaryClass.get(name);
        if (single != null) {
            String display = binaryToDisplayName.getOrDefault(name, name);
            Entry owner = byDisplayName.get(display);
            String rel = owner != null ? owner.relPath() : display;
            return new Entry(display, rel, List.of(single), List.of(name));
        }
        return null;
    }

    /**
     * Resolves a {@code .ba} source path ({@code std/text.ba}) or bare basename ({@code text.ba}).
     */
    Entry findBySourceFile(String sourceFile, String rawProbe) {
        String norm = sourceFile.replace('\\', '/');
        if (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        Entry direct = byRelPath.get(norm);
        if (direct != null) {
            return direct;
        }
        if (!norm.startsWith("std/")) {
            direct = byRelPath.get("std/" + norm);
            if (direct != null) {
                return direct;
            }
        }
        if (norm.indexOf('/') < 0) {
            List<Entry> matches = byBaseName.getOrDefault(norm, List.of());
            if (matches.size() == 1) {
                return matches.get(0);
            }
            if (matches.size() > 1) {
                List<String> names = matches.stream().map(Entry::displayName).toList();
                throw new IllegalArgumentException(
                        "Ambiguous stdlib source file "
                                + sourceFile
                                + " ("
                                + String.join(", ", names)
                                + "): "
                                + rawProbe);
            }
        }
        throw new IllegalArgumentException(
                "No stdlib module compiled from " + sourceFile + ": " + rawProbe);
    }

    private static CribStdlibCatalog build(String classPath) {
        Set<String> jvmFiles = discoverJvmStdFiles(classPath);
        Map<String, byte[]> bytecode = compileCatalog(jvmFiles);

        Map<String, List<byte[]>> groupedBytes = new TreeMap<>();
        Map<String, List<String>> groupedBinaries = new TreeMap<>();
        Map<String, String> relByDisplay = new LinkedHashMap<>();
        Map<String, byte[]> byBinary = new LinkedHashMap<>();
        Map<String, String> binaryToDisplay = new LinkedHashMap<>();

        ClassFile cf = ClassFile.of();
        for (Map.Entry<String, byte[]> e : bytecode.entrySet()) {
            String internal = e.getKey();
            byte[] bytes = e.getValue();
            ClassModel model = cf.parse(bytes);
            String binary = internal.replace('/', '.');
            byBinary.put(binary, bytes);

            int lastSlash = internal.lastIndexOf('/');
            String pkgInternal = lastSlash >= 0 ? internal.substring(0, lastSlash) : "";
            int parentSlash = pkgInternal.lastIndexOf('/');
            String dirPkgInternal =
                    (!internal.contains("$ba") && parentSlash >= "babble".length())
                            ? pkgInternal.substring(0, parentSlash)
                            : pkgInternal;
            String src =
                    model.findAttribute(Attributes.sourceFile())
                            .map(sf -> sf.sourceFile().stringValue())
                            .orElse(null);
            String display =
                    (src != null && !src.isBlank())
                            ? (dirPkgInternal.isEmpty()
                                    ? src
                                    : dirPkgInternal.replace('/', '.') + "." + src)
                            : binary;
            String rel =
                    (src != null && !src.isBlank() && dirPkgInternal.startsWith("babble/"))
                            ? dirPkgInternal.substring("babble/".length()) + "/" + src
                            : (src != null && !src.isBlank() && "babble".equals(dirPkgInternal)
                                    ? src
                                    : display);
            groupedBytes.computeIfAbsent(display, k -> new ArrayList<>()).add(bytes);
            groupedBinaries.computeIfAbsent(display, k -> new ArrayList<>()).add(binary);
            relByDisplay.putIfAbsent(display, rel);
            binaryToDisplay.put(binary, display);
        }

        Map<String, Entry> byDisplay = new LinkedHashMap<>();
        Map<String, Entry> byRel = new LinkedHashMap<>();
        Map<String, List<Entry>> byBase = new LinkedHashMap<>();

        for (Map.Entry<String, List<byte[]>> e : groupedBytes.entrySet()) {
            String display = e.getKey();
            String rel = relByDisplay.get(display);
            List<byte[]> bytesList = List.copyOf(e.getValue());
            List<String> binaries = List.copyOf(groupedBinaries.get(display));
            Entry entry = new Entry(display, rel, bytesList, binaries);
            byDisplay.put(display, entry);
            byRel.put(rel, entry);
            int slash = rel.lastIndexOf('/');
            String base = slash >= 0 ? rel.substring(slash + 1) : rel;
            byBase.computeIfAbsent(base, k -> new ArrayList<>()).add(entry);
        }

        Map<String, List<Entry>> frozenByBase = new LinkedHashMap<>();
        byBase.forEach((k, v) -> frozenByBase.put(k, List.copyOf(v)));

        return new CribStdlibCatalog(
                Collections.unmodifiableMap(byDisplay),
                Collections.unmodifiableMap(byRel),
                Collections.unmodifiableMap(frozenByBase),
                Collections.unmodifiableMap(byBinary),
                Collections.unmodifiableMap(binaryToDisplay));
    }

    private static Set<String> discoverJvmStdFiles(String classPath) {
        Set<String> found = new TreeSet<>();
        for (String entry : classPath.split(File.pathSeparator)) {
            if (entry.isBlank()) {
                continue;
            }
            Path path = Path.of(entry);
            if (Files.isDirectory(path)) {
                Path stdDir = path.resolve(StdModuleSource.STD_RESOURCE_PREFIX);
                if (!Files.isDirectory(stdDir)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(stdDir)) {
                    files.filter(Files::isRegularFile)
                            .forEach(f -> {
                                String rel =
                                        "std/" + stdDir.relativize(f).toString().replace('\\', '/');
                                if (isJvmStdFile(rel)) {
                                    found.add(rel);
                                }
                            });
                } catch (IOException ignored) {
                    // Unreadable classpath entry contributes nothing.
                }
            } else if (Files.isRegularFile(path) && entry.endsWith(".jar")) {
                try (JarFile jar = new JarFile(path.toFile())) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        String name = entries.nextElement().getName();
                        if (name.startsWith(RESOURCE_PREFIX)) {
                            String rel = "std/" + name.substring(RESOURCE_PREFIX.length());
                            if (isJvmStdFile(rel)) {
                                found.add(rel);
                            }
                        }
                    }
                } catch (IOException ignored) {
                    // Unreadable jar contributes nothing.
                }
            }
        }
        return found;
    }

    private static boolean isJvmStdFile(String rel) {
        if (!rel.endsWith(BASE_SUFFIX)) {
            return false;
        }
        for (String suffix : NON_JVM_OVERLAY_SUFFIXES) {
            if (rel.endsWith(suffix)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isInternalStdFile(String rel) {
        return rel.startsWith("std/internal/") || rel.contains("/internal/");
    }

    private static Map<String, byte[]> compileCatalog(Set<String> jvmFiles) {
        if (jvmFiles.isEmpty()) {
            return Map.of();
        }
        ClassPathModuleSource embeddedStd =
                new ClassPathModuleSource(
                        StdModuleSource.class.getClassLoader(),
                        StdModuleSource.STD_RESOURCE_PREFIX);
        StdModuleSource jvmSource =
                new StdModuleSource(
                        new MapModuleSource(Map.of()),
                        List.of(),
                        embeddedStd,
                        CompilationTarget.JVM,
                        false,
                        false);
        StdModuleSource portableSource =
                new StdModuleSource(
                        new MapModuleSource(Map.of()),
                        List.of(),
                        embeddedStd,
                        CompilationTarget.JVM,
                        false,
                        true);

        BabbleScriptEngine jvmEngine = newStdlibEngine();
        BabbleScriptEngine portableEngine = newStdlibEngine();
        Map<String, byte[]> classes = new LinkedHashMap<>();
        Set<String> portableFallbacks = new LinkedHashSet<>();

        for (String rel : jvmFiles) {
            if (isInternalStdFile(rel)) {
                continue;
            }
            if (rel.endsWith(JVM_OVERLAY_SUFFIX)) {
                String logical = rel.substring(0, rel.length() - JVM_OVERLAY_SUFFIX.length());
                compileModule(jvmEngine, jvmSource, logical, classes);
            } else if (rel.endsWith(BASE_SUFFIX)) {
                String logical = rel.substring(0, rel.length() - BASE_SUFFIX.length());
                if (jvmFiles.contains(logical + JVM_OVERLAY_SUFFIX)) {
                    portableFallbacks.add(logical);
                } else {
                    compileModule(jvmEngine, jvmSource, logical, classes);
                }
            }
        }
        for (String logical : portableFallbacks) {
            compileModule(portableEngine, portableSource, logical, classes);
        }
        return classes;
    }

    private static BabbleScriptEngine newStdlibEngine() {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) new BabbleScriptEngineFactory().getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        engine.put(BabbleCompiler.VERIFY, Boolean.FALSE);
        return engine;
    }

    private static void compileModule(
            BabbleScriptEngine engine,
            StdModuleSource source,
            String logicalName,
            Map<String, byte[]> outClasses) {
        try {
            List<BabbleScriptEngine.ProgramModule> compiled =
                    engine.compileProgram(source, logicalName);
            for (BabbleScriptEngine.ProgramModule pm : compiled) {
                for (Map.Entry<String, byte[]> entry : pm.script().getClasses().entrySet()) {
                    if (entry.getKey().startsWith("babble/std/")) {
                        outClasses.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
            }
        } catch (ScriptException e) {
            throw new IllegalStateException(
                    "Failed to compile stdlib catalog module "
                            + logicalName
                            + ": "
                            + e.getMessage(),
                    e);
        }
    }
}
