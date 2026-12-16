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

const state = {
  mjsUrl: null,
  wasmBytes: null,
  rtMjsUrl: null,
  rtWasmBytes: null,
  guestModules: {},
  imageData: null,
  worker: null,
  // Orbit angles (degrees) applied on top of the scene's camera; dragging the image changes them.
  orbitYaw: 0,
  orbitPitch: 0,
  canOrbit: false, // the last run rendered, so its world can be traced again
  drag: null, // { x, y, yaw, pitch } while dragging
  orbitBusy: false, // an orbit render is running in the worker
  orbitPending: false, // a full-quality render is owed once the previews stop
  sentAngles: '', // the angles of the last orbit request
  runSeq: 0,
  activeRunId: 0,
};

function resetOrbit() {
  state.orbitYaw = 0;
  state.orbitPitch = 0;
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
      (state.canOrbit ? ' (drag the image to orbit, double-click to reset)' : '');
  });
  worker.addEventListener('error', (event) => {
    const msg = event && event.message ? event.message : 'Worker execution error';
    state.activeRunId = 0;
    state.orbitBusy = false;
    state.canOrbit = false;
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
  });
}

// Asks the worker to trace the last world again from the current orbit angles: one sample per
// pixel while dragging, adaptive sampling up to the scene's count once the drag ends.
function requestOrbit(preview) {
  if (!state.canOrbit || !state.worker) return;
  if (state.orbitBusy) {
    state.orbitPending = true;
    return;
  }
  state.orbitBusy = true;
  if (!preview) state.orbitPending = false;
  state.sentAngles = state.orbitYaw + ',' + state.orbitPitch;
  const id = ++state.runSeq;
  state.activeRunId = id;
  stopBtn.disabled = false;
  status.textContent = preview ? 'Orbiting (preview)...' : 'Rendering in raytracer.wasm...';
  state.worker.postMessage({
    type: 'orbit',
    id,
    yaw: state.orbitYaw,
    pitch: state.orbitPitch,
    samples: preview ? 1 : 0,
  });
}

function orbitDone(error, ms) {
  state.orbitBusy = false;
  if (error) {
    state.canOrbit = false;
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = 'Error: ' + error;
    output.appendChild(div);
    status.textContent = 'Orbit failed';
    return;
  }
  if (state.drag) {
    // Still dragging: preview the newest angles if they moved; the full render waits for release.
    state.orbitPending = true;
    if (state.sentAngles !== state.orbitYaw + ',' + state.orbitPitch) requestOrbit(true);
    else status.textContent = 'Orbiting (preview)';
  } else if (state.orbitPending) {
    state.orbitPending = false;
    requestOrbit(false);
  } else {
    status.textContent =
      'Rendered in ' +
      ms +
      ' ms (yaw ' +
      Math.round(state.orbitYaw) +
      '°, pitch ' +
      Math.round(state.orbitPitch) +
      '°)';
  }
}

function wireEvents() {
  preset.addEventListener('change', () => {
    loadPreset(preset.value);
  });

  canvas.addEventListener('pointerdown', (e) => {
    if (!state.canOrbit) return;
    state.drag = { x: e.clientX, y: e.clientY, yaw: state.orbitYaw, pitch: state.orbitPitch };
    canvas.setPointerCapture(e.pointerId);
    canvas.classList.add('dragging');
  });
  canvas.addEventListener('pointermove', (e) => {
    if (!state.drag) return;
    state.orbitYaw = state.drag.yaw - (e.clientX - state.drag.x) * 0.5;
    state.orbitPitch = Math.max(-80, Math.min(80, state.drag.pitch + (e.clientY - state.drag.y) * 0.4));
    state.orbitPending = true;
    requestOrbit(true);
  });
  const endDrag = () => {
    if (!state.drag) return;
    state.drag = null;
    canvas.classList.remove('dragging');
    if (state.orbitPending) {
      requestOrbit(false);
    }
  };
  canvas.addEventListener('pointerup', endDrag);
  canvas.addEventListener('pointercancel', endDrag);
  canvas.addEventListener('dblclick', () => {
    if (!state.canOrbit || (state.orbitYaw === 0 && state.orbitPitch === 0)) return;
    resetOrbit();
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
