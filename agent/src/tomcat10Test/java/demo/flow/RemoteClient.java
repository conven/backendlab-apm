package demo.flow;

import feign.Client;
import feign.Request;
import okhttp3.OkHttpClient;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Collections;

/** 외부 HTTP 호출 예제. 호출이 이 메서드 노드 아래에 붙어야 한다 */
@Service
public class RemoteClient {

    /** RestTemplate 기본(HttpURLConnection): 200, 404(예외), 연결 실패(예외) */
    public String spring(String base) {
        RestTemplate rt = new RestTemplate();
        String body = rt.getForObject(base + "/app/target?x=1", String.class);
        try {
            rt.getForObject(base + "/app/target-404", String.class);
        } catch (RestClientException expected) {
            // 404 도 호출로 기록된다
        }
        try {
            rt.getForObject("http://127.0.0.1:1/refused", String.class);
        } catch (RestClientException expected) {
            // 연결 실패도 기록된다
        }
        return body;
    }

    /** RestTemplate + Apache HttpClient 5: 한 번만 기록. 그다음 HttpClient 5 를 직접 쓴 호출 */
    public String apache(String base) throws Exception {
        try (CloseableHttpClient http = HttpClients.createDefault()) {
            new RestTemplate(new HttpComponentsClientHttpRequestFactory(http))
                    .getForObject(base + "/app/target?via=spring", String.class);
            return http.execute(new HttpGet(base + "/app/target?via=apache"), r -> String.valueOf(r.getCode()));
        }
    }

    public String okhttp(String base) throws Exception {
        try (okhttp3.Response r = new OkHttpClient().newCall(new okhttp3.Request.Builder()
                .url(base + "/app/target?via=okhttp").build()).execute()) {
            return String.valueOf(r.code());
        }
    }

    public String feign(String base) throws Exception {
        try (feign.Response r = new Client.Default(null, null).execute(
                Request.create(Request.HttpMethod.GET, base + "/app/target?via=feign", Collections.emptyMap(),
                        null, StandardCharsets.UTF_8, null), new Request.Options())) {
            return String.valueOf(r.status());
        }
    }
}
