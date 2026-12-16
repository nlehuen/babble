// Dedicated Web Worker for running babblebabble WebAssembly 3.0 programs off the UI thread.
//
// Each run instantiates raytracer.wasm (when the page found it) and links its exports to
// babblebabble.wasm's `raytracer` imports, so the guest's `wasm.raytracer.*` calls go straight
// from one Wasm module to the other. Rendered rows stream back to the page while the run goes on.
// The last run's raytracer.wasm instance stays alive, so dragging the image can orbit its camera
// and render the same world again without interpreting the scene once more.
const state = {
  cachedMjsUrl: null,
  cachedLoader: null,
  cachedRtMjsUrl: null,
  cachedRtLoader: null,
  lastRaytracer: null,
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

function init() {
  self.addEventListener('message', async (event) => {
    if (event.data.type === 'orbit') {
      orbit(event.data);
      return;
    }
    const { id, mjsUrl, wasmBytes, rtMjsUrl, rtWasmBytes, modules, source, yaw, pitch, zoom } =
      event.data;
    state.imageRunId = id;
    state.lastRaytracer = null;
    const stdoutChunks = [];
    let resultText = '';
    let errorText = '';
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
      await state.cachedLoader.runWasmBytes(wasmBytes, {
        host: {
          playground: {
            getSource: () => source,
            loadModule: (spec) => (Object.hasOwn(modules, spec) ? modules[spec] : null),
            writeOut: (s) => stdoutChunks.push(s),
            writeResult: (s) => {
              resultText = s;
            },
            writeError: (s) => {
              errorText = s;
            },
          },
          raytracer,
        },
      });
    } catch (err) {
      errorText = err && err.message ? err.message : String(err);
    }

    const ms = (performance.now() - t0).toFixed(1);
    self.postMessage({
      id,
      type: 'done',
      stdout: stdoutChunks.join(''),
      result: resultText,
      error: errorText,
      ms,
    });
  });
}

init();
