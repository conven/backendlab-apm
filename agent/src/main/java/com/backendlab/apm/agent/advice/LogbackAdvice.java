package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** ch.qos.logback.classic.Logger.callAppenders(ILoggingEvent) */
public final class LogbackAdvice {
    private LogbackAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static void enter(@Advice.Argument(0) Object event) {
        Trace.logback(event);
    }
}
