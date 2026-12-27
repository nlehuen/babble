package org.babblelang.tests;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.Babblec;
import org.babblelang.crib.CribMode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.wasm.WasmExecWorker;
import org.babblelang.testrunner.TestConfig;
import org.babblelang.testrunner.TestResultModel;
import org.babblelang.testrunner.TestResultModel.RunSnapshot;
import org.babblelang.testrunner.UnitTestRunner;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Layer 3 host capability harness ({@code BIP051-I5}, {@code BIP051-D7}, {@code BIP051-D24}, {@code
 * BIP088-I6}): runs {@code std/host_capabilities_test.ba} via {@link UnitTestRunner} across JVM and
 * Node.js {@code wasm-js} with parity, plus loopback TCP/UDP/HTTP and target-gating checks.
 */
public class StdHostCapabilitiesTestCase {
    private static Object invoke(ScriptRuntime rt, Object recv, String method, Object... a) {
        Callable fn = (Callable) Members.select(recv, method, method);
        return fn.call(rt, a, null, null);
    }

    private static boolean hasNode24() {
        try {
            Process p = new ProcessBuilder("node", "--version").start();
            String ver =
                    new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (p.waitFor() != 0 || !ver.startsWith("v")) {
                return false;
            }
            int major = Integer.parseInt(ver.substring(1).split("\\.")[0]);
            return major >= 24;
        } catch (Exception e) {
            return false;
        }
    }

    private static final boolean NODE_NEEDS_EXNREF_FLAG = detectNodeExnrefFlag();

    private static boolean detectNodeExnrefFlag() {
        try {
            Process p =
                    new ProcessBuilder("node", "--experimental-wasm-exnref", "-e", "0")
                            .redirectErrorStream(true)
                            .start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String runWasmJs(Path dir, String script, String... args) throws Exception {
        Path src = dir.resolve("main.ba");
        Files.writeString(src, script, StandardCharsets.UTF_8);
        Path wasm = dir.resolve("main.wasm");
        Babblec.compileWasm(
                src, dir, wasm, CompilationTarget.WASM_JS, new SimpleScriptContext(), 1, false);
        Path mjs = dir.resolve("main.mjs");
        java.util.List<String> cmd = new java.util.ArrayList<>(args.length + 3);
        cmd.add("node");
        if (NODE_NEEDS_EXNREF_FLAG) {
            cmd.add("--experimental-wasm-exnref");
        }
        cmd.add(mjs.toString());
        java.util.Collections.addAll(cmd, args);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = p.waitFor();
        Assertions.assertEquals(0, rc, "Node wasm-js failed (" + rc + "): " + out);
        return out.trim();
    }

    @Test
    public void testHostCapabilitiesSuiteAcrossJvmAndWasmJs() throws Exception {
        Path root = Path.of("src/test/babble").toAbsolutePath().normalize();
        TestConfig.Builder b = new TestConfig.Builder(root);
        b.targetPaths.add(root.resolve("std/host_capabilities_test.ba"));
        b.modes =
                WasmExecWorker.isNodeAvailable() && hasNode24()
                        ? List.of(CribMode.O1, CribMode.WASM_O1)
                        : List.of(CribMode.O1);
        b.parity = true;
        TestConfig cfg = b.build();

        try (UnitTestRunner runner = new UnitTestRunner()) {
            RunSnapshot snap =
                    runner.run(
                            cfg,
                            List.of("junit:std-host"),
                            Set.of(),
                            null,
                            UnitTestRunner.NOOP_LISTENER,
                            () -> false);
            Assertions.assertTrue(snap.ok(), () -> TestResultModel.formatTerminal(snap, false));
            Assertions.assertEquals(3, snap.summary().passed());
            Assertions.assertEquals(0, snap.summary().parityDivergences());
        }
    }

    @Test
    public void testJvmLoopbackTcpUdpAndHttp() throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        Module net = (Module) engine.eval("import(\"std/net\")");
        ScriptRuntime rt = engine.createRuntime(engine.getContext());
        Object netCap = net.getMember("net", false);
        Object httpCap = net.getMember("http", false);
        Callable sockAddrCtor = (Callable) net.getMember("SocketAddr", false);

        // 1a. Loopback TCP client (connect/write/read) against Java echo ServerSocket
        try (java.net.ServerSocket echoServer =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            int port = echoServer.getLocalPort();
            Thread serverThread =
                    new Thread(() -> {
                        try (java.net.Socket s = echoServer.accept()) {
                            byte[] buf = new byte[16];
                            int n = s.getInputStream().read(buf);
                            if (n > 0) {
                                s.getOutputStream().write(buf, 0, n);
                                s.getOutputStream().flush();
                            }
                        } catch (Exception ignored) {
                            // Expected/best-effort fallback; ignore.
                        }
                    });
            serverThread.start();
            Object peerAddr = sockAddrCtor.call(rt, new Object[] {"127.0.0.1", port}, null, null);
            Object client = invoke(rt, netCap, "connect", peerAddr, null);
            byte[] msg = "ping".getBytes(StandardCharsets.UTF_8);
            invoke(rt, client, "write", msg, 0, msg.length);
            invoke(rt, client, "flush");
            byte[] reply = new byte[16];
            int rn = ((Number) invoke(rt, client, "read", reply, 0, 16)).intValue();
            invoke(rt, client, "close");
            serverThread.join(3000);
            Assertions.assertEquals("ping", new String(reply, 0, rn, StandardCharsets.UTF_8));
        }

        // 1b. Loopback TCP listener (listen/accept) against Java Socket client
        Object bindAddr = sockAddrCtor.call(rt, new Object[] {"127.0.0.1", 0}, null, null);
        Object listener = invoke(rt, netCap, "listen", bindAddr);
        Object localAddr = invoke(rt, listener, "localAddr");
        int listenPort = ((Number) Members.select(localAddr, "port", "port")).intValue();
        Thread clientThread =
                new Thread(() -> {
                    try (java.net.Socket s = new java.net.Socket("127.0.0.1", listenPort)) {
                        s.getOutputStream().write("pong".getBytes(StandardCharsets.UTF_8));
                        s.getOutputStream().flush();
                    } catch (Exception ignored) {
                        // Expected/best-effort fallback; ignore.
                    }
                });
        clientThread.start();
        Object accepted = invoke(rt, listener, "accept");
        byte[] recvBuf = new byte[16];
        int an = ((Number) invoke(rt, accepted, "read", recvBuf, 0, 16)).intValue();
        invoke(rt, accepted, "close");
        invoke(rt, listener, "close");
        clientThread.join(3000);
        Assertions.assertEquals("pong", new String(recvBuf, 0, an, StandardCharsets.UTF_8));

        // 2. Loopback UDP send/recv
        Object udpA = invoke(rt, netCap, "bindUdp", bindAddr);
        Object udpB = invoke(rt, netCap, "bindUdp", bindAddr);
        Object addrB = invoke(rt, udpB, "localAddr");
        invoke(rt, udpA, "sendTo", "udp-ok".getBytes(StandardCharsets.UTF_8), addrB);
        Object pkt = invoke(rt, udpB, "recvFrom", 1024);
        byte[] pktBytes = (byte[]) Members.select(pkt, "data", "data");
        Assertions.assertEquals("udp-ok", new String(pktBytes, StandardCharsets.UTF_8));
        invoke(rt, udpA, "close");
        invoke(rt, udpB, "close");

        // 3. Loopback HTTP GET
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext(
                "/hello",
                ex -> {
                    byte[] body = "babble-http-ok".getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("X-Test", "yes");
                    ex.sendResponseHeaders(200, body.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(body);
                    }
                });
        http.start();
        try {
            int hp = http.getAddress().getPort();
            Object resp = invoke(rt, httpCap, "get", "http://127.0.0.1:" + hp + "/hello");
            Assertions.assertEquals(200, Members.select(resp, "status", "status"));
            Assertions.assertEquals("babble-http-ok", invoke(rt, resp, "text"));
            invoke(rt, resp, "close");
        } finally {
            http.stop(0);
        }
    }

    @Test
    public void testWasmJsLoopbackHttpViaStdTest(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeTrue(hasNode24(), "Node 24+ required for wasm-js host tests");
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext(
                "/wasm",
                ex -> {
                    byte[] body = "wasm-fetch-ok".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(201, body.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(body);
                    }
                });
        http.start();
        try {
            String url = "http://127.0.0.1:" + http.getAddress().getPort() + "/wasm";
            String script =
                    """
                    def sys = import("std/sys")
                    def net = import("std/net")
                    def test = import("std/test")
                    def host = import("std/test/host")
                    def u = sys.args.get(0)
                    def s = test.suite("wasm.http", fn (sb: mut test.SuiteBuilder): void -> (
                        sb.test("GET loopback returns 201", fn io (t: mut test.Context): void -> (
                            def resp = net.http.get(u)
                            t.assertEq(resp.status, 201)
                            t.assertEq(resp.text(), "wasm-fetch-ok")
                        ))
                    ))
                    host.runMain(freeze(list of test.Suite (s)), list of string ())
                    """;
            String out = runWasmJs(tempDir, script, url);
            Assertions.assertTrue(out.contains("PASS") && out.contains("1 passed"), out);
        } finally {
            http.stop(0);
        }
    }

    @Test
    public void testWasmBareCompileTimeGatingRejectsAmbientHostCapabilities(@TempDir Path tempDir)
            throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        ScriptContext ctx = new SimpleScriptContext();
        StringWriter err = new StringWriter();
        ctx.setErrorWriter(err);
        engine.setContext(ctx);
        Path main = tempDir.resolve("gate.ba");
        Files.writeString(main, "def io = import(\"std/io\")\ndef x = io.fs\n");
        Assertions.assertThrows(
                Exception.class,
                () ->
                        engine.compileProgramToHir(
                                FileModuleSource.INSTANCE,
                                main.toString(),
                                CompilationTarget.WASM_BARE));
        Assertions.assertTrue(
                err.toString().contains("No such export: fs"),
                "Expected compile-time target gating diagnostic, got: " + err);
    }

    @Test
    public void testFfiTargetSubmodulesAndGating(@TempDir Path tempDir) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        Module ffiJvm = (Module) engine.eval("import(\"std/ffi/jvm\")");
        ScriptRuntime rt = engine.createRuntime(engine.getContext());
        Assertions.assertEquals(true, invoke(rt, ffiJvm, "classExists", "java.lang.String"));
        Assertions.assertEquals(false, invoke(rt, ffiJvm, "classExists", "no.such.ClassName"));
        Assertions.assertEquals(
                "java.lang.String", invoke(rt, ffiJvm, "requireClassName", "java.lang.String"));

        Module ffiC = (Module) engine.eval("import(\"std/ffi/c\")");
        Object ptrNull = Members.select(ffiC.getMember("Ptr", false), "NULL", "NULL");
        Assertions.assertEquals(true, invoke(rt, ptrNull, "isNull"));
        Object libCls = ffiC.getMember("Library", false);
        Throwable thrown =
                Assertions.assertThrows(
                        Throwable.class, () -> invoke(rt, libCls, "open", "libc.so.6"));
        Assertions.assertTrue(
                thrown.toString().contains("UNSUPPORTED"),
                "Expected FfiError(UNSUPPORTED) on JDK 21, got: " + thrown);

        Assertions.assertThrows(Exception.class, () -> engine.eval("import(\"std/ffi/js\")"));
        Path jvmOnWasm = tempDir.resolve("jvm_on_wasm.ba");
        Files.writeString(jvmOnWasm, "def j = import(\"std/ffi/jvm\")\n");
        Assertions.assertThrows(
                Exception.class,
                () ->
                        engine.compileProgramToHir(
                                FileModuleSource.INSTANCE,
                                jvmOnWasm.toString(),
                                CompilationTarget.WASM_JS));

        if (hasNode24()) {
            String jsScript =
                    """
                    def js = import("std/ffi/js")
                    def test = import("std/test")
                    def host = import("std/test/host")
                    def s = test.suite("wasm.ffi.js", fn (sb: mut test.SuiteBuilder): void -> (
                        sb.test("js globals and jsonQuote", fn io (t: mut test.Context): void -> (
                            t.assertTrue(js.hasGlobal("Object"))
                            t.assertEq(js.typeofGlobal("Object"), "function")
                            t.assertEq(js.jsonQuote("hi"), "\\"hi\\"")
                        ))
                    ))
                    host.runMain(freeze(list of test.Suite (s)), list of string ())
                    """;
            String out = runWasmJs(tempDir, jsScript);
            Assertions.assertTrue(out.contains("PASS") && out.contains("1 passed"), out);
        }
    }
}
