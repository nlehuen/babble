const sceneSelect = document.getElementById("scene");
const widthInput = document.getElementById("width");
const samplesInput = document.getElementById("samples");
const depthInput = document.getElementById("depth");
const gridInput = document.getElementById("grid");
const gridLabel = document.getElementById("gridLabel");
const canvas = document.getElementById("canvas");
const ctx = canvas.getContext("2d");
const statusEl = document.getElementById("status");
const renderBtn = document.getElementById("renderBtn");

const PRESETS = {
  cover: { aspect: 16 / 9, width: 320, samples: 8, depth: 12, showGrid: true },
  "three-spheres": { aspect: 16 / 9, width: 320, samples: 12, depth: 12, showGrid: false },
  triceratops: { aspect: 1.0, width: 160, samples: 16, depth: 5, showGrid: false },
  "cornell-box": { aspect: 1.0, width: 300, samples: 32, depth: 10, showGrid: false },
  "sdf-cube": { aspect: 16 / 9, width: 320, samples: 12, depth: 10, showGrid: false },
  "sdf-sculpture": { aspect: 16 / 9, width: 320, samples: 16, depth: 10, showGrid: false },
  "fractal-terrain": { aspect: 16 / 9, width: 320, samples: 16, depth: 8, showGrid: false },
};

const state = {
  runBabble: null,
};

async function loadRaytracerModule() {
  if (state.runBabble) return state.runBabble;
  const candidates = [
    "./raytracer_wasm.mjs",
    "./raytracer-wasm.mjs",
    "./target/raytracer-wasm.mjs",
  ];
  let lastErr = "not found";
  for (const candidate of candidates) {
    try {
      const resp = await fetch(candidate, { method: "HEAD" });
      if (!resp.ok) {
        lastErr = "HTTP " + resp.status + " for " + candidate;
        continue;
      }
      const mod = await import(new URL(candidate, window.location.href).href);
      if (typeof mod.runBabble === "function") {
        state.runBabble = mod.runBabble;
        return state.runBabble;
      }
    } catch (err) {
      lastErr = err && err.message ? err.message : String(err);
    }
  }
  throw new Error(
    "Missing raytracer Wasm loader (" +
      lastErr +
      "). Build with `mvn -B -f examples/raytracer/pom.xml package` first."
  );
}

function applyPreset() {
  const preset = PRESETS[sceneSelect.value] || PRESETS.cover;
  widthInput.value = String(preset.width);
  samplesInput.value = String(preset.samples);
  depthInput.value = String(preset.depth);
  gridLabel.style.display = preset.showGrid ? "flex" : "none";
}

async function render() {
  const sceneName = sceneSelect.value;
  const preset = PRESETS[sceneName] || PRESETS.cover;
  const width = Math.max(16, parseInt(widthInput.value, 10) || preset.width);
  const height = Math.max(1, Math.floor(width / preset.aspect));
  const samples = Math.max(1, parseInt(samplesInput.value, 10) || preset.samples);
  const depth = Math.max(2, parseInt(depthInput.value, 10) || preset.depth);
  const grid = Math.max(1, parseInt(gridInput.value, 10) || 3);

  canvas.width = width;
  canvas.height = height;
  const imageData = ctx.createImageData(width, height);
  const data = imageData.data;

  renderBtn.disabled = true;
  statusEl.textContent = `Rendering ${sceneName} ${width}x${height} (${samples} spp, depth ${depth})...`;
  const t0 = performance.now();

  try {
    const runBabble = await loadRaytracerModule();
    await runBabble({
      args: [sceneName, String(width), String(samples), String(depth), String(grid)],
      imports: {
        canvas: {
          setPixel(x, y, r, g, b) {
            const idx = (y * width + x) * 4;
            data[idx] = r;
            data[idx + 1] = g;
            data[idx + 2] = b;
            data[idx + 3] = 255;
          },
          present(row) {
            if ((row & 7) === 0 || row === height - 1) {
              ctx.putImageData(imageData, 0, 0);
            }
          },
        },
      },
    });
    ctx.putImageData(imageData, 0, 0);
    const ms = (performance.now() - t0).toFixed(1);
    statusEl.textContent = `Rendered ${sceneName} ${width}x${height} (${samples} spp) in ${ms} ms.`;
  } catch (err) {
    statusEl.textContent = `Error: ${err.message || err}`;
    console.error(err);
  } finally {
    renderBtn.disabled = false;
  }
}

function init() {
  sceneSelect.addEventListener("change", applyPreset);
  applyPreset();
  renderBtn.addEventListener("click", render);
}

init();
