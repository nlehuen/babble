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

let mjsUrl = null;
let wasmBytes = null;
let rtMjsUrl = null;
let rtWasmBytes = null;
const guestModules = {};
let imageData = null;
let worker = null;

// Orbit angles (degrees) applied on top of the scene's camera; dragging the image changes them.
let orbitYaw = 0;
let orbitPitch = 0;
let canOrbit = false; // the last run rendered, so its world can be traced again
let drag = null; // { x, y, yaw, pitch } while dragging
let orbitBusy = false; // an orbit render is running in the worker
let orbitPending = false; // a full-quality render is owed once the previews stop
let sentAngles = ''; // the angles of the last orbit request
let runSeq = 0;
let activeRunId = 0;

function resetOrbit() {
  orbitYaw = 0;
  orbitPitch = 0;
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

const initialPreset = loadPreset(preset.value, true);
preset.addEventListener('change', () => {
  loadPreset(preset.value);
});

function ensureWorker() {
  if (worker) return worker;
  worker = new Worker('./playground-worker.js', { type: 'module' });
  worker.addEventListener('message', (event) => {
    const { id, type } = event.data;
    if (id !== activeRunId) return;
    if (type === 'begin') {
      const { width, height } = event.data;
      if (canvas.width !== width || canvas.height !== height || !imageData) {
        canvas.width = width;
        canvas.height = height;
        canvas.style.width = Math.min(width * 2, 860) + 'px';
        imageData = ctx.createImageData(width, height);
      }
      canvas.hidden = false;
      if (!orbitBusy) {
        status.textContent = 'Rendering ' + width + 'x' + height + ' in raytracer.wasm...';
      }
      return;
    }
    if (type === 'rows') {
      const { y0, rows } = event.data;
      if (!imageData) return;
      imageData.data.set(rows, y0 * imageData.width * 4);
      const rowCount = rows.length / (imageData.width * 4);
      ctx.putImageData(imageData, 0, 0, 0, y0, imageData.width, rowCount);
      return;
    }
    const { stdout, result, error, ms } = event.data;
    activeRunId = 0;
    stopBtn.disabled = true;
    runBtn.disabled = false;
    if (orbitBusy) {
      orbitDone(error, ms);
      return;
    }
    canOrbit = !error && !canvas.hidden;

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
      'Ran in ' + ms + ' ms' + (canOrbit ? ' (drag the image to orbit, double-click to reset)' : '');
  });
  worker.addEventListener('error', (event) => {
    const msg = event && event.message ? event.message : 'Worker execution error';
    activeRunId = 0;
    orbitBusy = false;
    canOrbit = false;
    stopBtn.disabled = true;
    runBtn.disabled = false;
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = 'Error: ' + msg;
    output.appendChild(div);
    status.textContent = 'Worker failed';
    worker.terminate();
    worker = null;
  });
  return worker;
}

function stopRun(reason) {
  if (!activeRunId) return;
  activeRunId = 0;
  orbitBusy = false;
  orbitPending = false;
  canOrbit = false;
  if (worker) {
    worker.terminate();
    worker = null;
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
    rtMjsUrl = rt.mjsUrl;
    rtWasmBytes = rt.bytes;
  } catch (err) {
    console.warn('raytracer.wasm not loaded:', err);
  }
  for (const [spec, url] of Object.entries(GUEST_MODULES)) {
    try {
      const resp = await fetch(url);
      if (resp.ok) guestModules[spec] = await resp.text();
    } catch (err) {
      console.warn('Guest module ' + spec + ' not loaded:', err);
    }
  }
}

async function init() {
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
    mjsUrl = bb.mjsUrl;
    wasmBytes = bb.bytes;
    status.textContent =
      'Ready (' +
      Math.round(wasmBytes.byteLength / 1024) +
      ' KB Wasm 3.0' +
      (rtWasmBytes ? ' + ' + Math.round(rtWasmBytes.byteLength / 1024) + ' KB raytracer.wasm' : '') +
      ')';
    runBtn.disabled = false;
  } catch (err) {
    status.textContent = 'Build the Wasm playground first (see footer / README.md)';
    output.textContent = String(err);
  }
}

function runCode() {
  if (!mjsUrl || !wasmBytes) return;
  if (activeRunId) {
    stopRun(null);
  }
  output.textContent = '';
  canvas.hidden = true;
  imageData = null;
  canOrbit = false;
  orbitPending = false;
  runBtn.disabled = true;
  stopBtn.disabled = false;
  status.textContent = 'Running...';

  const id = ++runSeq;
  activeRunId = id;
  ensureWorker().postMessage({
    id,
    mjsUrl,
    wasmBytes,
    rtMjsUrl,
    rtWasmBytes,
    modules: guestModules,
    source: editor.value,
    yaw: orbitYaw,
    pitch: orbitPitch,
  });
}

// Asks the worker to trace the last world again from the current orbit angles: one sample per
// pixel while dragging, adaptive sampling up to the scene's count once the drag ends.
function requestOrbit(preview) {
  if (!canOrbit || !worker) return;
  if (orbitBusy) {
    orbitPending = true;
    return;
  }
  orbitBusy = true;
  if (!preview) orbitPending = false;
  sentAngles = orbitYaw + ',' + orbitPitch;
  const id = ++runSeq;
  activeRunId = id;
  stopBtn.disabled = false;
  status.textContent = preview ? 'Orbiting (preview)...' : 'Rendering in raytracer.wasm...';
  worker.postMessage({ type: 'orbit', id, yaw: orbitYaw, pitch: orbitPitch, samples: preview ? 1 : 0 });
}

function orbitDone(error, ms) {
  orbitBusy = false;
  if (error) {
    canOrbit = false;
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = 'Error: ' + error;
    output.appendChild(div);
    status.textContent = 'Orbit failed';
    return;
  }
  if (drag) {
    // Still dragging: preview the newest angles if they moved; the full render waits for release.
    orbitPending = true;
    if (sentAngles !== orbitYaw + ',' + orbitPitch) requestOrbit(true);
    else status.textContent = 'Orbiting (preview)';
  } else if (orbitPending) {
    orbitPending = false;
    requestOrbit(false);
  } else {
    status.textContent =
      'Rendered in ' + ms + ' ms (yaw ' + Math.round(orbitYaw) + '°, pitch ' + Math.round(orbitPitch) + '°)';
  }
}

canvas.addEventListener('pointerdown', (e) => {
  if (!canOrbit) return;
  drag = { x: e.clientX, y: e.clientY, yaw: orbitYaw, pitch: orbitPitch };
  canvas.setPointerCapture(e.pointerId);
  canvas.classList.add('dragging');
});
canvas.addEventListener('pointermove', (e) => {
  if (!drag) return;
  orbitYaw = drag.yaw - (e.clientX - drag.x) * 0.5;
  orbitPitch = Math.max(-80, Math.min(80, drag.pitch + (e.clientY - drag.y) * 0.4));
  orbitPending = true;
  requestOrbit(true);
});
const endDrag = () => {
  if (!drag) return;
  drag = null;
  canvas.classList.remove('dragging');
  if (orbitPending) {
    requestOrbit(false);
  }
};
canvas.addEventListener('pointerup', endDrag);
canvas.addEventListener('pointercancel', endDrag);
canvas.addEventListener('dblclick', () => {
  if (!canOrbit || (orbitYaw === 0 && orbitPitch === 0)) return;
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

init();
