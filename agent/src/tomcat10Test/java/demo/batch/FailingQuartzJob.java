package demo.batch;

import org.quartz.Job;
import org.quartz.JobExecutionContext;

public class FailingQuartzJob implements Job {
    @Override
    public void execute(JobExecutionContext context) {
        throw new IllegalStateException("quartz failed");
    }
}
