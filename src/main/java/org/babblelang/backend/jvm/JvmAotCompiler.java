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
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * JVM ahead-of-time compiler ({@code babblec -target jvm}): compiles a Babble program into a
 * reproducible executable jar containing the compiled module classes, their {@link ProgramIndex}, a
 * tree-shaken copy of the JVM runtime ({@code org/babblelang/runtime/jvm/**} and {@code
 * org/babblelang/common/**}), and a manifest naming {@link Launcher}
 * (docs/design/bip006_module-sources-and-aot.md §5).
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
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.setContext(context);
        engine.put(BabbleScriptEngine.MODE, "compile");
        if (optLevel != null) {
            engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        }
        if (searchPath != null && !searchPath.isEmpty()) {
            engine.put(BabbleScriptEngine.MODULE_PATH, searchPath);
        }
        if (allowStdOverride != null) {
            engine.put(BabbleScriptEngine.ALLOW_STD_OVERRIDE, allowStdOverride);
        }
        FileModuleSource source = FileModuleSource.rooted(root);
        List<BabbleScriptEngine.ProgramModule> modules =
                engine.compileProgram(source, main.toAbsolutePath().normalize().toString());

        Map<String, ProgramIndex.Entry> entries = new LinkedHashMap<>();
        Map<String, byte[]> programFiles = new TreeMap<>();
        boolean hasDynamicImport = false;
        boolean hasJavaImport = false;
        Set<String> usedImplicits = new TreeSet<>();
        for (BabbleScriptEngine.ProgramModule module : modules) {
            CompiledBabbleScript script = module.script();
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
            CompiledBabbleScript.AotUsage usage = script.aotUsage();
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
        if (!debug) {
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
                        implicitsClass);
        Map<String, byte[]> files = new TreeMap<>(programFiles);
        files.putAll(runtime);
        write(jar, index, files);
        return index;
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
                || internalName.startsWith("org/babblelang/common/");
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
