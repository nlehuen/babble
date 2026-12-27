import {
  appendRollingStdout,
  buildLinkedDiagnosticElement,
  buildStoreZipBytes,
  createRollingConsoleState,
  decodeShareHash,
  downloadBytesFile,
  downloadCanvasPng,
  downloadTextFile,
  encodeShareHash,
  renderExplainDocument,
  resetRollingConsole,
} from './playground-io.js';

const DEFAULT_EXAMPLE_PATH = 'examples/weekend_cover.ba';

const EXAMPLE_LIST = [
  {
    path: 'examples/weekend_cover.ba',
    category: 'Raytracer',
    title: 'Weekend Cover',
    sceneFile: 'weekend_cover.ba',
    call: 'rt.render(build(imageWidth: 320, samplesPerPixel: 64))',
  },
  {
    path: 'examples/three_spheres.ba',
    category: 'Raytracer',
    title: 'Three Spheres',
    sceneFile: 'three_spheres.ba',
    call: 'rt.render(build(imageWidth: 320, samplesPerPixel: 64))',
  },
  {
    path: 'examples/triceratops.ba',
    category: 'Raytracer',
    title: 'Baby Triceratops',
    sceneFile: 'triceratops.ba',
    call: 'rt.render(build(imageWidth: 240, samplesPerPixel: 16))',
  },
  {
    path: 'examples/cornell_box.ba',
    category: 'Raytracer',
    title: 'Cornell Box',
    sceneFile: 'cornell_box.ba',
    call: 'rt.render(build(imageWidth: 200, samplesPerPixel: 64))',
  },
  {
    path: 'examples/sdf_cube.ba',
    category: 'Raytracer',
    title: 'Sculpted SDF Cube',
    sceneFile: 'sdf_cube.ba',
    call: 'rt.render(build(imageWidth: 240, samplesPerPixel: 32))',
  },
  {
    path: 'examples/sdf_sculpture.ba',
    category: 'Raytracer',
    title: 'SDF Sculpture',
    sceneFile: 'sdf_sculpture.ba',
    call: 'rt.render(build(imageWidth: 320, samplesPerPixel: 64))',
  },
  {
    path: 'examples/fractal_terrain.ba',
    category: 'Raytracer',
    title: 'Fractal Terrain (Tail Recursion)',
    sceneFile: 'fractal_terrain.ba',
    call: 'rt.render(build(imageWidth: 320, samplesPerPixel: 48))',
  },
  {
    path: 'examples/doom_launcher.ba',
    category: 'Doom',
    title: 'Doom (Freedoom Phase 1 — WasmGC)',
    isDoom: true,
    source: `def doom = import("doom.ba")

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
  },
  {
    path: 'examples/hello.ba',
    category: 'Language Tour',
    title: 'Records, Match & Tail Recursion',
    source: `def Point = record (x: int, y: int) (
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
  },
  {
    path: 'examples/bitwise.ba',
    category: 'Language Tour',
    title: 'Bitwise & Closures (BIP051)',
    source: `def makeAdder = fn (base: int): fn (int): int -> (
    fn (x: int): int -> (base + x)
)
def add10 = makeAdder(10)
def mask = ((0xF0 & 0x3C) | 0x05) ^ 0x01
println("add10(32)=", add10(32))
println("mask=", mask)
println("shifted=", mask << 2)
add10(mask)`,
  },
  {
    path: 'examples/exceptions.ba',
    category: 'Language Tour',
    title: 'Try / Catch / Finally (BIP028)',
    source: `def log = list of string ()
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
  },
];

const EXAMPLES_BY_PATH = new Map(EXAMPLE_LIST.map((ex) => [ex.path, ex]));
const RESERVED_SYSTEM_PATHS = new Set(['raytracer.ba', 'doom.ba']);

const WORKSPACE_DB_NAME = 'babble-playground-workspace-v1';
const WORKSPACE_DB_STORE = 'files';
const ACTIVE_PATH_STORAGE_KEY = 'babble-playground-active-path';
const NAV_COLLAPSED_STORAGE_KEY = 'babble-playground-nav-collapsed';
const COL_WEIGHTS_STORAGE_KEY = 'babble-playground-col-weights';
const ROW_WEIGHTS_STORAGE_KEY = 'babble-playground-row-weights';
const INLAY_HINTS_STORAGE_KEY = 'babble-playground-inlay-hints';

const MIN_LEFT_COL_PX = 140;
const MIN_MID_COL_PX = 220;
const MIN_RIGHT_COL_PX = 240;
const MIN_CONSOLE_ROW_PX = 80;
const MIN_SCREEN_ROW_PX = 120;
const KEYBOARD_RESIZE_STEP_PX = 24;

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

// Modules the guest can import at /workspace root, fetched at start-up.
const GUEST_MODULES = {
  'raytracer.ba': './guest/raytracer.ba',
  'doom.ba': './guest/doom.ba',
};

const activeFilePathEl = document.getElementById('activeFilePath');
const status = document.getElementById('status');
const shareBtn = document.getElementById('shareBtn');
const workspaceGrid = document.getElementById('workspaceGrid');
const navPanel = document.getElementById('navPanel');
const navContent = document.getElementById('navContent');
const navRail = document.getElementById('navRail');
const middleCol = document.getElementById('middleCol');
const rightCol = document.getElementById('rightCol');
const consolePanel = document.getElementById('consolePanel');
const splitterLeft = document.getElementById('splitterLeft');
const splitterRight = document.getElementById('splitterRight');
const splitterConsole = document.getElementById('splitterConsole');
const newFileBtn = document.getElementById('newFileBtn');
const importFileBtn = document.getElementById('importFileBtn');
const importFileInput = document.getElementById('importFileInput');
const exportZipBtn = document.getElementById('exportZipBtn');
const collapseNavBtn = document.getElementById('collapseNavBtn');
const expandNavBtn = document.getElementById('expandNavBtn');
const fileForm = document.getElementById('fileForm');
const fileNameInput = document.getElementById('fileNameInput');
const fileFormOkBtn = document.getElementById('fileFormOkBtn');
const fileFormCancelBtn = document.getElementById('fileFormCancelBtn');
const fileFormError = document.getElementById('fileFormError');
const userFilesList = document.getElementById('userFilesList');
const examplesToggleBtn = document.getElementById('examplesToggleBtn');
const resetAllExamplesBtn = document.getElementById('resetAllExamplesBtn');
const examplesList = document.getElementById('examplesList');
const systemToggleBtn = document.getElementById('systemToggleBtn');
const systemList = document.getElementById('systemList');
const stdSection = document.getElementById('stdSection');
const stdToggleBtn = document.getElementById('stdToggleBtn');
const stdList = document.getElementById('stdList');
const runBtn = document.getElementById('runBtn');
const stopBtn = document.getElementById('stopBtn');
const formatBtn = document.getElementById('formatBtn');
const inlayHintsBtn = document.getElementById('inlayHintsBtn');
const resetBtn = document.getElementById('resetBtn');
const wadBtn = document.getElementById('wadBtn');
const wadFile = document.getElementById('wadFile');
const maximizeEditorBtn = document.getElementById('maximizeEditorBtn');
const readOnlyBanner = document.getElementById('readOnlyBanner');
const readOnlyBackBtn = document.getElementById('readOnlyBackBtn');
const readOnlyLabel = document.getElementById('readOnlyLabel');
const readOnlyForkBtn = document.getElementById('readOnlyForkBtn');
const editor = document.getElementById('editor');
const consoleTabBtn = document.getElementById('consoleTabBtn');
const explainTabGroup = document.getElementById('explainTabGroup');
const explainTabBtn = document.getElementById('explainTabBtn');
const explainTabCloseBtn = document.getElementById('explainTabCloseBtn');
const clearOutputBtn = document.getElementById('clearOutputBtn');
const maximizeConsoleBtn = document.getElementById('maximizeConsoleBtn');
const output = document.getElementById('output');
const explainPane = document.getElementById('explainPane');
const screenPanel = document.getElementById('screenPanel');
const savePngBtn = document.getElementById('savePngBtn');
const fullscreenScreenBtn = document.getElementById('fullscreenScreenBtn');
const maximizeScreenBtn = document.getElementById('maximizeScreenBtn');
const canvas = document.getElementById('canvas');
const ctx = canvas.getContext('2d');
const confirmModal = document.getElementById('confirmModal');
const confirmTitle = document.getElementById('confirmTitle');
const confirmMessage = document.getElementById('confirmMessage');
const confirmOkBtn = document.getElementById('confirmOkBtn');
const confirmCancelBtn = document.getElementById('confirmCancelBtn');

const WHEEL_SETTLE_MS = 150;
const SAVE_DEBOUNCE_MS = 220;
const MAXIMIZE_CLASS_BY_PANE = {
  editor: 'maximized-editor',
  console: 'maximized-console',
  screen: 'maximized-screen',
};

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
  stdModules: new Map(),
  explainDocs: null,
  lspBaseUrl: null,
  pristineExamples: new Map(),
  workspaceFiles: new Map(),
  activePath: DEFAULT_EXAMPLE_PATH,
  lastEditablePath: DEFAULT_EXAMPLE_PATH,
  readOnlyView: null, // null | { kind: 'system' | 'std', key: string, displayPath: string, lspUri: string, source: string }
  navCollapsed: false,
  maximizedPane: null, // null | 'editor' | 'console' | 'screen'
  colWeights: [1, 2, 3],
  rowWeights: [1, 1.35],
  splitterDrag: null,
  examplesExpanded: true,
  systemExpanded: false,
  stdExpanded: false,
  inlayHintsEnabled: true,
  activeConsoleTab: 'console',
  activeExplainCode: null,
  rollingConsole: createRollingConsoleState(),
  fileFormMode: null, // null | { kind: 'create' } | { kind: 'rename', oldPath: string } | { kind: 'fork', content: string }
  confirmAction: null,
  saveTimer: null,
  pendingSavePath: null,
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
  canOrbit: false,
  drag: null,
  lastMode: 'orbit',
  orbitBusy: false,
  orbitPending: false,
  sentViewKey: '',
  wheelTimer: null,
  runSeq: 0,
  activeRunId: 0,
  cmEditor: null,
};

function storageGet(key) {
  if (typeof localStorage === 'undefined') return null;
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function storageSet(key, val) {
  if (typeof localStorage === 'undefined') return;
  try {
    localStorage.setItem(key, val);
  } catch {
    // Ignore quota or disabled storage errors
  }
}

function clearChildren(el) {
  if (!el) return;
  if (typeof el.replaceChildren === 'function') {
    el.replaceChildren();
  } else {
    el.textContent = '';
  }
}

function setCssVar(el, prop, value) {
  if (!el || !el.style) return;
  if (typeof el.style.setProperty === 'function') {
    el.style.setProperty(prop, value);
  } else {
    el.style[prop] = value;
  }
}

function measureRect(el, fallbackW, fallbackH) {
  if (el && typeof el.getBoundingClientRect === 'function') {
    return el.getBoundingClientRect();
  }
  return { width: fallbackW, height: fallbackH };
}

function setBodyResizeClass(cls, active) {
  if (!document.body || !document.body.classList) return;
  if (active) {
    document.body.classList.add(cls);
  } else {
    document.body.classList.remove(cls);
  }
}

function applyColWeights(w0, w1, w2, persist = true) {
  state.colWeights = [w0, w1, w2];
  setCssVar(workspaceGrid, '--col-left', w0.toFixed(4) + 'fr');
  setCssVar(workspaceGrid, '--col-mid', w1.toFixed(4) + 'fr');
  setCssVar(workspaceGrid, '--col-right', w2.toFixed(4) + 'fr');
  if (persist) {
    storageSet(COL_WEIGHTS_STORAGE_KEY, JSON.stringify(state.colWeights));
  }
}

function applyRowWeights(rConsole, rScreen, persist = true) {
  state.rowWeights = [rConsole, rScreen];
  setCssVar(rightCol, '--row-console', rConsole.toFixed(4));
  setCssVar(rightCol, '--row-screen', rScreen.toFixed(4));
  if (persist) {
    storageSet(ROW_WEIGHTS_STORAGE_KEY, JSON.stringify(state.rowWeights));
  }
}

function restoreSavedLayoutWeights() {
  const rawCols = storageGet(COL_WEIGHTS_STORAGE_KEY);
  if (rawCols) {
    try {
      const arr = JSON.parse(rawCols);
      if (
        Array.isArray(arr) &&
        arr.length === 3 &&
        arr.every((n) => typeof n === 'number' && Number.isFinite(n) && n > 0.1)
      ) {
        applyColWeights(arr[0], arr[1], arr[2], false);
      }
    } catch {
      // Ignore malformed stored weights
    }
  }
  const rawRows = storageGet(ROW_WEIGHTS_STORAGE_KEY);
  if (rawRows) {
    try {
      const arr = JSON.parse(rawRows);
      if (
        Array.isArray(arr) &&
        arr.length === 2 &&
        arr.every((n) => typeof n === 'number' && Number.isFinite(n) && n > 0.1)
      ) {
        applyRowWeights(arr[0], arr[1], false);
      }
    } catch {
      // Ignore malformed stored weights
    }
  }
}

function getFullscreenElement() {
  return document.fullscreenElement || document.webkitFullscreenElement || null;
}

function updateFullscreenButton() {
  if (!fullscreenScreenBtn) return;
  const isFs = getFullscreenElement() === canvas;
  if (typeof fullscreenScreenBtn.setAttribute === 'function') {
    fullscreenScreenBtn.setAttribute('aria-pressed', isFs ? 'true' : 'false');
  }
  fullscreenScreenBtn.title = isFs ? 'Exit full screen' : 'Enter full screen';
}

function exitScreenFullscreen() {
  if (getFullscreenElement() !== canvas) return;
  if (typeof document.exitFullscreen === 'function') {
    const p = document.exitFullscreen();
    if (p && typeof p.catch === 'function') p.catch(() => {});
  } else if (typeof document.webkitExitFullscreen === 'function') {
    document.webkitExitFullscreen();
  }
}

function toggleScreenFullscreen() {
  if (getFullscreenElement() === canvas) {
    exitScreenFullscreen();
    return;
  }
  if (typeof canvas.requestFullscreen === 'function') {
    const p = canvas.requestFullscreen();
    if (p && typeof p.catch === 'function') p.catch(() => {});
  } else if (typeof canvas.webkitRequestFullscreen === 'function') {
    canvas.webkitRequestFullscreen();
  }
  if (state.doomActive && typeof canvas.focus === 'function') {
    canvas.focus();
  }
}

function updateMaximizeButtons() {
  const entries = [
    ['editor', maximizeEditorBtn, 'editor'],
    ['console', maximizeConsoleBtn, 'console'],
    ['screen', maximizeScreenBtn, 'screen'],
  ];
  for (const [pane, btn, label] of entries) {
    if (!btn) continue;
    const active = state.maximizedPane === pane;
    if (typeof btn.setAttribute === 'function') {
      btn.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
    btn.title = (active ? 'Restore ' : 'Maximize ') + label;
  }
}

function setMaximizedPane(pane) {
  const next = pane && Object.hasOwn(MAXIMIZE_CLASS_BY_PANE, pane) ? pane : null;
  if (next === 'screen' && screenPanel && screenPanel.hidden) {
    return;
  }
  state.maximizedPane = next;
  if (workspaceGrid && workspaceGrid.classList) {
    for (const [key, cls] of Object.entries(MAXIMIZE_CLASS_BY_PANE)) {
      if (key === next) {
        workspaceGrid.classList.add(cls);
      } else {
        workspaceGrid.classList.remove(cls);
      }
    }
  }
  updateMaximizeButtons();
  if (
    state.cmEditor &&
    state.cmEditor.view &&
    typeof state.cmEditor.view.requestMeasure === 'function'
  ) {
    state.cmEditor.view.requestMeasure();
  }
}

function toggleMaximizedPane(pane) {
  setMaximizedPane(state.maximizedPane === pane ? null : pane);
}

function setScreenVisible(visible) {
  canvas.hidden = !visible;
  if (screenPanel) {
    screenPanel.hidden = !visible;
  }
  if (splitterConsole) {
    splitterConsole.hidden = !visible;
  }
  if (!visible) {
    if (state.maximizedPane === 'screen') {
      setMaximizedPane(null);
    }
    exitScreenFullscreen();
  }
}

function isBuiltInExample(relPath) {
  return EXAMPLES_BY_PATH.has(relPath);
}

function isExampleModified(relPath) {
  if (!EXAMPLES_BY_PATH.has(relPath)) return false;
  if (!state.pristineExamples.has(relPath) || !state.workspaceFiles.has(relPath)) return false;
  return state.workspaceFiles.get(relPath) !== state.pristineExamples.get(relPath);
}

function countModifiedExamples() {
  let count = 0;
  for (const ex of EXAMPLE_LIST) {
    if (isExampleModified(ex.path)) count++;
  }
  return count;
}

function isDoomSelected() {
  const target = state.readOnlyView ? state.lastEditablePath : state.activePath;
  const ex = EXAMPLES_BY_PATH.get(target);
  return Boolean(ex && ex.isDoom);
}

function updateActivePathUi() {
  const ro = state.readOnlyView;
  if (ro) {
    if (activeFilePathEl) {
      activeFilePathEl.textContent = ro.displayPath + ' (read-only)';
    }
    if (readOnlyBanner) {
      readOnlyBanner.hidden = false;
    }
    if (readOnlyLabel) {
      readOnlyLabel.textContent = 'Viewing ' + ro.displayPath + ' (read-only)';
    }
    if (readOnlyBackBtn) {
      readOnlyBackBtn.textContent = '← Back to ' + state.lastEditablePath;
    }
    if (resetBtn) {
      resetBtn.hidden = true;
    }
    if (runBtn) {
      runBtn.title = 'Run /workspace/' + state.lastEditablePath + ' (Ctrl+Enter)';
    }
    if (editor) {
      editor.readOnly = true;
    }
  } else {
    const modified = isExampleModified(state.activePath);
    if (activeFilePathEl) {
      activeFilePathEl.textContent =
        '/workspace/' + state.activePath + (modified ? ' (modified)' : '');
    }
    if (readOnlyBanner) {
      readOnlyBanner.hidden = true;
    }
    if (resetBtn) {
      resetBtn.hidden = !isBuiltInExample(state.activePath);
    }
    if (runBtn) {
      runBtn.title = 'Run /workspace/' + state.activePath + ' (Ctrl+Enter)';
    }
    if (editor) {
      editor.readOnly = false;
    }
  }
  if (resetAllExamplesBtn) {
    resetAllExamplesBtn.hidden = countModifiedExamples() < 2;
  }
  if (wadBtn) {
    wadBtn.hidden = !isDoomSelected() && !state.doomActive && !state.doomPendingWad;
  }
}

function setEditorValue(text, switchingFile = false, lspPathOrUri = null, readOnly = false) {
  editor.value = text;
  if (state.cmEditor) {
    if (switchingFile && typeof state.cmEditor.openFile === 'function') {
      state.cmEditor.openFile(lspPathOrUri || state.activePath, text, readOnly);
    } else {
      if (typeof state.cmEditor.setReadOnly === 'function') {
        state.cmEditor.setReadOnly(readOnly);
      }
      state.cmEditor.setDoc(text);
    }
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

async function fetchSceneSource(exDef) {
  const candidates = [
    './scenes/' + exDef.sceneFile,
    './target/scenes/' + exDef.sceneFile,
    '../raytracer/scenes/' + exDef.sceneFile,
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
        exDef.call +
        '\n'
      );
    } catch (err) {
      lastErr = err;
    }
  }
  throw lastErr;
}

// --- Workspace Virtual Filesystem IndexedDB ---

function openWorkspaceDb() {
  return new Promise((resolve) => {
    const idb = window.indexedDB;
    if (!idb) {
      resolve(null);
      return;
    }
    try {
      const req = idb.open(WORKSPACE_DB_NAME, 1);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(WORKSPACE_DB_STORE)) {
          db.createObjectStore(WORKSPACE_DB_STORE);
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
}

async function idbLoadAllWorkspaceFiles() {
  const out = new Map();
  const db = await openWorkspaceDb();
  if (!db) return out;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(WORKSPACE_DB_STORE, 'readonly');
      const store = tx.objectStore(WORKSPACE_DB_STORE);
      const keysReq = store.getAllKeys();
      const valsReq = store.getAll();
      tx.oncomplete = () => {
        const keys = keysReq.result || [];
        const vals = valsReq.result || [];
        for (let i = 0; i < keys.length; i++) {
          const k = String(keys[i]);
          const v = vals[i];
          const content =
            typeof v === 'string'
              ? v
              : v && typeof v.content === 'string'
                ? v.content
                : null;
          if (content !== null) {
            out.set(k, content);
          }
        }
        db.close();
        resolve(out);
      };
      tx.onerror = () => {
        db.close();
        resolve(out);
      };
      tx.onabort = () => {
        db.close();
        resolve(out);
      };
    } catch {
      db.close();
      resolve(out);
    }
  });
}

async function idbPutWorkspaceFile(relPath, content) {
  const db = await openWorkspaceDb();
  if (!db) return;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(WORKSPACE_DB_STORE, 'readwrite');
      tx.objectStore(WORKSPACE_DB_STORE).put({ content, updatedAt: Date.now() }, relPath);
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

async function idbDeleteWorkspaceFiles(relPaths) {
  const db = await openWorkspaceDb();
  if (!db) return;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(WORKSPACE_DB_STORE, 'readwrite');
      const store = tx.objectStore(WORKSPACE_DB_STORE);
      for (const p of relPaths) {
        store.delete(p);
      }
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

function flushPendingSave() {
  if (state.saveTimer !== null) {
    clearTimeout(state.saveTimer);
    state.saveTimer = null;
  }
  const pathToSave = state.pendingSavePath;
  state.pendingSavePath = null;
  if (pathToSave && state.workspaceFiles.has(pathToSave)) {
    const content = state.workspaceFiles.get(pathToSave);
    idbPutWorkspaceFile(pathToSave, content);
  }
}

function scheduleWorkspaceSave(relPath, content) {
  const wasModified = isExampleModified(relPath);
  state.workspaceFiles.set(relPath, content);
  const nowModified = isExampleModified(relPath);
  if (wasModified !== nowModified) {
    updateActivePathUi();
    renderWorkspaceTree();
  }
  if (state.pendingSavePath && state.pendingSavePath !== relPath) {
    flushPendingSave();
  }
  state.pendingSavePath = relPath;
  if (state.saveTimer !== null) {
    clearTimeout(state.saveTimer);
  }
  state.saveTimer = setTimeout(() => {
    state.saveTimer = null;
    const p = state.pendingSavePath;
    state.pendingSavePath = null;
    if (p && state.workspaceFiles.has(p)) {
      idbPutWorkspaceFile(p, state.workspaceFiles.get(p));
    }
  }, SAVE_DEBOUNCE_MS);
}

function normalizeUserVirtualPath(rawInput) {
  let raw = String(rawInput || '').trim();
  if (!raw) {
    return { ok: false, error: 'Enter a file name (for example, main.ba).' };
  }
  if (raw.includes('\\')) {
    return { ok: false, error: 'Use forward slashes (/) for folder paths.' };
  }
  if (raw.startsWith('/workspace/')) {
    raw = raw.slice('/workspace/'.length);
  } else if (raw.startsWith('workspace/')) {
    raw = raw.slice('workspace/'.length);
  }
  raw = raw.replace(/^\/+/, '');
  if (!raw || raw.endsWith('/')) {
    return { ok: false, error: 'File path cannot end with /.' };
  }
  if (!raw.endsWith('.ba')) {
    raw += '.ba';
  }
  const parts = raw.split('/');
  const clean = [];
  for (const part of parts) {
    if (!part || part === '.' || part === '..') {
      return { ok: false, error: 'Relative "." or ".." path segments are not allowed.' };
    }
    if (!/^[A-Za-z0-9_.-]+$/.test(part)) {
      return { ok: false, error: 'Use letters, digits, "_", "-", or "." in file names.' };
    }
    clean.push(part);
  }
  const normalized = clean.join('/');
  if (RESERVED_SYSTEM_PATHS.has(normalized)) {
    return { ok: false, error: '"' + normalized + '" is a reserved linked system module.' };
  }
  if (EXAMPLES_BY_PATH.has(normalized) || normalized.startsWith('examples/')) {
    return {
      ok: false,
      error: 'Custom virtual files must be created outside the built-in examples/ folder.',
    };
  }
  return { ok: true, path: normalized };
}

function suggestNewFileName() {
  if (!state.workspaceFiles.has('scratch.ba')) return 'scratch.ba';
  let idx = 2;
  while (state.workspaceFiles.has('scratch_' + idx + '.ba')) {
    idx++;
  }
  return 'scratch_' + idx + '.ba';
}

function setNavCollapsed(collapsed) {
  state.navCollapsed = Boolean(collapsed);
  if (workspaceGrid && workspaceGrid.classList) {
    if (state.navCollapsed) {
      workspaceGrid.classList.add('nav-collapsed');
    } else {
      workspaceGrid.classList.remove('nav-collapsed');
    }
  }
  if (navContent) navContent.hidden = state.navCollapsed;
  if (navRail) navRail.hidden = !state.navCollapsed;
  if (splitterLeft) splitterLeft.hidden = state.navCollapsed;
  storageSet(NAV_COLLAPSED_STORAGE_KEY, state.navCollapsed ? '1' : '0');
}

function captureColMetrics() {
  const leftRect = measureRect(navPanel, 220, 700);
  const midRect = measureRect(middleCol, 440, 700);
  const rightRect = measureRect(rightCol, 660, 700);
  return {
    leftPx: leftRect.width,
    midPx: midRect.width,
    rightPx: rightRect.width,
    collapsed: state.navCollapsed,
    savedLeftWeight: state.colWeights[0],
  };
}

function captureRowMetrics() {
  const cRect = measureRect(consolePanel, 600, 320);
  const sRect = measureRect(screenPanel, 600, 420);
  return {
    consolePx: cRect.height,
    screenPx: sRect.height,
  };
}

function resizeLeftSplitter(dx, base) {
  if (base.collapsed) return;
  const pairPx = base.leftPx + base.midPx;
  const totalPx = pairPx + base.rightPx;
  if (pairPx <= MIN_LEFT_COL_PX + MIN_MID_COL_PX || totalPx <= 0) return;
  const nextLeft = Math.max(
    MIN_LEFT_COL_PX,
    Math.min(pairPx - MIN_MID_COL_PX, base.leftPx + dx),
  );
  const nextMid = pairPx - nextLeft;
  applyColWeights(
    (nextLeft / totalPx) * 6,
    (nextMid / totalPx) * 6,
    (base.rightPx / totalPx) * 6,
    true,
  );
}

function resizeRightSplitter(dx, base) {
  const pairPx = base.midPx + base.rightPx;
  if (pairPx <= MIN_MID_COL_PX + MIN_RIGHT_COL_PX) return;
  const nextMid = Math.max(
    MIN_MID_COL_PX,
    Math.min(pairPx - MIN_RIGHT_COL_PX, base.midPx + dx),
  );
  const nextRight = pairPx - nextMid;
  if (!base.collapsed) {
    const totalPx = base.leftPx + pairPx;
    if (totalPx <= 0) return;
    applyColWeights(
      (base.leftPx / totalPx) * 6,
      (nextMid / totalPx) * 6,
      (nextRight / totalPx) * 6,
      true,
    );
  } else {
    const remWeight = Math.max(0.5, 6 - base.savedLeftWeight);
    applyColWeights(
      base.savedLeftWeight,
      (nextMid / pairPx) * remWeight,
      (nextRight / pairPx) * remWeight,
      true,
    );
  }
}

function resizeConsoleSplitter(dy, base) {
  const pairPx = base.consolePx + base.screenPx;
  if (pairPx <= MIN_CONSOLE_ROW_PX + MIN_SCREEN_ROW_PX) return;
  const nextConsole = Math.max(
    MIN_CONSOLE_ROW_PX,
    Math.min(pairPx - MIN_SCREEN_ROW_PX, base.consolePx + dy),
  );
  const nextScreen = pairPx - nextConsole;
  applyRowWeights(
    (nextConsole / pairPx) * 2.35,
    (nextScreen / pairPx) * 2.35,
    true,
  );
}

function bindSplitter(el, { axis, captureBase, onDelta, onReset }) {
  if (!el) return;
  const bodyClass = axis === 'x' ? 'is-resizing-col' : 'is-resizing-row';

  el.addEventListener('pointerdown', (e) => {
    if (e.button !== undefined && e.button !== 0) return;
    if (typeof e.preventDefault === 'function') e.preventDefault();
    state.splitterDrag = {
      el,
      axis,
      bodyClass,
      startPos: axis === 'x' ? e.clientX : e.clientY,
      base: captureBase(),
    };
    if (el.classList) el.classList.add('dragging');
    setBodyResizeClass(bodyClass, true);
    if (typeof el.setPointerCapture === 'function' && e.pointerId !== undefined) {
      try {
        el.setPointerCapture(e.pointerId);
      } catch {
        // Ignore synthetic pointer events without active pointerId
      }
    }
  });

  el.addEventListener('pointermove', (e) => {
    if (!state.splitterDrag || state.splitterDrag.el !== el) return;
    const pos = axis === 'x' ? e.clientX : e.clientY;
    onDelta(pos - state.splitterDrag.startPos, state.splitterDrag.base);
  });

  const endSplitterDrag = () => {
    if (!state.splitterDrag || state.splitterDrag.el !== el) return;
    if (el.classList) el.classList.remove('dragging');
    setBodyResizeClass(state.splitterDrag.bodyClass, false);
    state.splitterDrag = null;
  };

  el.addEventListener('pointerup', endSplitterDrag);
  el.addEventListener('pointercancel', endSplitterDrag);
  el.addEventListener('dblclick', () => {
    onReset();
  });

  el.addEventListener('keydown', (e) => {
    if (axis === 'x') {
      if (e.key === 'ArrowLeft') {
        if (typeof e.preventDefault === 'function') e.preventDefault();
        onDelta(-KEYBOARD_RESIZE_STEP_PX, captureBase());
      } else if (e.key === 'ArrowRight') {
        if (typeof e.preventDefault === 'function') e.preventDefault();
        onDelta(KEYBOARD_RESIZE_STEP_PX, captureBase());
      }
    } else if (e.key === 'ArrowUp') {
      if (typeof e.preventDefault === 'function') e.preventDefault();
      onDelta(-KEYBOARD_RESIZE_STEP_PX, captureBase());
    } else if (e.key === 'ArrowDown') {
      if (typeof e.preventDefault === 'function') e.preventDefault();
      onDelta(KEYBOARD_RESIZE_STEP_PX, captureBase());
    }
  });
}

function getUserFilePaths() {
  const paths = [];
  for (const relPath of state.workspaceFiles.keys()) {
    if (!EXAMPLES_BY_PATH.has(relPath) && !RESERVED_SYSTEM_PATHS.has(relPath)) {
      paths.push(relPath);
    }
  }
  paths.sort();
  return paths;
}

function suggestForkFileName(sourcePath) {
  const base = String(sourcePath || 'copy.ba')
    .replace(/^.*\//, '')
    .replace(/\.jvm\.ba$/, '.ba')
    .replace(/\.ba$/, '');
  const cleanStem = base.replace(/[^A-Za-z0-9_-]/g, '_') || 'copy';
  const candidate0 = 'my_' + cleanStem + '.ba';
  if (!state.workspaceFiles.has(candidate0) && !RESERVED_SYSTEM_PATHS.has(candidate0)) {
    return candidate0;
  }
  let idx = 2;
  while (state.workspaceFiles.has('my_' + cleanStem + '_' + idx + '.ba')) {
    idx++;
  }
  return 'my_' + cleanStem + '_' + idx + '.ba';
}

function createTreeActionIcon(label, title, danger, onClick) {
  const btn = document.createElement('button');
  btn.type = 'button';
  btn.className = 'tree-icon-btn' + (danger ? ' danger' : '');
  btn.textContent = label;
  btn.title = title;
  if (typeof btn.setAttribute === 'function') {
    btn.setAttribute('aria-label', title);
  }
  btn.addEventListener('click', (e) => {
    if (e && typeof e.stopPropagation === 'function') e.stopPropagation();
    onClick();
  });
  return btn;
}

function createTreeItemButton(relPath, displayName, titleText, isModified, onSelect = null) {
  const btn = document.createElement('button');
  btn.type = 'button';
  btn.className = 'tree-item-btn';
  if (btn.dataset) {
    btn.dataset.path = relPath;
  } else {
    btn.dataPath = relPath;
  }
  if (typeof btn.setAttribute === 'function') {
    btn.setAttribute('data-path', relPath);
  }
  btn.title = titleText || '/workspace/' + relPath;

  const nameSpan = document.createElement('span');
  nameSpan.className = 'tree-item-name';
  nameSpan.textContent = displayName;
  btn.appendChild(nameSpan);

  if (isModified) {
    const dot = document.createElement('span');
    dot.className = 'modified-dot';
    dot.textContent = '•';
    dot.title = 'Modified in IndexedDB (click Reset to restore)';
    btn.appendChild(dot);
  }

  btn.addEventListener('click', () => {
    if (onSelect) {
      onSelect();
    } else {
      selectWorkspaceFile(relPath);
    }
  });
  return btn;
}

function getPortableStdModuleKeys() {
  const keys = [];
  for (const key of state.stdModules.keys()) {
    if (key.endsWith('.ba') && !key.endsWith('.jvm.ba')) {
      keys.push(key);
    }
  }
  keys.sort();
  return keys;
}

async function handleDownloadWorkspaceFile(relPath) {
  const text = state.workspaceFiles.has(relPath)
    ? state.workspaceFiles.get(relPath)
    : await ensureWorkspaceFileLoaded(relPath);
  const fileName = relPath.replace(/^.*\//, '');
  if (downloadTextFile(document, text, fileName)) {
    status.textContent = 'Downloaded ' + fileName;
  }
}

async function handleForkWorkspaceFile(relPath) {
  const text = state.workspaceFiles.has(relPath)
    ? state.workspaceFiles.get(relPath)
    : await ensureWorkspaceFileLoaded(relPath);
  openFileForm({ kind: 'fork', content: text }, suggestForkFileName(relPath));
}

function renderWorkspaceTree() {
  const isRo = Boolean(state.readOnlyView);
  if (userFilesList) {
    clearChildren(userFilesList);
    const userPaths = getUserFilePaths();
    if (userPaths.length === 0) {
      const empty = document.createElement('div');
      empty.className = 'tree-empty';
      empty.textContent = 'No custom files yet';
      userFilesList.appendChild(empty);
    } else {
      for (const relPath of userPaths) {
        const row = document.createElement('div');
        row.className = 'tree-row' + (!isRo && state.activePath === relPath ? ' active' : '');
        const btn = createTreeItemButton(relPath, relPath, '/workspace/' + relPath, false);
        row.appendChild(btn);

        const actions = document.createElement('div');
        actions.className = 'tree-row-actions';
        actions.appendChild(
          createTreeActionIcon('↓', 'Download ' + relPath, false, () => {
            handleDownloadWorkspaceFile(relPath);
          }),
        );
        actions.appendChild(
          createTreeActionIcon('✎', 'Rename ' + relPath, false, () => {
            openFileForm({ kind: 'rename', oldPath: relPath }, relPath);
          }),
        );
        actions.appendChild(
          createTreeActionIcon('×', 'Delete ' + relPath, true, () => {
            requestDeleteVirtualFile(relPath);
          }),
        );
        row.appendChild(actions);
        userFilesList.appendChild(row);
      }
    }
  }

  if (examplesToggleBtn) {
    examplesToggleBtn.textContent = (state.examplesExpanded ? '▾' : '▸') + ' examples/';
    if (typeof examplesToggleBtn.setAttribute === 'function') {
      examplesToggleBtn.setAttribute('aria-expanded', state.examplesExpanded ? 'true' : 'false');
    }
  }
  if (resetAllExamplesBtn) {
    resetAllExamplesBtn.hidden = countModifiedExamples() < 2;
  }

  if (examplesList) {
    examplesList.hidden = !state.examplesExpanded;
    clearChildren(examplesList);
    let lastCategory = '';
    for (const ex of EXAMPLE_LIST) {
      if (ex.category !== lastCategory) {
        lastCategory = ex.category;
        const cat = document.createElement('div');
        cat.className = 'tree-category-label';
        cat.textContent = ex.category;
        examplesList.appendChild(cat);
      }
      const modified = isExampleModified(ex.path);
      const row = document.createElement('div');
      row.className = 'tree-row' + (!isRo && state.activePath === ex.path ? ' active' : '');
      const shortName = ex.path.slice('examples/'.length);
      const btn = createTreeItemButton(
        ex.path,
        shortName,
        ex.title + ' (/workspace/' + ex.path + ')',
        modified,
      );
      row.appendChild(btn);

      const actions = document.createElement('div');
      actions.className = 'tree-row-actions';
      actions.appendChild(
        createTreeActionIcon('⎘', 'Fork ' + shortName + ' to /workspace', false, () => {
          handleForkWorkspaceFile(ex.path);
        }),
      );
      actions.appendChild(
        createTreeActionIcon('↓', 'Download ' + shortName, false, () => {
          handleDownloadWorkspaceFile(ex.path);
        }),
      );
      if (modified) {
        actions.appendChild(
          createTreeActionIcon('↺', 'Reset ' + shortName + ' to pristine state', false, () => {
            requestResetActiveExample(ex.path);
          }),
        );
      }
      row.appendChild(actions);
      examplesList.appendChild(row);
    }
  }

  if (systemToggleBtn) {
    systemToggleBtn.textContent = (state.systemExpanded ? '▾' : '▸') + ' system/';
    if (typeof systemToggleBtn.setAttribute === 'function') {
      systemToggleBtn.setAttribute('aria-expanded', state.systemExpanded ? 'true' : 'false');
    }
  }
  if (systemList) {
    systemList.hidden = !state.systemExpanded;
    clearChildren(systemList);
    for (const sysName of Object.keys(GUEST_MODULES)) {
      const activeSys = isRo && state.readOnlyView.kind === 'system' && state.readOnlyView.key === sysName;
      const row = document.createElement('div');
      row.className = 'tree-row' + (activeSys ? ' active' : '');
      const btn = createTreeItemButton(
        'system/' + sysName,
        sysName,
        'Linked system facade /workspace/' + sysName + ' (read-only)',
        false,
        () => openReadOnlySystemFile(sysName),
      );
      row.appendChild(btn);
      const actions = document.createElement('div');
      actions.className = 'tree-row-actions';
      actions.appendChild(
        createTreeActionIcon('⎘', 'Fork ' + sysName + ' to /workspace', false, async () => {
          const src = await ensureSystemModuleSource(sysName);
          if (src !== null) {
            openFileForm({ kind: 'fork', content: src }, suggestForkFileName(sysName));
          }
        }),
      );
      actions.appendChild(
        createTreeActionIcon('↓', 'Download ' + sysName, false, async () => {
          const src = await ensureSystemModuleSource(sysName);
          if (src !== null && downloadTextFile(document, src, sysName)) {
            status.textContent = 'Downloaded ' + sysName;
          }
        }),
      );
      row.appendChild(actions);
      systemList.appendChild(row);
    }
  }

  const stdKeys = getPortableStdModuleKeys();
  if (stdSection) {
    stdSection.hidden = stdKeys.length === 0;
  }
  if (stdToggleBtn) {
    stdToggleBtn.textContent = (state.stdExpanded ? '▾' : '▸') + ' std/';
    if (typeof stdToggleBtn.setAttribute === 'function') {
      stdToggleBtn.setAttribute('aria-expanded', state.stdExpanded ? 'true' : 'false');
    }
  }
  if (stdList) {
    stdList.hidden = !state.stdExpanded;
    clearChildren(stdList);
    for (const stdKey of stdKeys) {
      const shortName = stdKey.slice('std/'.length);
      const activeStd = isRo && state.readOnlyView.kind === 'std' && state.readOnlyView.key === stdKey;
      const row = document.createElement('div');
      row.className = 'tree-row' + (activeStd ? ' active' : '');
      const btn = createTreeItemButton(
        stdKey,
        shortName,
        'Babble standard library ' + stdKey + ' (read-only)',
        false,
        () => openReadOnlyStdFile(stdKey),
      );
      row.appendChild(btn);
      const actions = document.createElement('div');
      actions.className = 'tree-row-actions';
      actions.appendChild(
        createTreeActionIcon('⎘', 'Fork ' + shortName + ' to /workspace', false, () => {
          const src = state.stdModules.get(stdKey) || '';
          openFileForm({ kind: 'fork', content: src }, suggestForkFileName(shortName));
        }),
      );
      actions.appendChild(
        createTreeActionIcon('↓', 'Download ' + shortName, false, () => {
          const src = state.stdModules.get(stdKey) || '';
          if (downloadTextFile(document, src, shortName.replace(/\//g, '_'))) {
            status.textContent = 'Downloaded ' + shortName;
          }
        }),
      );
      row.appendChild(actions);
      stdList.appendChild(row);
    }
  }
}

async function ensureSystemModuleSource(sysName) {
  if (Object.hasOwn(state.guestModules, sysName)) {
    return state.guestModules[sysName];
  }
  const url = GUEST_MODULES[sysName];
  if (!url) return null;
  try {
    const resp = await fetch(url);
    if (!resp.ok) return null;
    const text = await resp.text();
    state.guestModules[sysName] = text;
    return text;
  } catch {
    return null;
  }
}

async function openReadOnlySystemFile(sysName, revealPos = null) {
  flushPendingSave();
  const src = await ensureSystemModuleSource(sysName);
  if (src === null) return false;
  state.readOnlyView = {
    kind: 'system',
    key: sysName,
    displayPath: '/workspace/' + sysName,
    lspUri: 'file:///workspace/' + sysName,
    source: src,
  };
  setEditorValue(src, true, 'file:///workspace/' + sysName, true);
  updateActivePathUi();
  renderWorkspaceTree();
  if (revealPos && state.cmEditor && typeof state.cmEditor.revealPosition === 'function') {
    state.cmEditor.revealPosition(revealPos.line, revealPos.col);
  }
  return true;
}

function openReadOnlyStdFile(stdKeyInput, revealPos = null) {
  flushPendingSave();
  let key = String(stdKeyInput || '').replace(/^babble-std:\/\//, '');
  if (!key.startsWith('std/')) key = 'std/' + key;
  let source = state.stdModules.get(key);
  if (source === undefined && !key.endsWith('.ba')) {
    if (state.stdModules.has(key + '.ba')) {
      key = key + '.ba';
      source = state.stdModules.get(key);
    } else if (state.stdModules.has(key + '.jvm.ba')) {
      key = key + '.jvm.ba';
      source = state.stdModules.get(key);
    }
  }
  if (source === undefined) return false;
  const cleanDisplay = key.replace(/\.jvm\.ba$/, '.ba');
  state.readOnlyView = {
    kind: 'std',
    key: cleanDisplay,
    displayPath: cleanDisplay,
    lspUri: 'babble-std://' + key,
    source,
  };
  setEditorValue(source, true, 'babble-std://' + key, true);
  updateActivePathUi();
  renderWorkspaceTree();
  if (revealPos && state.cmEditor && typeof state.cmEditor.revealPosition === 'function') {
    state.cmEditor.revealPosition(revealPos.line, revealPos.col);
  }
  return true;
}

async function ensurePristineExampleLoaded(ex) {
  if (state.pristineExamples.has(ex.path)) {
    return state.pristineExamples.get(ex.path);
  }
  if (typeof ex.source === 'string') {
    state.pristineExamples.set(ex.path, ex.source);
    return ex.source;
  }
  const fetched = await fetchSceneSource(ex);
  state.pristineExamples.set(ex.path, fetched);
  return fetched;
}

async function ensureWorkspaceFileLoaded(relPath) {
  if (state.workspaceFiles.has(relPath)) {
    const ex = EXAMPLES_BY_PATH.get(relPath);
    if (ex && !state.pristineExamples.has(relPath)) {
      ensurePristineExampleLoaded(ex)
        .then(() => {
          updateActivePathUi();
          renderWorkspaceTree();
        })
        .catch(() => {});
    }
    return state.workspaceFiles.get(relPath);
  }
  const ex = EXAMPLES_BY_PATH.get(relPath);
  if (!ex) return '';
  const text = await ensurePristineExampleLoaded(ex);
  if (!state.workspaceFiles.has(relPath)) {
    state.workspaceFiles.set(relPath, text);
    if (state.cmEditor && typeof state.cmEditor.syncVirtualFile === 'function') {
      state.cmEditor.syncVirtualFile(relPath, text);
    }
  }
  return state.workspaceFiles.get(relPath);
}

async function selectWorkspaceFile(relPath, fallbackToHello = false, revealPos = null) {
  flushPendingSave();
  resetOrbit();
  state.readOnlyView = null;
  state.activePath = relPath;
  state.lastEditablePath = relPath;
  storageSet(ACTIVE_PATH_STORAGE_KEY, relPath);
  updateActivePathUi();
  renderWorkspaceTree();
  try {
    const text = await ensureWorkspaceFileLoaded(relPath);
    if (!state.readOnlyView && state.activePath === relPath) {
      setEditorValue(text, true, relPath, false);
      updateActivePathUi();
      renderWorkspaceTree();
      if (revealPos && state.cmEditor && typeof state.cmEditor.revealPosition === 'function') {
        state.cmEditor.revealPosition(revealPos.line, revealPos.col);
      }
    }
  } catch (err) {
    if (!state.readOnlyView && state.activePath === relPath) {
      if (fallbackToHello && relPath !== 'examples/hello.ba') {
        await selectWorkspaceFile('examples/hello.ba', false);
      } else {
        output.textContent = String(err);
      }
    }
  }
}

async function navigateToSourceLocation(rawTarget, line1Based = 1, col1Based = 1) {
  const pos = { line: Math.max(1, line1Based | 0), col: Math.max(1, col1Based | 0) };
  if (state.maximizedPane === 'console' || state.maximizedPane === 'screen') {
    setMaximizedPane(null);
  }
  const raw = String(rawTarget || '').trim();
  if (!raw) return;
  if (raw.startsWith('babble-std://') || raw.startsWith('std/')) {
    openReadOnlyStdFile(raw, pos);
    return;
  }
  let rel = raw;
  if (rel.startsWith('file:///workspace/')) {
    rel = decodeURIComponent(rel.slice('file:///workspace/'.length));
  } else if (rel.startsWith('/workspace/')) {
    rel = rel.slice('/workspace/'.length);
  } else if (rel.startsWith('workspace/')) {
    rel = rel.slice('workspace/'.length);
  }
  rel = rel.replace(/^\/+/, '');
  if (RESERVED_SYSTEM_PATHS.has(rel)) {
    await openReadOnlySystemFile(rel, pos);
    return;
  }
  if (state.workspaceFiles.has(rel) || EXAMPLES_BY_PATH.has(rel)) {
    await selectWorkspaceFile(rel, false, pos);
  }
}

async function preloadRemainingPristineExamples() {
  for (const ex of EXAMPLE_LIST) {
    try {
      const pristine = await ensurePristineExampleLoaded(ex);
      if (!state.workspaceFiles.has(ex.path)) {
        state.workspaceFiles.set(ex.path, pristine);
        if (state.cmEditor && typeof state.cmEditor.syncVirtualFile === 'function') {
          state.cmEditor.syncVirtualFile(ex.path, pristine);
        }
      }
    } catch {
      // Optional scene file may be absent in minimal test fixtures
    }
  }
  updateActivePathUi();
  renderWorkspaceTree();
}

function openFileForm(mode, initialValue) {
  if (!fileForm || !fileNameInput) return;
  if (state.navCollapsed) {
    setNavCollapsed(false);
  }
  state.fileFormMode = mode;
  fileForm.hidden = false;
  if (fileFormError) {
    fileFormError.hidden = true;
    fileFormError.textContent = '';
  }
  fileNameInput.value = initialValue || '';
  if (typeof fileNameInput.focus === 'function') fileNameInput.focus();
  if (typeof fileNameInput.select === 'function') fileNameInput.select();
}

function closeFileForm() {
  state.fileFormMode = null;
  if (fileForm) fileForm.hidden = true;
  if (fileFormError) {
    fileFormError.hidden = true;
    fileFormError.textContent = '';
  }
}

function showFileFormError(msg) {
  if (!fileFormError) return;
  fileFormError.textContent = msg;
  fileFormError.hidden = false;
}

async function saveAndOpenCustomFile(targetPath, content) {
  flushPendingSave();
  state.workspaceFiles.set(targetPath, content);
  await idbPutWorkspaceFile(targetPath, content);
  if (state.cmEditor && typeof state.cmEditor.syncVirtualFile === 'function') {
    await state.cmEditor.syncVirtualFile(targetPath, content);
  }
  await selectWorkspaceFile(targetPath);
}

async function submitFileForm() {
  if (!state.fileFormMode || !fileNameInput) return;
  const check = normalizeUserVirtualPath(fileNameInput.value);
  if (!check.ok) {
    showFileFormError(check.error);
    return;
  }
  const targetPath = check.path;
  const mode = state.fileFormMode;

  if (mode.kind === 'create' || mode.kind === 'fork') {
    if (state.workspaceFiles.has(targetPath)) {
      showFileFormError('File "/workspace/' + targetPath + '" already exists.');
      return;
    }
    const content =
      mode.kind === 'fork' ? String(mode.content ?? '') : '# /workspace/' + targetPath + '\n\n';
    closeFileForm();
    await saveAndOpenCustomFile(targetPath, content);
    return;
  }

  if (mode.kind === 'rename') {
    const oldPath = mode.oldPath;
    if (targetPath === oldPath) {
      closeFileForm();
      return;
    }
    if (state.workspaceFiles.has(targetPath)) {
      showFileFormError('File "/workspace/' + targetPath + '" already exists.');
      return;
    }
    flushPendingSave();
    const content = state.workspaceFiles.get(oldPath) ?? '';
    state.workspaceFiles.delete(oldPath);
    state.workspaceFiles.set(targetPath, content);
    await idbDeleteWorkspaceFiles([oldPath]);
    await idbPutWorkspaceFile(targetPath, content);
    if (state.cmEditor) {
      if (typeof state.cmEditor.removeVirtualFile === 'function') {
        await state.cmEditor.removeVirtualFile(oldPath);
      }
      if (typeof state.cmEditor.syncVirtualFile === 'function') {
        await state.cmEditor.syncVirtualFile(targetPath, content);
      }
    }
    closeFileForm();
    if (!state.readOnlyView && state.activePath === oldPath) {
      await selectWorkspaceFile(targetPath);
    } else {
      if (state.lastEditablePath === oldPath) {
        state.lastEditablePath = targetPath;
      }
      updateActivePathUi();
      renderWorkspaceTree();
    }
  }
}

function openConfirmModal({ title, message, confirmLabel, onConfirm }) {
  if (!confirmModal) {
    onConfirm();
    return;
  }
  state.confirmAction = onConfirm;
  if (confirmTitle) confirmTitle.textContent = title;
  if (confirmMessage) confirmMessage.textContent = message;
  if (confirmOkBtn) confirmOkBtn.textContent = confirmLabel || 'Confirm';
  confirmModal.hidden = false;
  if (confirmOkBtn && typeof confirmOkBtn.focus === 'function') {
    confirmOkBtn.focus();
  }
}

function closeConfirmModal() {
  state.confirmAction = null;
  if (confirmModal) confirmModal.hidden = true;
}

function requestDeleteVirtualFile(relPath) {
  openConfirmModal({
    title: 'Delete Virtual File',
    message: 'Delete "/workspace/' + relPath + '" from IndexedDB? This cannot be undone.',
    confirmLabel: 'Delete',
    onConfirm: async () => {
      flushPendingSave();
      state.workspaceFiles.delete(relPath);
      await idbDeleteWorkspaceFiles([relPath]);
      if (state.cmEditor && typeof state.cmEditor.removeVirtualFile === 'function') {
        await state.cmEditor.removeVirtualFile(relPath);
      }
      if (!state.readOnlyView && state.activePath === relPath) {
        await selectWorkspaceFile(DEFAULT_EXAMPLE_PATH, true);
      } else {
        if (state.lastEditablePath === relPath) {
          state.lastEditablePath = DEFAULT_EXAMPLE_PATH;
        }
        updateActivePathUi();
        renderWorkspaceTree();
      }
    },
  });
}

function requestResetActiveExample(targetRelPath = state.activePath) {
  const ex = EXAMPLES_BY_PATH.get(targetRelPath);
  if (!ex) return;
  openConfirmModal({
    title: 'Reset Example',
    message:
      'Restore "/workspace/' +
      targetRelPath +
      '" to its pristine state? Other files in /workspace/ will not be affected.',
    confirmLabel: 'Reset Example',
    onConfirm: async () => {
      if (state.pendingSavePath === targetRelPath) {
        if (state.saveTimer !== null) {
          clearTimeout(state.saveTimer);
          state.saveTimer = null;
        }
        state.pendingSavePath = null;
      } else {
        flushPendingSave();
      }
      await idbDeleteWorkspaceFiles([targetRelPath]);
      const pristine = await ensurePristineExampleLoaded(ex);
      state.workspaceFiles.set(targetRelPath, pristine);
      if (state.cmEditor && typeof state.cmEditor.syncVirtualFile === 'function') {
        state.cmEditor.syncVirtualFile(targetRelPath, pristine);
      }
      if (!state.readOnlyView && state.activePath === targetRelPath) {
        setEditorValue(pristine, false, targetRelPath, false);
      }
      updateActivePathUi();
      renderWorkspaceTree();
      status.textContent = 'Restored /workspace/' + targetRelPath + ' to pristine state';
    },
  });
}

function requestResetAllExamples() {
  openConfirmModal({
    title: 'Reset All Examples',
    message:
      'Restore all examples in /workspace/examples/ to their pristine state? Your custom virtual files in /workspace/ will not be affected.',
    confirmLabel: 'Reset All',
    onConfirm: async () => {
      if (state.pendingSavePath && EXAMPLES_BY_PATH.has(state.pendingSavePath)) {
        if (state.saveTimer !== null) {
          clearTimeout(state.saveTimer);
          state.saveTimer = null;
        }
        state.pendingSavePath = null;
      } else {
        flushPendingSave();
      }
      const examplePaths = EXAMPLE_LIST.map((ex) => ex.path);
      await idbDeleteWorkspaceFiles(examplePaths);
      for (const ex of EXAMPLE_LIST) {
        if (state.pristineExamples.has(ex.path)) {
          const pristine = state.pristineExamples.get(ex.path);
          state.workspaceFiles.set(ex.path, pristine);
          if (state.cmEditor && typeof state.cmEditor.syncVirtualFile === 'function') {
            state.cmEditor.syncVirtualFile(ex.path, pristine);
          }
        } else {
          state.workspaceFiles.delete(ex.path);
        }
      }
      if (!state.readOnlyView && EXAMPLES_BY_PATH.has(state.activePath)) {
        const text = await ensureWorkspaceFileLoaded(state.activePath);
        setEditorValue(text, false, state.activePath, false);
      }
      updateActivePathUi();
      renderWorkspaceTree();
      status.textContent = 'Restored /workspace/examples/ to pristine state';
    },
  });
}

// --- Console / Explain Tabs, Permalink Sharing & Workspace Import / Export ---

function setConsoleTab(tab) {
  const next = tab === 'explain' && state.activeExplainCode ? 'explain' : 'console';
  state.activeConsoleTab = next;
  const onExplain = next === 'explain';
  if (output) output.hidden = onExplain;
  if (explainPane) explainPane.hidden = !onExplain;
  if (clearOutputBtn) clearOutputBtn.hidden = onExplain;
  if (consoleTabBtn) {
    if (consoleTabBtn.classList) {
      if (!onExplain) consoleTabBtn.classList.add('active');
      else consoleTabBtn.classList.remove('active');
    }
    if (typeof consoleTabBtn.setAttribute === 'function') {
      consoleTabBtn.setAttribute('aria-selected', onExplain ? 'false' : 'true');
    }
  }
  if (explainTabBtn) {
    if (explainTabBtn.classList) {
      if (onExplain) explainTabBtn.classList.add('active');
      else explainTabBtn.classList.remove('active');
    }
    if (typeof explainTabBtn.setAttribute === 'function') {
      explainTabBtn.setAttribute('aria-selected', onExplain ? 'true' : 'false');
    }
  }
}

function closeExplainTab() {
  state.activeExplainCode = null;
  if (explainTabGroup) explainTabGroup.hidden = true;
  if (explainPane) clearChildren(explainPane);
  setConsoleTab('console');
}

function resolveSiblingAssetUrl(baseUrl, assetName) {
  if (/^[a-z][a-z0-9+.-]*:/i.test(baseUrl)) {
    return new URL('./' + assetName, baseUrl).href;
  }
  const slash = baseUrl.lastIndexOf('/');
  return (slash >= 0 ? baseUrl.slice(0, slash + 1) : './') + assetName;
}

async function resolveExplainMarkdown(code) {
  if (state.explainDocs && state.explainDocs.has(code)) {
    return state.explainDocs.get(code);
  }
  if (state.cmEditor && state.cmEditor.bridge) {
    const res = await state.cmEditor.bridge.explain(code);
    if (res && typeof res.markdown === 'string' && res.markdown.trim()) {
      if (!state.explainDocs) state.explainDocs = new Map();
      state.explainDocs.set(code, res.markdown);
      return res.markdown;
    }
  }
  if (!state.explainDocs && state.lspBaseUrl) {
    try {
      const url = resolveSiblingAssetUrl(state.lspBaseUrl, 'explain-bundle.json');
      const resp = await fetch(url);
      if (resp.ok) {
        const bundle = await resp.json();
        state.explainDocs = new Map();
        if (bundle && typeof bundle === 'object') {
          for (const [k, v] of Object.entries(bundle)) {
            state.explainDocs.set(String(k).toUpperCase(), String(v));
          }
        }
      }
    } catch {
      // Offline or absent explain-bundle.json
    }
  }
  return state.explainDocs && state.explainDocs.has(code) ? state.explainDocs.get(code) : null;
}

async function copyTextToClipboard(text) {
  if (
    typeof navigator !== 'undefined' &&
    navigator.clipboard &&
    typeof navigator.clipboard.writeText === 'function'
  ) {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch {
      // Fall back below
    }
  }
  return false;
}

async function openExplainForCode(rawCode) {
  const code = String(rawCode || '').trim().toUpperCase();
  if (!/^[EW]\d{4}$/.test(code)) return;
  if (state.maximizedPane === 'editor' || state.maximizedPane === 'screen') {
    setMaximizedPane(null);
  }
  state.activeExplainCode = code;
  if (explainTabGroup) explainTabGroup.hidden = false;
  if (explainTabBtn) explainTabBtn.textContent = 'Explain ' + code;
  setConsoleTab('explain');

  const md = await resolveExplainMarkdown(code);
  if (state.activeExplainCode !== code) return;
  const content =
    md ||
    `# ${code}\n\nDetailed documentation for \`${code}\` is available via \`babble --explain ${code}\`.`;
  renderExplainDocument(document, explainPane, code, content, {
    onCopyCode: async (snippet, btn) => {
      const ok = await copyTextToClipboard(snippet);
      if (btn) {
        btn.textContent = ok ? 'Copied!' : 'Copy';
        setTimeout(() => {
          btn.textContent = 'Copy';
        }, 1200);
      }
    },
    onOpenInScratch: async (snippet, diagCode) => {
      const stem = 'explain_' + String(diagCode || 'sample').toLowerCase();
      let candidate = stem + '.ba';
      let idx = 2;
      while (state.workspaceFiles.has(candidate)) {
        candidate = stem + '_' + idx + '.ba';
        idx++;
      }
      await saveAndOpenCustomFile(candidate, snippet.trim() + '\n');
      status.textContent = 'Opened ' + diagCode + ' example in /workspace/' + candidate;
    },
    onClickCode: (nestedCode) => {
      openExplainForCode(nestedCode);
    },
  });
}

function buildShareableFilesSnapshot() {
  const map = new Map();
  for (const [relPath, content] of state.workspaceFiles.entries()) {
    if (RESERVED_SYSTEM_PATHS.has(relPath)) continue;
    if (!EXAMPLES_BY_PATH.has(relPath) || isExampleModified(relPath)) {
      map.set(relPath, content);
    }
  }
  return map;
}

async function handleShareClick() {
  flushPendingSave();
  const targetPath = state.readOnlyView ? state.lastEditablePath : state.activePath;
  const targetSource = state.readOnlyView
    ? (state.workspaceFiles.get(targetPath) ?? '')
    : editor.value;
  if (!state.readOnlyView && targetPath) {
    state.workspaceFiles.set(targetPath, targetSource);
  }
  const unmodifiedBuiltin = isBuiltInExample(targetPath) && !isExampleModified(targetPath);
  const hash = await encodeShareHash({
    activePath: targetPath,
    activeSource: targetSource,
    isUnmodifiedBuiltin: unmodifiedBuiltin,
    shareableFilesMap: buildShareableFilesSnapshot(),
  });
  const baseHref =
    window.location && typeof window.location.href === 'string'
      ? window.location.href.split('#')[0]
      : 'http://127.0.0.1:8000/playground.html';
  const shareUrl = baseHref + hash;
  if (
    hash.startsWith('#example=') &&
    typeof history !== 'undefined' &&
    history &&
    typeof history.replaceState === 'function'
  ) {
    try {
      history.replaceState(null, '', hash);
    } catch {
      // Ignore history restrictions under file:// URLs
    }
  }
  const copied = await copyTextToClipboard(shareUrl);
  const kindLabel = hash.startsWith('#ws=')
    ? 'multi-file workspace'
    : hash.startsWith('#example=')
      ? targetPath
      : 'script';
  status.textContent = copied
    ? 'Copied shareable link (' + kindLabel + ') to clipboard'
    : 'Share link ready: ' + shareUrl;
  return shareUrl;
}

function clearLocationHashQuietly() {
  if (typeof history !== 'undefined' && history && typeof history.replaceState === 'function') {
    try {
      const clean =
        (window.location.pathname || 'playground.html') + (window.location.search || '');
      history.replaceState(null, '', clean);
      return;
    } catch {
      // Fall back below
    }
  }
  if (window.location && typeof window.location === 'object') {
    window.location.hash = '';
  }
}

function allocateSharedVirtualPath(rawSuggestedPath, content) {
  const leaf = String(rawSuggestedPath || 'snippet.ba')
    .replace(/^.*\//, '')
    .replace(/[^A-Za-z0-9_.-]/g, '_')
    .replace(/\.ba$/, '') || 'snippet';
  const baseCandidate = 'shared/' + leaf + '.ba';
  if (!state.workspaceFiles.has(baseCandidate) || state.workspaceFiles.get(baseCandidate) === content) {
    return baseCandidate;
  }
  let idx = 2;
  for (;;) {
    const next = 'shared/' + leaf + '_' + idx + '.ba';
    if (!state.workspaceFiles.has(next) || state.workspaceFiles.get(next) === content) {
      return next;
    }
    idx++;
  }
}

function coerceSharedBundlePath(rawPath) {
  const check = normalizeUserVirtualPath(rawPath);
  if (check.ok) return check.path;
  const leaf = String(rawPath || 'snippet.ba')
    .replace(/^.*\//, '')
    .replace(/[^A-Za-z0-9_.-]/g, '_');
  const fallback = normalizeUserVirtualPath('shared/' + leaf);
  return fallback.ok ? fallback.path : 'shared/snippet.ba';
}

async function applyIncomingLocationHash() {
  const rawHash = window.location && typeof window.location.hash === 'string' ? window.location.hash : '';
  if (!rawHash || rawHash === '#') return false;
  let decoded;
  try {
    decoded = await decodeShareHash(rawHash);
  } catch (err) {
    status.textContent =
      'Invalid share link: ' + (err && err.message ? err.message : String(err));
    return false;
  }
  if (!decoded) return false;

  if (decoded.kind === 'example') {
    if (EXAMPLES_BY_PATH.has(decoded.path)) {
      await selectWorkspaceFile(decoded.path, false);
      return true;
    }
    return false;
  }

  if (decoded.kind === 'code') {
    clearLocationHashQuietly();
    const targetPath = allocateSharedVirtualPath(decoded.path, decoded.content);
    await saveAndOpenCustomFile(targetPath, decoded.content);
    status.textContent = 'Opened shared snippet in /workspace/' + targetPath;
    return true;
  }

  if (decoded.kind === 'ws') {
    clearLocationHashQuietly();
    const normalizedEntries = [];
    const mappedActiveCandidates = new Map();
    for (const [origPath, content] of decoded.files.entries()) {
      const targetPath = coerceSharedBundlePath(origPath);
      normalizedEntries.push([targetPath, content]);
      mappedActiveCandidates.set(origPath, targetPath);
    }
    const targetActive =
      mappedActiveCandidates.get(decoded.active) || normalizedEntries[0][0];
    const collisions = normalizedEntries
      .filter(([p, c]) => state.workspaceFiles.has(p) && state.workspaceFiles.get(p) !== c)
      .map(([p]) => p);

    const applyBundle = async () => {
      flushPendingSave();
      for (const [p, c] of normalizedEntries) {
        state.workspaceFiles.set(p, c);
        await idbPutWorkspaceFile(p, c);
        if (state.cmEditor && typeof state.cmEditor.syncVirtualFile === 'function') {
          await state.cmEditor.syncVirtualFile(p, c);
        }
      }
      await selectWorkspaceFile(targetActive, false);
      status.textContent =
        'Imported shared workspace (' + normalizedEntries.length + ' files)';
    };

    if (collisions.length > 0) {
      openConfirmModal({
        title: 'Import Shared Workspace',
        message:
          'Overwrite ' +
          collisions.length +
          ' existing file(s) in /workspace (' +
          collisions.slice(0, 3).join(', ') +
          (collisions.length > 3 ? ', ...' : '') +
          ') with the shared workspace?',
        confirmLabel: 'Overwrite & Open',
        onConfirm: applyBundle,
      });
    } else {
      await applyBundle();
    }
    return true;
  }
  return false;
}

async function handleImportedBaFiles(fileList) {
  if (!fileList || fileList.length === 0) return;
  const imported = [];
  for (const file of Array.from(fileList)) {
    if (!file || typeof file.text !== 'function') continue;
    const rawName = String(file.name || 'imported.ba');
    if (rawName.toLowerCase().endsWith('.wad')) {
      await handleUserWadFile(file);
      continue;
    }
    const text = await file.text();
    const check = normalizeUserVirtualPath(rawName);
    const targetPath = check.ok ? check.path : allocateSharedVirtualPath(rawName, text);
    state.workspaceFiles.set(targetPath, text);
    await idbPutWorkspaceFile(targetPath, text);
    if (state.cmEditor && typeof state.cmEditor.syncVirtualFile === 'function') {
      await state.cmEditor.syncVirtualFile(targetPath, text);
    }
    imported.push(targetPath);
  }
  if (imported.length > 0) {
    await selectWorkspaceFile(imported[imported.length - 1], false);
    status.textContent =
      imported.length === 1
        ? 'Imported /workspace/' + imported[0]
        : 'Imported ' + imported.length + ' files into /workspace';
  }
}

function handleExportWorkspaceZip() {
  flushPendingSave();
  const entries = buildShareableFilesSnapshot();
  if (entries.size === 0) {
    const active = state.readOnlyView ? state.lastEditablePath : state.activePath;
    entries.set(active, state.workspaceFiles.get(active) ?? editor.value);
  }
  const zipBytes = buildStoreZipBytes(entries.entries());
  if (downloadBytesFile(document, zipBytes, 'babble-workspace.zip', 'application/zip')) {
    status.textContent =
      'Exported babble-workspace.zip (' + entries.size + (entries.size === 1 ? ' file)' : ' files)');
  }
}

// --- Doom WAD IndexedDB, Audio & Controls ---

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
  for (let slot = 0; slot < 6; slot++) {
    const raw = storageGet('babble-doom-slot-' + slot);
    if (raw) {
      try {
        out[slot] = base64ToBytes(raw);
      } catch {
        // Ignore malformed save entry
      }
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
  updateActivePathUi();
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
  setScreenVisible(true);
  stopBtn.disabled = false;
  updateActivePathUi();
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
    setScreenVisible(true);
    canvas.classList.add('doom-canvas');
    updateActivePathUi();
    return;
  }
  startDoomInWorker(runId, wadName, bytes);
}

// --- Execution Worker & Raytracer Orbit ---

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
    if (type === 'stdout') {
      appendRollingStdout(document, state.rollingConsole, output, data.chunk);
      return;
    }
    if (type === 'begin') {
      const { width, height } = data;
      if (width > 0 && height > 0) {
        setCssVar(canvas, '--canvas-aspect', String(width / height));
      }
      if (canvas.width !== width || canvas.height !== height || !state.imageData) {
        canvas.width = width;
        canvas.height = height;
        canvas.style.width = Math.min(width * 2, 860) + 'px';
        state.imageData = ctx.createImageData(width, height);
      }
      setScreenVisible(true);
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
    const { stdout, warning, result, error, ms, doomPending, doomWadName } = data;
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
      appendRollingStdout(document, state.rollingConsole, output, stdout);
    }
    if (warning) {
      output.appendChild(
        buildLinkedDiagnosticElement(document, warning, 'warn-line', {
          onClickCode: openExplainForCode,
          onClickLocation: navigateToSourceLocation,
        }),
      );
    }
    if (error) {
      output.appendChild(
        buildLinkedDiagnosticElement(document, 'Error: ' + error, 'error-line', {
          onClickCode: openExplainForCode,
          onClickLocation: navigateToSourceLocation,
        }),
      );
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

let stdBundlePromise = null;

function loadStdBundleFromBase(lspBaseUrl) {
  if (!lspBaseUrl) return Promise.resolve();
  state.lspBaseUrl = lspBaseUrl;
  if (stdBundlePromise) return stdBundlePromise;
  stdBundlePromise = (async () => {
    try {
      const stdUrl = resolveSiblingAssetUrl(lspBaseUrl, 'std-bundle.json');
      const resp = await fetch(stdUrl);
      if (!resp.ok) return;
      const bundle = await resp.json();
      if (bundle && typeof bundle === 'object') {
        for (const [k, v] of Object.entries(bundle)) {
          state.stdModules.set(String(k), String(v));
        }
        renderWorkspaceTree();
      }
    } catch {
      // Optional std-bundle.json absent in minimal test fixtures
    }
  })();
  return stdBundlePromise;
}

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

function buildWorkerModules() {
  const merged = {};
  for (const [k, v] of state.stdModules.entries()) {
    if (k.endsWith('.ba') && !k.endsWith('.jvm.ba')) {
      merged[k] = v;
      merged[k.slice(0, -3)] = v;
    }
  }
  for (const [k, v] of state.workspaceFiles.entries()) {
    merged[k] = v;
  }
  for (const [k, v] of Object.entries(state.guestModules)) {
    merged[k] = v;
  }
  return merged;
}

function runCode() {
  if (!state.mjsUrl || !state.wasmBytes) return;
  if (state.activeRunId || state.doomActive || state.doomPendingWad || state.doomRunId) {
    stopRun(null);
  }
  const isRo = Boolean(state.readOnlyView);
  const runPath = isRo ? state.lastEditablePath : state.activePath;
  let currentSource;
  if (isRo) {
    currentSource = state.workspaceFiles.get(runPath) ?? '';
  } else {
    currentSource = editor.value;
    if (runPath) {
      state.workspaceFiles.set(runPath, currentSource);
    }
    if (state.cmEditor) {
      state.cmEditor.setDoc(currentSource);
    }
  }
  flushPendingSave();

  setConsoleTab('console');
  resetRollingConsole(state.rollingConsole, output);
  setScreenVisible(false);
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
    modules: buildWorkerModules(),
    source: currentSource,
    sourcePath: runPath,
    yaw: state.orbitYaw,
    pitch: state.orbitPitch,
    zoom: state.zoomScale,
  });
}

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
  bindSplitter(splitterLeft, {
    axis: 'x',
    captureBase: captureColMetrics,
    onDelta: resizeLeftSplitter,
    onReset: () => applyColWeights(1, 2, 3, true),
  });
  bindSplitter(splitterRight, {
    axis: 'x',
    captureBase: captureColMetrics,
    onDelta: resizeRightSplitter,
    onReset: () => applyColWeights(1, 2, 3, true),
  });
  bindSplitter(splitterConsole, {
    axis: 'y',
    captureBase: captureRowMetrics,
    onDelta: resizeConsoleSplitter,
    onReset: () => applyRowWeights(1, 1.35, true),
  });

  if (shareBtn) {
    shareBtn.addEventListener('click', () => {
      handleShareClick().catch((err) => {
        status.textContent = 'Share error: ' + (err && err.message ? err.message : String(err));
      });
    });
  }

  if (collapseNavBtn) {
    collapseNavBtn.addEventListener('click', () => setNavCollapsed(true));
  }
  if (expandNavBtn) {
    expandNavBtn.addEventListener('click', () => setNavCollapsed(false));
  }
  if (examplesToggleBtn) {
    examplesToggleBtn.addEventListener('click', () => {
      state.examplesExpanded = !state.examplesExpanded;
      renderWorkspaceTree();
    });
  }
  if (systemToggleBtn) {
    systemToggleBtn.addEventListener('click', () => {
      state.systemExpanded = !state.systemExpanded;
      renderWorkspaceTree();
    });
  }
  if (stdToggleBtn) {
    stdToggleBtn.addEventListener('click', () => {
      state.stdExpanded = !state.stdExpanded;
      renderWorkspaceTree();
    });
  }
  if (newFileBtn) {
    newFileBtn.addEventListener('click', () => {
      openFileForm({ kind: 'create' }, suggestNewFileName());
    });
  }
  if (importFileBtn && importFileInput) {
    importFileBtn.addEventListener('click', () => importFileInput.click());
    importFileInput.addEventListener('change', () => {
      const files = importFileInput.files;
      if (files && files.length > 0) {
        const copy = Array.from(files);
        importFileInput.value = '';
        handleImportedBaFiles(copy).catch((err) => {
          status.textContent = 'Import error: ' + (err && err.message ? err.message : String(err));
        });
      }
    });
  }
  if (exportZipBtn) {
    exportZipBtn.addEventListener('click', () => {
      handleExportWorkspaceZip();
    });
  }
  if (navPanel) {
    navPanel.addEventListener('dragover', (e) => {
      if (e && typeof e.preventDefault === 'function') e.preventDefault();
      if (navPanel.classList) navPanel.classList.add('drop-target-active');
    });
    navPanel.addEventListener('dragleave', () => {
      if (navPanel.classList) navPanel.classList.remove('drop-target-active');
    });
    navPanel.addEventListener('drop', (e) => {
      if (e && typeof e.preventDefault === 'function') e.preventDefault();
      if (navPanel.classList) navPanel.classList.remove('drop-target-active');
      const files = e && e.dataTransfer && e.dataTransfer.files;
      if (files && files.length > 0) {
        handleImportedBaFiles(files).catch((err) => {
          status.textContent = 'Import error: ' + (err && err.message ? err.message : String(err));
        });
      }
    });
  }
  if (fileFormOkBtn) {
    fileFormOkBtn.addEventListener('click', () => {
      submitFileForm();
    });
  }
  if (fileFormCancelBtn) {
    fileFormCancelBtn.addEventListener('click', closeFileForm);
  }
  if (fileNameInput) {
    fileNameInput.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        if (typeof e.preventDefault === 'function') e.preventDefault();
        submitFileForm();
      } else if (e.key === 'Escape') {
        if (typeof e.preventDefault === 'function') e.preventDefault();
        closeFileForm();
      }
    });
  }

  if (resetBtn) {
    resetBtn.addEventListener('click', () => requestResetActiveExample(state.activePath));
  }
  if (resetAllExamplesBtn) {
    resetAllExamplesBtn.addEventListener('click', requestResetAllExamples);
  }
  if (readOnlyBackBtn) {
    readOnlyBackBtn.addEventListener('click', () => {
      selectWorkspaceFile(state.lastEditablePath, true);
    });
  }
  if (readOnlyForkBtn) {
    readOnlyForkBtn.addEventListener('click', () => {
      if (!state.readOnlyView) return;
      openFileForm(
        { kind: 'fork', content: state.readOnlyView.source },
        suggestForkFileName(state.readOnlyView.key),
      );
    });
  }
  if (consoleTabBtn) {
    consoleTabBtn.addEventListener('click', () => setConsoleTab('console'));
  }
  if (explainTabBtn) {
    explainTabBtn.addEventListener('click', () => setConsoleTab('explain'));
  }
  if (explainTabCloseBtn) {
    explainTabCloseBtn.addEventListener('click', closeExplainTab);
  }
  if (clearOutputBtn) {
    clearOutputBtn.addEventListener('click', () => {
      resetRollingConsole(state.rollingConsole, output);
    });
  }
  if (savePngBtn) {
    savePngBtn.addEventListener('click', () => {
      const target = state.readOnlyView ? state.lastEditablePath : state.activePath;
      const stem =
        String(target || 'babble_screen')
          .replace(/^.*\//, '')
          .replace(/\.ba$/, '') || 'babble_screen';
      downloadCanvasPng(document, canvas, stem + '.png').then((ok) => {
        if (ok) {
          status.textContent = 'Saved ' + stem + '.png';
        }
      });
    });
  }
  if (maximizeEditorBtn) {
    maximizeEditorBtn.addEventListener('click', () => toggleMaximizedPane('editor'));
  }
  if (maximizeConsoleBtn) {
    maximizeConsoleBtn.addEventListener('click', () => toggleMaximizedPane('console'));
  }
  if (maximizeScreenBtn) {
    maximizeScreenBtn.addEventListener('click', () => toggleMaximizedPane('screen'));
  }
  if (fullscreenScreenBtn) {
    const fsExplicitlyDisabled =
      document.fullscreenEnabled === false && document.webkitFullscreenEnabled !== true;
    if (fsExplicitlyDisabled) {
      fullscreenScreenBtn.hidden = true;
    }
    fullscreenScreenBtn.addEventListener('click', toggleScreenFullscreen);
  }

  if (confirmOkBtn) {
    confirmOkBtn.addEventListener('click', () => {
      const fn = state.confirmAction;
      closeConfirmModal();
      if (fn) fn();
    });
  }
  if (confirmCancelBtn) {
    confirmCancelBtn.addEventListener('click', closeConfirmModal);
  }
  if (confirmModal) {
    confirmModal.addEventListener('click', (e) => {
      if (e && e.target === confirmModal) {
        closeConfirmModal();
      }
    });
  }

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
    if (!isDoomSelected() && !state.doomActive && !state.doomPendingWad) return;
    e.preventDefault();
  });
  canvas.addEventListener('drop', (e) => {
    if (!isDoomSelected() && !state.doomActive && !state.doomPendingWad) return;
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
    editor.addEventListener('input', () => {
      if (!state.readOnlyView && state.activePath) {
        scheduleWorkspaceSave(state.activePath, editor.value);
      }
    });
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
    document.addEventListener('fullscreenchange', () => {
      updateFullscreenButton();
      if (
        state.doomActive &&
        getFullscreenElement() === canvas &&
        typeof canvas.focus === 'function'
      ) {
        canvas.focus();
      }
    });
    document.addEventListener('webkitfullscreenchange', updateFullscreenButton);
  }

  if (typeof window.addEventListener === 'function') {
    window.addEventListener('blur', releaseDoomInputs);
    window.addEventListener('hashchange', () => {
      applyIncomingLocationHash().catch(() => {});
    });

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
      if (confirmModal && !confirmModal.hidden) {
        if (e.key === 'Escape') {
          if (typeof e.preventDefault === 'function') e.preventDefault();
          closeConfirmModal();
        }
        return;
      }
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
      if (confirmModal && !confirmModal.hidden) return;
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

async function initWorkspace() {
  for (const ex of EXAMPLE_LIST) {
    if (typeof ex.source === 'string') {
      state.pristineExamples.set(ex.path, ex.source);
      state.workspaceFiles.set(ex.path, ex.source);
    }
  }
  const saved = await idbLoadAllWorkspaceFiles();
  for (const [relPath, content] of saved.entries()) {
    if (!RESERVED_SYSTEM_PATHS.has(relPath)) {
      state.workspaceFiles.set(relPath, content);
    }
  }
  const handledByHash = await applyIncomingLocationHash();
  if (!handledByHash) {
    const remembered = storageGet(ACTIVE_PATH_STORAGE_KEY);
    const initialPath =
      remembered && (state.workspaceFiles.has(remembered) || EXAMPLES_BY_PATH.has(remembered))
        ? remembered
        : DEFAULT_EXAMPLE_PATH;
    await selectWorkspaceFile(initialPath, true);
  }
  preloadRemainingPristineExamples();
}

async function init() {
  restoreSavedLayoutWeights();
  if (storageGet(NAV_COLLAPSED_STORAGE_KEY) === '1') {
    setNavCollapsed(true);
  }
  state.inlayHintsEnabled = storageGet(INLAY_HINTS_STORAGE_KEY) !== '0';
  wireEvents();
  renderWorkspaceTree();

  const workspaceReady = initWorkspace();

  // Mount self-hosted CodeMirror 6 + WasmGC babble-lsp asynchronously in real browsers.
  if (typeof HTMLElement !== 'undefined' && editor instanceof HTMLElement) {
    import('./lsp-client.js')
      .then(async ({ mountPlaygroundEditor }) => {
        await workspaceReady;
        return mountPlaygroundEditor({
          editor,
          formatBtn,
          inlayHintsBtn,
          initialInlayHints: state.inlayHintsEnabled,
          onRun: runCode,
          onDocChanged: (text) => {
            if (!state.readOnlyView && state.activePath) {
              scheduleWorkspaceSave(state.activePath, text);
            }
          },
          onExplain: (code) => {
            openExplainForCode(code);
          },
          onNavigateLocation: (uri, lspStartPos) =>
            navigateToSourceLocation(
              uri,
              (lspStartPos?.line ?? 0) + 1,
              (lspStartPos?.character ?? 0) + 1,
            ),
          onInlayHintsToggled: (enabled) => {
            state.inlayHintsEnabled = Boolean(enabled);
            storageSet(INLAY_HINTS_STORAGE_KEY, state.inlayHintsEnabled ? '1' : '0');
          },
          getWorkspaceSnapshot: () => ({
            activePath: state.readOnlyView ? state.readOnlyView.lspUri : state.activePath,
            files: Object.fromEntries(state.workspaceFiles),
          }),
        });
      })
      .then((cmEd) => {
        if (cmEd) {
          state.cmEditor = cmEd;
          if (cmEd.workerUrl) {
            loadStdBundleFromBase(cmEd.workerUrl);
          }
          if (typeof cmEd.openFile === 'function') {
            if (state.readOnlyView) {
              cmEd.openFile(state.readOnlyView.lspUri, editor.value, true);
            } else {
              cmEd.openFile(state.activePath, editor.value, false);
            }
          } else if (editor.value) {
            cmEd.setDoc(editor.value);
          }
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
    const extraLoads = [loadLinkedModules(), workspaceReady];
    if (bb.mjsUrl && bb.mjsUrl.includes('/target/babblebabble-playground.mjs')) {
      extraLoads.push(loadStdBundleFromBase('./target/lsp/babble-lsp-worker.mjs'));
    }
    await Promise.all(extraLoads);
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
    await workspaceReady;
    status.textContent = 'Build the Wasm playground first (see examples/babblebabble/README.md)';
    output.textContent = String(err);
  }
}

init();
