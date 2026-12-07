package org.babblelang.tests;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.babblelang.common.BabbleFrame;

/**
 * Persistent Node.js (V8) worker for fast WebAssembly 3.0 test execution ({@code BIP025-D10}).
 *
 * <p>Starts a single {@code node} subprocess per JVM that communicates over newline-delimited JSON
 * on stdin/stdout, compiling and executing {@code wasm-bare} and {@code wasm-js} modules with
 * {@code { builtins: ["js-string"] }} in ~1-3 ms per case with zero Maven dependencies.
 */
public final class NodeWasmRunner {
    public record RunOutcome(
            boolean ok,
            String stdout,
            String stderr,
            String error,
            String resultJson,
            List<BabbleFrame> frames) {
        public RunOutcome {
            frames = frames != null ? List.copyOf(frames) : List.of();
        }

        public RunOutcome(
                boolean ok, String stdout, String stderr, String error, String resultJson) {
            this(ok, stdout, stderr, error, resultJson, List.of());
        }
    }

    private static final String WORKER_JS =
            """
            const readline = require('readline');
            const rl = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
            const textDecoder = new TextDecoder('utf-16le');
            const mjsCache = new Map();

            async function handleRequest(req) {
              const bytes = Buffer.from(req.wasmBase64, 'base64');
              const stdoutChunks = [];
              const stderrChunks = [];
              const args = Array.isArray(req.args) ? req.args : [];
              try {
                if (req.mjsSource) {
                  // Execute generated app.mjs loader via cached dynamic data URL import
                  let mod = mjsCache.get(req.mjsSource);
                  if (!mod) {
                    const b64 = Buffer.from(req.mjsSource, 'utf8').toString('base64');
                    mod = await import('data:text/javascript;base64,' + b64);
                    mjsCache.set(req.mjsSource, mod);
                  }
                  const res = await mod.runWasmBytes(bytes, {
                    args,
                    stdout: (s) => stdoutChunks.push(String(s)),
                    stderr: (s) => stderrChunks.push(String(s)),
                    host: req.hostEval ? eval('(' + req.hostEval + ')') : undefined,
                    sourceMap: req.sourceMap || undefined,
                  });
                  return {
                    ok: true,
                    stdout: stdoutChunks.join(''),
                    stderr: stderrChunks.join(''),
                    error: null,
                    resultJson: res === undefined ? 'null' : JSON.stringify(res),
                  };
                }
                if (req.babbleBare) {
                  const wasmMod = await WebAssembly.compile(bytes);
                  const instance = await WebAssembly.instantiate(wasmMod, {});
                  const status = instance.exports._babble_run();
                  const readStr = (lenFn, charFn) => {
                    const n = lenFn();
                    if (n < 0) return null;
                    let s = '';
                    for (let i = 0; i < n; i++) s += String.fromCharCode(charFn(i));
                    return s;
                  };
                  if (status !== 0) {
                    const err = readStr(instance.exports._babble_error_len, instance.exports._babble_error_char);
                    return { ok: false, stdout: '', stderr: '', error: err || 'Uncaught Babble exception', resultJson: 'null' };
                  }
                  const res = readStr(instance.exports._babble_result_len, instance.exports._babble_result_char);
                  return { ok: true, stdout: '', stderr: '', error: null, resultJson: JSON.stringify(res) };
                }
                const compileOpts = req.jsStringBuiltins ? { builtins: ['js-string'] } : undefined;
                const wasmMod = compileOpts
                  ? await WebAssembly.compile(bytes, compileOpts)
                  : await WebAssembly.compile(bytes);
                const imports = {};
                if (req.babbleEnv) {
                  imports['babble:env'] = {
                    write_stdout: (s) => stdoutChunks.push(String(s)),
                    write_stderr: (s) => stderrChunks.push(String(s)),
                    now_ms: () => BigInt(Date.now()),
                    args_count: () => args.length,
                    arg_at: (i) => args[i] ?? '',
                  };
                }
                const instance = await WebAssembly.instantiate(wasmMod, imports);
                const exportName = req.exportName || '_start';
                const fn = instance.exports[exportName];
                if (typeof fn !== 'function') {
                  throw new Error('Missing Wasm export: ' + exportName);
                }
                const callArgs = (req.callArgs || []).map(a =>
                  (a && typeof a === 'object' && a.__bigint !== undefined) ? BigInt(a.__bigint) : a
                );
                const ret = fn(...callArgs);
                const encodedRet = typeof ret === 'bigint' ? ret.toString() : ret;
                return {
                  ok: true,
                  stdout: stdoutChunks.join(''),
                  stderr: stderrChunks.join(''),
                  error: null,
                  resultJson: encodedRet === undefined ? 'null' : JSON.stringify(encodedRet),
                };
              } catch (err) {
                const msg = (err && err.babbleMessage) ? err.babbleMessage
                  : (err && err.stack) ? err.stack
                  : (err && err.message) ? err.message : String(err);
                const frames = (err && Array.isArray(err.babbleFrames)) ? err.babbleFrames : [];
                return {
                  ok: false,
                  stdout: stdoutChunks.join(''),
                  stderr: stderrChunks.join(''),
                  error: msg,
                  resultJson: 'null',
                  frames,
                };
              }
            }

            (async () => {
              for await (const line of rl) {
                if (!line.trim()) continue;
                let resp;
                try {
                  const req = JSON.parse(line);
                  resp = await handleRequest(req);
                } catch (e) {
                  resp = { ok: false, stdout: '', stderr: '', error: String(e), resultJson: 'null' };
                }
                process.stdout.write(JSON.stringify(resp) + '\\n');
              }
            })();
            """;

    private static final int MAX_WORKERS =
            Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
    private static final ArrayBlockingQueue<Worker> POOL = new ArrayBlockingQueue<>(MAX_WORKERS);
    private static final AtomicInteger CREATED_WORKERS = new AtomicInteger();
    private static final Set<Process> LIVE_PROCESSES = ConcurrentHashMap.newKeySet();

    static {
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(() -> {
                            for (Process p : LIVE_PROCESSES) {
                                if (p.isAlive()) {
                                    p.destroyForcibly();
                                }
                            }
                        }));
    }

    private static volatile Boolean nodeAvailable;
    private static volatile Boolean supportsExnrefFlag;
    private static volatile Integer nodeMajorVersion;

    /** Returns the major version of {@code node} on PATH, or {@code -1} if unavailable. */
    public static int nodeMajorVersion() {
        Integer cached = nodeMajorVersion;
        if (cached != null) {
            return cached;
        }
        synchronized (NodeWasmRunner.class) {
            if (nodeMajorVersion != null) {
                return nodeMajorVersion;
            }
            int parsed = -1;
            try {
                Process p = new ProcessBuilder("node", "-v").redirectErrorStream(true).start();
                String out =
                        new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                                .trim();
                if (p.waitFor() == 0 && out.startsWith("v")) {
                    int dot = out.indexOf('.');
                    parsed = Integer.parseInt(dot > 1 ? out.substring(1, dot) : out.substring(1));
                }
            } catch (Exception ignored) {
                parsed = -1;
            }
            nodeMajorVersion = parsed;
            return parsed;
        }
    }

    private static boolean hasExnrefFlag() {
        Boolean cached = supportsExnrefFlag;
        if (cached != null) {
            return cached;
        }
        synchronized (NodeWasmRunner.class) {
            if (supportsExnrefFlag != null) {
                return supportsExnrefFlag;
            }
            try {
                Process p =
                        new ProcessBuilder("node", "--experimental-wasm-exnref", "-e", "")
                                .redirectErrorStream(true)
                                .start();
                supportsExnrefFlag = (p.waitFor() == 0);
            } catch (Exception e) {
                supportsExnrefFlag = false;
            }
            return supportsExnrefFlag;
        }
    }

    /**
     * Builds a {@link ProcessBuilder} for {@code node} with {@code --experimental-wasm-exnref}
     * appended automatically on Node versions that require it (such as Node 24).
     */
    public static ProcessBuilder nodeProcess(String... args) {
        List<String> cmd = new ArrayList<>(args.length + 2);
        cmd.add("node");
        if (hasExnrefFlag()) {
            cmd.add("--experimental-wasm-exnref");
        }
        for (String a : args) {
            cmd.add(a);
        }
        return new ProcessBuilder(cmd);
    }

    private static final class Worker {
        final Process process;
        final BufferedWriter in;
        final BufferedReader out;

        Worker() throws IOException {
            ProcessBuilder pb = nodeProcess("-e", WORKER_JS);
            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
            this.process = pb.start();
            LIVE_PROCESSES.add(this.process);
            this.in =
                    new BufferedWriter(
                            new OutputStreamWriter(
                                    process.getOutputStream(), StandardCharsets.UTF_8));
            this.out =
                    new BufferedReader(
                            new InputStreamReader(
                                    process.getInputStream(), StandardCharsets.UTF_8));
        }

        boolean isAlive() {
            return process.isAlive();
        }

        void destroy() {
            LIVE_PROCESSES.remove(process);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private NodeWasmRunner() {}

    public static boolean isNodeAvailable() {
        Boolean cached = nodeAvailable;
        if (cached != null) {
            return cached;
        }
        synchronized (NodeWasmRunner.class) {
            if (nodeAvailable != null) {
                return nodeAvailable;
            }
            try {
                Process p = new ProcessBuilder("node", "-v").redirectErrorStream(true).start();
                int code = p.waitFor();
                nodeAvailable = (code == 0);
            } catch (Exception e) {
                nodeAvailable = false;
            }
            return nodeAvailable;
        }
    }

    public static RunOutcome runBare(byte[] wasmBytes, String exportName, List<Object> callArgs) {
        return runBare(wasmBytes, exportName, callArgs, false);
    }

    public static RunOutcome runBare(
            byte[] wasmBytes, String exportName, List<Object> callArgs, boolean jsStringBuiltins) {
        List<Object> args = new ArrayList<>(callArgs.size());
        for (Object arg : callArgs) {
            if (arg instanceof Long l) {
                args.add(Map.of("__bigint", String.valueOf(l)));
            } else if (arg instanceof Number || arg instanceof Boolean) {
                args.add(arg);
            } else {
                args.add(String.valueOf(arg));
            }
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("wasmBase64", Base64.getEncoder().encodeToString(wasmBytes));
        request.put("exportName", exportName);
        request.put("jsStringBuiltins", jsStringBuiltins);
        request.put("callArgs", args);
        return send(toJson(request));
    }

    /**
     * Executes a Babble-compiled {@code wasm-bare} module (zero imports) via {@code _babble_run}.
     */
    public static RunOutcome runBabbleBare(byte[] wasmBytes) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("wasmBase64", Base64.getEncoder().encodeToString(wasmBytes));
        request.put("babbleBare", true);
        return send(toJson(request));
    }

    public static RunOutcome runJs(
            byte[] wasmBytes, String mjsSource, List<String> args, String hostEvalJs) {
        return runJs(wasmBytes, mjsSource, args, hostEvalJs, null);
    }

    public static RunOutcome runJs(
            byte[] wasmBytes,
            String mjsSource,
            List<String> args,
            String hostEvalJs,
            String sourceMapJson) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("wasmBase64", Base64.getEncoder().encodeToString(wasmBytes));
        request.put("mjsSource", mjsSource);
        if (hostEvalJs != null) {
            request.put("hostEval", hostEvalJs);
        }
        if (sourceMapJson != null && !sourceMapJson.isEmpty()) {
            request.put("sourceMap", sourceMapJson);
        }
        request.put("args", args != null ? args : List.of());
        return send(toJson(request));
    }

    private static Worker borrowWorker() throws IOException {
        Worker w = POOL.poll();
        if (w != null) {
            if (w.isAlive()) {
                return w;
            }
            w.destroy();
            CREATED_WORKERS.decrementAndGet();
        }
        while (true) {
            int current = CREATED_WORKERS.get();
            if (current < MAX_WORKERS) {
                if (CREATED_WORKERS.compareAndSet(current, current + 1)) {
                    try {
                        return new Worker();
                    } catch (IOException | RuntimeException e) {
                        CREATED_WORKERS.decrementAndGet();
                        throw e;
                    }
                }
                continue;
            }
            try {
                w = POOL.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for NodeWasmRunner worker", e);
            }
            if (w.isAlive()) {
                return w;
            }
            w.destroy();
            CREATED_WORKERS.decrementAndGet();
        }
    }

    private static RunOutcome send(String requestJson) {
        Worker w = null;
        boolean healthy = false;
        try {
            w = borrowWorker();
            w.in.write(requestJson);
            w.in.write('\n');
            w.in.flush();
            String line = w.out.readLine();
            if (line == null) {
                throw new IllegalStateException("NodeWasmRunner worker terminated unexpectedly");
            }
            healthy = true;
            return parseResponse(line);
        } catch (IOException e) {
            throw new RuntimeException("NodeWasmRunner I/O error: " + e.getMessage(), e);
        } finally {
            if (w != null) {
                if (healthy && w.isAlive()) {
                    if (!POOL.offer(w)) {
                        w.destroy();
                        CREATED_WORKERS.decrementAndGet();
                    }
                } else {
                    w.destroy();
                    CREATED_WORKERS.decrementAndGet();
                }
            }
        }
    }

    private static RunOutcome parseResponse(String json) {
        Map<String, Object> map;
        try {
            map = JSON.std.mapFrom(json);
        } catch (IOException e) {
            throw new IllegalStateException("Unreadable Node.js worker answer: " + json, e);
        }
        boolean ok = Boolean.TRUE.equals(map.get("ok"));
        String stdout = map.get("stdout") instanceof String s ? s : "";
        String stderr = map.get("stderr") instanceof String s ? s : "";
        String error = map.get("error") instanceof String s ? s : null;
        String resultJson = map.get("resultJson") instanceof String s ? s : "null";
        List<BabbleFrame> frames = new ArrayList<>();
        Object rawFrames = map.get("frames");
        if (rawFrames instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> fm) {
                    String mod = fm.get("module") instanceof String s ? s : "<input>";
                    String sym = fm.get("symbol") instanceof String s ? s : "<module>";
                    int line = fm.get("line") instanceof Number n ? n.intValue() : 0;
                    boolean inlined = Boolean.TRUE.equals(fm.get("inlined"));
                    frames.add(new BabbleFrame(mod, sym, line, inlined));
                }
            }
        }
        return new RunOutcome(ok, stdout, stderr, error, resultJson, frames);
    }

    private static String toJson(Map<String, Object> request) {
        try {
            return JSON.std.asString(request);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot render a Node.js worker request", e);
        }
    }
}
