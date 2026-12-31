// 가짜 Claude Code 기록. 실제 사용 기록이 아니다. 정답은 expected.mjs 에 손으로 계산해 적었다.
// 단가($/100만 토큰, 입력/5분 쓰기/1시간 쓰기/읽기/출력)
//   opus-5-6 4/5/8/0.2/20   sonnet-4-6 3/3.75/6/0.3/15   haiku-4-5 1/1.25/2/0.1/5   sonnet-5 2/2.5/4/0.2/10
const DAY = '2026-03-02T';
const OPUS = 'claude-opus-5-6', SONNET = 'claude-sonnet-4-6', HAIKU = 'claude-haiku-4-5-20251001';
let seq = 0;

function session(sid, cwd, base = {}) {
  const lines = [];
  const common = (t, x = {}) => ({ sessionId: sid, cwd, timestamp: DAY + t + '.000Z', uuid: 'u' + (++seq), isSidechain: false, version: '0.0.0', ...base, ...x });
  const s = {
    lines,
    raw(line) { lines.push(line); return s; },
    obj(o) { lines.push(JSON.stringify(o)); return s; },
    user(t, content, x) { return s.obj({ type: 'user', message: { role: 'user', content }, ...common(t, x) }); },
    /** u: [입력, 5분 쓰기, 1시간 쓰기, 읽기, 출력] */
    ai(t, id, model, u, blocks = [], x = {}, ux = {}, done = true) {
      return s.obj({ type: 'assistant', message: { id, type: 'message', role: 'assistant', model,
        content: blocks.length ? blocks : [{ type: 'text', text: '비밀 답변' }],
        stop_reason: done ? (blocks.length ? 'tool_use' : 'end_turn') : null,
        usage: { input_tokens: u[0], cache_creation_input_tokens: u[1] + u[2], cache_read_input_tokens: u[3], output_tokens: u[4],
          cache_creation: { ephemeral_5m_input_tokens: u[1], ephemeral_1h_input_tokens: u[2] }, ...ux } }, ...common(t, x) });
    },
    result(t, id, content = 'ok', toolUseResult = undefined, x = {}) {
      const { is_error, ...rest } = x;
      return s.obj({ type: 'user', message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: id, content, is_error }] }, toolUseResult, ...common(t, rest) });
    },
  };
  return s;
}
const tool = (id, name, input = {}) => ({ type: 'tool_use', id, name, input });

export function build() {
  seq = 0;
  const files = {};
  const put = (path, s) => { files[path] = s.lines.join('\n') + '\n'; };

  // ---- A: 중복 줄, 동시 도구, 슬래시 명령, 1시간 쉬기(아끼는 돈은 0), 모르는 줄, 깨진 줄
  const API = '/home/tester/secret-dir/shop-api';
  const a = session('aaaaaaaa', API);
  a.user('09:00:00', '<img src=x onerror=alert(1)> 주문 조회가 느린 이유를 찾아서 고치고 테스트까지 돌려줘 부탁해', { uuid: 'A1' });
  a.ai('09:00:08', 'm1', OPUS, [1000, 30000, 0, 0, 1], [{ type: 'text', text: 'x' }], {}, {}, false);      // 덜 쓴 줄
  a.ai('09:00:10', 'm1', OPUS, [1000, 30000, 0, 0, 500], [tool('T1', 'Read', { file_path: API + '/src/Order.java' })]); // 완성된 줄
  a.result('09:00:14', 'T1');
  a.ai('09:00:24', 'm2', OPUS, [0, 4000, 0, 31000, 1000]);
  a.user('09:10:00', [{ type: 'text', text: '<system-reminder>시스템 글</system-reminder>' }, { type: 'text', text: '테스트 추가해줘' }], { uuid: 'A2' });
  a.ai('09:10:10', 'm3', OPUS, [0, 2000, 0, 36000, 2000], [tool('T2', 'Bash', { command: 'secret-command' })]);
  a.ai('09:10:12', 'm3', OPUS, [0, 2000, 0, 36000, 2000], [tool('T3', 'Bash')]);
  a.result('09:10:17', 'T3').result('09:10:20', 'T2');
  a.ai('09:10:30', 'm4', OPUS, [0, 1000, 0, 38000, 100]);
  const forkPart = [...a.lines]; // 여기까지가 이어 하기로 복사된다
  a.user('09:12:00', '[Request interrupted by user]');
  a.user('09:12:01', '<local-command-stdout>x</local-command-stdout>');
  a.user('09:15:00', '<command-message>review</command-message>\n<command-name>/review</command-name>');
  a.user('09:15:00', [{ type: 'text', text: '명령이 펼친 긴 글' }], { isMeta: true });
  a.ai('09:15:10', 'm5', OPUS, [0, 900, 0, 39100, 1000]);
  a.obj({ type: 'brand-new-type', foo: 1 }).obj({ type: 'another-type' }).raw('null');            // 모르는 줄 3
  a.raw('{"type":"assistant","message":{"id":"zz","usa').raw('깨진 줄');                             // 깨진 줄 2
  a.obj({ type: 'file-history-snapshot', snapshot: {} });                                          // 알지만 안 쓰는 줄
  a.ai('09:15:20', 'err1', '<synthetic>', [0, 0, 0, 0, 0]);                                        // 오류 안내
  a.user('11:20:00', '이어서 하자', { uuid: 'A3' });
  a.ai('11:20:10', 'm6', OPUS, [0, 33000, 0, 10000, 1000]);
  put('-home-tester-secret-dir-shop-api/aaaaaaaa.jsonl', a);

  // ---- G: A1, A2 를 복사해 이어 한 세션. A2 는 uuid 가 바뀌었다
  const g = session('gggggggg', API);
  for (const l of forkPart) { const o = JSON.parse(l); o.sessionId = 'gggggggg'; if (o.uuid === 'A2') o.uuid = 'A2-copy'; g.obj(o); }
  g.user('10:00:00', '갈라져서 다른 방법으로');
  g.ai('10:00:05', 'g1', OPUS, [0, 400, 0, 39100, 100]);
  put('-home-tester-secret-dir-shop-api/gggggggg.jsonl', g);

  // ---- B: 1시간 캐시, 쉬었다 이어가기, 20만 초과, 요청 도중 대화 압축
  const b = session('bbbbbbbb', 'C:\\work\\secret-dir\\shop-web');
  b.user('09:00:00', '화면 전체를 분석해줘');
  b.ai('09:01:00', 'b1', OPUS, [0, 0, 240000, 0, 10000]);
  b.user('11:31:00', '아까 하던 것 계속');
  b.ai('11:31:30', 'b2', OPUS, [0, 0, 252000, 0, 1000], [tool('TB1', 'Bash')]).result('11:31:35', 'TB1');
  b.ai('11:31:45', 'b3', OPUS, [0, 0, 1000, 252000, 500]);
  b.user('11:35:00', '버튼 색 바꿔줘');
  b.ai('11:35:10', 'b4', OPUS, [0, 0, 500, 253500, 1000]);
  b.user('11:40:00', '전체 테스트');
  b.ai('11:40:10', 'b5', OPUS, [0, 0, 1000, 255000, 1000], [tool('TB2', 'Bash')]).result('11:40:20', 'TB2');
  b.obj({ type: 'system', subtype: 'compact_boundary', timestamp: DAY + '11:41:00.000Z', sessionId: 'bbbbbbbb', uuid: 'cb1', compactMetadata: { trigger: 'auto', preTokens: 257000 } });
  b.user('11:41:00', 'This session is being continued from a previous conversation...', { isCompactSummary: true });
  b.ai('11:41:10', 'b6', OPUS, [0, 0, 20000, 10000, 500], [tool('TB3', 'Bash')]).result('11:41:20', 'TB3');
  b.ai('11:41:30', 'b7', OPUS, [0, 0, 5000, 30000, 500]);
  b.user('11:50:00', '고마워');
  b.ai('11:50:05', 'b8', OPUS, [0, 0, 500, 35500, 100]);
  put('C--work-secret-dir-shop-web/bbbbbbbb.jsonl', b);

  // ---- C: 20만을 넘었지만 정리 비용을 못 갚은 요청(0)과 갚은 요청
  const c = session('cccccccc', 'C:\\work\\secret-dir\\shop-web');
  c.user('13:00:00', '큰 분석');
  c.ai('13:00:30', 'c1', OPUS, [0, 299000, 0, 0, 1000]);
  c.user('13:05:00', '짧은 질문');
  c.ai('13:05:10', 'c2', OPUS, [0, 1000, 0, 300000, 1000]);
  c.user('13:10:00', '여러 번 도는 작업');
  for (let i = 0; i < 10; i++) {
    const t = '13:10:' + (10 + i * 2), last = i === 9;
    c.ai(t, 'c3-' + i, OPUS, [0, 0, 0, 302000, 100], last ? [] : [tool('TC' + i, 'Bash')]);
    if (!last) c.result('13:10:' + (11 + i * 2), 'TC' + i);
  }
  put('C--work-secret-dir-shop-web/cccccccc.jsonl', c);

  // ---- D: 통째로 다시 쓰기(바뀐 양을 알 때/모를 때), 큰 도구 결과
  const d = session('dddddddd', '/home/tester/secret-dir/shop-batch');
  const job = '/home/tester/secret-dir/shop-batch/src/Job.java', fresh = '/home/tester/secret-dir/shop-batch/src/New.java';
  d.user('14:00:00', '배치 고쳐줘');
  d.ai('14:00:05', 'd1', SONNET, [0, 20000, 0, 0, 100], [tool('TR', 'Read', { file_path: job }), tool('TF', 'Read', { file_path: fresh })]);
  d.result('14:00:06', 'TR').result('14:00:07', 'TF', 'File does not exist', 'Error', { is_error: true });
  d.ai('14:00:20', 'd2', SONNET, [0, 1000, 0, 20000, 4000], [
    tool('TW1', 'Write', { file_path: job, content: 'a'.repeat(7000) }), tool('TW2', 'Write', { file_path: fresh, content: 'b'.repeat(7000) })]);
  d.result('14:00:21', 'TW1', 'ok', { type: 'update', filePath: job, content: 'zz', originalFile: 'zz',
    structuredPatch: [{ oldStart: 1, oldLines: 3, newStart: 1, newLines: 3, lines: [' 그대로', '-' + 'c'.repeat(350), '+' + 'd'.repeat(350)] }] });
  d.result('14:00:22', 'TW2', 'ok', { type: 'create', filePath: fresh, content: 'zz', originalFile: null, structuredPatch: [] });
  d.ai('14:00:30', 'd3', SONNET, [0, 4200, 0, 21000, 100], [tool('TBIG', 'Bash')]);
  d.result('14:00:40', 'TBIG', 'L'.repeat(105000));
  d.ai('14:00:50', 'd4', SONNET, [0, 30800, 0, 25200, 200], [tool('TS', 'Bash')]).result('14:00:51', 'TS');
  d.ai('14:01:00', 'd5', SONNET, [0, 500, 0, 56000, 100]);
  d.user('14:10:00', '한 번 더 다듬어줘');
  d.ai('14:10:10', 'd6', SONNET, [0, 400, 0, 56600, 3000], [tool('TW3', 'Write', { file_path: job, content: 'a'.repeat(7000) })]);
  d.result('14:10:11', 'TW3', 'ok', { type: 'update', filePath: job, structuredPatch: [] });
  d.ai('14:10:20', 'd7', SONNET, [0, 3000, 0, 57000, 100]);
  put('-home-tester-secret-dir-shop-batch/dddddddd.jsonl', d);

  // ---- E: 하위 에이전트 세 가지(별도 파일, 같은 파일 안, 부른 요청을 모름)
  const e = session('eeeeeeee', API);
  e.user('13:00:00', '구조 조사해줘');
  e.ai('13:00:05', 'e1', OPUS, [0, 10000, 0, 0, 200], [tool('TA1', 'Agent', { prompt: '조사 A' })]);
  e.result('13:01:05', 'TA1', 'done', { status: 'completed', agentId: 'x1', prompt: '조사 A' });
  e.ai('13:01:15', 'e2', OPUS, [0, 1000, 0, 10000, 100]);
  e.user('13:10:00', '하나 더 조사');
  e.ai('13:10:05', 'e3', OPUS, [0, 900, 0, 11100, 100], [tool('TA2', 'Task', { prompt: '조사 B' })]);
  e.user('13:10:06', '조사 B', { isSidechain: true, uuid: 'side1', parentUuid: null });
  e.ai('13:10:09', 's3', HAIKU, [1000, 0, 0, 0, 100], [], { isSidechain: true, parentUuid: 'side1' });
  e.result('13:10:15', 'TA2', 'done');
  e.ai('13:10:20', 'e4', OPUS, [0, 100, 0, 12000, 50]);
  e.user('13:20:00', '정리해줘');
  e.ai('13:20:10', 'e5', OPUS, [50, 0, 0, 12150, 100]);
  put('-home-tester-secret-dir-shop-api/eeeeeeee.jsonl', e);
  const x1 = session('eeeeeeee', API, { isSidechain: true, agentId: 'x1' });
  x1.user('13:00:06', '조사 A');
  x1.ai('13:00:20', 's1', HAIKU, [0, 8000, 0, 0, 100], [tool('TX', 'Read', { file_path: 'q' })]).result('13:00:21', 'TX');
  x1.ai('13:01:00', 's2', HAIKU, [0, 2000, 0, 8000, 300]);
  put('-home-tester-secret-dir-shop-api/eeeeeeee/subagents/agent-x1.jsonl', x1);
  const zz = session('eeeeeeee', API, { isSidechain: true, agentId: 'zz' });
  zz.user('13:20:02', '아무도 안 부른 일');
  zz.ai('13:20:05', 's4', HAIKU, [2000, 0, 0, 0, 0]);
  put('-home-tester-secret-dir-shop-api/eeeeeeee/subagents/agent-zz.jsonl', zz);

  // ---- F: 단가 없는 모델, 긴 맥락 할증, 5분/1시간 섞임 + advisor, 빠른 모드, 미국 지역
  const f = session('ffffffff', '/home/tester/lab');
  f.user('16:00:00', '새 모델로 해봐');
  f.ai('16:00:05', 'f1', 'claude-nova-9', [1000, 5000, 0, 0, 200]);
  f.user('16:01:00', '하이쿠로');
  f.ai('16:01:05', 'f2', 'claude-haiku-5-5', [0, 110000, 0, 6200, 1000], [tool('TH', 'Bash')]).result('16:01:06', 'TH');
  f.ai('16:01:10', 'f3', 'claude-haiku-5-5', [0, 0, 0, 100000, 100]);
  f.user('16:02:00', '섞어서');
  f.ai('16:02:05', 'f4', OPUS, [500, 2000, 1000, 100100, 0], [], {}, { iterations: [
    { type: 'message', input_tokens: 500, output_tokens: 0, cache_read_input_tokens: 100100, cache_creation_input_tokens: 3000, cache_creation: { ephemeral_5m_input_tokens: 2000, ephemeral_1h_input_tokens: 1000 } },
    { type: 'advisor_message', model: OPUS, input_tokens: 1000, output_tokens: 100, cache_read_input_tokens: 0, cache_creation_input_tokens: 0 }] });
  f.user('16:03:00', '빠르게');
  f.ai('16:03:05', 'f5', 'claude-opus-5-5', [1000, 0, 0, 0, 100], [], {}, { speed: 'fast' });
  f.user('16:04:00', '미국에서');
  f.ai('16:04:05', 'f6', OPUS, [900, 0, 0, 1100, 100], [], {}, { inference_geo: 'us' });
  put('-home-tester-lab/ffffffff.jsonl', f);

  // ---- H: 백그라운드 완료 알림(프롬프트 아님, 기다린 29분 50초는 뺀다), 웹 검색 2번
  const h = session('hhhhhhhh', '/home/tester/lab');
  h.user('15:00:00', '검색해서 알려줘', { origin: { kind: 'human' } });
  h.ai('15:00:10', 'h1', 'claude-sonnet-5', [1000, 0, 0, 0, 100], [], {}, { server_tool_use: { web_search_requests: 2 } });
  h.user('15:30:00', '<task-notification>끝</task-notification>', { origin: { kind: 'task-notification' } });
  h.ai('15:30:05', 'h2', 'claude-sonnet-5', [1100, 0, 0, 0, 100]);
  put('-home-tester-lab/hhhhhhhh.jsonl', h);

  files['-home-tester-lab/data/not-a-record.jsonl'] = '{"name":"다른 도구 파일"}\n{"name":"2"}\n';
  return files;
}
