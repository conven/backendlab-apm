package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** Statement.execute* : 가장 바깥 호출만 SQL 한 건으로 기록한다 (커넥션 풀 래퍼 중복 제거). */
public final class ExecuteAdvice {
    private ExecuteAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter() {
        return Trace.executeEnter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start,
                            @Advice.This Object statement,
                            @Advice.AllArguments Object[] args,
                            @Advice.Thrown Throwable thrown) {
        Trace.executeExit(start, statement, args, thrown);
    }
}
