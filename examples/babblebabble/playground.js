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

println("Point:", p, "norm2=", p.norm2(), "match=", tag)
println("sumTail(100) =", sumTail(100, 0))
p.norm2() + sumTail(10, 0)`,
  bitwise: `def makeAdder = fn (base: int): fn (int): int -> (
    fn (x: int): int -> (base + x)
)
def add10 = makeAdder(10)
def mask = ((240 & 60) | 5) ^ 1
println("add10(32) =", add10(32), "mask =", mask, "shifted =", mask << 2)
add10(mask)`,
  exceptions: `var log = list()
try (
    log.add("try")
    throw exception("handled in Wasm!")
) catch e: exception then (
    log.add("catch:" + e.getMessage())
) finally (
    log.add("finally")
)
println(log)
log.size()`,
};

const editor = document.getElementById('editor');
const output = document.getElementById('output');
const status = document.getElementById('status');
const runBtn = document.getElementById('runBtn');
const stopBtn = document.getElementById('stopBtn');
const preset = document.getElementById('preset');

editor.value = PRESETS.hello;
preset.addEventListener('change', () => {
  editor.value = PRESETS[preset.value];
});

let mjsUrl = null;
let wasmBytes = null;
let worker = null;
let runSeq = 0;
let activeRunId = 0;

function ensureWorker() {
  if (worker) return worker;
  worker = new Worker('./playground-worker.js', { type: 'module' });
  worker.addEventListener('message', (event) => {
    const { id, stdout, result, error, ms } = event.data;
    if (id !== activeRunId) return;
    activeRunId = 0;
    stopBtn.disabled = true;
    runBtn.disabled = false;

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
    status.textContent = 'Ran in ' + ms + ' ms';
  });
  worker.addEventListener('error', (event) => {
    const msg = event && event.message ? event.message : 'Worker execution error';
    activeRunId = 0;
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

async function init() {
  const candidates = [
    { mjs: './babblebabble.mjs', wasm: './babblebabble.wasm' },
    {
      mjs: './target/babblebabble-playground.mjs',
      wasm: './target/babblebabble-playground.wasm',
    },
  ];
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
      mjsUrl = new URL(candidate.mjs, window.location.href).href;
      wasmBytes = new Uint8Array(await resp.arrayBuffer());
      status.textContent =
        'Ready (' + Math.round(wasmBytes.byteLength / 1024) + ' KB Wasm 3.0)';
      runBtn.disabled = false;
      return;
    } catch (err) {
      lastErr = err;
    }
  }
  status.textContent = 'Build the Wasm playground first (see footer / README.md)';
  output.textContent = String(lastErr);
}

function runCode() {
  if (!mjsUrl || !wasmBytes) return;
  if (activeRunId) {
    stopRun(null);
  }
  output.textContent = '';
  runBtn.disabled = true;
  stopBtn.disabled = false;
  status.textContent = 'Running...';

  const id = ++runSeq;
  activeRunId = id;
  ensureWorker().postMessage({
    id,
    mjsUrl,
    wasmBytes,
    source: editor.value,
  });
}

runBtn.addEventListener('click', runCode);
stopBtn.addEventListener('click', () => stopRun('Execution stopped by user.'));
editor.addEventListener('keydown', (e) => {
  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
    e.preventDefault();
    runCode();
  }
});

init();
