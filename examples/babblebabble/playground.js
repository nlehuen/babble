const PRESETS = {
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
};

const editor = document.getElementById('editor');
const output = document.getElementById('output');
const status = document.getElementById('status');
const runBtn = document.getElementById('runBtn');
const stopBtn = document.getElementById('stopBtn');
const preset = document.getElementById('preset');
const canvas = document.getElementById('canvas');
const ctx = canvas.getContext('2d');

const WHEEL_SETTLE_MS = 150;

const state = {
  mjsUrl: null,
  wasmBytes: null,
  rtMjsUrl: null,
  rtWasmBytes: null,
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
};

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

async function loadPreset(name, onlyIfEmpty = false) {
  resetOrbit();
  if (PRESETS[name] !== undefined) {
    if (!onlyIfEmpty || editor.value === '') editor.value = PRESETS[name];
    return;
  }
  const scene = SCENE_PRESETS[name];
  if (!scene) return;
  try {
    const text = await fetchSceneSource(scene);
    if (preset.value === name && (!onlyIfEmpty || editor.value === '')) {
      editor.value = text;
    }
  } catch (err) {
    if (preset.value === name) {
      if (onlyIfEmpty && editor.value === '') {
        preset.value = 'hello';
        editor.value = PRESETS.hello;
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
    const { id, type } = event.data;
    if (id !== state.activeRunId) return;
    if (type === 'begin') {
      const { width, height } = event.data;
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
      const { y0, rows } = event.data;
      if (!state.imageData) return;
      state.imageData.data.set(rows, y0 * state.imageData.width * 4);
      const rowCount = rows.length / (state.imageData.width * 4);
      ctx.putImageData(state.imageData, 0, 0, 0, y0, state.imageData.width, rowCount);
      return;
    }
    const { stdout, result, error, ms } = event.data;
    state.activeRunId = 0;
    stopBtn.disabled = true;
    runBtn.disabled = false;
    if (state.orbitBusy) {
      orbitDone(error, ms);
      return;
    }
    state.canOrbit = !error && !canvas.hidden;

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
  if (!state.activeRunId) return;
  state.activeRunId = 0;
  state.orbitBusy = false;
  state.orbitPending = false;
  state.canOrbit = false;
  state.drag = null;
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

// Loads one compiled module: the first candidate whose .wasm and .mjs both exist.
async function loadWasm(candidates) {
  let lastErr = null;
  for (const candidate of candidates) {
    try {
      const resp = await fetch(candidate.wasm);
      if (!resp.ok) {
        lastErr = new Error('HTTP ' + resp.status + ' fetching ' + candidate.wasm);
        continue;
      }
      const mjsResp = await fetch(candidate.mjs, { method: 'HEAD' });
      if (!mjsResp.ok) {
        lastErr = new Error('HTTP ' + mjsResp.status + ' fetching ' + candidate.mjs);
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

// raytracer.wasm and the guest modules are optional: without them only the raytracer demos fail.
async function loadRaytracer() {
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
  for (const [spec, url] of Object.entries(GUEST_MODULES)) {
    try {
      const resp = await fetch(url);
      if (resp.ok) state.guestModules[spec] = await resp.text();
    } catch (err) {
      console.warn('Guest module ' + spec + ' not loaded:', err);
    }
  }
}

function runCode() {
  if (!state.mjsUrl || !state.wasmBytes) return;
  if (state.activeRunId) {
    stopRun(null);
  }
  output.textContent = '';
  canvas.hidden = true;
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

function wireEvents() {
  preset.addEventListener('change', () => {
    loadPreset(preset.value);
  });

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
  const candidates = [
    { mjs: './babblebabble.mjs', wasm: './babblebabble.wasm' },
    {
      mjs: './target/babblebabble-playground.mjs',
      wasm: './target/babblebabble-playground.wasm',
    },
  ];
  try {
    const bb = await loadWasm(candidates);
    await Promise.all([loadRaytracer(), initialPreset]);
    state.mjsUrl = bb.mjsUrl;
    state.wasmBytes = bb.bytes;
    status.textContent =
      'Ready (' +
      Math.round(state.wasmBytes.byteLength / 1024) +
      ' KB Wasm 3.0' +
      (state.rtWasmBytes
        ? ' + ' + Math.round(state.rtWasmBytes.byteLength / 1024) + ' KB raytracer.wasm'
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
