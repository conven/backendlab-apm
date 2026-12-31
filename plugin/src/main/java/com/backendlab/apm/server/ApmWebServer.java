package com.backendlab.apm.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * 127.0.0.1 에만 바인딩하는 화면/데이터 서버. IntelliJ API 에 의존하지 않는다.
 */
public final class ApmWebServer {
    static final long POLL_MILLIS = 500;
    private static final long HEARTBEAT_MILLIS = 15_000;
    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8",
            "js", "text/javascript; charset=utf-8",
            "css", "text/css; charset=utf-8",
            "svg", "image/svg+xml");

    private final WasDirs dirs;
    private final Opener opener;
    private final HttpServer server;
    private final ExecutorService executor;
    private final int port;
    private volatile boolean stopped;

    private ApmWebServer(WasDirs dirs, Opener opener, HttpServer server, ExecutorService executor) {
        this.dirs = dirs;
        this.opener = opener;
        this.server = server;
        this.executor = executor;
        this.port = server.getAddress().getPort();
    }

    /** @throws java.net.BindException 포트가 사용 중이면 */
    public static ApmWebServer start(int port, Path root) throws IOException {
        return start(port, root, Opener.NONE);
    }

    /** @throws java.net.BindException 포트가 사용 중이면 */
    public static ApmWebServer start(int port, Path root, Opener opener) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        AtomicInteger n = new AtomicInteger();
        ExecutorService ex = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "backendlab-apm-http-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        ApmWebServer s = new ApmWebServer(new WasDirs(root), opener, server, ex);
        server.setExecutor(ex);
        server.createContext("/", s::handle);
        server.start();
        return s;
    }

    public int port() {
        return port;
    }

    public void stop() {
        stopped = true;
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            if (!hostAllowed(ex)) {
                send(ex, 403, "text/plain", "Forbidden host");
                return;
            }
            String path = ex.getRequestURI().getPath();
            if ("POST".equals(ex.getRequestMethod())) {
                if (!postAllowed(ex)) {
                    send(ex, 403, "text/plain", "Forbidden origin");
                    return;
                }
                Map<String, String> q = query(ex);
                switch (path) {
                    case "/api/open" -> open(ex, q);
                    case "/api/pin" -> pin(ex, q, true);
                    case "/api/unpin" -> pin(ex, q, false);
                    case "/api/excludes" -> saveExcludes(ex);
                    default -> send(ex, 404, "text/plain", "Not found");
                }
                return;
            }
            if (!"GET".equals(ex.getRequestMethod())) {
                send(ex, 405, "text/plain", "Method not allowed");
                return;
            }
            switch (path) {
                case "/api/was" -> send(ex, 200, JSON, wasJson(dirs.list()));
                case "/api/config" -> send(ex, 200, JSON, "{\"lang\":\"" + ("ko".equals(opener.language()) ? "ko" : "en") + "\"}");
                case "/api/stream" -> stream(ex, query(ex));
                case "/api/request" -> request(ex, query(ex));
                case "/api/history" -> history(ex, query(ex));
                case "/api/previous" -> previous(ex, query(ex));
                case "/api/startups" -> startups(ex, query(ex));
                case "/api/pinned" -> pinned(ex, query(ex));
                case "/api/same" -> same(ex, query(ex));
                case "/api/find" -> find(ex, query(ex));
                case "/api/sqls" -> sqls(ex, query(ex));
                case "/api/logs" -> logs(ex, query(ex));
                case "/api/excludes" -> excludes(ex);
                default -> serveStatic(ex, path);
            }
        } catch (IOException e) {
            // 브라우저가 연결을 끊은 경우
        }
    }

    /** DNS 리바인딩 방지: Host 헤더가 루프백 이름일 때만 허용한다. */
    boolean hostAllowed(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        if (host == null) return false;
        host = host.toLowerCase(Locale.ROOT);
        return host.equals("127.0.0.1:" + port) || host.equals("localhost:" + port) || host.equals("[::1]:" + port);
    }

    /**
     * POST 는 같은 화면에서 온 것만 받는다. Origin 이 이 서버이고, 다른 사이트의 폼이 보낼 수 없는 헤더(X-APM)가 있어야 한다.
     * 그런 헤더가 붙은 교차 출처 요청은 브라우저가 사전 요청(OPTIONS)을 먼저 보내는데, 이 서버는 허용하지 않는다.
     */
    boolean postAllowed(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin == null || !"1".equals(ex.getRequestHeaders().getFirst("X-APM"))) return false;
        origin = origin.toLowerCase(Locale.ROOT);
        return origin.equals("http://127.0.0.1:" + port) || origin.equals("http://localhost:" + port)
                || origin.equals("http://[::1]:" + port);
    }

    private static final String JSON = "application/json; charset=utf-8";

    /** was=* 이면 모든 WAS 를 한 스트림으로 합친다 (브라우저 연결 수 제한 회피). */
    static final String ALL = "*";
    private static final long RESCAN_MILLIS = 5_000;

    private void stream(HttpExchange ex, Map<String, String> q) throws IOException {
        String was = q.get("was");
        boolean all = ALL.equals(was);
        Optional<Path> single = all ? Optional.empty() : dirs.resolve(was);
        if (!all && single.isEmpty()) {
            send(ex, 404, "text/plain", "Unknown WAS");
            return;
        }
        final long since = parseLong(q.get("since"));
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, 0);
        OutputStream out = ex.getResponseBody();
        // WAS id -> tailer. 전체 보기면 새로 생긴 WAS 폴더도 주기적으로 추가한다
        Map<String, JsonlTailer> tailers = new LinkedHashMap<>();
        single.ifPresent(d -> tailers.put(d.getFileName().toString(), new JsonlTailer(d, since)));
        long lastScan = 0;
        out.write("retry: 2000\n\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
        long lastWrite = System.currentTimeMillis();
        while (!stopped && !Thread.currentThread().isInterrupted()) {
            if (all && System.currentTimeMillis() - lastScan > RESCAN_MILLIS) {
                for (WasDirs.Was w : dirs.list()) {
                    if (!tailers.containsKey(w.id())) {
                        dirs.resolve(w.id()).ifPresent(d -> tailers.put(w.id(), new JsonlTailer(d, since)));
                    }
                }
                lastScan = System.currentTimeMillis();
            }
            List<String> lines = new ArrayList<>();
            for (Map.Entry<String, JsonlTailer> e : tailers.entrySet()) {
                String prefix = "{\"w\":\"" + e.getKey() + "\","; // id 는 [\p{L}\p{N}._-] 만 허용되어 이스케이프가 필요 없다
                for (String line : e.getValue().poll(since)) {
                    lines.add(prefix + summary(line).substring(1));
                }
            }
            if (!lines.isEmpty()) {
                for (int i = 0; i < lines.size(); i += 2000) {
                    StringBuilder sb = new StringBuilder("data: [");
                    List<String> part = lines.subList(i, Math.min(lines.size(), i + 2000));
                    sb.append(String.join(",", part)).append("]\n\n");
                    out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
                out.flush();
                lastWrite = System.currentTimeMillis();
            } else if (System.currentTimeMillis() - lastWrite > HEARTBEAT_MILLIS) {
                out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8)); // 끊긴 연결을 감지한다
                out.flush();
                lastWrite = System.currentTimeMillis();
            }
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** 목록용 요약: 마지막 필드인 상세("d") 를 뺀다. 문자열 안의 따옴표는 이스케이프되므로 ,"d":{ 는 구조에서만 나온다. */
    static String summary(String line) {
        int i = line.indexOf(",\"d\":{");
        return i > 0 ? line.substring(0, i) + "}" : line;
    }

    private static final Pattern REQ_ID = Pattern.compile("\\d{1,10}-\\d{1,19}");

    /** 요청 하나의 상세. 기록 시각의 날짜 파일(과 다음 날), 고정 파일에서 찾는다. */
    private void request(HttpExchange ex, Map<String, String> q) throws IOException {
        Optional<Path> dir = dirs.resolve(q.get("was"));
        String id = q.get("id");
        long ts = parseLong(q.get("ts"));
        if (dir.isEmpty() || id == null || !REQ_ID.matcher(id).matches() || ts <= 0) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        String line = History.find(dir.get(), id, ts);
        if (line == null) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        line = shown(line);
        send(ex, 200, JSON, History.pinned(dir.get(), id) ? withPin(line) : line);
    }

    /** SQL 바인드 값 배열: "p":["'a'",null,"1"] */
    private static final Pattern PARAMS = Pattern.compile(",\"p\":\\[(?:null|\"(?:[^\"\\\\]|\\\\.)*\"|,)*\\]");

    /** 상세를 화면에 보내기 전: 값 숨기기가 켜져 있으면 바인드 값을 빼고, 화면이 안내할 수 있게 표시한다 */
    String shown(String line) {
        if (!opener.hideValues()) return line;
        return hideValues(line);
    }

    static String hideValues(String line) {
        int d = line.indexOf(",\"d\":{");
        if (d < 0) return line;
        return line.substring(0, d) + ",\"d\":{\"hv\":1," + PARAMS.matcher(line.substring(d + 6)).replaceAll("");
    }

    private static String withPin(String line) {
        return "{\"pin\":1," + line.substring(1);
    }

    static final int HISTORY_MAX = 200_000;

    /** 기간 조회: {"starts":[...],"truncated":bool,"items":[요약...]}. items 는 시간순이 아닐 수 있다(WAS 여러 개). */
    private void history(HttpExchange ex, Map<String, String> q) throws IOException {
        long from = parseLong(q.get("from")), to = parseLong(q.get("to"));
        List<Path> targets = targets(q.get("was"));
        if (targets == null || from <= 0 || to < from || to - from > 32L * 24 * 3600 * 1000) {
            send(ex, 400, "text/plain", "Bad request");
            return;
        }
        List<String> items = new ArrayList<>();
        List<String> starts = new ArrayList<>();
        boolean[] truncated = {false};
        for (Path d : targets) {
            String prefix = "{\"w\":\"" + d.getFileName() + "\",";
            History.range(d, from, to, line -> {
                if (items.size() >= HISTORY_MAX) {
                    truncated[0] = true;
                    return;
                }
                items.add(prefix + summary(line).substring(1));
            }, line -> starts.add(prefix + line.substring(1)));
        }
        ex.getResponseHeaders().set("Content-Type", JSON);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, 0);
        try (Writer w = new BufferedWriter(new OutputStreamWriter(ex.getResponseBody(), StandardCharsets.UTF_8), 1 << 16)) {
            w.write("{\"starts\":[" + String.join(",", starts) + "],\"truncated\":" + truncated[0] + ",\"items\":[");
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) w.write(',');
                w.write(items.get(i));
            }
            w.write("]}");
        }
    }

    /** was=* 이면 모든 WAS 폴더, 아니면 그 하나. 모르는 이름이면 null. */
    private List<Path> targets(String was) {
        if (ALL.equals(was)) {
            List<Path> out = new ArrayList<>();
            for (WasDirs.Was w : dirs.list()) dirs.resolve(w.id()).ifPresent(out::add);
            return out;
        }
        return dirs.resolve(was).map(List::of).orElse(null);
    }

    static final int FIND_MAX = 50_000;

    /** SQL 문·mapper ID 로 찾기: 기간 안에서 상세의 SQL 에 q 가 들어 있는 요청 ID. {"ids":["WAS id/요청 id",...],"truncated":bool} */
    private void find(HttpExchange ex, Map<String, String> q) throws IOException {
        long from = parseLong(q.get("from")), to = parseLong(q.get("to"));
        List<Path> targets = targets(q.get("was"));
        String needle = q.get("q") == null ? "" : History.norm(q.get("q"));
        if (targets == null || from <= 0 || to < from || to - from > 32L * 24 * 3600 * 1000
                || needle.length() < 2 || needle.length() > 200 || needle.chars().anyMatch(Character::isISOControl)) {
            send(ex, 400, "text/plain", "Bad request");
            return;
        }
        List<String> ids = new ArrayList<>();
        boolean[] truncated = {false};
        for (Path d : targets) {
            String w = d.getFileName().toString();
            History.range(d, from, to, line -> {
                if (ids.size() >= FIND_MAX) {
                    truncated[0] = true;
                    return;
                }
                String id = History.id(line);
                if (id != null && REQ_ID.matcher(id).matches() && History.sqlMatches(line, needle)) ids.add("\"" + w + "/" + id + "\"");
            }, line -> { });
        }
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(ex, 200, JSON, "{\"truncated\":" + truncated[0] + ",\"ids\":[" + String.join(",", ids) + "]}");
    }

    private static final Pattern LOG_LEVELS = Pattern.compile("[0-3]{0,4}");

    /** 로그 검색. lv 는 보일 레벨 번호를 붙여 쓴 것(01 = 에러와 경고), 없으면 전부. */
    private void logs(HttpExchange ex, Map<String, String> q) throws IOException {
        long from = parseLong(q.get("from")), to = parseLong(q.get("to"));
        List<Path> targets = targets(q.get("was"));
        String text = q.getOrDefault("q", ""), lv = q.getOrDefault("lv", "");
        if (targets == null || from <= 0 || to < from || to - from > 32L * 24 * 3600 * 1000
                || text.length() > 200 || !LOG_LEVELS.matcher(lv).matches()) {
            send(ex, 400, "text/plain", "Bad request");
            return;
        }
        LogSearch search = new LogSearch(text, lv.chars().map(c -> c - '0').boxed().toList());
        for (Path d : targets) search.scan(d, from, to);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(ex, 200, JSON, search.json());
    }

    static final int SQLS_MAX = 300_000;

    /** SQL 문장별 모아보기 재료: 기간 안 요청마다 SQL 문장별 횟수·합·최대·에러. 묶기와 정렬은 화면이 고른 요청으로 한다.
     *  {"truncated":bool,"sqls":[{"q":..,"mid":..}],"rows":[["WAS id/요청 id",문장 번호,횟수,합 ms,최대 ms,에러 수],...]} */
    private void sqls(HttpExchange ex, Map<String, String> q) throws IOException {
        long from = parseLong(q.get("from")), to = parseLong(q.get("to"));
        List<Path> targets = targets(q.get("was"));
        if (targets == null || from <= 0 || to < from || to - from > 32L * 24 * 3600 * 1000) {
            send(ex, 400, "text/plain", "Bad request");
            return;
        }
        Map<String, Integer> index = new LinkedHashMap<>();
        List<String> mids = new ArrayList<>();
        Map<String, String> resources = new HashMap<>(); // mapper ID -> XML 경로 (상세의 "res")
        StringBuilder rows = new StringBuilder();
        int[] count = {0};
        boolean[] truncated = {false};
        for (Path d : targets) {
            String w = d.getFileName().toString();
            History.range(d, from, to, line -> {
                if (truncated[0] || !line.contains("\"sql\":[{")) return;
                String id = History.id(line);
                if (id == null || !REQ_ID.matcher(id).matches()) return;
                List<?> list;
                try {
                    Object o = MiniJson.parse(line);
                    Object dd = o instanceof Map<?, ?> m ? m.get("d") : null;
                    Object sq = dd instanceof Map<?, ?> m2 ? m2.get("sql") : null;
                    if (!(sq instanceof List<?> l)) return;
                    list = l;
                    if (((Map<?, ?>) dd).get("res") instanceof Map<?, ?> res) {
                        res.forEach((k, v) -> {
                            if (k instanceof String ks && v instanceof String vs && resources.size() < 10_000) resources.putIfAbsent(ks, vs);
                        });
                    }
                } catch (RuntimeException e) {
                    return; // 깨진 줄은 건너뛴다
                }
                Map<Integer, double[]> per = new LinkedHashMap<>(); // 문장 번호 -> 횟수, 합, 최대, 에러
                for (Object e : list) {
                    if (!(e instanceof Map<?, ?> m)) continue;
                    Object text = m.get("q");
                    if (text == null && m.get("qr") instanceof Double r && r >= 0 && r < list.size()
                            && list.get(r.intValue()) instanceof Map<?, ?> first) text = first.get("q");
                    if (!(text instanceof String t)) continue;
                    Integer k = index.get(t);
                    if (k == null) {
                        k = index.size();
                        index.put(t, k);
                        mids.add(m.get("mid") instanceof String mid ? mid : null);
                    } else if (mids.get(k) == null && m.get("mid") instanceof String mid) {
                        mids.set(k, mid);
                    }
                    double ms = m.get("ms") instanceof Double v ? v : 0;
                    double[] a = per.computeIfAbsent(k, x -> new double[4]);
                    a[0]++;
                    a[1] += ms;
                    a[2] = Math.max(a[2], ms);
                    if (m.get("x") != null) a[3]++;
                }
                for (Map.Entry<Integer, double[]> e : per.entrySet()) {
                    if (count[0] >= SQLS_MAX) {
                        truncated[0] = true;
                        return;
                    }
                    double[] a = e.getValue();
                    if (count[0]++ > 0) rows.append(',');
                    rows.append("[\"").append(w).append('/').append(id).append("\",").append(e.getKey()).append(',')
                            .append((long) a[0]).append(',').append(ms2(a[1])).append(',').append(ms2(a[2])).append(',').append((long) a[3]).append(']');
                }
            }, line -> { });
        }
        StringBuilder sb = new StringBuilder("{\"truncated\":").append(truncated[0]).append(",\"sqls\":[");
        int n = 0;
        for (String t : index.keySet()) {
            if (n > 0) sb.append(',');
            sb.append("{\"q\":");
            str(sb, t);
            if (mids.get(n) != null) {
                sb.append(",\"mid\":");
                str(sb, mids.get(n));
                String res = resources.get(mids.get(n));
                if (res != null && res.length() <= 1000) {
                    sb.append(",\"res\":");
                    str(sb, res);
                }
            }
            sb.append('}');
            n++;
        }
        sb.append("],\"rows\":[").append(rows).append("]}");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(ex, 200, JSON, sb.toString());
    }

    private static String ms2(double v) {
        return String.valueOf(Math.round(v * 100) / 100.0);
    }

    /** 같은 URL 의 직전 요청(run=1 이면 재시작 전 실행의 마지막 요청) 전체 줄. */
    private void previous(HttpExchange ex, Map<String, String> q) throws IOException {
        Optional<Path> dir = dirs.resolve(q.get("was"));
        String id = q.get("id");
        long ts = parseLong(q.get("ts"));
        if (dir.isEmpty() || id == null || !REQ_ID.matcher(id).matches() || ts <= 0) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        String target = History.find(dir.get(), id, ts);
        String prev = target == null ? null : History.previous(dir.get(), target, "1".equals(q.get("run")));
        if (prev == null) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        String shownPrev = shown(prev);
        send(ex, 200, JSON, History.pinned(dir.get(), History.id(prev)) ? withPin(shownPrev) : shownPrev);
    }

    static final int SAME_MAX = 2000;
    private static final Pattern PIDS = Pattern.compile("\\d{1,10}(,\\d{1,10}){0,9}");

    /** 같은 메서드+URL 요청 요약(실행 pid 지정). 화면이 실행별 중앙값·평균을 계산한다. */
    private void same(HttpExchange ex, Map<String, String> q) throws IOException {
        Optional<Path> dir = dirs.resolve(q.get("was"));
        String id = q.get("id"), pids = q.get("pids");
        long ts = parseLong(q.get("ts"));
        if (dir.isEmpty() || id == null || !REQ_ID.matcher(id).matches() || ts <= 0 || pids == null || !PIDS.matcher(pids).matches()) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        String target = History.find(dir.get(), id, ts);
        if (target == null) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        List<String> out = new ArrayList<>();
        for (String line : History.sameRequests(dir.get(), target, new java.util.HashSet<>(List.of(pids.split(","))), SAME_MAX)) {
            out.add(summary(line));
        }
        send(ex, 200, JSON, "[" + String.join(",", out) + "]");
    }

    private record StartupCache(long modified, long size, List<String> summaries) {
    }

    private final Map<Path, StartupCache> startupCache = new java.util.concurrent.ConcurrentHashMap<>();

    /** 앱 기동 기록 요약. 화면이 주기적으로 물으므로 파일이 바뀌었을 때만 다시 읽는다 */
    private void startups(HttpExchange ex, Map<String, String> q) throws IOException {
        List<Path> targets = targets(q.get("was"));
        if (targets == null) {
            send(ex, 404, "text/plain", "Unknown WAS");
            return;
        }
        List<String> out = new ArrayList<>();
        for (Path d : targets) {
            Path f = d.resolve(History.STARTUP);
            if (!Files.isRegularFile(f)) continue;
            long modified = Files.getLastModifiedTime(f).toMillis(), size = Files.size(f);
            StartupCache c = startupCache.get(f);
            if (c == null || c.modified != modified || c.size != size) {
                String prefix = "{\"w\":\"" + d.getFileName() + "\",";
                List<String> list = new ArrayList<>();
                for (String line : History.startupLines(d)) list.add(prefix + summary(line).substring(1));
                c = new StartupCache(modified, size, list);
                startupCache.put(f, c);
            }
            out.addAll(c.summaries);
        }
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(ex, 200, JSON, "[" + String.join(",", out) + "]");
    }

    private void pinned(HttpExchange ex, Map<String, String> q) throws IOException {
        List<Path> targets = targets(q.get("was"));
        if (targets == null) {
            send(ex, 404, "text/plain", "Unknown WAS");
            return;
        }
        List<String> out = new ArrayList<>();
        for (Path d : targets) {
            String prefix = "{\"w\":\"" + d.getFileName() + "\",";
            for (String line : History.pinnedLines(d)) out.add(prefix + summary(line).substring(1));
        }
        send(ex, 200, JSON, "[" + String.join(",", out) + "]");
    }

    private void pin(HttpExchange ex, Map<String, String> q, boolean on) throws IOException {
        Optional<Path> dir = dirs.resolve(q.get("was"));
        String id = q.get("id");
        long ts = parseLong(q.get("ts"));
        if (dir.isEmpty() || id == null || !REQ_ID.matcher(id).matches()) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        if (on) {
            if (ts <= 0 || !History.pin(dir.get(), id, ts)) {
                send(ex, 404, "text/plain", "Not found");
                return;
            }
        } else {
            History.unpin(dir.get(), id);
        }
        send(ex, 200, JSON, "{\"ok\":true}");
    }

    // ---------------------------------------------------------------- 제외한 URL (화면의 URL 필터)

    static final String EXCLUDES_FILE = "excludes.txt";
    static final int EXCLUDES_MAX = 500;
    static final int EXCLUDE_LEN = 300;

    /** 제외한 URL 목록: 브라우저와 IDE 도구 창이 같이 쓰도록 기록 폴더에 한 줄에 하나씩 둔다 */
    private void excludes(HttpExchange ex) throws IOException {
        List<String> out = new ArrayList<>();
        for (String e : readExcludes()) out.add(quote(e));
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(ex, 200, JSON, "[" + String.join(",", out) + "]");
    }

    List<String> readExcludes() {
        Path f = dirs.root().resolve(EXCLUDES_FILE);
        List<String> out = new ArrayList<>();
        try {
            if (!Files.isRegularFile(f)) return out;
            for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                if (validExclude(l) && out.size() < EXCLUDES_MAX && !out.contains(l)) out.add(l);
            }
        } catch (IOException e) {
            // 못 읽으면 제외 없이 보인다
        }
        return out;
    }

    /** 본문: 한 줄에 하나. 통째로 바꾼다 */
    private void saveExcludes(HttpExchange ex) throws IOException {
        byte[] body = ex.getRequestBody().readNBytes(EXCLUDES_MAX * (EXCLUDE_LEN + 1) + 1);
        if (body.length > EXCLUDES_MAX * (EXCLUDE_LEN + 1)) {
            send(ex, 413, "text/plain", "Too large");
            return;
        }
        List<String> list = new ArrayList<>();
        for (String l : new String(body, StandardCharsets.UTF_8).split("\n")) {
            if (l.isEmpty()) continue;
            if (!validExclude(l) || list.size() >= EXCLUDES_MAX) {
                send(ex, 400, "text/plain", "Bad request");
                return;
            }
            if (!list.contains(l)) list.add(l);
        }
        Path root = dirs.root();
        Files.createDirectories(root);
        Path tmp = root.resolve(EXCLUDES_FILE + ".tmp");
        Files.write(tmp, list, StandardCharsets.UTF_8);
        Files.move(tmp, root.resolve(EXCLUDES_FILE), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        send(ex, 200, JSON, "{\"ok\":true}");
    }

    /** JSON 문자열. 제어 문자는 validExclude 가 이미 막았다 */
    static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\');
            sb.append(c);
        }
        return sb.append('"').toString();
    }

    static boolean validExclude(String s) {
        return s != null && !s.isBlank() && s.length() <= EXCLUDE_LEN && s.chars().noneMatch(Character::isISOControl);
    }

    private static final Pattern MAPPER_ID = Pattern.compile("[\\p{L}\\p{N}_$.-]{1,300}");
    private static final Pattern TYPE = Pattern.compile("[\\p{L}\\p{N}_$.]{1,300}");
    private static final Pattern METHOD = Pattern.compile("[\\p{L}\\p{N}_$<>]{1,200}");
    private static final Pattern LINE = Pattern.compile("[1-9][0-9]{0,6}");

    /** IDE 에서 열기. 열지 못하면 404 (화면에서 안내). */
    private void open(HttpExchange ex, Map<String, String> q) throws IOException {
        boolean ok;
        String kind = q.get("kind");
        if ("mapper".equals(kind) && valid(MAPPER_ID, q.get("id"))) {
            String res = q.get("res");
            ok = opener.openMapper(q.get("id"), res == null || res.length() > 1000 ? null : res);
        } else if ("method".equals(kind) && valid(TYPE, q.get("c")) && valid(METHOD, q.get("m"))) {
            ok = opener.openMethod(q.get("c"), q.get("m"));
        } else if ("line".equals(kind) && valid(TYPE, q.get("c")) && valid(METHOD, q.get("m")) && valid(LINE, q.get("line"))) {
            ok = opener.openLine(q.get("c"), q.get("m"), Integer.parseInt(q.get("line")));
        } else {
            send(ex, 400, "text/plain", "Bad request");
            return;
        }
        send(ex, ok ? 200 : 404, JSON, "{\"ok\":" + ok + "}");
    }

    private static boolean valid(Pattern p, String v) {
        return v != null && p.matcher(v).matches();
    }

    private void serveStatic(HttpExchange ex, String path) throws IOException {
        if (path.equals("/")) path = "/index.html";
        if (path.contains("..") || !path.matches("/[a-zA-Z0-9_./-]+")) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        try (InputStream in = ApmWebServer.class.getResourceAsStream("/web" + path)) {
            if (in == null) {
                send(ex, 404, "text/plain", "Not found");
                return;
            }
            String ext = path.substring(path.lastIndexOf('.') + 1);
            byte[] body = in.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", TYPES.getOrDefault(ext, "application/octet-stream"));
            ex.getResponseHeaders().set("Cache-Control", "no-cache");
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'self'; style-src 'self'; script-src 'self'; connect-src 'self'; img-src 'self' data:");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
        }
    }

    static String wasJson(List<WasDirs.Was> list) {
        StringBuilder sb = new StringBuilder("[");
        for (WasDirs.Was w : list) {
            if (sb.length() > 1) sb.append(',');
            sb.append("{\"id\":");
            str(sb, w.id());
            sb.append(",\"name\":");
            str(sb, w.name());
            sb.append(",\"running\":").append(w.running())
                    .append(",\"pid\":").append(w.pid())
                    .append(",\"startedAt\":").append(w.startedAt())
                    .append(",\"lastModified\":").append(w.lastModified()).append('}');
        }
        return sb.append(']').toString();
    }

    static void str(StringBuilder sb, String s) {
        sb.append('"');
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        sb.append('"');
    }

    private static long parseLong(String v) {
        try {
            return v == null ? 0 : Long.parseLong(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> m = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) return m;
        for (String p : raw.split("&")) {
            int eq = p.indexOf('=');
            if (eq > 0) {
                m.put(URLDecoder.decode(p.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(p.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(code, b.length);
        ex.getResponseBody().write(b);
    }

    /** 개발용: IDE 없이 서버만 띄운다. java ... ApmWebServer [port] */
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 7070;
        ApmWebServer s = start(port, WasDirs.defaultRoot());
        System.out.println("BackendLab APM: http://localhost:" + s.port());
        Thread.currentThread().join();
    }
}
