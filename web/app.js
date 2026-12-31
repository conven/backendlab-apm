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
  /** 테마(라이트/다크)에 맞는 색은 CSS 변수에서 읽는다 */
  const cssVar = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
  /**
   * 화면에서 고른 테마가 먼저. "자동"이면 ?theme=dark|light, 그것도 없으면 OS 설정을 따른다.
   * IDE 도구 창은 IDE 테마가 바뀔 때 apmSetTheme 를 부른다
   */
  const isTheme = (t) => t === 'dark' || t === 'light';
  let hostTheme = new URLSearchParams(location.search).get('theme');
  function applyTheme() {
    const picked = localStorage.getItem('apm.theme');
    const t = isTheme(picked) ? picked : hostTheme;
    if (isTheme(t)) document.documentElement.dataset.theme = t;
    else delete document.documentElement.dataset.theme;
  }
  applyTheme();
  const redrawTheme = () => { applyTheme(); state.drawSig = ''; draw(); }; // state, draw 는 아래에서 정의된다(호출 시점엔 있다)
  window.apmSetTheme = (t) => { hostTheme = t; redrawTheme(); };
  const PALETTE = ['#2f6fde', '#0f9d8a', '#8b5cf6', '#f08c00', '#475569', '#7c8b1a', '#0891b2', '#a16207'];
  // 정적 파일 확장자. .html/.do 등은 컨트롤러가 처리하는 경우가 많아 넣지 않는다
  const STATIC_RE = /\.(css|js|mjs|map|png|jpe?g|gif|svg|ico|webp|avif|bmp|woff2?|ttf|otf|eot)$/i;

  // 언어: 사용자가 고른 값, 없으면 IDE 언어(/api/config). 한국어 문구는 i18n.js
  let lang = localStorage.getItem('apm.lang') || 'en';
  const i18n = (en, vars) => {
    let out = (lang === 'ko' && window.APM_KO && window.APM_KO[en]) || en;
    if (vars) out = out.replace(/\{(\w+)\}/g, (m, k) => (k in vars ? vars[k] : m));
    return out;
  };
  /** index.html 의 고정 문구(글자, title, placeholder)를 바꾼다 */
  function translateDom() {
    if (lang !== 'ko') return;
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    for (let n = walker.nextNode(); n; n = walker.nextNode()) {
      const t = n.nodeValue.trim();
      if (t && window.APM_KO[t]) n.nodeValue = n.nodeValue.replace(t, window.APM_KO[t]);
    }
    document.querySelectorAll('[title],[placeholder]').forEach((e) => {
      ['title', 'placeholder'].forEach((a) => {
        const v = e.getAttribute(a);
        if (v && window.APM_KO[v]) e.setAttribute(a, window.APM_KO[v]);
      });
    });
    document.documentElement.lang = 'ko';
  }

  const $ = (id) => document.getElementById(id);
  const canvas = $('chart'), ctx = canvas.getContext('2d'), tip = $('tip');
  const state = {
    was: null, points: [], ids: new Set(), es: null, hover: null, layout: null,
    wasList: [], colors: {},
    sqlHits: null, sqlQ: '', // SQL 검색 결과 (요청 키), 그 검색어
    paused: null,     // { at } : 멈춘 시각. 이후 들어온 요청은 "새 요청" 으로 센다
    sel: null,        // 드래그로 고른 영역 { t0, t1, m0, m1 } (데이터 좌표)
    drag: null,       // 드래그 중 화면 좌표
    rows: [],         // 목록에 보이는 요청
    listRows: null,   // 목록에 지금 그린 순서 그대로. 상세에서 앞뒤로 넘길 때 쓴다
    tab: null,        // 상세에서 고른 탭. 앞뒤로 넘길 때 유지한다
    view: 'live',     // 위 탭: live, slow, errors, urls, sqls, logs, startup, pinned
    listMode: 'sel',  // 'sel' 지금 기간(드래그했으면 그 구간) | 'pinned' 고정 목록
    startups: [],
    focusLog: null,   // 로그 탭에서 고른 줄 번호. 상세 로그 탭에서 강조한다
    group: null,      // 목록을 요약으로 본다: 'url' URL별, 'sql' SQL별
    only: null,       // 요약에서 고른 줄의 요청만 본다: { kind: 'url', key } | { kind: 'sql', keys: Set, q }
    focusSql: null,   // SQL별에서 고른 문장. 상세 SQL 탭에서 강조한다
    detailKey: null,
    fit: false,       // 이력 보기에서 가로축을 요청이 있는 구간에 맞춘다
    detail: null,     // 상세에 띄운 요청 { r, full }
    range: null,      // 이력 보기: { from, to }. null 이면 실시간
    starts: [],       // WAS 시작(재시작) 기록 { w, ts, pid }
    pins: new Map(),  // 'w/id' -> 요약
    drawSig: '',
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
  const isStartup = (r) => r.k === 'startup';
  const isBatch = (r) => r.k === 'batch' || isStartup(r); // 메서드와 상태 코드가 없는 기록
  const isStatic = (r) => !isBatch(r) && STATIC_RE.test(r.u);
  const viewNow = () => (state.paused ? state.paused.at : Date.now());
  /** 지금 분포도에 보이는 시간 범위 */
  const win = () => {
    if (state.range) return state.range;
    const now = viewNow();
    return { from: now - WINDOW_MS, to: now };
  };
  const isLive = () => !state.range;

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
      const all = el('option', null, i18n('All WAS ({n} running)', { n: running }));
      all.value = ALL;
      sel.appendChild(all);
      for (const w of list) {
        const o = el('option', null, (w.running ? '● ' : '○ ') + w.name + (w.running ? '' : ' ' + i18n('(stopped)')));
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
      s.appendChild(document.createTextNode(w.name + (w.running ? '' : ' ' + i18n('(stopped)'))));
      box.appendChild(s);
    }
  }

  // ---------------------------------------------------------------- 실시간 스트림 (SSE)
  function connect(was) {
    if (state.es) { state.es.close(); state.es = null; }
    state.was = was;
    localStorage.setItem('apm.was', was);
    state.points = [];
    state.ids.clear();
    state.starts = [];
    state.sqlHits = null;
    state.startups = [];
    state.only = null;
    state.focusSql = null;
    logData = null;
    state.paused = null;
    loadStartups();
    closePanel();
    renderLegend();
    const period = $('period').value;
    if (period === 'live') {
      state.loading = false;
      state.range = null;
      openStream(Date.now() - WINDOW_MS);
    } else {
      loadHistory(period);
    }
    updateStats();
  }

  const addStart = (r) => {
    if (!state.starts.some((x) => x.w === r.w && x.ts === r.ts)) state.starts.push(r);
  };

  /** 지난 기간: 같은 파일을 한 번에 읽어 온다. 실시간 스트림은 닫는다. */
  async function loadHistory(period) {
    const now = Date.now(), day = new Date(); day.setHours(0, 0, 0, 0);
    let from, to;
    if (period === '10m') { from = now - 10 * 60000; to = now; }
    else if (period === '1h') { from = now - 3600000; to = now; }
    else if (period === 'today') { from = day.getTime(); to = now; }
    else {
      const v = $('date').value;
      if (!v) { $('date').hidden = false; return; }
      const [y, m, d] = v.split('-').map(Number);
      from = new Date(y, m - 1, d).getTime();
      to = new Date(y, m - 1, d + 1).getTime() - 1;
    }
    state.range = { from, to };
    state.loading = true;
    setConn(false, i18n('Loading…'));
    const was = state.was;
    let data;
    try {
      const res = await fetch('/api/history?was=' + encodeURIComponent(was) + '&from=' + from + '&to=' + to, { cache: 'no-store' });
      data = await res.json();
    } catch (e) { if (state.range && state.range.from === from) { state.loading = false; setConn(false, i18n('Load failed')); } return; }
    if (state.was !== was || !state.range || state.range.from !== from) return; // 그새 바꿨다
    state.loading = false;
    state.points = data.items.sort((a, b) => a.ts - b.ts);
    state.ids = new Set(state.points.map(keyOf));
    state.starts = data.starts;
    setConn(false, (data.truncated ? i18n('First {n} requests', { n: data.items.length.toLocaleString() }) + ' · ' : '') + i18n('History'));
    state.drawSig = '';
    updateStats();
    if (state.view !== 'live') refreshView();
    if ($('search').value.trim()) findSql(0);
  }

  function openStream(since) {
    const es = new EventSource('/api/stream?was=' + encodeURIComponent(state.was) + '&since=' + since);
    state.es = es;
    es.onopen = () => setConn(true);
    es.onmessage = (ev) => {
      let arr;
      try { arr = JSON.parse(ev.data); } catch (e) { return; }
      const first = !state.points.length;
      for (const r of arr) {
        if (r.t === 'start') { addStart(r); continue; }
        const k = keyOf(r);
        if (state.ids.has(k)) continue;
        state.ids.add(k);
        state.points.push(r);
      }
      if (state.points.length > MAX_POINTS) {
        const cut = state.points.splice(0, state.points.length - MAX_POINTS);
        cut.forEach((r) => state.ids.delete(keyOf(r)));
      }
      if ($('search').value.trim() && Date.now() - sqlLast > 3000) findSql(0); // 새로 들어온 요청도 SQL 로 찾는다
      updateStats();
      if (first && state.points.length && state.view !== 'live') refreshView(); // WAS 를 바꾼 직후 빈 목록으로 두지 않는다
    };
    es.onerror = () => {
      setConn(false);
      // 재연결 시 이미 받은 것 이후부터 다시 받는다 (중복은 id로 거른다)
      es.close();
      const last = state.points.length ? state.points[state.points.length - 1].ts : Date.now() - WINDOW_MS;
      setTimeout(() => { if (state.es === es) openStream(Math.max(last - 5000, Date.now() - WINDOW_MS)); }, 2000);
    };
  }

  function setConn(on, text) {
    $('conn').className = 'conn ' + (on ? 'on' : 'off');
    $('connText').textContent = text || i18n(on ? 'Live' : 'Disconnected');
  }

  // ---------------------------------------------------------------- 필터
  function passes(r) {
    if (excludes.size && isExcluded(r)) return false;
    if ($('errorsOnly').checked && !r.e) return false;
    if (!$('showStatic').checked && !r.e && isStatic(r)) return false; // 정적 파일은 기본으로 숨기되 에러는 보인다
    if (!$('showBatch').checked && isBatch(r)) return false;
    const q = $('search').value.trim().toLowerCase();
    return !q || r.u.toLowerCase().includes(q) || (!!r.q && ('?' + r.q).toLowerCase().includes(q)) || (state.sqlHits != null && state.sqlQ === q && state.sqlHits.has(keyOf(r)));
  }

  // ---------------------------------------------------------------- 보일 URL 고르기 (제외 목록은 서버 기록 폴더에 저장)
  // 항목: 'GET /a/b'(메서드 + 경로 그대로) 또는 '*' 가 들어간 패턴(메서드 + 경로에서 찾는다, 대소문자 무시)
  const excludes = new Set();
  let excludeRes = [], excludeVer = 0;
  const exclMemo = new Map(); // 요청 URL 키 -> 제외 여부
  const urlKey = (r) => r.m + ' ' + r.u;
  const isPattern = (e) => e.includes('*');
  const patternRe = (p) => new RegExp(p.toLowerCase().split('*').map((x) => x.replace(/[.+?^${}()|[\]\\]/g, '\\$&')).join('.*'));
  function isExcluded(r) {
    const k = urlKey(r);
    let v = exclMemo.get(k);
    if (v === undefined) {
      const lk = k.toLowerCase();
      v = excludes.has(k) || excludeRes.some((re) => re.test(lk));
      if (exclMemo.size > 50000) exclMemo.clear();
      exclMemo.set(k, v);
    }
    return v;
  }
  function setExcludes(list, save) {
    excludes.clear();
    list.forEach((e) => excludes.add(e));
    excludeRes = list.filter(isPattern).map(patternRe);
    exclMemo.clear();
    excludeVer++;
    state.drawSig = '';
    $('urlBtn').textContent = i18n('Hide URLs') + (excludes.size ? ' (' + excludes.size + ')' : '');
    $('urlBtn').title = excludes.size ? i18n('{n} hide rules. Click to change.', { n: excludes.size }) : i18n('Choose which URLs to show. Hidden URLs are saved.');
    $('urlBtn').classList.toggle('on', excludes.size > 0);
    refilter();
    if (!$('urlPanel').hidden) renderUrlPanel();
    if (save) {
      fetch('/api/excludes', { method: 'POST', headers: { 'X-APM': '1', 'Content-Type': 'text/plain; charset=utf-8' },
        body: [...excludes].join('\n'), cache: 'no-store' })
        .then((res) => { if (!res.ok) toast(i18n('Could not save the hidden URLs.')); })
        .catch(() => toast(i18n('Could not save the hidden URLs.')));
    }
  }
  async function loadExcludes() {
    try {
      const list = await (await fetch('/api/excludes', { cache: 'no-store' })).json();
      if (Array.isArray(list)) setExcludes(list.filter((e) => typeof e === 'string'), false);
    } catch (e) { /* 제외 없이 보인다 */ }
  }
  const toggleExclude = (e, on) => {
    const list = [...excludes].filter((x) => x !== e);
    if (on) list.push(e);
    setExcludes(list, true);
  };

  /** 지금 기간에 들어온 URL 목록 (메서드 + 경로, 쿼리 제외) + 제외해 둔 URL. 많은 순 */
  function renderUrlPanel() {
    const { from, to } = win();
    const counts = new Map();
    for (const r of state.points) {
      if (r.ts < from || r.ts > to) continue;
      const k = urlKey(r);
      counts.set(k, (counts.get(k) || 0) + 1);
    }
    for (const e of excludes) if (!isPattern(e) && !counts.has(e)) counts.set(e, 0);
    const f = $('urlFind').value.trim().toLowerCase();
    const fre = f ? patternRe(f.includes('*') ? f : '*' + f + '*') : null;
    const rows = [...counts.entries()].filter(([k]) => !fre || fre.test(k.toLowerCase()))
      .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));
    $('urlHideText').disabled = !f;
    const hiddenN = rows.filter(([k]) => isExcluded({ m: k.slice(0, k.indexOf(' ')), u: k.slice(k.indexOf(' ') + 1) })).length;
    $('urlSummary').textContent = i18n('{n} URLs · {h} hidden', { n: rows.length.toLocaleString(), h: hiddenN.toLocaleString() })
      + ' · ' + i18n('{n} hide rules', { n: excludes.size });
    const pats = $('urlPatterns');
    pats.textContent = '';
    for (const e of excludes) {
      if (!isPattern(e)) continue;
      const chip = pats.appendChild(el('span', 'url-chip'));
      chip.appendChild(el('span', null, i18n('Hidden') + ': ' + e));
      const x = chip.appendChild(el('button', null, '✕'));
      x.title = i18n('Show again');
      x.addEventListener('click', () => toggleExclude(e, false));
    }
    const box = $('urlList');
    box.textContent = '';
    if (!rows.length) { box.appendChild(el('div', 'muted pad', i18n('No requests in this period.'))); return; }
    for (const [k, n] of rows.slice(0, 1000)) {
      const sp = k.indexOf(' ');
      const byPattern = !excludes.has(k) && isExcluded({ m: k.slice(0, sp), u: k.slice(sp + 1) });
      const row = box.appendChild(el('label', 'url-row' + (byPattern ? ' by-pattern' : '')));
      const cb = row.appendChild(el('input'));
      cb.type = 'checkbox';
      cb.checked = !excludes.has(k) && !byPattern;
      cb.disabled = byPattern;
      if (byPattern) row.title = i18n('Hidden by a pattern above');
      cb.addEventListener('change', () => toggleExclude(k, !cb.checked));
      row.appendChild(el('b', 'url-m', k.slice(0, sp)));
      row.appendChild(el('span', 'url-u', k.slice(sp + 1)));
      row.appendChild(el('span', 'url-n', n.toLocaleString()));
    }
  }

  // SQL 문·mapper ID 검색: 목록 요약에는 SQL 이 없어서 서버가 기간 안의 상세에서 찾아 준 요청을 URL 일치와 합친다
  let sqlTimer = 0, sqlSeq = 0, sqlLast = 0;
  function findSql(delay) {
    clearTimeout(sqlTimer);
    sqlTimer = setTimeout(runFindSql, delay);
  }
  async function runFindSql() {
    const q = $('search').value.trim().toLowerCase();
    const seq = ++sqlSeq;
    sqlLast = Date.now();
    if (q.replace(/\s+/g, ' ').length < 2 || !state.was) {
      if (state.sqlHits) { state.sqlHits = null; state.sqlQ = ''; state.drawSig = ''; refilter(); }
      return;
    }
    const { from, to } = win();
    let data;
    try {
      const res = await fetch('/api/find?was=' + encodeURIComponent(state.was) + '&from=' + Math.floor(from - 60000) + '&to=' + Math.ceil(to + 60000)
        + '&q=' + encodeURIComponent(q), { cache: 'no-store' });
      if (!res.ok) return;
      data = await res.json();
    } catch (e) { return; }
    if (seq !== sqlSeq || $('search').value.trim().toLowerCase() !== q) return; // 그새 바꿨다
    state.sqlHits = new Set(data.ids);
    state.sqlQ = q;
    state.drawSig = '';
    refilter();
  }

  function visible() {
    const { from, to } = win();
    return state.points.filter((r) => r.ts >= from && r.ts <= to && passes(r));
  }

  function updateStats() {
    const v = visible();
    $('stCount').textContent = v.length.toLocaleString();
    const errN = v.filter((r) => r.e).length;
    $('stErr').textContent = errN.toLocaleString();
    $('stErr').classList.toggle('err', errN > 0);
    if (!v.length) {
      $('stAvg').textContent = $('stP95').textContent = $('stMax').textContent = '-';
    } else {
      const ms = v.map((r) => r.ms).sort((a, b) => a - b);
      $('stAvg').textContent = fmtMs(ms.reduce((a, b) => a + b, 0) / ms.length);
      $('stP95').textContent = fmtMs(ms[Math.min(ms.length - 1, Math.floor(ms.length * 0.95))]);
      $('stMax').textContent = fmtMs(ms[ms.length - 1]);
    }
    $('navErrors').hidden = !errN;
    $('navErrors').textContent = errN.toLocaleString();
    if (!v.length) updateEmpty();
    findProblems(v);
    $('fitBtn').hidden = isLive();
    $('fitBtn').classList.toggle('on', state.fit);
    const btn = $('liveBtn');
    if (!isLive()) {
      btn.textContent = i18n('Back to live');
      btn.hidden = false;
    } else if (state.paused) {
      const n = state.points.filter((r) => r.ts > state.paused.at && passes(r)).length;
      btn.textContent = (n ? i18n('{n} new requests', { n: n.toLocaleString() }) : i18n('Paused')) + ' · ' + i18n('Back to live');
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

  /** 드래그 선택을 푼다. 실시간 탭이면 목록도 닫고, 다른 탭이면 기간 전체를 다시 보인다 */
  function closePanel() {
    state.sel = null;
    hideDetail();
    if (state.view !== 'live') { refreshView(); return; }
    state.rows = [];
    state.listRows = null;
    $('panel').hidden = true;
    if (layout.max === 'list') { layout.max = ''; applyLayout(); }
  }

  // ---------------------------------------------------------------- 상세 팝업
  function hideDetail() {
    $('pop').hidden = true;
    $('detail').textContent = '';
    state.detailKey = null;
    state.detail = null;
  }
  /** 팝업만 닫는다. 목록 없이 점을 눌러 연 것이면 실시간으로 돌아간다 */
  function closeDetail() {
    hideDetail();
    if (!isLive() || state.sel) return;
    if (state.view === 'live') { if ($('panel').hidden) resume(); return; }
    state.paused = null;
    updateStats();
  }
  /** 목록 순서로 앞뒤 요청 */
  function navIndex() {
    return state.listRows && !$('panel').hidden ? state.listRows.findIndex((r) => keyOf(r) === state.detailKey) : -1;
  }
  function updateNav() {
    const i = navIndex();
    $('popNav').hidden = i < 0;
    if (i < 0) return;
    $('popPos').textContent = (i + 1).toLocaleString() + ' / ' + state.listRows.length.toLocaleString();
    $('popPrev').disabled = i === 0;
    $('popNext').disabled = i === state.listRows.length - 1;
  }
  function moveDetail(step) {
    const i = navIndex();
    const r = i < 0 ? null : state.listRows[i + step];
    if (!r) return;
    openDetail(r, true);
  }
  function markActive() {
    document.querySelectorAll('#list tr.active').forEach((x) => x.classList.remove('active'));
    const i = navIndex();
    const tr = i < 0 ? null : $('list').tBodies[0].rows[i];
    if (tr) { tr.classList.add('active'); tr.scrollIntoView({ block: 'nearest' }); }
  }

  function resume() {
    closePanel();
    state.paused = null;
    updateStats();
  }

  function backToLive() {
    if (isLive()) { resume(); return; }
    $('period').value = 'live';
    periodChanged();
  }

  function periodChanged() {
    const p = $('period').value;
    localStorage.setItem('apm.period', p === 'date' ? 'live' : p);
    $('date').hidden = p !== 'date';
    $('reload').hidden = p === 'live';
    if (p === 'date' && !$('date').value) {
      const d = new Date(), z = (n) => String(n).padStart(2, '0');
      $('date').value = d.getFullYear() + '-' + z(d.getMonth() + 1) + '-' + z(d.getDate());
    }
    if (state.was) connect(state.was);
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
    if (!isLive()) {
      // 이력은 점이 많을 수 있어 바뀐 것이 있을 때만 다시 그린다
      const d = state.drag, s = state.sel;
      const sig = [w, h, dpr, state.points.length, state.starts.length, $('yMax').value, $('errorsOnly').checked,
        $('showStatic').checked, $('showBatch').checked, $('search').value, excludeVer, state.detailKey, state.fit,
        d && d.moved, s && [s.t0, s.t1, s.m0, s.m1, s.top].join()].join('|');
      if (sig === state.drawSig) return;
      state.drawSig = sig;
    }
    if (canvas.width !== w * dpr || canvas.height !== h * dpr) { canvas.width = w * dpr; canvas.height = h * dpr; }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    const pad = { l: 62, r: 14, t: 10, b: 28 };
    const pw = w - pad.l - pad.r, ph = h - pad.t - pad.b;
    let { from, to } = win();
    const pts = visible();
    if (state.fit && !isLive() && pts.length) {
      // 요청이 있는 구간만 보이게 좁힌다. 양옆에 3% 여유, 최소 1분
      let lo = Infinity, hi = -Infinity;
      for (const r of pts) { if (r.ts < lo) lo = r.ts; if (r.ts > hi) hi = r.ts; }
      const extra = Math.max(60e3 - (hi - lo), 0) / 2, m = (hi - lo) * 0.03 + extra;
      from = Math.max(from, lo - m); to = Math.min(to, hi + m);
    }
    const now = to, span = Math.max(1, to - from);
    const ySel = $('yMax').value;
    const yMax = ySel === 'auto' ? niceMax(pts.reduce((m, r) => Math.max(m, r.ms), 0)) : Number(ySel);
    const X = (t) => pad.l + ((t - from) / span) * pw;
    const Y = (ms) => pad.t + ph - (Math.min(ms, yMax) / yMax) * ph;
    const T = (x) => from + ((x - pad.l) / pw) * span;
    const M = (y) => ((pad.t + ph - y) / ph) * yMax;
    state.layout = { X, Y, T, M, pad, pw, ph, yMax, pts };

    // 축과 눈금
    ctx.font = '11px -apple-system, Segoe UI, sans-serif';
    const C = { muted: cssVar('--muted'), grid: cssVar('--grid'), axis: cssVar('--axis'), live: cssVar('--live'),
      good: cssVar('--good'), text: cssVar('--text'), ok: cssVar('--ok'), err: cssVar('--err') };
    ctx.fillStyle = C.muted; ctx.strokeStyle = C.grid; ctx.lineWidth = 1;
    ctx.textAlign = 'right'; ctx.textBaseline = 'middle';
    for (let i = 0; i <= 5; i++) {
      const v = (yMax / 5) * i, y = Math.round(Y(v)) + 0.5;
      ctx.beginPath(); ctx.moveTo(pad.l, y); ctx.lineTo(pad.l + pw, y); ctx.stroke();
      ctx.fillText(fmtMs(v), pad.l - 8, y);
    }
    ctx.textAlign = 'center'; ctx.textBaseline = 'top';
    // 눈금: 라벨이 8개 안팎이 되는 간격. 날짜 경계를 맞추려고 현지 시각 기준으로 계산한다
    const labelStep = [60e3, 120e3, 300e3, 600e3, 900e3, 1800e3, 3600e3, 7200e3, 10800e3, 21600e3]
      .find((st) => span / st <= 8) || 21600e3;
    const step = labelStep / 2;
    const tz = new Date(from).getTimezoneOffset() * 60000;
    for (let t = Math.ceil((from - tz) / step) * step + tz; t <= now; t += step) {
      const x = Math.round(X(t)) + 0.5;
      ctx.beginPath(); ctx.moveTo(x, pad.t); ctx.lineTo(x, pad.t + ph); ctx.stroke();
      if ((t - tz) % labelStep === 0) ctx.fillText(fmtTime(t), x, pad.t + ph + 7);
    }
    // WAS 재시작 시점
    ctx.save();
    ctx.strokeStyle = C.live; ctx.fillStyle = C.good; ctx.setLineDash([3, 3]);
    ctx.textAlign = 'left'; ctx.textBaseline = 'top';
    let labelEnd = -Infinity; // 재시작이 몰려 있으면 글자가 겹치지 않게 선만 긋는다
    for (const st of [...state.starts].sort((p, q) => p.ts - q.ts)) {
      if (st.ts < from || st.ts > to || (state.was !== ALL && st.w !== state.was)) continue;
      const x = Math.round(X(st.ts)) + 0.5;
      ctx.beginPath(); ctx.moveTo(x, pad.t); ctx.lineTo(x, pad.t + ph); ctx.stroke();
      const label = i18n('restart') + (state.was === ALL ? ' · ' + wasName(st.w) : '');
      if (x < labelEnd) continue;
      labelEnd = x + ctx.measureText(label).width + 10;
      ctx.fillText(label, x + 3, pad.t + 2);
    }
    ctx.restore();
    ctx.strokeStyle = C.axis;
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
        ctx.fillStyle = errPass ? C.err : allMode ? (state.colors[r.w] || C.ok) : C.ok;
        mark(r);
      }
    }
    ctx.globalAlpha = 1;

    // 선택 영역
    let rect = null;
    // 드래그 중인 네모는 캔버스가 아니라 selBox(HTML)로 마우스를 바로 따라 그린다. 그동안 이전 선택 네모는 감춘다
    if (state.drag && state.drag.moved) {
      rect = null;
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
    ring(state.points.find((r) => keyOf(r) === state.detailKey), C.text, 7);
    ctx.lineWidth = 1;
    placeHover(); // 마우스 표시는 HTML 링으로 바로 따라간다. 축이 움직였으면 위치만 맞춘다
    $('empty').hidden = pts.length > 0;
  }

  // ---------------------------------------------------------------- 마우스: 툴팁, 클릭, 드래그
  function nearest(mx, my) {
    const L = state.layout;
    if (!L) return null;
    let best = null, bd = 64;
    for (const r of L.pts) { // 마지막으로 그린 점들. 마우스를 움직일 때마다 다시 거르지 않는다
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

  // 드래그 네모: 차트는 0.2초마다 다시 그려서 캔버스에 그리면 늦게 따라온다. 가벼운 HTML 박스로 즉시 그린다
  const selBox = canvas.parentElement.appendChild(el('div', 'sel-box'));
  selBox.hidden = true;
  function showSelBox(d) {
    selBox.style.left = Math.min(d.x0, d.x1) + 'px';
    selBox.style.top = Math.min(d.y0, d.y1) + 'px';
    selBox.style.width = Math.abs(d.x1 - d.x0) + 'px';
    selBox.style.height = Math.abs(d.y1 - d.y0) + 'px';
    selBox.hidden = false;
  }

  // 마우스가 올라간 점 표시도 같은 이유로 HTML 링을 쓴다
  const hoverRing = canvas.parentElement.appendChild(el('div', 'hover-ring'));
  hoverRing.hidden = true;
  function placeHover() {
    const L = state.layout, r = state.hover;
    if (!L || !r || state.drag) { hoverRing.hidden = true; return; }
    hoverRing.style.left = L.X(r.ts) + 'px';
    hoverRing.style.top = (r.ms > L.yMax ? L.pad.t + 5 : L.Y(r.ms)) + 'px';
    hoverRing.hidden = false;
  }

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
    // 차트 밖으로 끌어도 네모는 차트 안에서 멈춘다
    d.x1 = Math.max(0, Math.min(x, canvas.clientWidth)); d.y1 = Math.max(0, Math.min(y, canvas.clientHeight));
    if (!d.moved && Math.abs(x - d.x0) + Math.abs(y - d.y0) > 5) {
      d.moved = true;
      tip.hidden = true; state.hover = null; placeHover();
      draw(); // 이전 선택 네모와 마우스 표시를 바로 지운다
    }
    if (d.moved) showSelBox(d);
  });

  window.addEventListener('mouseup', (ev) => {
    const d = state.drag;
    if (!d) return;
    state.drag = null;
    selBox.hidden = true;
    const L = state.layout;
    if (!L) return;
    if (d.moved) {
      const x0 = Math.max(L.pad.l, Math.min(d.x0, d.x1)), x1 = Math.min(L.pad.l + L.pw, Math.max(d.x0, d.x1));
      const y0 = Math.min(d.y0, d.y1), y1 = Math.max(d.y0, d.y1);
      state.sel = { t0: L.T(x0), t1: L.T(x1), m0: Math.max(0, L.M(y1)), m1: L.M(y0), top: y0 <= L.pad.t + 8, yMax: L.yMax };
      pause();
      state.only = null;
      state.focusSql = null;
      draw(); // 확정한 네모를 바로 그린다(다음 주기를 기다리지 않는다)
      refreshView();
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
    placeHover();
    canvas.style.cursor = best ? 'pointer' : 'crosshair';
    if (!best) { tip.hidden = true; return; }
    tip.textContent = '';
    const line = (text, cls) => tip.appendChild(el('div', cls, text));
    if (state.was === ALL) line(wasName(best.w), 'w');
    line((isBatch(best) ? '' : best.m + ' ') + best.u + (best.q ? '?' + best.q : ''));
    line(fmtMs(best.ms) + (isBatch(best) ? ' · ' + i18n('batch') : ' · ' + best.s) + ' · ' + fmtTime(best.ts, true));
    if (best.sc) line('SQL ' + best.sc + ' (' + fmtMs(best.st) + ')' + (best.n1 ? ' · ' + i18n('N+1 suspected') : ''));
    if (best.x) line(best.x, 'e');
    tip.hidden = false;
    const tx = Math.min(mx + 14, rect.width - tip.offsetWidth - 4);
    const ty = my + 14 + tip.offsetHeight > rect.height ? my - tip.offsetHeight - 10 : my + 14;
    tip.style.left = tx + 'px'; tip.style.top = ty + 'px';
  });
  canvas.addEventListener('mouseleave', () => { state.hover = null; tip.hidden = true; placeHover(); });

  // ---------------------------------------------------------------- 위 탭
  // ---------------------------------------------------------------- 문제점
  const PROBLEM = { err: 'Error', n1: 'N+1 suspected', many: 'Many SQL statements', sql: 'Slow SQL', http: 'Slow external call', code: 'Slow app code', startup: 'Slow startup' };
  const PROBLEM_CLS = { err: 'err', n1: 'warn', many: 'warn', sql: 'c-sql', http: 'c-http', code: 'c-code', startup: 'warn' };
  const SLOW_STARTUP = 60000;
  const errName = (r) => (r.x ? r.x.split(/[:\s]/)[0].split('.').pop() : 'HTTP ' + r.s);
  const problemKinds = (r) => APM_GUIDE.kinds(r, isStatic(r));

  /** 요청들을 문제 종류 + URL(에러는 에러 종류까지)로 묶는다. 많이 잃은 순 */
  function problemsOf(rows) {
    const m = new Map();
    for (const r of rows) {
      for (const kind of problemKinds(r)) {
        const key = kind + '\u0000' + groupKey(r) + (kind === 'err' ? '\u0000' + errName(r) : '');
        let p = m.get(key);
        if (!p) m.set(key, p = { key, kind, r, n: 0, weight: 0, top: -1, ms: 0 });
        const w = APM_GUIDE.weight(kind, r), rank = kind === 'err' ? r.ts : kind === 'n1' ? r.n1 : w; // 대표 요청: 가장 심한 것, 에러는 최근 것
        p.n++; p.weight += w; p.ms += r.ms;
        if (rank > p.top) { p.top = rank; p.r = r; }
      }
    }
    if (!state.sel) {
      // WAS 마다 마지막 기동이 1분을 넘으면
      const last = new Map();
      for (const r of state.startups) if (!last.has(r.w) || last.get(r.w).ts < r.ts) last.set(r.w, r);
      for (const r of last.values()) if (startupMs(r) >= SLOW_STARTUP) m.set('startup' + r.w, { key: 'startup' + r.w, kind: 'startup', r, n: 1, weight: startupMs(r), ms: startupMs(r) });
    }
    return [...m.values()].sort((a, b) => b.weight - a.weight);
  }
  const problemFact = (p) => {
    const r = p.r;
    if (p.kind === 'err') return errName(r) + (r.x ? ' ' + r.x.split(':').slice(1).join(':').trim() : '');
    if (p.kind === 'n1') return i18n('same SQL × {n}', { n: r.n1 });
    if (p.kind === 'many') return i18n('{n} SQL statements', { n: r.sc });
    if (p.kind === 'sql') return 'SQL ' + fmtMs(r.st) + ' / ' + fmtMs(r.ms);
    if (p.kind === 'http') return i18n('External call') + ' ' + fmtMs(r.ht) + ' / ' + fmtMs(r.ms);
    if (p.kind === 'startup') return fmtMs(startupMs(r));
    return i18n('App code') + ' ' + fmtMs(APM_GUIDE.weight('code', r)) + ' / ' + fmtMs(r.ms);
  };
  const problemWhere = (p) => (p.kind === 'startup' ? wasName(p.r.w) : reqLabel(p.r));

  /** 분포도 위 한 줄과 탭의 건수. 요청이 바뀌었을 때만 다시 센다 */
  let problemSig = '', openProblem = null;
  function findProblems(v) {
    const last = v[v.length - 1];
    const sig = [lang, state.was, v.length, v.length && keyOf(v[0]), last && keyOf(last), state.startups.length, !!state.sel].join('|');
    if (sig === problemSig) return;
    problemSig = sig;
    const list = problemsOf(v);
    $('navProblems').hidden = !list.length;
    $('navProblems').textContent = list.length.toLocaleString();
    const box = $('insight');
    box.textContent = '';
    box.hidden = !list.length;
    if (!list.length) return;
    box.appendChild(el('span', null, i18n('Look at these first')));
    // 종류가 다른 것부터 세 개
    const picks = list.filter((p, i) => list.findIndex((x) => x.kind === p.kind) === i).slice(0, 3);
    for (const p of picks) {
      const b = box.appendChild(el('button', 'chip'));
      b.appendChild(el('b', PROBLEM_CLS[p.kind], i18n(PROBLEM[p.kind])));
      b.appendChild(el('span', null, problemWhere(p)));
      b.appendChild(el('span', 'muted', problemFact(p)));
      b.title = problemWhere(p) + ' · ' + problemFact(p) + '\n' + i18n('See how to fix it');
      b.addEventListener('click', () => { openProblem = p.key; setView('problems'); });
    }
    if (list.length > picks.length) {
      const more = box.appendChild(el('button', 'as-link', i18n('All {n}', { n: list.length })));
      more.addEventListener('click', () => setView('problems'));
    }
  }

  function renderProblems() {
    const box = $('problems'), scroll = document.querySelector('.list-scroll'), top = scroll.scrollTop;
    const list = problemsOf(state.rows);
    box.hidden = false;
    box.textContent = '';
    $('list').textContent = '';
    state.listRows = null;
    $('listTitle').textContent = i18n('{n} problems', { n: list.length.toLocaleString() }) + ' · ' + i18n('{n} requests', { n: state.rows.length.toLocaleString() });
    if (!list.length) {
      box.appendChild(el('div', 'muted pad', i18n(state.rows.length ? 'No problems found: no errors, no repeated SQL and nothing over {ms} ms.' : 'No requests in this period.', { ms: APM_GUIDE.SLOW_MS })));
      return;
    }
    for (const p of list.slice(0, 50)) {
      const card = box.appendChild(el('div', 'problem' + (p.key === openProblem ? ' open' : '')));
      const head = card.appendChild(el('button', 'p-head'));
      head.setAttribute('aria-expanded', p.key === openProblem);
      head.appendChild(el('span', 'tog', p.key === openProblem ? '▾' : '▸'));
      head.appendChild(el('b', 'p-kind ' + PROBLEM_CLS[p.kind], i18n(PROBLEM[p.kind])));
      if (state.was === ALL && p.kind !== 'startup') head.appendChild(el('span', 'wdot')).style.background = state.colors[p.r.w] || OK;
      const where = head.appendChild(el('span', 'p-where', problemWhere(p)));
      where.title = (state.was === ALL ? wasName(p.r.w) + ' · ' : '') + problemWhere(p);
      head.appendChild(el('span', 'p-fact muted', problemFact(p)));
      head.appendChild(el('span', 'p-n', p.kind === 'startup' ? '' : i18n('{n} times', { n: p.n.toLocaleString() })));
      head.addEventListener('click', () => { openProblem = p.key === openProblem ? null : p.key; renderProblems(); });
      if (p.key === openProblem) renderProblemBody(card.appendChild(el('div', 'p-body')), p);
    }
    scroll.scrollTop = top;
  }

  const guideCache = new Map(); // 대표 요청의 상세. 실시간으로 다시 그릴 때마다 읽지 않는다
  async function renderProblemBody(body, p) {
    const k = keyOf(p.r);
    if (p.kind !== 'startup') {
      if (!guideCache.has(k)) {
        body.appendChild(el('div', 'muted', i18n('Loading…')));
        const full = await fetchRequest(p.r);
        if (guideCache.size > 50) guideCache.clear();
        if (full) guideCache.set(k, full);
        body.textContent = '';
        if (!full) { body.appendChild(el('div', 'muted', i18n('Detail is not available for this request.'))); return; }
      }
      renderGuide(body, p.kind, p.r, guideCache.get(k).d || {});
    } else {
      body.appendChild(el('p', 'p-why', i18n('This server took {t} to start.', { t: fmtMs(startupMs(p.r)) })));
      stepList(body, [['Open the startup analysis. It shows what took the time and how to shorten each part.'],
        ['Turn off what you do not need on your PC with a profile: message consumers, schedulers, cache warm-up.']]);
    }
    const bar = body.appendChild(el('div', 'p-actions'));
    const open = bar.appendChild(el('button', 'btn', i18n(p.kind === 'startup' ? 'Open the startup analysis' : p.kind === 'err' ? 'Open the latest request' : 'Open the worst request')));
    open.addEventListener('click', () => openDetail(p.r));
    if (p.n > 1) {
      const all = bar.appendChild(el('button', 'btn', i18n('Show these {n} requests', { n: p.n.toLocaleString() })));
      all.addEventListener('click', () => {
        const keys = new Set(state.rows.filter((r) => problemKinds(r).includes(p.kind) && groupKey(r) === groupKey(p.r) && (p.kind !== 'err' || errName(r) === errName(p.r))).map(keyOf));
        state.only = { kind: 'problem', keys };
        refreshView();
      });
    }
  }

  const stepList = (parent, steps) => {
    const ol = parent.appendChild(el('ol', 'p-steps'));
    steps.forEach(([text, vars]) => ol.appendChild(el('li', null, i18n(text, vars))));
  };
  /** 문제 하나의 이유, 근거(SQL, 메서드, 줄), 할 일. 문제점 탭과 상세의 가이드 탭이 같이 쓴다 */
  function renderGuide(body, kind, r, d) {
    const sqls = sqlsOf(d), res = d.res || {};
    let hot = null;
    for (const k of buildFlowTree(d.flow || [], sqls, [], d.http).nodes) {
      const ms = k.self - k.kids.reduce((a, x) => a + (x.type === 'sql' ? x.s.ms : x.type === 'http' ? x.h.ms : 0), 0);
      if (!hot || ms > hot.ms) hot = { c: k.n.c, m: k.n.m, ms };
    }
    // 원인 예외(마지막 Caused by) 안의 첫 앱 줄, 없으면 전체에서
    let line = null;
    const parts = ((d.err && d.err.stack) || '').split(/\n(?=\s*Caused by:)/).reverse();
    for (const part of parts) {
      const m = line ? null : part.split('\n').map((l) => FRAME.exec(l)).find((x) => x && !LIB_FRAME.test(x[2]) && !/\$\$/.test(x[2]));
      if (m) line = { c: m[2], m: m[3], file: m[4], line: m[5] };
    }
    const g = APM_GUIDE.guide(kind, r, d, sqls, hot, line);
    body.appendChild(el('p', 'p-why', i18n(...g.why)));
    if (kind === 'err' && d.err && d.err.type) body.appendChild(el('div', 'x', d.err.type + (d.err.msg ? ': ' + d.err.msg : '')));
    for (const f of g.facts) {
      const box = body.appendChild(el('div', 'p-evidence'));
      if (f.t === 'sql') {
        const top = box.appendChild(el('div', 'sql-meta'));
        top.appendChild(el('span', 'dur', (f.n ? '× ' + f.n + ' · ' : '') + fmtMs(f.n ? f.ms : f.s.ms)));
        if (f.s.mid) top.appendChild(midLink(f.s.mid, res[f.s.mid]));
        box.appendChild(sqlText(f.s.q || ''));
        if (f.s.x) box.appendChild(el('div', 'x', f.s.x));
      } else if (f.t === 'method') {
        box.appendChild(el('span', 'muted', i18n(f.label) + ' '));
        box.appendChild(methodLink(f.c, f.m));
        box.appendChild(el('span', 'muted', ' ' + fmtMs(f.ms)));
      } else if (f.t === 'http') {
        box.appendChild(el('div', 'http-line', f.h.m + ' ' + f.h.u + ' · ' + fmtMs(f.h.ms)));
      } else {
        box.appendChild(el('span', 'muted', i18n('First line of your code') + ' '));
        const a = box.appendChild(el('a', 'link frame', f.file + ':' + f.line));
        a.href = '#';
        a.title = i18n('Open in IntelliJ');
        a.addEventListener('click', (e) => { e.preventDefault(); openLine(f.c, f.m, f.line); });
      }
    }
    body.appendChild(el('div', 'side-title', i18n('Try this')));
    stepList(body, g.steps);
  }

  const VIEW_SORT = { live: 'ms', slow: 'ms', errors: 'ts', urls: 'total', sqls: 'total', pinned: 'ts' };
  function setView(v) {
    if (v === state.view && !state.only) return;
    const changed = v !== state.view;
    state.view = v;
    document.querySelectorAll('#nav button').forEach((b) => b.classList.toggle('on', b.dataset.view === v));
    document.body.classList.toggle('tabbed', v !== 'live');
    document.body.classList.toggle('no-chart', v === 'startup' || v === 'pinned');
    state.only = null;
    state.focusSql = null;
    state.listMode = v === 'pinned' ? 'pinned' : 'sel';
    if (changed) {
      if (VIEW_SORT[v]) $('sort').value = VIEW_SORT[v];
      $('list').textContent = '';
      $('listTitle').textContent = '';
      document.querySelector('.list-scroll').scrollTop = 0;
    }
    if (v !== 'live' && (layout.max === 'chart' || layout.min.has('list'))) {
      if (layout.max === 'chart') layout.max = '';
      layout.min.delete('list');
      applyLayout();
    }
    $('logTools').hidden = v !== 'logs';
    $('sortField').hidden = v === 'logs' || v === 'startup' || v === 'problems';
    $('closePanel').hidden = v !== 'live';
    $('startups').hidden = true;
    $('problems').hidden = true;
    state.drawSig = '';
    if (v === 'live' && !state.sel) { if (isLive()) resume(); else closePanel(); return; }
    refreshView();
    if (v === 'logs' && changed) $('logQ').focus({ preventScroll: true });
  }

  /** 지금 탭을 다시 그린다. 드래그한 구간이 있으면 그 안의 요청만 */
  let viewSig = '';
  function refreshView() {
    const v = state.view, s = state.sel;
    $('selChip').hidden = !s || v === 'startup' || v === 'pinned';
    if (s) $('selChip').textContent = fmtTime(s.t0, true) + ' – ' + fmtTime(s.t1, true) + ' ✕';
    $('panel').hidden = false;
    viewSig = viewSigNow();
    if (v === 'startup') { renderStartupView(); return; }
    state.group = state.only ? null : v === 'urls' ? 'url' : v === 'sqls' ? 'sql' : null;
    if (v === 'pinned') state.rows = [...state.pins.values()];
    else {
      state.rows = visible().filter((r) => inSel(r, s ? s.yMax : Infinity));
      if (v === 'errors') state.rows = state.rows.filter((r) => r.e);
    }
    if (v === 'logs') { loadLogs(); return; }
    $('sortField').hidden = v === 'problems' && !state.only;
    $('problems').hidden = true;
    if (v === 'problems' && !state.only) { renderProblems(); return; }
    const box = document.querySelector('.list-scroll'), top = box.scrollTop;
    renderList();
    box.scrollTop = top;
  }
  const viewSigNow = () => state.points.length + '|' + (state.points.length ? keyOf(state.points[state.points.length - 1]) : '') + '|' + Math.floor(Date.now() / 10000);

  /** 실시간이면 탭 내용도 따라간다. 상세를 보거나 글자를 고르는 중에는 바꾸지 않는다 */
  function tickView() {
    document.querySelectorAll('.su-elapsed').forEach((e) => { e.textContent = fmtMs(Date.now() - Number(e.dataset.since)); });
    if (state.view === 'live' || state.view === 'pinned' || state.view === 'startup' || !isLive() || state.paused || !$('pop').hidden) return;
    if (viewSig === viewSigNow() || logBusy || sqlBusy) return;
    if ((state.view === 'logs' || state.view === 'sqls') && Date.now() < readNext) return;
    // 줄이 바뀌면 누르려던 줄이 밀린다. 목록 위에서 마우스를 움직이거나 누르는 동안은 그대로 둔다
    if (listDown || Date.now() - listMoved < 2500) return;
    const sel = window.getSelection();
    if (sel && !sel.isCollapsed && $('listPane').contains(sel.anchorNode)) return;
    refreshView();
  }

  let listMoved = 0, listDown = false;
  $('listPane').addEventListener('mousemove', () => { listMoved = Date.now(); });
  $('listPane').addEventListener('mousedown', () => { listDown = true; });
  window.addEventListener('mouseup', () => { setTimeout(() => { listDown = false; }); }); // click 이 끝난 다음에 푼다

  // 로그와 SQL별은 하루 기록 파일을 읽는다. 실시간에서는 3초보다 자주, 걸린 시간의 10배보다 자주 읽지 않는다
  let readNext = 0;
  const readDone = (began) => { readNext = Date.now() + Math.max(3000, (Date.now() - began) * 10); };

  /** 분포도에 점이 없을 때: 왜 비었는지, 지금 어디까지 됐는지 */
  let emptySig = '';
  function updateEmpty() {
    const box = $('empty'), { from, to } = win();
    const hidden = state.points.filter((r) => r.ts >= from && r.ts <= to).length;
    const mine = state.wasList.filter((w) => state.was === ALL || w.id === state.was);
    const running = mine.filter((w) => w.running), starting = isLive() ? startingList() : [];
    const sig = [lang, state.loading, hidden, isLive(), running.map((w) => w.id), starting.map((w) => w.id + Math.floor((Date.now() - w.startedAt) / 1000))].join('|');
    if (sig === emptySig) return;
    emptySig = sig;
    box.textContent = '';
    if (state.loading) { box.appendChild(el('div', null, i18n('Loading…'))); return; }
    if (hidden) {
      box.appendChild(el('div', null, i18n('{n} requests are hidden by the filters above (search, errors only, static files, batch, URLs).', { n: hidden.toLocaleString() })));
      return;
    }
    if (!isLive()) { box.appendChild(el('div', null, i18n('No requests in this period.'))); return; }
    const names = (list) => list.slice(0, 3).map((w) => w.name).join(', ') + (list.length > 3 ? ' +' + (list.length - 3) : '');
    const steps = box.appendChild(el('ol', 'steps'));
    const step = (cls, title, text) => {
      const li = steps.appendChild(el('li', cls));
      li.appendChild(el('b', null, title));
      li.appendChild(el('span', null, text));
    };
    const up = running.filter((w) => !starting.includes(w));
    step(running.length ? 'done' : 'now', i18n('Start the server'),
      running.length ? names(running) : i18n('Run or Debug Tomcat or Spring Boot in IntelliJ.'));
    step(up.length ? 'done' : starting.length ? 'now' : '', i18n('Wait until it has started'),
      starting.length ? starting.slice(0, 3).map((w) => w.name + ' ' + fmtMs(Date.now() - w.startedAt)).join(', ') : up.length ? i18n('Started') : '');
    step(up.length ? 'now' : '', i18n('Open a page of your app'), i18n('Every request appears here as a dot.')
      + (up.length ? ' ' + i18n('No requests in the last 5 minutes.') : ''));
  }

  // ---------------------------------------------------------------- 로그 탭
  const LEVELS = ['ERROR', 'WARN', 'INFO', 'DEBUG'];
  const MAX_LOG_ROWS = 1000;
  const logLevels = new Set(); // 고른 레벨 번호. 비어 있으면 전부
  let logData = null, logBusy = false, logSeq = 0, logTimer = 0;

  /** 강조할 말: 서버(LogSearch)와 같은 규칙으로 나누고 제외(-)는 뺀다 */
  function logTerms() {
    const out = [];
    for (const m of $('logQ').value.matchAll(/(-?)"([^"]*)"?|(-?)(\S+)/g)) {
      const t = (m[2] != null ? m[2] : m[4]).trim();
      if (t && !(m[2] != null ? m[1] : m[3])) out.push(t);
    }
    return out;
  }
  /** text 를 넣되 찾은 말은 <mark> 로. 글자는 textContent 로만 들어간다 */
  function markText(parent, text, terms) {
    if (!terms.length) { parent.appendChild(document.createTextNode(text)); return parent; }
    const re = new RegExp(terms.map((t) => t.replace(/[.*+?^${}()|[\]\\]/g, '\\$&').replace(/\s+/g, '\\s+')).join('|'), 'gi');
    let last = 0;
    for (const m of text.matchAll(re)) {
      if (m.index > last) parent.appendChild(document.createTextNode(text.slice(last, m.index)));
      parent.appendChild(el('mark', null, m[0]));
      last = m.index + m[0].length;
    }
    if (last < text.length) parent.appendChild(document.createTextNode(text.slice(last)));
    return parent;
  }

  async function loadLogs() {
    const seq = ++logSeq, was = state.was, { from, to } = win(), s = state.sel;
    if (!was) return;
    if (!logData) $('listTitle').textContent = i18n('Loading…');
    logBusy = true;
    const began = Date.now();
    let data = null;
    try {
      const res = await fetch('/api/logs?was=' + encodeURIComponent(was) + '&from=' + Math.floor(s ? s.t0 : from) + '&to=' + Math.ceil(s ? s.t1 : to)
        + '&q=' + encodeURIComponent($('logQ').value.trim().slice(0, 200)) + '&lv=' + [...logLevels].sort().join(''), { cache: 'no-store' });
      if (res.ok) data = await res.json();
    } catch (e) { /* 아래에서 안내 */ }
    if (seq !== logSeq) return; // 그새 바꿨다
    logBusy = false;
    readDone(began);
    if (state.view !== 'logs' || state.was !== was) return;
    if (!data) { $('listTitle').textContent = i18n('Load failed'); return; }
    if (state.loading) return; // 요청 목록을 받으면 다시 부른다
    logData = data;
    renderLogView();
  }

  function renderLogView() {
    // 분포도에 보이는 요청의 로그만. 기동 로그는 구간을 고르지 않았을 때 함께 보인다
    const reqs = new Map(state.rows.map((r) => [keyOf(r), r]));
    if (!state.sel) for (const r of state.startups) reqs.set(keyOf(r), r);
    const sum = [0, 0, 0, 0];
    for (const k in logData.counts) if (reqs.has(k)) logData.counts[k].forEach((n, i) => { sum[i] += n; });
    const rows = logData.rows.filter((l) => reqs.has(l.k));
    const total = sum.reduce((a, n, i) => a + (!logLevels.size || logLevels.has(i) ? n : 0), 0);
    const shown = rows.slice(0, MAX_LOG_ROWS);

    const lv = $('logLevels');
    lv.textContent = '';
    LEVELS.forEach((name, i) => {
      const b = lv.appendChild(el('button', 'btn lv-btn ' + name + (logLevels.has(i) ? ' on' : '')));
      b.appendChild(el('span', null, name));
      b.appendChild(el('b', null, sum[i].toLocaleString()));
      b.title = i18n('Show only these levels');
      b.setAttribute('aria-pressed', logLevels.has(i));
      b.addEventListener('click', () => {
        if (logLevels.has(i)) logLevels.delete(i); else logLevels.add(i);
        loadLogs();
      });
    });
    $('listTitle').textContent = i18n('{n} log lines', { n: total.toLocaleString() })
      + (shown.length < total ? ' ' + i18n('(newest {n})', { n: shown.length.toLocaleString() }) : '');

    const box = document.querySelector('.list-scroll'), top = box.scrollTop, table = $('list');
    table.textContent = '';
    state.listRows = null;
    const showWas = state.was === ALL, terms = logTerms();
    const cols = ['Time'].concat(showWas ? ['WAS'] : [], ['Level', 'Class', 'Message', 'Request']);
    const head = table.appendChild(el('thead')).appendChild(el('tr'));
    cols.forEach((c) => head.appendChild(el('th', null, i18n(c))));
    const body = table.appendChild(el('tbody'));
    for (const l of shown) {
      const r = reqs.get(l.k);
      const tr = body.appendChild(el('tr', 'log-row'));
      const time = tr.appendChild(el('td', 'log-t', fmtDateTime(l.t) + '.' + String(l.t % 1000).padStart(3, '0')));
      time.title = new Date(l.t).toLocaleString();
      if (showWas) {
        const td = tr.appendChild(el('td'));
        td.appendChild(el('span', 'wdot')).style.background = state.colors[r.w] || OK;
        td.appendChild(document.createTextNode(wasName(r.w)));
      }
      tr.appendChild(el('td')).appendChild(el('span', 'lv ' + (l.lv || ''), l.lv || ''));
      const lg = tr.appendChild(el('td', 'log-c'));
      const name = lg.appendChild(el('button', 'as-link'));
      markText(name, (l.lg || '').split('.').pop(), terms);
      name.title = (l.lg || '') + ' · ' + i18n('Click to search only this class');
      name.addEventListener('click', (e) => {
        e.stopPropagation();
        const q = $('logQ'), add = (l.lg || '').trim();
        if (!q.value.toLowerCase().includes(add.toLowerCase())) q.value = (q.value.trim() + ' ' + add).trim();
        loadLogs();
      });
      const msg = tr.appendChild(el('td', 'url log-m'));
      const one = (l.msg || '').replace(/\s+/g, ' ').trim();
      // 찾은 말이 잘려서 안 보이면 그 앞부터 보인다
      const at = terms.length ? Math.min(...terms.map((t) => one.toLowerCase().indexOf(t.toLowerCase())).filter((i) => i >= 0)) : 0;
      markText(msg, (at > 90 && isFinite(at) ? '…' + one.slice(at - 40) : one).slice(0, 600), terms);
      if (l.x) markText(msg.appendChild(el('div', 'log-x')), l.x.replace(/\s+/g, ' ').slice(0, 600), terms);
      msg.title = (l.msg || '') + (l.x ? '\n' + l.x : '');
      const req = tr.appendChild(el('td', 'log-r', isStartup(r) ? i18n('Startup') + ' ' + appName(r) : reqLabel(r)));
      req.title = reqLabel(r);
      tr.title = i18n('Open the request that wrote this log');
      tr.addEventListener('click', () => { state.tab = 'log'; openDetail(r, true, l.i); });
    }
    if (!shown.length) {
      const td = body.appendChild(el('tr', 'none')).appendChild(el('td', 'muted pad', i18n(terms.length || logLevels.size
        ? 'No logs match. Try fewer words, another level or a longer period.'
        : 'No logs in this period. Logs written while handling requests, batches and startup are kept (Logback, Log4j2).')));
      td.colSpan = cols.length;
    }
    box.scrollTop = top;
  }

  // ---------------------------------------------------------------- 요청 목록
  /** URL별 요약의 묶음 키: WAS 전체 보기면 WAS 도 나눈다. 쿼리 문자열은 뺀다 */
  function groupKey(r) {
    return (state.was === ALL || state.listMode === 'pinned' ? r.w + '\u0000' : '') + (isBatch(r) ? '' : r.m + ' ') + r.u;
  }

  function groupStats(rows) {
    const m = new Map();
    for (const r of rows) {
      const k = groupKey(r);
      let g = m.get(k);
      if (!g) { g = { k, r, ms: [], err: 0, sc: 0, st: 0, n1: 0, last: 0 }; m.set(k, g); }
      g.ms.push(r.ms);
      if (r.e) g.err++;
      g.sc += r.sc || 0; g.st += r.st || 0;
      if (r.n1) g.n1++;
      if (r.ts > g.last) g.last = r.ts;
    }
    return [...m.values()].map((g) => {
      const ms = g.ms.sort((p, q) => p - q), n = ms.length;
      const total = ms.reduce((acc, v) => acc + v, 0);
      return Object.assign(g, { n, total, avg: total / n, p95: ms[Math.min(n - 1, Math.floor(n * 0.95))], max: ms[n - 1] });
    });
  }

  function renderList() {
    const sort = $('sort').value;
    const pinMode = state.listMode === 'pinned';
    const showWas = state.was === ALL || pinMode;
    $('panel').hidden = false;
    state.listRows = null; // 요약(URL별, SQL별)에서는 앞뒤로 넘기지 않는다
    if (state.group === 'url') { renderGroups(sort, showWas); return; }
    if (state.group === 'sql') { renderSqlGroups(sort); return; }
    const o = state.only;
    const all = !o ? state.rows : o.kind === 'url' ? state.rows.filter((r) => groupKey(r) === o.key) : state.rows.filter((r) => o.keys.has(keyOf(r)));
    const rows = all.slice().sort((a, b) =>
      sort === 'ts' ? b.ts - a.ts : sort === 'sql' ? (b.st || 0) - (a.st || 0) : b.ms - a.ms);
    const errs = rows.filter((r) => r.e).length;
    const title = $('listTitle');
    title.textContent = '';
    if (o) {
      const back = title.appendChild(el('button', 'btn back', '← ' + i18n(o.kind === 'url' ? 'By URL' : o.kind === 'sql' ? 'By SQL' : 'Problems')));
      back.addEventListener('click', () => { state.only = null; state.focusSql = null; refreshView(); });
      title.appendChild(document.createTextNode(' '));
    }
    title.appendChild(document.createTextNode(i18n(pinMode ? '{n} pinned requests' : '{n} requests', { n: rows.length.toLocaleString() })
      + (errs ? ' · ' + i18n('{n} errors', { n: errs }) : '') + (rows.length > MAX_LIST ? ' ' + i18n('(showing {n})', { n: MAX_LIST }) : '')));
    const table = $('list');
    table.textContent = '';
    const head = el('tr');
    const cols = ['Time'].concat(showWas ? ['WAS'] : [], ['Request', 'Status', 'Duration', 'SQL', 'Logs', '']).map((c) => i18n(c));
    cols.forEach((c) => head.appendChild(el('th', null, c)));
    table.appendChild(el('thead')).appendChild(head);
    const body = table.appendChild(el('tbody'));
    state.listRows = rows.slice(0, MAX_LIST);
    for (const r of state.listRows) {
      const tr = el('tr', r.e ? 'err' : '');
      tr.appendChild(el('td', null, pinMode ? fmtDateTime(r.ts) : fmtTime(r.ts, true)));
      if (showWas) {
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
      tr.appendChild(el('td', 'st', isBatch(r) ? i18n('batch') : String(r.s)));
      tr.appendChild(el('td', 'num', fmtMs(r.ms)));
      tr.appendChild(el('td', 'num', r.sc ? r.sc + ' · ' + fmtMs(r.st) : ''));
      tr.appendChild(el('td', 'num', r.lc ? String(r.lc) : ''));
      const flags = el('td');
      if (r.n1) flags.appendChild(el('span', 'badge warn', 'N+1'));
      if (r.e) flags.appendChild(el('span', 'badge err', i18n('Error')));
      tr.appendChild(flags);
      tr.addEventListener('click', () => openDetail(r));
      body.appendChild(tr);
    }
    if (!rows.length) {
      const td = body.appendChild(el('tr', 'none')).appendChild(el('td', 'muted pad', i18n(pinMode
        ? 'No pinned requests. Open a request and press "Pin" to keep it for comparison.'
        : state.sel ? 'No requests in the selected area.' : state.view === 'errors' ? 'No errors in this period.' : 'No requests in this period.')));
      td.colSpan = cols.length;
    }
    markActive();
    updateNav();
  }

  /** 고른 요청을 URL별로 묶어 건수·시간·SQL 을 본다. 줄을 누르면 그 URL 의 요청 목록으로 간다 */
  function renderGroups(sort, showWas) {
    const groups = groupStats(state.rows).sort((a, b) =>
      sort === 'ts' ? b.last - a.last : sort === 'sql' ? b.st - a.st : sort === 'total' ? b.total - a.total : b.p95 - a.p95);
    const errs = groups.reduce((acc, g) => acc + g.err, 0);
    $('listTitle').textContent = i18n('{n} URLs', { n: groups.length.toLocaleString() }) + ' · '
      + i18n('{n} requests', { n: state.rows.length.toLocaleString() }) + (errs ? ' · ' + i18n('{n} errors', { n: errs }) : '');
    const table = $('list');
    table.textContent = '';
    const head = el('tr');
    const cols = (showWas ? ['WAS'] : []).concat(['Request', 'Count', 'Errors', 'Avg', 'p95', 'Max', 'Total', 'SQL (avg)', '']);
    cols.forEach((c) => {
      const th = el('th', null, i18n(c));
      if (c === 'Total') th.title = i18n('Count × average: where the time went');
      head.appendChild(th);
    });
    table.appendChild(el('thead')).appendChild(head);
    const body = table.appendChild(el('tbody'));
    for (const g of groups.slice(0, MAX_LIST)) {
      const r = g.r;
      const tr = el('tr', g.err ? 'err' : '');
      if (showWas) {
        const td = el('td');
        const dot = el('span', 'wdot');
        dot.style.background = state.colors[r.w] || OK;
        td.appendChild(dot);
        td.appendChild(document.createTextNode(wasName(r.w)));
        tr.appendChild(td);
      }
      const url = el('td', 'url', (isBatch(r) ? '' : r.m + ' ') + r.u);
      url.title = url.textContent;
      tr.appendChild(url);
      tr.appendChild(el('td', 'num', g.n.toLocaleString()));
      tr.appendChild(el('td', 'num' + (g.err ? ' err-text' : ''), g.err ? g.err.toLocaleString() : ''));
      tr.appendChild(el('td', 'num', fmtMs(g.avg)));
      tr.appendChild(el('td', 'num', fmtMs(g.p95)));
      tr.appendChild(el('td', 'num', fmtMs(g.max)));
      tr.appendChild(el('td', 'num', fmtMs(g.total)));
      tr.appendChild(el('td', 'num', g.sc ? (Math.round((g.sc / g.n) * 10) / 10) + ' · ' + fmtMs(g.st / g.n) : ''));
      const flags = el('td');
      if (g.n1) {
        const b = flags.appendChild(el('span', 'badge warn', 'N+1'));
        b.title = i18n('{n} requests with N+1 suspected', { n: g.n1 });
      }
      tr.appendChild(flags);
      tr.title = i18n('Show these requests');
      tr.addEventListener('click', () => { state.only = { kind: 'url', key: g.k }; state.group = null; renderList(); });
      body.appendChild(tr);
    }
  }

  /** 고른 요청의 SQL 을 문장별로 묶어 횟수·평균·최대·총 시간을 본다. 줄을 누르면 그 SQL 을 실행한 요청 목록으로 간다 */
  let sqlBusy = false;
  let sqlCache = null; // { key, data } : 같은 기간이면 다시 읽지 않는다
  async function renderSqlGroups(sort) {
    const rows = state.rows;
    const title = $('listTitle'), table = $('list');
    if (!rows.length) { table.textContent = ''; title.textContent = i18n('No requests in this period.'); return; }
    let from = Infinity, to = 0;
    for (const r of rows) { if (r.ts < from) from = r.ts; if (r.ts > to) to = r.ts; }
    const key = state.was + '|' + from + '|' + to;
    let data = sqlCache && sqlCache.key === key ? sqlCache.data : null;
    if (!data) {
      if (!table.rows.length) title.textContent = i18n('Loading…');
      const began = Date.now();
      sqlBusy = true;
      try {
        const res = await fetch('/api/sqls?was=' + encodeURIComponent(state.was) + '&from=' + from + '&to=' + to, { cache: 'no-store' });
        if (!res.ok) throw new Error(res.status);
        data = await res.json();
      } catch (e) { if (state.rows === rows) title.textContent = i18n('Load failed'); return; } finally { sqlBusy = false; readDone(began); }
      sqlCache = { key, data };
      if (state.group !== 'sql' || state.rows !== rows) return; // 그새 바꿨다
    }
    table.textContent = '';
    const keys = new Set(rows.map(keyOf));
    const m = new Map();
    for (const [k, i, n, total, max, err] of data.rows) {
      if (!keys.has(k)) continue;
      let g = m.get(i);
      if (!g) m.set(i, g = { s: data.sqls[i], n: 0, total: 0, max: 0, err: 0, reqs: new Set() });
      g.n += n; g.total += total; g.err += err; g.reqs.add(k);
      if (max > g.max) g.max = max;
    }
    const groups = [...m.values()].map((g) => Object.assign(g, { avg: g.total / g.n, per: g.n / g.reqs.size }))
      .sort((a, b) => sort === 'total' || sort === 'ts' ? b.total - a.total : sort === 'sql' ? b.n - a.n : b.max - a.max);
    const reqs = new Set(); groups.forEach((g) => g.reqs.forEach((k) => reqs.add(k)));
    title.textContent = i18n('{n} SQL statements', { n: groups.length.toLocaleString() }) + ' · '
      + i18n('{n} requests', { n: reqs.size.toLocaleString() }) + (data.truncated ? ' · ' + i18n('partial (too many)') : '');
    const head = el('tr');
    ['SQL', 'Runs', 'Requests', 'Errors', 'Avg', 'Max', 'Total', ''].forEach((c) => {
      const th = el('th', null, i18n(c));
      if (c === 'Total') th.title = i18n('Runs × average: where the time went');
      head.appendChild(th);
    });
    table.appendChild(el('thead')).appendChild(head);
    const body = table.appendChild(el('tbody'));
    for (const g of groups.slice(0, MAX_LIST)) {
      const tr = el('tr', g.err ? 'err' : '');
      const q = tr.appendChild(el('td', 'url sql-cell'));
      const text = q.appendChild(sqlEl('div', 'sql-one', g.s.q.replace(/\s+/g, ' ').trim()));
      text.title = g.s.q.length > 2000 ? g.s.q.slice(0, 2000) + '…' : g.s.q;
      if (g.s.mid) q.appendChild(el('div', 'sql-mid')).appendChild(midLink(g.s.mid, g.s.res));
      tr.appendChild(el('td', 'num', g.n.toLocaleString()));
      tr.appendChild(el('td', 'num', g.reqs.size.toLocaleString()));
      tr.appendChild(el('td', 'num' + (g.err ? ' err-text' : ''), g.err ? g.err.toLocaleString() : ''));
      tr.appendChild(el('td', 'num', fmtMs(g.avg)));
      tr.appendChild(el('td', 'num', fmtMs(g.max)));
      tr.appendChild(el('td', 'num', fmtMs(g.total)));
      const flags = el('td');
      if (g.per >= N_PLUS_ONE) {
        const b = flags.appendChild(el('span', 'badge warn', '× ' + (Math.round(g.per * 10) / 10)));
        b.title = i18n('Runs per request on average (N+1 suspected)');
      }
      tr.appendChild(flags);
      tr.title = i18n('Show the requests that ran this SQL');
      tr.addEventListener('click', () => {
        state.only = { kind: 'sql', keys: g.reqs };
        state.focusSql = g.s.q;
        state.group = null;
        state.detailKey = null;
        renderList();
      });
      body.appendChild(tr);
    }
  }

  // ---------------------------------------------------------------- 상세
  /** keepTab: 앞뒤로 넘길 때는 보던 탭을 그대로 둔다 */
  async function openDetail(r, keepTab, logIndex) {
    state.detailKey = keyOf(r);
    state.focusLog = logIndex == null ? null : logIndex;
    if (!keepTab) state.tab = null;
    const box = $('detail');
    if ($('pop').hidden) {
      box.textContent = '';
      box.appendChild(el('div', 'muted pad', i18n('Loading…')));
      $('pop').hidden = false;
      $('detailPane').focus({ preventScroll: true });
    }
    markActive();
    updateNav();
    let full = null;
    try {
      const res = await fetch('/api/request?was=' + encodeURIComponent(r.w) + '&id=' + encodeURIComponent(r.id) + '&ts=' + r.ts, { cache: 'no-store' });
      if (res.ok) full = await res.json();
    } catch (e) { /* 아래에서 안내 */ }
    if (state.detailKey !== keyOf(r)) return; // 그새 다른 요청을 골랐다
    state.detail = { r, full };
    renderDetail(full || Object.assign({ d: null }, r), r);
  }

  function renderDetail(full, r) {
    const box = $('detail');
    box.textContent = '';
    const d = full.d || { sql: [], log: [] };
    const sqls = sqlsOf(d), logs = d.log || [];
    const startup = isStartup(r);
    const flow = d.flow || [], https = d.http || [];
    const found = startup || !full.d ? [] : problemKinds(r);

    const head = box.appendChild(el('div', 'd-head'));
    const left = head.appendChild(el('div', 'd-main'));
    const title = left.appendChild(el('div', 'd-title', (isBatch(r) ? '' : r.m + ' ') + r.u + (r.q ? '?' + r.q : '')));
    if (isBatch(r)) title.appendChild(el('span', 'badge batch', i18n(startup ? 'Startup' : 'Batch')));
    if (r.e) title.appendChild(el('span', 'badge err', i18n(d.err && d.err.handled ? 'Handled error' : 'Error')));
    if (r.n1) title.appendChild(el('span', 'badge warn', i18n('N+1 suspected')));
    const meta = left.appendChild(el('div', 'd-meta'));
    const add = (t) => meta.appendChild(el('span', null, t));
    if (!isBatch(r)) add(i18n('Status') + ' ' + r.s);
    add(new Date(r.ts).toLocaleString());
    if (state.was === ALL || state.listMode === 'pinned') add(wasName(r.w));
    if (r.th) add(i18n('Thread') + ' ' + r.th);
    if (r.async) add(i18n('Async (partial)'));

    // 큰 숫자: 무엇이 시간을 썼는지 열자마자 보인다
    const nums = head.appendChild(el('div', 'd-nums'));
    const num = (label, value, cls) => {
      const n = nums.appendChild(el('div', cls));
      n.appendChild(el('span', null, label));
      n.appendChild(el('b', null, value));
    };
    // SQL 과 외부 호출을 뺀 나머지가 앱 코드 시간이다
    const code = Math.max(0, r.ms - (r.st || 0) - (r.ht || 0));
    num(i18n('Duration'), fmtMs(startup ? startupMs(r) : r.ms));
    if (startup) num('Bean', (r.beans || 0).toLocaleString());
    else num(i18n('App code'), fmtMs(code), 'c-code');
    num('SQL', r.sc ? fmtMs(r.st) : '-', 'c-sql');
    if (r.hc || !startup) num(i18n('External call'), r.hc ? fmtMs(r.ht || 0) : '-', 'c-http');
    if (full.d) renderActions(head, r);
    if (!full.d) {
      box.appendChild(el('div', 'muted pad', i18n('Detail is not available for this request.')));
      return;
    }

    const cols = box.appendChild(el('div', 'd-cols' + (startup ? ' one' : '')));
    const side = startup ? null : cols.appendChild(el('div', 'd-side'));
    const main = cols.appendChild(el('div', 'd-body'));
    const tabs = main.appendChild(el('div', 'tabs'));
    const body = main.appendChild(el('div', 'tab-body'));
    const defs = [
      ...(startup ? [['startup', i18n('Slowest'), () => renderStartup(body, flow, sqls, logs, d, r)]] : []),
      ['flow', i18n('Flow') + ' (' + (flow.length + (d.flowDrop || 0)) + ')', () => renderFlow(body, flow, sqls, logs, d, r)],
      ['sql', 'SQL (' + (r.sc || 0) + ')', () => renderSql(body, sqls, d, r)],
      // 외부 HTTP 호출이 있는 요청만 탭을 보인다
      ...(r.hc ? [['http', 'HTTP (' + r.hc + ')', () => renderHttp(body, https, d, r)]] : []),
      ['log', i18n('Logs') + ' (' + (r.lc || 0) + ')', () => renderLogs(body, logs, d)],
      ['err', i18n('Error'), () => renderError(body, d.err)],
      ...(found.length ? [['guide', i18n('How to fix') + ' (' + found.length + ')', () => found.forEach((k) => {
        const box = body.appendChild(el('div', 'p-section'));
        box.appendChild(el('b', 'p-kind ' + PROBLEM_CLS[k], i18n(PROBLEM[k])));
        renderGuide(box, k, r, d);
      })]] : []),
    ];
    const bySql = sqls.some(sqlHit) && (state.focusSql != null || !r.u.toLowerCase().includes(state.sqlQ)); // SQL 로 찾은 요청이면 SQL 탭부터
    const auto = startup ? 'startup' : bySql ? 'sql' : flow.length ? 'flow' : d.err ? 'err' : sqls.length ? 'sql' : logs.length ? 'log' : 'sql';
    const buttons = {};
    const show = (id) => {
      Object.keys(buttons).forEach((k) => buttons[k].classList.toggle('on', k === id));
      body.textContent = '';
      body.scrollTop = 0;
      defs.find((x) => x[0] === id)[2]();
    };
    const choose = (id) => { state.tab = id; show(id); };
    for (const [id, label] of defs) {
      const b = tabs.appendChild(el('button', null, label));
      if (id === 'err' && !d.err) b.disabled = true;
      if (id === 'guide') b.className = 'guide-tab';
      b.addEventListener('click', () => choose(id));
      buttons[id] = b;
    }
    if (side) renderSide(side, { r, d, flow, sqls, https, code, choose, buttons });
    show(state.tab && buttons[state.tab] && !buttons[state.tab].disabled ? state.tab : auto);
    if (state.focusLog != null) {
      const line = body.querySelector('.logs tr.focus');
      if (line) line.scrollIntoView({ block: 'center' });
    }
  }

  /** 상세 왼쪽: 앱 코드·SQL·외부 호출이 차지한 비율과 가장 느린 곳 */
  function renderSide(side, { r, d, flow, sqls, https, code, choose, buttons }) {
    const total = Math.max(r.ms, 0.01);
    side.appendChild(el('div', 'side-title', i18n('Where the time went')));
    const part = (label, ms, n, cls, tab) => {
      const row = side.appendChild(el(tab ? 'button' : 'div', 'part ' + cls + (n ? '' : ' zero')));
      const top = row.appendChild(el('div', 'part-top'));
      top.appendChild(el('span', null, label));
      if (n) top.appendChild(el('span', 'badge', n.toLocaleString()));
      top.appendChild(el('b', null, n || ms ? fmtMs(ms) : '-'));
      top.appendChild(el('span', 'pct', n || ms ? Math.min(100, Math.round((ms / total) * 100)) + '%' : ''));
      row.appendChild(el('div', 'part-bar')).appendChild(el('i')).style.width = Math.min(100, (ms / total) * 100) + '%';
      if (tab) row.addEventListener('click', () => choose(tab));
    };
    part(i18n('App code'), code, flow.length + (d.flowDrop || 0), 'c-code', 'flow');
    part('SQL', r.st || 0, r.sc || 0, 'c-sql', 'sql');
    part(i18n('External call'), r.ht || 0, r.hc || 0, 'c-http', buttons.http && 'http');

    // 메서드는 안쪽(메서드, SQL, 외부 호출)을 뺀 시간으로 견준다
    const items = buildFlowTree(flow, sqls, [], https).nodes.map((k) => {
      const inner = k.kids.reduce((a, x) => a + (x.type === 'sql' ? x.s.ms : x.type === 'http' ? x.h.ms : 0), 0);
      return { cls: 'c-code', tab: 'flow', ms: Math.max(0, k.self - inner), text: (k.n.c || '').split('.').pop() + '.' + k.n.m };
    });
    sqls.forEach((s) => items.push({ cls: 'c-sql', tab: 'sql', ms: s.ms, text: s.mid || (s.q || '').replace(/\s+/g, ' ').trim().slice(0, 200) }));
    https.forEach((h) => items.push({ cls: 'c-http', tab: 'http', ms: h.ms, text: h.m + ' ' + h.u.replace(/^\w+:\/\/[^/]+(?=\/)/, ''), full: h.m + ' ' + h.u }));
    const top = items.filter((x) => x.ms >= 1).sort((a, b) => b.ms - a.ms).slice(0, 5);
    if (!top.length) return;
    side.appendChild(el('div', 'side-title', i18n('Slowest')));
    for (const x of top) {
      const row = side.appendChild(el('button', 'top-slow ' + x.cls));
      row.appendChild(el('i'));
      const t = row.appendChild(el('span', null, x.text));
      t.title = x.full || x.text;
      row.appendChild(el('b', null, fmtMs(x.ms)));
      row.addEventListener('click', () => { if (buttons[x.tab]) choose(x.tab); });
    }
  }

  // ---------------------------------------------------------------- 고정, 비교
  const sameReq = (a, b) => a.m === b.m && a.u === b.u;
  const reqLabel = (r) => (isBatch(r) ? '' : r.m + ' ') + r.u;

  async function loadPins() {
    try {
      const list = await (await fetch('/api/pinned?was=*', { cache: 'no-store' })).json();
      state.pins = new Map(list.map((r) => [keyOf(r), r]));
    } catch (e) { /* 다음에 다시 */ }
    $('navPinned').hidden = !state.pins.size;
    $('navPinned').textContent = state.pins.size.toLocaleString();
    if (state.view === 'pinned') refreshView();
  }

  function post(path, params) {
    const qs = Object.keys(params).map((k) => encodeURIComponent(k) + '=' + encodeURIComponent(params[k])).join('&');
    return fetch(path + '?' + qs, { method: 'POST', headers: { 'X-APM': '1' }, cache: 'no-store' });
  }

  let toastTimer = null;
  function toast(text) {
    const t = $('toast');
    t.textContent = text;
    t.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { t.hidden = true; }, 3500);
  }

  /** IntelliJ 에서 연다. 플러그인이 열린 프로젝트에서 찾는다. */
  async function openInIde(params, what) {
    try {
      const res = await post('/api/open', params);
      if (res.ok) toast(i18n('Opened in IntelliJ') + ': ' + what);
      else if (res.status === 404) toast(i18n('Not found in open IntelliJ projects') + ': ' + what);
      else toast(i18n('Could not open') + ': ' + what);
    } catch (e) { toast(i18n('BackendLab APM server is not reachable.')); }
  }
  const openMapper = (mid, res) => openInIde({ kind: 'mapper', id: mid, res: res || '' }, mid);
  const openMethod = (c, m) => openInIde({ kind: 'method', c, m }, c.split('.').pop() + '.' + m);
  const openLine = (c, m, line) => openInIde({ kind: 'line', c, m, line }, c.split('.').pop() + ':' + line);

  function renderActions(head, r) {
    const bar = head.appendChild(el('div', 'd-actions'));
    if (isStartup(r)) { renderStartupActions(bar, r); return; }
    const pinned = state.pins.has(keyOf(r));
    const pin = bar.appendChild(el('button', 'btn' + (pinned ? ' on' : ''), '📌 ' + i18n(pinned ? 'Pinned' : 'Pin')));
    pin.title = i18n('Pinned requests are kept after the retention period, for before/after comparison');
    pin.addEventListener('click', async () => {
      const on = !state.pins.has(keyOf(r));
      const res = await post(on ? '/api/pin' : '/api/unpin', { was: r.w, id: r.id, ts: r.ts }).catch(() => null);
      if (!res || !res.ok) { toast(i18n(on ? 'Could not pin this request.' : 'Could not unpin this request.')); return; }
      await loadPins();
      pin.className = 'btn' + (on ? ' on' : '');
      pin.textContent = '📌 ' + i18n(on ? 'Pinned' : 'Pin');
    });
    const prev = bar.appendChild(el('button', 'btn', i18n('Compare with previous')));
    prev.title = i18n('Compare with the previous {r}', { r: reqLabel(r) });
    prev.addEventListener('click', () => comparePrevious(r, false));
    const run = bar.appendChild(el('button', 'btn', i18n('Compare with before restart')));
    run.title = i18n('Compare with the last {r} before this server was restarted', { r: reqLabel(r) });
    run.addEventListener('click', () => comparePrevious(r, true));
    const others = [...state.pins.values()].filter((p) => keyOf(p) !== keyOf(r)).sort((a, b) => b.ts - a.ts);
    if (others.length) {
      const base = others.find((p) => sameReq(p, r)) || others[0];
      const cmp = bar.appendChild(el('button', 'btn', i18n('Compare with pinned')));
      cmp.title = i18n('Compare with pinned {r}', { r: reqLabel(base) }) + ' (' + fmtDateTime(base.ts) + ')';
      cmp.addEventListener('click', async () => {
        const full = await fetchRequest(base);
        if (!full) { toast(i18n('The pinned request could not be loaded.')); return; }
        showCompare(Object.assign(full, { w: base.w }), r);
      });
    }
  }

  /** 같은 SQL 은 요청 안에서 처음 한 번만 문장이 저장되고 이후는 번호("qr")만 있다. 문장을 채워 돌려준다 */
  function sqlsOf(d) {
    const list = (d && d.sql) || [];
    for (const s of list) {
      if (s.q == null && s.qr != null && list[s.qr]) s.q = list[s.qr].q;
    }
    return list;
  }

  async function fetchRequest(r) {
    try {
      const res = await fetch('/api/request?was=' + encodeURIComponent(r.w) + '&id=' + encodeURIComponent(r.id) + '&ts=' + r.ts, { cache: 'no-store' });
      return res.ok ? await res.json() : null;
    } catch (e) { return null; }
  }

  async function comparePrevious(r, otherRun) {
    let res = null;
    try {
      res = await fetch('/api/previous?was=' + encodeURIComponent(r.w) + '&id=' + encodeURIComponent(r.id) + '&ts=' + r.ts
        + (otherRun ? '&run=1' : ''), { cache: 'no-store' });
    } catch (e) { /* 아래 */ }
    if (!res || !res.ok) {
      toast(i18n(otherRun ? 'No earlier {r} from before the last restart.' : 'No earlier {r}.', { r: reqLabel(r) }));
      return;
    }
    const prev = await res.json();
    showCompare(Object.assign(prev, { w: r.w }), r);
  }

  /** a = 전(기준), b = 후. b 는 지금 상세에 띄운 요청이다. */
  async function showCompare(a, bSummary) {
    const key = state.detailKey;
    const b = state.detail && state.detail.full ? state.detail.full : await fetchRequest(bSummary);
    if (!b || state.detailKey !== key) return;
    b.w = bSummary.w;
    renderCompare(a, b);
  }

  function changeCell(before, after, fmt, lowerIsBetter = true) {
    const td = el('td', 'num chg');
    if (before == null || after == null) return td;
    const diff = after - before;
    if (Math.abs(diff) < 1e-9) { td.textContent = '='; td.classList.add('same'); return td; }
    const pct = before ? Math.round((diff / before) * 100) : null;
    td.textContent = (diff > 0 ? '+' : '−') + fmt(Math.abs(diff)) + (pct != null && isFinite(pct) ? ' (' + (pct > 0 ? '+' : '') + pct + '%)' : '');
    const big = Math.abs(diff) >= Math.max(fmt === fmtMs ? 1 : 0.5, Math.abs(before) * 0.1);
    if (big) td.classList.add((diff > 0) === lowerIsBetter ? 'worse' : 'better');
    return td;
  }
  const fmtN = (v) => (Math.round(v * 10) / 10).toLocaleString();

  function renderCompare(a, b) {
    const box = $('detail');
    box.textContent = '';
    const head = box.appendChild(el('div', 'd-head'));
    const top = head.appendChild(el('div', 'd-title'));
    const back = top.appendChild(el('button', 'btn back', '← ' + i18n('Back')));
    back.addEventListener('click', () => {
      if (state.detail) renderDetail(state.detail.full || Object.assign({ d: null }, state.detail.r), state.detail.r);
    });
    top.appendChild(document.createTextNode(' ' + i18n('Compare') + ' · ' + reqLabel(b)));
    const restarted = History_pid(a.id) !== History_pid(b.id) || a.w !== b.w;
    const sub = head.appendChild(el('div', 'd-meta'));
    sub.appendChild(el('span', null, i18n(restarted ? 'Before and after a restart' : 'Same server run')));
    if (!sameReq(a, b)) sub.appendChild(el('span', 'warn-text', i18n('Different requests') + ': ' + reqLabel(a) + ' vs ' + reqLabel(b)));

    const da = a.d || {}, db = b.d || {};
    const sqlA = sqlsOf(da), sqlB = sqlsOf(db), flowA = da.flow || [], flowB = db.flow || [];

    const body = box.appendChild(el('div', 'tab-body'));
    // 한 건끼리는 워밍업 등으로 흔들리므로, 실행이 다르면 각 실행의 같은 요청 전체를 중앙값·평균으로 먼저 보여준다
    const startup = isStartup(a) && isStartup(b);
    if (restarted && !startup) renderRunStats(body.appendChild(el('div')), a, b);
    body.appendChild(el('div', 'cmp-title', i18n(startup ? 'These two startups' : 'These two requests')));
    const t = body.appendChild(el('table', 'cmp'));
    const hr = t.appendChild(el('thead')).appendChild(el('tr'));
    ['', 'Before', 'After', 'Change'].forEach((c) => hr.appendChild(el('th', null, i18n(c))));
    const tb = t.appendChild(el('tbody'));
    const whenCell = (x) => {
      const td = el('td', 'num');
      const link = td.appendChild(el('a', 'link', fmtDateTime(x.ts)));
      link.href = '#';
      link.title = i18n('Open this request');
      link.addEventListener('click', (e) => { e.preventDefault(); openDetail(x); });
      if (state.pins.has(keyOf(x))) td.appendChild(el('span', 'badge', i18n('Pinned')));
      return td;
    };
    const timeRow = tb.appendChild(el('tr'));
    timeRow.appendChild(el('td', null, i18n('Time')));
    timeRow.appendChild(whenCell(a));
    timeRow.appendChild(whenCell(b));
    timeRow.appendChild(el('td'));
    const row = (label, va, vb, fmt, lowerIsBetter) => {
      const tr = tb.appendChild(el('tr'));
      tr.appendChild(el('td', null, i18n(label)));
      tr.appendChild(el('td', 'num', va == null ? '-' : fmt(va)));
      tr.appendChild(el('td', 'num', vb == null ? '-' : fmt(vb)));
      tr.appendChild(changeCell(va, vb, fmt, lowerIsBetter));
    };
    if (startup) {
      row('Total', startupMs(a), startupMs(b), fmtMs);
      row('Beans', a.beans || 0, b.beans || 0, fmtN);
    } else row('Duration', a.ms, b.ms, fmtMs);
    row('SQL count', a.sc || 0, b.sc || 0, fmtN);
    row('SQL time', a.st || 0, b.st || 0, fmtMs);
    row('Log lines', a.lc || 0, b.lc || 0, fmtN);
    if (a.hc || b.hc) {
      row('HTTP calls', a.hc || 0, b.hc || 0, fmtN);
      row('HTTP time', a.ht || 0, b.ht || 0, fmtMs);
    }
    if (!startup) row('Methods traced', flowA.length + (da.flowDrop || 0), flowB.length + (db.flowDrop || 0), fmtN);
    const st = tb.appendChild(el('tr'));
    st.appendChild(el('td', null, i18n('Result')));
    const res = (x) => el('td', 'num' + (x.e ? ' err-text' : ''), (isStartup(x) ? i18n(x.e ? 'Failed' : 'Started') : isBatch(x) ? i18n('batch') : i18n('Status') + ' ' + x.s) + (x.e ? ' · ' + i18n('Error') : ''));
    st.appendChild(res(a)); st.appendChild(res(b)); st.appendChild(el('td'));


    // SQL: 같은 문장끼리 횟수와 시간을 비교한다
    const groupSql = (list) => {
      const m = new Map();
      for (const s of list) {
        const k = (s.q || '').replace(/\s+/g, ' ').trim();
        const g = m.get(k) || { q: s.q, mid: s.mid, n: 0, ms: 0 };
        g.n++; g.ms += s.ms;
        m.set(k, g);
      }
      return m;
    };
    const ga = groupSql(sqlA), gb = groupSql(sqlB);
    const keys = [...new Set([...ga.keys(), ...gb.keys()])];
    const sqlRows = keys.map((k) => ({ k, a: ga.get(k), b: gb.get(k) }))
      .map((x) => Object.assign(x, { diff: (x.b ? x.b.ms : 0) - (x.a ? x.a.ms : 0), dn: (x.b ? x.b.n : 0) - (x.a ? x.a.n : 0) }))
      .sort((x, y) => (Math.abs(y.dn) > 0) - (Math.abs(x.dn) > 0) || Math.abs(y.diff) - Math.abs(x.diff));
    body.appendChild(el('div', 'cmp-title', 'SQL (' + sqlA.length + ' → ' + sqlB.length + ')'));
    if (!sqlRows.length) body.appendChild(el('div', 'muted', i18n('No SQL in either request.')));
    else {
      const res2 = Object.assign({}, da.res || {}, db.res || {});
      const st2 = body.appendChild(el('table', 'cmp'));
      const h2 = st2.appendChild(el('thead')).appendChild(el('tr'));
      ['SQL', 'Before', 'After', 'Change'].forEach((c) => h2.appendChild(el('th', null, i18n(c))));
      const b2 = st2.appendChild(el('tbody'));
      for (const x of sqlRows.slice(0, 200)) {
        const g = x.b || x.a;
        const tr = b2.appendChild(el('tr', x.a && x.b ? '' : x.b ? 'added' : 'removed'));
        const td = tr.appendChild(el('td', 'q'));
        if (!x.a) td.appendChild(el('span', 'badge warn', i18n('new')));
        if (!x.b) td.appendChild(el('span', 'badge', i18n('gone')));
        if (g.mid) td.appendChild(midLink(g.mid, res2[g.mid]));
        const q = td.appendChild(sqlEl('code', null, g.q));
        q.title = i18n('Click to expand');
        q.addEventListener('click', () => { q.classList.toggle('open'); paintSql(q); });
        const cell = (v) => el('td', 'num', v ? '× ' + v.n + ' · ' + fmtMs(v.ms) : '-');
        tr.appendChild(cell(x.a));
        tr.appendChild(cell(x.b));
        tr.appendChild(changeCell(x.a ? x.a.ms : 0, x.b ? x.b.ms : 0, fmtMs));
      }
    }

    // 외부 HTTP: 메서드 + URL(쿼리 제외)별 횟수와 시간
    const httpA = da.http || [], httpB = db.http || [];
    if (httpA.length || httpB.length) {
      const groupHttp = (list) => {
        const m = new Map();
        for (const h of list) {
          const k = h.m + ' ' + h.u.split('?')[0];
          const g = m.get(k) || { n: 0, ms: 0 };
          g.n++; g.ms += h.ms;
          m.set(k, g);
        }
        return m;
      };
      const ha = groupHttp(httpA), hb = groupHttp(httpB);
      const hk = [...new Set([...ha.keys(), ...hb.keys()])].map((k) => ({ k, a: ha.get(k), b: hb.get(k) }))
        .sort((x, y) => Math.abs((y.b ? y.b.ms : 0) - (y.a ? y.a.ms : 0)) - Math.abs((x.b ? x.b.ms : 0) - (x.a ? x.a.ms : 0)));
      body.appendChild(el('div', 'cmp-title', 'HTTP (' + httpA.length + ' → ' + httpB.length + ')'));
      const ht = body.appendChild(el('table', 'cmp'));
      const h3 = ht.appendChild(el('thead')).appendChild(el('tr'));
      ['HTTP', 'Before', 'After', 'Change'].forEach((c) => h3.appendChild(el('th', null, i18n(c))));
      const b3 = ht.appendChild(el('tbody'));
      for (const x of hk.slice(0, 100)) {
        const tr = b3.appendChild(el('tr', x.a && x.b ? '' : x.b ? 'added' : 'removed'));
        const td = tr.appendChild(el('td', 'q'));
        if (!x.a) td.appendChild(el('span', 'badge warn', i18n('new')));
        if (!x.b) td.appendChild(el('span', 'badge', i18n('gone')));
        td.appendChild(el('code', null, x.k));
        const cell = (v) => el('td', 'num', v ? '× ' + v.n + ' · ' + fmtMs(v.ms) : '-');
        tr.appendChild(cell(x.a));
        tr.appendChild(cell(x.b));
        tr.appendChild(changeCell(x.a ? x.a.ms : 0, x.b ? x.b.ms : 0, fmtMs));
      }
    }

    // 흐름: 메서드별 호출 수와 시간
    const groupFlow = (list) => {
      const m = new Map();
      // 기동은 단계가 깊게 겹친다. 안쪽 단계를 뺀 자기 시간으로 비교해야 원인이 바로 보인다
      const selfs = startup ? buildFlowTree(list, [], []).nodes.map((x) => Math.max(0, x.self)) : null;
      for (let i = 0; i < list.length; i++) {
        const n = list[i];
        const name = startup ? n.m.replace(/^\(inner bean\)#[0-9a-f]+$/, '(inner bean)') : n.m; // # 뒤는 기동마다 바뀐다
        const k = (n.k || '') + ' ' + n.c + '.' + name;
        const g = m.get(k) || { c: n.c, m: name, k: n.k, n: 0, ms: 0, x: 0 };
        g.n++; g.ms += selfs ? selfs[i] : n.ms; if (n.x) g.x++;
        m.set(k, g);
      }
      return m;
    };
    if (flowA.length || flowB.length) {
      const fa = groupFlow(flowA), fb = groupFlow(flowB);
      const fk = [...new Set([...fa.keys(), ...fb.keys()])].map((k) => ({ a: fa.get(k), b: fb.get(k) }))
        .map((x) => Object.assign(x, { diff: (x.b ? x.b.ms : 0) - (x.a ? x.a.ms : 0) }))
        .filter((x) => !startup || Math.abs(x.diff) >= 5) // 기동 단계는 수백 개라 거의 같은 것은 뺀다
        .sort((x, y) => Math.abs(y.diff) - Math.abs(x.diff));
      body.appendChild(el('div', 'cmp-title', (startup ? i18n('Steps that changed by 5 ms or more, time without inner steps') : i18n('Methods')) + ' (' + fk.length + ')'));
      const ft = body.appendChild(el('table', 'cmp'));
      const h3 = ft.appendChild(el('thead')).appendChild(el('tr'));
      [startup ? 'Step' : 'Method', 'Before', 'After', 'Change'].forEach((c) => h3.appendChild(el('th', null, i18n(c))));
      const b3 = ft.appendChild(el('tbody'));
      for (const x of fk.slice(0, 100)) {
        const g = x.b || x.a;
        // 1ms 미만인 기동 단계는 기록에 없다. 한쪽에만 있어도 새로 생겼다고 할 수 없다
        const tr = b3.appendChild(el('tr', startup || (x.a && x.b) ? '' : x.b ? 'added' : 'removed'));
        const td = tr.appendChild(el('td', 'mname'));
        if (!startup && !x.a) td.appendChild(el('span', 'badge warn', i18n('new')));
        if (!startup && !x.b) td.appendChild(el('span', 'badge', i18n('gone')));
        if ((x.b && x.b.x) && !(x.a && x.a.x)) td.appendChild(el('span', 'badge err', i18n('threw')));
        if (g.k) stepName(td, g); else td.appendChild(methodLink(g.c, g.m));
        const cell = (v) => el('td', 'num', v ? '× ' + v.n + ' · ' + fmtMs(v.ms) : startup ? i18n('under 1 ms or none') : '-');
        tr.appendChild(cell(x.a));
        tr.appendChild(cell(x.b));
        tr.appendChild(changeCell(x.a ? x.a.ms : 0, x.b ? x.b.ms : 0, fmtMs));
      }
    }
  }
  const History_pid = (id) => String(id || '').split('-')[0];

  async function sameInRun(x) {
    try {
      const res = await fetch('/api/same?was=' + encodeURIComponent(x.w) + '&id=' + encodeURIComponent(x.id) + '&ts=' + x.ts
        + '&pids=' + History_pid(x.id), { cache: 'no-store' });
      return res.ok ? await res.json() : null;
    } catch (e) { return null; }
  }

  function runStats(list) {
    const ms = list.map((r) => r.ms).sort((p, q) => p - q);
    const n = ms.length;
    const avg = (f) => list.reduce((acc, r) => acc + (f(r) || 0), 0) / n;
    return {
      n, from: Math.min(...list.map((r) => r.ts)), to: Math.max(...list.map((r) => r.ts)),
      med: n % 2 ? ms[(n - 1) / 2] : (ms[n / 2 - 1] + ms[n / 2]) / 2,
      avg: avg((r) => r.ms), p95: ms[Math.min(n - 1, Math.floor(n * 0.95))], max: ms[n - 1],
      sc: avg((r) => r.sc), st: avg((r) => r.st), err: list.filter((r) => r.e).length,
    };
  }

  async function renderRunStats(box, a, b) {
    box.appendChild(el('div', 'muted', i18n('Loading run averages…')));
    const key = state.detailKey;
    const [la, lb] = await Promise.all([sameInRun(a), sameInRun(b)]);
    if (state.detailKey !== key) return;
    box.textContent = '';
    if (!la || !lb || !la.length || !lb.length) return;
    // 실행 직후 첫 요청은 클래스 로딩·JIT·커넥션 풀 준비로 느리다. 3건 이상이면 빼고 센다
    const warm = (list) => {
      if (list.length < 3) return { list, cut: 0 };
      const first = list.reduce((m, r) => (r.ts < m.ts ? r : m), list[0]);
      return { list: list.filter((r) => r !== first), cut: 1 };
    };
    const wa = warm(la), wb = warm(lb);
    const A = runStats(wa.list), B = runStats(wb.list);
    box.appendChild(el('div', 'cmp-title', i18n('All {r} in each run', { r: reqLabel(b) })));
    const t = box.appendChild(el('table', 'cmp'));
    const hr = t.appendChild(el('thead')).appendChild(el('tr'));
    ['', 'Before run', 'After run', 'Change'].forEach((c) => hr.appendChild(el('th', null, i18n(c))));
    const tb = t.appendChild(el('tbody'));
    const span = (x) => fmtDateTime(x.from) + (x.n > 1 ? ' – ' + fmtTime(x.to, true) : '');
    const info = tb.appendChild(el('tr'));
    info.appendChild(el('td', null, i18n('Requests')));
    info.appendChild(el('td', 'num', A.n.toLocaleString() + ' · ' + span(A)));
    info.appendChild(el('td', 'num', B.n.toLocaleString() + ' · ' + span(B)));
    info.appendChild(el('td'));
    const row = (label, va, vb, fmt) => {
      const tr = tb.appendChild(el('tr'));
      tr.appendChild(el('td', null, i18n(label)));
      tr.appendChild(el('td', 'num', fmt(va)));
      tr.appendChild(el('td', 'num', fmt(vb)));
      tr.appendChild(changeCell(va, vb, fmt));
    };
    row('Median', A.med, B.med, fmtMs);
    row('Average', A.avg, B.avg, fmtMs);
    row('p95', A.p95, B.p95, fmtMs);
    row('Max', A.max, B.max, fmtMs);
    row('SQL count (avg)', A.sc, B.sc, fmtN);
    row('SQL time (avg)', A.st, B.st, fmtMs);
    row('Errors', A.err, B.err, fmtN);
    if (wa.cut || wb.cut) box.appendChild(el('div', 'hint-line', i18n('The first request of each run is left out: it is slow from class loading and JIT warm-up.')));
    if (A.n < 3 || B.n < 3) box.appendChild(el('div', 'hint-line', i18n('Few requests in a run: the numbers can be noisy.')));
  }

  function midLink(mid, res) {
    const a = el('a', 'mid link', mid);
    a.href = '#';
    a.title = i18n('Open in IntelliJ') + (res ? ' · ' + res : '');
    a.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); openMapper(mid, res); });
    return a;
  }

  function methodLink(c, m) {
    const a = el('a', 'link');
    a.appendChild(el('b', null, (c || '').split('.').pop()));
    a.appendChild(document.createTextNode('.' + m));
    a.href = '#';
    a.title = c + '.' + m + ' · ' + i18n('Open in IntelliJ');
    a.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); openMethod(c, m); });
    return a;
  }

  const SQL_FOLD_LINES = 8;

  // ---------------------------------------------------------------- SQL 색 (예약어, 문자열, 숫자, 주석, ?)
  const SQL_KW = new Set(('select from where and or not in is null like between exists as on join inner left right full outer cross '
    + 'group by order having union all distinct insert into values update set delete merge using when matched then else end case '
    + 'create alter drop table view index sequence asc desc limit offset fetch first next rows only with recursive returning '
    + 'start connect prior nocycle level rownum dual nulls over partition commit rollback begin declare call exec truncate '
    + 'top for of nowait skip locked any some escape intersect minus except true false default primary key foreign references').split(' '));
  const SQL_TOKEN = /(--[^\n]*|\/\*[\s\S]*?(?:\*\/|$))|('(?:[^']|'')*'?)|("(?:[^"]|"")*"?|`[^`]*`?)|(\b\d+(?:\.\d+)?\b)|(\?)|([A-Za-z_][\w$#]*)/g;
  /** SQL 을 색칠한 노드로 만든다. 글자는 모두 textContent 로 넣는다 */
  function sqlNodes(text, into) {
    const out = into || document.createDocumentFragment();
    let last = 0, m;
    SQL_TOKEN.lastIndex = 0;
    while ((m = SQL_TOKEN.exec(text))) {
      let cls = null;
      if (m[1]) cls = 'sq-c';
      else if (m[2]) cls = 'sq-s';
      else if (m[4]) cls = 'sq-n';
      else if (m[5]) cls = 'sq-p';
      else if (m[6] && SQL_KW.has(m[6].toLowerCase())) cls = 'sq-k';
      if (!cls) continue;
      if (m.index > last) out.appendChild(document.createTextNode(text.slice(last, m.index)));
      out.appendChild(el('span', cls, m[0]));
      last = m.index + m[0].length;
    }
    if (last < text.length) out.appendChild(document.createTextNode(text.slice(last)));
    return out;
  }
  /** 색칠한 SQL 요소 */
  const SQL_LINE_MAX = 400; // 한 줄로 잘려 보이는 곳은 앞부분만 칠한다
  // 긴 SQL 이 수백 개면 조각이 수십만 개가 되므로, 글자만 먼저 넣고 화면에 보일 때 칠한다
  function paintSql(target, max = Infinity) {
    const text = target.textContent;
    const out = sqlNodes(text.slice(0, max));
    if (text.length > max) out.appendChild(document.createTextNode(text.slice(max)));
    target.replaceChildren(out);
  }
  const sqlSeen = new IntersectionObserver((entries) => {
    for (const { isIntersecting, target } of entries) {
      if (!isIntersecting) continue;
      sqlSeen.unobserve(target);
      paintSql(target, target.tagName === 'PRE' ? Infinity : SQL_LINE_MAX);
    }
  }, { rootMargin: '200px' });
  const sqlEl = (tag, cls, text) => {
    const e = el(tag, cls, text || '');
    sqlSeen.observe(e);
    return e;
  };

  /** 긴 SQL 은 앞 몇 줄만 보이고 펼치기/접기로 전체를 본다 */
  function sqlText(q) {
    const text = q || '';
    const lines = text.split('\n').length;
    const pre = sqlEl('pre', 'code', text);
    if (lines <= SQL_FOLD_LINES && text.length <= 800) return pre;
    const wrap = el('div', 'sql-fold folded');
    wrap.appendChild(pre);
    const btn = wrap.appendChild(el('button', 'fold-btn'));
    const label = () => {
      btn.textContent = wrap.classList.contains('folded')
        ? i18n('Show all ({n} lines)', { n: lines }) : i18n('Collapse');
    };
    btn.addEventListener('click', (e) => {
      e.stopPropagation();
      wrap.classList.toggle('folded');
      label();
    });
    label();
    return wrap;
  }

  /** 검색창의 SQL 검색어가 들어 있는 SQL 인지 (서버 검색과 같은 비교: 소문자, 공백 하나로) */
  const normQ = (v) => (v || '').toLowerCase().replace(/\s+/g, ' ').trim();
  const sqlHit = (s) => (state.focusSql != null && s.q === state.focusSql)
    || (!!state.sqlQ && (normQ(s.q).includes(normQ(state.sqlQ)) || normQ(s.mid).includes(normQ(state.sqlQ))));

  function renderSql(body, sqls, d, r) {
    if (!sqls.length) { body.appendChild(el('div', 'muted', i18n('No SQL in this request.'))); return; }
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
      b.appendChild(el('div', null, i18n('N+1 suspected: the same SQL ran {n} times.', { n: repeated[0][1].n })));
      for (const [q, g] of repeated.slice(0, 3)) {
        const line = b.appendChild(el('div'));
        line.appendChild(el('b', null, '× ' + g.n + ' · ' + fmtMs(g.ms) + '  '));
        line.appendChild(sqlEl('code', null, q.length > 160 ? q.slice(0, 160) + '…' : q));
      }
    }
    if (d.hv) {
      body.appendChild(el('div', 'hint-line', i18n('Bind values are hidden (IDE settings: hide bind values on screen).')));
    } else if (!sqls.some((s) => s.p) && sqls.some((s) => s.q && s.q.includes('?'))) {
      body.appendChild(el('div', 'hint-line', i18n('Bind values are off for this server.')));
    }
    if (d.sqlDrop) body.appendChild(el('div', 'banner', i18n('{n} more SQL statements were counted but not stored (limit 500).', { n: d.sqlDrop })));
    const total = Math.max(r.ms, 0.01);
    const slowCut = sqls.map((s) => s.ms).sort((a, b) => b - a)[Math.min(2, sqls.length - 1)];
    const res = d.res || {};
    for (const s of sqls) {
      const slow = s.ms >= Math.max(10, slowCut) || s.ms >= total * 0.3;
      const row = body.appendChild(el('div', 'sql-row' + (s.x ? ' err' : slow ? ' slow' : '') + (sqlHit(s) ? ' hit' : '')));
      const meta = row.appendChild(el('div', 'sql-meta'));
      meta.appendChild(el('span', 'dur', fmtMs(s.ms)));
      const bar = meta.appendChild(el('span', 'dbar'));
      bar.appendChild(el('i')).style.width = Math.max(1, Math.min(100, (s.ms / total) * 100)) + '%';
      meta.appendChild(el('span', null, '+' + fmtMs(s.o)));
      if (s.mid) meta.appendChild(midLink(s.mid, res[s.mid]));
      if ((groups.get(s.q) || {}).n >= N_PLUS_ONE) meta.appendChild(el('span', 'badge warn', '× ' + groups.get(s.q).n));
      if (s.p && s.p.length) {
        const copy = meta.appendChild(el('button', 'copy', i18n('Copy SQL with values')));
        copy.title = i18n('Replace each ? with its bound value and copy');
        copy.addEventListener('click', (e) => {
          e.stopPropagation();
          copyText(fillSql(s.q, s.p)).then((ok) => {
            copy.textContent = i18n(ok ? 'Copied' : 'Copy failed');
            setTimeout(() => { copy.textContent = i18n('Copy SQL with values'); }, 1500);
          });
        });
      }
      row.appendChild(sqlText(s.q));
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

  // ---------------------------------------------------------------- 외부 HTTP 호출
  const httpBad = (h) => !!h.x || h.s >= 400;

  function renderHttp(body, https, d, r) {
    if (!https.length) { body.appendChild(el('div', 'muted', i18n('No outgoing HTTP calls in this request.'))); return; }
    if (d.httpDrop) body.appendChild(el('div', 'banner', i18n('{n} more HTTP calls were counted but not stored (limit 500).', { n: d.httpDrop })));
    const total = Math.max(r.ms, 0.01);
    const flow = d.flow || [];
    for (const h of https) {
      const slow = h.ms >= total * 0.3 && h.ms >= 10;
      const row = body.appendChild(el('div', 'sql-row' + (httpBad(h) ? ' err' : slow ? ' slow' : '')));
      const meta = row.appendChild(el('div', 'sql-meta'));
      meta.appendChild(el('span', 'dur', fmtMs(h.ms)));
      const bar = meta.appendChild(el('span', 'dbar'));
      bar.appendChild(el('i')).style.width = Math.max(1, Math.min(100, (h.ms / total) * 100)) + '%';
      meta.appendChild(el('span', null, '+' + fmtMs(h.o)));
      if (h.s) meta.appendChild(el('span', 'badge' + (h.s >= 400 ? ' err' : ''), String(h.s)));
      const n = h.f != null ? flow[h.f] : null;
      if (n) {
        const go = meta.appendChild(el('a', 'link', n.c.split('.').pop() + '.' + n.m + ' ↗'));
        go.href = '#';
        go.title = i18n('Open in IntelliJ');
        go.addEventListener('click', (e) => { e.preventDefault(); openMethod(n.c, n.m); });
      }
      const line = row.appendChild(el('div', 'http-line'));
      line.appendChild(el('b', null, h.m + ' '));
      line.appendChild(document.createTextNode(h.u));
      if (h.x) row.appendChild(el('div', 'x', h.x));
    }
  }

  // ---------------------------------------------------------------- 흐름 (메서드 트리)
  const FLOW_GROUP_MIN = 3;

  /** 전위 순서 노드(dp=깊이)와 SQL·경고 로그를 시간순 트리로 만든다. */
  function buildFlowTree(flow, sqls, logs, https) {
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
    (https || []).forEach((h) => leafTo(h.f).kids.push({ type: 'http', h, o: h.o }));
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
      body.appendChild(el('div', 'muted', i18n('No application methods were traced in this request. Classes with @Controller, @Service, @Repository or @Component, and classes in your project packages, are traced.')));
      return;
    }
    if (d.flowDrop) body.appendChild(el('div', 'banner', i18n('{n} more method calls were counted but not stored (limit {max}).', { n: d.flowDrop, max: isStartup(r) ? 5000 : 1000 })));
    const { root } = buildFlowTree(flow, sqls, logs, d.http);
    const total = Math.max(r.ms, 0.01);
    // 자기 시간(자식 메서드 제외)이 가장 큰 곳과, 전체의 20% 이상인 곳을 느린 곳으로 강조
    const selfs = [];
    (function walk(p) { p.kids.forEach((k) => { if (k.type === 'node') { selfs.push(k); walk(k); } }); })(root);
    const hottest = selfs.reduce((a, b) => (b.self > (a ? a.self : -1) ? b : a), null);
    const hotCut = Math.max(5, total * 0.2);

    const legend = body.appendChild(el('div', 'flow-legend'));
    legend.appendChild(el('span', null, i18n('Total / self time per method') + ' · '));
    legend.appendChild(el('span', 'hot-key', i18n('slow')));
    legend.appendChild(el('span', null, ' · '));
    legend.appendChild(el('span', 'err-key', i18n('threw')));
    const list = body.appendChild(el('div', 'flow'));

    const bar = (o, ms, cls) => {
      const b = el('span', 'fbar' + (cls ? ' ' + cls : ''));
      const i = b.appendChild(el('i'));
      i.style.left = Math.min(100, (o / total) * 100) + '%';
      i.style.width = Math.max(0.5, Math.min(100, (ms / total) * 100)) + '%';
      return b;
    };
    const shortType = (c) => (c || '').split('.').pop();

    function addRow(container, depth, cls) {
      const row = container.appendChild(el('div', 'frow ' + (cls || '')));
      row.style.setProperty('--indent', depth * 16 + 'px'); // 줄이 아니라 첫 칸만 민다. 막대가 시간축과 어긋나지 않는다
      return row;
    }

    function renderKids(container, kids, depth) {
      for (const k of groupKids(kids)) {
        if (k.type === 'node') renderNode(container, k, depth);
        else if (k.type === 'group') renderGroup(container, k, depth);
        else if (k.type === 'sql') renderSqlLeaf(container, k, depth);
        else if (k.type === 'http') renderHttpLeaf(container, k, depth);
        else renderLogLeaf(container, k, depth);
      }
    }

    function renderNode(container, k, depth) {
      const n = k.n;
      const hot = k === hottest || k.self >= hotCut;
      const row = addRow(container, depth, (n.x ? 'threw' : n.xp ? 'passed' : '') + (hot ? ' hot' : ''));
      const tog = row.appendChild(el('span', 'tog', k.kids.length ? '▾' : ''));
      const name = row.appendChild(el('span', 'fname'));
      if (n.k) stepName(name, n);
      else {
        name.appendChild(el('b', null, shortType(n.c)));
        name.appendChild(document.createTextNode('.' + n.m));
        name.title = n.c + '.' + n.m;
      }
      const go = n.k && !stepOpens(n) ? el('a') : row.appendChild(el('a', 'go', '↗'));
      go.href = '#';
      go.title = i18n('Open in IntelliJ');
      go.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); if (n.k) openStep(n); else openMethod(n.c, n.m); });
      if (k === hottest && k.self > 0) row.appendChild(el('span', 'badge warn', i18n('slowest')));
      if (n.xp) row.appendChild(el('span', 'xp', '↑ ' + i18n('exception passed through')));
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
      if (g.n.k) stepName(name, g.n);
      else {
        name.appendChild(el('b', null, shortType(g.n.c)));
        name.appendChild(document.createTextNode('.' + g.n.m));
        name.title = g.n.c + '.' + g.n.m;
      }
      row.appendChild(el('span', 'badge warn', '× ' + g.items.length));
      if (g.items.some((x) => x.n.x)) row.appendChild(el('span', 'badge err', i18n('Error')));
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
      const q = row.appendChild(sqlEl('span', 'fq', s.q));
      q.title = s.q;
      row.appendChild(el('span', 'fms', fmtMs(s.ms)));
      row.appendChild(el('span', 'fself', ''));
      row.appendChild(bar(s.o, s.ms, 'c-sql'));
      row.addEventListener('click', (e) => {
        e.stopPropagation();
        row.classList.toggle('open');
        paintSql(q);
      });
    }

    function renderHttpLeaf(container, k, depth) {
      const h = k.h;
      const row = addRow(container, depth, 'leaf httpleaf' + (httpBad(h) ? ' threw' : ''));
      row.appendChild(el('span', 'tog', ''));
      row.appendChild(el('span', 'kind', 'HTTP'));
      const q = row.appendChild(el('span', 'fq', h.m + ' ' + h.u + (h.s ? '  ' + h.s : '') + (h.x ? '  ' + h.x : '')));
      q.title = q.textContent;
      row.appendChild(el('span', 'fms', fmtMs(h.ms)));
      row.appendChild(el('span', 'fself', ''));
      row.appendChild(bar(h.o, h.ms, 'c-http'));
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

    // 시간 눈금: 막대와 같은 자리에 맞춘다
    const axis = addRow(list, 0, 'faxis');
    axis.appendChild(el('span', 'fname'));
    const scale = axis.appendChild(el('span', 'fscale'));
    [0, 0.25, 0.5, 0.75].forEach((p) => { scale.appendChild(el('span', null, p ? fmtMs(total * p) : '0')).style.left = p * 100 + '%'; });
    const head = addRow(list, 0, 'froot');
    head.appendChild(el('span', 'tog', ''));
    head.appendChild(el('span', 'fname', (isBatch(r) ? '' : r.m + ' ') + r.u));
    head.appendChild(el('span', 'fms', fmtMs(r.ms)));
    head.appendChild(el('span', 'fself', i18n('self')));
    head.appendChild(bar(0, r.ms));
    renderKids(list, root.kids, 1);
  }

  // ---------------------------------------------------------------- 앱 기동
  /** JVM 시작부터 기동이 끝날 때까지 */
  const startupMs = (r) => (r.pre || 0) + r.ms;
  const STEP_KINDS = {
    pre: 'JVM start', bean: 'Bean', mapper: 'MyBatis XML', jar: 'JAR scan', web: 'web.xml, annotations', scan: 'Component scan',
    connect: 'DB connection', tomcat: 'Tomcat', context: 'Spring context', lifecycle: 'Lifecycle', runner: 'Runner',
    app: 'App method', sql: 'SQL', http: 'HTTP', other: 'Other',
  };
  const STEP_HINTS = {
    jar: 'Tomcat opens every JAR to look for TLDs and web fragments. JARs that have none can be skipped with a JarScanFilter in context.xml.',
    web: 'Tomcat reads web.xml and scans classes for servlet annotations. metadata-complete="true" in web.xml turns the annotation scan off if you do not use them.',
    scan: 'Spring reads every class under the scanned packages. Narrow the base packages if they are wider than needed.',
    connect: 'Opening the first DB connections. Check the network, VPN and DNS if this is slow.',
    sql: 'SQL that ran while the application was starting. Look for data loaded row by row or tables larger than you expect.',
    http: 'Calls to other servers while the application was starting. A server that does not answer can hold the startup until the timeout.',
    mapper: 'MyBatis parses the mapper XML files.',
  };
  const stepOpens = (n) => !!n.c && /^(bean|runner)$/.test(n.k);
  // @Bean 메서드면 그 메서드, 아니면(이름이 같은 메서드가 없으면) 클래스가 열린다
  const openStep = (n) => openMethod(n.c.split('$$')[0], /^[\w$]+$/.test(n.m) ? n.m : 'init');
  const stepLabel = (n) => (n.k === 'mapper' ? n.m.replace(/\]$/, '').split(/[\\/]/).pop() : { webConfig: 'web.xml', listenerStart: 'listeners', filterStart: 'filters', loadOnStartup: 'load-on-startup servlets',
    invokeBeanFactoryPostProcessors: 'classes and @Configuration', refresh: (n.c || '').split('.').pop(), run: (n.c || '').split('.').pop() }[n.k === 'bean' ? '' : n.m] || n.m);
  /** 단계 이름: 종류 배지 + 이름 + (Bean 이면) 클래스 */
  function stepName(box, n) {
    box.appendChild(el('span', 'kind k-' + n.k, i18n(STEP_KINDS[n.k] || n.k)));
    const cls = (n.c || '').split('.').pop();
    // 패키지까지 붙은 Bean 이름(자동 설정 클래스 등)은 뒷부분만. 전체 이름은 마우스를 올리면 보인다
    const label = n.k === 'bean' ? n.m.split('.').pop() : stepLabel(n);
    box.appendChild(el('b', null, ' ' + label));
    if (n.k === 'bean' && cls && cls !== label) box.appendChild(el('span', 'muted', ' ' + cls));
    box.title = n.c + ' · ' + n.m;
  }

  /** 어디서 시간이 갔는지: 종류별 합과 느린 단계. 시간은 모두 안쪽 단계를 뺀 값이라 더하면 전체가 된다 */
  function renderStartup(body, flow, sqls, logs, d, r) {
    const { root, nodes } = buildFlowTree(flow, sqls, logs, d.http);
    const total = Math.max(startupMs(r), 0.01);
    const sum = { pre: r.pre || 0 }, count = {};
    const add = (k, ms, n = 1) => { sum[k] = (sum[k] || 0) + ms; count[k] = (count[k] || 0) + n; };
    let used = 0;
    const leaves = (p) => {
      const s = { sql: 0, sqlN: 0, http: 0, httpN: 0 };
      for (const k of p.kids) {
        if (k.type === 'sql') { s.sql += k.s.ms; s.sqlN++; }
        if (k.type === 'http') { s.http += k.h.ms; s.httpN++; }
      }
      return s;
    };
    const rows = [];
    const ownerOf = (k) => {
      for (let i = k.i - 1, dp = k.n.dp; i >= 0; i--) {
        if (nodes[i].n.dp >= dp) continue;
        dp = nodes[i].n.dp;
        if (/^(bean|runner)$/.test(nodes[i].n.k)) return nodes[i];
      }
      return null;
    };
    for (const k of nodes) {
      const l = leaves(k);
      const self = Math.max(0, k.self);
      add(k.n.k || 'app', Math.max(0, self - l.sql - l.http));
      used += self;
      rows.push(Object.assign({ k, self }, l));
    }
    sqls.forEach((s) => add('sql', s.ms));
    (d.http || []).forEach((h) => add('http', h.ms));
    const rl = leaves(root);
    add('other', Math.max(0, r.ms - used - rl.sql - rl.http), 0);

    const pct = (ms) => Math.round((ms / total) * 100) + '%';
    const bar = (ms) => {
      const b = el('span', 'dbar');
      b.appendChild(el('i')).style.width = Math.max(0.5, Math.min(100, (ms / total) * 100)) + '%';
      return b;
    };
    body.appendChild(el('div', 'cmp-title', i18n('Where the time went')));
    const kinds = body.appendChild(el('table', 'cmp su-kinds'));
    const kb = kinds.appendChild(el('tbody'));
    const sorted = Object.keys(sum).filter((k) => sum[k] >= 0.5).sort((x, y) => sum[y] - sum[x]);
    for (const k of sorted) {
      const tr = kb.appendChild(el('tr'));
      const td = tr.appendChild(el('td'));
      td.appendChild(el('b', null, i18n(STEP_KINDS[k])));
      if (count[k]) td.appendChild(el('span', 'muted', ' × ' + count[k].toLocaleString()));
      if (STEP_HINTS[k] && sum[k] >= total * 0.1) td.appendChild(el('div', 'hint-line', i18n(STEP_HINTS[k])));
      tr.appendChild(el('td', 'num', fmtMs(sum[k])));
      tr.appendChild(el('td', 'num', pct(sum[k])));
      tr.appendChild(el('td', 'su-bar')).appendChild(bar(sum[k]));
    }

    body.appendChild(el('div', 'cmp-title', i18n('Slowest steps, time without inner steps')));
    const t = body.appendChild(el('table', 'cmp su-steps'));
    const hr = t.appendChild(el('thead')).appendChild(el('tr'));
    ['Step', 'Self', 'Total', 'SQL', ''].forEach((c) => hr.appendChild(el('th', null, c && i18n(c))));
    const tb = t.appendChild(el('tbody'));
    for (const x of rows.sort((p, q) => q.self - p.self).slice(0, 30)) {
      if (x.self < 1) break;
      const n = x.k.n;
      const tr = tb.appendChild(el('tr'));
      const td = tr.appendChild(el('td', 'mname'));
      if (n.k) stepName(td, n);
      else { td.appendChild(el('span', 'kind k-app', i18n(STEP_KINDS.app))); td.appendChild(document.createTextNode(' ')); td.appendChild(methodLink(n.c, n.m)); }
      if (!n.k || n.k === 'connect' || n.k === 'mapper') {
        // 어느 Bean 을 만들다가 실행됐는지
        const owner = ownerOf(x.k);
        if (owner) td.appendChild(el('span', 'muted', ' ← ' + owner.n.m.split('.').pop())).title = owner.n.m;
      }
      if (stepOpens(n)) {
        const go = td.appendChild(el('a', 'go', ' ↗'));
        go.href = '#';
        go.title = i18n('Open in IntelliJ');
        go.addEventListener('click', (e) => { e.preventDefault(); openStep(n); });
      }
      if (n.x) td.appendChild(el('span', 'badge err', i18n('threw')));
      tr.appendChild(el('td', 'num', fmtMs(x.self)));
      tr.appendChild(el('td', 'num', fmtMs(n.ms)));
      tr.appendChild(el('td', 'num', x.sqlN ? '× ' + x.sqlN + ' · ' + fmtMs(x.sql) : ''));
      tr.appendChild(el('td', 'su-bar')).appendChild(bar(x.self));
    }
    if (r.small) body.appendChild(el('div', 'hint-line', i18n('{n} steps shorter than 1 ms are not listed ({t} in total).', { n: r.small.toLocaleString(), t: fmtMs(r.smallMs || 0) })));
    if (d.flowDrop) body.appendChild(el('div', 'hint-line', i18n('{n} more steps were counted but not stored.', { n: d.flowDrop.toLocaleString() })));
  }

  function renderStartupActions(bar, r) {
    const list = state.startups.filter((x) => x.w === r.w && x.u === r.u).sort((a, b) => b.ts - a.ts);
    const prev = bar.appendChild(el('button', 'btn', i18n('Compare with previous startup')));
    prev.disabled = !list.some((x) => x.ts < r.ts);
    prev.addEventListener('click', () => comparePrevious(r, false));
    const all = [...state.startups].sort((a, b) => b.ts - a.ts);
    if (all.length < 2) return;
    const sel = bar.appendChild(el('select', 'su-list'));
    sel.title = i18n('Recent startups');
    for (const x of all) {
      const o = sel.appendChild(el('option', null, wasName(x.w) + ' · ' + fmtDateTime(x.ts) + ' · ' + fmtMs(startupMs(x)) + ' · ' + appName(x) + (x.e ? ' · ' + i18n('Failed') : '')));
      o.value = keyOf(x);
      o.selected = keyOf(x) === keyOf(r);
    }
    sel.addEventListener('change', () => openDetail(all.find((x) => keyOf(x) === sel.value)));
  }

  const appName = (r) => r.u.split('.').pop();
  let startingIds = '';
  async function loadStartups() {
    const was = state.was;
    if (!was) return;
    let list;
    try { list = await (await fetch('/api/startups?was=' + encodeURIComponent(was), { cache: 'no-store' })).json(); } catch (e) { return; }
    if (was !== state.was || !Array.isArray(list)) return;
    const changed = list.length !== state.startups.length;
    state.startups = list;
    state.startupsOf = was;
    const starting = startingList(), n = starting.length, ids = starting.map((w) => w.id + w.pid).join();
    $('navStartup').hidden = !n;
    $('navStartup').textContent = i18n('starting');
    if (state.view === 'startup' && (changed || ids !== startingIds)) refreshView();
    startingIds = ids;
  }

  /**
   * 아직 뜨는 중인 WAS. 기동 기록은 다 뜬 뒤에 남으므로 "실행 중인데 이번 실행의 기동 기록도 요청도 없음"으로 본다.
   * 기동을 기록하지 않는 예전 에이전트로 띄운 WAS 가 계속 남지 않게 30분까지만
   */
  const STARTING_MAX = 30 * 60000;
  function startingList() {
    if (state.startupsOf !== state.was) return [];
    const mine = (r, w) => r.w === w.id && r.id.startsWith(w.pid + '-') && r.ts >= w.startedAt - 60000;
    return state.wasList.filter((w) => w.running && w.startedAt && (state.was === ALL || w.id === state.was)
      && Date.now() - w.startedAt < STARTING_MAX
      && !state.startups.some((r) => mine(r, w)) && !state.points.some((r) => mine(r, w)));
  }

  /** 기동 탭: 위에 WAS 마다 마지막 기동, 아래에 지난 기동 전부 */
  function renderStartupView() {
    const all = [...state.startups].sort((a, b) => b.ts - a.ts);
    const box = $('startups'), table = $('list');
    box.textContent = '';
    table.textContent = '';
    state.listRows = null;
    const starting = startingList();
    $('listTitle').textContent = i18n('{n} startups', { n: all.length.toLocaleString() });
    const dot = (parent, w) => { parent.appendChild(el('span', 'wdot')).style.background = state.colors[w] || OK; };
    for (const w of starting) {
      const c = box.appendChild(el('div', 'su-card starting'));
      const h = c.appendChild(el('div', 'su-was'));
      dot(h, w.id);
      h.appendChild(el('span', null, w.name));
      const t = c.appendChild(el('b', 'su-elapsed', fmtMs(Date.now() - w.startedAt)));
      t.dataset.since = w.startedAt;
      c.appendChild(el('span', 'muted', i18n('Starting… The details appear when it has started.')));
    }
    const seen = new Set(starting.map((w) => w.id));
    for (const r of all) {
      if (seen.has(r.w)) continue;
      seen.add(r.w);
      // 앱을 여러 개 띄우는 WAS 는 그 실행에서 제일 오래 걸린 앱
      const run = all.filter((x) => x.w === r.w && x.id.split('-')[0] === r.id.split('-')[0]);
      const top = run.reduce((a, b) => (b.ms > a.ms ? b : a));
      const prev = all.find((x) => x.w === top.w && x.u === top.u && x.ts < top.ts && !x.e);
      const c = box.appendChild(el('button', 'su-card' + (top.e ? ' err' : '')));
      const h = c.appendChild(el('div', 'su-was'));
      dot(h, r.w);
      h.appendChild(el('span', null, wasName(r.w)));
      if (top.e) h.appendChild(el('span', 'badge err', i18n('Failed')));
      c.appendChild(el('b', null, fmtMs(startupMs(top))));
      const diff = prev && !top.e ? startupMs(top) - startupMs(prev) : 0;
      const big = prev && Math.abs(diff) >= Math.max(500, startupMs(prev) * 0.05);
      const sub = c.appendChild(el('span', 'muted', fmtDateTime(top.ts)));
      if (big) sub.appendChild(el('span', diff > 0 ? 'chg worse' : 'chg better', ' ' + i18n(diff > 0 ? '{t} slower than before' : '{t} faster than before', { t: fmtMs(Math.abs(diff)) })));
      c.title = i18n('See what took time while the application started');
      c.addEventListener('click', () => openDetail(top));
    }
    box.hidden = !box.children.length;
    if (!all.length) {
      if (starting.length) return;
      table.appendChild(el('tbody')).appendChild(el('tr', 'none')).appendChild(el('td', 'muted pad',
        i18n('No startup recorded yet. Start Tomcat or Spring Boot from IntelliJ (Run or Debug) and it appears here when it has started.')));
      return;
    }
    const cols = ['Time', 'WAS', 'Application', 'Duration', 'Beans', 'SQL', 'Result'];
    const head = table.appendChild(el('thead')).appendChild(el('tr'));
    cols.forEach((c) => head.appendChild(el('th', null, i18n(c))));
    const body = table.appendChild(el('tbody'));
    for (const r of all.slice(0, MAX_LIST)) {
      const tr = body.appendChild(el('tr', r.e ? 'err' : ''));
      tr.appendChild(el('td', null, fmtDateTime(r.ts)));
      const td = tr.appendChild(el('td'));
      dot(td, r.w);
      td.appendChild(document.createTextNode(wasName(r.w)));
      const u = tr.appendChild(el('td', 'url', r.u));
      u.title = r.u;
      tr.appendChild(el('td', 'num', fmtMs(startupMs(r))));
      tr.appendChild(el('td', 'num', (r.beans || 0).toLocaleString()));
      tr.appendChild(el('td', 'num', r.sc ? r.sc + ' · ' + fmtMs(r.st) : ''));
      tr.appendChild(el('td', r.e ? 'st' : '', i18n(r.e ? 'Failed' : 'Started')));
      tr.addEventListener('click', () => openDetail(r));
    }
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
    if (!logs.length) { body.appendChild(el('div', 'muted', i18n('No logs from this request thread.'))); return; }
    if (d.logDrop) body.appendChild(el('div', 'banner', i18n('{n} more log lines were counted but not stored (limit 1000).', { n: d.logDrop })));
    const t = body.appendChild(el('table', 'logs'));
    const marks = state.focusLog == null ? [] : logTerms();
    for (const [i, l] of logs.entries()) {
      const tr = t.appendChild(el('tr', i === state.focusLog ? 'focus' : ''));
      tr.appendChild(el('td', 'off', '+' + fmtMs(l.o)));
      tr.appendChild(el('td')).appendChild(el('span', 'lv ' + (l.lv || ''), l.lv || ''));
      const lg = tr.appendChild(el('td', 'lg', shortLogger(l.lg)));
      lg.title = l.lg || '';
      const msg = markText(tr.appendChild(el('td', 'msg')), l.msg || '', marks);
      if (l.x) markText(msg.appendChild(el('div', 'x')), l.x, marks);
    }
  }

  function renderError(body, err) {
    if (!err) { body.appendChild(el('div', 'muted', i18n('No error.'))); return; }
    if (err.handled) body.appendChild(el('div', 'banner err', i18n('Handled by the application (the response status may still be 200).')));
    body.appendChild(el('div', 'err-type', err.type + (err.msg ? ': ' + err.msg : '')));
    body.appendChild(stackPre(err.stack || ''));
  }

  // "at pkg.Cls.method(Cls.java:12)" 줄은 눌러서 IntelliJ 에서 그 줄을 연다. 라이브러리 줄은 흐리게.
  const FRAME = /^(\s*at\s+(?:[\w.$@-]+\/)*)([\p{L}\p{N}_$.]+)\.([\p{L}\p{N}_$<>]+)\(([^():]+\.java):(\d{1,7})\)(.*)$/u;
  const LIB_FRAME = /^(java|javax|jakarta|jdk|sun|com\.sun|org\.springframework|org\.apache|org\.hibernate|org\.mybatis|org\.eclipse|com\.zaxxer|io\.netty|reactor|kotlin|net\.bytebuddy|com\.fasterxml|ch\.qos|org\.slf4j|com\.backendlab\.apm)\./;
  function stackPre(text) {
    const pre = el('pre', 'stack');
    text.split('\n').forEach((ln, i) => {
      if (i) pre.appendChild(document.createTextNode('\n'));
      const m = FRAME.exec(ln);
      if (!m) { pre.appendChild(document.createTextNode(ln)); return; }
      const [, pre1, c, meth, file, line, rest] = m;
      const lib = LIB_FRAME.test(c);
      pre.appendChild(document.createTextNode(pre1 + c + '.' + meth + '('));
      const a = el('a', 'link frame' + (lib ? ' lib' : ''), file + ':' + line);
      a.href = '#';
      a.title = i18n('Open in IntelliJ');
      a.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); openLine(c, meth, line); });
      pre.appendChild(a);
      pre.appendChild(document.createTextNode(')' + rest));
    });
    return pre;
  }

  const shortLogger = (n) => {
    if (!n) return '';
    const p = n.split('.');
    return p.length > 2 ? p.slice(0, -1).map((s) => s[0]).join('.') + '.' + p[p.length - 1] : n;
  };

  // ---------------------------------------------------------------- 형식
  function fmtMs(v) {
    if (v == null) return '-';
    if (v >= 60000) {
      const sec = Math.round(v / 1000), m = Math.floor(sec / 60), rest = sec % 60;
      return i18n(rest ? '{m}m {s}s' : '{m}m', { m, s: rest });
    }
    if (v >= 1000) return (v / 1000).toFixed(v >= 10000 ? 0 : 1) + ' s';
    return (v >= 10 ? Math.round(v) : v.toFixed(1)) + ' ms';
  }
  function fmtDateTime(t) {
    const d = new Date(t);
    const today = new Date();
    const same = d.toDateString() === today.toDateString();
    return (same ? '' : (d.getMonth() + 1) + '/' + d.getDate() + ' ') + fmtTime(t, true);
  }
  function fmtTime(t, sec) {
    const d = new Date(t), p = (n) => String(n).padStart(2, '0');
    return p(d.getHours()) + ':' + p(d.getMinutes()) + (sec ? ':' + p(d.getSeconds()) : '');
  }

  // ---------------------------------------------------------------- 영역 크기, 최소화, 최대화
  // 상태는 localStorage 에 남긴다. 최대화는 한 영역만, 최소화는 영역마다 따로
  const layout = {
    max: localStorage.getItem('apm.max') || '',
    min: new Set((localStorage.getItem('apm.min') || '').split(',').filter(Boolean)),
  };
  const PANES = { chart: 'Chart', list: 'Request list' };
  if (!PANES[layout.max]) layout.max = '';
  layout.min.delete('detail'); // 예전 버전은 상세도 아래 영역이었다

  function applyLayout() {
    const b = document.body;
    ['chart', 'list'].forEach((p) => {
      b.classList.toggle('max-' + p, layout.max === p);
      b.classList.toggle('min-' + p, layout.min.has(p) && layout.max !== p);
    });
    document.querySelectorAll('.win-btns').forEach((box) => {
      const p = box.dataset.pane;
      const isMax = layout.max === p, isMin = layout.min.has(p) && !isMax;
      box.querySelector('.wmin').textContent = isMin ? '▾' : '–';
      box.querySelector('.wmin').title = i18n(isMin ? 'Restore' : 'Minimize') + ' · ' + i18n(PANES[p]);
      box.querySelector('.wmax').textContent = isMax ? '❐' : '□';
      box.querySelector('.wmax').title = i18n(isMax ? 'Restore' : 'Maximize') + ' · ' + i18n(PANES[p]);
    });
    localStorage.setItem('apm.max', layout.max);
    localStorage.setItem('apm.min', [...layout.min].join(','));
    state.drawSig = '';
  }

  document.querySelectorAll('.win-btns').forEach((box) => {
    const p = box.dataset.pane;
    const mk = (cls, fn) => {
      const btn = box.appendChild(el('button', 'wbtn ' + cls));
      btn.addEventListener('click', (e) => { e.stopPropagation(); fn(); applyLayout(); });
    };
    mk('wmin', () => {
      if (layout.max === p) layout.max = '';
      if (layout.min.has(p)) layout.min.delete(p); else layout.min.add(p);
    });
    mk('wmax', () => {
      layout.max = layout.max === p ? '' : p;
      layout.min.delete(p);
    });
  });
  /** 경계선 끌기. onMove(마우스 이벤트) 로 크기를 정하고, 더블클릭이면 reset. */
  function splitter(bar, onMove, reset) {
    bar.addEventListener('mousedown', (e) => {
      if (e.button !== 0) return;
      e.preventDefault();
      document.body.classList.add('resizing');
      const move = (ev) => onMove(ev);
      const up = () => {
        document.body.classList.remove('resizing');
        window.removeEventListener('mousemove', move);
        window.removeEventListener('mouseup', up);
      };
      window.addEventListener('mousemove', move);
      window.addEventListener('mouseup', up);
    });
    bar.addEventListener('dblclick', reset);
  }

  const setPanelH = (h) => {
    $('panel').style.height = h ? h + 'px' : '';
    if (h) localStorage.setItem('apm.panelH', h); else localStorage.removeItem('apm.panelH');
  };
  splitter($('splitMain'), (ev) => {
    const main = document.querySelector('main').getBoundingClientRect();
    const h = Math.round(main.bottom - 16 - ev.clientY);
    setPanelH(Math.max(140, Math.min(h, main.height - 330)));
  }, () => setPanelH(0));
  if (localStorage.getItem('apm.panelH')) setPanelH(Number(localStorage.getItem('apm.panelH')));
  applyLayout();

  // ---------------------------------------------------------------- 이벤트
  const remember = (id, key) => {
    const v = localStorage.getItem(key);
    if (v != null) $(id).checked = v === '1';
    $(id).addEventListener('change', (e) => { localStorage.setItem(key, e.target.checked ? '1' : '0'); refilter(); });
  };
  function refilter() {
    updateStats();
    if (state.sel || state.view !== 'live') refreshView();
  }
  $('was').addEventListener('change', (e) => connect(e.target.value));
  const savedY = localStorage.getItem('apm.yMax');
  if (savedY && [...$('yMax').options].some((o) => o.value === savedY)) $('yMax').value = savedY;
  $('yMax').addEventListener('change', (e) => localStorage.setItem('apm.yMax', e.target.value));
  $('errorsOnly').addEventListener('change', refilter);
  remember('showStatic', 'apm.showStatic');
  remember('showBatch', 'apm.showBatch');
  $('search').addEventListener('input', () => { refilter(); findSql(300); });
  $('sort').addEventListener('change', renderList);
  $('urlBtn').addEventListener('click', (e) => {
    e.stopPropagation();
    const p = $('urlPanel');
    p.hidden = !p.hidden;
    $('viewPanel').hidden = true;
    if (!p.hidden) {
      // 화면 오른쪽 끝을 넘지 않게 버튼 오른쪽에 맞춘다
      const r = $('urlBtn').getBoundingClientRect();
      p.style.left = Math.max(8 - r.left, Math.min(0, window.innerWidth - 8 - r.left - p.offsetWidth)) + 'px';
      renderUrlPanel();
      $('urlFind').focus({ preventScroll: true });
    }
  });
  $('urlPanel').addEventListener('click', (e) => e.stopPropagation());
  document.addEventListener('click', () => { $('urlPanel').hidden = true; $('viewPanel').hidden = true; });
  $('urlFind').addEventListener('input', renderUrlPanel);
  $('urlHideText').addEventListener('click', () => {
    const f = $('urlFind').value.trim();
    if (!f) return;
    toggleExclude(f.includes('*') ? f : '*' + f + '*', true);
    $('urlFind').value = '';
    renderUrlPanel();
  });
  $('urlShowAll').addEventListener('click', () => setExcludes([], true));
  loadExcludes();
  // OS 다크 모드가 바뀌면 캔버스도 다시 그린다 (CSS 는 알아서 바뀐다)
  if (window.matchMedia) {
    const mq = window.matchMedia('(prefers-color-scheme: dark)');
    const redraw = () => { state.drawSig = ''; draw(); };
    if (mq.addEventListener) mq.addEventListener('change', redraw); else if (mq.addListener) mq.addListener(redraw);
  }
  document.querySelectorAll('#nav button').forEach((b) => b.addEventListener('click', () => setView(b.dataset.view)));
  $('selChip').addEventListener('click', () => (isLive() ? resume() : closePanel()));
  $('logQ').addEventListener('input', () => { clearTimeout(logTimer); logTimer = setTimeout(loadLogs, 250); });
  $('liveBtn').addEventListener('click', backToLive);
  $('fitBtn').addEventListener('click', () => {
    state.fit = !state.fit;
    state.sel = null; // 축이 바뀌면 이전 선택 네모가 어긋난다
    $('fitBtn').classList.toggle('on', state.fit);
    draw();
  });
  $('closePanel').addEventListener('click', () => (isLive() ? resume() : closePanel()));
  const setPopMax = (on) => {
    $('pop').classList.toggle('full', on);
    $('popMax').textContent = on ? '❐' : '□';
    $('popMax').title = i18n(on ? 'Restore' : 'Maximize');
    localStorage.setItem('apm.popMax', on ? '1' : '0');
  };
  $('popMax').addEventListener('click', () => setPopMax(!$('pop').classList.contains('full')));
  $('closeDetail').addEventListener('click', closeDetail);
  $('popPrev').addEventListener('click', () => moveDetail(-1));
  $('popNext').addEventListener('click', () => moveDetail(1));
  // 바깥을 누르면 닫는다. 안에서 글자를 끌어 고르다 밖에서 놓은 것은 누른 곳이 안쪽이라 닫지 않는다
  $('pop').addEventListener('mousedown', (e) => { if (e.target === $('pop')) closeDetail(); });
  window.addEventListener('keydown', (e) => {
    const open = !$('pop').hidden;
    if (e.key === 'Escape') {
      if (open) closeDetail(); else if (state.sel || state.view === 'live') { if (isLive()) resume(); else closePanel(); }
    } else if (open && (e.key === 'ArrowLeft' || e.key === 'ArrowRight') && !e.altKey && !e.ctrlKey && !e.metaKey
        && !/^(INPUT|SELECT|TEXTAREA)$/.test(e.target.tagName)) {
      moveDetail(e.key === 'ArrowLeft' ? -1 : 1);
    }
  });
  const savedPeriod = localStorage.getItem('apm.period');
  if (savedPeriod && [...$('period').options].some((o) => o.value === savedPeriod)) $('period').value = savedPeriod;
  $('date').hidden = $('period').value !== 'date';
  $('reload').hidden = $('period').value === 'live';
  $('period').addEventListener('change', periodChanged);
  $('date').addEventListener('change', () => { if (state.was) connect(state.was); });
  $('reload').addEventListener('click', () => { if (state.was) connect(state.was); });
  setInterval(draw, 200);
  setInterval(updateStats, 1000);
  setInterval(loadWas, 5000);
  setInterval(loadStartups, 3000);
  setInterval(tickView, 1000);
  $('theme').value = isTheme(localStorage.getItem('apm.theme')) ? localStorage.getItem('apm.theme') : 'auto';
  $('theme').addEventListener('change', (e) => { localStorage.setItem('apm.theme', e.target.value); redrawTheme(); });
  // 보기 설정. 점이 가려지거나 잘리는 설정이 켜져 있으면 버튼에 표시한다
  const markView = () => $('viewBtn').classList.toggle('on', $('yMax').value !== 'auto' || !$('showBatch').checked);
  ['yMax', 'showBatch'].forEach((id) => $(id).addEventListener('change', markView));
  markView();
  $('viewBtn').addEventListener('click', (e) => {
    e.stopPropagation();
    const p = $('viewPanel');
    p.hidden = !p.hidden;
    $('urlPanel').hidden = true;
  });
  $('viewPanel').addEventListener('click', (e) => e.stopPropagation());
  $('lang').addEventListener('change', (e) => {
    localStorage.setItem('apm.lang', e.target.value);
    location.reload();
  });

  (async function start() {
    if (!localStorage.getItem('apm.lang')) {
      try {
        const cfg = await (await fetch('/api/config', { cache: 'no-store' })).json();
        if (cfg.lang === 'ko') lang = 'ko';
      } catch (e) { /* 영어 */ }
    }
    $('lang').value = lang;
    translateDom();
    setPopMax(localStorage.getItem('apm.popMax') === '1');
    applyLayout();
    updateStats();
    loadPins();
    loadWas();
  })();
})();
