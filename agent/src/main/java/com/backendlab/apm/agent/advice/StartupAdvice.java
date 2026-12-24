package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/** 앱 기동(StandardContext, SpringApplication)과 그 안의 단계(Bean, 매퍼 XML, jar 스캔 등). 무엇인지는 Trace 가 이름으로 정한다. */
public final class StartupAdvice {
    private StartupAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter(@Advice.Origin("#t") String type,
                             @Advice.Origin("#m") String method,
                             @Advice.This(optional = true, typing = Assigner.Typing.DYNAMIC) Object self,
                             @Advice.AllArguments Object[] args) {
        return Trace.startupEnter(type, method, self, args);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start,
                            @Advice.This(optional = true, typing = Assigner.Typing.DYNAMIC) Object self,
                            @Advice.Thrown Throwable thrown) {
        Trace.startupExit(start, self, thrown);
    }
}
