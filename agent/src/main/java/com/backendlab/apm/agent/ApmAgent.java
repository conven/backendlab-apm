package com.backendlab.apm.agent;

import com.backendlab.apm.agent.advice.Apache4HttpAdvice;
import com.backendlab.apm.agent.advice.Apache5HttpAdvice;
import com.backendlab.apm.agent.advice.BindAdvice;
import com.backendlab.apm.agent.advice.FeignHttpAdvice;
import com.backendlab.apm.agent.advice.OkHttpAdvice;
import com.backendlab.apm.agent.advice.SpringHttpAdvice;
import com.backendlab.apm.agent.advice.ExecuteAdvice;
import com.backendlab.apm.agent.advice.FlowAdvice;
import com.backendlab.apm.agent.advice.HandledErrorAdvice;
import com.backendlab.apm.agent.advice.HostValveAdvice;
import com.backendlab.apm.agent.advice.Log4jAdvice;
import com.backendlab.apm.agent.advice.LogbackAdvice;
import com.backendlab.apm.agent.advice.MapperAdvice;
import com.backendlab.apm.agent.advice.PrepareAdvice;
import com.backendlab.apm.agent.advice.QuartzAdvice;
import com.backendlab.apm.agent.advice.ScheduledAdvice;
import com.backendlab.apm.agent.advice.SpringBatchAdvice;
import com.backendlab.apm.agent.advice.SpringBatchRepositoryAdvice;
import com.backendlab.apm.agent.advice.StartupAdvice;
import net.bytebuddy.ByteBuddy;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.dynamic.scaffold.MethodGraph;
import net.bytebuddy.dynamic.scaffold.TypeValidation;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.asm.AsmVisitorWrapper;
import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.matcher.ElementMatcher;
import net.bytebuddy.utility.JavaModule;

import java.lang.instrument.Instrumentation;

import static net.bytebuddy.matcher.ElementMatchers.any;
import static net.bytebuddy.matcher.ElementMatchers.declaresMethod;
import static net.bytebuddy.matcher.ElementMatchers.hasSuperType;
import static net.bytebuddy.matcher.ElementMatchers.isAbstract;
import static net.bytebuddy.matcher.ElementMatchers.isAnnotatedWith;
import static net.bytebuddy.matcher.ElementMatchers.isBootstrapClassLoader;
import static net.bytebuddy.matcher.ElementMatchers.isInterface;
import static net.bytebuddy.matcher.ElementMatchers.isMethod;
import static net.bytebuddy.matcher.ElementMatchers.isPublic;
import static net.bytebuddy.matcher.ElementMatchers.isSynthetic;
import static net.bytebuddy.matcher.ElementMatchers.nameStartsWith;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.namedOneOf;
import static net.bytebuddy.matcher.ElementMatchers.not;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;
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
            install(inst, config);
            AgentLog.info("started: " + config.wasDir() + (config.bind() ? "" : " (bind values off)")
                    + (config.flow() ? "" : " (method flow off)")
                    + (config.allPackages().isEmpty() ? "" : " packages=" + config.allPackages()));
        } catch (Throwable t) {
            AgentLog.error("disabled", t);
        }
    }

    private static final String SCHEDULED = "org.springframework.scheduling.annotation.Scheduled";
    private static final String SCHEDULES = "org.springframework.scheduling.annotation.Schedules";

    private static void install(Instrumentation inst, AgentConfig config) {
        // 기존 메서드 안에 코드만 넣으므로 상위 클래스 메서드 분석과 생성 클래스 검증은 필요 없다 (기동 시간)
        ByteBuddy byteBuddy = new ByteBuddy()
                .with(MethodGraph.Compiler.ForDeclaredMethods.INSTANCE)
                .with(TypeValidation.DISABLED);
        AgentBuilder builder = new AgentBuilder.Default(byteBuddy)
                // 클래스에 필드나 메서드를 추가하지 않는다 (디버그 핫스왑 유지)
                .disableClassFormatChanges()
                // 이름으로 먼저 거르고(라이브러리), 부트스트랩 클래스는 보지 않는다
                .ignore(new Skip()).or(isSynthetic()).or(any(), isBootstrapClassLoader())
                // 상위 타입 정보를 클래스로더별로 캐시한다
                .with(new TypeCache())
                .with(new FailureListener())
                // 요청
                .type(named("org.apache.catalina.core.StandardHostValve"))
                .transform(advice(HostValveAdvice.class, named("invoke").and(takesArguments(2))))
                // 앱이 처리한 예외
                .type(named("org.springframework.web.servlet.DispatcherServlet"))
                .transform(advice(HandledErrorAdvice.class, named("processHandlerException").and(takesArguments(4))))
                // JDBC
                .type(not(isInterface()).and(hasSuperType(named("java.sql.Connection"))))
                .transform(advice(PrepareAdvice.class, namedOneOf("prepareStatement", "prepareCall")
                        .and(takesArgument(0, String.class)).and(not(isAbstract()))))
                .type(not(isInterface()).and(hasSuperType(named("java.sql.Statement"))))
                .transform(advice(ExecuteAdvice.class, namedOneOf("execute", "executeQuery", "executeUpdate",
                        "executeBatch", "executeLargeUpdate", "executeLargeBatch").and(not(isAbstract()))))
                // MyBatis
                .type(named("org.apache.ibatis.executor.BaseExecutor"))
                .transform(advice(MapperAdvice.class, named("query").and(takesArguments(6))
                        .or(named("update").and(takesArguments(2)))))
                // 로그
                .type(named("ch.qos.logback.classic.Logger"))
                .transform(advice(LogbackAdvice.class, named("callAppenders").and(takesArguments(1))))
                .type(named("org.apache.logging.log4j.core.config.LoggerConfig"))
                .transform(advice(Log4jAdvice.class, named("log")
                        .and(takesArgument(0, named("org.apache.logging.log4j.core.LogEvent")))
                        .and(takesArguments(1).or(takesArguments(2)))))
                // 외부 HTTP 호출. 겹치면(RestTemplate 안의 Apache HttpClient 등) 가장 바깥만 기록한다
                .type(named("org.springframework.http.client.AbstractClientHttpRequest"))
                .transform(advice(SpringHttpAdvice.class, named("execute").and(takesArguments(0))))
                .type(namedOneOf("org.apache.http.impl.client.InternalHttpClient",
                        "org.apache.http.impl.client.MinimalHttpClient"))
                .transform(advice(Apache4HttpAdvice.class, named("doExecute").and(takesArguments(3))))
                .type(namedOneOf("org.apache.hc.client5.http.impl.classic.InternalHttpClient",
                        "org.apache.hc.client5.http.impl.classic.MinimalHttpClient"))
                .transform(advice(Apache5HttpAdvice.class, named("doExecute").and(takesArguments(3))))
                .type(namedOneOf("okhttp3.RealCall", "okhttp3.internal.connection.RealCall"))
                .transform(advice(OkHttpAdvice.class, named("execute").and(takesArguments(0))))
                // Feign 12 이하는 Client.Default, 13 이상은 DefaultClient 에 구현이 있다
                .type(namedOneOf("feign.Client$Default", "feign.DefaultClient"))
                .transform(advice(FeignHttpAdvice.class, named("execute").and(takesArguments(2))))
                // 앱 기동: 외부 Tomcat 은 StandardContext, Spring Boot 는 SpringApplication.run 이 한 건이고 나머지는 그 안의 단계
                .type(named("org.apache.catalina.core.StandardContext"))
                .transform(advice(StartupAdvice.class, named("startInternal").and(takesArguments(0))
                        .or(namedOneOf("listenerStart", "filterStart").and(takesArguments(0)))
                        .or(named("loadOnStartup").and(takesArguments(1)))))
                .type(named("org.apache.catalina.startup.ContextConfig"))
                .transform(advice(StartupAdvice.class, named("webConfig").and(takesArguments(0))))
                .type(named("org.apache.tomcat.util.scan.StandardJarScanner"))
                .transform(advice(StartupAdvice.class, named("scan").and(takesArguments(3))))
                .type(named("org.springframework.boot.SpringApplication"))
                .transform(advice(StartupAdvice.class, named("run").and(takesArguments(1)).and(takesArgument(0, String[].class))
                        .or(named("callRunner").and(takesArguments(2)))))
                .type(named("org.springframework.context.support.AbstractApplicationContext"))
                .transform(advice(StartupAdvice.class, named("refresh").and(takesArguments(0))))
                .type(named("org.springframework.context.support.PostProcessorRegistrationDelegate"))
                .transform(advice(StartupAdvice.class, named("invokeBeanFactoryPostProcessors").and(takesArguments(2))
                        .and(takesArgument(0, nameStartsWith("org.springframework.beans.factory.config.Configurable")))))
                .type(named("org.springframework.context.support.DefaultLifecycleProcessor"))
                .transform(advice(StartupAdvice.class, named("doStart").and(takesArgument(1, String.class))))
                .type(named("org.springframework.beans.factory.support.AbstractAutowireCapableBeanFactory"))
                .transform(advice(StartupAdvice.class, named("createBean").and(takesArguments(3))
                        .and(takesArgument(0, String.class))))
                .type(named("org.apache.ibatis.builder.xml.XMLMapperBuilder"))
                .transform(advice(StartupAdvice.class, named("parse").and(takesArguments(0))))
                .type(not(isInterface()).and(hasSuperType(named("java.sql.Driver"))))
                .transform(advice(StartupAdvice.class, named("connect").and(takesArguments(2))
                        .and(takesArgument(0, String.class)).and(not(isAbstract()))))
                // 배치
                .type(declaresMethod(isAnnotatedWith(namedOneOf(SCHEDULED, SCHEDULES))))
                .transform(advice(ScheduledAdvice.class, isAnnotatedWith(namedOneOf(SCHEDULED, SCHEDULES))
                        .and(not(isAbstract()))))
                .type(not(isInterface()).and(hasSuperType(named("org.quartz.Job"))))
                .transform(advice(QuartzAdvice.class, named("execute").and(takesArguments(1)).and(not(isAbstract()))))
                .type(named("org.springframework.batch.core.job.AbstractJob"))
                .transform(advice(SpringBatchAdvice.class, named("execute").and(takesArguments(1))))
                .type(named("org.springframework.batch.core.repository.support.SimpleJobRepository"))
                .transform(advice(SpringBatchRepositoryAdvice.class, isPublic().and(not(isAbstract())).and(isMethod())));
        if (config.flow()) {
            // 메서드 흐름: 앱 클래스에만. 다른 계측과 같은 메서드에 겹쳐도 된다
            builder = builder
                    .type(FlowMatchers.raw(config.allPackages(), config.extra()))
                    .transform(advice(FlowAdvice.class, FlowMatchers.methods()));
        }
        if (config.bind()) {
            // 바인드 값: 기본 켜짐. 껐으면 계측하지 않는다
            builder = builder
                    .type(not(isInterface()).and(hasSuperType(named("java.sql.PreparedStatement"))))
                    .transform(advice(BindAdvice.class, not(isAbstract()).and(
                            nameStartsWith("set").and(takesArgument(0, int.class))
                                    .and(takesArguments(2).or(takesArguments(3)).or(takesArguments(4)))
                                    .or(named("clearParameters").and(takesArguments(0))))));
        }
        // 바이트를 먼저 훑어 계측될 수 없는 클래스는 ByteBuddy 까지 보내지 않는다
        inst.addTransformer(new QuickFilter(builder.makeRaw(), config.allPackages()));
    }

    private static AgentBuilder.Transformer advice(final Class<?> adviceClass,
                                                   final ElementMatcher<? super MethodDescription> methods) {
        // Advice 는 한 번만 만든다. 클래스마다 만들면 advice 클래스를 매번 다시 읽어 기동이 크게 느려진다
        final AsmVisitorWrapper visitor = Advice.to(adviceClass).on(methods);
        return (builder, type, loader, module, domain) -> builder.visit(visitor);
    }

    private static final class FailureListener extends AgentBuilder.Listener.Adapter {
        private final java.util.concurrent.atomic.AtomicInteger errors = new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public void onError(String typeName, ClassLoader classLoader, JavaModule module, boolean loaded, Throwable throwable) {
            // 상위 타입을 못 찾는 클래스 등은 흔하다. 콘솔을 어지럽히지 않게 몇 건만 남긴다
            if (errors.incrementAndGet() <= 5) {
                AgentLog.error("instrumentation skipped: " + typeName, throwable);
            }
        }

    }
}
