const PRESETS = {
  doom: `def doom = import("doom.ba")

# Interpreted Babble launcher -> runs compiled doom.wasm at 35 Hz!
# Edit mission (1..9), skill, resolution (320x200 or 640x400), or flags and press Run.
# Controls: WASD / Arrows, Click canvas for Mouse Look, LMB/Ctrl fire,
#           Space/E use, Shift run, 1-7 weapons, Tab automap, Esc menu, F6/F9 save/load.
doom.launch(
    wad: "freedoom1.wad",
    episode: 1,
    mission: 1,
    skill: doom.Skill.HURT_ME_PLENTY,
    width: 320,
    height: 200,
    startImmediately: true,
    godMode: false,
    allWeapons: false,
    noMonsters: false,
    mouseSensitivity: 1.0
)`,
  hello: `def Point = record (x: int, y: int) (
    def norm2 = fn (): int -> (this.x * this.x + this.y * this.y)
)

def sumTail = fn (n: int, acc: int): int -> (
    if n == 0 then (acc) else (recurse(n - 1, acc + n))
)

def p = Point(3, 4)
def tag = match p
    case is Point(3, def y) then ("x=3, y=" + y)
    else ("other")

println("Point=", p)
println("norm2=", p.norm2())
println("match=", tag)
println("sumTail(100)=", sumTail(100, 0))
p.norm2() + sumTail(10, 0)`,
  bitwise: `def makeAdder = fn (base: int): fn (int): int -> (
    fn (x: int): int -> (base + x)
)
def add10 = makeAdder(10)
def mask = ((0xF0 & 0x3C) | 0x05) ^ 0x01
println("add10(32)=", add10(32))
println("mask=", mask)
println("shifted=", mask << 2)
add10(mask)`,
  exceptions: `def log = list of string ()
try (
    log.add("try")
    throw exception("handled in Wasm!")
) catch e: exception (
    log.add("catch:" + e.getMessage())
) finally (
    log.add("finally")
)
println(log)
log.size()`,
};

// Raytracer presets: shared scene modules from examples/raytracer/scenes/, fetched on demand
// with an interactive `rt.render(build(...))` entry call appended for the playground editor.
const SCENE_PRESETS = {
  weekend_cover: {
    file: 'weekend_cover.ba',
    call: 'rt.render(build(imageWidth: 320, samplesPerPixel: 64))',
  },
  three_spheres: {
    file: 'three_spheres.ba',
    call: 'rt.render(build(imageWidth: 320, samplesPerPixel: 64))',
  },
  triceratops: {
    file: 'triceratops.ba',
    call: 'rt.render(build(imageWidth: 240, samplesPerPixel: 16))',
  },
  cornell_box: {
    file: 'cornell_box.ba',
    call: 'rt.render(build(imageWidth: 200, samplesPerPixel: 64))',
  },
  sdf_cube: {
    file: 'sdf_cube.ba',
    call: 'rt.render(build(imageWidth: 240, samplesPerPixel: 32))',
  },
  sdf_sculpture: {
    file: 'sdf_sculpture.ba',
    call: 'rt.render(build(imageWidth: 320, samplesPerPixel: 64))',
  },
  fractal_terrain: {
    file: 'fractal_terrain.ba',
    call: 'rt.render(build(imageWidth: 320, samplesPerPixel: 48))',
  },
};

const DOOM_DB_NAME = 'babble-doom-wads-v1';
const DOOM_DB_STORE = 'wads';

const DOOM_KEY_MAP = {
  KeyW: 1,
  ArrowUp: 1,
  KeyS: 2,
  ArrowDown: 2,
  ArrowLeft: 3,
  ArrowRight: 4,
  KeyA: 5,
  KeyD: 6,
  ControlLeft: 7,
  ControlRight: 7,
  Space: 8,
  KeyE: 8,
  ShiftLeft: 9,
  ShiftRight: 9,
  Tab: 10,
  Escape: 11,
  Enter: 12,
  Backspace: 13,
  Equal: 14,
  NumpadAdd: 14,
  Minus: 15,
  NumpadSubtract: 15,
  F6: 16,
  F9: 17,
  Digit1: 21,
  Digit2: 22,
  Digit3: 23,
  Digit4: 24,
  Digit5: 25,
  Digit6: 26,
  Digit7: 27,
};

async function fetchSceneSource(presetDef) {
  const candidates = [
    './scenes/' + presetDef.file,
    './target/scenes/' + presetDef.file,
    '../raytracer/scenes/' + presetDef.file,
  ];
  let lastErr = null;
  for (const url of candidates) {
    try {
      const resp = await fetch(url);
      if (!resp.ok) {
        lastErr = new Error('HTTP ' + resp.status + ' fetching ' + url);
        continue;
      }
      const text = (await resp.text()).trimEnd();
      return (
        text +
        '\n\n# Render in raytracer.wasm (drag the image to orbit, double-click to reset)\n' +
        presetDef.call +
        '\n'
      );
    } catch (err) {
      lastErr = err;
    }
  }
  throw lastErr;
}

// Modules the guest can import, fetched at start-up (imports run synchronously inside Wasm).
const GUEST_MODULES = {
  'raytracer.ba': './guest/raytracer.ba',
  'doom.ba': './guest/doom.ba',
};

const editor = document.getElementById('editor');
const output = document.getElementById('output');
const status = document.getElementById('status');
const runBtn = document.getElementById('runBtn');
const stopBtn = document.getElementById('stopBtn');
const formatBtn = document.getElementById('formatBtn');
const wadBtn = document.getElementById('wadBtn');
const wadFile = document.getElementById('wadFile');
const preset = document.getElementById('preset');
const canvas = document.getElementById('canvas');
const ctx = canvas.getContext('2d');

const WHEEL_SETTLE_MS = 150;

const state = {
  mjsUrl: null,
  wasmBytes: null,
  rtMjsUrl: null,
  rtWasmBytes: null,
  doomMjsUrl: null,
  doomWasmBytes: null,
  doomActive: false,
  doomRunId: 0,
  doomPendingWad: null,
  doomWadCache: new Map(),
  doomMouseButtons: 0,
  doomAudioCtx: null,
  doomActiveVoices: 0,
  doomSfxBuffers: new Map(),
  guestModules: {},
  imageData: null,
  worker: null,
  // Camera view adjustments applied on top of the scene's camera.
  orbitYaw: 0,
  orbitPitch: 0,
  zoomScale: 1,
  pendingPanX: 0,
  pendingPanY: 0,
  hasPanned: false,
  pendingReset: false,
  canOrbit: false, // the last run rendered, so its world can be traced again
  drag: null, // { mode, x, y, lastX, lastY, yaw, pitch } while dragging
  lastMode: 'orbit', // 'orbit' | 'pan' | 'zoom'
  orbitBusy: false, // a view render is running in the worker
  orbitPending: false, // a full-quality render is owed once the previews stop
  sentViewKey: '', // the view key of the last request
  wheelTimer: null,
  runSeq: 0,
  activeRunId: 0,
  cmEditor: null,
};

function setEditorValue(text) {
  editor.value = text;
  if (state.cmEditor) {
    state.cmEditor.setDoc(text);
  }
}

function clearWheelTimer() {
  if (state.wheelTimer !== null) {
    clearTimeout(state.wheelTimer);
    state.wheelTimer = null;
  }
}

function resetOrbit() {
  state.orbitYaw = 0;
  state.orbitPitch = 0;
  state.zoomScale = 1;
  state.pendingPanX = 0;
  state.pendingPanY = 0;
  state.hasPanned = false;
  state.pendingReset = false;
  clearWheelTimer();
}

function openDoomWadDb() {
  return new Promise((resolve) => {
    const idb = window.indexedDB;
    if (!idb) {
      resolve(null);
      return;
    }
    try {
      const req = idb.open(DOOM_DB_NAME, 1);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(DOOM_DB_STORE)) {
          db.createObjectStore(DOOM_DB_STORE);
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
}

function isValidWadBytes(bytes) {
  if (!bytes || bytes.byteLength < 12) return false;
  const b0 = bytes[0];
  const b1 = bytes[1];
  const b2 = bytes[2];
  const b3 = bytes[3];
  const isIwad = b0 === 73 && b1 === 87 && b2 === 65 && b3 === 68;
  const isPwad = b0 === 80 && b1 === 87 && b2 === 65 && b3 === 68;
  return isIwad || isPwad;
}

async function idbGetDoomWad(key) {
  const db = await openDoomWadDb();
  if (!db) return null;
  return new Promise((resolve) => {
    let result = null;
    try {
      const tx = db.transaction(DOOM_DB_STORE, 'readonly');
      const req = tx.objectStore(DOOM_DB_STORE).get(key);
      req.onsuccess = () => {
        const val = req.result;
        result = val instanceof Uint8Array ? val : val ? new Uint8Array(val) : null;
      };
      tx.oncomplete = () => {
        db.close();
        resolve(result);
      };
      tx.onerror = () => {
        db.close();
        resolve(null);
      };
      tx.onabort = () => {
        db.close();
        resolve(null);
      };
    } catch {
      db.close();
      resolve(null);
    }
  });
}

async function idbDeleteDoomWad(key) {
  const db = await openDoomWadDb();
  if (!db) return;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(DOOM_DB_STORE, 'readwrite');
      tx.objectStore(DOOM_DB_STORE).delete(key);
      tx.oncomplete = () => {
        db.close();
        resolve();
      };
      tx.onerror = () => {
        db.close();
        resolve();
      };
      tx.onabort = () => {
        db.close();
        resolve();
      };
    } catch {
      db.close();
      resolve();
    }
  });
}

async function idbPutDoomWad(key, bytes) {
  if (!isValidWadBytes(bytes)) return;
  const db = await openDoomWadDb();
  if (!db) return;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(DOOM_DB_STORE, 'readwrite');
      tx.objectStore(DOOM_DB_STORE).put(bytes, key);
      tx.oncomplete = () => {
        db.close();
        resolve();
      };
      tx.onerror = () => {
        db.close();
        resolve();
      };
      tx.onabort = () => {
        db.close();
        resolve();
      };
    } catch {
      db.close();
      resolve();
    }
  });
}

function bytesToBase64(u8) {
  let bin = '';
  for (let i = 0; i < u8.length; i++) {
    bin += String.fromCharCode(u8[i]);
  }
  return btoa(bin);
}

function base64ToBytes(b64) {
  const bin = atob(b64);
  const u8 = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    u8[i] = bin.charCodeAt(i);
  }
  return u8;
}

function loadDoomSavesFromStorage() {
  const out = {};
  if (typeof localStorage === 'undefined') return out;
  for (let slot = 0; slot < 6; slot++) {
    try {
      const raw = localStorage.getItem('babble-doom-slot-' + slot);
      if (raw) out[slot] = base64ToBytes(raw);
    } catch {
      // Ignore storage access errors
    }
  }
  return out;
}

function ensureDoomAudio() {
  const AudioCtx = window.AudioContext || window.webkitAudioContext;
  if (!state.doomAudioCtx && AudioCtx) {
    state.doomAudioCtx = new AudioCtx();
  }
  if (state.doomAudioCtx && state.doomAudioCtx.state === 'suspended') {
    state.doomAudioCtx.resume().catch(() => {});
  }
  return state.doomAudioCtx;
}

function playDoomSfx(sfxId, volume, pan) {
  if (state.doomActiveVoices >= 24) return;
  const ac = ensureDoomAudio();
  if (!ac || ac.state !== 'running') return;
  const entry = state.doomSfxBuffers.get(sfxId);
  if (!entry) return;
  try {
    if (!entry.audioBuffer) {
      const buf = ac.createBuffer(1, entry.floatData.length, entry.sampleRate);
      buf.getChannelData(0).set(entry.floatData);
      entry.audioBuffer = buf;
    }
    const src = ac.createBufferSource();
    src.buffer = entry.audioBuffer;
    const gain = ac.createGain();
    gain.gain.value = Math.max(0, Math.min(1, volume / 255.0)) * 0.45;
    let panner = null;
    if (typeof ac.createStereoPanner === 'function') {
      panner = ac.createStereoPanner();
      panner.pan.value = Math.max(-1, Math.min(1, pan / 127.0));
      src.connect(panner);
      panner.connect(gain);
    } else {
      src.connect(gain);
    }
    gain.connect(ac.destination);
    state.doomActiveVoices += 1;
    src.onended = () => {
      state.doomActiveVoices = Math.max(0, state.doomActiveVoices - 1);
      try {
        src.disconnect();
        if (panner) panner.disconnect();
        gain.disconnect();
      } catch {
        // Ignore teardown errors
      }
    };
    src.start();
  } catch {
    // Ignore audio errors
  }
}

function releaseDoomInputs() {
  state.doomMouseButtons = 0;
  if (state.doomActive && state.worker) {
    state.worker.postMessage({ type: 'doom_clear_input', id: state.doomRunId });
  }
}

function stopDoomSession() {
  if ((state.doomActive || state.doomRunId) && state.worker) {
    state.worker.postMessage({ type: 'doom_stop' });
  }
  state.doomActive = false;
  state.doomRunId = 0;
  state.doomPendingWad = null;
  state.doomMouseButtons = 0;
  state.doomSfxBuffers.clear();
  canvas.classList.remove('doom-canvas');
  if (document.pointerLockElement === canvas && typeof document.exitPointerLock === 'function') {
    document.exitPointerLock();
  }
}

async function resolveDoomWadBytes(wadName) {
  const name = wadName || 'freedoom1.wad';
  if (state.doomWadCache.has(name)) {
    return state.doomWadCache.get(name);
  }
  const fromIdb = await idbGetDoomWad(name);
  if (isValidWadBytes(fromIdb)) {
    state.doomWadCache.set(name, fromIdb);
    return fromIdb;
  } else if (fromIdb) {
    await idbDeleteDoomWad(name);
  }
  const candidates = ['./' + name, './target/' + name, '../doom/target/' + name];
  for (const url of candidates) {
    try {
      const head = await fetch(url, { method: 'HEAD' });
      if (!head.ok) continue;
      const resp = await fetch(url);
      if (!resp.ok) continue;
      const bytes = new Uint8Array(await resp.arrayBuffer());
      if (isValidWadBytes(bytes)) {
        state.doomWadCache.set(name, bytes);
        await idbPutDoomWad(name, bytes);
        return bytes;
      }
    } catch {
      // Try next candidate
    }
  }
  return null;
}

function startDoomInWorker(runId, wadName, wadBytes) {
  if (!state.worker || !state.doomMjsUrl || !state.doomWasmBytes) return;
  state.doomActive = true;
  state.doomRunId = runId;
  state.doomPendingWad = null;
  state.doomSfxBuffers.clear();
  canvas.classList.add('doom-canvas');
  canvas.style.width = '640px';
  canvas.hidden = false;
  stopBtn.disabled = false;
  status.textContent = 'Initializing ' + wadName + ' in doom.wasm...';
  state.worker.postMessage({
    type: 'doom_start',
    id: runId,
    doomMjsUrl: state.doomMjsUrl,
    doomWasmBytes: state.doomWasmBytes,
    wadBytes,
    wadName,
    saves: loadDoomSavesFromStorage(),
  });
}

async function beginDoomAfterLaunch(runId, wadName) {
  if (wadBtn) wadBtn.hidden = false;
  status.textContent = 'Loading ' + wadName + '...';
  const bytes = await resolveDoomWadBytes(wadName);
  if (state.doomRunId !== runId) return;
  if (!bytes) {
    state.doomPendingWad = { runId, wadName };
    status.textContent =
      'WAD "' +
      wadName +
      '" not found locally. Run ./examples/doom/fetch_wad.sh or click Load .WAD... (or drop a .wad onto the canvas).';
    canvas.hidden = false;
    canvas.classList.add('doom-canvas');
    return;
  }
  startDoomInWorker(runId, wadName, bytes);
}

async function loadPreset(name, onlyIfEmpty = false) {
  resetOrbit();
  if (wadBtn) {
    wadBtn.hidden = name !== 'doom' && !state.doomActive && !state.doomPendingWad;
  }
  if (PRESETS[name] !== undefined) {
    if (!onlyIfEmpty || editor.value === '') setEditorValue(PRESETS[name]);
    return;
  }
  const scene = SCENE_PRESETS[name];
  if (!scene) return;
  try {
    const text = await fetchSceneSource(scene);
    if (preset.value === name && (!onlyIfEmpty || editor.value === '')) {
      setEditorValue(text);
    }
  } catch (err) {
    if (preset.value === name) {
      if (onlyIfEmpty && editor.value === '') {
        preset.value = 'hello';
        setEditorValue(PRESETS.hello);
      } else {
        output.textContent = String(err);
      }
    }
  }
}

function ensureWorker() {
  if (state.worker) return state.worker;
  const worker = new Worker('./playground-worker.js', { type: 'module' });
  state.worker = worker;
  worker.addEventListener('message', (event) => {
    const data = event.data;
    const { id, type } = data;
    if (type === 'doom_frame') {
      if (!state.doomActive || id !== state.doomRunId) return;
      const { width, height, rgba } = data;
      if (canvas.width !== width || canvas.height !== height || !state.imageData) {
        canvas.width = width;
        canvas.height = height;
        state.imageData = ctx.createImageData(width, height);
      }
      state.imageData.data.set(rgba);
      ctx.putImageData(state.imageData, 0, 0);
      return;
    }
    if (type === 'doom_started') {
      if (id !== state.doomRunId) return;
      const ep = data.episode || 1;
      status.textContent =
        'Doom running (' +
        data.wadName +
        ', E' +
        ep +
        'M' +
        data.map +
        ', ' +
        data.width +
        'x' +
        data.height +
        ') — click canvas for mouse look, WASD/Arrows to move';
      if (typeof canvas.focus === 'function') canvas.focus();
      return;
    }
    if (type === 'doom_sfx_upload') {
      if (!state.doomActive || id !== state.doomRunId) return;
      const pcm = data.pcm;
      if (!pcm || pcm.length === 0 || data.sampleRate < 3000 || data.sampleRate > 96000) return;
      const floatData = new Float32Array(pcm.length);
      for (let i = 0; i < pcm.length; i++) {
        floatData[i] = (pcm[i] - 128) / 128.0;
      }
      state.doomSfxBuffers.set(data.sfxId, {
        sampleRate: data.sampleRate,
        floatData,
        audioBuffer: null,
      });
      return;
    }
    if (type === 'doom_sfx_play') {
      if (!state.doomActive || id !== state.doomRunId) return;
      playDoomSfx(data.sfxId, data.volume, data.pan);
      return;
    }
    if (type === 'doom_save') {
      if (typeof localStorage !== 'undefined') {
        try {
          localStorage.setItem('babble-doom-slot-' + data.slot, bytesToBase64(data.bytes));
        } catch {
          status.textContent =
            'Saved in session memory (browser localStorage quota full; reload will not persist)';
        }
      }
      return;
    }
    if (type === 'doom_error') {
      if (id !== state.doomRunId) return;
      stopDoomSession();
      stopBtn.disabled = true;
      const div = document.createElement('div');
      div.className = 'error-line';
      div.textContent = 'Doom error: ' + data.error;
      output.appendChild(div);
      status.textContent = 'Doom error';
      return;
    }

    if (id !== state.activeRunId) return;
    if (type === 'begin') {
      const { width, height } = data;
      if (canvas.width !== width || canvas.height !== height || !state.imageData) {
        canvas.width = width;
        canvas.height = height;
        canvas.style.width = Math.min(width * 2, 860) + 'px';
        state.imageData = ctx.createImageData(width, height);
      }
      canvas.hidden = false;
      if (!state.orbitBusy) {
        status.textContent = 'Rendering ' + width + 'x' + height + ' in raytracer.wasm...';
      }
      return;
    }
    if (type === 'rows') {
      const { y0, rows } = data;
      if (!state.imageData) return;
      state.imageData.data.set(rows, y0 * state.imageData.width * 4);
      const rowCount = rows.length / (state.imageData.width * 4);
      ctx.putImageData(state.imageData, 0, 0, 0, y0, state.imageData.width, rowCount);
      return;
    }
    const { stdout, result, error, ms, doomPending, doomWadName } = data;
    state.activeRunId = 0;
    runBtn.disabled = false;
    if (!doomPending) {
      stopBtn.disabled = true;
    }
    if (state.orbitBusy) {
      orbitDone(error, ms);
      return;
    }
    state.canOrbit = !error && !doomPending && !canvas.hidden;

    if (stdout) {
      output.appendChild(document.createTextNode(stdout));
    }
    if (error) {
      const div = document.createElement('div');
      div.className = 'error-line';
      div.textContent = 'Error: ' + error;
      output.appendChild(div);
    } else {
      const div = document.createElement('div');
      div.className = 'result-line';
      div.textContent = '=> ' + result;
      output.appendChild(div);
    }
    if (doomPending) {
      state.doomRunId = id;
      stopBtn.disabled = false;
      beginDoomAfterLaunch(id, doomWadName || 'freedoom1.wad');
      return;
    }
    status.textContent =
      'Ran in ' +
      ms +
      ' ms' +
      (state.canOrbit
        ? ' (drag the image to orbit, Shift+drag to pan, wheel to zoom, double-click to reset)'
        : '');
  });
  worker.addEventListener('error', (event) => {
    const msg = event && event.message ? event.message : 'Worker execution error';
    state.activeRunId = 0;
    state.orbitBusy = false;
    state.canOrbit = false;
    state.drag = null;
    stopDoomSession();
    clearWheelTimer();
    stopBtn.disabled = true;
    runBtn.disabled = false;
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = 'Error: ' + msg;
    output.appendChild(div);
    status.textContent = 'Worker failed';
    if (state.worker) {
      state.worker.terminate();
      state.worker = null;
    }
  });
  return worker;
}

function stopRun(reason) {
  if (!state.activeRunId && !state.doomActive && !state.doomPendingWad && !state.doomRunId) return;
  state.activeRunId = 0;
  state.orbitBusy = false;
  state.orbitPending = false;
  state.canOrbit = false;
  state.drag = null;
  stopDoomSession();
  clearWheelTimer();
  if (state.worker) {
    state.worker.terminate();
    state.worker = null;
  }
  stopBtn.disabled = true;
  runBtn.disabled = false;
  if (reason) {
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = reason;
    output.appendChild(div);
    status.textContent = 'Stopped';
  }
}

// Loads one compiled module: the first candidate whose .mjs and .wasm both exist.
async function loadWasm(candidates) {
  let lastErr = null;
  for (const candidate of candidates) {
    try {
      const mjsResp = await fetch(candidate.mjs, { method: 'HEAD' });
      if (!mjsResp.ok) {
        lastErr = new Error('HTTP ' + mjsResp.status + ' fetching ' + candidate.mjs);
        continue;
      }
      const resp = await fetch(candidate.wasm);
      if (!resp.ok) {
        lastErr = new Error('HTTP ' + resp.status + ' fetching ' + candidate.wasm);
        continue;
      }
      return {
        mjsUrl: new URL(candidate.mjs, window.location.href).href,
        bytes: new Uint8Array(await resp.arrayBuffer()),
      };
    } catch (err) {
      lastErr = err;
    }
  }
  throw lastErr;
}

// raytracer.wasm, doom.wasm, and guest modules are optional: without them only those demos fail.
async function loadLinkedModules() {
  try {
    const rt = await loadWasm([
      { mjs: './raytracer.mjs', wasm: './raytracer.wasm' },
      { mjs: './target/raytracer.mjs', wasm: './target/raytracer.wasm' },
    ]);
    state.rtMjsUrl = rt.mjsUrl;
    state.rtWasmBytes = rt.bytes;
  } catch (err) {
    console.warn('raytracer.wasm not loaded:', err);
  }
  try {
    const doom = await loadWasm([
      { mjs: './doom.mjs', wasm: './doom.wasm' },
      { mjs: './target/doom.mjs', wasm: './target/doom.wasm' },
      { mjs: '../doom/target/doom.mjs', wasm: '../doom/target/doom.wasm' },
    ]);
    state.doomMjsUrl = doom.mjsUrl;
    state.doomWasmBytes = doom.bytes;
  } catch {
    // doom.wasm is optional in raytracer-only test harnesses
  }
  for (const [spec, url] of Object.entries(GUEST_MODULES)) {
    try {
      const head = await fetch(url, { method: 'HEAD' });
      if (!head.ok) continue;
      const resp = await fetch(url);
      if (resp.ok) state.guestModules[spec] = await resp.text();
    } catch {
      // Guest module optional when absent in minimal test fixtures
    }
  }
}

function runCode() {
  if (!state.mjsUrl || !state.wasmBytes) return;
  if (state.activeRunId || state.doomActive || state.doomPendingWad || state.doomRunId) {
    stopRun(null);
  }
  output.textContent = '';
  canvas.hidden = true;
  canvas.classList.remove('doom-canvas');
  state.imageData = null;
  state.canOrbit = false;
  state.orbitPending = false;
  clearWheelTimer();
  state.pendingPanX = 0;
  state.pendingPanY = 0;
  state.hasPanned = false;
  state.pendingReset = false;
  runBtn.disabled = true;
  stopBtn.disabled = false;
  status.textContent = 'Running...';

  const id = ++state.runSeq;
  state.activeRunId = id;
  ensureWorker().postMessage({
    id,
    mjsUrl: state.mjsUrl,
    wasmBytes: state.wasmBytes,
    rtMjsUrl: state.rtMjsUrl,
    rtWasmBytes: state.rtWasmBytes,
    doomMjsUrl: state.doomMjsUrl,
    doomWasmBytes: state.doomWasmBytes,
    modules: state.guestModules,
    source: editor.value,
    yaw: state.orbitYaw,
    pitch: state.orbitPitch,
    zoom: state.zoomScale,
  });
}

// Asks the worker to trace the last world again from the current camera view: one sample per
// pixel while dragging or zooming, adaptive sampling up to the scene's count once interaction ends.
function requestOrbit(preview) {
  if (!state.canOrbit || !state.worker) return;
  if (state.orbitBusy) {
    state.orbitPending = true;
    return;
  }
  state.orbitBusy = true;
  if (!preview) state.orbitPending = false;
  const panX = state.pendingPanX;
  const panY = state.pendingPanY;
  const reset = state.pendingReset;
  state.pendingPanX = 0;
  state.pendingPanY = 0;
  state.pendingReset = false;
  state.sentViewKey = state.orbitYaw + ',' + state.orbitPitch + ',' + state.zoomScale;
  const id = ++state.runSeq;
  state.activeRunId = id;
  stopBtn.disabled = false;
  const verb =
    state.lastMode === 'pan' ? 'Panning' : state.lastMode === 'zoom' ? 'Zooming' : 'Orbiting';
  status.textContent = preview ? verb + ' (preview)...' : 'Rendering in raytracer.wasm...';
  state.worker.postMessage({
    type: 'orbit',
    id,
    yaw: state.orbitYaw,
    pitch: state.orbitPitch,
    zoom: state.zoomScale,
    panX,
    panY,
    reset,
    samples: preview ? 1 : 0,
  });
}

function orbitDone(error, ms) {
  state.orbitBusy = false;
  if (error) {
    state.canOrbit = false;
    clearWheelTimer();
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = 'Error: ' + error;
    output.appendChild(div);
    status.textContent = 'Orbit failed';
    return;
  }
  if (state.drag || state.wheelTimer !== null) {
    // Still interacting: preview newest view if it moved; the full render waits for settle.
    state.orbitPending = true;
    if (
      state.sentViewKey !== state.orbitYaw + ',' + state.orbitPitch + ',' + state.zoomScale ||
      state.pendingPanX !== 0 ||
      state.pendingPanY !== 0
    ) {
      requestOrbit(true);
    } else {
      const verb =
        state.lastMode === 'pan' ? 'Panning' : state.lastMode === 'zoom' ? 'Zooming' : 'Orbiting';
      status.textContent = verb + ' (preview)';
    }
  } else if (state.orbitPending) {
    state.orbitPending = false;
    requestOrbit(false);
  } else {
    const zoomPct = Math.round(100 / state.zoomScale);
    const extras =
      (zoomPct !== 100 ? ', zoom ' + zoomPct + '%' : '') + (state.hasPanned ? ', panned' : '');
    status.textContent =
      'Rendered in ' +
      ms +
      ' ms (yaw ' +
      Math.round(state.orbitYaw) +
      '°, pitch ' +
      Math.round(state.orbitPitch) +
      '°' +
      extras +
      ')';
  }
}

async function handleUserWadFile(file) {
  if (!file) return;
  const bytes = new Uint8Array(await file.arrayBuffer());
  if (!isValidWadBytes(bytes)) {
    status.textContent = 'Invalid WAD file: ' + file.name + ' (expected IWAD or PWAD header)';
    return;
  }
  state.doomWadCache.set(file.name, bytes);
  await idbPutDoomWad(file.name, bytes);
  if (state.doomPendingWad) {
    startDoomInWorker(state.doomPendingWad.runId, file.name, bytes);
  } else if (state.doomActive && state.worker) {
    startDoomInWorker(state.doomRunId, file.name, bytes);
  } else {
    status.textContent =
      'Loaded ' + file.name + ' (' + Math.round(bytes.byteLength / 1024) + ' KB). Click Run to play.';
  }
}

function wireEvents() {
  preset.addEventListener('change', () => {
    loadPreset(preset.value);
  });

  if (wadBtn && wadFile) {
    wadBtn.addEventListener('click', () => wadFile.click());
    wadFile.addEventListener('change', () => {
      const file = wadFile.files && wadFile.files[0];
      wadFile.value = '';
      if (file) {
        handleUserWadFile(file).catch((err) => {
          status.textContent = 'WAD error: ' + (err && err.message ? err.message : String(err));
        });
      }
    });
  }

  canvas.addEventListener('dragover', (e) => {
    if (preset.value !== 'doom' && !state.doomActive && !state.doomPendingWad) return;
    e.preventDefault();
  });
  canvas.addEventListener('drop', (e) => {
    if (preset.value !== 'doom' && !state.doomActive && !state.doomPendingWad) return;
    e.preventDefault();
    const file = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
    if (file) {
      handleUserWadFile(file).catch((err) => {
        status.textContent = 'WAD error: ' + (err && err.message ? err.message : String(err));
      });
    }
  });

  if (editor && typeof editor.addEventListener === 'function') {
    editor.addEventListener('focus', releaseDoomInputs);
  }

  canvas.addEventListener('click', () => {
    if (!state.doomActive) return;
    ensureDoomAudio();
    if (typeof canvas.focus === 'function') canvas.focus();
    if (
      document.pointerLockElement !== canvas &&
      typeof canvas.requestPointerLock === 'function'
    ) {
      try {
        canvas.requestPointerLock();
      } catch {
        // Ignore Pointer Lock rejection in headless browsers
      }
    }
  });

  canvas.addEventListener('mousedown', (e) => {
    if (!state.doomActive || !state.worker) return;
    ensureDoomAudio();
    if (document.pointerLockElement !== canvas) return;
    if (e.button === 0) {
      state.doomMouseButtons |= 1;
      state.worker.postMessage({
        type: 'doom_mouse',
        id: state.doomRunId,
        dx: 0,
        dy: 0,
        buttons: state.doomMouseButtons,
      });
    }
  });

  if (typeof document.addEventListener === 'function') {
    document.addEventListener('mousemove', (e) => {
      if (!state.doomActive || !state.worker || document.pointerLockElement !== canvas) return;
      state.worker.postMessage({
        type: 'doom_mouse',
        id: state.doomRunId,
        dx: e.movementX | 0,
        dy: e.movementY | 0,
        buttons: state.doomMouseButtons,
      });
    });
    document.addEventListener('visibilitychange', () => {
      if (document.hidden) releaseDoomInputs();
    });
    document.addEventListener('pointerlockchange', () => {
      if (document.pointerLockElement !== canvas) releaseDoomInputs();
    });
  }

  if (typeof window.addEventListener === 'function') {
    window.addEventListener('blur', releaseDoomInputs);

    window.addEventListener('mouseup', (e) => {
      if (!state.doomActive || !state.worker) return;
      if (e.button === 0 && (state.doomMouseButtons & 1) !== 0) {
        state.doomMouseButtons &= ~1;
        state.worker.postMessage({
          type: 'doom_mouse',
          id: state.doomRunId,
          dx: 0,
          dy: 0,
          buttons: state.doomMouseButtons,
        });
      }
    });

    window.addEventListener('keydown', (e) => {
      if (!state.doomActive || !state.worker) return;
      const active = document.activeElement;
      if (
        active === editor ||
        (active &&
          (active.tagName === 'SELECT' ||
            active.tagName === 'INPUT' ||
            (typeof active.closest === 'function' && active.closest('#cm-host'))))
      ) {
        return;
      }
      const code = DOOM_KEY_MAP[e.code];
      if (code !== undefined) {
        e.preventDefault();
        if (e.repeat) return;
        ensureDoomAudio();
        state.worker.postMessage({ type: 'doom_key', id: state.doomRunId, code, pressed: true });
      }
    });

    window.addEventListener('keyup', (e) => {
      if (!state.doomActive || !state.worker) return;
      const active = document.activeElement;
      if (
        active === editor ||
        (active &&
          (active.tagName === 'SELECT' ||
            active.tagName === 'INPUT' ||
            (typeof active.closest === 'function' && active.closest('#cm-host'))))
      ) {
        return;
      }
      const code = DOOM_KEY_MAP[e.code];
      if (code !== undefined) {
        e.preventDefault();
        state.worker.postMessage({ type: 'doom_key', id: state.doomRunId, code, pressed: false });
      }
    });
  }

  canvas.addEventListener('pointerdown', (e) => {
    if (!state.canOrbit) return;
    const mode = e.shiftKey ? 'pan' : 'orbit';
    state.drag = {
      mode,
      x: e.clientX,
      y: e.clientY,
      lastX: e.clientX,
      lastY: e.clientY,
      yaw: state.orbitYaw,
      pitch: state.orbitPitch,
    };
    state.lastMode = mode;
    canvas.setPointerCapture(e.pointerId);
    canvas.classList.add(mode === 'pan' ? 'panning' : 'dragging');
  });
  canvas.addEventListener('pointermove', (e) => {
    if (!state.drag) return;
    const mode = e.shiftKey ? 'pan' : 'orbit';
    if (mode !== state.drag.mode) {
      canvas.classList.remove(state.drag.mode === 'pan' ? 'panning' : 'dragging');
      canvas.classList.add(mode === 'pan' ? 'panning' : 'dragging');
      state.drag.mode = mode;
      state.drag.x = e.clientX;
      state.drag.y = e.clientY;
      state.drag.lastX = e.clientX;
      state.drag.lastY = e.clientY;
      state.drag.yaw = state.orbitYaw;
      state.drag.pitch = state.orbitPitch;
    }
    state.lastMode = mode;
    if (mode === 'pan') {
      const denom = canvas.clientHeight || canvas.height || 180;
      const dx = (e.clientX - state.drag.lastX) / denom;
      const dy = (e.clientY - state.drag.lastY) / denom;
      state.drag.lastX = e.clientX;
      state.drag.lastY = e.clientY;
      if (dx === 0 && dy === 0) return;
      state.pendingPanX += dx;
      state.pendingPanY += dy;
      state.hasPanned = true;
    } else {
      state.orbitYaw = state.drag.yaw - (e.clientX - state.drag.x) * 0.5;
      state.orbitPitch = Math.max(-80, Math.min(80, state.drag.pitch + (e.clientY - state.drag.y) * 0.4));
    }
    state.orbitPending = true;
    requestOrbit(true);
  });
  const endDrag = () => {
    if (!state.drag) return;
    state.drag = null;
    canvas.classList.remove('dragging');
    canvas.classList.remove('panning');
    if (state.orbitPending && state.wheelTimer === null) {
      requestOrbit(false);
    }
  };
  canvas.addEventListener('pointerup', endDrag);
  canvas.addEventListener('pointercancel', endDrag);
  canvas.addEventListener(
    'wheel',
    (e) => {
      if (!state.canOrbit) return;
      if (typeof e.preventDefault === 'function') e.preventDefault();
      const modeScale = e.deltaMode === 1 ? 16 : e.deltaMode === 2 ? 100 : 1;
      const dy = (e.deltaY || 0) * modeScale;
      if (dy === 0) return;
      state.zoomScale = Math.max(0.1, Math.min(10.0, state.zoomScale * Math.exp(dy * 0.0015)));
      state.lastMode = 'zoom';
      state.orbitPending = true;
      requestOrbit(true);
      clearWheelTimer();
      state.wheelTimer = setTimeout(() => {
        state.wheelTimer = null;
        if (!state.drag && state.orbitPending) {
          requestOrbit(false);
        }
      }, WHEEL_SETTLE_MS);
    },
    { passive: false },
  );
  canvas.addEventListener('dblclick', () => {
    if (
      !state.canOrbit ||
      (state.orbitYaw === 0 && state.orbitPitch === 0 && state.zoomScale === 1 && !state.hasPanned)
    ) {
      return;
    }
    resetOrbit();
    state.lastMode = 'orbit';
    state.pendingReset = true;
    requestOrbit(false);
  });

  runBtn.addEventListener('click', runCode);
  stopBtn.addEventListener('click', () => stopRun('Execution stopped by user.'));
  editor.addEventListener('keydown', (e) => {
    if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
      e.preventDefault();
      runCode();
    }
  });
}

async function init() {
  wireEvents();
  const initialPreset = loadPreset(preset.value, true);
  // Mount self-hosted CodeMirror 6 + WasmGC babble-lsp asynchronously in real browsers.
  if (typeof HTMLElement !== 'undefined' && editor instanceof HTMLElement) {
    import('./lsp-client.js')
      .then(({ mountPlaygroundEditor }) =>
        mountPlaygroundEditor({ editor, formatBtn, onRun: runCode }),
      )
      .then((cmEd) => {
        if (cmEd) {
          state.cmEditor = cmEd;
          if (editor.value) cmEd.setDoc(editor.value);
        }
      })
      .catch(() => {});
  }
  const candidates = [
    { mjs: './babblebabble.mjs', wasm: './babblebabble.wasm' },
    {
      mjs: './target/babblebabble-playground.mjs',
      wasm: './target/babblebabble-playground.wasm',
    },
  ];
  try {
    const bb = await loadWasm(candidates);
    await Promise.all([loadLinkedModules(), initialPreset]);
    state.mjsUrl = bb.mjsUrl;
    state.wasmBytes = bb.bytes;
    status.textContent =
      'Ready (' +
      Math.round(state.wasmBytes.byteLength / 1024) +
      ' KB Wasm 3.0' +
      (state.rtWasmBytes
        ? ' + ' + Math.round(state.rtWasmBytes.byteLength / 1024) + ' KB raytracer.wasm'
        : '') +
      (state.doomWasmBytes
        ? ' + ' + Math.round(state.doomWasmBytes.byteLength / 1024) + ' KB doom.wasm'
        : '') +
      ')';
    runBtn.disabled = false;
  } catch (err) {
    await initialPreset;
    status.textContent = 'Build the Wasm playground first (see footer / README.md)';
    output.textContent = String(err);
  }
}

init();
