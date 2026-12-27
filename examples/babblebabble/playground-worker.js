// Dedicated Web Worker for running babblebabble WebAssembly 3.0 programs off the UI thread.
//
// Each run instantiates raytracer.wasm (when the page found it) and links its exports to
// babblebabble.wasm's `raytracer` imports, and exposes `wasm.doom.*` to configure and launch
// the separately compiled `doom.wasm` at 35 Hz when a guest script calls `doom.launch(...)`.
const state = {
  cachedMjsUrl: null,
  cachedLoader: null,
  cachedRtMjsUrl: null,
  cachedRtLoader: null,
  cachedDoomMjsUrl: null,
  cachedDoomLoader: null,
  lastRaytracer: null,
  doomInstance: null,
  doomTimer: null,
  doomLastTime: 0,
  doomRunId: 0,
  doomConfig: null,
  doomWadName: 'freedoom1.wad',
  doomSaves: new Map(),
  doomPalU32: new Uint32Array(256),
  imageRunId: 0,
};

// Stands in for raytracer.wasm's exports when it is not built: any call reports it.
const missingRaytracer = new Proxy(
  {},
  {
    get: (_, name) => () => {
      throw new Error('raytracer.wasm is not loaded (wasm.raytracer.' + String(name) + ')');
    },
  },
);

function stopDoom() {
  if (state.doomTimer !== null) {
    clearInterval(state.doomTimer);
    state.doomTimer = null;
  }
  state.doomInstance = null;
  state.doomRunId = 0;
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

// Collects raytracer.wasm's pixels and posts finished rows of run `state.imageRunId` to the page
// every ~50 ms.
function imageImports() {
  let width = 0;
  let height = 0;
  let pixels = null;
  let flushedRows = 0;
  let lastFlush = 0;
  const flush = (endRow) => {
    if (endRow <= flushedRows) return;
    const rows = pixels.slice(flushedRows * width * 4, endRow * width * 4);
    self.postMessage({ id: state.imageRunId, type: 'rows', y0: flushedRows, rows }, [rows.buffer]);
    flushedRows = endRow;
    lastFlush = performance.now();
  };
  return {
    begin(w, h) {
      width = w;
      height = h;
      pixels = new Uint8ClampedArray(w * h * 4);
      flushedRows = 0;
      lastFlush = performance.now();
      self.postMessage({ id: state.imageRunId, type: 'begin', width: w, height: h });
    },
    setPixel(x, y, r, g, b) {
      const i = (y * width + x) * 4;
      pixels[i] = r;
      pixels[i + 1] = g;
      pixels[i + 2] = b;
      pixels[i + 3] = 255;
    },
    endRow(y) {
      if (y === height - 1 || performance.now() - lastFlush > 50) {
        flush(y + 1);
      }
    },
  };
}

async function linkRaytracer(rtMjsUrl, rtWasmBytes) {
  if (!rtMjsUrl || !rtWasmBytes) return missingRaytracer;
  if (state.cachedRtMjsUrl !== rtMjsUrl || !state.cachedRtLoader) {
    state.cachedRtLoader = await import(rtMjsUrl);
    state.cachedRtMjsUrl = rtMjsUrl;
  }
  const instance = await state.cachedRtLoader.instantiateBabble(rtWasmBytes, {
    imports: { image: imageImports() },
  });
  instance.exports._start();
  return instance.exports;
}

async function startDoomSession({ id, doomMjsUrl, doomWasmBytes, wadBytes, wadName, saves }) {
  stopDoom();
  state.doomRunId = id;
  state.doomWadName = wadName || state.doomWadName;
  state.doomSaves = new Map();
  if (saves && typeof saves === 'object') {
    for (const [k, v] of Object.entries(saves)) {
      if (v) state.doomSaves.set(Number(k), new Uint8Array(v));
    }
  }
  try {
    if (!doomMjsUrl || !doomWasmBytes) {
      throw new Error('doom.wasm is not loaded');
    }
    if (state.cachedDoomMjsUrl !== doomMjsUrl || !state.cachedDoomLoader) {
      state.cachedDoomLoader = await import(doomMjsUrl);
      state.cachedDoomMjsUrl = doomMjsUrl;
    }
    if (state.doomRunId !== id) return;
    const wadU8 = wadBytes instanceof Uint8Array ? wadBytes : new Uint8Array(wadBytes);
    let inst = null;
    inst = await state.cachedDoomLoader.instantiateBabble(doomWasmBytes, {
      imports: {
        doom_host: {
          getWadBytes() {
            return u8ToWasmBytes(inst.exports, wadU8);
          },
          presentFrame(pixArr, palArr, w, h) {
            if (state.doomRunId !== id) return;
            const ex = inst.exports;
            const pal = wasmBytesToU8(ex, palArr);
            const palU32 = state.doomPalU32;
            for (let i = 0; i < 256; i++) {
              const o = i * 3;
              palU32[i] = 0xff000000 | (pal[o + 2] << 16) | (pal[o + 1] << 8) | pal[o];
            }
            const rgba = new Uint8ClampedArray(w * h * 4);
            const dst = new Uint32Array(rgba.buffer);
            const count = w * h;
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
                const word = get4(pixArr, i);
                dst[i] = palU32[word & 0xff];
                dst[i + 1] = palU32[(word >>> 8) & 0xff];
                dst[i + 2] = palU32[(word >>> 16) & 0xff];
                dst[i + 3] = palU32[(word >>> 24) & 0xff];
              }
              for (; i < count; i++) {
                dst[i] = palU32[get1(pixArr, i) & 0xff];
              }
            }
            self.postMessage({ id, type: 'doom_frame', width: w, height: h, rgba }, [rgba.buffer]);
          },
          uploadSfx(sfxId, sampleRate, pcmArr) {
            if (state.doomRunId !== id) return;
            const pcm = wasmBytesToU8(inst.exports, pcmArr);
            self.postMessage({ id, type: 'doom_sfx_upload', sfxId, sampleRate, pcm }, [pcm.buffer]);
          },
          playSfx(sfxId, volume, pan) {
            if (state.doomRunId !== id) return;
            self.postMessage({ id, type: 'doom_sfx_play', sfxId, volume, pan });
          },
          saveSlot(slot, _label, payloadArr) {
            if (state.doomRunId !== id) return 0;
            const bytes = wasmBytesToU8(inst.exports, payloadArr);
            state.doomSaves.set(slot, bytes);
            const copy = new Uint8Array(bytes);
            self.postMessage({ id, type: 'doom_save', slot, bytes: copy }, [copy.buffer]);
            return 1;
          },
          loadSlot(slot) {
            const saved = state.doomSaves.get(slot);
            if (!saved) return null;
            return u8ToWasmBytes(inst.exports, saved);
          },
        },
      },
    });
    if (state.doomRunId !== id) return;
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
    const cfg = state.doomConfig || {
      episode: 1,
      map: 1,
      skill: 3,
      width: 320,
      height: 200,
      flags: 1,
      mouseSens: 1.0,
    };
    inst.exports.configure(
      cfg.episode,
      cfg.map,
      cfg.skill,
      cfg.width,
      cfg.height,
      cfg.flags,
      cfg.mouseSens,
    );
    const lumps = inst.exports.initFromHostWad();
    if (lumps <= 0) {
      throw new Error('doom.wasm rejected WAD file: ' + state.doomWadName);
    }
    if (state.doomRunId !== id) return;
    state.doomInstance = inst;
    state.doomLastTime = performance.now();
    const ep =
      typeof inst.exports.getCurrentEpisode === 'function' ? inst.exports.getCurrentEpisode() : 1;
    let lastEp = ep;
    let lastMap = inst.exports.getCurrentMap();
    self.postMessage({
      id,
      type: 'doom_started',
      width: inst.exports.getWidth(),
      height: inst.exports.getHeight(),
      episode: ep,
      map: lastMap,
      lumps,
      wadName: state.doomWadName,
    });
    state.doomTimer = setInterval(() => {
      if (!state.doomInstance || state.doomRunId !== id) return;
      const now = performance.now();
      const rawDt = Math.min(100, Math.max(0, now - state.doomLastTime));
      const dt = Math.floor(rawDt);
      state.doomLastTime = now - (rawDt - dt);
      try {
        state.doomInstance.exports.tick(dt);
        const curEp =
          typeof state.doomInstance.exports.getCurrentEpisode === 'function'
            ? state.doomInstance.exports.getCurrentEpisode()
            : 1;
        const curMap = state.doomInstance.exports.getCurrentMap();
        if (curEp !== lastEp || curMap !== lastMap) {
          lastEp = curEp;
          lastMap = curMap;
          self.postMessage({
            id,
            type: 'doom_started',
            width: state.doomInstance.exports.getWidth(),
            height: state.doomInstance.exports.getHeight(),
            episode: curEp,
            map: curMap,
            lumps,
            wadName: state.doomWadName,
          });
        }
      } catch (err) {
        if (state.doomRunId !== id) return;
        stopDoom();
        self.postMessage({
          id,
          type: 'doom_error',
          error: err && err.message ? err.message : String(err),
        });
      }
    }, 16);
  } catch (err) {
    if (state.doomRunId !== id) return;
    stopDoom();
    self.postMessage({
      id,
      type: 'doom_error',
      error: err && err.message ? err.message : String(err),
    });
  }
}

// Re-renders the last run's world from another camera view (`samples` < 1: the run's own count).
function orbit({ id, yaw, pitch, zoom, panX, panY, reset, samples }) {
  state.imageRunId = id;
  const t0 = performance.now();
  let errorText = '';
  let resultText = '';
  try {
    if (!state.lastRaytracer || state.lastRaytracer.rerender === undefined) {
      throw new Error('Nothing to orbit: run a raytracer scene first');
    }
    if (reset && typeof state.lastRaytracer.resetView === 'function') {
      state.lastRaytracer.resetView();
    }
    state.lastRaytracer.orbit(yaw, pitch);
    if (zoom !== undefined && typeof state.lastRaytracer.zoom === 'function') {
      state.lastRaytracer.zoom(zoom);
    }
    if ((panX || panY) && typeof state.lastRaytracer.pan === 'function') {
      state.lastRaytracer.pan(panX || 0, panY || 0);
    }
    const height = state.lastRaytracer.rerender(samples);
    if (height < 0) throw new Error('Nothing to orbit: run a raytracer scene first');
    resultText = String(height);
  } catch (err) {
    errorText = err && err.message ? err.message : String(err);
  }
  self.postMessage({
    id,
    type: 'done',
    stdout: '',
    result: resultText,
    error: errorText,
    ms: (performance.now() - t0).toFixed(1),
  });
}

function normalizeRelPath(p) {
  const parts = String(p || '').split('/');
  const stack = [];
  for (const seg of parts) {
    if (!seg || seg === '.') continue;
    if (seg === '..') {
      if (stack.length > 0) stack.pop();
    } else {
      stack.push(seg);
    }
  }
  return stack.join('/');
}

const STDOUT_FLUSH_MS = 32;
const ROLLING_STDOUT_MAX_CHARS = 262144;

function trimRollingTail(text, maxChars) {
  if (text.length <= maxChars) return text;
  const cut = text.length - maxChars;
  const nl = text.indexOf('\n', cut);
  if (nl >= 0 && nl < cut + 4096) {
    return text.slice(nl + 1);
  }
  return text.slice(cut);
}

function resolveHostModule(modules, sourcePath, spec) {
  if (!modules) return null;
  const raw = String(spec || '');
  if (raw.startsWith('std/')) {
    if (Object.hasOwn(modules, raw)) return modules[raw];
    const withExt = raw.endsWith('.ba') ? raw : raw + '.ba';
    if (Object.hasOwn(modules, withExt)) return modules[withExt];
    return null;
  }
  const cleanSrc = sourcePath ? String(sourcePath).replace(/^\/?(?:workspace\/)?/, '') : '';
  const slash = cleanSrc ? cleanSrc.lastIndexOf('/') : -1;
  if (slash >= 0) {
    const rel = normalizeRelPath(cleanSrc.slice(0, slash + 1) + raw);
    if (Object.hasOwn(modules, rel)) return modules[rel];
  }
  const norm = normalizeRelPath(raw.replace(/^\/?(?:workspace\/)?/, ''));
  if (Object.hasOwn(modules, norm)) return modules[norm];
  return Object.hasOwn(modules, raw) ? modules[raw] : null;
}

function init() {
  self.addEventListener('message', async (event) => {
    const msg = event.data;
    if (msg.type === 'orbit') {
      orbit(msg);
      return;
    }
    if (msg.type === 'doom_start') {
      await startDoomSession(msg);
      return;
    }
    if (msg.type === 'doom_key') {
      if (state.doomInstance && state.doomRunId === msg.id) {
        state.doomInstance.exports.keyEvent(msg.code | 0, msg.pressed ? 1 : 0);
      }
      return;
    }
    if (msg.type === 'doom_mouse') {
      if (state.doomInstance && state.doomRunId === msg.id) {
        state.doomInstance.exports.mouseDelta(msg.dx | 0, msg.dy | 0, msg.buttons | 0);
      }
      return;
    }
    if (msg.type === 'doom_clear_input') {
      if (
        state.doomInstance &&
        state.doomRunId === msg.id &&
        typeof state.doomInstance.exports.clearInput === 'function'
      ) {
        state.doomInstance.exports.clearInput();
      }
      return;
    }
    if (msg.type === 'doom_stop') {
      stopDoom();
      return;
    }

    stopDoom();
    const {
      id,
      mjsUrl,
      wasmBytes,
      rtMjsUrl,
      rtWasmBytes,
      doomMjsUrl,
      doomWasmBytes,
      modules,
      source,
      sourcePath,
      yaw,
      pitch,
      zoom,
    } = msg;
    state.imageRunId = id;
    state.lastRaytracer = null;
    let pendingOut = '';
    let lastOutFlush = performance.now();
    let streamedAnyOut = false;
    let warningText = '';
    let resultText = '';
    let errorText = '';
    let diagnosticsJson = '[]';
    const evalSourcePath = sourcePath
      ? sourcePath.startsWith('/') || sourcePath.startsWith('std/')
        ? sourcePath
        : '/workspace/' + sourcePath
      : '<playground>';
    const flushPendingOut = () => {
      if (!pendingOut) return;
      const chunk = pendingOut;
      pendingOut = '';
      lastOutFlush = performance.now();
      streamedAnyOut = true;
      self.postMessage({ id, type: 'stdout', chunk });
    };
    const doomReq = {
      wadName: 'freedoom1.wad',
      config: { episode: 1, map: 1, skill: 3, width: 320, height: 200, flags: 1, mouseSens: 1.0 },
      launched: false,
    };
    const t0 = performance.now();

    try {
      if (state.cachedMjsUrl !== mjsUrl || !state.cachedLoader) {
        state.cachedLoader = await import(mjsUrl);
        state.cachedMjsUrl = mjsUrl;
      }
      const raytracer = await linkRaytracer(rtMjsUrl, rtWasmBytes);
      if (raytracer !== missingRaytracer) {
        raytracer.orbit(yaw, pitch);
        if (zoom !== undefined && typeof raytracer.zoom === 'function') {
          raytracer.zoom(zoom);
        }
        state.lastRaytracer = raytracer;
      }
      const doomHost = {
        setWad(name) {
          doomReq.wadName = String(name || 'freedoom1.wad');
          return 1;
        },
        configure(episode, mapNum, skill, width, height, flags, mouseSens) {
          doomReq.config = {
            episode: episode | 0,
            map: mapNum | 0,
            skill: skill | 0,
            width: width | 0,
            height: height | 0,
            flags: flags | 0,
            mouseSens: Number(mouseSens) || 1.0,
          };
          return 1;
        },
        launch() {
          if (!doomMjsUrl || !doomWasmBytes) return 0;
          doomReq.launched = true;
          return 1;
        },
      };
      await state.cachedLoader.runWasmBytes(wasmBytes, {
        host: {
          playground: {
            getSource: () => source,
            getSourcePath: () => evalSourcePath,
            loadModule: (spec) => resolveHostModule(modules, sourcePath, spec),
            writeOut: (s) => {
              pendingOut = trimRollingTail(pendingOut + String(s), ROLLING_STDOUT_MAX_CHARS);
              if (performance.now() - lastOutFlush >= STDOUT_FLUSH_MS) {
                flushPendingOut();
              }
            },
            writeWarning: (s) => {
              warningText = warningText ? warningText + '\n\n' + String(s) : String(s);
            },
            writeResult: (s) => {
              resultText = s;
            },
            writeError: (s) => {
              errorText = s;
            },
            writeDiagnosticsJson: (json) => {
              diagnosticsJson = String(json || '[]');
            },
          },
          raytracer,
          doom: doomHost,
        },
      });
    } catch (err) {
      errorText = err && err.message ? err.message : String(err);
    }

    const doomPending = doomReq.launched && !errorText;
    if (doomPending) {
      state.doomConfig = doomReq.config;
      state.doomWadName = doomReq.wadName;
      state.doomRunId = id;
    }

    const finalStdout = streamedAnyOut ? (flushPendingOut(), '') : pendingOut;
    const ms = (performance.now() - t0).toFixed(1);
    self.postMessage({
      id,
      type: 'done',
      stdout: finalStdout,
      warning: warningText,
      result: resultText,
      error: errorText,
      diagnosticsJson,
      ms,
      doomPending,
      doomWadName: doomPending ? doomReq.wadName : null,
      doomWidth: doomPending ? doomReq.config.width : 0,
      doomHeight: doomPending ? doomReq.config.height : 0,
    });
  });
}

init();
