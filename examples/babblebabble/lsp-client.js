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

class PlaygroundLspBridge {
  constructor(workerUrl, onDiagnostics) {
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
          this.onDiagnostics(msg.params.diagnostics || []);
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

  async initialize(initialRelPath, initialText, workspaceFiles) {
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
    this.relPath = cleanRelPath(initialRelPath);
    this.docUri = "file:///workspace/" + this.relPath;
    await this.setVirtualFile("/workspace/" + this.relPath, initialText);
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

  openDocument(relPath, text) {
    const nextRel = cleanRelPath(relPath);
    const nextUri = "file:///workspace/" + nextRel;
    if (!this.initialized) {
      this.relPath = nextRel;
      this.docUri = nextUri;
      return;
    }
    this.setVirtualFile("/workspace/" + nextRel, text);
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
    this.setVirtualFile("/workspace/" + this.relPath, text);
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

export async function mountPlaygroundEditor({
  editor,
  formatBtn,
  onRun,
  onDocChanged,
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
        maxWidth: "460px",
        fontSize: "0.85rem",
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
    if (!bridge || !bridge.initialized) return null;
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

  const view = new cm.EditorView({
    state: cm.EditorState.create({
      doc: editor.value || "",
      extensions: [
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
        darkTheme,
        lspHover,
        cm.autocompletion({ override: [lspCompletion] }),
        cm.keymap.of([
          {
            key: "Mod-Enter",
            run: () => {
              if (onRun) onRun();
              return true;
            },
          },
          {
            key: "F12",
            run: (v) => {
              if (!bridge || !bridge.initialized) return false;
              const p = offsetToLspPos(v.state.doc, v.state.selection.main.head);
              bridge.definition(p.line, p.character).then((locs) => {
                const loc = Array.isArray(locs) ? locs[0] : locs;
                if (loc && loc.uri === bridge.docUri && loc.range?.start) {
                  const targetOff = lspPosToOffset(v.state.doc, loc.range.start);
                  v.dispatch({
                    selection: { anchor: targetOff },
                    scrollIntoView: true,
                  });
                }
              });
              return true;
            },
          },
          ...cm.completionKeymap,
          ...cm.defaultKeymap,
          ...cm.historyKeymap,
          cm.indentWithTab,
        ]),
        cm.EditorView.updateListener.of((update) => {
          if (!update.docChanged) return;
          const text = update.state.doc.toString();
          editor.value = text;
          if (!syncingFromTextarea) {
            if (onDocChanged) onDocChanged(text);
            if (bridge && bridge.initialized) {
              if (changeTimer !== null) clearTimeout(changeTimer);
              changeTimer = setTimeout(() => {
                changeTimer = null;
                bridge.updateDocument(text);
              }, 120);
            }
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
    replaceViewText(text, false);
    if (bridge && bridge.initialized) {
      bridge.updateDocument(text);
    }
  };

  const openFile = (relPath, text) => {
    if (changeTimer !== null) {
      clearTimeout(changeTimer);
      changeTimer = null;
    }
    replaceViewText(text, true);
    if (bridge) {
      bridge.openDocument(relPath, text);
    }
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
    const tokRes = await bridge.semanticTokens();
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

  // Start WasmGC babble-lsp worker asynchronously so editor stays immediately interactive
  const workerUrl = await resolveLspWorkerUrl();
  if (workerUrl) {
    try {
      bridge = new PlaygroundLspBridge(workerUrl, (diags) => {
        const cmDiags = diags.map((d) => ({
          from: lspPosToOffset(view.state.doc, d.range?.start),
          to: Math.max(
            lspPosToOffset(view.state.doc, d.range?.start),
            lspPosToOffset(view.state.doc, d.range?.end)
          ),
          severity: d.severity === 1 ? "error" : d.severity === 2 ? "warning" : "info",
          message: (d.code ? `[${d.code}] ` : "") + String(d.message ?? ""),
        }));
        view.dispatch(cm.setDiagnostics(view.state, cmDiags));
        refreshSemanticTokens();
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
      if (formatBtn) {
        formatBtn.disabled = false;
        formatBtn.addEventListener("click", async () => {
          const formatted = await bridge.format();
          if (formatted !== null) {
            setDoc(formatted);
            editor.value = formatted;
            if (onDocChanged) onDocChanged(formatted);
          }
        });
      }
    } catch {
      // Leave CodeMirror 6 active with syntax highlighting even if LSP worker unavailable
    }
  }

  return { view, setDoc, openFile, syncVirtualFile, removeVirtualFile, bridge };
}
