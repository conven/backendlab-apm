package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** DispatcherServlet.processHandlerException(req, resp, handler, ex): 200 으로 응답해도 에러로 표시한다. */
public final class HandledErrorAdvice {
    private HandledErrorAdvice() {
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Argument(3) Object ex, @Advice.Thrown Throwable rethrown) {
        Trace.handlerException(ex, rethrown);
    }
}
