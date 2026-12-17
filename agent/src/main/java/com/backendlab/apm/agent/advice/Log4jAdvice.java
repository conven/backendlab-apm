package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** org.apache.logging.log4j.core.config.LoggerConfig.log(LogEvent[, predicate]) */
public final class Log4jAdvice {
    private Log4jAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static void enter(@Advice.Argument(0) Object event) {
        Trace.log4jEnter(event);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit() {
        Trace.log4jExit();
    }
}
