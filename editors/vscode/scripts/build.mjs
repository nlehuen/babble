#!/usr/bin/env node
// Reproducible build script for:
//   1. editors/vscode (Desktop CJS + Web browser bundle + bundled babble-lsp WasmGC artifacts)
//   2. examples/babblebabble/vendor/cm6.mjs (self-hosted, strict-CSP CodeMirror 6 ESM bundle)
//   3. Automated permissive-license allowlist check & THIRD_PARTY_LICENSES.txt generation (BIP086-D10)

import * as esbuild from "esbuild";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const extRoot = path.resolve(here, "..");
const repoRoot = path.resolve(extRoot, "..", "..");
const distDir = path.join(extRoot, "dist");
const distWasmDir = path.join(distDir, "wasm");
const playgroundVendorDir = path.join(repoRoot, "examples", "babblebabble", "vendor");

const ALLOWED_LICENSES = new Set([
  "MIT",
  "ISC",
  "BSD-2-Clause",
  "BSD-3-Clause",
  "Apache-2.0",
  "0BSD",
  "CC0-1.0",
]);

function copyWasmArtifacts() {
  fs.mkdirSync(distWasmDir, { recursive: true });
  const targetWasm = path.join(repoRoot, "babble-lsp", "target", "wasm");
  const srcWasm = path.join(repoRoot, "babble-lsp", "wasm");
  const copies = [
    [path.join(targetWasm, "babble-lsp.wasm"), path.join(distWasmDir, "babble-lsp.wasm")],
    [path.join(targetWasm, "babble-lsp.mjs"), path.join(distWasmDir, "babble-lsp.mjs")],
    [path.join(targetWasm, "std-bundle.json"), path.join(distWasmDir, "std-bundle.json")],
    [path.join(targetWasm, "explain-bundle.json"), path.join(distWasmDir, "explain-bundle.json")],
    [path.join(srcWasm, "babble-lsp-node.mjs"), path.join(distWasmDir, "babble-lsp-node.mjs")],
    [path.join(srcWasm, "babble-lsp-worker.mjs"), path.join(distWasmDir, "babble-lsp-worker.mjs")],
  ];
  for (const [src, dst] of copies) {
    if (fs.existsSync(src)) {
      fs.copyFileSync(src, dst);
    } else {
      console.warn(`[build] Warning: missing Wasm artifact ${src} (build babble-lsp with Maven first)`);
    }
  }
}

async function buildExtension() {
  fs.mkdirSync(distDir, { recursive: true });

  await esbuild.build({
    entryPoints: [path.join(extRoot, "src", "desktop.ts")],
    bundle: true,
    platform: "node",
    format: "cjs",
    target: "node20",
    external: ["vscode"],
    outfile: path.join(distDir, "desktop.js"),
    sourcemap: true,
  });

  await esbuild.build({
    entryPoints: [path.join(extRoot, "src", "web.ts")],
    bundle: true,
    platform: "browser",
    format: "cjs",
    target: "es2022",
    external: ["vscode"],
    outfile: path.join(distDir, "web.js"),
    sourcemap: true,
  });

  copyWasmArtifacts();
  console.log("[build] Built editors/vscode dist/{desktop.js,web.js,wasm/*}");
}

function findPackageRoot(filePath) {
  let cur = path.dirname(path.resolve(filePath));
  while (cur.length > 1) {
    const pkgPath = path.join(cur, "package.json");
    if (fs.existsSync(pkgPath)) {
      return cur;
    }
    const parent = path.dirname(cur);
    if (parent === cur) break;
    cur = parent;
  }
  return null;
}

function collectBundledPackages(metafile) {
  const pkgs = new Map();
  for (const inputPath of Object.keys(metafile.inputs || {})) {
    const abs = path.resolve(extRoot, inputPath);
    if (!abs.includes(`${path.sep}node_modules${path.sep}`)) continue;
    const pkgRoot = findPackageRoot(abs);
    if (!pkgRoot || pkgs.has(pkgRoot)) continue;
    const pkgJson = JSON.parse(fs.readFileSync(path.join(pkgRoot, "package.json"), "utf8"));
    let licenseText = "";
    for (const candidate of ["LICENSE", "LICENSE.md", "LICENSE.txt", "License", "license"]) {
      const lp = path.join(pkgRoot, candidate);
      if (fs.existsSync(lp)) {
        licenseText = fs.readFileSync(lp, "utf8").trim();
        break;
      }
    }
    pkgs.set(pkgRoot, {
      name: pkgJson.name,
      version: pkgJson.version,
      license: typeof pkgJson.license === "string" ? pkgJson.license : JSON.stringify(pkgJson.license),
      repository:
        typeof pkgJson.repository === "string"
          ? pkgJson.repository
          : pkgJson.repository?.url || "",
      licenseText,
    });
  }
  return Array.from(pkgs.values()).sort((a, b) => a.name.localeCompare(b.name));
}

function verifyPermissiveLicenses(packages) {
  const violations = [];
  for (const pkg of packages) {
    if (!ALLOWED_LICENSES.has(pkg.license)) {
      violations.push(`${pkg.name}@${pkg.version}: disallowed license '${pkg.license}'`);
    }
    if (!pkg.licenseText || pkg.licenseText.length < 20) {
      violations.push(`${pkg.name}@${pkg.version}: missing LICENSE text`);
    }
  }
  if (violations.length > 0) {
    throw new Error("License compliance check failed:\n  - " + violations.join("\n  - "));
  }
}

async function buildPlaygroundBundle(checkOnly) {
  const entrySource = `
export {
  EditorView,
  keymap,
  lineNumbers,
  highlightActiveLine,
  highlightActiveLineGutter,
  drawSelection,
  hoverTooltip,
  Decoration,
  ViewPlugin,
  placeholder,
} from "@codemirror/view";
export { EditorState, Compartment, StateField, StateEffect } from "@codemirror/state";
export { defaultKeymap, history, historyKeymap, indentWithTab } from "@codemirror/commands";
export {
  StreamLanguage,
  HighlightStyle,
  syntaxHighlighting,
  bracketMatching,
  indentOnInput,
  foldGutter,
} from "@codemirror/language";
export { linter, lintGutter, setDiagnostics } from "@codemirror/lint";
export { autocompletion, completionKeymap } from "@codemirror/autocomplete";
export { tags } from "@lezer/highlight";
`;

  const banner = [
    "/*!",
    " * Self-hosted CodeMirror 6 ESM bundle for the Babble WebAssembly playground.",
    " * Built reproducibly via `cd editors/vscode && npm run build:playground`.",
    " * All bundled packages are permissively licensed (MIT). See THIRD_PARTY_LICENSES.txt.",
    " */",
  ].join("\n");

  // Under strict CSP (`style-src 'self'` without `'unsafe-inline'`), `style-mod`
  // falls back to injecting `<style>` tags on `Document` because it checks
  // `!root.head` before using Constructable Stylesheets (`adoptedStyleSheets`).
  // Patch `style-mod` at bundle time to prefer `adoptedStyleSheets` whenever the
  // browser supports `CSSStyleSheet`, eliminating `style-src-elem` violations.
  const cspSafeStyleModPlugin = {
    name: "csp-safe-style-mod",
    setup(build) {
      build.onLoad({ filter: /style-mod[\\/]src[\\/]style-mod\.js$/ }, (args) => {
        const src = fs.readFileSync(args.path, "utf8");
        const needle = "if (!root.head && root.adoptedStyleSheets && win.CSSStyleSheet)";
        if (!src.includes(needle)) {
          throw new Error(
            `Expected style-mod adoptedStyleSheets guard not found in ${args.path}; update cspSafeStyleModPlugin`
          );
        }
        const patched = src.replace(
          needle,
          "if (root.adoptedStyleSheets && win && win.CSSStyleSheet)"
        );
        return { contents: patched, loader: "js" };
      });
    },
  };

  // Under strict CSP (`img-src 'self'` without `data:`), `@codemirror/lint` and `@codemirror/view`
  // inject `background-image: url('data:image/svg+xml,...')` rules. Strip them at bundle time and
  // render lint underlines/markers via pure CSS in `examples/babblebabble/lsp-client.js`.
  const cspSafeLintPlugin = {
    name: "csp-safe-lint",
    setup(build) {
      build.onLoad({ filter: /@codemirror[\\/]lint[\\/]dist[\\/]index\.js$/ }, (args) => {
        const src = fs.readFileSync(args.path, "utf8");
        const needle =
          "function svg(content, attrs = `viewBox=\"0 0 40 40\"`) {\n" +
          "    return `url('data:image/svg+xml,<svg xmlns=\"http://www.w3.org/2000/svg\" ${attrs}>${encodeURIComponent(content)}</svg>')`;\n" +
          "}";
        if (!src.includes(needle)) {
          throw new Error(
            `Expected @codemirror/lint svg() helper not found in ${args.path}; update cspSafeLintPlugin`
          );
        }
        const patched = src.replace(needle, "function svg() {\n    return \"none\";\n}");
        return { contents: patched, loader: "js" };
      });
      build.onLoad({ filter: /@codemirror[\\/]view[\\/]dist[\\/]index\.js$/ }, (args) => {
        const src = fs.readFileSync(args.path, "utf8");
        const patched = src.replace(/backgroundImage:\s*`url\('data:image\/svg\+xml,[^`]*`/, 'backgroundImage: "none"');
        return { contents: patched, loader: "js" };
      });
    },
  };

  const result = await esbuild.build({
    stdin: {
      contents: entrySource,
      resolveDir: extRoot,
      sourcefile: "cm6-entry.mjs",
      loader: "js",
    },
    plugins: [cspSafeStyleModPlugin, cspSafeLintPlugin],
    bundle: true,
    format: "esm",
    platform: "browser",
    target: "es2022",
    minify: true,
    metafile: true,
    write: false,
    banner: { js: banner },
  });

  const packages = collectBundledPackages(result.metafile);
  verifyPermissiveLicenses(packages);

  if (checkOnly) {
    console.log(
      `[check:licenses] Verified ${packages.length} bundled packages (all allowlisted permissive licenses): ` +
        packages.map((p) => `${p.name}@${p.version} (${p.license})`).join(", ")
    );
    return;
  }

  fs.mkdirSync(playgroundVendorDir, { recursive: true });
  const outBundle = path.join(playgroundVendorDir, "cm6.mjs");
  fs.writeFileSync(outBundle, result.outputFiles[0].contents);

  const notices = [
    "THIRD-PARTY SOFTWARE NOTICES AND LICENSES",
    "=========================================",
    "",
    "This directory contains `cm6.mjs`, a self-hosted ESM bundle built reproducibly from",
    "the following permissively licensed open-source packages via:",
    "  cd editors/vscode && npm run build:playground",
    "",
    `Total bundled packages: ${packages.length}`,
    "",
  ];
  for (const pkg of packages) {
    notices.push("--------------------------------------------------------------------------------");
    notices.push(`Package: ${pkg.name}@${pkg.version}`);
    notices.push(`License: ${pkg.license}`);
    if (pkg.repository) {
      notices.push(`Repository: ${pkg.repository}`);
    }
    notices.push("");
    notices.push(pkg.licenseText);
    notices.push("");
  }
  const noticePath = path.join(playgroundVendorDir, "THIRD_PARTY_LICENSES.txt");
  fs.writeFileSync(noticePath, notices.join("\n"), "utf8");

  console.log(
    `[build:playground] Wrote ${outBundle} (${result.outputFiles[0].contents.length} bytes) + ` +
      `${noticePath} (${packages.length} MIT/permissive packages)`
  );
}

const args = new Set(process.argv.slice(2));
if (args.has("--check-licenses")) {
  await buildPlaygroundBundle(true);
} else if (args.has("--playground")) {
  await buildPlaygroundBundle(false);
} else {
  await buildExtension();
}
