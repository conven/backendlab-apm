package sample;

import org.apache.ibatis.session.SqlSession;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 시험용 엔드포인트
 * /fast /slow /error /status500 : 응답시간, 에러
 * /items /n-plus-one /slow-sql /sql-error : MyBatis SQL
 * /random : 위를 섞어서
 */
@WebServlet(urlPatterns = {"/fast", "/slow", "/error", "/status500", "/items", "/n-plus-one", "/slow-sql",
        "/sql-error", "/random"})
public class DemoServlet extends HttpServlet {
    private static final Logger LOG = LogManager.getLogger(DemoServlet.class);

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        String path = req.getServletPath();
        if ("/random".equals(path)) {
            int r = ThreadLocalRandom.current().nextInt(100);
            path = r < 45 ? "/fast" : r < 60 ? "/items" : r < 72 ? "/slow" : r < 82 ? "/n-plus-one"
                    : r < 90 ? "/slow-sql" : r < 95 ? "/error" : r < 98 ? "/sql-error" : "/status500";
        }
        try {
            switch (path) {
                case "/fast":
                    sleep(5, 60);
                    break;
                case "/slow":
                    LOG.info("slow page start");
                    sleep(200, 1500);
                    break;
                case "/error":
                    sleep(10, 300);
                    LOG.warn("about to fail");
                    throw new IllegalStateException("sample failure");
                case "/status500":
                    resp.sendError(500, "sample 500");
                    return;
                case "/items":
                    try (SqlSession s = Db.factory().openSession(true)) {
                        List<Map<String, Object>> items = s.selectList("sample.ItemMapper.findAll");
                        LOG.info("items loaded: {}", items.size());
                    }
                    break;
                case "/n-plus-one":
                    try (SqlSession s = Db.factory().openSession(true)) {
                        List<Map<String, Object>> items = s.selectList("sample.ItemMapper.findAll");
                        for (Map<String, Object> it : items) {
                            s.selectOne("sample.ItemMapper.findById", it.get("ID")); // 한 건씩 다시 조회 (N+1)
                        }
                        s.update("sample.ItemMapper.touch", 1);
                        LOG.info("detail loaded one by one: {}", items.size());
                    }
                    break;
                case "/slow-sql":
                    try (SqlSession s = Db.factory().openSession(true)) {
                        s.selectList("sample.ItemMapper.findAll");
                        s.selectOne("sample.ItemMapper.slowReport", ThreadLocalRandom.current().nextInt(300, 1200));
                        LOG.info("report done");
                    }
                    break;
                case "/sql-error":
                    try (SqlSession s = Db.factory().openSession(true)) {
                        s.selectList("sample.ItemMapper.broken");
                    } catch (RuntimeException e) {
                        LOG.error("query failed", e);
                        throw e;
                    }
                    break;
                default:
                    break;
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ServletException(e);
        }
        resp.setContentType("text/plain;charset=UTF-8");
        resp.getWriter().println("ok " + path);
    }

    private static void sleep(int min, int max) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(min, max));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
