package sample.boot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

@SpringBootApplication
@EnableScheduling
@RestController
public class SampleBootApplication {
    private static final Logger LOG = LoggerFactory.getLogger(SampleBootApplication.class);
    private final JdbcTemplate jdbc;

    public SampleBootApplication(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static void main(String[] args) {
        SpringApplication.run(SampleBootApplication.class, args);
    }

    @GetMapping("/fast")
    public String fast() {
        sleep(5, 60);
        return "ok fast";
    }

    @GetMapping("/slow")
    public String slow() {
        sleep(200, 1500);
        return "ok slow";
    }

    @GetMapping("/items")
    public List<Map<String, Object>> items() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, name, price FROM item ORDER BY id");
        LOG.info("items: {}", rows.size());
        return rows;
    }

    @GetMapping("/n-plus-one")
    public String nPlusOne() {
        List<Integer> ids = jdbc.queryForList("SELECT id FROM item", Integer.class);
        for (Integer id : ids) {
            jdbc.queryForMap("SELECT id, name, price FROM item WHERE id = ?", id);
        }
        return "ok " + ids.size();
    }

    @GetMapping("/error-sample")
    public String error() {
        sleep(10, 300);
        throw new IllegalStateException("sample failure");
    }

    /** @ExceptionHandler 가 처리해서 200 으로 응답하지만 에러로 보여야 한다 */
    @GetMapping("/handled")
    public String handled() {
        LOG.warn("validating order");
        throw new OrderNotFoundException("order 42 not found");
    }

    @ExceptionHandler(OrderNotFoundException.class)
    public String onOrderNotFound(OrderNotFoundException e) {
        return "friendly message: " + e.getMessage();
    }

    @GetMapping("/status500")
    public String status500() {
        throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "sample 500");
    }

    @GetMapping("/random")
    public Object random() {
        int r = ThreadLocalRandom.current().nextInt(100);
        if (r < 50) return fast();
        if (r < 65) return items();
        if (r < 78) return slow();
        if (r < 88) return nPlusOne();
        if (r < 94) return handled();
        if (r < 98) return error();
        return status500();
    }

    /** 10초마다 도는 시험용 배치 */
    @Scheduled(fixedDelay = 10000, initialDelay = 3000)
    public void settle() {
        sleep(100, 900);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM item", Integer.class);
        jdbc.update("UPDATE item SET price = price");
        LOG.info("settlement batch done: {} items", n);
    }

    static class OrderNotFoundException extends RuntimeException {
        OrderNotFoundException(String m) {
            super(m);
        }
    }

    private static void sleep(int min, int max) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(min, max));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
