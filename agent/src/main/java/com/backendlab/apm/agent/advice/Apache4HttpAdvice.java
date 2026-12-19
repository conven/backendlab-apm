package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/** Apache HttpClient 4 InternalHttpClient/MinimalHttpClient.doExecute(HttpHost, HttpRequest, HttpContext) */
public final class Apache4HttpAdvice {
    private Apache4HttpAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter() {
        return Trace.httpEnter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start,
                            @Advice.AllArguments Object[] args,
                            @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object response,
                            @Advice.Thrown Throwable thrown) {
        Trace.httpExit(start, Trace.HTTP_APACHE4, null, args, response, thrown);
    }
}
