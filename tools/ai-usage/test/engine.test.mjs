// node --test tools/ai-usage/test/engine.test.mjs   (Node 20 이상, 설치할 것 없음)
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { build } from './fixtures.mjs';
import { REQUESTS, OUTSIDE, TOTAL, BACK } from './expected.mjs';

const html = readFileSync(new URL('../index.html', import.meta.url), 'utf8');
const AiUsage = new Function(html.match(/<script id="engine">([\s\S]*?)<\/script>/)[1] + '\nreturn AiUsage;')();
const asFiles = (o) => Object.entries(o).map(([path, text]) => ({ path, file: new Blob([text]) }));
const read = (o) => AiUsage.readFiles(asFiles(o));
const micro = (v) => v / (AiUsage.UNIT / 1e6);
const hms = (t) => new Date(t).toISOString().slice(11, 19);

const facts = await read(build());
const result = AiUsage.analyze(facts.files, AiUsage.PRICES);
const find = (key) => result.requests.find((r) => hms(r.t) + ' ' + r.proj === key);

test('요청 수: 중복, 도구 결과, 시스템 글, 중단, 요약문, 슬래시 명령은 세지 않는다', () => {
  assert.equal(result.requests.length, TOTAL.requests);
  assert.deepEqual(result.requests.map((r) => hms(r.t) + ' ' + r.proj).sort(), Object.keys(REQUESTS).sort());
});
for (const [key, want] of Object.entries(REQUESTS)) test('요청 ' + key, () => {
  const r = find(key);
  assert.deepEqual({ re: micro(r.re), nw: micro(r.nw), out: micro(r.out), total: micro(r.total) }, { re: want.re, nw: want.nw, out: want.out, total: want.total });
  assert.equal(r.re + r.nw + r.out, r.total, '세 항목의 합은 정확히 같다');
  assert.equal(r.tok, want.tokens); assert.equal(r.calls, want.calls);
  assert.equal(r.dur / 1000, want.sec); assert.equal(r.tool / 1000, want.tool); assert.equal(r.ai + r.tool, r.dur);
  if ('sub' in want) assert.equal(micro(r.sub), want.sub);
  assert.equal(r.est, !!want.est); assert.equal(r.noPrice, want.unpriced || 0);
  assert.deepEqual(Object.fromEntries(r.finds.map((f) => [f.rule, micro(f.saved)])), want.finds);
  assert.ok(r.saved <= r.total);
});
test('프롬프트 외 사용과 전체 비용', () => {
  assert.deepEqual(Object.fromEntries(result.outside.map((s) => [s.text, micro(s.total)])), OUTSIDE);
  const sum = (a) => a.reduce((x, r) => x + r.total, 0);
  assert.equal(micro(sum(result.requests)), TOTAL.inRequests);
  assert.equal(micro(sum(result.requests) + sum(result.outside)), TOTAL.all);
});
test('규칙별 절약액', () => {
  const by = {};
  for (const r of result.requests) for (const f of r.finds) by[f.rule] = (by[f.rule] || 0) + micro(f.saved);
  assert.deepEqual(by, TOTAL.saved);
});
test('깨진 줄, 모르는 줄, 기록이 아닌 파일을 센다', () => {
  assert.equal(facts.sum.broken, TOTAL.broken); assert.equal(facts.sum.unknown, TOTAL.unknown); assert.equal(facts.sum.other, TOTAL.otherFiles);
});
test('읽는 순서와 상관없이 결과가 같다', async () => {
  const o = build(), rev = await read(Object.fromEntries(Object.entries(o).reverse()));
  const pick = (x) => x.requests.map((r) => [hms(r.t), r.proj, r.total, r.saved]).sort();
  assert.deepEqual(pick(AiUsage.analyze(rev.files, AiUsage.PRICES)), pick(result));
});
test('한 파일만 있어도 복사된 기록이 맞게 계산된다', async () => {
  const o = build(), k = Object.keys(o).find((x) => x.includes('gggggggg'));
  const r = AiUsage.analyze((await read({ [k]: o[k] })).files, AiUsage.PRICES);
  assert.deepEqual(r.requests.map((x) => micro(x.total)), [210200, 71800, 11820]);
});
test('원문, 전체 경로, 도구 결과가 뽑은 값에 남지 않는다', () => {
  const s = JSON.stringify(facts);
  for (const bad of ['secret-dir', 'secret-command', '비밀 답변', 'LLLLLLLL', 'aaaaaaaaaa', '부탁해', '시스템 글', '명령이 펼친']) assert.ok(!s.includes(bad), bad);
  assert.equal(Array.from(find('09:00:00 shop-api').text).length, 41); // 40자 + …
});
test('단가 없는 모델은 단가를 넣으면 계산된다', () => {
  const p = { ...AiUsage.PRICES, 'claude-nova-9': { name: 'n', i: 1, w5: 2, w1: 3, r: 0.1, o: 10 } };
  const r = AiUsage.analyze(facts.files, p).requests.find((x) => hms(x.t) === '16:00:00');
  assert.equal(micro(r.total), 1000 + 10000 + 2000); assert.equal(r.noPrice, 0);
});
test('모델 이름 맞추기', () => {
  for (const [a, b] of [['claude-haiku-4-5-20251001', 'claude-haiku-4-5'], ['us.anthropic.claude-sonnet-4-5-20250929-v1:0', 'claude-sonnet-4-5'], ['claude-opus-4-5@20251101', 'claude-opus-4-5'], ['claude-opus-5-6[1m]', 'claude-opus-5-6']]) assert.equal(AiUsage.modelKey(a), b);
});
test('4MB 조각 경계에 걸린 줄과 한글도 깨지지 않는다', async () => {
  const mk = (i, pad) => JSON.stringify({ type: 'assistant', sessionId: 's', uuid: 'u' + i, cwd: '/x/p', timestamp: new Date(1.77e12 + i * 1000).toISOString(),
    message: { id: 'k' + i, model: 'claude-opus-5-6', stop_reason: 'end_turn', content: [{ type: 'text', text: '가'.repeat(pad) }], usage: { input_tokens: 1, output_tokens: 1 } } });
  const text = [mk(0, 1400001), mk(1, 3000000), mk(2, 5)].join('\n');
  const r = await read({ 'p/s.jsonl': text });
  assert.equal(r.sum.broken, 0); assert.equal(r.files[0].ev.length, 3);
});
test('취소하면 아무것도 돌려주지 않는다', async () => {
  assert.equal(await AiUsage.readFiles(asFiles(build()), null, () => true), null);
});
test('지웠다가 새로 만든 파일은 다시 쓰기로 보지 않는다', async () => {
  const base = (i, o) => JSON.stringify({ sessionId: 's', uuid: 'v' + i, cwd: '/x/p', timestamp: new Date(1.77e12 + i * 1000).toISOString(), ...o });
  const write = (i) => base(i, { type: 'assistant', message: { id: 'w' + i, model: 'claude-opus-5-6', stop_reason: 'tool_use', usage: { input_tokens: 10, output_tokens: 3000 },
    content: [{ type: 'tool_use', id: 't' + i, name: 'Write', input: { file_path: '/x/p/N.java', content: 'a'.repeat(7000) } }] } });
  const done = (i, type) => base(i + 1, { type: 'user', toolUseResult: { type, structuredPatch: [] }, message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: 't' + i, content: 'ok' }] } });
  const run = async (type) => AiUsage.analyze((await read({ 'p/s.jsonl': [base(0, { type: 'user', message: { role: 'user', content: 'a' } }), write(1), done(1, 'create'), write(3), done(3, type)].join('\n') })).files, AiUsage.PRICES).requests[0].finds.length;
  assert.equal(await run('create'), 0); assert.equal(await run('update'), 1);
});

test('5분 넘게 쉬었다 온 요청: 이어가기와 새 세션 비교', () => {
  const got = {};
  for (const r of result.requests) if (r.back) {
    const b = r.back, x = { say: b.say, gapSec: b.gap / 1000, base: b.base, again: b.again };
    got[hms(r.t) + ' ' + r.proj] = b.cold ? { ...x, cont: micro(b.cont), fresh: micro(b.fresh), room: b.room } : x;
  }
  assert.deepEqual(got, BACK);
});
test('쉬었다 온 비교: 5분 캐시로 20분, 딱 5분, 단가 없음, 권하는 기준 토큰', async () => {
  const run = async (gapSec, model = 'claude-opus-5-6') => {
    const at = (i, o) => JSON.stringify({ sessionId: 's', uuid: 'b' + i, cwd: '/x/p', timestamp: new Date(1.77e12 + i * 1000).toISOString(), ...o });
    const ask = (i, t) => at(i, { type: 'user', message: { role: 'user', content: t } });
    const ai = (i, w5, read, out) => at(i, { type: 'assistant', message: { id: 'b' + i, model, stop_reason: 'end_turn', content: [], usage: { input_tokens: 0, cache_read_input_tokens: read, cache_creation_input_tokens: w5, output_tokens: out } } });
    const g = 10 + gapSec;
    return AiUsage.analyze((await read({ 'p/s.jsonl': [ask(0, 'a'), ai(10, 99000, 0, 1000), ask(g, 'b'), ai(g + 5, 101000, 0, 500), ai(g + 9, 1000, 101000, 100)].join('\n') })).files, AiUsage.PRICES).requests[1];
  };
  // 이어감 100000×5 + 100000×0.2 = 520000. 새로 20000+100000+250000 + 50000×0.2 = 380000. (520000-120000)/5.2 = 76923.07
  // 기준: (100000 + 250000) / (5×0.8 - 0.2) = 92105.2 → 92106
  const r = await run(1200);
  assert.deepEqual([r.back.say, micro(r.back.cont), micro(r.back.fresh), r.back.room, r.back.limit, r.back.calls], ['new', 520000, 380000, 76923, 92106, 2]);
  assert.equal(r.finds.length, 0, '1시간이 안 되면 비효율과 절약액에는 넣지 않는다'); assert.equal(r.saved, 0);
  assert.equal((await run(300)).back, undefined); assert.ok((await run(301)).back);
  assert.equal((await run(1200, 'claude-nova-9')).back.say, 'none');
});
