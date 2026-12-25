// Browser Web Worker host for babble-lsp.wasm (WebAssembly 3.0 WasmGC) (BIP086-D1, BIP086-D10).
// Powers BOTH:
//   1. `examples/babblebabble` CodeMirror 6 browser playground (diagnostics, hover, completion, format)
//   2. VS Code for Web (`vscode.dev` via `vscode-languageclient/browser`)

import { instantiateBabble } from "./babble-lsp.mjs";

const virtualFiles = new Map();
let currentArgs = [];
let currentResult = "";
let instance = null;
let readyPromise = null;

function listVirtualFiles(rootPrefix) {
  const out = [];
  const norm = String(rootPrefix ?? "").replace(/\/+$/, "");
  for (const key of virtualFiles.keys()) {
    if (!norm || key.startsWith(norm)) {
      out.push(key);
    }
  }
  out.sort();
  return out.join("\n");
}

function callStr(exportName, args = []) {
  currentArgs = args;
  currentResult = "";
  const rc = instance.exports[exportName]();
  return { rc, result: currentResult };
}

async function fetchBytes(relName) {
  const url = new URL(relName, import.meta.url);
  const resp = await fetch(url);
  if (!resp.ok) {
    throw new Error(`Failed to fetch ${relName}: HTTP ${resp.status}`);
  }
  return new Uint8Array(await resp.arrayBuffer());
}

async function fetchJsonOptional(relName) {
  try {
    const url = new URL(relName, import.meta.url);
    const resp = await fetch(url);
    if (!resp.ok) return null;
    return await resp.json();
  } catch {
    return null;
  }
}

async function initRuntime() {
  const wasmBytes = await fetchBytes("babble-lsp.wasm");
  const lspHost = {
    readFile: (filePath) => {
      const p = String(filePath);
      if (virtualFiles.has(p)) return virtualFiles.get(p);
      return null;
    },
    listFiles: (rootPath) => listVirtualFiles(rootPath),
    emitNotification: (rawJson) => {
      try {
        self.postMessage(JSON.parse(String(rawJson)));
      } catch {
        // Malformed notification JSON
      }
    },
    getArg: (idx) => String(currentArgs[idx | 0] ?? ""),
    setResult: (text) => {
      currentResult = String(text ?? "");
    },
  };

  instance = await instantiateBabble(wasmBytes, {
    imports: { lsp_host: lspHost },
    onStdout: () => {},
    onStderr: () => {},
  });

  if (typeof instance.exports._babble_run === "function") {
    const status = instance.exports._babble_run();
    if (status !== 0) {
      const err =
        typeof instance.exports._babble_error_js === "function"
          ? instance.exports._babble_error_js()
          : "Wasm startup failed";
      throw new Error("babble-lsp.wasm startup failed: " + err);
    }
  } else if (typeof instance.exports._start === "function") {
    instance.exports._start();
  }

  // Mount std/*.ba and explain-bundle.json alongside the worker (BIP086-P12)
  const bundle = await fetchJsonOptional("std-bundle.json");
  if (bundle && typeof bundle === "object") {
    for (const [key, content] of Object.entries(bundle)) {
      callStr("lspRegisterStdFile", [key, String(content)]);
    }
  }
  const explainBundle = await fetchJsonOptional("explain-bundle.json");
  if (explainBundle && typeof explainBundle === "object") {
    for (const [code, markdown] of Object.entries(explainBundle)) {
      callStr("lspRegisterExplainDoc", [code, String(markdown)]);
    }
  }
  callStr("lspSetWorkspaceRoot", ["/workspace"]);
  return instance;
}

function ensureReady() {
  if (!readyPromise) {
    readyPromise = initRuntime();
  }
  return readyPromise;
}

async function handleIncoming(msg) {
  await ensureReady();

  // Control messages for playground & vscode.dev virtual filesystem sync
  if (msg && typeof msg === "object" && typeof msg.__babbleLspControl === "string") {
    const kind = msg.__babbleLspControl;
    const reqId = msg.__reqId;
    if (kind === "ping") {
      self.postMessage({ __babbleLspControlReply: reqId, ok: true });
      return;
    }
    if (kind === "setWorkspaceRoot") {
      callStr("lspSetWorkspaceRoot", [String(msg.root ?? "/workspace")]);
      if (reqId !== undefined) {
        self.postMessage({ __babbleLspControlReply: reqId, ok: true });
      }
      return;
    }
    if (kind === "setVirtualFile") {
      const filePath = String(msg.path ?? "");
      const content = msg.content;
      if (content === null || content === undefined) {
        virtualFiles.delete(filePath);
      } else {
        virtualFiles.set(filePath, String(content));
      }
      if (reqId !== undefined) {
        self.postMessage({ __babbleLspControlReply: reqId, ok: true });
      }
      return;
    }
    if (kind === "format") {
      const { rc, result } = callStr("lspFormat", [String(msg.source ?? "")]);
      self.postMessage({
        __babbleLspControlReply: reqId,
        ok: rc === 1,
        formatted: rc === 1 ? result : null,
      });
      return;
    }
    return;
  }

  // Standard LSP 3.17 JSON-RPC 2.0 message (object or serialized JSON string)
  const raw = typeof msg === "string" ? msg : JSON.stringify(msg);
  const { rc, result } = callStr("lspDispatch", [raw]);
  if (rc === 1 && result) {
    try {
      self.postMessage(JSON.parse(result));
    } catch {
      // Ignore unparseable reply
    }
  }
}

const pendingQueue = [];
let processing = false;

async function drainQueue() {
  if (processing) return;
  processing = true;
  try {
    while (pendingQueue.length > 0) {
      const msg = pendingQueue.shift();
      try {
        await handleIncoming(msg);
      } catch (err) {
        const text = err && err.message ? err.message : String(err);
        if (msg && msg.__reqId !== undefined) {
          self.postMessage({ __babbleLspControlReply: msg.__reqId, ok: false, error: text });
        } else if (msg && msg.id !== undefined) {
          self.postMessage({
            jsonrpc: "2.0",
            id: msg.id,
            error: { code: -32603, message: text },
          });
        }
      }
    }
  } finally {
    processing = false;
  }
}

self.addEventListener("message", (event) => {
  pendingQueue.push(event.data);
  drainQueue();
});
