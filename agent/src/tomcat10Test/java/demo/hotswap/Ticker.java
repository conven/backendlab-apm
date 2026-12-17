package demo.hotswap;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class Ticker {
    private final Greeter greeter = new Greeter();

    @Scheduled(fixedDelay = 200)
    public String tick() {
        return greeter.greet();
    }
}
