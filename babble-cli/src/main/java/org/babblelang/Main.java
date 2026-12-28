package org.babblelang;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.script.Bindings;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import org.babblelang.diagnostics.ColorMode;
import org.babblelang.diagnostics.DiagnosticFormat;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.BabbleSession;
import org.babblelang.engine.TypeCheckException;
import org.babblelang.repl.TerminalInput;
import org.babblelang.runtime.jvm.BabbleStackTrace;
import org.babblelang.runtime.jvm.natives.java.JavaObject;

/**
 * Babble's command line, and the main class of its jar (BIP004):
 *
 * <pre>
 * java -jar babble.jar                              the interactive mode
 * java -jar babble.jar script.ba [arguments...]     runs a script
 * java -jar babble.jar -keep-alive script.ba ...    runs it, then continues in the interactive mode
 * java -jar babble.jar -compile main.ba [-o app.jar] [-root dir]
 *                                                   compiles a program into a jar (babblec)
 * java -jar babble.jar -format [-w] [-l] [-check] [file.ba | directory]...
 *                                                   formats source files (babblefmt, {@link Babblefmt})
 * java -jar babble.jar -dev-server [options] [dir]  starts a simple HTTP dev server with proper MIME types
 * </pre>
 *
 * A script finds its arguments in {@code args}, a {@code java.util.List} of strings. The mode is
 * the engine's: {@code -Dbabble.mode=interpret} (scripts are compiled by default).
 */
public final class Main {
    static final String USAGE =
            """
            Usage: java -jar babble.jar [-keep-alive] [-O0|-O1|-O2] [-I dir]... [-path dirs] [--no-std-override] [--error-format=rich|plain|json] [--color=auto|always|never] [--max-errors=N] [--deny-warnings] [script.ba [arguments...]]
              Without a script, starts the interactive mode.
              With one, runs it. Its arguments are in the list "args": args.size(), args.get(0).
              -keep-alive            after the script, continue in the interactive mode, with what it defined
              -O0|-O1|-O2            compiler optimization level
              -I dir                 add a module search path root (babble.path, repeatable)
              -path d1:d2            add colon/semicolon-separated module search path roots
              --no-std-override      lock std/... imports to the embedded standard library
              --error-format=FMT     diagnostic format: rich (default), plain, or json
              --color=MODE           ANSI color: auto (default), always, or never
              --max-errors=N         cap reported errors per compile (default 20; 0 = unlimited)
              --deny-warnings        treat compiler warnings (W00xx) as fatal errors (alias: -Werror)
              --explain CODE         show detailed documentation and examples for a diagnostic code
              -help                  this text
            Or: java -jar babble.jar -compile main.ba [-target jvm|wasm-js|wasm-bare] [--gpu=none|auto|webgpu] [-o app.jar|app.wasm] [-root dir] [-I dir]... [-path dirs] [--no-std-override] [-O0|-O1|-O2] [-dbg] [--no-embed-sources] [-wasm-opt] [--error-format=rich|plain|json] [--color=auto|always|never] [--max-errors=N] [--deny-warnings]
              Compiles a program, main.ba and the modules it imports, into a jar that runs on a plain JRE
              (java -jar app.jar [arguments...]) or a WebAssembly 3.0 module (-target wasm-js writes
              app.wasm and a Node.js/browser app.mjs loader; -target wasm-bare writes a standalone
              app.wasm).
              Modules are under -root, by default main.ba's directory; -dbg keeps full debug metadata
              (JVM LocalVariableTable, SMAP, .debug sidecars; Wasm full name section & .wasm.map);
              --no-embed-sources omits sourcesContent from .wasm.map; -wasm-opt runs Binaryen wasm-opt -O3.
            Or: java -jar babble.jar -format [-w] [-l] [-check] [file.ba | directory]...
              Formats source files: see java -jar babble.jar -format -help.
            Or: java -jar babble.jar -axioms [-O0|-O1|-O2] <class-or-package>
              Prints what Babble assumes (curated or inferred) about a Java class or package.
            Or: java -jar babble.jar -effects [-O0|-O1|-O2] [-I dir]... [-path dirs] [--no-std-override] <file.ba>
              Compiles a script without executing it and prints per-function effect summaries and throw sites.
            Or: java -jar babble.jar -dev-server [options] [directory]
              Starts a simple HTTP dev server (.html, .js, .mjs, .wasm, ...): see java -jar babble.jar -dev-server -help.
            Or: java -jar babble.jar -test [options] [paths...]
              Discovers and runs *_test.ba suites (std/test) with optional live --watch dashboard (BIP088).
            Or: java -jar babble.jar -lsp [--stdio|--tcp PORT] [--root DIR] [-I DIR]... [--classpath CP]
              Starts the Babble Language Server Protocol (LSP 3.17) server (BIP086).
            Or: java -jar babble.jar -mcp [--root DIR] [-I DIR]... [--classpath CP]
              Starts the read-only Babble Model Context Protocol (MCP) server over stdio (BIP086).\
            """;

    /** The exit statuses: a script that failed, and a command line that can't be used. */
    static final int FAILED = 1;

    static final int USAGE_ERROR = 2;

    private Main() {}

    public static void main(String[] args) throws IOException {
        int status =
                run(
                        args,
                        new BufferedReader(
                                new InputStreamReader(
                                        System.in, java.nio.charset.StandardCharsets.UTF_8)),
                        new PrintWriter(System.out, true, java.nio.charset.StandardCharsets.UTF_8),
                        new PrintWriter(System.err, true, java.nio.charset.StandardCharsets.UTF_8),
                        isTerminal());
        if (status != 0) {
            // Not on success: threads the script started may still be working.
            System.exit(status);
        }
    }

    /** Whether a person is typing at an interactive terminal. */
    static boolean isTerminal() {
        return org.babblelang.runtime.jvm.Launcher.isTerminal();
    }

    /**
     * @param console whether a person is typing: the interactive mode then shows its prompts, and
     *     edits lines with history and completion (BIP004 §9)
     * @return the exit status
     */
    public static int run(
            String[] args, BufferedReader in, PrintWriter out, PrintWriter err, boolean console)
            throws IOException {
        if (args.length > 0 && (args[0].equals("-compile") || args[0].equals("--compile"))) {
            return compile(args, out, err, console);
        }
        if (args.length > 0 && (args[0].equals("-explain") || args[0].equals("--explain"))) {
            return CliDiagnostics.printExplain(args.length > 1 ? args[1] : null, out, err);
        }
        if (args.length > 0 && (args[0].equals("-format") || args[0].equals("--format"))) {
            return Babblefmt.run(Arrays.copyOfRange(args, 1, args.length), in, out, err);
        }
        if (args.length > 0 && (args[0].equals("-axioms") || args[0].equals("--axioms"))) {
            return dumpAxioms(args, out, err);
        }
        if (args.length > 0 && (args[0].equals("-effects") || args[0].equals("--effects"))) {
            return dumpEffects(args, out, err, console);
        }
        if (args.length > 0 && (args[0].equals("-dev-server") || args[0].equals("--dev-server"))) {
            return org.babblelang.devserver.DevServerCli.run(
                    Arrays.copyOfRange(args, 1, args.length), out, err);
        }
        if (args.length > 0 && (args[0].equals("-test") || args[0].equals("--test"))) {
            return org.babblelang.testrunner.TestCli.run(
                    Arrays.copyOfRange(args, 1, args.length), out, err, console);
        }
        if (args.length > 0 && (args[0].equals("-lsp") || args[0].equals("--lsp"))) {
            return org.babblelang.lsp.LspMain.run(
                    Arrays.copyOfRange(args, 1, args.length),
                    System.in,
                    System.out,
                    System.err,
                    false);
        }
        if (args.length > 0 && (args[0].equals("-mcp") || args[0].equals("--mcp"))) {
            return org.babblelang.lsp.LspMain.run(
                    Arrays.copyOfRange(args, 1, args.length),
                    System.in,
                    System.out,
                    System.err,
                    true);
        }
        boolean keepAlive = false;
        Integer optLevel = null;
        List<Path> searchPath = new ArrayList<>();
        Boolean allowStdOverride = null;
        CliDiagnostics defaults = CliDiagnostics.fromDefaults(console);
        DiagnosticFormat errorFormat = defaults.format();
        ColorMode colorMode =
                ColorMode.parseOrDefault(
                        System.getProperty(org.babblelang.engine.EngineDiagnostics.COLOR_MODE),
                        ColorMode.AUTO);
        int maxErrors =
                CliDiagnostics.parseMaxErrors(
                        System.getProperty(org.babblelang.engine.EngineDiagnostics.MAX_ERRORS));
        boolean denyWarnings = defaults.denyWarnings();
        int first = 0;
        // Options come before the script: what follows it is the script's.
        for (; first < args.length && args[first].startsWith("-"); first++) {
            String opt = args[first];
            if (opt.startsWith("--error-format=") || opt.startsWith("-error-format=")) {
                String val = opt.substring(opt.indexOf('=') + 1);
                try {
                    errorFormat = DiagnosticFormat.parse(val);
                } catch (IllegalArgumentException e) {
                    err.println(e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
                continue;
            }
            if (opt.startsWith("--color=") || opt.startsWith("-color=")) {
                String val = opt.substring(opt.indexOf('=') + 1);
                try {
                    colorMode = ColorMode.parse(val);
                } catch (IllegalArgumentException e) {
                    err.println(e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
                continue;
            }
            if (opt.startsWith("--max-errors=") || opt.startsWith("-max-errors=")) {
                String val = opt.substring(opt.indexOf('=') + 1);
                try {
                    maxErrors = Math.max(0, Integer.parseInt(val.trim()));
                } catch (NumberFormatException e) {
                    err.println("Invalid --max-errors value: " + val);
                    err.flush();
                    return USAGE_ERROR;
                }
                continue;
            }
            switch (opt) {
                case "-keep-alive", "--keep-alive" -> keepAlive = true;
                case "-O0" -> optLevel = 0;
                case "-O1" -> optLevel = 1;
                case "-O2" -> optLevel = 2;
                case "-I" -> {
                    if (first + 1 >= args.length) {
                        err.println("-I needs a directory");
                        err.println(USAGE);
                        err.flush();
                        return USAGE_ERROR;
                    }
                    searchPath.add(Path.of(args[++first]));
                }
                case "-path", "--path" -> {
                    if (first + 1 >= args.length) {
                        err.println(opt + " needs a path list");
                        err.println(USAGE);
                        err.flush();
                        return USAGE_ERROR;
                    }
                    addPathEntries(args[++first], searchPath);
                }
                case "--no-std-override", "-no-std-override" -> allowStdOverride = false;
                case "--deny-warnings", "-deny-warnings", "-Werror", "--Werror" ->
                        denyWarnings = true;
                case "-help", "--help", "-h" -> {
                    out.println(USAGE);
                    out.flush();
                    return 0;
                }
                default -> {
                    err.println("Unknown option: " + opt);
                    err.println(USAGE);
                    err.flush();
                    return USAGE_ERROR;
                }
            }
        }
        String script = first < args.length ? args[first] : null;
        List<String> scriptArguments =
                script == null ? List.of() : Arrays.asList(args).subList(first + 1, args.length);
        boolean interactive = script == null || keepAlive;

        CliDiagnostics diagnostics =
                new CliDiagnostics(
                        errorFormat,
                        colorMode,
                        maxErrors,
                        console,
                        BabbleStackTrace.resolveMode(),
                        denyWarnings);
        Map<String, String> sourceCache = new LinkedHashMap<>();
        Path scriptRoot =
                script != null ? Path.of(script).toAbsolutePath().normalize().getParent() : null;
        SourceLookup sourceLookup = CliDiagnostics.buildSourceLookup(sourceCache, scriptRoot);

        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        if (optLevel != null) {
            engine.put(org.babblelang.compiler.BabbleCompiler.OPT_LEVEL, optLevel);
        }
        if (!searchPath.isEmpty()) {
            engine.put(BabbleScriptEngine.MODULE_PATH, searchPath);
        }
        if (allowStdOverride != null) {
            engine.put(BabbleScriptEngine.ALLOW_STD_OVERRIDE, allowStdOverride);
        }
        ScriptContext context = new SimpleScriptContext();
        Bindings bindings = engine.createBindings();
        bindings.put("args", JavaObject.of(new ArrayList<>(scriptArguments)));
        context.setBindings(bindings, ScriptContext.ENGINE_SCOPE);
        context.setWriter(out);
        // A script's errors and warnings go to the error stream; the interactive mode
        // shows everything in one place.
        PrintWriter errors = interactive ? out : err;
        context.setErrorWriter(errors);
        diagnostics.configureContext(context, sourceLookup);
        BabbleSession session = engine.newSession(context);

        int status = 0;
        if (script != null) {
            String source;
            try {
                source = Files.readString(Path.of(script));
            } catch (IOException e) {
                err.println(
                        "Cannot read "
                                + script
                                + ": "
                                + (e instanceof NoSuchFileException ? "no such file" : e));
                err.flush();
                return USAGE_ERROR;
            }
            sourceCache.put(script, source);
            status =
                    runScript(
                            session,
                            source,
                            script,
                            !interactive,
                            errors,
                            diagnostics,
                            sourceLookup);
            out.flush();
            errors.flush();
        }
        if (interactive) {
            interact(session, in, out, console, diagnostics, sourceCache);
            return 0;
        }
        return status;
    }

    /**
     * The interactive mode: with the line editor on a terminal, unless {@code
     * -Dbabble.lineEditing=false}; with plain lines otherwise, or if the terminal can't be used.
     */
    private static void interact(
            BabbleSession session,
            BufferedReader in,
            PrintWriter out,
            boolean console,
            CliDiagnostics diagnostics,
            Map<String, String> sourceCache)
            throws IOException {
        if (console && !"false".equals(System.getProperty("babble.lineEditing"))) {
            TerminalInput terminal = openTerminal(session);
            if (terminal != null) {
                try (terminal) {
                    new Repl(session, terminal, out, true, diagnostics, sourceCache).run();
                }
                return;
            }
        }
        new Repl(session, in, out, console, diagnostics, sourceCache).run();
    }

    private static TerminalInput openTerminal(BabbleSession session) {
        try {
            return TerminalInput.open(session, historyFile());
        } catch (IOException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * Where the interactive mode keeps its inputs: {@code -Dbabble.history=file}, else {@code
     * ~/.babble_history}.
     */
    static Path historyFile() {
        String file = System.getProperty("babble.history");
        return file != null
                ? Path.of(file)
                : Path.of(System.getProperty("user.home"), ".babble_history");
    }

    /**
     * {@code -compile main.ba [-target jvm|wasm-js|wasm-bare] [-o app.jar|app.wasm] [-root dir]
     * [-O0|-O1|-O2] [-dbg] [-wasm-opt]}: babblec.
     */
    private static int compile(String[] args, PrintWriter out, PrintWriter err, boolean console)
            throws IOException {
        Path main = null;
        Path output = null;
        Path root = null;
        Integer optLevel = null;
        List<Path> searchPath = new ArrayList<>();
        Boolean allowStdOverride = null;
        org.babblelang.analysis.model.CompilationTarget target =
                org.babblelang.analysis.model.CompilationTarget.JVM;
        boolean debug = false;
        boolean embedSourcesContent = true;
        boolean wasmOpt = false;
        org.babblelang.compiler.GpuMode gpuMode = org.babblelang.compiler.GpuMode.NONE;
        CliDiagnostics defaults = CliDiagnostics.fromDefaults(console);
        DiagnosticFormat errorFormat = defaults.format();
        ColorMode colorMode =
                ColorMode.parseOrDefault(
                        System.getProperty(org.babblelang.engine.EngineDiagnostics.COLOR_MODE),
                        ColorMode.AUTO);
        int maxErrors =
                CliDiagnostics.parseMaxErrors(
                        System.getProperty(org.babblelang.engine.EngineDiagnostics.MAX_ERRORS));
        boolean denyWarnings = defaults.denyWarnings();
        for (int i = 1; i < args.length; i++) {
            String option = args[i];
            if (option.startsWith("--error-format=") || option.startsWith("-error-format=")) {
                String val = option.substring(option.indexOf('=') + 1);
                try {
                    errorFormat = DiagnosticFormat.parse(val);
                } catch (IllegalArgumentException e) {
                    err.println(e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
            } else if (option.startsWith("--color=") || option.startsWith("-color=")) {
                String val = option.substring(option.indexOf('=') + 1);
                try {
                    colorMode = ColorMode.parse(val);
                } catch (IllegalArgumentException e) {
                    err.println(e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
            } else if (option.startsWith("--max-errors=") || option.startsWith("-max-errors=")) {
                String val = option.substring(option.indexOf('=') + 1);
                try {
                    maxErrors = Math.max(0, Integer.parseInt(val.trim()));
                } catch (NumberFormatException e) {
                    err.println("Invalid --max-errors value: " + val);
                    err.flush();
                    return USAGE_ERROR;
                }
            } else if ((option.equals("-o") || option.equals("-root")) && i + 1 < args.length) {
                Path value = Path.of(args[++i]);
                if (option.equals("-o")) {
                    output = value;
                } else {
                    root = value;
                }
            } else if (option.equals("-I") && i + 1 < args.length) {
                searchPath.add(Path.of(args[++i]));
            } else if ((option.equals("-path") || option.equals("--path")) && i + 1 < args.length) {
                addPathEntries(args[++i], searchPath);
            } else if (option.equals("--no-std-override") || option.equals("-no-std-override")) {
                allowStdOverride = false;
            } else if (option.equals("--deny-warnings")
                    || option.equals("-deny-warnings")
                    || option.equals("-Werror")
                    || option.equals("--Werror")) {
                denyWarnings = true;
            } else if ((option.equals("-target") || option.equals("--target"))
                    && i + 1 < args.length) {
                String tVal = args[++i];
                try {
                    target = org.babblelang.analysis.model.CompilationTarget.parse(tVal);
                } catch (IllegalArgumentException e) {
                    err.println("Error: " + e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
            } else if (option.startsWith("--gpu=") || option.startsWith("-gpu=")) {
                String gVal = option.substring(option.indexOf('=') + 1);
                try {
                    gpuMode = org.babblelang.compiler.GpuMode.parse(gVal);
                } catch (IllegalArgumentException e) {
                    err.println("Error: " + e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
            } else if ((option.equals("--gpu") || option.equals("-gpu")) && i + 1 < args.length) {
                String gVal = args[++i];
                try {
                    gpuMode = org.babblelang.compiler.GpuMode.parse(gVal);
                } catch (IllegalArgumentException e) {
                    err.println("Error: " + e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
            } else if (option.equals("-dbg") || option.equals("--dbg")) {
                debug = true;
            } else if (option.equals("--no-embed-sources") || option.equals("-no-embed-sources")) {
                embedSourcesContent = false;
            } else if (option.equals("-wasm-opt") || option.equals("--wasm-opt")) {
                wasmOpt = true;
            } else if (option.equals("-O0")) {
                optLevel = 0;
            } else if (option.equals("-O1")) {
                optLevel = 1;
            } else if (option.equals("-O2")) {
                optLevel = 2;
            } else if (!option.startsWith("-") && main == null) {
                main = Path.of(option);
            } else {
                err.println("Unknown option: " + option);
                err.println(USAGE);
                err.flush();
                return USAGE_ERROR;
            }
        }
        if (main == null) {
            err.println("-compile needs a script");
            err.println(USAGE);
            err.flush();
            return USAGE_ERROR;
        }
        Path directory = main.toAbsolutePath().normalize().getParent();
        if (root == null) {
            root = directory;
        }
        if (output == null) {
            String name = main.getFileName().toString();
            String stem = name.endsWith(".ba") ? name.substring(0, name.length() - 3) : name;
            String suffix = target.isWasm() ? ".wasm" : ".jar";
            output = directory.resolve(stem + suffix);
        }
        if (!Files.isRegularFile(main)) {
            err.println("Cannot read " + main + ": no such file");
            err.flush();
            return USAGE_ERROR;
        }
        CliDiagnostics diagnostics =
                new CliDiagnostics(
                        errorFormat,
                        colorMode,
                        maxErrors,
                        console,
                        BabbleStackTrace.resolveMode(),
                        denyWarnings);
        SourceLookup lookup = CliDiagnostics.buildSourceLookup(Map.of(), root);
        ScriptContext context = new SimpleScriptContext();
        context.setWriter(out);
        context.setErrorWriter(err);
        diagnostics.configureContext(context, lookup);
        try {
            if (target.isWasm()) {
                int count =
                        org.babblelang.compiler.Babblec.compileWasm(
                                main,
                                root,
                                output,
                                target,
                                context,
                                optLevel,
                                debug,
                                embedSourcesContent,
                                wasmOpt,
                                gpuMode,
                                searchPath,
                                allowStdOverride);
                out.println(
                        "Wrote " + output + ": " + count + (count == 1 ? " module" : " modules"));
            } else {
                org.babblelang.runtime.jvm.ProgramIndex index =
                        org.babblelang.compiler.Babblec.compile(
                                main,
                                root,
                                output,
                                context,
                                optLevel,
                                debug,
                                searchPath,
                                allowStdOverride);
                out.println(
                        "Wrote "
                                + output
                                + ": "
                                + index.modules().size()
                                + (index.modules().size() == 1 ? " module" : " modules"));
            }
            out.flush();
            return 0;
        } catch (TypeCheckException e) {
            // Its diagnostics are already written.
        } catch (ScriptException e) {
            diagnostics.printScriptException(e, lookup, err, false);
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
        } catch (IOException e) {
            if (wasmOpt) {
                err.println("Error: " + e.getMessage());
            } else {
                throw e;
            }
        }
        err.flush();
        return FAILED;
    }

    /** Runs a script as the first input of a session, and reports its error, if any. */
    private static int runScript(
            BabbleSession session,
            String source,
            String name,
            boolean last,
            PrintWriter errors,
            CliDiagnostics diagnostics,
            SourceLookup lookup) {
        if (BabbleSession.classify(source) == BabbleSession.Input.EMPTY) {
            return 0;
        }
        try {
            if (last) {
                session.evalLast(source, name);
            } else {
                session.eval(source, name);
            }
            return 0;
        } catch (TypeCheckException e) {
            // Its diagnostics are already written.
        } catch (ScriptException e) {
            diagnostics.printScriptException(e, lookup, errors, false);
        } catch (StackOverflowError e) {
            diagnostics.printStackOverflow(e, name, lookup, errors);
        }
        return FAILED;
    }

    /**
     * {@code -axioms [-O0|-O1|-O2] <class-or-package>}: dumps assumed/inferred axioms (BIP019
     * §5.1).
     */
    private static void addPathEntries(String raw, List<Path> out) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (String part : raw.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(Path.of(trimmed));
            }
        }
    }

    private static int dumpAxioms(String[] args, PrintWriter out, PrintWriter err) {
        String target = null;
        for (int i = 1; i < args.length; i++) {
            String opt = args[i];
            if (opt.equals("-O0") || opt.equals("-O1") || opt.equals("-O2")) {
                continue;
            }
            if (opt.equals("-help") || opt.equals("--help") || opt.equals("-h")) {
                out.println(USAGE);
                out.flush();
                return 0;
            }
            if (!opt.startsWith("-") && target == null) {
                target = opt;
            } else {
                err.println("Unknown option: " + opt);
                err.println(USAGE);
                err.flush();
                return USAGE_ERROR;
            }
        }
        if (target == null) {
            err.println("-axioms needs a class or package name");
            err.println(USAGE);
            err.flush();
            return USAGE_ERROR;
        }
        if (!org.babblelang.analysis.interop.AxiomDumper.dumpTarget(
                target, org.babblelang.analysis.interop.AxiomRegistry.standard(), out)) {
            err.println("Unknown class or package: " + target);
            err.flush();
            return USAGE_ERROR;
        }
        return 0;
    }

    private static int dumpEffects(
            String[] args, PrintWriter out, PrintWriter err, boolean console) {
        Integer optLevel = null;
        List<Path> searchPath = new ArrayList<>();
        Boolean allowStdOverride = null;
        CliDiagnostics defaults = CliDiagnostics.fromDefaults(console);
        DiagnosticFormat errorFormat = defaults.format();
        ColorMode colorMode =
                ColorMode.parseOrDefault(
                        System.getProperty(org.babblelang.engine.EngineDiagnostics.COLOR_MODE),
                        ColorMode.AUTO);
        int maxErrors =
                CliDiagnostics.parseMaxErrors(
                        System.getProperty(org.babblelang.engine.EngineDiagnostics.MAX_ERRORS));
        boolean denyWarnings = defaults.denyWarnings();
        String script = null;
        for (int i = 1; i < args.length; i++) {
            String opt = args[i];
            if (opt.startsWith("--error-format=") || opt.startsWith("-error-format=")) {
                String val = opt.substring(opt.indexOf('=') + 1);
                try {
                    errorFormat = DiagnosticFormat.parse(val);
                } catch (IllegalArgumentException e) {
                    err.println(e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
                continue;
            }
            if (opt.startsWith("--color=") || opt.startsWith("-color=")) {
                String val = opt.substring(opt.indexOf('=') + 1);
                try {
                    colorMode = ColorMode.parse(val);
                } catch (IllegalArgumentException e) {
                    err.println(e.getMessage());
                    err.flush();
                    return USAGE_ERROR;
                }
                continue;
            }
            if (opt.startsWith("--max-errors=") || opt.startsWith("-max-errors=")) {
                String val = opt.substring(opt.indexOf('=') + 1);
                try {
                    maxErrors = Math.max(0, Integer.parseInt(val.trim()));
                } catch (NumberFormatException e) {
                    err.println("Invalid --max-errors value: " + val);
                    err.flush();
                    return USAGE_ERROR;
                }
                continue;
            }
            switch (opt) {
                case "-O0" -> optLevel = 0;
                case "-O1" -> optLevel = 1;
                case "-O2" -> optLevel = 2;
                case "-I" -> {
                    if (i + 1 >= args.length) {
                        err.println("-I needs a directory");
                        err.println(USAGE);
                        err.flush();
                        return USAGE_ERROR;
                    }
                    searchPath.add(Path.of(args[++i]));
                }
                case "-path", "--path" -> {
                    if (i + 1 >= args.length) {
                        err.println(opt + " needs a path list");
                        err.println(USAGE);
                        err.flush();
                        return USAGE_ERROR;
                    }
                    addPathEntries(args[++i], searchPath);
                }
                case "--no-std-override", "-no-std-override" -> allowStdOverride = false;
                case "--deny-warnings", "-deny-warnings", "-Werror", "--Werror" ->
                        denyWarnings = true;
                case "-help", "--help", "-h" -> {
                    out.println(USAGE);
                    out.flush();
                    return 0;
                }
                default -> {
                    if (!opt.startsWith("-") && script == null) {
                        script = opt;
                    } else {
                        err.println("Unknown option: " + opt);
                        err.println(USAGE);
                        err.flush();
                        return USAGE_ERROR;
                    }
                }
            }
        }
        if (script == null) {
            err.println("-effects needs a script");
            err.println(USAGE);
            err.flush();
            return USAGE_ERROR;
        }
        Path scriptPath = Path.of(script);
        String source;
        try {
            source = Files.readString(scriptPath);
        } catch (IOException e) {
            err.println(
                    "Cannot read "
                            + script
                            + ": "
                            + (e instanceof NoSuchFileException ? "no such file" : e));
            err.flush();
            return USAGE_ERROR;
        }
        CliDiagnostics diagnostics =
                new CliDiagnostics(
                        errorFormat,
                        colorMode,
                        maxErrors,
                        console,
                        BabbleStackTrace.resolveMode(),
                        denyWarnings);
        Map<String, String> sourceCache = new LinkedHashMap<>();
        sourceCache.put(script, source);
        Path scriptRoot = scriptPath.toAbsolutePath().normalize().getParent();
        SourceLookup lookup = CliDiagnostics.buildSourceLookup(sourceCache, scriptRoot);

        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        ScriptContext context = engine.getContext();
        context.setWriter(out);
        context.setErrorWriter(err);
        diagnostics.configureContext(context, lookup);
        engine.put(ScriptEngine.FILENAME, script);
        engine.put(BabbleScriptEngine.MODE, "compile");
        if (optLevel != null) {
            engine.put(org.babblelang.compiler.BabbleCompiler.OPT_LEVEL, optLevel);
        }
        if (!searchPath.isEmpty()) {
            engine.put(BabbleScriptEngine.MODULE_PATH, searchPath);
        }
        if (allowStdOverride != null) {
            engine.put(BabbleScriptEngine.ALLOW_STD_OVERRIDE, allowStdOverride);
        }
        engine.put(org.babblelang.compiler.BabbleCompiler.EFFECTS_REPORT, "true");
        engine.put(org.babblelang.compiler.BabbleCompiler.EFFECTS_REPORT_WRITER, out);
        try {
            engine.compile(source);
            out.flush();
            return 0;
        } catch (TypeCheckException e) {
            // Its diagnostics are already written.
        } catch (ScriptException e) {
            diagnostics.printScriptException(e, lookup, err, false);
        } catch (StackOverflowError e) {
            diagnostics.printStackOverflow(e, script, lookup, err);
        }
        err.flush();
        return FAILED;
    }
}
