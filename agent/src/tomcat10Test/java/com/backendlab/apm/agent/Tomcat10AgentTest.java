package com.backendlab.apm.agent;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/** Tomcat 10(jakarta): HikariCP 래퍼 중복 제거, SQL 에러, Logback 로그, 배치(@Scheduled, Quartz, Spring Batch), 메서드 흐름. */
class Tomcat10AgentTest {
    static Tomcat tomcat;
    static int port;
    static HikariDataSource ds;
    static final Logger LOG = LoggerFactory.getLogger("demo.web");

    @BeforeAll
    static void start() throws Exception {
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME))
                .setLevel(ch.qos.logback.classic.Level.INFO);
        HikariConfig hc = new HikariConfig();
        hc.setJdbcUrl("jdbc:h2:mem:t10;DB_CLOSE_DELAY=-1");
        hc.setUsername("sa");
        ds = new HikariDataSource(hc);
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE item(id INT PRIMARY KEY, name VARCHAR(50))");
            s.execute("INSERT INTO item VALUES (1,'a'),(2,'b')");
        }
        tomcat = new Tomcat();
        tomcat.setBaseDir(Files.createTempDirectory("tc10").toString());
        tomcat.setPort(0);
        Context ctx = tomcat.addContext("/app", new File(".").getAbsolutePath());
        Tomcat.addServlet(ctx, "demo", new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws java.io.IOException {
                switch (String.valueOf(req.getPathInfo())) {
                    case "/boom":
                        throw new IllegalStateException("boom");
                    case "/jdbc":
                        try (Connection c = ds.getConnection()) {
                            try (Statement s = c.createStatement()) {
                                s.executeQuery("SELECT COUNT(*) FROM item").close();
                            }
                            try (PreparedStatement p = c.prepareStatement("SELECT name FROM item WHERE id = ?")) {
                                p.setInt(1, 1);
                                p.executeQuery().close();
                            }
                            try (Statement s = c.createStatement()) {
                                s.executeQuery("SELECT nope FROM item");
                            } catch (Exception expected) {
                                // SQL 에러도 기록돼야 한다
                            }
                            try (PreparedStatement p = c.prepareStatement("SELECT missing FROM item WHERE id = ?")) {
                                p.executeQuery();
                            } catch (Exception expected) {
                                // prepare 에서 실패한 SQL 도 기록돼야 한다
                            }
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                        break;
                    case "/flow":
                        resp.getWriter().print(new demo.flow.OrderController(ds).list());
                        return;
                    case "/flow-lib":
                        resp.getWriter().print(new demo.lib.LibService().help("x"));
                        break;
                    case "/flow-fail":
                        resp.getWriter().print(new demo.flow.OrderController(ds).fail());
                        return;
                    case "/legacy":
                        resp.getWriter().print(new demo.plain.LegacyDao().load());
                        return;
                    case "/target-404":
                        resp.sendError(404);
                        return;
                    case "/http-spring":
                    case "/http-apache":
                    case "/http-okhttp":
                    case "/http-feign":
                        try {
                            demo.flow.RemoteClient rc = new demo.flow.RemoteClient();
                            String base = "http://127.0.0.1:" + port;
                            String kind = req.getPathInfo().substring(6);
                            resp.getWriter().print("spring".equals(kind) ? rc.spring(base) : "apache".equals(kind) ? rc.apache(base)
                                    : "okhttp".equals(kind) ? rc.okhttp(base) : rc.feign(base));
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                        return;
                    case "/log":
                        LOG.info("hello {}", "logback");
                        LOG.warn("careful", new IllegalArgumentException("bad arg"));
                        LOG.debug("not enabled");
                        break;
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
        ds.close();
    }

    @Test
    void recordsRequestsAndErrors() throws Exception {
        assertEquals(200, get("/app/fast?a=1"));
        assertEquals(500, get("/app/boom"));
        String fast = Records.await("/app/fast");
        assertTrue(fast.contains("\"q\":\"a=1\"") && !fast.contains("\"e\":1"), fast);
        String boom = Records.await("/app/boom");
        assertTrue(boom.contains("\"e\":1") && boom.contains("IllegalStateException: boom"), boom);
    }

    @Test
    void recordsJdbcThroughHikariWithoutDuplicates() throws Exception {
        assertEquals(200, get("/app/jdbc"));
        String r = Records.await("/app/jdbc");
        assertTrue(r.contains("\"sc\":4"), r);
        assertTrue(r.contains("\"q\":\"SELECT missing FROM item WHERE id = ?\"") && r.indexOf("JdbcSQLSyntaxErrorException") != r.lastIndexOf("JdbcSQLSyntaxErrorException"), r);
        assertTrue(r.contains("\"q\":\"SELECT COUNT(*) FROM item\""), r);
        assertTrue(r.contains("\"q\":\"SELECT name FROM item WHERE id = ?\""), r);
        assertTrue(r.contains("\"q\":\"SELECT nope FROM item\"") && r.contains("JdbcSQLSyntaxErrorException"), r);
        assertFalse(r.contains("\"mid\""), r);
        assertFalse(r.contains("\"p\":"), r); // bind=false 로 끈 경우
    }

    @Test
    void recordsLogbackLogs() throws Exception {
        assertEquals(200, get("/app/log"));
        String r = Records.await("/app/log");
        assertTrue(r.contains("\"lc\":2"), r);
        assertTrue(r.contains("\"lv\":\"INFO\",\"lg\":\"demo.web\",\"msg\":\"hello logback\""), r);
        assertTrue(r.contains("\"lv\":\"WARN\"") && r.contains("java.lang.IllegalArgumentException: bad arg"), r);
    }

    @Test
    void recordsOutgoingHttpCallsUnderTheCallingMethod() throws Exception {
        assertEquals(200, get("/app/http-spring"));
        String r = Records.await("/app/http-spring");
        String http = r.substring(r.indexOf("\"http\":["));
        // RestTemplate 기본(HttpURLConnection): 200, 404, 연결 실패. RemoteClient.spring(0번 노드) 아래
        assertTrue(r.contains("\"hc\":3,"), r);
        assertTrue(http.contains("\"m\":\"GET\",\"u\":\"http://127.0.0.1:" + port + "/app/target?x=1\",\"s\":200,\"f\":0"), http);
        assertTrue(http.contains("/app/target-404\",\"s\":404,\"f\":0"), http);
        assertTrue(http.contains("\"u\":\"http://127.0.0.1:1/refused\",\"f\":0,\"x\":\"java.net.ConnectException"), http);
        assertFalse(r.contains("\"e\":1"), r); // 앱이 잡았으니 요청은 에러가 아니다
    }

    @Test
    void recordsApacheOkHttpAndFeignOnce() throws Exception {
        assertEquals(200, get("/app/http-apache"));
        String a = Records.await("/app/http-apache");
        // RestTemplate 안의 HttpClient 5 는 겹쳐서 한 번만, 직접 쓴 HttpClient 5 는 따로
        assertTrue(a.contains("\"hc\":2,"), a);
        assertTrue(a.contains("\"m\":\"GET\",\"u\":\"http://127.0.0.1:" + port + "/app/target?via=spring\",\"s\":200"), a);
        assertTrue(a.contains("\"m\":\"GET\",\"u\":\"http://127.0.0.1:" + port + "/app/target?via=apache\",\"s\":200"), a);

        assertEquals(200, get("/app/http-okhttp"));
        String o = Records.await("/app/http-okhttp");
        assertTrue(o.contains("\"hc\":1,") && o.contains("/app/target?via=okhttp\",\"s\":200,\"f\":0"), o);

        assertEquals(200, get("/app/http-feign"));
        String f = Records.await("/app/http-feign");
        assertTrue(f.contains("\"hc\":1,") && f.contains("\"m\":\"GET\",\"u\":\"http://127.0.0.1:" + port + "/app/target?via=feign\",\"s\":200"), f);
    }

    @Test
    void recordsScheduledAndQuartzBatches() throws Exception {
        new demo.batch.Jobs(ds).cleanup();
        try {
            new demo.batch.FailingQuartzJob().execute(null);
        } catch (Exception expected) {
            // 배치 에러도 기록돼야 한다
        }
        String s = Records.await("@Scheduled demo.batch.Jobs.cleanup");
        assertTrue(s.contains("\"k\":\"batch\",\"m\":\"BATCH\"") && s.contains("\"sc\":1") && s.contains("\"lc\":1"), s);
        assertFalse(s.contains("\"e\":1"), s);
        String q = Records.await("Quartz demo.batch.FailingQuartzJob");
        assertTrue(q.contains("\"e\":1") && q.contains("quartz failed"), q);
    }

    @Test
    void recordsSpringBatchJobs() throws Exception {
        assertEquals("COMPLETED", demo.batch.SpringBatchDemo.run(ds, false).getStatus().name());
        String r = Records.await("Spring Batch settleJob");
        assertTrue(r.contains("\"k\":\"batch\",\"m\":\"BATCH\""), r);
        assertFalse(r.contains("\"e\":1"), r);
        // 스텝 안의 SQL 과 로그가 잡 한 건에 묶인다
        assertTrue(r.contains("SELECT COUNT(*) FROM item WHERE id > ?"), r);
        assertTrue(r.contains("\"msg\":\"settled\""), r);
        // Spring Batch 자체의 실행 이력 SQL(BATCH_ 테이블)은 빼서 SQL 은 앱 SQL 1건, 가짜 N+1 도 없다
        assertTrue(r.contains("\"sc\":1,"), r);
        assertFalse(r.contains("BATCH_") || r.contains("\"n1\""), r);

        // 스텝이 실패하면 Spring Batch 는 예외를 던지지 않고 FAILED 로 끝난다. 잡 상태로 에러를 표시한다
        assertEquals("FAILED", demo.batch.SpringBatchDemo.run(ds, true).getStatus().name());
        String f = Records.await("Spring Batch failingSettleJob");
        assertTrue(f.contains("\"e\":1") && f.contains("settle failed"), f);
    }

    private static int get(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        int code = c.getResponseCode();
        c.disconnect();
        return code;
    }

    @Test
    void recordsMethodFlowWithSqlUnderTheRepositoryMethod() throws Exception {
        assertEquals(200, get("/app/flow"));
        String r = Records.await("/app/flow");
        String flow = r.substring(r.indexOf("\"flow\":["));
        // 전위 순서, dp 는 깊이. 메타 어노테이션(@UseCase -> @Service)도 포함
        String[] expected = {
                "\"dp\":0,\"c\":\"demo.flow.OrderController\",\"m\":\"list\"",
                "\"dp\":1,\"c\":\"demo.flow.OrderService\",\"m\":\"getOrders\"",
                "\"dp\":2,\"c\":\"demo.flow.OrderRepository\",\"m\":\"findName\"",
                "\"dp\":2,\"c\":\"demo.flow.PriceUseCase\",\"m\":\"price\"",
                "\"dp\":2,\"c\":\"demo.flow.OrderRepository\",\"m\":\"findName\"",
                "\"dp\":2,\"c\":\"demo.flow.PriceUseCase\",\"m\":\"price\"",
                "\"dp\":2,\"c\":\"demo.flow.OrderService\",\"m\":\"format\"",
        };
        int at = 0;
        for (String e : expected) {
            int i = flow.indexOf(e, at);
            assertTrue(i >= 0, "missing " + e + " in " + flow);
            at = i + 1;
        }
        // 필드 접근자(getName)는 빼고, 생성자도 넣지 않는다
        assertFalse(flow.contains("\"m\":\"getName\""), flow);
        assertFalse(flow.contains("<init>"), flow);
        // SQL 은 실행한 메서드 노드(findName = 2번, 4번)를 가리킨다
        assertTrue(r.contains("\"q\":\"SELECT name FROM item WHERE id = ?\",\"f\":2"), r);
        // 같은 SQL 은 두 번째부터 문장 대신 처음 기록한 번호(qr)만 남긴다
        assertTrue(r.contains("\"qr\":0,\"f\":4"), r);
    }

    @Test
    void skipsLibraryJarClassesUnlessAddedByUser() throws Exception {
        assertEquals(200, get("/app/flow-lib"));
        String r = Records.await("/app/flow-lib");
        // jar 안의 @Service 는 빠지고, 사용자가 넣은 패키지(extra=demo.lib.extra)는 jar 안이어도 들어간다
        assertFalse(r.contains("demo.lib.LibService"), r);
        assertTrue(r.contains("\"c\":\"demo.lib.extra.LibTool\",\"m\":\"wrap\""), r);
    }

    @Test
    void marksWhereTheExceptionWasThrownAndWhereItPassed() throws Exception {
        assertEquals(200, get("/app/flow-fail"));
        String r = Records.await("/app/flow-fail");
        assertTrue(r.contains("\"c\":\"demo.flow.OrderService\",\"m\":\"check\",\"x\":\"java.lang.IllegalArgumentException: qty < 0\""), r);
        assertTrue(r.contains("\"c\":\"demo.flow.OrderService\",\"m\":\"place\",\"xp\":1"), r);
        // 컨트롤러가 잡았으니 컨트롤러 노드와 요청은 에러가 아니다
        assertTrue(r.contains("\"c\":\"demo.flow.OrderController\",\"m\":\"fail\"}"), r);
        assertFalse(r.contains("\"e\":1"), r);
    }

    @Test
    void extraPackagesAddPlainClassesButNotDtos() throws Exception {
        assertEquals(200, get("/app/legacy"));
        String r = Records.await("/app/legacy");
        assertTrue(r.contains("\"c\":\"demo.plain.LegacyDao\",\"m\":\"load\""), r);
        assertFalse(r.contains("ItemDto"), r);
    }
}
