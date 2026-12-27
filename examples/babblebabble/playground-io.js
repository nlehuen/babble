// Thin browser-host I/O & pure-DOM projection helpers for the Babble playground (BIP104-I4).
// All pure logic (PKZIP, CRC-32, Base64URL, permalink manifests, rolling console truncation math,
// diagnostic `[E####]` / `file.ba:line:col` tokenization, and `--explain` Markdown parsing) lives
// in pure Babble (`playground-core.wasm`).
// Strict-CSP compliant: zero external dependencies, zero eval, zero innerHTML, zero inline styles.

const MAX_SHARE_DECOMPRESSED_BYTES = 524288;
const UTF8_ENCODER = new TextEncoder();

// --- Browser CompressionStream / DecompressionStream ('deflate-raw') Host Pipes ---

async function readBoundedStream(readable, maxBytes) {
  const reader = readable.getReader();
  const chunks = [];
  let total = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value && value.byteLength > 0) {
        total += value.byteLength;
        if (total > maxBytes) {
          await reader.cancel().catch(() => {});
          throw new Error('Shared link payload exceeds ' + Math.round(maxBytes / 1024) + ' KB limit');
        }
        chunks.push(value);
      }
    }
  } finally {
    reader.releaseLock();
  }
  const merged = new Uint8Array(total);
  let off = 0;
  for (const c of chunks) {
    merged.set(c, off);
    off += c.byteLength;
  }
  return merged;
}

export async function deflateRawBytes(rawBytes) {
  if (
    !rawBytes ||
    rawBytes.byteLength < 48 ||
    typeof globalThis.CompressionStream !== 'function' ||
    typeof globalThis.ReadableStream !== 'function'
  ) {
    return null;
  }
  try {
    const cs = new globalThis.CompressionStream('deflate-raw');
    const src = new globalThis.ReadableStream({
      start(controller) {
        controller.enqueue(rawBytes);
        controller.close();
      },
    });
    const deflated = await readBoundedStream(src.pipeThrough(cs), rawBytes.byteLength + 65536);
    return deflated.byteLength < rawBytes.byteLength ? deflated : null;
  } catch {
    return null;
  }
}

export async function inflateRawBytes(compressedBytes, maxBytes = MAX_SHARE_DECOMPRESSED_BYTES) {
  if (!compressedBytes) {
    throw new Error('Invalid Base64URL share token');
  }
  if (compressedBytes.byteLength > maxBytes) {
    throw new Error('Compressed share link exceeds size limit');
  }
  if (
    typeof globalThis.DecompressionStream !== 'function' ||
    typeof globalThis.ReadableStream !== 'function'
  ) {
    throw new Error('Browser does not support DecompressionStream for compressed share links');
  }
  const ds = new globalThis.DecompressionStream('deflate-raw');
  const src = new globalThis.ReadableStream({
    start(controller) {
      controller.enqueue(compressedBytes);
      controller.close();
    },
  });
  return readBoundedStream(src.pipeThrough(ds), maxBytes);
}

// --- Client-Side Blob & Canvas Downloads (.ba, .zip, .png) ---

export function triggerBlobDownload(doc, blob, filename) {
  if (!doc || !blob || typeof URL === 'undefined' || typeof URL.createObjectURL !== 'function') {
    return false;
  }
  const url = URL.createObjectURL(blob);
  const link = doc.createElement('a');
  link.href = url;
  link.download = filename;
  link.rel = 'noopener';
  if (doc.body && typeof doc.body.appendChild === 'function') {
    doc.body.appendChild(link);
  }
  if (typeof link.click === 'function') {
    link.click();
  }
  if (link.parentNode && typeof link.parentNode.removeChild === 'function') {
    link.parentNode.removeChild(link);
  }
  setTimeout(() => {
    URL.revokeObjectURL(url);
  }, 1500);
  return true;
}

export function downloadBytesFile(doc, bytes, filename, mimeType = 'application/octet-stream') {
  if (typeof Blob === 'undefined') return false;
  const blob = new Blob([bytes], { type: mimeType });
  return triggerBlobDownload(doc, blob, filename);
}

export function downloadTextFile(doc, content, filename) {
  return downloadBytesFile(
    doc,
    UTF8_ENCODER.encode(String(content ?? '')),
    filename,
    'text/plain;charset=utf-8',
  );
}

export function downloadCanvasPng(doc, canvasEl, filename) {
  return new Promise((resolve) => {
    if (!canvasEl) {
      resolve(false);
      return;
    }
    if (typeof canvasEl.toBlob === 'function') {
      canvasEl.toBlob((blob) => {
        if (!blob) {
          resolve(false);
          return;
        }
        resolve(triggerBlobDownload(doc, blob, filename));
      }, 'image/png');
      return;
    }
    resolve(false);
  });
}

// --- Pure-DOM Projections for `playground-core.wasm` Console, Diagnostics & Explain ---

export function createRollingConsoleDomState() {
  return { nodes: [] };
}

export function resetRollingConsoleDom(domState, core, outputEl) {
  domState.nodes.length = 0;
  if (core) {
    core.coreConsoleReset();
  }
  if (!outputEl) return;
  if (typeof outputEl.replaceChildren === 'function') {
    outputEl.replaceChildren();
  } else {
    outputEl.textContent = '';
  }
}

export function appendRollingStdoutDom(doc, domState, core, outputEl, text) {
  if (!outputEl || !text || !core) return;
  const delta = JSON.parse(core.coreConsoleAppendJson(String(text)));
  if (!delta.appendText) return;
  const nearBottom =
    typeof outputEl.scrollHeight === 'number' && typeof outputEl.clientHeight === 'number'
      ? outputEl.scrollHeight - outputEl.scrollTop - outputEl.clientHeight < 48
      : false;

  const span = doc.createElement('span');
  span.className = 'stdout-chunk';
  span.textContent = delta.appendText;
  domState.nodes.push(span);

  let needsReplace = false;
  for (let k = 0; k < delta.dropHeadCount && domState.nodes.length > 1; k++) {
    const removed = domState.nodes.shift();
    if (typeof outputEl.removeChild === 'function' && removed.parentNode === outputEl) {
      outputEl.removeChild(removed);
    } else {
      needsReplace = true;
    }
  }
  if (delta.trimFirstRemainingTo !== null && domState.nodes.length > 0) {
    domState.nodes[0].textContent = delta.trimFirstRemainingTo;
    if (typeof outputEl.removeChild !== 'function') {
      needsReplace = true;
    }
  }

  if (needsReplace && typeof outputEl.replaceChildren === 'function') {
    outputEl.appendChild(span);
    outputEl.replaceChildren(...domState.nodes);
  } else {
    outputEl.appendChild(span);
  }

  if (nearBottom && typeof outputEl.scrollHeight === 'number') {
    outputEl.scrollTop = outputEl.scrollHeight;
  }
}

export function renderDiagnosticSegmentsDom(
  doc,
  core,
  rawText,
  cssClass,
  { onClickCode, onClickLocation } = {},
) {
  const container = doc.createElement('div');
  container.className = cssClass;
  const segments = JSON.parse(core.coreTokenizeDiagnosticJson(String(rawText ?? '')));
  for (const seg of segments) {
    if (seg.kind === 'text') {
      container.appendChild(doc.createTextNode(seg.text));
    } else if (seg.kind === 'code') {
      const btn = doc.createElement('button');
      btn.type = 'button';
      btn.className = 'console-code-link';
      if (btn.dataset) btn.dataset.code = seg.code;
      if (typeof btn.setAttribute === 'function') {
        btn.setAttribute('data-code', seg.code);
      }
      btn.title = 'Explain ' + seg.code;
      btn.textContent = seg.code;
      if (onClickCode) {
        btn.addEventListener('click', () => onClickCode(seg.code));
      }
      container.appendChild(btn);
    } else if (seg.kind === 'loc') {
      const btn = doc.createElement('button');
      btn.type = 'button';
      btn.className = 'console-loc-link';
      if (btn.dataset) {
        btn.dataset.locPath = seg.path;
        btn.dataset.locLine = String(seg.line);
        btn.dataset.locCol = String(seg.col);
      }
      if (typeof btn.setAttribute === 'function') {
        btn.setAttribute('data-loc-path', seg.path);
        btn.setAttribute('data-loc-line', String(seg.line));
      }
      btn.title = 'Jump to ' + seg.display;
      btn.textContent = seg.display;
      if (onClickLocation) {
        btn.addEventListener('click', () => onClickLocation(seg.path, seg.line, seg.col));
      }
      container.appendChild(btn);
    }
  }
  return container;
}

function appendInlineSpansDom(doc, parent, inlines, onClickCode) {
  for (const sp of inlines) {
    if (sp.kind === 'text') {
      parent.appendChild(doc.createTextNode(sp.text));
    } else if (sp.kind === 'code') {
      if (sp.isDiagCode && onClickCode) {
        const btn = doc.createElement('button');
        btn.type = 'button';
        btn.className = 'console-code-link';
        btn.textContent = sp.code;
        btn.title = 'Explain ' + sp.code;
        btn.addEventListener('click', () => onClickCode(sp.code));
        parent.appendChild(btn);
      } else {
        const codeEl = doc.createElement('code');
        codeEl.className = 'explain-inline-code';
        codeEl.textContent = sp.code;
        parent.appendChild(codeEl);
      }
    } else if (sp.kind === 'strong') {
      const strong = doc.createElement('strong');
      strong.textContent = sp.text;
      parent.appendChild(strong);
    }
  }
}

export function renderExplainBlocksDom(
  doc,
  hostEl,
  core,
  code,
  markdown,
  { onCopyCode, onOpenInScratch, onClickCode } = {},
) {
  if (!hostEl || !core) return;
  if (typeof hostEl.replaceChildren === 'function') {
    hostEl.replaceChildren();
  } else {
    hostEl.textContent = '';
  }

  const blocks = JSON.parse(core.coreParseExplainMarkdownJson(String(markdown ?? '')));
  for (const blk of blocks) {
    if (blk.kind === 'heading') {
      const h = doc.createElement(blk.level === 1 ? 'h3' : 'h4');
      h.className = blk.level === 1 ? 'explain-h1' : 'explain-h2';
      appendInlineSpansDom(doc, h, blk.inlines, onClickCode);
      hostEl.appendChild(h);
    } else if (blk.kind === 'paragraph') {
      const p = doc.createElement('p');
      p.className = 'explain-para';
      appendInlineSpansDom(doc, p, blk.inlines, onClickCode);
      hostEl.appendChild(p);
    } else if (blk.kind === 'list') {
      const ul = doc.createElement('ul');
      ul.className = 'explain-list';
      for (const itemSpans of blk.items) {
        const li = doc.createElement('li');
        appendInlineSpansDom(doc, li, itemSpans, onClickCode);
        ul.appendChild(li);
      }
      hostEl.appendChild(ul);
    } else if (blk.kind === 'code') {
      const card = doc.createElement('div');
      card.className = 'explain-code-card';

      const bar = doc.createElement('div');
      bar.className = 'explain-code-bar';

      const langBadge = doc.createElement('span');
      langBadge.className = 'explain-code-lang';
      langBadge.textContent = blk.lang || 'code';
      bar.appendChild(langBadge);

      const actions = doc.createElement('div');
      actions.className = 'explain-code-actions';

      const copyBtn = doc.createElement('button');
      copyBtn.type = 'button';
      copyBtn.className = 'small-btn secondary-btn';
      copyBtn.textContent = 'Copy';
      copyBtn.addEventListener('click', () => {
        if (onCopyCode) onCopyCode(blk.code, copyBtn);
      });
      actions.appendChild(copyBtn);

      if (blk.canOpenInScratch && onOpenInScratch) {
        const scratchBtn = doc.createElement('button');
        scratchBtn.type = 'button';
        scratchBtn.className = 'small-btn secondary-btn';
        scratchBtn.textContent = 'Open in Scratch';
        scratchBtn.addEventListener('click', () => {
          onOpenInScratch(blk.code, code);
        });
        actions.appendChild(scratchBtn);
      }

      bar.appendChild(actions);
      card.appendChild(bar);

      const pre = doc.createElement('pre');
      pre.className = 'explain-pre';
      const codeNode = doc.createElement('code');
      codeNode.textContent = blk.code;
      pre.appendChild(codeNode);
      card.appendChild(pre);

      hostEl.appendChild(card);
    }
  }
}
