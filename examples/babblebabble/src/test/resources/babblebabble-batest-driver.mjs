// The interpreter-babble-wasm-o2 engine's driver (BIP067-I4): runs .batest.md case programs in
// the babblebabble Wasm playground, one fresh instance per case, and prints one JSON line per case.
//
//   node babblebabble-batest-driver.mjs <playground.mjs> <playground.wasm> <cases.jsonl> <std dir>
//
// A case's own modules come first; `std/<name>.ba` is read from <std dir>, as a host serves it.
//
// Each input line is {"id", "src", "modules": {path: source}}; each output line is
// {"id", "out", "err", "error", "ms"}, where "error" is the guest's error text (or null).
import fs from "node:fs";
import readline from "node:readline";

const [mjsPath, wasmPath, casesPath, stdDir] = process.argv.slice(2);
const stdSources = new Map();
function stdSource(path) {
  if (!path.startsWith("std/")) return null;
  if (!stdSources.has(path)) {
    const file = stdDir + "/" + path.slice(4);
    stdSources.set(path, fs.existsSync(file) && fs.statSync(file).isFile() ? fs.readFileSync(file, "utf8") : null);
  }
  return stdSources.get(path);
}
const loader = await import(new URL("file://" + mjsPath).href);
const bytes = fs.readFileSync(wasmPath);
const noRaytracer = new Proxy({}, { get: () => () => { throw new Error("no raytracer"); } });
const noDoom = new Proxy({}, { get: () => () => { throw new Error("no doom"); } });
// Warm the loader's own Node module imports once, then share one compiled module across cases
await loader.instantiateBabble(bytes, {
  host: {
    raytracer: noRaytracer,
    doom: noDoom,
    playground: {
      getSource: () => "",
      getSourcePath: () => "<playground>",
      loadModule: () => null,
      writeOut() {},
      writeWarning() {},
      writeResult() {},
      writeError() {},
      writeDiagnosticsJson() {},
    },
  },
});
const module = await WebAssembly.compile(bytes, { builtins: ["js-string"] });

const lines = readline.createInterface({ input: fs.createReadStream(casesPath), crlfDelay: Infinity });
for await (const line of lines) {
  if (!line.trim()) continue;
  const c = JSON.parse(line);
  const out = [];
  const err = [];
  let error = null;
  const t0 = performance.now();
  try {
    const imports = loader.createBabbleImports({
      args: [],
      stdout: (s) => out.push(String(s)),
      stderr: (s) => err.push(String(s)),
      host: {
        raytracer: noRaytracer,
        doom: noDoom,
        playground: {
          getSource: () => c.src,
          getSourcePath: () => "<playground>",
          loadModule: (path) => c.modules[path] ?? c.modules[path.replace(/^\.\//, "")] ?? stdSource(path),
          writeOut: (s) => out.push(String(s)),
          writeWarning: (s) => err.push(String(s) + "\n"),
          writeResult: () => {},
          writeError: (s) => { error = (error ?? "") + String(s); },
          writeDiagnosticsJson: () => {},
        },
      },
    });
    const instance = await WebAssembly.instantiate(module, imports);
    const status = instance.exports._babble_run();
    if (status !== 0 && error === null) {
      error = typeof instance.exports._babble_error_js === "function"
        ? instance.exports._babble_error_js()
        : "Uncaught Babble exception";
    }
  } catch (e) {
    error = "host: " + (e && e.message ? e.message : String(e));
  }
  process.stdout.write(JSON.stringify({ id: c.id, out: out.join(""), err: err.join(""), error, ms: performance.now() - t0 }) + "\n");
}
