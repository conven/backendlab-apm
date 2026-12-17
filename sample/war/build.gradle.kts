// 외부 Tomcat 9 (javax) 시험용 WAR. Smart Tomcat 에서 이 webapp 폴더를 그대로 지정해도 된다.
plugins { war }

repositories { mavenCentral() }

dependencies {
    compileOnly("javax.servlet:javax.servlet-api:4.0.1")
    implementation("org.mybatis:mybatis:3.2.8")
    implementation("com.h2database:h2:2.1.214")
    implementation("org.apache.logging.log4j:log4j-core:2.26.1")
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 8
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:-options")
}

tasks.war { archiveFileName = "sample.war" }
