package com.backendlab.apm.agent;

import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.description.annotation.AnnotationDescription;
import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;
import net.bytebuddy.utility.JavaModule;

import java.net.URL;
import java.security.CodeSource;
import java.security.ProtectionDomain;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static net.bytebuddy.matcher.ElementMatchers.isAbstract;
import static net.bytebuddy.matcher.ElementMatchers.isBridge;
import static net.bytebuddy.matcher.ElementMatchers.isEquals;
import static net.bytebuddy.matcher.ElementMatchers.isHashCode;
import static net.bytebuddy.matcher.ElementMatchers.isMethod;
import static net.bytebuddy.matcher.ElementMatchers.isNative;
import static net.bytebuddy.matcher.ElementMatchers.isSynthetic;
import static net.bytebuddy.matcher.ElementMatchers.isToString;
import static net.bytebuddy.matcher.ElementMatchers.nameStartsWith;
import static net.bytebuddy.matcher.ElementMatchers.not;

/**
 * 메서드 흐름 대상 고르기.
 * 클래스: 스테레오타입(@Controller, @RestController, @Service, @Repository, @Component, 이를 메타로 단 어노테이션 포함)
 * 또는 추가 패키지. 프레임워크, 프록시, DTO/VO, 예외 클래스는 뺀다.
 * jar 에서 읽은 클래스(라이브러리, 사내 공통 jar)는 사용자가 직접 넣은 패키지(extra)가 아니면 뺀다.
 * 프로젝트 클래스는 IDE 실행 시 빌드 폴더(classes)에서, 배포본은 WEB-INF/classes, BOOT-INF/classes 에서 읽힌다.
 * 메서드: 필드 접근자(getter/setter), toString/equals/hashCode, 람다, 추상/네이티브/합성 메서드는 뺀다.
 */
final class FlowMatchers {
    private static final Set<String> STEREOTYPES = new HashSet<String>(Arrays.asList(
            "org.springframework.stereotype.Controller",
            "org.springframework.stereotype.Service",
            "org.springframework.stereotype.Repository",
            "org.springframework.stereotype.Component",
            "org.springframework.web.bind.annotation.RestController"));

    private static final String[] FRAMEWORK = {
            "org.springframework.", "org.apache.", "org.mybatis.", "org.hibernate.", "com.zaxxer.", "ch.qos.",
            "com.fasterxml.", "io.micrometer.", "reactor.", "kotlin.", "org.slf4j.", "org.aspectj.", "io.swagger.",
            "springfox.", "org.thymeleaf.", "org.quartz.", "com.backendlab.apm."
    };

    private static final String[] DTO_SUFFIXES = {"Dto", "DTO", "Vo", "VO", "Entity"};

    private FlowMatchers() {
    }

    static AgentBuilder.RawMatcher raw(final List<String> packages, final List<String> extra) {
        final ElementMatcher<TypeDescription> types = types(packages);
        return new AgentBuilder.RawMatcher() {
            @Override
            public boolean matches(TypeDescription type, ClassLoader loader, JavaModule module,
                                   Class<?> redefined, ProtectionDomain domain) {
                try {
                    // 위치 검사가 상위 어노테이션을 따라가는 검사보다 싸서 먼저 한다
                    if (fromLibrary(domain) && !inPackages(type.getName(), extra)) {
                        return false;
                    }
                    return types.matches(type);
                } catch (Throwable e) {
                    return false;
                }
            }
        };
    }

    static boolean fromLibrary(ProtectionDomain domain) {
        if (domain == null) {
            return false;
        }
        CodeSource cs = domain.getCodeSource();
        URL url = cs == null ? null : cs.getLocation();
        return url != null && libraryLocation(url.toString());
    }

    /**
     * jar/zip 이면 라이브러리. 단 war/jar 안의 WEB-INF/classes, BOOT-INF/classes 는 프로젝트 클래스다.
     * Spring Boot 3.2+ fat jar 는 jar:nested:/app.jar/!BOOT-INF/classes/!/ 처럼 앞에 '/' 대신 '!' 가 온다.
     */
    static boolean libraryLocation(String location) {
        String s = location.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        if (s.contains("web-inf/classes") || s.contains("boot-inf/classes")) {
            return false;
        }
        return s.endsWith(".jar") || s.endsWith(".zip") || s.contains(".jar!") || s.contains(".zip!")
                || s.endsWith(".jar/") || s.startsWith("jar:");
    }

    static ElementMatcher<TypeDescription> types(final List<String> packages) {
        return new ElementMatcher<TypeDescription>() {
            @Override
            public boolean matches(TypeDescription t) {
                try {
                    if (t.isInterface() || t.isAnnotation() || t.isEnum() || t.isPrimitive() || t.isArray()) {
                        return false;
                    }
                    String name = t.getName();
                    if (name.contains("$$") || name.contains("$Proxy") || name.contains("CGLIB")) {
                        return false;
                    }
                    for (String f : FRAMEWORK) {
                        if (name.startsWith(f)) {
                            return false;
                        }
                    }
                    if (stereotype(t, 0)) {
                        return true;
                    }
                    if (inPackages(name, packages)) {
                        for (String s : DTO_SUFFIXES) {
                            if (name.endsWith(s)) {
                                return false;
                            }
                        }
                        return !isThrowable(t);
                    }
                    return false;
                } catch (Throwable e) {
                    return false;
                }
            }
        };
    }

    static ElementMatcher<MethodDescription> methods() {
        return isMethod().and(not(isAbstract())).and(not(isNative())).and(not(isSynthetic())).and(not(isBridge()))
                .and(not(isToString())).and(not(isEquals())).and(not(isHashCode()))
                .and(not(nameStartsWith("lambda$")))
                .and(not(new ElementMatcher<MethodDescription>() {
                    @Override
                    public boolean matches(MethodDescription m) {
                        return isFieldAccessor(m);
                    }
                }));
    }

    static boolean inPackages(String name, List<String> packages) {
        for (String p : packages) {
            if (name.startsWith(p + ".")) {
                return true;
            }
        }
        return false;
    }

    /** getName() / isActive() / setName(x) 처럼 같은 이름의 필드가 있는 접근자. getUserList() 같은 서비스 메서드는 남긴다. */
    static boolean isFieldAccessor(MethodDescription m) {
        try {
            String n = m.getName();
            int params = m.getParameters().size();
            boolean isVoid = m.getReturnType().represents(void.class);
            String prop;
            if (n.startsWith("get") && n.length() > 3 && params == 0 && !isVoid) {
                prop = n.substring(3);
            } else if (n.startsWith("is") && n.length() > 2 && params == 0 && !isVoid) {
                prop = n.substring(2);
            } else if (n.startsWith("set") && n.length() > 3 && params == 1) {
                prop = n.substring(3);
            } else {
                return false;
            }
            String field = Character.toLowerCase(prop.charAt(0)) + prop.substring(1);
            TypeDescription owner = m.getDeclaringType().asErasure();
            return !owner.getDeclaredFields().filter(net.bytebuddy.matcher.ElementMatchers.named(field)).isEmpty()
                    || !owner.getDeclaredFields().filter(net.bytebuddy.matcher.ElementMatchers.named(prop)).isEmpty();
        } catch (Throwable e) {
            return false;
        }
    }

    private static boolean stereotype(TypeDescription type, int depth) {
        for (AnnotationDescription a : type.getDeclaredAnnotations()) {
            TypeDescription at = a.getAnnotationType();
            String name = at.getName();
            if (STEREOTYPES.contains(name)) {
                return true;
            }
            // @Configuration, @ControllerAdvice, 사내 커스텀 어노테이션처럼 메타로 단 경우
            if (depth < 3 && !name.startsWith("java.") && !name.startsWith("kotlin.")) {
                try {
                    if (stereotype(at, depth + 1)) {
                        return true;
                    }
                } catch (Throwable ignore) {
                    // 어노테이션 클래스를 못 읽으면 건너뛴다
                }
            }
        }
        return false;
    }

    private static boolean isThrowable(TypeDescription t) {
        try {
            TypeDescription.Generic cur = t.getSuperClass();
            int guard = 0;
            while (cur != null && guard++ < 20) {
                if (cur.asErasure().getName().equals("java.lang.Throwable")) {
                    return true;
                }
                cur = cur.asErasure().getSuperClass();
            }
        } catch (Throwable ignore) {
            // 모르면 예외 클래스가 아닌 것으로 본다
        }
        return false;
    }
}
