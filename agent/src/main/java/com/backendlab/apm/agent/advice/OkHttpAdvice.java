package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/** OkHttp RealCall.execute() (3.x, 4.x 이상) */
public final class OkHttpAdvice {
    private OkHttpAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter() {
        return Trace.httpEnter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start,
                            @Advice.This Object self,
                            @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object response,
                            @Advice.Thrown Throwable thrown) {
        Trace.httpExit(start, Trace.HTTP_OKHTTP, self, null, response, thrown);
    }
}
