package sample.boot;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 기동 분석 시험용: 기동 때 SQL 을 반복하는 Bean, 느린 클라이언트, 러너 */
@Configuration
class StartupSamples {

    /** 코드 테이블을 한 건씩 읽어 캐시를 채운다 */
    @Component
    static class CodeCache {
        private final JdbcTemplate jdbc;

        CodeCache(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @PostConstruct
        void load() {
            for (int i = 0; i < 30; i++) {
                jdbc.queryForList("SELECT id, name FROM item WHERE id = ?", i);
            }
            pause(400);
        }
    }

    static class SearchClient {
        SearchClient() {
            pause(Integer.getInteger("sample.client.delay", 900));
        }
    }

    @Bean
    SearchClient searchClient() {
        return new SearchClient();
    }

    @Bean
    CommandLineRunner warmUp() {
        return args -> pause(250);
    }

    static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
