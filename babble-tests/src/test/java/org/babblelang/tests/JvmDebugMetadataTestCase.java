package org.babblelang.tests;

import com.sun.jdi.Bootstrap;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StackFrame;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.ClassPrepareRequest;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.babblelang.Main;
import org.babblelang.backend.jvm.CompiledBabbleScript;
import org.babblelang.backend.jvm.JvmAotCompiler;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.DebugIndex;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Verifies {@code BIP062-I4} JVM debug-profile metadata: {@code LocalVariableTable}, JSR-45 SMAP
 * {@code SourceDebugExtension}, per-module {@code .debug} resources, inline frame expansion,
 * Release vs {@code -dbg} parity, and multi-frame stack traces.
 */
public class JvmDebugMetadataTestCase {

    @TempDir Path tempDir;

    @Test
    public void devModeEmitsLocalVariableTableWithoutSyntheticTemps() throws Exception {
        BabbleScriptEngine engine = compiledEngine(1, true);
        String source =
                """
                def compute = fn (alpha: int, beta: double): double -> (
                    def total: double = alpha + beta
                    var acc: long = 10L
                    acc = acc + 1L
                    total + acc
                )
                compute(2, 3.5)
                """;
        CompiledBabbleScript script = (CompiledBabbleScript) engine.compile(source);
        Map<String, List<String>> localsByMethod = readLocalVariables(script.getClassBytes());
        List<String> computeLocals =
                localsByMethod.entrySet().stream()
                        .filter(e -> e.getKey().contains("compute"))
                        .flatMap(e -> e.getValue().stream())
                        .toList();
        Assertions.assertTrue(
                computeLocals.contains("alpha"), "Expected param alpha in LVT: " + localsByMethod);
        Assertions.assertTrue(
                computeLocals.contains("beta"), "Expected param beta in LVT: " + localsByMethod);
        Assertions.assertTrue(
                computeLocals.contains("total"), "Expected local total in LVT: " + localsByMethod);
        Assertions.assertTrue(
                computeLocals.contains("acc"),
                "Expected 2-slot local acc in LVT: " + localsByMethod);
        for (List<String> names : localsByMethod.values()) {
            for (String name : names) {
                Assertions.assertFalse(
                        name.startsWith("$"),
                        "Synthetic temp must not leak into LVT: " + name + " in " + localsByMethod);
            }
        }
    }

    @Test
    public void releaseModeOmitsLocalVariableTableAndSmap() throws Exception {
        BabbleScriptEngine engine = compiledEngine(1, false);
        String source =
                """
                def boom = fn (x: int): int! -> (
                    100 mod x
                )
                def outer = fn (n: int): int! -> ( boom(n) )
                outer(1)
                """;
        CompiledBabbleScript script = (CompiledBabbleScript) engine.compile(source);
        for (byte[] bytes : script.getClasses().values()) {
            Assertions.assertTrue(
                    readLocalVariables(bytes).isEmpty(),
                    "Release mode must omit LocalVariableTable on Babble classes");
            Assertions.assertNull(
                    readSmap(bytes), "Release mode must omit SourceDebugExtension SMAP");
        }
        Assertions.assertTrue(
                script.debugIndex().isEmpty(), "Release mode must produce empty DebugIndex");
    }

    @Test
    public void inlinedFailureEmitsSmapAndExpandsInlinedFramesInDebugMode() throws Exception {
        BabbleScriptEngine engine = compiledEngine(1, true);
        String source =
                """
                def boom = fn (x: int): int! -> (
                    100 mod x
                )
                def caller = fn (n: int): int! -> ( boom(n) )
                caller(0)
                """;
        CompiledBabbleScript script = (CompiledBabbleScript) engine.compile(source);
        String smap = readSmap(script.getClassBytes());
        Assertions.assertNotNull(smap, "Debug mode should emit JSR-45 SMAP for inlined call");
        Assertions.assertTrue(smap.startsWith("SMAP\n"), smap);
        Assertions.assertTrue(smap.contains("*S Babble\n"), smap);
        Assertions.assertFalse(
                script.debugIndex().isEmpty(), "Debug mode should populate DebugIndex");

        DiagnosticScriptException ex =
                Assertions.assertThrows(DiagnosticScriptException.class, script::eval);
        List<BabbleFrame> frames = ex.frames();
        Assertions.assertFalse(frames.isEmpty(), "Expected Babble frames");
        Assertions.assertTrue(
                frames.stream().anyMatch(f -> f.symbolName().equals("boom") && f.inlined()),
                "Expected inlined boom frame in "
                        + frames
                        + "\nSMAP:\n"
                        + smap
                        + "\nINLINES:\n"
                        + script.debugIndex().inlines()
                        + "\nSPANS:\n"
                        + script.debugIndex().spans());
        Assertions.assertTrue(
                frames.stream().anyMatch(f -> f.symbolName().equals("caller")),
                "Expected caller frame in " + frames);
    }

    @Test
    public void crossModuleInlinedReleaseAttributesCallerLineAndDbgExpandsBothModules()
            throws Exception {
        Path lib = tempDir.resolve("mathlib.ba");
        Path main = tempDir.resolve("main.ba");
        Files.writeString(
                lib,
                """
                ;; pad line 1
                ;; pad line 2
                ;; pad line 3
                ;; pad line 4
                ;; pad line 5
                ;; pad line 6
                ;; pad line 7
                ;; pad line 8
                ;; pad line 9
                export def check = fn (x: int): int! -> (
                    100 mod x
                )
                """,
                StandardCharsets.UTF_8);
        Files.writeString(
                main,
                """
                def m = import("mathlib.ba")
                def run = fn (v: int): int! -> ( m.check(v) )
                run(0)
                """,
                StandardCharsets.UTF_8);

        Path releaseJar = tempDir.resolve("release.jar");
        Path dbgJar = tempDir.resolve("dbg.jar");
        compileJar(main, releaseJar, false);
        compileJar(main, dbgJar, true);

        // Release JAR must not contain .debug resources or LVTs on Babble classes.
        Assertions.assertTrue(
                listJarEntriesWithSuffix(releaseJar, DebugIndex.EXTENSION).isEmpty(),
                "Release JAR must omit .debug resources");
        List<String> dbgEntries = listJarEntriesWithSuffix(dbgJar, DebugIndex.EXTENSION);
        Assertions.assertFalse(dbgEntries.isEmpty(), "-dbg JAR must bundle .debug resources");

        // Release JAR run: must never report line 11 (from mathlib.ba) as if it were in main.ba!
        RunResult relRun = runJar(releaseJar);
        Assertions.assertNotEquals(0, relRun.exitCode());
        Assertions.assertFalse(
                relRun.stderr().contains("main.ba:11"),
                "Release cross-module inline must not leak callee line into main.ba:\n"
                        + relRun.stderr());
        Assertions.assertTrue(
                relRun.stderr().contains("zero") || relRun.stderr().contains("/ by zero"),
                "Expected error message in release stderr:\n" + relRun.stderr());

        // -dbg JAR run: must expand [inlined] frame pointing to mathlib.ba AND caller in main.ba.
        RunResult dbgRun = runJar(dbgJar);
        Assertions.assertNotEquals(0, dbgRun.exitCode());
        Assertions.assertTrue(
                dbgRun.stderr().contains("mathlib.ba"),
                "Expected mathlib.ba in -dbg stack trace:\n" + dbgRun.stderr());
        Assertions.assertTrue(
                dbgRun.stderr().contains("main.ba"),
                "Expected main.ba in -dbg stack trace:\n" + dbgRun.stderr());
    }

    @Test
    public void compileDirectoryTracksDebugResourcesInEmittedClasses() throws Exception {
        Path srcDir = tempDir.resolve("src");
        Path outDir = tempDir.resolve("out");
        Files.createDirectories(srcDir);
        Files.writeString(
                srcDir.resolve("app.ba"),
                """
                def boom = fn (x: int): int! -> (
                    100 mod x
                )
                boom(1)
                """,
                StandardCharsets.UTF_8);

        AotRequest req =
                AotRequest.classDirectory(
                        srcDir, outDir, List.of(), null, null, 1, true, true, List.of(), null, null,
                        null);
        AotResult res = JvmAotCompiler.compileDirectory(req);
        boolean foundDebug = false;
        for (Set<String> paths : res.emittedClassesByModule().values()) {
            for (String rel : paths) {
                if (rel.endsWith(DebugIndex.EXTENSION)) {
                    foundDebug = true;
                    Assertions.assertTrue(
                            Files.exists(outDir.resolve(rel)),
                            "Expected emitted .debug file on disk: " + rel);
                }
            }
        }
        Assertions.assertTrue(
                foundDebug,
                "compileDirectory with debug=true must track .debug files in emittedClasses");
    }

    @Test
    public void selfTailCallStackDepthParityBetweenInterpreterAndJvm() throws Exception {
        String source =
                """
                def countdown = fn (n: int): int! -> (
                    if n == 0 then ( 100 mod n ) else ( recurse(n - 1) )
                )
                countdown(200)
                """;
        BabbleScriptEngine interp =
                (BabbleScriptEngine) new BabbleScriptEngineFactory().getScriptEngine();
        interp.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
        DiagnosticScriptException iEx =
                Assertions.assertThrows(DiagnosticScriptException.class, () -> interp.eval(source));

        BabbleScriptEngine jvm = compiledEngine(1, true);
        DiagnosticScriptException jEx =
                Assertions.assertThrows(DiagnosticScriptException.class, () -> jvm.eval(source));

        long iCountdown =
                iEx.frames().stream().filter(f -> f.symbolName().equals("countdown")).count();
        long jCountdown =
                jEx.frames().stream().filter(f -> f.symbolName().equals("countdown")).count();
        Assertions.assertEquals(
                1, iCountdown, "Interpreter TCO must keep O(1) frame: " + iEx.frames());
        Assertions.assertEquals(1, jCountdown, "JVM TCO must keep O(1) frame: " + jEx.frames());
    }

    @Test
    public void liveJdwpJdiSeesBabbleLocalsAndSmapStratum() throws Exception {
        Path main = tempDir.resolve("jdi_probe.ba");
        Files.writeString(
                main,
                """
                def add = fn (x: int, y: int): int -> ( x + y )
                export def compute = fn io (alpha: int, beta: int): int -> (
                    var total = 0
                    var i = 0
                    while i < 2 then (
                        total = add(total, alpha + beta)
                        i = i + 1
                    )
                    println(total)
                    total
                )
                compute(10 + args.size(), 11)
                """);
        Path dbgJar = tempDir.resolve("jdi_probe.jar");
        compileJar(main, dbgJar, true);

        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process proc =
                new ProcessBuilder(
                                javaBin,
                                "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:0",
                                "-jar",
                                dbgJar.toString())
                        .redirectErrorStream(true)
                        .start();
        VirtualMachine vm = null;
        try {
            BufferedReader br =
                    new BufferedReader(
                            new java.io.InputStreamReader(
                                    proc.getInputStream(), StandardCharsets.UTF_8));
            String listenLine = br.readLine();
            Assertions.assertNotNull(listenLine, "JDWP failed to announce listening address");
            int colon = listenLine.lastIndexOf(':');
            Assertions.assertTrue(colon > 0, "Unexpected JDWP announcement: " + listenLine);
            String port = listenLine.substring(colon + 1).trim();

            AttachingConnector connector =
                    Bootstrap.virtualMachineManager().attachingConnectors().stream()
                            .filter(c -> c.name().contains("SocketAttach"))
                            .findFirst()
                            .orElseThrow();
            Map<String, Connector.Argument> args = connector.defaultArguments();
            args.get("hostname").setValue("127.0.0.1");
            args.get("port").setValue(port);
            vm = connector.attach(args);
            vm.setDefaultStratum("Babble");

            ClassPrepareRequest cpr = vm.eventRequestManager().createClassPrepareRequest();
            cpr.addClassFilter("babble.*");
            cpr.enable();
            vm.resume();

            boolean hitBreakpoint = false;
            String observedSource = null;
            Set<String> observedLocals = new java.util.HashSet<>();
            long deadline = System.currentTimeMillis() + 15_000L;
            while (!hitBreakpoint && System.currentTimeMillis() < deadline) {
                EventSet set = vm.eventQueue().remove(5000);
                if (set == null) {
                    break;
                }
                for (Event ev : set) {
                    if (ev instanceof ClassPrepareEvent cpe) {
                        ReferenceType rt = cpe.referenceType();
                        for (Method m : rt.methods()) {
                            if (m.name().contains("compute") && !m.isNative() && !m.isAbstract()) {
                                List<Location> locs;
                                try {
                                    locs = m.allLineLocations("Babble", null);
                                } catch (com.sun.jdi.AbsentInformationException ignored) {
                                    continue;
                                }
                                if (!locs.isEmpty()) {
                                    Location target = locs.get(locs.size() - 1);
                                    BreakpointRequest bp =
                                            vm.eventRequestManager()
                                                    .createBreakpointRequest(target);
                                    bp.enable();
                                }
                            }
                        }
                    } else if (ev instanceof BreakpointEvent bpe) {
                        StackFrame frame = bpe.thread().frame(0);
                        observedSource = frame.location().sourceName("Babble");
                        for (LocalVariable lv : frame.visibleVariables()) {
                            observedLocals.add(lv.name());
                        }
                        hitBreakpoint = true;
                        bpe.request().disable();
                    } else if (ev instanceof VMDeathEvent || ev instanceof VMDisconnectEvent) {
                        deadline = 0;
                    }
                }
                set.resume();
            }
            Assertions.assertTrue(hitBreakpoint, "JDI never hit breakpoint inside compute()");
            Assertions.assertEquals(
                    "jdi_probe.ba", observedSource, "JDI Babble stratum source name mismatch");
            Assertions.assertTrue(
                    observedLocals.contains("alpha") && observedLocals.contains("beta"),
                    "JDI must expose real Babble local variable names, got: " + observedLocals);
            for (String local : observedLocals) {
                Assertions.assertFalse(
                        local.contains("$"),
                        "JDI should not expose synthetic $ temp in LVT: " + observedLocals);
            }
        } finally {
            if (vm != null) {
                try {
                    vm.dispose();
                } catch (Exception ignored) {
                    // Expected/best-effort fallback; ignore.
                }
            }
            proc.destroyForcibly();
            proc.waitFor();
        }
    }

    private BabbleScriptEngine compiledEngine(int optLevel, boolean debug) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) new BabbleScriptEngineFactory().getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.COMPILE);
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        engine.put(BabbleCompiler.DEBUG, debug);
        return engine;
    }

    private void compileJar(Path main, Path jar, boolean debug) throws Exception {
        List<String> args = new ArrayList<>();
        args.add("-compile");
        args.add("-O1");
        if (debug) {
            args.add("-dbg");
        }
        args.add(main.toString());
        args.add("-root");
        args.add(tempDir.toString());
        args.add("-o");
        args.add(jar.toString());
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status =
                Main.run(
                        args.toArray(String[]::new),
                        new BufferedReader(new StringReader("")),
                        new PrintWriter(out),
                        new PrintWriter(err),
                        false);
        Assertions.assertEquals(0, status, "babblec failed: " + err);
    }

    private record RunResult(int exitCode, String stdout, String stderr) {}

    private static RunResult runJar(Path jar) throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process proc = new ProcessBuilder(javaBin, "-jar", jar.toString()).start();
        String stdout;
        String stderr;
        try (BufferedReader outR =
                        new BufferedReader(
                                new InputStreamReader(
                                        proc.getInputStream(), StandardCharsets.UTF_8));
                BufferedReader errR =
                        new BufferedReader(
                                new InputStreamReader(
                                        proc.getErrorStream(), StandardCharsets.UTF_8))) {
            stdout = outR.lines().reduce("", (a, b) -> a + b + "\n");
            stderr = errR.lines().reduce("", (a, b) -> a + b + "\n");
        }
        int code = proc.waitFor();
        return new RunResult(code, stdout, stderr);
    }

    private static List<String> listJarEntriesWithSuffix(Path jarPath, String suffix)
            throws Exception {
        List<String> result = new ArrayList<>();
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry e = entries.nextElement();
                if (e.getName().endsWith(suffix)) {
                    result.add(e.getName());
                }
            }
        }
        return result;
    }

    private static Map<String, List<String>> readLocalVariables(byte[] classBytes) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        new ClassReader(classBytes)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String name, String desc, String sig, String[] ex) {
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visitLocalVariable(
                                            String vn,
                                            String vd,
                                            String vs,
                                            Label start,
                                            Label end,
                                            int idx) {
                                        result.computeIfAbsent(name, k -> new ArrayList<>())
                                                .add(vn);
                                    }
                                };
                            }
                        },
                        0);
        return result;
    }

    private static String readSmap(byte[] classBytes) {
        String[] smap = {null};
        new ClassReader(classBytes)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public void visitSource(String source, String debug) {
                                smap[0] = debug;
                            }
                        },
                        0);
        return smap[0];
    }
}
