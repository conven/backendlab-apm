package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** MyBatis BaseExecutor.query(6개 인자) / update(2개 인자): 실행 중인 mapper ID 를 SQL 에 붙인다. */
public final class MapperAdvice {
    private MapperAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static boolean enter(@Advice.Argument(0) Object mappedStatement) {
        return Trace.mapperEnter(mappedStatement);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter boolean pushed) {
        Trace.mapperExit(pushed);
    }
}
