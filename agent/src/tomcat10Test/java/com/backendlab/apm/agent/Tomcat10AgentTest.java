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

/** Tomcat 10(jakarta): HikariCP 래퍼 중복 제거, SQL 에러, Logback 로그, 배치(@Scheduled, Quartz). */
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

    private static int get(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        int code = c.getResponseCode();
        c.disconnect();
        return code;
    }
}
