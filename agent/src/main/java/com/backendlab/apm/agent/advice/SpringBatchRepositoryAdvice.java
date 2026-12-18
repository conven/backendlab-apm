package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/**
 * org.springframework.batch.core.repository.support.SimpleJobRepository 의 public 메서드.
 * 잡/스텝 실행 이력(BATCH_ 테이블)을 저장하는 SQL 은 앱 SQL 이 아니라서 기록하지 않는다(가짜 N+1 방지).
 */
public final class SpringBatchRepositoryAdvice {
    private SpringBatchRepositoryAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static void enter() {
        Trace.quietEnter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit() {
        Trace.quietExit();
    }
}
