package org.babblelang.engine;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.Writer;
import java.nio.file.NoSuchFileException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import javax.script.*;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.babblelang.analysis.AnalysisException;
import org.babblelang.analysis.AnalysisSession;
import org.babblelang.analysis.BlockScopes;
import org.babblelang.analysis.HostEffects;
import org.babblelang.analysis.ModuleInterface;
import org.babblelang.analysis.ModuleLoader;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.CompiledJvmScript;
import org.babblelang.compiler.JvmScriptBackend;
import org.babblelang.engine.impl.BabbleCompiledScript;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Implicits;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.Modules;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.jvm.ScriptRuntime;

public class BabbleScriptEngine extends AbstractScriptEngine implements Compilable {
    /**
     * The name of the system property, and of the engine attribute, that selects the {@link Mode}.
     * The attribute wins: {@code engine.put(MODE, "compile")}.
     */
    public static final String MODE = "babble.mode";

    /** How a script is run: by the tree-walking interpreter, or as JVM bytecode. */
    public enum Mode {
        INTERPRET,
        COMPILE,
        BABBLEBABBLE;

        static Mode parse(Object value) {
            if (value instanceof Mode mode) {
                return mode;
            }
            try {
                return valueOf(String.valueOf(value).trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new BabbleException(
                        "Unknown "
                                + MODE
                                + ": "
                                + value
                                + " (expected interpret, compile, or babblebabble)");
            }
        }
    }

    static {
        org.babblelang.runtime.jvm.PlatformRuntime.setInterruptErrorFactory(
                ExecutionInterruptedError::new);
    }

    /**
     * {@code import} takes a name with this extension for a Babble file, any other for a Java
     * package.
     */
    public static final String MODULE_EXTENSION = Module.EXTENSION;

    /**
     * The name of the engine attribute holding the {@link ModuleSource} imports read modules from.
     * Without it, modules are files ({@link FileModuleSource}).
     */
    public static final String MODULE_SOURCE = "babble.moduleSource";

    /**
     * Engine attribute (or system property {@code -Dbabble.path}) configuring {@code babble.path}
     * ({@code -I}) search roots for {@code std/...} overrides and non-relative {@code .ba}
     * libraries ({@code BIP051-D5}, {@code BIP051-D14}). Accepts {@code List<ModuleSource>}, {@code
     * List<java.nio.file.Path>}, or a {@code File.pathSeparator}-delimited {@code String}.
     */
    public static final String MODULE_PATH = "babble.path";

    /**
     * Engine attribute (or system property {@code -Dbabble.std.allowOverride}) controlling whether
     * {@code babble.path} roots may override embedded {@code std/...} modules ({@code true} by
     * default; set to {@code false} for {@code --no-std-override}, {@code BIP051-D5}).
     */
    public static final String ALLOW_STD_OVERRIDE = "babble.std.allowOverride";

    /**
     * Engine attribute (or system property {@code -Dbabble.std.cache}) controlling whether
     * immutable embedded {@code std/...} modules may be shared across engines via {@link
     * EmbeddedStdCache} ({@code true} by default).
     */
    public static final String STD_CACHE = "babble.std.cache";

    /**
     * Engine attribute holding an optional target {@link ClassLoader} for resolving Java classes
     * and bytecode effects during analysis and compilation ({@code BIP055}).
     */
    public static final String CLASS_LOADER = "babble.classLoader";

    private static final String DEFAULT_SOURCE_NAME = "<input>";

    private static final BaseErrorListener FAIL_ON_LEXICAL_ERROR =
            new BaseErrorListener() {
                @Override
                public void syntaxError(
                        Recognizer<?, ?> recognizer,
                        Object offendingSymbol,
                        int line,
                        int charPositionInLine,
                        String msg,
                        RecognitionException e) {
                    throw new ParseFailure(
                            "Lexical error at line " + line + ":" + charPositionInLine + ": " + msg,
                            line,
                            charPositionInLine + 1,
                            true,
                            false,
                            SyntaxDiagnostics.lexicalDiagnostic(
                                    line, charPositionInLine, msg, false));
                }
            };

    private final BabbleScriptEngineFactory factory;
    private final Namespace implicits;

    /**
     * A compiled module, as the cache keeps it (BIP005 §9): for the source and mode it was compiled
     * with, and the versions of every module its analysis read, its own included. It is stale when
     * one of them changed.
     */
    private record CompiledModule(
            ModuleSource source,
            Mode mode,
            int optLevel,
            Map<ModuleId, String> versions,
            BabbleScript script,
            ModuleInterface moduleInterface) {}

    /** A module whose analysis is under way: a module importing it back, in a cycle, gets this. */
    private record InProgress(ModuleInterface moduleInterface, String version) {}

    /** Guards the module cache and the analyses in progress: modules compile one at a time. */
    private final Object moduleLock = new Object();

    /** By module key. */
    private final Map<String, CompiledModule> moduleCache = new HashMap<>();

    private final Map<String, InProgress> inProgress = new HashMap<>();

    /**
     * The identity of each module compiled, by the source name it was compiled with: what an import
     * inside it, which only knows its file's source name, is resolved from.
     */
    private final Map<String, ModuleId> compiledAs = new HashMap<>();

    private boolean allowAxioms = true;
    private boolean allowTopLevelIO = true;
    private boolean bytecodeEffectAnalysis = true;
    private final HostEffects.Registry hostRegistrations = new HostEffects.Registry();
    private org.babblelang.analysis.BuiltinAxioms builtinAxioms =
            org.babblelang.analysis.BuiltinAxioms.standard();

    BabbleScriptEngine(BabbleScriptEngineFactory factory) {
        super();
        this.factory = factory;

        implicits = Implicits.create();
    }

    public Namespace getImplicits() {
        return implicits;
    }

    /**
     * Configures the {@link org.babblelang.analysis.BuiltinAxioms} consulted during analysis and
     * compilation (defaults to {@link org.babblelang.analysis.BuiltinAxioms#standard()}).
     */
    public BabbleScriptEngine setBuiltinAxioms(org.babblelang.analysis.BuiltinAxioms axioms) {
        org.babblelang.analysis.BuiltinAxioms next =
                axioms != null ? axioms : org.babblelang.analysis.BuiltinAxioms.standard();
        synchronized (moduleLock) {
            if (this.builtinAxioms != next) {
                this.builtinAxioms = next;
                this.moduleCache.clear();
            }
        }
        return this;
    }

    public org.babblelang.analysis.BuiltinAxioms builtinAxioms() {
        synchronized (moduleLock) {
            return builtinAxioms;
        }
    }

    /**
     * Controls whether script-level {@code axiom} and {@code impure} Java target declarations are
     * accepted during type checking (default {@code true}).
     */
    public BabbleScriptEngine allowAxioms(boolean allow) {
        synchronized (moduleLock) {
            if (this.allowAxioms != allow) {
                this.allowAxioms = allow;
                this.moduleCache.clear();
            }
        }
        return this;
    }

    public boolean allowsAxioms() {
        synchronized (moduleLock) {
            return allowAxioms;
        }
    }

    /**
     * Controls whether top-level expressions and top-level {@code static} blocks may perform
     * non-hermetic ({@code io}) effects during script or module initialization (default {@code
     * true}). When {@code false}, the compiler rejects top-level {@code io}, dynamic {@code
     * import(...)}, and static-block {@code io} at compile time before execution.
     */
    public BabbleScriptEngine allowTopLevelIO(boolean allow) {
        synchronized (moduleLock) {
            if (this.allowTopLevelIO != allow) {
                this.allowTopLevelIO = allow;
                this.moduleCache.clear();
            }
        }
        return this;
    }

    public boolean allowsTopLevelIO() {
        synchronized (moduleLock) {
            return allowTopLevelIO;
        }
    }

    /**
     * Opt-in ASM bytecode static effect analysis for unannotated closed Java helper methods ({@code
     * BIP007-I3}, default {@code false}).
     */
    public BabbleScriptEngine enableBytecodeEffectAnalysis(boolean enable) {
        synchronized (moduleLock) {
            if (this.bytecodeEffectAnalysis != enable) {
                this.bytecodeEffectAnalysis = enable;
                this.moduleCache.clear();
            }
        }
        return this;
    }

    public boolean isBytecodeEffectAnalysisEnabled() {
        synchronized (moduleLock) {
            return bytecodeEffectAnalysis;
        }
    }

    /**
     * Registers a per-engine effect assumption for all methods and constructors of {@code target}.
     */
    public BabbleScriptEngine assumeEffects(
            Class<?> target, org.babblelang.effects.Effect... effects) {
        Objects.requireNonNull(target, "target");
        synchronized (moduleLock) {
            hostRegistrations.assumeClass(target, effects);
            moduleCache.clear();
        }
        return this;
    }

    /**
     * Registers a per-engine effect assumption for all overloads of {@code methodName} on {@code
     * owner}.
     */
    public BabbleScriptEngine assumeEffects(
            Class<?> owner, String methodName, org.babblelang.effects.Effect... effects) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(methodName, "methodName");
        if (!HostEffects.hasMethodNamed(owner, methodName)) {
            throw new IllegalArgumentException(
                    "No such method: " + methodName + " on " + owner.getName());
        }
        synchronized (moduleLock) {
            hostRegistrations.assumeMethod(owner, methodName, effects);
            moduleCache.clear();
        }
        return this;
    }

    /** Registers a per-engine effect assumption for constructors of {@code target} only. */
    public BabbleScriptEngine assumeConstructorEffects(
            Class<?> target, org.babblelang.effects.Effect... effects) {
        Objects.requireNonNull(target, "target");
        synchronized (moduleLock) {
            hostRegistrations.assumeConstructor(target, effects);
            moduleCache.clear();
        }
        return this;
    }

    /** Marks {@code target} (all constructors and methods) as {@code io} on this engine. */
    public BabbleScriptEngine markIO(Class<?> target) {
        Objects.requireNonNull(target, "target");
        synchronized (moduleLock) {
            hostRegistrations.markIO(target);
            moduleCache.clear();
        }
        return this;
    }

    /** Marks one or more named methods on {@code owner} as {@code io} on this engine. */
    public BabbleScriptEngine markIO(Class<?> owner, String... methodNames) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(methodNames, "methodNames");
        if (methodNames.length == 0) {
            throw new IllegalArgumentException("Expected at least one method name");
        }
        for (String name : methodNames) {
            Objects.requireNonNull(name, "methodName");
            if (!HostEffects.hasMethodNamed(owner, name)) {
                throw new IllegalArgumentException(
                        "No such method: " + name + " on " + owner.getName());
            }
        }
        synchronized (moduleLock) {
            for (String name : methodNames) {
                hostRegistrations.markIO(owner, name);
            }
            moduleCache.clear();
        }
        return this;
    }

    HostEffects hostEffects() {
        synchronized (moduleLock) {
            return hostRegistrations.toHostEffects(
                    allowAxioms, allowTopLevelIO, bytecodeEffectAnalysis, builtinAxioms);
        }
    }

    /**
     * The mode {@link #compile} uses: the {@link #MODE} engine attribute, else the system property,
     * else {@link Mode#COMPILE}. The interpreter is kept as the reference implementation the test
     * suite checks the compiler against.
     */
    public Mode getMode() {
        Object mode = get(MODE);
        if (mode == null) {
            mode = System.getProperty(MODE);
        }
        return mode == null ? Mode.COMPILE : Mode.parse(mode);
    }

    /**
     * Builds the namespaces of one eval: the engine's implicits, then a namespace binding {@code
     * STDOUT} to the context's writer, then the script root, which holds the ENGINE_SCOPE bindings
     * and the script's own top-level definitions.
     */
    public ScriptRuntime createRuntime(ScriptContext context) {
        return createRuntime(context, newModules(context));
    }

    private ScriptRuntime createRuntime(ScriptContext context, Modules modules) {
        Namespace root =
                Implicits.withOutput(implicits, context.getWriter(), context.getErrorWriter())
                        .enter();

        // TODO: handle ScriptContext.GLOBAL_SCOPE
        for (Map.Entry<String, Object> binding :
                context.getBindings(ScriptContext.ENGINE_SCOPE).entrySet()) {
            root.define(binding.getKey(), true).set(binding.getValue());
        }
        return new ScriptRuntime(root, context.getWriter(), modules);
    }

    /**
     * Runtime for an imported module: engine bindings (such as {@code args}) sit in a parent
     * namespace so a module's own top-level definitions (e.g. {@code std/sys}'s {@code export def
     * args}) shadow them cleanly without colliding ({@code BIP051-I5}).
     */
    private ScriptRuntime createModuleRuntime(ScriptContext context, Modules modules) {
        Namespace env =
                Implicits.withOutput(implicits, context.getWriter(), context.getErrorWriter())
                        .enter();
        boolean hasArgs = false;
        for (Map.Entry<String, Object> binding :
                context.getBindings(ScriptContext.ENGINE_SCOPE).entrySet()) {
            if ("args".equals(binding.getKey())) {
                hasArgs = true;
            }
            env.define(binding.getKey(), true).set(binding.getValue());
        }
        if (!hasArgs) {
            env.define("args", false)
                    .set(
                            org.babblelang.runtime.jvm.natives.java.JavaObject.of(
                                    new java.util.ArrayList<>()));
        }
        return new ScriptRuntime(env.enter(), context.getWriter(), modules);
    }

    /**
     * The modules of one eval, or of one interactive session: each module is loaded at most once,
     * compiled through the engine's cache, and run on a runtime of its own under the same context.
     */
    Modules newModules(ScriptContext context) {
        return new EvalModules(context);
    }

    /** Where imported modules come from: the {@link #MODULE_SOURCE} attribute, else files. */
    public ModuleSource getModuleSource() {
        Object source = get(MODULE_SOURCE);
        if (source == null) {
            return FileModuleSource.INSTANCE;
        }
        if (source instanceof ModuleSource moduleSource) {
            return moduleSource;
        }
        throw new BabbleException(MODULE_SOURCE + " is not a ModuleSource: " + source);
    }

    /** Configured {@code babble.path} search roots from {@link #MODULE_PATH} or system property. */
    public List<ModuleSource> getModuleSearchPath() {
        Object attr = get(MODULE_PATH);
        if (attr == null) {
            return StdModuleSource.parseSearchPath(System.getProperty(MODULE_PATH));
        }
        if (attr instanceof String s) {
            return StdModuleSource.parseSearchPath(s);
        }
        if (attr instanceof List<?> list) {
            List<ModuleSource> out = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item instanceof ModuleSource ms) {
                    out.add(ms);
                } else if (item instanceof java.nio.file.Path p) {
                    try {
                        out.add(FileModuleSource.rooted(p));
                    } catch (IOException e) {
                        throw new BabbleException(
                                "Cannot use module search path " + p + ": " + e.getMessage());
                    }
                } else {
                    throw new BabbleException(
                            MODULE_PATH + " element is not a ModuleSource or Path: " + item);
                }
            }
            return List.copyOf(out);
        }
        throw new BabbleException(MODULE_PATH + " must be a String or List: " + attr);
    }

    /** Whether {@code babble.path} roots may override embedded {@code std/...} modules. */
    public boolean isStdOverrideAllowed() {
        Object attr = get(ALLOW_STD_OVERRIDE);
        if (attr instanceof Boolean b) {
            return b;
        }
        if (attr instanceof String s) {
            return !"false".equalsIgnoreCase(s.trim());
        }
        if (attr != null) {
            throw new BabbleException(ALLOW_STD_OVERRIDE + " must be a boolean: " + attr);
        }
        return !"false".equalsIgnoreCase(System.getProperty(ALLOW_STD_OVERRIDE));
    }

    /**
     * Wraps {@code base} in a target-aware {@link StdModuleSource} combining {@code base}, {@code
     * babble.path} search roots, and the embedded standard library ({@code BIP051-D4}, {@code
     * BIP051-D5}).
     */
    public ModuleSource getEffectiveModuleSource(
            ModuleSource base, org.babblelang.analysis.CompilationTarget target) {
        if (base instanceof StdModuleSource sms && sms.target() == target) {
            return sms;
        }
        return new StdModuleSource(base, getModuleSearchPath(), target, isStdOverrideAllowed());
    }

    private final class EvalModules implements Modules {
        private final ScriptContext context;

        /** The modules loaded so far, by key. */
        private final Map<String, Module> loaded = new HashMap<>();

        private final Map<Class<?>, org.babblelang.runtime.jvm.BabbleClass> compiledClassInstances =
                new java.util.concurrent.ConcurrentHashMap<>();

        private final Map<String, java.util.List<?>> interpretedEnumValues =
                new java.util.concurrent.ConcurrentHashMap<>();

        EvalModules(ScriptContext context) {
            this.context = context;
        }

        @Override
        public void registerCompiledClass(
                Class<?> jvmClass, org.babblelang.runtime.jvm.BabbleClass bc) {
            compiledClassInstances.put(jvmClass, bc);
        }

        @Override
        public org.babblelang.runtime.jvm.BabbleClass compiledClass(Class<?> jvmClass) {
            return compiledClassInstances.get(jvmClass);
        }

        @Override
        public void registerInterpretedEnum(String enumTypeId, java.util.List<?> values) {
            interpretedEnumValues.put(enumTypeId, values);
        }

        @Override
        public java.util.List<?> interpretedEnum(String enumTypeId) {
            return interpretedEnumValues.get(enumTypeId);
        }

        /**
         * {@code import("x.ba")}: a module runs once per eval, in the mode of the engine, with a
         * root of its own: every import of it gets the same module. The module is registered before
         * it runs, so modules may import each other; what such a cycle cannot do is read an export
         * before its definition ran.
         */
        @Override
        public Module load(String name, String importer, ScriptRuntime rt) {
            ModuleSource source =
                    getEffectiveModuleSource(
                            getModuleSource(), org.babblelang.analysis.CompilationTarget.JVM);
            ModuleId id = resolve(source, name, importerId(source, importer));
            synchronized (loaded) {
                Module module = loaded.get(id.key());
                if (module != null) {
                    return module;
                }
                try {
                    BabbleScript script = compiledModule(source, name, id, context).script();
                    ScriptRuntime runtime = createModuleRuntime(context, this);
                    module = new Module(id.displayName(), runtime.root(), script.exports());
                    loaded.put(id.key(), module);
                    try {
                        script.eval(runtime);
                    } catch (ScriptException | RuntimeException e) {
                        loaded.remove(id.key());
                        throw e;
                    }
                    return module;
                } catch (ScriptException e) {
                    // The message ends with the module's name and line: the importing script
                    // then adds its own, which reads as a trace.
                    throw new BabbleException(withoutClassName(e));
                }
            }
        }
    }

    private static String withoutClassName(ScriptException e) {
        String message = e.getMessage();
        String prefix = BabbleException.class.getName() + ": ";
        return message.startsWith(prefix) ? message.substring(prefix.length()) : message;
    }

    /** The module an import names, or a BabbleException saying why there is none. */
    private static ModuleId resolve(ModuleSource source, String name, ModuleId importer) {
        ModuleId id;
        try {
            id = source.resolve(name, importer);
        } catch (NoSuchFileException e) {
            throw new BabbleException("Cannot import " + name + ": no such file: " + e.getFile());
        } catch (IOException e) {
            throw new BabbleException("Cannot import " + name + ": " + e.getMessage());
        }
        if (id == null) {
            throw new BabbleException("Cannot import " + name + ": no such module");
        }
        return id;
    }

    /**
     * The identity of the module a source name is: a module this engine compiled under that name,
     * else what the source resolves the name to, from nowhere (the main script's file), else none.
     */
    private ModuleId importerId(ModuleSource source, String sourceName) {
        if (sourceName == null) {
            return null;
        }
        synchronized (moduleLock) {
            ModuleId compiled = compiledAs.get(sourceName);
            if (compiled != null) {
                return compiled;
            }
        }
        return source.identify(sourceName);
    }

    /** Whether shared process-wide caching of immutable embedded {@code std/...} modules is on. */
    boolean isStdCacheEnabled() {
        Object attr = get(STD_CACHE);
        if (attr instanceof Boolean b) {
            return b;
        }
        if (attr instanceof String s) {
            return !"false".equalsIgnoreCase(s.trim());
        }
        return !"false".equalsIgnoreCase(System.getProperty(STD_CACHE));
    }

    private boolean canUseSharedStdCache(ModuleSource source, ModuleId id) {
        if (!isStdCacheEnabled()) {
            return false;
        }
        if (!(source instanceof StdModuleSource sms)
                || !sms.usesDefaultEmbeddedStd()
                || !sms.hasNoStdOverrides()
                || sms.embeddedStdPathOf(id) == null) {
            return false;
        }
        if (get(BabbleCompiler.IR_OBSERVER) != null || BabbleCompiler.resolveDumpIr(this) != null) {
            return false;
        }
        String dumpAxioms = System.getProperty("babble.dumpAxioms");
        if (dumpAxioms != null && !dumpAxioms.isBlank()) {
            return false;
        }
        String dumpClasses = System.getProperty("babble.dumpClasses");
        if (dumpClasses != null && !dumpClasses.isBlank()) {
            return false;
        }
        if (Boolean.getBoolean("babble.trace")) {
            return false;
        }
        synchronized (moduleLock) {
            return hostRegistrations.isEmpty()
                    && bytecodeEffectAnalysis
                    && builtinAxioms == org.babblelang.analysis.BuiltinAxioms.standard()
                    && getTargetClassLoader() == null;
        }
    }

    /**
     * The compiled module, from the cache when nothing it was compiled from changed. Compiling it
     * analyses the modules it imports statically, through this cache.
     */
    private CompiledModule compiledModule(
            ModuleSource source, String name, ModuleId id, ScriptContext context)
            throws ScriptException {
        synchronized (moduleLock) {
            Mode mode = getMode();
            int optLevel = mode == Mode.COMPILE ? BabbleCompiler.resolveOptLevel(this) : -1;
            CompiledModule cached = moduleCache.get(id.key());
            if (cached != null
                    && java.util.Objects.equals(cached.source(), source)
                    && cached.mode() == mode
                    && cached.optLevel() == optLevel
                    && isFresh(cached)) {
                return cached;
            }
            if ((mode == Mode.COMPILE || mode == Mode.INTERPRET)
                    && canUseSharedStdCache(source, id)) {
                StdModuleSource sms = (StdModuleSource) source;
                boolean verify = BabbleCompiler.resolveVerify(this);
                boolean debug = mode == Mode.COMPILE && BabbleCompiler.resolveDebug(this);
                EmbeddedStdCache.StdCompiledEntry shared =
                        EmbeddedStdCache.getOrCompileModule(
                                mode, sms.forcePortable(), optLevel, verify, debug, name, id);
                for (EmbeddedStdCache.StdCompiledNode dep : shared.closure()) {
                    compiledAs.put(dep.id().displayName(), dep.id());
                    moduleCache.put(
                            dep.id().key(),
                            new CompiledModule(
                                    source,
                                    mode,
                                    optLevel,
                                    dep.versions(),
                                    dep.script(),
                                    dep.moduleInterface()));
                }
                return moduleCache.get(id.key());
            }
            ModuleText text;
            try {
                text = source.read(id);
            } catch (IOException e) {
                throw new BabbleException("Cannot import " + name + ": " + e.getMessage());
            }
            String sourceName = id.displayName();
            BabbleParser.FileContext file;
            try {
                file = parse(CharStreams.fromString(text.text(), sourceName));
            } catch (ParseFailure e) {
                throw e.toScriptException(sourceName);
            }
            compiledAs.put(sourceName, id);
            Loader loader = new Loader(sourceName, context, source, id, text.version());
            ScopeAnalysis scopes;
            try {
                scopes =
                        analyze(
                                file,
                                sourceName,
                                context,
                                null,
                                loader,
                                false,
                                isEmbeddedStd(source, id));
            } finally {
                inProgress.remove(id.key());
            }
            loader.versions.put(id, text.version());
            BabbleScript compiledScript = script(file, scopes, sourceName, source, id);
            if (compiledScript instanceof CompiledJvmScript compiled
                    && scopes.moduleInterface() != null) {
                scopes.moduleInterface()
                        .setCompilation(
                                compiled.getClassLoader(),
                                compiled.interfaceJvmNames(),
                                compiled.classJvmNames(),
                                compiled.exportedFunctions(),
                                compiled.exportedConstants());
            }
            CompiledModule module =
                    new CompiledModule(
                            source,
                            mode,
                            optLevel,
                            Map.copyOf(loader.versions),
                            compiledScript,
                            scopes.moduleInterface());
            moduleCache.put(id.key(), module);
            return module;
        }
    }

    /** A module of a program compiled ahead of time: what {@code babblec} writes into the jar. */
    public record ProgramModule(
            ModuleId id, String[] exports, CompiledJvmScript script, Set<String> dependencyKeys) {
        public ProgramModule(ModuleId id, String[] exports, CompiledJvmScript script) {
            this(id, exports, script, Set.of());
        }

        public ProgramModule {
            dependencyKeys = dependencyKeys != null ? Set.copyOf(dependencyKeys) : Set.of();
        }
    }

    /**
     * Compiles a program ahead of time (BIP006 §5): its main script, as a module of the source, and
     * every module it imports statically, transitively. The main module comes first, the others by
     * key. Modules it only imports dynamically are not compiled.
     */
    public List<ProgramModule> compileProgram(ModuleSource source, String mainName)
            throws ScriptException {
        if (getMode() != Mode.COMPILE) {
            throw new ScriptException(
                    "A program compiles to bytecode: " + MODE + " must be compile");
        }
        ModuleSource effective =
                getEffectiveModuleSource(source, org.babblelang.analysis.CompilationTarget.JVM);
        ModuleId main = effective.identify(mainName);
        if (main == null) {
            throw new ScriptException("Cannot compile " + mainName + ": not a module of " + source);
        }
        synchronized (moduleLock) {
            CompiledModule program;
            try {
                program = compiledModule(effective, mainName, main, getContext());
            } catch (BabbleException e) {
                throw new ScriptException(e.getMessage());
            }
            List<ProgramModule> result = new ArrayList<>();
            result.add(programModule(main, program));
            program.versions().keySet().stream()
                    .filter(id -> !id.key().equals(main.key()))
                    .sorted(java.util.Comparator.comparing(ModuleId::key))
                    .forEach(id -> result.add(programModule(id, moduleCache.get(id.key()))));
            return result;
        }
    }

    /**
     * Compiles a set of entry modules (and their transitive static imports) inside one shared
     * engine cache ({@code BIP055} §4.3), returning all compiled modules sorted deterministically
     * by {@link ModuleId#key()}.
     */
    public List<ProgramModule> compileModules(ModuleSource source, List<String> entryNames)
            throws ScriptException {
        if (getMode() != Mode.COMPILE) {
            throw new ScriptException(
                    "A program compiles to bytecode: " + MODE + " must be compile");
        }
        ModuleSource effective =
                getEffectiveModuleSource(source, org.babblelang.analysis.CompilationTarget.JVM);
        synchronized (moduleLock) {
            Map<String, ModuleId> allIds = new java.util.TreeMap<>();
            for (String entryName : entryNames) {
                ModuleId id = effective.identify(entryName);
                if (id == null) {
                    throw new ScriptException(
                            "Cannot compile " + entryName + ": not a module of " + source);
                }
                CompiledModule compiled;
                try {
                    compiled = compiledModule(effective, entryName, id, getContext());
                } catch (BabbleException e) {
                    throw new ScriptException(e.getMessage());
                }
                for (ModuleId dep : compiled.versions().keySet()) {
                    allIds.putIfAbsent(dep.key(), dep);
                }
            }
            List<ProgramModule> result = new ArrayList<>(allIds.size());
            for (ModuleId id : allIds.values()) {
                result.add(programModule(id, moduleCache.get(id.key())));
            }
            return result;
        }
    }

    private static ProgramModule programModule(ModuleId id, CompiledModule module) {
        Set<String> deps = new java.util.TreeSet<>();
        for (ModuleId dep : module.versions().keySet()) {
            if (!dep.key().equals(id.key())) {
                deps.add(dep.key());
            }
        }
        return new ProgramModule(
                id, module.script().exports(), (CompiledJvmScript) module.script(), deps);
    }

    /**
     * A target-neutral HIR module of a program compiled ahead of time ({@code BIP025-I0}).
     *
     * @param id module identifier
     * @param exports ordered export names
     * @param hir optimized {@link org.babblelang.ir.hir.HirModule}
     * @param staticImportKeys mapping from each literal {@code import("...")} string in this module
     *     to its resolved {@link ModuleId#key()}
     */
    public record HirProgramModule(
            ModuleId id,
            String[] exports,
            org.babblelang.ir.hir.HirModule hir,
            Map<String, String> staticImportKeys) {
        public HirProgramModule {
            exports = exports != null ? exports.clone() : new String[0];
            staticImportKeys = staticImportKeys != null ? Map.copyOf(staticImportKeys) : Map.of();
        }
    }

    /**
     * Compiles a single inline Babble script (and any modules statically imported from {@link
     * #getModuleSource()}) directly to optimized target-neutral {@link HirProgramModule}s without
     * generating JVM bytecode ({@code BIP025-I0}).
     */
    public List<HirProgramModule> compileSourceToHir(
            String code, String sourceName, org.babblelang.analysis.CompilationTarget target)
            throws ScriptException {
        String entryName = (sourceName != null && !sourceName.isBlank()) ? sourceName : "main.ba";
        ModuleSource existing = getModuleSource();
        ModuleSource composite =
                new ModuleSource() {
                    @Override
                    public ModuleId identify(String name) {
                        if (entryName.equals(name)) {
                            return new ModuleId("mem:" + entryName, entryName);
                        }
                        return existing.identify(name);
                    }

                    @Override
                    public ModuleId resolve(String importName, ModuleId importer)
                            throws IOException {
                        if (importer != null && ("mem:" + entryName).equals(importer.key())) {
                            return existing.resolve(importName, null);
                        }
                        return existing.resolve(importName, importer);
                    }

                    @Override
                    public ModuleText read(ModuleId id) throws IOException {
                        if (("mem:" + entryName).equals(id.key())) {
                            return new ModuleText(code, "0");
                        }
                        return existing.read(id);
                    }

                    @Override
                    public String version(ModuleId id) throws IOException {
                        if (("mem:" + entryName).equals(id.key())) {
                            return "0";
                        }
                        return existing.version(id);
                    }
                };
        return compileProgramToHir(composite, entryName, target);
    }

    /**
     * Compiles a Babble program and all of its statically imported modules directly to optimized
     * {@link HirProgramModule}s for a given {@link org.babblelang.analysis.CompilationTarget}
     * without emitting JVM class files ({@code BIP025-I0}).
     */
    public List<HirProgramModule> compileProgramToHir(
            ModuleSource source, String mainName, org.babblelang.analysis.CompilationTarget target)
            throws ScriptException {
        ModuleSource effective = getEffectiveModuleSource(source, target);
        ModuleId main = effective.identify(mainName);
        if (main == null) {
            throw new ScriptException("Cannot compile " + mainName + ": not a module of " + source);
        }
        Map<String, HirProgramModule> built = new LinkedHashMap<>();
        compileHirGraph(
                effective, mainName, main, target, getContext(), built, null, null, null, null);
        List<HirProgramModule> result = new ArrayList<>();
        HirProgramModule mainMod = built.get(main.key());
        if (mainMod != null) {
            result.add(mainMod);
        }
        built.entrySet().stream()
                .filter(e -> !e.getKey().equals(main.key()))
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> result.add(e.getValue()));
        return result;
    }

    void buildEmbeddedStdHir(
            StdModuleSource canonicalSource,
            String reqName,
            ModuleId rootId,
            org.babblelang.analysis.CompilationTarget target,
            Map<String, EmbeddedStdCache.StdHirNode> existingNodes,
            Map<String, List<String>> existingDeps,
            Map<String, EmbeddedStdCache.StdHirNode> newlyBuilt,
            Map<String, List<String>> newDeps)
            throws ScriptException {
        ScriptContext ctx = new SimpleScriptContext();
        ctx.setBindings(createBindings(), ScriptContext.ENGINE_SCOPE);
        compileHirGraph(
                canonicalSource,
                reqName,
                rootId,
                target,
                ctx,
                new LinkedHashMap<>(),
                existingNodes,
                existingDeps,
                newlyBuilt,
                newDeps);
    }

    private void compileHirGraph(
            ModuleSource effective,
            String rootName,
            ModuleId rootId,
            org.babblelang.analysis.CompilationTarget target,
            ScriptContext ctx,
            Map<String, HirProgramModule> built,
            Map<String, EmbeddedStdCache.StdHirNode> existingNodes,
            Map<String, List<String>> existingDeps,
            Map<String, EmbeddedStdCache.StdHirNode> newlyBuilt,
            Map<String, List<String>> newDeps)
            throws ScriptException {
        Map<String, ModuleInterface> interfaces = new LinkedHashMap<>();
        Map<String, ModuleInterface> inProg = new HashMap<>();
        Map<String, String> knownIfaces = new LinkedHashMap<>();
        Map<String, String> knownClasses = new LinkedHashMap<>();
        Map<String, org.babblelang.ir.hir.HirFunction> crossModuleInlines = new LinkedHashMap<>();

        class HirProgramBuilder {
            void seedExisting(String key, Set<String> seeded) {
                if (!seeded.add(key)) {
                    return;
                }
                List<String> deps = existingDeps != null ? existingDeps.get(key) : null;
                if (deps != null) {
                    for (String dep : deps) {
                        seedExisting(dep, seeded);
                    }
                }
                EmbeddedStdCache.StdHirNode node =
                        existingNodes != null ? existingNodes.get(key) : null;
                if (node != null) {
                    interfaces.put(key, node.moduleInterface());
                    knownIfaces.putAll(node.hirProgramModule().hir().ownInterfaceJvmNames());
                    knownClasses.putAll(node.hirProgramModule().hir().ownClassJvmNames());
                    crossModuleInlines.putAll(node.crossModuleInlines());
                }
            }

            ModuleInterface buildModule(String reqName, ModuleId id) throws ScriptException {
                if (interfaces.containsKey(id.key())) {
                    return interfaces.get(id.key());
                }
                if (existingNodes != null && existingNodes.containsKey(id.key())) {
                    seedExisting(id.key(), new java.util.HashSet<>());
                    return interfaces.get(id.key());
                }
                if (inProg.containsKey(id.key())) {
                    return inProg.get(id.key());
                }
                if (newlyBuilt == null && canUseSharedStdCache(effective, id)) {
                    StdModuleSource sms = (StdModuleSource) effective;
                    EmbeddedStdCache.StdHirEntry shared =
                            EmbeddedStdCache.getOrCompileHir(
                                    sms.target(),
                                    sms.forcePortable(),
                                    BabbleCompiler.resolveOptLevel(BabbleScriptEngine.this),
                                    BabbleCompiler.resolveVerify(BabbleScriptEngine.this),
                                    reqName,
                                    id);
                    for (EmbeddedStdCache.StdHirNode dep : shared.closure()) {
                        String depKey = dep.id().key();
                        interfaces.put(depKey, dep.moduleInterface());
                        built.put(depKey, dep.hirProgramModule());
                        knownIfaces.putAll(dep.hirProgramModule().hir().ownInterfaceJvmNames());
                        knownClasses.putAll(dep.hirProgramModule().hir().ownClassJvmNames());
                        crossModuleInlines.putAll(dep.crossModuleInlines());
                    }
                    return shared.self().moduleInterface();
                }
                ModuleText text;
                try {
                    text = effective.read(id);
                } catch (IOException e) {
                    throw new BabbleException("Cannot import " + reqName + ": " + e.getMessage());
                }
                String srcName = id.displayName();
                BabbleParser.FileContext file;
                try {
                    file = parse(CharStreams.fromString(text.text(), srcName));
                } catch (ParseFailure e) {
                    throw e.toScriptException(srcName);
                }
                Map<String, String> staticImports = new LinkedHashMap<>();
                List<String> depKeys = newDeps != null ? new ArrayList<>() : null;
                ModuleLoader loader =
                        new ModuleLoader() {
                            @Override
                            public String moduleKey() {
                                return id.key();
                            }

                            @Override
                            public void started(ModuleInterface module) {
                                module.setName(srcName);
                                inProg.put(id.key(), module);
                            }

                            @Override
                            public ModuleInterface load(String importName, int line) {
                                try {
                                    ModuleId dep = resolve(effective, importName, id);
                                    staticImports.put(importName, dep.key());
                                    if (depKeys != null) {
                                        depKeys.add(dep.key());
                                    }
                                    ModuleInterface pending = inProg.get(dep.key());
                                    if (pending != null) {
                                        return pending;
                                    }
                                    return buildModule(importName, dep);
                                } catch (BabbleException e) {
                                    throw new AnalysisException(e.getMessage(), line);
                                } catch (ScriptException e) {
                                    throw new AnalysisException(withoutClassName(e), line);
                                }
                            }
                        };
                ScopeAnalysis scopes;
                try {
                    scopes =
                            analyze(
                                    file,
                                    srcName,
                                    ctx,
                                    null,
                                    loader,
                                    false,
                                    isEmbeddedStd(effective, id));
                } finally {
                    inProg.remove(id.key());
                }
                String embeddedStdPath =
                        (effective instanceof StdModuleSource sms)
                                ? sms.embeddedStdPathOf(id)
                                : null;
                String internalName =
                        BabbleCompiler.className(
                                embeddedStdPath != null ? embeddedStdPath : id.key(),
                                scopes.typedTree());
                org.babblelang.ir.hir.HirModule hir =
                        BabbleCompiler.buildAndOptimizeHir(
                                BabbleScriptEngine.this,
                                file,
                                scopes,
                                srcName,
                                internalName,
                                id.key(),
                                knownIfaces,
                                knownClasses,
                                crossModuleInlines,
                                target);
                knownIfaces.putAll(hir.ownInterfaceJvmNames());
                knownClasses.putAll(hir.ownClassJvmNames());
                Map<String, org.babblelang.ir.hir.HirFunction> ownInlines =
                        org.babblelang.opt.hir.InlinePass.collectCrossModuleExports(hir, id.key());
                crossModuleInlines.putAll(ownInlines);
                ModuleInterface mi = scopes.moduleInterface();
                if (mi != null) {
                    Map<String, Object> ownConstExports =
                            BabbleCompiler.resolveOptLevel(BabbleScriptEngine.this) > 0
                                    ? org.babblelang.opt.hir.InlinePass.collectExportedConstants(
                                            hir)
                                    : Map.of();
                    mi.setCompilation(
                            null,
                            hir.ownInterfaceJvmNames(),
                            hir.ownClassJvmNames(),
                            hir.ownExportedFunctions(),
                            ownConstExports);
                }
                interfaces.put(id.key(), mi);
                HirProgramModule hpm = new HirProgramModule(id, hir.exports(), hir, staticImports);
                built.put(id.key(), hpm);
                if (newlyBuilt != null) {
                    newlyBuilt.put(
                            id.key(), new EmbeddedStdCache.StdHirNode(id, mi, hpm, ownInlines));
                }
                if (newDeps != null) {
                    newDeps.put(id.key(), List.copyOf(depKeys));
                }
                return mi;
            }
        }

        try {
            new HirProgramBuilder().buildModule(rootName, rootId);
        } catch (BabbleException e) {
            throw new ScriptException(e.getMessage());
        }
    }

    /**
     * Compiles an embedded {@code std/*} module (and any uncached transitive {@code std/*}
     * dependencies) on a dedicated canonical engine for {@link EmbeddedStdCache}.
     */
    Map<String, EmbeddedStdCache.StdCompiledNode> compileEmbeddedStdModule(
            StdModuleSource canonicalSource, String name, ModuleId id, ScriptContext context)
            throws ScriptException {
        synchronized (moduleLock) {
            compiledModule(canonicalSource, name, id, context);
            Map<String, EmbeddedStdCache.StdCompiledNode> snapshot = new LinkedHashMap<>();
            for (Map.Entry<String, CompiledModule> e : moduleCache.entrySet()) {
                CompiledModule cm = e.getValue();
                ModuleId modId = null;
                for (ModuleId vid : cm.versions().keySet()) {
                    if (vid.key().equals(e.getKey())) {
                        modId = vid;
                        break;
                    }
                }
                if (modId != null) {
                    snapshot.put(
                            e.getKey(),
                            new EmbeddedStdCache.StdCompiledNode(
                                    modId, cm.script(), cm.moduleInterface(), cm.versions()));
                }
            }
            return snapshot;
        }
    }

    private static boolean isFresh(CompiledModule module) {
        for (Map.Entry<ModuleId, String> version : module.versions().entrySet()) {
            try {
                if (!module.source().version(version.getKey()).equals(version.getValue())) {
                    return false;
                }
            } catch (IOException | RuntimeException e) {
                return false;
            }
        }
        return true;
    }

    /**
     * What the analysis of one file loads its static imports with: names are resolved from that
     * file's module. It notes the versions of the modules it read, for the cache.
     */
    private final class Loader implements ModuleLoader {
        private final String importerName;
        private final ScriptContext context;
        private final ModuleSource source;

        /**
         * The module being analysed, or null for a script that is not one of the source's modules.
         */
        private final ModuleId self;

        private final String selfVersion;
        final Map<ModuleId, String> versions = new HashMap<>();

        Loader(
                String importerName,
                ScriptContext context,
                ModuleSource source,
                ModuleId self,
                String selfVersion) {
            this.importerName = importerName;
            this.context = context;
            this.source = source;
            this.self = self;
            this.selfVersion = selfVersion;
        }

        @Override
        public String moduleKey() {
            return self != null ? self.key() : null;
        }

        @Override
        public String sourceName() {
            return importerName;
        }

        @Override
        public void started(ModuleInterface moduleInterface) {
            moduleInterface.setName(importerName);
            if (self != null) {
                inProgress.put(self.key(), new InProgress(moduleInterface, selfVersion));
            }
        }

        @Override
        public ModuleInterface load(String name, int line) {
            synchronized (moduleLock) {
                try {
                    ModuleId importer = self != null ? self : importerId(source, importerName);
                    ModuleId id = resolve(source, name, importer);
                    InProgress pending = inProgress.get(id.key());
                    if (pending != null) {
                        versions.put(id, pending.version());
                        return pending.moduleInterface();
                    }
                    CompiledModule module = compiledModule(source, name, id, context);
                    versions.putAll(module.versions());
                    return module.moduleInterface();
                } catch (BabbleException e) {
                    throw new AnalysisException(e.getMessage(), line);
                } catch (ScriptException e) {
                    // The message ends with the module's name and line; the importing file adds
                    // its own.
                    throw new AnalysisException(withoutClassName(e), line);
                }
            }
        }
    }

    /**
     * The analysis warnings go to the context's error writer before anything runs, and so do the
     * type checker's diagnostics, as errors.
     */
    private static List<org.babblelang.diagnostics.Diagnostic> report(
            ScopeAnalysis scopes, String sourceName, ScriptContext context) {
        return EngineDiagnostics.report(scopes, sourceName, context);
    }

    /** Output written through a buffered writer must not be lost when a script fails. */
    public static void flush(ScriptContext context) {
        flush(context.getWriter());
    }

    public static void flush(Writer writer) {
        if (writer != null) {
            try {
                writer.flush();
            } catch (IOException e) {
                // Nothing more can be done about output that cannot be written.
            }
        }
    }

    public static final String CHECK_AXIOMS = org.babblelang.analysis.AxiomChecker.PROPERTY;

    public boolean isCheckAxiomsEnabled(ScriptContext context) {
        Object attr = context != null ? context.getAttribute(CHECK_AXIOMS) : get(CHECK_AXIOMS);
        if (attr instanceof Boolean b) {
            return b;
        }
        if (attr != null) {
            return Boolean.parseBoolean(attr.toString());
        }
        return Boolean.parseBoolean(System.getProperty(CHECK_AXIOMS, "false"));
    }

    /**
     * Evaluates {@code script} and runs property-based axiom fuzzing on all top-level {@code axiom}
     * functions.
     */
    public org.babblelang.analysis.AxiomChecker.Report checkAxioms(String script)
            throws ScriptException {
        return checkAxioms(script, new org.babblelang.analysis.AxiomChecker());
    }

    /**
     * Evaluates {@code script} and runs property-based axiom fuzzing using a custom {@link
     * org.babblelang.analysis.AxiomChecker}.
     */
    public org.babblelang.analysis.AxiomChecker.Report checkAxioms(
            String script, org.babblelang.analysis.AxiomChecker checker) throws ScriptException {
        ScriptContext context = getContext();
        String sourceName = sourceName(context);
        BabbleParser.FileContext file = parseSource(script, sourceName);
        ScopeAnalysis scopes = analyze(file, sourceName, context, null);
        BabbleScript compiled = script(file, scopes, sourceName);
        ScriptRuntime runtime = createRuntime(context);
        compiled.eval(runtime);
        return checker.check(scopes, file, runtime);
    }

    @Override
    public Object eval(String script, ScriptContext context) throws ScriptException {
        return eval(new StringReader(script), context);
    }

    @Override
    public Object eval(Reader reader, ScriptContext context) throws ScriptException {
        if (!isCheckAxiomsEnabled(context)) {
            return compile(reader, sourceName(context), context, true).eval(context);
        }
        String sourceName = sourceName(context);
        BabbleParser.FileContext file;
        try {
            file = parse(CharStreams.fromReader(reader, sourceName));
        } catch (IOException e) {
            throw new ScriptException(e);
        }
        ScopeAnalysis scopes = analyze(file, sourceName, context, null);
        BabbleScript compiled = script(file, scopes, sourceName);
        ScriptRuntime runtime = createRuntime(context);
        Object result = compiled.eval(runtime);
        org.babblelang.analysis.AxiomChecker.Report report =
                new org.babblelang.analysis.AxiomChecker().check(scopes, file, runtime);
        if (!report.ok()) {
            throw new ScriptException(report.failures().get(0).toString());
        }
        return result;
    }

    @Override
    public CompiledScript compile(String script) throws ScriptException {
        return compile(new StringReader(script));
    }

    @Override
    public CompiledScript compile(Reader script) throws ScriptException {
        return compile(script, sourceName(getContext()), getContext(), false);
    }

    static String sourceName(ScriptContext context) {
        Object name = context.getAttribute(ScriptEngine.FILENAME);
        return name != null ? name.toString() : DEFAULT_SOURCE_NAME;
    }

    /**
     * A lexer that fails on the first character it doesn't recognise or invalid multiline string.
     */
    static BabbleLexer lexer(CharStream input) {
        SyntaxDiagnostics.checkUnicodeDirectionality(input);
        BabbleLexer lexer =
                new BabbleLexer(input) {
                    @Override
                    public Token nextToken() {
                        Token token = super.nextToken();
                        switch (token.getType()) {
                            case BabbleLexer.INT, BabbleLexer.LONG_LIT -> {
                                String err =
                                        org.babblelang.parser.NumericLiterals.leadingZeroError(
                                                token.getText());
                                if (err != null) {
                                    String msg =
                                            "Lexical error at line "
                                                    + token.getLine()
                                                    + ":"
                                                    + token.getCharPositionInLine()
                                                    + ": "
                                                    + err;
                                    throw new ParseFailure(
                                            msg,
                                            token.getLine(),
                                            token.getCharPositionInLine() + 1,
                                            true,
                                            false,
                                            SyntaxDiagnostics.leadingZeroDiagnostic(
                                                    token, msg, err));
                                }
                            }
                            case BabbleLexer.STRING, BabbleLexer.CHAR_LIT -> {
                                boolean isChar = token.getType() == BabbleLexer.CHAR_LIT;
                                org.babblelang.parser.StringLiterals.LexicalError err =
                                        org.babblelang.parser.StringLiterals.validateSingleLine(
                                                token, isChar);
                                if (err != null) {
                                    throw new ParseFailure(
                                            err.formattedMessage(),
                                            err.line(),
                                            err.charPositionInLine() + 1,
                                            true,
                                            false,
                                            SyntaxDiagnostics.multilineLexicalDiagnostic(
                                                    token,
                                                    err.formattedMessage(),
                                                    err.message(),
                                                    false,
                                                    err.invalidCodePoint()));
                                }
                            }
                            case BabbleLexer.MULTILINE_STRING, BabbleLexer.RAW_MULTILINE_STRING -> {
                                boolean raw = token.getType() == BabbleLexer.RAW_MULTILINE_STRING;
                                org.babblelang.parser.StringLiterals.LexicalError err =
                                        org.babblelang.parser.StringLiterals.validateMultiline(
                                                token, raw);
                                if (err != null) {
                                    throw new ParseFailure(
                                            err.formattedMessage(),
                                            err.line(),
                                            err.charPositionInLine() + 1,
                                            true,
                                            false,
                                            SyntaxDiagnostics.multilineLexicalDiagnostic(
                                                    token,
                                                    err.formattedMessage(),
                                                    err.message(),
                                                    false,
                                                    err.invalidCodePoint()));
                                }
                            }
                            case BabbleLexer.UNTERMINATED_MULTILINECOMMENT -> {
                                String msg =
                                        "Lexical error at line "
                                                + token.getLine()
                                                + ":"
                                                + token.getCharPositionInLine()
                                                + ": unterminated multiline comment";
                                throw new ParseFailure(
                                        msg,
                                        token.getLine(),
                                        token.getCharPositionInLine() + 1,
                                        true,
                                        true,
                                        SyntaxDiagnostics.unterminatedCommentDiagnostic(
                                                token, msg));
                            }
                            case BabbleLexer.UNTERMINATED_MULTILINE_STRING,
                                    BabbleLexer.UNTERMINATED_RAW_MULTILINE_STRING -> {
                                boolean raw =
                                        token.getType()
                                                == BabbleLexer.UNTERMINATED_RAW_MULTILINE_STRING;
                                org.babblelang.parser.StringLiterals.LexicalError err =
                                        org.babblelang.parser.StringLiterals.validateUnterminated(
                                                token, raw);
                                throw new ParseFailure(
                                        err.formattedMessage(),
                                        err.line(),
                                        err.charPositionInLine() + 1,
                                        true,
                                        err.atEnd(),
                                        SyntaxDiagnostics.multilineLexicalDiagnostic(
                                                token,
                                                err.formattedMessage(),
                                                err.message(),
                                                true,
                                                err.invalidCodePoint()));
                            }
                            default -> {}
                        }
                        return token;
                    }
                };
        // An error strategy only governs the parser: without this the lexer reports to
        // ANTLR's ConsoleErrorListener, which prints to stderr, skips the offending
        // character and lets compilation succeed on a mangled token stream.
        lexer.removeErrorListeners();
        lexer.addErrorListener(FAIL_ON_LEXICAL_ERROR);
        return lexer;
    }

    /**
     * @throws ParseFailure on a lexical or syntax error
     */
    static BabbleParser.FileContext parse(CharStream input) {
        CommonTokenStream tokens = new CommonTokenStream(lexer(input));
        BabbleParser parser = new BabbleParser(tokens);
        // BailErrorStrategy already aborts on a syntax error; dropping the default
        // listener just stops it printing to stderr on the way out.
        parser.removeErrorListeners();
        parser.setErrorHandler(new BailErrorStrategy());
        parser.getInterpreter().setPredictionMode(org.antlr.v4.runtime.atn.PredictionMode.SLL);
        try {
            BabbleParser.FileContext file = parser.file();
            SyntaxDiagnostics.checkNonAssociativeOperators(file);
            return file;
        } catch (ParseCancellationException sllFailure) {
            tokens.seek(0);
            parser.reset();
            parser.getInterpreter().setPredictionMode(org.antlr.v4.runtime.atn.PredictionMode.LL);
            try {
                BabbleParser.FileContext file = parser.file();
                SyntaxDiagnostics.checkNonAssociativeOperators(file);
                return file;
            } catch (ParseCancellationException e) {
                RecognitionException recognition =
                        e.getCause() instanceof RecognitionException r ? r : null;
                Token token =
                        recognition != null && recognition.getOffendingToken() != null
                                ? recognition.getOffendingToken()
                                : parser.getCurrentToken();
                String found = SyntaxDiagnostics.friendlyToken(token);
                String legacyMsg = "Syntax error: unexpected " + found;
                org.babblelang.diagnostics.Diagnostic diag =
                        SyntaxDiagnostics.parseDiagnostic(
                                tokens, parser, token, recognition, legacyMsg);
                throw new ParseFailure(
                        legacyMsg,
                        token.getLine(),
                        token.getCharPositionInLine() + 1,
                        false,
                        token.getType() == Token.EOF,
                        diag);
            }
        }
    }

    /**
     * Parses a source text, without analysing it: what tools working on the text, such as the
     * formatter, start from.
     *
     * @throws ScriptException on a lexical or syntax error, worded as {@code compile} does
     */
    public static BabbleParser.FileContext parseSource(String text, String sourceName)
            throws ScriptException {
        try {
            return parse(CharStreams.fromString(text, sourceName));
        } catch (ParseFailure e) {
            throw e.toScriptException(sourceName);
        }
    }

    /**
     * Returns the optional target project {@link ClassLoader} configured via {@link #CLASS_LOADER},
     * or null when using the default class loader ({@code BIP055}).
     */
    public ClassLoader getTargetClassLoader() {
        Object value = get(CLASS_LOADER);
        if (value == null) {
            return null;
        }
        if (value instanceof ClassLoader cl) {
            return cl;
        }
        throw new BabbleException(CLASS_LOADER + " must be a ClassLoader, got " + value);
    }

    static JvmScriptBackend loadJvmBackend() throws ScriptException {
        ClassLoader cl = BabbleScriptEngine.class.getClassLoader();
        return java.util.ServiceLoader.load(JvmScriptBackend.class, cl)
                .findFirst()
                .orElseThrow(() ->
                        new ScriptException(
                                "JVM compiler backend (babble-backend-jvm) is not on the"
                                        + " classpath"));
    }

    static SelfHostedEngineBackend loadSelfHostedBackend() throws ScriptException {
        ClassLoader cl = BabbleScriptEngine.class.getClassLoader();
        java.util.Optional<SelfHostedEngineBackend> found =
                java.util.ServiceLoader.load(SelfHostedEngineBackend.class, cl).findFirst();
        if (found.isEmpty()) {
            ClassLoader tccl = Thread.currentThread().getContextClassLoader();
            if (tccl != null && tccl != cl) {
                found =
                        java.util.ServiceLoader.load(SelfHostedEngineBackend.class, tccl)
                                .findFirst();
            }
        }
        return found.orElseThrow(() ->
                new ScriptException(
                        "babblebabble interpreter (org.babblelang:babblebabble) is not on"
                                + " the classpath"));
    }

    private CompiledScript compile(
            Reader script, String sourceName, ScriptContext context, boolean seedHostBindings)
            throws ScriptException {
        Mode mode;
        try {
            mode = getMode();
        } catch (BabbleException e) {
            throw new ScriptException(e);
        }
        if (mode == Mode.BABBLEBABBLE) {
            return loadSelfHostedBackend().compile(this, script, sourceName, context);
        }
        BabbleParser.FileContext file;
        try {
            file = parse(CharStreams.fromReader(script));
        } catch (ParseFailure e) {
            throw e.toScriptException(sourceName);
        } catch (Exception e) {
            throw new ScriptException(e);
        }
        return script(
                file,
                analyze(file, sourceName, context, null, null, seedHostBindings, false),
                sourceName);
    }

    /**
     * Runs front-end analysis for IDE/LSP enrichment without throwing on type or effect
     * diagnostics, returning the full {@link ScopeAnalysis} (including structured diagnostics and
     * {@code typedTree()}) ({@code BIP086-D5}).
     */
    public ScopeAnalysis analyzeForIde(String sourceText, String sourceName, ScriptContext context)
            throws ScriptException {
        BabbleParser.FileContext file = parseSource(sourceText, sourceName);
        ModuleSource source;
        ClassLoader targetClassLoader;
        try {
            source =
                    getEffectiveModuleSource(
                            getModuleSource(), org.babblelang.analysis.CompilationTarget.JVM);
            targetClassLoader = getTargetClassLoader();
        } catch (BabbleException e) {
            throw new ScriptException(e);
        }
        HostEffects effectiveHostEffects =
                hostEffects()
                        .withHostBindings(engineBindingNames(context))
                        .withVerify(false)
                        .withClassLoader(targetClassLoader);
        try {
            return BlockScopes.analyze(
                    file,
                    null,
                    new Loader(sourceName, context, source, null, null),
                    effectiveHostEffects,
                    org.babblelang.analysis.typed.LoweringSink.NOOP);
        } catch (AnalysisException e) {
            org.babblelang.common.SourceSpan span =
                    e.getLine() > 0
                            ? org.babblelang.common.SourceSpan.lineOnly(sourceName, e.getLine())
                            : new org.babblelang.common.SourceSpan(sourceName, 0, 0, 0, 0, -1, -1);
            org.babblelang.diagnostics.DiagnosticCode code =
                    org.babblelang.analysis.DiagnosticHints.classify(
                            e.getMessage(), org.babblelang.diagnostics.Severity.ERROR);
            org.babblelang.diagnostics.Diagnostic diag =
                    org.babblelang.diagnostics.Diagnostic.error(code, e.getMessage(), span).build();
            throw new DiagnosticScriptException(
                    new BabbleException(e.getMessage()).toString(),
                    sourceName,
                    e.getLine(),
                    List.of(diag),
                    List.of());
        }
    }

    /**
     * Runs the analysis, and reports its warnings and the type checker's diagnostics.
     *
     * @param session the interactive session the file is an input of, or null
     */
    ScopeAnalysis analyze(
            BabbleParser.FileContext file,
            String sourceName,
            ScriptContext context,
            AnalysisSession session)
            throws ScriptException {
        return analyze(file, sourceName, context, session, null, true, false);
    }

    /**
     * Whether {@code id} is a standard-library module served from the embedded {@code std/}
     * resources (not a user override on the search path). Those are part of the trusted base, so
     * their own {@code axiom} declarations and module initialization stand even when {@link
     * #allowAxioms(boolean)} or {@link #allowTopLevelIO(boolean)} is off.
     */
    private static boolean isEmbeddedStd(ModuleSource source, ModuleId id) {
        return source instanceof StdModuleSource sms && sms.embeddedStdPathOf(id) != null;
    }

    private static Set<String> engineBindingNames(ScriptContext context) {
        if (context == null) {
            return Set.of();
        }
        Bindings bindings = context.getBindings(ScriptContext.ENGINE_SCOPE);
        if (bindings == null || bindings.isEmpty()) {
            return Set.of();
        }
        Set<String> names = new java.util.HashSet<>();
        for (String key : bindings.keySet()) {
            if (key != null && !key.isEmpty() && key.indexOf('.') < 0) {
                names.add(key);
            }
        }
        return names;
    }

    /**
     * @param loader what loads the file's static imports, or null for one relative to {@code
     *     sourceName}
     * @param embeddedStd whether the file is an embedded standard-library module, trusted whatever
     *     {@link #allowAxioms(boolean)} and {@link #allowTopLevelIO(boolean)} say
     */
    private ScopeAnalysis analyze(
            BabbleParser.FileContext file,
            String sourceName,
            ScriptContext context,
            AnalysisSession session,
            ModuleLoader loader,
            boolean seedHostBindings,
            boolean embeddedStd)
            throws ScriptException {
        ScopeAnalysis scopes;
        ModuleSource source;
        Mode mode;
        ClassLoader targetClassLoader;
        try {
            source =
                    getEffectiveModuleSource(
                            getModuleSource(), org.babblelang.analysis.CompilationTarget.JVM);
            mode = getMode();
            targetClassLoader = getTargetClassLoader();
        } catch (BabbleException e) {
            throw new ScriptException(e);
        }
        HostEffects baseHostEffects = embeddedStd ? hostEffects().forTrustedStd() : hostEffects();
        HostEffects effectiveHostEffects =
                (seedHostBindings
                                ? baseHostEffects.withHostBindings(engineBindingNames(context))
                                : baseHostEffects)
                        .withVerify(BabbleCompiler.resolveVerify(this))
                        .withClassLoader(targetClassLoader);
        try {
            scopes =
                    BlockScopes.analyze(
                            file,
                            session,
                            loader != null
                                    ? loader
                                    : new Loader(sourceName, context, source, null, null),
                            effectiveHostEffects,
                            mode == Mode.INTERPRET
                                    ? null
                                    : org.babblelang.analysis.typed.LoweringSink.NOOP);
        } catch (AnalysisException e) {
            // Reported exactly like the same error found at runtime, with structured Diagnostic.
            org.babblelang.common.SourceSpan span =
                    e.getLine() > 0
                            ? org.babblelang.common.SourceSpan.lineOnly(sourceName, e.getLine())
                            : new org.babblelang.common.SourceSpan(sourceName, 0, 0, 0, 0, -1, -1);
            org.babblelang.diagnostics.DiagnosticCode code =
                    org.babblelang.analysis.DiagnosticHints.classify(
                            e.getMessage(), org.babblelang.diagnostics.Severity.ERROR);
            org.babblelang.diagnostics.Diagnostic diag =
                    org.babblelang.diagnostics.Diagnostic.error(code, e.getMessage(), span).build();
            throw new DiagnosticScriptException(
                    new BabbleException(e.getMessage()).toString(),
                    sourceName,
                    e.getLine(),
                    List.of(diag),
                    List.of());
        }
        List<org.babblelang.diagnostics.Diagnostic> errorDiagnostics =
                report(scopes, sourceName, context);
        if (!scopes.typeDiagnostics().isEmpty()) {
            // Every diagnostic went to the error writer; the first one fails the compilation.
            ScopeAnalysis.Warning first = scopes.typeDiagnostics().get(0);
            int col = scopes.resolution() == null ? -1 : first.column();
            throw new TypeCheckException(
                    new BabbleException(first.message()).toString(),
                    sourceName,
                    first.line(),
                    col,
                    errorDiagnostics);
        }
        if (!errorDiagnostics.isEmpty()) {
            org.babblelang.diagnostics.Diagnostic first = errorDiagnostics.get(0);
            throw new TypeCheckException(
                    new BabbleException(first.message()).toString(),
                    sourceName,
                    first.primarySpan().line(),
                    first.primarySpan().column(),
                    errorDiagnostics);
        }
        return scopes;
    }

    /** The script of an analysed file, for the engine's mode. */
    BabbleScript script(BabbleParser.FileContext file, ScopeAnalysis scopes, String sourceName)
            throws ScriptException {
        return script(file, scopes, sourceName, null, null);
    }

    /**
     * @param source the module source that resolved {@code module}, or null for a non-module script
     * @param module the module compiled, whose key names its classes, or null for a script that is
     *     not one
     */
    private BabbleScript script(
            BabbleParser.FileContext file,
            ScopeAnalysis scopes,
            String sourceName,
            ModuleSource source,
            ModuleId module)
            throws ScriptException {
        try {
            return switch (getMode()) {
                case INTERPRET, BABBLEBABBLE ->
                        new BabbleCompiledScript(this, file, scopes, sourceName);
                case COMPILE -> {
                    JvmScriptBackend jvmBackend = loadJvmBackend();
                    List<ClassLoader> dependencyLoaders = new ArrayList<>();
                    Map<String, String> knownInterfaceJvmNames = new LinkedHashMap<>();
                    Map<String, String> knownClassJvmNames = new LinkedHashMap<>();
                    Map<String, org.babblelang.ir.hir.HirFunction> crossModuleInlineExports =
                            new LinkedHashMap<>();
                    collectCompileDependencies(
                            scopes,
                            dependencyLoaders,
                            knownInterfaceJvmNames,
                            knownClassJvmNames,
                            crossModuleInlineExports);
                    String moduleKey = module != null ? module.key() : null;
                    String embeddedStdPath =
                            (source instanceof StdModuleSource sms && module != null)
                                    ? sms.embeddedStdPathOf(module)
                                    : null;
                    String internalName =
                            jvmBackend.internalNameFor(
                                    embeddedStdPath != null ? embeddedStdPath : moduleKey,
                                    scopes.typedTree());
                    BabbleCompiler.HirPipelineResult hirRes =
                            BabbleCompiler.buildAndOptimizeHirWithContext(
                                    this,
                                    file,
                                    scopes,
                                    sourceName,
                                    internalName,
                                    moduleKey,
                                    knownInterfaceJvmNames,
                                    knownClassJvmNames,
                                    crossModuleInlineExports,
                                    org.babblelang.analysis.CompilationTarget.JVM);
                    yield jvmBackend.compile(
                            this,
                            hirRes,
                            sourceName,
                            moduleKey,
                            embeddedStdPath,
                            dependencyLoaders);
                }
            };
        } catch (RuntimeException e) {
            // A bad mode, or code the compiler cannot generate (a method over 64 KB).
            throw new ScriptException(e);
        }
    }

    private void collectCompileDependencies(
            ScopeAnalysis scopes,
            List<ClassLoader> dependencyLoaders,
            Map<String, String> knownInterfaceJvmNames,
            Map<String, String> knownClassJvmNames,
            Map<String, org.babblelang.ir.hir.HirFunction> crossModuleInlineExports) {
        Queue<ModuleInterface> queue = new ArrayDeque<>();
        Set<ModuleInterface> visitedModules = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<ClassLoader> seenLoaders = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ModuleInterface mod : scopes.importedModules()) {
            if (mod != null && visitedModules.add(mod)) {
                queue.add(mod);
            }
        }
        AnalysisSession session = scopes.session();
        if (session != null) {
            for (ModuleInterface mod : session.importedModules()) {
                if (mod != null && visitedModules.add(mod)) {
                    queue.add(mod);
                }
            }
        }
        synchronized (moduleLock) {
            while (!queue.isEmpty()) {
                ModuleInterface mod = queue.poll();
                ClassLoader cl = mod.compiledClassLoader();
                if (cl != null && seenLoaders.add(cl)) {
                    dependencyLoaders.add(cl);
                }
                knownInterfaceJvmNames.putAll(mod.interfaceJvmNames());
                knownClassJvmNames.putAll(mod.classJvmNames());
                if (mod.moduleKey() != null) {
                    CompiledModule cm = moduleCache.get(mod.moduleKey());
                    if (cm != null
                            && cm.moduleInterface() == mod
                            && cm.script() instanceof CompiledJvmScript compiled) {
                        crossModuleInlineExports.putAll(compiled.crossModuleInlineExports());
                    }
                }
                for (ModuleInterface dep : mod.dependencies()) {
                    if (dep != null && visitedModules.add(dep)) {
                        queue.add(dep);
                    }
                }
            }
        }
        if (session != null) {
            for (ClassLoader cl : session.classLoaders()) {
                if (cl != null && seenLoaders.add(cl)) {
                    dependencyLoaders.add(cl);
                }
            }
            knownInterfaceJvmNames.putAll(session.interfaceJvmNames());
            knownClassJvmNames.putAll(session.classJvmNames());
        }
    }

    /**
     * An interactive session: successive inputs, each seeing the definitions of the previous ones.
     * Its output goes to the engine's context.
     */
    public BabbleSession newSession() {
        return newSession(getContext());
    }

    public BabbleSession newSession(ScriptContext context) {
        return new BabbleSession(this, context);
    }

    @Override
    public Bindings createBindings() {
        return new SimpleBindings();
    }

    @Override
    public ScriptEngineFactory getFactory() {
        return factory;
    }
}
