package com.backendlab.apm.agent;

import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 이름만 보고 바로 건너뛸 클래스. 상위 타입을 따라 올라가는 비싼 검사 전에 걸러서 WAS 기동을 늦추지 않는다.
 * 라이브러리 패키지는 건너뛰되, 실제 계측 지점 몇 개는 남긴다.
 * 커넥션 풀(Hikari, DBCP, Tomcat JDBC 등)은 건너뛰어도 그 안의 JDBC 드라이버가 계측되므로 SQL 은 기록된다.
 */
final class Skip implements ElementMatcher<TypeDescription> {
    private static final String[] PREFIXES = {
            "java.", "javax.", "jakarta.", "jdk.", "sun.", "com.sun.", "net.bytebuddy.", "com.backendlab.apm.",
            "org.springframework.", "org.apache.", "org.hibernate.", "org.jboss.", "org.glassfish.", "org.eclipse.",
            "com.fasterxml.", "com.google.", "kotlin.", "kotlinx.", "scala.", "groovy.", "org.codehaus.",
            "io.netty.", "reactor.", "io.micrometer.", "io.swagger.", "springfox.", "org.aspectj.", "org.objectweb.",
            "org.yaml.", "org.json.", "org.thymeleaf.", "org.attoparser.", "org.unbescape.", "freemarker.",
            "ch.qos.logback.", "org.slf4j.", "org.junit.", "org.mockito.", "com.intellij.", "org.jetbrains.",
            "com.zaxxer.", "org.mybatis.", "lombok.", "org.quartz.core.", "org.quartz.impl.", "org.quartz.simpl.",
            "org.quartz.utils.", "org.quartz.spi.",
    };

    /** 건너뛰는 패키지 안의 계측 지점 */
    private static final Set<String> KEEP = new HashSet<String>(Arrays.asList(
            "org.apache.catalina.core.StandardHostValve",
            "org.springframework.web.servlet.DispatcherServlet",
            "org.springframework.batch.core.job.AbstractJob",
            "org.springframework.batch.core.repository.support.SimpleJobRepository",
            "org.springframework.scheduling.quartz.QuartzJobBean",
            "org.apache.ibatis.executor.BaseExecutor",
            "org.apache.logging.log4j.core.config.LoggerConfig",
            "ch.qos.logback.classic.Logger",
            // 외부 HTTP 호출
            "org.springframework.http.client.AbstractClientHttpRequest",
            "org.apache.http.impl.client.InternalHttpClient",
            "org.apache.http.impl.client.MinimalHttpClient",
            "org.apache.hc.client5.http.impl.classic.InternalHttpClient",
            "org.apache.hc.client5.http.impl.classic.MinimalHttpClient",
            "okhttp3.RealCall",
            "okhttp3.internal.connection.RealCall",
            "feign.Client$Default",
            "feign.DefaultClient",
            // 앱 기동
            "org.apache.catalina.core.StandardContext",
            "org.apache.catalina.startup.ContextConfig",
            "org.apache.tomcat.util.scan.StandardJarScanner",
            "org.springframework.boot.SpringApplication",
            "org.springframework.context.support.AbstractApplicationContext",
            "org.springframework.context.support.PostProcessorRegistrationDelegate",
            "org.springframework.context.support.DefaultLifecycleProcessor",
            "org.springframework.beans.factory.support.AbstractAutowireCapableBeanFactory",
            "org.apache.ibatis.builder.xml.XMLMapperBuilder"));

    /** 건너뛰는 패키지 안의 JDBC 드라이버 */
    private static final String[] KEEP_PREFIXES = {"org.apache.derby."};

    @Override
    public boolean matches(TypeDescription type) {
        return skipName(type.getName());
    }

    /** 계측 지점으로 남겨 둔 클래스인지 */
    static boolean isKept(String name) {
        return KEEP.contains(name);
    }

    static boolean skipName(String name) {
        for (String p : PREFIXES) {
            if (name.startsWith(p)) {
                if (KEEP.contains(name)) {
                    return false;
                }
                for (String k : KEEP_PREFIXES) {
                    if (name.startsWith(k)) {
                        return false;
                    }
                }
                return true;
            }
        }
        return false;
    }
}
