package org.babblelang.runtime.wasm;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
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

    private static final byte[] STATIC_LOADER_BYTES =
            WasmJsGlueGen.staticLoader().getBytes(StandardCharsets.UTF_8);

    private static final String WORKER_JS =
            """
            const mjsCache = new Map();
            const MAX_MJS_CACHE = 64;
            let staticMod = null;

            async function handleRequest(req, payloadBytes) {
              if (req.initLoader) {
                const b64 = payloadBytes.toString('base64');
                staticMod = await import('data:text/javascript;base64,' + b64);
                return { ok: true, stdout: '', stderr: '', error: null };
              }
              const bytes = payloadBytes;
              const stdoutChunks = [];
              const stderrChunks = [];
              const args = Array.isArray(req.args) ? req.args : [];
              try {
                let mod;
                if (req.useStaticLoader) {
                  mod = staticMod;
                } else {
                  mod = mjsCache.get(req.mjsSource);
                  if (!mod) {
                    if (mjsCache.size >= MAX_MJS_CACHE) {
                      const oldest = mjsCache.keys().next().value;
                      mjsCache.delete(oldest);
                    }
                    const b64 = Buffer.from(req.mjsSource, 'utf8').toString('base64');
                    mod = await import('data:text/javascript;base64,' + b64);
                    mjsCache.set(req.mjsSource, mod);
                  }
                }
                await mod.runWasmBytes(bytes, {
                  args,
                  stdout: (s) => stdoutChunks.push(String(s)),
                  stderr: (s) => stderrChunks.push(String(s)),
                  siteTable: req.siteTable || undefined,
                  funcSymbols: req.funcSymbols || undefined,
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
              let chunks = [];
              let bufferedLen = 0;
              function peekHeader() {
                if (chunks.length > 1 && chunks[0].length < 8) {
                  chunks = [Buffer.concat(chunks, bufferedLen)];
                }
                return [chunks[0].readUInt32BE(0), chunks[0].readUInt32BE(4)];
              }
              function takeBytes(n) {
                if (chunks.length === 1 && chunks[0].length === n) {
                  const buf = chunks[0];
                  chunks = [];
                  bufferedLen = 0;
                  return buf;
                }
                const full = chunks.length === 1 ? chunks[0] : Buffer.concat(chunks, bufferedLen);
                const out = full.subarray(0, n);
                if (full.length === n) {
                  chunks = [];
                  bufferedLen = 0;
                } else {
                  chunks = [full.subarray(n)];
                  bufferedLen = full.length - n;
                }
                return out;
              }
              for await (const chunk of process.stdin) {
                chunks.push(chunk);
                bufferedLen += chunk.length;
                while (bufferedLen >= 8) {
                  const [headerLen, payloadLen] = peekHeader();
                  const totalLen = 8 + headerLen + payloadLen;
                  if (bufferedLen < totalLen) break;
                  const frame = takeBytes(totalLen);
                  const headerStr = frame.subarray(8, 8 + headerLen).toString('utf8');
                  const payloadBytes = payloadLen > 0 ? frame.subarray(8 + headerLen, totalLen) : Buffer.alloc(0);
                  let resp;
                  try {
                    const req = JSON.parse(headerStr);
                    resp = await handleRequest(req, payloadBytes);
                  } catch (e) {
                    resp = { ok: false, stdout: '', stderr: '', error: String(e) };
                  }
                  process.stdout.write(JSON.stringify(resp) + '\\n');
                }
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
    private BufferedOutputStream in;
    private BufferedReader out;
    private boolean staticLoaderInitialized;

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
        Map<String, Object> request = new LinkedHashMap<>();
        boolean useStatic = mjsSource == null || mjsSource.isEmpty();
        if (useStatic) {
            request.put("useStaticLoader", true);
        } else {
            request.put("mjsSource", mjsSource);
        }
        request.put("args", args != null ? args : List.of());
        return sendFrame(request, wasmBytes, useStatic, timeoutMs);
    }

    public synchronized RunOutcome runJs(
            byte[] wasmBytes,
            WasmJsGlueGen.DebugMetadata debugMetadata,
            List<String> args,
            long timeoutMs) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("useStaticLoader", true);
        if (debugMetadata != null) {
            String siteTable = debugMetadata.siteTableJson();
            if (siteTable != null && !siteTable.isEmpty() && !"[]".equals(siteTable)) {
                request.put("siteTable", siteTable);
            }
            String funcSymbols = debugMetadata.funcSymbolsJson();
            if (funcSymbols != null && !funcSymbols.isEmpty() && !"{}".equals(funcSymbols)) {
                request.put("funcSymbols", funcSymbols);
            }
        }
        request.put("args", args != null ? args : List.of());
        return sendFrame(request, wasmBytes, true, timeoutMs);
    }

    private RunOutcome sendFrame(
            Map<String, Object> request,
            byte[] wasmBytes,
            boolean needsStaticLoader,
            long timeoutMs) {
        try {
            ensureAlive();
            if (needsStaticLoader && !staticLoaderInitialized) {
                writeFrame(in, "{\"initLoader\":true}", STATIC_LOADER_BYTES);
                String initLine = readLineWithTimeout(timeoutMs);
                if (initLine == null) {
                    destroyProcess();
                    return new RunOutcome(
                            false, false, "", "", "Wasm worker failed during static loader init");
                }
                staticLoaderInitialized = true;
            }
            String json = JSON.std.asString(request);
            writeFrame(in, json, wasmBytes);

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

    private String readLineWithTimeout(long timeoutMs) throws IOException {
        BufferedReader currentOut = out;
        Future<String> readFuture = readerExec.submit(currentOut::readLine);
        try {
            return readFuture.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            readFuture.cancel(true);
            return null;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            readFuture.cancel(true);
            return null;
        } catch (ExecutionException ee) {
            throw new IOException("Wasm worker I/O error: " + ee.getCause(), ee.getCause());
        }
    }

    private static void writeFrame(OutputStream out, String headerJson, byte[] payload)
            throws IOException {
        byte[] headerBytes = headerJson.getBytes(StandardCharsets.UTF_8);
        int payloadLen = payload != null ? payload.length : 0;
        writeIntBE(out, headerBytes.length);
        writeIntBE(out, payloadLen);
        out.write(headerBytes);
        if (payloadLen > 0) {
            out.write(payload);
        }
        out.flush();
    }

    private static void writeIntBE(OutputStream out, int v) throws IOException {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private void ensureAlive() throws IOException {
        if (process != null && process.isAlive()) {
            return;
        }
        destroyProcess();
        ProcessBuilder pb = new ProcessBuilder(resolveNodeCommand());
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        this.process = pb.start();
        this.in = new BufferedOutputStream(process.getOutputStream(), 65536);
        this.out =
                new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        this.staticLoaderInitialized = false;
    }

    private void destroyProcess() {
        Process p = process;
        process = null;
        BufferedOutputStream w = in;
        in = null;
        BufferedReader r = out;
        out = null;
        staticLoaderInitialized = false;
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
