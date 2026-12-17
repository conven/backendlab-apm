package com.backendlab.apm.ide;

import java.util.List;
import java.util.Locale;

/** 에이전트를 붙일 실행인지 판정한다. IntelliJ API 없이 테스트할 수 있게 분리했다. */
public final class AgentTarget {
    public static final String TOMCAT_MAIN = "org.apache.catalina.startup.Bootstrap";

    private AgentTarget() {
    }

    /**
     * @param typeId    실행 구성 타입 ID (예: Application, SpringBootApplicationConfigurationType, JUnit)
     * @param mainClass 메인 클래스
     * @param classPath 클래스패스 항목
     */
    public static boolean isTarget(String typeId, String mainClass, List<String> classPath) {
        if (TOMCAT_MAIN.equals(mainClass)) return true; // Smart Tomcat 등 외부 Tomcat
        String type = typeId == null ? "" : typeId.toLowerCase(Locale.ROOT);
        if (type.contains("junit") || type.contains("testng")) return false;
        if (type.contains("springboot")) return true; // Ultimate Spring Boot 실행 구성
        if (!"application".equals(type)) return false;
        // Community 의 Application 실행 구성으로 띄운 Spring Boot 앱 (내장 Tomcat)
        boolean boot = false, tomcat = false;
        for (String p : classPath) {
            String n = p.replace('\\', '/').toLowerCase(Locale.ROOT);
            int slash = n.lastIndexOf('/');
            String file = slash >= 0 ? n.substring(slash + 1) : n;
            if (file.startsWith("spring-boot-") || n.contains("/org.springframework.boot/spring-boot/")) boot = true;
            if (file.startsWith("tomcat-embed-core") || n.contains("/tomcat-embed-core/")) tomcat = true;
        }
        return boot && tomcat;
    }

    /** 폴더 이름으로 안전한 WAS 이름. 에이전트의 AgentConfig.sanitize 와 같은 규칙. */
    public static String sanitize(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 80; i++) {
            char c = name.charAt(i);
            sb.append(Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.' ? c : '_');
        }
        String s = sb.toString().replaceFirst("^\\.+", "");
        return s.isEmpty() ? "app" : s;
    }
}
