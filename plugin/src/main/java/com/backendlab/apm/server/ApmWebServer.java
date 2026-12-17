package com.backendlab.apm.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
    private final HttpServer server;
    private final ExecutorService executor;
    private final int port;
    private volatile boolean stopped;

    private ApmWebServer(WasDirs dirs, HttpServer server, ExecutorService executor) {
        this.dirs = dirs;
        this.server = server;
        this.executor = executor;
        this.port = server.getAddress().getPort();
    }

    /** @throws java.net.BindException 포트가 사용 중이면 */
    public static ApmWebServer start(int port, Path root) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        AtomicInteger n = new AtomicInteger();
        ExecutorService ex = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "backendlab-apm-http-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        ApmWebServer s = new ApmWebServer(new WasDirs(root), server, ex);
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
            if (!"GET".equals(ex.getRequestMethod())) {
                send(ex, 405, "text/plain", "Method not allowed");
                return;
            }
            String path = ex.getRequestURI().getPath();
            switch (path) {
                case "/api/was" -> send(ex, 200, "application/json; charset=utf-8", wasJson(dirs.list()));
                case "/api/stream" -> stream(ex, query(ex));
                case "/api/request" -> request(ex, query(ex));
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

    /** 요청 하나의 상세. 기록 시각의 날짜 파일(과 다음 날)에서 찾는다. */
    private void request(HttpExchange ex, Map<String, String> q) throws IOException {
        Optional<Path> dir = dirs.resolve(q.get("was"));
        String id = q.get("id");
        long ts = parseLong(q.get("ts"));
        if (dir.isEmpty() || id == null || !REQ_ID.matcher(id).matches() || ts <= 0) {
            send(ex, 404, "text/plain", "Not found");
            return;
        }
        String prefix = "{\"t\":\"req\",\"id\":\"" + id + "\"";
        LocalDate day = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate();
        for (LocalDate d : new LocalDate[]{day, day.plusDays(1)}) {
            Path f = dir.get().resolve(d + ".jsonl");
            if (!Files.isRegularFile(f)) continue;
            try (BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith(prefix)) {
                        send(ex, 200, "application/json; charset=utf-8", line);
                        return;
                    }
                }
            }
        }
        send(ex, 404, "text/plain", "Not found");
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

    private static void str(StringBuilder sb, String s) {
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
