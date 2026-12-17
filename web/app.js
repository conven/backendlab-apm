(() => {
  'use strict';
  const WINDOW_MS = 5 * 60 * 1000;
  const MAX_POINTS = 100000;
  const MAX_LIST = 500;
  const N_PLUS_ONE = 5;
  const ALL = '*';
  const OK = '#2f6fde';
  const ERR = '#e5484d';
  // 에러 빨강과 헷갈리지 않는 WAS 구분 색
  const PALETTE = ['#2f6fde', '#0f9d8a', '#8b5cf6', '#f08c00', '#475569', '#7c8b1a', '#0891b2', '#a16207'];
  // 정적 파일 확장자. .html/.do 등은 컨트롤러가 처리하는 경우가 많아 넣지 않는다
  const STATIC_RE = /\.(css|js|mjs|map|png|jpe?g|gif|svg|ico|webp|avif|bmp|woff2?|ttf|otf|eot)$/i;

  const $ = (id) => document.getElementById(id);
  const canvas = $('chart'), ctx = canvas.getContext('2d'), tip = $('tip');
  const state = {
    was: null, points: [], ids: new Set(), es: null, hover: null, layout: null,
    wasList: [], colors: {},
    paused: null,     // { at } : 멈춘 시각. 이후 들어온 요청은 "새 요청" 으로 센다
    sel: null,        // 드래그로 고른 영역 { t0, t1, m0, m1 } (데이터 좌표)
    drag: null,       // 드래그 중 화면 좌표
    rows: [],         // 목록에 보이는 요청
    detailKey: null,
  };

  // 모든 텍스트는 textContent 로 넣는다 (SQL, 로그, 예외 메시지 이스케이프)
  const el = (tag, cls, text) => {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  };
  const keyOf = (r) => r.w + '/' + r.id;
  const wasName = (id) => (state.wasList.find((w) => w.id === id) || { name: id }).name;
  const isBatch = (r) => r.k === 'batch';
  const isStatic = (r) => !isBatch(r) && STATIC_RE.test(r.u);
  const viewNow = () => (state.paused ? state.paused.at : Date.now());

  // ---------------------------------------------------------------- WAS 목록
  async function loadWas() {
    try {
      const list = await (await fetch('/api/was', { cache: 'no-store' })).json();
      state.wasList = list;
      list.forEach((w) => {
        if (!state.colors[w.id]) state.colors[w.id] = PALETTE[Object.keys(state.colors).length % PALETTE.length];
      });
      const sel = $('was');
      const prev = sel.value || localStorage.getItem('apm.was');
      sel.textContent = '';
      const running = list.filter((w) => w.running).length;
      const all = el('option', null, 'All WAS (' + running + ' running)');
      all.value = ALL;
      sel.appendChild(all);
      for (const w of list) {
        const o = el('option', null, (w.running ? '● ' : '○ ') + w.name + (w.running ? '' : ' (stopped)'));
        o.value = w.id;
        sel.appendChild(o);
      }
      const keep = prev === ALL || list.some((w) => w.id === prev);
      const pick = keep ? prev : running > 1 ? ALL : (list.find((w) => w.running) || list[0] || {}).id;
      if (pick) sel.value = pick;
      if (pick && pick !== state.was) connect(pick);
      renderLegend();
    } catch (e) { /* 서버가 다시 뜰 때까지 대기 */ }
  }

  function renderLegend() {
    const box = $('wasLegend');
    box.textContent = '';
    $('legendOk').hidden = state.was === ALL;
    if (state.was !== ALL) return;
    for (const w of state.wasList) {
      const s = el('span');
      const i = el('i');
      i.style.background = state.colors[w.id];
      s.appendChild(i);
      s.appendChild(document.createTextNode(w.name + (w.running ? '' : ' (stopped)')));
      box.appendChild(s);
    }
  }

  // ---------------------------------------------------------------- 실시간 스트림 (SSE)
  function connect(was) {
    if (state.es) state.es.close();
    state.was = was;
    localStorage.setItem('apm.was', was);
    state.points = [];
    state.ids.clear();
    resume();
    renderLegend();
    openStream(Date.now() - WINDOW_MS);
  }

  function openStream(since) {
    const es = new EventSource('/api/stream?was=' + encodeURIComponent(state.was) + '&since=' + since);
    state.es = es;
    es.onopen = () => setConn(true);
    es.onmessage = (ev) => {
      let arr;
      try { arr = JSON.parse(ev.data); } catch (e) { return; }
      for (const r of arr) {
        const k = keyOf(r);
        if (state.ids.has(k)) continue;
        state.ids.add(k);
        state.points.push(r);
      }
      if (state.points.length > MAX_POINTS) {
        const cut = state.points.splice(0, state.points.length - MAX_POINTS);
        cut.forEach((r) => state.ids.delete(keyOf(r)));
      }
      updateStats();
    };
    es.onerror = () => {
      setConn(false);
      // 재연결 시 이미 받은 것 이후부터 다시 받는다 (중복은 id로 거른다)
      es.close();
      const last = state.points.length ? state.points[state.points.length - 1].ts : Date.now() - WINDOW_MS;
      setTimeout(() => { if (state.es === es) openStream(Math.max(last - 5000, Date.now() - WINDOW_MS)); }, 2000);
    };
  }

  function setConn(on) {
    $('conn').className = 'conn ' + (on ? 'on' : 'off');
    $('connText').textContent = on ? 'Live' : 'Disconnected';
  }

  // ---------------------------------------------------------------- 필터
  function passes(r) {
    if ($('errorsOnly').checked && !r.e) return false;
    if (!$('showStatic').checked && !r.e && isStatic(r)) return false; // 정적 파일은 기본으로 숨기되 에러는 보인다
    if (!$('showBatch').checked && isBatch(r)) return false;
    const q = $('search').value.trim().toLowerCase();
    return !q || r.u.toLowerCase().includes(q);
  }

  function visible() {
    const now = viewNow(), from = now - WINDOW_MS;
    return state.points.filter((r) => r.ts >= from && r.ts <= now && passes(r));
  }

  function updateStats() {
    const v = visible();
    $('stCount').textContent = v.length.toLocaleString();
    $('stErr').textContent = v.filter((r) => r.e).length.toLocaleString();
    if (!v.length) {
      $('stAvg').textContent = $('stP95').textContent = $('stMax').textContent = '-';
    } else {
      const ms = v.map((r) => r.ms).sort((a, b) => a - b);
      $('stAvg').textContent = fmtMs(ms.reduce((a, b) => a + b, 0) / ms.length);
      $('stP95').textContent = fmtMs(ms[Math.min(ms.length - 1, Math.floor(ms.length * 0.95))]);
      $('stMax').textContent = fmtMs(ms[ms.length - 1]);
    }
    const btn = $('liveBtn');
    if (state.paused) {
      const n = state.points.filter((r) => r.ts > state.paused.at && passes(r)).length;
      btn.textContent = (n ? n.toLocaleString() + ' new requests · ' : 'Paused · ') + 'Back to live';
      btn.hidden = false;
    } else {
      btn.hidden = true;
    }
  }

  // ---------------------------------------------------------------- 멈춤 / 실시간
  function pause() {
    if (!state.paused) state.paused = { at: Date.now() };
    updateStats();
  }

  function resume() {
    state.paused = null;
    state.sel = null;
    state.rows = [];
    state.detailKey = null;
    $('panel').hidden = true;
    updateStats();
  }

  // ---------------------------------------------------------------- 분포도
  function niceMax(v) {
    const m = Math.max(v, 100);
    const p = Math.pow(10, Math.floor(Math.log10(m)));
    for (const s of [1, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10]) if (s * p >= m * 1.05) return s * p;
    return 10 * p;
  }

  function inSel(r, yMax) {
    const s = state.sel;
    if (!s) return true;
    const ms = Math.min(r.ms, yMax * 1.0001);
    return r.ts >= s.t0 && r.ts <= s.t1 && ms >= s.m0 && (ms <= s.m1 || (s.top && r.ms > yMax));
  }

  function draw() {
    const dpr = window.devicePixelRatio || 1;
    const w = canvas.clientWidth, h = canvas.clientHeight;
    if (!w || !h) return;
    if (canvas.width !== w * dpr || canvas.height !== h * dpr) { canvas.width = w * dpr; canvas.height = h * dpr; }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    const pad = { l: 62, r: 14, t: 10, b: 28 };
    const pw = w - pad.l - pad.r, ph = h - pad.t - pad.b;
    const now = viewNow(), from = now - WINDOW_MS;
    const pts = visible();
    const ySel = $('yMax').value;
    const yMax = ySel === 'auto' ? niceMax(pts.reduce((m, r) => Math.max(m, r.ms), 0)) : Number(ySel);
    const X = (t) => pad.l + ((t - from) / WINDOW_MS) * pw;
    const Y = (ms) => pad.t + ph - (Math.min(ms, yMax) / yMax) * ph;
    const T = (x) => from + ((x - pad.l) / pw) * WINDOW_MS;
    const M = (y) => ((pad.t + ph - y) / ph) * yMax;
    state.layout = { X, Y, T, M, pad, pw, ph, yMax };

    // 축과 눈금
    ctx.font = '11px -apple-system, Segoe UI, sans-serif';
    ctx.fillStyle = '#6b7280'; ctx.strokeStyle = '#eceef2'; ctx.lineWidth = 1;
    ctx.textAlign = 'right'; ctx.textBaseline = 'middle';
    for (let i = 0; i <= 5; i++) {
      const v = (yMax / 5) * i, y = Math.round(Y(v)) + 0.5;
      ctx.beginPath(); ctx.moveTo(pad.l, y); ctx.lineTo(pad.l + pw, y); ctx.stroke();
      ctx.fillText(fmtMs(v), pad.l - 8, y);
    }
    ctx.textAlign = 'center'; ctx.textBaseline = 'top';
    const step = 30 * 1000;
    for (let t = Math.ceil(from / step) * step; t <= now; t += step) {
      const x = Math.round(X(t)) + 0.5;
      ctx.beginPath(); ctx.moveTo(x, pad.t); ctx.lineTo(x, pad.t + ph); ctx.stroke();
      if (t % 60000 === 0) ctx.fillText(fmtTime(t), x, pad.t + ph + 7);
    }
    ctx.strokeStyle = '#c9ced6';
    ctx.beginPath(); ctx.moveTo(pad.l + 0.5, pad.t); ctx.lineTo(pad.l + 0.5, pad.t + ph); ctx.lineTo(pad.l + pw, pad.t + ph + 0.5); ctx.stroke();

    // 점: 정상 먼저, 에러는 위에 빨갛게. 배치는 네모, Y max 를 넘으면 맨 위에 ▲
    const mark = (r) => {
      const x = X(r.ts);
      ctx.beginPath();
      if (r.ms > yMax) {
        const y = pad.t + 1;
        ctx.moveTo(x, y); ctx.lineTo(x - 4, y + 7); ctx.lineTo(x + 4, y + 7); ctx.closePath();
      } else if (isBatch(r)) {
        ctx.rect(x - 3.5, Y(r.ms) - 3.5, 7, 7);
      } else {
        ctx.arc(x, Y(r.ms), 3, 0, Math.PI * 2);
      }
      ctx.fill();
    };
    const allMode = state.was === ALL;
    for (const errPass of [false, true]) {
      for (const r of pts) {
        if (!!r.e !== errPass) continue;
        const selected = inSel(r, yMax);
        ctx.globalAlpha = (errPass ? 0.9 : allMode ? 0.7 : 0.55) * (selected ? 1 : 0.18);
        ctx.fillStyle = errPass ? ERR : allMode ? (state.colors[r.w] || OK) : OK;
        mark(r);
      }
    }
    ctx.globalAlpha = 1;

    // 선택 영역
    let rect = null;
    if (state.drag && state.drag.moved) {
      const d = state.drag;
      rect = [Math.min(d.x0, d.x1), Math.min(d.y0, d.y1), Math.abs(d.x1 - d.x0), Math.abs(d.y1 - d.y0)];
    } else if (state.sel) {
      const s = state.sel;
      const top = s.top ? pad.t : Y(s.m1);
      rect = [X(s.t0), top, X(s.t1) - X(s.t0), Y(s.m0) - top];
    }
    if (rect) {
      ctx.fillStyle = 'rgba(47,111,222,0.08)'; ctx.strokeStyle = 'rgba(47,111,222,0.8)';
      ctx.setLineDash([4, 3]);
      ctx.fillRect(rect[0], rect[1], rect[2], rect[3]);
      ctx.strokeRect(rect[0] + 0.5, rect[1] + 0.5, rect[2], rect[3]);
      ctx.setLineDash([]);
    }

    // 상세를 보고 있는 요청과 마우스가 올라간 요청 표시
    const ring = (r, color, rad) => {
      if (!r) return;
      ctx.strokeStyle = color; ctx.lineWidth = 2;
      ctx.beginPath(); ctx.arc(X(r.ts), r.ms > yMax ? pad.t + 5 : Y(r.ms), rad, 0, Math.PI * 2); ctx.stroke();
    };
    ring(state.points.find((r) => keyOf(r) === state.detailKey), '#1f2328', 7);
    ring(state.hover, '#1f2328', 5.5);
    ctx.lineWidth = 1;
    $('empty').hidden = pts.length > 0;
  }

  // ---------------------------------------------------------------- 마우스: 툴팁, 클릭, 드래그
  function nearest(mx, my) {
    const L = state.layout;
    if (!L) return null;
    let best = null, bd = 64;
    for (const r of visible()) {
      const y = r.ms > L.yMax ? L.pad.t + 5 : L.Y(r.ms);
      const dx = L.X(r.ts) - mx, dy = y - my, d = dx * dx + dy * dy;
      if (d < bd || (d === bd && r.e)) { bd = d; best = r; }
    }
    return best;
  }

  const localPos = (ev) => {
    const rect = canvas.getBoundingClientRect();
    return [ev.clientX - rect.left, ev.clientY - rect.top, rect];
  };

  canvas.addEventListener('mousedown', (ev) => {
    if (ev.button !== 0) return;
    const [x, y] = localPos(ev);
    state.drag = { x0: x, y0: y, x1: x, y1: y, moved: false };
    ev.preventDefault();
  });

  window.addEventListener('mousemove', (ev) => {
    const d = state.drag;
    if (!d) return;
    const [x, y] = localPos(ev);
    d.x1 = x; d.y1 = y;
    if (Math.abs(x - d.x0) + Math.abs(y - d.y0) > 5) d.moved = true;
    if (d.moved) { tip.hidden = true; state.hover = null; }
  });

  window.addEventListener('mouseup', (ev) => {
    const d = state.drag;
    if (!d) return;
    state.drag = null;
    const L = state.layout;
    if (!L) return;
    if (d.moved) {
      const x0 = Math.max(L.pad.l, Math.min(d.x0, d.x1)), x1 = Math.min(L.pad.l + L.pw, Math.max(d.x0, d.x1));
      const y0 = Math.min(d.y0, d.y1), y1 = Math.max(d.y0, d.y1);
      state.sel = { t0: L.T(x0), t1: L.T(x1), m0: Math.max(0, L.M(y1)), m1: L.M(y0), top: y0 <= L.pad.t + 8 };
      pause();
      const yMax = L.yMax;
      state.rows = visible().filter((r) => inSel(r, yMax));
      renderList();
    } else {
      const r = nearest(d.x0, d.y0);
      if (r) {
        pause();
        openDetail(r);
      }
    }
  });

  canvas.addEventListener('mousemove', (ev) => {
    if (state.drag) return;
    const [mx, my, rect] = localPos(ev);
    const best = nearest(mx, my);
    state.hover = best;
    canvas.style.cursor = best ? 'pointer' : 'crosshair';
    if (!best) { tip.hidden = true; return; }
    tip.textContent = '';
    const line = (text, cls) => tip.appendChild(el('div', cls, text));
    if (state.was === ALL) line(wasName(best.w), 'w');
    line((isBatch(best) ? '' : best.m + ' ') + best.u + (best.q ? '?' + best.q : ''));
    line(fmtMs(best.ms) + (isBatch(best) ? ' · batch' : ' · ' + best.s) + ' · ' + fmtTime(best.ts, true));
    if (best.sc) line('SQL ' + best.sc + ' (' + fmtMs(best.st) + ')' + (best.n1 ? ' · N+1 suspected' : ''));
    if (best.x) line(best.x, 'e');
    tip.hidden = false;
    const tx = Math.min(mx + 14, rect.width - tip.offsetWidth - 4);
    const ty = my + 14 + tip.offsetHeight > rect.height ? my - tip.offsetHeight - 10 : my + 14;
    tip.style.left = tx + 'px'; tip.style.top = ty + 'px';
  });
  canvas.addEventListener('mouseleave', () => { state.hover = null; tip.hidden = true; });

  // ---------------------------------------------------------------- 요청 목록
  function renderList() {
    const sort = $('sort').value;
    const rows = state.rows.slice().sort((a, b) =>
      sort === 'ts' ? b.ts - a.ts : sort === 'sql' ? (b.st || 0) - (a.st || 0) : b.ms - a.ms);
    $('panel').hidden = false;
    $('listPane').hidden = false;
    const errs = rows.filter((r) => r.e).length;
    $('listTitle').textContent = rows.length.toLocaleString() + ' requests selected' + (errs ? ' · ' + errs + ' errors' : '')
      + (rows.length > MAX_LIST ? ' (showing ' + MAX_LIST + ')' : '');
    const table = $('list');
    table.textContent = '';
    const head = el('tr');
    const cols = ['Time'].concat(state.was === ALL ? ['WAS'] : [], ['Request', 'Status', 'Duration', 'SQL', 'Logs', '']);
    cols.forEach((c) => head.appendChild(el('th', null, c)));
    table.appendChild(el('thead')).appendChild(head);
    const body = table.appendChild(el('tbody'));
    for (const r of rows.slice(0, MAX_LIST)) {
      const tr = el('tr', r.e ? 'err' : '');
      if (keyOf(r) === state.detailKey) tr.classList.add('active');
      tr.appendChild(el('td', null, fmtTime(r.ts, true)));
      if (state.was === ALL) {
        const td = el('td');
        const dot = el('span', 'wdot');
        dot.style.background = state.colors[r.w] || OK;
        td.appendChild(dot);
        td.appendChild(document.createTextNode(wasName(r.w)));
        tr.appendChild(td);
      }
      const url = el('td', 'url', (isBatch(r) ? '' : r.m + ' ') + r.u + (r.q ? '?' + r.q : ''));
      url.title = url.textContent;
      tr.appendChild(url);
      tr.appendChild(el('td', 'st', isBatch(r) ? 'batch' : String(r.s)));
      tr.appendChild(el('td', 'num', fmtMs(r.ms)));
      tr.appendChild(el('td', 'num', r.sc ? r.sc + ' · ' + fmtMs(r.st) : ''));
      tr.appendChild(el('td', 'num', r.lc ? String(r.lc) : ''));
      const flags = el('td');
      if (r.n1) flags.appendChild(el('span', 'badge warn', 'N+1'));
      if (r.e) flags.appendChild(el('span', 'badge err', 'Error'));
      tr.appendChild(flags);
      tr.addEventListener('click', () => {
        body.querySelectorAll('tr.active').forEach((x) => x.classList.remove('active'));
        tr.classList.add('active');
        openDetail(r);
      });
      body.appendChild(tr);
    }
    if (!rows.length) {
      $('detail').textContent = '';
      $('detail').appendChild(el('div', 'muted pad', 'No requests in the selected area.'));
    } else if (!state.detailKey) {
      openDetail(rows[0]);
      const first = body.querySelector('tr');
      if (first) first.classList.add('active');
    }
  }

  // ---------------------------------------------------------------- 상세
  async function openDetail(r) {
    state.detailKey = keyOf(r);
    $('panel').hidden = false;
    if (!state.sel) $('listPane').hidden = true;
    const box = $('detail');
    box.textContent = '';
    box.appendChild(el('div', 'muted pad', 'Loading…'));
    let full = null;
    try {
      const res = await fetch('/api/request?was=' + encodeURIComponent(r.w) + '&id=' + encodeURIComponent(r.id) + '&ts=' + r.ts, { cache: 'no-store' });
      if (res.ok) full = await res.json();
    } catch (e) { /* 아래에서 안내 */ }
    if (state.detailKey !== keyOf(r)) return; // 그새 다른 요청을 골랐다
    renderDetail(full || Object.assign({ d: null }, r), r);
  }

  function renderDetail(full, r) {
    const box = $('detail');
    box.textContent = '';
    const d = full.d || { sql: [], log: [] };
    const sqls = d.sql || [], logs = d.log || [];

    const head = box.appendChild(el('div', 'd-head'));
    const title = head.appendChild(el('div', 'd-title', (isBatch(r) ? '' : r.m + ' ') + r.u + (r.q ? '?' + r.q : '')));
    if (isBatch(r)) title.appendChild(el('span', 'badge batch', 'Batch'));
    if (r.e) title.appendChild(el('span', 'badge err', d.err && d.err.handled ? 'Handled error' : 'Error'));
    if (r.n1) title.appendChild(el('span', 'badge warn', 'N+1 suspected'));
    const meta = head.appendChild(el('div', 'd-meta'));
    const add = (t) => meta.appendChild(el('span', null, t));
    add(fmtMs(r.ms));
    if (!isBatch(r)) add('Status ' + r.s);
    add(new Date(r.ts).toLocaleString());
    if (state.was === ALL) add(wasName(r.w));
    if (r.th) add('Thread ' + r.th);
    if (r.async) add('Async (partial)');
    if (!full.d) {
      box.appendChild(el('div', 'muted pad', 'Detail is not available for this request.'));
      return;
    }

    const tabs = box.appendChild(el('div', 'tabs'));
    const body = box.appendChild(el('div', 'tab-body'));
    const flow = d.flow || [];
    const defs = [
      ['flow', 'Flow (' + (flow.length + (d.flowDrop || 0)) + ')', () => renderFlow(body, flow, sqls, logs, d, r)],
      ['sql', 'SQL (' + (r.sc || 0) + ')', () => renderSql(body, sqls, d, r)],
      ['log', 'Logs (' + (r.lc || 0) + ')', () => renderLogs(body, logs, d)],
      ['err', 'Error', () => renderError(body, d.err)],
    ];
    const pick = flow.length ? 'flow' : d.err ? 'err' : sqls.length ? 'sql' : logs.length ? 'log' : 'sql';
    const buttons = {};
    const show = (id) => {
      Object.keys(buttons).forEach((k) => buttons[k].classList.toggle('on', k === id));
      body.textContent = '';
      defs.find((x) => x[0] === id)[2]();
    };
    for (const [id, label] of defs) {
      const b = tabs.appendChild(el('button', null, label));
      if (id === 'err' && !d.err) b.disabled = true;
      b.addEventListener('click', () => show(id));
      buttons[id] = b;
    }
    show(pick);
  }

  function renderSql(body, sqls, d, r) {
    if (!sqls.length) { body.appendChild(el('div', 'muted', 'No SQL in this request.')); return; }
    // 같은 SQL 이 5회 이상이면 N+1 의심
    const groups = new Map();
    for (const s of sqls) {
      const g = groups.get(s.q) || { n: 0, ms: 0 };
      g.n++; g.ms += s.ms;
      groups.set(s.q, g);
    }
    const repeated = [...groups.entries()].filter(([, g]) => g.n >= N_PLUS_ONE).sort((a, b) => b[1].n - a[1].n);
    if (repeated.length) {
      const b = body.appendChild(el('div', 'banner'));
      b.appendChild(el('div', null, 'N+1 suspected: the same SQL ran ' + repeated[0][1].n + ' times.'));
      for (const [q, g] of repeated.slice(0, 3)) {
        const line = b.appendChild(el('div'));
        line.appendChild(el('b', null, '× ' + g.n + ' · ' + fmtMs(g.ms) + '  '));
        line.appendChild(el('code', null, q.length > 160 ? q.slice(0, 160) + '…' : q));
      }
    }
    if (!sqls.some((s) => s.p) && sqls.some((s) => s.q && s.q.includes('?'))) {
      body.appendChild(el('div', 'hint-line', 'Bind values are off for this server (-Dbackendlab.apm.bind=false).'));
    }
    if (d.sqlDrop) body.appendChild(el('div', 'banner', d.sqlDrop + ' more SQL statements were counted but not stored (limit 500).'));
    const total = Math.max(r.ms, 0.01);
    const slowCut = sqls.map((s) => s.ms).sort((a, b) => b - a)[Math.min(2, sqls.length - 1)];
    const res = d.res || {};
    for (const s of sqls) {
      const slow = s.ms >= Math.max(10, slowCut) || s.ms >= total * 0.3;
      const row = body.appendChild(el('div', 'sql-row' + (s.x ? ' err' : slow ? ' slow' : '')));
      const meta = row.appendChild(el('div', 'sql-meta'));
      meta.appendChild(el('span', 'dur', fmtMs(s.ms)));
      const bar = meta.appendChild(el('span', 'dbar'));
      bar.appendChild(el('i')).style.width = Math.max(1, Math.min(100, (s.ms / total) * 100)) + '%';
      meta.appendChild(el('span', null, '+' + fmtMs(s.o)));
      if (s.mid) {
        const m = meta.appendChild(el('span', 'mid', s.mid));
        if (res[s.mid]) m.title = res[s.mid];
      }
      if ((groups.get(s.q) || {}).n >= N_PLUS_ONE) meta.appendChild(el('span', 'badge warn', '× ' + groups.get(s.q).n));
      if (s.p && s.p.length) {
        const copy = meta.appendChild(el('button', 'copy', 'Copy SQL with values'));
        copy.title = 'Replace each ? with its bound value and copy';
        copy.addEventListener('click', (e) => {
          e.stopPropagation();
          copyText(fillSql(s.q, s.p)).then((ok) => {
            copy.textContent = ok ? 'Copied' : 'Copy failed';
            setTimeout(() => { copy.textContent = 'Copy SQL with values'; }, 1500);
          });
        });
      }
      row.appendChild(el('pre', 'code', s.q));
      if (s.p && s.p.length) {
        const pv = row.appendChild(el('div', 'params'));
        s.p.forEach((v, i) => {
          const item = pv.appendChild(el('span', 'param'));
          item.appendChild(el('i', null, '[' + (i + 1) + ']'));
          item.appendChild(document.createTextNode(' ' + (v == null ? '(not set)' : v)));
        });
      }
      if (s.x) row.appendChild(el('div', 'x', s.x));
    }
  }

  // ---------------------------------------------------------------- 흐름 (메서드 트리)
  const FLOW_GROUP_MIN = 3;

  /** 전위 순서 노드(dp=깊이)와 SQL·경고 로그를 시간순 트리로 만든다. */
  function buildFlowTree(flow, sqls, logs) {
    const root = { kids: [], ms: 0 };
    const nodes = flow.map((n, i) => ({ type: 'node', i, n, kids: [], self: n.ms }));
    const stack = [root];
    for (const node of nodes) {
      while (stack.length > node.n.dp + 1) stack.pop();
      const parent = stack[stack.length - 1];
      parent.kids.push(node);
      if (parent.type === 'node') parent.self -= node.n.ms;
      stack.push(node);
    }
    const leafTo = (f) => (f != null && nodes[f] ? nodes[f] : root);
    sqls.forEach((s, i) => leafTo(s.f).kids.push({ type: 'sql', i, s, o: s.o }));
    logs.forEach((l) => {
      if (/^(WARN|ERROR|FATAL)$/.test(l.lv || '')) leafTo(l.f).kids.push({ type: 'log', l, o: l.o });
    });
    const at = (k) => (k.type === 'node' ? k.n.o : k.o);
    const sortKids = (p) => {
      p.kids.sort((a, b) => at(a) - at(b));
      p.kids.forEach((k) => k.kids && sortKids(k));
    };
    sortKids(root);
    return { root, nodes };
  }

  /** 연속으로 같은 메서드를 부른 형제(N+1 반복 등)는 한 줄로 묶는다. */
  function groupKids(kids) {
    const out = [];
    for (let i = 0; i < kids.length;) {
      const k = kids[i];
      if (k.type === 'node') {
        let j = i + 1;
        while (j < kids.length && kids[j].type === 'node' && kids[j].n.c === k.n.c && kids[j].n.m === k.n.m) j++;
        if (j - i >= FLOW_GROUP_MIN) {
          const items = kids.slice(i, j);
          out.push({ type: 'group', items, n: k.n, ms: items.reduce((a, x) => a + x.n.ms, 0) });
          i = j;
          continue;
        }
      }
      out.push(k);
      i++;
    }
    return out;
  }

  function renderFlow(body, flow, sqls, logs, d, r) {
    if (!flow.length) {
      body.appendChild(el('div', 'muted', 'No application methods were traced in this request. '
        + 'Classes with @Controller, @Service, @Repository or @Component are traced; '
        + 'for classes without them, add -Dbackendlab.apm.packages=com.your.package to the VM options.'));
      return;
    }
    if (d.flowDrop) body.appendChild(el('div', 'banner', d.flowDrop + ' more method calls were counted but not stored (limit 1000).'));
    const { root } = buildFlowTree(flow, sqls, logs);
    const total = Math.max(r.ms, 0.01);
    // 자기 시간(자식 메서드 제외)이 가장 큰 곳과, 전체의 20% 이상인 곳을 느린 곳으로 강조
    const selfs = [];
    (function walk(p) { p.kids.forEach((k) => { if (k.type === 'node') { selfs.push(k); walk(k); } }); })(root);
    const hottest = selfs.reduce((a, b) => (b.self > (a ? a.self : -1) ? b : a), null);
    const hotCut = Math.max(5, total * 0.2);

    const legend = body.appendChild(el('div', 'flow-legend'));
    legend.appendChild(el('span', null, 'Total / self time per method · '));
    legend.appendChild(el('span', 'hot-key', 'slow'));
    legend.appendChild(el('span', null, ' · '));
    legend.appendChild(el('span', 'err-key', 'threw'));
    const list = body.appendChild(el('div', 'flow'));

    const bar = (o, ms) => {
      const b = el('span', 'fbar');
      const i = b.appendChild(el('i'));
      i.style.left = Math.min(100, (o / total) * 100) + '%';
      i.style.width = Math.max(0.5, Math.min(100, (ms / total) * 100)) + '%';
      return b;
    };
    const shortType = (c) => (c || '').split('.').pop();

    function addRow(container, depth, cls) {
      const row = container.appendChild(el('div', 'frow ' + (cls || '')));
      row.style.paddingLeft = 6 + depth * 16 + 'px';
      return row;
    }

    function renderKids(container, kids, depth) {
      for (const k of groupKids(kids)) {
        if (k.type === 'node') renderNode(container, k, depth);
        else if (k.type === 'group') renderGroup(container, k, depth);
        else if (k.type === 'sql') renderSqlLeaf(container, k, depth);
        else renderLogLeaf(container, k, depth);
      }
    }

    function renderNode(container, k, depth) {
      const n = k.n;
      const hot = k === hottest || k.self >= hotCut;
      const row = addRow(container, depth, (n.x ? 'threw' : n.xp ? 'passed' : '') + (hot ? ' hot' : ''));
      const tog = row.appendChild(el('span', 'tog', k.kids.length ? '▾' : ''));
      const name = row.appendChild(el('span', 'fname'));
      name.appendChild(el('b', null, shortType(n.c)));
      name.appendChild(document.createTextNode('.' + n.m));
      name.title = n.c + '.' + n.m;
      if (k === hottest && k.self > 0) row.appendChild(el('span', 'badge warn', 'slowest'));
      if (n.xp) row.appendChild(el('span', 'xp', '↑ exception passed through'));
      row.appendChild(el('span', 'fms', fmtMs(n.ms)));
      row.appendChild(el('span', 'fself', fmtMs(Math.max(0, k.self))));
      row.appendChild(bar(n.o, n.ms));
      if (n.x) addRow(container, depth + 1, 'xline').appendChild(el('span', 'x', '✕ ' + n.x));
      if (!k.kids.length) return;
      const box = container.appendChild(el('div', 'fkids'));
      renderKids(box, k.kids, depth + 1);
      row.addEventListener('click', () => {
        box.hidden = !box.hidden;
        tog.textContent = box.hidden ? '▸' : '▾';
      });
    }

    function renderGroup(container, g, depth) {
      const row = addRow(container, depth, 'group');
      const tog = row.appendChild(el('span', 'tog', '▸'));
      const name = row.appendChild(el('span', 'fname'));
      name.appendChild(el('b', null, shortType(g.n.c)));
      name.appendChild(document.createTextNode('.' + g.n.m));
      name.title = g.n.c + '.' + g.n.m;
      row.appendChild(el('span', 'badge warn', '× ' + g.items.length));
      if (g.items.some((x) => x.n.x)) row.appendChild(el('span', 'badge err', 'Error'));
      row.appendChild(el('span', 'fms', fmtMs(g.ms)));
      row.appendChild(el('span', 'fself', ''));
      row.appendChild(bar(g.items[0].n.o, g.items[g.items.length - 1].n.o + g.items[g.items.length - 1].n.ms - g.items[0].n.o));
      const box = container.appendChild(el('div', 'fkids'));
      box.hidden = true;
      let filled = false;
      row.addEventListener('click', () => {
        if (!filled) { g.items.forEach((x) => renderNode(box, x, depth + 1)); filled = true; }
        box.hidden = !box.hidden;
        tog.textContent = box.hidden ? '▸' : '▾';
      });
    }

    function renderSqlLeaf(container, k, depth) {
      const s = k.s;
      const row = addRow(container, depth, 'leaf sqlleaf' + (s.x ? ' threw' : ''));
      row.appendChild(el('span', 'tog', ''));
      row.appendChild(el('span', 'kind', 'SQL'));
      const q = row.appendChild(el('span', 'fq', s.q));
      q.title = s.q;
      row.appendChild(el('span', 'fms', fmtMs(s.ms)));
      row.appendChild(el('span', 'fself', ''));
      row.appendChild(bar(s.o, s.ms));
      row.addEventListener('click', (e) => {
        e.stopPropagation();
        row.classList.toggle('open');
      });
    }

    function renderLogLeaf(container, k, depth) {
      const l = k.l;
      const row = addRow(container, depth, 'leaf');
      row.appendChild(el('span', 'tog', ''));
      row.appendChild(el('span', 'lv ' + (l.lv || ''), l.lv || ''));
      const m = row.appendChild(el('span', 'fq', (l.msg || '') + (l.x ? '  ' + l.x : '')));
      m.title = m.textContent;
      row.appendChild(el('span', 'fms', ''));
      row.appendChild(el('span', 'fself', ''));
      row.appendChild(el('span', 'fbar empty'));
    }

    const head = addRow(list, 0, 'froot');
    head.appendChild(el('span', 'tog', ''));
    head.appendChild(el('span', 'fname', (isBatch(r) ? '' : r.m + ' ') + r.u));
    head.appendChild(el('span', 'fms', fmtMs(r.ms)));
    head.appendChild(el('span', 'fself', 'self'));
    head.appendChild(bar(0, r.ms));
    renderKids(list, root.kids, 1);
  }

  /** SQL 의 ? 를 바인드 값으로 채운다. 문자열·식별자 따옴표와 주석 안의 ? 는 건너뛴다. */
  function fillSql(sql, params) {
    let out = '';
    let n = 0;
    for (let i = 0; i < sql.length; i++) {
      const c = sql[i];
      if (c === "'" || c === '"') {
        let j = i + 1;
        while (j < sql.length) {
          if (sql[j] === c) {
            if (sql[j + 1] === c) { j += 2; continue; }
            break;
          }
          j++;
        }
        out += sql.slice(i, j + 1);
        i = j;
      } else if (c === '-' && sql[i + 1] === '-') {
        const j = sql.indexOf('\n', i);
        const end = j < 0 ? sql.length : j;
        out += sql.slice(i, end);
        i = end - 1;
      } else if (c === '/' && sql[i + 1] === '*') {
        const j = sql.indexOf('*/', i + 2);
        const end = j < 0 ? sql.length : j + 2;
        out += sql.slice(i, end);
        i = end - 1;
      } else if (c === '?') {
        const v = params[n++];
        out += v == null ? '?' : v;
      } else {
        out += c;
      }
    }
    return out;
  }

  function copyText(text) {
    if (navigator.clipboard && window.isSecureContext) {
      return navigator.clipboard.writeText(text).then(() => true, () => copyFallback(text));
    }
    return Promise.resolve(copyFallback(text));
  }

  function copyFallback(text) {
    const ta = document.body.appendChild(el('textarea'));
    ta.value = text;
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    ta.select();
    let ok = false;
    try { ok = document.execCommand('copy'); } catch (e) { ok = false; }
    ta.remove();
    return ok;
  }

  function renderLogs(body, logs, d) {
    if (!logs.length) { body.appendChild(el('div', 'muted', 'No logs from this request thread.')); return; }
    if (d.logDrop) body.appendChild(el('div', 'banner', d.logDrop + ' more log lines were counted but not stored (limit 1000).'));
    const t = body.appendChild(el('table', 'logs'));
    for (const l of logs) {
      const tr = t.appendChild(el('tr'));
      tr.appendChild(el('td', 'off', '+' + fmtMs(l.o)));
      tr.appendChild(el('td')).appendChild(el('span', 'lv ' + (l.lv || ''), l.lv || ''));
      const lg = tr.appendChild(el('td', 'lg', shortLogger(l.lg)));
      lg.title = l.lg || '';
      const msg = tr.appendChild(el('td', 'msg', l.msg || ''));
      if (l.x) msg.appendChild(el('div', 'x', l.x));
    }
  }

  function renderError(body, err) {
    if (!err) { body.appendChild(el('div', 'muted', 'No error.')); return; }
    if (err.handled) body.appendChild(el('div', 'banner err', 'Handled by the application (the response status may still be 200).'));
    body.appendChild(el('div', 'err-type', err.type + (err.msg ? ': ' + err.msg : '')));
    body.appendChild(el('pre', 'stack', err.stack || ''));
  }

  const shortLogger = (n) => {
    if (!n) return '';
    const p = n.split('.');
    return p.length > 2 ? p.slice(0, -1).map((s) => s[0]).join('.') + '.' + p[p.length - 1] : n;
  };

  // ---------------------------------------------------------------- 형식
  function fmtMs(v) {
    if (v == null) return '-';
    if (v >= 1000) return (v / 1000).toFixed(v >= 10000 ? 0 : 1) + ' s';
    return (v >= 10 ? Math.round(v) : v.toFixed(1)) + ' ms';
  }
  function fmtTime(t, sec) {
    const d = new Date(t), p = (n) => String(n).padStart(2, '0');
    return p(d.getHours()) + ':' + p(d.getMinutes()) + (sec ? ':' + p(d.getSeconds()) : '');
  }

  // ---------------------------------------------------------------- 이벤트
  const remember = (id, key) => {
    const v = localStorage.getItem(key);
    if (v != null) $(id).checked = v === '1';
    $(id).addEventListener('change', (e) => { localStorage.setItem(key, e.target.checked ? '1' : '0'); refilter(); });
  };
  function refilter() {
    updateStats();
    if (state.sel && state.layout) {
      const yMax = state.layout.yMax;
      state.rows = visible().filter((r) => inSel(r, yMax));
      renderList();
    }
  }
  $('was').addEventListener('change', (e) => connect(e.target.value));
  const savedY = localStorage.getItem('apm.yMax');
  if (savedY && [...$('yMax').options].some((o) => o.value === savedY)) $('yMax').value = savedY;
  $('yMax').addEventListener('change', (e) => localStorage.setItem('apm.yMax', e.target.value));
  $('errorsOnly').addEventListener('change', refilter);
  remember('showStatic', 'apm.showStatic');
  remember('showBatch', 'apm.showBatch');
  $('search').addEventListener('input', refilter);
  $('sort').addEventListener('change', renderList);
  $('liveBtn').addEventListener('click', resume);
  $('closePanel').addEventListener('click', resume);
  window.addEventListener('keydown', (e) => { if (e.key === 'Escape') resume(); });
  setInterval(draw, 200);
  setInterval(updateStats, 1000);
  setInterval(loadWas, 5000);
  loadWas();
})();
