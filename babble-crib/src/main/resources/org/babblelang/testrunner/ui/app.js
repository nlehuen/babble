(() => {
  'use strict';

  const tokenMeta = document.querySelector('meta[name="babble-test-token"]');
  const token = tokenMeta ? tokenMeta.getAttribute('content') : '';

  const state = {
    snapshot: null,
    statusFilter: 'ALL',
    search: '',
    selectedKey: null,
    pollTimer: null
  };

  const $ = (id) => document.getElementById(id);

  function setConn(kind, label) {
    const dot = $('conn-dot');
    dot.className = 'dot ' + kind;
    $('conn-label').textContent = label;
  }

  async function postJson(url, payload) {
    const res = await fetch(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Babble-Test-Token': token
      },
      body: JSON.stringify(payload || {})
    });
    return res.json();
  }

  async function fetchSnapshot() {
    try {
      const res = await fetch('/api/results', { cache: 'no-store' });
      if (res.ok) {
        applySnapshot(await res.json());
      }
    } catch (_) {
      setConn('offline', 'Disconnected');
    }
  }

  function applySnapshot(snap) {
    state.snapshot = snap;
    render();
  }

  function connectSse() {
    const EventSourceCtor = window.EventSource;
    if (typeof EventSourceCtor === 'undefined') {
      startPolling();
      return;
    }
    const es = new EventSourceCtor('/api/events');
    es.onopen = () => {
      setConn('live', 'Live (SSE)');
      stopPolling();
    };
    es.addEventListener('snapshot', (e) => applySnapshot(JSON.parse(e.data)));
    es.addEventListener('run-finished', (e) => applySnapshot(JSON.parse(e.data)));
    es.addEventListener('run-started', (e) => {
      const info = JSON.parse(e.data);
      $('run-badge').textContent = 'Run #' + info.runId + ' (running)';
      $('progress-fill').style.width = '15%';
    });
    es.addEventListener('file-finished', (e) => {
      const ev = JSON.parse(e.data);
      if (!state.snapshot) return;
      const files = Array.isArray(state.snapshot.files) ? state.snapshot.files.slice() : [];
      const idx = files.findIndex((f) => f.path === ev.file.path);
      if (idx >= 0) files[idx] = ev.file;
      else files.push(ev.file);
      state.snapshot = Object.assign({}, state.snapshot, { files });
      render();
    });
    es.onerror = () => {
      setConn('offline', 'Reconnecting (polling fallback)');
      startPolling();
    };
  }

  function startPolling() {
    if (state.pollTimer) return;
    state.pollTimer = setInterval(fetchSnapshot, 2000);
  }

  function stopPolling() {
    if (!state.pollTimer) return;
    clearInterval(state.pollTimer);
    state.pollTimer = null;
  }

  function matchesFilter(tc) {
    if (state.statusFilter !== 'ALL') {
      if (state.statusFilter === 'FAILED') {
        if (tc.status !== 'FAILED' && tc.status !== 'ERRORED' && tc.status !== 'PARITY_DIVERGENCE' && tc.status !== 'TIMED_OUT') {
          return false;
        }
      } else if (tc.status !== state.statusFilter) {
        return false;
      }
    }
    if (state.search) {
      const q = state.search.toLowerCase();
      return (tc.id || tc.name || '').toLowerCase().includes(q);
    }
    return true;
  }

  function render() {
    const snap = state.snapshot;
    if (!snap) return;

    const sum = snap.summary || {};
    $('run-badge').textContent = 'Run #' + (snap.runId || 0) + ' (' + (snap.state || 'idle') + ')';
    $('stat-passed').textContent = String(sum.passed || 0);
    $('stat-failed').textContent = String(sum.failed || 0);
    $('stat-skipped').textContent = String(sum.skipped || 0);
    $('stat-errored').textContent = String(sum.errored || 0);
    $('stat-duration').textContent = String(snap.durationMs || 0) + ' ms';
    $('stat-modes').textContent = 'modes: ' + ((snap.modes || []).join(', ') || 'O1');
    const trig = Array.isArray(snap.triggeredBy) ? snap.triggeredBy : [];
    $('trigger-info').textContent = trig.length ? ('Trigger: ' + trig.join(', ')) : '';

    const total = Math.max(1, (sum.tests || 0));
    const done = (sum.passed || 0) + (sum.failed || 0) + (sum.skipped || 0) + (sum.errored || 0);
    const fill = $('progress-fill');
    fill.style.width = Math.min(100, Math.round((done / total) * 100)) + '%';
    fill.className = 'progress-fill' + ((sum.failed || 0) + (sum.errored || 0) > 0 ? ' has-fail' : '');

    const tree = $('tree-pane');
    tree.replaceChildren();
    let selectedObj = null;

    for (const file of (snap.files || [])) {
      const card = document.createElement('div');
      card.className = 'file-card';

      const hdr = document.createElement('div');
      hdr.className = 'file-hdr';
      const left = document.createElement('div');
      const pill = document.createElement('span');
      pill.className = 'status-pill ' + file.status;
      pill.textContent = file.status;
      left.appendChild(pill);
      left.appendChild(document.createTextNode(file.path));
      const right = document.createElement('span');
      right.className = 'muted';
      right.textContent = (file.durationMs || 0) + ' ms';
      hdr.appendChild(left);
      hdr.appendChild(right);
      card.appendChild(hdr);

      for (const ce of (file.compileErrors || [])) {
        const row = document.createElement('div');
        row.className = 'test-row';
        const p = document.createElement('span');
        p.className = 'status-pill ERRORED';
        p.textContent = 'COMPILE';
        row.appendChild(p);
        row.appendChild(document.createTextNode(ce.message || 'Compile error'));
        card.appendChild(row);
      }

      let visibleRows = (file.compileErrors || []).length;
      for (const suite of (file.suites || [])) {
        for (const tc of (suite.tests || [])) {
          if (!matchesFilter(tc)) continue;
          visibleRows++;
          const key = file.path + '::' + (tc.id || tc.name);
          const row = document.createElement('div');
          row.className = 'test-row' + (state.selectedKey === key ? ' selected' : '');
          const l = document.createElement('div');
          const sp = document.createElement('span');
          sp.className = 'status-pill ' + tc.status;
          sp.textContent = tc.status;
          l.appendChild(sp);
          l.appendChild(document.createTextNode(tc.id || tc.name));
          const r = document.createElement('span');
          r.className = 'muted';
          r.textContent = (tc.durationMs || 0) + ' ms';
          row.appendChild(l);
          row.appendChild(r);
          row.addEventListener('click', () => {
            state.selectedKey = key;
            render();
          });
          card.appendChild(row);
          if (state.selectedKey === key) {
            selectedObj = { file, suite, tc };
          }
        }
      }

      if (visibleRows > 0 || state.statusFilter === 'ALL') {
        tree.appendChild(card);
      }
    }

    renderDetail(selectedObj);
  }

  function renderDetail(sel) {
    const pane = $('detail-pane');
    pane.replaceChildren();
    if (!sel) {
      const empty = document.createElement('div');
      empty.className = 'empty-detail';
      empty.textContent = 'Select a test case to inspect failures, diffs, stack traces, and logs.';
      pane.appendChild(empty);
      return;
    }

    const { file, tc } = sel;
    const h2 = document.createElement('h2');
    h2.textContent = tc.id || tc.name;
    pane.appendChild(h2);

    const meta = document.createElement('div');
    meta.className = 'muted';
    meta.textContent = file.path + ' • ' + tc.status + ' • ' + (tc.durationMs || 0) + ' ms';
    pane.appendChild(meta);

    for (const fi of (tc.failures || [])) {
      const box = document.createElement('div');
      box.className = 'failure-box';
      const head = document.createElement('strong');
      head.textContent = '[' + fi.kind + '] ' + (fi.message || '');
      box.appendChild(head);

      if (fi.diff) {
        const pre = document.createElement('pre');
        pre.className = 'code-block';
        for (const line of fi.diff.split(/\r?\n/)) {
          const span = document.createElement('div');
          if (line.startsWith('+')) span.className = 'diff-add';
          else if (line.startsWith('-')) span.className = 'diff-del';
          span.textContent = line;
          pre.appendChild(span);
        }
        box.appendChild(pre);
      } else if (fi.expected !== undefined || fi.actual !== undefined) {
        const pre = document.createElement('pre');
        pre.className = 'code-block';
        pre.textContent = 'expected: ' + fi.expected + '\nactual:   ' + fi.actual;
        box.appendChild(pre);
      }

      if (fi.kind === 'SNAPSHOT_MISMATCH' && fi.snapshotPath) {
        const btn = document.createElement('button');
        btn.className = 'btn primary';
        btn.style.marginTop = '8px';
        btn.textContent = 'Update Snapshot';
        btn.addEventListener('click', () => {
          postJson('/api/snapshots/update', {
            testFile: file.path,
            snapshotPath: fi.snapshotPath
          });
        });
        box.appendChild(btn);
      }

      if (Array.isArray(fi.stackTrace) && fi.stackTrace.length > 0) {
        const pre = document.createElement('pre');
        pre.className = 'code-block';
        pre.textContent = fi.stackTrace
          .map((fr) => 'at ' + fr.function + ' (' + fr.file + ':' + fr.line + ')')
          .join('\n');
        box.appendChild(pre);
      }
      pane.appendChild(box);
    }

    if (Array.isArray(tc.logs) && tc.logs.length > 0) {
      const h3 = document.createElement('h3');
      h3.textContent = 'Logs';
      pane.appendChild(h3);
      const pre = document.createElement('pre');
      pre.className = 'code-block';
      pre.textContent = tc.logs.join('\n');
      pane.appendChild(pre);
    }
  }

  $('btn-run-all').addEventListener('click', () => postJson('/api/rerun', { scope: 'all' }));
  $('btn-run-failed').addEventListener('click', () => postJson('/api/rerun', { scope: 'failed' }));
  $('btn-theme').addEventListener('click', () => document.body.classList.toggle('light'));
  $('search-input').addEventListener('input', (e) => {
    state.search = e.target.value;
    render();
  });

  for (const pill of document.querySelectorAll('.pill')) {
    pill.addEventListener('click', () => {
      for (const p of document.querySelectorAll('.pill')) p.classList.remove('active');
      pill.classList.add('active');
      state.statusFilter = pill.getAttribute('data-status') || 'ALL';
      render();
    });
  }

  document.addEventListener('keydown', (e) => {
    if (document.activeElement === $('search-input')) {
      if (e.key === 'Escape') {
        $('search-input').blur();
      }
      return;
    }
    if (e.key === '/') {
      e.preventDefault();
      $('search-input').focus();
    } else if (e.key === 'a') {
      postJson('/api/rerun', { scope: 'all' });
    } else if (e.key === 'f') {
      postJson('/api/rerun', { scope: 'failed' });
    }
  });

  fetchSnapshot();
  connectSse();
})();
