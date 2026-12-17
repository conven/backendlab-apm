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

// 내장 Tomcat 9(javax), 10(jakarta)은 같은 패키지라 테스트 클래스패스를 나눈다.
val junitVersion = "6.1.3"
fun registerTomcatTest(name: String, tomcat: String) {
    val ss = sourceSets.create(name)
    val impl = configurations.getByName(ss.implementationConfigurationName)
    configurations.getByName(ss.runtimeOnlyConfigurationName)
    dependencies {
        impl("org.apache.tomcat.embed:tomcat-embed-core:$tomcat")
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
            listOf("-javaagent:${agentJar.get().asFile.absolutePath}=name=it-$name,dir=${layout.buildDirectory.get().asFile}/apm-$name")
        })
        systemProperty("apm.dir", "${layout.buildDirectory.get().asFile}/apm-$name")
        systemProperty("apm.name", "it-$name")
        doFirst { delete(layout.buildDirectory.dir("apm-$name")) }
    }
    tasks.check { dependsOn(t) }
}
registerTomcatTest("tomcat9Test", "9.0.125")
registerTomcatTest("tomcat10Test", "10.1.63")
