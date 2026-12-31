// 문제 찾기와 해결 가이드. 기록에 있는 값만으로 정해진 규칙을 적용한다(외부로 보내지 않는다).
// 글은 영어 원문이고 한국어는 i18n.js 에 있다. 글에 값을 넣을 때는 [글, { 이름: 값 }] 으로 돌려준다.
window.APM_GUIDE = (() => {
  'use strict';
  const SLOW_MS = 500;
  const MANY_SQL = 30;
  const REPEAT = 5;

  /** 요약만 보고 그 요청의 문제 종류를 고른다: err, n1, sql, many, http, code */
  function kinds(r, isStatic) {
    const out = [];
    if (r.e && !(isStatic && r.s === 404)) out.push('err');
    if (r.n1) out.push('n1');
    else if ((r.sc || 0) >= MANY_SQL) out.push('many');
    if (r.ms >= SLOW_MS) {
      const sql = (r.st || 0) / r.ms, http = (r.ht || 0) / r.ms;
      if (sql >= 0.5 && !r.n1) out.push('sql');
      if (http >= 0.5) out.push('http');
      if (1 - sql - http >= 0.5) out.push('code');
    }
    return out;
  }

  /** 정렬용 무게(ms 로 환산): 많이 잃은 순 */
  function weight(kind, r) {
    if (kind === 'err') return r.x || r.s >= 500 ? 2000 : 200;
    if (kind === 'n1') return (r.st || 0) + 100 * r.n1; // 로컬 DB 는 빨라서 시간이 작게 나온다. 반복 횟수로 올린다
    if (kind === 'many') return (r.st || 0) + 50;
    if (kind === 'sql') return r.st || 0;
    if (kind === 'http') return r.ht || 0;
    return Math.max(0, r.ms - (r.st || 0) - (r.ht || 0));
  }

  // ---------------------------------------------------------------- SQL
  /** 문자열과 주석을 지운 SQL */
  const bare = (q) => q.replace(/'(?:[^']|'')*'/g, "''").replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/--[^\n]*/g, ' ');

  /** 바깥 SELECT 의 FROM 앞(컬럼 목록)에 서브쿼리가 있는지 */
  function scalarSubquery(q) {
    let depth = 0;
    const re = /\(\s*select\b|[()]|\bfrom\b/gi;
    if (!/^\s*select\b/i.test(q)) return false;
    for (let m = re.exec(q); m; m = re.exec(q)) {
      if (/select/i.test(m[0])) return true;
      if (m[0] === '(') depth++;
      else if (m[0] === ')') depth--;
      else if (depth === 0) return false;
    }
    return false;
  }

  /** SQL 문장에서 느려지기 쉬운 모양을 찾는다 */
  function lintSql(sql) {
    const q = bare(sql), out = [];
    const where = (/\bwhere\b([\s\S]*)/i.exec(q) || [])[1] || '';
    const limited = /\blimit\b|\bfetch\s+(first|next)\b|\brownum\b|\btop\s*\(?\s*\d/i.test(q);
    if (!where && !limited && /^\s*(select|with)\b[\s\S]*\bfrom\b/i.test(q) && !/\bfrom\s+dual\b/i.test(q)) out.push(['There is no WHERE clause, so the whole table is read. Add a condition or paging.']);
    if (!where && /^\s*(update\b[\s\S]*\bset\b|delete\b)/i.test(q)) out.push(['There is no WHERE clause, so every row is changed. Check that this is intended.']);
    if (/\blike\s+('%|concat\s*\(\s*'%|'%'\s*\|\|)/i.test(sql)) out.push(["LIKE '%word' cannot use an ordinary index. Use 'word%' if you can, or a full-text index."]);
    const fn = /\b(to_char|nvl|substr|substring|upper|lower|trunc|date_format|date|ifnull|coalesce|trim|year|month|to_number|cast)\s*\(\s*([a-z_][\w.]*)\s*(?:,[^()]*|\s+as\s+[^()]*)?\)\s*(?:=|<|>|!=|like\b|between\b|in\b)/i.exec(where);
    if (fn) out.push(['{f}({c}) is applied to a column in WHERE, so its index is not used. Convert the value side instead, for example with a date range.', { f: fn[1].toUpperCase(), c: fn[2] }]);
    if (/\bnot\s+in\s*\(\s*select\b/i.test(q)) out.push(['NOT IN (SELECT …) is often slow and returns nothing when the subquery has a NULL. Try NOT EXISTS.']);
    if (scalarSubquery(q)) out.push(['A subquery in the column list may run once per row. Try a JOIN.']);
    if (/\boffset\b/i.test(q)) out.push(['A large OFFSET reads and throws away all the rows before it. For deep pages, continue from the last key (WHERE id > last).']);
    if (/^\s*select\s+(distinct\s+)?(\w+\.)?\*/i.test(q)) out.push(['SELECT * reads every column. List only the columns you need, especially with LOB columns.']);
    if ((q.match(/\?/g) || []).length >= 200) out.push(['There are {n} bind values. Split the list into smaller groups or join a temporary table.', { n: (q.match(/\?/g) || []).length }]);
    return out;
  }

  const isWrite = (q) => /^\s*(insert|update|delete|merge)\b/i.test(q);
  /** Hibernate 가 만든 SQL 로 보이는지 (별칭 모양: i1_0.id, item0_.id) */
  const isJpa = (q) => /\b[a-z]\w*\d_\d+\.|\b\w+\d+_\.\w+/i.test(q);

  /** 같은 SQL 을 여러 번 부른 메서드들이 만나는 곳. 거기에 반복문이 있을 가능성이 크다 */
  function loopMethod(flow, runs) {
    const up = (i) => {
      const path = [];
      for (let dp = Infinity; i >= 0; i--) if (flow[i] && flow[i].dp < dp) { path.push(i); dp = flow[i].dp; }
      return path;
    };
    const at = runs.map((s) => s.f).filter((f) => f != null && flow[f]);
    if (at.length < 2) return null;
    const last = up(at[at.length - 1]);
    const hit = up(at[0]).find((i) => last.includes(i));
    return hit == null ? null : flow[hit];
  }

  // ---------------------------------------------------------------- 에러: [찾을 말, 왜, [할 일]]
  // 예외 종류와 메시지, "Caused by" 줄을 합친 글에서 위에서부터 찾는다. 구체적인 것이 먼저 온다
  const ERRORS = [
    [/Invalid bound statement/i, 'MyBatis could not find the SQL for this mapper method.',
      ['Check that the XML namespace is the full name of the mapper interface and that the id is the method name.', 'Check that the XML is in the build output and matches mybatis.mapper-locations.']],
    [/Parameter '.*' not found|no getter for property/i, 'The mapper XML uses a parameter name that was not passed.',
      ['Add @Param("name") when the mapper method has two or more parameters.', 'Compare the #{…} names with the field names, including upper and lower case.']],
    [/TooManyResultsException|IncorrectResultSize|NonUniqueResult/i, 'A query that should return one row returned several.',
      ['Check that the WHERE clause covers the whole key, and look for duplicate data.', 'If several rows are normal, return a List.']],
    [/ORA-00942|Table .*(doesn't|not) (exist|found)|relation .* does not exist/i, 'The table is not there for this DB account.',
      ['Check the table name, the schema and the privileges or synonym.', 'Check that the app connects to the DB you expect (profile).']],
    [/ORA-00904|Unknown column|Column .* not found|column .* does not exist/i, 'The SQL uses a column that does not exist.',
      ['Compare the column name with the table. A migration may be missing in this DB.']],
    [/ORA-00001|DuplicateKey|unique constraint|Duplicate entry/i, 'A row with the same key is already there.',
      ['Look up the constraint in the message to see which columns collide.', 'Check for double clicks or repeated calls. If the row may exist, use MERGE or update it.']],
    [/ORA-01400|cannot be null|cannot insert NULL|not-null/i, 'A required column got NULL.',
      ['Find the column in the message and see where its value is lost: form name, DTO field or mapper XML.']],
    [/ORA-12899|Data too long|value too long|DataTruncation/i, 'The value is longer than the column.',
      ['Check the length before saving, or make the column longer. In Oracle, a Korean character takes 3 bytes in a BYTE column with AL32UTF8.']],
    [/ORA-0229[12]|foreign key/i, 'The parent row is missing, or child rows are still there.',
      ['Save the parent first, and delete the children first.']],
    [/ORA-00060|ORA-00054|Deadlock|Lock wait timeout|CannotAcquireLock|LockTimeout/i, 'Another transaction holds the rows.',
      ['Look for an uncommitted change in your DB tool. This is common in local development.', 'Update rows in the same order everywhere and keep transactions short.']],
    [/CannotGetJdbcConnection|Connection is not available|Cannot create PoolableConnection|pool (exhausted|error)|ORA-1254[15]|ORA-12514|ORA-01017|Communications link failure/i, 'The app could not get a DB connection.',
      ['Check the DB address, account and VPN.', 'If it only fails sometimes, connections are not returned or are held too long. Look for slow requests at the same time.']],
    [/BadSqlGrammar|SQLSyntaxError|SQL syntax|ORA-009\d\d/i, 'The DB could not read the SQL.',
      ['Open the SQL tab, copy the SQL with values and run it in your DB tool.', 'Check the dynamic parts: a comma at the end, an empty IN (), or a missing <where>.']],
    [/QueryTimeout|SQLTimeout|ORA-01013/i, 'The SQL ran longer than the timeout.', ['Look at the execution plan before raising the timeout.']],
    [/LazyInitialization/i, 'A lazy association was read after the transaction ended.',
      ['Load it in the query (JOIN FETCH or @EntityGraph), or convert to a DTO inside the service.']],
    [/UnexpectedRollback/i, 'An inner method failed and marked the transaction for rollback, but the outer one went on.',
      ['Find the first exception in the Logs tab. It was probably caught and ignored.', 'If the inner work may fail, give it its own transaction (REQUIRES_NEW).']],
    [/UnknownHost/i, 'The host name could not be found.', ['Check the address and profile, VPN and hosts file.']],
    [/(Socket|HttpConnect|Http|Read)Timeout|Read timed out|connect timed out/i, 'The other server did not answer in time.',
      ['Open the HTTP tab to see which call it was and how long it waited.', 'Check that the server is reachable from this PC, then review the timeout.']],
    [/ConnectException|Connection refused/i, 'Nothing answers at that address and port.', ['Start that server, or point the local profile to one that is running.']],
    [/HttpClientError|HttpServerError|FeignException|WebClientResponse|RestClientResponse/i, 'The server you called returned an error.',
      ['Open the HTTP tab for the address and status. 4xx: check your request and token. 5xx: check that server.']],
    [/HttpMessageNotReadable|MismatchedInput|JsonParse|InvalidFormat/i, 'The request body does not fit the DTO.',
      ['Compare the JSON with the DTO: types, date format, and whether it is a list or a single object.']],
    [/HttpMessageNotWritable|InvalidDefinition|Infinite recursion/i, 'The response could not be turned into JSON.',
      ['Return a DTO instead of an entity. Two objects that point at each other never end.']],
    [/MissingServletRequest|MethodArgumentNotValid|BindException|ConstraintViolation|MethodArgumentTypeMismatch|MissingPathVariable/i, 'A request value is missing or has the wrong type.',
      ['The message names the field. Compare the name on the screen with @RequestParam or the DTO.']],
    [/RequestMethodNotSupported/i, 'The URL exists, but not for this method (GET, POST …).', ['Compare the call with @GetMapping or @PostMapping.']],
    [/MediaTypeNot(Supported|Acceptable)/i, 'The Content-Type or Accept header does not fit the controller.', ['Send JSON with Content-Type: application/json, or remove @RequestBody for a form.']],
    [/JasperException|JspException|TemplateInput|ELException|PropertyNotFound/i, 'The page failed while it was rendered.',
      ['The message has the file and line. Check that the controller puts the value in the model and that the names match.']],
    [/NoClassDefFound|ClassNotFound|NoSuchMethodError|AbstractMethodError|IncompatibleClassChange/i, 'Library versions do not fit together.',
      ['Look for two versions of the same library in the dependency tree.', 'Rebuild from clean. Old class files may be left over.']],
    [/StackOverflow/i, 'A method keeps calling itself.', ['Look for the lines that repeat in the stack trace. toString, equals and JSON of objects that point at each other are common causes.']],
    [/OutOfMemory/i, 'The JVM ran out of memory.', ['Look for a query or file that is read into memory at once, and read it in pages.']],
    [/NumberFormat|DateTimeParse|ParseException/i, 'The text could not be turned into a number or date.', ['Check for an empty value, commas or a different format before converting.']],
    [/ClassCast/i, 'The object is not the type the code expects.',
      ['With MyBatis, a Map result often holds BigDecimal, not Integer or String. Use resultType with a DTO or convert it.']],
    [/NullPointer/i, 'A value was null where the code used it.',
      ['Open the line below. From Java 14, the message also says which variable was null.', 'See where the value comes from: an empty query result, a missing parameter or a session that ended.']],
    [/IndexOutOfBounds|NoSuchElement/i, 'The code read an item that is not there.', ['Check for an empty list before get(0) or Optional.get().']],
  ];
  const STATUS = {
    400: ['The server rejected the request as invalid.', ['Compare the parameter names and types with the controller. The Logs tab may name the field.']],
    401: ['Login is required.', ['Check that the session or token is sent. A restart may have ended the session.']],
    403: ['Access was denied.', ['Check the role of this account. With Spring Security, a POST without a CSRF token also returns 403.']],
    404: ['Nothing is mapped to this URL.', ['Check for a typo, the context path and the class-level @RequestMapping.', 'Check that the controller is inside the component scan.']],
    405: ['The URL exists, but not for this method (GET, POST …).', ['Compare the call with @GetMapping or @PostMapping.']],
  };

  function errorGuide(r, d) {
    const err = d.err || {};
    const caused = (err.stack || '').split('\n').filter((l) => /^\s*Caused by:/.test(l)).join('\n');
    const all = [err.type, err.msg, r.x, caused].filter(Boolean).join('\n');
    const hit = all && ERRORS.find(([re]) => re.test(all));
    if (hit) return { why: [hit[1]], steps: hit[2].map((s) => [s]) };
    if (!all && STATUS[r.s]) return { why: [STATUS[r.s][0]], steps: STATUS[r.s][1].map((s) => [s]) };
    if (!all) return { why: ['The response status is an error, but no exception reached the server.'], steps: [['Look at the Logs tab and at where the code sets this status.']] };
    return { why: ['The application threw this exception.'], steps: [['Read the message, then open the line below.'], ['The Logs tab shows what happened just before.']] };
  }

  /**
   * 그 요청의 문제 하나에 대한 가이드: { why, facts, steps }.
   * facts 는 근거: { t: 'sql'|'method'|'http'|'line', ... }. hot = 가장 오래 걸린 메서드 { c, m, ms }, line = 스택의 첫 앱 줄
   */
  function guide(kind, r, d, sqls, hot, line) {
    const facts = [], flow = d.flow || [], https = d.http || [];
    if (kind === 'err') {
      const g = errorGuide(r, d);
      const bad = sqls.find((s) => s.x);
      if (line) facts.push(Object.assign({ t: 'line' }, line));
      if (bad) facts.push({ t: 'sql', s: bad });
      return Object.assign(g, { facts });
    }
    if (kind === 'n1') {
      const m = new Map();
      for (const s of sqls) { const g = m.get(s.q) || []; g.push(s); m.set(s.q, g); }
      const runs = [...m.values()].sort((a, b) => b.length - a.length)[0] || [];
      const s = runs[0];
      if (!s || runs.length < REPEAT) return { why: ['The same SQL ran {n} times in one request.', { n: r.n1 }], facts, steps: [['Read the rows with one SQL instead of one by one.']] };
      facts.push({ t: 'sql', s, n: runs.length, ms: runs.reduce((a, x) => a + x.ms, 0) });
      const loop = loopMethod(flow, runs);
      if (loop) facts.push({ t: 'method', label: 'Probably loops here', c: loop.c, m: loop.m, ms: loop.ms });
      const steps = [];
      if (isWrite(s.q)) {
        steps.push(['Send the rows together: a multi-row INSERT with <foreach>, ExecutorType.BATCH in MyBatis, or batchUpdate in JdbcTemplate.']);
        if (isJpa(s.q)) steps.push(['With JPA, set hibernate.jdbc.batch_size. IDENTITY keys turn batching off for INSERT.']);
      } else if (s.mid) {
        steps.push(['If the loop is in Java: collect the keys first and read them once with WHERE id IN (<foreach …>), then put them in a Map.']);
        steps.push(['If the resultMap has <collection select="…"> or <association select="…">: change it to a JOIN with a nested resultMap.']);
      } else if (isJpa(s.q)) {
        steps.push(['Load the association in the first query: JOIN FETCH or @EntityGraph.']);
        steps.push(['When you page a collection, use default_batch_fetch_size (for example 100) instead of a fetch join.']);
      } else {
        steps.push(['Collect the keys first and read them once with WHERE id IN (…), or JOIN them in the first SQL.']);
      }
      if (!isWrite(s.q)) steps.push(['For codes and settings that rarely change, cache them (@Cacheable).']);
      return { why: ['The same SQL ran {n} times in one request. The more data there is, the slower it gets.', { n: runs.length }], facts, steps };
    }
    if (kind === 'many') {
      return { why: ['One request runs {n} SQL statements.', { n: r.sc }], facts, steps: [['Look at the By SQL list for statements that could be one JOIN.'], ['Read shared codes and settings once and cache them.']] };
    }
    if (kind === 'sql') {
      const s = [...sqls].sort((a, b) => b.ms - a.ms)[0];
      const steps = [];
      if (s) { facts.push({ t: 'sql', s }); steps.push(...lintSql(s.q || '')); }
      steps.push(['Copy the SQL with values and look at the execution plan. A full table scan on a big table needs an index on the WHERE and JOIN columns.']);
      steps.push(['If it is fast in your DB tool, it may have waited for a lock or for other work in the DB.']);
      return { why: ['SQL took {p}% of the time.', { p: Math.min(100, Math.round((r.st / r.ms) * 100)) }], facts, steps };
    }
    if (kind === 'http') {
      const h = [...https].sort((a, b) => b.ms - a.ms)[0], steps = [];
      if (h) facts.push({ t: 'http', h });
      const urls = new Map();
      https.forEach((x) => { const u = x.m + ' ' + x.u.split('?')[0].replace(/\d+/g, '#'); urls.set(u, (urls.get(u) || 0) + 1); });
      const same = Math.max(0, ...urls.values());
      if (same >= 3) steps.push(['The same API was called {n} times. Ask for them in one call, or remember the result inside the request.', { n: same }]);
      else if (https.length >= 2) steps.push(['The calls may run one after another. If they do not need each other, run them together with CompletableFuture.']);
      steps.push(['If the answer rarely changes, cache it for a short time.']);
      steps.push(['Set connect and read timeouts, so that a slow server does not hold your threads.']);
      steps.push(['If the user does not need the result, do it after the response (@Async or a message queue).']);
      return { why: ['Waiting for other servers took {p}% of the time.', { p: Math.min(100, Math.round(((r.ht || 0) / r.ms) * 100)) }], facts, steps };
    }
    // code
    const steps = [];
    if (hot && hot.ms >= r.ms * 0.2) {
      facts.push({ t: 'method', label: 'Slowest method', c: hot.c, m: hot.m, ms: hot.ms });
      steps.push(['Open the method and look for a loop over a lot of data, a sleep, a lock, or file work.']);
    } else {
      steps.push(['No single traced method explains it. Add the package in Settings > Tools > BackendLab APM to see inside it.']);
    }
    if (r.sc) steps.push(['Reading many rows from a result counts as app code. If a query returns a lot, page it or select fewer columns.']);
    steps.push(['If only the first call is slow, it may be warm-up: class loading, JSP compile or a cache being filled.']);
    return { why: ['The app code itself took the time, not SQL or other servers.'], facts, steps };
  }

  return { kinds, weight, guide, lintSql, SLOW_MS };
})();
