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
