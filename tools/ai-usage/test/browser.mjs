// 실제 Chromium 에서 file:// 로 열어 확인한다. playwright 가 있어야 한다.
//   node tools/ai-usage/test/browser.mjs [화면 캡처를 둘 폴더]
import { createRequire } from 'node:module';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, rmSync, realpathSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { build } from './fixtures.mjs';
import { TOTAL } from './expected.mjs';
const { chromium } = createRequire(import.meta.url)('playwright');

const shots = process.argv[2], page0 = pathToFileURL(fileURLToPath(new URL('../index.html', import.meta.url))).href;
const home = realpathSync(mkdtempSync(join(tmpdir(), 'aiu-')));
const put = (p, s) => { mkdirSync(dirname(join(home, p)), { recursive: true }); writeFileSync(join(home, p), s); };
for (const [p, s] of Object.entries(build())) put('user/.claude/projects/' + p, s);
put('user/.claude/history.jsonl', '{"display":"입력 이력","project":"/x"}\n'); put('user/.claude/settings.json', '{}');
put('empty/readme.txt', 'x'); put('other/data.jsonl', '{"a":1}\n');
const extra = build()['-home-tester-secret-dir-shop-api/aaaaaaaa.jsonl'].replaceAll('2026-03-02T', '2026-03-05T').replace(/"(m\d|A\d|T\d)"/g, '"z$1"');
put('second/projects/p/zzz.jsonl', extra);

const browser = await chromium.launch();
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 2, timezoneId: 'UTC', locale: 'ko-KR', colorScheme: 'light' });
const page = await ctx.newPage(), requests = [], errors = [];
page.on('request', (r) => requests.push(r.url())); page.on('pageerror', (e) => errors.push(String(e))); page.on('console', (m) => m.type() === 'error' && errors.push(m.text()));
page.on('dialog', (d) => { errors.push('dialog ' + d.message()); d.dismiss(); });
const step = async (name, fn) => { await fn(); console.log('ok  ' + name); };
const text = (s) => page.locator(s).innerText();
const shot = (n, o) => shots && page.screenshot({ path: join(shots, n + '.png'), ...o });
const money = (v) => Number(v.replace(/[$,]/g, ''));
const rows = () => page.locator('#list tbody tr').count();
const clearDrag = () => page.keyboard.press('Escape');
/** 분포도에서 그 줄에 해당하는 점의 화면 위치: 줄을 눌러 고른 뒤 표시된 자리를 엔진과 같은 식으로 찾지 않고, 툴팁이 뜨는 자리를 훑는다 */
async function findPoint(label) {
  const b = await page.locator('#cv').boundingBox();
  for (let x = 62; x < b.width - 10; x += 12) for (let y = 14; y < b.height - 8; y += 12) {
    await page.mouse.move(b.x + x, b.y + y);
    if (await page.locator('#tip').isVisible() && (await text('#tip')).includes(label)) return [b.x + x, b.y + y];
  }
  throw new Error('점을 못 찾음: ' + label);
}

await page.goto(page0);
await step('처음 화면에 안내가 보인다', async () => { assert.match(await text('#start'), /\.claude\\projects/); assert.match(await text('#start'), /숨김 폴더/); await shot('1-start'); });
await step('기록이 없는 폴더: 이유와 다시 고르기', async () => {
  await page.setInputFiles('#pick', join(home, 'empty')); await page.waitForSelector('#fail:visible');
  assert.match(await text('#fail'), /기록\(\.jsonl\)이 없습니다/); assert.match(await text('#fail'), /CLAUDE_CONFIG_DIR/); assert.ok(await page.locator('#fail button').isVisible());
  await page.setInputFiles('#pick', join(home, 'other')); await page.waitForFunction(() => /Claude Code 기록이 아닙니다/.test(document.getElementById('fail').textContent));
});
await step('.claude 위 폴더를 골라도 찾고, 정답과 같은 금액이 보인다', async () => {
  await page.setInputFiles('#pick', join(home, 'user')); await page.waitForSelector('#app:visible');
  assert.equal(await rows(), TOTAL.requests);
  assert.equal(await text('#kTotal'), '$' + (TOTAL.all / 1e6).toFixed(2)); assert.equal(await text('#kIn'), '$8.00'); assert.equal(await text('#kOut'), '$0.032');
  assert.equal(await text('#kSaved'), '$1.86'); assert.equal(await text('#kNone'), '6,200 토큰');
  assert.match(await text('#foot'), /깨진 줄 2, 모르는 줄 3/);
  const tops = await page.locator('.topb').allInnerTexts(); assert.equal(tops.length, 3); assert.match(tops[0], /쉬었다 와서[\s\S]*\$1\.45/);
});
await step('HTML 태그가 든 프롬프트는 글자로만 보이고 앞 40자만 남는다', async () => {
  const t = await page.locator('#list td.p').allInnerTexts(); assert.ok(t.some((x) => x.startsWith('<img src=x onerror=alert(1)>') && x.endsWith('…')));
  assert.equal(await page.locator('#list img').count(), 0);
  const body = await page.evaluate(() => document.body.innerText); for (const bad of ['secret-dir', 'secret-command', '비밀 답변', '부탁해']) assert.ok(!body.includes(bad), bad);
});
await step('점을 누르면 상세가 열린다', async () => {
  const [x, y] = await findPoint('아까 하던 것 계속'); await page.mouse.click(x, y);
  const s = await text('#side'); assert.match(s, /\$2\.10/); assert.match(s, /앞 대화 다시 읽기/); assert.match(s, /승인하기까지 기다린/); assert.match(s, /다음엔 이렇게/); assert.match(s, /추정 \$1\.45 절약/); assert.match(s, /2시간 30분 쉬고/);
  await shot('test-detail');
});
await step('단가 없는 요청은 0원이 아니라 "단가 없음"과 토큰 수로 보인다', async () => {
  await clearDrag(); const [x, y] = await findPoint('새 모델로 해봐'); await page.mouse.click(x, y);
  const s = await text('#side'); assert.match(s, /단가 없음/); assert.match(s, /6,200/);
});
await step('드래그하면 합계와 공통 원인이 보인다', async () => {
  await clearDrag(); const b = await page.locator('#cv').boundingBox();
  await page.mouse.move(b.x + 64, b.y + 14); await page.mouse.down(); await page.mouse.move(b.x + 300, b.y + 150, { steps: 5 }); await page.mouse.move(b.x + b.width - 18, b.y + b.height - 90, { steps: 5 }); await page.mouse.up();
  const n = await rows(); assert.ok(n > 0 && n < TOTAL.requests, 'n=' + n); const s = await text('#side'); assert.match(s, new RegExp('고른 요청 ' + n + '건')); assert.match(s, /공통 원인/); assert.match(s, /비용 합계/);
  await page.click('#clearSel'); assert.equal(await rows(), TOTAL.requests);
});
await step('비효율 단추를 누르면 해당 요청만 강조된다', async () => {
  await page.click('.topb[data-rule=ctx]'); assert.equal(await rows(), 5); await page.click('.topb[data-rule=ctx]'); assert.equal(await rows(), TOTAL.requests);
});
await step('쉬었다 온 요청: 새 세션 제안', async () => {
  assert.match(await text('#backBtn'), /2건 중 1건은 새 세션이 나았을[\s\S]*\$1\.49/); await page.click('#backBtn'); assert.equal(await rows(), 2);
  // 1시간 캐시: (100000 + 50000×8) / (8×0.8 - 0.2) = 80645.2, 5분 캐시: 92106
  const g = await text('#side'); assert.match(g, /1시간 캐시: 앞 대화가 약 8\.1만/); assert.match(g, /5분 캐시: 앞 대화가 약 9\.2만/);
  await page.locator('#list tbody tr', { hasText: '아까 하던' }).click(); const s = await text('.find.back'); assert.match(s, /새 세션이 나았을/); assert.match(s, /\$2\.05/); assert.match(s, /\$0\.560/); await shot('test-back');
  await page.locator('#list tbody tr', { hasText: '이어서 하자' }).click(); assert.equal(await page.locator('.find.back').getAttribute('data-say'), 'keep');
  await clearDrag(); if (await page.locator('#clearSel').isVisible()) await page.click('#clearSel'); assert.equal(await rows(), TOTAL.requests);
});
await step('프로젝트와 기간 필터가 모든 숫자를 바꾼다', async () => {
  await page.selectOption('#proj', 'shop-batch'); assert.equal(await rows(), 2); assert.equal(await text('#kTotal'), '$0.409'); assert.equal(await text('#kOut'), '$0'); assert.equal(await text('#kSaved'), '$0.149');
  await page.selectOption('#proj', ''); await page.selectOption('#period', 'today'); assert.equal(await rows(), 0); assert.equal(await text('#kTotal'), '$0'); assert.ok(await page.locator('#empty').isVisible());
  await page.selectOption('#period', 'custom'); await page.fill('#d0', '2026-03-02'); await page.fill('#d1', '2026-03-02'); assert.equal(await rows(), TOTAL.requests);
  await page.fill('#d1', '2026-03-01'); await page.fill('#d0', '2026-03-01'); assert.equal(await rows(), 0); await page.selectOption('#period', 'all');
});
await step('비용, 걸린 시간, 토큰으로 바꿔 볼 수 있다', async () => {
  const px = () => page.evaluate(() => document.getElementById('cv').toDataURL()); const a = await px(); await page.click('[data-m=dur]'); const b = await px(); await page.click('[data-m=tok]'); const c = await px(); assert.ok(a !== b && b !== c); await page.click('[data-m=cost]');
});
await step('단가를 바꾸면 바로 다시 계산하고, 되돌릴 수 있다', async () => {
  await page.click('#priceBtn'); assert.match(await text('#price'), /확인한 날짜 2026-12-31[\s\S]*platform\.claude\.com/); assert.match(await text('#price .note'), /claude-nova-9/);
  // Sonnet 4.6 의 출력 15 → 30: shop-batch 출력 (67500+46500) 만큼 늘어난다 = 409365 + 114000
  await page.selectOption('#proj', 'shop-batch'); await page.fill('input[data-m="claude-sonnet-4-6"][data-k=o]', '30'); assert.equal(await text('#kTotal'), '$0.523');
  await page.selectOption('#proj', 'lab');
  for (const [k, v] of [['i', 1], ['w5', 2], ['w1', 3], ['r', 0.1], ['o', 10]]) await page.fill(`input[data-m="claude-nova-9"][data-k=${k}]`, String(v));
  assert.equal(await page.locator('#kNone').count(), 0); // 137032 + 26200 + 13000 = 176232
  assert.equal(await text('#kTotal'), '$0.176');
  await page.click('text=기본 단가로 되돌리기'); assert.equal(await text('#kNone'), '6,200 토큰'); await page.selectOption('#proj', ''); assert.equal(await text('#kTotal'), '$8.03'); await page.click('#priceBtn');
});
await step('프롬프트 숨기기: 목록, 상세, 툴팁, 파일 이름', async () => {
  await page.click('#hide'); await page.locator('#list tbody tr', { hasText: 'shop-batch' }).first().click();
  const body = await page.evaluate(() => document.body.innerText); for (const bad of ['배치 고쳐줘', '아까 하던', 'Job.java', '<img']) assert.ok(!body.includes(bad), bad);
  await page.click('#hide'); assert.match(await text('#side'), /Job\.java/); await clearDrag();
});
async function dropFolder(path) {
  const cdp = await ctx.newCDPSession(page), data = { items: [], files: [path], dragOperationsMask: 1 }, at = { x: 400, y: 400, data };
  for (const type of ['dragEnter', 'dragOver', 'drop']) await cdp.send('Input.dispatchDragEvent', { type, ...at });
}
await step('같은 폴더를 또 넣어도 두 번 세지 않는다', async () => { await page.setInputFiles('#pick', join(home, 'user/.claude')); await page.waitForSelector('#fail:visible'); assert.equal(await text('#kTotal'), '$8.03'); });
await step('폴더를 끌어다 놓아 더할 수 있다', async () => { await dropFolder(join(home, 'second')); await page.waitForFunction((n) => document.querySelectorAll('#list tbody tr').length === n, TOTAL.requests + 3); assert.equal(await page.locator('body.over').count(), 0); });
await step('처음 화면에 끌어다 놓아도 열린다', async () => { await page.click('#reset'); await dropFolder(join(home, 'user')); await page.waitForSelector('#app:visible'); assert.equal(await rows(), TOTAL.requests); });
await step('예시 데이터와 라이트/다크', async () => {
  await page.click('#reset'); await page.click('#sample'); await page.waitForSelector('#sampleNote:visible'); assert.ok(await rows() > 60); await shot('2-overview');
  await page.click('#backBtn'); await shot('2b-back'); await page.locator('#list tbody tr', { hasText: '회의 끝' }).click(); assert.equal(await page.locator('.find.back').getAttribute('data-say'), 'new'); await shot('2c-back-detail'); await page.click('#clearSel');
  await page.selectOption('#sort', 'saved'); await page.locator('#list tbody tr').first().click(); await shot('3-detail');
  await page.keyboard.press('Escape'); const b = await page.locator('#cv').boundingBox();
  await page.mouse.move(b.x + 350, b.y + 40); await page.mouse.down(); await page.mouse.move(b.x + 440, b.y + 240, { steps: 6 }); await page.mouse.up(); assert.ok(await rows() > 0); await shot('4-drag');
  await page.keyboard.press('Escape'); await page.selectOption('#theme', 'dark'); await page.locator('#list tbody tr').first().click(); await shot('5-dark');
  await page.click('#priceBtn'); await page.locator('#price').scrollIntoViewIfNeeded(); await shot('6-price-dark'); await page.click('#priceBtn'); await page.selectOption('#theme', 'light');
  await page.setViewportSize({ width: 1024, height: 768 }); assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), '가로 스크롤 없음'); await page.setViewportSize({ width: 1440, height: 900 });
});
await step('외부 요청 0건, 화면 오류 0건', async () => {
  const out = requests.filter((u) => !/^(file|blob|data):/.test(u));
  assert.deepEqual(out, []); assert.deepEqual(errors, []); console.log('    요청 주소 종류:', [...new Set(requests.map((u) => u.split(':')[0]))].join(', '));
});
await step('일부러 보내 봐도 CSP 가 막는다(fetch, 이미지, 워커)', async () => {
  const r = await page.evaluate(async () => { const o = {}; o.fetch = await fetch('https://example.com/').then(() => 'sent', () => 'blocked'); o.img = await new Promise((ok) => { const i = new Image(); i.onload = () => ok('sent'); i.onerror = () => ok('blocked'); i.src = 'https://example.com/x.png'; });
    const w = new Worker(URL.createObjectURL(new Blob(["fetch('https://example.com/').then(()=>postMessage('sent'),()=>postMessage('blocked'))"]))); o.worker = await new Promise((ok) => { w.onmessage = (e) => ok(e.data); }); return o; });
  assert.deepEqual(r, { fetch: 'blocked', img: 'blocked', worker: 'blocked' });
});
await browser.close(); rmSync(home, { recursive: true });
