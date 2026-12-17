package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** 앱 메서드(@Controller, @Service, @Repository, @Component, 추가 패키지): 호출 흐름 트리의 한 노드. */
public final class FlowAdvice {
    private FlowAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter(@Advice.Origin("#t") String type, @Advice.Origin("#m") String method) {
        return Trace.flowEnter(type, method);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start, @Advice.Thrown Throwable thrown) {
        Trace.flowExit(start, thrown);
    }
}
