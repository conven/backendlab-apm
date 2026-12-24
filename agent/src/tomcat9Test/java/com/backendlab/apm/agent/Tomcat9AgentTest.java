package com.backendlab.apm.agent;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Tomcat 9(javax): 요청/에러, MyBatis 3.2.8 mapper + SQL + N+1, Log4j2 로그. */
class Tomcat9AgentTest {
    static Tomcat tomcat;
    static int port;
    static SqlSessionFactory factory;

    @BeforeAll
    static void start() throws Exception {
        factory = new SqlSessionFactoryBuilder().build(Resources.getResourceAsStream("demo/mybatis-config.xml"));
        try (SqlSession s = factory.openSession(true)) {
            s.getConnection().createStatement().execute(
                    "CREATE TABLE item(id INT PRIMARY KEY, name VARCHAR(50));"
                            + "INSERT INTO item VALUES (1,'a'),(2,'b'),(3,'c'),(4,'d'),(5,'e'),(6,'f')");
        }
        tomcat = new Tomcat();
        tomcat.setBaseDir(Files.createTempDirectory("tc9").toString());
        tomcat.setPort(0);
        Context ctx = tomcat.addContext("/app", new File(".").getAbsolutePath());
        Tomcat.addServlet(ctx, "demo", new HttpServlet() {
            final Logger log = LogManager.getLogger("demo.web");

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
                    case "/mybatis":
                        try (SqlSession s = factory.openSession(true)) {
                            s.selectList("demo.findAll");
                            for (int i = 1; i <= 6; i++) s.selectOne("demo.findById", i); // N+1
                            Map<String, Object> p = new HashMap<>();
                            p.put("id", 1);
                            p.put("name", "it's");
                            s.update("demo.rename", p);
                        }
                        break;
                    case "/long-sql":
                        try (SqlSession s = factory.openSession(true)) {
                            s.selectList("demo.findLong", new HashMap<String, Object>());
                        }
                        break;
                    case "/http-legacy":
                        // Apache HttpClient 4, OkHttp 3 (okhttp3.RealCall)
                        String base = "http://127.0.0.1:" + port;
                        try (org.apache.http.impl.client.CloseableHttpClient http = org.apache.http.impl.client.HttpClients.createDefault();
                             org.apache.http.client.methods.CloseableHttpResponse r = http.execute(
                                     new org.apache.http.client.methods.HttpGet(base + "/app/callee?via=apache4"))) {
                            org.apache.http.util.EntityUtils.consume(r.getEntity());
                        }
                        try (okhttp3.Response r = new okhttp3.OkHttpClient().newCall(new okhttp3.Request.Builder()
                                .url(base + "/app/s500?via=okhttp3").build()).execute()) {
                            r.code();
                        }
                        break;
                    case "/log":
                        log.info("hello {}", "log4j");
                        log.error("failed", new IllegalArgumentException("bad arg"));
                        log.debug("not enabled");
                        break;
                    default:
                }
                resp.getWriter().print("ok");
            }
        });
        ctx.addServletMappingDecoded("/*", "demo");
        // 기동 때 매퍼 XML 을 읽고 DB 에 붙는 앱
        Context boot = tomcat.addContext("/boot", new File(".").getAbsolutePath());
        boot.addLifecycleListener(e -> {
            if ("configure_start".equals(e.getType())) boot.addServletContainerInitializer((c, sc) -> {
                try (SqlSession s = new SqlSessionFactoryBuilder().build(Resources.getResourceAsStream("demo/mybatis-config.xml")).openSession(true)) {
                    s.selectList("demo.findAll");
                    new demo.SlowDriver().connect("jdbc:slow://me:secret@db/x?password=secret", null);
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }, null);
        });
        // 기동에 실패하는 앱
        Context bad = tomcat.addContext("/bad", new File(".").getAbsolutePath());
        bad.addApplicationListener(BadListener.class.getName());
        tomcat.getConnector();
        tomcat.start();
        port = tomcat.getConnector().getLocalPort();
    }

    @AfterAll
    static void stop() throws Exception {
        tomcat.stop();
        tomcat.destroy();
    }

    public static class BadListener implements javax.servlet.ServletContextListener {
        @Override
        public void contextInitialized(javax.servlet.ServletContextEvent e) {
            throw new IllegalStateException("cannot start");
        }
    }

    static String startup(String path) throws Exception {
        long deadline = System.currentTimeMillis() + 2000;
        java.nio.file.Path f = Records.dir().resolve("startup.jsonl");
        while (System.currentTimeMillis() < deadline) {
            if (Files.exists(f)) {
                for (String l : Files.readAllLines(f)) {
                    if (l.contains("\"u\":\"" + path + "\"")) return l;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError(path + " startup not recorded");
    }

    @Test
    void recordsApplicationStartup() throws Exception {
        String r = startup("/boot");
        assertTrue(r.contains("\"k\":\"startup\"") && r.contains("\"pre\":") && !r.contains("\"e\":1"), r);
        assertTrue(r.contains("\"k\":\"mapper\"") && r.contains("demo-mapper.xml"), r);
        assertTrue(r.contains("\"k\":\"connect\"") && r.contains("jdbc:slow://@db/x\"") && !r.contains("secret"), r);
        assertTrue(r.contains("\"mid\":\"demo.findAll\""), r);

        String bad = startup("/bad");
        assertTrue(bad.contains("\"e\":1"), bad);
        // 요청 기록에는 섞이지 않는다
        assertTrue(Records.all().stream().noneMatch(l -> l.contains("\"k\":\"startup\"")));
    }

    /** 에이전트 클래스는 -javaagent 로만 들어온다 */
    static String jdbcUrl(String url) throws Exception {
        java.lang.reflect.Method m = Class.forName("com.backendlab.apm.agent.Trace").getDeclaredMethod("jdbcUrl", String.class);
        m.setAccessible(true);
        return (String) m.invoke(null, url);
    }

    @Test
    void hidesAccountInJdbcUrl() throws Exception {
        assertEquals("jdbc:oracle:thin:@//db:1521/X", jdbcUrl("jdbc:oracle:thin:me/pw@//db:1521/X"));
        assertEquals("jdbc:mysql://@db/x", jdbcUrl("jdbc:mysql://me:p//w@db/x?password=1"));
        assertEquals("jdbc:sqlserver://db:1433", jdbcUrl("jdbc:sqlserver://db:1433;user=a;password=b@c"));
        assertEquals("jdbc:mariadb://db:3306/x", jdbcUrl("jdbc:mariadb://db:3306/x"));
    }

    @Test
    void recordsRequestsAndErrors() throws Exception {
        assertEquals(200, get("/app/fast?a=1"));
        assertEquals(200, get("/app/slow"));
        assertEquals(500, get("/app/boom"));
        assertEquals(500, get("/app/s500"));
        assertEquals(404, get("/nope"));

        String fast = Records.await("/app/fast");
        assertTrue(fast.contains("\"m\":\"GET\"") && fast.contains("\"q\":\"a=1\"") && fast.contains("\"s\":200"), fast);
        assertFalse(fast.contains("\"e\":1"), fast);
        assertTrue(fast.endsWith(",\"d\":{\"sql\":[],\"log\":[]}}"), fast); // 상세는 마지막 필드

        String slow = Records.await("/app/slow");
        assertTrue(Double.parseDouble(slow.replaceAll(".*?\"ms\":([0-9.]+).*", "$1")) >= 300, slow);

        String boom = Records.await("/app/boom");
        assertTrue(boom.contains("\"e\":1") && boom.contains("\"s\":500"), boom);
        assertTrue(boom.contains("IllegalStateException: boom \\\"quoted\\\""), boom);
        assertTrue(boom.contains("\"stack\":\"java.lang.IllegalStateException") && boom.contains("\\n\\tat "), boom);

        assertTrue(Records.await("/app/s500").contains("\"e\":1"));
        assertFalse(Records.await("/nope").contains("\"e\":1"));
        assertTrue(Files.readString(Records.dir().resolve("process.json")).contains("\"pid\":" + ProcessHandle.current().pid()));
    }

    @Test
    void keepsLongSqlWholeWithoutXmlIndentAndBlankLines() throws Exception {
        assertEquals(200, get("/app/long-sql"));
        String r = Records.await("/app/long-sql");
        int at = r.indexOf("\"q\":\"") + 5;
        String q = r.substring(at, r.indexOf("\",\"", at));
        // 정리한 뒤에도 예전 상한(4,000자)보다 길다. 잘리지 않고 끝까지, 빈 줄 없이, 공통 들여쓰기는 빠진다
        assertTrue(q.length() > 4000, q);
        assertTrue(q.startsWith("SELECT\\n    id\\n    , 'c001"), q);
        assertTrue(q.endsWith("FROM item"), q);
        assertFalse(q.contains("\\n\\n") || q.contains("\\t") || q.contains("..."), q);
    }

    @Test
    void recordsMyBatisMapperSqlAndNPlusOne() throws Exception {
        assertEquals(200, get("/app/mybatis"));
        String r = Records.await("/app/mybatis");
        assertTrue(r.contains("\"sc\":8"), r); // findAll 1 + findById 6 + rename 1, 풀 래퍼 중복 없음
        assertTrue(r.contains("\"n1\":6"), r);
        assertTrue(r.contains("\"q\":\"SELECT id, name FROM item WHERE id = ?\",\"mid\":\"demo.findById\""), r);
        assertTrue(r.contains("\"mid\":\"demo.findAll\"") && r.contains("\"mid\":\"demo.rename\""), r);
        assertTrue(r.contains("\"res\":{\"demo.findAll\":\"demo/demo-mapper.xml\""), r);
        // 바인드 값 (기본 켜짐): 같은 Statement 를 다시 써도 실행마다 그때 값, 문자열은 SQL 리터럴로
        assertTrue(r.contains("\"mid\":\"demo.findById\",\"p\":[\"1\"]") && r.contains("\"mid\":\"demo.findById\",\"p\":[\"6\"]"), r);
        // findById 6번 중 문장은 처음 한 번만 저장한다(1번), 나머지는 번호만
        assertEquals(1, r.split("FROM item WHERE id = \\?\"", -1).length - 1, r);
        assertTrue(r.contains("\"qr\":1,\"mid\":\"demo.findById\",\"p\":[\"6\"]"), r);
        assertTrue(r.contains("\"mid\":\"demo.rename\",\"p\":[\"'it''s'\",\"1\"]"), r);
        assertFalse(r.contains("\"mid\":\"demo.findAll\",\"p\""), r);
    }

    @Test
    void recordsLog4j2LogsOfRequestThreadOnly() throws Exception {
        LogManager.getLogger("demo.outside").info("not in a request");
        assertEquals(200, get("/app/log"));
        String r = Records.await("/app/log");
        assertTrue(r.contains("\"lc\":2"), r);
        assertTrue(r.contains("\"lv\":\"INFO\",\"lg\":\"demo.web\",\"msg\":\"hello log4j\""), r);
        assertTrue(r.contains("\"lv\":\"ERROR\"") && r.contains("java.lang.IllegalArgumentException: bad arg"), r);
        assertFalse(r.contains("not enabled") || r.contains("not in a request"), r);
    }

    @Test
    void recordsApache4AndOkHttp3Calls() throws Exception {
        assertEquals(200, get("/app/http-legacy"));
        String r = Records.await("/app/http-legacy");
        assertTrue(r.contains("\"hc\":2,"), r);
        assertTrue(r.contains("\"m\":\"GET\",\"u\":\"http://127.0.0.1:" + port + "/app/callee?via=apache4\",\"s\":200"), r);
        assertTrue(r.contains("\"m\":\"GET\",\"u\":\"http://127.0.0.1:" + port + "/app/s500?via=okhttp3\",\"s\":500"), r);
    }

    private static int get(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        int code = c.getResponseCode();
        c.disconnect();
        return code;
    }
}
