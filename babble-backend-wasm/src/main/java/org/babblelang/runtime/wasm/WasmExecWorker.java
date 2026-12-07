package org.babblelang.runtime.wasm;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Isolated, timeout-enforced, bounded-cache Node.js (V8) subprocess runner for optional {@code
 * wasm-O1}/{@code wasm-O2} execution inside a {@code -crib} worker JVM ({@code BIP041-D8}).
 *
 * <p>Fixes two hazards of long-lived Wasm execution: caps the JS {@code mjsCache} at 64 entries
 * (FIFO/LRU eviction) and enforces a hard per-case wall-clock timeout via {@link
 * Process#destroyForcibly()}, transparently respawning a fresh Node subprocess on the next call.
 */
public final class WasmExecWorker implements Closeable {

    public record RunOutcome(
            boolean ok,
            boolean timedOut,
            String stdout,
            String stderr,
            String error,
            String errorCode,
            List<org.babblelang.common.BabbleFrame> frames) {
        public RunOutcome(
                boolean ok, boolean timedOut, String stdout, String stderr, String error) {
            this(ok, timedOut, stdout, stderr, error, null, List.of());
        }
    }

    private static final String WORKER_JS =
            """
            const readline = require('readline');
            const rl = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
            const mjsCache = new Map();
            const MAX_MJS_CACHE = 64;

            async function handleRequest(req) {
              const bytes = Buffer.from(req.wasmBase64, 'base64');
              const stdoutChunks = [];
              const stderrChunks = [];
              const args = Array.isArray(req.args) ? req.args : [];
              try {
                let mod = mjsCache.get(req.mjsSource);
                if (!mod) {
                  if (mjsCache.size >= MAX_MJS_CACHE) {
                    const oldest = mjsCache.keys().next().value;
                    mjsCache.delete(oldest);
                  }
                  const b64 = Buffer.from(req.mjsSource, 'utf8').toString('base64');
                  mod = await import('data:text/javascript;base64,' + b64);
                  mjsCache.set(req.mjsSource, mod);
                }
                await mod.runWasmBytes(bytes, {
                  args,
                  stdout: (s) => stdoutChunks.push(String(s)),
                  stderr: (s) => stderrChunks.push(String(s)),
                });
                return {
                  ok: true,
                  stdout: stdoutChunks.join(''),
                  stderr: stderrChunks.join(''),
                  error: null,
                };
              } catch (err) {
                const msg = (err && err.babbleMessage) ? err.babbleMessage
                  : (err && err.stack) ? err.stack
                  : (err && err.message) ? err.message : String(err);
                return {
                  ok: false,
                  stdout: stdoutChunks.join(''),
                  stderr: stderrChunks.join(''),
                  error: msg,
                  errorCode: (err && err.babbleCode) ? String(err.babbleCode) : null,
                  frames: (err && Array.isArray(err.babbleFrames)) ? err.babbleFrames : [],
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
                  resp = { ok: false, stdout: '', stderr: '', error: String(e) };
                }
                process.stdout.write(JSON.stringify(resp) + '\\n');
              }
            })();
            """;

    private static volatile Boolean nodeAvailable;
    private static volatile List<String> nodeBaseCmd;

    private final ExecutorService readerExec =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "crib-wasm-reader");
                t.setDaemon(true);
                return t;
            });
    private Process process;
    private BufferedWriter in;
    private BufferedReader out;

    public static boolean isNodeAvailable() {
        Boolean cached = nodeAvailable;
        if (cached != null) {
            return cached;
        }
        synchronized (WasmExecWorker.class) {
            if (nodeAvailable != null) {
                return nodeAvailable;
            }
            try {
                Process p = new ProcessBuilder("node", "-v").redirectErrorStream(true).start();
                boolean finished = p.waitFor(5, TimeUnit.SECONDS);
                nodeAvailable = finished && p.exitValue() == 0;
                if (!finished) {
                    p.destroyForcibly();
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                nodeAvailable = false;
            }
            return nodeAvailable;
        }
    }

    private static List<String> resolveNodeCommand() {
        List<String> cached = nodeBaseCmd;
        if (cached != null) {
            return cached;
        }
        synchronized (WasmExecWorker.class) {
            if (nodeBaseCmd != null) {
                return nodeBaseCmd;
            }
            boolean supportsExnrefFlag = false;
            try {
                Process p =
                        new ProcessBuilder("node", "--experimental-wasm-exnref", "-e", "0")
                                .redirectErrorStream(true)
                                .start();
                boolean finished = p.waitFor(5, TimeUnit.SECONDS);
                supportsExnrefFlag = finished && p.exitValue() == 0;
                if (!finished) {
                    p.destroyForcibly();
                }
            } catch (Exception ignored) {
                if (ignored instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                supportsExnrefFlag = false;
            }
            nodeBaseCmd =
                    supportsExnrefFlag
                            ? List.of("node", "--experimental-wasm-exnref", "-e", WORKER_JS)
                            : List.of("node", "-e", WORKER_JS);
            return nodeBaseCmd;
        }
    }

    public synchronized RunOutcome runJs(
            byte[] wasmBytes, String mjsSource, List<String> args, long timeoutMs) {
        try {
            ensureAlive();
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("wasmBase64", Base64.getEncoder().encodeToString(wasmBytes));
            request.put("mjsSource", mjsSource);
            request.put("args", args != null ? args : List.of());
            String json = JSON.std.asString(request);

            in.write(json);
            in.write('\n');
            in.flush();

            BufferedReader currentOut = out;
            Future<String> readFuture = readerExec.submit(currentOut::readLine);
            String line;
            try {
                line = readFuture.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                readFuture.cancel(true);
                destroyProcess();
                return new RunOutcome(
                        false, true, "", "", "Timed out after " + timeoutMs + "ms in Wasm worker");
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                readFuture.cancel(true);
                destroyProcess();
                return new RunOutcome(false, true, "", "", "Interrupted waiting for Wasm worker");
            } catch (ExecutionException ee) {
                destroyProcess();
                return new RunOutcome(
                        false, false, "", "", "Wasm worker I/O error: " + ee.getCause());
            }

            if (line == null) {
                Integer exitCode = waitExitCodeBriefly(process);
                destroyProcess();
                String detail =
                        exitCode != null
                                ? "Wasm worker exited unexpectedly (exit code " + exitCode + ")"
                                : "Wasm worker exited unexpectedly";
                return new RunOutcome(false, false, "", "", detail);
            }
            Map<String, Object> map;
            try {
                map = JSON.std.mapFrom(line);
            } catch (IOException e) {
                destroyProcess();
                return new RunOutcome(
                        false, false, "", "", "Unreadable Wasm worker answer: " + e.getMessage());
            }
            boolean ok = Boolean.TRUE.equals(map.get("ok"));
            String stdout = map.get("stdout") instanceof String s ? s : "";
            String stderr = map.get("stderr") instanceof String s ? s : "";
            String error = map.get("error") instanceof String s ? s : null;
            String errorCode = map.get("errorCode") instanceof String s ? s : null;
            List<org.babblelang.common.BabbleFrame> frames = List.of();
            if (map.get("frames") instanceof List<?> rawFrames && !rawFrames.isEmpty()) {
                List<org.babblelang.common.BabbleFrame> parsed =
                        new java.util.ArrayList<>(rawFrames.size());
                for (Object item : rawFrames) {
                    if (item instanceof Map<?, ?> fm) {
                        String mod = fm.get("module") instanceof String ms ? ms : "<input>";
                        String sym = fm.get("symbol") instanceof String ss ? ss : "<module>";
                        int frameLine = fm.get("line") instanceof Number ln ? ln.intValue() : 0;
                        boolean inl = Boolean.TRUE.equals(fm.get("inlined"));
                        parsed.add(new org.babblelang.common.BabbleFrame(mod, sym, frameLine, inl));
                    }
                }
                frames = List.copyOf(parsed);
            }
            return new RunOutcome(ok, false, stdout, stderr, error, errorCode, frames);
        } catch (IOException e) {
            destroyProcess();
            return new RunOutcome(false, false, "", "", "Wasm worker I/O error: " + e.getMessage());
        }
    }

    private static Integer waitExitCodeBriefly(Process p) {
        if (p == null) {
            return null;
        }
        try {
            if (p.waitFor(200, TimeUnit.MILLISECONDS)) {
                return p.exitValue();
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    private void ensureAlive() throws IOException {
        if (process != null && process.isAlive()) {
            return;
        }
        destroyProcess();
        ProcessBuilder pb = new ProcessBuilder(resolveNodeCommand());
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        this.process = pb.start();
        this.in =
                new BufferedWriter(
                        new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        this.out =
                new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }

    private void destroyProcess() {
        Process p = process;
        process = null;
        BufferedWriter w = in;
        in = null;
        BufferedReader r = out;
        out = null;
        if (p != null) {
            if (p.isAlive()) {
                p.destroyForcibly();
                try {
                    p.waitFor(200, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (w != null) {
            try {
                w.close();
            } catch (IOException ignored) {
                // Best-effort close during worker teardown.
            }
        }
        if (r != null) {
            try {
                r.close();
            } catch (IOException ignored) {
                // Best-effort close during worker teardown.
            }
        }
    }

    @Override
    public synchronized void close() {
        destroyProcess();
        readerExec.shutdownNow();
    }
}
