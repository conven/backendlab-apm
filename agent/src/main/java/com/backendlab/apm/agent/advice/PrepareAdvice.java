package com.backendlab.apm.agent.advice;

import com.backendlab.apm.agent.Trace;
import net.bytebuddy.asm.Advice;

/** Connection.prepareStatement / prepareCall: 만든 Statement 와 SQL 을 짝지어 둔다. */
public final class PrepareAdvice {
    private PrepareAdvice() {
    }

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static long enter() {
        return Trace.prepareEnter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter long start,
                            @Advice.Return(typing = net.bytebuddy.implementation.bytecode.assign.Assigner.Typing.DYNAMIC) Object statement,
                            @Advice.Argument(0) Object sql,
                            @Advice.Thrown Throwable thrown) {
        Trace.prepareExit(start, statement, sql, thrown);
    }
}
