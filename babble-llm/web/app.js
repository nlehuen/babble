import { runBabble } from './babble-llm.mjs';

const bannerEl = document.getElementById('gpu-banner');
const fileEl = document.getElementById('gguf-file');
const promptEl = document.getElementById('prompt');
const maxTokEl = document.getElementById('max-tokens');
const tempEl = document.getElementById('temp');
const seedEl = document.getElementById('seed');
const runBtn = document.getElementById('run-btn');
const outEl = document.getElementById('output');

let inst = null;

async function boot() {
  inst = await runBabble({
    stdout: (s) => { outEl.textContent += s; },
    stderr: (s) => { outEl.textContent += s; },
  });
  const info = await inst.babble.gpuInfo();
  const [avail, name, maxBuf] = String(info).split('|');
  bannerEl.textContent = avail === 'true'
    ? `WebGPU active: ${name} (maxBuffer=${maxBuf} B)`
    : 'WebGPU unavailable — running on Wasm SIMD CPU fallback';
  runBtn.disabled = false;
}

runBtn.addEventListener('click', async () => {
  const file = fileEl.files && fileEl.files[0];
  if (!file || !inst) return;
  runBtn.disabled = true;
  outEl.textContent = 'Loading GGUF into memory...\n';
  try {
    const bytes = new Uint8Array(await file.arrayBuffer());
    const t0 = performance.now();
    const res = await inst.babble.runGgufBytes(
      bytes,
      promptEl.value,
      Number(maxTokEl.value) | 0,
      Number(tempEl.value),
      40,
      0.95,
      Number(seedEl.value) | 0,
      512,
    );
    const dt = ((performance.now() - t0) / 1000).toFixed(2);
    const [text, tokens] = String(res).split('||');
    outEl.textContent = `${text}\n\n[tokens: ${tokens}] (${dt}s)`;
  } catch (err) {
    outEl.textContent += '\nError: ' + (err && err.stack ? err.stack : String(err));
  } finally {
    runBtn.disabled = false;
  }
});

boot().catch((err) => {
  bannerEl.textContent = 'Failed to initialize Babble Wasm runtime: ' + String(err);
});
