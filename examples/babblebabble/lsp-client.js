// Progressive CodeMirror 6 + WasmGC babble-lsp integration for the babblebabble playground (BIP086-D10).
// Self-hosted (./vendor/cm6.mjs, MIT) and strict-CSP compliant (zero CDN, zero eval, zero innerHTML).
// In mocked-DOM Node tests, degrades gracefully to the underlying <textarea id="editor">.

// Kept in sync with babble-syntax/src/main/babble/babble/syntax/token.ba (enforced by PlaygroundKeywordDriftTestCase).
const BABBLE_KEYWORDS = new Set([
  "def", "var", "fn", "class", "record", "interface", "enum", "type", "overload", "init",
  "axiom", "export", "private", "static", "extends", "implements", "of", "where", "calling",
  "if", "then", "else", "match", "case", "while", "for", "in", "do",
  "try", "catch", "finally", "return", "break", "continue", "throw", "recurse",
  "parallel", "forever", "literally", "otherwise", "and", "or", "not", "is", "as",
]);

const BABBLE_MODIFIERS = new Set([
  "pure", "const", "mut", "unique", "borrowed", "shared",
  "io", "volatile", "nothrow", "threadsafe", "idempotent",
  "commutative", "associative", "monotone", "injective",
  "Send", "Sync",
]);

const BABBLE_TYPES = new Set([
  "void", "bool", "byte", "short", "char", "int", "long", "float16", "bfloat16",
  "float", "double", "string", "any", "never", "exception",
  "list", "set", "sortedset", "map", "sortedmap", "entry", "array", "slice", "range", "tuple", "tensor",
]);

const BABBLE_ATOMS = new Set(["true", "false", "null", "this", "super"]);
const BABBLE_BUILTINS = new Set(["print", "println", "import", "freeze", "move", "assert", "same", "classof"]);

function createBabbleStreamMode() {
  return {
    startState() {
      return { commentDepth: 0, inTripleStr: false };
    },
    token(stream, state) {
      if (state.commentDepth > 0) {
        while (!stream.eol()) {
          if (stream.match("#(")) {
            state.commentDepth++;
          } else if (stream.match("#)")) {
            state.commentDepth--;
            if (state.commentDepth === 0) break;
          } else {
            stream.next();
          }
        }
        return "blockComment";
      }
      if (state.inTripleStr) {
        while (!stream.eol()) {
          if (stream.match('"""')) {
            state.inTripleStr = false;
            break;
          }
          stream.next();
        }
        return "string";
      }
      if (stream.eatSpace()) return null;
      if (stream.match("#(")) {
        state.commentDepth = 1;
        return "blockComment";
      }
      if (stream.peek() === "#") {
        stream.skipToEnd();
        return "lineComment";
      }
      if (stream.match('r"""') || stream.match('"""')) {
        state.inTripleStr = true;
        return "string";
      }
      if (stream.match('r"')) {
        while (!stream.eol() && stream.next() !== '"') {}
        return "string";
      }
      if (stream.peek() === '"') {
        stream.next();
        let esc = false;
        while (!stream.eol()) {
          const ch = stream.next();
          if (esc) { esc = false; continue; }
          if (ch === "\\") { esc = true; continue; }
          if (ch === '"') break;
        }
        return "string";
      }
      if (stream.peek() === "'") {
        stream.next();
        let esc = false;
        while (!stream.eol()) {
          const ch = stream.next();
          if (esc) { esc = false; continue; }
          if (ch === "\\") { esc = true; continue; }
          if (ch === "'") break;
        }
        return "string";
      }
      if (stream.match(/^0[xX][0-9a-fA-F_]+[lL]?/) ||
          stream.match(/^0[bB][01_]+[lL]?/) ||
          stream.match(/^0[oO][0-7_]+[lL]?/) ||
          stream.match(/^[0-9][0-9_]*(\.[0-9_]+)?([eE][+-]?[0-9_]+)?(bf16|f16|[fFdDlL])?/)) {
        return "number";
      }
      if (stream.match(/^[A-Za-z_][A-Za-z0-9_]*/)) {
        const w = stream.current();
        if (BABBLE_KEYWORDS.has(w)) return "keyword";
        if (BABBLE_MODIFIERS.has(w)) return "modifier";
        if (BABBLE_TYPES.has(w)) return "typeName";
        if (BABBLE_ATOMS.has(w)) return "atom";
        if (BABBLE_BUILTINS.has(w)) return "variableName.standard";
        if (/^[A-Z]/.test(w)) return "typeName";
        return "variableName";
      }
      if (stream.match(/^(->|\.\.<|\.\.\.|\.\.|\?\.|==|!=|<=|>=|\/\/|<<|>>>|>>|[+\-*/%&|^~<>!=?])/)) {
        return "operator";
      }
      stream.next();
      return null;
    },
  };
}

function lspPosToOffset(doc, pos) {
  const lineNum = Math.max(1, Math.min(doc.lines, (pos?.line ?? 0) + 1));
  const line = doc.line(lineNum);
  const ch = Math.max(0, Math.min(line.length, pos?.character ?? 0));
  return line.from + ch;
}

function offsetToLspPos(doc, offset) {
  const clamped = Math.max(0, Math.min(doc.length, offset));
  const line = doc.lineAt(clamped);
  return { line: line.number - 1, character: clamped - line.from };
}

function cleanRelPath(relPath) {
  return String(relPath || "playground.ba").replace(/^\/+/, "");
}

function toDocUri(pathOrUri) {
  const s = String(pathOrUri || "playground.ba");
  if (s.startsWith("babble-std://") || s.startsWith("file://")) {
    return s;
  }
  return "file:///workspace/" + cleanRelPath(s);
}

class PlaygroundLspBridge {
  constructor(workerUrl, onDiagnostics) {
    this.workerUrl = workerUrl;
    this.worker = new Worker(workerUrl, { type: "module" });
    this.onDiagnostics = onDiagnostics;
    this.nextId = 1;
    this.pending = new Map();
    this.controlPending = new Map();
    this.relPath = "examples/weekend_cover.ba";
    this.docUri = "file:///workspace/" + this.relPath;
    this.docVersion = 0;
    this.initialized = false;

    this.worker.addEventListener("message", (event) => {
      const msg = event.data;
      if (!msg || typeof msg !== "object") return;
      if (msg.__babbleLspControlReply !== undefined) {
        const cb = this.controlPending.get(msg.__babbleLspControlReply);
        if (cb) {
          this.controlPending.delete(msg.__babbleLspControlReply);
          cb(msg);
        }
        return;
      }
      if (msg.id !== undefined && this.pending.has(msg.id)) {
        const cb = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        cb(msg);
        return;
      }
      if (msg.method === "textDocument/publishDiagnostics" && msg.params) {
        if (msg.params.uri === this.docUri && this.onDiagnostics) {
          this.onDiagnostics(msg.params.diagnostics || [], this.docUri, this.docVersion);
        }
      }
    });
  }

  sendRequest(method, params) {
    const id = this.nextId++;
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        if (this.pending.delete(id)) resolve(null);
      }, 4000);
      this.pending.set(id, (msg) => {
        clearTimeout(timer);
        resolve(msg.result ?? null);
      });
      this.worker.postMessage({ jsonrpc: "2.0", id, method, params });
    });
  }

  sendNotification(method, params) {
    this.worker.postMessage({ jsonrpc: "2.0", method, params });
  }

  sendControl(kind, payload = {}) {
    const reqId = this.nextId++;
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        if (this.controlPending.delete(reqId)) resolve({ ok: false });
      }, 4000);
      this.controlPending.set(reqId, (msg) => {
        clearTimeout(timer);
        resolve(msg);
      });
      this.worker.postMessage({ __babbleLspControl: kind, __reqId: reqId, ...payload });
    });
  }

  async initialize(initialPathOrUri, initialText, workspaceFiles) {
    await this.sendRequest("initialize", {
      processId: null,
      rootUri: "file:///workspace",
      capabilities: {},
    });
    this.sendNotification("initialized", {});
    if (workspaceFiles && typeof workspaceFiles === "object") {
      for (const [rel, content] of Object.entries(workspaceFiles)) {
        await this.setVirtualFile("/workspace/" + cleanRelPath(rel), String(content));
      }
    }
    this.docUri = toDocUri(initialPathOrUri);
    this.relPath = this.docUri.startsWith("babble-std://")
      ? this.docUri.slice("babble-std://".length)
      : cleanRelPath(initialPathOrUri);
    if (!this.docUri.startsWith("babble-std://")) {
      await this.setVirtualFile("/workspace/" + this.relPath, initialText);
    }
    this.initialized = true;
    this.docVersion = 1;
    this.sendNotification("textDocument/didOpen", {
      textDocument: {
        uri: this.docUri,
        languageId: "babble",
        version: this.docVersion,
        text: initialText,
      },
    });
  }

  openDocument(pathOrUri, text) {
    const nextUri = toDocUri(pathOrUri);
    const nextRel = nextUri.startsWith("babble-std://")
      ? nextUri.slice("babble-std://".length)
      : cleanRelPath(pathOrUri);
    if (!this.initialized) {
      this.relPath = nextRel;
      this.docUri = nextUri;
      return;
    }
    if (!nextUri.startsWith("babble-std://")) {
      this.setVirtualFile("/workspace/" + nextRel, text);
    }
    if (nextUri !== this.docUri) {
      this.sendNotification("textDocument/didClose", {
        textDocument: { uri: this.docUri },
      });
      this.relPath = nextRel;
      this.docUri = nextUri;
      this.docVersion = 1;
      this.sendNotification("textDocument/didOpen", {
        textDocument: {
          uri: this.docUri,
          languageId: "babble",
          version: this.docVersion,
          text,
        },
      });
    } else {
      this.updateDocument(text);
    }
  }

  updateDocument(text) {
    if (!this.initialized) return;
    if (!this.docUri.startsWith("babble-std://")) {
      this.setVirtualFile("/workspace/" + this.relPath, text);
    }
    this.docVersion += 1;
    this.sendNotification("textDocument/didChange", {
      textDocument: { uri: this.docUri, version: this.docVersion },
      contentChanges: [{ text }],
    });
  }

  async hover(line, character) {
    if (!this.initialized) return null;
    return this.sendRequest("textDocument/hover", {
      textDocument: { uri: this.docUri },
      position: { line, character },
    });
  }

  async complete(line, character) {
    if (!this.initialized) return null;
    return this.sendRequest("textDocument/completion", {
      textDocument: { uri: this.docUri },
      position: { line, character },
    });
  }

  async definition(line, character) {
    if (!this.initialized) return null;
    return this.sendRequest("textDocument/definition", {
      textDocument: { uri: this.docUri },
      position: { line, character },
    });
  }

  async signatureHelp(line, character) {
    if (!this.initialized) return null;
    return this.sendRequest("textDocument/signatureHelp", {
      textDocument: { uri: this.docUri },
      position: { line, character },
    });
  }

  async semanticTokens() {
    if (!this.initialized) return null;
    return this.sendRequest("textDocument/semanticTokens/full", {
      textDocument: { uri: this.docUri },
    });
  }

  async inlayHints(startLine, endLine) {
    if (!this.initialized) return null;
    return this.sendRequest("textDocument/inlayHint", {
      textDocument: { uri: this.docUri },
      range: {
        start: { line: Math.max(0, startLine | 0), character: 0 },
        end: { line: Math.max(0, endLine | 0), character: 0 },
      },
    });
  }

  async codeActions(range, diagnostics) {
    if (!this.initialized) return null;
    return this.sendRequest("textDocument/codeAction", {
      textDocument: { uri: this.docUri },
      range,
      context: { diagnostics: diagnostics || [] },
    });
  }

  async explain(code) {
    if (!this.initialized || !code) return null;
    return this.sendRequest("babble/explain", { code: String(code) });
  }

  async collectImports(pathOrUri, transitive = true) {
    if (!this.initialized) return null;
    const uri = pathOrUri ? toDocUri(pathOrUri) : this.docUri;
    return this.sendRequest("babble/collectImports", {
      uri,
      transitive: transitive !== false,
    });
  }

  async format() {
    if (!this.initialized) return null;
    const edits = await this.sendRequest("textDocument/formatting", {
      textDocument: { uri: this.docUri },
      options: { tabSize: 4, insertSpaces: true },
    });
    if (Array.isArray(edits) && edits.length > 0 && typeof edits[0]?.newText === "string") {
      return edits[0].newText;
    }
    return null;
  }

  async setVirtualFile(filePath, content) {
    await this.sendControl("setVirtualFile", { path: filePath, content });
  }
}

async function resolveLspWorkerUrl() {
  const candidates = ["./lsp/babble-lsp-worker.mjs", "./target/lsp/babble-lsp-worker.mjs"];
  for (const rel of candidates) {
    try {
      const url = new URL(rel, window.location.href);
      const resp = await fetch(url, { method: "HEAD" });
      if (resp.ok) return url.href;
    } catch {
      // Try next candidate
    }
  }
  return null;
}

function createInlayHintWidget(labelText) {
  return {
    label: labelText,
    estimatedHeight: -1,
    lineBreaks: 0,
    toDOM() {
      const span = document.createElement("span");
      span.className = "cm-babble-inlay-hint";
      span.textContent = labelText;
      return span;
    },
    eq(other) {
      return Boolean(other && other.label === labelText);
    },
    compare(other) {
      return this.eq(other);
    },
    updateDOM() {
      return false;
    },
    coordsAt() {
      return null;
    },
    ignoreEvent() {
      return true;
    },
    destroy() {},
  };
}

function diagKey(d) {
  const s = d?.range?.start;
  const e = d?.range?.end;
  return `${d?.code ?? ""}:${s?.line ?? 0}:${s?.character ?? 0}:${e?.line ?? 0}:${e?.character ?? 0}`;
}

export async function mountPlaygroundEditor({
  editor,
  formatBtn,
  inlayHintsBtn,
  initialInlayHints = true,
  onRun,
  onDocChanged,
  onExplain,
  onNavigateLocation,
  onInlayHintsToggled,
  getWorkspaceSnapshot,
}) {
  // Progressive enhancement guard: skip CodeMirror 6 in mocked-DOM Node tests.
  if (
    typeof window === "undefined" ||
    typeof document === "undefined" ||
    typeof HTMLElement === "undefined" ||
    !(editor instanceof HTMLElement)
  ) {
    return null;
  }

  let cm;
  try {
    cm = await import("./vendor/cm6.mjs");
  } catch {
    return null;
  }

  const host = document.getElementById("cm-host");
  if (!host) return null;

  let bridge = null;
  let syncingFromTextarea = false;
  let changeTimer = null;
  let sigTimer = null;
  let isReadOnly = false;
  let inlayHintsEnabled = Boolean(initialInlayHints);

  const readOnlyCompartment = new cm.Compartment();

  // Floating non-overlapping signature-help pill inside .editor-pane
  const sigTipEl = document.createElement("div");
  sigTipEl.className = "cm-babble-sig-tip";
  sigTipEl.hidden = true;
  if (host.parentElement) {
    host.parentElement.appendChild(sigTipEl);
  }

  const hideSignatureTip = () => {
    if (sigTimer !== null) {
      clearTimeout(sigTimer);
      sigTimer = null;
    }
    sigTipEl.hidden = true;
  };

  const renderSignatureTip = (view, pos, sigRes) => {
    const sigs = sigRes?.signatures;
    if (!Array.isArray(sigs) || sigs.length === 0) {
      sigTipEl.hidden = true;
      return;
    }
    const activeSigIdx = Math.max(0, Math.min(sigs.length - 1, sigRes.activeSignature ?? 0));
    const sig = sigs[activeSigIdx];
    const fullLabel = String(sig?.label ?? "");
    if (!fullLabel) {
      sigTipEl.hidden = true;
      return;
    }
    const params = Array.isArray(sig.parameters) ? sig.parameters : [];
    const activeParamIdx = Math.max(0, Math.min(params.length - 1, sigRes.activeParameter ?? 0));
    const activeParamLabel =
      params[activeParamIdx]?.label !== undefined ? String(params[activeParamIdx].label) : "";

    sigTipEl.replaceChildren();
    const headerLine = document.createElement("div");
    headerLine.className = "cm-sig-label";
    const matchIdx = activeParamLabel ? fullLabel.indexOf(activeParamLabel) : -1;
    if (matchIdx >= 0 && activeParamLabel.length > 0) {
      headerLine.appendChild(document.createTextNode(fullLabel.slice(0, matchIdx)));
      const strong = document.createElement("strong");
      strong.className = "cm-sig-active-param";
      strong.textContent = activeParamLabel;
      headerLine.appendChild(strong);
      headerLine.appendChild(
        document.createTextNode(fullLabel.slice(matchIdx + activeParamLabel.length))
      );
    } else {
      headerLine.textContent = fullLabel;
    }
    sigTipEl.appendChild(headerLine);

    if (sig.documentation) {
      const docLine = document.createElement("div");
      docLine.className = "cm-sig-doc";
      docLine.textContent = String(sig.documentation).split("\n")[0];
      sigTipEl.appendChild(docLine);
    }

    const coords = view.coordsAtPos(pos);
    const paneRect = (host.parentElement || host).getBoundingClientRect();
    if (coords && paneRect.width > 0) {
      const relTop = coords.top - paneRect.top;
      const relLeft = Math.max(12, Math.min(paneRect.width - 260, coords.left - paneRect.left));
      sigTipEl.style.setProperty("--sig-left", `${Math.round(relLeft)}px`);
      if (relTop < 44) {
        sigTipEl.classList.add("sig-below");
        sigTipEl.style.setProperty("--sig-top", `${Math.round(coords.bottom - paneRect.top + 6)}px`);
      } else {
        sigTipEl.classList.remove("sig-below");
        sigTipEl.style.setProperty("--sig-bottom", `${Math.round(paneRect.height - relTop + 6)}px`);
      }
    }
    sigTipEl.hidden = false;
  };

  const scheduleSignatureHelp = (view, immediate = false) => {
    if (!bridge || !bridge.initialized) return;
    if (sigTimer !== null) {
      clearTimeout(sigTimer);
      sigTimer = null;
    }
    const delay = immediate ? 15 : 80;
    sigTimer = setTimeout(async () => {
      sigTimer = null;
      if (!bridge || !bridge.initialized) return;
      const head = view.state.selection.main.head;
      const lspPos = offsetToLspPos(view.state.doc, head);
      const res = await bridge.signatureHelp(lspPos.line, lspPos.character);
      if (view.state.selection.main.head !== head) return;
      renderSignatureTip(view, head, res);
    }, delay);
  };

  const babbleHighlight = cm.HighlightStyle.define([
    { tag: cm.tags.keyword, color: "#ff7b72" },
    { tag: cm.tags.modifier, color: "#d2a8ff" },
    { tag: cm.tags.typeName, color: "#79c0ff" },
    { tag: cm.tags.standard(cm.tags.variableName), color: "#d2a8ff" },
    { tag: cm.tags.atom, color: "#79c0ff" },
    { tag: cm.tags.number, color: "#79c0ff" },
    { tag: cm.tags.string, color: "#a5d6ff" },
    { tag: [cm.tags.lineComment, cm.tags.blockComment], color: "#8b949e", fontStyle: "italic" },
    { tag: cm.tags.operator, color: "#c9d1d9" },
  ]);

  const darkTheme = cm.EditorView.theme(
    {
      "&": {
        backgroundColor: "#171b24",
        color: "#e6edf3",
        border: "1px solid #2a3142",
        borderRadius: "10px",
        fontSize: "0.92rem",
        height: "100%",
      },
      ".cm-scroller": {
        fontFamily: "ui-monospace, SFMono-Regular, Menlo, Consolas, monospace",
        lineHeight: "1.45",
        overflow: "auto",
      },
      ".cm-gutters": {
        backgroundColor: "#12161f",
        color: "#6e7681",
        borderRight: "1px solid #2a3142",
        borderTopLeftRadius: "10px",
        borderBottomLeftRadius: "10px",
      },
      ".cm-activeLine": { backgroundColor: "#1f2533" },
      ".cm-activeLineGutter": { backgroundColor: "#1f2533" },
      ".cm-cursor": { borderLeftColor: "#58a6ff" },
      ".cm-tooltip": {
        backgroundColor: "#1b202b",
        border: "1px solid #30384b",
        color: "#e6edf3",
        borderRadius: "6px",
        padding: "6px 10px",
        maxWidth: "480px",
        fontSize: "0.85rem",
      },
      ".cm-diagnosticAction": {
        backgroundColor: "#242c3d",
        color: "#58a6ff",
        border: "1px solid #30384b",
        borderRadius: "4px",
        padding: "2px 7px",
        marginLeft: "6px",
        fontSize: "0.78rem",
        fontWeight: "600",
        cursor: "pointer",
      },
      ".cm-tooltip-autocomplete": {
        backgroundColor: "#1b202b",
        border: "1px solid #30384b",
      },
      ".cm-lintRange-error": {
        backgroundImage: "none",
        textDecoration: "underline wavy #f85149",
      },
      ".cm-lintRange-warning": {
        backgroundImage: "none",
        textDecoration: "underline wavy #d29922",
      },
      ".cm-lintRange-info": {
        backgroundImage: "none",
        textDecoration: "underline dotted #58a6ff",
      },
      ".cm-lint-marker-error": {
        content: '""',
        backgroundImage: "none",
        backgroundColor: "#f85149",
        borderRadius: "50%",
        width: "0.55em",
        height: "0.55em",
        display: "inline-block",
      },
      ".cm-lint-marker-warning": {
        content: '""',
        backgroundImage: "none",
        backgroundColor: "#d29922",
        borderRadius: "50%",
        width: "0.55em",
        height: "0.55em",
        display: "inline-block",
      },
      ".cm-babble-sem-function": { color: "#d2a8ff" },
      ".cm-babble-sem-method": { color: "#d2a8ff" },
      ".cm-babble-sem-class": { color: "#ffa657" },
      ".cm-babble-sem-interface": { color: "#ffa657" },
      ".cm-babble-sem-enum": { color: "#ffa657" },
      ".cm-babble-sem-enumMember": { color: "#79c0ff" },
      ".cm-babble-sem-type": { color: "#79c0ff" },
      ".cm-babble-sem-parameter": { color: "#ffa657", fontStyle: "italic" },
      ".cm-babble-sem-property": { color: "#79c0ff" },
      ".cm-babble-sem-namespace": { color: "#ff7b72" },
    },
    { dark: true }
  );

  const SEMANTIC_TYPE_CLASSES = [
    "cm-babble-sem-namespace",
    "cm-babble-sem-type",
    "cm-babble-sem-class",
    "cm-babble-sem-interface",
    "cm-babble-sem-enum",
    "cm-babble-sem-enumMember",
    null,
    "cm-babble-sem-function",
    "cm-babble-sem-method",
    "cm-babble-sem-parameter",
    null,
    "cm-babble-sem-property",
  ];
  const setSemanticDecos = cm.StateEffect.define();
  const semanticTokensField = cm.StateField.define({
    create() {
      return cm.Decoration.none;
    },
    update(decos, tr) {
      let next = tr.docChanged ? decos.map(tr.changes) : decos;
      for (const eff of tr.effects) {
        if (eff.is(setSemanticDecos)) {
          next = eff.value;
        }
      }
      return next;
    },
    provide: (f) => cm.EditorView.decorations.from(f),
  });

  const setInlayDecos = cm.StateEffect.define();
  const inlayHintsField = cm.StateField.define({
    create() {
      return cm.Decoration.none;
    },
    update(decos, tr) {
      let next = tr.docChanged ? decos.map(tr.changes) : decos;
      for (const eff of tr.effects) {
        if (eff.is(setInlayDecos)) {
          next = eff.value;
        }
      }
      return next;
    },
    provide: (f) => cm.EditorView.decorations.from(f),
  });

  const lspHover = cm.hoverTooltip(async (view, pos) => {
    if (!bridge || !bridge.initialized) return null;
    const lspPos = offsetToLspPos(view.state.doc, pos);
    const res = await bridge.hover(lspPos.line, lspPos.character);
    let text = res?.contents?.value;
    if (!text) {
      const sig = await bridge.signatureHelp(lspPos.line, lspPos.character);
      const active = sig?.signatures?.[sig?.activeSignature ?? 0];
      if (active?.label) {
        text = String(active.label);
      }
    }
    if (!text) return null;
    return {
      pos,
      above: true,
      create() {
        const dom = document.createElement("div");
        dom.className = "babble-hover-tip";
        const pre = document.createElement("pre");
        pre.textContent = text.replace(/```babble\n?/g, "").replace(/```/g, "").trim();
        dom.appendChild(pre);
        return { dom };
      },
    };
  });

  const lspCompletion = async (context) => {
    if (!bridge || !bridge.initialized || isReadOnly) return null;
    const word = context.matchBefore(/[A-Za-z0-9_./]*$/);
    if (!word && !context.explicit) return null;
    const lspPos = offsetToLspPos(context.state.doc, context.pos);
    const res = await bridge.complete(lspPos.line, lspPos.character);
    const items = Array.isArray(res) ? res : res?.items;
    if (!Array.isArray(items) || items.length === 0) return null;
    return {
      from: word ? word.from : context.pos,
      options: items.map((it) => ({
        label: String(it.label ?? ""),
        detail: it.detail ? String(it.detail) : undefined,
        info: it.documentation ? String(it.documentation) : undefined,
      })),
    };
  };

  let runFormat = async () => false;

  const navigateDefinitionAt = async (v, offset) => {
    if (!bridge || !bridge.initialized) return false;
    const p = offsetToLspPos(v.state.doc, offset);
    const locs = await bridge.definition(p.line, p.character);
    const loc = Array.isArray(locs) ? locs[0] : locs;
    if (!loc || !loc.uri) return false;
    const start = loc.range?.start || { line: 0, character: 0 };
    if (loc.uri === bridge.docUri) {
      const targetOff = lspPosToOffset(v.state.doc, start);
      v.dispatch({
        selection: { anchor: targetOff },
        scrollIntoView: true,
      });
      v.focus();
      return true;
    }
    if (onNavigateLocation) {
      await onNavigateLocation(loc.uri, start);
      return true;
    }
    return false;
  };

  const view = new cm.EditorView({
    state: cm.EditorState.create({
      doc: editor.value || "",
      extensions: [
        readOnlyCompartment.of(cm.EditorState.readOnly.of(false)),
        cm.lineNumbers(),
        cm.highlightActiveLineGutter(),
        cm.highlightActiveLine(),
        cm.drawSelection(),
        cm.history(),
        cm.bracketMatching(),
        cm.indentOnInput(),
        cm.foldGutter(),
        cm.lintGutter(),
        cm.StreamLanguage.define(createBabbleStreamMode()),
        cm.syntaxHighlighting(babbleHighlight),
        semanticTokensField,
        inlayHintsField,
        darkTheme,
        lspHover,
        cm.autocompletion({ override: [lspCompletion] }),
        cm.EditorView.domEventHandlers({
          mousedown(event, v) {
            if ((event.ctrlKey || event.metaKey) && event.button === 0 && !event.shiftKey) {
              const pos = v.posAtCoords({ x: event.clientX, y: event.clientY });
              if (pos !== null) {
                event.preventDefault();
                navigateDefinitionAt(v, pos);
                return true;
              }
            }
            return false;
          },
          blur() {
            hideSignatureTip();
            return false;
          },
        }),
        cm.keymap.of([
          {
            key: "Mod-Enter",
            run: () => {
              if (onRun) onRun();
              return true;
            },
          },
          {
            key: "Shift-Alt-f",
            run: () => {
              runFormat();
              return true;
            },
          },
          {
            key: "Mod-Shift-i",
            run: () => {
              runFormat();
              return true;
            },
          },
          {
            key: "Escape",
            run: () => {
              if (!sigTipEl.hidden) {
                hideSignatureTip();
                return true;
              }
              return false;
            },
          },
          {
            key: "F12",
            run: (v) => {
              navigateDefinitionAt(v, v.state.selection.main.head);
              return true;
            },
          },
          ...cm.completionKeymap,
          ...cm.defaultKeymap,
          ...cm.historyKeymap,
          cm.indentWithTab,
        ]),
        cm.EditorView.updateListener.of((update) => {
          if (update.docChanged) {
            const text = update.state.doc.toString();
            editor.value = text;
            let typedSigTrigger = false;
            let typedCloseParen = false;
            update.changes.iterChanges((_fromA, _toA, _fromB, _toB, inserted) => {
              const ins = inserted.toString();
              if (ins.includes("(") || ins.includes(",")) typedSigTrigger = true;
              if (ins.includes(")")) typedCloseParen = true;
            });
            if (!syncingFromTextarea) {
              if (!isReadOnly && onDocChanged) onDocChanged(text);
              if (bridge && bridge.initialized) {
                if (changeTimer !== null) clearTimeout(changeTimer);
                if (typedSigTrigger) {
                  bridge.updateDocument(text);
                  scheduleSignatureHelp(update.view, true);
                } else {
                  if (typedCloseParen || !sigTipEl.hidden) {
                    scheduleSignatureHelp(update.view, false);
                  }
                  changeTimer = setTimeout(() => {
                    changeTimer = null;
                    bridge.updateDocument(text);
                  }, 120);
                }
              }
            }
          } else if (update.selectionSet && !sigTipEl.hidden) {
            scheduleSignatureHelp(update.view, false);
          }
        }),
      ],
    }),
    parent: host,
  });

  // Hide the fallback textarea now that CodeMirror 6 is live
  editor.hidden = true;
  host.hidden = false;

  const replaceViewText = (text, clearDiags = false) => {
    const cur = view.state.doc.toString();
    if (cur !== text) {
      syncingFromTextarea = true;
      try {
        view.dispatch({
          changes: { from: 0, to: cur.length, insert: text },
        });
      } finally {
        syncingFromTextarea = false;
      }
    }
    if (clearDiags) {
      view.dispatch(cm.setDiagnostics(view.state, []));
    }
  };

  const setDoc = (text) => {
    if (changeTimer !== null) {
      clearTimeout(changeTimer);
      changeTimer = null;
    }
    hideSignatureTip();
    replaceViewText(text, false);
    if (bridge && bridge.initialized) {
      bridge.updateDocument(text);
    }
  };

  const setReadOnly = (flag) => {
    isReadOnly = Boolean(flag);
    view.dispatch({
      effects: readOnlyCompartment.reconfigure(cm.EditorState.readOnly.of(isReadOnly)),
    });
    if (formatBtn) {
      formatBtn.disabled = isReadOnly || !bridge || !bridge.initialized;
    }
  };

  const openFile = (pathOrUri, text, readOnly = false) => {
    if (changeTimer !== null) {
      clearTimeout(changeTimer);
      changeTimer = null;
    }
    hideSignatureTip();
    setReadOnly(readOnly);
    replaceViewText(text, true);
    view.dispatch({ effects: setInlayDecos.of(cm.Decoration.none) });
    if (bridge) {
      bridge.openDocument(pathOrUri, text);
    }
  };

  const revealPosition = (line1Based, col1Based = 1) => {
    const targetOff = lspPosToOffset(view.state.doc, {
      line: Math.max(0, (line1Based | 0) - 1),
      character: Math.max(0, (col1Based | 0) - 1),
    });
    view.dispatch({
      selection: { anchor: targetOff },
      scrollIntoView: true,
    });
    view.focus();
  };

  const syncVirtualFile = async (relPath, content) => {
    if (bridge) {
      await bridge.setVirtualFile("/workspace/" + cleanRelPath(relPath), content);
    }
  };

  const removeVirtualFile = async (relPath) => {
    if (bridge) {
      await bridge.setVirtualFile("/workspace/" + cleanRelPath(relPath), null);
    }
  };

  const refreshSemanticTokens = async () => {
    if (!bridge || !bridge.initialized) return;
    const snapUri = bridge.docUri;
    const snapVer = bridge.docVersion;
    const tokRes = await bridge.semanticTokens();
    if (!bridge || bridge.docUri !== snapUri || bridge.docVersion !== snapVer) return;
    const data = tokRes?.data;
    if (!Array.isArray(data) || data.length === 0) return;
    const ranges = [];
    let line = 0;
    let col = 0;
    for (let i = 0; i + 4 < data.length; i += 5) {
      const dl = data[i];
      const dc = data[i + 1];
      const len = data[i + 2];
      const tt = data[i + 3];
      line += dl;
      col = dl === 0 ? col + dc : dc;
      const cls = SEMANTIC_TYPE_CLASSES[tt];
      if (!cls || len <= 0) continue;
      const from = lspPosToOffset(view.state.doc, { line, character: col });
      const to = Math.min(view.state.doc.length, from + len);
      if (to > from) {
        ranges.push(cm.Decoration.mark({ class: cls }).range(from, to));
      }
    }
    view.dispatch({ effects: setSemanticDecos.of(cm.Decoration.set(ranges, true)) });
  };

  const refreshInlayHints = async () => {
    if (!inlayHintsEnabled || !bridge || !bridge.initialized) {
      view.dispatch({ effects: setInlayDecos.of(cm.Decoration.none) });
      return;
    }
    const snapUri = bridge.docUri;
    const snapVer = bridge.docVersion;
    const hints = await bridge.inlayHints(0, Math.max(0, view.state.doc.lines - 1));
    if (
      !inlayHintsEnabled ||
      !bridge ||
      bridge.docUri !== snapUri ||
      bridge.docVersion !== snapVer
    ) {
      return;
    }
    if (!Array.isArray(hints) || hints.length === 0) {
      view.dispatch({ effects: setInlayDecos.of(cm.Decoration.none) });
      return;
    }
    const widgets = [];
    for (const h of hints) {
      const label = typeof h?.label === "string" ? h.label : "";
      if (!label || !h?.position) continue;
      const off = lspPosToOffset(view.state.doc, h.position);
      widgets.push(
        cm.Decoration.widget({
          widget: createInlayHintWidget(label),
          side: 1,
        }).range(off)
      );
    }
    widgets.sort((a, b) => a.from - b.from);
    view.dispatch({ effects: setInlayDecos.of(cm.Decoration.set(widgets, true)) });
  };

  const updateInlayHintsButton = () => {
    if (!inlayHintsBtn) return;
    inlayHintsBtn.setAttribute("aria-pressed", inlayHintsEnabled ? "true" : "false");
    inlayHintsBtn.title = inlayHintsEnabled
      ? "Hide inferred type hints"
      : "Show inferred type hints";
  };

  const setInlayHintsEnabled = (enabled) => {
    inlayHintsEnabled = Boolean(enabled);
    updateInlayHintsButton();
    refreshInlayHints();
    if (onInlayHintsToggled) {
      onInlayHintsToggled(inlayHintsEnabled);
    }
  };

  updateInlayHintsButton();

  const applyLspTextEdits = (v, textEdits) => {
    if (isReadOnly || !Array.isArray(textEdits) || textEdits.length === 0) return;
    const changes = textEdits.map((e) => ({
      from: lspPosToOffset(v.state.doc, e.range?.start),
      to: lspPosToOffset(v.state.doc, e.range?.end),
      insert: String(e.newText ?? ""),
    }));
    v.dispatch({ changes });
  };

  const buildCmDiagnostics = (doc, diags, actionsByKey) =>
    diags.map((d) => {
      const from = lspPosToOffset(doc, d.range?.start);
      const to = Math.max(from, lspPosToOffset(doc, d.range?.end));
      const code = d.code ? String(d.code) : "";
      const actions = [];
      const quickFixes = actionsByKey ? actionsByKey.get(diagKey(d)) : null;
      if (!isReadOnly && Array.isArray(quickFixes)) {
        for (const qf of quickFixes) {
          const editsForDoc = qf?.edit?.changes?.[bridge.docUri];
          if (Array.isArray(editsForDoc) && editsForDoc.length > 0 && qf.title) {
            actions.push({
              name: String(qf.title),
              apply(v) {
                applyLspTextEdits(v, editsForDoc);
              },
            });
          }
        }
      }
      if (code && onExplain) {
        actions.push({
          name: "Explain " + code,
          apply() {
            onExplain(code);
          },
        });
      }
      return {
        from,
        to,
        severity: d.severity === 1 ? "error" : d.severity === 2 ? "warning" : "info",
        message: (code ? `[${code}] ` : "") + String(d.message ?? ""),
        actions: actions.length > 0 ? actions : undefined,
      };
    });

  // Start WasmGC babble-lsp worker asynchronously so editor stays immediately interactive
  const workerUrl = await resolveLspWorkerUrl();
  if (workerUrl) {
    try {
      bridge = new PlaygroundLspBridge(workerUrl, async (diags, snapUri, snapVer) => {
        view.dispatch(cm.setDiagnostics(view.state, buildCmDiagnostics(view.state.doc, diags, null)));
        refreshSemanticTokens();
        refreshInlayHints();
        if (!isReadOnly && diags.length > 0 && bridge) {
          const fullRange = {
            start: { line: 0, character: 0 },
            end: { line: Math.max(0, view.state.doc.lines), character: 0 },
          };
          const rawActions = await bridge.codeActions(fullRange, diags);
          if (
            bridge &&
            bridge.docUri === snapUri &&
            bridge.docVersion === snapVer &&
            Array.isArray(rawActions) &&
            rawActions.length > 0
          ) {
            const byKey = new Map();
            for (const act of rawActions) {
              const assoc = Array.isArray(act?.diagnostics) ? act.diagnostics[0] : null;
              if (!assoc) continue;
              const k = diagKey(assoc);
              if (!byKey.has(k)) byKey.set(k, []);
              byKey.get(k).push(act);
            }
            if (byKey.size > 0) {
              view.dispatch(
                cm.setDiagnostics(view.state, buildCmDiagnostics(view.state.doc, diags, byKey))
              );
            }
          }
        }
      });
      // Pre-register guest stubs (raytracer.ba, doom.ba) and current workspace snapshot
      const snapshot = getWorkspaceSnapshot ? getWorkspaceSnapshot() : null;
      const filesMap = snapshot && snapshot.files ? { ...snapshot.files } : {};
      for (const guestName of ["raytracer.ba", "doom.ba"]) {
        if (!Object.hasOwn(filesMap, guestName)) {
          try {
            const resp = await fetch("./guest/" + guestName);
            if (resp.ok) {
              filesMap[guestName] = await resp.text();
            }
          } catch {
            // Best-effort guest virtual registration
          }
        }
      }
      const initialPath =
        snapshot && snapshot.activePath ? snapshot.activePath : "examples/weekend_cover.ba";
      await bridge.initialize(initialPath, view.state.doc.toString(), filesMap);
      refreshSemanticTokens();
      refreshInlayHints();

      runFormat = async () => {
        if (isReadOnly || !bridge || !bridge.initialized) return false;
        const formatted = await bridge.format();
        if (formatted !== null) {
          setDoc(formatted);
          editor.value = formatted;
          if (onDocChanged) onDocChanged(formatted);
          return true;
        }
        return false;
      };

      if (formatBtn) {
        formatBtn.disabled = isReadOnly;
        formatBtn.addEventListener("click", () => {
          runFormat();
        });
      }
      if (inlayHintsBtn) {
        inlayHintsBtn.disabled = false;
        updateInlayHintsButton();
        inlayHintsBtn.addEventListener("click", () => {
          setInlayHintsEnabled(!inlayHintsEnabled);
        });
      }
    } catch {
      // Leave CodeMirror 6 active with syntax highlighting even if LSP worker unavailable
    }
  }

  return {
    view,
    setDoc,
    openFile,
    revealPosition,
    setReadOnly,
    setInlayHintsEnabled,
    syncVirtualFile,
    removeVirtualFile,
    collectImports: (pathOrUri, transitive = true) =>
      bridge ? bridge.collectImports(pathOrUri, transitive) : Promise.resolve(null),
    bridge,
    workerUrl,
  };
}
