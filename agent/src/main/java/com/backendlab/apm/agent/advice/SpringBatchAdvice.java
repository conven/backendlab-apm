package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** org.springframework.batch.core.job.AbstractJob.execute(JobExecution) */
public final class SpringBatchAdvice {
    private SpringBatchAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter() {
        return Trace.beginBatch();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start, @Advice.This Object job, @Advice.Argument(0) Object execution,
                            @Advice.Thrown Throwable thrown) {
        Trace.endSpringBatch(start, job, execution, thrown);
    }
}
