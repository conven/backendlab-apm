package com.backendlab.apm.server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.BindException;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class ApmWebServerTest {
    @TempDir
    Path root;
    ApmWebServer server;

    @BeforeEach
    void start() throws Exception {
        server = ApmWebServer.start(0, root);
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void servesIndexAndWasList() throws Exception {
        Path was = Files.createDirectories(root.resolve("my-tomcat"));
        Files.writeString(was.resolve("process.json"),
                "{\"name\":\"my-tomcat\",\"pid\":" + ProcessHandle.current().pid() + ",\"startedAt\":"
                        + ProcessHandle.current().info().startInstant().get().toEpochMilli() + "}\n");
        assertTrue(get("/", "localhost").contains("BackendLab"));
        assertTrue(get("/?theme=dark", "localhost").contains("BackendLab")); // 도구 창은 테마를 쿼리로 넘긴다
        String icon = get("/favicon.svg", "localhost");
        assertTrue(icon.contains("image/svg+xml") && icon.contains("<svg"), icon);
        String json = get("/api/was", "127.0.0.1");
        assertTrue(json.contains("\"id\":\"my-tomcat\"") && json.contains("\"running\":true"), json);
    }

    @Test
    void rejectsForeignHostHeader() throws Exception {
        try (Socket s = new Socket("127.0.0.1", server.port())) {
            s.getOutputStream().write("GET /api/was HTTP/1.1\r\nHost: evil.example:7070\r\n\r\n".getBytes());
            String status = new BufferedReader(new InputStreamReader(s.getInputStream())).readLine();
            assertTrue(status.contains("403"), status);
        }
    }

    @Test
    void rejectsPathTraversal() throws Exception {
        HttpURLConnection c = open("/api/stream?was=..%2F..%2Fetc");
        assertEquals(404, c.getResponseCode());
    }

    @Test
    void portInUseThrowsBindException() {
        assertThrows(BindException.class, () -> ApmWebServer.start(server.port(), root));
    }

    @Test
    void streamSendsOnlyCompleteLinesWithinOneSecond() throws Exception {
        Path was = Files.createDirectories(root.resolve("w"));
        Path file = was.resolve(LocalDate.now() + ".jsonl");
        long now = System.currentTimeMillis();
        Files.writeString(file, "{\"t\":\"start\",\"ts\":" + now + "}\n"
                + "{\"t\":\"req\",\"id\":\"1-1\",\"ts\":" + (now - 600_000) + ",\"ms\":1}\n" // since 이전
                + "{\"t\":\"req\",\"id\":\"1-2\",\"ts\":" + now + ",\"ms\":2}\n"
                + "{\"t\":\"req\",\"id\":\"1-3\",\"ts\":" + now); // 쓰는 중인 줄
        HttpURLConnection c = open("/api/stream?was=w&since=" + (now - 60_000));
        c.setReadTimeout(5000);
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
        String data = nextData(r);
        assertTrue(data.contains("\"1-2\"") && !data.contains("\"1-1\"") && !data.contains("\"1-3\""), data);

        long t0 = System.currentTimeMillis();
        Files.writeString(file, ",\"ms\":3}\n", StandardOpenOption.APPEND); // 줄 완성
        data = nextData(r);
        assertTrue(data.contains("\"1-3\""), data);
        assertTrue(System.currentTimeMillis() - t0 < 1000, "should arrive within 1s");
        c.disconnect();
    }

    @Test
    void allStreamMergesWasAndTagsEachLine() throws Exception {
        long now = System.currentTimeMillis();
        for (String w : new String[]{"a", "b"}) {
            Path d = Files.createDirectories(root.resolve(w));
            Files.writeString(d.resolve(LocalDate.now() + ".jsonl"),
                    "{\"t\":\"req\",\"id\":\"" + w + "-1\",\"ts\":" + now + ",\"ms\":1}\n");
        }
        HttpURLConnection c = open("/api/stream?was=*&since=" + (now - 1000));
        c.setReadTimeout(8000);
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
        String data = nextData(r);
        assertTrue(data.contains("{\"w\":\"a\",\"t\":\"req\",\"id\":\"a-1\"") && data.contains("{\"w\":\"b\","), data);

        // 스트림 도중 새로 생긴 WAS 도 붙는다
        Path d = Files.createDirectories(root.resolve("c"));
        Files.writeString(d.resolve(LocalDate.now() + ".jsonl"),
                "{\"t\":\"req\",\"id\":\"c-1\",\"ts\":" + System.currentTimeMillis() + ",\"ms\":1}\n");
        data = nextData(r);
        assertTrue(data.contains("\"w\":\"c\""), data);
        c.disconnect();
    }

    @Test
    void streamSendsSummaryAndRequestApiSendsDetail() throws Exception {
        Path d = Files.createDirectories(root.resolve("w2"));
        long now = System.currentTimeMillis();
        String line = "{\"t\":\"req\",\"id\":\"7-42\",\"ts\":" + now + ",\"ms\":1,\"u\":\"/a,\\\"d\\\":{x\",\"sc\":1"
                + ",\"d\":{\"sql\":[{\"q\":\"SELECT 1\"}],\"log\":[]}}";
        Files.writeString(d.resolve(LocalDate.now() + ".jsonl"), "{\"t\":\"req\",\"id\":\"7-4\",\"ts\":" + now + "}\n" + line + "\n");

        HttpURLConnection c = open("/api/stream?was=w2&since=" + (now - 1000));
        c.setReadTimeout(5000);
        String data = nextData(new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8)));
        c.disconnect();
        assertTrue(data.contains("\"u\":\"/a,\\\"d\\\":{x\",\"sc\":1}") && !data.contains("SELECT 1"), data);

        String detail = get("/api/request?was=w2&id=7-42&ts=" + now, "localhost");
        assertTrue(detail.contains("200 OK") && detail.endsWith(line), detail);
        assertTrue(get("/api/request?was=w2&id=7-43&ts=" + now, "localhost").contains("404"));
        assertTrue(get("/api/request?was=w2&id=../x&ts=" + now, "localhost").contains("404"));
    }

    private static String req(String id, long ts, String m, String u, String extra) {
        return "{\"t\":\"req\",\"id\":\"" + id + "\",\"ts\":" + ts + ",\"ms\":5,\"m\":\"" + m + "\",\"u\":\"" + u + "\",\"s\":200"
                + extra + ",\"d\":{\"sql\":[{\"q\":\"SELECT " + id + "\"}],\"log\":[]}}";
    }

    @Test
    void findMatchesSqlTextAndMapperIdOnly() throws Exception {
        Path d = Files.createDirectories(root.resolve("f"));
        long t = System.currentTimeMillis() - 60_000;
        String head = "{\"t\":\"req\",\"id\":\"ID\",\"ts\":" + t + ",\"ms\":5,\"m\":\"GET\",\"s\":200,";
        Files.writeString(d.resolve(History.day(t) + ".jsonl"),
                head.replace("ID", "1-1") + "\"u\":\"/a\",\"d\":{\"sql\":[{\"q\":\"SELECT id\\n  FROM   item WHERE note = \\\"x\\\"\"}],\"log\":[]}}\n"
                        + head.replace("ID", "1-2") + "\"u\":\"/b\",\"d\":{\"sql\":[{\"q\":\"SELECT 1\",\"mid\":\"shop.OrderMapper.findAll\"}],\"log\":[]}}\n"
                        + head.replace("ID", "1-3") + "\"u\":\"/from-item\",\"q\":\"from item\",\"d\":{\"sql\":[],\"log\":[{\"msg\":\"from item\"}]}}\n");
        String range = "&from=" + (t - 1000) + "&to=" + (t + 1000);
        String a = body(get("/api/find?was=f" + range + "&q=from%20%20ITEM", "localhost"));
        assertTrue(a.contains("\"f/1-1\"") && !a.contains("1-2") && !a.contains("1-3"), a); // 공백·대소문자 무시, URL·쿼리스트링·로그는 대상 아님
        assertTrue(body(get("/api/find?was=f" + range + "&q=note%20%3D%20%22x%22", "localhost")).contains("f/1-1")); // 이스케이프된 따옴표
        String b = body(get("/api/find?was=*" + range + "&q=OrderMapper.find", "localhost"));
        assertTrue(b.contains("\"f/1-2\"") && !b.contains("1-1"), b);
        assertTrue(get("/api/find?was=f" + range + "&q=x", "localhost").contains("400")); // 너무 짧다
        assertTrue(get("/api/find?was=nope" + range + "&q=item", "localhost").contains("400"));
    }

    @Test
    void logsAreSearchedByWordsPhraseAndLevel() throws Exception {
        Path d = Files.createDirectories(root.resolve("l"));
        long t = System.currentTimeMillis() - 60_000;
        String head = "{\"t\":\"req\",\"id\":\"ID\",\"ts\":" + t + ",\"ms\":50,\"m\":\"GET\",\"u\":\"/a\",\"s\":200,";
        Files.writeString(d.resolve(History.day(t) + ".jsonl"),
                head.replace("ID", "1-1") + "\"d\":{\"sql\":[{\"q\":\"x ,\\\"log\\\":[ saved\"}],\"log\":["
                        + "{\"o\":1.5,\"lv\":\"INFO\",\"lg\":\"shop.OrderService\",\"msg\":\"order  saved [\\\"42\\\"]\"},"
                        + "{\"o\":2,\"lv\":\"ERROR\",\"lg\":\"shop.PayClient\",\"msg\":\"pay failed\",\"x\":\"java.io.IOException: 시간 초과\"}]}}\n"
                        + head.replace("ID", "1-2") + "\"d\":{\"sql\":[],\"log\":[{\"o\":9,\"lv\":\"WARN\",\"lg\":\"shop.OrderService\",\"msg\":\"order not saved\"}]}}\n"
                        + head.replace("ID", "1-3") + "\"d\":{\"sql\":[],\"log\":[]}}\n");
        String url = "/api/logs?was=l&from=" + (t - 1000) + "&to=" + (t + 1000);
        String all = body(get(url, "localhost"));
        assertTrue(all.contains("\"counts\":{\"l/1-1\":[1,0,1,0],\"l/1-2\":[0,1,0,0]}"), all);
        assertTrue(all.indexOf("not saved") < all.indexOf("pay failed") && all.indexOf("pay failed") < all.indexOf("order  saved"), all); // 새 줄부터
        String words = body(get(url + "&q=SAVED%20orderservice", "localhost")); // 모두 포함, 로거 이름도, SQL 은 대상 아님
        assertTrue(words.contains("\"counts\":{\"l/1-1\":[0,0,1,0],\"l/1-2\":[0,1,0,0]}"), words);
        String phrase = body(get(url + "&q=%22order%20saved%22", "localhost"));
        assertTrue(phrase.contains("[\\\"42\\\"]") && !phrase.contains("not saved"), phrase);
        String not = body(get(url + "&q=order%20-not", "localhost"));
        assertTrue(not.contains("1-1") && !not.contains("1-2"), not);
        assertTrue(body(get(url + "&q=%EC%8B%9C%EA%B0%84", "localhost")).contains("pay failed")); // 예외 메시지, 한글
        String warn = body(get(url + "&lv=1", "localhost")); // 레벨을 골라도 줄 수는 전부 센다
        assertTrue(warn.contains("not saved") && !warn.contains("pay failed") && warn.contains("[1,0,1,0]"), warn);
        assertTrue(get(url + "&lv=9", "localhost").contains("400"));
        assertTrue(get("/api/logs?was=nope&from=1&to=2", "localhost").contains("400"));
    }

    @Test
    void sqlsGroupsStatementsPerRequest() throws Exception {
        Path d = Files.createDirectories(root.resolve("s"));
        long t = System.currentTimeMillis() - 60_000;
        String head = "{\"t\":\"req\",\"id\":\"ID\",\"ts\":" + t + ",\"ms\":50,\"m\":\"GET\",\"u\":\"/a\",\"s\":200,";
        Files.writeString(d.resolve(History.day(t) + ".jsonl"),
                head.replace("ID", "1-1") + "\"d\":{\"sql\":[{\"o\":1,\"ms\":2.5,\"q\":\"SELECT \\\"a\\\"\\nFROM t\",\"mid\":\"x.M.find\",\"p\":[\"1\"]},"
                        + "{\"o\":4,\"ms\":7.25,\"qr\":0},{\"o\":9,\"ms\":1,\"q\":\"UPDATE t\",\"x\":\"boom\"}],\"log\":[]}}\n"
                        + head.replace("ID", "1-2") + "\"d\":{\"sql\":[{\"o\":1,\"ms\":3,\"q\":\"UPDATE t\"}],\"log\":[]}}\n"
                        + head.replace("ID", "1-3") + "\"d\":{\"sql\":[],\"log\":[]}}\n");
        String j = body(get("/api/sqls?was=s&from=" + (t - 1000) + "&to=" + (t + 1000), "localhost"));
        assertTrue(j.contains("\"sqls\":[{\"q\":\"SELECT \\\"a\\\"\\u000aFROM t\",\"mid\":\"x.M.find\"},{\"q\":\"UPDATE t\"}]"), j);
        assertTrue(j.contains("[\"s/1-1\",0,2,9.75,7.25,0],[\"s/1-1\",1,1,1.0,1.0,1],[\"s/1-2\",1,1,3.0,3.0,0]"), j);
        assertFalse(j.contains("1-3"), j);
        assertTrue(get("/api/sqls?was=nope&from=1&to=2", "localhost").contains("400"));
    }

    @Test
    void historyReturnsRangeSummariesAndRestarts() throws Exception {
        Path d = Files.createDirectories(root.resolve("h"));
        LocalDate today = LocalDate.now();
        long base = today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() + 3_600_000;
        Files.writeString(d.resolve(today.minusDays(1) + ".jsonl"), req("1-1", base - 86_400_000, "GET", "/old", "") + "\n");
        Files.writeString(d.resolve(today + ".jsonl"),
                "{\"t\":\"start\",\"ts\":" + base + ",\"pid\":2,\"jvmStart\":1}\n"
                        + req("2-1", base + 1000, "GET", "/a", "") + "\n"
                        + req("2-2", base + 5000, "GET", "/b", "") + "\n"
                        + req("2-3", base + 6000, "GET", "/c", "")); // 쓰는 중인 줄
        String body = get("/api/history?was=h&from=" + (base - 90_000_000L) + "&to=" + (base + 2000), "localhost");
        String json = body.substring(body.indexOf("\r\n\r\n") + 4);
        assertTrue(json.contains("\"starts\":[{\"w\":\"h\",\"t\":\"start\",\"ts\":" + base), json);
        assertTrue(json.contains("\"id\":\"1-1\"") && json.contains("\"id\":\"2-1\""), json);
        assertFalse(json.contains("2-2") || json.contains("2-3") || json.contains("SELECT"), json); // 범위 밖, 미완성 줄, 상세
        assertTrue(get("/api/history?was=nope&from=1&to=2", "localhost").contains("400"));
        assertTrue(get("/api/history?was=*&from=" + base + "&to=" + (base + 10_000), "localhost").contains("\"id\":\"2-2\""));
    }

    @Test
    void previousFindsSameUrlAndBeforeRestart() throws Exception {
        Path d = Files.createDirectories(root.resolve("p"));
        LocalDate today = LocalDate.now();
        long t = System.currentTimeMillis() - 60_000;
        if (History.day(t - 10_000).isBefore(today)) t += 20_000; // 자정 직후면 날짜가 갈리지 않게
        Files.writeString(d.resolve(today.minusDays(2) + ".jsonl"), req("10-1", t - 2 * 86_400_000L, "GET", "/items", "") + "\n");
        Files.writeString(d.resolve(today + ".jsonl"),
                req("20-1", t - 5000, "GET", "/items", "") + "\n"
                        + req("20-2", t - 4000, "POST", "/items", "") + "\n"
                        + req("20-3", t - 3000, "GET", "/items", "") + "\n"
                        + req("20-4", t, "GET", "/items", "") + "\n");
        String prev = get("/api/previous?was=p&id=20-4&ts=" + t, "localhost");
        assertTrue(prev.contains("\"id\":\"20-3\""), prev); // 같은 메서드+URL 바로 앞
        String run = get("/api/previous?was=p&id=20-4&ts=" + t + "&run=1", "localhost");
        assertTrue(run.contains("\"id\":\"10-1\""), run); // 다른 실행(pid)의 마지막
        assertTrue(get("/api/previous?was=p&id=10-1&ts=" + (t - 2 * 86_400_000L), "localhost").contains("404"));
    }

    @Test
    void sameReturnsOnlySameUrlInGivenRun() throws Exception {
        Path d = Files.createDirectories(root.resolve("s"));
        long t = System.currentTimeMillis() - 60_000;
        Files.writeString(d.resolve(LocalDate.now() + ".jsonl"),
                req("1-1", t - 9000, "GET", "/items", "") + "\n"
                        + req("2-1", t - 5000, "GET", "/items", "") + "\n"
                        + req("2-2", t - 4000, "GET", "/other", "") + "\n"
                        + req("2-3", t, "GET", "/items", "") + "\n");
        String json = body(get("/api/same?was=s&id=2-3&ts=" + t + "&pids=2", "localhost"));
        assertTrue(json.contains("\"2-1\"") && json.contains("\"2-3\""), json);
        assertFalse(json.contains("\"1-1\"") || json.contains("\"2-2\"") || json.contains("SELECT"), json);
        assertTrue(body(get("/api/same?was=s&id=2-3&ts=" + t + "&pids=1", "localhost")).contains("\"1-1\""));
        assertTrue(get("/api/same?was=s&id=2-3&ts=" + t + "&pids=x", "localhost").contains("404"));
    }

    @Test
    void pinKeepsCopyThatSurvivesCleanup() throws Exception {
        Path d = Files.createDirectories(root.resolve("k"));
        LocalDate old = LocalDate.now().minusDays(10);
        long ts = old.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() + 1000;
        Files.writeString(d.resolve(old + ".jsonl"), req("3-1", ts, "GET", "/x", "") + "\n");

        assertTrue(post("/api/pin?was=k&id=3-1&ts=" + ts, true, true).contains("200 OK"));
        assertTrue(post("/api/pin?was=k&id=3-1&ts=" + ts, true, true).contains("200 OK")); // 두 번 눌러도 한 줄
        assertEquals(1, Files.readAllLines(d.resolve(History.PINNED)).size());

        new WasDirs(root).cleanup(7);
        assertFalse(Files.exists(d.resolve(old + ".jsonl")));
        String detail = get("/api/request?was=k&id=3-1&ts=" + ts, "localhost");
        assertTrue(detail.contains("\"pin\":1,\"t\":\"req\"") && detail.contains("SELECT 3-1"), detail);
        String list = get("/api/pinned?was=*", "localhost");
        assertTrue(list.contains("{\"w\":\"k\",\"t\":\"req\",\"id\":\"3-1\"") && !list.contains("SELECT"), list);

        assertTrue(post("/api/unpin?was=k&id=3-1", true, true).contains("200 OK"));
        assertEquals("[]", body(get("/api/pinned?was=*", "localhost")));
    }

    @Test
    void postNeedsSameOriginAndHeader() throws Exception {
        assertTrue(post("/api/pin?was=k&id=1-1&ts=1", false, true).contains("403"));
        assertTrue(post("/api/pin?was=k&id=1-1&ts=1", true, false).contains("403"));
        assertTrue(raw("POST /api/pin?was=k&id=1-1&ts=1", "localhost", "Origin: http://evil.example\r\nX-APM: 1\r\n").contains("403"));
    }

    @Test
    void servesStartupsFromTheirOwnFile() throws Exception {
        Path was = Files.createDirectories(root.resolve("w"));
        long now = System.currentTimeMillis(), before = now - 3 * 86_400_000L;
        // 며칠 전 기동과 pid, 순번이 같아도 시각으로 구분한다
        String old = "{\"t\":\"req\",\"id\":\"7-1\",\"ts\":" + before + ",\"ms\":900,\"k\":\"startup\",\"m\":\"STARTUP\",\"u\":\"/app\",\"s\":0,\"d\":{\"sql\":[]}}\n";
        String cur = "{\"t\":\"req\",\"id\":\"7-1\",\"ts\":" + now + ",\"ms\":500,\"k\":\"startup\",\"m\":\"STARTUP\",\"u\":\"/app\",\"s\":0,\"d\":{\"sql\":[]}}\n";
        String next = cur.replace("7-1", "8-1").replace("\"ts\":" + now, "\"ts\":" + (now + 1000));
        Path f = was.resolve("startup.jsonl");
        Files.writeString(f, old + cur);
        String list = get("/api/startups?was=w", "localhost");
        assertTrue(list.contains("\"ms\":900") && list.contains("\"ms\":500") && !list.contains("\"d\":"), list);
        Files.writeString(f, next, StandardOpenOption.APPEND);
        assertTrue(get("/api/startups?was=*", "localhost").contains("\"w\":\"w\",\"t\":\"req\",\"id\":\"8-1\"")); // 바뀐 파일은 다시 읽는다
        assertTrue(get("/api/request?was=w&id=7-1&ts=" + now, "localhost").contains("\"ms\":500"));
        assertTrue(get("/api/previous?was=w&id=8-1&ts=" + (now + 1000), "localhost").contains("\"ms\":500"));
        assertFalse(get("/api/history?was=w&from=" + (now - 5000) + "&to=" + (now + 5000), "localhost").contains("startup"));
    }

    @Test
    void hidesBindValuesWhenAsked() {
        String line = "{\"id\":\"1\",\"u\":\"/a\",\"d\":{\"sql\":[{\"q\":\"select * from t where a = ? and b = ?\",\"p\":[\"'x\\\"y,]'\",null],\"ms\":1.0},"
                + "{\"q\":\"select 1\",\"ms\":0.5},{\"qr\":0,\"p\":[\"1\"],\"ms\":0.2}]}}";
        String out = ApmWebServer.hideValues(line);
        assertFalse(out.contains("\"p\""), out);
        assertFalse(out.contains("'x"), out);
        assertTrue(out.contains("\"d\":{\"hv\":1,\"sql\":[{\"q\":\"select * from t where a = ? and b = ?\",\"ms\":1.0}"), out);
        assertTrue(out.contains("{\"qr\":0,\"ms\":0.2}"), out);
        assertTrue(MiniJson.parse(out) instanceof java.util.Map<?, ?>);
        assertEquals("{\"id\":\"2\"}", ApmWebServer.hideValues("{\"id\":\"2\"}"));
    }

    @Test
    void savesExcludedUrlsInTheRecordFolder() throws Exception {
        assertEquals("[]", body(get("/api/excludes", "localhost")));
        String list = "GET /api/poll\n/health*\nBATCH @Scheduled demo.Jobs.cleanup\n/q?a=\"1\"\n";
        assertTrue(postBody("/api/excludes", list, true).contains("200 OK"));
        assertEquals("[\"GET /api/poll\",\"/health*\",\"BATCH @Scheduled demo.Jobs.cleanup\",\"/q?a=\\\"1\\\"\"]",
                body(get("/api/excludes", "localhost")));
        assertTrue(Files.readString(root.resolve("excludes.txt")).contains("/health*"));
        // 다른 사이트에서는 못 바꾼다, 제어 문자는 거절
        assertTrue(postBody("/api/excludes", "/x\n", false).contains("403"));
        assertTrue(postBody("/api/excludes", "/x\u0001\n", true).contains("400"));
        // 비우기
        assertTrue(postBody("/api/excludes", "", true).contains("200 OK"));
        assertEquals("[]", body(get("/api/excludes", "localhost")));
    }

    private String postBody(String path, String content, boolean origin) throws Exception {
        byte[] b = content.getBytes(StandardCharsets.UTF_8);
        try (Socket s = new Socket("127.0.0.1", server.port())) {
            s.getOutputStream().write(("POST " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + server.port() + "\r\n"
                    + (origin ? "Origin: http://127.0.0.1:" + server.port() + "\r\n" : "") + "X-APM: 1\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes());
            s.getOutputStream().write(b);
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void openCallsOpenerWithValidatedArguments() throws Exception {
        java.util.List<String> calls = new java.util.ArrayList<>();
        ApmWebServer s2 = ApmWebServer.start(0, root, new Opener() {
            @Override
            public boolean openMapper(String id, String resource) {
                calls.add("mapper " + id + " " + resource);
                return true;
            }

            @Override
            public boolean openMethod(String type, String method) {
                calls.add("method " + type + " " + method);
                return false;
            }
        });
        try {
            ApmWebServer prev = server;
            server = s2;
            assertTrue(post("/api/open?kind=mapper&id=sample.ItemMapper.findAll&res=sample%2FItemMapper.xml", true, true).contains("200 OK"));
            assertTrue(post("/api/open?kind=method&c=demo.A%24B&m=run", true, true).contains("404"));
            assertTrue(post("/api/open?kind=method&c=a%22b&m=run", true, true).contains("400"));
            assertTrue(post("/api/open?kind=line&c=demo.A%24B&m=run&line=12", true, true).contains("404"));
            assertTrue(post("/api/open?kind=line&c=demo.A&m=run&line=0", true, true).contains("400"));
            assertTrue(post("/api/open?kind=line&c=demo.A&m=run&line=1x", true, true).contains("400"));
            assertTrue(get("/api/open?kind=mapper&id=x.y", "localhost").contains("405") || get("/api/open?kind=mapper&id=x.y", "localhost").contains("404"));
            server = prev;
        } finally {
            s2.stop();
        }
        assertEquals(java.util.List.of("mapper sample.ItemMapper.findAll sample/ItemMapper.xml", "method demo.A$B run", "method demo.A$B run"), calls);
    }

    private static String body(String response) {
        return response.substring(response.indexOf("\r\n\r\n") + 4);
    }

    private String post(String path, boolean origin, boolean header) throws Exception {
        return raw("POST " + path, "127.0.0.1",
                (origin ? "Origin: http://127.0.0.1:" + server.port() + "\r\n" : "") + (header ? "X-APM: 1\r\n" : ""));
    }

    private String raw(String requestLine, String host, String headers) throws Exception {
        try (Socket s = new Socket("127.0.0.1", server.port())) {
            s.getOutputStream().write((requestLine + " HTTP/1.1\r\nHost: " + host + ":" + server.port() + "\r\n" + headers
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes());
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String nextData(BufferedReader r) throws Exception {
        String line;
        while ((line = r.readLine()) != null) {
            if (line.startsWith("data: ")) return line;
        }
        throw new AssertionError("stream closed");
    }

    private HttpURLConnection open(String path) throws Exception {
        return (HttpURLConnection) new URL("http://127.0.0.1:" + server.port() + path).openConnection();
    }

    private String get(String path, String host) throws Exception {
        // HttpURLConnection 은 Host 를 직접 못 바꾸므로 소켓으로 보낸다
        try (Socket s = new Socket("127.0.0.1", server.port())) {
            s.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: " + host + ":" + server.port()
                    + "\r\nConnection: close\r\n\r\n").getBytes());
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
