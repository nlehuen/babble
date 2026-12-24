// Standalone strict-CSP browser host for Pure-Babble Doom on WebAssembly 3.0 (BIP080-I5).
// Handles WAD loading (IndexedDB -> same-origin ./freedoom1.wad -> local .wad drop/picker),
// 320x200 / 640x400 indexed palette presentation, Web Audio PCM SFX, Pointer Lock + keyboard,
// and localStorage quicksave/quickload slots.

const mapSelect = document.getElementById('mapSelect');
const skillSelect = document.getElementById('skillSelect');
const resSelect = document.getElementById('resSelect');
const startBtn = document.getElementById('startBtn');
const wadBtn = document.getElementById('wadBtn');
const wadFile = document.getElementById('wadFile');
const muteBtn = document.getElementById('muteBtn');
const saveBtn = document.getElementById('saveBtn');
const loadBtn = document.getElementById('loadBtn');
const fullscreenBtn = document.getElementById('fullscreenBtn');
const stage = document.getElementById('stage');
const canvas = document.getElementById('canvas');
const dropOverlay = document.getElementById('dropOverlay');
const statusEl = document.getElementById('status');
const ctx = canvas.getContext('2d');

const DB_NAME = 'babble-doom-wads-v1';
const DB_STORE = 'wads';
const DEFAULT_WAD_NAME = 'freedoom1.wad';

const KEY_MAP = {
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

const state = {
  wasmMod: null,
  wasmBytes: null,
  instance: null,
  wadBytes: null,
  wadName: DEFAULT_WAD_NAME,
  imageData: null,
  imageU32: null,
  palU32: new Uint32Array(256),
  rafId: 0,
  lastTime: 0,
  fpsFrames: 0,
  fpsAccum: 0,
  fpsText: '',
  audioCtx: null,
  sfxBuffers: new Map(),
  activeVoices: 0,
  launchSeq: 0,
  muted: false,
  mouseButtons: 0,
  running: false,
};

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

function setStatus(msg) {
  statusEl.textContent = msg;
}

function openWadDb() {
  return new Promise((resolve) => {
    const idb = window.indexedDB;
    if (!idb) {
      resolve(null);
      return;
    }
    try {
      const req = idb.open(DB_NAME, 1);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(DB_STORE)) {
          db.createObjectStore(DB_STORE);
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
}

async function idbGetWad(key) {
  const db = await openWadDb();
  if (!db) return null;
  return new Promise((resolve) => {
    let result = null;
    try {
      const tx = db.transaction(DB_STORE, 'readonly');
      const req = tx.objectStore(DB_STORE).get(key);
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

async function idbDeleteWad(key) {
  const db = await openWadDb();
  if (!db) return;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(DB_STORE, 'readwrite');
      tx.objectStore(DB_STORE).delete(key);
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

async function idbPutWad(key, bytes) {
  if (!isValidWadBytes(bytes)) return;
  const db = await openWadDb();
  if (!db) return;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(DB_STORE, 'readwrite');
      tx.objectStore(DB_STORE).put(bytes, key);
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

function ensureAudioContext() {
  if (state.muted) return null;
  const AudioCtx = window.AudioContext || window.webkitAudioContext;
  if (!state.audioCtx && AudioCtx) {
    state.audioCtx = new AudioCtx();
  }
  if (state.audioCtx && state.audioCtx.state === 'suspended') {
    state.audioCtx.resume().catch(() => {});
  }
  return state.audioCtx;
}

function u8ToWasmBytes(ex, u8) {
  const len = u8.length | 0;
  const arr = ex._babble_bytes_new(len);
  if (len >= 64 && ex._babble_mem && typeof ex._babble_io_alloc === 'function' && typeof ex._babble_bytes_copy_from_mem === 'function') {
    const ptr = ex._babble_io_alloc(len);
    try {
      new Uint8Array(ex._babble_mem.buffer, ptr, len).set(u8);
      ex._babble_bytes_copy_from_mem(arr, 0, ptr, len);
    } finally {
      ex._babble_io_free(ptr);
    }
    return arr;
  }
  const set16 = ex._babble_bytes_set_i32x4;
  const set1 = ex._babble_bytes_set_u8;
  let i = 0;
  const lim = len - 15;
  for (; i < lim; i += 16) {
    const w0 = u8[i] | (u8[i + 1] << 8) | (u8[i + 2] << 16) | (u8[i + 3] << 24);
    const w1 = u8[i + 4] | (u8[i + 5] << 8) | (u8[i + 6] << 16) | (u8[i + 7] << 24);
    const w2 = u8[i + 8] | (u8[i + 9] << 8) | (u8[i + 10] << 16) | (u8[i + 11] << 24);
    const w3 = u8[i + 12] | (u8[i + 13] << 8) | (u8[i + 14] << 16) | (u8[i + 15] << 24);
    set16(arr, i, w0, w1, w2, w3);
  }
  for (; i < len; i++) {
    set1(arr, i, u8[i]);
  }
  return arr;
}

function wasmBytesToU8(ex, arr) {
  if (!arr) return new Uint8Array(0);
  const len = ex._babble_bytes_len(arr) | 0;
  if (len >= 64 && ex._babble_mem && typeof ex._babble_io_alloc === 'function' && typeof ex._babble_bytes_copy_to_mem === 'function') {
    const ptr = ex._babble_io_alloc(len);
    try {
      ex._babble_bytes_copy_to_mem(arr, 0, ptr, len);
      return new Uint8Array(ex._babble_mem.buffer, ptr, len).slice();
    } finally {
      ex._babble_io_free(ptr);
    }
  }
  const out = new Uint8Array(len);
  const get4 = ex._babble_bytes_get_i32;
  const get1 = ex._babble_bytes_get_u8;
  let i = 0;
  const lim = len - 3;
  for (; i < lim; i += 4) {
    const w = get4(arr, i);
    out[i] = w & 0xff;
    out[i + 1] = (w >>> 8) & 0xff;
    out[i + 2] = (w >>> 16) & 0xff;
    out[i + 3] = (w >>> 24) & 0xff;
  }
  for (; i < len; i++) {
    out[i] = get1(arr, i) & 0xff;
  }
  return out;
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

function presentIndexedFrame(ex, pixArr, palArr, width, height) {
  if (canvas.width !== width || canvas.height !== height || !state.imageData) {
    canvas.width = width;
    canvas.height = height;
    state.imageData = ctx.createImageData(width, height);
    state.imageU32 = new Uint32Array(state.imageData.data.buffer);
  }
  const pal = wasmBytesToU8(ex, palArr);
  const palU32 = state.palU32;
  for (let i = 0; i < 256; i++) {
    const o = i * 3;
    palU32[i] = 0xff000000 | (pal[o + 2] << 16) | (pal[o + 1] << 8) | pal[o];
  }
  const dst = state.imageU32;
  const count = width * height;
  if (ex._babble_mem && typeof ex._babble_io_alloc === 'function' && typeof ex._babble_bytes_copy_to_mem === 'function') {
    const ptr = ex._babble_io_alloc(count);
    try {
      ex._babble_bytes_copy_to_mem(pixArr, 0, ptr, count);
      const px = new Uint8Array(ex._babble_mem.buffer, ptr, count);
      for (let i = 0; i < count; i++) {
        dst[i] = palU32[px[i]];
      }
    } finally {
      ex._babble_io_free(ptr);
    }
  } else {
    const get4 = ex._babble_bytes_get_i32;
    const get1 = ex._babble_bytes_get_u8;
    let i = 0;
    const lim = count - 3;
    for (; i < lim; i += 4) {
      const w = get4(pixArr, i);
      dst[i] = palU32[w & 0xff];
      dst[i + 1] = palU32[(w >>> 8) & 0xff];
      dst[i + 2] = palU32[(w >>> 16) & 0xff];
      dst[i + 3] = palU32[(w >>> 24) & 0xff];
    }
    for (; i < count; i++) {
      dst[i] = palU32[get1(pixArr, i) & 0xff];
    }
  }
  ctx.putImageData(state.imageData, 0, 0);
}

function uploadSfxPcm(ex, sfxId, sampleRate, pcmArr) {
  const pcm = wasmBytesToU8(ex, pcmArr);
  if (pcm.length === 0 || sampleRate < 3000 || sampleRate > 96000) return;
  const floatData = new Float32Array(pcm.length);
  for (let i = 0; i < pcm.length; i++) {
    floatData[i] = (pcm[i] - 128) / 128.0;
  }
  state.sfxBuffers.set(sfxId, { sampleRate, floatData, audioBuffer: null });
}

function playSfxEvent(sfxId, volume, pan) {
  if (state.muted || state.activeVoices >= 24) return;
  const ac = ensureAudioContext();
  if (!ac || ac.state !== 'running') return;
  const entry = state.sfxBuffers.get(sfxId);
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
    state.activeVoices += 1;
    src.onended = () => {
      state.activeVoices = Math.max(0, state.activeVoices - 1);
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
    // Never let Web Audio errors abort the Wasm simulation loop
  }
}

async function loadDoomWasmBundle() {
  const candidates = [
    { mjs: './doom.mjs', wasm: './doom.wasm' },
    { mjs: './target/doom.mjs', wasm: './target/doom.wasm' },
  ];
  let lastErr = 'not found';
  for (const cand of candidates) {
    try {
      const mjsResp = await fetch(cand.mjs, { method: 'HEAD' });
      if (!mjsResp.ok) {
        lastErr = 'HTTP ' + mjsResp.status + ' for ' + cand.mjs;
        continue;
      }
      const wasmResp = await fetch(cand.wasm);
      if (!wasmResp.ok) {
        lastErr = 'HTTP ' + wasmResp.status + ' for ' + cand.wasm;
        continue;
      }
      state.wasmMod = await import(new URL(cand.mjs, window.location.href).href);
      state.wasmBytes = new Uint8Array(await wasmResp.arrayBuffer());
      return;
    } catch (err) {
      lastErr = err && err.message ? err.message : String(err);
    }
  }
  throw new Error(
    'Missing doom.wasm (' + lastErr + '). Build with `mvn -B -f examples/doom/pom.xml package`.',
  );
}

async function fetchDefaultWad() {
  const cached = await idbGetWad(DEFAULT_WAD_NAME);
  if (isValidWadBytes(cached)) {
    state.wadBytes = cached;
    state.wadName = DEFAULT_WAD_NAME + ' (cached)';
    return true;
  } else if (cached) {
    await idbDeleteWad(DEFAULT_WAD_NAME);
  }
  const candidates = ['./freedoom1.wad', './target/freedoom1.wad'];
  for (const url of candidates) {
    try {
      const head = await fetch(url, { method: 'HEAD' });
      if (!head.ok) continue;
      const resp = await fetch(url);
      if (!resp.ok) continue;
      const bytes = new Uint8Array(await resp.arrayBuffer());
      if (isValidWadBytes(bytes)) {
        state.wadBytes = bytes;
        state.wadName = DEFAULT_WAD_NAME;
        await idbPutWad(DEFAULT_WAD_NAME, bytes);
        return true;
      }
    } catch {
      // Try next candidate
    }
  }
  return false;
}

function stopLoop() {
  if (state.rafId) {
    cancelAnimationFrame(state.rafId);
    state.rafId = 0;
  }
  state.running = false;
}

function releaseInputs() {
  state.mouseButtons = 0;
  if (state.instance && state.running) {
    const ex = state.instance.exports;
    if (typeof ex.clearInput === 'function') {
      ex.clearInput();
    }
  }
}

function frameLoop(now) {
  if (!state.running || !state.instance) return;
  const rawDt = Math.min(100, Math.max(0, now - state.lastTime));
  const dt = Math.floor(rawDt);
  state.lastTime = now - (rawDt - dt);
  try {
    const rendered = state.instance.exports.tick(dt);
    if (rendered > 0) {
      state.fpsFrames += 1;
    }
    state.fpsAccum += dt;
    if (state.fpsAccum >= 1000) {
      const fps = Math.round((state.fpsFrames * 1000) / state.fpsAccum);
      const ex = state.instance.exports;
      const ep = typeof ex.getCurrentEpisode === 'function' ? ex.getCurrentEpisode() : 1;
      const w = ex.getWidth();
      const h = ex.getHeight();
      if (String(w) !== resSelect.value && (w === 320 || w === 640)) {
        resSelect.value = String(w);
      }
      state.fpsText =
        'Running ' +
        state.wadName +
        ' — E' +
        ep +
        'M' +
        ex.getCurrentMap() +
        ' | ' +
        w +
        'x' +
        h +
        ' | HP ' +
        ex.getPlayerHealth() +
        ' | ' +
        fps +
        ' FPS';
      setStatus(state.fpsText);
      state.fpsFrames = 0;
      state.fpsAccum = 0;
    }
  } catch (err) {
    stopLoop();
    setStatus('Runtime error: ' + (err && err.message ? err.message : String(err)));
    return;
  }
  state.rafId = requestAnimationFrame(frameLoop);
}

async function launchGame() {
  if (!state.wasmMod || !state.wasmBytes) return;
  if (!state.wadBytes) {
    setStatus('No WAD loaded yet. Run ./examples/doom/fetch_wad.sh or click Load .WAD...');
    return;
  }
  const seq = ++state.launchSeq;
  stopLoop();
  state.sfxBuffers.clear();
  const width = parseInt(resSelect.value, 10) || 320;
  const height = width >= 640 ? 400 : 200;
  const mapNum = parseInt(mapSelect.value, 10) || 1;
  const skill = parseInt(skillSelect.value, 10) || 3;

  setStatus('Initializing ' + state.wadName + ' in doom.wasm...');
  let inst = null;
  inst = await state.wasmMod.instantiateBabble(state.wasmBytes, {
    imports: {
      doom_host: {
        getWadBytes() {
          return u8ToWasmBytes(inst.exports, state.wadBytes);
        },
        presentFrame(pixArr, palArr, w, h) {
          presentIndexedFrame(inst.exports, pixArr, palArr, w, h);
        },
        uploadSfx(sfxId, sampleRate, pcmArr) {
          uploadSfxPcm(inst.exports, sfxId, sampleRate, pcmArr);
        },
        playSfx(sfxId, volume, pan) {
          playSfxEvent(sfxId, volume, pan);
        },
        saveSlot(slot, _label, payloadArr) {
          try {
            const bytes = wasmBytesToU8(inst.exports, payloadArr);
            localStorage.setItem('babble-doom-slot-' + slot, bytesToBase64(bytes));
            return 1;
          } catch {
            return 0;
          }
        },
        loadSlot(slot) {
          try {
            const raw = localStorage.getItem('babble-doom-slot-' + slot);
            if (!raw) return null;
            return u8ToWasmBytes(inst.exports, base64ToBytes(raw));
          } catch {
            return null;
          }
        },
      },
    },
  });
  if (seq !== state.launchSeq) return;
  if (typeof inst.exports._babble_run === 'function') {
    const st = inst.exports._babble_run();
    if (st !== 0) {
      const msg =
        typeof inst.exports._babble_error_js === 'function'
          ? inst.exports._babble_error_js()
          : 'doom.wasm startup failed';
      throw new Error(msg);
    }
  } else if (typeof inst.exports._start === 'function') {
    inst.exports._start();
  }
  stopLoop();
  state.instance = inst;
  inst.exports.configure(1, mapNum, skill, width, height, 1, 1.0);
  const lumps = inst.exports.initFromHostWad();
  if (lumps <= 0) {
    throw new Error('doom.wasm rejected WAD file');
  }
  saveBtn.disabled = false;
  loadBtn.disabled = false;
  state.running = true;
  state.mouseButtons = 0;
  state.lastTime = performance.now();
  state.fpsFrames = 0;
  state.fpsAccum = 0;
  const ep =
    typeof inst.exports.getCurrentEpisode === 'function' ? inst.exports.getCurrentEpisode() : 1;
  setStatus(
    'Running ' +
      state.wadName +
      ' (' +
      lumps +
      ' lumps) — E' +
      ep +
      'M' +
      mapNum +
      ' at ' +
      width +
      'x' +
      height +
      '. Click canvas for mouse look.',
  );
  canvas.focus();
  state.rafId = requestAnimationFrame(frameLoop);
}

async function loadUserWadFile(file) {
  if (!file) return;
  const bytes = new Uint8Array(await file.arrayBuffer());
  state.wadBytes = bytes;
  state.wadName = file.name;
  setStatus('Loaded ' + file.name + ' (' + Math.round(bytes.byteLength / 1024) + ' KB)');
  await launchGame();
}

function wireEvents() {
  startBtn.addEventListener('click', () => {
    ensureAudioContext();
    launchGame().catch((err) => {
      setStatus('Error: ' + (err && err.message ? err.message : String(err)));
    });
  });

  resSelect.addEventListener('change', () => {
    if (state.instance && state.running) {
      const w = parseInt(resSelect.value, 10) || 320;
      state.instance.exports.setResolution(w, w >= 640 ? 400 : 200);
    }
  });

  wadBtn.addEventListener('click', () => wadFile.click());
  wadFile.addEventListener('change', () => {
    const file = wadFile.files && wadFile.files[0];
    wadFile.value = '';
    if (file) {
      loadUserWadFile(file).catch((err) => {
        setStatus('WAD error: ' + (err && err.message ? err.message : String(err)));
      });
    }
  });

  muteBtn.addEventListener('click', () => {
    state.muted = !state.muted;
    muteBtn.textContent = state.muted ? 'Sound: Off' : 'Sound: On';
    if (!state.muted) ensureAudioContext();
  });

  saveBtn.addEventListener('click', () => {
    if (state.instance) state.instance.exports.triggerQuicksave(0);
    canvas.focus();
  });

  loadBtn.addEventListener('click', () => {
    if (state.instance) state.instance.exports.triggerQuickload(0);
    canvas.focus();
  });

  fullscreenBtn.addEventListener('click', () => {
    if (typeof canvas.requestFullscreen === 'function') {
      canvas.requestFullscreen().catch(() => {});
    }
  });

  // Drag-and-drop custom .WAD file
  stage.addEventListener('dragover', (e) => {
    e.preventDefault();
    dropOverlay.hidden = false;
  });
  stage.addEventListener('dragleave', (e) => {
    if (e.relatedTarget && stage.contains(e.relatedTarget)) return;
    dropOverlay.hidden = true;
  });
  stage.addEventListener('drop', (e) => {
    e.preventDefault();
    dropOverlay.hidden = true;
    const file = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
    if (file) {
      loadUserWadFile(file).catch((err) => {
        setStatus('WAD error: ' + (err && err.message ? err.message : String(err)));
      });
    }
  });

  // Release stuck keys/buttons on window blur, tab hide, or Pointer Lock exit
  window.addEventListener('blur', releaseInputs);
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) releaseInputs();
  });
  document.addEventListener('pointerlockchange', () => {
    if (document.pointerLockElement !== canvas) releaseInputs();
  });

  // Pointer Lock mouse look & fire
  canvas.addEventListener('click', () => {
    ensureAudioContext();
    canvas.focus();
    if (
      state.running &&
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

  document.addEventListener('mousemove', (e) => {
    if (!state.instance || !state.running || document.pointerLockElement !== canvas) return;
    state.instance.exports.mouseDelta(e.movementX | 0, e.movementY | 0, state.mouseButtons);
  });

  canvas.addEventListener('mousedown', (e) => {
    if (!state.instance || !state.running) return;
    ensureAudioContext();
    if (document.pointerLockElement !== canvas) return;
    if (e.button === 0) {
      state.mouseButtons |= 1;
      state.instance.exports.mouseDelta(0, 0, state.mouseButtons);
    }
  });

  window.addEventListener('mouseup', (e) => {
    if (!state.instance || !state.running) return;
    if (e.button === 0 && (state.mouseButtons & 1) !== 0) {
      state.mouseButtons &= ~1;
      state.instance.exports.mouseDelta(0, 0, state.mouseButtons);
    }
  });

  window.addEventListener('keydown', (e) => {
    if (!state.instance || !state.running) return;
    const tag = document.activeElement ? document.activeElement.tagName : '';
    if (tag === 'SELECT' || tag === 'INPUT') return;
    const code = KEY_MAP[e.code];
    if (code !== undefined) {
      e.preventDefault();
      if (e.repeat) return;
      ensureAudioContext();
      state.instance.exports.keyEvent(code, 1);
    }
  });

  window.addEventListener('keyup', (e) => {
    if (!state.instance || !state.running) return;
    const tag = document.activeElement ? document.activeElement.tagName : '';
    if (tag === 'SELECT' || tag === 'INPUT') return;
    const code = KEY_MAP[e.code];
    if (code !== undefined) {
      e.preventDefault();
      state.instance.exports.keyEvent(code, 0);
    }
  });
}

async function init() {
  wireEvents();
  try {
    await loadDoomWasmBundle();
    const kb = Math.round(state.wasmBytes.byteLength / 1024);
    setStatus('Loaded doom.wasm (' + kb + ' KB). Checking for freedoom1.wad...');
    const foundWad = await fetchDefaultWad();
    startBtn.disabled = false;
    if (foundWad) {
      await launchGame();
    } else {
      setStatus(
        'Ready (' +
          kb +
          ' KB doom.wasm). Run ./examples/doom/fetch_wad.sh or click Load .WAD... / drop a Doom 1 .wad file.',
      );
    }
  } catch (err) {
    setStatus('Error: ' + (err && err.message ? err.message : String(err)));
  }
}

init();
