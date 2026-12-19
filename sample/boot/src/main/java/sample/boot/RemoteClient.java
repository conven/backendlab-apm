package sample.boot;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** 외부 API 호출 예제. 시험용이라 같은 앱의 /ext/* 를 외부 서버 대신 부른다 */
@Service
public class RemoteClient {
    private final Environment env;
    private final RestClient http = RestClient.create();

    public RemoteClient(Environment env) {
        this.env = env;
    }

    private String base() {
        return "http://localhost:" + env.getProperty("local.server.port", "8080");
    }

    public String pay(int orderId) {
        return http.post().uri(base() + "/ext/payments?order={id}", orderId).retrieve().body(String.class);
    }

    public String checkStock(int itemId) {
        try {
            return http.get().uri(base() + "/ext/stock/{id}", itemId).retrieve().body(String.class);
        } catch (RestClientResponseException e) {
            return "stock unknown (" + e.getStatusCode().value() + ")";
        }
    }
}
