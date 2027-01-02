package org.babblelang.backend.jvm;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;
import org.babblelang.compiler.AotUsage;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.CompiledJvmScript;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * JVM ahead-of-time compiler ({@code babblec -target jvm}): compiles a Babble program into a
 * reproducible executable jar containing the compiled module classes, their {@link ProgramIndex}, a
 * tree-shaken copy of the JVM runtime ({@code org/babblelang/runtime/jvm/**} and {@code
 * org/babblelang/common/**}), and a manifest naming {@link Launcher} (BIP006 §5), or compiles a
 * source tree of {@code .ba} modules into loose {@code .class} files and {@code
 * babble/modules.index} ({@code BIP055} §4.3).
 */
public final class JvmAotCompiler {
    /** Every entry's time: what makes two compilations of one program the same bytes. */
    private static final long ENTRY_TIME = 946_684_800_000L;

    private JvmAotCompiler() {}

    public static ProgramIndex compile(Path main, Path root, Path jar, ScriptContext context)
            throws ScriptException, IOException {
        return compile(main, root, jar, context, null);
    }

    public static ProgramIndex compile(
            Path main, Path root, Path jar, ScriptContext context, Integer optLevel)
            throws ScriptException, IOException {
        return compile(main, root, jar, context, optLevel, false);
    }

    public static ProgramIndex compile(
            Path main, Path root, Path jar, ScriptContext context, Integer optLevel, boolean debug)
            throws ScriptException, IOException {
        return compile(main, root, jar, context, optLevel, debug, null, null);
    }

    public static ProgramIndex compile(
            Path main,
            Path root,
            Path jar,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            List<Path> searchPath,
            Boolean allowStdOverride)
            throws ScriptException, IOException {
        return compileJar(
                AotRequest.standaloneJar(
                        main,
                        root,
                        jar,
                        context,
                        optLevel,
                        debug,
                        searchPath,
                        allowStdOverride,
                        null));
    }

    /**
     * Executes a JVM AOT compilation request ({@link AotRequest.Mode#STANDALONE_JAR} or {@link
     * AotRequest.Mode#CLASS_DIRECTORY}).
     */
    public static AotResult compile(AotRequest request) throws ScriptException, IOException {
        return switch (request.mode()) {
            case STANDALONE_JAR -> AotResult.forJvmJar(compileJar(request));
            case CLASS_DIRECTORY -> compileDirectory(request);
            case WASM_MODULE ->
                    throw new IllegalArgumentException(
                            "JvmAotCompiler does not support mode " + request.mode());
        };
    }

    private static BabbleScriptEngine configureEngine(AotRequest request) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        if (request.context() != null) {
            engine.setContext(request.context());
        }
        engine.put(BabbleScriptEngine.MODE, "compile");
        if (request.optLevel() != null) {
            engine.put(BabbleCompiler.OPT_LEVEL, request.optLevel());
        }
        engine.put(BabbleCompiler.DEBUG, request.debug());
        if (request.verify() != null) {
            engine.put(BabbleCompiler.VERIFY, request.verify());
        }
        if (!request.searchPaths().isEmpty() || request.targetClassLoader() != null) {
            List<Object> modulePath = new java.util.ArrayList<>(request.searchPaths());
            if (request.targetClassLoader() != null) {
                modulePath.add(new ClassPathModuleSource(request.targetClassLoader(), ""));
            }
            engine.put(BabbleScriptEngine.MODULE_PATH, modulePath);
        }
        if (request.allowStdOverride() != null) {
            engine.put(BabbleScriptEngine.ALLOW_STD_OVERRIDE, request.allowStdOverride());
        }
        if (request.targetClassLoader() != null) {
            engine.put(BabbleScriptEngine.CLASS_LOADER, request.targetClassLoader());
        }
        return engine;
    }

    private static ProgramIndex compileJar(AotRequest request) throws ScriptException, IOException {
        Path main = request.mainScript();
        Path root = request.sourceRoot();
        Path jar = request.outputPath();
        BabbleScriptEngine engine = configureEngine(request);
        FileModuleSource source = FileModuleSource.rooted(root);
        List<BabbleScriptEngine.ProgramModule> modules =
                engine.compileProgram(source, main.toAbsolutePath().normalize().toString());

        Map<String, ProgramIndex.Entry> entries = new LinkedHashMap<>();
        Map<String, byte[]> programFiles = new TreeMap<>();
        Map<String, byte[]> debugFiles = new TreeMap<>();
        boolean hasDynamicImport = false;
        boolean hasJavaImport = false;
        Set<String> usedImplicits = new TreeSet<>();
        for (BabbleScriptEngine.ProgramModule module : modules) {
            CompiledJvmScript script = module.script();
            String className = script.getScriptClass().getName();
            entries.put(
                    module.id().key(),
                    new ProgramIndex.Entry(
                            module.id().key(),
                            module.id().displayName(),
                            className,
                            module.exports()));
            for (Map.Entry<String, byte[]> file : script.getClasses().entrySet()) {
                programFiles.put(file.getKey() + ".class", file.getValue());
            }
            if (request.debug() && !script.debugIndex().isEmpty()) {
                String debugStem = org.babblelang.common.DebugIndex.scriptInternalNameOf(className);
                if (debugStem != null) {
                    debugFiles.put(
                            debugStem + org.babblelang.common.DebugIndex.EXTENSION,
                            script.debugIndex().toBytes());
                }
            }
            AotUsage usage = script.aotUsage();
            hasDynamicImport |= usage.hasDynamicImport();
            hasJavaImport |= usage.hasJavaImport();
            usedImplicits.addAll(usage.usedImplicits());
        }

        String implicitsClass = null;
        Map<String, byte[]> runtime = runtimeClasses();
        if (!hasDynamicImport) {
            byte[] implicitsBytes =
                    RuntimeShaker.generateImplicitsClass(usedImplicits, hasJavaImport);
            programFiles.put(RuntimeShaker.AOT_IMPLICITS_INTERNAL + ".class", implicitsBytes);
            implicitsClass = RuntimeShaker.AOT_IMPLICITS_BINARY;
            runtime = RuntimeShaker.shake(programFiles, runtime);
        }
        if (!request.debug()) {
            Map<String, byte[]> stripped = new TreeMap<>();
            for (Map.Entry<String, byte[]> e : runtime.entrySet()) {
                stripped.put(e.getKey(), RuntimeShaker.stripDebugLocals(e.getValue()));
            }
            runtime = stripped;
        }
        ProgramIndex index =
                new ProgramIndex(
                        modules.get(0).id().key(),
                        relativeRoot(root, jar),
                        entries,
                        implicitsClass,
                        Runtime.version().feature());
        Map<String, byte[]> files = new TreeMap<>(programFiles);
        files.putAll(debugFiles);
        files.putAll(runtime);
        if (request.targetClassLoader() != null
                && runtime.containsKey("org/babblelang/runtime/tensor/TensorBackend.class")) {
            bundleTensorBackends(request.targetClassLoader(), files);
        }
        write(jar, index, files);
        return index;
    }

    private static final String TENSOR_BACKEND_SERVICE =
            "META-INF/services/org.babblelang.runtime.tensor.TensorBackend";

    private static void bundleTensorBackends(ClassLoader loader, Map<String, byte[]> files)
            throws IOException {
        Set<String> providers = new TreeSet<>();
        Enumeration<java.net.URL> urls = loader.getResources(TENSOR_BACKEND_SERVICE);
        while (urls.hasMoreElements()) {
            java.net.URL url = urls.nextElement();
            try (var in = url.openStream()) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                for (String raw : text.split("\\R")) {
                    int hash = raw.indexOf('#');
                    String line = (hash >= 0 ? raw.substring(0, hash) : raw).trim();
                    if (!line.isEmpty()) {
                        providers.add(line);
                    }
                }
            }
        }
        if (providers.isEmpty()) {
            return;
        }
        StringBuilder serviceContent = new StringBuilder();
        for (String provider : providers) {
            String internal = provider.replace('.', '/');
            java.net.URL clsUrl = loader.getResource(internal + ".class");
            if (clsUrl == null) {
                continue;
            }
            serviceContent.append(provider).append('\n');
            if ("file".equals(clsUrl.getProtocol())) {
                try {
                    Path clsPath = Path.of(clsUrl.toURI());
                    Path dir = clsPath.getParent();
                    int slash = internal.lastIndexOf('/');
                    String pkgPrefix = slash >= 0 ? internal.substring(0, slash + 1) : "";
                    try (Stream<Path> tree = Files.walk(dir)) {
                        for (Path p : (Iterable<Path>) tree::iterator) {
                            if (Files.isRegularFile(p)
                                    && p.getFileName().toString().endsWith(".class")) {
                                String rel = dir.relativize(p).toString().replace('\\', '/');
                                files.put(pkgPrefix + rel, Files.readAllBytes(p));
                            }
                        }
                    }
                    Path classesRoot = dir;
                    for (int i = 0; i < internal.length(); i++) {
                        if (internal.charAt(i) == '/' && classesRoot != null) {
                            classesRoot = classesRoot.getParent();
                        }
                    }
                    if (classesRoot != null) {
                        Path nativeRoot = classesRoot.resolve("META-INF").resolve("native");
                        if (Files.isDirectory(nativeRoot)) {
                            try (Stream<Path> nTree = Files.walk(nativeRoot)) {
                                for (Path p : (Iterable<Path>) nTree::iterator) {
                                    if (Files.isRegularFile(p)) {
                                        String rel =
                                                nativeRoot
                                                        .relativize(p)
                                                        .toString()
                                                        .replace('\\', '/');
                                        files.put("META-INF/native/" + rel, Files.readAllBytes(p));
                                    }
                                }
                            }
                        }
                    }
                } catch (URISyntaxException ignored) {
                    try (var in = clsUrl.openStream()) {
                        files.put(internal + ".class", in.readAllBytes());
                    }
                }
            } else {
                try (var in = clsUrl.openStream()) {
                    files.put(internal + ".class", in.readAllBytes());
                }
            }
        }
        if (!serviceContent.isEmpty()) {
            files.put(
                    TENSOR_BACKEND_SERVICE,
                    serviceContent.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Compiles a directory of {@code .ba} source modules into loose {@code .class} files under
     * {@code request.outputPath()} plus {@code babble/modules.index}, without bundling {@code
     * babble-runtime} ({@code BIP055} §4.3).
     */
    public static AotResult compileDirectory(AotRequest request)
            throws ScriptException, IOException {
        Path sourceRoot = request.sourceRoot().toAbsolutePath().normalize();
        Path outputDir = request.outputPath().toAbsolutePath().normalize();
        List<String> sourceFiles = request.sourceFiles();
        if (sourceFiles.isEmpty()) {
            sourceFiles = discoverSources(sourceRoot);
        }
        Files.createDirectories(outputDir);
        if (sourceFiles.isEmpty()) {
            ProgramIndex empty =
                    new ProgramIndex(null, null, Map.of(), null, Runtime.version().feature());
            return new AotResult(empty, 0, Map.of(), Map.of());
        }
        BabbleScriptEngine engine = configureEngine(request);
        FileModuleSource source = FileModuleSource.rooted(sourceRoot);
        List<BabbleScriptEngine.ProgramModule> modules = engine.compileModules(source, sourceFiles);

        Set<String> modulesToEmit = request.modulesToEmit();
        Map<String, ProgramIndex.Entry> entries = new TreeMap<>();
        Map<String, Set<String>> moduleDeps = new TreeMap<>();
        Map<String, Set<String>> emittedClasses = new TreeMap<>();

        for (BabbleScriptEngine.ProgramModule module : modules) {
            String key = module.id().key();
            CompiledJvmScript script = module.script();
            String holderClassName = script.getScriptClass().getName();
            if (isProvidedByUpstreamClasspath(
                    key, holderClassName, request.targetClassLoader(), outputDir)) {
                continue;
            }
            entries.put(
                    key,
                    new ProgramIndex.Entry(
                            key, module.id().displayName(), holderClassName, module.exports()));
            moduleDeps.put(key, module.dependencyKeys());
            Set<String> classPaths = new TreeSet<>();
            boolean shouldEmit = modulesToEmit == null || modulesToEmit.contains(key);
            for (Map.Entry<String, byte[]> cls : script.getClasses().entrySet()) {
                String relClassPath = cls.getKey() + ".class";
                classPaths.add(relClassPath);
                Path target = outputDir.resolve(relClassPath);
                if (shouldEmit || !Files.exists(target)) {
                    Files.createDirectories(target.getParent());
                    Files.write(target, cls.getValue());
                }
            }
            if (request.debug() && !script.debugIndex().isEmpty()) {
                String debugStem =
                        org.babblelang.common.DebugIndex.scriptInternalNameOf(holderClassName);
                if (debugStem != null) {
                    String relDebugPath = debugStem + org.babblelang.common.DebugIndex.EXTENSION;
                    classPaths.add(relDebugPath);
                    Path target = outputDir.resolve(relDebugPath);
                    if (shouldEmit || !Files.exists(target)) {
                        Files.createDirectories(target.getParent());
                        Files.write(target, script.debugIndex().toBytes());
                    }
                }
            }
            emittedClasses.put(key, classPaths);
        }

        String mainKey = request.mainModuleKey();
        if (mainKey != null && !mainKey.isBlank()) {
            var mainId = source.identify(mainKey);
            if (mainId != null) {
                mainKey = mainId.key();
            }
            if (modulesToEmit == null && !entries.containsKey(mainKey)) {
                throw new ScriptException(
                        "Main script '"
                                + request.mainModuleKey()
                                + "' was not compiled under "
                                + sourceRoot);
            }
        } else {
            mainKey = null;
        }

        ProgramIndex index =
                new ProgramIndex(mainKey, null, entries, null, Runtime.version().feature());
        if (modulesToEmit == null) {
            Path indexPath = outputDir.resolve(ProgramIndex.RESOURCE);
            Files.createDirectories(indexPath.getParent());
            try (Writer writer = Files.newBufferedWriter(indexPath, StandardCharsets.UTF_8)) {
                index.write(writer);
            }
        }
        return new AotResult(index, modules.size(), moduleDeps, emittedClasses);
    }

    /**
     * Returns true when a non-local (scheme-prefixed {@code classpath:}, {@code std:}, {@code
     * std-file:}) dependency module is already shipped as compiled {@code .class} files on an
     * upstream classpath entry outside {@code outputDir}, so directory compilation avoids
     * re-emitting duplicate/split packages.
     */
    private static boolean isProvidedByUpstreamClasspath(
            String moduleKey, String holderClassName, ClassLoader loader, Path outputDir) {
        if (loader == null || moduleKey.indexOf(':') < 0) {
            return false;
        }
        String resource = holderClassName.replace('.', '/') + ".class";
        try {
            Enumeration<java.net.URL> urls = loader.getResources(resource);
            while (urls.hasMoreElements()) {
                java.net.URL url = urls.nextElement();
                if (!isUnderOutputDir(url, outputDir)) {
                    return true;
                }
            }
        } catch (IOException ignored) {
            return false;
        }
        return false;
    }

    private static boolean isUnderOutputDir(java.net.URL url, Path outputDir) {
        if (!"file".equals(url.getProtocol())) {
            return false;
        }
        try {
            Path p = Path.of(url.toURI()).toAbsolutePath().normalize();
            return p.startsWith(outputDir);
        } catch (URISyntaxException | IllegalArgumentException e) {
            return false;
        }
    }

    private static List<String> discoverSources(Path sourceRoot) throws IOException {
        if (!Files.isDirectory(sourceRoot)) {
            return List.of();
        }
        List<String> files = new java.util.ArrayList<>();
        try (Stream<Path> walk = Files.walk(sourceRoot)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".ba"))
                    .forEach(p ->
                            files.add(
                                    sourceRoot
                                            .relativize(p)
                                            .toString()
                                            .replace(p.getFileSystem().getSeparator(), "/")));
        }
        java.util.Collections.sort(files);
        return files;
    }

    /**
     * The root seen from the jar's directory, for the modules the jar doesn't hold, compiled when
     * Babble is on the class path: "." when the jar is next to the main script, as by default. None
     * when there is no relative path between them.
     */
    private static String relativeRoot(Path root, Path jar) throws IOException {
        Path directory = jar.toAbsolutePath().normalize().getParent();
        if (directory == null) {
            return null;
        }
        Files.createDirectories(directory);
        try {
            String relative =
                    directory
                            .toRealPath()
                            .relativize(root.toRealPath())
                            .toString()
                            .replace(directory.getFileSystem().getSeparator(), "/");
            return relative.isEmpty() ? "." : relative;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void write(Path jar, ProgramIndex index, Map<String, byte[]> files)
            throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, Launcher.class.getName());
        manifest.getMainAttributes().put(new Attributes.Name("Created-By"), "babblec");
        if (index.jdkFeature() > 0) {
            manifest.getMainAttributes()
                    .putValue("Build-Jdk-Spec", Integer.toString(index.jdkFeature()));
        }
        if (jar.toAbsolutePath().getParent() != null) {
            Files.createDirectories(jar.toAbsolutePath().getParent());
        }
        try (OutputStream file = Files.newOutputStream(jar);
                JarOutputStream out = new JarOutputStream(file)) {
            JarEntry manifestEntry = entry(JarFile.MANIFEST_NAME);
            out.putNextEntry(manifestEntry);
            manifest.write(out);
            out.closeEntry();
            out.putNextEntry(entry(ProgramIndex.RESOURCE));
            Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
            index.write(writer);
            writer.flush();
            out.closeEntry();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                out.putNextEntry(entry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
    }

    private static JarEntry entry(String name) {
        JarEntry entry = new JarEntry(name);
        entry.setTime(ENTRY_TIME);
        return entry;
    }

    /**
     * Whether a class is part of what a compiled JVM program needs to run (§3,
     * RuntimeBoundaryTestCase).
     */
    static boolean isRuntimeClass(String internalName) {
        return internalName.startsWith("org/babblelang/runtime/jvm/")
                || internalName.startsWith("org/babblelang/runtime/tensor/")
                || internalName.startsWith("org/babblelang/common/")
                || internalName.startsWith("org/babblelang/effects/");
    }

    /**
     * The JVM runtime's class files, from wherever this Babble's classes are: a jar, or a
     * directory.
     */
    static Map<String, byte[]> runtimeClasses() throws IOException {
        Path location;
        try {
            location =
                    Path.of(
                            Launcher.class
                                    .getProtectionDomain()
                                    .getCodeSource()
                                    .getLocation()
                                    .toURI());
        } catch (URISyntaxException | NullPointerException e) {
            throw new IOException("Cannot find the Babble runtime's classes", e);
        }
        Map<String, byte[]> classes = new TreeMap<>();
        if (Files.isDirectory(location)) {
            try (Stream<Path> paths = Files.walk(location)) {
                for (Path path : (Iterable<Path>) paths::iterator) {
                    String name =
                            location.relativize(path)
                                    .toString()
                                    .replace(path.getFileSystem().getSeparator(), "/");
                    if (name.endsWith(".class") && isRuntimeClass(name)) {
                        classes.put(name, Files.readAllBytes(path));
                    }
                }
            }
        } else {
            try (JarFile babble = new JarFile(location.toFile())) {
                Enumeration<JarEntry> entries = babble.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    if (entry.getName().endsWith(".class") && isRuntimeClass(entry.getName())) {
                        classes.put(entry.getName(), babble.getInputStream(entry).readAllBytes());
                    }
                }
            }
        }
        if (!classes.containsKey(Launcher.class.getName().replace('.', '/') + ".class")) {
            throw new IOException("The Babble runtime's classes are not in " + location);
        }
        return classes;
    }
}
