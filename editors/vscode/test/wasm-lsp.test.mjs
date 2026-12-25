import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const extRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const repoRoot = path.resolve(extRoot, "..", "..");
const runnerPath = path.join(repoRoot, "babble-lsp", "wasm", "babble-lsp-node.mjs");

test("WasmGC babble-lsp-node.mjs runs full multi-file LSP 3.17 and MCP suite", async () => {
  const { createWasmLspRuntime } = await import(pathToFileURL(runnerPath).href);
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "babble-lsp-wasm-"));
  try {
    const utilPath = path.join(tmpDir, "util.ba");
    const mainPath = path.join(tmpDir, "main.ba");
    const utilSrc = [
      "# Point in 2D space.",
      "export def Point = record (x: int, y: int) (",
      "    def norm2 = fn (): int -> (this.x * this.x + this.y * this.y)",
      ")",
      "export def add = fn (a: int, b: int): int -> (a + b)",
      "",
    ].join("\n");
    const mainSrc = [
      'def u = import("util.ba")',
      "def p = u.Point(3, 4)",
      "def total = u.add(p.norm2(), 10)",
      "",
    ].join("\n");
    fs.writeFileSync(utilPath, utilSrc, "utf8");
    fs.writeFileSync(mainPath, mainSrc, "utf8");

    const rt = await createWasmLspRuntime({ rootDir: tmpDir });
    const mainUri = pathToFileURL(mainPath).href;
    const utilUri = pathToFileURL(utilPath).href;

    const initResp = JSON.parse(
      rt.handleLspMessage(
        JSON.stringify({
          jsonrpc: "2.0",
          id: 1,
          method: "initialize",
          params: { rootUri: pathToFileURL(tmpDir).href },
        })
      )
    );
    assert.equal(initResp.result.capabilities.positionEncoding, "utf-16");
    assert.equal(initResp.result.capabilities.hoverProvider, true);
    assert.equal(initResp.result.capabilities.definitionProvider, true);

    rt.handleLspMessage(
      JSON.stringify({
        jsonrpc: "2.0",
        method: "textDocument/didOpen",
        params: {
          textDocument: { uri: mainUri, languageId: "babble", version: 1, text: mainSrc },
        },
      })
    );
    const notes = rt.drainNotifications().map((s) => JSON.parse(s));
    assert.equal(notes.length, 1);
    assert.equal(notes[0].method, "textDocument/publishDiagnostics");
    assert.deepEqual(notes[0].params.diagnostics, []);

    // Cross-file go-to-definition on `u.add` (line 2, char 14)
    const defResp = JSON.parse(
      rt.handleLspMessage(
        JSON.stringify({
          jsonrpc: "2.0",
          id: 2,
          method: "textDocument/definition",
          params: { textDocument: { uri: mainUri }, position: { line: 2, character: 15 } },
        })
      )
    );
    assert.ok(defResp.result, "Expected cross-file definition result");
    assert.equal(defResp.result.uri, utilUri);
    assert.equal(defResp.result.range.start.line, 4);

    // Formatting via WasmGC pure-Babble formatter
    const formatted = rt.formatSource("def  x = 1+2\n");
    assert.equal(formatted, "def x = 1 + 2\n");

    // MCP tools/list + babble_diagnostics + babble_symbols
    const mcpList = JSON.parse(
      rt.handleMcpMessage(JSON.stringify({ jsonrpc: "2.0", id: 10, method: "tools/list", params: {} }))
    );
    assert.equal(mcpList.result.tools.length, 9);

    const mcpSyms = JSON.parse(
      rt.handleMcpMessage(
        JSON.stringify({
          jsonrpc: "2.0",
          id: 11,
          method: "tools/call",
          params: { name: "babble_symbols", arguments: { uri: utilUri } },
        })
      )
    );
    assert.ok(mcpSyms.result.content[0].text.includes("Point"));
    assert.ok(mcpSyms.result.content[0].text.includes("add"));

    // Offline explain-bundle.json parity on WasmGC (both LSP babble/explain and MCP babble_explain)
    const expLsp = JSON.parse(
      rt.handleLspMessage(
        JSON.stringify({
          jsonrpc: "2.0",
          id: 12,
          method: "babble/explain",
          params: { code: "E0201" },
        })
      )
    );
    assert.equal(expLsp.result.code, "E0201");
    assert.ok(
      typeof expLsp.result.markdown === "string" && expLsp.result.markdown.includes("E0201"),
      "Expected offline explain Markdown on WasmGC"
    );

    const expMcp = JSON.parse(
      rt.handleMcpMessage(
        JSON.stringify({
          jsonrpc: "2.0",
          id: 13,
          method: "tools/call",
          params: { name: "babble_explain", arguments: { code: "E0101" } },
        })
      )
    );
    assert.ok(
      expMcp.result.content[0].text.includes("E0101") &&
        !expMcp.result.content[0].text.includes("run on JVM"),
      "Expected offline MCP babble_explain on WasmGC"
    );
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});
