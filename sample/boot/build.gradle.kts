// Spring Boot (내장 Tomcat 10.1, jakarta) 시험용 앱
plugins {
    java
    id("org.springframework.boot") version "3.5.16"
}

repositories { mavenCentral() }

dependencies {
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    runtimeOnly("com.h2database:h2")
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
    options.encoding = "UTF-8"
}

tasks.bootJar { archiveFileName = "sample-boot.jar" }
tasks.jar { enabled = false }
