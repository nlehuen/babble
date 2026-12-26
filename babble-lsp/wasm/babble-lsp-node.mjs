#!/usr/bin/env node
// Node.js 24 zero-JVM WebAssembly 3.0 (WasmGC) runner for babble-lsp (BIP086-D1, BIP086-D9).
// Runs either as an LSP 3.17 server (Content-Length stdio) or read-only MCP server (--mcp, NDJSON stdio).
// Requires Node.js 24+ (WasmGC + js-string builtins + --experimental-wasm-exnref).

import fs from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const SKIP_DIRS = new Set([
  ".git",
  ".hg",
  ".svn",
  ".m2",
  ".idea",
  ".vscode",
  "target",
  "build",
  "node_modules",
  "dist",
  "out",
  ".babble",
]);

function walkBabbleFiles(rootDir) {
  const out = [];
  if (!rootDir || !fs.existsSync(rootDir)) return out;
  const stack = [path.resolve(rootDir)];
  while (stack.length > 0 && out.length < 5000) {
    const cur = stack.pop();
    let entries;
    try {
      entries = fs.readdirSync(cur, { withFileTypes: true });
    } catch {
      continue;
    }
    entries.sort((a, b) => a.name.localeCompare(b.name));
    for (const ent of entries) {
      if (ent.isDirectory()) {
        if (!SKIP_DIRS.has(ent.name)) {
          stack.push(path.join(cur, ent.name));
        }
      } else if (ent.isFile() && ent.name.endsWith(".ba")) {
        out.push(path.join(cur, ent.name));
      }
    }
  }
  out.sort();
  return out;
}

// How deep below the workspace root a project may be that no <module> names.
const MAX_PROJECT_DEPTH = 5;

// Search roots of a workspace, with those of projects that no <module> names, such as standalone examples in a
// monorepo. An import looks at the roots nearest to its file first.
function discoverWorkspaceSearchRoots(rootDir) {
  const out = new Set();
  discoverDirectory(rootDir, 0, out);
  const discoverNested = (dir, depth) => {
    let entries;
    try {
      entries = fs.readdirSync(dir, { withFileTypes: true });
    } catch {
      return;
    }
    entries.sort((a, b) => a.name.localeCompare(b.name));
    for (const ent of entries) {
      if (!ent.isDirectory() || SKIP_DIRS.has(ent.name)) continue;
      const child = path.join(dir, ent.name);
      const isProject = ["pom.xml", "babble-test.json", "src/main/babble"].some((f) =>
        fs.existsSync(path.join(child, f))
      );
      if (isProject && !out.has(child)) discoverDirectory(child, 0, out);
      if (depth < MAX_PROJECT_DEPTH) discoverNested(child, depth + 1);
    }
  };
  discoverNested(path.resolve(rootDir), 1);
  return Array.from(out);
}

function discoverDirectory(rootDir, depth, out) {
  if (!rootDir || depth > 2) return;
  const absRoot = path.resolve(rootDir);
  if (!fs.existsSync(absRoot) || !fs.statSync(absRoot).isDirectory()) {
    return;
  }
  const addIfDir = (p) => {
    try {
      const resolved = path.resolve(p);
      if (fs.existsSync(resolved) && fs.statSync(resolved).isDirectory()) {
        out.add(resolved);
      }
    } catch {
      // Ignore unreadable path
    }
  };
  addIfDir(path.join(absRoot, "src", "main", "babble"));
  addIfDir(path.join(absRoot, "src", "test", "babble"));
  addIfDir(absRoot);

  // Parse babble-test.json (BIP088)
  const testCfgPath = path.join(absRoot, "babble-test.json");
  if (fs.existsSync(testCfgPath)) {
    try {
      const cfg = JSON.parse(fs.readFileSync(testCfgPath, "utf8"));
      for (const key of ["roots", "searchPaths", "includePaths"]) {
        if (Array.isArray(cfg?.[key])) {
          for (const item of cfg[key]) {
            if (typeof item === "string" && item.trim().length > 0) {
              addIfDir(path.isAbsolute(item) ? item : path.join(absRoot, item));
            }
          }
        }
      }
    } catch {
      // Best-effort babble-test.json parsing
    }
  }

  // Static pom.xml inspection (sourceDirectory, searchPath, multi-module <module>)
  const pomPath = path.join(absRoot, "pom.xml");
  if (fs.existsSync(pomPath)) {
    try {
      const xml = fs.readFileSync(pomPath, "utf8");
      for (const re of [
        /<sourceDirectory>\s*([^<]+?)\s*<\/sourceDirectory>/g,
        /<searchPath>\s*([^<]+?)\s*<\/searchPath>/g,
      ]) {
        let m;
        while ((m = re.exec(xml)) !== null) {
          const raw = m[1].replace(/\$\{project\.basedir\}/g, absRoot).trim();
          if (raw && !raw.includes("${")) {
            addIfDir(path.isAbsolute(raw) ? raw : path.join(absRoot, raw));
          }
        }
      }
      if (depth < 2) {
        const modRe = /<module>\s*([^<]+?)\s*<\/module>/g;
        let mm;
        while ((mm = modRe.exec(xml)) !== null) {
          const modRel = mm[1].trim();
          if (modRel && !modRel.includes("${")) {
            const modDir = path.resolve(absRoot, modRel);
            if (modDir !== absRoot && fs.existsSync(modDir) && fs.statSync(modDir).isDirectory()) {
              discoverDirectory(modDir, depth + 1, out);
            }
          }
        }
      }
    } catch {
      // Best-effort static pom.xml inspection
    }
  }
}

function resolveWasmDir(explicitDir) {
  const here = path.dirname(fileURLToPath(import.meta.url));
  const candidates = [
    explicitDir,
    here,
    path.resolve(here, "../target/wasm"),
    path.resolve(here, "../wasm"),
  ].filter(Boolean);
  for (const dir of candidates) {
    if (
      fs.existsSync(path.join(dir, "babble-lsp.wasm")) &&
      fs.existsSync(path.join(dir, "babble-lsp.mjs"))
    ) {
      return dir;
    }
  }
  throw new Error(
    "Could not locate babble-lsp.wasm and babble-lsp.mjs in: " + candidates.join(", ")
  );
}

/**
 * Instantiates the compiled WasmGC babble-lsp core for programmatic or CLI use.
 */
export async function createWasmLspRuntime(options = {}) {
  const wasmDir = resolveWasmDir(options.wasmDir);
  const wasmPath = path.join(wasmDir, "babble-lsp.wasm");
  const mjsPath = path.join(wasmDir, "babble-lsp.mjs");
  const stdBundlePath = path.join(wasmDir, "std-bundle.json");
  const explainBundlePath = path.join(wasmDir, "explain-bundle.json");

  const loader = await import(pathToFileURL(mjsPath).href);
  const wasmBytes = fs.readFileSync(wasmPath);

  let currentArgs = [];
  let currentResult = "";
  const notifications = [];
  const onNotification = options.onNotification ?? null;

  const lspHost = {
    readFile: (filePath) => {
      try {
        const p = String(filePath);
        if (fs.existsSync(p) && fs.statSync(p).isFile()) {
          return fs.readFileSync(p, "utf8");
        }
      } catch {
        // Unreadable or virtual path
      }
      return null;
    },
    listFiles: (rootPath) => {
      try {
        return walkBabbleFiles(String(rootPath)).join("\n");
      } catch {
        return "";
      }
    },
    emitNotification: (rawJson) => {
      const text = String(rawJson);
      if (onNotification) {
        onNotification(text);
      } else {
        notifications.push(text);
      }
    },
    getArg: (idx) => String(currentArgs[idx | 0] ?? ""),
    setResult: (text) => {
      currentResult = String(text ?? "");
    },
  };

  const instance = await loader.instantiateBabble(wasmBytes, {
    imports: { lsp_host: lspHost },
    onStdout: () => {},
    onStderr: (s) => process.stderr.write(String(s)),
  });

  if (typeof instance.exports._babble_run === "function") {
    const status = instance.exports._babble_run();
    if (status !== 0) {
      const err =
        typeof instance.exports._babble_error_js === "function"
          ? instance.exports._babble_error_js()
          : "Wasm startup failed";
      throw new Error("babble-lsp.wasm initialization failed: " + err);
    }
  } else if (typeof instance.exports._start === "function") {
    instance.exports._start();
  }

  const callStr = (exportName, args = []) => {
    currentArgs = args;
    currentResult = "";
    const rc = instance.exports[exportName]();
    return { rc, result: currentResult };
  };

  // Mount embedded std/*.ba bundle
  if (fs.existsSync(stdBundlePath)) {
    const bundle = JSON.parse(fs.readFileSync(stdBundlePath, "utf8"));
    for (const [key, content] of Object.entries(bundle)) {
      callStr("lspRegisterStdFile", [key, String(content)]);
    }
  }

  // Mount embedded explain-bundle.json (BIP086-I12 offline WasmGC parity)
  if (fs.existsSync(explainBundlePath)) {
    const explainBundle = JSON.parse(fs.readFileSync(explainBundlePath, "utf8"));
    for (const [code, markdown] of Object.entries(explainBundle)) {
      callStr("lspRegisterExplainDoc", [code, String(markdown)]);
    }
  }

  if (options.rootDir) {
    const resolvedRoot = path.resolve(options.rootDir);
    callStr("lspSetWorkspaceRoot", [resolvedRoot]);
    for (const sr of discoverWorkspaceSearchRoots(resolvedRoot)) {
      callStr("lspAddSearchRoot", [sr]);
    }
  }
  for (const sr of options.searchPaths ?? []) {
    callStr("lspAddSearchRoot", [path.resolve(sr)]);
  }

  return {
    setWorkspaceRoot(root) {
      const resolvedRoot = path.resolve(root);
      callStr("lspSetWorkspaceRoot", [resolvedRoot]);
      for (const sr of discoverWorkspaceSearchRoots(resolvedRoot)) {
        callStr("lspAddSearchRoot", [sr]);
      }
    },
    addSearchRoot(root) {
      callStr("lspAddSearchRoot", [path.resolve(root)]);
    },
    registerStdFile(key, content) {
      callStr("lspRegisterStdFile", [key, content]);
    },
    registerExplainDoc(code, markdown) {
      callStr("lspRegisterExplainDoc", [code, markdown]);
    },
    setFile(uri, version, content) {
      currentArgs = [uri, content];
      instance.exports.lspSetFile(version | 0);
    },
    handleLspMessage(rawJson) {
      const { rc, result } = callStr("lspDispatch", [rawJson]);
      return rc === 1 ? result : null;
    },
    handleMcpMessage(rawJson) {
      const { rc, result } = callStr("mcpDispatch", [rawJson]);
      return rc === 1 ? result : null;
    },
    formatSource(source) {
      const { rc, result } = callStr("lspFormat", [source]);
      return rc === 1 ? result : null;
    },
    drainNotifications() {
      return notifications.splice(0);
    },
    getEarlyCutoffHits() {
      return instance.exports.lspEarlyCutoffHits() | 0;
    },
  };
}

function writeLspFrame(stream, json) {
  const body = Buffer.from(json, "utf8");
  stream.write(`Content-Length: ${body.length}\r\n\r\n`);
  stream.write(body);
}

/**
 * Runs one request, answering a failure of the Wasm core (such as source nested deeper than the
 * stack allows) with a JSON-RPC internal error instead of ending the session.
 */
function handleOrReportError(rawJson, handler) {
  try {
    return handler(rawJson);
  } catch (err) {
    process.stderr.write(`[babble-lsp] Error while handling a request: ${err?.stack ?? err}\n`);
    let id;
    try {
      id = JSON.parse(rawJson)?.id;
    } catch {
      id = null;
    }
    if (id === undefined) return null;
    return JSON.stringify({
      jsonrpc: "2.0",
      id,
      error: { code: -32603, message: `Internal error: ${err?.message ?? err}` },
    });
  }
}

async function runLspStdio(runtime) {
  let buf = Buffer.alloc(0);
  const nextMessage = () => {
    while (true) {
      const headerEnd = buf.indexOf("\r\n\r\n");
      if (headerEnd < 0) return null;
      const headerStr = buf.subarray(0, headerEnd).toString("ascii");
      let contentLen = -1;
      for (const line of headerStr.split("\r\n")) {
        const lower = line.toLowerCase();
        if (lower.startsWith("content-length:")) {
          contentLen = parseInt(line.slice("content-length:".length).trim(), 10);
        }
      }
      if (!(contentLen >= 0)) {
        buf = buf.subarray(headerEnd + 4);
        continue;
      }
      const totalNeeded = headerEnd + 4 + contentLen;
      if (buf.length < totalNeeded) return null;
      const bodyStr = buf.subarray(headerEnd + 4, totalNeeded).toString("utf8");
      buf = buf.subarray(totalNeeded);
      return bodyStr;
    }
  };

  // Every complete message is read before the first is handled: a cancellation overtakes the requests that wait.
  const processBuffer = () => {
    const messages = [];
    const cancelled = new Set();
    for (let body = nextMessage(); body !== null; body = nextMessage()) {
      let parsed = null;
      try {
        parsed = JSON.parse(body);
      } catch {
        // The core answers with a parse error
      }
      if (parsed?.method === "$/cancelRequest") {
        const id = parsed.params?.id;
        if (messages.some((m) => m.parsed?.method && m.parsed.id === id)) cancelled.add(id);
      } else {
        messages.push({ body, parsed });
      }
    }
    for (const { body, parsed } of messages) {
      const id = parsed?.id;
      const resp =
        id !== undefined && parsed.method && cancelled.has(id)
          ? JSON.stringify({ jsonrpc: "2.0", id, error: { code: -32800, message: "Cancelled" } })
          : handleOrReportError(body, runtime.handleLspMessage);
      if (resp !== null) {
        writeLspFrame(process.stdout, resp);
      }
      if (parsed?.method === "exit") {
        process.exit(0);
      }
    }
  };

  process.stdin.on("data", (chunk) => {
    buf = Buffer.concat([buf, chunk]);
    processBuffer();
  });
  process.stdin.on("end", () => process.exit(0));
}

async function runMcpStdio(runtime) {
  let rem = "";
  process.stdin.setEncoding("utf8");
  process.stdin.on("data", (chunk) => {
    rem += chunk;
    while (true) {
      const nl = rem.indexOf("\n");
      if (nl < 0) break;
      const line = rem.slice(0, nl).trim();
      rem = rem.slice(nl + 1);
      if (!line) continue;
      const resp = handleOrReportError(line, runtime.handleMcpMessage);
      if (resp !== null) {
        process.stdout.write(resp + "\n");
      }
    }
  });
  process.stdin.on("end", () => {
    const tail = rem.trim();
    if (tail) {
      const resp = handleOrReportError(tail, runtime.handleMcpMessage);
      if (resp !== null) {
        process.stdout.write(resp + "\n");
      }
    }
    process.exit(0);
  });
}

// CLI entrypoint (skip when loaded dynamically from `node -e`)
if (
  import.meta.url.startsWith("file:") &&
  process.argv[1] &&
  !process.execArgv.includes("-e") &&
  !process.execArgv.includes("--eval")
) {
  const selfPath = fs.realpathSync(fileURLToPath(import.meta.url));
  let entryPath;
  try {
    entryPath = fs.realpathSync(process.argv[1]);
  } catch {
    entryPath = path.resolve(process.argv[1]);
  }
  if (selfPath === entryPath) {
    const args = process.argv.slice(2);
    let mcpMode = false;
    let rootDir = process.cwd();
    let wasmDir = null;
    const searchPaths = [];
    for (let i = 0; i < args.length; i++) {
      const a = args[i];
      if (a === "--mcp") {
        mcpMode = true;
      } else if ((a === "--root" || a === "-root") && i + 1 < args.length) {
        rootDir = args[++i];
      } else if (a === "--wasm-dir" && i + 1 < args.length) {
        wasmDir = args[++i];
      } else if ((a === "-I" || a === "--path") && i + 1 < args.length) {
        searchPaths.push(args[++i]);
      }
    }

    const runtime = await createWasmLspRuntime({
      wasmDir,
      rootDir,
      searchPaths,
      onNotification: mcpMode ? null : (json) => writeLspFrame(process.stdout, json),
    });

    if (mcpMode) {
      await runMcpStdio(runtime);
    } else {
      await runLspStdio(runtime);
    }
  }
}
