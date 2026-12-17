package demo.hotswap;

import org.springframework.stereotype.Service;

@Service
public class Greeter {
    public String greet() {
        return pick("v1");
    }

    private String pick(String s) {
        return s;
    }
}
