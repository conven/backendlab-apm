// 큰 가짜 기록을 임시 폴더에 만들고(커밋하지 않음) 시간, 화면 멈춤, 메모리를 잰다. playwright 가 있어야 한다.
//   node tools/ai-usage/test/big.mjs [MB, 기본 300]
import { createRequire } from 'node:module';
import { mkdtempSync, mkdirSync, openSync, writeSync, closeSync, rmSync, readFileSync, readdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import assert from 'node:assert/strict';
const { chromium } = createRequire(import.meta.url)('playwright');
const MB = Number(process.argv[2] || 300), dir = mkdtempSync(join(tmpdir(), 'aiu-big-')), FILES = 40;
let id = 0, bytes = 0, prompts = 0, out = 0; const code = 'public List<Order> find(int page) { return mapper.find(page); } // 주문 조회\n';
for (let f = 0; f < FILES; f++) {
  mkdirSync(join(dir, 'projects', 'p' + (f % 8)), { recursive: true });
  const fd = openSync(join(dir, 'projects', 'p' + (f % 8), `s${f}.jsonl`), 'w'); let t = Date.UTC(2026, 0, 1 + f), ctx = 20000, part = 0;
  const row = (o) => { t += 2000; const s = JSON.stringify({ sessionId: 's' + f, uuid: 'b' + (++id), cwd: '/fake/p' + (f % 8), timestamp: new Date(t).toISOString(), isSidechain: false, ...o }) + '\n'; const n = writeSync(fd, s); bytes += n; part += n; };
  while (part < (MB * 1048576) / FILES) {
    row({ type: 'user', message: { role: 'user', content: '가짜 프롬프트 ' + id } }); prompts++;
    for (let i = 0; i < 8; i++) {
      const add = 400 + (id % 900), tid = 't' + (++id), last = i === 7; out += 200;
      row({ type: 'assistant', message: { id: 'm' + (++id), model: 'claude-opus-5-6', stop_reason: last ? 'end_turn' : 'tool_use', content: last ? [{ type: 'text', text: code.repeat(4) }] : [{ type: 'tool_use', id: tid, name: 'Read', input: { file_path: '/fake/A.java' } }],
        usage: { input_tokens: 2, cache_read_input_tokens: ctx, cache_creation_input_tokens: add, output_tokens: 200 } } });
      ctx += add; if (ctx > 170000) ctx = 20000;
      if (!last) row({ type: 'user', toolUseResult: { file: { content: code.repeat(id % 97 === 0 ? 900 : 25) } }, message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: tid, content: code.repeat(id % 97 === 0 ? 900 : 25) }] } });
    }
  }
  closeSync(fd);
}
const rss = () => { // 이 테스트가 띄운 크로뮴의 화면 프로세스(워커 포함) 중 가장 큰 것
  let max = 0; for (const p of readdirSync('/proc').filter((x) => /^\d+$/.test(x))) try { if (/--type=renderer/.test(readFileSync(`/proc/${p}/cmdline`, 'utf8'))) max = Math.max(max, Number(/VmRSS:\s+(\d+)/.exec(readFileSync(`/proc/${p}/status`, 'utf8'))[1]) / 1024); } catch { /* 끝난 프로세스 */ } return Math.round(max); };
const browser = await chromium.launch(), page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
await page.goto(new URL('../index.html', import.meta.url).href);
await page.evaluate(() => { window.gap = 0; let p = performance.now(); (function f() { const n = performance.now(); window.gap = Math.max(window.gap, n - p); p = n; requestAnimationFrame(f); })(); });
const pick = () => page.setInputFiles('#pick', join(dir, 'projects')), base = rss();
await pick(); await page.waitForFunction(() => document.getElementById('busyP').value > 0.15); const c0 = Date.now(); await page.click('#cancel'); await page.waitForSelector('#fail:visible'); const cancel = Date.now() - c0; assert.ok(await page.locator('#start').isVisible());
await page.evaluate(() => { window.gap = 0; }); let peak = 0; const timer = setInterval(() => { peak = Math.max(peak, rss()); }, 100);
const t0 = Date.now(); await pick(); await page.waitForFunction(() => document.getElementById('busyP').value > 0.3); const during = await page.evaluate(() => document.getElementById('busyS').textContent);
await page.waitForSelector('#app:visible', { timeout: 300000 }); const sec = (Date.now() - t0) / 1000; const gapLoad = await page.evaluate(() => window.gap); clearInterval(timer);
await page.waitForTimeout(1500); await page.evaluate(() => { window.gap = 0; });
const work = async (fn) => page.evaluate(fn); const filter = await work(() => { const t = performance.now(); const s = document.getElementById('proj'); s.value = s.options[1].value; s.onchange(); return performance.now() - t; });
await work(() => { const s = document.getElementById('proj'); s.value = ''; s.onchange(); }); await page.click('#priceBtn');
const price = await work(() => { const i = document.querySelector('input[data-m="claude-opus-5-6"][data-k=o]'); i.value = 21; const t = performance.now(); i.dispatchEvent(new Event('input')); return performance.now() - t; });
const total = await page.locator('#kIn').innerText(), label = await page.locator('#kpis').innerText();
assert.ok(label.includes('프롬프트 ' + prompts.toLocaleString('en-US') + '건'), '요청 수가 만든 수와 같다'); console.log({ MB: Math.round(bytes / 1048576), 줄: id, 프롬프트: prompts, 읽기_초: sec, 읽는_중_가장_긴_멈춤_ms: Math.round(gapLoad), 취소_ms: cancel, 필터_ms: Math.round(filter), 단가변경_ms: Math.round(price), 메모리_시작_MB: base, 메모리_최고_MB: peak, 메모리_끝_MB: rss(), 진행표시: during, 합계: total });
await browser.close(); rmSync(dir, { recursive: true });
