package sample;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;

/** 시험용 엔드포인트: /fast, /slow, /error, /status500, /random */
@WebServlet(urlPatterns = {"/fast", "/slow", "/error", "/status500", "/random"})
public class DemoServlet extends HttpServlet {
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        String path = req.getServletPath();
        if ("/random".equals(path)) {
            int r = ThreadLocalRandom.current().nextInt(100);
            path = r < 70 ? "/fast" : r < 92 ? "/slow" : r < 97 ? "/error" : "/status500";
        }
        switch (path) {
            case "/fast":
                sleep(5, 60);
                break;
            case "/slow":
                sleep(200, 1500);
                break;
            case "/error":
                sleep(10, 300);
                throw new IllegalStateException("sample failure");
            case "/status500":
                resp.sendError(500, "sample 500");
                return;
            default:
                break;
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
