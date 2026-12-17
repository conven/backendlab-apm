package demo.flow;

import org.springframework.stereotype.Controller;

import javax.sql.DataSource;

@Controller
public class OrderController {
    private final OrderService service;

    public OrderController(DataSource ds) {
        this.service = new OrderService(new OrderRepository(ds), new PriceUseCase());
    }

    public String list() {
        return service.getOrders() + "/" + service.getName();
    }

    public String fail() {
        try {
            return service.place(-1);
        } catch (IllegalArgumentException e) {
            return "caught";
        }
    }
}
