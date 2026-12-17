(() => {
  'use strict';
  const WINDOW_MS = 5 * 60 * 1000;
  const MAX_POINTS = 100000;
  const $ = (id) => document.getElementById(id);
  const canvas = $('chart'), ctx = canvas.getContext('2d'), tip = $('tip');
  const state = { was: null, points: [], ids: new Set(), es: null, hover: null, layout: null };

  // ---- WAS 목록 ----
  async function loadWas() {
    try {
      const list = await (await fetch('/api/was', { cache: 'no-store' })).json();
      const sel = $('was');
      const prev = sel.value;
      sel.textContent = '';
      for (const w of list) {
        const o = document.createElement('option');
        o.value = w.id;
        o.textContent = (w.running ? '● ' : '○ ') + w.name + (w.running ? '' : ' (stopped)');
        sel.appendChild(o);
      }
      const keep = list.find((w) => w.id === prev);
      const pick = keep ? prev : (list.find((w) => w.running) || list[0] || {}).id;
      if (pick) sel.value = pick;
      if (pick && pick !== state.was) connect(pick);
    } catch (e) { /* 서버가 다시 뜰 때까지 대기 */ }
  }

  // ---- 실시간 스트림 (SSE) ----
  function connect(was) {
    if (state.es) state.es.close();
    state.was = was;
    state.points = []; state.ids.clear();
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
        if (state.ids.has(r.id)) continue;
        state.ids.add(r.id);
        state.points.push(r);
      }
      if (state.points.length > MAX_POINTS) {
        const cut = state.points.splice(0, state.points.length - MAX_POINTS);
        cut.forEach((r) => state.ids.delete(r.id));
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

  // ---- 필터 ----
  function visible() {
    const now = Date.now(), from = now - WINDOW_MS;
    const errOnly = $('errorsOnly').checked;
    const q = $('search').value.trim().toLowerCase();
    return state.points.filter((r) => r.ts >= from && (!errOnly || r.e) && (!q || r.u.toLowerCase().includes(q)));
  }

  function updateStats() {
    const v = visible();
    $('stCount').textContent = v.length.toLocaleString();
    $('stErr').textContent = v.filter((r) => r.e).length.toLocaleString();
    if (!v.length) { $('stAvg').textContent = $('stP95').textContent = $('stMax').textContent = '-'; return; }
    const ms = v.map((r) => r.ms).sort((a, b) => a - b);
    $('stAvg').textContent = fmtMs(ms.reduce((a, b) => a + b, 0) / ms.length);
    $('stP95').textContent = fmtMs(ms[Math.min(ms.length - 1, Math.floor(ms.length * 0.95))]);
    $('stMax').textContent = fmtMs(ms[ms.length - 1]);
  }

  // ---- 분포도 ----
  function niceMax(v) {
    const m = Math.max(v, 100);
    const p = Math.pow(10, Math.floor(Math.log10(m)));
    for (const s of [1, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10]) if (s * p >= m * 1.05) return s * p;
    return 10 * p;
  }

  function draw() {
    const dpr = window.devicePixelRatio || 1;
    const w = canvas.clientWidth, h = canvas.clientHeight;
    if (canvas.width !== w * dpr || canvas.height !== h * dpr) { canvas.width = w * dpr; canvas.height = h * dpr; }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    const pad = { l: 62, r: 14, t: 10, b: 28 };
    const pw = w - pad.l - pad.r, ph = h - pad.t - pad.b;
    const now = Date.now(), from = now - WINDOW_MS;
    const pts = visible();
    const ySel = $('yMax').value;
    const yMax = ySel === 'auto' ? niceMax(pts.reduce((m, r) => Math.max(m, r.ms), 0)) : Number(ySel);
    const X = (t) => pad.l + ((t - from) / WINDOW_MS) * pw;
    const Y = (ms) => pad.t + ph - (Math.min(ms, yMax) / yMax) * ph;
    state.layout = { X, Y, pad, pw, ph };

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

    // 점: 정상 먼저, 에러는 위에 빨갛게
    // Y max 를 넘는 요청은 맨 위에 ▲ 로 표시한다
    const dot = (r, color) => {
      ctx.fillStyle = color;
      ctx.beginPath();
      if (r.ms > yMax) {
        const x = X(r.ts), y = pad.t + 1;
        ctx.moveTo(x, y); ctx.lineTo(x - 4, y + 7); ctx.lineTo(x + 4, y + 7); ctx.closePath();
      } else {
        ctx.arc(X(r.ts), Y(r.ms), 3, 0, Math.PI * 2);
      }
      ctx.fill();
    };
    for (const r of pts) if (!r.e) dot(r, 'rgba(47,111,222,0.55)');
    for (const r of pts) if (r.e) dot(r, 'rgba(229,72,77,0.9)');

    if (state.hover) {
      const r = state.hover;
      ctx.strokeStyle = '#1f2328'; ctx.lineWidth = 1.5;
      ctx.beginPath(); ctx.arc(X(r.ts), Y(r.ms), 5.5, 0, Math.PI * 2); ctx.stroke();
    }
    $('empty').hidden = pts.length > 0;
  }

  // ---- 툴팁 (textContent 로 넣어 이스케이프) ----
  canvas.addEventListener('mousemove', (ev) => {
    const L = state.layout; if (!L) return;
    const rect = canvas.getBoundingClientRect();
    const mx = ev.clientX - rect.left, my = ev.clientY - rect.top;
    let best = null, bd = 64;
    for (const r of visible()) {
      const dx = L.X(r.ts) - mx, dy = L.Y(r.ms) - my, d = dx * dx + dy * dy;
      if (d < bd || (d === bd && r.e)) { bd = d; best = r; }
    }
    state.hover = best;
    if (!best) { tip.hidden = true; return; }
    tip.textContent = '';
    const line = (text, cls) => { const d = document.createElement('div'); d.textContent = text; if (cls) d.className = cls; tip.appendChild(d); };
    line(best.m + ' ' + best.u + (best.q ? '?' + best.q : ''));
    line(fmtMs(best.ms) + ' · ' + best.s + ' · ' + fmtTime(best.ts, true));
    if (best.x) line(best.x, 'e');
    tip.hidden = false;
    const tx = Math.min(mx + 14, rect.width - tip.offsetWidth - 4);
    const ty = my + 14 + tip.offsetHeight > rect.height ? my - tip.offsetHeight - 10 : my + 14;
    tip.style.left = tx + 'px'; tip.style.top = ty + 'px';
  });
  canvas.addEventListener('mouseleave', () => { state.hover = null; tip.hidden = true; });

  function fmtMs(v) {
    if (v >= 1000) return (v / 1000).toFixed(v >= 10000 ? 0 : 1) + ' s';
    return (v >= 10 ? Math.round(v) : v.toFixed(1)) + ' ms';
  }
  function fmtTime(t, sec) {
    const d = new Date(t), p = (n) => String(n).padStart(2, '0');
    return p(d.getHours()) + ':' + p(d.getMinutes()) + (sec ? ':' + p(d.getSeconds()) : '');
  }

  $('was').addEventListener('change', (e) => connect(e.target.value));
  // 세로축 최대값은 브라우저에 기억한다
  const savedY = localStorage.getItem('apm.yMax');
  if (savedY && [...$('yMax').options].some((o) => o.value === savedY)) $('yMax').value = savedY;
  $('yMax').addEventListener('change', (e) => localStorage.setItem('apm.yMax', e.target.value));
  $('errorsOnly').addEventListener('change', updateStats);
  $('search').addEventListener('input', updateStats);
  setInterval(draw, 200);
  setInterval(updateStats, 1000);
  setInterval(loadWas, 5000);
  loadWas();
})();
