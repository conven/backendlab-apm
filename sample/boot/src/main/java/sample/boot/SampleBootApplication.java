package sample.boot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.ThreadLocalRandom;

@SpringBootApplication
@RestController
public class SampleBootApplication {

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

    @GetMapping("/error-sample")
    public String error() {
        sleep(10, 300);
        throw new IllegalStateException("sample failure");
    }

    @GetMapping("/status500")
    public String status500() {
        throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "sample 500");
    }

    @GetMapping("/random")
    public String random() {
        int r = ThreadLocalRandom.current().nextInt(100);
        if (r < 70) return fast();
        if (r < 92) return slow();
        if (r < 97) return error();
        return status500();
    }

    private static void sleep(int min, int max) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(min, max));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
