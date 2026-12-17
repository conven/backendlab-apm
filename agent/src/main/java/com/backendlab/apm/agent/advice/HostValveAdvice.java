package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.RequestTracker;
import net.bytebuddy.asm.Advice;

/**
 * org.apache.catalina.core.StandardHostValve.invoke(Request, Response) 에 인라인된다.
 * 계측 코드의 예외는 suppress 로 앱에 전파하지 않는다.
 */
public final class HostValveAdvice {
    private HostValveAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter() {
        return RequestTracker.enter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start,
                            @Advice.Argument(0) Object request,
                            @Advice.Argument(1) Object response,
                            @Advice.Thrown Throwable thrown) {
        RequestTracker.exit(start, request, response, thrown);
    }
}
