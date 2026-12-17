# BackendLab APM

Local APM plugin for IntelliJ IDEA - live requests, SQL, logs and errors for Tomcat and Spring Boot.

개발 기준과 결정사항은 [CLAUDE.md](CLAUDE.md).

## 빌드

```
./gradlew build                 # 전체 빌드 + 테스트 (에이전트: 내장 Tomcat 9/10)
./gradlew :plugin:buildPlugin   # plugin/build/distributions/backendlab-apm-<버전>.zip
```

## 모듈

| 폴더 | 내용 |
| --- | --- |
| `agent/` | WAS에 붙는 에이전트 (Java 8 바이트코드, ByteBuddy relocate) |
| `plugin/` | IntelliJ 플러그인: `-javaagent` 주입, 웹 서버(localhost:7070) |
| `web/` | 화면 (순수 JS + Canvas). 플러그인 리소스 `/web`으로 포함 |
| `sample/war` | 외부 Tomcat 9용 시험 WAR (`/fast`, `/slow`, `/error`, `/status500`, `/random`) |
| `sample/boot` | Spring Boot 3.5 (내장 Tomcat 10.1) 시험 앱 |
| `sample/load.sh` | 부하 스크립트: `sample/load.sh http://localhost:8080/sample 60` |

데이터는 `~/.backendlab-apm/<WAS 이름>/<날짜>.jsonl` 에만 저장되고 외부로 보내지 않는다.
