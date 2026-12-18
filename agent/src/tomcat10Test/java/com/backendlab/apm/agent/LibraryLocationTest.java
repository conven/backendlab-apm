package com.backendlab.apm.agent;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;

import static org.junit.jupiter.api.Assertions.*;

/** 흐름 대상에서 라이브러리 jar 를 빼고, war/fat jar 안의 프로젝트 클래스는 남기는지 */
class LibraryLocationTest {

    private static boolean library(String location) throws Exception {
        File jar = new File(System.getProperty("apm.agentJar"));
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toURI().toURL()}, null)) {
            Method m = cl.loadClass("com.backendlab.apm.agent.FlowMatchers").getDeclaredMethod("libraryLocation", String.class);
            m.setAccessible(true);
            return (Boolean) m.invoke(null, location);
        }
    }

    @Test
    void projectClassesInsideWarAndBootJarAreNotLibraries() throws Exception {
        assertFalse(library("file:/work/app/target/classes/"));
        assertFalse(library("file:/tomcat/webapps/app/WEB-INF/classes/"));
        // Spring Boot 3.2+ fat jar (java -jar app.jar)
        assertFalse(library("jar:nested:/work/app.jar/!BOOT-INF/classes/!/"));
        // Spring Boot 2.x fat jar
        assertFalse(library("jar:file:/work/app.jar!/BOOT-INF/classes!/"));
        // Spring Boot 실행 가능 WAR
        assertFalse(library("jar:nested:/work/app.war/!WEB-INF/classes/!/"));
        // Tomcat unpackWARs=false: 프로젝트 클래스는 war 파일 자체가 위치로 나온다 (Tomcat 9 에서 확인)
        assertFalse(library("file:/tomcat/webapps/app.war"));
    }

    @Test
    void jarsAreLibraries() throws Exception {
        assertTrue(library("file:/m2/org/demo/lib/1.0/lib-1.0.jar"));
        assertTrue(library("jar:nested:/work/app.jar/!BOOT-INF/lib/lib-1.0.jar"));
        assertTrue(library("file:/tomcat/webapps/app/WEB-INF/lib/lib-1.0.jar"));
        // Tomcat unpackWARs=false 의 WEB-INF/lib (Tomcat 9 에서 확인)
        assertTrue(library("war:file:/tomcat/webapps/app.war*/WEB-INF/lib/lib-1.0.jar"));
        assertTrue(library("jar:nested:/work/app.war/!WEB-INF/lib/lib-1.0.jar"));
    }
}
