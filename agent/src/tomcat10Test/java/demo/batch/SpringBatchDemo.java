package demo.batch;

import org.slf4j.LoggerFactory;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.support.TaskExecutorJobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.repository.support.JobRepositoryFactoryBean;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;

/** Spring Batch 잡 하나를 실제 JobRepository(H2) 로 실행한다. 컨테이너 없이 빌더만 쓴다. */
public final class SpringBatchDemo {
    private SpringBatchDemo() {
    }

    public static JobExecution run(DataSource ds, boolean fail) throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("org/springframework/batch/core/schema-drop-h2.sql"),
                new ClassPathResource("org/springframework/batch/core/schema-h2.sql")).execute(ds);
        DataSourceTransactionManager tx = new DataSourceTransactionManager(ds);
        JobRepositoryFactoryBean f = new JobRepositoryFactoryBean();
        f.setDataSource(ds);
        f.setTransactionManager(tx);
        f.afterPropertiesSet();
        JobRepository repo = f.getObject();
        Job job = new JobBuilder(fail ? "failingSettleJob" : "settleJob", repo)
                .start(new StepBuilder("settle", repo).tasklet((contribution, chunk) -> {
                    try (Connection c = ds.getConnection();
                         PreparedStatement p = c.prepareStatement("SELECT COUNT(*) FROM item WHERE id > ?")) {
                        p.setInt(1, 0);
                        p.executeQuery().close();
                    }
                    LoggerFactory.getLogger("demo.batch").info("settled");
                    if (fail) throw new IllegalStateException("settle failed");
                    return RepeatStatus.FINISHED;
                }, tx).build())
                .build();
        TaskExecutorJobLauncher launcher = new TaskExecutorJobLauncher();
        launcher.setJobRepository(repo);
        launcher.afterPropertiesSet();
        return launcher.run(job, new JobParametersBuilder().addLong("t", System.nanoTime()).toJobParameters());
    }
}
