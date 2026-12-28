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
  '.gguf': 'application/octet-stream',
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
    webgpuDir: null,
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
    } else if (arg === '--webgpu' && i + 1 < argv.length) {
      opts.webgpuDir = argv[++i];
    } else if (arg === '--firebase-json' && i + 1 < argv.length) {
      opts.firebaseJsonPath = argv[++i];
    } else if (arg === '--require-browser') {
      opts.requireBrowser = true;
    } else {
      throw new Error('Unknown argument: ' + arg);
    }
  }
  if (!opts.stagedBabbleDir && !opts.raytracerDir && !opts.doomDir && !opts.webgpuDir) {
    throw new Error(
      'Usage: smoke_browser_pages.mjs [--staged-babble <publicDir>] [--raytracer <raytracerDir>] [--doom <doomDir>] [--webgpu <webgpuDir>] [--firebase-json <path>] [--require-browser]',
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
  const pwRoot = path.join(os.homedir(), '.cache', 'ms-playwright');
  if (fs.existsSync(pwRoot)) {
    const dirs = fs
      .readdirSync(pwRoot)
      .filter((d) => d.startsWith('chromium-'))
      .sort()
      .reverse();
    for (const d of dirs) {
      for (const sub of [
        ['chrome-linux64', 'chrome'],
        ['chrome-linux', 'chrome'],
        ['chrome-mac-arm64', 'Google Chrome for Testing.app', 'Contents', 'MacOS', 'Google Chrome for Testing'],
        ['chrome-mac', 'Chromium.app', 'Contents', 'MacOS', 'Chromium'],
      ]) {
        const p = path.join(pwRoot, d, ...sub);
        if (fs.existsSync(p)) return p;
      }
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

async function launchChromeOnce(chromeBin, dirPrefix, enableWebGpu = false) {
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), dirPrefix));
  const gpuFlags = enableWebGpu
    ? [
        '--use-angle=vulkan',
        '--use-vulkan=swiftshader',
        '--enable-unsafe-webgpu',
        '--enable-unsafe-swiftshader',
        '--use-webgpu-adapter=swiftshader',
        '--disable-vulkan-surface',
      ]
    : ['--disable-gpu'];
  const args = [
    '--headless=new',
    '--window-size=1280,1024',
    '--no-sandbox',
    '--disable-setuid-sandbox',
    ...gpuFlags,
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

async function launchChrome(chromeBin, enableWebGpu = false) {
  let lastErr;
  for (let attempt = 1; attempt <= 2; attempt++) {
    try {
      return await launchChromeOnce(chromeBin, 'babble-chrome-', enableWebGpu);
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
        const navRect = document.getElementById('navPanel').getBoundingClientRect();
        const midRect = document.querySelector('.middle-col').getBoundingClientRect();
        const rightRect = document.querySelector('.right-col').getBoundingClientRect();
        const gh = document.getElementById('githubLink');
        return {
          status: document.getElementById('status').textContent,
          output: document.getElementById('output').textContent,
          activePath: document.getElementById('activeFilePath').textContent,
          editor: document.getElementById('editor').value,
          screenHidden: document.getElementById('screenPanel').hidden,
          canvasHidden: document.getElementById('canvas').hidden,
          navW: navRect.width,
          midW: midRect.width,
          rightW: rightRect.width,
          githubHref: gh?.getAttribute('href'),
          githubRel: gh?.getAttribute('rel'),
          githubTarget: gh?.getAttribute('target'),
        };
      `);
      if (
        initState.githubHref !== 'https://github.com/nlehuen/babble' ||
        initState.githubTarget !== '_blank' ||
        !String(initState.githubRel || '').includes('noopener')
      ) {
        throw new Error('Unexpected GitHub header link attributes: ' + JSON.stringify(initState));
      }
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
      if (initState.activePath !== '/workspace/examples/weekend_cover.ba') {
        throw new Error('Unexpected initial activePath: ' + initState.activePath);
      }
      if (!initState.screenHidden || !initState.canvasHidden) {
        throw new Error('Screen panel should start hidden before a graphical run');
      }
      // Verify 1/6 : 1/3 : 1/2 (1 : 2 : 3) column proportions
      if (
        initState.navW < 100 ||
        Math.abs(initState.midW / initState.navW - 2.0) > 0.08 ||
        Math.abs(initState.rightW / initState.navW - 3.0) > 0.08
      ) {
        throw new Error(
          `Expected 1:2:3 column proportions, got ${initState.navW} : ${initState.midW} : ${initState.rightW}`,
        );
      }
      if (!initState.editor.includes('import("raytracer.ba")') || !initState.editor.includes('rt.render(build(')) {
        throw new Error('Default raytracer scene source did not load into editor');
      }

      // Verify collapsible navigation rail and expand back
      const collapseCheck = await cdp.evalJs(`
        document.getElementById('collapseNavBtn').click();
        const collapsedW = document.getElementById('navPanel').getBoundingClientRect().width;
        const leftSplitterHidden = document.getElementById('splitterLeft').hidden;
        document.getElementById('expandNavBtn').click();
        const expandedW = document.getElementById('navPanel').getBoundingClientRect().width;
        return { collapsedW, leftSplitterHidden, expandedW };
      `);
      if (
        collapseCheck.collapsedW > 45 ||
        !collapseCheck.leftSplitterHidden ||
        collapseCheck.expandedW < 100
      ) {
        throw new Error('Collapsible nav widths unexpected: ' + JSON.stringify(collapseCheck));
      }

      // Verify dragging #splitterLeft resizes left vs middle columns without moving right column, and double-click resets
      const leftSplitPt = await cdp.evalJs(`
        const r = document.getElementById('splitterLeft').getBoundingClientRect();
        return { x: Math.round(r.left + r.width / 2), y: Math.round(r.top + r.height / 2) };
      `);
      await cdp.dragMouse(leftSplitPt.x, leftSplitPt.y, leftSplitPt.x + 80, leftSplitPt.y);
      const resizedCols = await cdp.evalJs(`
        return {
          navW: document.getElementById('navPanel').getBoundingClientRect().width,
          midW: document.getElementById('middleCol').getBoundingClientRect().width,
          rightW: document.getElementById('rightCol').getBoundingClientRect().width,
        };
      `);
      if (
        resizedCols.navW - initState.navW < 65 ||
        initState.midW - resizedCols.midW < 65 ||
        Math.abs(resizedCols.rightW - initState.rightW) > 3
      ) {
        throw new Error(
          'Column splitter drag did not resize left/middle cleanly: ' + JSON.stringify(resizedCols),
        );
      }
      const leftSplitAfterPt = await cdp.evalJs(`
        const r = document.getElementById('splitterLeft').getBoundingClientRect();
        return { x: Math.round(r.left + r.width / 2), y: Math.round(r.top + r.height / 2) };
      `);
      await cdp.doubleClickMouse(leftSplitAfterPt.x, leftSplitAfterPt.y);
      const resetCols = await cdp.evalJs(`
        return {
          navW: document.getElementById('navPanel').getBoundingClientRect().width,
          midW: document.getElementById('middleCol').getBoundingClientRect().width,
        };
      `);
      if (Math.abs(resetCols.midW / resetCols.navW - 2.0) > 0.08) {
        throw new Error('Column splitter double-click did not reset 1:2:3 proportions');
      }

      // Verify maximize / restore on editor and console panes
      const paneMaxCheck = await cdp.evalJs(`
        const gridW = document.getElementById('workspaceGrid').getBoundingClientRect().width;
        document.getElementById('maximizeEditorBtn').click();
        const editorMaxW = document.getElementById('middleCol').getBoundingClientRect().width;
        const navHiddenInEditorMax = document.getElementById('navPanel').getBoundingClientRect().width === 0;
        const rightHiddenInEditorMax = document.getElementById('rightCol').getBoundingClientRect().width === 0;
        document.getElementById('maximizeEditorBtn').click();

        document.getElementById('maximizeConsoleBtn').click();
        const consoleMaxW = document.getElementById('consolePanel').getBoundingClientRect().width;
        const midHiddenInConsoleMax = document.getElementById('middleCol').getBoundingClientRect().width === 0;
        document.getElementById('maximizeConsoleBtn').click();

        const restoredMidW = document.getElementById('middleCol').getBoundingClientRect().width;
        return {
          gridW,
          editorMaxW,
          navHiddenInEditorMax,
          rightHiddenInEditorMax,
          consoleMaxW,
          midHiddenInConsoleMax,
          restoredMidW,
        };
      `);
      if (
        !paneMaxCheck.navHiddenInEditorMax ||
        !paneMaxCheck.rightHiddenInEditorMax ||
        paneMaxCheck.editorMaxW < paneMaxCheck.gridW - 40 ||
        !paneMaxCheck.midHiddenInConsoleMax ||
        paneMaxCheck.consoleMaxW < paneMaxCheck.gridW - 40 ||
        Math.abs(paneMaxCheck.restoredMidW - initState.midW) > 5
      ) {
        throw new Error('Editor/Console maximize/restore check failed: ' + JSON.stringify(paneMaxCheck));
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

      // Verify dragging #splitterConsole resizes console height vs screen height, and double-click resets
      const rowBefore = await cdp.evalJs(`
        const sp = document.getElementById('splitterConsole');
        const r = sp.getBoundingClientRect();
        return {
          hidden: sp.hidden,
          x: Math.round(r.left + r.width / 2),
          y: Math.round(r.top + r.height / 2),
          consoleH: document.getElementById('consolePanel').getBoundingClientRect().height,
          screenH: document.getElementById('screenPanel').getBoundingClientRect().height,
        };
      `);
      if (rowBefore.hidden) {
        throw new Error('Expected #splitterConsole to be visible when #screenPanel is visible');
      }
      await cdp.dragMouse(rowBefore.x, rowBefore.y, rowBefore.x, rowBefore.y + 80);
      const rowAfter = await cdp.evalJs(`
        const r = document.getElementById('splitterConsole').getBoundingClientRect();
        return {
          x: Math.round(r.left + r.width / 2),
          y: Math.round(r.top + r.height / 2),
          consoleH: document.getElementById('consolePanel').getBoundingClientRect().height,
          screenH: document.getElementById('screenPanel').getBoundingClientRect().height,
        };
      `);
      if (
        rowAfter.consoleH - rowBefore.consoleH < 65 ||
        rowBefore.screenH - rowAfter.screenH < 65
      ) {
        throw new Error(
          'Console splitter drag did not resize console height cleanly: ' +
            JSON.stringify({ rowBefore, rowAfter }),
        );
      }
      await cdp.doubleClickMouse(rowAfter.x, rowAfter.y);

      // Verify screen pane maximize enlarges the canvas and fullscreen button + CSS rules are wired cleanly
      const screenMaxCheck = await cdp.evalJs(`
        const normalCanvasW = document.getElementById('canvas').getBoundingClientRect().width;
        const gridW = document.getElementById('workspaceGrid').getBoundingClientRect().width;
        document.getElementById('maximizeScreenBtn').click();
        const maxScreenW = document.getElementById('screenPanel').getBoundingClientRect().width;
        const maxCanvasRect = document.getElementById('canvas').getBoundingClientRect();
        const consoleHiddenInScreenMax = document.getElementById('consolePanel').getBoundingClientRect().height === 0;
        const fsBtnVisible = !document.getElementById('fullscreenScreenBtn').hidden;
        let hasFullscreenCss = false;
        for (const sheet of document.styleSheets) {
          for (const rule of sheet.cssRules || []) {
            const txt = rule.cssText || '';
            if (txt.includes('fullscreen') && txt.includes('100vw') && txt.includes('100vh')) {
              hasFullscreenCss = true;
            }
          }
        }
        document.getElementById('maximizeScreenBtn').click();
        return {
          gridW,
          normalCanvasW,
          maxScreenW,
          maxCanvasW: maxCanvasRect.width,
          maxCanvasH: maxCanvasRect.height,
          consoleHiddenInScreenMax,
          fsBtnVisible,
          hasFullscreenCss,
        };
      `);
      if (
        !screenMaxCheck.consoleHiddenInScreenMax ||
        screenMaxCheck.maxScreenW < screenMaxCheck.gridW - 40 ||
        screenMaxCheck.maxCanvasW <= screenMaxCheck.normalCanvasW ||
        screenMaxCheck.maxCanvasH <= 0 ||
        !screenMaxCheck.fsBtnVisible ||
        !screenMaxCheck.hasFullscreenCss
      ) {
        throw new Error('Screen maximize/fullscreen check failed: ' + JSON.stringify(screenMaxCheck));
      }

      const renderState = await cdp.evalJs(`
        const c = document.getElementById('canvas');
        const sp = document.getElementById('screenPanel');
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
          screenHidden: sp.hidden,
          width: c.width,
          height: c.height,
          nonBlack,
          output: document.getElementById('output').textContent,
          status: document.getElementById('status').textContent,
          cx: Math.round(rect.left + rect.width / 2),
          cy: Math.round(rect.top + rect.height / 2),
        };
      `);
      if (
        renderState.hidden ||
        renderState.screenHidden ||
        renderState.width !== 16 ||
        renderState.height <= 0 ||
        renderState.nonBlack === 0
      ) {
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

      // Select /workspace/examples/hello.ba from left navigation and verify screen panel hides
      await cdp.evalJs(`
        document.querySelector('[data-path="examples/hello.ba"]').click();
      `);
      await cdp.waitFor(
        "document.getElementById('editor').value.includes('Point = record')",
        'hello example load',
        10000,
      );
      await cdp.evalJs(`document.getElementById('runBtn').click();`);
      await cdp.waitFor(
        "!document.getElementById('runBtn').disabled",
        'hello example run',
        25000,
        "document.getElementById('status').textContent === 'Worker failed' ? document.getElementById('output').textContent : ''",
      );
      await cdp.assertClean(new Set(), true);

      const helloState = await cdp.evalJs(`
        return {
          hidden: document.getElementById('canvas').hidden,
          screenHidden: document.getElementById('screenPanel').hidden,
          output: document.getElementById('output').textContent,
          status: document.getElementById('status').textContent,
        };
      `);
      if (
        !helloState.hidden ||
        !helloState.screenHidden ||
        !helloState.output.includes('Point=Point(x: 3, y: 4)') ||
        !helloState.output.includes('=> 80')
      ) {
        throw new Error('Unexpected hello example state: ' + JSON.stringify(helloState));
      }

      // Edit hello.ba, create custom virtual files in IndexedDB, and execute cross-file import
      await cdp.evalJs(`
        const ed = document.getElementById('editor');
        ed.value = '# modified hello in idb\\n100 + 23\\n';
        ed.dispatchEvent(new Event('input'));
        document.getElementById('newFileBtn').click();
        document.getElementById('fileNameInput').value = 'helper.ba';
        document.getElementById('fileFormOkBtn').click();
      `);
      await cdp.waitFor(
        "document.getElementById('activeFilePath').textContent === '/workspace/helper.ba'",
        'helper.ba virtual file creation',
        10000,
      );
      await cdp.evalJs(`
        const ed = document.getElementById('editor');
        ed.value = 'export def answer = fn (): int -> (42)\\n';
        ed.dispatchEvent(new Event('input'));
        document.getElementById('newFileBtn').click();
        document.getElementById('fileNameInput').value = 'app.ba';
        document.getElementById('fileFormOkBtn').click();
      `);
      await cdp.waitFor(
        "document.getElementById('activeFilePath').textContent === '/workspace/app.ba'",
        'app.ba virtual file creation',
        10000,
      );
      await cdp.evalJs(`
        const ed = document.getElementById('editor');
        ed.value = 'def h = import("helper.ba")\\nh.answer()\\n';
        ed.dispatchEvent(new Event('input'));
        document.getElementById('runBtn').click();
      `);
      await cdp.waitFor(
        "!document.getElementById('runBtn').disabled && document.getElementById('output').textContent.includes('=> 42')",
        'cross-file virtual module execution',
        25000,
        "document.getElementById('status').textContent === 'Worker failed' ? document.getElementById('output').textContent : ''",
      );
      // Allow IndexedDB transactions to settle before reloading
      await new Promise((r) => setTimeout(r, 350));

      // Reload page to verify IndexedDB persistence of custom virtual files & example edits
      await cdp.navigate(srv.url + '/babble/');
      await cdp.waitFor(
        "document.getElementById('runBtn')?.disabled === false",
        'babble playground reload from IndexedDB',
        25000,
      );
      await cdp.assertClean(new Set(), true);

      const postReload = await cdp.evalJs(`
        return {
          activePath: document.getElementById('activeFilePath').textContent,
          editor: document.getElementById('editor').value,
          hasHelper: Boolean(document.querySelector('[data-path="helper.ba"]')),
          hasApp: Boolean(document.querySelector('[data-path="app.ba"]')),
        };
      `);
      if (
        postReload.activePath !== '/workspace/app.ba' ||
        !postReload.editor.includes('import("helper.ba")') ||
        !postReload.hasHelper ||
        !postReload.hasApp
      ) {
        throw new Error('IndexedDB virtual files did not persist across reload: ' + JSON.stringify(postReload));
      }

      // Switch to modified examples/hello.ba and verify Reset button + confirmation restores pristine state
      await cdp.evalJs(`
        document.querySelector('[data-path="examples/hello.ba"]').click();
      `);
      await cdp.waitFor(
        "document.getElementById('editor').value.includes('# modified hello in idb')",
        'persisted modified hello.ba load',
        10000,
      );
      await cdp.evalJs(`
        document.getElementById('resetBtn').click();
        if (document.getElementById('confirmModal').hidden) {
          throw new Error('Expected Reset confirmation modal to open');
        }
        document.getElementById('confirmOkBtn').click();
      `);
      await cdp.waitFor(
        "document.getElementById('editor').value.includes('Point = record')",
        'Reset restores pristine examples/hello.ba',
        10000,
      );
      const afterReset = await cdp.evalJs(`
        return {
          activePath: document.getElementById('activeFilePath').textContent,
          hasHelper: Boolean(document.querySelector('[data-path="helper.ba"]')),
        };
      `);
      if (afterReset.activePath.includes('(modified)') || !afterReset.hasHelper) {
        throw new Error('Reset failed or deleted custom virtual file: ' + JSON.stringify(afterReset));
      }

      // Verify default-On Types inlay hints rendered by babble-lsp.wasm on examples/hello.ba
      await cdp.waitFor(
        "document.getElementById('inlayHintsBtn') && !document.getElementById('inlayHintsBtn').disabled && document.querySelectorAll('#cm-host .cm-babble-inlay-hint').length > 0",
        'default-on Babble LSP inlay hints on examples/hello.ba',
        25000,
      );
      const inlayState = await cdp.evalJs(`
        return {
          pressed: document.getElementById('inlayHintsBtn').getAttribute('aria-pressed'),
          hints: Array.from(document.querySelectorAll('#cm-host .cm-babble-inlay-hint')).map((n) => n.textContent),
          stdVisible: !document.getElementById('stdSection').hidden,
          hasSavePng: Boolean(document.getElementById('savePngBtn')),
        };
      `);
      if (
        inlayState.pressed !== 'true' ||
        !inlayState.hints.some((h) => h.includes('Point')) ||
        !inlayState.stdVisible ||
        !inlayState.hasSavePng
      ) {
        throw new Error('Unexpected LSP inlay hint / std / savePng state: ' + JSON.stringify(inlayState));
      }

      // Expand std/ section, preview std/math.ba in read-only mode, and return via Back button
      await cdp.evalJs(`
        document.getElementById('stdToggleBtn').click();
        const stdMathBtn = document.querySelector('[data-path="std/math.ba"]');
        if (!stdMathBtn) {
          throw new Error('Missing std/math.ba tree button');
        }
        stdMathBtn.click();
      `);
      await cdp.waitFor(
        "!document.getElementById('readOnlyBanner').hidden && document.getElementById('activeFilePath').textContent.includes('std/math.ba')",
        'read-only std/math.ba preview banner',
        10000,
      );
      await cdp.evalJs(`document.getElementById('readOnlyBackBtn').click();`);
      await cdp.waitFor(
        "document.getElementById('readOnlyBanner').hidden && document.getElementById('activeFilePath').textContent === '/workspace/examples/hello.ba'",
        'return from read-only std/math.ba preview',
        10000,
      );

      // Verify Share button generates #example= permalink cleanly under strict CSP
      await cdp.evalJs(`document.getElementById('shareBtn').click();`);
      await cdp.waitFor(
        "window.location.hash.startsWith('#example=') && (document.getElementById('status').textContent.includes('shareable link') || document.getElementById('status').textContent.includes('Share link ready'))",
        'share permalink generation',
        10000,
      );
      await cdp.assertClean(new Set(), true);

      console.log(
        `[PASS] Staged /babble/ headless Chrome + CSP smoke (${initState.activePath}: ${renderState.width}x${renderState.height}, 1:2:3 layout, IndexedDB VFS + Reset + LSP Inlay Hints + std/ + Share verified)`,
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

async function smokeWebGpuPageOnce(srv, chromeBin) {
  const chrome = await launchChrome(chromeBin, true);
  try {
    const cdp = await openCdpPage(chrome.debugPort);
    try {
      await cdp.navigate(srv.url + '/index.html');
      await cdp.waitFor(
        "document.getElementById('status')?.dataset?.done === '1'",
        'WebGPU compute smoke page',
        30000,
        "document.getElementById('status')?.dataset?.error || ''",
      );
      await cdp.assertClean(new Set(), false);
      const summary = await cdp.evalJs(`
        return {
          status: document.getElementById('status')?.textContent || '',
          output: document.getElementById('output')?.textContent || '',
        };
      `);
      if (!summary.status.startsWith('PASS')) {
        throw new Error(
          'WebGPU smoke page failed: ' + summary.status + '\n' + summary.output,
        );
      }
      if (summary.output) {
        console.log(summary.output);
      }
      console.log(`[PASS] WebGPU WasmGC + JSPI compute smoke (${summary.status})`);
    } finally {
      cdp.close();
    }
  } finally {
    await chrome.close();
  }
}

async function smokeWebGpuPage(webgpuDir, headers, chromeBin) {
  const srv = await startStaticServer(webgpuDir, headers);
  try {
    try {
      await smokeWebGpuPageOnce(srv, chromeBin);
    } catch (firstErr) {
      const msg = String(firstErr && firstErr.message ? firstErr.message : firstErr);
      if (
        msg.includes('A valid external Instance reference no longer exists') ||
        msg.includes('Missing active GPUDevice') ||
        msg.includes('requestDevice') ||
        msg.includes('requestAdapter')
      ) {
        console.warn('[WARN] Retrying WebGPU smoke page after transient Dawn init error: ' + msg);
        await smokeWebGpuPageOnce(srv, chromeBin);
      } else {
        throw firstErr;
      }
    }
  } finally {
    await srv.close();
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
  if (opts.webgpuDir) {
    await smokeWebGpuPage(opts.webgpuDir, headers, chromeBin);
  }
}

main().catch((err) => {
  console.error(err && err.stack ? err.stack : String(err));
  process.exit(1);
});
