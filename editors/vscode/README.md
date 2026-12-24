# Babble VS Code Extension (`editors/vscode`)

Universal VS Code extension providing full Babble language support on both Desktop VS Code and VS Code for Web (`vscode.dev` / GitHub.dev).

## Architecture (`BIP084`)

- **Desktop (`src/desktop.ts`)**: defaults to `babble.lsp.mode = "auto"`, launching the JVM `babble -lsp` server (full `babble-core` oracle with all `E`/`W` diagnostics, 2x3 reference capabilities, effects, tensors, and Java interop) when Java 25+ and `babble-cli` are present, and automatically falling back to the bundled zero-JVM WebAssembly 3.0 (`WasmGC`) `babble-lsp-node.mjs` server when Java is absent.
- **Web (`src/web.ts`)**: runs the exact same pure-Babble `babble-lsp.wasm` binary inside a browser Web Worker (`babble-lsp-worker.mjs`) with zero JVM or server dependency.

## Development

```bash
# 1. Build babble-lsp (produces babble-lsp/target/wasm/babble-lsp.wasm)
mvn -B -pl babble-lsp install -DskipTests

# 2. Install deps, build extension + playground CodeMirror 6 bundle, check licenses, and test
cd editors/vscode
npm install
npm run typecheck
npm run build
npm run build:playground
npm run check:licenses
npm test
```
