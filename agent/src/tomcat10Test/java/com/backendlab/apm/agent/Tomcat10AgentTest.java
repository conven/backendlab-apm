package com.backendlab.apm.agent;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** -javaagent 로 에이전트를 붙인 JVM 에서 내장 Tomcat 10 요청이 파일에 기록되는지 확인한다. */
class Tomcat10AgentTest {
    static Tomcat tomcat;
    static int port;

    @BeforeAll
    static void start() throws Exception {
        tomcat = new Tomcat();
        tomcat.setBaseDir(Files.createTempDirectory("tc10").toString());
        tomcat.setPort(0);
        Context ctx = tomcat.addContext("/app", new File(".").getAbsolutePath());
        Tomcat.addServlet(ctx, "demo", new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws java.io.IOException {
                switch (String.valueOf(req.getPathInfo())) {
                    case "/slow":
                        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                        break;
                    case "/boom":
                        throw new IllegalStateException("boom \"quoted\"");
                    case "/s500":
                        resp.sendError(500);
                        return;
                    default:
                }
                resp.getWriter().print("ok");
            }
        });
        ctx.addServletMappingDecoded("/*", "demo");
        tomcat.getConnector();
        tomcat.start();
        port = tomcat.getConnector().getLocalPort();
    }

    @AfterAll
    static void stop() throws Exception {
        tomcat.stop();
        tomcat.destroy();
    }

    @Test
    void recordsRequestsAndErrors() throws Exception {
        assertEquals(200, get("/app/fast?a=1"));
        assertEquals(200, get("/app/slow"));
        assertEquals(500, get("/app/boom"));
        assertEquals(500, get("/app/s500"));
        assertEquals(404, get("/nope"));

        Path dir = Path.of(System.getProperty("apm.dir"), System.getProperty("apm.name"));
        Path file = dir.resolve(LocalDate.now() + ".jsonl");
        List<String> reqs = List.of();
        long deadline = System.currentTimeMillis() + 1000; // 1초 안에 기록돼야 한다
        while (System.currentTimeMillis() < deadline) {
            if (Files.exists(file)) {
                reqs = Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                        .filter(l -> l.contains("\"t\":\"req\"")).collect(Collectors.toList());
                if (reqs.size() >= 5) break;
            }
            Thread.sleep(50);
        }
        assertEquals(5, reqs.size(), String.join("\n", reqs));
        assertTrue(Files.readString(dir.resolve("process.json")).contains("\"pid\":" + ProcessHandle.current().pid()));

        String fast = find(reqs, "/app/fast");
        assertTrue(fast.contains("\"m\":\"GET\"") && fast.contains("\"q\":\"a=1\"") && fast.contains("\"s\":200"), fast);
        assertFalse(fast.contains("\"e\":1"), fast);

        String slow = find(reqs, "/app/slow");
        double ms = Double.parseDouble(slow.replaceAll(".*\"ms\":([0-9.]+).*", "$1"));
        assertTrue(ms >= 300, slow);

        String boom = find(reqs, "/app/boom");
        assertTrue(boom.contains("\"e\":1") && boom.contains("\"s\":500"), boom);
        assertTrue(boom.contains("IllegalStateException: boom \\\"quoted\\\""), boom);

        assertTrue(find(reqs, "/app/s500").contains("\"e\":1"));
        assertFalse(find(reqs, "/nope").contains("\"e\":1"));
    }

    private static String find(List<String> lines, String uri) {
        return lines.stream().filter(l -> l.contains("\"u\":\"" + uri + "\"")).findFirst()
                .orElseThrow(() -> new AssertionError(uri + " not in " + lines));
    }

    private static int get(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        int code = c.getResponseCode();
        c.disconnect();
        return code;
    }
}
