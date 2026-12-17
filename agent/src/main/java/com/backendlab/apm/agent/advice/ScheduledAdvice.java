package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** Spring @Scheduled 메서드 하나의 실행을 배치 한 건으로 기록한다. */
public final class ScheduledAdvice {
    private ScheduledAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter() {
        return Trace.beginBatch();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start,
                            @Advice.Origin("#t.#m") String name,
                            @Advice.Thrown Throwable thrown) {
        Trace.endBatch(start, "@Scheduled " + name, thrown);
    }
}
