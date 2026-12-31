package sample.boot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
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
    private final ItemService items;
    private final RemoteClient remote;

    public SampleBootApplication(ItemService items, RemoteClient remote) {
        this.items = items;
        this.remote = remote;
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
        return items.report();
    }

    @GetMapping("/items")
    public List<Map<String, Object>> items() {
        return items.list();
    }

    @GetMapping("/n-plus-one")
    public String nPlusOne() {
        return "ok " + items.detailOneByOne();
    }

    @GetMapping("/error-sample")
    public String error() {
        sleep(10, 300);
        return items.placeOrder(0);
    }

    /** 외부 API 를 부르는 요청: 결제(느림), 재고(가끔 503) */
    @GetMapping("/checkout")
    public String checkout() {
        int n = items.list().size();
        LOG.info("checkout started: order {}, {} items", 1000 + ThreadLocalRandom.current().nextInt(9000), n);
        long t = System.nanoTime();
        String stock = remote.checkStock(n), paid = remote.pay(n);
        long ms = (System.nanoTime() - t) / 1_000_000;
        if (ms > 700) LOG.warn("payment response is slow: {} ms", ms);
        return stock + " / " + paid;
    }

    /** 외부 결제 서버 흉내 */
    @org.springframework.web.bind.annotation.PostMapping("/ext/payments")
    public String extPayment() {
        sleep(150, 900);
        return "paid";
    }

    /** 외부 재고 서버 흉내: 20% 는 503 */
    @GetMapping("/ext/stock/{id}")
    public String extStock() {
        sleep(20, 120);
        if (ThreadLocalRandom.current().nextInt(5) == 0) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "stock service busy");
        }
        return "in stock";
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
        if (r < 44) return fast();
        if (r < 50) return checkout();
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
        items.settle();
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
