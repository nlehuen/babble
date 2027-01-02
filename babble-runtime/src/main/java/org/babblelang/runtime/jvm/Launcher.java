package org.babblelang.runtime.jvm;

import java.io.InputStream;
import java.io.PrintWriter;
import java.io.Writer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.DebugIndex;
import org.babblelang.common.LogicalPaths;
import org.babblelang.common.SourceSpan;

/**
 * The main class of a program {@code babblec} compiled into a jar (BIP006 §5.3): it runs the main
 * module the jar's {@link ProgramIndex} names, with the program's arguments in {@code args}, as
 * {@code java -jar babble.jar script.ba} would, but with nothing to parse, analyse or compile. It
 * exits with status 1 when the program fails, the message on standard error.
 *
 * <p>A module the jar doesn't hold, imported dynamically, is compiled from the program's root by a
 * {@link ModuleCompiler} when Babble is on the class path ({@code java -cp app.jar:babble.jar
 * org.babblelang.runtime.jvm.Launcher}); the root is the system property {@value #ROOT}, else the
 * one the index gives relative to the jar's directory, else the working directory.
 */
public final class Launcher {
    static final int FAILED = 1;

    /**
     * The system property naming the program's root, where modules the jar doesn't hold are
     * compiled from.
     */
    public static final String ROOT = "babble.root";

    private final ProgramIndex index;

    /** The directory of the jar (or class directory) the index is in, if known. */
    private final Path location;

    private final ClassLoader classLoader;
    private final JarModules modules;
    private final Namespace implicits;
    private final Writer out;
    private PrintWriter errOut =
            new PrintWriter(System.err, true, java.nio.charset.StandardCharsets.UTF_8);
    private final Object args;

    Launcher(ProgramIndex index, Path location, Writer out, List<String> args) {
        this(index, location, Launcher.class.getClassLoader(), out, args);
    }

    Launcher(
            ProgramIndex index,
            Path location,
            ClassLoader classLoader,
            Writer out,
            List<String> args) {
        this.index = index;
        this.location = location;
        this.classLoader = classLoader != null ? classLoader : Launcher.class.getClassLoader();
        this.modules = new JarModules();
        this.implicits = createImplicits(index.implicitsClass(), this.classLoader);
        this.out = out;
        this.args = new ArrayList<>(args);
    }

    /**
     * Opens a compiled Babble module registry from all {@value ProgramIndex#RESOURCE} indices
     * visible to {@code loader} ({@code BIP055}).
     */
    public static Launcher open(ClassLoader loader, Writer out, List<String> args)
            throws java.io.IOException {
        ClassLoader effective = loader != null ? loader : Launcher.class.getClassLoader();
        java.util.Enumeration<URL> resources = effective.getResources(ProgramIndex.RESOURCE);
        if (!resources.hasMoreElements()) {
            throw new java.io.IOException(
                    "Not a compiled Babble program or library, no " + ProgramIndex.RESOURCE);
        }
        String main = null;
        String root = null;
        String implicitsClass = null;
        int jdkFeature = 0;
        Path location = null;
        Map<String, ProgramIndex.Entry> merged = new java.util.LinkedHashMap<>();
        while (resources.hasMoreElements()) {
            URL url = resources.nextElement();
            if (location == null) {
                location = locationOf(url);
            }
            ProgramIndex part;
            try (InputStream in = url.openStream()) {
                part = ProgramIndex.read(in);
            }
            if (main == null && part.main() != null) {
                main = part.main();
            }
            if (root == null && part.root() != null) {
                root = part.root();
            }
            if (implicitsClass == null && part.implicitsClass() != null) {
                implicitsClass = part.implicitsClass();
            }
            if (jdkFeature == 0 && part.jdkFeature() > 0) {
                jdkFeature = part.jdkFeature();
            }
            for (Map.Entry<String, ProgramIndex.Entry> e : part.modules().entrySet()) {
                merged.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        ProgramIndex combined = new ProgramIndex(main, root, merged, implicitsClass, jdkFeature);
        return new Launcher(
                combined,
                location,
                effective,
                out != null
                        ? out
                        : new PrintWriter(
                                System.out, true, java.nio.charset.StandardCharsets.UTF_8),
                args != null ? args : List.of());
    }

    /** Loads and initializes a pre-compiled Babble module by logical name from this launcher. */
    public Module loadModule(String name) {
        Thread current = Thread.currentThread();
        ClassLoader prev = current.getContextClassLoader();
        boolean switched = classLoader != prev;
        if (switched) {
            current.setContextClassLoader(classLoader);
        }
        try {
            Namespace root = newRoot();
            ScriptRuntime rt = new ScriptRuntime(root, out, modules);
            return ScriptRuntime.with(rt, () -> modules.load(name, null, rt));
        } finally {
            if (switched) {
                current.setContextClassLoader(prev);
            }
        }
    }

    /** Returns the merged {@link ProgramIndex} backing this launcher. */
    public ProgramIndex index() {
        return index;
    }

    private static Namespace createImplicits(String className, ClassLoader loader) {
        String target = className != null ? className : "org.babblelang.runtime.jvm.Implicits";
        try {
            Class<?> cls = Class.forName(target, true, loader);
            MethodHandle create =
                    MethodHandles.lookup()
                            .findStatic(cls, "create", MethodType.methodType(Namespace.class));
            return (Namespace) create.invokeExact();
        } catch (Throwable t) {
            throw new IllegalStateException("Cannot initialize implicits from " + target, t);
        }
    }

    public static void main(String[] args) {
        PrintWriter out =
                new PrintWriter(System.out, false, java.nio.charset.StandardCharsets.UTF_8);
        PrintWriter err =
                new PrintWriter(System.err, true, java.nio.charset.StandardCharsets.UTF_8);
        int status = launch(args, out, err);
        if (status != 0) {
            // Not on success: threads the program started may still be working.
            System.exit(status);
        }
    }

    /** Runs the program, and returns the exit status. */
    static int launch(String[] args, PrintWriter out, PrintWriter err) {
        URL resource = Launcher.class.getClassLoader().getResource(ProgramIndex.RESOURCE);
        if (resource == null) {
            err.println("Error: not a compiled Babble program, no " + ProgramIndex.RESOURCE);
            return FAILED;
        }
        ProgramIndex index;
        try (InputStream in = resource.openStream()) {
            index = ProgramIndex.read(in);
        } catch (java.io.IOException e) {
            err.println("Error: " + e.getMessage());
            return FAILED;
        }
        return new Launcher(index, locationOf(resource), out, Arrays.asList(args)).run(err);
    }

    /**
     * The directory holding the jar the index is in: {@code
     * jar:file:/a/app.jar!/babble/modules.index} gives {@code /a}. For a class directory, the
     * directory holding it. Null if not a file.
     */
    static Path locationOf(URL resource) {
        try {
            if (resource.getProtocol().equals("jar")) {
                String path = resource.getPath();
                int separator = path.indexOf("!/");
                return separator < 0
                        ? null
                        : Path.of(new URI(path.substring(0, separator))).getParent();
            }
            if (resource.getProtocol().equals("file")) {
                Path classes = Path.of(resource.toURI()).getParent().getParent();
                return classes.getParent();
            }
        } catch (Exception e) {
            // Somewhere else: no location.
        }
        return null;
    }

    /** Where modules the jar doesn't hold are compiled from. */
    Path root() {
        String property = System.getProperty(ROOT);
        if (property != null && !property.isEmpty()) {
            return Path.of(property).toAbsolutePath().normalize();
        }
        if (location != null && index.root() != null) {
            return location.resolve(index.root()).normalize();
        }
        return Path.of("").toAbsolutePath();
    }

    /** Warns when the running JDK major version differs from the jar's compile-time JDK. */
    void warnOnJdkMismatch(int runningJdkFeature) {
        if (index.jdkFeature() > 0 && index.jdkFeature() != runningJdkFeature) {
            this.errOut.println(
                    "Warning: jar was compiled with JDK "
                            + index.jdkFeature()
                            + ", running on JDK "
                            + runningJdkFeature);
        }
    }

    int run(PrintWriter err) {
        this.errOut =
                err != null
                        ? err
                        : new PrintWriter(
                                System.err, true, java.nio.charset.StandardCharsets.UTF_8);
        if (index.main() == null) {
            this.errOut.println("Error: " + ProgramIndex.RESOURCE + " names no main module");
            return FAILED;
        }
        ProgramIndex.Entry main = index.modules().get(index.main());
        if (main == null) {
            this.errOut.println(
                    "Error: "
                            + ProgramIndex.RESOURCE
                            + " names unknown main module: "
                            + index.main());
            return FAILED;
        }
        warnOnJdkMismatch(Runtime.version().feature());
        try {
            Namespace root = newRoot();
            runModule(loadClass(main), new ScriptRuntime(root, out, modules), root);
            return 0;
        } catch (StackOverflowError e) {
            flush();
            reportFailure(e, main.displayName(), this.errOut);
        } catch (Throwable t) {
            flush();
            reportFailure(t, main.displayName(), this.errOut);
        } finally {
            flush();
        }
        return FAILED;
    }

    private void reportFailure(Throwable t, String mainDisplayName, PrintWriter err) {
        String diagProp =
                System.getProperty("babble.diagnostics", "rich").trim().toLowerCase(Locale.ROOT);
        BabbleStackTrace.Mode traceMode = BabbleStackTrace.resolveMode();
        String message = RuntimeDiagnosticFormat.extractMessage(t);
        SourceSpan span =
                BabbleStackTrace.extractInnermostSpan(
                        t, mainDisplayName, 0, this::programSourceName, this::debugIndexForClass);
        List<BabbleFrame> frames =
                traceMode == BabbleStackTrace.Mode.NONE
                        ? List.of()
                        : BabbleStackTrace.extractFrames(
                                t, this::programSourceName, this::debugIndexForClass);

        if ("plain".equals(diagProp)) {
            err.println(RuntimeDiagnosticFormat.formatPlain(message, span));
            if (!frames.isEmpty()) {
                err.println(BabbleStackTrace.formatFrames(frames, true));
            }
            if (traceMode == BabbleStackTrace.Mode.FULL) {
                err.println(BabbleStackTrace.formatRawJvmStack(t));
            }
            return;
        }
        String code = RuntimeDiagnosticFormat.classifyCode(t);
        String label = RuntimeDiagnosticFormat.classifyLabel(code);
        if ("json".equals(diagProp)) {
            err.println(RuntimeDiagnosticFormat.formatJson(code, message, span, label, frames));
            return;
        }
        String sourceText = loadSourceText(span);
        boolean ansi = useAnsiColor();
        err.println(
                RuntimeDiagnosticFormat.formatRich(
                        code, message, span, label, sourceText, frames, ansi, true));
        if (traceMode == BabbleStackTrace.Mode.FULL) {
            err.println(BabbleStackTrace.formatRawJvmStack(t));
        }
    }

    private DebugIndex debugIndexForClass(String className) {
        return DebugIndex.loadForClassName(className, classLoader);
    }

    private String loadSourceText(SourceSpan span) {
        if (span == null || span.sourceName() == null || !span.hasLocation()) {
            return null;
        }
        try {
            Path candidate = root().resolve(span.sourceName()).normalize();
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate);
            }
        } catch (Exception ignored) {
            // Source file not present on disk for standalone jar: render without excerpt.
        }
        return null;
    }

    private static boolean useAnsiColor() {
        String prop = System.getProperty("babble.color", "auto").trim().toLowerCase(Locale.ROOT);
        if ("always".equals(prop)) {
            return true;
        }
        if ("never".equals(prop)) {
            return false;
        }
        String noColor = System.getenv("NO_COLOR");
        if (noColor != null && !noColor.isEmpty()) {
            return false;
        }
        return isTerminal();
    }

    /** Whether standard I/O is attached to an interactive terminal. */
    @SuppressWarnings("SystemConsoleNull")
    public static boolean isTerminal() {
        java.io.Console console = System.console();
        return console != null && console.isTerminal();
    }

    private void flush() {
        try {
            out.flush();
        } catch (java.io.IOException e) {
            // Nothing more can be done about output that cannot be written.
        }
    }

    /**
     * A module's root namespace: the built-ins, the output, and {@code args}, as the engine gives a
     * script's bindings.
     */
    private Namespace newRoot() {
        Namespace output = implicits.enter();
        output.define("STDOUT", true)
                .set(out == null || out instanceof PrintWriter ? out : new PrintWriter(out));
        output.define("STDERR", true).set(errOut);
        output.define("args", false).set(args);
        return output.enter();
    }

    private Class<?> loadClass(ProgramIndex.Entry entry) throws ClassNotFoundException {
        return Class.forName(entry.className(), true, classLoader);
    }

    private static void runModule(Class<?> script, ScriptRuntime runtime, Namespace root)
            throws Throwable {
        MethodHandle run =
                MethodHandles.privateLookupIn(script, MethodHandles.lookup())
                        .findStatic(
                                script,
                                "run",
                                MethodType.methodType(
                                        Object.class, ScriptRuntime.class, Namespace.class));
        Object ignored = ScriptRuntime.with(runtime, () -> (Object) run.invokeExact(runtime, root));
    }

    private String programSourceName(String className) {
        for (ProgramIndex.Entry entry : index.modules().values()) {
            if (isClassOf(className, entry.className())) {
                return entry.displayName();
            }
        }
        for (Map.Entry<String, String> compiled : modules.compiledClasses.entrySet()) {
            if (isClassOf(className, compiled.getKey())) {
                return compiled.getValue();
            }
        }
        return null;
    }

    private static boolean isClassOf(String className, String scriptClass) {
        if (className.equals(scriptClass) || className.startsWith(scriptClass + "$")) {
            return true;
        }
        if ((scriptClass.startsWith("babble.")
                        || scriptClass.startsWith("org.babblelang.generated.script_"))
                && !scriptClass.contains("$ba")) {
            int scriptDot = scriptClass.lastIndexOf('.');
            int clsDot = className.lastIndexOf('.');
            if (scriptDot > 0 && scriptDot == clsDot) {
                return className.regionMatches(0, scriptClass, 0, scriptDot);
            }
        }
        return false;
    }

    /**
     * The program's modules: found in the index, by the path rules the program was compiled with,
     * and loaded once each. Its own static imports are all there; a dynamic import of a module it
     * doesn't import statically isn't, and is compiled when a {@link ModuleCompiler} is on the
     * class path.
     */
    private final class JarModules implements Modules {
        private final Map<String, Module> loaded = new HashMap<>();
        private final Map<String, String> keysByName = new ConcurrentHashMap<>();

        /** The script classes of the modules compiled while running, mapped to display names. */
        final Map<String, String> compiledClasses = new ConcurrentHashMap<>();

        private final Map<Class<?>, BabbleClass> compiledClassInstances = new ConcurrentHashMap<>();

        private ModuleCompiler compiler;
        private boolean compilerLookedUp;

        JarModules() {
            for (ProgramIndex.Entry entry : index.modules().values()) {
                keysByName.put(entry.displayName(), entry.key());
            }
        }

        @Override
        public void registerCompiledClass(Class<?> jvmClass, BabbleClass bc) {
            compiledClassInstances.put(jvmClass, bc);
        }

        @Override
        public BabbleClass compiledClass(Class<?> jvmClass) {
            return compiledClassInstances.get(jvmClass);
        }

        @Override
        public Module load(String name, String importer, ScriptRuntime rt) {
            if (Module.isStdWithBaExtension(name)) {
                String stripped = name.substring(0, name.length() - Module.EXTENSION.length());
                throw new BabbleException(
                        "Use import(\""
                                + stripped
                                + "\") without the .ba suffix for standard library modules");
            }
            String key;
            if (Module.isStdPath(name)) {
                String bundled = keysByName.get(name);
                key = bundled != null ? bundled : name;
            } else if (importer != null
                    && (Module.isStdPath(importer) || importer.startsWith(Module.STD_PREFIX))) {
                String resolved = LogicalPaths.resolve(name, importer);
                String bundled = resolved != null ? keysByName.get(resolved) : null;
                key = bundled != null ? bundled : resolved;
            } else {
                String importerKey = importer != null ? keysByName.get(importer) : null;
                key = LogicalPaths.resolve(name, importerKey);
                if (key == null || !index.modules().containsKey(key)) {
                    String direct = LogicalPaths.normalize(name);
                    if (direct != null) {
                        String byName = keysByName.get(direct);
                        if (byName != null) {
                            key = byName;
                        } else if (index.modules().containsKey(direct)) {
                            key = direct;
                        }
                    }
                }
            }
            if (key == null) {
                throw new BabbleException("Cannot import " + name + ": no such module");
            }
            synchronized (loaded) {
                Module module = loaded.get(key);
                if (module != null) {
                    return module;
                }
                ProgramIndex.Entry entry = index.modules().get(key);
                Class<?> script;
                if (entry != null) {
                    try {
                        script = loadClass(entry);
                    } catch (ClassNotFoundException e) {
                        throw new BabbleException("Cannot import " + name + ": " + e);
                    }
                } else {
                    ModuleCompiler.Compiled compiled = compile(name, key);
                    entry =
                            new ProgramIndex.Entry(
                                    compiled.key(),
                                    compiled.displayName(),
                                    compiled.script().getName(),
                                    compiled.exports());
                    script = compiled.script();
                    keysByName.put(entry.displayName(), entry.key());
                    compiledClasses.put(entry.className(), entry.displayName());
                }
                Namespace root = newRoot();
                module = new Module(entry.displayName(), root, entry.exports());
                loaded.put(key, module);
                loaded.put(entry.key(), module);
                try {
                    runModule(script, new ScriptRuntime(root, out, this), root);
                } catch (RuntimeException | Error e) {
                    loaded.remove(key);
                    loaded.remove(entry.key());
                    throw e;
                } catch (Throwable t) {
                    loaded.remove(key);
                    loaded.remove(entry.key());
                    throw new BabbleException("Cannot import " + name + ": " + t);
                }
                return module;
            }
        }

        private ModuleCompiler.Compiled compile(String name, String key) {
            if (!compilerLookedUp) {
                compilerLookedUp = true;
                compiler =
                        ServiceLoader.load(ModuleCompiler.class, Launcher.class.getClassLoader())
                                .findFirst()
                                .orElse(null);
            }
            if (compiler == null) {
                throw new BabbleException(
                        "Cannot import "
                                + name
                                + ": a compiled program only has the modules it imports statically");
            }
            try {
                return compiler.compile(root(), key);
            } catch (BabbleException e) {
                throw new BabbleException("Cannot import " + name + ": " + e.getMessage());
            }
        }
    }
}
