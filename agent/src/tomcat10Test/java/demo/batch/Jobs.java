package demo.batch;

import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;

/** 시험용 @Scheduled 배치 (에이전트가 무시하는 com.backendlab.apm 패키지 밖에 둔다) */
public class Jobs {
    private final DataSource ds;

    public Jobs(DataSource ds) {
        this.ds = ds;
    }

    @Scheduled(fixedDelay = 60000)
    public void cleanup() {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("UPDATE item SET name = name");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        LoggerFactory.getLogger("demo.batch").info("cleanup done");
    }
}
