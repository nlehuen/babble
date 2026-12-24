import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const extRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");

test("package.json declares universal desktop + web entry points and babble language", () => {
  const pkg = JSON.parse(fs.readFileSync(path.join(extRoot, "package.json"), "utf8"));
  assert.equal(pkg.main, "./dist/desktop.js");
  assert.equal(pkg.browser, "./dist/web.js");
  assert.equal(pkg.contributes.languages[0].id, "babble");
  assert.deepEqual(pkg.contributes.languages[0].extensions, [".ba"]);
  assert.equal(pkg.contributes.grammars[0].scopeName, "source.babble");
});

test("language-configuration.json is valid JSON with Babble comment & bracket rules", () => {
  const cfg = JSON.parse(
    fs.readFileSync(path.join(extRoot, "language-configuration.json"), "utf8")
  );
  assert.equal(cfg.comments.lineComment, "#");
  assert.deepEqual(cfg.comments.blockComment, ["#(", "#)"]);
});

test("babble.tmLanguage.json compiles all regexes and covers BIP069 keywords and types", () => {
  const grammar = JSON.parse(
    fs.readFileSync(path.join(extRoot, "syntaxes", "babble.tmLanguage.json"), "utf8")
  );
  assert.equal(grammar.scopeName, "source.babble");

  const allPatterns = [];
  const visit = (node) => {
    if (!node || typeof node !== "object") return;
    for (const key of ["match", "begin", "end"]) {
      if (typeof node[key] === "string") {
        // Must compile cleanly as a JS RegExp
        new RegExp(node[key]);
        allPatterns.push(node[key]);
      }
    }
    if (Array.isArray(node.patterns)) node.patterns.forEach(visit);
    if (node.repository) Object.values(node.repository).forEach(visit);
  };
  visit(grammar);
  assert.ok(allPatterns.length >= 15, "Expected >= 15 regex rules in TextMate grammar");

  const combined = allPatterns.join("\n");
  for (const kw of [
    "record",
    "match",
    "parallel",
    "forever",
    "literally",
    "float16",
    "bfloat16",
    "tensor",
    "slice",
    "unique",
    "borrowed",
    "shared",
    "threadsafe",
  ]) {
    assert.ok(combined.includes(kw), `TextMate grammar missing keyword/type: ${kw}`);
  }
});
