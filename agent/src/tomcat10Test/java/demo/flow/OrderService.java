package demo.flow;

import org.springframework.stereotype.Service;

@Service
public class OrderService {
    private final OrderRepository repository;
    private final PriceUseCase price;
    private String name = "orders";

    public OrderService(OrderRepository repository, PriceUseCase price) {
        this.repository = repository;
        this.price = price;
    }

    /** 필드가 없는 get 메서드는 서비스 메서드로 본다 */
    public String getOrders() {
        int total = 0;
        for (int id = 1; id <= 2; id++) {
            total += price.price(repository.findName(id));
        }
        return format(total);
    }

    /** 필드 접근자는 흐름에서 뺀다 */
    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String place(int qty) {
        return check(qty);
    }

    private String check(int qty) {
        if (qty < 0) {
            throw new IllegalArgumentException("qty < 0");
        }
        return "ok";
    }

    private String format(int total) {
        return "total=" + total;
    }
}
