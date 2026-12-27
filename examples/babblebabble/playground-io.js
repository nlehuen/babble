// Pure client-side permalink codec (#example / #code / #ws via CompressionStream('deflate-raw')),
// zero-dependency PKZIP (STORE) workspace exporter, .ba / .png Blob I/O, rolling 256 KB console
// tail buffer, pure-DOM diagnostic span/[E####] linker, and --explain Markdown renderer.
// Strict-CSP compliant: zero external dependencies, zero eval, zero innerHTML, zero inline styles.

export const ROLLING_CONSOLE_MAX_CHARS = 262144;
const MAX_SHARE_DECOMPRESSED_BYTES = 524288;

const UTF8_ENCODER = new TextEncoder();
const UTF8_DECODER = new TextDecoder();

// --- Base64url & deflate-raw URL Hash Codec ---

export function toBase64Url(bytes) {
  let bin = '';
  const chunk = 0x4000;
  for (let i = 0; i < bytes.length; i += chunk) {
    const slice = bytes.subarray(i, Math.min(bytes.length, i + chunk));
    for (let j = 0; j < slice.length; j++) {
      bin += String.fromCharCode(slice[j]);
    }
  }
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
}

export function fromBase64Url(b64url) {
  const norm = String(b64url || '').replace(/-/g, '+').replace(/_/g, '/');
  const padLen = (4 - (norm.length % 4)) % 4;
  const bin = atob(norm + '='.repeat(padLen));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    out[i] = bin.charCodeAt(i);
  }
  return out;
}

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

export async function compressStringToToken(text) {
  const raw = UTF8_ENCODER.encode(String(text ?? ''));
  if (
    raw.byteLength >= 48 &&
    typeof globalThis.CompressionStream === 'function' &&
    typeof globalThis.ReadableStream === 'function'
  ) {
    try {
      const cs = new globalThis.CompressionStream('deflate-raw');
      const src = new globalThis.ReadableStream({
        start(controller) {
          controller.enqueue(raw);
          controller.close();
        },
      });
      const deflated = await readBoundedStream(
        src.pipeThrough(cs),
        raw.byteLength + 65536,
      );
      if (deflated.byteLength < raw.byteLength) {
        return 'z.' + toBase64Url(deflated);
      }
    } catch {
      // Fall back to uncompressed base64url token
    }
  }
  return 'u.' + toBase64Url(raw);
}

export async function decompressTokenToString(token, maxBytes = MAX_SHARE_DECOMPRESSED_BYTES) {
  const rawToken = String(token || '');
  if (rawToken.startsWith('u.')) {
    const bytes = fromBase64Url(rawToken.slice(2));
    if (bytes.byteLength > maxBytes) {
      throw new Error('Shared link payload exceeds ' + Math.round(maxBytes / 1024) + ' KB limit');
    }
    return UTF8_DECODER.decode(bytes);
  }
  if (rawToken.startsWith('z.')) {
    if (
      typeof globalThis.DecompressionStream !== 'function' ||
      typeof globalThis.ReadableStream !== 'function'
    ) {
      throw new Error('Browser does not support DecompressionStream for compressed share links');
    }
    const compressed = fromBase64Url(rawToken.slice(2));
    if (compressed.byteLength > maxBytes) {
      throw new Error('Compressed share link exceeds size limit');
    }
    const ds = new globalThis.DecompressionStream('deflate-raw');
    const src = new globalThis.ReadableStream({
      start(controller) {
        controller.enqueue(compressed);
        controller.close();
      },
    });
    const inflated = await readBoundedStream(src.pipeThrough(ds), maxBytes);
    return UTF8_DECODER.decode(inflated);
  }
  throw new Error('Unrecognized share token format');
}

function normalizeRelSpec(fromPath, rawSpec) {
  const spec = String(rawSpec || '').trim();
  if (!spec || spec.startsWith('std/')) return null;
  const withExt = spec.endsWith('.ba') ? spec : spec + '.ba';
  const slash = fromPath ? fromPath.lastIndexOf('/') : -1;
  const candidates = [];
  if (slash >= 0) {
    candidates.push(collapseRelPath(fromPath.slice(0, slash + 1) + withExt));
  }
  if (!spec.startsWith('./') && !spec.startsWith('../')) {
    candidates.push(collapseRelPath(withExt));
  }
  return candidates;
}

function collapseRelPath(p) {
  const stack = [];
  for (const seg of String(p || '').split('/')) {
    if (!seg || seg === '.') continue;
    if (seg === '..') {
      if (stack.length > 0) stack.pop();
    } else {
      stack.push(seg);
    }
  }
  return stack.join('/');
}

export function extractStaticImportSpecs(source) {
  const specs = [];
  const re = /\bimport\s*\(\s*"([^"\r\n]+)"\s*\)/g;
  let m;
  while ((m = re.exec(String(source || ''))) !== null) {
    specs.push(m[1]);
  }
  return specs;
}

export function collectTransitiveShareFiles(activePath, activeSource, shareableFilesMap) {
  const visited = new Map();
  visited.set(activePath, activeSource);
  const queue = [{ path: activePath, source: activeSource }];
  while (queue.length > 0) {
    const cur = queue.shift();
    for (const spec of extractStaticImportSpecs(cur.source)) {
      const candidates = normalizeRelSpec(cur.path, spec);
      if (!candidates) continue;
      for (const cand of candidates) {
        if (visited.has(cand)) break;
        if (shareableFilesMap.has(cand)) {
          const depSrc = shareableFilesMap.get(cand);
          visited.set(cand, depSrc);
          queue.push({ path: cand, source: depSrc });
          break;
        }
      }
    }
  }
  return visited;
}

export async function encodeShareHash({
  activePath,
  activeSource,
  isUnmodifiedBuiltin,
  shareableFilesMap,
}) {
  const deps = collectTransitiveShareFiles(activePath, activeSource, shareableFilesMap || new Map());
  if (deps.size <= 1 && isUnmodifiedBuiltin) {
    return '#example=' + encodeURIComponent(activePath);
  }
  if (deps.size > 1) {
    const files = {};
    for (const [k, v] of deps.entries()) {
      files[k] = v;
    }
    const payload = JSON.stringify({ v: 1, active: activePath, files });
    const token = await compressStringToToken(payload);
    return '#ws=' + encodeURIComponent(token);
  }
  const token = await compressStringToToken(activeSource);
  return (
    '#code=' +
    encodeURIComponent(token) +
    '&path=' +
    encodeURIComponent(activePath || 'snippet.ba')
  );
}

export async function decodeShareHash(rawHash) {
  const clean = String(rawHash || '').replace(/^#/, '').trim();
  if (!clean) return null;
  const params = new URLSearchParams(clean);
  const ex = params.get('example');
  if (ex) {
    return { kind: 'example', path: ex };
  }
  const codeTok = params.get('code');
  if (codeTok) {
    const content = await decompressTokenToString(codeTok);
    const rawPath = params.get('path') || 'snippet.ba';
    return { kind: 'code', path: rawPath, content };
  }
  const wsTok = params.get('ws');
  if (wsTok) {
    const rawJson = await decompressTokenToString(wsTok);
    const parsed = JSON.parse(rawJson);
    if (!parsed || typeof parsed !== 'object' || !parsed.files || typeof parsed.files !== 'object') {
      throw new Error('Malformed #ws workspace share payload');
    }
    const files = new Map();
    for (const [k, v] of Object.entries(parsed.files)) {
      if (typeof v === 'string') {
        files.set(String(k), v);
      }
    }
    if (files.size === 0) {
      throw new Error('Shared workspace bundle contains no files');
    }
    const firstKey = files.keys().next().value;
    const active =
      typeof parsed.active === 'string' && files.has(parsed.active) ? parsed.active : firstKey;
    return { kind: 'ws', active, files };
  }
  return null;
}

// --- Zero-Dependency PKZIP (STORE, Method 0) Archive Builder ---

const CRC32_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[i] = c >>> 0;
  }
  return table;
})();

function computeCrc32(bytes) {
  let crc = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) {
    crc = CRC32_TABLE[(crc ^ bytes[i]) & 0xff] ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function dosDateTime(date = new Date()) {
  const year = Math.max(1980, Math.min(2107, date.getFullYear()));
  const dosDate = ((year - 1980) << 9) | ((date.getMonth() + 1) << 5) | date.getDate();
  const dosTime = (date.getHours() << 11) | (date.getMinutes() << 5) | (date.getSeconds() >> 1);
  return { dosDate, dosTime };
}

export function buildStoreZipBytes(filesIterable) {
  const entries = [];
  for (const [relPath, content] of filesIterable) {
    const cleanName = String(relPath || '').replace(/^\/+/, '');
    if (!cleanName) continue;
    const nameBytes = UTF8_ENCODER.encode(cleanName);
    const dataBytes = UTF8_ENCODER.encode(String(content ?? ''));
    entries.push({
      cleanName,
      nameBytes,
      dataBytes,
      crc: computeCrc32(dataBytes),
      localOffset: 0,
    });
  }
  entries.sort((a, b) => a.cleanName.localeCompare(b.cleanName));

  const { dosDate, dosTime } = dosDateTime();
  let localSize = 0;
  let centralSize = 0;
  for (const e of entries) {
    e.localOffset = localSize;
    localSize += 30 + e.nameBytes.length + e.dataBytes.length;
    centralSize += 46 + e.nameBytes.length;
  }
  const totalSize = localSize + centralSize + 22;
  const out = new Uint8Array(totalSize);
  const view = new DataView(out.buffer);

  let pos = 0;
  for (const e of entries) {
    view.setUint32(pos, 0x04034b50, true);
    view.setUint16(pos + 4, 20, true);
    view.setUint16(pos + 6, 0x0800, true); // UTF-8 filename flag
    view.setUint16(pos + 8, 0, true); // STORE (uncompressed)
    view.setUint16(pos + 10, dosTime, true);
    view.setUint16(pos + 12, dosDate, true);
    view.setUint32(pos + 14, e.crc, true);
    view.setUint32(pos + 18, e.dataBytes.length, true);
    view.setUint32(pos + 22, e.dataBytes.length, true);
    view.setUint16(pos + 26, e.nameBytes.length, true);
    view.setUint16(pos + 28, 0, true);
    out.set(e.nameBytes, pos + 30);
    out.set(e.dataBytes, pos + 30 + e.nameBytes.length);
    pos += 30 + e.nameBytes.length + e.dataBytes.length;
  }

  const centralStart = pos;
  for (const e of entries) {
    view.setUint32(pos, 0x02014b50, true);
    view.setUint16(pos + 4, 20, true);
    view.setUint16(pos + 6, 20, true);
    view.setUint16(pos + 8, 0x0800, true);
    view.setUint16(pos + 10, 0, true);
    view.setUint16(pos + 12, dosTime, true);
    view.setUint16(pos + 14, dosDate, true);
    view.setUint32(pos + 16, e.crc, true);
    view.setUint32(pos + 20, e.dataBytes.length, true);
    view.setUint32(pos + 24, e.dataBytes.length, true);
    view.setUint16(pos + 28, e.nameBytes.length, true);
    view.setUint16(pos + 30, 0, true);
    view.setUint16(pos + 32, 0, true);
    view.setUint16(pos + 34, 0, true);
    view.setUint16(pos + 36, 0, true);
    view.setUint32(pos + 38, 0, true);
    view.setUint32(pos + 42, e.localOffset, true);
    out.set(e.nameBytes, pos + 46);
    pos += 46 + e.nameBytes.length;
  }

  view.setUint32(pos, 0x06054b50, true);
  view.setUint16(pos + 4, 0, true);
  view.setUint16(pos + 6, 0, true);
  view.setUint16(pos + 8, entries.length, true);
  view.setUint16(pos + 10, entries.length, true);
  view.setUint32(pos + 12, centralSize, true);
  view.setUint32(pos + 16, centralStart, true);
  view.setUint16(pos + 20, 0, true);

  return out;
}

// --- Client-Side Blob Downloads (.ba, .zip, .png) ---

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
    if (typeof canvasEl.toDataURL === 'function' && typeof Blob !== 'undefined') {
      try {
        const dataUrl = canvasEl.toDataURL('image/png');
        const comma = dataUrl.indexOf(',');
        if (comma > 0) {
          const bin = atob(dataUrl.slice(comma + 1));
          const u8 = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
          resolve(triggerBlobDownload(doc, new Blob([u8], { type: 'image/png' }), filename));
          return;
        }
      } catch {
        // Fall through
      }
    }
    resolve(false);
  });
}

// --- Rolling 256 KB Console Tail Buffer & Rich Pure-DOM Diagnostic Linker ---

export function createRollingConsoleState() {
  return {
    chunks: [],
    totalChars: 0,
  };
}

export function resetRollingConsole(rollingState, outputEl) {
  rollingState.chunks.length = 0;
  rollingState.totalChars = 0;
  if (!outputEl) return;
  if (typeof outputEl.replaceChildren === 'function') {
    outputEl.replaceChildren();
  } else {
    outputEl.textContent = '';
  }
}

export function appendRollingStdout(
  doc,
  rollingState,
  outputEl,
  text,
  maxChars = ROLLING_CONSOLE_MAX_CHARS,
) {
  if (!outputEl || !text) return;
  let chunkText = String(text);
  if (chunkText.length > maxChars) {
    const cut = chunkText.length - maxChars;
    const nl = chunkText.indexOf('\n', cut);
    chunkText = nl >= 0 && nl < cut + 4096 ? chunkText.slice(nl + 1) : chunkText.slice(cut);
  }
  const nearBottom =
    typeof outputEl.scrollHeight === 'number' && typeof outputEl.clientHeight === 'number'
      ? outputEl.scrollHeight - outputEl.scrollTop - outputEl.clientHeight < 48
      : false;

  const span = doc.createElement('span');
  span.className = 'stdout-chunk';
  span.textContent = chunkText;
  rollingState.chunks.push({ node: span, len: chunkText.length });
  rollingState.totalChars += chunkText.length;

  let trimmed = false;
  while (rollingState.totalChars > maxChars && rollingState.chunks.length > 1) {
    const head = rollingState.chunks[0];
    const excess = rollingState.totalChars - maxChars;
    if (excess >= head.len) {
      rollingState.chunks.shift();
      rollingState.totalChars -= head.len;
      if (typeof outputEl.removeChild === 'function' && head.node.parentNode === outputEl) {
        outputEl.removeChild(head.node);
      } else {
        trimmed = true;
      }
    } else {
      const nl = head.node.textContent.indexOf('\n', excess);
      const sliceAt = nl >= 0 && nl < excess + 2048 ? nl + 1 : excess;
      const nextText = head.node.textContent.slice(sliceAt);
      rollingState.totalChars -= head.len - nextText.length;
      head.len = nextText.length;
      head.node.textContent = nextText;
      if (typeof outputEl.removeChild !== 'function') {
        trimmed = true;
      }
      break;
    }
  }

  if (trimmed && typeof outputEl.replaceChildren === 'function') {
    outputEl.appendChild(span);
    outputEl.replaceChildren(...rollingState.chunks.map((c) => c.node));
  } else {
    outputEl.appendChild(span);
  }

  if (nearBottom && typeof outputEl.scrollHeight === 'number') {
    outputEl.scrollTop = outputEl.scrollHeight;
  }
}

// Matches either `[E0101]` / `[W0018]` or a `.ba:line(:col)?` / `std/mod:line(:col)?` source span.
const DIAG_TOKEN_RE =
  /\[([EW]\d{4})\]|((?:\/workspace\/|babble-std:\/\/)?(?:std\/[A-Za-z0-9_./-]+|[A-Za-z0-9_./-]+\.ba)):(\d+)(?::(\d+))?/g;

export function buildLinkedDiagnosticElement(
  doc,
  rawText,
  cssClass,
  { onClickCode, onClickLocation } = {},
) {
  const container = doc.createElement('div');
  container.className = cssClass;
  const src = String(rawText ?? '');
  DIAG_TOKEN_RE.lastIndex = 0;
  let lastIdx = 0;
  let match;
  while ((match = DIAG_TOKEN_RE.exec(src)) !== null) {
    if (match.index > lastIdx) {
      container.appendChild(doc.createTextNode(src.slice(lastIdx, match.index)));
    }
    if (match[1]) {
      const code = match[1];
      container.appendChild(doc.createTextNode('['));
      const btn = doc.createElement('button');
      btn.type = 'button';
      btn.className = 'console-code-link';
      if (btn.dataset) btn.dataset.code = code;
      if (typeof btn.setAttribute === 'function') {
        btn.setAttribute('data-code', code);
      }
      btn.title = 'Explain ' + code;
      btn.textContent = code;
      if (onClickCode) {
        btn.addEventListener('click', () => onClickCode(code));
      }
      container.appendChild(btn);
      container.appendChild(doc.createTextNode(']'));
    } else if (match[2]) {
      const rawPath = match[2];
      const line = Number(match[3]) || 1;
      const col = match[4] ? Number(match[4]) || 1 : 1;
      const fullSpanText = match[0];
      const btn = doc.createElement('button');
      btn.type = 'button';
      btn.className = 'console-loc-link';
      if (btn.dataset) {
        btn.dataset.locPath = rawPath;
        btn.dataset.locLine = String(line);
        btn.dataset.locCol = String(col);
      }
      if (typeof btn.setAttribute === 'function') {
        btn.setAttribute('data-loc-path', rawPath);
        btn.setAttribute('data-loc-line', String(line));
      }
      btn.title = 'Jump to ' + fullSpanText;
      btn.textContent = fullSpanText;
      if (onClickLocation) {
        btn.addEventListener('click', () => onClickLocation(rawPath, line, col));
      }
      container.appendChild(btn);
    }
    lastIdx = DIAG_TOKEN_RE.lastIndex;
  }
  if (lastIdx < src.length) {
    container.appendChild(doc.createTextNode(src.slice(lastIdx)));
  }
  return container;
}

// --- Pure-DOM Markdown Renderer for `--explain` Documentation ---

function appendInlineMarkdown(doc, parent, text, onClickCode) {
  const re = /`([^`]+)`|\*\*([^*]+)\*\*/g;
  let last = 0;
  let m;
  while ((m = re.exec(text)) !== null) {
    if (m.index > last) {
      parent.appendChild(doc.createTextNode(text.slice(last, m.index)));
    }
    if (m[1] !== undefined) {
      const codeStr = m[1];
      if (/^[EW]\d{4}$/.test(codeStr) && onClickCode) {
        const btn = doc.createElement('button');
        btn.type = 'button';
        btn.className = 'console-code-link';
        btn.textContent = codeStr;
        btn.title = 'Explain ' + codeStr;
        btn.addEventListener('click', () => onClickCode(codeStr));
        parent.appendChild(btn);
      } else {
        const codeEl = doc.createElement('code');
        codeEl.className = 'explain-inline-code';
        codeEl.textContent = codeStr;
        parent.appendChild(codeEl);
      }
    } else if (m[2] !== undefined) {
      const strong = doc.createElement('strong');
      strong.textContent = m[2];
      parent.appendChild(strong);
    }
    last = re.lastIndex;
  }
  if (last < text.length) {
    parent.appendChild(doc.createTextNode(text.slice(last)));
  }
}

export function renderExplainDocument(
  doc,
  hostEl,
  code,
  markdown,
  { onCopyCode, onOpenInScratch, onClickCode } = {},
) {
  if (!hostEl) return;
  if (typeof hostEl.replaceChildren === 'function') {
    hostEl.replaceChildren();
  } else {
    hostEl.textContent = '';
  }

  const lines = String(markdown || '').replace(/\r\n/g, '\n').split('\n');
  let i = 0;
  let listEl = null;
  let paraLines = [];

  const flushPara = () => {
    if (paraLines.length === 0) return;
    const p = doc.createElement('p');
    p.className = 'explain-para';
    appendInlineMarkdown(doc, p, paraLines.join(' '), onClickCode);
    hostEl.appendChild(p);
    paraLines = [];
  };

  const flushList = () => {
    if (!listEl) return;
    hostEl.appendChild(listEl);
    listEl = null;
  };

  while (i < lines.length) {
    const line = lines[i];
    const fence = /^```([A-Za-z0-9_-]*)\s*$/.exec(line);
    if (fence) {
      flushPara();
      flushList();
      const lang = (fence[1] || '').toLowerCase();
      i++;
      const blockLines = [];
      while (i < lines.length && !/^```\s*$/.test(lines[i])) {
        blockLines.push(lines[i]);
        i++;
      }
      if (i < lines.length) i++;
      const snippet = blockLines.join('\n');

      const card = doc.createElement('div');
      card.className = 'explain-code-card';

      const bar = doc.createElement('div');
      bar.className = 'explain-code-bar';

      const langBadge = doc.createElement('span');
      langBadge.className = 'explain-code-lang';
      langBadge.textContent = lang || 'code';
      bar.appendChild(langBadge);

      const actions = doc.createElement('div');
      actions.className = 'explain-code-actions';

      const copyBtn = doc.createElement('button');
      copyBtn.type = 'button';
      copyBtn.className = 'small-btn secondary-btn';
      copyBtn.textContent = 'Copy';
      copyBtn.addEventListener('click', () => {
        if (onCopyCode) onCopyCode(snippet, copyBtn);
      });
      actions.appendChild(copyBtn);

      if ((!lang || lang === 'babble' || lang === 'ba') && onOpenInScratch) {
        const scratchBtn = doc.createElement('button');
        scratchBtn.type = 'button';
        scratchBtn.className = 'small-btn secondary-btn';
        scratchBtn.textContent = 'Open in Scratch';
        scratchBtn.addEventListener('click', () => {
          onOpenInScratch(snippet, code);
        });
        actions.appendChild(scratchBtn);
      }

      bar.appendChild(actions);
      card.appendChild(bar);

      const pre = doc.createElement('pre');
      pre.className = 'explain-pre';
      const codeNode = doc.createElement('code');
      codeNode.textContent = snippet;
      pre.appendChild(codeNode);
      card.appendChild(pre);

      hostEl.appendChild(card);
      continue;
    }

    const heading = /^(#{1,4})\s+(.+)$/.exec(line);
    if (heading) {
      flushPara();
      flushList();
      const level = heading[1].length;
      const h = doc.createElement(level === 1 ? 'h3' : 'h4');
      h.className = level === 1 ? 'explain-h1' : 'explain-h2';
      appendInlineMarkdown(doc, h, heading[2].trim(), onClickCode);
      hostEl.appendChild(h);
      i++;
      continue;
    }

    const bullet = /^\s*[-*]\s+(.+)$/.exec(line);
    if (bullet) {
      flushPara();
      if (!listEl) {
        listEl = doc.createElement('ul');
        listEl.className = 'explain-list';
      }
      const li = doc.createElement('li');
      appendInlineMarkdown(doc, li, bullet[1].trim(), onClickCode);
      listEl.appendChild(li);
      i++;
      continue;
    }

    if (!line.trim()) {
      flushPara();
      flushList();
      i++;
      continue;
    }

    flushList();
    paraLines.push(line.trim());
    i++;
  }
  flushPara();
  flushList();
}
