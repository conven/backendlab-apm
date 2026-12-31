package sample.boot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class ItemService {
    private static final Logger LOG = LoggerFactory.getLogger(ItemService.class);
    private final ItemRepository repository;

    public ItemService(ItemRepository repository) {
        this.repository = repository;
    }

    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = repository.findAll();
        LOG.info("items: {}", rows.size());
        return rows;
    }

    /** 목록을 받고 한 건씩 다시 조회한다 (N+1) */
    public int detailOneByOne() {
        List<Integer> ids = repository.findIds();
        for (Integer id : ids) {
            repository.findById(id);
        }
        return ids.size();
    }

    /** 느린 계산이 숨어 있는 서비스 */
    public String report() {
        List<Map<String, Object>> rows = repository.findAll();
        return "report " + calculate(rows.size());
    }

    private int calculate(int n) {
        sleep(200, 1500);
        return n * 7;
    }

    public String placeOrder(int qty) {
        return validate(qty);
    }

    private String validate(int qty) {
        if (qty <= 0) {
            LOG.error("주문 저장 실패: 수량이 올바르지 않습니다 (qty={})", qty);
            throw new IllegalStateException("quantity must be positive: " + qty);
        }
        return "ok";
    }

    public void settle() {
        sleep(100, 900);
        int n = repository.count();
        repository.touchAll();
        LOG.info("settlement batch done: {} items", n);
    }

    static void sleep(int min, int max) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(min, max));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
