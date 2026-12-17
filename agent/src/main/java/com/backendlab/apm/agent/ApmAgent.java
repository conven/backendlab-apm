package com.backendlab.apm.agent;

import com.backendlab.apm.agent.advice.HostValveAdvice;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.utility.JavaModule;

import java.lang.instrument.Instrumentation;

import static net.bytebuddy.matcher.ElementMatchers.nameStartsWith;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;

/**
 * -javaagent 진입점. 어떤 실패도 WAS 기동을 막지 않는다.
 */
public final class ApmAgent {

    private static volatile boolean started;

    private ApmAgent() {
    }

    public static void premain(String args, Instrumentation inst) {
        start(args, inst);
    }

    public static void agentmain(String args, Instrumentation inst) {
        start(args, inst);
    }

    private static synchronized void start(String args, Instrumentation inst) {
        if (started) {
            return;
        }
        started = true;
        try {
            AgentConfig config = AgentConfig.parse(args);
            RecordWriter.start(config);
            install(inst);
            AgentLog.info("started: " + config.wasDir());
        } catch (Throwable t) {
            AgentLog.error("disabled", t);
        }
    }

    private static void install(Instrumentation inst) {
        new AgentBuilder.Default()
                // 클래스에 필드나 메서드를 추가하지 않는다 (디버그 핫스왑 유지)
                .disableClassFormatChanges()
                .ignore(nameStartsWith("com.backendlab.apm.")
                        .or(nameStartsWith("net.bytebuddy."))
                        .or(nameStartsWith("java."))
                        .or(nameStartsWith("sun."))
                        .or(nameStartsWith("jdk.")))
                .with(new FailureListener())
                .type(named("org.apache.catalina.core.StandardHostValve"))
                .transform((builder, type, loader, module, domain) -> builder
                        .visit(Advice.to(HostValveAdvice.class).on(named("invoke").and(takesArguments(2)))))
                .installOn(inst);
    }

    private static final class FailureListener extends AgentBuilder.Listener.Adapter {
        @Override
        public void onError(String typeName, ClassLoader classLoader, JavaModule module, boolean loaded, Throwable throwable) {
            AgentLog.error("instrumentation failed: " + typeName, throwable);
        }

        @Override
        public void onTransformation(TypeDescription typeDescription, ClassLoader classLoader, JavaModule module,
                                     boolean loaded, DynamicType dynamicType) {
            AgentLog.info("instrumented " + typeDescription.getName());
        }
    }
}
