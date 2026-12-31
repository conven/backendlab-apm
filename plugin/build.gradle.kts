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
        changeNotes = """
            <h3>0.9.3</h3>
            <ul>
              <li>Problems tab: errors, N+1, slow SQL, slow outgoing calls and slow app code are found for you, with the SQL,
                  method or source line behind each one and suggestions on how to fix it. Works with built-in rules,
                  nothing is sent anywhere</li>
              <li>The most important problems are also shown above the chart, and in a "How to fix" tab of the request detail</li>
              <li>Log search: find log lines across all requests by words, "exact phrase" or -exclude, and by level</li>
              <li>Tabs for the chart, problems, slow requests, errors, URLs, SQL, logs, startup and pinned requests</li>
              <li>View settings: Y axis maximum, theme, language, static files and batch are in one place</li>
              <li>The startup tab shows every server, also while it is still starting</li>
            </ul>
            <h3>0.9.2</h3>
            <ul>
              <li>Startup analysis: see where the application startup time went (component scan, beans, database connection,
                  your own methods) and which steps were slow, and compare it with the previous startup</li>
              <li>Request detail opens in a popup: time split into app code, SQL and outgoing HTTP, the slowest spots,
                  and the flow on a time axis. Use the left and right arrow keys to move between the listed requests</li>
              <li>Smaller statistics, so the chart gets more room</li>
              <li>Theme button: auto, light or dark</li>
              <li>Fixed: the dashboard was slow with requests that have many long SQL statements (since 0.9.1)</li>
            </ul>
            <h3>0.9.1</h3>
            <ul>
              <li>URL filter: list the URLs of the period with counts and hide the ones you don't want to see,
                  such as polling or batch jobs. Hide by pattern with * to hide future ones too. Hidden URLs are saved</li>
              <li>Search also finds query string parameters (e.g. keyword=abc)</li>
              <li>SQL highlighting: keywords, strings, numbers, comments and ? placeholders are colored</li>
              <li>New setting "Hide bind values on screen" for presentations and screen sharing. Applies right away,
                  also to requests already recorded</li>
            </ul>
            <h3>0.9.0</h3>
            <ul>
              <li>Outgoing HTTP calls: RestTemplate, RestClient, Apache HttpClient 4/5, OkHttp and Feign calls are recorded
                  with method, URL, status and time, shown in a new HTTP tab and under the calling method in the flow</li>
              <li>Compare shows the change in outgoing HTTP calls</li>
            </ul>
            <h3>0.8.2</h3>
            <ul>
              <li>Compatibility with IntelliJ IDEA 2026.1 and later: no deprecated or internal API</li>
            </ul>
            <h3>0.8.1</h3>
            <ul>
              <li>Plugin description: By URL / By SQL, search and stack trace links; source code and issue links</li>
            </ul>
            <h3>0.8.0</h3>
            <ul>
              <li>By SQL: group the SQL of the selected requests by statement with runs, requests, errors, average, max, total time and mapper ID</li>
              <li>Search finds requests by SQL text and MyBatis mapper ID, not only by URL</li>
              <li>Click a stack trace line in the Error tab to open that line in the editor</li>
              <li>The IDE tool window follows the IDE light/dark theme</li>
              <li>Fixed: long SQL drawn over the detail tabs while scrolling</li>
            </ul>
            <h3>0.7.0</h3>
            <ul>
              <li>By URL: group the selected requests by URL with count, errors, average, p95, max, total time and SQL</li>
              <li>Fit to data: zoom the time axis of a history view to where the requests are</li>
              <li>Before/after restart comparison leaves out the first request of each run (JVM warm-up)</li>
              <li>Method flow now works for Spring Boot 3.2+ apps started with java -jar</li>
              <li>The hover marker on the chart follows the mouse without delay. The top bar fits on one line from 1366 px</li>
              <li>Browser tab icon for the dashboard</li>
            </ul>
            <h3>0.6.0</h3>
            <ul>
              <li>Dashboard inside the IDE: Tools &gt; BackendLab APM &gt; Open Dashboard opens a tool window; Open in Browser is still there</li>
              <li>Delete Records: remove saved records per WAS, keeping pinned requests unless you choose otherwise</li>
              <li>SQL is no longer cut off. Long statements are folded, and MyBatis XML indentation and blank lines are cleaned up</li>
              <li>Method flow leaves out classes from JAR libraries. Extra packages in the settings still include them</li>
              <li>Clicking a mapper ID now moves to the statement in XML files with Windows line endings, and with duplicate mapper files</li>
              <li>Spring Batch: failed jobs are shown as errors, and job repository SQL is left out</li>
              <li>The drag selection on the chart follows the mouse without delay</li>
            </ul>
            <h3>0.5.0</h3>
            <ul>
              <li>Settings page, Korean user interface, history, pinned requests, before/after comparison, open MyBatis XML and methods in the IDE</li>
            </ul>
        """.trimIndent()
        ideaVersion {
            sinceBuild = "242"
            untilBuild = provider { null }
        }
    }
    buildSearchableOptions = false
    pluginVerification {
        ides {
            listOf("2024.2.6", "2024.3.7.1", "2025.1.7.2", "2025.2.6.5").forEach {
                create(org.jetbrains.intellij.platform.gradle.IntelliJPlatformType.IntellijIdeaCommunity, it)
            }
            // 2025.3 부터 Community · Ultimate 가 한 배포판(IntelliJ IDEA)으로 합쳐짐
            listOf("2026.3.2").forEach {
                create(org.jetbrains.intellij.platform.gradle.IntelliJPlatformType.IntellijIdea, it)
            }
        }
    }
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
