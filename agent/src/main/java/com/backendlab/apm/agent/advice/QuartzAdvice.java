package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** org.quartz.Job.execute(JobExecutionContext) 구현 */
public final class QuartzAdvice {
    private QuartzAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter() {
        return Trace.beginBatch();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start, @Advice.This Object job, @Advice.Thrown Throwable thrown) {
        Trace.endBatchOf(start, job, thrown);
    }
}
