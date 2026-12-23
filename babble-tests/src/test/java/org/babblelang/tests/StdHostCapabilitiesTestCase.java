package org.babblelang.tests;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.compiler.Babblec;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Layer 3 host capability harness ({@code BIP051-I5}, {@code BIP051-D7}, {@code BIP051-D24}): tests
 * real {@code @TempDir} filesystem I/O, {@code std/sys}, {@code std/time}, loopback TCP/UDP, and
 * loopback HTTP across JVM and Node.js {@code wasm-js}.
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
    public void testJvmFilesystemCapabilities(@TempDir Path tempDir) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        Module io = (Module) engine.eval("import(\"std/io\")");
        ScriptRuntime rt = engine.createRuntime(engine.getContext());
        Object fs = io.getMember("fs", false);

        Path sub = tempDir.resolve("nested/dir");
        invoke(rt, fs, "mkdirs", sub.toString());
        Assertions.assertTrue((Boolean) invoke(rt, fs, "isDir", sub.toString()));

        Path file = sub.resolve("hello.txt");
        invoke(rt, fs, "writeText", file.toString(), "Hello Babble\nLine 2");
        Assertions.assertTrue((Boolean) invoke(rt, fs, "exists", file.toString()));
        Assertions.assertTrue((Boolean) invoke(rt, fs, "isFile", file.toString()));
        Assertions.assertEquals(
                "Hello Babble\nLine 2", invoke(rt, fs, "readText", file.toString()));

        Object stat = invoke(rt, fs, "stat", file.toString());
        Assertions.assertTrue(((Number) Members.select(stat, "size", "size")).longValue() > 0L);
        Assertions.assertTrue((Boolean) Members.select(stat, "isFile", "isFile"));

        @SuppressWarnings("unchecked")
        List<String> entries = (List<String>) invoke(rt, fs, "listDir", sub.toString());
        Assertions.assertEquals(List.of("hello.txt"), entries);

        Path renamed = sub.resolve("renamed.txt");
        invoke(rt, fs, "rename", file.toString(), renamed.toString());
        Assertions.assertFalse((Boolean) invoke(rt, fs, "exists", file.toString()));
        Assertions.assertTrue((Boolean) invoke(rt, fs, "exists", renamed.toString()));

        // Streamed openWrite (append) + openRead + close
        Object writer = invoke(rt, fs, "openWrite", renamed.toString(), true);
        byte[] extra = "\nLine 3".getBytes(StandardCharsets.UTF_8);
        invoke(rt, writer, "write", extra, 0, extra.length);
        invoke(rt, writer, "flush");
        invoke(rt, writer, "close");
        Assertions.assertEquals(
                "Hello Babble\nLine 2\nLine 3", invoke(rt, fs, "readText", renamed.toString()));

        Assertions.assertTrue((Boolean) invoke(rt, fs, "remove", renamed.toString()));
        Assertions.assertFalse((Boolean) invoke(rt, fs, "exists", renamed.toString()));
    }

    @Test
    public void testJvmSysAndTimeCapabilities() throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        Module sys = (Module) engine.eval("import(\"std/sys\")");
        Module time = (Module) engine.eval("import(\"std/time\")");
        ScriptRuntime rt = engine.createRuntime(engine.getContext());

        Object info = invoke(rt, sys, "runtimeInfo");
        Assertions.assertEquals("jvm", Members.select(info, "target", "target"));
        Assertions.assertTrue(
                ((Number) Members.select(info, "cpuCount", "cpuCount")).intValue() >= 1);

        Object env = sys.getMember("env", false);
        @SuppressWarnings("unchecked")
        Map<String, String> allEnv = (Map<String, String>) invoke(rt, env, "all");
        Assertions.assertFalse(allEnv.isEmpty());
        String firstKey = allEnv.keySet().iterator().next();
        Assertions.assertEquals(allEnv.get(firstKey), invoke(rt, env, "get", firstKey));

        byte[] rand = (byte[]) invoke(rt, sys, "secureRandomBytes", 16);
        Assertions.assertEquals(16, rand.length);

        Object clock = time.getMember("clock", false);
        Object t0 = invoke(rt, clock, "now");
        long epoch0 = ((Number) invoke(rt, clock, "epochMillis")).longValue();
        Assertions.assertTrue(epoch0 > 1_600_000_000_000L);
        Object durCls = time.getMember("Duration", false);
        Object d5ms = invoke(rt, durCls, "millis", 5L);
        invoke(rt, clock, "sleep", d5ms);
        Object t1 = invoke(rt, clock, "now");
        Object elapsed = invoke(rt, t1, "since", t0);
        Assertions.assertTrue(((Number) invoke(rt, elapsed, "inNanos")).longValue() >= 0L);

        // BIP083-D6: homeDir, cacheDir, and stopwatch
        String home = (String) invoke(rt, sys, "homeDir");
        Assertions.assertNotNull(home);
        Assertions.assertFalse(home.isEmpty());
        String cache = (String) invoke(rt, sys, "cacheDir", "babble-test");
        Assertions.assertNotNull(cache);
        Assertions.assertTrue(cache.endsWith("babble-test"));
        Object sw = invoke(rt, time, "stopwatch", clock);
        Assertions.assertTrue(((Number) invoke(rt, sw, "elapsedMillis")).doubleValue() >= 0.0);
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
    public void testWasmJsHostFsSysTimeAndLoopbackHttp(@TempDir Path tempDir) throws Exception {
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
            Path f = tempDir.resolve("wasm_io.txt");
            String script =
                    """
                    def sys = import("std/sys")
                    def time = import("std/time")
                    def io = import("std/io")
                    def net = import("std/net")
                    def p = sys.args.get(0)
                    def u = sys.args.get(1)
                    io.writeText(p, "from-wasm")
                    def txt = io.readText(p)
                    def st = io.fs.stat(p)
                    def resp = net.http.get(u)
                    def t0 = time.clock.now()
                    def sw = time.stopwatch()
                    def rnd = sys.secureRandomBytes(8)
                    def home = sys.homeDir() otherwise ""
                    def cache = sys.cacheDir("babble-test") otherwise ""
                    def rawOk = io.rawStdout.write((array of byte)(0), 0, 0) == 0 and io.rawStderr.write((array of byte)(0), 0, 0) == 0
                    print(txt, "|", st.size, "|", resp.status, "|", resp.text(), "|", rnd.size(), "|", t0.monotonicNanos >= 0L, "|", sw.elapsedMillis() >= 0.0, "|", home.length() > 0, "|", cache.endsWith("babble-test"), "|", rawOk)
                    """;
            String out = runWasmJs(tempDir, script, f.toString(), url);
            Assertions.assertEquals(
                    "from-wasm|9|201|wasm-fetch-ok|8|true|true|true|true|true", out);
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
        // 1. std/ffi/jvm on JVM
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        Module ffiJvm = (Module) engine.eval("import(\"std/ffi/jvm\")");
        ScriptRuntime rt = engine.createRuntime(engine.getContext());
        Assertions.assertEquals(true, invoke(rt, ffiJvm, "classExists", "java.lang.String"));
        Assertions.assertEquals(false, invoke(rt, ffiJvm, "classExists", "no.such.ClassName"));
        Assertions.assertEquals(
                "java.lang.String", invoke(rt, ffiJvm, "requireClassName", "java.lang.String"));

        // 2. std/ffi/c on JDK 21: typed surface present, Library.open throws FfiError(UNSUPPORTED)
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

        // 3. Target gating: std/ffi/js is rejected on JVM, std/ffi/jvm is rejected on wasm-js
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

        // 4. std/ffi/js on Node 24 wasm-js
        if (hasNode24()) {
            String jsScript =
                    """
                    def js = import("std/ffi/js")
                    print(js.hasGlobal("Object"), "|", js.typeofGlobal("Object"), "|", js.jsonQuote("hi"))
                    """;
            String out = runWasmJs(tempDir, jsScript);
            Assertions.assertEquals("true|function|\"hi\"", out);
        }
    }
}
