#!/usr/bin/env node
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';

const DEFAULT_PRODUCTION_HEADERS = {
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY',
  'Referrer-Policy': 'strict-origin-when-cross-origin',
  'Permissions-Policy': 'camera=(), microphone=(), geolocation=(), payment=(), usb=()',
  'Cross-Origin-Opener-Policy': 'same-origin',
  'Cache-Control': 'no-cache',
  'Content-Security-Policy':
    "default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; img-src 'self'; connect-src 'self'; worker-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; upgrade-insecure-requests",
};

const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.htm': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.wasm': 'application/wasm',
  '.wad': 'application/octet-stream',
  '.ba': 'text/plain; charset=utf-8',
  '.txt': 'text/plain; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.map': 'application/json; charset=utf-8',
  '.png': 'image/png',
  '.svg': 'image/svg+xml',
  '.ico': 'image/x-icon',
};

function parseArgs(argv) {
  const opts = {
    stagedBabbleDir: null,
    raytracerDir: null,
    doomDir: null,
    firebaseJsonPath: null,
    requireBrowser: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--staged-babble' && i + 1 < argv.length) {
      opts.stagedBabbleDir = argv[++i];
    } else if (arg === '--raytracer' && i + 1 < argv.length) {
      opts.raytracerDir = argv[++i];
    } else if (arg === '--doom' && i + 1 < argv.length) {
      opts.doomDir = argv[++i];
    } else if (arg === '--firebase-json' && i + 1 < argv.length) {
      opts.firebaseJsonPath = argv[++i];
    } else if (arg === '--require-browser') {
      opts.requireBrowser = true;
    } else {
      throw new Error('Unknown argument: ' + arg);
    }
  }
  if (!opts.stagedBabbleDir && !opts.raytracerDir && !opts.doomDir) {
    throw new Error(
      'Usage: smoke_browser_pages.mjs [--staged-babble <publicDir>] [--raytracer <raytracerDir>] [--doom <doomDir>] [--firebase-json <path>] [--require-browser]',
    );
  }
  return opts;
}

function loadFirebaseBabbleHeaders(firebaseJsonPath) {
  if (!firebaseJsonPath) return DEFAULT_PRODUCTION_HEADERS;
  const cfg = JSON.parse(fs.readFileSync(firebaseJsonPath, 'utf8'));
  const merged = {};
  const blocks = (cfg && cfg.hosting && cfg.hosting.headers) || [];
  for (const block of blocks) {
    if (block.source === '**' || block.source === '/babble/**') {
      for (const h of block.headers || []) {
        merged[h.key] = h.value;
      }
    }
  }
  return Object.keys(merged).length > 0 ? merged : DEFAULT_PRODUCTION_HEADERS;
}

function findChromeBinary() {
  const candidates = [];
  if (process.env.CHROME_BIN) candidates.push(process.env.CHROME_BIN);
  candidates.push('google-chrome', 'google-chrome-stable', 'chromium', 'chromium-browser');
  for (const cand of candidates) {
    if (path.isAbsolute(cand)) {
      if (fs.existsSync(cand)) return cand;
      continue;
    }
    const res = spawnSync('which', [cand], { encoding: 'utf8' });
    if (res.status === 0 && res.stdout.trim()) {
      return res.stdout.trim().split('\n')[0];
    }
  }
  return null;
}

function startStaticServer(rootDir, headers) {
  const rootReal = fs.realpathSync(rootDir);
  const server = http.createServer((req, res) => {
    for (const [k, v] of Object.entries(headers)) {
      res.setHeader(k, v);
    }
    const rawUrl = (req.url || '/').split('?')[0];
    let decodedPath;
    try {
      decodedPath = decodeURIComponent(rawUrl);
    } catch {
      res.statusCode = 400;
      res.end('Bad URL');
      return;
    }
    const rel = decodedPath.replace(/^\/+/, '');
    let filePath = path.resolve(rootReal, rel);
    if (filePath !== rootReal && !filePath.startsWith(rootReal + path.sep)) {
      res.statusCode = 403;
      res.end('Forbidden');
      return;
    }
    if (decodedPath.endsWith('/') || (fs.existsSync(filePath) && fs.statSync(filePath).isDirectory())) {
      filePath = path.join(filePath, 'index.html');
    }
    if (!fs.existsSync(filePath) || !fs.statSync(filePath).isFile()) {
      if (decodedPath === '/favicon.ico') {
        res.statusCode = 204;
        res.end();
        return;
      }
      res.statusCode = 404;
      res.end('Not found');
      return;
    }
    const ext = path.extname(filePath).toLowerCase();
    res.setHeader('Content-Type', MIME_TYPES[ext] || 'application/octet-stream');
    const data = fs.readFileSync(filePath);
    res.setHeader('Content-Length', String(data.byteLength));
    res.statusCode = 200;
    if (req.method === 'HEAD') {
      res.end();
    } else {
      res.end(data);
    }
  });
  return new Promise((resolve, reject) => {
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const addr = server.address();
      resolve({
        url: `http://127.0.0.1:${addr.port}`,
        close: () => new Promise((r) => server.close(() => r())),
      });
    });
  });
}

async function launchChromeOnce(chromeBin, dirPrefix) {
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), dirPrefix));
  const args = [
    '--headless=new',
    '--window-size=1280,1024',
    '--no-sandbox',
    '--disable-setuid-sandbox',
    '--disable-gpu',
    '--disable-dev-shm-usage',
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-background-networking',
    '--disable-background-timer-throttling',
    '--disable-breakpad',
    '--disable-client-side-phishing-detection',
    '--disable-component-update',
    '--disable-default-apps',
    '--disable-extensions',
    '--disable-hang-monitor',
    '--disable-popup-blocking',
    '--disable-prompt-on-repost',
    '--disable-sync',
    '--disable-translate',
    '--metrics-recording-only',
    '--mute-audio',
    '--safebrowsing-disable-auto-update',
    '--user-data-dir=' + userDataDir,
    '--remote-debugging-port=0',
    'about:blank',
  ];
  const proc = spawn(chromeBin, args, { stdio: ['ignore', 'ignore', 'pipe'] });
  let stderr = '';

  const close = async () => {
    if (proc.exitCode === null && !proc.killed) {
      const exited = new Promise((resolve) => proc.once('exit', resolve));
      proc.kill('SIGTERM');
      const killTimer = setTimeout(() => {
        if (proc.exitCode === null) proc.kill('SIGKILL');
      }, 3000);
      await exited;
      clearTimeout(killTimer);
    }
    fs.rmSync(userDataDir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
  };

  try {
    const debugPort = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        reject(new Error('Timed out starting headless Chrome: ' + stderr));
      }, 60000);
      proc.on('error', (err) => {
        clearTimeout(timer);
        reject(err);
      });
      proc.on('exit', (code) => {
        clearTimeout(timer);
        reject(new Error('Chrome exited prematurely (' + code + '): ' + stderr));
      });
      proc.stderr.on('data', (chunk) => {
        stderr += chunk.toString();
        const m = /DevTools listening on ws:\/\/127\.0\.0\.1:(\d+)\//.exec(stderr);
        if (m) {
          clearTimeout(timer);
          resolve(Number(m[1]));
        }
      });
    });
    return { debugPort, close };
  } catch (err) {
    await close();
    throw err;
  }
}

async function launchChrome(chromeBin) {
  let lastErr;
  for (let attempt = 1; attempt <= 2; attempt++) {
    try {
      return await launchChromeOnce(chromeBin, 'babble-chrome-');
    } catch (err) {
      lastErr = err;
    }
  }
  throw lastErr;
}

async function openCdpPage(debugPort) {
  const targets = await (await fetch(`http://127.0.0.1:${debugPort}/json/list`)).json();
  const page = targets.find((t) => t.type === 'page');
  if (!page) throw new Error('No Chrome page target found');

  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve, { once: true });
    ws.addEventListener('error', (ev) => reject(ev.error || new Error('CDP WebSocket error')), {
      once: true,
    });
  });

  let nextId = 0;
  const pending = new Map();
  const requests = new Map();
  const loadWaiters = [];
  const events = {
    exceptions: [],
    consoleErrors: [],
    consoleWarnings: [],
    logErrors: [],
    httpErrors: [],
  };

  ws.addEventListener('message', (ev) => {
    const msg = JSON.parse(String(ev.data));
    if (msg.id) {
      const p = pending.get(msg.id);
      if (p) {
        pending.delete(msg.id);
        if (msg.error) p.reject(new Error(msg.error.message || JSON.stringify(msg.error)));
        else p.resolve(msg.result);
      }
      return;
    }
    if (msg.method === 'Runtime.exceptionThrown') {
      const ex = msg.params.exceptionDetails;
      const desc =
        (ex.exception && (ex.exception.description || ex.exception.value)) || ex.text || 'Exception';
      events.exceptions.push(desc);
    } else if (msg.method === 'Runtime.consoleAPICalled') {
      const text = (msg.params.args || []).map((a) => a.value ?? a.description ?? '').join(' ');
      if (msg.params.type === 'error' || msg.params.type === 'assert') {
        events.consoleErrors.push(text);
      } else if (msg.params.type === 'warning') {
        events.consoleWarnings.push(text);
      }
    } else if (msg.method === 'Log.entryAdded') {
      const entry = msg.params.entry;
      if (entry.level === 'error') {
        events.logErrors.push({ source: entry.source, text: entry.text, url: entry.url || '' });
      }
    } else if (msg.method === 'Network.requestWillBeSent') {
      requests.set(msg.params.requestId, {
        url: msg.params.request.url,
        method: msg.params.request.method,
      });
    } else if (msg.method === 'Network.responseReceived') {
      const status = msg.params.response.status;
      if (status >= 400) {
        const reqInfo = requests.get(msg.params.requestId) || {};
        events.httpErrors.push({
          status,
          url: msg.params.response.url,
          method: reqInfo.method || 'GET',
        });
      }
    } else if (msg.method === 'Page.loadEventFired') {
      while (loadWaiters.length > 0) {
        loadWaiters.shift()();
      }
    }
  });

  const send = (method, params = {}) =>
    new Promise((resolve, reject) => {
      const id = ++nextId;
      pending.set(id, { resolve, reject });
      ws.send(JSON.stringify({ id, method, params }));
    });

  const evalJs = async (expression) => {
    const res = await send('Runtime.evaluate', {
      expression: `(async () => { ${expression} })()`,
      awaitPromise: true,
      returnByValue: true,
    });
    if (res.exceptionDetails) {
      const d = res.exceptionDetails;
      throw new Error(
        'CDP evaluate threw: ' + ((d.exception && d.exception.description) || d.text),
      );
    }
    return res.result ? res.result.value : undefined;
  };

  await send('Runtime.enable');
  await send('Log.enable');
  await send('Page.enable');
  await send('Network.enable');
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `
      window.__cspViolations = [];
      document.addEventListener('securitypolicyviolation', (e) => {
        window.__cspViolations.push(e.violatedDirective + ':' + (e.blockedURI || 'inline'));
      });
    `,
  });

  const navigate = async (url, timeoutMs = 15000) => {
    const loaded = new Promise((resolve, reject) => {
      let timer;
      const waiter = () => {
        clearTimeout(timer);
        resolve();
      };
      timer = setTimeout(() => {
        const idx = loadWaiters.indexOf(waiter);
        if (idx >= 0) loadWaiters.splice(idx, 1);
        reject(new Error('Timed out waiting for Page.loadEventFired on ' + url));
      }, timeoutMs);
      loadWaiters.push(waiter);
    });
    await send('Page.navigate', { url });
    await loaded;
  };

  const waitFor = async (condExpr, desc, timeoutMs = 20000, failFastExpr = '""') => {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (events.exceptions.length > 0) {
        throw new Error(desc + ' aborted on uncaught JS exception: ' + events.exceptions[0]);
      }
      const abortMsg = await evalJs(`return (${failFastExpr});`);
      if (abortMsg) {
        throw new Error(desc + ' aborted: ' + abortMsg);
      }
      const ok = await evalJs(`return Boolean(${condExpr});`);
      if (ok) return;
      await new Promise((r) => setTimeout(r, 40));
    }
    const diag = await evalJs(
      `return JSON.stringify({
        status: document.getElementById('status')?.textContent,
        output: document.getElementById('output')?.textContent,
        csp: window.__cspViolations || []
      });`,
    );
    throw new Error('Timed out waiting for ' + desc + ': ' + diag);
  };

  const dragMouse = async (x0, y0, x1, y1) => {
    await send('Input.dispatchMouseEvent', {
      type: 'mousePressed',
      x: x0,
      y: y0,
      button: 'left',
      buttons: 1,
      clickCount: 1,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mouseMoved',
      x: Math.round((x0 + x1) / 2),
      y: Math.round((y0 + y1) / 2),
      button: 'left',
      buttons: 1,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mouseMoved',
      x: x1,
      y: y1,
      button: 'left',
      buttons: 1,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mouseReleased',
      x: x1,
      y: y1,
      button: 'left',
      buttons: 0,
      clickCount: 1,
    });
  };

  const doubleClickMouse = async (x, y) => {
    await send('Input.dispatchMouseEvent', {
      type: 'mousePressed',
      x,
      y,
      button: 'left',
      buttons: 1,
      clickCount: 1,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mouseReleased',
      x,
      y,
      button: 'left',
      buttons: 0,
      clickCount: 1,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mousePressed',
      x,
      y,
      button: 'left',
      buttons: 1,
      clickCount: 2,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mouseReleased',
      x,
      y,
      button: 'left',
      buttons: 0,
      clickCount: 2,
    });
  };

  const assertClean = async (allowedProbe404Urls = new Set(), failOnWarnings = true) => {
    const csp = (await evalJs('return window.__cspViolations || [];')) || [];
    const badHttp = events.httpErrors.filter(
      (e) => !(e.status === 404 && e.method === 'HEAD' && allowedProbe404Urls.has(e.url)),
    );
    const badLogs = events.logErrors.filter(
      (l) => !(l.source === 'network' && allowedProbe404Urls.has(l.url)),
    );
    const issues = [];
    if (csp.length > 0) issues.push('CSP violations: ' + JSON.stringify(csp));
    if (events.exceptions.length > 0) {
      issues.push('Uncaught exceptions: ' + JSON.stringify(events.exceptions));
    }
    if (events.consoleErrors.length > 0) {
      issues.push('Console errors: ' + JSON.stringify(events.consoleErrors));
    }
    if (failOnWarnings && events.consoleWarnings.length > 0) {
      issues.push('Console warnings: ' + JSON.stringify(events.consoleWarnings));
    }
    if (badLogs.length > 0) issues.push('Browser log errors: ' + JSON.stringify(badLogs));
    if (badHttp.length > 0) issues.push('HTTP >= 400 responses: ' + JSON.stringify(badHttp));
    if (issues.length > 0) {
      throw new Error(issues.join('\n'));
    }
  };

  const resetEvents = () => {
    events.exceptions.length = 0;
    events.consoleErrors.length = 0;
    events.consoleWarnings.length = 0;
    events.logErrors.length = 0;
    events.httpErrors.length = 0;
  };

  return {
    send,
    navigate,
    evalJs,
    waitFor,
    dragMouse,
    doubleClickMouse,
    assertClean,
    resetEvents,
    close: () => ws.close(),
  };
}

async function smokeStagedBabble(publicDir, headers, chromeBin) {
  const srv = await startStaticServer(publicDir, headers);
  const chrome = await launchChrome(chromeBin);
  try {
    const cdp = await openCdpPage(chrome.debugPort);
    try {
      await cdp.navigate(srv.url + '/babble/');
      await cdp.waitFor(
        "document.getElementById('runBtn')?.disabled === false",
        'babble playground init',
        25000,
        "document.getElementById('output')?.textContent || ''",
      );
      await cdp.assertClean(new Set(), true);

      const initState = await cdp.evalJs(`
        return {
          status: document.getElementById('status').textContent,
          output: document.getElementById('output').textContent,
          preset: document.getElementById('preset').value,
          editor: document.getElementById('editor').value,
        };
      `);
      if (!initState.status.startsWith('Ready (')) {
        throw new Error('Unexpected initial status: ' + initState.status);
      }
      if (!initState.status.includes('raytracer.wasm')) {
        throw new Error('raytracer.wasm missing in status: ' + initState.status);
      }
      const hasStagedDoom = fs.existsSync(path.join(publicDir, 'babble', 'doom.wasm'));
      if (hasStagedDoom && !initState.status.includes('doom.wasm')) {
        throw new Error('doom.wasm missing in status: ' + initState.status);
      }
      if (!initState.editor.includes('import("raytracer.ba")') || !initState.editor.includes('rt.render(build(')) {
        throw new Error('Default raytracer scene source did not load into editor');
      }

      // Shrink render dimensions so CI runs stay under ~2s while still exercising the full Wasm pipeline.
      await cdp.evalJs(`
        const ed = document.getElementById('editor');
        const args = ed.value.includes('gridRadius:')
          ? 'imageWidth: 16, samplesPerPixel: 2, maxDepth: 4, gridRadius: 2'
          : 'imageWidth: 16, samplesPerPixel: 2, maxDepth: 4';
        ed.value = ed.value.replace(/rt\\.render\\(build\\([^)]*\\)\\)/, 'rt.render(build(' + args + '))');
        document.getElementById('runBtn').click();
      `);
      await cdp.waitFor(
        "!document.getElementById('runBtn').disabled",
        'raytracer run',
        30000,
        "document.getElementById('status').textContent === 'Worker failed' ? document.getElementById('output').textContent : ''",
      );
      await cdp.assertClean(new Set(), true);

      const renderState = await cdp.evalJs(`
        const c = document.getElementById('canvas');
        c.scrollIntoView({ block: 'center' });
        const ctx = c.getContext('2d');
        const data = ctx.getImageData(0, 0, c.width, c.height).data;
        let nonBlack = 0;
        for (let i = 0; i < data.length; i += 4) {
          if (data[i] !== 0 || data[i + 1] !== 0 || data[i + 2] !== 0) nonBlack++;
        }
        const rect = c.getBoundingClientRect();
        return {
          hidden: c.hidden,
          width: c.width,
          height: c.height,
          nonBlack,
          output: document.getElementById('output').textContent,
          status: document.getElementById('status').textContent,
          cx: Math.round(rect.left + rect.width / 2),
          cy: Math.round(rect.top + rect.height / 2),
        };
      `);
      if (renderState.hidden || renderState.width !== 16 || renderState.height <= 0 || renderState.nonBlack === 0) {
        throw new Error('Canvas did not render non-empty image: ' + JSON.stringify(renderState));
      }
      if (!renderState.output.includes('=> 16x')) {
        throw new Error('Unexpected raytracer output: ' + renderState.output);
      }

      await cdp.dragMouse(renderState.cx, renderState.cy, renderState.cx - 40, renderState.cy + 20);
      await cdp.waitFor(
        "document.getElementById('status').textContent.includes('(yaw 20°, pitch 8°)')",
        'trusted pointer orbit render',
        30000,
        "(['Orbit failed', 'Worker failed'].includes(document.getElementById('status').textContent)) ? document.getElementById('output').textContent : ''",
      );

      const postDragPt = await cdp.evalJs(`
        const c = document.getElementById('canvas');
        c.scrollIntoView({ block: 'center' });
        const r = c.getBoundingClientRect();
        return { cx: Math.round(r.left + r.width / 2), cy: Math.round(r.top + r.height / 2) };
      `);
      await cdp.doubleClickMouse(postDragPt.cx, postDragPt.cy);
      await cdp.waitFor(
        "document.getElementById('status').textContent.includes('(yaw 0°, pitch 0°)')",
        'double-click orbit reset render',
        30000,
        "(['Orbit failed', 'Worker failed'].includes(document.getElementById('status').textContent)) ? document.getElementById('output').textContent : ''",
      );

      await cdp.evalJs(`
        const p = document.getElementById('preset');
        p.value = 'hello';
        p.dispatchEvent(new Event('change'));
        document.getElementById('runBtn').click();
      `);
      await cdp.waitFor(
        "!document.getElementById('runBtn').disabled",
        'hello preset run',
        25000,
        "document.getElementById('status').textContent === 'Worker failed' ? document.getElementById('output').textContent : ''",
      );
      await cdp.assertClean(new Set(), true);

      const helloState = await cdp.evalJs(`
        return {
          hidden: document.getElementById('canvas').hidden,
          output: document.getElementById('output').textContent,
          status: document.getElementById('status').textContent,
        };
      `);
      if (!helloState.hidden || !helloState.output.includes('Point=Point(x: 3, y: 4)') || !helloState.output.includes('=> 80')) {
        throw new Error('Unexpected hello preset state: ' + JSON.stringify(helloState));
      }
      console.log(
        `[PASS] Staged /babble/ headless Chrome + CSP smoke (${initState.preset}: ${renderState.width}x${renderState.height}, orbit + hello verified)`,
      );
    } finally {
      cdp.close();
    }
  } finally {
    await chrome.close();
    await srv.close();
  }
}

async function smokeRaytracerCanvas(raytracerDir, headers, chromeBin) {
  const srv = await startStaticServer(raytracerDir, headers);
  const chrome = await launchChrome(chromeBin);
  try {
    const cdp = await openCdpPage(chrome.debugPort);
    try {
      const allowedProbe404Urls = new Set([
        srv.url + '/raytracer_wasm.mjs',
        srv.url + '/raytracer-wasm.mjs',
      ]);
      await cdp.navigate(srv.url + '/wasm_canvas.html');
      await cdp.waitFor(
        "Boolean(document.getElementById('status')?.textContent?.startsWith('Ready.'))",
        'wasm_canvas.html initial ready state',
        15000,
      );
      await cdp.assertClean(allowedProbe404Urls, true);

      await cdp.evalJs(`
        document.getElementById('width').value = '32';
        document.getElementById('samples').value = '2';
        document.getElementById('depth').value = '4';
        document.getElementById('grid').value = '1';
        document.getElementById('renderBtn').click();
      `);
      await cdp.waitFor(
        "!document.getElementById('renderBtn').disabled && document.getElementById('status').textContent.startsWith('Rendered ')",
        'wasm_canvas render',
        30000,
        "document.getElementById('status').textContent.startsWith('Error:') ? document.getElementById('status').textContent : ''",
      );
      await cdp.assertClean(allowedProbe404Urls, true);

      const canvasState = await cdp.evalJs(`
        const c = document.getElementById('canvas');
        const ctx = c.getContext('2d');
        const data = ctx.getImageData(0, 0, c.width, c.height).data;
        let nonBlack = 0;
        for (let i = 0; i < data.length; i += 4) {
          if (data[i] !== 0 || data[i + 1] !== 0 || data[i + 2] !== 0) nonBlack++;
        }
        return {
          status: document.getElementById('status').textContent,
          width: c.width,
          height: c.height,
          nonBlack,
        };
      `);
      if (canvasState.width !== 32 || canvasState.height !== 18 || canvasState.nonBlack === 0) {
        throw new Error('wasm_canvas.html did not render 32x18 image: ' + JSON.stringify(canvasState));
      }
      if (!/^Rendered cover 32x18 \(2 spp\) in /.test(canvasState.status)) {
        throw new Error('Unexpected wasm_canvas.html status: ' + canvasState.status);
      }
      console.log(`[PASS] Raytracer wasm_canvas.html headless Chrome + CSP smoke (${canvasState.status})`);
    } finally {
      cdp.close();
    }
  } finally {
    await chrome.close();
    await srv.close();
  }
}

async function smokeDoomStandalone(doomDir, headers, chromeBin) {
  const absDoomDir = path.resolve(doomDir);
  const selftestMjs = path.join(absDoomDir, 'target', 'doom-selftest.mjs');
  const doomMjs = path.join(absDoomDir, 'target', 'doom.mjs');
  const doomWasm = path.join(absDoomDir, 'target', 'doom.wasm');
  for (const f of [selftestMjs, doomMjs, doomWasm]) {
    if (!fs.existsSync(f)) {
      throw new Error('Missing built Doom artifact: ' + f);
    }
  }

  const stageDir = fs.mkdtempSync(path.join(os.tmpdir(), 'babble-doom-smoke-'));
  try {
    for (const file of ['index.html', 'doom.css', 'doom.js']) {
      fs.copyFileSync(path.join(absDoomDir, file), path.join(stageDir, file));
    }
    fs.copyFileSync(doomMjs, path.join(stageDir, 'doom.mjs'));
    fs.copyFileSync(doomWasm, path.join(stageDir, 'doom.wasm'));

    // Generate offline-safe synthetic test IWAD as ./freedoom1.wad
    const nodeArgs = [];
    if (spawnSync('node', ['--experimental-wasm-exnref', '-e', '']).status === 0) {
      nodeArgs.push('--experimental-wasm-exnref');
    }
    const genRes = spawnSync(
      'node',
      [...nodeArgs, selftestMjs, '--write-wad', path.join(stageDir, 'freedoom1.wad')],
      { encoding: 'utf8' },
    );
    if (genRes.status !== 0) {
      throw new Error('Failed to generate synthetic test WAD: ' + genRes.stderr + genRes.stdout);
    }

    const srv = await startStaticServer(stageDir, headers);
    const chrome = await launchChrome(chromeBin);
    try {
      const cdp = await openCdpPage(chrome.debugPort);
      try {
        await cdp.navigate(srv.url + '/index.html');
        await cdp.waitFor(
          "Boolean(document.getElementById('status')?.textContent?.startsWith('Running '))",
          'Doom standalone boot and first frame',
          30000,
          "(document.getElementById('status')?.textContent?.startsWith('Error:') || document.getElementById('status')?.textContent?.startsWith('Runtime error:')) ? document.getElementById('status').textContent : ''",
        );
        await cdp.assertClean(new Set(), true);

        const initial = await cdp.evalJs(`
          const c = document.getElementById('canvas');
          const ctx = c.getContext('2d');
          const data = ctx.getImageData(0, 0, c.width, c.height).data;
          let nonBlack = 0;
          const colors = new Set();
          for (let i = 0; i < data.length; i += 4) {
            if (data[i] !== 0 || data[i + 1] !== 0 || data[i + 2] !== 0) nonBlack++;
            colors.add((data[i] << 16) | (data[i + 1] << 8) | data[i + 2]);
          }
          return {
            width: c.width,
            height: c.height,
            nonBlack,
            uniqueColors: colors.size,
            status: document.getElementById('status').textContent,
          };
        `);
        if (
          initial.width !== 320 ||
          initial.height !== 200 ||
          initial.nonBlack < 1000 ||
          initial.uniqueColors < 4 ||
          !initial.status.includes('E1M1')
        ) {
          throw new Error('Doom canvas did not render valid 320x200 E1M1 frame: ' + JSON.stringify(initial));
        }

        // Verify keyboard input (Escape opens menu -> pixels change -> Escape closes) + blur stuck-key release
        const menuDelta = await cdp.evalJs(`
          const c = document.getElementById('canvas');
          const ctx = c.getContext('2d');
          const snap = () => new Uint8Array(ctx.getImageData(0, 0, c.width, c.height).data);
          const before = snap();
          window.dispatchEvent(new KeyboardEvent('keydown', { code: 'ArrowUp', bubbles: true }));
          window.dispatchEvent(new Event('blur'));
          window.dispatchEvent(new KeyboardEvent('keydown', { code: 'Escape', bubbles: true }));
          window.dispatchEvent(new KeyboardEvent('keyup', { code: 'Escape', bubbles: true }));
          await new Promise((r) => setTimeout(r, 120));
          const duringMenu = snap();
          let diffs = 0;
          for (let i = 0; i < before.length; i += 4) {
            if (before[i] !== duringMenu[i] || before[i + 1] !== duringMenu[i + 1] || before[i + 2] !== duringMenu[i + 2]) {
              diffs++;
            }
          }
          window.dispatchEvent(new KeyboardEvent('keydown', { code: 'Escape', bubbles: true }));
          window.dispatchEvent(new KeyboardEvent('keyup', { code: 'Escape', bubbles: true }));
          return diffs;
        `);
        if (menuDelta < 100) {
          throw new Error('Expected Escape menu overlay to change canvas pixels, got diffs=' + menuDelta);
        }

        // Verify 4:3 orientation-independent fullscreen CSS rule is loaded
        const hasFullscreen43 = await cdp.evalJs(`
          let found = false;
          for (const sheet of document.styleSheets) {
            for (const rule of sheet.cssRules || []) {
              const txt = rule.cssText || '';
              if (txt.includes('fullscreen') && txt.includes('min(100vw') && txt.includes('min(100vh')) {
                found = true;
              }
            }
          }
          return found;
        `);
        if (!hasFullscreen43) {
          throw new Error('Expected orientation-independent 4:3 fullscreen CSS rule in doom.css');
        }

        // Switch to 640x400 hi-res and test save/load buttons
        await cdp.evalJs(`
          const res = document.getElementById('resSelect');
          res.value = '640';
          res.dispatchEvent(new Event('change'));
          document.getElementById('saveBtn').click();
          document.getElementById('loadBtn').click();
        `);
        await cdp.waitFor(
          "document.getElementById('canvas').width === 640 && document.getElementById('canvas').height === 400",
          'Doom 640x400 resolution switch',
          15000,
        );
        await cdp.assertClean(new Set(), true);

        // Corrupt IndexedDB WAD recovery: poison babble-doom-wads-v1 with HTML garbage, reload, and verify recovery
        await cdp.evalJs(`
          await new Promise((resolve, reject) => {
            const req = indexedDB.open('babble-doom-wads-v1', 1);
            req.onupgradeneeded = () => {
              if (!req.result.objectStoreNames.contains('wads')) {
                req.result.createObjectStore('wads');
              }
            };
            req.onsuccess = () => {
              const db = req.result;
              const tx = db.transaction('wads', 'readwrite');
              tx.objectStore('wads').put(new TextEncoder().encode('<html>404 Not Found</html>'), 'freedoom1.wad');
              tx.oncomplete = () => { db.close(); resolve(); };
              tx.onerror = () => { db.close(); reject(tx.error); };
            };
            req.onerror = () => reject(req.error);
          });
        `);
        await cdp.navigate(srv.url + '/index.html');
        await cdp.waitFor(
          "Boolean(document.getElementById('status')?.textContent?.startsWith('Running '))",
          'Doom recovery from poisoned IndexedDB WAD cache',
          30000,
          "(document.getElementById('status')?.textContent?.startsWith('Error:') || document.getElementById('status')?.textContent?.startsWith('Runtime error:')) ? document.getElementById('status').textContent : ''",
        );
        await cdp.assertClean(new Set(), true);

        console.log(
          `[PASS] Doom index.html headless Chrome + CSP E2E (320x200 -> 640x400, ${initial.uniqueColors} colors, menu/blur/4:3 CSS/save-load/corrupt-IDB recovery verified)`,
        );
      } finally {
        cdp.close();
      }
    } finally {
      await chrome.close();
      await srv.close();
    }
  } finally {
    fs.rmSync(stageDir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
  }
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  const chromeBin = findChromeBinary();
  if (!chromeBin) {
    if (opts.requireBrowser) {
      console.error('ERROR: No Chrome/Chromium binary found (set CHROME_BIN or install google-chrome/chromium).');
      process.exit(1);
    }
    console.log('[SKIP] Headless Chrome not installed; skipping browser smoke test.');
    return;
  }
  const headers = loadFirebaseBabbleHeaders(opts.firebaseJsonPath);
  if (opts.stagedBabbleDir) {
    await smokeStagedBabble(opts.stagedBabbleDir, headers, chromeBin);
  }
  if (opts.raytracerDir) {
    await smokeRaytracerCanvas(opts.raytracerDir, headers, chromeBin);
  }
  if (opts.doomDir) {
    await smokeDoomStandalone(opts.doomDir, headers, chromeBin);
  }
}

main().catch((err) => {
  console.error(err && err.stack ? err.stack : String(err));
  process.exit(1);
});
