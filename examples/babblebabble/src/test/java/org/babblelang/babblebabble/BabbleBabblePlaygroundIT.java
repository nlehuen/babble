package org.babblelang.babblebabble;

import com.sun.net.httpserver.SimpleFileServer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.babblelang.devserver.DevServer;
import org.babblelang.devserver.DevServerConfig;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Post-{@code package} integration tests ({@code BIP035}) verifying the real packaged WebAssembly
 * bundles ({@code target/babblebabble-playground.{wasm,mjs}}, {@code target/raytracer.{wasm,mjs}},
 * {@code target/scenes/*.ba}) in both the repo {@code -dev-server} layout (via {@code
 * node:worker_threads}) and the staged {@code /babble/} deployment layout (via headless Chrome
 * under strict production CSP).
 */
public class BabbleBabblePlaygroundIT {

    @Test
    public void packagedPlaygroundRunsAgainstRealWasmInRepoDevServerLayout() throws Exception {
        Assumptions.assumeFalse(
                Boolean.getBoolean("babble.skipWasm"), "Wasm integration tests skipped");
        Assumptions.assumeTrue(
                BabbleBabbleWasmTestCase.isNodeAvailable(), "Node.js 24+ with Wasm 3.0 required");

        Path htmlDir = BabbleBabbleWasmTestCase.PLAYGROUND_HTML_DIR;
        Path targetDir = htmlDir.resolve("target");
        for (String asset :
                List.of(
                        "playground-core.wasm",
                        "playground-core.mjs",
                        "babblebabble-playground.wasm",
                        "babblebabble-playground.mjs",
                        "raytracer.wasm",
                        "raytracer.mjs",
                        "doom.wasm",
                        "doom.mjs")) {
            Assertions.assertTrue(
                    Files.isRegularFile(targetDir.resolve(asset)),
                    "Missing packaged playground artifact: " + targetDir.resolve(asset));
        }

        String runnerJs =
                """
                const assert = require('node:assert/strict');
                const fs = require('node:fs');
                const path = require('node:path');
                const { pathToFileURL } = require('node:url');
                const { Worker: NodeWorker } = require('node:worker_threads');

                const [dir, serverUrl] = process.argv.slice(1);
                const html = fs.readFileSync(path.join(dir, 'playground.html'), 'utf8');

                const makeEl = (extra = {}) => {
                  const classes = new Set();
                  return {
                    value: '',
                    textContent: '',
                    disabled: false,
                    hidden: false,
                    width: 320,
                    height: 180,
                    style: {},
                    dataset: {},
                    attrs: {},
                    children: [],
                    listeners: {},
                    classList: {
                      add(c) { classes.add(c); },
                      remove(c) { classes.delete(c); },
                      contains(c) { return classes.has(c); },
                    },
                    setAttribute(k, v) {
                      this.attrs[k] = String(v);
                    },
                    addEventListener(type, fn) {
                      (this.listeners[type] ||= []).push(fn);
                    },
                    dispatch(type, event = {}) {
                      for (const fn of this.listeners[type] || []) fn(event);
                    },
                    appendChild(node) {
                      this.children.push(node);
                      this.textContent += node.textContent || '';
                    },
                    replaceChildren(...nodes) {
                      this.children = [...nodes];
                      this.textContent = nodes.map((n) => n.textContent || '').join('');
                    },
                    getContext() {
                      return {
                        createImageData: (w, h) => ({
                          width: w,
                          height: h,
                          data: new Uint8ClampedArray(w * h * 4),
                        }),
                        putImageData() {},
                      };
                    },
                    setPointerCapture() {},
                    ...extra,
                  };
                };

                const findTreeButton = (root, targetPath) => {
                  for (const child of root.children || []) {
                    if (child.dataset && child.dataset.path === targetPath) return child;
                    const found = findTreeButton(child, targetPath);
                    if (found) return found;
                  }
                  return null;
                };

                const els = {};
                const idRe = /<([a-z0-9]+)\\b([^>]*\\bid="([^"]+)"[^>]*)>/gi;
                let idMatch;
                while ((idMatch = idRe.exec(html)) !== null) {
                  const attrs = idMatch[2];
                  const id = idMatch[3];
                  const extra = {
                    disabled: /\\bdisabled\\b/i.test(attrs),
                    hidden: /\\bhidden\\b/i.test(attrs),
                  };
                  els[id] = makeEl(extra);
                }

                globalThis.window = {
                  location: { href: pathToFileURL(path.join(dir, 'playground.html')).href },
                };
                globalThis.document = {
                  getElementById: (id) => (Object.hasOwn(els, id) ? els[id] : null),
                  createTextNode: (text) => ({ textContent: String(text) }),
                  createElement: () => makeEl(),
                };
                const origFetch = globalThis.fetch;
                globalThis.fetch = (input, init) => {
                  const url = typeof input === 'string'
                    ? new URL(input, serverUrl + 'playground.html').href
                    : input;
                  return origFetch(url, init);
                };

                const workerBootstrap = `
                  const { parentPort, workerData } = require('node:worker_threads');
                  const queue = [];
                  let ready = false;
                  const listeners = {};
                  globalThis.self = {
                    addEventListener(type, fn) {
                      (listeners[type] ||= []).push(fn);
                    },
                    postMessage(data, transfer) {
                      parentPort.postMessage(data, transfer);
                    },
                  };
                  parentPort.on('message', (data) => {
                    if (!ready) { queue.push(data); return; }
                    for (const fn of listeners.message || []) fn({ data });
                  });
                  import(workerData.workerUrl).then(() => {
                    ready = true;
                    for (const data of queue.splice(0)) {
                      for (const fn of listeners.message || []) fn({ data });
                    }
                  }).catch((err) => {
                    parentPort.postMessage({ __workerInitError: err && err.stack ? err.stack : String(err) });
                  });
                `;

                globalThis.Worker = class {
                  constructor(url) {
                    this.pageListeners = {};
                    this.terminated = false;
                    const workerUrl = pathToFileURL(path.resolve(dir, url)).href;
                    this.inner = new NodeWorker(workerBootstrap, {
                      eval: true,
                      workerData: { workerUrl },
                    });
                    this.inner.on('message', (data) => {
                      if (this.terminated) return;
                      if (data && data.__workerInitError) {
                        for (const fn of this.pageListeners.error || []) {
                          fn({ message: data.__workerInitError });
                        }
                        return;
                      }
                      for (const fn of this.pageListeners.message || []) fn({ data });
                    });
                    this.inner.on('error', (err) => {
                      if (this.terminated) return;
                      for (const fn of this.pageListeners.error || []) {
                        fn({ message: err && err.message ? err.message : String(err) });
                      }
                    });
                  }
                  addEventListener(type, fn) {
                    (this.pageListeners[type] ||= []).push(fn);
                  }
                  postMessage(data) {
                    if (!this.terminated) this.inner.postMessage(data);
                  }
                  terminate() {
                    this.terminated = true;
                    return this.inner.terminate();
                  }
                };

                const waitFor = async (cond, desc, failFast = () => '') => {
                  const deadline = Date.now() + 25000;
                  while (Date.now() < deadline) {
                    const err = failFast();
                    if (err) throw new Error(desc + ' aborted: ' + err);
                    if (cond()) return;
                    await new Promise((r) => setTimeout(r, 20));
                  }
                  throw new Error(
                    'Timed out waiting for ' + desc + ' (status=' + els.status.textContent
                    + ', output=' + els.output.textContent + ')',
                  );
                };

                (async () => {
                  await import(pathToFileURL(path.join(dir, 'playground.js')).href);
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'packaged playground init',
                    () => els.output.textContent,
                  );
                  assert.ok(els.status.textContent.startsWith('Ready ('), els.status.textContent);
                  assert.ok(els.status.textContent.includes('raytracer.wasm'), els.status.textContent);
                  assert.ok(els.status.textContent.includes('doom.wasm'), els.status.textContent);
                  assert.ok(els.editor.value.includes('import("raytracer.ba")'));
                  assert.ok(els.editor.value.includes('rt.render(build('));

                  const args = els.editor.value.includes('gridRadius:')
                    ? 'imageWidth: 16, samplesPerPixel: 2, maxDepth: 4, gridRadius: 1'
                    : 'imageWidth: 16, samplesPerPixel: 2, maxDepth: 4';
                  els.editor.value = els.editor.value.replace(
                    /rt\\.render\\(build\\([^)]*\\)\\)/,
                    'rt.render(build(' + args + '))',
                  );
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'packaged real raytracer run',
                    () => (els.status.textContent === 'Worker failed' ? els.output.textContent : ''),
                  );
                  assert.equal(els.screenPanel.hidden, false);
                  assert.equal(els.canvas.hidden, false);
                  assert.equal(els.canvas.width, 16);
                  assert.ok(els.canvas.height > 0);
                  assert.ok(els.output.textContent.includes('=> 16x'), els.output.textContent);

                  els.canvas.dispatch('pointerdown', { clientX: 100, clientY: 100, pointerId: 1 });
                  els.canvas.dispatch('pointermove', { clientX: 60, clientY: 120 });
                  els.canvas.dispatch('pointerup', {});
                  await waitFor(
                    () => els.status.textContent.includes('(yaw 20°, pitch 8°)'),
                    'packaged real orbit render',
                    () => (
                      ['Orbit failed', 'Worker failed'].includes(els.status.textContent)
                        ? els.output.textContent
                        : ''
                    ),
                  );

                  const helloBtn = findTreeButton(els.examplesList, 'examples/hello.ba');
                  assert.ok(helloBtn, 'Missing examples/hello.ba nav button');
                  helloBtn.dispatch('click');
                  await waitFor(
                    () => els.editor.value.includes('Point = record'),
                    'packaged hello load',
                  );
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'packaged real hello run',
                    () => (els.status.textContent === 'Worker failed' ? els.output.textContent : ''),
                  );
                  assert.equal(els.screenPanel.hidden, true);
                  assert.equal(els.canvas.hidden, true);
                  assert.ok(els.output.textContent.includes('Point=Point(x: 3, y: 4)'), els.output.textContent);
                  assert.ok(els.output.textContent.includes('=> 80'), els.output.textContent);

                  // Verify real babblebabble-playground.wasm cross-file virtual module import
                  els.newFileBtn.dispatch('click');
                  els.fileNameInput.value = 'lib/math.ba';
                  els.fileFormOkBtn.dispatch('click');
                  await waitFor(
                    () => els.activeFilePath.textContent === '/workspace/lib/math.ba',
                    'create lib/math.ba virtual file',
                  );
                  els.editor.value = 'export def triple = fn (x: int): int -> (x * 3)\\n';
                  els.editor.dispatch('input');

                  els.newFileBtn.dispatch('click');
                  els.fileNameInput.value = 'use_math.ba';
                  els.fileFormOkBtn.dispatch('click');
                  await waitFor(
                    () => els.activeFilePath.textContent === '/workspace/use_math.ba',
                    'create use_math.ba virtual file',
                  );
                  els.editor.value = 'def m = import("lib/math.ba")\\nm.triple(14)\\n';
                  els.editor.dispatch('input');
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'packaged real virtual module import run',
                    () => (els.status.textContent === 'Worker failed' ? els.output.textContent : ''),
                  );
                  assert.ok(els.output.textContent.includes('=> 42'), els.output.textContent);
                  assert.equal(els.stdSection.hidden, false, 'Expected std/ section to be visible when std-bundle.json is present');

                  // Verify real babblebabble-playground.wasm portable std/* module import
                  els.editor.value = 'def math = import("std/math")\\nmath.abs(-42)\\n';
                  els.editor.dispatch('input');
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'packaged real std/math module import run',
                    () => (els.status.textContent === 'Worker failed' ? els.output.textContent : ''),
                  );
                  assert.ok(els.output.textContent.includes('=> 42'), els.output.textContent);

                  const doomBtn = findTreeButton(els.examplesList, 'examples/doom_launcher.ba');
                  assert.ok(doomBtn, 'Missing examples/doom_launcher.ba nav button');
                  doomBtn.dispatch('click');
                  await waitFor(
                    () => els.editor.value.includes('import("doom.ba")'),
                    'packaged doom_launcher.ba load',
                  );
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => els.output.textContent.includes('=> Doom E1M1 (320x200, freedoom1.wad)'),
                    'packaged real doom launcher run',
                    () => (els.status.textContent === 'Worker failed' ? els.output.textContent : ''),
                  );
                  // Clicking Stop during Doom WAD fetch / launch must halt Doom cleanly without hijacking subsequent presets
                  els.stopBtn.dispatch('click');
                  assert.equal(els.stopBtn.disabled, true);
                  assert.equal(els.runBtn.disabled, false);

                  findTreeButton(els.examplesList, 'examples/hello.ba').dispatch('click');
                  await waitFor(
                    () => els.editor.value.includes('Point = record'),
                    'packaged hello load after stopping doom',
                  );
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'packaged hello run after stopping doom',
                    () => (els.status.textContent === 'Worker failed' ? els.output.textContent : ''),
                  );
                  assert.equal(els.screenPanel.hidden, true);
                  assert.equal(els.canvas.hidden, true);
                  assert.ok(els.output.textContent.includes('=> 80'), els.output.textContent);
                })()
                  .then(() => process.exit(0))
                  .catch((err) => {
                    console.error(err);
                    process.exit(1);
                  });
                """;

        try (DevServer server =
                new DevServer(
                        new DevServerConfig(
                                "127.0.0.1", 0, htmlDir, SimpleFileServer.OutputLevel.NONE))) {
            server.start();
            Process p =
                    BabbleBabbleWasmTestCase.nodeProcess(
                                    "-e", runnerJs, htmlDir.toString(), server.url())
                            .redirectErrorStream(false)
                            .start();
            String stdout =
                    new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr =
                    new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = p.waitFor();
            Assertions.assertEquals(
                    0,
                    exit,
                    "packaged playground Node IT failed: " + stderr + " stdout=" + stdout);
        }
    }

    @Test
    public void stagedPlaygroundRunsInHeadlessChromeUnderProductionCsp(@TempDir Path tmp)
            throws Exception {
        Assumptions.assumeFalse(
                Boolean.getBoolean("babble.skipWasm"), "Wasm integration tests skipped");
        Assumptions.assumeTrue(
                BabbleBabbleWasmTestCase.isNodeAvailable(), "Node.js 24+ required");

        Path htmlDir = BabbleBabbleWasmTestCase.PLAYGROUND_HTML_DIR;
        Path targetDir = htmlDir.resolve("target");
        Path stagedDir = tmp.resolve("public/babble");
        Files.createDirectories(stagedDir.resolve("guest"));
        Files.createDirectories(stagedDir.resolve("scenes"));
        Files.createDirectories(stagedDir.resolve("vendor"));
        Files.createDirectories(stagedDir.resolve("lsp"));

        Files.copy(htmlDir.resolve("playground.html"), stagedDir.resolve("index.html"));
        Files.copy(htmlDir.resolve("playground.css"), stagedDir.resolve("playground.css"));
        Files.copy(htmlDir.resolve("playground.js"), stagedDir.resolve("playground.js"));
        Files.copy(htmlDir.resolve("playground-io.js"), stagedDir.resolve("playground-io.js"));
        Files.copy(htmlDir.resolve("lsp-client.js"), stagedDir.resolve("lsp-client.js"));
        Files.copy(
                htmlDir.resolve("playground-worker.js"), stagedDir.resolve("playground-worker.js"));
        if (Files.isRegularFile(htmlDir.resolve("vendor/cm6.mjs"))) {
            Files.copy(
                    htmlDir.resolve("vendor/cm6.mjs"), stagedDir.resolve("vendor/cm6.mjs"));
        }
        if (Files.isDirectory(targetDir.resolve("lsp"))) {
            try (Stream<Path> lspFiles = Files.list(targetDir.resolve("lsp"))) {
                for (Path f : lspFiles.filter(Files::isRegularFile).toList()) {
                    Files.copy(f, stagedDir.resolve("lsp").resolve(f.getFileName()));
                }
            }
        }
        Files.copy(
                targetDir.resolve("playground-core.mjs"),
                stagedDir.resolve("playground-core.mjs"));
        Files.copy(
                targetDir.resolve("playground-core.wasm"),
                stagedDir.resolve("playground-core.wasm"));
        Files.copy(
                targetDir.resolve("babblebabble-playground.mjs"),
                stagedDir.resolve("babblebabble.mjs"));
        Files.copy(
                targetDir.resolve("babblebabble-playground.wasm"),
                stagedDir.resolve("babblebabble.wasm"));
        Files.copy(targetDir.resolve("raytracer.mjs"), stagedDir.resolve("raytracer.mjs"));
        Files.copy(targetDir.resolve("raytracer.wasm"), stagedDir.resolve("raytracer.wasm"));
        Files.copy(targetDir.resolve("doom.mjs"), stagedDir.resolve("doom.mjs"));
        Files.copy(targetDir.resolve("doom.wasm"), stagedDir.resolve("doom.wasm"));
        try (Stream<Path> guestFiles = Files.list(htmlDir.resolve("guest"))) {
            for (Path f : guestFiles.filter(Files::isRegularFile).toList()) {
                Files.copy(f, stagedDir.resolve("guest").resolve(f.getFileName()));
            }
        }
        try (Stream<Path> sceneFiles = Files.list(targetDir.resolve("scenes"))) {
            for (Path f : sceneFiles.filter(Files::isRegularFile).toList()) {
                Files.copy(f, stagedDir.resolve("scenes").resolve(f.getFileName()));
            }
        }

        Path smokeScript = BabbleBabblePaths.resolve("src/tools/smoke_browser_pages.mjs");
        List<String> cmd = new ArrayList<>();
        cmd.add("node");
        cmd.add(smokeScript.toString());
        cmd.add("--staged-babble");
        cmd.add(tmp.resolve("public").toString());
        if (Boolean.getBoolean("babble.requireBrowser")) {
            cmd.add("--require-browser");
        }
        Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = p.waitFor();
        Assertions.assertEquals(
                0, exit, "Headless Chrome CSP smoke IT failed: " + stderr + "\nstdout=" + stdout);
    }
}
