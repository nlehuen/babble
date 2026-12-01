package org.babblelang.runtime.wasm;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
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
            boolean ok, boolean timedOut, String stdout, String stderr, String error) {}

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
            StringBuilder json = new StringBuilder(512);
            json.append("{\"wasmBase64\":\"")
                    .append(Base64.getEncoder().encodeToString(wasmBytes))
                    .append("\",\"mjsSource\":");
            appendJsonString(json, mjsSource);
            json.append(",\"args\":[");
            if (args != null) {
                for (int i = 0; i < args.size(); i++) {
                    if (i > 0) json.append(',');
                    appendJsonString(json, args.get(i));
                }
            }
            json.append("]}");

            in.write(json.toString());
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
            Map<String, Object> map = parseFlatJsonObject(line);
            boolean ok = Boolean.TRUE.equals(map.get("ok"));
            String stdout = map.get("stdout") instanceof String s ? s : "";
            String stderr = map.get("stderr") instanceof String s ? s : "";
            String error = map.get("error") instanceof String s ? s : null;
            return new RunOutcome(ok, false, stdout, stderr, error);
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
            }
        }
        if (r != null) {
            try {
                r.close();
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    public synchronized void close() {
        destroyProcess();
        readerExec.shutdownNow();
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        if (s != null) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
        }
        sb.append('"');
    }

    private static Map<String, Object> parseFlatJsonObject(String json) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        int len = json.length();
        int[] idx = {0};
        skipWs(json, idx, len);
        if (idx[0] >= len || json.charAt(idx[0]) != '{') {
            return map;
        }
        idx[0]++;
        while (idx[0] < len) {
            skipWs(json, idx, len);
            if (idx[0] >= len || json.charAt(idx[0]) == '}') {
                break;
            }
            String key = readJsonString(json, idx, len);
            skipWs(json, idx, len);
            if (idx[0] < len && json.charAt(idx[0]) == ':') {
                idx[0]++;
            }
            skipWs(json, idx, len);
            Object value = readJsonValue(json, idx, len);
            map.put(key, value);
            skipWs(json, idx, len);
            if (idx[0] < len && json.charAt(idx[0]) == ',') {
                idx[0]++;
            }
        }
        return map;
    }

    private static void skipWs(String s, int[] idx, int len) {
        while (idx[0] < len && Character.isWhitespace(s.charAt(idx[0]))) {
            idx[0]++;
        }
    }

    private static Object readJsonValue(String s, int[] idx, int len) {
        if (idx[0] >= len) {
            return null;
        }
        char c = s.charAt(idx[0]);
        if (c == '"') {
            return readJsonString(s, idx, len);
        }
        if (s.startsWith("true", idx[0])) {
            idx[0] += 4;
            return Boolean.TRUE;
        }
        if (s.startsWith("false", idx[0])) {
            idx[0] += 5;
            return Boolean.FALSE;
        }
        if (s.startsWith("null", idx[0])) {
            idx[0] += 4;
            return null;
        }
        int start = idx[0];
        while (idx[0] < len && s.charAt(idx[0]) != ',' && s.charAt(idx[0]) != '}') {
            idx[0]++;
        }
        return s.substring(start, idx[0]).trim();
    }

    private static String readJsonString(String s, int[] idx, int len) {
        StringBuilder sb = new StringBuilder();
        if (idx[0] < len && s.charAt(idx[0]) == '"') {
            idx[0]++;
        }
        while (idx[0] < len) {
            char c = s.charAt(idx[0]++);
            if (c == '"') {
                break;
            }
            if (c == '\\' && idx[0] < len) {
                char esc = s.charAt(idx[0]++);
                switch (esc) {
                    case '"', '\\', '/' -> sb.append(esc);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (idx[0] + 4 <= len) {
                            sb.append((char) Integer.parseInt(s.substring(idx[0], idx[0] + 4), 16));
                            idx[0] += 4;
                        }
                    }
                    default -> sb.append(esc);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
