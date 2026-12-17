package com.backendlab.apm.ide;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgentTargetTest {
    private static final List<String> BOOT_CP = List.of(
            "/home/u/.gradle/caches/.../spring-boot-3.5.16.jar",
            "/home/u/.m2/repository/org/apache/tomcat/embed/tomcat-embed-core/10.1.63/tomcat-embed-core-10.1.63.jar");

    @Test
    void smartTomcatBootstrap() {
        assertTrue(AgentTarget.isTarget("com.poratu.idea.plugins.tomcat", AgentTarget.TOMCAT_MAIN, List.of()));
    }

    @Test
    void springBootRunConfigurations() {
        assertTrue(AgentTarget.isTarget("SpringBootApplicationConfigurationType", "a.App", List.of()));
        assertTrue(AgentTarget.isTarget("Application", "a.App", BOOT_CP));
    }

    @Test
    void notTargets() {
        assertFalse(AgentTarget.isTarget("JUnit", "x", BOOT_CP));
        assertFalse(AgentTarget.isTarget("Application", "a.Main", List.of("/x/commons-lang3.jar")));
        assertFalse(AgentTarget.isTarget("Application", "a.Main", List.of("C:\\m2\\spring-boot-3.5.16.jar")));
    }

    @Test
    void sanitize() {
        assertEquals("my_tomcat_9", AgentTarget.sanitize("my tomcat/9"));
        assertEquals("app", AgentTarget.sanitize(".."));
        assertEquals("한글서버", AgentTarget.sanitize("한글서버"));
    }
}
