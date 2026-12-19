plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

repositories { mavenCentral() }

val byteBuddyVersion = "1.18.17"

dependencies {
    implementation("net.bytebuddy:byte-buddy:$byteBuddyVersion")
}

// 레거시 프로젝트 지원: 바이트코드 타깃 8
tasks.withType<JavaCompile>().configureEach {
    options.release = 8
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:-options")
}

tasks.jar { enabled = false }

tasks.shadowJar {
    archiveFileName = "backendlab-apm-agent.jar"
    relocate("net.bytebuddy", "com.backendlab.apm.shaded.bytebuddy")
    exclude("module-info.class", "META-INF/versions/*/module-info.class", "META-INF/maven/**", "META-INF/LICENSE*", "META-INF/NOTICE*")
    manifest {
        attributes(
            "Premain-Class" to "com.backendlab.apm.agent.ApmAgent",
            "Agent-Class" to "com.backendlab.apm.agent.ApmAgent",
            "Can-Retransform-Classes" to "true",
            "Implementation-Title" to "BackendLab APM Agent",
            "Implementation-Version" to project.version.toString(),
        )
    }
}
tasks.assemble { dependsOn(tasks.shadowJar) }

// 흐름 테스트용 라이브러리 jar: jar 에서 읽은 클래스는 extra 패키지가 아니면 흐름에서 빠지는지 본다
val flowLib = sourceSets.create("flowLib")
dependencies { add(flowLib.compileOnlyConfigurationName, "org.springframework:spring-context:6.2.12") }
tasks.named<JavaCompile>(flowLib.compileJavaTaskName) { options.release = 21 }
val flowLibJar = tasks.register<Jar>("flowLibJar") {
    archiveFileName = "flow-lib.jar"
    destinationDirectory = layout.buildDirectory.dir("flow-lib")
    from(flowLib.output)
}

// 내장 Tomcat 9(javax), 10(jakarta)은 같은 패키지라 테스트 클래스패스를 나눈다.
val junitVersion = "6.1.3"
fun registerTomcatTest(name: String, tomcat: String, extra: List<String>, agentExtra: String = "") {
    val ss = sourceSets.create(name)
    val impl = configurations.getByName(ss.implementationConfigurationName)
    configurations.getByName(ss.runtimeOnlyConfigurationName)
    dependencies {
        impl("org.apache.tomcat.embed:tomcat-embed-core:$tomcat")
        extra.forEach { impl(it) }
        if (name == "tomcat10Test") impl(files(flowLibJar))
        impl(platform("org.junit:junit-bom:$junitVersion"))
        impl("org.junit.jupiter:junit-jupiter")
        add(ss.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
    }
    tasks.named<JavaCompile>(ss.compileJavaTaskName) { options.release = 21 }
    val t = tasks.register<Test>(name) {
        description = "Agent integration test on embedded Tomcat $tomcat"
        group = "verification"
        testClassesDirs = ss.output.classesDirs
        classpath = ss.runtimeClasspath
        useJUnitPlatform()
        dependsOn(tasks.shadowJar)
        val agentJar = tasks.shadowJar.flatMap { it.archiveFile }
        jvmArgumentProviders.add(CommandLineArgumentProvider {
            listOf("-javaagent:${agentJar.get().asFile.absolutePath}=name=it-$name,dir=${layout.buildDirectory.get().asFile}/apm-$name$agentExtra")
        })
        jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dapm.agentJar=${agentJar.get().asFile.absolutePath}") })
        systemProperty("apm.dir", "${layout.buildDirectory.get().asFile}/apm-$name")
        systemProperty("apm.name", "it-$name")
        doFirst { delete(layout.buildDirectory.dir("apm-$name")) }
    }
    tasks.check { dependsOn(t) }
}
// Tomcat 9: MyBatis 3.2.8 + H2 + Log4j2 + 바인드 값(기본 켜짐) / Tomcat 10: HikariCP + H2 + Logback + 배치(@Scheduled, Quartz, Spring Batch) + 바인드 값 끔 + 메서드 흐름, 핫스왑
registerTomcatTest("tomcat9Test", "9.0.125", listOf(
    "org.mybatis:mybatis:3.2.8",
    "com.h2database:h2:2.1.214",
    "org.apache.logging.log4j:log4j-core:2.26.1",
    "org.apache.httpcomponents:httpclient:4.5.14",
    "com.squareup.okhttp3:okhttp:3.14.9",
))
registerTomcatTest("tomcat10Test", "10.1.63", listOf(
    "com.zaxxer:HikariCP:6.3.0",
    "com.h2database:h2:2.1.214",
    "ch.qos.logback:logback-classic:1.5.18",
    "org.springframework:spring-context:6.2.12",
    "org.quartz-scheduler:quartz:2.5.2",
    "org.springframework.batch:spring-batch-core:5.2.6",
    "org.springframework:spring-web:6.2.12",
    "org.apache.httpcomponents.client5:httpclient5:5.6.6",
    "com.squareup.okhttp3:okhttp:5.5.1",
    "io.github.openfeign:feign-core:13.19",
), ",bind=false,packages=demo.plain,extra=demo.lib.extra")
