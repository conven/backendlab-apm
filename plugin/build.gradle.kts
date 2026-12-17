plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

val agent = configurations.create("agent") { isCanBeConsumed = false }

dependencies {
    intellijPlatform {
        intellijIdeaCommunity("2024.2.6")
        bundledPlugin("com.intellij.java")
    }
    agent(project(path = ":agent", configuration = "shadowRuntimeElements"))
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }

intellijPlatform {
    projectName = "backendlab-apm"
    pluginConfiguration {
        version = project.version.toString()
        ideaVersion {
            sinceBuild = "242"
            untilBuild = provider { null }
        }
    }
    buildSearchableOptions = false
    instrumentCode = false
}

// 화면(web/)을 리소스 /web 으로 포함한다
tasks.processResources {
    from(rootProject.layout.projectDirectory.dir("web")) { into("web") }
}

// 에이전트 jar 는 플러그인 클래스패스(lib)가 아닌 agent/ 폴더에 둔다
tasks.prepareSandbox {
    from(agent) { into(pluginName.map { "$it/agent" }) }
}

tasks.test { useJUnitPlatform() }
