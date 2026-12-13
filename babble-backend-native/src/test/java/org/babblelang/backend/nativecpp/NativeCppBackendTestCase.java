package org.babblelang.backend.nativecpp;

import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.script.SimpleScriptContext;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.Babblec;
import org.babblelang.engine.TypeCheckException;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit and end-to-end toolchain tests for {@code babble-backend-native} ({@code BIP050-I1}): {@code
 * --emit-cpp} directory & single-file source dumps, {@code IrTier.CPP} inspection, portability
 * diagnostics, multi-module linking, and native executable execution.
 */
public class NativeCppBackendTestCase {

    private record ExecResult(int exitCode, String stdout, String stderr) {}

    private static ExecResult runBinary(Path binary, Map<String, String> extraEnv)
            throws Exception {
        ProcessBuilder pb = new ProcessBuilder(binary.toAbsolutePath().toString());
        if (extraEnv != null) {
            pb.environment().putAll(extraEnv);
        }
        Process p = pb.start();
        String stdout;
        String stderr;
        try (InputStream out = p.getInputStream();
                InputStream err = p.getErrorStream()) {
            stdout = new String(out.readAllBytes(), StandardCharsets.UTF_8);
            stderr = new String(err.readAllBytes(), StandardCharsets.UTF_8);
        }
        int code = p.waitFor();
        return new ExecResult(code, stdout.replace("\r\n", "\n"), stderr.replace("\r\n", "\n"));
    }

    @Test
    public void testEmitCppDirectoryBundleAndCompileScript(@TempDir Path tmp) throws Exception {
        Path mainBa = tmp.resolve("hello.ba");
        Files.writeString(
                mainBa,
                """
                def fib = fn (n: int): int -> (
                    if n <= 1 then (n) else (recurse(n - 1) + recurse(n - 2))
                )
                println("fib(10) = ", fib(10))
                """,
                StandardCharsets.UTF_8);

        Path outDir = tmp.resolve("cpp_dump");
        SimpleScriptContext ctx = new SimpleScriptContext();
        int modules =
                Babblec.compileNative(
                        mainBa,
                        tmp,
                        outDir,
                        true,
                        ctx,
                        2,
                        false,
                        true,
                        List.of(),
                        null,
                        AotRequest.NativeOptions.DEFAULTS);
        Assertions.assertEquals(1, modules);

        Path programCpp = outDir.resolve("program.cpp");
        Path rtHpp = outDir.resolve("babble_rt.hpp");
        Path compileSh = outDir.resolve("compile.sh");
        Assertions.assertTrue(Files.isRegularFile(programCpp));
        Assertions.assertTrue(Files.isRegularFile(rtHpp));
        Assertions.assertTrue(Files.isRegularFile(compileSh));

        String cppText = Files.readString(programCpp, StandardCharsets.UTF_8);
        Assertions.assertTrue(cppText.contains("#include \"babble_rt.hpp\""));
        Assertions.assertTrue(cppText.contains("noexcept"), "fib is pure nothrow");

        // Compile via generated compile.sh and run the resulting native executable
        Path outBin = outDir.resolve("hello_bin");
        ProcessBuilder pb = new ProcessBuilder("/bin/sh", compileSh.toString(), outBin.toString());
        pb.redirectErrorStream(true);
        Process compileProc = pb.start();
        String compileLog;
        try (InputStream in = compileProc.getInputStream()) {
            compileLog = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertEquals(0, compileProc.waitFor(), compileLog);

        ExecResult run = runBinary(outBin, Map.of());
        Assertions.assertEquals(0, run.exitCode(), run.stderr());
        Assertions.assertEquals("fib(10) = 55\n", run.stdout());
    }

    @Test
    public void testEmitCppSingleFileModeAndDebugLineDirectives(@TempDir Path tmp)
            throws Exception {
        Path mainBa = tmp.resolve("dbg_demo.ba");
        Files.writeString(
                mainBa,
                """
                def sq = fn (x: int): int -> (x * x)
                println(sq(9))
                """,
                StandardCharsets.UTF_8);
        Path outCpp = tmp.resolve("single/dbg_demo.cpp");
        Babblec.compileNative(
                mainBa,
                tmp,
                outCpp,
                true,
                new SimpleScriptContext(),
                1,
                true,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "rc", null, null));

        Assertions.assertTrue(Files.isRegularFile(outCpp));
        Assertions.assertTrue(Files.isRegularFile(outCpp.getParent().resolve("babble_rt.hpp")));
        String cpp = Files.readString(outCpp, StandardCharsets.UTF_8);
        Assertions.assertTrue(cpp.contains("#line "), "Expected #line directives under -dbg");
    }

    @Test
    public void testMultiModuleStaticImportsCompileAndRunNatively(@TempDir Path tmp)
            throws Exception {
        Files.writeString(
                tmp.resolve("math_util.ba"),
                """
                export def scale: int = 7
                export def mulAdd = fn (x: int, y: int): int -> (x * scale + y)
                """,
                StandardCharsets.UTF_8);
        Path main = tmp.resolve("app.ba");
        Files.writeString(
                main,
                """
                def m = import("math_util.ba")
                println(m.mulAdd(6, 0), " ", m.scale)
                """,
                StandardCharsets.UTF_8);
        Path outExe = tmp.resolve("app.com");
        int count =
                Babblec.compileNative(
                        main,
                        tmp,
                        outExe,
                        false,
                        new SimpleScriptContext(),
                        2,
                        false,
                        true,
                        List.of(),
                        null,
                        AotRequest.NativeOptions.DEFAULTS);
        Assertions.assertEquals(2, count);
        ExecResult res = runBinary(outExe, Map.of());
        Assertions.assertEquals(0, res.exitCode(), res.stderr());
        Assertions.assertEquals("42 7\n", res.stdout());
    }

    @Test
    public void testIrDumpableTargetsAndPortabilityRejection(@TempDir Path tmp) throws Exception {
        CppProgramLinker.LinkResult ok =
                NativeAotCompiler.compileInMemory(
                        """
                        def sumTail = fn (n: int, acc: long): long -> (
                            if n <= 0 then (acc) else (recurse(n - 1, acc + n))
                        )
                        println(sumTail(10, 0L))
                        """,
                        "tail.ba",
                        Map.of(),
                        null,
                        NativeCompileOptions.defaults(2, true));
        Assertions.assertTrue(ok.ok(), () -> ok.errors().toString());
        Assertions.assertEquals(IrTier.CPP, ok.model().tier());
        String fnDump = ok.model().printCanonical(new IrTarget.Fn("sumTail"));
        Assertions.assertTrue(fnDump.contains("BABBLE_MUSTTAIL"));
        Assertions.assertTrue(fnDump.contains("noexcept"));
        Assertions.assertFalse(fnDump.contains("#include \"babble_rt.hpp\""));
        String topDump = ok.model().printCanonical(new IrTarget.TopLevel());
        Assertions.assertTrue(topDump.contains("m0_init"));

        // Non-portable java.* call fails with clean target native diagnostic
        Path bad = tmp.resolve("bad_java.ba");
        Files.writeString(
                bad, "println(java.lang.System.lineSeparator())\n", StandardCharsets.UTF_8);
        SimpleScriptContext errCtx = new SimpleScriptContext();
        StringWriter errSw = new StringWriter();
        errCtx.setErrorWriter(new PrintWriter(errSw));
        TypeCheckException ex =
                Assertions.assertThrows(
                        TypeCheckException.class,
                        () ->
                                Babblec.compileNative(
                                        bad,
                                        tmp,
                                        tmp.resolve("bad.com"),
                                        true,
                                        errCtx,
                                        1,
                                        false,
                                        true,
                                        List.of(),
                                        null,
                                        AotRequest.NativeOptions.DEFAULTS));
        Assertions.assertTrue(
                ex.getMessage()
                        .contains("Not supported on target native: java.lang.System.lineSeparator"),
                ex.getMessage());
    }

    @Test
    public void testToolchainOptionsValidation() {
        CosmoToolchain.ResolvedCompiler fakeGxx =
                new CosmoToolchain.ResolvedCompiler("g++", false, false);
        NativeCompileOptions v3Opts =
                new NativeCompileOptions(
                        false, true, true, 2, "host", "x86-64-v3", "rc", "g++", null);
        List<String> cmd =
                CosmoToolchain.buildCompileCommand(
                        fakeGxx,
                        v3Opts,
                        Path.of("/tmp/program.cpp"),
                        Path.of("/tmp"),
                        Path.of("/tmp/out"));
        Assertions.assertTrue(cmd.contains("-std=c++17"));
        Assertions.assertTrue(cmd.contains("-O2"));
        Assertions.assertTrue(cmd.contains("-g"));
        Assertions.assertTrue(cmd.contains("-fwrapv"));
        Assertions.assertTrue(cmd.contains("-fno-rtti"));
        Assertions.assertTrue(cmd.contains("-march=x86-64-v3"));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeCompileOptions(
                                false, false, true, 1, "pdp11", "baseline", "rc", null, null));
    }
}
