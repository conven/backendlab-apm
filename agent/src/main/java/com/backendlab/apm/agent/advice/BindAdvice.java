package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** PreparedStatement.set*(int, ...) / clearParameters: 바인드 값을 Statement 별로 기억한다 (기본 켜짐). */
public final class BindAdvice {
    private BindAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static boolean enter() {
        return Trace.bindEnter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter boolean outer,
                            @Advice.This Object statement,
                            @Advice.Origin("#m") String method,
                            @Advice.AllArguments Object[] args) {
        Trace.bindExit(outer, statement, method, args);
    }
}
